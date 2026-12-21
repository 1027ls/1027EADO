package cn.eado1027.track;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import java.util.Calendar;
import java.util.TimeZone;

/** A real, local-time analog clock. The host supplies time; no timers or animators. */
public final class AnalogClockView extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF ring = new RectF();
    private final Calendar calendar = Calendar.getInstance();
    private volatile long timeMillis = System.currentTimeMillis();
    private boolean night;
    private float cx, cy, radius;
    private Shader face;
    private int rim, tick, minorTick, hourColor, minuteColor, secondColor, pivotColor;

    public AnalogClockView(Context context) {
        super(context);
        setFocusable(true);
        setContentDescription("指针时钟");
        paint.setStrokeCap(Paint.Cap.ROUND);
        applyNight(false);
    }

    public void setTime(long value) {
        if (timeMillis != value) { timeMillis = value; postInvalidate(); }
    }

    public void applyNight(boolean value) {
        night = value;
        rim = value ? 0x7299BCAF : 0xF0FCFFF8;
        tick = value ? 0xFFD1EAE0 : 0xFF536E65;
        minorTick = value ? 0xFF83A89C : 0xFF8DABA0;
        hourColor = CockpitTheme.foreground(value);
        minuteColor = value ? 0xFFB6D8EA : 0xFF466E63;
        secondColor = CockpitTheme.accent(value);
        pivotColor = value ? 0xFF18374B : Color.WHITE;
        rebuildGeometry();
        invalidate();
    }

    @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        rebuildGeometry();
    }

    private void rebuildGeometry() {
        float width = Math.max(0, getWidth() - getPaddingLeft() - getPaddingRight());
        float height = Math.max(0, getHeight() - getPaddingTop() - getPaddingBottom());
        cx = getPaddingLeft() + width * .5f;
        cy = getPaddingTop() + height * .5f;
        radius = Math.min(width, height) * .465f;
        if (radius <= 0) { face = null; return; }
        face = new RadialGradient(cx - radius * .28f, cy - radius * .42f, radius * 1.55f,
                night ? new int[]{0xD0305066, 0xC5183146, 0xBB0C1D2F}
                        : new int[]{0xF8FDFFF7, 0xEDF0F8EF, 0xD1CFE6DA},
                new float[]{0f, .67f, 1f}, Shader.TileMode.CLAMP);
        ring.set(cx - radius, cy - radius, cx + radius, cy + radius);
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (radius <= 0) return;
        paint.setStyle(Paint.Style.FILL);
        paint.setShader(face);
        canvas.drawCircle(cx, cy, radius, paint);
        paint.setShader(null);

        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(Math.max(.8f, radius * .012f));
        paint.setColor(rim);
        canvas.drawCircle(cx, cy, radius, paint);
        paint.setColor(night ? 0x3AA8CCBD : 0x96FDFFF8);
        paint.setStrokeWidth(Math.max(.6f, radius * .008f));
        canvas.drawCircle(cx, cy, radius * .94f, paint);
        paint.setColor(night ? 0x5BADCEBF : 0xEBFEFFF6);
        paint.setStrokeWidth(Math.max(.8f, radius * .018f));
        canvas.drawArc(ring, 202f, 92f, false, paint);

        // Exactly twelve marks, with quiet cardinal emphasis and no digital text.
        for (int i = 0; i < 12; i++) {
            boolean cardinal = i % 3 == 0;
            double angle = Math.toRadians(i * 30d - 90d);
            float outer = radius * .82f;
            float inner = radius * (cardinal ? .705f : .75f);
            paint.setColor(cardinal ? tick : minorTick);
            paint.setStrokeWidth(Math.max(1f, radius * (cardinal ? .028f : .018f)));
            canvas.drawLine(cx + (float) Math.cos(angle) * inner, cy + (float) Math.sin(angle) * inner,
                    cx + (float) Math.cos(angle) * outer, cy + (float) Math.sin(angle) * outer, paint);
        }

        // Calendar observes the real default zone, including DST; callers can
        // inject any epoch millis for deterministic previews without changing it.
        calendar.setTimeZone(TimeZone.getDefault());
        calendar.setTimeInMillis(timeMillis);
        double seconds = calendar.get(Calendar.SECOND) + calendar.get(Calendar.MILLISECOND) / 1000d;
        double minutes = calendar.get(Calendar.MINUTE) + seconds / 60d;
        double hours = calendar.get(Calendar.HOUR) + minutes / 60d;
        hand(canvas, hours * 30d, radius * .43f, radius * .065f, hourColor, radius * .045f);
        hand(canvas, minutes * 6d, radius * .64f, radius * .039f, minuteColor, radius * .055f);
        hand(canvas, seconds * 6d, radius * .705f, radius * .014f, secondColor, radius * .16f);

        paint.setStyle(Paint.Style.FILL);
        paint.setColor(secondColor);
        canvas.drawCircle(cx, cy, radius * .055f, paint);
        paint.setColor(pivotColor);
        canvas.drawCircle(cx, cy, radius * .022f, paint);
    }

    private void hand(Canvas canvas, double degrees, float length, float width, int color, float tail) {
        double angle = Math.toRadians(degrees - 90d);
        float dx = (float) Math.cos(angle), dy = (float) Math.sin(angle);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(Math.max(.8f, width));
        paint.setColor(color);
        canvas.drawLine(cx - dx * tail, cy - dy * tail, cx + dx * length, cy + dy * length, paint);
    }

    @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
        super.onInitializeAccessibilityNodeInfo(info);
        Calendar local = Calendar.getInstance();
        local.setTimeInMillis(timeMillis);
        info.setContentDescription("时钟，" + local.get(Calendar.HOUR_OF_DAY) + "点"
                + local.get(Calendar.MINUTE) + "分");
    }
}
