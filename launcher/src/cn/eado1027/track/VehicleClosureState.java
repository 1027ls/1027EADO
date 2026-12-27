package cn.eado1027.track;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Tracks verified door and window areas plus the roof's last settled position. */
final class VehicleClosureState {
    static final String PREF = "door-open-detection-enabled";
    private static final int DOOR_POS = 0x16400b00;
    private static final int WINDOW_POS = 0x13400bc0;
    private static final int SUNROOF_STATUS = 0x21703451;
    private static final int DOOR_AREAS = 1 | 4 | 16 | 64;
    static final long REMINDER_MS = 3000L;

    static final class Reminder {
        private long lastAt = -1L;

        // Changes in the set of open doors must not restart the clock.
        long delay(String key, long now) {
            if (key == null) { lastAt = -1L; return -1L; }
            if (lastAt >= 0 && now < lastAt + REMINDER_MS) return lastAt + REMINDER_MS - now;
            lastAt = now;
            return 0L;
        }
    }

    static boolean doorEvent(String key) {
        return key != null && key.startsWith("door_");
    }

    // One phrase per period even when several doors are open.
    String reminder() {
        if (doorsOpen == 0) return null;
        if (Integer.bitCount(doorsOpen) == 1) return doorKey(doorsOpen);
        return "door_multiple_open";
    }
    private static final int WINDOW_AREAS = 16 | 64 | 256 | 1024;
    private static final int UNKNOWN = -1;

    private static final String NUMBER = "(0[xX][0-9a-fA-F]+|[0-9]+)(?![a-zA-Z0-9_])";
    private static final Pattern CALLBACK = Pattern.compile(
            "\\bon(Door|Window)InfoChange\\s+area\\s*=\\s*" + NUMBER + "\\s*,\\s*state\\s*=\\s*" + NUMBER);
    private static final Pattern PROPERTY = Pattern.compile(
            "\\b(?:PropId|mPropertyId|prop)\\s*[:=]\\s*" + NUMBER, Pattern.CASE_INSENSITIVE);
    private static final Pattern AREA = Pattern.compile(
            "\\b(?:AreaId|mAreaId|area)\\s*[:=]\\s*" + NUMBER, Pattern.CASE_INSENSITIVE);
    private static final Pattern STATUS = Pattern.compile(
            "\\b(?:mStatus|Status)\\s*[:=]\\s*([^\\s,}]+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern SCALAR = Pattern.compile(
            "\\b(?:Value|mValue)\\s*[:=]\\s*(?:\\[\\s*" + NUMBER + "\\s*\\]|" + NUMBER + ")",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern ROOF = Pattern.compile(
            "\\b(?:Value|mValue)\\s*[:=]\\s*\\[\\s*(\\d+)\\s*,\\s*(\\d+)\\s*,\\s*(\\d+)\\s*(?:,|\\])",
            Pattern.CASE_INSENSITIVE);

    private boolean doorsEnabled = true;
    private int doorsOpen;

    void setDoorDetection(boolean enabled) {
        doorsEnabled = enabled;
        if (!enabled) resetDoors();
    }
    private int windowsOpen;
    private boolean roofOpen;

    boolean isOpen(String key) {
        if (key == null) return false;
        switch (key) {
            case "door_front_left_open": return (doorsOpen & 1) != 0;
            case "door_front_right_open": return (doorsOpen & 4) != 0;
            case "door_rear_left_open": return (doorsOpen & 16) != 0;
            case "door_rear_right_open": return (doorsOpen & 64) != 0;
            case "door_multiple_open": return key.equals(reminder());
            case "window_open": return windowsOpen != 0;
            case "sunroof_open": return roofOpen;
            default: return false;
        }
    }

    void resetDoors() { doorsOpen = 0; }

    void reset() {
        doorsOpen = windowsOpen = 0;
        roofOpen = false;
    }

    String apply(String line) {
        if (line == null || (!doorsEnabled && line.contains("onDoorInfoChange"))) return null;
        Matcher callback = CALLBACK.matcher(line);
        if (callback.find()) {
            boolean door = callback.group(1).equals("Door");
            int area = number(callback.group(2));
            int value = number(callback.group(3));
            if (value == UNKNOWN) return null;
            return door ? updateDoor(area, value) : updateWindow(area, value);
        }
        int property = findNumber(PROPERTY, line);
        if (!doorsEnabled && property == DOOR_POS) return null;
        if (property != DOOR_POS && property != WINDOW_POS && property != SUNROOF_STATUS) return null;
        Matcher status = STATUS.matcher(line);
        if (status.find() && number(status.group(1)) != 0
                && !status.group(1).equalsIgnoreCase("AVAILABLE")) return null;
        if (property == SUNROOF_STATUS) return updateRoof(line);
        int area = findNumber(AREA, line);
        Matcher match = SCALAR.matcher(line);
        if (!match.find()) return null;
        int position = number(match.group(1) == null ? match.group(2) : match.group(1));
        if (position == UNKNOWN) return null;
        return property == DOOR_POS ? updateDoor(area, position) : updateWindow(area, position);
    }

    private String updateDoor(int area, int state) {
        // This head unit's DOOR_POS uses 1 for closed and 2 for open,
        // matching its onDoorInfoChange callback.
        if (!validArea(area, DOOR_AREAS) || (state != 1 && state != 2)) return null;
        boolean open = state == 2;
        boolean changed = open && (doorsOpen & area) == 0;
        doorsOpen = open ? doorsOpen | area : doorsOpen & ~area;
        return changed ? doorKey(area) : null;
    }

    private static String doorKey(int area) {
        switch (area) {
            case 1: return "door_front_left_open";
            case 4: return "door_front_right_open";
            case 16: return "door_rear_left_open";
            case 64: return "door_rear_right_open";
            default: return null;
        }
    }

    private String updateWindow(int area, int position) {
        if (!validArea(area, WINDOW_AREAS) || position < 0 || position > 100) return null;
        boolean open = position > 0;
        boolean changed = open && (windowsOpen & area) == 0;
        windowsOpen = open ? windowsOpen | area : windowsOpen & ~area;
        return changed ? "window_open" : null;
    }

    private String updateRoof(String line) {
        Matcher value = ROOF.matcher(line);
        if (!value.find()) return null;
        int motion = number(value.group(1));
        int position = number(value.group(2));
        if ((motion != 0 && motion != 1) || position == UNKNOWN || position > 100) return null;
        // A moving roof can already be open. Only a settled closed sample rearms
        // the notice, so intermediate positions do not repeat it.
        if (motion != 0 && position <= 2) return null;
        boolean open = position > 2;
        boolean changed = open && !roofOpen;
        roofOpen = open;
        return changed ? "sunroof_open" : null;
    }

    private static boolean validArea(int area, int availableAreas) {
        return area > 0 && Integer.bitCount(area) == 1 && (area & availableAreas) == area;
    }

    private static int findNumber(Pattern pattern, String line) {
        Matcher match = pattern.matcher(line);
        return match.find() ? number(match.group(1)) : UNKNOWN;
    }

    private static int number(String value) {
        try {
            boolean hex = value.startsWith("0x") || value.startsWith("0X");
            return hex ? Integer.parseInt(value.substring(2), 16) : Integer.parseInt(value);
        } catch (NumberFormatException invalid) {
            return UNKNOWN;
        }
    }
}
