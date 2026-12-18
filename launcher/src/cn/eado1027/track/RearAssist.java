package cn.eado1027.track;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Monotonic, session-local observations. No vehicle writes. */
final class RearAssist {
    static final String DRIVE_PREF = "rear-alert-driving";
    static final String QUEUE_PREF = "rear-alert-queue";
    static final long SETTLE_MS = 450L;
    static final int BODY_LIGHT_STATUS = 0x2940341b;

    // An on-change value may predate the gear change. Only a new synchronous read
    // of area zero can supply the initial state, never an int getter's default 0.
    static Boolean switchValue(int id, int area, int status, Object value, long stampNs, long nowNs) {
        if (id != BODY_LIGHT_STATUS || area != 0 || status != 0 || stampNs <= 0 || stampNs > nowNs
                || !(value instanceof Integer)) return null;
        int v = (Integer) value;
        if (v != 0 && v != 1) return null;
        return v == 1;
    }
    // Native gear and power heartbeats are approximately 6 s and 2 s respectively.
    private static final long GEAR_MS = 8500L, POWER_MS = 5000L;
    private static final long SHIFT_GAP_MS = 1200L, CONFIRM_WINDOW_MS = 2000L;

    /** Keep the existing brief parser for display. Control also needs logd metadata. */
    static final class Report {
        private static final Pattern SYSTEM_UID = Pattern.compile(
                "root|system|vehicle_network|0|1000|1054|29[0-9]{2}|5[0-9]{3}");
        private static final Pattern HEADER = Pattern.compile(
                "^\\s*(?:(?:([0-9]{9,11})\\.([0-9]{3})|[0-9-]+ [0-9:.]+) +)?"
                + "([VDIWEF]/[^()\\r\\n]{1,100}\\() *(?:([a-zA-Z0-9_]+): *)?([1-9][0-9]{0,7})\\): ");
        private static final String HAL = "^[VDIWEF]/DefHal(?:#2\\.4\\.0801)? *\\([0-9]+\\): *(?:R: *)?";
        private static final String LIGHT = "(?:" + HAL + "|^I/VehPropStore#2\\.4\\.0801\\([0-9]+\\): *R: *)";
        private static final Pattern NATIVE = Pattern.compile(
                HAL
                + "(?:Current_Gear *: *(?:[PRND]|UNAVAILABLE)"
                + "|Current_PowerStatus *[:=] *(?:ON|OFF|ACC|\\[(?:ON|OFF|ACC)\\])) *$"
                + "|" + LIGHT + "[Pp]rop: *0[xX]2940341[bB] *, *Value new: *0x0*([01])\\(\\1\\) *,"
                + " *old: *0x[0-9a-fA-F]+\\([0-9]+\\) *, *are[ad]Id: *0x0\\(0\\) *$");
        private static final Pattern SIGNAL = Pattern.compile(HAL + "Current_(?:Gear|PowerStatus)\\b|"
                + LIGHT + "[Pp]rop: *0[xX]2940341[bB] *,.*are[ad]Id: *0x0\\(0\\)");
        final String brief;
        final long age;

        private Report(String brief, long age) { this.brief = brief; this.age = age; }

        static Report parse(String line, long wallMs) {
            Matcher match = HEADER.matcher(line);
            if (!match.find()) return new Report(line, -1L);
            String brief = match.group(3) + match.group(5) + "): " + line.substring(match.end());
            String uid = match.group(4);
            // Android root, system, vehicle network and vendor-reserved service owners.
            // Ordinary application and shell messages cannot authorize a request.
            if (match.group(1) == null || uid == null || !SYSTEM_UID.matcher(uid).matches())
                return new Report(brief, -1L);
            long sentAt = Long.parseLong(match.group(1)) * 1000 + Long.parseLong(match.group(2));
            return new Report(brief, wallMs - sentAt);
        }

        private boolean verified() {
            return age >= 0 && age <= SETTLE_MS && NATIVE.matcher(brief).matches();
        }

        boolean nativeSignal() { return SIGNAL.matcher(brief).find(); }
    }

    /** Identity is deliberately never reused, even across reader restarts. */
    static final class Shift {
        private final long observedAt;
        final boolean readSwitch;
        private boolean verifiedOff;
        private Shift(long observedAt, boolean readSwitch) {
            this.observedAt = observedAt;
            this.readSwitch = readSwitch;
        }
    }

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
    private Shift shift;
    private boolean nativePower, nativeGear, nativeSwitch;
    private long latestSignalAt;

    RearAssist() { reset(); }

    synchronized void reset() {
        gear = lastValidGear = null;
        power = CarState.Power.UNKNOWN;
        hazards = null;
        nativePower = nativeGear = nativeSwitch = false;
        shift = null;
        latestSignalAt = -1L;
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
    synchronized boolean observe(long now, CarState.Update update, Report source) {
        return observe(now, update, source, false);
    }

    synchronized boolean observe(long now, CarState.Update update, Report source, boolean canReadSwitch) {
        if (update == null) return false;
        CarState.Snapshot s = update.after;
        if (powerAt >= 0 && !fresh(now, powerAt, POWER_MS)) reset();
        if (!update.stockGearReport && !update.hazardReport && !update.powerReport) {
            if (source.nativeSignal()) {
                nativePower = nativeSwitch = nativeGear = false;
                incomplete("原厂信号格式异常");
            }
            return false;
        }
        boolean trusted = source.verified();
        long measuredAt = now - source.age;
        // A delayed R record must not undo a newer shift out of reverse.
        if (trusted && measuredAt + 2L < latestSignalAt) {
            nativePower = nativeSwitch = nativeGear = false;
            incomplete("原厂信号顺序异常");
            return false;
        }
        if (update.powerReport) {
            if (power != s.power) reset();
            power = s.power;
            powerAt = now;
            nativePower = trusted;
            if (!nativePower && shift != null) incomplete("电源来源未确认");
        }
        if (power == CarState.Power.OFF) return false;
        if (trusted) latestSignalAt = Math.max(latestSignalAt, measuredAt);
        if (gearAt >= 0 && !fresh(now, gearAt, GEAR_MS)) {
            gear = lastValidGear = null;
            gearAt = unavailableAt = -1L;
            hazards = null;
            nativeGear = nativeSwitch = false;
            shift = null;
            proximity.reset();
            if (trial == Trial.PENDING) incomplete("挡位已过期");
        }
        if (update.hazardReport) {
            if ("R".equals(gear)) trial = Trial.OVERRIDE;
            shift = null;
            hazards = s.hazardOn;
            nativeSwitch = trusted;
        }
        if (!update.stockGearReport) return false;
        boolean previousNative = nativeGear;
        nativeGear = trusted;
        if (!nativeGear && shift != null) incomplete("挡位来源未确认");
        if (s.gear == null) {
            nativeGear &= previousNative;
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
            shift = null;
            if (trial == Trial.PENDING) trial = Trial.SHORT;
            return false;
        }
        if (continuing) return false;
        reverseAt = now;
        if (!knownBefore) incomplete("缺少换挡前的挡位");
        else if (!powered(now)) incomplete("未确认上电");
        else if (hazards == null && !canReadSwitch) incomplete("双闪状态未知");
        else if (Boolean.TRUE.equals(hazards)) trial = Trial.ALREADY_ON;
        else if (!nativePower) incomplete("电源来源未确认或已过期");
        else if (hazards != null && !nativeSwitch) incomplete("双闪来源未确认或已过期");
        else if (!nativeGear || !previousNative) incomplete("挡位来源未确认或已过期");
        else {
            trial = Trial.PENDING;
            shift = new Shift(now - source.age, canReadSwitch);
        }
        return trial == Trial.PENDING;
    }

    private void incomplete(String reason) {
        shift = null;
        trial = Trial.INCOMPLETE;
        missing = reason;
    }

    private boolean currentReverse(long now, Shift entry) {
        return "R".equals(gear) && validGear(now) && powered(now)
                && nativePower && nativeGear && fresh(now, reverseAt, CONFIRM_WINDOW_MS)
                && fresh(now, entry.observedAt, CONFIRM_WINDOW_MS);
    }

    synchronized Shift pending() { return trial == Trial.PENDING ? shift : null; }

    synchronized boolean confirm(long now, Shift entry) {
        return confirm(now, entry, null);
    }

    synchronized boolean confirm(long now, Shift entry, Boolean liveSwitch) {
        if (entry == null || entry != shift || trial != Trial.PENDING || now - reverseAt < SETTLE_MS) return false;
        if (!currentReverse(now, entry)) {
            incomplete("信号已过期");
            return false;
        }
        if (entry.readSwitch && Boolean.TRUE.equals(liveSwitch)) {
            trial = Trial.ALREADY_ON;
            shift = null;
            return false;
        }
        // Bind the queried state only to this shift. Any manual switch event clears shift.
        entry.verifiedOff = entry.readSwitch ? Boolean.FALSE.equals(liveSwitch)
                : nativeSwitch && Boolean.FALSE.equals(hazards);
        if (!entry.verifiedOff) {
            incomplete("未读到双闪开关状态");
            return false;
        }
        trial = Trial.CONFIRMED_OFF;
        return true;
    }

    /** Recheck just before dispatch. A later shift cannot revalidate a pending request. */
    synchronized boolean valid(long now, Shift entry) {
        return entry != null && entry == shift && trial == Trial.CONFIRMED_OFF
                && entry.verifiedOff && currentReverse(now, entry);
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
    synchronized boolean switchUnknown() { return hazards == null; }
    synchronized String result() { return trial == Trial.INCOMPLETE ? missing : trial.label; }
    synchronized boolean inReverse(long now) { return "R".equals(gear) && validGear(now); }

    synchronized String observation(long now) {
        boolean recentPower = fresh(now, powerAt, POWER_MS);
        String p = recentPower && power != CarState.Power.UNKNOWN ? power.name() : "未知";
        String g = validGear(now) ? gear + " 挡" : "未知";
        String h = !recentPower || hazards == null || !validGear(now) ? "未知" : (hazards ? "开" : "关");
        if (shift != null && shift.verifiedOff && valid(now, shift)) h = "关";
        return "电源  " + p + "    ·    挡位  " + g + "    ·    双闪  " + h + "\n最近倒挡    " + result();
    }
}
