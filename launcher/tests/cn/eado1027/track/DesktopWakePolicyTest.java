package cn.eado1027.track;

public final class DesktopWakePolicyTest {
    private static int checks;
    public static void main(String[] args) {
        DesktopWakePolicy policy = new DesktopWakePolicy();
        check(!policy.takeWake(100, true, true), "ordinary unlock cannot take over another app");
        policy.screenOff(200, true);
        check(!policy.takeWake(300, true, false), "locked wake waits");
        check(policy.takeWake(400, true, true), "unlock resumes an existing enabled session");
        check(!policy.takeWake(500, true, true), "screen-on plus user-present opens once");
        policy.screenOff(600, true);
        check(!policy.takeWake(700, false, true), "intentional desktop exit prevents restore");
        check(!policy.takeWake(800, true, true), "disabled event cannot be revived by a later unlock");
        policy.screenOff(900, false);
        check(!policy.takeWake(1000, true, true), "sleep outside the desktop session cannot arm restore");
        policy.screenOff(1100, true); policy.cancel();
        check(!policy.takeWake(1200, true, true), "explicit user action cancels pending restore");
        policy.screenOff(1300, true);
        check(!policy.takeWake(20, true, true), "elapsed rollback cancels old wake");
        policy.screenOff(30, true);
        check(policy.takeWake(31, true, true), "next real cycle can restore again");
        policy.restoreSleep(100, 200, true, true, true);
        check(policy.takeWake(201, true, true), "normal service/process recreation resumes persisted sleep");
        policy.restoreSleep(100, 200, true, true, true);
        check(!policy.takeWake(201, true, false), "recreated process still respects lock screen");
        check(policy.takeWake(202, true, true), "real unlock can complete recreated wake");
        check(!policy.takeWake(203, true, true), "persisted wake is consumed once");
        policy.restoreSleep(100, 200, false, true, true);
        check(!policy.takeWake(201, true, true), "manual exit remains disabled after process recreation");
        policy.restoreSleep(100, 200, true, false, true);
        check(!policy.takeWake(201, true, true), "another boot cannot reuse saved sleep");
        policy.restoreSleep(100, 200, true, true, false);
        check(!policy.takeWake(201, true, true), "package replacement cannot reuse sleep to steal foreground");
        policy.restoreSleep(300, 200, true, true, true);
        check(!policy.takeWake(201, true, true), "elapsed rollback invalidates persisted sleep");
        policy.restoreSleep(-1, 200, true, true, true);
        check(!policy.takeWake(201, true, true), "component startup without observed sleep does not open home");
        policy = new DesktopWakePolicy();
        check(!policy.powerUp(1000, true, false), "unverified broadcast alone cannot open home");
        check(!policy.powerUp(1000, false, true), "explicit exit prevents a vehicle wake");
        check(policy.powerUp(1000, true, true), "trusted power-up can restore when screen-off was missed");
        check(!policy.takeWake(1100, true, false), "vehicle power-up waits for unlock");
        check(policy.takeWake(1200, true, true), "one eligible vehicle power-up restores home");
        check(!policy.powerUp(1300, true, true), "duplicate power-up cannot reopen home");
        check(!policy.takeWake(1400, true, true), "following screen-on cannot open home twice");
        check(policy.powerUp(9200, true, true), "a later power-up can restore home again");
        check(!policy.takeWake(17200, true, true), "old standalone power-up cannot revive on unrelated unlock");
        policy.screenOff(18000, true);
        check(policy.powerUp(18100, true, false), "OEM broadcast can settle a known sleep cycle");
        check(policy.takeWake(19000, true, true), "one wake consumes both sleep and OEM power-up");
        check(!policy.takeWake(20000, true, true), "second wake hint cannot steal foreground");
        check(policy.powerUp(27000, true, true), "later trusted power-up can queue");
        policy.cancel();
        check(!policy.takeWake(28000, true, true), "explicit user action cancels queued vehicle wake");
        policy.screenOff(29000, true);
        check(policy.takeWake(32000, true, true), "first focus before settle leaves observed sleep recoverable");
        policy.awaitHome();
        check(!policy.takeHomeConfirmation(false), "stock welcome does not start companion apps");
        check(!policy.powerUp(32500, true, true), "related ACC cannot restart a pending Home restore");
        check(policy.takeHomeRetry(true), "an unconfirmed restore gets one retry");
        check(!policy.takeHomeRetry(true), "a failed retry cannot start a loop");
        check(policy.takeHomeConfirmation(true), "first stable focus after the retry starts companion apps");
        check(!policy.takeHomeConfirmation(true), "repeated focus cannot start the apps twice");
        policy.awaitHome();
        check(policy.takeHomeConfirmation(true), "startup also runs when Home was visible at wake");
        check(!policy.takeHomeRetry(true), "confirmed Home cancels its retry");
        policy.awaitHome();
        check(!policy.takeHomeRetry(false), "a locked or disabled session cannot retry");
        policy.cancelHomeRestore();
        check(!policy.takeHomeConfirmation(true), "user interaction or timeout prevents a late launch");
        check(!policy.awaitingHome(), "no pending Home confirmation after cancellation");
        System.out.println("DesktopWakePolicyTest passed: " + checks + " checks");
    }
    private static void check(boolean value, String message) {
        checks++; if (!value) throw new AssertionError(message);
    }
}
