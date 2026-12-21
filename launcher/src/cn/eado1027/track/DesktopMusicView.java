package cn.eado1027.track;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextPaint;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;
import java.util.ArrayList;
import java.util.Locale;

/** Resizable desktop music card. All progress and lyrics have a real player source.
 * Owns only presentation; its controller is shared with the full playback page.
 */
public final class DesktopMusicView extends ViewGroup {
    public interface Host {
        void onOpenPlayer();
        void onOpenApp();
        void onConnectMusic();
    }
    private static final int STEPS = 10000;
    private final ExternalMusicController controller;
    private final Host host;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final RotatingMusicCoverView cover;
    private final TextView title, artist, elapsed, duration;
    private final Control previous, toggle, next;
    private final SeekBar seek;
    private final LyricStrip lyrics;
    private final SharedPreferences lyricPreferences;
    private final SharedPreferences.OnSharedPreferenceChangeListener lyricPreferenceListener =
            new SharedPreferences.OnSharedPreferenceChangeListener() {
                @Override public void onSharedPreferenceChanged(SharedPreferences preferences, String key) {
                    if (LyricsColorPreferences.KEY_COLOR.equals(key)) refreshLyricColor();
                }
            };
    private final Rect coverBox = new Rect(), titleBox = new Rect(), artistBox = new Rect();
    private final Rect previousBox = new Rect(), toggleBox = new Rect(), nextBox = new Rect();
    private final Rect elapsedBox = new Rect(), seekBox = new Rect(), durationBox = new Rect(), lyricBox = new Rect();
    private final Paint lyricDivider = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint measureLabel = new TextPaint();
    private ExternalMusicController.State state;
    private boolean night, wantedVisible, attached, released, tracking, dragCancelled;
    private String currentTrack = "", dragTrack = "", lastLyrics = "", lastLyricSource = "";
    private long dragDuration;
    private int foreground, muted, accent, line, controlSurface, primaryIconColor;
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (released || !attached || !wantedVisible) return;
            updateProgress();
            main.postDelayed(this, 100);
        }
    };

    public DesktopMusicView(Context context, ExternalMusicController controller, Host host) {
        super(context);
        this.controller = controller; this.host = host;
        lyricPreferences = LyricsColorPreferences.prefs(context);
        setClipChildren(true); setWillNotDraw(false);
        if (Build.VERSION.SDK_INT >= 21) setClipToOutline(true);
        setClickable(true); setOnClickListener(v -> openPlayer());
        cover = new RotatingMusicCoverView(context); cover.setOnClickListener(v -> { if (host != null) host.onOpenApp(); });
        title = label("音乐", 17); title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        title.setOnClickListener(v -> openPlayer());
        artist = label("", 11); artist.setOnClickListener(v -> openPlayer());
        previous = new Control(context, "previous"); previous.setContentDescription("上一首");
        toggle = new Control(context, "play"); toggle.setContentDescription("播放或暂停");
        next = new Control(context, "next"); next.setContentDescription("下一首");
        previous.setOnClickListener(v -> { if (!controller.previous()) notice("播放器暂未提供上一首控制"); });
        toggle.setOnClickListener(v -> { if (!controller.toggle()) connectOrOpen(); });
        next.setOnClickListener(v -> { if (!controller.next()) notice("播放器暂未提供下一首控制"); });
        elapsed = label("--:--", 10); duration = label("--:--", 10);
        elapsed.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        duration.setTypeface(elapsed.getTypeface());
        duration.setGravity(Gravity.RIGHT | Gravity.CENTER_VERTICAL);
        seek = new SeekBar(context); seek.setMax(STEPS); seek.setPadding(dp(5), 0, dp(5), 0); seek.setEnabled(false);
        seek.setContentDescription("歌曲播放进度");
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onStartTrackingTouch(SeekBar view) {
                tracking = true; dragCancelled = false;
                dragTrack = identity(state); dragDuration = state == null ? -1 : state.durationMs;
            }
            @Override public void onProgressChanged(SeekBar view, int progress, boolean fromUser) {
                if (fromUser && tracking && dragDuration > 0)
                    setText(elapsed, time((long)(dragDuration * (progress / (double)STEPS))));
            }
            @Override public void onStopTrackingTouch(SeekBar view) {
                boolean sameSong = dragTrack.equals(identity(state));
                tracking = false;
                if (!dragCancelled && !released && sameSong && state != null && state.canSeek && dragDuration > 0) {
                    long target = (long)(dragDuration * (view.getProgress() / (double)STEPS));
                    if (!controller.seekTo(target)) notice("播放器暂不支持调整进度");
                } else if (!dragCancelled && !sameSong) notice("歌曲已切换，请重新调整进度");
                updateProgress();
            }
        });
        seek.setOnTouchListener((view, event) -> {
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                dragCancelled = false;
                if (view.isEnabled() && view.getParent() != null)
                    view.getParent().requestDisallowInterceptTouchEvent(true);
            } else if (action == MotionEvent.ACTION_CANCEL || action == MotionEvent.ACTION_UP) {
                if (action == MotionEvent.ACTION_CANCEL) dragCancelled = true;
                if (view.getParent() != null) view.getParent().requestDisallowInterceptTouchEvent(false);
            }
            return false;
        });
        lyrics = new LyricStrip(context); lyrics.setOnClickListener(v -> connectOrOpen());
        for (View child : new View[]{cover, title, artist, previous, toggle, next, elapsed, seek, duration, lyrics})
            addView(child, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        applyNight(false);
        setState(controller.getState());
    }

    public void setState(final ExternalMusicController.State value) {
        if (Looper.myLooper() != Looper.getMainLooper()) { main.post(() -> setState(value)); return; }
        if (released || value == null) return;
        String key = identity(value);
        boolean changed = !currentTrack.equals(key);
        currentTrack = key; state = value;
        if (changed) { dragCancelled = true; tracking = false; }
        setText(title, value.title.isEmpty() ? "音乐" : value.title);
        setText(artist, value.artist.isEmpty() ? value.appName : value.artist);
        cover.setState(value);
        previous.setEnabled(value.canPrevious); next.setEnabled(value.canNext);
        toggle.setEnabled(!value.packageName.isEmpty());
        toggle.kind = value.playingKnown && value.playing ? "pause" : "play";
        toggle.setContentDescription(value.playingKnown ? value.playing ? "暂停" : "播放" : "播放或暂停");
        toggle.invalidate();
        cover.setContentDescription(value.appName.isEmpty() ? "选择音乐 App" : "专辑封面，打开" + value.appName);
        if (changed || !lastLyrics.equals(value.lyrics) || !lastLyricSource.equals(value.lyricsSource)) {
            lastLyrics = value.lyrics; lastLyricSource = value.lyricsSource;
            lyrics.setLyrics(value.lyrics, value.lyricsSource, changed);
        }
        updateProgress();
    }

    private int palette;
    void setPalette(int choice) { palette = choice; applyNight(night); }
    public void applyNight(boolean value) {
        night = value;
        boolean dark = value || palette != 0;
        cover.applyNight(dark);
        if (night) {
            int tint = palette==1 ? 0xe52e272c : palette==2 ? 0xe5143436 :
                    palette==3 ? 0xe52b2520 : 0xea112b3c;
            setBackground(new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                    new int[]{tint,0xee0e1e2e,0xef0a1723}));
        } else setBackgroundColor(palette == 1 ? 0xe42f2824 : palette == 2 ? 0xe21b4036 :
                palette == 3 ? 0xec211d18 : 0xcffaf8ef);
        foreground = night ? CockpitTheme.foreground(true) : dark ? 0xffeffff9 : 0xff00281f;
        muted = night ? CockpitTheme.secondary(true) : dark ? 0xffb4d8cb : 0xff344c42;
        accent = palette == 1 ? 0xffffbe89 : palette == 3 ? 0xffffcf65 : night ? CockpitTheme.accent(true) : dark ? 0xff78edc7 : 0xff007761;
        line = night ? 0xff354e63 : dark ? 0xff436158 : 0xffb9cdc2;
        controlSurface = Color.TRANSPARENT;
        primaryIconColor = dark ? 0xff003828 : Color.WHITE;
        lyricDivider.setColor(line);
        lyricDivider.setStrokeWidth(1);
        title.setTextColor(foreground); artist.setTextColor(muted);
        elapsed.setTextColor(muted); duration.setTextColor(muted);
        if (Build.VERSION.SDK_INT >= 21) {
            seek.setProgressTintList(ColorStateList.valueOf(accent));
            seek.setProgressBackgroundTintList(ColorStateList.valueOf(line));
            seek.setThumbTintList(ColorStateList.valueOf(accent));
        } else {
            if (seek.getProgressDrawable() != null) seek.getProgressDrawable().mutate()
                    .setColorFilter(accent, android.graphics.PorterDuff.Mode.SRC_IN);
            if (seek.getThumb() != null) seek.getThumb().mutate()
                    .setColorFilter(accent, android.graphics.PorterDuff.Mode.SRC_IN);
        }
        cover.invalidate(); previous.invalidate(); toggle.invalidate(); next.invalidate(); lyrics.invalidate();
    }

    public void onVisible(boolean value) {
        wantedVisible = value;
        cover.onVisible(value);
        cover.invalidate();
        if (value) lyrics.invalidate();
        if (!value) { dragCancelled = true; tracking = false; }
        main.removeCallbacks(tick);
        if (value && attached && !released) main.post(tick);
    }
    public void release() {
        released = true; wantedVisible = false; dragCancelled = true; tracking = false;
        lyricPreferences.unregisterOnSharedPreferenceChangeListener(lyricPreferenceListener);
        main.removeCallbacksAndMessages(null); cover.release(); lyrics.clear();
        state = null; lastLyrics = lastLyricSource = currentTrack = dragTrack = "";
    }
    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow(); attached = true;
        if (!released) lyricPreferences.registerOnSharedPreferenceChangeListener(lyricPreferenceListener);
        if (wantedVisible && !released) { main.removeCallbacks(tick); main.post(tick); }
    }
    @Override protected void onDetachedFromWindow() {
        lyricPreferences.unregisterOnSharedPreferenceChangeListener(lyricPreferenceListener);
        attached = false; dragCancelled = true; tracking = false; main.removeCallbacks(tick);
        super.onDetachedFromWindow();
    }

    private void refreshLyricColor() {
        if (Looper.myLooper() != Looper.getMainLooper()) { main.post(this::refreshLyricColor); return; }
        if (!released) lyrics.invalidate();
    }

    public void setRhythmFrame(MusicRhythmController.Frame frame) { cover.setFrame(frame); }

    private void updateProgress() {
        if (state == null || released) return;
        long position = PlaybackTimeline.positionAt(state.positionMs, state.durationMs,
                state.positionUpdatedAtElapsedMs, state.playbackSpeed, state.positionKnown, SystemClock.elapsedRealtime());
        if (!tracking) {
            setText(elapsed, time(position)); setText(duration, time(state.durationMs));
            seek.setEnabled(position >= 0 && state.durationMs > 0 && state.canSeek);
            seek.setProgress(position >= 0 && state.durationMs > 0
                    ? (int)Math.min(STEPS, Math.max(0, position / (double)state.durationMs * STEPS)) : 0);
        }
        lyrics.setPosition(position);
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        int w = resolveSize(dp(280), widthSpec), h = resolveSize(dp(210), heightSpec);
        setMeasuredDimension(w, h); geometry(w, h);
        measure(cover, coverBox); measure(title, titleBox); measure(artist, artistBox);
        measure(previous, previousBox); measure(toggle, toggleBox); measure(next, nextBox);
        measure(elapsed, elapsedBox); measure(seek, seekBox); measure(duration, durationBox); measure(lyrics, lyricBox);
    }
    private void geometry(int width, int height) {
        int pad = Math.max(1, Math.round(width * .034f));
        int art = Math.min(Math.round(height * .78f), Math.round(width * .18f));
        int x = art + pad * 2;
        int button = Math.min((width - pad) / 8, height * 31 / 50);
        int start = width - pad - button * 3;
        int baseline = height / 20;
        int titleH = height * 23 / 100, subH = height / 5;
        int labelW = Math.max(1, start - x - pad / 2);
        setBox(coverBox, pad, (height-art)/2, art, art);
        setBox(titleBox, x, baseline, labelW, titleH);
        setBox(artistBox, x, baseline + titleH, labelW, subH);
        setBox(lyricBox, x, baseline + titleH + subH, labelW, subH);
        fitLabel(title, 32, titleH, labelW, null);
        fitLabel(artist, 24, subH, labelW, null);
        setBox(previousBox, start, baseline, button, height * 63 / 100);
        setBox(toggleBox, start + button, baseline, button, height * 63 / 100);
        setBox(nextBox, start + button * 2, baseline, button, height * 63 / 100);
        int progress = height * 28 / 100;
        long maxTime = state == null ? 0 : Math.max(state.durationMs, state.positionMs);
        String sample = maxTime < 3_600_000L ? "88:88" : time(maxTime).replaceAll("[0-9]", "8");
        int timeW = (width - x - pad) * (maxTime < 3_600_000L ? 16 : 22) / 100;
        fitLabel(elapsed, 19, progress*2/3, timeW, sample);
        duration.setTextSize(TypedValue.COMPLEX_UNIT_PX,elapsed.getTextSize());
        setBox(elapsedBox, x, height-progress, timeW, progress);
        setBox(durationBox, width-pad-timeW, height-progress, timeW, progress);
        setBox(seekBox, x+timeW, height-progress, width-pad-x-2*timeW, progress);
    }

    private void fitLabel(TextView view, float sp, int height, int width, String sample) {
        float wanted = sp * getResources().getDisplayMetrics().scaledDensity;
        measureLabel.set(view.getPaint());
        measureLabel.setTextSize(wanted);
        float fit = height / Math.max(1f, measureLabel.descent() - measureLabel.ascent() + 2f);
        if (sample != null) fit = Math.min(fit, Math.max(0, width - 2) / measureLabel.measureText(sample));
        view.setTextSize(TypedValue.COMPLEX_UNIT_PX, Math.max(1, wanted * Math.min(fit, 1f)));
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        canvas.drawLine(getWidth()*.035f, 0, getWidth()*.965f, 0, lyricDivider);
    }
    @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
        place(cover, coverBox); place(title, titleBox); place(artist, artistBox);
        place(previous, previousBox); place(toggle, toggleBox); place(next, nextBox);
        place(elapsed, elapsedBox); place(seek, seekBox); place(duration, durationBox); place(lyrics, lyricBox);
    }
    private static void setBox(Rect box, int x, int y, int w, int h) { box.set(x, y, x + Math.max(0, w), y + Math.max(0, h)); }
    private static void measure(View view, Rect box) {
        view.measure(MeasureSpec.makeMeasureSpec(box.width(), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(box.height(), MeasureSpec.EXACTLY));
    }
    private static void place(View view, Rect box) { view.layout(box.left, box.top, box.right, box.bottom); }
    private TextView label(String value, int sp) {
        TextView text = new TextView(getContext()); text.setText(value); text.setTextSize(sp);
        text.setSingleLine(true); text.setEllipsize(TextUtils.TruncateAt.END); text.setIncludeFontPadding(false);
        text.setGravity(Gravity.CENTER_VERTICAL); return text;
    }
    private void openPlayer() { if (host != null && !released) host.onOpenPlayer(); }
    private void connectOrOpen() {
        if (host == null || released) return;
        if (state != null && state.permissionRequired) host.onConnectMusic(); else host.onOpenPlayer();
    }
    private void notice(String text) { Toast.makeText(getContext(), text, Toast.LENGTH_SHORT).show(); }
    private static void setText(TextView view, String value) { if (!value.contentEquals(view.getText())) view.setText(value); }
    private static String identity(ExternalMusicController.State value) {
        return value == null ? "" : value.packageName + '\n' + value.mediaId + '\n' + value.title + '\n' + value.artist + '\n' + value.album;
    }
    private static String time(long ms) {
        if (ms < 0) return "--:--";
        long seconds = ms / 1000;
        return seconds >= 3600 ? String.format(Locale.US, "%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60)
                : String.format(Locale.US, "%02d:%02d", seconds / 60, seconds % 60);
    }
    private float density() { return getResources().getDisplayMetrics().density; }
    private int dp(float n) { return Math.round(n * density()); }

    private final class Control extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Drawable normalIcon, pauseIcon;
        String kind;
        Control(Context context, String kind) {
            super(context); this.kind = kind;
            normalIcon = new NavigationMenuIconDrawable(kind);
            pauseIcon = new NavigationMenuIconDrawable("pause");
            setClickable(true); setFocusable(true);
        }
        @Override protected void drawableStateChanged() { super.drawableStateChanged(); invalidate(); }
        @Override protected void onDraw(Canvas canvas) {
            if (getWidth() <= 0 || getHeight() <= 0) return;
            int save = canvas.save(); canvas.translate(getWidth() / 2f, getHeight() / 2f);
            float scale = Math.min(getWidth(), getHeight()) / 44f; canvas.scale(scale, scale);
            boolean primary = kind.equals("play") || kind.equals("pause");
            paint.setColor(primary ? accent : controlSurface);
            if (!isEnabled()) paint.setAlpha(52);
            else if (isPressed()) paint.setAlpha(190);
            canvas.drawCircle(0, 0, primary ? 20 : 15, paint);
            Drawable icon = kind.equals("pause") ? pauseIcon : normalIcon;
            icon.setBounds(-11, -11, 11, 11);
            icon.setColorFilter(new PorterDuffColorFilter(primary ? primaryIconColor : foreground,
                    PorterDuff.Mode.SRC_IN));
            icon.setAlpha(isEnabled() ? 255 : 65);
            icon.draw(canvas);
            paint.setAlpha(255); canvas.restoreToCount(save);
        }
    }

    /** Draws at most two visible rows, driven only by the real song timeline. */
    private final class LyricStrip extends View {
        private final TextPaint paint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        private final Typeface regular = Typeface.create("sans-serif", Typeface.NORMAL);
        private final Typeface medium = Typeface.create("sans-serif-medium", Typeface.NORMAL);
        private long[] timestamps = new long[0];
        private String[] rows = new String[0];
        private float[] regularWidths = new float[0], mediumWidths = new float[0];
        private float measuredFont = -1;
        private boolean timed;
        private int current = -1, from = -1;
        private long transitionAt;
        private long marqueeElapsed, marqueeAt, fromMarqueeElapsed;
        private boolean framePosted, overflowing;
        private final Runnable animationFrame = new Runnable() {
            @Override public void run() {
                framePosted = false;
                if (!animationVisible()) { pauseMarquee(); return; }
                if (!isPlaying()) {
                    pauseMarquee();
                    if (transitionAt == 0) return;
                }
                invalidate();
            }
        };
        LyricStrip(Context context) { super(context); setClickable(true); setContentDescription("歌曲歌词，打开完整音乐播放器"); }
        void clear() {
            stopFrames();
            timestamps = new long[0]; rows = new String[0];
            regularWidths = mediumWidths = new float[0];
            current = from = -1; transitionAt = 0;
            marqueeElapsed = marqueeAt = fromMarqueeElapsed = 0;
        }
        void setLyrics(String raw, String source, boolean newSong) {
            LrcParser.Result parsed = LrcParser.parse(raw);
            timed = parsed.timed;
            ArrayList<Long> times = new ArrayList<Long>(); ArrayList<String> text = new ArrayList<String>();
            if (timed) {
                for (LrcParser.Line row : parsed.lines) {
                    String value = bounded(row.text);
                    int last = times.size() - 1;
                    if (last >= 0 && times.get(last).longValue() == row.timeMs)
                        text.set(last, bounded(text.get(last) + " · " + value));
                    else { times.add(row.timeMs); text.add(value); }
                }
            } else if (!parsed.plainText.trim().isEmpty()) {
                for (String row : parsed.plainText.split("\\r?\\n|\\r")) if (!row.trim().isEmpty()) text.add(bounded(row.trim()));
            }
            timestamps = new long[times.size()]; for (int i = 0; i < times.size(); i++) timestamps[i] = times.get(i);
            rows = text.toArray(new String[text.size()]);
            regularWidths = new float[rows.length]; mediumWidths = new float[rows.length];
            stopFrames(); marqueeElapsed = marqueeAt = fromMarqueeElapsed = 0;
            current = from = -1; transitionAt = 0; invalidate();
        }
        void setPosition(long position) {
            int next = -1;
            if (!timed && rows.length > 0) next = 0;
            else if (position >= 0) {
                int low = 0, high = timestamps.length;
                while (low < high) { int mid = (low + high) >>> 1; if (timestamps[mid] <= position) low = mid + 1; else high = mid; }
                next = low - 1;
            }
            if (next != current) {
                pauseMarquee();
                fromMarqueeElapsed = marqueeElapsed;
                marqueeElapsed = marqueeAt = 0;
                from = current; current = next;
                transitionAt = wantedVisible && attached && from >= 0 && current == from + 1 ? SystemClock.elapsedRealtime() : 0;
                setContentDescription(current >= 0 && current < rows.length
                        ? (timed ? "当前歌词：" : "歌词文本：") + rows[current] : "歌词，等待播放进度");
                invalidate();
            } else if (overflowing && !framePosted && animationVisible() && isPlaying()) invalidate();
        }
        @Override protected void onDraw(Canvas canvas) {
            if (getWidth() <= 0 || getHeight() <= 0) return;
            float h = getHeight(), center = h / 2f;
            boolean followsTheme = LyricsColorPreferences.isTheme(getContext());
            int lyricActive = followsTheme ? accent : LyricsColorPreferences.activeColor(getContext(), night);
            int lyricInactive = followsTheme ? blend(muted, foreground, .30f)
                    : LyricsColorPreferences.inactiveColor(getContext(), night);
            boolean two = h >= dp(42);
            float lyricWidthDp = getWidth() / density();
            float lyricSize = lyricWidthDp >= 250 ? 24 : lyricWidthDp >= 170 ? 20 : lyricWidthDp >= 115 ? 18 : 16;
            float font = Math.min(lyricSize * getResources().getDisplayMetrics().scaledDensity, h * (two ? .36f : .68f));
            paint.setTextSize(Math.max(1, font)); paint.setTextAlign(Paint.Align.LEFT);
            if (measuredFont != paint.getTextSize()) {
                measuredFont = paint.getTextSize();
                java.util.Arrays.fill(regularWidths, 0); java.util.Arrays.fill(mediumWidths, 0);
            }
            if (rows.length == 0) { stopFrames(); return; }
            boolean animate = animationVisible() && isPlaying();
            long now = SystemClock.elapsedRealtime();
            if (animate) {
                if (marqueeAt > 0) marqueeElapsed += Math.max(0, now - marqueeAt);
                marqueeAt = now;
            } else pauseMarquee();
            overflowing = false;
            int focus = current < 0 ? 0 : current;
            if (!two) {
                if (transitionAt > 0 && from >= 0 && current >= 0) {
                    float t = Math.min(1, Math.max(0, (now - transitionAt) / 320f));
                    float eased = 1 - (1 - t) * (1 - t) * (1 - t);
                    drawLine(canvas, from, center - eased * h, lyricInactive, false, fromMarqueeElapsed);
                    drawLine(canvas, current, center + (1 - eased) * h, timed ? lyricActive : lyricInactive, true, marqueeElapsed);
                    if (t >= 1) transitionAt = 0;
                } else drawLine(canvas, focus, center, current >= 0 && timed ? lyricActive : lyricInactive, current >= 0, marqueeElapsed);
                scheduleFrame(animate);
                return;
            }
            float reveal = 1;
            if (transitionAt > 0) {
                float t = Math.min(1, Math.max(0, (now - transitionAt) / 320f));
                reveal = 1 - (1 - t) * (1 - t) * (1 - t);
                if (t >= 1) transitionAt = 0;
            }
            float shift = (1 - reveal) * dp(4);
            drawLine(canvas, focus, h * .25f + shift, current >= 0 && timed ? lyricActive : lyricInactive, current >= 0 && timed, marqueeElapsed);
            if (focus + 1 < rows.length) drawLine(canvas, focus + 1, h * .75f + shift, lyricInactive, false, marqueeElapsed);
            scheduleFrame(animate);
        }
        private void drawLine(Canvas canvas, int index, float y, int color, boolean active, long elapsed) {
            paint.setTypeface(active ? medium : regular);
            paint.setColor(color);
            float[] widths = active ? mediumWidths : regularWidths;
            float textWidth = widths[index];
            if (textWidth == 0) widths[index] = textWidth = paint.measureText(rows[index]);
            float overflow = Math.max(0, textWidth - Math.max(1, getWidth() - dp(4)));
            float offset = 0;
            if (overflow > 0) {
                overflowing = true;
                // Each real line starts at its beginning, then reveals its full end.
                // Only visible playing overflow schedules frames; fitting rows stay still.
                long travel = Math.max(1200L, Math.min(16000L,
                        Math.round(overflow / Math.max(1, density() * 28) * 1000)));
                long phase = elapsed % (900L + travel + 900L);
                if (phase > 900L) offset = overflow * Math.min(1f, (phase - 900L) / (float) travel);
            }
            int save = canvas.save();
            canvas.clipRect(0, 0, getWidth(), getHeight());
            canvas.drawText(rows[index], -offset, y - (paint.ascent() + paint.descent()) / 2, paint);
            canvas.restoreToCount(save);
        }
        private boolean animationVisible() {
            return wantedVisible && attached && !released && getWindowToken() != null
                    && getWidth() > 0 && getHeight() > 0 && isShown() && getWindowVisibility() == View.VISIBLE;
        }
        private boolean isPlaying() { return state != null && state.playingKnown && state.playing; }
        private void pauseMarquee() {
            if (marqueeAt > 0) marqueeElapsed += Math.max(0, SystemClock.elapsedRealtime() - marqueeAt);
            marqueeAt = 0;
        }
        private void scheduleFrame(boolean animate) {
            if (!overflowing) pauseMarquee();
            if (!animationVisible() || !(animate && overflowing || transitionAt > 0)) { stopFrames(); return; }
            if (!framePosted) { framePosted = true; postDelayed(animationFrame, 50L); }
        }
        private void stopFrames() {
            removeCallbacks(animationFrame); framePosted = false; pauseMarquee();
        }
        @Override protected void onWindowVisibilityChanged(int visibility) {
            super.onWindowVisibilityChanged(visibility);
            if (visibility != View.VISIBLE) stopFrames(); else invalidate();
        }
        @Override protected void onDetachedFromWindow() {
            stopFrames(); super.onDetachedFromWindow();
        }
        private String bounded(String value) { return value == null ? "" : value.length() > 512 ? value.substring(0, 511) + "…" : value; }
    }
    private static int blend(int a, int b, float amount) {
        return Color.rgb((int)(Color.red(a) + (Color.red(b) - Color.red(a)) * amount),
                (int)(Color.green(a) + (Color.green(b) - Color.green(a)) * amount),
                (int)(Color.blue(a) + (Color.blue(b) - Color.blue(a)) * amount));
    }
}
