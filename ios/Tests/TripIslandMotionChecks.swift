import Foundation

@main
enum TripIslandMotionChecks {
    static func main() {
        precondition(DrivingSpeedBand(kilometersPerHour: nil) == nil)
        precondition(DrivingSpeedBand(kilometersPerHour: -1) == nil)
        precondition(DrivingSpeedBand(kilometersPerHour: 0) == .stationary)
        precondition(DrivingSpeedBand(kilometersPerHour: 1) == .low)
        precondition(DrivingSpeedBand(kilometersPerHour: 19) == .low)
        precondition(DrivingSpeedBand(kilometersPerHour: 20) == .cruise)
        precondition(DrivingSpeedBand(kilometersPerHour: 59) == .cruise)
        precondition(DrivingSpeedBand(kilometersPerHour: 60) == .higher)
        precondition(DrivingSpeedBand(kilometersPerHour: 240) == .higher)
        precondition(DrivingSpeedBand(kilometersPerHour: 241) == nil)
        let now = Date(timeIntervalSince1970: 1_800_000_000)
        precondition(TripIslandMotionPolicy.phoneSpeed(0, sampledAt: now, now: now) == 0)
        precondition(TripIslandMotionPolicy.phoneSpeed(34, sampledAt: now.addingTimeInterval(-44), now: now) == 34)
        precondition(TripIslandMotionPolicy.phoneSpeed(34, sampledAt: now.addingTimeInterval(-45), now: now) == nil)
        precondition(TripIslandMotionPolicy.phoneSpeed(34, sampledAt: nil, now: now) == nil)
        precondition(TripIslandMotionPolicy.phoneSpeed(-1, sampledAt: now, now: now) == nil)
        precondition(TripIslandMotionPolicy.vehicleSpeed(26.6, sampledAt: now, reportedOnline: nil, now: now) == 27)
        precondition(TripIslandMotionPolicy.vehicleSpeed(0, sampledAt: now, reportedOnline: true, now: now) == nil)
        precondition(TripIslandMotionPolicy.vehicleSpeed(30, sampledAt: now, reportedOnline: false, now: now) == nil)
        precondition(TripIslandMotionPolicy.vehicleSpeed(30, sampledAt: nil, reportedOnline: true, now: now) == nil)
        precondition(TripIslandMotionPolicy.vehicleSpeed(30, sampledAt: now.addingTimeInterval(8), reportedOnline: true, now: now) == nil)
        precondition(TripIslandMotionPolicy.vehicleSpeed(30, sampledAt: now.addingTimeInterval(-90), reportedOnline: true, now: now) == nil)
        precondition(TripIslandMotionPolicy.vehicleSpeed(.nan, sampledAt: now, reportedOnline: true, now: now) == nil)
        let priorMotion = now.addingTimeInterval(-20)
        precondition(TripIslandMotionPolicy.confirmsVehicleStop(speedKmh: 0, sampledAt: now,
                                                               previousMovingAt: priorMotion, now: now))
        precondition(!TripIslandMotionPolicy.confirmsVehicleStop(speedKmh: nil, sampledAt: now,
                                                                previousMovingAt: priorMotion, now: now))
        precondition(!TripIslandMotionPolicy.confirmsVehicleStop(speedKmh: 0, sampledAt: priorMotion,
                                                                previousMovingAt: priorMotion, now: now))
        precondition(!TripIslandMotionPolicy.confirmsVehicleStop(speedKmh: 0, sampledAt: now.addingTimeInterval(-15),
                                                                previousMovingAt: priorMotion, now: now))
        precondition(TripIslandMotionPolicy.vehicleActivityExpiry(staleDate: now, parked: false) == now.addingTimeInterval(30))
        precondition(TripIslandMotionPolicy.vehicleActivityExpiry(staleDate: now, parked: true) == now)

        let phone = TripIslandAttributes(source: .phoneTrack, startedAt: now)
        let vehicle = TripIslandAttributes(source: .vehicleStatus, startedAt: now)
        let laterPhoneTrip = TripIslandAttributes(source: .phoneTrack, startedAt: now.addingTimeInterval(10))
        var tracker = TripIslandLightingTracker()
        func cue(_ trip: TripIslandAttributes, _ speed: Int?, _ offset: TimeInterval, age: TimeInterval = 0)
            -> TripIslandAttributes.ContentState.Lighting? {
            let sampleTime = now.addingTimeInterval(offset)
            return tracker.lighting(for: trip, speedKmh: speed, sampledAt: sampleTime,
                                    now: sampleTime.addingTimeInterval(age))
        }
        precondition(cue(phone, 12, 0) == nil)
        precondition(cue(phone, 23, 2) == .accelerating)
        precondition(cue(phone, 23, 2, age: 1) == .accelerating)
        precondition(cue(phone, 40, 2) == nil)
        precondition(cue(phone, 100, 1) == nil)
        precondition(cue(phone, 25, 3) == nil)
        precondition(cue(phone, 21, 5) == .braking)
        precondition(cue(phone, 0, 7) == .braking)
        precondition(cue(phone, 0, 8) == nil)
        precondition(cue(vehicle, 60, 9) == nil)
        precondition(cue(vehicle, 55, 10) == .braking)
        precondition(cue(laterPhoneTrip, 20, 11) == nil)
        precondition(cue(laterPhoneTrip, 0, 42) == nil)
        precondition(cue(laterPhoneTrip, 20, 43, age: 31) == nil)
        precondition(cue(laterPhoneTrip, 65, 74) == nil)
        precondition(cue(laterPhoneTrip, nil, 75) == nil)
        precondition(cue(laterPhoneTrip, 25, 76) == nil)

        let legacyJSON = Data(#"{"motion":"moving","speedKmh":18}"#.utf8)
        let legacy = try! JSONDecoder().decode(TripIslandAttributes.ContentState.self, from: legacyJSON)
        precondition(legacy.speedKmh == 18 && legacy.lighting == nil)

        func dashboard(_ speed: Double, _ offset: TimeInterval, age: TimeInterval = 0,
                       lighting: TripIslandAttributes.ContentState.Lighting? = nil,
                       previous: PhoneDashboardActivityPolicy.Publication? = nil)
            -> PhoneDashboardActivityPolicy.Publication? {
            let observed = now.addingTimeInterval(offset)
            return PhoneDashboardActivityPolicy.publication(speedKmh: speed, observedAt: observed,
                                                            lighting: lighting, now: observed.addingTimeInterval(age),
                                                            previous: previous)
        }
        let initial = dashboard(32, 0)!
        precondition(initial.state.speedKmh == 32 && initial.state.motion == .moving)
        precondition(initial.staleDate == now.addingTimeInterval(10))
        // Ordinary changes must reach the Live Activity on the next one-second
        // GPS observation, rather than waiting for the old five-second gate.
        let nextSecond = dashboard(33, 1, previous: initial)!
        precondition(nextSecond.state.speedKmh == 33 && nextSecond.state.sampledAt == now.addingTimeInterval(1))
        precondition(dashboard(48, 3, previous: initial)?.state.speedKmh == 48)
        precondition(dashboard(48, 5, lighting: .accelerating, previous: initial)?.state.lighting == .accelerating)
        precondition(dashboard(43, 1.5, lighting: .accelerating, previous: initial)?.state.lighting == .accelerating)
        precondition(dashboard(22, 0.79, lighting: .braking, previous: initial) == nil)
        precondition(dashboard(33, 0.98, previous: initial)?.state.speedKmh == 33)
        let braking = dashboard(24, 1.5, lighting: .braking, previous: initial)!
        precondition(braking.state.lighting == .braking && braking.state.speedKmh == 24)
        precondition(dashboard(23, 1.7, lighting: .braking, previous: braking) == nil)
        precondition(dashboard(22, 3, previous: braking)?.state.lighting == nil &&
                     dashboard(22, 3, previous: braking) != nil)
        precondition(dashboard(70, 3, previous: initial)?.state.speedKmh == 70)
        let nearEdge = dashboard(59, 0)!
        precondition(dashboard(61, 1, previous: nearEdge)?.state.speedKmh == 61)
        precondition(dashboard(32, 4.9, previous: initial) == nil)
        precondition(dashboard(32, 5, previous: initial)?.staleDate == now.addingTimeInterval(15))
        precondition(dashboard(32, 8, previous: initial)?.staleDate == now.addingTimeInterval(18))
        precondition(dashboard(0, 0.5, previous: initial) == nil)
        let stopped = dashboard(0, 1, lighting: .braking, previous: initial)!
        precondition(stopped.state.speedKmh == 0 && stopped.state.elapsedStoppedAt == nil)
        precondition(dashboard(0.4, 3, previous: stopped)?.state.speedKmh == 1)
        precondition(dashboard(0.4, 6, previous: stopped)?.state.speedKmh == 1)
        precondition(dashboard(9, 2, previous: stopped)?.state.motion == .moving)
        precondition(dashboard(9, 0, age: 10, previous: initial) == nil)
        precondition(dashboard(10, 12, age: 5) == nil)
        precondition(dashboard(10, 12, age: -1.1) == nil)
        precondition(dashboard(.infinity, 12) == nil)
        precondition(dashboard(35, 0, age: 3, previous: initial) == nil) // never republish an old fix
        let recovered = dashboard(35, 20, previous: initial)!
        precondition(recovered.state.sampledAt == now.addingTimeInterval(20))
        precondition(dashboard(36, 19, age: 2, previous: recovered) == nil) // reject out-of-order fixes
        var accelerating = initial
        for second in 1...12 {
            accelerating = dashboard(32 + Double(second), Double(second), previous: accelerating)!
            precondition(accelerating.state.speedKmh == 32 + second)
        }
        print("Trip Island: motion, lighting, legacy payload, and phone Live Activity freshness/throttling passed")
    }
}
