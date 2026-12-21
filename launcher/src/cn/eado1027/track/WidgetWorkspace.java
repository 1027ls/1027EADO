package cn.eado1027.track;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import java.util.ArrayList;
import java.util.List;

/** Normal mode passes every pointer through; only explicit edit mode captures gestures. */
public final class WidgetWorkspace extends ViewGroup {
    public interface Listener {
        void onEditingChanged(boolean editing);
        void onLayoutChanged(boolean saved);
        void onSelectionChanged(String id, String title);
    }
    private static final String PREFIX = "workspace-v1-";
    private static final String SCHEMA = PREFIX + "layout-schema";
    private static final String CUSTOM = PREFIX + "user-custom";
    private static final String LEGACY_FALLBACK = PREFIX + "legacy-fallback";
    private static final String FALLBACK_SCHEMA = PREFIX + "fallback-schema";
    private int ACCENT = 0xFF167E82;
    private boolean night;
    private final List<Item> items = new ArrayList<Item>();
    private final SharedPreferences prefs;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF frame = new RectF();
    private Listener listener;
    private boolean editing, resizing;
    private int selected = -1;
    private float touchX, touchY;
    private WidgetLayoutPolicy.Rect gestureStart;
    private int currentPreset, fallbackSchema;
    private boolean userCustom, initialSaveFailed, unsavedChanges;

    private static final class Item {
        final String id, title;
        final View view;
        WidgetLayoutPolicy.Rect rect;
        Item(String id, String title, View view, WidgetLayoutPolicy.Rect rect) {
            this.id = id; this.title = title; this.view = view; this.rect = rect;
        }
    }
    public WidgetWorkspace(Context context) {
        super(context);
        prefs = LauncherPreferences.prefs(context);
        migrateStoredLayout();
        setWillNotDraw(false);
        setClipChildren(true);
        setClipToPadding(false);
    }
    public void applyNight(boolean value) { night = value; ACCENT = night ? 0xFF9ADBCB : 0xFF167E82; invalidate(); }
    public void setListener(Listener value) {
        listener = value;
        if (listener != null && initialSaveFailed) {
            initialSaveFailed = false;
            listener.onLayoutChanged(false);
        }
    }
    public void addWidget(String id, View content, String title) {
        for (Item item : items) if (item.id.equals(id)) throw new IllegalArgumentException("Duplicate widget");
        WidgetLayoutPolicy.Rect fallback = WidgetLayoutPolicy.fallbackPreset(id, currentPreset, fallbackSchema);
        WidgetLayoutPolicy.Rect rect = WidgetLayoutPolicy.restore(id,
                stored(id), fallback);
        items.add(new Item(id, title, content, userCustom ? rect : jadePreset(id, currentPreset)));
        addView(content, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
    }
    public void setEditing(boolean value) {
        if (editing == value) return;
        boolean pendingEdit = !value && gestureStart != null && selected >= 0
                && !items.get(selected).rect.equals(gestureStart);
        editing = value;
        requestLayout();
        gestureStart = null;
        if (value && selected < 0 && !items.isEmpty()) selected = 0;
        if (!value) {
            if (pendingEdit) save(true);
            else if (unsavedChanges) save(false);
            else if (listener != null) listener.onLayoutChanged(true);
        }
        invalidate();
        if (listener != null) listener.onEditingChanged(value);
        notifySelection();
    }
    public boolean isEditing() { return editing; }
    public void selectWidget(String id) {
        for (int i = 0; i < items.size(); i++) if (items.get(i).id.equals(id)) {
            selected = i; invalidate(); notifySelection(); return;
        }
    }
    private static WidgetLayoutPolicy.Rect jadePreset(String id, int preset) {
        boolean left = preset == WidgetLayoutPolicy.MAP_LEFT;
        if (WidgetLayoutPolicy.MAP.equals(id)) {
            return preset == WidgetLayoutPolicy.MAP_FULL ? new WidgetLayoutPolicy.Rect(0,0,12,8)
                    : new WidgetLayoutPolicy.Rect(left ? 0 : 5,0,7,8);
        }
        boolean clock = WidgetLayoutPolicy.CLOCK.equals(id);
        return new WidgetLayoutPolicy.Rect(left ? 7 : 0, clock ? 0 : 5, 5, clock ? 5 : 3);
    }

    public void applyPreset(int preset) {
        preset = WidgetLayoutPolicy.normalizePreset(preset);
        for (Item item : items) item.rect = jadePreset(item.id, preset);
        currentPreset = preset;
        userCustom = false;
        gestureStart = null;
        requestLayout(); invalidate(); save(false);
    }
    public void resetLayout() { applyPreset(WidgetLayoutPolicy.DEFAULT_PRESET); }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        setMeasuredDimension(MeasureSpec.getSize(widthSpec), MeasureSpec.getSize(heightSpec));
        for (Item item : items) {
            itemFrame(item, frame);
            item.view.measure(MeasureSpec.makeMeasureSpec(Math.max(1, Math.round(frame.width())), MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(Math.max(1, Math.round(frame.height())), MeasureSpec.EXACTLY));
        }
    }
    @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
        for (Item item : items) {
            itemFrame(item, frame);
            item.view.layout(Math.round(frame.left), Math.round(frame.top),
                    Math.round(frame.right), Math.round(frame.bottom));
        }
    }
    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (!editing) return;
        paint.setColor((night ? 0x1896E3CD : 0x18167E82)); paint.setStrokeWidth(dp(1));
        for (int x = 0; x <= WidgetLayoutPolicy.COLUMNS; x++) {
            float px = getPaddingLeft() + x * cellWidth();
            canvas.drawLine(px, getPaddingTop(), px, getHeight() - getPaddingBottom(), paint);
        }
        for (int y = 0; y <= WidgetLayoutPolicy.ROWS; y++) {
            float py = getPaddingTop() + y * cellHeight();
            canvas.drawLine(getPaddingLeft(), py, getWidth() - getPaddingRight(), py, paint);
        }
    }
    @Override protected void dispatchDraw(Canvas canvas) {
        super.dispatchDraw(canvas);
        if (!editing) return;
        for (int i = 0; i < items.size(); i++) {
            Item item = items.get(i); itemFrame(item, frame);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(Color.argb(i == selected ? 26 : 14, 120, 217, 192));
            canvas.drawRoundRect(frame, dp(18), dp(18), paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(dp(i == selected ? 2 : 1));
            paint.setColor(i == selected ? ACCENT : Color.argb(100, 176, 197, 193));
            canvas.drawRoundRect(frame, dp(18), dp(18), paint);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(i == selected ? ACCENT : (night ? 0xFFC1CFCC : 0xFF426D72));
            paint.setTextSize(dp(12));
            canvas.drawText(item.title + "  " + item.rect.width + "×" + item.rect.height,
                    frame.left + dp(14), frame.top + dp(23), paint);
            if (i == selected) {
                paint.setColor(ACCENT);
                canvas.drawCircle(frame.right - dp(12), frame.bottom - dp(12), dp(14), paint);
                paint.setColor((night ? 0xFF122620 : Color.WHITE)); paint.setStrokeWidth(dp(2));
                canvas.drawLine(frame.right - dp(18), frame.bottom - dp(8),
                        frame.right - dp(8), frame.bottom - dp(18), paint);
                canvas.drawLine(frame.right - dp(13), frame.bottom - dp(7),
                        frame.right - dp(7), frame.bottom - dp(13), paint);
            }
        }
        paint.setStyle(Paint.Style.FILL);
    }
    @Override public boolean onInterceptTouchEvent(MotionEvent event) { return editing; }
    @Override public boolean onTouchEvent(MotionEvent event) {
        if (!editing) return super.onTouchEvent(event);
        float x = event.getX(), y = event.getY();
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                resizing = false;
                if (selected >= 0) {
                    itemFrame(items.get(selected), frame);
                    resizing = Math.abs(x - (frame.right - dp(12))) < dp(28)
                            && Math.abs(y - (frame.bottom - dp(12))) < dp(28);
                }
                if (!resizing) {
                    selected = -1;
                    for (int i = items.size() - 1; i >= 0; i--) {
                        itemFrame(items.get(i), frame);
                        if (frame.contains(x, y)) { selected = i; break; }
                    }
                }
                touchX = x; touchY = y;
                gestureStart = selected < 0 ? null : items.get(selected).rect;
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                notifySelection(); invalidate();
                return true;
            case MotionEvent.ACTION_MOVE:
                if (gestureStart != null && selected >= 0 && event.getPointerCount() == 1) {
                    Item item = items.get(selected);
                    int dx = Math.round((x - touchX) / Math.max(1f, cellWidth()));
                    int dy = Math.round((y - touchY) / Math.max(1f, cellHeight()));
                    WidgetLayoutPolicy.Rect next = resizing
                            ? WidgetLayoutPolicy.resize(item.id, gestureStart, dx, dy)
                            : WidgetLayoutPolicy.move(item.id, gestureStart, dx, dy);
                    if (!next.equals(item.rect)) { item.rect = next; requestLayout(); invalidate(); }
                }
                return true;
            case MotionEvent.ACTION_UP:
                if (gestureStart != null && selected >= 0) {
                    if (!items.get(selected).rect.equals(gestureStart)) save(true);
                }
                gestureStart = null;
                performClick();
                return true;
            case MotionEvent.ACTION_CANCEL:
                if (gestureStart != null && selected >= 0) {
                    items.get(selected).rect = gestureStart; requestLayout(); invalidate();
                }
                gestureStart = null;
                return true;
            default: return true;
        }
    }
    @Override public boolean performClick() { super.performClick(); return true; }
    private void save(boolean actualUserEdit) {
        userCustom |= actualUserEdit;
        boolean saved;
        try {
            SharedPreferences.Editor editor = prefs.edit().putInt(SCHEMA, WidgetLayoutPolicy.LAYOUT_SCHEMA)
                    .putInt(PREFIX + "preset", currentPreset).putBoolean(CUSTOM, userCustom)
                    .putInt(FALLBACK_SCHEMA, WidgetLayoutPolicy.LAYOUT_SCHEMA)
                    .putBoolean(LEGACY_FALLBACK, false);
            for (Item item : items) editor.putString(PREFIX + item.id, item.rect.toString());
            saved = editor.commit();
        } catch (RuntimeException unavailable) { saved = false; }
        unsavedChanges = !saved;
        if (saved) fallbackSchema = WidgetLayoutPolicy.LAYOUT_SCHEMA;
        if (listener != null) listener.onLayoutChanged(saved);
    }

    private void migrateStoredLayout() {
        currentPreset = WidgetLayoutPolicy.normalizePreset(integer(PREFIX + "preset", WidgetLayoutPolicy.DEFAULT_PRESET));
        userCustom = flag(CUSTOM, false);
        int schema = integer(SCHEMA, 1);
        int originalFallback = flag(LEGACY_FALLBACK, false) ? 1 : WidgetLayoutPolicy.normalizeFallbackSchema(schema);
        fallbackSchema = WidgetLayoutPolicy.normalizeFallbackSchema(integer(FALLBACK_SCHEMA, originalFallback));
        WidgetLayoutPolicy.Migration plan = WidgetLayoutPolicy.planMigration(schema, currentPreset,
                userCustom, fallbackSchema, stored(WidgetLayoutPolicy.MAP), stored(WidgetLayoutPolicy.MUSIC),
                stored(WidgetLayoutPolicy.CLOCK));
        if (!plan.needsWrite) return;
        currentPreset = plan.preset;
        userCustom = plan.userCustom;
        try {
            SharedPreferences.Editor editor = prefs.edit().putInt(SCHEMA, WidgetLayoutPolicy.LAYOUT_SCHEMA)
                    .putInt(PREFIX + "preset", plan.preset).putBoolean(CUSTOM, plan.userCustom)
                    .putInt(FALLBACK_SCHEMA, plan.fallbackSchema)
                    .putBoolean(LEGACY_FALLBACK, plan.legacyFallback);
            if (plan.replaceCoordinates) {
                for (String id : new String[]{WidgetLayoutPolicy.MAP, WidgetLayoutPolicy.MUSIC, WidgetLayoutPolicy.CLOCK}) {
                    editor.putString(PREFIX + id, WidgetLayoutPolicy.preset(id, plan.preset).toString());
                }
            }
            if (editor.commit()) {
                currentPreset = plan.preset; userCustom = plan.userCustom;
                fallbackSchema = plan.fallbackSchema;
            } else initialSaveFailed = unsavedChanges = true;
        } catch (RuntimeException unavailable) { initialSaveFailed = unsavedChanges = true; }
    }

    private String stored(String id) {
        try { return prefs.getString(PREFIX + id, null); }
        catch (RuntimeException invalid) { return ""; } // present but invalid: never treat as a fresh layout
    }
    private int integer(String key, int fallback) {
        try { return prefs.getInt(key, fallback); }
        catch (RuntimeException invalid) { return fallback; }
    }
    private boolean flag(String key, boolean fallback) {
        try { return prefs.getBoolean(key, fallback); }
        catch (RuntimeException invalid) { return fallback; }
    }
    private void notifySelection() {
        if (listener == null) return;
        Item item = selected >= 0 && selected < items.size() ? items.get(selected) : null;
        listener.onSelectionChanged(item == null ? "" : item.id, item == null ? "" : item.title);
    }
    private void itemFrame(Item item, RectF out) {
        if (editing || userCustom) {
            pixelFrame(item.rect, out);
            return;
        }
        int width = getMeasuredWidth(), height = getMeasuredHeight();
        int w = Math.round(width * (width >= height * 2.1f ? .435f : .48f));
        int split = Math.round(height * .744f);
        boolean left = currentPreset == WidgetLayoutPolicy.MAP_LEFT;
        int start = left ? width - w : 0;
        if (WidgetLayoutPolicy.MAP.equals(item.id)) {
            out.set(left || currentPreset == WidgetLayoutPolicy.MAP_FULL ? 0 : w, 0,
                    left ? width - w : width, height);
        } else if (WidgetLayoutPolicy.CLOCK.equals(item.id)) {
            out.set(start, 0, start + w, split);
        } else {
            out.set(start, split, start + w, height);
        }
    }

    private void pixelFrame(WidgetLayoutPolicy.Rect rect, RectF out) {
        float gap = dp(5);
        out.set(getPaddingLeft() + rect.x * cellWidth() + gap,
                getPaddingTop() + rect.y * cellHeight() + gap,
                getPaddingLeft() + (rect.x + rect.width) * cellWidth() - gap,
                getPaddingTop() + (rect.y + rect.height) * cellHeight() - gap);
    }
    private float cellWidth() {
        int width = getMeasuredWidth() > 0 ? getMeasuredWidth() : getWidth();
        return Math.max(1, width - getPaddingLeft() - getPaddingRight()) / 12f;
    }
    private float cellHeight() {
        int height = getMeasuredHeight() > 0 ? getMeasuredHeight() : getHeight();
        return Math.max(1, height - getPaddingTop() - getPaddingBottom()) / 8f;
    }
    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
}
