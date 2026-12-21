import SwiftUI

struct FuelLedgerView: View {
    let odometerHint: Double?

    @Environment(\.dismiss) private var dismiss
    @State private var entries: [FuelLedgerEntry] = []
    @State private var didLoad = false
    @State private var loadFailed = false
    @State private var editor: FuelLedgerEditorTarget?
    @State private var pendingDeletion: FuelLedgerEntry?
    @State private var confirmDeletion = false
    @State private var notice: String?

    private let store = FuelLedgerStore()

    var body: some View {
        NavigationStack {
            List {
                if didLoad {
                    summarySection
                    Section("加油记录") {
                        if entries.isEmpty {
                            ContentUnavailableView {
                                Label("还没有加油账单", systemImage: "fuelpump")
                            } description: {
                                Text("加油后记下里程、升数和费用。")
                            } actions: {
                                Button("记一笔") { editor = FuelLedgerEditorTarget(entry: nil) }
                            }
                            .listRowBackground(Color.clear)
                        } else {
                            ForEach(Array(entries.reversed())) { entry in
                                Button { editor = FuelLedgerEditorTarget(entry: entry) } label: {
                                    row(entry)
                                }
                                .buttonStyle(.plain)
                                .swipeActions(edge: .trailing, allowsFullSwipe: false) {
                                    Button(role: .destructive) {
                                        pendingDeletion = entry
                                        confirmDeletion = true
                                    } label: { Label("删除", systemImage: "trash") }
                                }
                            }
                        }
                    }
                } else if loadFailed {
                    ContentUnavailableView {
                        Label("账单无法读取", systemImage: "exclamationmark.triangle")
                    } description: {
                        Text("已保留原账单文件，没有写入新数据。")
                    } actions: {
                        Button("重新读取", action: load)
                    }
                    .listRowBackground(Color.clear)
                } else {
                    ProgressView("正在读取账单…")
                }
            }
            .navigationTitle("加油账单")
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("完成") { dismiss() }
                }
                ToolbarItem(placement: .primaryAction) {
                    Button { editor = FuelLedgerEditorTarget(entry: nil) } label: {
                        Label("新增账单", systemImage: "plus")
                    }
                    .disabled(!didLoad)
                }
            }
            .task { if !didLoad { load() } }
            .sheet(item: $editor) { target in
                FuelLedgerEditorView(entry: target.entry, odometerHint: odometerHint, onSave: save)
            }
            .confirmationDialog("删除这笔加油账单？", isPresented: $confirmDeletion,
                                titleVisibility: .visible, presenting: pendingDeletion) { entry in
                Button("删除", role: .destructive) { remove(entry) }
                Button("取消", role: .cancel) {}
            } message: { _ in
                Text("删除后无法恢复，统计会重新计算。")
            }
            .alert("无法处理账单", isPresented: Binding(get: { notice != nil }, set: { if !$0 { notice = nil } })) {
                Button("好", role: .cancel) { notice = nil }
            } message: { Text(notice ?? "") }
        }
    }

    private var summarySection: some View {
        let summary = FuelLedgerSummary(entries: entries)
        return Group {
            Section {
                HStack(alignment: .top, spacing: 12) {
                    metric("累计费用", FuelLedgerText.money(summary.totalAmountYuan))
                    metric("累计加油量", "\(FuelLedgerText.number(summary.totalLiters, fractionDigits: 2)) L")
                }
            } header: {
                Text("全部账单 · \(summary.count) 笔")
            }

            Section {
                if let interval = summary.lastInterval {
                    HStack(alignment: .top, spacing: 12) {
                        metric("平均油耗", "\(FuelLedgerText.fixed(interval.litersPer100Km, digits: 1)) L/100 km")
                        metric("每公里油费", "\(FuelLedgerText.money(interval.yuanPerKm))/km")
                    }
                    LabeledContent("区间里程", value: "\(FuelLedgerText.number(interval.distanceKm, fractionDigits: 2)) km")
                    LabeledContent("区间加油量", value: "\(FuelLedgerText.number(interval.liters, fractionDigits: 2)) L")
                    Text("\(interval.start.formatted(date: .numeric, time: .omitted)) 至 \(interval.end.formatted(date: .numeric, time: .omitted))")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                } else {
                    Text("至少录入两次加满，且区间里程相差 30 km 以上，才能估算。重复或倒退的里程不参与计算。")
                        .font(.subheadline)
                        .foregroundStyle(.secondary)
                }
            } header: {
                Text("最近有效满油区间")
            } footer: {
                Text("按第二次加满及两次加满之间的加油量和费用估算，不计第一次加满的账单。与车机油耗分开统计。")
            }
        }
    }

    private func metric(_ title: String, _ value: String) -> some View {
        VStack(alignment: .leading, spacing: 5) {
            Text(title).font(.caption).foregroundStyle(.secondary)
            Text(value).font(.subheadline.weight(.semibold).monospacedDigit())
                .lineLimit(2)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    private func row(_ entry: FuelLedgerEntry) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack(alignment: .top) {
                Text(entry.date.formatted(date: .numeric, time: .shortened))
                    .font(.subheadline.weight(.semibold))
                Spacer(minLength: 8)
                Text(FuelLedgerText.money(entry.amountYuan))
                    .font(.subheadline.weight(.semibold).monospacedDigit())
            }
            ViewThatFits(in: .horizontal) {
                HStack(spacing: 6) {
                    Text(detail(entry))
                    Spacer(minLength: 0)
                    Text(entry.isFullTank ? "已加满" : "未加满")
                }
                VStack(alignment: .leading, spacing: 4) {
                    Text(detail(entry))
                    Text(entry.isFullTank ? "已加满" : "未加满")
                }
            }
            .font(.caption)
            .foregroundStyle(.secondary)
        }
        .padding(.vertical, 4)
        .contentShape(Rectangle())
        .accessibilityElement(children: .combine)
        .accessibilityHint("打开后可以编辑账单")
    }

    private func detail(_ entry: FuelLedgerEntry) -> String {
        "\(FuelLedgerText.number(entry.liters, fractionDigits: 3)) L · \(FuelLedgerText.number(entry.odometerKm, fractionDigits: 2)) km"
    }

    private func load() {
        do {
            entries = FuelLedgerSummary.ordered(try store.load())
            didLoad = true
            loadFailed = false
        } catch {
            didLoad = false
            loadFailed = true
        }
    }

    private func save(_ entry: FuelLedgerEntry) throws {
        guard didLoad else { throw CocoaError(.fileWriteUnknown) }
        let updated = FuelLedgerSummary.ordered(entries.filter { $0.id != entry.id } + [entry])
        try store.save(updated)
        entries = updated
    }

    private func remove(_ entry: FuelLedgerEntry) {
        do {
            let updated = entries.filter { $0.id != entry.id }
            try store.save(updated)
            entries = updated
        } catch {
            notice = "未能删除这笔账单，原记录仍保留。"
        }
        pendingDeletion = nil
    }
}

private struct FuelLedgerEditorTarget: Identifiable {
    let id = UUID()
    let entry: FuelLedgerEntry?
}

private struct FuelLedgerEditorView: View {
    let entry: FuelLedgerEntry?
    let onSave: (FuelLedgerEntry) throws -> Void

    @Environment(\.dismiss) private var dismiss
    @State private var date: Date
    @State private var odometer: String
    @State private var liters: String
    @State private var amount: String
    @State private var fullTank: Bool
    @State private var fieldError: String?

    init(entry: FuelLedgerEntry?, odometerHint: Double?, onSave: @escaping (FuelLedgerEntry) throws -> Void) {
        self.entry = entry
        self.onSave = onSave
        _date = State(initialValue: entry?.date ?? Date())
        _liters = State(initialValue: entry.map { FuelLedgerText.editable($0.liters) } ?? "")
        _amount = State(initialValue: entry.map { FuelLedgerText.editable($0.amountYuan) } ?? "")
        _fullTank = State(initialValue: entry?.isFullTank ?? false)
        if let entry {
            _odometer = State(initialValue: FuelLedgerText.editable(entry.odometerKm))
        } else if let odometerHint, odometerHint.isFinite, odometerHint > 0, odometerHint <= 9_999_999 {
            _odometer = State(initialValue: FuelLedgerText.number(Decimal(odometerHint), fractionDigits: 2, grouping: false))
        } else {
            _odometer = State(initialValue: "")
        }
    }

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    DatePicker("加油时间", selection: $date, in: ...Date())
                    amountField("里程", placeholder: "公里", text: $odometer)
                    amountField("加油量", placeholder: "升", text: $liters)
                    amountField("实付金额", placeholder: "元", text: $amount)
                    if let liters = FuelLedgerInput.decimal(liters, fractionDigits: 3), liters > 0,
                       let amount = FuelLedgerInput.decimal(amount, fractionDigits: 2), amount >= 0 {
                        LabeledContent("折算单价", value: "\(FuelLedgerText.money(amount / liters))/L")
                    }
                } header: {
                    Text("加油信息")
                } footer: {
                    Text("请以加油时仪表显示的里程为准；预填数字仅来自已保存车况。")
                }
                Section {
                    Toggle("本次加满", isOn: $fullTank)
                } footer: {
                    Text("只有实际加满油箱才打开。未加满也应记录，费用和升数会计入下一次有效满油区间。")
                }
            }
            .scrollDismissesKeyboard(.interactively)
            .navigationTitle(entry == nil ? "新增加油账单" : "编辑加油账单")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("取消") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) { Button("保存", action: submit) }
            }
            .alert("请检查账单", isPresented: Binding(get: { fieldError != nil }, set: { if !$0 { fieldError = nil } })) {
                Button("好", role: .cancel) { fieldError = nil }
            } message: { Text(fieldError ?? "") }
        }
    }

    private func amountField(_ title: String, placeholder: String, text: Binding<String>) -> some View {
        LabeledContent(title) {
            TextField(placeholder, text: text)
                .keyboardType(.decimalPad)
                .multilineTextAlignment(.trailing)
                .accessibilityLabel(title)
        }
    }

    private func submit() {
        guard let odometer = FuelLedgerInput.decimal(odometer, fractionDigits: 2),
              (0...9_999_999).contains(odometer) else {
            fieldError = "请输入有效里程（km），最多两位小数。"
            return
        }
        guard let liters = FuelLedgerInput.decimal(liters, fractionDigits: 3), liters > 0, liters <= 1000 else {
            fieldError = "请输入大于 0 的加油量（L），最多三位小数。"
            return
        }
        guard let amount = FuelLedgerInput.decimal(amount, fractionDigits: 2), amount >= 0, amount <= 1_000_000 else {
            fieldError = "请输入有效的实付金额（元），最多两位小数。"
            return
        }
        let updated = FuelLedgerEntry(id: entry?.id ?? UUID(), date: date, odometerKm: odometer,
                                      liters: liters, amountYuan: amount, isFullTank: fullTank)
        do {
            try onSave(updated)
            dismiss()
        } catch {
            fieldError = "未能保存这笔账单，请重试。"
        }
    }
}

private enum FuelLedgerText {
    private static let currencyLocale = Locale(identifier: "zh_CN")

    static func money(_ value: Decimal) -> String {
        value.formatted(.currency(code: "CNY").locale(currencyLocale))
    }

    static func number(_ value: Decimal, fractionDigits: Int, grouping: Bool = true) -> String {
        let style = Decimal.FormatStyle.number.precision(.fractionLength(0...fractionDigits))
        return value.formatted(grouping ? style : style.grouping(.never))
    }

    static func fixed(_ value: Decimal, digits: Int) -> String {
        value.formatted(.number.precision(.fractionLength(digits)))
    }

    static func editable(_ value: Decimal) -> String {
        NSDecimalNumber(decimal: value).stringValue
    }
}
