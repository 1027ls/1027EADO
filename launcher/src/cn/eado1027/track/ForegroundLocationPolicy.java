package cn.eado1027.track;

/** Rate limit for a foreground-only network-location bootstrap, independent of GPS recording. */
final class ForegroundLocationPolicy {
    static final long REQUEST_TIMEOUT_MS = 15000L;
    static final long COOLDOWN_MS = 10L * 60L * 1000L;
    private boolean foreground, attemptedThisSession;
    private long lastAttemptElapsed = -1L;

    void start() {
        if (!foreground) { foreground = true; attemptedThisSession = false; }
    }
    void stop() { foreground = false; }

    boolean mayRequest(long elapsed, boolean permission, boolean freshFix, boolean providerEnabled, boolean pending) {
        return foreground && !attemptedThisSession && elapsed >= 0 && permission && !freshFix && providerEnabled && !pending
                && (lastAttemptElapsed < 0 || (elapsed >= lastAttemptElapsed && elapsed - lastAttemptElapsed >= COOLDOWN_MS));
    }

    void requested(long elapsed) { attemptedThisSession = true; lastAttemptElapsed = elapsed; }
}
