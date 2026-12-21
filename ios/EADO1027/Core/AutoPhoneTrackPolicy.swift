import Foundation

/// Confirms sustained motion without retaining a stream of points outside a trip.
struct AutoPhoneMovementGate {
    private var previous: PhoneTrackPoint?
    private var departure: [PhoneTrackPoint] = []
    private var movingSamples = 0
    private var confirmed = false

    mutating func ingest(_ point: PhoneTrackPoint, speedMetersPerSecond: Double?) -> [PhoneTrackPoint]? {
        guard !confirmed, point.isUsable, point.horizontalAccuracy <= 35 else { return nil }
        guard let last = previous else {
            previous = point
            return nil
        }
        let elapsed = point.timestamp.timeIntervalSince(last.timestamp)
        guard elapsed > 0 else { return nil }
        let distance = last.distanceMeters(to: point)
        let uncertainty = last.horizontalAccuracy + point.horizontalAccuracy
        guard distance <= elapsed * 65 + uncertainty else {
            // An isolated position jump isn't motion and must not seed the next sample.
            departure.removeAll(keepingCapacity: true)
            movingSamples = 0
            return nil
        }
        previous = point
        let speed = AutoPhoneTrackPolicy.validSpeed(speedMetersPerSecond)
        let moving = elapsed <= 30 && (speed.map { $0 >= 3.2 }
            ?? (elapsed >= 4 && (distance - uncertainty) / elapsed >= 3.2))
        guard moving else {
            departure.removeAll(keepingCapacity: true)
            movingSamples = 0
            return nil
        }

        if departure.isEmpty || point.timestamp.timeIntervalSince(departure[0].timestamp) > 60 {
            departure = [last]
            movingSamples = 0
        }
        departure.append(point)
        movingSamples += 1
        guard let first = departure.first,
              movingSamples >= 3,
              point.timestamp.timeIntervalSince(first.timestamp) >= 10,
              first.distanceMeters(to: point) >= max(38, (first.horizontalAccuracy + point.horizontalAccuracy) * 1.5) else {
            return nil
        }
        confirmed = true
        return departure
    }
}

/// Stationary GPS is only evidence to ask about a completed trip, never evidence of ignition off.
struct AutoPhoneParkingGate {
    private(set) var stationarySince: Date?
    private var lastStationaryAt: Date?
    private var anchor: PhoneTrackPoint?
    private var latestTimestamp: Date?
    private var stationarySamples = 0
    private var lastHintAnchor: PhoneTrackPoint?
    private var departure = AutoPhoneMovementGate()
    private var resumedDriving = false
    private var hints = 0

    var stationaryDuration: TimeInterval {
        guard let stationarySince, let lastStationaryAt else { return 0 }
        return lastStationaryAt.timeIntervalSince(stationarySince)
    }

    var quietStationarySince: Date? {
        stationarySamples >= 4 && stationaryDuration >= 120 ? stationarySince : nil
    }

    var quietAnchor: PhoneTrackPoint? {
        quietStationarySince == nil ? nil : anchor
    }

    var quietObservedAt: Date? {
        quietStationarySince == nil ? nil : lastStationaryAt
    }

    mutating func ingest(_ point: PhoneTrackPoint, speedMetersPerSecond: Double?) -> Bool {
        guard point.isUsable, point.horizontalAccuracy <= 35,
              latestTimestamp.map({ $0 < point.timestamp }) ?? true else { return false }
        latestTimestamp = point.timestamp

        if let lastHintAnchor {
            if departure.ingest(point, speedMetersPerSecond: speedMetersPerSecond) != nil {
                resumedDriving = true
            }
            if resumedDriving && lastHintAnchor.distanceMeters(to: point) >= 80 {
                self.lastHintAnchor = nil
                resumedDriving = false
                departure = AutoPhoneMovementGate()
            }
        }

        let hasSpeed = speedMetersPerSecond != nil
        let slowEnough = AutoPhoneTrackPolicy.validSpeed(speedMetersPerSecond).map { $0 <= 1.2 } ?? false
        // Core Location does not always provide speed when parked. Accept only
        // tightly clustered, accurate fixes in its absence, never missing fixes.
        guard slowEnough || !hasSpeed && point.horizontalAccuracy <= 20 else {
            stationarySince = nil
            anchor = nil
            lastStationaryAt = nil
            stationarySamples = 0
            return false
        }
        if let anchor, let lastStationaryAt,
           point.timestamp.timeIntervalSince(lastStationaryAt) <= 75,
           hasSpeed || anchor.horizontalAccuracy <= 20,
           anchor.distanceMeters(to: point) <= (hasSpeed ? max(28, anchor.horizontalAccuracy + point.horizontalAccuracy) : 18) {
            stationarySamples += 1
        } else {
            stationarySince = point.timestamp
            anchor = point
            stationarySamples = 1
        }
        lastStationaryAt = point.timestamp
        guard hints < 2, lastHintAnchor == nil, stationarySamples >= 4, stationaryDuration >= 3 * 60 else {
            return false
        }
        hints += 1
        lastHintAnchor = point
        resumedDriving = false
        departure = AutoPhoneMovementGate()
        return true
    }
}

/// Poor speed reports or moderate GPS drift should not keep precision enabled
/// indefinitely. Slow driving can still show net progress beyond both fixes' errors.
struct AutoPhoneMotionHeartbeat {
    private var reference: PhoneTrackPoint?
    private var newestFix: Date?
    private(set) var lastProgressAt: Date

    init(startedAt: Date, seed: PhoneTrackPoint? = nil) {
        lastProgressAt = startedAt
        if let seed, seed.isUsable { reference = seed }
    }

    mutating func ingest(_ point: PhoneTrackPoint, speedMetersPerSecond: Double?) {
        guard point.isUsable, newestFix.map({ $0 < point.timestamp }) ?? true else { return }
        newestFix = point.timestamp
        guard let reference else {
            self.reference = point
            return
        }
        let elapsed = point.timestamp.timeIntervalSince(reference.timestamp)
        guard elapsed > 0 else { return }
        let distance = reference.distanceMeters(to: point)
        let uncertainty = reference.horizontalAccuracy + point.horizontalAccuracy
        let hasSpeed = point.horizontalAccuracy <= 40 && AutoPhoneTrackPolicy.validSpeed(speedMetersPerSecond).map { $0 >= 1.8 } == true
        guard distance <= elapsed * 65 + uncertainty,
              hasSpeed || distance >= max(35, uncertainty + 8) else { return }
        self.reference = point
        lastProgressAt = max(lastProgressAt, point.timestamp)
    }

    func lacksProgress(at now: Date) -> Bool {
        now.timeIntervalSince(lastProgressAt) >= 8 * 60
    }
}

/// A low-accuracy interval retains the active draft. Position changes can restore
/// precision, but stationary, drifting or missing fixes never confirm ignition off.
struct AutoPhoneReducedAccuracy {
    let enteredAt: Date
    let stationarySince: Date?
    private var anchor: PhoneTrackPoint?
    private var newestFix: Date?

    init(enteredAt: Date, stationarySince: Date?, anchor: PhoneTrackPoint?) {
        self.enteredAt = enteredAt
        self.stationarySince = stationarySince
        self.anchor = anchor
    }

    mutating func shouldResume(on point: PhoneTrackPoint, speedMetersPerSecond: Double?, now: Date) -> Bool {
        guard point.timestamp >= enteredAt, (-20...5).contains(point.timestamp.timeIntervalSince(now)),
              newestFix.map({ $0 < point.timestamp }) ?? true,
              (-90...90).contains(point.latitude), (-180...180).contains(point.longitude),
              (point.latitude != 0 || point.longitude != 0),
              (0...150).contains(point.horizontalAccuracy) else { return false }
        newestFix = point.timestamp
        if point.horizontalAccuracy <= 50, let speed = AutoPhoneTrackPolicy.validSpeed(speedMetersPerSecond), speed >= 2 {
            return true
        }
        guard let anchor else {
            self.anchor = point
            return false
        }
        let threshold = max(30, anchor.horizontalAccuracy + point.horizontalAccuracy + 8)
        return anchor.distanceMeters(to: point) >= threshold
    }

    func shouldCheckArchive(at now: Date) -> Bool {
        guard let stationarySince else { return false }
        return now.timeIntervalSince(stationarySince) >= 4 * 60
    }

    func shouldFinish(at now: Date) -> Bool {
        now.timeIntervalSince(enteredAt) >= 8 * 60
    }
}

struct AutoPhoneTripConfirmation {
    let tripID: String
    let flameoutAt: Date
    let track: PhoneTripTrack
}

enum AutoPhoneTrackPolicy {
    fileprivate static func validSpeed(_ speed: Double?) -> Double? {
        guard let speed, speed.isFinite, (0...65).contains(speed) else { return nil }
        return speed
    }

    /// Only mutually unique, bounded matches to an explicit vehicle flameout timestamp can autosave.
    /// Callers pass only recordings and official trips for the same vehicle.
    static func confirmations(for recordings: [PhoneTripTrack], trips: [TripRecord],
                              observedAt: Date = Date()) -> [UUID: AutoPhoneTripConfirmation] {
        struct VehicleEnd: Equatable {
            let start: Date
            let end: Date
            let distance: Double
        }

        var snapshots: [String: VehicleEnd] = [:]
        var conflicts = Set<String>()
        for trip in trips {
            guard !trip.id.isEmpty, let start = trip.startedAt, let end = trip.confirmedFlameoutAt,
                  end <= observedAt, end.timeIntervalSince(start) >= 45,
                  trip.distance.isFinite, trip.distance >= 0.25 else { continue }
            let snapshot = VehicleEnd(start: start, end: end, distance: trip.distance)
            if let existing = snapshots[trip.id], existing != snapshot { conflicts.insert(trip.id) }
            snapshots[trip.id] = snapshot
        }

        var endsByRecording: [UUID: [AutoPhoneTripConfirmation]] = [:]
        var recordingsByEnd: [String: Set<UUID>] = [:]
        var seenRecordings = Set<UUID>()
        for recording in recordings where seenRecordings.insert(recording.id).inserted {
            let usable = recording.segments.flatMap { $0 }
            guard usable.count >= 3, let first = usable.first, let last = usable.last else { continue }
            for (id, snapshot) in snapshots where !conflicts.contains(id) {
                let officialDuration = snapshot.end.timeIntervalSince(snapshot.start)
                let startTolerance = min(6 * 60, max(90, 0.22 * officialDuration))
                guard abs(first.timestamp.timeIntervalSince(snapshot.start)) <= startTolerance,
                      snapshot.end.timeIntervalSince(last.timestamp) <= 120,
                      snapshot.end <= recording.endedAt.addingTimeInterval(60) else { continue }
                // All surviving samples were actually observed; do not interpolate a fabricated endpoint.
                let trimmedPoints = usable.filter { $0.timestamp <= snapshot.end }
                guard trimmedPoints.count >= 3, let lastBeforeEnd = trimmedPoints.last,
                      snapshot.end.timeIntervalSince(lastBeforeEnd.timestamp) <= 120 else { continue }
                let duration = lastBeforeEnd.timestamp.timeIntervalSince(first.timestamp)
                let overlap = lastBeforeEnd.timestamp.timeIntervalSince(max(first.timestamp, snapshot.start))
                guard duration >= 45, overlap >= 0.65 * max(duration, officialDuration) else { continue }

                let trimmed = PhoneTripTrack(id: recording.id, startedAt: recording.startedAt,
                                            endedAt: snapshot.end, points: trimmedPoints,
                                            vehicleScope: recording.vehicleScope)
                let distance = trimmed.distanceKilometers
                guard distance >= 0.25,
                      abs(distance - snapshot.distance) <= max(0.50, 0.25 * max(distance, snapshot.distance)),
                      min(distance, snapshot.distance) >= 0.60 * max(distance, snapshot.distance) else { continue }

                // A plausible early trip is not safe to select when the same recording continued
                // driving. A few minutes stationary (or a short walk afterward) are tolerable.
                let late = usable.drop(while: { $0.timestamp <= snapshot.end.addingTimeInterval(45) })
                guard !late.contains(where: { lastBeforeEnd.distanceMeters(to: $0) > 400 }),
                      recording.distanceKilometers - distance <= 0.50 else { continue }

                endsByRecording[recording.id, default: []].append(
                    AutoPhoneTripConfirmation(tripID: id, flameoutAt: snapshot.end, track: trimmed)
                )
                recordingsByEnd[id, default: []].insert(recording.id)
            }
        }

        var confirmations: [UUID: AutoPhoneTripConfirmation] = [:]
        for (recording, ends) in endsByRecording where ends.count == 1 {
            if let end = ends.first, recordingsByEnd[end.tripID]?.count == 1 {
                confirmations[recording] = end
            }
        }
        return confirmations
    }
}
