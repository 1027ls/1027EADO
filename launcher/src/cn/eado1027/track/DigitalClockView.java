package cn.eado1027.track;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.text.format.DateFormat;
import android.view.View;
import java.util.Calendar;
import java.util.Locale;
import java.util.TimeZone;

/** Original beveled dashboard digits with a colon driven by the desktop's existing clock tick. */
public final class DigitalClockView extends View {
    private static final int[] MASKS = {0x3F, 0x06, 0x5B, 0x4F, 0x66,
            0x6D, 0x7D, 0x07, 0x7F, 0x6F};
    private static final float[] DIGIT_X = {0, 44, 104, 148};
    private final Path[] segments = new Path[7];
    private final int[] digits = new int[4];
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF bezel = new RectF();
    private final Calendar calendar = Calendar.getInstance();
    private long lastMinute = Long.MIN_VALUE;
    private boolean lastTwentyFour, colonLit;
    private String period = "";
    private int ink, accent, dim, face;
    private float left, top, scale;

    public DigitalClockView(Context context) {
        super(context);
        setFocusable(true);
        segments[0] = polygon(8, 0, 28, 0, 32, 4, 28, 8, 8, 8, 4, 4);
        segments[1] = polygon(28, 10, 32, 6, 36, 10, 36, 24, 32, 28, 28, 24);
        segments[2] = polygon(28, 40, 32, 36, 36, 40, 36, 54, 32, 58, 28, 54);
        segments[3] = polygon(8, 56, 28, 56, 32, 60, 28, 64, 8, 64, 4, 60);
        segments[4] = polygon(0, 40, 4, 36, 8, 40, 8, 54, 4, 58, 0, 54);
        segments[5] = polygon(0, 10, 4, 6, 8, 10, 8, 24, 4, 28, 0, 24);
        segments[6] = polygon(8, 28, 28, 28, 32, 32, 28, 36, 8, 36, 4, 32);
        paint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        applyNight(false);
        setTime(System.currentTimeMillis());
    }

    /** Only the colon changes between minutes. */
    public void setTime(long millis) {
        long minute = millis / 60000L;
        boolean lit = (millis / 1000L & 1L) == 0L;
        boolean redraw = colonLit != lit;
        colonLit = lit;
        boolean twentyFour = DateFormat.is24HourFormat(getContext());
        if (minute == lastMinute && twentyFour == lastTwentyFour) {
            if (redraw && getVisibility() == VISIBLE) invalidate();
            return;
        }
        lastMinute = minute; lastTwentyFour = twentyFour;
        calendar.setTimeZone(TimeZone.getDefault());
        calendar.setTimeInMillis(millis);
        int hour24 = calendar.get(Calendar.HOUR_OF_DAY);
        int hour = twentyFour ? hour24 : hour24 % 12 == 0 ? 12 : hour24 % 12;
        int minutes = calendar.get(Calendar.MINUTE);
        digits[0] = !twentyFour && hour < 10 ? -1 : hour / 10;
        digits[1] = hour % 10; digits[2] = minutes / 10; digits[3] = minutes % 10;
        period = twentyFour ? "" : hour24 < 12 ? "AM" : "PM";
        String time = String.format(Locale.getDefault(), twentyFour ? "%02d:%02d" : "%d:%02d",
                hour, minutes);
        setContentDescription("数字时钟，" + time + (period.isEmpty() ? "" : " " + period)
                + "，点按切换为指针时钟");
        geometry();
        if (getVisibility() == VISIBLE) invalidate();
    }

    public void applyNight(boolean night) {
        ink = CockpitTheme.foreground(night);
        accent = CockpitTheme.accent(night);
        dim = night ? 0x12E5F4EB : 0x16325248;
        face = night ? 0x48203D36 : 0x62FCFFF8;
        invalidate();
    }

    @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh); geometry();
    }

    private void geometry() {
        float pad = Math.min(getWidth(), getHeight()) * .055f;
        bezel.set(pad, pad, Math.max(pad, getWidth() - pad), Math.max(pad, getHeight() - pad));
        float width = Math.max(0, bezel.width() - pad * 2);
        float height = Math.max(0, bezel.height() - pad * 2);
        float glyphHeight = period.isEmpty() ? 64 : 84;
        scale = Math.min(width / 184f, height / glyphHeight);
        left = (getWidth() - 184 * scale) * .5f;
        top = (getHeight() - glyphHeight * scale) * .5f;
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (scale <= 0) return;
        paint.setStyle(Paint.Style.FILL); paint.setColor(face);
        float corner = Math.min(bezel.width(), bezel.height()) * .14f;
        canvas.drawRoundRect(bezel, corner, corner, paint);
        canvas.save(); canvas.translate(left, top); canvas.scale(scale, scale);
        for (int digit = 0; digit < digits.length; digit++) {
            if (digits[digit] < 0) continue;
            canvas.save(); canvas.translate(DIGIT_X[digit], 0);
            int mask = MASKS[digits[digit]];
            for (int segment = 0; segment < segments.length; segment++) {
                paint.setColor((mask & (1 << segment)) != 0 ? ink : dim);
                canvas.drawPath(segments[segment], paint);
            }
            canvas.restore();
        }
        paint.setColor(colonLit ? accent : dim);
        canvas.drawCircle(92, 22, 3.4f, paint);
        canvas.drawCircle(92, 44, 3.4f, paint);
        if (!period.isEmpty()) {
            paint.setColor(accent);
            paint.setTextSize(12); paint.setTextAlign(Paint.Align.RIGHT);
            canvas.drawText(period, 184, 82, paint);
        }
        canvas.restore();
    }

    private static Path polygon(float... points) {
        Path path = new Path(); path.moveTo(points[0], points[1]);
        for (int i = 2; i < points.length; i += 2) path.lineTo(points[i], points[i + 1]);
        path.close(); return path;
    }
}
