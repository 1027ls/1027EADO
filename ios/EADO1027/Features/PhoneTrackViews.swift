import CryptoKit
import MapKit
import Network
import OSLog
import SwiftUI

enum PhoneTrackVehicleScope {
    static func current() -> String? {
        identifier(for: KeychainStore.get("carId"))
    }

    static func identifier(for carID: String?) -> String? {
        guard let value = carID, !value.isEmpty else { return nil }
        return SHA256.hash(data: Data(value.utf8)).map { String(format: "%02x", $0) }.joined()
    }
}

private enum LocalTrackSource {
    case car, phone

    var title: String { self == .car ? "车机行程" : "手机轨迹" }

    func recordings(_ recordings: [PhoneTripTrack], vehicleScope: String?) -> [PhoneTripTrack] {
        switch self {
        case .car:
            return LocalTripCatalog.onboardTracks(recordings, vehicleScope: vehicleScope)
        case .phone:
            return LocalTripCatalog.phoneTracks(recordings, vehicleScope: vehicleScope)
        }
    }
}

private enum LocalTrackText {
    private static let dayFormatter: DateFormatter = {
        let formatter = DateFormatter()
        formatter.calendar = Calendar(identifier: .gregorian)
        formatter.locale = Locale(identifier: "zh_CN")
        formatter.timeZone = TimeZone(identifier: "Asia/Shanghai")
        formatter.dateFormat = "yyyy-MM-dd"
        return formatter
    }()

    static func day(_ track: PhoneTripTrack) -> String { dayFormatter.string(from: track.startedAt) }
    static func distance(_ track: PhoneTripTrack) -> String { String(format: "%.2f km", track.distanceKilometers) }
    static func duration(_ track: PhoneTripTrack) -> String {
        let duration = track.endedAt.timeIntervalSince(track.startedAt)
        guard duration.isFinite, duration >= 0, duration < Double(Int.max) else { return "时长未知" }
        let seconds = Int(duration)
        if seconds >= 3_600 { return "\(seconds / 3_600)小时\((seconds % 3_600) / 60)分" }
        if seconds >= 60 { return "\(seconds / 60)分\(seconds % 60)秒" }
        return "\(seconds)秒"
    }
}

struct CarTripHistoryPanel: View {
    @EnvironmentObject private var session: AppSession
    @EnvironmentObject private var recorder: PhoneTrackRecorder
    @State private var showingLibrary = false
    @State private var showingCarSync = false
    @State private var selectedTrack: PhoneTripTrack?

    var body: some View {
        let scope = PhoneTrackVehicleScope.current()
        let tracks = session.loggedIn ? LocalTrackSource.car.recordings(recorder.recordings, vehicleScope: scope) : []
        let latest = Array(tracks.prefix(3))
        VStack(alignment: .leading, spacing: 8) {
            HStack {
                Text("车机行程").font(.headline).accessibilityAddTraits(.isHeader)
                Spacer(minLength: 4)
                Button("查看全部（\(tracks.count)）") { showingLibrary = true }
                    .font(.caption.weight(.semibold)).frame(minHeight: 44)
            }
            if latest.isEmpty {
                Text("暂无车机行程，连接车机后可同步。")
                    .font(.caption).foregroundStyle(.secondary)
            }
            ForEach(latest) { track in
                Button { selectedTrack = track } label: {
                    HStack(spacing: 8) {
                        VStack(alignment: .leading, spacing: 4) {
                            Text(TripDateCodec.timestamp(track.startedAt))
                                .font(.subheadline.weight(.semibold).monospacedDigit())
                                .foregroundStyle(.primary)
                            Text("\(LocalTrackText.distance(track)) · \(LocalTrackText.duration(track))")
                                .font(.caption.monospacedDigit()).foregroundStyle(.secondary)
                        }
                        Spacer(minLength: 4)
                        Image(systemName: "chevron.right").font(.caption).foregroundStyle(.secondary)
                    }
                    .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                if track.id != latest.last?.id { Divider() }
            }
            Button { showingCarSync = true } label: {
                Label("同步车机行程", systemImage: "wifi")
                    .font(.footnote.weight(.semibold)).frame(maxWidth: .infinity, minHeight: 36)
            }
            .buttonStyle(.bordered)
            CarHotspotSyncStatus()
        }
        .sheet(isPresented: $showingLibrary) { PhoneTrackLibrary(vehicleScope: scope, source: .car) }
        .sheet(isPresented: $showingCarSync) { CarHotspotSyncSheet() }
        .sheet(item: $selectedTrack) { track in
            NavigationStack {
                PhoneTrackDetail(trackID: track.id, vehicleScope: scope, source: .car)
                    .toolbar { ToolbarItem(placement: .confirmationAction) { Button("完成") { selectedTrack = nil } } }
            }
        }
    }
}

struct PhoneTracksPanel: View {
    @Environment(\.openURL) private var openURL
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @EnvironmentObject private var session: AppSession
    @EnvironmentObject private var recorder: PhoneTrackRecorder

    @State private var showingLibrary = false

    var body: some View {
        let scope = PhoneTrackVehicleScope.current()
        let count = session.loggedIn ? LocalTrackSource.phone.recordings(recorder.recordings, vehicleScope: scope).count : 0
        VStack(alignment: .leading, spacing: 8) {
            HStack(spacing: 6) {
                Text("手机轨迹").font(.headline).accessibilityAddTraits(.isHeader)
                Spacer(minLength: 2)
                Button { showingLibrary = true } label: {
                    Text("查看记录（\(count)）")
                        .font(.caption.weight(.semibold))
                        .frame(minHeight: 44)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .foregroundStyle(.tint)
                .accessibilityHint("查看已保存的手机定位轨迹")
                Menu {
                    Button("检查定位权限", systemImage: "location.viewfinder") {
                        if let settings = URL(string: UIApplication.openSettingsURLString) { openURL(settings) }
                    }
                } label: {
                    Image(systemName: "ellipsis.circle")
                        .font(.subheadline.weight(.semibold))
                        .frame(minWidth: 44, minHeight: 44)
                        .contentShape(Rectangle())
                }
                .accessibilityLabel("定位轨迹设置")
            }

            if let startedAt = recorder.startedAt {
                VStack(alignment: .leading, spacing: 4) {
                    adaptiveRow {
                        Label("正在记录", systemImage: "record.circle.fill")
                            .font(.subheadline.weight(.semibold)).foregroundStyle(.red)
                        Text(startedAt, style: .timer)
                            .font(.subheadline.weight(.semibold).monospacedDigit())
                    }
                    Text("\(recorder.pointCount) 个定位点").font(.caption).foregroundStyle(.secondary)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(9)
                .background(Color.red.opacity(0.08), in: RoundedRectangle(cornerRadius: 13))
            }

            if recorder.isStarting && recorder.startedAt == nil {
                adaptiveRow {
                    HStack(spacing: 8) {
                        ProgressView().accessibilityHidden(true)
                        Text("正在确认定位权限…").font(.subheadline)
                    }
                    Button("取消") { recorder.stop() }
                        .font(.subheadline.weight(.semibold))
                        .padding(.vertical, 10)
                }
            } else {
                adaptiveRow {
                    if recorder.startedAt != nil {
                        recordButton("结束并保存", icon: "stop.circle.fill") { recorder.stop() }
                    } else {
                        recordButton("开始记录", icon: "record.circle") {
                            recorder.start(vehicleScope: PhoneTrackVehicleScope.current())
                        }
                        .accessibilityHint("手动记录手机定位轨迹，可锁屏续录")
                    }
                }
            }

            if let message = recorder.message, !showingLibrary {
                VStack(alignment: .leading, spacing: 2) {
                    Label(message, systemImage: "info.circle")
                        .font(.footnote).foregroundStyle(.secondary)
                    Button("知道了") { recorder.clearMessage() }
                        .font(.footnote.weight(.semibold))
                        .padding(.vertical, 6)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(10)
                .background(Color.accentColor.opacity(0.08), in: RoundedRectangle(cornerRadius: 11))
            }
        }
        .sheet(isPresented: $showingLibrary) {
            PhoneTrackLibrary(vehicleScope: scope, source: .phone)
        }
    }

    private func recordButton(_ title: String, icon: String, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Label(title, systemImage: icon)
                .font(.footnote.weight(.semibold))
                .frame(maxWidth: .infinity, minHeight: 34)
        }
        .buttonStyle(.borderedProminent)
    }

    private func adaptiveRow<Content: View>(@ViewBuilder content: () -> Content) -> some View {
        let layout = dynamicTypeSize >= .xxLarge
            ? AnyLayout(VStackLayout(alignment: .leading, spacing: 6))
            : AnyLayout(HStackLayout(alignment: .center, spacing: 8))
        return layout(content)
    }
}

private struct CarHotspotSyncStatus: View {
    @ObservedObject private var hotspotSync = CarHotspotSyncCoordinator.shared

    var body: some View {
        if hotspotSync.hasPendingInformation || hotspotSync.isSyncing || !hotspotSync.status.isEmpty {
            VStack(alignment: .leading, spacing: 4) {
                HStack(spacing: 8) {
                    Label(hotspotSync.pendingSummary, systemImage: hotspotSync.isSyncing ? "arrow.triangle.2.circlepath" : "tray.and.arrow.down")
                        .font(.caption.weight(.semibold))
                    Spacer(minLength: 0)
                    if !hotspotSync.isSyncing {
                        Button("重试") { hotspotSync.retryNow() }
                            .font(.caption.weight(.semibold)).frame(minHeight: 32)
                    }
                }
                if !hotspotSync.status.isEmpty { Text(hotspotSync.status).font(.caption).foregroundStyle(.secondary) }
                if let retry = hotspotSync.retryAt {
                    Text("自动重试：\(retry, style: .relative)").font(.caption2).foregroundStyle(.secondary)
                }
                if hotspotSync.pendingMayBeIncomplete {
                    Text("数量仅含最近发现的记录，连接后会继续分批确认。")
                        .font(.caption2).foregroundStyle(.secondary)
                }
            }
            .accessibilityIdentifier("carHotspotAutoStatus")
        }
    }
}

struct CarHotspotTrust {
    let name: String

    init?(scope: String) {
        guard let account = KeychainStore.get("phone"), !account.isEmpty else { return nil }
        let identifier = SHA256.hash(data: Data("\(account):\(scope)".utf8)).map { String(format: "%02x", $0) }.joined()
        name = "carHotspot.trusted.\(identifier)"
    }

    var key: Data? {
        guard let value = KeychainStore.get(name), let data = Data(base64Encoded: value), data.count == 32 else { return nil }
        return data
    }

    func save(_ key: Data) throws { try KeychainStore.set(key.base64EncodedString(), for: name) }
    private var addressKey: String { name + ".lastAddress" }
    @MainActor func rememberAddress(_ client: CarHotspotClient) {
        guard let address = client.reachableAddress, key == client.rememberedKey,
              KeychainStore.get(addressKey) != address else { return }
        try? KeychainStore.set(address, for: addressKey)
    }

    @MainActor func reconnect(_ expected: Data) async throws -> CarHotspotClient? {
        try Task.checkCancellation()
        guard key == expected, let address = KeychainStore.get(addressKey) else { return nil }
        DiagnosticJournal.shared.record(.sync, "尝试上次已验证的车机地址", .begin)
        do {
            let client = try await CarHotspotClient.resume(address: address, rememberedKey: expected)
            try Task.checkCancellation()
            guard key == expected else { throw CancellationError() }
            DiagnosticJournal.shared.record(.sync, "已按上次地址重新连接车机")
            return client
        } catch is CancellationError { throw CancellationError() }
        catch CarHotspotError.accessDenied { throw CarHotspotError.accessDenied }
        catch {
            try Task.checkCancellation()
            DiagnosticJournal.shared.record(.sync, "原地址不可用，继续局域网查找")
            return nil
        }
    }

    func forget() throws {
        try KeychainStore.remove(name)
        try? KeychainStore.remove(addressKey)
    }
}

@MainActor
enum CarHotspotTransfer {
    static func resumeDiscovered(_ key: Data) async throws -> CarHotspotClient? {
        CarHotspotLogging.discovery.info("resume discovered begin")
        return try await resume(key, at: CarHotspotClient.discover())
    }

    static func resume(_ key: Data, at endpoints: [NWEndpoint]) async throws -> CarHotspotClient? {
        CarHotspotLogging.resume.info("resume candidates=\(endpoints.count, privacy: .public)")
        for endpoint in endpoints.prefix(4) {
            try Task.checkCancellation()
            do {
                let client = try await CarHotspotClient.resume(endpoint: endpoint, rememberedKey: key)
                return client
            } catch {
                CarHotspotLogging.resume.error("resume candidate failed \(String(describing: error), privacy: .public)")
            }
        }
        try Task.checkCancellation()
        return nil
    }

    static func importTracks(_ client: CarHotspotClient, scope: String, session: AppSession, recorder: PhoneTrackRecorder,
                             trust: CarHotspotTrust?, queueStore: CarHotspotSyncQueueStore, peer: String,
                             progress: (String) -> Void) async throws -> CarHotspotTransferResult {
        let account = KeychainStore.get("phone")
        func requireSameVehicle() throws {
            try Task.checkCancellation()
            guard session.loggedIn, PhoneTrackVehicleScope.current() == scope, KeychainStore.get("phone") == account else {
                throw NSError(domain: "TrackSync", code: 1,
                              userInfo: [NSLocalizedDescriptionKey: "当前车辆或账号已切换，本次未导入。"])
            }
        }
        progress("正在读取已保存行程…")
        CarHotspotLogging.importFlow.info("import begin")
        let files = try await client.list()
        DiagnosticJournal.shared.record(.sync, "车机文件数量", number: files.count)
        CarHotspotLogging.importFlow.info("import list count=\(files.count, privacy: .public)")
        try requireSameVehicle()
        var trustNotice = ""
        if let trust {
            do { try trust.save(client.rememberedKey) }
            catch { trustNotice = " 已同步，但未能记住配对，请检查手机权限。" }
        }
        // Cache only after authenticated LIST and account/vehicle validation.
        CarHotspotTrust(scope: scope)?.rememberAddress(client)
        let supportsAcknowledgements = try await client.supportsPersistedAcknowledgements()
        CarHotspotLogging.importFlow.debug("import capabilities acknowledgements=\(supportsAcknowledgements, privacy: .public)")
        try requireSameVehicle()
        let known = try recorder.onboardFilenames(for: scope)
        let needsReceipt = supportsAcknowledgements ? try recorder.onboardFilenamesNeedingReceipt(for: scope) : []
        var pending = files.filter { !known.contains($0) || needsReceipt.contains($0) }
        CarHotspotLogging.importFlow.debug("import known=\(known.count, privacy: .public) receipts=\(needsReceipt.count, privacy: .public) pending=\(pending.count, privacy: .public)")
        try queueStore.observe(pending, acknowledgements: recorder.pendingOnboardAcknowledgements(for: scope).count,
            supported: supportsAcknowledgements, listMayHaveMore: files.count >= 2500, peer: peer)
        progress("已发现 \(pending.count) 条待同步轨迹")
        var attemptedAcknowledgements = Set<String>()
        var acknowledged = try await acknowledgeSavedTracks(client, supported: supportsAcknowledgements, scope: scope,
            recorder: recorder, queueStore: queueStore, peer: peer, attempted: &attemptedAcknowledgements,
            requireSameVehicle: requireSameVehicle, progress: progress)
        let batch = Array(pending.prefix(40))
        var invalid = 0, pointCount = 0, visited = 0
        var added = 0, settled = 0
        var transferError: String?
        let began = Date()
        for filename in batch {
            if pointCount >= 180_000 || Date().timeIntervalSince(began) >= 75 { break }
            try requireSameVehicle()
            progress("正在读取车机轨迹 \(visited + 1)/\(batch.count)…")
            let data: Data
            do { data = try await client.download(filename) }
            catch {
                try Task.checkCancellation()
                DiagnosticJournal.shared.record(.sync, "下载中断", .stopped)
                CarHotspotLogging.importFlow.error("download failed \(String(describing: error), privacy: .public)")
                if settled == 0 && acknowledged == 0 { throw error }
                transferError = error.localizedDescription
                break
            }
            let parsed = await Task.detached(priority: .userInitiated) {
                try? CarHotspotGPX.decode(data, filename: filename, vehicleScope: scope)
            }.value
            if let parsed {
                try requireSameVehicle()
                // Each decoded GPX and its exact digest reach the same atomic
                // route store before any ACK; cancellation loses no prior file.
                let imported = try recorder.importOnboardTracks([parsed], vehicleScope: scope,
                    contentDigests: [filename: CarHotspotClient.contentDigest(data)])
                added += imported; pointCount += parsed.points.count
                let stillNeedsProof = supportsAcknowledgements
                    ? try recorder.onboardFilenamesNeedingReceipt(for: scope).contains(filename) : false
                if !stillNeedsProof {
                    pending.removeAll { $0 == filename }; settled += 1
                    try queueStore.settled(filename, acknowledgements: recorder.pendingOnboardAcknowledgements(for: scope).count, peer: peer)
                }
                acknowledged += try await acknowledgeSavedTracks(client, supported: supportsAcknowledgements, scope: scope,
                    recorder: recorder, queueStore: queueStore, peer: peer, attempted: &attemptedAcknowledgements,
                    requireSameVehicle: requireSameVehicle, progress: progress)
                progress("手机已保存 \(added) 条，待补传 \(pending.count) 条")
            } else {
                CarHotspotLogging.importFlow.error("GPX decode failed")
                invalid += 1
            }
            visited += 1
        }
        try requireSameVehicle()
        let ackLeft = try recorder.pendingOnboardAcknowledgements(for: scope).count
        try queueStore.settled(nil, acknowledgements: ackLeft, peer: peer)
        DiagnosticJournal.shared.record(.sync, "本轮新增行程", .info, number: added)
        if invalid > 0 { DiagnosticJournal.shared.record(.sync, "格式异常", .failed, number: invalid) }
        if acknowledged > 0 { DiagnosticJournal.shared.record(.sync, "确认车机清理", .ok, number: acknowledged) }
        if !pending.isEmpty { DiagnosticJournal.shared.record(.sync, "待补传", .pending, number: pending.count) }
        if supportsAcknowledgements && ackLeft > 0 { DiagnosticJournal.shared.record(.sync, "待确认清理", .pending, number: ackLeft) }
        var summary = added == 0 ? "已连上车机，没有新增轨迹。" : "已保存 \(added) 条车机行程。"
        if invalid > 0 { summary += "\(invalid) 条格式异常，已保留在车机。" }
        if acknowledged > 0 { summary += "已确认清理车机副本 \(acknowledged) 条。" }
        if !pending.isEmpty { summary += "还有 \(pending.count) 条待补传。" }
        if supportsAcknowledgements && ackLeft > 0 { summary += "还有 \(ackLeft) 条车机清理待确认。" }
        if let transferError { summary += "连接中断：\(transferError)" }
        return CarHotspotTransferResult(message: summary + trustNotice,
            hasMore: !pending.isEmpty || (supportsAcknowledgements && ackLeft > 0)
                || (files.count >= 2500 && acknowledged > 0),
            madeProgress: settled > 0 || acknowledged > 0)
    }

    private static func acknowledgeSavedTracks(_ client: CarHotspotClient, supported: Bool, scope: String,
                                               recorder: PhoneTrackRecorder, queueStore: CarHotspotSyncQueueStore,
                                               peer: String, attempted: inout Set<String>,
                                               requireSameVehicle: () throws -> Void,
                                               progress: (String) -> Void) async throws -> Int {
        guard supported else {
            CarHotspotLogging.importFlow.debug("acknowledgement skipped: unsupported")
            return 0
        }
        try requireSameVehicle()
        let candidates = try recorder.pendingOnboardAcknowledgements(for: scope)
        CarHotspotLogging.importFlow.debug("acknowledgement candidates=\(candidates.count, privacy: .public)")
        var confirmed = 0
        for receipt in candidates {
            if attempted.count >= 40 { break }
            try requireSameVehicle()
            let identifier = receipt.filename + "\n" + receipt.sha256
            guard attempted.insert(identifier).inserted else { continue }
            // A user may delete a local route while an earlier network ACK is suspended.
            guard recorder.canAcknowledgeOnboard(receipt) else { continue }
            progress("手机已保存，正在确认车机副本清理…")
            if try await client.acknowledgePersisted(receipt.filename, sha256: receipt.sha256) {
                try requireSameVehicle()
                // Complete one receipt at a time: an interrupted later ACK does
                // not resend every already-confirmed receipt on the next run.
                try recorder.completeOnboardAcknowledgements([receipt]); confirmed += 1
                try queueStore.settled(nil, acknowledgements: recorder.pendingOnboardAcknowledgements(for: scope).count, peer: peer)
                CarHotspotLogging.importFlow.debug("acknowledgement confirmed")
            }
        }
        try requireSameVehicle()
        return confirmed
    }
}

struct CarHotspotTransferResult {
    let message: String
    let hasMore: Bool
    let madeProgress: Bool
}

extension DiagnosticJournal {
    func hotspotFailure(_ error: Error) {
        switch error as? CarHotspotError {
        case .unavailable: record(.sync, "连接车机", .offline)
        case .timedOut: record(.sync, "车机通信", .timeout)
        case .accessDenied: record(.sync, "本地网络权限不足", .failed)
        case .authentication, .invalidRememberedKey: record(.sync, "配对验证", .auth)
        case .invalidList, .invalidFrame, .invalidFilename: record(.sync, "车机数据格式", .failed)
        case .invalidAddress: record(.sync, "地址无效", .failed)
        case .rejected: record(.sync, "车机拒绝请求", .failed)
        default: record(.sync, "同步异常", .failed)
        }
    }
}


private struct CarHotspotSyncSheet: View {
    @Environment(\.dismiss) private var dismiss
    @EnvironmentObject private var session: AppSession
    @EnvironmentObject private var recorder: PhoneTrackRecorder
    @State private var pairedClient: CarHotspotClient?
    @State private var found: [NWEndpoint] = []
    @State private var status = ""
    @State private var syncTask: Task<Void, Never>?
    @State private var scanner = false
    @AppStorage("eado.hotspot.manualAddress") private var manualAddress = ""

    private var trust: CarHotspotTrust? {
        PhoneTrackVehicleScope.current().flatMap { CarHotspotTrust(scope: $0) }
    }

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    Text("iPhone 开个人热点，让车机加入。首次在车机点「热点同步」并确认配对。之后 App 在前台且连上车机时会自动补传。")
                        .font(.subheadline)
                } footer: {
                    Text("仅在近距离同步，不会唤醒车辆或上传云端。首次需要允许本地网络访问。")
                }
                if let pairedClient {
                    Section("6 位校验码") {
                        Text(pairedClient.pairingCode)
                            .font(.system(.largeTitle, design: .monospaced).weight(.bold))
                            .tracking(3).privacySensitive()
                        Text("只有两端数字完全相同时，才在车机上点「号码一致，确认配对」。不一致就拒绝。")
                            .font(.footnote).foregroundStyle(.secondary)
                    }
                }
                Section {
                    if pairedClient == nil {
                        Button(action: findCar) { Label("查找车机", systemImage: "wifi") }.disabled(syncTask != nil)
                        ForEach(found, id: \.self) { endpoint in
                            Button { use(endpoint) } label: { Label(serviceName(endpoint), systemImage: "car") }
                                .disabled(syncTask != nil)
                        }
                        Button { scanner = true } label: { Label("扫车机二维码", systemImage: "qrcode.viewfinder") }
                            .disabled(syncTask != nil)
                        if let trust, trust.key != nil {
                            Button("忘记已配对车机", role: .destructive) {
                                do { try trust.forget(); status = "已关闭手机自动同步。如需重新配对，请先在车机忘记旧配对。" }
                                catch { status = "未能清除配对，请解锁后重试。" }
                            }.disabled(syncTask != nil)
                        }
                    } else {
                        Button(action: startSync) { Label("车机已确认，开始同步", systemImage: "arrow.clockwise") }
                            .disabled(syncTask != nil)
                        Button("重新配对") {
                            pairedClient = nil
                            status = "如车机仍有旧请求，请先在车机拒绝该请求，或关闭再开启热点同步。"
                        }.disabled(syncTask != nil)
                    }
                    if syncTask != nil { Button("停止", role: .cancel) { syncTask?.cancel() } }
                    if !status.isEmpty { Text(status).font(.subheadline).foregroundStyle(.secondary) }
                }
                Section("手动输入地址") {
                    TextField("车机 IP:端口", text: $manualAddress)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                        .keyboardType(.numbersAndPunctuation)
                        .textContentType(.URL)
                        .submitLabel(.go)
                        .onSubmit { connectManualAddress() }
                    Button { connectManualAddress() } label: {
                        Label("连接此地址", systemImage: "link")
                    }
                    .disabled(syncTask != nil || manualAddress.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                    Text("在车机「热点同步」页面查看 IP 和端口，例如 172.20.10.2:41827。首次连接仍需核对 6 位数字。")
                        .font(.footnote)
                        .foregroundStyle(.secondary)
                }
            }
            .navigationTitle("热点同步")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("关闭") { dismiss() } } }
            .sheet(isPresented: $scanner) {
                CarHotspotQRCodeScanner { address in
                    scanner = false
                    useAddress(address)
                }
            }
            .task { if status.isEmpty && syncTask == nil { findCar() } }
            .onAppear { CarHotspotSyncCoordinator.shared.beginManualInteraction() }
            .onDisappear {
                if !scanner { syncTask?.cancel(); pairedClient = nil }
                CarHotspotSyncCoordinator.shared.endManualInteraction()
            }
        }
    }

    private func serviceName(_ endpoint: NWEndpoint) -> String {
        if case .service(let name, _, _, _) = endpoint { return name }
        return "轨迹助手"
    }

    private func perform(_ operation: @escaping @MainActor () async throws -> Void) {
        guard syncTask == nil else { return }
        guard session.loggedIn, PhoneTrackVehicleScope.current() != nil else {
            status = "请先登录并确认当前绑定的是这台车。"
            return
        }
        syncTask = Task { @MainActor in
            defer { syncTask = nil }
            do { try await operation() }
            catch is CancellationError { status = "已停止，原有行程未改动。" }
            catch {
                DiagnosticJournal.shared.hotspotFailure(error)
                CarHotspotLogging.ui.error("hotspot UI operation failed \(String(describing: error), privacy: .public)")
                status = error.localizedDescription
            }
        }
    }

    private func findCar() {
        perform {
            DiagnosticJournal.shared.record(.sync, "手动查找车机", .begin)
            CarHotspotLogging.ui.info("manual sheet discovery requested")
            found = []
            status = "正在查找车机…"
            if let trust, let key = trust.key, let previous = try await trust.reconnect(key) {
                try await sync(previous, remember: false)
                return
            }
            let endpoints = try await CarHotspotClient.discover()
            if let key = trust?.key, let client = try await CarHotspotTransfer.resume(key, at: endpoints) {
                try await sync(client, remember: false)
                return
            }
            try Task.checkCancellation()
            // Only initiate a new trust ceremony automatically if there is one clear candidate.
            if endpoints.count == 1, let endpoint = endpoints.first, trust?.key == nil {
                try await showCode(CarHotspotClient.pair(endpoint: endpoint))
            } else {
                found = endpoints
                status = endpoints.isEmpty ? "没发现车机。请确认车机接入 iPhone 热点，或扫车机二维码。"
                    : "选择你的车机。首次配对请在车机打开「热点同步」。"
            }
        }
    }

    private func use(_ endpoint: NWEndpoint) {
        perform {
            CarHotspotLogging.ui.info("manual endpoint selected")
            status = "正在连接车机…"
            if let key = trust?.key {
                try await sync(CarHotspotClient.resume(endpoint: endpoint, rememberedKey: key), remember: false)
            } else {
                try await showCode(CarHotspotClient.pair(endpoint: endpoint))
            }
        }
    }

    private func useAddress(_ address: String) {
        perform {
            CarHotspotLogging.ui.info("manual address selected")
            let normalized = try CarHotspotClient.normalizedAddress(address)
            manualAddress = normalized
            status = "正在连接扫码选中的车机…"
            if let key = trust?.key {
                try await sync(CarHotspotClient.resume(address: normalized, rememberedKey: key), remember: false)
            } else {
                try await showCode(CarHotspotClient.pair(address: normalized))
            }
        }
    }

    private func connectManualAddress() {
        let candidate = manualAddress.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !candidate.isEmpty else {
            status = "请输入车机显示的 IP 和端口。"
            return
        }
        useAddress(candidate)
    }

    private func showCode(_ client: CarHotspotClient) throws {
        DiagnosticJournal.shared.record(.sync, "等待配对确认", .pending)
        try Task.checkCancellation()
        pairedClient = client
        found = []
        status = "在车机核对并确认，再在这里开始同步。"
    }

    private func startSync() {
        guard let client = pairedClient else { return }
        perform {
            CarHotspotLogging.ui.info("manual pairing confirmation sync requested")
            try await sync(client, remember: true)
            pairedClient = nil
        }
    }

    private func sync(_ client: CarHotspotClient, remember: Bool) async throws {
        guard let scope = PhoneTrackVehicleScope.current(), session.loggedIn else { return }
        status = try await CarHotspotSyncCoordinator.shared.synchronize(client, scope: scope, session: session,
            recorder: recorder, trust: remember ? trust : nil) { status = $0 }
    }
}

private struct PhoneTrackLibrary: View {
    @Environment(\.dismiss) private var dismiss
    @EnvironmentObject private var session: AppSession
    @EnvironmentObject private var recorder: PhoneTrackRecorder
    let vehicleScope: String?
    let source: LocalTrackSource
    @State private var managing = false
    @State private var selected: Set<UUID> = []
    @State private var pendingDeletion: Set<UUID> = []
    @State private var confirmingDeletion = false

    private var visibleRecordings: [PhoneTripTrack] {
        guard session.loggedIn, vehicleScope == PhoneTrackVehicleScope.current() else { return [] }
        return source.recordings(recorder.recordings, vehicleScope: vehicleScope)
    }

    var body: some View {
        let visible = visibleRecordings
        let visibleIDs = Set(visible.map(\.id))
        let days = Dictionary(grouping: visible, by: LocalTrackText.day)
        NavigationStack {
            List {
                if let message = recorder.message {
                    Section {
                        Text(message).font(.footnote)
                        Button("知道了") { recorder.clearMessage() }
                    }
                }
                if visible.isEmpty {
                    ContentUnavailableView(source == .car ? "暂无车机行程" : "暂无手机轨迹", systemImage: "location.slash",
                                           description: Text(source == .car ? "连接车机后可同步已保存的行程。" : "开始记录后，可在这里查看手机轨迹。"))
                        .listRowBackground(Color.clear)
                }
                ForEach(days.keys.sorted(by: >), id: \.self) { day in
                    Section(day) {
                        ForEach(days[day, default: []]) { track in
                            if managing {
                                let isSelected = selected.contains(track.id)
                                Button {
                                    if isSelected { selected.remove(track.id) } else { selected.insert(track.id) }
                                } label: {
                                    HStack(spacing: 12) {
                                        Image(systemName: isSelected ? "checkmark.circle.fill" : "circle")
                                            .foregroundStyle(isSelected ? Color.accentColor : .secondary)
                                            .accessibilityHidden(true)
                                        trackRow(track)
                                        Spacer(minLength: 0)
                                    }
                                    .contentShape(Rectangle())
                                }
                                .buttonStyle(.plain)
                                .accessibilityAddTraits(isSelected ? .isSelected : [])
                            } else {
                                NavigationLink {
                                    PhoneTrackDetail(trackID: track.id, vehicleScope: vehicleScope, source: source)
                                } label: { trackRow(track) }
                                    .swipeActions(allowsFullSwipe: false) {
                                        Button(role: .destructive) { requestDeletion([track.id]) } label: {
                                            Label("删除", systemImage: "trash")
                                        }
                                    }
                            }
                        }
                    }
                }
            }
            .navigationTitle(managing ? "管理轨迹" : source.title)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("关闭") { dismiss() } }
                ToolbarItem(placement: .primaryAction) {
                    if !visibleIDs.isEmpty || managing {
                        Button(managing ? "完成" : "管理") {
                            selected.removeAll()
                            managing.toggle()
                        }
                    }
                }
                if managing && !visibleIDs.isEmpty {
                    ToolbarItemGroup(placement: .bottomBar) {
                        let allSelected = selected.intersection(visibleIDs) == visibleIDs
                        Button(allSelected ? "取消全选" : "全选列表") {
                            selected = allSelected ? [] : visibleIDs
                        }
                        Spacer()
                        let targets = selected.intersection(visibleIDs)
                        Button("删除（\(targets.count)）", role: .destructive) { requestDeletion(targets) }
                            .disabled(targets.isEmpty)
                    }
                }
            }
            .onChange(of: visibleIDs) { _, current in
                selected.formIntersection(current)
                pendingDeletion.formIntersection(current)
                if pendingDeletion.isEmpty { confirmingDeletion = false }
                if current.isEmpty { managing = false }
            }
            .confirmationDialog("删除 \(pendingDeletion.count) 条本机轨迹？", isPresented: $confirmingDeletion,
                                titleVisibility: .visible) {
                Button("删除", role: .destructive) {
                    // Recheck the live source and vehicle before committing deletion.
                    let targets = pendingDeletion.intersection(visibleRecordings.map(\.id))
                    if !targets.isEmpty, recorder.delete(targets, vehicleScope: vehicleScope) {
                        selected.subtract(targets)
                    }
                    pendingDeletion.removeAll()
                }
                Button("取消", role: .cancel) { pendingDeletion.removeAll() }
            } message: {
                Text(source == .car
                     ? "只删除 iPhone 内已保存的车机轨迹，删除后不会自动重复导入。"
                     : "只删除 iPhone 内已保存的手机轨迹，不影响正在记录的内容。")
            }
        }
    }

    private func requestDeletion(_ ids: Set<UUID>) {
        guard !ids.isEmpty else { return }
        pendingDeletion = ids
        confirmingDeletion = true
    }

    private func trackRow(_ track: PhoneTripTrack) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            Text(TripDateCodec.timestamp(track.startedAt)).font(.headline)
            Text("\(LocalTrackText.distance(track)) · \(LocalTrackText.duration(track))")
                .font(.subheadline).foregroundStyle(.secondary)
        }
        .padding(.vertical, 4)
    }

}

private struct PhoneTrackDetail: View {
    @EnvironmentObject private var session: AppSession
    @EnvironmentObject private var recorder: PhoneTrackRecorder
    let trackID: UUID
    let vehicleScope: String?
    let source: LocalTrackSource

    @State private var addressTrackID: UUID?
    @State private var startAddress: String?
    @State private var endAddress: String?
    @State private var addressesLoading = false

    var body: some View {
        Group {
            if session.loggedIn, vehicleScope == PhoneTrackVehicleScope.current(),
               let track = source.recordings(recorder.recordings, vehicleScope: vehicleScope).first(where: { $0.id == trackID }) {
                trackContent(track)
            } else {
                ContentUnavailableView("轨迹暂不可用", systemImage: "location.slash",
                                       description: Text("请返回列表，确认当前车辆与本机记录。"))
            }
        }
        .navigationTitle(source.title)
        .navigationBarTitleDisplayMode(.inline)
    }

    private func trackContent(_ track: PhoneTripTrack) -> some View {
        let start = addressTrackID == track.id ? startAddress : nil
        let end = addressTrackID == track.id ? endAddress : nil
        return PhoneTrackMap(track: track, startAddress: start, endAddress: end)
            .navigationTitle(track.sourceTitle)
            .navigationBarTitleDisplayMode(.inline)
            .safeAreaInset(edge: .bottom) {
                VStack(alignment: .leading, spacing: 8) {
                    LabeledContent("起点") { endpointAddress(start) }
                    LabeledContent("终点") { endpointAddress(end) }
                    LabeledContent("开始记录") { Text(TripDateCodec.timestamp(track.startedAt)) }
                    LabeledContent("结束记录") { Text(TripDateCodec.timestamp(track.endedAt)) }
                    LabeledContent("定位里程", value: LocalTrackText.distance(track))
                    LabeledContent("记录时长", value: LocalTrackText.duration(track))
                }
                .font(.subheadline).padding().background(.ultraThinMaterial)
            }
            .task(id: track.id) { await resolveEndpoints(of: track) }
    }

    private func endpointAddress(_ address: String?) -> some View {
        Text(address ?? (addressesLoading ? "正在获取地址…" : "暂未取得地址"))
            .multilineTextAlignment(.trailing)
            .fixedSize(horizontal: false, vertical: true)
    }

    private func resolveEndpoints(of track: PhoneTripTrack) async {
        addressTrackID = track.id
        startAddress = nil
        endAddress = nil
        addressesLoading = false
        let segments = track.segments
        guard let start = segments.first?.first, let end = segments.last?.last,
              start.timestamp < end.timestamp else { return }
        addressesLoading = true
        let startName = await TrackAddressLookup.address(for: start, vehicleScope: vehicleScope)
        guard !Task.isCancelled, addressTrackID == track.id else { return }
        startAddress = startName
        let endName = await TrackAddressLookup.address(for: end, vehicleScope: vehicleScope)
        guard !Task.isCancelled, addressTrackID == track.id else { return }
        endAddress = endName
        addressesLoading = false
    }
}

struct PhoneTrackMap: View {
    let track: PhoneTripTrack
    let startAddress: String?
    let endAddress: String?
    @AppStorage("phoneTrack.alignMapDisplay") private var prefersMapAlignment = true

    var body: some View {
        let recorded = track.segments
        // Never introduce a discontinuity by transforming only one side of a
        // border crossing. These coordinates exist only for this map view.
        let canAlign = !recorded.isEmpty && recorded.lazy.joined().allSatisfy {
            PhoneTrackDisplayCoordinates.canAlign(latitude: $0.latitude, longitude: $0.longitude)
        }
        let useAlignment = canAlign && prefersMapAlignment
        let segments = recorded.map { segment in
            segment.map { coordinate($0, aligned: useAlignment) }
        }
        if let firstPoint = segments.first?.first {
            let showsEndpoints = segments.reduce(0) { $0 + $1.count } >= 2
            let bounds = segments.lazy.flatMap { $0 }.reduce(MKMapRect.null) { rect, point in
                let mapPoint = MKMapPoint(point)
                return rect.union(MKMapRect(origin: mapPoint, size: MKMapSize(width: 1, height: 1)))
            }
            let margin = 150 * MKMapPointsPerMeterAtLatitude(firstPoint.latitude)
            let frame = bounds.insetBy(dx: -max(bounds.width * (showsEndpoints ? 0.32 : 0.15), margin),
                                       dy: -max(bounds.height * (showsEndpoints ? 0.25 : 0.15), margin))
            Map(initialPosition: .rect(frame)) {
                ForEach(segments.indices, id: \.self) { index in
                    let part = segments[index]
                    if part.count > 1 {
                        MapPolyline(coordinates: part)
                            .stroke(.blue, style: StrokeStyle(lineWidth: 5, lineCap: .round, lineJoin: .round))
                    }
                }
                if showsEndpoints, let lastPoint = segments.last?.last {
                    TripEndpointAnnotation(kind: .start, coordinate: firstPoint, name: startAddress)
                    TripEndpointAnnotation(kind: .end, coordinate: lastPoint, name: endAddress)
                }
            }
            .id(useAlignment)
            .mapControls { MapCompass(); MapScaleView() }
            .safeAreaInset(edge: .top) {
                if canAlign || segments.count > 1 {
                    ViewThatFits(in: .horizontal) {
                        HStack(spacing: 7) { displayControls(canAlign: canAlign, hasGaps: segments.count > 1) }
                        VStack(spacing: 5) { displayControls(canAlign: canAlign, hasGaps: segments.count > 1) }
                    }
                    .padding(.horizontal, 12)
                    .padding(.top, 6)
                }
            }
        } else {
            ContentUnavailableView("没有可绘制的定位点", systemImage: "location.slash")
        }
    }

    @ViewBuilder
    private func displayControls(canAlign: Bool, hasGaps: Bool) -> some View {
        if canAlign {
            Menu {
                Picker("地图显示", selection: $prefersMapAlignment) {
                    Label("高德底图对齐", systemImage: "map").tag(true)
                    Label("原始 GPS", systemImage: "location").tag(false)
                }
            } label: {
                Label(prefersMapAlignment ? "底图对齐" : "原始 GPS", systemImage: "scope")
                    .font(.caption.weight(.semibold))
                    .padding(.horizontal, 10).padding(.vertical, 8)
                    .background(.regularMaterial, in: Capsule())
            }
            .accessibilityLabel("轨迹地图显示方式")
            .accessibilityValue(prefersMapAlignment ? "高德底图对齐" : "原始 GPS")
        }
        if hasGaps {
            Text("定位中断处未连线")
                .font(.caption).padding(8).background(.regularMaterial, in: Capsule())
        }
    }

    private func coordinate(_ point: PhoneTrackPoint, aligned: Bool) -> CLLocationCoordinate2D {
        if aligned {
            let display = PhoneTrackDisplayCoordinates.aligned(latitude: point.latitude, longitude: point.longitude)
            return CLLocationCoordinate2D(latitude: display.latitude, longitude: display.longitude)
        }
        return CLLocationCoordinate2D(latitude: point.latitude, longitude: point.longitude)
    }
}

struct TripEndpointAnnotation: MapContent {
    enum Kind {
        case start, end

        var title: String { self == .start ? "起点" : "终点" }
        var color: Color { self == .start ? .green : .red }
    }

    let kind: Kind
    let coordinate: CLLocationCoordinate2D
    var name: String? = nil

    var body: some MapContent {
        let cleaned = name?.trimmingCharacters(in: .whitespacesAndNewlines)
        let name = cleaned?.isEmpty == false ? cleaned : nil
        return Annotation(name.map { "\(kind.title) · \($0)" } ?? kind.title,
                          coordinate: coordinate, anchor: kind == .start ? .bottom : .top) {
            // Separate the labels even if the trip returns to the same point.
            VStack(spacing: 2) {
                if kind == .end { dot }
                VStack(spacing: 2) {
                    Text(kind.title).font(.caption2.weight(.bold))
                    if let name {
                        Text(verbatim: name)
                            .font(.caption.weight(.semibold))
                            .multilineTextAlignment(.center)
                            .lineLimit(2)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                }
                .padding(.horizontal, 8).padding(.vertical, 5)
                .frame(maxWidth: 145)
                .fixedSize(horizontal: true, vertical: false)
                .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 9))
                if kind == .start { dot }
            }
        }
    }

    private var dot: some View {
        Circle().fill(kind.color)
            .frame(width: 10, height: 10)
            .overlay { Circle().strokeBorder(.white, lineWidth: 1.5) }
            .accessibilityHidden(true)
    }
}
