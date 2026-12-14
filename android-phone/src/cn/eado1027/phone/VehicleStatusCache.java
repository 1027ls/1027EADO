package cn.eado1027.phone;

import android.util.AtomicFile;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.json.JSONException;
import org.json.JSONObject;

/** One private, non-backed-up real reading. It performs no authentication or transport. */
final class VehicleStatusCache {
    static final int MAX_BYTES = 64 * 1024;
    private final Object lock = new Object();
    private final AtomicFile file;
    private boolean loaded;
    private String scope = "";
    private JSONObject data;
    private long fetchedAt;

    VehicleStatusCache(File directory) { file = new AtomicFile(new File(directory, "cloud-vehicle-status.json")); }

    JSONObject read(String expectedScope) {
        synchronized (lock) {
            load();
            return matches(expectedScope) ? copy(data) : null;
        }
    }

    long fetchedAt(String expectedScope) {
        synchronized (lock) { load(); return matches(expectedScope) ? fetchedAt : 0; }
    }

    boolean save(String nextScope, JSONObject nextData, long time) {
        if (!validScope(nextScope) || nextData == null || nextData.length() == 0 || time <= 0) return false;
        synchronized (lock) {
            FileOutputStream output = null;
            try {
                JSONObject safe = new JSONObject(nextData.toString());
                JSONObject envelope = new JSONObject().put("version", 1).put("scope", nextScope)
                        .put("fetchedAt", time).put("data", safe);
                byte[] bytes = envelope.toString().getBytes(StandardCharsets.UTF_8);
                if (bytes.length > MAX_BYTES) return false;
                output = file.startWrite(); output.write(bytes); file.finishWrite(output); output = null;
                loaded = true; scope = nextScope; data = safe; fetchedAt = time;
                return true;
            } catch (IOException | JSONException invalid) {
                if (output != null) file.failWrite(output);
                return false;
            }
        }
    }

    void clear() {
        synchronized (lock) { file.delete(); loaded = true; scope = ""; data = null; fetchedAt = 0; }
    }

    private boolean matches(String expected) { return validScope(expected) && expected.equals(scope) && data != null; }
    private static boolean validScope(String value) { return value != null && value.matches("[0-9a-f]{64}"); }
    private static JSONObject copy(JSONObject value) {
        try { return value == null ? null : new JSONObject(value.toString()); }
        catch (JSONException invalid) { return null; }
    }
    private void load() {
        if (loaded) return;
        loaded = true;
        if (!file.getBaseFile().exists() && !new File(file.getBaseFile().getPath() + ".bak").exists()) return;
        try (FileInputStream input = file.openRead(); ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[4096]; int count;
            while ((count = input.read(buffer)) != -1) {
                if (bytes.size() + count > MAX_BYTES) throw new IOException("oversized cache");
                bytes.write(buffer, 0, count);
            }
            JSONObject envelope = new JSONObject(new String(bytes.toByteArray(), StandardCharsets.UTF_8));
            Object rawTime = envelope.opt("fetchedAt");
            JSONObject cached = envelope.optJSONObject("data");
            String cachedScope = envelope.optString("scope", "");
            if (envelope.optInt("version", -1) != 1 || !validScope(cachedScope) || !(rawTime instanceof Number)
                    || ((Number) rawTime).longValue() <= 0 || cached == null || cached.length() == 0)
                throw new IOException("invalid cache");
            scope = cachedScope; data = cached; fetchedAt = ((Number) rawTime).longValue();
        } catch (IOException | JSONException invalid) {
            scope = ""; data = null; fetchedAt = 0; file.delete();
        }
    }
}
