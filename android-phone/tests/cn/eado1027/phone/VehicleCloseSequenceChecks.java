package cn.eado1027.phone;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Deterministic JVM checks: fake clock and port, with no Android or network dependency. */
public final class VehicleCloseSequenceChecks {
    private static int checks;
    private static final char[] PIN = {'7', '3', '1', '9'};
    private interface Checked { void run() throws Exception; }
    private static void check(boolean value, String label) {
        checks++;
        if (!value) throw new AssertionError(label);
    }
    private static void fails(Checked action, Class<? extends IOException> type, String label) throws Exception {
        checks++;
        try { action.run(); }
        catch (IOException failure) {
            if (type.isInstance(failure)) return;
            throw new AssertionError(label + ": " + failure.getClass().getSimpleName());
        }
        throw new AssertionError(label);
    }
    private static final class Fake implements VehicleCloseSequence.Port {
        final List<String> sent = new ArrayList<>(), events = new ArrayList<>();
        final List<Long> pauses = new ArrayList<>();
        final Map<String, List<Object>> receipts = new HashMap<>();
        final Map<String, Integer> cursors = new HashMap<>();
        final Map<String, Object> dispatch = new HashMap<>();
        long time;
        boolean current = true, cancelOnPause, changeDuringReceipt;
        Runnable whenPending;
        Fake states(String task, Object... states) { receipts.put(task, Arrays.asList(states)); return this; }
        @Override public void requireCurrent() throws IOException {
            if (!current) throw new IOException("vehicle scope changed");
        }
        @Override public String send(String command, char[] pin) throws IOException {
            check(Arrays.equals(PIN, pin), "confirmed PIN reaches only the fake dispatch port");
            sent.add(command); events.add("send:" + command);
            Object result = dispatch.containsKey(command) ? dispatch.get(command) : "task-" + sent.size();
            if (result instanceof IOException) throw (IOException) result;
            return (String) result;
        }
        @Override public String receipt(String task) throws IOException {
            events.add("receipt:" + task);
            int index = cursors.containsKey(task) ? cursors.get(task) : 0;
            cursors.put(task, index + 1);
            List<Object> values = receipts.get(task);
            Object value = values == null || index >= values.size() ? "Pending" : values.get(index);
            if (value instanceof IOException) throw (IOException) value;
            if (changeDuringReceipt) current = false;
            if (!"Completed".equals(value) && !"Failed".equals(value) && whenPending != null) whenPending.run();
            return (String) value;
        }
        @Override public long now() { return time; }
        @Override public void pause(long millis) throws IOException {
            if (cancelOnPause) throw VehicleCloseSequence.cancelled();
            if (millis <= 0) throw new AssertionError("poll pause must progress fake clock");
            pauses.add(millis); time += millis;
        }
    }
    private static VehicleCloseSequence.Snapshot run(VehicleCloseSequence sequence, Fake port) throws IOException {
        return sequence.run(port, PIN.clone(), value -> {});
    }
    public static String run() throws Exception {
        checks = 0;
        completedOrder(); pendingGate(); terminalFailure(); missingTasks(); duplicateTask(); timeoutAndUnknownStates();
        transportFailures(); cancellation(); changedScope(); invalidPIN();
        return checks + " close sequence checks passed (offline fake port and clock)";
    }
    public static void main(String[] args) throws Exception { System.out.println(run()); }

    private static void completedOrder() throws Exception {
        VehicleCloseSequence sequence = new VehicleCloseSequence();
        Fake port = new Fake().states("task-1", "Completed").states("task-2", "Completed").states("task-3", "Completed");
        List<VehicleCloseSequence.Snapshot> progress = new ArrayList<>();
        VehicleCloseSequence.Snapshot result = sequence.run(port, PIN.clone(), progress::add);
        check(port.sent.equals(Arrays.asList("CloseWindow", "CloseDormer", "LockDoor")), "fixed window, roof, lock command order");
        check(port.events.equals(Arrays.asList("send:CloseWindow", "receipt:task-1", "send:CloseDormer",
                "receipt:task-2", "send:LockDoor", "receipt:task-3")), "each next dispatch follows its predecessor's own completed receipt");
        check(result.complete() && result.completed == 3 && "completed".equals(result.state), "all three confirmed steps complete the routine");
        check(progress.size() == 9 && progress.get(1).taskId.equals("task-1") && progress.get(4).taskId.equals("task-2"), "listener preserves the currently awaited task");
        check(result.display().contains("3. 锁车 · 已完成") && result.display().contains("一键收车完成"), "success display represents confirmed steps");
    }
    private static void pendingGate() throws Exception {
        VehicleCloseSequence sequence = new VehicleCloseSequence();
        Fake port = new Fake().states("task-1", "Pending", "Runing", "Completed")
                .states("task-2", "Pending", "Completed").states("task-3", "Completed");
        port.whenPending = () -> {
            check(port.sent.size() == (port.sent.contains("CloseDormer") ? 2 : 1), "pending receipt never dispatches the next step");
            check(!port.sent.contains("LockDoor"), "lock stays unsent while either closing step is pending");
        };
        check(run(sequence, port).complete(), "pending states may resolve without resending a command");
        check(port.sent.size() == 3 && port.pauses.size() == 3, "polling repeats reads and does not replay dispatches");
    }
    private static void terminalFailure() throws Exception {
        VehicleCloseSequence sequence = new VehicleCloseSequence();
        Fake port = new Fake().states("task-1", "Completed").states("task-2", "Failed");
        VehicleCloseSequence.Snapshot result = run(sequence, port);
        check(port.sent.equals(Arrays.asList("CloseWindow", "CloseDormer")), "failed roof never proceeds to lock");
        check(result.completed == 1 && result.step == 1 && "failed".equals(result.state), "failure keeps the earlier completed step");
        check(result.display().contains("2. 关天窗 · 执行失败") && result.display().contains("3. 锁车 · 未发送"), "failure display distinguishes failed and unsent work");
    }
    private static void missingTasks() throws Exception {
        for (String missing : new String[]{null, "", "   "}) {
            VehicleCloseSequence sequence = new VehicleCloseSequence();
            Fake port = new Fake(); port.dispatch.put("CloseWindow", missing);
            VehicleCloseSequence.Snapshot result = run(sequence, port);
            check(port.sent.size() == 1 && port.events.size() == 1, "missing task stops before any receipt or later dispatch");
            check(result.completed == 0 && "unconfirmed".equals(result.state), "accepted response without task is not completion");
        }
    }
    private static void duplicateTask() throws Exception {
        VehicleCloseSequence sequence = new VehicleCloseSequence();
        Fake port = new Fake().states("task-1", "Completed");
        port.dispatch.put("CloseDormer", "task-1");
        VehicleCloseSequence.Snapshot result = run(sequence, port);
        check(port.sent.equals(Arrays.asList("CloseWindow", "CloseDormer")), "duplicate second-step task never dispatches LockDoor");
        check(port.events.equals(Arrays.asList("send:CloseWindow", "receipt:task-1", "send:CloseDormer")),
                "duplicate task is not polled or replayed as a new roof result");
        check(result.completed == 1 && result.step == 1 && "unconfirmed".equals(result.state),
                "duplicate task preserves only the confirmed first step");
        check("task-1".equals(result.taskId) && result.display().contains("3. 锁车 · 未发送"),
                "duplicate task remains available for a separate read and leaves lock unsent");
    }
    private static void timeoutAndUnknownStates() throws Exception {
        for (String state : new String[]{"Pending", "completed", "AlreadyClosed", ""}) {
            VehicleCloseSequence sequence = new VehicleCloseSequence();
            Fake port = new Fake().states("task-1", state);
            VehicleCloseSequence.Snapshot result = run(sequence, port);
            check(port.sent.equals(Arrays.asList("CloseWindow")), "timeout or nonexact state stops remaining commands");
            check(!result.complete() && result.completed == 0 && "unconfirmed".equals(result.state), "only exact Completed advances the routine");
            check("task-1".equals(result.taskId) && !result.reason.isEmpty(), "timeout retains task for a separate read");
            check(port.time == VehicleCloseSequence.RECEIPT_TIMEOUT_MS, "fake clock reaches bounded receipt timeout without waiting in real time");
        }
    }
    private static void transportFailures() throws Exception {
        VehicleCloseSequence sendSequence = new VehicleCloseSequence();
        Fake send = new Fake(); send.dispatch.put("CloseWindow", new IOException("ambiguous write"));
        fails(() -> run(sendSequence, send), IOException.class, "dispatch IOException is propagated");
        check(send.sent.size() == 1 && send.events.size() == 1, "ambiguous write is not retried and later work stays unsent");
        check("unconfirmed".equals(sendSequence.snapshot().state), "ambiguous dispatch stays unconfirmed");
        VehicleCloseSequence readSequence = new VehicleCloseSequence();
        Fake read = new Fake().states("task-1", new IOException("receipt unavailable"));
        fails(() -> run(readSequence, read), IOException.class, "receipt IOException is propagated");
        check(read.sent.size() == 1 && read.events.size() == 2, "receipt failure does not retry or advance");
        check("task-1".equals(readSequence.snapshot().taskId), "receipt failure keeps the dispatched task id");
    }
    private static void cancellation() throws Exception {
        VehicleCloseSequence sequence = new VehicleCloseSequence();
        Fake port = new Fake().states("task-1", "Pending"); port.cancelOnPause = true;
        fails(() -> run(sequence, port), InterruptedIOException.class, "cancellation interrupts polling");
        check(port.sent.equals(Arrays.asList("CloseWindow")), "cancellation never sends roof or lock");
        check(sequence.snapshot().display().contains("3. 锁车 · 未发送"), "cancelled routine keeps later work unsent");
    }
    private static void changedScope() throws Exception {
        VehicleCloseSequence before = new VehicleCloseSequence(); Fake stale = new Fake(); stale.current = false;
        fails(() -> run(before, stale), IOException.class, "stale scope before start rejected");
        check(stale.sent.isEmpty(), "stale scope dispatches nothing");
        VehicleCloseSequence during = new VehicleCloseSequence();
        Fake receipt = new Fake().states("task-1", "Completed"); receipt.changeDuringReceipt = true;
        fails(() -> run(during, receipt), IOException.class, "scope change while reading receipt rejected");
        check(receipt.sent.size() == 1 && during.snapshot().completed == 0, "old-scope completed receipt cannot advance or confirm the new scope");
        VehicleCloseSequence between = new VehicleCloseSequence(); Fake port = new Fake().states("task-1", "Completed");
        fails(() -> between.run(port, PIN.clone(), value -> {
            if (value.completed == 1) port.current = false;
        }), IOException.class, "scope change between steps rejected");
        check(port.sent.equals(Arrays.asList("CloseWindow")) && between.snapshot().completed == 1, "between-step scope change keeps completion but stops subsequent dispatch");
    }
    private static void invalidPIN() throws Exception {
        for (char[] pin : new char[][]{null, {}, {'1', '2', '3'}, {'1', 'x', '3', '4'}, "1234567890123".toCharArray()}) {
            VehicleCloseSequence sequence = new VehicleCloseSequence(); Fake port = new Fake();
            fails(() -> sequence.run(port, pin, value -> {}), IOException.class, "invalid PIN rejected locally");
            check(port.sent.isEmpty(), "invalid PIN never reaches dispatch");
        }
    }
}
