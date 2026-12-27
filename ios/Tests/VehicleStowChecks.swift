import Foundation

// swiftc EADO1027/Core/VehicleModels.swift Tests/VehicleStowChecks.swift -o <output>
@main
enum VehicleStowChecks {
    private struct Rejected: LocalizedError {
        var errorDescription: String? { "测试拒绝" }
    }

    @MainActor
    static func main() async {
        let now = Date(timeIntervalSince1970: 1_800_000_000)
        let due = LoginMaintenance.due(expires: now.timeIntervalSince1970 + 7200, retryAfter: nil)
        precondition(due == now.addingTimeInterval(6300))
        let retry = now.addingTimeInterval(300)
        precondition(LoginMaintenance.due(expires: 0, retryAfter: retry) == retry)
        precondition(LoginMaintenance.next(renewal: due, vehicle: nil) == due)
        precondition(LoginMaintenance.next(renewal: due, vehicle: now) == now)
        precondition(LoginMaintenance.next(renewal: now, vehicle: due) == now)
        precondition(LoginMaintenance.next(renewal: nil, vehicle: due) == due)
        precondition(LoginMaintenance.next(renewal: nil, vehicle: nil) == nil)
        precondition(VehicleControlReceipt.tokenRejected(["code": "2", "msg": "Token 已过期"]))
        precondition(VehicleControlReceipt.tokenRejected(["code": 401]))
        precondition(VehicleControlReceipt.tokenRejected(["code": 2]))
        precondition(VehicleControlReceipt.tokenRejected(["message": "token expired"]))
        precondition(!VehicleControlReceipt.tokenRejected(["code": 0, "msg": "token已过期"]))
        precondition(!VehicleControlReceipt.tokenRejected(["code": 2, "msg": "控车码错误"]))
        precondition(!VehicleControlReceipt.tokenRejected(["code": 1, "msg": "车辆离线"]))
        for command in VehicleCommand.allCases {
            precondition(VehicleControlOutcome.completed.receiptText(for: command) == command.title + "成功")
            let unresolved: [VehicleControlOutcome] = [.accepted, .unconfirmed, .awaitingDoorReceipt,
                                                        .unmatchedDoorReceipt, .unavailableDoorReceipt]
            for outcome in unresolved {
                let text = outcome.receiptText(for: command)
                precondition(text.hasPrefix(command.title) && !text.contains("成功") && outcome.modelFeedback(for: command) == nil)
            }
        }
        let expected: [VehicleCommand] = [.closeWindow, .closeSunroof, .lock]
        precondition(VehicleStowSequence.commands == expected)

        var sent: [VehicleCommand] = []
        let complete = await VehicleStowSequence.run(canContinue: { true }) { command in
            sent.append(command)
            await Task.yield()
            return .completed
        }
        precondition(sent == expected)
        precondition(complete == VehicleStowResult(completed: expected, stoppedAt: nil, reason: nil))

        for unknown in [VehicleControlOutcome.accepted, .unconfirmed] {
            sent = []
            let stopped = await VehicleStowSequence.run(canContinue: { true }) { command in
                sent.append(command)
                return command == .closeWindow ? .completed : unknown
            }
            precondition(sent == [.closeWindow, .closeSunroof])
            precondition(stopped == VehicleStowResult(completed: [.closeWindow], stoppedAt: .closeSunroof, reason: .notConfirmed(unknown)))
        }

        sent = []
        let rejected = await VehicleStowSequence.run(canContinue: { true }) { command in
            sent.append(command)
            throw Rejected()
        }
        precondition(sent == [.closeWindow])
        precondition(rejected == VehicleStowResult(completed: [], stoppedAt: .closeWindow, reason: .failed("测试拒绝")))

        sent = []
        let interrupted = await VehicleStowSequence.run(canContinue: { sent.isEmpty }) { command in
            sent.append(command)
            return .completed
        }
        precondition(sent == [.closeWindow])
        precondition(interrupted == VehicleStowResult(completed: [.closeWindow], stoppedAt: .closeSunroof, reason: .interrupted))

        let cancelled = await Task { @MainActor in
            withUnsafeCurrentTask { $0?.cancel() }
            return await VehicleStowSequence.run(canContinue: { true }) { _ in
                preconditionFailure("A previously cancelled task must not dispatch a command")
            }
        }.value
        precondition(cancelled == VehicleStowResult(completed: [], stoppedAt: .closeWindow, reason: .interrupted))

        sent = []
        let sendCancelled = await VehicleStowSequence.run(canContinue: { true }) { command in
            sent.append(command)
            throw CancellationError()
        }
        precondition(sent == [.closeWindow])
        precondition(sendCancelled == VehicleStowResult(completed: [], stoppedAt: .closeWindow, reason: .notConfirmed(.unconfirmed)))

        verifyReceiptParsing()
        verifyDoorHistory()
        verifyAlreadyClosedReplies()
        sent = []
        let alreadyClosed = await VehicleStowSequence.run(canContinue: { true }) { command in
            sent.append(command)
            return command == .lock ? .completed : .alreadyClosed
        }
        precondition(sent == expected)
        precondition(alreadyClosed == VehicleStowResult(completed: expected, stoppedAt: nil, reason: nil,
                                                         alreadyClosed: [.closeWindow, .closeSunroof]))

        let lockNotConfirmed = await VehicleStowSequence.run(canContinue: { true }) { _ in .alreadyClosed }
        precondition(lockNotConfirmed == VehicleStowResult(completed: [.closeWindow, .closeSunroof], stoppedAt: .lock,
                                                           reason: .notConfirmed(.alreadyClosed),
                                                           alreadyClosed: [.closeWindow, .closeSunroof]))
        sent = []
        let interruptedAfterSkip = await VehicleStowSequence.run(canContinue: { sent.isEmpty }) { command in
            sent.append(command)
            return .alreadyClosed
        }
        precondition(sent == [.closeWindow])
        precondition(interruptedAfterSkip.stoppedAt == .closeSunroof)
        precondition(interruptedAfterSkip.reason == .interrupted)

        for (roofReceipt, shouldLock) in [
            (["taskID": "roof-7", "handleStatus": " completed "], true),
            (["taskID": "roof-previous", "handleStatus": "Completed"], false),
            (["taskID": "roof-7", "handleStatus": "Runing"], false),
            (["taskID": "roof-7", "handleStatus": "Timeout"], false)
        ] {
            var actual: [VehicleCommand] = []
            let result = await VehicleStowSequence.run(canContinue: { true }) { command in
                actual.append(command)
                guard command == .closeSunroof else { return .completed }
                let state = readReceipt(roofReceipt)
                if case .failed(let description) = state { throw NSError(domain: description ?? "失败", code: 1) }
                return state == .completed ? .completed : .unconfirmed
            }
            precondition(actual == (shouldLock ? expected : [.closeWindow, .closeSunroof]))
            precondition(result.stoppedAt == (shouldLock ? nil : .closeSunroof))
        }
        print("Vehicle stow order, already-closed handling, task correlation, rejection and interruption checks passed")
    }

    static func readReceipt(_ data: [String: Any], code: Any = 0) -> VehicleControlReceipt.State {
        VehicleControlReceipt.state(["code": code, "data": data], taskID: "roof-7",
                                    carID: "car-1", command: VehicleCommand.closeSunroof.rawValue)
    }

    static func verifyDoorHistory() {
        typealias History = VehicleOperationHistory
        let query: History.Row = ["tboxCmd": NSNull(), "cmdName": "查询车况", "handleStatus": "Timeout",
                                  "cmdSendTime": "2026-12-22 09:17:53.0", "handleStatusDesc": "未成功",
                                  "resultDesc": "车辆可能处于信号不稳定地区，激活车辆失败"]
        let unlock: History.Row = ["taskID": "door-7", "carId": "car-1", "tboxCmd": "UnlockDoor",
                                   "cmdSendTime": "2026-12-22 09:11:01.0", "handleStatus": "Completed"]
        let old: History.Row = ["cmdSendTime": "2026-11-11 20:49:47.0", "handleStatus": "Completed", "cmd": "LockDoor"]
        precondition(History.firstPage == 0)
        let rows = History.rows(["data": ["data": [old, query, unlock]]])!
        let entries = History.records(rows, carID: "car-1", limit: 20)
        precondition(entries.map(\.title) == ["查询车况", "解锁", "锁车"])
        precondition(entries[0].occurredAt == "2026-12-22 09:17:53" && entries[0].status == "超时")
        precondition(!entries[0].isSuccess && entries[0].detail == query["resultDesc"] as? String)
        precondition(History.records(Array(repeating: old, count: 25), carID: "car-1", limit: 99).count == 20)
        let sentAt = History.formatter().date(from: "2026-12-22 09:11:00")!
        func check(_ rows: [History.Row], _ command: VehicleCommand = .unlock) -> VehicleControlReceipt.State {
            VehicleControlReceipt.doorHistoryState(rows, taskID: "door-7", carID: "car-1",
                                                   command: command.rawValue, sentAt: sentAt)
        }
        func change(_ values: History.Row) -> History.Row { unlock.merging(values) { _, new in new } }
        precondition(check(rows) == .completed)
        let engine = VehicleCommand.startEngine.rawValue
        precondition(EngineReceiptPolicy.enabled(command: engine, scope: "a", selected: "a"))
        precondition(!EngineReceiptPolicy.enabled(command: engine, scope: "b", selected: "a"))
        precondition(!EngineReceiptPolicy.enabled(command: engine, scope: nil, selected: ""))
        precondition(!EngineReceiptPolicy.enabled(command: engine, scope: "a", selected: ""))
        precondition(!EngineReceiptPolicy.enabled(command: "CloseEngine", scope: "a", selected: "a"))
        precondition(EngineReceiptPolicy.waitSeconds(extended: false, pending: 16, stowRoof: false) == 20)
        precondition(EngineReceiptPolicy.waitSeconds(extended: true, pending: 0, stowRoof: false) == 20)
        precondition(EngineReceiptPolicy.waitSeconds(extended: true, pending: 16, stowRoof: false) == 90)
        precondition(EngineReceiptPolicy.waitSeconds(extended: false, pending: 1, stowRoof: true) == 30)
        let start: History.Row = ["task_id": "start-1", "tboxCmd": engine, "carId": "car-1",
                                  "cmdSendTime": "2026-12-22 09:11:00.0", "handleStatus": "Initialized"]
        func engineResult(_ changes: History.Row) -> VehicleControlReceipt.State {
            VehicleControlReceipt.engineState(["code": 0, "data": start.merging(changes) { _, new in new }],
                                              taskID: "start-1", carID: "car-1")
        }
        let accepted: History.Row = ["code": 0, "data": start]
        precondition(VehicleControlReceipt.engineTaskID(accepted, carID: "car-1") == "start-1")
        precondition(VehicleControlReceipt.dispatchedTaskID(accepted) == nil)
        precondition(VehicleControlReceipt.engineTaskID(["code":999, "data":start], carID: "car-1") == nil)
        precondition(VehicleControlReceipt.engineTaskID(["code":0, "taskId":"other", "data":start], carID:"car-1") == nil)
        precondition(engineResult([:]) == .pending)
        precondition(engineResult(["handleStatus":"RunFailure", "handleStatusDesc":"控制失败"]) == .failed(nil))
        precondition(engineResult(["handleStatus":"RunFailure", "handleStatusDesc":"控制失败", "reason":"机盖未关"]) == .failed("机盖未关"))
        precondition(engineResult(["handleStatus":"Completed"]) == .completed)
        for bad: History.Row in [["taskId":"other"], ["carId":"car-2"], ["car_id":"car-2"], ["cmd":"OpenAir"],
                                  ["tboxCmd":"LockDoor"], ["resultDesc":"控制失败"], ["task_id":NSNull()]] {
            precondition(engineResult(bad.merging(["handleStatus":"Completed"]) { _, new in new }) == .incompatible)
        }
        func engineHistory(_ items: [History.Row]) -> VehicleControlReceipt.State {
            VehicleControlReceipt.engineHistoryState(items, taskID: "start-1", carID: "car-1", sentAt: sentAt)
        }
        let denied = start.merging(["handleStatus":"RunFailure", "resultDesc":"未锁车"]) { _, new in new }
        precondition(engineHistory([denied]) == .failed("未锁车"))
        precondition(engineHistory([denied, denied]) == .incompatible)
        for key in ["task_id", "cmdSendTime", "tboxCmd"] {
            precondition(engineHistory([denied.filter { $0.key != key }]) == .incompatible)
        }
        precondition(engineHistory([denied.merging(["cmdSendTime":"2026-12-21 09:11:00"]) { _, new in new }]) == .incompatible)
        precondition(check([query, old]) == .incompatible)
        precondition(check([unlock, unlock]) == .incompatible)
        precondition(check([unlock], .lock) == .incompatible)
        precondition(check([change(["tboxCmd": "LockDoor"])], .lock) == .completed)
        precondition(check([change(["handleStatus": "Timeout", "resultDesc": "激活车辆失败"])]) == .timeout("激活车辆失败"))
        precondition(check([change(["handleStatus": "Running"])]) == .pending)
        precondition(check([change(["handleStatus": "RunFailure", "resultDesc": "车辆未熄火",
                                   "handleStatusDesc": "指令执行失败"])]) == .failed("车辆未熄火"))
        precondition(check([change(["handleStatus": "Offline", "resultDesc": "车辆未唤醒"])]) == .offline("车辆未唤醒"))
        for values: History.Row in [["cmd": "LockDoor"], ["carId": "car-2"], ["carID": "car-2"],
                                    ["resultDesc": "激活车辆失败"], ["taskId": "door-8"],
                                    ["tboxCmd": "QueryCarStatus"], ["cmdSendTime": "2026-11-11 20:49:47.0"],
                                    ["handleStatus": "Success"], ["cmdSendTime": NSNull()], ["tboxCmd": NSNull()]] {
            precondition(check([change(values)]) == .incompatible)
        }
        var noTask = unlock
        noTask.removeValue(forKey: "taskID")
        noTask["id"] = "door-7"
        precondition(check([noTask]) == .incompatible)
    }

    static func verifyReceiptParsing() {
        let id = VehicleControlReceipt.dispatchedTaskID
        precondition(id(["code": 0, "data": ["taskId": "roof-7"]]) == "roof-7")
        precondition(id(["code": 0, "data": ["taskID": "  roof-7  "]]) == "roof-7")
        precondition(id(["code": "0", "TaskId": "roof-7"]) == "roof-7")
        precondition(id(["code": 0, "data": ["taskId": Int64(9_007_199_254_740_993)]]) == "9007199254740993")
        precondition(id(["code": 0, "data": ["id": "unrelated"]]) == nil)
        precondition(id(["code": 0, "taskId": "roof-8", "data": ["taskID": "roof-7"]]) == nil)
        precondition(id(["code": false, "data": ["taskId": "roof-7"]]) == nil)
        precondition(id(["code": 0.11, "data": ["taskId": "roof-7"]]) == nil)
        for malformed: Any in [true, 12.4, " ", "0", NSNull()] {
            precondition(id(["code": 0, "data": ["taskId": malformed]]) == nil)
        }

        precondition(readReceipt(["handleStatus": "Completed"]) == .completed) // request itself is task-scoped
        precondition(readReceipt(["handleStatus": " completed ", "taskID": "roof-7",
                                  "carId": "car-1", "cmd": "CloseDormer"]) == .completed)
        precondition(readReceipt(["handleStatus": "Completed", "taskId": "roof-8"]) == .incompatible)
        precondition(readReceipt(["handleStatus": "Completed", "carId": "car-2"]) == .incompatible)
        precondition(readReceipt(["handleStatus": "Completed", "cmd": "CloseWindow"]) == .incompatible)
        precondition(readReceipt(["handleStatus": "Completed", "taskID": true]) == .incompatible)
        precondition(readReceipt(["handleStatus": "Completed"], code: false) == .incompatible)
        precondition(readReceipt(["handleCode": 0]) == .incompatible)
        precondition(readReceipt(["handleStatus": "Success"]) == .incompatible)
        precondition(readReceipt(["handleStatus": "Initialized"]) == .pending)
        precondition(readReceipt(["handleStatus": "Runing"]) == .pending)
        precondition(readReceipt(["handleStatus": "Timeout", "handleStatusDesc": "控制器响应超时"])
                     == .timeout("控制器响应超时"))
        precondition(readReceipt(["handleStatus": "RunFailure"]) == .failed(nil))
        typealias Receipt = VehicleControlReceipt
        let commands = VehicleCommand.allCases.filter { $0.requiresControlPIN }.map(\.rawValue) + ["photograph"]
        for command in commands {
            func receipt(_ fields: [String: Any]) -> Receipt.State {
                let data: [String: Any] = ["taskID": "task-3", "carId": "car-1", "tboxCmd": command,
                                            "handleStatus": "RunFailure", "handleStatusDesc": "指令执行失败"]
                return Receipt.state(["code": 0, "msg": "成功", "data": data.merging(fields) { _, new in new }],
                                     taskID: "task-3", carID: "car-1", command: command)
            }
            precondition(receipt(["resultDesc": "车门未关闭"]) == .failed("车门未关闭"))
            precondition(receipt(["resultDesc": "失败。", "reason": "车辆未熄火"]) == .failed("车辆未熄火"))
            precondition(receipt(["handleStatus": "Offline", "message": "唤醒失败"]) == .offline("唤醒失败"))
            precondition(receipt(["handleStatus": "Timeout", "resultDesc": "网络信号弱"]) == .timeout("网络信号弱"))
            precondition(receipt(["handleStatus": "Running", "resultDesc": "车门未关闭"]) == .pending)
            precondition(receipt(["tboxCmd": "QueryCarStatus", "resultDesc": "唤醒失败"]) == .incompatible)
            precondition(receipt(["taskID": "other", "resultDesc": "车门未关闭"]) == .incompatible)
            precondition(receipt(["carId": "car-2", "resultDesc": "车门未关闭"]) == .incompatible)
            precondition(receipt([:]) == .failed(nil))
        }
        precondition(Receipt.failureReason(["msg": "失败", "data": ["errorMsg": "车辆未熄火"]]) == "车辆未熄火")
        precondition(readReceipt(["handleStatus": "Failed", "handleCode": 0]) == .failed(nil))
    }

    static func verifyAlreadyClosedReplies() {
        let window = "车辆当前已处于关闭车窗状态"
        let roof = "车辆当前已处于关闭天窗状态"
        func dispatch(_ reply: [String: Any], for command: VehicleCommand) -> Bool {
            VehicleControlReceipt.dispatchConfirmsAlreadyClosed(reply, carID: "car-1", command: command.rawValue)
        }
        // Nonzero example code is only a fixture, not a guessed vehicle code.
        precondition(dispatch(["code": 10, "msg": window], for: .closeWindow))
        precondition(dispatch(["code": "10", "msg": " \(roof)。 "], for: .closeSunroof))
        precondition(!dispatch(["code": 0, "msg": window], for: .closeWindow))
        precondition(!dispatch(["msg": window], for: .closeWindow))
        precondition(!dispatch(["code": true, "msg": window], for: .closeWindow))
        precondition(!dispatch(["code": 10, "msg": window], for: .closeSunroof))
        precondition(!dispatch(["code": 10, "msg": window], for: .lock))
        precondition(!dispatch(["code": 10, "msg": "无法确认\(window)"], for: .closeWindow))
        precondition(!dispatch(["code": 10, "msg": window + "，请稍后再试"], for: .closeWindow))
        precondition(!dispatch(["code": 10, "msg": window, "carId": "car-2"], for: .closeWindow))
        precondition(!dispatch(["code": 10, "msg": window, "data": ["cmd": "OpenWindow"]], for: .closeWindow))

        precondition(readReceipt(["taskId": "roof-7", "handleStatus": "Failed", "handleStatusDesc": roof])
                     == .alreadyClosed(roof))
        precondition(readReceipt(["taskId": "roof-7", "handleStatus": "RunFailure", "resultDesc": roof])
                     == .alreadyClosed(roof))
        precondition(readReceipt(["taskId": "roof-8", "handleStatus": "Failed", "handleStatusDesc": roof])
                     == .incompatible)
        precondition(readReceipt(["handleStatus": "Timeout", "handleStatusDesc": roof]) == .timeout(roof))
        precondition(readReceipt(["handleStatus": "Runing", "handleStatusDesc": roof]) == .pending)
        precondition(readReceipt(["handleStatus": "Failed", "handleStatusDesc": roof, "resultDesc": "控制器响应超时"])
                     == .failed("控制器响应超时"))
    }
}
