package cn.eado1027.track;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;

/** Cockpit colors, local artwork and translucent surfaces, compatible with API 17. */
public final class CockpitTheme {
    private CockpitTheme() { }

    public static Drawable background(boolean night) {
        return new GradientDrawable(GradientDrawable.Orientation.TL_BR, night
                ? new int[]{0xff091522, 0xff102334, 0xff142e40}
                : new int[]{0xffc8e8db, 0xffedf4ec, 0xfffaf6e9});
    }

    public static Drawable card(Context context, boolean night, float radiusDp) {
        float density = context.getResources().getDisplayMetrics().density;
        GradientDrawable glass = new GradientDrawable(GradientDrawable.Orientation.TL_BR, night
                ? new int[]{0xf0162d40, 0xf014283b, 0xf0102132}
                : new int[]{0xecf6faf5, 0xeff1f7ee, 0xecfffbee});
        float safeRadius = Float.isNaN(radiusDp) || Float.isInfinite(radiusDp) ? 20f : Math.max(0f, Math.min(80f, radiusDp));
        glass.setCornerRadius(safeRadius * density);
        glass.setStroke(Math.max(1, Math.round(density * .75f)), night
                ? Color.argb(54, 148, 195, 217) : Color.argb(224, 252, 255, 248));
        return glass;
    }

    public static Drawable homeCard(Context context, boolean night, float radiusDp, boolean music) {
        float density = context.getResources().getDisplayMetrics().density;
        GradientDrawable surface = new GradientDrawable(GradientDrawable.Orientation.TL_BR, homeColors(night, music));
        surface.setCornerRadius(radiusDp * density);
        surface.setStroke(Math.max(1, Math.round(density)), homeEdge(night));
        return surface;
    }

    public static Drawable homeArtwork(Context context, boolean night, int imageResource) {
        Bitmap photo = BitmapFactory.decodeResource(context.getResources(), imageResource);
        float density = context.getResources().getDisplayMetrics().density;
        boolean music = imageResource == R.drawable.card_music_background;
        return photo == null ? homeCard(context, night, 23, music) : new Artwork(photo, night, music, density);
    }

    private static int[] homeColors(boolean night, boolean music) {
        if (night) return music ? new int[]{0xd82b4058, 0xd52c3f53, 0xda354255}
                : new int[]{0xdb243b50, 0xd52d4356, 0xd83a4655};
        return music ? new int[]{0xccebf5f6, 0xcce2edf5, 0xd1f4e4e9}
                : new int[]{0xcce8f3f5, 0xc9e7edf4, 0xd2f5e8e7};
    }

    private static int homeEdge(boolean night) { return night ? 0x748db2c0 : 0xe6faffff; }

    private static final class Artwork extends Drawable {
        private final Bitmap photo;
        private final int[] surfaceColors;
        private final int artAlpha;
        private final float radius;
        private final RectF area = new RectF();
        private final Paint image = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final Paint shade = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint edge = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final BitmapShader crop;

        Artwork(Bitmap photo, boolean night, boolean music, float density) {
            this.photo = photo;
            surfaceColors = homeColors(night, music);
            artAlpha = night ? 32 : 42;
            radius = 23 * density;
            crop = new BitmapShader(photo, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            image.setShader(crop);
            ColorMatrix wash = new ColorMatrix();
            wash.setSaturation(.14f);
            image.setColorFilter(new ColorMatrixColorFilter(wash));
            image.setAlpha(artAlpha);
            edge.setStyle(Paint.Style.STROKE);
            edge.setStrokeWidth(Math.max(1, density));
            edge.setColor(homeEdge(night));
        }

        @Override protected void onBoundsChange(Rect bounds) {
            area.set(bounds);
            if (area.isEmpty()) return;
            float scale = Math.max(area.width() / photo.getWidth(), area.height() / photo.getHeight());
            Matrix cropMatrix = new Matrix();
            cropMatrix.setScale(scale, scale);
            cropMatrix.postTranslate(area.centerX() - photo.getWidth() * scale / 2f,
                    area.centerY() - photo.getHeight() * scale / 2f);
            crop.setLocalMatrix(cropMatrix);
            shade.setShader(new LinearGradient(area.left, area.top, area.right, area.bottom,
                    surfaceColors, new float[]{0f, .5f, 1f}, Shader.TileMode.CLAMP));
        }

        @Override public void draw(Canvas canvas) {
            canvas.drawRoundRect(area, radius, radius, shade);
            canvas.drawRoundRect(area, radius, radius, image);
            canvas.drawRoundRect(area, radius, radius, edge);
        }
        @Override public void setAlpha(int alpha) {
            image.setAlpha(artAlpha * alpha / 255); shade.setAlpha(alpha); invalidateSelf();
        }
        @Override public void setColorFilter(ColorFilter filter) { shade.setColorFilter(filter); invalidateSelf(); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    /** Modal surfaces obscure underlying labels while preserving the cockpit palette. */
    public static Drawable dialog(Context context, boolean night, float radiusDp) {
        float density = context.getResources().getDisplayMetrics().density;
        GradientDrawable surface = new GradientDrawable(GradientDrawable.Orientation.TL_BR, night
                ? new int[]{0xfd152b3e, 0xfd0e1d2c}
                : new int[]{0xfaf8fcf5, 0xf8e6f3ed});
        float safeRadius = Float.isNaN(radiusDp) || Float.isInfinite(radiusDp) ? 20f : Math.max(0f, Math.min(80f, radiusDp));
        surface.setCornerRadius(safeRadius * density);
        surface.setStroke(Math.max(1, Math.round(density * .75f)), night
                ? Color.argb(66, 150, 204, 222) : Color.argb(232, 252, 255, 248));
        return surface;
    }

    public static int foreground(boolean night) { return night ? 0xffdeebf4 : 0xff1d3936; }
    public static int secondary(boolean night) { return night ? 0xffa1b8ca : 0xff4a625b; }
    public static int accent(boolean night) { return night ? 0xff70dfc5 : 0xff006c56; }
}
