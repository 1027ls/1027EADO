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
        journal.record(.app, "进入前台")
        journal.record(.app, "进入后台")
        journal.record(.app, "后台刷新调度")
        journal.record(.app, "应用异常", .failed)
        let legacySnapshot = try await journal.snapshot()
        precondition(!legacySnapshot.incomplete && legacySnapshot.entries.map(\.event) == ["应用异常"])
        let legacyReport = DiagnosticJournal.report(legacySnapshot.entries, incomplete: legacySnapshot.incomplete)
        precondition(legacyReport.contains("应用异常") && !legacyReport.contains("进入前台")
                     && !legacyReport.contains("进入后台") && !legacyReport.contains("后台刷新调度"))
        try await journal.clear()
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
        try await restarted.clear()
        let oldRow = #"{"id":"00000000-0000-4000-8000-000000000001","time":0,"area":"控车","state":"信息","event":"旧日志"}"#
        try Data((oldRow + "\n").utf8).write(to: file)
        let logs = DiagnosticJournal(directory: directory)
        let url = URL(string: "https://example.invalid/test?token=never-export")!
        func feed(_ endpoint: DiagnosticJournal.Endpoint, _ raw: String, status: Int = 200, attempt: Int? = nil) async {
            let response = HTTPURLResponse(url: url, statusCode: status, httpVersion: nil,
                                           headerFields: ["Authorization": "never-export"])!
            let bytes = Data(raw.utf8)
            let value = await logs.exchange(endpoint, attempt: attempt) { (bytes, response) }
            precondition(value.0 == bytes && value.1 === response)
        }
        await DiagnosticJournal.$operation.withValue(UUID()) {
            logs.record(.control, "锁车", .begin)
            await feed(.init(path: "/execute"), #"{"code":0,"msg":"指令已受理","data":{"taskId":"never-export","token":"never-export"}}"#)
            await feed(.init(path: "/getControlInfo"), #"{"code":"0","data":{"handleStatus":"Running","cmd":"LockDoor","carId":"never-export"}}"#, attempt: 1)
            await feed(.receipt, #"{"code":0,"data":{"handleStatus":"Timeout","handleStatusDesc":"执行超时","resultDesc":"车辆可能处于信号不稳定地区，激活车辆失败","cmdSendTime":"2026-01-01 12:34:56.0"}}"#, attempt: 2)
        }
        await feed(.login, #"{"code":2,"msg":"token 已过期","data":{"access_token":"never-export"}}"#, status: 401)
        await feed(.renew, #"{"error":"invalid_grant","refresh_token":"never-export"}"#, status: 400)
        await feed(.air, #"{"code":0,"message":"请求成功","data":{"vin":"never-export"}}"#)
        await feed(.history, #"{"data":{"records":[{"cmd":"LockDoor","operator":"never-export","resultDesc":"指令执行成功"}]}}"#)
        await feed(.location, #"{"code":0,"data":{"address":"never-export","longitude":123.456789}}"#)
        await feed(.status, #"{"code":0,"msg":"手机号13800000000","data":{"online":true,"air":{"status":1,"temperature":"23"},"latitude":23.456789,"token":"never-export"}}"#)
        await feed(.verification, #"{"msg":"验证码为123456","data":"never-export"}"#)
        await feed(.key, "never-export")
        await feed(.airCode, "never-export")
        do {
            _ = try await logs.exchange(.receipt, attempt: 3) { throw URLError(.timedOut) }
            preconditionFailure("transport error swallowed")
        } catch let error as URLError { precondition(error.code == .timedOut) }
        let snapshot = try await logs.snapshot()
        precondition(!snapshot.incomplete && snapshot.entries.first?.event == "旧日志")
        let ids = snapshot.entries.compactMap(\.trace)
        precondition(ids.count == 4 && Set(ids).count == 1)
        let exported = DiagnosticJournal.report(snapshot.entries, incomplete: false)
        let bytes = try String(contentsOf: file, encoding: .utf8)
        for secret in ["never-export", "123456", "23.456789", "13800000000", "access_token", "refresh_token"] {
            precondition(!exported.contains(secret) && !bytes.contains(secret))
        }
        for field in ["HTTP 401", "token 已过期", "第2次", "Running", "Timeout", "执行超时", "激活车辆失败",
                      "handleStatusDesc", "resultDesc", "invalid_grant", "指令执行成功", "未收到响应", "temperature", "12:34:56.0"] {
            precondition(exported.contains(field), "Missing expected field: \(field)")
        }
        precondition(DiagnosticJournal.decodedMessage("鎴愬姛") == "成功")
        precondition(DiagnosticJournal.decodedMessage("杞﹁締绂荤嚎") == "车辆离线")
        precondition(DiagnosticJournal.decodedMessage("è½¦") == "车")
        precondition(DiagnosticJournal.decodedMessage("ä¸­") == "中")
        precondition(DiagnosticJournal.decodedMessage("车辆离线") == "车辆离线")
        precondition(DiagnosticJournal.decodedMessage("操作成功") == "操作成功")
        precondition(DiagnosticJournal.decodedMessage("错误�") == "错误�")
        await feed(.media, #"{"code":0,"msg":"鎴愬姛","data":[]}"#)
        await feed(.receipt, #"{"code":0,"data":{"resultDesc":"杞﹁締绂荤嚎"}}"#)
        let updated = try await logs.snapshot()
        precondition(updated.entries.last?.response?.contains("车辆离线") == true)
        let actual = try String(contentsOf: file, encoding: .utf8)
        precondition(actual.contains("成功") && !actual.contains("鎴愬姛"))
        let legacy = actual.replacingOccurrences(of: "车辆离线", with: "杞﹁締绂荤嚎")
        try Data(legacy.utf8).write(to: file)
        let restored = try await logs.snapshot()
        let repairedText = DiagnosticJournal.report(restored.entries, incomplete: false)
        precondition(repairedText.contains("车辆离线") && !repairedText.contains("杞﹁締绂荤嚎"))
        try await logs.clear()
        let failure = "请先关闭车门、引擎盖、后备箱、车锁，使车辆处于可远控状态"
        let popup = logs.recordAirFailure(opening: true, kind: .failed, reason: failure)
        precondition(popup == "开启空调：执行失败，" + failure)
        let result = try await logs.snapshot()
        precondition(result.entries.count == 1 && result.entries.first?.event == popup && result.entries.first?.state == .failed)
        precondition(DiagnosticJournal.report(result.entries, incomplete: false).contains(popup))
        let timeout = logs.recordAirFailure(opening: false, kind: .timeout, reason: "激活车辆失败")
        precondition(timeout.contains("关闭空调") && timeout.contains("激活车辆失败"))
        let rejected = logs.recordAirFailure(opening: true, kind: .rejected, reason: "token 已过期")
        precondition(rejected.contains("token 已过期"))
        let hidden = logs.recordAirFailure(opening: true, kind: .failed, reason: "手机号13800000000")
        precondition(!hidden.contains("13800000000"))
        let emptyReason = logs.recordAirFailure(opening: true, kind: .failed, reason: nil)
        precondition(emptyReason.contains("未提供具体原因"))
        let cases: [(StaticString, DiagnosticJournal.ControlFailure, DiagnosticJournal.State)] = [
            ("锁车", .failed, .failed), ("解锁", .timeout, .timeout), ("启动", .rejected, .failed),
            ("熄火", .offline, .offline), ("车外拍照", .failed, .failed), ("开窗", .verification, .failed),
            ("寻车", .preparation, .failed), ("闪灯", .authorization, .auth)
        ]
        for (name, kind, expected) in cases {
            try await logs.clear()
            let notice = logs.recordControlFailure(name, kind: kind, reason: failure)
            let saved = try await logs.snapshot().entries
            precondition(saved.count == 1 && saved.first?.event == notice && saved.first?.state == expected)
            precondition(notice.hasSuffix(failure) && notice.hasPrefix(name.description))
            precondition(DiagnosticJournal.report(saved, incomplete: false).contains(notice))
        }
        try await logs.clear()
        let step = logs.recordControlFailure("关天窗", kind: .failed, reason: "检测到天窗障碍")
        let stop = logs.recordStowFailure(step: "关天窗", reason: step)
        let combined = try await logs.snapshot().entries
        precondition(stop == "一键收车在「关天窗」停止。执行失败，检测到天窗障碍")
        precondition(combined.contains { $0.event == stop && $0.state == .stopped })
        let privateNotice = logs.recordControlFailure("锁车", kind: .failed, reason: "手机号13800000000")
        precondition(!privateNotice.contains("13800000000"))
        precondition(logs.recordControlFailure("启动", kind: .failed, reason: nil).contains("未提供具体原因"))
        try await logs.clear()
        logs.engineRequest(extended: true)
        await feed(.receipt, #"{"code":0,"data":{"task_id":"never-export","pin":"never-export","tboxCmd":"OpenEngine","handleStatus":"RunFailure","handleStatusDesc":"控制失败","carId":"never-export"}}"#)
        await feed(.status, #"{"code":0,"data":{"hoodStatus":1,"trunkStatus":"never-export","driverDoorStatus":0,"gearStatus":123456}}"#)
        let engineEntries = try await logs.snapshot().entries
        let engineExport = DiagnosticJournal.report(engineEntries, incomplete: false)
        precondition(engineExport.contains("21 款回执兼容") && engineExport.contains("type=OpenEngine"))
        precondition(engineExport.contains("RunFailure") && engineExport.contains("控制失败"))
        precondition(engineExport.contains("hoodStatus") && engineExport.contains("driverDoorStatus"))
        precondition(!engineExport.contains("never-export") && !engineExport.contains("123456"))
        print("DiagnosticJournal checks passed")
    }
}
