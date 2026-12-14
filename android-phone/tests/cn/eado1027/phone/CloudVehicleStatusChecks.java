package cn.eado1027.phone;

import android.content.Context;
import java.io.IOException;
import org.json.JSONObject;

/** Response-ingestion checks only; no session, account data or transport. */
public final class CloudVehicleStatusChecks {
    private static int checks;
    private interface Checked { void run() throws Exception; }
    private static void check(boolean condition, String message) {
        checks++;
        if (!condition) throw new AssertionError(message);
    }
    private static void rejects(Checked operation, String message) throws Exception {
        checks++;
        try { operation.run(); }
        catch (IOException expected) { return; }
        throw new AssertionError(message);
    }
    public static void main(String[] args) throws Exception {
        checks = 0;
        rejects(() -> CloudVehicleClient.statusData(new JSONObject().put("code", 0).put("data", new JSONObject())),
                "empty data cannot replace the last reading as a successful refresh");
        rejects(() -> CloudVehicleClient.statusData(new JSONObject().put("code", 0).put("data", JSONObject.NULL)),
                "null data remains an error");
        rejects(() -> CloudVehicleClient.statusData(new JSONObject().put("code", 0)), "missing data remains an error");
        rejects(() -> CloudVehicleClient.statusData(new JSONObject().put("code", 500).put("data", new JSONObject().put("online", true))),
                "business failure cannot publish its data as a reading");
        JSONObject partial = CloudVehicleClient.statusData(new JSONObject().put("code", 0)
                .put("data", new JSONObject().put("remainingFuel", 0).put("isOnline", false)));
        check(partial.getInt("remainingFuel") == 0 && !partial.getBoolean("isOnline") && !partial.has("online"),
                "valid zero and explicit offline alias are preserved without invented fields");
        JSONObject old = CloudVehicleClient.statusData(new JSONObject().put("code", 0).put("data", new JSONObject()
                .put("terminalTime", "2020-01-01 00:00:00").put("lfTyrePressure", 230).put("rfTyrePressure", 240)
                .put("lrTyrePressure", 230).put("rrTyrePressure", 240)));
        check(old.length() == 5 && !old.has("online") && "2020-01-01 00:00:00".equals(old.getString("terminalTime")),
                "pressure availability and old timestamps never manufacture online or freshness");
        System.out.println(checks + " vehicle status ingestion checks passed");
    }
    public static String run(Context context) throws Exception {
        if (!"cn.eado1027.phone.offlinechecks".equals(context.getPackageName())) throw new AssertionError("isolated checks required");
        main(new String[0]);
        return checks + " vehicle status ingestion checks passed";
    }
}
