package cn.eado1027.track;

import java.util.regex.Pattern;

public final class SteeringWheelPolicyTest {
    private static int checks;
    public static void main(String[] args) {
        String[] supported = {
                "onKeyEventKeyEvent { action=ACTION_DOWN, keyCode=KEYCODE_MEDIA_NEXT, repeatCount=0 }",
                "tag event=KeyEvent { action=ACTION_UP, keyCode=88, repeatCount=0 }",
                "event:KeyEvent { action=ACTION_DOWN, keyCode=KEYCODE_MEDIA_PLAY_PAUSE, repeatCount=1 }",
                "InputService: injectKeyCodeToSystem, keyCode: 87",
                "CAR.INPUT: vehicle hal event code: 88",
                "com.adayo.project.system.KeyManager.dealMcuKey: 85",
                "DataGatherService received key_type=131 ",
                "Upgrade---InputImpl onKeyEvent event keycode=132 action=1",
                "Input down=true,keycode=219"
        };
        Pattern systemFilter = Pattern.compile(SteeringWheelPolicy.LOGCAT_REGEX);
        String[] keys = {"87", "88", "85", "VENDOR_INPUT_87", "VENDOR_CAR_INPUT_88",
                "VENDOR_ADAYO_85", "VENDOR_DATA_131", "VENDOR_UPGRADE_132", "VENDOR_KEY_219"};
        for (int i = 0; i < supported.length; i++) {
            SteeringWheelPolicy.Signal value = SteeringWheelPolicy.parseLogLine(supported[i]);
            check(value != null && keys[i].equals(value.keyId), "confirmed format has the expected key");
            check(systemFilter.matcher(supported[i]).find(), "system regex admits supported narrow format");
        }
        String[] taggedBodies = {"D/InputService( 123): injectKeyCodeToSystem, keyCode: 87",
                "D/CAR.INPUT( 123): vehicle hal event code: 88",
                "D/com.adayo.project.system.KeyManager( 123): dealMcuKey: 85",
                "D/DataGatherService( 123): key_type=131"};
        for (int i = 0; i < taggedBodies.length; i++) {
            check(SteeringWheelPolicy.parseLogLine(taggedBodies[i]) != null,
                    "brief tag plus body jointly identifies a confirmed protocol");
            String body = taggedBodies[i].substring(taggedBodies[i].indexOf("): ") + 3);
            check(systemFilter.matcher(body).find(), "system regex must match the body without its tag");
        }
        check(SteeringWheelPolicy.parseLogLine(supported[2]).longPress, "nonzero repeat is a long press");
        check(SteeringWheelPolicy.parseLogLine(supported[7]).phase == SteeringWheelPolicy.PULSE,
                "unknown vendor action value does not invent a down/up state");
        check(SteeringWheelPolicy.parseLogLine("event=KeyEvent keyCode=87 isLongPress：true").longPress,
                "verified long-press field accepts colon normalization");
        String[] unrelated = {"some service keycode=87", "DataGatherService unrelated event keycode=87",
                "event=KeyEvent keyCode=87abc", "event=KeyEvent keyCode=999999", "event=KeyEvent keyCode=0",
                "event=KeyEvent keyCode=$(anything)", "CAR.INPUT: vehicle hal event code: 88bad",
                "MCANService.DayOrNightModeChangeEvent {\"ENMDayNightStateN_mode\":1}",
                "event=KeyEvent keyCode=87 keyCode=88"};
        for (String line : unrelated) check(SteeringWheelPolicy.parseLogLine(line) == null,
                "unrelated, contradictory and malformed lines produce no key");
        check(SteeringWheelPolicy.parseLogLine(null) == null, "no input is no event");
        check(SteeringWheelPolicy.parseLogLine(new String(new char[17000])) == null,
                "oversized records are ignored");
        check("87".equals(SteeringWheelPolicy.normalizeKey("00087")), "numeric aliases share one binding");
        check("87".equals(SteeringWheelPolicy.normalizeKey("keycode_media_next")), "qzm alias is normalized");
        check(SteeringWheelPolicy.CENTER_OK_KEY.equals(SteeringWheelPolicy.normalizeKey("KEYCODE_DPAD_CENTER")),
                "named Android center OK shares the numeric standard binding");
        check("中间 OK".equals(SteeringWheelPolicy.keyLabel(SteeringWheelPolicy.CENTER_OK_KEY)),
                "the known center key has an explicit configuration label");
        check(!SteeringWheelPolicy.isReserved(SteeringWheelPolicy.CENTER_OK_KEY),
                "center OK is configurable, without changing volume reservations");
        for (String key : new String[]{"23", "66", "160", "KEYCODE_DPAD_CENTER", "KEYCODE_ENTER", "KEYCODE_NUMPAD_ENTER"}) {
            check(SteeringWheelPolicy.isConfirmationKey(key), "Android UI confirmation requires foreground focus guard");
        }
        check("66".equals(SteeringWheelPolicy.normalizeKey("KEYCODE_ENTER")), "ENTER name and code share one binding");
        check("160".equals(SteeringWheelPolicy.normalizeKey("KEYCODE_NUMPAD_ENTER")), "numpad ENTER name and code share one binding");
        check(!SteeringWheelPolicy.isConfirmationKey("VENDOR_INPUT_23"), "unknown vendor enum is not guessed to mean Android OK");
        check(!SteeringWheelPolicy.isConfirmationKey("85"), "dedicated media key is not generic UI confirmation");
        check(!SteeringWheelPolicy.isConfirmationKey(null), "missing key cannot become confirmation");
        SteeringWheelPolicy.Signal okDown = SteeringWheelPolicy.parseLogLine(
                "onKeyEventKeyEvent { action=ACTION_DOWN, keyCode=KEYCODE_DPAD_CENTER, repeatCount=0 }");
        SteeringWheelPolicy.Signal okUp = SteeringWheelPolicy.parseLogLine(
                "event=KeyEvent { action=ACTION_UP, keyCode=23, repeatCount=0 }");
        check(okDown != null && okUp != null && "23".equals(okDown.keyId)
                        && okDown.keyId.equals(okUp.keyId),
                "a confirmed KeyEvent center alias and numeric release form one press");
        check(systemFilter.matcher("keyCode=KEYCODE_DPAD_CENTER").find(),
                "the narrow log filter admits Android center OK");
        SteeringWheelPolicy.Signal vendorOk = SteeringWheelPolicy.parseLogLine(
                "InputService: injectKeyCodeToSystem, keyCode: 23");
        check(vendorOk != null && "VENDOR_INPUT_23".equals(vendorOk.keyId),
                "an unverified manufacturer enum 23 never inherits Android center OK");
        SteeringWheelPolicy.Tracker okTracker = new SteeringWheelPolicy.Tracker();
        check(okTracker.onSignal(okDown, SteeringWheelPolicy.Source.LOG, 10) == null,
                "center OK short press waits for its release");
        SteeringWheelPolicy.KeyStroke okStroke = okTracker.onSignal(okUp, SteeringWheelPolicy.Source.LOG, 40);
        check(okStroke != null && "23".equals(okStroke.keyId) && !okStroke.longPress,
                "center OK release has one short stroke");
        check(okTracker.allowDispatch(okStroke, 40), "an explicitly bound center action can dispatch");
        check(!okTracker.allowDispatch(new SteeringWheelPolicy.KeyStroke("23", false,
                        SteeringWheelPolicy.Source.STANDARD), 80),
                "the same physical OK reported by both sources cannot execute twice");
        okTracker.clear();
        okTracker.onSignal(SteeringWheelPolicy.standard(23, SteeringWheelPolicy.DOWN, false),
                SteeringWheelPolicy.Source.STANDARD, 100);
        check(okTracker.onSignal(SteeringWheelPolicy.standard(23, SteeringWheelPolicy.DOWN, true),
                        SteeringWheelPolicy.Source.STANDARD, 600).longPress,
                "center OK can separately select a long-press binding");
        check(okTracker.onSignal(SteeringWheelPolicy.standard(23, SteeringWheelPolicy.UP, false),
                        SteeringWheelPolicy.Source.STANDARD, 650) == null,
                "a center OK long press does not also execute its short binding");
        okTracker.clear();
        okTracker.onSignal(SteeringWheelPolicy.standard(23, SteeringWheelPolicy.DOWN, false), SteeringWheelPolicy.Source.STANDARD, 800);
        okTracker.cancelPress("23");
        check(okTracker.onSignal(SteeringWheelPolicy.standard(23, SteeringWheelPolicy.UP, false), SteeringWheelPolicy.Source.STANDARD, 850) == null,
                "focus loss cancellation makes the returning UP an orphan");
        okTracker.onSignal(SteeringWheelPolicy.standard(23, SteeringWheelPolicy.DOWN, false), SteeringWheelPolicy.Source.STANDARD, 900);
        check(okTracker.onSignal(SteeringWheelPolicy.standard(23, SteeringWheelPolicy.UP, false), SteeringWheelPolicy.Source.STANDARD, 950) != null,
                "a fresh OK press works after focus returns");
        for (String key : new String[]{"24", "25", "91", "164"}) {
            check(SteeringWheelPolicy.isReserved(key), "volume/mute never participates in bindings");
        }
        SteeringWheelPolicy.Signal vendor24 = SteeringWheelPolicy.parseLogLine(
                "com.adayo.project.system.KeyManager.dealMcuKey: 24");
        check("VENDOR_ADAYO_24".equals(vendor24.keyId) && !SteeringWheelPolicy.isReserved(vendor24.keyId),
                "an unverified vendor numeric enum is not mislabeled as Android volume");
        check(SteeringWheelPolicy.standard(0, SteeringWheelPolicy.DOWN, false) == null,
                "Android unknown key is ignored");

        SteeringWheelPolicy.Tracker t = new SteeringWheelPolicy.Tracker();
        check(t.onSignal(std(SteeringWheelPolicy.UP, false), SteeringWheelPolicy.Source.STANDARD, 1) == null,
                "resuming in the middle of a press cannot fire an orphan release");
        check(t.onSignal(std(SteeringWheelPolicy.DOWN, false), SteeringWheelPolicy.Source.STANDARD, 10) == null,
                "short action waits for release");
        SteeringWheelPolicy.KeyStroke shortKey = t.onSignal(std(SteeringWheelPolicy.UP, false),
                SteeringWheelPolicy.Source.STANDARD, 50);
        check(shortKey != null && !shortKey.longPress, "completed short press has one action");
        check(t.allowDispatch(shortKey, 50), "first explicit action can dispatch");
        t.onSignal(std(SteeringWheelPolicy.DOWN, false), SteeringWheelPolicy.Source.STANDARD, 90);
        SteeringWheelPolicy.KeyStroke quick = t.onSignal(std(SteeringWheelPolicy.UP, false),
                SteeringWheelPolicy.Source.STANDARD, 120);
        check(t.allowDispatch(quick, 120), "two real short presses are not subject to an 1800ms task cooldown");

        t.onSignal(std(SteeringWheelPolicy.DOWN, false), SteeringWheelPolicy.Source.STANDARD, 200);
        SteeringWheelPolicy.KeyStroke longKey = t.onSignal(std(SteeringWheelPolicy.DOWN, true),
                SteeringWheelPolicy.Source.STANDARD, 700);
        check(longKey != null && longKey.longPress, "first long repeat fires the long binding");
        check(t.onSignal(std(SteeringWheelPolicy.DOWN, true), SteeringWheelPolicy.Source.STANDARD, 800) == null,
                "holding a long press never repeats its action");
        check(t.onSignal(std(SteeringWheelPolicy.UP, false), SteeringWheelPolicy.Source.STANDARD, 900) == null,
                "long release does not additionally fire short binding");
        t.clear();
        t.onSignal(std(SteeringWheelPolicy.DOWN, false), SteeringWheelPolicy.Source.STANDARD, 10);
        t.onSignal(std(SteeringWheelPolicy.DOWN, false), SteeringWheelPolicy.Source.LOG, 20);
        check(t.onSignal(std(SteeringWheelPolicy.DOWN, true), SteeringWheelPolicy.Source.STANDARD, 600) != null,
                "window long press is recognized when the log also saw its down");
        check(t.onSignal(std(SteeringWheelPolicy.UP, false), SteeringWheelPolicy.Source.LOG, 650) == null,
                "other source long-press release cannot become a second short action");
        check(t.onSignal(std(SteeringWheelPolicy.UP, false), SteeringWheelPolicy.Source.STANDARD, 660) == null,
                "the original source release also stays suppressed");
        t.clear();
        t.onSignal(std(SteeringWheelPolicy.DOWN, false), SteeringWheelPolicy.Source.STANDARD, 0);
        check(t.onSignal(std(SteeringWheelPolicy.DOWN, true), SteeringWheelPolicy.Source.STANDARD, 500) != null,
                "first source may confirm long before the second source reports down");
        t.onSignal(std(SteeringWheelPolicy.DOWN, false), SteeringWheelPolicy.Source.LOG, 550);
        check(t.onSignal(std(SteeringWheelPolicy.UP, false), SteeringWheelPolicy.Source.LOG, 600) == null,
                "late log down inherits a recently confirmed long press");
        t.onSignal(std(SteeringWheelPolicy.UP, false), SteeringWheelPolicy.Source.STANDARD, 620);
        t.clear();
        t.onSignal(std(SteeringWheelPolicy.DOWN, false), SteeringWheelPolicy.Source.STANDARD, 0);
        t.onSignal(std(SteeringWheelPolicy.DOWN, true), SteeringWheelPolicy.Source.STANDARD, 500);
        t.onSignal(std(SteeringWheelPolicy.UP, false), SteeringWheelPolicy.Source.STANDARD, 520);
        t.onSignal(std(SteeringWheelPolicy.DOWN, false), SteeringWheelPolicy.Source.LOG, 550);
        check(t.onSignal(std(SteeringWheelPolicy.UP, false), SteeringWheelPolicy.Source.LOG, 600) == null,
                "late second-source tail is suppressed even after the first release was processed");
        t.onSignal(std(SteeringWheelPolicy.DOWN, false), SteeringWheelPolicy.Source.STANDARD, 1000);
        t.onSignal(std(SteeringWheelPolicy.CANCEL, false), SteeringWheelPolicy.Source.STANDARD, 1010);
        check(t.onSignal(std(SteeringWheelPolicy.UP, false), SteeringWheelPolicy.Source.STANDARD, 1020) == null,
                "cancelled press cannot become a click");

        t.clear();
        SteeringWheelPolicy.KeyStroke log = new SteeringWheelPolicy.KeyStroke("87", false, SteeringWheelPolicy.Source.LOG);
        SteeringWheelPolicy.KeyStroke standard = new SteeringWheelPolicy.KeyStroke("87", false, SteeringWheelPolicy.Source.STANDARD);
        check(t.allowDispatch(log, 1000), "first log pulse can dispatch");
        check(!t.allowDispatch(log, 1100), "duplicate same-source log pulse is suppressed");
        check(!t.allowDispatch(standard, 1300), "same key across log/window within 300ms is suppressed");
        check(t.allowDispatch(standard, 1301), "later separate gesture can dispatch");
        check(!t.allowDispatch(new SteeringWheelPolicy.KeyStroke("24", false, SteeringWheelPolicy.Source.LOG), 1400),
                "even log input cannot dispatch a volume action");
        check(t.allowDispatch(standard, 500), "monotonic clock reset cannot block input indefinitely");

        t.clear();
        t.onSignal(std(SteeringWheelPolicy.DOWN, false), SteeringWheelPolicy.Source.STANDARD, 10);
        SteeringWheelPolicy.Signal pulse = SteeringWheelPolicy.parseLogLine("event=KeyEvent keyCode=87");
        check(t.onSignal(pulse, SteeringWheelPolicy.Source.LOG, 20) == null,
                "log pulse from an already visible window press does not duplicate its release");
        SteeringWheelPolicy.Signal longPulse = SteeringWheelPolicy.parseLogLine(
                "InputService: injectKeyCodeToSystem, keyCode: 88 isLongPress=true");
        check(t.onSignal(longPulse, SteeringWheelPolicy.Source.LOG, 100) != null,
                "explicit vendor long pulse is learnable");
        check(t.onSignal(longPulse, SteeringWheelPolicy.Source.LOG, 400) == null,
                "unknown-release long pulses have the original conservative five-second guard");
        check(t.onSignal(longPulse, SteeringWheelPolicy.Source.LOG, 5101) != null,
                "later vendor long pulse can be recognized again");
        t.clear();
        check(t.onSignal(std(SteeringWheelPolicy.UP, false), SteeringWheelPolicy.Source.STANDARD, 6000) == null,
                "session stop/restart clears old press state");
        System.out.println("SteeringWheelPolicyTest passed: " + checks + " checks");
    }
    private static SteeringWheelPolicy.Signal std(int phase, boolean longer) {
        return SteeringWheelPolicy.standard(87, phase, longer);
    }
    private static void check(boolean condition, String description) {
        checks++;
        if (!condition) throw new AssertionError(description);
    }
}
