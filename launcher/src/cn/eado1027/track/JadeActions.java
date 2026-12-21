package cn.eado1027.track;

import android.app.AlertDialog;
import android.graphics.*;
import android.graphics.drawable.*;
import android.text.TextUtils;
import android.view.Gravity;
import android.widget.TextView;

/** Consistent, focusable actions for sheet headings and platform dialog buttons. */
final class JadeActions {
    static void buttons(AlertDialog dialog,boolean night) {
        for (int id : new int[]{AlertDialog.BUTTON_NEGATIVE,AlertDialog.BUTTON_POSITIVE}) {
            TextView button=dialog.getButton(id);
            if (button==null) continue;
            String label=button.getText().toString();
            if ("返回".equals(label) || "取消".equals(label) || "完成".equals(label) || "保存".equals(label))
                style(button,night,"完成".equals(label) || "保存".equals(label));
        }
    }

    static void style(TextView button,boolean night,boolean primary) {
        float d=button.getResources().getDisplayMetrics().density;
        int fg=primary ? night?0xff09222d:Color.WHITE : night?0xffc6e9ee:0xff00563f;
        int base=primary ? night?CockpitTheme.accent(true):0xff006b54 : night?0xff213f53:0xffd5eee5;
        int down=primary ? night?0xff4fbea9:0xff004c39 : night?0xff31566c:0xffa9dfcc;
        StateListDrawable bg = new StateListDrawable();
        for (int state : new int[]{android.R.attr.state_pressed,android.R.attr.state_focused,0}) {
            GradientDrawable chip=new GradientDrawable();
            chip.setColor(state==0?base:down);
            chip.setCornerRadius(21*d);
            if (state==android.R.attr.state_focused) chip.setStroke(Math.max(1,Math.round(2*d)),fg);
            bg.addState(state==0 ? new int[0] : new int[]{state},new InsetDrawable(chip,Math.round(3*d),Math.round(4*d),Math.round(3*d),Math.round(4*d)));
        }
        button.setBackground(bg);
        button.setSingleLine();
        button.setEllipsize(TextUtils.TruncateAt.END);
        button.setTextColor(fg);
        button.setTextSize(DesktopFullscreen.hasVehicleBar()?18:15);
        button.setTypeface(Typeface.DEFAULT_BOLD);
        button.setGravity(Gravity.CENTER);
        button.setIncludeFontPadding(false);
        button.setPadding(Math.round(10*d),0,Math.round(10*d),0);
        boolean back="返回".contentEquals(button.getText());
        if (back || primary) {
            Drawable icon = new Mark(fg,back);
            int edge=Math.round(17*d);
            icon.setBounds(0,0,edge,edge);
            button.setCompoundDrawablePadding(Math.round(3*d));
            button.setCompoundDrawables(icon,null,null,null);
        }
        button.setMinimumWidth(Math.round(84*d));
        button.setMinimumHeight(Math.round(44*d));
    }

    private static final class Mark extends Drawable {
        private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        Mark(int tint,boolean back) {
            line.setColor(tint); line.setStyle(Paint.Style.STROKE); line.setStrokeWidth(2.2f);
            line.setStrokeCap(Paint.Cap.ROUND); line.setStrokeJoin(Paint.Join.ROUND);
            if (back) { path.moveTo(9,3); path.lineTo(3,9); path.lineTo(9,15);
                path.moveTo(3,9); path.lineTo(16,9); }
            else { path.moveTo(2,9); path.lineTo(7,14); path.lineTo(16,4); }
        }
        @Override public void draw(Canvas c) {
            c.save(); c.translate(getBounds().left,getBounds().top);
            c.scale(getBounds().width()/18f,getBounds().height()/18f);
            c.drawPath(path,line); c.restore();
        }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
        @Override public void setAlpha(int a) { line.setAlpha(a); invalidateSelf(); }
        @Override public void setColorFilter(ColorFilter f) { line.setColorFilter(f); invalidateSelf(); }
    }
}
