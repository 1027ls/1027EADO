import Foundation

@main
enum TripIslandPreviewChecks {
    static func main() {
        let steps = TripIslandPreviewSequence.steps
        precondition(steps.map(\.offset) == [0, 8, 12, 15, 17, 20, 25])
        precondition(steps.map(\.speedKmh) == [0, 12, 36, 82, 82, 28, 0])
        precondition(steps.map(\.lighting) == [nil, nil, .accelerating, nil, nil, .braking, .braking])
        precondition(TripIslandPreviewSequence.duration == 27)
        precondition(TripIslandPreviewSequence.totalActivityDuration == 87)
        precondition(steps.last?.speedKmh == 0)
        precondition(steps.contains { DrivingSpeedBand(kilometersPerHour: $0.speedKmh) == .higher && $0.lighting == nil })
        precondition(steps.contains { $0.speedKmh > 0 && $0.lighting == .braking })
        precondition(steps.contains { $0.speedKmh > 0 && $0.lighting == .accelerating })
        precondition(steps.contains { DrivingSpeedBand(kilometersPerHour: $0.speedKmh) == .low && $0.lighting == nil })
        precondition(steps.allSatisfy { (0..<TripIslandPreviewSequence.duration).contains($0.offset) })
        let legacy = Data(#"{"motion":"moving","speedKmh":20,"distanceMeters":10,"roadTravel":56}"#.utf8)
        let restored = try? JSONDecoder().decode(TripIslandAttributes.ContentState.self, from: legacy)
        precondition(restored?.speedKmh == 20 && restored?.sampledAt == nil && restored?.elapsedStoppedAt == nil)
        let sampled = Date(timeIntervalSinceReferenceDate: 800_000_000)
        let stopped = TripIslandAttributes.ContentState(motion: .slow, speedKmh: 0, distanceMeters: nil,
                                                         sampledAt: sampled, elapsedStoppedAt: sampled)
        let encoded = try? JSONEncoder().encode(stopped)
        precondition(encoded.flatMap { try? JSONDecoder().decode(TripIslandAttributes.ContentState.self, from: $0) } == stopped)
        let waiting = TripIslandPreviewSequence.instrumentState(for: steps[0], startedAt: sampled)
        precondition(waiting.motion == .waiting && waiting.speedKmh == 0 && waiting.elapsedStoppedAt == nil)
        let moving = TripIslandPreviewSequence.instrumentState(for: steps[1], startedAt: sampled)
        precondition(moving.motion == .moving && moving.sampledAt == sampled.addingTimeInterval(8)
                     && moving.elapsedStoppedAt == nil)
        let cruise = steps[3...4].map { TripIslandPreviewSequence.instrumentState(for: $0, startedAt: sampled) }
        precondition(cruise[0].motion == .moving && cruise[0].speedKmh == cruise[1].speedKmh
                     && cruise[0].sampledAt != cruise[1].sampledAt
                     && cruise.allSatisfy { $0.lighting == nil })
        if let last = steps.last {
            let atStop = TripIslandPreviewSequence.instrumentState(for: last, startedAt: sampled)
            let held = TripIslandPreviewSequence.parkedInstrumentState(startedAt: sampled)
            precondition(atStop.motion == .slow && atStop.speedKmh == 0)
            precondition(atStop.elapsedStoppedAt == sampled.addingTimeInterval(25))
            precondition(held.elapsedStoppedAt == atStop.elapsedStoppedAt && held.sampledAt == atStop.sampledAt)
        }
        print("Trip Island: waiting, departure, unchanged cruise speed, braking, parking timer and legacy payload passed")
    }
}
