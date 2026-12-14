import Combine
@preconcurrency import CoreLocation
import Foundation
import UIKit

struct PhoneTrackIslandTelemetry: Equatable {
    let sampledAt: Date
    let speedKmh: Int?
    let distanceMeters: Int
}

@MainActor
final class PhoneTrackRecorder: NSObject, ObservableObject, @preconcurrency CLLocationManagerDelegate {
    static let shared = PhoneTrackRecorder()

    @Published private(set) var recordings: [PhoneTripTrack] = []
    @Published private(set) var startedAt: Date?
    @Published private(set) var pointCount = 0
    @Published private(set) var isStarting = false
    @Published private(set) var message: String?
    @Published private(set) var islandTelemetry: PhoneTrackIslandTelemetry?

    var isRecording: Bool { startedAt != nil }
    var activeVehicleScope: String? { draft?.vehicleScope }

    private static let sessionLimit: TimeInterval = 6 * 60 * 60
    private static let pointLimit = 24_000
    private static let legacyAutomaticScopeKey = "phoneTrack.automaticVehicleScope.v1"
    private static let islandPublishInterval: TimeInterval = 8

    private let store: PhoneTrackStore
    private var manager: CLLocationManager?
    private var draft: PhoneTrackDraft?
    private var startingScope: String?
    private var pendingSave: PhoneTripTrack?
    private var sessionLimitTask: Task<Void, Never>?
    private var appActiveObserver: AnyCancellable?
    private var lastCheckpoint = Date.distantPast
    private var lastCheckpointPointCount = 0
    private var checkpointWarningShown = false
    private var needsRecovery = false
    private var islandDistanceMeters = 0.0
    private var pendingIslandFix: (sampledAt: Date, speedKmh: Int)?
    private var lastIslandPublishAt = Date.distantPast

    init(store: PhoneTrackStore = PhoneTrackStore()) {
        self.store = store
        super.init()
        disableLegacyStandby()
        _ = loadRecordingsAndRecover()
        appActiveObserver = NotificationCenter.default.publisher(for: UIApplication.didBecomeActiveNotification)
            .sink { [weak self] _ in
                Task { @MainActor in self?.appDidBecomeActive() }
            }
    }

    func start(vehicleScope: String? = nil) {
        guard !isRecording, !isStarting, UIApplication.shared.applicationState == .active else { return }
        guard loadRecordingsAndRecover() else { return }
        guard Self.hasBackgroundMode else {
            message = "此版本未配置锁屏定位，无法开始记录。"
            return
        }
        message = nil
        pointCount = 0
        resetIslandTelemetry()
        isStarting = true
        startingScope = vehicleScope
        let manager = CLLocationManager()
        self.manager = manager
        manager.delegate = self
        if manager.authorizationStatus == .notDetermined {
            manager.requestWhenInUseAuthorization()
        } else {
            updateAuthorization(manager)
        }
    }

    func stop() {
        if isStarting {
            tearDownUpdates()
        } else if isRecording {
            finish()
        }
    }

    func onboardFilenames(for vehicleScope: String) throws -> Set<String> {
        let present = Set(recordings.lazy.filter { $0.vehicleScope == vehicleScope }.compactMap(\.onboardFilename))
        do { return try present.union(store.ignoredOnboardFilenames(for: vehicleScope)) }
        catch {
            throw NSError(domain: "CarHotspotImport", code: 3,
                          userInfo: [NSLocalizedDescriptionKey: "无法读取手机本机轨迹，已停止同步，原有记录未改动。"])
        }
    }

    /// Persist tracks and their receipt proofs before the car can delete its copies.
    func importOnboardTracks(_ incoming: [PhoneTripTrack], vehicleScope: String,
                             contentDigests: [String: String]) throws -> Int {
        guard vehicleScope == verifiedAccountScope(), !needsRecovery else {
            throw NSError(domain: "CarHotspotImport", code: 1,
                          userInfo: [NSLocalizedDescriptionKey: "车辆已切换，或轨迹存储暂不可用。请重新打开记录页再试。"])
        }
        var filenames = try onboardFilenames(for: vehicleScope)
        let tracks = incoming.filter { track in
            guard let name = track.onboardFilename, track.vehicleScope == vehicleScope,
                  track.segments.contains(where: { $0.count >= 2 }) else { return false }
            return filenames.insert(name).inserted
        }
        let receipts = OnboardTrackAcknowledgement.validated(incoming: incoming, persisted: tracks + recordings,
                                                             vehicleScope: vehicleScope, contentDigests: contentDigests)
        guard !tracks.isEmpty || !receipts.isEmpty else { return 0 }
        let updated = (recordings + tracks).sorted { $0.startedAt > $1.startedAt }
        do { try store.save(updated, onboardAcknowledgements: receipts) }
        catch {
            throw NSError(domain: "CarHotspotImport", code: 2,
                          userInfo: [NSLocalizedDescriptionKey: "未能保存同步的轨迹，已有记录未改动。请检查手机容量。"])
        }
        recordings = updated
        return tracks.count
    }

    func pendingOnboardAcknowledgements(for vehicleScope: String) throws -> [OnboardTrackAcknowledgement] {
        guard vehicleScope == verifiedAccountScope(), !needsRecovery else {
            throw NSError(domain: "CarHotspotImport", code: 1,
                          userInfo: [NSLocalizedDescriptionKey: "车辆已切换或本机轨迹暂不可用，本次不清理车机副本。"])
        }
        return try store.pendingOnboardAcknowledgements(for: vehicleScope)
    }

    func onboardFilenamesNeedingReceipt(for vehicleScope: String) throws -> Set<String> {
        let proved = Set(try pendingOnboardAcknowledgements(for: vehicleScope).map(\.filename))
        return Set(recordings.filter { $0.vehicleScope == vehicleScope }.compactMap(\.onboardFilename)).subtracting(proved)
    }

    func canAcknowledgeOnboard(_ receipt: OnboardTrackAcknowledgement) -> Bool {
        receipt.vehicleScope == verifiedAccountScope() && !needsRecovery && recordings.contains {
            $0.vehicleScope == receipt.vehicleScope && $0.onboardFilename == receipt.filename
                && $0.segments.contains(where: { $0.count >= 2 })
        }
    }

    func completeOnboardAcknowledgements(_ receipts: [OnboardTrackAcknowledgement]) throws {
        guard !needsRecovery, receipts.allSatisfy({ $0.vehicleScope == verifiedAccountScope() }) else { return }
        try store.completeOnboardAcknowledgements(receipts)
    }

    func clearMessage() {
        message = nil
    }

    @discardableResult
    func delete(_ ids: Set<UUID>, vehicleScope: String?) -> Bool {
        guard let activeScope = verifiedAccountScope(), vehicleScope == activeScope else {
            message = "当前绑定车辆或登录状态已变化，没有删除任何记录。"
            return false
        }
        let allowed = Set(recordings.lazy.filter { $0.vehicleScope == vehicleScope || $0.vehicleScope == nil }.map(\.id))
        let selected = ids.intersection(allowed)
        guard !selected.isEmpty else { return false }
        do {
            // Prevent a leftover, already committed draft from restoring a removed track.
            // The current active recording isn't a candidate in the finished-record list.
            if let cached = try store.loadDraft(), selected.contains(cached.id) { try store.saveDraft(nil) }
            recordings = try store.delete(selected).sorted { $0.startedAt > $1.startedAt }
            if let pendingSave, selected.contains(pendingSave.id) { self.pendingSave = nil }
            message = nil
            return true
        } catch {
            message = "删除失败，原轨迹仍保留。请解锁手机后重试。"
            return false
        }
    }

    func locationManagerDidChangeAuthorization(_ manager: CLLocationManager) {
        guard self.manager === manager else { return }
        updateAuthorization(manager)
    }

    func locationManager(_ manager: CLLocationManager, didUpdateLocations locations: [CLLocation]) {
        guard self.manager === manager, var next = draft else { return }
        let now = Date()
        let deadline = next.startedAt.addingTimeInterval(Self.sessionLimit)
        for location in locations.sorted(by: { $0.timestamp < $1.timestamp }) {
            guard next.points.count < Self.pointLimit else { break }
            guard location.timestamp >= next.startedAt, location.timestamp <= deadline,
                  location.timestamp.timeIntervalSince(now) <= 5,
                  location.sourceInformation?.isSimulatedBySoftware != true else { continue }
            let point = PhoneTrackPoint(latitude: location.coordinate.latitude,
                                        longitude: location.coordinate.longitude,
                                        timestamp: location.timestamp,
                                        horizontalAccuracy: location.horizontalAccuracy)
            let previous = next.points.last
            let savedPoint = next.append(point)

            // The route drops very close points; a fresh GPS speed from such a
            // fix is still useful. Don't admit out-of-order points or jumps.
            if now.timeIntervalSince(point.timestamp) <= 30,
               point.timestamp > (pendingIslandFix?.sampledAt ?? islandTelemetry?.sampledAt ?? .distantPast),
               let speedKmh = Self.displaySpeed(for: location),
               savedPoint || Self.isPlausibleUnstoredSpeedPoint(point, after: previous) {
                pendingIslandFix = (point.timestamp, speedKmh)
            }
            guard savedPoint else { continue }

            // Match saved-track mileage: never connect disjoint segments or count tiny drifts.
            if let previous, point.timestamp.timeIntervalSince(previous.timestamp) <= PhoneTripTrack.gapSeconds {
                let step = previous.distanceMeters(to: point)
                if step >= 6 { islandDistanceMeters += step }
            }
        }
        draft = next
        if pointCount != next.points.count { pointCount = next.points.count }
        if now >= deadline || next.points.count >= Self.pointLimit {
            finish(reason: "已到单趟记录上限，已为你结束本趟记录。", at: min(now, deadline))
        } else {
            if let fix = pendingIslandFix {
                if now.timeIntervalSince(fix.sampledAt) > 30 {
                    pendingIslandFix = nil
                } else if now.timeIntervalSince(lastIslandPublishAt) >= Self.islandPublishInterval {
                    pendingIslandFix = nil
                    lastIslandPublishAt = now
                    islandTelemetry = .init(sampledAt: fix.sampledAt, speedKmh: fix.speedKmh,
                                            distanceMeters: Int(islandDistanceMeters.rounded()))
                }
            }
            if next.points.count > lastCheckpointPointCount,
               ((lastCheckpointPointCount < 2 && next.points.count >= 2)
                || next.points.count - lastCheckpointPointCount >= 24
                || now.timeIntervalSince(lastCheckpoint) >= 15) {
                checkpoint(next, at: now)
            }
        }
    }

    private static func displaySpeed(for location: CLLocation) -> Int? {
        guard (0...35).contains(location.horizontalAccuracy),
              (0...2.5).contains(location.speedAccuracy),
              (0...72).contains(location.speed) else { return nil }
        let speedKmh = Int((location.speed * 3.6).rounded())
        return (0...240).contains(speedKmh) ? speedKmh : nil
    }

    private static func isPlausibleUnstoredSpeedPoint(_ point: PhoneTrackPoint,
                                                       after previous: PhoneTrackPoint?) -> Bool {
        guard point.isUsable, let previous else { return false }
        let elapsed = point.timestamp.timeIntervalSince(previous.timestamp)
        return elapsed > 0
            && previous.distanceMeters(to: point) <= 72 * elapsed + previous.horizontalAccuracy + point.horizontalAccuracy
    }

    private func resetIslandTelemetry() {
        islandDistanceMeters = 0
        pendingIslandFix = nil
        lastIslandPublishAt = .distantPast
        if islandTelemetry != nil { islandTelemetry = nil }
    }

    func locationManager(_ manager: CLLocationManager, didFailWithError error: Error) {
        guard self.manager === manager else { return }
        // Temporary GPS or network failures are gaps, not a stop.
        if let error = error as? CLError, error.code == .locationUnknown || error.code == .network { return }
        if isRecording {
            finish(reason: "定位服务中断，已结束记录。")
        } else {
            failStarting("无法开启定位。请检查 1027EADO 的定位权限后重试。")
        }
    }

    private func appDidBecomeActive() {
        if let manager, isStarting { updateAuthorization(manager) }
        if let draft, Date().timeIntervalSince(draft.startedAt) >= Self.sessionLimit {
            finish(reason: "已到单趟记录上限，已为你结束本趟记录。",
                   at: draft.startedAt.addingTimeInterval(Self.sessionLimit))
        }
        if needsRecovery, !isRecording, !isStarting { _ = loadRecordingsAndRecover() }
    }

    private static var hasBackgroundMode: Bool {
        (Bundle.main.object(forInfoDictionaryKey: "UIBackgroundModes") as? [String])?.contains("location") == true
    }

    private func disableLegacyStandby() {
        let defaults = UserDefaults.standard
        guard defaults.object(forKey: Self.legacyAutomaticScopeKey) != nil else { return }
        // Deregister old significant-change monitoring without requesting any new location.
        CLLocationManager().stopMonitoringSignificantLocationChanges()
        defaults.removeObject(forKey: Self.legacyAutomaticScopeKey)
    }

    private func verifiedAccountScope() -> String? {
        guard let token = KeychainStore.get("token"), !token.isEmpty else { return nil }
        return PhoneTrackVehicleScope.current()
    }

    private func updateAuthorization(_ manager: CLLocationManager) {
        switch manager.authorizationStatus {
        case .authorizedAlways, .authorizedWhenInUse:
            guard manager.accuracyAuthorization == .fullAccuracy else {
                let notice = "记录行驶轨迹需要精确位置，请在 iPhone 设置中开启 1027EADO 的「精确位置」。"
                if isRecording { finish(reason: notice) } else { failStarting(notice) }
                return
            }
            guard isStarting, UIApplication.shared.applicationState == .active else { return }
            beginUpdates(manager)
        case .notDetermined:
            if isRecording { finish(reason: "定位权限已变更，已结束记录。") }
        case .restricted, .denied:
            let notice = "请在 iPhone 设置中允许 1027EADO「使用 App 期间」访问位置。"
            if isRecording { finish(reason: notice) } else { failStarting(notice) }
        @unknown default:
            if isRecording { finish(reason: "手机定位不可用，已结束记录。") } else { failStarting("手机定位不可用。") }
        }
    }

    private func beginUpdates(_ manager: CLLocationManager) {
        let now = Date()
        let next = PhoneTrackDraft(startedAt: now, vehicleScope: startingScope)
        do {
            try store.saveDraft(next)
        } catch {
            failStarting("手机无法保存轨迹。请确认有足够可用空间后重试。")
            return
        }

        draft = next
        lastCheckpoint = now
        lastCheckpointPointCount = 0
        checkpointWarningShown = false
        startedAt = now
        isStarting = false
        startingScope = nil
        manager.activityType = .automotiveNavigation
        manager.desiredAccuracy = kCLLocationAccuracyBest
        manager.distanceFilter = 15
        manager.pausesLocationUpdatesAutomatically = false
        manager.showsBackgroundLocationIndicator = true
        manager.allowsBackgroundLocationUpdates = true
        manager.startUpdatingLocation()

        sessionLimitTask = Task { [weak self] in
            do { try await Task.sleep(for: .seconds(Self.sessionLimit)) } catch { return }
            guard let self, self.draft?.id == next.id else { return }
            self.finish(reason: "已到单趟记录上限，已为你结束本趟记录。",
                        at: now.addingTimeInterval(Self.sessionLimit))
        }
    }

    private func failStarting(_ notice: String) {
        tearDownUpdates()
        message = notice
    }

    private func tearDownUpdates() {
        sessionLimitTask?.cancel()
        sessionLimitTask = nil
        if let manager {
            manager.stopUpdatingLocation()
            manager.allowsBackgroundLocationUpdates = false
            manager.showsBackgroundLocationIndicator = false
            manager.delegate = nil
        }
        manager = nil
        startingScope = nil
        isStarting = false
        startedAt = nil
        pointCount = 0
        draft = nil
        resetIslandTelemetry()
    }

    private func checkpoint(_ draft: PhoneTrackDraft, at now: Date) {
        do {
            try store.saveDraft(draft)
            lastCheckpoint = now
            lastCheckpointPointCount = draft.points.count
        } catch {
            if !checkpointWarningShown {
                checkpointWarningShown = true
                message = "暂时无法保存轨迹进度，仍在记录。请检查手机剩余空间。"
            }
        }
    }

    private func finish(reason: String? = nil, at now: Date = Date()) {
        guard let draft else { return }
        tearDownUpdates()
        guard let track = finishedTrack(from: draft, endedAt: now) else {
            try? store.saveDraft(nil)
            message = [reason, "没有足够的定位点，本次未保存轨迹。"].compactMap { $0 }.joined(separator: "\n")
            return
        }
        // Preserve the full draft first so an interrupted final commit is recoverable.
        try? store.saveDraft(draft)
        pendingSave = track
        if loadRecordingsAndRecover(showRecoveryMessage: false) {
            message = reason ?? "已结束并保存手机轨迹。"
        }
    }

    private func finishedTrack(from draft: PhoneTrackDraft, endedAt: Date) -> PhoneTripTrack? {
        guard draft.points.count >= 2, let finalPoint = draft.points.last,
              finalPoint.timestamp > draft.startedAt else { return nil }
        return PhoneTripTrack(id: draft.id, startedAt: draft.startedAt,
                              endedAt: max(endedAt, finalPoint.timestamp),
                              points: draft.points, vehicleScope: draft.vehicleScope,
                              completion: draft.automaticRecording == true ? .pendingOfficial : nil)
    }

    @discardableResult
    private func loadRecordingsAndRecover(showRecoveryMessage: Bool = true) -> Bool {
        do {
            let existing = try store.load()
            recordings = existing.sorted { $0.startedAt > $1.startedAt }
            // After relaunch the last real GPS point bounds the interruption.
            // In particular, an old automatic draft is saved, never restarted.
            let unfinished = try store.loadDraft()
            let recovered = unfinished.flatMap { draft in
                draft.points.last.flatMap { finishedTrack(from: draft, endedAt: $0.timestamp) }
            }
            if let finished = pendingSave ?? recovered, !existing.contains(where: { $0.id == finished.id }) {
                let updated = (existing + [finished]).sorted { $0.startedAt > $1.startedAt }
                try store.save(updated)
                recordings = updated
                if showRecoveryMessage && pendingSave == nil {
                    message = "已保留上次中断前的轨迹，定位没有自动重新开启。"
                }
            }
            pendingSave = nil
            if unfinished != nil { try store.saveDraft(nil) }
            needsRecovery = false
            return true
        } catch {
            needsRecovery = true
            message = "无法保存或读取手机轨迹。已有数据未清除，请解锁手机、检查剩余空间后重试。"
            return false
        }
    }
}
