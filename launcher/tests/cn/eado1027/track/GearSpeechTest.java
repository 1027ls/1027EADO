package cn.eado1027.track;

import java.util.Locale;

/** Native cadence and delivery-order tests. No Android, audio or vehicle requests. */
public final class GearSpeechTest {
    private static final long WALL = 1700000000000L;
    private static final GearSpeech lane = new GearSpeech();
    private static final String HAL = "I/DefHal#2.4.0801( root:  441): R: Current_Gear:";

    private static RearAssist.Report line(String raw, long now, long age) {
        long sent = WALL + now - age;
        return RearAssist.Report.parse(String.format(Locale.US, "%d.%03d %s", sent / 1000, sent % 1000, raw),
                WALL + now);
    }
    private static String selector(int value, long stamp) {
        return "I/Ps-Ver@230625( system: 1389): onPropertyChange: CarValue{PropId=0x11400400, AreaId=0x0, Value="
                + value + ", Status=0, Timestamp=" + stamp + "}";
    }
    private static GearSpeech.Change raw(String text, long now, long age) {
        return lane.observe(now, line(text, now, age), false);
    }
    private static GearSpeech.Change shift(String gear, long now, long age) {
        return raw(HAL + gear, now, age);
    }
    private static void check(boolean ok, String name) {
        if (!ok) throw new AssertionError(name);
    }
    public static void main(String[] args) {
        check(shift("D", 1000, 2) == null && "D".equals(lane.current()), "silent initial sample");
        check(shift("UNAVAILABLE", 2000, 8) == null && lane.current() == null, "ignore gap");
        GearSpeech.Change r = shift("R", 3235, 202);
        check(r != null && r.delayMs == 0 && lane.take(r, 3235), "202 ms in transit must not wait another 450 ms");
        check(!lane.take(r, 3236) && shift("R", 3267, 234) == null, "one prompt for both readers");
        check(raw(selector(2, 1), 3270, 216) == null, "same property echo");
        GearSpeech.Change d = raw(selector(8, 2), 34325, 8);
        check(d != null && "D".equals(d.gear) && d.delayMs == 72, "OEM selector");
        check(shift("D", 34340, 30) == null && lane.take(d, 34397), "out of order echo");
        check(shift("R", 34500, 900) == null && "D".equals(lane.current()), "older gear cannot roll back");
        check(raw(selector(2, 1), 34600, 0) == null, "cached HAL timestamp");
        check(shift("D", 37567, 3242) == null, "stalled generic reader");
        check(shift("UNAVAILABLE", 40781, 0) == null, "gap before P");
        GearSpeech.Change p = shift("P", 48649, 6);
        check(p != null && p.delayMs == 74 && lane.take(p, 48723), "park in 80 ms");
        check(shift("P", 52246, 3603) == null, "no second P");
        check(shift("P", 54647, 3) == null, "no repeating heartbeat");
        check(raw(HAL.replace("root", "shell") + "R", 54700, 0) == null, "reject shell");
        check(raw(selector(2, 3).replace("Status=0", "Status=1"), 54800, 0) == null, "reject invalid");
        check(raw(selector(2, 4).replace("0x11400400", "0x11400401"), 54900, 0) == null, "wrong gear enum");
        GearSpeech.Change n = shift("N", 55000, 0);
        check(n.delayMs == 220L, "transient neutral");
        d = shift("D", 55110, 0);
        check(!lane.take(n, 55220) && lane.take(d, 55222), "no pass-through N");
        r = shift("R", 55500, 0);
        shift("UNAVAILABLE", 55545, 0);
        check(!lane.take(r, 55580), "outdated R not spoken");
        n = raw(selector(1, 5), 56000, 0);
        check(lane.take(n, 56220), "stable neutral");
        p = raw(selector(4, 6), 56300, 0);
        check(!lane.take(p, 58000), "blocked main thread cannot play stale gear");
        lane.reset();
        check(lane.current() == null && !lane.take(n, 59000), "session reset");
        RearAssist.Report legacy = RearAssist.Report.parse("I/DefHal#2.4.0801(441): R: Current_Gear:P", WALL);
        check(lane.observe(60000, legacy, true) == null && "P".equals(lane.current()), "legacy baseline");
        RearAssist.Report legacyD = RearAssist.Report.parse("I/DefHal#2.4.0801(441): R: Current_Gear:D", WALL);
        check(lane.observe(61000, legacyD, true) != null, "legacy D");
        System.out.println("GearSpeechTest passed: fast path, selector, stale, handover, legacy");
    }
}
