import Foundation

/// Run against the actual TrackHotspotServer with its synthetic Java fixture. No phone is accessed.
@main
enum CarHotspotAcknowledgementInterop {
    static func main() async throws {
        let client = try await CarHotspotClient.pair(address: CommandLine.arguments[1])
        precondition(client.reachableAddress == CommandLine.arguments[1], "remember local peer address")
        output("paired")
        guard readLine() == "approve" else { preconditionFailure("fixture was not approved") }
        let supported = try await client.supportsPersistedAcknowledgements()
        precondition(supported)
        let files = try await client.list()
        guard let name = files.first else { preconditionFailure("fixture GPX missing") }
        let data = try await client.download(name)
        let afterGet = try await client.list()
        precondition(afterGet.contains(name), "GET must not delete before persistence")
        let decoded = try CarHotspotGPX.decode(data, filename: name, vehicleScope: "interop-car")
        let digest = CarHotspotClient.contentDigest(data)
        let root = FileManager.default.temporaryDirectory.appendingPathComponent("CarHotspotAckInterop-" + UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let store = PhoneTrackStore(directory: root)
        let proofs = OnboardTrackAcknowledgement.validated(incoming: [decoded], persisted: [decoded],
                                                          vehicleScope: "interop-car", contentDigests: [name: digest])
        try store.save([decoded], onboardAcknowledgements: proofs)
        let pending = try PhoneTrackStore(directory: root).pendingOnboardAcknowledgements(for: "interop-car")
        precondition(pending == proofs && pending.count == 1)
        // Resume on a new TCP port/server process with the proof recovered from disk.
        output("request-restart")
        guard let nextAddress = readLine() else { preconditionFailure("fixture restart missing") }
        let resumed = try await CarHotspotClient.resume(address: nextAddress, rememberedKey: client.rememberedKey)
        let wrongDigest = digest.first == "0" ? "1" + digest.dropFirst() : "0" + digest.dropFirst()
        let rejected = try await resumed.acknowledgePersisted(name, sha256: String(wrongDigest))
        let afterMismatch = try await resumed.list()
        precondition(!rejected && afterMismatch.contains(name), "mismatched bytes must retain car original")
        let acknowledged = try await resumed.acknowledgePersisted(name, sha256: pending[0].sha256)
        let afterAck = try await resumed.list()
        precondition(acknowledged && !afterAck.contains(name))
        // Simulate a lost ACK response: a new authenticated nonce retries the same saved digest.
        let replay = try await resumed.acknowledgePersisted(name, sha256: pending[0].sha256)
        precondition(replay)
        try store.completeOnboardAcknowledgements(pending)
        let remaining = try store.pendingOnboardAcknowledgements(for: "interop-car"), routes = try store.load()
        precondition(remaining.isEmpty && routes == [decoded])
        let duplicate = try await resumed.acknowledgePersisted(name, sha256: digest)
        precondition(duplicate)
        print("CarHotspotAcknowledgementInterop passed: real Java CAPS, GET retains, atomic Swift save, restart, wrong hash retains, ACK deletes, lost-response retry, phone route retained")
    }
    static func output(_ value: String) { FileHandle.standardOutput.write(Data((value + "\n").utf8)) }
}
