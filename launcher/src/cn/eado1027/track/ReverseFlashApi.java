package cn.eado1027.track;

import android.os.SystemClock;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.spec.MGF1ParameterSpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.HashSet;

import javax.crypto.Cipher;
import javax.crypto.spec.OAEPParameterSpec;
import javax.crypto.spec.PSource;
import javax.net.ssl.HttpsURLConnection;

/** Narrow client: sign in, identify the bound car and request a single flash. */
final class ReverseFlashApi {
    private static final String BASE = "https://incallapi.changan.com.cn";
    private static final String REFRESH = "https://m.iov.changan.com.cn/cac/api/v1/oauth2/refresh_token";
    private static final int MAX_BYTES = 512 * 1024;

    static class Failure extends IOException { Failure(String message) { super(message); } }
    static final class Expired extends Failure { Expired() { super("登录已过期，请重新登录"); } }
    static final class Cancelled extends Failure { Cancelled() { super("状态已变化或超时，未发送闪灯"); } }
    static final class Rejected extends Failure {
        Rejected(int code) { super("车辆服务未受理（" + code + "）"); }
    }

    private static String form(String... fields) throws IOException {
        StringBuilder result = new StringBuilder();
        for (int i = 0; i < fields.length; i += 2) {
            if (i > 0) result.append('&');
            result.append(fields[i]).append('=').append(URLEncoder.encode(fields[i+1], "UTF-8"));
        }
        return result.toString();
    }

    static void sendSms(String phone) throws IOException, JSONException {
        JSONObject r = request(BASE + "/api/sms/sendAuthcode", form("phone", phone), null, false);
        if (!r.optBoolean("success") && r.optInt("code", -1) != 200) requireOk(r, false);
    }

    static JSONObject login(String phone, String sms) throws IOException, JSONException {
        JSONObject r = request(BASE + "/app2/api/oauth2login/token/stageOne",
                form("mobile", phone, "vercode", sms), null, false);
        requireOk(r, false);
        JSONObject s = new JSONObject();
        s.put("account", phone.substring(0, 3) + "****" + phone.substring(7));
        update(s, r.getJSONObject("data"));
        return s;
    }

    private static void update(JSONObject s, JSONObject data) throws JSONException, Failure {
        String access = text(data, "access_token");
        if (access.isEmpty()) throw new Failure("未收到有效登录凭据");
        s.put("token", access);
        String next = text(data, "refresh_token");
        if (!next.isEmpty()) s.put("refresh", next);
        long seconds = data.optLong("expires_in", 7200);
        if (seconds < 1 || seconds > 31536000) seconds = 7200;
        s.put("expires", System.currentTimeMillis() + seconds * 1000L);
    }

    static boolean refresh(JSONObject s, boolean force, ReverseFlashGate.Ticket ticket)
            throws IOException, JSONException {
        if (!force && System.currentTimeMillis() + 60000L < s.getLong("expires")) return false;
        String refresh = text(s, "refresh");
        if (refresh.isEmpty()) {
            if (force) throw new Expired();
            return false;
        }
        JSONObject r = request(REFRESH + "?" + form("client_id", ReverseFlashProfile.CLIENT_ID,
                "refresh_token", refresh), null, ticket, false);
        if (r.optInt("status_code", -1) != 0) throw new Failure("登录续期失败，请检查网络或重新登录");
        update(s, r);
        return true;
    }

    /** Only keep the identifiers and masked display labels necessary to pick a vehicle. */
    static JSONArray cars(JSONObject s) throws IOException, JSONException {
        JSONObject r = request(BASE + "/app2/api/user/cars?" +
                form("type", "0", "token", s.getString("token")), null, null, false);
        requireOk(r, true);
        Object value = r.opt("data");
        if (value instanceof String) value = new JSONArray((String) value);
        if (value == null || value == JSONObject.NULL) return new JSONArray();
        if (!(value instanceof JSONArray)) throw new Failure("无法读取绑定车辆");
        JSONArray list = (JSONArray) value, safe = new JSONArray();
        HashSet<String> ids = new HashSet<>();
        for (int i = 0; i < list.length(); ++i) {
            JSONObject car = list.optJSONObject(i);
            if (car == null) continue;
            String id = text(car, "carId");
            if (id.length() == 0 || !ids.add(id)) continue;
            String name = text(car, "seriesName");
            if (name.isEmpty()) name = text(car, "carName");
            if (!name.matches("[\\p{L}0-9 .+·-]{1,26}") || name.matches(".*[A-Za-z0-9]{12,}.*")
                    || name.matches(".*\\d{7,}.*") || name.matches("[\\u4e00-\\u9fa5][A-Z][A-Z0-9]{5,6}"))
                name = "已绑定车辆";
            String suffix = id.length() > 4 ? "  ·  尾号 " + id.substring(id.length() - 4) : "  ·  " + (i+1);
            safe.put(new JSONObject().put("id", id).put("label", name + suffix));
        }
        if (list.length() != 0 && safe.length() == 0) throw new Failure("车辆识别信息不完整");
        return safe;
    }

    static void flash(JSONObject s, ReverseFlashGate.Ticket ticket)
            throws IOException, JSONException, GeneralSecurityException {
        if (ticket == null || !ticket.valid()) throw new Cancelled();
        String token = s.getString("token"), car = s.getString("car"), pin = s.getString("pin");
        if (token.isEmpty() || car.isEmpty() || !pin.matches("[0-9]{4,12}")) throw new Cancelled();
        JSONObject verify = request(BASE + "/app2/api/control/createPinVerifyCode", form("token", token), ticket, false);
        requireOk(verify, true);
        Object challenge = verify.opt("data");
        if (!(challenge instanceof Number || challenge instanceof String) || challenge.toString().isEmpty())
            throw new Failure("未收到控车校验码");
        JSONObject key = request(BASE + "/app2/api/v2/security/key?" +
                form("carId", car, "moblie", "", "token", token), null, ticket, false);
        requireOk(key, true);
        JSONObject payload = new JSONObject().put("pinVerifyCode", challenge).put("cmd", "FlashLight")
                .put("type", "FlashLight").put("pin", pin).put("wifiPassword", "");
        String encoded = encrypt(payload, key.getString("data"));
        JSONObject result = request(BASE + "/app2/api/v3/control/execute",
                form("carId", car, "token", token, "isNev", "0", "s", encoded), ticket, true);
        requireOk(result, true);
    }

    private static String encrypt(JSONObject payload, String pem) throws GeneralSecurityException {
        String text = pem.replace("-----BEGIN PUBLIC KEY-----", "").replace("-----END PUBLIC KEY-----", "").trim();
        PublicKey key = KeyFactory.getInstance("RSA").generatePublic(
                new X509EncodedKeySpec(Base64.decode(text, Base64.DEFAULT)));
        Cipher cipher = Cipher.getInstance("RSA/ECB/OAEPPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key, new OAEPParameterSpec("SHA-256", "MGF1",
                MGF1ParameterSpec.SHA256, PSource.PSpecified.DEFAULT));
        return Base64.encodeToString(cipher.doFinal(payload.toString().getBytes(StandardCharsets.UTF_8)), Base64.NO_WRAP);
    }

    private static String text(JSONObject value, String key) {
        return value.isNull(key) ? "" : value.optString(key, "").trim();
    }

    private static void requireOk(JSONObject response, boolean authenticated) throws Failure {
        int code = response.optInt("code", -1);
        if (code == 2 && authenticated) throw new Expired();
        if (code != 0) throw new Rejected(code);
    }

    private static JSONObject request(String address, String body, ReverseFlashGate.Ticket ticket,
                                      boolean dispatch) throws IOException, JSONException {
        if (!ReverseFlashProfile.ENABLED) throw new Failure("此版本未配置授权服务");
        if (dispatch && (ticket == null || body == null)) throw new Cancelled();
        if (ticket != null && !ticket.valid()) throw new Cancelled();
        HttpsURLConnection c = (HttpsURLConnection) new URL(address).openConnection();
        try {
            c.setInstanceFollowRedirects(false);
            c.setConnectTimeout(ticket == null ? 8000 : 1500);
            c.setReadTimeout(ticket == null ? 10000 : 2500);
            c.setUseCaches(false);
            c.setRequestMethod(body == null ? "GET" : "POST");
            c.setRequestProperty("Accept", "application/json");
            c.setRequestProperty("vcs-app-id", ReverseFlashProfile.APP_ID);
            c.setRequestProperty("X-Requested-With", ReverseFlashProfile.PACKAGE_NAME);
            c.setRequestProperty("User-Agent", ReverseFlashProfile.AGENT);
            if (body != null) {
                byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                c.setDoOutput(true);
                c.setFixedLengthStreamingMode(bytes.length);
                c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
                try (OutputStream sink = c.getOutputStream()) {
                    // Re-check after TLS establishment, immediately before the only control write.
                    if (dispatch && !ticket.reserve(SystemClock.elapsedRealtime())) throw new Cancelled();
                    if (!dispatch && ticket != null && !ticket.valid()) throw new Cancelled();
                    sink.write(bytes);
                }
            }
            int status = c.getResponseCode();
            if (status == 401 || status == 403) throw new Expired();
            if (status < 200 || status >= 300) throw new Failure("车辆服务连接异常（" + status + "）");
            try (InputStream in = c.getInputStream(); ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
                byte[] buf = new byte[4096];
                int n;
                while ((n = in.read(buf)) != -1) {
                    if (bytes.size() + n > MAX_BYTES) throw new Failure("车辆服务响应过大");
                    bytes.write(buf, 0, n);
                }
                return new JSONObject(bytes.toString("UTF-8"));
            }
        } finally { c.disconnect(); }
    }
}
