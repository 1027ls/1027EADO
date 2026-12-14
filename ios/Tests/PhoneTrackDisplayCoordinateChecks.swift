import Foundation

// Standalone offline test:
// swiftc SuisuiChangan/Core/PhoneTrackDisplayCoordinates.swift Tests/PhoneTrackDisplayCoordinateChecks.swift -o <output>
@main
enum PhoneTrackDisplayCoordinateChecks {
    static func main() {
        // Generic public city reference points; never a saved user location.
        let shijiazhuang = (latitude: 38.0428, longitude: 114.5149)
        precondition(PhoneTrackDisplayCoordinates.canAlign(latitude: shijiazhuang.latitude, longitude: shijiazhuang.longitude))
        let city = PhoneTrackDisplayCoordinates.aligned(latitude: shijiazhuang.latitude, longitude: shijiazhuang.longitude)
        precondition((0.004...0.008).contains(city.longitude - shijiazhuang.longitude))
        precondition(abs(city.latitude - shijiazhuang.latitude) < 0.003)

        // Widely used WGS-84 sample at Tiananmen, to regression-check the math.
        let beijing = PhoneTrackDisplayCoordinates.aligned(latitude: 39.908823, longitude: 116.397470)
        precondition(abs(beijing.latitude - 39.9102265) < 0.000002)
        precondition(abs(beijing.longitude - 116.4037136) < 0.000002)
        for (latitude, longitude) in [(31.2304, 121.4737), (30.5728, 104.0668), (23.1291, 113.2644)] {
            precondition(PhoneTrackDisplayCoordinates.canAlign(latitude: latitude, longitude: longitude))
        }

        // Tokyo, Seoul, Taipei, Hong Kong close to the edge, and invalid/global coordinates.
        for (latitude, longitude) in [(35.6762, 139.6503), (37.5665, 126.9780), (25.0330, 121.5654),
                                      (22.3193, 114.1694), (51.5072, -0.1276), (0, 0), (91, 114.5), (38, 181)] {
            precondition(!PhoneTrackDisplayCoordinates.canAlign(latitude: latitude, longitude: longitude))
            let raw = PhoneTrackDisplayCoordinates.aligned(latitude: latitude, longitude: longitude)
            precondition(raw.latitude == latitude && raw.longitude == longitude)
        }
        let invalid = PhoneTrackDisplayCoordinates.aligned(latitude: .nan, longitude: .infinity)
        precondition(invalid.latitude.isNaN && invalid.longitude == .infinity)
        print("Phone track display: Shijiazhuang alignment, reference conversion, and raw coordinates outside the supported region passed")
    }
}
