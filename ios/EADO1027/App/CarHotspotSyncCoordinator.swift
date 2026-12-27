import Combine
import Foundation
import OSLog
@preconcurrency import Network

/// Shared foreground sync owner. It never pairs silently, invokes vehicle APIs, or runs a background timer.
@MainActor
final class CarHotspotSyncCoordinator: ObservableObject {
    static let shared = CarHotspotSyncCoordinator()
    @Published private(set) var pendingCount = 0
    @Published private(set) var acknowledgementPendingCount = 0
    @Published private(set) var hasPendingInformation = false
    @Published private(set) var pendingMayBeIncomplete = false
    @Published private(set) var isSyncing = false
    @Published private(set) var retryAt: Date?
    @Published private(set) var status = ""

    private weak var session: AppSession?
    private weak var recorder: PhoneTrackRecorder?
    private let queueStore = CarHotspotSyncQueueStore()
    private let networkQueue = DispatchQueue(label: "eado-hotspot-recovery")
    private var browser: NWBrowser?
    private var pathMonitor: NWPathMonitor?
    private var endpoints: [NWEndpoint] = []
    private var endpointSet = Set<NWEndpoint>()
    private var pathAvailable = false
    private var foreground = false
    private var scope = "", peer = ""
    private var generation: UInt64 = 0
    private var manualDepth = 0
    private var automaticTask: Task<Void, Never>?
    private var transferTask: Task<CarHotspotTransferResult, Error>?
    private var transferID: UUID?
    private var lastWake = Date.distantPast

    var pendingSummary: String {
        if pendingCount > 0 { return "\(pendingMayBeIncomplete ? "至少 " : "")\(pendingCount) 条轨迹待补传" }
        if acknowledgementPendingCount > 0 { return "手机已保存，\(acknowledgementPendingCount) 条车机清理待确认" }
        return hasPendingInformation ? "已知轨迹已同步" : "待连接车机确认"
    }

    func update(session: AppSession, recorder: PhoneTrackRecorder, foreground: Bool) {
        self.session = session; self.recorder = recorder
        let nextScope = session.loggedIn ? PhoneTrackVehicleScope.current() ?? "" : ""
        let nextPeer = nextScope.isEmpty ? "" : CarHotspotTrust(scope: nextScope)?.name ?? ""
        guard self.foreground != foreground || scope != nextScope || peer != nextPeer else { return }
        CarHotspotLogging.coordinator.info("state update foreground=\(foreground, privacy: .public) loggedIn=\(session.loggedIn, privacy: .public) hasScope=\(!nextScope.isEmpty, privacy: .public) hasTrust=\(CarHotspotTrust(scope: nextScope)?.key != nil, privacy: .public)")
        self.foreground = foreground; scope = nextScope; peer = nextPeer
        resetRecovery()
    }

    func beginManualInteraction() {
        CarHotspotLogging.ui.info("manual interaction begin")
        manualDepth += 1; generation &+= 1
        automaticTask?.cancel(); automaticTask = nil
        transferTask?.cancel(); retryAt = nil
        browser?.cancel(); browser = nil; pathMonitor?.cancel(); pathMonitor = nil
    }
    func endManualInteraction() {
        CarHotspotLogging.ui.info("manual interaction end")
        manualDepth = max(0, manualDepth - 1)
        if manualDepth == 0 { resetRecovery() }
    }
    func retryNow() {
        guard foreground, manualDepth == 0, !isSyncing else { return }
        CarHotspotLogging.ui.info("manual retry requested")
        resetRecovery()
    }

    func synchronize(_ client: CarHotspotClient, scope: String, session: AppSession,
                     recorder: PhoneTrackRecorder, trust: CarHotspotTrust?,
                     progress: @escaping (String) -> Void) async throws -> String {
        // Manual flow takes ownership only after the previous transfer's cancellation has fully settled.
        CarHotspotLogging.coordinator.info("manual synchronize begin")
        generation &+= 1; automaticTask?.cancel(); automaticTask = nil
        if let old = transferTask { old.cancel(); _ = await old.result }
        guard session.loggedIn, PhoneTrackVehicleScope.current() == scope,
              let currentPeer = CarHotspotTrust(scope: scope)?.name else { throw CarHotspotError.rejected }
        let result = try await run(client, scope: scope, peer: currentPeer, session: session, recorder: recorder,
                                   trust: trust, progress: progress)
        CarHotspotLogging.coordinator.info("manual synchronize finished")
        status = result.message
        return result.message
    }

    private func resetRecovery() {
        CarHotspotLogging.coordinator.debug("reset recovery foreground=\(self.foreground, privacy: .public) manualDepth=\(self.manualDepth, privacy: .public) hasPeer=\(!self.peer.isEmpty, privacy: .public)")
        generation &+= 1
        automaticTask?.cancel(); automaticTask = nil; transferTask?.cancel(); retryAt = nil
        browser?.cancel(); browser = nil; pathMonitor?.cancel(); pathMonitor = nil
        endpoints = []; endpointSet = []; pathAvailable = false
        lastWake = .distantPast
        publishQueue()
        guard foreground, !peer.isEmpty, manualDepth == 0,
              CarHotspotTrust(scope: scope)?.key != nil else { return }
        let owner = generation
        let parameters = NWParameters.tcp; parameters.prohibitedInterfaceTypes = [.cellular]
        let browse = NWBrowser(for: .bonjour(type: CarHotspotClient.bonjourServiceType, domain: "local."), using: parameters)
        browse.browseResultsChangedHandler = { [weak self] results, _ in
            let values = results.map(\.endpoint)
            CarHotspotLogging.discovery.debug("coordinator browser results=\(values.count, privacy: .public)")
            Task { @MainActor [weak self] in
                guard let self, self.generation == owner else { return }
                let set = Set(values)
                guard set != self.endpointSet else { return }
                self.endpointSet = set; self.endpoints = values
                if !values.isEmpty { self.wake() }
            }
        }
        browse.stateUpdateHandler = { [weak self] state in
            CarHotspotLogging.discovery.debug("coordinator browser state \(String(describing: state), privacy: .public)")
            if case .failed = state {
                Task { @MainActor [weak self] in
                    guard let self, self.generation == owner, !self.isSyncing else { return }
                    self.status = "本地查找暂不可用，可点车机同步检查权限。"
                }
            }
        }
        browser = browse; browse.start(queue: networkQueue)
        let monitor = NWPathMonitor()
        monitor.pathUpdateHandler = { [weak self] path in
            let available = path.status == .satisfied
            CarHotspotLogging.path.info("path status=\(String(describing: path.status), privacy: .public) available=\(available, privacy: .public) interface=\(String(describing: path.availableInterfaces.map { $0.type }), privacy: .public)")
            Task { @MainActor [weak self] in
                guard let self, self.generation == owner else { return }
                let recovered = available && !self.pathAvailable
                self.pathAvailable = available
                if recovered { self.wake() }
            }
        }
        pathMonitor = monitor; monitor.start(queue: networkQueue)
        wake()
    }

    private func wake() {
        guard foreground, manualDepth == 0, automaticTask == nil, !peer.isEmpty,
              let session, let recorder, session.loggedIn,
              let key = CarHotspotTrust(scope: scope)?.key else { return }
        CarHotspotLogging.coordinator.debug("coordinator wake")
        // Coalesce the path and Bonjour callbacks for one physical reconnect.
        guard Date().timeIntervalSince(lastWake) >= 1 else { return }
        lastWake = Date()
        let owner = generation, currentScope = scope, currentPeer = peer
        automaticTask = Task { @MainActor [weak self] in
            guard let self else { return }
            defer { if self.generation == owner { self.automaticTask = nil; self.retryAt = nil } }
            var failures = 0
            for pass in 0..<4 {
                guard !Task.isCancelled, self.generation == owner, self.foreground, self.manualDepth == 0 else { return }
                do {
                    CarHotspotLogging.coordinator.info("automatic pass=\(pass + 1, privacy: .public)")
                    if let old = self.transferTask { _ = await old.result }
                    try Task.checkCancellation()
                    self.status = "正在查找已配对车机…"
                    let candidates = self.endpoints
                    DiagnosticJournal.shared.record(.sync, "自动重连候选数", .begin, number: candidates.count)
                    CarHotspotLogging.resume.debug("automatic resume candidates=\(candidates.count, privacy: .public)")
                    let resumed: CarHotspotClient?
                    guard let trust = CarHotspotTrust(scope: currentScope), trust.name == currentPeer,
                          trust.key == key, PhoneTrackVehicleScope.current() == currentScope else { return }
                    if candidates.isEmpty {
                        if let direct = try await trust.reconnect(key) { resumed = direct }
                        else { resumed = try await CarHotspotTransfer.resumeDiscovered(key) }
                    } else if let discovered = try await CarHotspotTransfer.resume(key, at: candidates) {
                        resumed = discovered
                    } else {
                        resumed = try await trust.reconnect(key)
                    }
                    guard let client = resumed else { throw CarHotspotError.unavailable }
                    guard self.generation == owner else { return }
                    let result = try await self.run(client, scope: currentScope, peer: currentPeer,
                        session: session, recorder: recorder, trust: nil) { [weak self] message in
                            guard let self, self.generation == owner else { return }
                            self.status = message
                        }
                    guard self.generation == owner else { return }
                    self.status = result.message
                    if !result.hasMore || !result.madeProgress { return }
                    failures = 0
                    if pass < 3 { self.retryAt = Date().addingTimeInterval(1); try await Task.sleep(for: .seconds(1)) }
                } catch is CancellationError { return }
                catch {
                    guard self.generation == owner, !Task.isCancelled else { return }
                    DiagnosticJournal.shared.hotspotFailure(error)
                    CarHotspotLogging.coordinator.error("automatic sync failed \(String(describing: error), privacy: .public)")
                    failures += 1
                    guard pass < 3, let delay = CarHotspotSyncRetryPolicy.delay(afterFailures: failures) else {
                        self.status = "\(error.localizedDescription) 待补传记录已保留，重新连上车机或回到 App 后会再试。"
                        return
                    }
                    self.retryAt = Date().addingTimeInterval(delay)
                    self.status = "连接中断，\(Int(delay)) 秒后自动补传；原轨迹保留。"
                    try? await Task.sleep(for: .seconds(delay))
                }
            }
        }
    }

    private func run(_ client: CarHotspotClient, scope: String, peer: String, session: AppSession,
                     recorder: PhoneTrackRecorder, trust: CarHotspotTrust?,
                     progress: @escaping (String) -> Void) async throws -> CarHotspotTransferResult {
        guard transferTask == nil else { throw CarHotspotError.unavailable }
        let token = UUID()
        transferID = token; isSyncing = true; retryAt = nil
        DiagnosticJournal.shared.record(.sync, "传输轨迹", .begin)
        CarHotspotLogging.importFlow.info("transfer begin")
        let task = Task { @MainActor in
            defer {
                if transferID == token {
                    CarHotspotLogging.importFlow.info("transfer finished")
                    transferTask = nil; transferID = nil; isSyncing = false; publishQueue()
                }
            }
            return try await CarHotspotTransfer.importTracks(client, scope: scope, session: session, recorder: recorder,
                trust: trust, queueStore: queueStore, peer: peer) { message in progress(message); publishQueue() }
        }
        transferTask = task
        return try await withTaskCancellationHandler { try await task.value } onCancel: { task.cancel() }
    }

    private func publishQueue() {
        guard !peer.isEmpty else {
            pendingCount = 0; acknowledgementPendingCount = 0; hasPendingInformation = false
            pendingMayBeIncomplete = false; status = ""; return
        }
        do {
            let entry = try queueStore.entry(for: peer)
            pendingCount = entry.pendingCount
            acknowledgementPendingCount = entry.acknowledgementsSupported == false ? 0 : entry.acknowledgementCount
            hasPendingInformation = entry.observedAt != nil
            pendingMayBeIncomplete = entry.listMayHaveMore
        } catch { status = "待同步状态暂不可读取，请解锁或检查手机空间后重试。" }
    }
}
