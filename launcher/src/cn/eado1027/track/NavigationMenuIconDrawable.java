package cn.eado1027.track;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;

/**
 * Local Iconfont SVG artwork, converted offline to filled Android paths.
 * Source: iconfont.cn collections 54784 (royaljinchen) and 9402 (Ant Design).
 * The original SVGs and conversion evidence are in the Iconfont validation record.
 * Headphone/app-grid gradients are local recoloring. See raw/iconfont_notice.txt.
 */
public final class NavigationMenuIconDrawable extends Drawable {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Layer[] layers;
    private final Shader gradient;
    private int alpha = 255;
    private ColorFilter filter;

    /** nav/music/apps/settings/back/menu/previous/play/pause/next; unknown uses apps. */
    public NavigationMenuIconDrawable(String kind) {
        layers = build(kind);
        paint.setStyle(Paint.Style.FILL);
        if ("music".equals(kind)) {
            gradient = new LinearGradient(128f, 128f, 896f, 896f,
                    0xff3668f5, 0xff8d54e9, Shader.TileMode.CLAMP);
        } else if ("apps".equals(kind) || !isKnown(kind)) {
            gradient = new LinearGradient(128f, 128f, 896f, 896f,
                    0xff279ae4, 0xff5ac9bc, Shader.TileMode.CLAMP);
        } else {
            gradient = null;
        }
    }

    private static boolean isKnown(String kind) {
        return "nav".equals(kind) || "music".equals(kind) || "apps".equals(kind)
                || "settings".equals(kind) || "back".equals(kind) || "menu".equals(kind)
                || "previous".equals(kind) || "play".equals(kind) || "pause".equals(kind)
                || "next".equals(kind);
    }

    @Override public void draw(Canvas canvas) {
        Rect bounds = getBounds();
        float side = Math.min(bounds.width(), bounds.height());
        if (side <= 0f || alpha == 0) return;
        int save = canvas.save();
        canvas.translate(bounds.left + (bounds.width() - side) * 0.5f,
                bounds.top + (bounds.height() - side) * 0.5f);
        canvas.scale(side / 1024f, side / 1024f);
        paint.setColorFilter(filter);
        paint.setShader(gradient);
        for (Layer layer : layers) {
            paint.setColor(layer.color);
            paint.setAlpha(alpha);
            canvas.drawPath(layer.path, paint);
        }
        canvas.restoreToCount(save);
    }

    @Override public void setAlpha(int value) {
        int clamped = Math.max(0, Math.min(255, value));
        if (alpha != clamped) { alpha = clamped; invalidateSelf(); }
    }
    @Override public int getAlpha() { return alpha; }
    @Override public void setColorFilter(ColorFilter value) {
        filter = value; invalidateSelf();
    }
    @Override public ColorFilter getColorFilter() { return filter; }
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    @Override public int getIntrinsicWidth() { return 24; }
    @Override public int getIntrinsicHeight() { return 24; }

    private static final class Layer {
        final int color;
        final Path path;
        Layer(int color, Path path) { this.color = color; this.path = path; }
    }

    // Offline-normalized SVG instructions: move, line, quadratic, cubic, close.
    private static Layer layer(int color, boolean evenOdd, float... data) {
        Path path = new Path();
        if (evenOdd) path.setFillType(Path.FillType.EVEN_ODD);
        int i = 0;
        while (i < data.length) {
            int op = (int) data[i++];
            switch (op) {
                case 0: path.moveTo(data[i], data[i + 1]); i += 2; break;
                case 1: path.lineTo(data[i], data[i + 1]); i += 2; break;
                case 2: path.quadTo(data[i], data[i + 1], data[i + 2], data[i + 3]); i += 4; break;
                case 3: path.cubicTo(data[i], data[i + 1], data[i + 2], data[i + 3],
                        data[i + 4], data[i + 5]); i += 6; break;
                case 4: path.close(); break;
                default: throw new IllegalArgumentException("Invalid local icon path");
            }
        }
        return new Layer(color, path);
    }

    private static Layer[] build(String kind) {
        // Iconfont 48799196 / map
        if ("nav".equals(kind)) return new Layer[] {
            layer(0xff318a9b, false,
                    0f, 80f, 216f, 1f, 336f, 112f, 2f, 344f, 108f, 352f,
                    108f, 1f, 352f, 820f, 2f, 344f, 820f, 336f, 824f, 1f,
                    80f, 928f, 2f, 48f, 940f, 48f, 904f, 1f, 48f, 248f,
                    2f, 48f, 228f, 80f, 216f, 4f),
            layer(0xffe9a52b, false,
                    0f, 352f, 108f, 2f, 360f, 108f, 368f, 112f, 1f, 656f,
                    216f, 2f, 664f, 220f, 672f, 220f, 1f, 672f, 932f, 2f,
                    664f, 932f, 656f, 928f, 1f, 368f, 824f, 2f, 360f, 820f,
                    352f, 820f, 4f),
            layer(0xff2879ce, false,
                    0f, 672f, 220f, 2f, 680f, 220f, 688f, 216f, 1f, 944f,
                    112f, 2f, 976f, 100f, 976f, 136f, 1f, 976f, 792f, 2f,
                    976f, 816f, 952f, 824f, 1f, 688f, 928f, 2f, 680f, 932f,
                    672f, 932f, 4f)
        };

        // Iconfont 4936666 / customerservice-fill
        if ("music".equals(kind)) return new Layer[] {
            layer(0xffffffff, false,
                    0f, 512f, 128f, 3f, 299.9f, 128f, 128f, 299.9f, 128f, 512f,
                    1f, 128f, 872f, 3f, 128f, 885.3f, 138.7f, 896f, 152f, 896f,
                    1f, 336f, 896f, 3f, 371.3f, 896f, 400f, 867.3f, 400f, 832f,
                    1f, 400f, 624f, 3f, 400f, 588.7f, 371.3f, 560f, 336f, 560f,
                    1f, 200f, 560f, 1f, 200f, 512f, 3f, 200f, 339.7f, 339.7f,
                    200f, 512f, 200f, 3f, 684.3f, 200f, 824f, 339.7f, 824f, 512f,
                    1f, 824f, 560f, 1f, 688f, 560f, 3f, 652.7f, 560f, 624f,
                    588.7f, 624f, 624f, 1f, 624f, 832f, 3f, 624f, 867.3f, 652.7f,
                    896f, 688f, 896f, 1f, 872f, 896f, 3f, 885.3f, 896f, 896f,
                    885.3f, 896f, 872f, 1f, 896f, 512f, 3f, 896f, 299.9f, 724.1f,
                    128f, 512f, 128f, 4f)
        };

        // Iconfont 4936584 / app store-fill
        if ("apps".equals(kind)) return new Layer[] {
            layer(0xffffffff, false,
                    0f, 864f, 144f, 1f, 560f, 144f, 3f, 551.2f, 144f, 544f,
                    151.2f, 544f, 160f, 1f, 544f, 464f, 3f, 544f, 472.8f, 551.2f,
                    480f, 560f, 480f, 1f, 864f, 480f, 3f, 872.8f, 480f, 880f,
                    472.8f, 880f, 464f, 1f, 880f, 160f, 3f, 880f, 151.2f, 872.8f,
                    144f, 864f, 144f, 4f, 0f, 864f, 544f, 1f, 560f, 544f,
                    3f, 551.2f, 544f, 544f, 551.2f, 544f, 560f, 1f, 544f, 864f,
                    3f, 544f, 872.8f, 551.2f, 880f, 560f, 880f, 1f, 864f, 880f,
                    3f, 872.8f, 880f, 880f, 872.8f, 880f, 864f, 1f, 880f, 560f,
                    3f, 880f, 551.2f, 872.8f, 544f, 864f, 544f, 4f, 0f, 464f,
                    144f, 1f, 160f, 144f, 3f, 151.2f, 144f, 144f, 151.2f, 144f,
                    160f, 1f, 144f, 464f, 3f, 144f, 472.8f, 151.2f, 480f, 160f,
                    480f, 1f, 464f, 480f, 3f, 472.8f, 480f, 480f, 472.8f, 480f,
                    464f, 1f, 480f, 160f, 3f, 480f, 151.2f, 472.8f, 144f, 464f,
                    144f, 4f, 0f, 464f, 544f, 1f, 160f, 544f, 3f, 151.2f,
                    544f, 144f, 551.2f, 144f, 560f, 1f, 144f, 864f, 3f, 144f,
                    872.8f, 151.2f, 880f, 160f, 880f, 1f, 464f, 880f, 3f, 472.8f,
                    880f, 480f, 872.8f, 480f, 864f, 1f, 480f, 560f, 3f, 480f,
                    551.2f, 472.8f, 544f, 464f, 544f, 4f)
        };

        // Iconfont 48799232 / settings
        if ("settings".equals(kind)) return new Layer[] {
            layer(0xff2563eb, false,
                    0f, 480f, 48f, 1f, 544f, 48f, 2f, 576f, 48f, 576f,
                    80f, 1f, 576f, 164f, 2f, 624f, 176f, 666f, 202f, 1f,
                    730f, 138f, 2f, 752f, 116f, 774f, 138f, 1f, 886f, 250f,
                    2f, 908f, 272f, 886f, 294f, 1f, 822f, 358f, 2f, 848f,
                    400f, 860f, 448f, 1f, 944f, 448f, 2f, 976f, 448f, 976f,
                    480f, 1f, 976f, 544f, 2f, 976f, 576f, 944f, 576f, 1f,
                    860f, 576f, 2f, 848f, 624f, 822f, 666f, 1f, 886f, 730f,
                    2f, 908f, 752f, 886f, 774f, 1f, 774f, 886f, 2f, 752f,
                    908f, 730f, 886f, 1f, 666f, 822f, 2f, 624f, 848f, 576f,
                    860f, 1f, 576f, 944f, 2f, 576f, 976f, 544f, 976f, 1f,
                    480f, 976f, 2f, 448f, 976f, 448f, 944f, 1f, 448f, 860f,
                    2f, 400f, 848f, 358f, 822f, 1f, 294f, 886f, 2f, 272f,
                    908f, 250f, 886f, 1f, 138f, 774f, 2f, 116f, 752f, 138f,
                    730f, 1f, 202f, 666f, 2f, 176f, 624f, 164f, 576f, 1f,
                    80f, 576f, 2f, 48f, 576f, 48f, 544f, 1f, 48f, 480f,
                    2f, 48f, 448f, 80f, 448f, 1f, 164f, 448f, 2f, 176f,
                    400f, 202f, 358f, 1f, 138f, 294f, 2f, 116f, 272f, 138f,
                    250f, 1f, 250f, 138f, 2f, 272f, 116f, 294f, 138f, 1f,
                    358f, 202f, 2f, 400f, 176f, 448f, 164f, 1f, 448f, 80f,
                    2f, 448f, 48f, 480f, 48f, 4f, 0f, 688f, 512f, 3f,
                    688f, 414.797884f, 609.202116f, 336f, 512f, 336f, 3f, 414.797884f, 336f, 336f,
                    414.797884f, 336f, 512f, 3f, 336f, 609.202116f, 414.797884f, 688f, 512f, 688f,
                    3f, 609.202116f, 688f, 688f, 609.202116f, 688f, 512f, 4f),
            layer(0xfff59e0b, false,
                    0f, 752f, 512f, 3f, 752f, 379.45166f, 644.54834f, 272f, 512f, 272f,
                    3f, 379.45166f, 272f, 272f, 379.45166f, 272f, 512f, 3f, 272f, 644.54834f,
                    379.45166f, 752f, 512f, 752f, 3f, 644.54834f, 752f, 752f, 644.54834f, 752f,
                    512f, 4f, 0f, 688f, 512f, 3f, 688f, 414.797884f, 609.202116f, 336f,
                    512f, 336f, 3f, 414.797884f, 336f, 336f, 414.797884f, 336f, 512f, 3f,
                    336f, 609.202116f, 414.797884f, 688f, 512f, 688f, 3f, 609.202116f, 688f, 688f,
                    609.202116f, 688f, 512f, 4f)
        };

        // Iconfont 4767012 / left
        if ("back".equals(kind)) return new Layer[] {
            layer(0xffffffff, false,
                    0f, 724f, 218.3f, 1f, 724f, 141f, 3f, 724f, 134.3f, 716.3f,
                    130.6f, 711.1f, 134.7f, 1f, 260.3f, 486.8f, 3f, 243.9f, 499.6f, 243.9f,
                    524.3f, 260.3f, 537.1f, 1f, 711.1f, 889.2f, 3f, 716.4f, 893.3f, 724f,
                    889.6f, 724f, 882.9f, 1f, 724f, 805.6f, 3f, 724f, 800.7f, 721.7f,
                    796f, 717.9f, 793f, 1f, 357.9f, 512f, 1f, 717.9f, 230.9f, 3f,
                    721.7f, 227.9f, 724f, 223.2f, 724f, 218.3f, 4f)
        };

        // Iconfont 4767059 / menu
        if ("menu".equals(kind)) return new Layer[] {
            layer(0xffffffff, false,
                    0f, 904f, 160f, 1f, 120f, 160f, 3f, 115.6f, 160f, 112f,
                    163.6f, 112f, 168f, 1f, 112f, 232f, 3f, 112f, 236.4f, 115.6f,
                    240f, 120f, 240f, 1f, 904f, 240f, 3f, 908.4f, 240f, 912f,
                    236.4f, 912f, 232f, 1f, 912f, 168f, 3f, 912f, 163.6f, 908.4f,
                    160f, 904f, 160f, 4f, 0f, 904f, 784f, 1f, 120f, 784f,
                    3f, 115.6f, 784f, 112f, 787.6f, 112f, 792f, 1f, 112f, 856f,
                    3f, 112f, 860.4f, 115.6f, 864f, 120f, 864f, 1f, 904f, 864f,
                    3f, 908.4f, 864f, 912f, 860.4f, 912f, 856f, 1f, 912f, 792f,
                    3f, 912f, 787.6f, 908.4f, 784f, 904f, 784f, 4f, 0f, 904f,
                    472f, 1f, 120f, 472f, 3f, 115.6f, 472f, 112f, 475.6f, 112f,
                    480f, 1f, 112f, 544f, 3f, 112f, 548.4f, 115.6f, 552f, 120f,
                    552f, 1f, 904f, 552f, 3f, 908.4f, 552f, 912f, 548.4f, 912f,
                    544f, 1f, 912f, 480f, 3f, 912f, 475.6f, 908.4f, 472f, 904f,
                    472f, 4f)
        };

        // Iconfont 6598350 / step-backward
        if ("previous".equals(kind)) return new Layer[] {
            layer(0xffffffff, false,
                    0f, 347.591f, 528.95f, 1f, 730.801f, 829.974f, 3f, 745.05f, 841.166f, 766f,
                    831.078f, 766f, 813.024f, 1f, 766f, 210.974f, 3f, 766f, 192.924f, 745.05f,
                    182.834f, 730.801f, 194.026f, 1f, 347.591f, 495.049f, 3f, 336.581f, 503.699f, 336.581f,
                    520.301f, 347.591f, 528.95f, 0f, 330f, 864f, 1f, 266f, 864f, 3f,
                    261.581722f, 864f, 258f, 860.418278f, 258f, 856f, 1f, 258f, 168f, 3f,
                    258f, 163.581722f, 261.581722f, 160f, 266f, 160f, 1f, 330f, 160f, 3f,
                    334.418278f, 160f, 338f, 163.581722f, 338f, 168f, 1f, 338f, 856f, 3f,
                    338f, 860.418278f, 334.418278f, 864f, 330f, 864f)
        };

        // Iconfont 6598342 / caret-right
        if ("play".equals(kind)) return new Layer[] {
            layer(0xffffffff, false,
                    0f, 715.8f, 493.5f, 1f, 335f, 165.1f, 3f, 320.8f, 152.9f, 300f,
                    163.9f, 300f, 183.6f, 1f, 300f, 840.4f, 3f, 300f, 860.1f, 320.8f,
                    871.1f, 335f, 858.9f, 1f, 715.8f, 530.5f, 3f, 726.7f, 521.1f, 726.7f,
                    502.9f, 715.8f, 493.5f, 4f)
        };

        // Iconfont 4767104 / pause
        if ("pause".equals(kind)) return new Layer[] {
            layer(0xffffffff, false,
                    0f, 304f, 176f, 1f, 384f, 176f, 1f, 384f, 848f, 1f,
                    304f, 848f, 4f, 0f, 712f, 176f, 1f, 648f, 176f, 3f,
                    643.6f, 176f, 640f, 179.6f, 640f, 184f, 1f, 640f, 840f, 3f,
                    640f, 844.4f, 643.6f, 848f, 648f, 848f, 1f, 712f, 848f, 3f,
                    716.4f, 848f, 720f, 844.4f, 720f, 840f, 1f, 720f, 184f, 3f,
                    720f, 179.6f, 716.4f, 176f, 712f, 176f, 4f)
        };

        // Iconfont 6598351 / step-forward
        if ("next".equals(kind)) return new Layer[] {
            layer(0xffffffff, false,
                    0f, 676.409f, 528.95f, 1f, 293.199f, 829.974f, 3f, 278.95f, 841.166f, 258f,
                    831.078f, 258f, 813.024f, 1f, 258f, 210.974f, 3f, 258f, 192.924f, 278.95f,
                    182.834f, 293.199f, 194.026f, 1f, 676.409f, 495.049f, 3f, 687.419f, 503.699f, 687.419f,
                    520.301f, 676.409f, 528.95f, 0f, 694f, 864f, 1f, 758f, 864f, 3f,
                    762.418278f, 864f, 766f, 860.418278f, 766f, 856f, 1f, 766f, 168f, 3f,
                    766f, 163.581722f, 762.418278f, 160f, 758f, 160f, 1f, 694f, 160f, 3f,
                    689.581722f, 160f, 686f, 163.581722f, 686f, 168f, 1f, 686f, 856f, 3f,
                    686f, 860.418278f, 689.581722f, 864f, 694f, 864f)
        };
        return build("apps");
    }
}
