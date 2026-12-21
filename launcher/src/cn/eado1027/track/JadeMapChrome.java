package cn.eado1027.track;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.graphics.*;
import android.graphics.drawable.Drawable;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.*;
import android.widget.FrameLayout;

/** Controls live inside the map view. They cannot outlive the pager or cover a settings sheet. */
final class JadeMapChrome extends FrameLayout {
    private static final int BANNER=0, EXPAND=1, TOOLS=2, PLUS=3, MINUS=4, CENTER=5, INFO=6, CREDIT=7;
    private final Tile[] tiles = new Tile[8];
    private final TextPaint paint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final RectF bounds = new RectF();
    private final Rect previous = new Rect();
    private final Typeface bold = Typeface.create("sans-serif-medium",Typeface.BOLD);
    private final Typeface normal = Typeface.create("sans-serif-medium",Typeface.NORMAL);
    private final Runnable open;
    private boolean search;
    private String primary = "高德地图", secondary = "", detail = "", fallback = "", road = "";
    private Drawable maneuver;
    private boolean night;
    private Shader edge;
    private float seam;
    private final Rect mapBounds = new Rect();
    void setMapBounds(JadeViewport v) {
        int l = Math.round(v.left), t = Math.round(v.top);
        int r = Math.round(v.left+v.width), b = Math.round(v.top+v.height);
        if (mapBounds.left == l && mapBounds.top == t && mapBounds.right == r && mapBounds.bottom == b) return;
        mapBounds.set(l,t,r,b);
        requestLayout();
        invalidate();
    }

    JadeMapChrome(Context c, Runnable fullMap, AmapMapPreview.ZoomAction zoom, Runnable center) {
        super(c);
        open = fullMap;
        setWillNotDraw(false);
        setClipChildren(false);
        for (int i=0; i<tiles.length; i++) {
            tiles[i] = new Tile(c,i);
            addView(tiles[i]);
        }
        action(BANNER,"高德地图",() -> {
            if (search) {
                try {
                    Intent intent = new Intent(Intent.ACTION_VIEW,
                            Uri.parse("androidauto://searchBase?sourceApplication=1027EADO"))
                            .setPackage(AmapHomeWidget.AMAP_PACKAGE)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    getContext().startActivity(intent);
                    return;
                } catch (android.content.ActivityNotFoundException | SecurityException unavailable) {
                    // Some car releases only export the full map.
                }
            }
            open.run();
        });
        action(EXPAND,"全屏高德",open);
        action(PLUS,"放大地图",() -> zoom.zoom(true));
        action(MINUS,"缩小地图",() -> zoom.zoom(false));
        action(CENTER,"地图归位",center);
        action(INFO,"查看地图",open);
        tiles[CREDIT].setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        tiles[TOOLS].setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        setNight(false);
    }

    private void action(int id, String label, Runnable run) {
        tiles[id].setContentDescription(label);
        tiles[id].setOnClickListener(v -> run.run());
    }

    void setNight(boolean value) {
        night = value;
        gradient(getWidth(),getHeight());
        invalidate();
        for (Tile t : tiles) t.invalidate();
    }
    void setLocation(String location) {
        fallback = location;
        if (maneuver == null) info(JadeRoute.distinctRoad(road,fallback));
    }
    private void info(String value) {
        if (detail.equals(value) && tiles[INFO].getVisibility() == (value.isEmpty()?GONE:VISIBLE)) return;
        detail=value;
        requestLayout();
        tiles[INFO].setVisibility(value.isEmpty()?GONE:VISIBLE);
        tiles[INFO].setContentDescription(value);
        tiles[INFO].invalidate();
    }
    void bind(String street, Drawable turn, String distance, String next,
              String summary, boolean plus, boolean minus) {
        search = turn == null;
        road = street;
        boolean guiding = turn != null;
        if (guiding != (maneuver != null)) requestLayout();
        maneuver = turn;
        primary = guiding ? distance : "搜索目的地";
        secondary = guiding ? next : "";
        tiles[BANNER].setContentDescription(primary + " " + secondary);
        tiles[BANNER].invalidate();
        tiles[PLUS].setEnabled(plus);
        tiles[MINUS].setEnabled(minus);
        info(guiding ? summary : JadeRoute.distinctRoad(road,fallback));
    }

    @Override protected void onSizeChanged(int w,int h,int oldW,int oldH) { gradient(w,h); }
    private void gradient(int w,int h) {
        if (w < 1 || h < 1) return;
        seam=Math.min(w*.048f,h*.064f);
        edge=new LinearGradient(0,0,seam,0,night ?
                new int[]{0xd211342e,0x65173830,0x00173830} : new int[]{0xe0f1f2e9,0x72eff4e9,0x00eff4e9},
                new float[]{0,.45f,1},Shader.TileMode.CLAMP);
    }
    @Override protected void onDraw(Canvas c) {
        paint.setStyle(Paint.Style.FILL);
        paint.setShader(edge); paint.setAlpha(255);
        c.drawRect(0,0,seam,getHeight(),paint);
        paint.setShader(null);
    }
    private void place(int id,int x,int y,int w,int h) {
        Tile tile=tiles[id];
        tile.measure(MeasureSpec.makeMeasureSpec(Math.max(1,w),MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(Math.max(1,h),MeasureSpec.EXACTLY));
        tile.layout(x,y,x+w,y+h);
    }
    @Override protected void onLayout(boolean changed,int l,int t,int r,int b) {
        int w=r-l, h=b-t, side=Math.min(w,h);
        int margin=Math.round(side*.037f), d=Math.max(1,Math.round(side*.115f));
        int left=margin, x=w-margin-d;
        int above=Math.max(0,mapBounds.top);
        int below=Math.max(0,h-mapBounds.bottom);
        int top=h-margin-3*d;
        boolean guide=maneuver != null;
        int headerH=Math.round(d*(guide?1.40f:1.02f));
        int headerY=above>=headerH ? (above-headerH)/2 : Math.max(margin/2,margin-above/2);
        int header=Math.min(x-left-margin,Math.round(side*(guide?.69f:.48f)));
        place(BANNER,left,headerY,header,headerH);
        place(EXPAND,x,headerY+(headerH-d)/2,d,d);
        place(TOOLS,x,top,d,3*d);
        place(PLUS,x,top,d,d);
        place(MINUS,x,top+d,d,d);
        place(CENTER,x,top+2*d,d,d);
        int creditW=(int)(d*1.65f), creditH=(int)(d*.53f);
        int infoH=(int)(d*.87f);
        int space=x-left-margin;
        int infoWidth=guide?space:Math.min(space,Math.max(d*2,(int)(d*(1.12f+.335f*detail.length()))));
        int foot=below>=infoH ? h-(below+infoH)/2 : h-infoH-Math.max(margin/2,margin-below/2);
        place(INFO,left,foot,infoWidth,infoH);
        place(CREDIT,left,(detail.isEmpty()?h-margin:foot-margin/2)-creditH,creditW,creditH);
    }

    private void line(Canvas c,float a,float b,float x,float y) { c.drawLine(a,b,x,y,paint); }
    private void label(Canvas c,String s,float x,float cy,float max,float font,int color,boolean strong) {
        paint.setColor(color);
        paint.setStyle(Paint.Style.FILL);
        paint.setTypeface(strong?bold:normal);
        paint.setTextSize(font);
        float span=paint.measureText(s);
        if (span>max) paint.setTextSize(font*Math.max(.7f,max/span));
        c.drawText(TextUtils.ellipsize(s,paint,Math.max(1,max),TextUtils.TruncateAt.END).toString(),
                x,cy-(paint.ascent()+paint.descent())*.5f,paint);
    }
    private void stroke(float size,int color) {
        paint.setColor(color); paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(size);
        paint.setStrokeCap(Paint.Cap.ROUND); paint.setStrokeJoin(Paint.Join.ROUND);
    }

    private final class Tile extends View {
        final int kind;
        Tile(Context c,int id) { super(c); kind=id; }
        @Override protected void drawableStateChanged() { super.drawableStateChanged(); invalidate(); }
        @Override protected void onDraw(Canvas c) {
            float w=getWidth(),h=getHeight(),d=Math.min(w,h),x=w*.5f,y=h*.5f;
            int fg=night?0xffdbfff3:0xff003d32;
            int surface=night?0xf315352f:0xfafffffb;
            boolean head=kind==BANNER;
            boolean key=kind>=PLUS && kind<=CENTER;
            float radius=kind==EXPAND?d*.5f:d*.26f;
            if (!key || isPressed() || isFocused()) {
                int fill=head?0xfa004e3c:kind==CREDIT?0xbb002f28:surface;
                paint.setColor(isPressed()||isFocused() ? head?0xff09785c:night?0xff266252:0xffc5f3e3 : fill);
                paint.setStyle(Paint.Style.FILL);
                bounds.set(0,0,w,h);
                c.drawRoundRect(bounds,radius,radius,paint);
                if (!key && kind!=CREDIT) {
                    stroke(Math.max(1,d*.014f),night||head?0x55cfede0:0x33095542);
                    bounds.inset(1,1);
                    c.drawRoundRect(bounds,radius,radius,paint);
                }
            }
            if (head) {
                if (maneuver!=null) {
                    maneuver.copyBounds(previous);
                    int edge=(int)(d*.6f);
                    int a=(int)(d*.12f),b=(int)(y-edge*.5f);
                    maneuver.setBounds(a,b,a+edge,b+edge);
                    maneuver.draw(c);
                    maneuver.setBounds(previous);
                    stroke(d*.014f,0x65ffffff);
                    line(c,d*.85f,d*.17f,d*.85f,d*.83f);
                    label(c,primary,d,.31f*h,w-d*1.12f,h*.405f,Color.WHITE,true);
                    label(c,secondary,d,.745f*h,w-d*1.12f,h*.244f,0xffebfff6,false);
                } else {
                    c.save(); c.translate(d*.52f,y);
                    stroke(d*.055f,Color.WHITE);
                    c.drawCircle(-d*.039f,-d*.04f,d*.177f,paint);
                    line(c,d*.098f,d*.102f,d*.24f,d*.245f);
                    c.restore();
                    label(c,primary,d*.99f,y,w-d*1.42f,h*.395f,Color.WHITE,true);
                    stroke(d*.035f,0xbaffffff);
                    line(c,w-d*.41f,y-d*.103f,w-d*.31f,y);
                    line(c,w-d*.31f,y,w-d*.41f,y+d*.103f);
                }
            } else if (kind==INFO) {
                boolean guide=maneuver!=null;
                float margin=d*.26f;
                if (!guide) {
                    stroke(d*.046f,night?0xff76e8c1:0xff008464);
                    c.drawCircle(d*.45f,y-d*.035f,d*.143f,paint);
                    line(c,d*.45f,y+d*.11f,d*.45f,y+d*.212f);
                    margin=d*.8f;
                }
                label(c,detail,margin,y,w-margin-d*.17f,d*(guide?.4f:.364f),fg,true);
            } else if (kind==CREDIT) {
                label(c,"高德地图",d*.32f,y,w-d*.58f,d*.53f,Color.WHITE,false);
            } else if (kind==TOOLS) {
                stroke(Math.max(1,w*.015f),night?0x42ffffff:0x3900261b);
                line(c,w*.15f,w,w*.85f,w); line(c,w*.15f,2*w,w*.85f,2*w);
            } else {
                stroke(d*.049f,isEnabled()?fg:0x66808080);
                if (kind==EXPAND) {
                    for(int i=0;i<4;i++) {
                        line(c,x-d*.197f,y-d*.197f,x-d*.045f,y-d*.197f);
                        line(c,x-d*.197f,y-d*.197f,x-d*.197f,y-d*.045f);
                        c.rotate(90,x,y);
                    }
                } else if (kind==CENTER) {
                    c.drawCircle(x,y,d*.164f,paint);
                    for(int i=0;i<4;i++) { line(c,x,y-d*.252f,x,y-d*.152f); c.rotate(90,x,y); }
                    paint.setStyle(Paint.Style.FILL); c.drawCircle(x,y,d*.057f,paint);
                } else {
                    line(c,x-d*.21f,y,x+d*.21f,y);
                    if(kind==PLUS) line(c,x,y-d*.21f,x,y+d*.21f);
                }
            }
        }
    }
}
