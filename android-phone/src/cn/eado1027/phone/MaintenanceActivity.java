package cn.eado1027.phone;

import android.Manifest;
import android.app.Activity;
import android.app.AlarmManager;
import android.app.AlertDialog;
import android.app.DatePickerDialog;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.TimePickerDialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.text.InputFilter;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;
import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;

/** Local maintenance note and optional date reminder; odometer values are entered by the user. */
public final class MaintenanceActivity extends Activity {
    private static final String PREFS = "maintenance-reminder-v1";
    private static final String ACTION = "cn.eado1027.phone.MAINTENANCE_DUE";
    private static final String CHANNEL = "maintenance-reminders-v1";
    private static final int REQUEST_PERMISSION = 5732, ALARM_ID = 102735, NOTICE_ID = 102736;
    private static final TimeZone CHINA = TimeZone.getTimeZone("Asia/Shanghai");
    private EditText item, odometer;
    private Button dateButton, timeButton;
    private Switch useDate, notify;
    private TextView summary;
    private Calendar selected;
    private int foreground, muted, accent, cardColor;

    @Override public void onCreate(Bundle savedState) {
        boolean dark = (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        setTheme(dark ? android.R.style.Theme_Material_NoActionBar : android.R.style.Theme_Material_Light_NoActionBar);
        super.onCreate(savedState);
        foreground = dark ? 0xFFE0EAE5 : 0xFF223D32;
        muted = dark ? 0xFFADC1B6 : 0xFF60766A;
        accent = dark ? 0xFF89D5B3 : 0xFF287B5D;
        cardColor = dark ? 0xFF192D25 : Color.WHITE;
        int background = dark ? 0xFF102019 : 0xFFEDF5EF;
        getWindow().setStatusBarColor(background); getWindow().setNavigationBarColor(background);
        if (!dark) getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);
        selected = Calendar.getInstance(CHINA);
        long due = prefs(this).getLong("due", 0);
        if (due > 0) selected.setTimeInMillis(due);
        else { selected.add(Calendar.DAY_OF_YEAR, 1); selected.set(Calendar.HOUR_OF_DAY, 10); selected.set(Calendar.MINUTE, 0); }
        selected.set(Calendar.SECOND, 0); selected.set(Calendar.MILLISECOND, 0);
        if (savedState != null) selected.setTimeInMillis(savedState.getLong("due", selected.getTimeInMillis()));

        ScrollView scroll = new ScrollView(this); scroll.setFillViewport(true); scroll.setBackgroundColor(background);
        LinearLayout content = new LinearLayout(this); content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(20), dp(10), dp(20), dp(24)); scroll.addView(content);
        LinearLayout header = new LinearLayout(this); header.setGravity(Gravity.CENTER_VERTICAL);
        Button back = new Button(this); back.setText("返回"); back.setTextColor(accent); back.setOnClickListener(v -> finish());
        header.addView(back, new LinearLayout.LayoutParams(dp(76), dp(48)));
        TextView title = text("保养提醒", 22, foreground); title.setTypeface(null, Typeface.BOLD);
        LinearLayout.LayoutParams heading = new LinearLayout.LayoutParams(0, -2, 1); heading.leftMargin = dp(8); header.addView(title, heading);
        content.addView(header);
        summary = text("", 14, muted); add(content, summary, 12);

        LinearLayout form = new LinearLayout(this); form.setOrientation(LinearLayout.VERTICAL); form.setPadding(dp(16), dp(12), dp(16), dp(16));
        GradientDrawable panel = new GradientDrawable(); panel.setColor(cardColor); panel.setCornerRadius(dp(18)); form.setBackground(panel);
        add(content, form, 16);
        add(form, text("保养项目", 15, foreground), 0);
        item = new EditText(this); item.setSingleLine(true); item.setTextColor(foreground); item.setTextSize(16);
        item.setFilters(new InputFilter[] { new InputFilter.LengthFilter(40) });
        item.setText(savedState != null ? savedState.getString("item", "常规保养") : prefs(this).getString("item", "常规保养"));
        add(form, item, 3);
        useDate = new Switch(this); useDate.setText("按日期规划（北京时间）"); useDate.setTextSize(15);
        useDate.setTextColor(foreground); useDate.setMinHeight(dp(48));
        useDate.setChecked(savedState != null ? savedState.getBoolean("use-date") : due > 0);
        add(form, useDate, 14);
        LinearLayout dates = new LinearLayout(this);
        dateButton = new Button(this); timeButton = new Button(this);
        dateButton.setTextColor(accent); timeButton.setTextColor(accent);
        dates.addView(dateButton, new LinearLayout.LayoutParams(0, dp(48), 1));
        dates.addView(timeButton, new LinearLayout.LayoutParams(dp(100), dp(48))); add(form, dates, 6);
        dateButton.setOnClickListener(v -> new DatePickerDialog(this, (picker, year, month, day) -> {
            selected.set(Calendar.YEAR, year); selected.set(Calendar.MONTH, month); selected.set(Calendar.DAY_OF_MONTH, day); renderDate();
        }, selected.get(Calendar.YEAR), selected.get(Calendar.MONTH), selected.get(Calendar.DAY_OF_MONTH)).show());
        timeButton.setOnClickListener(v -> new TimePickerDialog(this, (picker, hour, minute) -> {
            selected.set(Calendar.HOUR_OF_DAY, hour); selected.set(Calendar.MINUTE, minute); renderDate();
        }, selected.get(Calendar.HOUR_OF_DAY), selected.get(Calendar.MINUTE), true).show());
        notify = new Switch(this); notify.setText("到期通知"); notify.setTextSize(16); notify.setTextColor(foreground); notify.setMinHeight(dp(48));
        notify.setChecked(savedState != null ? savedState.getBoolean("notify") : prefs(this).getBoolean("notify", false));
        add(form, notify, 8);
        useDate.setOnCheckedChangeListener((button, checked) -> renderDateEnabled());
        renderDateEnabled();
        add(form, text("下次保养的仪表里程（可不填）", 15, foreground), 18);
        odometer = new EditText(this); odometer.setSingleLine(true); odometer.setTextColor(foreground); odometer.setTextSize(17);
        odometer.setInputType(InputType.TYPE_CLASS_NUMBER); odometer.setHint("例如 50000 km"); odometer.setHintTextColor(muted);
        odometer.setFilters(new InputFilter[] { new InputFilter.LengthFilter(7) });
        long target = prefs(this).getLong("odometer", 0);
        odometer.setText(savedState != null ? savedState.getString("odometer", "") : target > 0 ? String.valueOf(target) : "");
        add(form, odometer, 4);
        add(form, text("请按仪表盘里程填写，到达后手动核对。", 13, muted), 5);

        Button save = new Button(this); save.setText("保存提醒"); save.setTextColor(accent); save.setMinHeight(dp(50));
        save.setOnClickListener(v -> saveRequested()); add(content, save, 20);
        Button clear = new Button(this); clear.setText("清除提醒"); clear.setTextColor(muted);
        clear.setOnClickListener(v -> new AlertDialog.Builder(this).setTitle("清除保养提醒？")
                .setMessage("将取消日期通知，并清除这里的保养计划。")
                .setNegativeButton("取消", null).setPositiveButton("清除", (dialog, which) -> {
                    cancelAlarm(this); prefs(this).edit().clear().apply();
                    ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).cancel(NOTICE_ID);
                    item.setText("常规保养"); odometer.setText(""); useDate.setChecked(false); notify.setChecked(false); renderSummary();
                    Toast.makeText(this, "已清除提醒", Toast.LENGTH_SHORT).show();
                }).show());
        add(content, clear, 4);
        setContentView(scroll); renderDate(); renderSummary(); schedule(this);
    }

    private void saveRequested() {
        if (useDate.isChecked() && notify.isChecked() && selected.getTimeInMillis() <= System.currentTimeMillis() + 1000) {
            toast("请选择未来的提醒时间"); return;
        }
        String raw = odometer.getText().toString().trim();
        if (!useDate.isChecked() && raw.isEmpty()) { toast("请设置保养日期或目标仪表里程"); return; }
        if (!raw.isEmpty()) {
            try { if (Long.parseLong(raw) <= 0) { toast("请填写有效的仪表公里数"); return; } }
            catch (NumberFormatException invalid) { toast("请填写有效的仪表公里数"); return; }
        }
        if (notify.isChecked() && Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[] { Manifest.permission.POST_NOTIFICATIONS }, REQUEST_PERMISSION); return;
        }
        save(false);
    }

    private void save(boolean permissionDenied) {
        String name = item.getText().toString().trim();
        String raw = odometer.getText().toString().trim();
        long target;
        try { target = raw.isEmpty() ? 0 : Long.parseLong(raw); }
        catch (NumberFormatException invalid) { toast("请填写有效的仪表公里数"); return; }
        boolean enabled = useDate.isChecked() && notify.isChecked() && !permissionDenied;
        prefs(this).edit().putString("item", name.isEmpty() ? "常规保养" : name)
                .putLong("due", useDate.isChecked() ? selected.getTimeInMillis() : 0).putLong("odometer", target)
                .putBoolean("notify", enabled).remove("delivered-due").apply();
        if (permissionDenied) notify.setChecked(false);
        schedule(this); renderSummary();
        toast(permissionDenied ? "已保存保养计划，未开启通知" : "已保存保养提醒");
    }

    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] grants) {
        super.onRequestPermissionsResult(request, permissions, grants);
        if (request == REQUEST_PERMISSION) save(grants.length == 0 || grants[0] != PackageManager.PERMISSION_GRANTED);
    }
    @Override protected void onSaveInstanceState(Bundle out) {
        out.putLong("due", selected.getTimeInMillis()); out.putString("item", item.getText().toString());
        out.putString("odometer", odometer.getText().toString()); out.putBoolean("notify", notify.isChecked()); out.putBoolean("use-date", useDate.isChecked());
        super.onSaveInstanceState(out);
    }
    private void renderDate() { dateButton.setText(format(selected.getTimeInMillis(), "yyyy-MM-dd")); timeButton.setText(format(selected.getTimeInMillis(), "HH:mm")); }
    private void renderDateEnabled() {
        boolean enabled = useDate.isChecked(); dateButton.setEnabled(enabled); timeButton.setEnabled(enabled); notify.setEnabled(enabled);
        if (!enabled) notify.setChecked(false);
    }
    private void renderSummary() {
        SharedPreferences p = prefs(this);
        if (!p.contains("item")) { summary.setText("设置下次保养的日期或仪表里程。"); return; }
        String value = p.getString("item", "常规保养"); long due = p.getLong("due", 0), km = p.getLong("odometer", 0);
        if (due > 0) value += "\n" + format(due, "yyyy-MM-dd HH:mm") + (due < System.currentTimeMillis() ? " · 已到期" : "");
        if (km > 0) value += "\n仪表里程 " + km + " km";
        summary.setText(value);
    }

    private static SharedPreferences prefs(Context c) { return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE); }
    private static PendingIntent alarmIntent(Context c) {
        return PendingIntent.getBroadcast(c, ALARM_ID, new Intent(c, ReminderReceiver.class).setAction(ACTION),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }
    private static void cancelAlarm(Context c) {
        AlarmManager alarms = (AlarmManager) c.getSystemService(ALARM_SERVICE);
        if (alarms != null) alarms.cancel(alarmIntent(c));
    }
    private static void schedule(Context c) {
        cancelAlarm(c);
        SharedPreferences p = prefs(c); long due = p.getLong("due", 0);
        if (!p.getBoolean("notify", false) || due <= 0 || p.getLong("delivered-due", 0) == due) return;
        AlarmManager alarms = (AlarmManager) c.getSystemService(ALARM_SERVICE);
        if (alarms != null) alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,
                Math.max(due, System.currentTimeMillis() + 1500), alarmIntent(c));
    }

    /** Private receiver; boot/update merely restore the user's saved date alarm. */
    public static final class ReminderReceiver extends BroadcastReceiver {
        @Override public void onReceive(Context context, Intent intent) {
            if (intent == null) return;
            String action = intent.getAction();
            if (Intent.ACTION_BOOT_COMPLETED.equals(action) || Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) { schedule(context); return; }
            if (!ACTION.equals(action)) return;
            SharedPreferences p = prefs(context); long due = p.getLong("due", 0);
            if (!p.getBoolean("notify", false) || due <= 0 || p.getLong("delivered-due", 0) == due) return;
            if (due > System.currentTimeMillis()) { schedule(context); return; }
            if (Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return;
            NotificationManager manager = (NotificationManager) context.getSystemService(NOTIFICATION_SERVICE);
            if (manager == null || !manager.areNotificationsEnabled()) return;
            manager.createNotificationChannel(new NotificationChannel(CHANNEL, "保养提醒", NotificationManager.IMPORTANCE_DEFAULT));
            PendingIntent open = PendingIntent.getActivity(context, NOTICE_ID,
                    new Intent(context, MaintenanceActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP),
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            Notification note = new Notification.Builder(context, CHANNEL).setSmallIcon(android.R.drawable.ic_menu_my_calendar)
                    .setContentTitle("保养提醒 · " + p.getString("item", "常规保养"))
                    .setContentText("已到设置的保养日期，请核对保养计划。")
                    .setContentIntent(open).setAutoCancel(true).setVisibility(Notification.VISIBILITY_PRIVATE)
                    .setCategory(Notification.CATEGORY_REMINDER).build();
            try { manager.notify(NOTICE_ID, note); p.edit().putLong("delivered-due", due).apply(); }
            catch (RuntimeException ignored) { }
        }
    }

    private static String format(long millis, String pattern) {
        SimpleDateFormat formatter = new SimpleDateFormat(pattern, Locale.CHINA); formatter.setTimeZone(CHINA); return formatter.format(new Date(millis));
    }
    private TextView text(String value, int size, int color) { TextView t = new TextView(this); t.setText(value); t.setTextSize(size); t.setTextColor(color); return t; }
    private void add(LinearLayout parent, View view, int margin) { LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2); p.topMargin = dp(margin); parent.addView(view, p); }
    private int dp(float value) { return Math.round(value * getResources().getDisplayMetrics().density); }
    private void toast(String value) { Toast.makeText(this, value, Toast.LENGTH_SHORT).show(); }
}
