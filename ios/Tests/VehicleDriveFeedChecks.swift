import Foundation

@main
enum VehicleDriveFeedChecks {
    static func main() {
        let now = Date(timeIntervalSinceReferenceDate: 800_000_000)
        var feed = VehicleDriveFeed()
        feed.observe(scope: "a", speedKmh: nil, sampledAt: now, reportedOnline: true, now: now)
        precondition(feed.reading == nil)
        feed.observe(scope: "a", speedKmh: 12, sampledAt: now, reportedOnline: true, now: now)
        precondition(feed.reading?.speedKmh == 12 && feed.reading?.lightHint == nil)
        let later = now.addingTimeInterval(6)
        feed.observe(scope: "a", speedKmh: 40, sampledAt: later, reportedOnline: true, now: later)
        precondition(feed.reading?.lightHint == .accelerating)
        feed.observe(scope: "a", speedKmh: 0, sampledAt: now, reportedOnline: true, now: later)
        precondition(feed.reading?.speedKmh == 40, "out-of-order samples cannot stop the car")
        let stop = later.addingTimeInterval(5)
        feed.observe(scope: "a", speedKmh: 0, sampledAt: stop, reportedOnline: true, now: stop)
        precondition(feed.reading?.speedKmh == 0 && feed.reading?.lightHint == .braking)
        precondition(feed.reading?.isFresh(at: stop.addingTimeInterval(90)) == false)
        feed.observe(scope: "a", speedKmh: 40, sampledAt: now, reportedOnline: false, now: stop)
        precondition(feed.reading == nil)
        feed.observe(scope: "b", speedKmh: 20, sampledAt: stop, reportedOnline: true, now: stop)
        precondition(feed.reading?.lightHint == nil, "account/vehicle switches cannot RGB-animate against old data")
        feed.observe(scope: nil, speedKmh: 20, sampledAt: stop, reportedOnline: true, now: stop)
        precondition(feed.reading == nil)
        print("Vehicle drive feed: missing vs zero, scope, stale data, ordering and motion hints passed")
    }
}
