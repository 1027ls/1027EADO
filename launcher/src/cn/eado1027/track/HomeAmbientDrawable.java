package cn.eado1027.track;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.SystemClock;
import android.view.View;
import java.io.InputStream;
import java.util.Arrays;

/** Slow decorative desktop atmosphere, independent of music and audio input.
 * The host calls all methods on the main thread and runs it only while the home is visible.
 * A single Drawable.Callback tick is scheduled while active; there is no private Handler.
 */
public final class HomeAmbientDrawable extends Drawable {
    private static final long PERIOD_MS = 15000L, FRAME_MS = 50L;
    private static final double TAU = Math.PI * 2.0;
    private static final int[] DAY = {0xff83c6eb, 0xffb4d8ef, 0xffedc9dc, 0xffffdfb8};
    private static final int[] NIGHT = {0xff2e5377, 0xff355f79, 0xff584e77, 0xff795f59};
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Shader[] clouds = new Shader[4];
    private final Matrix[] transforms = {new Matrix(), new Matrix(), new Matrix(), new Matrix()};
    private final Rect photoCrop = new Rect();
    private final RectF horizonBounds = new RectF();
    private final Bitmap defaultPhotograph;
    private Bitmap photograph;
    private Shader base;
    private ColorFilter filter;
    private boolean night, running, clockActive, scheduled, released, resourcesDirty = true;
    private int alpha = 255;
    private double phase, anchorPhase;
    private long anchorAt;

    public HomeAmbientDrawable(Context context, boolean night) {
        this.night = night;
        defaultPhotograph = BitmapFactory.decodeResource(context.getResources(), R.drawable.cockpit_mountains);
        photograph = defaultPhotograph;
    }

    static Bitmap decodeWallpaper(Context context, Uri uri) {
        if (context == null || uri == null) return null;
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        decodeSource(context, uri, bounds);
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inPreferredConfig = Bitmap.Config.RGB_565;
        options.inDither = true;
        int sample = 1;
        while (bounds.outWidth / sample > 2560 || bounds.outHeight / sample > 1920) sample *= 2;
        options.inSampleSize = sample;
        return decodeSource(context, uri, options);
    }

    private static Bitmap decodeSource(Context context, Uri uri, BitmapFactory.Options options) {
        if ("file".equalsIgnoreCase(uri.getScheme())) {
            return BitmapFactory.decodeFile(uri.getPath(), options);
        }
        try (InputStream input = context.getContentResolver().openInputStream(uri)) {
            return input == null ? null : BitmapFactory.decodeStream(input, null, options);
        } catch (Exception unreadable) { return null; }
    }

    public void setPhotograph(Bitmap value) {
        if (released || value == null || value.isRecycled() || value == photograph) return;
        if (photograph != null && photograph != defaultPhotograph && !photograph.isRecycled()) photograph.recycle();
        photograph = value; resourcesDirty = true; invalidateSelf();
    }

    public void restoreDefaultPhotograph() {
        if (released || photograph == defaultPhotograph) return;
        if (photograph != null && !photograph.isRecycled()) photograph.recycle();
        photograph = defaultPhotograph; resourcesDirty = true; invalidateSelf();
    }

    public void applyNight(boolean value) {
        if (released || night == value) return;
        night = value; resourcesDirty = true; invalidateSelf();
    }
    public void setRunning(boolean value) {
        if (released) return;
        running = value; reconcile();
    }
    public void release() {
        if (released) return;
        freeze(); released = true; running = false;
        base = null; Arrays.fill(clouds, null); filter = null;
        if (photograph != null && photograph != defaultPhotograph && !photograph.isRecycled()) photograph.recycle();
        if (defaultPhotograph != null && !defaultPhotograph.isRecycled()) defaultPhotograph.recycle();
        photograph = null;
    }

    private boolean eligible() {
        Rect bounds = getBounds();
        Callback host = getCallback();
        boolean shown = host != null && (!(host instanceof View)
                || ((View)host).isShown() && ((View)host).getWindowVisibility() == View.VISIBLE);
        return !released && running && isVisible() && alpha > 0 && shown
                && bounds.width() > 0 && bounds.height() > 0;
    }
    private void reconcile() {
        if (!eligible()) { freeze(); return; }
        if (!clockActive) {
            anchorAt = SystemClock.uptimeMillis(); anchorPhase = phase; clockActive = true;
            invalidateSelf();
        }
        if (!scheduled) {
            scheduled = true;
            scheduleSelf(tick, SystemClock.uptimeMillis() + FRAME_MS);
        }
    }
    private void updatePhase(long now) {
        if (!clockActive) return;
        long elapsed = Math.max(0L, now - anchorAt);
        phase = anchorPhase + (elapsed % PERIOD_MS) / (double) PERIOD_MS;
        if (phase >= 1.0) phase -= 1.0;
    }
    private void freeze() {
        updatePhase(SystemClock.uptimeMillis()); clockActive = false;
        unscheduleSelf(tick); scheduled = false;
    }
    private final Runnable tick = new Runnable() { @Override public void run() {
        scheduled = false;
        if (!eligible()) { freeze(); return; }
        updatePhase(SystemClock.uptimeMillis());
        invalidateSelf();
        reconcile();
    }};

    @Override public void draw(Canvas canvas) {
        if (released) return;
        reconcile();
        Rect bounds = getBounds();
        if (alpha == 0 || bounds.width() <= 0 || bounds.height() <= 0) return;
        updatePhase(SystemClock.uptimeMillis());
        if (resourcesDirty) rebuild(bounds);
        paint.setStyle(Paint.Style.FILL); paint.setColor(Color.WHITE);
        paint.setColorFilter(filter); paint.setAlpha(alpha); paint.setShader(base);
        canvas.drawRect(bounds, paint);
        if (photograph != null && !photoCrop.isEmpty()) {
            paint.setShader(null);
            paint.setFilterBitmap(true);
            paint.setAlpha(alpha * (night ? 74 : 96) / 255);
            int saved = canvas.save();
            canvas.clipRect(bounds);
            canvas.drawBitmap(photograph, photoCrop, horizonBounds, paint);
            canvas.restoreToCount(saved);
        }
        float width = bounds.width(), height = bounds.height();
        float size = Math.min(width, height);
        double angle = phase * TAU;
        paint.setAlpha(alpha * (night ? 48 : 52) / 255);
        for (int i = 0; i < clouds.length; i++) {
            double offset = angle + i * Math.PI * .5;
            float x = bounds.left + width * (.5f + .43f * (float)Math.cos(offset));
            float y = bounds.top + height * (.5f + .38f * (float)Math.sin(offset + i * .28));
            float radius = Math.max(1f, size * (.82f + .11f * (float)Math.sin(offset + 1.2)));
            Matrix matrix = transforms[i];
            matrix.reset(); matrix.setScale(radius, radius); matrix.postTranslate(x, y);
            clouds[i].setLocalMatrix(matrix); paint.setShader(clouds[i]);
            canvas.drawCircle(x, y, radius, paint);
        }
        paint.setShader(null);
    }
    private void rebuild(Rect bounds) {
        resourcesDirty = false;
        horizonBounds.set(bounds);
        horizonBounds.offset(0f, bounds.height() * .28f);
        if (photograph != null) {
            int width = photograph.getWidth(), height = photograph.getHeight();
            float aspect = bounds.width() / (float) bounds.height();
            int cropWidth = Math.min(width, Math.max(1, Math.round(height * aspect)));
            int cropHeight = Math.min(height, Math.max(1, Math.round(width / aspect)));
            int left = (width - cropWidth) / 2, top = (height - cropHeight) / 2;
            photoCrop.set(left, top, left + cropWidth, top + cropHeight);
        }
        base = new LinearGradient(bounds.left, bounds.top, bounds.right, bounds.bottom,
                night ? new int[]{0xff182a3e, 0xff21354b, 0xff343d50}
                        : new int[]{0xff89c4e7, 0xffd6dff0, 0xfff4dce3},
                null, Shader.TileMode.CLAMP);
        int[] palette = night ? NIGHT : DAY;
        for (int i = 0; i < clouds.length; i++) {
            int color = palette[i];
            clouds[i] = new RadialGradient(0f, 0f, 1f,
                    new int[]{color, (color & 0x00ffffff) | 0x77000000, color & 0x00ffffff},
                    new float[]{0f, .55f, 1f}, Shader.TileMode.CLAMP);
        }
    }
    @Override protected void onBoundsChange(Rect bounds) { resourcesDirty = true; reconcile(); }
    @Override public boolean setVisible(boolean visible, boolean restart) {
        boolean changed = super.setVisible(visible, restart);
        reconcile(); return changed;
    }
    @Override public void setAlpha(int value) {
        if (released) return;
        alpha = Math.max(0, Math.min(255, value)); reconcile(); invalidateSelf();
    }
    @Override public int getAlpha() { return alpha; }
    @Override public void setColorFilter(ColorFilter value) { if (!released) { filter = value; invalidateSelf(); } }
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
