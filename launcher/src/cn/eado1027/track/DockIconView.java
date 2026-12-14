package cn.eado1027.track;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.view.View;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.LinearInterpolator;
import android.widget.ImageView;

/** Uniform local dock artwork with bounded selection motion. */
final class DockIconView extends ImageView {
    private final String kind;
    private ValueAnimator pulse, selection;
    private boolean attached, hostResumed, playing, active, released;

    DockIconView(Context context, String kind) {
        super(context);
        this.kind = kind;
        setScaleType(ScaleType.FIT_CENTER);
        setImageDrawable(new UnifiedDockIconDrawable(kind));
        setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    void setActive(boolean value) { active = value; if (selection == null) resetTransform(); }
    void setPlaying(boolean value) { if (playing != value) { playing = value; updatePulse(); } }
    void setHostResumed(boolean value) {
        hostResumed = value;
        if (!value) cancelSelection();
        updatePulse();
    }

    void animateSelection() {
        if (released || !attached || !hostResumed || getWindowVisibility() != VISIBLE || !isShown()) return;
        stopPulse();
        cancelSelection();
        final ValueAnimator motion = ValueAnimator.ofFloat(0f, 1f);
        selection = motion;
        motion.setDuration(420);
        motion.setInterpolator(new DecelerateInterpolator());
        motion.addUpdateListener(value -> {
            if (selection != motion) return;
            float t = (Float) value.getAnimatedValue();
            float wave = (float) Math.sin(Math.PI * t);
            float base = active ? 1.05f : 1f;
            setScaleX(base + .13f * wave); setScaleY(base + .13f * wave);
            if ("settings".equals(kind)) setRotation(-55f * (1f - t));
            else if ("nav".equals(kind)) setRotation(-18f * (1f - t));
            else setTranslationY(-getResources().getDisplayMetrics().density * 2f * wave);
        });
        motion.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator animation) {
                if (selection != motion) return;
                selection = null; resetTransform(); updatePulse();
            }
        });
        motion.start();
    }

    private void updatePulse() {
        boolean wanted = !released && attached && hostResumed && getWindowVisibility() == VISIBLE && isShown()
                && playing && "music".equals(kind) && selection == null;
        if (!wanted) { stopPulse(); return; }
        if (pulse != null) return;
        pulse = ValueAnimator.ofFloat(0f, 1f);
        pulse.setDuration(1500); pulse.setRepeatCount(ValueAnimator.INFINITE);
        pulse.setInterpolator(new LinearInterpolator());
        pulse.addUpdateListener(value -> {
            float t = (Float) value.getAnimatedValue();
            float beat = .5f - .5f * (float) Math.cos(t * Math.PI * 2);
            float base = active ? 1.05f : 1f;
            setScaleX(base + .045f * beat); setScaleY(base + .045f * beat);
            setTranslationY(-getResources().getDisplayMetrics().density * .8f * beat);
        });
        pulse.start();
    }

    private void stopPulse() {
        if (pulse != null) { pulse.removeAllUpdateListeners(); pulse.cancel(); pulse = null; }
        if (selection == null) resetTransform();
    }
    private void cancelSelection() {
        if (selection != null) {
            ValueAnimator old = selection; selection = null;
            old.removeAllUpdateListeners(); old.removeAllListeners(); old.cancel();
        }
        resetTransform();
    }
    private void resetTransform() {
        float base = active ? 1.05f : 1f;
        setScaleX(base); setScaleY(base); setRotation(0); setTranslationY(0);
    }
    void release() { released = true; stopPulse(); cancelSelection(); }
    @Override protected void onAttachedToWindow() { super.onAttachedToWindow(); attached = true; updatePulse(); }
    @Override protected void onDetachedFromWindow() {
        attached = false; stopPulse(); cancelSelection(); super.onDetachedFromWindow();
    }
    @Override protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        if (visibility != VISIBLE) cancelSelection();
        updatePulse();
    }
    @Override protected void onVisibilityChanged(View changedView, int visibility) {
        super.onVisibilityChanged(changedView, visibility);
        if (!isShown()) cancelSelection();
        updatePulse();
    }
}
