package cn.eado1027.track;

import android.app.Activity;
import android.appwidget.AppWidgetHost;
import android.appwidget.AppWidgetHostView;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProviderInfo;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.RemoteViews;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Optional standard Amap RemoteViews host. All public methods run on the Activity UI thread.
 * This is a provider-owned widget, not a promise of an interactive embedded map Activity.
 * The Activity must forward onActivityResult, call start/stop with its visible lifecycle,
 * and call release when destroyed. release never removes the saved widget binding.
 */
public final class AmapHomeWidget extends FrameLayout {
    public static final int REQUEST_BIND = 19461;
    public static final int REQUEST_CONFIGURE = 19462;
    public static final String MODE_PREFERENCE = "amap-widget-mode";
    public static final String AMAP_PACKAGE = "com.autonavi.amapautolite";
    public static final ComponentName PROVIDER = new ComponentName(AMAP_PACKAGE,
            "com.autonavi.autowidget.AutoWidgetProvider");
    public static final ComponentName PROVIDER_TWO_X_THREE = new ComponentName(AMAP_PACKAGE,
            "com.autonavi.autowidget.AutoWidgetProviderTwoXThree");
    private static final String PREFS = "amap-home-widget-v1";
    private static final int HOST_ID = 10270951;
    private static final String ID = "id", PENDING_ID = "pending-id", PENDING_PROVIDER = "pending-provider";
    private static final String PENDING_PHASE = "pending-phase";
    private static final int PHASE_BIND = 1, PHASE_CONFIGURE = 2;
    private static final ComponentName ZOOM_RECEIVER = new ComponentName(AMAP_PACKAGE,
            "com.autonavi.amapauto.widget.framework.AutoWidgetReceiver");

    public interface Listener { void onStatusChanged(String status, boolean bound); }
    private final Activity activity;
    private final SharedPreferences preferences;
    private final AppWidgetManager manager;
    private final Host host;
    private final Runnable openMap;
    private final int touchSlop;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable refreshTask = new Runnable() {
        @Override public void run() { if (!released) refresh(); }
    };
    private final Runnable refreshMap = this::updateMap;
    private AppWidgetHostView widgetView;
    private AmapMapPreview preview;
    private boolean night, multiTouch;
    private String place = "";
    private Listener listener;
    private boolean listening, released;
    private boolean suppressTouch;
    private boolean pinchApplied, framePending;
    private boolean widgetZoomAvailable;
    private float pinchSpan;
    private float touchX, touchY;
    private int shownId = AppWidgetManager.INVALID_APPWIDGET_ID;
    private int lastWidthDp = -1, lastHeightDp = -1;
    private String status = "";

    /** An explicit choice wins. Auto-default only on the verified car/app profile. */
    public static boolean usesWidgetMode(Context context) {
        if (!AMAP_PACKAGE.equals(LauncherPreferences.mapPackage(context))) return false;
        SharedPreferences selected = LauncherPreferences.prefs(context);
        if (selected.contains(MODE_PREFERENCE)) return selected.getBoolean(MODE_PREFERENCE, false);
        return carProviderAvailable(context);
    }

    private static boolean carProviderAvailable(Context context) {
        if (Build.VERSION.SDK_INT != 28 || !DesktopFullscreen.hasVehicleBar()) return false;
        try {
            PackageInfo app = context.getPackageManager().getPackageInfo(AMAP_PACKAGE, 0);
            if (app.versionName == null || !(app.versionName.equals("9.5") || app.versionName.startsWith("9.5."))) return false;
            return findProvider(context, PROVIDER) != null || findProvider(context, PROVIDER_TWO_X_THREE) != null;
        } catch (PackageManager.NameNotFoundException | RuntimeException unavailable) { return false; }
    }

    static boolean hasJadeMap(Context context) {
        try {
            int id=context.getSharedPreferences(PREFS,Context.MODE_PRIVATE).getInt(ID,AppWidgetManager.INVALID_APPWIDGET_ID);
            if (id == AppWidgetManager.INVALID_APPWIDGET_ID) return false;
            AppWidgetProviderInfo info = AppWidgetManager.getInstance(context).getAppWidgetInfo(id);
            return info != null && PROVIDER.equals(info.provider);
        } catch (RuntimeException unavailable) { return false; }
    }

    static boolean hasApprovedCarWidget(Context context) {
        if (!AMAP_PACKAGE.equals(LauncherPreferences.mapPackage(context)) || !carProviderAvailable(context)) return false;
        try {
            int id = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .getInt(ID, AppWidgetManager.INVALID_APPWIDGET_ID);
            if (id == AppWidgetManager.INVALID_APPWIDGET_ID) return false;
            AppWidgetProviderInfo info = AppWidgetManager.getInstance(context).getAppWidgetInfo(id);
            return info != null && (PROVIDER.equals(info.provider) || PROVIDER_TWO_X_THREE.equals(info.provider));
        } catch (RuntimeException unavailable) { return false; }
    }

    public AmapHomeWidget(Activity activity, Runnable openMap) {
        super(activity);
        this.activity = activity;
        this.openMap = openMap;
        touchSlop = ViewConfiguration.get(activity).getScaledTouchSlop();
        preferences = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        manager = AppWidgetManager.getInstance(activity);
        host = new Host(activity);
        setClipChildren(true);
        refresh();
    }

    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            multiTouch = false;
            suppressTouch = false;
            pinchApplied = false;
            pinchSpan = 0;
            touchX = event.getX();
            touchY = event.getY();
        }
        if (event.getPointerCount() > 1) {
            multiTouch = true;
            cancelClick(event);
            updatePinch(event);
        } else if (action == MotionEvent.ACTION_MOVE
                && !multiTouch && (suppressTouch || Math.abs(event.getX() - touchX) > touchSlop || Math.abs(event.getY() - touchY) > touchSlop)) {
            cancelClick(event);
            if (preview != null && preview.isShown())
                preview.pan(event.getX()-touchX,event.getY()-touchY);
            touchX=event.getX(); touchY=event.getY();
        }
        if (suppressTouch) return true;
        return super.dispatchTouchEvent(event);
    }

    private void cancelClick(MotionEvent event) {
        if (suppressTouch) return;
        suppressTouch = true;
        MotionEvent cancel = MotionEvent.obtain(event);
        cancel.setAction(MotionEvent.ACTION_CANCEL);
        super.dispatchTouchEvent(cancel);
        cancel.recycle();
    }

    private void updatePinch(MotionEvent event) {
        if (pinchApplied || event.getPointerCount() != 2 || preview == null || !preview.isShown()) return;
        int action = event.getActionMasked();
        if (action != MotionEvent.ACTION_POINTER_DOWN && action != MotionEvent.ACTION_MOVE) return;
        float span = (float) Math.hypot(event.getX(1) - event.getX(0), event.getY(1) - event.getY(0));
        if (action == MotionEvent.ACTION_POINTER_DOWN || pinchSpan == 0) {
            pinchSpan = span >= touchSlop * 2 ? span : 0;
            return;
        }
        if (Math.abs(span - pinchSpan) >= Math.max(touchSlop, pinchSpan * .095f)) {
            pinchApplied = true;
            preview.changeZoom(span > pinchSpan);
        }
    }

    private boolean supportsWidgetZoom() {
        try {
            PackageManager pm = activity.getPackageManager();
            ActivityInfo receiver = pm.getReceiverInfo(ZOOM_RECEIVER, 0);
            String version = pm.getPackageInfo(AMAP_PACKAGE, 0).versionName;
            return version != null && (version.equals("9.5") || version.startsWith("9.5."))
                    && receiver.exported && receiver.enabled && receiver.applicationInfo.enabled
                    && (receiver.permission == null
                        || activity.checkCallingOrSelfPermission(receiver.permission) == PackageManager.PERMISSION_GRANTED);
        } catch (PackageManager.NameNotFoundException | RuntimeException unavailable) { return false; }
    }

    private void sendWidgetZoom(boolean increase) {
        if (!listening || !widgetZoomAvailable || preview == null || !preview.isShown()) return;
        String action = increase ? "com.autonavi.amapauto.AUTO_WIDGET_ZOOM_IN"
                : "com.autonavi.amapauto.AUTO_WIDGET_ZOOM_OUT";
        activity.sendBroadcast(new Intent(action).setComponent(ZOOM_RECEIVER).putExtra("type", 0));
    }

    public void setListener(Listener listener) {
        this.listener = listener;
        notifyStatus();
    }
    public String getStatus() { return status; }
    public boolean isBound() { return widgetView != null; }
    public ComponentName getProvider() {
        return widgetView == null || widgetView.getAppWidgetInfo() == null
                ? null : widgetView.getAppWidgetInfo().provider;
    }
    public List<ComponentName> getAvailableProviders() {
        ArrayList<ComponentName> result = new ArrayList<ComponentName>();
        for (ComponentName candidate : new ComponentName[]{PROVIDER, PROVIDER_TWO_X_THREE})
            if (findProvider(candidate) != null) result.add(candidate);
        return Collections.unmodifiableList(result);
    }

    void setLocation(LocalConditionsController.State data) {
        place = data != null && data.locationAvailable ? data.locationLabel : "";
        if (preview != null) preview.setLocation(place);
    }

    void applyNight(boolean value) {
        night = value;
        if (preview != null) preview.setNight(value);
    }

    /** Receives cached RemoteViews and future updates; never allocates an ID or prompts. */
    public void start() {
        if (released) return;
        if (!listening) try { host.startListening(); listening = true; }
        catch (RuntimeException unavailable) { showEmpty("系统小组件暂不可用", false); return; }
        refresh();
    }
    public void stop() {
        if (!listening) return;
        listening = false;
        try { host.stopListening(); } catch (RuntimeException ignored) { }
        removeCallbacks(refreshMap);
        framePending = false;
        updateMap();
    }
    public void refresh() {
        if (released) return;
        int id = preferences.getInt(ID, AppWidgetManager.INVALID_APPWIDGET_ID);
        if (id != AppWidgetManager.INVALID_APPWIDGET_ID) {
            AppWidgetProviderInfo info;
            try { info = manager.getAppWidgetInfo(id); }
            catch (RuntimeException unavailable) { showEmpty("系统小组件暂不可用", false); return; }
            if (info == null || findProvider(info.provider) == null) {
                // A null info can also be temporary (package update/service unavailable).
                // Do not delete a persisted ID merely because it cannot be rendered now.
                showEmpty("高德小组件暂不可用", false); return;
            }
            if (widgetView == null || shownId != id) {
                try {
                    AppWidgetHostView view = host.createView(activity, id, info);
                    clearWidget();
                    widgetView = view; shownId = id;
                    addView(view, new FrameLayout.LayoutParams(-1, -1));
                    if (PROVIDER.equals(info.provider)) {
                        widgetZoomAvailable = supportsWidgetZoom();
                        preview = AmapMapPreview.create(activity, openMap,
                                widgetZoomAvailable ? this::sendWidgetZoom : null);
                        if (preview != null) {
                            preview.setLocation(place);
                            preview.setNight(night);
                            addView(preview, new FrameLayout.LayoutParams(-1, -1));
                        }
                    }
                } catch (RuntimeException unavailable) { showEmpty("高德小组件加载失败", false); return; }
            }
            setStatus("");
            updateSize();
            queueMapUpdate();
            return;
        }
        boolean pending = pendingId() != AppWidgetManager.INVALID_APPWIDGET_ID;
        showEmpty(pending ? "继续添加高德小组件" :
                (getAvailableProviders().isEmpty() ? "未安装支持小组件的高德" : "添加高德小组件"),
                pending || !getAvailableProviders().isEmpty());
    }

    /** Call only for an explicit user action. No automatic permission prompt. */
    public boolean requestBind() {
        ComponentName pending = pendingProvider();
        if (pending != null) return requestBind(pending);
        List<ComponentName> providers = getAvailableProviders();
        if (providers.isEmpty()) { showEmpty("未安装支持小组件的高德", false); return false; }
        return requestBind(providers.get(0));
    }
    public boolean requestBind(ComponentName provider) {
        if (released || activity.isFinishing()) return false;
        if (preferences.getInt(ID, AppWidgetManager.INVALID_APPWIDGET_ID) != AppWidgetManager.INVALID_APPWIDGET_ID) {
            refresh(); // Existing user-selected bindings are replaced only after explicit remove().
            return isBound();
        }
        AppWidgetProviderInfo info = findProvider(provider);
        if (info == null) { showEmpty("未安装支持小组件的高德", false); return false; }
        int id = pendingId();
        if (id != AppWidgetManager.INVALID_APPWIDGET_ID && !provider.equals(pendingProvider())) {
            cancelPending(); id = AppWidgetManager.INVALID_APPWIDGET_ID;
        }
        if (id == AppWidgetManager.INVALID_APPWIDGET_ID) {
            try { id = host.allocateAppWidgetId(); }
            catch (RuntimeException unavailable) { showEmpty("系统小组件暂不可用", false); return false; }
            if (!preferences.edit().putInt(PENDING_ID, id)
                    .putString(PENDING_PROVIDER, provider.flattenToString()).putInt(PENDING_PHASE, PHASE_BIND).commit()) {
                deleteOwnId(id); showEmpty("无法保存小组件设置", false); return false;
            }
        }
        try {
            AppWidgetProviderInfo bound = manager.getAppWidgetInfo(id);
            if (bound != null) {
                if (!provider.equals(bound.provider)) { cancelPending(); refresh(); return false; }
                return configureOrFinish(id, bound);
            }
            if (manager.bindAppWidgetIdIfAllowed(id, provider, options())) return configureOrFinish(id, info);
            preferences.edit().putInt(PENDING_PHASE, PHASE_BIND).commit();
            Intent request = new Intent(AppWidgetManager.ACTION_APPWIDGET_BIND)
                    .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
                    .putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER, provider)
                    .putExtra(AppWidgetManager.EXTRA_APPWIDGET_OPTIONS, options());
            activity.startActivityForResult(request, REQUEST_BIND);
            setStatus("等待系统确认");
            return true;
        } catch (RuntimeException unavailable) {
            cancelPending(); showEmpty("系统未能添加小组件", !getAvailableProviders().isEmpty()); return false;
        }
    }

    public boolean onActivityResult(int request, int result, Intent data) {
        if (request != REQUEST_BIND && request != REQUEST_CONFIGURE) return false;
        if (released) return true;
        int id = pendingId();
        int expectedPhase = request == REQUEST_BIND ? PHASE_BIND : PHASE_CONFIGURE;
        if (id == AppWidgetManager.INVALID_APPWIDGET_ID
                || preferences.getInt(PENDING_PHASE, 0) != expectedPhase) return true;
        int returned = data == null ? id : data.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id);
        if (result != Activity.RESULT_OK || returned != id) {
            cancelPending(); refresh(); return true;
        }
        try {
            AppWidgetProviderInfo info = manager.getAppWidgetInfo(id);
            if (info == null || !info.provider.equals(pendingProvider()) || findProvider(info.provider) == null) {
                cancelPending(); refresh(); return true;
            }
            if (request == REQUEST_BIND) configureOrFinish(id, info);
            else finishBinding(id);
        } catch (RuntimeException unavailable) { cancelPending(); refresh(); }
        return true;
    }

    /** Explicit removal is the only normal operation that deletes a saved binding. */
    public void remove() {
        if (released) return;
        cancelPending();
        int id = preferences.getInt(ID, AppWidgetManager.INVALID_APPWIDGET_ID);
        // Persist removal before contacting the service so a killed Activity cannot reattach it.
        if (!preferences.edit().remove(ID).commit()) { setStatus("无法保存小组件设置"); return; }
        deleteOwnId(id);
        host.forgetViews();
        clearWidget(); refresh();
    }
    /** Stops callbacks and releases Views; keeps the user's bound/pending ID for recreation. */
    public void release() {
        if (released) return;
        stop(); released = true;
        main.removeCallbacks(refreshTask);
        listener = null;
        host.forgetViews(); clearWidget();
    }

    private boolean configureOrFinish(int id, AppWidgetProviderInfo info) {
        if (info.configure == null) return finishBinding(id);
        if (!AMAP_PACKAGE.equals(info.configure.getPackageName())) {
            cancelPending(); refresh(); return false;
        }
        try {
            ActivityInfo config = activity.getPackageManager().getActivityInfo(info.configure, 0);
            if (!config.enabled || !config.applicationInfo.enabled || !config.exported
                    || (config.permission != null && activity.checkCallingOrSelfPermission(config.permission)
                    != PackageManager.PERMISSION_GRANTED)) {
                cancelPending(); refresh(); return false;
            }
            if (!preferences.edit().putInt(PENDING_PHASE, PHASE_CONFIGURE).commit()) {
                cancelPending(); return false;
            }
            Intent configure = new Intent(AppWidgetManager.ACTION_APPWIDGET_CONFIGURE).setComponent(info.configure)
                    .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id);
            activity.startActivityForResult(configure, REQUEST_CONFIGURE);
            setStatus("完成高德小组件设置");
            return true;
        } catch (PackageManager.NameNotFoundException | RuntimeException unavailable) {
            cancelPending(); refresh(); return false;
        }
    }
    private boolean finishBinding(int id) {
        if (id != pendingId()) return false;
        if (!preferences.edit().putInt(ID, id).remove(PENDING_ID).remove(PENDING_PROVIDER)
                .remove(PENDING_PHASE).commit()) { setStatus("无法保存小组件设置"); return false; }
        refresh(); return isBound();
    }
    private int pendingId() { return preferences.getInt(PENDING_ID, AppWidgetManager.INVALID_APPWIDGET_ID); }
    private ComponentName pendingProvider() {
        String value = preferences.getString(PENDING_PROVIDER, "");
        return value.isEmpty() ? null : ComponentName.unflattenFromString(value);
    }
    private void cancelPending() {
        int id = pendingId();
        if (preferences.edit().remove(PENDING_ID).remove(PENDING_PROVIDER).remove(PENDING_PHASE).commit())
            deleteOwnId(id);
    }
    private void deleteOwnId(int id) {
        if (id == AppWidgetManager.INVALID_APPWIDGET_ID) return;
        try { host.deleteAppWidgetId(id); } catch (RuntimeException ignored) { }
    }
    private AppWidgetProviderInfo findProvider(ComponentName component) {
        return findProvider(activity, component);
    }
    private static AppWidgetProviderInfo findProvider(Context context, ComponentName component) {
        if (!PROVIDER.equals(component) && !PROVIDER_TWO_X_THREE.equals(component)) return null;
        try {
            PackageManager pm = context.getPackageManager();
            ActivityInfo receiver = pm.getReceiverInfo(component, 0);
            if (!receiver.enabled || !receiver.applicationInfo.enabled) return null;
            List<AppWidgetProviderInfo> installed = AppWidgetManager.getInstance(context).getInstalledProviders();
            if (installed != null) for (AppWidgetProviderInfo info : installed)
                if (info != null && component.equals(info.provider)) return info;
        } catch (PackageManager.NameNotFoundException | RuntimeException unavailable) { }
        return null;
    }
    private Bundle options() {
        Bundle options = new Bundle();
        options.putInt(AppWidgetManager.OPTION_APPWIDGET_HOST_CATEGORY, AppWidgetProviderInfo.WIDGET_CATEGORY_HOME_SCREEN);
        return options;
    }
    @Override protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
        super.onSizeChanged(width, height, oldWidth, oldHeight);
        updateSize();
        queueMapUpdate();
    }
    private void updateSize() {
        if (released || widgetView == null || getWidth() <= 0 || getHeight() <= 0) return;
        float density = getResources().getDisplayMetrics().density;
        int width = Math.max(1, (int) (getWidth() / density));
        int height = Math.max(1, (int) (getHeight() / density));
        if (width == lastWidthDp && height == lastHeightDp) return;
        try {
            widgetView.updateAppWidgetSize(options(), width, height, width, height);
            lastWidthDp = width; lastHeightDp = height;
        } catch (RuntimeException ignored) { }
    }
    private void queueMapUpdate() {
        if (released || !listening || framePending) return;
        framePending = true;
        postOnAnimation(refreshMap);
    }
    private void updateMap() {
        framePending = false;
        boolean covered = false;
        if (widgetView != null && preview != null && listening) {
            try { covered = preview.update(widgetView); }
            catch (RuntimeException unsupportedFrame) {
                // Surface the original RemoteViews for unknown provider layouts.
                covered = false;
            }
        }
        if (preview != null && !covered) preview.clear();
        if (widgetView != null) {
            widgetView.setAlpha(covered ? 0f : 1f);
            widgetView.setImportantForAccessibility(covered ? IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                    : IMPORTANT_FOR_ACCESSIBILITY_AUTO);
        }
    }
    private void clearWidget() {
        removeCallbacks(refreshMap);
        framePending = false;
        if (preview != null) preview.clear();
        preview = null;
        widgetZoomAvailable = false;
        removeAllViews(); widgetView = null;
        shownId = AppWidgetManager.INVALID_APPWIDGET_ID;
        lastWidthDp = lastHeightDp = -1;
    }
    private void showEmpty(String message, boolean canAdd) {
        clearWidget();
        LinearLayout empty = new LinearLayout(activity);
        empty.setOrientation(LinearLayout.VERTICAL); empty.setGravity(Gravity.CENTER);
        TextView label = new TextView(activity); label.setText(message); label.setGravity(Gravity.CENTER);
        label.setTextColor(0xffedfff9);
        empty.setBackgroundColor(0xff103c31);
        empty.addView(label, new LinearLayout.LayoutParams(-1, -2));
        if (canAdd) {
            Button add = new Button(activity); add.setText(pendingId() == AppWidgetManager.INVALID_APPWIDGET_ID ? "添加青瓷地图" : "继续");
            add.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View view) { requestBind(); }
            });
            empty.addView(add, new LinearLayout.LayoutParams(-2, -2));
        }
        addView(empty, new FrameLayout.LayoutParams(-1, -1)); setStatus(message);
    }
    private void setStatus(String value) { status = value; notifyStatus(); }
    private void notifyStatus() { if (listener != null) listener.onStatusChanged(status, isBound()); }

    private final class Host extends AppWidgetHost {
        Host(Context context) { super(context, HOST_ID); }
        @Override protected AppWidgetHostView onCreateView(Context context, int id, AppWidgetProviderInfo info) {
            return new AppWidgetHostView(context) {
                @Override public void updateAppWidget(RemoteViews views) {
                    super.updateAppWidget(views);
                    queueMapUpdate();
                }
            };
        }
        void forgetViews() { clearViews(); }
        @Override protected void onProvidersChanged() {
            super.onProvidersChanged(); changed();
        }
        @Override protected void onProviderChanged(int id, AppWidgetProviderInfo info) {
            super.onProviderChanged(id, info); changed();
        }
        @Override public void onAppWidgetRemoved(int id) {
            // A service-confirmed removed ID is truly invalid; never infer this from null info.
            if (released) return;
            if (id == preferences.getInt(ID, AppWidgetManager.INVALID_APPWIDGET_ID)) preferences.edit().remove(ID).commit();
            if (id == pendingId()) preferences.edit().remove(PENDING_ID).remove(PENDING_PROVIDER).remove(PENDING_PHASE).commit();
            changed();
        }
        private void changed() {
            if (!released) { main.removeCallbacks(refreshTask); main.post(refreshTask); }
        }
    }
}
