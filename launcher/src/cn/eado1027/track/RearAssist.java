package cn.eado1027.track;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Monotonic, session-local observations. No vehicle writes. */
final class RearAssist {
    static final String DRIVE_PREF = "rear-alert-driving";
    static final String QUEUE_PREF = "rear-alert-queue";
    private static final long GEAR_MS = 8500L, POWER_MS = 5000L;

    /** Keep the existing brief parser for display. Control also needs logd metadata. */
    static final class Report {
        private static final Pattern SYSTEM_UID = Pattern.compile(
                "root|system|vehicle_network|0|1000|1054|29[0-9]{2}|5[0-9]{3}");
        private static final Pattern HEADER = Pattern.compile(
                "^\\s*(?:(?:([0-9]{9,11})\\.([0-9]{3})|[0-9-]+ [0-9:.]+) +)?"
                + "([VDIWEF]/[^()\\r\\n]{1,100}\\() *(?:([a-zA-Z0-9_]+): *)?([1-9][0-9]{0,7})\\): ");
        private static final String HAL = "^I/DefHal#2\\.4\\.0801 *\\([0-9]+\\): *R: *";
        private static final Pattern GEAR = Pattern.compile(HAL + "Current_Gear *: *([PRND]|UNAVAILABLE) *$");
        private static final Pattern POWER = Pattern.compile(HAL + "Current_PowerStatus *: *(ON|OFF|ACC) *$");
        private static final Pattern LIGHT = Pattern.compile(
                "(?:" + HAL + "|^I/VehPropStore#2\\.4\\.0801\\([0-9]+\\): *R: *)"
                + "[Pp]rop: *0[xX]2940341[bB] *, *Value new: *0x0*([01])\\(\\1\\) *,"
                + " *old: *0x([0-9a-fA-F]+)\\(([0-9]+)\\) *, *are[ad]Id: *0x0\\(0\\) *$");
        final String brief;
        final long age, stamp;

        private Report(String brief, long age, long stamp) { this.brief = brief; this.age = age; this.stamp = stamp; }

        String stockGear() {
            Matcher match = GEAR.matcher(brief);
            return match.matches() ? match.group(1) : null;
        }

        static Report parse(String line, long wallMs) {
            Matcher match = HEADER.matcher(line);
            if (!match.find()) return new Report(line, -1L, -1L);
            String brief = match.group(3) + match.group(5) + "): " + line.substring(match.end());
            String uid = match.group(4);
            // Android root, system, vehicle network and vendor-reserved service owners.
            // Ordinary application and shell messages cannot authorize a request.
            if (match.group(1) == null || uid == null || !SYSTEM_UID.matcher(uid).matches())
                return new Report(brief, -1L, -1L);
            long sentAt = Long.parseLong(match.group(1)) * 1000 + Long.parseLong(match.group(2));
            return new Report(brief, wallMs - sentAt, sentAt);
        }

    }

    static final class Shift {
        private final long observedAt;
        private Shift(long observedAt) { this.observedAt = observedAt; }
    }

    /** Only this small reader handles requests. The display and speech path cannot trigger them. */
    static final class Trigger {
        private static final long MAX_INPUT_AGE_MS = 1000L, MAX_WRITE_AGE_MS = 2000L;
        private Shift pending;
        private boolean latched, manuallyOn, poweredDown;
        private long lastStamp = -1L;
        private String result = "等待 R 挡";

        synchronized void disconnected() {
            pending = null;
            lastStamp = -1L;
            // A reconnect in the same R must not schedule another flash.
        }

        synchronized Shift accept(long now, Report report) {
            if (report.stamp < 0 || report.age < 0 || report.stamp < lastStamp) return null;
            Matcher gear = Report.GEAR.matcher(report.brief);
            if (gear.matches()) {
                lastStamp = report.stamp;
                String value = gear.group(1);
                if ("UNAVAILABLE".equals(value)) return null;
                if (!"R".equals(value)) {
                    // P/N/D only rearm, they are never prerequisites for the first R.
                    if (report.age <= MAX_INPUT_AGE_MS) latched = false;
                    return null;
                }
                if (latched) return null;
                latched = true;
                pending = null;
                if (report.age > MAX_INPUT_AGE_MS || now < report.age) result = "倒挡信号延迟，已跳过";
                else if (poweredDown) result = "车辆未上电";
                else if (manuallyOn) result = "双闪已开";
                else {
                    result = "已识别 R 挡";
                    pending = new Shift(now - report.age);
                }
                return pending;
            }
            Matcher lamp = Report.LIGHT.matcher(report.brief);
            if (lamp.matches()) {
                lastStamp = report.stamp;
                boolean on = lamp.group(1).equals("1");
                // A 0 -> 0 heartbeat is not a manual switch operation. Only
                // ignore a fully consistent global OFF sample; never an edge.
                if (!manuallyOn && !on && lamp.group(2).matches("0+") && lamp.group(3).equals("0")) return null;
                manuallyOn = on;
                if (pending != null && valid(now, pending)) result = "双闪状态已变";
                pending = null;
                return null;
            }
            Matcher power = Report.POWER.matcher(report.brief);
            if (power.matches()) {
                lastStamp = report.stamp;
                poweredDown = !"ON".equals(power.group(1));
                if (poweredDown) {
                    pending = null;
                    latched = false;
                }
            }
            return null;
        }

        synchronized boolean valid(long now, Shift shift) {
            return shift != null && shift == pending && fresh(now, shift.observedAt, MAX_WRITE_AGE_MS);
        }

        synchronized String result() { return result; }
    }

    private final RearProximity proximity = new RearProximity();
    private String gear;
    private CarState.Power power;
    private Boolean hazards;
    private long gearAt, powerAt, gearSince;

    RearAssist() { reset(); }

    synchronized void reset() {
        gear = null;
        power = CarState.Power.UNKNOWN;
        hazards = null;
        gearAt = powerAt = gearSince = -1L;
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

    // Passive state for the camera, radar and status panel. Never infers an unknown switch is off.
    synchronized void observe(long now, CarState.Update update) {
        if (update == null) return;
        CarState.Snapshot s = update.after;
        if (powerAt >= 0 && !fresh(now, powerAt, POWER_MS)) reset();
        if (update.powerReport) {
            if (power != s.power) reset();
            power = s.power;
            powerAt = now;
        }
        if (power == CarState.Power.OFF) return;
        if (gearAt >= 0 && !fresh(now, gearAt, GEAR_MS)) {
            gear = null;
            gearAt = -1L;
            hazards = null;
            proximity.reset();
        }
        if (update.hazardReport) hazards = s.hazardOn;
        if (!update.stockGearReport) return;
        if (s.gear == null || !s.gear.equals(gear)) {
            gearSince = now;
            proximity.reset();
        }
        gear = s.gear;
        gearAt = now;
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

    synchronized boolean inReverse(long now) { return "R".equals(gear) && validGear(now); }

    synchronized String observation(long now) {
        boolean recentPower = fresh(now, powerAt, POWER_MS);
        String p = recentPower && power != CarState.Power.UNKNOWN ? power.name() : "未知";
        String g = validGear(now) ? gear + " 挡" : "未知";
        String h = !recentPower || hazards == null || !validGear(now) ? "未知" : (hazards ? "开" : "关");
        return "电源  " + p + "    ·    挡位  " + g + "    ·    双闪  " + h;
    }
}
