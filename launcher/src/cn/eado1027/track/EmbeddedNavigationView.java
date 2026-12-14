package cn.eado1027.track;

import android.app.ActivityManager;
import android.app.Activity;
import android.app.ActivityOptions;
import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.SurfaceTexture;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.Gravity;
import android.view.GestureDetector;
import android.view.InputEvent;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * Displays a real navigation Activity on a Surface owned by this panel. Accepted
 * launch requests and actual rendered frames are tracked independently. Ordinary
 * builds use the explicitly activated shell helper when the ROM blocks embedding.
 */
public final class EmbeddedNavigationView extends LinearLayout {
    private static final String TAG = "EadoNavigation";
    public interface StatusListener {
        void onStatusChanged(String status, boolean embedded, boolean interactive);
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private final FrameLayout viewport;
    private final TextView empty;
    private final ProgressBar loading;
    private final Runnable bridgeObserver;
    private TextureView texture;
    private SurfaceView holderView;
    private SurfaceHolder.Callback holderCallback;
    private Surface surface;
    private boolean ownsSurface;
    private VirtualDisplay display;
    private View systemActivityView;
    private String navigationPackage = "com.autonavi.amapauto";
    private String status = "等待打开导航";
    private StatusListener listener;
    private Runnable frameTimeoutListener;
    private boolean started, released, launchAccepted, embedded, interactive, usingShell;
    private boolean reembedOnResume;
    private boolean preparing, beginQueued;
    private boolean bootstrapRequested, coldStartCancelled, coldRecoveryPending;
    private int displayId = -1, contentWidth, contentHeight, generation;
    private long launchedAt;
    private long bridgeLease;
    private long readyDeadline;
    private Runnable readyWork;
    private long lastFrameProbeAt;
    private int frameProbeGeneration = -1;
    private Object inputManager, inputForwarder;
    private Method injectEvent, setDisplayId, forwardEvent;
    private Runnable resizeWork;
    private Runnable holderProbeWork;
    private int holderProbeAttempts;
    private boolean holderProbeInFlight;
    private int directLaunchGeneration = -1;
    private PendingIntent directLaunch;
    private HolderResizePulses holderResizePulses;
    private boolean holderAppOwned;

    public EmbeddedNavigationView(Context context) {
        super(context);
        setOrientation(VERTICAL);
        setBackgroundColor(Color.rgb(13, 21, 33));
        viewport = new FrameLayout(context);
        viewport.setClipChildren(true);
        addView(viewport, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        empty = new TextView(context);
        empty.setGravity(Gravity.CENTER);
        empty.setTextColor(Color.rgb(168, 190, 211));
        empty.setTextSize(DesktopFullscreen.hasVehicleBar() ? 24 : 18);
        empty.setPadding(dp(24), dp(20), dp(24), dp(20));
        empty.setText("");
        viewport.addView(empty, new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        loading = new ProgressBar(context);
        viewport.addView(loading, new FrameLayout.LayoutParams(dp(32), dp(32), Gravity.CENTER));
        bridgeObserver = new Runnable() {
            @Override public void run() {
                if (released) return;
                // A healthy app-owned display does not depend on shell lifetime.
                if (holderAppOwned) return;
                // A Binder reconnect is not an explicit request to undo a user
                // takeover. Keep cancellation latched until refresh() is chosen.
                if (started) reconnectBackend();
                else if (preparing) queueBegin();
            }
        };
        NavigationBridgeClient.observe(bridgeObserver);
        applyNight(false);
        DesktopStartupController.get(context).registerNavigationView(this);
    }

    public void applyNight(boolean night) {
        setBackgroundColor(night ? 0xFF17222B : 0xFFF3F7F9);
        int secondary = night ? 0xFFA5B8C4 : 0xFF6B808D;
        // The placeholder must never obscure real TextureView frames. Pixel
        // readback is a diagnostic, not a prerequisite for displaying the map.
        empty.setBackgroundColor(Color.TRANSPARENT);
        empty.setTextColor(secondary);
    }

    public void setStatusListener(StatusListener value) {
        listener = value;
        if (value != null) value.onStatusChanged(status, embedded, interactive);
    }
    public void setFrameTimeoutListener(Runnable value) { frameTimeoutListener = value; }
    public String getStatus() { return status; }
    public boolean isEmbedded() { return embedded; }
    public boolean isInteractive() { return interactive; }
    public String getBackendName() { return holderView != null ? holderAppOwned ? "app-surface-view" : "shell-surface-view" : usingShell ? "shell-display" : systemActivityView != null ? "activity-view" : "virtual-display"; }

    public void setNavigationPackage(String value) {
        String next = value == null ? "" : value.trim();
        if (next.equals(navigationPackage)) return;
        navigationPackage = next;
        if (started) {
            clearBackend(true);
            startEmbedding();
        }
        else if (texture != null || holderView != null || displayId >= 0 || systemActivityView != null) {
            // A prepared container belongs to its configured package too. Never
            // start the old package if selection changed before the +1s step.
            clearBackend();
            if (preparing) queueBegin();
        } else if (NavigationBridgeClient.isAvailable()) NavigationBridgeClient.release(0);
    }

    /** Called after the fixed Amap/music/return startup sequence, never on a timer loop. */
    public void startEmbedding() {
        if (released) return;
        started = true;
        preparing = false;
        if (launchAccepted) return;
        queueBegin();
    }

    /** Warm only the Surface/display, never the navigation app before the +1s step. */
    void prepareForStartup(String configuredPackage) {
        if (released || started || !navigationPackage.equals(configuredPackage)) return;
        preparing = true;
        queueBegin();
    }

    /** Invoked solely by StartupSequence's MAP step, after its one-second delay. */
    boolean launchPreparedForStartup(String configuredPackage) {
        if (released || !navigationPackage.equals(configuredPackage) || (!usingShell && !holderAppOwned)
                || (usingShell && !NavigationBridgeClient.isAvailable()) || displayId < 0 || !backendSurfaceReady()) return false;
        try {
            if (tryDirectHolderLaunch(generation)) {
                preparing = false;
                started = true;
                markLaunchAccepted(generation);
                return true;
            }
            if (holderAppOwned) {
                if (directLaunchGeneration == generation) fallbackHolderToShell(generation, holderView);
                return launchAccepted;
            }
            // No MainMapActivity yet: leave all preparation state intact and let
            // StartupSequence issue its existing default-screen +1s MAP intent.
            if (!NavigationBridgeClient.startIfReady(bridgeLease)) return false;
            preparing = false;
            started = true;
            if (!launchAccepted) markLaunchAccepted(generation);
            return true;
        }
        catch (Exception | LinkageError failure) {
            deferBackendFailure(generation, backendOwner(), "导航暂未连接");
            return false;
        }
    }

    private void queueBegin() {
        if (beginQueued || released) return;
        beginQueued = true;
        main.post(new Runnable() { @Override public void run() { beginQueued = false; begin(); } });
    }

    @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if ((started || preparing) && w >= 64 && h >= 64 && texture == null && holderView == null) queueBegin();
    }

    public void refresh() {
        if (released) return;
        coldStartCancelled = false;
        coldRecoveryPending = false;
        reembedOnResume = false;
        reconnectBackend();
    }

    private void reconnectBackend() {
        if (released) return;
        started = true;
        clearBackend(false);
        startEmbedding();
    }

    public void onHostResume() {
        // A return to Home may reattach an already-ready task, but it must not
        // launch a new full-screen bootstrap after explicit user cancellation.
        if (coldStartCancelled && !released && started && !launchAccepted) queueBegin();
        if (!started && !released) {
            startEmbedding();
            return;
        }
        if (reembedOnResume && started && !released) {
            reembedOnResume = false;
            reconnectBackend();
            return;
        }
        // A failed attempt stays put until explicit reload, package change or
        // newly activated helper. Host resume must not create an app-launch loop.
    }

    /** Explicit user takeover only; never cancel merely because our bootstrap paused Home. */
    public void cancelPendingColdStart() {
        cancelHolderResizePulses(true);
        if (!coldRecoveryPending && readyWork == null && !NavigationBridgeClient.hasPendingBootstrap()) return;
        boolean ready = (usingShell || NavigationBridgeClient.hasPendingBootstrap())
                && NavigationBridgeClient.cancelBootstrapAndCheckReady(bridgeLease);
        coldStartCancelled = !ready;
        coldRecoveryPending = false;
        if (readyWork != null) main.removeCallbacks(readyWork);
        readyWork = null;
        readyDeadline = 0;
        if (ready && started && displayId >= 0 && backendSurfaceReady()) {
            if (!launchAccepted) markLaunchAccepted(generation);
            if (texture != null && hasVisibleContent(texture)) status("导航画面已载入", true, interactive);
            else if (holderView != null) queueHolderProbe(generation, holderView, 0);
        }
    }

    public void release() {
        released = true;
        started = false;
        preparing = false;
        DesktopStartupController.get(getContext()).unregisterNavigationView(this);
        NavigationBridgeClient.unobserve(bridgeObserver);
        main.removeCallbacksAndMessages(null);
        beginQueued = false;
        boolean changingConfiguration = getContext() instanceof Activity
                && ((Activity) getContext()).isChangingConfigurations();
        clearBackend(!changingConfiguration);
    }

    @Override protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        if (visibility != VISIBLE) cancelHolderResizePulses(true);
        if (visibility == VISIBLE && reembedOnResume && started && !released) {
            main.post(new Runnable() { @Override public void run() { onHostResume(); } });
        }
    }

    private void begin() {
        if (released || (!started && !preparing) || launchAccepted || systemActivityView != null) return;
        // Optional early preparation is useful only with the ready shell helper.
        // Ordinary permission probing remains at the explicit launch boundary.
        if (!started && !NavigationBridgeClient.isAvailable() && !appOwnedHolderProfile()) return;
        if (displayId >= 0) {
            if (started) {
                try { launchPreparedDisplay(generation); }
                catch (Exception | LinkageError failure) { deferBackendFailure(generation, backendOwner(), "导航暂未连接"); }
            }
            return;
        }
        if (texture != null || holderView != null) return;
        Intent intent = navigationIntent();
        if (intent == null) { fail("请先在设置中选择已安装的高德地图"); return; }
        if (Build.VERSION.SDK_INT < 26) {
            fail("当前系统请使用全屏导航");
            return;
        }
        if (viewport.getWidth() < 64 || viewport.getHeight() < 64) {
            // The next real layout callback queues the work, with no polling delay.
            return;
        }
        usingShell = NavigationBridgeClient.isAvailable();
        if (appOwnedHolderProfile()) {
            holderAppOwned = true;
            usingShell = false;
            createHolderBackend();
            return;
        }
        if (DesktopFullscreen.hasVehicleBar() && Build.VERSION.SDK_INT == 28 && usingShell) {
            createHolderBackend();
            return;
        }
        // Android 8.1/9 ActivityView initializes input forwarding from a Surface
        // callback. Do not instantiate it without its documented permission: a
        // SecurityException inside that framework callback cannot be caught here.
        if (!usingShell && Build.VERSION.SDK_INT <= 28
                && getContext().checkCallingOrSelfPermission("android.permission.INJECT_EVENTS") == PackageManager.PERMISSION_GRANTED
                && trySystemActivityView(intent)) return;
        createTextureBackend();
    }

    private boolean trySystemActivityView(final Intent intent) {
        try {
            Class<?> type = Class.forName("android.app.ActivityView");
            final View view = (View) type.getConstructor(Context.class).newInstance(getContext());
            systemActivityView = view;
            viewport.addView(view, 0, new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
            status("正在准备导航容器", false, false);
            final int request = ++generation;
            final long deadline = SystemClock.uptimeMillis() + 5000;
            main.post(new Runnable() {
                @Override public void run() {
                    if (request != generation || released || systemActivityView != view) return;
                    try {
                        int id = activityViewDisplayId(view);
                        if (id < 0) throw new IllegalStateException("Container not ready");
                        view.getClass().getMethod("startActivity", Intent.class).invoke(view, intent);
                        displayId = id;
                        launchAccepted = true;
                        empty.setVisibility(GONE);
                        loading.setVisibility(GONE);
                        // AOSP's container has no public frame callback. Report the
                        // accepted request, without claiming pixel/touch verification.
                        status("导航容器已打开，画面请在车机确认", false, false);
                    } catch (Exception e) {
                        if (SystemClock.uptimeMillis() < deadline) main.postDelayed(this, 200);
                        else {
                            clearBackend();
                            createTextureBackend();
                        }
                    }
                }
            });
            return true;
        } catch (Exception | LinkageError e) {
            if (systemActivityView != null) viewport.removeView(systemActivityView);
            systemActivityView = null;
            return false;
        }
    }

    private int activityViewDisplayId(View view) throws Exception {
        try { return (Integer) view.getClass().getMethod("getVirtualDisplayId").invoke(view); }
        catch (NoSuchMethodException e) {
            Field f = view.getClass().getDeclaredField("mVirtualDisplay");
            f.setAccessible(true);
            VirtualDisplay vd = (VirtualDisplay) f.get(view);
            return vd == null ? -1 : vd.getDisplay().getDisplayId();
        }
    }

    /** Android 9 vehicle compositor path: a bounded, ordinary child SurfaceView. */
    private void createHolderBackend() {
        if (released || holderView != null || texture != null) return;
        final int request = ++generation;
        final SurfaceView owner = new SurfaceView(getContext()) {
            @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
                super.onSizeChanged(w, h, oldw, oldh);
                main.post(() -> updateHolderSurface(request, this));
            }
        };
        holderView = owner;
        // Keep the surface behind this window, inside the map's own rectangle.
        // It must never become an on-top overlay over music or vehicle controls.
        owner.setZOrderOnTop(false);
        owner.setZOrderMediaOverlay(false);
        owner.getHolder().setFormat(android.graphics.PixelFormat.TRANSPARENT);
        holderCallback = new SurfaceHolder.Callback() {
            @Override public void surfaceCreated(SurfaceHolder holder) {
                main.post(() -> updateHolderSurface(request, owner));
            }
            @Override public void surfaceChanged(SurfaceHolder holder, int format, int w, int h) {
                main.post(() -> updateHolderSurface(request, owner));
            }
            @Override public void surfaceDestroyed(SurfaceHolder holder) {
                if (request != generation || holderView != owner) return;
                reembedOnResume = started && !released;
                // As for TextureView, never tear down a framework surface inline.
                deferBackendFailure(request, owner, "导航画面已暂停，返回桌面后重新连接", true);
            }
        };
        owner.getHolder().addCallback(holderCallback);
        GestureDetector fullscreenTap = new GestureDetector(getContext(), new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent event) { return true; }
            @Override public boolean onSingleTapUp(MotionEvent event) { openFullscreen(); return true; }
        });
        owner.setClickable(true);
        owner.setOnTouchListener((view, event) -> {
            // This vehicle's display-specific input routing is unverified.
            fullscreenTap.onTouchEvent(event);
            return true;
        });
        viewport.addView(owner, 0, new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        empty.setVisibility(GONE);
        empty.setText("");
        loading.setVisibility(VISIBLE);
        status("正在载入导航画面", false, false);
    }

    private void updateHolderSurface(final int request, final SurfaceView owner) {
        if (!isCurrentHolder(request, owner) || (!started && !preparing)) return;
        HolderResizePulses pulses = holderResizePulses;
        if (pulses != null) {
            if (owner.getWidth() != pulses.viewWidth || owner.getHeight() != pulses.viewHeight)
                cancelHolderResizePulses(true);
            else if (pulses.active) return;
        }
        final int w = bufferDimension(owner.getWidth()), h = bufferDimension(owner.getHeight());
        if (w < 64 || h < 64) return;
        SurfaceHolder holder = owner.getHolder();
        if (holder.getSurfaceFrame().width() != w || holder.getSurfaceFrame().height() != h) {
            holder.setFixedSize(w, h);
            return; // Wait for the holder's actual new buffer size, not just layout.
        }
        if (!holder.getSurface().isValid()) return;
        if (displayId < 0) {
            attachDisplay(holder.getSurface(), false, w, h, request, owner);
            return;
        }
        if (w == contentWidth && h == contentHeight) return;
        if (resizeWork != null) main.removeCallbacks(resizeWork);
        resizeWork = new Runnable() {
            @Override public void run() {
                resizeWork = null;
                if (!isCurrentHolder(request, owner) || !backendSurfaceReady()) return;
                try {
                    resizeCurrentDisplay(bridgeLease, w, h);
                    contentWidth = w; contentHeight = h;
                    queueHolderProbe(request, owner, 100);
                } catch (Exception | LinkageError failure) {
                    deferBackendFailure(request, owner, "导航尺寸调整失败");
                }
            }
        };
        main.postDelayed(resizeWork, 100);
    }

    private boolean isCurrentHolder(int request, SurfaceView owner) {
        return request == generation && !released && holderView == owner;
    }

    private View backendOwner() { return holderView != null ? holderView : texture; }

    private boolean backendSurfaceReady() {
        return surface != null && surface.isValid()
                && (holderView != null || (texture != null && texture.isAvailable()));
    }

    private boolean appOwnedHolderProfile() {
        if (Build.VERSION.SDK_INT != 28 || !DesktopFullscreen.hasVehicleBar()
                || !"com.autonavi.amapautolite".equals(navigationPackage)) return false;
        try {
            String version = getContext().getPackageManager().getPackageInfo(navigationPackage, 0).versionName;
            return version != null && version.startsWith("9.5.");
        } catch (PackageManager.NameNotFoundException | RuntimeException unavailable) { return false; }
    }

    private void resizeCurrentDisplay(long lease, int width, int height) throws Exception {
        if (usingShell) NavigationBridgeClient.resize(lease, width, height, density());
        else if (display != null) display.resize(width, height, density());
        else throw new IllegalStateException("Navigation display unavailable");
    }

    private boolean fallbackHolderToShell(int request, SurfaceView owner) {
        if (!holderAppOwned || !isCurrentHolder(request, owner) || surface == null || !surface.isValid()) return false;
        if (!NavigationBridgeClient.isAvailable()) {
            Log.w(TAG, "holder owner=app rejected; shell fallback unavailable generation=" + request);
            return false;
        }
        Log.i(TAG, "holder owner=app rejected; fallback owner=shell generation=" + request);
        if (display != null) try { display.release(); } catch (RuntimeException ignored) { }
        display = null;
        displayId = -1;
        holderAppOwned = false;
        usingShell = true;
        attachDisplay(surface, false, contentWidth, contentHeight, request, owner);
        return true;
    }

    private void queueHolderProbe(final int request, final SurfaceView owner, long delay) {
        if (!isCurrentHolder(request, owner) || !launchAccepted || embedded || holderProbeInFlight
                || holderProbeWork != null || holderProbeAttempts >= 16) return;
        holderProbeWork = new Runnable() {
            @Override public void run() {
                holderProbeWork = null;
                if (!isCurrentHolder(request, owner) || !launchAccepted || embedded || !backendSurfaceReady()) return;
                if (holderResizePulses != null && holderResizePulses.active) {
                    queueHolderProbe(request, owner, 100);
                    return;
                }
                final Bitmap sample = Bitmap.createBitmap(32, 24, Bitmap.Config.ARGB_8888);
                final int attempt = ++holderProbeAttempts;
                holderProbeInFlight = true;
                try {
                    PixelCopyApi24.copy(surface, sample, result -> {
                        try {
                            if (!isCurrentHolder(request, owner)) return;
                            holderProbeInFlight = false;
                            if (holderResizePulses != null && holderResizePulses.active) return;
                            boolean visible = result == 0 && hasVisibleContent(sample);
                            if (attempt == 1 || attempt % 4 == 0 || visible)
                                Log.i(TAG, "holder frame display=" + displayId + " result=" + result
                                        + " content=" + visible + " attempt=" + attempt + " generation=" + request);
                            if (visible) status("导航画面已载入", true, false);
                            else queueHolderProbe(request, owner, 450);
                        } finally { sample.recycle(); }
                    }, main);
                } catch (RuntimeException | LinkageError failure) {
                    holderProbeInFlight = false;
                    sample.recycle();
                    Log.w(TAG, "holder frame copy failed: " + failure.getClass().getSimpleName());
                    queueHolderProbe(request, owner, 450);
                }
            }
        };
        main.postDelayed(holderProbeWork, delay);
    }

    private interface CopyResult { void complete(int result); }
    private static final class PixelCopyApi24 {
        static void copy(Surface source, Bitmap target, final CopyResult callback, Handler handler) {
            android.view.PixelCopy.request(source, target, callback::complete, handler);
        }
    }

    private void createTextureBackend() {
        if (released || texture != null) return;
        final int request = ++generation;
        final TextureView owner = new TextureView(getContext());
        texture = owner;
        owner.setOpaque(true);
        owner.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
            @Override public void onSurfaceTextureAvailable(final SurfaceTexture st, final int w, final int h) {
                // This callback can run inside TextureView.getTextureLayer(). A
                // launch failure must never remove this View before that framework
                // method has finished assigning/configuring its TextureLayer.
                main.post(new Runnable() {
                    @Override public void run() {
                        if (isCurrentSurface(request, owner, st) && (started || preparing))
                            createDisplay(st, w, h, request);
                    }
                });
            }
            @Override public void onSurfaceTextureSizeChanged(final SurfaceTexture st, final int w, final int h) {
                final int bufferWidth = bufferDimension(w), bufferHeight = bufferDimension(h);
                main.post(new Runnable() {
                    @Override public void run() {
                        if (!isCurrentSurface(request, owner, st) || w < 64 || h < 64 || displayId < 0
                                || (bufferWidth == contentWidth && bufferHeight == contentHeight)) return;
                        if (resizeWork != null) main.removeCallbacks(resizeWork);
                        resizeWork = new Runnable() {
                            @Override public void run() {
                                resizeWork = null;
                                if (!isCurrentSurface(request, owner, st) || displayId < 0) return;
                                try {
                                    st.setDefaultBufferSize(w, h);
                                    st.setDefaultBufferSize(bufferWidth, bufferHeight);
                                    if (usingShell) NavigationBridgeClient.resize(bridgeLease, bufferWidth, bufferHeight, density());
                                    else if (display != null) display.resize(bufferWidth, bufferHeight, density());
                                    contentWidth = bufferWidth; contentHeight = bufferHeight;
                                } catch (Exception e) {
                                    deferBackendFailure(request, owner, "导航尺寸调整失败");
                                }
                            }
                        };
                        // Drag/layout animations may resize each frame. Let the
                        // final size settle before reconfiguring Amap's GL window.
                        main.postDelayed(resizeWork, 100);
                    }
                });
            }
            @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture st) {
                if (request == generation && texture == owner) {
                    // Returning true leaves SurfaceTexture ownership with the
                    // framework. Only invalidate state now; defer the producer,
                    // VirtualDisplay and View cleanup until its callback returns.
                    reembedOnResume = started && !released;
                    deferBackendFailure(request, owner, "导航画面已暂停，返回桌面后重新连接", true);
                }
                return true;
            }
            @Override public void onSurfaceTextureUpdated(final SurfaceTexture st) {
                if (request != generation || frameProbeGeneration == request) return;
                frameProbeGeneration = request;
                // getBitmap itself accesses TextureView's hardware layer. Probe
                // outside onSurfaceTextureUpdated/draw rather than re-entering it.
                main.post(new Runnable() {
                    @Override public void run() {
                        if (frameProbeGeneration == request) frameProbeGeneration = -1;
                        if (!isCurrentSurface(request, owner, st) || !launchAccepted || embedded) return;
                        long now = SystemClock.uptimeMillis();
                        if (lastFrameProbeAt != 0 && now - lastFrameProbeAt < 120) return;
                        lastFrameProbeAt = now;
                        if (hasVisibleContent(owner)) {
                            empty.setVisibility(GONE);
                            status("导航画面已载入", true, interactive);
                        }
                    }
                });
            }
        });
        GestureDetector fullscreenTap = new GestureDetector(getContext(), new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent event) { return true; }
            @Override public boolean onSingleTapUp(MotionEvent event) { openFullscreen(); return true; }
        });
        texture.setOnTouchListener(new OnTouchListener() {
            @Override public boolean onTouch(View view, MotionEvent event) {
                // A blank display has no valid touch target. This Changan ROM
                // can also dispatch forwarded coordinates to the primary UI.
                if (!embedded || !launchAccepted || displayId < 0 || DesktopFullscreen.hasVehicleBar())
                    return fullscreenTap.onTouchEvent(event);
                MotionEvent copy = MotionEvent.obtain(event);
                try {
                    Matrix matrix = new Matrix();
                    matrix.setScale(contentWidth / (float) Math.max(1, view.getWidth()),
                            contentHeight / (float) Math.max(1, view.getHeight()));
                    copy.transform(matrix);
                    boolean accepted = usingShell ? NavigationBridgeClient.input(bridgeLease, copy) : inject(copy);
                    if (accepted) {
                        if (!interactive) status(embedded ? "导航画面已载入" : "导航已响应触控，等待画面", embedded, true);
                    } else status("当前地图仅供查看，请使用全屏导航操作", embedded, false);
                } catch (Exception e) {
                    status("当前地图仅供查看，请使用全屏导航操作", embedded, false);
                } finally { copy.recycle(); }
                return true;
            }
        });
        viewport.addView(texture, 0, new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        empty.setVisibility(GONE);
        empty.setText("");
        loading.setVisibility(VISIBLE);
        status(usingShell ? "正在载入导航画面" : "正在检查导航嵌入支持", false, false);
    }

    private void createDisplay(SurfaceTexture st, int w, int h, final int request) {
        if (w < 64 || h < 64) { fail("导航区域过小，请调整桌面布局"); return; }
        w = bufferDimension(w);
        h = bufferDimension(h);
        try {
            st.setDefaultBufferSize(w, h);
            attachDisplay(new Surface(st), true, w, h, request, texture);
        } catch (Exception | LinkageError failure) {
            deferBackendFailure(request, texture, "导航暂未连接");
        }
    }

    private void attachDisplay(Surface supplied, boolean owned, int w, int h, final int request, View owner) {
        try {
            contentWidth = w; contentHeight = h;
            surface = supplied;
            ownsSurface = owned;
            if (usingShell) {
                NavigationBridgeClient.Attachment attachment = NavigationBridgeClient.attach(surface, w, h, density(), navigationPackage);
                displayId = attachment.displayId;
                bridgeLease = attachment.lease;
            } else {
                DisplayManager manager = (DisplayManager) getContext().getSystemService(Context.DISPLAY_SERVICE);
                int displayFlags = DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC | DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY;
                if (!holderAppOwned) displayFlags |= 256; // Existing non-holder backend lifetime.
                display = manager.createVirtualDisplay("1027EADO navigation", w, h, density(), surface, displayFlags);
                if (display == null) throw new IllegalStateException("No display");
                displayId = display.getDisplay().getDisplayId();
                if (!holderAppOwned) prepareInput(displayId);
            }
            Log.i(TAG, "surface attached display=" + displayId + " size=" + w + "x" + h
                    + " shell=" + usingShell + " holder=" + (holderView != null) + " generation=" + request);
            if (holderView != null) Log.i(TAG, "holder owner=" + (holderAppOwned ? "app" : "shell")
                    + " display=" + displayId + " generation=" + request);
            if (started) launchPreparedDisplay(request);
        } catch (Exception | LinkageError e) {
            if (holderAppOwned) Log.w(TAG, "holder owner=app attach failed: "
                    + e.getClass().getSimpleName() + ": " + e.getMessage());
            if (holderAppOwned && holderView != null && fallbackHolderToShell(request, holderView)) return;
            deferBackendFailure(request, owner, usingShell ? "导航暂未连接"
                    : "可从导航入口打开地图");
        }
    }

    private void launchPreparedDisplay(final int request) throws Exception {
            if (launchAccepted || displayId < 0) return;
            if (tryDirectHolderLaunch(request)) {
                markLaunchAccepted(request);
                return;
            }
            if (holderAppOwned) {
                if (directLaunchGeneration != request) waitForReadyTask(request);
                else if (!fallbackHolderToShell(request, holderView)) fail("导航暂未连接，可使用高德桌面小组件");
                return;
            }
            if (usingShell) {
                if (!NavigationBridgeClient.startIfReady(bridgeLease)) {
                    if (coldStartCancelled) return;
                    coldRecoveryPending = true;
                    if (!bootstrapRequested && (!(getContext() instanceof Activity)
                            || ((Activity) getContext()).hasWindowFocus())) {
                        bootstrapRequested = true;
                        NavigationBridgeClient.bootstrapIfNeeded(bridgeLease);
                    }
                    waitForReadyTask(request);
                    return;
                }
            }
            else {
                Intent launch = navigationIntent();
                if (launch == null) throw new IllegalStateException("Navigation missing");
                ActivityManager activities = (ActivityManager) getContext().getSystemService(Context.ACTIVITY_SERVICE);
                if (Build.VERSION.SDK_INT >= 29
                        && !activities.isActivityStartAllowedOnDisplay(getContext(), displayId, launch))
                    throw new SecurityException("Embedding unavailable");
                ActivityOptions options = ActivityOptions.makeBasic();
                options.setLaunchDisplayId(displayId);
                getContext().startActivity(launch, options.toBundle());
            }
            markLaunchAccepted(request);
    }

    /** Ordinary app-owned PendingIntent route used by qzm on Android 9. */
    private boolean tryDirectHolderLaunch(int request) {
        if (Build.VERSION.SDK_INT != 28 || !DesktopFullscreen.hasVehicleBar() || holderView == null
                || !isCurrentHolder(request, holderView) || displayId < 0
                || !backendSurfaceReady() || (usingShell && (bridgeLease == 0 || !NavigationBridgeClient.isAvailable()))
                || (!usingShell && (!holderAppOwned || display == null || !display.getDisplay().isValid()
                        || display.getDisplay().getDisplayId() != displayId))
                || directLaunchGeneration == request || coldStartCancelled || !isShown()
                || getWindowVisibility() != VISIBLE || !(getContext() instanceof Activity)
                || !((Activity) getContext()).hasWindowFocus()
                || !"com.autonavi.amapautolite".equals(navigationPackage)) return false;
        directLaunchGeneration = request;
        try {
            PackageManager pm = getContext().getPackageManager();
            PackageInfo app = pm.getPackageInfo(navigationPackage, 0);
            if (app.versionName == null || !app.versionName.startsWith("9.5.")) return false;
            ComponentName target = new ComponentName(navigationPackage, "com.autonavi.amapauto.MainMapActivity");
            ActivityInfo info = pm.getActivityInfo(target, 0);
            if (!info.enabled || !info.applicationInfo.enabled || !info.exported
                    || (info.permission != null && getContext().checkCallingOrSelfPermission(info.permission)
                    != PackageManager.PERMISSION_GRANTED)) return false;
            // The existing helper validates the active lease; unchanged dimensions
            // make this a no-op rather than allowing a stale panel to launch.
            resizeCurrentDisplay(bridgeLease, contentWidth, contentHeight);
            Intent intent = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                    .setComponent(target).setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            ActivityOptions options = ActivityOptions.makeBasic();
            options.setLaunchDisplayId(displayId);
            directLaunch = PendingIntent.getActivity(getContext(), 19463, intent,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            directLaunch.send(getContext(), 0, null, null, null, null, options.toBundle());
            Log.i(TAG, "direct holder launch sent component=" + target.flattenToShortString()
                    + " owner=" + (holderAppOwned ? "app" : "shell") + " display=" + displayId + " generation=" + request);
            holderResizePulses = new HolderResizePulses(request, holderView);
            main.postDelayed(holderResizePulses.first, 100);
            main.postDelayed(holderResizePulses.second, 300);
            return true; // Frame acceptance still belongs solely to PixelCopy.
        } catch (Exception | LinkageError failure) {
            Log.w(TAG, "direct holder launch rejected display=" + displayId + " generation=" + request
                    + " reason=" + failure.getClass().getSimpleName());
            if (directLaunch != null) { directLaunch.cancel(); directLaunch = null; }
            return false;
        }
    }

    /** Two QZM-style size nudges only; never relaunches a task or forwards input. */
    private final class HolderResizePulses {
        final int request, width, height, viewWidth, viewHeight;
        final long lease;
        final SurfaceView owner;
        final Surface originalSurface;
        boolean active;
        final Runnable first = () -> pulse(1);
        final Runnable second = () -> pulse(2);
        final Runnable restore = () -> restoreSize(true);

        HolderResizePulses(int request, SurfaceView owner) {
            this.request = request; this.owner = owner; this.lease = bridgeLease;
            originalSurface = surface;
            width = contentWidth; height = contentHeight;
            viewWidth = owner.getWidth(); viewHeight = owner.getHeight();
        }
        boolean ownsCurrentSurface() {
            return holderResizePulses == this && isCurrentHolder(request, owner)
                    && bridgeLease == lease && surface == originalSurface && originalSurface != null
                    && originalSurface.isValid() && owner.getHolder().getSurface() == originalSurface;
        }
        void pulse(int index) {
            if (!ownsCurrentSurface() || !launchAccepted || embedded || !isShown()
                    || getWindowVisibility() != VISIBLE || coldStartCancelled || width >= 4096
                    || (long) (width + 1) * height > 8388608L
                    || viewWidth != owner.getWidth() || viewHeight != owner.getHeight()
                    || contentWidth != width || contentHeight != height || resizeWork != null) {
                cancelHolderResizePulses(true);
                return;
            }
            // The normal holder uses a fixed, aligned buffer. Change that buffer
            // explicitly; changing only View.layout() would not resize its producer.
            active = true;
            try {
                owner.getHolder().setFixedSize(width + 1, height);
                resizeCurrentDisplay(lease, width + 1, height);
                Log.i(TAG, "holder resize pulse=" + index + " display=" + displayId + " size="
                        + width + "x" + height + " generation=" + request);
                main.postDelayed(restore, 48);
            } catch (Exception | LinkageError failure) {
                Log.w(TAG, "holder resize pulse failed: " + failure.getClass().getSimpleName());
                cancelHolderResizePulses(true);
            }
        }
        void restoreSize(boolean probe) {
            if (!active) return;
            try {
                if (ownsCurrentSurface()) {
                    owner.getHolder().setFixedSize(width, height);
                    resizeCurrentDisplay(lease, width, height);
                }
            } catch (Exception | LinkageError failure) {
                Log.w(TAG, "holder resize restore failed: " + failure.getClass().getSimpleName());
            } finally { active = false; }
            if (probe && ownsCurrentSurface()) {
                main.post(() -> updateHolderSurface(request, owner));
                queueHolderProbe(request, owner, 100);
            }
        }
    }

    private void cancelHolderResizePulses(boolean restoreSize) {
        HolderResizePulses pulses = holderResizePulses;
        if (pulses == null) return;
        main.removeCallbacks(pulses.first);
        main.removeCallbacks(pulses.second);
        main.removeCallbacks(pulses.restore);
        if (restoreSize) pulses.restoreSize(false);
        holderResizePulses = null;
    }

    private void waitForReadyTask(final int request) {
        if (readyWork != null || coldStartCancelled) return;
        if (readyDeadline == 0) readyDeadline = SystemClock.uptimeMillis() + 10000;
        if (SystemClock.uptimeMillis() >= readyDeadline) {
            if (usingShell) NavigationBridgeClient.cancelBootstrap(bridgeLease);
            coldRecoveryPending = false;
            fail("导航尚未就绪，可从设置重新打开"); return;
        }
        readyWork = new Runnable() {
            @Override public void run() {
                readyWork = null;
                if (request != generation || released || !started || coldStartCancelled || launchAccepted) return;
                if (getWindowVisibility() != VISIBLE) {
                    // The helper's bounded job survives our temporary Surface loss
                    // and moves the ready default-screen map away to reveal Home.
                    reembedOnResume = true;
                    return;
                }
                try { launchPreparedDisplay(request); }
                catch (Exception | LinkageError failure) { deferBackendFailure(request, backendOwner(), "导航暂未连接"); }
            }
        };
        main.postDelayed(readyWork, 150);
    }

    private void markLaunchAccepted(final int request) {
            if (readyWork != null) main.removeCallbacks(readyWork);
            readyWork = null; readyDeadline = 0;
            coldRecoveryPending = false;
            launchAccepted = true;
            launchedAt = SystemClock.uptimeMillis();
            Log.i(TAG, "task accepted display=" + displayId + " generation=" + request);
            status("已请求导航画面，正在等待显示", false, false);
            if (holderView != null) queueHolderProbe(request, holderView, 100);
            main.post(new Runnable() {
                @Override public void run() {
                    // A cached map may have rendered before the START acknowledgement.
                    // Probe once after accepting the real task, not only on a later frame.
                    if (request == generation && launchAccepted && !embedded && !released
                            && texture != null && texture.isAvailable() && hasVisibleContent(texture))
                        status("导航画面已载入", true, interactive);
                }
            });
            main.postDelayed(new Runnable() {
                @Override public void run() {
                    if (request == generation && launchAccepted && !embedded && !released) {
                        // Do not leave an indefinite loading indicator over a
                        // vendor TextureView whose bitmap readback is unavailable.
                        // Keep embedded=false: a task handoff is not frame proof.
                        loading.setVisibility(GONE);
                        Log.w(TAG, "frame unverified display=" + displayId + " available="
                                + backendSurfaceReady() + " generation=" + request);
                        showFullscreenFallback();
                        status("尚未收到导航画面，可重载或打开全屏导航", false, false);
                        if (frameTimeoutListener != null) frameTimeoutListener.run();
                    }
                }
            }, holderView != null ? 8000 : 12000);
    }

    private boolean isCurrentSurface(int request, TextureView owner, SurfaceTexture st) {
        return request == generation && !released && texture == owner
                && owner.isAvailable() && owner.getSurfaceTexture() == st;
    }

    private void deferBackendFailure(int request, final View owner, final String message) {
        deferBackendFailure(request, owner, message, false);
    }

    private void deferBackendFailure(int request, final View owner, final String message, final boolean transientSurface) {
        if (request != generation || backendOwner() != owner) return;
        final int cleanupGeneration = ++generation;
        launchAccepted = embedded = interactive = false;
        displayId = -1;
        main.post(new Runnable() {
            @Override public void run() {
                if (generation != cleanupGeneration || backendOwner() != owner) return;
                clearBackend(false);
                if (!released && transientSurface && started && getWindowVisibility() == VISIBLE && isShown()) {
                    reembedOnResume = false;
                    queueBegin();
                } else if (!released) fail(message);
            }
        });
    }

    private void prepareInput(int id) {
        try {
            Class<?> im = Class.forName("android.hardware.input.InputManager");
            inputManager = im.getMethod("getInstance").invoke(null);
            try {
                Method create = im.getMethod("createInputForwarder", int.class);
                inputForwarder = create.invoke(inputManager, id);
                forwardEvent = create.getReturnType().getMethod("forwardEvent", InputEvent.class);
                return;
            } catch (ReflectiveOperationException ignored) { }
            setDisplayId = InputEvent.class.getMethod("setDisplayId", int.class);
            injectEvent = im.getMethod("injectInputEvent", InputEvent.class, int.class);
        } catch (Exception ignored) { }
    }

    private boolean inject(MotionEvent event) throws Exception {
        if (forwardEvent != null) return Boolean.TRUE.equals(forwardEvent.invoke(inputForwarder, event));
        if (injectEvent == null || setDisplayId == null) return false;
        setDisplayId.invoke(event, displayId);
        return Boolean.TRUE.equals(injectEvent.invoke(inputManager, event, 0));
    }

    /** Reject a blank/unpainted Surface instead of declaring success on startActivity alone. */
    private static boolean hasVisibleContent(TextureView view) {
        Bitmap sample = null;
        try {
            sample = view.getBitmap(32, 24);
            if (sample == null) return false;
            return hasVisibleContent(sample);
        } catch (RuntimeException e) { return false; }
        finally { if (sample != null) sample.recycle(); }
    }

    private static boolean hasVisibleContent(Bitmap sample) {
        int first = sample.getPixel(0, 0), distinct = 0;
        for (int y = 0; y < 24; y += 2) for (int x = 0; x < 32; x += 2)
            if (sample.getPixel(x, y) != first) distinct++;
        return distinct >= 12;
    }

    private Intent navigationIntent() {
        if (navigationPackage.length() == 0) return null;
        try {
            Intent launch = getContext().getPackageManager().getLaunchIntentForPackage(navigationPackage);
            if (launch != null) launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
            return launch;
        } catch (RuntimeException e) { return null; }
    }

    public void openFullscreen() {
        if (released) return;
        cancelPendingColdStart();
        Intent launch = navigationIntent();
        if (launch == null) { fail("请先在设置中选择已安装的高德地图"); return; }
        try {
            if (DesktopFullscreen.hasVehicleBar()) clearBackend(true);
            // A default-display launch should reuse the existing navigation task.
            launch.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
            if (Build.VERSION.SDK_INT >= 26) {
                ActivityOptions options = ActivityOptions.makeBasic();
                options.setLaunchDisplayId(0);
                getContext().startActivity(launch, options.toBundle());
            } else getContext().startActivity(launch);
            // A user opening full-screen navigation takes precedence over any
            // pending ActivityView readiness retry or render timeout.
            main.removeCallbacksAndMessages(null);
            beginQueued = false;
            reembedOnResume = true;
        } catch (RuntimeException e) { fail("暂时无法打开导航，请在应用列表中重试"); }
    }

    private void clearBackend() {
        clearBackend(true);
    }

    private void clearBackend(boolean destroyTask) {
        cancelHolderResizePulses(true);
        ++generation;
        directLaunchGeneration = -1;
        if (directLaunch != null) { directLaunch.cancel(); directLaunch = null; }
        if (readyWork != null) main.removeCallbacks(readyWork);
        readyWork = null; readyDeadline = 0;
        if (destroyTask) { coldStartCancelled = false; coldRecoveryPending = false; }
        bootstrapRequested = false;
        if (resizeWork != null) main.removeCallbacks(resizeWork);
        resizeWork = null;
        if (holderProbeWork != null) main.removeCallbacks(holderProbeWork);
        holderProbeWork = null;
        holderProbeAttempts = 0;
        holderProbeInFlight = false;
        if (usingShell) {
            if (destroyTask) NavigationBridgeClient.release(bridgeLease);
            else if (bridgeLease != 0) NavigationBridgeClient.detach(bridgeLease);
        } else if (destroyTask && NavigationBridgeClient.isAvailable()) {
            // Also clear a configuration-retained, currently detached container
            // when its replacement Activity exits before it ever attaches.
            NavigationBridgeClient.release(0);
        }
        bridgeLease = 0;
        if (display != null) {
            try { display.release(); } catch (RuntimeException ignored) { }
        }
        display = null;
        if (surface != null && ownsSurface) surface.release();
        surface = null;
        ownsSurface = false;
        if (systemActivityView != null) {
            try { systemActivityView.getClass().getMethod("release").invoke(systemActivityView); }
            catch (Exception ignored) { }
            viewport.removeView(systemActivityView);
        }
        systemActivityView = null;
        if (texture != null) {
            texture.setSurfaceTextureListener(null);
            viewport.removeView(texture);
        }
        texture = null;
        if (holderView != null) {
            if (holderCallback != null) holderView.getHolder().removeCallback(holderCallback);
            viewport.removeView(holderView);
        }
        holderView = null;
        holderCallback = null;
        holderAppOwned = false;
        displayId = -1;
        inputManager = inputForwarder = null; injectEvent = setDisplayId = forwardEvent = null;
        launchAccepted = embedded = interactive = false;
        lastFrameProbeAt = 0;
        frameProbeGeneration = -1;
        empty.setVisibility(GONE);
        empty.setText("");
        loading.setVisibility(GONE);
    }

    private void fail(String value) {
        loading.setVisibility(GONE);
        showFullscreenFallback();
        Log.w(TAG, "backend unavailable: " + value);
        status(value, false, false);
    }
    private void showFullscreenFallback() {
        boolean launchable = navigationIntent() != null;
        empty.setText(launchable ? "打开全屏导航" : "未选择导航");
        empty.setOnClickListener(launchable ? view -> openFullscreen() : null);
        empty.setClickable(launchable);
        empty.setVisibility(VISIBLE);
    }
    private void status(String value, boolean shown, boolean touch) {
        if (shown && !embedded) Log.i(TAG, "frame verified display=" + displayId + " generation=" + generation);
        status = value; embedded = shown; interactive = touch;
        if (shown) { empty.setVisibility(GONE); loading.setVisibility(GONE); }
        if (listener != null) listener.onStatusChanged(value, shown, touch);
    }
    private int density() { return Math.max(80, Math.min(640, getResources().getDisplayMetrics().densityDpi)); }
    private static int bufferDimension(int size) {
        return DesktopFullscreen.hasVehicleBar() ? size & ~15 : size;
    }
    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
}
