package cn.eado1027.track;

import android.appwidget.AppWidgetHostView;
import android.content.Context;
import android.content.pm.PackageManager;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Typeface;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Presents the real map image delivered to the approved high-resolution Amap widget. */
final class AmapMapPreview extends FrameLayout {
    interface ZoomAction { void zoom(boolean increase); }

    private final ImageView map;
    private final LinearLayout zoom;
    private final TextView zoomIn, zoomOut;
    private final int quietMapId, movingMapId, guidanceMapId;
    private final int zoomInId, zoomOutId, alternateZoomInId, alternateZoomOutId;
    private final Bitmap placeholder;
    private final ZoomAction widgetZoom;
    private final Matrix mapTransform = new Matrix();
    private Bitmap shown;
    private boolean quietFrame;
    private boolean thumbnailMode;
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

        map = new ImageView(context);
        map.setScaleType(ImageView.ScaleType.MATRIX);
        map.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        addView(map, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        setBackgroundColor(0xff253744);
        setContentDescription("高德地图，打开全屏导航");
        setOnClickListener(v -> openMap.run());

        TextView attribution = label("高德地图", 13);
        attribution.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        attribution.setGravity(Gravity.CENTER);
        attribution.setPadding(dp(9), 0, dp(9), 0);
        LayoutParams brand = new LayoutParams(LayoutParams.WRAP_CONTENT, dp(27), Gravity.BOTTOM | Gravity.START);
        brand.setMargins(dp(12), 0, dp(12), dp(12));
        addView(attribution, brand);

        zoom = new LinearLayout(context);
        zoom.setOrientation(LinearLayout.VERTICAL);
        zoomIn = zoomButton("+", "放大地图", true);
        zoomOut = zoomButton("−", "缩小地图", false);
        LayoutParams controls = new LayoutParams(dp(52), LayoutParams.WRAP_CONTENT, Gravity.CENTER_VERTICAL | Gravity.END);
        controls.setMarginEnd(dp(14));
        addView(zoom, controls);
        setVisibility(GONE);
    }

    boolean update(AppWidgetHostView host) {
        ImageView quiet = image(host, quietMapId);
        ImageView guidance = image(host, guidanceMapId);
        // Keep the actual provider layout whenever it supplies turn instructions.
        if (guidance != null && guidance.isShown()) return clear();

        Bitmap frame = frame(quiet);
        boolean isQuiet = frame != null;
        if (!isQuiet) frame = frame(image(host, movingMapId));
        if (frame == null) return clear();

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
        zoomIn.setVisibility(!thumbnailMode && (nativeZoomIn != null || widgetZoom != null) ? VISIBLE : GONE);
        zoomOut.setVisibility(!thumbnailMode && (nativeZoomOut != null || widgetZoom != null) ? VISIBLE : GONE);
        zoom.setVisibility(!thumbnailMode && (nativeZoomIn != null || nativeZoomOut != null || widgetZoom != null) ? VISIBLE : GONE);
        setVisibility(VISIBLE);
        return true;
    }

    void setThumbnailMode(boolean value) {
        thumbnailMode = value;
        if (value) zoom.setVisibility(GONE);
    }

    boolean clear() {
        if (shown != null) {
            map.setImageDrawable(null);
            shown = null;
        }
        nativeZoomIn = nativeZoomOut = null;
        setVisibility(GONE);
        return false;
    }

    void changeZoom(boolean increase) {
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
        mapTransform.postTranslate((width - imageWidth * scale) / 2f, y);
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

    private TextView zoomButton(String title, String description, boolean increase) {
        TextView button = label(title, 26);
        button.setGravity(Gravity.CENTER);
        button.setContentDescription(description);
        button.setOnClickListener(v -> changeZoom(increase));
        LinearLayout.LayoutParams position = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(49));
        position.topMargin = dp(3);
        zoom.addView(button, position);
        return button;
    }

    private TextView label(String text, int sp) {
        TextView label = new TextView(getContext());
        label.setText(text);
        label.setTextSize(sp);
        label.setTextColor(Color.WHITE);
        label.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        GradientDrawable surface = new GradientDrawable();
        surface.setColor(0xe6213448);
        surface.setCornerRadius(dp(9));
        label.setBackground(surface);
        return label;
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

    private int dp(float value) { return Math.round(value * getResources().getDisplayMetrics().density); }
}
