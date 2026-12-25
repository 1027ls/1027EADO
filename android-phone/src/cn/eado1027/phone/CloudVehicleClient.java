package cn.eado1027.phone;

import android.content.Context;
import android.os.Looper;
import android.os.SystemClock;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.AtomicFile;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyStore;
import java.security.PublicKey;
import java.security.spec.MGF1ParameterSpec;
import java.security.spec.X509EncodedKeySpec;
import java.text.ParsePosition;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Base64;
import java.util.Calendar;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.OAEPParameterSpec;
import javax.crypto.spec.PSource;

/** Vehicle service client with scoped sessions and ephemeral control credentials. */
public final class CloudVehicleClient {
    private static CloudVehicleClient instance;
    private static final String BASE = "https://incallapi.changan.com.cn";
    private static final String REFRESH = "https://m.iov.changan.com.cn/cac/api/v1/oauth2/refresh_token";
    private static final String CLIENT_ID = CloudProfile.CLIENT_ID;
    private static final String KEY_ALIAS = "cn.eado1027.phone.cloud.session.v1";
    private static final byte[] SESSION_AAD = "cn.eado1027.phone/cloud-session/v1".getBytes(StandardCharsets.UTF_8);
    private static final int MAX_RESPONSE = 4 * 1024 * 1024;
    private static final String[] COMMANDS = {"UnLockDoor", "LockDoor", "OpenWindow", "WindowSlit",
            "CloseWindow", "SkyWindowLiftUp", "OpenDormer", "CloseDormer", "OpenEngine",
            "CloseEngine", "FlashLight", "RemoteSearchCar"};
    private final Object stateLock = new Object(), refreshLock = new Object();
    private final Context app;
    private final AtomicFile sessionFile;
    private final VehicleStatusCache statusCache;
    private JSONObject session = new JSONObject();
    private long generation;
    private Set<String> permittedCars = new HashSet<>();
    private volatile String storageWarning;
    private final AtomicBoolean controlInFlight = new AtomicBoolean();
    private String pendingTaskId;
    private long refreshAt, refreshGeneration = -1;
    private final Map<String, ReceiptContext> receipts = new LinkedHashMap<>();
    private static final class ReceiptContext {
        final String command;
        final long generation, sent;
        ReceiptContext(String command, long generation, long sent) {
            this.command = command; this.generation = generation; this.sent = sent;
        }
    }
    private long pendingControlUntil;
    private String pendingAirHandle;
    private final Map<String, AirReceiptContext> airReceipts = new LinkedHashMap<>();
    private final Map<String, CameraMedia> cameraMedia = new LinkedHashMap<>();
    private final SmsRequestState smsRequests = new SmsRequestState();

    /** In-memory request state shared by all screens using this application client. */
    public static final class SmsState {
        public final String phone;
        public final boolean sending, successful;
        public final long retryAfterMillis;
        public final long requestSequence;
        private SmsState(String phone, boolean sending, boolean successful, long retryAfterMillis, long requestSequence) {
            this.phone = phone;
            this.sending = sending;
            this.successful = successful;
            this.retryAfterMillis = retryAfterMillis;
            this.requestSequence = requestSequence;
        }
    }

    /** Clock supplied explicitly so state transitions can be checked without a network. */
    static final class SmsRequestState {
        private static final long COOLDOWN_MILLIS = 60_000;
        private String phone = "";
        private boolean sending, successful;
        private long retryAt, requestId;

        synchronized long begin(String phone, long elapsedMillis) throws IOException {
            if (sending) throw new IOException("验证码正在申请，请勿重复发送");
            long remaining = remaining(elapsedMillis);
            if (remaining > 0) throw new IOException("请在 " + (remaining + 999) / 1000 + " 秒后重新获取验证码");
            this.phone = phone;
            sending = true;
            successful = false;
            retryAt = elapsedMillis + COOLDOWN_MILLIS;
            return ++requestId;
        }

        synchronized void finish(long id, boolean successful, long elapsedMillis) {
            if (!sending || id != requestId) return;
            sending = false;
            this.successful = successful;
            // A timeout can happen after the server sent the SMS. Keep the same
            // cooldown for confirmed and unconfirmed results, without retrying.
            retryAt = elapsedMillis + COOLDOWN_MILLIS;
        }

        synchronized SmsState snapshot(long elapsedMillis) {
            return new SmsState(phone, sending, successful, remaining(elapsedMillis), requestId);
        }

        private long remaining(long elapsedMillis) { return Math.max(0, retryAt - elapsedMillis); }
    }

    public static class ApiException extends IOException {
        public final int code;
        ApiException(String message, int code) { super(message); this.code = code; }
    }
    public static final class SessionExpiredException extends ApiException {
        SessionExpiredException() { super("登录已失效，请重新登录", 2); }
    }
    public static final class SessionChangedException extends IOException {
        SessionChangedException() { super("账号或车辆已切换，请重新读取"); }
    }
    public enum SessionState { VALID, MISSING, EXPIRED }

    /** Small injectable boundary used by the same production startup decision. */
    interface SessionValidationAccess {
        long existingGeneration(); // -1 means no local access token.
        void verifyVehicleAccess(long expectedGeneration) throws IOException;
        void checkGeneration(long expectedGeneration) throws IOException;
        boolean clearExpired(long expectedGeneration) throws IOException;
    }
    private static final class Scope {
        final long generation;
        final String token, refresh, carId;
        final long expiresAt;
        Scope(long generation, JSONObject session) {
            this.generation = generation;
            token = session.optString("token", "");
            refresh = session.optString("refresh", "");
            carId = session.optString("carId", "");
            expiresAt = session.optLong("expiresAt", 0);
        }
    }
    private static final class AirReceiptContext {
        final long generation, dispatchedAt;
        final String carId, taskId;
        final boolean on;
        final long receivedAt;
        AirReceiptContext(Scope scope, boolean on, String taskId, long dispatchedAt, long receivedAt) {
            generation = scope.generation;
            carId = scope.carId;
            this.on = on;
            this.taskId = taskId;
            this.dispatchedAt = dispatchedAt;
            this.receivedAt = receivedAt;
        }
    }
    private static final class CameraMedia {
        final long generation;
        final String carId, image, thumbnail;
        CameraMedia(Scope scope, String image, String thumbnail) {
            generation = scope.generation;
            carId = scope.carId;
            this.image = image;
            this.thumbnail = thumbnail;
        }
    }

    public CloudVehicleClient(Context context) {
        app = context.getApplicationContext();
        DiagnosticJournal.init(app.getNoBackupFilesDir());
        sessionFile = new AtomicFile(new File(context.getApplicationContext().getNoBackupFilesDir(), "cloud-session.enc"));
        statusCache = new VehicleStatusCache(context.getApplicationContext().getNoBackupFilesDir());
        if (sessionFile.getBaseFile().exists()) {
            try { session = readSession(); }
            catch (IOException error) { storageWarning = "本机登录信息无法读取，请重新登录"; }
        }
        String carId = session.optString("carId", "");
        if (!carId.isEmpty()) permittedCars.add(carId);
    }

    /** Application-scoped owner: rotation must not create competing session writers. */
    public static synchronized CloudVehicleClient getInstance(Context context) {
        if (instance == null) instance = new CloudVehicleClient(context);
        return instance;
    }

    public boolean isLoggedIn() { synchronized (stateLock) { return !session.optString("token", "").isEmpty(); } }
    public long sessionGeneration() { synchronized (stateLock) { return generation; } }

    /** No network. An old reading stays explicitly distinct from a new status request. */
    public JSONObject cachedStatus() {
        synchronized (stateLock) { return isLoggedIn() ? statusCache.read(AirTargetStore.scope(session)) : null; }
    }
    public long cachedStatusFetchedAt() {
        synchronized (stateLock) { return isLoggedIn() ? statusCache.fetchedAt(AirTargetStore.scope(session)) : 0; }
    }

    /** Checks account authentication only; never requests vehicle data or wakes the car. */
    public SessionState validateSession() throws IOException {
        return validateSession(new SessionValidationAccess() {
            @Override public long existingGeneration() {
                synchronized (stateLock) { return session.optString("token", "").isEmpty() ? -1 : generation; }
            }
            @Override public void verifyVehicleAccess(long expected) throws IOException {
                Scope initial = scope(false);
                if (initial.generation != expected) throw new SessionChangedException();
                refresh(initial, false);
                Scope fresh = scope(false);
                if (fresh.generation != expected) throw new SessionChangedException();
                readVehicles(fresh); // An empty authenticated list is a valid account.
            }
            @Override public void checkGeneration(long expected) throws IOException {
                synchronized (stateLock) { CloudVehicleClient.this.checkGeneration(expected); }
            }
            @Override public boolean clearExpired(long expected) throws IOException { return logoutIfGeneration(expected); }
        });
    }

    static SessionState validateSession(SessionValidationAccess access) throws IOException {
        long expected = access.existingGeneration();
        if (expected < 0) return SessionState.MISSING;
        try {
            access.verifyVehicleAccess(expected);
            access.checkGeneration(expected);
            return SessionState.VALID;
        } catch (SessionExpiredException expired) {
            if (!access.clearExpired(expected)) throw new SessionChangedException();
            return SessionState.EXPIRED;
        } catch (IOException unavailable) {
            // A temporary outage must not clear credentials. A newer identity
            // must also not receive this older request's routing result.
            access.checkGeneration(expected);
            throw unavailable;
        }
    }
    /** Deliberately excludes access/refresh tokens. */
    public JSONObject sessionInfo() {
        synchronized (stateLock) {
            JSONObject info = new JSONObject();
            for (String key : new String[]{"phone", "carId", "carName", "seriesCode", "seriesName"})
                put(info, key, session.optString(key, ""));
            if (storageWarning != null) put(info, "storageWarning", storageWarning);
            return info;
        }
    }
    public static String[] commands() { return COMMANDS.clone(); }
    public static boolean isSupportedCommand(String command) { return Arrays.asList(COMMANDS).contains(command); }

    public SmsState smsState() { return smsRequests.snapshot(SystemClock.elapsedRealtime()); }

    public void sendCode(String phone) throws IOException {
        requirePhone(phone);
        if (Looper.myLooper() == Looper.getMainLooper()) throw new IOException("请在后台申请短信验证码");
        long requestId = smsRequests.begin(phone, SystemClock.elapsedRealtime());
        boolean successful = false;
        try {
            JSONObject result = http(BASE + "/api/sms/sendAuthcode", "POST", form("phone", phone));
            requireSuccess(result, true);
            successful = true;
        } finally {
            smsRequests.finish(requestId, successful, SystemClock.elapsedRealtime());
        }
    }

    /** Establish credentials; vehicle loading is deliberately a separate read. */
    public JSONObject authenticateSms(String phone, String code) throws IOException {
        requirePhone(phone);
        if (code == null || !code.matches("[0-9]{4,8}")) throw new IOException("请输入正确的短信验证码");
        final long expected;
        synchronized (stateLock) { expected = ++generation; }
        JSONObject result = http(BASE + "/app2/api/oauth2login/token/stageOne", "POST", form("mobile", phone, "vercode", code));
        requireSuccess(result, false);
        JSONObject data = result.optJSONObject("data");
        if (data == null || data.optString("access_token", "").isEmpty()) throw new IOException("服务端未返回登录凭据");
        JSONObject next = new JSONObject();
        put(next, "phone", phone);
        put(next, "token", data.optString("access_token"));
        put(next, "refresh", data.optString("refresh_token", ""));
        put(next, "expiresAt", expiration(data));
        synchronized (stateLock) {
            checkGeneration(expected);
            writeSession(next);
            session = next;
            permittedCars.clear();
            statusCache.clear();
            storageWarning = null;
        }
        return sessionInfo();
    }

    public JSONObject loginSms(String phone, String code) throws IOException {
        authenticateSms(phone, code);
        // Account authentication remains valid even if no vehicle is bound.
        JSONArray cars = vehicles();
        if (cars.length() > 0) {
            JSONObject first = cars.optJSONObject(0);
            if (first != null) selectVehicle(first);
        }
        return sessionInfo();
    }

    public JSONArray vehicles() throws IOException {
        Scope scope = authenticatedScope(false);
        return readVehicles(scope);
    }

    private JSONArray readVehicles(Scope scope) throws IOException {
        JSONObject result = request(scope, "/app2/api/user/cars", "GET", pairs("type", "0"), true);
        requireSuccess(result, false);
        JSONArray list = arrayData(result);
        Set<String> allowed = new HashSet<>();
        for (int i = 0; i < list.length(); i++) {
            JSONObject car = list.optJSONObject(i);
            if (car != null && !car.optString("carId", "").isEmpty()) allowed.add(car.optString("carId"));
        }
        synchronized (stateLock) { checkGeneration(scope.generation); permittedCars = allowed; }
        return list;
    }

    public void selectVehicle(JSONObject car) throws IOException {
        if (car == null) throw new IOException("请选择车辆");
        String id = car.optString("carId", "").trim();
        synchronized (stateLock) {
            if (!isLoggedIn()) throw new SessionExpiredException();
            if (id.isEmpty() || !permittedCars.contains(id)) throw new IOException("请从当前账号车辆列表选择车辆");
            JSONObject next = copy(session);
            put(next, "carId", id);
            put(next, "carName", firstText(car, "carName", "seriesName"));
            put(next, "seriesCode", car.optString("seriesCode", ""));
            put(next, "seriesName", car.optString("seriesName", ""));
            boolean changedVehicle = !id.equals(session.optString("carId", ""));
            writeSession(next);
            session = next;
            generation++;
            if (changedVehicle) statusCache.clear();
        }
    }

    /** Returns only fields actually supplied by the vehicle service. */
    public JSONObject status() throws IOException {
        return readStatus(authenticatedScope(true));
    }
    void scheduledStatus(long identity, String owner) throws IOException {
        Scope current = authenticatedScope(true);
        if (current.generation != identity || !owner.equals(AirTargetStore.scope(sessionInfo()))
                || !VehicleWatch.hourly(app,owner) || VehicleWatch.low(app,owner,cachedStatus())
                || System.currentTimeMillis()-cachedStatusFetchedAt()<VehicleWatch.HOUR
                || Thread.currentThread().isInterrupted()) return;
        readStatus(current);
    }
    private JSONObject readStatus(Scope scope) throws IOException {
        JSONObject result = statusData(request(scope, "/app2/api/car/data", "POST", pairs("carId", scope.carId,
                "keys", "*", "isNev", "0", "senderType", "app", "toast", "false", "ErrorAutoProjectile", "false"), true));
        rememberStatus(scope.generation, result);
        return result;
    }
    private void rememberStatus(long expectedGeneration, JSONObject result) throws IOException {
        synchronized (stateLock) {
            checkGeneration(expectedGeneration);
            if (!isLoggedIn()) throw new SessionExpiredException();
            String key = AirTargetStore.scope(session);
            statusCache.save(key, result, System.currentTimeMillis());
            try { VehicleWatch.reading(app,key,result); } catch (RuntimeException ignored) { }
        }
    }
    public JSONObject location() throws IOException {
        Scope scope = authenticatedScope(true);
        return objectData(request(scope, "/appserver/api/cardata/getCarLocation", "POST",
                pairs("carId", scope.carId, "mapType", "AMap", "loading", "false"), true));
    }

    /** The original endpoint is date ranged; pagination is a local presentation slice. */
    public JSONArray trips(String startDate, String endDate, int pageIndex, int pageSize) throws IOException {
        validateRange(startDate, endDate);
        if (pageIndex < 0 || pageSize < 1 || pageSize > 200) throw new IOException("行程分页参数无效");
        Scope scope = authenticatedScope(true);
        JSONArray all = arrayData(request(scope, "/app2/api/driving", "GET", dateQuery(scope, startDate, endDate), true));
        long offset = (long) pageIndex * pageSize;
        JSONArray page = new JSONArray();
        for (long i = offset; i < all.length() && i < offset + pageSize; i++) page.put(all.opt((int) i));
        return page;
    }
    /** Usually [[longitude, latitude], ...], possibly JSON encoded in data by older servers. */
    public JSONArray track(String startDate, String endDate) throws IOException {
        validateRange(startDate, endDate);
        Scope scope = authenticatedScope(true);
        return pickTrackPoints(request(scope, "/appserver/api/cardata/historyTrackFromDayTableByDate", "POST",
                dateQuery(scope, startDate, endDate), true));
    }

    public void refreshSession() throws IOException { Scope scope = scope(false); refresh(scope, true); }

    /** An old request must never invalidate an account signed in after it started. */
    public boolean logoutIfGeneration(long expected) throws IOException {
        synchronized (stateLock) {
            if (generation != expected) return false;
            logout();
            return true;
        }
    }

    public void logout() throws IOException {
        synchronized (stateLock) {
            String owner = AirTargetStore.scope(session);
            if (!owner.isEmpty()) {
                ControlPin.remove(app,owner);
                if (VehicleWatch.hourly(app,owner)) VehicleWatch.enable(app,owner,false);
            }
            generation++;
            receipts.clear();
            session = new JSONObject();
            permittedCars.clear();
            airReceipts.clear();
            cameraMedia.clear();
            statusCache.clear();
            pendingAirHandle = null;
            sessionFile.delete();
            if (sessionFile.getBaseFile().exists()) throw new IOException("无法清除本机登录信息");
            storageWarning = null;
        }
    }

    /** Explicit caller action only: no retry and no automatic command dispatch. */
    public JSONObject executeCommand(String command, String pin) throws IOException {
        if (!isSupportedCommand(command)) throw new IOException("不支持此车辆指令");
        if (pin == null || !pin.matches("[0-9]{4,12}")) throw new IOException("请输入车辆控制 PIN");
        if (!controlInFlight.compareAndSet(false, true)) throw new IOException("车辆指令正在提交，请勿重复操作");
        try {
            synchronized (stateLock) {
                if (System.currentTimeMillis() < pendingControlUntil)
                    throw new IOException("上一条车辆指令仍待确认，请稍后重试");
            }
            return dispatchCommand(command, pin);
        } finally { controlInFlight.set(false); }
    }

    private interface Read<T> { T run(Scope scope) throws IOException; }

    // Only read requests and preparation can be retried. Never put execute in this helper.
    private <T> T renewable(Scope initial, Read<T> read) throws IOException {
        checkScope(initial);
        try { return read.run(initial); }
        catch (SessionExpiredException expired) {
            Scope fresh = renew(initial);
            try { return read.run(fresh); }
            catch (SessionExpiredException rejected) {
                throw new IOException("续期后授权仍不可用，请重新登录");
            }
        }
    }

    private Scope renew(Scope initial) throws IOException {
        refresh(initial, true);
        Scope fresh = scope(!initial.carId.isEmpty());
        if (fresh.generation != initial.generation || !fresh.carId.equals(initial.carId)) throw new SessionChangedException();
        return fresh;
    }

    private static final class Prepared {
        final Scope scope;
        final String encrypted;
        Prepared(Scope scope, String encrypted) { this.scope = scope; this.encrypted = encrypted; }
    }

    private Prepared prepare(Scope scope, String command, String pin) throws IOException {
        JSONObject verify = http(BASE + "/app2/api/control/createPinVerifyCode", "POST", form("token", scope.token));
        checkScope(scope);
        requireSuccess(verify, false);
        Object challenge = verify.opt("data");
        if (!(challenge instanceof String || challenge instanceof Number) || String.valueOf(challenge).isEmpty())
            throw new IOException("服务端未返回 PIN 验证码");
        JSONObject key = http(BASE + "/app2/api/v2/security/key?" + form("carId", scope.carId, "moblie", "", "token", scope.token), "GET", null);
        checkScope(scope);
        requireSuccess(key, false);
        String publicKey = key.optString("data", "");
        JSONObject payload = new JSONObject();
        put(payload, "pinVerifyCode", challenge);
        put(payload, "cmd", command);
        put(payload, "type", command);
        put(payload, "pin", pin);
        put(payload, "wifiPassword", "");
        String encrypted = encryptCommand(payload.toString().getBytes(StandardCharsets.UTF_8), publicKey);
        return new Prepared(scope, encrypted);
    }

    private JSONObject dispatchCommand(String command, String pin) throws IOException {
        Prepared ready = renewable(authenticatedScope(true), current -> prepare(current, command, pin));
        Scope scope = ready.scope;
        long sent = System.currentTimeMillis();
        synchronized (stateLock) {
            checkGeneration(scope.generation);
            if (!scope.token.equals(session.optString("token"))) throw new IOException("登录已更新，请重新确认指令");
            // A lost response does not establish that the command was never accepted.
            pendingControlUntil = System.currentTimeMillis() + 30_000;
            pendingTaskId = null;
            pendingAirHandle = null;
        }
        JSONObject result;
        try {
            result = http(BASE + "/app2/api/v3/control/execute", "POST",
                    form("carId", scope.carId, "token", scope.token, "isNev", "0", "s", ready.encrypted));
            checkScope(scope);
            if (VehicleOperations.alreadyClosed(result, scope.carId, command)) {
                synchronized (stateLock) { checkGeneration(scope.generation); pendingControlUntil = 0; }
                throw new VehicleCloseSequence.AlreadyClosed(command);
            }
            requireSuccess(result, false);
        } catch (SessionExpiredException rejected) {
            try { renew(scope); }
            catch (SessionChangedException changed) { throw changed; }
            catch (IOException unavailable) { throw new IOException("授权不可用，指令未重发，请核对车况并重新登录"); }
            throw new IOException("登录已续期，指令未重发，请核对车况");
        }
        synchronized (stateLock) {
            checkGeneration(scope.generation);
            String task = VehicleOperations.task(result);
            if (!task.isEmpty()) {
                if (receipts.containsKey(task) && receipts.get(task).generation == scope.generation)
                    throw new IOException("任务编号重复，请通过操作记录核对车况");
                if (receipts.size() >= 20) receipts.remove(receipts.keySet().iterator().next());
                pendingTaskId = task;
                receipts.put(task, new ReceiptContext(command, scope.generation, sent));
            }
        }
        return result;
    }

    public JSONObject controlReceipt(String taskId) throws IOException {
        Scope scope = authenticatedScope(true);
        final ReceiptContext context;
        synchronized (stateLock) {
            checkGeneration(scope.generation);
            context = receipts.get(taskId);
            if (context == null || context.generation != scope.generation)
                throw new IOException("本次任务已失效，请查看操作记录");
        }
        JSONObject result;
        try {
            result = renewable(scope, current -> {
                JSONObject response = http(BASE + "/api/car/getControlInfo", "POST",
                        form("token", current.token, "carId", current.carId, "id", taskId, "isNev", "0"));
                checkScope(current);
                requireSuccess(response, false);
                return response;
            });
        } catch (ApiException failure) {
            if (!VehicleOperations.isDoor(context.command) || failure instanceof SessionExpiredException
                    || failure.code == 403 || failure.code == 401 || failure.code == 2) throw failure;
            JSONObject fallback = VehicleOperations.doorReceipt(historyRows(scope),taskId,scope.carId,context.command,context.sent);
            if (fallback == null) throw failure;
            result = new JSONObject();
            put(result,"code",0);
            put(result,"data",fallback);
        }
        checkScope(scope);
        JSONObject data = result.optJSONObject("data");
        String cmd = context.command;
        if (!VehicleOperations.matches(result, taskId, scope.carId, cmd)
                || data != null && !VehicleOperations.matches(data, taskId, scope.carId, cmd))
            throw new IOException("回执与本次车辆任务不符");
        String state = VehicleOperations.terminal(data);
        if (state.isEmpty() && VehicleOperations.isDoor(cmd)
                && (data == null || System.currentTimeMillis() - context.sent >= 5000)) {
            JSONObject row = VehicleOperations.doorReceipt(historyRows(scope), taskId, scope.carId, cmd, context.sent);
            if (row != null) { data = row; state = VehicleOperations.terminal(row); }
        }
        if (data == null) data = new JSONObject();
        if ("Failed".equals(state) && VehicleOperations.closedReceipt(data, cmd)) state = "VerifiedClosed";
        String label = VehicleOperations.label(cmd);
        if ("Failed".equals(state) && DiagnosticJournal.reason(data).isEmpty()) {
            String detail=DiagnosticJournal.reason(result);
            if (!detail.isEmpty()) put(data,"reason",detail);
        }
        String notice = "VerifiedClosed".equals(state) ? label+"：已确认关闭" : DiagnosticJournal.outcome(label,data);
        put(data,"notice",notice);
        put(data,"handleStatusDesc",DiagnosticJournal.reason(data));
        put(data,"handleStatus",state.isEmpty() ? "Pending" : state);
        put(result,"data",data);
        synchronized (stateLock) {
            checkGeneration(scope.generation);
            if (!state.isEmpty() && taskId.equals(pendingTaskId)) { pendingTaskId = null; pendingControlUntil = 0; }
        }
        return result;
    }

    /** OEM photograph command; code=0 is acceptance, not proof that new photos are uploaded. */
    public JSONObject capture360(String pin) throws IOException {
        if (pin == null || !pin.matches("[0-9]{4,12}")) throw new IOException("请输入车辆控制 PIN");
        if (!controlInFlight.compareAndSet(false, true)) throw new IOException("车辆指令正在提交，请勿重复操作");
        try {
            synchronized (stateLock) {
                if (System.currentTimeMillis() < pendingControlUntil) throw new IOException("上一条车辆指令仍待确认，请稍后重试");
            }
            return dispatchCommand("photograph", pin);
        } finally { controlInFlight.set(false); }
    }

    /** Original media groups, with scoped opaque image handles. Empty results remain empty. */
    public JSONArray cameraPhotos() throws IOException {
        Scope scope = authenticatedScope(true);
        JSONObject response = request(scope, CloudCameraProtocol.MEDIA_PATH, "POST",
                pairs("pageIndex", "0", "pageSize", "40", "carId", scope.carId, "fileType", "1", "ErrorAutoProjectile", "false",
                        "isNev", "0", "deviceId", CloudCameraProtocol.DEVICE_ID), true);
        JSONArray groups = CloudCameraProtocol.groupPhotos(arrayData(response));
        synchronized (stateLock) {
            checkGeneration(scope.generation);
            String[] secrets = cameraSecrets(scope);
            Map<String, CameraMedia> latest = new LinkedHashMap<>();
            for (int i = 0; i < groups.length(); i++) {
                JSONObject group = groups.optJSONObject(i);
                JSONArray items = group == null ? null : group.optJSONArray("items");
                if (items == null) continue;
                for (int j = 0; j < items.length(); j++) {
                    JSONObject item = items.optJSONObject(j);
                    if (item == null) continue;
                    String image = item.optString("url", ""), thumb = item.optString("thumb", "");
                    if (CloudCameraProtocol.containsAccountCredential(image, secrets)) image = "";
                    if (CloudCameraProtocol.containsAccountCredential(thumb, secrets)) thumb = "";
                    String handle = UUID.randomUUID().toString();
                    latest.put(handle, new CameraMedia(scope, image, thumb));
                    put(item, "url", image);
                    put(item, "thumb", thumb);
                    put(item, "mediaHandle", handle);
                    put(item, "imageAvailable", !image.isEmpty() || !thumb.isEmpty());
                }
            }
            cameraMedia.clear();
            cameraMedia.putAll(latest);
        }
        return groups;
    }

    /** Only URLs returned by the last authenticated OEM media read can be loaded. */
    public byte[] cameraImage(String mediaHandle, boolean thumbnail) throws IOException {
        if (Looper.myLooper() == Looper.getMainLooper()) throw new IOException("请在后台读取车辆图片");
        Scope scope = scope(true);
        CameraMedia media;
        String[] secrets;
        synchronized (stateLock) {
            checkGeneration(scope.generation);
            media = cameraMedia.get(mediaHandle);
            if (media == null) throw new IOException("图片列表已更新，请重新选择图片");
            if (media.generation != scope.generation || !media.carId.equals(scope.carId)) throw new SessionChangedException();
            secrets = cameraSecrets(scope);
        }
        String address = thumbnail && !media.thumbnail.isEmpty() ? media.thumbnail
                : !media.image.isEmpty() ? media.image : media.thumbnail;
        byte[] bytes = CloudCameraProtocol.image(address, secrets);
        checkScope(scope);
        return bytes;
    }

    private String[] cameraSecrets(Scope scope) {
        return new String[]{scope.token, scope.refresh, session.optString("token", ""), session.optString("refresh", ""),
                session.optString("openToken", ""), session.optString("openRefresh", "")};
    }

    /** OpenOAuth air control: explicit user action, no PIN and no control replay. */
    public JSONObject executeAir(boolean on) throws IOException {
        return executeAir(on, null);
    }

    /** Optional request temperature; acceptance never changes the reported vehicle state. */
    public JSONObject executeAir(boolean on, Integer temperature) throws IOException {
        validateAirTemperature(on, temperature);
        if (Looper.myLooper() == Looper.getMainLooper()) throw new IOException("请在后台提交车辆指令");
        if (!controlInFlight.compareAndSet(false, true)) throw new IOException("车辆指令正在提交，请勿重复操作");
        final boolean[] dispatched = {false};
        Scope scope = null;
        try {
            synchronized (stateLock) {
                if (System.currentTimeMillis() < pendingControlUntil) throw new IOException("上一条车辆指令仍待确认，请稍后重试");
            }
            scope = authenticatedScope(true);
            final Scope target = scope;
            final JSONObject cached;
            synchronized (stateLock) { checkGeneration(target.generation); cached = copy(session); }
            CloudAirProtocol.Credentials credentials = new CloudAirProtocol.Credentials() {
                private String access = cached.optString("openToken", ""), refresh = cached.optString("openRefresh", "");
                private long expires = cached.optLong("openExpiresAt", 0);
                @Override public String accessToken() { return access; }
                @Override public String refreshToken() { return refresh; }
                @Override public long expiresAt() { return expires; }
                @Override public void save(String nextAccess, String nextRefresh, long nextExpires) throws IOException {
                    synchronized (stateLock) {
                        checkGeneration(target.generation);
                        JSONObject next = copy(session);
                        put(next, "openToken", nextAccess);
                        put(next, "openRefresh", nextRefresh);
                        put(next, "openExpiresAt", nextExpires);
                        writeSession(next);
                        session = next;
                        access = nextAccess; refresh = nextRefresh; expires = nextExpires;
                    }
                }
            };
            CloudAirProtocol.ScopeGuard guard = new CloudAirProtocol.ScopeGuard() {
                @Override public void check() throws IOException { checkScope(target); }
                @Override public void beforeDispatch(long sentAt) throws IOException {
                    synchronized (stateLock) {
                        checkGeneration(target.generation);
                        dispatched[0] = true;
                        pendingControlUntil = System.currentTimeMillis() + 30_000;
                        pendingTaskId = null;
                        pendingAirHandle = null;
                    }
                }
            };
            CloudAirProtocol.Result accepted = CloudAirProtocol.execute(on, temperature, target.token, target.carId, credentials, guard);
            checkScope(target);
            String taskId = airDispatchTaskId(accepted.response);
            String handle = UUID.randomUUID().toString();
            synchronized (stateLock) {
                checkGeneration(target.generation);
                long received = CloudAirProtocol.validWindow(accepted.response) ? accepted.receivedAt : -1;
                airReceipts.put(handle, new AirReceiptContext(target, on, taskId, accepted.dispatchedAt, received));
                while (airReceipts.size() > 8) airReceipts.remove(airReceipts.keySet().iterator().next());
                pendingAirHandle = handle;
                pendingControlUntil = System.currentTimeMillis() + 30_000;
            }
            JSONObject answer = airAcceptedResult(temperature, handle);
            JSONObject direct = accepted.response.optJSONObject("data");
            String cmd = on ? "openAir" : "closeAir";
            boolean consistent = direct == null || (airScope(direct,target.carId,cmd)
                    && (!accepted.response.has("handleStatus") || !direct.has("handleStatus")
                    || VehicleOperations.text(accepted.response,"handleStatus").equalsIgnoreCase(VehicleOperations.text(direct,"handleStatus"))));
            if (direct == null || !direct.has("handleStatus")) direct=accepted.response;
            if (consistent && CloudAirProtocol.validWindow(accepted.response) && !VehicleOperations.terminal(direct).isEmpty()
                    && airScope(accepted.response,target.carId,cmd)) {
                if (DiagnosticJournal.reason(direct).isEmpty()) put(direct,"reason",DiagnosticJournal.reason(accepted.response));
                put(answer,"notice",DiagnosticJournal.outcome(VehicleOperations.label(cmd),direct));
                put(answer,"state","Completed".equals(VehicleOperations.terminal(direct)) ? "completed" : "failed");
                synchronized(stateLock) {
                    if (handle.equals(pendingAirHandle)) { pendingAirHandle=null; pendingControlUntil=0; }
                }
            }
            return answer;
        } catch (IOException error) {
            if (dispatched[0]) synchronized (stateLock) {
                // A timeout after dispatch must not invite an immediate duplicate command.
                if (scope != null && generation == scope.generation)
                    pendingControlUntil = Math.max(pendingControlUntil, System.currentTimeMillis() + 30_000);
            }
            throw error;
        } finally { controlInFlight.set(false); }
    }

    static void validateAirTemperature(boolean on, Integer temperature) throws IOException {
        if (temperature == null) return;
        if (!on) throw new IOException("关闭空调时不能附带请求温度");
        if (temperature < 16 || temperature > 32) throw new IOException("请求温度应为 16 至 32℃ 的整数");
    }

    static JSONObject airAcceptedResult(Integer temperature, String receiptHandle) {
        JSONObject result = new JSONObject();
        put(result, "code", 0);
        put(result, "state", "accepted");
        put(result, "message", "指令已受理，尚未确认执行结果");
        put(result, "receiptHandle", receiptHandle);
        if (temperature != null) put(result, "requestTemperature", temperature);
        return result;
    }

    /** Reads only the private context belonging to this particular accepted air command. */
    public JSONObject airControlReceipt(String receiptHandle) throws IOException {
        final AirReceiptContext context;
        synchronized (stateLock) {
            context = airReceipts.get(receiptHandle);
            if (context == null) throw new IOException("本次空调指令的回执记录已不可用");
            checkGeneration(context.generation);
        }
        Scope scope = scope(true);
        if (scope.generation != context.generation || !scope.carId.equals(context.carId)) throw new SessionChangedException();
        scope = authenticatedScope(true);
        if (scope.generation != context.generation || !scope.carId.equals(context.carId)) throw new SessionChangedException();
        JSONArray history = readAirHistory(scope);
        JSONObject matching = CloudAirProtocol.matchReceipt(history, context.on, context.carId,
                context.taskId, context.dispatchedAt, context.receivedAt);
        JSONObject result = matchedAirResult(matching);
        if (matching!=null) put(result,"notice",DiagnosticJournal.outcome(context.on?"开启空调":"关闭空调",matching));
        synchronized (stateLock) {
            checkGeneration(context.generation);
            if (receiptHandle.equals(pendingAirHandle) && !"pending".equals(result.optString("state"))) {
                pendingAirHandle = null;
                pendingControlUntil = 0;
            }
        }
        return result;
    }

    java.util.List<VehicleOperations> operations() throws IOException {
        Scope current = authenticatedScope(true);
        JSONArray rows = historyRows(current);
        checkScope(current);
        return VehicleOperations.recent(rows, current.carId);
    }

    private JSONArray historyRows(Scope scope) throws IOException {
        checkScope(scope);
        JSONArray rows = VehicleOperations.rows(historyPage(scope, 0, 20));
        if (rows.length() != 0) return rows;
        Scope fresh = authenticatedScope(true);
        checkScope(scope);
        return VehicleOperations.rows(historyPage(fresh, 1, 20));
    }

    private JSONArray readAirHistory(Scope scope) throws IOException {
        return airHistoryData(historyPage(scope, 0, 20));
    }

    private JSONObject historyPage(Scope scope, int page, int size) throws IOException {
        TimeZone zone = TimeZone.getTimeZone("Asia/Shanghai");
        Calendar now = Calendar.getInstance(zone), start = (Calendar) now.clone();
        start.add(Calendar.MONTH, -6);
        SimpleDateFormat date = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT);
        date.setTimeZone(zone);
        JSONObject result = request(scope, "/appserver/api/car/getControlActionHistory", "POST",
                pairs("carId", scope.carId, "pageSize", String.valueOf(size), "page", String.valueOf(page), "startTime", date.format(start.getTime()),
                        "endTime", date.format(now.getTime()), "toast", "false", "ErrorAutoProjectile", "false", "isNev", "0"), true);
        return result;
    }

    static JSONArray airHistoryData(JSONObject result) throws IOException {
        requireSuccess(result, false);
        return VehicleOperations.rows(result);
    }

    private static boolean airScope(JSONObject object,String car,String cmd) {
        for (String key:new String[]{"cmd","tboxCmd"})
            if (object.has(key) && !cmd.equalsIgnoreCase(VehicleOperations.text(object,key))) return false;
        return (!object.has("carId") || car.equals(VehicleOperations.text(object,"carId")))
                && (!object.has("carID") || car.equals(VehicleOperations.text(object,"carID")));
    }

    static String airDispatchTaskId(JSONObject response) {
        String task = VehicleOperations.task(response);
        return task.matches("(?i)null|undefined") || !CloudAirProtocol.validWindow(response) ? "" : task;
    }

    static JSONObject airReceiptResult(String dispatchTaskId, JSONObject matching) {
        JSONObject result = new JSONObject();
        if (dispatchTaskId == null || dispatchTaskId.isEmpty()) {
            put(result,"state","unconfirmed");
            put(result,"message","尚未确认执行结果");
            return result;
        }
        return matchedAirResult(matching);
    }

    private static JSONObject matchedAirResult(JSONObject matching) {
        JSONObject result = new JSONObject();
        String state=VehicleOperations.terminal(matching);
        put(result,"state",state.isEmpty()?"pending":state.toLowerCase(Locale.ROOT));
        put(result,"message",state.isEmpty()?"尚未匹配到本次空调指令的最终回执":DiagnosticJournal.reason(matching));
        return result;
    }

    private Scope authenticatedScope(boolean carRequired) throws IOException {
        Scope initial = scope(carRequired);
        refresh(initial, false);
        Scope fresh = scope(carRequired);
        if (fresh.generation != initial.generation) throw new SessionChangedException();
        return fresh;
    }
    private Scope scope(boolean carRequired) throws IOException {
        synchronized (stateLock) {
            Scope value = new Scope(generation, session);
            if (value.token.isEmpty()) throw new SessionExpiredException();
            if (carRequired && value.carId.isEmpty()) throw new IOException("当前账号未绑定车辆，请先选择车辆");
            return value;
        }
    }
    private void checkScope(Scope scope) throws IOException { synchronized (stateLock) { checkGeneration(scope.generation); } }
    private void checkGeneration(long expected) throws SessionChangedException { if (generation != expected) throw new SessionChangedException(); }

    private void refresh(Scope initial, boolean force) throws IOException {
        if (!force && System.currentTimeMillis() < initial.expiresAt - 60_000) return;
        synchronized (refreshLock) {
            Scope current = scope(false);
            if (current.generation != initial.generation) throw new SessionChangedException();
            if (!initial.token.equals(current.token)) return;
            if (!force && System.currentTimeMillis() < current.expiresAt - 60_000) return;
            long now = SystemClock.elapsedRealtime();
            if (refreshGeneration == current.generation && now - refreshAt < 60_000) {
                if (!force && current.expiresAt > System.currentTimeMillis()) return;
                throw new IOException("登录刚刚续期，请稍后再试或重新登录");
            }
            if (current.refresh.isEmpty()) {
                if (force || current.expiresAt > 0 && System.currentTimeMillis() >= current.expiresAt) throw new SessionExpiredException();
                return; // Older original responses may omit refresh_token; server validates access_token.
            }
            JSONObject result = http(REFRESH + "?" + form("client_id", CLIENT_ID, "refresh_token", current.refresh), "GET", null);
            checkScope(current);
            requireUsableRefresh(result);
            synchronized (stateLock) {
                checkGeneration(current.generation);
                JSONObject next = copy(session);
                put(next, "token", result.optString("access_token"));
                String replacement = result.optString("refresh_token", "");
                if (!replacement.isEmpty() && !"null".equalsIgnoreCase(replacement)) put(next, "refresh", replacement);
                put(next, "expiresAt", expiration(result));
                writeSession(next);
                session = next;
                refreshGeneration = current.generation;
                refreshAt = SystemClock.elapsedRealtime();
            }
        }
    }

    /** Only success is documented here; unknown refresh errors do not prove logout. */
    static void requireUsableRefresh(JSONObject result) throws IOException {
        if ("invalid_grant".equals(result.optString("error"))) throw new SessionExpiredException();
        Object status = result.opt("status_code");
        if (status == null || status == JSONObject.NULL) throw new IOException("登录凭据刷新服务返回格式错误，请稍后重试");
        if (!"0".equals(String.valueOf(status))) {
            int code = result.optInt("status_code", -1);
            throw new ApiException("登录凭据暂时无法刷新，请稍后重试", code);
        }
        if (!(result.opt("access_token") instanceof String) || VehicleOperations.text(result,"access_token").isEmpty()) throw new IOException("登录凭据刷新服务未返回有效数据，请稍后重试");
    }

    private JSONObject request(Scope scope, String path, String method, Map<String, String> query, boolean mayRefresh) throws IOException {
        checkScope(scope);
        if (mayRefresh) return renewable(scope, current -> request(current, path, method, query, false));
        Map<String, String> values = new LinkedHashMap<>(query);
        values.put("token", scope.token);
        JSONObject result = http(BASE + path + "?" + encode(values), method, null);
        checkScope(scope);
        requireSuccess(result, false);
        return result;
    }

    private static Map<String, String> dateQuery(Scope scope, String start, String end) {
        return pairs("carId", scope.carId, "startDate", start, "endDate", end,
                "loading", "false", "toast", "false", "ErrorAutoProjectile", "false");
    }
    private static JSONObject http(String address, String method, String body) throws IOException {
        long started=System.nanoTime();
        int httpStatus=0;
        JSONObject parsed=null;
        if (Looper.myLooper() == Looper.getMainLooper()) throw new IOException("请在后台读取车辆数据");
        CloudProfile.requireEnabled();
        URL url = new URL(address);
        if (!"https".equals(url.getProtocol()) || url.getPort() != -1 || url.getUserInfo() != null
                || !("incallapi.changan.com.cn".equals(url.getHost()) || "m.iov.changan.com.cn".equals(url.getHost())))
            throw new IOException("车辆服务地址无效");
        HttpURLConnection connection = (HttpURLConnection) url.openConnection();
        connection.setInstanceFollowRedirects(false);
        connection.setConnectTimeout(10_000);
        connection.setReadTimeout(20_000);
        connection.setUseCaches(false);
        connection.setRequestMethod(method);
        connection.setRequestProperty("Accept", "application/json, text/plain, */*");
        connection.setRequestProperty("vcs-app-id", CloudProfile.APP_ID);
        connection.setRequestProperty("X-Requested-With", CloudProfile.PACKAGE_NAME);
        connection.setRequestProperty("User-Agent", CloudProfile.AGENT);
        try {
            if (body != null) {
                byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                connection.setDoOutput(true);
                connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
                connection.setFixedLengthStreamingMode(bytes.length);
                try (OutputStream out = connection.getOutputStream()) { out.write(bytes); }
            }
            httpStatus = connection.getResponseCode();
            InputStream stream = httpStatus >= 400 ? connection.getErrorStream() : connection.getInputStream();
            if (stream != null) try (InputStream in=stream) {
                byte[] bytes = readLimited(in,MAX_RESPONSE);
                try { parsed=new JSONObject(new String(bytes, StandardCharsets.UTF_8)); }
                catch (JSONException invalid) { /* keep HTTP error handling independent of body */ }
            }
            if (httpStatus == 401) {
                if (address.startsWith(REFRESH + "?")) throw new IOException("续期服务暂不可用，请稍后重试或重新登录");
                throw new SessionExpiredException();
            }
            if (httpStatus < 200 || httpStatus >= 300) {
                String reason = url.getPath().endsWith("/execute") ? DiagnosticJournal.reason(parsed) : "";
                if (httpStatus==403) throw new ApiException(reason.isEmpty()?"该功能未获授权":reason,403);
                if (!reason.isEmpty()) throw new ApiException(reason,httpStatus);
                throw new IOException("车辆服务请求失败（HTTP " + httpStatus + "）");
            }
            if (parsed == null) throw new IOException("车辆服务返回格式错误");
            return parsed;
        } catch (javax.net.ssl.SSLException error) {
            throw new IOException("车辆服务安全连接失败，请检查手机日期和网络");
        } catch (java.net.SocketTimeoutException error) {
            throw new IOException("车辆服务连接超时，请稍后重试");
        } finally {
            connection.disconnect();
            DiagnosticJournal.response(url.getPath(),httpStatus,started,parsed);
        }
    }

    static void requireSuccess(JSONObject json, boolean allow200) throws IOException {
        int code = json.optInt("code", -1);
        if (allow200 && json.optBoolean("success", false)) return;
        if (VehicleOperations.expired(json)) throw new SessionExpiredException();
        if (code == 0 || allow200 && code == 200) return;
        String message = DiagnosticJournal.reason(json);
        if (message.isEmpty()) message = "引力域未提供具体原因";
        throw new ApiException(message + "（" + code + "）", code);
    }
    static JSONObject objectData(JSONObject json) throws IOException {
        requireSuccess(json, false);
        JSONObject data = json.optJSONObject("data");
        if (data == null) throw new IOException("车辆服务未返回有效数据");
        return data;
    }
    /** An empty successful envelope is not a new vehicle reading. */
    static JSONObject statusData(JSONObject json) throws IOException {
        JSONObject data = objectData(json);
        if (data.length() == 0) throw new IOException("车辆服务未返回车况，请稍后刷新");
        return data;
    }
    private static JSONArray arrayData(JSONObject json) throws IOException {
        requireSuccess(json, false);
        Object value = json.opt("data");
        if (value instanceof JSONArray) return (JSONArray) value;
        if (value instanceof String) {
            try { return new JSONArray((String) value); }
            catch (JSONException invalid) { throw new IOException("车辆服务返回列表格式错误"); }
        }
        if (value == null || value == JSONObject.NULL) return new JSONArray();
        throw new IOException("车辆服务返回列表格式错误");
    }

    /** Mirrors the original web's wrapper search, then validates geographic bounds. */
    static JSONArray pickTrackPoints(Object value) throws IOException {
        return pickTrackPoints(value, 0);
    }
    private static JSONArray pickTrackPoints(Object value, int depth) throws IOException {
        if (depth > 4 || value == null || value == JSONObject.NULL) return new JSONArray();
        if (value instanceof String) {
            String text = ((String) value).trim();
            if (text.isEmpty() || "null".equals(text)) return new JSONArray();
            try {
                if (text.startsWith("[")) value = new JSONArray(text);
                else if (text.startsWith("{")) value = new JSONObject(text);
                else return new JSONArray();
            } catch (JSONException invalid) { throw new IOException("车辆服务返回轨迹格式错误"); }
        }
        JSONArray best = new JSONArray();
        if (value instanceof JSONArray) {
            JSONArray rows = (JSONArray) value;
            Double previousLng = null, previousLat = null;
            for (int i = 0; i < rows.length(); i++) {
                Object row = rows.opt(i);
                Double lng = null, lat = null;
                if (row instanceof JSONObject) {
                    lng = firstNumber((JSONObject) row, "lng", "longitude", "lon", "x", "gcjLng");
                    lat = firstNumber((JSONObject) row, "lat", "latitude", "y", "gcjLat");
                } else if (row instanceof JSONArray) {
                    lng = finiteNumber(((JSONArray) row).opt(0));
                    lat = finiteNumber(((JSONArray) row).opt(1));
                }
                if (lng == null || lat == null || lng == 0 || lat == 0 || Math.abs(lng) > 180 || Math.abs(lat) > 90) continue;
                if (previousLng != null && lng.equals(previousLng) && lat.equals(previousLat)) continue;
                best.put(new JSONArray().put(lng).put(lat));
                previousLng = lng; previousLat = lat;
            }
        } else if (value instanceof JSONObject) {
            JSONObject object = (JSONObject) value;
            for (String key : new String[]{"data", "list", "trackList", "points", "track", "result", "rows"}) {
                JSONArray candidate = pickTrackPoints(object.opt(key), depth + 1);
                if (candidate.length() > best.length()) best = candidate;
            }
        }
        return best;
    }
    private static Double firstNumber(JSONObject object, String... keys) {
        for (String key : keys) {
            Double number = finiteNumber(object.opt(key));
            if (number != null && number != 0) return number;
        }
        return null;
    }
    private static Double finiteNumber(Object value) {
        if (!(value instanceof Number || value instanceof String)) return null;
        try {
            double number = Double.parseDouble(String.valueOf(value).trim());
            return Double.isFinite(number) ? number : null;
        } catch (NumberFormatException invalid) { return null; }
    }
    private static long expiration(JSONObject data) {
        long seconds = data.optLong("expires_in", 7200);
        if (seconds < 1 || seconds > 31_536_000) seconds = 7200;
        return System.currentTimeMillis() + seconds * 1000;
    }
    static String form(String... fields) throws IOException { return encode(pairs(fields)); }
    private static Map<String, String> pairs(String... fields) {
        if (fields.length % 2 != 0) throw new IllegalArgumentException("field pairs");
        Map<String, String> result = new LinkedHashMap<>();
        for (int i = 0; i < fields.length; i += 2) result.put(fields[i], fields[i + 1]);
        return result;
    }
    private static String encode(Map<String, String> values) throws IOException {
        StringBuilder result = new StringBuilder();
        for (Map.Entry<String, String> value : values.entrySet()) {
            if (result.length() > 0) result.append('&');
            result.append(URLEncoder.encode(value.getKey(), "UTF-8")).append('=')
                    .append(URLEncoder.encode(value.getValue(), "UTF-8"));
        }
        return result.toString();
    }
    private static void requirePhone(String phone) throws IOException {
        if (phone == null || !phone.matches("1[0-9]{10}")) throw new IOException("请输入 11 位手机号码");
    }
    static void validateRange(String start, String end) throws IOException {
        long first = parseDate(start), last = parseDate(end);
        if (first > last) throw new IOException("开始日期不能晚于结束日期");
    }
    private static long parseDate(String value) throws IOException {
        if (value != null && value.length() <= 23) {
            for (String format : new String[]{"yyyy-MM-dd", "yyyy-MM-dd HH:mm:ss", "yyyy-MM-dd HH:mm:ss.SSS"}) {
                SimpleDateFormat parser = new SimpleDateFormat(format, Locale.ROOT);
                parser.setLenient(false);
                parser.setTimeZone(TimeZone.getTimeZone("Asia/Shanghai"));
                ParsePosition position = new ParsePosition(0);
                java.util.Date date = parser.parse(value, position);
                if (date != null && position.getIndex() == value.length()) return date.getTime();
            }
        }
        throw new IOException("日期格式应为 yyyy-MM-dd 或 yyyy-MM-dd HH:mm:ss");
    }
    static String encryptCommand(byte[] plain, String publicKey) throws IOException {
        try {
            String text = publicKey.replace("-----BEGIN PUBLIC KEY-----", "").replace("-----END PUBLIC KEY-----", "").replaceAll("\\s", "");
            PublicKey key = KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(text)));
            Cipher cipher = Cipher.getInstance("RSA/ECB/OAEPPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key, new OAEPParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA256, PSource.PSpecified.DEFAULT));
            return Base64.getEncoder().encodeToString(cipher.doFinal(plain));
        } catch (GeneralSecurityException | IllegalArgumentException error) { throw new IOException("车辆指令加密失败"); }
    }

    private JSONObject readSession() throws IOException {
        try (InputStream in = sessionFile.openRead()) {
            byte[] content = readLimited(in, 65536);
            if (content.length < 1 + 12 + 16 || content[0] != 1) throw new IOException("登录信息格式错误");
            byte[] iv = Arrays.copyOfRange(content, 1, 13);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, sessionKey(false), new GCMParameterSpec(128, iv));
            cipher.updateAAD(SESSION_AAD);
            return new JSONObject(new String(cipher.doFinal(content, 13, content.length - 13), StandardCharsets.UTF_8));
        } catch (GeneralSecurityException | JSONException error) { throw new IOException("登录信息无法解密"); }
    }
    private void writeSession(JSONObject value) throws IOException {
        byte[] encrypted;
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, sessionKey(true));
            cipher.updateAAD(SESSION_AAD);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            out.write(1);
            out.write(cipher.getIV());
            out.write(cipher.doFinal(value.toString().getBytes(StandardCharsets.UTF_8)));
            encrypted = out.toByteArray();
        } catch (GeneralSecurityException error) { throw new IOException("无法安全保存登录信息"); }
        FileOutputStream output = sessionFile.startWrite();
        try { output.write(encrypted); sessionFile.finishWrite(output); }
        catch (IOException error) { sessionFile.failWrite(output); throw new IOException("无法保存登录信息"); }
    }
    private static SecretKey sessionKey(boolean create) throws GeneralSecurityException, IOException {
        KeyStore keyStore = KeyStore.getInstance("AndroidKeyStore");
        keyStore.load(null);
        java.security.Key key = keyStore.getKey(KEY_ALIAS, null);
        if (key instanceof SecretKey) return (SecretKey) key;
        if (!create) throw new IOException("本机登录密钥不可用");
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true).build());
        return generator.generateKey();
    }
    private static byte[] readLimited(InputStream input, int limit) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] chunk = new byte[8192];
        for (int count; (count = input.read(chunk)) != -1;) {
            if (output.size() + count > limit) throw new IOException("车辆服务返回数据过大");
            output.write(chunk, 0, count);
        }
        return output.toByteArray();
    }
    private static JSONObject copy(JSONObject original) throws IOException {
        try { return new JSONObject(original.toString()); }
        catch (JSONException error) { throw new IOException("登录信息格式错误"); }
    }
    private static void put(JSONObject json, String key, Object value) {
        try { json.put(key, value); }
        catch (JSONException impossible) { throw new IllegalArgumentException("JSON value"); }
    }
    private static String firstText(JSONObject json, String... keys) {
        for (String key : keys) {
            String value = json.optString(key, "");
            if (!value.isEmpty() && !"null".equals(value)) return value;
        }
        return "";
    }
}
