package cn.eado1027.track;

/** Layout in physical pixels. The bitmap's Android density is unrelated to its field of view. */
final class JadeViewport {
    float width, height, left, top, panX, panY;

    void fit(int w, int h, int sourceW, int sourceH, boolean guidance, float dx, float dy) {
        float sx = (float)w / sourceW, sy = (float)h / sourceH;
        float fit = Math.min(sx,sy);
        // Never crop a maneuver. When browsing allow a small bleed, but not a center-crop of a panorama.
        float scale = guidance ? fit : Math.min(Math.max(sx,sy),fit*1.055f);
        width = sourceW * scale;
        height = sourceH * scale;
        float freeX = Math.max(0,w-width), freeY = Math.max(0,h-height);
        // Put the tool column in spare space on the right and reserve more room for the turn than the ETA.
        left = Math.max(0,(freeX-Math.min(w,h)*.17f)*.5f) + Math.min(0,w-width)*.5f;
        top = freeY*(guidance ? .59f : .5f) + Math.min(0,h-height)*.5f;
        panX = guidance ? 0 : clamp(dx,(width-w)*.5f);
        panY = guidance ? 0 : clamp(dy,(height-h)*.5f);
    }
    private static float clamp(float n,float limit) {
        if (limit <= 0) return 0;
        return Math.max(-limit,Math.min(n,limit));
    }
}
