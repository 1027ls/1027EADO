import Foundation

@main
enum AirReceiptChecks {
    static func main() {
        typealias Receipt = VehicleControlReceipt
        let accepted: [String: Any] = ["code": 0, "data": ["taskId": "test-job"], "msg": "成功"]
        precondition(Receipt.airTaskID(accepted) == "test-job")
        precondition(Receipt.airResult(accepted, on: true, carID: "test-car") == .waiting)
        precondition(Receipt.airTaskID(["code": 0, "taskID": 43]) == "43")
        precondition(Receipt.airTaskID(["code": 0, "taskId": 0]) == nil)
        precondition(Receipt.airTaskID(["code": 0, "taskId": "-1"]) == nil)
        precondition(Receipt.airTaskID(["code": 0, "taskId": "a", "data": ["taskID": "b"]]) == nil)
        let row: [String: Any] = ["taskId": "test-job", "carId": "test-car", "tboxCmd": "OpenAir",
                                  "handleStatus": "Completed", "resultDesc": "指令执行成功"]
        func with(_ patch: [String: Any]) -> [String: Any] { row.merging(patch) { _, value in value } }
        func history(_ rows: [[String: Any]], on: Bool = true) -> Receipt.AirResult {
            Receipt.airHistoryResult(rows, taskID: "test-job", on: on, carID: "test-car")
        }
        precondition(Receipt.airResult(["code": 0, "data": row], on: true, carID: "test-car") == .completed)
        precondition(Receipt.airResult(["code": 1, "data": row], on: true, carID: "test-car") == .waiting)
        precondition(history([row]) == .completed)
        precondition(history([row], on: false) == .waiting)
        precondition(history([with(["tboxCmd":"closeAir"])], on: false) == .completed)
        precondition(history([]) == .waiting)
        precondition(history([row, row]) == .waiting)
        precondition(history([with(["carId":"other"])]) == .waiting)
        precondition(history([with(["taskId":"other"])]) == .waiting)
        precondition(history([with(["cmd":"closeAir"])]) == .waiting)
        precondition(history([with(["resultDesc":"指令执行失败"])]) == .waiting)
        precondition(history([with(["handleStatus":"Running"])]) == .waiting)
        precondition(history([with(["handleStatus":"Timeout"])]) == .timeout(nil))
        precondition(history([with(["handleStatus":"Offline"])]) == .offline(nil))
        precondition(history([with(["handleStatus":"RunFailure","resultDesc":"不满足执行条件"])]) == .failed("不满足执行条件"))
        precondition(history([["handleStatus":"Completed","taskId":"test-job"]]) == .waiting)
        precondition(history([["handleStatus":"Completed","cmd":"openAir"]]) == .waiting)
        let rows = VehicleOperationHistory.rows(["data": ["data": [row]]])
        precondition(history(rows ?? []) == .completed)
        // Synthetic history with second-resolution China time, no task ID or per-row car ID.
        let sent = VehicleOperationHistory.formatter().date(from: "2026-01-05 12:00:00")!.addingTimeInterval(0.922)
        let window = Receipt.airDispatchWindow(accepted, sent: sent, received: sent.addingTimeInterval(0.28))!
        let base: [String: Any] = ["cmdSendTime": "2026-01-05 12:00:01.0", "tboxCmd": "openAir"]
        func patch(_ fields: [String: Any]) -> [String: Any] { base.merging(fields) { _, new in new } }
        func scoped(_ records: [[String: Any]], task: String? = "test-job", on: Bool = true) -> Receipt.AirResult {
            Receipt.airHistoryResult(records, taskID: task, on: on, carID: "test-car", window: window)
        }
        let initial = patch(["handleStatus": "Initialized"])
        let running = patch(["handleStatus": "Runing"])
        let failed = patch(["handleStatus": "RunFailure", "resultDesc": "请先关闭车门"])
        let success = patch(["handleStatus": "Completed"])
        var polls = 0
        for item in [initial, running, failed, failed, failed, failed] {
            polls += 1
            let state = scoped([item])
            if state != .waiting {
                precondition(state == .failed("请先关闭车门"))
                break
            }
        }
        precondition(polls == 3)
        precondition(scoped([success]) == .completed)
        precondition(scoped([success], task: nil) == .completed)
        precondition(scoped([success], on: false) == .waiting)
        precondition(scoped([patch(["handleStatus": "Completed", "tboxCmd": "closeAir"])], on: false) == .completed)
        precondition(scoped([success, running]) == .waiting)
        precondition(scoped([failed, success]) == .waiting)
        precondition(scoped([success, row]) == .completed)
        precondition(scoped([patch(["handleStatus": "Completed", "taskId": "other"])]) == .waiting)
        precondition(scoped([patch(["handleStatus": "Completed", "taskId": NSNull()])]) == .completed)
        precondition(scoped([patch(["handleStatus": "Completed", "taskId": "BAD ID"])]) == .waiting)
        precondition(scoped([patch(["handleStatus": "Completed", "carId": "other"])]) == .waiting)
        precondition(scoped([patch(["handleStatus": "Completed", "cmd": "closeAir"])]) == .waiting)
        precondition(scoped([patch(["handleStatus": "Completed", "resultDesc": "指令执行失败"])]) == .waiting)
        precondition(scoped([patch(["handleStatus": "Timeout"])]) == .timeout(nil))
        precondition(scoped([patch(["handleStatus": "Offline"])]) == .offline(nil))
        for date in ["2026-01-05 11:59:50", "2026-01-05 12:00:18", "2026-01-05 12:00:01.xyz", ""] {
            let stale = patch(["cmdSendTime": date, "handleStatus": "Completed"])
            precondition(scoped([stale]) == .waiting)
            precondition(scoped([stale, failed]) == .failed("请先关闭车门"))
        }
        precondition(Receipt.airDispatchWindow(["code": 0], sent: sent, received: sent) != nil)
        precondition(Receipt.airDispatchWindow(["code": 0, "taskId": "a", "data": ["taskId": "b"]],
                                               sent: sent, received: sent) == nil)
        precondition(Receipt.airDispatchWindow(["code": 2], sent: sent, received: sent) == nil)
        let reason = "请先关闭车门、引擎盖、后备箱、车锁，使车辆处于可远控状态"
        precondition(scoped([patch(["handleStatus": "RunFailure", "resultDesc": reason,
                                    "handleStatusDesc": "失败"])]) == .failed(reason))
        precondition(scoped([patch(["handleStatus": "Failed", "resultDesc": " ",
                                    "handleStatusDesc": "执行失败", "reason": reason])]) == .failed(reason))
        precondition(scoped([patch(["handleStatus": "Timeout", "resultDesc": reason])]) == .timeout(reason))
        precondition(scoped([patch(["handleStatus": "Offline", "message": reason])]) == .offline(reason))
        precondition(scoped([patch(["handleStatus": "RunFailure", "msg": "成功"])]) == .failed(nil))
        precondition(Receipt.airFailureReason(["msg": "操作失败", "data": ["resultDesc": reason]]) == reason)
        print("Air receipt checks passed")
    }
}
