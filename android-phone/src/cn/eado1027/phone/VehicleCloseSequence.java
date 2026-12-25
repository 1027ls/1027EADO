package cn.eado1027.phone;

import java.io.IOException;
import java.io.InterruptedIOException;

/** One explicit confirmation, three ordered commands. A later step needs an exact completed receipt. */
final class VehicleCloseSequence {
    static final String[] COMMANDS = {"CloseWindow", "CloseDormer", "LockDoor"};
    static final String[] LABELS = {"关车窗", "关天窗", "锁车"};
    static final long RECEIPT_TIMEOUT_MS = 45_000, POLL_MS = 2_000;
    interface Port {
        void requireCurrent() throws IOException;
        String send(String command, char[] pin) throws IOException;
        String receipt(String taskId) throws IOException;
        long now();
        void pause(long millis) throws IOException;
    }
    interface Listener { void changed(Snapshot value); }
    static final class Snapshot {
        final int completed, step;
        final String state, taskId, reason;
        Snapshot(int completed, int step, String state, String taskId, String reason) {
            this.completed = completed; this.step = step; this.state = state;
            this.taskId = taskId; this.reason = reason;
        }
        boolean complete() { return completed == 3; }
        String display() {
            StringBuilder text = new StringBuilder();
            for (int i = 0; i < LABELS.length; i++) {
                if (i > 0) text.append('\n');
                text.append(i + 1).append(". ").append(LABELS[i]).append(" · ");
                if (i < completed) text.append("已完成");
                else if (i == step && "sending".equals(state)) text.append("正在发送");
                else if (i == step && "waiting".equals(state)) text.append("等待车辆回执");
                else if (i == step && "failed".equals(state)) text.append("执行失败");
                else if (i == step && "unconfirmed".equals(state)) text.append("执行未确认");
                else text.append("未发送");
            }
            if (complete()) text.append("\n一键收车完成。");
            else if (!reason.isEmpty()) text.append("\n已停止后续操作：").append(reason);
            return text.toString();
        }
    }
    private Snapshot snapshot = new Snapshot(0, -1, "idle", "", "");
    Snapshot snapshot() { return snapshot; }
    private void publish(int completed, int step, String state, String task, String reason, Listener listener) {
        snapshot = new Snapshot(completed, step, state, task, reason);
        listener.changed(snapshot);
    }
    Snapshot run(Port port, char[] pin, Listener listener) throws IOException {
        if (pin == null || pin.length < 4 || pin.length > 12) throw new IOException("请输入车辆控制 PIN");
        for (char digit : pin) if (digit < '0' || digit > '9') throw new IOException("请输入车辆控制 PIN");
        java.util.Set<String> dispatchedTasks = new java.util.HashSet<>();
        try {
            for (int step = 0; step < COMMANDS.length; step++) {
                port.requireCurrent();
                publish(step, step, "sending", "", "", listener);
                String task;
                try { task = port.send(COMMANDS[step], pin); }
                catch (AlreadyClosed closed) {
                    if (step >= 2) throw closed;
                    port.requireCurrent();
                    publish(step + 1, step, "completed", "", "", listener);
                    continue;
                }
                if (task == null || task.trim().isEmpty()) {
                    publish(step, step, "unconfirmed", "", "服务未返回本次任务编号。", listener);
                    return snapshot;
                }
                if (!dispatchedTasks.add(task)) {
                    publish(step, step, "unconfirmed", task, "服务返回重复任务编号，无法确认本步结果。", listener); return snapshot;
                }
                publish(step, step, "waiting", task, "", listener);
                long deadline = port.now() + RECEIPT_TIMEOUT_MS;
                for (;;) {
                    port.requireCurrent();
                    String state = port.receipt(task);
                    port.requireCurrent();
                    if ("Completed".equals(state) || step < 2 && "VerifiedClosed".equals(state)) {
                        publish(step + 1, step, "completed", "", "", listener); break;
                    }
                    if ("Failed".equals(state)) {
                        publish(step, step, "failed", "", "车辆返回执行失败。", listener); return snapshot;
                    }
                    if (port.now() >= deadline) {
                        publish(step, step, "unconfirmed", task, "45 秒内未取得完成回执，可单独查询本步结果。", listener); return snapshot;
                    }
                    port.pause(Math.min(POLL_MS, Math.max(1, deadline - port.now())));
                }
            }
            return snapshot;
        } catch (Rejected e) {
            publish(snapshot.completed, snapshot.step, "failed", "", e.getMessage(), listener);
            return snapshot;
        } catch (IOException failure) {
            String reason = failure.getMessage() == null ? "请求未完成，请核对车辆状态。" : failure.getMessage();
            String state = "sending".equals(snapshot.state) || "waiting".equals(snapshot.state)
                    ? "unconfirmed" : "stopped";
            publish(snapshot.completed, snapshot.step, state, snapshot.taskId, reason, listener);
            throw failure;
        }
    }
    static final class Rejected extends IOException {
        Rejected(String notice) { super(notice); }
    }
    static final class AlreadyClosed extends IOException {
        AlreadyClosed(String cmd) { super("CloseWindow".equals(cmd) ? "车窗已关闭" : "天窗已关闭"); }
    }
    static IOException cancelled() { return new InterruptedIOException("已取消剩余收车操作，请核对车辆状态。"); }
}
