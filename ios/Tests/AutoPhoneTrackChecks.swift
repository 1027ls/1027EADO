import Foundation

@main
enum AutoPhoneTrackChecks {
    static func main() {
        let origin = Date(timeIntervalSince1970: 1_800_000_000)
        func fix(_ seconds: Double, _ meters: Double, accuracy: Double = 8) -> PhoneTrackPoint {
            PhoneTrackPoint(latitude: 38 + meters / 111_195, longitude: 114.5,
                            timestamp: origin.addingTimeInterval(seconds), horizontalAccuracy: accuracy)
        }

        var movement = AutoPhoneMovementGate()
        precondition(movement.ingest(fix(0, 0), speedMetersPerSecond: 0) == nil)
        precondition(movement.ingest(fix(4, 20), speedMetersPerSecond: 5) == nil)
        precondition(movement.ingest(fix(8, 44), speedMetersPerSecond: 6) == nil)
        precondition(movement.ingest(fix(12, 68), speedMetersPerSecond: 6)?.map(\.timestamp)
                     == [0, 4, 8, 12].map { origin.addingTimeInterval(Double($0)) })
        precondition(movement.ingest(fix(16, 90), speedMetersPerSecond: 5) == nil)

        var noise = AutoPhoneMovementGate()
        precondition(noise.ingest(fix(0, 0), speedMetersPerSecond: 0) == nil)
        precondition(noise.ingest(fix(1, 2_000), speedMetersPerSecond: 31) == nil)
        precondition(noise.ingest(fix(6, 40, accuracy: 65), speedMetersPerSecond: 8) == nil)
        precondition(noise.ingest(fix(8, 1), speedMetersPerSecond: 9) == nil)
        precondition(noise.ingest(fix(12, 3), speedMetersPerSecond: 8) == nil)
        precondition(noise.ingest(fix(16, 1), speedMetersPerSecond: 7) == nil)

        var parking = AutoPhoneParkingGate()
        for t in [0.0, 40, 80, 125, 170] {
            precondition(!parking.ingest(fix(t, 0), speedMetersPerSecond: 0))
        }
        precondition(parking.ingest(fix(180, 1), speedMetersPerSecond: 0))
        precondition(parking.stationaryDuration == 180)
        precondition(!parking.ingest(fix(230, 5), speedMetersPerSecond: 0))
        precondition(!parking.ingest(fix(240, 28), speedMetersPerSecond: 5))
        precondition(parking.stationarySince == nil)
        precondition(!parking.ingest(fix(248, 60), speedMetersPerSecond: 5))
        precondition(!parking.ingest(fix(256, 100), speedMetersPerSecond: 5))
        for t in [265.0, 310, 350, 400] {
            precondition(!parking.ingest(fix(t, 109), speedMetersPerSecond: 0))
        }
        precondition(parking.ingest(fix(447, 111), speedMetersPerSecond: 0))
        for (t, meters) in [(455.0, 150.0), (463, 194), (472, 237)] {
            precondition(!parking.ingest(fix(t, meters), speedMetersPerSecond: 5))
        }
        for t in [480.0, 525, 570, 615, 660, 706] {
            precondition(!parking.ingest(fix(t, 241), speedMetersPerSecond: 0))
        }
        precondition(parking.stationaryDuration == 226)

        var poorSignal = AutoPhoneParkingGate()
        precondition(!poorSignal.ingest(fix(0, 0), speedMetersPerSecond: 0))
        precondition(!poorSignal.ingest(fix(65, 0), speedMetersPerSecond: nil))
        precondition(!poorSignal.ingest(fix(190, 0), speedMetersPerSecond: 0))
        precondition(poorSignal.stationaryDuration == 0)
        precondition(!poorSignal.ingest(fix(265, 0, accuracy: 60), speedMetersPerSecond: 0))
        precondition(!poorSignal.ingest(fix(275, 0), speedMetersPerSecond: 0))
        precondition(poorSignal.stationaryDuration == 0)

        // A short traffic light or sparse samples must not downgrade precision early.
        var quickStop = AutoPhoneParkingGate()
        for elapsed in [0.0, 40, 80, 119] {
            _ = quickStop.ingest(fix(elapsed, 2), speedMetersPerSecond: 0.2)
            precondition(quickStop.quietStationarySince == nil && quickStop.quietAnchor == nil)
        }
        _ = quickStop.ingest(fix(120, 3), speedMetersPerSecond: 0.2)
        precondition(quickStop.quietStationarySince == origin && quickStop.quietAnchor != nil)
        _ = quickStop.ingest(fix(126, 25), speedMetersPerSecond: 4)
        precondition(quickStop.quietStationarySince == nil && quickStop.quietAnchor == nil)
        var sparseStop = AutoPhoneParkingGate()
        for elapsed in [0.0, 60, 120] { _ = sparseStop.ingest(fix(elapsed, 1), speedMetersPerSecond: 0) }
        precondition(sparseStop.quietStationarySince == nil && sparseStop.quietAnchor == nil)

        func date(_ elapsed: Double) -> Date { origin.addingTimeInterval(elapsed) }
        let settled = AutoPhoneReducedAccuracy(enteredAt: date(120), stationarySince: origin, anchor: fix(120, 0))
        precondition(!settled.shouldCheckArchive(at: date(239)))
        precondition(settled.shouldCheckArchive(at: date(240)))
        precondition(!settled.shouldFinish(at: date(599)))
        precondition(settled.shouldFinish(at: date(600)))

        var speedResume = settled
        precondition(!speedResume.shouldResume(on: fix(119, 30), speedMetersPerSecond: 6, now: date(123)))
        precondition(!speedResume.shouldResume(on: fix(122, 100), speedMetersPerSecond: 6, now: date(144)))
        precondition(!speedResume.shouldResume(on: fix(145, 250, accuracy: 160), speedMetersPerSecond: 6, now: date(145)))
        precondition(speedResume.shouldResume(on: fix(146, 25, accuracy: 15), speedMetersPerSecond: 4, now: date(147)))

        var coarseResume = settled
        precondition(!coarseResume.shouldResume(on: fix(145, 36, accuracy: 100), speedMetersPerSecond: nil, now: date(146)))
        precondition(coarseResume.shouldResume(on: fix(190, 300, accuracy: 120), speedMetersPerSecond: nil, now: date(191)))

        var signalGap = AutoPhoneReducedAccuracy(enteredAt: date(240), stationarySince: nil, anchor: nil)
        precondition(!signalGap.shouldCheckArchive(at: date(700)))
        precondition(!signalGap.shouldResume(on: fix(248, 300, accuracy: 80), speedMetersPerSecond: nil, now: date(249)))
        precondition(!signalGap.shouldResume(on: fix(270, 320, accuracy: 80), speedMetersPerSecond: nil, now: date(271)))
        precondition(signalGap.shouldResume(on: fix(312, 600, accuracy: 80), speedMetersPerSecond: nil, now: date(313)))

        var missingSpeed = AutoPhoneParkingGate()
        for second in [0.0, 40, 80, 120] {
            _ = missingSpeed.ingest(fix(second, 3), speedMetersPerSecond: nil)
        }
        precondition(missingSpeed.quietStationarySince == origin)
        _ = missingSpeed.ingest(fix(130, 34), speedMetersPerSecond: nil)
        precondition(missingSpeed.quietStationarySince == nil)

        var heartbeat = AutoPhoneMotionHeartbeat(startedAt: origin, seed: fix(0, 0))
        for second in [60.0, 180, 300, 480] {
            heartbeat.ingest(fix(second, 21, accuracy: 58), speedMetersPerSecond: nil)
        }
        precondition(heartbeat.lacksProgress(at: origin.addingTimeInterval(480)))
        heartbeat.ingest(fix(490, 80, accuracy: 50), speedMetersPerSecond: nil)
        precondition(!heartbeat.lacksProgress(at: origin.addingTimeInterval(490)))
        heartbeat.ingest(fix(491, 4_000), speedMetersPerSecond: 18)
        precondition(heartbeat.lastProgressAt == origin.addingTimeInterval(490))

        func trip(_ id: String, end: Double?, distance: Double = 1.0) -> TripRecord {
            TripRecord(id: id, historyID: id, startedAt: origin,
                       endedAt: origin.addingTimeInterval(end ?? 170), distance: distance, reportedMinutes: nil,
                       reportedAverageFuel: nil, fuelUsedLiters: nil, startAddress: nil, endAddress: nil,
                       averageSpeedKmh: nil, confirmedFlameoutAt: end.map(origin.addingTimeInterval))
        }
        let observedAt = origin.addingTimeInterval(600)
        let raw = (0...8).map { fix(Double($0 * 20), Double($0 * 125)) }
        let recorded = PhoneTripTrack(startedAt: origin, endedAt: observedAt,
                                      points: raw + [fix(185, 1_015), fix(220, 1_020)], vehicleScope: "own-car")
        let confirmations = AutoPhoneTrackPolicy.confirmations(for: [recorded], trips: [trip("t", end: 170)],
                                                              observedAt: observedAt)
        let match = confirmations[recorded.id]
        precondition(match?.tripID == "t")
        precondition(match?.track.id == recorded.id && match?.track.vehicleScope == recorded.vehicleScope)
        precondition(match?.track.endedAt == origin.addingTimeInterval(170))
        precondition(match?.track.points == raw) // No fabricated point at 170 seconds.
        precondition(AutoPhoneTrackPolicy.confirmations(for: [recorded], trips: [trip("t", end: nil)],
                                                       observedAt: observedAt).isEmpty)
        precondition(AutoPhoneTrackPolicy.confirmations(for: [recorded], trips: [trip("t", end: 170)],
                                                       observedAt: origin.addingTimeInterval(160)).isEmpty)
        precondition(AutoPhoneTrackPolicy.confirmations(for: [recorded], trips: [trip("t", end: 170, distance: 4)],
                                                       observedAt: observedAt).isEmpty)
        precondition(AutoPhoneTrackPolicy.confirmations(for: [recorded],
                                                       trips: [trip("t", end: 170), trip("other", end: 171)],
                                                       observedAt: observedAt).isEmpty)
        precondition(AutoPhoneTrackPolicy.confirmations(for: [recorded],
                                                       trips: [trip("t", end: 170), trip("t", end: 171)],
                                                       observedAt: observedAt).isEmpty)
        let duplicate = PhoneTripTrack(startedAt: recorded.startedAt, endedAt: recorded.endedAt,
                                       points: recorded.points, vehicleScope: recorded.vehicleScope)
        precondition(AutoPhoneTrackPolicy.confirmations(for: [recorded, duplicate], trips: [trip("t", end: 170)],
                                                       observedAt: observedAt).isEmpty)
        let continued = PhoneTripTrack(startedAt: origin, endedAt: observedAt,
                                       points: raw + [fix(185, 1_100), fix(200, 1_350), fix(220, 1_750)])
        precondition(AutoPhoneTrackPolicy.confirmations(for: [continued], trips: [trip("t", end: 170)],
                                                       observedAt: observedAt).isEmpty)
        print("Auto tracks: sustained movement, reduced accuracy, resume, bounded archive, authoritative flameout, and trim passed")
    }
}
