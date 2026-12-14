import Foundation

@main
enum PhoneTripTrackChecks {
    static func main() throws {
        let origin = Date(timeIntervalSince1970: 1_796_000_000)
        func point(_ seconds: Double, _ miles: Double, accuracy: Double = 12) -> PhoneTrackPoint {
            PhoneTrackPoint(latitude: 38, longitude: 114 + miles * 0.01,
                            timestamp: origin.addingTimeInterval(seconds), horizontalAccuracy: accuracy)
        }
        var draft = PhoneTrackDraft(startedAt: origin, vehicleScope: "test-car")
        precondition(!draft.append(point(-1, 0)))
        precondition(!draft.append(point(0, 0, accuracy: -1)))
        precondition(!draft.append(point(0, 0, accuracy: 70)))
        precondition(draft.append(point(0, 0)))
        precondition(!draft.append(point(10, 0)))
        precondition(!draft.append(point(0, 0.2)))
        precondition(!draft.append(point(2, 2))) // Isolated GPS jump.
        precondition(draft.append(point(15, 0.3)))
        precondition(draft.append(point(30, 0.6)))
        precondition(draft.append(point(60, 1)))
        precondition(draft.append(point(75, 1.2)))
        let track = PhoneTripTrack(id: draft.id, startedAt: origin, endedAt: origin.addingTimeInterval(85),
                                  points: draft.points, vehicleScope: draft.vehicleScope)
        precondition(track.segments.count == 1)
        precondition(abs(track.distanceKilometers - 1.05) < 0.03)
        precondition(track.vehicleScope == "test-car")
        let legacyTrack = try JSONDecoder().decode(PhoneTripTrack.self, from: JSONEncoder().encode(track))
        precondition(legacyTrack.completion == nil && legacyTrack.officialTripID == nil
                     && legacyTrack.historyLinkKey == nil && legacyTrack.onboardFilename == nil)
        let legacyDraft = try JSONDecoder().decode(PhoneTrackDraft.self, from: JSONEncoder().encode(draft))
        precondition(legacyDraft.automaticRecording == nil)

        let gapPoints = [point(0, 0), point(20, 0.3), point(121, 3), point(141, 3.3)]
        let gapTrack = PhoneTripTrack(startedAt: origin, endedAt: origin.addingTimeInterval(150), points: gapPoints)
        precondition(gapTrack.segments.map(\.count) == [2, 2])
        precondition(abs(gapTrack.distanceKilometers - 0.53) < 0.03) // No connected chord across GPS gap.

        func trip(_ id: String, start: Double? = 0, end: Double? = 75, distance: Double = 1.1,
                  reportedMinutes: Double? = nil, hasHistoryID: Bool = true, flameout: Double? = nil) -> TripRecord {
            TripRecord(id: id, historyID: hasHistoryID ? id : nil,
                       startedAt: start.map(origin.addingTimeInterval), endedAt: end.map(origin.addingTimeInterval),
                       distance: distance, reportedMinutes: reportedMinutes, reportedAverageFuel: nil, fuelUsedLiters: nil,
                       startAddress: nil, endAddress: nil, averageSpeedKmh: nil,
                       confirmedFlameoutAt: flameout.map(origin.addingTimeInterval))
        }
        precondition(PhoneTripMatcher.matches(recordings: [track], trips: [trip("match")]) == ["match": track.id])
        precondition(PhoneTripMatcher.matches(recordings: [track], trips: [trip("wrong distance", distance: 3)]).isEmpty)
        precondition(PhoneTripMatcher.matches(recordings: [track], trips: [trip("partial", start: 45, end: 120)]).isEmpty)
        precondition(PhoneTripMatcher.matches(recordings: [track], trips: [trip("missing times", start: nil)]).isEmpty)
        precondition(PhoneTripMatcher.matches(recordings: [track], trips: [trip("wrong day", start: 86_400, end: 86_475)]).isEmpty)
        precondition(PhoneTripMatcher.matches(recordings: [track], trips: [trip("ambiguous 1"), trip("ambiguous 2")]).isEmpty)
        let duplicate = PhoneTripTrack(startedAt: track.startedAt, endedAt: track.endedAt, points: track.points)
        precondition(PhoneTripMatcher.matches(recordings: [track, duplicate], trips: [trip("both candidates")]).isEmpty)

        let folder = FileManager.default.temporaryDirectory
            .appendingPathComponent("PhoneTripTrackChecks-" + UUID().uuidString, isDirectory: true)
        let store = PhoneTrackStore(directory: folder)
        defer { try? FileManager.default.removeItem(at: folder) }
        let initiallyEmpty = try store.load()
        let initialDraft = try store.loadDraft()
        precondition(initiallyEmpty.isEmpty && initialDraft == nil)
        try store.save([track, gapTrack])
        try store.saveDraft(draft)
        let reloaded = try store.load()
        let restoredDraft = try store.loadDraft()
        precondition(reloaded == [track, gapTrack] && restoredDraft == draft)
        try store.saveDraft(nil)
        let afterClear = try store.load()
        let clearedDraft = try store.loadDraft()
        precondition(afterClear == reloaded && clearedDraft == nil)
        let confirmed = PhoneTripTrack(startedAt: origin, endedAt: track.endedAt, points: track.points,
                                       vehicleScope: track.vehicleScope, completion: .confirmedFlameout,
                                       officialTripID: "trip-1")
        let pending = PhoneTripTrack(startedAt: origin, endedAt: track.endedAt, points: track.points,
                                     vehicleScope: track.vehicleScope, completion: .pendingOfficial)
        let official = trip("map only", reportedMinutes: 3)
        precondition(PhoneTripMatcher.matches(recordings: [pending], trips: [official]) == [official.id: pending.id])
        precondition(official.durationSeconds == 180 && official.confirmedFlameoutAt == nil)
        precondition(pending.completion == .pendingOfficial && pending.officialTripID == nil)

        let linker = PhoneTripHistoryLinker.self
        let car = "test-car"
        let serverKey = linker.key(for: official)!
        let onboard = PhoneTripTrack(startedAt: track.startedAt, endedAt: track.endedAt,
                                     points: track.points, vehicleScope: car, onboardFilename: "trip-1796000000000.gpx")
        precondition(!onboard.needsArchiveSync && onboard.sourceTitle == "车机定位轨迹")
        precondition(linker.automaticLinks(recordings: [onboard], trips: [official], vehicleScope: car) == [onboard.id: serverKey])
        precondition(linker.automaticLinks(recordings: [onboard], trips: [official, trip("ambiguous")], vehicleScope: car).isEmpty)
        let linkedOnboard = onboard.linking(to: serverKey)
        precondition(linkedOnboard.onboardFilename == onboard.onboardFilename && linkedOnboard.officialTripID == nil)
        precondition(linker.savedMatches(recordings: [linkedOnboard], trips: [official], vehicleScope: car) == [official.id: linkedOnboard])
        precondition(official.durationSeconds == 180 && official.distance == 1.1)
        precondition(linker.automaticLinks(recordings: [pending], trips: [official], vehicleScope: car) == [pending.id: serverKey])
        precondition(linker.automaticLinks(recordings: [pending], trips: [official], vehicleScope: "other-car").isEmpty)
        let linked = pending.linking(to: serverKey)
        precondition(linked.id == pending.id && linked.points == pending.points && linked.completion == .pendingOfficial)
        precondition(linked.officialTripID == nil && official.durationSeconds == 180)
        precondition(linker.savedMatches(recordings: [linked], trips: [official], vehicleScope: car) == [official.id: linked])
        precondition(linker.savedMatches(recordings: [linked], trips: [official], vehicleScope: "other-car").isEmpty)
        precondition(linker.savedMatches(recordings: [linked, track.linking(to: serverKey)], trips: [official], vehicleScope: car).isEmpty)
        precondition(linker.automaticLinks(recordings: [linked, track], trips: [official], vehicleScope: car).isEmpty)
        precondition(linker.automaticLinks(recordings: [pending], trips: [official, trip("same time")], vehicleScope: car).isEmpty)
        precondition(linker.automaticLinks(recordings: [linked, track], trips: [official, trip("same time")], vehicleScope: car).isEmpty)
        precondition(linker.automaticLinks(recordings: [pending, track], trips: [official], vehicleScope: car).isEmpty)

        let fallback = trip("2026-11-01-42", hasHistoryID: false)
        let reordered = trip("2026-11-01-29", distance: 1.15, hasHistoryID: false)
        let fallbackKey = linker.key(for: fallback)!
        precondition(fallbackKey == linker.key(for: reordered) && !fallbackKey.contains(fallback.id))
        let localFallback = pending.linking(to: fallbackKey)
        precondition(linker.savedMatches(recordings: [localFallback], trips: [reordered], vehicleScope: car) == [reordered.id: localFallback])
        precondition(linker.savedMatches(recordings: [localFallback], trips: [reordered, fallback], vehicleScope: car).isEmpty)
        precondition(linker.uniqueKey(for: fallback, in: [reordered, fallback]) == nil)
        precondition(linker.key(for: trip("unknown", end: nil, hasHistoryID: false)) == nil)

        let legacyOfficial = trip("trip-1")
        let legacyServerKey = linker.key(for: legacyOfficial)!
        precondition(linker.savedMatches(recordings: [confirmed], trips: [legacyOfficial], vehicleScope: car) == [legacyOfficial.id: confirmed])
        precondition(linker.automaticLinks(recordings: [confirmed], trips: [legacyOfficial], vehicleScope: car) == [confirmed.id: legacyServerKey])
        let recycled = trip("trip-1", start: 500, end: 600, hasHistoryID: false, flameout: 600)
        precondition(linker.savedMatches(recordings: [confirmed], trips: [recycled], vehicleScope: car).isEmpty)
        let fallbackProof = trip("trip-1", end: 85, hasHistoryID: false, flameout: 85)
        precondition(linker.savedMatches(recordings: [confirmed], trips: [fallbackProof], vehicleScope: car) == [fallbackProof.id: confirmed])

        let sampledAfterLock = (0...6).map { point(200 + 60 * Double($0), Double($0)) }
        let autoPartial = PhoneTripTrack(startedAt: origin.addingTimeInterval(200),
                                         endedAt: origin.addingTimeInterval(700), points: sampledAfterLock,
                                         vehicleScope: car, completion: .pendingOfficial)
        let manualPartial = PhoneTripTrack(startedAt: autoPartial.startedAt, endedAt: autoPartial.endedAt,
                                           points: autoPartial.points, vehicleScope: car)
        let longOfficial = trip("late wake", end: 600, distance: 7.5, reportedMinutes: 10)
        precondition(PhoneTripMatcher.matches(recordings: [autoPartial], trips: [longOfficial]).isEmpty)
        precondition(linker.automaticLinks(recordings: [autoPartial], trips: [longOfficial], vehicleScope: car)
            == [autoPartial.id: linker.key(for: longOfficial)!])
        precondition(linker.automaticLinks(recordings: [manualPartial], trips: [longOfficial], vehicleScope: car).isEmpty)
        precondition(linker.automaticLinks(recordings: [autoPartial], trips: [longOfficial, trip("neighbor", start: 40, end: 590, distance: 8)],
                                          vehicleScope: car).isEmpty)
        precondition(linker.automaticLinks(recordings: [autoPartial], trips: [trip("trip too long", end: 1_000, distance: 13)],
                                          vehicleScope: car).isEmpty)
        precondition(linker.automaticLinks(recordings: [autoPartial], trips: [trip("distance too low", end: 600, distance: 2)],
                                          vehicleScope: car).isEmpty)

        try store.save([confirmed, linked, localFallback, linkedOnboard])
        let reloadedAutomatic = try store.load()
        precondition(reloadedAutomatic == [confirmed, linked, localFallback, linkedOnboard])
        print("Phone tracks: GPS filter, gap-safe distance, safe history association, and persistence passed")
    }
}
