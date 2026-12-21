package cn.eado1027.track;

import android.graphics.*;

/** One cached pair-spoke pattern projected onto the two wheel faces in the studio artwork. */
final class JadeWheels {
    private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
    // Keep a small, neutral centre cap in the same tonal range as the spokes.
    private final Paint cap = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path badge = new Path();
    private boolean night;
    private final Shader chrome = new LinearGradient(0,-20,0,20,
            new int[]{0xffc6ccd0,0xff76828b,0xffa3afb5}, null, Shader.TileMode.CLAMP);
    private final Shader nightChrome = new LinearGradient(0,-20,0,20,
            new int[]{0xff869597,0xff56676c,0xff74848a}, null, Shader.TileMode.CLAMP);
    private final Bitmap spokes = Bitmap.createBitmap(224, 224, Bitmap.Config.ARGB_8888);
    private final Matrix rear = pose(723,607,42.4f,76.5f,.073f,.029f,-.027f);
    private final Matrix front = pose(1125.5f,572,29f,61.8f,.111f,.025f,-.056f);
    private final ColorFilter dim = new ColorMatrixColorFilter(new float[]{
            .51f,0,0,0,0, 0,.51f,0,0,15, 0,0,.51f,0,10, 0,0,0,1,0});

    // Local disk radius 100. The projected axle sits just off the centre of the rim's ellipse.
    private static Matrix pose(float x,float y,float rx,float ry,float k,float j,float lean) {
        Matrix m = new Matrix();
        float sx=rx/100, sy=ry/100, a=-k/100, b=-j/100;
        m.setValues(new float[]{sx+x*a,lean*sx+x*b,x-rx*k, y*a,sy+y*b,y-ry*j, a,b,1});
        return m;
    }

    JadeWheels() {
        badge.moveTo(-12,-10);
        badge.lineTo(-5.5f,-10);
        badge.lineTo(0,3);
        badge.lineTo(5.5f,-10);
        badge.lineTo(12,-10);
        badge.lineTo(2,12);
        badge.lineTo(-2,12);
        badge.close();
        spokes.setDensity(Bitmap.DENSITY_NONE);
        Canvas c = new Canvas(spokes);
        c.translate(112,112);
        Path blade = new Path();
        blade.moveTo(1.6f,-18);
        blade.cubicTo(6,-42,11,-77,6,-101);
        blade.lineTo(21.5f,-101);
        blade.cubicTo(12,-79,10,-52,6,-23);
        blade.quadTo(4,-17,1.6f,-18);
        blade.close();
        Shader metal = new LinearGradient(3,-80,21,-79,0xffaabab8,0xffedf1e8,Shader.TileMode.CLAMP);
        for (int n=0; n<5; n++) {
            for (int i=0; i<2; i++) {
                c.save();
                if (i==1) c.scale(-1,1);
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(4.5f);
                paint.setColor(0xff080c0c);
                c.drawPath(blade,paint);
                paint.setStyle(Paint.Style.FILL);
                paint.setShader(metal);
                c.drawPath(blade,paint);
                paint.setShader(null);
                c.restore();
            }
            c.rotate(72);
        }
    }

    void setNight(boolean night) {
        this.night = night;
        paint.setColorFilter(night ? dim : null);
    }

    void draw(Canvas c,float phase) {
        render(c,rear,phase,1f,.80f);
        render(c,front,phase,1.13f,.86f);
    }

    private void render(Canvas c,Matrix pose,float phase,float capWidth,float capHeight) {
        c.save();
        c.concat(pose);
        paint.setColor(0xff070a0a);
        c.drawCircle(0,0,99,paint);
        paint.setColor(0xff1b1f20);
        c.drawCircle(0,0,77,paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(4);
        paint.setColor(0xff0f1414);
        c.drawCircle(0,0,64,paint);
        c.drawCircle(0,0,53,paint);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0xff070a0a);
        c.drawCircle(0,0,42,paint);
        c.save();
        c.rotate(phase);
        paint.setColor(Color.WHITE);
        c.drawBitmap(spokes,-112,-112,paint);
        c.restore();
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(3);
        paint.setColor(0xffbcbeb9);
        c.drawCircle(0,0,98.5f,paint);
        paint.setStyle(Paint.Style.FILL);

        // Stay centred on the same axle as the rotating spokes. The front wheel
        // has more foreshortening, so its lettering needs extra horizontal room.
        c.scale(capWidth,capHeight);
        cap.setColor(0xff050a10);
        c.drawCircle(0,0,22,cap);
        cap.setShader(night ? nightChrome : chrome);
        c.drawCircle(0,0,19.5f,cap);
        cap.setShader(null);
        cap.setColor(0xff101a20);
        c.drawCircle(0,0,16,cap);
        cap.setColor(night ? 0xffa1b1b5 : 0xffd3dadd);
        c.drawPath(badge,cap);
        c.restore();
    }
}
