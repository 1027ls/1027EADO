import Foundation

/// Private, app-only journal. No free-form error, URL, user input or response body enters the file.
final class DiagnosticJournal: @unchecked Sendable {
    #if os(iOS)
    static let shared = DiagnosticJournal(directory: FileManager.default.urls(for: .applicationSupportDirectory,
        in: .userDomainMask)[0].appendingPathComponent("Diagnostics", isDirectory: true))
    #else
    static let shared = DiagnosticJournal(directory: FileManager.default.temporaryDirectory
        .appendingPathComponent(UUID().uuidString, isDirectory: true))
    #endif
    static let limit = 1000

    enum Area: String, Codable, CaseIterable {
        case app = "应用", account = "登录续期", status = "车况", control = "控车", sync = "轨迹同步"
    }
    enum State: String, Codable {
        case info = "信息", begin = "开始", ok = "成功", failed = "失败", stopped = "中断"
        case pending = "待确认", auth = "授权失效", offline = "网络不可用", timeout = "超时"
    }
    struct Entry: Codable, Identifiable {
        let id: UUID
        let time: Date
        let area: Area
        let state: State
        let event: String
        let number: Int?
        var detail: String { event + (number.map { " · \($0)" } ?? "") }
    }

    private let queue = DispatchQueue(label: "cn.eado1027.diagnostics", qos: .utility)
    private let directory: URL
    private var file: URL { directory.appendingPathComponent("events.jsonl") }
    private var rowCount: Int?
    private var missedWrites = false
    init(directory: URL) { self.directory = directory }

    func record(_ area: Area, _ event: StaticString, _ state: State = .info, number: Int? = nil) {
        let row = Entry(id: UUID(), time: Date(), area: area, state: state, event: event.description, number: number)
        queue.async {
            do { try self.append(row) }
            catch { self.missedWrites = true; self.rowCount = nil }
        }
    }

    private func lines() throws -> [Data] {
        do { return try Data(contentsOf: file).split(separator: 10).map { Data($0) } }
        catch let error as CocoaError where error.code == .fileReadNoSuchFile { return [] }
    }

    private func append(_ row: Entry) throws {
        var data = try JSONEncoder().encode(row)
        data.append(10)
        if rowCount == nil || (rowCount ?? 0) >= Self.limit {
            try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
            var folder = directory
            var attributes = URLResourceValues()
            attributes.isExcludedFromBackup = true
            try folder.setResourceValues(attributes)
            let existing = try lines()
            // Trim in batches so a full journal does not rewrite every line for each event.
            let rows = existing.suffix(existing.count >= Self.limit ? 900 : Self.limit - 1)
            var output = Data()
            for line in rows { output.append(line); output.append(10) }
            output.append(data)
            #if os(iOS)
            try output.write(to: file, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
            #else
            try output.write(to: file, options: .atomic)
            #endif
            rowCount = rows.count + 1
        } else {
            let handle = try FileHandle(forWritingTo: file)
            defer { try? handle.close() }
            try handle.seekToEnd()
            try handle.write(contentsOf: data)
            rowCount = (rowCount ?? 0) + 1
        }
    }

    struct Snapshot {
        let entries: [Entry]
        let incomplete: Bool
    }
    func snapshot() async throws -> Snapshot {
        try await withCheckedThrowingContinuation { continuation in
            queue.async {
                do {
                    let rows = try self.lines().suffix(Self.limit)
                    let decoder = JSONDecoder()
                    let entries = rows.compactMap { try? decoder.decode(Entry.self, from: $0) }
                    continuation.resume(returning: Snapshot(entries: entries,
                        incomplete: self.missedWrites || entries.count != rows.count))
                } catch { continuation.resume(throwing: error) }
            }
        }
    }

    func clear() async throws {
        try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<Void, Error>) in
            queue.async {
                do {
                    do { try FileManager.default.removeItem(at: self.file) }
                    catch let error as CocoaError where error.code == .fileNoSuchFile { }
                    self.rowCount = nil
                    self.missedWrites = false
                    continuation.resume()
                } catch { continuation.resume(throwing: error) }
            }
        }
    }

    static func report(_ entries: [Entry], incomplete: Bool) -> String {
        let formatter = ISO8601DateFormatter()
        formatter.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        formatter.timeZone = .current
        let version = Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "-"
        let build = Bundle.main.object(forInfoDictionaryKey: "CFBundleVersion") as? String ?? "-"
        var lines = ["1027EADO \(version) (\(build)) | \(ProcessInfo.processInfo.operatingSystemVersionString)",
                     "导出时间 \(formatter.string(from: Date())) | \(entries.count) 条"]
        if incomplete { lines.append("部分记录未能保存或读取") }
        lines += entries.map { "\(formatter.string(from: $0.time)) [\($0.area.rawValue)] [\($0.state.rawValue)] \($0.detail)" }
        return lines.joined(separator: "\n") + "\n"
    }
}
