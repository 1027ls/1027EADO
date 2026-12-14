package cn.eado1027.track;

import android.Manifest;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.KeyEvent;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Explicit user bindings; no global media-key injection or original-event consumption from logs. */
public final class SteeringWheelController {
    public interface Host {
        boolean onSteeringWheelAction(SteeringWheelPolicy.Action action);
        /** Only a normal desktop/player window without a pending UI confirmation. */
        default boolean canHandleConfirmationKey() { return false; }
    }
    public interface Observer { void onSteeringWheelChanged(); }
    private final Context app;
    private final Host host;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final SharedPreferences prefs;
    private final SteeringWheelPolicy.Tracker tracker = new SteeringWheelPolicy.Tracker();
    private final Set<String> captured = new HashSet<String>();
    private final List<Observer> observers = new ArrayList<Observer>();
    private final Object readerLock = new Object();
    private volatile int generation;
    private volatile Process process;
    private boolean started, readerRunning;
    private int learningViews;
    private volatile String message = "进入桌面后可学习方向盘按键";
    private volatile SteeringWheelPolicy.KeyStroke lastKey;
    private SteeringWheelPolicy.KeyStroke lastCompletedKey;
    private static final String CENTER_DEFAULT_APPLIED = "center-play-pause-default-v2";

    public SteeringWheelController(Context context, Host host) {
        Context application = context.getApplicationContext();
        app = application == null ? context : application;
        this.host = host;
        prefs = app.getSharedPreferences("desktop-steering-v1", Context.MODE_PRIVATE);
        installCenterDefault();
    }
    public void start() { onMain(new Runnable() { @Override public void run() {
        started = true; refreshOnMain();
    }}); }
    public void stop() { onMain(new Runnable() { @Override public void run() {
        started = false; stopReader(); tracker.clear(); captured.clear();
        message = "方向盘监听已暂停"; changed();
    }}); }
    public void refresh() { onMain(new Runnable() { @Override public void run() {
        refreshOnMain();
    }}); }
    public String getMessage() { return message; }
    public boolean isListening() { return started; }
    public SteeringWheelPolicy.KeyStroke getLastKey() { return lastKey; }
    public SteeringWheelPolicy.KeyStroke getLastCompletedKey() { return lastCompletedKey; }
    /** Learning dialogs observe keys without executing their old bindings. */
    public void beginLearning() { requireMain(); if (learningViews++ == 0) cancelPendingPresses(); }
    public void endLearning() {
        requireMain(); learningViews = Math.max(0, learningViews - 1);
        if (learningViews == 0) cancelPendingPresses();
    }
    /** Host cancels an incomplete press when its window loses focus or pauses. */
    public void cancelPendingPresses() { requireMain(); tracker.clear(); captured.clear(); }
    public boolean hasLogPermission() {
        return app.checkCallingOrSelfPermission(Manifest.permission.READ_LOGS)
                == PackageManager.PERMISSION_GRANTED;
    }
    public void addObserver(Observer observer) {
        requireMain();
        if (observer != null && !observers.contains(observer)) observers.add(observer);
    }
    public void removeObserver(Observer observer) { requireMain(); observers.remove(observer); }
    public SteeringWheelPolicy.Action getBinding(String keyId, boolean longer) {
        String key = SteeringWheelPolicy.normalizeKey(keyId);
        if (key == null || SteeringWheelPolicy.isReserved(key)) return SteeringWheelPolicy.Action.NONE;
        try { return SteeringWheelPolicy.Action.valueOf(prefs.getString(bindingKey(key, longer), "NONE")); }
        catch (RuntimeException invalid) { return SteeringWheelPolicy.Action.NONE; }
    }
    public boolean setBinding(String keyId, boolean longer, SteeringWheelPolicy.Action action) {
        return saveBinding(keyId, longer, action, false);
    }
    /** Explicit learning associates this actual signal with the physical center key. */
    public boolean bindCenterPlayback(String keyId) {
        return saveBinding(keyId, false, SteeringWheelPolicy.Action.PLAY_PAUSE, true);
    }
    private boolean saveBinding(String keyId, boolean longer, SteeringWheelPolicy.Action action, boolean center) {
        requireMain();
        String key = SteeringWheelPolicy.normalizeKey(keyId);
        if (key == null || action == null) { report("请先识别一个方向盘按键"); return false; }
        if (SteeringWheelPolicy.isReserved(key)) {
            report("音量和静音保留原车处理"); return false;
        }
        try {
            SharedPreferences.Editor edit = prefs.edit();
            if (SteeringWheelPolicy.CENTER_OK_KEY.equals(key)) edit.putBoolean(CENTER_DEFAULT_APPLIED, true);
            if (center) edit.putBoolean("center-confirmation:" + key, true);
            if (action == SteeringWheelPolicy.Action.NONE) edit.remove(bindingKey(key, longer));
            else edit.putString(bindingKey(key, longer), action.name());
            if (!edit.commit()) { report("按键绑定未保存，请重试"); return false; }
        } catch (RuntimeException unavailable) { report("按键绑定未保存，请重试"); return false; }
        changed(); return true;
    }
    public boolean clearBinding(String keyId, boolean longer) {
        return setBinding(keyId, longer, SteeringWheelPolicy.Action.NONE);
    }
    public boolean clearBindings() {
        requireMain();
        try {
            if (!prefs.edit().clear().putBoolean(CENTER_DEFAULT_APPLIED, true).commit()) {
                report("按键绑定未清除，请重试"); return false;
            }
        } catch (RuntimeException unavailable) { report("按键绑定未清除，请重试"); return false; }
        tracker.clear(); captured.clear(); changed(); return true;
    }

    /** Root calls this from dispatchKeyEvent. Only explicitly bound, non-volume keys can be captured. */
    public boolean handleKeyEvent(KeyEvent event) {
        requireMain();
        if (!started || event == null) return false;
        int action = event.getAction();
        if (action != KeyEvent.ACTION_DOWN && action != KeyEvent.ACTION_UP) return false;
        String id = SteeringWheelPolicy.normalizeKey(Integer.toString(event.getKeyCode()));
        if (id == null) return false;
        if (learningViews == 0 && requiresConfirmation(id) && !confirmationAvailable()) {
            captured.remove(id);
            tracker.cancelPress(id);
            return false;
        }
        boolean bound = getBinding(id, false) != SteeringWheelPolicy.Action.NONE
                || getBinding(id, true) != SteeringWheelPolicy.Action.NONE;
        if (action == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0 && bound && learningViews == 0
                && !SteeringWheelPolicy.isReserved(id)) captured.add(id);
        boolean consume = captured.contains(id);
        int phase = event.isCanceled() ? SteeringWheelPolicy.CANCEL
                : action == KeyEvent.ACTION_DOWN ? SteeringWheelPolicy.DOWN : SteeringWheelPolicy.UP;
        SteeringWheelPolicy.Signal signal = SteeringWheelPolicy.standard(event.getKeyCode(), phase,
                event.isLongPress() || event.getRepeatCount() > 0);
        boolean handled = accept(signal, SteeringWheelPolicy.Source.STANDARD);
        if (phase == SteeringWheelPolicy.UP || phase == SteeringWheelPolicy.CANCEL) captured.remove(id);
        return !SteeringWheelPolicy.isReserved(id) && (consume || handled);
    }
    private boolean accept(SteeringWheelPolicy.Signal signal, SteeringWheelPolicy.Source source) {
        if (signal == null || !started) return false;
        long now = SystemClock.elapsedRealtime();
        if (learningViews == 0 && requiresConfirmation(signal.keyId) && !confirmationAvailable()) {
            tracker.cancelPress(signal.keyId);
            return false;
        }
        SteeringWheelPolicy.KeyStroke stroke = tracker.onSignal(signal, source, now);
        if (stroke != null) {
            lastCompletedKey = stroke;
            android.util.Log.i("EadoSteering", "key=" + stroke.keyId + " long=" + stroke.longPress + " source=" + source);
        }
        if (signal.phase != SteeringWheelPolicy.CANCEL
                && (signal.phase != SteeringWheelPolicy.UP || stroke != null)) {
            lastKey = stroke == null ? new SteeringWheelPolicy.KeyStroke(signal.keyId,
                    signal.longPress, source) : stroke;
            changed();
        }
        if (stroke == null) return false;
        if (learningViews > 0) return false;
        SteeringWheelPolicy.Action action = getBinding(stroke.keyId, stroke.longPress);
        if (action == SteeringWheelPolicy.Action.NONE || !tracker.allowDispatch(stroke, now)) return false;
        try {
            boolean handled = host != null && host.onSteeringWheelAction(action);
            android.util.Log.i("EadoSteering", "key=" + stroke.keyId + " action=" + action + " dispatched=" + handled);
            if (handled) return true;
        } catch (RuntimeException unavailable) { /* Keep a failed app action from crashing the desktop. */ }
        report("当前绑定动作暂不可用"); return false;
    }
    private boolean confirmationAvailable() {
        try { return host != null && host.canHandleConfirmationKey(); }
        catch (RuntimeException unavailable) { return false; }
    }
    private boolean requiresConfirmation(String key) {
        if (SteeringWheelPolicy.isConfirmationKey(key)) return true;
        try { return prefs.getBoolean("center-confirmation:" + key, false); }
        catch (RuntimeException unavailable) { return true; }
    }
    private void installCenterDefault() {
        try {
            if (prefs.getBoolean(CENTER_DEFAULT_APPLIED, false)) return;
            SharedPreferences.Editor edit = prefs.edit().putBoolean(CENTER_DEFAULT_APPLIED, true);
            String key = bindingKey(SteeringWheelPolicy.CENTER_OK_KEY, false);
            if (!prefs.contains(key)) edit.putString(key, SteeringWheelPolicy.Action.PLAY_PAUSE.name());
            if (!edit.commit()) message = "中间 OK 默认绑定未保存，请在设置中重试";
        } catch (RuntimeException unavailable) { message = "中间 OK 默认绑定未保存，请在设置中重试"; }
    }
    private void refreshOnMain() {
        if (!started) { message = "方向盘监听已暂停"; changed(); return; }
        if (!hasLogPermission()) {
            stopReader(); message = "可学习标准按键；车辆日志尚未授权";
        } else if (Build.VERSION.SDK_INT < 24) {
            stopReader(); message = "此系统使用标准按键学习，未读取车辆日志";
        } else if (!readerRunning) {
            startReader(); return;
        } else message = "标准按键与车辆日志监听中";
        changed();
    }
    private void startReader() {
        final int active;
        synchronized (readerLock) { active = ++generation; }
        final String since = new SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US).format(new Date());
        readerRunning = true; message = "正在准备方向盘监听"; changed();
        Thread reader = new Thread(new Runnable() { @Override public void run() {
            Process child = null; BufferedReader input = null;
            String failure = "车辆日志监听已结束；标准按键仍可学习";
            try {
                // Fixed arguments only. No log content or user binding is executable input.
                child = new ProcessBuilder("/system/bin/logcat", "-b", "main", "-b", "system",
                        "-v", "brief", "-T", since, "--regex=" + SteeringWheelPolicy.LOGCAT_REGEX)
                        .redirectErrorStream(true).start();
                synchronized (readerLock) {
                    if (generation != active) { child.destroy(); return; }
                    process = child;
                }
                main.post(new Runnable() { @Override public void run() {
                    if (generation == active && started) {
                        message = "标准按键与车辆日志监听中"; changed();
                    }
                }});
                input = new BufferedReader(new InputStreamReader(child.getInputStream(), "UTF-8"));
                String line;
                while (generation == active && (line = input.readLine()) != null) {
                    final SteeringWheelPolicy.Signal signal = SteeringWheelPolicy.parseLogLine(line);
                    if (signal != null) main.post(new Runnable() { @Override public void run() {
                        if (generation != active || !started) return;
                        if (!hasLogPermission()) {
                            stopReader(); message = "车辆日志尚未授权；标准按键仍可学习"; changed(); return;
                        }
                        accept(signal, SteeringWheelPolicy.Source.LOG);
                    }});
                    else if (line.startsWith("logcat:") || line.startsWith("Unrecognized")
                            || line.startsWith("unknown option")) {
                        failure = "车机不支持按键日志筛选；标准按键仍可学习"; break;
                    }
                    // A line is never saved, logged, sent to Host or retained after parsing.
                }
            } catch (Exception unavailable) {
                failure = "车辆日志暂不可读取；标准按键仍可学习";
            } finally {
                if (child != null) child.destroy();
                if (input != null) try { input.close(); } catch (Exception ignored) { }
                final String result = failure;
                main.post(new Runnable() { @Override public void run() {
                    if (generation != active) return;
                    process = null; readerRunning = false; message = result; changed();
                }});
            }
        }}, "EADO-steering-keys");
        reader.setDaemon(true); reader.start();
    }
    private void stopReader() {
        Process child;
        synchronized (readerLock) {
            generation++; readerRunning = false; child = process; process = null;
        }
        if (child != null) child.destroy();
    }
    private static String bindingKey(String id, boolean longer) { return "key:" + id + (longer ? ":L" : ":S"); }
    private void report(String text) { message = text; changed(); }
    private void changed() {
        for (Observer observer : new ArrayList<Observer>(observers)) observer.onSteeringWheelChanged();
    }
    private void onMain(Runnable action) {
        if (Looper.myLooper() == Looper.getMainLooper()) action.run(); else main.post(action);
    }
    private static void requireMain() {
        if (Looper.myLooper() != Looper.getMainLooper()) throw new IllegalStateException("Use the UI thread");
    }
}
