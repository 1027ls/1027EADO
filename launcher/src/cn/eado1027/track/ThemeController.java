package cn.eado1027.track;

import android.content.ComponentCallbacks;
import android.content.ContentResolver;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.database.ContentObserver;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;

/** Appearance following qzm's verified Changan Settings.System.car_mode source. */
public final class ThemeController {
    public static final int MODE_FOLLOW_HEADLIGHTS = ThemePolicy.MODE_FOLLOW_HEADLIGHTS;
    public static final int MODE_DAY = ThemePolicy.MODE_DAY;
    public static final int MODE_NIGHT = ThemePolicy.MODE_NIGHT;
    public static final int MODE_SYSTEM = ThemePolicy.MODE_SYSTEM;

    public interface Listener { void onThemeChanged(Theme theme); }
    public static final class Theme {
        public final int mode;
        public final boolean night, vehicleSignalAvailable;
        /** Compatibility status field; the verified mapping needs no calibration. */
        public final boolean needsCalibration = false;
        public final int rawVehicleValue;
        /** Age of the last valid setting read, not of an observed light change. */
        public final long vehicleSignalAgeMillis;
        public final String source, status;
        private Theme(int mode, boolean night, boolean available, int rawValue,
                long age, String source, String status) {
            this.mode = mode; this.night = night; vehicleSignalAvailable = available;
            rawVehicleValue = rawValue; vehicleSignalAgeMillis = age;
            this.source = source; this.status = status;
        }
    }

    private final Context app;
    private final ContentResolver resolver;
    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final SharedPreferences prefs;
    private boolean started, observing;
    private int mode, rawVehicleValue = -1;
    private long readAtElapsed = -1;
    private String readStatus = "";
    private volatile Theme theme;

    public ThemeController(Context context, Listener listener) {
        Context application = context.getApplicationContext();
        app = application == null ? context : application;
        resolver = app.getContentResolver();
        this.listener = listener;
        prefs = app.getSharedPreferences("desktop-theme-v1", Context.MODE_PRIVATE);
        try { mode = ThemePolicy.normalizeMode(prefs.getInt("mode", MODE_FOLLOW_HEADLIGHTS)); }
        catch (RuntimeException invalidPreference) { mode = MODE_FOLLOW_HEADLIGHTS; }
        // Previous experiment's calibration preferences have no effect.
        theme = evaluate();
    }
    public void start() {
        onMain(new Runnable() { @Override public void run() {
            if (!started) {
                started = true;
                app.registerComponentCallbacks(configurationListener);
            }
            refreshOnMain();
        }});
    }
    public void stop() {
        onMain(new Runnable() { @Override public void run() {
            if (!started) return;
            started = false;
            stopObserving();
            app.unregisterComponentCallbacks(configurationListener);
            main.removeCallbacksAndMessages(null);
            rawVehicleValue = -1; readAtElapsed = -1;
            // Keep the last appearance until the next start rereads current state.
        }});
    }
    /** Recheck the provider after returning to the desktop. */
    public void refresh() {
        onMain(new Runnable() { @Override public void run() { refreshOnMain(); }});
    }
    public Theme getTheme() { return theme; }
    public boolean isNight() { return theme.night; }
    public int getMode() { return theme.mode; }
    public void setMode(final int selectedMode) {
        onMain(new Runnable() { @Override public void run() {
            int selected = ThemePolicy.normalizeMode(selectedMode);
            try {
                if (!prefs.edit().putInt("mode", selected).commit()) {
                    report("外观设置未能保存，请重试"); return;
                }
            } catch (RuntimeException unavailable) {
                report("外观设置未能保存，请重试"); return;
            }
            mode = selected; refreshOnMain();
        }});
    }
    private void refreshOnMain() {
        if (started && mode == MODE_FOLLOW_HEADLIGHTS) {
            startObserving();
            readVehicleSetting();
        } else {
            stopObserving(); rawVehicleValue = -1; readAtElapsed = -1; readStatus = "";
        }
        update();
    }
    private void startObserving() {
        if (observing) return;
        try {
            resolver.registerContentObserver(Settings.System.getUriFor(
                    ThemePolicy.CHANGAN_CAR_MODE_KEY), true, vehicleObserver);
            observing = true;
        } catch (RuntimeException unavailable) { observing = false; }
    }
    private void stopObserving() {
        if (!observing) return;
        observing = false;
        try { resolver.unregisterContentObserver(vehicleObserver); }
        catch (RuntimeException unavailable) { /* Already removed/provider unavailable. */ }
    }
    private void readVehicleSetting() {
        rawVehicleValue = -1; readAtElapsed = -1; readStatus = "";
        try {
            int value = Settings.System.getInt(resolver, ThemePolicy.CHANGAN_CAR_MODE_KEY, -1);
            rawVehicleValue = value;
            if (ThemePolicy.fromChanganCarMode(value) != ThemePolicy.VehicleState.UNKNOWN) {
                readAtElapsed = SystemClock.elapsedRealtime();
            }
        } catch (SecurityException denied) { readStatus = "车机未允许读取大灯状态"; }
        catch (RuntimeException unavailable) { readStatus = "大灯状态暂不可读取"; }
    }
    private Theme evaluate() {
        boolean systemNight = (app.getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        ThemePolicy.Decision result = ThemePolicy.resolve(mode,
                ThemePolicy.fromChanganCarMode(rawVehicleValue), systemNight);
        String source, status;
        if (mode == MODE_DAY) { source = "手动"; status = "白天模式"; }
        else if (mode == MODE_NIGHT) { source = "手动"; status = "夜间模式"; }
        else if (mode == MODE_SYSTEM) {
            source = "Android系统";
            status = "跟随系统" + (result.night ? " · 夜间" : " · 白天");
        } else if (result.vehicleSignalAvailable) {
            source = "长安大灯";
            status = "跟随大灯" + (result.night ? " · 夜间" : " · 白天");
            if (started && !observing) status += " · 自动更新暂不可用";
        } else {
            source = "未获取车辆状态";
            status = readStatus.isEmpty() ? "尚未获取大灯状态，暂用白色"
                    : readStatus + "，暂用白色";
        }
        long age = readAtElapsed < 0 ? -1
                : Math.max(0, SystemClock.elapsedRealtime() - readAtElapsed);
        return new Theme(mode, result.night, result.vehicleSignalAvailable,
                rawVehicleValue, age, source, status);
    }
    private final ContentObserver vehicleObserver = new ContentObserver(main) {
        @Override public void onChange(boolean selfChange) { changed(); }
        @Override public void onChange(boolean selfChange, Uri uri) { changed(); }
        private void changed() {
            if (!started || mode != MODE_FOLLOW_HEADLIGHTS) return;
            // Read current state; a delayed callback cannot replay an old event value.
            readVehicleSetting(); update();
        }
    };
    private final ComponentCallbacks configurationListener = new ComponentCallbacks() {
        @Override public void onConfigurationChanged(Configuration configuration) {
            // Android uiMode is a source only for explicit SYSTEM mode.
            onMain(new Runnable() { @Override public void run() {
                if (started) refreshOnMain();
            }});
        }
        @Override public void onLowMemory() { }
    };
    private void update() { theme = evaluate(); notifyListener(); }
    private void report(String status) {
        Theme previous = evaluate();
        theme = new Theme(previous.mode, previous.night, previous.vehicleSignalAvailable,
                previous.rawVehicleValue, previous.vehicleSignalAgeMillis, previous.source, status);
        notifyListener();
    }
    private void notifyListener() { if (listener != null) listener.onThemeChanged(theme); }
    private void onMain(Runnable action) {
        if (Looper.myLooper() == Looper.getMainLooper()) action.run(); else main.post(action);
    }
}
