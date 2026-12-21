package cn.eado1027.track;

import android.appwidget.AppWidgetHostView;
import android.content.Context;
import android.content.pm.PackageManager;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.Matrix;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;

/** Presents the real map image delivered to the approved high-resolution Amap widget. */
final class AmapMapPreview extends FrameLayout {
    interface ZoomAction { void zoom(boolean increase); }

    private final ImageView map;
    private final JadeMapChrome chrome;
    private final int nextName, distanceId, distanceUnit, turnIcon, gpsWait, gpsContainer,
            minutes, hours, days, totalId, totalUnit, currentName, currentGuide;
    private float offsetX, offsetY;
    private final Runnable restoreCenter = this::center;
    private final int quietMapId, movingMapId, guidanceMapId;
    private final int zoomInId, zoomOutId, alternateZoomInId, alternateZoomOutId;
    private final Bitmap placeholder;
    private final ZoomAction widgetZoom;
    private final Matrix mapTransform = new Matrix();
    private Bitmap shown;
    private boolean quietFrame, routeFrame;
    private View nativeZoomIn, nativeZoomOut;

    static AmapMapPreview create(Context context, Runnable openMap, ZoomAction widgetZoom) {
        try {
            Resources source = context.getPackageManager().getResourcesForApplication(AmapHomeWidget.AMAP_PACKAGE);
            return new AmapMapPreview(context, source, openMap, widgetZoom);
        } catch (PackageManager.NameNotFoundException | Resources.NotFoundException unavailable) {
            return null;
        }
    }

    private AmapMapPreview(Context context, Resources source, Runnable openMap, ZoomAction widgetZoom) {
        super(context);
        this.widgetZoom = widgetZoom;
        quietMapId = resource(source, "jingmo_widget_image", "id");
        movingMapId = resource(source, "widget_image", "id");
        guidanceMapId = resource(source, "daohang_widget_image", "id");
        zoomInId = resource(source, "zoom_in", "id");
        zoomOutId = resource(source, "zoom_out", "id");
        alternateZoomInId = resource(source, "blank_zoom_in", "id");
        alternateZoomOutId = resource(source, "blank_zoom_out", "id");
        int placeholderId = resource(source, "widget_drawable_whole_backgroud", "drawable");
        placeholder = placeholderId == 0 ? null : bitmap(source.getDrawable(placeholderId));

        nextName = resource(source,"auto_widget_next_road_name_tv","id");
        distanceId = resource(source,"auto_widget_next_road_distance_tv","id");
        distanceUnit = resource(source,"auto_widget_next_road_distance_unit_tv","id");
        turnIcon = resource(source,"auto_widget_turn_info_iv","id");
        gpsWait = resource(source,"widget_daohang_gps_loading","id");
        gpsContainer = resource(source,"widget_daohang_nogps_container","id");
        minutes = resource(source,"widget_total_time_min","id");
        hours = resource(source,"widget_total_time_hour","id");
        days = resource(source,"widget_total_time_day","id");
        totalId = resource(source,"widget_total_distance","id");
        totalUnit = resource(source,"widget_total_distance_unit","id");
        currentName = resource(source,"auto_widget_current_road_name_tv","id");
        currentGuide = resource(source,"daohang_current_road_name","id");
        map = new ImageView(context);
        map.setScaleType(ImageView.ScaleType.MATRIX);
        map.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        addView(map, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        setBackgroundColor(0xff253744);
        setContentDescription("高德地图，打开全屏导航");
        setOnClickListener(v -> openMap.run());

        chrome = new JadeMapChrome(context, openMap, this::changeZoom, this::center);
        addView(chrome, new LayoutParams(-1,-1));
        setVisibility(GONE);
    }

    void setLocation(String place) { chrome.setLocation(place); }
    void setNight(boolean night) {
        // Subtle channel balance, without replacing road or congestion colours.
        map.setColorFilter(new ColorMatrixColorFilter(night ? new float[]{
                .91f,.02f,0,0,0,  .02f,1.02f,.06f,0,6,  0,.10f,.86f,0,2,  0,0,0,1,0
        } : new float[]{
                .95f,.02f,0,0,3,  0,.98f,.02f,0,3,  0,.06f,.91f,0,1,  0,0,0,1,0
        }));
        chrome.setNight(night);
    }

    private static boolean visible(View root, int id) {
        View v = id == 0 ? null : root.findViewById(id);
        return v != null && v.isShown();
    }

    private static String text(View root, int id) {
        View view = id == 0 ? null : root.findViewById(id);
        return view instanceof TextView && view.isShown() ?
                ((TextView)view).getText().toString().trim() : "";
    }

    boolean update(AppWidgetHostView host) {
        ImageView guidance = image(host, guidanceMapId);
        boolean guiding = guidance != null && guidance.isShown();
        Bitmap frame = frame(guiding ? guidance : image(host,quietMapId));
        boolean isQuiet = !guiding && frame != null;
        if (!guiding && frame == null) frame = frame(image(host, movingMapId));
        if (frame == null) return clear();

        Drawable turn = null;
        String distance = "", next = "", summary = "";
        if (guiding) {
            // Use the provider's maneuver, including special intersections. Never guess from a bearing.
            if (visible(host,gpsWait) || visible(host,gpsContainer)) return clear();
            ImageView turnView = image(host,turnIcon);
            if (turnView == null || !turnView.isShown() || turnView.getDrawable()==null) return clear();
            turn = turnView.getDrawable();
            String segment = text(host,distanceId), unit = text(host,distanceUnit);
            next = text(host,nextName);
            if (next.isEmpty() || segment.isEmpty() || unit.isEmpty() || segment.contains("--")) return clear();
            distance = segment + " " + unit;
            String total = text(host,totalId), units = text(host,totalUnit);
            if (total.isEmpty() || units.isEmpty()) return clear();
            summary = JadeRoute.summary(text(host,days), text(host,hours), text(host,minutes),
                    total + " " + units, System.currentTimeMillis());
            if (summary.isEmpty()) return clear();
            offsetX = offsetY = 0;
        }
        if (routeFrame != guiding) {
            routeFrame = guiding;
            offsetX = offsetY = 0;
        }
        if (shown != frame || isQuiet != quietFrame) {
            shown = frame;
            quietFrame = isQuiet;
            map.setImageBitmap(frame);
            positionMap(getWidth(), getHeight());
        } else {
            map.invalidate();
        }
        nativeZoomIn = visibleButton(host, zoomInId);
        nativeZoomOut = visibleButton(host, zoomOutId);
        if (nativeZoomIn == null) nativeZoomIn = visibleButton(host, alternateZoomInId);
        if (nativeZoomOut == null) nativeZoomOut = visibleButton(host, alternateZoomOutId);
        chrome.bind(text(host,guiding ? currentGuide : currentName), turn, distance,
                next, summary, nativeZoomIn != null || widgetZoom != null,
                nativeZoomOut != null || widgetZoom != null);
        setVisibility(VISIBLE);
        return true;
    }

    void pan(float dx,float dy) {
        if (shown == null || routeFrame) return;
        offsetX += dx; offsetY += dy;
        positionMap(getWidth(),getHeight());
        removeCallbacks(restoreCenter);
        postDelayed(restoreCenter,6500);
    }

    private void center() {
        removeCallbacks(restoreCenter);
        offsetX = offsetY = 0;
        positionMap(getWidth(),getHeight());
    }

    boolean clear() {
        removeCallbacks(restoreCenter);
        offsetX = offsetY = 0;
        if (shown != null) {
            map.setImageDrawable(null);
            shown = null;
        }
        nativeZoomIn = nativeZoomOut = null;
        routeFrame = false;
        setVisibility(GONE);
        return false;
    }

    void changeZoom(boolean increase) {
        center();
        View nativeAction = increase ? nativeZoomIn : nativeZoomOut;
        if (nativeAction != null && nativeAction.isShown() && nativeAction.performClick()) return;
        if (widgetZoom != null) widgetZoom.zoom(increase);
    }

    @Override protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
        super.onSizeChanged(width, height, oldWidth, oldHeight);
        positionMap(width, height);
    }

    private void positionMap(int width, int height) {
        Drawable image = map.getDrawable();
        if (image == null || width < 1 || height < 1) return;
        float imageWidth = Math.max(1, image.getIntrinsicWidth());
        float imageHeight = Math.max(1, image.getIntrinsicHeight());
        float scale = Math.max(width / imageWidth, height / imageHeight);
        float drawnHeight = imageHeight * scale;
        // Favor the lower part of the idle map slightly, where the vehicle position
        // is generally drawn. A strong crop cuts off the position at other zoom levels.
        float y = (height - drawnHeight) * (quietFrame ? .57f : .5f);
        mapTransform.setScale(scale, scale);
        float x = (width - imageWidth * scale) / 2f;
        offsetX = Math.max(x,Math.min(-x,offsetX));
        offsetY = Math.max(height - drawnHeight - y,Math.min(-y,offsetY));
        mapTransform.postTranslate(x + offsetX, y + offsetY);
        map.setImageMatrix(mapTransform);
    }

    private Bitmap frame(ImageView image) {
        if (image == null || !image.isShown()) return null;
        Bitmap candidate = bitmap(image.getDrawable());
        if (candidate == null || candidate.isRecycled() || candidate.getWidth() < 160 || candidate.getHeight() < 120)
            return null;
        // This version substitutes a bundled backdrop before the first real RemoteViews frame.
        // A frame must be distinguishable from that backdrop, even after density scaling.
        if (matchesBackdrop(candidate)) return null;
        return candidate;
    }

    private boolean matchesBackdrop(Bitmap candidate) {
        if (placeholder == null || placeholder.isRecycled()) return false;
        try {
            for (int y = 1; y <= 4; y++) {
                for (int x = 1; x <= 4; x++) {
                    if (candidate.getPixel(candidate.getWidth() * x / 5, candidate.getHeight() * y / 5)
                            != placeholder.getPixel(placeholder.getWidth() * x / 5, placeholder.getHeight() * y / 5))
                        return false;
                }
            }
            return true;
        } catch (IllegalStateException sharedBuffer) {
            return candidate == placeholder;
        }
    }

    private static int resource(Resources source, String name, String type) {
        return source.getIdentifier(name, type, AmapHomeWidget.AMAP_PACKAGE);
    }

    private static Bitmap bitmap(Drawable drawable) {
        return drawable instanceof BitmapDrawable ? ((BitmapDrawable) drawable).getBitmap() : null;
    }

    private static ImageView image(View host, int id) {
        View view = id == 0 ? null : host.findViewById(id);
        return view instanceof ImageView ? (ImageView) view : null;
    }

    private static View visibleButton(View host, int id) {
        View button = id == 0 ? null : host.findViewById(id);
        return button != null && button.isShown() && button.isEnabled() && button.hasOnClickListeners() ? button : null;
    }

}
