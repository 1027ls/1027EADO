import Foundation

@main
enum CarHotspotSyncQueueChecks {
    static var checks = 0
    static func check(_ value: @autoclosure () -> Bool, _ name: String) {
        precondition(value(), name); checks += 1
    }
    static func rejects(_ name: String, _ work: () throws -> Void) {
        do { try work(); preconditionFailure(name) } catch { checks += 1 }
    }
    static func main() throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent("HotspotQueue-" + UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let store = CarHotspotSyncQueueStore(directory: root)
        let a = "trip-1800000000000.gpx", b = "trip-1800000000001-2.gpx"
        let empty = try store.entry(for: "account-a-car-a")
        check(empty.pendingCount == 0 && empty.observedAt == nil, "unknown is distinct from confirmed zero")
        let when = Date(timeIntervalSince1970: 1_800_000_000)
        let found = try store.observe([a, b, a], acknowledgements: 2, supported: true,
            listMayHaveMore: true, peer: "account-a-car-a", now: when)
        check(found.pendingFilenames == [a, b], "list dedup preserves order")
        check(found.observedAt == when && found.listMayHaveMore, "observation time and truncated window survive")
        let reopened = CarHotspotSyncQueueStore(directory: root)
        let persisted = try reopened.entry(for: "account-a-car-a")
        check(persisted == found, "pending survives process/store reconstruction")
        let different = try reopened.entry(for: "account-b-car-a")
        check(different.observedAt == nil, "account isolation")
        let otherCar = try reopened.entry(for: "account-a-car-b")
        check(otherCar.pendingCount == 0, "vehicle isolation")
        let settled = try reopened.settled(a, acknowledgements: 1, peer: "account-a-car-a")
        check(settled.pendingFilenames == [b] && settled.acknowledgementCount == 1, "one file settlement retains every other pending file")
        let repeated = try reopened.settled(a, acknowledgements: 1, peer: "account-a-car-a")
        check(repeated == settled, "repeated settlement is idempotent")
        let ackOnly = try reopened.settled(nil, acknowledgements: 0, peer: "account-a-car-a")
        check(ackOnly.pendingFilenames == [b], "ACK completion does not erase a download queue")
        let confirmedZero = try reopened.observe([], acknowledgements: 0, supported: true,
            listMayHaveMore: false, peer: "account-a-car-b", now: when)
        check(confirmedZero.observedAt != nil && confirmedZero.pendingCount == 0, "empty LIST is known zero")
        let retained = try reopened.entry(for: "account-a-car-a")
        check(retained.pendingFilenames == [b], "another peer LIST never overwrites this queue")
        let legacy = try reopened.observe([b], acknowledgements: 1, supported: false,
            listMayHaveMore: false, peer: "legacy")
        check(legacy.acknowledgementsSupported == false, "old server capability is explicit")
        for bad in ["../trip-1.gpx", "trip-.gpx", "trip-1--2.gpx", "trip-1.GPX", "trip-1.gpx\n", "trip-a.gpx"] {
            rejects("unsafe filename rejected: " + bad) {
                try reopened.observe([bad], acknowledgements: 0, supported: true, listMayHaveMore: false, peer: "bad")
            }
        }
        rejects("negative acknowledgement count rejected") {
            try reopened.settled(nil, acknowledgements: -1, peer: "bad")
        }
        rejects("oversized list rejected") {
            try reopened.observe(Array(repeating: a, count: 4097), acknowledgements: 0,
                supported: true, listMayHaveMore: false, peer: "bad")
        }
        let unchanged = try reopened.entry(for: "account-a-car-a")
        check(unchanged == retained, "validation failures keep the existing archive intact")
        check(CarHotspotSyncRetryPolicy.delay(afterFailures: 1) == 2, "first interruption waits 2 seconds")
        check(CarHotspotSyncRetryPolicy.delay(afterFailures: 2) == 5, "second interruption waits 5 seconds")
        check(CarHotspotSyncRetryPolicy.delay(afterFailures: 3) == 15, "third interruption waits 15 seconds")
        check(CarHotspotSyncRetryPolicy.delay(afterFailures: 4) == nil, "automatic retries have a finite budget")
        check(CarHotspotSyncRetryPolicy.delay(afterFailures: 0) == nil, "invalid retry count is not scheduled")
        let file = root.appendingPathComponent("pending-v1.json")
        try Data("broken archive".utf8).write(to: file, options: .atomic)
        rejects("corrupt queue fails closed without an empty success") { _ = try reopened.entry(for: "account-a-car-a") }
        rejects("corrupt queue is not silently overwritten") {
            try reopened.observe([], acknowledgements: 0, supported: true, listMayHaveMore: false, peer: "new")
        }
        print("CarHotspotSyncQueueChecks passed: \(checks)")
    }
}
