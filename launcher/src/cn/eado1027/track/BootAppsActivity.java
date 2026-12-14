package cn.eado1027.track;

import android.app.Activity;
import android.graphics.Color;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.List;

/**
 * Chooses the two companion apps used by the persisted startup sequence.
 * The order is intentionally fixed: desktop, map, music, desktop.
 */
public final class BootAppsActivity extends Activity {
    private LinearLayout list;
    private TextView selected;
    private List<AppLauncher.Entry> apps;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().setFlags(android.view.WindowManager.LayoutParams.FLAG_FULLSCREEN,
                android.view.WindowManager.LayoutParams.FLAG_FULLSCREEN);
        build();
    }

    private void build() {
        ScrollView scroll = new ScrollView(this);
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(dp(18), dp(14), dp(18), dp(24));
        page.setBackgroundColor(0xFFF2F5F8);
        LinearLayout title = new LinearLayout(this);
        title.setGravity(Gravity.CENTER_VERTICAL);
        Button back = button("返回"); back.setOnClickListener(v -> finish());
        title.addView(back, new LinearLayout.LayoutParams(dp(82), dp(44)));
        TextView heading = text("开机应用顺序", 22, 0xFF1D2E3A);
        LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(0, dp(44), 1f);
        hp.leftMargin = dp(12); title.addView(heading, hp);
        page.addView(title);
        selected = text("", 15, 0xFF167E82);
        selected.setPadding(dp(4), dp(12), dp(4), dp(12));
        page.addView(selected);
        TextView note = text("桌面启动后：1 秒打开地图，再过 1 秒打开音乐，随后返回桌面。此页只保存应用包名，不读取账号信息。", 13, 0xFF6B808D);
        note.setPadding(dp(4), 0, dp(4), dp(14)); page.addView(note);
        list = new LinearLayout(this); list.setOrientation(LinearLayout.VERTICAL); page.addView(list);
        scroll.addView(page, new ScrollView.LayoutParams(-1, -2)); setContentView(scroll);
        refresh();
    }

    private void refresh() {
        if (list == null) return;
        list.removeAllViews();
        apps = AppLauncher.installed(this);
        String map = LauncherPreferences.mapPackage(this), music = LauncherPreferences.musicPackage(this);
        selected.setText("地图：" + AppLauncher.label(this, map) + "    音乐：" + AppLauncher.label(this, music));
        for (final AppLauncher.Entry app : apps) {
            LinearLayout row = new LinearLayout(this); row.setGravity(Gravity.CENTER_VERTICAL);
            TextView label = text(app.label + "\n" + app.packageName, 15, 0xFF1D2E3A);
            row.addView(label, new LinearLayout.LayoutParams(0, dp(58), 1f));
            Button mapButton = button(map.equals(app.packageName) ? "地图 ✓" : "设为地图");
            mapButton.setOnClickListener(v -> {
                LauncherPreferences.prefs(this).edit().putString(LauncherPreferences.MAP, app.packageName).commit();
                DesktopStartupController.get(this).onPackagesChanged(); refresh();
            });
            row.addView(mapButton, new LinearLayout.LayoutParams(dp(102), dp(44)));
            Button musicButton = button(music.equals(app.packageName) ? "音乐 ✓" : "设为音乐");
            musicButton.setOnClickListener(v -> {
                LauncherPreferences.prefs(this).edit().putString(LauncherPreferences.MUSIC, app.packageName).commit();
                DesktopStartupController.get(this).onPackagesChanged(); refresh();
            });
            LinearLayout.LayoutParams mp = new LinearLayout.LayoutParams(dp(102), dp(44));
            mp.leftMargin = dp(8); row.addView(musicButton, mp);
            row.setPadding(0, dp(5), 0, dp(5)); list.addView(row);
        }
        if (apps.isEmpty()) list.addView(text("没有可启动的外部应用", 15, 0xFF6B808D));
    }

    private Button button(String value) {
        Button button = new Button(this); button.setText(value); button.setTextSize(13); button.setAllCaps(false);
        button.setTextColor(0xFF1D2E3A); button.setBackgroundColor(Color.WHITE); return button;
    }
    private TextView text(String value, int size, int color) {
        TextView text = new TextView(this); text.setText(value); text.setTextSize(size); text.setTextColor(color);
        text.setGravity(Gravity.CENTER_VERTICAL); return text;
    }
    private int dp(int value) { return (int) (value * getResources().getDisplayMetrics().density + .5f); }
}
