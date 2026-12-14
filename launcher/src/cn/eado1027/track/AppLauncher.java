package cn.eado1027.track;

import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Safe package discovery/opening used by the boot-app settings page. */
public final class AppLauncher {
    public static final class Entry {
        public final String packageName;
        public final String label;
        Entry(String packageName, String label) { this.packageName = packageName; this.label = label; }
    }

    public static List<Entry> installed(Context context) {
        ArrayList<Entry> result = new ArrayList<Entry>();
        Set<String> seen = new HashSet<String>();
        PackageManager pm = context.getPackageManager();
        addResolver(context, pm, result, seen, Intent.CATEGORY_LAUNCHER);
        addResolver(context, pm, result, seen, Intent.CATEGORY_LEANBACK_LAUNCHER);
        try {
            for (ApplicationInfo info : pm.getInstalledApplications(0)) {
                if (info == null || context.getPackageName().equals(info.packageName)
                        || !seen.add(info.packageName) || pm.getLaunchIntentForPackage(info.packageName) == null) continue;
                result.add(new Entry(info.packageName, String.valueOf(info.loadLabel(pm))));
            }
        } catch (RuntimeException ignored) { }
        Collections.sort(result, new Comparator<Entry>() {
            @Override public int compare(Entry a, Entry b) { return a.label.compareToIgnoreCase(b.label); }
        });
        return result;
    }

    private static void addResolver(Context context, PackageManager pm, List<Entry> result,
            Set<String> seen, String category) {
        Intent query = new Intent(Intent.ACTION_MAIN).addCategory(category);
        try {
            for (ResolveInfo info : pm.queryIntentActivities(query, 0)) {
                if (info == null || info.activityInfo == null) continue;
                String packageName = info.activityInfo.packageName;
                if (context.getPackageName().equals(packageName) || !seen.add(packageName)) continue;
                CharSequence label = info.loadLabel(pm);
                result.add(new Entry(packageName, label == null ? packageName : label.toString()));
            }
        } catch (RuntimeException ignored) { }
    }

    public static Entry find(Context context, String query) {
        if (query == null) return null;
        String wanted = query.replace("应用", "").replace("软件", "").replace("APP", "")
                .replace("app", "").replace(" ", "").trim();
        if (wanted.isEmpty()) return null;
        Entry best = null; int score = 0;
        for (Entry entry : installed(context)) {
            String label = entry.label.replace(" ", "");
            int candidate = label.equalsIgnoreCase(wanted) ? 100
                    : label.toLowerCase().contains(wanted.toLowerCase()) ? 60
                    : entry.packageName.toLowerCase().contains(wanted.toLowerCase()) ? 40 : 0;
            if (candidate > score) { score = candidate; best = entry; }
        }
        return score > 0 ? best : null;
    }

    public static boolean open(Context context, String packageName) {
        if (packageName == null || packageName.isEmpty() || context.getPackageName().equals(packageName)) return false;
        try {
            Intent launch = context.getPackageManager().getLaunchIntentForPackage(packageName);
            if (launch == null) return false;
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
            context.startActivity(launch);
            return true;
        } catch (RuntimeException unavailable) { return false; }
    }

    public static String label(Context context, String packageName) {
        if (packageName == null || packageName.isEmpty()) return "未选择";
        try { return String.valueOf(context.getPackageManager().getApplicationLabel(
                context.getPackageManager().getApplicationInfo(packageName, 0))); }
        catch (PackageManager.NameNotFoundException unavailable) { return packageName; }
        catch (RuntimeException unavailable) { return packageName; }
    }

    public static boolean installed(Context context, String packageName) {
        try { context.getPackageManager().getPackageInfo(packageName, 0); return true; }
        catch (PackageManager.NameNotFoundException missing) { return false; }
        catch (RuntimeException unavailable) { return false; }
    }

    private AppLauncher() { }
}
