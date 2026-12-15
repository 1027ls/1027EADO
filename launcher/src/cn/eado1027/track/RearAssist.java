package cn.eado1027.track;

/**
 * Session-local, monotonic-time monitor. The reverse trial is diagnostic only.
 * Log messages cannot authorise vehicle writes and must never be used as a control channel.
 */
final class RearAssist {
    static final String DRIVE_PREF = "rear-alert-driving";
    static final String QUEUE_PREF = "rear-alert-queue";
    static final long SETTLE_MS = 450L;
    private static final long FRESH_MS = 2000L;

    enum Trial {
        NONE("等待挂入 R 挡"), PENDING("确认 R 挡中"), SHORT("短暂过挡"),
        INCOMPLETE("信号不足"), ALREADY_ON("双闪已开"), OVERRIDE("双闪状态已变"),
        WOULD_ENABLE("满足模拟开启条件");

        final String label;
        Trial(String label) { this.label = label; }
    }

    private final RearProximity proximity = new RearProximity();
    private String gear;
    private Boolean hazards, power;
    private long gearAt, hazardsAt, reverseAt, gearSince;
    private Trial trial;
    private String missing;

    RearAssist() { reset(); }

    synchronized void reset() {
        gear = null;
        hazards = power = null;
        gearAt = hazardsAt = reverseAt = gearSince = -1L;
        trial = Trial.NONE;
        missing = "";
        proximity.reset();
    }

    private static boolean fresh(long now, long at) {
        return at >= 0 && now >= at && now - at <= FRESH_MS;
    }

    /** True schedules a single confirmation, never a repeated timer on gear heartbeats. */
    synchronized boolean observe(long now, CarState.Update update) {
        if (update == null) return false;
        CarState.Snapshot s = update.after;
        if (update.powerReport) {
            if (!Boolean.TRUE.equals(s.engineOn) || Boolean.FALSE.equals(power)) reset();
            power = s.engineOn;
        }
        if (Boolean.FALSE.equals(power)) return false;

        if (update.hazardReport) {
            // The feed reports switch changes. A change in R may be a manual override.
            if ("R".equals(gear)) trial = Trial.OVERRIDE;
            hazards = s.hazardOn;
            hazardsAt = now;
        }
        if (!update.stockGearReport) return false;
        String previous = gear;
        boolean knownBefore = previous != null && fresh(now, gearAt);
        gear = s.gear;
        gearAt = now;
        if (!knownBefore || !previous.equals(gear)) {
            gearSince = now;
            proximity.reset();
        }
        if (!"R".equals(gear)) {
            if (trial == Trial.PENDING) {
                if (gear == null) incomplete("挡位失效");
                else trial = Trial.SHORT;
            }
            return false;
        }
        if ("R".equals(previous)) return false;
        reverseAt = now;
        if (hazards == null || !fresh(now, hazardsAt)) incomplete("缺少近期双闪信号");
        else if (hazards) trial = Trial.ALREADY_ON;
        else if (!knownBefore) incomplete("缺少换挡前的挡位");
        else if (!Boolean.TRUE.equals(power)) incomplete("未确认上电");
        else trial = Trial.PENDING;
        return trial == Trial.PENDING;
    }

    private void incomplete(String reason) {
        trial = Trial.INCOMPLETE;
        missing = reason;
    }

    /** One dry-run result per transition. No toggle or automatic off, including on exit from R. */
    synchronized boolean confirm(long now) {
        if (trial != Trial.PENDING || now - reverseAt < SETTLE_MS) return false;
        boolean valid = "R".equals(gear) && Boolean.TRUE.equals(power) && Boolean.FALSE.equals(hazards)
                && fresh(now, gearAt) && fresh(now, hazardsAt) && fresh(now, reverseAt);
        if (valid) trial = Trial.WOULD_ENABLE;
        else incomplete("信号已过期");
        return valid;
    }

    // The input must be one verified rear track, never an unclassified parking distance.
    synchronized RearProximity.Result onTarget(long now, RearProximity.Frame frame, boolean drive, boolean queue) {
        String current = fresh(now, gearAt) && Boolean.TRUE.equals(power)
                && frame != null && frame.sampledAtMs >= gearSince ? gear : null;
        return proximity.update(now, current, frame, drive, queue);
    }

    synchronized void clearTarget() { proximity.reset(); }

    synchronized boolean warningCurrent(long now) {
        return fresh(now, gearAt) && proximity.isActive(now);
    }

    synchronized Trial lastTrial() { return trial; }
    synchronized boolean inReverse() { return "R".equals(gear); }

    synchronized String observation(long now) {
        String g = gear == null ? "未知" : gear + " 挡" + age(now, gearAt);
        String h = hazards == null ? "未知" : (hazards ? "开" : "关") + age(now, hazardsAt);
        String result = trial == Trial.INCOMPLETE ? missing : trial.label;
        return "挡位  " + g + "    ·    双闪  " + h + "\n最近一次模拟    " + result;
    }

    private static String age(long now, long at) {
        if (fresh(now, at)) return "";
        return "（" + Math.max(0L, now - at) / 1000L + " 秒前）";
    }
}
