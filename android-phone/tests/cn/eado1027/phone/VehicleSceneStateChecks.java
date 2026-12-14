package cn.eado1027.phone;

import org.json.JSONObject;

/** Synthetic pure-data checks; no Context, preferences, client, network or physical car. */
public final class VehicleSceneStateChecks {
    private static int checks;
    private static void check(boolean value, String name) {
        checks++;
        if (!value) throw new AssertionError(name);
    }
    private static JSONObject project(JSONObject source) { return VehicleSceneState.fromStatus(source, false); }
    private static boolean unknown(JSONObject object, String key) { return object.has(key) && object.isNull(key); }

    public static void main(String[] args) throws Exception { System.out.println(run()); }

    public static String run() throws Exception {
        checks = 0;
        empty(); locks(); doorsAndWindows(); tires(); engine(); metadata();
        return checks + " vehicle scene state checks passed";
    }

    private static void empty() throws Exception {
        JSONObject scene = VehicleSceneState.fromStatus(null, true);
        check(scene.length() == 7, "fixed safe scene schema");
        check(scene.getBoolean("stale") && scene.getString("reportedAt").isEmpty(), "empty snapshot has no invented time");
        check(unknown(scene, "locked") && unknown(scene, "engineOn"), "missing data is not locked or engine-off");
        for (String group : new String[]{"doors", "windows", "tires"}) {
            JSONObject fields = scene.getJSONObject(group);
            for (String key : new String[]{"fl", "fr", "rl", "rr"}) check(unknown(fields, key), "missing " + group + "." + key);
        }
        check(unknown(scene.getJSONObject("doors"), "trunk") && unknown(scene.getJSONObject("windows"), "roof"), "missing trunk and roof remain null");
        check(VehicleSceneState.online(null) == null, "missing connectivity unknown");
    }

    private static void locks() throws Exception {
        JSONObject source = new JSONObject().put("driverDoorLock", 0);
        check(unknown(project(source), "locked"), "one closed lock cannot prove whole car locked");
        source.put("passengerDoorLock", "0").put("leftRearDoorLock", 0.0).put("rightRearDoorLock", 0);
        check(project(source).getBoolean("locked"), "all four explicit zero lock enums prove locked");
        source.put("leftRearDoorLock", 1);
        check(!project(source).getBoolean("locked"), "one unlocked door proves not fully locked");
        source.remove("rightRearDoorLock");
        check(!project(source).getBoolean("locked"), "known unlocked remains unlocked with another missing");
        source.put("leftRearDoorLock", 0).put("rightRearDoorLock", 2);
        check(unknown(project(source), "locked"), "unsupported lock enum is not closed");
        source.put("rightRearDoorLock", false);
        check(unknown(project(source), "locked"), "boolean lock has no assumed numeric enum meaning");
        check(unknown(project(new JSONObject().put("locked", true)), "locked"), "undocumented aggregate does not hide missing four locks");
    }

    private static void doorsAndWindows() throws Exception {
        JSONObject source = new JSONObject().put("leftFrontDoor", 1).put("rightFrontDoor", 0)
                .put("leftRearDoor", " true ").put("rightRearDoor", false).put("trunk", 2)
                .put("diverWindow", 1).put("passengerWindow", "0").put("leftRearWindow", 0.18)
                .put("rightRearWindow", 2).put("sunroof", true);
        JSONObject scene = project(source), doors = scene.getJSONObject("doors"), windows = scene.getJSONObject("windows");
        check(doors.getBoolean("fl") && !doors.getBoolean("fr"), "explicit door enum one-open zero-closed");
        check(doors.getBoolean("rl") && !doors.getBoolean("rr"), "supported text/bool door values preserve meaning");
        check(unknown(doors, "trunk"), "unsupported trunk enum unknown");
        check(windows.getInt("fl") == 1 && windows.getInt("fr") == 0, "actual diverWindow spelling maps to normalized opening");
        check(unknown(windows, "rl") && unknown(windows, "rr"), "fraction and enum two are not assumed window opening percentages");
        check(windows.getInt("roof") == 1, "explicit roof-open bit maps to one");
        source.put("leftFrontDoor", "1.0").put("sunroof", "tilt");
        check(unknown(project(source).getJSONObject("doors"), "fl"), "undocumented textual door representation stays unknown");
        check(unknown(project(source).getJSONObject("windows"), "roof"), "roof tilt word is not an assumed ratio");
        check(unknown(project(new JSONObject().put("driverWindow", 1)).getJSONObject("windows"), "fl"), "undocumented typo correction is not silently used");
    }

    private static void tires() throws Exception {
        JSONObject source = new JSONObject().put("lfTyrePressure", "231.5").put("rfTyrePressure", 0)
                .put("rightFrontTyrePressure", 240).put("lrTyrePressure", 2.5).put("rrTyrePressure", 65535);
        JSONObject tires = project(source).getJSONObject("tires");
        check(tires.getDouble("fl") == 231.5 && tires.getDouble("fr") == 240, "kPa values and documented long alias preserved");
        check(unknown(tires, "rl") && unknown(tires, "rr"), "no automatic bar conversion or sentinel pressure");
        source.put("lfTyrePressure", true).put("rfTyrePressure", "NaN").remove("rightFrontTyrePressure");
        tires = project(source).getJSONObject("tires");
        check(unknown(tires, "fl") && unknown(tires, "fr"), "booleans and nonfinite numbers rejected");
        source.put("lfTyrePressure", 10).put("rfTyrePressure", 600);
        tires = project(source).getJSONObject("tires");
        check(tires.getDouble("fl") == 10 && tires.getDouble("fr") == 600, "documented kPa bounds retained");
    }

    private static void engine() throws Exception {
        JSONObject source = new JSONObject().put("engineStatus", 2).put("batteryVoltage", 14.2).put("online", true);
        check(unknown(project(source), "engineOn"), "power status and voltage cannot prove engine running");
        source.put("engineSpeed", 850);
        check(project(source).getBoolean("engineOn"), "fresh explicitly online positive RPM proves running");
        check(unknown(VehicleSceneState.fromStatus(source, true), "engineOn"), "stale RPM cannot claim current ignition");
        source.put("engineSpeed", 0);
        check(!project(source).getBoolean("engineOn"), "explicit fresh zero RPM remains a legal stopped reading");
        source.put("engineSpeed", 65535);
        check(unknown(project(source), "engineOn"), "unavailable RPM sentinel is not stopped");
        source.put("engineSpeed", 900).put("online", false);
        check(unknown(project(source), "engineOn"), "offline old RPM not current running evidence");
        source.remove("online");
        check(unknown(project(source), "engineOn"), "missing connectivity does not establish running");
        source.put("isOnline", 1);
        check(Boolean.TRUE.equals(VehicleSceneState.online(source)), "documented isOnline alias supported");
        source.put("online", 0);
        check(Boolean.FALSE.equals(VehicleSceneState.online(source)), "explicit primary offline is not replaced by alias true");
        source.put("online", "ONLINE").remove("isOnline");
        check(VehicleSceneState.online(source) == null, "undocumented connectivity enum unknown");
        source.put("online", 1.0).put("engineSpeed", -1);
        check(Boolean.TRUE.equals(VehicleSceneState.online(source)) && unknown(project(source), "engineOn"), "numeric exact connectivity bit allowed, negative RPM rejected");
    }

    private static void metadata() throws Exception {
        JSONObject source = new JSONObject().put("terminalTime", "2026-12-08 10:00:00")
                .put("checkTime", "2026-12-08 10:01:00").put("access_token", "synthetic-secret")
                .put("leftFrontDoor", 1);
        String before = source.toString();
        JSONObject scene = project(source);
        check("2026-12-08 10:00:00".equals(scene.getString("reportedAt")), "terminal reporting time remains distinct from fetch/check time");
        check(before.equals(source.toString()), "projection does not mutate source status");
        check(!scene.toString().contains("synthetic-secret") && !scene.has("access_token"), "only safe fixed schema crosses to scene");
        source.remove("terminalTime");
        check(project(source).getString("reportedAt").isEmpty(), "checkTime is not invented terminal reporting time");
        source.put("terminalTime", JSONObject.NULL);
        check(project(source).getString("reportedAt").isEmpty(), "JSON null metadata handled");
    }
}
