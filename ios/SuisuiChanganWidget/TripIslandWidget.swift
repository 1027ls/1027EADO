import ActivityKit
import SwiftUI
import WidgetKit

struct TripIslandWidget: Widget {
    var body: some WidgetConfiguration {
        ActivityConfiguration(for: TripIslandAttributes.self) { context in
            let display = DrivingActivityDisplay(context: context)
            DrivingActivityLockScreen(display: display)
                .activityBackgroundTint(display.status.background)
                .activitySystemActionForegroundColor(.white)
                .widgetURL(display.url)
        } dynamicIsland: { context in
            let display = DrivingActivityDisplay(context: context)
            return DynamicIsland {
                DynamicIslandExpandedRegion(.leading) {
                    Label("驾驶仪表", systemImage: "speedometer")
                        .font(.caption.weight(.semibold))
                        .lineLimit(1)
                }
                DynamicIslandExpandedRegion(.trailing) {
                    Text(display.sourceLabel)
                        .font(.caption2.weight(.medium))
                        .foregroundStyle(.white.opacity(0.76))
                        .lineLimit(1)
                }
                DynamicIslandExpandedRegion(.bottom) {
                    DrivingActivityMetrics(display: display, prominent: false)
                        .padding(.top, 4)
                        .padding(.horizontal, 5)
                }
            } compactLeading: {
                DrivingActivityGlyph(status: display.status, showsShortLabel: true)
            } compactTrailing: {
                DrivingActivitySpeedValue(speed: display.speed, style: .compact, status: display.status)
                    .frame(maxWidth: 29)
                    .accessibilityLabel(display.speedLabel)
                    .privacySensitive()
            } minimal: {
                DrivingActivityGlyph(status: display.status, showsShortLabel: false)
            }
            .widgetURL(display.url)
        }
    }
}

private struct DrivingActivityLockScreen: View {
    let display: DrivingActivityDisplay

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            ViewThatFits(in: .horizontal) {
                HStack(spacing: 8) {
                    title
                    Spacer(minLength: 4)
                    source
                }
                VStack(alignment: .leading, spacing: 2) {
                    title
                    source
                }
            }
            DrivingActivityMetrics(display: display, prominent: true)
        }
        .foregroundStyle(.white)
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(.horizontal, 17)
        .padding(.vertical, 11)
    }

    private var title: some View {
        Label("驾驶仪表", systemImage: "speedometer")
            .font(.footnote.weight(.semibold))
            .fixedSize(horizontal: true, vertical: false)
            .accessibilityAddTraits(.isHeader)
    }

    private var source: some View {
        Text(display.sourceLabel)
            .font(.caption2.weight(.semibold))
            .fixedSize(horizontal: true, vertical: false)
            .foregroundStyle(.white.opacity(0.76))
    }
}

private struct DrivingActivityMetrics: View {
    let display: DrivingActivityDisplay
    let prominent: Bool
    @Environment(\.isLuminanceReduced) private var isDimmed
    @Environment(\.dynamicTypeSize) private var textSize
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        Group {
            if textSize.isAccessibilitySize {
                stacked
            } else {
                ViewThatFits(in: .horizontal) {
                    HStack(alignment: .center, spacing: 12) {
                        speedReadout.fixedSize(horizontal: true, vertical: false)
                        Spacer(minLength: 3)
                        statusReadout(alignment: .trailing)
                            .fixedSize(horizontal: true, vertical: false)
                    }
                    stacked
                }
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .foregroundStyle(.white)
    }

    private var stacked: some View {
        VStack(alignment: .leading, spacing: 5) {
            speedReadout
            statusReadout(alignment: .leading)
        }
    }

    private var speedReadout: some View {
        HStack(alignment: .firstTextBaseline, spacing: 5) {
            DrivingActivitySpeedValue(speed: display.speed, style: prominent ? .lockScreen : .expanded,
                                      status: display.status)
            Text("km/h")
                .font(.caption.weight(.medium))
                .foregroundStyle(.white.opacity(0.79))
        }
        .lineLimit(1)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("速度")
        .accessibilityValue(display.speedLabel)
        .privacySensitive()
    }

    private func statusReadout(alignment: HorizontalAlignment) -> some View {
        VStack(alignment: alignment, spacing: 4) {
            HStack(spacing: 5) {
                DrivingActivityStatusIcon(status: display.status)
                Text(display.status.label)
                    .contentTransition(isDimmed || reduceMotion ? .identity : .opacity)
                    .animation(isDimmed || reduceMotion ? nil : .easeOut(duration: 0.24), value: display.status)
            }
                .font(.subheadline.weight(.semibold))
                .foregroundStyle(display.status.foreground(dimmed: isDimmed))
                .padding(.horizontal, 9)
                .padding(.vertical, 4)
                .background(display.status.foreground(dimmed: isDimmed).opacity(isDimmed ? 0.11 : 0.15),
                            in: Capsule())
                .accessibilityElement(children: .ignore)
                .accessibilityLabel(display.status.label)
            if let sampledAt = display.sampledAt {
                HStack(spacing: 4) {
                    Text(display.isStale ? "上次采样" : "采样")
                    Text(sampledAt, format: .dateTime.hour().minute().second())
                        .monospacedDigit()
                }
                .font(.caption2.weight(.medium))
                .foregroundStyle(.white.opacity(0.74))
                .contentTransition(.identity)
                .animation(nil, value: sampledAt)
                .accessibilityElement(children: .combine)
            }
        }
        .privacySensitive()
    }
}

private struct DrivingActivitySpeedValue: View {
    enum Style { case lockScreen, expanded, compact }

    let speed: Int?
    let style: Style
    let status: DrivingActivityDisplay.Status
    @Environment(\.isLuminanceReduced) private var isDimmed
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.dynamicTypeSize) private var textSize

    var body: some View {
        let animated = speed != nil && !isDimmed && !reduceMotion
        Text(speed?.formatted(.number.grouping(.never)) ?? "—")
            .font(font.monospacedDigit())
            .lineLimit(1)
            .minimumScaleFactor(0.65)
            .foregroundStyle(status.foreground(dimmed: isDimmed))
            .contentTransition(animated ? .numericText(value: Double(speed ?? 0)) : .identity)
            .animation(animated ? .easeOut(duration: 0.29) : nil, value: speed)
    }

    private var font: Font {
        switch style {
        case .lockScreen:
            textSize.isAccessibilitySize ? .system(.title, design: .monospaced, weight: .bold) :
                .system(size: 56, weight: .bold, design: .monospaced)
        case .expanded: .system(size: 35, weight: .bold, design: .monospaced)
        case .compact: .system(size: 14, weight: .semibold, design: .rounded)
        }
    }
}

private struct DrivingActivityStatusIcon: View {
    let status: DrivingActivityDisplay.Status
    @Environment(\.isLuminanceReduced) private var isDimmed
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        let animate = !isDimmed && !reduceMotion
        Image(systemName: status.symbol)
            .contentTransition(animate ? .symbolEffect(.replace) : .identity)
            .animation(animate ? .easeOut(duration: 0.28) : nil, value: status)
            .accessibilityHidden(true)
    }
}

private struct DrivingActivityGlyph: View {
    let status: DrivingActivityDisplay.Status
    let showsShortLabel: Bool
    @Environment(\.isLuminanceReduced) private var isDimmed
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        let animate = !isDimmed && !reduceMotion
        HStack(spacing: 2) {
            DrivingActivityStatusIcon(status: status)
                .font(.system(size: showsShortLabel ? 12 : 15, weight: .semibold))
            if showsShortLabel {
                Text(status.shortLabel)
                    .font(.system(size: 10, weight: .semibold))
                    .lineLimit(1)
                    .contentTransition(animate ? .opacity : .identity)
            }
        }
        .foregroundStyle(status.foreground(dimmed: isDimmed))
        .frame(width: showsShortLabel ? 27 : 24, height: 24)
        .animation(animate ? .easeOut(duration: 0.28) : nil, value: status)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(status.label)
        .privacySensitive()
    }
}

private struct DrivingActivityDisplay {
    enum Status: Equatable {
        case ended, stale, waiting, measured(DrivingSpeedBand), accelerating, braking, demoReady, demoParked

        var label: String {
            switch self {
            case .ended: "已结束"
            case .stale: "更新暂停"
            case .waiting: "等待定位"
            case .measured(.low): "低速行驶"
            case .measured(let band): band.label
            case .accelerating: "加速"
            case .braking: "刹车减速"
            case .demoReady: "准备起步"
            case .demoParked: "已停稳"
            }
        }

        var shortLabel: String {
            switch self {
            case .measured(.low): "低"
            case .measured(.cruise): "行"
            case .measured(.higher): "高"
            case .accelerating: "加"
            case .braking: "刹"
            case .measured(.stationary), .demoParked: "停"
            case .ended, .stale, .waiting, .demoReady: ""
            }
        }

        var symbol: String {
            switch self {
            case .ended: "checkmark.circle"
            case .stale: "pause.circle"
            case .waiting, .demoReady: "clock"
            case .measured(.low): "tortoise.fill"
            case .measured(.cruise): "arrow.right"
            case .measured(.higher): "hare.fill"
            case .accelerating: "bolt.fill"
            case .braking: "arrow.down.circle.fill"
            case .measured(.stationary), .demoParked: "stop.circle"
            }
        }

        func foreground(dimmed: Bool) -> Color {
            if dimmed { return .white.opacity(0.88) }
            return switch self {
            case .measured(.low): Color(red: 0.67, green: 0.91, blue: 0.81)
            case .measured(.cruise): Color(red: 0.65, green: 0.86, blue: 1)
            case .measured(.higher): Color(red: 0.83, green: 0.77, blue: 1)
            case .accelerating: Color(red: 0.54, green: 0.89, blue: 1)
            case .braking: Color(red: 1, green: 0.68, blue: 0.51)
            default: .white.opacity(0.91)
            }
        }

        var background: Color {
            switch self {
            case .measured(.higher): Color(red: 0.106, green: 0.073, blue: 0.179)
            case .braking: Color(red: 0.154, green: 0.083, blue: 0.077)
            default: Color(red: 0.045, green: 0.075, blue: 0.111)
            }
        }
    }

    let context: ActivityViewContext<TripIslandAttributes>

    var isPreview: Bool { context.attributes.source == .preview }
    var isStale: Bool { context.isStale }
    private var supportedSource: Bool { isPreview || context.attributes.source == .phoneDashboard }
    var sampledAt: Date? { supportedSource ? context.state.sampledAt : nil }

    var speed: Int? {
        guard !isStale, sampledAt != nil, let value = context.state.speedKmh,
              (0...240).contains(value) else { return nil }
        return value
    }

    var sourceLabel: String { isPreview ? "模拟" : "手机 GPS" }

    var status: Status {
        guard supportedSource else { return .ended }
        if context.state.elapsedStoppedAt != nil && context.state.speedKmh == nil { return .ended }
        if isStale { return .stale }
        guard let band = DrivingSpeedBand(kilometersPerHour: speed) else {
            return isPreview ? .demoReady : .waiting
        }
        if isPreview && context.state.motion == .waiting { return .demoReady }
        if band == .stationary && isPreview { return .demoParked }
        if band != .stationary && context.state.lighting == .braking { return .braking }
        if band != .stationary && context.state.lighting == .accelerating { return .accelerating }
        return .measured(band)
    }

    var speedLabel: String {
        if let speed { return "\(speed) 公里每小时" }
        return "暂无有效速度"
    }

    var url: URL? {
        URL(string: isPreview ? "suisuichangan://driving/activity-demo" : "suisuichangan://driving/phone")
    }
}

/// The C211 artwork and projected beam stay fixed; only brake intensity changes.
struct DrivingCarLightingMark: View {
    let width: CGFloat
    let height: CGFloat
    let largeAsset: Bool
    let braking: Bool
    @Environment(\.widgetRenderingMode) private var renderingMode
    private var frontTint: Color {
        renderingMode == .fullColor ? Color(red: 0.68, green: 0.89, blue: 1) : .primary
    }
    private var tailTint: Color {
        renderingMode == .fullColor ? Color(red: 1, green: 0.22, blue: 0.17) : .primary
    }

    var body: some View {
        baseArt
            .frame(width: width, height: height)
            .contentTransition(.identity)
            .transition(.identity)
            .background {
                projectedHeadlight
            }
            .overlay {
                ZStack {
                    lamp(front: true, active: true)
                    lamp(front: false, active: braking)
                }
            }
            .accessibilityHidden(true)
    }

    @ViewBuilder private var baseArt: some View {
        let image = Image(largeAsset ? "IslandVehicleC211Expanded" : "IslandVehicleC211")
            .renderingMode(.original)
            .resizable()
        if #available(iOS 18.0, *), renderingMode == .accented {
            image.widgetAccentedRenderingMode(.desaturated).scaledToFit()
        } else {
            image.scaledToFit()
        }
    }

    private var projectedHeadlight: some View {
        // The transparent stock art faces right. Its headlamp starts at 84%
        // of the image width; project beyond the bumper without moving the art.
        let length = width * 0.53
        let opening = height * 0.50
        return ZStack {
            DrivingHeadlightProjection().fill(
                LinearGradient(stops: [
                    .init(color: frontTint.opacity(0.72), location: 0),
                    .init(color: frontTint.opacity(0.56), location: 0.30),
                    .init(color: frontTint.opacity(0.32), location: 0.61),
                    .init(color: frontTint.opacity(0.12), location: 0.85),
                    .init(color: frontTint.opacity(0), location: 1)
                ], startPoint: .leading, endPoint: .trailing)
            )
            .frame(width: length, height: opening)
            DrivingHeadlightProjection().fill(
                LinearGradient(stops: [
                    .init(color: frontTint.opacity(1), location: 0),
                    .init(color: frontTint.opacity(0.89), location: 0.28),
                    .init(color: frontTint.opacity(0.54), location: 0.61),
                    .init(color: frontTint.opacity(0.21), location: 0.85),
                    .init(color: frontTint.opacity(0), location: 1)
                ], startPoint: .leading, endPoint: .trailing)
            )
            .frame(width: length, height: opening * 0.37)
        }
        .offset(x: width * 0.34 + length / 2, y: height * 0.06)
        .widgetAccentable()
        .transition(.identity)
        .opacity(0.92)
    }

    private func lamp(front: Bool, active: Bool) -> some View {
        let tint = front ? frontTint : tailTint
        let lampWidth = width * (front ? 0.069 : 0.079)
        let lampHeight = height * (front ? 0.064 : 0.084)
        return ZStack {
            Ellipse()
                .fill(RadialGradient(colors: [tint.opacity(front ? 0.60 : 0.84), tint.opacity(0)],
                                     center: .center, startRadius: 0, endRadius: lampWidth))
                .frame(width: lampWidth * 2.2, height: lampHeight * 2.5)
                .opacity(active ? 1 : (front ? 0.58 : 0.27))
            Capsule().fill(tint).frame(width: lampWidth, height: lampHeight)
                .opacity(active ? 1 : (front ? 0.85 : 0.54))
        }
        .rotationEffect(.degrees(front ? 15 : -12))
        .offset(x: width * (front ? 0.34 : -0.45), y: height * (front ? 0.06 : -0.13))
        .widgetAccentable()
        .transition(.identity)
    }
}

/// Narrow at the lamp and wider at the light's far edge. Fades to transparent
/// via the fill, rather than introducing a hard outline on the wallpaper.
private struct DrivingHeadlightProjection: Shape {
    func path(in rect: CGRect) -> Path {
        Path { path in
            path.move(to: CGPoint(x: rect.minX, y: rect.minY + rect.height * 0.39))
            path.addQuadCurve(to: CGPoint(x: rect.maxX, y: rect.minY),
                              control: CGPoint(x: rect.midX, y: rect.minY + rect.height * 0.24))
            path.addLine(to: CGPoint(x: rect.maxX, y: rect.maxY))
            path.addQuadCurve(to: CGPoint(x: rect.minX, y: rect.minY + rect.height * 0.61),
                              control: CGPoint(x: rect.midX, y: rect.minY + rect.height * 0.86))
            path.closeSubpath()
        }
    }
}

/// One native transform moves a fixed-length repeating strip. The clipping
/// viewport, dash geometry, car, and lights never participate in the motion.
struct DrivingLaneFlow: View {
    private static let periodsPerBank = 32
    private static let apron = 4

    let width: CGFloat
    let height: CGFloat
    let color: Color
    let motion: DrivingWidgetLaneMotion
    @Environment(\.isLuminanceReduced) private var isDimmed
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        let period = width * 0.235
        let phase = displayedPhase
        let bank = Int((phase / Double(Self.periodsPerBank)).rounded(.down))
        let localPhase = CGFloat(phase - Double(bank * Self.periodsPerBank))
        let markCount = Self.periodsPerBank + 2 * Self.apron + 1
        let leading = width / 2 - (CGFloat(Self.apron) + 0.5 + localPhase) * period

        LaneStrip(count: markCount)
            .fill(color)
            .frame(width: CGFloat(markCount) * period, height: height)
            .offset(x: leading)
            .animation(animation, value: leading)
            // Each bank starts on an equivalent pattern boundary. Don't
            // animate the coordinate rebase back across the previous bank.
            .id(bank)
            .transition(.identity)
            .frame(width: width, height: height, alignment: .leading)
            .clipped()
    }

    private var displayedPhase: Double {
        let phase = motion.distance
        guard !isDimmed, !reduceMotion, phase.isFinite,
              phase >= 0, phase < Double(Int.max / 2) else { return 0 }
        return phase
    }

    private var animation: Animation? {
        guard !isDimmed && !reduceMotion else { return nil }
        switch motion.pacing {
        case .accelerating: return .timingCurve(0.52, 0, 0.79, 1, duration: 1.35)
        case .braking: return .timingCurve(0.17, 0, 0.41, 1, duration: 1.55)
        case .steady: return .linear(duration: 1.45)
        }
    }

    private struct LaneStrip: Shape {
        let count: Int

        func path(in rect: CGRect) -> Path {
            let period = rect.width / CGFloat(count)
            let dashWidth = 0.62 * period
            let corner = min(rect.height, dashWidth) / 2
            return Path { path in
                for tile in 0..<count {
                    let leading = rect.minX + (CGFloat(tile) + 0.5) * period - dashWidth / 2
                    let dash = CGRect(x: leading, y: rect.minY, width: dashWidth, height: rect.height)
                    path.addRoundedRect(in: dash, cornerSize: CGSize(width: corner, height: corner))
                }
            }
        }
    }
}

/// A stable strip longer than its viewport, so an update can interpolate its
/// offset without deleting/reinserting any dashes or exposing a seam.
struct DrivingLaneMarkers: View {
    let width: CGFloat
    let height: CGFloat
    let color: Color
    let phase: CGFloat
    @Environment(\.isLuminanceReduced) private var isDimmed
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        let markerWidth = width * 0.15
        let spacing = width * 0.085
        HStack(spacing: spacing) {
            ForEach(0..<8) { _ in
                Capsule().fill(color).frame(width: markerWidth, height: height)
            }
        }
        .fixedSize()
        .offset(x: isDimmed || reduceMotion ? 0 : -(markerWidth + spacing) * phase)
        .frame(width: width, height: height)
        .clipped()
        .animation(isDimmed || reduceMotion ? nil : .easeInOut(duration: 0.55), value: phase)
    }
}

enum DrivingRoadMotion {
    static func previewOffset(speedKmh: Int?, lighting: TripIslandAttributes.ContentState.Lighting?) -> TimeInterval? {
        guard let speedKmh else { return nil }
        let steps = TripIslandPreviewSequence.steps
        return steps.first { $0.speedKmh == speedKmh && $0.lighting == lighting }?.offset
    }

    static func phase(speedKmh: Int?, demoOffset: TimeInterval?) -> CGFloat {
        if let demoOffset {
            // All illustrative stages drift in the same direction and hold
            // the final position at the stop, irrespective of falling speed.
            let finish = TripIslandPreviewSequence.steps.last?.offset ?? TripIslandPreviewSequence.duration
            return CGFloat(min(1, max(0, demoOffset / max(1, finish)))) * 0.92
        }
        return 0.45 * min(1, max(0, CGFloat(speedKmh ?? 0) / 70))
    }
}
