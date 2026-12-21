package cn.eado1027.track;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import java.io.File;
import java.io.IOException;

public final class TrackService extends Service {
    // A volatile snapshot for the dashboard. Only accepted fixes contribute, never raw GPS callbacks.
    private static volatile long tripStartElapsed;
    private static volatile int tripMeters;
    private Location tripLastFix;
    private double tripDistance;

    static String currentTrip() {
        long start = tripStartElapsed;
        if (start <= 0) return "";
        long minutes = Math.max(0L, android.os.SystemClock.elapsedRealtime() - start) / 60000L;
        return String.format(java.util.Locale.CHINA, "%.1f km  |  %d 分钟", tripMeters/1000.0, minutes);
    }
    private void tripPoint(Location point) {
        if (tripLastFix != null) {
            long gap = point.getElapsedRealtimeNanos() - tripLastFix.getElapsedRealtimeNanos();
            if (gap > 0 && gap <= 90000000000L) tripDistance += tripLastFix.distanceTo(point);
        }
        tripMeters = (int)Math.round(tripDistance);
        tripLastFix = new Location(point);
    }
    private void clearTripDisplay() {
        tripStartElapsed = 0;
        tripDistance = tripMeters = 0;
        tripLastFix = null;
    }

    public static final String ACTION_POWER_UP = "cn.eado1027.track.action.POWER_UP";
    private static final String ID = "track";
    private static final String TAG = "EADOTrackLifecycle";
    private static final int NOTIFICATION = 1027;
    private static final long TICK_MS = 5_000L;
    private static final long WARM_MS = 70_000L;
    private static final long PROBE_MS = 30_000L;
    private static final long REST_MS = 25_000L;
    private static final long RECENT_MS = 15_000L;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final MotionPolicy policy = new MotionPolicy();
    private LocationManager manager;
    private NotificationManager notifications;
    private TripStore store;
    private HotspotCoordinator hotspot;
    private IgnitionController ignition;
    private boolean running, passive, registered, storageError, shuttingDown;
    private String activeProvider, currentStatus;
    private long warmUntil, probeUntil, nextProbe, lastFix, lastSeenNanos;
    private Location seed;

    private static abstract class FixListener implements LocationListener {
        @Override public void onStatusChanged(String p, int s, Bundle e) { }
        @Override public void onProviderEnabled(String p) { }
        @Override public void onProviderDisabled(String p) { }
    }

    private final LocationListener direct = new FixListener() {
        @Override public void onLocationChanged(Location fix) { onFix(fix); }
    };
    private final LocationListener observed = new FixListener() {
        @Override public void onLocationChanged(Location fix) { onFix(fix); }
    };

    private final BroadcastReceiver deviceEvents = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (!running) return;
            String action = intent.getAction();
            if (Intent.ACTION_SCREEN_OFF.equals(action)) {
                // An ordinary screen-off (including a manual one) does not end a trip.
                Log.i(TAG, "screen_off: checkpoint only");
                try { store.flushPending(); }
                catch (IOException error) { Log.w(TAG, "screen-off checkpoint deferred", error); }
            } else if (Intent.ACTION_SCREEN_ON.equals(action) || Intent.ACTION_USER_PRESENT.equals(action)
                    || LocationManager.PROVIDERS_CHANGED_ACTION.equals(action)) {
                if (!LocationManager.PROVIDERS_CHANGED_ACTION.equals(action)) Log.i(TAG, "wake: prioritize GPS");
                warmUntil = SystemClock.elapsedRealtime() + WARM_MS;
                schedule(0L);
            }
        }
    };

    private final Runnable timer = new Runnable() {
        @Override public void run() {
            if (!running) return;
            try {
                maintain();
            } catch (IOException error) {
                failStorage();
            }
            if (running) schedule(TICK_MS);
        }
    };

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (!DesktopSession.isActive()) { stopSelf(); return START_NOT_STICKY; }
        if (shuttingDown) return START_NOT_STICKY;
        if (running) {
            if (intent != null && ACTION_POWER_UP.equals(intent.getAction()) && ignition != null)
                ignition.onPowerUpRequested();
            return START_NOT_STICKY;
        }
        notifications = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel channel = new NotificationChannel(ID, "自动记录轨迹", NotificationManager.IMPORTANCE_LOW);
            channel.setShowBadge(false);
            notifications.createNotificationChannel(channel);
        }
        try {
            startForeground(NOTIFICATION, notification("等待车机定位"));
        } catch (RuntimeException error) {
            status("系统未允许后台定位服务，请从应用打开。");
            stopSelf();
            return START_NOT_STICKY;
        }
        if (!Settings.prefs(this).getBoolean(Settings.ENABLED, false) || !Settings.fine(this)) {
            status("未开启，或没有精确定位权限。");
            stopSelf();
            return START_NOT_STICKY;
        }
        manager = (LocationManager) getSystemService(LOCATION_SERVICE);
        store = new TripStore(new File(getFilesDir(), "trips"));
        try {
            store.recover();
            archiveChanged();
        } catch (IOException error) {
            failStorage();
            return START_NOT_STICKY;
        }
        running = true;
        hotspot = HotspotCoordinator.get(this);
        hotspot.serviceActive(true);
        IntentFilter filter = new IntentFilter(Intent.ACTION_SCREEN_ON);
        filter.addAction(Intent.ACTION_SCREEN_OFF);
        filter.addAction(Intent.ACTION_USER_PRESENT);
        filter.addAction(LocationManager.PROVIDERS_CHANGED_ACTION);
        // These Android lifecycle broadcasts are registered dynamically while recording is enabled.
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(deviceEvents, filter, Context.RECEIVER_NOT_EXPORTED);
        else registerReceiver(deviceEvents, filter);
        registered = true;
        ignition = new IgnitionController(this, new IgnitionController.Listener() {
            @Override public void onPowerUp() {
                if (!running || shuttingDown) return;
                Log.i(TAG, "power_up: prioritize GPS without splitting active trip");
                warmUntil = SystemClock.elapsedRealtime() + WARM_MS;
                schedule(0L);
            }
            @Override public void onSystemShutdown() { if (running) finishBeforeShutdown(); }
        });
        ignition.start();
        warmUntil = SystemClock.elapsedRealtime() + WARM_MS;
        if (intent != null && ACTION_POWER_UP.equals(intent.getAction())) ignition.onPowerUpRequested();
        schedule(0L);
        return START_NOT_STICKY;
    }

    private Notification notification(String message) {
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, LauncherActivity.class),
                PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0));
        Notification.Builder builder = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, ID) : new Notification.Builder(this);
        return builder.setSmallIcon(R.drawable.ic_notify).setContentTitle("1027EADO 自动轨迹")
                .setContentText(message).setContentIntent(open).setOnlyAlertOnce(true)
                .setShowWhen(false).setOngoing(true).build();
    }

    private void status(String value) {
        if (value.equals(currentStatus)) return;
        currentStatus = value;
        Settings.prefs(this).edit().putString(Settings.STATUS, value).apply();
        if (running) {
            try { notifications.notify(NOTIFICATION, notification(value)); }
            catch (RuntimeException ignored) { }
        }
    }

    private void schedule(long delay) {
        handler.removeCallbacks(timer);
        handler.postDelayed(timer, delay);
    }

    private void maintain() throws IOException {
        if (!Settings.fine(this)) {
            status("请授予精确定位权限。");
            running = false;
            stopSelf();
            return;
        }
        long now = SystemClock.elapsedRealtime();
        if (policy.shouldStop(now)) closeTrip(now, "定位长时间中断 · 已保存已录部分");
        if (store.isOpen()) store.checkpoint();
        String provider = provider();
        if (provider == null) {
            removeDirect();
            status(policy.isRecording() ? "定位已关闭 · 保留已录部分" : "未找到可用定位 · 请打开车机定位");
            return;
        }
        if (!passive) {
            try {
                manager.requestLocationUpdates(LocationManager.PASSIVE_PROVIDER, 0L, 0f, observed, Looper.getMainLooper());
                passive = true;
            } catch (RuntimeException ignored) { }
        }
        if (!policy.isRecording() && now >= warmUntil && now >= probeUntil && now >= nextProbe) {
            probeUntil = now + PROBE_MS;
            nextProbe = probeUntil + REST_MS;
        }
        boolean listen = policy.isRecording() || policy.hasPendingStart(now) || now < warmUntil || now < probeUntil;
        if (listen) {
            if (!provider.equals(activeProvider)) {
                removeDirect();
                try {
                    manager.requestLocationUpdates(provider, 2_000L, 0f, direct, Looper.getMainLooper());
                    activeProvider = provider;
                } catch (RuntimeException ignored) {
                    status("系统没有提供车机定位，请检查权限。");
                    return;
                }
            }
        } else {
            removeDirect();
        }
        if (policy.isRecording()) status(now - lastFix > RECENT_MS ? "正在记录 · 暂无可靠定位" : "正在记录行驶轨迹");
        else if (lastFix == 0L || now - lastFix > 100_000L) status("已开启 · 等待可靠的车机定位");
        else status("已开启 · 等待车辆行驶");
    }

    private String provider() {
        try {
            if (manager.isProviderEnabled(LocationManager.GPS_PROVIDER)) return LocationManager.GPS_PROVIDER;
        } catch (RuntimeException ignored) { }
        try {
            if (manager.isProviderEnabled("fused")) return "fused";
        } catch (RuntimeException ignored) { }
        return null;
    }

    // Same process and main looper as the dashboard. No coordinates or additional GPS requests.
    static final JadeSignal visualMotion = new JadeSignal();

    private void onFix(Location fix) {
        if (!running || fix == null || !fix.hasAccuracy()) return;
        String source = fix.getProvider();
        if (!LocationManager.GPS_PROVIDER.equals(source) && !"fused".equals(source)) return;
        long nanos = fix.getElapsedRealtimeNanos();
        long elapsed = nanos / 1_000_000L;
        long now = SystemClock.elapsedRealtime();
        if (nanos <= lastSeenNanos || elapsed > now + 1_000L || now - elapsed > RECENT_MS) return;
        lastSeenNanos = nanos;
        if (fix.hasSpeed()) visualMotion.sample(fix.getSpeed(),fix.getAccuracy(),elapsed,now);
        MotionPolicy.Action action = policy.onFix(fix.getLatitude(), fix.getLongitude(), fix.getAccuracy(),
                fix.hasSpeed() ? fix.getSpeed() : Float.NaN, elapsed);
        if (action == MotionPolicy.Action.IGNORE) return;
        lastFix = elapsed;
        try {
            switch (action) {
                case START:
                    long when = time(fix, now);
                    long delta = (nanos - (seed == null ? 0L : seed.getElapsedRealtimeNanos())) / 1_000_000L;
                    boolean prepend = seed != null && delta > 0 && delta <= RECENT_MS && seed.distanceTo(fix) <= 350f;
                    store.begin(prepend ? when - delta : when);
                    if (prepend) store.append(seed.getLatitude(), seed.getLongitude(), when - delta);
                    store.append(fix.getLatitude(), fix.getLongitude(), when);
                    clearTripDisplay();
                    if (prepend) tripPoint(seed);
                    tripPoint(fix);
                    tripStartElapsed = prepend ? elapsed - delta : elapsed;
                    seed = null;
                    status("正在记录行驶轨迹");
                    schedule(0L);
                    break;
                case RECORD:
                    store.append(fix.getLatitude(), fix.getLongitude(), time(fix, now));
                    tripPoint(fix);
                    break;
                case STOP:
                    closeTrip(now);
                    seed = new Location(fix);
                    break;
                default:
                    if (!policy.isRecording()) {
                        seed = new Location(fix);
                        if (policy.hasPendingStart(now) && activeProvider == null) schedule(0L);
                    }
            }
        } catch (IOException error) {
            failStorage();
        }
    }

    private static long time(Location fix, long now) {
        long systemTime = System.currentTimeMillis() - Math.max(0L, now - fix.getElapsedRealtimeNanos() / 1_000_000L);
        long fixTime = fix.getTime();
        return Math.abs(systemTime - fixTime) < 60_000L ? fixTime : systemTime;
    }

    private void closeTrip(long now) throws IOException {
        closeTrip(now, "行程已结束 · 等待下一次行驶");
    }

    private void closeTrip(long now, String message) throws IOException {
        if (store.isOpen()) {
            store.finish(); clearTripDisplay();
            archiveChanged();
        }
        warmUntil = probeUntil = now;
        nextProbe = now + REST_MS;
        status(message);
    }

    private void finishBeforeShutdown() {
        shuttingDown = true;
        running = false;
        handler.removeCallbacks(timer);
        try {
            if (store.isOpen()) {
                // Keep a recoverable journal even if the OS cuts power during GPX finalization.
                store.flushPending();
                store.finish(); clearTripDisplay();
                archiveChanged();
                status("系统关机 · 行程已归档");
            }
            Log.i(TAG, "shutdown: completed");
        } catch (IOException error) {
            Log.w(TAG, "shutdown: preserve journal for next boot", error);
            status("系统关机 · 未完成归档，下次启动将尝试恢复");
        } finally {
            stopSelf();
        }
    }

    private void archiveChanged() {
        Settings.prefs(this).edit().putLong(Settings.ARCHIVE, SystemClock.elapsedRealtime()).apply();
    }

    private void failStorage() {
        clearTripDisplay();
        storageError = true;
        status("保存失败 · 请检查车机剩余空间并重新开启");
        running = false;
        Settings.prefs(this).edit().putBoolean(Settings.ENABLED, false).commit();
        stopSelf();
    }

    private void removeDirect() {
        if (manager != null && activeProvider != null) {
            try { manager.removeUpdates(direct); } catch (RuntimeException ignored) { }
            activeProvider = null;
        }
    }

    @Override public void onTaskRemoved(Intent rootIntent) {
        DesktopSession.endCurrent(this);
        stopSelf();
        super.onTaskRemoved(rootIntent);
    }

    @Override public void onDestroy() {
        visualMotion.reset();
        clearTripDisplay();
        running = false;
        if (ignition != null) ignition.stop();
        if (hotspot != null) hotspot.serviceActive(false);
        handler.removeCallbacksAndMessages(null);
        removeDirect();
        if (passive && manager != null) {
            try { manager.removeUpdates(observed); } catch (RuntimeException ignored) { }
        }
        if (registered) unregisterReceiver(deviceEvents);
        if (!shuttingDown && !storageError && store != null && store.isOpen()) {
            try { store.finish(); clearTripDisplay(); archiveChanged(); }
            catch (IOException ignored) { status("未能结束保存 · 下次启动会恢复已写入的点"); }
        }
        stopForeground(true);
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
