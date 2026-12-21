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
        brush.setColorFilter(night ? moonlight : null);
        brush.setShader(car);
        c.drawPath(outline,brush);
        brush.setColorFilter(null);
        brush.setShader(null);
        c.restore();
    }

    void update(CarState.Snapshot state, boolean visible) {
        if (!visible) { stop(); return; }
        long now=SystemClock.elapsedRealtime();
        int next=TrackService.visualMotion.flags(now, state.gear,state.turnLeftOn,state.turnRightOn,state.hazardOn);
        if (active && flags==next) return;
        active=true;
        flags=next;
        cancelFrames();
        advance(SystemClock.uptimeMillis());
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
