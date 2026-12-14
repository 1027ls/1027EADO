package cn.eado1027.track;

import android.graphics.Bitmap;
import java.util.WeakHashMap;

/** Recognizes only kw.apk's exact drawable_7f0701b5.png pattern, never generic dark art.
 * Source: 516x516 PNG SHA256 6d4efbdf3c53ea25689c352f2964048f081754afa4379ff543365401e92e93c1.
 * Samples were precomputed offline, at least twelve source pixels from color boundaries.
 * No scaling, decoding, asset access, or whole-image hashing runs on the UI thread.
 */
public final class KuwoPlaceholderArtwork {
    private KuwoPlaceholderArtwork() { }
    private static final int[] POINTS = {
        0,1,2,9,10,11,12,15,16,17,18,19,20,23,24,26,27,28,31,32,33,35,37,38,
        40,41,42,43,45,46,49,50,51,52,53,54,55,56,57,58,61,63,64,65,66,67,68,70,
        73,75,76,77,78,79,80,82,85,86,87,88,89,90,91,92,93,94,97,98,100,101,102,103,
        105,106,108,110,111,112,115,116,117,119,120,123,124,125,126,127,128,131,132,133,134,141,142,143
    };
    // 0 transparent; 1 ARGB1280808E; 2 ARGB22717180, all from this exact PNG.
    private static final String PATTERN =
        "000000011111100111111011222211112222221112211221122112211122222211112222110111111001111110000000";
    private static final WeakHashMap<Bitmap, Entry> CACHE = new WeakHashMap<Bitmap, Entry>();

    public static boolean isKnownPlaceholder(Bitmap bitmap) {
        if (bitmap == null || bitmap.isRecycled()) return false;
        try {
            int generation = bitmap.getGenerationId();
            synchronized (CACHE) {
                Entry cached = CACHE.get(bitmap);
                if (cached != null && cached.generation == generation) return cached.matches;
            }
            int width = bitmap.getWidth(), height = bitmap.getHeight();
            boolean matches = width == height && width >= 96 && width <= 4096;
            // At most 96 bounded native pixel reads; stop on the first mismatch.
            for (int i = 0; matches && i < POINTS.length; i++)
                matches = matchesPixel(i, bitmap.getPixel(sampleX(i, width), sampleY(i, height)));
            synchronized (CACHE) {
                if (CACHE.size() >= 32) CACHE.clear();
                CACHE.put(bitmap, new Entry(generation, matches));
            }
            return matches;
        } catch (RuntimeException unreadable) {
            // Hardware/unsupported bitmaps remain real artwork until proven otherwise.
            return false;
        }
    }

    static int sampleCount() { return POINTS.length; }
    static int sampleX(int point, int width) { return (2 * (POINTS[point] % 12) + 1) * width / 24; }
    static int sampleY(int point, int height) { return (2 * (POINTS[point] / 12) + 1) * height / 24; }
    static boolean matchesSamples(int width, int height, int[] pixels) {
        if (width != height || width < 96 || width > 4096 || pixels == null || pixels.length != POINTS.length) return false;
        for (int i = 0; i < pixels.length; i++) if (!matchesPixel(i, pixels[i])) return false;
        return true;
    }
    private static boolean matchesPixel(int index, int actual) {
        int expected = PATTERN.charAt(index) == '0' ? 0 : PATTERN.charAt(index) == '1' ? 0x1280808E : 0x22717180;
        int alpha = actual >>> 24, expectedAlpha = expected >>> 24;
        if (expectedAlpha == 0) return alpha <= 1;
        if (Math.abs(alpha - expectedAlpha) > 1) return false;
        // Premultiplied comparisons tolerate only one byte of Android's low-alpha
        // decode/rescale rounding, not an arbitrary change of tint or background.
        for (int shift = 0; shift <= 16; shift += 8) {
            int color = (((actual >>> shift) & 255) * alpha + 127) / 255;
            int wanted = (((expected >>> shift) & 255) * expectedAlpha + 127) / 255;
            if (Math.abs(color - wanted) > 1) return false;
        }
        return true;
    }
    private static final class Entry {
        final int generation; final boolean matches;
        Entry(int generation, boolean matches) { this.generation = generation; this.matches = matches; }
    }
}
