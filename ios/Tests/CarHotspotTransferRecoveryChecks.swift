import Combine
import CryptoKit
import Foundation
import Network

// The runner extracts the unchanged production Transfer/Trust declarations.
// Only transport/session/recorder collaborators are substituted; the route+proof
// store, strict GPX decoder, queue, coordinator and transfer body are production.
enum KeychainStore {
    static var values = ["phone": "test-account"]
    static func get(_ name: String) -> String? { values[name] }
    static func set(_ value: String, for name: String) throws { values[name] = value }
    static func remove(_ name: String) throws { values[name] = nil }
}
enum PhoneTrackVehicleScope { static var scope: String? = "car-a"; static func current() -> String? { scope } }
@MainActor final class AppSession {
    var loggedIn = true
}
@MainActor final class PhoneTrackRecorder {
    let store: PhoneTrackStore
    var recordings: [PhoneTripTrack]
    var failSave = false
    init(_ directory: URL) throws { store = PhoneTrackStore(directory: directory); recordings = try store.load() }
    func onboardFilenames(for scope: String) throws -> Set<String> {
        Set(recordings.filter { $0.vehicleScope == scope }.compactMap(\.onboardFilename))
            .union(try store.ignoredOnboardFilenames(for: scope))
    }
    func pendingOnboardAcknowledgements(for scope: String) throws -> [OnboardTrackAcknowledgement] {
        try store.pendingOnboardAcknowledgements(for: scope)
    }
    func onboardFilenamesNeedingReceipt(for scope: String) throws -> Set<String> {
        let proved = Set(try pendingOnboardAcknowledgements(for: scope).map(\.filename))
        return Set(recordings.filter { $0.vehicleScope == scope }.compactMap(\.onboardFilename)).subtracting(proved)
    }
    func canAcknowledgeOnboard(_ receipt: OnboardTrackAcknowledgement) -> Bool {
        recordings.contains { $0.vehicleScope == receipt.vehicleScope && $0.onboardFilename == receipt.filename
            && $0.segments.contains { $0.count >= 2 } }
    }
    func completeOnboardAcknowledgements(_ receipts: [OnboardTrackAcknowledgement]) throws {
        try store.completeOnboardAcknowledgements(receipts)
    }
    func importOnboardTracks(_ tracks: [PhoneTripTrack], vehicleScope: String,
                             contentDigests: [String: String]) throws -> Int {
        if failSave { throw CocoaError(.fileWriteOutOfSpace) }
        let names = try onboardFilenames(for: vehicleScope)
        let added = tracks.filter { !names.contains($0.onboardFilename ?? "") }
        let updated = recordings + added
        let receipts = OnboardTrackAcknowledgement.validated(incoming: tracks, persisted: updated,
            vehicleScope: vehicleScope, contentDigests: contentDigests)
        try store.save(updated, onboardAcknowledgements: receipts)
        recordings = updated
        return added.count
    }
}
enum CarHotspotError: Error {
    case unavailable, rejected, timedOut, accessDenied, authentication, invalidRememberedKey
    case invalidList, invalidFrame, invalidFilename, invalidAddress
}
@MainActor final class CarHotspotClient {
    static let bonjourServiceType = "_eado-track._tcp"
    let rememberedKey = Data(repeating: 1, count: 32)
    var files: [String: Data]
    var order: [String]
    var supportsACK = true
    var failedDownload: String?
    var failedACK: String?
    var gets: [String] = [], acks: [String] = []
    var beforeACK: ((String, String) throws -> Void)?
    var afterDownload: (() -> Void)?
    init(_ files: [String: Data], order: [String]? = nil) { self.files = files; self.order = order ?? files.keys.sorted() }
    var reachableAddress: String?
    static var directAttempts = 0
    static func resume(address: String, rememberedKey: Data) async throws -> CarHotspotClient {
        directAttempts += 1
        guard address == "172.20.10.2:41827" else { throw CarHotspotError.unavailable }
        return CarHotspotClient([:])
    }
    static func discover() async throws -> [NWEndpoint] { [] }
    static func resume(endpoint: NWEndpoint, rememberedKey: Data) async throws -> CarHotspotClient { throw CarHotspotError.unavailable }
    static func contentDigest(_ data: Data) -> String { SHA256.hash(data: data).map { String(format: "%02x", $0) }.joined() }
    func list() async throws -> [String] { order.filter { files[$0] != nil } }
    func supportsPersistedAcknowledgements() async throws -> Bool { supportsACK }
    func download(_ name: String) async throws -> Data {
        gets.append(name)
        if failedDownload == name { failedDownload = nil; throw CarHotspotError.unavailable }
        guard let data = files[name] else { throw CarHotspotError.unavailable }
        afterDownload?(); return data
    }
    func acknowledgePersisted(_ name: String, sha256: String) async throws -> Bool {
        try beforeACK?(name, sha256); acks.append(name)
        if failedACK == name { failedACK = nil; throw CarHotspotError.unavailable }
        guard let data = files[name] else { return true }
        guard Self.contentDigest(data) == sha256 else { return false }
        files[name] = nil; return true
    }
}

@main @MainActor enum CarHotspotTransferRecoveryChecks {
    static var checks = 0
    static func check(_ value: @autoclosure () -> Bool, _ name: String) { precondition(value(), name); checks += 1 }
    static func main() async throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent("TransferRecovery-" + UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let a = "trip-1800000000000.gpx", b = "trip-1800000000001.gpx", c = "trip-1800000000002.gpx"
        let data = Data(#"<?xml version="1.0" encoding="UTF-8"?><gpx version="1.1" creator="1027EADO" xmlns="http://www.topografix.com/GPX/1/1"><trk><trkseg><trkpt lat="38" lon="114"><time>2026-12-01T04:00:00.000Z</time></trkpt><trkpt lat="38.001" lon="114.001"><time>2026-12-01T04:00:30.000Z</time></trkpt></trkseg></trk></gpx>"#.utf8)
        let session = AppSession()
        let queue = CarHotspotSyncQueueStore(directory: root.appendingPathComponent("queue"))
        let tracks = root.appendingPathComponent("tracks")
        let recorder = try PhoneTrackRecorder(tracks)
        let client = CarHotspotClient([a: data, b: data, c: data])
        let trusted = CarHotspotTrust(scope: "car-a")!
        client.reachableAddress = "172.20.10.2:41827"
        trusted.rememberAddress(client)
        try trusted.save(client.rememberedKey)
        let empty = try await trusted.reconnect(client.rememberedKey)
        check(empty == nil && CarHotspotClient.directAttempts == 0, "no address before trust")
        trusted.rememberAddress(client)
        let other = CarHotspotTrust(scope: "car-b")!
        try other.save(client.rememberedKey)
        let isolated = try await other.reconnect(client.rememberedKey)
        check(isolated == nil, "address scoped to vehicle")
        let resumed = try await trusted.reconnect(client.rememberedKey)
        check(resumed != nil && CarHotspotClient.directAttempts == 1, "verified address used")
        client.reachableAddress = "172.20.10.3:41827"
        trusted.rememberAddress(client)
        let stale = try await trusted.reconnect(client.rememberedKey)
        check(stale == nil && trusted.key != nil, "stale address permits rediscovery")
        try trusted.forget()
        try other.forget()
        try trusted.save(client.rememberedKey)
        let forgotten = try await trusted.reconnect(client.rememberedKey)
        check(forgotten == nil && CarHotspotClient.directAttempts == 2, "forget removes address")
        try trusted.forget()
        client.reachableAddress = nil
        client.failedDownload = b
        client.beforeACK = { name, hash in
            let disk = PhoneTrackStore(directory: tracks)
            let saved = try disk.load(), proof = try disk.pendingOnboardAcknowledgements(for: "car-a")
            check(saved.contains { $0.onboardFilename == name }, "ACK requires durable route")
            check(proof.contains { $0.filename == name && $0.sha256 == hash }, "ACK requires same atomic durable digest")
        }
        func sync(_ client: CarHotspotClient, _ recorder: PhoneTrackRecorder, peer: String = "peer") async throws -> CarHotspotTransferResult {
            try await CarHotspotTransfer.importTracks(client, scope: "car-a", session: session, recorder: recorder,
                trust: nil, queueStore: queue, peer: peer) { _ in }
        }
        let first = try await sync(client, recorder)
        check(first.hasMore && first.madeProgress, "mid-batch disconnect reports unfinished work")
        check(recorder.recordings.count == 1 && client.files[a] == nil && client.files[b] != nil, "only the saved first file is cleared")
        let pending = try queue.entry(for: "peer")
        check(pending.pendingFilenames == [b, c], "all unsent filenames persist after disconnect")
        let reopened = try PhoneTrackRecorder(tracks)
        let second = try await sync(client, reopened)
        check(!second.hasMore && reopened.recordings.count == 3, "new recorder resumes from durable queue/store")
        check(client.gets.filter { $0 == a }.count == 1, "completed file is never downloaded twice")
        let remainingProofs = try reopened.pendingOnboardAcknowledgements(for: "car-a")
        check(client.files.isEmpty && remainingProofs.isEmpty, "successful retry drains only acknowledged files")
        // Lost ACK: file and proof remain; retry clears the proof without a GET or duplicate write.
        let lostRoot = root.appendingPathComponent("lost")
        let lost = try PhoneTrackRecorder(lostRoot), loss = CarHotspotClient([a: data])
        loss.failedACK = a
        do { _ = try await sync(loss, lost, peer: "lost"); preconditionFailure("ACK error expected") } catch {}
        check(lost.recordings.count == 1 && loss.files[a] != nil, "ACK failure retains both copies")
        let recovered = try PhoneTrackRecorder(lostRoot)
        _ = try await sync(loss, recovered, peer: "lost")
        check(loss.gets.count == 1 && recovered.recordings.count == 1 && loss.files.isEmpty, "ACK-only recovery does not duplicate the route")
        // Save failure and a vehicle change after network return must never issue ACK.
        let unsaved = try PhoneTrackRecorder(root.appendingPathComponent("unsaved")), blocked = CarHotspotClient([a: data])
        unsaved.failSave = true
        do { _ = try await sync(blocked, unsaved, peer: "unsaved"); preconditionFailure("save error expected") } catch {}
        check(blocked.acks.isEmpty && blocked.files.count == 1, "failed durable write never ACKs")
        unsaved.failSave = false; blocked.afterDownload = { PhoneTrackVehicleScope.scope = "car-b" }
        do { _ = try await sync(blocked, unsaved, peer: "changed"); preconditionFailure("scope error expected") } catch {}
        check(blocked.acks.isEmpty && unsaved.recordings.isEmpty, "switching vehicle while suspended rejects import and ACK")
        PhoneTrackVehicleScope.scope = "car-a"
        // Legacy servers still import and never receive an unsupported deletion command.
        let legacy = CarHotspotClient([a: data]); legacy.supportsACK = false
        let legacyRecorder = try PhoneTrackRecorder(root.appendingPathComponent("legacy"))
        _ = try await sync(legacy, legacyRecorder, peer: "legacy")
        check(legacyRecorder.recordings.count == 1 && legacy.files.count == 1 && legacy.acks.isEmpty, "legacy download retains the head-unit original")
        // A malformed GPX remains visibly pending instead of being acknowledged or lost.
        let invalid = CarHotspotClient([a: Data("bad xml".utf8)])
        let invalidRecorder = try PhoneTrackRecorder(root.appendingPathComponent("invalid"))
        let invalidResult = try await sync(invalid, invalidRecorder, peer: "invalid")
        let invalidQueue = try queue.entry(for: "invalid")
        check(invalidResult.hasMore && !invalidResult.madeProgress && invalidQueue.pendingCount == 1 && invalid.acks.isEmpty, "invalid GPX is retained without an automatic busy loop")
        print("CarHotspotTransferRecoveryChecks passed: \(checks)")
    }
}
