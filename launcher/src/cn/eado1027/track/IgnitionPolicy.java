package cn.eado1027.track;

/** Exact observed power lifecycle signals, deliberately not a vehicle-ignition inference. */
public final class IgnitionPolicy {
    public static final String BOOT_COMPLETED = "android.intent.action.BOOT_COMPLETED";
    public static final String FYT_ACC_ON = "com.fyt.boot.ACCON";
    public static final String SHUTDOWN = "android.intent.action.ACTION_SHUTDOWN";
    public enum Action { NONE, WAKE, ARCHIVE }
    private long lastWake = -1;
    private boolean shuttingDown;

    public static boolean mayResume(boolean enabled, boolean desktopActive, boolean locationGranted) {
        return enabled && desktopActive && locationGranted;
    }

    public Action onSignal(String action, boolean enabled, boolean desktopActive,
            boolean locationGranted, long elapsedMs) {
        if (SHUTDOWN.equals(action)) {
            if (shuttingDown) return Action.NONE;
            shuttingDown = true;
            return Action.ARCHIVE;
        }
        if (shuttingDown || (!BOOT_COMPLETED.equals(action) && !FYT_ACC_ON.equals(action))
                || !mayResume(enabled, desktopActive, locationGranted) || elapsedMs < 0) return Action.NONE;
        if (lastWake >= 0 && (elapsedMs < lastWake || elapsedMs - lastWake < 2000)) return Action.NONE;
        lastWake = elapsedMs;
        return Action.WAKE;
    }
}
