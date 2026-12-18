package cn.eado1027.track;

import cn.eado1027.track.RearAssist.Trial;
import static cn.eado1027.track.RearProximity.Result.*;

/** Replay actual line formats through the parser. No Android service, camera or light output. */
public final class RearAssistTest {
    private final CarState state = new CarState();
    private final RearAssist rear = new RearAssist();

    public static void main(String[] args) {
        new RearAssistTest().readWithoutSpeech();
        new RearAssistTest().stableReverse();
        new RearAssistTest().passingThrough();
        new RearAssistTest().manualPriority();
        new RearAssistTest().freshnessAndPower();
        new RearAssistTest().sensorAndGear();
        new RearAssistTest().heartbeatAndShiftGap();
        new RearAssistTest().cancelOnSignalLoss();
        new RearAssistTest().lostSignals();
        new RearAssistTest().unknownSwitch();
        new RearAssistTest().shiftIsolation();
        new RearAssistTest().guardExpiry();
        new RearAssistTest().normalization();
        new RearAssistTest().untrustedReports();
        new RearAssistTest().invalidNativeRecords();
        new RearAssistTest().propertyStore();
        new RearAssistTest().liveSwitch();
        new RearAssistTest().lateRead();
        System.out.println("RearAssistTest: 18 replay groups passed");
    }

    private void propertyStore() {
        line(0, "Current_PowerStatus:ON");
        line(10, gear("P"));
        String raw = "         1700000000.000 I/VehPropStore#2.4.0801( root:  441): R: "
                + "prop: 0x2940341b,Value new:0x0(0), old:0x1(1), aredId:0x0(0)";
        receive(20, raw.replace("aredId:0x0(0)", "aredId:0x1(1)"), 0);
        check(rear.switchUnknown(), "marker lamps must not seed the hazard switch");
        receive(30, raw.replace("root:", "2000:"), 0);
        check(!line(40, gear("R")), "shell not trusted");
        line(50, gear("P"));
        receive(60, raw, 1);
        check(line(100, gear("R")) && confirm(550), "native store area zero");
        line(600, gear("P"));
        receive(610, raw.replace("root:", "10023:"), 0);
        check(!line(620, gear("R")), "application log cannot authorize");
    }

    // Relative intervals of a P -> UNAVAILABLE -> R transition on the 2023 head unit.
    private RearAssist.Shift realEntry() {
        rear.reset();
        state.resetSession();
        String prefix = "         1700000000.000 I/DefHal#2.4.0801( root:  441): R: Current_";
        receive(0, prefix + "PowerStatus:ON", 0);
        receive(1444, prefix + "Gear:P", 0);
        receive(2012, prefix + "PowerStatus:ON", 0);
        receive(3466, prefix + "Gear:UNAVAILABLE", 0);
        receive(4088, prefix + "PowerStatus:ON", 0);
        RearAssist.Report input = RearAssist.Report.parse(prefix + "Gear:R", WALL);
        check(rear.observe(4094, state.apply(input.brief), input, true), "request a live sample");
        return rear.pending();
    }

    private void liveSwitch() {
        int id = RearAssist.BODY_LIGHT_STATUS;
        check(RearAssist.switchValue(id, 1, 0, 0, 50, 51) == null, "nonzero area");
        check(RearAssist.switchValue(id + 1, 0, 0, 0, 50, 51) == null, "other property");
        check(RearAssist.switchValue(id, 0, 1, 0, 50, 51) == null, "unavailable");
        check(RearAssist.switchValue(id, 0, 0, 0, 0, 51) == null, "uninitialized");
        check(RearAssist.switchValue(id, 0, 0, 0, 52, 51) == null, "future sample");
        for (Object v : new Object[] {null, false, "0", -1, 2})
            check(RearAssist.switchValue(id, 0, 0, v, 50, 51) == null, "invalid type/value");
        RearAssist.Shift entry = realEntry();
        check(!rear.confirm(4543, entry, false), "settle for 450 ms");
        check(rear.confirm(4590, entry, RearAssist.switchValue(id, 0, 0, 0, 50, 51))
                && rear.valid(4600, entry), "live off, no prior switch log");
        check(!rear.confirm(4610, entry, false), "no duplicate confirmation");
        line(4700, gear("P"));
        check(!line(4800, gear("R")), "a second entry needs a separate read");
        entry = realEntry();
        check(!rear.confirm(4590, entry, RearAssist.switchValue(id, 0, 0, 1, 50, 51))
                && rear.lastTrial() == Trial.ALREADY_ON, "do not touch active hazards");
        entry = realEntry();
        check(!rear.confirm(4590, entry, null) && !rear.valid(4610, entry), "no value is not off");
    }

    private void lateRead() {
        RearAssist.Shift entry = realEntry();
        line(4550, lights(1));
        line(4560, lights(0));
        check(!rear.confirm(4600, entry, false), "manual press while reading");
        entry = realEntry();
        line(4550, gear("P"));
        check(!rear.confirm(4600, entry, false), "exited before read finished");
        entry = realEntry();
        check(!rear.confirm(6095, entry, false), "slow read outside shift window");
        entry = realEntry();
        line(4550, "Current_PowerStatus:OFF");
        check(!rear.confirm(4600, entry, false), "power changed");
    }

    private static final long WALL = 1700000000000L;
    private static String source(String value) {
        if (value.startsWith("Current_PowerStatus:")) value = "I/DefHal: R: " + value;
        return "         1700000000.000 " + value.replace("I/DefHal:", "I/DefHal  ( 521):")
                .replace("( 521):", "( 1000:  521):");
    }
    private boolean line(long time, String value) { return receive(time, source(value), 0); }
    private boolean receive(long time, String raw, int age) {
        RearAssist.Report report = RearAssist.Report.parse(raw, WALL + age);
        return rear.observe(time, state.apply(report.brief), report);
    }
    private boolean confirm(long now) { return rear.confirm(now, rear.pending()); }
    private static String gear(String value) { return "I/DefHal#2.4.0801( 521): R: Current_Gear:" + value; }
    private static String lights(int value) {
        int old = 1 - value;
        return "I/DefHal: R: prop: 0x2940341b,Value new:0x" + value + "(" + value
                + "), old:0x" + old + "(" + old + "), aredId:0x0(0)";
    }
    private void start() {
        line(0, "I/DefHal: R: Current_PowerStatus:ON");
        line(10, gear("P"));
        line(20, lights(0));
    }

    private void readWithoutSpeech() {
        line(0, "I/DefHal: R: Current_PowerStatus:ON");
        CarState.Update off = state.apply(lights(0));
        check(off.events.isEmpty() && off.hazardReport && !off.after.hazardOn, "silent off report");
        rear.observe(1, off, RearAssist.Report.parse(source(lights(0)), WALL));
        CarState.Update initial = state.apply(gear("R"));
        check(initial.events.isEmpty() && initial.stockGearReport, "silent initial R");
        check(!rear.observe(2, initial, RearAssist.Report.parse(source(gear("R")), WALL)) && rear.lastTrial() == Trial.INCOMPLETE, "already in R at startup");
        check(rear.inReverse(2), "first R suppresses overlays even without speech");
        check(!line(3, gear("R")) && !confirm(500), "R heartbeat cannot rearm");
        check(!state.apply("gear=R").stockGearReport, "test syntax is not a stock signal");
        check(!state.apply("PropId=0x2940341b, Value=1").hazardReport, "shared lamp callback");
        check(!state.apply(lights(1).replace("0x0(0)", "0x2(2)")).hazardReport, "wrong area");
        check(rear.observation(100).contains("R 挡") && rear.observation(100).contains("双闪  关"),
                "show silent reports");
    }

    private void stableReverse() {
        start();
        check(line(100, gear("R")), "schedule once");
        check(!line(200, gear("R")), "stable heartbeat");
        check(!confirm(549) && rear.lastTrial() == Trial.PENDING, "too early");
        check(confirm(550) && rear.lastTrial() == Trial.CONFIRMED_OFF, "single confirmation");
        check(!confirm(600) && !line(650, gear("R")), "cannot repeat");
        line(700, gear("D"));
        check(!confirm(800) && rear.lastTrial() == Trial.CONFIRMED_OFF, "keep result after exiting");
        check(line(900, gear("R")) && confirm(1350), "new shift");
    }

    private void passingThrough() {
        start();
        line(40, gear("R"));
        line(200, gear("N"));
        line(240, gear("D"));
        check(!rear.inReverse(240), "allow captions after exit from R");
        check(rear.lastTrial() == Trial.SHORT && !confirm(520), "P to D");
        check(line(600, gear("R")), "new entry");
        line(650, gear("UNAVAILABLE"));
        check(!confirm(1100) && rear.lastTrial() == Trial.INCOMPLETE, "unknown cancels");
        check(!line(1200, gear("R")), "signal recovery cannot start a trial");
    }

    private void manualPriority() {
        start();
        line(30, lights(1));
        check(!line(40, gear("R")) && rear.lastTrial() == Trial.ALREADY_ON, "manual lights already on");
        line(60, lights(0));
        check(!line(100, gear("R")) && !confirm(700), "leave manual off alone");
        line(800, gear("P"));
        check(line(850, gear("R")), "eligible");
        line(900, lights(1));
        line(950, lights(0));
        check(rear.lastTrial() == Trial.OVERRIDE && !confirm(1350), "manual on then off wins");
        line(1400, gear("D"));
        line(1500, gear("R"));
        line(1550, lights(0));
        check(!confirm(2000), "off report alone also cancels");
    }

    private void freshnessAndPower() {
        start();
        line(1900, gear("P"));
        line(1950, "I/DefHal: R: ac_temp=25");
        check(line(2000, gear("R")) && confirm(2450), "switch reports only when changed");
        line(2500, gear("P"));
        line(2510, lights(0));
        line(2520, gear("R"));
        line(2530, "I/DefHal: R: Current_PowerStatus:OFF");
        check(!confirm(3000) && !line(3100, gear("R")), "powered down");
        line(3200, "I/DefHal: R: Current_PowerStatus:ON");
        line(3210, gear("P"));
        check(!line(3300, gear("R")), "previous power cycle must not supply off");
        line(3400, gear("P"));
        line(3450, lights(0));
        line(3500, gear("R"));
        rear.reset();
        check(!rear.inReverse(3500), "reader reset clears reverse state");
        check(!confirm(4000) && rear.lastTrial() == Trial.NONE, "log loss");
        line(4100, gear("P"));
        check(!line(4200, gear("R")), "old parser snapshot cannot supply power or lights");
    }

    private void heartbeatAndShiftGap() {
        start();
        for (int i = 1; i <= 3; i++) line(i * 2000L, "Current_PowerStatus:ON");
        check(rear.observation(6000).contains("P 挡"), "six-second gear period");
        line(6010, gear("D"));
        line(6800, gear("UNAVAILABLE"));
        check(rear.observation(7000).contains("挡位  未知"), "no extrapolation while changing gear");
        check(line(7400, gear("R")) && confirm(7850), "brief D to R transition");
        for (int i = 4; i <= 7; i++) line(i * 2000L, "Current_PowerStatus:ON");
        check(rear.inReverse(14000) && !line(14010, gear("R")), "R heartbeat cannot repeat");
    }

    private void cancelOnSignalLoss() {
        start();
        check(line(100, gear("R")) && confirm(550), "first R");
        line(600, lights(1));
        line(620, lights(0));
        check(rear.lastTrial() == Trial.OVERRIDE, "switch changes in R take priority");
        line(700, gear("N"));
        check(line(900, gear("R")) && confirm(1350), "next R");
        line(1450, gear("UNAVAILABLE"));
        check(!line(1500, gear("R")) && rear.lastTrial() == Trial.INCOMPLETE, "no revival after loss");
        line(1600, gear("D"));
        check(line(1700, gear("R")) && !confirm(3800), "late callback ignored");
    }

    private void lostSignals() {
        start();
        line(100, gear("UNAVAILABLE"));
        line(900, gear("UNAVAILABLE"));
        check(!line(1500, gear("R")), "unknown longer than shift gap");
        line(1600, gear("D"));
        line(2000, "Current_PowerStatus:ON");
        line(6000, "Current_PowerStatus:ON");
        line(9900, "Current_PowerStatus:ON");
        check(target(10200, 10200) == UNAVAILABLE && !rear.inReverse(10200), "expired gear");
        line(10210, gear("D"));
        check(!line(10300, gear("R")), "gap invalidates switch evidence");
        line(10400, gear("P"));
        line(10500, lights(0));
        check(line(14600, gear("R")) && !confirm(15050), "power expires before confirmation");
        line(15100, "Current_PowerStatus:ON");
        line(15200, gear("D"));
        check(!line(15300, gear("R")), "previous power cannot supply switch");
    }

    private void unknownSwitch() {
        line(0, "Current_PowerStatus:ACC");
        line(10, gear("P"));
        line(20, lights(0));
        check(rear.observation(25).contains("ACC") && !line(30, gear("R")), "ACC is not ON");
        line(40, "Current_PowerStatus:ON");
        line(50, gear("D"));
        check(!line(60, gear("R")) && !confirm(510), "ACC switch cannot carry over");
        check(rear.observation(510).contains("双闪状态未知"), "unknown is not off");
        line(520, gear("P"));
        line(530, lights(0));
        check(line(540, gear("R")), "explicit off after ON");
        line(550, "Current_PowerStatus:ACC");
        check(!confirm(1000) && !rear.inReverse(1000), "back to accessory power");
    }

    private void shiftIsolation() {
        start();
        check(line(100, gear("R")), "first candidate");
        RearAssist.Shift brief = rear.pending();
        line(200, gear("D"));
        line(210, gear("R"));
        RearAssist.Shift first = rear.pending();
        check(!rear.confirm(670, brief) && rear.confirm(670, first), "late callback cannot confirm new R");
        check(!rear.confirm(671, first) && rear.valid(671, first), "confirmed exactly once");
        check(!line(680, gear("R")) && rear.valid(690, first), "same R remains valid");
        line(700, gear("N"));
        check(!rear.valid(701, first), "leaving reverse cancels any in-flight request");
        line(710, gear("R"));
        RearAssist.Shift second = rear.pending();
        check(rear.confirm(1160, second) && !rear.valid(1160, first), "no old authorization in same time window");
        line(1170, lights(1));
        line(1180, lights(0));
        check(!rear.valid(1190, second), "manual switch takes precedence even after confirmation");
        line(1200, gear("P"));
        line(1220, gear("R"));
        RearAssist.Shift third = rear.pending();
        check(rear.confirm(1670, third), "rearmed by new gear");
        line(1680, gear("UNAVAILABLE"));
        check(!rear.valid(1690, third) && !line(1700, gear("R")), "unknown invalidates permanently");
    }

    private void guardExpiry() {
        start();
        check(receive(500, source(gear("R")), 250), "recent timestamp");
        RearAssist.Shift entry = rear.pending();
        check(!rear.valid(949, entry) && rear.confirm(950, entry), "settle from reception");
        check(rear.valid(2250, entry) && !rear.valid(2251, entry), "deadline from source timestamp");
        rear.reset();
        start();
        line(500, gear("R"));
        RearAssist.Shift current = rear.pending();
        check(rear.confirm(950, current) && !rear.valid(950, entry), "same timestamp after reconnect is distinct");
        line(960, "Current_PowerStatus:OFF");
        check(!rear.valid(961, current), "power lost after confirmation");
        start();
        line(4400, gear("R"));
        current = rear.pending();
        check(rear.confirm(4850, current) && !rear.valid(5001, current), "power heartbeat expired");
    }

    private void normalization() {
        String prefix = "         1700000000.000 ";
        check(RearAssist.Report.parse(prefix + "I/EvsService( 1054:  521): test", WALL)
                .brief.equals("I/EvsService(521): test"), "preserve native 360 tag");
        check(RearAssist.Report.parse(prefix + "I/Ps-Ver@230625( 1000:15892): 车机信息", WALL)
                .brief.equals("I/Ps-Ver@230625(15892): 车机信息"), "preserve radar and UTF-8");
        check(RearAssist.Report.parse(prefix + "I/DefHal  (        521): R: prop", WALL)
                .brief.equals("I/DefHal  (521): R: prop"), "no UID still feeds display");
        check(RearAssist.Report.parse(gear("D"), WALL).age < 0, "brief fallback is diagnostic only");
        check(RearAssist.Report.parse(source(gear("D")).replace("1000", "root"), WALL).age == 0,
                "root UID format");
        check(RearAssist.Report.parse(source(gear("D")).replace("1000", "system"), WALL).age == 0,
                "system UID format");
        check(RearAssist.Report.parse(source(gear("D")).replace("1000", "1054"), WALL).age == 0,
                "vehicle UID format");
    }

    private void invalidNativeRecords() {
        start();
        line(500, gear("D"));
        check(!receive(520, source(gear("R")), 80), "late R from before the D report");
        check(rear.observation(521).contains("顺序异常"), "report out of order");
        rear.reset();
        start();
        line(100, gear("R"));
        RearAssist.Shift current = rear.pending();
        check(rear.confirm(550, current), "pending request established");
        line(551, lights(1).replace("0x1(1)", "0x2(2)"));
        check(!rear.valid(560, current), "unknown global lamp state");
        rear.reset();
        start();
        line(100, gear("R"));
        line(110, gear("UNKNOWN"));
        check(!confirm(560) && rear.observation(560).contains("格式异常"), "unknown gear cancels");
    }

    private void untrustedReports() {
        for (String sourceName : new String[]{"shell", "2000", "10033", "u0_a6", "100000"}) {
            start();
            check(!receive(100, source(gear("R")).replace("1000", sourceName), 0),
                    "third party or shell cannot arm reverse");
            check(rear.inReverse(110) && rear.observation(110).contains("挡位来源"), "display only");
            rear.reset();
        }
        start();
        check(!receive(1000, source(gear("R")), 451), "old buffer");
        line(1010, gear("P"));
        check(!receive(1020, source(gear("R")), -1), "future timestamp");
        line(1030, gear("P"));
        check(!receive(1040, gear("R"), 0), "missing log metadata");
        line(1050, gear("P"));
        receive(1060, source(lights(0)).replace("DefHal", "Other"), 0);
        check(!line(1070, gear("R")) && rear.observation(1070).contains("双闪来源"), "wrong light tag");
        line(1080, gear("P"));
        line(1090, lights(0).replace("0x0(0),", "0x1(0),"));
        check(!line(1100, gear("R")), "inconsistent switch fields");
        line(1110, gear("P"));
        line(1120, lights(0));
        receive(1130, source("Current_PowerStatus:ON").replace("DefHal", "Other"), 0);
        check(!line(1140, gear("R")) && rear.observation(1140).contains("电源来源"), "wrong power tag");
        line(1150, "Current_PowerStatus:ON");
        receive(1160, source(gear("P")).replace("1000", "2000"), 0);
        line(1170, gear("UNAVAILABLE"));
        check(!line(1180, gear("R")), "gap cannot convert untrusted previous gear into an observed shift");
    }

    private void sensorAndGear() {
        start();
        line(100, gear("D"));
        check(target(99, 100) == UNAVAILABLE, "frame predates gear");
        check(target(100, 100) == PENDING && target(250, 250) == PENDING, "confirmed drive");
        line(300, gear("D"));
        check(target(400, 400) == WARN && rear.warningCurrent(400), "gear heartbeat preserves target");
        line(450, gear("R"));
        check(!rear.warningCurrent(451) && target(500, 500) == UNAVAILABLE, "no rear warning over reverse");
        line(600, gear("D"));
        check(target(610, 610) == PENDING, "new evidence after R");
        line(2500, lights(1));
        check(target(2700, 2700) == PENDING, "gear report lasts through native heartbeat interval");
        line(2800, gear("D"));
        check(target(2800, 2800) == PENDING, "fresh gear");
        rear.clearTarget();
        check(target(3000, 3000) == PENDING && target(3150, 3150) == PENDING, "preference reset");
        check(target(3300, 3300) == WARN && !rear.warningCurrent(3701), "expired warning");
        check(rear.onTarget(3702, null, true, true) == UNAVAILABLE, "no sensor");
        check("后车过近。".equals(Events.get("rear_close").offlineText), "voice catalogue");
    }

    private RearProximity.Result target(long time, long now) {
        return rear.onTarget(now, new RearProximity.Frame(RearProximity.Source.FUSED,
                time, 1, 10, 6, 1, true, true, true), true, true);
    }

    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
}
