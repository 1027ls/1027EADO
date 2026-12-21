package cn.eado1027.track;

import android.graphics.*;

/** Static studio and running lamps, in the same artwork coordinates as the wheel and signal layer. */
final class JadeStudio {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
    private final RectF oval = new RectF();
    private final Shader horizon = new LinearGradient(0,0,0,1,
            new int[]{0xf9091622,0xf0102335,0xea1d3c53,0xeb244459,0xf413293b,0xf90b1926},
            new float[]{0,.30f,.515f,.535f,.79f,1},Shader.TileMode.CLAMP);
    private final Shader skyline = new LinearGradient(0,0,1,0,
            new int[]{0x0046bbae,0x5346bbae,0xa9b3edff,0x176cbfd3},null,Shader.TileMode.CLAMP);
    private final Shader sky = glow(0x8e5186a5);
    private final Shader aqua = glow(0x5531c8b2);
    private final Shader tail = glow(0xaaff1028);
    private final Shader crimson = glow(0x77fc162c);
    private final Shader lamp = glow(0xe4edfcff);
    private final Shader spill = glow(0x727cceff);
    private final Shader beam = new LinearGradient(1150,454,1370,474,
            new int[]{0xcce9feff,0x538acaff,0x008acaff},null,Shader.TileMode.CLAMP);
    private final Path cone = new Path(), head = new Path(), rear = new Path(), lens = new Path();
    private final Path moon = new Path();

    JadeStudio() {
        // The nose points to the right. The lower edge spreads towards the road.
        cone.moveTo(1146,445); cone.lineTo(1390,435); cone.lineTo(1390,534);
        cone.lineTo(1164,474); cone.close();
        head.moveTo(1141,443); head.quadTo(1161,449,1163,459); head.lineTo(1166,474);
        rear.moveTo(138,419); rear.lineTo(195,424); rear.lineTo(268,422);
        rear.moveTo(294,421); rear.lineTo(385,420); rear.lineTo(459,416);
        rear.moveTo(472,414); rear.lineTo(551,408); rear.lineTo(588,405);
        rear.moveTo(540,409); rear.quadTo(530,432,522,433); rear.lineTo(473,432);
        rear.moveTo(141,423); rear.lineTo(142,436); rear.lineTo(181,434); rear.lineTo(195,425);
        // Shade the red lenses printed in the source photograph when running lights are off.
        lens.moveTo(136,416); lens.lineTo(204,420); lens.lineTo(185,440);
        lens.lineTo(136,441); lens.close();
        lens.moveTo(378,420); lens.lineTo(463,411); lens.lineTo(459,437);
        lens.lineTo(401,435); lens.close();
        lens.moveTo(467,410); lens.lineTo(593,403); lens.lineTo(552,418);
        lens.lineTo(535,439); lens.lineTo(466,437); lens.close();
        moon.moveTo(.28f,-.96f);
        moon.cubicTo(-1.22f,-1.24f,-1.5f,.72f,-.22f,.98f);
        moon.cubicTo(.34f,1.12f,.89f,.77f,1,.24f);
        moon.cubicTo(.18f,.56f,-.37f,-.44f,.28f,-.96f);
        moon.close();
    }

    private static Shader glow(int color) {
        return new RadialGradient(0,0,1,new int[]{color,(color&0xffffff)|((color>>>26)<<24),color&0xffffff},
                new float[]{0,.54f,1},Shader.TileMode.CLAMP);
    }
    private void pool(Canvas c,Shader shader,float x,float y,float rx,float ry) {
        c.save();
        c.translate(x,y); c.scale(rx,ry);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(Color.WHITE);
        paint.setShader(shader);
        c.drawCircle(0,0,1,paint);
        paint.setShader(null);
        c.restore();
    }
    void backdrop(Canvas c,float w,float h) {
        c.save();
        c.scale(w,h);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(Color.WHITE);
        paint.setShader(horizon);
        c.drawRect(0,0,1,1,paint);
        paint.setShader(null);
        pool(c,sky,.77f,.47f,.60f,.39f);
        pool(c,aqua,.20f,.545f,.7f,.24f);
        paint.setShader(skyline);
        c.drawRect(0,.532f,1,.534f,paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(.0018f);
        oval.set(-.055f,.568f,1.055f,.852f);
        c.drawOval(oval,paint);
        paint.setAlpha(82);
        oval.inset(-.038f,-.018f);
        c.drawOval(oval,paint);
        paint.setShader(null);
        c.restore();
    }

    void runningLights(Canvas c,Matrix transform,boolean night) {
        c.save();
        c.concat(transform);
        paint.setStyle(Paint.Style.FILL);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
        if (!night) {
            paint.setColor(0xa3510412); c.drawPath(lens,paint);
            paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(6);
            paint.setColor(0x7d470812); c.drawPath(rear,paint);
            paint.setColor(0x703e5262); c.drawPath(head,paint);
        } else {
            pool(c,crimson,175,672,186,19);
            pool(c,crimson,426,687,128,19);
            pool(c,spill,1318,638,202,41);
            paint.setShader(beam); c.drawPath(cone,paint); paint.setShader(null);
            pool(c,spill,1180,463,120,60);
            pool(c,lamp,1158,454,51,17);
            pool(c,lamp,1163,461,13,42);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(7); paint.setColor(0xffeeffff); c.drawPath(head,paint);
            paint.setStrokeWidth(2); paint.setColor(0xc4c1ecff); c.drawLine(1152,454,1320,452,paint);
            pool(c,tail,167,427,59,31);
            pool(c,tail,462,420,132,33);
            pool(c,crimson,523,419,79,43);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(10); paint.setColor(0xbbff1426); c.drawPath(rear,paint);
            paint.setStrokeWidth(4); paint.setColor(0xffff6457); c.drawPath(rear,paint);
        }
        c.restore();
    }

    void sun(Canvas c,float x,float y,float size,boolean lightText) {
        c.save(); c.translate(x,y); c.scale(size,size);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(lightText ? 0xffffcf75 : 0xffc47708);
        c.drawCircle(0,0,.57f,paint);
        paint.setStrokeWidth(.145f);
        paint.setStrokeCap(Paint.Cap.ROUND);
        for (int i=0; i<8; i++) {
            c.drawLine(.83f,0,1.05f,0,paint);
            c.rotate(45);
        }
        c.restore();
    }

    void moon(Canvas c,float x,float y,float size,boolean lightText) {
        c.save(); c.translate(x,y); c.scale(size,size);
        paint.setStyle(Paint.Style.FILL); paint.setColor(lightText ? 0xffffdb9b : 0xff395780);
        c.drawPath(moon,paint);
        c.drawCircle(.75f,-.60f,.106f,paint);
        c.restore();
    }
}
