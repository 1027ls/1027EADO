import Foundation

@main
struct DiagnosticJournalChecks {
    static func main() async throws {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: directory) }
        let journal = DiagnosticJournal(directory: directory)
        try await journal.clear()
        let empty = try await journal.snapshot()
        precondition(empty.entries.isEmpty && !empty.incomplete)
        journal.record(.control, "锁车", .begin)
        journal.record(.control, "等待门锁回执", .pending)
        journal.record(.account, "登录续期", .auth, number: 401)
        let rows = try await journal.snapshot()
        precondition(!rows.incomplete && rows.entries.count == 3)
        let report = DiagnosticJournal.report(rows.entries.filter { $0.area == .control }, incomplete: false)
        precondition(report.contains("[开始] 锁车") && report.contains("[待确认] 等待门锁回执"))
        precondition(!report.contains("登录续期") && !report.contains(" · 401"))
        let restarted = DiagnosticJournal(directory: directory)
        let saved = try await restarted.snapshot()
        precondition(saved.entries.map(\.id) == rows.entries.map(\.id))
        let file = directory.appendingPathComponent("events.jsonl")
        let handle = try FileHandle(forWritingTo: file)
        try handle.seekToEnd()
        try handle.write(contentsOf: Data("broken".utf8))
        try handle.close()
        restarted.record(.sync, "同步", .begin)
        let repaired = try await restarted.snapshot()
        precondition(repaired.incomplete && repaired.entries.count == 4)
        for i in 0...1050 { restarted.record(.status, "测试", number: i) }
        let bounded = try await restarted.snapshot()
        precondition(bounded.entries.count <= DiagnosticJournal.limit && bounded.entries.count >= 900)
        precondition(bounded.entries.last?.number == 1050 && !bounded.incomplete)
        precondition(bounded.entries.allSatisfy { $0.area == .status })
        try await restarted.clear()
        let cleared = try await restarted.snapshot()
        precondition(cleared.entries.isEmpty && !FileManager.default.fileExists(atPath: file.path))
        DispatchQueue.concurrentPerform(iterations: 80) { i in restarted.record(.sync, "并发", number: i) }
        let concurrent = try await restarted.snapshot()
        precondition(Set(concurrent.entries.compactMap(\.number)) == Set(0..<80))
        print("DiagnosticJournal checks passed")
    }
}
