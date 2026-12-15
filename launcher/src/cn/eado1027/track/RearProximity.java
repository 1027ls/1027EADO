package cn.eado1027.track;

/**
 * Offline replay only. All thresholds are test values, not calibrated vehicle limits.
 * The adapter must verify its source, target tracking, lane and fresh gear independently.
 * A parking sensor hit or a raw camera frame does not satisfy this contract.
 */
final class RearProximity {
    enum Source { REAR_RADAR, CALIBRATED_360, FUSED }
    enum Result { UNAVAILABLE, CLEAR, PENDING, WARN, ACTIVE }

    /** One rear target. Timestamp uses the same monotonic clock as update. Positive closing means approaching. */
    static final class Frame {
        final Source source;
        final long sampledAtMs, targetId;
        final double speedMps, distanceM, closingMps;
        final boolean valid, sameLane, vehicle;

        Frame(Source source, long sampledAtMs, long targetId, double speedMps, double distanceM,
              double closingMps, boolean valid, boolean sameLane, boolean vehicle) {
            this.source = source;
            this.sampledAtMs = sampledAtMs;
            this.targetId = targetId;
            this.speedMps = speedMps;
            this.distanceM = distanceM;
            this.closingMps = closingMps;
            this.valid = valid;
            this.sameLane = sameLane;
            this.vehicle = vehicle;
        }

        private boolean usable(long nowMs) {
            return valid && source != null && targetId >= 0 && sampledAtMs >= 0
                    && nowMs >= sampledAtMs && nowMs - sampledAtMs <= FRESH_MS
                    && speedMps >= 0 && speedMps <= 80 && distanceM > 0 && distanceM <= 300
                    && closingMps >= -80 && closingMps <= 80;
        }
    }

    static final long FRESH_MS = 400L;
    private static final long CONFIRM_MS = 300L;
    private static final long STOPPED_CONFIRM_MS = 1200L;
    private static final long RELEASE_MS = 400L;
    private static final int MIN_FRAMES = 3;
    private static final double QUEUE_LIMIT_MPS = 2.5;

    private Frame last;
    private long firstNearMs;
    private long outsideSinceMs = -1L;
    private boolean stoppedCandidate;
    private int nearFrames;
    private Result state = Result.UNAVAILABLE;

    /** Only WARN is a new alert. ACTIVE holds an already reported episode. */
    synchronized Result update(long nowMs, String gear, Frame frame, boolean drivingEnabled, boolean queueEnabled) {
        if (frame == null || !frame.usable(nowMs) || (last != null && nowMs < last.sampledAtMs)
                || !("D".equals(gear) || ("N".equals(gear) && frame.speedMps == 0))) {
            reset();
            return Result.UNAVAILABLE;
        }
        boolean queue = frame.speedMps < QUEUE_LIMIT_MPS;
        if (!(queue ? queueEnabled : drivingEnabled)) {
            reset();
            return Result.UNAVAILABLE;
        }
        if (last != null) {
            // Polling the same sample must not advance the debounce timer or repeat WARN.
            if (frame.sampledAtMs <= last.sampledAtMs) return state;
            if (frame.sampledAtMs - last.sampledAtMs > FRESH_MS
                    || last.source != frame.source || last.targetId != frame.targetId
                    || (state == Result.PENDING && queue != (last.speedMps < QUEUE_LIMIT_MPS))) {
                reset();
            }
        }
        last = frame;
        if (!frame.sameLane || !frame.vehicle) return clear();

        // Driving: short following time even at matched speeds, or a rapidly closing gap.
        // Queue: an approach or a prolonged, exceptionally small gap at rest.
        double rearSpeed = frame.speedMps + frame.closingMps;
        double limitM = queue ? 1.5 : Math.max(0.8 * rearSpeed, 2.0 * frame.closingMps);
        if (state == Result.ACTIVE) {
            // Require sustained separation so one range spike cannot rearm the same episode.
            if (frame.distanceM <= 1.3 * limitM && frame.closingMps >= -0.5) {
                outsideSinceMs = -1L;
            } else if (outsideSinceMs < 0) {
                outsideSinceMs = frame.sampledAtMs;
            } else if (frame.sampledAtMs - outsideSinceMs >= RELEASE_MS) {
                return clear();
            }
            return Result.ACTIVE;
        }
        boolean stopped = queue && frame.speedMps == 0 && frame.distanceM <= 0.8
                && Math.abs(frame.closingMps) <= 0.1;
        if (!stopped && (frame.distanceM > limitM || frame.closingMps < (queue ? 0.3 : -0.1))) {
            return clear();
        }
        if (nearFrames == 0 || stoppedCandidate != stopped) {
            stoppedCandidate = stopped;
            firstNearMs = frame.sampledAtMs;
            nearFrames = 0;
        }
        nearFrames++;
        long confirmMs = stopped ? STOPPED_CONFIRM_MS : CONFIRM_MS;
        if (nearFrames >= MIN_FRAMES && frame.sampledAtMs - firstNearMs >= confirmMs) {
            state = Result.ACTIVE;
            return Result.WARN;
        }
        state = Result.PENDING;
        return state;
    }

    /** A delayed announcement must check this on the same monotonic clock before speaking. */
    synchronized boolean isActive(long nowMs) {
        return state == Result.ACTIVE && last != null && nowMs >= last.sampledAtMs
                && nowMs - last.sampledAtMs <= FRESH_MS;
    }

    private Result clear() {
        nearFrames = 0;
        outsideSinceMs = -1L;
        state = Result.CLEAR;
        return state;
    }

    synchronized void reset() {
        last = null;
        nearFrames = 0;
        outsideSinceMs = -1L;
        state = Result.UNAVAILABLE;
    }
}
