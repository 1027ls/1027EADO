package cn.eado1027.track;

/** Layout in physical pixels. The bitmap's Android density is unrelated to its field of view. */
final class JadeViewport {
    float width, height, left, top, panX, panY;

    void fit(int w, int h, int sourceW, int sourceH, boolean guidance, boolean quiet,
             float dx, float dy) {
        float sx = (float)w / sourceW, sy = (float)h / sourceH;
        // A maneuver must stay fully visible. Only browse and cruise frames may bleed.
        float scale = guidance ? Math.min(sx, sy) : Math.max(sx, sy);
        width = sourceW * scale;
        height = sourceH * scale;
        if (guidance) {
            width = Math.min(w, width);
            height = Math.min(h, height);
            left = (w - width) * .5f;
            top = (h - height) * .59f;
            panX = panY = 0;
            return;
        }
        width = Math.max(w, width);
        height = Math.max(h, height);
        left = (w - width) * .5f;
        // Amap places the moving vehicle below center. Keep that anchor in portrait feeds.
        top = (h - height) * (quiet ? .5f : .64f);
        panX = clamp(dx, w - width - left, -left);
        panY = clamp(dy, h - height - top, -top);
    }

    private static float clamp(float n, float low, float high) {
        return Math.max(low, Math.min(n, high));
    }
}
