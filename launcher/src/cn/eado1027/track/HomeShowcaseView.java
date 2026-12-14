package cn.eado1027.track;

import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.GridLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.File;
import java.io.FileOutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Separate scenic home surface; the original desktop stays mounted beneath it. */
final class HomeShowcaseView extends FrameLayout {
    interface Host {
        void onReturnDesktop();
        void onVehicleHome();
        void onMap();
        void onClimate();
        void onEntertainment();
        void onChooseWallpaper();
        void onRefreshConditions();
        void onOpenPlayer();
        void onOpenMusicApp();
        void onConnectMusic();
    }

    private static final String WALLPAPER_NAME = "home-wallpaper.jpg";
    private static final String WALLPAPER_PREF = "home-wallpaper-custom";
    private static final String THEME_PREF = "home-showcase-theme";
    private static final ThemePreset[] THEMES = {
        new ThemePreset("日照金峰", R.drawable.cockpit_mountains,
                0xFFFFF8EC, 0xFFE8DDC9, 0xFFFFC86B, 0xA0FFD98C, 0x70946B46, 0xFF63451F,
                0x99F2CB83, 0x8E473A32,
                new int[]{0x183F5669, 0x0C243A46, 0x6A3C2924, 0xAA251A1C},
                new int[]{0x4A1F2731, 0x30202A33, 0x7A261F1D, 0xC51C161B},
                new int[]{0xE63B3533, 0xE12C2930},
                new int[]{0xFFFFC86B, 0xFFFFD983, 0xFFE8B968, 0xFFDCA36C, 0xFFFFC86B}),
        new ThemePreset("云雾青岚", R.drawable.card_clock_background,
                0xFFF2FFF8, 0xFFCDE5D8, 0xFF8BE0BB, 0xA07CE0B8, 0x70416D5B, 0xFF174437,
                0x998FE0BC, 0x8E24463D,
                new int[]{0x164F6A5F, 0x102A514A, 0x6D1E443C, 0xB4142E2C},
                new int[]{0x3E17362F, 0x2C1B3C35, 0x7A183A32, 0xC5102926},
                new int[]{0xE02F5148, 0xDE25443D},
                new int[]{0xFF6FC7A8, 0xFF95DEC5, 0xFFB6DCC1, 0xFF8ABEB3, 0xFF6FC7A8}),
        new ThemePreset("暗夜金浪", R.drawable.card_music_background,
                0xFFFFF1D7, 0xFFD7C7A9, 0xFFFFC15B, 0xA0E4AD59, 0x70916F4C, 0xFF513511,
                0x99D7A356, 0x8F292329,
                new int[]{0x4A17131A, 0x301A1721, 0x76201713, 0xCA110E14},
                new int[]{0x65110F15, 0x4A17131C, 0x99160F10, 0xE20D0B10},
                new int[]{0xE23C3027, 0xE2282228},
                new int[]{0xFFE3A94F, 0xFFFFC65C, 0xFFD48C42, 0xFFBA8557, 0xFFE3A94F})
    };

    private static final class ThemePreset {
        final String name;
        final int background, foreground, muted, accent, seekLine, controlSurface, primaryIcon, divider, conditionCard;
        final int[] dayOverlay, nightOverlay, musicCard, dockPalette;
        ThemePreset(String name, int background, int foreground, int muted, int accent, int seekLine,
                    int controlSurface, int primaryIcon, int divider, int conditionCard,
                    int[] dayOverlay, int[] nightOverlay, int[] musicCard, int[] dockPalette) {
            this.name=name; this.background=background; this.foreground=foreground; this.muted=muted;
            this.accent=accent; this.seekLine=seekLine; this.controlSurface=controlSurface;
            this.primaryIcon=primaryIcon; this.divider=divider; this.conditionCard=conditionCard;
            this.dayOverlay=dayOverlay; this.nightOverlay=nightOverlay; this.musicCard=musicCard;
            this.dockPalette=dockPalette;
        }
    }
    private final LauncherActivity activity;
    private final Host host;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ImageView wallpaper;
    private final View shade;
    private final FrameLayout mapCard;
    private final TextView mapFallback;
    private final View clockCard;
    private final TextView time, date, greeting, weather, location;
    private final DesktopMusicView musicCard;
    private final MusicRhythmView rhythmView;
    private final LinearLayout conditionsPanel;
    private final LinearLayout dock;
    private final DockRibbonDrawable dockRibbon;
    private final java.util.ArrayList<DockIconView> icons = new java.util.ArrayList<>();
    private final java.util.ArrayList<TextView> dockLabels = new java.util.ArrayList<>();
    private Bitmap customWallpaper;
    private AmapMapPreview mapThumbnail;
    private Runnable mapBoundsChanged;
    private boolean night, visible, released;
    private int wallpaperGeneration;
    private int themeIndex;

    private final Runnable clockTick = new Runnable() {
        @Override public void run() {
            if (released) return;
            Date now = new Date();
            String formatted = new SimpleDateFormat("HH:mm", Locale.getDefault()).format(now);
            SpannableString value = new SpannableString(formatted);
            int colon = formatted.indexOf(':');
            if (colon >= 0) value.setSpan(new ForegroundColorSpan(
                    (System.currentTimeMillis() / 1000L & 1L) == 0L ? accent() : 0x88FFFFFF),
                    colon, colon + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            time.setText(value);
            date.setText(new SimpleDateFormat("yyyy年M月d日  |  EEEE", Locale.CHINA).format(now));
            int hour = now.getHours();
            greeting.setText(hour < 6 ? "夜深了，注意休息" : hour < 11 ? "早上好，开启轻松旅程"
                    : hour < 14 ? "中午好，记得休息一下" : hour < 18 ? "下午好，旅途愉快" : "晚上好，一路平安");
            main.postDelayed(this, 1000L - System.currentTimeMillis() % 1000L);
        }
    };

    HomeShowcaseView(LauncherActivity activity, DesktopMusicView musicCard, Host host, boolean night) {
        super(activity);
        this.activity = activity; this.host = host; this.musicCard = musicCard; this.night = night;
        themeIndex = LauncherPreferences.prefs(activity).getInt(THEME_PREF, 0);
        if (themeIndex < 0 || themeIndex >= THEMES.length) themeIndex = 0;
        setClipChildren(true); setClipToPadding(true); setFocusableInTouchMode(true); setClickable(true);
        setBackgroundColor(Color.BLACK);

        wallpaper = new ImageView(activity);
        wallpaper.setScaleType(ImageView.ScaleType.CENTER_CROP);
        wallpaper.setImageResource(theme().background);
        addView(wallpaper, full());

        shade = new View(activity);
        shade.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0x2432475B, 0x08222A37, 0x5C18202C, 0xB51C1822}));
        addView(shade, full());

        mapCard = new FrameLayout(activity);
        mapCard.setClipChildren(true);
        mapCard.setBackground(mapSurface());
        if (Build.VERSION.SDK_INT >= 21) mapCard.setClipToOutline(true);
        mapCard.setElevation(dp(7));
        mapFallback = label("地图", 23, Color.WHITE);
        mapFallback.setGravity(Gravity.CENTER);
        mapFallback.setShadowLayer(dp(3), 0, dp(1), 0x99000000);
        mapCard.addView(mapFallback, full());
        mapCard.setOnClickListener(v -> { if (host != null) host.onMap(); });
        mapCard.setContentDescription("地图缩略图，点按打开地图");
        mapCard.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (mapBoundsChanged != null) mapBoundsChanged.run();
        });
        addView(mapCard, frame());

        clockCard = new View(activity);
        clockCard.setBackground(round(theme().controlSurface, 28));
        if (Build.VERSION.SDK_INT >= 21) clockCard.setClipToOutline(true);
        addView(clockCard, frame());

        time = label("00:00", 72, Color.WHITE);
        time.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
        time.setGravity(Gravity.CENTER);
        time.setShadowLayer(dp(7), 0, dp(3), 0x99000000);
        addView(time, frame());

        date = label("", 22, Color.WHITE);
        date.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        date.setGravity(Gravity.CENTER);
        date.setShadowLayer(dp(4), 0, dp(2), 0x88000000);
        addView(date, frame());

        greeting = label("", 21, Color.WHITE);
        greeting.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        greeting.setGravity(Gravity.CENTER);
        greeting.setShadowLayer(dp(4), 0, dp(2), 0x88000000);
        addView(greeting, frame());

        conditionsPanel = new LinearLayout(activity);
        conditionsPanel.setOrientation(LinearLayout.VERTICAL); conditionsPanel.setGravity(Gravity.CENTER_VERTICAL);
        conditionsPanel.setPadding(dp(17), dp(8), dp(17), dp(8));
        weather = label("天气获取中", 18, Color.WHITE);
        weather.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        location = label("正在定位", 15, 0xFFE3EAF2);
        conditionsPanel.addView(weather, new LinearLayout.LayoutParams(-1, 0, 1));
        conditionsPanel.addView(location, new LinearLayout.LayoutParams(-1, 0, 1));
        conditionsPanel.setOnClickListener(v -> { if (host != null) host.onRefreshConditions(); });
        conditionsPanel.setContentDescription("天气和当前位置，点按刷新");
        if (Build.VERSION.SDK_INT >= 21) conditionsPanel.setClipToOutline(true);
        addView(conditionsPanel, frame());

        addView(musicCard, frame());

        rhythmView = new MusicRhythmView(activity);
        rhythmView.setPadding(dp(14), dp(2), dp(14), dp(2));
        rhythmView.setAmplitudeScale(1.4f);
        rhythmView.setClickable(false);
        addView(rhythmView, frame());

        dock = new LinearLayout(activity);
        dock.setGravity(Gravity.CENTER_VERTICAL); dock.setPadding(dp(10), 0, dp(10), 0);
        dockRibbon = new DockRibbonDrawable(activity, night);
        dock.setBackground(dockRibbon);
        dockRibbon.setEnabled(LauncherPreferences.prefs(activity).getBoolean("dock-ribbon-enabled", true));
        addView(dock, frame());
        addDockItem("original", "桌面", () -> { if (host != null) host.onReturnDesktop(); });
        addDockItem("home", "车机主页", () -> { if (host != null) host.onVehicleHome(); });
        addDockItem("map", "地图", () -> { if (host != null) host.onMap(); });
        addDockItem("climate", "空调", () -> { if (host != null) host.onClimate(); });
        addDockItem("entertainment", "车娱", () -> { if (host != null) host.onEntertainment(); });
        addDockItem("settings", "设置", this::showBackgroundMenu);

        applyThemePalette(false);
        loadSavedWallpaper();
        refreshConditions(null);
        applyNight(night);
    }

    void setMusic(ExternalMusicController.State state) {
        if (musicCard != null) musicCard.setState(state);
        if (rhythmView != null) rhythmView.setState(state);
    }

    void setRhythmFrame(MusicRhythmController.Frame frame) {
        if (rhythmView != null) rhythmView.setFrame(frame);
    }

    void setMapThumbnail(AmapMapPreview preview) {
        if (mapThumbnail != null) mapCard.removeView(mapThumbnail);
        mapThumbnail = preview;
        if (preview == null) return;
        if (preview.getParent() instanceof android.view.ViewGroup)
            ((android.view.ViewGroup) preview.getParent()).removeView(preview);
        preview.setThumbnailMode(true);
        mapCard.addView(preview, new FrameLayout.LayoutParams(-1, -1));
        preview.setOnClickListener(v -> { if (host != null) host.onMap(); });
    }

    View mapCardView() { return mapCard; }

    void setMapBoundsChangedListener(Runnable listener) { mapBoundsChanged = listener; }

    void setConditions(LocalConditionsController.State state) { refreshConditions(state); }

    private void refreshConditions(LocalConditionsController.State state) {
        if (state == null) return;
        String weatherText = state.weatherAvailable ? state.weatherLabel : "暂无天气";
        if (!Double.isNaN(state.temperatureC)) weatherText += "  " + Math.round(state.temperatureC) + "°C";
        weather.setText(weatherText);
        location.setText(state.locationAvailable ? state.locationLabel : "正在获取当前位置");
    }

    void applyNight(boolean value) {
        night = value;
        applyThemePalette(false);
    }

    void onVisible(boolean value) {
        if (released) return;
        visible = value;
        main.removeCallbacks(clockTick);
        if (value) main.post(clockTick);
        if (musicCard != null) musicCard.onVisible(value);
        if (rhythmView != null) rhythmView.onVisible(value);
        if (dockRibbon != null) {
            dockRibbon.setEnabled(LauncherPreferences.prefs(activity).getBoolean("dock-ribbon-enabled", true));
            dockRibbon.setRunning(value);
        }
        for (DockIconView icon : icons) icon.setHostResumed(value);
    }

    void loadWallpaper(Uri uri, boolean persist) {
        if (released || uri == null) return;
        final int generation = ++wallpaperGeneration;
        new Thread(() -> {
            Bitmap decoded = HomeAmbientDrawable.decodeWallpaper(activity, uri);
            boolean saved = !persist;
            if (decoded != null && persist) {
                File temporary = new File(activity.getFilesDir(), WALLPAPER_NAME + ".tmp");
                File destination = new File(activity.getFilesDir(), WALLPAPER_NAME);
                try (FileOutputStream output = new FileOutputStream(temporary)) {
                    saved = decoded.compress(Bitmap.CompressFormat.JPEG, 91, output);
                    output.flush();
                    if (saved && destination.exists() && !destination.delete()) saved = false;
                    if (saved) saved = temporary.renameTo(destination);
                } catch (Exception failure) { saved = false; }
                if (saved) LauncherPreferences.prefs(activity).edit().putBoolean(WALLPAPER_PREF, true).commit();
                else temporary.delete();
            }
            final Bitmap image = decoded;
            final boolean persisted = saved;
            main.post(() -> {
                if (released || generation != wallpaperGeneration || activity.isDestroyed()) {
                    if (image != null && !image.isRecycled()) image.recycle();
                    return;
                }
                if (image == null || !persisted) {
                    if (image != null && !image.isRecycled()) image.recycle();
                    if (persist) android.widget.Toast.makeText(activity, "背景图片读取失败，请换一张图片", android.widget.Toast.LENGTH_SHORT).show();
                    return;
                }
                setWallpaperImage(image);
                if (persist) android.widget.Toast.makeText(activity, "背景已更换", android.widget.Toast.LENGTH_SHORT).show();
            });
        }, "home-showcase-wallpaper").start();
    }

    private void loadSavedWallpaper() {
        if (!LauncherPreferences.prefs(activity).getBoolean(WALLPAPER_PREF, false)) return;
        File saved = new File(activity.getFilesDir(), WALLPAPER_NAME);
        if (saved.isFile() && saved.length() > 0) loadWallpaper(Uri.fromFile(saved), false);
    }

    void restoreWallpaper() {
        ++wallpaperGeneration;
        LauncherPreferences.prefs(activity).edit().remove(WALLPAPER_PREF).commit();
        File saved = new File(activity.getFilesDir(), WALLPAPER_NAME);
        if (saved.exists()) saved.delete();
        if (customWallpaper != null && !customWallpaper.isRecycled()) customWallpaper.recycle();
        customWallpaper = null;
        wallpaper.setImageResource(theme().background);
    }

    void release() {
        if (released) return;
        released = true; visible = false; wallpaperGeneration++;
        main.removeCallbacksAndMessages(null);
        if (musicCard != null) musicCard.release();
        if (rhythmView != null) rhythmView.release();
        if (dockRibbon != null) dockRibbon.release();
        if (mapThumbnail != null) mapThumbnail.clear();
        mapThumbnail = null;
        for (DockIconView icon : icons) icon.release();
        wallpaper.setImageDrawable(null);
        if (customWallpaper != null && !customWallpaper.isRecycled()) customWallpaper.recycle();
        customWallpaper = null;
    }

    private void setWallpaperImage(Bitmap image) {
        if (customWallpaper != null && customWallpaper != image && !customWallpaper.isRecycled()) customWallpaper.recycle();
        customWallpaper = image;
        wallpaper.setImageBitmap(image);
    }

    private void showBackgroundMenu() {
        new AlertDialog.Builder(activity).setTitle("主题与背景")
                .setItems(new String[]{"切换主题", "更换背景", "恢复主题壁纸"}, (dialog, which) -> {
                    if (which == 0) showThemePicker();
                    else if (which == 1) { if (host != null) host.onChooseWallpaper(); }
                    else restoreWallpaper();
                }).show();
    }

    private void showThemePicker() {
        LinearLayout gallery = new LinearLayout(activity);
        gallery.setGravity(Gravity.CENTER); gallery.setPadding(dp(8), dp(6), dp(8), dp(6));
        final AlertDialog[] dialogRef = new AlertDialog[1];
        boolean car = DesktopFullscreen.hasVehicleBar();
        for (int i = 0; i < THEMES.length; i++) {
            final int selected = i;
            ThemePreset preset = THEMES[i];
            FrameLayout tile = new FrameLayout(activity);
            tile.setPadding(dp(3), dp(3), dp(3), dp(3));
            tile.setBackground(round(i == themeIndex ? preset.accent : 0x99FFFFFF, 15));
            ImageView preview = new ImageView(activity);
            preview.setScaleType(ImageView.ScaleType.CENTER_CROP);
            preview.setImageResource(preset.background);
            tile.addView(preview, new FrameLayout.LayoutParams(-1, -1));
            View tint = new View(activity);
            tint.setBackground(new GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP,
                    new int[]{preset.nightOverlay[preset.nightOverlay.length - 1], 0x00000000}));
            tile.addView(tint, new FrameLayout.LayoutParams(-1, -1));
            TextView title = label(preset.name, car ? 18 : 15, Color.WHITE);
            title.setGravity(Gravity.BOTTOM | Gravity.LEFT);
            title.setPadding(dp(13), dp(8), dp(10), dp(11));
            title.setShadowLayer(dp(3), 0, dp(1), Color.BLACK);
            tile.addView(title, new FrameLayout.LayoutParams(-1, -1));
            if (i == themeIndex) {
                TextView check = label("✓", car ? 20 : 17, preset.accent);
                check.setGravity(Gravity.CENTER);
                GradientDrawable badge = round(0xCC17222F, 14); check.setBackground(badge);
                FrameLayout.LayoutParams checkBox = new FrameLayout.LayoutParams(dp(28), dp(28), Gravity.TOP | Gravity.RIGHT);
                checkBox.setMargins(0, dp(8), dp(8), 0); tile.addView(check, checkBox);
            }
            tile.setContentDescription(preset.name + (i == themeIndex ? "，当前主题" : "，切换主题"));
            tile.setOnClickListener(v -> {
                applyTheme(selected, true);
                if (dialogRef[0] != null) dialogRef[0].dismiss();
            });
            LinearLayout.LayoutParams cell = new LinearLayout.LayoutParams(0, dp(car ? 132 : 104), 1f);
            cell.setMargins(dp(5), 0, dp(5), 0); gallery.addView(tile, cell);
        }
        dialogRef[0] = new AlertDialog.Builder(activity).setTitle("选择主题")
                .setView(gallery).setNegativeButton("关闭", null).create();
        dialogRef[0].show();
    }

    private void applyTheme(int index, boolean persist) {
        if (index < 0 || index >= THEMES.length) return;
        themeIndex = index;
        if (persist) LauncherPreferences.prefs(activity).edit().putInt(THEME_PREF, index).apply();
        applyThemePalette(true);
    }

    private void applyThemePalette(boolean updateWallpaper) {
        ThemePreset preset = theme();
        if (updateWallpaper && !LauncherPreferences.prefs(activity).getBoolean(WALLPAPER_PREF, false))
            wallpaper.setImageResource(preset.background);
        shade.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                night ? preset.nightOverlay : preset.dayOverlay));
        conditionsPanel.setBackground(round(preset.conditionCard, 28));
        mapCard.setBackground(mapSurface());
        clockCard.setBackground(round(preset.controlSurface, 28));
        mapFallback.setTextColor(preset.foreground);
        time.setTextColor(preset.foreground); date.setTextColor(preset.foreground);
        greeting.setTextColor(preset.foreground); weather.setTextColor(preset.foreground);
        location.setTextColor(preset.muted);
        if (musicCard != null) {
            musicCard.applyNight(night);
            musicCard.applyShowcasePalette(preset.foreground, preset.muted, preset.accent,
                    preset.seekLine, preset.controlSurface, preset.primaryIcon, preset.divider, preset.musicCard);
        }
        if (rhythmView != null) {
            rhythmView.applyNight(night);
            rhythmView.setBackground(round(preset.controlSurface, 24));
            if (Build.VERSION.SDK_INT >= 21) rhythmView.setClipToOutline(true);
        }
        if (dockRibbon != null) {
            dockRibbon.applyNight(night);
            dockRibbon.setPalette(preset.dockPalette);
        }
        for (int i = 0; i < icons.size(); i++) {
            icons.get(i).setColorFilter(preset.accent, android.graphics.PorterDuff.Mode.SRC_IN);
            if (i < dockLabels.size()) dockLabels.get(i).setTextColor(preset.foreground);
        }
        invalidate();
    }

    private ThemePreset theme() { return THEMES[themeIndex]; }

    private void addDockItem(String kind, String title, Runnable action) {
        LinearLayout item = new LinearLayout(activity);
        item.setOrientation(LinearLayout.VERTICAL); item.setGravity(Gravity.CENTER); item.setFocusable(true);
        item.setContentDescription(title);
        DockIconView icon = new DockIconView(activity, kind); icons.add(icon);
        int iconSize = DesktopFullscreen.hasVehicleBar() ? dp(37) : dp(30);
        item.addView(icon, new LinearLayout.LayoutParams(iconSize, iconSize));
        TextView text = label(title, DesktopFullscreen.hasVehicleBar() ? 12 : 10,
                theme().foreground);
        dockLabels.add(text);
        text.setGravity(Gravity.CENTER); text.setSingleLine(true);
        item.addView(text, new LinearLayout.LayoutParams(-1, dp(18)));
        item.setOnClickListener(v -> { icon.animateSelection(); action.run(); });
        dock.addView(item, new LinearLayout.LayoutParams(0, -1, 1));
    }

    private void layoutChildren(int width, int height) {
        if (width <= 0 || height <= 0) return;
        int leftX = Math.round(width * .035f), leftWidth = Math.round(width * .56f);
        place(mapCard, Math.round(width * .63f), Math.round(height * .15f),
                Math.round(width * .34f), Math.round(height * .56f));
        place(clockCard, leftX, Math.round(height * .045f), leftWidth, Math.round(height * .335f));
        int timeW = Math.round(width * .40f), timeH = Math.round(height * .16f);
        place(time, leftX + (leftWidth - timeW) / 2, Math.round(height * .055f), timeW, timeH);
        place(date, leftX, Math.round(height * .235f), leftWidth, Math.round(height * .065f));
        place(greeting, leftX, Math.round(height * .315f), leftWidth, Math.round(height * .065f));
        int conditionsWidth = leftWidth, conditionsHeight = Math.max(dp(44), Math.round(height * .13f));
        place(conditionsPanel, leftX + (leftWidth - conditionsWidth) / 2,
                Math.round(height * .385f), conditionsWidth, conditionsHeight);
        int musicHeight = Math.round(height * .20f);
        place(musicCard, leftX, Math.round(height * .535f), leftWidth, musicHeight);
        int dockHeight = Math.max(dp(58), Math.round(height * .135f));
        int dockY = height - dockHeight - Math.round(height * .035f);
        int rhythmHeight = Math.max(dp(30), Math.min(dp(52), Math.round(height * .075f)));
        place(rhythmView, Math.round(width * .025f), dockY - rhythmHeight - dp(6),
                Math.round(width * .95f), rhythmHeight);
        place(dock, Math.round(width * .018f), dockY,
                Math.round(width * .964f), dockHeight);

        float density = getResources().getDisplayMetrics().density;
        time.setTextSize(0, Math.max(dp(42), Math.min(dp(98), height * .135f)));
        date.setTextSize(0, Math.max(dp(17), Math.min(dp(30), height * .042f)));
        greeting.setTextSize(0, Math.max(dp(16), Math.min(dp(28), height * .039f)));
        weather.setTextSize(0, Math.max(dp(14), Math.min(dp(25), height * .034f)));
        location.setTextSize(0, Math.max(dp(12), Math.min(dp(21), height * .029f)));
    }

    private void place(View view, int x, int y, int width, int height) {
        FrameLayout.LayoutParams params = (FrameLayout.LayoutParams)view.getLayoutParams();
        params.width = Math.max(1, width); params.height = Math.max(1, height);
        params.gravity = Gravity.TOP | Gravity.LEFT; params.leftMargin = x; params.topMargin = y;
        view.setLayoutParams(params);
    }

    @Override protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
        super.onSizeChanged(width, height, oldWidth, oldHeight);
        layoutChildren(width, height);
    }

    private TextView label(String text, int size, int color) {
        TextView value = new TextView(activity); value.setText(text); value.setTextSize(size);
        value.setTextColor(color); value.setIncludeFontPadding(true); value.setMaxLines(1);
        value.setEllipsize(android.text.TextUtils.TruncateAt.END); return value;
    }

    private FrameLayout.LayoutParams frame() { return new FrameLayout.LayoutParams(1, 1); }
    private FrameLayout.LayoutParams full() { return new FrameLayout.LayoutParams(-1, -1); }
    private int accent() { return theme().accent; }
    private GradientDrawable mapSurface() {
        return round(night ? 0xCC14202A : 0xB82A3A46, 28);
    }
    private int dp(float value) { return Math.max(1, Math.round(value * getResources().getDisplayMetrics().density)); }
    private GradientDrawable round(int color, int radiusDp) {
        GradientDrawable shape = new GradientDrawable(); shape.setColor(color);
        shape.setCornerRadius(dp(radiusDp));
        return shape;
    }
}
