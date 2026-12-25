package cn.eado1027.phone;

import android.content.Context;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.File;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.spec.MGF1ParameterSpec;
import java.util.Arrays;
import java.util.Base64;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.crypto.Cipher;
import javax.crypto.spec.OAEPParameterSpec;
import javax.crypto.spec.PSource;

/** Run inside a separate test APK: no network and no production package data. */
public final class CloudVehicleClientChecks {
    private interface Checked { void run() throws Exception; }
    private static int checks;
    private static void check(boolean result, String message) {
        checks++;
        if (!result) throw new AssertionError(message);
    }
    private static void rejects(Checked operation, String message) throws Exception {
        checks++;
        try { operation.run(); }
        catch (IOException expected) { return; }
        throw new AssertionError(message);
    }

    public static void main(String[] args) throws Exception {
        checks = 0;
        protocolChecks();
        System.out.println(checks + " cloud client protocol checks passed");
    }

    private static void protocolChecks() throws Exception {
        check("mobile=13800000000&vercode=1%2B2%26token%3Dx+%E4%B8%AD".equals(
                CloudVehicleClient.form("mobile", "13800000000", "vercode", "1+2&token=x 中")), "form encoding");
        CloudVehicleClient.validateRange("2026-12-08", "2026-12-08");
        CloudVehicleClient.validateRange("2024-02-29 00:00:00", "2024-02-29 23:59:59");
        rejects(() -> CloudVehicleClient.validateRange("2026-02-29", "2026-03-01"), "invalid leap date");
        rejects(() -> CloudVehicleClient.validateRange("2026-12-09", "2026-12-08"), "reversed range");
        rejects(() -> CloudVehicleClient.validateRange("2026-12-08&token=x", "2026-12-08"), "date injection");
        rejects(() -> CloudVehicleClient.validateRange(null, "2026-12-08"), "missing date");
        check(CloudVehicleClient.isSupportedCommand("CloseWindow"), "confirmed PIN command");
        check(!CloudVehicleClient.isSupportedCommand("openAir"), "OpenOAuth not sent through PIN path");
        check(!CloudVehicleClient.isSupportedCommand("LockDoor&carId=other"), "command injection");
        String[] commands = CloudVehicleClient.commands(); commands[0] = "invalid";
        check(CloudVehicleClient.isSupportedCommand("UnLockDoor"), "command list defensive copy");

        JSONObject reported = new JSONObject().put("code", 0).put("data", new JSONObject()
                .put("remainingFuel", 0).put("engineStatus", 99).put("driverDoorLock", 0));
        JSONObject data = CloudVehicleClient.objectData(reported);
        check(data.has("remainingFuel") && data.getInt("remainingFuel") == 0, "reported zero preserved");
        check(!data.has("voltage") && !data.has("online"), "missing fields remain missing");
        check(data.getInt("engineStatus") == 99, "unknown engine status preserved");
        rejects(() -> CloudVehicleClient.objectData(new JSONObject().put("code", 0)), "missing vehicle data rejected");
        CloudVehicleClient.requireSuccess(new JSONObject().put("success", true), true);
        CloudVehicleClient.requireSuccess(new JSONObject().put("code", 200), true);
        rejects(() -> CloudVehicleClient.requireSuccess(new JSONObject().put("success", true), false), "login requires code");
        try { CloudVehicleClient.requireSuccess(new JSONObject().put("code", 2), false); throw new AssertionError("auth expiry"); }
        catch (CloudVehicleClient.SessionExpiredException expected) { checks++; }
        try {
            CloudVehicleClient.requireSuccess(new JSONObject().put("code", 40304).put("msg", "验证码错误"), false);
            throw new AssertionError("SMS rejection accepted");
        } catch (CloudVehicleClient.ApiException expected) {
            check(expected.code == 40304 && !(expected instanceof CloudVehicleClient.SessionExpiredException),
                    "40304 remains API rejection, not session expiry");
            check(expected.getMessage().contains("40304"), "server rejection code retained");
        }
        smsRequestChecks();
        sessionValidationChecks();
        airReceiptChecks();
        airTemperatureChecks();

        JSONObject wrapped = new JSONObject().put("data", new JSONObject().put("trackList", new JSONArray()
                .put(new JSONObject().put("lng", "116.3").put("lat", "39.9"))
                .put(new JSONObject().put("longitude", 116.31).put("latitude", 39.91))
                .put(new JSONObject().put("lng", "NaN").put("lat", 39.9))
                .put(new JSONObject().put("lng", true).put("lat", 39.9))
                .put(new JSONObject().put("lng", 181).put("lat", 39.9))));
        JSONArray points = CloudVehicleClient.pickTrackPoints(wrapped);
        check(points.length() == 2, "wrapped alias points; invalid values rejected");
        check(points.getJSONArray(0).getDouble(0) == 116.3 && points.getJSONArray(0).getDouble(1) == 39.9, "longitude before latitude");
        JSONArray pairs = CloudVehicleClient.pickTrackPoints("[[116.3,39.9],[116.3,39.9],[116.4,40.0],[0,0]]");
        check(pairs.length() == 2, "JSON pair arrays deduplicate and reject zero");
        JSONObject alternatives = new JSONObject().put("data", new JSONArray().put(new JSONObject().put("lng", 1).put("lat", 2)))
                .put("result", new JSONObject().put("rows", pairs));
        check(CloudVehicleClient.pickTrackPoints(alternatives).length() == 2, "largest valid candidate selected");
        check(CloudVehicleClient.pickTrackPoints(new JSONObject().put("data", JSONObject.NULL)).length() == 0, "empty track accepted");

        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA"); generator.initialize(2048);
        KeyPair keys = generator.generateKeyPair();
        byte[] payload = "{\"pinVerifyCode\":\"challenge\",\"cmd\":\"LockDoor\",\"type\":\"LockDoor\",\"pin\":\"123456\",\"wifiPassword\":\"\"}"
                .getBytes(StandardCharsets.UTF_8);
        String encrypted = CloudVehicleClient.encryptCommand(payload, Base64.getEncoder().encodeToString(keys.getPublic().getEncoded()));
        check(!encrypted.contains("\n") && !encrypted.contains("\r"), "RSA base64 has no wrap");
        Cipher decrypt = Cipher.getInstance("RSA/ECB/OAEPPadding");
        decrypt.init(Cipher.DECRYPT_MODE, keys.getPrivate(), new OAEPParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA256, PSource.PSpecified.DEFAULT));
        check(Arrays.equals(payload, decrypt.doFinal(Base64.getDecoder().decode(encrypted))), "OAEP SHA256 and MGF1 SHA256 round trip");
        rejects(() -> CloudVehicleClient.encryptCommand(payload, "invalid"), "invalid public key rejected");

    }

    private static void smsRequestChecks() throws Exception {
        CloudVehicleClient.SmsRequestState state = new CloudVehicleClient.SmsRequestState();
        CloudVehicleClient.SmsState fresh = state.snapshot(1_000);
        check(fresh.phone.isEmpty() && !fresh.sending && !fresh.successful && fresh.retryAfterMillis == 0
                && fresh.requestSequence == 0, "initial SMS state");
        long first = state.begin("13800000000", 1_000);
        CloudVehicleClient.SmsState pending = state.snapshot(1_500);
        check(pending.phone.equals("13800000000") && pending.sending && !pending.successful,
                "pending request bound to its phone");
        check(pending.requestSequence == first && first > fresh.requestSequence, "new SMS attempt advances sequence");
        rejects(() -> state.begin("13800000000", 1_500), "same-phone concurrent SMS blocked");
        rejects(() -> state.begin("13900000000", 1_500), "changing phone cannot bypass in-flight SMS");
        rejects(() -> state.begin("13900000000", 100_000), "in-flight guard outlives cooldown");
        state.finish(first, true, 2_000);
        CloudVehicleClient.SmsState sent = state.snapshot(2_000);
        check(!sent.sending && sent.successful && sent.phone.equals("13800000000") && sent.retryAfterMillis == 60_000,
                "successful SMS binds phone and starts full cooldown");
        rejects(() -> state.begin("13900000000", 61_999), "cooldown cannot be bypassed with another phone");
        check(state.snapshot(62_000).retryAfterMillis == 0, "cooldown boundary expires");
        long second = state.begin("13900000000", 62_000);
        check(state.snapshot(62_000).requestSequence == second && second > first, "new code sequence survives screen recreation");
        state.finish(first, true, 62_001);
        check(state.snapshot(62_001).sending && !state.snapshot(62_001).successful,
                "late old completion cannot overwrite newer request");
        state.finish(second, false, 63_000);
        CloudVehicleClient.SmsState uncertain = state.snapshot(63_000);
        check(uncertain.phone.equals("13900000000") && !uncertain.sending && !uncertain.successful
                        && uncertain.retryAfterMillis == 60_000,
                "uncertain network result retains attempted phone and cooldown");
        rejects(() -> state.begin("13900000000", 63_001), "uncertain network result cannot immediately resend");
        state.finish(second, true, 64_000);
        check(!state.snapshot(64_000).successful, "duplicate completion cannot change failed result");
        check(sent.phone.equals("13800000000") && sent.successful && !sent.sending,
                "SMS snapshots remain immutable across new requests");
        long third = state.begin("13900000000", 123_000);
        check(third > second && state.snapshot(123_000).requestSequence == third,
                "same-phone new code advances sequence so UI can clear stale input");
        state.finish(third, true, 124_000);

        CloudVehicleClient.SmsRequestState parallel = new CloudVehicleClient.SmsRequestState();
        CountDownLatch ready = new CountDownLatch(12), go = new CountDownLatch(1);
        AtomicInteger accepted = new AtomicInteger(), refused = new AtomicInteger();
        Thread[] threads = new Thread[12];
        for (int i = 0; i < threads.length; i++) {
            final String phone = i % 2 == 0 ? "13800000000" : "13900000000";
            threads[i] = new Thread(() -> {
                ready.countDown();
                try { go.await(); parallel.begin(phone, 1_000); accepted.incrementAndGet(); }
                catch (IOException expected) { refused.incrementAndGet(); }
                catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
            });
            threads[i].start();
        }
        ready.await(); go.countDown();
        for (Thread thread : threads) thread.join();
        check(accepted.get() == 1 && refused.get() == 11 && parallel.snapshot(1_000).sending,
                "concurrent screens reserve only one SMS request");
    }

    private static final class ValidationFake implements CloudVehicleClient.SessionValidationAccess {
        boolean present = true;
        long generation = 7;
        int reads, clears;
        Checked response = () -> {};
        @Override public long existingGeneration() { return present ? generation : -1; }
        @Override public void verifyVehicleAccess(long expected) throws IOException {
            reads++;
            try { response.run(); }
            catch (IOException error) { throw error; }
            catch (Exception error) { throw new IOException(error); }
        }
        @Override public void checkGeneration(long expected) throws IOException {
            if (generation != expected) throw new CloudVehicleClient.SessionChangedException();
        }
        @Override public boolean clearExpired(long expected) {
            if (generation != expected) return false;
            clears++; present = false; generation++; return true;
        }
    }

    private static void sessionValidationChecks() throws Exception {
        ValidationFake missing = new ValidationFake(); missing.present = false;
        check(CloudVehicleClient.validateSession(missing) == CloudVehicleClient.SessionState.MISSING
                        && missing.reads == 0 && missing.clears == 0,
                "missing session routes to login without a network read");
        ValidationFake valid = new ValidationFake();
        valid.response = () -> CloudVehicleClient.requireSuccess(new JSONObject().put("code", 0).put("data", new JSONArray()), false);
        check(CloudVehicleClient.validateSession(valid) == CloudVehicleClient.SessionState.VALID
                        && valid.reads == 1 && valid.clears == 0 && valid.present,
                "authenticated account with empty vehicle list enters home");
        ValidationFake expired = new ValidationFake();
        expired.response = () -> { throw new CloudVehicleClient.SessionExpiredException(); };
        check(CloudVehicleClient.validateSession(expired) == CloudVehicleClient.SessionState.EXPIRED
                        && expired.clears == 1 && !expired.present,
                "confirmed expiry atomically clears the same session and routes to login");
        ValidationFake offline = new ValidationFake();
        IOException timeout = new IOException("synthetic network unavailable");
        offline.response = () -> { throw timeout; };
        try { CloudVehicleClient.validateSession(offline); throw new AssertionError("outage routed as valid"); }
        catch (IOException expected) { check(expected == timeout && offline.clears == 0 && offline.present,
                "network failure keeps credentials and remains a retry error"); }
        ValidationFake rejected = new ValidationFake();
        rejected.response = () -> CloudVehicleClient.requireSuccess(new JSONObject().put("code", 40304), false);
        try { CloudVehicleClient.validateSession(rejected); throw new AssertionError("business refusal routed as valid"); }
        catch (CloudVehicleClient.ApiException expected) { check(expected.code == 40304 && rejected.clears == 0 && rejected.present,
                "unrelated service business rejection does not log out"); }
        ValidationFake staleExpiry = new ValidationFake();
        staleExpiry.response = () -> { staleExpiry.generation++; throw new CloudVehicleClient.SessionExpiredException(); };
        try { CloudVehicleClient.validateSession(staleExpiry); throw new AssertionError("stale expiry returned login route"); }
        catch (CloudVehicleClient.SessionChangedException expected) { check(staleExpiry.present && staleExpiry.clears == 0,
                "old expiry cannot clear a newer login"); }
        ValidationFake staleSuccess = new ValidationFake();
        staleSuccess.response = () -> staleSuccess.generation++;
        try { CloudVehicleClient.validateSession(staleSuccess); throw new AssertionError("stale validation success entered home"); }
        catch (CloudVehicleClient.SessionChangedException expected) { check(staleSuccess.clears == 0, "old success cannot route a newer identity"); }
        ValidationFake staleOutage = new ValidationFake();
        staleOutage.response = () -> { staleOutage.generation++; throw timeout; };
        try { CloudVehicleClient.validateSession(staleOutage); throw new AssertionError("old outage applied to newer identity"); }
        catch (CloudVehicleClient.SessionChangedException expected) { check(staleOutage.present && staleOutage.clears == 0,
                "old network failure is discarded after account switch"); }
        ValidationFake refreshUnavailable = new ValidationFake();
        refreshUnavailable.response = () -> CloudVehicleClient.requireUsableRefresh(new JSONObject().put("status_code", 500));
        try { CloudVehicleClient.validateSession(refreshUnavailable); throw new AssertionError("unknown refresh response accepted"); }
        catch (CloudVehicleClient.ApiException expected) { check(refreshUnavailable.present && refreshUnavailable.clears == 0,
                "unknown refresh failure preserves the primary session"); }
        rejects(() -> CloudVehicleClient.requireUsableRefresh(new JSONObject().put("status_code", 0)),
                "malformed refresh success does not establish authentication");
        CloudVehicleClient.requireUsableRefresh(new JSONObject().put("status_code", "0").put("access_token", "synthetic-only"));
        check(true, "documented refresh success accepted");
    }

    private static void airReceiptChecks() throws Exception {
        check("unconfirmed".equals(CloudVehicleClient.airReceiptResult("", new JSONObject().put("handleStatus", "Completed")).getString("state")),
                "no dispatched task ID cannot report a nearby success as this command's completion");
        check("unconfirmed".equals(CloudVehicleClient.airReceiptResult("", new JSONObject().put("handleStatus", "RunFailure")).getString("state")),
                "no dispatched task ID cannot attribute another failure to this command");
        check("air-task-123".equals(CloudVehicleClient.airDispatchTaskId(new JSONObject().put("data", new JSONObject().put("taskId", "air-task-123")))),
                "only explicit dispatched task ID is used for association");
        check(CloudVehicleClient.airDispatchTaskId(new JSONObject().put("data", new JSONObject().put("id", "unrelated-row"))).isEmpty(),
                "generic response ID is not substituted for task ID");
        check(CloudVehicleClient.airDispatchTaskId(new JSONObject().put("data", new JSONObject().put("taskId", JSONObject.NULL))).isEmpty(),
                "null task ID remains unconfirmed");
        check(CloudVehicleClient.airDispatchTaskId(new JSONObject().put("data", new JSONObject().put("taskId", "0"))).isEmpty(),
                "placeholder task ID remains unconfirmed");
        JSONArray records = new JSONArray().put(new JSONObject().put("taskId", "synthetic-task").put("handleStatus", "Completed"));
        JSONObject wrapped = new JSONObject().put("code", 0).put("data", new JSONObject().put("data", records));
        check(CloudVehicleClient.airHistoryData(wrapped).length() == 1, "air history exact nested data array");
        check(CloudVehicleClient.airHistoryData(new JSONObject().put("code", 0).put("data", new JSONObject().put("data", new JSONArray()))).length() == 0,
                "empty air history is valid");
        check(CloudVehicleClient.airHistoryData(new JSONObject().put("code",0).put("data",records)).length()==1,
                "direct operation history array accepted");
        rejects(() -> CloudVehicleClient.airHistoryData(new JSONObject().put("code", 0).put("data", new JSONObject().put("data", "unexpected"))),
                "non-array air history rejected");
        check("pending".equals(CloudVehicleClient.airReceiptResult("synthetic-task", null).getString("state")), "missing associated receipt stays pending");
        check("pending".equals(CloudVehicleClient.airReceiptResult("synthetic-task", new JSONObject().put("handleStatus", "Running").put("resultDesc", "processing")).getString("state")),
                "running air command is not reported as failure");
        check("pending".equals(CloudVehicleClient.airReceiptResult("synthetic-task", new JSONObject().put("handleStatus", "Unexpected").put("resultDesc", "unclear")).getString("state")),
                "unknown air receipt state remains unconfirmed");
        check("completed".equals(CloudVehicleClient.airReceiptResult("synthetic-task", new JSONObject().put("handleStatus", "Completed")).getString("state")),
                "associated Completed receipt is terminal success");
        check("failed".equals(CloudVehicleClient.airReceiptResult("synthetic-task", new JSONObject().put("handleStatus", "RunFailure")).getString("state")),
                "associated explicit RunFailure is terminal failure");
    }

    private static void airTemperatureChecks() throws Exception {
        CloudVehicleClient.validateAirTemperature(true, null);
        CloudVehicleClient.validateAirTemperature(false, null);
        CloudVehicleClient.validateAirTemperature(true, 16);
        CloudVehicleClient.validateAirTemperature(true, 24);
        CloudVehicleClient.validateAirTemperature(true, 32);
        rejects(() -> CloudVehicleClient.validateAirTemperature(true, 15), "below client request temperature range rejected");
        rejects(() -> CloudVehicleClient.validateAirTemperature(true, 33), "above client request temperature range rejected");
        rejects(() -> CloudVehicleClient.validateAirTemperature(true, Integer.MIN_VALUE), "overflow-like low request temperature rejected");
        rejects(() -> CloudVehicleClient.validateAirTemperature(true, Integer.MAX_VALUE), "overflow-like high request temperature rejected");
        rejects(() -> CloudVehicleClient.validateAirTemperature(false, 24), "close command cannot carry request temperature");
        JSONObject defaultSwitch = CloudVehicleClient.airAcceptedResult(null, "opaque-default");
        check(!defaultSwitch.has("requestTemperature") && "accepted".equals(defaultSwitch.getString("state")),
                "default switch preserves omitted temperature request");
        JSONObject requested = CloudVehicleClient.airAcceptedResult(24, "opaque-temp");
        check(requested.getInt("requestTemperature") == 24 && "opaque-temp".equals(requested.getString("receiptHandle")),
                "accepted result describes only the submitted request temperature");
        check(!requested.has("temperature") && !requested.has("air") && !requested.has("vehicleStatus")
                        && "accepted".equals(requested.getString("state")) && requested.getString("message").contains("尚未确认"),
                "request temperature is never a reported vehicle value or completed result");
    }

    public static String run(Context context) throws Exception {
        if ("cn.eado1027.phone".equals(context.getPackageName()))
            throw new IllegalStateException("Run in a separate test package");
        checks = 0;
        protocolChecks();
        CloudVehicleClient client = new CloudVehicleClient(context);
        Field inFlightField = CloudVehicleClient.class.getDeclaredField("controlInFlight");
        Field pendingUntilField = CloudVehicleClient.class.getDeclaredField("pendingControlUntil");
        inFlightField.setAccessible(true); pendingUntilField.setAccessible(true);
        AtomicBoolean controlFlag = (AtomicBoolean) inFlightField.get(client);
        controlFlag.set(true);
        pendingUntilField.setLong(client, 9_876_543L);
        try { client.executeAir(false, 24); throw new AssertionError("close with temperature accepted"); }
        catch (IOException expected) { check(expected.getMessage().contains("温度") && controlFlag.get()
                        && pendingUntilField.getLong(client) == 9_876_543L,
                "invalid close temperature rejected before touching an existing in-flight guard"); }
        controlFlag.set(false);
        try { client.executeAir(true, 33); throw new AssertionError("out-of-range temperature accepted"); }
        catch (IOException expected) { check(expected.getMessage().contains("温度") && !controlFlag.get()
                        && pendingUntilField.getLong(client) == 9_876_543L,
                "invalid open temperature rejected before thread/network/session checks or cooldown mutation"); }
        pendingUntilField.setLong(client, 0);
        rejects(() -> client.sendCode("bad"), "invalid phone rejected before network");
        rejects(() -> client.loginSms("13800000000", "bad"), "invalid code rejected before network");
        rejects(() -> client.executeCommand("openAir", "123456"), "unsupported OAuth command rejected before network");
        rejects(() -> client.executeCommand("LockDoor", "bad"), "invalid PIN rejected before network");
        rejects(() -> client.selectVehicle(null), "missing vehicle rejected");
        long before = client.sessionGeneration();
        client.logout();
        check(client.sessionGeneration() > before && !client.isLoggedIn(), "logout invalidates in-flight generation");
        check(!client.logoutIfGeneration(before), "stale request cannot invalidate a newer session generation");
        long current = client.sessionGeneration();
        check(client.logoutIfGeneration(current) && client.sessionGeneration() > current, "current expired session invalidates atomically");

        // Synthetic credentials only, in the test APK's UID and noBackupFilesDir.
        Method save = CloudVehicleClient.class.getDeclaredMethod("writeSession", JSONObject.class);
        Method load = CloudVehicleClient.class.getDeclaredMethod("readSession");
        save.setAccessible(true); load.setAccessible(true);
        JSONObject synthetic = new JSONObject().put("phone", "13800000000").put("token", "synthetic-access-token-only")
                .put("refresh", "synthetic-refresh-token-only").put("carId", "test-car");
        save.invoke(client, synthetic);
        File file = new File(context.getNoBackupFilesDir(), "cloud-session.enc");
        byte[] ciphertext = Files.readAllBytes(file.toPath());
        check(!new String(ciphertext, StandardCharsets.ISO_8859_1).contains("synthetic-access-token"), "session token absent in plaintext");
        check(((JSONObject) load.invoke(client)).getString("token").equals("synthetic-access-token-only"), "Keystore AES-GCM session round trip");
        ciphertext[ciphertext.length - 1] ^= 1;
        Files.write(file.toPath(), ciphertext);
        try { load.invoke(client); throw new AssertionError("tampered session accepted"); }
        catch (InvocationTargetException expected) { check(expected.getCause() instanceof IOException, "tampered session rejected"); }
        client.logout();
        check(!file.exists(), "logout removes encrypted session");
        check(!client.sessionInfo().has("token") && !client.sessionInfo().has("refresh"), "safe UI session excludes credentials");
        return checks + " cloud client offline checks passed";
    }
}
