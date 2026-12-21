package cn.eado1027.track;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Build;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.Button;
import android.widget.CompoundButton;
import android.widget.TextView;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.WeakHashMap;

/** Recolors an existing internal page; never rebuilds controls or user state. */
final class InternalPageTheme implements SharedPreferences.OnSharedPreferenceChangeListener {
    private static final int PRIMARY = 1, SECONDARY = 2, ACCENT = 3;
    private final Activity activity;
    private final SharedPreferences preferences;
    private final WeakHashMap<View, Integer> textRoles = new WeakHashMap<View, Integer>();
    private final WeakHashMap<View, Boolean> applied = new WeakHashMap<View, Boolean>();
    private final WeakHashMap<View, Boolean> pageBackgrounds = new WeakHashMap<View, Boolean>();
    private final ArrayList<WeakReference<AlertDialog>> dialogs = new ArrayList<WeakReference<AlertDialog>>();
    private boolean started;
    private Boolean windowNight;

    InternalPageTheme(Activity activity) {
        this.activity = activity;
        preferences = LauncherPreferences.prefs(activity);
    }
    void start() {
        if (!started) { preferences.registerOnSharedPreferenceChangeListener(this); started = true; }
        apply();
    }
    void stop() {
        if (started) preferences.unregisterOnSharedPreferenceChangeListener(this);
        started = false;
    }
    @Override public void onSharedPreferenceChanged(SharedPreferences prefs, String key) {
        if (!"ui-night".equals(key)) return;
        activity.runOnUiThread(new Runnable() { @Override public void run() { apply(); }});
    }
    void apply() {
        boolean night = preferences.getBoolean("ui-night", false);
        if (windowNight == null || windowNight.booleanValue() != night) {
            styleWindow(activity.getWindow(), night);
            windowNight = night;
        }
        recolor(activity.getWindow().getDecorView(), night);
        Iterator<WeakReference<AlertDialog>> iterator = dialogs.iterator();
        while (iterator.hasNext()) {
            AlertDialog dialog = iterator.next().get();
            if (dialog == null || !dialog.isShowing()) iterator.remove();
            else if (dialog.getWindow() != null) {
                styleWindow(dialog.getWindow(), night); recolor(dialog.getWindow().getDecorView(), night);
                JadeActions.buttons(dialog,night);
            }
        }
    }
    void styleDialog(AlertDialog dialog) {
        if (dialog == null) return;
        dialogs.add(new WeakReference<AlertDialog>(dialog)); apply();
    }
    private void styleWindow(Window window, boolean night) {
        window.setBackgroundDrawable(CockpitTheme.background(night));
        if (Build.VERSION.SDK_INT >= 21) {
            window.setStatusBarColor(background(night)); window.setNavigationBarColor(background(night));
        }
        if (Build.VERSION.SDK_INT >= 23) {
            int flags = window.getDecorView().getSystemUiVisibility();
            window.getDecorView().setSystemUiVisibility(night ? flags & ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
                    : flags | View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);
        }
    }
    private void recolor(View view, boolean night) {
        Boolean previous = applied.get(view);
        if (previous == null || previous.booleanValue() != night) {
            if (view.getBackground() instanceof ColorDrawable) {
                int color = ((ColorDrawable) view.getBackground()).getColor();
                if (color == Color.rgb(13, 22, 34) || color == background(false) || color == background(true)) {
                    pageBackgrounds.put(view, true);
                }
            }
            if (pageBackgrounds.containsKey(view)) view.setBackground(CockpitTheme.background(night));
            if (view instanceof TextView) {
                TextView label = (TextView) view;
                if (view instanceof Button && !(view instanceof CompoundButton)) {
                    label.setTextColor(new ColorStateList(new int[][]{
                            new int[]{-android.R.attr.state_enabled}, new int[]{}},
                            new int[]{night ? Color.rgb(96, 111, 117) : Color.rgb(135, 149, 151),
                                    CockpitTheme.accent(night)}));
                    view.setBackground(buttonBackground(night));
                    ((Button) view).setAllCaps(false);
                } else {
                    Integer role = textRoles.get(view);
                    if (role == null) {
                        int old = label.getCurrentTextColor();
                        role = old == Color.rgb(166, 184, 201) ? SECONDARY
                                : old == Color.rgb(134, 204, 255) ? ACCENT : PRIMARY;
                        textRoles.put(view, role);
                    }
                    label.setTextColor(role == SECONDARY ? CockpitTheme.secondary(night)
                            : role == ACCENT ? CockpitTheme.accent(night) : CockpitTheme.foreground(night));
                }
            }
            applied.put(view, night);
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) recolor(group.getChildAt(i), night);
        }
    }
    private StateListDrawable buttonBackground(boolean night) {
        StateListDrawable drawable = new StateListDrawable();
        drawable.addState(new int[]{android.R.attr.state_pressed}, rounded(night ? 0x606087a4 : 0xB8DAE6FA));
        drawable.addState(new int[]{-android.R.attr.state_enabled}, rounded(night ? 0x303C4659 : 0x40EDF1F8));
        drawable.addState(new int[]{}, CockpitTheme.card(activity, night, 14));
        return drawable;
    }
    private GradientDrawable rounded(int color) {
        GradientDrawable drawable = new GradientDrawable(); drawable.setColor(color);
        drawable.setCornerRadius(10 * activity.getResources().getDisplayMetrics().density);
        return drawable;
    }
    private static int background(boolean night) {
        return night ? 0xFF0C1B2A : 0xFFDEE4F0;
    }
}
