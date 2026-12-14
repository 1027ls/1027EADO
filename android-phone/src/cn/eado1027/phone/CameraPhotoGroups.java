package cn.eado1027.phone;

import java.text.ParsePosition;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Stable presentation order based on real photo timestamps, not task/file IDs. */
final class CameraPhotoGroups {
    private static final Object FETCH_LOCK = new Object();
    interface ReadGuard { void check() throws IOException; }
    private CameraPhotoGroups() { }
    /** A list replaces the client's private image handles; serialize readers across screens. */
    static JSONArray read(CloudVehicleClient client, ReadGuard guard) throws IOException {
        synchronized (FETCH_LOCK) { guard.check(); return client.cameraPhotos(); }
    }
    static long time(String raw) {
        if (raw == null || raw.length() > 80) return -1;
        String value = raw.trim();
        if (value.matches("\\d{4}-\\d{2}-\\d{2}[ T]\\d{2}:\\d{2}:\\d{2}\\.\\d{1,9}")) value = value.substring(0, 19);
        if (!value.matches("\\d{4}-\\d{2}-\\d{2}[ T]\\d{2}:\\d{2}:\\d{2}")) return -1;
        SimpleDateFormat format = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT);
        format.setTimeZone(TimeZone.getTimeZone("Asia/Shanghai")); format.setLenient(false);
        value = value.replace('T', ' ');
        ParsePosition position = new ParsePosition(0); Date date = format.parse(value, position);
        return date != null && position.getIndex() == value.length() ? date.getTime() : -1;
    }
    static JSONArray sorted(JSONArray source) {
        List<JSONObject> groups = new ArrayList<>();
        if (source != null) for (int i = 0; i < source.length(); i++) {
            JSONObject item = source.optJSONObject(i);
            if (item != null) try { groups.add(new JSONObject(item.toString())); } catch (JSONException ignored) { }
        }
        Collections.sort(groups, (left, right) -> Long.compare(time(right.optString("time", "")), time(left.optString("time", ""))));
        JSONArray result = new JSONArray(); for (JSONObject group : groups) result.put(group);
        return result;
    }
    static JSONObject latest(JSONArray source) { return sorted(source).optJSONObject(0); }
    static String direction(JSONObject item) {
        String label = item.optString("directionLabel", "").trim();
        if (!label.isEmpty() && label.length() <= 12) return label;
        switch (item.optString("dir", "")) {
            case "F": return "前方"; case "D": return "左侧";
            case "R": return "后方"; case "P": return "右侧";
            default: return "其他视角";
        }
    }
}
