import CryptoKit
import Foundation

/// Public sources carry no provider client identity. Configuration must be
/// provided to the local process, even when a previous session is cached.
struct VehicleCloudProfile {
    let appID: String
    let clientPackage: String
    let userAgent: String

    static func setting(_ key: String) -> String? {
        guard let raw = ProcessInfo.processInfo.environment[key],
              raw.rangeOfCharacter(from: .controlCharacters) == nil else { return nil }
        let value = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        return value.isEmpty ? nil : value
    }

    static let current: VehicleCloudProfile? = {
        guard let appID = setting("EADO_CLOUD_APP_ID"),
              let clientPackage = setting("EADO_CLOUD_PACKAGE") else { return nil }
        return VehicleCloudProfile(appID: appID, clientPackage: clientPackage,
                                   userAgent: setting("EADO_CLOUD_USER_AGENT") ?? "1027EADO-iOS/7")
    }()

    /// Keep transport errors free of URL queries, credentials and response bodies.
    static func data(for request: URLRequest, session: URLSession) async throws -> (Data, URLResponse) {
        guard current != nil else { throw CloudAirProtocol.Failure.message("当前环境未配置车辆云服务授权") }
        do {
            return try await session.data(for: request)
        } catch is CancellationError {
            throw CancellationError()
        } catch let error as URLError where error.code == .cancelled {
            throw CancellationError()
        } catch {
            throw CloudAirProtocol.Failure.message("车辆云服务连接失败，请检查网络")
        }
    }
}

/// The separate air-control authorization flow exchanges a short-lived token.
/// Never retry a control request after a timeout, as it may have been accepted.
struct CloudAirProtocol {
    struct Credentials: Equatable {
        var accessToken: String
        var refreshToken: String
        var expiresAt: TimeInterval
    }

    struct Result {
        let execution: VehicleControlReceipt.AirResult
        let taskID: String?
        let window: ClosedRange<Date>?
        let credentials: Credentials
    }

    enum Failure: LocalizedError {
        case message(String)
        case rejected(String?)

        var errorDescription: String? {
            switch self {
            case .message(let value): return value
            case .rejected(let reason): return reason ?? "空调指令未被受理"
            }
        }
    }

    private static let openBase = URL(string: "https://open.iov.changan.com.cn")!
    private static let inCallBase = URL(string: "https://incallapi.changan.com.cn")!
    private static let clientID = VehicleCloudProfile.setting("EADO_AIR_CLIENT_ID") ?? ""
    private static let clientSecret = VehicleCloudProfile.setting("EADO_AIR_CLIENT_SECRET") ?? ""
    private static let qrDeviceID = VehicleCloudProfile.setting("EADO_AIR_DEVICE_ID") ?? ""
    private static let appCode = VehicleCloudProfile.setting("EADO_AIR_APP_CODE") ?? ""
    private static let oauthAgent = VehicleCloudProfile.setting("EADO_AIR_OAUTH_AGENT")
        ?? VehicleCloudProfile.current?.userAgent ?? "1027EADO-iOS/7"
    private static let controlAgent = VehicleCloudProfile.setting("EADO_AIR_CONTROL_AGENT")
        ?? VehicleCloudProfile.current?.userAgent ?? "1027EADO-iOS/7"

    private init() {}

    static func execute(on: Bool, temperature: Int? = nil, inCallToken: String, carID: String,
                        credentials cached: Credentials, session: URLSession) async throws -> Result {
        guard !inCallToken.isEmpty else { throw Failure.message("请先登录长安账号") }
        guard !carID.isEmpty else { throw Failure.message("请先选择车辆") }
        if let temperature {
            guard on else { throw Failure.message("关闭空调不能附带设定温度") }
            guard (16...32).contains(temperature) else { throw Failure.message("空调设定温度须为16–32℃整数") }
        }

        guard VehicleCloudProfile.current != nil, !clientID.isEmpty, !clientSecret.isEmpty,
              !qrDeviceID.isEmpty, !appCode.isEmpty else {
            throw Failure.message("当前环境未配置空调服务授权")
        }
        var credentials = cached
        let access = try await openToken(&credentials, inCallToken: inCallToken, session: session)
        let command = on ? "openAir" : "closeAir"
        let arguments: [String: String] = temperature.map { ["temperature": String($0)] } ?? [:]
        let mapArgsData = try JSONSerialization.data(withJSONObject: arguments, options: [])
        let mapArgsJSON = String(data: mapArgsData, encoding: .utf8) ?? "{}"
        let payload: [String: Any] = [
            "mapArgsJson": mapArgsJSON,
            "senderType": "APP",
            "cmd": command,
            "carId": carID
        ]
        let body = try JSONSerialization.data(withJSONObject: payload, options: [])
        let timestamp = Int64((Date().timeIntervalSince1970 * 1000).rounded())
        let headers = [
            "x-vcs-nonce": UUID().uuidString,
            "x-vcs-timestamp": String(timestamp),
            "x-vcs-user-access-token": access
        ]
        // Deliberately do not put this call in a retry path.
        let sent = Date()
        let (data, response) = try await post(url: openBase.appendingPathComponent("/openc-apigw/vrtm-agent/api/v2/open/car-control/\(command)"),
                                               body: body, contentType: "application/json; charset=utf-8",
                                               userAgent: controlAgent, headers: headers, session: session)
        let received = Date()
        try requireHTTP(response)
        let json = try object(data, fallback: "空调服务返回格式错误")
        guard VehicleControlReceipt.requestSucceeded(json) else {
            throw Failure.rejected(VehicleControlReceipt.airFailureReason(json))
        }
        return Result(execution: VehicleControlReceipt.airResult(json, on: on, carID: carID),
                      taskID: VehicleControlReceipt.airTaskID(json),
                      window: VehicleControlReceipt.airDispatchWindow(json, sent: sent, received: received),
                      credentials: credentials)
    }

    static func renew(_ credentials: Credentials, session: URLSession) async throws -> Credentials {
        guard VehicleCloudProfile.current != nil, !clientID.isEmpty, !clientSecret.isEmpty else {
            throw Failure.message("当前环境未配置空调服务授权")
        }
        let json = try await postJSON(url: openBase.appendingPathComponent("/oauth/token"),
                                       form: [
                                           ("grant_type", "refresh_token"),
                                           ("refresh_token", credentials.refreshToken),
                                           ("client_id", clientID),
                                           ("client_secret", clientSecret)
                                       ], userAgent: oauthAgent, session: session)
        guard let access = string(json["access_token"]), !access.isEmpty else {
            throw Failure.message("空调授权暂未续期")
        }
        let refresh = string(json["refresh_token"]) ?? ""
        return Credentials(accessToken: access, refreshToken: refresh.isEmpty ? credentials.refreshToken : refresh,
                           expiresAt: Date().timeIntervalSince1970 + boundedLifetime(json["expires_in"]))
    }

    private static func openToken(_ credentials: inout Credentials, inCallToken: String,
                                  session: URLSession) async throws -> String {
        // Only initial authorization runs here. Renewals are scheduled separately.
        if !credentials.accessToken.isEmpty { return credentials.accessToken }
        let generated = try await postRaw(url: openBase.appendingPathComponent("/oauth/api/qrcode/generate"),
                                           form: qrForm(timestamp: Int64(Date().timeIntervalSince1970)),
                                           userAgent: oauthAgent, session: session)
        try requireHTTP(generated.response)
        guard let qrCodeID = generated.response.value(forHTTPHeaderField: "qrcode_id")?.trimmingCharacters(in: .whitespacesAndNewlines),
              !qrCodeID.isEmpty, qrCodeID.count <= 1024 else {
            throw Failure.message("空调授权二维码生成失败")
        }

        let authorized = try await postJSON(url: inCallBase.appendingPathComponent("/oauth/api/qrcode/authorize"),
                                             form: [("token", inCallToken), ("qrcodeId", qrCodeID)],
                                             userAgent: oauthAgent, session: session)
        guard code(authorized) == 0, let authorizationCode = string(authorized["data"]), !authorizationCode.isEmpty else {
            throw Failure.message("空调授权失败")
        }

        let exchanged = try await postJSON(url: openBase.appendingPathComponent("/oauth/token"),
                                            form: [
                                                ("redict_uri", ""),
                                                ("code", authorizationCode),
                                                ("grant_type", "authorization_code"),
                                                ("client_secret", clientSecret),
                                                ("client_id", clientID)
                                            ], userAgent: oauthAgent, session: session)
        guard let access = string(exchanged["access_token"]), !access.isEmpty else {
            throw Failure.message("空调授权凭据换取失败")
        }
        let refresh = string(exchanged["refresh_token"]) ?? ""
        let seconds = boundedLifetime(exchanged["expires_in"])
        credentials = Credentials(accessToken: access, refreshToken: refresh,
                                  expiresAt: Date().timeIntervalSince1970 + seconds)
        return access
    }

    private static func qrForm(timestamp: Int64) -> [(String, String)] {
        // Use one fresh pair per exchange. The signed values and body must match.
        let nonce = UUID().uuidString
        let state = UUID().uuidString
        let signed: [(String, String)] = [
            ("appKey", clientSecret), ("client_id", clientID), ("device_id", qrDeviceID),
            ("nonce", nonce), ("size", "L"), ("state", state),
            ("timestamp", String(timestamp))
        ].sorted { $0.0 < $1.0 }
        let canonical = signed.map { "\($0.0)=\($0.1)&" }.joined()
        let digest = SHA256.hash(data: Data(canonical.utf8))
        let signature = digest.map { String(format: "%02X", $0) }.joined()
        return [
            ("client_id", clientID), ("device_id", qrDeviceID), ("nonce", nonce),
            ("size", "L"), ("state", state), ("timestamp", String(timestamp)),
            ("appCode", appCode), ("sign", signature)
        ]
    }

    private static func postJSON(url: URL, form: [(String, String)], userAgent: String,
                                 session: URLSession) async throws -> [String: Any] {
        let raw = try await postRaw(url: url, form: form, userAgent: userAgent, session: session)
        try requireHTTP(raw.response)
        return try object(raw.data, fallback: "空调服务返回格式错误")
    }

    private static func postRaw(url: URL, form: [(String, String)], userAgent: String,
                                session: URLSession) async throws -> (data: Data, response: HTTPURLResponse) {
        guard let host = url.host, host == openBase.host || host == inCallBase.host else {
            throw Failure.message("空调服务地址无效")
        }
        var request = URLRequest(url: url)
        request.httpMethod = "POST"
        request.timeoutInterval = 25
        request.setValue(userAgent, forHTTPHeaderField: "User-Agent")
        request.setValue("application/x-www-form-urlencoded", forHTTPHeaderField: "Content-Type")
        request.httpBody = form.map { "\(encode($0.0))=\(encode($0.1))" }.joined(separator: "&").data(using: .utf8)
        let (data, response) = try await DiagnosticJournal.shared.exchange(.init(path: url.path)) {
            try await VehicleCloudProfile.data(for: request, session: session)
        }
        guard let http = response as? HTTPURLResponse else { throw Failure.message("空调服务无效响应") }
        return (data, http)
    }

    private static func post(url: URL, body: Data, contentType: String, userAgent: String,
                             headers: [String: String], session: URLSession) async throws -> (Data, HTTPURLResponse) {
        guard let host = url.host, host == openBase.host else { throw Failure.message("空调服务地址无效") }
        var request = URLRequest(url: url)
        request.httpMethod = "POST"
        request.timeoutInterval = 25
        request.setValue(userAgent, forHTTPHeaderField: "User-Agent")
        request.setValue(contentType, forHTTPHeaderField: "Content-Type")
        for (key, value) in headers { request.setValue(value, forHTTPHeaderField: key) }
        request.httpBody = body
        let (data, response) = try await DiagnosticJournal.shared.exchange(.init(path: url.path)) {
            try await VehicleCloudProfile.data(for: request, session: session)
        }
        guard let http = response as? HTTPURLResponse else { throw Failure.message("空调服务无效响应") }
        return (data, http)
    }

    private static func requireHTTP(_ response: HTTPURLResponse) throws {
        guard 200..<300 ~= response.statusCode else {
            throw Failure.message("空调服务请求失败（HTTP \(response.statusCode)）")
        }
    }

    private static func object(_ data: Data, fallback: String) throws -> [String: Any] {
        guard let json = try? JSONSerialization.jsonObject(with: data) as? [String: Any] else {
            throw Failure.message(fallback)
        }
        return json
    }

    private static func code(_ json: [String: Any]) -> Int {
        if let value = json["code"] as? NSNumber { return value.intValue }
        return Int((json["code"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines) ?? "") ?? -1
    }

    private static func boundedLifetime(_ value: Any?) -> TimeInterval {
        let raw = Double(string(value) ?? "") ?? 86_400
        return raw >= 1 && raw <= 31_536_000 ? raw : 86_400
    }

    private static func string(_ value: Any?) -> String? {
        if let value = value as? String { return value }
        if let value = value as? NSNumber { return value.stringValue }
        return nil
    }

    private static func encode(_ value: String) -> String {
        let allowed = CharacterSet(charactersIn: "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-._*")
        return value.addingPercentEncoding(withAllowedCharacters: allowed) ?? value
    }
}
