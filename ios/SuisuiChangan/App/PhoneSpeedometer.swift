import Combine
@preconcurrency import CoreLocation
import Foundation
import UIKit

struct PhoneSpeedReading: Equatable {
    let speedKmh: Double
    let observedAt: Date
    let lightHint: TripIslandAttributes.ContentState.Lighting?
    let hintExpiresAt: Date
    let expiresAt: Date

    func isFresh(at now: Date) -> Bool {
        now < expiresAt && observedAt.timeIntervalSince(now) <= 1
    }
}

/// Device speed in the foreground, continuing behind an active real driving
/// Live Activity. Coordinates and raw fixes aren't retained or uploaded.
@MainActor
final class PhoneSpeedometer: NSObject, ObservableObject, @preconcurrency CLLocationManagerDelegate {
    @Published private(set) var reading: PhoneSpeedReading?
    @Published private(set) var message: String?

    private var manager: CLLocationManager?
    private var enabled = false
    private var foreground = false
    private var continueInBackground = false
    private var requestedPermission = false
    private var startedAt: Date?

    func setEnabled(_ enabled: Bool, foreground: Bool, continueInBackground: Bool = false) {
        guard enabled else {
            stop()
            return
        }
        self.enabled = true
        self.foreground = foreground
        self.continueInBackground = continueInBackground
        guard isActive else {
            // Releasing the manager does not dismiss a pending system prompt.
            // Keep permission intent until the session ends, including during a system prompt.
            releaseManager()
            setMessage("回到 App 后继续测速")
            return
        }
        if let manager {
            manager.allowsBackgroundLocationUpdates = continueInBackground
            checkAuthorization(manager)
        } else {
            let next = CLLocationManager()
            next.activityType = .automotiveNavigation
            next.desiredAccuracy = kCLLocationAccuracyBestForNavigation
            next.distanceFilter = kCLDistanceFilterNone
            next.pausesLocationUpdatesAutomatically = false
            next.allowsBackgroundLocationUpdates = continueInBackground
            next.showsBackgroundLocationIndicator = true
            self.manager = next
            next.delegate = self
            checkAuthorization(next)
        }
    }

    func stop() {
        enabled = false
        foreground = false
        continueInBackground = false
        requestedPermission = false
        releaseManager()
        setMessage(nil)
    }

    private var isActive: Bool {
        enabled && ((foreground && UIApplication.shared.applicationState == .active)
            || (continueInBackground && startedAt != nil))
    }

    private func releaseManager() {
        manager?.delegate = nil
        manager?.stopUpdatingLocation()
        manager?.allowsBackgroundLocationUpdates = false
        manager = nil
        startedAt = nil
        if reading != nil { reading = nil }
    }

    private func setMessage(_ value: String?) {
        if message != value { message = value }
    }

    private func checkAuthorization(_ manager: CLLocationManager) {
        guard self.manager === manager, isActive else { return }
        switch manager.authorizationStatus {
        case .authorizedAlways, .authorizedWhenInUse:
            guard manager.accuracyAuthorization == .fullAccuracy else {
                releaseManager()
                setMessage("手机测速需要精确位置，请在 iPhone 设置中开启。")
                return
            }
            guard startedAt == nil else { return }
            startedAt = Date()
            setMessage("正在等待有效测速信号")
            manager.startUpdatingLocation()
        case .notDetermined:
            setMessage("等待定位授权")
            guard !requestedPermission else { return }
            requestedPermission = true
            manager.requestWhenInUseAuthorization()
        case .restricted, .denied:
            releaseManager()
            setMessage("请在 iPhone 设置中允许 1027EADO 使用 App 期间访问位置。")
        @unknown default:
            releaseManager()
            setMessage("手机定位暂不可用")
        }
    }

    func locationManagerDidChangeAuthorization(_ manager: CLLocationManager) {
        checkAuthorization(manager)
    }

    func locationManager(_ manager: CLLocationManager, didUpdateLocations locations: [CLLocation]) {
        guard self.manager === manager, isActive, let startedAt,
              manager.accuracyAuthorization == .fullAccuracy else { return }
        let now = Date()
        // A callback may contain cached fixes. Ignore those predating this
        // session, with bad accuracy, simulated by software, or out of order.
        guard let fix = locations.filter({
            (-1...3).contains(now.timeIntervalSince($0.timestamp))
                && $0.timestamp >= startedAt
                && $0.timestamp > (reading?.observedAt ?? .distantPast)
                && $0.sourceInformation?.isSimulatedBySoftware != true
                && (0...35).contains($0.horizontalAccuracy)
                && (0...2.5).contains($0.speedAccuracy)
                && (0...(240.0 / 3.6)).contains($0.speed)
        }).max(by: { $0.timestamp < $1.timestamp }) else {
            if reading?.isFresh(at: now) != true { setMessage("测速信号不足，等待新读数") }
            return
        }

        let sampleSpeed = fix.speed * 3.6
        var speed = sampleSpeed
        var lightHint: TripIslandAttributes.ContentState.Lighting?
        var hintExpiresAt = fix.timestamp
        if let previous = reading, fix.timestamp.timeIntervalSince(previous.observedAt) <= 3 {
            let change = sampleSpeed - previous.speedKmh
            // Smooth small fluctuations only; preserve a real zero and respond
            // immediately to a clear acceleration, deceleration, or departure.
            if sampleSpeed > 0, previous.speedKmh > 0, abs(change) < 4 {
                speed = previous.speedKmh + 0.68 * change
            }
            if change >= 4 {
                lightHint = .accelerating
                hintExpiresAt = fix.timestamp.addingTimeInterval(2)
            } else if change <= -4 {
                lightHint = .braking
                hintExpiresAt = fix.timestamp.addingTimeInterval(2)
            } else if fix.timestamp < previous.hintExpiresAt {
                lightHint = previous.lightHint
                hintExpiresAt = previous.hintExpiresAt
            }
        }
        reading = PhoneSpeedReading(speedKmh: speed, observedAt: fix.timestamp, lightHint: lightHint,
                                   hintExpiresAt: hintExpiresAt, expiresAt: fix.timestamp.addingTimeInterval(5))
        setMessage(nil)
    }

    func locationManager(_ manager: CLLocationManager, didFailWithError error: Error) {
        guard self.manager === manager, isActive else { return }
        if let error = error as? CLError {
            switch error.code {
            case .denied:
                checkAuthorization(manager)
                return
            case .locationUnknown, .network:
                if reading?.isFresh(at: Date()) != true { setMessage("测速信号不足，等待新读数") }
                return
            default:
                break
            }
        }
        releaseManager()
        setMessage("手机测速暂不可用，可重新开启后再试。")
    }
}
