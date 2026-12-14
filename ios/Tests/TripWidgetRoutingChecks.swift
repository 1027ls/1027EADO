import Foundation

@main
enum TripWidgetRoutingChecks {
    static func main() throws {
        let idle = TripWidgetSnapshot(startedAt: nil, canStart: true, actionKey: "first")
        let active = TripWidgetSnapshot(startedAt: Date(), canStart: false, actionKey: "second")
        let nextActive = TripWidgetSnapshot(startedAt: Date().addingTimeInterval(60), canStart: false, actionKey: "third")
        let locked = TripWidgetSnapshot(startedAt: nil, canStart: false)

        precondition(TripWidgetAction.parse(idle.url(for: .start), current: idle) == .start)
        precondition(TripWidgetAction.parse(active.url(for: .stop), current: active) == .stop)
        precondition(TripWidgetAction.parse(idle.url(for: .start), current: active) == .open)
        precondition(TripWidgetAction.parse(active.url(for: .stop), current: nextActive) == .open)
        precondition(TripWidgetAction.parse(active.url(for: .start), current: active) == .open)
        precondition(TripWidgetAction.parse(locked.url(for: .start), current: locked) == .open)
        precondition(TripWidgetAction.parse(URL(string: "suisuichangan://phone-track/start")!, current: idle) == .open)
        precondition(TripWidgetAction.parse(URL(string: "suisuichangan://phone-track/start?action=first&action=first")!, current: idle) == .open)
        precondition(TripWidgetAction.parse(URL(string: "suisuichangan://command?value=LockDoor")!, current: idle) == nil)

        let dir = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: dir) }
        let store = PhoneTrackStore(directory: dir)
        let trip = TripRecord(id: "1", historyID: "101", startedAt: Date(), endedAt: nil, distance: 1.4,
                              reportedMinutes: nil, reportedAverageFuel: nil, fuelUsedLiters: nil,
                              startAddress: nil, endAddress: nil, averageSpeedKmh: nil)
        try store.saveTripHistoryCache([trip], scope: "account-car-a")
        let saved = try store.loadTripHistoryCache(scope: "account-car-a")
        let other = try store.loadTripHistoryCache(scope: "account-car-b")
        precondition(saved == [trip] && other == nil)
        print("Trip widget routing, stale action safety and scoped history cache passed")
    }
}
