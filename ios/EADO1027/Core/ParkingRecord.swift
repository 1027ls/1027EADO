import Foundation

struct ParkingPoint: Codable, Equatable {
    let latitude: Double
    let longitude: Double
    let accuracy: Double

    var isValid: Bool {
        latitude.isFinite && longitude.isFinite && accuracy.isFinite
            && (-90...90).contains(latitude) && (-180...180).contains(longitude)
            && (latitude != 0 || longitude != 0) && accuracy >= 0
    }

    func walkingURL(place: String) -> URL? {
        // A vague fix is useful as a clue, but not as a walking destination.
        guard isValid, accuracy <= 100 else { return nil }
        var components = URLComponents()
        components.scheme = "iosamap"
        components.host = "path"
        components.queryItems = [
            URLQueryItem(name: "sourceApplication", value: "1027EADO"),
            URLQueryItem(name: "dlat", value: String(latitude)),
            URLQueryItem(name: "dlon", value: String(longitude)),
            URLQueryItem(name: "dname", value: place),
            URLQueryItem(name: "dev", value: "1"), // Core Location gives unshifted coordinates.
            URLQueryItem(name: "t", value: "2") // Walking; omitting start uses current location.
        ]
        return components.url
    }
}

struct ParkingReminder: Codable, Equatable {
    let expiresAt: Date
    let leadMinutes: Int

    var fireAt: Date { expiresAt.addingTimeInterval(-Double(leadMinutes) * 60) }
}

struct ParkingRecord: Codable, Equatable {
    static let notificationPrefix = "com.1027eado.parking.reminder."

    let id: UUID
    let parkedAt: Date
    let garage: String
    let floor: String
    let spot: String
    let point: ParkingPoint?
    let photoJPEG: Data?
    let reminder: ParkingReminder?

    var summary: String {
        let place = [garage, floor, spot]
            .map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
            .filter { !$0.isEmpty }
            .joined(separator: " · ")
        if !place.isEmpty { return place }
        return point?.isValid == true ? "已记录停车位置" : "停车中"
    }

    var notificationID: String { Self.notificationPrefix + id.uuidString }
}

struct ParkingStore {
    static let summaryKey = "parking.active.summary"

    private let defaults: UserDefaults
    private let directory: URL?

    init(defaults: UserDefaults = .standard, directory: URL? = nil) {
        self.defaults = defaults
        self.directory = directory
    }

    func load() throws -> ParkingRecord? {
        let file = try recordURL(createDirectory: false)
        let record: ParkingRecord
        do {
            record = try JSONDecoder().decode(ParkingRecord.self, from: Data(contentsOf: file))
        } catch CocoaError.fileReadNoSuchFile {
            defaults.removeObject(forKey: Self.summaryKey)
            return nil
        }
        defaults.set(record.summary, forKey: Self.summaryKey)
        return record
    }

    func save(_ record: ParkingRecord) throws {
        let file = try recordURL(createDirectory: true)
        let data = try JSONEncoder().encode(record)
        #if os(iOS)
        try data.write(to: file, options: [.atomic, .completeFileProtection])
        #else
        try data.write(to: file, options: .atomic)
        #endif
        defaults.set(record.summary, forKey: Self.summaryKey)
    }

    func clear() throws {
        let file = try recordURL(createDirectory: false)
        do {
            try FileManager.default.removeItem(at: file)
        } catch CocoaError.fileNoSuchFile {
            // An already missing record is equivalent to having ended parking.
        }
        defaults.removeObject(forKey: Self.summaryKey)
    }

    private func recordURL(createDirectory: Bool) throws -> URL {
        var directoryURL: URL
        if let directory {
            directoryURL = directory
        } else {
            guard let appSupport = FileManager.default.urls(
                for: .applicationSupportDirectory, in: .userDomainMask
            ).first else { throw CocoaError(.fileNoSuchFile) }
            directoryURL = appSupport.appendingPathComponent("ParkingAssistant", isDirectory: true)
        }
        if createDirectory {
            try FileManager.default.createDirectory(at: directoryURL, withIntermediateDirectories: true)
            var values = URLResourceValues()
            values.isExcludedFromBackup = true
            try? directoryURL.setResourceValues(values)
        }
        return directoryURL.appendingPathComponent("active.json")
    }
}
