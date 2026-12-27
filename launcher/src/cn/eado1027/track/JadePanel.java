package cn.eado1027.track;

import android.app.Activity;
import android.graphics.*;
import android.net.Uri;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.*;
import android.widget.FrameLayout;
import java.io.File;
import java.io.FileOutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Clock, conditions and live trip summary share one width-adaptive stage. */
final class JadePanel extends FrameLayout {
    private static final String WALLPAPER_NAME = "home-wallpaper.jpg";
    private static final String WALLPAPER_PREF = "home-wallpaper-custom";
    private static final String BACKDROP = "jade-backdrop";
    private static final int[] ART = {R.drawable.jade_car, R.drawable.cockpit_mountains,
            R.drawable.card_clock_background, R.drawable.card_music_background};
    private final Activity activity;
    private final AnalogClockView analog;
    private final View timeSwitch, trip, backdropAction, plateAction;
    private final Paint plateInk = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
    private final RectF plateBounds = new RectF();
    private String plate = "";
    private final MusicRhythmView rhythm;
    private final JadeClimate climate;
    private final Engine vehicleEngine;
    private final DriveInstruments instruments;
    private final DriveInstruments.Reading reading=new DriveInstruments.Reading();
    private final DrivePropertyReader reader;
    private CarState.Snapshot liveState;
    private boolean showInstruments;
    private String velocity="—", revs="";
    private final Runnable refreshInstruments=new Runnable() {
        @Override public void run() {
            if (released || liveState==null) return;
            long now=android.os.SystemClock.elapsedRealtime();
            reader.connect();
            // Read the current indicator, never a queued speech snapshot.
            climate.display(vehicleEngine.climateReading());
            int oldSpeed=reading.kmh, oldRpm=reading.rpm;
            JadeSignal gps=TrackService.visualMotion;
            instruments.read(now,gps.gpsKmh(now),gps.gpsAt(),reading);
            if (reading.kmh!=oldSpeed || reading.rpm!=oldRpm) {
                velocity=reading.kmh<0 ? "—" : Integer.toString(reading.kmh);
                revs=reading.rpm<0 ? "" : Integer.toString(reading.rpm);
                if (showInstruments) invalidate();
            }
            car.update(liveState,true,reading);
            postDelayed(this,reading.motion==JadeSignal.MOVING ? 100 : 200);
        }
    };
    private final View ribbon;
    private final TextPaint ink = new TextPaint(Paint.ANTI_ALIAS_FLAG|Paint.FILTER_BITMAP_FLAG);
    private final Typeface medium = Typeface.create("sans-serif-medium", Typeface.NORMAL);
    private final Typeface heavy = Typeface.create("sans-serif-black", Typeface.BOLD);
    private final SimpleDateFormat dayFormat = new SimpleDateFormat("M月d日   EEEE", Locale.CHINA);
    private final SimpleDateFormat hourFormat = new SimpleDateFormat("HH:mm", Locale.CHINA);
    private final RectF dst = new RectF();
    private final Bitmap cloud;
    private Bitmap art;
    private final JadeVehicle car;
    private final JadeStudio lighting = new JadeStudio();
    private final JadeDaylight sunlight = new JadeDaylight();
    private JadeDaylight.Phase phase = JadeDaylight.Phase.UNKNOWN;
    private double latitude = Double.NaN, longitude = Double.NaN;
    private int index;
    private boolean night, digital, blink, active, custom;
    private String date="", time="", weather="", temp="--°C", place="定位中", status="", stats="";
    private final Object wallpaperLock = new Object();
    private volatile int wallpaperGeneration;
    private volatile boolean released;

    JadePanel(Activity context, MusicRhythmView beat, DockRibbonDrawable band, Runnable trips,
              Runnable wallpaper, Runnable userAction, Runnable editPlate) {
        super(context);
        activity = context;
        vehicleEngine=Engine.get(context);
        instruments=vehicleEngine.instruments;
        reader=new DrivePropertyReader(context,instruments);
        refreshDisplayPreference();
        setWillNotDraw(false);
        digital = LauncherPreferences.prefs(context).getBoolean("clock-digital-mode",true);
        index = LauncherPreferences.prefs(context).getInt(BACKDROP,0);
        if (index < 0 || index >= ART.length) index = 0;
        car = new JadeVehicle(this);
        addView(car);
        cloud = BitmapFactory.decodeResource(getResources(), R.drawable.jade_cloud);
        art = index == 0 ? car.image : car.decode(ART[index]);
        rhythm = beat;
        addView(rhythm);
        ribbon = new View(context);
        ribbon.setBackground(band);
        addView(ribbon);
        analog = new AnalogClockView(context);
        analog.setVisibility(digital ? GONE : VISIBLE);
        addView(analog);
        timeSwitch = target("切换时钟", () -> {
            userAction.run();
            digital = !digital;
            LauncherPreferences.prefs(context).edit().putBoolean("clock-digital-mode",digital).apply();
            analog.setVisibility(digital ? GONE : VISIBLE);
            invalidate();
        });
        trip = target("轨迹助手", trips);
        climate = new JadeClimate(context);
        addView(climate);
        backdropAction = new View(context);
        backdropAction.setContentDescription("长按更换背景");
        backdropAction.setOnLongClickListener(v -> { wallpaper.run(); return true; });
        addView(backdropAction);
        plateInk.setTypeface(Typeface.DEFAULT_BOLD);
        plateInk.setTextAlign(Paint.Align.CENTER);
        plateAction = target("设置车模车牌", editPlate);
        reloadPlate();
        loadSavedWallpaper();
        setDate(new Date());
    }

    private View target(String title, Runnable action) {
        View v = new View(activity);
        v.setContentDescription(title);
        v.setOnClickListener(ignored -> action.run());
        addView(v);
        return v;
    }

    void setDate(Date now) {
        phase = sunlight.at(now.getTime(), latitude, longitude);
        date = dayFormat.format(now);
        time = hourFormat.format(now);
        blink = now.getTime()/1000 % 2 == 0;
        analog.setTime(now.getTime());
        String label = time + " " + date + "，切换时钟";
        if (!TextUtils.equals(timeSwitch.getContentDescription(),label)) timeSwitch.setContentDescription(label);
        invalidate();
    }

    void setTrip(String label, boolean on, String data) {
        if (status.equals(label) && stats.equals(data) && active == on) return;
        status = label;
        stats = data;
        active = on;
        trip.setContentDescription("轨迹助手，" + label + " " + data);
        invalidate();
    }

    private boolean locationDisabled() {
        try {
            android.location.LocationManager manager = (android.location.LocationManager)
                    activity.getSystemService(Activity.LOCATION_SERVICE);
            if (manager == null) return false;
            if (android.os.Build.VERSION.SDK_INT >= 28) return !manager.isLocationEnabled();
            return android.provider.Settings.Secure.getInt(activity.getContentResolver(), "location_mode", -1) == 0;
        } catch (RuntimeException unavailable) { return false; }
    }

    void setConditions(LocalConditionsController.State state) {
        if (state == null) return;
        latitude = state.latitude;
        longitude = state.longitude;
        phase = sunlight.at(System.currentTimeMillis(), latitude, longitude);
        temp = state.weatherAvailable ? String.format(Locale.CHINA, "%.0f°C",state.temperatureC) : "--°C";
        weather = state.weatherAvailable ? state.weatherLabel.replace(temp,"").replace("今日","").trim() : "天气";
        place = JadeRoute.place(state.locationLabel, "");
        if (place.isEmpty()) place = state.locationAvailable ? "已定位" : "定位中";
        if (!state.locationAvailable) {
            if (locationDisabled()) place = "系统定位已关闭";
            else if (!Settings.fine(activity)) place = "定位未授权";
        }
        setContentDescription(state.weatherLabel + "，" + place);
        invalidate();
    }

    void reloadPlate() {
        String value = LauncherPreferences.prefs(activity).getString(JadePlate.PREF, "");
        plate = JadePlate.valid(value) ? JadePlate.format(value) : "";
        invalidate();
    }

    private void paintPlate(Canvas c) {
        if (plate.isEmpty()) return;
        int save = c.save();
        c.concat(car.transform);
        c.translate(222,530);
        c.skew(-.135f,.018f);
        boolean green = plate.length() == 9;
        int textColor = green ? 0xff12241b : Color.WHITE;
        plateInk.setStyle(Paint.Style.FILL);
        plateInk.setColor(green ? 0xff89e59b : 0xff0745ac);
        plateBounds.set(0,0,128,45);
        c.drawRoundRect(plateBounds,4,4,plateInk);
        plateInk.setColor(textColor);
        plateInk.setStyle(Paint.Style.STROKE);
        plateInk.setStrokeWidth(1.3f);
        plateBounds.inset(2,2);
        c.drawRoundRect(plateBounds,3,3,plateInk);
        plateInk.setStyle(Paint.Style.FILL);
        plateInk.setTextSize(27);
        plateInk.setTextScaleX(1);
        plateInk.setTextScaleX(116f/plateInk.measureText(plate));
        c.drawText(plate,64,22-(plateInk.ascent()+plateInk.descent())*.5f,plateInk);
        c.restoreToCount(save);
    }

    int backdrop() { return index; }

    void applyNight(boolean value) { night = value; car.setNight(value); car.effectsFloor(!custom && index == 0 && !value);
        analog.applyNight(value); climate.setNight(value);
        rhythm.setAlpha(value ? .82f : 1f); ribbon.setAlpha(value ? .55f : 1f); invalidate(); }

    private void box(View child, float x, float y, float width, float height) {
        int w = Math.max(1,Math.round(getWidth()*width)), h = Math.max(1,Math.round(getHeight()*height));
        int l = Math.round(getWidth()*x), t = Math.round(getHeight()*y);
        child.measure(MeasureSpec.makeMeasureSpec(w,MeasureSpec.EXACTLY),MeasureSpec.makeMeasureSpec(h,MeasureSpec.EXACTLY));
        child.layout(l,t,l+w,t+h);
    }
    @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
        box(analog,.045f,.016f,.42f,.278f);
        box(timeSwitch,0,0,.51f,.31f);
        box(backdropAction,0,.31f,1,.54f);
        box(car,0,0,1,1);
        dst.set(160,476,404,649);
        car.transform.mapRect(dst);
        plateAction.layout(Math.round(dst.left),Math.round(dst.top),Math.round(dst.right),Math.round(dst.bottom));
        box(trip,0,.85f,.33f,.15f);
        box(climate,.34f,.862f,.39f,.124f);
        box(rhythm,.75f,.86f,.22f,.12f);
        box(ribbon,.025f,.991f,.95f,.009f);
    }
    private Shader shade, nightVeil;
    private BitmapShader scene;
    private final Matrix sceneScale = new Matrix();
    private void fitScene(float w, float h) {
        scene = null;
        car.effectsFloor(!custom && index == 0 && !night);
        requestLayout();
        if (art == null || w <= 0 || h <= 0) return;
        boolean studio = !custom && index == 0;
        float ratio = studio ? Math.min(w/art.getWidth(), h*.595f/(art.getHeight()*.39f))
                : Math.max(w/art.getWidth(), h/art.getHeight());
        float dh = art.getHeight()*ratio;
        sceneScale.setScale(ratio,ratio);
        sceneScale.postTranslate((w-art.getWidth()*ratio)*.5f,studio ? h*.57f-dh*.412f : (h-dh)*.5f);
        scene = new BitmapShader(art,Shader.TileMode.CLAMP,Shader.TileMode.CLAMP);
        scene.setLocalMatrix(sceneScale);
    }

    @Override protected void onSizeChanged(int w, int h, int oldW, int oldH) {
        super.onSizeChanged(w,h,oldW,oldH);
        car.fit(w,h);
        fitScene(w,h);
        nightVeil = new LinearGradient(0,0,0,Math.max(1,h),
                new int[]{0xed081523,0xd5091828,0x6b0b1b2c,0x7d091828,0xed0b1926},
                new float[]{0,.23f,.48f,.73f,1},Shader.TileMode.CLAMP);
        shade = new LinearGradient(0,0,0,Math.max(1,h),
                new int[]{0xe600271e,0xb800271e,0x2500271e,0x2800271e,0xe800271e},
                new float[]{0f,.24f,.44f,.76f,1f},Shader.TileMode.CLAMP);
    }

    private void text(Canvas c,String s,float x,float y,float size,float width,int color,Typeface font) {
        ink.setColor(color);
        ink.setTypeface(font);
        ink.setTextSize(size);
        float span = ink.measureText(s);
        if (span > width) ink.setTextSize(size * Math.max(.78f,width/span));
        c.drawText(TextUtils.ellipsize(s,ink,width,TextUtils.TruncateAt.END).toString(),x,y,ink);
    }
    @Override protected void onDraw(Canvas c) {
        float w=getWidth(), h=getHeight(), unit=Math.min(w/830f,h/572f);
        if (unit <= 0) return;
        int save = c.save();
        c.clipRect(0, 0, w, h);
        boolean studio = !custom && index == 0;
        boolean lightText = night || !studio;
        int fg = night ? CockpitTheme.foreground(true) : lightText ? 0xffeffff7 : 0xff002b20;
        int muted = night ? CockpitTheme.secondary(true) : lightText ? 0xffdaefe8 : 0xff204438;
        if (studio && night) {
            lighting.backdrop(c,w,h);
        } else if (scene != null) {
            ink.setShader(scene);
            ink.setAlpha(233);
            c.drawRect(0,0,w,h,ink);
            ink.setShader(null);
        }
        if (night && !studio) {
            ink.setShader(nightVeil); ink.setAlpha(255);
            c.drawRect(0,0,w,h,ink);
            ink.setShader(null);
        }
        if (!studio || night) car.drawBody(c);
        lighting.runningLights(c,car.transform,night);
        paintPlate(c);
        if (!night && !studio) {
            c.drawColor(0x38001916);
            ink.setShader(shade);
            ink.setAlpha(255);
            c.drawRect(0,0,w,h,ink);
            ink.setShader(null);
        }
        if (digital) {
            ink.setTypeface(heavy);
            ink.setTextSize(106*unit);
            float left=.06f*w, baseline=h*.19f;
            String hh=time.substring(0,2);
            ink.setColor(fg);
            c.drawText(hh,left,baseline,ink);
            left+=ink.measureText(hh);
            if (night) ink.setColor(CockpitTheme.accent(true));
            ink.setAlpha(blink ? 255 : 60);
            c.drawText(":",left,baseline,ink);
            ink.setColor(fg);
            c.drawText(time.substring(3),left+ink.measureText(":"),baseline,ink);
            text(c,date,.063f*w,.274f*h,31*unit,.44f*w,night ? muted : fg,medium);
        }
        ink.setColor(night ? 0x384f93ae : lightText ? 0x55ffffff : 0x44002b20);
        c.drawRect(w*.525f,h*.075f,w*.525f+Math.max(1,unit),h*.245f,ink);
        if (weather.equals("晴") && phase != JadeDaylight.Phase.UNKNOWN) {
            if (phase == JadeDaylight.Phase.DAY) lighting.sun(c,.594f*w,.125f*h,28*unit,lightText);
            else lighting.moon(c,.594f*w,.125f*h,28*unit,lightText);
            text(c,weather,.646f*w,.148f*h,32*unit,.068f*w,fg,medium);
        } else if (weather.contains("多云") && cloud != null) {
            float d=124*unit;
            dst.set(.635f*w-d/2,.136f*h-d/2,.635f*w+d/2,.136f*h+d/2);
            ink.setAlpha(255);
            c.drawBitmap(cloud,null,dst,ink);
        } else text(c,weather,.555f*w,.148f*h,32*unit,.15f*w,muted,medium);
        text(c,temp,.72f*w,.15f*h,53*unit,.26f*w,fg,heavy);
        text(c,place,.56f*w,.245f*h,29*unit,.41f*w,night ? muted : fg,medium);
        if (showInstruments) {
            meter(c,velocity,"km/h",.058f*w,.353f*h,unit,lightText);
            if (!revs.isEmpty()) meter(c,revs,"rpm",.739f*w,.353f*h,unit,lightText);
        }
        ink.setColor(active ? night ? 0xff62dcc6 : 0xff00a688 : night ? 0xff7491aa : 0xff87988e);
        c.drawCircle(.073f*w,.928f*h,10*unit,ink);
        ink.setColor(night ? 0xff102333 : lightText ? 0xff0c3b30 : Color.WHITE);
        c.drawCircle(.073f*w,.928f*h,4*unit,ink);
        if (stats.isEmpty()) {
            text(c,status,.098f*w,.947f*h,25*unit,.225f*w,fg,medium);
        } else {
            text(c,status,.098f*w,.912f*h,23*unit,.23f*w,fg,medium);
            text(c,stats,.098f*w,.966f*h,21*unit,.23f*w,muted,medium);
        }
        c.restoreToCount(save);
    }

    private void meter(Canvas c,String number,String label,float left,float middle,float u,boolean dark) {
        float length=label.equals("rpm")?185:166;
        int layer=c.save();
        c.translate(left,middle);
        c.scale(u,u);
        ink.setColor(dark ? 0xe015363b : 0xeaf4fcf9);
        dst.set(0,-29,length,29);
        c.drawRoundRect(dst,29,29,ink);
        ink.setColor(dark ? 0xff70e7cb : 0xff00816a);
        c.drawCircle(15,0,3.5f,ink);
        ink.setTypeface(heavy);
        ink.setTextSize(37);
        ink.setColor(dark ? 0xffedfff9 : 0xff063c33);
        c.drawText(number,24,13,ink);
        ink.setTypeface(medium);
        ink.setTextSize(21);
        ink.setColor(dark ? 0xffb5d8d2 : 0xff35675d);
        c.drawText(label,length-15-ink.measureText(label),10,ink);
        c.restoreToCount(layer);
    }

    String readerStatus() {
        String speed=reading.kmh<0 ? "—" : reading.kmh+" km/h   "+reading.speedAge+" ms 前";
        String rpm=reading.rpm<0 ? "—" : reading.rpm+" rpm   "+reading.rpmAge+" ms 前";
        return "车速  "+speed+"   "+reading.origin()+"\n转速  "+rpm+"   "+reading.revOrigin()
                +"\n制动  "+reading.brakeStatus()+"\n"+reader.status();
    }
    void refreshBelts() { reader.refreshBelts(); }
    void refreshDisplayPreference() {
        showInstruments=LauncherPreferences.prefs(activity).getBoolean(DriveInstruments.SHOW,true);
        invalidate();
    }
    void selectBackdrop(int choice) {
        ++wallpaperGeneration;
        index = choice;
        custom = false;
        LauncherPreferences.prefs(activity).edit().putInt(BACKDROP,index).putBoolean(WALLPAPER_PREF,false).apply();
        art = index == 0 ? car.image : car.decode(ART[index]);
        fitScene(getWidth(),getHeight());
        invalidate();
    }
    // A queued announcement may carry an earlier snapshot. Only the live status tick
    // and page resume refresh the readout; wheel/light events still animate immediately.
    void vehicleEvent(CarState.Snapshot state) {
        if (!released && liveState!=null && state!=null) {
            liveState=state;
            car.update(state,true,reading);
        }
    }
    void vehicleState(CarState.Snapshot state) {
        if (released) return;
        if (state!=null && liveState==null) {
            liveState=state;
            reader.start();
            refreshInstruments.run();
        } else vehicleEvent(state);
        if (state == null) climate.display(CarState.Climate.EMPTY);
    }
    void pauseVehicle() {
        liveState=null;
        removeCallbacks(refreshInstruments);
        reader.stop();
        car.stop();
    }
    void release() { released = true; ++wallpaperGeneration; pauseVehicle(); }
    void loadWallpaper(Uri uri, boolean persist) {
        if (released || uri == null) return;
        final int generation = ++wallpaperGeneration;
        new Thread(() -> {
            synchronized (wallpaperLock) {
            if (released || generation != wallpaperGeneration) return;
            Bitmap decoded = HomeAmbientDrawable.decodeWallpaper(activity, uri);
            boolean saved = !persist;
            if (decoded != null && persist && generation == wallpaperGeneration) {
                File temporary = new File(activity.getFilesDir(), WALLPAPER_NAME + ".tmp");
                File destination = new File(activity.getFilesDir(), WALLPAPER_NAME);
                try (FileOutputStream output = new FileOutputStream(temporary)) {
                    saved = decoded.compress(Bitmap.CompressFormat.JPEG, 91, output);
                    output.flush();
                    if (saved) saved = generation == wallpaperGeneration && temporary.renameTo(destination);
                } catch (Exception failure) { saved = false; }
                if (saved) LauncherPreferences.prefs(activity).edit().putBoolean(WALLPAPER_PREF, true).commit();
                else temporary.delete();
            }
            final Bitmap image = decoded;
            final boolean persisted = saved;
            post(() -> {
                if (released || generation != wallpaperGeneration || activity.isDestroyed()) {
                    if (image != null && !image.isRecycled()) image.recycle();
                    return;
                }
                if (image == null || !persisted) {
                    if (image != null && !image.isRecycled()) image.recycle();
                    if (persist) android.widget.Toast.makeText(activity, "背景图片读取失败，请换一张图片", android.widget.Toast.LENGTH_SHORT).show();
                    return;
                }
                art = image; custom = true; fitScene(getWidth(),getHeight()); invalidate();
                if (persist) android.widget.Toast.makeText(activity, "背景已更换", android.widget.Toast.LENGTH_SHORT).show();
            });
            }
        }, "jade-wallpaper").start();
    }

    private void loadSavedWallpaper() {
        if (!LauncherPreferences.prefs(activity).getBoolean(WALLPAPER_PREF, false)) return;
        File saved = new File(activity.getFilesDir(), WALLPAPER_NAME);
        if (saved.isFile() && saved.length() > 0) loadWallpaper(Uri.fromFile(saved), false);
    }
}
