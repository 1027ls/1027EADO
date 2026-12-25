import SwiftUI
import UniformTypeIdentifiers

private struct DiagnosticReport: FileDocument, Transferable {
    static let readableContentTypes: [UTType] = [.plainText]
    let bytes: Data
    let filename: String
    init(entries: [DiagnosticJournal.Entry], incomplete: Bool) {
        bytes = Data([0xEF, 0xBB, 0xBF]) + Data(DiagnosticJournal.report(entries, incomplete: incomplete).utf8)
        let date = Date().ISO8601Format().replacingOccurrences(of: ":", with: "-")
        filename = "1027EADO-\(date).txt"
    }
    init(configuration: ReadConfiguration) throws {
        throw CocoaError(.fileReadUnsupportedScheme)
    }
    func fileWrapper(configuration: WriteConfiguration) throws -> FileWrapper {
        FileWrapper(regularFileWithContents: bytes)
    }
    static var transferRepresentation: some TransferRepresentation {
        DataRepresentation(exportedContentType: .plainText) { $0.bytes }
            .suggestedFileName { $0.filename }
    }
}

struct DiagnosticsView: View {
    @Environment(\.dismiss) private var dismiss
    @State private var snapshot: DiagnosticJournal.Snapshot?
    @State private var filter: DiagnosticJournal.Area?
    @State private var loading = false
    @State private var confirmClear = false
    @State private var saving = false
    @State private var report: DiagnosticReport?
    @State private var errorMessage: String?

    private var rows: [DiagnosticJournal.Entry] {
        let all = snapshot?.entries ?? []
        guard let filter else { return all }
        return all.filter { $0.area == filter }
    }

    var body: some View {
        NavigationStack {
            List {
                Section {
                    Picker("类别", selection: $filter) {
                        Text("全部").tag(DiagnosticJournal.Area?.none)
                        ForEach(DiagnosticJournal.Area.allCases, id: \.self) { item in
                            Text(item.rawValue).tag(Optional(item))
                        }
                    }
                    if let report, !loading {
                        Button { saving = true } label: {
                            Label("导出到文件", systemImage: "doc.badge.arrow.up")
                        }
                        ShareLink(item: report, preview: SharePreview(report.filename)) {
                            Label("分享日志", systemImage: "square.and.arrow.up")
                        }
                    }
                    if snapshot?.incomplete == true {
                        Label("部分日志未保存或无法读取", systemImage: "exclamationmark.triangle")
                            .font(.footnote).foregroundStyle(.orange)
                    }
                    if let errorMessage { Text(errorMessage).foregroundStyle(.red) }
                } footer: {
                    Text("本机最多保留 1,000 条。导出包含引力域返回的筛选字段和车况。相同编号对应同一次控车。请仅分享给可信人员。")
                }
                Section("最近记录 · \(rows.count) 条") {
                    if loading { ProgressView() }
                    else if rows.isEmpty { Text("暂无记录").foregroundStyle(.secondary) }
                    ForEach(rows.reversed()) { row in
                        VStack(alignment: .leading, spacing: 5) {
                            HStack {
                                Text(verbatim: row.title).font(.subheadline.weight(.medium))
                                    .fixedSize(horizontal: false, vertical: true)
                                    .textSelection(.enabled)
                                Spacer()
                                Text(row.state.rawValue).font(.caption.bold()).foregroundStyle(color(row.state)).fixedSize()
                            }
                            HStack {
                                Text(row.area.rawValue)
                                Text(row.time, format: .dateTime.year().month().day().hour().minute().second())
                                    .monospacedDigit()
                            }.font(.caption).foregroundStyle(.secondary)
                            if let response = row.response {
                                Text(verbatim: response)
                                    .font(.system(.caption, design: .monospaced))
                                    .textSelection(.enabled).fixedSize(horizontal: false, vertical: true)
                                    .frame(maxWidth: .infinity, alignment: .leading)
                                    .padding(10).background(.quaternary, in: RoundedRectangle(cornerRadius: 10))
                            }
                        }.padding(.vertical, 3)
                    }
                }
            }
            .navigationTitle("诊断日志")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("完成") { dismiss() } }
                ToolbarItemGroup(placement: .primaryAction) {
                    Button { Task { await load() } } label: { Label("刷新", systemImage: "arrow.clockwise") }
                    Button(role: .destructive) { confirmClear = true } label: { Label("清空", systemImage: "trash") }
                }
            }
            .confirmationDialog("清空全部类别的诊断日志？", isPresented: $confirmClear, titleVisibility: .visible) {
                Button("清空全部日志", role: .destructive) { Task { await load(clear: true) } }
                Button("取消", role: .cancel) {}
            } message: { Text("不会删除行程、配对或云端操作记录。") }
            .task { await load() }
            .onChange(of: filter) { _, _ in updateReport() }
            .fileExporter(isPresented: $saving, document: report, contentType: .plainText,
                          defaultFilename: report?.filename) { result in
                if case .failure = result { errorMessage = "导出失败，请检查文件保存位置后重试。" }
            }
        }
    }

    private func updateReport() {
        let selected = rows
        report = selected.isEmpty ? nil : DiagnosticReport(entries: selected, incomplete: snapshot?.incomplete == true)
    }

    @MainActor private func load(clear: Bool = false) async {
        guard !loading else { return }
        loading = true
        errorMessage = nil
        defer { loading = false }
        do {
            if clear { try await DiagnosticJournal.shared.clear() }
            snapshot = try await DiagnosticJournal.shared.snapshot()
            updateReport()
        } catch {
            snapshot = nil
            report = nil
            errorMessage = clear ? "清空失败，请重试。" : "无法读取日志，请检查本机存储后重试。"
        }
    }

    private func color(_ state: DiagnosticJournal.State) -> Color {
        switch state {
        case .failed, .auth, .timeout, .offline: .red
        case .pending, .stopped: .orange
        case .ok: .green
        default: .secondary
        }
    }
}
