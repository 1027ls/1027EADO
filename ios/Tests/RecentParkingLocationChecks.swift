import Foundation

@main
enum RecentParkingLocationChecks {
    private static var checks = 0
    static func main() throws {
        let time = Date(timeIntervalSince1970: 1_796_000_000)
        func track(_ seconds: Double, scope: String = "car-a", onboard: Bool = true,
                   endPadding: Double = 0, invalidLast: Bool = false) -> PhoneTripTrack {
            let points = [
                PhoneTrackPoint(latitude: 38.042, longitude: 114.514, timestamp: time.addingTimeInterval(seconds), horizontalAccuracy: 10),
                PhoneTrackPoint(latitude: invalidLast ? 91 : 38.043, longitude: 114.515,
                                timestamp: time.addingTimeInterval(seconds + 60), horizontalAccuracy: 8)
            ]
            return PhoneTripTrack(startedAt: points[0].timestamp,
                                  endedAt: points[1].timestamp.addingTimeInterval(endPadding), points: points,
                                  vehicleScope: scope, onboardFilename: onboard ? "trip-\(Int(seconds + 1000)).gpx" : nil)
        }
        let old = track(0), latest = track(500, endPadding: 900)
        let candidates = [old, track(2000, onboard: false), track(3000, scope: "car-b"), latest]
        let chosen = try require(RecentParkingLocation.latest(in: candidates, vehicleScope: "car-a"))
        check(chosen.point == latest.points.last, "uses the actual onboard point without address replacement")
        check(chosen.recordedAt == time.addingTimeInterval(560), "time is the point timestamp, not delayed archive time")
        check(chosen.recordedAt != latest.endedAt, "archive delay cannot invent a later parking time")
        check(chosen.sourceTrackID == latest.id, "newer phone-only and other-car routes never win")
        check(RecentParkingLocation.latest(in: [], vehicleScope: "car-a") == nil, "no synthetic location for empty data")
        check(RecentParkingLocation.latest(in: candidates, vehicleScope: "") == nil, "missing vehicle does not mix records")
        check(RecentParkingLocation.latest(in: [track(0, invalidLast: true)], vehicleScope: "car-a") == nil,
              "invalid final point cannot become a parking location")
        let invalidTail = PhoneTrackPoint(latitude: 91, longitude: 114.515,
                                          timestamp: latest.endedAt, horizontalAccuracy: 8)
        let routeWithInvalidTail = PhoneTripTrack(startedAt: latest.startedAt, endedAt: latest.endedAt,
                                                  points: latest.points + [invalidTail], vehicleScope: latest.vehicleScope,
                                                  onboardFilename: latest.onboardFilename)
        check(RecentParkingLocation.latest(in: [routeWithInvalidTail], vehicleScope: "car-a")?.point == latest.points.last,
              "a bad last raw sample cannot displace the final valid map point")
        let linked = latest.linking(to: "official-trip-with-another-endpoint")
        check(RecentParkingLocation.latest(in: [linked], vehicleScope: "car-a")?.point == latest.points.last,
              "official history matching never overwrites recorded GPS")
        let app = try require(URLComponents(url: try require(chosen.amapAppURL), resolvingAgainstBaseURL: false))
        let web = try require(URLComponents(url: try require(chosen.amapWebURL), resolvingAgainstBaseURL: false))
        let appQuery = Dictionary(uniqueKeysWithValues: (app.queryItems ?? []).map { ($0.name, $0.value ?? "") })
        let webQuery = Dictionary(uniqueKeysWithValues: (web.queryItems ?? []).map { ($0.name, $0.value ?? "") })
        check(app.scheme == "iosamap" && app.host == "viewMap", "iOS opens the Amap marker route")
        check(appQuery["lat"] == "38.043" && appQuery["lon"] == "114.515" && appQuery["dev"] == "1",
              "Amap receives raw WGS-84 and converts it once")
        check(web.host == "uri.amap.com" && web.path == "/marker", "fallback opens the Amap web marker")
        check(webQuery["position"] == "114.515,38.043" && webQuery["coordinate"] == "wgs84",
              "web uses the same point, with the documented longitude-first order")
        check(webQuery["name"] == appQuery["poiname"] && webQuery["callnative"] == "0", "both markers label the same spot")
        let roundTrip = try JSONDecoder().decode(RecentParkingLocation.self, from: JSONEncoder().encode(chosen))
        check(roundTrip == chosen, "coordinates and point time survive persistence encoding")

        let directory = FileManager.default.temporaryDirectory.appendingPathComponent("RecentParkingChecks-\(UUID())")
        defer { try? FileManager.default.removeItem(at: directory) }
        let store = RecentParkingLocationStore(directory: directory)
        check(try store.load(vehicleScope: "car-a") == nil, "fresh store starts empty")
        let first = try store.update(fromPersisted: [old], vehicleScope: "car-a")
        check(first?.point == old.points.last, "first saved GPX supplies a durable parking location")
        let saved = try store.update(fromPersisted: candidates, vehicleScope: "car-a")
        check(saved == chosen, "newer successful route advances parking location")
        let restarted = RecentParkingLocationStore(directory: directory)
        check(try restarted.load(vehicleScope: "car-a") == chosen, "app restart retains the last parking point")
        check(try restarted.update(fromPersisted: [old], vehicleScope: "car-a") == chosen,
              "retrying an older GPX cannot move parking backwards")
        check(try restarted.update(fromPersisted: [], vehicleScope: "car-a") == chosen,
              "route cleanup does not delete the independent last parking location")
        let other = try restarted.update(fromPersisted: [track(900, scope: "car-b")], vehicleScope: "car-b")
        check(other?.vehicleScope == "car-b", "another car has its own parking record")
        check(try restarted.load(vehicleScope: "car-a") == chosen, "switching cars does not overwrite the first car")
        check(try restarted.load(vehicleScope: "car-c") == nil, "a new car cannot see another car's parking point")
        let file = directory.appendingPathComponent("recent-v1.json")
        let before = try Data(contentsOf: file)
        _ = try restarted.update(fromPersisted: candidates, vehicleScope: "car-a")
        check(try Data(contentsOf: file) == before, "identical publication does not rewrite the cache")
        try Data("broken parking archive".utf8).write(to: file, options: .atomic)
        do {
            _ = try restarted.update(fromPersisted: candidates, vehicleScope: "car-a")
            throw Failure.expectedError
        } catch Failure.expectedError { throw Failure.expectedError }
        catch { check(true, "corrupt archive is reported instead of silently overwriting it") }
        check(try Data(contentsOf: file) == Data("broken parking archive".utf8), "failed cache read preserves evidence")
        print("RecentParkingLocationChecks passed: \(checks) checks")
    }

    private enum Failure: Error { case missingValue, expectedError }
    private static func require<T>(_ value: T?) throws -> T {
        guard let value else { throw Failure.missingValue }; return value
    }
    private static func check(_ condition: Bool, _ message: String) {
        checks += 1
        precondition(condition, message)
    }
}
