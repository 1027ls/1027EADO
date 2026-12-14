import WidgetKit
import SwiftUI

struct VehicleEntry: TimelineEntry {
    let date: Date
    let status: VehicleStatus
}

struct VehicleProvider: TimelineProvider {
    func placeholder(in context: Context) -> VehicleEntry { VehicleEntry(date: .now, status: VehicleStatus(carName: "我的长安", fuel: 72, range: 428, locked: true, online: true, updatedAt: .now)) }
    func getSnapshot(in context: Context, completion: @escaping (VehicleEntry) -> Void) { completion(VehicleEntry(date: .now, status: SharedStore.loadStatus())) }
    func getTimeline(in context: Context, completion: @escaping (Timeline<VehicleEntry>) -> Void) {
        completion(Timeline(entries: [VehicleEntry(date: .now, status: SharedStore.loadStatus())], policy: .after(.now.addingTimeInterval(15 * 60))))
    }
}

struct VehicleWidgetView: View {
    let entry: VehicleEntry
    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack { Text(entry.status.carName).font(.headline); Spacer(); Image(systemName: entry.status.locked ? "lock.fill" : "lock.open.fill") }
            HStack(alignment: .firstTextBaseline) { Text("\(entry.status.range)").font(.system(size: 34, weight: .bold)); Text("km").foregroundStyle(.secondary); Spacer(); Image(systemName: "car.side.fill").font(.title) }
            Link(destination: URL(string: "suisuichangan://command?value=LockDoor")!) { Label("锁车", systemImage: "lock.fill") }
                .font(.caption.bold())
        }.containerBackground(.fill.tertiary, for: .widget)
    }
}

struct SuisuiChanganWidget: Widget {
    var body: some WidgetConfiguration {
        StaticConfiguration(kind: "SuisuiChanganWidget", provider: VehicleProvider()) { VehicleWidgetView(entry: $0) }
            .configurationDisplayName("1027EADO")
            .description("查看续航、车锁状态并快速进入车辆控制。")
            .supportedFamilies([.systemSmall, .systemMedium])
    }
}

private struct TripWidgetEntry: TimelineEntry {
    let date: Date
    let snapshot: TripWidgetSnapshot

    var action: TripWidgetAction {
        if snapshot.startedAt != nil { return .stop }
        return snapshot.canStart ? .start : .open
    }
}

private struct TripWidgetProvider: TimelineProvider {
    func placeholder(in context: Context) -> TripWidgetEntry {
        TripWidgetEntry(date: .now, snapshot: TripWidgetSnapshot(startedAt: nil, canStart: true))
    }

    func getSnapshot(in context: Context, completion: @escaping (TripWidgetEntry) -> Void) {
        completion(context.isPreview ? placeholder(in: context) : currentEntry())
    }

    func getTimeline(in context: Context, completion: @escaping (Timeline<TripWidgetEntry>) -> Void) {
        // The app reloads this widget when recording state changes. No polling.
        completion(Timeline(entries: [currentEntry()], policy: .never))
    }

    private func currentEntry() -> TripWidgetEntry {
        TripWidgetEntry(date: .now, snapshot: SharedStore.loadTripWidgetSnapshot())
    }
}

private struct TripWidgetView: View {
    let entry: TripWidgetEntry
    @Environment(\.widgetFamily) private var family

    private var recording: Bool { entry.snapshot.startedAt != nil }

    var body: some View {
        Group {
            if family == .systemMedium {
                HStack(alignment: .center, spacing: 12) {
                    VStack(alignment: .leading, spacing: 8) {
                        title
                        status
                    }
                    Spacer(minLength: 0)
                    action
                }
            } else {
                VStack(alignment: .leading, spacing: 6) {
                    title
                    Spacer(minLength: 0)
                    status
                    Spacer(minLength: 0)
                    action
                }
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .leading)
        .containerBackground(.fill.tertiary, for: .widget)
        .widgetURL(entry.snapshot.url(for: entry.action))
    }

    private var title: some View {
        Label("手机轨迹", systemImage: "location.circle")
            .font(.subheadline.weight(.semibold))
            .foregroundStyle(.secondary)
    }

    private var status: some View {
        VStack(alignment: .leading, spacing: 2) {
            if let startedAt = entry.snapshot.startedAt {
                Text(startedAt, style: .timer)
                    .font(.title2.weight(.semibold).monospacedDigit())
                    .lineLimit(1)
                    .minimumScaleFactor(0.72)
                Text("正在记录")
                    .font(.caption)
                    .foregroundStyle(.secondary)
            } else {
                Text("未在记录")
                    .font(.headline)
                    .lineLimit(1)
                Text("手动记录 · 点按打开 App")
                    .font(.caption2)
                    .foregroundStyle(.secondary)
                    .lineLimit(1)
                    .minimumScaleFactor(0.8)
            }
        }
    }

    private var action: some View {
        Label(actionTitle, systemImage: actionIcon)
            .font(.caption.weight(.semibold))
            .lineLimit(1)
            .minimumScaleFactor(0.8)
            .padding(.horizontal, 10)
            .padding(.vertical, 6)
            .foregroundStyle(recording ? Color.red : Color.accentColor)
            .background((recording ? Color.red : Color.accentColor).opacity(0.13), in: Capsule())
    }

    private var actionTitle: String {
        switch entry.action {
        case .start: "开始记录"
        case .stop: "结束并保存"
        case .open: "打开记录"
        }
    }

    private var actionIcon: String {
        switch entry.action {
        case .start: "record.circle"
        case .stop: "stop.circle"
        case .open: "arrow.up.right"
        }
    }
}

private struct TripTrackWidget: Widget {
    var body: some WidgetConfiguration {
        StaticConfiguration(kind: SharedStore.tripWidgetKind, provider: TripWidgetProvider()) { TripWidgetView(entry: $0) }
            .configurationDisplayName("手机轨迹")
            .description("点按打开 1027EADO，手动开始记录或结束并保存。")
            .supportedFamilies([.systemSmall, .systemMedium])
    }
}

private struct DrivingWidgetEntry: TimelineEntry {
    let date: Date
    let snapshot: DrivingWidgetSnapshot?
    var isExample = false
    var demo: DrivingWidgetDemoSession?
    var demoStep: TripIslandPreviewSequence.Step?

    init(date: Date, snapshot: DrivingWidgetSnapshot?, isExample: Bool = false,
         demo: DrivingWidgetDemoSession? = nil, demoStep: TripIslandPreviewSequence.Step? = nil) {
        self.date = date
        // Older builds wrote vehicle speeds into the same cache. Reject them at
        // the entry boundary so readings, phases, and lane motion cannot leak.
        self.snapshot = snapshot.flatMap {
            switch $0.source {
            case .phoneSpeed, .phoneTrack: $0
            case .vehicle: nil
            }
        }
        self.isExample = isExample
        self.demo = demo
        self.demoStep = demoStep
    }

    var hasValidTimestamp: Bool {
        guard let snapshot else { return false }
        return snapshot.observedAt <= date.addingTimeInterval(5) && snapshot.freshUntil >= snapshot.observedAt
    }

    var isFresh: Bool {
        guard let snapshot, hasValidTimestamp else { return false }
        return snapshot.freshUntil > snapshot.observedAt && date < snapshot.freshUntil
    }

    var recordedSpeed: Int? {
        guard hasValidTimestamp, let speed = snapshot?.speedKmh, (0...240).contains(speed) else { return nil }
        return speed
    }

    var isLastReading: Bool { demoStep == nil && !isFresh && recordedSpeed != nil }
    var isPreparingDemo: Bool { demoStep?.offset == 0 && demoStep?.speedKmh == 0 }

    var phase: DrivingWidgetSnapshot.Phase? {
        if let demoStep {
            if isPreparingDemo { return .awaiting }
            switch demoStep.lighting {
            case .accelerating: return .accelerating
            case .braking: return .braking
            case nil: return demoStep.speedKmh > 0 ? .driving : .lowSpeed
            }
        }
        guard isFresh, let snapshot else { return nil }
        guard let recordedSpeed else { return .awaiting }
        if snapshot.phase == .accelerating || snapshot.phase == .braking {
            if let hintUntil = snapshot.hintUntil, date < hintUntil { return snapshot.phase }
            return recordedSpeed >= 4 ? .driving : .lowSpeed
        }
        // A valid 0 is stationary, even if an older producer labeled it moving.
        if recordedSpeed == 0 { return .lowSpeed }
        return snapshot.phase
    }

    var speed: Int? { demoStep?.speedKmh ?? recordedSpeed }
    var isPhoneTrack: Bool { demoStep == nil && snapshot?.source == .phoneTrack }

    var url: URL? {
        let path = demo != nil ? "driving/preview" : (isPhoneTrack ? "phone-track/open" : "driving/phone")
        return URL(string: "suisuichangan://\(path)")
    }
}

private struct DrivingWidgetProvider: TimelineProvider {
    func placeholder(in context: Context) -> DrivingWidgetEntry { example() }

    func getSnapshot(in context: Context, completion: @escaping (DrivingWidgetEntry) -> Void) {
        let now = Date.now
        completion(context.isPreview ? example() : entries(now: now)[0])
    }

    func getTimeline(in context: Context, completion: @escaping (Timeline<DrivingWidgetEntry>) -> Void) {
        completion(Timeline(entries: entries(now: .now), policy: .never))
    }

    private func entries(now: Date) -> [DrivingWidgetEntry] {
        let snapshot = SharedStore.loadPhoneDrivingWidgetSnapshot()
        func genuineEntries(startingAt date: Date) -> [DrivingWidgetEntry] {
            let entry = DrivingWidgetEntry(date: date, snapshot: snapshot)
            guard let snapshot = entry.snapshot, entry.isFresh else { return [entry] }
            var entries = [entry]
            if snapshot.phase == .accelerating || snapshot.phase == .braking,
               let hintUntil = snapshot.hintUntil, date < hintUntil, hintUntil < snapshot.freshUntil {
                entries.append(DrivingWidgetEntry(date: hintUntil, snapshot: snapshot))
            }
            entries.append(DrivingWidgetEntry(date: snapshot.freshUntil, snapshot: snapshot))
            return entries
        }

        // The user explicitly selected a local demo. It takes over the display
        // only for its bounded duration; the real snapshot is never replaced.
        guard let demo = SharedStore.loadDrivingWidgetDemoSession(),
              demo.isActive(at: now) else { return genuineEntries(startingAt: now) }

        if let heldPhase = demo.heldPhase {
            let held = DrivingWidgetEntry(date: now, snapshot: nil, demo: demo, demoStep: heldPhase.step)
            return [held] + genuineEntries(startingAt: demo.expiresAt)
        }

        let phases = TripIslandPreviewSequence.steps + [
            .init(offset: TripIslandPreviewSequence.duration, speedKmh: 0, lighting: nil)
        ]
        let elapsed = now.timeIntervalSince(demo.startedAt)
        guard let step = phases.last(where: { $0.offset <= elapsed }) else { return genuineEntries(startingAt: now) }
        var result = [DrivingWidgetEntry(date: now, snapshot: nil, demo: demo, demoStep: step)]
        for phase in phases {
            let time = demo.startedAt.addingTimeInterval(phase.offset)
            guard now < time, time < demo.expiresAt else { continue }
            result.append(DrivingWidgetEntry(date: time, snapshot: nil, demo: demo, demoStep: phase))
        }
        result.append(contentsOf: genuineEntries(startingAt: demo.expiresAt))
        return result
    }

    private func example() -> DrivingWidgetEntry {
        return DrivingWidgetEntry(
            date: .now,
            snapshot: nil,
            isExample: true,
            demoStep: .init(offset: 5, speedKmh: 36, lighting: .accelerating)
        )
    }
}

private struct DrivingWidgetView: View {
    let entry: DrivingWidgetEntry
    @Environment(\.widgetFamily) private var family
    @Environment(\.widgetRenderingMode) private var renderingMode
    @Environment(\.dynamicTypeSize) private var textSize
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.isLuminanceReduced) private var isLuminanceReduced

    private var isWide: Bool { family == .systemMedium }
    private var usesSystemInk: Bool { renderingMode != .fullColor }
    private var primaryInk: Color { usesSystemInk ? .primary : .white }
    private var secondaryInk: Color { usesSystemInk ? .secondary : .white.opacity(0.68) }
    private var source: String {
        if entry.isExample { return "示例" }
        if entry.demoStep != nil { return "模拟" }
        return entry.isPhoneTrack ? "手机轨迹" : "手机 GPS"
    }

    // These are display bands, not speed limits. An old measurement keeps its
    // number and timestamp, but cannot claim a current driving state.
    private enum SpeedBand: Equatable {
        case waiting, stale, ready, accelerating, braking
        case measured(DrivingSpeedBand)

        init(entry: DrivingWidgetEntry) {
            if entry.isLastReading { self = .stale; return }
            if entry.isPreparingDemo { self = .ready; return }
            if let speed = entry.speed, speed > 0, entry.phase == .braking {
                self = .braking
                return
            }
            if let speed = entry.speed, speed > 0, entry.phase == .accelerating {
                self = .accelerating
                return
            }
            if let band = DrivingSpeedBand(kilometersPerHour: entry.speed) {
                self = .measured(band)
            } else {
                self = .waiting
            }
        }

        var title: String {
            switch self {
            case .waiting: "等待定位"
            case .stale: "上次读数"
            case .ready: "准备起步"
            case .accelerating: "加速"
            case .braking: "刹车减速"
            case .measured(let band): band.label
            }
        }

        var accent: Color? {
            switch self {
            case .measured(.low): Color(red: 0.59, green: 0.89, blue: 0.81)
            case .measured(.cruise): Color(red: 0.52, green: 0.83, blue: 1)
            case .measured(.higher): Color(red: 0.83, green: 0.77, blue: 1)
            case .accelerating: Color(red: 0.53, green: 0.89, blue: 1)
            case .braking: Color(red: 1, green: 0.68, blue: 0.51)
            default: nil
            }
        }

        var icon: String {
            switch self {
            case .waiting: "location"
            case .stale: "clock"
            case .ready: "play.circle"
            case .measured(.stationary): "stop.circle.fill"
            case .measured(.low): "tortoise.fill"
            case .measured(.cruise): "arrow.right.circle.fill"
            case .measured(.higher): "hare.fill"
            case .accelerating: "bolt.fill"
            case .braking: "arrow.down.circle.fill"
            }
        }

        var cardTint: Color {
            switch self {
            case .measured(.higher): Color(red: 0.18, green: 0.13, blue: 0.30)
            case .accelerating: Color(red: 0.07, green: 0.22, blue: 0.30)
            case .braking: Color(red: 0.25, green: 0.13, blue: 0.13)
            default: Color(red: 0.10, green: 0.16, blue: 0.25)
            }
        }
    }

    private var band: SpeedBand { SpeedBand(entry: entry) }

    private var bandInk: Color {
        usesSystemInk ? primaryInk : (band.accent ?? (entry.isLastReading ? secondaryInk : primaryInk))
    }

    var body: some View {
        Group {
            if isWide && !textSize.isAccessibilitySize {
                VStack(alignment: .leading, spacing: 8) {
                    header(showsSource: true)
                    Spacer(minLength: 0)
                    HStack(alignment: .firstTextBaseline, spacing: 12) {
                        speedReadout
                        Spacer(minLength: 2)
                        VStack(alignment: .trailing, spacing: 7) {
                            stateReadout
                            sampleLine()
                        }
                    }
                    Spacer(minLength: 0)
                }
            } else {
                VStack(alignment: .leading, spacing: 5) {
                    header(showsSource: false)
                    Spacer(minLength: 0)
                    speedReadout
                    stateReadout
                    sampleLine(includesSource: true)
                }
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .leading)
        .foregroundStyle(primaryInk)
        .containerBackground(for: .widget) {
            if usesSystemInk {
                Color.clear
            } else {
                LinearGradient(colors: [band.cardTint,
                                        Color(red: 0.055, green: 0.075, blue: 0.12)],
                               startPoint: .topLeading, endPoint: .bottomTrailing)
            }
        }
        .widgetURL(entry.url)
    }

    private func header(showsSource: Bool) -> some View {
        HStack(spacing: 6) {
            Label("驾驶动态", systemImage: "speedometer")
                .font(.caption.weight(.semibold))
                .accessibilityAddTraits(.isHeader)
            if showsSource {
                Spacer(minLength: 0)
                Text(source)
                    .font(.caption.weight(.medium))
                    .foregroundStyle(secondaryInk)
            }
        }
        .lineLimit(1)
        .minimumScaleFactor(0.77)
        .contentTransition(.identity)
    }

    private var speedReadout: some View {
        let displayedSpeed = entry.speed
        let shouldAnimate = displayedSpeed != nil && !entry.isLastReading && !reduceMotion && !isLuminanceReduced
        let font: Font = textSize.isAccessibilitySize
            ? .system(.title2, design: .rounded, weight: .bold)
            : .system(size: isWide ? 53 : 43, weight: .bold, design: .rounded)
        return HStack(alignment: .firstTextBaseline, spacing: 4) {
            Text(displayedSpeed?.formatted(.number.grouping(.never)) ?? "—")
                .font(font.monospacedDigit())
                .foregroundStyle(bandInk)
                .contentTransition(shouldAnimate ? .numericText(value: Double(displayedSpeed ?? 0)) : .identity)
                .animation(shouldAnimate ? .easeOut(duration: 0.29) : nil, value: displayedSpeed)
            Text("km/h")
                .font(.caption.weight(.medium))
                .foregroundStyle(secondaryInk)
        }
        .lineLimit(1)
        .minimumScaleFactor(0.65)
        .layoutPriority(1)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(entry.isLastReading ? "上次车速" : "车速")
        .accessibilityValue(displayedSpeed.map { "\($0) 公里每小时" } ?? "暂无读数")
        .privacySensitive()
    }

    private var stateReadout: some View {
        let animate = !reduceMotion && !isLuminanceReduced
        return HStack(spacing: 5) {
            Image(systemName: band.icon)
                .font(.system(size: 12, weight: .semibold))
                .frame(width: 16, height: 14)
                .contentTransition(animate ? .symbolEffect(.replace) : .identity)
                .accessibilityHidden(true)
            Text(band.title)
                .font(.caption.weight(.semibold))
                .lineLimit(1)
                .minimumScaleFactor(0.76)
                .contentTransition(animate ? .opacity : .identity)
        }
        .foregroundStyle(bandInk)
        .padding(.horizontal, 8)
        .padding(.vertical, 4)
        .background(bandInk.opacity(band.accent == nil ? (usesSystemInk ? 0.10 : 0.14) : 0.20),
                    in: Capsule())
        .animation(animate ? .easeOut(duration: 0.29) : nil, value: band)
        .privacySensitive()
    }

    private func sampleLine(includesSource: Bool = false) -> some View {
        HStack(spacing: 4) {
            if includesSource {
                Text(source)
            }
            if let snapshot = entry.snapshot, entry.recordedSpeed != nil {
                Text(includesSource ? "·" : "采样")
                    .accessibilityHidden(includesSource)
                if Calendar.current.isDate(snapshot.observedAt, inSameDayAs: entry.date) {
                    Text(snapshot.observedAt, style: .time)
                } else {
                    Text(snapshot.observedAt, format: .dateTime.month(.twoDigits).day(.twoDigits).hour().minute())
                }
            } else if !includesSource && entry.demoStep == nil {
                Text("点按打开测速")
            }
        }
        .font(.caption2.weight(.medium).monospacedDigit())
        .foregroundStyle(secondaryInk)
        .lineLimit(1)
        .minimumScaleFactor(0.72)
        .contentTransition(.identity)
        .accessibilityElement(children: .combine)
        .privacySensitive()
    }
}

private struct DrivingDynamicsWidget: Widget {
    var body: some WidgetConfiguration {
        StaticConfiguration(kind: SharedStore.drivingWidgetKind, provider: DrivingWidgetProvider()) {
            DrivingWidgetView(entry: $0)
        }
        .configurationDisplayName("车辆动态")
        .description("驾驶数字仪表：查看手机定位估算的车速、状态和采样时间，不唤醒车辆。")
        .supportedFamilies([.systemSmall, .systemMedium])
    }
}

@main
struct SuisuiChanganWidgetBundle: WidgetBundle {
    var body: some Widget {
        SuisuiChanganWidget()
        TripTrackWidget()
        DrivingDynamicsWidget()
        TripIslandWidget()
    }
}
