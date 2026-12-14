package cn.eado1027.track;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Narrow, offline steering-key parsing and press/deduplication decisions. */
public final class SteeringWheelPolicy {
    public enum Action { NONE, PREVIOUS, NEXT, PLAY_PAUSE, OPEN_NAVIGATION, SHOW_DESKTOP }
    public enum Source { STANDARD, LOG }
    public static final int PULSE = 0, DOWN = 1, UP = 2, CANCEL = 3;
    /** Android KEYCODE_DPAD_CENTER, not an inferred manufacturer key enum. */
    public static final String CENTER_OK_KEY = "23";

    // logcat --regex matches message text, not the tag. Filter only confirmed
    // key fields here, retain tags with -v brief, then verify source+fields below.
    // No unfiltered log stream or generic "key" / arbitrary-number fallback.
    public static final String LOGCAT_REGEX =
            "(key[Cc]ode|key_type)[ =:]+(KEYCODE_[A-Za-z0-9_]+|[0-9]+)"
            + "|vehicle hal event code: *[0-9]+|dealMcuKey: *[0-9]+";
    private static final Pattern KEY = Pattern.compile(
            "\\bkeycode\\s*[:=]\\s*(KEYCODE_[A-Z0-9_]+|[0-9]{1,5})(?![A-Z0-9_])",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern ACTION = Pattern.compile(
            "\\baction\\s*[:=]\\s*(ACTION_DOWN|ACTION_UP|0|1)(?![A-Z0-9_])",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern REPEAT = Pattern.compile(
            "\\brepeatcount\\s*[:=]\\s*([0-9]{1,8})(?![0-9])", Pattern.CASE_INSENSITIVE);
    private static final Pattern LONG = Pattern.compile(
            "\\bislongpress\\s*[:=]\\s*true\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern NUMBER = Pattern.compile("^\\s*([0-9]{1,5})(?![A-Za-z0-9_])");
    private static final Pattern DATA_GATHER = Pattern.compile(
            "\\bkey_type\\s*[:= ]\\s*([0-9]{1,5})(?![A-Za-z0-9_])");

    public static final class Signal {
        public final String keyId;
        public final int phase;
        public final boolean longPress;
        private Signal(String key, int phase, boolean longer) {
            keyId = key; this.phase = phase; longPress = longer;
        }
    }
    public static final class KeyStroke {
        public final String keyId;
        public final boolean longPress, reserved;
        public final Source source;
        public KeyStroke(String keyId, boolean longPress, Source source) {
            this.keyId = normalizeKey(keyId); this.longPress = longPress; this.source = source;
            reserved = isReserved(this.keyId);
        }
        public String label() { return keyLabel(keyId) + (longPress ? " · 长按" : " · 短按"); }
    }

    public static Signal standard(int keyCode, int phase, boolean longPress) {
        if (keyCode <= 0 || keyCode > 65535 || phase < PULSE || phase > CANCEL) return null;
        return new Signal(Integer.toString(keyCode), phase, longPress);
    }
    public static Signal parseLogLine(String original) {
        if (original == null || original.length() > 16384) return null;
        String line = original.replace('：', ':');
        boolean keyEvent = line.contains("onKeyEventKeyEvent") || line.contains("event=KeyEvent")
                || line.contains("event:KeyEvent");
        String value = null, vendor = "";
        if (keyEvent || (line.contains("Upgrade---InputImpl") && line.contains("onKeyEvent"))
                || line.contains("down=true,keycode=")) {
            Matcher key = KEY.matcher(line);
            while (key.find()) {
                String candidate = normalizeKey(key.group(1));
                if (candidate == null || (value != null && !normalizeKey(value).equals(candidate))) return null;
                value = key.group(1);
            }
            if (!keyEvent) vendor = line.contains("Upgrade---InputImpl") ? "UPGRADE" : "KEY";
        } else if (line.contains("InputService") && line.contains("injectKeyCodeToSystem, keyCode:")) {
            value = numberAfter(line, "injectKeyCodeToSystem, keyCode:");
            vendor = "INPUT";
        } else if (line.contains("CAR.INPUT") && line.contains("vehicle hal event code:")) {
            value = numberAfter(line, "vehicle hal event code:");
            vendor = "CAR_INPUT";
        } else if (line.contains("com.adayo.project.system.KeyManager") && line.contains("dealMcuKey:")) {
            value = numberAfter(line, "dealMcuKey:");
            vendor = "ADAYO";
        } else if (line.contains("DataGatherService")) {
            Matcher key = DATA_GATHER.matcher(line);
            if (key.find()) value = key.group(1);
            vendor = "DATA";
        }
        String id = normalizeKey(value);
        if (id == null) return null;
        // Numeric vendor enums are not proven Android keycodes. Keep them apart;
        // only a genuine KeyEvent/named KEYCODE alias has Android volume semantics.
        if (!vendor.isEmpty() && value.matches("[0-9]+")) id = "VENDOR_" + vendor + "_" + id;
        boolean longer = LONG.matcher(line).find();
        Matcher repeat = REPEAT.matcher(line);
        if (repeat.find()) {
            try { longer |= Long.parseLong(repeat.group(1)) > 0; }
            catch (NumberFormatException invalid) { return null; }
        }
        int phase = PULSE;
        // Only Android KeyEvent's action values have confirmed down/up meaning.
        // Vendor numeric events remain pulses, rather than inventing a key state.
        if (keyEvent) {
            Matcher action = ACTION.matcher(line);
            if (action.find()) {
                String a = action.group(1).toUpperCase(Locale.US);
                phase = a.equals("ACTION_DOWN") || a.equals("0") ? DOWN : UP;
            }
        }
        return new Signal(id, phase, longer);
    }
    private static String numberAfter(String line, String marker) {
        int start = line.indexOf(marker);
        if (start < 0) return null;
        Matcher number = NUMBER.matcher(line.substring(start + marker.length()));
        return number.find() ? number.group(1) : null;
    }
    public static String normalizeKey(String value) {
        if (value == null) return null;
        String key = value.trim().toUpperCase(Locale.US);
        if (key.matches("[0-9]{1,5}")) {
            int code = Integer.parseInt(key);
            return code > 0 && code <= 65535 ? Integer.toString(code) : null;
        }
        // qzm aliases plus independent, documented Android KeyEvent aliases.
        String[] names = {"VOLUME_UP", "VOLUME_DOWN", "MEDIA_NEXT", "MEDIA_PREVIOUS",
                "VOLUME_MUTE", "MUTE", "MEDIA_PLAY_PAUSE", "MEDIA_PLAY", "MEDIA_PAUSE",
                "HEADSETHOOK", "ASSIST", "VOICE_ASSIST", "DPAD_CENTER", "ENTER", "NUMPAD_ENTER"};
        int[] codes = {24, 25, 87, 88, 164, 91, 85, 126, 127, 79, 219, 231, 23, 66, 160};
        for (int i = 0; i < names.length; i++) if (key.equals("KEYCODE_" + names[i])) {
            return Integer.toString(codes[i]);
        }
        return key.matches("KEYCODE_[A-Z0-9_]{1,64}")
                || key.matches("VENDOR_(INPUT|CAR_INPUT|ADAYO|DATA|UPGRADE|KEY)_[0-9]{1,5}") ? key : null;
    }
    public static boolean isReserved(String key) {
        return "24".equals(key) || "25".equals(key) || "164".equals(key) || "91".equals(key);
    }
    /** Android UI confirmation keys need an additional foreground/focus guard.
     * Vendor numeric namespaces deliberately do not inherit Android meanings. */
    public static boolean isConfirmationKey(String key) {
        String normalized = normalizeKey(key);
        return "23".equals(normalized) || "66".equals(normalized) || "160".equals(normalized);
    }
    public static String keyLabel(String key) {
        if (CENTER_OK_KEY.equals(key)) return "中间 OK";
        if ("24".equals(key)) return "音量加";
        if ("25".equals(key)) return "音量减";
        if ("164".equals(key) || "91".equals(key)) return "静音";
        if ("87".equals(key)) return "下一首键";
        if ("88".equals(key)) return "上一首键";
        if ("85".equals(key) || "79".equals(key)) return "播放暂停键";
        if ("219".equals(key) || "231".equals(key)) return "语音键";
        if (key != null && key.startsWith("VENDOR_")) return "车机按键 " + key.substring(key.lastIndexOf('_') + 1);
        return "按键 " + (key == null ? "未知" : key);
    }

    /** One action per completed press; log pulses preserve their limited evidence. */
    public static final class Tracker {
        private static final class Held { long since; boolean longSent; }
        private static final class Sent { long at; Source source; }
        private final Map<String, Held> held = new HashMap<String, Held>();
        private final Map<String, Sent> sent = new HashMap<String, Sent>();
        private final Map<String, Sent> confirmedLong = new HashMap<String, Sent>();
        private final Map<String, Long> pulseLong = new HashMap<String, Long>();
        public KeyStroke onSignal(Signal signal, Source source, long now) {
            if (signal == null || source == null) return null;
            String id = source.name() + ":" + signal.keyId;
            Held state = held.get(id);
            if (state != null && (now < state.since || now - state.since > 10000)) {
                held.remove(id); state = null;
            }
            if (signal.phase == CANCEL) { held.remove(id); return null; }
            if (signal.phase == DOWN) {
                if (state == null) {
                    state = new Held(); state.since = now;
                    // A delayed second source can begin reporting only after the
                    // first source already confirmed (or even released) its long press.
                    Sent recentLong = confirmedLong.get(signal.keyId);
                    state.longSent = recentLong != null && recentLong.source != source
                            && now >= recentLong.at && now - recentLong.at <= 300;
                    held.put(id, state);
                }
                if (!signal.longPress || state.longSent) return null;
                state.longSent = true;
                Sent confirmed = new Sent(); confirmed.at = now; confirmed.source = source;
                confirmedLong.put(signal.keyId, confirmed);
                Source other = source == Source.STANDARD ? Source.LOG : Source.STANDARD;
                Held paired = held.get(other.name() + ":" + signal.keyId);
                if (paired != null && Math.abs(paired.since - state.since) <= 500) {
                    paired.longSent = true;
                }
                return new KeyStroke(signal.keyId, true, source);
            }
            if (signal.phase == UP) {
                held.remove(id);
                // An UP from a press begun before this desktop session is not a new click.
                if (state == null || state.longSent) return null;
                return new KeyStroke(signal.keyId, signal.longPress, source);
            }
            if (signal.longPress) {
                Long previous = pulseLong.get(id);
                if (previous != null && now >= previous && now - previous <= 5000) return null;
                pulseLong.put(id, now);
            }
            // If the window already sees this physical press, prefer its release.
            if (source == Source.LOG && held.containsKey(Source.STANDARD.name() + ":" + signal.keyId)) {
                return null;
            }
            return new KeyStroke(signal.keyId, signal.longPress, source);
        }
        public boolean allowDispatch(KeyStroke key, long now) {
            if (key == null || key.keyId == null || key.reserved) return false;
            String id = key.keyId + (key.longPress ? ":L" : ":S");
            Sent previous = sent.get(id);
            if (previous != null && now >= previous.at) {
                long gap = now - previous.at;
                if (previous.source != key.source && gap <= 300) return false;
                if (key.source == Source.LOG && previous.source == Source.LOG && gap <= 200) return false;
            }
            Sent next = new Sent(); next.at = now; next.source = key.source; sent.put(id, next);
            return true;
        }
        public void cancelPress(String key) {
            for (Source source : Source.values()) {
                held.remove(source.name() + ":" + key);
                pulseLong.remove(source.name() + ":" + key);
            }
            confirmedLong.remove(key);
        }
        public void clear() { held.clear(); sent.clear(); confirmedLong.clear(); pulseLong.clear(); }
    }
    private SteeringWheelPolicy() { }
}
