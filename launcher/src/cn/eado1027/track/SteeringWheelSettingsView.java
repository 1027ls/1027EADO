package cn.eado1027.track;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.view.View;
import android.view.Window;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

/** Compact learning/binding UI. It receives key metadata, never a log line. */
public final class SteeringWheelSettingsView extends LinearLayout implements SteeringWheelController.Observer {
    private final SteeringWheelController controller;
    private final SharedPreferences appearance;
    private final TextView title, status, detected, binding, note;
    private final Button okButton, learnOkButton, shortButton, longButton, chooseButton, clearButton, clearAll, refreshButton;
    private SteeringWheelPolicy.KeyStroke seen;
    private String selectedKey;
    private boolean longer, listening;
    private boolean learningCenter;
    private SteeringWheelPolicy.KeyStroke completedBefore;
    private int background, surface, foreground, muted, accent;

    public static AlertDialog show(Activity activity, SteeringWheelController controller) {
        SteeringWheelSettingsView content = new SteeringWheelSettingsView(activity, controller);
        ScrollView scroll = new ScrollView(activity);
        scroll.setFillViewport(true); scroll.addView(content);
        final AlertDialog dialog = new AlertDialog.Builder(activity).setView(scroll)
                .setPositiveButton("完成", null).create();
        dialog.setOnKeyListener((d, key, event) -> {
            // While explicitly learning OK, prevent that confirmation from also
            // activating the dialog's focused button. Other keys remain native.
            boolean learningConfirmation = content.learningCenter
                    && SteeringWheelPolicy.isConfirmationKey(Integer.toString(key));
            return controller.handleKeyEvent(event) || learningConfirmation;
        });
        dialog.setOnShowListener(ignored -> {
            Window window = dialog.getWindow();
            if (window != null) {
                window.setBackgroundDrawable(new ColorDrawable(content.background));
                window.setLayout(Math.min(content.dp(560), (int)(activity.getResources()
                        .getDisplayMetrics().widthPixels * .92f)),
                        (int)(activity.getResources().getDisplayMetrics().heightPixels * .88f));
            }
            JadeActions.buttons(dialog,content.appearance.getBoolean("ui-night",false));
        });
        dialog.show(); return dialog;
    }

    private SteeringWheelSettingsView(Context context, SteeringWheelController controller) {
        super(context); this.controller = controller;
        appearance = LauncherPreferences.prefs(context);
        setOrientation(VERTICAL); setPadding(dp(22), dp(18), dp(22), dp(12));
        title = text("方向盘按键", 20); addView(title, fill());
        status = text("", 13); addView(status, spaced(6));
        okButton = button("中间 OK · 设为播放 / 暂停", () -> {
            learningCenter = false;
            seen = controller.getLastKey();
            selectedKey = SteeringWheelPolicy.CENTER_OK_KEY; longer = false;
            if (controller.bindCenterPlayback(selectedKey)) toast("中间 OK 短按已绑定播放 / 暂停");
            render();
        });
        addView(okButton, spaced(12));
        learnOkButton = button("学习实体 OK 并绑定播放 / 暂停", () -> {
            learningCenter = !learningCenter;
            completedBefore = controller.getLastCompletedKey();
            if (learningCenter) toast("请短按一次方向盘中间 OK");
            render();
        });
        addView(learnOkButton, spaced(8));
        detected = text("", 17); detected.setPadding(dp(14), dp(14), dp(14), dp(14));
        addView(detected, spaced(16));
        LinearLayout presses = new LinearLayout(context);
        shortButton = button("短按", () -> { longer = false; render(); });
        longButton = button("长按", () -> { longer = true; render(); });
        presses.addView(shortButton, new LayoutParams(0, dp(44), 1));
        LayoutParams second = new LayoutParams(0, dp(44), 1); second.leftMargin = dp(8);
        presses.addView(longButton, second); addView(presses, spaced(12));
        binding = text("", 14); addView(binding, spaced(14));
        chooseButton = button("绑定动作", this::choose); addView(chooseButton, spaced(8));
        LinearLayout clears = new LinearLayout(context);
        clearButton = button("清除此项", () -> {
            learningCenter = false;
            if (selectedKey != null && controller.clearBinding(selectedKey, longer)) toast("已清除此项绑定");
        });
        clearAll = button("清除全部", () -> {
            learningCenter = false;
            new AlertDialog.Builder(context)
                .setMessage("清除所有方向盘按键绑定？").setNegativeButton("取消", null)
                .setPositiveButton("清除", (dialog, which) -> {
                    if (controller.clearBindings()) toast("已清除全部绑定");
                }).show();
        });
        clears.addView(clearButton, new LayoutParams(0, dp(44), 1));
        LayoutParams clearAllParams = new LayoutParams(0, dp(44), 1); clearAllParams.leftMargin = dp(8);
        clears.addView(clearAll, clearAllParams); addView(clears, spaced(8));
        note = text("标准中间 OK 短按默认播放 / 暂停；已有自定义保留。若实车不是标准键，点「学习实体 OK」后短按方向盘中键。普通确认键仅在桌面或播放器正常焦点下执行。\n学习时不执行已有动作，音量保留原车处理；车辆日志模式只旁听，不能拦截原车事件。", 12);
        addView(note, spaced(14));
        refreshButton = button("重新检查监听", controller::refresh); addView(refreshButton, spaced(12));
        render();
    }
    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (!listening) {
            listening = true; controller.addObserver(this);
            controller.beginLearning();
            appearance.registerOnSharedPreferenceChangeListener(appearanceListener);
        }
        render();
    }
    @Override protected void onDetachedFromWindow() {
        if (listening) {
            listening = false; controller.removeObserver(this);
            controller.endLearning();
            appearance.unregisterOnSharedPreferenceChangeListener(appearanceListener);
        }
        super.onDetachedFromWindow();
    }
    private final SharedPreferences.OnSharedPreferenceChangeListener appearanceListener = (prefs, key) -> {
        if ("ui-night".equals(key)) render();
    };
    @Override public void onSteeringWheelChanged() { render(); }
    private void render() {
        SteeringWheelPolicy.KeyStroke completed = controller.getLastCompletedKey();
        if (learningCenter && completed != null && completed != completedBefore) {
            completedBefore = completed;
            if (completed.reserved) toast("音量键保留原车处理，请短按实体 OK");
            else if (completed.longPress) toast("请松开后短按一次实体 OK");
            else {
                learningCenter = false; selectedKey = completed.keyId; longer = false;
                if (controller.bindCenterPlayback(selectedKey))
                    toast("实体 OK 短按已绑定播放 / 暂停");
            }
        }
        boolean night = appearance.getBoolean("ui-night", false);
        background = night ? 0xFF141D25 : 0xFFF7FAFC;
        surface = night ? 0xFF22303B : Color.WHITE;
        foreground = night ? 0xFFF0F5F8 : 0xFF182D3A;
        muted = night ? 0xFFA7B9C6 : 0xFF6A7E8B;
        accent = night ? 0xFF91C7EB : 0xFF256A9A;
        setBackgroundColor(background);
        SteeringWheelPolicy.KeyStroke current = controller.getLastKey();
        if (current != null && current != seen) {
            seen = current; selectedKey = current.keyId; longer = current.longPress;
        }
        title.setTextColor(foreground); status.setTextColor(muted);
        status.setText(controller.getMessage());
        detected.setText(selectedKey == null ? "请按方向盘上要学习的按键"
                : SteeringWheelPolicy.keyLabel(selectedKey)
                + (SteeringWheelPolicy.isReserved(selectedKey) ? " · 原车音量" : ""));
        detected.setTextColor(foreground); detected.setBackground(rounded(surface));
        boolean bindable = selectedKey != null && !SteeringWheelPolicy.isReserved(selectedKey);
        SteeringWheelPolicy.Action action = controller.getBinding(selectedKey, longer);
        binding.setText(bindable ? (longer ? "长按" : "短按") + "动作 · " + label(action)
                : selectedKey == null ? "识别到按键后即可绑定" : "此按键不参与自定义绑定");
        binding.setTextColor(muted); note.setTextColor(muted);
        for (Button b : new Button[]{okButton, learnOkButton, shortButton, longButton, chooseButton, clearButton, clearAll, refreshButton}) {
            b.setTextColor(foreground); b.setBackground(rounded(surface));
        }
        shortButton.setTextColor(!longer ? accent : muted);
        longButton.setTextColor(longer ? accent : muted);
        okButton.setTextColor(SteeringWheelPolicy.CENTER_OK_KEY.equals(selectedKey) ? accent : foreground);
        learnOkButton.setText(learningCenter ? "正在学习实体 OK · 点此取消" : "学习实体 OK 并绑定播放 / 暂停");
        learnOkButton.setTextColor(learningCenter ? accent : foreground);
        chooseButton.setTextColor(accent); refreshButton.setTextColor(muted);
        chooseButton.setEnabled(bindable); clearButton.setEnabled(bindable);
        shortButton.setEnabled(bindable); longButton.setEnabled(bindable);
        chooseButton.setAlpha(bindable ? 1 : .45f); clearButton.setAlpha(bindable ? 1 : .45f);
    }
    private void choose() {
        learningCenter = false;
        if (selectedKey == null || SteeringWheelPolicy.isReserved(selectedKey)) return;
        final String key = selectedKey;
        final boolean press = longer;
        final SteeringWheelPolicy.Action[] choices = {SteeringWheelPolicy.Action.NONE,
                SteeringWheelPolicy.Action.PREVIOUS, SteeringWheelPolicy.Action.NEXT,
                SteeringWheelPolicy.Action.PLAY_PAUSE, SteeringWheelPolicy.Action.OPEN_NAVIGATION,
                SteeringWheelPolicy.Action.SHOW_DESKTOP};
        String[] labels = new String[choices.length];
        for (int i = 0; i < choices.length; i++) labels[i] = label(choices[i]);
        AlertDialog chooser = new AlertDialog.Builder(getContext()).setTitle(SteeringWheelPolicy.keyLabel(key)
                + (press ? " · 长按" : " · 短按")).setItems(labels, (dialog, which) -> {
                    if (controller.setBinding(key, press, choices[which])) toast("已绑定 · " + labels[which]);
                }).setNegativeButton("取消", null).create();
        chooser.setOnKeyListener((dialog, code, event) -> controller.handleKeyEvent(event));
        chooser.show();
    }
    public static String label(SteeringWheelPolicy.Action action) {
        if (action == SteeringWheelPolicy.Action.PREVIOUS) return "上一首";
        if (action == SteeringWheelPolicy.Action.NEXT) return "下一首";
        if (action == SteeringWheelPolicy.Action.PLAY_PAUSE) return "播放 / 暂停";
        if (action == SteeringWheelPolicy.Action.OPEN_NAVIGATION) return "打开导航";
        if (action == SteeringWheelPolicy.Action.SHOW_DESKTOP) return "返回桌面";
        return "无动作";
    }
    private TextView text(String value, int size) {
        TextView view = new TextView(getContext()); view.setText(value); view.setTextSize(size); return view;
    }
    private Button button(String text, Runnable action) {
        Button button = new Button(getContext()); button.setText(text); button.setTextSize(14);
        button.setAllCaps(false); button.setMinHeight(dp(44)); button.setMinimumHeight(dp(44));
        button.setPadding(dp(12), dp(4), dp(12), dp(4)); button.setOnClickListener(v -> action.run());
        return button;
    }
    private GradientDrawable rounded(int color) {
        GradientDrawable drawable = new GradientDrawable(); drawable.setColor(color);
        drawable.setCornerRadius(dp(10)); return drawable;
    }
    private LayoutParams fill() { return new LayoutParams(-1, -2); }
    private LayoutParams spaced(int top) { LayoutParams p = fill(); p.topMargin = dp(top); return p; }
    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
    private void toast(String message) { Toast.makeText(getContext(), message, Toast.LENGTH_SHORT).show(); }
}
