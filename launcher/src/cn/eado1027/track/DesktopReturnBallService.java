package cn.eado1027.track;

import android.app.Notification;
import android.app.Activity;
import android.app.Application;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.provider.Settings;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowManager;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;

/** A user-authorized overlay that returns to this desktop, without sending global HOME keys. */
public final class DesktopReturnBallService extends Service {
    public static final String EXTRA_FORCE_DESKTOP = "force-desktop";
    private static final String PREFS = "desktop-return-ball-v1", TRANSPARENCY = "transparency-percent";
    private static final String CHANNEL = "desktop-return-ball";
    private static final int NOTICE_ID = 1029;
    private static volatile boolean launcherVisible;
    private static volatile DesktopReturnBallService instance;
    private static final long EXTERNAL_SHOW_DELAY_MS = 180L;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Set<Activity> resumedActivities = Collections.newSetFromMap(new IdentityHashMap<Activity, Boolean>());
    private WindowManager windows;
    private WindowManager.LayoutParams position;
    private SharedPreferences preferences;
    private Ball ball;
    private boolean foreground, destroyed;
    private final Runnable showOutside = new Runnable() {
        @Override public void run() {
            if (destroyed || ball == null || ownActivityVisible()) return;
            if (!hasPermission(DesktopReturnBallService.this)) { stopSelf(); return; }
            ball.setVisibility(View.VISIBLE);
        }
    };
    private final Application.ActivityLifecycleCallbacks activities = new Application.ActivityLifecycleCallbacks() {
        @Override public void onActivityResumed(Activity activity) {
            resumedActivities.add(activity); updateVisibility();
        }
        @Override public void onActivityPaused(Activity activity) {
            resumedActivities.remove(activity); updateVisibility();
        }
        @Override public void onActivityDestroyed(Activity activity) {
            if (resumedActivities.remove(activity)) updateVisibility();
        }
        @Override public void onActivityCreated(Activity activity, Bundle state) { }
        @Override public void onActivityStarted(Activity activity) { }
        @Override public void onActivityStopped(Activity activity) { }
        @Override public void onActivitySaveInstanceState(Activity activity, Bundle state) { }
    };
    private final SharedPreferences.OnSharedPreferenceChangeListener appearanceChanged =
            (prefs, key) -> { if (TRANSPARENCY.equals(key)) applyTransparency(); };
    private int availableWidth, availableHeight;

    public static boolean hasPermission(Context context) {
        try {
            return Build.VERSION.SDK_INT >= 23 ? Settings.canDrawOverlays(context)
                    : context.checkCallingOrSelfPermission("android.permission.SYSTEM_ALERT_WINDOW") == PackageManager.PERMISSION_GRANTED;
        } catch (RuntimeException unavailable) { return false; }
    }

    /** Launcher forwards resume=true / pause=false. Never starts the service itself.
     * Lifecycle callbacks additionally cover our trip/settings Activities without
     * letting an older Activity's pause hide the newer resumed owner.
     */
    public static void setLauncherVisible(boolean visible) {
        launcherVisible = visible;
        final DesktopReturnBallService service = instance;
        if (service == null) return;
        if (Looper.myLooper() == Looper.getMainLooper()) service.updateVisibility();
        else service.main.post(service::updateVisibility);
    }

    private boolean ownActivityVisible() { return launcherVisible || !resumedActivities.isEmpty(); }
    private void updateVisibility() {
        main.removeCallbacks(showOutside);
        if (destroyed || ball == null) return;
        if (ownActivityVisible()) {
            if (ball.dragging) rememberPlacement();
            ball.gestureCancelled = true; ball.dragging = false; ball.setPressed(false);
            ball.setVisibility(View.GONE);
        } else if (ball.getVisibility() != View.VISIBLE) {
            main.postDelayed(showOutside, EXTERNAL_SHOW_DELAY_MS);
        }
    }

    /** Transparency 0 means opaque; 90 preserves a visible, recoverable touch target. */
    public static int getTransparency(Context context) {
        try { return Math.max(0, Math.min(90, context.getSharedPreferences(PREFS, MODE_PRIVATE).getInt(TRANSPARENCY, 0))); }
        catch (RuntimeException invalidPreference) { return 0; }
    }
    public static void setTransparency(Context context, int percent) {
        context.getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putInt(TRANSPARENCY, Math.max(0, Math.min(90, percent))).apply();
    }
    static SharedPreferences preferences(Context context) { return context.getSharedPreferences(PREFS, MODE_PRIVATE); }
    private void applyTransparency() {
        if (position == null) return;
        position.alpha = 1f - getTransparency(this) / 100f;
        updatePlacement();
    }

    /** Call from the visible desktop, including after the user returns from overlay settings. */
    public static boolean startIfAllowed(Context context) {
        if (!hasPermission(context)) return false;
        try {
            Intent service = new Intent(context, DesktopReturnBallService.class);
            if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(service);
            else context.startService(service);
            return true;
        } catch (RuntimeException notAllowed) { return false; }
    }

    public static Intent permissionIntent(Context context) {
        return new Intent(Build.VERSION.SDK_INT >= 23 ? Settings.ACTION_MANAGE_OVERLAY_PERMISSION
                : Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:" + context.getPackageName())).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
    }

    public static void stop(Context context) {
        context.stopService(new Intent(context, DesktopReturnBallService.class));
    }

    private static Intent desktopIntent(Context context) {
        return new Intent(Intent.ACTION_MAIN).setClassName(context.getPackageName(),
                "cn.eado1027.track.LauncherActivity").addCategory(Intent.CATEGORY_HOME)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(EXTRA_FORCE_DESKTOP, true);
    }

    @Override public void onCreate() {
        super.onCreate();
        instance = this;
        getApplication().registerActivityLifecycleCallbacks(activities);
        windows = (WindowManager) getSystemService(WINDOW_SERVICE);
        preferences = preferences(this);
        preferences.registerOnSharedPreferenceChangeListener(appearanceChanged);
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        DesktopStartupController startup = DesktopStartupController.get(this);
        try {
            // Fulfil startForegroundService's contract even if permission was
            // revoked between the caller's check and service creation.
            if (!foreground) { startForeground(NOTICE_ID, notification()); foreground = true; }
            if (!hasPermission(this) || windows == null) { stopSelf(); return START_NOT_STICKY; }
            if (intent == null && !startup.keepExistingWakeMonitor()) { stopSelf(); return START_NOT_STICKY; }
            if (ball == null) {
                int size = dp(DesktopFullscreen.hasVehicleBar() ? 60 : 44);
                position = new WindowManager.LayoutParams(size, size,
                        Build.VERSION.SDK_INT >= 26 ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                                : WindowManager.LayoutParams.TYPE_PHONE,
                        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN, PixelFormat.TRANSLUCENT);
                position.gravity = Gravity.TOP | Gravity.LEFT;
                position.alpha = 1f - getTransparency(this) / 100f;
                position.setTitle("1027EADO desktop return");
                restorePlacement();
                Ball next = new Ball(this);
                next.setOnClickListener(view -> returnToDesktop());
                next.setVisibility(View.GONE);
                windows.addView(next, position);
                ball = next;
            }
            applyTransparency();
            updateVisibility();
            if (intent == null) startup.onWakeServiceRecreated();
        } catch (RuntimeException unavailable) { stopSelf(); return START_NOT_STICKY; }
        return startup.keepExistingWakeMonitor() ? START_STICKY : START_NOT_STICKY;
    }

    private Notification notification() {
        NotificationManager manager = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26 && manager != null) {
            NotificationChannel channel = new NotificationChannel(CHANNEL, "返回桌面小白球", NotificationManager.IMPORTANCE_LOW);
            channel.setShowBadge(false); channel.enableVibration(false); channel.setSound(null, null);
            manager.createNotificationChannel(channel);
        }
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;
        PendingIntent home = PendingIntent.getActivity(this, NOTICE_ID, desktopIntent(this), flags);
        Notification.Builder builder = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, CHANNEL)
                : new Notification.Builder(this);
        builder.setSmallIcon(R.drawable.ic_notify).setContentTitle("返回桌面小白球")
                .setContentText("点击小白球返回车机桌面").setContentIntent(home)
                .setPriority(Notification.PRIORITY_MIN).setOngoing(true).setShowWhen(false);
        if (Build.VERSION.SDK_INT >= 20) builder.setLocalOnly(true);
        return builder.build();
    }

    private void returnToDesktop() {
        try { startActivity(desktopIntent(this)); }
        catch (RuntimeException unavailable) { /* The overlay never injects a global HOME key. */ }
    }

    @Override public void onConfigurationChanged(Configuration configuration) {
        super.onConfigurationChanged(configuration);
        if (ball == null || position == null) return;
        ball.gestureCancelled = true;
        ball.dragging = false;
        ball.setPressed(false);
        restorePlacement();
        updatePlacement();
    }

    private void restorePlacement() {
        DisplayMetrics metrics = new DisplayMetrics();
        windows.getDefaultDisplay().getMetrics(metrics);
        availableWidth = Math.max(position.width, metrics.widthPixels);
        availableHeight = Math.max(position.height, metrics.heightPixels);
        float x = fraction(preferences.getFloat("x-fraction", .95f), .95f);
        float y = fraction(preferences.getFloat("y-fraction", .55f), .55f);
        position.x = Math.round(x * Math.max(0, availableWidth - position.width));
        position.y = Math.round(y * Math.max(0, availableHeight - position.height));
        clampPlacement();
    }

    private static float fraction(float value, float fallback) {
        return Float.isNaN(value) || Float.isInfinite(value) ? fallback : Math.max(0, Math.min(1, value));
    }
    private void clampPlacement() {
        position.x = Math.max(0, Math.min(Math.max(0, availableWidth - position.width), position.x));
        position.y = Math.max(0, Math.min(Math.max(0, availableHeight - position.height), position.y));
    }
    private void rememberPlacement() {
        preferences.edit().putFloat("x-fraction", position.x / (float) Math.max(1, availableWidth - position.width))
                .putFloat("y-fraction", position.y / (float) Math.max(1, availableHeight - position.height)).apply();
    }
    private void updatePlacement() {
        if (ball == null) return;
        try { windows.updateViewLayout(ball, position); }
        catch (RuntimeException revoked) { stopSelf(); }
    }

    @Override public void onTaskRemoved(Intent rootIntent) {
        DesktopStartupController.get(this).onIntentionalExit();
        stopSelf(); super.onTaskRemoved(rootIntent);
    }
    @Override public void onDestroy() {
        destroyed = true;
        if (instance == this) instance = null;
        main.removeCallbacksAndMessages(null);
        getApplication().unregisterActivityLifecycleCallbacks(activities);
        resumedActivities.clear();
        if (preferences != null) preferences.unregisterOnSharedPreferenceChangeListener(appearanceChanged);
        if (ball != null) {
            try { windows.removeViewImmediate(ball); } catch (RuntimeException alreadyRemoved) { }
            ball = null;
        }
        if (foreground) { stopForeground(true); foreground = false; }
        super.onDestroy();
    }
    @Override public IBinder onBind(Intent intent) { return null; }
    private int dp(float value) { return Math.round(value * getResources().getDisplayMetrics().density); }

    private final class Ball extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int touchSlop;
        private float downX, downY;
        private int startX, startY;
        private boolean dragging, gestureCancelled;
        private Shader gradient;
        Ball(Context context) {
            super(context); setClickable(true); setFocusable(false);
            setContentDescription("返回车机桌面，可拖动");
            setLayerType(View.LAYER_TYPE_SOFTWARE, null);
            touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        }
        @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            gradient = new RadialGradient(w * .34f, h * .28f, Math.max(1f, Math.min(w, h) * .62f),
                    new int[]{Color.WHITE, 0xFFF9FAFC, 0xFFE0E4E9}, new float[]{0f, .64f, 1f}, Shader.TileMode.CLAMP);
        }
        @Override protected void onDraw(Canvas canvas) {
            float radius = Math.max(0, Math.min(getWidth(), getHeight()) * .5f - dp(2));
            paint.setStyle(Paint.Style.FILL); paint.setShader(gradient);
            paint.setShadowLayer(dp(2), 0, dp(1), 0x32000000);
            canvas.drawCircle(getWidth() * .5f, getHeight() * .5f, radius, paint);
            paint.clearShadowLayer(); paint.setShader(null); paint.setColor(0x589BA7B5);
            paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(Math.max(1, dp(.6f)));
            canvas.drawCircle(getWidth() * .5f, getHeight() * .5f, radius - .5f, paint);
        }
        @Override public boolean onTouchEvent(MotionEvent event) {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = event.getRawX(); downY = event.getRawY(); startX = position.x; startY = position.y;
                    dragging = false; gestureCancelled = false; setPressed(true); return true;
                case MotionEvent.ACTION_MOVE:
                    if (gestureCancelled) return true;
                    float dx = event.getRawX() - downX, dy = event.getRawY() - downY;
                    if (!dragging && dx * dx + dy * dy > touchSlop * touchSlop) dragging = true;
                    if (dragging) {
                        setPressed(false); position.x = startX + Math.round(dx); position.y = startY + Math.round(dy);
                        clampPlacement(); updatePlacement();
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                    setPressed(false);
                    if (!gestureCancelled) { if (dragging) rememberPlacement(); else performClick(); }
                    dragging = false; return true;
                case MotionEvent.ACTION_CANCEL:
                    setPressed(false); if (dragging) rememberPlacement(); dragging = false; return true;
                default: return true;
            }
        }
        @Override public boolean performClick() { super.performClick(); return true; }
    }
}
