import Foundation

#if os(iOS)
import ActivityKit
#endif

/// Cosmetic bands for valid phone readings, never speed limits or ignition evidence.
enum DrivingSpeedBand: Equatable {
    case stationary, low, cruise, higher

    init?(kilometersPerHour: Int?) {
        guard let kilometersPerHour, (0...240).contains(kilometersPerHour) else { return nil }
        switch kilometersPerHour {
        case 0: self = .stationary
        case 1..<20: self = .low
        case 20..<60: self = .cruise
        default: self = .higher
        }
    }

    var label: String {
        switch self {
        case .stationary: "静止"
        case .low: "低速"
        case .cruise: "行驶"
        case .higher: "高速行驶"
        }
    }
}

struct TripIslandAttributes: Codable, Equatable {
    enum Source: String, Codable, Hashable {
        case phoneTrack, vehicleStatus, preview, phoneDashboard
    }

    struct ContentState: Codable, Hashable {
        enum Motion: String, Codable, Hashable {
            case waiting, moving, slow
        }

        enum Lighting: String, Codable, Hashable {
            case accelerating, braking
        }

        let motion: Motion
        let speedKmh: Int?
        let distanceMeters: Int?
        let lighting: Lighting?
        // Source-provided observation time, not the time the request completed.
        let sampledAt: Date?
        // Stops the display timer without labelling the car as switched off.
        let elapsedStoppedAt: Date?

        init(motion: Motion, speedKmh: Int?, distanceMeters: Int?, lighting: Lighting? = nil,
             sampledAt: Date? = nil, elapsedStoppedAt: Date? = nil) {
            self.motion = motion
            self.speedKmh = speedKmh
            self.distanceMeters = distanceMeters
            self.lighting = lighting
            self.sampledAt = sampledAt
            self.elapsedStoppedAt = elapsedStoppedAt
        }
    }

    let source: Source
    let startedAt: Date
}

#if os(iOS)
extension TripIslandAttributes: ActivityAttributes {}
#endif

/// Publish changed dashboard values about once a second, with a slower
/// heartbeat at a steady speed. Only a new GPS sample can extend freshness;
/// ActivityKit still controls when the system renders each publication.
enum PhoneDashboardActivityPolicy {
    struct Publication: Equatable {
        let state: TripIslandAttributes.ContentState
        let staleDate: Date
        let publishedAt: Date
    }

    static func publication(speedKmh: Double, observedAt: Date,
                            lighting: TripIslandAttributes.ContentState.Lighting?,
                            now: Date, previous: Publication?) -> Publication? {
        guard speedKmh.isFinite, (0...240).contains(speedKmh),
              (-1..<5).contains(now.timeIntervalSince(observedAt)) else { return nil }

        let speed = speedKmh == 0 ? 0 : max(1, Int(speedKmh.rounded()))
        let motion: TripIslandAttributes.ContentState.Motion = speedKmh >= 4 ? .moving : .slow
        if let previous {
            guard let previousObservation = previous.state.sampledAt, observedAt > previousObservation else { return nil }
            let interval = now.timeIntervalSince(previous.publishedAt)
            let previousSpeed = previous.state.speedKmh ?? 0
            let changed = speed != previousSpeed || motion != previous.state.motion
                || lighting != previous.state.lighting
            // GPS callbacks nominally arrive each second, with delivery jitter.
            // An exact 1.0-second gate would drop alternate 0.98-second fixes.
            let minimumInterval: TimeInterval = changed ? 0.8 : 5
            guard interval >= minimumInterval else { return nil }
        }

        let state = TripIslandAttributes.ContentState(motion: motion, speedKmh: speed, distanceMeters: nil,
                                                     lighting: lighting, sampledAt: observedAt)
        return Publication(state: state, staleDate: observedAt.addingTimeInterval(10), publishedAt: now)
    }
}

/// Synthetic values for the on-device demo, independent of vehicle and phone telemetry.
enum TripIslandPreviewSequence {
    struct Step: Equatable {
        let offset: TimeInterval
        let speedKmh: Int
        let lighting: TripIslandAttributes.ContentState.Lighting?
    }

    static let steps: [Step] = [
        .init(offset: 0, speedKmh: 0, lighting: nil),
        .init(offset: 8, speedKmh: 12, lighting: nil),
        .init(offset: 12, speedKmh: 36, lighting: .accelerating),
        .init(offset: 15, speedKmh: 82, lighting: nil),
        .init(offset: 17, speedKmh: 82, lighting: nil),
        .init(offset: 20, speedKmh: 28, lighting: .braking),
        .init(offset: 25, speedKmh: 0, lighting: .braking)
    ]
    static let duration: TimeInterval = 27
    /// Allow the user time to switch between app, island, and Lock Screen
    /// without restarting the simulation or connecting to a vehicle.
    static let parkedInspectionDuration: TimeInterval = 60
    static var totalActivityDuration: TimeInterval { duration + parkedInspectionDuration }

    static func instrumentState(for step: Step, startedAt: Date) -> TripIslandAttributes.ContentState {
        let observedAt = startedAt.addingTimeInterval(step.offset)
        let awaitingStart = step.offset == 0 && step.speedKmh == 0
        return .init(motion: awaitingStart ? .waiting : (step.speedKmh >= 4 ? .moving : .slow), speedKmh: step.speedKmh,
                     distanceMeters: nil, lighting: step.lighting, sampledAt: observedAt,
                     elapsedStoppedAt: step.speedKmh == 0 && !awaitingStart ? observedAt : nil)
    }

    static func parkedInstrumentState(startedAt: Date) -> TripIslandAttributes.ContentState {
        // Holding the parked activity is not a new speed report. The zero
        // at launch is waiting to depart, not the end of the demo.
        let stoppedAt = steps.last(where: { $0.offset > 0 && $0.speedKmh == 0 })
            .map { startedAt.addingTimeInterval($0.offset) }
        return .init(motion: .slow, speedKmh: 0, distanceMeters: nil, sampledAt: stoppedAt,
                     elapsedStoppedAt: stoppedAt)
    }
}

/// Visual hints from two speed samples, never evidence of pedal or vehicle lamp state.
struct TripIslandLightingTracker {
    private struct Sample {
        let time: Date
        let speed: Int
        let lighting: TripIslandAttributes.ContentState.Lighting?
    }

    private var trip: TripIslandAttributes?
    private var previous: Sample?

    mutating func lighting(for trip: TripIslandAttributes, speedKmh: Int?, sampledAt: Date?, now: Date)
        -> TripIslandAttributes.ContentState.Lighting? {
        if self.trip != trip {
            self.trip = trip
            previous = nil
        }
        guard let speedKmh, (0...240).contains(speedKmh), let sampledAt,
              (-5...30).contains(now.timeIntervalSince(sampledAt)) else {
            previous = nil
            return nil
        }

        var cue: TripIslandAttributes.ContentState.Lighting?
        if let previous {
            let interval = sampledAt.timeIntervalSince(previous.time)
            // Rendering the same sample again should not change the cue.
            if interval == 0 { return speedKmh == previous.speed ? previous.lighting : nil }
            guard interval > 0 else { return nil }
            if interval <= 30 {
                let change = speedKmh - previous.speed
                if change >= 4 { cue = .accelerating }
                if change <= -4 { cue = .braking }
            }
        }
        previous = Sample(time: sampledAt, speed: speedKmh, lighting: cue)
        return cue
    }
}

/// Only use an actual recent terminal sample; a new network fetch timestamp
/// does not make an old vehicle sample fresh.
enum TripIslandMotionPolicy {
    static let phoneFreshness: TimeInterval = 45
    static let vehicleFreshness: TimeInterval = 90
    static let vehicleStaleGrace: TimeInterval = 30
    static let vehicleParkedHold: TimeInterval = 15

    static func phoneSpeed(_ speedKmh: Int?, sampledAt: Date?, now: Date) -> Int? {
        guard let sampledAt, (-5..<phoneFreshness).contains(now.timeIntervalSince(sampledAt)),
              let speedKmh, (0...240).contains(speedKmh) else { return nil }
        return speedKmh
    }

    static func vehicleSpeed(_ speedKmh: Double, sampledAt: Date?, reportedOnline: Bool?, now: Date) -> Int? {
        guard reportedOnline != false,
              let sampledAt, (-5..<vehicleFreshness).contains(now.timeIntervalSince(sampledAt)),
              speedKmh.isFinite, (4...240).contains(speedKmh) else { return nil }
        return Int(speedKmh.rounded())
    }

    static func vehicleActivityExpiry(staleDate: Date, parked: Bool) -> Date {
        staleDate.addingTimeInterval(parked ? 0 : vehicleStaleGrace)
    }

    /// Call only after checking the current account/vehicle and matching
    /// previously moving activity. An absent measurement is never a stop.
    static func confirmsVehicleStop(speedKmh: Double?, sampledAt: Date, previousMovingAt: Date, now: Date) -> Bool {
        speedKmh == 0 && sampledAt > previousMovingAt &&
            (-5..<vehicleParkedHold).contains(now.timeIntervalSince(sampledAt)) &&
            (-5..<vehicleFreshness).contains(now.timeIntervalSince(previousMovingAt))
    }
}

/// In-memory presentation of explicitly reported, scoped vehicle speeds.
/// No simulator values, inferred engine state, or request timestamps enter this feed.
struct VehicleDriveReading: Equatable {
    let speedKmh: Double
    let observedAt: Date
    let lightHint: TripIslandAttributes.ContentState.Lighting?
    let hintExpiresAt: Date

    var expiresAt: Date { observedAt.addingTimeInterval(TripIslandMotionPolicy.vehicleFreshness) }
    func isFresh(at now: Date) -> Bool { now < expiresAt && observedAt.timeIntervalSince(now) <= 5 }
}

struct VehicleDriveFeed {
    private var scope: String?
    private(set) var reading: VehicleDriveReading?

    func reading(for scope: String) -> VehicleDriveReading? { self.scope == scope ? reading : nil }

    mutating func observe(scope: String?, speedKmh: Double?, sampledAt: Date?, reportedOnline: Bool?, now: Date) {
        if self.scope != scope { self = VehicleDriveFeed(); self.scope = scope }
        guard scope != nil, reportedOnline != false else { reading = nil; return }
        guard let speedKmh, speedKmh.isFinite, (0...240).contains(speedKmh),
              let sampledAt, (-5..<TripIslandMotionPolicy.vehicleFreshness).contains(now.timeIntervalSince(sampledAt)) else { return }
        var hint: TripIslandAttributes.ContentState.Lighting?
        if let previous = reading {
            let gap = sampledAt.timeIntervalSince(previous.observedAt)
            guard gap > 0 else { return }
            if gap <= 30, now.timeIntervalSince(sampledAt) <= 30 {
                let delta = speedKmh - previous.speedKmh
                if delta >= 4 { hint = .accelerating }
                else if delta <= -4 { hint = .braking }
            }
        }
        reading = VehicleDriveReading(speedKmh: speedKmh, observedAt: sampledAt, lightHint: hint,
                                      hintExpiresAt: now.addingTimeInterval(4))
    }
}
