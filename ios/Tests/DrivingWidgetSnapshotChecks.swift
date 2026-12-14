import Foundation

@main
enum DrivingWidgetSnapshotChecks {
    static func main() {
        let suite = "EADODrivingSnapshotChecks.\(UUID().uuidString)"
        guard let store = UserDefaults(suiteName: suite) else { fatalError("missing test defaults") }
        defer { store.removePersistentDomain(forName: suite) }
        let sampledAt = Date(timeIntervalSinceReferenceDate: 800_000_000)
        let laneStart = DrivingWidgetLaneMotion.demo(at: 0)
        let laneFirst = DrivingWidgetLaneMotion.demo(at: 8)
        let laneAccel = DrivingWidgetLaneMotion.demo(at: 12)
        let laneCruise = DrivingWidgetLaneMotion.demo(at: 17)
        let laneBrake = DrivingWidgetLaneMotion.demo(at: 21)
        let laneStop = DrivingWidgetLaneMotion.demo(at: 25)
        precondition(laneStart.distance < laneFirst.distance && laneFirst.distance < laneAccel.distance)
        precondition(laneAccel.distance - laneFirst.distance > laneFirst.distance)
        precondition(laneCruise.distance < laneBrake.distance && laneBrake.distance < laneStop.distance)
        precondition(laneStop.distance - laneBrake.distance < laneBrake.distance - laneCruise.distance)
        precondition(laneStop == DrivingWidgetLaneMotion.demo(at: 27) && laneStop.distance > 1)
        precondition(laneAccel.pacing == .accelerating && laneCruise.pacing == .steady && laneBrake.pacing == .braking)
        checkBoundedPresentation(startingAt: sampledAt)
        let accelerating = DrivingWidgetSnapshot(source: .phoneSpeed, phase: .accelerating, speedKmh: 36,
                                                  observedAt: sampledAt, freshUntil: sampledAt.addingTimeInterval(90))
        let braking = DrivingWidgetSnapshot(source: .phoneTrack, phase: .braking, speedKmh: 15,
                                             observedAt: sampledAt, freshUntil: sampledAt.addingTimeInterval(45))
        let tracked = accelerating.trackingLane(after: nil, now: sampledAt)
        precondition(tracked.laneMotion?.pacing == .accelerating && (tracked.laneMotion?.distance ?? 0) > 0)
        precondition(accelerating.trackingLane(after: tracked, now: sampledAt.addingTimeInterval(1)) == tracked)
        let stoppedRead = DrivingWidgetSnapshot(source: .phoneSpeed, phase: .lowSpeed, speedKmh: 0,
                                                 observedAt: sampledAt.addingTimeInterval(7),
                                                 freshUntil: sampledAt.addingTimeInterval(90))
            .trackingLane(after: tracked, now: sampledAt.addingTimeInterval(7))
        precondition(stoppedRead.laneMotion?.pacing == .braking
                     && (stoppedRead.laneMotion?.distance ?? 0) > (tracked.laneMotion?.distance ?? 0))
        precondition(accelerating.asLastReading().trackingLane(after: tracked, now: sampledAt).laneMotion == tracked.laneMotion)
        let expires = sampledAt.addingTimeInterval(5)
        let hintEnds = sampledAt.addingTimeInterval(2)
        func phone(_ speed: Double, observedAt: Date = sampledAt, now: Date = sampledAt,
                   hint: TripIslandAttributes.ContentState.Lighting? = nil) -> DrivingWidgetSnapshot? {
            DrivingWidgetSnapshot.phoneSpeed(speed: speed, observedAt: observedAt, freshUntil: expires,
                                             hint: hint, hintUntil: hintEnds, now: now)
        }
        let stopped = phone(0)
        precondition(stopped?.source == .phoneSpeed && stopped?.speedKmh == 0 && stopped?.phase == .lowSpeed)
        precondition(stopped?.isFresh(at: sampledAt.addingTimeInterval(3)) == true)
        precondition(stopped?.asLastReading().isFresh(at: sampledAt) == false)
        precondition(phone(20, now: expires) == nil && phone(.infinity) == nil && phone(-1) == nil)
        precondition(phone(20, observedAt: sampledAt.addingTimeInterval(3)) == nil)
        precondition(phone(36, hint: .accelerating)?.hintUntil == hintEnds)
        precondition(phone(36, now: hintEnds, hint: .accelerating)?.phase == .driving)
        precondition(phone(0, hint: .braking)?.phase == .braking)
        precondition(SharedStore.loadDrivingWidgetSnapshot(from: store) == nil)
        // Old installed widget payloads did not include the optional hint deadline.
        let priorPayload = Data("""
            {"source":"vehicle","phase":"lowSpeed","speedKmh":0,"observedAt":800000000,"freshUntil":800000090}
            """.utf8)
        let decoded = try! JSONDecoder().decode(DrivingWidgetSnapshot.self, from: priorPayload)
        precondition(decoded.source == .vehicle && decoded.speedKmh == 0)
        store.set(priorPayload, forKey: "driving.widget.snapshot.v1")
        precondition(SharedStore.loadDrivingWidgetSnapshot(from: store) == decoded)
        precondition(SharedStore.loadPhoneDrivingWidgetSnapshot(from: store) == nil)
        precondition(SharedStore.updateDrivingWidgetSnapshot(accelerating, in: store))
        precondition(SharedStore.loadPhoneDrivingWidgetSnapshot(from: store) == accelerating)
        precondition(SharedStore.loadDrivingWidgetSnapshot(from: store) == accelerating)
        precondition(!SharedStore.updateDrivingWidgetSnapshot(accelerating, in: store))
        precondition(SharedStore.updateDrivingWidgetSnapshot(braking, in: store))
        precondition(SharedStore.loadDrivingWidgetSnapshot(from: store) == braking)
        let demo = DrivingWidgetDemoSession(startedAt: sampledAt, expiresAt: sampledAt.addingTimeInterval(90))
        precondition(!demo.isActive(at: sampledAt.addingTimeInterval(-1)))
        precondition(demo.isActive(at: sampledAt))
        precondition(!demo.isActive(at: demo.expiresAt))
        precondition(SharedStore.updateDrivingWidgetDemoSession(demo, in: store))
        precondition(SharedStore.loadDrivingWidgetDemoSession(from: store) == demo)
        precondition(!SharedStore.updateDrivingWidgetDemoSession(demo, in: store))
        precondition(SharedStore.loadDrivingWidgetSnapshot(from: store) == braking)
        let held = DrivingWidgetDemoSession(startedAt: sampledAt, expiresAt: sampledAt.addingTimeInterval(300),
                                            heldPhase: .braking)
        precondition(held.heldPhase?.step.speedKmh == 28 && held.heldPhase?.step.lighting == .braking)
        precondition(held.isActive(at: sampledAt.addingTimeInterval(299)) && !held.isActive(at: held.expiresAt))
        precondition(SharedStore.updateDrivingWidgetDemoSession(held, in: store))
        precondition(SharedStore.loadDrivingWidgetDemoSession(from: store) == held)
        precondition(SharedStore.loadDrivingWidgetSnapshot(from: store) == braking)
        precondition(SharedStore.updateDrivingWidgetDemoSession(nil, in: store))
        precondition(SharedStore.loadDrivingWidgetDemoSession(from: store) == nil)
        precondition(SharedStore.loadDrivingWidgetSnapshot(from: store) == braking)
        precondition(SharedStore.updateDrivingWidgetSnapshot(nil, in: store))
        precondition(SharedStore.loadDrivingWidgetSnapshot(from: store) == nil)
        precondition(!SharedStore.updateDrivingWidgetSnapshot(nil, in: store))
        print("Driving widget: bounded monotonic lane motion, braking, stop, true zero, stale data, and demo passed")
    }

    private static func checkBoundedPresentation(startingAt start: Date) {
        func approximatelyEqual(_ actual: Double, _ expected: Double) -> Bool {
            abs(actual - expected) <= 1e-9
        }
        func reading(_ speed: Int, phase: DrivingWidgetSnapshot.Phase = .driving,
                     at time: Date, following previous: DrivingWidgetSnapshot?) -> DrivingWidgetSnapshot {
            DrivingWidgetSnapshot(source: .phoneSpeed, phase: phase, speedKmh: speed, observedAt: time,
                                  freshUntil: time.addingTimeInterval(90), hintUntil: time.addingTimeInterval(4))
                .trackingLane(after: previous, now: time)
        }

        precondition(DrivingWidgetLaneMotion.maximumStep == 0.8)
        let shown = DrivingWidgetLaneMotion(distance: 1.2, pacing: .steady)
        let slightlyAhead = DrivingWidgetLaneMotion(distance: 1.35, pacing: .accelerating)
        precondition(slightlyAhead.bounded(after: shown) == slightlyAhead)
        precondition(DrivingWidgetLaneMotion(distance: shown.distance, pacing: .braking).bounded(after: shown) == shown)
        precondition(DrivingWidgetLaneMotion(distance: 0.95, pacing: .braking).bounded(after: shown) == shown)

        // Multiple phone samples can precede a single widget presentation.
        let first = reading(54, at: start, following: nil)
        let second = reading(54, at: start.addingTimeInterval(5), following: first)
        let coalesced = reading(20, phase: .braking, at: start.addingTimeInterval(10), following: second)
        guard let firstMotion = first.laneMotion, let accumulated = coalesced.laneMotion else {
            preconditionFailure("missing tracked lane motion")
        }
        precondition(accumulated.distance - firstMotion.distance > DrivingWidgetLaneMotion.maximumStep)
        let shownAfterCoalescing = coalesced.presentingLane(after: firstMotion)
        guard let bounded = shownAfterCoalescing.laneMotion else {
            preconditionFailure("missing presented lane motion")
        }
        precondition(approximatelyEqual(bounded.distance - firstMotion.distance, DrivingWidgetLaneMotion.maximumStep))
        precondition(bounded.pacing == .braking)
        precondition(shownAfterCoalescing == DrivingWidgetSnapshot(
            source: coalesced.source, phase: coalesced.phase, speedKmh: coalesced.speedKmh,
            observedAt: coalesced.observedAt, freshUntil: coalesced.freshUntil,
            hintUntil: coalesced.hintUntil, laneMotion: bounded
        ))
        precondition(coalesced.asLastReading().presentingLane(after: bounded).laneMotion == bounded)
        let stopped = reading(0, phase: .lowSpeed, at: start.addingTimeInterval(15), following: shownAfterCoalescing)
        let stoppedShown = stopped.presentingLane(after: bounded)
        guard let stoppedMotion = stoppedShown.laneMotion else {
            preconditionFailure("missing stopped lane motion")
        }
        precondition(stoppedMotion.distance >= bounded.distance)
        let stillStopped = reading(0, phase: .lowSpeed, at: start.addingTimeInterval(20), following: stoppedShown)
        precondition(stillStopped.presentingLane(after: stoppedMotion).laneMotion == stoppedMotion)
        let stale = coalesced.asLastReading().trackingLane(after: stoppedShown, now: start.addingTimeInterval(25))
        precondition(stale.presentingLane(after: stoppedMotion).laneMotion == stoppedMotion)
    }
}
