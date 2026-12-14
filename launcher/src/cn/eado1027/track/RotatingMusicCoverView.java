package cn.eado1027.track;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.View;
import android.view.animation.LinearInterpolator;

/** Shared real album art, user-requested slow rotation, and captured-audio energy ring. */
public final class RotatingMusicCoverView extends View {
    private static final int BANDS = 24;
    private static final int RING_TICKS = 72;
    private static final long STALE_MS = 1500L;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Paint artworkPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint ringPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint haloPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path artworkClip = new Path();
    private final RectF artworkDestination = new RectF();
    private final boolean largeCover;
    private final float[] bands = new float[BANDS], cos = new float[RING_TICKS], sin = new float[RING_TICKS];
    private final int[] rainbow = new int[RING_TICKS];
    private final Drawable glyph = new NavigationMenuIconDrawable("music");
    private Bitmap artwork;
    private ValueAnimator rotation;
    private Shader halo;
    private String track = "";
    private boolean initialized, attached, wantedVisible, playing, released, night, hasSignal;
    private boolean nightDimmingEnabled;
    private long frameAt;
    private float frameLevel, angle, centerX, centerY, radius, artworkRadius;
    private int accent, background, quiet;

    public RotatingMusicCoverView(Context context) { this(context, false); }

    public RotatingMusicCoverView(Context context, boolean largeCover) {
        super(context);
        this.largeCover = largeCover;
        setClickable(true); setContentDescription("音乐封面");
        float[] hsv = {0f, .68f, .96f};
        for (int i = 0; i < RING_TICKS; i++) {
            double theta = -Math.PI / 2 + i * Math.PI * 2 / RING_TICKS;
            cos[i] = (float)Math.cos(theta); sin[i] = (float)Math.sin(theta);
            hsv[0] = i * 360f / RING_TICKS; rainbow[i] = android.graphics.Color.HSVToColor(hsv);
        }
        initialized = true; applyNight(false);
    }

    public void setState(final ExternalMusicController.State state) {
        if (Looper.myLooper() != main.getLooper()) { main.post(() -> setState(state)); return; }
        if (released) return;
        String key = state == null ? "" : state.packageName + '\n' + state.mediaId + '\n'
                + state.title + '\n' + state.artist + '\n' + state.album;
        boolean changed = !track.equals(key);
        if (changed) { stopRotation(); angle = 0f; clearFrame(); track = key; }
        Bitmap next = state == null ? null : state.artwork;
        if (artwork != next) { artwork = next; updateArtworkDestination(); }
        boolean nextPlaying = state != null && state.playingKnown && state.playing;
        if (!nextPlaying && playing) clearFrame();
        playing = nextPlaying;
        setContentDescription(state == null || state.title.isEmpty() ? "音乐封面，打开音乐 App"
                : "音乐封面，" + state.title + (state.artist.isEmpty() ? "" : "，" + state.artist));
        updateRotation(); invalidate();
    }

    /** Only the shared analyzer supplies audio frames; this View never captures audio. */
    public void setFrame(final MusicRhythmController.Frame frame) {
        if (Looper.myLooper() != main.getLooper()) { main.post(() -> setFrame(frame)); return; }
        if (released) return;
        long now = SystemClock.elapsedRealtime();
        if (!active() || !playing || frame == null || !frame.available || !frame.hasSignal
                || frame.timestampElapsedMillis <= 0 || frame.timestampElapsedMillis > now + 250L
                || now - frame.timestampElapsedMillis >= STALE_MS) { clearFrame(); invalidate(); return; }
        if (hasSignal && frame.timestampElapsedMillis < frameAt) return;
        float[] supplied = frame.copyBands();
        for (int i = 0; i < BANDS; i++)
            bands[i] = supplied != null && i < supplied.length ? MusicRhythmPolicy.visibleMagnitude(supplied[i]) : 0f;
        frameLevel = MusicRhythmPolicy.visibleMagnitude(frame.level);
        frameAt = frame.timestampElapsedMillis; hasSignal = true;
        main.removeCallbacks(expire);
        main.postDelayed(expire, Math.max(1L, STALE_MS + frameAt - now));
        invalidate();
    }

    public void applyNight(final boolean value) {
        if (Looper.myLooper() != main.getLooper()) { main.post(() -> applyNight(value)); return; }
        if (released) return;
        night = value; accent = CockpitTheme.accent(value);
        background = value ? 0xFF293342 : 0xFFE1E8F1;
        quiet = value ? 0x607C90AD : 0x60B3C0D2;
        rebuildHalo(); invalidate();
    }
    /** Dim only the full player's night glow/rim; artwork, measured lengths and home stay unchanged. */
    public void setNightDimmingEnabled(final boolean value) {
        if (Looper.myLooper() != main.getLooper()) { main.post(() -> setNightDimmingEnabled(value)); return; }
        if (released || nightDimmingEnabled == value) return;
        nightDimmingEnabled = value; invalidate();
    }
    public void onVisible(final boolean value) {
        if (Looper.myLooper() != main.getLooper()) { main.post(() -> onVisible(value)); return; }
        if (released) return;
        wantedVisible = value;
        if (!value) clearFrame();
        updateRotation(); invalidate();
    }
    public void release() {
        if (Looper.myLooper() != main.getLooper()) { main.post(this::release); return; }
        if (released) return;
        released = true; wantedVisible = playing = false; stopRotation(); clearFrame();
        main.removeCallbacksAndMessages(null); artwork = null; glyph.setCallback(null);
    }

    private boolean active() {
        return !released && wantedVisible && attached && getWindowVisibility() == VISIBLE && isShown();
    }
    private boolean hasArtwork() { return artwork != null && !artwork.isRecycled(); }
    private void updateRotation() {
        if (!active() || !playing || (!hasArtwork() && !largeCover)) { stopRotation(); return; }
        if (rotation != null) return;
        final float initialAngle = angle;
        ValueAnimator animator = ValueAnimator.ofFloat(0f, 360f);
        rotation = animator; animator.setDuration(24000L); animator.setRepeatCount(ValueAnimator.INFINITE);
        animator.setInterpolator(new LinearInterpolator());
        animator.addUpdateListener(value -> {
            if (rotation != animator) return;
            if (!active() || !playing || (!hasArtwork() && !largeCover)) { stopRotation(); return; }
            angle = (initialAngle + (Float)value.getAnimatedValue()) % 360f; invalidate();
        });
        animator.start();
    }
    private void stopRotation() {
        ValueAnimator old = rotation; rotation = null;
        if (old != null) { old.removeAllUpdateListeners(); old.removeAllListeners(); old.cancel(); }
    }
    private final Runnable expire = new Runnable() { @Override public void run() {
        long remaining = STALE_MS + frameAt - SystemClock.elapsedRealtime();
        if (!active() || !playing || remaining <= 0) { clearFrame(); invalidate(); }
        else main.postDelayed(this, remaining);
    } };
    private void clearFrame() {
        main.removeCallbacks(expire); hasSignal = false; frameAt = 0; frameLevel = 0f;
        for (int i = 0; i < BANDS; i++) bands[i] = 0f;
    }

    @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        centerX = getPaddingLeft() + (w - getPaddingLeft() - getPaddingRight()) * .5f;
        centerY = getPaddingTop() + (h - getPaddingTop() - getPaddingBottom()) * .5f;
        radius = Math.max(0f, Math.min(dp(largeCover ? 332 : 160), Math.min(w - getPaddingLeft() - getPaddingRight(),
                h - getPaddingTop() - getPaddingBottom())) * .5f - dp(.75f));
        artworkRadius = largeCover ? Math.min(radius, dp(155f) - dp(.75f)) * .80f : radius * .82f;
        artworkClip.reset(); artworkClip.addCircle(centerX, centerY, artworkRadius, Path.Direction.CW);
        int iconSide = Math.round(artworkRadius * 1.16f);
        glyph.setBounds(Math.round(centerX) - iconSide / 2, Math.round(centerY) - iconSide / 2,
                Math.round(centerX) - iconSide / 2 + iconSide, Math.round(centerY) - iconSide / 2 + iconSide);
        updateArtworkDestination(); rebuildHalo();
    }
    private void updateArtworkDestination() {
        if (!hasArtwork() || artwork.getWidth() <= 0 || artwork.getHeight() <= 0) { artworkDestination.setEmpty(); return; }
        float factor = Math.max(artworkRadius * 2 / artwork.getWidth(), artworkRadius * 2 / artwork.getHeight());
        float halfWidth = artwork.getWidth() * factor * .5f, halfHeight = artwork.getHeight() * factor * .5f;
        artworkDestination.set(centerX - halfWidth, centerY - halfHeight, centerX + halfWidth, centerY + halfHeight);
    }
    private void rebuildHalo() {
        halo = radius > 0 ? new RadialGradient(centerX, centerY, radius,
                new int[]{0, (accent & 0x00FFFFFF) | 0x80000000, 0}, new float[]{0f, .86f, 1f}, Shader.TileMode.CLAMP) : null;
        haloPaint.setShader(halo);
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (radius <= 0 || released) return;
        boolean energy = active() && playing && hasSignal && SystemClock.elapsedRealtime() - frameAt < STALE_MS;
        if (energy && frameLevel > 0f && halo != null) {
            haloPaint.setAlpha(softenedAlpha(Math.round(180 * frameLevel), .60f));
            canvas.drawCircle(centerX, centerY, radius, haloPaint);
        }
        ringPaint.setShader(null); ringPaint.setStyle(Paint.Style.FILL); ringPaint.setColor(background);
        canvas.drawCircle(centerX, centerY, artworkRadius, ringPaint);
        if (hasArtwork()) {
            int saved = canvas.save(); canvas.clipPath(artworkClip); canvas.rotate(angle, centerX, centerY);
            canvas.drawBitmap(artwork, null, artworkDestination, artworkPaint); canvas.restoreToCount(saved);
        } else glyph.draw(canvas);
        ringPaint.setStyle(Paint.Style.STROKE); ringPaint.setStrokeCap(Paint.Cap.ROUND);
        ringPaint.setStrokeWidth(Math.max(dp(.8f), radius * .014f)); ringPaint.setColor(quiet);
        canvas.drawCircle(centerX, centerY, artworkRadius + radius * .015f, ringPaint);
        float stroke = Math.max(dp(.8f), Math.min(dp(largeCover ? 3.2f : 1.8f), radius * .027f));
        ringPaint.setStrokeWidth(stroke);
        // Include the round line cap in the padded bounds, even on the smaller home disc.
        float outer = ringEndRadius(radius, stroke, dp(.25f));
        float begin = Math.min(outer, artworkRadius + dp(2.4f));
        float length = Math.max(0f, outer - begin);
        float quietLength = Math.min(length, Math.max(dp(.8f), length * .10f));
        for (int i = 0; i < RING_TICKS; i++) {
            // Static dial marks keep the entire rim readable. Only the extension beyond
            // each mark represents energy; no signal/pause has no moving extension.
            ringPaint.setColor(rainbow[i]); ringPaint.setAlpha(softenedAlpha(night ? 128 : 112, .72f));
            float end = begin + quietLength;
            canvas.drawLine(centerX + cos[i] * begin, centerY + sin[i] * begin,
                    centerX + cos[i] * end, centerY + sin[i] * end, ringPaint);
            float strength = energy ? bands[spectrumBandForTick(i)] : 0f;
            if (strength <= 0f) continue;
            end += (length - quietLength) * strength;
            ringPaint.setAlpha(softenedAlpha(Math.round(150 + 105 * strength), .72f));
            canvas.drawLine(centerX + cos[i] * begin, centerY + sin[i] * begin,
                    centerX + cos[i] * end, centerY + sin[i] * end, ringPaint);
        }
    }

    private static int spectrumBandForTick(int tick) {
        // Interleave low/mid/high measured bins and repeat the same 24 measurements three
        // times. Bass is distributed around 360 degrees instead of filling only one arc.
        // These are display copies of real bins, not 72 claimed frequency measurements.
        int slot = tick % BANDS;
        return (slot % 4) * 6 + slot / 4;
    }
    private int softenedAlpha(int value, float amount) {
        return night && nightDimmingEnabled ? Math.round(value * amount) : value;
    }
    private static float ringEndRadius(float radius, float stroke, float inset) {
        return Math.max(0f, radius - stroke * .5f - inset);
    }

    @Override protected void onAttachedToWindow() { super.onAttachedToWindow(); attached = true; updateRotation(); }
    @Override protected void onDetachedFromWindow() {
        attached = false; stopRotation(); clearFrame(); super.onDetachedFromWindow();
    }
    @Override protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        if (!initialized) return;
        if (visibility != VISIBLE) clearFrame(); updateRotation();
    }
    @Override protected void onVisibilityChanged(View changedView, int visibility) {
        super.onVisibilityChanged(changedView, visibility);
        if (!initialized) return;
        if (!isShown()) clearFrame(); updateRotation();
    }
    private float dp(float value) { return value * getResources().getDisplayMetrics().density; }
}
