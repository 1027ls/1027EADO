import SwiftUI
import PhotosUI

enum DashboardTab: Hashable { case vehicle, records, settings }

enum AppDisplayMode: String, CaseIterable, Identifiable {
    case system, light, dark
    static let storageKey = "appearance.mode"

    var id: String { rawValue }

    var title: String {
        switch self {
        case .system: "跟随系统"
        case .light: "明亮"
        case .dark: "黑暗"
        }
    }

    var icon: String {
        switch self {
        case .system: "circle.lefthalf.filled"
        case .light: "sun.max"
        case .dark: "moon"
        }
    }

    var preferredScheme: ColorScheme? {
        switch self {
        case .system: nil
        case .light: .light
        case .dark: .dark
        }
    }

    var windowStyle: UIUserInterfaceStyle {
        switch self {
        case .system: .unspecified
        case .light: .light
        case .dark: .dark
        }
    }
}

struct AppDisplayModeChoices: View {
    @Binding var selection: AppDisplayMode
    @Environment(\.dynamicTypeSize) private var textSize
    @Environment(\.colorScheme) private var colorScheme

    var body: some View {
        if textSize.isAccessibilitySize {
            VStack(spacing: 7) {
                ForEach(AppDisplayMode.allCases) { option in choice(option, stacked: false) }
            }
        } else {
            HStack(spacing: 6) {
                ForEach(AppDisplayMode.allCases) { option in choice(option, stacked: true) }
            }
        }
    }

    private func choice(_ option: AppDisplayMode, stacked: Bool) -> some View {
        let active = selection == option
        let style = DashboardStyle(scheme: selection.preferredScheme ?? colorScheme)
        return Button {
            selection = option
        } label: {
            Group {
                if stacked {
                    VStack(spacing: 4) { glyph(option, selected: active); title(option, selected: active) }
                } else {
                    HStack(spacing: 8) {
                        glyph(option, selected: active)
                        title(option, selected: active)
                        Spacer(minLength: 0)
                    }
                }
            }
            .frame(maxWidth: .infinity, minHeight: stacked ? 56 : 44)
            .contentShape(Rectangle())
            .foregroundStyle(active ? style.accent : Color.primary)
            .background(active ? style.accent.opacity(0.12) : style.background.opacity(0.8),
                        in: RoundedRectangle(cornerRadius: 10))
            .overlay {
                RoundedRectangle(cornerRadius: 10)
                    .strokeBorder(active ? style.accent.opacity(0.70) : style.edge)
                    .allowsHitTesting(false)
            }
        }
        .buttonStyle(.plain)
        .accessibilityLabel(option.title)
        .accessibilityAddTraits(active ? .isSelected : [])
    }

    private func glyph(_ option: AppDisplayMode, selected: Bool) -> some View {
        Image(systemName: selected ? "checkmark.circle.fill" : option.icon)
            .font(.subheadline.weight(.semibold))
            .accessibilityHidden(true)
    }

    private func title(_ option: AppDisplayMode, selected: Bool) -> some View {
        Text(option.title)
            .font(.caption.weight(selected ? .semibold : .medium))
            .lineLimit(1)
            .minimumScaleFactor(0.8)
    }
}

private struct DashboardStyle {
    let scheme: ColorScheme
    var isDark: Bool { scheme == .dark }
    var accent: Color { isDark ? Color(red: 0.56, green: 0.71, blue: 1) : brand }
    var brand: Color { Color(red: 0.14, green: 0.33, blue: 0.84) }
    var background: Color {
        isDark ? Color(red: 0.046, green: 0.062, blue: 0.10) : Color(red: 0.94, green: 0.96, blue: 0.98)
    }
    var sky: Color {
        isDark ? Color(red: 0.081, green: 0.125, blue: 0.23) : Color(red: 0.86, green: 0.92, blue: 1)
    }
    var card: Color {
        isDark ? Color(red: 0.084, green: 0.105, blue: 0.16) : .white
    }
    var edge: Color { isDark ? .white.opacity(0.11) : .black.opacity(0.075) }

    var backdrop: some View {
        VStack(spacing: 0) {
            LinearGradient(colors: [sky, background], startPoint: .top, endPoint: .bottom)
                .frame(height: 280)
            background
        }
        .ignoresSafeArea()
        .accessibilityHidden(true)
    }

    func panel(_ radius: CGFloat = 22) -> some View {
        let shape = RoundedRectangle(cornerRadius: radius)
        return shape.fill(card).overlay { shape.strokeBorder(edge) }
    }

    func icon(_ symbol: String, size: CGFloat = 40) -> some View {
        Image(systemName: symbol)
            .font(.system(size: size * 0.42, weight: .semibold))
            .foregroundStyle(accent)
            .frame(width: size, height: size)
            .background(accent.opacity(0.11), in: RoundedRectangle(cornerRadius: size * 0.30))
            .accessibilityHidden(true)
    }
}

private struct DashboardSectionTitle: View {
    let title: String
    let icon: String
    let style: DashboardStyle

    var body: some View {
        HStack(spacing: 8) {
            style.icon(icon, size: 32)
            Text(title)
                .font(.title2.weight(.bold))
                .accessibilityAddTraits(.isHeader)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }
}

private enum VehiclePaintPreference {
    static let defaultHex = "#676D70"

    static func validated(_ value: String) -> String? {
        let bytes = Array(value.utf8)
        guard bytes.count == 7, bytes.first == 35, bytes.dropFirst().allSatisfy({
            (48...57).contains($0) || (65...70).contains($0) || (97...102).contains($0)
        }) else { return nil }
        return value.uppercased()
    }

    static func color(for value: String) -> Color {
        let hex = validated(value) ?? defaultHex
        let rgb = UInt32(hex.dropFirst(), radix: 16) ?? 0x676D70
        return Color(.sRGB, red: Double((rgb >> 16) & 0xff) / 255,
                     green: Double((rgb >> 8) & 0xff) / 255, blue: Double(rgb & 0xff) / 255)
    }

    static func hex(for color: Color) -> String? {
        guard let sRGB = CGColorSpace(name: CGColorSpace.sRGB),
              let components = UIColor(color).cgColor.converted(to: sRGB, intent: .relativeColorimetric, options: nil)?.components,
              components.count >= 3, components.prefix(3).allSatisfy(\.isFinite) else { return nil }
        let values = components.prefix(3).map { Int((max(0, min(1, $0)) * 255).rounded()) }
        return String(format: "#%02X%02X%02X", values[0], values[1], values[2])
    }
}

private enum VehicleBackdropChoice: String, CaseIterable, Identifiable {
    case original, defaultSky, photo
    case snowRidge, amberDunes, rainCity, forestMist, oceanCliff, moonSalt
    case autumnRidge, studioGarage, cityDawn, steppeSky, dayStudio

    var id: String { rawValue }

    static var presets: [Self] { allCases.filter { $0.presetAsset != nil } }

    func resolved(hasPhoto: Bool) -> Self {
        switch self {
        case .original: hasPhoto ? .photo : .defaultSky
        case .photo where !hasPhoto: .defaultSky
        default: self
        }
    }

    var title: String {
        switch self {
        case .original, .defaultSky: "默认背景"
        case .photo: "自定义背景"
        case .snowRidge: "雪岭蓝调"
        case .amberDunes: "戈壁晨光"
        case .rainCity: "雨夜街灯"
        case .forestMist: "松林薄雾"
        case .oceanCliff: "海岸长风"
        case .moonSalt: "月下盐湖"
        case .autumnRidge: "空山秋色"
        case .studioGarage: "静谧车库"
        case .cityDawn: "城市天际"
        case .steppeSky: "草原天光"
        case .dayStudio: "极简白昼"
        }
    }

    var presetAsset: String? {
        switch self {
        case .original, .defaultSky, .photo: nil
        case .snowRidge: "BackdropSnowRidge"
        case .amberDunes: "BackdropAmberDunes"
        case .rainCity: "BackdropRainCity"
        case .forestMist: "BackdropForestMist"
        case .oceanCliff: "BackdropOceanCliff"
        case .moonSalt: "BackdropMoonSalt"
        case .autumnRidge: "BackdropAutumnRidge"
        case .studioGarage: "BackdropStudioGarage"
        case .cityDawn: "BackdropCityDawn"
        case .steppeSky: "BackdropSteppeSky"
        case .dayStudio: "BackdropDayStudio"
        }
    }

    var previewAsset: String { presetAsset.map { $0 + "Thumb" } ?? "BackdropSteppeSkyThumb" }
}

struct RootView: View {
    @Environment(\.scenePhase) private var scenePhase
    @State private var showingMessage = false
    @EnvironmentObject private var session: AppSession
    @Binding var selectedTab: DashboardTab
    @Binding var showingLiveDriving: Bool
    @Binding var appearanceMode: AppDisplayMode
    var body: some View {
        Group {
            if session.loggedIn {
                DashboardView(selectedTab: $selectedTab, showingLiveDriving: $showingLiveDriving,
                              appearanceMode: $appearanceMode)
            } else {
                LoginView()
            }
        }
            // Face ID can temporarily cover the app. Defer only presentation,
            // never a command, until the alert can be presented.
            .onChange(of: scenePhase == .active ? session.message : nil, initial: true) { _, text in
                if text != nil { showingMessage = true }
                else if session.message == nil { showingMessage = false }
            }
            .alert("提示", isPresented: $showingMessage) {
                Button("好") { session.message = nil }
            } message: { Text(verbatim: session.message ?? "") }
    }

}

struct LoginView: View {
    @EnvironmentObject private var session: AppSession
    @Environment(\.colorScheme) private var colorScheme
    @State private var phone = ""
    @State private var code = ""
    private var style: DashboardStyle { .init(scheme: colorScheme) }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 22) {
                VStack(alignment: .leading, spacing: 9) {
                    Image("LaunchMark")
                        .resizable().scaledToFit()
                        .frame(width: 72, height: 72)
                        .clipShape(RoundedRectangle(cornerRadius: 18))
                        .padding(.bottom, 6)
                        .accessibilityHidden(true)
                    Text("1027EADO").font(.largeTitle.weight(.bold))
                        .accessibilityAddTraits(.isHeader)
                    Text("登录长安账号，查看车辆状态与行程。")
                        .font(.subheadline).foregroundStyle(.secondary)
                }
                VStack(alignment: .leading, spacing: 14) {
                    Label("短信验证码登录", systemImage: "person.crop.circle")
                        .font(.headline)
                        .accessibilityAddTraits(.isHeader)
                    TextField("手机号", text: $phone)
                        .textContentType(.telephoneNumber)
                        .keyboardType(.phonePad)
                        .textFieldStyle(.roundedBorder)
                    ViewThatFits(in: .horizontal) {
                        HStack { codeField; sendCodeButton }
                        VStack(alignment: .leading, spacing: 8) { codeField; sendCodeButton }
                    }
                    Button {
                        Task { await session.login(phone: phone, code: code) }
                    } label: {
                        Text("登录并绑定车辆")
                            .frame(maxWidth: .infinity, minHeight: 36)
                    }
                    .buttonStyle(.borderedProminent)
                    .tint(style.brand)
                    .disabled(phone.count < 11 || code.isEmpty || session.busy)
                }
                .padding(19)
                .background { style.panel() }
            }
            .padding(.top, 42)
            .pageLayout()
        }
        .scrollDismissesKeyboard(.interactively)
        .background { style.backdrop }
        .tint(style.accent)
        .overlay { if session.busy { ProgressView().padding(22).background(.regularMaterial, in: RoundedRectangle(cornerRadius: 16)) } }
    }

    private var codeField: some View {
        TextField("短信验证码", text: $code)
            .textContentType(.oneTimeCode)
            .keyboardType(.numberPad)
            .textFieldStyle(.roundedBorder)
    }

    private var sendCodeButton: some View {
        Button("获取验证码") { Task { await session.sendCode(phone: phone) } }
            .buttonStyle(.bordered)
            .fixedSize(horizontal: true, vertical: false)
            .disabled(phone.count < 11)
    }
}

struct DashboardView: View {
    // Hide these local tools without deleting records or changing their storage.
    private static let showsLocalVehicleTools = false

    private typealias Tab = DashboardTab
    private enum RecordsSection: Hashable { case trips, media }

    private enum LocalVehicleTool: String, Identifiable {
        case parking, fuel
        var id: String { rawValue }
    }

    @EnvironmentObject private var session: AppSession
    @EnvironmentObject private var phoneTrackRecorder: PhoneTrackRecorder
    @Environment(\.colorScheme) private var colorScheme
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @Environment(\.scenePhase) private var scenePhase
    @Binding var selectedTab: DashboardTab
    @Binding var showingLiveDriving: Bool
    @Binding var appearanceMode: AppDisplayMode
    @State private var command: VehicleCommand?
    @AppStorage("dashboard.shortcutOrder") private var savedOrder = ""
    @State private var showsMoreControls = false
    @State private var pendingMoreControl: VehicleCommand?
    @State private var sorting = false
    @State private var showingVehicleDetails = false
    @State private var vehicleDetailsMessage: String?
    @State private var recentParkingLocation: RecentParkingLocation?
    @State private var parkingReadFailed = false
    @State private var showingAllPhotos = false
    @State private var showingDashcam = false
    @State private var recordsSection: RecordsSection = .trips
    @State private var selectedPhoto: RemotePhoto?
    @State private var localTool: LocalVehicleTool?
    @State private var vehicleBackdropImage: UIImage?
    @State private var didLoadVehicleBackdrop = false
    @AppStorage("appearance.vehicleBackdropChoice") private var vehicleBackdropChoice = VehicleBackdropChoice.original
    @AppStorage(ParkingStore.summaryKey) private var parkingSummary = ""
    @AppStorage("appearance.vehicleBody") private var vehicleBody = "standard"
    @AppStorage("appearance.vehiclePaint") private var vehiclePaint = VehiclePaintPreference.defaultHex

    private var style: DashboardStyle { .init(scheme: colorScheme) }
    private var accent: Color { style.accent }
    private var background: Color { style.background }
    private let secondary = Color.secondary
    private let defaults: [VehicleCommand] = [
        .lock, .unlock, .findCar, .flash,
        .openWindow, .windowSlit, .closeWindow, .liftSunroof,
        .openSunroof, .closeSunroof, .startEngine, .stopEngine
    ]

    private var status: VehicleStatus { session.status }
    private var hasStatus: Bool { status.updatedAt != .distantPast }
    private let recentParkingStore = RecentParkingLocationStore()
    private var parkingScope: String? { session.loggedIn ? PhoneTrackVehicleScope.current() : nil }
    private var visibleParkingLocation: RecentParkingLocation? {
        recentParkingLocation?.vehicleScope == parkingScope ? recentParkingLocation : nil
    }
    private var shortcuts: [VehicleCommand] {
        let order = savedOrder.split(separator: ",").compactMap { VehicleCommand(rawValue: String($0)) }
        return order.count == defaults.count && Set(order) == Set(defaults) ? order : defaults
    }
    private var movableShortcuts: [VehicleCommand] { shortcuts.filter { $0 != .findCar } }
    private var homeShortcuts: [VehicleCommand] { [.findCar] + movableShortcuts.prefix(3) }
    private var otherShortcuts: [VehicleCommand] { Array(movableShortcuts.dropFirst(3)) }
    private var controlColumnCount: Int { dynamicTypeSize >= .xxxLarge ? 2 : 4 }
    private var visibleModelFeedbackID: UUID? {
        selectedTab == .vehicle && session.message == nil ? session.modelFeedback?.id : nil
    }

    var body: some View {
        TabView(selection: $selectedTab) {
            GeometryReader { geometry in
                ScrollViewReader { scroll in
                    ScrollView {
                        VStack(alignment: .leading, spacing: 8) {
                            header
                            vehicleSummary
                            if let warning = session.lowVoltageWarning { batteryWarning(warning) }
                            carStage(height: min(max(168, geometry.size.height * 0.28), 218)).id("vehicle-stage")
                            stats
                            vehicleDetailsCard
                            AirConditioningCard()
                            quickControls
                            RecentParkingLocationCard(location: visibleParkingLocation,
                                                      readFailed: parkingReadFailed,
                                                      openMap: openRecentParkingInAmap)
                                .background { panel(18) }
                            if Self.showsLocalVehicleTools { localTools }
                        }
                        .padding(.horizontal, 18)
                        .padding(.top, 6)
                        .padding(.bottom, 14)
                        .frame(maxWidth: 520)
                        .frame(maxWidth: .infinity)
                    }
                    .refreshable { await session.refresh() }
                    .onChange(of: visibleModelFeedbackID, initial: true) { _, eventID in
                        if eventID != nil && (dynamicTypeSize >= .xxxLarge || geometry.size.height < 600) {
                            scroll.scrollTo("vehicle-stage", anchor: .center)
                        }
                    }
                }
            }
            .background(vehicleBackground)
            .tabItem { Label("车辆", systemImage: "car.fill") }
            .tag(Tab.vehicle)

            ScrollView {
                VStack(alignment: .leading, spacing: 10) {
                    DashboardSectionTitle(title: "车辆记录", icon: "clock.arrow.circlepath", style: style)
                    Picker("记录分类", selection: $recordsSection) {
                        Text("行程与轨迹").tag(RecordsSection.trips)
                        Text("车辆影像").tag(RecordsSection.media)
                    }
                    .pickerStyle(.segmented)
                    switch recordsSection {
                    case .trips:
                        CarTripHistoryPanel()
                        PhoneTracksPanel()
                            .padding(.horizontal, 14)
                            .padding(.bottom, 12)
                            .background { panel(22) }
                    case .media:
                        remoteCamera
                        dashcamEntry
                    }
                }.pageLayout()
            }
            .refreshable {
                if recordsSection == .trips { CarHotspotSyncCoordinator.shared.retryNow() }
                else { await session.refresh() }
            }
            .background { style.backdrop }
            .tabItem { Label("记录", systemImage: "clock.arrow.circlepath") }
            .tag(Tab.records)

            SettingsPage(vehicleBackdropImage: $vehicleBackdropImage, vehicleBackdropChoice: $vehicleBackdropChoice,
                         vehiclePaint: $vehiclePaint, appearanceMode: $appearanceMode)
                .tabItem { Label("设置", systemImage: "gearshape.fill") }
                .tag(Tab.settings)
        }
        .tint(accent)
        .background(background.ignoresSafeArea())
        .foregroundStyle(.primary)
        .task {
            guard !didLoadVehicleBackdrop else { return }
            didLoadVehicleBackdrop = true
            if let data = VehicleBackdropStore.load() {
                vehicleBackdropImage = UIImage(data: data)
            }
        }
        .overlay {
            if session.busy {
                VStack(spacing: 12) {
                    ProgressView()
                    if let progress = session.airProgress { Text(progress).font(.subheadline) }
                }
                .padding(24).background(.regularMaterial, in: RoundedRectangle(cornerRadius: 16))
            }
        }
        .sheet(item: $command) { item in commandSheet(item) }
        .sheet(isPresented: $showsMoreControls, onDismiss: executePendingMoreControl) { moreControlsSheet }
        .sheet(isPresented: $showingVehicleDetails) { vehicleDetailsSheet }
        .fullScreenCover(isPresented: $showingLiveDriving) { LiveVehicleDrivingPage() }
        .sheet(isPresented: $showingAllPhotos) { PhotoGalleryView(photos: session.photos) }
        .sheet(isPresented: $showingDashcam) { DashcamOnlineView() }
        .fullScreenCover(item: $selectedPhoto) { PhotoViewer(photo: $0) }
        .sheet(item: localToolPresentation) { tool in
            switch tool {
            case .parking:
                ParkingAssistantView()
            case .fuel:
                FuelLedgerView(odometerHint: hasStatus && status.odometer.isFinite && status.odometer > 0 ? status.odometer : nil)
            }
        }
        .onChange(of: session.pendingCommand) { _, value in if let value { command = value; session.pendingCommand = nil } }
        .onReceive(phoneTrackRecorder.$recordings) { updateRecentParking(from: $0) }
        .onChange(of: parkingScope, initial: true) { _, _ in
            updateRecentParking(from: phoneTrackRecorder.recordings)
        }
        .onChange(of: scenePhase) { _, phase in
            if phase == .active { updateRecentParking(from: phoneTrackRecorder.recordings) }
        }
    }

    private var localToolPresentation: Binding<LocalVehicleTool?> {
        Self.showsLocalVehicleTools ? $localTool : .constant(nil)
    }

    private var activeVehicleBackdrop: UIImage? {
        let choice = vehicleBackdropChoice.resolved(hasPhoto: vehicleBackdropImage != nil)
        if choice == .photo { return vehicleBackdropImage }
        guard let name = choice.presetAsset else { return nil }
        return UIImage(named: name)
    }

    private var vehicleBackground: some View {
        GeometryReader { geometry in
            if let activeVehicleBackdrop {
                // Keep the photo visible behind the car while preserving the
                // contrast of the status/header and the cards farther down.
                let height = min(geometry.size.height, max(360, geometry.size.height * 0.72))
                Image(uiImage: activeVehicleBackdrop)
                    .resizable()
                    .scaledToFill()
                    .frame(width: geometry.size.width, height: height)
                    .clipped()
                    .overlay {
                        LinearGradient(stops: [.init(color: background.opacity(0.94), location: 0),
                                               .init(color: background.opacity(0.83), location: 0.25),
                                               .init(color: background.opacity(0.14), location: 0.44),
                                               .init(color: background.opacity(0.12), location: 0.67),
                                               .init(color: background, location: 1)],
                                       startPoint: .top, endPoint: .bottom)
                    }
            } else {
                Image("BackdropSteppeSky")
                    .resizable()
                    .scaledToFill()
                    .frame(width: geometry.size.width, height: geometry.size.height, alignment: .top)
                    .clipped()
                    .overlay {
                        LinearGradient(stops: [.init(color: style.sky.opacity(style.isDark ? 0.83 : 0.90), location: 0),
                                               .init(color: style.sky.opacity(style.isDark ? 0.68 : 0.70), location: 0.19),
                                               .init(color: background.opacity(style.isDark ? 0.35 : 0.24), location: 0.42),
                                               .init(color: background, location: 0.75)],
                                       startPoint: .top, endPoint: .bottom)
                    }
            }
        }
        .background(background)
        .ignoresSafeArea()
        .accessibilityHidden(true)
    }

    private var sortingSheet: some View {
        NavigationStack {
            List {
                Section {
                    LabeledContent("一键找车", value: "固定在首页")
                }
                Section {
                    ForEach(movableShortcuts) { item in
                        LabeledContent(label(for: item)) {
                            if homeShortcuts.contains(item) {
                                Text("首页").font(.caption).foregroundStyle(.secondary)
                            }
                        }
                    }
                    .onMove(perform: moveShortcut)
                } footer: {
                    Text("除一键找车外，排在最前面的三项会显示在首页。")
                }
            }
            .environment(\.editMode, .constant(.active))
            .navigationTitle("快捷控制排序")
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("完成") { sorting = false }
                }
            }
        }
    }

    private func moveShortcut(from offsets: IndexSet, to destination: Int) {
        var order = movableShortcuts
        order.move(fromOffsets: offsets, toOffset: destination)
        savedOrder = ([.findCar] + order).map(\.rawValue).joined(separator: ",")
    }

    private var header: some View {
        HStack(spacing: 9) {
            Image("LaunchMark")
                .resizable()
                .scaledToFit()
                .frame(width: 25, height: 25)
                .clipShape(RoundedRectangle(cornerRadius: 6))
                .accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 1) {
                Text("1027EADO").font(.caption2.weight(.semibold)).tracking(0.7).foregroundStyle(secondary)
                Text(status.carName).font(.title2.weight(.bold))
                    .accessibilityAddTraits(.isHeader)
            }
            Spacer(minLength: 4)
            Button { Task { await session.refresh(force: true) } } label: {
                headerIcon("arrow.clockwise")
            }
            .accessibilityLabel("刷新")
            Menu {
                Button("退出登录", role: .destructive) { session.logout() }
            } label: {
                headerIcon("ellipsis")
            }
            .accessibilityLabel("更多")
        }
        .buttonStyle(.plain)
        .frame(minHeight: 44)
    }

    private func headerIcon(_ symbol: String) -> some View {
        Image(systemName: symbol)
            .font(.system(size: 15, weight: .medium))
            .foregroundStyle(.primary)
            .frame(width: 36, height: 36)
            .background(style.card, in: Circle())
            .overlay { Circle().strokeBorder(style.edge) }
            .frame(minWidth: 44, minHeight: 44)
            .contentShape(.rect)
    }

    private var vehicleSummary: some View {
        ViewThatFits(in: .horizontal) {
            HStack(spacing: 6) { vehicleStatusChips; Spacer(minLength: 0); vehicleMileage }
            VStack(alignment: .leading, spacing: 6) {
                HStack(spacing: 6) { vehicleStatusChips }
                vehicleMileage
            }
            VStack(alignment: .leading, spacing: 6) { vehicleStatusChips; vehicleMileage }
        }
    }

    @ViewBuilder private var vehicleStatusChips: some View {
        chip(hasStatus ? (status.locked ? "已锁车" : "未锁车") : "暂无车况",
             symbol: hasStatus ? (status.locked ? "lock.fill" : "lock.open.fill") : "clock",
             highlighted: hasStatus && !status.locked)
        let online = status.connectionState
        if hasStatus {
            chip(online.map { $0 ? "在线" : "离线" } ?? "状态未知",
                 symbol: online == true ? "antenna.radiowaves.left.and.right" : "circle.dashed",
                 highlighted: online == true)
        }
    }

    private var vehicleMileage: some View {
        chip(hasStatus ? status.odometer.formatted(.number.precision(.fractionLength(0))) + " km" : "— km",
             symbol: "gauge.with.dots.needle.50percent")
            .accessibilityLabel("总里程")
            .accessibilityValue(hasStatus ? "\(status.odometer.formatted(.number.precision(.fractionLength(0)))) 公里" : "暂无")
    }

    private func chip(_ text: String, symbol: String, highlighted: Bool = false) -> some View {
        Label(text, systemImage: symbol)
            .font(.caption.weight(.medium).monospacedDigit())
            .fixedSize(horizontal: true, vertical: false)
            .foregroundStyle(highlighted ? accent : secondary)
            .padding(.horizontal, 9)
            .padding(.vertical, 6)
            .background(highlighted ? accent.opacity(0.10) : style.card, in: Capsule())
            .overlay { Capsule().strokeBorder(highlighted ? accent.opacity(0.24) : style.edge) }
    }

    private func carStage(height: CGFloat) -> some View {
        let paint = VehiclePaintPreference.validated(vehiclePaint) ?? VehiclePaintPreference.defaultHex
        return VehicleStage(paint: VehiclePaintPreference.color(for: paint), pose: status.modelPose, tirePressures: status.tirePressures,
                     feedback: session.message == nil ? session.modelFeedback : nil,
                     isSelected: selectedTab == .vehicle,
                     acknowledgeFeedback: session.acknowledgeModelFeedback, bodyStyle: vehicleBody)
            .frame(height: height)
            .padding(.horizontal, -18)
    }

    private var stats: some View {
        metricGrid {
            stat("剩余油量", value: hasStatus ? "\(status.fuel)%" : "—", icon: "drop.fill")
            stat("续航里程", value: hasStatus ? "\(status.range) km" : "—", icon: "road.lanes")
            stat("平均油耗", value: status.averageFuelConsumption.map { String(format: "%.1f L", $0) } ?? "—", icon: "fuelpump")
            stat("车外温度", value: hasStatus ? "\(status.outsideTemperature)℃" : "—", icon: "thermometer.medium")
        }
        .padding(.horizontal, 7)
        .padding(.vertical, 9)
        .background { panel(18) }
    }

    private func metricGrid<Content: View>(@ViewBuilder content: () -> Content) -> some View {
        LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 4), count: controlColumnCount), spacing: 8) {
            content()
        }
    }

    private var localTools: some View {
        VStack(alignment: .leading, spacing: 9) {
            Text("用车工具").font(.headline)
            ViewThatFits(in: .horizontal) {
                HStack(alignment: .top, spacing: 8) {
                    parkingTool
                    fuelTool
                }
                VStack(spacing: 8) {
                    parkingTool
                    fuelTool
                }
            }
        }
        .padding(.top, 15)
    }

    private var parkingTool: some View {
        localToolCard(.parking, title: "停车助手", icon: "parkingsign.circle.fill",
                      detail: parkingSummary.isEmpty ? "记车位、找车" : parkingSummary)
    }

    private var fuelTool: some View {
        localToolCard(.fuel, title: "加油账单", icon: "fuelpump.fill", detail: "记油费、算油耗")
    }

    private func localToolCard(_ tool: LocalVehicleTool, title: String, icon: String, detail: String) -> some View {
        Button { localTool = tool } label: {
            VStack(alignment: .leading, spacing: 5) {
                Label(title, systemImage: icon)
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(accent)
                Text(detail)
                    .font(.caption)
                    .foregroundStyle(secondary)
                    .lineLimit(2)
            }
            .padding(11)
            .frame(maxWidth: .infinity, minHeight: 64, alignment: .leading)
            .background { panel(16) }
        }
        .buttonStyle(.plain)
    }

    private func stat(_ name: String, value: String, icon: String) -> some View {
        VStack(spacing: 4) {
            Text(value).font(.subheadline.weight(.bold).monospacedDigit())
                .lineLimit(1).minimumScaleFactor(0.78)
            Label(name, systemImage: icon)
                .font(.caption2.weight(.medium)).foregroundStyle(secondary)
                .multilineTextAlignment(.center)
                .fixedSize(horizontal: false, vertical: true)
        }
        .frame(maxWidth: .infinity)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(name)
        .accessibilityValue(value)
    }

    private var stowRow: some View {
        VStack(alignment: .leading, spacing: 5) {
            Button { Task { await session.stowVehicle() } } label: {
                HStack(spacing: 9) {
                    style.icon("lock.shield.fill", size: 32)
                    VStack(alignment: .leading, spacing: 2) {
                        Text("一键收车").font(.subheadline.weight(.bold)).foregroundStyle(.primary)
                        Text("关车窗 → 关天窗 → 锁车").font(.caption).foregroundStyle(secondary)
                    }
                    Spacer(minLength: 4)
                    Image(systemName: "faceid")
                        .font(.system(size: 17, weight: .medium))
                        .foregroundStyle(accent)
                        .accessibilityHidden(true)
                }
                .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .disabled(session.busy || session.vehicleActionInProgress)
            .accessibilityLabel("一键收车")
            .accessibilityHint("刷脸后依次关车窗、关天窗、锁车。请停车后使用，先确认车窗和天窗附近无人。")

            if let progress = session.stowProgress {
                HStack(spacing: 8) {
                    ProgressView().controlSize(.small).accessibilityHidden(true)
                    Text(progress).font(.footnote.weight(.medium)).foregroundStyle(.primary)
                }
                .accessibilityElement(children: .combine)
            } else {
                Text("请停车后使用，先确认车窗和天窗附近无人。")
                    .font(.caption2)
                    .foregroundStyle(secondary)
            }
        }
    }

    private var quickControls: some View {
        VStack(alignment: .leading, spacing: 6) {
            dashboardCardHeader("快捷控制", actionTitle: "全部控制") { showsMoreControls = true }
            controlGrid(homeShortcuts) { item in
                Task { await session.executeQuickControl(item) }
            }
            Divider().padding(.top, 3)
            stowRow
        }
        .padding(.horizontal, 14)
        .padding(.top, 1)
        .padding(.bottom, 10)
        .background { panel(22) }
    }

    private var moreControlsSheet: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 16) {
                    Label("点击后使用 Face ID 验证", systemImage: "faceid")
                        .font(.subheadline).foregroundStyle(secondary)
                    Text("首页常用").font(.headline).accessibilityAddTraits(.isHeader)
                    controlGrid(homeShortcuts, action: selectMoreControl)
                    Text("其他控制").font(.headline).accessibilityAddTraits(.isHeader)
                    controlGrid(otherShortcuts, action: selectMoreControl)
                }
                .pageLayout()
            }
            .navigationTitle("全部控制")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .topBarLeading) {
                    Button("排序") { sorting = true }
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("完成") { showsMoreControls = false }
                }
            }
            .sheet(isPresented: $sorting) { sortingSheet }
        }
    }

    private func selectMoreControl(_ item: VehicleCommand) {
        guard pendingMoreControl == nil, !session.busy, !session.vehicleActionInProgress else { return }
        pendingMoreControl = item
        showsMoreControls = false
    }

    private func executePendingMoreControl() {
        guard let item = pendingMoreControl else { return }
        pendingMoreControl = nil
        // Present Face ID and any result only after returning to the dashboard.
        Task { await session.executeQuickControl(item) }
    }

    private func controlGrid(_ items: [VehicleCommand], action: @escaping (VehicleCommand) -> Void) -> some View {
        LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 8), count: controlColumnCount), spacing: 8) {
            ForEach(items) { item in
                controlTile(item) { action(item) }
            }
        }
    }

    private func controlTile(_ item: VehicleCommand, action: @escaping () -> Void) -> some View {
        let tone = controlColor(for: item)
        return Button(action: action) {
            VStack(spacing: 4) {
                controlIcon(for: item)
                    .foregroundStyle(tone)
                    .frame(width: 32, height: 32)
                    .background(tone.opacity(style.isDark ? 0.20 : 0.12),
                                in: RoundedRectangle(cornerRadius: 11))
                    .accessibilityHidden(true)
                Text(label(for: item))
                    .font(.caption.weight(.semibold))
                    .foregroundStyle(.primary)
                    .multilineTextAlignment(.center)
                    .fixedSize(horizontal: false, vertical: true)
            }
            .padding(.horizontal, 3)
            .padding(.vertical, 6)
            .frame(maxWidth: .infinity, minHeight: 62)
            .background(tone.opacity(style.isDark ? 0.065 : 0.035),
                        in: RoundedRectangle(cornerRadius: 13))
            .contentShape(RoundedRectangle(cornerRadius: 13))
        }
        .buttonStyle(.plain)
        .disabled(session.busy || session.vehicleActionInProgress)
        .accessibilityHint("通过 Face ID 后发送指令")
    }

    @ViewBuilder private func controlIcon(for item: VehicleCommand) -> some View {
        let symbol: String = switch item {
        case .openWindow: "arrow.down.square"
        case .windowSlit: "wind"
        case .closeWindow: "arrow.up.square"
        case .liftSunroof: "chevron.up.square"
        case .openSunroof: "sun.max.fill"
        case .closeSunroof: "rectangle.fill"
        case .findCar: "location.viewfinder"
        case .flash: "headlight.high.beam.fill"
        case .stopEngine: "stop.circle.fill"
        default: item.symbol
        }
        Image(systemName: symbol).font(.system(size: 17, weight: .semibold))
    }

    private func controlColor(for item: VehicleCommand) -> Color {
        switch item {
        case .lock, .unlock: accent
        case .openAir, .closeAir:
            style.isDark ? Color(red: 0.40, green: 0.86, blue: 0.88) : .cyan
        case .findCar, .liftSunroof, .openSunroof, .closeSunroof:
            style.isDark ? Color(red: 0.76, green: 0.69, blue: 1) : .indigo
        case .openWindow, .windowSlit, .closeWindow:
            style.isDark ? Color(red: 0.45, green: 0.86, blue: 0.86) : .teal
        case .flash, .startEngine:
            style.isDark ? Color(red: 1, green: 0.76, blue: 0.38) : Color(red: 0.63, green: 0.33, blue: 0.07)
        case .stopEngine:
            style.isDark ? Color(red: 1, green: 0.58, blue: 0.59) : .red
        }
    }

    private func label(for item: VehicleCommand) -> String {
        switch item {
        case .openSunroof: "天窗全开"
        case .findCar: "一键找车"
        default: item.title
        }
    }

    private func dashboardCardHeader(_ title: String, actionTitle: String, action: @escaping () -> Void) -> some View {
        HStack(spacing: 8) {
            Text(title).font(.headline).accessibilityAddTraits(.isHeader)
            Spacer(minLength: 4)
            Button(action: action) {
                HStack(spacing: 4) {
                    Text(actionTitle)
                    Image(systemName: "chevron.right")
                        .font(.caption2.weight(.semibold)).accessibilityHidden(true)
                }
                .font(.caption.weight(.semibold))
                .foregroundStyle(accent)
                .frame(minHeight: 44)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
        }
    }

    private var vehicleDetailsCard: some View {
        let voltage = hasStatus && status.voltage.isFinite && status.voltage > 0
            ? String(format: "%.1f V", status.voltage) : "—"
        let temperature = hasStatus ? "\(status.insideTemperature)℃" : "—"
        let pressureCount = hasStatus && status.tirePressures != nil ? pressureReadings.count : 0
        return VStack(alignment: .leading, spacing: 4) {
            dashboardCardHeader("车况详情", actionTitle: "更多车况") { showingVehicleDetails = true }
            metricGrid {
                stat("电瓶电压", value: voltage, icon: "battery.75percent")
                PhoneSpeedDashboardTile { speedText in
                    Button { showingLiveDriving = true } label: {
                        stat("手机实时测速", value: speedText, icon: "speedometer")
                    }
                    .buttonStyle(.plain)
                    .accessibilityHint("打开全屏驾驶仪表")
                }
                stat("车内温度", value: temperature, icon: "thermometer.medium")
                stat("胎压上报", value: pressureCount > 0 ? "\(pressureCount)/4 轮" : "—",
                     icon: "gauge.with.dots.needle.50percent")
            }
        }
        .padding(.horizontal, 14)
        .padding(.bottom, 11)
        .background { panel(22) }
    }

    private var vehicleDetailsSheet: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 0) {
                    details
                    if !pressureReadings.isEmpty { tirePressureCard(pressureReadings) }
                }
                .pageLayout()
            }
            .background { style.backdrop }
            .navigationTitle("车况详情")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("完成") { showingVehicleDetails = false }
                }
            }
            .alert("提示", isPresented: Binding(
                get: { vehicleDetailsMessage != nil },
                set: { if !$0 { vehicleDetailsMessage = nil } }
            )) {
                Button("好") { vehicleDetailsMessage = nil }
            } message: {
                Text(vehicleDetailsMessage ?? "")
            }
        }
    }

    private func batteryWarning(_ warning: String) -> some View {
        Label(warning, systemImage: "battery.25percent")
            .font(.caption.weight(.semibold))
            .foregroundStyle(style.isDark ? Color.orange : Color(red: 0.62, green: 0.32, blue: 0.07))
            .padding(9)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(.orange.opacity(style.isDark ? 0.18 : 0.12), in: RoundedRectangle(cornerRadius: 12))
    }

    private var details: some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack(spacing: 10) {
                style.icon("car.side", size: 36)
                Text("车辆状态").font(.headline).accessibilityAddTraits(.isHeader)
            }
            if let warning = session.lowVoltageWarning {
                batteryWarning(warning)
            }
            if let time = status.terminalTime {
                Text("上报于 \(time.formatted(.dateTime.hour().minute()))")
                    .font(.caption).foregroundStyle(secondary).monospacedDigit()
            }
            statusRow("电瓶", symbol: "battery.75percent", value: hasStatus ? String(format: "%.1f V", status.voltage) : "—")
            Divider()
            statusRow("空调状态", symbol: "fan", value: hasStatus ? (status.airConditioningOn ? "已开启" : "已关闭") : "—")
            statusRow("车内温度", symbol: "thermometer.medium", value: hasStatus ? "\(status.insideTemperature)℃" : "—")
            statusRow("空调设定温度", symbol: "thermometer.sun", value: hasStatus ? "\(status.airTemperature)℃" : "—")
            if visibleParkingLocation != nil {
                Divider()
                Button(action: openRecentParkingInAmap) {
                    HStack {
                        Label("在高德地图中查看车辆", systemImage: "location.fill")
                        Spacer()
                        Image(systemName: "arrow.up.right").accessibilityHidden(true)
                    }
                    .font(.subheadline.weight(.semibold))
                    .frame(minHeight: 44)
                    .contentShape(.rect)
                }
                .buttonStyle(.plain)
                .foregroundStyle(accent)
            }
        }
        .font(.subheadline)
        .padding(16)
        .background { panel(22) }
        .padding(.top, 12)
    }

    private func statusRow(_ title: String, symbol: String, value: String) -> some View {
        LabeledContent {
            Text(value).fontWeight(.semibold).monospacedDigit().foregroundStyle(.primary)
        } label: {
            Label(title, systemImage: symbol).foregroundStyle(secondary)
        }
    }

    private var pressureReadings: [(String, Double)] {
        guard let pressures = status.tirePressures else { return [] }
        let wheels: [(String, Double?)] = [
            ("左前", pressures.leftFront), ("右前", pressures.rightFront),
            ("左后", pressures.leftRear), ("右后", pressures.rightRear)
        ]
        return wheels.compactMap { name, pressure in
            guard let pressure, pressure.isFinite, (10...600).contains(pressure) else { return nil }
            return (name, pressure)
        }
    }

    private func tirePressureCard(_ readings: [(String, Double)]) -> some View {
        let time = (status.terminalTime ?? status.updatedAt)
            .formatted(.dateTime.month().day().hour().minute())
        return VStack(alignment: .leading, spacing: 12) {
            HStack {
                style.icon("gauge.with.dots.needle.50percent", size: 36)
                Text("胎压").font(.headline).accessibilityAddTraits(.isHeader)
                Spacer()
                Text(status.terminalTime == nil ? "读取 \(time)" : "上报 \(time)")
                    .font(.caption2).foregroundStyle(.secondary)
            }
            LazyVGrid(columns: Array(repeating: GridItem(.flexible()),
                                    count: dynamicTypeSize.isAccessibilitySize ? 1 : 2), spacing: 8) {
                ForEach(readings, id: \.0) { name, value in
                    LabeledContent {
                        Text("\(value.formatted(.number.precision(.fractionLength(0)))) kPa")
                            .fontWeight(.semibold)
                    } label: { Text(name).foregroundStyle(secondary) }
                        .font(.subheadline.monospacedDigit())
                        .padding(9)
                        .background(style.background, in: RoundedRectangle(cornerRadius: 10))
                }
            }
            Text("未上报的车轮不显示。以上为上次车况，以车机仪表为准。")
                .font(.caption).foregroundStyle(.secondary)
        }
        .padding(16)
        .background { panel(22) }
        .padding(.top, 12)
    }

    private var remoteCamera: some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack {
                style.icon("camera.fill", size: 38)
                VStack(alignment: .leading, spacing: 3) {
                    Text("车外拍照").font(.headline).accessibilityAddTraits(.isHeader)
                    Text("查看已拍摄的车辆照片").font(.caption).foregroundStyle(secondary)
                }
                Spacer()
            }
            HStack {
                Button { Task { await session.capturePhoto() } } label: {
                    Label("拍照", systemImage: "camera.fill")
                        .frame(minHeight: 29)
                }
                .buttonStyle(.borderedProminent)
                .tint(style.brand)
                if !session.photos.isEmpty {
                    Spacer()
                    Button("查看全部") { showingAllPhotos = true }
                        .font(.footnote.weight(.semibold))
                        .frame(minHeight: 44)
                }
            }
            if session.photos.isEmpty {
                Text("暂无车辆照片，车辆需支持远程拍照功能")
                    .font(.caption).foregroundStyle(secondary)
            } else {
                LazyVGrid(columns: [GridItem(.flexible()), GridItem(.flexible())], spacing: 10) {
                    ForEach(session.photos.prefix(4)) { photo in
                        Button { selectedPhoto = photo } label: {
                            VStack(alignment: .leading, spacing: 5) {
                                RemotePhotoImage(photo: photo, contentMode: .fill)
                                    .frame(height: 105).clipped()
                                    .clipShape(RoundedRectangle(cornerRadius: 12))
                                HStack {
                                    Text(photo.direction).font(.caption).fontWeight(.semibold)
                                    Spacer()
                                    Image(systemName: "arrow.up.left.and.arrow.down.right").font(.caption2)
                                }
                                if !photo.createdAt.isEmpty { Text(photo.createdAt).font(.caption2).foregroundStyle(secondary).lineLimit(1) }
                            }
                        }
                        .buttonStyle(.plain)
                    }
                }
            }
        }
        .padding(16)
        .background { panel(22) }
        .padding(.top, 12)
    }

    private var dashcamEntry: some View {
        Button { showingDashcam = true } label: {
            HStack(spacing: 12) {
                style.icon("video", size: 42)
                VStack(alignment: .leading, spacing: 4) {
                    Text("行车记录仪").font(.headline)
                    Text("播放测试 · 尚未接入原厂录像").font(.caption).foregroundStyle(secondary)
                }
                Spacer()
                Image(systemName: "chevron.right").font(.caption.weight(.semibold)).foregroundStyle(secondary)
                    .accessibilityHidden(true)
            }
            .padding(16)
            .background { panel(22) }
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .padding(.top, 12)
    }

    private func updateRecentParking(from tracks: [PhoneTripTrack]) {
        guard let scope = parkingScope else {
            recentParkingLocation = nil
            parkingReadFailed = false
            return
        }
        do {
            recentParkingLocation = try recentParkingStore.update(fromPersisted: tracks, vehicleScope: scope)
            parkingReadFailed = false
        } catch {
            let local = RecentParkingLocation.latest(in: tracks, vehicleScope: scope)
            recentParkingLocation = [local, visibleParkingLocation].compactMap { $0 }
                .max { $0.recordedAt < $1.recordedAt }
            parkingReadFailed = recentParkingLocation == nil
        }
    }

    private func openRecentParkingInAmap() {
        guard let location = visibleParkingLocation, let appURL = location.amapAppURL,
              let webURL = location.amapWebURL else { return }
        UIApplication.shared.open(appURL, options: [:]) { opened in
            guard !opened else { return }
            Task { @MainActor in
                guard visibleParkingLocation == location else { return }
                if !(await UIApplication.shared.open(webURL)) {
                    if showingVehicleDetails { vehicleDetailsMessage = "无法打开高德地图" }
                    else { session.message = "无法打开高德地图" }
                }
            }
        }
    }

    private var footer: some View {
        HStack {
            Text(hasStatus ? status.updatedAt.formatted(.dateTime.hour().minute()) : "--")
            Spacer()
            Button("退出登录", role: .destructive) { session.logout() }.buttonStyle(.plain)
        }
        .font(.caption)
        .foregroundStyle(secondary)
        .padding(.top, 14)
    }

    private func panel(_ radius: CGFloat) -> some View {
        style.panel(radius)
    }

    private func commandSheet(_ item: VehicleCommand) -> some View {
        NavigationStack {
            Form {
                Section { Text("将向车辆发送“\(item.title)”指令。确认后使用 Face ID 或设备密码验证，不再重复输入控车码。") }
                if item.requiresControlPIN && !session.hasControlPIN {
                    Section { Text("请先到「设置 → 控车码」保存控车码。") }.foregroundStyle(.orange)
                }
                Button("刷脸并执行") { command = nil; Task { await session.execute(item) } }
                    .disabled((item.requiresControlPIN && !session.hasControlPIN) || session.busy || session.vehicleActionInProgress)
            }.navigationTitle(item.title).toolbar { Button("取消") { command = nil } }
        }.presentationDetents([.medium])
    }
}

private struct AirConditioningCard: View {
    @EnvironmentObject private var session: AppSession
    @Environment(\.colorScheme) private var colorScheme
    @State private var targetTemperature = 24

    private let minimumTemperature = 16
    private let maximumTemperature = 32
    private var style: DashboardStyle { .init(scheme: colorScheme) }
    private var scope: String? {
        CarStatusSiriCache.scope(account: KeychainStore.get("phone"), carID: KeychainStore.get("carId"))
    }
    private var targetKey: String { "air.targetTemperature.\(scope ?? "default")" }
    private var hasStatus: Bool { session.status.updatedAt != .distantPast }

    var body: some View {
        VStack(alignment: .leading, spacing: 11) {
            HStack(spacing: 8) {
                Image(systemName: "fanblades.fill")
                    .font(.system(size: 21, weight: .semibold))
                    .foregroundStyle(style.accent)
                Text("空调").font(.headline)
                Spacer()
                Text(hasStatus ? (session.status.airConditioningOn ? "已开启" : "已关闭") : "—")
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(hasStatus && session.status.airConditioningOn ? style.accent : .secondary)
            }

            HStack(spacing: 12) {
                VStack(alignment: .leading, spacing: 3) {
                    Text("目标温度").font(.caption).foregroundStyle(.secondary)
                    Text("\(targetTemperature)℃")
                        .font(.system(size: 28, weight: .bold, design: .rounded))
                        .monospacedDigit()
                }
                Spacer(minLength: 8)
                Button { changeTemperature(-1) } label: {
                    Image(systemName: "minus.circle.fill").font(.title2)
                }
                .accessibilityLabel("降低目标温度")
                Button { changeTemperature(1) } label: {
                    Image(systemName: "plus.circle.fill").font(.title2)
                }
                .accessibilityLabel("升高目标温度")
            }
            .foregroundStyle(style.accent)

            HStack(spacing: 8) {
                Button {
                    Task { await session.executeAir(true, targetTemperature: targetTemperature) }
                } label: {
                    Label("开启并设为 \(targetTemperature)℃", systemImage: "fanblades.fill")
                        .frame(maxWidth: .infinity, minHeight: 42)
                }
                .buttonStyle(.borderedProminent)
                Button {
                    Task { await session.executeAir(false) }
                } label: {
                    Label("关闭", systemImage: "power")
                        .frame(minWidth: 72, minHeight: 42)
                }
                .buttonStyle(.bordered)
            }
            .disabled(session.busy || session.vehicleActionInProgress)

            if hasStatus {
                HStack(spacing: 12) {
                    Text("车内 \(session.status.insideTemperature)℃")
                    Text("车辆设定 \(session.status.airTemperature)℃")
                }
                .font(.caption)
                .foregroundStyle(.secondary)
            }
        }
        .padding(14)
        .background { style.panel(18) }
        .task { loadTargetTemperature() }
        .onChange(of: session.loggedIn) { _, _ in loadTargetTemperature() }
        .onChange(of: session.status.carName) { _, _ in loadTargetTemperature() }
    }

    private func loadTargetTemperature() {
        let saved = UserDefaults.standard.integer(forKey: targetKey)
        targetTemperature = (minimumTemperature...maximumTemperature).contains(saved) ? saved : 24
    }

    private func changeTemperature(_ delta: Int) {
        targetTemperature = min(max(targetTemperature + delta, minimumTemperature), maximumTemperature)
        UserDefaults.standard.set(targetTemperature, forKey: targetKey)
    }
}

private struct RemotePhotoImage: View {
    let photo: RemotePhoto
    let contentMode: ContentMode

    var body: some View {
        AsyncImage(url: photo.url) { phase in
            if let image = phase.image {
                image.resizable().aspectRatio(contentMode: contentMode)
            } else if phase.error != nil {
                VStack(spacing: 5) {
                    Image(systemName: "photo.badge.exclamationmark").font(.title)
                    Text("照片加载失败").font(.caption2)
                }
                .frame(maxWidth: .infinity, maxHeight: .infinity)
            } else {
                ProgressView().frame(maxWidth: .infinity, maxHeight: .infinity)
            }
        }
        .background(.black.opacity(0.25))
    }
}

private struct PhotoGalleryView: View {
    let photos: [RemotePhoto]
    @Environment(\.dismiss) private var dismiss
    @State private var selected: RemotePhoto?

    var body: some View {
        NavigationStack {
            ScrollView {
                LazyVGrid(columns: [GridItem(.flexible()), GridItem(.flexible())], spacing: 12) {
                    ForEach(photos) { photo in
                        Button { selected = photo } label: {
                            VStack(alignment: .leading, spacing: 5) {
                                RemotePhotoImage(photo: photo, contentMode: .fill).frame(height: 120).clipped().clipShape(RoundedRectangle(cornerRadius: 12))
                                Text(photo.direction).font(.caption).fontWeight(.semibold)
                                Text(photo.createdAt).font(.caption2).foregroundStyle(.secondary).lineLimit(1)
                            }
                        }.buttonStyle(.plain)
                    }
                }.padding()
            }
            .navigationTitle("全部车外照片")
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("完成") { dismiss() } } }
            .fullScreenCover(item: $selected) { PhotoViewer(photo: $0) }
        }
    }
}

private struct PhotoViewer: View {
    let photo: RemotePhoto
    @Environment(\.dismiss) private var dismiss
    @State private var scale: CGFloat = 1
    @State private var lastScale: CGFloat = 1

    var body: some View {
        ZStack(alignment: .topTrailing) {
            Color.black.ignoresSafeArea()
            RemotePhotoImage(photo: photo, contentMode: .fit)
                .scaleEffect(scale)
                .gesture(MagnificationGesture().onChanged { scale = min(max(lastScale * $0, 1), 5) }.onEnded { _ in lastScale = scale })
                .onTapGesture(count: 2) { withAnimation { scale = scale > 1 ? 1 : 2; lastScale = scale } }
                .frame(maxWidth: .infinity, maxHeight: .infinity)
            Button { dismiss() } label: {
                Image(systemName: "xmark.circle.fill").font(.system(size: 32)).symbolRenderingMode(.palette).foregroundStyle(.white, .black.opacity(0.65))
            }
            .padding(20)
        }
    }
}

private struct InlineControlPINSettings: View {
    @EnvironmentObject private var session: AppSession
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @Environment(\.scenePhase) private var scenePhase
    @FocusState private var editingPIN: Bool
    @State private var pin = ""
    @State private var hasPIN = false
    @State private var didSave = false
    @State private var error: String?

    var body: some View {
        let layout = dynamicTypeSize.isAccessibilitySize
            ? AnyLayout(VStackLayout(alignment: .leading, spacing: 8))
            : AnyLayout(HStackLayout(spacing: 10))
        return VStack(alignment: .leading, spacing: 7) {
            Label(hasPIN ? "已设置" : "未设置", systemImage: "faceid")
                .font(.footnote)
                .foregroundStyle(.secondary)
            layout {
                SecureField(hasPIN ? "输入新的控车码" : "请输入控车码", text: $pin)
                    .keyboardType(.numberPad)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled(true)
                    .focused($editingPIN)
                    .privacySensitive()
                    .accessibilityLabel("控车码")
                    .padding(.horizontal, 10)
                    .frame(maxWidth: .infinity, minHeight: 44)
                    .background(.primary.opacity(0.06), in: RoundedRectangle(cornerRadius: 10))
                Button("保存", action: save)
                    .font(.subheadline.weight(.semibold))
                    .frame(minWidth: 44, minHeight: 44)
                    .disabled(pin.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                    .accessibilityHint("将控车码存入本机钥匙串")
            }
            if let error {
                Text(error).font(.footnote).foregroundStyle(.red)
            } else if didSave {
                Text("已保存到本机钥匙串").font(.footnote).foregroundStyle(.secondary)
            }
        }
        .onAppear { hasPIN = session.hasControlPIN }
        .onChange(of: pin) { _, _ in error = nil }
        .onChange(of: editingPIN) { _, editing in
            if editing { didSave = false }
        }
        .onChange(of: scenePhase) { _, phase in
            if phase == .background { clearDraft() }
        }
        .onDisappear { clearDraft() }
    }

    private func save() {
        do {
            try session.saveControlPIN(pin)
            clearDraft()
            hasPIN = session.hasControlPIN
            didSave = true
        } catch {
            didSave = false
            self.error = error.localizedDescription
        }
    }

    private func clearDraft() {
        pin = ""
        editingPIN = false
        error = nil
        didSave = false
    }
}

private func formattedPhoneSpeed(_ speed: Double) -> String {
    if speed > 0 && speed < 1 { return "<1" }
    return speed.formatted(.number.precision(.fractionLength(0)))
}

/// Observe incoming fixes locally, without rebuilding the whole dashboard.
private struct PhoneSpeedDashboardTile<Content: View>: View {
    @EnvironmentObject private var speedometer: PhoneSpeedometer
    @Environment(\.scenePhase) private var scenePhase
    @State private var clock = Date()
    @ViewBuilder var content: (String) -> Content

    var body: some View {
        let reading = speedometer.reading
        let now = max(clock, Date())
        let valid = reading.flatMap { sample in
            scenePhase == .active && sample.isFresh(at: now) &&
            sample.speedKmh.isFinite && sample.speedKmh >= 0 ? sample : nil
        }
        content(valid.map { "\(formattedPhoneSpeed($0.speedKmh)) km/h" } ?? "—")
            .task(id: reading?.expiresAt) {
                guard let deadline = reading?.expiresAt else { return }
                let delay = deadline.timeIntervalSinceNow
                if delay > 0 {
                    do { try await Task.sleep(for: .seconds(delay)) }
                    catch { return }
                }
                clock = Date()
            }
    }
}

/// App-only instrument. ActivityKit receives occasional measured snapshots,
/// never the frames of this local illustration.
struct LiveVehicleDrivingPage: View {
    @EnvironmentObject private var speedometer: PhoneSpeedometer
    @Environment(\.dismiss) private var dismiss
    @Environment(\.scenePhase) private var scenePhase
    @Environment(\.accessibilityReduceMotion) private var reducedMotion
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @ObservedObject private var activity = DrivingLiveActivityController.shared
    @State private var clock = Date()
    @State private var demoStartedAt: Date?
    @State private var demoSettled = false
    @State private var performingAction = false
    @State private var actionMessage: String?
    var demonstrationOnly = false
    var onExit: (() -> Void)?

    init(demonstrationOnly: Bool = false, onExit: (() -> Void)? = nil) {
        self.demonstrationOnly = demonstrationOnly
        self.onExit = onExit
    }

    var body: some View {
        GeometryReader { proxy in
            let sideBySide = proxy.size.width > 500 && !dynamicTypeSize.isAccessibilitySize
            SwiftUI.ScrollView {
                VStack(spacing: 12) {
                    header
                    TimelineView(.animation(minimumInterval: reducedMotion ? 0.5 : 0.10,
                                            paused: scenePhase != .active || demoStartedAt == nil || demoSettled)) { context in
                        let sample = readout(at: context.date)
                        if sideBySide {
                            HStack(spacing: 20) {
                                speedDisplay(sample, size: min(96, proxy.size.width * 0.135))
                                    .frame(width: proxy.size.width * 0.25, alignment: .leading)
                                road(sample, height: max(145, min(320, proxy.size.height - 160)))
                            }
                        } else {
                            VStack(alignment: .leading, spacing: 12) {
                                speedDisplay(sample, size: 75)
                                road(sample, height: 220)
                            }
                        }
                    }
                    controls
                }
                .frame(minHeight: max(0, proxy.size.height - 16))
                .padding(.horizontal, 16)
                .padding(.vertical, 8)
                .frame(maxWidth: 1050)
                .frame(maxWidth: .infinity)
            }
            .scrollBounceBehavior(.basedOnSize)
            .scrollIndicators(.hidden)
        }
        .background(Color(red: 0.06, green: 0.09, blue: 0.15).ignoresSafeArea())
        .foregroundStyle(.white)
        .background { DrivingInstrumentOrientation() }
        .interactiveDismissDisabled()
        .task(id: speedometer.reading) {
            clock = Date()
            guard let reading = speedometer.reading else { return }
            for deadline in [reading.hintExpiresAt, reading.expiresAt].sorted() {
                let seconds = deadline.timeIntervalSinceNow
                guard seconds > 0 else { continue }
                do { try await Task.sleep(for: .seconds(seconds)) }
                catch { return }
                clock = Date()
            }
        }
        .onChange(of: activity.isDemo, initial: true) { _, isDemo in
            if demonstrationOnly && isDemo && demoStartedAt == nil { demoStartedAt = Date() }
        }
        .onChange(of: activity.isRunning) { _, running in
            if !running {
                actionMessage = nil
            }
        }
        .task(id: demoStartedAt) {
            demoSettled = false
            guard let start = demoStartedAt else { return }
            let end = TripIslandPreviewSequence.steps.last?.offset ?? 0
            let remaining = end - Date().timeIntervalSince(start)
            if remaining > 0 {
                do { try await Task.sleep(for: .seconds(remaining)) }
                catch { return }
            }
            demoSettled = true
        }
    }

    private var header: some View {
        HStack {
            VStack(alignment: .leading, spacing: 2) {
                Text("1027EADO").font(.caption.weight(.semibold)).tracking(1)
                    .foregroundStyle(.white.opacity(0.66))
                Text("驾驶仪表").font(.headline).accessibilityAddTraits(.isHeader)
            }
            Spacer(minLength: 12)
            Button {
                if let onExit { onExit() } else { dismiss() }
            } label: {
                Label("退出仪表", systemImage: "xmark")
                    .font(.subheadline.weight(.semibold))
                    .padding(.horizontal, 8)
                    .frame(minHeight: 44)
            }
            .buttonStyle(.bordered)
            .disabled(performingAction)
        }
    }

    private var controls: some View {
        VStack(alignment: .leading, spacing: 4) {
            if demonstrationOnly {
                demoButton
                if let note = actionMessage ?? activity.message {
                    Text(note).font(.caption).foregroundStyle(.white.opacity(0.76))
                }
            } else {
                Text("速度仅供参考 · 不唤醒车辆")
                    .font(.caption).foregroundStyle(.white.opacity(0.62))
            }
        }
        .tint(Color(red: 0.57, green: 0.86, blue: 1))
        .disabled(performingAction)
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    private var demoButton: some View {
        Button {
            let alreadyDemoing = demoStartedAt != nil
            perform {
                if alreadyDemoing {
                    demoStartedAt = nil
                    if activity.isDemo { await activity.stop() }
                } else {
                    demoStartedAt = Date()
                    // The local scene still works with Live Activities disabled.
                    await activity.startDemo()
                    if activity.isDemo {
                        actionMessage = "演示中，可锁屏查看实时活动。"
                    }
                }
            }
        } label: {
            Label(demoStartedAt != nil ? "结束演示" : "演示起步到停车",
                  systemImage: demoStartedAt != nil ? "stop.circle" : "play.circle")
                .font(.subheadline.weight(.semibold))
                .frame(minHeight: 36)
        }
        .buttonStyle(.bordered)
        .disabled(activity.isRunning && !activity.isDemo)
    }

    private func perform(_ action: @escaping @MainActor () async -> Void) {
        guard !performingAction else { return }
        performingAction = true
        actionMessage = nil
        Task { @MainActor in
            await action()
            performingAction = false
        }
    }

    private func speedDisplay(_ sample: InstrumentReading, size: CGFloat) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            Text(sample.isDemo ? "模拟速度" : "手机 GPS")
                .font(.subheadline.weight(.semibold)).foregroundStyle(.white.opacity(0.74))
            if dynamicTypeSize.isAccessibilitySize {
                Text(sample.speed.map(formattedPhoneSpeed) ?? "—")
                    .font(.system(.largeTitle, design: .rounded, weight: .semibold).monospacedDigit())
            } else {
                Text(sample.speed.map(formattedPhoneSpeed) ?? "—")
                    .font(.system(size: size, weight: .semibold, design: .rounded).monospacedDigit())
                    .lineLimit(1).minimumScaleFactor(0.50)
            }
            Text("km/h").font(.subheadline.weight(.medium)).foregroundStyle(.white.opacity(0.74))
            Text(sample.status).font(.subheadline.weight(.semibold))
                .foregroundStyle(sample.lighting == .braking ? Color(red: 1, green: 0.62, blue: 0.62)
                                 : Color(red: 0.63, green: 0.89, blue: 1))
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(sample.isDemo ? "模拟速度" : "手机测速")
        .accessibilityValue(sample.speed.map { "\(formattedPhoneSpeed($0)) 公里每小时，\(sample.status)" } ?? sample.status)
    }

    private func road(_ sample: InstrumentReading, height: CGFloat) -> some View {
        DrivingIllustration(speedKmh: sample.speed ?? 0, lighting: sample.lighting,
                            running: scenePhase == .active && sample.speed != nil,
                            reducedMotion: reducedMotion)
            .accessibilityHidden(true)
        .frame(height: height)
        .clipShape(.rect(cornerRadius: 19))
    }

    private func readout(at date: Date) -> InstrumentReading {
        if let demoStartedAt {
            let elapsed = max(0, max(date, Date()).timeIntervalSince(demoStartedAt))
            let demo = DrivingInstrumentDemoSample(elapsed: elapsed)
            return .init(speed: demo.speedKmh, lighting: demo.lighting, status: demo.status, isDemo: true)
        }

        let now = max(clock, date, Date())
        guard !demonstrationOnly, scenePhase == .active, let reading = speedometer.reading,
              reading.isFresh(at: now), reading.speedKmh.isFinite, reading.speedKmh >= 0 else {
            return .init(speed: nil, lighting: nil,
                         status: demonstrationOnly ? "等待演示" : (speedometer.message ?? "等待有效定位"),
                         isDemo: demonstrationOnly)
        }
        let lighting = now < reading.hintExpiresAt ? reading.lightHint : nil
        let status = reading.speedKmh == 0 ? "手机测得静止" :
            (lighting == .braking ? "减速" : (lighting == .accelerating ? "加速" : "行驶中"))
        return .init(speed: reading.speedKmh, lighting: lighting, status: status, isDemo: false)
    }

    private struct InstrumentReading {
        let speed: Double?
        let lighting: TripIslandAttributes.ContentState.Lighting?
        let status: String
        let isDemo: Bool
    }
}

private struct DrivingInstrumentDemoSample {
    let speedKmh: Double
    let lighting: TripIslandAttributes.ContentState.Lighting?
    let status: String

    init(elapsed: TimeInterval) {
        // Same phase boundaries as the lock-screen demo. Use sampled
        // interpolation only on the in-app renderer, never on ActivityKit.
        let steps = TripIslandPreviewSequence.steps
        let t = max(0, elapsed)
        if t >= (steps.last?.offset ?? 0) {
            speedKmh = 0
            lighting = nil
            status = "已停稳"
            return
        }
        let index = steps.lastIndex { $0.offset <= t } ?? 0
        let left = steps[index]
        let right = steps[index + 1]
        let p = (t - left.offset) / (right.offset - left.offset)
        let eased = p * p * (3 - 2 * p)
        speedKmh = Double(left.speedKmh) + Double(right.speedKmh - left.speedKmh) * eased
        let delta = right.speedKmh - left.speedKmh
        lighting = delta < 0 ? .braking : (delta > 0 ? .accelerating : nil)
        status = delta < 0 ? "刹车减速" : (delta > 0 ? "加速起步" : "匀速行驶")
    }
}

/// Attach to the instrument's own window instead of picking an unrelated
/// scene. If iOS denies a rotation, the same page also fits portrait.
private struct DrivingInstrumentOrientation: UIViewControllerRepresentable {
    func makeUIViewController(context: Context) -> Controller { Controller() }
    func updateUIViewController(_ uiViewController: Controller, context: Context) {}

    final class Controller: UIViewController {
        private weak var landscapeWindow: UIWindow?
        override func viewDidAppear(_ animated: Bool) {
            super.viewDidAppear(animated)
            guard let window = view.window, traitCollection.userInterfaceIdiom == .phone else { return }
            landscapeWindow = window
            DrivingWindowOrientation.setLandscape(true, in: window)
        }

        override func viewDidDisappear(_ animated: Bool) {
            super.viewDidDisappear(animated)
            if let landscapeWindow {
                DrivingWindowOrientation.setLandscape(false, in: landscapeWindow)
                self.landscapeWindow = nil
            }
        }
    }
}

private struct DrivingIconPreviewControls: View {
    @ObservedObject private var activity = DrivingLiveActivityController.shared
    @AppStorage(DrivingSimulationPreference.enabledKey) private var simulationEnabled = false
    @AppStorage(DrivingLiveActivityController.automaticIgnitionEnabledKey) private var ignitionActivityEnabled = true
    @State private var choosingPhase = false
    var fromSettings = false

    var body: some View {
        Menu {
            ForEach(DrivingWidgetDemoSession.HeldPhase.allCases) { phase in
                Button(phase.title) {
                    choosingPhase = true
                    Task { @MainActor in
                        defer { choosingPhase = false }
                        if fromSettings {
                            guard simulationEnabled else { return }
                            if !ignitionActivityEnabled || (activity.isRunning && !activity.isDemo) {
                                TripIslandPreviewRunner.shared.holdWidgetPhase(phase)
                                return
                            }
                        }
                        await activity.startIconDemo(phase)
                    }
                }
            }
        } label: {
            Label("逐项演示图标", systemImage: "square.grid.2x2")
        }
        .disabled(choosingPhase || (!fromSettings && activity.isRunning && !activity.isDemo))
    }
}

private struct DrivingWidgetHeldPreviewControls: View {
    @ObservedObject private var runner = TripIslandPreviewRunner.shared

    var body: some View {
        VStack(alignment: .leading, spacing: 7) {
            Menu {
                ForEach(DrivingWidgetDemoSession.HeldPhase.allCases) { phase in
                    Button(phase.title) { runner.holdWidgetPhase(phase) }
                }
            } label: {
                Label("桌面定格演示", systemImage: "rectangle.inset.filled")
            }
            if let phase = runner.heldPhase {
                Text("已选「\(phase.title)」，返回桌面查看。定格最多保留 5 分钟。")
                    .font(.footnote)
                    .foregroundStyle(.secondary)
                Button("结束桌面定格") { runner.stopHeldWidgetPhase() }
                    .font(.footnote.weight(.semibold))
            }
        }
    }
}

/// Diagnostic launch: absolutely no session, vehicle API, or GPS starts here.
struct DrivingLiveActivityPreviewPage: View {
    @Environment(\.scenePhase) private var scenePhase
    @ObservedObject private var activity = DrivingLiveActivityController.shared
    @State private var hasRequested = false
    let leave: () -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: 16) {
            Label("锁屏实时活动演示", systemImage: "lock.display").font(.title3.bold())
            Text(activity.message ?? "正在开启模拟卡片…")
                .font(.subheadline)
                .foregroundStyle(.secondary)
            Button(activity.isRunning ? "结束演示" : "再演示一次") {
                Task {
                    if activity.isRunning { await activity.stop() } else { await activity.startDemo() }
                }
            }
            .buttonStyle(.borderedProminent)
            DrivingIconPreviewControls()
            DrivingWidgetHeldPreviewControls()
            Button("返回 1027EADO") {
                Task {
                    await activity.stop()
                    leave()
                }
            }
            .buttonStyle(.bordered)
        }
        .padding(24)
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .center)
        .onChange(of: scenePhase, initial: true) { _, phase in
            if phase == .active { startOnce() }
        }
        .onReceive(NotificationCenter.default.publisher(for: UIApplication.didBecomeActiveNotification)) { _ in
            startOnce()
        }
    }

    private func startOnce() {
        guard !hasRequested, UIApplication.shared.applicationState == .active else { return }
        hasRequested = true
        Task {
            await activity.cleanupOrphans()
            #if DEBUG
            if ProcessInfo.processInfo.arguments.contains("--hold-all-braking") {
                await activity.startIconDemo(.braking)
                return
            }
            #endif
            await activity.startDemo()
            #if DEBUG
            if ProcessInfo.processInfo.arguments.contains("--hold-desktop-braking") {
                TripIslandPreviewRunner.shared.holdWidgetPhase(.braking)
            }
            #endif
        }
    }
}

private struct SettingsPage: View {
    private enum Destination: String, Identifiable {
        case appearance, battery, maintenance, operationRecords, diagnostics
        var id: String { rawValue }
    }

    @EnvironmentObject private var session: AppSession
    @Environment(\.colorScheme) private var colorScheme
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @Binding var vehicleBackdropImage: UIImage?
    @Binding var vehicleBackdropChoice: VehicleBackdropChoice
    @AppStorage("appearance.vehicleBody") private var vehicleBody = "standard"
    @Binding var vehiclePaint: String
    @Binding var appearanceMode: AppDisplayMode
    @State private var destination: Destination?
    @State private var confirmingLogout = false
    @State private var expandedHelp: String?
    @AppStorage("monitor.lowVoltageEnabled") private var lowVoltageEnabled = true
    @AppStorage("monitor.lowVoltageThreshold") private var lowVoltageThreshold = 12.2
    @AppStorage(EngineReceiptPolicy.preference) private var extendedEngineScope = ""
    @AppStorage(AppSession.hourlyVehicleWakeEnabledKey) private var hourlyVehicleWakeEnabled = false
    @AppStorage(DrivingLiveActivityController.automaticIgnitionEnabledKey) private var ignitionActivityEnabled = true
    @AppStorage(DrivingSimulationPreference.enabledKey) private var simulationEnabled = false
    @ObservedObject private var tripIslandPreview = TripIslandPreviewRunner.shared
    @ObservedObject private var liveActivity = DrivingLiveActivityController.shared
    private var style: DashboardStyle { .init(scheme: appearanceMode.preferredScheme ?? colorScheme) }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 10) {
                DashboardSectionTitle(title: "设置", icon: "gearshape", style: style)

                settingsCard("显示与体验") {
                    AppDisplayModeChoices(selection: $appearanceMode)
                    Divider()
                    settingsLink("背景与车模", symbol: "paintpalette", destination: .appearance)
                    Divider()
                    DisclosureGroup("桌面小组件用法") {
                        Text("长按主屏幕，选择「添加小组件」，搜索 1027EADO，再选择「车辆动态」。")
                            .font(.footnote)
                            .foregroundStyle(.secondary)
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .padding(.vertical, 6)
                    }
                    .font(.subheadline)
                    .frame(minHeight: 44)
                }

                settingsCard("锁屏实时活动") {
                    settingsToggle("检测到点火时自动开启", icon: "lock.display", isOn: $ignitionActivityEnabled,
                                   help: "App 在前台收到有效点火车况时开启，锁屏后继续手机 GPS 测速，活动结束后停止后台测速。不额外查询车辆；未打开 App 时不会立即启动。")
                }

                settingsCard("车辆与安全") {
                    if let scope = session.drivingActivityScope {
                        settingsToggle("21 款逸动 PLUS 启动回执兼容", icon: "clock.badge.checkmark",
                                       isOn: Binding(get: { extendedEngineScope == scope },
                                                     set: { extendedEngineScope = $0 ? scope : "" }),
                                       help: "仅对当前账号的这辆车生效。启动任务仍在处理时，最多等 90 秒并核对操作记录。只发一次启动指令。")
                        Divider()
                    }
                    settingsToggle("每小时唤醒刷新车况", icon: "clock.arrow.circlepath", isOn: $hourlyVehicleWakeEnabled,
                                   help: hourlyWakeDescription)
                    if hourlyVehicleWakeEnabled && session.hourlyVehicleWakeIsPausedForLowVoltage {
                        Label("电压低，已暂停定时刷新", systemImage: "pause.circle")
                            .font(.footnote).foregroundStyle(.secondary)
                    }
                    Divider()
                    settingsLink("电瓶保护", symbol: "battery.75percent",
                                 value: lowVoltageEnabled ? thresholdText + " 提醒" : "提醒关闭", destination: .battery)
                    Divider()
                    settingsLink("保养提醒", symbol: "wrench.and.screwdriver", destination: .maintenance)
                }

                settingsCard("控车码") {
                    InlineControlPINSettings()
                }

                settingsCard("操作与反馈") {
                    settingsLink("操作记录", symbol: "list.bullet.rectangle",
                                 value: session.operationRecords.isEmpty ? "最近 20 条" : "\(session.operationRecords.count) / 20 条",
                                 destination: .operationRecords)
                    Divider()
                    settingsLink("诊断日志", symbol: "doc.text.magnifyingglass", value: "查看与导出", destination: .diagnostics)
                }

                simulationSettings

                settingsCard("账户") {
                    Button(role: .destructive) { confirmingLogout = true } label: {
                        Label("退出登录", systemImage: "rectangle.portrait.and.arrow.right")
                            .font(.subheadline.weight(.semibold))
                            .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                            .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .foregroundStyle(.red)
                    .confirmationDialog("退出登录？", isPresented: $confirmingLogout, titleVisibility: .visible) {
                        Button("退出登录", role: .destructive) { session.logout() }
                        Button("取消", role: .cancel) { }
                    } message: { Text("再次查看车辆或控车时，需要重新登录。") }
                }

                Text(versionText)
                    .font(.caption.monospacedDigit()).foregroundStyle(.secondary)
                    .frame(maxWidth: .infinity)
            }
            .pageLayout()
        }
        .background { style.backdrop }
        .sheet(item: $destination) { target in
            switch target {
            case .appearance:
                appearanceDetails
            case .battery:
                batteryDetails
            case .maintenance:
                MaintenanceReminderView(
                    odometer: session.status.odometer > 0 ? session.status.odometer : nil,
                    vehicleScope: PhoneTrackVehicleScope.current()
                )
            case .operationRecords:
                operationRecordsDetails
            case .diagnostics:
                DiagnosticsView()
            }
        }
    }

    private var thresholdText: String { String(format: "%.1f V", lowVoltageThreshold) }

    private var hourlyWakeDescription: String {
        guard hourlyVehicleWakeEnabled else { return "默认关闭。开启后会定时读取实时车况，可能唤醒车辆并增加电瓶耗电。" }
        if session.hourlyVehicleWakeIsPausedForLowVoltage {
            return "已暂停：上次上报的电压低于 \(thresholdText)。需要时仍可手动刷新。"
        }
        if UIApplication.shared.backgroundRefreshStatus != .available {
            return "iOS 后台 App 刷新不可用。仅在前台每小时最多自动刷新一次，电压偏低时暂停。"
        }
        return "每小时最多自动请求一次实时车况。锁屏后由 iOS 安排，电压偏低时暂停。"
    }

    private var appearanceDetails: some View {
        settingsDetail("背景与车模") {
            settingsCard("背景图片") {
                VehicleBackdropControls(image: $vehicleBackdropImage, choice: $vehicleBackdropChoice)
            }
            settingsCard("车模") {
                Picker("车身样式", selection: $vehicleBody) {
                    Text("经典轿车").tag("standard")
                    Text("运动轿跑").tag("sport")
                    Text("都市 SUV").tag("suv")
                    Text("旅行车").tag("estate")
                }
                .pickerStyle(.menu)
                Text("仅更换展示外观，绑定车辆和车况数据保持不变。")
                    .font(.footnote).foregroundStyle(.secondary)
            }
            settingsCard("车模颜色") { paintPicker }
        }
    }

    private var batteryDetails: some View {
        settingsDetail("电瓶保护") {
            settingsCard("电压监测") {
                settingsToggle("低电压提醒", icon: "battery.75percent", isOn: $lowVoltageEnabled,
                               help: "只使用已上报的电压判断，不主动查询车辆。")
            }
            if lowVoltageEnabled || hourlyVehicleWakeEnabled {
                settingsCard("低电压阈值") {
                    HStack {
                        Text(thresholdText).font(.title2.weight(.semibold).monospacedDigit())
                        Spacer(minLength: 8)
                        settingsHelpButton(for: "低电压阈值")
                    }
                    Slider(value: $lowVoltageThreshold, in: 11.8...12.6, step: 0.1)
                        .accessibilityLabel("低电压阈值")
                        .accessibilityValue(String(format: "%.1f 伏", lowVoltageThreshold))
                    settingsHelpText("阈值修改即时保存。上报电压低于该值时，定时刷新会暂停。", for: "低电压阈值")
                }
            }
        }
    }

    private var operationRecordsDetails: some View {
        settingsDetail("操作记录") {
            settingsCard("最近 20 条") {
                HStack {
                    Text("车况查询与远程控车")
                        .font(.subheadline.weight(.medium))
                    Spacer(minLength: 8)
                    Button("刷新") { Task { await session.refreshOperationRecords() } }
                        .font(.subheadline.weight(.semibold))
                        .disabled(session.operationRecordsLoading)
                }

                if session.operationRecordsLoading && session.operationRecords.isEmpty {
                    ProgressView("正在读取操作记录…")
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .padding(.vertical, 12)
                } else if let error = session.operationRecordsError {
                    Label(error, systemImage: "exclamationmark.triangle")
                        .font(.footnote)
                        .foregroundStyle(.orange)
                        .padding(.vertical, 8)
                } else if session.operationRecords.isEmpty {
                    Text("暂无操作记录")
                        .font(.footnote)
                        .foregroundStyle(.secondary)
                        .padding(.vertical, 8)
                } else {
                    ForEach(Array(session.operationRecords.enumerated()), id: \.element.id) { index, record in
                        if index > 0 { Divider() }
                        operationRecordRow(record)
                    }
                }
            }
        }
        .task { await session.refreshOperationRecords() }
    }

    private func operationRecordRow(_ record: VehicleOperationRecord) -> some View {
        HStack(alignment: .top, spacing: 10) {
            style.icon(record.symbol, size: 28)
            VStack(alignment: .leading, spacing: 3) {
                Text(record.title)
                    .font(.subheadline.weight(.semibold))
                Text(record.occurredAt)
                    .font(.caption.monospacedDigit())
                    .foregroundStyle(.secondary)
                if let detail = record.detail, !detail.isEmpty {
                    Text(detail)
                        .font(.caption)
                        .foregroundStyle(.secondary)
                        .lineLimit(2)
                }
            }
            Spacer(minLength: 8)
            Text(record.status)
                .font(.caption.weight(.semibold))
                .foregroundStyle(record.isSuccess ? Color.green : (["超时", "失败", "离线"].contains(record.status) ? Color.orange : Color.secondary))
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(.vertical, 8)
    }

    private var simulationSettings: some View {
        settingsCard("模拟演示") {
            settingsToggle("启用模拟演示", icon: "play.circle", isOn: $simulationEnabled,
                           help: "模拟不读取或唤醒车辆。关闭开关会结束正在运行的模拟。")
            if simulationEnabled {
                Divider()
                let isPreviewing = liveActivity.isDemo || tripIslandPreview.isRunning || tripIslandPreview.heldPhase != nil
                settingsAction(isPreviewing ? "结束模拟" : "开始模拟",
                               icon: isPreviewing ? "stop.circle" : "play.circle") {
                    Task { @MainActor in
                        guard simulationEnabled else { return }
                        if isPreviewing {
                            await TripIslandPreviewRunner.stopAllPreviews()
                        } else if ignitionActivityEnabled && !liveActivity.isRunning {
                            await liveActivity.startDemo()
                        } else {
                            tripIslandPreview.start()
                        }
                    }
                }
                DrivingIconPreviewControls(fromSettings: true)
                    .padding(.bottom, 4)
                if let message = liveActivity.isDemo ? liveActivity.message : tripIslandPreview.message {
                    Text(message).font(.footnote).foregroundStyle(.secondary)
                }
            }
        }
    }

    private func settingsToggle(_ title: String, icon: String, isOn: Binding<Bool>, help: String) -> some View {
        VStack(alignment: .leading, spacing: 4) {
            HStack(spacing: 4) {
                Toggle(isOn: isOn) {
                    Label {
                        Text(title).font(.subheadline.weight(.medium))
                    } icon: {
                        style.icon(icon, size: 29)
                    }
                }
                settingsHelpButton(for: title)
            }
            .frame(minHeight: 44)
            settingsHelpText(help, for: title)
        }
    }

    private func settingsHelpButton(for title: String) -> some View {
        let isExpanded = expandedHelp == title
        return Button {
            expandedHelp = isExpanded ? nil : title
        } label: {
            Image(systemName: isExpanded ? "info.circle.fill" : "info.circle")
                .font(.subheadline.weight(.semibold))
                .foregroundStyle(isExpanded ? style.accent : Color.secondary)
                .frame(width: 44, height: 44)
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel("\(title)的说明")
        .accessibilityValue(isExpanded ? "已展开" : "已收起")
    }

    @ViewBuilder private func settingsHelpText(_ text: String, for title: String) -> some View {
        if expandedHelp == title {
            Text(text)
                .font(.footnote)
                .foregroundStyle(.secondary)
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(.bottom, 6)
        }
    }

    private func settingsAction(_ title: String, icon: String, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Label(title, systemImage: icon)
                .font(.subheadline.weight(.semibold))
                .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .foregroundStyle(style.accent)
    }

    private func settingsDetail<Content: View>(_ title: String, @ViewBuilder content: () -> Content) -> some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 10) { content() }
                    .pageLayout()
            }
            .background { style.backdrop }
            .navigationTitle(title)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("完成") { destination = nil }
                }
            }
        }
    }

    private func settingsLink(_ title: String, symbol: String, value: String? = nil,
                              destination target: Destination) -> some View {
        Button { destination = target } label: {
            HStack(spacing: 9) {
                style.icon(symbol, size: 29)
                if dynamicTypeSize.isAccessibilitySize {
                    VStack(alignment: .leading, spacing: 3) {
                        Text(title).font(.subheadline.weight(.medium)).foregroundStyle(.primary)
                        if let value { Text(value).font(.caption).foregroundStyle(.secondary) }
                    }
                    Spacer(minLength: 0)
                } else {
                    Text(title).font(.subheadline.weight(.medium)).foregroundStyle(.primary)
                        .layoutPriority(1)
                    Spacer(minLength: 4)
                    if let value {
                        Text(value).font(.caption).foregroundStyle(.secondary)
                            .multilineTextAlignment(.trailing)
                            .lineLimit(2)
                    }
                }
                Image(systemName: "chevron.right")
                    .font(.caption2.weight(.semibold)).foregroundStyle(.secondary)
                    .accessibilityHidden(true)
            }
            .frame(minHeight: 44)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityElement(children: .combine)
    }

    private var paintPicker: some View {
        VStack(alignment: .leading, spacing: 8) {
            ColorPicker(selection: Binding(
                get: { VehiclePaintPreference.color(for: vehiclePaint) },
                set: { if let value = VehiclePaintPreference.hex(for: $0) { vehiclePaint = value } }
            ), supportsOpacity: false) {
                Label("车模车漆", systemImage: "paintpalette").font(.subheadline.weight(.semibold))
            }
            .accessibilityHint("只更改车模的车漆颜色")
            if VehiclePaintPreference.validated(vehiclePaint) == VehiclePaintPreference.defaultHex {
                Text("当前使用安第斯灰").font(.footnote).foregroundStyle(.secondary)
            } else {
                Button("恢复安第斯灰", systemImage: "arrow.uturn.backward") {
                    vehiclePaint = VehiclePaintPreference.defaultHex
                }
                .buttonStyle(.bordered)
            }
        }
    }

    private var versionText: String {
        let version = Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? ""
        let build = Bundle.main.object(forInfoDictionaryKey: "CFBundleVersion") as? String
        return "1027EADO \(version)" + (build.map { " (\($0))" } ?? "")
    }

    private func settingsCard<Content: View>(
        _ title: String, @ViewBuilder content: () -> Content
    ) -> some View {
        VStack(alignment: .leading, spacing: 4) {
            Text(title).font(.headline).accessibilityAddTraits(.isHeader)
            content()
        }
        .padding(.horizontal, 14)
        .padding(.vertical, 10)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background { style.panel() }
    }
}

private struct VehicleBackdropControls: View {
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @Binding var image: UIImage?
    @Binding var choice: VehicleBackdropChoice
    @State private var selection: PhotosPickerItem?
    @State private var isLoading = false
    @State private var problem: String?
    @State private var confirmingRemoval = false

    private var activeChoice: VehicleBackdropChoice { choice.resolved(hasPhoto: image != nil) }

    private var activePreview: Image {
        if activeChoice == .photo, let image { return Image(uiImage: image) }
        return Image(activeChoice.previewAsset)
    }

    private var presetColumns: [GridItem] {
        let count = dynamicTypeSize.isAccessibilitySize ? 1 : 2
        return Array(repeating: GridItem(.flexible(), spacing: 10), count: count)
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            VStack(alignment: .leading, spacing: 7) {
                preview(activePreview)
                    .frame(height: 94)
                    .clipShape(RoundedRectangle(cornerRadius: 12))
                Text("当前：\(activeChoice.title)")
                    .font(.footnote.weight(.semibold)).foregroundStyle(.secondary)
            }
            ViewThatFits(in: .horizontal) {
                HStack(spacing: 8) { actions }
                VStack(alignment: .leading, spacing: 8) { actions }
            }
            .disabled(isLoading)

            if isLoading {
                ProgressView("正在处理图片…").font(.footnote)
            }
            if let problem {
                Label(problem, systemImage: "exclamationmark.circle")
                    .font(.footnote).foregroundStyle(.red)
            }

            Divider()
            Text("内置背景").font(.subheadline.weight(.semibold))
                .accessibilityAddTraits(.isHeader)
            LazyVGrid(columns: presetColumns, spacing: 10) {
                ForEach(VehicleBackdropChoice.presets) { preset in
                    presetTile(preset)
                }
            }
            .disabled(isLoading)
        }
        .confirmationDialog("移除已存的自定义背景？", isPresented: $confirmingRemoval, titleVisibility: .visible) {
            Button("移除", role: .destructive) { removeCustomPhoto() }
            Button("取消", role: .cancel) {}
        } message: {
            Text("只移除 App 保存的背景，不会删除相册中的原图。")
        }
        .task(id: selection) {
            guard let selection else { return }
            await applyPhoto(selection)
        }
    }

    private func preview(_ image: Image) -> some View {
        GeometryReader { geometry in
            image.resizable().scaledToFill()
                .frame(width: geometry.size.width, height: geometry.size.height)
                .clipped()
        }
        .accessibilityHidden(true)
    }

    private func presetTile(_ preset: VehicleBackdropChoice) -> some View {
        let isSelected = activeChoice == preset
        let shape = RoundedRectangle(cornerRadius: 12)
        return Button {
            choice = preset
            problem = nil
        } label: {
            VStack(alignment: .leading, spacing: 0) {
                preview(Image(preset.previewAsset))
                    .aspectRatio(1.43, contentMode: .fit)
                    .overlay(alignment: .topTrailing) {
                        if isSelected {
                            Image(systemName: "checkmark.circle.fill")
                                .symbolRenderingMode(.palette)
                                .foregroundStyle(.white, Color.accentColor)
                                .font(.title3)
                                .padding(7)
                                .accessibilityHidden(true)
                        }
                    }
                Text(preset.title)
                    .font(.caption.weight(isSelected ? .semibold : .medium))
                    .foregroundStyle(isSelected ? Color.accentColor : Color.primary)
                    .padding(.horizontal, 9)
                    .padding(.vertical, 7)
                    .frame(maxWidth: .infinity, alignment: .leading)
            }
            .background(isSelected ? Color.accentColor.opacity(0.09) : Color.primary.opacity(0.045))
            .clipShape(shape)
            .overlay {
                shape.strokeBorder(isSelected ? Color.accentColor : Color.primary.opacity(0.10),
                                   lineWidth: isSelected ? 2 : 1)
            }
            .contentShape(shape)
        }
        .buttonStyle(.plain)
        .accessibilityLabel(preset.title)
        .accessibilityAddTraits(isSelected ? .isSelected : [])
    }

    @ViewBuilder
    private var actions: some View {
        PhotosPicker(selection: $selection, matching: .images) {
            Label(image == nil ? "从相册选择" : "更换相册图片", systemImage: "photo")
                .fixedSize(horizontal: true, vertical: false)
        }
        .buttonStyle(.bordered)
        if activeChoice != .defaultSky {
            Button("恢复默认", systemImage: "arrow.uturn.backward") {
                choice = .defaultSky
                problem = nil
            }
            .buttonStyle(.bordered)
            .fixedSize(horizontal: true, vertical: false)
        }
        if image != nil {
            Menu {
                if activeChoice != .photo {
                    Button("使用已存相册背景", systemImage: "photo.fill") {
                        choice = .photo
                        problem = nil
                    }
                }
                Button("移除已存背景", systemImage: "trash", role: .destructive) { confirmingRemoval = true }
            } label: {
                Image(systemName: "ellipsis.circle").padding(.horizontal, 3)
            }
            .buttonStyle(.bordered)
            .accessibilityLabel("管理已存的自定义背景")
        }
    }

    private func removeCustomPhoto() {
        do {
            let wasUsingPhoto = activeChoice == .photo
            try VehicleBackdropStore.remove()
            image = nil
            if wasUsingPhoto { choice = .defaultSky }
            problem = nil
        } catch {
            problem = "暂时无法移除自定义背景，请重试。"
        }
    }

    private func applyPhoto(_ item: PhotosPickerItem) async {
        isLoading = true
        problem = nil
        defer {
            if selection == item {
                isLoading = false
                selection = nil
            }
        }
        do {
            guard let source = try await item.loadTransferable(type: Data.self) else {
                problem = "未能读取照片，请选择另一张。"
                return
            }
            let prepared = try await Task.detached(priority: .userInitiated) {
                try VehicleBackdropStore.prepare(source)
            }.value
            try Task.checkCancellation()
            guard selection == item, let preview = UIImage(data: prepared) else { return }
            try VehicleBackdropStore.write(prepared)
            image = preview
            choice = .photo
        } catch is CancellationError {
            // Leaving the page or replacing a selection must not save it.
        } catch {
            guard !Task.isCancelled, selection == item else { return }
            problem = error.localizedDescription
        }
    }
}

private extension View {
    func pageLayout() -> some View {
        padding(.horizontal, 18)
            .padding(.top, 10)
            .padding(.bottom, 34)
            .frame(maxWidth: 520)
            .frame(maxWidth: .infinity)
    }
}


private struct TopViewTirePressureOverlay: View {
    let pressures: TirePressures

    var body: some View {
        GeometryReader { geometry in
            let left = geometry.size.width * 0.21
            let right = geometry.size.width - left
            let front = geometry.size.height * 0.28
            let rear = geometry.size.height * 0.71
            ZStack {
                badge("左前", value: pressures.leftFront).position(x: left, y: front)
                badge("右前", value: pressures.rightFront).position(x: right, y: front)
                badge("左后", value: pressures.leftRear).position(x: left, y: rear)
                badge("右后", value: pressures.rightRear).position(x: right, y: rear)
            }
        }
        .allowsHitTesting(false)
    }

    @ViewBuilder
    private func badge(_ wheel: String, value: Double?) -> some View {
        if let value, value.isFinite, value > 0 {
            let number = value.formatted(.number.precision(.fractionLength(0)))
            VStack(spacing: 3) {
                Text(wheel).font(.caption2.weight(.semibold)).foregroundStyle(.secondary)
                HStack(alignment: .firstTextBaseline, spacing: 3) {
                    Text(number).font(.subheadline.weight(.bold).monospacedDigit())
                    Text("kPa").font(.caption2.weight(.medium)).foregroundStyle(.secondary)
                }
                .lineLimit(1)
                .minimumScaleFactor(0.70)
            }
            .padding(.horizontal, 9)
            .padding(.vertical, 5)
            .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 11))
            .accessibilityElement(children: .ignore)
            .accessibilityLabel("\(wheel)胎压")
            .accessibilityValue("\(number) 千帕")
        }
    }
}


/// Original vector artwork in two fixed projections. Only explicit open flags
/// are highlighted. The illustration never infers a closed or locked state.
private struct VehicleStage: View {
    let paint: Color
    let pose: VehicleModelPose?
    let tirePressures: TirePressures?
    let feedback: VehicleModelFeedback?
    let isSelected: Bool
    let acknowledgeFeedback: (UUID) -> Void
    var bodyStyle = "standard"
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.scenePhase) private var scenePhase
    @State private var top = false
    @State private var notice: VehicleModelFeedback?
    @State private var lights = false

    private var event: VehicleModelFeedback? {
        isSelected && scenePhase == .active ? feedback : nil
    }

    var body: some View {
        let parts = pose?.parts ?? [:]
        let open = SedanDiagram.openLabels(parts)
        ZStack {
            Button {
                withAnimation(reduceMotion ? nil : .easeInOut(duration: 0.2)) { top.toggle() }
            } label: {
                VStack(spacing: 4) {
                    ZStack {
                        SedanDiagram(paint: paint, parts: parts, top: top, lights: lights, bodyStyle: bodyStyle)
                        if top, let tirePressures {
                            TopViewTirePressureOverlay(pressures: tirePressures)
                        }
                    }
                    Label(top ? "侧视" : "俯视 · 胎压", systemImage: "arrow.triangle.2.circlepath")
                        .font(.caption2.weight(.medium))
                        .padding(.horizontal, 10).padding(.vertical, 4)
                        .background(.thinMaterial, in: Capsule())
                }
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityLabel(top ? "车辆俯视，切换侧视" : "车辆侧视，切换俯视及胎压")
            .accessibilityValue(open.joined(separator: "，"))
        }
        .overlay(alignment: .top) {
            if let warning = notice?.refreshWarning {
                Text(warning).font(.caption.weight(.semibold)).lineLimit(2).padding(8)
                    .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 12))
                    .allowsHitTesting(false)
            } else if !top && !open.isEmpty {
                Label(open.joined(separator: " · ") + " 未关", systemImage: "exclamationmark.circle.fill")
                    .font(.caption2.weight(.medium)).lineLimit(1).minimumScaleFactor(0.65)
                    .padding(.horizontal, 10).padding(.vertical, 4)
                    .background(.regularMaterial, in: Capsule()).allowsHitTesting(false)
            }
        }
        .onChange(of: event, initial: true) { _, value in
            guard let value else { return }
            notice = value
            acknowledgeFeedback(value.id)
        }
        .onDisappear { notice = nil; lights = false }
        .task(id: notice?.id) {
            lights = false
            guard let notice else { return }
            do {
                if !reduceMotion && [.unlock, .lock, .flash, .findCar].contains(notice.command) {
                    for _ in 0..<(notice.command == .lock ? 1 : 2) {
                        lights = true
                        try await Task.sleep(for: .milliseconds(180))
                        lights = false
                        try await Task.sleep(for: .milliseconds(160))
                    }
                }
                try await Task.sleep(for: .seconds(3))
                self.notice = nil
            } catch { }
        }
    }
}

private struct SedanDiagram: View {
    var paint: Color
    var parts: [String: Bool] = [:]
    var top = false
    var lights = false
    var braking = false
    var rotation: Double = 0
    var bodyStyle = "standard"
    private var sport: Bool { bodyStyle == "sport" }
    private var suv: Bool { bodyStyle == "suv" }
    private var longRoof: Bool { suv || bodyStyle == "estate" }

    static func openLabels(_ parts: [String: Bool]) -> [String] {
        let labels = [("leftFrontDoor", "左前门"), ("rightFrontDoor", "右前门"),
                      ("leftRearDoor", "左后门"), ("rightRearDoor", "右后门"),
                      ("diverWindow", "主驾窗"), ("passengerWindow", "副驾窗"),
                      ("leftRearWindow", "左后窗"), ("rightRearWindow", "右后窗"),
                      ("sunroof", "天窗"), ("trunk", "后备厢")]
        return labels.compactMap { parts[$0.0] == true ? $0.1 : nil }
    }

    var body: some View {
        Canvas { ctx, size in
            let scale = top ? min(size.width * 0.35 / 120, size.height / 232)
                            : min(size.width / 396, size.height / 146)
            ctx.translateBy(x: size.width / 2, y: size.height / 2)
            ctx.scaleBy(x: scale, y: scale)
            if top {
                ctx.translateBy(x: -60, y: -116)
                drawPlan(&ctx)
            } else {
                ctx.translateBy(x: -198, y: -73)
                drawProfile(&ctx)
            }
        }
    }

    private var glass: Gradient {
        Gradient(colors: [Color(red: 0.40, green: 0.60, blue: 0.71),
                          Color(red: 0.10, green: 0.20, blue: 0.29), .black.opacity(0.94)])
    }

    private func drawProfile(_ c: inout GraphicsContext) {
        c.fill(Path(ellipseIn: CGRect(x: 22, y: 114, width: 352, height: 23)), with: .color(.black.opacity(0.22)))
        let roofY: CGFloat = suv ? 5 : (sport ? 27 : 12)
        let tail: CGFloat = suv ? 44 : (longRoof ? 38 : (sport ? 86 : 132))
        let body = Path { p in
            p.move(to: CGPoint(x: 17, y: 97))
            p.addQuadCurve(to: CGPoint(x: 26, y: 52), control: CGPoint(x: 11, y: 75))
            p.addLine(to: CGPoint(x: longRoof ? 30 : 67, y: 47))
            p.addCurve(to: CGPoint(x: 182, y: roofY), control1: CGPoint(x: longRoof ? 44 : 105, y: roofY + 2), control2: CGPoint(x: tail, y: roofY - 1))
            p.addQuadCurve(to: CGPoint(x: 274, y: 53), control: CGPoint(x: 221, y: roofY - 2))
            p.addQuadCurve(to: CGPoint(x: 365, y: 72), control: CGPoint(x: 340, y: 56))
            p.addQuadCurve(to: CGPoint(x: 380, y: 110), control: CGPoint(x: 382, y: 82))
            p.addLine(to: CGPoint(x: 363, y: 116))
            p.addLine(to: CGPoint(x: 48, y: 116))
            p.closeSubpath()
        }
        c.fill(body, with: .color(paint))
        c.fill(body, with: .linearGradient(Gradient(colors: [.white.opacity(0.60), .clear, .white.opacity(0.32),
                .black.opacity(0.28), .clear, .black.opacity(0.63)]), startPoint: CGPoint(x: 190, y: 13),
                endPoint: CGPoint(x: 190, y: 118)))
        c.stroke(body, with: .color(.black.opacity(0.4)), lineWidth: 1.2)
        let windows = Path { p in
            p.move(to: CGPoint(x: longRoof ? 44 : (sport ? 112 : 92), y: 50))
            p.addQuadCurve(to: CGPoint(x: 181, y: roofY + 5), control: CGPoint(x: longRoof ? 46 : 137, y: roofY + 3))
            p.addQuadCurve(to: CGPoint(x: 258, y: 54), control: CGPoint(x: 216, y: roofY + 5))
            p.closeSubpath()
        }
        c.fill(windows, with: .linearGradient(glass, startPoint: CGPoint(x: 147, y: 15), endPoint: CGPoint(x: 155, y: 57)))
        c.stroke(windows, with: .color(.white.opacity(0.58)), lineWidth: 1.5)
        func line(_ x: CGFloat, _ y: CGFloat, _ dx: CGFloat, _ dy: CGFloat) -> Path {
            var p = Path(); p.move(to: CGPoint(x: x, y: y)); p.addLine(to: CGPoint(x: dx, y: dy)); return p
        }
        if longRoof {
            c.stroke(line(56, roofY - 2, 178, roofY - 2), with: .color(.gray), lineWidth: 3)
            c.stroke(line(94, roofY + 6, 89, 50), with: .color(.black.opacity(0.85)), lineWidth: 5)
        }
        if suv { c.stroke(line(118, 114, 272, 114), with: .color(.black.opacity(0.75)), lineWidth: 8) }
        if sport { c.stroke(line(119, 114, 275, 114), with: .color(.red), lineWidth: 3) }
        c.stroke(line(175, roofY + 6, 168, 51), with: .color(.black.opacity(0.87)), lineWidth: 6)
        c.stroke(line(44, 61, 340, 69), with: .color(.white.opacity(0.47)), lineWidth: 1.6)
        c.stroke(line(121, 109, 277, 106), with: .color(.white.opacity(0.49)), lineWidth: 1.4)
        for x: CGFloat in [111, 178] {
            c.stroke(line(x, 64, x + 13, 64), with: .color(.black.opacity(0.55)), lineWidth: 3)
            c.stroke(line(x, 63, x + 13, 63), with: .color(.white.opacity(0.72)), lineWidth: 1)
        }
        c.stroke(line(168, 54, 174, 108), with: .color(.black.opacity(0.32)), lineWidth: 1)
        c.stroke(line(20, 61, 58, 64), with: .color(lights ? .yellow : .red), lineWidth: braking ? 11 : 6)
        c.stroke(line(334, 72, 366, 77), with: .color(lights ? .yellow : .white), lineWidth: 5)
        for x: CGFloat in [82, 311] {
            var wheel = c
            wheel.translateBy(x: x, y: 104)
            if suv { wheel.scaleBy(x: 1.10, y: 1.10) }
            wheel.rotate(by: .radians(rotation))
            for (r, color) in [(CGFloat(30), Color.black), (21, Color.gray), (18, Color.black.opacity(0.8)), (6, Color.white)] {
                wheel.fill(Path(ellipseIn: CGRect(x: -r, y: -r, width: 2 * r, height: 2 * r)), with: .color(color))
            }
            for _ in 0..<7 {
                wheel.stroke(line(1, 5, -3, 18), with: .color(.white.opacity(0.84)), lineWidth: 3.2)
                wheel.rotate(by: .degrees(360.0 / 7))
            }
        }
    }

    private func drawPlan(_ c: inout GraphicsContext) {
        func box(_ x: CGFloat, _ y: CGFloat, _ w: CGFloat, _ h: CGFloat, _ r: CGFloat) -> Path {
            Path(roundedRect: CGRect(x: x, y: y, width: w, height: h), cornerRadius: r)
        }
        let body = box(15, 6, 90, 220, suv ? 14 : (sport ? 38 : 28))
        c.fill(body, with: .color(paint))
        c.fill(body, with: .linearGradient(Gradient(colors: [.black.opacity(0.48), .white.opacity(0.36),
                    .clear, .white.opacity(0.36), .black.opacity(0.48)]), startPoint: CGPoint(x: 15, y: 0),
                    endPoint: CGPoint(x: 105, y: 0)))
        c.stroke(body, with: .color(.black.opacity(0.4)), lineWidth: 1.6)
        c.fill(box(23, 54, 74, longRoof ? 151 : (sport ? 119 : 136), longRoof ? 14 : 25), with: .linearGradient(glass, startPoint: CGPoint(x: 35, y: 55),
                                                            endPoint: CGPoint(x: 72, y: 171)))
        c.fill(box(32, 87, 56, longRoof ? 101 : (sport ? 56 : 73), 10), with: .color(paint))
        let roof = box(36, 91, 48, 33, 6)
        c.fill(roof, with: .color(parts["sunroof"] == true ? .orange : .black.opacity(0.68)))
        for left in [true, false] {
            if longRoof { c.fill(box(left ? 29 : 88, 78, 3, 108, 1), with: .color(.gray)) }
            let x: CGFloat = left ? 25 : 74
            c.fill(box(x, 16, 21, 6, 3), with: .color(lights ? .yellow : .white))
            c.fill(box(x, 211, 21, 6, 3), with: .color(lights ? .yellow : .red))
            let side = left ? "left" : "right"
            for front in [true, false] {
                let y: CGFloat = front ? 78 : 121
                let door = side + (front ? "FrontDoor" : "RearDoor")
                let window = front ? (left ? "diverWindow" : "passengerWindow") : side + "RearWindow"
                if parts[door] == true { c.fill(box(left ? 4 : 107, y, 9, 37, 4), with: .color(.orange)) }
                if parts[window] == true { c.fill(box(left ? 22 : 92, y, 6, 37, 3), with: .color(.yellow)) }
            }
        }
        if parts["trunk"] == true { c.fill(box(39, 218, 42, 7, 3), with: .color(.orange)) }
    }
}

/// Distance integrates the previous sample so speed changes do not jump the animation.
struct DrivingIllustration: View {
    let speedKmh: Double
    let lighting: TripIslandAttributes.ContentState.Lighting?
    let running: Bool
    let reducedMotion: Bool
    @State private var start = Date()
    @State private var travelled: Double = 0
    private var speed: Double { running && !reducedMotion && speedKmh.isFinite ? min(240, max(0, speedKmh)) : 0 }

    var body: some View {
        TimelineView(.animation(minimumInterval: 1.0 / 30, paused: speed == 0)) { slot in
            let distance = travelled + max(0, slot.date.timeIntervalSince(start)) * speed
            ZStack {
                LinearGradient(colors: [Color(red: 0.10, green: 0.22, blue: 0.34),
                                        Color(red: 0.03, green: 0.05, blue: 0.12)], startPoint: .top, endPoint: .bottom)
                Canvas { ctx, size in
                    let offset = CGFloat((distance * 1.6).truncatingRemainder(dividingBy: 68))
                    for x in stride(from: -offset, to: size.width, by: 68) {
                        let mark = CGRect(x: x, y: size.height * 0.88, width: 37, height: 2)
                        ctx.fill(Path(mark), with: .color(.white.opacity(0.35)))
                    }
                }
                SedanDiagram(paint: .cyan, lights: lighting == .accelerating, braking: lighting == .braking,
                             rotation: distance * 0.06)
                    .padding(.vertical, 5)
            }
        }
        .onChange(of: speed) { previous, _ in
            let now = Date()
            travelled += max(0, now.timeIntervalSince(start)) * previous
            start = now
        }
    }
}
