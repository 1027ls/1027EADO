package cn.eado1027.track;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.text.TextPaint;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.View;
import android.widget.OverScroller;
import java.util.ArrayList;

/** Real lyrics, laid out once per size/track and drawn only inside the viewport. */
public final class LyricsView extends View {
    private final TextPaint text = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final Typeface regular = Typeface.create("sans-serif", Typeface.NORMAL);
    private final Typeface medium = Typeface.create("sans-serif-medium", Typeface.NORMAL);
    private final OverScroller scroller;
    private final GestureDetector gestures;
    private final SharedPreferences colorPreferences;
    private LrcParser.Result parsed = LrcParser.parse("");
    private String raw = "", source = "";
    private String[] rows = new String[0];
    private String[][] wrapped = new String[0][];
    private float[] tops = new float[]{0};
    private float scroll, fontSp = 22, lineHeight, edgeSpace;
    private int current = -1, lastCentered = -2;
    private long position = -1, manualUntil;
    private boolean autoScroll = true, dragging, automaticSource, visible = true, released, night, observingColors;
    private Runnable chooseLyrics;
    private int foreground, muted, distant, accent;
    private final SharedPreferences.OnSharedPreferenceChangeListener colorsChanged = (prefs, key) -> {
        if (LyricsColorPreferences.KEY_COLOR.equals(key) && !released) updateColors();
    };

    public LyricsView(Context context) {
        super(context);
        colorPreferences = LyricsColorPreferences.prefs(context);
        setFocusable(true); setClickable(true);
        scroller = new OverScroller(context);
        gestures = new GestureDetector(context, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent event) {
                scroller.forceFinished(true); manualUntil = SystemClock.elapsedRealtime() + 5000; lastCentered = -2; return true;
            }
            @Override public boolean onScroll(MotionEvent first, MotionEvent now, float dx, float dy) {
                if (Math.abs(dx) > Math.abs(dy) && !dragging) return false;
                dragging = true;
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                scroll = clamp(scroll + dy); manualUntil = SystemClock.elapsedRealtime() + 5000; lastCentered = -2;
                invalidate(); return true;
            }
            @Override public boolean onFling(MotionEvent first, MotionEvent now, float vx, float vy) {
                if (Math.abs(vx) > Math.abs(vy)) return false;
                scroller.fling(0, Math.round(scroll), 0, Math.round(-vy), 0, 0, 0, Math.round(maxScroll()));
                manualUntil = SystemClock.elapsedRealtime() + 5000; lastCentered = -2; postInvalidateOnAnimation(); return true;
            }
            @Override public boolean onSingleTapUp(MotionEvent event) {
                performClick();
                if (rows.length == 0 && chooseLyrics != null) chooseLyrics.run();
                return true;
            }
        });
        applyNight(false);
    }

    public void setAutomaticSource(boolean value) {
        if (automaticSource != value) { automaticSource = value; describe(); invalidate(); }
    }
    public void setChooseLyricsAction(Runnable action) { chooseLyrics = action; }
    public void setAutoScroll(boolean enabled) {
        autoScroll = enabled; manualUntil = 0; lastCentered = -2; setPosition(position);
    }
    public boolean isAutoScroll() { return autoScroll; }
    public float getFontSizeSp() { return fontSp; }
    public void setFontSizeSp(float size) {
        fontSp = Math.max(16, Math.min(36, size)); rebuildGeometry(); lastCentered = -2; setPosition(position);
    }
    public boolean isTimed() { return parsed.timed; }
    public String getSource() { return source; }

    public void setLyrics(String value, String lyricSource) {
        if (released) return;
        value = value == null ? "" : value; lyricSource = lyricSource == null ? "" : lyricSource;
        if (raw.equals(value) && source.equals(lyricSource)) return;
        raw = value; source = lyricSource; parsed = LrcParser.parse(raw);
        if (parsed.timed) {
            rows = new String[parsed.lines.size()];
            for (int i = 0; i < rows.length; i++) rows[i] = parsed.lines.get(i).text;
        } else rows = parsed.plainText.trim().isEmpty() ? new String[0] : parsed.plainText.split("\\r?\\n|\\r");
        current = -1; lastCentered = -2; scroll = 0; manualUntil = 0;
        scroller.forceFinished(true); rebuildGeometry(); setPosition(position); describe();
    }

    public void setPosition(long value) {
        if (released) return;
        position = value;
        int next = parsed.timed && value >= 0 ? parsed.currentIndex(value) : -1;
        if (next != current) { current = next; describe(); invalidate(); }
        if (visible && autoScroll && parsed.timed && current >= 0 && current < rows.length && !dragging
                && SystemClock.elapsedRealtime() >= manualUntil && lastCentered != current && getHeight() > 0) {
            float target = clamp((tops[current] + tops[current + 1]) * .5f - getHeight() * .5f);
            scroller.startScroll(0, Math.round(scroll), 0, Math.round(target - scroll), 420);
            lastCentered = current; postInvalidateOnAnimation();
        }
    }

    public void onVisible(boolean value) {
        visible = value;
        if (!value) {
            scroller.forceFinished(true); dragging = false;
            if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
        } else { lastCentered = -2; setPosition(position); }
    }

    private void describe() {
        setContentDescription(current >= 0 && current < rows.length ? rows[current]
                : rows.length == 0 ? automaticSource ? "暂无歌词，点击刷新" : "暂无歌词，点击导入" : "歌词");
    }
    public void applyNight(boolean value) {
        night = value;
        updateColors();
        // No opaque edge overlays: text blends with the parent's glass/gradient.
        setBackgroundColor(Color.TRANSPARENT); invalidate();
    }
    public void setLyricColor(String value) {
        if (released) return;
        LyricsColorPreferences.setColor(getContext(), value); updateColors();
    }
    private void updateColors() {
        foreground = LyricsColorPreferences.foregroundColor(getContext(), night);
        muted = LyricsColorPreferences.inactiveColor(getContext(), night);
        accent = LyricsColorPreferences.activeColor(getContext(), night);
        distant = LyricsColorPreferences.distantColor(getContext(), night);
        invalidate();
    }

    @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh); rebuildGeometry(); lastCentered = -2; setPosition(position);
    }
    private void rebuildGeometry() {
        text.setTextSize(sp(fontSp)); text.setTypeface(medium);
        Paint.FontMetrics metrics = text.getFontMetrics();
        lineHeight = (metrics.descent - metrics.ascent) * 1.18f;
        float gap = dp(12);
        edgeSpace = parsed.timed ? Math.max(dp(12), (getHeight() - lineHeight - gap) * .5f) : dp(18);
        tops = new float[rows.length + 1]; tops[0] = edgeSpace;
        wrapped = new String[rows.length][];
        float width = Math.max(dp(120), getWidth() - dp(20));
        for (int i = 0; i < rows.length; i++) {
            ArrayList<String> pieces = new ArrayList<String>();
            String row = rows[i]; int offset = 0;
            do {
                int count = row.isEmpty() ? 0 : text.breakText(row, offset, row.length(), true, width, null);
                int end = offset + count;
                if (end > offset && end < row.length() && Character.isHighSurrogate(row.charAt(end - 1))
                        && Character.isLowSurrogate(row.charAt(end))) count--;
                if (count == 0 && offset < row.length()) count = Character.charCount(row.codePointAt(offset));
                pieces.add(row.substring(offset, offset + count)); offset += count;
            } while (offset < row.length());
            wrapped[i] = pieces.toArray(new String[pieces.size()]);
            tops[i + 1] = tops[i] + lineHeight * wrapped[i].length + gap;
        }
        scroll = clamp(scroll); invalidate();
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (rows.length == 0) { drawEmpty(canvas); return; }
        text.setTextAlign(Paint.Align.CENTER);
        int start = rowAt(scroll - dp(30));
        long activeTime = current >= 0 && parsed.timed ? parsed.lines.get(current).timeMs : Long.MIN_VALUE;
        for (int i = start; i < rows.length && tops[i] - scroll < getHeight() + dp(30); i++) {
            boolean active = parsed.timed && current >= 0 && parsed.lines.get(i).timeMs == activeTime;
            int distance = current < 0 ? 1 : Math.abs(i - current);
            text.setColor(active ? accent : !parsed.timed ? foreground : distance <= 1 ? muted : distant);
            text.setTypeface(active ? medium : regular); text.setTextSize(sp(active ? fontSp : Math.max(16, fontSp - 1.5f)));
            Paint.FontMetrics metrics = text.getFontMetrics();
            float y = tops[i] - scroll + dp(6) + (lineHeight - metrics.descent + metrics.ascent) * .5f - metrics.ascent;
            for (String piece : wrapped[i]) {
                float middle = y + (metrics.ascent + metrics.descent) * .5f;
                float edge = Math.min(middle, getHeight() - middle);
                text.setAlpha(Math.round(255f * Math.max(0f, Math.min(1f, edge / dp(24)))));
                canvas.drawText(piece, getWidth() * .5f, y, text); y += lineHeight;
            }
        }
        text.setAlpha(255);
    }

    private void drawEmpty(Canvas canvas) {
        text.setTypeface(regular); text.setTextAlign(Paint.Align.CENTER); text.setTextSize(sp(15)); text.setColor(muted);
        boolean loading = automaticSource && source.contains("正在");
        float centerX = getWidth() * .5f, centerY = getHeight() * .5f;
        canvas.drawText(loading ? "歌词加载中" : "暂无歌词", centerX, centerY - dp(5), text);
    }

    private int rowAt(float y) {
        int low = 0, high = rows.length;
        while (low < high) { int middle = (low + high) >>> 1; if (tops[middle + 1] < y) low = middle + 1; else high = middle; }
        return low;
    }
    private float maxScroll() { return Math.max(0, tops[tops.length - 1] + edgeSpace - getHeight()); }
    private float clamp(float value) { return Math.max(0, Math.min(maxScroll(), value)); }
    @Override public boolean onTouchEvent(MotionEvent event) {
        if (released) return false;
        boolean handled = gestures.onTouchEvent(event);
        if (event.getActionMasked() == MotionEvent.ACTION_UP || event.getActionMasked() == MotionEvent.ACTION_CANCEL) {
            dragging = false;
            if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
        }
        return handled || super.onTouchEvent(event);
    }
    @Override public boolean performClick() { super.performClick(); return true; }
    @Override public void computeScroll() {
        if (visible && !released && scroller.computeScrollOffset()) { scroll = clamp(scroller.getCurrY()); postInvalidateOnAnimation(); }
    }
    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (!released && !observingColors) { colorPreferences.registerOnSharedPreferenceChangeListener(colorsChanged); observingColors = true; updateColors(); }
    }
    @Override protected void onDetachedFromWindow() {
        stopObservingColors(); onVisible(false); super.onDetachedFromWindow();
    }
    private void stopObservingColors() {
        if (observingColors) { colorPreferences.unregisterOnSharedPreferenceChangeListener(colorsChanged); observingColors = false; }
    }
    public void release() { released = true; stopObservingColors(); onVisible(false); chooseLyrics = null; }
    private float dp(float value) { return value * getResources().getDisplayMetrics().density; }
    private float sp(float value) { return value * getResources().getDisplayMetrics().scaledDensity; }
}
