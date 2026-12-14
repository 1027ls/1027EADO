package cn.eado1027.phone;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;

/** Offline fake-transport checks. No network, phone account, PIN or production storage is used. */
public final class CloudAirProtocolChecks {
    private static int checks;
    private static final long NOW = 1_796_702_400_600L;
    private interface Checked { void run() throws Exception; }
    private static void check(boolean ok, String label) {
        checks++;
        if (!ok) throw new AssertionError(label);
    }
    private static void rejects(Checked action, String label) throws Exception {
        checks++;
        try { action.run(); } catch (IOException expected) { return; }
        throw new AssertionError(label);
    }
    private static final class Credentials implements CloudAirProtocol.Credentials {
        String access = "", refresh = "";
        long expiry;
        int saves;
        public String accessToken() { return access; }
        public String refreshToken() { return refresh; }
        public long expiresAt() { return expiry; }
        public void save(String access, String refresh, long expiry) {
            this.access = access; this.refresh = refresh; this.expiry = expiry; saves++;
        }
    }
    private static final class Call {
        final String address, type, body, agent;
        final Map<String, String> headers;
        Call(String address, String type, String body, String agent, Map<String, String> headers) {
            this.address = address; this.type = type; this.body = body; this.agent = agent; this.headers = headers;
        }
    }
    private static final class Fake implements CloudAirProtocol.Transport {
        final List<Call> calls = new ArrayList<>();
        final List<Object> responses = new ArrayList<>();
        Fake add(int status, String body, String qr) {
            responses.add(new CloudAirProtocol.Response(status, body, qr)); return this;
        }
        Fake error(String message) { responses.add(new IOException(message)); return this; }
        public CloudAirProtocol.Response post(String url, String type, String body, String agent,
                                               Map<String, String> headers) throws IOException {
            int index = calls.size();
            calls.add(new Call(url, type, body, agent, headers));
            if (index >= responses.size()) throw new AssertionError("unexpected network attempt " + index);
            Object value = responses.get(index);
            if (value instanceof IOException) throw (IOException) value;
            return (CloudAirProtocol.Response) value;
        }
    }
    private static final class Guard implements CloudAirProtocol.ScopeGuard {
        boolean invalid;
        int dispatches;
        long dispatchedAt;
        public void check() throws IOException { if (invalid) throw new IOException("scope changed"); }
        public void beforeDispatch(long sentAt) throws IOException {
            check(); dispatches++; dispatchedAt = sentAt;
        }
    }

    public static void main(String[] args) throws Exception {
        checks = 0;
        qrSigning(); cachedToken(); temperature(); fullAuthorization(); refresh(); failures(); receipts();
        System.out.println(checks + " air protocol checks passed (offline fake transport)");
    }

    private static Credentials cached() {
        Credentials credentials = new Credentials();
        credentials.access = "synthetic-open-access"; credentials.refresh = "synthetic-refresh";
        credentials.expiry = NOW + 3_600_000;
        return credentials;
    }
    private static void qrSigning() throws Exception {
        String original = "client_id=offline-air"
                + "&device_id=offline-device&nonce=TEST&size=L&state=OFFLINE"
                + "&timestamp=1794441399&appCode=usercenter"
                + "&sign=086BECA52C688F1E8B2DD878CF96F47A1896A01638FB89FD59D4B367B2D199D2";
        check(original.equals(CloudAirProtocol.qrForm(1794441399)), "offline QR signature known vector");
        String dynamic = CloudAirProtocol.qrForm(NOW / 1000);
        check(dynamic.contains("timestamp=1796702400&"), "QR timestamp uses current seconds");
        check(dynamic.endsWith("sign=095FC5A89112846F1E27E96573412714D9E95208A3870AAE68E86D0A4989B238"),
                "independent dynamic timestamp signature vector");
        check(!dynamic.contains("appKey=") && !dynamic.contains("client_secret="), "signing appKey never transmitted in QR form");
        check(!dynamic.equals(CloudAirProtocol.qrForm(NOW / 1000 + 1)), "QR signature changes with timestamp");
    }
    private static CloudAirProtocol.Result execute(boolean on, Credentials credentials, Fake fake, Guard guard)
            throws IOException {
        return CloudAirProtocol.execute(on, "synthetic-incall+&", "car-A", credentials, guard, fake, () -> NOW);
    }
    private static CloudAirProtocol.Result execute(boolean on, Integer temperature, Credentials credentials,
                                                   Fake fake, Guard guard) throws IOException {
        return CloudAirProtocol.execute(on, temperature, "synthetic-incall+&", "car-A",
                credentials, guard, fake, () -> NOW);
    }
    private static void cachedToken() throws Exception {
        Credentials credentials = cached();
        Fake fake = new Fake().add(200, "{\"code\":0,\"msg\":\"accepted\"}", "");
        Guard guard = new Guard();
        CloudAirProtocol.Result result = execute(true, credentials, fake, guard);
        check(fake.calls.size() == 1, "cached OAuth makes only control call");
        Call call = fake.calls.get(0);
        check(call.address.endsWith("/car-control/openAir"), "original openAir route");
        check("application/json; charset=utf-8".equals(call.type), "control content type");
        check("EADO-Test/1.0".equals(call.agent), "control user agent");
        check(call.headers.size() == 3 && "TEST".equals(call.headers.get("x-vcs-nonce")), "control nonce headers");
        check(String.valueOf(NOW).equals(call.headers.get("x-vcs-timestamp")), "dispatch timestamp in milliseconds");
        check(credentials.access.equals(call.headers.get("x-vcs-user-access-token")), "Open token only in control header");
        JSONObject body = new JSONObject(call.body);
        check(body.length() == 4 && "{}".equals(body.getString("mapArgsJson")), "exact mapArgsJson string");
        check("APP".equals(body.getString("senderType")) && "openAir".equals(body.getString("cmd")), "original command body");
        check("car-A".equals(body.getString("carId")), "selected car only");
        check(!body.has("pin") && !body.has("temperature") && !body.has("wind"), "no invented air parameters");
        check(result.dispatchedAt == NOW && guard.dispatches == 1 && guard.dispatchedAt == NOW, "exact final dispatch callback");
        check(result.response.optInt("code", -1) == 0 && !result.response.has("handleStatus"), "acceptance not execution success");
        check(credentials.saves == 0, "cached token not rewritten");
        Fake off = new Fake().add(200, "{\"code\":0}", "");
        execute(false, credentials, off, new Guard());
        check(off.calls.get(0).address.endsWith("/car-control/closeAir"), "original closeAir route");
    }

    private static void temperature() throws Exception {
        for (int value : new int[] {16, 24, 32}) {
            Fake fake = new Fake().add(200, "{\"code\":0}", "");
            Guard guard = new Guard();
            execute(true, value, cached(), fake, guard);
            check(fake.calls.size() == 1, "temperature " + value + " dispatches once");
            Call call = fake.calls.get(0);
            JSONObject body = new JSONObject(call.body);
            check(body.opt("mapArgsJson") instanceof String
                            && ("{\"temperature\":\"" + value + "\"}").equals(body.getString("mapArgsJson")),
                    "temperature " + value + " is a string in serialized mapArgsJson");
            check(body.length() == 4 && "openAir".equals(body.getString("cmd"))
                            && call.address.endsWith("/car-control/openAir"),
                    "temperature keeps original lowercase command and route");
            check(call.headers.size() == 3 && "synthetic-open-access".equals(
                            call.headers.get("x-vcs-user-access-token"))
                            && String.valueOf(NOW).equals(call.headers.get("x-vcs-timestamp"))
                            && guard.dispatches == 1,
                    "temperature keeps original headers and dispatch guard");
        }
        Fake defaultOff = new Fake().add(200, "{\"code\":0}", "");
        execute(false, null, cached(), defaultOff, new Guard());
        JSONObject off = new JSONObject(defaultOff.calls.get(0).body);
        check("{}".equals(off.getString("mapArgsJson")) && "closeAir".equals(off.getString("cmd")),
                "explicit null temperature preserves default close payload");

        for (int value : new int[] {Integer.MIN_VALUE, 15, 33, Integer.MAX_VALUE}) {
            Fake untouched = new Fake();
            Guard guard = new Guard();
            Credentials credentials = new Credentials();
            rejects(() -> execute(true, value, credentials, untouched, guard),
                    "out-of-range temperature " + value + " rejected");
            check(untouched.calls.isEmpty() && guard.dispatches == 0 && credentials.saves == 0,
                    "invalid temperature never authorizes, saves credentials or dispatches");
        }
        Fake offWithTemperature = new Fake();
        Guard offGuard = new Guard();
        rejects(() -> execute(false, 24, new Credentials(), offWithTemperature, offGuard),
                "closing with temperature rejected");
        check(offWithTemperature.calls.isEmpty() && offGuard.dispatches == 0,
                "closing with temperature makes no network call");

        Guard stale = new Guard(); stale.invalid = true;
        Fake untouched = new Fake();
        rejects(() -> execute(true, 24, cached(), untouched, stale), "temperature respects changed scope");
        check(untouched.calls.isEmpty(), "temperature with changed scope makes no call");
        Fake ambiguous = new Fake().error("connection lost after temperature command write");
        Guard guard = new Guard();
        rejects(() -> execute(true, 24, cached(), ambiguous, guard), "ambiguous temperature dispatch propagated");
        check(ambiguous.calls.size() == 1 && guard.dispatches == 1, "temperature command never replayed");

        Fake authorization = authorization();
        execute(true, 24, new Credentials(), authorization, new Guard());
        check(authorization.calls.size() == 4 && "{\"temperature\":\"24\"}".equals(
                        new JSONObject(authorization.calls.get(3).body).getString("mapArgsJson")),
                "temperature survives the unchanged full OAuth sequence");
    }

    private static Fake authorization() {
        return new Fake().add(200, "binary QR response ignored", "qr+id/&")
                .add(200, "{\"code\":0,\"data\":\"synthetic-code+&\"}", "")
                .add(200, "{\"access_token\":\"new-open\",\"refresh_token\":\"new-refresh\",\"expires_in\":86400}", "")
                .add(200, "{\"code\":0,\"data\":{\"taskId\":\"new-task\"}}", "");
    }
    private static void fullAuthorization() throws Exception {
        Credentials credentials = new Credentials();
        Fake fake = authorization();
        CloudAirProtocol.Result result = execute(true, credentials, fake, new Guard());
        check(fake.calls.size() == 4, "generate authorize exchange dispatch sequence");
        Call generated = fake.calls.get(0);
        check(generated.address.endsWith("/oauth/api/qrcode/generate"), "QR generate route");
        check(generated.body.contains("timestamp=1796702400&") && generated.body.endsWith(
                "sign=095FC5A89112846F1E27E96573412714D9E95208A3870AAE68E86D0A4989B238"),
                "authorization request uses injected clock current seconds and matching signature");
        check("EADO-Test/1.0".equals(generated.agent), "OAuth user agent");
        check(generated.headers.isEmpty(), "no invented QR headers");
        Call authorized = fake.calls.get(1);
        check(authorized.address.equals("https://incallapi.changan.com.cn/oauth/api/qrcode/authorize"), "inCall authorization host");
        check(authorized.body.equals("token=synthetic-incall%2B%26&qrcodeId=qr%2Bid%2F%26"), "QR id from response header and encoded in form");
        Call exchanged = fake.calls.get(2);
        check(exchanged.body.startsWith("redict_uri=&code=synthetic-code%2B%26&grant_type=authorization_code&"), "original redict_uri spelling and code encoding");
        check(exchanged.body.contains("client_secret=fixture%2B%3D"), "synthetic form encoding");
        check(credentials.saves == 1 && "new-open".equals(credentials.access) && "new-refresh".equals(credentials.refresh), "Open credentials saved privately");
        check(credentials.expiry == NOW + 86_400_000, "Open credential expiry");
        check("new-task".equals(result.response.getJSONObject("data").getString("taskId")), "dispatch taskId retained for correlation");
    }

    private static void refresh() throws Exception {
        Credentials credentials = cached(); credentials.expiry = NOW + 119_999;
        Fake fake = new Fake().add(200, "{\"access_token\":\"refreshed-open\",\"expires_in\":3600}", "")
                .add(200, "{\"code\":0}", "");
        execute(false, credentials, fake, new Guard());
        check(fake.calls.size() == 2 && fake.calls.get(0).address.endsWith("/oauth/token"), "refresh within 120 seconds");
        check(fake.calls.get(0).body.startsWith("grant_type=refresh_token&refresh_token=synthetic-refresh&"), "refresh grant body");
        check("synthetic-refresh".equals(credentials.refresh) && "refreshed-open".equals(credentials.access), "refresh token retained when omitted");
        Credentials invalid = cached(); invalid.expiry = 0;
        Fake fallback = new Fake().add(400, "{\"error\":\"invalid_grant\"}", "");
        fallback.responses.addAll(authorization().responses);
        execute(true, invalid, fallback, new Guard());
        check(fallback.calls.size() == 5 && fallback.calls.get(1).address.endsWith("/qrcode/generate"), "failed refresh falls back to authorization before one dispatch");
    }

    private static void failures() throws Exception {
        Fake noQr = new Fake().add(200, "{\"qrcode_id\":\"wrong-location\"}", "");
        Guard noQrGuard = new Guard();
        rejects(() -> execute(true, new Credentials(), noQr, noQrGuard), "QR header required");
        check(noQr.calls.size() == 1 && noQrGuard.dispatches == 0, "preparation failure never dispatches");
        Fake denied = new Fake().add(200, "ignored", "qr")
                .add(200, "{\"code\":2,\"msg\":\"token=must-not-leak\"}", "");
        try { execute(true, new Credentials(), denied, new Guard()); throw new AssertionError("authorization rejection"); }
        catch (CloudAirProtocol.ProtocolException expected) {
            check("authorize".equals(expected.stage) && expected.code == 2, "authorization stage and code retained");
            check(!expected.getMessage().contains("must-not-leak"), "raw authorization error does not leak to UI");
        }
        check(denied.calls.size() == 2, "authorization rejection stops before command");
        Fake ambiguous = new Fake().error("connection lost after write");
        Guard guard = new Guard();
        rejects(() -> execute(true, cached(), ambiguous, guard), "ambiguous dispatch propagated");
        check(ambiguous.calls.size() == 1 && guard.dispatches == 1, "ambiguous command never replayed");
        Guard stale = new Guard(); stale.invalid = true;
        Fake untouched = new Fake();
        rejects(() -> execute(true, cached(), untouched, stale), "changed scope rejected");
        check(untouched.calls.isEmpty(), "changed scope makes no call");
    }

    private static JSONObject record(String command, String car, String time, String id, String task) throws Exception {
        JSONObject row = new JSONObject().put("tboxCmd", command).put("cmdSendTime", time).put("handleStatus", "Completed");
        if (car != null) row.put("carId", car);
        if (id != null) row.put("id", id);
        if (task != null) row.put("taskId", task);
        return row;
    }
    private static JSONObject match(JSONArray rows, long sent, String task, JSONArray baseline) {
        return CloudAirProtocol.matchReceipt(rows, true, "car-A", task, sent, baseline);
    }
    private static void receipts() throws Exception {
        long sent = CloudAirProtocol.recordTime("2026-12-08 15:00:00") + 600;
        JSONObject old = record("openAir", "car-A", "2026-12-08 14:59:59", "old", null);
        JSONObject fresh = record("openAir", "car-A", "2026-12-08 15:00:01.0", "new", null);
        JSONArray empty = new JSONArray(), baseline = new JSONArray().put(old);
        check(match(new JSONArray().put(old), sent, "", baseline) == null, "old same-command Completed never confirms new request");
        check(match(new JSONArray().put(fresh), sent, "", baseline) == null,
                "even a unique fresh same-car same-command record cannot confirm without dispatch taskId");
        JSONObject otherCar = record("openAir", "car-B", "2026-12-08 15:00:01", "new", null);
        check(match(new JSONArray().put(otherCar), sent, "", empty) == null, "other car rejected");
        JSONObject otherCommand = record("closeAir", "car-A", "2026-12-08 15:00:01", "new", null);
        check(match(new JSONArray().put(otherCommand), sent, "", empty) == null, "other command rejected");
        check(match(new JSONArray().put(fresh), sent, "", null) == null, "no successful baseline means no time-only confirmation");
        JSONObject previousPending = record("openAir", null, "2026-12-08 15:00:00.0", null, null).put("handleStatus", "Runing");
        JSONObject previousCompleted = record("openAir", "car-A", "2026-12-08 15:00:00.000", null, null);
        check(match(new JSONArray().put(previousCompleted), sent, "", new JSONArray().put(previousPending)) == null,
                "old same-second pending becoming Completed remains excluded despite timestamp formatting");
        JSONObject second = record("openAir", "car-A", "2026-12-08 15:00:02", "second", null);
        check(match(new JSONArray().put(fresh).put(second), sent, "", empty) == null, "multiple fresh candidates remain unconfirmed");
        JSONObject task = record("openAir", "car-A", "2026-12-08 15:00:00", null, "this-task");
        check(match(new JSONArray().put(task), sent, "this-task", null) == task, "exact dispatch taskId correlates");
        check(match(new JSONArray().put(task), sent, "other-task", null) == null, "wrong taskId rejected");
        check(match(new JSONArray().put(otherCar.put("taskId", "this-task")), sent, "this-task", null) == null,
                "taskId cannot override wrong car");
        check(match(new JSONArray().put(otherCommand.put("taskId", "this-task")), sent, "this-task", null) == null,
                "taskId cannot override wrong command");
        check(CloudAirProtocol.recordTime("2026-02-29 15:00:00") == null, "invalid receipt date rejected");
    }
}
