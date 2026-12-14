package cn.eado1027.track;

import android.Manifest;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Build;

final class Settings {
    static final String ENABLED = "enabled";
    static final String STATUS = "status";
    static final String ARCHIVE = "archive";

    static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences("track-v1", Context.MODE_PRIVATE);
    }

    static boolean fine(Context context) {
        return Build.VERSION.SDK_INT < 23 || context.checkSelfPermission(
                Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    static void start(Context context) {
        if (!DesktopSession.isActive()) return;
        try {
            Intent intent = new Intent(context, TrackService.class);
            if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent);
            else context.startService(intent);
        } catch (RuntimeException ignored) {
            prefs(context).edit().putString(STATUS, "系统未允许后台启动，请打开应用重新开启。").apply();
        }
    }
}
