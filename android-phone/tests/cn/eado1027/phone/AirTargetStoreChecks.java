package cn.eado1027.phone;

import android.content.Context;
import android.content.SharedPreferences;
import java.util.Map;
import org.json.JSONObject;

/** Synthetic accounts in the isolated test package only; no client or network access. */
public final class AirTargetStoreChecks {
    private static final String FIRST_SCOPE = "fea3d4a25136624a7884f94a10793b134e01a5fd9a0b114254f83af3b7d6f8bf";
    private static int checks;

    private static void check(boolean condition, String message) {
        checks++;
        if (!condition) throw new AssertionError(message);
    }

    private static JSONObject session(String phone, String car) throws Exception {
        return new JSONObject().put("phone", phone).put("carId", car);
    }

    public static void main(String[] args) throws Exception {
        checks = 0;
        JSONObject first = session("13800000000", "offline-car-a");
        check(FIRST_SCOPE.equals(AirTargetStore.scope(first)), "legacy newline-delimited SHA-256 key preserved");
        check(!FIRST_SCOPE.equals(AirTargetStore.scope(session("13900000000", "offline-car-a"))), "accounts have separate scopes");
        check(!FIRST_SCOPE.equals(AirTargetStore.scope(session("13800000000", "offline-car-b"))), "vehicles have separate scopes");
        first.put("access_token", "synthetic-token-one");
        String beforeRefresh = AirTargetStore.scope(first);
        first.put("access_token", "synthetic-token-two").put("refresh_token", "synthetic-refresh");
        check(beforeRefresh.equals(AirTargetStore.scope(first)), "credential refresh cannot change draft identity");
        check(FIRST_SCOPE.equals(AirTargetStore.scope(session(" 13800000000 ", " offline-car-a "))), "existing trimmed identity behavior preserved");
        check(AirTargetStore.scope(null).isEmpty() && AirTargetStore.scope(new JSONObject()).isEmpty(), "missing session has no draft scope");
        check(AirTargetStore.scope(session("13800000000", "--")).isEmpty()
                && AirTargetStore.scope(session("null", "offline-car-a")).isEmpty(), "legacy placeholder identities have no scope");
        check(AirTargetStore.load(null, new JSONObject()) == 24, "missing scope defaults without preferences access");
        check(!AirTargetStore.save(null, first, FIRST_SCOPE, 15)
                && !AirTargetStore.save(null, first, FIRST_SCOPE, 33), "invalid target rejected before preferences access");
        check(!AirTargetStore.save(null, session("13900000000", "offline-car-a"), FIRST_SCOPE, 24)
                && !AirTargetStore.save(null, session("13800000000", "offline-car-b"), FIRST_SCOPE, 24), "stale account or vehicle chooser cannot save");
        check(!AirTargetStore.save(null, first, null, 24)
                && !AirTargetStore.save(null, new JSONObject(), "", 24), "missing expected or current scope cannot save");
        System.out.println(checks + " air target store pure checks passed");
    }

    public static String run(Context context) throws Exception {
        if (!"cn.eado1027.phone.offlinechecks".equals(context.getPackageName()))
            throw new AssertionError("isolated air target checks required");
        main(new String[0]);
        JSONObject first = session("13800000000", "offline-car-a");
        JSONObject otherAccount = session("13900000000", "offline-car-a");
        JSONObject otherCar = session("13800000000", "offline-car-b");
        String[] keys = {"target." + FIRST_SCOPE, "target." + AirTargetStore.scope(otherAccount), "target." + AirTargetStore.scope(otherCar)};
        SharedPreferences preferences = context.getSharedPreferences("cloud-air-target-v1", Context.MODE_PRIVATE);
        Map<String, ?> previous = preferences.getAll();
        try {
            SharedPreferences.Editor clear = preferences.edit();
            for (String key : keys) clear.remove(key);
            check(clear.commit(), "isolated draft fixture reset");
            // Written through the old preference name/key, then read through the extracted store.
            check(preferences.edit().putInt("target." + FIRST_SCOPE, 27).commit(), "legacy fixture committed");
            check(AirTargetStore.load(context, first) == 27, "existing Cloud draft is read without migration or reset");
            check(AirTargetStore.load(context, otherAccount) == 24 && AirTargetStore.load(context, otherCar) == 24,
                    "existing target never leaks into another account or vehicle");
            check(AirTargetStore.save(context, first, FIRST_SCOPE, 16) && AirTargetStore.load(context, first) == 16, "minimum target saved");
            check(AirTargetStore.save(context, otherAccount, AirTargetStore.scope(otherAccount), 32)
                    && AirTargetStore.load(context, otherAccount) == 32, "maximum target saved for other account");
            check(AirTargetStore.save(context, otherCar, AirTargetStore.scope(otherCar), 29)
                    && AirTargetStore.load(context, otherCar) == 29 && AirTargetStore.load(context, first) == 16,
                    "all three drafts remain independently readable");
            check(!AirTargetStore.save(context, first, FIRST_SCOPE, 33) && AirTargetStore.load(context, first) == 16,
                    "out-of-range save leaves valid draft unchanged");
            check(!AirTargetStore.save(context, otherCar, FIRST_SCOPE, 20) && AirTargetStore.load(context, otherCar) == 29,
                    "stale expected scope cannot overwrite new vehicle draft");
            check(preferences.edit().putInt(keys[0], 99).commit() && AirTargetStore.load(context, first) == 24,
                    "invalid legacy integer falls back to default");
            check(preferences.edit().putString(keys[0], "not-an-integer").commit() && AirTargetStore.load(context, first) == 24,
                    "malformed legacy preference cannot crash the card");
        } finally {
            SharedPreferences.Editor restore = preferences.edit();
            for (String key : keys) {
                restore.remove(key);
                Object old = previous.get(key);
                if (old instanceof Integer) restore.putInt(key, (Integer) old);
                else if (old instanceof String) restore.putString(key, (String) old);
                else if (old instanceof Long) restore.putLong(key, (Long) old);
                else if (old instanceof Float) restore.putFloat(key, (Float) old);
                else if (old instanceof Boolean) restore.putBoolean(key, (Boolean) old);
            }
            if (!restore.commit()) throw new AssertionError("isolated draft fixture cleanup failed");
        }
        return checks + " air target store checks passed";
    }
}
