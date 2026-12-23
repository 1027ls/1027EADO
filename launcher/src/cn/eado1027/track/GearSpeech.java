package cn.eado1027.track;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Voice-only gear timeline. No input is allowed to issue a vehicle command here. */
final class GearSpeech {
    private static final long MAX_AGE_MS = 1000L;
    private static final Pattern STORE = Pattern.compile(
            "^I/VehPropStore#2\\.4\\.0801\\( *[1-9][0-9]*\\): R: prop: 0x11400400,\\s*"
            + "Value new:0x0*([01248])\\(\\1\\),\\s*old:0x[0-9a-fA-F]+\\([0-9]+\\),\\s*are[ad]Id:0x0\\(0\\)$");
    private static final Pattern SELECTOR = Pattern.compile(
            "^I/Ps-Ver@230625\\( *[1-9][0-9]*\\): onPropertyChange: CarValue\\{PropId=0x11400400, "
            + "AreaId=0x0, Value=([01248]), Status=0, Timestamp=([1-9][0-9]{0,18})\\}$");

    static final class Change {
        final String gear;
        final long observedAt, delayMs;
        Change(String gear, long now, long age) {
            this.gear = gear;
            observedAt = now - age;
            // A brief N is common while moving the selector through its gate.
            long settle = "N".equals(gear) ? 220L : 80L;
            delayMs = Math.max(0L, settle - age);
        }
    }

    private long lastAt = -1, lastPropertyNs;
    private String current, confirmed;
    private Change pending;
    private boolean poweredDown;

    synchronized void reset() {
        poweredDown = false;
        current = confirmed = null;
        pending = null;
        lastAt = -1;
        lastPropertyNs = 0;
    }

    synchronized String current() { return current; }

    private static String selection(int value) {
        switch (value) {
            case 1: return "N";
            case 2: return "R";
            case 4: return "P";
            case 8: return "D";
            case 0: return "UNAVAILABLE";
            default: return null;
        }
    }

    // Use elapsed time for ordering. The readers may deliver the same native line
    // in either order. Only the general reader can fall back to legacy brief format.
    synchronized Change observe(long now, RearAssist.Report input, boolean brief) {
        long age = input.age;
        if (input.stamp < 0) {
            if (!brief) return null;
            age = 0;
        }
        if (age < 0 || age > MAX_AGE_MS || age > now || now - age < lastAt) return null;
        if (input.stamp >= 0 && input.brief.contains("Current_PowerStatus")) {
            String power = input.stockPower();
            if (power != null) {
                if (poweredDown || !"ON".equals(power)) lastAt = now - age;
                poweredDown = !"ON".equals(power);
                if (poweredDown) {
                    pending = null;
                    current = confirmed = null;
                }
            }
            return null;
        }
        if (poweredDown) return null;
        String gear = input.stockGear();
        if (gear == null && input.stamp >= 0 && input.brief.startsWith("I/VehPropStore#")) {
            Matcher store = STORE.matcher(input.brief);
            if (!store.matches()) return null;
            gear = selection(store.group(1).charAt(0) - '0');
        }
        if (gear == null && input.stamp >= 0) {
            Matcher m = SELECTOR.matcher(input.brief);
            if (!m.matches()) return null;
            long ns;
            try { ns = Long.parseLong(m.group(2)); }
            catch (NumberFormatException invalid) { return null; }
            if (ns <= lastPropertyNs) return null;
            lastPropertyNs = ns;
            gear = selection(m.group(1).charAt(0) - '0');
        }
        return accept(gear, now, age);
    }

    private Change accept(String gear, long now, long age) {
        if (gear == null) return null;
        lastAt = now - age;
        if ("UNAVAILABLE".equals(gear)) {
            current = null;
            pending = null;
            return null;
        }
        current = gear;
        if (gear.equals(confirmed)) return null;
        boolean baseline = confirmed == null;
        confirmed = gear;
        pending = baseline ? null : new Change(gear, now, age);
        return pending;
    }

    synchronized boolean take(Change change, long now) {
        if (change == null || change != pending) return false;
        pending = null;
        return change.gear.equals(current) && now >= change.observedAt && now - change.observedAt <= MAX_AGE_MS;
    }
}
