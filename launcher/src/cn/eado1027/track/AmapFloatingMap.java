package cn.eado1027.track;

import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.res.XmlResourceParser;
import android.graphics.Point;
import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.View;
import android.view.WindowManager;
import org.xmlpull.v1.XmlPullParser;

/** Controls the floating-map protocol already implemented by the verified Amap APK.
 * It does not launch Amap, create displays, inject input, or add an overlay window.
 * The host decides whether the desktop map is visible.
 */
public final class AmapFloatingMap {
    public static final String PACKAGE = "com.autonavi.amapautolite";
    private static final String TAG = "EadoAmapFloat";
    private static final String SHOW = "com.autonavi.plus.showmap";
    private static final String CLOSE = "com.autonavi.plus.closemap";
    private static final String MARKER = "FloatViewTrd_Version";
    private static final String ANDROID = "http://schemas.android.com/apk/res/android";
    private static final long GEOMETRY_DELAY_MS = 80L;
    private static final long FIRST_RETRY_MS = 450L;

    private final Context context;
    private final View container;
    private final Runnable onShowRequested;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Rect lastSent = new Rect();
    private final Rect visible = new Rect();
    private final int[] origin = new int[2];
    private final Point screen = new Point();
    private final boolean supported;
    private boolean released, wanted, showRequested, retryUsed;

    private boolean noticeActive;
    private final Runnable finishNotice = () -> {
        noticeActive = false;
        // Re-evaluate current layout, page and visibility. Never reopen a hidden map.
        if (showRequested) sendCurrentBounds();
    };

    boolean reservingCenter() { return noticeActive; }

    void reserveCenterForDoor() {
        if (released || !supported) return;
        main.removeCallbacks(finishNotice);
        main.postDelayed(finishNotice, EventCaption.DOOR_NOTICE_MS);
        if (noticeActive) return;
        noticeActive = true;
        if (showRequested) sendCurrentBounds();
    }

    private final Runnable geometry = new Runnable() {
        @Override public void run() { sendCurrentBounds(); }
    };
    private final Runnable firstRetry = () -> {
        if (showRequested && currentBounds(visible) && lastSent.equals(visible)) {
            send(SHOW, lastSent);
            Log.i(TAG, "first activation retry bounds=" + lastSent.toShortString());
        }
    };
    private final View.OnLayoutChangeListener layoutListener = new View.OnLayoutChangeListener() {
        @Override public void onLayoutChange(View v, int l, int t, int r, int b,
                                              int ol, int ot, int or, int ob) { refresh(); }
    };
    private final View.OnAttachStateChangeListener attachListener = new View.OnAttachStateChangeListener() {
        @Override public void onViewAttachedToWindow(View v) { refresh(); }
        @Override public void onViewDetachedFromWindow(View v) { close(); }
    };

    public AmapFloatingMap(Context context, View mapContainer, Runnable onShowRequested) {
        if (context == null || mapContainer == null) throw new IllegalArgumentException("context/container");
        this.context = context.getApplicationContext();
        this.container = mapContainer;
        this.onShowRequested = onShowRequested;
        this.supported = isSupported(context);
        mapContainer.addOnLayoutChangeListener(layoutListener);
        mapContainer.addOnAttachStateChangeListener(attachListener);
        Log.i(TAG, "protocol supported=" + supported);
    }

    /** Restrict this undocumented protocol to the exact locally inspected release/plugin. */
    public static boolean isSupported(Context context) {
        try {
            PackageManager pm = context.getPackageManager();
            PackageInfo info = pm.getPackageInfo(PACKAGE, PackageManager.GET_META_DATA);
            if (info.applicationInfo == null || !info.applicationInfo.enabled
                    || info.versionCode != 26000002 || !"9.5.0.600013".equals(info.versionName)) return false;
            String marker = metadataVersion(context, info.applicationInfo);
            return "7.2.6".equals(marker);
        } catch (PackageManager.NameNotFoundException | RuntimeException unavailable) { return false; }
    }

    private static String metadataVersion(Context context, ApplicationInfo app) {
        if (app.metaData != null) {
            Object value = app.metaData.get(MARKER);
            if (value != null) return String.valueOf(value);
        }
        // This APK places its marker directly under <manifest>, so PackageManager
        // can omit it. Read the installed package's own binary XML using public APIs.
        XmlResourceParser parser = null;
        try {
            parser = context.getPackageManager().getResourcesForApplication(app)
                    .getAssets().openXmlResourceParser("AndroidManifest.xml");
            int events = 0;
            for (int event = parser.getEventType(); event != XmlPullParser.END_DOCUMENT
                    && events++ < 12000; event = parser.next()) {
                if (event == XmlPullParser.START_TAG && "meta-data".equals(parser.getName())
                        && MARKER.equals(parser.getAttributeValue(ANDROID, "name")))
                    return parser.getAttributeValue(ANDROID, "value");
            }
        } catch (Exception ignored) {
            Log.w(TAG, "installed plugin marker unavailable");
        } finally { if (parser != null) parser.close(); }
        return "";
    }

    public void setVisible(boolean value) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post(() -> setVisible(value));
            return;
        }
        if (released) return;
        wanted = value;
        if (!wanted) close();
        else if (!showRequested) sendCurrentBounds();
    }

    /** Call after page, window focus, or ancestor geometry/visibility changes. */
    public void refresh() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post(this::refresh);
            return;
        }
        main.removeCallbacks(geometry);
        if (!released && wanted && supported) main.postDelayed(geometry, GEOMETRY_DELAY_MS);
    }

    private boolean currentBounds(Rect out) {
        if (released || !wanted || !supported || container.getWindowToken() == null
                || !container.isShown() || container.getWindowVisibility() != View.VISIBLE
                || (!showRequested && !container.hasWindowFocus()) || !container.getGlobalVisibleRect(out)) return false;
        container.getRootView().getLocationOnScreen(origin);
        out.offset(origin[0], origin[1]);
        if (!readScreenSize() || !out.intersect(0, 0, screen.x, screen.y)) return false;
        if (noticeActive) out.left = EventCaption.noticeMapLeft(out.left, out.right, screen.x);
        return out.width() >= 2 && out.height() >= 2;
    }

    private boolean readScreenSize() {
        WindowManager wm = (WindowManager) context.getSystemService(Context.WINDOW_SERVICE);
        if (wm == null) return false;
        wm.getDefaultDisplay().getRealSize(screen);
        return screen.x > 1 && screen.y > 1;
    }

    private void sendCurrentBounds() {
        if (!currentBounds(visible) || (showRequested && lastSent.equals(visible))) return;
        boolean mounting = !showRequested;
        if (!send(SHOW, visible)) return;
        lastSent.set(visible);
        showRequested = true;
        Log.i(TAG, "show bounds=" + lastSent.toShortString());
        if (mounting && onShowRequested != null) onShowRequested.run();
        if (mounting && !retryUsed) {
            retryUsed = true;
            main.postDelayed(firstRetry, FIRST_RETRY_MS);
        }
    }

    private boolean send(String action, Rect bounds) {
        try {
            Intent intent = new Intent(action).setPackage(PACKAGE);
            if (bounds != null) intent.putExtra("x", bounds.left).putExtra("y", bounds.top)
                    .putExtra("w", bounds.right).putExtra("h", bounds.bottom);
            context.sendBroadcast(intent);
            return true;
        } catch (RuntimeException unavailable) {
            Log.w(TAG, "map broadcast rejected: " + action, unavailable);
            return false;
        }
    }

    private void close() {
        main.removeCallbacks(geometry);
        main.removeCallbacks(firstRetry);
        if (showRequested) {
            send(CLOSE, null);
            showRequested = false;
            lastSent.setEmpty();
            Log.i(TAG, "close");
        }
    }

    public void release() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post(this::release);
            return;
        }
        if (released) return;
        wanted = false;
        close();
        released = true;
        main.removeCallbacks(finishNotice);
        container.removeOnLayoutChangeListener(layoutListener);
        container.removeOnAttachStateChangeListener(attachListener);
    }
}
