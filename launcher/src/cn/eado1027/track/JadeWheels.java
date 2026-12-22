package cn.eado1027.track;

import android.graphics.*;

/** Four wheels share one angle. The body masks the far rims and the upper tread. */
final class JadeWheels {
    private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
    // Keep a small, neutral centre cap in the same tonal range as the spokes.
    private final Paint cap = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path badge = new Path();
    private boolean night;
    boolean reflective;
    private final Paint glint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final ColorFilter floorLight = new PorterDuffColorFilter(0xfffffbef, PorterDuff.Mode.SRC_IN);
    private final Matrix spin = new Matrix();
    private final Path tread = new Path();
    private final RectF grooveBox = new RectF();
    private final Path farBack = new Path(), farFront = new Path();
    private final Matrix farRim = pose(312,595,47,72,.048f,.01f,.025f);
    private final ColorFilter recessed = new PorterDuffColorFilter(0xff8b989d, PorterDuff.Mode.SRC_IN);
    private final Shader rubber = new LinearGradient(0,630,0,689,
            new int[]{0xff06080b,0xff1c2126,0xff08090b},null,Shader.TileMode.CLAMP);
    private final Shader haze = new LinearGradient(0,102,0,-92,
            new int[]{0xd0a19e9c,0xe4bab7b4,0x70d8d5d1,0x00ebe9e5},
            new float[]{0,.29f,.62f,1}, Shader.TileMode.CLAMP);
    private final Shader fade = new LinearGradient(0,100,0,-66,
            new int[]{0x85ffffff,0x5affffff,0x00ffffff},
            new float[]{0,.40f,1},Shader.TileMode.CLAMP);
    private final Shader chrome = new LinearGradient(0,-20,0,20,
            new int[]{0xffc6ccd0,0xff76828b,0xffa3afb5}, null, Shader.TileMode.CLAMP);
    private final Shader nightChrome = new LinearGradient(0,-20,0,20,
            new int[]{0xff869597,0xff56676c,0xff74848a}, null, Shader.TileMode.CLAMP);
    private final Bitmap spokes = Bitmap.createBitmap(224, 224, Bitmap.Config.ARGB_8888);
    private final BitmapShader reflectedSpokes = new BitmapShader(spokes,Shader.TileMode.CLAMP,Shader.TileMode.CLAMP);
    private final ComposeShader reflection = new ComposeShader(reflectedSpokes,fade,PorterDuff.Mode.DST_IN);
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
        // The far rear rim peeks out below the bumper. Only the contact
        // patch of the opposite front tyre is visible under the rocker panel.
        farBack.moveTo(218,635);
        farBack.quadTo(286,641,369,642);
        farBack.cubicTo(355,677,337,688,310,688);
        farBack.lineTo(274,688);
        farBack.quadTo(237,688,218,635);
        farBack.close();
        farFront.moveTo(782,637);
        farFront.lineTo(893,626);
        farFront.quadTo(880,647,859,647);
        farFront.lineTo(808,647);
        farFront.quadTo(792,647,782,640);
        farFront.close();
        tread.moveTo(0,0);
        tread.lineTo(12,-3);
        tread.lineTo(26,-2);
        tread.lineTo(39,2);
        tread.lineTo(51,1);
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
        if (reflective) {
            // Same angle and axle as the rim. Reflection reverses the vertical
            // axis and fades into the studio floor without another animation.
            spin.setTranslate(-112,-112);
            spin.postRotate(phase);
            reflectedSpokes.setLocalMatrix(spin);
            mirror(c,rear,706,.66f);
            mirror(c,front,654,.82f);
        }
        farWheel(c,farBack,phase,270,592,67,96,true);
        farWheel(c,farFront,phase,811,566,55,81,false);
        render(c,rear,phase,1f,.80f);
        render(c,front,phase,1.13f,.86f);
    }

    private void farWheel(Canvas c, Path exposed, float angle, float x, float y,
                          float rx, float ry, boolean rimVisible) {
        c.save();
        c.clipPath(exposed);
        glint.setColor(Color.WHITE);
        glint.setShader(rubber);
        c.drawRect(210,625,900,690,glint);
        glint.setShader(null);
        glint.setStyle(Paint.Style.STROKE);
        glint.setStrokeWidth(2.3f);
        glint.setColor(0xff060809);
        for (int groove=1;groove<=3;groove++) {
            float cx=x+groove*12;
            grooveBox.set(cx-rx,y-ry,cx+rx,y+ry);
            c.drawOval(grooveBox,glint);
        }
        // The contact patch moves backwards for forward travel. Project tread
        // blocks around the tyre rather than scrolling a flat texture down it.
        float step=(angle%30+30)%30;
        for (int i=-3;i<3;i++) {
            double a=Math.toRadians(step+i*30);
            float sn=(float)Math.sin(a), cs=(float)Math.cos(a);
            if (cs<.28f) continue;
            c.save();
            c.translate(x-rx*sn,y+ry*cs);
            c.scale(.96f, .55f+.48f*Math.abs(sn));
            glint.setStrokeWidth(5);
            glint.setColor(0xff050709);
            c.drawPath(tread,glint);
            c.translate(0,-2.4f);
            glint.setStrokeWidth(2.1f);
            glint.setColor(night ? 0xff34414b : 0xff505860);
            c.drawPath(tread,glint);
            c.restore();
        }
        glint.setStyle(Paint.Style.FILL);
        if (rimVisible) {
            c.concat(farRim);
            glint.setColor(0xff07090c);
            c.drawCircle(0,0,119,glint);
            glint.setStyle(Paint.Style.STROKE);
            glint.setStrokeWidth(3.6f);
            glint.setColor(night ? 0xff28343c : 0xff48525a);
            c.drawCircle(0,0,98,glint);
            glint.setStyle(Paint.Style.FILL);
            c.rotate(angle);
            glint.setColorFilter(recessed);
            glint.setAlpha(night ? 96 : 148);
            c.drawBitmap(spokes,-112,-112,glint);
            glint.setColorFilter(null);
            glint.setAlpha(255);
        }
        c.restore();
    }

    private void mirror(Canvas c, Matrix pose, float floorY, float squash) {
        c.save();
        c.translate(0,floorY*(1+squash));
        c.scale(1,-squash);
        c.concat(pose);
        glint.setColor(Color.WHITE);
        glint.setShader(haze);
        c.drawCircle(0,0,102,glint);
        glint.setColorFilter(floorLight);
        glint.setShader(reflection);
        c.drawCircle(0,0,99,glint);
        glint.setShader(null);
        glint.setColorFilter(null);
        c.restore();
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
