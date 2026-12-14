import Foundation

@main
enum OnboardAcknowledgementChecks {
    static var checks = 0
    static func main() throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent("OnboardAcknowledgement-" + UUID().uuidString)
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: root) }
        let store = PhoneTrackStore(directory: root)
        let date = Date(timeIntervalSince1970: 1_800_000_000)
        let points = [PhoneTrackPoint(latitude: 38, longitude: 114, timestamp: date, horizontalAccuracy: 5),
                      PhoneTrackPoint(latitude: 38.001, longitude: 114.002, timestamp: date.addingTimeInterval(20), horizontalAccuracy: 5)]
        let name = "trip-1800000000000.gpx", otherName = "trip-1800000000001.gpx"
        let hash = String(repeating: "a", count: 64), otherHash = String(repeating: "b", count: 64)
        let track = PhoneTripTrack(startedAt: date, endedAt: points[1].timestamp, points: points,
                                   vehicleScope: "car-a", onboardFilename: name)
        let duplicate = PhoneTripTrack(startedAt: date, endedAt: points[1].timestamp, points: points,
                                       vehicleScope: "car-a", historyLinkKey: "linked", onboardFilename: name)
        let changed = PhoneTripTrack(startedAt: date, endedAt: points[1].timestamp, points: [points[0]],
                                     vehicleScope: "car-a", onboardFilename: name)
        let other = PhoneTripTrack(startedAt: date, endedAt: points[1].timestamp, points: points,
                                   vehicleScope: "car-b", onboardFilename: name)
        let newer = PhoneTripTrack(startedAt: date, endedAt: points[1].timestamp, points: points,
                                   vehicleScope: "car-a", onboardFilename: otherName)
        func receipts(_ incoming: [PhoneTripTrack], _ saved: [PhoneTripTrack], _ digest: String = hash) -> [OnboardTrackAcknowledgement] {
            OnboardTrackAcknowledgement.validated(incoming: incoming, persisted: saved, vehicleScope: "car-a", contentDigests: [name: digest])
        }
        check(receipts([track], []).isEmpty, "download alone is not proof of persistence")
        check(receipts([track], [changed]).isEmpty, "filename collision does not acknowledge a different route")
        check(receipts([track], [other]).isEmpty, "vehicle scope mismatch never acknowledges")
        check(receipts([changed], [changed]).isEmpty, "nonrenderable track never acknowledged")
        check(receipts([track], [track], "bad").isEmpty, "invalid digest is not a proof")
        check(receipts([track], [track], hash.uppercased()).isEmpty, "uppercase digest is rejected")
        let proof = receipts([track], [duplicate])
        check(proof.count == 1, "dedup matches route content independently of UUID and history link")
        let emptyProofs = try store.pendingOnboardAcknowledgements(for: "car-a")
        check(emptyProofs.isEmpty, "fresh store has no acknowledgements")
        try store.save([track, other], onboardAcknowledgements: proof)
        let relaunched = PhoneTrackStore(directory: root)
        let loaded = try relaunched.load(), pending = try relaunched.pendingOnboardAcknowledgements(for: "car-a")
        check(loaded == [track, other] && pending == proof, "route and digest survive the same atomic save/relaunch")
        let object = try JSONSerialization.jsonObject(with: Data(contentsOf: root.appendingPathComponent("trips.json"))) as! [String: Any]
        check(object["version"] as? Int == 2, "archive remains compatible version2")
        struct LegacyV2: Decodable { let version: Int; let tracks: [PhoneTripTrack]; let ignoredOnboard: [String: Set<String>] }
        let legacy = try JSONDecoder().decode(LegacyV2.self, from: Data(contentsOf: root.appendingPathComponent("trips.json")))
        check(legacy.tracks == loaded && legacy.ignoredOnboard.isEmpty, "361-style decoder ignores new metadata and keeps routes")
        try relaunched.save([duplicate, other])
        let afterLink = try relaunched.pendingOnboardAcknowledgements(for: "car-a")
        check(afterLink == proof, "normal history relinking preserves pending proof")
        try relaunched.completeOnboardAcknowledgements([OnboardTrackAcknowledgement(vehicleScope: "car-a", filename: name, sha256: otherHash)])
        let afterWrongHash = try relaunched.pendingOnboardAcknowledgements(for: "car-a")
        check(afterWrongHash == proof, "stale completion cannot clear a replacement digest")
        try relaunched.completeOnboardAcknowledgements(proof)
        let acknowledged = try relaunched.pendingOnboardAcknowledgements(for: "car-a"), savedAfter = try relaunched.load()
        let phone = PhoneTripTrack(startedAt: date, endedAt: points[1].timestamp, points: points,
                                   vehicleScope: "car-a", historyLinkKey: "old-phone-link")
        let earlierPhone = PhoneTripTrack(startedAt: date.addingTimeInterval(-30), endedAt: date,
                                          points: points, vehicleScope: nil)
        let visible = savedAfter + [phone, earlierPhone]
        check(LocalTripCatalog.onboardTracks(visible, vehicleScope: "car-a") == [duplicate],
              "a previously linked car route remains in the local trip list after the car copy was acknowledged")
        check(LocalTripCatalog.onboardTracks(visible, vehicleScope: nil).isEmpty,
              "onboard tracks require the matching vehicle scope")
        check(LocalTripCatalog.phoneTracks(visible, vehicleScope: "car-a") == [phone, earlierPhone],
              "phone tracks keep legacy links and stay separate from car routes")
        check(acknowledged.isEmpty && savedAfter == [duplicate, other], "confirmed ACK removes metadata, never local route")
        try relaunched.completeOnboardAcknowledgements(proof)
        check(tryLoad(relaunched) == savedAfter, "completion is idempotent")
        try relaunched.save([duplicate, other], onboardAcknowledgements: proof)
        _ = try relaunched.delete([duplicate.id])
        let ignored = try relaunched.ignoredOnboardFilenames(for: "car-a")
        let afterDelete = try relaunched.pendingOnboardAcknowledgements(for: "car-a")
        check(ignored.contains(name) && afterDelete.isEmpty, "deleting phone copy invalidates pending remote-delete proof")
        try relaunched.save([track, other], onboardAcknowledgements: proof)
        let noResurrection = try relaunched.pendingOnboardAcknowledgements(for: "car-a")
        check(noResurrection.isEmpty, "ignored filenames do not become ACK candidates")
        let missing = OnboardTrackAcknowledgement(vehicleScope: "car-a", filename: otherName, sha256: hash)
        try relaunched.save([other], onboardAcknowledgements: [missing])
        check(tryPending(relaunched).isEmpty, "receipt cannot stand without a corresponding saved route")
        try relaunched.save([newer, other], onboardAcknowledgements: [missing])
        check(tryPending(relaunched) == [missing], "new route remains acknowledgeable independently of exclusions")

        let archive = root.appendingPathComponent("trips.json")
        let bad = Data(#"{"version":2,"tracks":[],"ignoredOnboard":{},"onboardAcknowledgements":{"car-a":{"trip-1.gpx":"wrong"}}}"#.utf8)
        try bad.write(to: archive)
        do { try relaunched.save([track]); preconditionFailure("corrupt proof archive overwritten") } catch is DecodingError { checks += 1 }
        let untouched = try Data(contentsOf: archive)
        check(untouched == bad, "failed validation preserves existing disk bytes")
        let blocked = root.appendingPathComponent("blocked")
        try Data("file".utf8).write(to: blocked)
        let unavailable = PhoneTrackStore(directory: blocked)
        do { try unavailable.save([track], onboardAcknowledgements: proof); preconditionFailure("write failure ignored") } catch { checks += 1 }
        do { _ = try unavailable.pendingOnboardAcknowledgements(for: "car-a"); preconditionFailure("unsaved receipt exposed") } catch { checks += 1 }
        print("OnboardAcknowledgementChecks passed: \(checks) checks")
    }
    static func tryLoad(_ store: PhoneTrackStore) -> [PhoneTripTrack] { try! store.load() }
    static func tryPending(_ store: PhoneTrackStore) -> [OnboardTrackAcknowledgement] { try! store.pendingOnboardAcknowledgements(for: "car-a") }
    static func check(_ value: @autoclosure () -> Bool, _ message: String) {
        checks += 1; precondition(value(), message)
    }
}
