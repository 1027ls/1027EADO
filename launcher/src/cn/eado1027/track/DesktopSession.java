package cn.eado1027.track;

import android.content.Context;
import android.content.Intent;

/** The recorder belongs to a running desktop session, never an independent boot job. */
final class DesktopSession {
    private static final DesktopSessionPolicy policy = new DesktopSessionPolicy();
    static boolean isActive() { return policy.isActive(); }
    static long begin(Context context) {
        long owner = policy.begin();
        if (Settings.prefs(context).getBoolean(Settings.ENABLED, true) && Settings.fine(context)) Settings.start(context);
        return owner;
    }
    static void end(Context context, long owner) {
        if (!policy.end(owner)) return;
        context.stopService(new Intent(context, TrackService.class));
        Settings.prefs(context).edit().putString(Settings.STATUS, "桌面已退出 · 轨迹记录已停止").apply();
    }
    static void endCurrent(Context context) { end(context, policy.current()); }
}
