import Foundation

@main
enum CarHotspotGPXChecks {
    private static let header = #"<?xml version="1.0" encoding="UTF-8"?>"#
    private static let root = #"<gpx version="1.1" creator="1027EADO" xmlns="http://www.topografix.com/GPX/1/1">"#
    private static let filename = "trip-1796097600000-1.gpx"

    static func main() throws {
        let first = point("2026-12-01T04:00:00.000Z", longitude: "114.0")
        let second = point("2026-12-01T04:00:30.000Z", longitude: "114.003")
        let third = point("2026-12-01T04:02:02.123Z", longitude: "114.010")
        let fourth = point("2026-12-01T04:02:45.050Z", longitude: "114.013")
        let data = document(segment(first + second) + segment(third + fourth))
        let track = try parse(data)
        precondition(track.onboardFilename == filename && track.vehicleScope == "car-test")
        precondition(track.completion == nil && track.officialTripID == nil && track.historyLinkKey == nil)
        precondition(!track.needsArchiveSync)
        precondition(track.points.count == 4 && track.segments.map(\.count) == [2, 2])
        precondition(track.startedAt == track.points.first?.timestamp && track.endedAt == track.points.last?.timestamp)
        precondition(abs(track.endedAt.timeIntervalSince(track.startedAt) - 165.05) <= 0.001)
        precondition(abs(track.distanceKilometers - 0.52) <= 0.03) // No straight shortcut across the GPS gap.
        precondition(track.linking(to: "history:official-test").onboardFilename == filename)

        reject(document(segment(first) + segment(second + third + fourth)))  // Spurious 30-second break.
        reject(document(segment(first + second + third + fourth)))            // Missing >90-second break.
        reject(document(segment(second + first)))                             // Reversed timestamps.
        reject(document(segment(first + first)))                              // Duplicate timestamps.
        reject(document(segment(first)))                                      // No renderable track.
        reject(document(segment(first) + segment(third)))                     // Two disconnected singletons.
        reject(document(segment(first + point("2026-02-30T00:00:15.001Z", longitude: "114.005"))))
        reject(document(segment(first + point("2026-12-01T04:00:30.000Z", longitude: "NaN"))))
        reject(document(segment(first + point("2026-12-01T04:00:30.000Z", longitude: "180.01"))))
        reject(document(segment(first + second), alteredRoot: root.replacingOccurrences(of: "GPX/1/1", with: "GPX/1/0")))
        reject(document(segment(first + second), prefix: #"<!DOCTYPE gpx [<!ENTITY secret SYSTEM "file:///etc/passwd">]>"#))
        reject(document(segment(first + second), prefix: #"<?xml version="1.0" encoding="UTF-7"?>"#))
        reject(document(segment(first + second), prefix: #"<?evil href="file:///etc/passwd"?>"#))
        reject(Data(repeating: 65, count: 8 * 1_024 * 1_024 + 1))
        reject(data, filename: "../\(filename)")
        reject(data, filename: filename + "\n")
        print("Car GPX: WGS84, strict XML, actual fix times, break-safe map, and source metadata passed")
    }

    private static func point(_ stamp: String, longitude: String) -> String {
        "<trkpt lat=\"38.0\" lon=\"\(longitude)\"><time>\(stamp)</time></trkpt>"
    }

    private static func segment(_ points: String) -> String { "<trkseg>\(points)</trkseg>" }

    private static func document(_ tracks: String, alteredRoot: String? = nil, prefix: String? = nil) -> Data {
        Data("\(prefix ?? header)\n\(alteredRoot ?? root)\n<trk>\(tracks)</trk>\n</gpx>\n".utf8)
    }

    private static func parse(_ data: Data, filename: String = filename) throws -> PhoneTripTrack {
        try CarHotspotGPX.decode(data, filename: filename, vehicleScope: "car-test")
    }

    private static func reject(_ data: Data, filename: String = filename) {
        do {
            _ = try parse(data, filename: filename)
            preconditionFailure("Unexpectedly accepted invalid GPX")
        } catch is CarHotspotGPX.Failure {
            return
        } catch {
            preconditionFailure("Unexpected parser failure: \(error)")
        }
    }
}
