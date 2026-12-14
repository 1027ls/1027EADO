package cn.eado1027.track;

import android.content.Context;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.TextView;

/** Centered, non-interactive feedback shown as a vehicle announcement starts. */
final class CarEventFlashView extends FrameLayout {
    private static final long LABEL_DURATION_MS = 2000L;
    private static final long PULSE_HOLD_MS = 450L;

    private final FrameLayout notice;
    private final LayoutParams noticeLayout;
    private final WindowManager windows;
    private final View pulse;
    private final GradientDrawable border = new GradientDrawable();
    private final TextView label;
    private final Runnable hideLabel = this::hideLabel;
    private final Runnable fadePulse = this::fadePulse;
    private boolean separateWindow;

    CarEventFlashView(Context context, boolean car) {
        super(context);
        setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);

        notice = new FrameLayout(context);
        int width = Math.min(dp(car ? 360 : 280), Math.round(getResources().getDisplayMetrics().widthPixels * .75f));
        noticeLayout = new LayoutParams(width, dp(car ? 106 : 86), Gravity.CENTER);
        addView(notice, noticeLayout);
        windows = (WindowManager) context.getApplicationContext().getSystemService(Context.WINDOW_SERVICE);

        border.setCornerRadius(dp(24));
        pulse = new View(context);
        pulse.setBackground(border);
        pulse.setAlpha(0f);
        notice.addView(pulse, new LayoutParams(-1, -1));

        label = new TextView(context);
        label.setGravity(Gravity.CENTER);
        label.setMaxLines(2);
        label.setEllipsize(TextUtils.TruncateAt.END);
        label.setTextSize(car ? 28 : 22);
        label.setTypeface(null, Typeface.BOLD);
        label.setPadding(dp(18), dp(8), dp(18), dp(8));
        notice.addView(label, new LayoutParams(-1, -1));
        hideLabel();
    }

    void show(String text, boolean night, boolean aboveFloatingMap) {
        if (aboveFloatingMap) showAboveFloatingMap();
        else restoreInline();
        label.setText(text);
        label.setTextColor(CockpitTheme.foreground(night));
        notice.setBackground(CockpitTheme.dialog(getContext(), night, 24));
        notice.setVisibility(View.VISIBLE);
        removeCallbacks(hideLabel);
        postDelayed(hideLabel, LABEL_DURATION_MS);

        int accent = night ? 0xFF8FE0DF : 0xFF176AA0;
        border.setColor(withAlpha(accent, night ? 57 : 83));
        border.setStroke(dp(5), withAlpha(accent, night ? 180 : 220));
        removeCallbacks(fadePulse);
        pulse.animate().cancel();
        pulse.setAlpha(1f);
        // Keep the first frame visible even when system animation duration is zero.
        postDelayed(fadePulse, PULSE_HOLD_MS);
    }

    void clear() {
        removeCallbacks(hideLabel);
        removeCallbacks(fadePulse);
        hideLabel();
        pulse.animate().cancel();
        pulse.setAlpha(0f);
    }

    private void fadePulse() { pulse.animate().alpha(0f).setDuration(300L).start(); }
    private void hideLabel() {
        notice.setVisibility(View.GONE);
        restoreInline();
    }

    private void showAboveFloatingMap() {
        if (separateWindow || windows == null || Build.VERSION.SDK_INT < 26
                || !DesktopReturnBallService.hasPermission(getContext())) return;
        WindowManager.LayoutParams params = new WindowManager.LayoutParams(
                noticeLayout.width, noticeLayout.height, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        params.gravity = Gravity.CENTER;
        params.alpha = .78f;
        params.setTitle("1027EADO event notice");
        removeView(notice);
        try {
            windows.addView(notice, params);
            separateWindow = true;
        } catch (RuntimeException unavailable) {
            addView(notice, noticeLayout);
        }
    }

    private void restoreInline() {
        if (!separateWindow) return;
        windows.removeViewImmediate(notice);
        separateWindow = false;
        addView(notice, noticeLayout);
    }

    private static int withAlpha(int color, int alpha) { return (color & 0x00FFFFFF) | (alpha << 24); }

    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
}
