package cn.eado1027.track;

/** Time-based illustrative motion. A gear change ramps through zero, independent of redraw rate. */
final class JadeWheelMotion {
    private float degrees, rate;
    private long last = -1;

    void step(long now, int flags) {
        long elapsed = last < 0 ? 0 : Math.min(70L, Math.max(0L, now - last));
        last = now;
        float goal = (flags & JadeSignal.MOVING) == 0 ? 0f
                : (flags & JadeSignal.REVERSE) != 0 ? -.072f : .122f;
        float step = .00021f * elapsed;
        rate += Math.max(-step, Math.min(step, goal - rate));
        degrees = (degrees + rate * elapsed) % 360f;
    }

    boolean needsFrame(int flags) { return rate != 0 || (flags & JadeSignal.MOVING) != 0; }
    float angle() { return degrees; }
    void pause() { last = -1; rate = 0; }
}
