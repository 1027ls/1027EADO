package cn.eado1027.track;

import java.util.Arrays;

public final class RadarSignalsTest {
    private final RadarSignals radar = new RadarSignals();
    private final CarState car = new CarState();
    private static final String SECTOR = "21410fd1";
    private static final String PARKING = "21703406";
    private static final String SPEED = "11600207";
    private static final String GEAR = "11400400";

    public static void main(String[] args) {
        new RadarSignalsTest().staleAndDuplicate();
        new RadarSignalsTest().confirmAndRelease();
        new RadarSignalsTest().onlyInDrive();
        new RadarSignalsTest().speedModes();
        new RadarSignalsTest().independentChannels();
        new RadarSignalsTest().freshness();
        new RadarSignalsTest().malformed();
        new RadarSignalsTest().silenceBetweenEpisodes();
        new RadarSignalsTest().holdConnectionOnly();
        new RadarSignalsTest().lateShiftTail();
        new RadarSignalsTest().staleExit();
        driveLogOnly();
        System.out.println("RadarSignalsTest: 12 D-only replay groups passed");
    }

    private static long ns(long ms) { return (ms + 100000) * 1000000; }
    private static String property(String id, String value, long ms) {
        return "I/Ps-Ver@230625(1389): onPropertyChange: CarValue{PropId=0x" + id
                + ", AreaId=0x0, Value=" + value + ", Status=0, Timestamp=" + ns(ms) + "}";
    }
    private void hal(long t, String tag, String v) {
        CarState.Update u = car.apply("I/DefHal#2.4.0801(521): R: Current_" + tag + ":" + v);
        check(u != null, "stock line");
        radar.state(t, 0, u);
    }
    private boolean line(long t, String id, String val) {
        String log = property(id, val, t);
        check(RadarSignals.handles(log), "filter");
        return radar.log(t, 0, log);
    }
    private void start(String speed) {
        hal(0, "PowerStatus", "ON");
        hal(10, "Gear", "D");
        line(20, GEAR, "8");
        line(100, SPEED, speed);
        check(radar.active(100), "D ready");
    }
    private static int[] vector(int v) {
        int[] a = new int[16];
        a[1] = a[2] = 15;
        a[8] = v;
        return a;
    }
    private boolean sector(long t, int value) {
        return radar.onSectors(t, ns(t), vector(value));
    }
    private static String parking(int raw) {
        return "[-1, " + raw + ", 127, 127, 127, 127, -1, -1]";
    }
    private void staleAndDuplicate() {
        start("0.0");
        check(!radar.onSectors(1100, ns(-5000), vector(9)), "cached before D");
        check(!sector(1200, 0) && !sector(1250, 0), "unchanged baseline");
        check(!sector(1300, 10), "one sample");
        check(!radar.onSectors(1350, ns(1300), vector(9)), "same timestamp");
        check(!line(1360, SECTOR, Arrays.toString(vector(10))), "duplicate values");
        check(!radar.onSectors(1380, ns(11000), vector(9)), "future sample");
        check(!radar.current(1380, true, true), "no false speech");
    }
    private void confirmAndRelease() {
        start("8.5");
        check(!sector(1300, 9) && sector(1500, 8), "second change");
        check(radar.current(1501, true, false) && !radar.current(1501, false, true), "moving switch");
        check(!sector(1600, 7) && !sector(1700, 6), "one prompt");
        check(!sector(1800, 0) && !radar.current(1800, true, true), "baseline cancels");
        check("雷达信号有变化。".equals(Events.get(RadarSignals.EVENT).offlineText), "no distance claim");
    }
    private void onlyInDrive() {
        for (String other : new String[]{"P","R","N","UNAVAILABLE"}) {
            radar.reset();
            start("0.0");
            check(!sector(1500, 9) && sector(1600, 8), "new D episode");
            hal(1700, "Gear", other);
            check(!radar.current(1700, true, true), "cancel on "+other);
            check(!line(1800, PARKING, parking(-80)) && !line(1900, PARKING, parking(-85)), "outside D");
            check(!sector(2000, 7) && !sector(2100, 6), "other gear callback");
            hal(2200, "Gear", "D");
            line(2210, GEAR, "8");
            line(2220, SPEED, "0.0");
            check(!line(2350, PARKING, parking(76)) && !line(2470, PARKING, parking(75)), "shift tail");
            check(!radar.onSectors(3300, ns(2150), vector(6)), "delayed callback after reentry");
        }
    }
    private void speedModes() {
        start("0.0");
        check(!line(1200, PARKING, parking(-80)) && line(1350, PARKING, parking(-90)), "unsigned pair");
        check(radar.current(1360, false, true) && !radar.current(1360, true, false), "stopped switch");
        line(1450, SPEED, "1.0");
        check(!radar.current(1450, true, true), "changed mode cancels");
        radar.reset();
        check(!radar.active(1450) && !sector(1500, 7), "reconnect");
    }
    private void independentChannels() {
        start("10.0");
        check(!line(1500, PARKING, parking(100)) && !sector(1600, 9), "separate streams");
        int[] a = vector(0);
        a[9] = 8;
        check(!radar.onSectors(1700, ns(1700), a), "different channels");
        check(!line(1850, PARKING, "[-1,-1,127,127,92,127,-1,-1]"), "unvalidated byte ignored");
        check(!line(1900, PARKING, parking(101)), "idle breaks confirmation");
        check(line(1975, PARKING, parking(95)), "known channel changed");
        radar.cancel();
        check(!radar.current(1990, true, true), "switch cancels pending prompt");
    }
    private void freshness() {
        start("0.0");
        check(!sector(1200, 6) && !sector(2350, 7), "confirmation timeout");
        check(sector(2450, 8), "fresh pair");
        check(!radar.current(3800, true, true), "speech deadline");
        hal(4000, "PowerStatus", "ON");
        check(!sector(7000, 7) && !sector(7200, 6), "expired speed");
        check(!radar.active(8600), "expired gear");
        hal(8700, "Gear", "D");
        check(!radar.active(9100), "expired power");
        hal(9200, "PowerStatus", "OFF");
        check(!radar.active(9200), "power off");
    }
    private void holdConnectionOnly() {
        start("0.0");
        hal(6100, "Gear", "D");
        check(radar.monitoring(6200) && !radar.active(6200), "hold power gap, silence alerts");
        check(!sector(6300,8) && !sector(6400,7), "no pair while power is stale");
        hal(10046, "PowerStatus", "ON");
        check(radar.active(10046), "power returns without needing a new gear");
        check(!sector(11200,8) && !sector(11300,7), "speed needed after power gap");
        line(11400, SPEED, "0.0");
        check(!sector(11500,6) && sector(11600,5), "new samples after gap");
        hal(14500, "PowerStatus", "ON");
        hal(18500, "PowerStatus", "ON");
        hal(22500, "PowerStatus", "ON");
        check(radar.monitoring(24100) && !radar.active(24100), "gear heartbeat gap");
        hal(24109, "Gear", "D");
        check(radar.active(24109), "resume after 18 s gear gap");
        line(24200,SPEED,"1.0");
        check(!sector(24300,8) && !sector(24500,7), "transition guard after gap");
        check(!sector(25600,6) && sector(25700,5), "fresh pair after rearm");
        check(!radar.monitoring(37000), "hard timeout stops sensor");
        hal(37000,"PowerStatus","ON");
        check(!radar.monitoring(37000), "old gear cannot survive lost power");
    }
    private void lateShiftTail() {
        start("0.0");
        check(!radar.log(1100,750,property(PARKING, parking(68),350)), "late R tail 1");
        check(!radar.log(1250,750,property(PARKING, parking(67),500)), "late R tail 2");
        check(!radar.onSectors(1300,ns(410),vector(8)), "delayed sensor 1");
        check(!radar.onSectors(1400,ns(510),vector(7)), "delayed sensor 2");
        check(!sector(1500,6) && sector(1600,5), "fresh samples still work");
    }
    private void staleExit() {
        start("1.0");
        check(radar.monitoring(6100) && !radar.active(6100), "heartbeat late");
        line(6150, GEAR, "2");
        check(!radar.monitoring(6150), "R property cancels even when power stale");
        hal(6200,"PowerStatus","ON");
        check(!radar.active(6200), "power cannot resurrect D");
        for (String stop : new String[]{"R","N","P","UNAVAILABLE"}) {
            hal(6300, "Gear", "D");
            hal(6350, "Gear", stop);
            check(!radar.monitoring(6350), "immediate stop on " + stop);
        }
    }
    private void malformed() {
        start("1.0");
        String good = property(PARKING, parking(90), 1500);
        for (String line : new String[]{good.replace("Ps-Ver", "Other"), good.replace("Status=0", "Status=1"),
                good.replace("AreaId=0x0","AreaId=0x1"), good.replace("-1, 90","-1, 190"),
                good.replace("90, ",""), good.replace("127","256")}) {
            check(!radar.log(1500, 0, line), "bad input");
        }
        check(!radar.log(1500, -1, good) && !radar.log(2700, 1200, good), "untrusted or expired");
        check(!line(1600, PARKING, parking(88)), "no prior candidate");
        check(!radar.onSectors(1700, ns(1700), new int[15]), "wrong length");
        check(!sector(1800, -1) && !sector(1900, 256), "invalid sector");
    }
    private void silenceBetweenEpisodes() {
        start("0.0");
        check(!sector(1300,9) && sector(1400,8), "first");
        hal(4000,"PowerStatus","ON");
        check(!sector(4200,7) && !sector(4300,6), "cooldown");
        hal(6100,"Gear","D");
        line(6200, SPEED, "0.0");
        hal(7900,"PowerStatus","ON");
        check(!sector(8500,5) && sector(8650,4), "rearmed after quiet period");
    }
    private static void driveLogOnly() {
        java.util.List<String> recorded = new java.util.ArrayList<>();
        RadarSignals test = new RadarSignals((kind, stamp, value) -> recorded.add(kind));
        CarState state = new CarState();
        String prefix = "I/DefHal#2.4.0801(521): R: Current_";
        test.state(0, 0, state.apply(prefix + "PowerStatus:ON"));
        test.state(10, 0, state.apply(prefix + "Gear:D"));
        test.log(20, 0, property(GEAR, "8", 20));
        test.log(100, 0, property(SPEED, "0.0", 100));
        test.onSectors(1200, ns(-1), vector(0));
        test.log(1300, 0, property(PARKING, parking(100), 1300));
        check(test.log(1400, 0, property(PARKING, parking(95), 1400)), "confirmed when logging");
        test.state(1500, 0, state.apply(prefix + "Gear:R"));
        test.onSectors(1600, ns(1600), vector(8));
        test.log(1700, 0, property(PARKING, parking(75), 1700));
        check(recorded.equals(Arrays.asList("D_BEGIN", "D_GEAR", "SPEED_RAW", "PROPERTY_16",
                "LOG_8", "LOG_8", "CONFIRMED", "D_END")), "end diagnostics before reverse");
    }
    private static void check(boolean value, String msg) {
        if (!value) throw new AssertionError(msg);
    }
}
