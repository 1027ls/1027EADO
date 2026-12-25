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
        precondition(history([with(["handleStatus":"Timeout"])]) == .timeout)
        precondition(history([with(["handleStatus":"Offline"])]) == .offline)
        precondition(history([with(["handleStatus":"RunFailure","resultDesc":"不满足执行条件"])]) == .failed("不满足执行条件"))
        precondition(history([["handleStatus":"Completed","taskId":"test-job"]]) == .waiting)
        precondition(history([["handleStatus":"Completed","cmd":"openAir"]]) == .waiting)
        let rows = VehicleOperationHistory.rows(["data": ["data": [row]]])
        precondition(history(rows ?? []) == .completed)
        print("Air receipt checks passed")
    }
}
