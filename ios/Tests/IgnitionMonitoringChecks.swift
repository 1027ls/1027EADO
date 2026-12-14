import Foundation

@main
enum IgnitionMonitoringChecks {
    static func main() {
        let base = Date(timeIntervalSinceReferenceDate: 10_000)
        var policy = IgnitionMonitoringPolicy()
        precondition(!policy.isRunning(at: base))
        precondition(IgnitionMonitoringPolicy.idleInterval == 300)
        precondition(IgnitionMonitoringPolicy.runningInterval == 25)

        func sample(_ offset: TimeInterval?, _ engineStatus: Int? = 2, online: Bool? = true) -> VehicleStatus {
            var status = VehicleStatus()
            status.engineStatusRaw = engineStatus
            status.terminalTime = offset.map { base.addingTimeInterval($0) }
            status.engineStatusReportedAt = status.terminalTime
            status.reportedOnline = online
            return status
        }

        var untrustworthy = sample(nil)
        untrustworthy.engineStatusReportedAt = base
        precondition(!policy.observe(untrustworthy, now: base), "checkTime without a terminal report is not ignition evidence")
        precondition(DrivingIgnitionObservation(scope: "current", status: untrustworthy, now: base) == nil)
        precondition(DrivingIgnitionObservation(scope: "current", status: sample(0, online: false), now: base) == nil)
        precondition(DrivingIgnitionObservation(scope: "current", status: sample(0, 1), now: base) == nil)
        precondition(DrivingIgnitionObservation(scope: "current", status: sample(0, nil), now: base) == nil)
        precondition(DrivingIgnitionObservation(scope: "current", status: sample(7), now: base) == nil)
        precondition(DrivingIgnitionObservation(scope: "current", status: sample(-60), now: base) == nil)
        let latest = DrivingIgnitionObservation(scope: "current", status: sample(-1), now: base)
        precondition(latest?.scope == "current" && latest?.observedAt == base.addingTimeInterval(-1))
        precondition(latest?.isFresh(at: base.addingTimeInterval(59)) == false,
                     "Foreground delivery may not renew an old terminal observation")
        precondition(!policy.observe(sample(7), now: base), "future observations are invalid")
        precondition(policy.observe(sample(0), now: base))
        precondition(policy.runningUntil == base.addingTimeInterval(60))
        precondition(policy.observe(sample(0), now: base.addingTimeInterval(25)))
        precondition(policy.runningUntil == base.addingTimeInterval(60), "duplicate does not renew")
        precondition(!policy.isRunning(at: base.addingTimeInterval(60)))
        precondition(!policy.observe(sample(0), now: base.addingTimeInterval(60)))
        precondition(policy.observe(sample(50), now: base.addingTimeInterval(61)))
        precondition(policy.runningUntil == base.addingTimeInterval(110))

        precondition(!policy.observe(sample(62, nil), now: base.addingTimeInterval(62)))
        precondition(!policy.observe(sample(62), now: base.addingTimeInterval(63)), "same sample cannot restore a lost lease")
        precondition(policy.observe(sample(63), now: base.addingTimeInterval(64)))
        precondition(!policy.observe(sample(64, online: false), now: base.addingTimeInterval(64)))
        precondition(policy.observe(sample(65), now: base.addingTimeInterval(65)))
        policy.loseRunningEvidence()
        precondition(!policy.observe(sample(65), now: base.addingTimeInterval(66)), "transport failure ends fast polling")
        precondition(policy.observe(sample(66), now: base.addingTimeInterval(66)))
        precondition(!policy.observe(sample(61), now: base.addingTimeInterval(67)), "out-of-order data cannot renew the lease")

        precondition(IgnitionMonitoringPolicy.shouldPause(voltage: 11.9, below: 12.2))
        precondition(!IgnitionMonitoringPolicy.shouldPause(voltage: 12.2, below: 12.2))
        precondition(!IgnitionMonitoringPolicy.shouldPause(voltage: nil, below: 12.2))
        print("Ignition monitor: terminal time, idle/running leases, failures, and low-voltage pause passed")
    }
}
