package cn.eado1027.track;

/** Pure monotonic-clock projection of a real player-provided anchor. No polling. */
public final class PlaybackTimeline {
    // A long playing session can legitimately publish only one anchor. After
    // twelve hours require a new observation rather than extrapolate forever.
    public static final long MAX_ANCHOR_AGE_MS = 12L * 60 * 60 * 1000;
    public static final long FUTURE_TOLERANCE_MS = 2000;
    private PlaybackTimeline() { }

    public static long positionAt(long positionMs, long durationMs, long updatedAtElapsedMs,
            float playbackSpeed, boolean known, long nowElapsedMs) {
        if (!known || positionMs < 0 || nowElapsedMs < 0 || Float.isNaN(playbackSpeed)
                || Float.isInfinite(playbackSpeed) || Math.abs(playbackSpeed) > 64) return -1;
        long elapsed = 0;
        if (updatedAtElapsedMs > 0) {
            if (updatedAtElapsedMs > nowElapsedMs
                    && updatedAtElapsedMs - nowElapsedMs > FUTURE_TOLERANCE_MS) return -1;
            elapsed = Math.max(0, nowElapsedMs - updatedAtElapsedMs);
            if (elapsed > MAX_ANCHOR_AGE_MS) return -1;
        } else if (playbackSpeed != 0) return -1;
        long anchor = durationMs >= 0 ? Math.min(positionMs, durationMs) : positionMs;
        double value = anchor + elapsed * (double) playbackSpeed;
        if (value <= 0) return 0;
        if (durationMs >= 0 && value >= durationMs) return durationMs;
        return value >= Long.MAX_VALUE ? Long.MAX_VALUE : (long) value;
    }

    /** Do not carry an old song's anchor across a metadata transition. A fresh
     * near-zero anchor also handles players emitting playback before metadata.
     */
    public static final class TrackGuard {
        private String track = "";
        private long lastAcceptedUpdate = -1, transitionFloor = -1;
        private boolean awaiting;
        public boolean accept(String nextTrack, long position, long updated, long now) {
            nextTrack = nextTrack == null ? "" : nextTrack;
            if (!track.equals(nextTrack)) {
                awaiting = !track.isEmpty();
                transitionFloor = lastAcceptedUpdate;
                track = nextTrack;
            }
            if (position < 0) return false;
            boolean recentReset = position <= 5000 && updated > 0
                    && (updated <= now || updated - now <= FUTURE_TOLERANCE_MS) && now - updated <= 2000;
            if (awaiting && updated <= transitionFloor && !recentReset) return false;
            awaiting = false;
            lastAcceptedUpdate = Math.max(lastAcceptedUpdate, updated);
            return true;
        }
        public void reset() { track = ""; lastAcceptedUpdate = transitionFloor = -1; awaiting = false; }
    }
}
