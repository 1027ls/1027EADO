import Contacts
import CoreLocation
import MapKit
import SwiftUI

struct RecentParkingLocationCard: View {
    let location: RecentParkingLocation?
    let readFailed: Bool
    let openMap: () -> Void

    @Environment(\.scenePhase) private var scenePhase
    @State private var address: String?
    @State private var addressKey: TrackAddressKey?
    @State private var lookupFinished = false

    private var pointKey: TrackAddressKey? {
        location.flatMap { $0.isValid ? TrackAddressKey(point: $0.point, scope: $0.vehicleScope) : nil }
    }

    var body: some View {
        let key = pointKey
        let visibleAddress = addressKey == key ? address : nil
        Button(action: openMap) {
            HStack(alignment: .center, spacing: 12) {
                Image(systemName: "parkingsign.circle.fill")
                    .font(.system(size: 31, weight: .medium))
                    .foregroundStyle(.tint)
                    .accessibilityHidden(true)
                VStack(alignment: .leading, spacing: 4) {
                    Text("最近停车点").font(.subheadline.weight(.semibold))
                    if let location, key != nil {
                        Text(TripDateCodec.timestamp(location.recordedAt))
                            .font(.subheadline.monospacedDigit())
                        Text(visibleAddress ?? (addressKey == key && lookupFinished
                            ? "地址暂不可用，点此查看地图" : "正在查询停车地址…"))
                            .font(.caption).foregroundStyle(.secondary)
                            .fixedSize(horizontal: false, vertical: true)
                    } else {
                        Text(readFailed ? "停车记录暂不可读取" : "同步车机轨迹后显示停车位置")
                            .font(.caption).foregroundStyle(.secondary)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                if key != nil {
                    Image(systemName: "map")
                        .font(.subheadline.weight(.medium)).foregroundStyle(.tint)
                        .accessibilityHidden(true)
                }
            }
            .padding(14)
            .frame(maxWidth: .infinity, alignment: .leading)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .disabled(key == nil)
        .accessibilityHint(key == nil ? "" : "在地图中查看车机最后记录的位置")
        .task(id: TrackAddressRequest(key: key, active: scenePhase == .active)) {
            guard scenePhase == .active, let location, let key else { return }
            if addressKey != key { address = nil; lookupFinished = false; addressKey = key }
            let result = await TrackAddressLookup.address(for: location.point, vehicleScope: location.vehicleScope)
            guard !Task.isCancelled else { return }
            addressKey = key; address = result; lookupFinished = true
        }
    }
}

/// Address lookup for already recorded raw GPS fixes. Never changes or reprojects a point.
@MainActor
enum TrackAddressLookup {
    private static let cache = TrackAddressCache()

    static func address(for point: PhoneTrackPoint, vehicleScope: String?) async -> String? {
        guard point.isUsable, !Task.isCancelled else { return nil }
        let key = TrackAddressKey(point: point, scope: vehicleScope)
        let address = await cache.lookup(point, key: key)
        return Task.isCancelled ? nil : address
    }
}

private struct TrackAddressKey: Hashable {
    let scope: String?
    let latitude: Double
    let longitude: Double

    init(point: PhoneTrackPoint, scope: String?) {
        self.scope = scope; latitude = point.latitude; longitude = point.longitude
    }
}

private struct TrackAddressRequest: Equatable {
    let key: TrackAddressKey?
    let active: Bool
}

/// Process-local cache shared by the parking card and explicitly opened trip endpoints.
@MainActor
private final class TrackAddressCache {
    private struct Entry { let address: String?; let expires: Date }
    private var entries: [TrackAddressKey: Entry] = [:]
    private var pending: [TrackAddressKey: Task<String?, Never>] = [:]

    func lookup(_ point: PhoneTrackPoint, key: TrackAddressKey) async -> String? {
        if let entry = entries[key], entry.expires > Date() { return entry.address }
        if let task = pending[key] { return await task.value }
        // Do not restart an in-flight request when a tab disappears. It may finish
        // and cache its own key, while cancelled callers discard the old result.
        let task = Task { @MainActor in
            await TrackAddressJob().run(latitude: point.latitude, longitude: point.longitude)
        }
        pending[key] = task
        let address = await task.value
        pending[key] = nil
        entries = entries.filter { $0.value.expires > Date() }
        if entries.count >= 12, let oldest = entries.min(by: { $0.value.expires < $1.value.expires })?.key {
            entries.removeValue(forKey: oldest)
        }
        entries[key] = Entry(address: address, expires: Date().addingTimeInterval(address == nil ? 120 : 86_400))
        return address
    }
}

@MainActor
private final class TrackAddressJob {
    private var continuation: CheckedContinuation<String?, Never>?
    private var cancelRequest: (() -> Void)?
    private var deadline: Task<Void, Never>?

    func run(latitude: Double, longitude: Double) async -> String? {
        let address: String? = await withCheckedContinuation { continuation in
            self.continuation = continuation
            deadline = Task { @MainActor [weak self] in
                do { try await Task.sleep(for: .seconds(8)) }
                catch { return }
                self?.finish(nil)
            }
            let point = CLLocation(latitude: latitude, longitude: longitude)
            let locale = Locale(identifier: "zh_CN")
            if #available(iOS 26.0, *) {
                guard let request = MKReverseGeocodingRequest(location: point) else { finish(nil); return }
                request.preferredLocale = locale
                cancelRequest = { request.cancel() }
                request.getMapItems { [weak self] items, _ in
                    let address = items?.lazy.compactMap { item in
                        Self.clean(item.addressRepresentations?.fullAddress(includingRegion: false, singleLine: true))
                            ?? Self.clean(item.address?.fullAddress)
                    }.first
                    self?.finish(address)
                }
            } else {
                let geocoder = CLGeocoder()
                cancelRequest = { geocoder.cancelGeocode() }
                geocoder.reverseGeocodeLocation(point, preferredLocale: locale) { [weak self] placemarks, _ in
                    let address = placemarks?.lazy.compactMap(Self.legacyAddress).first
                    Task { @MainActor [weak self] in self?.finish(address) }
                }
            }
        }
        withExtendedLifetime(self) {}
        return address
    }

    private func finish(_ address: String?) {
        guard let continuation else { return }
        self.continuation = nil
        deadline?.cancel(); deadline = nil
        let cancel = cancelRequest; cancelRequest = nil
        cancel?()
        continuation.resume(returning: address)
    }

    nonisolated private static func legacyAddress(_ placemark: CLPlacemark) -> String? {
        if let postal = placemark.postalAddress,
           let address = clean(CNPostalAddressFormatter.string(from: postal, style: .mailingAddress)) {
            return address
        }
        var parts: [String] = []
        for field in [placemark.administrativeArea, placemark.locality, placemark.subLocality,
                      placemark.thoroughfare, placemark.subThoroughfare] {
            if let value = clean(field), !parts.contains(value) { parts.append(value) }
        }
        return clean(parts.joined(separator: " "))
    }

    nonisolated private static func clean(_ value: String?) -> String? {
        guard let value else { return nil }
        let text = value.components(separatedBy: .whitespacesAndNewlines).filter { !$0.isEmpty }.joined(separator: " ")
        // A coordinate-only response is not an address. The map still remains available.
        let coordinateCharacters = CharacterSet(charactersIn: "0123456789+−-.,，°′″'\"()（）NSEWnsew北南东西经纬度:： ")
        guard !text.isEmpty, text.rangeOfCharacter(from: .letters) != nil,
              text.rangeOfCharacter(from: coordinateCharacters.inverted) != nil else { return nil }
        return text
    }
}
