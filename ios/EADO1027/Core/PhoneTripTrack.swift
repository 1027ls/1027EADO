import Foundation

enum PhoneTrackCompletion: String, Codable, Equatable, Sendable {
    case pendingOfficial
    case confirmedFlameout
}

struct PhoneTrackPoint: Codable, Equatable, Sendable {
    let latitude: Double
    let longitude: Double
    let timestamp: Date
    let horizontalAccuracy: Double

    var isUsable: Bool {
        latitude.isFinite && (-90...90).contains(latitude)
            && longitude.isFinite && (-180...180).contains(longitude)
            && (latitude != 0 || longitude != 0)
            && timestamp.timeIntervalSinceReferenceDate.isFinite
            && (0...65).contains(horizontalAccuracy)
    }

    func distanceMeters(to other: PhoneTrackPoint) -> Double {
        let toRadians = Double.pi / 180
        let aLatitude = latitude * toRadians
        let bLatitude = other.latitude * toRadians
        let halfLatitude = (bLatitude - aLatitude) / 2
        let halfLongitude = (other.longitude - longitude) * toRadians / 2
        let arc = pow(sin(halfLatitude), 2) + cos(aLatitude) * cos(bLatitude) * pow(sin(halfLongitude), 2)
        return 12_742_000 * asin(sqrt(min(1, max(0, arc))))
    }
}

struct PhoneTrackDraft: Codable, Equatable {
    let id: UUID
    let startedAt: Date
    private(set) var points: [PhoneTrackPoint]
    let vehicleScope: String?
    let automaticRecording: Bool?

    init(id: UUID = UUID(), startedAt: Date, points: [PhoneTrackPoint] = [],
         vehicleScope: String? = nil, automaticRecording: Bool? = nil) {
        self.id = id
        self.startedAt = startedAt
        self.points = points
        self.vehicleScope = vehicleScope
        self.automaticRecording = automaticRecording
    }

    @discardableResult
    mutating func append(_ point: PhoneTrackPoint) -> Bool {
        guard point.isUsable, point.timestamp >= startedAt else { return false }
        if let previous = points.last {
            let elapsed = point.timestamp.timeIntervalSince(previous.timestamp)
            guard elapsed > 0 else { return false }
            let distance = previous.distanceMeters(to: point)
            // Reject isolated spikes, allowing for uncertainty at both ends.
            guard distance <= 72 * elapsed + previous.horizontalAccuracy + point.horizontalAccuracy else { return false }
            // Keep occasional stationary fixes so a stop isn't mistaken for lost GPS.
            let jitter = max(6, min(18, max(previous.horizontalAccuracy, point.horizontalAccuracy) * 0.3))
            guard elapsed >= 45 || distance >= jitter else { return false }
        }
        points.append(point)
        return true
    }
}

enum LocalTripCatalog {
    static func onboardTracks(_ tracks: [PhoneTripTrack], vehicleScope: String?) -> [PhoneTripTrack] {
        guard let vehicleScope, !vehicleScope.isEmpty else { return [] }
        return newestFirst(tracks.filter { $0.vehicleScope == vehicleScope && $0.onboardFilename != nil })
    }

    static func phoneTracks(_ tracks: [PhoneTripTrack], vehicleScope: String?) -> [PhoneTripTrack] {
        newestFirst(tracks.filter {
            $0.onboardFilename == nil && ($0.vehicleScope == vehicleScope || $0.vehicleScope == nil)
        })
    }

    private static func newestFirst(_ tracks: [PhoneTripTrack]) -> [PhoneTripTrack] {
        tracks.sorted { left, right in
            if left.startedAt != right.startedAt { return left.startedAt > right.startedAt }
            return left.id.uuidString < right.id.uuidString
        }
    }
}

struct PhoneTripTrack: Codable, Identifiable, Equatable, Sendable {
    static let gapSeconds: TimeInterval = 90

    let id: UUID
    let startedAt: Date
    let endedAt: Date
    let points: [PhoneTrackPoint]
    let vehicleScope: String?
    let completion: PhoneTrackCompletion?
    let officialTripID: String?
    /// Local map association, independent of whether ignition-off was confirmed.
    let historyLinkKey: String?
    /// Identifies a finished file on this car's recorder, not a record from Chang'an.
    let onboardFilename: String?

    init(id: UUID = UUID(), startedAt: Date, endedAt: Date, points: [PhoneTrackPoint],
         vehicleScope: String? = nil, completion: PhoneTrackCompletion? = nil, officialTripID: String? = nil,
         historyLinkKey: String? = nil, onboardFilename: String? = nil) {
        self.id = id
        self.startedAt = startedAt
        self.endedAt = endedAt
        self.points = points
        self.vehicleScope = vehicleScope
        self.completion = completion
        self.officialTripID = officialTripID
        self.historyLinkKey = historyLinkKey
        self.onboardFilename = onboardFilename
    }

    func linking(to key: String?) -> PhoneTripTrack {
        PhoneTripTrack(id: id, startedAt: startedAt, endedAt: endedAt, points: points,
                       vehicleScope: vehicleScope, completion: completion, officialTripID: officialTripID,
                       historyLinkKey: key, onboardFilename: onboardFilename)
    }

    /// Filename alone is not proof that an earlier import contains the same route.
    func hasSameOnboardContent(as other: PhoneTripTrack) -> Bool {
        onboardFilename != nil && onboardFilename == other.onboardFilename && vehicleScope == other.vehicleScope
            && startedAt == other.startedAt && endedAt == other.endedAt && points == other.points
    }

    var sourceTitle: String { onboardFilename == nil ? "手机定位轨迹" : "车机定位轨迹" }

    // A map link alone does not establish ignition-off for an automatic track.
    var needsArchiveSync: Bool {
        onboardFilename == nil && officialTripID == nil && (completion == .pendingOfficial || historyLinkKey == nil)
    }

    var segments: [[PhoneTrackPoint]] {
        var result: [[PhoneTrackPoint]] = []
        var segment: [PhoneTrackPoint] = []
        for point in points where point.isUsable && point.timestamp >= startedAt && point.timestamp <= endedAt {
            if let previous = segment.last {
                let elapsed = point.timestamp.timeIntervalSince(previous.timestamp)
                guard elapsed > 0 else { continue }
                if elapsed > Self.gapSeconds {
                    result.append(segment)
                    segment = []
                }
            }
            segment.append(point)
        }
        if !segment.isEmpty { result.append(segment) }
        return result
    }

    var distanceKilometers: Double {
        segments.reduce(0.0) { total, segment in
            total + zip(segment, segment.dropFirst()).reduce(0.0) { meters, pair in
                let step = pair.0.distanceMeters(to: pair.1)
                return meters + (step >= 6 ? step : 0)
            } / 1_000
        }
    }
}

/// Quiet-history budgets for completed phone tracks; contains no data-source or
/// lifecycle logic. Persist a claimed plan before starting its archive request.
struct TripHistorySyncPlan: Codable, Equatable {
    static let initialDelay: TimeInterval = 90
    static let minimumInterval: TimeInterval = 10 * 60
    static let eligibilityWindow: TimeInterval = 6 * 60 * 60
    static let maximumAttempts = 2

    private struct Attempt: Codable, Equatable {
        let count: Int
        let lastAt: Date
        let expiresAt: Date
    }

    private struct Candidate {
        let id: UUID
        let due: Date
        let expiry: Date
        let attemptCount: Int
    }

    private var attempts: [UUID: Attempt] = [:]
    private var lastReadAt: Date?

    mutating func nextDue(for recordings: [PhoneTripTrack], vehicleScope: String, now: Date) -> Date? {
        guard now.timeIntervalSinceReferenceDate.isFinite else { return nil }
        prune(at: now)
        return candidates(for: recordings, vehicleScope: vehicleScope, now: now).map(\.due).min()
    }

    /// One request consumes a single global slot and covers all tracks due now.
    /// Keep spent attempts even when a track is deleted or unlinked again, until
    /// that track's original eligibility expires; switching cars cannot reset it.
    mutating func claimDue(for recordings: [PhoneTripTrack], vehicleScope: String, now: Date) -> Bool {
        guard now.timeIntervalSinceReferenceDate.isFinite else { return false }
        prune(at: now)
        let due = candidates(for: recordings, vehicleScope: vehicleScope, now: now).filter { $0.due <= now }
        guard !due.isEmpty else { return false }
        lastReadAt = now
        for candidate in due {
            attempts[candidate.id] = Attempt(count: candidate.attemptCount + 1, lastAt: now, expiresAt: candidate.expiry)
        }
        return true
    }

    private mutating func prune(at now: Date) {
        attempts = attempts.filter { $0.value.expiresAt > now }
    }

    private func candidates(for recordings: [PhoneTripTrack], vehicleScope: String, now: Date) -> [Candidate] {
        guard !vehicleScope.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return [] }
        let globalDue = lastReadAt?.addingTimeInterval(Self.minimumInterval) ?? now
        var ids = Set<UUID>()
        return recordings.compactMap { track in
            guard track.vehicleScope == vehicleScope, track.needsArchiveSync,
                  track.startedAt.timeIntervalSinceReferenceDate.isFinite,
                  track.endedAt.timeIntervalSinceReferenceDate.isFinite,
                  track.startedAt < track.endedAt, track.endedAt <= now,
                  track.points.count >= 3 else { return nil }
            let expiry = track.endedAt.addingTimeInterval(Self.eligibilityWindow)
            guard expiry > now else { return nil }

            let attempt = attempts[track.id]
            let count = attempt?.count ?? 0
            guard count < Self.maximumAttempts else { return nil }
            let localDue = attempt?.lastAt.addingTimeInterval(Self.minimumInterval)
                ?? track.endedAt.addingTimeInterval(Self.initialDelay)
            let due = max(now, localDue, globalDue)
            guard due < expiry, Self.hasPlausibleRoute(track), ids.insert(track.id).inserted else { return nil }
            return Candidate(id: track.id, due: due, expiry: expiry, attemptCount: count)
        }
    }

    private static func hasPlausibleRoute(_ track: PhoneTripTrack) -> Bool {
        // Mirror the auto-linker's minimum route requirements: an insufficient
        // recording will never match by timing and distance, even after a fetch.
        let segments = track.segments
        guard segments.reduce(0, { $0 + $1.count }) >= 3,
              let first = segments.first?.first, let last = segments.last?.last,
              last.timestamp.timeIntervalSince(first.timestamp) >= 45 else { return false }
        return track.distanceKilometers >= 0.25
    }
}

enum PhoneTripMatcher {
    /// Only link mutually unambiguous candidates. Incomplete or ambiguous tracks stay independent.
    static func matches(recordings: [PhoneTripTrack], trips: [TripRecord]) -> [String: UUID] {
        let groupedIDs = Dictionary(grouping: trips, by: \.id)
        var result: [String: UUID] = [:]
        for (recording, index) in uniqueMatches(recordings: recordings, trips: trips, allowPartialAutomatic: false) {
            let id = trips[index].id
            if groupedIDs[id]?.count == 1 { result[id] = recording }
        }
        return result
    }

    fileprivate static func uniqueMatches(recordings: [PhoneTripTrack], trips: [TripRecord],
                                          allowPartialAutomatic: Bool) -> [UUID: Int] {
        var tripsByRecording: [UUID: Set<Int>] = [:]
        var recordingsByTrip: [Int: Set<UUID>] = [:]

        let usableTrips = trips.enumerated().compactMap { index, trip -> (index: Int, start: Date, end: Date, distance: Double)? in
            guard let start = trip.startedAt, let end = trip.endedAt,
                  end.timeIntervalSince(start) >= 45, trip.distance.isFinite, trip.distance >= 0.25 else { return nil }
            return (index, start, end, trip.distance)
        }.sorted { $0.start < $1.start }

        for recording in recordings {
            guard let first = recording.points.first, let last = recording.points.last else { continue }
            let phoneStart = first.timestamp
            let phoneEnd = last.timestamp
            guard first.isUsable, last.isUsable, phoneStart >= recording.startedAt, phoneEnd <= recording.endedAt else { continue }
            let phoneDuration = phoneEnd.timeIntervalSince(phoneStart)
            guard phoneDuration >= 45, recording.points.count >= 3 else { continue }
            let candidates = usableTrips.lazy.drop(while: { $0.start < phoneStart.addingTimeInterval(-8 * 60) })
                .prefix(while: { $0.start <= phoneStart.addingTimeInterval(8 * 60) })
            let phoneDistance = recording.distanceKilometers
            guard phoneDistance >= 0.25 else { continue }

            for trip in candidates {
                let tripDuration = trip.end.timeIntervalSince(trip.start)
                let overlap = min(phoneEnd, trip.end).timeIntervalSince(max(phoneStart, trip.start))
                let boundaryTolerance = min(8 * 60, max(90, tripDuration * 0.25))
                let startLag = phoneStart.timeIntervalSince(trip.start)
                let endLead = trip.end.timeIntervalSince(phoneEnd)
                let whole = abs(startLag) <= boundaryTolerance && abs(endLead) <= boundaryTolerance
                    && overlap >= 0.70 * max(phoneDuration, tripDuration)
                    && abs(trip.distance - phoneDistance) <= max(0.5, max(trip.distance, phoneDistance) * 0.25)
                    && min(trip.distance, phoneDistance) >= 0.60 * max(trip.distance, phoneDistance)
                // Locked-screen recording may start late or stop collecting points early.
                // It can fill the map when it is mostly within one official trip, without
                // inventing the missing ends or changing the official statistics.
                let partial = allowPartialAutomatic && recording.completion != nil
                    && (-45...min(360, max(120, 0.36 * tripDuration))).contains(startLag)
                    && (-60...min(240, max(90, 0.25 * tripDuration))).contains(endLead)
                    && overlap >= 0.88 * phoneDuration && overlap >= 0.60 * tripDuration
                    && phoneDistance >= 0.56 * trip.distance
                    && phoneDistance <= trip.distance + min(0.50, max(0.10, 0.18 * trip.distance))
                guard whole || partial else { continue }
                tripsByRecording[recording.id, default: []].insert(trip.index)
                recordingsByTrip[trip.index, default: []].insert(recording.id)
            }
        }

        var result: [UUID: Int] = [:]
        for (trip, candidates) in recordingsByTrip where candidates.count == 1 {
            if let recording = candidates.first, tripsByRecording[recording]?.count == 1 {
                result[recording] = trip
            }
        }
        return result
    }
}

enum PhoneTripHistoryLinker {
    /// A row's UI ID may be a query offset. Prefer an actual history ID and fall
    /// back only to the server's own complete time range, independent of its order.
    static func key(for trip: TripRecord) -> String? {
        if let id = trip.historyID?.trimmingCharacters(in: .whitespacesAndNewlines),
           !id.isEmpty, !["null", "<null>", "--", "-"].contains(id.lowercased()) {
            return "history:\(id)"
        }
        guard let start = trip.startedAt?.timeIntervalSince1970, let end = trip.endedAt?.timeIntervalSince1970,
              start.isFinite, end.isFinite, end > start else { return nil }
        return "time-v1:\(start.rounded(.down)):\(end.rounded(.down))"
    }

    static func uniqueKey(for trip: TripRecord, in trips: [TripRecord]) -> String? {
        guard trips.contains(trip) else { return nil }
        return Catalog(trips).uniqueKey(for: trip)
    }

    static func savedMatches(recordings: [PhoneTripTrack], trips: [TripRecord],
                             vehicleScope: String) -> [String: PhoneTripTrack] {
        let catalog = Catalog(trips)
        let scoped = recordings.filter { $0.vehicleScope == vehicleScope }
        let claims = localClaims(scoped, scope: vehicleScope, catalog: catalog)
        let uniqueIDs = Dictionary(grouping: scoped, by: \.id)
        var result: [String: PhoneTripTrack] = [:]
        for (key, candidates) in claims where candidates.count == 1 {
            if let trip = catalog.byKey[key], let recording = candidates.first, uniqueIDs[recording.id]?.count == 1 {
                result[trip.id] = recording
            }
        }
        return result
    }

    static func automaticLinks(recordings: [PhoneTripTrack], trips: [TripRecord],
                               vehicleScope: String) -> [UUID: String] {
        let catalog = Catalog(trips)
        let scoped = recordings.filter { $0.vehicleScope == vehicleScope }
        let claims = localClaims(scoped, scope: vehicleScope, catalog: catalog)
        let uniqueRecordings = Dictionary(grouping: scoped, by: \.id)
        var result: [UUID: String] = [:]

        // Migrate older confirmed links on the first unambiguous refresh.
        for (key, claimed) in claims where claimed.count == 1 && catalog.byKey[key] != nil {
            if let record = claimed.first, record.historyLinkKey == nil, uniqueRecordings[record.id]?.count == 1 {
                result[record.id] = key
            }
        }
        let unlinked = scoped.filter {
            uniqueRecordings[$0.id]?.count == 1 && $0.historyLinkKey == nil && catalog.legacyKey(for: $0) == nil
        }
        // Even an unavailable/conflicting row must count as evidence of ambiguity.
        for (id, index) in PhoneTripMatcher.uniqueMatches(recordings: unlinked, trips: trips,
                                                         allowPartialAutomatic: true) {
            if let key = catalog.uniqueKey(for: trips[index]), claims[key] == nil {
                result[id] = key
            }
        }
        return result
    }

    private static func localClaims(_ recordings: [PhoneTripTrack], scope: String,
                                    catalog: Catalog) -> [String: [PhoneTripTrack]] {
        var claimed: [String: [PhoneTripTrack]] = [:]
        for recording in recordings where recording.vehicleScope == scope {
            if let key = recording.historyLinkKey ?? catalog.legacyKey(for: recording) {
                claimed[key, default: []].append(recording)
            }
        }
        return claimed
    }

    private struct Catalog {
        let byID: [String: TripRecord]
        let byKey: [String: TripRecord]

        init(_ trips: [TripRecord]) {
            byID = Dictionary(grouping: trips, by: \.id).compactMapValues { $0.count == 1 ? $0[0] : nil }
            let explicitlyKeyed = trips.compactMap { trip in PhoneTripHistoryLinker.key(for: trip).map { ($0, trip) } }
            let existingIDs = byID
            byKey = Dictionary(grouping: explicitlyKeyed, by: { $0.0 }).compactMapValues { group in
                guard group.count == 1, let trip = group.first?.1, existingIDs[trip.id] != nil else { return nil }
                return trip
            }
        }

        func uniqueKey(for trip: TripRecord) -> String? {
            guard let key = PhoneTripHistoryLinker.key(for: trip), byKey[key]?.id == trip.id else { return nil }
            return key
        }

        func legacyKey(for recording: PhoneTripTrack) -> String? {
            guard recording.completion == .confirmedFlameout, let id = recording.officialTripID,
                  let trip = byID[id], let key = uniqueKey(for: trip) else { return nil }
            if trip.historyID == id { return key }
            // An old index-based row ID is not proof without the very same verified ignition-off time.
            guard let flameout = trip.confirmedFlameoutAt,
                  abs(recording.endedAt.timeIntervalSince(flameout)) <= 1 else { return nil }
            return key
        }
    }
}

struct OnboardTrackAcknowledgement: Codable, Equatable, Sendable {
    let vehicleScope: String
    let filename: String
    let sha256: String

    static func validated(incoming: [PhoneTripTrack], persisted: [PhoneTripTrack], vehicleScope: String,
                          contentDigests: [String: String]) -> [OnboardTrackAcknowledgement] {
        incoming.compactMap { track in
            guard track.vehicleScope == vehicleScope, let name = track.onboardFilename,
                  let digest = contentDigests[name], validDigest(digest),
                  track.segments.contains(where: { $0.count >= 2 }),
                  persisted.contains(where: { $0.hasSameOnboardContent(as: track) }) else { return nil }
            return OnboardTrackAcknowledgement(vehicleScope: vehicleScope, filename: name, sha256: digest)
        }
    }

    static func validDigest(_ digest: String) -> Bool {
        digest.utf8.count == 64 && digest.utf8.allSatisfy { (48...57).contains($0) || (97...102).contains($0) }
    }
}

struct PhoneTrackStore {
    private struct TripHistoryCache: Codable {
        let scope: String
        let records: [TripRecord]
    }

    // Keep a deletion and its import exclusion in one atomic file. An upgrade
    // can read the original array (v1) without rewriting it until a real edit.
    private struct TrackArchive: Codable {
        private enum CodingKeys: String, CodingKey { case version, tracks, ignoredOnboard, onboardAcknowledgements }

        var tracks: [PhoneTripTrack]
        var ignoredOnboard: [String: Set<String>]
        var onboardAcknowledgements: [String: [String: String]]

        init(tracks: [PhoneTripTrack] = [], ignoredOnboard: [String: Set<String>] = [:],
             onboardAcknowledgements: [String: [String: String]] = [:]) {
            self.tracks = tracks
            self.ignoredOnboard = ignoredOnboard
            self.onboardAcknowledgements = onboardAcknowledgements
        }

        init(from decoder: Decoder) throws {
            let value = try decoder.singleValueContainer()
            if let legacy = try? value.decode([PhoneTripTrack].self) {
                self.init(tracks: legacy)
                return
            }
            let container = try decoder.container(keyedBy: CodingKeys.self)
            guard try container.decode(Int.self, forKey: .version) == 2 else {
                throw DecodingError.dataCorruptedError(forKey: .version, in: container,
                                                       debugDescription: "Unsupported local track archive version")
            }
            let tracks = try container.decode([PhoneTripTrack].self, forKey: .tracks)
            let ignored = try container.decode([String: Set<String>].self, forKey: .ignoredOnboard)
            guard ignored.allSatisfy({ PhoneTrackStore.validScope($0.key) && $0.value.allSatisfy(PhoneTrackStore.validOnboardFilename) }) else {
                throw DecodingError.dataCorruptedError(forKey: .ignoredOnboard, in: container,
                                                       debugDescription: "Invalid local track import exclusions")
            }
            let acknowledgements = try container.decodeIfPresent([String: [String: String]].self,
                                                                 forKey: .onboardAcknowledgements) ?? [:]
            guard acknowledgements.allSatisfy({ scope, files in
                PhoneTrackStore.validScope(scope) && files.allSatisfy { name, hash in
                    PhoneTrackStore.validOnboardFilename(name) && OnboardTrackAcknowledgement.validDigest(hash)
                }
            }) else {
                throw DecodingError.dataCorruptedError(forKey: .onboardAcknowledgements, in: container,
                                                       debugDescription: "Invalid persisted import acknowledgement")
            }
            self.init(tracks: tracks, ignoredOnboard: ignored, onboardAcknowledgements: acknowledgements)
        }

        func encode(to encoder: Encoder) throws {
            if ignoredOnboard.isEmpty && onboardAcknowledgements.isEmpty {
                var value = encoder.singleValueContainer()
                try value.encode(tracks)
            } else {
                var container = encoder.container(keyedBy: CodingKeys.self)
                try container.encode(2, forKey: .version)
                try container.encode(tracks, forKey: .tracks)
                try container.encode(ignoredOnboard, forKey: .ignoredOnboard)
                // Remain v2: older releases ignore this optional field and still read their routes.
                if !onboardAcknowledgements.isEmpty { try container.encode(onboardAcknowledgements, forKey: .onboardAcknowledgements) }
            }
        }

        func allows(_ track: PhoneTripTrack) -> Bool {
            guard let scope = track.vehicleScope, let filename = track.onboardFilename else { return true }
            return ignoredOnboard[scope]?.contains(filename) != true
        }

        mutating func pruneAcknowledgements() {
            var present: [String: Set<String>] = [:]
            for track in tracks where allows(track) && track.segments.contains(where: { $0.count >= 2 }) {
                if let scope = track.vehicleScope, let name = track.onboardFilename { present[scope, default: []].insert(name) }
            }
            for scope in Array(onboardAcknowledgements.keys) {
                onboardAcknowledgements[scope] = onboardAcknowledgements[scope]?.filter { name, _ in
                    present[scope]?.contains(name) == true
                }
                if onboardAcknowledgements[scope]?.isEmpty == true { onboardAcknowledgements.removeValue(forKey: scope) }
            }
        }
    }

    private let directory: URL?

    init(directory: URL? = nil) { self.directory = directory }

    func load() throws -> [PhoneTripTrack] {
        let archive = try loadArchive()
        return archive.tracks.filter(archive.allows)
    }

    func save(_ tracks: [PhoneTripTrack], onboardAcknowledgements incoming: [OnboardTrackAcknowledgement] = []) throws {
        var archive = try loadArchive()
        archive.tracks = tracks.filter(archive.allows)
        for receipt in incoming {
            guard Self.validScope(receipt.vehicleScope), Self.validOnboardFilename(receipt.filename),
                  OnboardTrackAcknowledgement.validDigest(receipt.sha256), archive.tracks.contains(where: {
                      $0.vehicleScope == receipt.vehicleScope && $0.onboardFilename == receipt.filename
                          && $0.segments.contains(where: { $0.count >= 2 })
                  }) else { continue }
            archive.onboardAcknowledgements[receipt.vehicleScope, default: [:]][receipt.filename] = receipt.sha256
        }
        archive.pruneAcknowledgements()
        try write(archive, to: "trips.json")
    }

    /// Read proofs from disk, never from a network download or the UI's in-memory known-file set.
    func pendingOnboardAcknowledgements(for scope: String) throws -> [OnboardTrackAcknowledgement] {
        var archive = try loadArchive()
        archive.pruneAcknowledgements()
        return archive.onboardAcknowledgements[scope, default: [:]].map {
            OnboardTrackAcknowledgement(vehicleScope: scope, filename: $0.key, sha256: $0.value)
        }.sorted { $0.filename < $1.filename }
    }

    func completeOnboardAcknowledgements(_ receipts: [OnboardTrackAcknowledgement]) throws {
        var archive = try loadArchive()
        var changed = false
        for receipt in receipts where archive.onboardAcknowledgements[receipt.vehicleScope]?[receipt.filename] == receipt.sha256 {
            archive.onboardAcknowledgements[receipt.vehicleScope]?.removeValue(forKey: receipt.filename)
            if archive.onboardAcknowledgements[receipt.vehicleScope]?.isEmpty == true {
                archive.onboardAcknowledgements.removeValue(forKey: receipt.vehicleScope)
            }
            changed = true
        }
        if changed { try write(archive, to: "trips.json") }
    }

    /// Only deletes local tracks; the manufacturer's trip cache and the car's copy stay unchanged.
    func delete(_ ids: Set<UUID>) throws -> [PhoneTripTrack] {
        var archive = try loadArchive()
        let removed = archive.tracks.filter { ids.contains($0.id) }
        guard !removed.isEmpty else { return archive.tracks.filter(archive.allows) }
        for track in removed {
            guard let scope = track.vehicleScope, Self.validScope(scope),
                  let filename = track.onboardFilename, Self.validOnboardFilename(filename) else { continue }
            archive.ignoredOnboard[scope, default: []].insert(filename)
        }
        // Any duplicate reference to the same car file is also suppressed, even
        // if an older build had given that duplicate a different local UUID.
        archive.tracks = archive.tracks.filter { !ids.contains($0.id) && archive.allows($0) }
        archive.pruneAcknowledgements()
        try write(archive, to: "trips.json")
        return archive.tracks
    }

    func ignoredOnboardFilenames(for vehicleScope: String) throws -> Set<String> {
        try loadArchive().ignoredOnboard[vehicleScope, default: []]
    }

    private func loadArchive() throws -> TrackArchive { try read("trips.json") ?? TrackArchive() }

    private static func validScope(_ scope: String) -> Bool {
        guard !scope.isEmpty, scope.utf8.count <= 128 else { return false }
        return scope.utf8.allSatisfy { (48...57).contains($0) || (65...90).contains($0)
            || (97...122).contains($0) || $0 == 45 || $0 == 95 }
    }


    private static func validOnboardFilename(_ name: String) -> Bool {
        guard name.utf8.count <= 48, name.hasPrefix("trip-"), name.hasSuffix(".gpx") else { return false }
        let parts = name.utf8.dropFirst(5).dropLast(4).split(separator: 45, omittingEmptySubsequences: false)
        return (1...2).contains(parts.count) && parts.allSatisfy { part in
            !part.isEmpty && part.allSatisfy { (48...57).contains($0) }
        }
    }

    // Saved with the app's private, protected location data. Never put addresses
    // or historical journeys in the widget's App Group.
    func loadTripHistoryCache(scope: String) throws -> [TripRecord]? {
        guard !scope.isEmpty, let cache: TripHistoryCache = try read("recent-trip-history.json"),
              cache.scope == scope else { return nil }
        return cache.records
    }

    func saveTripHistoryCache(_ records: [TripRecord], scope: String) throws {
        guard !scope.isEmpty else { return }
        try write(TripHistoryCache(scope: scope, records: records), to: "recent-trip-history.json")
    }

    func loadHistorySyncPlan() throws -> TripHistorySyncPlan { try read("history-sync.json") ?? TripHistorySyncPlan() }

    func saveHistorySyncPlan(_ plan: TripHistorySyncPlan) throws { try write(plan, to: "history-sync.json") }

    func loadDraft() throws -> PhoneTrackDraft? { try read("active.json") }

    func saveDraft(_ draft: PhoneTrackDraft?) throws {
        if let draft {
            try write(draft, to: "active.json")
        } else {
            let file = try file("active.json", createDirectory: false)
            do { try FileManager.default.removeItem(at: file) }
            catch let error as CocoaError where [.fileReadNoSuchFile, .fileNoSuchFile].contains(error.code) { }
        }
    }

    private func read<Value: Decodable>(_ name: String) throws -> Value? {
        let url = try file(name, createDirectory: false)
        do {
            return try JSONDecoder().decode(Value.self, from: Data(contentsOf: url))
        } catch let error as CocoaError where [.fileReadNoSuchFile, .fileNoSuchFile].contains(error.code) {
            return nil
        }
    }

    private func write<Value: Encodable>(_ value: Value, to name: String) throws {
        let url = try file(name, createDirectory: true)
        let data = try JSONEncoder().encode(value)
        #if os(iOS)
        // Keeps drafts writable on the lock screen after the owner's first unlock.
        try data.write(to: url, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
        #else
        try data.write(to: url, options: .atomic)
        #endif
    }

    private func file(_ name: String, createDirectory: Bool) throws -> URL {
        var root: URL
        if let directory {
            root = directory
        } else {
            guard let support = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask).first else {
                throw CocoaError(.fileReadInvalidFileName)
            }
            root = support.appendingPathComponent("PhoneTripTracks", isDirectory: true)
        }
        if createDirectory {
            try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
            #if os(iOS)
            var values = URLResourceValues()
            values.isExcludedFromBackup = true
            try root.setResourceValues(values)
            #endif
        }
        return root.appendingPathComponent(name, isDirectory: false)
    }
}
