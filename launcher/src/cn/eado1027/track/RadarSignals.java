package cn.eado1027.track;

import java.util.Arrays;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** D only. A changing sector isn't a distance, a lane, or an identified vehicle. */
final class RadarSignals {
    static final String MOVING_PREF = "drive-radar-moving", STOPPED_PREF = "drive-radar-stopped";
    static final String EVENT = "radar_drive";
    static final String LOG_PREF = "drive-radar-log";
    interface Recorder { void record(String kind, long timestampNs, String value); }
    private final Recorder recorder;
    RadarSignals() { this(null); }
    RadarSignals(Recorder recorder) { this.recorder = recorder; }

    private void trace(String kind, long ns, String value) {
        if (recorder != null) recorder.record(kind, ns, value);
    }
    static final long PROMPT_MS = 1300L;
    // Measured heartbeat periods are about 6 s (gear), 2 s (power), and 5 s (speed).
    private static final long GEAR_MS = 8500L, POWER_MS = 5000L, SPEED_MS = 6500L;
    // On this head unit some log heartbeats were 18.01 s / 10.05 s apart.
    // Allow a gap in the subscription only. The shorter limits still gate all prompts.
    private static final long GEAR_HOLD_MS = 21000L, POWER_HOLD_MS = 13000L;
    private static final long CONFIRM_MS = 900L, QUIET_MS = 4000L;
    private static final Pattern PROPERTY = Pattern.compile(
            "^I/Ps-Ver@230625\\( *[1-9][0-9]*\\): onPropertyChange: CarValue\\{PropId=0x"
            + "(11400400|11600207|21703406|21410[fF][dD]1), AreaId=0x0, Value="
            + "([0-9.]{1,18}|\\[[0-9, -]{1,160}\\]), Status=0, Timestamp=([0-9]{1,19})\\}$");

    private static final class Channel {
        long lastNs, at = -1;
        int[] values;
        int mask;
        void clear() { at = -1; values = null; mask = 0; }
    }

    private final Channel parking = new Channel(), sectors = new Channel();
    private long powerAt = -1, gearAt = -1, enteredAt = -1, speedAt = -1;
    private long anchorNs, anchorAt, promptAt = -1, lastChange = -1;
    private boolean moving;
    private Channel source;

    private static boolean fresh(long now, long time, long limit) {
        return time >= 0 && now >= time && now-time <= limit;
    }

    synchronized boolean active(long now) {
        return fresh(now, powerAt, POWER_MS) && fresh(now, gearAt, GEAR_MS);
    }

    synchronized boolean monitoring(long now) {
        return fresh(now, powerAt, POWER_HOLD_MS) && fresh(now, gearAt, GEAR_HOLD_MS);
    }

    synchronized void reset() {
        leaveDrive();
        powerAt = -1;
        parking.lastNs = sectors.lastNs = 0;
    }

    private void leaveDrive() {
        if (enteredAt >= 0) trace("D_END", 0, "");
        gearAt = enteredAt = lastChange = -1;
        clearSamples();
    }

    private void clearSamples() {
        speedAt = -1;
        anchorNs = 0;
        parking.clear();
        sectors.clear();
        cancel();
    }

    synchronized void cancel() {
        source = null;
        promptAt = -1;
        parking.mask = sectors.mask = 0;
    }

    synchronized void state(long now, long age, CarState.Update update) {
        if (update == null) return;
        if (update.powerReport && update.after.power != CarState.Power.ON) { reset(); return; }
        if (update.stockGearReport && !"D".equals(update.after.gear)) { leaveDrive(); return; }
        if (age < 0 || age > 1000 || age > now) return;
        boolean recovering = enteredAt >= 0 && !active(now);
        if (powerAt >= 0 && !fresh(now, powerAt, POWER_HOLD_MS)) reset();
        if (update.powerReport) powerAt = now-age;
        if (update.stockGearReport) {
            if (!fresh(now, gearAt, GEAR_HOLD_MS)) {
                leaveDrive();
                enteredAt = now-age;
                trace("D_BEGIN", 0, "");
                recovering = false;
            }
            gearAt = now-age;
        }
        if (recovering && active(now)) {
            // Keep the connection but require a fresh speed and a new pair after a gap.
            clearSamples();
            enteredAt = now-age;
            trace("D_RESUME", 0, "");
        }
    }

    static boolean handles(String line) {
        return line.startsWith("I/Ps-Ver@230625(") && (line.contains("0x21703406")
                || line.contains("0x21410fd1") || line.contains("0x21410FD1")
                || line.contains("0x11400400") || line.contains("0x11600207"));
    }

    // Establish the HAL time base with a fresh system property event. Cached callback
    // timestamps are never replaced with receipt time, even on a fresh subscription.
    synchronized boolean log(long now, long age, String line) {
        if (age < 0 || age > 1000 || age > now || !monitoring(now)) return false;
        Matcher m = PROPERTY.matcher(line);
        if (!m.matches()) return false;
        try {
            String id = m.group(1), value = m.group(2);
            long ns = Long.parseLong(m.group(3));
            if (ns <= anchorNs || now-age < enteredAt) return false;
            if ("11400400".equals(id) && !"8".equals(value)) {
                leaveDrive();
                return false;
            }
            if (!active(now)) return false;
            if ("11400400".equals(id)) {
                trace("D_GEAR", ns, "8");
                anchorNs = ns;
                anchorAt = now-age;
                return false;
            }
            if ("11600207".equals(id)) {
                double speed = Double.parseDouble(value);
                if (!(speed >= 0 && speed < 300)) { speedAt = -1; cancel(); return false; }
                if (moving != (speed > 0) || !fresh(now, speedAt, SPEED_MS)) cancel();
                anchorNs = ns;
                anchorAt = speedAt = now-age;
                trace("SPEED_RAW", ns, value);
                moving = speed > 0;
                return false;
            }
            boolean eight = "21703406".equals(id);
            if (!value.startsWith("[")) return false;
            String[] tokens = value.substring(1, value.length()-1).split(",", -1);
            if (tokens.length != (eight ? 8 : 16)) return false;
            int[] values = new int[tokens.length];
            for (int i=0; i<values.length; i++) {
                values[i] = eight ? Byte.parseByte(tokens[i].trim()) & 255 : Integer.parseInt(tokens[i].trim());
            }
            trace(eight ? "LOG_8" : "LOG_16", ns, value);
            return accept(now, ns, values, eight ? parking : sectors);
        } catch (NumberFormatException invalid) { return false; }
    }

    synchronized boolean onSectors(long now, long ns, int[] values) {
        if (!active(now) || values == null || values.length != 16) return false;
        if (recorder != null) trace("PROPERTY_16", ns, Arrays.toString(values));
        return accept(now, ns, values, sectors);
    }

    private boolean accept(long now, long ns, int[] values, Channel channel) {
        if (anchorNs == 0 || ns <= channel.lastNs || ns <= anchorNs || now < anchorAt) return false;
        long delay = now - anchorAt - (ns - anchorNs) / 1000000L;
        if (delay < -250 || delay > 1000) return false;
        int mask = 0;
        for (int i=0; i<values.length; i++) {
            int v = values[i];
            if (v < 0 || v > 255) return false;
            // Only positions 1..3 changed in the eight-byte parking stream.
            // Ignore observed baseline codes. No conversion to metres or direction.
            if (channel == parking && (i < 1 || i > 3 || (i != 1 && v > 127))) continue;
            if (v == 0 || v == 127 || v == 255 || (channel == sectors && v == 15)) continue;
            mask |= 1 << i;
        }
        channel.lastNs = ns;
        if (Arrays.equals(channel.values, values)) return false;
        boolean confirmed = false;
        if (channel.values != null && fresh(now, channel.at, CONFIRM_MS)) {
            for (int i=0; i<values.length; i++) {
                if ((channel.mask & mask & (1 << i)) != 0 && values[i] != channel.values[i]) {
                    confirmed = true;
                    break;
                }
            }
        }
        channel.values = values.clone();
        channel.at = now;
        // Discard the transition tail and avoid carrying a candidate across speed modes.
        // A sample acquired just after leaving R can reach the listener more than a
        // second after the shift. Gate on acquisition time as well as delivery time.
        channel.mask = now-enteredAt-Math.max(0L, delay) >= 1000 && fresh(now, speedAt, SPEED_MS) ? mask : 0;
        if (channel.mask == 0) {
            if (source == channel) cancel();
            return false;
        }
        boolean quiet = !fresh(now, lastChange, QUIET_MS);
        if (!confirmed && quiet) return false;
        lastChange = now;
        if (!quiet) return false;
        source = channel;
        promptAt = now;
        trace("CONFIRMED", ns, Integer.toString(values.length));
        return true;
    }

    synchronized boolean current(long now, boolean drive, boolean stopped) {
        return active(now) && fresh(now, speedAt, SPEED_MS) && fresh(now, promptAt, PROMPT_MS)
                && (moving ? drive : stopped);
    }

    synchronized String status(long now) {
        if (!active(now)) return "等待 D 挡信号";
        String mode = !fresh(now, speedAt, SPEED_MS) ? "等待车速" : moving ? "行驶中" : "静止";
        Channel last = parking.at >= sectors.at ? parking : sectors;
        if (last.at < 0) return mode + " · 暂无新的雷达数据";
        String type = last == parking ? "泊车雷达" : "16 区雷达";
        if (now-last.at > 2000) return mode + " · " + type + "上次变化于 " + (now-last.at)/1000 + " 秒前";
        return mode + " · " + type + (last.mask == 0 ? "已更新" : "信号变化");
    }
}
