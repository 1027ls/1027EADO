package cn.eado1027.track;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.widget.Toast;

/** Destination forwarding and navigation-app selection used by AccessibilitySvc. */
public final class NavTransfer {
    public static final String[] AMAP = {"com.autonavi.amapauto", "com.autonavi.amapautolite",
            "com.autonavi.amap", "com.autonavi.minimap"};
    public static final String[] BAIDU = {"com.baidu.BaiduMap", "com.baidu.navi"};
    public static final String[] TENCENT = {"com.tencent.map", "com.tencent.qqmap"};

    public static String resolveTarget(Context context) {
        String configured = LauncherPreferences.mapPackage(context);
        if (installed(context, configured)) return configured;
        String target = firstInstalled(context, AMAP);
        if (target != null) return target;
        target = firstInstalled(context, BAIDU);
        return target != null ? target : firstInstalled(context, TENCENT);
    }

    public static String label(String packageName) {
        if (packageName == null) return "未找到导航";
        if (packageName.startsWith("com.autonavi")) return "高德";
        if (packageName.startsWith("com.baidu")) return "百度地图";
        if (packageName.startsWith("com.tencent")) return "腾讯地图";
        return packageName;
    }

    public static String forward(Context context, String destination, String sourcePackage) {
        if (destination == null || destination.trim().isEmpty()) return null;
        String value = destination.trim();
        String target = resolveTarget(context);
        if (target == null) {
            toast(context, "没有找到可用的导航应用"); return null;
        }
        if (target.equals(sourcePackage)) return null;
        Intent intent = new Intent(Intent.ACTION_VIEW, buildUri(target, value)).setPackage(target)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
        try {
            context.startActivity(intent);
            return "已流转到" + label(target) + "：" + value;
        } catch (RuntimeException unavailable) {
            // Some vendor builds expose the app but not its URI filter. Open its
            // launcher entry as a safe fallback instead of guessing a broadcast.
            try {
                Intent launch = context.getPackageManager().getLaunchIntentForPackage(target);
                if (launch != null) {
                    launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    context.startActivity(launch);
                    return "已打开" + label(target) + "，请手动输入目的地";
                }
            } catch (RuntimeException ignored) { }
            toast(context, "导航流转失败：" + label(target)); return null;
        }
    }

    private static Uri buildUri(String packageName, String destination) {
        String encoded = Uri.encode(destination);
        if (packageName.startsWith("com.autonavi"))
            return Uri.parse("amapuri://route/plan/?dname=" + encoded + "&dev=0&t=0");
        if (packageName.startsWith("com.baidu"))
            return Uri.parse("baidumap://map/direction?destination=" + encoded + "&mode=driving&coord_type=gcj02&src=cn.eado1027.track");
        return Uri.parse("qqmap://map/routeplan?type=drive&to=" + encoded + "&referer=eado1027");
    }

    private static String firstInstalled(Context context, String[] candidates) {
        for (String candidate : candidates) if (installed(context, candidate)) return candidate;
        return null;
    }
    private static boolean installed(Context context, String packageName) {
        try { context.getPackageManager().getPackageInfo(packageName, 0); return true; }
        catch (PackageManager.NameNotFoundException missing) { return false; }
        catch (RuntimeException unavailable) { return false; }
    }
    private static void toast(Context context, String message) { try { Toast.makeText(context, message, Toast.LENGTH_SHORT).show(); } catch (RuntimeException ignored) { } }
    private NavTransfer() { }
}
