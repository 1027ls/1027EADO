package cn.eado1027.track;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.*;
import android.os.Build;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;

/** A passive caption. It stays with the launcher unless the map uses its own window. */
final class CarEventFlashView extends FrameLayout {
    private final Notice notice;
    private final LayoutParams size = new LayoutParams(1,1,Gravity.CENTER);
    private final WindowManager windows;
    private final Runnable hide = this::clear;
    private final Runnable fade;
    private boolean separate;

    CarEventFlashView(Context context) {
        super(context);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        windows = (WindowManager) context.getApplicationContext().getSystemService(Context.WINDOW_SERVICE);
        notice = new Notice(context);
        notice.setVisibility(GONE);
        addView(notice,size);
        fade = () -> notice.animate().alpha(0f).setDuration(160).start();
    }

    void show(Events.Event event, String text, boolean night, boolean aboveMap,
              int leftWidth, boolean reserveCenter) {
        if (TextUtils.isEmpty(text) || getWidth()<=0 || getHeight()<=0) { clear(); return; }
        removeCallbacks(hide);
        removeCallbacks(fade);
        notice.animate().cancel();
        notice.setAlpha(1f);
        size.gravity = Gravity.CENTER;
        size.leftMargin = size.topMargin = 0;
        if (!reserveCenter) notice.bind(event,text,night,getWidth(),getHeight(),size);
        if (aboveMap && !reserveCenter) showAboveMap();
        else restoreInline();
        if (!separate) {
            // A normal view cannot draw over Amap's external window. Fit even
            // custom phrases to the safe panel when overlay access is absent.
            if (aboveMap) {
                int lane = leftWidth > 0 ? Math.min(leftWidth, getWidth()) : getWidth()/2;
                notice.bind(event,text,night,lane,getHeight(),size);
                size.gravity = Gravity.LEFT | (reserveCenter ? Gravity.TOP : Gravity.CENTER_VERTICAL);
                size.leftMargin = Math.max(0, (lane - size.width)/2);
                if (reserveCenter) size.topMargin = getHeight()/16;
            }
            notice.setLayoutParams(size);
        }
        notice.setVisibility(VISIBLE);
        notice.pulse.cancel();
        notice.phase = 0;
        notice.invalidate();
        notice.pulse.start();
        int hold = EventCaption.duration(text.codePointCount(0,text.length()));
        postDelayed(fade,hold-160);
        postDelayed(hide,hold);
    }

    void clear() {
        removeCallbacks(hide);
        removeCallbacks(fade);
        notice.animate().cancel();
        notice.pulse.cancel();
        notice.setVisibility(GONE);
        restoreInline();
    }

    @Override protected void onDetachedFromWindow() {
        clear();
        super.onDetachedFromWindow();
    }

    private void showAboveMap() {
        if (windows == null || Build.VERSION.SDK_INT < 26
                || !DesktopReturnBallService.hasPermission(getContext())) { restoreInline(); return; }
        if (separate) {
            WindowManager.LayoutParams lp = (WindowManager.LayoutParams)notice.getLayoutParams();
            if (lp.width == size.width && lp.height == size.height) return;
            lp.width = size.width;
            lp.height = size.height;
            try { windows.updateViewLayout(notice,lp); }
            catch (RuntimeException unavailable) { restoreInline(); }
            return;
        }
        WindowManager.LayoutParams params = new WindowManager.LayoutParams(
                size.width,size.height,WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN, PixelFormat.TRANSLUCENT);
        params.gravity = Gravity.CENTER;
        params.alpha = .78f;
        params.setTitle("1027EADO event notice");
        removeView(notice);
        try {
            windows.addView(notice,params);
            separate = true;
        } catch (RuntimeException unavailable) { addView(notice,size); }
    }

    private void restoreInline() {
        if (!separate) return;
        windows.removeViewImmediate(notice);
        separate = false;
        addView(notice,size);
    }

    private static final class Notice extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final TextPaint type = new TextPaint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
        private final RectF bounds = new RectF();
        private final Path path = new Path();
        private final ValueAnimator pulse = ValueAnimator.ofFloat(0f,1f);
        private EventCaption.Mark mark;
        private String gear;
        private StaticLayout lines;
        private Shader surface;
        private int accent;
        private float phase, unit;

        Notice(Context context) {
            super(context);
            type.setTypeface(Typeface.create("sans-serif-medium",Typeface.BOLD));
            paint.setTypeface(Typeface.DEFAULT_BOLD);
            paint.setTextAlign(Paint.Align.CENTER);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);
            pulse.setDuration(1050);
            pulse.setInterpolator(new android.view.animation.LinearInterpolator());
            pulse.addUpdateListener(a -> {
                phase = (float)a.getAnimatedValue();
                invalidate();
            });
        }

        private StaticLayout layoutText(String value,int width) {
            return new StaticLayout(value,type,width, Layout.Alignment.ALIGN_CENTER,1.02f,0,false);
        }

        void bind(Events.Event e,String text,boolean night,int w,int h,LayoutParams out) {
            mark = EventCaption.mark(e);
            gear = mark == EventCaption.Mark.GEAR ? e.key.substring(5).toUpperCase(java.util.Locale.ROOT) : "";
            accent = EventCaption.caution(e) ? 0xffffc671 : night ? CockpitTheme.accent(true) : 0xff8ff3ce;
            unit = EventCaption.font(w,h,getResources().getConfiguration().fontScale);
            type.setColor(night ? CockpitTheme.foreground(true) : 0xfff7fffc);
            type.setTextSize(unit);
            // Keep both lanes clear outside the notice; reduce type only for a long custom phrase.
            int limit = Math.max(1,Math.round(w*.70f - 4.45f*unit));
            String value = text.replace('\n',' ').replace('\r',' ');
            int natural = (int)Math.ceil(type.measureText(value)) + 3;
            int width = Math.max(1,Math.min(limit,Math.max(Math.round(unit*2.6f),natural)));
            lines = layoutText(value,width);
            if (lines.getLineCount()>1) {
                if (lines.getLineCount()>2) {
                    type.setTextSize(unit*.84f);
                    lines = layoutText(value,width);
                }
                if (lines.getLineCount()==2) {
                    int target = Math.min(width,(int)Math.ceil(type.measureText(value)*.54f + unit));
                    StaticLayout balanced = layoutText(value,target);
                    if (balanced.getLineCount()==2) lines = balanced;
                } else if (lines.getLineCount()>3) {
                    int start = lines.getLineStart(2);
                    CharSequence tail = TextUtils.ellipsize(value.substring(start),type,width-1,TextUtils.TruncateAt.END);
                    lines = layoutText(value.substring(0,start)+tail,width);
                }
            }
            out.width = lines.getWidth() + Math.round(4.45f*unit);
            out.height = Math.round(Math.max(2.95f*unit,lines.getHeight()+1.24f*unit));
            surface = new LinearGradient(0,0,out.width,out.height,night ? 0xff193747 : 0xff075746,
                    night ? 0xff091827 : 0xff032f2a, Shader.TileMode.CLAMP);
        }

        @Override protected void onDraw(Canvas c) {
            if (lines == null) return;
            float u = unit, w = getWidth(), y = getHeight()*.5f;
            float glow = (1-phase)*(1-phase);
            float r = Math.min(y-.24f*u,1.24f*u);
            bounds.set(.20f*u,.16f*u,w-.20f*u,getHeight()-.25f*u);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(0x33001d18);
            c.save(); c.translate(0,.10f*u);
            c.drawRoundRect(bounds,r,r,paint); c.restore();
            paint.setColor(Color.WHITE);
            paint.setShader(surface);
            c.drawRoundRect(bounds,r,r,paint);
            paint.setShader(null);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(Math.max(1,u*(.028f+.045f*glow)));
            paint.setColor(accent);
            paint.setAlpha((int)(100+145*glow));
            c.drawRoundRect(bounds,r,r,paint);

            c.save();
            c.translate(1.59f*u,y-.04f*u);
            c.scale(u,u);
            paint.setColor(accent);
            paint.setStyle(Paint.Style.FILL);
            paint.setAlpha((int)(28+55*glow));
            c.drawCircle(0,0,1.02f+.12f*glow,paint);
            paint.setAlpha(255);
            c.drawCircle(0,0,.86f,paint);
            drawMark(c);
            c.restore();
            c.save();
            c.translate(2.99f*u,y-.04f*u-lines.getHeight()*.5f);
            lines.draw(c);
            c.restore();
            paint.setStyle(Paint.Style.STROKE);
            paint.setColor(accent);
            paint.setStrokeWidth(.092f*u);
            for (int i=-2;i<=2;i++) {
                float x = w-(.96f-i*.16f)*u;
                float half = u*(.39f-.131f*Math.abs(i))*(1+.36f*(1-phase)*(float)Math.sin(phase*15+i*1.7f));
                c.drawLine(x,y-.04f*u-half,x,y-.04f*u+half,paint);
            }
        }

        // All marks are drawn in a unit circle, independent of the system emoji font.
        private void drawMark(Canvas c) {
            paint.setColor(0xff053a32);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(.104f);
            path.rewind();
            switch (mark) {
                case POWER:
                    bounds.set(-.426f,-.375f,.426f,.477f);
                    c.drawArc(bounds,-53,286,false,paint);
                    c.drawLine(0,-.49f,0,.014f,paint);
                    break;
                case GEAR:
                    paint.setStyle(Paint.Style.FILL);
                    paint.setTextSize(1.12f * unit);
                    c.scale(1/unit,1/unit);
                    c.drawText(gear,0,-(paint.ascent()+paint.descent())*.5f,paint);
                    break;
                case RIGHT: case LEFT:
                    if (mark==EventCaption.Mark.LEFT) c.scale(-1,1);
                    path.moveTo(-.5f,-.15f); path.lineTo(.02f,-.15f); path.lineTo(.02f,-.46f);
                    path.lineTo(.54f,0); path.lineTo(.02f,.46f); path.lineTo(.02f,.15f);
                    path.lineTo(-.5f,.15f); path.close();
                    paint.setStyle(Paint.Style.FILL); c.drawPath(path,paint);
                    break;
                case HAZARD:
                    path.moveTo(0,-.48f); path.lineTo(-.51f,.4f); path.lineTo(.51f,.4f); path.close();
                    c.drawPath(path,paint); c.scale(.45f,.45f); c.translate(0,.12f); c.drawPath(path,paint);
                    break;
                case LIGHT:
                    bounds.set(-.025f,-.36f,.49f,.36f);
                    c.drawRoundRect(bounds,.195f,.195f,paint);
                    for (int i=-1;i<=1;i++) c.drawLine(-.51f,.23f*i+.055f,-.22f,.23f*i,paint);
                    break;
                case TEMPERATURE:
                    bounds.set(-.24f,-.47f,.035f,.23f);
                    c.drawRoundRect(bounds,.137f,.137f,paint);
                    paint.setStyle(Paint.Style.FILL); c.drawCircle(-.102f,.28f,.237f,paint);
                    c.drawLine(.235f,-.31f,.42f,-.31f,paint); c.drawLine(.235f,-.055f,.34f,-.055f,paint);
                    break;
                case FAN:
                    paint.setStyle(Paint.Style.FILL);
                    path.moveTo(.025f,-.166f); path.cubicTo(.055f,-.64f,.61f,-.51f,.37f,-.27f);
                    path.quadTo(.225f,-.195f,.15f,-.075f); path.close();
                    for(int i=0;i<4;i++) { c.drawPath(path,paint); c.rotate(90); }
                    c.drawCircle(0,0,.113f,paint);
                    break;
                case WINDOW: case DOOR:
                    path.moveTo(-.46f,.4f); path.lineTo(-.46f,-.035f); path.lineTo(-.16f,-.4f);
                    path.lineTo(.43f,-.4f); path.lineTo(.43f,.4f); path.close(); c.drawPath(path,paint);
                    c.drawLine(-.44f,.034f,.42f,.034f,paint);
                    if (mark==EventCaption.Mark.DOOR) c.drawLine(.12f,.211f,.26f,.211f,paint);
                    break;
                case SPEED:
                    bounds.set(-.49f,-.415f,.49f,.565f);
                    c.drawArc(bounds,148,244,false,paint);
                    c.drawLine(-.06f,.16f,.233f,-.161f,paint);
                    paint.setStyle(Paint.Style.FILL); c.drawCircle(-.06f,.16f,.12f,paint);
                    break;
                case RADAR:
                    for (int i=1;i<=3;i++) {
                        float a=i*.26f;
                        bounds.set(-a,.445f-a,a,.445f+a); c.drawArc(bounds,228,84,false,paint);
                    }
                    c.drawPoint(0,.445f,paint);
                    break;
                default:
                    for (int i=-2;i<=2;i++) {
                        float height=.465f-.16f*Math.abs(i);
                        c.drawLine(i*.22f,-height,i*.22f,height,paint);
                    }
            }
        }
    }
}
