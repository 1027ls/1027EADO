package cn.eado1027.track;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;

/** Native paths drawn from the supplied icon references, with one shared line treatment. */
public final class UnifiedDockIconDrawable extends Drawable {
    public static final int COLOR = 0xFF595BB3;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path[] shapes;
    private int alpha = 255;

    public UnifiedDockIconDrawable(String kind) {
        paint.setColor(COLOR); paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(12f); paint.setStrokeCap(Paint.Cap.ROUND); paint.setStrokeJoin(Paint.Join.ROUND);
        shapes = paths(kind);
    }

    @Override public void draw(Canvas canvas) {
        Rect bounds = getBounds();
        float side = Math.min(bounds.width(), bounds.height());
        if (side <= 0 || alpha == 0) return;
        int saved = canvas.save();
        canvas.translate(bounds.left + (bounds.width() - side) * .5f, bounds.top + (bounds.height() - side) * .5f);
        canvas.scale(side / 200f, side / 200f);
        paint.setAlpha(alpha);
        for (Path shape : shapes) canvas.drawPath(shape, paint);
        canvas.restoreToCount(saved);
    }

    @Override public void setAlpha(int value) {
        int next = Math.max(0, Math.min(255, value));
        if (alpha != next) { alpha = next; invalidateSelf(); }
    }
    @Override public int getAlpha() { return alpha; }
    @Override public void setColorFilter(ColorFilter value) { paint.setColorFilter(value); invalidateSelf(); }
    @Override public ColorFilter getColorFilter() { return paint.getColorFilter(); }
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    @Override public int getIntrinsicWidth() { return 200; }
    @Override public int getIntrinsicHeight() { return 200; }

    private static Path line(float x1, float y1, float x2, float y2) {
        Path path = new Path(); path.moveTo(x1, y1); path.lineTo(x2, y2); return path;
    }
    private static Path roundBox(float left, float top, float right, float bottom, float radius) {
        Path path = new Path(); path.addRoundRect(new RectF(left, top, right, bottom), radius, radius, Path.Direction.CW); return path;
    }
    private static Path circle(float x, float y, float radius) {
        Path path = new Path(); path.addCircle(x, y, radius, Path.Direction.CW); return path;
    }
    private static Path wave(float x) {
        Path path = new Path(); path.moveTo(x, 124);
        path.cubicTo(x - 15, 143, x + 15, 159, x, 178); return path;
    }

    private static Path[] paths(String kind) {
        if ("home".equals(kind)) {
            Path roof = new Path();
            roof.moveTo(25, 91); roof.lineTo(100, 29); roof.lineTo(175, 91);
            Path house = new Path();
            house.moveTo(44, 82); house.lineTo(44, 168); house.lineTo(156, 168);
            house.lineTo(156, 82); house.moveTo(84, 168); house.lineTo(84, 117);
            house.lineTo(116, 117); house.lineTo(116, 168);
            return new Path[]{roof, house};
        }
        if ("map".equals(kind)) return new Path[]{pin(), circle(100, 85, 22)};
        if ("climate".equals(kind)) return new Path[]{
            roundBox(20, 21, 180, 94, 17), line(49, 53, 151, 53), line(49, 73, 151, 73),
            wave(45), wave(67), wave(89),
            line(143, 129, 143, 176), line(123, 141, 163, 164), line(123, 164, 163, 141)
        };
        if ("settings".equals(kind)) return new Path[]{gear(), circle(100, 100, 35)};
        if ("entertainment".equals(kind)) return new Path[]{gamepad(), circle(68, 94, 14),
            line(122, 94, 151, 94), line(136.5f, 79.5f, 136.5f, 108.5f)};
        if ("apps".equals(kind)) return new Path[]{roundBox(24, 24, 84, 84, 10), roundBox(116, 24, 176, 84, 10),
            roundBox(24, 116, 84, 176, 10), roundBox(116, 116, 176, 176, 10)};
        // The supplied monitor has a separate baseline and no invented stand/stem.
        return new Path[]{roundBox(19, 23, 181, 152, 26), line(38, 178, 162, 178)};
    }

    private static Path pin() {
        Path path = new Path();
        path.moveTo(100, 173);
        path.cubicTo(84, 157, 47, 117, 47, 85);
        path.cubicTo(47, 55.7f, 70.7f, 32, 100, 32);
        path.cubicTo(129.3f, 32, 153, 55.7f, 153, 85);
        path.cubicTo(153, 117, 116, 157, 100, 173);
        path.close(); return path;
    }

    private static Path gear() {
        Path path = new Path();
        // Eight spaced teeth preserve the reference silhouette; all corners use
        // the same round join as the monitor and air-conditioning outline.
        for (int tooth = 0; tooth < 8; tooth++) {
            double center = -Math.PI / 2 + tooth * Math.PI / 4;
            double[] angles = {center - .30, center - .16, center + .16, center + .30};
            float[] radii = {67, 84, 84, 67};
            for (int point = 0; point < angles.length; point++) {
                float x = 100 + (float)Math.cos(angles[point]) * radii[point];
                float y = 100 + (float)Math.sin(angles[point]) * radii[point];
                if (tooth == 0 && point == 0) path.moveTo(x, y); else path.lineTo(x, y);
            }
        }
        path.close(); return path;
    }

    private static Path gamepad() {
        Path path = new Path();
        path.moveTo(58, 51);
        path.cubicTo(72, 44, 83, 50, 94, 56);
        path.cubicTo(99, 59, 105, 58, 112, 54);
        path.cubicTo(129, 44, 144, 47, 153, 62);
        path.cubicTo(166, 85, 175, 118, 175, 141);
        path.cubicTo(175, 157, 165, 162, 153, 153);
        path.cubicTo(142, 145, 134, 132, 121, 129);
        path.cubicTo(109, 126, 91, 126, 79, 129);
        path.cubicTo(66, 132, 57, 146, 46, 154);
        path.cubicTo(34, 163, 25, 157, 25, 142);
        path.cubicTo(24, 117, 33, 83, 43, 65);
        path.cubicTo(47, 58, 52, 53, 58, 51);
        path.close(); return path;
    }
}
