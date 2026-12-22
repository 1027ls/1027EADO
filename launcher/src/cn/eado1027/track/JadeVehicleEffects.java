package cn.eado1027.track;

import android.graphics.*;

/** Shared wheel and lamp layer, in the fixed coordinate space of the car artwork. */
final class JadeVehicleEffects {
    final JadeWheels wheels = new JadeWheels();
    private final JadeRearLights rear = new JadeRearLights();
    private final JadeWheelMotion motion = new JadeWheelMotion();
    private final Paint brush = new Paint(Paint.ANTI_ALIAS_FLAG);
    private long lastFrame, blinkStart;
    private int flags;
    private final RadialGradient red = new RadialGradient(0,0,1,0xfffe4628,0x00fa1620,Shader.TileMode.CLAMP);
    private final RadialGradient amber = new RadialGradient(0,0,1,0xffffee86,0x00ff9200,Shader.TileMode.CLAMP);
    private final RadialGradient white = new RadialGradient(0,0,1,0xffefffff,0x00d8ffff,Shader.TileMode.CLAMP);

    void speed(int kmh) { motion.speed(kmh); }

    void step(long now, int next) {
        if ((flags & JadeSignal.BOTH) != (next & JadeSignal.BOTH)) blinkStart = now;
        flags = next;
        lastFrame = now;
        motion.step(now,flags);
    }

    boolean animating() { return motion.needsFrame(flags); }

    int lampDelay() {
        if ((flags & JadeSignal.BOTH) == 0) return 0;
        return 360 - (int)((lastFrame-blinkStart)%360);
    }

    void pause() {
        motion.pause();
        flags = 0;
    }

    private void glow(Canvas c,Shader shader,float x,float y,float w,float h) {
        c.save(); c.translate(x,y); c.scale(w,h);
        brush.setShader(shader); c.drawCircle(0,0,1,brush); brush.setShader(null);
        c.restore();
    }

    void draw(Canvas c) {
        wheels.draw(c,motion.angle());
        int lit = ((lastFrame-blinkStart)/360)%2==0 ? flags & JadeSignal.BOTH : 0;
        boolean braking = (flags & JadeSignal.STOPPED)!=0;
        boolean reversing = (flags & JadeSignal.REVERSE)!=0;
        if (braking) {
            glow(c,red,163,427,48,20);
            glow(c,red,427,425,54,19);
            glow(c,red,496,421,55,20);
        }
        if (reversing) {
            glow(c,white,169,437,29,10);
            glow(c,white,429,434,42,10);
        }
        if ((lit & JadeSignal.LEFT)!=0) glow(c,amber,163,427,48,19);
        if ((lit & JadeSignal.RIGHT)!=0) {
            glow(c,amber,427,425,47,17);
            glow(c,amber,496,421,46,18);
        }
        rear.signals(c,brush,braking,reversing,lit);
    }
}
