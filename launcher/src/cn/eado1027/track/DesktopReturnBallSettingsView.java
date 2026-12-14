package cn.eado1027.track;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

/** Live overlay transparency, without changing its position or recreating its window. */
public final class DesktopReturnBallSettingsView extends LinearLayout {
    private final SharedPreferences values, appearance;
    private final TextView title, status, value, note, permission, reset;
    private final SeekBar seek;
    private final Preview preview;
    private boolean observing;
    private Window window;

    public static AlertDialog show(Activity activity) {
        DesktopReturnBallSettingsView content = new DesktopReturnBallSettingsView(activity);
        ScrollView scroll = new ScrollView(activity); scroll.addView(content); scroll.setFillViewport(true);
        AlertDialog dialog = new AlertDialog.Builder(activity).setView(scroll).setPositiveButton("完成", null).create();
        dialog.setOnShowListener(ignored -> {
            content.window = dialog.getWindow();
            if (content.window != null) content.window.setLayout(Math.min(content.dp(470),
                    (int)(activity.getResources().getDisplayMetrics().widthPixels * .9f)),
                    (int)(activity.getResources().getDisplayMetrics().heightPixels * .86f));
            content.render();
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setTextColor(CockpitTheme.accent(content.isNight()));
        });
        dialog.show(); return dialog;
    }

    private DesktopReturnBallSettingsView(Activity activity) {
        super(activity);
        values = DesktopReturnBallService.preferences(activity);
        appearance = LauncherPreferences.prefs(activity);
        setOrientation(VERTICAL); setPadding(dp(22), dp(18), dp(22), dp(12));
        title = text("小白球", 20); addView(title, row(0));
        status = text("", 13); addView(status, row(8));
        preview = new Preview(activity); addView(preview, new LayoutParams(-1, dp(70)));
        value = text("", 16); addView(value, row(8));
        seek = new SeekBar(activity); seek.setMax(90); seek.setContentDescription("小白球透明度");
        addView(seek, new LayoutParams(-1, dp(46)));
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar bar, int progress, boolean user) {
                if (user) DesktopReturnBallService.setTransparency(activity, progress);
                updateValue(progress);
            }
            @Override public void onStartTrackingTouch(SeekBar bar) { }
            @Override public void onStopTrackingTouch(SeekBar bar) { }
        });
        note = text("数值越高，小白球越透明；最高 90%，保留可见的返回入口。拖动小白球可以调整位置。", 12);
        addView(note, row(3));
        permission = action("", () -> {
            if (DesktopReturnBallService.hasPermission(activity)) {
                if (!DesktopReturnBallService.startIfAllowed(activity)) Toast.makeText(activity, "暂时无法显示小白球", Toast.LENGTH_SHORT).show();
            } else {
                try { activity.startActivity(DesktopReturnBallService.permissionIntent(activity)); }
                catch (RuntimeException unavailable) { Toast.makeText(activity, "无法打开悬浮权限设置", Toast.LENGTH_SHORT).show(); }
            }
            render();
        });
        addView(permission, row(12));
        reset = action("恢复默认透明度", () -> { DesktopReturnBallService.setTransparency(activity, 0); render(); });
        addView(reset, row(8));
        render();
    }

    private boolean isNight() { return appearance.getBoolean("ui-night", false); }
    private final SharedPreferences.OnSharedPreferenceChangeListener changed = (prefs, key) -> render();
    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (!observing) { observing = true; values.registerOnSharedPreferenceChangeListener(changed); appearance.registerOnSharedPreferenceChangeListener(changed); }
        render();
    }
    @Override protected void onDetachedFromWindow() {
        if (observing) { observing = false; values.unregisterOnSharedPreferenceChangeListener(changed); appearance.unregisterOnSharedPreferenceChangeListener(changed); }
        super.onDetachedFromWindow();
    }
    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (focused && values != null) render();
    }
    private void updateValue(int transparency) {
        value.setText("透明度 " + transparency + "%");
        preview.transparency = transparency; preview.invalidate();
    }
    private void render() {
        boolean night = isNight(); int foreground = CockpitTheme.foreground(night), muted = CockpitTheme.secondary(night);
        title.setTextColor(foreground); value.setTextColor(foreground); status.setTextColor(muted); note.setTextColor(muted);
        boolean allowed = DesktopReturnBallService.hasPermission(getContext());
        status.setText(allowed ? "桌面内自动隐藏，使用其他 App 时显示；透明度立即生效" : "允许悬浮显示后，可以在其他 App 上返回桌面");
        permission.setText(allowed ? "启用返回小白球" : "开启悬浮权限");
        permission.setTextColor(CockpitTheme.accent(night)); reset.setTextColor(CockpitTheme.accent(night));
        permission.setBackground(CockpitTheme.card(getContext(), night, 12));
        reset.setBackground(CockpitTheme.card(getContext(), night, 12));
        preview.night = night;
        int percent = DesktopReturnBallService.getTransparency(getContext());
        if (seek.getProgress() != percent) seek.setProgress(percent);
        updateValue(percent);
        if (window != null) window.setBackgroundDrawable(CockpitTheme.dialog(getContext(), night, 24));
    }
    private TextView text(String text, int size) {
        TextView result = new TextView(getContext()); result.setText(text); result.setTextSize(size); result.setLineSpacing(dp(2), 1f); return result;
    }
    private TextView action(String label, Runnable action) {
        TextView result = text(label, 15); result.setGravity(Gravity.CENTER_VERTICAL);
        result.setMinHeight(dp(44)); result.setPadding(dp(12), dp(8), dp(12), dp(8));
        result.setOnClickListener(view -> action.run()); return result;
    }
    private LayoutParams row(int margin) { LayoutParams result = new LayoutParams(-1, -2); result.topMargin = dp(margin); return result; }
    private int dp(float value) { return Math.round(value * getResources().getDisplayMetrics().density); }

    private final class Preview extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private int transparency;
        private boolean night;
        Preview(Context context) { super(context); setContentDescription("小白球透明度预览"); }
        @Override protected void onDraw(Canvas canvas) {
            float cell = dp(10);
            for (int y = 0; y < getHeight(); y += cell) for (int x = 0; x < getWidth(); x += cell) {
                paint.setColor((x / (int)cell + y / (int)cell) % 2 == 0
                        ? night ? 0xff24354b : 0xffe6edf5 : night ? 0xff304359 : 0xfff2f6fa);
                canvas.drawRect(x, y, x + cell, y + cell, paint);
            }
            int save = canvas.saveLayerAlpha(0, 0, getWidth(), getHeight(), Math.round(255 * (1 - transparency / 100f)), Canvas.ALL_SAVE_FLAG);
            float x = getWidth() * .5f, y = getHeight() * .5f, radius = dp(21);
            paint.setShader(new RadialGradient(x - radius * .3f, y - radius * .35f, radius * 1.2f,
                    new int[]{Color.WHITE, 0xfff9fafc, 0xffe0e4e9}, new float[]{0f, .64f, 1f}, Shader.TileMode.CLAMP));
            canvas.drawCircle(x, y, radius, paint); paint.setShader(null);
            paint.setColor(0x589ba7b5); paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(dp(.6f));
            canvas.drawCircle(x, y, radius - .5f, paint); paint.setStyle(Paint.Style.FILL);
            canvas.restoreToCount(save);
        }
    }
}
