package cn.eado1027.phone;

import android.app.*;
import android.app.job.*;
import android.content.*;
import android.os.*;
import android.widget.*;
import java.util.Locale;
import org.json.JSONObject;

/** Only an opt-in status read. A JobScheduler callback is never a vehicle control. */
public final class VehicleWatch extends JobService {
    static final long HOUR = 3600000L;
    static final int JOB = 1027511;
    private static final String STORE = "vehicle-watch-v1";
    private volatile Thread task;

    private static SharedPreferences prefs(Context c) { return c.getSharedPreferences(STORE,MODE_PRIVATE); }
    private static double threshold(Context c,String key) { return prefs(c).getInt("threshold."+key,122)/10.0; }
    static double voltage(JSONObject status) {
        if (status != null) for (String field : new String[]{"batteryVoltage","voltage"}) {
            double v = status.optDouble(field,Double.NaN);
            if (v >= 6 && v <= 16) return v;
        }
        return Double.NaN;
    }
    static boolean allow(double voltage,double threshold,long previous,long now) {
        return !(voltage < threshold) && (previous == 0 || now - previous >= HOUR);
    }
    static boolean hourly(Context c,String scope) {
        return !scope.isEmpty() && scope.equals(prefs(c).getString("hourly",""));
    }
    static boolean low(Context c,String scope,JSONObject data) {
        return voltage(data) < threshold(c,scope);
    }
    static String warning(Context c,String scope,JSONObject data) {
        if (!low(c,scope,data) || !prefs(c).getBoolean("alert."+scope,true)) return "";
        return String.format(Locale.ROOT,"电瓶电压偏低  %.1f V · 已暂停自动刷新",voltage(data));
    }
    static void reading(Context c,String scope,JSONObject data) {
        if (scope.isEmpty()) return;
        String warning = warning(c,scope,data);
        if (warning.isEmpty()) { c.getSystemService(NotificationManager.class).cancel(scope,1032); return; }
        SharedPreferences store = prefs(c);
        long now = System.currentTimeMillis();
        int mv = (int)Math.round(voltage(data)*1000);
        if (now-store.getLong("notice."+scope,0)<6*HOUR && Math.abs(mv-store.getInt("mv."+scope,0))<300) return;
        if (OwnerNotifications.post(c,scope,1032,"电瓶保护",warning,MainActivity.class))
            store.edit().putLong("notice."+scope,now).putInt("mv."+scope,mv).apply();
    }

    static boolean enable(Context c, String scope, boolean enabled) {
        if (scope.isEmpty() || !scope.equals(OwnerToolsActivity.currentScope(c))) return false;
        JobScheduler jobs = c.getSystemService(JobScheduler.class);
        if (!enabled) {
            if (hourly(c,scope)) {
                prefs(c).edit().remove("hourly").apply(); jobs.cancel(JOB);
            }
            return true;
        }
        try {
            PersistableBundle args = new PersistableBundle(); args.putString("scope",scope);
            JobInfo job = new JobInfo.Builder(JOB,new ComponentName(c,VehicleWatch.class))
                    .setExtras(args).setPeriodic(HOUR).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setPersisted(true).build();
            if (jobs.schedule(job)!=JobScheduler.RESULT_SUCCESS) return false;
            prefs(c).edit().putString("hourly",scope).apply();
            return true;
        } catch (RuntimeException error) { return false; }
    }

    @Override public boolean onStartJob(JobParameters parameters) {
        String expected = parameters.getExtras().getString("scope","");
        if (!hourly(this,expected)) return false;
        task = new Thread(() -> {
            try {
                CloudVehicleClient client = CloudVehicleClient.getInstance(this);
                long identity = client.sessionGeneration();
                if (!expected.equals(OwnerToolsActivity.currentScope(this))) return;
                SharedPreferences p = prefs(this);
                long now = System.currentTimeMillis();
                if (!allow(voltage(client.cachedStatus()),threshold(this,expected),
                        Math.max(client.cachedStatusFetchedAt(),p.getLong("attempt."+expected,0)),now)) return;
                if (Thread.currentThread()!=task || !hourly(this,expected)) return;
                p.edit().putLong("attempt."+expected,now).apply();
                client.scheduledStatus(identity,expected);
            } catch (Exception ignored) {
                // Wait for the next regular interval; never loop on connection failure.
            } finally {
                Thread done = Thread.currentThread();
                new Handler(getMainLooper()).post(() -> { if (task==done) { task=null; jobFinished(parameters,false); } });
            }
        },"hourly-vehicle-status");
        task.start(); return true;
    }
    @Override public boolean onStopJob(JobParameters parameters) {
        Thread old = task; task = null; if (old != null) old.interrupt(); return false;
    }

    static void configure(Activity host,Runnable changed) {
        String scope = OwnerToolsActivity.currentScope(host);
        if (scope.isEmpty()) { Toast.makeText(host,"请先选择车辆",Toast.LENGTH_SHORT).show(); return; }
        SharedPreferences p = prefs(host);
        LinearLayout form = new LinearLayout(host); form.setOrientation(LinearLayout.VERTICAL);
        int pad = Math.round(24*host.getResources().getDisplayMetrics().density);
        form.setPadding(pad,pad/2,pad,pad/2);
        CheckBox notify = new CheckBox(host); notify.setText("低电压提醒"); notify.setChecked(p.getBoolean("alert."+scope,true)); form.addView(notify);
        TextView label = new TextView(host); label.setText("低于阈值暂停自动刷新，手动刷新不受影响。"); form.addView(label);
        Spinner threshold = new Spinner(host);
        String[] choices = new String[9];
        for (int i=0;i<9;i++) choices[i] = String.format(Locale.ROOT,"%.1f V",(118+i)/10.0);
        threshold.setAdapter(new ArrayAdapter<>(host,android.R.layout.simple_spinner_dropdown_item,choices));
        threshold.setSelection(p.getInt("threshold."+scope,122)-118); form.addView(threshold,new LinearLayout.LayoutParams(-1,2*pad));
        new AlertDialog.Builder(host).setTitle("电瓶保护").setView(form).setNegativeButton("取消",null)
                .setPositiveButton("保存",(d,w) -> {
                    if (!scope.equals(OwnerToolsActivity.currentScope(host))) return;
                    p.edit().putBoolean("alert."+scope,notify.isChecked()).putInt("threshold."+scope,118+threshold.getSelectedItemPosition()).apply();
                    if (notify.isChecked()) OwnerNotifications.request(host);
                    else host.getSystemService(NotificationManager.class).cancel(scope,1032);
                    changed.run();
                }).show();
    }
}
