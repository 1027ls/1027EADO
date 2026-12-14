package cn.eado1027.phone;

import android.content.Context;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONObject;

/** A local draft only. Saving a target never sends a vehicle command. */
final class AirTargetStore {
    static final int MIN = 16, MAX = 32, DEFAULT = 24;
    private static final String PREFERENCES = "cloud-air-target-v1";

    private AirTargetStore() { }

    /** Stable across token refreshes; keeps the existing account/vehicle draft keys. */
    static String scope(JSONObject session) {
        String account = identity(session, "phone"), car = identity(session, "carId");
        if (account.isEmpty() || car.isEmpty()) return "";
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(
                    (account + "\n" + car).getBytes(StandardCharsets.UTF_8));
            StringBuilder result = new StringBuilder(64);
            for (byte item : digest) result.append(String.format(Locale.ROOT, "%02x", item & 255));
            return result.toString();
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 unavailable", impossible);
        }
    }

    static int load(Context context, JSONObject session) {
        String currentScope = scope(session);
        if (currentScope.isEmpty()) return DEFAULT;
        try {
            int value = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
                    .getInt("target." + currentScope, DEFAULT);
            return value >= MIN && value <= MAX ? value : DEFAULT;
        } catch (ClassCastException invalidStoredValue) {
            return DEFAULT;
        }
    }

    /** Caller passes a fresh session snapshot before committing an open chooser's draft. */
    static boolean save(Context context, JSONObject session, String expectedScope, int target) {
        if (target < MIN || target > MAX) return false;
        String currentScope = scope(session);
        if (currentScope.isEmpty() || !currentScope.equals(expectedScope)) return false;
        context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).edit()
                .putInt("target." + currentScope, target).apply();
        return true;
    }

    private static String identity(JSONObject session, String key) {
        if (session == null) return "";
        Object value = session.opt(key);
        if (value == null || value == JSONObject.NULL || value instanceof JSONObject || value instanceof JSONArray) return "";
        String text = String.valueOf(value).trim();
        return text.isEmpty() || "null".equalsIgnoreCase(text) || "--".equals(text) ? "" : text;
    }
}
