package cn.eado1027.phone;

import org.json.JSONArray;
import org.json.JSONObject;

/** Synthetic timestamps and request tickets only. No transport or capture commands. */
public final class CameraPhotoGroupsChecks {
    private static int checks;
    private static void check(boolean condition, String message) {
        checks++;
        if (!condition) throw new AssertionError(message);
    }
    private static JSONObject group(String id, String time) throws Exception {
        return new JSONObject().put("groupId", id).put("time", time).put("items", new JSONArray()
                .put(new JSONObject().put("dir", "F").put("mediaHandle", "").put("imageAvailable", false)));
    }
    public static String run() throws Exception {
        checks = 0;
        JSONArray input = new JSONArray().put(group("high-file-id", "2026-12-07 23:59:59"))
                .put(group("invalid", "2026-02-30 10:00:00"))
                .put(group("latest", "2026-12-08 00:00:01.0"))
                .put(group("tie", "2026-12-08T00:00:01"))
                .put(group("missing", ""));
        JSONArray sorted = CameraPhotoGroups.sorted(input);
        check("latest".equals(sorted.getJSONObject(0).getString("groupId")), "latest uses the timestamp, never server array order or file ID");
        check("tie".equals(sorted.getJSONObject(1).getString("groupId")), "equal real times retain stable server order");
        check("high-file-id".equals(sorted.getJSONObject(2).getString("groupId")), "cross-day order is chronological");
        check("invalid".equals(sorted.getJSONObject(3).getString("groupId")) && "missing".equals(sorted.getJSONObject(4).getString("groupId")),
                "unknown or invalid dates remain after known dates in stable order");
        check(CameraPhotoGroups.time("2026-02-30 10:00:00") < 0 && CameraPhotoGroups.time("2026-12-08 11:00:00&token=x") < 0,
                "invalid calendar dates and suffixes do not become real times");
        check(CameraPhotoGroups.time("2024-02-29 10:00:00") >= 0 && CameraPhotoGroups.time("2026-02-29 10:00:00") < 0,
                "strict leap-year parsing");
        input.getJSONObject(2).getJSONArray("items").getJSONObject(0).put("dir", "P");
        check("F".equals(sorted.getJSONObject(0).getJSONArray("items").getJSONObject(0).getString("dir")), "presentation copies isolate nested data");
        check(CameraPhotoGroups.latest(new JSONArray()) == null, "no photos stays empty instead of a synthetic capture");
        check("左侧".equals(CameraPhotoGroups.direction(new JSONObject().put("dir", "D"))), "existing OEM direction semantics preserved");
        CameraPreviewRequest gate = new CameraPreviewRequest();
        CameraPreviewRequest.Ticket a = gate.begin("account-car-a", 1);
        check(a != null && gate.current(a) && gate.begin("account-car-a", 1) == null, "one in-flight job across repeated page renders");
        gate.cancel();
        check(!gate.current(a) && gate.begin("account-car-b", 2) == null, "cancellation drops delivery without permitting a duplicate live request");
        gate.finish(a); CameraPreviewRequest.Ticket b = gate.begin("account-car-b", 2);
        check(b != null && gate.current(b) && !gate.current(a) && b.generation == 2, "next scope can start only after the previous job actually finishes");
        gate.finish(a);
        check(gate.begin("account-car-c", 3) == null && gate.current(b), "late finish cannot release a newer active job");
        gate.finish(b);
        check(gate.current(b), "already queued result remains deliverable until cancelled or superseded");
        CameraPreviewRequest.Ticket c = gate.begin("account-car-c", 3);
        check(c != null && gate.current(c) && !gate.current(b), "a new request invalidates an older queued delivery");
        return checks + " recent camera ordering and lifecycle checks passed";
    }
    public static void main(String[] args) throws Exception { System.out.println(run()); }
}
