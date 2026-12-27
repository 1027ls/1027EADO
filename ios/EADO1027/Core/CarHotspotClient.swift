import CryptoKit
import Foundation
import Network
import OSLog
import Security

enum CarHotspotLogging {
    private static let subsystem = "cn.eado1027.ios"
    static let discovery = Logger(subsystem: subsystem, category: "Hotspot.Discovery")
    static let path = Logger(subsystem: subsystem, category: "Hotspot.Path")
    static let pairing = Logger(subsystem: subsystem, category: "Hotspot.Pairing")
    static let resume = Logger(subsystem: subsystem, category: "Hotspot.Resume")
    static let transport = Logger(subsystem: subsystem, category: "Hotspot.Transport")
    static let protocolFlow = Logger(subsystem: subsystem, category: "Hotspot.Protocol")
    static let importFlow = Logger(subsystem: subsystem, category: "Hotspot.Import")
    static let coordinator = Logger(subsystem: subsystem, category: "Hotspot.Coordinator")
    static let ui = Logger(subsystem: subsystem, category: "Hotspot.UI")
}

enum CarHotspotError: LocalizedError, Equatable {
    case invalidAddress, invalidFilename, accessDenied, unavailable
    case timedOut, rejected, invalidFrame, invalidList, authentication, randomUnavailable, invalidRememberedKey

    var errorDescription: String? {
        switch self {
        case .invalidAddress: "请输入车机界面显示的局域网地址和端口，例如 172.20.10.2:41827。"
        case .invalidFilename: "这条车机轨迹的文件名无效。"
        case .accessDenied: "请在 iPhone 的「设置 → 隐私与安全性 → 本地网络」中允许 1027EADO。"
        case .unavailable: "连接不到车机。请确认车机已接入本机个人热点且轨迹助手正在运行；首次配对需打开车机的同步页。"
        case .timedOut: "与车机通信超时。请检查热点连接、本地网络权限和车机同步状态。"
        case .rejected: "车机未接受本次请求。请在车机核对两端的 6 位数字并确认，或重新配对。"
        case .invalidFrame, .invalidList: "车机返回的数据不完整或格式不匹配。请重试，或检查两端版本。"
        case .authentication: "无法验证车机返回的数据，请重新配对；两端号码不同不要确认。"
        case .randomUnavailable: "暂时无法创建安全同步请求，请重试。"
        case .invalidRememberedKey: "本机已保存的车机配对无效，请重新配对。"
        }
    }
}

/// Nearby numeric comparison uses committed ephemeral P-256 keys. The compare number is
/// never sent and is not the encryption key; the head unit grants access after user approval.
struct CarHotspotClient: Sendable {
    private let endpoint: NWEndpoint
    let reachableAddress: String?
    private let key: SymmetricKey
    let pairingCode: String
    /// A separate high-entropy secret. Only persist this after the car confirms and LIST succeeds.
    let rememberedKey: Data
    static let bonjourServiceType = "_eado-track._tcp"
    private static let hexDigits = Array("0123456789abcdef".utf8)

    static func pair(address: String) async throws -> CarHotspotClient {
        try await pair(endpoint: parseAddress(address))
    }

    /// Validates an address entered by a user or decoded from the head-unit QR code.
    /// The returned value is trimmed and has the optional QR scheme removed so the
    /// same value can be reused for a later manual retry.
    static func normalizedAddress(_ address: String) throws -> String {
        var value = address.trimmingCharacters(in: .whitespacesAndNewlines)
        let scheme = "eado-track://"
        if value.lowercased().hasPrefix(scheme) {
            value = String(value.dropFirst(scheme.count))
        }
        _ = try parseAddress(value)
        return value
    }

    static func discover() async throws -> [NWEndpoint] {
        try Task.checkCancellation()
        CarHotspotLogging.discovery.info("discovery begin")
        let browse = Discovery()
        let endpoints = try await withTaskCancellationHandler {
            try await withCheckedThrowingContinuation { browse.start($0) }
        } onCancel: { browse.cancel() }
        try Task.checkCancellation()
        CarHotspotLogging.discovery.info("discovery finished endpoints=\(endpoints.count, privacy: .public)")
        return endpoints
    }

    static func pair(endpoint: NWEndpoint) async throws -> CarHotspotClient {
        try Task.checkCancellation()
        try validate(endpoint)
        CarHotspotLogging.pairing.info("pair begin")
        let privateKey = P256.KeyAgreement.PrivateKey()
        let clientReveal = "\(hex(privateKey.publicKey.x963Representation)) \(try randomNonce())"
        let commit = Data("PAIR2 \(commitment(side: "C", reveal: clientReveal))\n".utf8)
        let transfer = Transfer(endpoint: endpoint, line: commit, mode: .pair(clientReveal))
        let result = try await run(transfer)
        let serverReveal = String(decoding: result, as: UTF8.self)
        guard let pointHex = serverReveal.split(separator: " ").first, let point = unhex(pointHex) else {
            throw CarHotspotError.invalidFrame
        }
        let shared: SharedSecret
        do {
            let peer = try P256.KeyAgreement.PublicKey(x963Representation: point)
            shared = try privateKey.sharedSecretFromKeyAgreement(with: peer)
        } catch { throw CarHotspotError.authentication }
        let rootKey = shared.withUnsafeBytes { SymmetricKey(data: Data($0)) }
        let transcript = "EADO2 \(clientReveal) \(serverReveal)"
        let derivedKey = SymmetricKey(data: HMAC<SHA256>.authenticationCode(for: Data("KEY \(transcript)".utf8), using: rootKey))
        let check = HMAC<SHA256>.authenticationCode(for: Data("CODE \(transcript)".utf8), using: rootKey)
        let digits = check.prefix(4).reduce(UInt32(0)) { ($0 << 8) | UInt32($1) } % 1_000_000
        let code = String(digits)
        let remembered = HMAC<SHA256>.authenticationCode(for: Data("EADO3 REMEMBER".utf8), using: derivedKey)
        CarHotspotLogging.pairing.info("pair success")
        return CarHotspotClient(endpoint: endpoint, reachableAddress: transfer.reachableAddress, key: derivedKey,
                                pairingCode: String(repeating: "0", count: 6 - code.count) + code,
                                rememberedKey: Data(remembered))
    }

    static func resume(address: String, rememberedKey: Data) async throws -> CarHotspotClient {
        try await resume(endpoint: parseAddress(address), rememberedKey: rememberedKey)
    }

    static func resume(endpoint: NWEndpoint, rememberedKey: Data) async throws -> CarHotspotClient {
        try Task.checkCancellation()
        try validate(endpoint)
        guard rememberedKey.count == 32 else { throw CarHotspotError.invalidRememberedKey }
        CarHotspotLogging.resume.info("resume begin")
        let secret = SymmetricKey(data: rememberedKey)
        let nonce = try randomNonce()
        let proof = hex(HMAC<SHA256>.authenticationCode(for: Data("EADO3 R \(nonce)".utf8), using: secret))
        let transfer = Transfer(endpoint: endpoint, line: Data("R3 \(nonce) \(proof)\n".utf8),
                                mode: .resume, timeoutSeconds: 4)
        let response = try await run(transfer)
        guard let decoded = String(data: response, encoding: .ascii) else { throw CarHotspotError.invalidFrame }
        let fields = decoded.split(separator: " ", omittingEmptySubsequences: false)
        guard fields.count == 3, fields[0] == "R3", fields[1].utf8.count == 32, isHex(fields[1].utf8),
              fields[2].utf8.count == 64, let serverProof = unhex(fields[2]) else {
            throw CarHotspotError.invalidFrame
        }
        let transcript = "\(nonce) \(fields[1])"
        guard HMAC<SHA256>.isValidAuthenticationCode(serverProof, authenticating: Data("EADO3 S \(transcript)".utf8), using: secret) else {
            throw CarHotspotError.authentication
        }
        let session = HMAC<SHA256>.authenticationCode(for: Data("EADO3 KEY \(transcript)".utf8), using: secret)
        CarHotspotLogging.resume.info("resume success")
        return CarHotspotClient(endpoint: endpoint, reachableAddress: transfer.reachableAddress, key: SymmetricKey(data: session), pairingCode: "", rememberedKey: rememberedKey)
    }

    func list() async throws -> [String] {
        CarHotspotLogging.importFlow.info("list begin")
        let data = try await request("LIST", maxBytes: 256 * 1024)
        guard let list = String(data: data, encoding: .utf8) else { throw CarHotspotError.invalidList }
        var names: [String] = []
        var seen = Set<String>()
        for line in list.split(separator: "\n") {
            let name = String(line)
            guard Self.isValidTripFilename(name) else { throw CarHotspotError.invalidList }
            if seen.insert(name).inserted {
                guard names.count < 4096 else { throw CarHotspotError.invalidList }
                names.append(name)
            }
        }
        CarHotspotLogging.importFlow.info("list decoded count=\(names.count, privacy: .public)")
        return names
    }

    func download(_ name: String) async throws -> Data {
        guard Self.isValidTripFilename(name) else { throw CarHotspotError.invalidFilename }
        CarHotspotLogging.importFlow.debug("download begin filename=\(name, privacy: .private(mask: .hash))")
        let data = try await request("GET \(name)", maxBytes: 8 * 1024 * 1024 - Transfer.sealOverhead)
        CarHotspotLogging.importFlow.debug("download finished bytes=\(data.count, privacy: .public)")
        return data
    }

    /// Old servers close unknown commands. Capability probing never changes their LIST/GET format.
    func supportsPersistedAcknowledgements() async throws -> Bool {
        CarHotspotLogging.protocolFlow.debug("capabilities begin")
        do {
            let data = try await request("CAPS", maxBytes: 1024, timeoutSeconds: 2)
            guard let text = String(data: data, encoding: .utf8) else { throw CarHotspotError.invalidFrame }
            let supported = text.split(separator: "\n").contains("ACK_SHA256_V1")
            CarHotspotLogging.protocolFlow.debug("capabilities ack=\(supported, privacy: .public)")
            return supported
        } catch CarHotspotError.rejected { return false }
        catch CarHotspotError.timedOut { return false }
        catch CarHotspotError.unavailable { return false }
    }

    /// Call only after the decoded route and this exact plaintext GPX digest are persisted together.
    func acknowledgePersisted(_ name: String, sha256: String) async throws -> Bool {
        guard Self.isValidTripFilename(name) else { throw CarHotspotError.invalidFilename }
        guard sha256.utf8.count == 64, Self.isHex(sha256.utf8) else { throw CarHotspotError.invalidFrame }
        CarHotspotLogging.importFlow.debug("ack begin filename=\(name, privacy: .private(mask: .hash))")
        let result = try await request("ACK \(name) \(sha256)", maxBytes: 128)
        if result == Data("OK\n".utf8) || result == Data("ALREADY_ABSENT\n".utf8) { return true }
        if ["NOT_READY\n", "HASH_MISMATCH\n", "DELETE_FAILED\n"].contains(String(decoding: result, as: UTF8.self)) { return false }
        throw CarHotspotError.invalidFrame
    }

    static func contentDigest(_ data: Data) -> String { hex(SHA256.hash(data: data)) }

    static func isValidTripFilename(_ name: String) -> Bool {
        guard name.utf8.count <= 64, name.hasPrefix("trip-"), name.hasSuffix(".gpx") else { return false }
        let numbers = name.utf8.dropFirst(5).dropLast(4).split(separator: 45, omittingEmptySubsequences: false)
        return (1...2).contains(numbers.count) && numbers.enumerated().allSatisfy { index, part in
            (1...(index == 0 ? 19 : 10)).contains(part.count) && part.allSatisfy { (48...57).contains($0) }
        }
    }

    private static func parseAddress(_ address: String) throws -> NWEndpoint {
        var value = address.trimmingCharacters(in: .whitespacesAndNewlines)
        let scheme = "eado-track://"
        if value.lowercased().hasPrefix(scheme) {
            value = String(value.dropFirst(scheme.count))
        }
        let parts = value.split(separator: ":", omittingEmptySubsequences: false)
        guard parts.count == 2, !parts[1].isEmpty, parts[1].utf8.allSatisfy({ (48...57).contains($0) }),
              let portValue = UInt16(parts[1]), portValue != 0, let port = NWEndpoint.Port(rawValue: portValue) else {
            throw CarHotspotError.invalidAddress
        }
        let octetStrings = parts[0].split(separator: ".", omittingEmptySubsequences: false)
        let octets = octetStrings.compactMap { octet -> UInt8? in
            guard (1...3).contains(octet.utf8.count), octet.utf8.allSatisfy({ (48...57).contains($0) }) else { return nil }
            return UInt8(octet)
        }
        guard octetStrings.count == 4, octets.count == 4,
              octets[0] == 10 || (octets[0] == 172 && (16...31).contains(octets[1]))
              || (octets[0] == 192 && octets[1] == 168),
              let rawAddress = IPv4Address(octets.map(String.init).joined(separator: ".")) else {
            throw CarHotspotError.invalidAddress
        }
        return .hostPort(host: .ipv4(rawAddress), port: port)
    }

    private static func validate(_ endpoint: NWEndpoint) throws {
        switch endpoint {
        case .hostPort(host: .ipv4(let address), port: let port):
            _ = try parseAddress("\(address):\(port.rawValue)")
        case .service(name: _, type: let type, domain: let domain, interface: _)
            where type.trimmingCharacters(in: CharacterSet(charactersIn: ".")) == bonjourServiceType
                && domain.trimmingCharacters(in: CharacterSet(charactersIn: ".")) == "local":
            break
        default: throw CarHotspotError.invalidAddress
        }
    }

    private static func localTCP() -> NWParameters {
        let options = NWParameters.tcp
        options.prohibitedInterfaceTypes = [.cellular]
        return options
    }

    private static func hasDeniedLocalAccess(_ error: NWError?) -> Bool {
        // kDNSServiceErr_PolicyDenied, as returned by Bonjour when local-network privilege is denied.
        if case .dns(-65570) = error { return true }
        if case .posix(let code) = error { return code == .EPERM || code == .EACCES }
        return false
    }

    private func request(_ command: String, maxBytes: Int, timeoutSeconds: Int = 20) async throws -> Data {
        try Task.checkCancellation()
        let commandName = command.split(separator: " ", maxSplits: 1, omittingEmptySubsequences: true).first.map(String.init) ?? command
            CarHotspotLogging.protocolFlow.debug("request begin \(commandName, privacy: .public)")
        let nonce = try Self.randomNonce()
        let aad = Data("EADO1 \(nonce) \(command)".utf8)
        let mac = Self.hex(HMAC<SHA256>.authenticationCode(for: aad, using: key))
        let line = Data("EADO1 \(nonce) \(mac) \(command)\n".utf8)
        let transfer = Transfer(endpoint: endpoint, line: line, mode: .frame(maxBytes + Transfer.sealOverhead), timeoutSeconds: timeoutSeconds)
        let payload = try await Self.run(transfer)
        do {
            let decoded = try AES.GCM.open(AES.GCM.SealedBox(combined: payload), using: key, authenticating: aad)
            CarHotspotLogging.protocolFlow.debug("request success \(commandName, privacy: .public) bytes=\(decoded.count, privacy: .public)")
            return decoded
        } catch {
            CarHotspotLogging.protocolFlow.error("request authentication failed \(commandName, privacy: .public)")
            throw CarHotspotError.authentication
        }
    }

    private static func run(_ transfer: Transfer) async throws -> Data {
        let response = try await withTaskCancellationHandler {
            try await withCheckedThrowingContinuation { transfer.start($0) }
        } onCancel: { transfer.cancel() }
        try Task.checkCancellation()
        return response
    }

    private static func randomNonce() throws -> String {
        var nonceBytes = [UInt8](repeating: 0, count: 16)
        guard SecRandomCopyBytes(kSecRandomDefault, nonceBytes.count, &nonceBytes) == errSecSuccess else {
            throw CarHotspotError.randomUnavailable
        }
        return hex(nonceBytes)
    }

    private static func commitment(side: String, reveal: String) -> String {
        hex(SHA256.hash(data: Data("EADO2 \(side) \(reveal)".utf8)))
    }

    private static func isHex(_ bytes: some Collection<UInt8>) -> Bool {
        bytes.allSatisfy { (48...57).contains($0) || (97...102).contains($0) }
    }

    private static func unhex(_ text: Substring) -> Data? {
        let bytes = Array(text.utf8)
        guard bytes.count.isMultiple(of: 2), isHex(bytes) else { return nil }
        func nibble(_ byte: UInt8) -> UInt8 { byte <= 57 ? byte - 48 : byte - 87 }
        return Data(stride(from: 0, to: bytes.count, by: 2).map { (nibble(bytes[$0]) << 4) | nibble(bytes[$0 + 1]) })
    }

    private static func hex<S: Sequence>(_ data: S) -> String where S.Element == UInt8 {
        String(decoding: data.flatMap { [hexDigits[Int($0 >> 4)], hexDigits[Int($0 & 15)]] }, as: UTF8.self)
    }

    /// The continuation and buffers are accessed only on the connection's serial queue.
    private final class Transfer: @unchecked Sendable {
        static let sealOverhead = 12 + 16
        enum Mode { case pair(String), frame(Int), resume }
        private let queue = DispatchQueue(label: "cn.eado1027.hotspot.transfer")
        private let connection: NWConnection
        private let line: Data
        private let mode: Mode
        private let timeoutSeconds: Int
        private var continuation: CheckedContinuation<Data, Error>?
        private var finished: Result<Data, Error>?
        private var timeout: DispatchWorkItem?
        // Written once on the serial connection queue before the continuation resumes.
        private(set) var reachableAddress: String?
        private var sent = false
        private var length: Int?
        private var serverCommitment: String?
        private var buffer = Data()

        init(endpoint: NWEndpoint, line: Data, mode: Mode, timeoutSeconds: Int = 20) {
            connection = NWConnection(to: endpoint, using: CarHotspotClient.localTCP())
            self.line = line
            self.mode = mode
            self.timeoutSeconds = timeoutSeconds
        }

        func start(_ continuation: CheckedContinuation<Data, Error>) {
            queue.async { [self] in
                if let finished = self.finished { continuation.resume(with: finished); return }
                self.continuation = continuation
                let timeout = DispatchWorkItem { [weak self] in self?.finish(.failure(CarHotspotError.timedOut)) }
                self.timeout = timeout
                self.queue.asyncAfter(deadline: .now() + .seconds(self.timeoutSeconds), execute: timeout)
                self.connection.stateUpdateHandler = { [weak self] state in self?.handle(state) }
                self.connection.start(queue: self.queue)
            }
        }

        func cancel() { queue.async { self.finish(.failure(CancellationError())) } }

        private func handle(_ state: NWConnection.State) {
            guard finished == nil else { return }
            CarHotspotLogging.transport.debug("connection state \(String(describing: state), privacy: .public)")
            switch state {
            case .ready:
                guard !sent else { return }
                sent = true
                if case .hostPort(host: .ipv4(let ip), port: let port) =
                    connection.currentPath?.remoteEndpoint ?? connection.endpoint {
                    let address = ip.rawValue.map { String($0) }.joined(separator: ".")
                    reachableAddress = try? CarHotspotClient.normalizedAddress("\(address):\(port.rawValue)")
                }
                send(line)
            case .waiting(let error):
                if connectionError(error) == .accessDenied { finish(.failure(CarHotspotError.accessDenied)) }
            case .failed(let error): finish(.failure(connectionError(error)))
            case .cancelled: finish(.failure(CarHotspotError.unavailable))
            default: break
            }
        }

        private func connectionError(_ error: NWError?) -> CarHotspotError {
            let pathReason = connection.currentPath.map { String(describing: $0.unsatisfiedReason) } ?? "none"
            let mapped: CarHotspotError
            if connection.currentPath?.unsatisfiedReason == .localNetworkDenied {
                mapped = .accessDenied
            } else if CarHotspotClient.hasDeniedLocalAccess(error) {
                mapped = .accessDenied
            } else {
                mapped = .unavailable
            }
            CarHotspotLogging.transport.error("connection error=\(String(describing: error), privacy: .public) path=\(pathReason, privacy: .public) mapped=\(String(describing: mapped), privacy: .public)")
            return mapped
        }

        private func send(_ data: Data) {
            connection.send(content: data, completion: .contentProcessed { [weak self] error in
                guard let self, self.finished == nil else { return }
                if error != nil { self.finish(.failure(self.connectionError(error))); return }
                switch self.mode {
                case .frame(let maxFrame): self.receiveFrame(maxFrame: maxFrame)
                case .pair(let clientReveal): self.receivePairLine(clientReveal: clientReveal)
                case .resume: self.receiveResumeLine()
                }
            })
        }

        private func receiveResumeLine() {
            guard finished == nil else { return }
            // Exact frame is `R3 ` + 32 hex, space, 64 hex, and newline.
            let limit = 101
            connection.receive(minimumIncompleteLength: 1, maximumLength: limit - buffer.count) { [weak self] data, _, complete, error in
                guard let self, self.finished == nil else { return }
                if let data { self.buffer.append(data) }
                if let end = self.buffer.firstIndex(of: 10) {
                    guard self.buffer.count == limit, end == self.buffer.index(before: self.buffer.endIndex) else {
                        self.finish(.failure(CarHotspotError.invalidFrame)); return
                    }
                    self.finish(.success(Data(self.buffer.dropLast())))
                    return
                }
                if complete || error != nil || data?.isEmpty != false || self.buffer.count >= limit {
                    self.finish(.failure(self.buffer.isEmpty ? CarHotspotError.rejected : CarHotspotError.invalidFrame))
                    return
                }
                self.receiveResumeLine()
            }
        }

        private func receivePairLine(clientReveal: String) {
            guard finished == nil else { return }
            // Include newline. Do not wait past the exact length or accept a partial/multiple line.
            let limit = serverCommitment == nil ? 71 : 169
            connection.receive(minimumIncompleteLength: 1, maximumLength: limit - buffer.count) { [weak self] data, _, complete, error in
                guard let self, self.finished == nil else { return }
                if let data { self.buffer.append(data) }
                if let end = self.buffer.firstIndex(of: 10) {
                    guard self.buffer.count == limit, end == self.buffer.index(before: self.buffer.endIndex),
                          let line = String(data: self.buffer.dropLast(), encoding: .ascii) else {
                        self.finish(.failure(CarHotspotError.invalidFrame)); return
                    }
                    self.buffer = Data()
                    if let commit = self.serverCommitment {
                        let reply = line.split(separator: " ", omittingEmptySubsequences: false)
                        guard reply.count == 3, reply[0] == "KEY2", reply[1].hasPrefix("04"), reply[1].utf8.count == 130,
                              reply[2].utf8.count == 32, CarHotspotClient.isHex(reply[1].utf8), CarHotspotClient.isHex(reply[2].utf8) else {
                            self.finish(.failure(CarHotspotError.invalidFrame)); return
                        }
                        let reveal = "\(reply[1]) \(reply[2])"
                        guard CarHotspotClient.commitment(side: "S", reveal: reveal) == commit else {
                            self.finish(.failure(CarHotspotError.authentication)); return
                        }
                        self.finish(.success(Data(reveal.utf8)))
                    } else {
                        let commit = line.dropFirst(6)
                        guard line.hasPrefix("PAIR2 "), CarHotspotClient.isHex(commit.utf8), !complete, error == nil else {
                            self.finish(.failure(CarHotspotError.invalidFrame)); return
                        }
                        self.serverCommitment = String(commit)
                        self.send(Data("KEY2 \(clientReveal)\n".utf8))
                    }
                    return
                }
                if error != nil || complete || data?.isEmpty != false || self.buffer.count >= limit {
                    self.finish(.failure(self.buffer.isEmpty ? CarHotspotError.rejected : CarHotspotError.invalidFrame))
                    return
                }
                self.receivePairLine(clientReveal: clientReveal)
            }
        }

        private func receiveFrame(maxFrame: Int) {
            guard finished == nil else { return }
            let remaining = (length ?? 4) - buffer.count
            let chunk = min(64 * 1024, remaining)
            connection.receive(minimumIncompleteLength: chunk, maximumLength: chunk) { [weak self] data, _, complete, error in
                guard let self, self.finished == nil else { return }
                if let data { self.buffer.append(data) }
                if let length = self.length, self.buffer.count == length {
                    self.finish(.success(self.buffer))
                    return
                }
                if self.length == nil, self.buffer.count == 4 {
                    let length = self.buffer.reduce(0) { ($0 << 8) | Int($1) }
                    self.buffer = Data()
                    if length == 0 { self.finish(.failure(CarHotspotError.rejected)); return }
                    guard (Self.sealOverhead...maxFrame).contains(length) else {
                        self.finish(.failure(CarHotspotError.invalidFrame))
                        return
                    }
                    self.length = length
                    self.buffer.reserveCapacity(length)
                }
                if error != nil || complete || data?.isEmpty != false {
                    let reason: CarHotspotError = self.length == nil && self.buffer.isEmpty ? .rejected : .invalidFrame
                    self.finish(.failure(reason))
                    return
                }
                self.receiveFrame(maxFrame: maxFrame)
            }
        }

        private func finish(_ result: Result<Data, Error>) {
            guard finished == nil else { return }
            finished = result
            switch result {
            case .success(let data):
                CarHotspotLogging.transport.debug("transfer finished bytes=\(data.count, privacy: .public)")
            case .failure(let error):
                CarHotspotLogging.transport.error("transfer failed \(String(describing: error), privacy: .public)")
            }
            timeout?.cancel()
            timeout = nil
            connection.stateUpdateHandler = nil
            connection.cancel()
            let continuation = self.continuation
            self.continuation = nil
            continuation?.resume(with: result)
        }
    }

    /// Browse once while the caller is in the foreground; all state stays on the browser queue.
    private final class Discovery: @unchecked Sendable {
        private let queue = DispatchQueue(label: "cn.eado1027.hotspot.discovery")
        private let browser = NWBrowser(for: .bonjour(type: CarHotspotClient.bonjourServiceType, domain: "local."),
                                        using: CarHotspotClient.localTCP())
        private var continuation: CheckedContinuation<[NWEndpoint], Error>?
        private var finished: Result<[NWEndpoint], Error>?
        private var endpoints = Set<NWEndpoint>()
        private var deadline: DispatchWorkItem?
        private var settle: DispatchWorkItem?

        func start(_ continuation: CheckedContinuation<[NWEndpoint], Error>) {
            queue.async { [self] in
                if let finished { continuation.resume(with: finished); return }
                self.continuation = continuation
                browser.stateUpdateHandler = { [weak self] state in
                    guard let self else { return }
                    CarHotspotLogging.discovery.debug("browser state \(String(describing: state), privacy: .public)")
                    switch state {
                    case .waiting(let error) where CarHotspotClient.hasDeniedLocalAccess(error):
                        self.finish(.failure(CarHotspotError.accessDenied))
                    case .failed(let error):
                        self.finish(.failure(CarHotspotClient.hasDeniedLocalAccess(error)
                                             ? CarHotspotError.accessDenied : CarHotspotError.unavailable))
                    case .cancelled: self.finish(.failure(CancellationError()))
                    default: break
                    }
                }
                browser.browseResultsChangedHandler = { [weak self] results, _ in
                    guard let self, self.finished == nil else { return }
                    self.endpoints = Set(results.lazy.map(\.endpoint).filter { (try? CarHotspotClient.validate($0)) != nil })
                    CarHotspotLogging.discovery.debug("browser results raw=\(results.count, privacy: .public) valid=\(self.endpoints.count, privacy: .public)")
                    if self.endpoints.count >= 6 { self.finishWithEndpoints(); return }
                    guard !self.endpoints.isEmpty, self.settle == nil else { return }
                    let settle = DispatchWorkItem { [weak self] in
                        guard let self else { return }
                        self.settle = nil
                        if !self.endpoints.isEmpty { self.finishWithEndpoints() }
                    }
                    self.settle = settle
                    self.queue.asyncAfter(deadline: .now() + .milliseconds(750), execute: settle)
                }
                let deadline = DispatchWorkItem { [weak self] in
                    CarHotspotLogging.discovery.debug("browser deadline reached")
                    self?.finishWithEndpoints()
                }
                self.deadline = deadline
                queue.asyncAfter(deadline: .now() + .seconds(4), execute: deadline)
                browser.start(queue: queue)
            }
        }

        func cancel() { queue.async { self.finish(.failure(CancellationError())) } }

        private func finishWithEndpoints() {
            finish(.success(endpoints.sorted { $0.debugDescription < $1.debugDescription }.prefix(6).map { $0 }))
        }

        private func finish(_ result: Result<[NWEndpoint], Error>) {
            guard finished == nil else { return }
            finished = result
            switch result {
            case .success(let endpoints):
                CarHotspotLogging.discovery.info("browser finished endpoints=\(endpoints.count, privacy: .public)")
            case .failure(let error):
                CarHotspotLogging.discovery.error("browser failed \(String(describing: error), privacy: .public)")
            }
            deadline?.cancel()
            deadline = nil
            settle?.cancel()
            settle = nil
            browser.stateUpdateHandler = nil
            browser.browseResultsChangedHandler = nil
            browser.cancel()
            let continuation = self.continuation
            self.continuation = nil
            continuation?.resume(with: result)
        }
    }
}
