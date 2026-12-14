package cn.eado1027.phone;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.util.AttributeSet;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;

/** Native touch palette for the local 1027EADO vehicle preview. */
public final class ColorPickerView extends View {
    public interface OnColorChangedListener { void onColorChanged(int color); }
    private final Paint brush = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF colorArea = new RectF(), hueArea = new RectF(), hueStrip = new RectF(), preview = new RectF();
    private final float[] hsv = new float[3];
    private int selected = 0xff7b8784, labelColor = 0xff43566b;
    private int activeArea, activePointer = -1;
    private OnColorChangedListener listener;

    public ColorPickerView(Context context) { this(context, null); }
    public ColorPickerView(Context context, AttributeSet attrs) {
        super(context, attrs);
        Color.colorToHSV(selected, hsv);
        setFocusable(true); setClickable(true);
        setContentDescription("车漆调色板，点选或拖动选择颜色");
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
    }

    /** Keep the exact original RGB until the user makes an actual palette gesture. */
    public void setColor(int color) {
        selected = color | 0xff000000; Color.colorToHSV(selected, hsv); invalidate();
    }
    public int getColor() { return selected; }
    public void setOnColorChangedListener(OnColorChangedListener value) { listener = value; }
    public void setLabelColor(int color) { labelColor = color; invalidate(); }
    public RectF getColorAreaBounds() { return new RectF(colorArea); }
    public RectF getHueAreaBounds() { return new RectF(hueArea); }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        setMeasuredDimension(resolveSize(dp(280), widthSpec), resolveSize(dp(320), heightSpec));
    }
    @Override protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
        float inset = dp(8), top = dp(22);
        float colorHeight = Math.max(dp(100), height - dp(158));
        colorArea.set(inset, top, Math.max(inset + 1, width - inset), top + colorHeight);
        hueArea.set(inset, colorArea.bottom + dp(28), colorArea.right, colorArea.bottom + dp(64));
        hueStrip.set(hueArea.left, hueArea.top + dp(8), hueArea.right, hueArea.bottom - dp(8));
        preview.set(inset, hueArea.bottom + dp(28), colorArea.right, Math.max(hueArea.bottom + dp(64), height - inset));
    }
    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        brush.setShader(null); brush.setStyle(Paint.Style.FILL); brush.setColor(labelColor);
        brush.setTextSize(12 * getResources().getDisplayMetrics().scaledDensity);
        canvas.drawText("调整深浅", colorArea.left, colorArea.top - dp(8), brush);
        canvas.drawText("选择颜色", hueArea.left, hueArea.top - dp(8), brush);
        canvas.drawText("当前选色", preview.left, preview.top - dp(8), brush);
        Path clip = new Path(); clip.addRoundRect(colorArea, dp(10), dp(10), Path.Direction.CW);
        canvas.save(); canvas.clipPath(clip);
        int hueColor = Color.HSVToColor(new float[]{hsv[0], 1, 1});
        brush.setShader(new LinearGradient(colorArea.left, 0, colorArea.right, 0, Color.WHITE, hueColor, Shader.TileMode.CLAMP));
        canvas.drawRect(colorArea, brush);
        brush.setShader(new LinearGradient(0, colorArea.top, 0, colorArea.bottom, Color.TRANSPARENT, Color.BLACK, Shader.TileMode.CLAMP));
        canvas.drawRect(colorArea, brush); canvas.restore();
        brush.setShader(new LinearGradient(hueStrip.left, 0, hueStrip.right, 0,
                new int[]{Color.RED, Color.YELLOW, Color.GREEN, Color.CYAN, Color.BLUE, Color.MAGENTA, Color.RED}, null, Shader.TileMode.CLAMP));
        canvas.drawRoundRect(hueStrip, dp(10), dp(10), brush);
        brush.setShader(null); brush.setColor(selected); canvas.drawRoundRect(preview, dp(10), dp(10), brush);
        brush.setStyle(Paint.Style.STROKE); brush.setStrokeWidth(dp(1)); brush.setColor(0x55778b9c);
        canvas.drawRoundRect(colorArea, dp(10), dp(10), brush); canvas.drawRoundRect(preview, dp(10), dp(10), brush);
        cursor(canvas, colorArea.left + hsv[1] * colorArea.width(), colorArea.top + (1 - hsv[2]) * colorArea.height(), dp(7));
        cursor(canvas, hueStrip.left + hsv[0] / 360f * hueStrip.width(), hueStrip.centerY(), dp(9));
        brush.setStyle(Paint.Style.FILL);
    }
    private void cursor(Canvas canvas, float x, float y, float radius) {
        brush.setShader(null); brush.setStyle(Paint.Style.STROKE); brush.setStrokeWidth(dp(3)); brush.setColor(0xaa10202c);
        canvas.drawCircle(x, y, radius, brush);
        brush.setStrokeWidth(dp(1.5f)); brush.setColor(Color.WHITE); canvas.drawCircle(x, y, radius, brush);
    }
    @Override public boolean onTouchEvent(MotionEvent event) {
        if (!isEnabled()) return false;
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            activeArea = colorArea.contains(event.getX(), event.getY()) ? 1 : hueArea.contains(event.getX(), event.getY()) ? 2 : 0;
            if (activeArea == 0) return false;
            activePointer = event.getPointerId(0);
            if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
            update(event.getX(), event.getY()); return true;
        }
        if (activeArea == 0) return false;
        int index = event.findPointerIndex(activePointer);
        if (action == MotionEvent.ACTION_MOVE && index >= 0) update(event.getX(index), event.getY(index));
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL
                || action == MotionEvent.ACTION_POINTER_UP && event.getPointerId(event.getActionIndex()) == activePointer) {
            if (action == MotionEvent.ACTION_UP && index >= 0) update(event.getX(index), event.getY(index));
            activeArea = 0; activePointer = -1;
            if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
            if (action == MotionEvent.ACTION_UP) performClick();
        }
        return true;
    }
    private void update(float x, float y) {
        if (activeArea == 1) {
            hsv[1] = clamp((x - colorArea.left) / colorArea.width());
            hsv[2] = 1 - clamp((y - colorArea.top) / colorArea.height());
        } else hsv[0] = Math.min(359.999f, clamp((x - hueArea.left) / hueArea.width()) * 360);
        publishGestureColor();
    }
    private void publishGestureColor() {
        int color = Color.HSVToColor(hsv); boolean changed = color != selected;
        selected = color; invalidate();
        if (changed && listener != null) listener.onColorChanged(selected);
    }
    @Override public boolean onKeyDown(int key, KeyEvent event) {
        if (key == KeyEvent.KEYCODE_DPAD_LEFT || key == KeyEvent.KEYCODE_DPAD_RIGHT) {
            hsv[0] = (hsv[0] + (key == KeyEvent.KEYCODE_DPAD_RIGHT ? 5 : 355)) % 360;
        } else if (key == KeyEvent.KEYCODE_DPAD_UP || key == KeyEvent.KEYCODE_DPAD_DOWN) {
            hsv[2] = clamp(hsv[2] + (key == KeyEvent.KEYCODE_DPAD_UP ? .05f : -.05f));
        } else return super.onKeyDown(key, event);
        publishGestureColor(); return true;
    }
    @Override public boolean performClick() { super.performClick(); return true; }
    private static float clamp(float value) { return Math.max(0, Math.min(1, value)); }
    private int dp(float value) { return (int) (value * getResources().getDisplayMetrics().density + .5f); }
}
