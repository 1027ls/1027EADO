import Foundation
import CoreFoundation

/// The journal accepts static events or an explicit projection of a cloud response.
final class DiagnosticJournal: @unchecked Sendable {
    #if os(iOS)
    static let shared = DiagnosticJournal(directory: FileManager.default.urls(for: .applicationSupportDirectory,
        in: .userDomainMask)[0].appendingPathComponent("Diagnostics", isDirectory: true))
    #else
    static let shared = DiagnosticJournal(directory: FileManager.default.temporaryDirectory
        .appendingPathComponent(UUID().uuidString, isDirectory: true))
    #endif
    static let limit = 1000

    enum Area: String, Codable, CaseIterable {
        case app = "应用", account = "登录续期", status = "车况", control = "控车", sync = "轨迹同步"
    }
    enum State: String, Codable {
        case response = "返回", info = "信息", begin = "开始", ok = "成功", failed = "失败", stopped = "中断"
        case pending = "待确认", auth = "授权失效", offline = "网络不可用", timeout = "超时"
    }
    struct Entry: Codable, Identifiable {
        let id: UUID
        let time: Date
        let area: Area
        let state: State
        let event: String
        let number: Int?
        var response: String?
        let trace: String?
        var title: String { (trace.map { "[#\($0)] " } ?? "") + detail }
        var detail: String { event + (number.map { " · \($0)" } ?? "") }
    }

    private let queue = DispatchQueue(label: "cn.eado1027.diagnostics", qos: .utility)
    private let directory: URL
    private var file: URL { directory.appendingPathComponent("events.jsonl") }
    private var rowCount: Int?
    private var missedWrites = false
    init(directory: URL) { self.directory = directory }

    func record(_ area: Area, _ event: StaticString, _ state: State = .info, number: Int? = nil) {
        enqueue(area, event.description, state, number: number)
    }

    // Only fixed protocol metadata. No request values, encrypted body or identifiers.
    func engineRequest(extended: Bool) {
        enqueue(.control, extended ? "启动 · 21 款回执兼容" : "启动 · 标准回执", .info,
                response: "v3/control/execute · cmd=OpenEngine · type=OpenEngine · isNev=0 · 单次提交")
    }

    enum ControlFailure: String {
        case verification = "控车验证失败"
        case preparation = "控车准备失败"
        case authorization = "登录凭证已过期，请重新登录"
        case rejected = "指令未受理"
        case failed = "执行失败"
        case timeout = "执行超时"
        case offline = "车辆离线，未确认执行结果"
    }

    func recordAirFailure(opening: Bool, kind: ControlFailure, reason: String?) -> String {
        recordControlFailure(opening ? "开启空调" : "关闭空调", kind: kind, reason: reason)
    }

    /// Only the filtered notice leaves the journal for the popup and combined actions.
    func recordControlFailure(_ action: StaticString, kind: ControlFailure, reason: String?) -> String {
        let state: State
        switch kind {
        case .failed, .rejected, .verification, .preparation: state = .failed
        case .authorization: state = .auth
        case .timeout: state = .timeout
        case .offline: state = .offline
        }
        let prefix = action.description + "：" + kind.rawValue
        let detail: String
        if let text = Self.message(reason) {
            detail = text == "[已过滤]" ? "返回内容已过滤" : text
        } else {
            detail = "引力域未提供具体原因"
        }
        let notice = detail == kind.rawValue || (kind == .authorization && reason == nil)
            ? prefix : prefix + "，" + detail
        enqueue(.control, notice, state)
        return notice
    }

    func recordStowFailure(step: StaticString, reason: String) -> String {
        // Stow may also stop on a local error. Never log arbitrary error descriptions.
        let prefix = (step.description == "关车窗" ? "关窗" : step.description) + "："
        let text = reason.hasPrefix(prefix) ? String(reason.dropFirst(prefix.count)) : reason
        let detail = Self.message(text) ?? "该步骤未完成"
        let notice = "一键收车在「" + step.description + "」停止。" + (detail == "[已过滤]" ? "返回内容已过滤" : detail)
        enqueue(.control, notice, .stopped)
        return notice
    }

    private func enqueue(_ area: Area, _ event: String, _ state: State, number: Int? = nil, response: String? = nil) {
        let row = Entry(id: UUID(), time: Date(), area: area, state: state, event: event, number: number,
                        response: response, trace: Self.operation.map { String($0.uuidString.prefix(8)) })
        queue.async {
            do { try self.append(row) }
            catch { self.missedWrites = true; self.rowCount = nil }
        }
    }

    private func lines() throws -> [Data] {
        do { return try Data(contentsOf: file).split(separator: 10).map { Data($0) } }
        catch let error as CocoaError where error.code == .fileReadNoSuchFile { return [] }
    }

    private func append(_ row: Entry) throws {
        var data = try JSONEncoder().encode(row)
        data.append(10)
        if rowCount == nil || (rowCount ?? 0) >= Self.limit {
            try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
            var folder = directory
            var attributes = URLResourceValues()
            attributes.isExcludedFromBackup = true
            try folder.setResourceValues(attributes)
            let existing = try lines()
            // Trim in batches so a full journal does not rewrite every line for each event.
            let rows = existing.suffix(existing.count >= Self.limit ? 900 : Self.limit - 1)
            var output = Data()
            for line in rows { output.append(line); output.append(10) }
            output.append(data)
            #if os(iOS)
            try output.write(to: file, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
            #else
            try output.write(to: file, options: .atomic)
            #endif
            rowCount = rows.count + 1
        } else {
            let handle = try FileHandle(forWritingTo: file)
            defer { try? handle.close() }
            try handle.seekToEnd()
            try handle.write(contentsOf: data)
            rowCount = (rowCount ?? 0) + 1
        }
    }

    struct Snapshot {
        let entries: [Entry]
        let incomplete: Bool
    }
    func snapshot() async throws -> Snapshot {
        try await withCheckedThrowingContinuation { continuation in
            queue.async {
                do {
                    let rows = try self.lines().suffix(Self.limit)
                    let decoder = JSONDecoder()
                    let entries = rows.compactMap { line -> Entry? in
                        guard var entry = try? decoder.decode(Entry.self, from: line) else { return nil }
                        if let text = entry.response { entry.response = Self.readableResponse(text) }
                        return entry
                    }
                    // Older versions recorded routine lifecycle events. Ignore them only after
                    // counting decoded records so filtering doesn't signal a damaged journal.
                    let visible = entries.filter { entry in
                        !(entry.area == .app && entry.state == .info &&
                          ["进入前台", "进入后台", "后台刷新调度"].contains(entry.event))
                    }
                    continuation.resume(returning: Snapshot(entries: visible,
                        incomplete: self.missedWrites || entries.count != rows.count))
                } catch { continuation.resume(throwing: error) }
            }
        }
    }

    func clear() async throws {
        try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<Void, Error>) in
            queue.async {
                do {
                    do { try FileManager.default.removeItem(at: self.file) }
                    catch let error as CocoaError where error.code == .fileNoSuchFile { }
                    self.rowCount = nil
                    self.missedWrites = false
                    continuation.resume()
                } catch { continuation.resume(throwing: error) }
            }
        }
    }

    static func report(_ entries: [Entry], incomplete: Bool) -> String {
        let formatter = ISO8601DateFormatter()
        formatter.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        formatter.timeZone = .current
        let version = Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "-"
        let build = Bundle.main.object(forInfoDictionaryKey: "CFBundleVersion") as? String ?? "-"
        var lines = ["1027EADO \(version) (\(build)) | \(ProcessInfo.processInfo.operatingSystemVersionString)",
                     "导出时间 \(formatter.string(from: Date())) | \(entries.count) 条"]
        if incomplete { lines.append("部分记录未能保存或读取") }
        for entry in entries {
            lines.append("\(formatter.string(from: entry.time)) [\(entry.area.rawValue)] [\(entry.state.rawValue)] \(entry.title)")
            if let response = entry.response { lines.append("    ↳ " + response) }
        }
        return lines.joined(separator: "\n") + "\n"
    }
}

extension DiagnosticJournal {
    // The identifier is generated locally and is unrelated to cloud task IDs.
    @TaskLocal static var operation: UUID?

    enum Endpoint: String {
        case sms = "申请验证码", login = "账号登录", renew = "登录续期", cars = "车辆列表"
        case status = "车况", location = "定位", media = "照片列表", history = "操作记录"
        case verification = "控车验证", key = "控车准备", dispatch = "指令提交", receipt = "执行回执"
        case airCode = "空调授权准备", airGrant = "空调授权", airToken = "空调凭证", air = "空调指令"
        case unknown = "其他响应"

        init(path: String) {
            switch path.split(separator: "/").last {
            case "sendAuthcode": self = .sms
            case "stageOne": self = .login
            case "refresh_token": self = .renew
            case "cars": self = .cars
            case "data": self = .status
            case "getCarLocation": self = .location
            case "getMediaFilesByUserIdAndCarId": self = .media
            case "getControlActionHistory": self = .history
            case "createPinVerifyCode": self = .verification
            case "key": self = .key
            case "execute": self = .dispatch
            case "getControlInfo": self = .receipt
            case "generate": self = .airCode
            case "authorize": self = .airGrant
            case "token": self = .airToken
            case "openAir", "closeAir": self = .air
            default: self = .unknown
            }
        }

        var area: Area {
            switch self {
            case .sms, .login, .renew, .cars, .airCode, .airGrant, .airToken: .account
            case .status, .location, .media: .status
            case .unknown: .app
            default: .control
            }
        }
    }

    func exchange(_ endpoint: Endpoint, attempt: Int? = nil,
                  send: () async throws -> (Data, URLResponse)) async rethrows -> (Data, URLResponse) {
        let start = DispatchTime.now().uptimeNanoseconds
        let prefix = "引力域 · " + endpoint.rawValue + (attempt.map { " · 第\($0)次" } ?? "")
        func elapsed() -> String { "\((DispatchTime.now().uptimeNanoseconds - start) / 1_000_000) ms" }
        do {
            let result = try await send()
            let status = (result.1 as? HTTPURLResponse)?.statusCode
            let label = status.map { "HTTP \($0)" } ?? "无 HTTP 状态"
            let event = "\(prefix) · \(label) · \(elapsed())"
            let response = Self.summary(endpoint, result.0)
            enqueue(endpoint.area, event, status.map { (200...299).contains($0) } == true ? .response : .failed,
                    response: response)
            return result
        } catch {
            let code = (error as? URLError)?.errorCode
            let state: State = error is CancellationError || code == NSURLErrorCancelled ? .stopped :
                (code == NSURLErrorTimedOut ? .timeout : .failed)
            enqueue(endpoint.area, "\(prefix) · 未收到响应 · \(elapsed())", state, number: code)
            throw error
        }
    }

    private typealias Object = [String: Any]
    private static let messageKeys = ["msg", "message", "error", "error_description", "status_msg",
                                      "handleStatusDesc", "resultDesc", "statusDesc", "reason",
                                      "handleRemark", "remark", "errorMsg", "errorMessage"]
    private static let codeKeys = ["code", "status_code", "statusCode", "resultCode", "errorCode"]
    private static let knownWords: Set<String> = [
        "invalid_grant", "invalid_request", "invalid_client", "invalid_token", "unauthorized", "forbidden",
        "completed", "failed", "runfailure", "timeout", "offline", "initialized", "running", "runing",
        "online", "success", "successful", "fail", "error", "ok", "access_denied", "server_error",
        "pending", "accepted", "true", "false", "bad request", "internal server error", "token expired"
    ]

    private static let gb18030 = String.Encoding(rawValue:
        CFStringConvertEncodingToNSStringEncoding(UInt32(CFStringEncodings.GB_18030_2000.rawValue)))

    // Some gateway messages are UTF-8 bytes read as GBK, Latin-1 or Windows-1252.
    // Never replace undecodable bytes or touch identifiers, timestamps or control decisions.
    static func decodedMessage(_ raw: String) -> String {
        guard raw.utf8.count <= 1200, raw.utf8.contains(where: { $0 >= 128 }) else { return raw }
        let latin = raw.unicodeScalars.contains { (0x80...0xff).contains($0.value) }
        let encodings: [String.Encoding] = latin ? [.isoLatin1, .windowsCP1252, gb18030] : [gb18030]
        for encoding in encodings {
            guard let bytes = raw.data(using: encoding, allowLossyConversion: false),
                  let candidate = String(data: bytes, encoding: .utf8),
                  candidate != raw, candidate.count < raw.count,
                  candidate.range(of: #"\p{Han}"#, options: .regularExpression) != nil,
                  !candidate.contains("\u{fffd}") else { continue }
            // An intact Chinese phrase should never be guessed at from a replacement character.
            if encoding == gb18030 {
                guard raw.range(of: #"[鎴鎿杞绂闂鐨缁鍙鍔鏌寮绔绉寰绠鈥绯绛绗瀹绾杩鎸浣鐧閿璇鍒宸鏈鍚澶姛鍐娌鎺璁鍩鏁閫鑾鍏璇濞]|[\uE000-\uF8FF]"#, options: .regularExpression) != nil
                    || candidate.range(of: "成功|失败|超时|车辆|操作|执行|指令|请求|系统|登录|授权|网络|服务|错误|验证码|离线|车门|车窗|空调|过期|异常|无效", options: .regularExpression) != nil
                else { continue }
            }
            return candidate
        }
        return raw
    }

    // Repair the already-redacted entries from build 376 in memory. Do not rewrite the journal.
    private static func readableResponse(_ text: String) -> String {
        guard text.hasPrefix("{"), text.utf8.contains(where: { $0 >= 128 }),
              let object = try? JSONSerialization.jsonObject(with: Data(text.utf8)) as? Object else { return text }
        var changed = false
        func repair(_ value: Any) -> Any {
            if let rows = value as? [Object] { return rows.map { repair($0) } }
            guard var row = value as? Object else { return value }
            for key in messageKeys + ["handleStatus", "status", "result"] {
                guard let old = row[key] as? String, decodedMessage(old) != old else { continue }
                row[key] = message(old)
                changed = true
            }
            if let nested = row["data"] { row["data"] = repair(nested) }
            return row
        }
        let output = repair(object)
        guard changed, let bytes = try? JSONSerialization.data(withJSONObject: output, options: .sortedKeys)
        else { return text }
        return String(decoding: bytes, as: UTF8.self)
    }

    // Never serialize arbitrary text from a service. Preserve ordinary Chinese status messages;
    // withhold values containing embedded identifiers, coordinates, URLs or arbitrary Latin tokens.
    private static func message(_ value: Any?) -> String? {
        guard let raw = value as? String else { return nil }
        let value = decodedMessage(raw).trimmingCharacters(in: .whitespacesAndNewlines)
        guard !value.isEmpty else { return nil }
        if knownWords.contains(value.lowercased()) { return value }
        guard value.utf8.count <= 600 else { return "[已过滤]" }
        let normalized = value.replacingOccurrences(of: "(?i)token *(?=已?过期|已?失效|无效)", with: "凭证", options: .regularExpression)
            .replacingOccurrences(of: "(?i)T-?BOX|PIN码|GPS|APP", with: "服务", options: .regularExpression)
        guard normalized.range(of: #"^[\p{Han}，。！？、：；（）()「」【】“” \-!?,.0-9]+$"#, options: .regularExpression) != nil,
              normalized.range(of: #"\d{4}|[0-9][.][0-9]|地址|经度|纬度|车牌|手机号|姓名|联系[人电]|身份证|验证码[为是：]|密码[为是：]|控车码[为是：]|位于|位置[为是：]|[路街巷弄村镇县][0-9一二三四五六七八九十]|小区|省.+市|[市区].+[路街道巷]|[0-9]号楼"#, options: .regularExpression) == nil,
              normalized.filter({ $0.isNumber }).count < 4,
              normalized.range(of: #"\p{Han}"#, options: .regularExpression) != nil
        else { return "[已过滤]" }
        return value
    }

    private static func fields(_ obj: Object, receipt: Bool) -> Object {
        var out: Object = [:]
        for key in codeKeys {
            guard let value = obj[key] else { continue }
            let raw = String(describing: value)
            if value is NSNumber || value is String, raw.range(of: #"^-?[0-9]{1,6}$"#, options: .regularExpression) != nil { out[key] = value }
            else { out[key] = message(value) ?? "[已过滤]" }
        }
        for key in messageKeys { out[key] = message(obj[key]) }
        if receipt {
            for key in ["handleStatus", "status", "result"] {
                if let text = obj[key] as? String, knownWords.contains(text.lowercased()) { out[key] = text }
                else if let number = obj[key] as? NSNumber, abs(number.doubleValue) <= 999 { out[key] = number }
                else if obj[key] != nil { out[key] = message(obj[key]) ?? "[已过滤]" }
            }
            for key in ["cmd", "tboxCmd"] {
                if let cmd = obj[key] as? String, ["lockdoor", "unlockdoor", "openwindow", "windowslit",
                    "closewindow", "skywindowliftup", "opendormer", "closedormer", "openengine",
                    "closeengine", "flashlight", "remotesearchcar", "openair", "closeair", "photograph",
                    "querycarstatus", "getcarstatus"].contains(cmd.lowercased()) { out[key] = cmd }
            }
            if obj.keys.contains(where: { ["taskid", "task_id"].contains($0.lowercased()) }) {
                out["taskId"] = "[已隐藏]"
            }
        }
        return out
    }

    private static func vehicle(_ obj: Object) -> Object {
        var out: Object = [:]
        for key in ["online", "isOnline", "engineStatus", "locked", "doorLockStatus", "driverDoorLock",
                    "passengerDoorLock", "leftRearDoorLock", "rightRearDoorLock", "acOn", "airConditionStatus",
                    "acTemp", "airConditionTemperature", "vehicleTemperature", "environmentalTemp",
                    "voltage", "batteryVoltage", "remainingFuel", "remainedOilMile", "speed", "vehicleSpeed"] {
            if let value = obj[key], let n = Double(String(describing: value)), (-100...1500).contains(n) {
                out[key] = n
            }
        }
        // Record only reported switch states. Do not infer the cause of a start failure.
        for key in ["driverDoorStatus", "passengerDoorStatus", "leftRearDoorStatus", "rightRearDoorStatus",
                    "hoodStatus", "engineHoodStatus", "bonnetStatus", "trunkStatus", "trunkLock", "gearStatus",
                    "handBrakeStatus", "powerStatus", "ignitionStatus"] {
            if let value = obj[key], let n = Int(String(describing: value)), (0...20).contains(n) { out[key] = n }
        }
        if let air = obj["air"] as? Object {
            var values: Object = [:]
            for key in ["status", "temperature"] {
                if let value = air[key], let n = Double(String(describing: value)), (-50...100).contains(n) {
                    values[key] = n
                }
            }
            out["air"] = values
        }
        out.merge(times(obj)) { old, _ in old }
        return out
    }

    private static func times(_ obj: Object) -> Object {
        var out: Object = [:]
        for key in ["terminalTime", "checkTime", "cmdSendTime", "handleTime"] {
            if let text = obj[key] as? String,
               text.range(of: #"^[0-9]{4}-[0-9]{2}-[0-9]{2}[ T][0-9]{2}:[0-9]{2}:[0-9]{2}(\.[0-9]{1,3})?Z?$"#, options: .regularExpression) != nil {
                out[key] = text
            }
        }
        return out
    }

    private static func summary(_ endpoint: Endpoint, _ data: Data) -> String {
        if endpoint == .airCode { return "授权响应内容已隐藏" }
        guard !data.isEmpty else { return "响应体为空" }
        guard data.count <= 2_097_152 else { return "响应过大，已省略" }
        guard let json = try? JSONSerialization.jsonObject(with: data) as? Object else {
            return "非 JSON 对象，已省略"
        }
        let receipt = [.dispatch, .receipt, .air, .history].contains(endpoint)
        var result = fields(json, receipt: receipt)
        if receipt { result.merge(times(json)) { current, _ in current } }
        let object = json["data"] as? Object
        if let rows = json["data"] as? [Any] ?? object?["list"] as? [Any] ??
            object?["records"] as? [Any] ?? object?["data"] as? [Any] {
            result["count"] = rows.count
            if endpoint == .history {
                result["data"] = rows.prefix(20).compactMap { item -> Object? in
                    guard let row = item as? Object else { return nil }
                    var projected = fields(row, receipt: true)
                    projected.merge(times(row)) { old, _ in old }
                    return projected
                }
            }
        } else if let object, receipt || endpoint == .status {
            var projected = fields(object, receipt: receipt)
            if receipt { projected.merge(times(object)) { old, _ in old } }
            if endpoint == .status { projected.merge(vehicle(object)) { old, _ in old } }
            result["data"] = projected
        } else if json["data"] is NSNull { result["data"] = NSNull() }
        if result.isEmpty { return "无可展示的响应字段" }
        guard let bytes = try? JSONSerialization.data(withJSONObject: result, options: [.sortedKeys]),
              let text = String(data: bytes, encoding: .utf8) else { return "响应解析失败" }
        return String(text.prefix(6000)) + (text.count > 6000 ? "…[截断]" : "")
    }
}
