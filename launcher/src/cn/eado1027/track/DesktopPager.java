package cn.eado1027.track;

import android.content.Context;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;

/** Switches retained pages without changing the desktop map's measured bounds. */
public final class DesktopPager extends ViewGroup {
    public interface Listener { void onPageChanged(boolean playerVisible); }
    public interface SwipeGate { boolean canSwipeFrom(float x, float y, boolean playerVisible); }

    private final int slop;
    private View player, desktop;
    private Listener listener;
    private SwipeGate gate;
    private boolean playerVisible, possible, dragging;
    private float downX, downY;
    private int desktopBottomInset;
    private VelocityTracker velocity;

    public DesktopPager(Context context) {
        super(context);
        slop = ViewConfiguration.get(context).getScaledTouchSlop();
    }

    public void setPages(View player, View desktop) {
        this.player = player;
        this.desktop = desktop;
        addView(desktop, new LayoutParams(-1, -1));
        addView(player, new LayoutParams(-1, -1));
        player.setVisibility(INVISIBLE);
    }
    public void setListener(Listener value) { listener = value; }
    public void setSwipeGate(SwipeGate value) { gate = value; }
    public boolean isPlayerVisible() { return playerVisible; }
    public void showPlayer() { switchTo(true); }
    public void showDesktop() { switchTo(false); }

    public void setDesktopBottomInset(int pixels) {
        if (desktopBottomInset != pixels) {
            desktopBottomInset = pixels;
            requestLayout();
        }
    }

    private void switchTo(boolean showPlayer) {
        if (playerVisible == showPlayer) return;
        playerVisible = showPlayer;
        if (listener != null) listener.onPageChanged(showPlayer);
        player.setVisibility(showPlayer ? VISIBLE : INVISIBLE);
        desktop.setImportantForAccessibility(showPlayer ? IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                : IMPORTANT_FOR_ACCESSIBILITY_AUTO);
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        int width = MeasureSpec.getSize(widthSpec), height = MeasureSpec.getSize(heightSpec);
        setMeasuredDimension(width, height);
        player.measure(exact(width), exact(height));
        desktop.measure(exact(width), exact(Math.max(1, height - desktopBottomInset)));
    }

    @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        desktop.layout(0, 0, right - left, desktop.getMeasuredHeight());
        player.layout(0, 0, right - left, bottom - top);
    }

    private static int exact(int size) { return MeasureSpec.makeMeasureSpec(size, MeasureSpec.EXACTLY); }

    private boolean beginDrag(MotionEvent event) {
        if (!possible || event.getPointerCount() != 1) return false;
        float dx = event.getX() - downX, dy = event.getY() - downY;
        if (Math.abs(dx) <= slop || Math.abs(dx) <= Math.abs(dy) * 1.4f
                || (playerVisible ? dx >= 0 : dx <= 0)) return false;
        dragging = true;
        getParent().requestDisallowInterceptTouchEvent(true);
        return true;
    }

    @Override public boolean onInterceptTouchEvent(MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                resetGesture();
                downX = event.getX();
                downY = event.getY();
                possible = gate == null || gate.canSwipeFrom(downX, downY, playerVisible);
                if (possible) {
                    velocity = VelocityTracker.obtain();
                    velocity.addMovement(event);
                }
                return false;
            case MotionEvent.ACTION_MOVE:
                return beginDrag(event);
            case MotionEvent.ACTION_POINTER_DOWN:
            case MotionEvent.ACTION_CANCEL:
            case MotionEvent.ACTION_UP:
                resetGesture();
                return false;
            default:
                return false;
        }
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        if (!possible) return false;
        if (velocity != null) velocity.addMovement(event);
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_MOVE:
                if (!dragging) beginDrag(event);
                break;
            case MotionEvent.ACTION_UP:
                float distance = event.getX() - downX;
                velocity.computeCurrentVelocity(1000);
                float minFling = 650f * getResources().getDisplayMetrics().density;
                boolean commit = dragging && (playerVisible ? distance < 0 : distance > 0)
                        && (Math.abs(distance) > getWidth() * .2f || Math.abs(velocity.getXVelocity()) > minFling);
                resetGesture();
                if (commit) switchTo(!playerVisible);
                break;
            case MotionEvent.ACTION_POINTER_DOWN:
            case MotionEvent.ACTION_CANCEL:
                resetGesture();
                break;
            default:
                break;
        }
        return true;
    }

    private void resetGesture() {
        possible = false;
        dragging = false;
        if (velocity != null) { velocity.recycle(); velocity = null; }
    }

    @Override protected void onDetachedFromWindow() {
        resetGesture();
        super.onDetachedFromWindow();
    }
}
