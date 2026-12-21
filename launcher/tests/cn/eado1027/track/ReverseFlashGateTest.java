package cn.eado1027.track;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

/** No network or car required. The counter represents the final request body write. */
public final class ReverseFlashGateTest {
    static void check(boolean value, String why) {
        if (!value) throw new AssertionError(why);
    }

    public static void main(String[] args) throws Exception {
        check(ReverseFlashGate.hasGrant(true, 0, "0000"), "existing bound grant");
        check(!ReverseFlashGate.hasGrant(false, 0, "0000"), "signed out");
        check(!ReverseFlashGate.hasGrant(true, -1, "0000"), "vehicle no longer bound");
        check(!ReverseFlashGate.hasGrant(true, 0, ""), "cleared grant");
        check(!ReverseFlashGate.hasGrant(true, 0, "123a"), "invalid PIN format");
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
        check(gate.waitSeconds(90) == 5 && gate.waitSeconds(1090) == 4
                && gate.waitSeconds(5089) == 1 && gate.waitSeconds(5090) == 0,
                "visible cooldown matches actual gate");
        check(gate.begin(5089, true, () -> true) == null, "blocked 4999 ms after write");
        ReverseFlashGate.Ticket eligible = gate.begin(5090, true, () -> true);
        check(eligible != null && eligible.reserve(5090), "new request exactly 5000 ms after write");
        eligible.finish();
        check(gate.waitSeconds(5090) == 5, "another write restarts cooldown");

        RearAssist.Trigger trigger = new RearAssist.Trigger();
        RearAssist.Shift shift = trigger.accept(130, input("Current_Gear:R"));
        ReverseFlashGate switchGate = new ReverseFlashGate();
        ReverseFlashGate.Ticket pending = switchGate.begin(130, true, () -> trigger.valid(130, shift));
        check(pending != null && pending.valid(), "immediate request on first R");
        switchGate.revoke();
        check(!pending.reserve(131), "switch off immediately cancels");
        check(trigger.accept(140, input("Current_Gear:R")) == null, "resume does not replay a previous R");
        trigger.accept(150, input("Current_Gear:N"));
        RearAssist.Shift live = trigger.accept(160, input("Current_Gear:R"));
        ReverseFlashGate.Ticket rapid = switchGate.begin(160, true, () -> trigger.valid(238, live));
        trigger.accept(210, input("Current_Gear:D"));
        check(rapid != null && rapid.reserve(238) && !rapid.reserve(239), "a quick shift requests one short flash");
        rapid.finish();
        RearAssist.Shift early = trigger.accept(4000, input("Current_Gear:R"));
        check(early != null && switchGate.begin(4000, true, () -> trigger.valid(4000, early)) == null,
                "new R within five seconds is skipped");
        check(trigger.accept(5300, input("Current_Gear:R")) == null, "no catch-up on R heartbeat");
        trigger.accept(5800, input("Current_Gear:D"));
        trigger.accept(9600, input("Current_Gear:UNAVAILABLE"));
        RearAssist.Shift later = trigger.accept(10100, input("Current_Gear:R"));
        ReverseFlashGate.Ticket again = switchGate.begin(10100, true, () -> trigger.valid(10100, later));
        check(again != null && again.reserve(10100), "fresh R after D in the old 30-second window");
        again.finish();
        check(trigger.accept(22100, input("Current_Gear:R")) == null, "held R never repeats");
        System.out.println("ReverseFlashGateTest: gate, revocation, concurrency and shift checks passed");
    }

    private static RearAssist.Report input(String value) {
        return RearAssist.Report.parse("1700000000.000 I/DefHal#2.4.0801( 1000:  521): R: "
                + value, 1700000000000L);
    }
}
