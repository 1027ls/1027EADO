import CoreFoundation
import Foundation

struct VehicleStatus: Codable, Equatable {
    var carName = "我的长安"
    var fuel = 0
    var range = 0
    var odometer = 0.0
    var outsideTemperature = 0
    var insideTemperature = 0
    var voltage = 0.0
    var locked = false
    var airConditioningOn = false
    var airTemperature = "26"
    var online = false
    var speed = 0.0
    var latitude = 0.0
    var longitude = 0.0
    var updatedAt = Date.distantPast
    var seriesCode: String?
    var averageFuelConsumption: Double?
    var terminalTime: Date?
    var reportedOnline: Bool?
    var modelPose: VehicleModelPose?
    var engineStatusRaw: Int?
    var engineStatusReportedAt: Date?
    var tirePressures: TirePressures?

    // In the archived official app, 2 means running. Missing/stale data and
    // all other numeric values are not proof of ignition OFF.
    func hasFreshEngineRunningEvidence(now: Date = Date()) -> Bool {
        guard engineStatusRaw == 2, reportedOnline != false,
              let sample = engineStatusReportedAt ?? terminalTime else { return false }
        return (-30...180).contains(now.timeIntervalSince(sample))
    }

    var connectionState: Bool? {
        if let terminalTime {
            let age = Date().timeIntervalSince(terminalTime)
            if age >= -60 { return age < 180 }
        }
        return reportedOnline
    }
}

/// Account/vehicle-scoped update taken directly from a successful terminal
/// response. A missing flag, checkTime, or request time is not ignition.
struct DrivingIgnitionObservation: Equatable {
    let scope: String
    let observedAt: Date

    init?(scope: String, status: VehicleStatus, now: Date) {
        guard status.engineStatusRaw == 2, status.reportedOnline != false,
              let time = status.terminalTime,
              status.engineStatusReportedAt.map({ $0 == time }) ?? true else { return nil }
        self.scope = scope
        self.observedAt = time
        guard isFresh(at: now) else { return nil }
    }

    func isFresh(at now: Date) -> Bool {
        (-5..<IgnitionMonitoringPolicy.runningEvidenceLifetime).contains(now.timeIntervalSince(observedAt))
    }
}

/// End time of a saved car recording for the currently bound vehicle.
struct DrivingTripEndObservation: Equatable {
    let scope: String
    let observedAt: Date
}

/// Scheduling evidence for the separate, foreground ignition monitor. A
/// repeated response may use its original lease, but receipt time never
/// refreshes that lease or establishes a new one.
struct IgnitionMonitoringPolicy {
    static let idleInterval: TimeInterval = 300
    static let runningInterval: TimeInterval = 25
    static let runningEvidenceLifetime: TimeInterval = 60

    private var newestObservation: Date?
    private(set) var runningUntil: Date?

    func isRunning(at now: Date) -> Bool {
        runningUntil.map { now < $0 } ?? false
    }

    mutating func loseRunningEvidence() {
        runningUntil = nil
    }

    @discardableResult
    mutating func observe(_ status: VehicleStatus, now: Date) -> Bool {
        guard status.reportedOnline != false, let observedAt = status.terminalTime,
              status.engineStatusReportedAt.map({ $0 == observedAt }) ?? true,
              (-5..<Self.runningEvidenceLifetime).contains(now.timeIntervalSince(observedAt)) else {
            loseRunningEvidence()
            return false
        }
        if let newestObservation, observedAt < newestObservation {
            loseRunningEvidence()
            return false
        }
        let isNew = newestObservation != observedAt
        newestObservation = observedAt
        guard status.engineStatusRaw == 2 else {
            // This cannot prove OFF; it only ends the fast-polling lease.
            loseRunningEvidence()
            return false
        }
        if isNew { runningUntil = observedAt.addingTimeInterval(Self.runningEvidenceLifetime) }
        return isRunning(at: now)
    }

    static func shouldPause(voltage: Double?, below threshold: Double) -> Bool {
        guard let voltage, (6...16).contains(voltage) else { return false }
        return voltage < threshold
    }
}

struct TirePressures: Codable, Equatable {
    let leftFront: Double?
    let rightFront: Double?
    let leftRear: Double?
    let rightRear: Double?

    /// These fields are kPa. Do not manufacture values from a general TPMS
    /// status flag, assume a unit conversion, or display a missing zero as data.
    init?(vehicleData: [String: Any]) {
        func pressure(_ short: String, _ long: String) -> Double? {
            for key in [short, long] {
                let raw = vehicleData[key]
                let value: Double?
                if let text = raw as? String {
                    value = Double(text.trimmingCharacters(in: .whitespacesAndNewlines))
                } else {
                    value = (raw as? NSNumber)?.doubleValue
                }
                if let value, value.isFinite, (10...600).contains(value) { return value }
            }
            return nil
        }
        leftFront = pressure("lfTyrePressure", "leftFrontTyrePressure")
        rightFront = pressure("rfTyrePressure", "rightFrontTyrePressure")
        leftRear = pressure("lrTyrePressure", "leftRearTyrePressure")
        rightRear = pressure("rrTyrePressure", "rightRearTyrePressure")
        if [leftFront, rightFront, leftRear, rightRear].allSatisfy({ $0 == nil }) { return nil }
    }
}

struct VehicleModelPose: Codable, Equatable {
    let parts: [String: Bool]

    init(vehicleData: [String: Any]) {
        let keys = ["leftFrontDoor", "rightFrontDoor", "leftRearDoor", "rightRearDoor",
                    "diverWindow", "passengerWindow", "leftRearWindow", "rightRearWindow",
                    "sunroof", "trunk"]
        var values: [String: Bool] = [:]
        for key in keys {
            if let number = vehicleData[key] as? NSNumber, [0, 1].contains(number.doubleValue) {
                values[key] = number.intValue == 1
            } else if let raw = vehicleData[key] as? String {
                switch raw.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() {
                case "1", "true": values[key] = true
                case "0", "false": values[key] = false
                default: break
                }
            }
        }
        parts = values
    }
}

struct Vehicle: Identifiable, Codable, Equatable {
    let id: String
    let name: String
    let seriesName: String
}

struct RemotePhoto: Identifiable, Equatable {
    let id: String
    let url: URL?
    let createdAt: String
    let direction: String
}

/// A single server-side remote-control history row.
/// The list is deliberately capped by APIClient at twenty rows so this model
/// stays small and is safe to render in the settings sheet.
struct VehicleOperationRecord: Identifiable, Codable, Equatable {
    let id: String
    let command: String
    let title: String
    let occurredAt: String
    let status: String
    let detail: String?

    var symbol: String {
        VehicleCommand(rawValue: command)?.symbol ?? "clock.arrow.circlepath"
    }

    var isSuccess: Bool {
        let value = status.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        return ["1", "成功", "完成", "success", "succeed", "succeeded", "completed", "complete"].contains(value)
    }
}

enum VehicleOperationHistory {
    typealias Row = [String: Any]
    static let firstPage = 0

    static func formatter() -> DateFormatter {
        let formatter = DateFormatter()
        formatter.calendar = Calendar(identifier: .gregorian)
        formatter.locale = Locale(identifier: "en_US_POSIX")
        formatter.timeZone = TimeZone(identifier: "Asia/Shanghai")
        formatter.dateFormat = "yyyy-MM-dd HH:mm:ss"
        return formatter
    }

    static func rows(_ json: Row) -> [Row]? {
        if let rows = json["data"] as? [Row] { return rows }
        guard let data = json["data"] as? Row else { return nil }
        return (data["data"] as? [Row]) ?? (data["list"] as? [Row]) ?? (data["records"] as? [Row])
    }

    private static func string(_ value: Any?) -> String? {
        guard let value, !(value is NSNull), value is String || value is NSNumber else { return nil }
        let text = String(describing: value).trimmingCharacters(in: .whitespacesAndNewlines)
        return text.isEmpty || text.lowercased() == "null" ? nil : text
    }

    static func sentTime(_ row: Row, using formatter: DateFormatter) -> Date? {
        guard let raw = string(row["cmdSendTime"]) else { return nil }
        let parts = raw.split(separator: ".", maxSplits: 1, omittingEmptySubsequences: false)
        guard parts.count == 1 || (!parts[1].isEmpty && parts[1].allSatisfy(\.isNumber)),
              let date = formatter.date(from: String(parts[0])),
              formatter.string(from: date) == parts[0] else { return nil }
        return date
    }

    private static func label(_ raw: String) -> String? {
        let key = raw.lowercased()
        if let command = VehicleCommand.allCases.first(where: { $0.rawValue.lowercased() == key }) {
            return command.title
        }
        switch key {
        case "openaircondition", "openac": return "开启空调"
        case "closeaircondition", "closeac": return "关闭空调"
        case "photograph": return "车外拍照"
        case "querycarstatus", "getcarstatus", "queryvehiclestatus", "getvehiclestatus",
             "querycarstate", "querycarinfo", "查询车况", "车况查询": return "查询车况"
        default: return nil
        }
    }

    private static func status(_ raw: String) -> String {
        switch raw.lowercased() {
        case "timeout", "timedout", "超时": return "超时"
        case "offline": return "离线"
        case "1", "success", "succeed", "succeeded", "completed", "complete", "成功", "完成": return "成功"
        case "0", "fail", "failed", "failure", "runfailure", "error", "失败": return "失败"
        case "2", "initialized", "pending", "processing", "runing", "running", "执行中": return "执行中"
        default: return raw
        }
    }

    static func records(_ rows: [Row], carID: String, limit: Int) -> [VehicleOperationRecord] {
        let clock = formatter()
        var entries: [(Date, VehicleOperationRecord)] = []
        for (index, row) in rows.enumerated() {
            if let id = string(row["carId"]), id != carID { continue }
            func first(_ keys: [String]) -> String? { keys.lazy.compactMap { string(row[$0]) }.first }
            let names = ["tboxCmd", "cmd", "command", "tboxCmdName", "cmdName", "actionName", "action"]
                .compactMap { string(row[$0]) }
            let raw = names.first ?? ""
            let title = names.lazy.compactMap(label).first
                ?? first(["tboxCmdName", "cmdName", "actionName", "action"])
                ?? (raw.isEmpty ? "其他远程操作" : "远程操作 · " + String(raw.prefix(32)))
            let date = sentTime(row, using: clock)
            let time = date.map { clock.string(from: $0) }
                ?? first(["cmdSendTime", "createTime", "time", "handleTime", "operateTime"])
            let state = status(first(["handleStatus", "handleStatusDesc", "statusDesc", "status", "result"]) ?? "未知")
            let detail = first(["resultDesc", "message", "msg", "remark", "handleRemark", "handleStatusDesc"])
            let record = VehicleOperationRecord(
                id: (first(["id", "recordId", "taskId"]) ?? "row") + "-\(index)",
                command: raw, title: title, occurredAt: time ?? "时间未知",
                status: state, detail: detail == state ? nil : detail)
            entries.append((date ?? time.flatMap { clock.date(from: $0) } ?? .distantPast, record))
        }
        return entries.sorted { $0.0 > $1.0 }.prefix(max(0, min(limit, 20))).map(\.1)
    }
}

struct TripRecord: Identifiable, Equatable, Codable {
    let id: String
    let historyID: String?
    let startedAt: Date?
    let endedAt: Date?
    let distance: Double
    let reportedMinutes: Double?
    let reportedAverageFuel: Double?
    let fuelUsedLiters: Double?
    let startAddress: String?
    let endAddress: String?
    let averageSpeedKmh: Double?
    let confirmedFlameoutAt: Date?

    init(id: String, historyID: String?, startedAt: Date?, endedAt: Date?,
         distance: Double, reportedMinutes: Double?, reportedAverageFuel: Double?,
         fuelUsedLiters: Double?, startAddress: String?, endAddress: String?,
         averageSpeedKmh: Double?, confirmedFlameoutAt: Date? = nil) {
        self.id = id
        self.historyID = historyID
        self.startedAt = startedAt
        self.endedAt = endedAt
        self.distance = distance
        self.reportedMinutes = reportedMinutes
        self.reportedAverageFuel = reportedAverageFuel
        self.fuelUsedLiters = fuelUsedLiters
        self.startAddress = startAddress
        self.endAddress = endAddress
        self.averageSpeedKmh = averageSpeedKmh
        self.confirmedFlameoutAt = confirmedFlameoutAt
    }

    var durationSeconds: Int? {
        if let reportedMinutes, (0.0...10_080.0).contains(reportedMinutes), reportedMinutes > 0 {
            return Int((reportedMinutes * 60).rounded())
        }
        guard let startedAt, let endedAt else { return nil }
        let elapsed = endedAt.timeIntervalSince(startedAt)
        guard elapsed > 0 else { return nil }
        return Int(elapsed)
    }

    var durationText: String {
        guard let seconds = durationSeconds else { return "时长未知" }
        if seconds < 60 { return "不到 1 分钟" }
        let minutes = seconds / 60
        if minutes < 60 { return "\(minutes) 分钟" }
        return minutes % 60 == 0 ? "\(minutes / 60) 小时" : "\(minutes / 60) 小时 \(minutes % 60) 分钟"
    }

    var timeRangeText: String {
        (startedAt.map(TripDateCodec.timestamp) ?? "--") + "  →  " +
            (endedAt.map(TripDateCodec.timestamp) ?? "--")
    }

    var averageFuelText: String {
        if let reportedAverageFuel, reportedAverageFuel.isFinite, reportedAverageFuel > 0 {
            return String(format: "%.1f L/100 km", reportedAverageFuel)
        }
        guard distance.isFinite, distance > 0, let fuelUsedLiters,
              fuelUsedLiters.isFinite, fuelUsedLiters > 0 else { return "未提供" }
        let estimate = fuelUsedLiters / distance * 100
        guard estimate.isFinite else { return "未提供" }
        return String(format: "约 %.1f L/100 km", estimate)
    }

    var averageSpeedText: String {
        guard let averageSpeedKmh, averageSpeedKmh.isFinite, averageSpeedKmh >= 0 else { return "未提供" }
        return String(format: "%.1f km/h", averageSpeedKmh)
    }

    static func cleanAddress(_ address: String?) -> String? {
        guard let value = address?.trimmingCharacters(in: .whitespacesAndNewlines),
              !value.isEmpty, !["null", "<null>", "--", "-"].contains(value.lowercased()) else { return nil }
        return value
    }
}

// The server's timezone-less timestamps are China local time, regardless of phone settings.
struct TripDateCodec {
    static let timeZone = TimeZone(identifier: "Asia/Shanghai")!
    private static let fullTime = makeFormatter("yyyy-MM-dd HH:mm:ss")
    private let localFormats = ["yyyy-MM-dd HH:mm:ss.SSS", "yyyy-MM-dd HH:mm", "yyyy/MM/dd HH:mm:ss"].map(makeFormatter)
    private let zoned = ISO8601DateFormatter()
    private let zonedFractional: ISO8601DateFormatter = {
        let formatter = ISO8601DateFormatter()
        formatter.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        return formatter
    }()

    func parse(_ raw: String) -> Date? {
        let value = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        // Do not treat a date without a clock time as the start/end of a drive.
        if let number = Double(value), number.isFinite {
            let seconds = number >= 1_000_000_000_000 ? number / 1000 : number
            if (946_684_800..<4_102_444_800).contains(seconds) {
                return Date(timeIntervalSince1970: seconds)
            }
        }
        guard value.count >= 16 else { return nil }
        if let date = zoned.date(from: value) ?? zonedFractional.date(from: value) { return date }
        let local = value.replacingOccurrences(of: "T", with: " ")
        return Self.fullTime.date(from: local) ?? localFormats.lazy.compactMap { $0.date(from: local) }.first
    }

    // Call only for the archived row's explicit flameoutTime field.
    func parseFlameout(_ raw: String, after start: Date?, now: Date = Date()) -> Date? {
        guard let start, let sample = parse(raw), sample > start,
              sample <= now.addingTimeInterval(60) else { return nil }
        return sample
    }

    static func timestamp(_ date: Date) -> String { fullTime.string(from: date) }

    private static func makeFormatter(_ format: String) -> DateFormatter {
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier: "en_US_POSIX")
        formatter.calendar = Calendar(identifier: .gregorian)
        formatter.timeZone = timeZone
        formatter.dateFormat = format
        return formatter
    }
}

struct TrackPoint: Equatable {
    let latitude: Double
    let longitude: Double

    static func decode(_ value: Any?) throws -> [TrackPoint] {
        guard let value, !(value is NSNull) else { return [] }
        let json: Any
        if let encoded = value as? String {
            let trimmed = encoded.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !trimmed.isEmpty, trimmed != "null" else { return [] }
            json = try JSONSerialization.jsonObject(with: Data(trimmed.utf8))
        } else {
            json = value
        }
        guard let rows = json as? [Any] else { throw CocoaError(.fileReadCorruptFile) }
        func number(_ value: Any) -> Double? {
            if let string = value as? String { return Double(string.trimmingCharacters(in: .whitespacesAndNewlines)) }
            return (value as? NSNumber)?.doubleValue
        }
        var points: [TrackPoint] = []
        for case let pair as [Any] in rows {
            guard pair.count >= 2, let longitude = number(pair[0]), let latitude = number(pair[1]),
                  (-180...180).contains(longitude), (-90...90).contains(latitude),
                  longitude != 0 || latitude != 0 else { continue }
            let point = TrackPoint(latitude: latitude, longitude: longitude)
            if point != points.last { points.append(point) }
        }
        guard rows.isEmpty || !points.isEmpty else { throw CocoaError(.fileReadCorruptFile) }
        return points
    }
}

enum VehicleCommand: String, CaseIterable, Identifiable {
    case unlock = "UnLockDoor"
    case lock = "LockDoor"
    case openWindow = "OpenWindow"
    case windowSlit = "WindowSlit"
    case closeWindow = "CloseWindow"
    case liftSunroof = "SkyWindowLiftUp"
    case openSunroof = "OpenDormer"
    case closeSunroof = "CloseDormer"
    case startEngine = "OpenEngine"
    case stopEngine = "CloseEngine"
    case flash = "FlashLight"
    case findCar = "RemoteSearchCar"
    case openAir = "openAir"
    case closeAir = "closeAir"

    var id: String { rawValue }
    var title: String {
        switch self {
        case .unlock: "解锁"; case .lock: "锁车"
        case .openWindow: "开窗"; case .windowSlit: "车窗留缝"; case .closeWindow: "关窗"
        case .liftSunroof: "天窗翘起"; case .openSunroof: "开天窗"; case .closeSunroof: "关天窗"
        case .startEngine: "启动"; case .stopEngine: "熄火"
        case .flash: "闪灯"; case .findCar: "寻车"
        case .openAir: "开启空调"; case .closeAir: "关闭空调"
        }
    }
    var symbol: String {
        switch self {
        case .unlock: "lock.open.fill"; case .lock: "lock.fill"
        case .startEngine, .stopEngine: "power"
        case .flash: "light.beacon.max.fill"; case .findCar: "car.side.fill"
        case .openAir, .closeAir: "fanblades.fill"
        case .openWindow, .windowSlit, .closeWindow: "rectangle.split.3x1"
        default: "sunroof"
        }
    }
    var requiresAuthentication: Bool { true }
	var requiresControlPIN: Bool { self != .openAir && self != .closeAir }

    fileprivate var alreadyClosedMessage: String? {
        switch self {
        case .closeWindow: "车辆当前已处于关闭车窗状态"
        case .closeSunroof: "车辆当前已处于关闭天窗状态"
        default: nil
        }
    }
}

// iOS allows a single pending app refresh. Keep credential maintenance
// independent of vehicle polling and schedule the earlier of the two dates.
enum LoginMaintenance {
    static func due(expires: TimeInterval, retryAfter: Date?) -> Date {
        let renewal = Date(timeIntervalSince1970: expires - 15 * 60)
        return max(renewal, retryAfter ?? .distantPast)
    }

    static func next(renewal: Date?, vehicle: Date?) -> Date? {
        [renewal, vehicle].compactMap { $0 }.min()
    }
}

// Only the receipt reader is different. Never select a command using a display
// name, a decorative model, or a previous account's choice.
enum EngineReceiptPolicy {
    static let preference = "control.extendedEngineReceiptScope"

    static func enabled(command: String, scope: String?, selected: String) -> Bool {
        command == VehicleCommand.startEngine.rawValue && !selected.isEmpty && scope == selected
    }

    static func waitSeconds(extended: Bool, pending: Int, stowRoof: Bool) -> Int {
        if stowRoof { return 30 }
        return extended && pending > 0 ? 90 : 20
    }
}

enum VehicleControlOutcome: Equatable {
    case completed
    case alreadyClosed
    case accepted
    case unconfirmed
    case awaitingDoorReceipt
    case unmatchedDoorReceipt
    case unavailableDoorReceipt

    var message: String {
        switch self {
        case .completed: "指令执行成功"
        case .alreadyClosed: "车辆确认此前已关闭"
        case .accepted: "指令已下发，服务端未返回可用的任务编号"
        case .unconfirmed: "执行结果未确认，请先核对实际车况，避免重复操作"
        case .awaitingDoorReceipt: "指令已受理，尚未收到最终结果。请核实车门状态"
        case .unmatchedDoorReceipt: "未找到与本次门锁指令匹配的回执。请核实车门状态"
        case .unavailableDoorReceipt: "回执查询暂不可用。请核实车门状态"
        }
    }

    func receiptText(for command: VehicleCommand) -> String {
        switch self {
        case .completed: return "\(command.title)成功"
        case .accepted: return "\(command.title)指令已受理，尚未确认执行结果。请核对车况。"
        default: return "\(command.title)：\(message)"
        }
    }

    func modelFeedback(for command: VehicleCommand, refreshWarning: String? = nil) -> VehicleModelFeedback? {
        self == .completed ? VehicleModelFeedback(command: command, refreshWarning: refreshWarning) : nil
    }
}

/// A request acknowledgement is not an action receipt. Stow may also advance
/// after the server explicitly confirms that this close action is redundant.
enum VehicleControlReceipt {
    enum AirResult: Equatable {
        case completed, failed(String?), timeout(String?), offline(String?), waiting, missingID, unavailable, expired
    }

    // Only inspect the matched receipt or the direct response, never a neighbouring history row.
    static func failureReason(_ response: [String: Any]) -> String? {
        let objects = [response["data"] as? [String: Any] ?? [:], response]
        let generic = ["成功", "操作成功", "执行成功", "指令执行成功", "请求成功", "提交成功", "已受理",
                       "失败", "操作失败", "执行失败", "指令执行失败", "超时", "离线", "请求失败",
                       "车辆返回执行失败", "指令执行超时", "执行超时", "指令发送失败", "指令未受理",
                       "ok", "success", "completed", "failed", "failure", "runfailure", "timeout", "offline", "null"]
        for key in ["resultDesc", "handleStatusDesc", "reason", "statusDesc", "error_description",
                    "handleRemark", "remark", "errorMsg", "errorMessage", "message", "msg", "status_msg", "error"] {
            for object in objects {
                guard let raw = object[key] as? String else { continue }
                let note = raw.trimmingCharacters(in: .whitespacesAndNewlines)
                let normalized = note.lowercased().trimmingCharacters(in: CharacterSet(charactersIn: "。.!！ "))
                if !normalized.isEmpty && !generic.contains(normalized) { return note }
            }
        }
        return nil
    }

    // A successful submission only identifies the task. Never match a history row by time alone.
    static func airTaskID(_ response: [String: Any]) -> String? {
        guard let id = dispatchedTaskID(response), !["-1", "null", "undefined"].contains(id.lowercased()) else { return nil }
        return id
    }

    static func airResult(_ response: [String: Any], on: Bool, carID: String) -> AirResult {
        guard requestSucceeded(response), !carID.isEmpty else { return .waiting }
        var results: [AirResult] = []
        for row in [response, response["data"] as? [String: Any] ?? [:]] {
            if case .malformed = taskReference(in: row) { return .waiting }
            for (key, value) in row where key.lowercased() == "carid" {
                guard identifier(value) == carID else { return .waiting }
            }
            for key in ["cmd", "tboxCmd"] where row[key] != nil {
                guard let command = row[key] as? String,
                      command.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() == (on ? "openair" : "closeair")
                else { return .waiting }
            }
            guard let status = row["handleStatus"] as? String else { continue }
            let descriptions = ["resultDesc", "handleStatusDesc"].compactMap { row[$0] as? String }
            switch status.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() {
            case "completed":
                let negative = ["失败", "超时", "未成功", "未完成", "离线", "failed", "timeout", "offline"]
                guard !descriptions.contains(where: { text in negative.contains(where: text.lowercased().contains) })
                else { return .waiting }
                results.append(.completed)
            case "failed", "runfailure": results.append(.failed(failureReason(response)))
            case "timeout": results.append(.timeout(failureReason(response)))
            case "offline": results.append(.offline(failureReason(response)))
            default: return .waiting
            }
        }
        if let nested = response["data"] as? [String: Any],
           case .identified(let a) = taskReference(in: response),
           case .identified(let b) = taskReference(in: nested), a != b { return .waiting }
        guard let first = results.first, results.allSatisfy({ $0 == first }) else { return .waiting }
        return first
    }

    // The operation history is scoped to carID by the request. Some cars omit taskId
    // on every row. Bound fallback matching to the original POST, not each later poll.
    static func airDispatchWindow(_ response: [String: Any], sent: Date, received: Date) -> ClosedRange<Date>? {
        guard received >= sent, requestSucceeded(response) else { return nil }
        let objects = [response, response["data"] as? [String: Any] ?? [:]]
        if airTaskID(response) == nil && objects.contains(where: { !missingAirID($0) }) { return nil }
        // The server truncates timestamps to seconds. Allow one second of clock skew.
        let first = Date(timeIntervalSince1970: floor(sent.timeIntervalSince1970) - 1)
        return first...min(received.addingTimeInterval(1), sent.addingTimeInterval(5))
    }

    private static func missingAirID(_ row: [String: Any]) -> Bool {
        row.filter { $0.key.lowercased() == "taskid" }.values.allSatisfy { value in
            if value is NSNull { return true }
            if let number = value as? NSNumber, CFGetTypeID(number) != CFBooleanGetTypeID() {
                return number.doubleValue == 0 || number.doubleValue == -1
            }
            guard let text = value as? String else { return false }
            return ["", "null", "undefined", "0", "-1"].contains(text.trimmingCharacters(in: .whitespacesAndNewlines).lowercased())
        }
    }

    static func airHistoryResult(_ rows: [[String: Any]], taskID: String?, on: Bool, carID: String,
                                 window: ClosedRange<Date>? = nil) -> AirResult {
        guard !carID.isEmpty else { return .waiting }
        if let taskID {
            guard !taskID.isEmpty, taskID != "0", taskID != "-1" else { return .waiting }
            let exact = rows.filter { row in
                row.contains { $0.key.lowercased() == "taskid" && identifier($0.value) == taskID }
            }
            if !exact.isEmpty {
                guard exact.count == 1, let row = exact.first, row["tboxCmd"] != nil || row["cmd"] != nil
                else { return .waiting }
                return airResult(["code": 0, "data": row], on: on, carID: carID)
            }
        }
        guard let window else { return .waiting }
        let formatter = VehicleOperationHistory.formatter()
        let expected = on ? "openair" : "closeair"
        let candidates = rows.filter { row in
            guard let time = VehicleOperationHistory.sentTime(row, using: formatter), window.contains(time),
                  ["cmd", "tboxCmd"].contains(where: {
                      (row[$0] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() == expected
                  }) else { return false }
            return row.allSatisfy { $0.key.lowercased() != "carid" || identifier($0.value) == carID }
        }
        // Count in-progress and terminal rows together. Never infer a result from a different task.
        guard candidates.count == 1, var candidate = candidates.first else { return .waiting }
        if missingAirID(candidate) {
            candidate = candidate.filter { $0.key.lowercased() != "taskid" }
        } else {
            guard taskID == nil, case .identified = taskReference(in: candidate) else { return .waiting }
        }
        return airResult(["code": 0, "data": candidate], on: on, carID: carID)
    }

    enum State: Equatable {
        case completed
        case alreadyClosed(String)
        case failed(String?)
        case timeout(String?)
        case offline(String?)
        case pending
        case incompatible
    }

    private enum TaskReference {
        case missing
        case identified(String)
        case malformed
    }

    static func requestSucceeded(_ envelope: [String: Any]) -> Bool {
        responseCode(envelope) == 0
    }

    static func tokenRejected(_ envelope: [String: Any]) -> Bool {
        guard !requestSucceeded(envelope) else { return false }
        if responseCode(envelope) == 401 { return true }
        let messages = ["msg", "message"].compactMap { envelope[$0] as? String }
        for message in messages {
            let normalized = message.lowercased().filter { !$0.isWhitespace }
            if ["token已过期", "token过期", "token已失效", "token失效", "tokenexpired",
                "登录已过期", "登录已失效"].contains(normalized) { return true }
        }
        return responseCode(envelope) == 2 && messages.allSatisfy { $0.isEmpty }
    }

    private static func responseCode(_ envelope: [String: Any]) -> Int? {
        if let text = envelope["code"] as? String {
            return Int(text.trimmingCharacters(in: .whitespacesAndNewlines))
        }
        guard let number = envelope["code"] as? NSNumber,
              CFGetTypeID(number) != CFBooleanGetTypeID() else { return nil }
        return Int(exactly: number.doubleValue)
    }

    static func dispatchConfirmsAlreadyClosed(_ envelope: [String: Any], carID: String, command: String) -> Bool {
        // Called only on the direct response to this authenticated close command,
        // never on a transport error, cached state, or another operation.
        guard let code = responseCode(envelope), code != 0,
              let message = envelope["msg"] as? String, matchesAlreadyClosed(message, command: command) else { return false }
        let objects = [envelope, envelope["data"] as? [String: Any] ?? [:]]
        return objects.allSatisfy { matchesScope($0, carID: carID, command: command) }
    }

    static func dispatchedTaskID(_ envelope: [String: Any]) -> String? {
        guard requestSucceeded(envelope) else { return nil }
        // Native clients use taskId/taskID. Accept either location, not a generic id
        // (which could be the operation-history row or another object identifier).
        var taskIDs = Set<String>()
        for object in [envelope, envelope["data"] as? [String: Any] ?? [:]] {
            switch taskReference(in: object) {
            case .identified(let id): taskIDs.insert(id)
            case .missing: break
            case .malformed: return nil
            }
        }
        return taskIDs.count == 1 ? taskIDs.first : nil
    }

    // Some clients use task_id instead of taskId. A generic id can be a
    // history row ID and is never a substitute. Keep the standard parser intact.
    private static func engineObject(_ raw: [String: Any], carID: String) -> [String: Any]? {
        var row = raw
        for (key, value) in raw {
            switch key.lowercased() {
            case "task_id":
                guard let id = identifier(value) else { return nil }
                switch taskReference(in: row) {
                case .missing: row["taskId"] = id
                case .identified(let existing) where existing == id: break
                default: return nil
                }
            case "car_id", "carid":
                guard identifier(value) == carID else { return nil }
            case "cmd", "tboxcmd":
                guard let text = value as? String,
                      text.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() == "openengine"
                else { return nil }
                row[key] = VehicleCommand.startEngine.rawValue
            default: break
            }
        }
        if case .malformed = taskReference(in: row) { return nil }
        return row
    }

    static func engineTaskID(_ response: [String: Any], carID: String) -> String? {
        guard var envelope = engineObject(response, carID: carID) else { return nil }
        if let data = response["data"] as? [String: Any] {
            guard let row = engineObject(data, carID: carID) else { return nil }
            envelope["data"] = row
        }
        guard let id = dispatchedTaskID(envelope), !["-1", "null", "undefined"].contains(id.lowercased())
        else { return nil }
        return id
    }

    static func engineState(_ response: [String: Any], taskID: String, carID: String) -> State {
        guard !taskID.isEmpty, !carID.isEmpty,
              var envelope = engineObject(response, carID: carID),
              let data = response["data"] as? [String: Any],
              var row = engineObject(data, carID: carID) else { return .incompatible }
        // A generic failure label may precede the useful explanation in another field.
        for key in ["resultDesc", "handleStatusDesc", "reason", "msg", "message"] {
            if isGenericEngineFailure(row[key] as? String) { row.removeValue(forKey: key) }
            if isGenericEngineFailure(envelope[key] as? String) { envelope.removeValue(forKey: key) }
        }
        envelope["data"] = row
        let result = state(envelope, taskID: taskID, carID: carID, command: VehicleCommand.startEngine.rawValue)
        if result == .completed {
            for object in [response, data] {
                if let status = object["handleStatus"] as? String,
                   status.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() != "completed" { return .incompatible }
                for key in ["resultDesc", "handleStatusDesc", "msg", "message", "reason"] {
                    guard let text = object[key] as? String else { continue }
                    if ["失败", "超时", "未成功", "未完成", "离线", "failed", "timeout", "offline"]
                        .contains(where: text.lowercased().contains) { return .incompatible }
                }
            }
        }
        return result
    }

    private static func isGenericEngineFailure(_ text: String?) -> Bool {
        guard let text else { return false }
        return ["控制失败", "车辆控制失败"].contains(text.trimmingCharacters(in: CharacterSet(charactersIn: " 。.!！")))
    }

    static func engineHistoryState(_ rows: [[String: Any]], taskID: String, carID: String, sentAt: Date) -> State {
        let matches = rows.filter { row in
            row.contains { ["taskid", "task_id"].contains($0.key.lowercased()) && identifier($0.value) == taskID }
        }
        guard matches.count == 1, let row = matches.first, row["cmd"] != nil || row["tboxCmd"] != nil,
              let date = VehicleOperationHistory.sentTime(row, using: VehicleOperationHistory.formatter()),
              abs(date.timeIntervalSince(sentAt)) <= 60 else { return .incompatible }
        return engineState(["code": 0, "data": row], taskID: taskID, carID: carID)
    }

    static func state(_ envelope: [String: Any], taskID: String, carID: String, command: String) -> State {
        guard requestSucceeded(envelope), let data = envelope["data"] as? [String: Any] else {
            return .incompatible
        }
        for object in [envelope, data] {
            switch taskReference(in: object) {
            case .identified(let id) where id == taskID: break
            case .missing: break // getControlInfo itself is scoped to this task.
            default: return .incompatible
            }
            guard matchesScope(object, carID: carID, command: command) else { return .incompatible }
        }
        guard let status = (data["handleStatus"] as? String)?
            .trimmingCharacters(in: .whitespacesAndNewlines).lowercased(), !status.isEmpty else {
            return .incompatible
        }
        switch status {
        case "completed":
            return .completed
        case "failed", "runfailure", "timeout", "offline":
            for object in [envelope, data] where object["tboxCmd"] != nil {
                guard let reported = object["tboxCmd"] as? String,
                      reported.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() == command.lowercased()
                else { return .incompatible }
            }
            let descriptions = ["handleStatusDesc", "resultDesc"]
                .compactMap { (data[$0] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines) }
                .filter { !$0.isEmpty }
            if status != "timeout", status != "offline", let message = descriptions.first,
               descriptions.allSatisfy({ matchesAlreadyClosed($0, command: command) }) {
                return .alreadyClosed(message)
            }
            let reason = failureReason(envelope)
            if status == "offline" { return .offline(reason) }
            if status == "timeout" { return .timeout(reason) }
            return .failed(reason)
        case "initialized", "runing", "running":
            return .pending
        default:
            return .incompatible
        }
    }

    // A list entry is not task-scoped. Require one explicit task, a matching
    // door action and a fresh dispatch timestamp. Never infer from row id,
    // lock state, the nearest timestamp, or the text of a status query.
    static func doorHistoryState(_ rows: [[String: Any]], taskID: String, carID: String,
                                 command: String, sentAt: Date) -> State {
        guard [VehicleCommand.unlock.rawValue, VehicleCommand.lock.rawValue].contains(command) else {
            return .incompatible
        }
        let matches = rows.filter { row in
            row.contains { $0.key.lowercased() == "taskid" && identifier($0.value) == taskID }
        }
        guard matches.count == 1, let row = matches.first,
              row["cmd"] != nil || row["tboxCmd"] != nil,
              let date = VehicleOperationHistory.sentTime(row, using: VehicleOperationHistory.formatter()),
              abs(date.timeIntervalSince(sentAt)) <= 60 else { return .incompatible }
        let result = state(["code": 0, "data": row], taskID: taskID, carID: carID, command: command)
        if result == .completed {
            let negative = ["失败", "超时", "未成功", "未完成", "离线", "failed", "timeout", "offline"]
            for key in ["handleStatusDesc", "resultDesc", "status"] {
                guard let text = row[key] as? String else { continue }
                if negative.contains(where: text.lowercased().contains) { return .incompatible }
            }
        }
        return result
    }

    private static func matchesScope(_ object: [String: Any], carID: String, command: String) -> Bool {
        for (key, value) in object where key.lowercased() == "carid" {
            if identifier(value) != carID { return false }
        }
        if command == VehicleCommand.lock.rawValue || command == VehicleCommand.unlock.rawValue {
            for key in ["cmd", "tboxCmd"] where object[key] != nil {
                guard let raw = object[key] as? String,
                      raw.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() == command.lowercased()
                else { return false }
            }
        } else if let value = object["cmd"], (value as? String) != command { return false }
        return true
    }

    private static func matchesAlreadyClosed(_ message: String, command: String) -> Bool {
        guard let expected = VehicleCommand(rawValue: command)?.alreadyClosedMessage else { return false }
        let value = message.trimmingCharacters(in: .whitespacesAndNewlines)
        // Do not search for a substring: a denial/contradictory message may
        // quote the same phrase, but it is not confirmation of a closed part.
        return value == expected || value == expected + "。" || value == expected + "."
    }

    private static func taskReference(in object: [String: Any]) -> TaskReference {
        let values = object.filter { $0.key.lowercased() == "taskid" }.map(\.value)
        guard !values.isEmpty else { return .missing }
        let ids = values.compactMap { identifier($0) }
        guard ids.count == values.count, Set(ids).count == 1, let id = ids.first else { return .malformed }
        return .identified(id)
    }

    private static func identifier(_ value: Any) -> String? {
        let text: String
        if let string = value as? String {
            text = string.trimmingCharacters(in: .whitespacesAndNewlines)
        } else if let number = value as? NSNumber, CFGetTypeID(number) != CFBooleanGetTypeID() {
            text = number.stringValue
            guard text.utf8.allSatisfy({ (48...57).contains($0) }) else { return nil }
        } else {
            return nil
        }
        guard !text.isEmpty, text != "0", text.count <= 128,
              text.utf8.allSatisfy({
                  (48...57).contains($0) || (65...90).contains($0) || (97...122).contains($0)
                      || $0 == 45 || $0 == 95 || $0 == 46
              }) else { return nil }
        return text
    }
}

enum VehicleStowStop: Equatable {
    case interrupted
    case notConfirmed(VehicleControlOutcome)
    case failed(String)
}

struct VehicleStowResult: Equatable {
    let completed: [VehicleCommand]
    let stoppedAt: VehicleCommand?
    let reason: VehicleStowStop?
    var alreadyClosed: [VehicleCommand] = []
}

enum VehicleStowSequence {
    static let commands: [VehicleCommand] = [.closeWindow, .closeSunroof, .lock]

    @MainActor
    static func run(
        canContinue: () -> Bool,
        send: (VehicleCommand) async throws -> VehicleControlOutcome
    ) async -> VehicleStowResult {
        var completed: [VehicleCommand] = []
        var alreadyClosed: [VehicleCommand] = []
        func result(at command: VehicleCommand? = nil, reason: VehicleStowStop? = nil) -> VehicleStowResult {
            VehicleStowResult(completed: completed, stoppedAt: command, reason: reason, alreadyClosed: alreadyClosed)
        }
        for command in commands {
            guard !Task.isCancelled, canContinue() else {
                return result(at: command, reason: .interrupted)
            }
            do {
                let receipt = try await send(command)
                if receipt == .alreadyClosed, command.alreadyClosedMessage != nil {
                    alreadyClosed.append(command)
                } else if receipt != .completed {
                    return result(at: command, reason: .notConfirmed(receipt))
                }
                completed.append(command)
            } catch is CancellationError {
                // Cancellation during a send doesn't prove the vehicle never received it.
                return result(at: command, reason: .notConfirmed(.unconfirmed))
            } catch let error as URLError where error.code == .cancelled {
                return result(at: command, reason: .notConfirmed(.unconfirmed))
            } catch {
                return result(at: command, reason: .failed(error.localizedDescription))
            }
        }
        return result()
    }
}

struct VehicleModelFeedback: Identifiable, Equatable {
    let id = UUID()
    let command: VehicleCommand
    let refreshWarning: String?
}

