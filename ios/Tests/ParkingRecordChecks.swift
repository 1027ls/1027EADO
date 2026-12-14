import Foundation

@main
struct ParkingRecordChecks {
    static func main() throws {
        let point = ParkingPoint(latitude: 38.0428, longitude: 114.5149, accuracy: 10)
        let url = try unwrap(point.walkingURL(place: "停车位置 & 出口 2"))
        let components = try unwrap(URLComponents(url: url, resolvingAgainstBaseURL: false))
        assert(components.scheme == "iosamap" && components.host == "path")
        let query = Dictionary(uniqueKeysWithValues: (components.queryItems ?? []).map { ($0.name, $0.value) })
        assert(query["t"] == "2" && query["dev"] == "1")
        assert(query["dlat"] == "38.0428" && query["dlon"] == "114.5149")
        assert(query["dname"] == "停车位置 & 出口 2" && query["slat"] == nil)
        for invalid in [
            ParkingPoint(latitude: 0, longitude: 0, accuracy: 5),
            ParkingPoint(latitude: 91, longitude: 30, accuracy: 5),
            ParkingPoint(latitude: 20, longitude: .infinity, accuracy: 5),
            ParkingPoint(latitude: 38, longitude: 114, accuracy: -1)
        ] {
            assert(!invalid.isValid && invalid.walkingURL(place: "停车位置") == nil)
        }
        let coarse = ParkingPoint(latitude: 38, longitude: 114, accuracy: 1_000)
        assert(coarse.isValid && coarse.walkingURL(place: "停车位置") == nil)

        let defaultsName = "ParkingRecordChecks.\(UUID().uuidString)"
        let defaults = try unwrap(UserDefaults(suiteName: defaultsName))
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(defaultsName, isDirectory: true)
        defer {
            defaults.removePersistentDomain(forName: defaultsName)
            try? FileManager.default.removeItem(at: directory)
        }
        let store = ParkingStore(defaults: defaults, directory: directory)
        let empty = try store.load()
        assert(empty == nil)
        let parkedAt = Date(timeIntervalSince1970: 1_800_000_000)
        let reminder = ParkingReminder(expiresAt: parkedAt.addingTimeInterval(7_200), leadMinutes: 15)
        assert(reminder.fireAt.timeIntervalSince(parkedAt) == 6_300)
        let record = ParkingRecord(
            id: UUID(), parkedAt: parkedAt, garage: " 商场 ", floor: "B2", spot: "C128",
            point: point, photoJPEG: Data([0xFF, 0xD8, 0xFF, 0xD9]), reminder: reminder
        )
        let otherRecord = ParkingRecord(
            id: UUID(), parkedAt: parkedAt, garage: "", floor: "", spot: "",
            point: point, photoJPEG: nil, reminder: nil
        )
        assert(record.notificationID != otherRecord.notificationID)
        assert(record.summary == "商场 · B2 · C128" && otherRecord.summary == "已记录停车位置")
        try store.save(record)
        let restored = try store.load()
        assert(restored == record)
        assert(defaults.string(forKey: ParkingStore.summaryKey) == record.summary)

        let otherFile = directory.appendingPathComponent("unrelated.json")
        try Data([0xFF]).write(to: otherFile)
        try store.clear()
        let cleared = try store.load()
        assert(cleared == nil && defaults.string(forKey: ParkingStore.summaryKey) == nil)
        assert(FileManager.default.fileExists(atPath: otherFile.path))
        print("Parking checks passed: route, reminder math, persistence, and scoped cleanup")
    }

    private static func unwrap<T>(_ value: T?) throws -> T {
        guard let value else { throw CocoaError(.fileReadUnknown) }
        return value
    }
}
