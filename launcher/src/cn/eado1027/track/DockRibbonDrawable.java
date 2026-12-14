package cn.eado1027.track;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.view.animation.LinearInterpolator;

/** Independent decorative dock edge, with no music/audio/Frame input. Call on the UI thread.
 * Keeps the original cockpit card bounds. Host supplies preference and foreground visibility.
 */
public final class DockRibbonDrawable extends Drawable implements Drawable.Callback {
    // Repeat the first stop at the end: translating a whole period has no color seam.
    private static final int[] DAY = {0xff8fcfba, 0xff8ccdd1, 0xffb4cddc, 0xffe7deae,
            0xffe5c5ad, 0xffc8bbdc, 0xffb5ccb0, 0xff8fcfba};
    private static final int[] NIGHT = {0xff6caba0, 0xff6dabb4, 0xff8ca9ba, 0xffc5ba88,
            0xffc19e88, 0xffa89bbe, 0xff90ad8f, 0xff6caba0};
    private final Context context;
    private final float density;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Matrix matrix = new Matrix();
    private final RectF cardBounds = new RectF(), ribbonBounds = new RectF();
    private final Path cardClip = new Path();
    private final ValueAnimator animator;
    private Drawable card;
    private LinearGradient gradient;
    private ColorFilter filter;
    private int[] palette;
    private boolean night, enabled = true, running, released;
    private int alpha = 255;
    private float period, phase, animationOffset;

    public DockRibbonDrawable(Context context, boolean night) {
        Context app = context.getApplicationContext(); this.context = app == null ? context : app;
        density = context.getResources().getDisplayMetrics().density;
        this.night = night; paint.setStyle(Paint.Style.FILL);
        animator = ValueAnimator.ofFloat(0f, 1f);
        animator.setDuration(8000L); animator.setRepeatCount(ValueAnimator.INFINITE);
        animator.setRepeatMode(ValueAnimator.RESTART); animator.setInterpolator(new LinearInterpolator());
        animator.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override public void onAnimationUpdate(ValueAnimator value) {
                if (released || !enabled || !running || !isVisible()) return;
                phase = (animationOffset + ((Float) value.getAnimatedValue()).floatValue()) % 1f;
                updateMatrix(); invalidateSelf();
            }
        });
        rebuildCard();
    }

    public void applyNight(boolean value) {
        if (released || night == value) return;
        night = value; rebuildCard(); rebuildGeometry(); invalidateSelf();
    }
    public void setPalette(int[] colors) {
        if (released || colors == null || colors.length < 2) return;
        palette = colors.clone();
        rebuildGeometry(); invalidateSelf();
    }
    public void setEnabled(boolean value) {
        if (released) return;
        enabled = value; updateAnimation(); invalidateSelf();
    }
    public void setRunning(boolean value) {
        if (released) return;
        running = value; updateAnimation();
    }
    public void release() {
        if (released) return;
        released = true; running = false;
        animator.cancel(); animator.removeAllUpdateListeners();
        if (card != null) card.setCallback(null);
    }

    private void rebuildCard() {
        if (card != null) card.setCallback(null);
        card = CockpitTheme.card(context, night, 20f);
        card.setBounds(getBounds()); card.setAlpha(alpha); card.setColorFilter(filter);
        card.setState(getState()); card.setLevel(getLevel()); card.setVisible(isVisible(), false);
        card.setCallback(this);
    }
    @Override protected void onBoundsChange(Rect bounds) {
        if (card != null) card.setBounds(bounds);
        rebuildGeometry(); updateAnimation();
    }
    private void rebuildGeometry() {
        Rect bounds = getBounds(); cardBounds.set(bounds); cardClip.reset();
        if (bounds.isEmpty()) { gradient = null; period = 0f; return; }
        float radius = Math.min(20f * density, Math.min(bounds.width(), bounds.height()) * .5f);
        cardClip.addRoundRect(cardBounds, radius, radius, Path.Direction.CW);
        float band = Math.min(2.75f * density, bounds.height());
        ribbonBounds.set(bounds.left, bounds.bottom - band, bounds.right, bounds.bottom);
        period = Math.max(240f * density, bounds.width() * .85f);
        gradient = new LinearGradient(bounds.left, bounds.top, bounds.left + period, bounds.top,
                palette == null ? (night ? NIGHT : DAY) : palette, null, Shader.TileMode.REPEAT);
        paint.setShader(gradient); updateMatrix();
    }
    private void updateMatrix() {
        if (gradient == null) return;
        matrix.setTranslate(phase * period, 0f); gradient.setLocalMatrix(matrix);
    }
    private void updateAnimation() {
        boolean animate = !released && enabled && running && isVisible() && gradient != null && getCallback() != null;
        if (animate && !animator.isStarted()) {
            animationOffset = phase; animator.start();
        } else if (!animate && animator.isStarted()) animator.cancel();
    }
    @Override public void draw(Canvas canvas) {
        if (card != null) card.draw(canvas);
        if (!enabled || released || gradient == null || alpha == 0) return;
        paint.setAlpha(alpha * (night ? 178 : 190) / 255); paint.setColorFilter(filter);
        int saved = canvas.save();
        canvas.clipPath(cardClip);
        canvas.drawRect(ribbonBounds, paint);
        canvas.restoreToCount(saved);
    }
    @Override public boolean setVisible(boolean visible, boolean restart) {
        boolean changed = super.setVisible(visible, restart);
        if (card != null) card.setVisible(visible, restart);
        updateAnimation(); return changed;
    }
    @Override public void setAlpha(int value) {
        int safe = Math.max(0, Math.min(255, value)); if (alpha == safe) return;
        alpha = safe; if (card != null) card.setAlpha(safe); invalidateSelf();
    }
    @Override public int getAlpha() { return alpha; }
    @Override public void setColorFilter(ColorFilter value) {
        filter = value; if (card != null) card.setColorFilter(value); paint.setColorFilter(value); invalidateSelf();
    }
    @Override public ColorFilter getColorFilter() { return filter; }
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    @Override public boolean getPadding(Rect padding) { return card != null && card.getPadding(padding); }
    @Override public boolean isStateful() { return card != null && card.isStateful(); }
    @Override protected boolean onStateChange(int[] state) { return card != null && card.setState(state); }
    @Override protected boolean onLevelChange(int level) { return card != null && card.setLevel(level); }
    @Override public void invalidateDrawable(Drawable who) { invalidateSelf(); }
    @Override public void scheduleDrawable(Drawable who, Runnable what, long when) { scheduleSelf(what, when); }
    @Override public void unscheduleDrawable(Drawable who, Runnable what) { unscheduleSelf(what); }
}
