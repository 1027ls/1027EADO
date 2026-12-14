package cn.eado1027.phone;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.os.SystemClock;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.ViewConfiguration;
import java.util.ArrayList;
import java.util.List;

/** Renders original GPS routes, with optional Web Mercator street tiles behind them. */
public final class TripMapView extends View {
    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint marker = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint grid = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint tilePaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Path rawPath = new Path(), fittedPath = new Path();
    private final Matrix fit = new Matrix();
    private final RectF bounds = new RectF();
    private final ArrayList<TripStore.Point> points = new ArrayList<>();
    private final ScaleGestureDetector scaleDetector;
    private final GestureDetector gestures;
    private final float[] endpoints = new float[4];
    private final float slop;
    private float zoom = 1, panX, panY, downX, downY, lastX, lastY;
    private boolean night, dragging, transformed;
    private StreetTiles tiles;
    private double originWorldX, originWorldY, pixelsPerWorld;
    private boolean streetMap, tileVisible;
    private Runnable tileCredits;
    private long settleUntil;
    private final Runnable requestTilesAfterMotion = this::invalidate;
    private String startAddress = "", endAddress = "";

    public TripMapView(Context context) {
        super(context);
        setLayerType(LAYER_TYPE_HARDWARE, null);
        setContentDescription("离线行驶轨迹，双指缩放，双击恢复全图");
        slop = ViewConfiguration.get(context).getScaledTouchSlop();
        line.setStyle(Paint.Style.STROKE); line.setStrokeCap(Paint.Cap.ROUND); line.setStrokeJoin(Paint.Join.ROUND);
        text.setTextSize(dp(13)); text.setTypeface(android.graphics.Typeface.create("sans-serif-medium", 0));
        grid.setStrokeWidth(dp(1));
        scaleDetector = new ScaleGestureDetector(context, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override public boolean onScale(ScaleGestureDetector detector) {
                float old = zoom;
                zoom = Math.max(1, Math.min(12, old * detector.getScaleFactor()));
                float ratio = zoom / old;
                panX = detector.getFocusX() - getWidth() * .5f - (detector.getFocusX() - getWidth() * .5f - panX) * ratio;
                panY = detector.getFocusY() - getHeight() * .5f - (detector.getFocusY() - getHeight() * .5f - panY) * ratio;
                clampPan(); transformed = true; viewportChanged(); return true;
            }
        });
        gestures = new GestureDetector(context, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent event) { return true; }
            @Override public boolean onDoubleTap(MotionEvent event) { resetViewport(); return true; }
        });
        applyNight(false);
    }

    public void setTrip(TripStore.Trip trip) { setPoints(trip == null ? null : trip.points); }
    public void setEndpointAddresses(String start, String end) {
        startAddress = start == null ? "" : start.trim();
        endAddress = end == null ? "" : end.trim();
        invalidate();
    }

    public void setStreetMap(boolean enabled) {
        if (streetMap == enabled) return;
        streetMap = enabled;
        if (enabled && tiles == null) tiles = new StreetTiles(getContext(), this::invalidate);
        else if (!enabled && tiles != null) {
            tiles.discardRequests();
            removeCallbacks(requestTilesAfterMotion);
        }
        setContentDescription(enabled ? "行驶轨迹地图，可双指缩放" : "离线行驶轨迹，可双指缩放");
        viewportChanged();
    }

    public void setTileCredits(Runnable action) { tileCredits = action; }

    @Override protected void onDetachedFromWindow() {
        if (tiles != null) tiles.discardRequests();
        removeCallbacks(requestTilesAfterMotion);
        super.onDetachedFromWindow();
    }
    public void setPoints(List<TripStore.Point> value) {
        points.clear();
        if (value != null) for (TripStore.Point point : value) {
            if (point != null && Double.isFinite(point.latitude) && Double.isFinite(point.longitude)
                    && point.latitude >= -90 && point.latitude <= 90 && point.longitude >= -180 && point.longitude <= 180)
                points.add(point);
        }
        resetViewport(); rebuild(); invalidate();
    }

    public void applyNight(boolean value) {
        night = value;
        line.setColor(Color.rgb(48, 151, 168));
        text.setColor(value ? Color.rgb(217, 230, 233) : Color.rgb(45, 67, 74));
        grid.setColor(value ? Color.rgb(30, 48, 57) : Color.rgb(225, 235, 235));
        invalidate();
    }

    private void resetViewport() { zoom = 1; panX = panY = 0; transformed = false; viewportChanged(); }
    private void viewportChanged() {
        if (streetMap) {
            tiles.discardRequests();
            settleUntil = SystemClock.uptimeMillis() + 260L;
            removeCallbacks(requestTilesAfterMotion);
            postDelayed(requestTilesAfterMotion, 275);
        }
        invalidate();
    }
    @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) { rebuild(); }

    private void rebuild() {
        rawPath.reset(); fittedPath.reset();
        if (points.isEmpty() || getWidth() <= 0 || getHeight() <= 0) return;
        TripStore.Point first = points.get(0);
        double origin = first.longitude, previous = origin, unwrapped = origin, originY = mercator(first.latitude);
        float lastX = 0, lastY = 0;
        for (int i = 0; i < points.size(); i++) {
            TripStore.Point point = points.get(i);
            double delta = point.longitude - previous;
            if (delta > 180) delta -= 360;
            else if (delta < -180) delta += 360;
            if (i > 0) unwrapped += delta;
            previous = point.longitude;
            float x = (float) Math.toRadians(unwrapped - origin);
            float y = (float) (originY - mercator(point.latitude));
            if (i == 0) rawPath.moveTo(x, y);
            else if (point.segmentStart || point.timeMillis - points.get(i - 1).timeMillis > 90000) rawPath.moveTo(x, y);
            else rawPath.lineTo(x, y);
            lastX = x; lastY = y;
        }
        rawPath.computeBounds(bounds, true);
        float padding = Math.min(dp(44), Math.min(getWidth(), getHeight()) * .18f);
        float availableW = Math.max(1, getWidth() - 2 * padding), availableH = Math.max(1, getHeight() - 2 * padding - dp(20));
        float sx = availableW / Math.max(0.000001f, bounds.width());
        float sy = availableH / Math.max(0.000001f, bounds.height());
        float scale = Math.min(sx, sy);
        originWorldX = (first.longitude + 180d) / 360d;
        originWorldY = .5d - originY / (Math.PI * 2);
        pixelsPerWorld = scale * (Math.PI * 2);
        fit.reset(); fit.setScale(scale, scale);
        fit.postTranslate(getWidth() * .5f - bounds.centerX() * scale,
                (getHeight() - dp(20)) * .5f - bounds.centerY() * scale);
        rawPath.transform(fit, fittedPath);
        endpoints[0] = 0; endpoints[1] = 0; endpoints[2] = lastX; endpoints[3] = lastY;
        fit.mapPoints(endpoints);
    }

    private static double mercator(double latitude) {
        double safe = Math.max(-85.05112878, Math.min(85.05112878, latitude));
        return Math.log(Math.tan(Math.PI / 4 + Math.toRadians(safe) / 2));
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        canvas.drawColor(night ? Color.rgb(17, 29, 36) : Color.rgb(243, 248, 248));
        float step = dp(32);
        for (float x = step; x < getWidth(); x += step) canvas.drawLine(x, 0, x, getHeight(), grid);
        for (float y = step; y < getHeight(); y += step) canvas.drawLine(0, y, getWidth(), y, grid);
        if (points.isEmpty()) {
            drawCentered(canvas, "暂无可显示的轨迹", getHeight() * .5f);
            return;
        }
        tileVisible = false;
        if (streetMap) drawTiles(canvas);
        int saved = canvas.save();
        canvas.translate(getWidth() * .5f + panX, getHeight() * .5f + panY);
        canvas.scale(zoom, zoom); canvas.translate(-getWidth() * .5f, -getHeight() * .5f);
        line.setStrokeWidth(dp(3.5f) / zoom);
        canvas.drawPath(fittedPath, line);
        drawPin(canvas, endpoints[0], endpoints[1], Color.rgb(41, 160, 108));
        if (points.size() > 1) drawPin(canvas, endpoints[2], endpoints[3], Color.rgb(226, 99, 92));
        canvas.restoreToCount(saved);
        float startX = screenX(endpoints[0]), startY = screenY(endpoints[1]);
        float endX = screenX(endpoints[2]), endY = screenY(endpoints[3]);
        if (points.size() > 1 && Math.hypot(endX - startX, endY - startY) < dp(20))
            drawLabel(canvas, "起点 / 终点", endX, endY);
        else {
            drawLabel(canvas, endpointLabel("起点", startAddress), startX, startY);
            if (points.size() > 1) drawLabel(canvas, endpointLabel("终点", endAddress), endX, endY);
        }
        text.setAlpha(140); text.setTextSize(dp(11));
        String footer = streetMap ? tileVisible ? "© OpenStreetMap contributors" : "底图待加载 · 轨迹已显示"
                : "离线路线 · 双指缩放 / 双击全图";
        float footerX = streetMap && tileVisible ? getWidth() - text.measureText(footer) - dp(9) : dp(12);
        if (streetMap && tileVisible) {
            marker.setColor(night ? 0xd9111d24 : 0xeaffffff);
            canvas.drawRoundRect(footerX - dp(4), getHeight() - dp(26), getWidth() - dp(5),
                    getHeight() - dp(5), dp(4), dp(4), marker);
        }
        canvas.drawText(footer, footerX, getHeight() - dp(12), text);
        text.setAlpha(255); text.setTextSize(dp(13));
    }

    private void drawTiles(Canvas canvas) {
        double pixelWidth = pixelsPerWorld * zoom;
        int level = Math.max(0, Math.min(19, (int) Math.round(Math.log(pixelWidth / 256d) / Math.log(2))));
        int count = 1 << level;
        double tileSize = pixelWidth / count;
        if (!(tileSize > 0)) return;
        double imageX = screenX(endpoints[0]) - originWorldX * pixelWidth;
        double imageY = screenY(endpoints[1]) - originWorldY * pixelWidth;
        int left = (int) Math.floor(-imageX / tileSize);
        int top = Math.max(0, (int) Math.floor(-imageY / tileSize));
        int right = (int) Math.floor((getWidth() - imageX) / tileSize);
        int bottom = Math.min(count - 1, (int) Math.floor((getHeight() - imageY) / tileSize));
        if (right - left > 18 || bottom - top > 18) return;
        boolean request = isShown() && isAttachedToWindow() && getWindowVisibility() == VISIBLE
                && !dragging && !scaleDetector.isInProgress() && SystemClock.uptimeMillis() >= settleUntil;
        RectF rect = new RectF();
        for (int y = top; y <= bottom; y++) for (int x = left; x <= right; x++) {
            android.graphics.Bitmap bitmap = tiles.tile(level, Math.floorMod(x, count), y, request);
            if (bitmap == null) continue;
            tileVisible = true;
            rect.set((float) (imageX + x * tileSize), (float) (imageY + y * tileSize),
                    (float) (imageX + (x + 1) * tileSize), (float) (imageY + (y + 1) * tileSize));
            canvas.drawBitmap(bitmap, null, rect, tilePaint);
        }
        if (night && tileVisible) canvas.drawColor(0x80202D42);
    }

    private String endpointLabel(String title, String address) {
        if (address.isEmpty()) return title;
        return android.text.TextUtils.ellipsize(title + " · " + address, new android.text.TextPaint(text),
                getWidth() * .68f, android.text.TextUtils.TruncateAt.END).toString();
    }

    private void drawPin(Canvas canvas, float x, float y, int color) {
        marker.setColor(night ? Color.rgb(17, 29, 36) : Color.WHITE);
        canvas.drawCircle(x, y, dp(8) / zoom, marker);
        marker.setColor(color); canvas.drawCircle(x, y, dp(5.5f) / zoom, marker);
    }
    private void drawLabel(Canvas canvas, String label, float x, float y) {
        float width = text.measureText(label), left = Math.max(dp(5), Math.min(getWidth() - width - dp(5), x - width * .5f));
        float baseline = Math.max(dp(18), Math.min(getHeight() - dp(32), y - dp(14)));
        marker.setColor(night ? 0xD9111D24 : 0xEFFFFFFF);
        canvas.drawRoundRect(left - dp(4), baseline - dp(14), left + width + dp(4), baseline + dp(4), dp(5), dp(5), marker);
        canvas.drawText(label, left, baseline, text);
    }
    private void drawCentered(Canvas canvas, String value, float baseline) {
        canvas.drawText(value, (getWidth() - text.measureText(value)) * .5f, baseline, text);
    }
    private float screenX(float x) { return (x - getWidth() * .5f) * zoom + getWidth() * .5f + panX; }
    private float screenY(float y) { return (y - getHeight() * .5f) * zoom + getHeight() * .5f + panY; }
    private void clampPan() {
        panX = Math.max(-getWidth() * zoom, Math.min(getWidth() * zoom, panX));
        panY = Math.max(-getHeight() * zoom, Math.min(getHeight() * zoom, panY));
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        if (points.isEmpty()) return super.onTouchEvent(event);
        gestures.onTouchEvent(event); scaleDetector.onTouchEvent(event);
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = lastX = event.getX(); downY = lastY = event.getY(); dragging = false; transformed = false; return true;
            case MotionEvent.ACTION_POINTER_DOWN:
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                break;
            case MotionEvent.ACTION_POINTER_UP:
                int remaining = event.getActionIndex() == 0 ? 1 : 0;
                if (remaining < event.getPointerCount()) { lastX = event.getX(remaining); lastY = event.getY(remaining); }
                break;
            case MotionEvent.ACTION_MOVE:
                if (!scaleDetector.isInProgress() && event.getPointerCount() == 1) {
                    if (Math.hypot(event.getX() - downX, event.getY() - downY) > slop) dragging = true;
                    if (dragging) {
                        if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                        panX += event.getX() - lastX; panY += event.getY() - lastY; clampPan(); transformed = true; viewportChanged();
                    }
                    lastX = event.getX(); lastY = event.getY();
                }
                break;
            case MotionEvent.ACTION_UP:
                if (!dragging && !transformed) {
                    if (streetMap && tileVisible && tileCredits != null && event.getY() >= getHeight() - dp(30)) {
                        tileCredits.run();
                    } else {
                        performClick();
                    }
                }
            case MotionEvent.ACTION_CANCEL:
                dragging = false;
                if (streetMap) viewportChanged();
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
                break;
            default: break;
        }
        return true;
    }
    @Override public boolean performClick() { super.performClick(); return true; }
    private float dp(float value) { return value * getResources().getDisplayMetrics().density; }
}
