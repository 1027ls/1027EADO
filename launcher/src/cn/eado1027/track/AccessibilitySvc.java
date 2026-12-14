package cn.eado1027.track;

import android.accessibilityservice.AccessibilityService;
import android.content.Context;
import android.media.AudioManager;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.KeyEvent;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Optional bridge for vendor builds that do not deliver steering keys to the
 * desktop window. It also observes only the selected navigation app for voice
 * destination text and Amap's visible speeding warning.
 */
public final class AccessibilitySvc extends AccessibilityService {
    private static final Pattern DESTINATION = Pattern.compile(
            "(?:去往|前往|导航到|目的地[:：]?)\\s*([^\\s，。,.]{2,30})");
    private static AccessibilitySvc instance;
    private final HashMap<String, Long> seen = new HashMap<String, Long>();
    private long volumeDownAt;
    private String lastDestination = "";
    private long lastDestinationAt;

    public static boolean connected() { return instance != null; }

    public static boolean enabled(Context context) {
        try {
            String enabled = Settings.Secure.getString(context.getContentResolver(),
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            if (TextUtils.isEmpty(enabled)) return false;
            String needle = context.getPackageName() + "/" + AccessibilitySvc.class.getName();
            for (String value : enabled.split(":")) if (needle.equalsIgnoreCase(value)) return true;
        } catch (RuntimeException ignored) { }
        return false;
    }

    @Override protected void onServiceConnected() {
        super.onServiceConnected(); instance = this;
    }

    @Override public void onDestroy() {
        instance = null; seen.clear(); super.onDestroy();
    }

    @Override public void onInterrupt() { }

    @Override public boolean onKeyEvent(KeyEvent event) {
        if (event == null || event.getAction() != KeyEvent.ACTION_DOWN) return false;
        if (!LauncherPreferences.prefs(this).getBoolean("accessibility-steering-enabled", true)) return false;
        if (event.getKeyCode() == KeyEvent.KEYCODE_VOLUME_DOWN) {
            volumeDownAt = SystemClock.uptimeMillis(); return false;
        }
        if (event.getKeyCode() == KeyEvent.KEYCODE_VOLUME_UP) {
            long elapsed = SystemClock.uptimeMillis() - volumeDownAt;
            if (elapsed >= 0 && elapsed <= 500) {
                volumeDownAt = 0;
                AudioManager audio = (AudioManager) getSystemService(AUDIO_SERVICE);
                if (audio != null) {
                    long now = SystemClock.uptimeMillis();
                    audio.dispatchMediaKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, 0));
                    audio.dispatchMediaKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, 0));
                    return true;
                }
            }
        }
        return false;
    }

    @Override public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null) return;
        CharSequence packageName = event.getPackageName();
        if (packageName == null) return;
        String pkg = packageName.toString();
        String map = LauncherPreferences.mapPackage(this);
        boolean navigation = pkg.equals(map) || pkg.startsWith("com.autonavi.");
        if (!navigation || (event.getEventType() != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                && event.getEventType() != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
                && event.getEventType() != AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED)) return;
        ArrayList<String> text = new ArrayList<String>();
        for (CharSequence value : event.getText()) if (value != null) text.add(value.toString());
        if (event.getContentDescription() != null) text.add(event.getContentDescription().toString());
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root != null && TextUtils.equals(packageName, root.getPackageName())) collect(root, text, 0);

        Engine.onAmapSpeedingFromSvc(this, text);
        if (pkg.equals(map)) return;
        for (String value : text) {
            if (value == null) continue;
            String destination = extractDestination(value);
            if (destination == null) continue;
            long now = System.currentTimeMillis();
            if (destination.equals(lastDestination) && now - lastDestinationAt < 600000L) continue;
            lastDestination = destination; lastDestinationAt = now;
            NavTransfer.forward(this, destination, pkg);
            break;
        }
    }

    private void collect(AccessibilityNodeInfo node, List<String> out, int depth) {
        if (node == null || depth > 24 || out.size() > 200) return;
        CharSequence value = node.getText(); if (value != null && value.length() > 0) out.add(value.toString());
        value = node.getContentDescription(); if (value != null && value.length() > 0) out.add(value.toString());
        for (int i = 0; i < node.getChildCount() && out.size() <= 200; i++) collect(node.getChild(i), out, depth + 1);
    }

    private static String extractDestination(String value) {
        Matcher matcher = DESTINATION.matcher(value);
        if (!matcher.find()) return null;
        String result = matcher.group(1).trim();
        if (result.length() < 2 || result.length() > 30 || result.matches(".*\\d+(?:\\.\\d+)?(公里|米|分钟).*")) return null;
        return result;
    }
}
