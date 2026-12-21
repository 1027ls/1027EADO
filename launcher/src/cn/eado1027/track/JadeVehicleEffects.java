package cn.eado1027.track;

import android.graphics.*;

/** Shared wheel and lamp layer, in the fixed coordinate space of the car artwork. */
final class JadeVehicleEffects {
    final JadeWheels wheels = new JadeWheels();
    private final JadeWheelMotion motion = new JadeWheelMotion();
    private final Paint brush = new Paint(Paint.ANTI_ALIAS_FLAG);
    private long lastFrame, blinkStart;
    private int flags;
    private final RadialGradient red = new RadialGradient(0,0,1,0xfffe4628,0x00fa1620,Shader.TileMode.CLAMP);
    private final RadialGradient amber = new RadialGradient(0,0,1,0xffffee86,0x00ff9200,Shader.TileMode.CLAMP);
    private final RadialGradient white = new RadialGradient(0,0,1,0xffefffff,0x00d8ffff,Shader.TileMode.CLAMP);

    void step(long now, int next) {
        if ((flags & JadeSignal.BOTH) != (next & JadeSignal.BOTH)) blinkStart = now;
        flags = next;
        lastFrame = now;
        motion.step(now,flags);
    }

    int delay(int interval) {
        if (motion.needsFrame(flags)) return interval;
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
    }
}
