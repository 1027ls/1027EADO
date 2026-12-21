import Foundation
import ImageIO
import UniformTypeIdentifiers

/// A single local-only copy. The photo library and original asset are never modified.
enum VehicleBackdropStore {
    enum BackdropError: LocalizedError {
        case invalidImage
        case oversizedImage
        case encodingFailed
        case storageUnavailable

        var errorDescription: String? {
            switch self {
            case .invalidImage: "无法读取这张图片，请换一张试试。"
            case .oversizedImage: "这张图片过大，请选择尺寸较小的图片。"
            case .encodingFailed: "无法生成背景图片，请换一张试试。"
            case .storageUnavailable: "暂时无法访问本机背景存储。"
            }
        }
    }

    private static let maxInputBytes = 60 * 1024 * 1024
    private static let maxPreparedBytes = 6 * 1024 * 1024
    private static let maxPreviewDimension = 1800
    private static let maxInputPixels = 120_000_000

    static func load(from url: URL? = nil) -> Data? {
        guard let file = url ?? defaultURL(),
              let size = try? file.resourceValues(forKeys: [.fileSizeKey]).fileSize,
              size > 0, size <= maxPreparedBytes,
              let data = try? Data(contentsOf: file, options: .mappedIfSafe),
              isPreparedJPEG(data) else { return nil }
        return data
    }

    static func prepare(_ data: Data) throws -> Data {
        guard data.count <= maxInputBytes else { throw BackdropError.oversizedImage }
        guard let source = imageSource(data), let size = dimensions(of: source) else {
            throw BackdropError.invalidImage
        }
        guard size.width <= 32_768, size.height <= 32_768,
              size.width <= maxInputPixels / size.height else {
            throw BackdropError.oversizedImage
        }
        let options: [CFString: Any] = [
            kCGImageSourceCreateThumbnailFromImageAlways: true,
            kCGImageSourceCreateThumbnailWithTransform: true,
            kCGImageSourceThumbnailMaxPixelSize: maxPreviewDimension,
            kCGImageSourceShouldCacheImmediately: true
        ]
        guard let image = CGImageSourceCreateThumbnailAtIndex(source, 0, options as CFDictionary),
              CGImageSourceGetStatusAtIndex(source, 0) == .statusComplete else {
            throw BackdropError.invalidImage
        }
        let bytes = NSMutableData()
        guard let destination = CGImageDestinationCreateWithData(bytes as CFMutableData, UTType.jpeg.identifier as CFString, 1, nil) else {
            throw BackdropError.encodingFailed
        }
        // Encode pixels only. EXIF (including GPS) and the original file's other metadata are not copied.
        CGImageDestinationAddImage(destination, image, [kCGImageDestinationLossyCompressionQuality: 0.86] as CFDictionary)
        guard CGImageDestinationFinalize(destination), bytes.length <= maxPreparedBytes else {
            throw BackdropError.encodingFailed
        }
        return bytes as Data
    }

    static func write(_ jpeg: Data, to url: URL? = nil) throws {
        guard isPreparedJPEG(jpeg) else { throw BackdropError.invalidImage }
        guard let file = url ?? defaultURL() else { throw BackdropError.storageUnavailable }
        var directory = file.deletingLastPathComponent()
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)

        #if os(iOS)
        if url == nil {
            var values = URLResourceValues()
            values.isExcludedFromBackup = true
            try directory.setResourceValues(values)
        }
        try jpeg.write(to: file, options: [.atomic, .completeFileProtection])
        #else
        try jpeg.write(to: file, options: .atomic)
        #endif
    }

    static func remove(from url: URL? = nil) throws {
        guard let file = url ?? defaultURL() else { throw BackdropError.storageUnavailable }
        do {
            try FileManager.default.removeItem(at: file)
        } catch let error as CocoaError where error.code == .fileNoSuchFile {
            // Restoring the default background is idempotent.
        }
    }

    private static func defaultURL() -> URL? {
        let root = try? FileManager.default.url(for: .applicationSupportDirectory, in: .userDomainMask,
                                                appropriateFor: nil, create: false)
        return root?.appendingPathComponent("VehicleBackdrop", isDirectory: true)
            .appendingPathComponent("vehicle-background.jpg")
    }

    private static func imageSource(_ data: Data) -> CGImageSource? {
        guard !data.isEmpty else { return nil }
        return CGImageSourceCreateWithData(data as CFData, [kCGImageSourceShouldCache: false] as CFDictionary)
    }

    private static func dimensions(of source: CGImageSource) -> (width: Int, height: Int)? {
        guard let properties = CGImageSourceCopyPropertiesAtIndex(source, 0, nil) as? [String: Any],
              let width = properties[kCGImagePropertyPixelWidth as String] as? Int, width > 0,
              let height = properties[kCGImagePropertyPixelHeight as String] as? Int, height > 0 else {
            return nil
        }
        return (width, height)
    }

    private static func isPreparedJPEG(_ data: Data) -> Bool {
        guard data.count <= maxPreparedBytes, let source = imageSource(data), CGImageSourceGetCount(source) == 1,
              let type = CGImageSourceGetType(source), type as String == UTType.jpeg.identifier,
              let size = dimensions(of: source) else { return false }
        return max(size.width, size.height) <= maxPreviewDimension
            && CGImageSourceGetStatusAtIndex(source, 0) == .statusComplete
    }
}
