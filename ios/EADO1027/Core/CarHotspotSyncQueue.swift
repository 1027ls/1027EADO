import Foundation

/// Discovery bookkeeping only. Deletion authority remains the atomic route+SHA256 proof store.
struct CarHotspotSyncQueueEntry: Codable, Equatable {
    var pendingFilenames: [String] = []
    var acknowledgementCount = 0
    var observedAt: Date?
    var listMayHaveMore = false
    var acknowledgementsSupported: Bool?

    var pendingCount: Int { pendingFilenames.count }
}

struct CarHotspotSyncQueueStore {
    private struct Archive: Codable {
        var version = 1
        var peers: [String: CarHotspotSyncQueueEntry] = [:]
    }
    private let directory: URL?
    init(directory: URL? = nil) { self.directory = directory }

    func entry(for peer: String) throws -> CarHotspotSyncQueueEntry {
        try load().peers[peer] ?? CarHotspotSyncQueueEntry()
    }

    @discardableResult
    func observe(_ filenames: [String], acknowledgements: Int, supported: Bool,
                 listMayHaveMore: Bool, peer: String, now: Date = Date()) throws -> CarHotspotSyncQueueEntry {
        guard filenames.count <= 4096, filenames.allSatisfy(Self.validFilename),
              (0...4096).contains(acknowledgements) else { throw CocoaError(.fileReadCorruptFile) }
        var seen = Set<String>()
        let entry = CarHotspotSyncQueueEntry(pendingFilenames: filenames.filter { seen.insert($0).inserted },
            acknowledgementCount: acknowledgements, observedAt: now, listMayHaveMore: listMayHaveMore,
            acknowledgementsSupported: supported)
        try save(entry, for: peer)
        return entry
    }

    @discardableResult
    func settled(_ filename: String?, acknowledgements: Int, peer: String) throws -> CarHotspotSyncQueueEntry {
        var entry = try entry(for: peer)
        if let filename { entry.pendingFilenames.removeAll { $0 == filename } }
        guard (0...4096).contains(acknowledgements) else { throw CocoaError(.fileReadCorruptFile) }
        entry.acknowledgementCount = acknowledgements
        try save(entry, for: peer)
        return entry
    }

    private func load() throws -> Archive {
        let url = try file(create: false)
        guard FileManager.default.fileExists(atPath: url.path) else { return Archive() }
        let data = try Data(contentsOf: url)
        guard data.count <= 4 * 1024 * 1024 else { throw CocoaError(.fileReadCorruptFile) }
        let archive = try JSONDecoder().decode(Archive.self, from: data)
        guard archive.version == 1, archive.peers.count <= 128,
              archive.peers.values.allSatisfy({ entry in
                  entry.pendingFilenames.count <= 4096 && entry.pendingFilenames.allSatisfy(Self.validFilename)
                    && Set(entry.pendingFilenames).count == entry.pendingFilenames.count
                    && (0...4096).contains(entry.acknowledgementCount)
              }) else { throw CocoaError(.fileReadCorruptFile) }
        return archive
    }
    private func save(_ entry: CarHotspotSyncQueueEntry, for peer: String) throws {
        guard !peer.isEmpty, peer.utf8.count <= 256 else { throw CocoaError(.fileWriteInvalidFileName) }
        var archive = try load()
        archive.peers[peer] = entry
        guard archive.peers.count <= 128 else { throw CocoaError(.fileWriteOutOfSpace) }
        let data = try JSONEncoder().encode(archive)
        guard data.count <= 4 * 1024 * 1024 else { throw CocoaError(.fileWriteOutOfSpace) }
        #if os(iOS)
        try data.write(to: file(create: true), options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
        #else
        try data.write(to: file(create: true), options: .atomic)
        #endif
    }
    private func file(create: Bool) throws -> URL {
        let root = try directory ?? FileManager.default.url(for: .applicationSupportDirectory,
            in: .userDomainMask, appropriateFor: nil, create: create)
                .appendingPathComponent("CarHotspotSync", isDirectory: true)
        if create { try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true) }
        return root.appendingPathComponent("pending-v1.json")
    }
    private static func validFilename(_ filename: String) -> Bool {
        guard filename.utf8.count <= 64, filename.hasPrefix("trip-"), filename.hasSuffix(".gpx") else { return false }
        let parts = filename.utf8.dropFirst(5).dropLast(4).split(separator: 45, omittingEmptySubsequences: false)
        return (1...2).contains(parts.count) && parts.enumerated().allSatisfy { index, value in
            (1...(index == 0 ? 19 : 10)).contains(value.count) && value.allSatisfy { (48...57).contains($0) }
        }
    }
}

enum CarHotspotSyncRetryPolicy {
    /// Four attempts per wake, including the initial attempt. A real new network/Bonjour event can wake again.
    static func delay(afterFailures count: Int) -> TimeInterval? {
        let delays: [TimeInterval] = [2, 5, 15]
        return (1...delays.count).contains(count) ? delays[count - 1] : nil
    }
}
