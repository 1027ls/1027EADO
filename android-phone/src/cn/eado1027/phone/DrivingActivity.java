package cn.eado1027.phone;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import java.util.Locale;

/** Foreground-only GPS instrument. Opening this screen never starts or saves a trip. */
public final class DrivingActivity extends Activity {
    private static final int LOCATION_REQUEST = 6331, NOTIFICATION_REQUEST = 6332;
    private static final long FRESH_MS = 5000;
    private static final int BACKGROUND = 0xFF101827, CARD = 0xFF172235, INK = 0xFFF1F6FF;
    private static final int MUTED = 0xFF9DAFC5, BLUE = 0xFF89D8FF, GREEN = 0xFF8CE0BB, BRAKE = 0xFFFFAB9F;
    private final Handler main = new Handler(Looper.getMainLooper());
    private LocationManager manager;
    private boolean resumed, listening, pendingRecord, recordWhenResumed;
    private long sessionStarted, lastPositionElapsed, lastSpeedElapsed, cueUntil;
    private double speedKmh;
    private float horizontalAccuracy = Float.NaN;
    private String message = "正在等待有效 GPS 定位", cue = "";
    private Gauge gauge;
    private TextView quality, recordState, sceneState;
    private Button recordButton, locationButton;
    private FrameLayout sceneHost;
    private VehiclePreview vehicle;

    private final LocationListener gps = new LocationListener() {
        @Override public void onLocationChanged(Location location) { receive(location); }
        @Override public void onProviderDisabled(String provider) { clearReading("GPS 已关闭"); }
        @Override public void onProviderEnabled(String provider) { clearReading("正在等待有效 GPS 定位"); }
        @Override public void onStatusChanged(String provider, int status, Bundle extras) { }
    };
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (!resumed) return;
            render(); main.postDelayed(this, 1000);
        }
    };

    @Override public void onCreate(Bundle state) {
        setTheme(android.R.style.Theme_Material_NoActionBar);
        super.onCreate(state);
        manager = (LocationManager) getSystemService(LOCATION_SERVICE);
        getWindow().setStatusBarColor(BACKGROUND); getWindow().setNavigationBarColor(BACKGROUND);
        build();
    }

    private void build() {
        LinearLayout root = new LinearLayout(this); root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(8), dp(16), dp(12)); root.setBackgroundColor(BACKGROUND);
        LinearLayout header = new LinearLayout(this); header.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = label("驾驶仪表", 19, INK); title.setTypeface(null, Typeface.BOLD);
        header.addView(title, new LinearLayout.LayoutParams(0, dp(48), 1));
        Button close = button("退出仪表"); close.setOnClickListener(v -> finish());
        header.addView(close, new LinearLayout.LayoutParams(dp(112), dp(48))); root.addView(header);

        LinearLayout body = new LinearLayout(this);
        boolean wide = getResources().getConfiguration().screenWidthDp > 500
                && getResources().getConfiguration().screenWidthDp > getResources().getConfiguration().screenHeightDp;
        body.setOrientation(wide ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        gauge = new Gauge(); sceneHost = new FrameLayout(this);
        GradientDrawable sceneBackground = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[] { 0xFF19283D, 0xFF101827 });
        sceneBackground.setCornerRadius(dp(22)); sceneHost.setBackground(sceneBackground);
        if (wide) {
            body.addView(gauge, new LinearLayout.LayoutParams(0, -1, .43f));
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, -1, .57f); p.leftMargin = dp(16); body.addView(sceneHost, p);
        } else {
            body.addView(gauge, new LinearLayout.LayoutParams(-1, 0, 1.12f));
            body.addView(sceneHost, new LinearLayout.LayoutParams(-1, 0, .88f));
        }
        root.addView(body, new LinearLayout.LayoutParams(-1, 0, 1));
        quality = label("正在检查定位", 13, MUTED); quality.setGravity(Gravity.CENTER); quality.setMinHeight(dp(44));
        root.addView(quality, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout controls = new LinearLayout(this);
        recordButton = button("开始记录行程"); recordButton.setOnClickListener(v -> toggleRecording());
        locationButton = button("定位设置"); locationButton.setOnClickListener(v -> locationAction());
        controls.addView(recordButton, new LinearLayout.LayoutParams(0, dp(48), 1));
        LinearLayout.LayoutParams right = new LinearLayout.LayoutParams(dp(120), dp(48)); right.leftMargin = dp(10);
        controls.addView(locationButton, right); root.addView(controls);
        recordState = label("仅前台测速 · 尚未开始录制", 12, MUTED); recordState.setGravity(Gravity.CENTER); recordState.setMinHeight(dp(30));
        root.addView(recordState); setContentView(root);
    }

    @Override protected void onResume() {
        super.onResume(); resumed = true;
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        immersive(); startReader(); createScene();
        main.removeCallbacks(tick); main.post(tick);
        if (recordWhenResumed) { recordWhenResumed = false; startRecordingNow(); }
    }

    @Override protected void onPause() {
        resumed = false; main.removeCallbacksAndMessages(null);
        stopReader(); releaseScene();
        lastSpeedElapsed = lastPositionElapsed = 0; cueUntil = 0; speedKmh = 0;
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        super.onPause();
    }
    @Override protected void onDestroy() {
        resumed = false; main.removeCallbacksAndMessages(null); stopReader(); releaseScene(); super.onDestroy();
    }
    @Override public void onWindowFocusChanged(boolean hasFocus) { super.onWindowFocusChanged(hasFocus); if (hasFocus && resumed) immersive(); }
    private void immersive() {
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                | View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION);
    }

    private void createScene() {
        if (vehicle != null || !resumed) return;
        sceneHost.removeAllViews();
        try {
            vehicle = new VehiclePreview(this, getSharedPreferences("display", MODE_PRIVATE)
                    .getString("vehiclePaint", "#647487"), true);
            sceneHost.addView(vehicle, new FrameLayout.LayoutParams(-1, -1));
        } catch (RuntimeException | LinkageError unavailable) {
            vehicle = null;
            TextView placeholder = label("车辆画面暂不可用", 15, MUTED); placeholder.setGravity(Gravity.CENTER);
            sceneHost.addView(placeholder, new FrameLayout.LayoutParams(-1, -1));
        }
        sceneState = label("手机 GPS", 14, BLUE); sceneState.setGravity(Gravity.CENTER); sceneState.setPadding(dp(12), dp(6), dp(12), dp(6));
        GradientDrawable badge = new GradientDrawable(); badge.setColor(0xCE142035); badge.setCornerRadius(dp(14)); sceneState.setBackground(badge);
        FrameLayout.LayoutParams badgeParams = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        badgeParams.topMargin = dp(12); sceneHost.addView(sceneState, badgeParams);
    }
    private void releaseScene() {
        if (vehicle != null) { vehicle.release(); vehicle = null; }
        if (sceneHost != null) sceneHost.removeAllViews(); sceneState = null;
    }

    private boolean fine() { return checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED; }
    private void startReader() {
        if (!resumed || listening) return;
        clearReading("正在等待有效 GPS 定位"); sessionStarted = SystemClock.elapsedRealtime();
        if (!fine()) { message = "手机测速需要精确位置"; render(); return; }
        try {
            if (manager == null || !manager.getAllProviders().contains(LocationManager.GPS_PROVIDER)) {
                message = "手机没有可用的 GPS 定位"; render(); return;
            }
            if (!manager.isProviderEnabled(LocationManager.GPS_PROVIDER)) message = "GPS 已关闭，请打开定位";
            manager.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000, 0f, gps, Looper.getMainLooper());
            listening = true;
        } catch (SecurityException denied) { message = "请允许使用 App 期间访问精确位置"; }
        catch (RuntimeException unavailable) { message = "GPS 暂不可用，请检查定位设置"; }
        render();
    }
    private void stopReader() {
        if (manager != null && listening) { try { manager.removeUpdates(gps); } catch (RuntimeException ignored) { } }
        listening = false;
    }
    private void clearReading(String value) {
        message = value; lastSpeedElapsed = lastPositionElapsed = 0; speedKmh = 0; cue = ""; cueUntil = 0; horizontalAccuracy = Float.NaN;
        if (resumed) render();
    }

    /** Matches the iPhone instrument's 3-second sample, 35m and 240km/h validity limits. */
    private static boolean acceptableSpeed(double metersPerSecond, double accuracy, double speedAccuracy,
                                           boolean hasSpeedAccuracy, long sampleAgeMs, boolean mock) {
        return !mock && sampleAgeMs >= -1000 && sampleAgeMs <= 3000
                && Double.isFinite(metersPerSecond) && metersPerSecond >= 0 && metersPerSecond <= 240d / 3.6
                && Double.isFinite(accuracy) && accuracy >= 0 && accuracy <= 35
                && (!hasSpeedAccuracy || (Double.isFinite(speedAccuracy) && speedAccuracy >= 0 && speedAccuracy <= 2.5));
    }
    private void receive(Location fix) {
        if (!resumed || !listening || fix == null) return;
        long now = SystemClock.elapsedRealtime(), elapsed = fix.getElapsedRealtimeNanos() / 1000000;
        if (elapsed < sessionStarted || elapsed <= lastPositionElapsed || elapsed > now + 1000 || now - elapsed > 10000) return;
        if (!fix.hasAccuracy() || !Float.isFinite(fix.getAccuracy()) || fix.getAccuracy() < 0) return;
        if (fix.isFromMockProvider()) { message = "未使用模拟定位读数"; render(); return; }
        lastPositionElapsed = elapsed; horizontalAccuracy = fix.getAccuracy();
        if (fix.hasSpeed() && acceptableSpeed(fix.getSpeed(), fix.getAccuracy(),
                fix.hasSpeedAccuracy() ? fix.getSpeedAccuracyMetersPerSecond() : 0,
                fix.hasSpeedAccuracy(), now - elapsed, fix.isFromMockProvider())) {
            double raw = fix.getSpeed() * 3.6;
            if (lastSpeedElapsed > 0 && elapsed - lastSpeedElapsed <= FRESH_MS) {
                double change = raw - speedKmh;
                if (change >= 4) { cue = "加速"; cueUntil = elapsed + 2000; }
                else if (change <= -4) { cue = "减速"; cueUntil = elapsed + 2000; }
                if (raw > 0 && speedKmh > 0 && Math.abs(change) < 4) raw = speedKmh + .68 * change;
            } else { cue = ""; cueUntil = 0; }
            speedKmh = raw; lastSpeedElapsed = elapsed; message = "";
        } else if (fix.getAccuracy() > 35) message = "定位精度不足，等待新读数";
        else message = "已有定位，等待有效测速信号";
        render();
    }

    private void render() {
        if (gauge == null) return;
        long now = SystemClock.elapsedRealtime();
        boolean known = resumed && lastSpeedElapsed > 0 && now - lastSpeedElapsed < FRESH_MS && now - lastSpeedElapsed >= -1000;
        String state;
        int color = BLUE;
        if (!known) state = message.isEmpty() ? "测速读数已过期，等待新定位" : message;
        else if (speedKmh == 0) state = "手机测得静止";
        else if (now < cueUntil) { state = cue; color = "减速".equals(cue) ? BRAKE : GREEN; }
        else if (speedKmh < 15) state = "低速行驶";
        else state = speedKmh >= 90 ? "高速行驶" : "行驶中";
        gauge.setReading(known, speedKmh, state, color);
        if (sceneState != null) { sceneState.setText(state); sceneState.setTextColor(color); }
        boolean positionFresh = resumed && lastPositionElapsed > 0 && now - lastPositionElapsed < FRESH_MS;
        if (positionFresh && Float.isFinite(horizontalAccuracy)) {
            long age = Math.max(0, (now - lastPositionElapsed) / 1000);
            quality.setText(String.format(Locale.CHINA, "定位精度 ±%.0f m · %d 秒前更新", horizontalAccuracy, age));
        } else quality.setText(fine() ? "等待新鲜 GPS 定位 · 速度仅供参考" : "需要精确定位权限，不读取车辆速度");
        PhoneTrackService.Snapshot recording = PhoneTrackService.snapshot();
        recordButton.setText(recording.recording || recording.starting ? "停止并保存" : "开始记录行程");
        recordState.setText(recording.recording ? "正在记录手机轨迹 · " + recording.pointCount + " 个点"
                : recording.starting ? "正在准备轨迹记录" : "仅前台测速 · 未在录制行程");
        locationButton.setText(!fine() ? "定位权限" : "定位设置");
    }

    private void locationAction() {
        if (!fine()) {
            if (getPreferences(MODE_PRIVATE).getBoolean("asked-location", false)
                    && !shouldShowRequestPermissionRationale(Manifest.permission.ACCESS_FINE_LOCATION)) {
                startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName())));
            } else requestFine();
        } else startActivity(new Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS));
    }
    private void requestFine() {
        getPreferences(MODE_PRIVATE).edit().putBoolean("asked-location", true).apply();
        requestPermissions(new String[] { Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION }, LOCATION_REQUEST);
    }
    private void toggleRecording() {
        PhoneTrackService.Snapshot state = PhoneTrackService.snapshot();
        if (state.recording || state.starting) { PhoneTrackService.stop(this); render(); return; }
        pendingRecord = true;
        if (!fine()) { requestFine(); return; }
        startRecordingWithNotificationPermission();
    }
    private void startRecordingWithNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[] { Manifest.permission.POST_NOTIFICATIONS }, NOTIFICATION_REQUEST);
        else startRecordingNow();
    }
    private void startRecordingNow() {
        if (!pendingRecord) return;
        if (!resumed) { recordWhenResumed = true; return; }
        pendingRecord = false;
        if (!fine() || !PhoneTrackService.start(this)) Toast.makeText(this, "暂时无法开始记录，请检查定位权限", Toast.LENGTH_SHORT).show();
        render();
    }
    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(request, permissions, results);
        if (request == LOCATION_REQUEST) {
            if (fine()) { startReader(); if (pendingRecord) startRecordingWithNotificationPermission(); }
            else { pendingRecord = false; clearReading("需要精确定位权限"); }
        } else if (request == NOTIFICATION_REQUEST) startRecordingNow();
    }

    private TextView label(String value, int size, int color) { TextView v = new TextView(this); v.setText(value); v.setTextSize(size); v.setTextColor(color); v.setGravity(Gravity.CENTER_VERTICAL); return v; }
    private Button button(String value) {
        Button b = new Button(this); b.setText(value); b.setTextSize(14); b.setTextColor(BLUE); b.setAllCaps(false); b.setMinWidth(0);
        GradientDrawable bg = new GradientDrawable(); bg.setColor(CARD); bg.setCornerRadius(dp(14)); b.setBackground(bg); return b;
    }
    private int dp(float value) { return Math.round(value * getResources().getDisplayMetrics().density); }

    private final class Gauge extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF arc = new RectF();
        private final Typeface numberFace = Typeface.create("sans-serif-light", Typeface.NORMAL);
        private final Typeface labelFace = Typeface.create("sans-serif-medium", Typeface.NORMAL);
        private boolean known;
        private double speed;
        private String state = "正在等待有效 GPS 定位";
        private int color = BLUE;
        Gauge() { super(DrivingActivity.this); setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES); }
        void setReading(boolean available, double value, String text, int tint) {
            known = available; speed = value; state = text; color = tint;
            setContentDescription((available ? Math.round(value) + " 公里每小时，" : "速度未知，") + text); invalidate();
        }
        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float cx = getWidth() * .5f, cy = getHeight() * .48f;
            float radius = Math.max(dp(36), Math.min(getWidth() * .44f, getHeight() * .38f));
            arc.set(cx - radius, cy - radius, cx + radius, cy + radius);
            paint.setStyle(Paint.Style.STROKE); paint.setStrokeCap(Paint.Cap.ROUND); paint.setStrokeWidth(dp(8)); paint.setColor(0xFF27364D);
            canvas.drawArc(arc, 135, 270, false, paint);
            if (known) { paint.setColor(color); canvas.drawArc(arc, 135, (float) (Math.min(240, speed) / 240 * 270), false, paint); }
            paint.setStrokeWidth(dp(1.3f)); paint.setStrokeCap(Paint.Cap.BUTT); paint.setColor(MUTED);
            for (int i = 0; i <= 24; i++) {
                double angle = Math.toRadians(135 + i * 11.25);
                float inner = radius - dp(i % 2 == 0 ? 15 : 9);
                canvas.drawLine(cx + (float) Math.cos(angle) * inner, cy + (float) Math.sin(angle) * inner,
                        cx + (float) Math.cos(angle) * (radius - dp(4)), cy + (float) Math.sin(angle) * (radius - dp(4)), paint);
            }
            paint.setStyle(Paint.Style.FILL); paint.setColor(INK); paint.setTypeface(numberFace);
            paint.setTextAlign(Paint.Align.CENTER); paint.setTextSize(Math.max(dp(36), radius * .65f));
            canvas.drawText(known ? String.valueOf(Math.round(speed)) : "—", cx, cy + radius * .12f, paint);
            paint.setTextSize(Math.min(dp(15), radius * .16f)); paint.setColor(MUTED); canvas.drawText("km/h", cx, cy + radius * .37f, paint);
            paint.setTypeface(labelFace); paint.setTextSize(Math.min(dp(14), radius * .16f));
            canvas.drawText("手机 GPS", cx, cy - radius * .42f, paint);
            paint.setTextSize(Math.min(dp(16), Math.max(dp(11), radius * .16f))); paint.setColor(known ? color : MUTED);
            String fitting = state;
            while (paint.measureText(fitting) > getWidth() - dp(16) && fitting.length() > 1) fitting = fitting.substring(0, fitting.length() - 1);
            canvas.drawText(fitting, cx, Math.min(getHeight() - dp(10), cy + radius + dp(20)), paint);
        }
    }
}
