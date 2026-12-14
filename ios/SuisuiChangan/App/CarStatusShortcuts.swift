import AppIntents
import CryptoKit
import Foundation

/// Minimal, account-scoped copy for Siri. Never fall back to the legacy shared
/// vehicle cache, which has no account or vehicle identifier.
enum CarStatusSiriCache {
    private static let key = "siri.vehicleStatus.snapshot.v1"

    private struct Snapshot: Codable {
        let scope: String
        let fuel: Int?
        let range: Int?
        let voltage: Double?
        let terminalTime: Date?
        let savedAt: Date

        var dialog: String {
            let formatter = DateFormatter()
            formatter.locale = Locale(identifier: "zh_CN")
            formatter.dateFormat = "yyyy年M月d日 H点mm分"
            let timestamp = formatter.string(from: terminalTime ?? savedAt)
            let origin = terminalTime == nil ? "本机保存时间" : "车辆上报时间"
            let fuelText = fuel.map { "剩余油量百分之\($0)" } ?? "油量未提供"
            let rangeText = range.map { "剩余续航\($0)公里" } ?? "续航未提供"
            let voltageText = voltage.map {
                "电瓶电压\($0.formatted(.number.precision(.fractionLength(1))))伏"
            } ?? "电瓶电压未提供"
            return "这是缓存车况。\(origin)是\(timestamp)。\(fuelText)，\(rangeText)，\(voltageText)。"
        }
    }

    static func scope(account: String?, carID: String?) -> String? {
        guard let account, !account.isEmpty, let carID, !carID.isEmpty else { return nil }
        let value = "\(account.utf8.count):\(account)\(carID)"
        return SHA256.hash(data: Data(value.utf8)).map { String(format: "%02x", $0) }.joined()
    }

    private static func currentScope() -> String? {
        guard let token = KeychainStore.get("token"), !token.isEmpty else { return nil }
        return scope(account: KeychainStore.get("phone"), carID: KeychainStore.get("carId"))
    }

    static func save(_ status: VehicleStatus, scope: String, fuel: Int?, range: Int?, voltage: Double?) {
        guard scope == currentScope(), status.updatedAt > .distantPast else { return }
        // Preserve real zeroes, but never turn a missing or invalid reading into a zero.
        let snapshot = Snapshot(
            scope: scope,
            fuel: fuel.flatMap { (0...100).contains($0) ? $0 : nil },
            range: range.flatMap { $0 >= 0 ? $0 : nil },
            voltage: voltage.flatMap { $0.isFinite && $0 > 0 ? $0 : nil },
            terminalTime: status.terminalTime.flatMap {
                $0 > .distantPast && $0 <= status.updatedAt.addingTimeInterval(60) ? $0 : nil
            },
            savedAt: status.updatedAt
        )
        if let data = try? JSONEncoder().encode(snapshot) {
            UserDefaults.standard.set(data, forKey: key)
        }
    }

    static func clear() {
        UserDefaults.standard.removeObject(forKey: key)
    }

    private static func snapshot(for scope: String) -> Snapshot? {
        guard scope == currentScope(),
              let data = UserDefaults.standard.data(forKey: key),
              let snapshot = try? JSONDecoder().decode(Snapshot.self, from: data),
              snapshot.scope == scope else { return nil }
        return snapshot
    }

    static func voltage(for scope: String) -> Double? {
        guard let voltage = snapshot(for: scope)?.voltage,
              voltage.isFinite, (6...16).contains(voltage) else { return nil }
        return voltage
    }

    static func hasSnapshot(for status: VehicleStatus, scope: String) -> Bool {
        guard let snapshot = snapshot(for: scope), status.updatedAt > .distantPast else { return false }
        return snapshot.savedAt == status.updatedAt
    }

    static func readDialog() -> String {
        guard let scope = currentScope() else { return "请先登录并绑定车辆。" }
        guard let snapshot = snapshot(for: scope),
              snapshot.fuel != nil || snapshot.range != nil || snapshot.voltage != nil else {
            return "这辆车还没有可播报的缓存车况。你可以在应用内手动刷新一次。"
        }
        return snapshot.dialog
    }
}

struct ReadCachedCarStatusIntent: AppIntent {
    static let title: LocalizedStringResource = "播报缓存车况"
    static let description = IntentDescription("播报最近保存的油量、续航和电瓶电压，不联网、不唤醒车辆。")
    static let authenticationPolicy: IntentAuthenticationPolicy = .requiresLocalDeviceAuthentication
    static let openAppWhenRun = false

    @available(iOS 26.0, *)
    static let supportedModes: IntentModes = .background

    func perform() async throws -> some IntentResult & ProvidesDialog {
        .result(dialog: IntentDialog(stringLiteral: CarStatusSiriCache.readDialog()))
    }
}

struct CarStatusShortcuts: AppShortcutsProvider {
    static var appShortcuts: [AppShortcut] {
        AppShortcut(
            intent: ReadCachedCarStatusIntent(),
            phrases: [
                "用\(.applicationName)播报车况",
                "查询\(.applicationName)的缓存车况"
            ],
            shortTitle: "播报缓存车况",
            systemImageName: "car.fill"
        )
    }
}
