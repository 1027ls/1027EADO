package cn.eado1027.track;

import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.TypedValue;
import android.text.TextUtils;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.EditText;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Locale;

/** Companion playback page: every track, timestamp and lyric comes from a real source. */
public final class MusicPlayerView extends LinearLayout {
    public interface Host {
        void onBackToDesktop();
        void onChooseLyrics();
        void onChooseLyricsDirectory();
        void onOpenPlayerSettings();
        void onChoosePlayer();
        default void onOpenRhythmSettings() { }
        default void onRequestRhythmPermission() { }
    }
    private static final int SEEK_STEPS = 10000;
    private final ExternalMusicController controller;
    private final Host host;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final SharedPreferences preferences;
    private final LyricsView lyrics;
    private final RotatingMusicCoverView cover;
    private final MusicAmbientDrawable ambient, coverAmbient;
    private final MusicRhythmView rhythm;
    private final TextView source, song, artist, elapsed, duration, connect;
    private final SeekBar seek;
    private final LinearLayout header, metadata, body, artArea, lyricArea, footer, controls;
    private final Glyph back, settings, previous, toggle, next;
    private ExternalMusicController.State state;
    private boolean night, visible, released, tracking, seekCancelled;
    private int foreground, secondary, accent, page, card, line;
    private long dragPosition;
    private final float timeTextSizeSp;
    private String dragTrack = "";
    private String lastLyrics = "", lastLyricsSource = "";
    private AlertDialog menu;
    private TextView lyricColorPreview;

    private final Runnable progressTick = new Runnable() {
        @Override public void run() {
            if (!visible || released) return;
            updateProgress();
            main.postDelayed(this, 200);
        }
    };

    public MusicPlayerView(Context context, ExternalMusicController controller, Host host) {
        super(context);
        this.controller = controller; this.host = host;
        timeTextSizeSp = DesktopFullscreen.hasVehicleBar() ? 16 : 12;
        ambient = new MusicAmbientDrawable(context, false);
        coverAmbient = new MusicAmbientDrawable(context, true);
        preferences = context.getSharedPreferences("player-display-v1", Context.MODE_PRIVATE);
        setOrientation(VERTICAL);
        setPadding(0, dp(4), 0, dp(2));

        header = new PlayerHeader(context); header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(20), 0, dp(20), 0);
        back = new Glyph(context, "back"); back.setContentDescription("返回桌面");
        back.setOnClickListener(v -> { if (host != null) host.onBackToDesktop(); });
        header.addView(back, new LayoutParams(dp(48), dp(48)));
        metadata = new LinearLayout(context); metadata.setOrientation(VERTICAL); metadata.setGravity(Gravity.CENTER);
        metadata.setPadding(dp(6), 0, dp(6), 0);
        song = text("音乐", 22); song.setSingleLine(true); song.setEllipsize(TextUtils.TruncateAt.END);
        song.setGravity(Gravity.CENTER);
        song.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        metadata.addView(song, new LayoutParams(-1, dp(24)));
        artist = text("", 12); artist.setSingleLine(true); artist.setEllipsize(TextUtils.TruncateAt.END);
        artist.setGravity(Gravity.CENTER);
        metadata.addView(artist, new LayoutParams(-1, dp(16)));
        header.addView(metadata, new LayoutParams(0, -1, 1));
        source = text("选择音乐 App", 12); source.setGravity(Gravity.CENTER_VERTICAL | Gravity.RIGHT);
        source.setSingleLine(true); source.setEllipsize(TextUtils.TruncateAt.END);
        source.setPadding(dp(4), 0, dp(12), 0);
        source.setOnClickListener(v -> { if (host != null) host.onChoosePlayer(); });
        header.addView(source, new LayoutParams(dp(86), -1));
        connect = text("连接音乐", 12); connect.setGravity(Gravity.CENTER);
        connect.setOnClickListener(v -> connectPlayer());
        header.addView(connect, new LayoutParams(dp(96), -1));
        settings = new Glyph(context, "menu"); settings.setContentDescription("播放设置");
        settings.setOnClickListener(v -> showSettings());
        header.addView(settings, new LayoutParams(dp(42), dp(36)));
        addView(header, new LayoutParams(-1, dp(42)));

        body = new LinearLayout(context);
        body.setPadding(dp(20), dp(3), dp(20), 0);
        artArea = new LinearLayout(context); artArea.setOrientation(VERTICAL); artArea.setGravity(Gravity.CENTER);
        artArea.setPadding(dp(8), 0, dp(8), 0);
        cover = new RotatingMusicCoverView(context, true);
        cover.setNightDimmingEnabled(true);
        cover.setClickable(true);
        cover.setOnClickListener(v -> openPlayer());
        artArea.addView(cover, new LayoutParams(-1, -1));

        footer = new TimeRow(context); footer.setGravity(Gravity.CENTER_VERTICAL);
        footer.setPadding(dp(24), 0, dp(24), 0);
        elapsed = new TimeLabel(context); elapsed.setGravity(Gravity.LEFT | Gravity.CENTER_VERTICAL);
        duration = new TimeLabel(context); duration.setGravity(Gravity.RIGHT | Gravity.CENTER_VERTICAL);
        seek = new ThinSeekBar(context); seek.setMax(SEEK_STEPS); seek.setEnabled(false);
        seek.setPadding(dp(6), 0, dp(6), 0);
        footer.addView(elapsed, new LayoutParams(LayoutParams.WRAP_CONTENT, -1));
        footer.addView(seek, new LayoutParams(0, -1, 1));
        footer.addView(duration, new LayoutParams(LayoutParams.WRAP_CONTENT, -1));
        controls = new LinearLayout(context); controls.setGravity(Gravity.CENTER);
        previous = new Glyph(context, "previous"); previous.setContentDescription("上一首");
        toggle = new Glyph(context, "play"); toggle.setContentDescription("播放或暂停");
        next = new Glyph(context, "next"); next.setContentDescription("下一首");
        previous.setOnClickListener(v -> { if (!controller.previous()) notice("播放器暂不支持上一首"); });
        toggle.setOnClickListener(v -> { if (!controller.toggle()) connectPlayer(); });
        next.setOnClickListener(v -> { if (!controller.next()) notice("播放器暂不支持下一首"); });
        controls.addView(previous, new LayoutParams(0, -1, 1));
        controls.addView(toggle, new LayoutParams(0, -1, 1));
        controls.addView(next, new LayoutParams(0, -1, 1));

        lyricArea = new LinearLayout(context); lyricArea.setOrientation(VERTICAL);
        lyricArea.setPadding(dp(2), 0, dp(2), 0);
        lyrics = new LyricsView(context);
        lyrics.setChooseLyricsAction(() -> {
            if (state != null && KuwoLyricsClient.isSupportedPackage(state.packageName)) controller.retryLyrics();
            else if (host != null) host.onChooseLyrics();
        });
        lyrics.setFontSizeSp(lyricFontSize());
        lyrics.setAutoScroll(preferences.getBoolean("auto-scroll", true));
        lyricArea.addView(lyrics, new LayoutParams(-1, 0, 1));
        LayoutParams lyricParams = new LayoutParams(0, -1, .64f); lyricParams.rightMargin = dp(12);
        body.addView(lyricArea, lyricParams);
        body.addView(artArea, new LayoutParams(0, -1, .36f));
        addView(body, new LayoutParams(-1, 0, 1));

        rhythm = new MusicRhythmView(context);
        rhythm.setNightDimmingEnabled(true);
        rhythm.setPadding(dp(24), dp(1), dp(24), dp(1));
        addView(rhythm, new LayoutParams(-1, dp(46)));
        addView(footer, new LayoutParams(-1, dp(32)));
        addView(controls, new LayoutParams(-1, dp(74)));

        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onStartTrackingTouch(SeekBar bar) {
                tracking = true; seekCancelled = false; dragTrack = trackKey(state);
            }
            @Override public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                if (fromUser && state != null && state.durationMs > 0 && state.canSeek) {
                    dragPosition = Math.min(state.durationMs, (long) (state.durationMs * (progress / (double) SEEK_STEPS)));
                    setClockText(elapsed, formatTime(dragPosition));
                }
            }
            @Override public void onStopTrackingTouch(SeekBar bar) {
                boolean commit = tracking && !seekCancelled && visible && !released;
                tracking = false;
                if (!commit) { updateProgress(); return; }
                if (!dragTrack.equals(trackKey(state))) {
                    notice("歌曲已切换，请重新调整进度");
                } else if (state != null && state.canSeek && state.durationMs > 0) {
                    long target = Math.min(state.durationMs, (long) (state.durationMs * (bar.getProgress() / (double) SEEK_STEPS)));
                    if (!controller.seekTo(target)) notice("播放器暂不支持调整进度");
                }
                updateProgress();
            }
        });
        // A horizontal seek must never be mistaken for the host's page swipe.
        // Claim from DOWN, before a parent pager can intercept the first MOVE.
        seek.setOnTouchListener((view, event) -> {
            if (event.getActionMasked() == android.view.MotionEvent.ACTION_CANCEL) seekCancelled = true;
            if (view.getParent() != null) {
                int action = event.getActionMasked();
                if (action == android.view.MotionEvent.ACTION_DOWN && view.isEnabled())
                    view.getParent().requestDisallowInterceptTouchEvent(true);
                else if (action == android.view.MotionEvent.ACTION_UP || action == android.view.MotionEvent.ACTION_CANCEL)
                    view.getParent().requestDisallowInterceptTouchEvent(false);
            }
            return false;
        });
        applyNight(false);
        setState(controller.getState());
    }

    public void setState(final ExternalMusicController.State nextState) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post(() -> setState(nextState)); return;
        }
        if (released || nextState == null) return;
        boolean changedTrack = !trackKey(state).equals(trackKey(nextState));
        if (changedTrack) {
            cancelSeek(); lyrics.setLyrics("", ""); lastLyrics = ""; lastLyricsSource = "";
        }
        state = nextState;
        ambient.setState(nextState); coverAmbient.setState(nextState); cover.setState(nextState);
        rhythm.setState(nextState);
        lyrics.setAutomaticSource(KuwoLyricsClient.isSupportedPackage(state.packageName));
        source.setText(state.appName.isEmpty() ? "选择音乐 App" : state.appName);
        song.setText(state.title.isEmpty() ? state.packageName.isEmpty() ? "选择你的音乐" : "还没有正在播放的歌曲" : state.title);
        artist.setText(state.artist);
        artist.setVisibility(state.artist.isEmpty() ? GONE : VISIBLE);
        boolean needsConnection = state.packageName.isEmpty() || state.permissionRequired;
        connect.setVisibility(needsConnection ? VISIBLE : GONE);
        source.setVisibility(needsConnection ? GONE : VISIBLE);
        connect.setText(state.packageName.isEmpty() ? "选择音乐 App" : "连接音乐");
        cover.setContentDescription(state.appName.isEmpty() ? "选择音乐 App" : "专辑封面，打开" + state.appName);
        previous.setEnabled(state.canPrevious); toggle.setEnabled(!state.packageName.isEmpty()); next.setEnabled(state.canNext);
        toggle.kind = state.playingKnown && state.playing ? "pause" : "play";
        toggle.setContentDescription(state.playingKnown ? state.playing ? "暂停" : "播放" : "播放或暂停");
        toggle.invalidate();
        if (!lastLyrics.equals(state.lyrics) || !lastLyricsSource.equals(state.lyricsSource)) {
            lastLyrics = state.lyrics; lastLyricsSource = state.lyricsSource;
            lyrics.setLyrics(state.lyrics, state.lyricsSource);
        }
        updateProgress();
    }

    public void onVisible(boolean value) {
        visible = value;
        if (!value) cancelSeek();
        lyrics.onVisible(value);
        rhythm.onVisible(value);
        cover.onVisible(value); ambient.onVisible(value); coverAmbient.onVisible(value);
        main.removeCallbacks(progressTick);
        if (value && !released) main.post(progressTick);
    }

    public void applyNight(boolean value) {
        night = value;
        page = value ? 0xff10272d : 0xfff7faf5;
        card = value ? 0xff1b3338 : 0xffeef6ee;
        foreground = CockpitTheme.foreground(value);
        secondary = CockpitTheme.secondary(value);
        accent = CockpitTheme.accent(value);
        line = value ? 0x885a7f7a : 0x99bcd0c5;
        ambient.applyNight(value); coverAmbient.applyNight(value); cover.applyNight(value);
        coverAmbient.setAlpha(value ? 184 : 255);
        setBackground(ambient);
        for (int i = 0; i < header.getChildCount(); i++) if (header.getChildAt(i) instanceof TextView)
            ((TextView) header.getChildAt(i)).setTextColor(foreground);
        source.setTextColor(secondary); song.setTextColor(foreground); artist.setTextColor(secondary);
        elapsed.setTextColor(secondary); duration.setTextColor(secondary);
        connect.setTextColor(accent); connect.setBackground(buttonBackground());
        lyricArea.setBackgroundColor(Color.TRANSPARENT);
        artArea.setBackground(coverAmbient);
        controls.setBackground(controlSurface());
        lyrics.applyNight(value); cover.invalidate();
        rhythm.applyNight(value);
        for (Glyph control : new Glyph[]{back, settings, previous, toggle, next}) control.invalidate();
        if (Build.VERSION.SDK_INT >= 21) {
            seek.setProgressTintList(ColorStateList.valueOf(accent));
            seek.setProgressBackgroundTintList(ColorStateList.valueOf(line));
            seek.setThumbTintList(ColorStateList.valueOf(accent));
        } else {
            if (seek.getProgressDrawable() instanceof LayerDrawable) {
                LayerDrawable layers = (LayerDrawable) seek.getProgressDrawable().mutate();
                if (layers.findDrawableByLayerId(android.R.id.background) != null)
                    layers.findDrawableByLayerId(android.R.id.background).setColorFilter(line, PorterDuff.Mode.SRC_IN);
                if (layers.findDrawableByLayerId(android.R.id.progress) != null)
                    layers.findDrawableByLayerId(android.R.id.progress).setColorFilter(accent, PorterDuff.Mode.SRC_IN);
            }
            if (seek.getThumb() != null) seek.getThumb().mutate().setColorFilter(accent, PorterDuff.Mode.SRC_IN);
        }
        paintDialog();
    }

    public void setRhythmFrame(MusicRhythmController.Frame frame) {
        rhythm.setFrame(frame); cover.setFrame(frame); ambient.setFrame(frame); coverAmbient.setFrame(frame);
    }
    private void cancelSeek() {
        seekCancelled = true; tracking = false;
        if (seek.getParent() != null) seek.getParent().requestDisallowInterceptTouchEvent(false);
    }

    private void connectPlayer() {
        if (state == null || state.packageName.isEmpty()) { if (host != null) host.onChoosePlayer(); return; }
        if (state.permissionRequired) {
            try { getContext().startActivity(controller.getNotificationAccessIntent().addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); }
            catch (RuntimeException unavailable) { notice("请在系统设置中开启音乐通知访问"); }
        } else openPlayer();
    }

    private void updateProgress() {
        if (state == null || released) return;
        long now = SystemClock.elapsedRealtime();
        long position = PlaybackTimeline.positionAt(state.positionMs, state.durationMs,
                state.positionUpdatedAtElapsedMs, state.playbackSpeed, state.positionKnown, now);
        boolean known = position >= 0;
        if (!tracking) {
            setClockText(elapsed, known ? formatTime(position) : "--:--");
            setClockText(duration, state.durationMs >= 0 ? formatTime(state.durationMs) : "--:--");
            seek.setEnabled(known && state.durationMs > 0 && state.canSeek);
            seek.setProgress(known && state.durationMs > 0 ? (int) Math.min(SEEK_STEPS,
                    Math.max(0, position / (double) state.durationMs * SEEK_STEPS)) : 0);
        }
        lyrics.setPosition(position);
    }

    public void release() {
        released = true; visible = false;
        cancelSeek();
        main.removeCallbacksAndMessages(null);
        if (menu != null) menu.dismiss();
        menu = null; lyrics.release();
        rhythm.release();
        cover.release(); ambient.release(); coverAmbient.release();
    }

    public void showSettings() {
        ArrayList<String> labels = new ArrayList<String>();
        ArrayList<Runnable> actions = new ArrayList<Runnable>();
        add(labels, actions, "播放  ›", this::showPlaybackSettings);
        add(labels, actions, "歌词  ›", this::showLyricsSettings);
        add(labels, actions, "外观  ›", this::showAppearanceSettings);
        add(labels, actions, "音乐应用  ›", this::showMusicAppSettings);
        showMenu("播放设置", "", labels, actions, null);
    }

    private void showPlaybackSettings() {
        ArrayList<String> labels = new ArrayList<String>(); ArrayList<Runnable> actions = new ArrayList<Runnable>();
        add(labels, actions, "播放模式  ·  " + playbackMode(), () -> showModes());
        add(labels, actions, state != null && state.playingKnown && state.playing ? "暂停" : "播放", () -> {
            if (!controller.toggle()) connectPlayer();
        });
        add(labels, actions, "上一首", () -> { if (!controller.previous()) notice("播放器暂不支持上一首"); });
        add(labels, actions, "下一首", () -> { if (!controller.next()) notice("播放器暂不支持下一首"); });
        showMenu("播放", "", labels, actions, this::showSettings);
    }

    private void showLyricsSettings() {
        ArrayList<String> labels = new ArrayList<String>(); ArrayList<Runnable> actions = new ArrayList<Runnable>();
        add(labels, actions, "字体颜色  ·  " + (LyricsColorPreferences.isTheme(getContext()) ? "跟随主题" : LyricsColorPreferences.getColor(getContext())), this::showLyricColors);
        add(labels, actions, "歌词字号  ·  " + lyricFontSize(), this::showFonts);
        if (state != null && KuwoLyricsClient.isSupportedPackage(state.packageName))
            add(labels, actions, "从酷我重新获取歌词", () -> controller.retryLyrics());
        add(labels, actions, checked(preferences.getBoolean("auto-scroll", true)) + "歌词自动滚动", () -> {
            boolean next = !preferences.getBoolean("auto-scroll", true);
            preferences.edit().putBoolean("auto-scroll", next).apply(); lyrics.setAutoScroll(next); showLyricsSettings();
        });
        add(labels, actions, "导入当前歌曲的 LRC 歌词", () -> { if (host != null) host.onChooseLyrics(); });
        add(labels, actions, "选择本地歌词文件夹", () -> { if (host != null) host.onChooseLyricsDirectory(); });
        add(labels, actions, "清除本地歌词设置", () -> { controller.clearLocalLyrics(); notice("已清除本地歌词设置"); showLyricsSettings(); });
        showMenu("歌词", "", labels, actions, this::showSettings);
    }

    private void showAppearanceSettings() {
        ArrayList<String> labels = new ArrayList<String>(); ArrayList<Runnable> actions = new ArrayList<Runnable>();
        add(labels, actions, "音乐律动", () -> { if (host != null) host.onOpenRhythmSettings(); });
        add(labels, actions, checked(preferences.getBoolean("show-cover", true)) + "显示专辑封面", () -> {
            boolean next = !preferences.getBoolean("show-cover", true);
            preferences.edit().putBoolean("show-cover", next).apply(); adaptHeight(getHeight()); showAppearanceSettings();
        });
        showMenu("外观", "", labels, actions, this::showSettings);
    }

    private void showMusicAppSettings() {
        ArrayList<String> labels = new ArrayList<String>(); ArrayList<Runnable> actions = new ArrayList<Runnable>();
        add(labels, actions, "打开音乐应用", this::openPlayer);
        add(labels, actions, "音乐 App 设置与音效", () -> { if (host != null) host.onOpenPlayerSettings(); });
        add(labels, actions, "选择音乐 App", () -> { if (host != null) host.onChoosePlayer(); });
        if (state != null && state.permissionRequired)
            add(labels, actions, "连接音乐通知", this::connectPlayer);
        showMenu("音乐应用", "", labels, actions, this::showSettings);
    }

    private void showModes() {
        if (state == null || (!state.canSetRepeatMode && !state.canSetShuffleMode)) {
            notice("播放模式请在音乐 App 中设置");
            if (host != null) host.onOpenPlayerSettings();
            return;
        }
        ArrayList<String> labels = new ArrayList<String>(); ArrayList<Runnable> actions = new ArrayList<Runnable>();
        if (state.canSetRepeatMode && (state.canSetShuffleMode || state.shuffleMode == 0)) {
            add(labels, actions, "顺序播放", () -> setMode(0, false));
            add(labels, actions, "循环播放", () -> setMode(2, false));
            add(labels, actions, "单曲循环", () -> setMode(1, false));
        }
        if (state.canSetShuffleMode) add(labels, actions, "随机播放", () -> setMode(-1, true));
        add(labels, actions, "在音乐 App 中设置", () -> { if (host != null) host.onOpenPlayerSettings(); });
        showMenu("播放模式", "当前：" + playbackMode(), labels, actions, this::showPlaybackSettings);
    }

    private void setMode(int repeat, boolean shuffle) {
        boolean sent = true;
        if (repeat >= 0) sent = controller.setRepeatMode(repeat);
        if (shuffle || (state != null && state.canSetShuffleMode)) sent = controller.setShuffleMode(shuffle ? 1 : 0) && sent;
        notice(sent ? "已发送播放模式设置" : "播放器未接受此模式，请在音乐 App 中设置");
    }

    private String playbackMode() {
        if (state == null) return "由音乐 App 控制";
        if (state.shuffleMode == 1) return "随机播放";
        if (state.shuffleMode == 2) return "分组随机";
        if (state.repeatMode == 1) return "单曲循环";
        if (state.repeatMode == 2) return "循环播放";
        if (state.repeatMode == 3) return "分组循环";
        if (state.repeatMode == 0 && state.shuffleMode == 0) return "顺序播放";
        return "由音乐 App 控制";
    }

    private void showFonts() {
        ArrayList<String> labels = new ArrayList<String>(); ArrayList<Runnable> actions = new ArrayList<Runnable>();
        for (final int size : new int[]{18, 22, 26, 30, 34}) {
            add(labels, actions, (lyricFontSize() == size ? "●  " : "○  ") + size,
                    () -> { preferences.edit().putInt("font-size", size).apply(); lyrics.setFontSizeSp(size); showFonts(); });
        }
        showMenu("歌词字号", "", labels, actions, this::showLyricsSettings);
    }

    private void showMenu(String title, String subtitle, ArrayList<String> labels, ArrayList<Runnable> actions, Runnable back) {
        if (released) return;
        if (menu != null) menu.dismiss();
        lyricColorPreview = null;
        LinearLayout content = new LinearLayout(getContext()); content.setOrientation(VERTICAL);
        content.setPadding(dp(22), dp(18), dp(22), dp(12));
        TextView titleView = text(title, 21); titleView.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        content.addView(titleView, new LayoutParams(-1, dp(35)));
        if (!subtitle.isEmpty()) {
            TextView sub = text(subtitle, 12); sub.setTextColor(secondary);
            content.addView(sub, new LayoutParams(-1, dp(29)));
        }
        for (int i = 0; i < labels.size(); i++) {
            final Runnable action = actions.get(i);
            TextView row = text(labels.get(i), 16); row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(8), 0, dp(8), 0); row.setBackground(buttonBackground());
            row.setOnClickListener(v -> {
                if (menu != null) menu.dismiss();
                main.post(() -> { if (!released) action.run(); });
            });
            content.addView(row, new LayoutParams(-1, dp(52)));
        }
        ScrollView scroller = new ScrollView(getContext()); scroller.setFillViewport(false);
        scroller.addView(content, new ScrollView.LayoutParams(-1, -2));
        menu = new AlertDialog.Builder(getContext()).setView(scroller)
                .setNegativeButton(back == null ? "完成" : "返回", (dialog, which) -> postMenu(back)).create();
        menu.setOnShowListener(dialog -> {
            if (menu == null || menu.getWindow() == null) return;
            menu.getWindow().setLayout(Math.min(dp(560), Math.round(getResources().getDisplayMetrics().widthPixels * .72f)),
                    Math.min(dp(620), Math.round(getResources().getDisplayMetrics().heightPixels * .86f)));
            paintDialog();
        });
        menu.show();
    }

    private void postMenu(Runnable action) { if (action != null) main.post(() -> { if (!released) action.run(); }); }

    private void showLyricColors() {
        if (released) return;
        if (menu != null) menu.dismiss();
        final String[] values = {"theme", "#595BB3", "#356AE6", "#008A9B", "#0B8F70", "#C09213", "#D76B25", "#D34848", "#CF548A", "#FFFFFF", "#27364A"};
        final String[] names = {"跟随主题", "紫罗兰", "清蓝", "青色", "翠绿", "金色", "暖橙", "珊瑚红", "玫瑰", "白色", "深墨"};
        LinearLayout content = new LinearLayout(getContext()); content.setOrientation(VERTICAL); content.setPadding(dp(20), dp(16), dp(20), dp(10));
        TextView title = text("歌词字体颜色", 20); content.addView(title, new LayoutParams(-1, dp(34)));
        lyricColorPreview = text("歌词颜色预览", 21); lyricColorPreview.setTag("lyric-color-preview");
        lyricColorPreview.setGravity(Gravity.CENTER); content.addView(lyricColorPreview, new LayoutParams(-1, dp(55)));
        LinearLayout choices = new LinearLayout(getContext()); choices.setOrientation(VERTICAL);
        final ArrayList<TextView> buttons = new ArrayList<TextView>();
        for (int i = 0; i < values.length; i += 2) {
            LinearLayout row = new LinearLayout(getContext());
            for (int column = i; column < Math.min(values.length, i + 2); column++) {
                final int index = column;
                TextView choice = text(names[index], 15); choice.setGravity(Gravity.CENTER_VERTICAL); choice.setPadding(dp(9), 0, dp(7), 0);
                GradientDrawable swatch = new GradientDrawable(); swatch.setShape(GradientDrawable.OVAL);
                swatch.setColor(index == 0 ? accent : (int)(0xFF000000L | Long.parseLong(values[index].substring(1), 16)));
                swatch.setStroke(dp(1), 0x708B98AA); swatch.setBounds(0, 0, dp(17), dp(17));
                choice.setCompoundDrawables(swatch, null, null, null); choice.setCompoundDrawablePadding(dp(8));
                choice.setBackground(buttonBackground()); buttons.add(choice);
                choice.setOnClickListener(view -> {
                    lyrics.setLyricColor(values[index]); updateColorPreview();
                    String selected = LyricsColorPreferences.getColor(getContext());
                    for (int j = 0; j < buttons.size(); j++) buttons.get(j).setText((values[j].equals(selected) ? "✓  " : "") + names[j]);
                });
                row.addView(choice, new LayoutParams(0, dp(46), 1));
            }
            if (i + 1 == values.length) row.addView(new View(getContext()), new LayoutParams(0, dp(46), 1));
            choices.addView(row, new LayoutParams(-1, -2));
        }
        String selected = LyricsColorPreferences.getColor(getContext());
        for (int j = 0; j < buttons.size(); j++) buttons.get(j).setText((values[j].equals(selected) ? "✓  " : "") + names[j]);
        ScrollView scroller = new ScrollView(getContext()); scroller.addView(choices); content.addView(scroller, new LayoutParams(-1, 0, 1));
        TextView custom = text("自定义颜色  ›", 15); custom.setGravity(Gravity.CENTER_VERTICAL); custom.setPadding(dp(9), 0, 0, 0);
        custom.setOnClickListener(view -> postMenu(this::showCustomLyricColor)); content.addView(custom, new LayoutParams(-1, dp(44)));
        menu = new AlertDialog.Builder(getContext()).setView(content).setNegativeButton("返回", (dialog, which) -> postMenu(this::showLyricsSettings)).create();
        menu.setOnShowListener(dialog -> {
            if (menu == null || menu.getWindow() == null) return;
            menu.getWindow().setLayout(Math.min(dp(520), Math.round(getResources().getDisplayMetrics().widthPixels * .78f)),
                    Math.min(dp(510), Math.round(getResources().getDisplayMetrics().heightPixels * .86f)));
            paintDialog();
        });
        menu.show();
    }

    private void showCustomLyricColor() {
        if (released) return;
        if (menu != null) menu.dismiss();
        LinearLayout content = new LinearLayout(getContext()); content.setOrientation(VERTICAL); content.setPadding(dp(22), dp(18), dp(22), dp(12));
        content.addView(text("自定义歌词颜色", 20), new LayoutParams(-1, dp(36)));
        lyricColorPreview = text("歌词颜色预览", 21); lyricColorPreview.setTag("lyric-color-preview"); lyricColorPreview.setGravity(Gravity.CENTER);
        content.addView(lyricColorPreview, new LayoutParams(-1, dp(55)));
        EditText color = new EditText(getContext()); color.setSingleLine(true); color.setHint("#RRGGBB");
        color.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        String current = LyricsColorPreferences.getColor(getContext());
        color.setText("theme".equals(current) ? String.format(Locale.US, "#%06X", LyricsColorPreferences.activeColor(getContext(), night) & 0xFFFFFF) : current);
        content.addView(color, new LayoutParams(-1, dp(48)));
        color.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence value, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence value, int start, int before, int count) {
                String supplied = value.toString().trim();
                if (supplied.matches("#?[0-9A-Fa-f]{6}")) { lyrics.setLyricColor(supplied); updateColorPreview(); }
            }
            @Override public void afterTextChanged(Editable value) { }
        });
        menu = new AlertDialog.Builder(getContext()).setView(content).setPositiveButton("应用", null)
                .setNegativeButton("返回", (dialog, which) -> postMenu(this::showLyricColors)).create();
        menu.setOnShowListener(dialog -> {
            if (menu == null || menu.getWindow() == null) return;
            menu.getWindow().setLayout(Math.min(dp(470), Math.round(getResources().getDisplayMetrics().widthPixels * .78f)), -2);
            menu.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
                if (!LyricsColorPreferences.setColor(getContext(), color.getText().toString())) { color.setError("请输入六位颜色值"); return; }
                menu.dismiss(); postMenu(this::showLyricColors);
            });
            paintDialog();
        });
        menu.show();
    }

    private void updateColorPreview() {
        if (lyricColorPreview == null) return;
        lyricColorPreview.setTextColor(LyricsColorPreferences.activeColor(getContext(), night));
        lyricColorPreview.setBackground(CockpitTheme.card(getContext(), night, 12));
    }

    private void paintDialog() {
        if (menu == null || menu.getWindow() == null) return;
        menu.getWindow().setBackgroundDrawable(CockpitTheme.dialog(getContext(), night, 24));
        colorTexts(menu.getWindow().getDecorView());
        if (menu.getButton(AlertDialog.BUTTON_NEGATIVE) != null) menu.getButton(AlertDialog.BUTTON_NEGATIVE).setTextColor(accent);
        if (menu.getButton(AlertDialog.BUTTON_POSITIVE) != null) menu.getButton(AlertDialog.BUTTON_POSITIVE).setTextColor(accent);
        updateColorPreview();
    }
    private void colorTexts(View view) {
        if (view instanceof TextView && !"lyric-color-preview".equals(view.getTag())) ((TextView) view).setTextColor(foreground);
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) colorTexts(group.getChildAt(i));
        }
    }

    private void openPlayer() {
        if (state == null || state.packageName.isEmpty()) { if (host != null) host.onChoosePlayer(); return; }
        try {
            Intent launch = getContext().getPackageManager().getLaunchIntentForPackage(state.packageName);
            if (launch != null) getContext().startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            else notice("音乐 App 暂时不可用");
        } catch (RuntimeException e) { notice("音乐 App 暂时不可用"); }
    }
    private static void add(ArrayList<String> names, ArrayList<Runnable> actions, String name, Runnable action) {
        names.add(name); actions.add(action);
    }
    private static String checked(boolean value) { return value ? "✓  " : "○  "; }
    private static String trackKey(ExternalMusicController.State value) {
        return value == null ? "" : value.packageName + "\n" + value.title + "\n" + value.artist + "\n" + value.album + "\n" + value.mediaId;
    }
    @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        adaptHeight(h);
    }
    private void adaptHeight(int pixels) {
        if (song == null) return;
        float height = pixels / getResources().getDisplayMetrics().density;
        boolean compact = pixels > 0 && height < 290;
        boolean vehicle = DesktopFullscreen.hasVehicleBar() && !compact;
        song.setTextSize(vehicle ? 30 : compact ? 19 : 22);
        LayoutParams title = (LayoutParams) song.getLayoutParams(); title.height = dp(vehicle ? 43 : compact ? 21 : 24); song.setLayoutParams(title);
        artist.setTextSize(vehicle ? 17 : compact ? 10 : 12);
        LayoutParams artistParams = (LayoutParams) artist.getLayoutParams(); artistParams.height = dp(vehicle ? 25 : compact ? 13 : 16); artist.setLayoutParams(artistParams);
        LayoutParams headerParams = (LayoutParams) header.getLayoutParams(); headerParams.height = dp(vehicle ? 71 : compact ? 36 : 42); header.setLayoutParams(headerParams);
        footer.requestLayout();
        LayoutParams controlParams = (LayoutParams) controls.getLayoutParams(); controlParams.height = dp(vehicle ? 84 : compact ? 55 : 72); controls.setLayoutParams(controlParams);
        LayoutParams progress = (LayoutParams) footer.getLayoutParams(); progress.height = dp(compact ? 28 : 32); footer.setLayoutParams(progress);
        LayoutParams rhythmParams = (LayoutParams) rhythm.getLayoutParams();
        rhythmParams.height = dp(vehicle ? 52 : compact ? 31 : 46);
        rhythm.setLayoutParams(rhythmParams);
        boolean show = preferences.getBoolean("show-cover", true);
        cover.setVisibility(show ? VISIBLE : GONE);
        artArea.setVisibility(show ? VISIBLE : GONE);
    }

    @Override protected void onDetachedFromWindow() {
        main.removeCallbacks(progressTick); cancelSeek(); lyrics.onVisible(false); rhythm.onVisible(false);
        cover.onVisible(false); ambient.onVisible(false); coverAmbient.onVisible(false);
        super.onDetachedFromWindow();
    }
    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (visible && !released) {
            lyrics.onVisible(true); rhythm.onVisible(true); cover.onVisible(true);
            ambient.onVisible(true); coverAmbient.onVisible(true);
            main.removeCallbacks(progressTick); main.post(progressTick);
        }
    }
    private void notice(String message) { Toast.makeText(getContext(), message, Toast.LENGTH_SHORT).show(); }
    private int lyricFontSize() {
        return preferences.getInt("font-size", DesktopFullscreen.hasVehicleBar() ? 30 : 22);
    }
    private TextView text(String value, float size) {
        TextView view = new TextView(getContext()); view.setText(value); view.setTextSize(size);
        view.setGravity(Gravity.CENTER_VERTICAL); view.setIncludeFontPadding(false); return view;
    }
    private GradientDrawable rounded(int color, float radius) {
        GradientDrawable result = new GradientDrawable(); result.setColor(color); result.setCornerRadius(dp(radius)); return result;
    }
    private Drawable controlSurface() {
        GradientDrawable surface = new GradientDrawable(GradientDrawable.Orientation.TL_BR, night
                ? new int[]{0xc11b3338, 0xbb172b34} : new int[]{0xdffbfefa, 0xcfe7f2eb});
        surface.setCornerRadius(dp(20));
        surface.setStroke(Math.max(1, dp(.7f)), night ? 0x44567874 : 0xb6cbded2);
        return surface;
    }
    private StateListDrawable buttonBackground() {
        StateListDrawable result = new StateListDrawable();
        result.addState(new int[]{android.R.attr.state_pressed}, rounded(night ? 0x9e42635e : 0x94cee6d7, 9));
        result.addState(new int[]{}, new ColorDrawable(Color.TRANSPARENT)); return result;
    }
    private static String formatTime(long value) {
        if (value < 0) return "--:--";
        long seconds = value / 1000;
        return seconds >= 3600 ? String.format(Locale.ROOT, "%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60)
                : String.format(Locale.ROOT, "%02d:%02d", seconds / 60, seconds % 60);
    }
    private int dp(float value) { return Math.round(value * getResources().getDisplayMetrics().density); }
    private static void setClockText(TextView view, String value) {
        if (!TextUtils.equals(view.getText(), value)) view.setText(value);
    }

    /** Equal side reservations keep metadata centered in the whole page, even when
     * the source/connection action changes. Narrow headers shrink that label first.
     */
    private final class PlayerHeader extends LinearLayout {
        private int wing;
        PlayerHeader(Context context) { super(context); }
        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            int width = MeasureSpec.getMode(widthSpec) == MeasureSpec.UNSPECIFIED
                    ? dp(480) : MeasureSpec.getSize(widthSpec);
            int height = MeasureSpec.getMode(heightSpec) == MeasureSpec.UNSPECIFIED
                    ? dp(42) : MeasureSpec.getSize(heightSpec);
            setMeasuredDimension(width, height);
            int inner = Math.max(0, width - getPaddingLeft() - getPaddingRight());
            int innerHeight = Math.max(0, height - getPaddingTop() - getPaddingBottom());
            int limit = Math.min(inner / 2, Math.round(inner * .30f));
            int backWidth = Math.min(dp(48), limit), menuWidth = Math.min(dp(42), limit);
            int sourceWanted = source.getVisibility() == GONE ? 0 : dp(86);
            int connectWanted = connect.getVisibility() == GONE ? 0 : dp(96);
            int wanted = sourceWanted + connectWanted;
            wing = Math.min(limit, Math.max(backWidth, menuWidth + wanted));
            int labelsWidth = Math.max(0, wing - menuWidth);
            int sourceWidth = wanted == 0 ? 0 : labelsWidth * sourceWanted / wanted;
            int connectWidth = wanted == 0 ? 0 : labelsWidth - sourceWidth;
            measureHeaderChild(back, backWidth, Math.min(dp(48), innerHeight));
            measureHeaderChild(settings, menuWidth, Math.min(dp(36), innerHeight));
            measureHeaderChild(source, sourceWidth, innerHeight);
            measureHeaderChild(connect, connectWidth, innerHeight);
            measureHeaderChild(metadata, Math.max(0, inner - 2 * wing), innerHeight);
        }
        private void measureHeaderChild(View child, int width, int height) {
            child.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY));
        }
        @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
            int right = r - l - getPaddingRight();
            placeHeaderChild(back, getPaddingLeft());
            placeHeaderChild(metadata, getPaddingLeft() + wing);
            placeHeaderChild(settings, right - settings.getMeasuredWidth());
            int actionsLeft = right - settings.getMeasuredWidth()
                    - source.getMeasuredWidth() - connect.getMeasuredWidth();
            placeHeaderChild(source, actionsLeft);
            placeHeaderChild(connect, actionsLeft + source.getMeasuredWidth());
        }
        private void placeHeaderChild(View child, int left) {
            int top = getPaddingTop() + (getHeight() - getPaddingTop()
                    - getPaddingBottom() - child.getMeasuredHeight()) / 2;
            child.layout(left, top, left + child.getMeasuredWidth(), top + child.getMeasuredHeight());
        }
    }

    /** Reserve both clocks for the longest actual format, including hours, at the current
     * font scale. Keep the native seek target usable, shrinking the two labels together only
     * when the available width/height cannot contain their requested text size.
     */
    private final class TimeRow extends LinearLayout {
        private final Paint measurementPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        TimeRow(Context context) { super(context); }
        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            if (elapsed == null || duration == null || MeasureSpec.getMode(widthSpec) == MeasureSpec.UNSPECIFIED) {
                super.onMeasure(widthSpec, heightSpec); return;
            }
            float desiredSize = timeTextSizeSp * getResources().getDisplayMetrics().scaledDensity;
            Paint paint = measurementPaint;
            paint.set(elapsed.getPaint());
            paint.setTextSize(desiredSize);
            float textWidth = Math.max(clockWidth(paint, elapsed.getText()), clockWidth(paint, duration.getText()));
            int available = Math.max(0, MeasureSpec.getSize(widthSpec) - getPaddingLeft() - getPaddingRight());
            int seekWidth = Math.min(dp(64), available / 3);
            float labelBudget = Math.max(0, (available - seekWidth) * .5f - dp(2));
            float scale = textWidth > 0 ? Math.min(1f, labelBudget / textWidth) : 1f;
            if (MeasureSpec.getMode(heightSpec) != MeasureSpec.UNSPECIFIED) {
                Paint.FontMetrics metrics = paint.getFontMetrics();
                int height = Math.max(0, MeasureSpec.getSize(heightSpec) - getPaddingTop() - getPaddingBottom());
                float textHeight = metrics.descent - metrics.ascent;
                if (textHeight > 0) scale = Math.min(scale, height / textHeight);
            }
            float size = desiredSize * Math.max(0, scale);
            elapsed.setTextSize(TypedValue.COMPLEX_UNIT_PX, size);
            duration.setTextSize(TypedValue.COMPLEX_UNIT_PX, size);
            int labelWidth = Math.min(available / 2, (int) Math.ceil(textWidth * Math.max(0, scale)) + dp(2));
            ((LayoutParams) elapsed.getLayoutParams()).width = labelWidth;
            ((LayoutParams) duration.getLayoutParams()).width = labelWidth;
            super.onMeasure(widthSpec, heightSpec);
        }
        private float clockWidth(Paint paint, CharSequence value) {
            String text = value.toString();
            float widestDigit = 0;
            for (int i = 0; i < 10; i++) widestDigit = Math.max(widestDigit, paint.measureText(String.valueOf(i)));
            float width = 0;
            for (int i = 0; i < text.length(); i++) {
                char c = text.charAt(i);
                width += c == '-' || (c >= '0' && c <= '9') ? widestDigit : paint.measureText(text, i, i + 1);
            }
            return (float) Math.ceil(width);
        }
    }
    private final class TimeLabel extends TextView {
        TimeLabel(Context context) {
            super(context); setText("--:--"); setTextSize(timeTextSizeSp);
            setSingleLine(true); setMaxLines(1); setHorizontallyScrolling(false); setIncludeFontPadding(false);
        }
        @Override protected void onTextChanged(CharSequence text, int start, int before, int count) {
            super.onTextChanged(text, start, before, count);
            // A minute-to-hour boundary must remeasure even after the row assigned an exact width.
            if (before != count && getParent() instanceof TimeRow) ((TimeRow) getParent()).requestLayout();
        }
    }

    /** Keep native SeekBar touch/accessibility handling while drawing a restrained two-pixel track. */
    private final class ThinSeekBar extends SeekBar {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        ThinSeekBar(Context context) {
            super(context);
            GradientDrawable thumb = new GradientDrawable(); thumb.setShape(GradientDrawable.OVAL);
            thumb.setColor(Color.TRANSPARENT); thumb.setSize(dp(10), dp(10)); setThumb(thumb);
            setThumbOffset(dp(5));
        }
        @Override protected synchronized void onDraw(Canvas canvas) {
            float x1 = getPaddingLeft(), x2 = getWidth() - getPaddingRight(), y = getHeight() * .5f;
            if (x2 <= x1) return;
            paint.setStrokeCap(Paint.Cap.ROUND); paint.setStrokeWidth(dp(2));
            paint.setColor(line); paint.setStyle(Paint.Style.STROKE); canvas.drawLine(x1, y, x2, y, paint);
            float x = x1 + (x2 - x1) * getProgress() / (float) Math.max(1, getMax());
            paint.setColor(accent); canvas.drawLine(x1, y, x, y, paint);
            if (isEnabled()) { paint.setStyle(Paint.Style.FILL); canvas.drawCircle(x, y, dp(isPressed() ? 5 : 3.5f), paint); }
        }
    }

    private final class Glyph extends View {
        final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG); String kind;
        Drawable icon; String iconKind = "";
        Glyph(Context context, String kind) { super(context); this.kind = kind; setClickable(true); setFocusable(true); }
        @Override protected void drawableStateChanged() { super.drawableStateChanged(); invalidate(); }
        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            int saved = canvas.save(); canvas.translate(getWidth() * .5f, getHeight() * .5f);
            float scale = Math.min(getWidth(), getHeight()) / 64f; canvas.scale(scale, scale);
            boolean primary = "play".equals(kind) || "pause".equals(kind);
            paint.setStyle(Paint.Style.FILL);
            if (primary || isPressed()) {
                paint.setColor(primary ? accent : line);
                paint.setAlpha(isEnabled() ? 255 : 65);
                canvas.drawCircle(0, 0, primary ? 25 : 20, paint);
            }
            if (icon == null || !kind.equals(iconKind)) { icon = new NavigationMenuIconDrawable(kind); iconKind = kind; }
            int size = primary ? 15 : "previous".equals(kind) || "next".equals(kind) ? 16 : "back".equals(kind) ? 14 : 11;
            icon.setBounds(-size, -size, size, size);
            icon.setColorFilter(primary ? night ? 0xff142a2c : Color.WHITE : foreground, PorterDuff.Mode.SRC_IN);
            icon.setAlpha(isEnabled() ? 255 : 60); icon.draw(canvas);
            canvas.restoreToCount(saved);
        }
    }
}
