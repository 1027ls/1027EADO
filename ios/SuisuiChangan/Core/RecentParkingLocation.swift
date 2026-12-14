import Foundation

/// A last recorded point from a successfully persisted onboard GPX, never an
/// official journey address, the phone's current position, or an ignition claim.
struct RecentParkingLocation: Codable, Equatable {
    let vehicleScope: String
    let sourceTrackID: UUID
    let onboardFilename: String
    let point: PhoneTrackPoint

    var recordedAt: Date { point.timestamp }
    var isValid: Bool {
        !vehicleScope.isEmpty && !onboardFilename.isEmpty && point.isUsable
    }

    static func latest(in persistedTracks: [PhoneTripTrack], vehicleScope: String) -> RecentParkingLocation? {
        guard !vehicleScope.isEmpty else { return nil }
        return persistedTracks.compactMap { track -> RecentParkingLocation? in
            guard track.vehicleScope == vehicleScope,
                  let filename = track.onboardFilename, !filename.isEmpty else { return nil }
            let segments = track.segments
            guard let last = segments.last?.last, segments.contains(where: { $0.count >= 2 }) else { return nil }
            return RecentParkingLocation(vehicleScope: vehicleScope, sourceTrackID: track.id,
                                         onboardFilename: filename, point: last)
        }.max { left, right in
            if left.recordedAt != right.recordedAt { return left.recordedAt < right.recordedAt }
            return left.onboardFilename < right.onboardFilename
        }
    }

    var amapAppURL: URL? {
        guard isValid else { return nil }
        var components = URLComponents()
        components.scheme = "iosamap"
        components.host = "viewMap"
        components.queryItems = [
            URLQueryItem(name: "sourceApplication", value: "1027EADO"),
            URLQueryItem(name: "poiname", value: "最近停车点"),
            URLQueryItem(name: "lat", value: String(point.latitude)),
            URLQueryItem(name: "lon", value: String(point.longitude)),
            URLQueryItem(name: "dev", value: "1")
        ]
        return components.url
    }

    var amapWebURL: URL? {
        guard isValid else { return nil }
        var components = URLComponents()
        components.scheme = "https"
        components.host = "uri.amap.com"
        components.path = "/marker"
        components.queryItems = [
            URLQueryItem(name: "position", value: "\(point.longitude),\(point.latitude)"),
            URLQueryItem(name: "name", value: "最近停车点"),
            URLQueryItem(name: "src", value: "1027EADO"),
            URLQueryItem(name: "coordinate", value: "wgs84"),
            URLQueryItem(name: "callnative", value: "0")
        ]
        return components.url
    }
}

/// Separate from the manually entered ParkingStore. Routes already have their
/// own durable copy; this small, per-vehicle cache also survives route cleanup.
struct RecentParkingLocationStore {
    private struct Archive: Codable {
        var schema = 1
        var vehicles: [String: RecentParkingLocation] = [:]
    }

    private let directory: URL?
    init(directory: URL? = nil) { self.directory = directory }

    func load(vehicleScope: String) throws -> RecentParkingLocation? {
        guard !vehicleScope.isEmpty else { return nil }
        return try readArchive().vehicles[vehicleScope]
    }

    /// Only call with recordings published after PhoneTrackStore.save succeeded.
    /// Historical retransfers and an empty/deleted route list never move the last
    /// parking point backwards or invent a replacement point.
    @discardableResult
    func update(fromPersisted tracks: [PhoneTripTrack], vehicleScope: String) throws -> RecentParkingLocation? {
        guard !vehicleScope.isEmpty else { return nil }
        var archive = try readArchive()
        let previous = archive.vehicles[vehicleScope]
        guard let candidate = RecentParkingLocation.latest(in: tracks, vehicleScope: vehicleScope),
              previous == nil || candidate.recordedAt > previous!.recordedAt else { return previous }
        archive.vehicles[vehicleScope] = candidate
        let file = try recordURL(createDirectory: true)
        let data = try JSONEncoder().encode(archive)
        #if os(iOS)
        try data.write(to: file, options: [.atomic, .completeFileProtection])
        #else
        try data.write(to: file, options: .atomic)
        #endif
        return candidate
    }

    private func readArchive() throws -> Archive {
        let file = try recordURL(createDirectory: false)
        let archive: Archive
        do { archive = try JSONDecoder().decode(Archive.self, from: Data(contentsOf: file)) }
        catch CocoaError.fileReadNoSuchFile { return Archive() }
        guard archive.schema == 1,
              archive.vehicles.allSatisfy({ key, value in key == value.vehicleScope && value.isValid }) else {
            throw CocoaError(.fileReadCorruptFile)
        }
        return archive
    }

    private func recordURL(createDirectory: Bool) throws -> URL {
        let folder: URL
        if let directory { folder = directory }
        else {
            guard let support = FileManager.default.urls(for: .applicationSupportDirectory,
                                                        in: .userDomainMask).first else {
                throw CocoaError(.fileNoSuchFile)
            }
            folder = support.appendingPathComponent("OnboardParking", isDirectory: true)
        }
        if createDirectory {
            try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
            var excluded = folder
            var values = URLResourceValues()
            values.isExcludedFromBackup = true
            try? excluded.setResourceValues(values)
        }
        return folder.appendingPathComponent("recent-v1.json")
    }
}
