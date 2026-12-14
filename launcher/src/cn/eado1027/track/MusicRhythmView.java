package cn.eado1027.track;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.View;

/** Draws only captured audio magnitudes. No random, timed oscillator or fabricated beat.
 * A short interpolation joins actual input frames; stale/hidden/paused input stops motion.
 */
public final class MusicRhythmView extends View {
    public static final int STYLE_BARS = MusicRhythmController.STYLE_BARS,
            STYLE_WAVE = MusicRhythmController.STYLE_WAVE, STYLE_RING = MusicRhythmController.STYLE_RING;
    private static final int BAND_COUNT = 24;
    // Shared fixed stops: violet, blue, cyan, green, yellow, orange, pink.
    private static final int[] DAY_RAINBOW = {0xff9760da, 0xff397de1, 0xff13a5bf,
            0xff24aa62, 0xffd3ad18, 0xffed8a2f, 0xffdf559c};
    private static final int[] NIGHT_RAINBOW = {0xffbd91ff, 0xff7aa7ff, 0xff6cdeeb,
            0xff76e6a0, 0xffffdf70, 0xffffb16d, 0xffff86c9};
    private static final int[] SOFT_NIGHT_RAINBOW = softenColors(NIGHT_RAINBOW, .72f);
    private static final long FRAME_STALE_MS = 1500L, ATTACK_MS = 44L, RELEASE_MS = 90L;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final Path upperPath = new Path(), lowerPath = new Path();
    private final RectF rect = new RectF();
    private Shader barsGradient, reflectionGradient;
    private float gradientX, gradientY, gradientWidth, gradientHeight;
    private final float[] from = new float[BAND_COUNT], target = new float[BAND_COUNT], shown = new float[BAND_COUNT];
    private MusicRhythmController.Frame frame;
    private String track = "";
    private boolean visible, wantedVisible, attached, playing, released, night;
    private boolean nightDimmingEnabled;
    private int style = STYLE_BARS, accent;
    private float amplitudeScale = 1f;
    private long interpolationStarted;

    public MusicRhythmView(Context context) {
        super(context);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        applyNight(false);
    }

    public static String[] styleNames() { return MusicRhythmController.styleNames(); }
    public int getStyle() { return style; }
    /** Enlarges the real captured spectrum for dashboard visibility without inventing motion. */
    public void setAmplitudeScale(final float value) { onMain(new Runnable() { @Override public void run() {
        if (released) return;
        amplitudeScale = Float.isNaN(value) || Float.isInfinite(value) ? 1f : Math.max(1f, Math.min(1.8f, value));
        invalidate();
    } }); }
    /** Display choice only. The shared MusicRhythmController owns the preference. */
    public void setStyle(final int value) { onMain(new Runnable() { @Override public void run() {
        if (released) return;
        style = value >= STYLE_BARS && value <= STYLE_RING ? value : STYLE_BARS;
        invalidate();
    } }); }

    public void setState(final ExternalMusicController.State state) { onMain(new Runnable() { @Override public void run() {
        if (released) return;
        String key = state == null ? "" : state.packageName + "\n" + state.mediaId + "\n" + state.title + "\n" + state.artist;
        boolean nextPlaying = state != null && MusicRhythmPolicy.mayRender(!state.packageName.isEmpty(), state.playingKnown, state.playing);
        if (!track.equals(key) || playing != nextPlaying) clearFrame();
        track = key; playing = nextPlaying;
        invalidate();
    } }); }

    public void setFrame(final MusicRhythmController.Frame value) { onMain(new Runnable() { @Override public void run() {
        if (released) return;
        if (value != null) style = value.style >= STYLE_BARS && value.style <= STYLE_RING ? value.style : STYLE_BARS;
        long now = SystemClock.elapsedRealtime();
        if (value == null || !visible || !playing || !value.available || !value.hasSignal
                || !fresh(value, now)) { clearFrame(); invalidate(); return; }
        if (frame != null && value.timestampElapsedMillis < frame.timestampElapsedMillis) return;
        interpolate(now);
        float[] bands = value.copyBands();
        for (int i = 0; i < BAND_COUNT; i++) {
            from[i] = shown[i];
            target[i] = bands != null && i < bands.length ? bounded(bands[i]) : 0f;
        }
        frame = value; interpolationStarted = now;
        main.removeCallbacks(expire);
        main.postDelayed(expire, Math.max(1L, FRAME_STALE_MS + value.timestampElapsedMillis - now));
        postInvalidateOnAnimation();
    } }); }

    public void onVisible(final boolean value) { onMain(new Runnable() { @Override public void run() {
        if (released) return;
        wantedVisible = value; visible = value && attached;
        if (!visible) clearFrame();
        invalidate();
    } }); }

    public void applyNight(final boolean value) { onMain(new Runnable() { @Override public void run() {
        if (released) return;
        night = value;
        accent = CockpitTheme.accent(value);
        barsGradient = reflectionGradient = null;
        invalidate();
    } }); }

    /** Full-player opt-in; the home spectrum keeps its original brightness and every amplitude. */
    public void setNightDimmingEnabled(final boolean value) { onMain(new Runnable() { @Override public void run() {
        if (released || nightDimmingEnabled == value) return;
        nightDimmingEnabled = value;
        barsGradient = reflectionGradient = null;
        invalidate();
    } }); }

    public void release() { onMain(new Runnable() { @Override public void run() {
        released = true; wantedVisible = visible = false; playing = false; clearFrame(); main.removeCallbacksAndMessages(null);
    } }); }

    private final Runnable expire = new Runnable() { @Override public void run() {
        if (frame == null) return;
        long now = SystemClock.elapsedRealtime();
        if (!fresh(frame, now)) { clearFrame(); invalidate(); }
        else main.postDelayed(this, Math.max(1L, FRAME_STALE_MS + frame.timestampElapsedMillis - now));
    } };

    private void clearFrame() {
        frame = null; interpolationStarted = 0L; main.removeCallbacks(expire);
        for (int i = 0; i < BAND_COUNT; i++) from[i] = target[i] = shown[i] = 0f;
    }
    private static boolean fresh(MusicRhythmController.Frame value, long now) {
        return value.timestampElapsedMillis > 0 && value.timestampElapsedMillis <= now + 250L
                && now - value.timestampElapsedMillis < FRAME_STALE_MS;
    }
    private void interpolate(long now) {
        long elapsed = interpolationStarted <= 0L ? RELEASE_MS : Math.max(0L, now - interpolationStarted);
        float attack = Math.min(1f, elapsed / (float) ATTACK_MS);
        float release = Math.min(1f, elapsed / (float) RELEASE_MS);
        for (int i = 0; i < BAND_COUNT; i++) {
            float change = target[i] - from[i];
            shown[i] = from[i] + change * (change > 0f ? attack : release);
        }
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float x = getPaddingLeft(), y = getPaddingTop();
        float width = getWidth() - getPaddingLeft() - getPaddingRight(), height = getHeight() - getPaddingTop() - getPaddingBottom();
        if (width <= 0 || height <= 0) return;
        long now = SystemClock.elapsedRealtime();
        boolean active = visible && playing && !released && frame != null && frame.available && frame.hasSignal && fresh(frame, now);
        paint.setShader(null); paint.setAlpha(255); paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeCap(Paint.Cap.ROUND); paint.setStrokeWidth(dp(.8f));
        if (!active) {
            ensureGradients(x, y, width, height);
            paint.setShader(barsGradient); paint.setAlpha(night ? 88 : 78);
            canvas.drawLine(x, y + height * .5f, x + width, y + height * .5f, paint);
            paint.setShader(null); paint.setAlpha(255);
            return;
        }
        interpolate(now);
        paint.setColor(accent);
        if (style == STYLE_WAVE) drawWave(canvas, x, y, width, height);
        else if (style == STYLE_RING) drawRings(canvas, x, y, width, height);
        else drawBars(canvas, x, y, width, height);
        paint.setShader(null);
        if (now - interpolationStarted < RELEASE_MS) postInvalidateOnAnimation();
    }

    private void ensureGradients(float x, float y, float width, float height) {
        if (barsGradient != null && gradientX == x && gradientY == y
                && gradientWidth == width && gradientHeight == height) return;
        barsGradient = new LinearGradient(x, y, x + width, y,
                paletteColors(), null, Shader.TileMode.CLAMP);
        // Reflection uses precisely the same horizontal hues, at a quieter alpha.
        reflectionGradient = barsGradient;
        gradientX = x; gradientY = y; gradientWidth = width; gradientHeight = height;
    }

    private void drawBars(Canvas canvas, float x, float y, float width, float height) {
        ensureGradients(x, y, width, height);
        // These are a spatial interpolation of the 24 measured bands, never new synthetic bins.
        int columns = Math.max(BAND_COUNT, Math.min(88, Math.round(width / dp(7f))));
        float step = width / columns, barWidth = Math.max(dp(.8f), step * .58f);
        float baseline = y + height * .82f, available = height * .74f;
        paint.setStyle(Paint.Style.FILL);
        for (int i = 0; i < columns; i++) {
            float position = i / (float) Math.max(1, columns - 1);
            float energy = displayEnergy(bandAt(position));
            // Every display column has a quiet, fixed base. A truly silent/notched
            // measured band stays short; it is never removed as an empty section.
            float center = x + (i + .5f) * step;
            float amount = Math.max(Math.min(available, dp(1.5f)), available * energy);
            float half = barWidth * .5f, glow = Math.min(dp(2.4f), step * .25f);
            paint.setShader(barsGradient); paint.setAlpha(Math.round(35f * energy));
            rect.set(center - half - glow, baseline - amount - glow, center + half + glow, baseline + dp(.5f));
            canvas.drawRoundRect(rect, half + glow, half + glow, paint);
            paint.setAlpha(energy > 0f ? 230 : 112);
            rect.set(center - half, baseline - amount, center + half, baseline);
            canvas.drawRoundRect(rect, half, half, paint);
            // A small luminous leading edge follows each real magnitude, not a peak timer.
            paint.setShader(null); paint.setColor(palette(position));
            paint.setAlpha(Math.round(175f * energy));
            rect.set(center - half * .62f, baseline - amount,
                    center + half * .62f, baseline - amount + Math.min(dp(.8f), amount));
            canvas.drawRoundRect(rect, half, half, paint);
            paint.setShader(reflectionGradient); paint.setAlpha(night ? 92 : 74);
            rect.set(center - half, baseline + dp(.9f), center + half,
                    Math.min(y + height, baseline + dp(.9f) + amount * .36f));
            if (rect.bottom > rect.top) canvas.drawRoundRect(rect, half, half, paint);
        }
        // The illuminated horizon has no autonomous animation.
        paint.setShader(barsGradient); paint.setAlpha(50); paint.setStrokeWidth(dp(.6f));
        canvas.drawLine(x, baseline + dp(.4f), x + width, baseline + dp(.4f), paint);
        paint.setShader(null); paint.setAlpha(255);
    }

    private void buildEnvelope(Path destination, float x, float centerY,
                               float width, float amplitude, boolean lower) {
        destination.reset();
        float step = width / (BAND_COUNT - 1), sign = lower ? 1f : -1f;
        float previousY = centerY + sign * displayEnergy(shown[0]) * amplitude;
        destination.moveTo(x, previousY);
        for (int i = 1; i < BAND_COUNT; i++) {
            float nextX = x + i * step;
            float nextY = centerY + sign * displayEnergy(shown[i]) * amplitude;
            destination.cubicTo(nextX - step * .55f, previousY,
                    nextX - step * .45f, nextY, nextX, nextY);
            previousY = nextY;
        }
    }

    private void drawWave(Canvas canvas, float x, float y, float width, float height) {
        ensureGradients(x, y, width, height);
        float centerY = y + height * .49f, amplitude = height * .43f;
        buildEnvelope(upperPath, x, centerY, width, amplitude, false);
        buildEnvelope(lowerPath, x, centerY, width, amplitude * .84f, true);
        // Filled upper/lower envelopes use the same measurements and smoothly meet the center.
        path.set(upperPath); path.lineTo(x + width, centerY); path.lineTo(x, centerY); path.close();
        paint.setStyle(Paint.Style.FILL); paint.setShader(barsGradient); paint.setAlpha(night ? 80 : 62);
        canvas.drawPath(path, paint);
        path.set(lowerPath); path.lineTo(x + width, centerY); path.lineTo(x, centerY); path.close();
        paint.setAlpha(night ? 44 : 34); canvas.drawPath(path, paint);
        paint.setStyle(Paint.Style.STROKE); paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeWidth(dp(5f)); paint.setAlpha(22); canvas.drawPath(upperPath, paint);
        paint.setStrokeWidth(dp(2.8f)); paint.setAlpha(34); canvas.drawPath(upperPath, paint);
        paint.setStrokeWidth(dp(1.35f)); paint.setAlpha(240); canvas.drawPath(upperPath, paint);
        paint.setStrokeWidth(dp(.95f)); paint.setAlpha(120); canvas.drawPath(lowerPath, paint);
        // A second inner contour adds depth while still following precisely the same input.
        buildEnvelope(path, x, centerY, width, amplitude * .42f, false);
        paint.setStrokeWidth(dp(.7f)); paint.setAlpha(100); canvas.drawPath(path, paint);
        paint.setShader(null); paint.setAlpha(255);
    }

    private void drawRings(Canvas canvas, float x, float y, float width, float height) {
        ensureGradients(x, y, width, height);
        float centerY = y + height * .5f;
        // A fine connecting ribbon makes the ring style readable in a wide, shallow home strip.
        buildEnvelope(path, x, centerY, width, height * .14f, false);
        paint.setShader(barsGradient); paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(dp(.9f)); paint.setAlpha(68); canvas.drawPath(path, paint);
        int count = Math.max(3, Math.min(7, Math.round(width / Math.max(dp(40), height * 2.3f))));
        float step = width / count, maximum = Math.min(height * .43f, step * .37f);
        for (int i = 0; i < count; i++) {
            float centerX = x + (i + .5f) * step;
            float position = count <= 1 ? 0f : i / (float) (count - 1);
            float energy = displayEnergy(bandAt(position));
            int color = palette(position);
            paint.setShader(null); paint.setColor(color); paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(dp(.7f)); paint.setAlpha(48);
            canvas.drawCircle(centerX, centerY, maximum * .35f, paint);
            if (energy <= 0f) continue; // The static base above remains; no fake pulse.
            float radius = maximum * (.35f + .65f * energy);
            paint.setShader(null); paint.setColor(color); paint.setStyle(Paint.Style.FILL);
            paint.setAlpha(Math.round(23f * energy));
            canvas.drawCircle(centerX, centerY, Math.min(maximum, radius + dp(2f)), paint);
            paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(dp(.7f));
            paint.setAlpha(Math.round(90f * energy));
            canvas.drawCircle(centerX, centerY, radius * .64f, paint);
            paint.setStrokeWidth(dp(1.1f)); paint.setAlpha(Math.round(190f * energy));
            canvas.drawCircle(centerX, centerY, radius * .37f, paint);
            // Fixed-angle radial segments react to actual bands; neither phase nor rotation runs
            // on a clock. Each neighboring ring highlights another part of the captured spectrum.
            for (int j = 0; j < BAND_COUNT; j++) {
                float segment = displayEnergy(shown[(j + i * 3) % BAND_COUNT]);
                if (segment <= 0f) continue;
                float outer = maximum * (.56f + .44f * segment);
                rect.set(centerX - outer, centerY - outer, centerX + outer, centerY + outer);
                paint.setStrokeWidth(Math.min(dp(1.45f), Math.max(dp(.65f), maximum * .11f)));
                paint.setAlpha(Math.round(60f * energy + 180f * segment));
                canvas.drawArc(rect, -90f + j * 15f, 8.5f, false, paint);
            }
            paint.setStyle(Paint.Style.FILL); paint.setColor(palette(position));
            paint.setAlpha(Math.round(130f * energy));
            canvas.drawCircle(centerX, centerY, maximum * .10f * energy, paint);
        }
        paint.setShader(null); paint.setAlpha(255);
    }

    private float bandAt(float position) {
        float index = Math.max(0f, Math.min(1f, position)) * (BAND_COUNT - 1);
        int left = Math.min(BAND_COUNT - 1, (int) index), right = Math.min(BAND_COUNT - 1, left + 1);
        return shown[left] + (shown[right] - shown[left]) * (index - left);
    }
    private static float visualEnergy(float energy) {
        return MusicRhythmPolicy.visibleMagnitude(energy);
    }
    private float displayEnergy(float energy) {
        return Math.min(1f, visualEnergy(energy) * amplitudeScale);
    }
    private int palette(float position) {
        int[] colors = paletteColors();
        float index = Math.max(0f, Math.min(1f, position)) * (colors.length - 1);
        int left = Math.min(colors.length - 1, (int) index), right = Math.min(colors.length - 1, left + 1);
        int a = colors[left], b = colors[right]; float amount = index - left;
        return Color.rgb(Math.round(Color.red(a) + (Color.red(b) - Color.red(a)) * amount),
                Math.round(Color.green(a) + (Color.green(b) - Color.green(a)) * amount),
                Math.round(Color.blue(a) + (Color.blue(b) - Color.blue(a)) * amount));
    }
    private int[] paletteColors() {
        return night ? nightDimmingEnabled ? SOFT_NIGHT_RAINBOW : NIGHT_RAINBOW : DAY_RAINBOW;
    }
    private static int[] softenColors(int[] original, float amount) {
        int[] colors = new int[original.length];
        for (int i = 0; i < colors.length; i++) colors[i] = Color.rgb(
                Math.round(Color.red(original[i]) * amount), Math.round(Color.green(original[i]) * amount),
                Math.round(Color.blue(original[i]) * amount));
        return colors;
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow(); attached = true; visible = wantedVisible && !released; invalidate();
    }
    @Override protected void onDetachedFromWindow() {
        attached = visible = false; clearFrame(); super.onDetachedFromWindow();
    }
    private void onMain(Runnable action) { if (Looper.myLooper() == main.getLooper()) action.run(); else main.post(action); }
    private static float bounded(float value) { return Float.isNaN(value) || Float.isInfinite(value) ? 0f : Math.max(0f, Math.min(1f, value)); }
    private float dp(float value) { return value * getResources().getDisplayMetrics().density; }
}
