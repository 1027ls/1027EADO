package cn.eado1027.track;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** User-selected companion apps. Existing track/sync preferences remain separate. */
public final class LauncherPreferences {
    public static final String MAP = "map-package", MUSIC = "music-package", AUTO = "desktop-autostart";
    public static SharedPreferences prefs(Context c) { return c.getSharedPreferences("desktop-v1", Context.MODE_PRIVATE); }
    public static String mapPackage(Context c) {
        String saved = prefs(c).getString(MAP, "");
        if (!saved.isEmpty()) {
            // A disabled mobile build cannot satisfy either the home map or startup.
            if (R24MapSession.PACKAGE.equals(saved) && !launchable(c, saved)
                    && launchable(c, AmapFloatingMap.PACKAGE)) {
                prefs(c).edit().putString(MAP, AmapFloatingMap.PACKAGE).apply();
                return AmapFloatingMap.PACKAGE;
            }
            // Keep the owner's choice on disk if the 9.5 package is absent on this profile.
            if (AmapFloatingMap.PACKAGE.equals(saved) && !launchable(c, saved)
                    && R24MapSession.supported(c, R24MapSession.PACKAGE)) return R24MapSession.PACKAGE;
            return saved;
        }
        for (String p : new String[]{"com.autonavi.amapautolite", "com.autonavi.amapauto", "com.autonavi.minimap"}) {
            if (launchable(c, p)) return p;
        }
        for (App app : apps(c, true)) return app.packageName;
        return "com.autonavi.amapautolite";
    }
    public static String musicPackage(Context c) {
        SharedPreferences p = prefs(c);
        if (p.contains(MUSIC)) return p.getString(MUSIC, "");
        for (String name : new String[]{"cn.etouch.ecalendar.chancar", "cn.kuwo.kwmusiccar", "cn.kuwo.player",
                "com.kugou.android.auto", "com.kugou.android", "com.netease.cloudmusic"}) {
            if (launchable(c, name)) return name;
        }
        return "";
    }
    public static boolean launchable(Context c, String name) {
        if (name == null || name.isEmpty() || name.equals(c.getPackageName())) return false;
        try { return c.getPackageManager().getLaunchIntentForPackage(name) != null; }
        catch (RuntimeException e) { return false; }
    }
    public static String appName(Context c, String name, String fallback) {
        if (name == null || name.isEmpty()) return fallback;
        try { return c.getPackageManager().getApplicationLabel(c.getPackageManager().getApplicationInfo(name, 0)).toString(); }
        catch (PackageManager.NameNotFoundException | RuntimeException e) { return fallback; }
    }
    public static boolean defaultHome(Context c) {
        try {
            ResolveInfo r = c.getPackageManager().resolveActivity(new Intent(Intent.ACTION_MAIN)
                    .addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_DEFAULT_ONLY);
            return r != null && r.activityInfo != null && c.getPackageName().equals(r.activityInfo.packageName);
        } catch (RuntimeException e) { return false; }
    }
    public static final class App {
        public final String packageName, label;
        App(String name, String title) { packageName = name; label = title; }
    }
    public static List<App> apps(Context c, boolean mapsOnly) {
        List<App> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        PackageManager pm = c.getPackageManager();
        try {
            for (ResolveInfo r : pm.queryIntentActivities(new Intent(Intent.ACTION_MAIN)
                    .addCategory(Intent.CATEGORY_LAUNCHER), 0)) {
                if (r.activityInfo == null) continue;
                String name = r.activityInfo.packageName;
                if (name.equals(c.getPackageName()) || !seen.add(name)) continue;
                if (mapsOnly && !name.startsWith("com.autonavi.")) continue;
                CharSequence title = r.loadLabel(pm);
                out.add(new App(name, title == null ? name : title.toString()));
            }
        } catch (RuntimeException ignored) { }
        Collections.sort(out, new Comparator<App>() {
            @Override public int compare(App a, App b) { return a.label.compareToIgnoreCase(b.label); }
        });
        return out;
    }
}
