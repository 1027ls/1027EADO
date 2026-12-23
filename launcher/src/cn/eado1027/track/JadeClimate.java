package cn.eado1027.track;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.View;

/** Passive HVAC indicator. It has no gesture handler, polling loop or command channel. */
final class JadeClimate extends View {
    private final Paint ink = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
    private final RectF rect = new RectF();
    private CarState.Climate reading;
    private boolean night;

    JadeClimate(Context context) {
        super(context);
        ink.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        ink.setTextAlign(Paint.Align.CENTER);
        ink.setStrokeCap(Paint.Cap.ROUND);
        display(CarState.Climate.EMPTY);
    }

    void display(CarState.Climate next) {
        if (reading == next) return;
        reading = next;
        setContentDescription(next.automatic ? "自动模式，" + next.description : next.description);
        invalidate();
    }

    void setNight(boolean value) {
        if (night == value) return;
        night = value;
        invalidate();
    }

    @Override protected void onDraw(Canvas c) {
        float scale = Math.min(getWidth()/310f, getHeight()/60f);
        if (scale <= 0) return;
        int save = c.save();
        c.translate(getWidth()*.5f,getHeight()*.5f);
        c.scale(scale,scale);
        boolean off = Boolean.FALSE.equals(reading.enabled);
        boolean on = Boolean.TRUE.equals(reading.enabled);
        int accent = night ? 0xff72e8cd : 0xff007359;
        int text = night ? 0xffe2f3f5 : 0xff123e35;
        int muted = night ? 0xffb1c2ca : 0xff526862;
        ink.setColor(night ? 0xf216303c : 0xeff4fcf9);
        rect.set(-154,-27,154,27);
        c.drawRoundRect(rect,27,27,ink);
        if (off) {
            snow(c,-59,muted);
            label(c,"空调关闭",22,26,muted);
        } else {
            if (reading.blowing()) {
                fan(c,-128,accent);
                label(c,"送风",-92,19,accent);
            } else {
                snow(c,-128,on ? accent : muted);
                if (on && reading.automatic) label(c,"自动",-92,19,accent);
                else label(c,on ? "开" : "—",-94,24,on ? accent : muted);
            }
            label(c,reading.temperatureText,-21,30,reading.setPoint == null ? muted : text);
            ink.setColor(night ? 0x5576b4c3 : 0x40396959);
            c.drawRect(39,-13,41,13,ink);
            fan(c,69,on ? accent : muted);
            label(c,reading.fanText,114,25,reading.fan == null ? muted : text);
        }
        c.restoreToCount(save);
    }

    private void label(Canvas c, String text, float x, float size, int color) {
        ink.setColor(color);
        ink.setTextSize(size);
        c.drawText(text,x,-(ink.ascent()+ink.descent())*.5f,ink);
    }

    private void snow(Canvas c,float x,int color) {
        int save = c.save();
        c.translate(x,0);
        ink.setColor(color);
        ink.setStrokeWidth(2.5f);
        for (int i=0; i<6; i++) {
            c.drawLine(0,0,0,-13,ink);
            c.drawLine(0,-8,4,-11,ink);
            c.rotate(60);
        }
        c.restoreToCount(save);
    }

    private void fan(Canvas c,float x,int color) {
        int save = c.save();
        c.translate(x,0);
        ink.setColor(color);
        c.drawCircle(0,0,2.6f,ink);
        rect.set(-2,-14,7,-4);
        for (int i=0; i<4; i++) {
            c.drawOval(rect,ink);
            c.rotate(90);
        }
        c.restoreToCount(save);
    }
}
