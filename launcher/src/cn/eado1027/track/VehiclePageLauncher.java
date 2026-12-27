package cn.eado1027.track;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.ArrayAdapter;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Explicit, user-rebindable vehicle app entries. Never sends a vehicle-control broadcast. */
public final class VehiclePageLauncher {
    private static final String PREFS = "vehicle-pages-v1";
    private static final String ORIGINAL = "original", MAP = "map", CLIMATE = "climate", ENTERTAINMENT = "entertainment";
    private static final String MAP_DEFAULT_CHECKED = "map-default-checked";
    private VehiclePageLauncher() { }

    public static void openOriginal(Activity activity) { open(activity, ORIGINAL); }
    public static void openMap(Activity activity) {
        if (!live(activity)) return;
        ensureMapDefault(activity); open(activity, MAP);
    }
    public static boolean mapUsesEmbeddedPackage(Context context) {
        ensureMapDefault(context);
        Entry entry = saved(context, MAP);
        if (entry == null) return false;
        try { return entry.component.getPackageName().equals(LauncherPreferences.mapPackage(context)); }
        catch (RuntimeException unavailable) { return false; }
    }
    public static void openClimate(Activity activity) { open(activity, CLIMATE); }
    public static void openEntertainment(Activity activity) { open(activity, ENTERTAINMENT); }
    public static void chooseOriginal(Activity activity) { choose(activity, ORIGINAL, false); }
    public static void chooseMap(Activity activity) { choose(activity, MAP, false); }
    public static void chooseClimate(Activity activity) { choose(activity, CLIMATE, false); }
    public static void chooseEntertainment(Activity activity) { choose(activity, ENTERTAINMENT, false); }

    /** Capture only the actual resolved default before the person changes it to this desktop.
     * An old default is an old desktop, not evidence that it is the factory vehicle launcher.
     */
    public static boolean captureOriginalHome(Context context) {
        SharedPreferences prefs = prefs(context);
        if (prefs.contains("captured-home")) return false;
        try {
            Intent home = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
            ResolveInfo resolved = context.getPackageManager().resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY);
            if (resolved == null || !externalActivity(context, resolved.activityInfo) || resolver(resolved.activityInfo)) return false;
            ComponentName component = component(resolved.activityInfo);
            Entry entry = checked(context, home.setComponent(component), "原有桌面", true);
            if (entry == null) return false;
            SharedPreferences.Editor edit = prefs.edit().putString("captured-home", component.flattenToString());
            if (!prefs.contains(ORIGINAL + "-component")) write(edit, ORIGINAL, entry);
            return edit.commit();
        } catch (RuntimeException unavailable) { return false; }
    }
    public static boolean captureDefaultHome(Context context) { return captureOriginalHome(context); }
    public static String originalLabel(Context context) { return label(context, ORIGINAL); }
    public static String mapLabel(Context context) { ensureMapDefault(context); return label(context, MAP); }
    public static String climateLabel(Context context) { return label(context, CLIMATE); }
    public static String entertainmentLabel(Context context) { return label(context, ENTERTAINMENT); }

    /** Independent shortcut default: only an installed, exported, launchable Amap entry.
     * Never changes LauncherPreferences' embedded-navigation package or guesses another app.
     * After this first check/user binding, an invalidated shortcut always goes to the chooser.
     */
    private static void ensureMapDefault(Context context) {
        SharedPreferences preferences = prefs(context);
        String previous = preferences.getString(MAP + "-component", "");
        // Only migrate a disabled R24 shortcut. Keep all other explicit app bindings.
        boolean replaceR24 = previous.startsWith(R24MapSession.PACKAGE + "/")
                && !LauncherPreferences.launchable(context, R24MapSession.PACKAGE)
                && AmapFloatingMap.PACKAGE.equals(LauncherPreferences.mapPackage(context))
                && LauncherPreferences.launchable(context, AmapFloatingMap.PACKAGE);
        if (!replaceR24 && (preferences.getBoolean(MAP_DEFAULT_CHECKED, false)
                || preferences.contains(MAP + "-component"))) return;
        ArrayList<String> packages = new ArrayList<String>();
        try {
            String current = LauncherPreferences.mapPackage(context);
            if (amap(current)) packages.add(current);
        } catch (RuntimeException unavailable) { }
        for (String candidate : new String[]{"com.autonavi.amapautolite", "com.autonavi.amapauto", "com.autonavi.minimap"})
            if (!packages.contains(candidate)) packages.add(candidate);
        Entry initial = null;
        for (String candidate : packages) {
            try {
                Intent launch = context.getPackageManager().getLaunchIntentForPackage(candidate);
                ComponentName component = launch == null ? null : launch.getComponent();
                if (component == null || !candidate.equals(component.getPackageName())) continue;
                Intent explicit = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setComponent(component);
                initial = checked(context, explicit, "高德地图", false);
                if (initial != null) break;
            } catch (RuntimeException unavailable) { }
        }
        SharedPreferences.Editor edit = preferences.edit().putBoolean(MAP_DEFAULT_CHECKED, true);
        if (initial != null) write(edit, MAP, initial);
        edit.commit();
    }
    private static boolean amap(String packageName) {
        return "com.autonavi.amapautolite".equals(packageName) || "com.autonavi.amapauto".equals(packageName)
                || "com.autonavi.minimap".equals(packageName);
    }

    private static SharedPreferences prefs(Context context) { return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE); }
    private static String label(Context context, String kind) {
        Entry value = saved(context, kind); return value == null ? "未选择" : value.label;
    }
    private static void open(Activity activity, String kind) {
        if (!live(activity)) return;
        Entry entry = saved(activity, kind);
        if (entry != null) {
            if (launch(activity, entry, MAP.equals(kind))) return;
            clear(activity, kind); toast(activity, "入口已失效，请重新选择");
        }
        // No guessing another HOME, entertainment package, vendor broadcast or Settings screen.
        choose(activity, kind, true);
    }

    private static Entry saved(Context context, String kind) {
        try {
            SharedPreferences prefs = prefs(context);
            String raw = prefs.getString(kind + "-component", "");
            if (raw.isEmpty()) return null;
            ComponentName component = ComponentName.unflattenFromString(raw);
            if (component == null) return null;
            String action = prefs.getString(kind + "-action", Intent.ACTION_MAIN);
            if (!Intent.ACTION_MAIN.equals(action)) return null;
            Intent intent = new Intent(action).setComponent(component);
            boolean home = prefs.getBoolean(kind + "-home", false);
            if (home) intent.addCategory(Intent.CATEGORY_HOME);
            else if (Intent.ACTION_MAIN.equals(action)) intent.addCategory(Intent.CATEGORY_LAUNCHER);
            Entry value = checked(context, intent, "", home);
            if (value == null) clear(context, kind);
            return value;
        } catch (RuntimeException unavailable) { return null; }
    }
    private static void clear(Context context, String kind) {
        prefs(context).edit().remove(kind + "-component").remove(kind + "-action").remove(kind + "-home").apply();
    }
    private static void write(SharedPreferences.Editor edit, String kind, Entry entry) {
        edit.putString(kind + "-component", entry.component.flattenToString())
                .putString(kind + "-action", entry.intent.getAction()).putBoolean(kind + "-home", entry.home);
    }
    private static boolean save(Context context, String kind, Entry entry) {
        SharedPreferences.Editor edit = prefs(context).edit(); write(edit, kind, entry);
        if (MAP.equals(kind)) edit.putBoolean(MAP_DEFAULT_CHECKED, true);
        if (edit.commit()) return true;
        toast(context, "入口未保存，请重试"); return false;
    }
    private static boolean launch(Activity activity, Entry entry, boolean onMainDisplay) {
        Entry current = checked(activity, new Intent(entry.intent), entry.label, entry.home);
        if (current == null) return false;
        try {
            Intent launch = new Intent(current.intent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
            if (onMainDisplay && android.os.Build.VERSION.SDK_INT >= 26) Api26.launchMap(activity, launch);
            else activity.startActivity(launch);
            return true;
        } catch (RuntimeException rejected) { return false; }
    }

    private static void choose(final Activity activity, final String kind, final boolean openAfterChoice) {
        if (!live(activity)) return;
        final List<Entry> entries = choices(activity, kind);
        if (entries.isEmpty()) { toast(activity, "没有可选择的已安装应用"); return; }
        String title = ORIGINAL.equals(kind) ? "选择原车页面应用" : MAP.equals(kind) ? "选择地图应用"
                : CLIMATE.equals(kind) ? "选择空调应用" : "选择车娱应用";
        final boolean night = LauncherPreferences.prefs(activity).getBoolean("ui-night", false);
        final ListView list = new ListView(activity);
        list.setDividerHeight(0);
        final ArrayList<String> labels = new ArrayList<String>();
        for (Entry entry : entries) labels.add(entry.label + (entry.home ? " · 桌面" : ""));
        list.setAdapter(new ArrayAdapter<String>(activity, android.R.layout.simple_list_item_1, labels) {
            @Override public View getView(int position, View convert, ViewGroup parent) {
                TextView text = (TextView)super.getView(position, convert, parent);
                text.setTextColor(CockpitTheme.foreground(night)); text.setTextSize(15);
                text.setGravity(Gravity.CENTER_VERTICAL); text.setMinHeight(dp(activity, 48));
                text.setPadding(dp(activity, 18), dp(activity, 10), dp(activity, 18), dp(activity, 10));
                text.setBackground(CockpitTheme.card(activity, night, 10)); return text;
            }
        });
        TextView heading = new TextView(activity); heading.setText(title); heading.setTextSize(18);
        heading.setTextColor(CockpitTheme.foreground(night));
        heading.setPadding(dp(activity, 20), dp(activity, 18), dp(activity, 20), dp(activity, 10));
        final AlertDialog dialog = new AlertDialog.Builder(activity).setCustomTitle(heading).setView(list).setNegativeButton("取消", null).create();
        list.setOnItemClickListener((parent, view, position, id) -> {
            Entry selected = entries.get(position);
            // Recheck after the chooser has been open: packages and permissions may have changed.
            Entry valid = checked(activity, selected.intent, selected.label, selected.home);
            if (valid == null) { toast(activity, "应用入口已失效，请重新选择"); dialog.dismiss(); return; }
            if (save(activity, kind, valid)) {
                toast(activity, "已选择 " + valid.label); dialog.dismiss();
                if (openAfterChoice && !launch(activity, valid, MAP.equals(kind))) { clear(activity, kind); toast(activity, "暂时无法打开，请重新选择入口"); }
            }
        });
        dialog.setOnShowListener(ignored -> {
            Window window = dialog.getWindow();
            if (window != null) {
                window.setBackgroundDrawable(CockpitTheme.dialog(activity, night, 22));
                window.setLayout(Math.min(dp(activity, 510), (int)(activity.getResources().getDisplayMetrics().widthPixels * .9f)),
                        (int)(activity.getResources().getDisplayMetrics().heightPixels * .82f));
            }
            JadeActions.buttons(dialog,night);
        });
        dialog.show();
    }

    /** Isolated so Android17–25 never resolves the display-options API. */
    private static final class Api26 {
        static void launchMap(Activity activity, Intent intent) {
            android.app.ActivityOptions options = android.app.ActivityOptions.makeBasic();
            options.setLaunchDisplayId(0);
            activity.startActivity(intent, options.toBundle());
        }
    }

    private static List<Entry> choices(Context context, String kind) {
        ArrayList<Entry> entries = new ArrayList<Entry>(); Set<String> seen = new HashSet<String>();
        if (ORIGINAL.equals(kind)) addResolved(context, entries, seen,
                new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), true);
        addResolved(context, entries, seen, new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), false);
        Collections.sort(entries, new Comparator<Entry>() { @Override public int compare(Entry a, Entry b) {
            if (a.home != b.home) return a.home ? -1 : 1;
            return a.label.compareToIgnoreCase(b.label);
        }});
        return entries;
    }
    private static void addResolved(Context context, List<Entry> entries, Set<String> seen, Intent query, boolean home) {
        try {
            List<ResolveInfo> matches = context.getPackageManager().queryIntentActivities(query, 0);
            if (matches != null) for (ResolveInfo match : matches) {
                if (!externalActivity(context, match.activityInfo) || resolver(match.activityInfo)) continue;
                Intent explicit = new Intent(query).setComponent(component(match.activityInfo));
                add(entries, seen, checked(context, explicit, "", home));
            }
        } catch (RuntimeException unavailable) { }
    }
    private static void add(List<Entry> values, Set<String> seen, Entry entry) {
        if (entry != null && seen.add(entry.component.flattenToString())) values.add(entry);
    }
    private static Entry checked(Context context, Intent intent, String fallbackLabel, boolean home) {
        try {
            ComponentName requested = intent.getComponent();
            if (requested == null || context.getPackageName().equals(requested.getPackageName())) return null;
            ResolveInfo resolved = context.getPackageManager().resolveActivity(intent, 0);
            if (resolved == null || !externalActivity(context, resolved.activityInfo) || resolver(resolved.activityInfo)
                    || !requested.equals(component(resolved.activityInfo))) return null;
            CharSequence title = resolved.loadLabel(context.getPackageManager());
            String label = title == null || title.toString().trim().isEmpty() ? fallbackLabel : title.toString().trim();
            if (label == null || label.isEmpty()) label = requested.getPackageName();
            return new Entry(requested, intent, label, home);
        } catch (RuntimeException unavailable) { return null; }
    }
    private static boolean externalActivity(Context context, ActivityInfo info) {
        return info != null && info.enabled && info.exported && info.applicationInfo != null && info.applicationInfo.enabled
                && !context.getPackageName().equals(info.packageName)
                && (info.permission == null || info.permission.isEmpty()
                || context.checkCallingOrSelfPermission(info.permission) == PackageManager.PERMISSION_GRANTED);
    }
    private static ComponentName component(ActivityInfo info) { return new ComponentName(info.packageName, info.name); }
    private static boolean resolver(ActivityInfo info) {
        if (info == null) return true;
        String name = info.name == null ? "" : info.name.toLowerCase(java.util.Locale.US);
        return name.contains("resolveractivity") || name.contains("chooseractivity")
                || "com.android.intentresolver".equals(info.packageName);
    }
    private static boolean live(Activity activity) {
        return activity != null && !activity.isFinishing()
                && (android.os.Build.VERSION.SDK_INT < 17 || !activity.isDestroyed());
    }
    private static int dp(Context context, int value) { return Math.round(value * context.getResources().getDisplayMetrics().density); }
    private static void toast(Context context, String message) { Toast.makeText(context, message, Toast.LENGTH_SHORT).show(); }
    private static final class Entry {
        final ComponentName component; final Intent intent; final String label; final boolean home;
        Entry(ComponentName component, Intent intent, String label, boolean home) {
            this.component = component; this.intent = new Intent(intent); this.label = label; this.home = home;
        }
    }
}
