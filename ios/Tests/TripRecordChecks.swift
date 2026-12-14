import Foundation

// Standalone checks: swiftc SuisuiChangan/Core/VehicleModels.swift Tests/TripRecordChecks.swift -o <output>
@main
enum TripRecordChecks {
    static func main() throws {
        precondition(VehicleCommand(rawValue: "OpenTrunk") == nil)
        precondition(VehicleCommand(rawValue: "openAir") == nil)
        precondition(VehicleCommand(rawValue: "closeAir") == nil)
        precondition(VehicleCommand(rawValue: "UnLockDoor") == .unlock)
        precondition(VehicleCommand(rawValue: "LockDoor") == .lock)
        precondition(VehicleControlOutcome.completed.modelFeedback(for: .openWindow)?.command == .openWindow)
        precondition(VehicleControlOutcome.completed.modelFeedback(for: .openWindow, refreshWarning: "refresh failure")?.refreshWarning == "refresh failure")
        precondition(VehicleControlOutcome.accepted.modelFeedback(for: .openWindow, refreshWarning: "refresh failure") == nil)
        precondition(VehicleControlOutcome.accepted.modelFeedback(for: .openWindow) == nil)
        precondition(VehicleControlOutcome.unconfirmed.modelFeedback(for: .lock) == nil)
        let pose = VehicleModelPose(vehicleData: ["diverWindow": 1, "sunroof": "false",
                                                  "trunk": 255, "unrelated": true])
        precondition(pose.parts == ["diverWindow": true, "sunroof": false])
        let dates = TripDateCodec()
        let start = dates.parse("2026-11-26 18:09:47")!
        let end = dates.parse("2026-11-26T10:36:46Z")!
        precondition(TripDateCodec.timestamp(end) == "2026-11-26 18:36:46")
        precondition(dates.parse("2026-11-26") == nil)

        func trip(minutes: Double? = nil, average: Double? = nil, liters: Double? = nil,
                  distance: Double = 10, endTime: Date? = nil, speed: Double? = nil) -> TripRecord {
            TripRecord(id: "fixture", historyID: "fixture", startedAt: start, endedAt: endTime,
                       distance: distance, reportedMinutes: minutes,
                       reportedAverageFuel: average, fuelUsedLiters: liters,
                       startAddress: nil, endAddress: nil, averageSpeedKmh: speed)
        }
        precondition(trip(minutes: 20, endTime: end).durationText == "20 分钟")
        precondition(trip(minutes: 0, endTime: end).durationText == "26 分钟")
        precondition(trip(endTime: start.addingTimeInterval(50)).durationText == "不到 1 分钟")
        precondition(trip(endTime: start).durationText == "时长未知")
        precondition(trip(average: 7.3, liters: 0.9).averageFuelText == "7.3 L/100 km")
        precondition(trip(liters: 0.85).averageFuelText == "约 8.5 L/100 km")
        precondition(trip(liters: 0.85, distance: 0).averageFuelText == "未提供")
        precondition(trip(speed: 42.5).averageSpeedText == "42.5 km/h")
        precondition(trip(speed: nil).averageSpeedText == "未提供")
        precondition(trip(speed: .nan).averageSpeedText == "未提供")
        precondition(TripRecord.cleanAddress(" 样例路一号 ") == "样例路一号")
        precondition(TripRecord.cleanAddress(" null ") == nil)

        let points = try TrackPoint.decode(#"[[120.0,30.0,1],[120.0,30.0],["120.02","30.03"],[0,0],[120,100]]"#)
        precondition(points == [
            TrackPoint(latitude: 30.0, longitude: 120.0),
            TrackPoint(latitude: 30.03, longitude: 120.02)
        ])
        let onePoint = try TrackPoint.decode([[120, 30]])
        let noPoints = try TrackPoint.decode("[]")
        precondition(onePoint.count == 1 && noPoints.isEmpty)
        do {
            _ = try TrackPoint.decode("[[\"invalid\",30]]")
            preconditionFailure("An unrecognized point payload should not look like an empty route")
        } catch { }
        print("Trip timing, fuel and trajectory checks passed")
    }
}
