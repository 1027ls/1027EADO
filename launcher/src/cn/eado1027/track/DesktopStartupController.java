package cn.eado1027.track;

import android.Manifest;
import android.app.Activity;
import android.app.KeyguardManager;
import android.content.ActivityNotFoundException;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.View;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.FileReader;
import java.lang.ref.WeakReference;
import java.util.UUID;

/** Application-scoped Android adapter for the fixed desktop startup flow. */
public final class DesktopStartupController {
    static final String EXTRA_RESTORE_DESKTOP = "cn.eado1027.track.extra.RESTORE_DESKTOP";
    private static final String PREFS = "desktop-startup-v1";
    private static final String AUTO_RUN_APP_VERSION = "auto-run-app-version";
    private static final long FOREGROUND_FLOW_WINDOW_MILLIS = 7000L;
    private static final long VEHICLE_WAKE_SETTLE_MILLIS = 2_700L;
    private static final long VEHICLE_HOME_RETRY_MILLIS = 8_000L;
    private static final long VEHICLE_HOME_RETRY_GRACE_MILLIS = 3_000L;
    private static final long VEHICLE_HOME_FOCUS_MILLIS = 600L;
    private static final String WANTED = "desktop-resume-wanted", SLEEP_AT = "resume-sleep-at";
    private static final String SLEEP_BOOT = "resume-sleep-boot", SLEEP_VERSION = "resume-sleep-version";
    private static DesktopStartupController instance;

    public static synchronized DesktopStartupController get(Context context) {
        if (instance == null) instance = new DesktopStartupController(context);
        return instance;
    }

    private final Context app;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final SharedPreferences prefs;
    private WeakReference<Activity> desktop = new WeakReference<Activity>(null);
    private WeakReference<EmbeddedNavigationView> navigation = new WeakReference<EmbeddedNavigationView>(null);
    private boolean resumed;
    private boolean focused;
    private boolean receiverRegistered;
    private StartupSequence sequence;
    private String runKey = "";
    private String originRunKey = "";
    private long foregroundFlowUntil = -1L;
    private volatile String message = "等待桌面启动";
    private String launchIssues = "";
    private String pendingColdBoot = "";
    private final Runnable retryColdBoot = new Runnable() {
        @Override public void run() {
            if (pendingColdBoot.isEmpty() || !automaticHomeEnabled() || !vehicleProfile()
                    || desktopVisible() || isRunning() || !interactiveAndUnlocked()) return;
            openDesktop("boot-retry", false);
        }
    };
    private final DesktopWakePolicy wakePolicy = new DesktopWakePolicy();
    private final Runnable expireVehicleHome = this::cancelWakeVerification;
    private final Runnable confirmVehicleHome = new Runnable() {
        @Override public void run() {
            if (!wakePolicy.takeHomeConfirmation(mayRestoreVehicleSession() && desktopVisible()
                    && interactiveAndUnlocked())) return;
            cancelWakeVerification();
            try {
                prepareNewRun("wake");
                android.util.Log.i("EadoStartup", "wake home confirmed; starting companion apps");
                startOnMain();
            } catch (RuntimeException failure) {
                failClosed("上电启动状态保存失败，未自动打开应用");
            }
        }
    };
    private final Runnable retryVehicleHome = new Runnable() {
        @Override public void run() {
            if (!wakePolicy.awaitingHome()) return;
            main.postDelayed(expireVehicleHome, VEHICLE_HOME_RETRY_GRACE_MILLIS);
            if (wakePolicy.takeHomeRetry(mayRestoreVehicleSession() && !desktopVisible()
                    && !sequenceRunning() && interactiveAndUnlocked())) {
                openDesktop("wake-single-retry", true);
            }
        }
    };
    private final Runnable restoreAfterWake = new Runnable() {
        @Override public void run() {
            long sleepingAt = wakePolicy.sleepingAt();
            if (!wakePolicy.takeWake(SystemClock.elapsedRealtime(), mayRestoreVehicleSession()
                    && pendingColdBoot.isEmpty(), interactiveAndUnlocked())) {
                if (sleepingAt >= 0 && wakePolicy.sleepingAt() < 0) clearSavedSleep();
                return;
            }
            clearSavedSleep();
            if (sequenceRunning()) return;
            wakePolicy.awaitHome();
            main.postDelayed(retryVehicleHome, VEHICLE_HOME_RETRY_MILLIS);
            if (desktopVisible()) checkWakeFocus();
            else openDesktop(sleepingAt >= 0 ? "screen-wake" : "vehicle-power-up", true);
        }
    };

    private DesktopStartupController(Context context) {
        Context application = context.getApplicationContext();
        app = application == null ? context : application;
        prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        restoreSavedSleep();
        registerStateReceiver();
    }

    /** Protected BOOT only. OEM HOME selection is preserved; the known car may
     * explicitly open this user-enabled companion even when stock HOME won boot.
     */
    void onBootCompleted() {
        onMain(new Runnable() { @Override public void run() {
            if (!automaticHomeEnabled() || (!vehicleProfile() && !LauncherPreferences.defaultHome(app))) return;
            try {
                String boot = resolveBootToken();
                if (boot.equals(prefs.getString("home-confirmed-boot", ""))) return;
                pendingColdBoot = boot;
                if (!desktopVisible() && !isRunning()) {
                    openDesktop("boot", false);
                    main.removeCallbacks(retryColdBoot);
                    if (vehicleProfile()) main.postDelayed(retryColdBoot, 2500L);
                } else confirmColdBoot();
            } catch (RuntimeException failed) {
                android.util.Log.w("EadoStartup", "boot home request unavailable", failed);
            }
        }});
    }

    private boolean automaticHomeEnabled() {
        return LauncherPreferences.prefs(app).getBoolean(LauncherPreferences.AUTO, true);
    }
    static boolean vehicleProfile() {
        return Build.VERSION.SDK_INT == 28 && "changan_car".equals(Build.PRODUCT)
                && Build.DEVICE.startsWith("spm8666p1");
    }
    private boolean mayRestoreVehicleSession() {
        return vehicleProfile() && automaticHomeEnabled() && prefs.getBoolean(WANTED, false);
    }

    /** The external OEM broadcast can accelerate an observed wake without opening Home on its own. */
    void onVehiclePowerUp(final boolean trustedSender) {
        onMain(new Runnable() { @Override public void run() {
            if (wakePolicy.powerUp(SystemClock.elapsedRealtime(), mayRestoreVehicleSession()
                    && pendingColdBoot.isEmpty() && !sequenceRunning(),
                    trustedSender)) scheduleWakeRestore();
        }});
    }

    private void scheduleWakeRestore() {
        main.removeCallbacks(restoreAfterWake);
        main.postDelayed(restoreAfterWake, VEHICLE_WAKE_SETTLE_MILLIS);
    }

    private void checkWakeFocus() {
        if (!wakePolicy.awaitingHome()) return;
        main.removeCallbacks(confirmVehicleHome);
        if (desktopVisible()) main.postDelayed(confirmVehicleHome, VEHICLE_HOME_FOCUS_MILLIS);
    }

    private void cancelWakeVerification() {
        wakePolicy.cancelHomeRestore();
        main.removeCallbacks(confirmVehicleHome);
        main.removeCallbacks(retryVehicleHome);
        main.removeCallbacks(expireVehicleHome);
    }

    /** Existing authorized overlay service may be restarted by Android, never after force-stop. */
    boolean keepExistingWakeMonitor() { return mayRestoreVehicleSession(); }
    void onWakeServiceRecreated() {
        onMain(new Runnable() { @Override public void run() {
            if (mayRestoreVehicleSession() && wakePolicy.sleepingAt() >= 0) scheduleWakeRestore();
        }});
    }
    void onIntentionalExit() {
        onMain(new Runnable() { @Override public void run() {
            prefs.edit().putBoolean(WANTED, false).remove(SLEEP_AT).remove(SLEEP_BOOT).remove(SLEEP_VERSION).commit();
            wakePolicy.cancel();
            cancelWakeVerification();
            pendingColdBoot = "";
            main.removeCallbacks(restoreAfterWake); main.removeCallbacks(retryColdBoot);
        }});
    }
    private void clearSavedSleep() {
        prefs.edit().remove(SLEEP_AT).remove(SLEEP_BOOT).remove(SLEEP_VERSION).commit();
    }
    private long packageVersion() {
        try { return app.getPackageManager().getPackageInfo(app.getPackageName(), 0).lastUpdateTime; }
        catch (PackageManager.NameNotFoundException | RuntimeException unavailable) { return -1L; }
    }
    private void restoreSavedSleep() {
        try {
            long version = packageVersion();
            wakePolicy.restoreSleep(prefs.getLong(SLEEP_AT, -1L), SystemClock.elapsedRealtime(),
                    mayRestoreVehicleSession(), resolveBootToken().equals(prefs.getString(SLEEP_BOOT, "")),
                    version >= 0 && version == prefs.getLong(SLEEP_VERSION, -2L));
            if (wakePolicy.sleepingAt() < 0) clearSavedSleep();
        } catch (RuntimeException unavailable) { wakePolicy.cancel(); }
    }
    private void confirmColdBoot() {
        if (!pendingColdBoot.isEmpty() && desktopVisible()) {
            prefs.edit().putString("home-confirmed-boot", pendingColdBoot).commit();
            pendingColdBoot = ""; main.removeCallbacks(retryColdBoot);
        }
    }
    private void openDesktop(String source, boolean restoring) {
        try {
            app.startActivity(new Intent(app, LauncherActivity.class).setAction(Intent.ACTION_MAIN)
                    .addCategory(Intent.CATEGORY_HOME).putExtra(EXTRA_RESTORE_DESKTOP, restoring)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                            | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP));
            android.util.Log.i("EadoStartup", "home requested source=" + source);
        } catch (RuntimeException failed) {
            android.util.Log.w("EadoStartup", "home request blocked source=" + source, failed);
        }
    }

    /** A fresh desktop launch owns one flow; returning from its apps never creates another. */
    public void onDesktopCreated(final boolean restoring, final boolean forceDesktop) {
        onMain(new Runnable() { @Override public void run() {
            prefs.edit().putBoolean(WANTED, true).commit();
            // The stock welcome screen may take focus just after Android first restores Home.
            // Keep an observed wake pending until the display settles or the user acts.
            if (forceDesktop) {
                wakePolicy.cancel();
                clearSavedSleep();
                main.removeCallbacks(restoreAfterWake);
                cancelWakeVerification();
            }
            if (!forceDesktop && (restoring || hasPendingVehicleWake())) return;
            try {
                if (sequence != null) sequence.cancel("桌面启动已更新");
                prepareNewRun("desktop");
                if (forceDesktop) {
                    ensureSequence();
                    sequence.startIfNeeded(runKey, configuration());
                    sequence.cancel("已通过小白球返回桌面");
                    foregroundFlowUntil = -1L;
                }
            } catch (RuntimeException failure) {
                failClosed("启动状态保存失败，未自动打开应用");
            }
        }});
    }

    public void onDesktopResumed(final Activity activity) {
        onMain(new Runnable() { @Override public void run() {
            desktop = new WeakReference<Activity>(activity);
            resumed = true;
            focused = activity.hasWindowFocus();
            prefs.edit().putBoolean(WANTED, true).commit();
            prepareNavigation();
            startOnMain();
            confirmColdBoot();
            checkWakeFocus();
        }});
    }

    void registerNavigationView(final EmbeddedNavigationView view) {
        onMain(new Runnable() { @Override public void run() {
            navigation = new WeakReference<EmbeddedNavigationView>(view);
            prepareNavigation();
        }});
    }

    void unregisterNavigationView(final EmbeddedNavigationView view) {
        onMain(new Runnable() { @Override public void run() {
            if (navigation.get() == view) navigation.clear();
        }});
    }

    private void prepareNavigation() {
        EmbeddedNavigationView view = navigation.get();
        if (view != null) view.prepareForStartup(LauncherPreferences.mapPackage(app));
    }

    public void onDesktopPaused(final Activity activity) {
        onMain(new Runnable() { @Override public void run() {
            if (desktop.get() != activity) return;
            resumed = false;
            focused = false;
            checkWakeFocus();
            if (sequence != null) sequence.onConditionsChanged();
        }});
    }

    public void onWindowFocusChanged(final Activity activity, final boolean hasFocus) {
        onMain(new Runnable() { @Override public void run() {
            if (desktop.get() != activity) return;
            focused = hasFocus;
            checkWakeFocus();
            if (hasFocus && resumed) { startOnMain(); confirmColdBoot(); }
            else if (sequence != null) sequence.onConditionsChanged();
        }});
    }

    public void startIfNeeded() {
        onMain(new Runnable() { @Override public void run() { startOnMain(); }});
    }

    /** Explicit user action creates a new persisted run, including after completion. */
    public void runAgain() {
        onMain(new Runnable() { @Override public void run() {
            if (!desktopVisible() || !interactiveAndUnlocked()) {
                message = "请回到已解锁的桌面后重新执行";
                return;
            }
            try {
                prepareNewRun("manual");
                launchIssues = "";
                ensureSequence();
                sequence.startIfNeeded(runKey, configuration());
            } catch (RuntimeException failure) {
                failClosed("启动状态保存失败，未重新执行");
            }
        }});
    }

    /** Call before opening settings, choosing another app, or another user action. */
    public void cancelForUserAction(final String reason) {
        onMain(new Runnable() { @Override public void run() {
            if (hasPendingVehicleWake()) {
                android.util.Log.i("EadoStartup", "wake cancelled for user action");
            }
            wakePolicy.cancel();
            clearSavedSleep();
            main.removeCallbacks(restoreAfterWake);
            cancelWakeVerification();
            pendingColdBoot = ""; main.removeCallbacks(retryColdBoot);
            foregroundFlowUntil = -1L;
            if (sequence != null) sequence.cancel(reason);
        }});
    }

    public void onPackagesChanged() {
        onMain(new Runnable() { @Override public void run() {
            if (sequence == null) return;
            sequence.onConfigurationChanged(configuration());
            sequence.onConditionsChanged();
        }});
    }

    public String getMessage() { return message; }

    public boolean isRunning() {
        return sequenceRunning() || hasPendingVehicleWake();
    }

    private boolean sequenceRunning() {
        StartupSequence current = sequence;
        StartupSequence.Snapshot snapshot = current == null ? null : current.snapshot();
        return snapshot != null && !snapshot.isTerminal();
    }

    private boolean hasPendingVehicleWake() {
        return pendingColdBoot.isEmpty() && (wakePolicy.hasWakeSignal() || wakePolicy.awaitingHome());
    }

    private void prepareNewRun(String source) {
        String boot = resolveBootToken();
        String fresh = boot + ":" + source + ":" + UUID.randomUUID();
        commitOrThrow(prefs.edit().putString("boot-token", boot).putString("active-run-key", fresh)
                .putLong(AUTO_RUN_APP_VERSION, packageVersion())
                .putLong("boot-last-elapsed", SystemClock.elapsedRealtime()));
        runKey = fresh;
    }

    private void startOnMain() {
        if (hasPendingVehicleWake()) return;
        try {
            String boot = resolveBootToken();
            String savedBoot = prefs.getString("boot-token", "");
            String savedRun = prefs.getString("active-run-key", "");
            long appVersion = packageVersion();
            boolean appUpdated = appVersion >= 0
                    && appVersion != prefs.getLong(AUTO_RUN_APP_VERSION, -2L);
            if (!boot.equals(savedBoot) || savedRun.length() == 0 || appUpdated) {
                savedRun = boot + ":auto:" + (appVersion >= 0
                        ? Long.toString(appVersion) : UUID.randomUUID().toString());
                commitOrThrow(prefs.edit().putString("boot-token", boot)
                        .putString("active-run-key", savedRun)
                        .putLong(AUTO_RUN_APP_VERSION, appVersion)
                        .putLong("boot-last-elapsed", SystemClock.elapsedRealtime()));
            } else {
                commitOrThrow(prefs.edit().putLong("boot-last-elapsed",
                        SystemClock.elapsedRealtime()));
            }
            // Preserve a manual run key when the same desktop resumes.
            runKey = savedRun;
            ensureSequence();
            sequence.startIfNeeded(runKey, configuration());
        } catch (RuntimeException failure) {
            failClosed("启动状态读取或保存失败，未自动打开应用");
        }
    }

    private StartupSequence.Config configuration() {
        return new StartupSequence.Config(LauncherPreferences.mapPackage(app),
                LauncherPreferences.musicPackage(app));
    }

    private void ensureSequence() {
        if (sequence != null) return;
        sequence = new StartupSequence(new StartupSequence.Clock() {
            @Override public long elapsedRealtime() { return SystemClock.elapsedRealtime(); }
        }, new StartupSequence.Scheduler() {
            @Override public StartupSequence.Cancellable schedule(final Runnable callback,
                    long delayMillis) {
                if (!main.postDelayed(callback, delayMillis)) {
                    throw new IllegalStateException("Main queue is unavailable");
                }
                return new StartupSequence.Cancellable() {
                    @Override public void cancel() { main.removeCallbacks(callback); }
                };
            }
        }, new StartupSequence.Host() {
            @Override public boolean isInteractiveAndUnlocked() {
                return interactiveAndUnlocked();
            }
            @Override public boolean isDesktopVisible() { return desktopVisible(); }
            @Override public boolean canLaunch(StartupSequence.Step step) {
                if (!interactiveAndUnlocked()) return false;
                if (desktopVisible() || Build.VERSION.SDK_INT < 29 || overlayGranted()) return true;
                // A short continuation attempt of a flow begun in a visible activity.
                // AOSP's launch/finish grace also depends on app-switch state, which
                // apps cannot query. This is not a permission guarantee or an excuse
                // to retry a request that Android may silently have blocked.
                return Build.VERSION.SDK_INT <= 35
                        && originRunKey.equals(runKey)
                        && foregroundFlowUntil >= SystemClock.elapsedRealtime();
            }
            @Override public StartupSequence.LaunchResult launch(StartupSequence.Step step,
                    String packageName) {
                if (step == StartupSequence.Step.MAP) {
                    EmbeddedNavigationView view = navigation.get();
                    // Prefer the already-prepared embedded display. Falling through
                    // preserves the normal app launch on devices without that backend.
                    if (view != null && view.launchPreparedForStartup(packageName)) {
                        android.util.Log.i("EadoStartup", "dispatched embedded map target=" + packageName);
                        return StartupSequence.LaunchResult.DISPATCHED;
                    }
                }
                return launchOnMain(step, packageName);
            }
            @Override public void onStateChanged(StartupSequence.Snapshot snapshot) {
                android.util.Log.i("EadoStartup", "phase=" + snapshot.phase
                        + " blocked=" + snapshot.blocked + " message=" + snapshot.message);
                if (!snapshot.runKey.equals(originRunKey)) {
                    originRunKey = snapshot.runKey;
                    foregroundFlowUntil = -1L;
                    launchIssues = "";
                }
                if (snapshot.phase == StartupSequence.Phase.WAITING_MAP
                        && snapshot.startedAtElapsedMillis >= 0
                        && foregroundFlowUntil < 0 && desktopVisible()
                        && interactiveAndUnlocked()) {
                    foregroundFlowUntil = snapshot.startedAtElapsedMillis
                            + FOREGROUND_FLOW_WINDOW_MILLIS;
                }
                message = snapshot.message + (launchIssues.length() == 0
                        ? "" : "；" + launchIssues);
                if (snapshot.blocked && snapshot.message.contains("权限")) {
                    message += "；可返回桌面继续，完整自动流程取决于系统权限";
                }
            }
        }, new StartupSequence.Store() {
            @Override public StartupSequence.Snapshot load() {
                String raw = prefs.getString("snapshot", "");
                if (raw.length() == 0) return null;
                try {
                    JSONObject value = new JSONObject(raw);
                    if (value.getInt("schema") != 1) {
                        throw new IllegalStateException("Unknown startup state version");
                    }
                    return new StartupSequence.Snapshot(value.getString("runKey"),
                            new StartupSequence.Config(value.getString("mapPackage"),
                                    value.getString("musicPackage")),
                            StartupSequence.Phase.valueOf(value.getString("phase")),
                            value.getLong("dueAtElapsedMillis"),
                            value.getLong("startedAtElapsedMillis"),
                            value.getLong("lastObservedElapsedMillis"),
                            value.getBoolean("blocked"), value.getString("message"));
                } catch (JSONException failure) {
                    throw new IllegalStateException("Damaged startup state", failure);
                }
            }
            @Override public void save(StartupSequence.Snapshot snapshot) {
                try {
                    JSONObject value = new JSONObject();
                    value.put("schema", 1);
                    value.put("runKey", snapshot.runKey);
                    value.put("mapPackage", snapshot.config.mapPackage);
                    value.put("musicPackage", snapshot.config.musicPackage);
                    value.put("phase", snapshot.phase.name());
                    value.put("dueAtElapsedMillis", snapshot.dueAtElapsedMillis);
                    value.put("startedAtElapsedMillis", snapshot.startedAtElapsedMillis);
                    value.put("lastObservedElapsedMillis", snapshot.lastObservedElapsedMillis);
                    value.put("blocked", snapshot.blocked);
                    value.put("message", snapshot.message);
                    commitOrThrow(prefs.edit().putString("snapshot", value.toString())
                            .putLong("boot-last-elapsed", SystemClock.elapsedRealtime()));
                } catch (JSONException failure) {
                    throw new IllegalStateException("Could not encode startup state", failure);
                }
            }
        });
    }

    private StartupSequence.LaunchResult launchOnMain(StartupSequence.Step step,
            String packageName) {
        if (!interactiveAndUnlocked()) return StartupSequence.LaunchResult.BLOCKED;
        try {
            Intent intent;
            if (step == StartupSequence.Step.HOME) {
                intent = new Intent(app, LauncherActivity.class)
                        .setAction(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP
                                | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            } else {
                String label = step == StartupSequence.Step.MAP ? "高德" : "音乐应用";
                if (app.getPackageName().equals(packageName)) {
                    recordIssue(label + "不能选择本桌面");
                    return StartupSequence.LaunchResult.NOT_FOUND;
                }
                intent = app.getPackageManager().getLaunchIntentForPackage(packageName);
                if (intent == null) {
                    recordIssue(label + "未安装、已禁用或没有可见启动入口");
                    return StartupSequence.LaunchResult.NOT_FOUND;
                }
                intent.setPackage(packageName);
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                        | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
            }
            app.startActivity(intent);
            android.util.Log.i("EadoStartup", "dispatched step=" + step
                    + " target=" + (step == StartupSequence.Step.HOME ? app.getPackageName() : packageName));
            return StartupSequence.LaunchResult.DISPATCHED;
        } catch (ActivityNotFoundException failure) {
            recordIssue("应用启动入口已失效");
            return StartupSequence.LaunchResult.NOT_FOUND;
        } catch (SecurityException failure) {
            recordIssue("系统未允许本次应用启动");
            return StartupSequence.LaunchResult.FAILED;
        } catch (RuntimeException failure) {
            recordIssue("应用启动请求失败");
            return StartupSequence.LaunchResult.FAILED;
        }
    }

    private boolean desktopVisible() {
        Activity activity = desktop.get();
        if (!resumed || !focused || activity == null || activity.isFinishing()) return false;
        if (Build.VERSION.SDK_INT >= 17 && activity.isDestroyed()) return false;
        return activity.getWindow() != null
                && activity.getWindow().getDecorView().getWindowVisibility() == View.VISIBLE
                && activity.hasWindowFocus();
    }

    @SuppressWarnings("deprecation")
    private boolean interactiveAndUnlocked() {
        try {
            PowerManager power = (PowerManager) app.getSystemService(Context.POWER_SERVICE);
            KeyguardManager keyguard = (KeyguardManager) app.getSystemService(Context.KEYGUARD_SERVICE);
            boolean interactive = power != null && (Build.VERSION.SDK_INT >= 20
                    ? power.isInteractive() : power.isScreenOn());
            return interactive && keyguard != null && !keyguard.isKeyguardLocked();
        } catch (RuntimeException failure) {
            return false;
        }
    }

    private boolean overlayGranted() {
        try {
            return Build.VERSION.SDK_INT >= 23 ? Settings.canDrawOverlays(app)
                    : app.checkCallingOrSelfPermission(Manifest.permission.SYSTEM_ALERT_WINDOW)
                    == PackageManager.PERMISSION_GRANTED;
        } catch (RuntimeException failure) {
            return false;
        }
    }

    private String resolveBootToken() {
        BufferedReader reader = null;
        try {
            reader = new BufferedReader(new FileReader("/proc/sys/kernel/random/boot_id"));
            String id = reader.readLine();
            if (id != null && id.matches("[0-9a-fA-F-]{32,40}")) return "boot-id:" + id;
        } catch (Exception ignored) {
        } finally {
            if (reader != null) try { reader.close(); } catch (Exception ignored) { }
        }
        if (Build.VERSION.SDK_INT >= 24) {
            try {
                int count = Settings.Global.getInt(app.getContentResolver(), "boot_count", -1);
                if (count >= 0) return "boot-count:" + count;
            } catch (RuntimeException ignored) { }
        }
        // Do not infer a new boot from a clock correction. Without reliable boot
        // identity, only monotonic rollback proves a different boot; ambiguous
        // cases keep the old run rather than unexpectedly replaying applications.
        String token = prefs.getString("fallback-boot-token", "");
        long last = prefs.getLong("boot-last-elapsed", -1L);
        if (token.length() == 0 || SystemClock.elapsedRealtime() < last) {
            token = "fallback:" + UUID.randomUUID().toString();
            commitOrThrow(prefs.edit().putString("fallback-boot-token", token));
        }
        return token;
    }

    private void registerStateReceiver() {
        if (receiverRegistered) return;
        IntentFilter filter = new IntentFilter();
        filter.addAction(Intent.ACTION_USER_PRESENT);
        filter.addAction(Intent.ACTION_SCREEN_ON);
        filter.addAction(Intent.ACTION_SCREEN_OFF);
        filter.addAction(Intent.ACTION_CLOSE_SYSTEM_DIALOGS);
        if (vehicleProfile()) filter.addAction(IgnitionController.FYT_ACC_ON);
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                app.registerReceiver(stateReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
            } else {
                app.registerReceiver(stateReceiver, filter);
            }
            receiverRegistered = true;
        } catch (RuntimeException ignored) { }
    }

    private final BroadcastReceiver stateReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (intent == null) return;
            String action = intent.getAction();
            if (Intent.ACTION_SCREEN_OFF.equals(action)) {
                foregroundFlowUntil = -1L;
                main.removeCallbacks(restoreAfterWake);
                cancelWakeVerification();
                wakePolicy.screenOff(SystemClock.elapsedRealtime(), mayRestoreVehicleSession());
                if (wakePolicy.sleepingAt() >= 0) {
                    if (sequence != null && pendingColdBoot.isEmpty()) sequence.cancel("车机已休眠");
                    android.util.Log.i("EadoStartup", "vehicle screen off recorded");
                    try {
                        prefs.edit().putLong(SLEEP_AT, wakePolicy.sleepingAt()).putString(SLEEP_BOOT, resolveBootToken())
                                .putLong(SLEEP_VERSION, packageVersion()).commit();
                    } catch (RuntimeException unavailable) { wakePolicy.cancel(); clearSavedSleep(); }
                } else clearSavedSleep();
                main.removeCallbacks(retryColdBoot);
            } else if (Intent.ACTION_SCREEN_ON.equals(action) || Intent.ACTION_USER_PRESENT.equals(action)) {
                if (wakePolicy.sleepingAt() >= 0) android.util.Log.i("EadoStartup", "vehicle wake settling");
                if (!pendingColdBoot.isEmpty()) {
                    main.removeCallbacks(retryColdBoot);
                    main.postDelayed(retryColdBoot, VEHICLE_WAKE_SETTLE_MILLIS);
                } else scheduleWakeRestore();
            } else if (IgnitionController.FYT_ACC_ON.equals(action)) {
                onVehiclePowerUp(false);
            }
            if (Intent.ACTION_CLOSE_SYSTEM_DIALOGS.equals(action)) {
                String reason = intent.getStringExtra("reason");
                if ("homekey".equals(reason) || "recentapps".equals(reason)) {
                    cancelForUserAction("用户已切换界面，启动流程已停止");
                    return;
                }
            }
            if (sequence != null) sequence.onConditionsChanged();
        }
    };

    private void recordIssue(String detail) {
        if (launchIssues.indexOf(detail) >= 0) return;
        launchIssues = launchIssues.length() == 0 ? detail : launchIssues + "；" + detail;
    }

    private void failClosed(String detail) {
        foregroundFlowUntil = -1L;
        if (sequence != null) sequence.cancel(detail);
        message = detail;
    }

    private static void commitOrThrow(SharedPreferences.Editor editor) {
        if (!editor.commit()) throw new IllegalStateException("Could not persist startup state");
    }

    private void onMain(Runnable callback) {
        if (Looper.myLooper() == Looper.getMainLooper()) callback.run();
        else main.post(callback);
    }
}
