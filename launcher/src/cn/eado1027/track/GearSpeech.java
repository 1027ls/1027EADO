package cn.eado1027.track;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Voice-only gear timeline. Neither input is allowed to issue a vehicle command here. */
final class GearSpeech {
    private static final long MAX_AGE_MS = 1000L;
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

    synchronized void reset() {
        current = confirmed = null;
        pending = null;
        lastAt = -1;
        lastPropertyNs = 0;
    }

    synchronized String current() { return current; }

    // Use elapsed time for ordering. The two readers may deliver the same native line
    // in either order. Only the general reader can fall back to legacy brief format.
    synchronized Change observe(long now, RearAssist.Report input, boolean brief) {
        long age = input.age;
        if (input.stamp < 0) {
            if (!brief) return null;
            age = 0;
        }
        if (age < 0 || age > MAX_AGE_MS || age > now || now - age < lastAt) return null;
        String gear = input.stockGear();
        if (gear == null && input.stamp >= 0) {
            Matcher m = SELECTOR.matcher(input.brief);
            if (!m.matches()) return null;
            long ns;
            try { ns = Long.parseLong(m.group(2)); }
            catch (NumberFormatException invalid) { return null; }
            if (ns <= lastPropertyNs) return null;
            lastPropertyNs = ns;
            // The values below are from the stock GEAR_SELECTION callback only.
            switch (m.group(1)) {
                case "1": gear = "N"; break;
                case "2": gear = "R"; break;
                case "4": gear = "P"; break;
                case "8": gear = "D"; break;
                default: gear = "UNAVAILABLE";
            }
        }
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
