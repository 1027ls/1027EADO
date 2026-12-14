import Foundation

/// Reads the small GPX dialect written by the 1027EADO head-unit recorder.
/// GPX timestamps describe GPS fixes, not the manufacturer's ignition or trip duration.
enum CarHotspotGPX {
    private static let maxBytes = 8 * 1_024 * 1_024
    private static let maxPoints = 48_000
    private static let namespace = "http://www.topografix.com/GPX/1/1"

    static func decode(_ data: Data, filename: String, vehicleScope: String) throws -> PhoneTripTrack {
        guard data.count <= maxBytes else { throw Failure.tooLarge }
        guard !vehicleScope.isEmpty, filename.utf8.count <= 48,
              filename.range(of: #"\Atrip-[0-9]+(?:-[0-9]+)?\.gpx\z"#,
                             options: .regularExpression) != nil,
              let xml = String(data: data, encoding: .utf8), !xml.isEmpty,
              !xml.contains("\0"), !xml.contains("<!"),
              !xml.hasPrefix("\u{feff}"),
              !xml.hasPrefix("<?xml") || xml.hasPrefix(#"<?xml version="1.0" encoding="UTF-8"?>"#)
        else { throw Failure.invalid }

        // A UTF-8 conversion above and the no-markup-declarations check reject internal DTDs too.
        let reader = Reader()
        let parser = XMLParser(data: data)
        parser.delegate = reader
        parser.shouldProcessNamespaces = true
        parser.shouldResolveExternalEntities = false
        let parsed = parser.parse()
        if let error = reader.error { throw error }
        guard parsed, reader.stack.isEmpty, reader.finished, reader.hasLine,
              let first = reader.points.first, let last = reader.points.last else { throw Failure.invalid }

        return PhoneTripTrack(startedAt: first.timestamp, endedAt: last.timestamp,
                              points: reader.points, vehicleScope: vehicleScope, onboardFilename: filename)
    }

    enum Failure: LocalizedError {
        case invalid, tooLarge

        var errorDescription: String? {
            switch self {
            case .invalid: "车机轨迹文件无效或没有足够的连续定位点。"
            case .tooLarge: "单条车机轨迹超过可导入的大小。"
            }
        }
    }

    private final class Reader: NSObject, XMLParserDelegate {
        enum Element: String { case gpx, trk, trkseg, trkpt, time }

        var stack: [Element] = []
        var points: [PhoneTrackPoint] = []
        var error: Failure?
        var finished = false
        var didStartTrack = false
        var hasLine = false
        private var segmentCount = 0
        private var coordinate: (Double, Double)?
        private var pointTime: Date?
        private var timestampText = ""
        private let dateFormatter: DateFormatter = {
            let formatter = DateFormatter()
            formatter.locale = Locale(identifier: "en_US_POSIX")
            formatter.calendar = Calendar(identifier: .gregorian)
            formatter.timeZone = TimeZone(secondsFromGMT: 0)
            formatter.dateFormat = "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'"
            formatter.isLenient = false
            return formatter
        }()

        func parser(_ parser: XMLParser, didStartElement elementName: String, namespaceURI: String?,
                    qualifiedName qName: String?, attributes attributeDict: [String: String]) {
            guard !finished, namespaceURI == CarHotspotGPX.namespace,
                  let element = Element(rawValue: elementName) else { fail(parser); return }
            switch (stack.last, element) {
            case (nil, .gpx):
                guard attributeDict["version"] == "1.1", attributeDict["creator"] == "1027EADO" else {
                    fail(parser); return
                }
            case (.gpx, .trk):
                guard !didStartTrack else { fail(parser); return }
                didStartTrack = true
            case (.trk, .trkseg):
                segmentCount = 0
            case (.trkseg, .trkpt):
                guard points.count < CarHotspotGPX.maxPoints else { fail(parser, .tooLarge); return }
                guard let latitude = attributeDict["lat"].flatMap(Double.init),
                      let longitude = attributeDict["lon"].flatMap(Double.init) else { fail(parser); return }
                coordinate = (latitude, longitude)
                pointTime = nil
            case (.trkpt, .time):
                guard pointTime == nil else { fail(parser); return }
                timestampText = ""
            default:
                fail(parser)
                return
            }
            stack.append(element)
        }

        func parser(_ parser: XMLParser, foundCharacters string: String) {
            if stack.last == .time {
                guard timestampText.utf8.count + string.utf8.count <= 24 else { fail(parser); return }
                timestampText += string
            } else if string.utf8.contains(where: { $0 != 9 && $0 != 10 && $0 != 13 && $0 != 32 }) {
                fail(parser)
            }
        }

        func parser(_ parser: XMLParser, didEndElement elementName: String, namespaceURI: String?,
                    qualifiedName qName: String?) {
            guard let element = stack.popLast(), element.rawValue == elementName else { fail(parser); return }
            switch element {
            case .time:
                guard timestampText.utf8.count == 24,
                      let timestamp = dateFormatter.date(from: timestampText),
                      timestamp.timeIntervalSince1970 > 0,
                      dateFormatter.string(from: timestamp) == timestampText else { fail(parser); return }
                pointTime = timestamp
            case .trkpt:
                guard let (latitude, longitude) = coordinate, let timestamp = pointTime else { fail(parser); return }
                let point = PhoneTrackPoint(latitude: latitude, longitude: longitude, timestamp: timestamp,
                                            horizontalAccuracy: 0)
                guard point.isUsable else { fail(parser); return }
                if let previous = points.last {
                    let elapsed = timestamp.timeIntervalSince(previous.timestamp)
                    // PhoneTripTrack reconstructs the recorder's explicit boundaries from times.
                    // Reject a mismatch rather than drawing a line across two distinct segments.
                    guard elapsed > 0, (segmentCount == 0) == (elapsed > PhoneTripTrack.gapSeconds) else {
                        fail(parser); return
                    }
                }
                points.append(point)
                segmentCount += 1
            case .trkseg:
                guard segmentCount > 0 else { fail(parser); return }
                if segmentCount > 1 { hasLine = true }
            case .trk:
                guard !points.isEmpty else { fail(parser); return }
            case .gpx:
                finished = true
            }
        }

        func parser(_ parser: XMLParser, foundProcessingInstructionWithTarget target: String, data: String?) {
            fail(parser)
        }

        func parser(_ parser: XMLParser, resolveExternalEntityName name: String, systemID: String?) -> Data? {
            fail(parser)
            return nil
        }

        private func fail(_ parser: XMLParser, _ failure: Failure = .invalid) {
            if error == nil { error = failure }
            parser.abortParsing()
        }
    }
}
