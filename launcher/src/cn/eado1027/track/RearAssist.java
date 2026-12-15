package cn.eado1027.track;

/** Monotonic, session-local observations. No vehicle writes. */
final class RearAssist {
    static final String DRIVE_PREF = "rear-alert-driving";
    static final String QUEUE_PREF = "rear-alert-queue";
    static final long SETTLE_MS = 450L;
    // Native gear and power heartbeats are approximately 6 s and 2 s respectively.
    private static final long GEAR_MS = 8500L, POWER_MS = 5000L;
    private static final long SHIFT_GAP_MS = 1200L, CONFIRM_WINDOW_MS = 2000L;

    enum Trial {
        NONE("等待挂入 R 挡"), PENDING("确认 R 挡中"), SHORT("短暂过挡"),
        INCOMPLETE("信号不足"), ALREADY_ON("双闪已开"), OVERRIDE("双闪状态已变"),
        CONFIRMED_OFF("确认双闪未开");

        final String label;
        Trial(String label) { this.label = label; }
    }

    private final RearProximity proximity = new RearProximity();
    private String gear, lastValidGear;
    private CarState.Power power;
    private Boolean hazards;
    private long gearAt, powerAt, reverseAt, gearSince, unavailableAt;
    private Trial trial;
    private String missing;

    RearAssist() { reset(); }

    synchronized void reset() {
        gear = lastValidGear = null;
        power = CarState.Power.UNKNOWN;
        hazards = null;
        gearAt = powerAt = reverseAt = gearSince = unavailableAt = -1L;
        trial = Trial.NONE;
        missing = "";
        proximity.reset();
    }

    private static boolean fresh(long now, long at, long limit) {
        return at >= 0 && now >= at && now - at <= limit;
    }

    private boolean powered(long now) {
        return power == CarState.Power.ON && fresh(now, powerAt, POWER_MS);
    }

    private boolean validGear(long now) {
        return gear != null && fresh(now, gearAt, GEAR_MS);
    }

    /** A switch change is evidence only within an uninterrupted power and gear session. */
    synchronized boolean observe(long now, CarState.Update update) {
        if (update == null) return false;
        CarState.Snapshot s = update.after;
        if (powerAt >= 0 && !fresh(now, powerAt, POWER_MS)) reset();
        if (update.powerReport) {
            if (power != s.power) reset();
            power = s.power;
            powerAt = now;
        }
        if (power == CarState.Power.OFF) return false;
        if (gearAt >= 0 && !fresh(now, gearAt, GEAR_MS)) {
            gear = lastValidGear = null;
            gearAt = unavailableAt = -1L;
            hazards = null;
            proximity.reset();
            if (trial == Trial.PENDING) incomplete("挡位已过期");
        }
        if (update.hazardReport) {
            if ("R".equals(gear)) trial = Trial.OVERRIDE;
            hazards = s.hazardOn;
        }
        if (!update.stockGearReport) return false;
        if (s.gear == null) {
            if (unavailableAt < 0) unavailableAt = now;
            gear = null;
            proximity.reset();
            if (trial == Trial.PENDING || trial == Trial.CONFIRMED_OFF) incomplete("挡位失效");
            return false;
        }

        // A brief UNAVAILABLE may separate D and R. It never counts as a gear,
        // and R -> UNAVAILABLE -> R does not count as a second shift.
        boolean continuing = s.gear.equals(lastValidGear);
        boolean knownBefore = lastValidGear != null
                && (unavailableAt < 0 || fresh(now, unavailableAt, SHIFT_GAP_MS));
        if (!s.gear.equals(gear)) {
            gearSince = now;
            proximity.reset();
        }
        gear = lastValidGear = s.gear;
        gearAt = now;
        unavailableAt = -1L;
        if (!"R".equals(gear)) {
            if (trial == Trial.PENDING) trial = Trial.SHORT;
            return false;
        }
        if (continuing) return false;
        reverseAt = now;
        if (!knownBefore) incomplete("缺少换挡前的挡位");
        else if (!powered(now)) incomplete("未确认上电");
        else if (hazards == null) incomplete("双闪状态未知");
        else if (hazards) trial = Trial.ALREADY_ON;
        else trial = Trial.PENDING;
        return trial == Trial.PENDING;
    }

    private void incomplete(String reason) {
        trial = Trial.INCOMPLETE;
        missing = reason;
    }

    private boolean offInReverse(long now) {
        return "R".equals(gear) && validGear(now) && powered(now)
                && Boolean.FALSE.equals(hazards) && fresh(now, reverseAt, CONFIRM_WINDOW_MS);
    }

    /** Diagnostic only. No actuation or additional announcement on confirmation. */
    synchronized boolean confirm(long now) {
        if (trial != Trial.PENDING || now - reverseAt < SETTLE_MS) return false;
        if (!offInReverse(now)) {
            incomplete("信号已过期");
            return false;
        }
        trial = Trial.CONFIRMED_OFF;
        return true;
    }

    // The input must be one verified rear track, never an unclassified parking distance.
    synchronized RearProximity.Result onTarget(long now, RearProximity.Frame frame, boolean drive, boolean queue) {
        String current = validGear(now) && powered(now)
                && frame != null && frame.sampledAtMs >= gearSince ? gear : null;
        return proximity.update(now, current, frame, drive, queue);
    }

    synchronized void clearTarget() { proximity.reset(); }

    synchronized boolean warningCurrent(long now) {
        return validGear(now) && powered(now) && proximity.isActive(now);
    }

    synchronized Trial lastTrial() { return trial; }
    synchronized boolean inReverse(long now) { return "R".equals(gear) && validGear(now); }

    synchronized String observation(long now) {
        boolean recentPower = fresh(now, powerAt, POWER_MS);
        String p = recentPower && power != CarState.Power.UNKNOWN ? power.name() : "未知";
        String g = validGear(now) ? gear + " 挡" : "未知";
        String h = !recentPower || hazards == null || !validGear(now) ? "未知" : (hazards ? "开" : "关");
        String result = trial == Trial.INCOMPLETE ? missing : trial.label;
        return "电源  " + p + "    ·    挡位  " + g + "    ·    双闪  " + h + "\n最近倒挡    " + result;
    }
}
