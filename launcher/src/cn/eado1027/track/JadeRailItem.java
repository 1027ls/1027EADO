package cn.eado1027.track;

import android.content.Context;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.view.View;

/** The whole row remains the hit target, including the margin around the active tile. */
final class JadeRailItem extends View {
    private final Paint ink = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF tile = new RectF();
    private final Path icon = new Path();
    private final String label;
    private final boolean selected, divider;
    private boolean night;
    private int accent, primary, foreground, secondary;
    private LinearGradient fill;
    private int palette = -1;

    JadeRailItem(Context context, String kind, String title) {
        super(context);
        label = title;
        selected = "home".equals(kind);
        divider = "original".equals(kind);
        setFocusable(true);
        setContentDescription(title);
        ink.setTextAlign(Paint.Align.CENTER);
        ink.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        makeIcon(kind);
        setPalette(false, 0);
    }

    static GradientDrawable background(boolean night, int theme) {
        int[] stops = night ? new int[]{0xff122b36,0xff0b1c28,0xff101f2d}
                : theme==1 ? new int[]{0xfff8e7dc,0xfffcf5ee,0xfff9eee6}
                : theme==2 ? new int[]{0xffd6ebe9,0xffeef8f7,0xffe2f1ed}
                : theme==3 ? new int[]{0xfff1e6cd,0xfffaf6e9,0xfff3ecdf}
                : new int[]{0xffd2eee5,0xfff1f8f3,0xffe1efe8};
        return new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,stops);
    }

    void setPalette(boolean dark, int theme) {
        if (night==dark && palette==theme) return;
        palette=theme;
        night=dark;
        primary=dark ? 0xffcae4e7 : theme==1 ? 0xff623c36 : theme==3 ? 0xff473720 : 0xff123f38;
        secondary=dark ? 0xff82aaaf : theme==1 ? 0xff94584a : theme==3 ? 0xff796338 : 0xff36675d;
        accent=dark ? 0xff65e1c3 : theme==1 ? 0xffa44f3b : theme==3 ? 0xff886225 : 0xff00765e;
        foreground=dark ? 0xff032e2b : Color.WHITE;
        if (selected) {
            int top=dark ? 0xff9ff6dc : theme==1 ? 0xffbd6551 : theme==3 ? 0xffa27832 : 0xff09876b;
            fill=new LinearGradient(0,-49,0,49,top,accent,Shader.TileMode.CLAMP);
        }
        invalidate();
    }

    @Override protected void drawableStateChanged() { super.drawableStateChanged(); invalidate(); }

    @Override protected void onDraw(Canvas c) {
        float u=Math.min(getWidth()/112f,getHeight()/112f);
        if (u<=0) return;
        final boolean down=isPressed(), focus=isFocused() && !isInTouchMode();
        int save=c.save();
        c.translate(getWidth()*.5f,getHeight()*.5f);
        c.scale(u,u);
        if (divider) {
            ink.setColor(night ? 0x3195d4c6 : 0x262b594f);
            c.drawRect(-34,-getHeight()*.5f/u,34,-getHeight()*.5f/u+1.5f,ink);
        }
        if (down) c.scale(.94f,.94f);
        if (selected || down || focus) {
            tile.set(-49,-49,49,49);
            if (selected) {
                if (!night) {
                    ink.setColor(0x1900493b);
                    tile.offset(0,3);
                    c.drawRoundRect(tile,25,25,ink);
                    tile.offset(0,-3);
                }
                ink.setShader(fill);
                ink.setAlpha(down ? 210 : 255);
            } else ink.setColor(night ? 0xff214550 : 0x22037961);
            c.drawRoundRect(tile,25,25,ink);
            ink.setShader(null);
            if (focus) {
                ink.setColor(selected ? foreground : accent);
                ink.setStyle(Paint.Style.STROKE);
                ink.setStrokeWidth(2.5f);
                tile.inset(3,3);
                c.drawRoundRect(tile,22,22,ink);
                ink.setStyle(Paint.Style.FILL);
            }
        }
        ink.setColor(selected ? foreground : primary);
        c.translate(0,-16);
        c.drawPath(icon,ink);
        ink.setColor(selected ? foreground : secondary);
        ink.setTextSize(24);
        c.drawText(label,0,51,ink);
        c.restoreToCount(save);
    }

    // Solid, optically centred silhouettes on one 48-unit grid. Cutouts stay
    // transparent on all wallpapers and each path is built once per item.
    private void makeIcon(String kind) {
        icon.setFillType(Path.FillType.EVEN_ODD);
        if ("home".equals(kind)) {
            icon.moveTo(-22,-3); icon.lineTo(-3,-20); icon.quadTo(0,-23,3,-20);
            icon.lineTo(22,-3); icon.quadTo(25,1,21,2); icon.lineTo(18,2);
            icon.lineTo(18,16); icon.quadTo(18,20,14,20); icon.lineTo(6,20);
            icon.lineTo(6,7); icon.quadTo(6,4,3,4); icon.lineTo(-3,4);
            icon.quadTo(-6,4,-6,7); icon.lineTo(-6,20); icon.lineTo(-14,20);
            icon.quadTo(-18,20,-18,16); icon.lineTo(-18,2); icon.lineTo(-21,2);
            icon.quadTo(-25,1,-22,-3); icon.close();
        } else if ("map".equals(kind)) {
            icon.moveTo(-21,-4); icon.lineTo(18,-21); icon.quadTo(23,-23,21,-17);
            icon.lineTo(4,21); icon.quadTo(1,25,-1,20); icon.lineTo(-5,5);
            icon.lineTo(-20,1); icon.quadTo(-25,-1,-21,-4); icon.close();
        } else if ("climate".equals(kind)) {
            Path blade=new Path();
            blade.moveTo(-4,-6); blade.cubicTo(-10,-15,-4,-24,7,-22);
            blade.cubicTo(13,-21,14,-16,10,-13); blade.quadTo(5,-10,4,-6);
            blade.quadTo(0,-8,-4,-6); blade.close();
            Matrix rotation=new Matrix();
            for(int i=0;i<5;i++) {
                rotation.setRotate(i*72);
                icon.addPath(blade,rotation);
            }
            icon.addCircle(0,0,4.5f,Path.Direction.CW);
        } else if ("entertainment".equals(kind)) {
            icon.moveTo(0,-14); icon.cubicTo(17,-19,20,-12,23,8);
            icon.cubicTo(24,19,16,20,10,13); icon.quadTo(7,9,4,9);
            icon.lineTo(-4,9); icon.quadTo(-7,9,-10,13);
            icon.cubicTo(-16,20,-24,19,-23,8); icon.cubicTo(-20,-12,-17,-19,0,-14);
            icon.close();
            icon.moveTo(-12,-7); icon.rLineTo(4,0); icon.rLineTo(0,4); icon.rLineTo(4,0);
            icon.rLineTo(0,4); icon.rLineTo(-4,0); icon.rLineTo(0,4); icon.rLineTo(-4,0);
            icon.rLineTo(0,-4); icon.rLineTo(-4,0); icon.rLineTo(0,-4); icon.rLineTo(4,0); icon.close();
            icon.addCircle(7,2,2.8f,Path.Direction.CW);
            icon.addCircle(13,-4,2.8f,Path.Direction.CW);
        } else if ("original".equals(kind)) {
            box(-22,-17,22,13,5);
            box(-17,-12,17,6,1.5f);
            box(-12,16,12,20,2);
        } else {
            for(int i=0;i<8;i++) {
                for(int j=0;j<4;j++) {
                    double angle=Math.toRadians(i*45+(j==0?-14:j==1?-9:j==2?9:14));
                    int r=j==0 || j==3 ? 17 : 22;
                    float x=r*(float)Math.cos(angle),y=r*(float)Math.sin(angle);
                    if(i==0 && j==0) icon.moveTo(x,y); else icon.lineTo(x,y);
                }
            }
            icon.close();
            icon.addCircle(0,0,8,Path.Direction.CW);
        }
    }

    private void box(float l,float t,float r,float b,float radius) {
        tile.set(l,t,r,b);
        icon.addRoundRect(tile,radius,radius,Path.Direction.CW);
    }
}
