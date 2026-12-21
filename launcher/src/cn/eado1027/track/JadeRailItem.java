package cn.eado1027.track;

import android.content.Context;
import android.graphics.*;
import android.view.View;

/** One scalable touch target per destination, including its label. */
final class JadeRailItem extends View {
    private final UnifiedDockIconDrawable glyph;
    private final Paint ink = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF tile = new RectF();
    private final String label;
    private final boolean selected;
    private boolean night;

    JadeRailItem(Context context, String kind, String title) {
        super(context);
        label = title;
        selected = "home".equals(kind);
        setFocusable(true);
        setContentDescription(title);
        glyph = new UnifiedDockIconDrawable(kind);
        glyph.setColorFilter(new PorterDuffColorFilter(selected ? 0xff00392b : 0xfff3fffa, PorterDuff.Mode.SRC_IN));
        ink.setTextAlign(Paint.Align.CENTER);
        ink.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
    }

    void setNight(boolean value) {
        if (night == value) return;
        night=value;
        int tint = night ? selected ? CockpitTheme.accent(true) : 0xffb8cadb
                : selected ? 0xff00392b : 0xfff3fffa;
        glyph.setColorFilter(new PorterDuffColorFilter(tint, PorterDuff.Mode.SRC_IN));
        invalidate();
    }

    @Override protected void drawableStateChanged() { super.drawableStateChanged(); invalidate(); }

    @Override protected void onDraw(Canvas c) {
        float x = getWidth() / 2f, y = getHeight() / 2f;
        float unit = Math.min(x, y);
        if (night && (selected || isPressed() || isFocused())) {
            ink.setColor(isPressed() || isFocused() ? 0xff275769 : 0xff12343f);
            tile.set(.13f*x, y-.89f*unit, 1.87f*x, y+.89f*unit);
            c.drawRoundRect(tile,unit*.36f,unit*.36f,ink);
            if (selected) {
                ink.setColor(CockpitTheme.accent(true));
                tile.set(0,y-unit*.43f,.065f*unit,y+unit*.43f);
                c.drawRoundRect(tile,unit*.032f,unit*.032f,ink);
            }
        } else if (selected || isPressed() || isFocused()) {
            ink.setColor(isPressed() ? 0x773ecba2 : selected ? 0xff78f3ce : 0x4059d7ad);
            tile.set(x - unit*.76f, y - unit*.81f, x + unit*.76f, y + unit*.22f);
            c.drawRoundRect(tile, unit*.25f, unit*.25f, ink);
        }
        int half = Math.round(unit*.45f), cy = Math.round(y - unit*.29f);
        glyph.setBounds((int)x-half,cy-half,(int)x+half,cy+half);
        glyph.draw(c);
        ink.setColor(night ? (selected ? CockpitTheme.accent(true) : 0xffaec4d5) : selected ? 0xff78f3ce : Color.WHITE);
        ink.setTextSize(unit*.42f);
        c.drawText(label,x,y+unit*.74f,ink);
    }
}
