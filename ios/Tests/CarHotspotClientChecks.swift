import CryptoKit
import Foundation
import Network

/// Standalone check: swiftc SuisuiChangan/Core/CarHotspotClient.swift
/// Tests/CarHotspotClientChecks.swift -o /tmp/hotspot-checks; /tmp/hotspot-checks <Mac private IPv4>
@main struct CarHotspotClientChecks {
    static func main() async throws {
        for address in ["127.0.0.1:41827", "example.org:443", "http://192.168.0.1:80", "100.65.0.1:88", "172.32.0.1:88", "10.0.0.256:41827", "10.0.0.1:0"] {
            await checkError(.invalidAddress) { _ = try await CarHotspotClient.pair(address: address) }
        }
        let normalized = try CarHotspotClient.normalizedAddress("  eado-track://192.168.0.1:41827\n")
        assert(normalized == "192.168.0.1:41827")
        do {
            _ = try CarHotspotClient.normalizedAddress("192.168.0.1:41827/path")
            assertionFailure("QR path suffix must not be accepted as a port")
        } catch {
            assert(error as? CarHotspotError == .invalidAddress)
        }
        assert(CarHotspotClient.isValidTripFilename("trip-1700000000000-12.gpx"))
        assert(!CarHotspotClient.isValidTripFilename("trip-1700000000000-12.gpx\nLIST"))
        assert(!CarHotspotClient.isValidTripFilename("../trip-1700000000000.gpx"))
        assert(!CarHotspotClient.isValidTripFilename("trip-12-.gpx"))
        await checkError(.invalidAddress) {
            _ = try await CarHotspotClient.pair(endpoint: .service(name: "Other", type: "_other._tcp", domain: "local.", interface: nil))
        }
        await checkError(.invalidRememberedKey) {
            _ = try await CarHotspotClient.resume(address: "192.168.0.1:41827", rememberedKey: Data(repeating: 0, count: 31))
        }

        if CommandLine.arguments.count == 3, CommandLine.arguments[1] == "--discovery",
           let ip = IPv4Address(CommandLine.arguments[2]) {
            let name = "EADO standalone test " + UUID().uuidString.prefix(8)
            let fixture = try Fixture(ip: ip, serviceName: name)
            _ = try fixture.start()
            let found = try await CarHotspotClient.discover()
            guard let endpoint = found.first(where: {
                if case .service(name: let instance, type: _, domain: _, interface: _) = $0 { return instance == name }
                return false
            }) else { throw CarHotspotError.unavailable }
            assert(Set(found).count == found.count && found.count <= 6)
            let client = try await CarHotspotClient.pair(endpoint: endpoint)
            assert(client.pairingCode == fixture.code())
            fixture.approve()
            let listed = try await client.list()
            assert(listed.count == 2)
            fixture.listener.cancel()
            print("CarHotspotClient: live Bonjour discovery, native service endpoint and encrypted LIST passed")
            return
        }

        if CommandLine.arguments.count == 3, CommandLine.arguments[1] == "--java" {
            let client = try await CarHotspotClient.pair(address: CommandLine.arguments[2])
            await checkError(.rejected) { _ = try await client.list() }
            FileHandle.standardOutput.write(Data("Swift pairing code: \(client.pairingCode)\n".utf8))
            guard readLine() == "approve" else { throw CarHotspotError.rejected }
            let names = try await client.list()
            guard let name = names.first else { throw CarHotspotError.invalidList }
            let data = try await client.download(name)
            assert(String(decoding: data, as: UTF8.self).contains("<trkpt"))
            FileHandle.standardOutput.write(Data("request-restart\n".utf8))
            guard let restartedAddress = readLine() else { throw CarHotspotError.unavailable }
            let resumed = try await CarHotspotClient.resume(address: restartedAddress, rememberedKey: client.rememberedKey)
            assert(resumed.pairingCode.isEmpty)
            let resumedData = try await resumed.download(name)
            assert(resumedData == data)
            print("CarHotspotClient: actual Java server approval, encrypted GPX and trusted resume after restart passed")
            return
        }

        guard CommandLine.arguments.count == 2, let ip = IPv4Address(CommandLine.arguments[1]) else {
            print("CarHotspotClient: address/filename validation passed (no private IP supplied for live check)")
            return
        }
        let fixture = try Fixture(ip: ip)
        let address = "\(CommandLine.arguments[1]):\(try fixture.start())"
        let client = try await CarHotspotClient.pair(address: address)
        assert(client.pairingCode.count == 6 && client.pairingCode == fixture.code())
        await checkError(.rejected) { _ = try await client.list() }
        fixture.approve()
        let supportsCleanup = try await client.supportsPersistedAcknowledgements()
        assert(!supportsCleanup) // An older server still syncs without acknowledgement support.
        let ids = try await client.list()
        assert(ids == ["trip-1700000000000.gpx", "trip-1700000000000-1.gpx"])
        let gpx = try await client.download(ids[0])
        assert(gpx == Fixture.largeTrack)
        await checkError(.authentication) { _ = try await client.download(ids[1]) }
        await checkError(.invalidFilename) { _ = try await client.download("../trip-1700000000000.gpx") }
        let wrong = try Fixture(ip: ip, badCommitment: true)
        let wrongAddress = "\(CommandLine.arguments[1]):\(try wrong.start())"
        await checkError(.authentication) { _ = try await CarHotspotClient.pair(address: wrongAddress) }
        wrong.listener.cancel()
        let canceled = Task { try await client.download("trip-1700000000001.gpx") }
        try await Task.sleep(for: .milliseconds(50))
        canceled.cancel()
        do {
            _ = try await canceled.value
            assertionFailure("Expected cancellation")
        } catch is CancellationError { }
        let remembered = client.rememberedKey
        assert(remembered.count == 32)
        await checkError(.rejected) {
            _ = try await CarHotspotClient.resume(address: address, rememberedKey: Data(repeating: 0, count: 32))
        }
        let resumed = try await CarHotspotClient.resume(address: address, rememberedKey: remembered)
        assert(resumed.pairingCode.isEmpty && resumed.rememberedKey == remembered)
        let resumedList = try await resumed.list()
        assert(resumedList == ids)
        await checkError(.rejected) { _ = try await client.list() } // The old session key was retired.
        let corrupt = try Fixture(ip: ip, rememberedKey: remembered, badResumeProof: true)
        let corruptAddress = "\(CommandLine.arguments[1]):\(try corrupt.start())"
        await checkError(.authentication) {
            _ = try await CarHotspotClient.resume(address: corruptAddress, rememberedKey: remembered)
        }
        corrupt.listener.cancel()
        let restarted = try Fixture(ip: ip, rememberedKey: remembered)
        let movedAddress = "\(CommandLine.arguments[1]):\(try restarted.start())"
        let movedClient = try await CarHotspotClient.resume(address: movedAddress, rememberedKey: remembered)
        let movedGPX = try await movedClient.download(ids[0])
        assert(movedGPX == Fixture.largeTrack)
        restarted.listener.cancel()
        fixture.listener.cancel()
        let browsing = Task { try await CarHotspotClient.discover() }
        browsing.cancel()
        do {
            _ = try await browsing.value
            assertionFailure("Expected browsing cancellation")
        } catch is CancellationError { }
        print("CarHotspotClient: approval, signed resumption at a new endpoint, tamper rejection, encrypted transfer and cancellation passed")
    }

    private static func checkError(_ expected: CarHotspotError, _ test: @Sendable () async throws -> Void) async {
        do { try await test(); assertionFailure("Expected \(expected)") }
        catch { assert(error as? CarHotspotError == expected, "Unexpected error: \(error)") }
    }
}

private final class Fixture: @unchecked Sendable {
    static let largeTrack = Data(repeating: 117, count: 194_930)
    private let queue = DispatchQueue(label: "eado.tests.fixture")
    let listener: NWListener
    private let badCommitment: Bool
    private let badResumeProof: Bool
    private var remembered: SymmetricKey?
    private var key: SymmetricKey?
    private var comparisonCode: String?
    private var approved = false

    init(ip: IPv4Address, badCommitment: Bool = false, serviceName: String? = nil,
         rememberedKey: Data? = nil, badResumeProof: Bool = false) throws {
        let config = NWParameters.tcp
        config.requiredLocalEndpoint = .hostPort(host: .ipv4(ip), port: .any)
        listener = try NWListener(using: config)
        if let serviceName {
            listener.service = NWListener.Service(name: serviceName, type: CarHotspotClient.bonjourServiceType, domain: "local.")
        }
        self.badCommitment = badCommitment
        self.badResumeProof = badResumeProof
        self.remembered = rememberedKey.map { SymmetricKey(data: $0) }
    }

    func code() -> String? { queue.sync { comparisonCode } }
    func approve() {
        queue.sync {
            if let key {
                remembered = SymmetricKey(data: HMAC<SHA256>.authenticationCode(for: Data("EADO3 REMEMBER".utf8), using: key))
                approved = true
            }
        }
    }

    func start() throws -> UInt16 {
        let ready = DispatchSemaphore(value: 0)
        listener.stateUpdateHandler = { if case .ready = $0 { ready.signal() } }
        listener.newConnectionHandler = { [weak self] connection in
            guard let self else { connection.cancel(); return }
            connection.start(queue: self.queue)
            self.readLine(connection, Data()) { [weak self] line in self?.reply(connection, line) }
        }
        listener.start(queue: queue)
        guard ready.wait(timeout: .now() + .seconds(4)) == .success, let port = listener.port else {
            throw CarHotspotError.unavailable
        }
        return port.rawValue
    }

    private func readLine(_ connection: NWConnection, _ prefix: Data, takeLine: @escaping @Sendable (Data) -> Void) {
        connection.receive(minimumIncompleteLength: 1, maximumLength: 256) { [weak self] bytes, _, done, error in
            guard let self, let bytes, error == nil else { connection.cancel(); return }
            let line = prefix + bytes
            guard line.count <= 256 else { connection.cancel(); return }
            if line.last == 10 { takeLine(line) }
            else if !done { self.readLine(connection, line, takeLine: takeLine) }
            else { connection.cancel() }
        }
    }

    private func reply(_ connection: NWConnection, _ line: Data) {
        let raw = String(decoding: line.dropLast(), as: UTF8.self)
        if raw.hasPrefix("PAIR2 ") { pair(connection, clientCommit: String(raw.dropFirst(6))); return }
        if raw.hasPrefix("R3 ") { resume(connection, request: raw); return }
        let fields = raw.split(separator: " ", maxSplits: 3)
        guard fields.count == 4, fields[0] == "EADO1", fields[1].utf8.count == 32 else { connection.cancel(); return }
        guard let key, approved else { send(connection, Data(repeating: 0, count: 4)); return }
        let command = fields[3]
        let aad = Data("EADO1 \(fields[1]) \(command)".utf8)
        let expected = HMAC<SHA256>.authenticationCode(for: aad, using: key).map { String(format: "%02x", $0) }.joined()
        guard fields[2] == expected else { send(connection, Data(repeating: 0, count: 4)); return }
        if command == "CAPS" { send(connection, Data(repeating: 0, count: 4)); return }
        if command == "GET trip-1700000000001.gpx" {
            // Silently hold until the test's client cancellation.
            queue.asyncAfter(deadline: .now() + .seconds(2)) { connection.cancel() }
            return
        }
        let payload = command == "LIST" ? Data("trip-1700000000000.gpx\ntrip-1700000000000.gpx\ntrip-1700000000000-1.gpx\n".utf8) : Self.largeTrack
        guard var combined = try? AES.GCM.seal(payload, using: key, authenticating: aad).combined else {
            connection.cancel(); return
        }
        if command == "GET trip-1700000000000-1.gpx" { combined[combined.count - 1] ^= 0x01 }
        let count = UInt32(combined.count)
        let header = Data([UInt8(count >> 24), UInt8(truncatingIfNeeded: count >> 16), UInt8(truncatingIfNeeded: count >> 8), UInt8(truncatingIfNeeded: count)])
        send(connection, header + combined)
    }

    private func resume(_ connection: NWConnection, request: String) {
        let fields = request.split(separator: " ", omittingEmptySubsequences: false)
        guard let remembered, fields.count == 3, fields[1].utf8.count == 32, let proof = Self.unhex(fields[2]),
              HMAC<SHA256>.isValidAuthenticationCode(proof, authenticating: Data("EADO3 R \(fields[1])".utf8), using: remembered) else {
            connection.send(content: nil, contentContext: .finalMessage, isComplete: true, completion: .contentProcessed { _ in connection.cancel() })
            return
        }
        let nonce = Self.hex((0..<16).map { _ in UInt8.random(in: 0...255) })
        let transcript = "\(fields[1]) \(nonce)"
        let proofBytes = HMAC<SHA256>.authenticationCode(for: Data("EADO3 S \(transcript)".utf8), using: remembered)
        key = SymmetricKey(data: HMAC<SHA256>.authenticationCode(for: Data("EADO3 KEY \(transcript)".utf8), using: remembered))
        approved = true
        let proofHex = badResumeProof ? String(repeating: "0", count: 64) : Self.hex(proofBytes)
        send(connection, Data("R3 \(nonce) \(proofHex)\n".utf8))
    }

    private func pair(_ connection: NWConnection, clientCommit: String) {
        let privateKey = P256.KeyAgreement.PrivateKey()
        let salt = (0..<16).map { _ in UInt8.random(in: 0...255) }
        let reveal = "\(Self.hex(privateKey.publicKey.x963Representation)) \(Self.hex(salt))"
        let commit = badCommitment ? String(repeating: "a", count: 64) : Self.commit("S", reveal)
        connection.send(content: Data("PAIR2 \(commit)\n".utf8), completion: .contentProcessed { [weak self] error in
            guard let self, error == nil else { connection.cancel(); return }
            self.readLine(connection, Data()) { [weak self] bytes in
                guard let self else { connection.cancel(); return }
                let line = String(decoding: bytes.dropLast(), as: UTF8.self)
                let clientReveal = String(line.dropFirst(5))
                guard line.hasPrefix("KEY2 "), Self.commit("C", clientReveal) == clientCommit,
                      let pointHex = clientReveal.split(separator: " ").first,
                      let pointData = Self.unhex(pointHex),
                      let pub = try? P256.KeyAgreement.PublicKey(x963Representation: pointData),
                      let shared = try? privateKey.sharedSecretFromKeyAgreement(with: pub) else { connection.cancel(); return }
                let rootKey = shared.withUnsafeBytes { SymmetricKey(data: Data($0)) }
                let transcript = "EADO2 \(clientReveal) \(reveal)"
                self.key = SymmetricKey(data: HMAC<SHA256>.authenticationCode(for: Data("KEY \(transcript)".utf8), using: rootKey))
                let check = HMAC<SHA256>.authenticationCode(for: Data("CODE \(transcript)".utf8), using: rootKey)
                let digits = check.prefix(4).reduce(UInt32(0)) { ($0 << 8) | UInt32($1) } % 1_000_000
                self.comparisonCode = String(format: "%06d", digits)
                self.send(connection, Data("KEY2 \(reveal)\n".utf8))
            }
        })
    }

    private static func commit(_ side: String, _ reveal: String) -> String {
        hex(SHA256.hash(data: Data("EADO2 \(side) \(reveal)".utf8)))
    }

    private static func hex<S: Sequence>(_ data: S) -> String where S.Element == UInt8 {
        data.map { String(format: "%02x", $0) }.joined()
    }

    private static func unhex(_ text: Substring) -> Data? {
        let bytes = Array(text.utf8)
        guard bytes.count.isMultiple(of: 2) else { return nil }
        let parsed = stride(from: 0, to: bytes.count, by: 2).compactMap {
            UInt8(String(decoding: bytes[$0..<$0 + 2], as: UTF8.self), radix: 16)
        }
        return parsed.count * 2 == bytes.count ? Data(parsed) : nil
    }

    private func send(_ connection: NWConnection, _ data: Data) {
        connection.send(content: data, contentContext: .finalMessage, isComplete: true,
                        completion: .contentProcessed { _ in connection.cancel() })
    }
}
