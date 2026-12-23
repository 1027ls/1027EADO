package cn.eado1027.phone;

import android.content.Context;
import android.content.res.AssetManager;
import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.graphics.Color;
import android.net.Uri;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.animation.DecelerateInterpolator;
import android.webkit.PermissionRequest;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.TextView;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import org.json.JSONObject;

/** Bundled local vehicle preview with explicit loading and error states. */
public final class VehiclePreview extends FrameLayout {
    private static final String HOST = "eado-vehicle.invalid";
    private static final String PAGE = "https://" + HOST + "/index.html";
    final String body;
    private String paint;
    private boolean night, ready, released, backdropVisible;
    private String viewPreset = "front";
    private boolean viewPending = true;
    private String vehicleState = "{}";
    private WebView web;
    private TextView entryLoading;
    private boolean entryPlayed, entryAnimating, entryChecking;
    private int entryGeneration;
    private long entryWatchStarted;
    private final Runnable entryPoll = this::checkEntryReady;
    private final Runnable entryDeadline = () -> { if (!entryPlayed && entryActive(web)) finishEntry(); };

    /** Construct and manipulate this View on the main thread. Call release() when its owner ends. */
    public VehiclePreview(Context context, String paintHex, boolean night) {
        this(context,paintHex,night,"standard",false);
    }

    VehiclePreview(Context context, String paintHex, boolean night, String choice, boolean home) {
        super(context);
        body = BodyChoice.valid(choice);
        this.paint = normalizePaint(paintHex);
        this.night = night;
        setContentDescription("三维车辆外观示意，可拖动旋转");
        setMinimumHeight((int) (180 * getResources().getDisplayMetrics().density + .5f));
        try {
            web = new WebView(context) {
                @Override public boolean onTouchEvent(MotionEvent event) {
                    if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(
                            event.getActionMasked() != MotionEvent.ACTION_UP
                                    && event.getActionMasked() != MotionEvent.ACTION_CANCEL);
                    boolean handled = super.onTouchEvent(event);
                    if (event.getActionMasked() == MotionEvent.ACTION_UP && !entryPlayed)
                        postDelayed(entryPoll, 120); // A visible error page may have just requested a retry.
                    return handled;
                }
            };
            web.setBackgroundColor(Color.TRANSPARENT);
            WebSettings settings = web.getSettings();
            settings.setJavaScriptEnabled(true);
            settings.setAllowFileAccess(false);
            settings.setAllowContentAccess(false);
            settings.setAllowFileAccessFromFileURLs(false);
            settings.setAllowUniversalAccessFromFileURLs(false);
            settings.setBlockNetworkLoads(true);
            settings.setBlockNetworkImage(true);
            settings.setDomStorageEnabled(false);
            settings.setDatabaseEnabled(false);
            settings.setGeolocationEnabled(false);
            settings.setSupportMultipleWindows(false);
            settings.setJavaScriptCanOpenWindowsAutomatically(false);
            settings.setMediaPlaybackRequiresUserGesture(true);
            settings.setSupportZoom(false);
            settings.setCacheMode(WebSettings.LOAD_NO_CACHE);
            settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
            // Only the exact bundled model, lighting and script resources are allowed; no navigation.
            settings.setSafeBrowsingEnabled(false);
            web.setWebChromeClient(new WebChromeClient() {
                @Override public void onPermissionRequest(PermissionRequest request) { request.deny(); }
            });
            web.setWebViewClient(new WebViewClient() {
                @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) { return true; }
                @Override public boolean shouldOverrideUrlLoading(WebView view, String url) { return true; }
                @Override public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                    return localResource(request);
                }
                @Override public void onPageFinished(WebView view, String url) {
                    if (!released && (PAGE.equals(url) || url != null && url.startsWith(PAGE+"#")) && view == web) {
                        ready = true;
                        view.evaluateJavascript("window.vehiclePreview&&window.vehiclePreview.useNativeEntry&&window.vehiclePreview.useNativeEntry()", null);
                        publishState();
                    }
                }
                @Override public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
                    if (view == web && !released) { destroyWeb(); showUnavailable(); }
                    return true;
                }
            });
            web.setAlpha(0f);
            addView(web, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
            showEntryLoading();
            web.loadUrl(PAGE + (home ? "#home-" : "#preview-") + body);
        } catch (RuntimeException unavailable) {
            destroyWeb();
            showUnavailable();
        }
    }

    public void setPaint(String paintHex) {
        if (Looper.myLooper() != Looper.getMainLooper()) { post(() -> setPaint(paintHex)); return; }
        if (released) return;
        paint = normalizePaint(paintHex);
        publishState();
    }

    public void applyNight(boolean value) {
        if (Looper.myLooper() != Looper.getMainLooper()) { post(() -> applyNight(value)); return; }
        if (released) return;
        night = value;
        publishState();
    }

    /** True lets the host's selected background/photo show through the WebView. */
    public void setBackdropVisible(boolean value) {
        if (Looper.myLooper() != Looper.getMainLooper()) { post(() -> setBackdropVisible(value)); return; }
        if (released) return;
        backdropVisible = value;
        publishState();
    }

    /** Changes an allowed local view only; it never controls the physical vehicle. */
    public void setViewPreset(String preset) {
        if (Looper.myLooper() != Looper.getMainLooper()) { post(() -> setViewPreset(preset)); return; }
        if (released || !("front".equals(preset) || "side".equals(preset) || "top".equals(preset))) return;
        viewPreset = preset; viewPending = true; publishState();
    }

    public void resetView() { setViewPreset("front"); }

    /** An explicit home entry/resume may replay; ordinary status/paint publications never do. */
    public void requestEntry() {
        if (Looper.myLooper() != Looper.getMainLooper()) { post(this::requestEntry); return; }
        if (released || web == null) return;
        pauseEntry();
        entryPlayed = false;
        web.setAlpha(0f); web.setTranslationX(0f); web.setScaleX(1f); web.setScaleY(1f);
        showEntryLoading(); checkEntryReady();
    }

    /** Presentation-only snapshot. It cannot dispatch a vehicle command. */
    public void setVehicleState(JSONObject state) {
        final String encoded = state == null ? "{}" : state.toString();
        if (encoded.length() > 8192) return;
        if (Looper.myLooper() != Looper.getMainLooper()) { post(() -> publishVehicleState(encoded)); return; }
        publishVehicleState(encoded);
    }

    private void publishVehicleState(String encoded) {
        if (released) return;
        vehicleState = encoded;
        publishState();
    }

    public void release() {
        if (Looper.myLooper() != Looper.getMainLooper()) { post(this::release); return; }
        if (released) return;
        released = true;
        if (ready && web != null) web.evaluateJavascript("window.vehiclePreview&&window.vehiclePreview.dispose()", null);
        destroyWeb();
    }

    @Override protected void onAttachedToWindow() { super.onAttachedToWindow(); publishState(); }
    @Override protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
        super.onSizeChanged(width, height, oldWidth, oldHeight);
        if (width > 0 && height > 0 && !entryPlayed) post(entryPoll);
    }
    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN && entryAnimating) finishEntry();
        return super.dispatchTouchEvent(event);
    }
    @Override protected void onDetachedFromWindow() {
        boolean interrupted = entryAnimating && !released && getWindowVisibility() == VISIBLE;
        pauseEntry();
        if (interrupted && web != null) {
            // Main rebuilds its cards around this same preview. Do not swallow the
            // first visible entry merely because an async status/background arrived.
            entryPlayed = false; web.setAlpha(0f); showEntryLoading();
        }
        if (ready && web != null) web.evaluateJavascript("window.vehiclePreview&&window.vehiclePreview.setActive(false)", null);
        if (web != null) web.onPause();
        super.onDetachedFromWindow();
    }
    @Override protected void onWindowVisibilityChanged(int visibility) { super.onWindowVisibilityChanged(visibility); publishState(); }
    @Override protected void onVisibilityChanged(View changed, int visibility) { super.onVisibilityChanged(changed, visibility); publishState(); }

    private void publishState() {
        if (released || !ready || web == null) return;
        boolean active = isShown() && getWindowVisibility() == VISIBLE && getWindowToken() != null;
        if (active) web.onResume(); else web.onPause();
        if (active) checkEntryReady(); else pauseEntry();
        // paint is restricted to #RRGGBB; no untrusted string is interpolated into JS.
        web.evaluateJavascript("window.vehiclePreview&&window.vehiclePreview.setState('" + paint + "',"
                + night + "," + active + "," + backdropVisible + ")", null);
        web.evaluateJavascript("window.vehiclePreview&&window.vehiclePreview.setVehicleState&&"
                + "window.vehiclePreview.setVehicleState(JSON.parse(" + JSONObject.quote(vehicleState) + "))", null);
        if (viewPending) {
            viewPending = false;
            // viewPreset accepts three hard-coded ASCII values; no arbitrary JavaScript input.
            web.evaluateJavascript("window.vehiclePreview&&window.vehiclePreview.setView('" + viewPreset + "')", null);
        }
    }

    private boolean entryActive(WebView page) {
        return !released && page == web && ready && isShown() && getWindowVisibility() == VISIBLE
                && getWindowToken() != null && getWidth() > 0 && getHeight() > 0;
    }

    /** Readiness is presentation-only; no WebView-to-native command bridge exists. */
    private void checkEntryReady() {
        final WebView page = web;
        if (entryPlayed || entryChecking || !entryActive(page)) return;
        if (entryWatchStarted == 0) {
            entryWatchStarted = SystemClock.uptimeMillis();
            removeCallbacks(entryDeadline); postDelayed(entryDeadline, 25_000);
        }
        if (SystemClock.uptimeMillis() - entryWatchStarted > 25_000) { finishEntry(); return; }
        entryChecking = true;
        final int generation = entryGeneration;
        page.evaluateJavascript("({state:document.body.getAttribute('data-state'),body:document.body.getAttribute('data-body'),"
                + "reduced:!!(window.matchMedia&&window.matchMedia('(prefers-reduced-motion: reduce)').matches)})", raw -> {
            if (generation != entryGeneration || page != web || entryPlayed) return;
            entryChecking = false;
            if (!entryActive(page)) return;
            JSONObject status;
            try { status = new JSONObject(raw); }
            catch (Exception unavailable) { postDelayed(entryPoll, 120); return; }
            if ("error".equals(status.optString("state"))) {
                page.setAlpha(1f); hideEntryLoading(); entryWatchStarted = 0; removeCallbacks(entryDeadline);
                return; // Keep the real error/retry controls usable without consuming its first successful entry.
            }
            if (!"ready".equals(status.optString("state")) || !body.equals(status.optString("body"))) {
                postDelayed(entryPoll, 120); return;
            }
            final boolean reduced = status.optBoolean("reduced", false);
            entryChecking = true;
            // Includes WebGL/canvas: wait until this DOM/renderer state can actually be drawn.
            page.postVisualStateCallback(generation, new WebView.VisualStateCallback() {
                @Override public void onComplete(long requestId) {
                    if (generation != entryGeneration || page != web || entryPlayed) return;
                    if (!entryActive(page)) { entryChecking = false; return; }
                    page.postOnAnimation(() -> beginEntry(page, generation, reduced));
                }
            });
        });
    }

    private void beginEntry(WebView page, int generation, boolean reduced) {
        if (generation != entryGeneration || page != web || entryPlayed) return;
        if (!entryActive(page)) { entryChecking = false; return; }
        entryChecking = false; entryPlayed = true; hideEntryLoading();
        removeCallbacks(entryDeadline);
        if (reduced || !ValueAnimator.areAnimatorsEnabled()) { finishEntry(); return; }
        entryAnimating = true;
        page.setAlpha(0f);
        page.setTranslationX(56 * getResources().getDisplayMetrics().density);
        page.setScaleX(.9f); page.setScaleY(.9f);
        page.animate().alpha(1f).translationX(0f).scaleX(1f).scaleY(1f).setDuration(1100)
                .setInterpolator(new DecelerateInterpolator(1.4f)).setListener(new AnimatorListenerAdapter() {
                    @Override public void onAnimationEnd(Animator animation) { if (page == web) finishEntry(); }
                }).start();
        page.evaluateJavascript("window.vehiclePreview&&window.vehiclePreview.playEntryLights&&window.vehiclePreview.playEntryLights()", null);
        page.evaluateJavascript("window.vehiclePreview&&window.vehiclePreview.playEntryWheels&&window.vehiclePreview.playEntryWheels()", null);
    }

    private void hideEntryLoading() {
        if (entryLoading != null) { removeView(entryLoading); entryLoading = null; }
    }

    private void showEntryLoading() {
        if (entryLoading != null || released) return;
        entryLoading = new TextView(getContext());
        entryLoading.setText("正在加载车辆…"); entryLoading.setGravity(Gravity.CENTER);
        entryLoading.setTextSize(13); entryLoading.setTextColor(night ? 0xffd6e3de : 0xff435b53);
        addView(entryLoading, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
    }

    private void finishEntry() {
        entryAnimating = false; entryChecking = false; entryPlayed = true;
        removeCallbacks(entryPoll); removeCallbacks(entryDeadline); hideEntryLoading();
        if (web != null) {
            if (ready) web.evaluateJavascript("window.vehiclePreview&&window.vehiclePreview.stopEntryLights&&window.vehiclePreview.stopEntryLights()", null);
            if (ready) web.evaluateJavascript("window.vehiclePreview&&window.vehiclePreview.stopEntryWheels&&window.vehiclePreview.stopEntryWheels()", null);
            web.animate().setListener(null).cancel();
            web.setAlpha(1f); web.setTranslationX(0f); web.setScaleX(1f); web.setScaleY(1f);
        }
    }

    private void pauseEntry() {
        entryGeneration++; entryChecking = false; entryWatchStarted = 0; removeCallbacks(entryPoll); removeCallbacks(entryDeadline);
        if (entryAnimating) finishEntry(); // An initial attach/detach before readiness must not consume the entry.
    }

    private WebResourceResponse localResource(WebResourceRequest request) {
        Uri uri = request.getUrl();
        String path = uri.getPath(), asset = null;
        if ("GET".equals(request.getMethod()) && "https".equals(uri.getScheme()) && HOST.equals(uri.getHost())
                && uri.getPort() == -1 && uri.getUserInfo() == null && uri.getQuery() == null) {
            if ("/index.html".equals(path)) asset = "index.html";
            else if ("/three.min.js".equals(path)) asset = "three.min.js";
            else if ("/viewer.js".equals(path)) asset = "viewer.js";
            else if ("/bodies.js".equals(path)) asset = "bodies.js";
            else if ("/sedan.js".equals(path)) asset = "sedan.js";
        }
        if (asset == null) return response("text/plain", 403, "Blocked", new ByteArrayInputStream(new byte[0]));
        try {
            String mime = asset.endsWith(".html") ? "text/html" : "application/javascript";
            return response(mime, 200, "OK",
                    getContext().getAssets().open("vehicle/" + asset, AssetManager.ACCESS_STREAMING));
        } catch (IOException missing) {
            return response("text/plain", 404, "Not Found", new ByteArrayInputStream(new byte[0]));
        }
    }

    private static WebResourceResponse response(String mime, int status, String reason, InputStream input) {
        Map<String, String> headers = new HashMap<String, String>();
        headers.put("Cache-Control", "no-store");
        headers.put("X-Content-Type-Options", "nosniff");
        // The preview uses only its bundled scripts and procedurally generated geometry.
        headers.put("Content-Security-Policy", "default-src 'none'; script-src 'self'; style-src 'unsafe-inline'; "
                + "connect-src 'none'; img-src data:; object-src 'none'; base-uri 'none'; form-action 'none'");
        return new WebResourceResponse(mime, "UTF-8", status, reason, headers, input);
    }

    private void destroyWeb() {
        pauseEntry(); hideEntryLoading();
        ready = false;
        WebView old = web;
        web = null;
        if (old != null) {
            old.stopLoading();
            removeView(old);
            old.setWebChromeClient(null);
            old.setWebViewClient(null);
            old.destroy();
        }
    }

    private void showUnavailable() {
        TextView label = new TextView(getContext());
        label.setGravity(Gravity.CENTER);
        label.setText("此设备暂不能显示三维车辆预览");
        label.setTextColor(night ? 0xffd6e3de : 0xff435b53);
        addView(label, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
    }

    private static String normalizePaint(String value) {
        String hex = value == null ? "" : value.trim().replaceFirst("^#", "");
        if (hex.matches("[0-9A-Fa-f]{8}")) hex = hex.substring(2); // opaque paint, Android ARGB input
        if (hex.matches("[0-9A-Fa-f]{3}")) hex = "" + hex.charAt(0) + hex.charAt(0) + hex.charAt(1) + hex.charAt(1) + hex.charAt(2) + hex.charAt(2);
        return hex.matches("[0-9A-Fa-f]{6}") ? "#" + hex.toUpperCase(Locale.ROOT) : "#7B8784";
    }
}
