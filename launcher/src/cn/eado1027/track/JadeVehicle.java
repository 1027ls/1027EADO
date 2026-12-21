package cn.eado1027.track;

import android.app.ActivityManager;
import android.content.Context;
import android.graphics.*;
import android.os.Build;
import android.os.SystemClock;
import android.view.View;

/** Single studio photograph. All geometry is in its original 1333 x 1180 coordinate system. */
final class JadeVehicle extends View {
    final Bitmap image;
    final Matrix transform = new Matrix();
    private final BitmapShader car;
    private final Paint brush = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Path outline = new Path();

    private final RadialGradient shadow = new RadialGradient(0,0,1,0xbe03110f,0x0003110f,Shader.TileMode.CLAMP);
    private final RadialGradient red = new RadialGradient(0,0,1,0xfffe4628,0x00fa1620,Shader.TileMode.CLAMP);
    private final RadialGradient amber = new RadialGradient(0,0,1,0xffffee86,0x00ff9200,Shader.TileMode.CLAMP);
    private final RadialGradient white = new RadialGradient(0,0,1,0xffefffff,0x00d8ffff,Shader.TileMode.CLAMP);
    private final boolean compact;
    private int flags;
    private long blinkStart, lastFrame;
    private float rotation;
    private boolean active;
    private final int interval;
    private final Runnable advance = this::advance;

    JadeVehicle(View host) {
        super(host.getContext());
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        ActivityManager am = (ActivityManager)host.getContext().getSystemService(Context.ACTIVITY_SERVICE);
        compact = am != null && (am.getMemoryClass()<=128 || (Build.VERSION.SDK_INT>=19 && am.isLowRamDevice()));
        interval = compact ? 125 : 83;
        image = decode(R.drawable.jade_car);
        car = new BitmapShader(image,Shader.TileMode.CLAMP,Shader.TileMode.CLAMP);
        Matrix m = new Matrix();
        m.setScale(1333f/image.getWidth(),1180f/image.getHeight());
        car.setLocalMatrix(m);
        // Follow the silhouette rather than masking out similarly coloured windows or bodywork.
        Path p = outline;
        p.moveTo(121,561); p.lineTo(119,507); p.lineTo(139,477); p.lineTo(141,447);
        p.lineTo(136,421); p.lineTo(156,412); p.lineTo(171,392);
        p.quadTo(175,386,226,378); p.cubicTo(326,328,433,293,533,279);
        p.lineTo(525,261); p.quadTo(537,253,564,274);
        p.cubicTo(657,261,787,269,837,287); p.quadTo(927,322,993,396);
        p.lineTo(1004,397); p.lineTo(1008,373); p.quadTo(1041,369,1047,404);
        p.lineTo(1035,406); p.quadTo(1155,429,1176,510);
        p.lineTo(1184,539); p.lineTo(1176,588); p.lineTo(1167,602); p.lineTo(1135,607);
        p.quadTo(1123,649,1107,652); p.lineTo(1060,653); p.quadTo(1041,649,1031,614);
        p.lineTo(777,645); p.quadTo(757,704,725,709); p.lineTo(654,709);
        p.quadTo(616,708,600,646); p.lineTo(362,637); p.quadTo(347,682,326,686);
        p.lineTo(261,687); p.quadTo(228,687,216,630); p.lineTo(158,625);
        p.lineTo(128,612); p.lineTo(121,586); p.close();

    }

    Bitmap decode(int id) {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inPreferredConfig = Bitmap.Config.RGB_565;
        o.inSampleSize = compact ? 2 : 1;
        return BitmapFactory.decodeResource(getResources(),id,o);
    }

    void fit(float w,float h) {
        float scale = Math.min(w/1333f,h*.595f/(1180*.39f));
        transform.setScale(scale,scale);
        transform.postTranslate((w-1333*scale)*.5f,h*.57f-1180*scale*.412f);
    }

    private void glow(Canvas c,Shader shader,float x,float y,float w,float h) {
        c.save(); c.translate(x,y); c.scale(w,h);
        brush.setShader(shader); c.drawCircle(0,0,1,brush); brush.setShader(null);
        c.restore();
    }
    void drawBody(Canvas c) {
        c.save(); c.concat(transform);
        brush.setColor(Color.WHITE);
        glow(c,shadow,629,652,645,105);
        glow(c,shadow,683,703,160,22);
        glow(c,shadow,298,683,130,21);
        glow(c,shadow,1082,650,92,14);
        brush.setShader(car);
        c.drawPath(outline,brush);
        brush.setShader(null);
        c.restore();
    }

    void update(CarState.Snapshot state, boolean visible) {
        if (!visible) { stop(); return; }
        long now=SystemClock.elapsedRealtime();
        int next=TrackService.visualMotion.flags(now, state.gear,state.turnLeftOn,state.turnRightOn,state.hazardOn);
        if (active && flags==next) return;
        if ((next & JadeSignal.BOTH)!=(flags & JadeSignal.BOTH)) blinkStart=now;
        active=true;
        flags=next;
        removeCallbacks(advance);
        lastFrame=now;
        advance();
    }
    void stop() {
        active=false;
        flags=0;
        removeCallbacks(advance);
        invalidate();
    }
    private void advance() {
        if (!active) return;
        long now=SystemClock.elapsedRealtime();
        boolean moving=(flags & JadeSignal.MOVING)!=0;
        if (moving) {
            float step=Math.min(now-lastFrame,180)*.105f;
            rotation=(rotation+((flags & JadeSignal.REVERSE)!=0 ? -step : step))%360;
        }
        lastFrame=now;
        invalidate();
        if (moving) postDelayed(advance,interval);
        else if ((flags & JadeSignal.BOTH)!=0) postDelayed(advance,360);
    }
    @Override protected void onDetachedFromWindow() { stop(); super.onDetachedFromWindow(); }

    // Unproject each elliptical rim, rotate it, then restore its perspective. No per-frame bitmaps.
    private void rim(Canvas c,float x,float y,float rx,float ry) {
        c.save();
        c.translate(x,y); c.scale(rx/ry,1); c.rotate(rotation);
        c.scale(ry/rx,1); c.translate(-x,-y);
        brush.setShader(car);
        wheel.set(x-rx,y-ry,x+rx,y+ry);
        c.drawOval(wheel,brush);
        brush.setShader(null);
        c.restore();
    }
    private final RectF wheel=new RectF();
    @Override protected void onDraw(Canvas c) {
        if (!active || flags==0) return;
        c.save(); c.concat(transform);
        brush.setColor(Color.WHITE);
        if ((flags & JadeSignal.MOVING)!=0) {
            rim(c,705,603,54,87);
            rim(c,1102,573,29,61);
        }
        int lit = ((lastFrame-blinkStart)/360)%2==0 ? flags & JadeSignal.BOTH : 0;
        if ((flags & JadeSignal.STOPPED)!=0) {
            brush.setColor(0xfffe2110);
            glow(c,red,162,430,75,43);
            glow(c,red,484,424,135,53);
            brush.setStrokeWidth(6); c.drawLine(156,426,453,421,brush);
            brush.setColor(0xffffb48c);
            c.drawLine(383,421,456,420,brush); c.drawLine(472,417,573,407,brush);
        }
        if ((flags & JadeSignal.REVERSE)!=0) {
            brush.setColor(0xffecffff);
            glow(c,white,169,438,52,22); glow(c,white,427,435,72,22);
            brush.setStrokeWidth(6);
            c.drawLine(150,438,180,438,brush); c.drawLine(403,434,451,435,brush);
        }
        if ((lit & JadeSignal.LEFT)!=0) {
            brush.setColor(0xffffae23);
            glow(c,amber,163,425,73,50);
            brush.setStrokeWidth(12); c.drawLine(141,425,199,425,brush);
            brush.setColor(0xfffff6ad); brush.setStrokeWidth(5); c.drawLine(141,424,199,424,brush);
        }
        if ((lit & JadeSignal.RIGHT)!=0) {
            brush.setColor(0xffffae23);
            glow(c,amber,524,422,119,58);
            brush.setStrokeWidth(14); c.drawLine(477,424,574,412,brush);
            brush.setColor(0xfffff6ad); brush.setStrokeWidth(6); c.drawLine(477,423,574,411,brush);
        }
        c.restore();
    }
}
