package cn.eado1027.phone;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.ParsePosition;
import java.text.SimpleDateFormat;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;
import java.util.TreeMap;

/** OpenOAuth air control with optional integer target temperature.
 * The 16..32 application range is not a C211 vehicle capability guarantee.
 * This path has no PIN or wind parameters. It never retries a control POST.
 */
final class CloudAirProtocol {
    private static final String OPEN = "https://open.iov.changan.com.cn";
    private static final String INCALL = "https://incallapi.changan.com.cn";
    private static final String CLIENT_ID = CloudProfile.AIR_CLIENT_ID;
    private static final String CLIENT_SECRET = CloudProfile.AIR_CLIENT_SECRET;
    private static final String FORM = "application/x-www-form-urlencoded";
    private static final String OAUTH_AGENT = CloudProfile.AIR_OAUTH_AGENT;
    private static final String QR_DEVICE_ID = CloudProfile.AIR_QR_DEVICE_ID;
    private static final int RESPONSE_LIMIT = 4 * 1024 * 1024;
    private static final TimeZone CHINA = TimeZone.getTimeZone("Asia/Shanghai");

    interface Credentials {
        String accessToken();
        String refreshToken();
        long expiresAt();
        void save(String access, String refresh, long expiresAt) throws IOException;
    }
    interface ScopeGuard {
        void check() throws IOException;
        default void beforeDispatch(long sentAt) throws IOException { check(); }
    }
    interface Clock { long now(); }
    interface Transport {
        Response post(String address, String contentType, String body, String userAgent,
                      Map<String, String> headers) throws IOException;
    }
    static final class Response {
        final int status;
        final String body, qrCodeId;
        Response(int status, String body, String qrCodeId) {
            this.status = status;
            this.body = body == null ? "" : body;
            this.qrCodeId = qrCodeId == null ? "" : qrCodeId;
        }
    }
    static final class Result {
        final JSONObject response;
        final long dispatchedAt, receivedAt;
        Result(JSONObject response, long dispatchedAt, long receivedAt) {
            this.receivedAt = receivedAt;
            this.response = response;
            this.dispatchedAt = dispatchedAt;
        }
    }
    static final class ProtocolException extends IOException {
        final String stage;
        final int code, httpStatus;
        ProtocolException(String message, String stage, int code, int httpStatus) {
            super(message);
            this.stage = stage;
            this.code = code;
            this.httpStatus = httpStatus;
        }
    }

    private CloudAirProtocol() {}

    static Result execute(boolean on, String inCallToken, String carId,
                          Credentials credentials, ScopeGuard guard) throws IOException {
        return execute(on, null, inCallToken, carId, credentials, guard);
    }

    static Result execute(boolean on, Integer temperature, String inCallToken, String carId,
                          Credentials credentials, ScopeGuard guard) throws IOException {
        return execute(on, temperature, inCallToken, carId, credentials, guard,
                new HttpsTransport(), System::currentTimeMillis);
    }

    static Result execute(boolean on, String inCallToken, String carId, Credentials credentials,
                          ScopeGuard guard, Transport transport, Clock clock) throws IOException {
        return execute(on, null, inCallToken, carId, credentials, guard, transport, clock);
    }

    static Result execute(boolean on, Integer temperature, String inCallToken, String carId,
                          Credentials credentials, ScopeGuard guard, Transport transport, Clock clock)
            throws IOException {
        if (temperature != null) {
            if (!on) throw new IOException("关闭空调不能附带设定温度");
            if (temperature < 16 || temperature > 32)
                throw new IOException("空调设定温度须为16–32℃整数");
        }
        if (inCallToken == null || inCallToken.isEmpty()) throw new IOException("请先登录长安账号");
        if (carId == null || carId.isEmpty()) throw new IOException("请先选择车辆");
        guard.check();
        String access = openToken(inCallToken, credentials, guard, transport, clock);
        String command = on ? "openAir" : "closeAir";
        JSONObject payload = new JSONObject();
        try {
            JSONObject arguments = new JSONObject();
            if (temperature != null) arguments.put("temperature", temperature.toString());
            payload.put("mapArgsJson", arguments.toString());
            payload.put("senderType", "APP");
            payload.put("cmd", command);
            payload.put("carId", carId);
        } catch (JSONException impossible) { throw new IOException("空调指令格式错误"); }
        guard.check();
        long dispatchedAt = clock.now();
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("x-vcs-nonce", CloudProfile.AIR_NONCE);
        headers.put("x-vcs-timestamp", String.valueOf(dispatchedAt));
        headers.put("x-vcs-user-access-token", access);
        // A network error after this call can mean the request was accepted. Never replay it.
        guard.beforeDispatch(dispatchedAt);
        Response response = post(transport, guard, OPEN
                + "/openc-apigw/vrtm-agent/api/v2/open/car-control/" + command,
                "application/json; charset=utf-8", payload.toString(), CloudProfile.AGENT, headers);
        JSONObject result = json(response, "control");
        requireCodeZero(result, "control", "空调指令未被受理");
        return new Result(result, dispatchedAt, clock.now());
    }

    private static String openToken(String inCallToken, Credentials credentials, ScopeGuard guard,
                                    Transport transport, Clock clock) throws IOException {
        String access = safe(credentials.accessToken());
        String refresh = safe(credentials.refreshToken());
        if (!access.isEmpty() && clock.now() < credentials.expiresAt() - 120_000) return access;
        if (!refresh.isEmpty()) {
            try {
                JSONObject result = json(post(transport, guard, OPEN + "/oauth/token", FORM,
                        form("grant_type", "refresh_token", "refresh_token", refresh,
                                "client_id", CLIENT_ID, "client_secret", CLIENT_SECRET),
                        OAUTH_AGENT, Collections.emptyMap()), "refresh");
                String replacement = saveTokens(result, refresh, credentials, guard, clock);
                if (replacement != null) return replacement;
            } catch (IOException unavailableRefresh) {
                // Refresh failure permits fresh authorization, without replaying a command.
                guard.check();
            }
        }
        Response generated = post(transport, guard, OPEN + "/oauth/api/qrcode/generate",
                FORM, qrForm(clock.now() / 1000), OAUTH_AGENT, Collections.emptyMap());
        requireHttp(generated, "generate");
        String qrCodeId = generated.qrCodeId.trim();
        if (qrCodeId.isEmpty() || qrCodeId.length() > 1024)
            throw failure("空调授权二维码生成失败", "generate", -1, generated.status);
        JSONObject authorized = json(post(transport, guard, INCALL + "/oauth/api/qrcode/authorize",
                FORM, form("token", inCallToken, "qrcodeId", qrCodeId), OAUTH_AGENT,
                Collections.emptyMap()), "authorize");
        requireCodeZero(authorized, "authorize", "空调授权失败");
        Object rawCode = authorized.opt("data");
        if (!(rawCode instanceof String) || ((String) rawCode).isEmpty())
            throw failure("空调授权未返回有效凭据", "authorize", -1, 200);
        JSONObject exchanged = json(post(transport, guard, OPEN + "/oauth/token", FORM,
                // The service contract uses "redict_uri", not redirect_uri.
                form("redict_uri", "", "code", (String) rawCode, "grant_type", "authorization_code",
                        "client_secret", CLIENT_SECRET, "client_id", CLIENT_ID),
                OAUTH_AGENT, Collections.emptyMap()), "exchange");
        String replacement = saveTokens(exchanged, "", credentials, guard, clock);
        if (replacement == null) throw failure("空调授权凭据换取失败", "exchange", -1, 200);
        return replacement;
    }

    private static String saveTokens(JSONObject response, String priorRefresh, Credentials credentials,
                                     ScopeGuard guard, Clock clock) throws IOException {
        Object raw = response.opt("access_token");
        if (!(raw instanceof String) || ((String) raw).isEmpty()) return null;
        String refresh = response.optString("refresh_token", "");
        if (refresh.isEmpty() || "null".equals(refresh)) refresh = priorRefresh;
        long seconds = response.optLong("expires_in", 86400);
        if (seconds < 1 || seconds > 31_536_000) seconds = 86400;
        guard.check();
        credentials.save((String) raw, refresh, clock.now() + seconds * 1000);
        return (String) raw;
    }

    private static Response post(Transport transport, ScopeGuard guard, String address,
                                 String type, String body, String agent, Map<String, String> headers)
            throws IOException {
        guard.check();
        long start = System.nanoTime();
        Response response = null;
        try {
            response = transport.post(address, type, body, agent, headers);
        } finally {
            JSONObject json = null;
            if (response != null && response.body != null) try { json = new JSONObject(response.body); } catch (JSONException ignored) {}
            DiagnosticJournal.response(address.split("\\?",2)[0],response == null ? 0 : response.status,start,json);
        }
        guard.check();
        return response;
    }
    private static void requireHttp(Response response, String stage) throws ProtocolException {
        if (response == null || response.status < 200 || response.status >= 300)
            throw failure("空调服务请求失败", stage, -1, response == null ? -1 : response.status);
    }
    private static JSONObject json(Response response, String stage) throws IOException {
        if ("control".equals(stage) && response != null && response.status >= 400 && response.body != null) {
            try {
                String detail = DiagnosticJournal.reason(new JSONObject(response.body));
                if (!detail.isEmpty()) throw failure("指令未受理，" + detail,stage,-1,response.status);
            } catch (JSONException ignored) {}
        }
        requireHttp(response, stage);
        try { return new JSONObject(response.body); }
        catch (JSONException invalid) { throw failure("空调服务返回格式错误", stage, -1, response.status); }
    }
    private static void requireCodeZero(JSONObject result, String stage, String fallback)
            throws ProtocolException {
        int code = result.optInt("code", -1);
        if (code != 0) {
            String detail = "control".equals(stage) ? DiagnosticJournal.reason(result) : "";
            throw failure(detail.isEmpty() ? fallback : "指令未受理，" + detail, stage, code, 200);
        }
    }
    private static ProtocolException failure(String message, String stage, int code, int status) {
        String suffix = code != -1 ? "（" + code + "）" : status != -1 && (status < 200 || status >= 300)
                ? "（HTTP " + status + "）" : "";
        // Server bodies can contain authorization codes/tokens: never pass raw error bodies to UI.
        return new ProtocolException(message + suffix, stage, code, status);
    }
    private static String safe(String value) { return value == null ? "" : value; }

    /** QR signature with a fixed-tuple known-vector check.
     * appKey participates only in the signature; appCode is appended after signing.
     * This updates QR authorization only, not the separate VCS control protocol.
     */
    static String qrForm(long timestampSeconds) throws IOException {
        Map<String, String> signed = new TreeMap<>();
        signed.put("appKey", CLIENT_SECRET);
        signed.put("client_id", CLIENT_ID);
        signed.put("device_id", QR_DEVICE_ID);
        signed.put("nonce", CloudProfile.AIR_NONCE);
        signed.put("size", "L");
        signed.put("state", CloudProfile.AIR_STATE);
        signed.put("timestamp", String.valueOf(timestampSeconds));
        StringBuilder canonical = new StringBuilder();
        for (Map.Entry<String, String> entry : signed.entrySet())
            canonical.append(entry.getKey()).append('=').append(entry.getValue()).append('&');
        StringBuilder signature = new StringBuilder();
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(canonical.toString().getBytes(StandardCharsets.UTF_8));
            char[] hex = "0123456789ABCDEF".toCharArray();
            for (byte value : digest) signature.append(hex[(value & 255) >>> 4]).append(hex[value & 15]);
        } catch (NoSuchAlgorithmException unavailable) { throw new IOException("空调授权签名失败"); }
        return form("client_id", CLIENT_ID, "device_id", QR_DEVICE_ID, "nonce", CloudProfile.AIR_NONCE,
                "size", "L", "state", CloudProfile.AIR_STATE, "timestamp", String.valueOf(timestampSeconds),
                "appCode", "usercenter", "sign", signature.toString());
    }

    static String form(String... values) throws IOException {
        if (values.length % 2 != 0) throw new IllegalArgumentException("form pairs");
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < values.length; i += 2) {
            if (out.length() > 0) out.append('&');
            out.append(URLEncoder.encode(values[i], "UTF-8")).append('=')
                    .append(URLEncoder.encode(values[i + 1], "UTF-8"));
        }
        return out.toString();
    }

    /** Only an exact server taskId can attribute a history record to this dispatch.
     * Baseline/time matches can still be delayed older records, so they never confirm execution.
     * History is fetched for expectedCarId by the caller; an explicit per-record carId must agree.
     */
    static JSONObject matchReceipt(JSONArray history, boolean on, String expectedCarId,
                                   String dispatchTaskId, long dispatchedAt, JSONArray baseline) {
        // Without a measured end time only an explicit task reference is usable.
        return matchReceipt(history,on,expectedCarId,dispatchTaskId,dispatchedAt,-1L);
    }

    private static boolean malformed(JSONObject row) {
        if (row == null) return false;
        for (String key : new String[]{"taskId","taskID","taskid","task_id"}) {
            if (row.isNull(key)) continue;
            String raw = row.optString(key,"").trim();
            if (raw.matches("(?i)0|-1|null|undefined|")) continue;
            if (!(row.opt(key) instanceof String || row.opt(key) instanceof Number)
                    || VehicleOperations.task(row).isEmpty() || !raw.matches("[A-Za-z0-9_.-]{1,256}")) return true;
        }
        return false;
    }

    static boolean validWindow(JSONObject response) {
        if (malformed(response) || malformed(response.optJSONObject("data"))) return false;
        if (!VehicleOperations.task(response).isEmpty()) return true;
        JSONObject nested=response.optJSONObject("data");
        return nested==null || VehicleOperations.task(nested).isEmpty();
    }

    // Prefer exact IDs. Limit the fallback to the original POST, never to the polling time.
    static JSONObject matchReceipt(JSONArray rows, boolean on, String car, String task, long sent, long received) {
        if (rows == null || car == null || car.isEmpty() || task == null) return null;
        String command = on ? "openAir" : "closeAir";
        JSONObject exact = null, candidate = null;
        long first = sent / 1000 * 1000 - 1000, last = Math.min(sent+5000, received+1000);
        int candidates=0;
        for (int i=0; i<rows.length(); i++) {
            JSONObject item=rows.optJSONObject(i);
            if (item==null) continue;
            boolean named=false, conflict=false;
            for (String key:new String[]{"cmd","tboxCmd"}) if (item.has(key)) {
                if (command.equalsIgnoreCase(VehicleOperations.text(item,key))) named=true;
                else conflict=true;
            }
            for (java.util.Iterator<String> it=item.keys();it.hasNext();) {
                String k=it.next();
                if (k.equalsIgnoreCase("carId") && !car.equals(VehicleOperations.text(item,k))) conflict=true;
            }
            String id=VehicleOperations.task(item);
            if (!task.isEmpty() && task.equals(id)) {
                if (exact!=null || !named || conflict || malformed(item)) return null;
                exact=item;
            }
            if (received < sent || !named || conflict) continue;
            Long time=recordTime(item.optString("cmdSendTime",""));
            if (time==null || time<first || time>last) continue;
            candidates++;
            if (!malformed(item) && (task.isEmpty() || id.isEmpty())) candidate=item;
        }
        return exact!=null ? exact : candidates==1 ? candidate : null;
    }
    static Long recordTime(String value) {
        if (value == null || !value.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}[ T][0-9]{2}:[0-9]{2}:[0-9]{2}(\\.[0-9]{1,9})?"))
            return null;
        String normalized = value.replace('T', ' ');
        int dot = normalized.indexOf('.');
        if (dot >= 0) normalized = normalized.substring(0, dot);
        SimpleDateFormat parser = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT);
        parser.setTimeZone(CHINA);
        parser.setLenient(false);
        ParsePosition position = new ParsePosition(0);
        Date date = parser.parse(normalized, position);
        return date != null && position.getIndex() == normalized.length() ? date.getTime() : null;
    }

    private static final class HttpsTransport implements Transport {
        @Override public Response post(String address, String contentType, String body,
                                       String userAgent, Map<String, String> headers) throws IOException {
            CloudProfile.requireEnabled();
            URL url = new URL(address);
            if (!"https".equals(url.getProtocol()) || url.getPort() != -1 || url.getUserInfo() != null
                    || !("open.iov.changan.com.cn".equals(url.getHost())
                    || "incallapi.changan.com.cn".equals(url.getHost())))
                throw new IOException("空调服务地址无效");
            HttpURLConnection connection = (HttpURLConnection) url.openConnection();
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(10_000);
            connection.setReadTimeout(25_000);
            connection.setRequestMethod("POST");
            connection.setRequestProperty("User-Agent", userAgent);
            connection.setRequestProperty("Content-Type", contentType);
            for (Map.Entry<String, String> header : headers.entrySet())
                connection.setRequestProperty(header.getKey(), header.getValue());
            try {
                connection.setDoOutput(true);
                byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                connection.setFixedLengthStreamingMode(bytes.length);
                try (OutputStream output = connection.getOutputStream()) { output.write(bytes); }
                int status = connection.getResponseCode();
                String qrCodeId = connection.getHeaderField("qrcode_id");
                InputStream stream = status >= 400 ? connection.getErrorStream() : connection.getInputStream();
                ByteArrayOutputStream output = new ByteArrayOutputStream();
                if (stream != null) try (InputStream input = stream) {
                    byte[] buffer = new byte[4096];
                    for (int count; (count = input.read(buffer)) != -1;) {
                        if (output.size() + count > RESPONSE_LIMIT) throw new IOException("空调服务响应过大");
                        output.write(buffer, 0, count);
                    }
                }
                return new Response(status, new String(output.toByteArray(), StandardCharsets.UTF_8), qrCodeId);
            } finally { connection.disconnect(); }
        }
    }
}
