import BackgroundTasks
import Foundation
import LocalAuthentication
import UIKit
import UserNotifications
import WidgetKit

@MainActor
final class AppSession: ObservableObject {
    nonisolated static let hourlyVehicleWakeEnabledKey = "monitor.hourlyVehicleWakeEnabled"
    nonisolated static let hourlyVehicleWakeTaskIdentifier = "cn.eado1027.ios.hourly-vehicle-status"
    nonisolated private static let hourlyVehicleWakeInterval: TimeInterval = 60 * 60
    private static let hourlyVehicleWakeEnabledAtKey = "monitor.hourlyVehicleWakeEnabledAt"
    private static let lastLiveVehicleStatusAttemptKey = "monitor.lastLiveVehicleStatusAttempt"
    private enum VehicleAuthentication { case biometricsOnly, deviceOwner }
    private struct AirControlContext: Equatable {
        let token: String
        let carID: String
        let account: String?
    }

    @Published var loggedIn = KeychainStore.get("token") != nil
    @Published var status = SharedStore.loadStatus()
    @Published private(set) var drivingIgnition: DrivingIgnitionObservation?
    @Published private(set) var drivingTripEnd: DrivingTripEndObservation?
    @Published var busy = false
    @Published private(set) var vehicleActionInProgress = false
    @Published private(set) var stowProgress: String?
    @Published private(set) var airProgress: String?
    @Published var message: String?
    @Published var pendingCommand: VehicleCommand?
    @Published var photos: [RemotePhoto] = []
    @Published private(set) var operationRecords: [VehicleOperationRecord] = []
    @Published private(set) var operationRecordsLoading = false
    @Published private(set) var operationRecordsError: String?
    @Published var lowVoltageWarning: String?
    @Published private(set) var modelFeedback: VehicleModelFeedback?
    private var stowWasBackgrounded = false
    private var refreshID: UUID?
    private enum Credential: CaseIterable {
        case login, air
        var refreshKey: String { self == .login ? "refresh" : "openRefresh" }
        var expiryKey: String { self == .login ? "expiresAt" : "openExpiresAt" }
    }
    private var renewalRetryAfter: [Credential: Date] = [:]
    private var renewalRunning = false
    private var rejectedSession: UUID?
    private var automaticVehicleStatusTask: Task<Void, Never>?

    var hasControlPIN: Bool { !(KeychainStore.get("controlPIN") ?? "").isEmpty }

    var drivingActivityScope: String? {
        guard loggedIn else { return nil }
        return CarStatusSiriCache.scope(account: KeychainStore.get("phone"), carID: KeychainStore.get("carId"))
    }

    private func observeIgnition(_ status: VehicleStatus, scope: String?) {
        guard let scope, scope == drivingActivityScope else { return }
        let observation = DrivingIgnitionObservation(scope: scope, status: status, now: Date())
        if let prior = drivingIgnition, prior.scope == scope, let terminalTime = status.terminalTime,
           terminalTime < prior.observedAt, observation != nil { return }
        if drivingIgnition != observation { drivingIgnition = observation }
    }

    func saveControlPIN(_ pin: String) throws {
        let value = pin.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !value.isEmpty else { throw APIError(message: "请输入控车码") }
        try KeychainStore.set(value, for: "controlPIN")
    }

    func savedControlPIN() -> String { KeychainStore.get("controlPIN") ?? "" }

    func restore() async {
        guard loggedIn else { return }
        await refresh()
    }

    private var hourlyVehicleWakeEnabled: Bool {
        UserDefaults.standard.bool(forKey: Self.hourlyVehicleWakeEnabledKey)
    }

    private var hourlyVehicleWakeContext: (vehicleID: String, account: String, scope: String)? {
        guard loggedIn, let token = KeychainStore.get("token"), !token.isEmpty,
              let vehicleID = KeychainStore.get("carId"), !vehicleID.isEmpty,
              let account = KeychainStore.get("phone"), !account.isEmpty,
              let scope = CarStatusSiriCache.scope(account: account, carID: vehicleID) else { return nil }
        return (vehicleID, account, scope)
    }

    var hourlyVehicleWakeIsPausedForLowVoltage: Bool {
        let threshold = UserDefaults.standard.object(forKey: "monitor.lowVoltageThreshold") as? Double ?? 12.2
        guard let scope = hourlyVehicleWakeContext?.scope,
              let voltage = CarStatusSiriCache.voltage(for: scope),
              (6...16).contains(voltage) else { return false }
        return voltage < threshold
    }

    nonisolated static func nextHourlyVehicleWakeDate(enabledAt: Date, lastAttempt: Date?) -> Date {
        max(enabledAt, lastAttempt ?? .distantPast).addingTimeInterval(hourlyVehicleWakeInterval)
    }

    private func nextHourlyVehicleWakeDate(now: Date = .now) -> Date? {
        guard hourlyVehicleWakeEnabled, hourlyVehicleWakeContext != nil,
              !hourlyVehicleWakeIsPausedForLowVoltage else { return nil }
        let defaults = UserDefaults.standard
        let enabledAt: Date
        if let saved = defaults.object(forKey: Self.hourlyVehicleWakeEnabledAtKey) as? Date {
            enabledAt = saved
        } else {
            enabledAt = now
            defaults.set(now, forKey: Self.hourlyVehicleWakeEnabledAtKey)
        }
        let lastAttempt = defaults.object(forKey: Self.lastLiveVehicleStatusAttemptKey) as? Date
        return Self.nextHourlyVehicleWakeDate(enabledAt: enabledAt, lastAttempt: lastAttempt)
    }

    private func recordLiveVehicleStatusAttempt(at time: Date = .now) {
        let defaults = UserDefaults.standard
        let last = defaults.object(forKey: Self.lastLiveVehicleStatusAttemptKey) as? Date
        if time > (last ?? .distantPast) {
            defaults.set(time, forKey: Self.lastLiveVehicleStatusAttemptKey)
        }
    }

    func reconcileHourlyVehicleWakeSchedule() {
        let defaults = UserDefaults.standard
        if !hourlyVehicleWakeEnabled {
            defaults.removeObject(forKey: Self.hourlyVehicleWakeEnabledAtKey)
            automaticVehicleStatusTask?.cancel()
        } else if hourlyVehicleWakeContext == nil || hourlyVehicleWakeIsPausedForLowVoltage {
            automaticVehicleStatusTask?.cancel()
        }
        scheduleBackgroundRefresh()
    }

    private func dueDate(for credential: Credential) -> Date? {
        guard loggedIn, rejectedSession != KeychainStore.sessionID,
              let refresh = KeychainStore.get(credential.refreshKey), !refresh.isEmpty else { return nil }
        let expiry = TimeInterval(KeychainStore.get(credential.expiryKey) ?? "") ?? 0
        return LoginMaintenance.due(expires: expiry.isFinite ? expiry : 0, retryAfter: renewalRetryAfter[credential])
    }

    private var renewalDue: Date? {
        Credential.allCases.compactMap { dueDate(for: $0) }.min()
    }

    private func scheduleBackgroundRefresh(notBefore: Date? = nil) {
        let identifier = Self.hourlyVehicleWakeTaskIdentifier
        let scheduler = BGTaskScheduler.shared
        guard let due = LoginMaintenance.next(renewal: renewalDue, vehicle: nextHourlyVehicleWakeDate()),
              UIApplication.shared.backgroundRefreshStatus == .available else {
            scheduler.cancel(taskRequestWithIdentifier: identifier)
            return
        }
        let request = BGAppRefreshTaskRequest(identifier: identifier)
        request.earliestBeginDate = max(due, notBefore ?? .now)
        try? scheduler.submit(request)
    }

    // Only the maintenance jobs call this method. Never make a vehicle
    // command wait for a refresh, or renew as a side effect of a response.
    private func maintainLoginIfDue() async {
        guard !Task.isCancelled, !renewalRunning else { return }
        let owner = KeychainStore.sessionID
        renewalRunning = true
        defer { renewalRunning = false }
        for credential in Credential.allCases {
            guard owner == KeychainStore.sessionID, !Task.isCancelled else { return }
            guard let due = dueDate(for: credential), due <= .now else { continue }
            if vehicleActionInProgress {
                renewalRetryAfter[credential] = Date().addingTimeInterval(60)
                continue
            }
            let event: StaticString = credential == .login ? "登录续期" : "空调授权续期"
            DiagnosticJournal.shared.record(.account, event, .begin)
            do {
                switch credential {
                case .login: try await APIClient.shared.renewLoginInBackground(owner: owner)
                case .air: try await APIClient.shared.renewAirInBackground(owner: owner)
                }
                guard owner == KeychainStore.sessionID else { return }
                DiagnosticJournal.shared.record(.account, event, .ok)
                let expiry = TimeInterval(KeychainStore.get(credential.expiryKey) ?? "") ?? 0
                let lifetime = expiry - Date().timeIntervalSince1970
                renewalRetryAfter[credential] = Date().addingTimeInterval(max(60, lifetime * 0.5))
            } catch let error as APIError where error.isAuthenticationFailure {
                DiagnosticJournal.shared.failure(.account, event, error)
                rejectedSession = owner
                return
            } catch {
                DiagnosticJournal.shared.failure(.account, event, error)
                if owner == KeychainStore.sessionID { renewalRetryAfter[credential] = Date().addingTimeInterval(300) }
            }
        }
    }

    func handleBackgroundRefresh() async {
        DiagnosticJournal.shared.record(.app, "后台刷新调度")
        guard !Task.isCancelled else { return }
        // Leave a fallback request in case iOS ends the background window.
        scheduleBackgroundRefresh(notBefore: Date().addingTimeInterval(300))
        defer { scheduleBackgroundRefresh(notBefore: Date().addingTimeInterval(60)) }
        await maintainLoginIfDue()
        await refreshHourlyVehicleIfDue()
    }

    // iOS may skip a scheduled wake. Catch up independently when the app
    // resumes and keep a timer while it stays open, including across Face ID.
    func runLoginMaintenance() async {
        while !Task.isCancelled, let due = renewalDue {
            let delay = max(0, due.timeIntervalSinceNow)
            do { try await Task.sleep(for: .seconds(min(delay, 300))) } catch { return }
            guard !Task.isCancelled else { return }
            if renewalRunning {
                do { try await Task.sleep(for: .seconds(1)) } catch { return }
                continue
            }
            await maintainLoginIfDue()
            scheduleBackgroundRefresh()
        }
    }

    func runHourlyVehicleWakeInForeground() async {
        while !Task.isCancelled, let due = nextHourlyVehicleWakeDate() {
            let delay = max(0, due.timeIntervalSinceNow)
            do { try await Task.sleep(for: .seconds(delay)) } catch { return }
            guard !Task.isCancelled, UIApplication.shared.applicationState == .active else { return }
            await refreshHourlyVehicleIfDue()
            if Task.isCancelled { return }
            scheduleBackgroundRefresh()
            // When an unrelated operation is busy and an attempt was skipped,
            // don't spin while waiting for that operation to finish.
            if let next = nextHourlyVehicleWakeDate(), next <= .now {
                do { try await Task.sleep(for: .seconds(60)) } catch { return }
            }
        }
    }

    private func refreshHourlyVehicleIfDue() async {
        guard !Task.isCancelled, !busy, !vehicleActionInProgress,
              refreshID == nil, automaticVehicleStatusTask == nil,
              let due = nextHourlyVehicleWakeDate(), due <= .now,
              let context = hourlyVehicleWakeContext else { return }
        let id = UUID()
        refreshID = id
        busy = true
        // Count failed/cancelled attempts too; never retry a wake immediately.
        recordLiveVehicleStatusAttempt()
        let task = Task { [weak self] in
            guard let self, !Task.isCancelled, self.hourlyVehicleWakeEnabled else { return }
            do {
                DiagnosticJournal.shared.record(.status, "定时刷新", .begin)
                let reading = try await APIClient.shared.hourlyStatus(vehicleID: context.vehicleID, account: context.account)
                guard !Task.isCancelled, self.hourlyVehicleWakeEnabled, self.refreshID == id,
                      self.hourlyVehicleWakeContext?.scope == context.scope else { return }
                DiagnosticJournal.shared.record(.status, "定时刷新", .ok)
                var next = reading.status
                // Hourly mode never makes a separate location request.
                if CarStatusSiriCache.hasSnapshot(for: self.status, scope: context.scope) {
                    next.latitude = self.status.latitude
                    next.longitude = self.status.longitude
                }
                self.status = next
                self.observeIgnition(next, scope: context.scope)
                reading.save(next)
                WidgetCenter.shared.reloadAllTimelines()
                self.checkBatteryVoltage(next.voltage, allowPermissionPrompt: false)
            } catch {
                DiagnosticJournal.shared.failure(.status, "定时刷新", error)
                // Background network/auth failures don't block or interrupt the UI.
            }
        }
        automaticVehicleStatusTask = task
        await withTaskCancellationHandler {
            await task.value
        } onCancel: {
            task.cancel()
        }
        automaticVehicleStatusTask = nil
        if refreshID == id {
            refreshID = nil
            busy = false
        }
    }

    func refresh(force: Bool = false) async {
        guard loggedIn, !vehicleActionInProgress, refreshID == nil else { return }
        let id = UUID()
        refreshID = id
        busy = true
        defer {
            if refreshID == id {
                refreshID = nil
                busy = false
            }
        }

        if force {
            do { try await updateVehicleStatus() }
            catch is CancellationError { return }
            catch let error as URLError where error.code == .cancelled { return }
            catch let error as APIError where error.isAuthenticationFailure {
                if refreshID == id && loggedIn { message = "登录已失效，请重新登录后刷新车况。" }
                return
            }
            catch where refreshID == id && loggedIn { message = error.localizedDescription }
            catch { return }
        } else {
            checkBatteryVoltage(status.voltage)
        }

        guard refreshID == id, loggedIn, !Task.isCancelled,
              let carID = KeychainStore.get("carId"), !carID.isEmpty else { return }
        let account = KeychainStore.get("phone")
        if let fetchedPhotos = try? await APIClient.shared.photos(),
           refreshID == id, loggedIn, !Task.isCancelled,
           KeychainStore.get("carId") == carID, KeychainStore.get("phone") == account {
            photos = fetchedPhotos
        }
    }

    /// Loads only the latest twenty control-history rows when the user opens
    /// the operation-records page. It is intentionally not part of the normal
    /// vehicle refresh, so refreshing the dashboard does not add another API
    /// request or wake the vehicle.
    func refreshOperationRecords() async {
        guard loggedIn, !operationRecordsLoading else { return }
        operationRecordsLoading = true
        operationRecordsError = nil
        defer { operationRecordsLoading = false }
        do {
            let rows = try await APIClient.shared.operationRecords(limit: 20)
            guard loggedIn, !Task.isCancelled else { return }
            operationRecords = Array(rows.prefix(20))
        } catch is CancellationError {
        } catch let error as APIError where error.isAuthenticationFailure {
            operationRecordsError = "登录已失效，请重新登录。"
        } catch {
            operationRecordsError = error.localizedDescription
        }
    }

    func observeOnboardTripEnd(_ recordings: [PhoneTripTrack], now: Date = .now) {
        guard let scope = drivingActivityScope, let vehicleScope = PhoneTrackVehicleScope.current() else {
            drivingTripEnd = nil
            return
        }
        if drivingTripEnd?.scope != scope { drivingTripEnd = nil }
        guard let latest = recordings.lazy.filter({
            $0.vehicleScope == vehicleScope && $0.onboardFilename != nil
                && $0.endedAt > $0.startedAt && $0.endedAt <= now.addingTimeInterval(60)
        }).map(\.endedAt).max(), latest > (drivingTripEnd?.observedAt ?? .distantPast) else { return }
        drivingTripEnd = DrivingTripEndObservation(scope: scope, observedAt: latest)
    }

    private func clearRefreshSession() {
        if refreshID != nil { busy = false }
        refreshID = nil
        drivingTripEnd = nil
    }

    private func updateVehicleStatus() async throws {
        recordLiveVehicleStatusAttempt()
        let scope = drivingActivityScope
        DiagnosticJournal.shared.record(.status, "读取车况", .begin)
        let fetched: VehicleStatus
        do {
            fetched = try await APIClient.shared.status()
            DiagnosticJournal.shared.record(.status, "读取车况", .ok)
        } catch {
            DiagnosticJournal.shared.failure(.status, "读取车况", error)
            throw error
        }
        status = fetched
        observeIgnition(fetched, scope: scope)
        let location = try? await APIClient.shared.location()
        if let location { status.latitude = location.0; status.longitude = location.1; SharedStore.save(status) }
        WidgetCenter.shared.reloadAllTimelines()
        checkBatteryVoltage(status.voltage)
        if loggedIn, let scope = PhoneTrackVehicleScope.current() {
            await MaintenanceReminderView.checkMileage(odometer: status.odometer, vehicleScope: scope)
        }
    }

    func login(phone: String, code: String) async {
        busy = true
        defer { busy = false }
        CarStatusSiriCache.clear()
        operationRecords = []
        operationRecordsError = nil
        do {
            DiagnosticJournal.shared.record(.account, "登录", .begin)
            _ = try await APIClient.shared.login(phone: phone, code: code)
            DiagnosticJournal.shared.record(.account, "登录", .ok)
            renewalRetryAfter.removeAll()
            rejectedSession = nil
            loggedIn = true
            scheduleBackgroundRefresh()
            await refresh(force: true)
        }
        catch {
            DiagnosticJournal.shared.failure(.account, "登录", error)
            message = error.localizedDescription
        }
    }

    func sendCode(phone: String) async {
        guard !busy else { return }
        busy = true
        defer { busy = false }
        do {
            try await APIClient.shared.sendCode(phone: phone)
            DiagnosticJournal.shared.record(.account, "申请验证码", .ok)
            message = "验证码已发送"
        } catch {
            DiagnosticJournal.shared.failure(.account, "申请验证码", error)
            message = error.localizedDescription
        }
    }

    /// Only the in-app control tiles use the single-tap biometric path.
    func executeQuickControl(_ command: VehicleCommand) async {
        guard UIApplication.shared.applicationState == .active else { return }
        await execute(command, authentication: .biometricsOnly)
    }

    func execute(_ command: VehicleCommand) async {
        await execute(command, authentication: .deviceOwner)
    }

    /// Standalone air component entry point. Temperature is an optional
    /// 16–32℃ target applied only when opening the air conditioning.
    func executeAir(_ on: Bool, targetTemperature: Int? = nil) async {
        guard UIApplication.shared.applicationState == .active else { return }
        let command: VehicleCommand = on ? .openAir : .closeAir
        await executeAirControl(command, targetTemperature: targetTemperature, authentication: .biometricsOnly)
    }

    private func execute(_ command: VehicleCommand, authentication: VehicleAuthentication) async {
        guard !busy, !vehicleActionInProgress, loggedIn, !Task.isCancelled else { return }
        if !command.requiresControlPIN {
            await executeAirControl(command, targetTemperature: nil, authentication: authentication)
            return
        }
        guard let context = controlContext(showProblem: true) else { return }
        // Reserve the action across the biometric await, not just during networking.
        vehicleActionInProgress = true
        defer { vehicleActionInProgress = false }
        guard await authenticate(reason: "验证后执行“\(command.title)”", using: authentication) else { return }
        guard loggedIn, !Task.isCancelled else { return }
        guard controlContext() == context else {
            message = "车辆或登录状态已变化，请重新操作"
            return
        }

        busy = true
        modelFeedback = nil
        defer { busy = false }
        do {
            let result = try await APIClient.shared.execute(command, context: context)
            // Publish the receipt independently of the model, status and location.
            message = result.receiptText(for: command)
            let warning = await refreshAfterControl()
            if loggedIn && controlContext() == context {
                modelFeedback = result.modelFeedback(for: command, refreshWarning: warning)
            }
        } catch let notice as ControlNotice {
            message = notice.text
        } catch {
            message = "\(command.title)：\(error.localizedDescription)"
        }
    }

    private func refreshAfterControl() async -> String? {
        do { try await updateVehicleStatus() }
        catch is CancellationError { return nil }
        catch let error as URLError where error.code == .cancelled { return nil }
        catch { return "车况刷新失败：\(error.localizedDescription)" }
        return nil
    }

    private func executeAirControl(_ command: VehicleCommand, targetTemperature: Int?,
                                   authentication: VehicleAuthentication) async {
        guard let context = airControlContext(showProblem: true) else { return }
        vehicleActionInProgress = true
        defer { vehicleActionInProgress = false }
        guard await authenticate(reason: "验证后执行“\(command.title)”", using: authentication),
              !Task.isCancelled, loggedIn, UIApplication.shared.applicationState != .background else { return }
        guard airControlContext() == context else {
            message = "车辆或登录状态已变化，请重新操作"
            return
        }

        busy = true
        defer { busy = false }
        await DiagnosticJournal.$operation.withValue(UUID()) {
            do {
                DiagnosticJournal.shared.record(.control, command == .openAir ? "开启空调" : "关闭空调", .begin)
                let owner = KeychainStore.sessionID
                let result = try await APIClient.shared.executeAir(command == .openAir,
                                                                    targetTemperature: targetTemperature,
                                                                    expectedCarID: context.carID,
                                                                    expectedToken: context.token)
                guard loggedIn, owner == KeychainStore.sessionID, airControlContext() == context else { return }
                let log = DiagnosticJournal.shared
                log.record(.control, "空调指令提交成功", .ok)
                var state = result.execution
                if state == .waiting {
                    if let window = result.window {
                        airProgress = "已提交，正在查询空调执行结果"
                        state = await APIClient.shared.airReceipt(taskID: result.taskID, on: command == .openAir,
                            carID: context.carID, token: context.token, owner: owner, window: window)
                        airProgress = nil
                    } else { state = .missingID }
                }
                guard loggedIn, owner == KeychainStore.sessionID, airControlContext() == context else { return }
                let opening = command == .openAir
                let notice: String
                switch state {
                case .completed:
                    log.record(.control, opening ? "开启空调执行成功" : "关闭空调执行成功", .ok)
                    notice = "\(command.title)：执行成功"
                case .failed(let reason):
                    notice = log.recordAirFailure(opening: opening, kind: .failed, reason: reason)
                case .timeout(let reason):
                    notice = log.recordAirFailure(opening: opening, kind: .timeout, reason: reason)
                case .offline(let reason):
                    notice = log.recordAirFailure(opening: opening, kind: .offline, reason: reason)
                case .missingID:
                    log.record(.control, "空调回执关联信息异常", .pending)
                    notice = "\(command.title)：提交成功，无法唯一关联回执，请查看操作记录"
                case .expired:
                    log.record(.control, "空调回执查询授权失效", .auth)
                    notice = "\(command.title)：提交成功，查询回执时登录已失效，请查看操作记录"
                case .unavailable:
                    log.record(.control, "空调回执查询不可用", .pending)
                    notice = "\(command.title)：提交成功，暂时无法查询回执，请查看操作记录"
                case .waiting:
                    log.record(.control, "尚未匹配空调最终回执", .pending)
                    notice = "\(command.title)：提交成功，尚未收到本次执行结果，请查看操作记录"
                }
                message = notice
                if !Task.isCancelled { _ = await refreshAfterControl() }
            } catch CloudAirProtocol.Failure.rejected(let reason) {
                guard loggedIn, airControlContext() == context else { return }
                message = DiagnosticJournal.shared.recordAirFailure(opening: command == .openAir, kind: .rejected, reason: reason)
            } catch {
                DiagnosticJournal.shared.failure(.control, "空调指令", error)
                message = "\(command.title)：\(error.localizedDescription)"
            }
        }
    }

    /// An explicit foreground gesture authorizes only this fixed, sequential routine.
    func stowVehicle() async {
        guard UIApplication.shared.applicationState == .active, !busy, !vehicleActionInProgress,
              loggedIn, !Task.isCancelled, let context = controlContext(showProblem: true) else { return }
        guard !hasRecentMovingSample else {
            message = "最近一次车况显示车辆仍在行驶。请停车后再使用一键收车。"
            return
        }
        vehicleActionInProgress = true
        stowWasBackgrounded = false
        stowProgress = "等待 Face ID 验证"
        defer {
            vehicleActionInProgress = false
            stowProgress = nil
            stowWasBackgrounded = false
        }
        guard await authenticate(reason: "一键收车：依次关车窗、关天窗、锁车", using: .biometricsOnly) else { return }

        DiagnosticJournal.shared.record(.control, "一键收车", .begin)
        let commands = VehicleStowSequence.commands
        let canContinue: @MainActor @Sendable () -> Bool = { [self] in
            !Task.isCancelled && loggedIn && !stowWasBackgrounded && !hasRecentMovingSample
                && UIApplication.shared.applicationState != .background && controlContext() == context
        }
        modelFeedback = nil
        let result = await VehicleStowSequence.run(canContinue: canContinue) { command in
            let step = (commands.firstIndex(of: command) ?? 0) + 1
            self.stowProgress = "第 \(step)/\(commands.count) 步 · \(self.stowStepTitle(command))"
            return try await APIClient.shared.execute(command, context: context, mayDispatch: canContinue)
        }
        guard loggedIn else { return }
        guard controlContext() == context else {
            message = "车辆或登录状态已变化，收车已停止。"
            return
        }
        let skipped = result.alreadyClosed.map {
            $0 == .closeWindow ? "车窗原本已关闭" : "天窗原本已关闭"
        }
        if let step = result.stoppedAt, let reason = result.reason {
            var headline = "收车在「\(stowStepTitle(step))」停止。"
            let detail: String
            switch reason {
            case .interrupted:
                DiagnosticJournal.shared.record(.control, "一键收车", .stopped)
                detail = "操作已中止，未继续后续步骤。"
            case .notConfirmed(let outcome):
                DiagnosticJournal.shared.record(.control, "一键收车", .stopped)
                detail = "\(outcome.message)。后续步骤未发送。"
            case .failed(let error):
                let name: StaticString = step == .closeWindow ? "关车窗" : (step == .closeSunroof ? "关天窗" : "锁车")
                headline = DiagnosticJournal.shared.recordStowFailure(step: name, reason: error)
                detail = "后续步骤未发送。"
            }
            let earlier = (result.completed.filter { !result.alreadyClosed.contains($0) }.map(stowStepTitle) + skipped)
                .joined(separator: "、")
            let confirmed = earlier.isEmpty ? nil : "已确认：\(earlier)"
            message = [headline, confirmed, detail]
                .compactMap { $0 }.joined(separator: "\n")
        } else {
            DiagnosticJournal.shared.record(.control, "一键收车", .ok)
            let closedDetail = skipped.isEmpty ? nil : skipped.joined(separator: "；") + "。"
            message = ["收车完成：车窗、天窗已确认关闭，锁车成功。", closedDetail].compactMap { $0 }.joined(separator: "\n")
            if result.completed.last == .lock {
                modelFeedback = VehicleControlOutcome.completed.modelFeedback(for: .lock)
            }
        }
        // Deliberately do not refresh status here. A command receipt isn't a fresh vehicle snapshot.
    }

    func interruptStowForBackground() {
        if stowProgress != nil { stowWasBackgrounded = true }
    }

    private var hasRecentMovingSample: Bool {
        guard status.reportedOnline != false, let time = status.terminalTime,
              (-5...60).contains(Date().timeIntervalSince(time)) else { return false }
        return status.speed.isFinite && status.speed > 0
    }

    private func controlContext(showProblem: Bool = false) -> VehicleControlContext? {
        let owner = KeychainStore.sessionID
        guard let pin = KeychainStore.get("controlPIN"), !pin.isEmpty else {
            if showProblem { message = "请先在设置中保存控车码" }
            return nil
        }
        guard let token = KeychainStore.get("token"), !token.isEmpty,
              let carID = KeychainStore.get("carId"), !carID.isEmpty else {
            if showProblem { message = "请先登录并确认已绑定车辆" }
            return nil
        }
        guard owner == KeychainStore.sessionID else { return nil }
        return VehicleControlContext(pin: pin, owner: owner, carID: carID, account: KeychainStore.get("phone"))
    }

    private func airControlContext(showProblem: Bool = false) -> AirControlContext? {
        guard let token = KeychainStore.get("token"), !token.isEmpty,
              let carID = KeychainStore.get("carId"), !carID.isEmpty else {
            if showProblem { message = "请先登录并确认已绑定车辆" }
            return nil
        }
        return AirControlContext(token: token, carID: carID, account: KeychainStore.get("phone"))
    }

    private func stowStepTitle(_ command: VehicleCommand) -> String {
        switch command {
        case .closeWindow: "关车窗"
        case .closeSunroof: "关天窗"
        default: command.title
        }
    }

    func acknowledgeModelFeedback(_ id: UUID) {
        if modelFeedback?.id == id { modelFeedback = nil }
    }

    func capturePhoto() async {
        guard !busy, !vehicleActionInProgress, loggedIn,
              let context = controlContext(showProblem: true) else { return }
        vehicleActionInProgress = true
        defer { vehicleActionInProgress = false }
        guard await authenticate(reason: "确认调用车辆摄像头拍照"),
              loggedIn, controlContext() == context, UIApplication.shared.applicationState != .background else { return }
        busy = true
        defer { busy = false }
        do {
            let result = try await APIClient.shared.capturePhoto(context: context)
            message = result == .completed ? "车外拍照成功" : "车外拍照：\(result.message)"
            try? await Task.sleep(for: .seconds(3))
            if let updated = try? await APIClient.shared.photos() { photos = updated }
        } catch let notice as ControlNotice {
            message = notice.text
        } catch { message = "车外拍照：\(error.localizedDescription)" }
    }

    func logout() {
        DiagnosticJournal.shared.record(.account, "退出登录")
        message = nil
        UserDefaults.standard.set(false, forKey: Self.hourlyVehicleWakeEnabledKey)
        loggedIn = false
        renewalRetryAfter.removeAll()
        rejectedSession = nil
        reconcileHourlyVehicleWakeSchedule()
        KeychainStore.deleteAll()
        CarStatusSiriCache.clear()
        drivingIgnition = nil
        status = VehicleStatus()
        SharedStore.save(status)
        WidgetCenter.shared.reloadAllTimelines()
        modelFeedback = nil
        operationRecords = []
        operationRecordsError = nil
        clearRefreshSession()
    }

    func handle(url: URL) {
        guard url.scheme == "eado1027", url.host == "command",
              let value = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems?.first(where: { $0.name == "value" })?.value,
              let command = VehicleCommand(rawValue: value) else { return }
        pendingCommand = command
    }

    private func authenticate(reason: String, using authentication: VehicleAuthentication = .deviceOwner) async -> Bool {
        DiagnosticJournal.shared.record(.control, "本机身份验证", .begin)
        let policy: LAPolicy = authentication == .biometricsOnly ? .deviceOwnerAuthenticationWithBiometrics : .deviceOwnerAuthentication
        let context = LAContext()
        context.localizedFallbackTitle = authentication == .biometricsOnly ? "" : "使用手机密码"
        defer { context.invalidate() }
        var error: NSError?
        guard context.canEvaluatePolicy(policy, error: &error) else {
            authenticationFailure(error, using: authentication)
            return false
        }
        do {
            let passed = try await context.evaluatePolicy(policy, localizedReason: reason)
            DiagnosticJournal.shared.record(.control, "本机身份验证", passed ? .ok : .failed)
            return passed
        }
        catch {
            authenticationFailure(error, using: authentication)
            return false
        }
    }

    private func authenticationFailure(_ error: Error?, using authentication: VehicleAuthentication) {
        DiagnosticJournal.shared.record(.control, "本机身份验证", .failed)
        switch (error as? LAError)?.code {
        case .userCancel, .appCancel, .systemCancel: return
        case .biometryLockout where authentication == .biometricsOnly:
            message = "Face ID 暂时锁定，请先用手机密码解锁 iPhone 再重试。未发送指令。"
        case .biometryNotEnrolled where authentication == .biometricsOnly,
             .biometryNotAvailable where authentication == .biometricsOnly:
            message = "Face ID 不可用。请在 iPhone 设置中启用并允许 1027EADO 使用。未发送指令。"
        default:
            message = authentication == .biometricsOnly ? "Face ID 验证未通过，未发送指令。" : (error?.localizedDescription ?? "身份验证未通过")
        }
    }

    private func checkBatteryVoltage(_ voltage: Double, allowPermissionPrompt: Bool = true) {
        let defaults = UserDefaults.standard
        let enabled = defaults.object(forKey: "monitor.lowVoltageEnabled") as? Bool ?? true
        let threshold = defaults.object(forKey: "monitor.lowVoltageThreshold") as? Double ?? 12.2
        guard enabled, voltage >= 6, voltage <= 16, voltage < threshold else {
            lowVoltageWarning = nil
            return
        }
        let severe = voltage < 12.0
        lowVoltageWarning = String(format: severe ? "电瓶电压仅 %.1fV，建议尽快检查或充电" : "电瓶电压偏低：%.1fV，请留意车辆启动情况", voltage)

        let lastTime = defaults.double(forKey: "monitor.lastVoltageAlertTime")
        let lastVoltage = defaults.double(forKey: "monitor.lastVoltageAlertValue")
        guard Date().timeIntervalSince1970 - lastTime > 6 * 3600 || abs(lastVoltage - voltage) >= 0.3 else { return }
        defaults.set(Date().timeIntervalSince1970, forKey: "monitor.lastVoltageAlertTime")
        defaults.set(voltage, forKey: "monitor.lastVoltageAlertValue")

        let center = UNUserNotificationCenter.current()
        Task {
            let settings = await center.notificationSettings()
            let granted: Bool
            switch settings.authorizationStatus {
            case .authorized, .provisional, .ephemeral:
                granted = true
            case .notDetermined where allowPermissionPrompt:
                granted = (try? await center.requestAuthorization(options: [.alert, .sound])) == true
            default:
                granted = false
            }
            guard granted else { return }
            let content = UNMutableNotificationContent()
            content.title = severe ? "车辆电瓶电压严重偏低" : "车辆电瓶电压偏低"
            content.body = String(format: "当前上报电压 %.1fV。为避免亏电，请及时检查车辆。", voltage)
            content.sound = .default
            try? await center.add(UNNotificationRequest(identifier: "cn.eado1027.ios.low-voltage", content: content, trigger: nil))
        }
    }
}

