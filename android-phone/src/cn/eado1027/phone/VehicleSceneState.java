package cn.eado1027.phone;

import java.util.Locale;
import org.json.JSONException;
import org.json.JSONObject;

/** Pure, credential-free projection of an actual vehicle response for the local 3D scene. */
public final class VehicleSceneState {
    private VehicleSceneState() { }

    /**
     * Unknown fields are explicit JSON null, never a manufactured closed/off value.
     * The caller owns vehicle/account scope and decides whether this snapshot is stale.
     */
    public static JSONObject fromStatus(JSONObject status, boolean stale) {
        JSONObject result = new JSONObject(), doors = new JSONObject(), windows = new JSONObject(), tires = new JSONObject();
        put(result, "reportedAt", reportedAt(status));
        put(result, "stale", stale);
        put(result, "locked", locked(status));
        put(result, "engineOn", engineOn(status, stale));

        // The supported vehicle contract accepts only explicit
        // 0/1 (or true/false) is supported: 1=open and 0=closed. No enum 2 guess.
        put(doors, "fl", bit(value(status, "leftFrontDoor"), true));
        put(doors, "fr", bit(value(status, "rightFrontDoor"), true));
        put(doors, "rl", bit(value(status, "leftRearDoor"), true));
        put(doors, "rr", bit(value(status, "rightRearDoor"), true));
        put(doors, "trunk", bit(value(status, "trunk"), true));
        // "diverWindow" is the actual service spelling used by the vehicle
        // model mapping. A fractional value is not documented as an open percentage.
        put(windows, "fl", opening(status, "diverWindow"));
        put(windows, "fr", opening(status, "passengerWindow"));
        put(windows, "rl", opening(status, "leftRearWindow"));
        put(windows, "rr", opening(status, "rightRearWindow"));
        put(windows, "roof", opening(status, "sunroof"));

        // These supported short/long pressure aliases use kPa. Missing,
        // zero, sentinel values and bar-like numbers do not establish a pressure.
        put(tires, "fl", pressure(status, "lfTyrePressure", "leftFrontTyrePressure"));
        put(tires, "fr", pressure(status, "rfTyrePressure", "rightFrontTyrePressure"));
        put(tires, "rl", pressure(status, "lrTyrePressure", "leftRearTyrePressure"));
        put(tires, "rr", pressure(status, "rrTyrePressure", "rightRearTyrePressure"));
        put(result, "doors", doors);
        put(result, "windows", windows);
        put(result, "tires", tires);
        return result;
    }

    /** Explicit service connectivity only; HTTP success/time freshness is separate evidence. */
    public static Boolean online(JSONObject status) {
        Boolean first = bit(value(status, "online"), true);
        return first != null ? first : bit(value(status, "isOnline"), true);
    }

    private static Boolean locked(JSONObject status) {
        boolean missing = false;
        // The four supported lock enums use 0=locked,
        // 1=unlocked. These are not the door-open booleans or an aggregate flag.
        for (String key : new String[]{"driverDoorLock", "passengerDoorLock", "leftRearDoorLock", "rightRearDoorLock"}) {
            Boolean unlocked = bit(value(status, key), false);
            if (Boolean.TRUE.equals(unlocked)) return Boolean.FALSE;
            if (unlocked == null) missing = true;
        }
        return missing ? null : Boolean.TRUE;
    }

    private static Boolean engineOn(JSONObject status, boolean stale) {
        // engineStatus=2 can mean electrical power only. Use actual RPM instead;
        // 60000+ (notably 65535) is unavailable. Never infer from battery voltage.
        if (stale || !Boolean.TRUE.equals(online(status))) return null;
        Double rpm = number(value(status, "engineSpeed"));
        return rpm == null || rpm < 0 || rpm >= 60000 ? null : rpm > 0;
    }

    private static Integer opening(JSONObject status, String key) {
        Boolean open = bit(value(status, key), true);
        return open == null ? null : open ? 1 : 0;
    }

    private static Double pressure(JSONObject status, String first, String second) {
        for (String key : new String[]{first, second}) {
            Double pressure = number(value(status, key));
            if (pressure != null && pressure >= 10 && pressure <= 600) return pressure;
        }
        return null;
    }

    private static String reportedAt(JSONObject status) {
        Object raw = value(status, "terminalTime");
        if (!(raw instanceof String)) return "";
        String time = ((String) raw).trim();
        return time.length() > 80 || "null".equalsIgnoreCase(time) || "--".equals(time) ? "" : time;
    }

    private static Boolean bit(Object raw, boolean allowBoolean) {
        if (raw instanceof Boolean) return allowBoolean ? (Boolean) raw : null;
        if (raw instanceof Number) {
            double value = ((Number) raw).doubleValue();
            return value == 0 ? Boolean.FALSE : value == 1 ? Boolean.TRUE : null;
        }
        if (raw instanceof String) {
            String value = ((String) raw).trim().toLowerCase(Locale.ROOT);
            if ("0".equals(value) || allowBoolean && "false".equals(value)) return Boolean.FALSE;
            if ("1".equals(value) || allowBoolean && "true".equals(value)) return Boolean.TRUE;
        }
        return null;
    }

    private static Double number(Object raw) {
        if (raw == null || raw instanceof Boolean) return null;
        try {
            double value = raw instanceof Number ? ((Number) raw).doubleValue()
                    : raw instanceof String ? Double.parseDouble(((String) raw).trim()) : Double.NaN;
            return Double.isFinite(value) ? value : null;
        } catch (NumberFormatException invalid) { return null; }
    }

    private static Object value(JSONObject status, String key) {
        if (status == null) return null;
        Object raw = status.opt(key);
        return raw == JSONObject.NULL ? null : raw;
    }

    private static void put(JSONObject object, String key, Object value) {
        try { object.put(key, value == null ? JSONObject.NULL : value); }
        catch (JSONException impossible) { throw new IllegalStateException("Invalid scene projection", impossible); }
    }
}
