import AVFoundation
@preconcurrency import CoreLocation
import ImageIO
import PhotosUI
import SwiftUI
import UIKit
import UserNotifications

struct ParkingAssistantView: View {
    @Environment(\.dismiss) private var dismiss
    @StateObject private var locator = ParkingLocator()
    @State private var record: ParkingRecord?
    @State private var garage = ""
    @State private var floor = ""
    @State private var spot = ""
    @State private var point: ParkingPoint?
    @State private var photo: Data?
    @State private var photoItem: PhotosPickerItem?
    @State private var showPhoto = false
    @State private var showCamera = false
    @State private var loadingPhoto = false
    @State private var reminderOn = false
    @State private var expiresAt = Date().addingTimeInterval(7_200)
    @State private var leadMinutes = 15
    @State private var pendingFireDate: Date?
    @State private var hasLoaded = false
    @State private var loadFailed = false
    @State private var saving = false
    @State private var showEndConfirmation = false
    @State private var message: String?

    private let store = ParkingStore()
    private let notifications = UNUserNotificationCenter.current()

    var body: some View {
        NavigationStack {
            Form {
                if !hasLoaded {
                    ProgressView("加载停车记录…")
                } else if loadFailed {
                    ContentUnavailableView("无法读取停车记录", systemImage: "exclamationmark.circle",
                                           description: Text("原记录未被覆盖。锁屏解锁后可重试。"))
                    Button("重试") { Task { await load() } }
                } else {
                    recordSection
                    placeSection
                    photoSection
                    reminderSection
                    Section {
                        Button(record == nil ? "保存停车记录" : "保存修改") {
                            Task { await save() }
                        }
                        .fontWeight(.semibold)
                        .disabled(loadingPhoto)
                        if record != nil {
                            Button("结束停车", role: .destructive) { showEndConfirmation = true }
                        }
                    }
                }
            }
            .disabled(saving)
            .navigationTitle("停车助手")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("关闭") { dismiss() }.disabled(saving)
                }
            }
            .task {
                if !hasLoaded { await load() }
            }
            .task(id: photoItem) {
                if let item = photoItem { await loadPhoto(item) }
            }
            .onChange(of: locator.result) { _, newValue in
                if let newValue { point = newValue }
            }
            .onDisappear { locator.cancel() }
            .interactiveDismissDisabled(saving)
            .confirmationDialog("结束这次停车？", isPresented: $showEndConfirmation, titleVisibility: .visible) {
                Button("结束停车", role: .destructive, action: endParking)
                Button("取消", role: .cancel) {}
            } message: {
                Text("这会清除本机的车位、照片和对应提醒。")
            }
            .alert("停车助手", isPresented: Binding(
                get: { message != nil }, set: { if !$0 { message = nil } }
            )) {
                Button("知道了", role: .cancel) { message = nil }
            } message: {
                Text(message ?? "")
            }
            .fullScreenCover(isPresented: $showCamera) {
                ParkingCamera { image in
                    showCamera = false
                    if let image {
                        if let bytes = ParkingPhoto.compress(image) {
                            photo = bytes
                        } else {
                            message = "照片处理失败，请重新拍摄。"
                        }
                    }
                }
                .ignoresSafeArea()
            }
            .sheet(isPresented: $showPhoto) {
                NavigationStack {
                    ZStack {
                        Color.black.ignoresSafeArea()
                        if let photo, let image = UIImage(data: photo) {
                            Image(uiImage: image).resizable().scaledToFit().accessibilityLabel("停车照片")
                        }
                    }
                    .navigationTitle("停车照片")
                    .navigationBarTitleDisplayMode(.inline)
                    .toolbar {
                        ToolbarItem(placement: .confirmationAction) {
                            Button("完成") { showPhoto = false }
                        }
                    }
                }
            }
        }
    }

    @ViewBuilder private var recordSection: some View {
        Section("当前停车") {
            if let record {
                Label(record.summary, systemImage: "parkingsign.circle.fill")
                LabeledContent("停车时间") {
                    Text(record.parkedAt, format: .dateTime.month().day().hour().minute())
                }
                if let url = record.point?.walkingURL(place: "停车位置") {
                    Button {
                        openAmap(url)
                    } label: {
                        Label("打开高德步行找车", systemImage: "figure.walk")
                    }
                    Text("室内请以楼层和车位号为准。")
                        .font(.footnote).foregroundStyle(.secondary)
                }
            } else {
                Text("还没有停车记录")
                    .foregroundStyle(.secondary)
            }
        }
    }

    private var placeSection: some View {
        Section {
            TextField("例如：万达地下停车场", text: $garage)
                .accessibilityLabel("停车场")
                .labeledParkingField("停车场")
            TextField("例如：B2", text: $floor)
                .textInputAutocapitalization(.characters)
                .accessibilityLabel("楼层")
                .labeledParkingField("楼层")
            TextField("例如：C 区 128", text: $spot)
                .textInputAutocapitalization(.characters)
                .accessibilityLabel("车位")
                .labeledParkingField("车位")

            if locator.locating {
                HStack {
                    ProgressView()
                    Text("正在获取手机定位…")
                    Spacer()
                    Button("取消", action: locator.cancel).buttonStyle(.borderless)
                }
            } else {
                Button {
                    locator.locate()
                } label: {
                    Label(point == nil ? "记录手机位置" : "重新定位", systemImage: "location")
                }
            }
            if let point {
                HStack {
                    Label(point.accuracy <= 100 ? "定位精度约 \(Int(point.accuracy.rounded())) 米" : "定位精度较低",
                          systemImage: point.accuracy <= 100 ? "checkmark.circle" : "location.slash")
                        .font(.subheadline)
                        .foregroundStyle(.secondary)
                    Spacer()
                    Button("移除", role: .destructive) { self.point = nil }.buttonStyle(.borderless)
                }
            }
            if let error = locator.error {
                Text(error).font(.footnote).foregroundStyle(.secondary)
            }
        } header: {
            Text("车位信息")
        } footer: {
            Text("地下车库可以只记停车场、楼层和车位。不唤醒车辆，不在后台定位。")
        }
    }

    private var photoSection: some View {
        Section {
            if let photo, let image = UIImage(data: photo) {
                Button {
                    showPhoto = true
                } label: {
                    Image(uiImage: image)
                        .resizable()
                        .scaledToFit()
                        .frame(maxWidth: .infinity)
                        .frame(height: 140)
                        .accessibilityLabel("查看停车照片")
                }
                .buttonStyle(.plain)
            }
            if UIImagePickerController.isSourceTypeAvailable(.camera) {
                Button {
                    Task { await openCamera() }
                } label: {
                    Label("手机拍照", systemImage: "camera")
                }
                .disabled(loadingPhoto)
            }
            PhotosPicker(selection: $photoItem, matching: .images) {
                Label("从相册选照片", systemImage: "photo.on.rectangle")
            }
            .disabled(loadingPhoto)
            if loadingPhoto {
                ProgressView("正在读取照片…")
            }
            if photo != nil {
                Button("移除照片", role: .destructive) { photo = nil }.disabled(loadingPhoto)
            }
        } header: {
            Text("停车照片（可选）")
        } footer: {
            Text("可拍下车位号或电梯口。照片仅保存在本机，结束停车后清除。")
        }
    }

    private var reminderSection: some View {
        Section {
            Toggle("停车到期提醒", isOn: $reminderOn)
            if reminderOn {
                DatePicker("到期时间", selection: $expiresAt, displayedComponents: [.date, .hourAndMinute])
                Picker("提前提醒", selection: $leadMinutes) {
                    Text("到期时").tag(0)
                    ForEach([5, 10, 15, 30, 60], id: \.self) {
                        Text("提前 \($0) 分钟").tag($0)
                    }
                }
                let draftReminder = ParkingReminder(expiresAt: expiresAt, leadMinutes: leadMinutes)
                if let pendingFireDate, record?.reminder == draftReminder {
                    LabeledContent("已安排提醒") {
                        Text(pendingFireDate, format: .dateTime.month().day().hour().minute())
                    }
                } else if draftReminder.fireAt > Date() {
                    LabeledContent("预计提醒") {
                        Text(draftReminder.fireAt, format: .dateTime.month().day().hour().minute())
                    }
                } else {
                    Text("所选提醒时间已到，请调整到期时间或提前量。")
                        .font(.footnote).foregroundStyle(.secondary)
                }
            }
        } header: {
            Text("停车提醒")
        } footer: {
            Text("保存后由 iPhone 发出本地通知，不会唤醒车辆。")
        }
    }

    @MainActor private func load() async {
        hasLoaded = false
        loadFailed = false
        defer { hasLoaded = true }
        do {
            record = try store.load()
            guard let record else { return }
            garage = record.garage
            floor = record.floor
            spot = record.spot
            point = record.point
            photo = record.photoJPEG
            if let reminder = record.reminder {
                reminderOn = true
                expiresAt = reminder.expiresAt
                leadMinutes = reminder.leadMinutes
                let requests = await notifications.pendingNotificationRequests()
                if requests.contains(where: { $0.identifier == record.notificationID }) {
                    pendingFireDate = reminder.fireAt
                }
            }
        } catch {
            loadFailed = true
        }
    }

    @MainActor private func save() async {
        guard !saving, !loadingPhoto else { return }
        let oldRecord = record
        let reminder = reminderOn ? ParkingReminder(expiresAt: expiresAt, leadMinutes: leadMinutes) : nil
        if let reminder, reminder != oldRecord?.reminder, reminder.fireAt.timeIntervalSinceNow <= 1 {
            message = "提醒时间必须晚于当前时间。请调整到期时间或提前量。"
            return
        }
        let newRecord = ParkingRecord(
            id: oldRecord?.id ?? UUID(), parkedAt: oldRecord?.parkedAt ?? Date(),
            garage: parkingField(garage), floor: parkingField(floor), spot: parkingField(spot),
            point: point, photoJPEG: photo, reminder: reminder
        )
        saving = true
        defer { saving = false }
        do {
            try store.save(newRecord)
            record = newRecord
        } catch {
            message = "保存失败，原记录没有被覆盖，请重试。"
            return
        }

        if reminder != oldRecord?.reminder {
            cancelNotification(id: newRecord.notificationID)
            pendingFireDate = nil
        }
        guard let reminder, reminder.fireAt > Date(), pendingFireDate == nil else { return }
        do {
            let allowed = try await notifications.requestAuthorization(options: [.alert, .sound])
            guard allowed else {
                message = "车位已保存。请在 iPhone 的「设置 → 通知 → 1027EADO」允许通知，再保存一次以安排提醒。"
                return
            }
            let interval = reminder.fireAt.timeIntervalSinceNow
            guard interval > 1 else {
                message = "车位已保存，但已错过提醒时间，请重新设置提醒。"
                return
            }
            let content = UNMutableNotificationContent()
            content.title = "停车到期提醒"
            content.body = reminder.leadMinutes == 0
                ? "已到你设置的停车结束时间。"
                : "距离你设置的停车结束时间还有 \(reminder.leadMinutes) 分钟。"
            content.sound = .default
            let request = UNNotificationRequest(
                identifier: newRecord.notificationID, content: content,
                trigger: UNTimeIntervalNotificationTrigger(timeInterval: interval, repeats: false)
            )
            try await notifications.add(request)
            pendingFireDate = reminder.fireAt
        } catch {
            message = "车位已保存，但系统未能安排提醒。请检查通知权限后重新保存。"
        }
    }

    private func endParking() {
        guard let record else { return }
        do {
            try store.clear()
            cancelNotification(id: record.notificationID)
            locator.cancel()
            photoItem = nil
            self.record = nil
            garage = ""
            floor = ""
            spot = ""
            point = nil
            photo = nil
            reminderOn = false
            expiresAt = Date().addingTimeInterval(7_200)
            leadMinutes = 15
            pendingFireDate = nil
        } catch {
            message = "结束停车失败，暂未清除原记录，请重试。"
        }
    }

    private func cancelNotification(id: String) {
        notifications.removePendingNotificationRequests(withIdentifiers: [id])
        notifications.removeDeliveredNotifications(withIdentifiers: [id])
    }

    private func openAmap(_ url: URL) {
        guard UIApplication.shared.canOpenURL(url) else {
            message = "没有检测到高德地图。请先安装，或按已保存的楼层和车位号找车。"
            return
        }
        UIApplication.shared.open(url, options: [:]) { opened in
            if !opened { message = "未能打开高德地图，请按车位记录找车。" }
        }
    }

    @MainActor private func openCamera() async {
        switch AVCaptureDevice.authorizationStatus(for: .video) {
        case .authorized:
            showCamera = true
        case .notDetermined:
            if await AVCaptureDevice.requestAccess(for: .video) {
                showCamera = true
            } else {
                message = "未开启相机权限，仍可从相册选照片。"
            }
        default:
            message = "未开启相机权限，可在 iPhone 的设置中修改，或从相册选照片。"
        }
    }

    @MainActor private func loadPhoto(_ item: PhotosPickerItem) async {
        loadingPhoto = true
        defer {
            loadingPhoto = false
            if photoItem == item { photoItem = nil }
        }
        do {
            guard let bytes = try await item.loadTransferable(type: Data.self),
                  let result = ParkingPhoto.compress(bytes) else {
                if !Task.isCancelled { message = "无法读取这张照片，请重新选择。" }
                return
            }
            if !Task.isCancelled { photo = result }
        } catch {
            if !Task.isCancelled { message = "无法读取照片，请检查相册中的照片是否已下载。" }
        }
    }

    private func parkingField(_ text: String) -> String {
        String(text.trimmingCharacters(in: .whitespacesAndNewlines).prefix(64))
    }
}

private extension View {
    func labeledParkingField(_ label: String) -> some View {
        HStack(alignment: .firstTextBaseline, spacing: 12) {
            Text(label).frame(width: 58, alignment: .leading).accessibilityHidden(true)
            self
        }
    }
}

@MainActor
private final class ParkingLocator: NSObject, ObservableObject, @preconcurrency CLLocationManagerDelegate {
    @Published private(set) var locating = false
    @Published private(set) var result: ParkingPoint?
    @Published private(set) var error: String?

    private var manager: CLLocationManager?
    private var requestedFix = false
    private var timeout: Task<Void, Never>?

    func locate() {
        guard manager == nil else { return }
        result = nil
        error = nil
        locating = true
        let manager = CLLocationManager()
        manager.desiredAccuracy = kCLLocationAccuracyNearestTenMeters
        self.manager = manager
        manager.delegate = self
        if manager.authorizationStatus == .notDetermined {
            manager.requestWhenInUseAuthorization()
        } else {
            handleAuthorization(manager)
        }
    }

    func cancel() {
        timeout?.cancel()
        timeout = nil
        manager?.delegate = nil
        manager?.stopUpdatingLocation()
        manager = nil
        requestedFix = false
        locating = false
    }

    func locationManagerDidChangeAuthorization(_ manager: CLLocationManager) {
        guard self.manager === manager else { return }
        handleAuthorization(manager)
    }

    private func handleAuthorization(_ manager: CLLocationManager) {
        switch manager.authorizationStatus {
        case .authorizedAlways, .authorizedWhenInUse:
            guard !requestedFix else { return }
            requestedFix = true
            manager.requestLocation()
            timeout = Task { [weak self] in
                try? await Task.sleep(for: .seconds(15))
                guard !Task.isCancelled else { return }
                self?.fail("定位超时，可手动填写停车场、楼层和车位。")
            }
        case .restricted, .denied:
            fail("无法获取位置。可在 iPhone 设置中允许 1027EADO 在使用期间定位，或手动记录车位。")
        case .notDetermined:
            break
        @unknown default:
            fail("定位不可用，可手动记录车位。")
        }
    }

    func locationManager(_ manager: CLLocationManager, didUpdateLocations locations: [CLLocation]) {
        guard self.manager === manager else { return }
        let points = locations.filter { abs($0.timestamp.timeIntervalSinceNow) < 60 }
            .map { ParkingPoint(latitude: $0.coordinate.latitude, longitude: $0.coordinate.longitude,
                                accuracy: $0.horizontalAccuracy) }
            .filter(\.isValid)
        guard let point = points.min(by: { $0.accuracy < $1.accuracy }) else {
            fail("暂时没有可靠的位置，请手动记录车位。")
            return
        }
        cancel()
        result = point
    }

    func locationManager(_ manager: CLLocationManager, didFailWithError error: Error) {
        guard self.manager === manager else { return }
        fail("获取位置失败，请手动记录车位，或到室外再定位。")
    }

    private func fail(_ message: String) {
        cancel()
        error = message
    }
}

private enum ParkingPhoto {
    private static let maxDimension = 1_440

    static func compress(_ data: Data) -> Data? {
        guard let source = CGImageSourceCreateWithData(data as CFData, nil),
              let image = CGImageSourceCreateThumbnailAtIndex(source, 0, [
                kCGImageSourceCreateThumbnailFromImageAlways: true,
                kCGImageSourceCreateThumbnailWithTransform: true,
                kCGImageSourceThumbnailMaxPixelSize: maxDimension
              ] as CFDictionary) else { return nil }
        return UIImage(cgImage: image).jpegData(compressionQuality: 0.74)
    }

    static func compress(_ image: UIImage) -> Data? {
        let longestSide = max(image.size.width, image.size.height)
        guard longestSide > 0 else { return nil }
        let scale = min(CGFloat(maxDimension) / longestSide, 1)
        let size = CGSize(width: image.size.width * scale, height: image.size.height * scale)
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        format.opaque = true
        return UIGraphicsImageRenderer(size: size, format: format).jpegData(withCompressionQuality: 0.74) { _ in
            image.draw(in: CGRect(origin: .zero, size: size))
        }
    }
}

private struct ParkingCamera: UIViewControllerRepresentable {
    let completion: (UIImage?) -> Void

    func makeUIViewController(context: Context) -> UIImagePickerController {
        let picker = UIImagePickerController()
        picker.sourceType = .camera
        picker.delegate = context.coordinator
        return picker
    }

    func updateUIViewController(_ uiViewController: UIImagePickerController, context: Context) {}

    func makeCoordinator() -> Coordinator { Coordinator(completion: completion) }

    final class Coordinator: NSObject, UIImagePickerControllerDelegate, UINavigationControllerDelegate {
        let completion: (UIImage?) -> Void
        init(completion: @escaping (UIImage?) -> Void) { self.completion = completion }

        func imagePickerControllerDidCancel(_ picker: UIImagePickerController) { completion(nil) }
        func imagePickerController(
            _ picker: UIImagePickerController,
            didFinishPickingMediaWithInfo info: [UIImagePickerController.InfoKey: Any]
        ) {
            completion(info[.originalImage] as? UIImage)
        }
    }
}
