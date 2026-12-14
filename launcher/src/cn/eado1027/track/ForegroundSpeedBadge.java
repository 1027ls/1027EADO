package cn.eado1027.track;

import android.content.Context;
import android.graphics.Typeface;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Bundle;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Shows recent GNSS speed only while the launcher asks for it in the foreground. */
final class ForegroundSpeedBadge extends LinearLayout implements LocationListener {
    private static final long FIX_INTERVAL_MS = 1_000L;
    private static final long FIX_LIFETIME_MS = 5_000L;
    private static final float MAX_ACCURACY_METERS = 45f;
    private static final float MAX_SPEED_METERS_PER_SECOND = 85f;

    private final LocationManager locations;
    private final TextView value, unit;
    private final Runnable expire = () -> showSpeed(-1);
    private boolean active, listening;
    private long lastFixMs = -1;

    ForegroundSpeedBadge(Context context) {
        super(context);
        locations = (LocationManager) context.getSystemService(Context.LOCATION_SERVICE);
        setOrientation(HORIZONTAL);
        setGravity(Gravity.CENTER);
        setPadding(dp(11), dp(4), dp(11), dp(4));
        setMinimumHeight(dp(35));
        setClickable(false);
        setFocusable(false);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
        value = label(context, DesktopFullscreen.hasVehicleBar() ? 23 : 20);
        value.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        value.setMinWidth(dp(34));
        value.setGravity(Gravity.CENTER);
        addView(value, new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));
        unit = label(context, 11);
        unit.setText("km/h");
        LayoutParams unitPosition = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        unitPosition.leftMargin = dp(4);
        addView(unit, unitPosition);
        setNight(false);
        showSpeed(-1);
    }

    void setNight(boolean night) {
        setBackground(CockpitTheme.dialog(getContext(), night, 13));
        value.setTextColor(CockpitTheme.foreground(night));
        unit.setTextColor(CockpitTheme.secondary(night));
    }

    void setActive(boolean active) {
        this.active = active;
        if (active && getWindowToken() != null) start();
        else stop();
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (active) start();
    }

    @Override protected void onDetachedFromWindow() {
        stop();
        super.onDetachedFromWindow();
    }

    private void start() {
        if (listening || locations == null || !Settings.fine(getContext())) return;
        try {
            String provider = LocationManager.GPS_PROVIDER;
            if (!locations.isProviderEnabled(provider) && locations.isProviderEnabled("fused")) {
                provider = "fused";
            }
            locations.requestLocationUpdates(provider, FIX_INTERVAL_MS, 0f, this, Looper.getMainLooper());
            listening = true;
            onLocationChanged(locations.getLastKnownLocation(provider));
        } catch (IllegalArgumentException | SecurityException unavailable) {
            showSpeed(-1);
        }
    }

    private void stop() {
        if (listening) {
            listening = false;
            try { locations.removeUpdates(this); }
            catch (RuntimeException ignored) { }
        }
        lastFixMs = -1;
        removeCallbacks(expire);
        showSpeed(-1);
    }

    @Override public void onLocationChanged(Location fix) {
        if (!listening || fix == null || !fix.hasSpeed() || !fix.hasAccuracy()
                || !(fix.getAccuracy() > 0 && fix.getAccuracy() <= MAX_ACCURACY_METERS)) return;
        long fixMs = fix.getElapsedRealtimeNanos() / 1_000_000L;
        long age = SystemClock.elapsedRealtime() - fixMs;
        float speed = fix.getSpeed();
        if (fixMs <= lastFixMs || age < 0L || age >= FIX_LIFETIME_MS
                || !(speed >= 0f && speed <= MAX_SPEED_METERS_PER_SECOND)) return;
        lastFixMs = fixMs;
        showSpeed(Math.round(speed * 3.6f));
        removeCallbacks(expire);
        postDelayed(expire, FIX_LIFETIME_MS - age);
    }

    @Override public void onProviderDisabled(String provider) {
        removeCallbacks(expire);
        showSpeed(-1);
    }

    @Override public void onProviderEnabled(String provider) { }
    @Override public void onStatusChanged(String provider, int status, Bundle extras) { }

    private void showSpeed(int kilometersPerHour) {
        String reading = kilometersPerHour < 0 ? "—" : Integer.toString(kilometersPerHour);
        if (reading.contentEquals(value.getText())) return;
        value.setText(reading);
        setContentDescription(kilometersPerHour < 0 ? "车速暂不可用" : "车速 " + reading + " 公里每小时");
    }

    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }

    private static TextView label(Context context, int size) {
        TextView text = new TextView(context);
        text.setSingleLine(true);
        text.setIncludeFontPadding(false);
        text.setTextSize(size);
        text.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        return text;
    }
}
