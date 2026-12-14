package cn.eado1027.track;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

public final class MainActivity extends Activity {
    @Override protected void attachBaseContext(Context base) {
        super.attachBaseContext(DesktopFullscreen.vehicleTypography(base));
    }

    private static final int LOCATION = 10, BACKGROUND = 11, PICK_FILE = 12, WRITE = 13;
    private static final int ARCHIVE_PAGE = 30;
    private static final int WHITE = Color.rgb(240, 246, 252), MUTED = Color.rgb(166, 184, 201);
    private static final String MIME = "application/gpx+xml";
    private SharedPreferences prefs;
    private InternalPageTheme pageTheme;
    private TextView status;
    private Switch auto;
    private Button boot;
    private LinearLayout archive;
    private TextView archiveTitle;
    private Button manageArchive;
    private Button deleteSelection;
    private File directory;
    private String exportName;
    private boolean rendering;
    private long archiveVersion = -1L;
    private final Set<String> selection = new LinkedHashSet<>();
    private int archiveLimit = ARCHIVE_PAGE;
    private boolean managingArchive, deletingArchive;

    private final SharedPreferences.OnSharedPreferenceChangeListener watcher = (settings, key) -> {
        renderStatus();
        if (Settings.ARCHIVE.equals(key)) renderArchive();
    };

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().setFlags(android.view.WindowManager.LayoutParams.FLAG_FULLSCREEN,
                android.view.WindowManager.LayoutParams.FLAG_FULLSCREEN);
        prefs = Settings.prefs(this);
        directory = new File(getFilesDir(), "trips");
        if (state != null) {
            exportName = state.getString("export");
            managingArchive = state.getBoolean("manage-archive");
            archiveLimit = Math.max(ARCHIVE_PAGE, state.getInt("archive-limit", ARCHIVE_PAGE));
            ArrayList<String> selected = state.getStringArrayList("archive-selection");
            if (selected != null && managingArchive) selection.addAll(selected);
        }
        makeView();
        pageTheme = new InternalPageTheme(this);
        if (state == null && !prefs.contains("setup")) {
            prefs.edit().putBoolean("setup", true).apply();
            // The launcher owns the first-run default. Opening the archive must
            // preserve a person deliberately disabling automatic recording.
            if (prefs.getBoolean(Settings.ENABLED, false)) enable();
        }
    }

    @Override public void onResume() {
        super.onResume();
        DesktopFullscreen.setVehicleBarHidden(this, true);
        if (!DesktopSession.isActive()) {
            startActivity(new Intent(this, LauncherActivity.class).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP));
            finish();
            return;
        }
        pageTheme.start();
        prefs.registerOnSharedPreferenceChangeListener(watcher);
        if (prefs.getBoolean(Settings.ENABLED, false) && Settings.fine(this)) Settings.start(this);
        renderStatus();
        if (archiveVersion != prefs.getLong(Settings.ARCHIVE, 0L)) renderArchive();
    }

    @Override public void onPause() {
        DesktopFullscreen.setVehicleBarHidden(this, false);
        if (pageTheme != null) pageTheme.stop();
        prefs.unregisterOnSharedPreferenceChangeListener(watcher);
        super.onPause();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        state.putString("export", exportName);
        state.putBoolean("manage-archive", managingArchive);
        state.putInt("archive-limit", archiveLimit);
        state.putStringArrayList("archive-selection", new ArrayList<>(selection));
        super.onSaveInstanceState(state);
    }

    private void makeView() {
        LinearLayout page = column();
        page.setBackgroundColor(Color.rgb(13, 22, 34));
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(Color.rgb(13, 22, 34));
        LinearLayout root = column();
        int pad = dp(20);
        root.setPadding(pad, dp(16), pad, pad);
        scroll.addView(root);

        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(14), dp(4), dp(16), dp(4));
        Button back = new Button(this);
        back.setText("‹ 返回桌面"); back.setAllCaps(false); back.setTextSize(14);
        back.setOnClickListener(v -> returnToDesktop());
        header.addView(back, new LinearLayout.LayoutParams(dp(124), dp(46)));
        TextView title = label("行程轨迹", 24, WHITE);
        title.setTypeface(null, Typeface.BOLD);
        title.setPadding(dp(18), 0, 0, 0);
        header.addView(title, new LinearLayout.LayoutParams(0, -2, 1f));
        auto = new Switch(this);
        auto.setText("自动记录");
        auto.setTextColor(WHITE);
        auto.setPadding(dp(6), dp(8), dp(4), dp(8));
        header.addView(auto);
        page.addView(header, new LinearLayout.LayoutParams(-1, dp(62)));
        page.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(new LandscapeStage(this, page));
        auto.setOnCheckedChangeListener((view, checked) -> {
            if (rendering) return;
            if (checked) enable();
            else {
                prefs.edit().putBoolean(Settings.ENABLED, false).putString(Settings.STATUS, "已暂停自动记录").commit();
                stopService(new Intent(this, TrackService.class));
            }
        });

        status = label("", 18, Color.rgb(134, 204, 255));
        status.setPadding(0, dp(7), 0, dp(7));
        root.addView(status);

        boot = new Button(this);
        boot.setText("设置轨迹定位权限");
        boot.setOnClickListener(view -> configureBoot());
        root.addView(boot, new LinearLayout.LayoutParams(-2, -2));
        if ("cn.eado1027.track".equals(getPackageName())) {
            Intent hotspotIntent = new Intent().setClassName(this, getPackageName() + ".HotspotActivity");
            Button hotspot = new Button(this);
            hotspot.setText("热点同步");
            hotspot.setOnClickListener(view -> startActivity(hotspotIntent));
            root.addView(hotspot, new LinearLayout.LayoutParams(-2, -2));
        }
        LinearLayout historyHeader = new LinearLayout(this);
        historyHeader.setGravity(Gravity.CENTER_VERTICAL);
        historyHeader.setPadding(0, dp(12), 0, dp(5));
        archiveTitle = label("已保存行程", 20, WHITE);
        archiveTitle.setTypeface(null, Typeface.BOLD);
        historyHeader.addView(archiveTitle, new LinearLayout.LayoutParams(0, -2, 1));
        manageArchive = new Button(this);
        manageArchive.setText("管理");
        manageArchive.setOnClickListener(v -> {
            managingArchive = !managingArchive;
            selection.clear();
            renderArchive();
        });
        historyHeader.addView(manageArchive);
        root.addView(historyHeader);
        deleteSelection = new Button(this);
        deleteSelection.setVisibility(View.GONE);
        deleteSelection.setOnClickListener(v -> confirmArchiveDeletion());
        root.addView(deleteSelection, new LinearLayout.LayoutParams(-2, -2));
        archive = column();
        root.addView(archive);
    }

    private void returnToDesktop() {
        startActivity(new Intent(this, LauncherActivity.class).setAction(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_HOME)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP));
        finish();
    }

    private LinearLayout column() {
        LinearLayout view = new LinearLayout(this);
        view.setOrientation(LinearLayout.VERTICAL);
        return view;
    }

    private TextView label(String value, int size, int color) {
        TextView text = new TextView(this);
        text.setText(value);
        text.setTextSize(size);
        text.setTextColor(color);
        return text;
    }

    private int dp(int size) { return (int) (size * getResources().getDisplayMetrics().density + 0.5f); }

    private void renderStatus() {
        rendering = true;
        boolean enabled = prefs.getBoolean(Settings.ENABLED, false);
        auto.setChecked(enabled);
        boolean fine = Settings.fine(this);
        String value = prefs.getString(Settings.STATUS, "尚未开启自动记录");
        status.setText(enabled && !fine ? "尚未授予精确定位，请重新开启" : value);
        boot.setVisibility(!fine ? View.VISIBLE : View.GONE);
        rendering = false;
    }

    private void enable() {
        if (!Settings.fine(this)) {
            renderStatus();
            if (Build.VERSION.SDK_INT >= 23) {
                requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION,
                        Manifest.permission.ACCESS_COARSE_LOCATION}, LOCATION);
            } else {
                toast("请在系统设置中允许定位，并开启 GPS 后重新启用记录");
            }
            return;
        }
        if (!prefs.getBoolean(Settings.ENABLED, false)) {
            prefs.edit().putBoolean(Settings.ENABLED, true).putString(Settings.STATUS, "正在开启自动记录").commit();
        }
        Settings.start(this);
        renderStatus();
    }

    private void configureBoot() {
        Intent intent = new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:" + getPackageName()));
        try { startActivity(intent); } catch (ActivityNotFoundException ignored) { }
    }

    @Override public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        if (Build.VERSION.SDK_INT >= 23) super.onRequestPermissionsResult(code, permissions, results);
        if (code == LOCATION) {
            if (Settings.fine(this)) enable();
            else {
                prefs.edit().putString(Settings.STATUS, "未授权精确定位 · 自动记录未开启").apply();
                renderStatus();
            }
        } else if (code == WRITE) {
            if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) exportDownloads();
            else toast("未授权保存文件，原始轨迹仍在车机");
        } else if (code == BACKGROUND) renderStatus();
    }

    private void renderArchive() {
        archiveVersion = prefs.getLong(Settings.ARCHIVE, 0L);
        archive.removeAllViews();
        File[] files = new TripStore(directory).list();
        Set<String> available = new HashSet<>();
        for (File file : files) available.add(file.getName());
        selection.retainAll(available);
        if (files.length == 0) managingArchive = false;
        archiveTitle.setText("已保存行程（" + files.length + "）");
        manageArchive.setText(managingArchive ? "完成" : "管理");
        manageArchive.setVisibility(files.length == 0 ? View.GONE : View.VISIBLE);
        manageArchive.setEnabled(!deletingArchive);
        updateDeleteSelection();
        if (files.length == 0) {
            archive.addView(label("暂无已保存行程", 15, MUTED));
            if (pageTheme != null) pageTheme.apply();
            return;
        }
        SimpleDateFormat formatter = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault());
        int count = Math.min(files.length, archiveLimit);
        for (int i = 0; i < count; i++) {
            File file = files[i];
            String name = file.getName();
            LinearLayout row = new LinearLayout(this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            long stamp = file.lastModified();
            try { stamp = Long.parseLong(name.substring(5, name.length() - 4).split("-", 2)[0]); }
            catch (RuntimeException ignored) { }
            String formatted = formatter.format(new Date(stamp));
            if (managingArchive) {
                CheckBox choice = new CheckBox(this);
                choice.setText(formatted);
                choice.setTextColor(WHITE);
                choice.setTextSize(17);
                choice.setChecked(selection.contains(name));
                choice.setEnabled(!deletingArchive);
                choice.setOnCheckedChangeListener((button, checked) -> {
                    if (checked) selection.add(name);
                    else selection.remove(name);
                    updateDeleteSelection();
                });
                row.addView(choice, new LinearLayout.LayoutParams(-1, -2));
            } else {
                row.addView(label(formatted, 17, WHITE), new LinearLayout.LayoutParams(0, -2, 1f));
                Button save = new Button(this);
                save.setText("导出 GPX");
                save.setOnClickListener(v -> pickExport(name));
                row.addView(save);
            }
            archive.addView(row);
        }
        if (files.length > count) {
            Button showOlder = new Button(this);
            showOlder.setText("查看更早行程（" + count + "/" + files.length + "）");
            showOlder.setEnabled(!deletingArchive);
            showOlder.setOnClickListener(v -> {
                archiveLimit += ARCHIVE_PAGE;
                renderArchive();
            });
            archive.addView(showOlder, new LinearLayout.LayoutParams(-2, -2));
        }
        if (pageTheme != null) pageTheme.apply();
    }

    private void updateDeleteSelection() {
        deleteSelection.setVisibility(managingArchive ? View.VISIBLE : View.GONE);
        deleteSelection.setEnabled(!deletingArchive && !selection.isEmpty());
        deleteSelection.setText(deletingArchive ? "正在删除…" : "删除所选（" + selection.size() + "）");
    }

    private void confirmArchiveDeletion() {
        if (deletingArchive || selection.isEmpty()) return;
        ArrayList<String> names = new ArrayList<>(selection);
        AlertDialog confirmation = new AlertDialog.Builder(this)
                .setTitle("删除 " + names.size() + " 条本机轨迹？")
                .setMessage("删除后无法恢复。不会删除当前正在记录的行程、已导出或已同步到手机的副本，也不会改动长安官方行程。")
                .setNegativeButton("取消", null)
                .setPositiveButton("删除", (dialog, which) -> deleteArchive(names))
                .show();
        if (pageTheme != null) pageTheme.styleDialog(confirmation);
    }

    private void deleteArchive(ArrayList<String> names) {
        deletingArchive = true;
        renderArchive();
        new Thread(() -> {
            Set<String> removed = new HashSet<>();
            TripStore store = new TripStore(directory);
            for (String name : names) {
                try {
                    if (store.deleteCompleted(name)) removed.add(name);
                } catch (IOException | SecurityException ignored) {
                    // Report partial failure without attempting to remove any other files.
                }
            }
            if (!removed.isEmpty()) prefs.edit().putLong(Settings.ARCHIVE, SystemClock.elapsedRealtime()).apply();
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                deletingArchive = false;
                selection.removeAll(removed);
                renderArchive();
                int missed = names.size() - removed.size();
                if (missed == 0) toast("已删除 " + removed.size() + " 条本机轨迹");
                else if (removed.isEmpty()) toast("未删除选中的轨迹，记录可能已不存在或暂不可删除");
                else toast("已删除 " + removed.size() + " 条，" + missed + " 条未删除");
            });
        }, "track-delete").start();
    }

    private void pickExport(String name) {
        exportName = name;
        if (Build.VERSION.SDK_INT < 19) {
            exportDownloads();
            return;
        }
        Intent picker = new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType(MIME).putExtra(Intent.EXTRA_TITLE, name);
        try { startActivityForResult(picker, PICK_FILE); }
        catch (ActivityNotFoundException unavailable) {
            if (Build.VERSION.SDK_INT >= 23 && Build.VERSION.SDK_INT <= 28 && checkSelfPermission(
                    Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE}, WRITE);
            } else exportDownloads();
        }
    }

    @Override protected void onActivityResult(int code, int result, Intent data) {
        super.onActivityResult(code, result, data);
        if (code != PICK_FILE || result != RESULT_OK || data == null || data.getData() == null) return;
        File source = source();
        if (source == null) return;
        Uri destination = data.getData();
        export(() -> copy(source, getContentResolver().openOutputStream(destination, "wt")), "轨迹已导出");
    }

    private File source() {
        if (exportName == null || !exportName.matches("trip-[0-9]+(?:-[0-9]+)?\\.gpx")) return null;
        File file = new File(directory, exportName);
        return file.isFile() ? file : null;
    }

    private void exportDownloads() {
        File file = source();
        if (file == null) return;
        export(() -> {
            if (Build.VERSION.SDK_INT >= 29) {
                ContentValues values = new ContentValues();
                values.put(MediaStore.Downloads.DISPLAY_NAME, file.getName());
                values.put(MediaStore.Downloads.MIME_TYPE, MIME);
                values.put(MediaStore.Downloads.IS_PENDING, 1);
                Uri uri = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
                if (uri == null) throw new IOException("Cannot create download");
                try {
                    copy(file, getContentResolver().openOutputStream(uri));
                    values.clear();
                    values.put(MediaStore.Downloads.IS_PENDING, 0);
                    getContentResolver().update(uri, values, null, null);
                } catch (IOException | RuntimeException e) {
                    getContentResolver().delete(uri, null, null);
                    throw e;
                }
            } else {
                File folder = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
                if (!folder.mkdirs() && !folder.isDirectory()) throw new IOException("Downloads unavailable");
                File destination = new File(folder, file.getName());
                if (!destination.createNewFile()) throw new IOException("Export already exists");
                try { copy(file, new FileOutputStream(destination)); }
                catch (IOException | RuntimeException error) { destination.delete(); throw error; }
            }
        }, "已保存至车机下载目录");
    }

    private interface Export { void write() throws IOException; }

    private void export(Export task, String success) {
        new Thread(() -> {
            try { task.write(); runOnUiThread(() -> toast(success)); }
            catch (IOException | RuntimeException error) { runOnUiThread(() -> toast("导出失败，原始轨迹仍在车机")); }
        }, "track-export").start();
    }

    private static void copy(File file, OutputStream destination) throws IOException {
        if (destination == null) throw new IOException("Export not writable");
        try (OutputStream output = destination; FileInputStream input = new FileInputStream(file)) {
            byte[] data = new byte[8192];
            for (int size; (size = input.read(data)) > 0;) output.write(data, 0, size);
        }
    }

    private void toast(String value) { Toast.makeText(this, value, Toast.LENGTH_LONG).show(); }
}
