package cn.eado1027.track;

/** Time-based illustrative motion. A gear change ramps through zero, independent of redraw rate. */
final class JadeWheelMotion {
    private float degrees, rate;
    private float factor=1;
    void speed(int kmh) {
        // Illustrative speed curve, capped to keep wheel spokes legible on the head unit.
        factor=kmh<0 ? 1f : Math.min(1.24f,.42f+kmh*.016f);
    }
    private long last = -1;

    void step(long now, int flags) {
        long elapsed = last < 0 ? 0 : Math.min(70L, Math.max(0L, now - last));
        last = now;
        float goal = (flags & JadeSignal.MOVING) == 0 ? 0f
                : (flags & JadeSignal.REVERSE) != 0 ? -.126f : .214f;
        // Keep the short run-up even at the higher speed. Integrate the mean velocity
        // so changing the frame interval does not introduce a jump at start or stop.
        goal*=factor;
        float previous = rate;
        // Decelerate quickly when braking or reversing. Do not keep rolling
        // in the previous direction while the reverse lamps are lit.
        boolean braking=goal==0 || previous*goal<0 || Math.abs(goal)<Math.abs(previous);
        float step = (braking ? .0016f : .00044f) * elapsed;
        rate += Math.max(-step, Math.min(step, goal - rate));
        degrees = (degrees + (previous + rate) * .5f * elapsed) % 360f;
    }

    boolean needsFrame(int flags) { return rate != 0 || (flags & JadeSignal.MOVING) != 0; }
    float angle() { return degrees; }
    void pause() { last = -1; rate = 0; }
}
