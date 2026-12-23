package cn.eado1027.phone;

import android.Manifest;
import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.location.*;
import android.net.Uri;
import android.os.*;
import android.provider.MediaStore;
import android.text.InputFilter;
import android.text.InputType;
import android.util.Base64;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.List;
import org.json.JSONObject;

/** Vehicle-scoped local tools. Opening either page does not request vehicle data. */
public final class OwnerToolsActivity extends Activity implements LocationListener {
    private static final String STORE = "owner-tools-v1";
    private static final int CAMERA = 11, PHOTO = 12, POSITION = 13, NOTIFY = 14;
    private String scope;
    private SharedPreferences prefs;
    private LinearLayout content;
    private boolean fuel;
    private int surface, ink, muted, accent;
    private EditText garage, floor, spot;
    private TextView position;
    private ImageView preview;
    private CheckBox reminder;
    private Spinner lead;
    private Calendar due;
    private double lat = Double.NaN, lon = Double.NaN;
    private String picture = "";
    private volatile int loadingPhoto;
    private long parkedAt;
    private final Handler main = new Handler(Looper.getMainLooper());
    private LocationManager locating;
    private final Runnable timeout = () -> { stopLocation(); toast("定位超时，可手动记录车位"); };

    @Override public void onCreate(Bundle state) {
        int theme = getSharedPreferences("display",MODE_PRIVATE).getInt("appearance",0);
        boolean dark = theme==2 || theme==0 && (getResources().getConfiguration().uiMode & android.content.res.Configuration.UI_MODE_NIGHT_MASK)
                == android.content.res.Configuration.UI_MODE_NIGHT_YES;
        setTheme(dark ? android.R.style.Theme_Material_NoActionBar : android.R.style.Theme_Material_Light_NoActionBar);
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        scope = currentScope(this);
        if (getIntent().hasExtra("notificationScope") && !scope.equals(getIntent().getStringExtra("notificationScope"))) { finish(); return; }
        if (scope.isEmpty() || state != null && !scope.equals(state.getString("owner"))) { finish(); return; }
        prefs = getSharedPreferences(STORE, MODE_PRIVATE);
        fuel = getIntent().getBooleanExtra("fuel",false);
        surface = dark ? 0xff192838 : Color.WHITE;
        ink = dark ? 0xfff0f6ff : 0xff152d41;
        muted = dark ? 0xffadc1d2 : 0xff536a7d;
        accent = dark ? 0xff97c7ff : 0xff2454d6;
        render();
    }

    static String currentScope(Context context) {
        return AirTargetStore.scope(CloudVehicleClient.getInstance(context).sessionInfo());
    }
    private boolean active() { return !isFinishing() && !isDestroyed() && scope.equals(currentScope(this)); }
    @Override protected void onSaveInstanceState(Bundle state) {
        state.putString("owner",scope); super.onSaveInstanceState(state);
    }
    @Override protected void onResume() { super.onResume(); if (scope == null || !active()) finish(); }
    @Override protected void onStop() { stopLocation(); super.onStop(); }

    private void render() {
        LinearLayout page = column();
        page.setBackgroundColor(surface == Color.WHITE ? 0xffeff4fa : 0xff101923);
        LinearLayout bar = row(page);
        bar.setPadding(dp(12),dp(8),dp(18),dp(8));
        button(bar,"‹ 返回",this::finish);
        TextView title = text(bar, fuel ? "加油账单" : "停车助手",20,ink);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        ScrollView scroll = new ScrollView(this);
        content = column(); content.setPadding(dp(16),0,dp(16),dp(24));
        scroll.addView(content); page.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        setContentView(page);
        if (fuel) ledger(); else parking();
    }

    private void ledger() {
        List<FuelLedger.Entry> list;
        try { list = FuelLedger.read(prefs.getString("fuel."+scope,"[]")); }
        catch (Exception bad) { text(card(),"账单读取失败，原记录已保留。",15,ink); return; }
        FuelLedger summary = new FuelLedger(list);
        LinearLayout box = card();
        text(box,"共 " + list.size() + " 笔  ·  " + summary.liters + " L",14,muted);
        text(box,"¥ " + summary.yuan,28,ink).setTypeface(Typeface.DEFAULT_BOLD);
        if (summary.distance != null) {
            text(box,"最近满油区间   " + summary.distance + " km",14,muted);
            text(box,format(summary.start) + " 至 " + format(summary.end),12,muted);
            text(box,summary.consumption + " L/100 km   ·   " + summary.cost + " 元/km",18,accent);
        } else text(box,"两次加满之间里程须递增且相差至少 30 km，期间补油也计入。",13,muted);
        button(box,"＋ 记一笔",() -> edit(list,null));
        for (int i=list.size()-1;i>=0;i--) {
            FuelLedger.Entry e = list.get(i);
            LinearLayout item = card();
            text(item,format(e.time) + (e.full ? "    已加满" : "    补油"),14,muted);
            text(item,"¥ " + e.yuan + "    " + e.liters + " L",19,ink);
            text(item,e.km + " km    ·    " + e.unitPrice() + " 元/L",14,muted);
            LinearLayout actions = row(item);
            button(actions,"编辑",() -> edit(list,e));
            button(actions,"删除",() -> new AlertDialog.Builder(this).setTitle("删除这笔加油记录？")
                    .setNegativeButton("取消",null).setPositiveButton("删除",(d,w) -> saveLedger(list,e,null)).show());
        }
    }

    private void saveLedger(List<FuelLedger.Entry> list, FuelLedger.Entry old, FuelLedger.Entry fresh) {
        if (!active()) { finish(); return; }
        List<FuelLedger.Entry> copy = new ArrayList<>(list);
        copy.remove(old);
        if (fresh != null) copy.add(fresh);
        try {
            if (!prefs.edit().putString("fuel."+scope,FuelLedger.encode(copy)).commit()) throw new IOException();
            render();
        } catch (Exception failure) { toast("账单保存失败"); }
    }

    private void edit(List<FuelLedger.Entry> list,FuelLedger.Entry old) {
        LinearLayout form = column(); form.setPadding(dp(20),0,dp(20),0);
        Calendar when = Calendar.getInstance();
        if (old != null) when.setTimeInMillis(old.time);
        dateTime(form,when);
        JSONObject cached = CloudVehicleClient.getInstance(this).cachedStatus();
        String odometer = VehicleOperations.text(cached,"totalOdometer");
        EditText km = field(form,"仪表里程（km）",old == null ? odometer : old.km.toPlainString(),true);
        EditText volume = field(form,"加油量（L）",old == null ? "" : old.liters.toPlainString(),true);
        EditText price = field(form,"实付金额（元）",old == null ? "" : old.yuan.toPlainString(),true);
        CheckBox full = new CheckBox(this); full.setText("本次加满"); full.setChecked(old != null && old.full); form.addView(full);
        ScrollView holder = new ScrollView(this); holder.addView(form);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(old == null ? "记一笔" : "编辑加油账单")
                .setView(holder).setPositiveButton("保存",null).setNegativeButton("取消",null).create();
        dialog.show();
        dialog.getButton(-1).setOnClickListener(v -> {
            try {
                if (when.getTimeInMillis() > System.currentTimeMillis()) { toast("加油时间不能晚于现在"); return; }
                FuelLedger.Entry next = new FuelLedger.Entry(when.getTimeInMillis(),value(km),value(volume),value(price),full.isChecked());
                dialog.dismiss(); saveLedger(list,old,next);
            } catch (IllegalArgumentException bad) { toast(bad.getMessage()); }
        });
    }

    private static final int[] MINUTES = {0,5,10,15,30,60};
    private void parking() {
        JSONObject data;
        try { data = new JSONObject(prefs.getString("parking."+scope,"{}")); }
        catch (Exception bad) { text(card(),"车位信息读取失败，原记录已保留。",15,ink); return; }
        LinearLayout info = card();
        long saved = data.optLong("saved");
        parkedAt = saved;
        text(info,saved > 0 ? "停车于 " + format(saved) : "记录车位",18,ink);
        garage = field(info,"停车场",data.optString("garage",""),false);
        floor = field(info,"楼层",data.optString("floor",""),false);
        spot = field(info,"车位号 / 备注",data.optString("spot",""),false);
        lat = data.optDouble("lat",Double.NaN); lon = data.optDouble("lon",Double.NaN);
        position = text(info,"",13,muted); updatePosition();
        LinearLayout actions = row(info);
        button(actions,"当前定位",this::locate);
        button(actions,"地图找车",() -> {
            if (!Double.isFinite(lat)) { toast("请先记录手机定位"); return; }
            MainActivity.openMap(this,new TripStore.Point(lat,lon,System.currentTimeMillis()),"停车位置");
        });
        button(actions,"清除坐标",() -> { stopLocation(); lat = lon = Double.NaN; updatePosition(); });
        LinearLayout photo = card();
        text(photo,"停车照片",16,ink);
        picture = data.optString("image","");
        preview = new ImageView(this); preview.setAdjustViewBounds(true);
        preview.setMaxHeight(dp(250)); preview.setContentDescription("车位照片，点按查看");
        photo.addView(preview,new LinearLayout.LayoutParams(-1,-2));
        showPhoto();
        preview.setOnClickListener(v -> {
            ImageView image = new ImageView(this); image.setAdjustViewBounds(true); image.setImageDrawable(preview.getDrawable());
            new AlertDialog.Builder(this).setView(image).setPositiveButton("完成",null).show();
        });
        LinearLayout photos = row(photo);
        button(photos,"拍照",this::camera);
        button(photos,"选照片",() -> launch(new Intent(Intent.ACTION_GET_CONTENT).setType("image/*").addCategory(Intent.CATEGORY_OPENABLE),PHOTO));
        button(photos,"移除",() -> { picture = ""; showPhoto(); });
        LinearLayout notice = card();
        reminder = new CheckBox(this); reminder.setText("停车到期提醒");
        long now = System.currentTimeMillis();
        reminder.setChecked(data.optLong("fire") > now); notice.addView(reminder);
        due = Calendar.getInstance();
        due.setTimeInMillis(data.optLong("due") > now ? data.optLong("due") : now+7200000L);
        dateTime(notice,due);
        lead = new Spinner(this);
        String[] choices = new String[MINUTES.length];
        for (int i=0;i<choices.length;i++) choices[i] = i==0 ? "到期时" : "提前 " + MINUTES[i] + " 分钟";
        lead.setAdapter(new ArrayAdapter<>(this,android.R.layout.simple_spinner_dropdown_item,choices));
        lead.setSelection(Math.max(0,Math.min(choices.length-1,data.optInt("lead",3))));
        notice.addView(lead,new LinearLayout.LayoutParams(-1,dp(48)));
        button(content,"保存停车信息",this::saveParking);
        if (saved > 0) button(content,"结束停车",() -> new AlertDialog.Builder(this).setTitle("结束停车并清除车位、照片和提醒？")
                .setNegativeButton("取消",null).setPositiveButton("结束停车",(d,w) -> {
                    if (active() && prefs.edit().remove("parking."+scope).commit()) {
                        Reminder.schedule(this,scope,0); finish();
                    }
                }).show());
    }

    private void saveParking() {
        if (!active()) { finish(); return; }
        if (loadingPhoto>0) { toast("正在保存照片，请稍候"); return; }
        if (locating != null) { toast("正在定位，请稍候"); return; }
        if (value(garage).isEmpty() && value(floor).isEmpty() && value(spot).isEmpty() && picture.isEmpty() && !Double.isFinite(lat)) {
            toast("请填写车位、记录定位或添加照片"); return;
        }
        int index = lead.getSelectedItemPosition();
        long fire = reminder.isChecked() ? due.getTimeInMillis() - 60000L*MINUTES[index] : 0;
        if (reminder.isChecked() && fire <= System.currentTimeMillis()) { toast("提醒时间已过，请调整到期时间或提前量"); return; }
        if (reminder.isChecked() && Build.VERSION.SDK_INT >= 33 && !granted(Manifest.permission.POST_NOTIFICATIONS)) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS},NOTIFY); return;
        }
        if (reminder.isChecked() && !getSystemService(NotificationManager.class).areNotificationsEnabled()) {
            toast("通知已关闭，请开启通知或取消提醒"); return;
        }
        try {
            JSONObject value = new JSONObject().put("garage",value(garage)).put("floor",value(floor)).put("spot",value(spot))
                    .put("due",due.getTimeInMillis()).put("fire",fire).put("lead",index).put("image",picture).put("saved",parkedAt>0 ? parkedAt : System.currentTimeMillis());
            if (Double.isFinite(lat)) value.put("lat",lat).put("lon",lon);
            if (!prefs.edit().putString("parking."+scope,value.toString()).commit()) throw new IOException();
            Reminder.schedule(this,scope,fire);
            toast("车位已保存"); finish();
        } catch (Exception bad) { toast("车位或提醒保存失败，请检查"); }
    }

    public static final class Reminder extends BroadcastReceiver {
        private static final String ACTION = "cn.eado1027.phone.PARKING_DUE";
        static void schedule(Context c,String owner,long fire) {
            Intent i = new Intent(c,Reminder.class).setAction(ACTION).setData(Uri.parse("eado-parking://local/"+owner));
            PendingIntent p = PendingIntent.getBroadcast(c,0,i,PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);
            AlarmManager alarm = c.getSystemService(AlarmManager.class);
            alarm.cancel(p);
            c.getSystemService(NotificationManager.class).cancel(owner,1031);
            if (fire > System.currentTimeMillis()) alarm.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,fire,p);
        }
        @Override public void onReceive(Context c,Intent i) {
            SharedPreferences store = c.getSharedPreferences(STORE,MODE_PRIVATE);
            boolean alarm = ACTION.equals(i.getAction());
            for (String key : store.getAll().keySet()) if (key.startsWith("parking.")) {
                String owner = key.substring(8);
                if (alarm && (i.getData()==null || !owner.equals(i.getData().getLastPathSegment()))) continue;
                try {
                    JSONObject record = new JSONObject(store.getString(key,"{}"));
                    long fire = record.optLong("fire");
                    if (fire <= 0) continue;
                    if (fire > System.currentTimeMillis()) { schedule(c,owner,fire); continue; }
                    if (record.optLong("due")+3600000L < System.currentTimeMillis()) continue;
                    if (OwnerNotifications.post(c,owner,1031,"停车提醒","请留意停车到期时间",OwnerToolsActivity.class))
                        store.edit().putString(key,record.put("fire",0).toString()).apply();
                } catch (Exception ignored) { }
            }
        }
    }

    private void updatePosition() {
        position.setText(Double.isFinite(lat) ? String.format(Locale.ROOT,"%.6f, %.6f",lat,lon) : "室内可只记楼层和车位");
    }
    private boolean granted(String permission) { return checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED; }
    private void locate() {
        if (!granted(Manifest.permission.ACCESS_FINE_LOCATION)) {
            requestPermissions(new String[]{Manifest.permission.ACCESS_COARSE_LOCATION,Manifest.permission.ACCESS_FINE_LOCATION},POSITION); return;
        }
        stopLocation();
        try {
            locating = getSystemService(LocationManager.class);
            boolean any = false;
            for (String provider : new String[]{"gps","network"}) if (locating.isProviderEnabled(provider)) {
                locating.requestLocationUpdates(provider,1000,0,this,Looper.getMainLooper()); any = true;
            }
            if (!any) { stopLocation(); toast("请开启手机定位"); return; }
            main.postDelayed(timeout,20000); toast("正在定位…");
        } catch (RuntimeException error) { stopLocation(); toast("定位不可用"); }
    }
    private void stopLocation() {
        main.removeCallbacks(timeout);
        if (locating != null) {
            try { locating.removeUpdates(this); } catch (SecurityException ignored) { }
            locating = null;
        }
    }
    @Override public void onLocationChanged(Location fix) {
        if (locating == null || fix == null || !fix.hasAccuracy() || fix.getAccuracy()>80
                || Math.abs(SystemClock.elapsedRealtimeNanos()-fix.getElapsedRealtimeNanos())>30000000000L) return;
        lat = fix.getLatitude(); lon = fix.getLongitude(); stopLocation(); updatePosition();
        position.append("  ±" + Math.round(fix.getAccuracy()) + " m");
    }
    @Override public void onProviderEnabled(String p) { }
    @Override public void onProviderDisabled(String p) { }
    @Override public void onStatusChanged(String p,int state,Bundle data) { }
    private void camera() {
        if (granted(Manifest.permission.CAMERA)) launch(new Intent(MediaStore.ACTION_IMAGE_CAPTURE),CAMERA);
        else requestPermissions(new String[]{Manifest.permission.CAMERA},CAMERA);
    }
    private void launch(Intent intent,int request) {
        try { startActivityForResult(intent,request); } catch (RuntimeException e) { toast("没有可用的相机或相册"); }
    }
    @Override public void onRequestPermissionsResult(int code,String[] names,int[] results) {
        super.onRequestPermissionsResult(code,names,results);
        if (results.length == 0 || results[0] != PackageManager.PERMISSION_GRANTED) { toast("未取得权限"); return; }
        if (code == POSITION && granted(Manifest.permission.ACCESS_FINE_LOCATION)) locate();
        else if (code == CAMERA) camera();
        else if (code == NOTIFY) saveParking();
        else if (code == POSITION) toast("请开启精确位置或手动记录车位");
    }
    @Override protected void onActivityResult(int code,int result,Intent data) {
        super.onActivityResult(code,result,data);
        if (result != RESULT_OK || data == null || !active()) return;
        Uri uri = data.getData();
        Bitmap photo = code == CAMERA ? data.getParcelableExtra("data") : null;
        loadingPhoto++;
        new Thread(() -> {
            try {
                Bitmap bitmap = photo;
                if (bitmap == null && uri != null && "content".equals(uri.getScheme())) {
                    BitmapFactory.Options opt = new BitmapFactory.Options(); opt.inJustDecodeBounds = true;
                    try (InputStream stream = getContentResolver().openInputStream(uri)) { BitmapFactory.decodeStream(stream,null,opt); }
                    opt.inSampleSize = 1;
                    while (Math.max(opt.outHeight,opt.outWidth)/opt.inSampleSize > 1280) opt.inSampleSize *= 2;
                    opt.inJustDecodeBounds = false;
                    try (InputStream stream = getContentResolver().openInputStream(uri)) { bitmap = BitmapFactory.decodeStream(stream,null,opt); }
                }
                ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                if (bitmap == null || !bitmap.compress(Bitmap.CompressFormat.JPEG,80,bytes) || bytes.size()>900000) throw new IOException();
                String image = Base64.encodeToString(bytes.toByteArray(),Base64.NO_WRAP);
                main.post(() -> { if (active()) { picture = image; showPhoto(); } });
            } catch (Exception e) { main.post(() -> toast("无法读取照片，请重新选择")); }
            finally { main.post(() -> loadingPhoto--); }
        },"parking-photo").start();
    }
    private void showPhoto() {
        try {
            byte[] bytes = Base64.decode(picture,Base64.NO_WRAP);
            preview.setImageBitmap(BitmapFactory.decodeByteArray(bytes,0,bytes.length));
        } catch (IllegalArgumentException bad) { preview.setImageDrawable(null); }
        preview.setVisibility(preview.getDrawable()==null ? View.GONE : View.VISIBLE);
    }

    private void dateTime(LinearLayout parent,Calendar date) {
        LinearLayout line = row(parent);
        Button day = new Button(this), clock = new Button(this);
        Runnable update = () -> {
            day.setText(new SimpleDateFormat("yyyy-MM-dd",Locale.ROOT).format(date.getTime()));
            clock.setText(new SimpleDateFormat("HH:mm",Locale.ROOT).format(date.getTime()));
        };
        day.setOnClickListener(v -> new DatePickerDialog(this,(p,y,m,d) -> { date.set(y,m,d); update.run(); },
                date.get(Calendar.YEAR),date.get(Calendar.MONTH),date.get(Calendar.DAY_OF_MONTH)).show());
        clock.setOnClickListener(v -> new TimePickerDialog(this,(p,h,m) -> { date.set(Calendar.HOUR_OF_DAY,h);
            date.set(Calendar.MINUTE,m); date.set(Calendar.SECOND,0); update.run(); },date.get(Calendar.HOUR_OF_DAY),date.get(Calendar.MINUTE),true).show());
        update.run(); line.addView(day,new LinearLayout.LayoutParams(0,-2,2)); line.addView(clock,new LinearLayout.LayoutParams(0,-2,1));
    }
    private static String format(long time) { return new SimpleDateFormat("yyyy-MM-dd HH:mm",Locale.ROOT).format(new Date(time)); }
    private int dp(int v) { return Math.round(v*getResources().getDisplayMetrics().density); }
    private LinearLayout column() { LinearLayout box = new LinearLayout(this); box.setOrientation(LinearLayout.VERTICAL); return box; }
    private LinearLayout row(LinearLayout parent) {
        LinearLayout line = new LinearLayout(this); line.setGravity(Gravity.CENTER_VERTICAL); parent.addView(line,new LinearLayout.LayoutParams(-1,-2)); return line;
    }
    private LinearLayout card() {
        LinearLayout box = column(); box.setPadding(dp(16),dp(12),dp(16),dp(12));
        GradientDrawable bg = new GradientDrawable(); bg.setColor(surface); bg.setCornerRadius(dp(18)); box.setBackground(bg);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1,-2); p.bottomMargin = dp(12); content.addView(box,p); return box;
    }
    private TextView text(LinearLayout parent,String label,int size,int color) {
        TextView view = new TextView(this); view.setText(label); view.setTextSize(size); view.setTextColor(color);
        view.setPadding(0,dp(4),0,dp(4)); parent.addView(view); return view;
    }
    private Button button(LinearLayout parent,String label,Runnable click) {
        Button b = new Button(this, null, android.R.attr.borderlessButtonStyle); b.setText(label); b.setTextColor(accent);
        b.setMinWidth(0); b.setMinimumWidth(0); b.setTextSize(14); b.setOnClickListener(v -> click.run());
        parent.addView(b,new LinearLayout.LayoutParams(parent.getOrientation()==LinearLayout.HORIZONTAL ? 0 : -1,-2,1));
        return b;
    }
    private EditText field(LinearLayout parent,String title,String initial,boolean numeric) {
        EditText e = new EditText(this); e.setHint(title); e.setSingleLine(); e.setTextSize(16);
        e.setFilters(new InputFilter[]{new InputFilter.LengthFilter(numeric ? 12 : 80)});
        if (numeric) e.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        e.setText(initial); parent.addView(e,new LinearLayout.LayoutParams(-1,-2)); return e;
    }
    private static String value(EditText field) { return field.getText().toString().trim(); }
    private void toast(String msg) { Toast.makeText(this,msg,Toast.LENGTH_SHORT).show(); }
}
