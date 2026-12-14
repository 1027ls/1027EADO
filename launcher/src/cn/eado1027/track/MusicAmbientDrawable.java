package cn.eado1027.track;

import android.content.Context;
import android.animation.ValueAnimator;
import android.view.animation.LinearInterpolator;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Matrix;
import android.graphics.LinearGradient;
import android.graphics.PixelFormat;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import java.lang.ref.WeakReference;
import java.util.Arrays;

/** Player atmosphere: a slow decorative rainbow flow plus independently captured audio energy.
 * Decorative flow is not an audio meter. Cover-only glow continues to use real frames exclusively.
 */
public final class MusicAmbientDrawable extends Drawable {
    private static final long STALE_MS = 1500L;
    private static final long DECOR_PERIOD_MS = 12000L, DECOR_FRAME_MS = 34L;
    private static final double TAU = Math.PI * 2.0;
    // Warm ivory and celadon, with quiet color variation at the outer edges.
    // The real audio spectrum has its own full-color palette in MusicRhythmView.
    private static final int[] FLOW_COLORS = {0xffcadfd6, 0xffd8e6d1, 0xffe4e7cd,
            0xffaacfbe, 0xffa3d0cc, 0xffb6ccd9, 0xffcec9da};
    private static final int[] RAINBOW = {0xffaecdbd, 0xff9acac5, 0xffb1c7da, 0xffcbc3d8};
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final boolean coverOnly;
    private final int[] colors = RAINBOW.clone(), energy = new int[4];
    private final Shader[] glows = new Shader[4];
    private final Shader[] flowShaders = new Shader[7];
    private final Matrix[] flowMatrices = new Matrix[7];
    private Shader readingVeil;
    private ValueAnimator flowAnimator;
    private float flowPhase;
    private long lastFlowInvalidation;
    private boolean decorativePlaying, flowResourcesDirty = true;
    private final float[] centerX = new float[4], centerY = new float[4], radius = new float[4];
    private WeakReference<Bitmap> artwork = new WeakReference<Bitmap>(null);
    private int artworkGeneration, alpha = 255, level;
    private ColorFilter colorFilter;
    private String track = "";
    private long lastFrameAt;
    private boolean night, visible, playing, released, shadersDirty = true;

    public MusicAmbientDrawable(Context context, boolean coverOnly) { this.coverOnly = coverOnly; }
    public void applyNight(final boolean value) { onMain(new Runnable() { @Override public void run() {
        if (released || night == value) return;
        night = value; flowResourcesDirty = true; dirty();
    }}); }
    public void setState(final ExternalMusicController.State value) { onMain(new Runnable() { @Override public void run() {
        if (released) return;
        String next = value == null ? "" : value.packageName + "\n" + value.mediaId + "\n" + value.title + "\n" + value.artist;
        boolean nextPlaying = value != null && MusicRhythmPolicy.mayRender(!value.packageName.isEmpty(), value.playingKnown, value.playing);
        boolean trackChanged = !next.equals(track);
        if (trackChanged) { track = next; quiet(); System.arraycopy(RAINBOW, 0, colors, 0, colors.length); shadersDirty = true; }
        playing = nextPlaying;
        decorativePlaying = value != null && !value.packageName.isEmpty() && value.playingKnown && value.playing;
        if (!playing) quiet();
        updateFlowMotion();
        Bitmap offered = value == null ? null : value.artwork;
        int generation = generation(offered);
        if (trackChanged || artwork.get() != offered || artworkGeneration != generation) {
            artwork = new WeakReference<Bitmap>(offered); artworkGeneration = generation;
            extractColors(offered); shadersDirty = true;
        }
        if (visible) invalidateSelf();
    }}); }
    public void setFrame(final MusicRhythmController.Frame value) { onMain(new Runnable() { @Override public void run() {
        if (released) return;
        long now = SystemClock.elapsedRealtime();
        if (!visible || !playing || value == null || !value.available || !value.hasSignal
                || value.timestampElapsedMillis <= 0 || value.timestampElapsedMillis > now
                || now - value.timestampElapsedMillis > STALE_MS) { quiet(); return; }
        if (value.timestampElapsedMillis < lastFrameAt) return;
        lastFrameAt = value.timestampElapsedMillis;
        float[] bands = value.copyBands();
        int nextLevel = quantize(value.level);
        boolean changed = level != nextLevel;
        level = nextLevel;
        for (int group = 0; group < 4; group++) {
            float sum = 0f; int count = 0;
            if (bands != null) for (int i = group * bands.length / 4; i < (group + 1) * bands.length / 4; i++) {
                sum += clamp(bands[i]); count++;
            }
            int next = quantize(.62f * (count == 0 ? 0f : sum / count) + .38f * clamp(value.level));
            if (energy[group] != next) changed = true;
            energy[group] = next;
        }
        main.removeCallbacks(expire);
        main.postDelayed(expire, Math.max(1L, STALE_MS + 1L - (now - lastFrameAt)));
        if (changed) dirty();
    }}); }
    public void onVisible(final boolean value) { onMain(new Runnable() { @Override public void run() {
        if (released || visible == value) return;
        visible = value;
        if (!visible) quiet(); else dirty();
        updateFlowMotion();
    }}); }
    public void release() { onMain(new Runnable() { @Override public void run() {
        if (released) return;
        released = true; visible = playing = decorativePlaying = false; stopFlow(); main.removeCallbacksAndMessages(null);
        artwork.clear(); Arrays.fill(glows, null); Arrays.fill(flowShaders, null); Arrays.fill(flowMatrices, null);
        readingVeil = null; Arrays.fill(energy, 0); level = 0;
    }}); }

    private boolean mayFlow() {
        return !coverOnly && !released && visible && isVisible() && decorativePlaying && getCallback() != null && alpha > 0;
    }
    private void updateFlowMotion() {
        if (!mayFlow()) { stopFlow(); return; }
        if (flowAnimator != null) return;
        final float origin = flowPhase;
        final ValueAnimator motion = ValueAnimator.ofFloat(0f, 1f);
        flowAnimator = motion;
        motion.setDuration(DECOR_PERIOD_MS); motion.setRepeatCount(ValueAnimator.INFINITE);
        motion.setInterpolator(new LinearInterpolator());
        motion.addUpdateListener(animation -> {
            if (flowAnimator != motion) return;
            if (!mayFlow()) { stopFlow(); return; }
            flowPhase = origin + animation.getAnimatedFraction();
            if (flowPhase >= 1f) flowPhase -= 1f;
            long now = SystemClock.elapsedRealtime();
            // Limit this drawable's invalidations, never change ValueAnimator's global frame delay.
            if (lastFlowInvalidation == 0 || now - lastFlowInvalidation >= DECOR_FRAME_MS) {
                lastFlowInvalidation = now; invalidateSelf();
            }
        });
        lastFlowInvalidation = 0;
        motion.start();
    }
    private void stopFlow() {
        ValueAnimator old = flowAnimator; flowAnimator = null;
        if (old != null) { old.removeAllUpdateListeners(); old.cancel(); }
        // Keep flowPhase: pause/resume continues the same decorative position.
        lastFlowInvalidation = 0;
    }

    private final Runnable expire = new Runnable() { @Override public void run() {
        // A one-shot stale-data clear, never a periodic animation driver.
        if (!released && lastFrameAt > 0 && SystemClock.elapsedRealtime() - lastFrameAt > STALE_MS) quiet();
    }};
    private void quiet() {
        main.removeCallbacks(expire); lastFrameAt = 0;
        boolean changed = level != 0;
        level = 0;
        for (int i = 0; i < energy.length; i++) { if (energy[i] != 0) changed = true; energy[i] = 0; }
        if (changed) dirty();
    }
    private void dirty() { shadersDirty = true; if (visible) invalidateSelf(); }

    @Override public void draw(Canvas canvas) {
        if (released) return;
        updateFlowMotion();
        Rect bounds = getBounds();
        if (bounds.width() <= 0 || bounds.height() <= 0 || alpha == 0) return;
        if (lastFrameAt > 0 && SystemClock.elapsedRealtime() - lastFrameAt > STALE_MS) quiet();
        if (shadersDirty) rebuild(bounds);
        paint.setColorFilter(colorFilter); paint.setAlpha(alpha); paint.setShader(null); paint.setStyle(Paint.Style.FILL);
        if (!coverOnly) {
            paint.setColor(night ? 0xff10272d : 0xfff7faf5); paint.setAlpha(alpha);
            canvas.drawRect(bounds, paint);
            drawFlow(canvas, bounds);
        }
        paint.setColor(Color.WHITE); paint.setAlpha(alpha);
        for (int i = 0; i < glows.length; i++) {
            paint.setShader(glows[i]); canvas.drawCircle(centerX[i], centerY[i], radius[i], paint);
        }
        // Keep the lyrics side calm even when actual album colors add energy
        // glows; the cover-only drawable and right-side colors remain exposed.
        if (!coverOnly) {
            paint.setShader(readingVeil); paint.setAlpha(alpha); canvas.drawRect(bounds, paint);
        }
        paint.setShader(null);
    }
    private void drawFlow(Canvas canvas, Rect bounds) {
        if (flowResourcesDirty) {
            flowResourcesDirty = false;
            for (int i = 0; i < flowShaders.length; i++) if (flowShaders[i] == null) {
                int color = FLOW_COLORS[i];
                flowShaders[i] = new RadialGradient(0f, 0f, 1f,
                        new int[]{color, (color & 0x00ffffff) | 0x66000000, color & 0x00ffffff},
                        new float[]{0f, .52f, 1f}, Shader.TileMode.CLAMP);
                flowMatrices[i] = new Matrix();
            }
            int veil = night ? 0xe010272d : 0xeef7faf5;
            int middle = night ? 0xc0183034 : 0xd4f0f7f1;
            readingVeil = new LinearGradient(bounds.left, 0f, bounds.left + bounds.width() * .72f, 0f,
                    new int[]{veil, middle, night ? 0x001b2e3b : 0x00dceee6},
                    new float[]{0f, .62f, 1f}, Shader.TileMode.CLAMP);
        }
        float width = bounds.width(), height = bounds.height(), size = Math.min(width, height);
        double phase = flowPhase * TAU;
        int flowAlpha = Math.round((night ? 82 : 106) + (night ? 33 : 30) * (level / 12f));
        paint.setColor(Color.WHITE); paint.setAlpha(alpha * flowAlpha / 255);
        for (int i = 0; i < flowShaders.length; i++) {
            double angle = phase + i * TAU / flowShaders.length;
            float x = bounds.left + width * (.5f + .40f * (float)Math.cos(angle));
            float y = bounds.top + height * (.5f + .36f * (float)Math.sin(angle + (i % 3) * .22));
            float r = size * (.59f + .09f * (float)Math.sin(angle + 1.4));
            Matrix transform = flowMatrices[i]; transform.reset(); transform.setScale(r, r); transform.postTranslate(x, y);
            flowShaders[i].setLocalMatrix(transform);
            paint.setShader(flowShaders[i]); canvas.drawCircle(x, y, r, paint);
        }
        paint.setShader(null);
    }

    private void rebuild(Rect bounds) {
        shadersDirty = false;
        float w = bounds.width(), h = bounds.height(), size = Math.min(w, h);
        float amplitude = level / 12f;
        for (int i = 0; i < 4; i++) {
            float band = energy[i] / 12f;
            float contrast = (energy[i] - energy[(i + 2) % 4]) / 12f;
            float x, y, r;
            int opacity;
            if (coverOnly) {
                x = .5f + (i == 0 ? -.24f : i == 1 ? .24f : 0f) + contrast * .05f;
                y = .5f + (i == 2 ? -.24f : i == 3 ? .24f : 0f) - contrast * .04f;
                r = size * (.34f + .16f * band + .06f * amplitude);
                opacity = (night ? 14 : 10) + Math.round((night ? 98 : 73) * (.4f * amplitude + .6f * band));
            } else {
                x = (i % 2 == 0 ? .19f : .81f) + contrast * .08f;
                y = (i < 2 ? .23f : .79f) + (band - amplitude) * .13f;
                r = size * (.70f + .32f * band + .16f * amplitude);
                opacity = (night ? 13 : 10) + Math.round((night ? 54 : 36) * (.4f * amplitude + .6f * band));
            }
            centerX[i] = bounds.left + x * w; centerY[i] = bounds.top + y * h; radius[i] = Math.max(1f, r);
            int color = colors[i];
            int inner = (Math.min(140, opacity) << 24) | (color & 0x00ffffff);
            int middle = (Math.min(80, opacity / 2) << 24) | (color & 0x00ffffff);
            int edge = color & 0x00ffffff;
            glows[i] = new RadialGradient(centerX[i], centerY[i], radius[i],
                    new int[]{inner, middle, edge}, new float[]{0f, .48f, 1f}, Shader.TileMode.CLAMP);
        }
    }
    private void extractColors(Bitmap bitmap) {
        System.arraycopy(RAINBOW, 0, colors, 0, colors.length);
        if (bitmap == null || bitmap.isRecycled()) return;
        // Forty-nine fixed samples on actual artwork only; no bitmap is copied or strongly retained.
        float[] weights = new float[12], red = new float[12], green = new float[12], blue = new float[12], hsv = new float[3];
        try {
            int width = bitmap.getWidth(), height = bitmap.getHeight();
            if (width <= 0 || height <= 0) return;
            for (int row = 0; row < 7; row++) for (int column = 0; column < 7; column++) {
                int color = bitmap.getPixel(Math.min(width - 1, (column * 2 + 1) * width / 14),
                        Math.min(height - 1, (row * 2 + 1) * height / 14));
                if (Color.alpha(color) < 160) continue;
                Color.colorToHSV(color, hsv);
                if (hsv[1] < .20f || hsv[2] < .18f) continue;
                int bucket = Math.min(11, (int)(hsv[0] / 30f)); float weight = hsv[1] * (.3f + hsv[2]);
                weights[bucket] += weight; red[bucket] += Color.red(color) * weight;
                green[bucket] += Color.green(color) * weight; blue[bucket] += Color.blue(color) * weight;
            }
            int best = 0; for (int i = 1; i < weights.length; i++) if (weights[i] > weights[best]) best = i;
            if (weights[best] < .2f) return;
            Color.colorToHSV(Color.rgb(Math.round(red[best] / weights[best]), Math.round(green[best] / weights[best]),
                    Math.round(blue[best] / weights[best])), hsv);
            float hue = hsv[0], saturation = Math.max(.45f, Math.min(.78f, hsv[1])), brightness = Math.max(.78f, hsv[2]);
            float[] offsets = {0f, 35f, 150f, 245f};
            for (int i = 0; i < colors.length; i++) colors[i] = Color.HSVToColor(new float[]{(hue + offsets[i]) % 360f, saturation, brightness});
        } catch (RuntimeException unreadable) { System.arraycopy(RAINBOW, 0, colors, 0, colors.length); }
    }
    private static int generation(Bitmap bitmap) {
        try { return bitmap == null || bitmap.isRecycled() ? 0 : bitmap.getGenerationId(); }
        catch (RuntimeException unreadable) { return 0; }
    }
    private static int quantize(float value) { return Math.round(12f * clamp(value)); }
    private static float clamp(float value) { return Float.isNaN(value) || Float.isInfinite(value) ? 0f : Math.max(0f, Math.min(1f, value)); }
    @Override protected void onBoundsChange(Rect bounds) { shadersDirty = true; flowResourcesDirty = true; }
    @Override public boolean setVisible(boolean visible, boolean restart) {
        boolean changed = super.setVisible(visible, restart);
        onMain(new Runnable() { @Override public void run() { updateFlowMotion(); } });
        return changed;
    }
    @Override public void setAlpha(final int value) { onMain(new Runnable() { @Override public void run() {
        alpha = Math.max(0, Math.min(255, value)); updateFlowMotion(); invalidateSelf();
    }}); }
    @Override public int getAlpha() { return alpha; }
    @Override public void setColorFilter(final ColorFilter value) { onMain(new Runnable() { @Override public void run() {
        colorFilter = value; invalidateSelf();
    }}); }
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    private void onMain(Runnable action) { if (Looper.myLooper() == main.getLooper()) action.run(); else main.post(action); }
}
