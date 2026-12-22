package cn.eado1027.track;

import android.app.ActivityManager;
import android.content.Context;
import android.graphics.*;
import android.os.Build;
import android.os.SystemClock;
import android.view.View;
import android.view.Choreographer;

/** Single studio photograph. All geometry is in its original 1333 x 1180 coordinate system. */
final class JadeVehicle extends View {
    final Bitmap image;
    final Matrix transform = new Matrix();
    private final BitmapShader car;
    private final Paint brush = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Path outline = new Path();

    private final RadialGradient shadow = new RadialGradient(0,0,1,0xbe03110f,0x0003110f,Shader.TileMode.CLAMP);
    private final ColorFilter moonlight = new ColorMatrixColorFilter(new float[]{
            .65f,0,0,0,1, 0,.735f,0,0,5, 0,0,.83f,0,10, 0,0,0,1,0});
    private boolean night;
    private final JadeVehicleEffects effects = new JadeVehicleEffects();
    private final boolean compact;
    private int flags;
    private boolean active;
    private final Choreographer frames = Choreographer.getInstance();
    private final Choreographer.FrameCallback nextFrame = this::onFrame;
    private final Runnable blink = () -> advance(SystemClock.uptimeMillis());
    private final int frameStride;
    private int frameCount;

    JadeVehicle(View host) {
        super(host.getContext());
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        ActivityManager am = (ActivityManager)host.getContext().getSystemService(Context.ACTIVITY_SERVICE);
        compact = am != null && (am.getMemoryClass()<=128 || (Build.VERSION.SDK_INT>=19 && am.isLowRamDevice()));
        // Use a whole number of refresh cycles to avoid alternating long and short frames.
        android.view.WindowManager wm = (android.view.WindowManager)host.getContext()
                .getSystemService(Context.WINDOW_SERVICE);
        float refresh = wm == null ? 60f : wm.getDefaultDisplay().getRefreshRate();
        frameStride = Math.max(1, Math.round(refresh / (compact ? 30f : 60f)));
        image = decode(R.drawable.jade_car);
        car = new BitmapShader(image,Shader.TileMode.CLAMP,Shader.TileMode.CLAMP);
        Matrix m = new Matrix();
        m.setScale(1333f/image.getWidth(),1180f/image.getHeight());
        car.setLocalMatrix(m);
        traceBody(outline);
    }

    // Trace the 1333 x 1180 studio asset in the same space as the wheel poses.
    // In particular, the windscreen sits above the mirror and the tyre extends
    // much farther right than the lower bumper seam.
    private static void traceBody(Path p) {
        p.moveTo(119,507);
        p.cubicTo(128,493,139,482,139,466);
        p.lineTo(140,451); p.lineTo(145,450);
        p.quadTo(135,449,135,421); p.quadTo(135,416,142,416);
        p.lineTo(151,414); p.quadTo(164,408,168,393);
        p.quadTo(170,385,188,384);
        p.cubicTo(204,381,226,380,238,375);
        // Rear glass, shark-fin aerial, roof crown, windscreen and mirror.
        p.cubicTo(306,338,370,306,416,294);
        p.cubicTo(450,285,491,279,524,276);
        p.lineTo(528,269); p.lineTo(526,261);
        p.quadTo(526,257,535,259); p.quadTo(541,259,551,268);
        p.lineTo(557,270); p.lineTo(559,273);
        p.cubicTo(655,266,789,263,859,285);
        p.cubicTo(926,304,967,347,1007,379);
        p.quadTo(1007,367,1015,367.5f);
        p.cubicTo(1036,368,1052,380,1052,389);
        p.quadTo(1052,399,1044,403);
        p.cubicTo(1081,409,1110,421,1135,439);
        p.quadTo(1165,446,1167,477);
        p.lineTo(1182,503); p.lineTo(1182,561);
        p.quadTo(1187,569,1182,585); p.quadTo(1181,599,1161,602);
        // Front tyre, sill, near rear tyre and far rear tyre.
        p.cubicTo(1155,624,1145,652,1121,654);
        p.quadTo(1101,656,1078,655);
        p.quadTo(1057,654,1043,617);
        p.lineTo(778,639);
        p.cubicTo(772,676,751,704,724,708);
        p.cubicTo(700,711,674,711,659,708);
        p.quadTo(627,704,614,651);
        p.quadTo(488,643,369,640);
        p.cubicTo(361,662,342,686,322,688);
        p.quadTo(290,690,264,687);
        p.quadTo(233,683,216,633);
        p.quadTo(176,630,145,622);
        p.quadTo(123,621,121,593); p.lineTo(123,585);
        p.quadTo(116,573,121,559); p.quadTo(117,538,119,507);
        p.close();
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
        glow(c,shadow,689,707,158,25);
        glow(c,shadow,292,687,130,21);
        glow(c,shadow,1100,654,102,17);
        brush.setColorFilter(night ? moonlight : null);
        brush.setShader(car);
        c.drawPath(outline,brush);
        brush.setColorFilter(null);
        brush.setShader(null);
        c.restore();
    }

    void update(CarState.Snapshot state, boolean visible, DriveInstruments.Reading drive) {
        if (!visible) { stop(); return; }
        String gear=drive.gear!=null ? drive.gear : state.gear;
        Boolean left=drive.left!=null ? drive.left : state.turnLeftOn;
        Boolean right=drive.right!=null ? drive.right : state.turnRightOn;
        Boolean hazard=drive.hazard!=null ? drive.hazard : state.hazardOn;
        int next=JadeSignal.compose(drive.motion,gear,left,right,hazard);
        if (drive.braking) next|=JadeSignal.BRAKING;
        effects.speed(drive.wheelKmh);
        if (active && flags==next) return;
        active=true;
        flags=next;
        cancelFrames();
        advance(SystemClock.uptimeMillis());
    }

    void effectsFloor(boolean enabled) {
        if (effects.wheels.reflective == enabled) return;
        effects.wheels.reflective = enabled;
        invalidate();
    }

    void setNight(boolean night) {
        this.night=night;
        effects.wheels.setNight(night);
        invalidate();
    }

    void stop() {
        active=false;
        flags=0;
        cancelFrames();
        effects.pause();
        invalidate();
    }

    private void cancelFrames() {
        frames.removeFrameCallback(nextFrame);
        removeCallbacks(blink);
        frameCount = 0;
    }

    private void onFrame(long frameTimeNanos) {
        if (!active) return;
        if (++frameCount < frameStride) {
            frames.postFrameCallback(nextFrame);
            return;
        }
        frameCount = 0;
        advance(frameTimeNanos / 1_000_000L);
    }

    private void advance(long time) {
        if (!active) return;
        effects.step(time,flags);
        invalidate();
        if (effects.animating()) {
            frames.postFrameCallback(nextFrame);
        } else {
            int delay = effects.lampDelay();
            if (delay > 0) postDelayed(blink,delay);
        }
    }

    @Override protected void onDetachedFromWindow() { stop(); super.onDetachedFromWindow(); }

    @Override protected void onDraw(Canvas c) {
        c.save();
        c.concat(transform);
        effects.draw(c);
        c.restore();
    }
}
