package cn.eado1027.track;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

/** No network or car required. The counter represents the final request body write. */
public final class ReverseFlashGateTest {
    static void check(boolean value, String why) {
        if (!value) throw new AssertionError(why);
    }

    public static void main(String[] args) throws Exception {
        check(ReverseFlashGate.permitsManual(false,true,false,0,1,"0000"), "one phone confirmation");
        check(!ReverseFlashGate.permitsManual(true,true,false,0,1,"0000"), "no manual test on car");
        check(!ReverseFlashGate.permitsManual(false,false,false,0,1,"0000"), "login required");
        check(!ReverseFlashGate.permitsManual(false,true,true,0,1,"0000"), "cannot reuse saved PIN");
        check(!ReverseFlashGate.permitsManual(false,true,false,-1,1,"0000"), "select a vehicle");
        check(!ReverseFlashGate.permitsManual(false,true,false,1,1,"0000"), "unknown vehicle");
        check(!ReverseFlashGate.permitsManual(false,true,false,0,1,""), "PIN required");
        check(!ReverseFlashGate.permitsManual(false,true,false,0,1,"123a"), "PIN digits only");
        ReverseFlashGate gate = new ReverseFlashGate();
        check(gate.begin(10, false, () -> true) == null, "off by default");
        check(gate.begin(20, true, () -> false) == null, "no current shift");
        boolean[] current = {true};
        ReverseFlashGate.Ticket first = gate.begin(30, true, () -> current[0]);
        check(first != null && first.valid(), "first request");
        check(gate.begin(35, true, () -> true) == null, "no parallel request");
        current[0] = false;
        check(!first.reserve(45) && !first.attempted(), "left reverse during setup");
        first.finish();
        current[0] = true;
        check(!first.valid(), "old request cannot return");
        ReverseFlashGate.Ticket old = gate.begin(60, true, () -> true);
        gate.revoke();
        ReverseFlashGate.Ticket next = gate.begin(70, true, () -> true);
        old.finish();
        check(!old.reserve(80) && next.valid(), "logout then new authorization");
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger attempts = new AtomicInteger();
        Runnable task = () -> {
            try { start.await(); } catch (InterruptedException e) { throw new AssertionError(e); }
            if (next.reserve(90)) attempts.incrementAndGet();
        };
        Thread a = new Thread(task), b = new Thread(task);
        a.start(); b.start(); start.countDown(); a.join(); b.join();
        check(attempts.get() == 1 && next.attempted() && !next.valid(), "one final write");
        next.finish();
        gate.revoke();
        check(gate.waitSeconds(90) == 30 && gate.waitSeconds(30089) == 1
                && gate.waitSeconds(30090) == 0, "visible cooldown matches actual gate");
        check(gate.begin(30089, true, () -> true) == null, "unknown result cannot be replayed");
        check(gate.begin(30090, true, () -> true) != null, "eligible after cooldown");

        CarState parser = new CarState();
        RearAssist rear = new RearAssist();
        observe(parser, rear, 100, "Current_PowerStatus:ON");
        observe(parser, rear, 110, "Current_Gear:P");
        observe(parser, rear, 120, "prop: 0x2940341b,Value new:0x0(0), old:0x1(1), aredId:0x0(0)");
        observe(parser, rear, 130, "Current_Gear:R");
        RearAssist.Shift shift = rear.pending();
        check(rear.confirm(580, shift), "confirmed OEM shift");
        ReverseFlashGate.Ticket pending = new ReverseFlashGate().begin(581, true,
                () -> rear.valid(601, shift));
        check(pending != null, "eligible after 450ms");
        observe(parser, rear, 600, "Current_Gear:P");
        check(!pending.reserve(601), "cancel before write");
        System.out.println("ReverseFlashGateTest: gate, revocation, concurrency and shift checks passed");
    }

    private static void observe(CarState parser, RearAssist rear, long time, String value) {
        RearAssist.Report r = RearAssist.Report.parse("1700000000.000 I/DefHal#2.4.0801( 1000:  521): R: "
                + value, 1700000000000L);
        rear.observe(time, parser.apply(r.brief), r);
    }
}
