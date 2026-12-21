import ActivityKit
import Combine
import Foundation
import SwiftUI
import UIKit
import WidgetKit

enum DrivingSimulationPreference {
    static let enabledKey = "driving.simulation.enabled"
}

/// Retire activities from old releases; the desktop widget is independent of
/// the opt-in driving activity.
@MainActor
enum LegacyTripActivityCleanup {
    @discardableResult
    static func endAll() async -> Int {
        let oldActivities = Activity<TripIslandAttributes>.activities.filter {
            $0.attributes.source == .phoneTrack || $0.attributes.source == .vehicleStatus
        }
        for activity in oldActivities where activity.activityState != .dismissed && activity.activityState != .ended {
            await activity.end(nil, dismissalPolicy: .immediate)
        }
        let remaining = Activity<TripIslandAttributes>.activities.filter {
            ($0.attributes.source == .phoneTrack || $0.attributes.source == .vehicleStatus)
                && $0.activityState != .dismissed && $0.activityState != .ended
        }.count
        #if DEBUG
        print("LegacyTripActivityCleanup: remaining active=\(remaining)")
        #endif
        return remaining
    }
}

/// ActivityKit is a glanceable display of actual new phone observations. It
/// never starts a route recording or accesses a vehicle API. A real dashboard
/// lets the existing phone speedometer continue across locking the screen.
/// A separate, explicitly requested local demo has a finite lifetime.
@MainActor
final class DrivingLiveActivityController: ObservableObject {
    static let shared = DrivingLiveActivityController()
    nonisolated static let automaticIgnitionEnabledKey = "driving.activity.automaticIgnitionEnabled"

    @Published private(set) var isRunning = false
    @Published private(set) var isDemo = false
    @Published private(set) var usesPhoneSpeedInBackground = false
    @Published private(set) var message: String?

    private typealias DrivingActivity = Activity<TripIslandAttributes>
    private typealias DrivingContent = ActivityContent<TripIslandAttributes.ContentState>

    private var activity: DrivingActivity?
    private var previous: PhoneDashboardActivityPolicy.Publication?
    private var pendingContent: DrivingContent?
    private var publication: Task<Void, Never>?
    private var observation: Task<Void, Never>?
    private var demoPlayback: Task<Void, Never>?
    private var demoBackgroundTask = UIBackgroundTaskIdentifier.invalid
    private var demoBackgroundActivityID: String?
    private var sharedWidgetDemo: DrivingWidgetDemoSession?
    private var previewCleanupGeneration: UInt64 = 0
    private var ending = false
    private var automaticIgnition: DrivingIgnitionObservation?
    private var lastAutomaticAttempt: DrivingIgnitionObservation?
    private var suppressedIgnition: DrivingIgnitionObservation?

    func startIfIgnitionObserved(_ ignition: DrivingIgnitionObservation,
                                tripEnd: DrivingTripEndObservation?,
                                reading: PhoneSpeedReading?) {
        let now = Date()
        guard UIApplication.shared.applicationState == .active, ignition.isFresh(at: now),
              activity == nil, !ending else { return }
        if let tripEnd, tripEnd.scope == ignition.scope,
           tripEnd.observedAt >= ignition.observedAt { return }
        if let attempt = lastAutomaticAttempt, attempt.scope == ignition.scope,
           ignition.observedAt <= attempt.observedAt { return }
        if let suppressed = suppressedIgnition, suppressed.scope == ignition.scope,
           now.timeIntervalSince(suppressed.observedAt) < 8 * 3600 {
            // A saved trip ending can re-arm automatic start for the next drive.
            guard let tripEnd, tripEnd.scope == ignition.scope,
                  tripEnd.observedAt >= suppressed.observedAt else { return }
            suppressedIgnition = nil
        }
        lastAutomaticAttempt = ignition
        startPhone(reading: reading, ignition: ignition)
    }

    func handleTripEnd(_ tripEnd: DrivingTripEndObservation) async {
        if let suppressed = suppressedIgnition, tripEnd.scope == suppressed.scope,
           tripEnd.observedAt >= suppressed.observedAt {
            suppressedIgnition = nil
        }
        guard let automaticIgnition, tripEnd.scope == automaticIgnition.scope,
              tripEnd.observedAt >= automaticIgnition.observedAt, let activity else { return }
        await finish(activity, content: stoppedContent(at: tripEnd.observedAt), dismissalPolicy: .immediate,
                     message: "车机已同步本次行程，实时活动已结束。")
    }

    func resetAutomaticStartEligibility() {
        lastAutomaticAttempt = nil
        suppressedIgnition = nil
    }

    func stopPhoneDashboardActivities() async {
        let localDashboard = activity.flatMap { $0.attributes.source == .phoneDashboard ? $0 : nil }
        let otherDashboards = DrivingActivity.activities.filter {
            $0.attributes.source == .phoneDashboard && $0.id != localDashboard?.id && $0.activityState != .dismissed
        }
        if let localDashboard {
            // The master switch also applies to dashboards opened manually by
            // previous builds. Ending one must not stop GPS or touch previews.
            await finish(localDashboard, content: stoppedContent(), dismissalPolicy: .immediate,
                         message: "锁屏实时活动已关闭。")
        }
        for dashboard in otherDashboards where dashboard.activityState != .dismissed {
            await dashboard.end(stoppedContent(), dismissalPolicy: .immediate)
        }
    }

    private func startPhone(reading: PhoneSpeedReading?, ignition: DrivingIgnitionObservation) {
        guard canStart() else { return }
        let now = Date()
        let sample = reading.flatMap { publication(for: $0, now: now) }
        let initial = sample.map { DrivingContent(state: $0.state, staleDate: $0.staleDate) }
            ?? DrivingContent(state: waitingState(), staleDate: now.addingTimeInterval(10))
        guard begin(source: .phoneDashboard, at: now, content: initial) != nil else { return }
        automaticIgnition = ignition
        previous = sample
        message = "检测到发动机运转，已自动开启实时活动。"
    }

    func update(reading: PhoneSpeedReading?) async {
        guard let activity, activity.attributes.source == .phoneDashboard,
              let reading, let sample = publication(for: reading, now: Date()) else { return }
        previous = sample
        enqueue(DrivingContent(state: sample.state, staleDate: sample.staleDate), for: activity)
    }

    func startDemo() async {
        guard canStart(), let first = TripIslandPreviewSequence.steps.first else { return }
        let clock = ContinuousClock()
        let monotonicStart = clock.now
        let now = Date()
        guard let demo = begin(source: .preview, at: now,
                               content: demoContent(for: first, startedAt: now)) else { return }
        let showsOnDesktop = publishWidgetDemo(startedAt: now)
        message = showsOnDesktop
            ? "演示已开启，可以锁屏查看实时活动，也可返回桌面查看「车辆动态」。"
            : "演示已开启，可以锁屏查看实时活动；已有的桌面演示不受影响。"
        // Best effort only. This is bounded work already started in the
        // foreground, not a mode to keep a Live Activity continuously alive.
        let demoID = demo.id
        demoBackgroundActivityID = demoID
        demoBackgroundTask = UIApplication.shared.beginBackgroundTask(withName: "EADO driving activity demo") { [weak self] in
            Task { @MainActor in await self?.expireDemo(id: demoID) }
        }
        demoPlayback = Task { [weak self] in
            await self?.playDemo(startedAt: now, clock: clock, monotonicStart: monotonicStart, activity: demo)
        }
    }

    /// Let a person verify an individual icon without having to catch a short
    /// timeline step. Synthetic data stays separate from the real activity.
    func startIconDemo(_ phase: DrivingWidgetDemoSession.HeldPhase) async {
        let requestGeneration = previewCleanupGeneration
        if let current = activity {
            guard current.attributes.source == .preview else {
                message = "请先结束真实测速活动，再演示图标。"
                return
            }
            await stop()
        }
        guard requestGeneration == previewCleanupGeneration, canStart() else { return }
        let now = Date()
        let step = phase.step
        let state = TripIslandPreviewSequence.instrumentState(for: step, startedAt: now.addingTimeInterval(-step.offset))
        let displayDuration: TimeInterval = 50
        let content = DrivingContent(state: state, staleDate: now.addingTimeInterval(displayDuration))
        guard let demo = begin(source: .preview, at: now, content: content) else { return }
        TripIslandPreviewRunner.shared.holdWidgetPhase(phase)
        message = "正在演示「\(phase.title)」。可以看灵动岛，或返回桌面查看同一状态。"
        demoPlayback = Task { [weak self] in
            do { try await Task.sleep(for: .seconds(displayDuration)) }
            catch { return }
            guard let self else { return }
            await finish(demo, content: stoppedContent(), dismissalPolicy: .immediate,
                         message: "图标演示已结束。", cancelPlayback: false)
        }
    }

    func stop() async {
        guard let activity else { return }
        if let automaticIgnition { suppressedIgnition = automaticIgnition }
        if activity.attributes.source == .preview { clearOwnedWidgetDemo() }
        await finish(activity, content: stoppedContent(), dismissalPolicy: .immediate,
                     message: "实时活动已结束。")
    }

    func stopPreviews() async {
        previewCleanupGeneration &+= 1
        // Snapshot IDs before the first await. A new demo started after the
        // setting has been re-enabled must not be part of this cleanup.
        let localPreview = activity.flatMap { $0.attributes.source == .preview ? $0 : nil }
        let otherPreviews = DrivingActivity.activities.filter {
            $0.attributes.source == .preview && $0.id != localPreview?.id && $0.activityState != .dismissed
        }
        sharedWidgetDemo = nil
        if let localPreview {
            await finish(localPreview, content: stoppedContent(), dismissalPolicy: .immediate,
                         message: "模拟演示已结束。")
        }
        // ActivityKit may already have ended a preview retained on the Lock
        // Screen. Request removal only for preview handles it still exposes.
        for preview in otherPreviews where preview.activityState != .dismissed {
            await preview.end(stoppedContent(), dismissalPolicy: .immediate)
        }
    }

    private func publishWidgetDemo(startedAt: Date) -> Bool {
        if let existing = SharedStore.loadDrivingWidgetDemoSession(), existing.isActive(at: startedAt),
           existing != sharedWidgetDemo { return false }
        let session = DrivingWidgetDemoSession(
            startedAt: startedAt,
            expiresAt: startedAt.addingTimeInterval(TripIslandPreviewSequence.totalActivityDuration)
        )
        guard SharedStore.updateDrivingWidgetDemoSession(session) else { return false }
        sharedWidgetDemo = session
        // One request to get the timeline, not one request per ActivityKit update.
        WidgetCenter.shared.reloadTimelines(ofKind: SharedStore.drivingWidgetKind)
        return true
    }

    private func clearOwnedWidgetDemo() {
        defer { sharedWidgetDemo = nil }
        guard let sharedWidgetDemo, SharedStore.loadDrivingWidgetDemoSession() == sharedWidgetDemo,
              SharedStore.updateDrivingWidgetDemoSession(nil) else { return }
        WidgetCenter.shared.reloadTimelines(ofKind: SharedStore.drivingWidgetKind)
    }

    func cleanupOrphans() async {
        for candidate in DrivingActivity.activities
        where candidate.attributes.source == .preview || candidate.attributes.source == .phoneDashboard {
            guard candidate.id != activity?.id,
                  candidate.activityState != .ended, candidate.activityState != .dismissed else { continue }
            await candidate.end(stoppedContent(), dismissalPolicy: .immediate)
        }
    }

    private func canStart() -> Bool {
        guard !ending else {
            message = "正在结束上一个活动，请稍等。"
            return false
        }
        guard activity == nil else {
            message = "已有实时活动在运行，可以直接锁屏查看。"
            return false
        }
        guard UIApplication.shared.applicationState == .active else {
            message = "请回到 App 内开启实时活动。"
            return false
        }
        guard ActivityAuthorizationInfo().areActivitiesEnabled else {
            message = "系统未允许实时活动。请在 iPhone「设置 → App → 1027EADO」开启实时活动。"
            #if DEBUG
            print("DrivingLiveActivity: system authorization disabled")
            #endif
            return false
        }
        return true
    }

    private func begin(source: TripIslandAttributes.Source, at date: Date,
                       content: DrivingContent) -> DrivingActivity? {
        do {
            let started = try DrivingActivity.request(
                attributes: .init(source: source, startedAt: date), content: content, pushType: nil
            )
            activity = started
            isDemo = source == .preview
            usesPhoneSpeedInBackground = source == .phoneDashboard
            isRunning = true
            #if DEBUG
            print("DrivingLiveActivity: accepted source=\(source.rawValue) state=\(started.activityState) total=\(DrivingActivity.activities.count)")
            #endif
            observation = Task { [weak self] in
                for await state in started.activityStateUpdates {
                    guard let self, self.activity?.id == started.id else { return }
                    #if DEBUG
                    print("DrivingLiveActivity: state=\(state)")
                    #endif
                    if state == .ended || state == .dismissed {
                        if state == .dismissed, let automaticIgnition {
                            suppressedIgnition = automaticIgnition
                        }
                        if state == .dismissed, started.attributes.source == .preview {
                            clearOwnedWidgetDemo()
                        }
                        discardCurrent()
                        message = "实时活动已收起。"
                        return
                    }
                }
            }
            return started
        } catch {
            switch error as? ActivityAuthorizationError {
            case .denied:
                message = "iOS 拒绝开启，请检查「设置 → App → 1027EADO → 实时活动」。"
            case .visibility:
                message = "请保持 1027EADO 在前台，点开启后再锁屏。"
            case .targetMaximumExceeded, .globalMaximumExceeded:
                message = "系统的实时活动已达上限，请先结束一个再开启。"
            case .unsupported, .unsupportedTarget, .unentitled:
                message = "当前设备或 App 不支持启动这项实时活动。"
            default:
                message = "iOS 未能开启实时活动，请在 App 内稍后重试。"
            }
            #if DEBUG
            print("DrivingLiveActivity: request failed: \(String(describing: error))")
            #endif
            return nil
        }
    }

    private func publication(for reading: PhoneSpeedReading, now: Date) -> PhoneDashboardActivityPolicy.Publication? {
        guard reading.isFresh(at: now) else { return nil }
        let hint = now < reading.hintExpiresAt ? reading.lightHint : nil
        return PhoneDashboardActivityPolicy.publication(speedKmh: reading.speedKmh, observedAt: reading.observedAt,
                                                        lighting: hint, now: now, previous: previous)
    }

    private func enqueue(_ content: DrivingContent, for activity: DrivingActivity) {
        guard self.activity?.id == activity.id else { return }
        pendingContent = content
        guard publication == nil else { return }
        publication = Task { [weak self] in
            while let self, self.activity?.id == activity.id, let next = self.pendingContent {
                self.pendingContent = nil
                await activity.update(next)
            }
            // Finishing or system dismissal may already have detached this
            // worker. Never overwrite a new activity's worker from this one.
            if let self, self.activity?.id == activity.id { self.publication = nil }
        }
    }

    private func playDemo(startedAt: Date, clock: ContinuousClock, monotonicStart: ContinuousClock.Instant,
                          activity: DrivingActivity) async {
        do {
            for step in TripIslandPreviewSequence.steps.dropFirst() {
                try await clock.sleep(until: monotonicStart.advanced(by: .seconds(step.offset)))
                guard self.activity?.id == activity.id, !Task.isCancelled else { return }
                // Do not replay a backlog of intermediate states if iOS
                // suspended the process for an extended period.
                if clock.now > monotonicStart.advanced(by: .seconds(step.offset + 2)) { continue }
                enqueue(demoContent(for: step, startedAt: startedAt), for: activity)
            }
            try await clock.sleep(until: monotonicStart.advanced(by: .seconds(TripIslandPreviewSequence.duration)))
        } catch { return }
        guard !Task.isCancelled else { return }
        let dismissAt = Date().addingTimeInterval(45)
        let final = DrivingContent(state: TripIslandPreviewSequence.parkedInstrumentState(startedAt: startedAt),
                                   staleDate: dismissAt)
        await finish(activity, content: final, dismissalPolicy: .after(dismissAt),
                     message: "模拟已停车，实时活动会自动收起。", cancelPlayback: false)
    }

    private func demoContent(for step: TripIslandPreviewSequence.Step, startedAt: Date) -> DrivingContent {
        DrivingContent(state: TripIslandPreviewSequence.instrumentState(for: step, startedAt: startedAt),
                       staleDate: startedAt.addingTimeInterval(step.offset + 10))
    }

    private func waitingState(stoppedAt: Date? = nil) -> TripIslandAttributes.ContentState {
        .init(motion: .waiting, speedKmh: nil, distanceMeters: nil, elapsedStoppedAt: stoppedAt)
    }

    private func stoppedContent(at time: Date = Date()) -> DrivingContent {
        DrivingContent(state: waitingState(stoppedAt: time), staleDate: time)
    }

    private func expireDemo(id: String) async {
        guard demoBackgroundActivityID == id else { return }
        releaseDemoBackgroundTask()
        guard let activity, activity.id == id else { return }
        await finish(activity, content: stoppedContent(), dismissalPolicy: .after(Date().addingTimeInterval(45)),
                     message: "iOS 已暂停后台演示；锁屏会短暂保留结束卡片。")
    }

    private func finish(_ activity: DrivingActivity, content: DrivingContent,
                        dismissalPolicy: ActivityUIDismissalPolicy, message: String,
                        cancelPlayback: Bool = true) async {
        guard self.activity?.id == activity.id else { return }
        ending = true
        let inProgress = publication
        discardCurrent(cancelPlayback: cancelPlayback, releaseBackground: false)
        await inProgress?.value
        await activity.end(content, dismissalPolicy: dismissalPolicy)
        releaseDemoBackgroundTask()
        ending = false
        self.message = message
    }

    private func discardCurrent(cancelPlayback: Bool = true, releaseBackground: Bool = true) {
        activity = nil
        automaticIgnition = nil
        previous = nil
        pendingContent = nil
        publication = nil
        observation?.cancel()
        observation = nil
        if cancelPlayback { demoPlayback?.cancel() }
        demoPlayback = nil
        if releaseBackground { releaseDemoBackgroundTask() }
        isDemo = false
        usesPhoneSpeedInBackground = false
        isRunning = false
    }

    private func releaseDemoBackgroundTask() {
        let task = demoBackgroundTask
        demoBackgroundTask = .invalid
        demoBackgroundActivityID = nil
        if task != .invalid { UIApplication.shared.endBackgroundTask(task) }
    }
}

/// An isolated, finite widget preview. It never reads the recorder, vehicle
/// session, saved track data, or credentials. WidgetKit owns the visible phases.
@MainActor
final class TripIslandPreviewRunner: ObservableObject {
    static let shared = TripIslandPreviewRunner()

    static func stopAllPreviews() async {
        shared.resetDesktopPreviews()
        await DrivingLiveActivityController.shared.stopPreviews()
    }

    nonisolated static var wasLaunchedForPreview: Bool {
        #if DEBUG
        let info = ProcessInfo.processInfo
        return info.environment["EADO_WIDGET_PREVIEW"] == "1"
            || info.environment["EADO_ISLAND_PREVIEW"] == "1"
            || info.arguments.contains("--preview-driving-widget")
            || info.arguments.contains("--preview-driving-island")
        #else
        false
        #endif
    }

    @Published private(set) var isRunning = false
    @Published private(set) var isInspectingParked = false
    @Published private(set) var message: String?
    @Published private(set) var animationStartedAt: ContinuousClock.Instant?
    @Published private(set) var heldPhase: DrivingWidgetDemoSession.HeldPhase?
    private var playback: Task<Void, Never>?
    private var currentDemo: DrivingWidgetDemoSession?
    private var heldDemo: DrivingWidgetDemoSession?
    private var heldExpiry: Task<Void, Never>?

    func holdWidgetPhase(_ phase: DrivingWidgetDemoSession.HeldPhase) {
        guard UIApplication.shared.applicationState == .active else { return }
        let now = Date()
        let demo = DrivingWidgetDemoSession(
            startedAt: now, expiresAt: now.addingTimeInterval(DrivingWidgetDemoSession.heldPreviewDuration),
            heldPhase: phase
        )
        guard SharedStore.updateDrivingWidgetDemoSession(demo) else {
            message = "暂时无法设置桌面演示，请重试。"
            return
        }

        // The old task clears only its exact session. Replacing its store entry
        // first prevents cancellation from overwriting the selected state.
        playback?.cancel()
        playback = nil
        currentDemo = nil
        animationStartedAt = nil
        isRunning = false
        isInspectingParked = false
        heldExpiry?.cancel()
        heldDemo = demo
        heldPhase = phase
        message = "已定格「\(phase.title)」，返回桌面查看「车辆动态」。约 5 分钟后结束。"
        WidgetCenter.shared.reloadTimelines(ofKind: SharedStore.drivingWidgetKind)
        heldExpiry = Task { @MainActor [weak self] in
            do { try await Task.sleep(for: .seconds(DrivingWidgetDemoSession.heldPreviewDuration)) }
            catch { return }
            guard let self, self.heldDemo == demo else { return }
            self.stopHeldWidgetPhase()
        }
    }

    func stopHeldWidgetPhase() {
        guard let heldDemo else { return }
        forgetHeldWidgetPhase()
        clearIfCurrent(heldDemo)
        message = "已结束桌面定格演示。"
    }

    private func forgetHeldWidgetPhase() {
        heldExpiry?.cancel()
        heldExpiry = nil
        heldDemo = nil
        heldPhase = nil
    }

    private func resetDesktopPreviews() {
        playback?.cancel()
        playback = nil
        currentDemo = nil
        animationStartedAt = nil
        isRunning = false
        isInspectingParked = false
        forgetHeldWidgetPhase()
        message = nil
        // Covers a synchronized or held demo left behind by an earlier
        // process. Do not reset the separate real speed widget snapshot.
        if SharedStore.updateDrivingWidgetDemoSession(nil) {
            WidgetCenter.shared.reloadTimelines(ofKind: SharedStore.drivingWidgetKind)
        }
    }

    func start() {
        guard playback == nil, UIApplication.shared.applicationState == .active else { return }
        let clock = ContinuousClock()
        let monotonicStart = clock.now
        let startedAt = Date()
        let duration = TripIslandPreviewSequence.totalActivityDuration
        let widgetDemo = DrivingWidgetDemoSession(startedAt: startedAt, expiresAt: startedAt.addingTimeInterval(duration))
        let didPublish = SharedStore.updateDrivingWidgetDemoSession(widgetDemo)
        #if DEBUG
        print("DrivingWidgetPreview: stored=\(SharedStore.loadDrivingWidgetDemoSession() == widgetDemo)")
        WidgetCenter.shared.getCurrentConfigurations { result in
            switch result {
            case .success(let configurations):
                let count = configurations.lazy.filter { $0.kind == SharedStore.drivingWidgetKind }.count
                print("DrivingWidgetPreview: installed driving widgets=\(count)")
            case .failure(let error):
                print("DrivingWidgetPreview: widget configurations error=\(type(of: error))")
            }
        }
        #endif
        guard didPublish else {
            message = "暂时无法开始桌面演示，请重试。"
            return
        }
        forgetHeldWidgetPhase()
        WidgetCenter.shared.reloadTimelines(ofKind: SharedStore.drivingWidgetKind)
        #if DEBUG
        print("DrivingWidgetPreview: published (\(Int(duration))s)")
        #endif
        currentDemo = widgetDemo
        isRunning = true
        animationStartedAt = monotonicStart
        message = "返回主屏幕查看「车辆动态」小组件。演示数据不会唤醒车辆。"
        playback = Task { await play(widgetDemo, clock: clock, startedAt: monotonicStart) }
    }

    func stop() {
        guard let playback else { return }
        playback.cancel()
        if let currentDemo { clearIfCurrent(currentDemo) }
    }

    private func play(_ demo: DrivingWidgetDemoSession, clock: ContinuousClock,
                      startedAt: ContinuousClock.Instant) async {
        defer {
            // A replacement may have taken ownership while the cancelled task unwinds.
            if currentDemo == demo {
                currentDemo = nil
                animationStartedAt = nil
                isRunning = false
                isInspectingParked = false
                playback = nil
            }
        }

        await LegacyTripActivityCleanup.endAll()
        // These two waits are only for the in-app display. The widget's
        // independent timeline can keep displaying its own phases when iOS
        // suspends the app, and the stored session always has an expiration.
        do {
            try await clock.sleep(until: startedAt.advanced(by: .seconds(TripIslandPreviewSequence.duration)))
            guard currentDemo == demo else { return }
            isInspectingParked = true
            message = "模拟已停车。仍可在主屏幕查看，点「结束桌面模拟」可提前退出。"
            try await clock.sleep(until: startedAt.advanced(by: .seconds(TripIslandPreviewSequence.totalActivityDuration)))
        } catch { /* User cancellation; clean up the matching session below. */ }

        clearIfCurrent(demo)
        guard currentDemo == demo else { return }
        message = Task.isCancelled ? "已停止桌面模拟。" : "桌面模拟已结束，小组件将恢复显示已取得的实际状态。"
        #if DEBUG
        print("DrivingWidgetPreview: ended")
        #endif
    }

    private func clearIfCurrent(_ demo: DrivingWidgetDemoSession) {
        guard SharedStore.loadDrivingWidgetDemoSession() == demo,
              SharedStore.updateDrivingWidgetDemoSession(nil) else { return }
        WidgetCenter.shared.reloadTimelines(ofKind: SharedStore.drivingWidgetKind)
    }
}

/// The debug launch route bypasses normal refresh, account, and recorder flows.
struct TripIslandStandalonePreviewView: View {
    @Environment(\.scenePhase) private var scenePhase
    @ObservedObject private var runner = TripIslandPreviewRunner.shared
    @State private var autoStarted = false
    @State private var visualLoopStartedAt: ContinuousClock.Instant?
    let leave: () -> Void

    private static var visualLoopOnly: Bool {
        #if DEBUG
        ProcessInfo.processInfo.environment["EADO_DRIVING_LOOP_ONLY"] == "1"
        #else
        false
        #endif
    }

    var body: some View {
        VStack(spacing: 17) {
            Text(Self.visualLoopOnly ? "车模动画" : "桌面小组件演示").font(.title2.bold())
            if Self.visualLoopOnly {
                TripIslandDrivingLoop(startedAt: visualLoopStartedAt, paused: scenePhase != .active, loops: true)
                Text("纯本地行驶示意，不读取或唤醒车辆。")
                    .multilineTextAlignment(.center).foregroundStyle(.secondary)
                Button(visualLoopStartedAt == nil ? "开始演示" : "停止演示") {
                    if visualLoopStartedAt == nil { startVisualLoop() } else { visualLoopStartedAt = nil }
                }
                .buttonStyle(.borderedProminent)
            } else {
                TripIslandDrivingLoop(startedAt: runner.animationStartedAt,
                                      paused: scenePhase != .active || !runner.isRunning || runner.isInspectingParked)
                Text(runner.message ?? "演示主屏幕的「车辆动态」小组件，不读取或唤醒车辆。")
                    .multilineTextAlignment(.center).foregroundStyle(.secondary)
                Button(runner.isRunning ? "结束桌面模拟" : "再演示一次") {
                    if runner.isRunning { runner.stop() } else { runner.start() }
                }
                .buttonStyle(.borderedProminent)
            }
            Button("返回 1027EADO") {
                if Self.visualLoopOnly { visualLoopStartedAt = nil } else { runner.stop() }
                leave()
            }
            .buttonStyle(.bordered)
        }
        .padding(28)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .onChange(of: scenePhase, initial: true) { _, phase in
            if phase == .active { startOnceWhenActive() }
        }
        .onReceive(NotificationCenter.default.publisher(for: UIApplication.didBecomeActiveNotification)) { _ in
            startOnceWhenActive()
        }
    }

    private func startOnceWhenActive() {
        guard !autoStarted, UIApplication.shared.applicationState == .active else { return }
        autoStarted = true
        if Self.visualLoopOnly {
            Task { await LegacyTripActivityCleanup.endAll() }
            startVisualLoop()
            return
        }
        #if DEBUG
        print("DrivingWidgetPreview: isolated launch")
        #endif
        runner.start()
    }

    private func startVisualLoop() {
        visualLoopStartedAt = ContinuousClock().now
        #if DEBUG
        print("DrivingWidgetPreview: isolated visual loop started")
        #endif
    }
}

/// Local vector preview with no remote resources.
/// This view never drives the real vehicle or changes its route.
struct TripIslandDrivingLoop: View {
    let startedAt: ContinuousClock.Instant?
    let paused: Bool
    var loops = false
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        let interval = reduceMotion ? 0.5 : 0.1
        TimelineView(.animation(minimumInterval: interval, paused: paused || startedAt == nil)) { _ in
            Group {
                if loops {
                    illustration(ContinuousDrivingFrame(elapsed: elapsed))
                } else {
                    finiteDrive(DrivingLoopFrame(elapsed: elapsed))
                }
            }
            .padding(13)
            .background(Color(red: 0.07, green: 0.11, blue: 0.17), in: RoundedRectangle(cornerRadius: 15))
        }
    }

    private func finiteDrive(_ frame: DrivingLoopFrame) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack(alignment: .firstTextBaseline, spacing: 4) {
                Label(frame.status, systemImage: "circle.fill")
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(frame.tint)
                    .lineLimit(1)
                Spacer(minLength: 6)
                Text(frame.speed.formatted())
                    .font(.system(size: 27, weight: .bold, design: .rounded).monospacedDigit())
                    .foregroundStyle(.white)
                Text("km/h")
                    .font(.caption.weight(.medium))
                    .foregroundStyle(.white.opacity(0.73))
            }
            driveRoad(speedKmh: Double(frame.speed), lighting: frame.light)
                .frame(height: 108)
                .accessibilityHidden(true)
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("模拟驾驶：\(frame.status)")
    }

    private func illustration(_ frame: ContinuousDrivingFrame) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack(spacing: 5) {
                Text("行驶示意")
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(.white)
                Spacer(minLength: 6)
                Label(frame.status, systemImage: "circle.fill")
                    .font(.caption.weight(.semibold))
                    .foregroundStyle(frame.tint)
                    .lineLimit(1)
            }
            driveRoad(speedKmh: frame.speedKmh, lighting: frame.light)
                .frame(height: 108)
                .accessibilityHidden(true)
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("行驶示意：\(frame.status)，不代表实时车况")
    }

    private func driveRoad(speedKmh: Double, lighting: TripIslandAttributes.ContentState.Lighting?) -> some View {
        DrivingIllustration(speedKmh: speedKmh, lighting: lighting,
                            running: !paused && startedAt != nil, reducedMotion: reduceMotion)
            .clipShape(RoundedRectangle(cornerRadius: 10))
    }

    private struct ContinuousDrivingFrame {
        let status: String
        let tint: Color
        let speedKmh: Double
        let light: TripIslandAttributes.ContentState.Lighting?

        init(elapsed: TimeInterval?) {
            let time = max(0, elapsed ?? 0)
            let period = 12.0
            let angularRate = 2 * Double.pi / period
            let angle = time.truncatingRemainder(dividingBy: period) * angularRate
            let acceleration = cos(angle)
            speedKmh = elapsed == nil ? 0 : 43 + 23 * sin(angle)
            if elapsed == nil {
                status = "等待演示"
                tint = .white.opacity(0.72)
                light = nil
            } else if acceleration > 0.60 {
                status = "加速"
                tint = Color(red: 0.65, green: 0.89, blue: 1)
                light = .accelerating
            } else if acceleration < -0.60 {
                status = "刹车"
                tint = Color(red: 1, green: 0.45, blue: 0.45)
                light = .braking
            } else {
                status = "巡航"
                tint = .mint
                light = nil
            }
        }
    }

    private var elapsed: TimeInterval? {
        guard let startedAt else { return nil }
        let duration = startedAt.duration(to: ContinuousClock().now).components
        return Double(duration.seconds) + Double(duration.attoseconds) / 1e18
    }
}

private struct DrivingLoopFrame {
    let speed: Int
    let light: TripIslandAttributes.ContentState.Lighting?
    let isWaiting: Bool

    var status: String {
        if isWaiting { return "等待演示" }
        if speed == 0 && light != .accelerating { return "模拟停车" }
        switch light {
        case .accelerating: return "模拟加速"
        case .braking: return "模拟刹车"
        case nil: return "模拟匀速"
        }
    }

    var tint: Color {
        switch light {
        case .accelerating: return Color(red: 0.65, green: 0.89, blue: 1)
        case .braking: return Color(red: 1, green: 0.45, blue: 0.45)
        case nil: return speed > 0 ? .mint : .white.opacity(0.72)
        }
    }

    init(elapsed: TimeInterval?) {
        let time = min(TripIslandPreviewSequence.duration, max(0, elapsed ?? 0))
        var previous = 0.0
        var pace = 0.0
        var currentLight: TripIslandAttributes.ContentState.Lighting?
        let steps = TripIslandPreviewSequence.steps
        for (index, step) in steps.enumerated() where step.offset <= time {
            let nextOffset = index + 1 < steps.count ? steps[index + 1].offset : TripIslandPreviewSequence.duration
            let portion = min(time, nextOffset) - step.offset
            let target = Double(step.speedKmh)
            let ramp = step.lighting == .braking ? 2.0 : 1.4
            let transition = min(portion, ramp)
            pace = previous + (target - previous) * transition / ramp
            previous = target
            currentLight = step.lighting
        }
        self.speed = Int(pace.rounded())
        self.light = elapsed != nil && time < TripIslandPreviewSequence.duration ? currentLight : nil
        self.isWaiting = elapsed == nil
    }
}
