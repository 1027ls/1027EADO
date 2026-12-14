import Foundation

enum TripWidgetAction: String {
    case open, start, stop

    private static let scheme = "suisuichangan"
    private static let host = "phone-track"

    static func parse(_ url: URL, current: TripWidgetSnapshot) -> Self? {
        guard let route = URLComponents(url: url, resolvingAgainstBaseURL: false),
              route.scheme == scheme, route.host == host, route.user == nil, route.password == nil,
              route.port == nil, route.fragment == nil,
              let action = Self(rawValue: String(route.path.dropFirst())), route.path == "/\(action.rawValue)" else { return nil }
        if action == .open { return route.query == nil ? .open : nil }
        guard current.allows(action), let key = current.actionKey, !key.isEmpty,
              route.queryItems == [URLQueryItem(name: "action", value: key)] else { return .open }
        return action
    }

    fileprivate func makeURL(actionKey: String? = nil) -> URL {
        var route = URLComponents()
        route.scheme = Self.scheme
        route.host = Self.host
        route.path = "/\(rawValue)"
        if let actionKey { route.queryItems = [URLQueryItem(name: "action", value: actionKey)] }
        return route.url!
    }
}

struct TripWidgetSnapshot: Codable, Equatable {
    let startedAt: Date?
    let canStart: Bool
    let actionKey: String?

    init(startedAt: Date?, canStart: Bool, actionKey: String? = nil) {
        self.startedAt = startedAt
        self.canStart = canStart
        self.actionKey = actionKey
    }

    fileprivate func allows(_ action: TripWidgetAction) -> Bool {
        switch action {
        case .open: true
        case .start: canStart && startedAt == nil
        case .stop: startedAt != nil
        }
    }

    func url(for action: TripWidgetAction) -> URL {
        guard action != .open, let actionKey, !actionKey.isEmpty, allows(action) else {
            return TripWidgetAction.open.makeURL()
        }
        return action.makeURL(actionKey: actionKey)
    }
}

/// Read-only drive presentation for WidgetKit. Never contains locations, account
/// identifiers, or inputs to vehicle controls.
struct DrivingWidgetSnapshot: Codable, Equatable {
    // Vehicle exists only to recognize and ignore data persisted by older builds.
    enum Source: String, Codable { case vehicle, phoneTrack, phoneSpeed }
    enum Phase: String, Codable { case driving, lowSpeed, awaiting, accelerating, braking }

    let source: Source
    let phase: Phase
    let speedKmh: Int?
    let observedAt: Date
    let freshUntil: Date
    let hintUntil: Date?
    let laneMotion: DrivingWidgetLaneMotion?

    init(source: Source, phase: Phase, speedKmh: Int?, observedAt: Date, freshUntil: Date,
         hintUntil: Date? = nil, laneMotion: DrivingWidgetLaneMotion? = nil) {
        self.source = source
        self.phase = phase
        self.speedKmh = speedKmh
        self.observedAt = observedAt
        self.freshUntil = freshUntil
        self.hintUntil = hintUntil
        self.laneMotion = laneMotion
    }

    func isFresh(at date: Date) -> Bool {
        freshUntil > observedAt && date < freshUntil && observedAt <= date.addingTimeInterval(5)
    }

    func asLastReading() -> Self {
        .init(source: source, phase: Self.phase(for: speedKmh, hint: nil),
              speedKmh: speedKmh, observedAt: observedAt, freshUntil: observedAt)
    }

    func trackingLane(after previous: Self?, now: Date) -> Self {
        let before = previous?.laneMotion ?? .idle
        let pace: DrivingWidgetLaneMotion
        if isFresh(at: now), let speedKmh,
           previous?.source != source || observedAt > (previous?.observedAt ?? .distantPast) {
            let lastSpeed = previous.flatMap {
                $0.source == source && $0.isFresh(at: observedAt) ? $0.speedKmh : nil
            }
            pace = before.advancing(from: lastSpeed, to: speedKmh)
        } else {
            pace = before
        }
        return holdingLane(at: pace)
    }

    func holdingLane(at motion: DrivingWidgetLaneMotion) -> Self {
        .init(source: source, phase: phase, speedKmh: speedKmh, observedAt: observedAt,
              freshUntil: freshUntil, hintUntil: hintUntil, laneMotion: motion)
    }

    func presentingLane(after previous: DrivingWidgetLaneMotion) -> Self {
        holdingLane(at: laneMotion?.bounded(after: previous) ?? previous)
    }

    static func phase(for speed: Int?, hint: TripIslandAttributes.ContentState.Lighting?) -> Phase {
        guard let speed else { return .awaiting }
        if speed == 0 { return .lowSpeed }
        if hint == .accelerating { return .accelerating }
        if hint == .braking { return .braking }
        return speed >= 4 ? .driving : .lowSpeed
    }

    static func phoneSpeed(speed: Double, observedAt: Date, freshUntil: Date,
                           hint: TripIslandAttributes.ContentState.Lighting?, hintUntil: Date,
                           now: Date) -> Self? {
        guard speed.isFinite, (0...240).contains(speed), observedAt > .distantPast,
              observedAt <= now.addingTimeInterval(1), freshUntil > observedAt, now < freshUntil else { return nil }
        let rounded = Int(speed.rounded())
        let currentHint = hintUntil > now ? hint : nil
        let phase: Phase = currentHint == .braking ? .braking : Self.phase(for: rounded, hint: currentHint)
        return .init(source: .phoneSpeed, phase: phase, speedKmh: rounded, observedAt: observedAt,
                     freshUntil: freshUntil, hintUntil: currentHint == nil ? nil : hintUntil)
    }
}

/// Accumulated dash lengths, not a speed-derived position. The target phase
/// never wraps or moves backwards when the car decelerates.
struct DrivingWidgetLaneMotion: Codable, Equatable {
    enum Pacing: String, Codable { case steady, accelerating, braking }
    let distance: Double
    let pacing: Pacing
    static let idle = Self(distance: 0, pacing: .steady)
    static let maximumStep = 0.8

    func bounded(after previous: Self) -> Self {
        guard distance.isFinite, distance > previous.distance else { return previous }
        return Self(distance: min(distance, previous.distance + Self.maximumStep), pacing: pacing)
    }

    func advancing(from previous: Int?, to current: Int) -> Self {
        let before = max(0, previous ?? 0)
        let after = max(0, current)
        guard before > 0 || after > 0 else { return self }
        let pacing: Pacing = after >= before + 4 ? .accelerating : (before >= after + 4 ? .braking : .steady)
        let normalizedSpeed = min(1, (Double(before) + Double(after)) / 108)
        return Self(distance: distance + 0.9 * normalizedSpeed, pacing: pacing)
    }

    static func demo(at offset: TimeInterval) -> Self {
        var motion = idle
        var previous = 0
        for step in TripIslandPreviewSequence.steps where step.offset <= offset {
            motion = motion.advancing(from: previous, to: step.speedKmh).bounded(after: motion)
            previous = step.speedKmh
        }
        return motion
    }
}

/// A short-lived, explicitly labeled widget demo, stored separately from car data.
struct DrivingWidgetDemoSession: Codable, Equatable {
    /// WidgetKit may skip closely spaced entries. A selected preview state
    /// holds long enough to inspect on the real Home Screen without a timer.
    enum HeldPhase: String, Codable, CaseIterable, Identifiable {
        case lowSpeed, accelerating, higher, braking, stationary

        var id: String { rawValue }

        var title: String {
            switch self {
            case .lowSpeed: "低速行驶"
            case .accelerating: "加速"
            case .higher: "高速行驶"
            case .braking: "刹车减速"
            case .stationary: "已停稳"
            }
        }

        var step: TripIslandPreviewSequence.Step {
            switch self {
            case .lowSpeed: .init(offset: 1, speedKmh: 12, lighting: nil)
            case .accelerating: .init(offset: 1, speedKmh: 36, lighting: .accelerating)
            case .higher: .init(offset: 1, speedKmh: 82, lighting: nil)
            case .braking: .init(offset: 1, speedKmh: 28, lighting: .braking)
            case .stationary: .init(offset: 1, speedKmh: 0, lighting: nil)
            }
        }
    }

    static let heldPreviewDuration: TimeInterval = 5 * 60
    let startedAt: Date
    let expiresAt: Date
    let heldPhase: HeldPhase?

    init(startedAt: Date, expiresAt: Date, heldPhase: HeldPhase? = nil) {
        self.startedAt = startedAt
        self.expiresAt = expiresAt
        self.heldPhase = heldPhase
    }

    func isActive(at date: Date) -> Bool { startedAt <= date && date < expiresAt }
}

enum SharedStore {
    static let group = "group.com.icar.core"
    static let statusKey = "vehicle.status"
    static let tripWidgetKind = "PhoneTripRecorderWidget"
    static let drivingWidgetKind = "EADODrivingStatusWidget"
    private static let tripWidgetKey = "phoneTrack.widget.snapshot.v1"
    private static let drivingWidgetKey = "driving.widget.snapshot.v1"
    private static let drivingWidgetDemoKey = "driving.widget.demo.v1"

    static var defaults: UserDefaults { UserDefaults(suiteName: group) ?? .standard }

    static func save(_ status: VehicleStatus) {
        if let data = try? JSONEncoder().encode(status) { defaults.set(data, forKey: statusKey) }
    }

    static func loadStatus() -> VehicleStatus {
        guard let data = defaults.data(forKey: statusKey),
              let status = try? JSONDecoder().decode(VehicleStatus.self, from: data) else { return VehicleStatus() }
        return status
    }

    static func loadTripWidgetSnapshot() -> TripWidgetSnapshot {
        guard let data = defaults.data(forKey: tripWidgetKey),
              let snapshot = try? JSONDecoder().decode(TripWidgetSnapshot.self, from: data) else {
            return TripWidgetSnapshot(startedAt: nil, canStart: false)
        }
        return snapshot
    }

    static func loadDrivingWidgetSnapshot(from store: UserDefaults = SharedStore.defaults) -> DrivingWidgetSnapshot? {
        guard let data = store.data(forKey: drivingWidgetKey) else { return nil }
        return try? JSONDecoder().decode(DrivingWidgetSnapshot.self, from: data)
    }

    static func loadPhoneDrivingWidgetSnapshot(from store: UserDefaults = SharedStore.defaults) -> DrivingWidgetSnapshot? {
        guard let snapshot = loadDrivingWidgetSnapshot(from: store), snapshot.source != .vehicle else { return nil }
        return snapshot
    }

    @discardableResult
    static func updateDrivingWidgetSnapshot(_ snapshot: DrivingWidgetSnapshot?,
                                            in store: UserDefaults = SharedStore.defaults) -> Bool {
        guard let snapshot else {
            guard store.object(forKey: drivingWidgetKey) != nil else { return false }
            store.removeObject(forKey: drivingWidgetKey)
            return true
        }
        guard snapshot != loadDrivingWidgetSnapshot(from: store),
              let data = try? JSONEncoder().encode(snapshot) else { return false }
        store.set(data, forKey: drivingWidgetKey)
        return true
    }

    static func loadDrivingWidgetDemoSession(from store: UserDefaults = SharedStore.defaults) -> DrivingWidgetDemoSession? {
        guard let data = store.data(forKey: drivingWidgetDemoKey) else { return nil }
        return try? JSONDecoder().decode(DrivingWidgetDemoSession.self, from: data)
    }

    @discardableResult
    static func updateDrivingWidgetDemoSession(_ demo: DrivingWidgetDemoSession?,
                                               in store: UserDefaults = SharedStore.defaults) -> Bool {
        guard let demo else {
            guard store.object(forKey: drivingWidgetDemoKey) != nil else { return false }
            store.removeObject(forKey: drivingWidgetDemoKey)
            return true
        }
        guard demo.expiresAt > demo.startedAt, demo != loadDrivingWidgetDemoSession(from: store),
              let data = try? JSONEncoder().encode(demo) else { return false }
        store.set(data, forKey: drivingWidgetDemoKey)
        return true
    }

    /// Rotate the local action key only when the target state changes, so a
    /// cached button for an old trip cannot start or stop a different session.
    @discardableResult
    static func updateTripWidget(startedAt: Date?, canStart: Bool) -> Bool {
        let old = loadTripWidgetSnapshot()
        guard old.actionKey == nil || old.startedAt != startedAt || old.canStart != canStart else { return false }
        let snapshot = TripWidgetSnapshot(startedAt: startedAt, canStart: canStart, actionKey: UUID().uuidString)
        guard let data = try? JSONEncoder().encode(snapshot) else { return false }
        defaults.set(data, forKey: tripWidgetKey)
        return true
    }
}

