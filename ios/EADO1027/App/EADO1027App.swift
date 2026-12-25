import Combine
import SwiftUI
import UIKit
import UserNotifications
import WidgetKit

@main
struct EADO1027App: App {
    @UIApplicationDelegateAdaptor(ParkingReminderDelegate.self) private var parkingReminders
    @Environment(\.scenePhase) private var scenePhase
    @StateObject private var session = AppSession()
    @StateObject private var phoneTrackRecorder = PhoneTrackRecorder.shared
    @StateObject private var hotspotSync = CarHotspotSyncCoordinator.shared
    @StateObject private var phoneSpeedometer = PhoneSpeedometer()
    @State private var selectedTab = DashboardTab.vehicle
    @State private var pendingWidgetURL: URL?
    @State private var didRestoreInForeground = false
    @State private var phoneWidgetLighting = TripIslandLightingTracker()
    @State private var lastPhoneWidgetSample: (startedAt: Date, snapshot: DrivingWidgetSnapshot)?
    @State private var showingLiveDriving = false
    @State private var opensInstrumentAfterLogin = false
    @State private var showingStandaloneInstrumentPreview = Self.instrumentPreviewRequested
    @State private var showingStandaloneActivityPreview = Self.activityPreviewRequested
    @State private var showingDisplayModePreview = Self.displayModePreviewRequested
    @State private var previewDisplayMode = AppDisplayMode.system
    @State private var lastDrivingWidgetReloadAt: Date?
    @State private var lastDrivingWidgetReloaded: DrivingWidgetSnapshot?
    @State private var showingStandaloneWidgetPreview = TripIslandPreviewRunner.wasLaunchedForPreview
    @AppStorage(AppSession.hourlyVehicleWakeEnabledKey) private var hourlyVehicleWakeEnabled = false
    @AppStorage(DrivingLiveActivityController.automaticIgnitionEnabledKey)
    private var ignitionActivityEnabled = true
    @AppStorage(DrivingSimulationPreference.enabledKey) private var simulationEnabled = false
    @AppStorage("monitor.lowVoltageThreshold") private var lowVoltageThreshold = 12.2
    @AppStorage(AppDisplayMode.storageKey) private var storedDisplayMode = AppDisplayMode.system.rawValue

    private var displayMode: Binding<AppDisplayMode> {
        Binding(get: { AppDisplayMode(rawValue: storedDisplayMode) ?? .system },
                set: { storedDisplayMode = $0.rawValue })
    }

    private var hourlyVehicleWakeInForeground: Bool {
        scenePhase == .active && hourlyVehicleWakeEnabled && session.loggedIn && !session.hourlyVehicleWakeIsPausedForLowVoltage
    }

    private static var instrumentPreviewRequested: Bool {
        #if DEBUG
        return ProcessInfo.processInfo.arguments.contains("--preview-driving-instrument")
        #else
        return false
        #endif
    }

    private static var activityPreviewRequested: Bool {
        #if DEBUG
        return ProcessInfo.processInfo.arguments.contains("--preview-lock-activity")
        #else
        return false
        #endif
    }

    private static var displayModePreviewRequested: Bool {
        #if DEBUG
        return ProcessInfo.processInfo.arguments.contains("--verify-theme-cycle")
        #else
        return false
        #endif
    }

    var body: some Scene {
        WindowGroup {
            Group {
                if showingDisplayModePreview {
                    AppDisplayModeCheckPage(selection: $previewDisplayMode) { showingDisplayModePreview = false }
                } else if showingStandaloneActivityPreview {
                    DrivingLiveActivityPreviewPage { showingStandaloneActivityPreview = false }
                        .task { reloadDrivingWidgetAfterUpgrade() }
                } else if showingStandaloneInstrumentPreview {
                    LiveVehicleDrivingPage(demonstrationOnly: true, onExit: { showingStandaloneInstrumentPreview = false })
                        .environmentObject(phoneSpeedometer)
                        .task { await DrivingLiveActivityController.shared.cleanupOrphans() }
                } else if showingStandaloneWidgetPreview {
                    TripIslandStandalonePreviewView { showingStandaloneWidgetPreview = false }
                } else {
                    normalContent
                }
            }
            .background {
                AppWindowAppearance(
                    style: (showingDisplayModePreview ? previewDisplayMode : displayMode.wrappedValue).windowStyle,
                    logDiagnostic: showingDisplayModePreview
                )
                .frame(width: 0, height: 0)
                .allowsHitTesting(false)
                .accessibilityHidden(true)
            }
        }
        .backgroundTask(.appRefresh(AppSession.hourlyVehicleWakeTaskIdentifier)) {
            await refreshInBackgroundUnlessPreviewing()
        }
    }

    private func refreshInBackgroundUnlessPreviewing() async {
        guard !showingStandaloneWidgetPreview, !showingStandaloneInstrumentPreview,
              !showingStandaloneActivityPreview, !showingDisplayModePreview else { return }
        await session.handleBackgroundRefresh()
    }

    private var normalContent: some View {
            RootView(selectedTab: $selectedTab, showingLiveDriving: $showingLiveDriving, appearanceMode: displayMode)
                .environmentObject(session)
                .environmentObject(phoneTrackRecorder)
                .environmentObject(phoneSpeedometer)
                .task {
                    UserDefaults.standard.removeObject(forKey: "monitor.ignitionPollingEnabled")
                    reloadDrivingWidgetAfterUpgrade()
                    await DrivingLiveActivityController.shared.cleanupOrphans()
                }
                .onChange(of: scenePhase, initial: true) { _, phase in
                    if phase == .active { DiagnosticJournal.shared.record(.app, "进入前台") }
                    if phase == .background { DiagnosticJournal.shared.record(.app, "进入后台") }
                    updatePhoneSpeedometer()
                    hotspotSync.update(session: session, recorder: phoneTrackRecorder, foreground: phase == .active)
                    if phase == .background {
                        session.interruptStowForBackground()
                        session.reconcileHourlyVehicleWakeSchedule()
                    }
                    updateDrivingWidget()
                    guard phase == .active else { return }
                    performPendingWidgetAction()
                    publishTripWidget()
                    considerAutomaticDrivingActivity()
                    if !didRestoreInForeground {
                        didRestoreInForeground = true
                        Task {
                            await session.restore()
                        }
                    }
                }
                .onReceive(NotificationCenter.default.publisher(for: UIApplication.didBecomeActiveNotification)) { _ in
                    updatePhoneSpeedometer()
                    performPendingWidgetAction()
                    considerAutomaticDrivingActivity()
                }
                .onOpenURL { handleOpenURL($0) }
                .onChange(of: session.loggedIn, initial: true) { _, loggedIn in
                    updatePhoneSpeedometer()
                    hotspotSync.update(session: session, recorder: phoneTrackRecorder, foreground: scenePhase == .active)
                    if !loggedIn && (phoneTrackRecorder.isRecording || phoneTrackRecorder.isStarting) {
                        phoneTrackRecorder.stop()
                    }
                    session.reconcileHourlyVehicleWakeSchedule()
                    publishTripWidget()
                    if !loggedIn {
                        showingLiveDriving = false
                        if DrivingLiveActivityController.shared.isRunning {
                            Task { @MainActor in await DrivingLiveActivityController.shared.stop() }
                        }
                    } else if opensInstrumentAfterLogin {
                        opensInstrumentAfterLogin = false
                        showingLiveDriving = true
                    }
                    updateDrivingWidget()
                }
                .onChange(of: hourlyVehicleWakeEnabled) { _, _ in session.reconcileHourlyVehicleWakeSchedule() }
                .onChange(of: ignitionActivityEnabled, initial: true) { wasEnabled, enabled in
                    updatePhoneSpeedometer()
                    if enabled {
                        if !wasEnabled { DrivingLiveActivityController.shared.resetAutomaticStartEligibility() }
                        considerAutomaticDrivingActivity()
                    } else {
                        Task { @MainActor in
                            guard !ignitionActivityEnabled else { return }
                            await DrivingLiveActivityController.shared.stopPhoneDashboardActivities()
                            if !ignitionActivityEnabled && simulationEnabled {
                                // Keep any desktop-only demo; the master only
                                // controls real and simulated lock-screen cards.
                                await DrivingLiveActivityController.shared.stopPreviews()
                            }
                            // The user may have re-enabled the master while
                            // ActivityKit was ending the prior dashboard.
                            if ignitionActivityEnabled { considerAutomaticDrivingActivity() }
                        }
                    }
                }
                .onChange(of: simulationEnabled, initial: true) { _, enabled in
                    guard !enabled else { return }
                    Task { @MainActor in
                        guard !simulationEnabled else { return }
                        await TripIslandPreviewRunner.stopAllPreviews()
                    }
                }
                .onChange(of: lowVoltageThreshold) { _, _ in session.reconcileHourlyVehicleWakeSchedule() }
                .onChange(of: session.hourlyVehicleWakeIsPausedForLowVoltage) { _, _ in
                    session.reconcileHourlyVehicleWakeSchedule()
                }
                .task(id: session.loggedIn && scenePhase != .background) {
                    guard session.loggedIn, scenePhase != .background else { return }
                    await session.runLoginMaintenance()
                }
                .task(id: hourlyVehicleWakeInForeground) {
                    guard hourlyVehicleWakeInForeground else { return }
                    await session.runHourlyVehicleWakeInForeground()
                }
                .onReceive(phoneTrackRecorder.$startedAt.combineLatest(phoneTrackRecorder.$isStarting).dropFirst()) { _, _ in
                    // @Published emits in willSet; read the committed state on the main actor.
                    Task { @MainActor in
                        publishTripWidget()
                        updateDrivingWidget()
                    }
                }
                .onReceive(phoneTrackRecorder.$islandTelemetry.dropFirst()) { _ in
                    Task { @MainActor in updateDrivingWidget() }
                }
                .onReceive(DrivingLiveActivityController.shared.$usesPhoneSpeedInBackground.dropFirst()) { _ in
                    // @Published emits before the activity state commits.
                    Task { @MainActor in updatePhoneSpeedometer() }
                }
                .onReceive(phoneSpeedometer.$reading.dropFirst()) { reading in
                    Task { @MainActor in
                        updateDrivingWidget()
                        guard ignitionActivityEnabled else { return }
                        guard session.loggedIn else { return }
                        await DrivingLiveActivityController.shared.update(reading: reading)
                    }
                }
                .onReceive(session.$drivingIgnition.compactMap { $0 }) { sample in
                    // Ensure the network publisher's willSet has committed; the
                    // shared controller still checks foreground and freshness.
                    Task { @MainActor in
                        guard session.drivingIgnition == sample else { return }
                        considerAutomaticDrivingActivity()
                    }
                }
                .onReceive(session.$drivingTripEnd.compactMap { $0 }) { tripEnd in
                    Task { @MainActor in
                        guard session.drivingActivityScope == tripEnd.scope else { return }
                        await DrivingLiveActivityController.shared.handleTripEnd(tripEnd)
                        considerAutomaticDrivingActivity()
                    }
                }
                .onReceive(phoneTrackRecorder.$recordings.dropFirst()) { _ in
                    Task { @MainActor in session.observeOnboardTripEnd(phoneTrackRecorder.recordings) }
                }
                .onChange(of: session.drivingActivityScope, initial: true) { _, _ in
                    session.observeOnboardTripEnd(phoneTrackRecorder.recordings)
                    hotspotSync.update(session: session, recorder: phoneTrackRecorder, foreground: scenePhase == .active)
                    updateDrivingWidget()
                }
    }

    private func updatePhoneSpeedometer() {
        phoneSpeedometer.setEnabled(
            session.loggedIn, foreground: scenePhase == .active,
            continueInBackground: ignitionActivityEnabled
                && DrivingLiveActivityController.shared.usesPhoneSpeedInBackground
        )
    }

    private func considerAutomaticDrivingActivity() {
        guard ignitionActivityEnabled, let sample = session.drivingIgnition,
              session.drivingActivityScope == sample.scope else { return }
        DrivingLiveActivityController.shared.startIfIgnitionObserved(
            sample, tripEnd: session.drivingTripEnd, reading: phoneSpeedometer.reading
        )
    }

    private func handleOpenURL(_ url: URL) {
        if url.scheme == "eado1027", url.host == "driving",
           ["/phone", "/vehicle"].contains(url.path) {
            selectedTab = .vehicle
            if session.loggedIn {
                showingLiveDriving = true
            } else {
                opensInstrumentAfterLogin = true
            }
            return
        }
        if url.scheme == "eado1027", url.host == "driving",
           ["/preview", "/activity-demo"].contains(url.path) {
            selectedTab = .settings
            return
        }
        guard let action = TripWidgetAction.parse(url, current: SharedStore.loadTripWidgetSnapshot()) else {
            session.handle(url: url)
            return
        }
        selectedTab = .records
        pendingWidgetURL = action == .open ? nil : url
        performPendingWidgetAction()
    }

    private func performPendingWidgetAction() {
        guard UIApplication.shared.applicationState == .active, let url = pendingWidgetURL else { return }
        pendingWidgetURL = nil
        guard session.loggedIn,
              let action = TripWidgetAction.parse(url, current: SharedStore.loadTripWidgetSnapshot()) else { return }
        switch action {
        case .open: break
        case .start:
            phoneTrackRecorder.start(vehicleScope: PhoneTrackVehicleScope.current())
        case .stop:
            phoneTrackRecorder.stop()
        }
        publishTripWidget()
    }

    private func publishTripWidget() {
        let startedAt = phoneTrackRecorder.startedAt
        let canStart = session.loggedIn && startedAt == nil && !phoneTrackRecorder.isStarting
        if SharedStore.updateTripWidget(startedAt: startedAt, canStart: canStart) {
            WidgetCenter.shared.reloadTimelines(ofKind: SharedStore.tripWidgetKind)
        }
    }

    private func updateDrivingWidget() {
        guard session.loggedIn else {
            lastPhoneWidgetSample = nil
            phoneWidgetLighting = TripIslandLightingTracker()
            publishDrivingWidget(nil)
            return
        }
        let now = Date()
        if let reading = phoneSpeedometer.reading, reading.isFresh(at: now),
           let sample = DrivingWidgetSnapshot.phoneSpeed(
               speed: reading.speedKmh, observedAt: reading.observedAt, freshUntil: reading.expiresAt,
               hint: reading.lightHint, hintUntil: reading.hintExpiresAt, now: now
           ) {
            publishDrivingWidget(sample)
            return
        }

        // A separately started trip recording can supply GPS when the live
        // dashboard isn't using the speedometer.
        if let startedAt = phoneTrackRecorder.startedAt, let trackScope = PhoneTrackVehicleScope.current(),
           trackScope == phoneTrackRecorder.activeVehicleScope {
            let telemetry = phoneTrackRecorder.islandTelemetry
            let trip = TripIslandAttributes(source: .phoneTrack, startedAt: startedAt)
            let speed = TripIslandMotionPolicy.phoneSpeed(telemetry?.speedKmh, sampledAt: telemetry?.sampledAt, now: now)
            let hint = phoneWidgetLighting.lighting(for: trip, speedKmh: speed, sampledAt: telemetry?.sampledAt, now: now)
            if lastPhoneWidgetSample?.startedAt != startedAt { lastPhoneWidgetSample = nil }
            if let telemetry, telemetry.sampledAt >= startedAt.addingTimeInterval(-5),
               telemetry.sampledAt <= now.addingTimeInterval(5),
               let speed = telemetry.speedKmh, (0...240).contains(speed),
               telemetry.sampledAt >= (lastPhoneWidgetSample?.snapshot.observedAt ?? .distantPast) {
                let sample = DrivingWidgetSnapshot(source: .phoneTrack,
                    phase: DrivingWidgetSnapshot.phase(for: speed, hint: hint), speedKmh: speed,
                    observedAt: telemetry.sampledAt,
                    freshUntil: telemetry.sampledAt.addingTimeInterval(TripIslandMotionPolicy.phoneFreshness),
                    hintUntil: hint == nil ? nil : telemetry.sampledAt.addingTimeInterval(8))
                lastPhoneWidgetSample = (startedAt, sample)
            }
            publishDrivingWidget(lastPhoneWidgetSample?.snapshot ?? .init(source: .phoneTrack, phase: .awaiting,
                speedKmh: nil, observedAt: startedAt,
                freshUntil: startedAt.addingTimeInterval(TripIslandMotionPolicy.phoneFreshness)))
            return
        }
        lastPhoneWidgetSample = nil
        phoneWidgetLighting = TripIslandLightingTracker()
        // Hold the last phone speed with an explicitly stale status. Never
        // fall back to a cached vehicle speed after the meter stops.
        let last = SharedStore.loadPhoneDrivingWidgetSnapshot()
        publishDrivingWidget(last?.speedKmh == nil ? nil : last?.asLastReading())
    }

    private enum DrivingWidgetEffect: Equatable {
        case ordinary, accelerating, braking, higher

        init?(_ sample: DrivingWidgetSnapshot?, at date: Date) {
            guard let sample, sample.source != .vehicle, sample.isFresh(at: date),
                  let speed = sample.speedKmh, speed > 0,
                  let band = DrivingSpeedBand(kilometersPerHour: speed) else { return nil }
            if let expires = sample.hintUntil, date < expires {
                if sample.phase == .braking { self = .braking; return }
                if sample.phase == .accelerating { self = .accelerating; return }
            }
            self = band == .higher ? .higher : .ordinary
        }
    }

    private func shouldRequestDrivingWidgetEffectReload(for sample: DrivingWidgetSnapshot?,
                                                        since submittedAt: Date, now: Date) -> Bool {
        guard let oldSample = lastDrivingWidgetReloaded, let sample,
              let oldSpeed = oldSample.speedKmh, let speed = sample.speedKmh,
              let before = DrivingWidgetEffect(oldSample, at: submittedAt),
              let after = DrivingWidgetEffect(sample, at: now), before != after else { return false }
        let elapsed = now.timeIntervalSince(submittedAt)
        // A short trend hint would otherwise expire during the normal 30-second
        // coalescing window. WidgetKit still decides when to render the request.
        if after == .braking { return elapsed >= 0.8 }
        if after == .accelerating { return elapsed >= 1.25 }
        if before == .braking { return elapsed >= 1.5 }
        if before == .accelerating { return elapsed >= 2 }
        // Give small GPS fluctuations at the higher-band boundary fewer reloads.
        return elapsed >= (abs(speed - oldSpeed) <= 2 ? 6 : 2.5)
    }

    private func publishDrivingWidget(_ sample: DrivingWidgetSnapshot?) {
        let now = Date()
        let previous = SharedStore.loadPhoneDrivingWidgetSnapshot()
        let lane = previous?.laneMotion ?? .idle
        // Save new samples immediately, but coalesce ordinary speed changes.
        // Source, freshness, stop/start, or distinct visual state changes may
        // request a new timeline without waiting for the ordinary interval.
        if let lastDrivingWidgetReloadAt,
           lastDrivingWidgetReloaded?.source == sample?.source,
           lastDrivingWidgetReloaded?.speedKmh.map({ $0 > 0 }) == sample?.speedKmh.map({ $0 > 0 }),
           lastDrivingWidgetReloaded?.isFresh(at: now) == sample?.isFresh(at: now),
           now.timeIntervalSince(lastDrivingWidgetReloadAt) < 30,
           !shouldRequestDrivingWidgetEffectReload(for: sample, since: lastDrivingWidgetReloadAt, now: now) {
            // No position backlog: a later render (including a system reload)
            // must not jump farther just because these samples were coalesced.
            _ = SharedStore.updateDrivingWidgetSnapshot(sample?.holdingLane(at: lane))
            return
        }
        let lastSubmitted = (lastDrivingWidgetReloaded ?? previous)?.holdingLane(at: lane)
        let snapshot = sample?.trackingLane(after: lastSubmitted, now: now).presentingLane(after: lane)
        let changed = SharedStore.updateDrivingWidgetSnapshot(snapshot)
        guard changed || snapshot != lastDrivingWidgetReloaded else { return }
        lastDrivingWidgetReloaded = snapshot
        lastDrivingWidgetReloadAt = now
        WidgetCenter.shared.reloadTimelines(ofKind: SharedStore.drivingWidgetKind)
    }

    private func reloadDrivingWidgetAfterUpgrade() {
        let key = "driving.widget.lastReloadedBuild"
        guard let build = Bundle.main.object(forInfoDictionaryKey: "CFBundleVersion") as? String,
              UserDefaults.standard.string(forKey: key) != build else { return }
        UserDefaults.standard.set(build, forKey: key)
        // Replace any old widget rendering even when there is no new vehicle data.
        WidgetCenter.shared.reloadTimelines(ofKind: SharedStore.drivingWidgetKind)
    }

}

/// Apply to the owning window so sheet navigation, a system control, and the
/// SwiftUI screens all inherit the same choice. No other scene is changed.
private struct AppWindowAppearance: UIViewRepresentable {
    let style: UIUserInterfaceStyle
    let logDiagnostic: Bool

    func makeUIView(context: Context) -> Attachment { Attachment() }

    func updateUIView(_ view: Attachment, context: Context) {
        view.request(style, diagnostic: logDiagnostic)
    }

    final class Attachment: UIView {
        private var selection: UIUserInterfaceStyle = .unspecified
        private var diagnostic = false

        func request(_ style: UIUserInterfaceStyle, diagnostic: Bool) {
            selection = style
            self.diagnostic = diagnostic
            applyInNextUpdate()
        }

        override func didMoveToWindow() {
            super.didMoveToWindow()
            applyInNextUpdate()
        }

        private func applyInNextUpdate() {
            // Applying a trait can invalidate the SwiftUI tree; defer it and
            // always honor the most recent selection, not a captured old one.
            DispatchQueue.main.async { [weak self] in
                guard let self, let window = self.window,
                      window.overrideUserInterfaceStyle != self.selection else { return }
                window.overrideUserInterfaceStyle = self.selection
                #if DEBUG
                if self.diagnostic {
                    print("EADO theme window: override=\(window.overrideUserInterfaceStyle.rawValue)")
                }
                #endif
            }
        }
    }
}

/// Isolated diagnostics use an in-memory preference and never start AppSession
/// refresh. The same selector and UIWindow bridge are used in normal mode.
private struct AppDisplayModeCheckPage: View {
    @Binding var selection: AppDisplayMode
    let leave: () -> Void
    @Environment(\.colorScheme) private var scheme
    @State private var didCheck = false

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            Text("外观检查").font(.title2.bold())
            AppDisplayModeChoices(selection: $selection)
            Text("当前外观：\(scheme == .dark ? "黑暗" : "明亮")").font(.subheadline)
            Button("返回 1027EADO", action: leave).buttonStyle(.bordered)
        }
        .frame(maxWidth: 338)
        .padding(26)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(Color(uiColor: .systemBackground).ignoresSafeArea())
        .task {
            guard !didCheck else { return }
            didCheck = true
            for mode in [AppDisplayMode.light, .dark, .system] {
                selection = mode
                do { try await Task.sleep(for: .milliseconds(375)) } catch { return }
                #if DEBUG
                print("EADO theme selection: \(mode.rawValue)")
                #endif
            }
        }
        .onChange(of: scheme, initial: true) { _, style in
            #if DEBUG
            print("EADO theme rendered: \(style == .dark ? "dark" : "light")")
            #endif
        }
    }
}

@MainActor
enum DrivingWindowOrientation {
    private static weak var landscapeWindow: UIWindow?

    static func mask(for window: UIWindow?) -> UIInterfaceOrientationMask {
        guard let window else { return .portrait }
        if window.traitCollection.userInterfaceIdiom == .pad { return .all }
        return window === landscapeWindow ? .allButUpsideDown : .portrait
    }

    static func setLandscape(_ prefersLandscape: Bool, in window: UIWindow) {
        if prefersLandscape {
            landscapeWindow = window
        } else if window === landscapeWindow {
            landscapeWindow = nil
        } else {
            return
        }
        guard let scene = window.windowScene else { return }
        var controller = window.rootViewController
        while let current = controller {
            current.setNeedsUpdateOfSupportedInterfaceOrientations()
            controller = current.presentedViewController
        }
        scene.requestGeometryUpdate(.iOS(interfaceOrientations: prefersLandscape ? .landscape : .portrait))
    }
}

private final class ParkingReminderDelegate: NSObject, UIApplicationDelegate, UNUserNotificationCenterDelegate {
    func application(_ application: UIApplication, supportedInterfaceOrientationsFor window: UIWindow?) -> UIInterfaceOrientationMask {
        DrivingWindowOrientation.mask(for: window)
    }

    func application(_ application: UIApplication, didFinishLaunchingWithOptions options: [UIApplication.LaunchOptionsKey: Any]?) -> Bool {
        UNUserNotificationCenter.current().delegate = self
        return true
    }

    nonisolated func userNotificationCenter(_ center: UNUserNotificationCenter, willPresent notification: UNNotification) async -> UNNotificationPresentationOptions {
        let identifier = notification.request.identifier
        guard identifier.hasPrefix(ParkingRecord.notificationPrefix)
                || identifier.hasPrefix("1027EADO.maintenance.")
                || identifier == "cn.eado1027.ios.low-voltage" else { return [] }
        return [.banner, .list, .sound]
    }
}

