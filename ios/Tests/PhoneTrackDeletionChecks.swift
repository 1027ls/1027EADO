import Foundation

@main
enum PhoneTrackDeletionChecks {
    static func main() throws {
        let root = FileManager.default.temporaryDirectory
            .appendingPathComponent("PhoneTrackDeletionChecks-" + UUID().uuidString, isDirectory: true)
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: root) }
        let archive = root.appendingPathComponent("trips.json")
        let store = PhoneTrackStore(directory: root)
        let base = Date(timeIntervalSince1970: 1_800_000_000)
        let finish = base.addingTimeInterval(80)
        let points = [PhoneTrackPoint(latitude: 38, longitude: 114, timestamp: base, horizontalAccuracy: 4),
                      PhoneTrackPoint(latitude: 38.001, longitude: 114, timestamp: finish, horizontalAccuracy: 4)]
        func track(_ scope: String? = nil, _ filename: String? = nil, _ link: String? = nil) -> PhoneTripTrack {
            PhoneTripTrack(startedAt: base, endedAt: finish, points: points, vehicleScope: scope,
                           historyLinkKey: link, onboardFilename: filename)
        }
        let old = "trip-1800000000000.gpx"
        let a = track("vehicle-a", old, "history:parked")
        let duplicate = track("vehicle-a", old)
        let other = track("vehicle-b", old, "history:other")
        let next = track("vehicle-a", "trip-1800000080000-2.gpx")
        let onPhone = track("vehicle-a")
        let unscoped = track(nil, "trip-1800000100000.gpx")
        let malformedTrack = track("vehicle-a", "../private.gpx")
        let unsupportedScope = track("../invalid", "trip-1800000200000.gpx")
        let rows = [a, duplicate, other, onPhone, unscoped, malformedTrack, unsupportedScope]
        let empty = try store.load()
        precondition(empty.isEmpty)

        // Fixtures written in the old array format are still read, without implicit migration.
        let legacy = try JSONEncoder().encode(rows)
        try legacy.write(to: archive)
        let legacyRead = try store.load()
        let legacyIgnored = try store.ignoredOnboardFilenames(for: "vehicle-a")
        let afterRead = try Data(contentsOf: archive)
        precondition(legacyRead == rows && legacyIgnored.isEmpty && afterRead == legacy)
        let noChange = try store.delete([UUID()])
        let afterUnknown = try Data(contentsOf: archive)
        precondition(noChange == rows && afterUnknown == legacy)

        let official = TripRecord(id: "parked", historyID: "parked", startedAt: base, endedAt: finish,
                                  distance: 1.2, reportedMinutes: 3, reportedAverageFuel: nil, fuelUsedLiters: nil,
                                  startAddress: nil, endAddress: nil, averageSpeedKmh: nil, confirmedFlameoutAt: nil)
        try store.saveTripHistoryCache([official], scope: "official-cache-scope")
        let remaining = try store.delete([a.id, onPhone.id, unscoped.id, malformedTrack.id, unsupportedScope.id])
        let ignoredA = try store.ignoredOnboardFilenames(for: "vehicle-a")
        let ignoredB = try store.ignoredOnboardFilenames(for: "vehicle-b")
        let ignoredInvalidScope = try store.ignoredOnboardFilenames(for: "../invalid")
        let unchangedOfficial = try store.loadTripHistoryCache(scope: "official-cache-scope")
        precondition(remaining == [other] && ignoredA == [old] && ignoredB.isEmpty && ignoredInvalidScope.isEmpty)
        precondition(unchangedOfficial == [official])

        // A stale save/sync cannot resurrect a removed imported route, but same name
        // from another bound vehicle and newer recordings may still be saved.
        let relaunched = PhoneTrackStore(directory: root)
        try relaunched.save([a, duplicate, next, other])
        let filtered = try relaunched.load()
        let preserved = try relaunched.ignoredOnboardFilenames(for: "vehicle-a")
        precondition(filtered == [next, other] && preserved == [old])
        let deletingLast = try relaunched.delete([next.id, other.id])
        let stillIgnored = try relaunched.ignoredOnboardFilenames(for: "vehicle-a")
        let nowIgnoredOther = try relaunched.ignoredOnboardFilenames(for: "vehicle-b")
        precondition(deletingLast.isEmpty && stillIgnored == [old, "trip-1800000080000-2.gpx"] && nowIgnoredOther == [old])

        // Broken or newer archive schema must never silently overwrite the original bytes.
        for malformed in [#"{"version":3,"tracks":[],"ignoredOnboard":{}}"#,
                          #"{"version":2,"tracks":[],"ignoredOnboard":{"vehicle-a":["../outside.gpx"]}}"#,
                          #"[{"points":"broken"}]"#] {
            let bytes = Data(malformed.utf8)
            try bytes.write(to: archive)
            for mutation in [{ try relaunched.save([other]) }, { _ = try relaunched.delete([other.id]) }] {
                do { try mutation(); preconditionFailure("Corrupt archive unexpectedly overwritten") }
                catch is DecodingError { }
            }
            let untouched = try Data(contentsOf: archive)
            precondition(untouched == bytes)
        }
        print("Phone track deletion: legacy migration, atomic deletions, vehicle-scoped exclusions, no resurrection, and fail-closed verified")
    }
}
