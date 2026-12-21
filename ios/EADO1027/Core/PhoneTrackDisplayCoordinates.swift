import Foundation

/// Display-only, approximate WGS-84 → GCJ-02 for a domestic Gaode-backed map.
/// Keep every saved point, its accuracy, and derived trip mileage in WGS-84.
enum PhoneTrackDisplayCoordinates {
    private static let pi = Double.pi
    private static let semiMajorAxis = 6_378_245.0
    private static let eccentricitySquared = 0.00669342162296594323

    // An intentionally conservative inland display region, NOT a jurisdiction
    // boundary. Ambiguous frontier/coastal regions and islands keep raw GPS.
    // The regional gate is separate from the conversion math so we never
    // silently shift a nearby overseas point (e.g. Seoul or Taipei).
    private static let alignmentRegion: [(longitude: Double, latitude: Double)] = [
        (99.0, 29.0), (100.3, 25.4), (104.0, 23.8), (107.7, 23.4),
        (110.6, 21.7), (113.6, 22.6), (115.8, 23.3), (117.8, 24.7),
        (119.5, 26.6), (121.0, 28.7), (122.0, 31.4), (121.2, 33.7),
        (120.6, 35.0), (122.4, 36.8), (121.6, 37.8), (118.5, 38.8),
        (121.7, 40.0), (123.7, 40.9), (125.6, 42.3), (127.2, 44.5),
        (129.0, 46.1), (128.0, 48.1), (124.6, 48.3), (121.0, 46.7),
        (118.9, 44.7), (115.1, 43.1), (112.0, 42.0), (108.0, 41.3),
        (104.0, 39.6), (100.1, 37.1), (98.3, 33.4)
    ]

    static func canAlign(latitude: Double, longitude: Double) -> Bool {
        guard latitude.isFinite, longitude.isFinite,
              (21.7...48.3).contains(latitude), (98.3...129.0).contains(longitude) else { return false }

        var isInside = false
        var previous = alignmentRegion[alignmentRegion.count - 1]
        for current in alignmentRegion {
            if (current.latitude > latitude) != (previous.latitude > latitude) {
                let crossing = (previous.longitude - current.longitude)
                    * (latitude - current.latitude) / (previous.latitude - current.latitude)
                    + current.longitude
                if longitude < crossing { isInside.toggle() }
            }
            previous = current
        }
        return isInside
    }

    static func aligned(latitude: Double, longitude: Double) -> (latitude: Double, longitude: Double) {
        guard canAlign(latitude: latitude, longitude: longitude) else { return (latitude, longitude) }

        let x = longitude - 105
        let y = latitude - 35
        let latitudeRadians = latitude * pi / 180
        let sine = sin(latitudeRadians)
        let factor = 1 - eccentricitySquared * sine * sine
        let root = sqrt(factor)
        let latitudeScale = semiMajorAxis * (1 - eccentricitySquared) / (factor * root) * pi
        let longitudeScale = semiMajorAxis / root * cos(latitudeRadians) * pi
        return (
            latitude + latitudeOffset(x: x, y: y) * 180 / latitudeScale,
            longitude + longitudeOffset(x: x, y: y) * 180 / longitudeScale
        )
    }

    private static func latitudeOffset(x: Double, y: Double) -> Double {
        let polynomial = -100 + 2 * x + 3 * y + 0.2 * y * y + 0.1 * x * y + 0.2 * sqrt(abs(x))
        let fine = 20 * sin(6 * x * pi) + 20 * sin(2 * x * pi)
        let medium = 20 * sin(y * pi) + 40 * sin(y * pi / 3)
        let coarse = 160 * sin(y * pi / 12) + 320 * sin(y * pi / 30)
        return polynomial + (fine + medium + coarse) * 2 / 3
    }

    private static func longitudeOffset(x: Double, y: Double) -> Double {
        let polynomial = 300 + x + 2 * y + 0.1 * x * x + 0.1 * x * y + 0.1 * sqrt(abs(x))
        let fine = 20 * sin(6 * x * pi) + 20 * sin(2 * x * pi)
        let medium = 20 * sin(x * pi) + 40 * sin(x * pi / 3)
        let coarse = 150 * sin(x * pi / 12) + 300 * sin(x * pi / 30)
        return polynomial + (fine + medium + coarse) * 2 / 3
    }
}
