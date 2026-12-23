package cn.eado1027.track;

import static cn.eado1027.track.RearProximity.Result.*;

/** Replay actual line formats through the parser. No Android service, camera or light output. */
public final class RearAssistTest {
    private final CarState state = new CarState();
    private final RearAssist rear = new RearAssist();

    private final RearAssist.Trigger trigger = new RearAssist.Trigger();
    public static void main(String[] args) {
        new RearAssistTest().firstR();
        new RearAssistTest().recordedTransition();
        new RearAssistTest().parkingBurst();
        new RearAssistTest().heartbeat();
        new RearAssistTest().manualPriority();
        new RearAssistTest().unchangedSwitch();
        new RearAssistTest().freshness();
        new RearAssistTest().untrustedReports();
        new RearAssistTest().reconnect();
        new RearAssistTest().power();
        new RearAssistTest().passiveState();
        new RearAssistTest().normalization();
        new RearAssistTest().sensorAndGear();
        System.out.println("RearAssistTest: immediate R, stock log replay, deduplication and radar passed");
    }

    private static final long WALL = 1700000000000L;
    private static String source(String value) {
        if (value.startsWith("Current_PowerStatus:")) value = "I/DefHal: R: " + value;
        return "         1700000000.000 " + value.replace("I/DefHal:", "I/DefHal  ( 521):")
                .replace("( 521):", "( 1000:  521):");
    }
    private RearAssist.Shift line(long time, String value) {
        RearAssist.Report report = RearAssist.Report.parse(source(value), WALL);
        rear.observe(time, state.apply(report.brief));
        return trigger.accept(time, report);
    }
    private static String gear(String value) { return "I/DefHal#2.4.0801( 521): R: Current_Gear:" + value; }
    private static String lights(int value) {
        int old = 1 - value;
        return "I/VehPropStore#2.4.0801( 521): R: prop: 0x2940341b,Value new:0x" + value + "(" + value
                + "), old:0x" + old + "(" + old + "), aredId:0x0(0)";
    }
    private void start() {
        line(0, "I/DefHal: R: Current_PowerStatus:ON");
        line(10, gear("P"));
        line(20, lights(0));
    }

    private void firstR() {
        RearAssist.Shift first = line(100, gear("R"));
        check(first != null && trigger.valid(100, first), "no prior gear, power heartbeat, switch query or timer");
        check(rear.inReverse(101), "camera priority independent of account");
        line(130, gear("N"));
        check(trigger.valid(131, first), "a short pass through R is still an event");
        line(145, gear("D"));
        RearAssist.Shift second = line(160, gear("R"));
        check(second != null && trigger.valid(160, second) && !trigger.valid(160, first), "next engagement");
    }

    private void recordedTransition() {
        String prefix = " I/DefHal#2.4.0801( root:  441): R: Current_";
        String[] samples = {"48.268" + prefix + "Gear:N", "48.839" + prefix + "Gear:UNAVAILABLE",
                "49.012" + prefix + "PowerStatus:ON", "49.435" + prefix + "Gear:R",
                "55.431" + prefix + "Gear:R", "67.431" + prefix + "Gear:R"};
        long[] times = {48268, 48839, 49012, 49435, 55431, 67431};
        for (int i = 0; i < samples.length; i++) {
            RearAssist.Report r = RearAssist.Report.parse("         17000000" + samples[i], WALL + times[i] + 3);
            RearAssist.Shift shift = trigger.accept(times[i] + 3, r);
            check((shift != null) == (i == 3), "only the first R from the trace should trigger");
        }
    }

    private void parkingBurst() {
        String edge = "I/VehPropStore#2.4.0801( 521): R: prop: 0x11400400,Value new:0x2(2), old:0x0(0), aredId:0x0(0)";
        check(RearAssist.Report.relevant(edge) && RearAssist.Report.relevant(gear("P"))
                && RearAssist.Report.relevant(lights(1)) && RearAssist.Report.relevant("Current_PowerStatus:OFF")
                && !RearAssist.Report.relevant("onWindowInfoChange"), "native main filter");
        for (boolean edgeFirst : new boolean[]{false,true}) {
            RearAssist.Trigger t = new RearAssist.Trigger();
            RearAssist.Report r = RearAssist.Report.parse(source(gear("R")), WALL + 824);
            RearAssist.Report prop = RearAssist.Report.parse(source(edge), WALL + 825);
            if (edgeFirst) check(t.accept(10825, prop) == null, "a property cannot request");
            RearAssist.Shift pending = t.accept(10824, r);
            check(pending != null && t.accept(10825, prop) == null, "single request");
            check(t.accept(10830, r) == null && t.valid(12097,pending), "824 ms input plus 1273 ms preparation");
            check(t.valid(12824,pending) && !t.valid(12825,pending), "no unbounded extension");
            t.accept(12830,RearAssist.Report.parse(source(lights(1)),WALL));
            check(!t.valid(12831,pending), "manual switch cancels");
        }
        for (String bad : new String[]{source(edge).replace("1000:", "2000:"),
                source(edge).replace("521", "529"), source(edge).replace("old:0x0(0)", "old:0x2(2)"),
                source(edge).replace(".000 ", ".001 "), source(edge).replace("0x2(2)", "0x2(1)")}) {
            RearAssist.Trigger t = new RearAssist.Trigger();
            RearAssist.Shift s = t.accept(10824, RearAssist.Report.parse(source(gear("R")), WALL+824));
            t.accept(10825,RearAssist.Report.parse(bad,WALL+825));
            check(!t.valid(12097,s),"wrong origin or different sample cannot extend");
        }
        for (String stop : new String[]{gear("UNAVAILABLE"),gear("P"),gear("D"),gear("N"),lights(1),
                "I/DefHal#2.4.0801( 521): R: Current_PowerStatus:OFF"}) {
            RearAssist.Trigger t = new RearAssist.Trigger();
            RearAssist.Shift s = t.accept(10824,RearAssist.Report.parse(source(gear("R")),WALL+824));
            t.accept(10825,RearAssist.Report.parse(source(edge),WALL+825));
            t.accept(10900,RearAssist.Report.parse(source(stop),WALL+900));
            check(!t.valid(12097,s),"no extra time after a change");
        }
    }

    private void heartbeat() {
        start();
        check(line(200, gear("R")) != null, "entry");
        check(line(12000, gear("R")) == null, "missed heartbeat not a new R");
        line(12500, gear("UNAVAILABLE"));
        check(line(15600, gear("R")) == null, "unknown is not an exit");
        check(line(55000, gear("R")) == null, "no repetition beyond cooldown");
        line(56000, gear("P"));
        check(line(57000, gear("R")) != null, "genuine new R");
    }

    private void manualPriority() {
        line(50, lights(1));
        check(line(60, gear("R")) == null && trigger.result().contains("已开"), "manual hazards already on");
        line(65, lights(0));
        check(line(70, gear("R")) == null, "honor manual off");
        line(80, gear("N"));
        RearAssist.Shift second = line(90, gear("R"));
        check(second != null && trigger.valid(90, second), "native switch source");
        line(91, lights(1).replace("aredId:0x0(0)", "aredId:0x1(1)"));
        check(trigger.valid(92, second), "marker lamp is not the switch");
        line(95, lights(1));
        line(96, lights(0));
        check(!trigger.valid(97, second), "manual change before send revokes both ways");
    }

    private void unchangedSwitch() {
        start();
        RearAssist.Shift shift = line(150, gear("R"));
        String off = lights(0).replace("old:0x1(1)", "old:0x0(0)");
        line(165, off);
        line(170, off);
        check(trigger.valid(190, shift), "duplicate off is not a switch action");
        line(200, lights(0));
        check(!trigger.valid(201, shift), "manual off wins even if the preceding on was lost");
        line(220, gear("P"));
        shift = line(250, gear("R"));
        line(255, off.replace("old:0x0(0)", "old:0x1(0)"));
        check(!trigger.valid(258, shift), "inconsistent old value cannot be ignored");
        line(300, gear("D"));
        shift = line(350, gear("R"));
        line(355, lights(1));
        check(!trigger.valid(360, shift), "manual on always cancels");
    }

    private void freshness() {
        check(trigger.accept(3000, RearAssist.Report.parse(source(gear("R")), WALL + 2524)) == null, "late R");
        check(line(8000, gear("R")) == null, "no late replay");
        line(8100, gear("P"));
        RearAssist.Shift live = trigger.accept(8200, RearAssist.Report.parse(source(gear("R")), WALL+250));
        check(trigger.valid(8200, live) && trigger.valid(9950, live) && !trigger.valid(9951, live), "deadline from input");
        line(10000, gear("N"));
        check(trigger.accept(10001, RearAssist.Report.parse(source(gear("R")), WALL-1)) == null, "future timestamp");
        trigger.accept(10100, RearAssist.Report.parse(source(gear("N")).replace("1700000000.", "1700000001."), WALL+1000));
        check(line(10200, gear("R")) == null, "out-of-order input");
    }

    private void untrustedReports() {
        for (String uid : new String[]{"shell", "2000", "10023", "u0_a6", "100000"})
            check(trigger.accept(100, RearAssist.Report.parse(source(gear("R")).replace("1000",uid),WALL)) == null, "uid");
        for (String line : new String[]{"gear=R", gear("R"), source(gear("R") + " extra"),
                source(gear("R")).replace("DefHal","Other"), source(gear("R")).replace("2.4.0801","2.4.0802"),
                source(gear("UNKNOWN")), source(gear("R")).replace("R: Current","W: Current")})
            check(trigger.accept(100, RearAssist.Report.parse(line, WALL)) == null, "invalid origin");
        check(line(200, gear("R")) != null, "untrusted input cannot latch real R");
        trigger.accept(300, RearAssist.Report.parse(source(gear("P")).replace("1000","2000"), WALL));
        check(line(400, gear("R")) == null, "untrusted P cannot rearm");
    }

    private void reconnect() {
        RearAssist.Shift current = line(100, gear("R"));
        trigger.disconnected();
        check(!trigger.valid(110, current) && line(120, gear("R")) == null, "no replay on reconnect");
        line(125, gear("P"));
        check(line(130, gear("R")) != null, "new R after reconnect");
    }

    private void power() {
        line(100, "I/DefHal#2.4.0801( 521): R: Current_PowerStatus:ACC");
        check(line(101, gear("R")) == null, "accessory");
        line(200, gear("P"));
        line(205, "I/DefHal#2.4.0801( 521): R: Current_PowerStatus:ON");
        RearAssist.Shift live = line(210, gear("R"));
        check(live != null, "powered");
        line(215, "I/DefHal#2.4.0801( 521): R: Current_PowerStatus:OFF");
        check(!trigger.valid(220, live), "power loss cancels pending command");
    }

    private void passiveState() {
        start();
        check(rear.observation(100).contains("双闪  关"), "show silent off");
        for (int i = 1; i <= 3; i++) line(i * 2000L, "Current_PowerStatus:ON");
        check(rear.observation(6000).contains("P 挡"), "six second gear period");
        line(6500, gear("UNAVAILABLE"));
        check(rear.observation(7000).contains("挡位  未知"), "no extrapolation");
        line(7400, gear("R"));
        check(rear.inReverse(7500) && !rear.inReverse(17000), "camera state expires");
        rear.reset();
        check(!rear.inReverse(7500) && rear.observation(7501).contains("双闪  未知"), "reader reset");
        check(!state.apply("gear=R").stockGearReport, "test syntax is not a stock signal");
        check(!state.apply("PropId=0x2940341b, Value=1").hazardReport, "shared lamp callback");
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
