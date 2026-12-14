package cn.eado1027.track;

/** One resume per observed sleep or vehicle power-up. */
public final class DesktopWakePolicy {
    private static final long POWER_UP_WINDOW_MS = 8_000L;
    private long sleepingAt = -1L;
    private long powerUpAt = -1L;
    private long lastPowerUpAt = -1L;
    private boolean awaitingHome, homeRetryPending;

    /** Restore only a real observed sleep belonging to this boot and APK version. */
    public void restoreSleep(long savedElapsed, long nowElapsed, boolean enabledSession,
                             boolean sameBoot, boolean samePackage) {
        sleepingAt = enabledSession && sameBoot && samePackage && savedElapsed >= 0
                && savedElapsed <= nowElapsed ? savedElapsed : -1L;
    }
    public long sleepingAt() { return sleepingAt; }
    public boolean hasWakeSignal() { return sleepingAt >= 0 || powerUpAt >= 0; }

    public void screenOff(long elapsedMillis, boolean enabledSession) {
        powerUpAt = -1L;
        sleepingAt = enabledSession && elapsedMillis >= 0 ? elapsedMillis : -1L;
    }

    public boolean powerUp(long elapsedMillis, boolean enabledSession, boolean trustedSender) {
        if (!enabledSession || awaitingHome || elapsedMillis < 0
                || (!trustedSender && sleepingAt < 0)) return false;
        if (lastPowerUpAt >= 0 && elapsedMillis - lastPowerUpAt < POWER_UP_WINDOW_MS) return false;
        lastPowerUpAt = elapsedMillis;
        powerUpAt = elapsedMillis;
        return true;
    }

    /** A locked wake remains pending until a real unlock event. */
    public boolean takeWake(long elapsedMillis, boolean enabledSession, boolean unlocked) {
        if (!enabledSession || elapsedMillis < sleepingAt) { cancel(); return false; }
        if (powerUpAt >= 0 && (elapsedMillis < powerUpAt || elapsedMillis - powerUpAt >= POWER_UP_WINDOW_MS)) {
            powerUpAt = -1L;
        }
        if (!hasWakeSignal()) return false;
        if (!unlocked) return false;
        lastPowerUpAt = elapsedMillis;
        cancel();
        return true;
    }

    public void cancel() { sleepingAt = powerUpAt = -1L; }

    public void awaitHome() {
        awaitingHome = true;
        homeRetryPending = true;
    }

    public boolean awaitingHome() { return awaitingHome; }

    public boolean takeHomeConfirmation(boolean ready) {
        if (!awaitingHome || !ready) return false;
        cancelHomeRestore();
        return true;
    }

    public boolean takeHomeRetry(boolean readyToRestore) {
        boolean retry = homeRetryPending && readyToRestore;
        homeRetryPending = false;
        return retry;
    }

    public void cancelHomeRestore() { awaitingHome = homeRetryPending = false; }
}
