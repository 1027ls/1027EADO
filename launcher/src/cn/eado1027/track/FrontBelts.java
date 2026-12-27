package cn.eado1027.track;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Read-only front buckle warnings on the 2.4.0801 head unit. All times are elapsed ms. */
final class FrontBelts {
    static final String PREF = "front-belt-detection-enabled";
    // A stable speed can be reported only every 5 seconds. Never use GPS or
    // historical motion to arm a warning on a parked vehicle.
    private static final long SPEED_TIMEOUT = 6500L;
    private static final Pattern SPEED = Pattern.compile(
            "^I/Ps-Ver@230625\\([1-9][0-9]*\\): onPropertyChange: CarValue\\{PropId=0x11600207, "
            + "AreaId=0x0, Value=(-?[0-9]{1,6}(?:\\.[0-9]{1,9})?), Status=([0-9]), Timestamp=([1-9][0-9]{0,18})\\}$");
    static final int PROPERTY = 0x29403429;
    static final long PERIOD = 3000L;
    private static final long POWER_TIMEOUT = 8500L;
    private static final Pattern STORE = Pattern.compile(
            "^I/VehPropStore#2\\.4\\.0801\\(\\d+\\): R: prop: 0x29403429,\\s*"
            + "Value new:0x0*([01])\\(\\1\\),\\s*old:0x[0-9a-fA-F]+\\(\\d+\\),\\s*"
            + "are[ad]Id:0x0*([01])\\(\\2\\)\\s*$");
    private static final Pattern CALLBACK = Pattern.compile(
            "^I/Ps-Ver@230625\\(\\d+\\): onPropertyChange: CarValue\\{PropId=(?:0x29403429|692073513), "
            + "AreaId=(?:0x)?([01]), Value=([01]), Status=0, Timestamp=\\d+\\}\\s*$");

    private long power = -1, lastAlert = -1;
    private final long[] changed = {-1, -1};
    private final long[] seen = {-1, -1};
    private int open;
    private boolean moving;
    private long speedAt = -1, speedNs = -1;
    private static final String[] KEYS = {null, "belt_driver", "belt_passenger", "belt_both"};

    void clear() {
        power = lastAlert = -1;
        seen[0] = seen[1] = changed[0] = changed[1] = -1;
        open = 0;
        moving = false;
        speedAt = speedNs = -1;
    }

    // Seed only the latest state from a continuous, still powered session.
    // Never replay past alerts and never overwrite an initial read or a live change.
    void history(RearAssist.Report report, long now) {
        if (report.age < 0 || report.age > 180000 || now < report.age) return;
        observeAt(report, now - report.age);
    }

    boolean seed(FrontBelts history, long now) {
        if (history.power < 0 || now - history.power > POWER_TIMEOUT) return false;
        boolean changed = false;
        for (int seat=0; seat<2; seat++) {
            if (seen[seat] < 0 && history.seen[seat] >= 0)
                changed |= accept(seat,(history.open >> seat) & 1,history.seen[seat]);
        }
        return changed;
    }

    boolean observe(RearAssist.Report report, long now) {
        if (report.age < 0 || report.age > 3000 || now < report.age) return false;
        if (report.brief.contains("0x11600207")) {
            if (report.age > 1000 || report.brief.length() > 260) return false;
            Matcher m = SPEED.matcher(report.brief);
            if (!m.matches()) return false;
            try {
                return speed(Float.parseFloat(m.group(1)), Integer.parseInt(m.group(2)),
                        Long.parseLong(m.group(3)), now);
            } catch (NumberFormatException ignored) { return false; }
        }
        return observeAt(report, now - report.age);
    }

    private boolean inMotion(long now) {
        return moving && now >= speedAt && now - speedAt <= SPEED_TIMEOUT;
    }

    // The property reader and the log may report the same FYT bus sample.
    // Use the HAL timestamp once, even when the second copy arrives after a stop.
    boolean speed(float kmh, int status, long ns, long now) {
        long at = ns / 1000000L;
        if (ns <= 0 || ns <= speedNs || at > now || now - at > 1600L) return false;
        boolean wasMoving = inMotion(now);
        speedNs = ns;
        speedAt = at;
        float speed = Math.abs(kmh);
        moving = status == 0 && speed <= 300f && (speed >= 1.5f || (wasMoving && speed > 0.5f));
        return moving != wasMoving;
    }

    private boolean observeAt(RearAssist.Report report, long at) {
        String line = report.brief;
        if (line.contains("Current_PowerStatus")) {
            String mode = report.stockPower();
            if (mode == null || at < power) return false;
            if (!"ON".equals(mode)) { clear(); return true; }
            if (power >= 0 && at - power > POWER_TIMEOUT) clear();
            power = at;
            return true;
        }
        Matcher store = STORE.matcher(line);
        if (store.matches()) return accept(Integer.parseInt(store.group(2)), Integer.parseInt(store.group(1)), at);
        Matcher callback = CALLBACK.matcher(line);
        return callback.matches() && accept(Integer.parseInt(callback.group(1)), Integer.parseInt(callback.group(2)), at);
    }

    boolean accept(int area, int value, long at) {
        if (area < 0 || area > 1 || (value != 0 && value != 1) || at < 0 || at < seen[area]) return false;
        int bit = 1 << area;
        seen[area] = at;
        if (((open & bit) != 0) == (value == 1)) return false;
        open ^= bit;
        changed[area] = at;
        return true;
    }

    // A fast passenger-seat edge may be load chatter. A clear always wins immediately.
    private long readyAt(int area) {
        return changed[area] + (area == 0 ? 350L : 850L);
    }

    String current(long now) {
        if (!inMotion(now) || power < 0 || now < power || now - power > POWER_TIMEOUT) return null;
        int mask = 0;
        for (int i = 0; i < 2; i++)
            if ((open & (1 << i)) != 0 && now >= readyAt(i)) mask |= 1 << i;
        return KEYS[mask];
    }

    long delay(long now) {
        if (!inMotion(now) || power < 0 || now < power || now - power > POWER_TIMEOUT || open == 0) return -1;
        long due = Long.MAX_VALUE;
        for (int i = 0; i < 2; i++)
            if ((open & (1 << i)) != 0) due = Math.min(due, readyAt(i));
        // Coalesce simultaneous edges without letting repeated chatter delay the driver.
        if (open == 3 && Math.abs(changed[0] - changed[1]) < 350)
            due = Math.max(readyAt(0), readyAt(1));
        if (lastAlert >= 0) due = Math.max(due, lastAlert + PERIOD);
        // Cancel queued audio and the banner as soon as either signal expires.
        due = Math.min(due, Math.min(speedAt + SPEED_TIMEOUT, power + POWER_TIMEOUT) + 1);
        return Math.max(0L, due - now);
    }

    String take(long now) {
        if (delay(now) != 0) return null;
        String key = current(now);
        if (key != null) lastAlert = now;
        return key;
    }
}
