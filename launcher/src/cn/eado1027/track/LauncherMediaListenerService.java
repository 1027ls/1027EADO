package cn.eado1027.track;

import android.app.Notification;
import android.content.Context;
import android.graphics.Bitmap;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Iterator;

/** Enabled only through Android's notification-access settings by the person.
 * Only the selected music package is inspected; nothing is stored or uploaded.
 */
public final class LauncherMediaListenerService extends NotificationListenerService {
    private static final String PREFS = "external_music_adapter";
    private static final String PACKAGE = "selected_package";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ArrayList<WeakReference<Runnable>> OBSERVERS = new ArrayList<WeakReference<Runnable>>();
    private static String selectedPackage = "";
    private static ExternalMusicController.NotificationSnapshot latest;
    private static LauncherMediaListenerService instance;
    private boolean connected;

    static void configure(Context context, String packageName) {
        final String pkg = packageName == null ? "" : packageName;
        context.getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString(PACKAGE, pkg).apply();
        MAIN.post(new Runnable() {
            @Override public void run() {
                if (!selectedPackage.equals(pkg)) { selectedPackage = pkg; latest = null; }
                if (instance != null) instance.readActiveNotifications();
                notifyObservers();
            }
        });
    }
    static void addObserver(Runnable observer) {
        removeObserver(observer);
        OBSERVERS.add(new WeakReference<Runnable>(observer));
    }
    static void removeObserver(Runnable observer) {
        for (Iterator<WeakReference<Runnable>> it = OBSERVERS.iterator(); it.hasNext();) {
            Runnable existing = it.next().get();
            if (existing == null || existing == observer) it.remove();
        }
    }
    static ExternalMusicController.NotificationSnapshot snapshot() { return latest; }

    @Override public void onCreate() {
        super.onCreate();
        instance = this;
        selectedPackage = getSharedPreferences(PREFS, MODE_PRIVATE).getString(PACKAGE, "");
        latest = null;
    }
    @Override public void onListenerConnected() {
        connected = true;
        readActiveNotifications();
        notifyObservers();
    }
    @Override public void onListenerDisconnected() {
        connected = false; latest = null; notifyObservers();
    }
    @Override public void onDestroy() {
        if (instance == this) instance = null;
        connected = false; latest = null; notifyObservers();
        super.onDestroy();
    }
    @Override public void onNotificationPosted(final StatusBarNotification notification) {
        MAIN.post(new Runnable() {
            @Override public void run() {
                if (instance != LauncherMediaListenerService.this) return;
                // API18–20 lack onListenerConnected; a delivered event proves binding.
                if (Build.VERSION.SDK_INT < 21) connected = true;
                if (notification == null || !selectedPackage.equals(notification.getPackageName())) return;
                ExternalMusicController.NotificationSnapshot info = inspect(notification);
                if (info != null && (latest == null || info.postedAt >= latest.postedAt)) {
                    latest = info; notifyObservers();
                } else if (info == null && latest != null && latest.id.equals(identity(notification))) {
                    latest = null; notifyObservers();
                }
            }
        });
    }
    @Override public void onNotificationRemoved(final StatusBarNotification notification) {
        MAIN.post(new Runnable() {
            @Override public void run() {
                if (instance != LauncherMediaListenerService.this) return;
                if (notification == null || !selectedPackage.equals(notification.getPackageName())) return;
                if (latest != null && latest.id.equals(identity(notification))) {
                    latest = null; readActiveNotifications(); notifyObservers();
                }
            }
        });
    }
    private void readActiveNotifications() {
        if (!connected || selectedPackage.isEmpty()) return;
        try {
            StatusBarNotification[] notifications = getActiveNotifications();
            ExternalMusicController.NotificationSnapshot candidate = null;
            if (notifications != null) for (StatusBarNotification notification : notifications) {
                if (!selectedPackage.equals(notification.getPackageName())) continue;
                ExternalMusicController.NotificationSnapshot info = inspect(notification);
                if (info != null && (candidate == null || info.postedAt > candidate.postedAt)) candidate = info;
            }
            latest = candidate;
        } catch (RuntimeException unavailable) { latest = null; }
    }
    private ExternalMusicController.NotificationSnapshot inspect(StatusBarNotification source) {
        if (!selectedPackage.equals(source.getPackageName())) return null;
        try {
            Notification notification = source.getNotification();
            if (notification == null) return null;
            String title = "", artist = "";
            if (Build.VERSION.SDK_INT >= 19) {
                Bundle extras = Api19.extras(notification);
                if (extras != null) {
                    CharSequence t = extras.getCharSequence("android.title");
                    CharSequence a = extras.getCharSequence("android.text");
                    title = t == null ? "" : t.toString(); artist = a == null ? "" : a.toString();
                }
            }
            if (title.isEmpty() && notification.tickerText != null) title = notification.tickerText.toString();
            if (title.trim().isEmpty()) return null;
            Bitmap artwork = notification.largeIcon;
            return new ExternalMusicController.NotificationSnapshot(source.getPackageName(), identity(source),
                    title, artist, artwork, source.getPostTime());
        } catch (RuntimeException | OutOfMemoryError ignored) { return null; }
    }
    private static String identity(StatusBarNotification notification) {
        return notification.getPackageName() + ":" + notification.getId() + ":" + notification.getTag();
    }
    private static final class Api19 {
        static Bundle extras(Notification notification) { return notification.extras; }
    }
    private static void notifyObservers() {
        ArrayList<Runnable> callbacks = new ArrayList<Runnable>();
        for (Iterator<WeakReference<Runnable>> it = OBSERVERS.iterator(); it.hasNext();) {
            Runnable callback = it.next().get();
            if (callback == null) it.remove(); else callbacks.add(callback);
        }
        for (Runnable callback : callbacks) MAIN.post(callback);
    }
}
