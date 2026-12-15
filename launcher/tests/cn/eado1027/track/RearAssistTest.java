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
        System.out.println("RearAssistTest: 10 replay groups passed");
    }

    private boolean line(long time, String value) { return rear.observe(time, state.apply(value)); }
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
        rear.observe(1, off);
        CarState.Update initial = state.apply(gear("R"));
        check(initial.events.isEmpty() && initial.stockGearReport, "silent initial R");
        check(!rear.observe(2, initial) && rear.lastTrial() == Trial.INCOMPLETE, "already in R at startup");
        check(rear.inReverse(2), "first R suppresses overlays even without speech");
        check(!line(3, gear("R")) && !rear.confirm(500), "R heartbeat cannot rearm");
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
        check(!rear.confirm(549) && rear.lastTrial() == Trial.PENDING, "too early");
        check(rear.confirm(550) && rear.lastTrial() == Trial.CONFIRMED_OFF, "single confirmation");
        check(!rear.confirm(600) && !line(650, gear("R")), "cannot repeat");
        line(700, gear("D"));
        check(!rear.confirm(800) && rear.lastTrial() == Trial.CONFIRMED_OFF, "keep result after exiting");
        check(line(900, gear("R")) && rear.confirm(1350), "new shift");
    }

    private void passingThrough() {
        start();
        line(40, gear("R"));
        line(200, gear("N"));
        line(240, gear("D"));
        check(!rear.inReverse(240), "allow captions after exit from R");
        check(rear.lastTrial() == Trial.SHORT && !rear.confirm(520), "P to D");
        check(line(600, gear("R")), "new entry");
        line(650, gear("UNAVAILABLE"));
        check(!rear.confirm(1100) && rear.lastTrial() == Trial.INCOMPLETE, "unknown cancels");
        check(!line(1200, gear("R")), "signal recovery cannot start a trial");
    }

    private void manualPriority() {
        start();
        line(30, lights(1));
        check(!line(40, gear("R")) && rear.lastTrial() == Trial.ALREADY_ON, "manual lights already on");
        line(60, lights(0));
        check(!line(100, gear("R")) && !rear.confirm(700), "leave manual off alone");
        line(800, gear("P"));
        check(line(850, gear("R")), "eligible");
        line(900, lights(1));
        line(950, lights(0));
        check(rear.lastTrial() == Trial.OVERRIDE && !rear.confirm(1350), "manual on then off wins");
        line(1400, gear("D"));
        line(1500, gear("R"));
        line(1550, lights(0));
        check(!rear.confirm(2000), "off report alone also cancels");
    }

    private void freshnessAndPower() {
        start();
        line(1900, gear("P"));
        line(1950, "I/DefHal: R: ac_temp=25");
        check(line(2000, gear("R")) && rear.confirm(2450), "switch reports only when changed");
        line(2500, gear("P"));
        line(2510, lights(0));
        line(2520, gear("R"));
        line(2530, "I/DefHal: R: Current_PowerStatus:OFF");
        check(!rear.confirm(3000) && !line(3100, gear("R")), "powered down");
        line(3200, "I/DefHal: R: Current_PowerStatus:ON");
        line(3210, gear("P"));
        check(!line(3300, gear("R")), "previous power cycle must not supply off");
        line(3400, gear("P"));
        line(3450, lights(0));
        line(3500, gear("R"));
        rear.reset();
        check(!rear.inReverse(3500), "reader reset clears reverse state");
        check(!rear.confirm(4000) && rear.lastTrial() == Trial.NONE, "log loss");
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
        check(line(7400, gear("R")) && rear.confirm(7850), "brief D to R transition");
        for (int i = 4; i <= 7; i++) line(i * 2000L, "Current_PowerStatus:ON");
        check(rear.inReverse(14000) && !line(14010, gear("R")), "R heartbeat cannot repeat");
    }

    private void cancelOnSignalLoss() {
        start();
        check(line(100, gear("R")) && rear.confirm(550), "first R");
        line(600, lights(1));
        line(620, lights(0));
        check(rear.lastTrial() == Trial.OVERRIDE, "switch changes in R take priority");
        line(700, gear("N"));
        check(line(900, gear("R")) && rear.confirm(1350), "next R");
        line(1450, gear("UNAVAILABLE"));
        check(!line(1500, gear("R")) && rear.lastTrial() == Trial.INCOMPLETE, "no revival after loss");
        line(1600, gear("D"));
        check(line(1700, gear("R")) && !rear.confirm(3800), "late callback ignored");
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
        check(line(14600, gear("R")) && !rear.confirm(15050), "power expires before confirmation");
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
        check(!line(60, gear("R")) && !rear.confirm(510), "ACC switch cannot carry over");
        check(rear.observation(510).contains("双闪状态未知"), "unknown is not off");
        line(520, gear("P"));
        line(530, lights(0));
        check(line(540, gear("R")), "explicit off after ON");
        line(550, "Current_PowerStatus:ACC");
        check(!rear.confirm(1000) && !rear.inReverse(1000), "back to accessory power");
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
