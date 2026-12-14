package cn.eado1027.track;

/** Power-source boundaries, session authorization and idempotent event sequences. */
public final class IgnitionPolicyTest {
    private static int checks;
    public static void main(String[] args) {
        for (int gates = 0; gates < 8; gates++) {
            boolean enabled = (gates & 1) != 0, desktop = (gates & 2) != 0, gps = (gates & 4) != 0;
            IgnitionPolicy p = new IgnitionPolicy();
            equal(gates == 7 ? IgnitionPolicy.Action.WAKE : IgnitionPolicy.Action.NONE,
                    p.onSignal(IgnitionPolicy.FYT_ACC_ON, enabled, desktop, gps, 1000),
                    "power-up requires enabled recorder, active desktop and location permission");
            if (gates != 7) equal(IgnitionPolicy.Action.WAKE,
                    p.onSignal(IgnitionPolicy.BOOT_COMPLETED, true, true, true, 1500),
                    "an unauthorized event cannot consume a future authorized wake");
        }
        IgnitionPolicy p = new IgnitionPolicy();
        equal(IgnitionPolicy.Action.WAKE, signal(p, IgnitionPolicy.BOOT_COMPLETED, 0), "boot starts authorized GPS warmup");
        equal(IgnitionPolicy.Action.NONE, signal(p, IgnitionPolicy.FYT_ACC_ON, 100), "duplicate OEM boot event is harmless");
        equal(IgnitionPolicy.Action.NONE, signal(p, IgnitionPolicy.BOOT_COMPLETED, 1999), "repeated broadcast does not reschedule warmup");
        equal(IgnitionPolicy.Action.WAKE, signal(p, IgnitionPolicy.FYT_ACC_ON, 5000), "a later real wake can prioritize GPS again");
        for (String action : new String[]{"android.intent.action.SCREEN_OFF", "android.intent.action.SCREEN_ON",
                "android.intent.action.USER_PRESENT", "android.intent.action.REBOOT", "com.fyt.boot.ACCOFF",
                "car_mode", "DayOrNightModeChangeEvent", "activity_pause", "open_music", "", null}) {
            equal(IgnitionPolicy.Action.NONE, signal(p, action, 9000),
                    "screen/sleep/app/light/guessed ACC-OFF cannot become shutdown: " + action);
        }
        equal(IgnitionPolicy.Action.ARCHIVE,
                p.onSignal(IgnitionPolicy.SHUTDOWN, false, false, false, 9000),
                "shutdown still saves an already-open journal after permission/session changed");
        equal(IgnitionPolicy.Action.NONE, signal(p, IgnitionPolicy.SHUTDOWN, 9010), "shutdown archives at most once");
        equal(IgnitionPolicy.Action.NONE, signal(p, IgnitionPolicy.FYT_ACC_ON, 12000), "never reopen GPS while shutting down");

        IgnitionPolicy afterRestart = new IgnitionPolicy();
        equal(IgnitionPolicy.Action.WAKE, signal(afterRestart, IgnitionPolicy.BOOT_COMPLETED, 100), "new service may recover on next boot");
        equal(IgnitionPolicy.Action.NONE, signal(afterRestart, IgnitionPolicy.FYT_ACC_ON, -1), "negative clock is not a wake");
        equal(IgnitionPolicy.Action.WAKE, signal(afterRestart, IgnitionPolicy.FYT_ACC_ON, 3000), "invalid time did not poison later wake");
        equal(IgnitionPolicy.Action.NONE, signal(afterRestart, IgnitionPolicy.FYT_ACC_ON, 1000), "backward clock cannot reopen a session");
        equal(IgnitionPolicy.Action.WAKE, signal(afterRestart, IgnitionPolicy.FYT_ACC_ON, 6000), "monotonic later wake remains usable");
        System.out.println("IgnitionPolicyTest passed: " + checks + " checks");
    }
    private static IgnitionPolicy.Action signal(IgnitionPolicy p, String action, long now) {
        return p.onSignal(action, true, true, true, now);
    }
    private static void equal(Object expected, Object actual, String label) {
        checks++; if (!expected.equals(actual)) throw new AssertionError(label + ": " + actual);
    }
}
