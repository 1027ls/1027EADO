package cn.eado1027.track;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Bounded vehicle-log reader.  It mirrors the useful part of 小逸助手's
 * CarLog, but feeds only the parser and never stores or uploads raw log lines.
 */
public final class CarLog {
    public interface Listener {
        void onLine(String line);
        void onStatus(String status);
        void onFailure(String status, boolean retryable);
    }

    private static final String VEHICLE_REGEX = "(Power|power|ignition|Gear|gear|HVAC|hvac"
            + "|aircondition|climate|[Tt]emp|[Ff]an|[Ww]ind|空调|挡|大灯"
            + "|headlight|head_light|近光|远光|turn_|hazard|双闪|onDoorInfoChange|onWindowInfoChange|[Pp]rop[Ii]d"
            + "|29403429|mPropertyId|0[xX](15400505|1540050[aA]|15400510|15400514|21400[aA]3[68])|" + CarState.HAZARD_CHANGE_PREFIX + "|" + RearSensors.LOG_REGEX + ")";
    static final String NO_PERMISSION = "车辆日志未授权";
    private static final String REVERSE_REGEX =
            "(Current_Gear|Current_PowerStatus|0x11400400|" + CarState.HAZARD_CHANGE_PREFIX + ")";
    private final boolean reverseOnly, gearOnly;
    private final Context app;
    private final Listener listener;
    private final Object lock = new Object();
    private volatile Thread reader;
    private volatile boolean briefOnly;
    private Process process;

    public CarLog(Context context, Listener listener) {
        this(context, listener, false);
    }

    CarLog(Context context, Listener listener, boolean reverseOnly) {
        this(context, listener, reverseOnly, false);
    }

    static CarLog forGear(Context context, Listener listener) {
        return new CarLog(context, listener, false, true);
    }

    private CarLog(Context context, Listener listener, boolean reverseOnly, boolean gearOnly) {
        this.gearOnly = gearOnly;
        this.reverseOnly = reverseOnly;
        Context value = context.getApplicationContext();
        app = value == null ? context : value;
        this.listener = listener;
    }

    public boolean hasPermission() {
        if (Build.VERSION.SDK_INT < 16) return true;
        return app.checkCallingOrSelfPermission(Manifest.permission.READ_LOGS)
                == PackageManager.PERMISSION_GRANTED;
    }

    public void start() {
        synchronized (lock) {
            if (reader != null) return;
            Thread worker = new Thread(this::read, gearOnly ? "EADO-gear" : reverseOnly ? "EADO-reverse" : "EADO-car-log");
            worker.setDaemon(true);
            reader = worker;
            worker.start();
        }
    }

    public void stop() {
        Process child;
        synchronized (lock) {
            child = process;
            process = null;
            reader = null;
        }
        if (child != null) child.destroy();
    }

    public boolean isRunning() { return reader != null; }

    interface BeltRead { boolean active(); }

    static CarState.SetPointHistory recentDriverTemperature(FrontBelts front, BeltRead reader) {
        String filter = "--regex=15600503|358614275|mDriverTemp|mHvacWindLevel|ID_HVAC_FAN_SPEED_ACK";
        if (front != null && reader.active()) filter += "|29403429|Current_PowerStatus";
        CarState.SetPointHistory history = new CarState.SetPointHistory();
        String since = new SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)
                .format(new Date(System.currentTimeMillis() - CarState.SetPointHistory.WINDOW_MS));
        Process child = null;
        try {
            // Bounded startup read. Recover HVAC and front buckle values without replaying events.
            child = new ProcessBuilder("/system/bin/logcat", "-b", "main", "-t", since,
                    "-v", "time", "-v", "epoch", "-v", "uid",
                    filter, "-s",
                    "AirFlyPopWindow:D", "SystemUI:I", "DefHal#2.4.0801:I", "VehPropStore#2.4.0801:I")
                    .redirectErrorStream(true).start();
            try (BufferedReader input = new BufferedReader(new InputStreamReader(child.getInputStream()))) {
                String line;
                while ((line = input.readLine()) != null) {
                    RearAssist.Report report = RearAssist.Report.parse(line, System.currentTimeMillis());
                    if (report.brief.startsWith("D/AirFlyPopWindow(") || report.brief.startsWith("I/SystemUI(")) {
                        history.observe(report.brief, android.os.SystemClock.elapsedRealtimeNanos());
                        history.observePanelFan(report.brief, report.age);
                    } else if (front != null && reader.active()) front.history(report, android.os.SystemClock.elapsedRealtime());
                }
            }
            if (child.waitFor() == 0) return history;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (java.io.IOException | SecurityException ignored) {
            // Live updates remain available on builds without historical logs.
        } finally {
            if (child != null) child.destroy();
        }
        if (front != null) front.clear();
        return new CarState.SetPointHistory();
    }

    private void read() {
        Thread worker = Thread.currentThread();
        Process child = null;
        BufferedReader input = null;
        String failure = "车辆日志连接已结束";
        boolean retryable = true;
        try {
            if (!hasPermission()) {
                failure = NO_PERMISSION;
                retryable = false;
                return;
            }
            if (Build.VERSION.SDK_INT < 24) {
                failure = "系统不支持车辆日志筛选";
                retryable = false;
                return;
            }
            String since = new SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US).format(new Date());
            // Fixed command arguments: do not accept package/UI text as a shell command.
            // R reports must not wait behind the camera and radar stream.
            // Gear reports are in main. Keep this stream independent of system
            // buffer merging, vehicle-wide parsing and the reverse request worker.
            // The main-only lane uses logcat's tag filter. Avoid running a regex
            // over the camera burst on this path. Keep the other reader independent.
            ProcessBuilder command = gearOnly
                    ? new ProcessBuilder("/system/bin/logcat", "-b", "main", "-T", since)
                    : new ProcessBuilder("/system/bin/logcat", "-b", "main", "-b", "system",
                            "-T", since, "--regex=" + (reverseOnly ? REVERSE_REGEX : VEHICLE_REGEX));
            if (briefOnly) java.util.Collections.addAll(command.command(), "-v", "brief");
            else java.util.Collections.addAll(command.command(), "-v", "time", "-v", "epoch",
                    "-v", "uid", "-v", "printable");
            if (gearOnly) java.util.Collections.addAll(command.command(), "-s",
                    "DefHal#2.4.0801:I", "VehPropStore#2.4.0801:I");
            if (reverseOnly) java.util.Collections.addAll(command.command(), "-s",
                    "DefHal#2.4.0801:I", "VehPropStore#2.4.0801:I");
            child = command.redirectErrorStream(true).start();
            synchronized (lock) {
                if (reader != worker) return;
                process = child;
                if (listener != null) listener.onStatus("车机状态监听中");
            }
            input = new BufferedReader(new InputStreamReader(child.getInputStream(), "UTF-8"));
            String line;
            while (reader == worker && (line = input.readLine()) != null) {
                if (line.length() > 16384) continue;
                if (!briefOnly && (line.startsWith("Invalid parameter ") && line.contains("to -v")
                        || line.startsWith("logcat:") && (line.contains("format") || line.contains("-v")))) {
                    if (reverseOnly || gearOnly) {
                        failure = gearOnly ? "挡位日志缺少来源信息" : "倒挡日志缺少来源信息";
                        retryable = false;
                        break;
                    }
                    briefOnly = true;
                    failure = "原厂日志来源不可用，切回只读监听";
                    break;
                }
                String error = logcatError(line);
                if (error != null) {
                    failure = error;
                    retryable = false;
                    break;
                }
                if (gearOnly && !RearAssist.Report.relevant(line)) continue;
                synchronized (lock) {
                    if (reader != worker) break;
                    if (listener != null) listener.onLine(line);
                }
            }
        } catch (Exception unavailable) {
            failure = "车辆日志暂不可读取";
        } finally {
            if (child != null) child.destroy();
            if (input != null) try { input.close(); } catch (Exception ignored) { }
            synchronized (lock) {
                // A worker stopped by onPause must never clear its replacement.
                if (reader == worker) {
                    process = null;
                    reader = null;
                    if (listener != null) listener.onFailure(failure, retryable);
                }
            }
        }
    }

    private static String logcatError(String line) {
        if (!line.startsWith("logcat:") && !line.startsWith("Unrecognized")
                && !line.startsWith("unknown option") && !line.startsWith("Invalid regex")) return null;
        String error = line.toLowerCase(Locale.US);
        if (error.contains("permission denied") || error.contains("not permitted")) return NO_PERMISSION;
        if (error.contains("option") || error.contains("regex")) return "系统不支持车辆日志筛选";
        return null;
    }
}
