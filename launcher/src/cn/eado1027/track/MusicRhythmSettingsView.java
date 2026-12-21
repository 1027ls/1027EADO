package cn.eado1027.track;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.view.Window;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

/** Settings for the shared analyzer; permission requests remain with its Activity host. */
public final class MusicRhythmSettingsView extends LinearLayout {
    private final MusicRhythmController controller;
    private final Runnable requestPermission, settingsChanged;
    private final SharedPreferences appearance;
    private final TextView title, retry;
    private TextView permission;
    private final TextView[] choices = new TextView[3];
    private boolean observing;
    private int surface, foreground, accent;
    private Window sheetWindow;

    public static AlertDialog show(Activity activity, MusicRhythmController controller,
            Runnable requestPermission, Runnable onSettingsChanged) {
        final MusicRhythmSettingsView content = new MusicRhythmSettingsView(activity,
                controller, requestPermission, onSettingsChanged);
        ScrollView scroll = new ScrollView(activity);
        scroll.setFillViewport(true);
        scroll.addView(content);
        final AlertDialog dialog = new AlertDialog.Builder(activity).setView(scroll)
                .setPositiveButton("完成", null).create();
        dialog.setOnShowListener(ignored -> {
            Window window = dialog.getWindow();
            if (window != null) {
                content.sheetWindow = window;
                window.setBackgroundDrawable(CockpitTheme.dialog(activity, content.appearance.getBoolean("ui-night", false), 24));
                window.setLayout(Math.min(content.dp(540), (int) (activity.getResources()
                                .getDisplayMetrics().widthPixels * .92f)),
                        (int) (activity.getResources().getDisplayMetrics().heightPixels * .86f));
            }
            JadeActions.buttons(dialog,content.appearance.getBoolean("ui-night",false));
        });
        dialog.show();
        return dialog;
    }

    private MusicRhythmSettingsView(Context context, MusicRhythmController controller,
            Runnable requestPermission, Runnable settingsChanged) {
        super(context);
        this.controller = controller;
        this.requestPermission = requestPermission;
        this.settingsChanged = settingsChanged;
        appearance = LauncherPreferences.prefs(context);
        setOrientation(VERTICAL);
        setPadding(dp(22), dp(18), dp(22), dp(12));
        title = text("音乐律动", 20); addView(title, row(0));
        String[] names = MusicRhythmController.styleNames();
        for (int i = 0; i < choices.length; i++) {
            final int selected = i;
            choices[i] = action(names[i], () -> {
                controller.setStyle(selected);
                if (controller.getStyle() != selected)
                    Toast.makeText(context, "样式未保存，请重试", Toast.LENGTH_SHORT).show();
                else if (this.settingsChanged != null) this.settingsChanged.run();
                render();
            });
            addView(choices[i], row(8));
        }
        retry = action("重新检测", () -> {
            controller.refresh();
            if (this.settingsChanged != null) this.settingsChanged.run();
            render();
        });
        addView(retry, row(12));
        render();
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (!observing) {
            observing = true;
            appearance.registerOnSharedPreferenceChangeListener(appearanceChanged);
        }
        render();
    }
    @Override protected void onDetachedFromWindow() {
        if (observing) {
            observing = false;
            appearance.unregisterOnSharedPreferenceChangeListener(appearanceChanged);
        }
        super.onDetachedFromWindow();
    }
    @Override public void onWindowFocusChanged(boolean focus) {
        super.onWindowFocusChanged(focus);
        if (focus) render();
    }
    private final SharedPreferences.OnSharedPreferenceChangeListener appearanceChanged =
            (prefs, key) -> { if ("ui-night".equals(key)) render(); };

    private void render() {
        boolean night = appearance.getBoolean("ui-night", false);
        surface = night ? 0xff293b53 : 0xfff4f8fd;
        foreground = CockpitTheme.foreground(night); accent = CockpitTheme.accent(night);
        setBackgroundColor(Color.TRANSPARENT);
        if (sheetWindow != null) sheetWindow.setBackgroundDrawable(CockpitTheme.dialog(getContext(), night, 24));
        title.setTextColor(foreground);
        updatePermissionAction();
        String[] names = MusicRhythmController.styleNames();
        for (int i = 0; i < choices.length; i++) {
            boolean selected = i == controller.getStyle();
            choices[i].setText(names[i] + (selected ? "    · 已选" : ""));
            choices[i].setTextColor(selected ? accent : foreground);
            choices[i].setBackground(rounded(selected));
        }
        retry.setTextColor(accent);
        retry.setBackground(rounded(false));
    }

    private void updatePermissionAction() {
        if (MusicRhythmController.hasAudioPermission(getContext())) {
            if (permission != null) { removeView(permission); permission = null; }
            return;
        }
        if (permission == null) {
            permission = action("开启音频权限", () -> {
                if (requestPermission != null) requestPermission.run();
            });
            addView(permission, 1, row(14));
        }
        permission.setTextColor(accent);
        permission.setBackground(rounded(false));
    }

    private TextView text(String value, int size) {
        TextView v = new TextView(getContext());
        v.setText(value); v.setTextSize(size); v.setLineSpacing(dp(2), 1f);
        return v;
    }
    private TextView action(String value, final Runnable work) {
        TextView v = text(value, 15);
        v.setGravity(android.view.Gravity.CENTER_VERTICAL);
        v.setMinHeight(dp(46));
        v.setPadding(dp(14), dp(10), dp(14), dp(10));
        v.setOnClickListener(view -> work.run());
        return v;
    }
    private LayoutParams row(int margin) {
        LayoutParams p = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        p.topMargin = dp(margin); return p;
    }
    private GradientDrawable rounded(boolean selected) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(surface); shape.setCornerRadius(dp(12));
        if (selected) shape.setStroke(dp(1), accent);
        return shape;
    }
    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
}
