import SwiftUI
import UserNotifications

@MainActor
struct MaintenanceReminderView: View {
    let odometer: Double?
    let vehicleScope: String?

    @Environment(\.dismiss) private var dismiss
    @State private var record: MaintenanceReminderRecord?
    @State private var name = "常规保养"
    @State private var usesDate = true
    @State private var usesMileage = false
    @State private var date = Calendar.current.date(byAdding: .month, value: 1, to: .now) ?? .now
    @State private var mileage = ""
    @State private var saving = false
    @State private var confirmRemoval = false
    @State private var message: String?

    init(odometer: Double?, vehicleScope: String? = nil) {
        self.odometer = odometer
        self.vehicleScope = vehicleScope
    }

    var body: some View {
        NavigationStack {
            Form {
                if let record {
                    Section("已保存") {
                        Text(record.name).fontWeight(.semibold)
                        if let date = record.dueDate {
                            LabeledContent("日期", value: date.formatted(date: .abbreviated, time: .shortened))
                        }
                        if let target = record.dueMileage {
                            LabeledContent("目标里程", value: "\(target.formatted()) km")
                        }
                        if record.isDue(odometer: odometer) {
                            Label("已到保养提醒条件", systemImage: "exclamationmark.circle")
                                .foregroundStyle(.orange)
                        }
                    }
                }

                Section("保养项目") {
                    TextField("例如：更换机油", text: $name)
                }

                Section {
                    Toggle("按日期提醒", isOn: $usesDate)
                    if usesDate {
                        DatePicker("提醒时间", selection: $date, displayedComponents: [.date, .hourAndMinute])
                    }
                    Toggle("按里程提醒", isOn: $usesMileage)
                    if usesMileage {
                        LabeledContent("目标里程（km）") {
                            TextField("请输入整数", text: $mileage)
                                .keyboardType(.numberPad)
                                .multilineTextAlignment(.trailing)
                        }
                        LabeledContent("最近一次车辆里程", value: odometerText)
                    }
                } header: {
                    Text("提醒条件")
                } footer: {
                    Text("可以同时设置两个条件。日期提醒由 iPhone 发送；里程只在 App 获取已有车况数据时判断，不会为此单独查询或唤醒车辆。")
                }

                Section {
                    Button(saving ? "正在保存…" : "保存提醒") {
                        Task { await save() }
                    }
                    .fontWeight(.semibold)
                    if record != nil {
                        Button("移除提醒", role: .destructive) { confirmRemoval = true }
                    }
                }
            }
            .disabled(saving)
            .navigationTitle("保养提醒")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("关闭") { dismiss() }.disabled(saving)
                }
            }
            .interactiveDismissDisabled(saving)
            .onAppear(perform: load)
            .confirmationDialog("移除这条保养提醒？", isPresented: $confirmRemoval, titleVisibility: .visible) {
                Button("移除", role: .destructive) {
                    MaintenanceReminderStore.remove(vehicleScope: vehicleScope)
                    record = nil
                }
            }
            .alert("保养提醒", isPresented: Binding(
                get: { message != nil }, set: { if !$0 { message = nil } }
            )) {
                Button("知道了", role: .cancel) { message = nil }
            } message: {
                Text(message ?? "")
            }
        }
    }

    static func checkMileage(odometer: Double?, vehicleScope: String? = nil) async {
        _ = try? await MaintenanceReminderStore.checkMileage(odometer: odometer, vehicleScope: vehicleScope)
    }

    private var odometerText: String {
        guard let odometer = MaintenanceReminderRecord.validMileage(odometer) else { return "暂无车况记录" }
        return "\(Int(odometer.rounded(.down)).formatted()) km"
    }

    private func load() {
        record = MaintenanceReminderStore.load(vehicleScope: vehicleScope)
        guard let record else { return }
        name = record.name
        usesDate = record.dueDate != nil
        usesMileage = record.dueMileage != nil
        if let dueDate = record.dueDate { date = dueDate }
        mileage = record.dueMileage.map(String.init) ?? ""
    }

    private func save() async {
        guard !saving else { return }
        let trimmedName = name.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmedName.isEmpty, trimmedName.count <= 40 else {
            message = "请输入不超过 40 个字符的保养项目。"
            return
        }
        guard usesDate || usesMileage else {
            message = "请至少选择一个提醒条件。"
            return
        }
        let dueMileage = usesMileage ? Int(mileage.trimmingCharacters(in: .whitespacesAndNewlines)) : nil
        if usesMileage, !(dueMileage.map { (1...9_999_999).contains($0) } ?? false) {
            message = "请输入有效的目标里程，单位是公里。"
            return
        }
        let dueDate = usesDate ? date : nil
        saving = true
        defer { saving = false }
        do {
            try MaintenanceReminderStore.save(
                name: trimmedName, dueDate: dueDate, dueMileage: dueMileage, vehicleScope: vehicleScope
            )
            record = MaintenanceReminderStore.load(vehicleScope: vehicleScope)
        } catch {
            message = "无法在本机保存保养提醒，请重试。"
            return
        }
        do {
            guard try await MaintenanceReminderStore.notificationPermission(requestIfNeeded: true) else {
                message = "已保存到本机。要接收系统通知，请在 iPhone 设置中允许 1027EADO 发送通知。"
                return
            }
            try await MaintenanceReminderStore.scheduleDate(vehicleScope: vehicleScope)
            try await MaintenanceReminderStore.checkMileage(odometer: odometer, vehicleScope: vehicleScope)
            record = MaintenanceReminderStore.load(vehicleScope: vehicleScope)
            message = "已保存到本机。"
        } catch {
            message = "已保存到本机，但暂时无法安排系统通知。可稍后重新保存。"
        }
    }
}

private struct MaintenanceReminderRecord: Codable {
    var id = UUID()
    let name: String
    let dueDate: Date?
    let dueMileage: Int?
    var dateScheduled = false
    var mileageNotified = false

    var dateID: String { "1027EADO.maintenance.\(id.uuidString).date" }
    var mileageID: String { "1027EADO.maintenance.\(id.uuidString).mileage" }

    static func validMileage(_ value: Double?) -> Double? {
        guard let value, value.isFinite, value > 0, value <= 9_999_999 else { return nil }
        return value
    }

    func hasReachedMileage(_ odometer: Double?) -> Bool {
        guard let dueMileage, let current = Self.validMileage(odometer) else { return false }
        return current >= Double(dueMileage)
    }

    func isDue(odometer: Double?) -> Bool {
        dueDate.map { $0 <= .now } == true || mileageNotified || hasReachedMileage(odometer)
    }
}

@MainActor
private enum MaintenanceReminderStore {
    private static let center = UNUserNotificationCenter.current()
    private static var inFlight: Set<String> = []

    private static func key(_ scope: String?) -> String {
        "maintenance.reminder.v1." + (scope ?? "device")
    }

    static func load(vehicleScope: String?) -> MaintenanceReminderRecord? {
        guard let data = UserDefaults.standard.data(forKey: key(vehicleScope)) else { return nil }
        return try? JSONDecoder().decode(MaintenanceReminderRecord.self, from: data)
    }

    private static func persist(_ record: MaintenanceReminderRecord, vehicleScope: String?) throws {
        let data = try JSONEncoder().encode(record)
        UserDefaults.standard.set(data, forKey: key(vehicleScope))
    }

    static func save(name: String, dueDate: Date?, dueMileage: Int?, vehicleScope: String?) throws {
        let previous = load(vehicleScope: vehicleScope)
        if let previous, previous.name == name, previous.dueDate == dueDate, previous.dueMileage == dueMileage {
            return
        }
        let record = MaintenanceReminderRecord(
            name: name, dueDate: dueDate, dueMileage: dueMileage,
            mileageNotified: previous.map { $0.dueMileage == dueMileage && $0.mileageNotified } ?? false
        )
        try persist(record, vehicleScope: vehicleScope)
        if let previous { removeNotifications(previous) }
    }

    static func remove(vehicleScope: String?) {
        guard let previous = load(vehicleScope: vehicleScope) else { return }
        UserDefaults.standard.removeObject(forKey: key(vehicleScope))
        removeNotifications(previous)
    }

    private static func removeNotifications(_ record: MaintenanceReminderRecord) {
        let identifiers = [record.dateID, record.mileageID]
        center.removePendingNotificationRequests(withIdentifiers: identifiers)
        center.removeDeliveredNotifications(withIdentifiers: identifiers)
    }

    static func notificationPermission(requestIfNeeded: Bool) async throws -> Bool {
        let status = await center.notificationSettings().authorizationStatus
        switch status {
        case .authorized, .provisional, .ephemeral: return true
        case .notDetermined where requestIfNeeded:
            return try await center.requestAuthorization(options: [.alert, .sound])
        default: return false
        }
    }

    static func scheduleDate(vehicleScope: String?) async throws {
        guard let record = load(vehicleScope: vehicleScope), let date = record.dueDate,
              !record.dateScheduled, inFlight.insert(record.dateID).inserted else { return }
        defer { inFlight.remove(record.dateID) }

        let content = UNMutableNotificationContent()
        content.title = "保养日期提醒"
        content.body = record.name
        content.sound = .default
        let seconds = date.timeIntervalSinceNow
        let trigger: UNNotificationTrigger
        if seconds >= 60 {
            let components = Calendar.current.dateComponents([.year, .month, .day, .hour, .minute], from: date)
            trigger = UNCalendarNotificationTrigger(dateMatching: components, repeats: false)
        } else {
            trigger = UNTimeIntervalNotificationTrigger(timeInterval: max(1, seconds), repeats: false)
        }
        try await center.add(UNNotificationRequest(identifier: record.dateID, content: content, trigger: trigger))
        guard var current = load(vehicleScope: vehicleScope), current.id == record.id else {
            center.removePendingNotificationRequests(withIdentifiers: [record.dateID])
            return
        }
        current.dateScheduled = true
        try persist(current, vehicleScope: vehicleScope)
    }

    static func checkMileage(odometer: Double?, vehicleScope: String?) async throws {
        guard let record = load(vehicleScope: vehicleScope), let target = record.dueMileage,
              !record.mileageNotified, record.hasReachedMileage(odometer),
              inFlight.insert(record.mileageID).inserted else { return }
        defer { inFlight.remove(record.mileageID) }
        guard try await notificationPermission(requestIfNeeded: false),
              load(vehicleScope: vehicleScope)?.id == record.id else { return }

        let content = UNMutableNotificationContent()
        content.title = "保养里程提醒"
        content.body = "\(record.name) · 已达到 \(target.formatted()) km。"
        content.sound = .default
        let trigger = UNTimeIntervalNotificationTrigger(timeInterval: 1, repeats: false)
        try await center.add(UNNotificationRequest(identifier: record.mileageID, content: content, trigger: trigger))
        guard var current = load(vehicleScope: vehicleScope), current.id == record.id else {
            center.removePendingNotificationRequests(withIdentifiers: [record.mileageID])
            return
        }
        current.mileageNotified = true
        try persist(current, vehicleScope: vehicleScope)
    }
}
