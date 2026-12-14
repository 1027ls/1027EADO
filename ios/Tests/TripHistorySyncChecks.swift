import Foundation

// swiftc SuisuiChangan/Core/{VehicleModels,PhoneTripTrack}.swift Tests/TripHistorySyncChecks.swift -o <output>
@main
enum TripHistorySyncChecks {
    private static let end = Date(timeIntervalSince1970: 1_800_000_000)

    private static func track(scope: String? = "vehicle-a", endedAt: Date = end,
                              id: UUID = UUID(), goodMovement: Bool = true,
                              historyLinkKey: String? = nil, officialTripID: String? = nil,
                              completion: PhoneTrackCompletion? = nil) -> PhoneTripTrack {
        let start = endedAt.addingTimeInterval(-90)
        let points = [0.0, 45, 90].map { duration in
            PhoneTrackPoint(latitude: 31 + (goodMovement ? duration * 0.00006 : 0),
                            longitude: 121, timestamp: start.addingTimeInterval(duration), horizontalAccuracy: 8)
        }
        return PhoneTripTrack(id: id, startedAt: start, endedAt: endedAt, points: points,
                              vehicleScope: scope, completion: completion,
                              officialTripID: officialTripID, historyLinkKey: historyLinkKey)
    }

    static func main() throws {
        var plan = TripHistorySyncPlan()
        let first = track()
        let earlierTrack = track(endedAt: end.addingTimeInterval(-60))
        let other = track(scope: "vehicle-b")
        let t40 = end.addingTimeInterval(40)
        let t90 = end.addingTimeInterval(90)
        let t640 = t40.addingTimeInterval(600)
        precondition(plan.nextDue(for: [first], vehicleScope: "vehicle-a", now: end) == t90)
        precondition(!plan.claimDue(for: [first], vehicleScope: "vehicle-a", now: t40))
        precondition(plan.claimDue(for: [earlierTrack, first], vehicleScope: "vehicle-a", now: t40))
        precondition(plan.nextDue(for: [first, earlierTrack], vehicleScope: "vehicle-a", now: t90) == t640)
        precondition(plan.nextDue(for: [other], vehicleScope: "vehicle-b", now: t90) == t640)
        precondition(!plan.claimDue(for: [other], vehicleScope: "vehicle-b", now: t90))

        // Reopening the app cannot reset either the shared minimum interval or
        // the per-track budget. One archive response serves both due tracks.
        plan = try JSONDecoder().decode(TripHistorySyncPlan.self, from: JSONEncoder().encode(plan))
        precondition(plan.nextDue(for: [first, earlierTrack], vehicleScope: "vehicle-a", now: t90) == t640)
        precondition(plan.claimDue(for: [first, earlierTrack], vehicleScope: "vehicle-a", now: t640))
        precondition(!plan.claimDue(for: [first, earlierTrack], vehicleScope: "vehicle-a", now: t640))
        let t1240 = t640.addingTimeInterval(600)
        precondition(plan.nextDue(for: [first, earlierTrack], vehicleScope: "vehicle-a", now: t640) == t1240)
        precondition(plan.claimDue(for: [first, earlierTrack], vehicleScope: "vehicle-a", now: t1240))
        precondition(plan.nextDue(for: [first, earlierTrack], vehicleScope: "vehicle-a", now: t1240) == nil)

        var eligibility = TripHistorySyncPlan()
        let wrongVehicle = track(scope: "vehicle-b")
        let unscoped = track(scope: nil)
        let linked = track(historyLinkKey: "history:1")
        let alreadyOfficial = track(officialTripID: "2")
        let future = track(endedAt: end.addingTimeInterval(120))
        let old = track(endedAt: end.addingTimeInterval(-7 * 3600))
        let stationary = track(goodMovement: false)
        let backward = PhoneTripTrack(startedAt: end, endedAt: end.addingTimeInterval(-100),
                                      points: first.points, vehicleScope: "vehicle-a")
        let insufficient = PhoneTripTrack(startedAt: first.startedAt, endedAt: first.endedAt,
                                          points: Array(first.points.prefix(2)), vehicleScope: "vehicle-a")
        let invalid = [wrongVehicle, unscoped, linked, alreadyOfficial, future, old, stationary, backward, insufficient]
        precondition(eligibility.nextDue(for: invalid, vehicleScope: "vehicle-a", now: t90) == nil)
        precondition(!eligibility.claimDue(for: invalid, vehicleScope: "vehicle-a", now: t90))
        let almostExpired = track(endedAt: end.addingTimeInterval(-6 * 3600 + 120))
        precondition(eligibility.claimDue(for: [almostExpired], vehicleScope: "vehicle-a", now: t90))
        precondition(eligibility.nextDue(for: [almostExpired], vehicleScope: "vehicle-a", now: t90) == nil)

        // A transient unlink during the eligible window does not add extra attempts.
        var linkPlan = TripHistorySyncPlan()
        precondition(linkPlan.claimDue(for: [first, first], vehicleScope: "vehicle-a", now: t90))
        let linkedFirst = first.linking(to: "history:3")
        let second = t90.addingTimeInterval(600)
        precondition(linkPlan.nextDue(for: [linkedFirst], vehicleScope: "vehicle-a", now: second) == nil)
        precondition(linkPlan.claimDue(for: [first], vehicleScope: "vehicle-a", now: second))
        precondition(linkPlan.nextDue(for: [first], vehicleScope: "vehicle-a", now: second) == nil)

        // Parking, local save and map linking all use the same trip budget.
        // A local map link does not cancel an outstanding ignition-off check.
        var parkedPlan = TripHistorySyncPlan()
        let parked = track(completion: .pendingOfficial)
        precondition(parkedPlan.claimDue(for: [parked], vehicleScope: "vehicle-a", now: t90))
        let savedAndLinked = track(endedAt: end.addingTimeInterval(480), id: parked.id,
                                   historyLinkKey: "history:4", completion: .pendingOfficial)
        let storeDirectory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: storeDirectory) }
        let store = PhoneTrackStore(directory: storeDirectory)
        try store.saveHistorySyncPlan(parkedPlan)
        parkedPlan = try store.loadHistorySyncPlan()
        precondition(parkedPlan.nextDue(for: [savedAndLinked], vehicleScope: "vehicle-a", now: t90) == nil)
        precondition(parkedPlan.nextDue(for: [savedAndLinked], vehicleScope: "vehicle-a", now: second) == second)
        let confirmed = track(id: parked.id, officialTripID: "4", completion: .confirmedFlameout)
        precondition(parkedPlan.nextDue(for: [confirmed], vehicleScope: "vehicle-a", now: second) == nil)
        precondition(parkedPlan.claimDue(for: [savedAndLinked], vehicleScope: "vehicle-a", now: second))
        precondition(parkedPlan.nextDue(for: [savedAndLinked], vehicleScope: "vehicle-a", now: second) == nil)

        print("Trip history sync: delay, global spacing, batched budget, eligibility and persistent limits passed")
    }
}
