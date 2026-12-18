package cn.eado1027.track;

import android.content.ContentResolver;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.ContentObserver;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Desktop-facing event engine.  CarLog supplies lines, CarState turns them
 * into a stable snapshot, and Events supplies the user-facing label.
 */
public final class Engine {
    public interface Listener {
        void onState(CarState.Snapshot state);
        void onEvent(Events.Event event, CarState.Snapshot state);
        void onStatus(String status);
        void onReverseEntered();
    }

    private static volatile Engine instance;
    private static final String TAG = "EadoVehicleEvents";
    private static final long RECONNECT_DELAY_MS = 1_000L;
    private static final long RECONNECT_MAX_MS = 30_000L;
    private static final long STABLE_READER_MS = 30_000L;
    private static final long AC_ADJUSTMENT_SETTLE_MS = 200L;
    private static final long AC_SWITCH_SETTLE_MS = 700L;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final CarState state = new CarState();
    private final Context app;
    private final SharedPreferences preferences;
    private final RearAssist rear = new RearAssist();
    private final VehicleHazardReader hazardReader = new VehicleHazardReader();
    private final RearSensors sensors = new RearSensors();
    private final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<Listener>();
    private final CarLog log;
    private final ContentResolver settings;
    private boolean observingHeadlights;
    // Accessed under the CarState monitor together with the state it protects.
    private boolean vehicleHeadlightKnown;
    private final ContentObserver headlightObserver = new ContentObserver(main) {
        @Override public void onChange(boolean selfChange) { readVehicleHeadlights(); }
        @Override public void onChange(boolean selfChange, Uri uri) { readVehicleHeadlights(); }
    };
    private volatile boolean listening;
    private volatile int generation;
    private long reconnectDelay = RECONNECT_DELAY_MS;
    private long readerStartedAt;
    private volatile String status = "车机状态待获取";
    private long lastSpeedWarning;
    private long lastAcSwitchAt = -1L;
    private CarState.Update pendingAcFan, pendingAcTemperature;
    private CarState.Update pendingGear;
    private final Runnable flushAcAdjustments = this::flushAcAdjustments;
    private final Runnable flushGear = this::flushGear;
    private final Runnable reconnect = this::reconnectReader;

    public static Engine get(Context context) {
        Engine value = instance;
        if (value == null) synchronized (Engine.class) {
            value = instance;
            if (value == null) { value = new Engine(context); instance = value; }
        }
        return value;
    }

    private Engine(Context context) {
        Context application = context.getApplicationContext();
        app = application == null ? context : application;
        preferences = LauncherPreferences.prefs(app);
        settings = app.getContentResolver();
        log = new CarLog(context, new CarLog.Listener() {
            @Override public void onLine(String line) { consume(line); }
            @Override public void onStatus(String value) {
                Log.i(TAG, value);
                publishStatus(value);
            }
            @Override public void onFailure(String value, boolean retryable) { readerFailed(value, retryable); }
        });
    }

    public void addListener(Listener listener) { if (listener != null) listeners.addIfAbsent(listener); }
    public void removeListener(Listener listener) { if (listener != null) listeners.remove(listener); }
    public CarState.Snapshot snapshot() { return state.snapshot(); }
    public String status() { return status; }
    public boolean isRunning() { return listening && log.isRunning(); }

    public void start() {
        if (listening) return;
        listening = true;
        generation++;
        reconnectDelay = RECONNECT_DELAY_MS;
        startObservingHeadlights();
        if (!log.hasPermission()) {
            Log.w(TAG, CarLog.NO_PERMISSION);
            publishStatus(CarLog.NO_PERMISSION);
            return;
        }
        publishStatus("正在准备车辆日志监听");
        hazardReader.start(app);
        startReader();
    }

    public void stop() {
        listening = false;
        generation++;
        stopObservingHeadlights();
        main.removeCallbacks(reconnect);
        clearAcAdjustments();
        main.removeCallbacks(flushGear);
        pendingGear = null;
        lastAcSwitchAt = -1L;
        log.stop();
        hazardReader.stop();
        resetRear();
    }

    private void resetRear() {
        synchronized (state) {
            state.resetSession();
            rear.reset();
            sensors.reset();
        }
    }

    private void startObservingHeadlights() {
        if (!DesktopFullscreen.hasVehicleBar() || observingHeadlights) return;
        try {
            settings.registerContentObserver(
                    Settings.System.getUriFor(ThemePolicy.CHANGAN_CAR_MODE_KEY), false, headlightObserver);
            observingHeadlights = true;
        } catch (RuntimeException unavailable) {
            Log.w(TAG, "车辆大灯状态暂不可监听");
            return;
        }
        readVehicleHeadlights();
    }

    private void stopObservingHeadlights() {
        if (!observingHeadlights) return;
        observingHeadlights = false;
        synchronized (state) {
            vehicleHeadlightKnown = false;
        }
        try { settings.unregisterContentObserver(headlightObserver); }
        catch (RuntimeException ignored) { }
    }

    private void readVehicleHeadlights() {
        if (!listening || !observingHeadlights) return;
        int mode;
        try { mode = Settings.System.getInt(settings, ThemePolicy.CHANGAN_CAR_MODE_KEY, -1); }
        catch (RuntimeException unavailable) { return; }
        ThemePolicy.VehicleState result = ThemePolicy.fromChanganCarMode(mode);
        if (result == ThemePolicy.VehicleState.UNKNOWN) return;

        CarState.Update update;
        synchronized (state) {
            boolean notify = vehicleHeadlightKnown;
            vehicleHeadlightKnown = true;
            update = state.setHeadlightFromVehicle(result == ThemePolicy.VehicleState.NIGHT, notify);
            if (!notify) Log.i(TAG, "车辆大灯状态来源 car_mode");
        }
        dispatchUpdate(update, generation);
    }

    private void readerFailed(String value, boolean retryable) {
        resetRear();
        int currentGeneration = generation;
        main.post(() -> {
            if (!listening || generation != currentGeneration || log.isRunning()) return;
            main.removeCallbacks(flushGear);
            pendingGear = null;
            Log.w(TAG, value);
            if (!retryable || !log.hasPermission()) {
                publishStatus(value);
                return;
            }
            if (SystemClock.elapsedRealtime() - readerStartedAt >= STABLE_READER_MS) {
                reconnectDelay = RECONNECT_DELAY_MS;
            }
            long delay = reconnectDelay;
            reconnectDelay = Math.min(RECONNECT_MAX_MS, delay * 2);
            publishStatus("车辆日志连接中断，正在重连");
            main.removeCallbacks(reconnect);
            main.postDelayed(reconnect, delay);
        });
    }

    private void reconnectReader() {
        if (!listening || log.isRunning()) return;
        if (!log.hasPermission()) {
            publishStatus(CarLog.NO_PERMISSION);
            return;
        }
        startReader();
    }

    private void startReader() {
        resetRear();
        readerStartedAt = SystemClock.elapsedRealtime();
        log.start();
    }

    private void consume(String line) {
        if (!listening) return;
        int currentGeneration = generation;
        RearAssist.Report source = RearAssist.Report.parse(line, System.currentTimeMillis());
        line = source.brief;
        CarState.Update update;
        synchronized (state) {
            if (!listening || generation != currentGeneration) return;
            long now = SystemClock.elapsedRealtime();
            if (line.startsWith("I/EvsService(")
                    || (line.startsWith("I/Ps-Ver@230625(") && line.contains("0x21703406"))) {
                boolean active = sensors.avmActive(now);
                if (line.startsWith("I/Ps-Ver@230625(")) sensors.setReverse(rear.inReverse(now));
                sensors.observe(now, line);
                if (!active && sensors.avmActive(now)) clearCameraOverlay(currentGeneration);
                return;
            }
            update = state.apply(line, !vehicleHeadlightKnown);
            if (update != null && (update.stockGearReport || update.hazardReport || update.powerReport
                    || source.nativeSignal())) {
                boolean reversing = rear.inReverse(now);
                if (rear.observe(now, update, source, hazardReader.available(rear.switchUnknown()))) {
                    RearAssist.Shift entry = rear.pending();
                    ReverseFlashController.State grant = ReverseFlashController.get(app).state();
                    main.postDelayed(() -> confirmReverse(currentGeneration, entry, grant), RearAssist.SETTLE_MS);
                }
                boolean active = rear.inReverse(now);
                sensors.setReverse(active);
                if (!reversing && active) {
                    Log.i("EadoReverse", "进入倒挡 " + rear.result());
                    clearCameraOverlay(currentGeneration);
                }
            }
        }
        dispatchUpdate(update, currentGeneration);
    }

    // Independent of text, speech preferences and the voice queue. Never block the log reader.
    private void confirmReverse(int session, RearAssist.Shift entry, ReverseFlashController.State grant) {
        if (Build.VERSION.SDK_INT < 24 || !isRunning() || generation != session
                || entry == null || rear.pending() != entry) return;
        if (entry.readSwitch) {
            hazardReader.read(on -> main.post(() -> finishReverse(session, entry, grant, on)));
        } else finishReverse(session, entry, grant, null);
    }

    private void finishReverse(int session, RearAssist.Shift entry, ReverseFlashController.State grant, Boolean on) {
        if (!isRunning() || generation != session) return;
        if (!rear.confirm(SystemClock.elapsedRealtime(), entry, on)) {
            Log.i("EadoReverse", "已跳过 " + rear.result());
            return;
        }
        ReverseFlashController controller = ReverseFlashController.get(app);
        if (grant != controller.state() || !grant.enabled || grant.busy) {
            Log.i("EadoReverse", "未开启联动、授权变化或服务忙");
            return;
        }
        controller.onReverse(() -> isRunning() && generation == session
                && rear.valid(SystemClock.elapsedRealtime(), entry));
    }

    String reverseStatus() {
        return !isRunning() ? status : "最近倒挡 · " + rear.result();
    }

    private void clearCameraOverlay(int session) {
        main.post(() -> {
            if (!listening || generation != session || !cameraOverlayBlocked()) return;
            for (Listener listener : listeners) {
                try { listener.onReverseEntered(); }
                catch (RuntimeException failure) { Log.w(TAG, "camera listener failed", failure); }
            }
        });
    }

    String rearObservation() {
        if (!isRunning()) return listening ? status : "车辆日志监听已停止";
        long now = SystemClock.elapsedRealtime();
        return rear.observation(now) + "\n" + sensors.summary(now);
    }

    boolean cameraOverlayBlocked() {
        long now = SystemClock.elapsedRealtime();
        return rear.inReverse(now) || sensors.avmActive(now);
    }

    void clearRearTarget() { rear.clearTarget(); }

    boolean rearWarningCurrent() {
        return isRunning() && rear.warningCurrent(SystemClock.elapsedRealtime());
    }

    // In-process input for a verified target provider only. No broadcast, log estimate
    // or synthetic input is connected to this entry point in the production app.
    void onRearTarget(RearProximity.Frame frame) {
        int session = generation;
        if (!isRunning()) return;
        long now = SystemClock.elapsedRealtime();
        RearProximity.Result result = rear.onTarget(now, frame,
                preferences.getBoolean(RearAssist.DRIVE_PREF, true),
                preferences.getBoolean(RearAssist.QUEUE_PREF, true));
        if (result != RearProximity.Result.WARN) return;
        main.post(() -> {
            if (session != generation || !rearWarningCurrent()
                    || SystemClock.elapsedRealtime() - now > RearProximity.FRESH_MS) return;
            CarState.Snapshot current = state.snapshot();
            emitVehicleUpdate(new CarState.Update(current, current, Events.get("rear_close")));
        });
    }

    private void dispatchUpdate(CarState.Update update, int currentGeneration) {
        if (update == null || update.events.isEmpty()) return;
        main.post(() -> {
            if (!listening || generation != currentGeneration) return;
            for (Events.Event event : update.events) {
                if (event != null) {
                    dispatchOrCollectUpdate(new CarState.Update(update.before, update.after, event));
                }
            }
        });
    }

    private void dispatchOrCollectUpdate(CarState.Update update) {
        if (Events.G_GEAR.equals(update.event.group)) {
            pendingGear = update;
            main.removeCallbacks(flushGear);
            main.postDelayed(flushGear, RearAssist.SETTLE_MS);
            return;
        }
        String key = update.event.key;
        long now = SystemClock.elapsedRealtime();
        if ("ac_on".equals(key) || "ac_off".equals(key)) {
            clearAcAdjustments();
            lastAcSwitchAt = now;
        } else if ("ac_temp".equals(key) || "ac_fan".equals(key)) {
            if ("ac_fan".equals(key) && lastAcSwitchAt >= 0 && now - lastAcSwitchAt < AC_SWITCH_SETTLE_MS) return;
            if ("ac_temp".equals(key)) pendingAcTemperature = update;
            else pendingAcFan = update;
            main.removeCallbacks(flushAcAdjustments);
            main.postDelayed(flushAcAdjustments, AC_ADJUSTMENT_SETTLE_MS);
            return;
        }
        emitVehicleUpdate(update);
    }

    private void flushGear() {
        CarState.Update shift = pendingGear;
        pendingGear = null;
        if (!listening || shift == null) return;
        CarState.Snapshot latest = state.snapshot();
        if (shift.after.gear != null && shift.after.gear.equals(latest.gear)) {
            emitVehicleUpdate(new CarState.Update(shift.before, latest, shift.event));
        }
    }

    private void clearAcAdjustments() {
        main.removeCallbacks(flushAcAdjustments);
        pendingAcFan = pendingAcTemperature = null;
    }

    private void flushAcAdjustments() {
        CarState.Update fan = pendingAcFan;
        CarState.Update temperature = pendingAcTemperature;
        clearAcAdjustments();
        if (!listening) return;
        if (temperature != null) emitVehicleUpdate(temperature);
        if (fan != null) emitVehicleUpdate(fan);
    }

    private void emitVehicleUpdate(CarState.Update update) {
        Log.i(TAG, "event=" + update.event.key);
        for (Listener listener : listeners) {
            try { listener.onState(update.after); listener.onEvent(update.event, update.after); }
            catch (RuntimeException failure) {
                Log.w(TAG, "vehicle listener failed event=" + update.event.key, failure);
            }
        }
    }

    private void publishStatus(final String value) {
        status = value == null ? "车机状态待获取" : value;
        main.post(new Runnable() {
            @Override public void run() {
                for (Listener listener : listeners) {
                    try { listener.onStatus(status); } catch (RuntimeException ignored) { }
                }
            }
        });
    }

    /** Called by the accessibility bridge when Amap renders its speeding warning. */
    public void onAmapSpeeding(String detail) {
        long now = android.os.SystemClock.elapsedRealtime();
        if (now - lastSpeedWarning < 5000L) return;
        lastSpeedWarning = now;
        final Events.Event event = Events.get("speed_warn");
        if (event == null) return;
        final CarState.Snapshot snapshot = state.snapshot();
        publishStatus(event.label + (detail == null || detail.trim().isEmpty() ? "" : " · " + detail.trim()));
        main.post(new Runnable() {
            @Override public void run() {
                for (Listener listener : listeners) {
                    try { listener.onEvent(event, snapshot); } catch (RuntimeException ignored) { }
                }
            }
        });
    }

    public static void onAmapSpeedingFromSvc(Context context, List<String> text) {
        if (text == null) return;
        for (String value : new ArrayList<String>(text)) {
            if (value != null && value.contains("超速")) {
                get(context).onAmapSpeeding(value);
                return;
            }
        }
    }

    /** Compatibility hook for code imported from the original helper. */
    public static void addLog(String ignored) { }
}
