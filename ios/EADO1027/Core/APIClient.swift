import CoreFoundation
import Foundation
import OSLog
import Security

struct APIError: LocalizedError {
    let message: String
    var isAuthenticationFailure = false
    var httpStatus: Int? = nil
    var errorDescription: String? { message }
}

private struct ControlRejection: Error {
    let kind: DiagnosticJournal.ControlFailure
    let reason: String?

    init(_ kind: DiagnosticJournal.ControlFailure, _ reason: String?) {
        self.kind = kind
        self.reason = reason
    }
}

struct ControlNotice: LocalizedError {
    let text: String
    var errorDescription: String? { text }
}

extension DiagnosticJournal {
    func failure(_ area: Area, _ event: StaticString, _ error: Error) {
        if let api = error as? APIError {
            record(area, event, api.isAuthenticationFailure ? .auth : .failed, number: api.httpStatus)
        } else if let network = error as? URLError {
            let state: State
            switch network.code {
            case .timedOut: state = .timeout
            case .cancelled: state = .stopped
            case .notConnectedToInternet, .networkConnectionLost: state = .offline
            default: state = .failed
            }
            record(area, event, state, number: network.errorCode)
        } else {
            record(area, event, error is CancellationError ? .stopped : .failed)
        }
    }
}

private extension VehicleCommand {
    var journalName: StaticString {
        switch self {
        case .unlock: "解锁"
        case .lock: "锁车"
        case .openWindow: "开窗"
        case .windowSlit: "车窗留缝"
        case .closeWindow: "关窗"
        case .liftSunroof: "天窗翘起"
        case .openSunroof: "开天窗"
        case .closeSunroof: "关天窗"
        case .startEngine: "启动"
        case .stopEngine: "熄火"
        case .flash: "闪灯"
        case .findCar: "寻车"
        case .openAir: "开启空调"
        case .closeAir: "关闭空调"
        }
    }
}


struct VehicleStatusRead {
    let status: VehicleStatus
    let siriScope: String?
    let fuel: Int?
    let range: Int?
    let voltage: Double?

    func save(_ snapshot: VehicleStatus) {
        SharedStore.save(snapshot)
        if let siriScope {
            CarStatusSiriCache.save(snapshot, scope: siriScope, fuel: fuel, range: range, voltage: voltage)
        }
    }
}

// A renewed token belongs to the same login. Switching accounts, signing in
// again, changing cars or editing the PIN invalidates the pending gesture.
struct VehicleControlContext: Equatable, Sendable {
    let pin: String
    let owner: UUID
    let carID: String
    let account: String?

    func currentToken() throws -> String {
        try Task.checkCancellation()
        guard owner == KeychainStore.sessionID, carID == KeychainStore.get("carId"),
              account == KeychainStore.get("phone"), pin == KeychainStore.get("controlPIN"),
              let token = KeychainStore.get("token"), !token.isEmpty,
              owner == KeychainStore.sessionID else { throw CancellationError() }
        return token
    }
}

actor APIClient {
    static let shared = APIClient()
    private let base = URL(string: "https://incallapi.changan.com.cn")!
    private let session: URLSession
    private var commandsInFlight = Set<String>()
    private let stowReceiptLog = Logger(subsystem: "cn.eado1027.ios", category: "StowReceipt")

    private init() {
        let config = URLSessionConfiguration.ephemeral
        config.timeoutIntervalForRequest = 20
        config.timeoutIntervalForResource = 30
        session = URLSession(configuration: config)
    }

    func sendCode(phone: String) async throws {
        let json = try await request(path: "/api/sms/sendAuthcode", method: "POST", form: ["phone": phone], authenticated: false)
        let code = int(json["code"], 0)
        guard code == 0 || code == 200 else {
            throw APIError(message: "验证码发送失败")
        }
    }

    func login(phone: String, code: String) async throws -> Vehicle {
        let owner = KeychainStore.sessionID
        let json = try await request(path: "/app2/api/oauth2login/token/stageOne", method: "POST",
                                     form: ["mobile": phone, "vercode": code], authenticated: false)
        guard int(json["code"]) == 0, let data = json["data"] as? [String: Any],
              let token = data["access_token"] as? String else { throw APIError(message: "登录失败，请检查手机号和验证码") }
        try Task.checkCancellation()
        try KeychainStore.withSession(owner, replacing: true) {
            for key in ["openToken", "openRefresh", "openExpiresAt"] { try KeychainStore.remove(key) }
            try KeychainStore.set(token, for: "token")
            try KeychainStore.set(text(data["refresh_token"], ""), for: "refresh")
            let expires = Date().addingTimeInterval(TimeInterval(int(data["expires_in"], 7200))).timeIntervalSince1970
            try KeychainStore.set(String(expires), for: "expiresAt")
            try KeychainStore.set(phone, for: "phone")
        }
        return try await firstVehicle()
    }

    func firstVehicle() async throws -> Vehicle {
        let json = try await request(path: "/app2/api/user/cars", method: "GET", query: ["type": "0"])
        guard int(json["code"]) == 0 else {
            throw APIError(message: "获取车辆列表失败")
        }
        guard let list = json["data"] as? [[String: Any]] else {
            throw APIError(message: "车辆列表格式错误")
        }
        guard let item = list.first,
              !text(item["carId"], "").trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else {
            throw APIError(message: "当前账号未返回已绑定车辆")
        }
        let vehicle = Vehicle(id: text(item["carId"], ""), name: text(item["carName"], text(item["seriesName"], "我的车")), seriesName: text(item["seriesName"], ""))
        try KeychainStore.set(vehicle.id, for: "carId")
        try KeychainStore.set(vehicle.name, for: "carName")
        try KeychainStore.set(text(item["seriesCode"], ""), for: "seriesCode")
        return vehicle
    }

    func status() async throws -> VehicleStatus {
        let reading = try await readStatus()
        reading.save(reading.status)
        return reading.status
    }

    /// The caller must revalidate opt-in and vehicle scope on the main actor
    /// before publishing this single request to the dashboard or its caches.
    func hourlyStatus(vehicleID: String, account: String) async throws -> VehicleStatusRead {
        try await readStatus(automaticScope: (vehicleID, account))
    }

    private func readStatus(automaticScope: (vehicleID: String, account: String)? = nil) async throws -> VehicleStatusRead {
        let carId: String
        if let automaticScope {
            try checkVehicleScope(vehicleID: automaticScope.vehicleID, account: automaticScope.account)
            carId = automaticScope.vehicleID
        } else if let storedID = KeychainStore.get("carId"), !storedID.isEmpty {
            carId = storedID
        } else {
            carId = try await firstVehicle().id
        }
        let siriScope = CarStatusSiriCache.scope(account: automaticScope?.account ?? KeychainStore.get("phone"), carID: carId)
        let scope = automaticScope.map { (vehicleID: $0.vehicleID, account: Optional($0.account)) }
        let json = try await request(path: "/app2/api/car/data", method: "POST",
                                     query: ["carId": carId, "keys": "*", "isNev": "0", "senderType": "app",
                                             "toast": "false", "ErrorAutoProjectile": "false"],
                                     timeout: scope == nil ? nil : 12,
                                     vehicleScope: scope, isHourlyStatus: scope != nil)
        let responseCode = int(json["code"], 0)
        guard responseCode == 0, let d = json["data"] as? [String: Any], !d.isEmpty else {
            throw APIError(message: "获取车况失败，服务未返回有效车况")
        }
        var status = VehicleStatus()
        status.carName = KeychainStore.get("carName") ?? "我的长安"
        status.seriesCode = KeychainStore.get("seriesCode")
        status.fuel = firstInt(d, ["remainingFuel", "fuel", "fuelPercentage", "oilPercentage"])
        status.range = firstInt(d, ["remainedOilMile", "range", "remainMileage", "enduranceMileage"])
        status.odometer = firstDouble(d, ["totalOdometer", "odo", "totalMileage", "mileage"])
        status.averageFuelConsumption = Double(text(d["fuelConsumption100km"], ""))
        status.outsideTemperature = Int(text(d["environmentalTemp"], "")) ?? firstInt(d, ["tempOut", "outsideTemperature"])
        status.insideTemperature = Int(text(d["vehicleTemperature"], "")) ?? firstInt(d, ["tempIn", "insideTemperature"])
        status.voltage = firstDouble(d, ["voltage", "batteryVoltage"])
        status.locked = firstBool(d, ["locked", "doorLockStatus"])
        let locks = ["driverDoorLock", "passengerDoorLock", "leftRearDoorLock", "rightRearDoorLock"]
        if locks.allSatisfy({ d[$0] != nil }) {
            status.locked = locks.allSatisfy { int(d[$0]) == 0 }
        }
        let air = d["air"] as? [String: Any]
        status.airConditioningOn = air.map { text($0["status"], "") == "1" } ?? firstBool(d, ["acOn", "airConditionStatus"])
        status.airTemperature = text(air?["temperature"], String(firstInt(d, ["acTemp", "airConditionTemperature"], 26)))
        if let terminalTime = d["terminalTime"] as? String {
            let formatter = DateFormatter()
            formatter.locale = Locale(identifier: "en_US_POSIX")
            formatter.timeZone = TimeZone(identifier: "Asia/Shanghai")
            formatter.dateFormat = "yyyy-MM-dd HH:mm:ss"
            status.terminalTime = formatter.date(from: terminalTime)
                ?? ISO8601DateFormatter().date(from: terminalTime)
        }
        status.reportedOnline = boolean(d["online"]) ?? boolean(d["isOnline"])
        status.online = status.connectionState ?? false
        status.engineStatusRaw = explicitInteger(d["engineStatus"])
        if status.engineStatusRaw != nil {
            // Prefer the vehicle/terminal timestamp and never the local fetch time.
            status.engineStatusReportedAt = status.terminalTime ?? TripDateCodec().parse(text(d["checkTime"], ""))
        }
        status.speed = firstDouble(d, ["speed", "vehicleSpeed"])
        status.modelPose = VehicleModelPose(vehicleData: d)
        status.tirePressures = TirePressures(vehicleData: d)
        status.updatedAt = Date()
        let fuel = ["remainingFuel", "fuel", "fuelPercentage", "oilPercentage"]
            .lazy.compactMap { explicitInteger(d[$0]) }.first { (0...100).contains($0) }
        let range = ["remainedOilMile", "range", "remainMileage", "enduranceMileage"]
            .lazy.compactMap { explicitInteger(d[$0]) }.first { $0 >= 0 }
        let voltage = ["voltage", "batteryVoltage"].lazy.compactMap { key -> Double? in
            if let number = d[key] as? NSNumber, CFGetTypeID(number) == CFBooleanGetTypeID() { return nil }
            return optionalDouble(d, [key])
        }.first { $0 > 0 && $0 <= 30 }
        return VehicleStatusRead(status: status, siriScope: siriScope, fuel: fuel, range: range, voltage: voltage)
    }

    func location() async throws -> (Double, Double) {
        let carId = try required("carId")
        let json = try await request(path: "/appserver/api/cardata/getCarLocation", method: "POST",
                                     query: ["carId": carId, "mapType": "AMap", "loading": "false"])
        guard let d = json["data"] as? [String: Any] else { throw APIError(message: "定位失败") }
        return (firstDouble(d, ["latitude", "lat", "gcj02Lat"]), firstDouble(d, ["longitude", "lng", "gcj02Lng"]))
    }

    /// Reads the latest remote-control history. This is deliberately separate
    /// from trip history: it records commands, not journeys or route points.
    /// The server may return more rows than requested, so the client enforces
    /// the product limit of twenty before publishing them to the UI.
    func operationRecords(limit requestedLimit: Int = 20) async throws -> [VehicleOperationRecord] {
        let carId = try required("carId")
        let limit = min(max(requestedLimit, 1), 20)
        let end = Date()
        let start = Calendar(identifier: .gregorian).date(byAdding: .month, value: -6, to: end) ?? end
        let owner = KeychainStore.sessionID
        var rows = try await historyRows(carID: carId, limit: limit, start: start, end: end)
        if rows.isEmpty {
            // Some deployments return an empty page zero for one-based lists.
            guard KeychainStore.sessionID == owner, KeychainStore.get("carId") == carId else { throw CancellationError() }
            rows = try await historyRows(carID: carId, limit: limit, start: start, end: end, page: 1)
        }
        guard KeychainStore.sessionID == owner, KeychainStore.get("carId") == carId else { throw CancellationError() }
        return VehicleOperationHistory.records(rows, carID: carId, limit: limit)
    }

    private func historyRows(carID: String, limit: Int, start: Date, end: Date,
                             page: Int = VehicleOperationHistory.firstPage,
                             receiptToken: String? = nil, attempt: Int? = nil,
                             timeout: TimeInterval = 4) async throws -> [[String: Any]] {
        let formatter = VehicleOperationHistory.formatter()
        var query = ["carId": carID, "pageSize": String(limit), "page": String(page),
                     "startTime": formatter.string(from: start), "endTime": formatter.string(from: end),
                     "toast": "false", "ErrorAutoProjectile": "false", "isNev": "0"]
        // A receipt read must stay on the original session and never force a login.
        if let receiptToken { query["token"] = receiptToken }
        let json = try await request(path: "/appserver/api/car/getControlActionHistory", method: "POST",
                                     query: query, authenticated: receiptToken == nil,
                                     timeout: receiptToken == nil ? nil : timeout, receiptAttempt: attempt)
        if attempt != nil && VehicleControlReceipt.tokenRejected(json) {
            throw APIError(message: "空调回执查询授权失效", isAuthenticationFailure: true)
        }
        guard VehicleControlReceipt.requestSucceeded(json),
              let rows = VehicleOperationHistory.rows(json) else {
            throw APIError(message: "操作记录读取失败，请稍后刷新")
        }
        return rows
    }


    func photos() async throws -> [RemotePhoto] {
        guard let deviceID = VehicleCloudProfile.setting("EADO_MEDIA_DEVICE_ID") else {
            throw APIError(message: "当前环境未配置相册设备标识")
        }
        let carId = try required("carId")
        let json = try await request(path: "/appserver/api/file/getMediaFilesByUserIdAndCarId", method: "POST",
                                     query: ["pageIndex": "0", "pageSize": "40", "carId": carId,
                                             "fileType": "1", "isNev": "0",
                                             "deviceId": deviceID])
        guard int(json["code"], 0) == 0 else { throw APIError(message: "照片读取失败") }
        let list = json["data"] as? [[String: Any]] ?? []
        return list.enumerated().map { index, item in
            let id = firstText(item, ["recordId", "id", "fileId"], String(index))
            let rawURL = firstText(item, ["thumbnail", "url", "fileUrl", "downloadUrl", "filePath", "path"], "")
            let name = firstText(item, ["name", "fileName"], "")
            let parts = name.split(separator: "_")
            let code = parts.count > 3 ? String(parts[3]).uppercased() : ""
            let direction = ["F": "前方", "D": "左侧", "R": "后方", "P": "右侧"][code] ?? "车外"
            return RemotePhoto(id: id, url: mediaURL(rawURL),
                               createdAt: firstText(item, ["time", "createTime", "createdTime", "shootTime", "uploadTime"], ""),
                               direction: direction)
        }
    }

    func capturePhoto(context: VehicleControlContext) async throws -> VehicleControlOutcome {
        try await executeRaw(command: "photograph", context: context, mayDispatch: nil)
    }

    /// Factory air control uses the OpenOAuth path from the Android 1027EADO
    /// client. It is intentionally separate from the PIN-encrypted controls:
    /// no PIN, wind or retry is added to the request. Temperature is optional
    /// and is sent only when opening the air conditioning.
    func executeAir(_ on: Bool, targetTemperature: Int? = nil,
                    expectedCarID: String, expectedToken: String) async throws
        -> (taskID: String?, execution: VehicleControlReceipt.AirResult, window: ClosedRange<Date>?) {
        let token = try required("token"), carID = try required("carId")
        guard token == expectedToken, carID == expectedCarID else { throw CancellationError() }
        if let targetTemperature {
            guard on, (16...32).contains(targetTemperature) else {
                throw APIError(message: "空调设定温度须为16–32℃整数，且只能在开启空调时设置")
            }
        }
        let credentials = airCredentials()
        let result = try await CloudAirProtocol.execute(on: on, temperature: targetTemperature,
                                                         inCallToken: token, carID: carID,
                                                         credentials: credentials, session: session)
        guard KeychainStore.get("token") == token, KeychainStore.get("carId") == carID else {
            throw CancellationError()
        }
        if credentials != result.credentials { try saveAirCredentials(result.credentials) }
        return (result.taskID, result.execution, result.window)
    }

    // This path only reads operation history and can never submit a control or renew a session.
    func airReceipt(taskID: String?, on: Bool, carID: String, token: String,
                    owner: UUID, window: ClosedRange<Date>) async -> VehicleControlReceipt.AirResult {
        let deadline = ContinuousClock.now + .seconds(20)
        var readHistory = false
        var page = VehicleOperationHistory.firstPage
        for (index, delay) in [600, 1200, 2200, 3500, 4500, 5000].enumerated() {
            let remaining = deadline - ContinuousClock.now
            guard remaining > .milliseconds(delay + 150) else { break }
            do {
                try await Task.sleep(for: .milliseconds(delay))
                guard owner == KeychainStore.sessionID,
                      await canReadReceipt(carID: carID, token: token, mayContinue: nil) else { return .waiting }
                let timeLeft = (deadline - ContinuousClock.now).timeInterval
                guard timeLeft > 0.1 else { break }
                let rows = try await historyRows(carID: carID, limit: 10, start: window.lowerBound.addingTimeInterval(-300),
                                                 end: Date().addingTimeInterval(60), page: page, receiptToken: token,
                                                 attempt: index + 1, timeout: min(4, timeLeft))
                guard owner == KeychainStore.sessionID,
                      await canReadReceipt(carID: carID, token: token, mayContinue: nil) else { return .waiting }
                readHistory = true
                if rows.isEmpty { page = page == 0 ? 1 : 0 }
                let state = VehicleControlReceipt.airHistoryResult(rows, taskID: taskID, on: on, carID: carID, window: window)
                if state != .waiting { return state }
            } catch is CancellationError { return .waiting }
            catch let error as APIError where error.isAuthenticationFailure { return .expired }
            catch {
                if Task.isCancelled { return .waiting }
                DiagnosticJournal.shared.failure(.control, "空调回执查询", error)
            }
        }
        return readHistory ? .waiting : .unavailable
    }

    private func airCredentials() -> CloudAirProtocol.Credentials {
        .init(accessToken: KeychainStore.get("openToken") ?? "",
              refreshToken: KeychainStore.get("openRefresh") ?? "",
              expiresAt: TimeInterval(KeychainStore.get("openExpiresAt") ?? "") ?? 0)
    }

    private func saveAirCredentials(_ credentials: CloudAirProtocol.Credentials) throws {
        try KeychainStore.set(credentials.refreshToken, for: "openRefresh")
        try KeychainStore.set(credentials.accessToken, for: "openToken")
        try KeychainStore.set(String(credentials.expiresAt), for: "openExpiresAt")
    }

    func renewAirInBackground(owner: UUID) async throws {
        let cached = airCredentials()
        guard owner == KeychainStore.sessionID, !cached.refreshToken.isEmpty else { throw CancellationError() }
        let renewed = try await CloudAirProtocol.renew(cached, session: session)
        try KeychainStore.withSession(owner) {
            guard cached == airCredentials() else { throw CancellationError() }
            try saveAirCredentials(renewed)
        }
    }

    func execute(_ command: VehicleCommand, context: VehicleControlContext,
                 mayDispatch: (@MainActor @Sendable () -> Bool)? = nil) async throws -> VehicleControlOutcome {
        try await executeRaw(command: command.rawValue, context: context, mayDispatch: mayDispatch)
    }

    private func requireControlAuthorization(_ response: [String: Any]) throws {
        if VehicleControlReceipt.tokenRejected(response) {
            throw ControlRejection(.authorization, VehicleControlReceipt.failureReason(response))
        }
    }

    private func controlInputs(token: String, carId: String) async throws -> (String, String) {
        let verify = try await request(path: "/app2/api/control/createPinVerifyCode", method: "POST", form: ["token": token], authenticated: false)
        try requireControlAuthorization(verify)
        guard int(verify["code"]) == 0 else {
            throw ControlRejection(.verification, VehicleControlReceipt.failureReason(verify))
        }
        let challenge = (verify["data"] as? String) ?? (verify["data"] as? NSNumber)?.stringValue
        guard let challenge, !challenge.isEmpty else {
            throw APIError(message: "服务端未返回 PIN 验证码")
        }
        let key = try await request(path: "/app2/api/v2/security/key", method: "GET",
                                    query: ["carId": carId, "moblie": "", "token": token], authenticated: false)
        try requireControlAuthorization(key)
        guard int(key["code"]) == 0 else {
            throw ControlRejection(.preparation, VehicleControlReceipt.failureReason(key))
        }
        guard let publicKey = key["data"] as? String else { throw APIError(message: "车辆公钥获取失败") }
        return (challenge, publicKey)
    }

    private func prepareControl(_ command: String, context: VehicleControlContext,
                                mayDispatch: (@MainActor @Sendable () -> Bool)?) async throws -> (String, String) {
        let token = try context.currentToken()
        let (challenge, key) = try await controlInputs(token: token, carId: context.carID)
        let payload: [String: Any] = ["pinVerifyCode": challenge, "cmd": command,
                                      "type": command, "pin": context.pin, "wifiPassword": ""]
        let encrypted = try encrypt(JSONSerialization.data(withJSONObject: payload), publicKey: key)
        if let mayDispatch, !(await mayDispatch()) { throw CancellationError() }
        return (token, encrypted)
    }

    private func executeRaw(command: String, context: VehicleControlContext,
                            mayDispatch: (@MainActor @Sendable () -> Bool)?) async throws -> VehicleControlOutcome {
        try await DiagnosticJournal.$operation.withValue(UUID()) {
            try await loggedControl(command: command, context: context, mayDispatch: mayDispatch)
        }
    }

    private func loggedControl(command: String, context: VehicleControlContext,
                               mayDispatch: (@MainActor @Sendable () -> Bool)?) async throws -> VehicleControlOutcome {
        let log = DiagnosticJournal.shared
        let name = VehicleCommand(rawValue: command)?.journalName ?? "车外拍照"
        log.record(.control, name, .begin)
        do {
            let outcome = try await performControl(command: command, context: context, mayDispatch: mayDispatch)
            switch outcome {
            case .completed: log.record(.control, name, .ok)
            case .alreadyClosed: log.record(.control, "原本已关闭", .ok)
            case .accepted: log.record(.control, "已受理，缺少任务编号", .pending)
            case .unconfirmed: log.record(.control, name, .pending)
            case .awaitingDoorReceipt: log.record(.control, "等待门锁回执", .pending)
            case .unmatchedDoorReceipt: log.record(.control, "门锁回执未匹配", .pending)
            case .unavailableDoorReceipt: log.record(.control, "门锁回执不可用", .pending)
            }
            return outcome
        } catch let rejection as ControlRejection {
            let notice = log.recordControlFailure(name, kind: rejection.kind, reason: rejection.reason)
            throw ControlNotice(text: notice)
        } catch {
            log.failure(.control, name, error)
            throw error
        }
    }

    private func performControl(command: String, context: VehicleControlContext,
                                mayDispatch: (@MainActor @Sendable () -> Bool)?) async throws -> VehicleControlOutcome {
        guard commandsInFlight.insert(command).inserted else {
            throw APIError(message: "该指令正在执行，请勿重复点击")
        }
        defer { commandsInFlight.remove(command) }
        let token: String, encrypted: String
        do {
            DiagnosticJournal.shared.record(.control, "准备指令")
            (token, encrypted) = try await prepareControl(command, context: context, mayDispatch: mayDispatch)
            try Task.checkCancellation()
        } catch is CancellationError {
            throw APIError(message: "操作中断或登录状态已变化，未发送指令。请核对当前车辆后重试。")
        } catch let error as URLError where error.code == .cancelled {
            throw APIError(message: "发送前网络请求已取消，未发送指令。请检查网络后重试。")
        }
        do {
            DiagnosticJournal.shared.record(.control, "提交指令", .begin)
            return try await dispatchControl(command, context: context, token: token,
                                             encrypted: encrypted, mayDispatch: mayDispatch)
        } catch is CancellationError {
            return .unconfirmed
        } catch let error as URLError {
            DiagnosticJournal.shared.failure(.control, "提交请求", error)
            // A transport failure after dispatch cannot establish the vehicle's state.
            return .unconfirmed
        }
    }

    private func dispatchControl(_ command: String, context: VehicleControlContext, token: String,
                                 encrypted: String, mayDispatch: (@MainActor @Sendable () -> Bool)?) async throws -> VehicleControlOutcome {
        let carId = context.carID
        let engine = command == VehicleCommand.startEngine.rawValue
        let extended = engine && EngineReceiptPolicy.enabled(command: command,
            scope: CarStatusSiriCache.scope(account: context.account, carID: carId),
            selected: UserDefaults.standard.string(forKey: EngineReceiptPolicy.preference) ?? "")
        let log = DiagnosticJournal.shared
        if engine { log.engineRequest(extended: extended) }
        let sentAt = Date()
        let result = try await request(path: "/app2/api/v3/control/execute", method: "POST",
                                       form: ["carId": carId, "token": token, "isNev": "0", "s": encrypted], authenticated: false)
        try requireControlAuthorization(result)
        let isStow = mayDispatch != nil
        guard VehicleControlReceipt.requestSucceeded(result) else {
            if isStow, VehicleControlReceipt.dispatchConfirmsAlreadyClosed(result, carID: carId, command: command) {
                guard await canReadReceipt(carID: carId, token: token, mayContinue: mayDispatch) else { return .unconfirmed }
                stowReceiptLog.notice("\(command, privacy: .public) dispatch confirmed target already closed")
                return .alreadyClosed
            }
            if isStow { stowReceiptLog.notice("\(command, privacy: .public) dispatch rejected") }
            if engine {
                if int(result["code"]) == 999 {
                    log.record(.control, "启动提交返回 999，未创建新回执查询，未重发", .failed)
                } else {
                    log.record(.control, "启动提交未受理，未重发", .failed)
                }
            }
            throw ControlRejection(.rejected, VehicleControlReceipt.failureReason(result))
        }
        let task = extended ? VehicleControlReceipt.engineTaskID(result, carID: carId)
                            : VehicleControlReceipt.dispatchedTaskID(result)
        guard let taskID = task else {
            if engine { log.record(.control, "启动任务标识缺失或冲突，停止查询", .pending) }
            if isStow { stowReceiptLog.notice("\(command, privacy: .public) accepted without usable task identifier") }
            return .accepted
        }
        if isStow { stowReceiptLog.notice("\(command, privacy: .public) accepted; polling the same task") }

        DiagnosticJournal.shared.record(.control, "云端受理，等待回执", .pending)
        // Let the slow roof receipt catch up, but make fewer requests than the
        // old half-second loop. This only reads the existing cloud task.
        let isStowRoof = isStow && command == VehicleCommand.closeSunroof.rawValue
        let started = ContinuousClock.now
        var deadline = started + .seconds(isStowRoof ? 30 : 20)
        var attempts = 0, pending = 0, incompatible = 0, unavailable = 0
        defer {
            if engine {
                log.record(.control, "启动回执等待毫秒数", number: Int((ContinuousClock.now - started).timeInterval * 1000))
                log.record(.control, "启动处理中回执次数", number: pending)
            }
            DiagnosticJournal.shared.record(.control, "回执查询次数", number: attempts)
            if unavailable > 0 { DiagnosticJournal.shared.record(.control, "回执请求异常次数", .failed, number: unavailable) }
            if incompatible > 0 { DiagnosticJournal.shared.record(.control, "不匹配回执次数", .pending, number: incompatible) }
        }
        while ContinuousClock.now < deadline {
            let slow = extended && pending > 0 && ContinuousClock.now >= started + .seconds(20)
            let delay = attempts == 0 ? Duration.milliseconds(500) : .milliseconds(slow ? 5000 : (isStowRoof ? 3000 : 1000))
            let remaining = deadline - ContinuousClock.now
            do {
                try await Task.sleep(for: min(delay, remaining))
            } catch {
                return .unconfirmed
            }
            guard await canReadReceipt(carID: carId, token: token, mayContinue: mayDispatch) else {
                if isStow { stowReceiptLog.notice("\(command, privacy: .public) receipt check interrupted") }
                return .unconfirmed
            }
            let waitTime = (deadline - ContinuousClock.now).timeInterval
            guard waitTime >= 0.1 else { break }
            attempts += 1
            let response: [String: Any]
            do {
                response = try await request(path: "/api/car/getControlInfo", method: "POST",
                                             form: ["token": token, "carId": carId, "id": taskID, "isNev": "0"],
                                             authenticated: false, timeout: min(waitTime, 5), receiptAttempt: attempts)
            } catch {
                if Task.isCancelled { return .unconfirmed }
                unavailable += 1
                continue
            }
            guard await canReadReceipt(carID: carId, token: token, mayContinue: mayDispatch) else { return .unconfirmed }
            if extended && VehicleControlReceipt.tokenRejected(response) {
                log.record(.control, "启动回执查询授权失效，结果待确认，未重发", .auth)
                return .unconfirmed
            }
            let state = extended ? VehicleControlReceipt.engineState(response, taskID: taskID, carID: carId)
                : VehicleControlReceipt.state(response, taskID: taskID, carID: carId, command: command)
            if engine && attempts == 1 {
                log.record(.control, "首次收到启动回执耗时（毫秒）", number: Int((ContinuousClock.now - started).timeInterval * 1000))
            }
            switch state {
            case .completed:
                if engine { log.record(.control, "启动任务直接回执确认成功", .ok) }
                if isStow {
                    let elapsed = (ContinuousClock.now - started).timeInterval
                    stowReceiptLog.notice("\(command, privacy: .public) success after \(attempts, privacy: .public) checks, \(elapsed, privacy: .public) seconds")
                }
                return .completed
            case .alreadyClosed(let message):
                if isStow {
                    stowReceiptLog.notice("\(command, privacy: .public) task confirmed target already closed")
                    return .alreadyClosed
                }
                throw ControlRejection(.rejected, message)
            case .failed(let reason):
                if isStow { stowReceiptLog.notice("\(command, privacy: .public) terminal failure") }
                if engine {
                    log.record(.control, "启动任务直接回执确认失败", .failed)
                }
                if extended && reason == nil {
                    // A direct failure is final. History can only supply the missing explanation.
                    if case .failed(let detail?) = await engineHistory(taskID: taskID, context: context,
                                                                      token: token, sentAt: sentAt) {
                        throw ControlRejection(.failed, detail)
                    }
                    throw ControlRejection(.failed, VehicleControlReceipt.failureReason(response))
                }
                throw ControlRejection(.failed, reason)
            case .timeout(let reason): throw ControlRejection(.timeout, reason)
            case .offline(let reason): throw ControlRejection(.offline, reason)
            case .pending:
                pending += 1
                if extended && pending == 1 {
                    let seconds = EngineReceiptPolicy.waitSeconds(extended: extended, pending: pending, stowRoof: isStowRoof)
                    deadline = started + .seconds(seconds)
                    log.record(.control, "启动任务处理中，仅查询原任务，等待上限秒数", .pending, number: seconds)
                }
            case .incompatible:
                incompatible += 1
                if engine { log.record(.control, "忽略不匹配或状态未知的启动回执", .pending, number: attempts) }
            }
        }
        if extended {
            log.record(.control, "启动等待期内未收到最终回执，核对操作记录", .pending)
            switch await engineHistory(taskID: taskID, context: context, token: token, sentAt: sentAt) {
            case .completed: return .completed
            case .failed(let reason): throw ControlRejection(.failed, reason ?? "控制失败")
            case .timeout(let reason): throw ControlRejection(.timeout, reason)
            case .offline(let reason): throw ControlRejection(.offline, reason)
            default: return .unconfirmed
            }
        }
        if isStow {
            stowReceiptLog.notice("\(command, privacy: .public) no terminal receipt; pending=\(pending, privacy: .public), incompatible=\(incompatible, privacy: .public), unavailable=\(unavailable, privacy: .public)")
        }
        if !isStow && [VehicleCommand.unlock.rawValue, VehicleCommand.lock.rawValue].contains(command) {
            guard await canReadReceipt(carID: carId, token: token, mayContinue: nil) else { return .unconfirmed }
            DiagnosticJournal.shared.record(.control, "核对门锁操作记录")
            let rows = try? await historyRows(carID: carId, limit: 20, start: sentAt.addingTimeInterval(-60),
                                             end: Date(), receiptToken: token)
            guard await canReadReceipt(carID: carId, token: token, mayContinue: nil) else { return .unconfirmed }
            if let rows {
                switch VehicleControlReceipt.doorHistoryState(rows, taskID: taskID, carID: carId,
                                                              command: command, sentAt: sentAt) {
                case .completed: return .completed
                case .failed(let reason): throw ControlRejection(.failed, reason)
                case .timeout(let reason): throw ControlRejection(.timeout, reason)
                case .offline(let reason): throw ControlRejection(.offline, reason)
                case .pending: return .awaitingDoorReceipt
                default: break
                }
            }
            if pending > 0 { return .awaitingDoorReceipt }
            if incompatible > 0 { return .unmatchedDoorReceipt }
            return .unavailableDoorReceipt
        }
        return .unconfirmed
    }

    private func engineHistory(taskID: String, context: VehicleControlContext, token: String,
                               sentAt: Date) async -> VehicleControlReceipt.State {
        let log = DiagnosticJournal.shared
        guard (try? context.currentToken()) == token else { return .incompatible }
        log.record(.control, "启动回执补查，仅匹配原任务和启动操作")
        guard let rows = try? await historyRows(carID: context.carID, limit: 20,
                                                start: sentAt.addingTimeInterval(-60), end: Date(),
                                                receiptToken: token, timeout: 3),
              (try? context.currentToken()) == token else {
            log.record(.control, "启动记录不可用或会话已切换", .pending)
            return .incompatible
        }
        let state = VehicleControlReceipt.engineHistoryState(rows, taskID: taskID, carID: context.carID, sentAt: sentAt)
        switch state {
        case .incompatible: log.record(.control, "无唯一匹配的启动记录", .pending)
        case .pending: log.record(.control, "历史记录显示启动仍在处理", .pending)
        default: log.record(.control, "匹配到原启动任务的终态记录")
        }
        return state
    }

    private func canReadReceipt(carID: String, token: String,
                                mayContinue: (@MainActor @Sendable () -> Bool)?) async -> Bool {
        if let mayContinue, !(await mayContinue()) { return false }
        return !Task.isCancelled && KeychainStore.get("token") == token && KeychainStore.get("carId") == carID
    }

    private func checkVehicleScope(vehicleID: String, account: String?) throws {
        try Task.checkCancellation()
        guard KeychainStore.get("carId") == vehicleID, KeychainStore.get("phone") == account,
              let token = KeychainStore.get("token"), !token.isEmpty else { throw CancellationError() }
    }

    private func request(path: String, method: String, query: [String: String] = [:], form: [String: String]? = nil,
                         authenticated: Bool = true, timeout: TimeInterval? = nil,
                         vehicleScope: (vehicleID: String, account: String?)? = nil,
                         isHourlyStatus: Bool = false, receiptAttempt: Int? = nil) async throws -> [String: Any] {
        guard let profile = VehicleCloudProfile.current else {
            throw APIError(message: "当前环境未配置车辆云服务授权")
        }
        let owner = KeychainStore.sessionID
        let vehicle = authenticated ? KeychainStore.get("carId") : nil
        func checkOwner() throws {
            try Task.checkCancellation()
            guard owner == KeychainStore.sessionID, vehicle == KeychainStore.get("carId") else {
                throw CancellationError()
            }
        }
        var values = query
        if let vehicleScope { try checkVehicleScope(vehicleID: vehicleScope.vehicleID, account: vehicleScope.account) }
        if authenticated {
            values["token"] = try required("token")
        }
        var parts = URLComponents(url: base.appendingPathComponent(path), resolvingAgainstBaseURL: false)!
        if !values.isEmpty { parts.queryItems = values.map(URLQueryItem.init) }
        var urlRequest = URLRequest(url: parts.url!)
        urlRequest.httpMethod = method
        if let timeout { urlRequest.timeoutInterval = max(0.1, timeout) }
        urlRequest.setValue("application/json, text/plain, */*", forHTTPHeaderField: "Accept")
        urlRequest.setValue(profile.appID, forHTTPHeaderField: "vcs-app-id")
        urlRequest.setValue(profile.clientPackage, forHTTPHeaderField: "X-Requested-With")
        urlRequest.setValue(profile.userAgent, forHTTPHeaderField: "User-Agent")
        if let form {
            urlRequest.setValue("application/x-www-form-urlencoded", forHTTPHeaderField: "Content-Type")
            urlRequest.httpBody = form.map { "\($0.key.urlEncoded)=\($0.value.urlEncoded)" }.joined(separator: "&").data(using: .utf8)
        }
        if isHourlyStatus && !UserDefaults.standard.bool(forKey: AppSession.hourlyVehicleWakeEnabledKey) {
            throw CancellationError()
        }
        let (data, response) = try await DiagnosticJournal.shared.exchange(.init(path: path), attempt: receiptAttempt) {
            try await VehicleCloudProfile.data(for: urlRequest, session: session)
        }
        if let vehicleScope { try checkVehicleScope(vehicleID: vehicleScope.vehicleID, account: vehicleScope.account) }
        if authenticated { try checkOwner() }
        let status = (response as? HTTPURLResponse)?.statusCode
        let ok = status.map { (200..<300).contains($0) } ?? false
        let json = try? JSONSerialization.jsonObject(with: data) as? [String: Any]
        // Limit error-body interpretation to the direct control endpoints.
        // A failed receipt lookup cannot establish that execution failed.
        if !ok, let json, let reason = VehicleControlReceipt.failureReason(json) {
            let kind: DiagnosticJournal.ControlFailure?
            switch DiagnosticJournal.Endpoint(path: path) {
            case .verification: kind = .verification
            case .key: kind = .preparation
            case .dispatch: kind = .rejected
            default: kind = nil
            }
            if let kind { throw ControlRejection(status == 401 ? .authorization : kind, reason) }
        }
        if status == 401 || (authenticated && ok && int(json?["code"]) == 2) {
            throw APIError(message: "登录凭证已过期，请重新登录", isAuthenticationFailure: true, httpStatus: status)
        }
        guard ok else {
            let message = status.map { "车辆云服务请求失败（HTTP \($0)）" } ?? "车辆云服务响应无效"
            throw APIError(message: message, httpStatus: status)
        }
        guard let json else { throw APIError(message: "服务器返回格式错误") }
        return json
    }

    // Scheduled by AppSession independently of reads and vehicle commands.
    func renewLoginInBackground(owner: UUID) async throws {
        try Task.checkCancellation()
        guard owner == KeychainStore.sessionID,
              let refresh = KeychainStore.get("refresh"), !refresh.isEmpty else { throw CancellationError() }
        func checkSession() throws {
            guard KeychainStore.sessionID == owner, KeychainStore.get("refresh") == refresh else {
                throw CancellationError()
            }
        }
        try checkSession()
        guard let profile = VehicleCloudProfile.current,
              let clientID = VehicleCloudProfile.setting("EADO_REFRESH_CLIENT_ID") else {
            throw APIError(message: "当前环境未配置登录续期授权")
        }
        var components = URLComponents(string: "https://m.iov.changan.com.cn/cac/api/v1/oauth2/refresh_token")!
        components.queryItems = [URLQueryItem(name: "client_id", value: clientID),
                                 URLQueryItem(name: "refresh_token", value: refresh)]
        var refreshRequest = URLRequest(url: components.url!)
        refreshRequest.httpMethod = "GET"
        refreshRequest.setValue("application/json", forHTTPHeaderField: "Accept")
        refreshRequest.setValue(profile.userAgent, forHTTPHeaderField: "User-Agent")
        refreshRequest.timeoutInterval = 10
        let (data, response) = try await DiagnosticJournal.shared.exchange(.renew) {
            try await VehicleCloudProfile.data(for: refreshRequest, session: session)
        }
        try checkSession()
        let status = (response as? HTTPURLResponse)?.statusCode ?? 0
        let body = try? JSONSerialization.jsonObject(with: data) as? [String: Any]
        if (status == 400 || status == 401 || (200..<300).contains(status)),
           body?["error"] as? String == "invalid_grant" {
            throw APIError(message: "登录已失效，请重新登录", isAuthenticationFailure: true)
        }
        guard (200..<300).contains(status), let json = body, text(json["status_code"], "") == "0",
              let token = json["access_token"] as? String, !token.isEmpty else {
            throw APIError(message: "登录续期暂未成功，已保留本机登录信息，请稍后重试")
        }
        let seconds = max(1, min(int(json["expires_in"], 7200), 31_536_000))
        try KeychainStore.withSession(owner) {
            if let next = json["refresh_token"] as? String, !next.isEmpty {
                try KeychainStore.set(next, for: "refresh")
            }
            try KeychainStore.set(token, for: "token")
            try KeychainStore.set(String(Date().addingTimeInterval(TimeInterval(seconds)).timeIntervalSince1970), for: "expiresAt")
        }
    }

    private func encrypt(_ data: Data, publicKey: String) throws -> String {
        guard let der = Data(base64Encoded: publicKey) else { throw APIError(message: "车辆公钥无效") }
        let attrs: [String: Any] = [kSecAttrKeyType as String: kSecAttrKeyTypeRSA,
                                    kSecAttrKeyClass as String: kSecAttrKeyClassPublic]
        var error: Unmanaged<CFError>?
        guard let key = SecKeyCreateWithData(der as CFData, attrs as CFDictionary, &error),
              let output = SecKeyCreateEncryptedData(key, .rsaEncryptionOAEPSHA256, data as CFData, &error) else {
            if let error { throw error.takeRetainedValue() }
            throw APIError(message: "指令加密失败")
        }
        return (output as Data).base64EncodedString()
    }

    private func required(_ key: String) throws -> String {
        guard let value = KeychainStore.get(key), !value.isEmpty else { throw APIError(message: key == "token" ? "请先登录" : "未绑定车辆") }
        return value
    }

    private func mediaURL(_ value: String) -> URL? {
        let trimmed = value.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return nil }
        if trimmed.hasPrefix("//") { return URL(string: "https:" + trimmed) }
        if let url = URL(string: trimmed), url.scheme != nil { return url }
        return URL(string: trimmed, relativeTo: base)?.absoluteURL
    }
}

private extension Duration {
    var timeInterval: TimeInterval {
        let parts = components
        return Double(parts.seconds) + Double(parts.attoseconds) / 1e18
    }
}

private extension String {
    var urlEncoded: String {
        let unescaped = CharacterSet(charactersIn: "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-._*")
        return addingPercentEncoding(withAllowedCharacters: unescaped) ?? self
    }
}
private func text(_ value: Any?, _ fallback: String) -> String { (value as? String) ?? value.map(String.init(describing:)) ?? fallback }
private func int(_ value: Any?, _ fallback: Int = -1) -> Int { (value as? NSNumber)?.intValue ?? Int(value as? String ?? "") ?? fallback }
private func explicitInteger(_ value: Any?) -> Int? {
    if let string = value as? String { return Int(string.trimmingCharacters(in: .whitespacesAndNewlines)) }
    guard let number = value as? NSNumber, CFGetTypeID(number) != CFBooleanGetTypeID() else { return nil }
    return Int(exactly: number.doubleValue)
}
private func firstInt(_ d: [String: Any], _ keys: [String], _ fallback: Int = 0) -> Int { keys.lazy.map { int(d[$0]) }.first { $0 >= 0 } ?? fallback }
private func firstDouble(_ d: [String: Any], _ keys: [String]) -> Double { keys.lazy.compactMap { (d[$0] as? NSNumber)?.doubleValue ?? Double(d[$0] as? String ?? "") }.first ?? 0 }
private func optionalDouble(_ d: [String: Any], _ keys: [String]) -> Double? { keys.lazy.compactMap { (d[$0] as? NSNumber)?.doubleValue ?? Double(d[$0] as? String ?? "") }.first }
private func firstText(_ d: [String: Any], _ keys: [String], _ fallback: String) -> String { keys.lazy.map { text(d[$0], "") }.first { !$0.isEmpty } ?? fallback }
private func firstBool(_ d: [String: Any], _ keys: [String]) -> Bool {
    keys.lazy.compactMap { boolean(d[$0]) }.first ?? false
}

private func boolean(_ value: Any?) -> Bool? {
    if let number = value as? NSNumber { return number.boolValue }
    switch (value as? String)?.lowercased() {
    case "true", "1": return true
    case "false", "0": return false
    default: return nil
    }
}
