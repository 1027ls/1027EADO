package cn.eado1027.phone;

import android.Manifest;
import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.SystemClock;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** User-started phone GPS recording. No boot receiver or background start is required. */
public final class PhoneTrackService extends Service {
    private static final String START = "cn.eado1027.phone.START_PHONE_TRACK";
    private static final String STOP = "cn.eado1027.phone.STOP_PHONE_TRACK";
    private static final String CHANNEL = "phone-gps-recording-v1";
    private static final int NOTIFICATION = 102704, MAGIC = 0x45415031;
    // Leave room under the store's 8 MiB GPX limit even with full-precision doubles.
    private static final int MAX_POINTS = 48000;
    private static volatile PhoneTrackService instance;
    private static volatile boolean speedDisplayActive;
    private static volatile Snapshot current = new Snapshot(false, false, false, 0, 0, 0, "尚未开始记录");

    public static final class Snapshot {
        public final boolean recording, starting, speedKnown;
        public final double speedKmh;
        public final int pointCount;
        public final long startedAtMillis;
        public final String status;
        private Snapshot(boolean recording, boolean starting, boolean speedKnown, double speedKmh,
                         int pointCount, long startedAtMillis, String status) {
            this.recording = recording; this.starting = starting; this.speedKnown = speedKnown;
            this.speedKmh = speedKmh; this.pointCount = pointCount;
            this.startedAtMillis = startedAtMillis; this.status = status;
        }
    }

    public static Snapshot snapshot() { return current; }

    /** MainActivity owns this foreground-only speed display; GPS recording is independent. */
    public static synchronized void setSpeedDisplayActive(boolean active) {
        speedDisplayActive = active;
        if (!active) {
            Snapshot previous = current;
            current = new Snapshot(previous.recording, previous.starting, false, 0,
                    previous.pointCount, previous.startedAtMillis, previous.status);
        }
    }

    /** Call from a visible Activity after its location permission result or a user tap. */
    public static synchronized boolean start(Context context) {
        if (!(context instanceof Activity) || ((Activity) context).isFinishing()
                || ((Activity) context).isDestroyed()) return false;
        if (context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            current = new Snapshot(false, false, false, 0, 0, 0, "请先允许精确定位");
            return false;
        }
        if (instance != null && (instance.stopping || instance.destroyed)) return false;
        if (current.recording || current.starting) return true;
        current = new Snapshot(false, true, false, 0, 0, 0, "正在准备定位记录");
        try {
            context.startForegroundService(new Intent(context, PhoneTrackService.class).setAction(START));
            return true;
        } catch (RuntimeException failure) {
            current = new Snapshot(false, false, false, 0, 0, 0, "请在应用前台重新开始记录");
            return false;
        }
    }

    public static synchronized void stop(Context context) {
        PhoneTrackService active = instance;
        if (active != null) active.requestFinish("记录已保存");
        else {
            context.stopService(new Intent(context, PhoneTrackService.class));
            if (current.starting) current = new Snapshot(false, false, false, 0, 0, 0, "已取消开始记录");
        }
    }

    private final ArrayList<TripStore.Point> points = new ArrayList<>();
    private HandlerThread thread;
    private Handler work;
    private LocationManager locations;
    private NotificationManager notifications;
    private DataOutputStream journal;
    private FileOutputStream raw;
    private File pending;
    private volatile boolean stopping, destroyed;
    private boolean recording;
    private long beganAt, lastFixElapsed, lastSavedElapsed, lastSyncElapsed;
    private Location lastSavedFix, lastAcceptedFix;
    private long lastAcceptedTime;

    private final LocationListener listener = new LocationListener() {
        @Override public void onLocationChanged(Location location) { accept(location); }
        @Override public void onProviderDisabled(String provider) { if (recording) publish(false, 0, "定位已关闭，已录点仍保留"); }
        @Override public void onProviderEnabled(String provider) { if (recording) publish(false, 0, "正在等待 GPS 定位"); }
        @Override public void onStatusChanged(String provider, int status, Bundle extras) { }
    };
    private final Runnable staleCheck = new Runnable() {
        @Override public void run() {
            if (!recording || stopping || destroyed) return;
            if (lastFixElapsed == 0 || SystemClock.elapsedRealtime() - lastFixElapsed > 5000)
                publish(false, 0, "正在等待有效 GPS 定位");
            work.postDelayed(this, 2000);
        }
    };

    @Override public void onCreate() {
        super.onCreate();
        instance = this;
        pending = new File(getFilesDir(), "phone-track-recording-v1.pending");
        locations = (LocationManager) getSystemService(LOCATION_SERVICE);
        notifications = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        NotificationChannel channel = new NotificationChannel(CHANNEL, "手机定位记录", NotificationManager.IMPORTANCE_LOW);
        channel.setShowBadge(false);
        notifications.createNotificationChannel(channel);
        thread = new HandlerThread("phone-gps-recorder"); thread.start();
        work = new Handler(thread.getLooper());
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && STOP.equals(intent.getAction())) {
            requestFinish("记录已保存");
            return START_NOT_STICKY;
        }
        if (intent == null || !START.equals(intent.getAction())) { stopSelf(); return START_NOT_STICKY; }
        try {
            Notification note = notification();
            if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIFICATION, note, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION);
            else startForeground(NOTIFICATION, note);
            work.post(this::begin);
        } catch (RuntimeException denied) {
            current = new Snapshot(false, false, false, 0, 0, 0, "系统未允许位置前台服务，请重新检查定位权限");
            stopSelf();
        }
        return START_NOT_STICKY;
    }

    private void begin() {
        if (recording || stopping || destroyed) return;
        try {
            recoverPending();
            if (destroyed || stopping) return;
            if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED)
                throw new SecurityException("Location permission missing");
            beganAt = System.currentTimeMillis();
            raw = new FileOutputStream(pending, false);
            journal = new DataOutputStream(raw);
            journal.writeInt(MAGIC); journal.writeLong(beganAt); journal.flush(); raw.getFD().sync();
            lastSyncElapsed = SystemClock.elapsedRealtime();
            recording = true;
            publish(false, 0, "正在等待 GPS 定位");
            locations.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000, 0f, listener, work.getLooper());
            work.postDelayed(staleCheck, 2000);
        } catch (IOException | RuntimeException failure) {
            requestFinish(failure instanceof SecurityException ? "定位权限不可用，已录部分已保留" : "暂时无法开始，未完成记录仍保留");
        }
    }

    private void recoverPending() throws IOException {
        if (!pending.exists()) return;
        List<TripStore.Point> recovered = new ArrayList<>();
        try (DataInputStream in = new DataInputStream(new FileInputStream(pending))) {
            if (in.readInt() != MAGIC || in.readLong() <= 0) throw new IOException("Invalid phone journal");
            long previous = 0;
            while (in.available() >= 24) {
                double lat = in.readDouble(), lon = in.readDouble(); long when = in.readLong();
                if (!valid(lat, lon, when) || when <= previous) throw new IOException("Invalid phone fix");
                if (recovered.size() >= MAX_POINTS) throw new IOException("Phone journal too large");
                recovered.add(new TripStore.Point(lat, lon, when)); previous = when;
            }
            // A partial final record after process/power loss is ignored, never fabricated.
        } catch (EOFException incompleteHeader) { throw new IOException("Incomplete phone journal", incompleteHeader); }
        if (recovered.size() >= 2) new TripStore(this).savePhoneTrip(recovered);
        if (!pending.delete() && pending.exists()) throw new IOException("Cannot clear recovered phone journal");
    }

    private void accept(Location fix) {
        if (!recording || stopping || destroyed || fix == null || !fix.hasAccuracy() || !Float.isFinite(fix.getAccuracy())
                || fix.getAccuracy() <= 0 || fix.getAccuracy() > 100) return;
        long now = SystemClock.elapsedRealtime(), elapsed = fix.getElapsedRealtimeNanos() / 1000000;
        if (elapsed <= 0 || elapsed > now + 1000 || now - elapsed > 10000 || elapsed <= lastFixElapsed) return;
        long when = System.currentTimeMillis() - Math.max(0, now - elapsed);
        if (!valid(fix.getLatitude(), fix.getLongitude(), when)) return;
        if (lastAcceptedFix != null) {
            double seconds = (elapsed - lastFixElapsed) / 1000d;
            if (seconds <= 0 || fix.distanceTo(lastAcceptedFix) > 90 * seconds + fix.getAccuracy() + lastAcceptedFix.getAccuracy()) return;
        }
        lastFixElapsed = elapsed;
        lastAcceptedFix = new Location(fix); lastAcceptedTime = when;
        boolean known = speedDisplayActive && fix.hasSpeed() && Float.isFinite(fix.getSpeed()) && fix.getSpeed() >= 0 && fix.getSpeed() <= 90
                && (!fix.hasSpeedAccuracy() || fix.getSpeedAccuracyMetersPerSecond() <= 8);
        double kmh = known ? fix.getSpeed() * 3.6 : 0;
        boolean append = lastSavedFix == null || elapsed - lastSavedElapsed >= 30000
                || (elapsed - lastSavedElapsed >= 2000 && fix.distanceTo(lastSavedFix) >= Math.max(4, Math.min(12, fix.getAccuracy() * .35f)));
        if (append && !points.isEmpty() && when <= points.get(points.size() - 1).timeMillis) append = false;
        if (append && lastSavedFix != null) {
            double seconds = (elapsed - lastSavedElapsed) / 1000d;
            if (seconds <= 0 || fix.distanceTo(lastSavedFix) > 90 * seconds + fix.getAccuracy() + lastSavedFix.getAccuracy()) return;
        }
        try {
            if (append) {
                journal.writeDouble(fix.getLatitude()); journal.writeDouble(fix.getLongitude()); journal.writeLong(when);
                if (now - lastSyncElapsed >= 5000) { journal.flush(); raw.getFD().sync(); lastSyncElapsed = now; }
                points.add(new TripStore.Point(fix.getLatitude(), fix.getLongitude(), when));
                lastSavedElapsed = elapsed; lastSavedFix = new Location(fix);
            }
            publish(known, kmh, "正在记录手机定位");
            if (points.size() >= MAX_POINTS) requestFinish("本段记录已保存");
        } catch (IOException failure) { requestFinish("写入中断，已写入点保留供下次恢复"); }
    }

    private static boolean valid(double lat, double lon, long time) {
        return Double.isFinite(lat) && Double.isFinite(lon) && lat >= -90 && lat <= 90 && lon >= -180 && lon <= 180
                && (lat != 0 || lon != 0) && time > 0;
    }

    private void publish(boolean known, double kmh, String message) {
        synchronized (PhoneTrackService.class) {
            boolean visibleSpeed = known && speedDisplayActive && recording && !stopping;
            current = new Snapshot(recording && !stopping, false, visibleSpeed,
                    visibleSpeed ? kmh : 0, points.size(), beganAt, message);
        }
    }

    private void requestFinish(String message) {
        synchronized (this) {
            if (stopping || destroyed) return;
            stopping = true;
        }
        work.post(() -> { saveSession(message); stopSelf(); });
    }

    private void saveSession(String message) {
        work.removeCallbacks(staleCheck);
        if (locations != null) { try { locations.removeUpdates(listener); } catch (RuntimeException ignored) { } }
        boolean hadJournal = journal != null;
        recording = false;
        try {
            // Keep the final real fix even when the distance-based sampler skipped it.
            if (journal != null && lastAcceptedFix != null && points.size() < MAX_POINTS
                    && (points.isEmpty() || lastAcceptedTime > points.get(points.size() - 1).timeMillis)) {
                journal.writeDouble(lastAcceptedFix.getLatitude()); journal.writeDouble(lastAcceptedFix.getLongitude());
                journal.writeLong(lastAcceptedTime);
                points.add(new TripStore.Point(lastAcceptedFix.getLatitude(), lastAcceptedFix.getLongitude(), lastAcceptedTime));
            }
            if (journal != null) { journal.flush(); raw.getFD().sync(); journal.close(); journal = null; raw = null; }
            if (hadJournal) {
                if (points.size() >= 2) new TripStore(this).savePhoneTrip(new ArrayList<>(points));
                else message = "有效定位点不足，未生成行程";
                if (!pending.delete() && pending.exists()) throw new IOException("Cannot clear phone journal");
            }
        } catch (IOException | RuntimeException failed) {
            message = "未能完成保存，已录点保留供下次开启时恢复";
            try { if (journal != null) journal.close(); } catch (IOException ignored) { }
            journal = null; raw = null;
        }
        current = new Snapshot(false, false, false, 0, points.size(), beganAt, message);
    }

    private Notification notification() {
        Notification.Builder builder = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_menu_mylocation).setContentTitle("1027EADO · 手机定位记录")
                .setContentText("轨迹记录进行中，点按可打开应用")
                .setVisibility(Notification.VISIBILITY_SECRET)
                .setOngoing(true).setOnlyAlertOnce(true).setCategory(Notification.CATEGORY_SERVICE);
        Intent launch = getPackageManager().getLaunchIntentForPackage(getPackageName());
        if (launch != null) builder.setContentIntent(PendingIntent.getActivity(this, 1, launch,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE));
        PendingIntent stop = PendingIntent.getService(this, 2, new Intent(this, PhoneTrackService.class).setAction(STOP),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        builder.addAction(new Notification.Action.Builder(android.R.drawable.ic_media_pause, "停止并保存", stop).build());
        return builder.build();
    }

    @Override public void onDestroy() {
        destroyed = true;
        if (work != null) work.post(() -> {
            if (journal != null || recording) saveSession("记录已保存");
            else if (current.starting) current = new Snapshot(false, false, false, 0, points.size(), beganAt, "记录已结束");
            if (instance == this) instance = null;
            thread.quitSafely();
        });
        stopForeground(STOP_FOREGROUND_REMOVE);
        super.onDestroy();
    }
    @Override public IBinder onBind(Intent intent) { return null; }
}
