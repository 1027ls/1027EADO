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
        default void onBeltsCleared() { }
        default void onDoorsCleared() { }
    }

    final DriveInstruments instruments = new DriveInstruments(DesktopStartupController.vehicleProfile());
    private static volatile Engine instance;
    private static final String TAG = "EadoVehicleEvents";
    private static final long RECONNECT_DELAY_MS = 1_000L;
    private static final long RECONNECT_MAX_MS = 30_000L;
    private static final long STABLE_READER_MS = 30_000L;
    private static final long AC_ADJUSTMENT_SETTLE_MS = 380L;
    private static final long AC_SWITCH_SETTLE_MS = 300L;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final CarState state = new CarState();
    private final Runnable doorTick = this::checkDoors;
    private String doorKey;
    private final VehicleClosureState.Reminder doorReminder = new VehicleClosureState.Reminder();
    private final FrontBelts belts = new FrontBelts();
    private final Runnable beltTick = this::checkBelts;
    private volatile boolean beltsEnabled;
    private volatile long beltSession;
    private volatile long beltPowerCycle;
    private volatile String beltKey;

    boolean beltCurrent(String key) {
        synchronized (belts) {
            return listening && beltsEnabled && key.equals(belts.current(SystemClock.elapsedRealtime()));
        }
    }

    void doorSettingsChanged() {
        state.setDoorDetection(preferences.getBoolean(VehicleClosureState.PREF, true));
        checkDoors();
    }

    boolean beltDetectionEnabled() { return beltsEnabled; }

    void beltSettingsChanged() {
        beltsEnabled = preferences.getBoolean(FrontBelts.PREF, true);
        resetBelts();
        if (listening && beltsEnabled && log.hasPermission()) restoreInputs(true);
    }

    void beltSpeed(float kmh, int status, long ns) {
        if (!beltsEnabled || !listening) return;
        long session = beltSession;
        main.post(() -> {
            if (!listening || !beltsEnabled || session != beltSession) return;
            synchronized (belts) {
                if (!belts.speed(kmh, status, ns, SystemClock.elapsedRealtime())) return;
            }
            checkBelts();
        });
    }

    // The dashboard's existing vehicle connection supplies an initial sample.
    // A live change that arrived during the read takes precedence.
    void initialBelt(int area, int value, long readAt) {
        if (!beltsEnabled) return;
        long session = beltSession;
        main.post(() -> {
            if (!listening || !beltsEnabled || session != beltSession) return;
            synchronized (belts) {
                if (!belts.accept(area, value, readAt)) return;
            }
            checkBelts();
        });
    }

    private void beltInput(RearAssist.Report report) {
        final long session = beltSession;
        final long received = SystemClock.elapsedRealtime();
        main.post(() -> {
            if (!listening || !beltsEnabled || session != beltSession) return;
            synchronized (belts) {
                if (!belts.observe(report, received)) return;
                String power = report.stockPower();
                if (power != null && !"ON".equals(power)) beltPowerCycle++;
            }
            checkBelts();
        });
    }

    private void checkBelts() {
        main.removeCallbacks(beltTick);
        if (!listening || !beltsEnabled) return;
        long now = SystemClock.elapsedRealtime();
        String current, alert;
        long delay;
        synchronized (belts) {
            current = belts.current(now);
            alert = belts.take(now);
            delay = belts.delay(now);
        }
        if (beltKey != null && !beltKey.equals(current)) clearBeltPrompt();
        beltKey = current;
        if (delay >= 0) main.postDelayed(beltTick, delay);
        if (alert != null) {
            CarState.Snapshot latest = state.snapshot();
            emitVehicleUpdate(new CarState.Update(latest, latest, Events.get(alert)));
        }
    }

    private void clearBeltPrompt() {
        beltKey = null;
        CarEventVoice.cancelBelts();
        for (Listener listener : listeners) listener.onBeltsCleared();
    }

    private void resetBelts() {
        long session = ++beltSession;
        synchronized (belts) { belts.clear(); }
        main.removeCallbacks(beltTick);
        Runnable clear = () -> {
            if (session == beltSession && beltKey != null) clearBeltPrompt();
        };
        if (Looper.myLooper() == Looper.getMainLooper()) clear.run();
        else main.post(clear);
    }
    private final Context app;
    private final SharedPreferences preferences;
    private final RearAssist rear = new RearAssist();
    private final RearAssist.Trigger reverse = new RearAssist.Trigger();
    private final CarLog reverseLog;
    private final Runnable restartReverse = this::startReverse;
    private final RearSensors sensors = new RearSensors();
    private final RadarSignals radar = new RadarSignals(this::recordRadar);
    private volatile DriveRadarLog driveLog;
    private final RadarPropertyReader radarReader;
    private final Runnable refreshRadar = this::refreshRadarReader;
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
    private final GearSpeech gearSpeech = new GearSpeech();
    private final CarLog gearLog;
    private final Runnable restartGear = this::startGearLog;
    private final Handler gearHandler = Build.VERSION.SDK_INT >= 28
            ? Handler.createAsync(Looper.getMainLooper()) : new Handler(Looper.getMainLooper());
    private final Runnable flushAcAdjustments = this::flushAcAdjustments;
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
        state.setDoorDetection(preferences.getBoolean(VehicleClosureState.PREF, true));
        beltsEnabled = preferences.getBoolean(FrontBelts.PREF, true);
        radarReader = new RadarPropertyReader(app, this::onRadarSectors, this::recordRadar);
        settings = app.getContentResolver();
        gearLog = CarLog.forGear(app, new CarLog.Listener() {
            private boolean first;
            @Override public void onStatus(String value) { first = true; }
            @Override public void onLine(String line) {
                if (!listening) return;
                int session = generation;
                RearAssist.Report report = RearAssist.Report.parse(line, System.currentTimeMillis());
                // Same authenticated HAL inputs and same latch as the merged reader.
                // The display/parser fallback never authorizes a request.
                consumeShift(report, session);
                observeGear(report, session, false, "gear");
                if (first && report.stamp >= 0 && gearSpeech.current() != null) {
                    first = false;
                    Log.i("EadoGear", "main-only reader ready inputMs=" + report.age);
                }
            }
            @Override public void onFailure(String value, boolean retryable) {
                Log.w("EadoGear", "main-only reader unavailable, keeping HAL fallback");
                if (listening && retryable) main.postDelayed(restartGear, 5000L);
            }
        });
        reverseLog = new CarLog(context, new CarLog.Listener() {
            @Override public void onLine(String line) { reverseLine(line); }
            @Override public void onStatus(String value) { Log.i("EadoReverse", "倒挡监听就绪"); }
            @Override public void onFailure(String value, boolean retryable) {
                reverse.disconnected();
                Log.w("EadoReverse", value);
                if (retryable && listening) main.postDelayed(restartReverse, 3000L);
            }
        }, true);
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

    CarState.Climate climateReading() { return state.climateReading(); }
    boolean closureOpen(String key) {
        if (VehicleClosureState.doorEvent(key)) return listening && key.equals(state.doorReminder());
        return state.closureOpen(key);
    }

    private void checkDoors() {
        main.removeCallbacks(doorTick);
        String key = listening ? state.doorReminder() : null;
        if (doorKey != null && !doorKey.equals(key)) {
            CarEventVoice.cancelDoors();
            for (Listener listener : listeners) listener.onDoorsCleared();
        }
        doorKey = key;
        long remaining = doorReminder.delay(key, SystemClock.elapsedRealtime());
        if (remaining < 0) return;
        if (remaining == 0) {
            CarState.Snapshot latest = state.snapshot();
            emitVehicleUpdate(new CarState.Update(latest, latest, Events.get(key)));
            remaining = VehicleClosureState.REMINDER_MS;
        }
        main.postDelayed(doorTick, remaining);
    }
    public String status() { return status; }
    public boolean isRunning() { return listening && log.isRunning(); }

    public void start() {
        if (listening) return;
        gearSpeech.reset();
        generation++;
        listening = true;
        reconnectDelay = RECONNECT_DELAY_MS;
        startObservingHeadlights();
        if (!log.hasPermission()) {
            Log.w(TAG, CarLog.NO_PERMISSION);
            publishStatus(CarLog.NO_PERMISSION);
            return;
        }
        if (DesktopStartupController.vehicleProfile()) {
            configureDriveLog();
            recordRadar("LISTEN_START", 0L, "");
        }
        publishStatus("正在准备车辆日志监听");
        startReverse();
        startGearLog();
        startReader();
    }

    public void stop() {
        listening = false;
        generation++;
        stopObservingHeadlights();
        main.removeCallbacks(reconnect);
        clearAcAdjustments();
        main.removeCallbacks(restartGear);
        gearLog.stop();
        gearHandler.removeCallbacksAndMessages(null);
        gearSpeech.reset();
        lastAcSwitchAt = -1L;
        main.removeCallbacks(refreshRadar);
        radarReader.stop();
        log.stop();
        main.removeCallbacks(restartReverse);
        reverseLog.stop();
        reverse.disconnected();
        resetRear();
    }

    private void resetRear() {
        resetBelts();
        synchronized (state) {
            state.resetSession();
            main.removeCallbacks(doorTick);
            main.post(doorTick);
            rear.reset();
            sensors.reset();
            radar.reset();
            if (listening) main.post(refreshRadar);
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
            // The filtered reader continues during a general-reader reconnect.
            if (!reverseLog.isRunning() && !gearLog.isRunning()) gearSpeech.reset();
            clearAcAdjustments();
            lastAcSwitchAt = -1L;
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
        restoreInputs(false);
    }

    private void restoreInputs(boolean beltsOnly) {
        if (!DesktopStartupController.vehicleProfile() || Build.VERSION.SDK_INT < 24) return;
        final boolean readBelts = beltsEnabled;
        final boolean readClimate = !beltsOnly && (state.climateReading().setPoint == null || state.climateReading().fan == null);
        if (!readClimate && !readBelts) return;
        final int session = generation;
        final long beltReader = beltSession, cycle = beltPowerCycle;
        final long revision = state.temperatureRevision();
        final long fanRevision = state.fanRevision();
        new Thread(() -> {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
            FrontBelts front = readBelts ? new FrontBelts() : null;
            CarState.SetPointHistory recent = CarLog.recentDriverTemperature(front,
                    () -> listening && beltsEnabled && beltReader == beltSession && cycle == beltPowerCycle);
            if (front != null) main.post(() -> {
                if (!listening || !beltsEnabled || beltReader != beltSession || cycle != beltPowerCycle) return;
                synchronized (belts) {
                    if (!belts.seed(front, SystemClock.elapsedRealtime())) return;
                }
                checkBelts();
            });
            synchronized (state) {
                if (!listening || session != generation) return;
                if (!readClimate) return;
                state.restoreFan(recent, fanRevision);
                if (state.restoreSetPoint(recent, revision))
                    Log.i("EadoClimate", "Driver set point restored");
            }
        }, "EADO-set-point").start();
    }

    private void consume(String line) {
        if (!listening) return;
        int currentGeneration = generation;
        RearAssist.Report source = RearAssist.Report.parse(line, System.currentTimeMillis());
        if (source.brief.contains("Current_Gear") || source.brief.contains("0x11400400")
                || source.brief.contains("Current_PowerStatus")) {
            observeGear(source, currentGeneration, line.startsWith("I/DefHal#"), "main");
        }
        if (beltsEnabled && (source.brief.contains("29403429") || source.brief.contains("692073513")
                || source.brief.contains("Current_PowerStatus") || source.brief.contains("0x11600207"))) beltInput(source);
        line = source.brief;
        instruments.log(line,source.age,SystemClock.elapsedRealtime());
        CarState.Update update;
        synchronized (state) {
            if (!listening || generation != currentGeneration) return;
            long now = SystemClock.elapsedRealtime();
            if (RadarSignals.handles(line)) {
                postRadar(currentGeneration, radar.log(now, source.age, line));
            }
            if (line.startsWith("I/EvsService(")
                    || (line.startsWith("I/Ps-Ver@230625(") && line.contains("0x21703406"))) {
                boolean active = sensors.avmActive(now);
                if (line.startsWith("I/Ps-Ver@230625(")) sensors.setReverse(rear.inReverse(now));
                sensors.observe(now, line);
                if (!active && sensors.avmActive(now)) clearCameraOverlay(currentGeneration);
                return;
            }
            if (line.startsWith("I/SystemUI(") && (line.contains("mDriverTemp")
                    || line.contains("mHvacWindLevel") || line.contains("ID_HVAC_FAN_SPEED_ACK"))) {
                if (source.age >= 0 && source.age <= 5000) state.observePanel(line);
                return;
            }
            String previousDoor = state.doorReminder();
            update = state.apply(line, !vehicleHeadlightKnown, source.stamp);
            // A close may produce no CarState.Update. It must still cancel speech.
            if (!android.text.TextUtils.equals(previousDoor, state.doorReminder())) main.post(doorTick);
            if (update != null && update.powerReport && update.before.power == CarState.Power.OFF
                    && update.after.power != CarState.Power.OFF) restoreInputs(false);
            if (update != null && (update.stockGearReport || update.hazardReport || update.powerReport)) {
                boolean reversing = rear.inReverse(now);
                rear.observe(now, update);
                if (update.stockGearReport || update.powerReport) {
                    boolean wasDriving = radar.monitoring(now);
                    radar.state(now, source.age, update);
                    if (wasDriving != radar.monitoring(now) || update.stockGearReport) main.post(refreshRadar);
                }
                boolean active = rear.inReverse(now);
                sensors.setReverse(active);
                if (!reversing && active) clearCameraOverlay(currentGeneration);
            }
        }
        dispatchUpdate(update, currentGeneration);
    }

    private void refreshRadarReader() {
        main.removeCallbacks(refreshRadar);
        if (isRunning() && DesktopStartupController.vehicleProfile()
                && radar.monitoring(SystemClock.elapsedRealtime()) && (drivePrompt(true) || drivePrompt(false))) {
            // The reader owns connection state, backoff and timeout handling.
            radarReader.start();
            recordRadar("D_SUBSCRIBED", 0L, radarReader.registered() ? "1" : "0");
            main.postDelayed(refreshRadar, 9000L);
        } else {
            radarReader.pause();
        }
    }

    private void configureDriveLog() {
        if (driveLog != null || !DesktopStartupController.vehicleProfile()
                || !preferences.getBoolean(RadarSignals.LOG_PREF, true)) return;
        try {
            java.io.File dir = app.getExternalFilesDir("drive-radar");
            if (dir == null) dir = new java.io.File(app.getFilesDir(), "drive-radar");
            driveLog = new DriveRadarLog(dir);
        } catch (RuntimeException unavailable) {
            Log.w(TAG, "D 挡日志目录不可用");
        }
    }

    void driveLoggingChanged() {
        configureDriveLog();
        recordRadar("LOG_ENABLED", 0L, "");
    }

    private void recordRadar(String kind, long ns, String value) {
        DriveRadarLog sink = driveLog;
        if (sink != null && preferences.getBoolean(RadarSignals.LOG_PREF, true)) sink.record(kind, ns, value);
    }

    private boolean drivePrompt(boolean moving) {
        return preferences.getBoolean(moving ? RadarSignals.MOVING_PREF : RadarSignals.STOPPED_PREF, true);
    }

    void driveRadarSettingsChanged() {
        radar.cancel();
        refreshRadarReader();
    }

    String driveRadarStatus() {
        if (!isRunning()) return listening ? status : "车辆日志监听已停止";
        if (!drivePrompt(true) && !drivePrompt(false)) return "D 挡雷达提醒已关闭";
        long now = SystemClock.elapsedRealtime();
        String status = radar.status(now);
        if (!radar.active(now)) return status;
        return status + "\n" + radarReader.status() + " · 车辆日志监听中";
    }

    private void onRadarSectors(long ns, int[] values) {
        if (isRunning()) postRadar(generation, radar.onSectors(SystemClock.elapsedRealtime(), ns, values));
    }

    boolean driveRadarCurrent() {
        return isRunning() && radar.current(SystemClock.elapsedRealtime(), drivePrompt(true), drivePrompt(false));
    }

    private void postRadar(int session, boolean changed) {
        if (!changed) return;
        main.post(() -> {
            if (session != generation || !driveRadarCurrent()) return;
            recordRadar("ALERT_EVENT", 0L, "");
            CarState.Snapshot snapshot = state.snapshot();
            emitVehicleUpdate(new CarState.Update(snapshot, snapshot, Events.get(RadarSignals.EVENT)));
        });
    }

    private void startGearLog() {
        if (listening && DesktopStartupController.vehicleProfile() && gearLog.hasPermission()) gearLog.start();
    }

    private void startReverse() {
        if (listening && DesktopStartupController.vehicleProfile() && reverseLog.hasPermission()) reverseLog.start();
    }

    private void consumeShift(RearAssist.Report input, int session) {
        if (!listening || generation != session || !reverseLog.isRunning()) return;
        RearAssist.Shift shift = reverse.accept(SystemClock.elapsedRealtime(), input);
        if (shift != null) requestReverseFlash(shift, session, input);
    }

    private void reverseLine(String line) {
        if (!listening) return;
        int session = generation;
        RearAssist.Report input = RearAssist.Report.parse(line, System.currentTimeMillis());
        consumeShift(input, session);
        // Reuse the narrow HAL stream without putting speech in the flash decision.
        if (input.brief.contains("Current_Gear") || input.brief.contains("0x11400400")
                || input.brief.contains("Current_PowerStatus"))
            observeGear(input, session, false, "hal");
    }

    private void requestReverseFlash(RearAssist.Shift shift, int session, RearAssist.Report input) {
        ReverseFlashController controller = ReverseFlashController.get(app);
        ReverseFlashController.State grant = controller.state();
        Log.i("EadoReverse", "收到 R 挡，延迟 " + input.age + " ms，"
                + (!grant.enabled ? "联动关闭或未授权" : grant.busy ? "服务忙" : "准备请求"));
        if (!grant.enabled || grant.busy) return;
        controller.onReverse(grant, () -> listening && generation == session && reverseLog.isRunning()
                && reverse.valid(SystemClock.elapsedRealtime(), shift));
    }

    String reverseStatus() {
        if (!reverseLog.isRunning()) return "倒挡监听未启动";
        return "最近倒挡 · " + reverse.result();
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
        return rear.observation(now) + "\n" + reverseStatus() + "\n" + sensors.summary(now);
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
        if (update.events.size() == 1 && Events.G_GEAR.equals(update.events.get(0).group)) return;
        main.post(() -> {
            if (!listening || generation != currentGeneration) return;
            for (Events.Event event : update.events) {
                if (event != null && !Events.G_GEAR.equals(event.group)
                        && !VehicleClosureState.doorEvent(event.key)) {
                    dispatchOrCollectUpdate(new CarState.Update(update.before, update.after, event));
                }
            }
        });
    }

    private void dispatchOrCollectUpdate(CarState.Update update) {
        String key = update.event.key;
        long now = SystemClock.elapsedRealtime();
        if ("ac_on".equals(key) || "ac_off".equals(key)) {
            clearAcAdjustments();
            lastAcSwitchAt = now;
        } else if ("ac_temp".equals(key) || "ac_fan".equals(key)) {
            if (Boolean.FALSE.equals(update.after.acOn)) return;
            if ("ac_fan".equals(key)) {
                if (update.after.acFan == null || update.after.acFan <= 0) {
                    pendingAcFan = null;
                    return;
                }
                if (lastAcSwitchAt >= 0 && now - lastAcSwitchAt < AC_SWITCH_SETTLE_MS) {
                    // Ignore the automatic fan restore, not a second deliberate adjustment.
                    lastAcSwitchAt = -1L;
                    Log.d(TAG, "fan restored on AC switch");
                    return;
                }
            }
            if ("ac_temp".equals(key)) pendingAcTemperature = update;
            else pendingAcFan = update;
            main.removeCallbacks(flushAcAdjustments);
            main.postDelayed(flushAcAdjustments, AC_ADJUSTMENT_SETTLE_MS);
            return;
        }
        emitVehicleUpdate(update);
    }

    boolean gearSpeechCurrent(String key) {
        String gear = gearSpeech.current();
        return listening && (gearLog.isRunning() || reverseLog.isRunning() || log.isRunning()) && gear != null
                && key.equalsIgnoreCase("gear_" + gear);
    }

    private void observeGear(RearAssist.Report input, int session, boolean brief, String path) {
        if (!listening || generation != session) return;
        long readAt = SystemClock.elapsedRealtime();
        if (input.age > 1000 && input.brief.contains("Current_Gear"))
            Log.w("EadoGear", "late path=" + path + " ageMs=" + input.age);
        GearSpeech.Change next = gearSpeech.observe(readAt, input, brief);
        if (next == null) return;
        gearHandler.postDelayed(() -> {
            if (!listening || generation != session) return;
            long now = SystemClock.elapsedRealtime();
            if (!gearSpeech.take(next, now)) {
                Log.i("EadoGear", "discarded gear=" + next.gear + " ageMs=" + (now - next.observedAt));
                return;
            }
            Events.Event event = Events.get("gear_" + next.gear.toLowerCase(java.util.Locale.US));
            CarState.Snapshot spoken = state.snapshotForSpeech(next.gear);
            Log.i("EadoGear", "gear=" + next.gear + " path=" + path + " inputMs=" + input.age
                    + " settleMs=" + next.delayMs + " totalMs=" + (SystemClock.elapsedRealtime() - next.observedAt));
            emitVehicleUpdate(new CarState.Update(spoken, spoken, event));
        }, next.delayMs);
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
        CarState.Snapshot latest = state.snapshot();
        if (temperature != null && VoiceQueuePolicy.matches(temperature.event, temperature.after, latest, 0))
            emitVehicleUpdate(new CarState.Update(temperature.before, latest, temperature.event));
        if (fan != null && VoiceQueuePolicy.matches(fan.event, fan.after, latest, 0))
            emitVehicleUpdate(new CarState.Update(fan.before, latest, fan.event));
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
