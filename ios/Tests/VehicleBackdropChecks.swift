import CoreGraphics
import Foundation
import ImageIO
import UniformTypeIdentifiers

@main
struct VehicleBackdropChecks {
    static func main() throws {
        let invalid = Data("not an image".utf8)
        do {
            _ = try VehicleBackdropStore.prepare(invalid)
            fatalError("Malformed input must not become a background")
        } catch VehicleBackdropStore.BackdropError.invalidImage {}

        let original = makeRotatedJPEG()
        let originalProperties = properties(original)
        precondition(originalProperties[kCGImagePropertyOrientation as String] as? Int == 6)
        precondition(originalProperties[kCGImagePropertyGPSDictionary as String] != nil)

        let prepared = try VehicleBackdropStore.prepare(original)
        let normalized = properties(prepared)
        precondition(normalized[kCGImagePropertyPixelWidth as String] as? Int == 900)
        precondition(normalized[kCGImagePropertyPixelHeight as String] as? Int == 1800)
        precondition((normalized[kCGImagePropertyOrientation as String] as? Int ?? 1) == 1)
        precondition(normalized[kCGImagePropertyGPSDictionary as String] == nil)

        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString, isDirectory: true)
        defer { try? FileManager.default.removeItem(at: root) }
        let file = root.appendingPathComponent("VehicleBackdrop", isDirectory: true).appendingPathComponent("vehicle.jpg")
        precondition(VehicleBackdropStore.load(from: file) == nil)
        try VehicleBackdropStore.write(prepared, to: file)
        precondition(VehicleBackdropStore.load(from: file) == prepared)
        do {
            try VehicleBackdropStore.write(invalid, to: file)
            fatalError("Malformed replacement must not overwrite the current background")
        } catch VehicleBackdropStore.BackdropError.invalidImage {}
        precondition(VehicleBackdropStore.load(from: file) == prepared)
        try invalid.write(to: file, options: .atomic)
        precondition(VehicleBackdropStore.load(from: file) == nil)
        try VehicleBackdropStore.remove(from: file)
        try VehicleBackdropStore.remove(from: file)
        precondition(!FileManager.default.fileExists(atPath: file.path))
        print("Vehicle backdrop orientation, downsampling, metadata stripping and local storage checks passed")
    }

    static func makeRotatedJPEG() -> Data {
        let width = 2400, height = 1200
        let context = CGContext(data: nil, width: width, height: height, bitsPerComponent: 8, bytesPerRow: width * 4,
                                space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue)!
        context.setFillColor(red: 0.1, green: 0.45, blue: 0.82, alpha: 1)
        context.fill(CGRect(x: 0, y: 0, width: width, height: height))
        let data = NSMutableData()
        let destination = CGImageDestinationCreateWithData(data as CFMutableData, UTType.jpeg.identifier as CFString, 1, nil)!
        let options: [CFString: Any] = [
            kCGImagePropertyOrientation: 6,
            kCGImagePropertyGPSDictionary: [kCGImagePropertyGPSLatitude: 10.0, kCGImagePropertyGPSLatitudeRef: "N",
                                           kCGImagePropertyGPSLongitude: 10.0, kCGImagePropertyGPSLongitudeRef: "E"]
        ]
        CGImageDestinationAddImage(destination, context.makeImage()!, options as CFDictionary)
        precondition(CGImageDestinationFinalize(destination))
        return data as Data
    }

    static func properties(_ imageData: Data) -> [String: Any] {
        let source = CGImageSourceCreateWithData(imageData as CFData, nil)!
        return CGImageSourceCopyPropertiesAtIndex(source, 0, nil)! as! [String: Any]
    }
}
