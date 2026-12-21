package cn.eado1027.track;

import android.content.Context;
import android.graphics.Typeface;
import android.widget.Switch;

/** The saved authorization and paused flag are the only source of truth for both settings pages. */
final class ReverseFlashSwitch extends Switch {
    private final ReverseFlashController controller;
    private boolean rendering;

    ReverseFlashSwitch(Context context) {
        super(context);
        controller = ReverseFlashController.get(context);
        setSaveEnabled(false);
        setTextSize(19);
        setTypeface(Typeface.DEFAULT_BOLD);
        setMinHeight(Math.round(56 * getResources().getDisplayMetrics().density));
        setSwitchMinWidth(Math.round(62 * getResources().getDisplayMetrics().density));
        setOnCheckedChangeListener((button, checked) -> {
            if (rendering) return;
            ReverseFlashController.State s = controller.state();
            if (s.authorized && checked != s.enabled) {
                if (!checked) controller.pause();
                else if (!s.busy) controller.resume();
            }
            refresh();
        });
        refresh();
    }

    void refresh() {
        ReverseFlashController.State s = controller.state();
        rendering = true;
        try {
            String title = s.servicePaused ? "倒挡自动闪灯 · 服务拒绝，已暂停" :
                    s.authorized ? "倒挡自动闪灯" : "倒挡自动闪灯 · 未授权";
            if (!title.contentEquals(getText())) setText(title);
            if (isChecked() != s.enabled) setChecked(s.enabled);
            boolean active = s.authorized && (!s.busy || s.enabled);
            setEnabled(active);
            setAlpha(active ? 1f : .55f);
        } finally {
            rendering = false;
        }
    }
}
