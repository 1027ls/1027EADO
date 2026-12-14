import Foundation

// Standalone; no Keychain, API request, simulator, or vehicle access.
@main
enum VehicleStatusEvidenceChecks {
    static func main() {
        let dates = TripDateCodec()
        let start = dates.parse("2026-11-30 09:00:00")!
        let stop = dates.parse("2026-11-30 09:20:00")!
        let now = stop.addingTimeInterval(60)
        precondition(dates.parseFlameout("2026-11-30 09:20:00", after: start, now: now) == stop)
        precondition(dates.parseFlameout(String(Int(stop.timeIntervalSince1970 * 1_000)), after: start, now: now) == stop)
        precondition(dates.parseFlameout("2026-11-30", after: start, now: now) == nil)
        precondition(dates.parseFlameout("2026-11-30 09:20:00", after: nil, now: now) == nil)
        precondition(dates.parseFlameout("2026-11-30 08:59:59", after: start, now: now) == nil)
        precondition(dates.parseFlameout("2026-11-30 09:35:00", after: start, now: now) == nil)

        let genericEnd = TripRecord(id: "trip", historyID: "trip", startedAt: start, endedAt: stop, distance: 3,
                                    reportedMinutes: nil, reportedAverageFuel: nil, fuelUsedLiters: nil,
                                    startAddress: nil, endAddress: nil, averageSpeedKmh: nil)
        precondition(genericEnd.confirmedFlameoutAt == nil)

        var status = VehicleStatus()
        status.updatedAt = now
        status.engineStatusRaw = 2
        precondition(!status.hasFreshEngineRunningEvidence(now: now))
        status.engineStatusReportedAt = now.addingTimeInterval(-181)
        precondition(!status.hasFreshEngineRunningEvidence(now: now))
        status.engineStatusReportedAt = now.addingTimeInterval(31)
        precondition(!status.hasFreshEngineRunningEvidence(now: now))
        status.engineStatusReportedAt = now.addingTimeInterval(-5)
        precondition(status.hasFreshEngineRunningEvidence(now: now))
        status.reportedOnline = false
        precondition(!status.hasFreshEngineRunningEvidence(now: now))
        status.reportedOnline = true
        status.engineStatusRaw = 0
        precondition(!status.hasFreshEngineRunningEvidence(now: now))

        precondition(TirePressures(vehicleData: ["tpmsStatus": 1]) == nil)
        precondition(TirePressures(vehicleData: ["lfTyrePressure": 0, "rfTyrePressure": "invalid",
                                                 "lrTyrePressure": 65535, "rrTyrePressure": "NaN"]) == nil)
        precondition(TirePressures(vehicleData: ["lfTyrePressure": true, "rfTyrePressure": "2.4"]) == nil)
        let tires = TirePressures(vehicleData: ["lfTyrePressure": " 245 ", "rfTyrePressure": 0,
                                               "rightFrontTyrePressure": 247.5, "lrTyrePressure": 240])!
        precondition(tires.leftFront == 245 && tires.rightFront == 247.5 && tires.leftRear == 240 && tires.rightRear == nil)
        let legacyData = try! JSONEncoder().encode(status)
        precondition((try! JSONDecoder().decode(VehicleStatus.self, from: legacyData)).tirePressures == nil)
        status.tirePressures = tires
        let cached = try! JSONEncoder().encode(status)
        precondition((try! JSONDecoder().decode(VehicleStatus.self, from: cached)).tirePressures == tires)
        print("Vehicle evidence checks passed")
    }
}
