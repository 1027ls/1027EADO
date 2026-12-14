package cn.eado1027.phone;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.net.wifi.WifiManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.math.BigInteger;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECFieldFp;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.ECParameterSpec;
import java.security.spec.ECPoint;
import java.security.spec.ECPublicKeySpec;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;
import javax.crypto.Cipher;
import javax.crypto.KeyAgreement;
import javax.crypto.KeyGenerator;
import javax.crypto.Mac;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Foreground companion to the self-owned EADO hotspot protocol. No cloud or vehicle-control API.
 * All I/O/imports run on one worker; public callbacks run on the main looper.
 * Call cancel()/close() when the owning screen stops. A cancellation never sends a deferred ACK.
 */
public final class HotspotSyncClient implements Closeable {
    public static final int DEFAULT_PORT = 41827;
    public static final String SOURCE_CAR = "car";
    public static final String SERVICE_TYPE = "_eado-track._tcp.";
    private static final int MAX_GPX = 8 * 1024 * 1024 - 28;
    private static final Charset UTF8 = Charset.forName("UTF-8");
    private static final Charset ASCII = Charset.forName("US-ASCII");
    private static final Pattern FILENAME = Pattern.compile("trip-[0-9]{1,19}(?:-[0-9]{1,10})?\\.gpx");
    private static final String PREFS = "eado-phone-hotspot-v1";
    private static final String KEY_ALIAS = "eado_phone_hotspot_pair_v1";
    private static final char[] HEX = "0123456789abcdef".toCharArray();

    public interface Callback<T> {
        void onSuccess(T value);
        void onError(Exception error);
    }

    public interface DurableImporter {
        /**
         * Return only after this EXACT GPX is parsed and durably saved. Throw on any failure.
         * Dedupe must verify content, not merely a filename. This callback is NOT on the UI thread.
         * A normal return authorizes deletion of only this filename+SHA256 at the car.
         */
        void importGpx(byte[] bytes, String name, String source) throws Exception;
    }

    public static final class Endpoint {
        public final String name, address;
        public Endpoint(String name, String address) {
            parseAddress(address);
            this.name = name == null ? "1027EADO-Track" : name;
            this.address = address.trim();
        }
        @Override public String toString() { return name + " (" + address + ")"; }
    }

    public static final class Pairing {
        public final String address, code;
        private Pairing(String address, String code) { this.address = address; this.code = code; }
    }

    public static final class SyncResult {
        /** received includes an existing route verified again by the durable importer. */
        public final int received, acknowledged, failed, pending;
        public final boolean supportsAcknowledgements, hasMore;
        public final String message;
        private SyncResult(int received, int acknowledged, int failed, int pending,
                           boolean supported, boolean more, String message) {
            this.received = received; this.acknowledged = acknowledged; this.failed = failed;
            this.pending = pending; supportsAcknowledgements = supported; hasMore = more;
            this.message = message;
        }
    }

    private static final class Session {
        final String address, code;
        final byte[] key, remembered;
        final long created = SystemClock.elapsedRealtime();
        Session(String address, byte[] key, byte[] remembered, String code) {
            this.address = address; this.key = key; this.remembered = remembered; this.code = code;
        }
    }

    private interface Work<T> { T run(long generation) throws Exception; }
    private interface Wire<T> { T run(Socket socket) throws Exception; }

    private final Context context;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final SharedPreferences preferences;
    private final Object lock = new Object();
    private final SecureRandom random = new SecureRandom();
    private final ExecutorService worker = Executors.newSingleThreadExecutor(threads("hotspot-phone"));
    private final ScheduledExecutorService deadlines =
            Executors.newSingleThreadScheduledExecutor(threads("hotspot-phone-deadline"));
    private long generation;
    private boolean closed;
    private Socket active;
    private Session session, candidate;
    private Browser browser;
    private String legacyList = "";
    private int legacyOffset;

    public HotspotSyncClient(Context context) {
        this.context = context.getApplicationContext();
        preferences = this.context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public boolean hasRememberedPairing() { return preferences.contains("sealed") && rememberedAddress() != null; }
    public String rememberedAddress() {
        String address = preferences.getString("address", null);
        try { if (address != null) parseAddress(address); return address; }
        catch (IllegalArgumentException invalid) { return null; }
    }

    /** The car must already be on the phone's hotspot and have its pairing page open. */
    public void pair(final String address, Callback<Pairing> callback) {
        submit(callback, owner -> {
            String normalized = normalizeAddress(address);
            Session paired = pairWire(normalized, owner);
            synchronized (lock) { check(owner); candidate = paired; session = null; }
            return new Pairing(normalized, paired.code);
        });
    }

    /** Only call after the human verified BOTH six-digit codes and approved on the car. */
    public void confirmPairing(Callback<Boolean> callback) {
        submit(callback, owner -> {
            Session pending;
            synchronized (lock) { pending = candidate; }
            if (pending == null || SystemClock.elapsedRealtime() - pending.created >= 120_000)
                throw new IOException("配对已过期，请在车机重新开始配对。");
            list(pending, owner); // Authenticated LIST succeeds only after approval at the car.
            check(owner);
            saveRemembered(pending, owner);
            synchronized (lock) { check(owner); session = pending; candidate = null; }
            return true;
        });
    }

    /** null/blank: remembered address first, then bounded NSD; R3 proves the original paired identity. */
    public void resume(final String address, Callback<Boolean> callback) {
        submit(callback, owner -> { resumeSaved(address, owner); return true; });
    }

    public void sync(final DurableImporter importer, Callback<SyncResult> callback) {
        if (importer == null) throw new IllegalArgumentException("缺少持久保存回调");
        submit(callback, owner -> synchronize(importer, owner));
    }

    /** One bounded mDNS/NSD browse. No address-range or port scanning. */
    public void discover(Callback<List<Endpoint>> callback) { startBrowser(callback); }

    public void stopDiscovery() {
        final Browser old;
        synchronized (lock) { old = browser; browser = null; }
        if (old != null) main.post(old::cancel);
    }

    public void cancel() {
        synchronized (lock) {
            generation++;
            closeSocket(active); active = null;
            session = null; candidate = null;
        }
        stopDiscovery();
    }

    public void forgetPairing() {
        cancel();
        synchronized (lock) {
            if (!preferences.edit().remove("sealed").remove("address").commit())
                throw new IllegalStateException("未能清除配对，请重试。");
        }
    }

    @Override public void close() {
        synchronized (lock) { if (closed) return; closed = true; }
        cancel(); worker.shutdownNow(); deadlines.shutdownNow();
    }

    private <T> void submit(final Callback<T> callback, final Work<T> work) {
        if (callback == null) throw new IllegalArgumentException("缺少结果回调");
        final long owner;
        synchronized (lock) {
            if (closed) throw new IllegalStateException("同步客户端已关闭");
            owner = ++generation;
            closeSocket(active); active = null;
        }
        worker.execute(() -> {
            try {
                T value = work.run(owner);
                main.post(() -> { if (current(owner)) callback.onSuccess(value); });
            } catch (Exception error) {
                main.post(() -> { if (current(owner)) callback.onError(error); });
            }
        });
    }

    private boolean current(long owner) { synchronized (lock) { return !closed && generation == owner; } }
    private void check(long owner) throws InterruptedIOException {
        if (!current(owner) || Thread.currentThread().isInterrupted()) throw new InterruptedIOException("同步已取消");
    }

    private Session pairWire(final String address, final long owner) throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
        generator.initialize(new ECGenParameterSpec("secp256r1"));
        final KeyPair pair = generator.generateKeyPair();
        ECPublicKey own = (ECPublicKey) pair.getPublic();
        final String reveal = hex(pointBytes(own)) + " " + nonce();
        return exchange(address, 20_000, owner, socket -> {
            send(socket, "PAIR2 " + hex(sha(ascii("EADO2 C " + reveal))));
            String commit = readLine(socket.getInputStream(), 70);
            if (!commit.startsWith("PAIR2 ") || !isHex(commit.substring(6), 64))
                throw new IOException("车机未接受配对，请打开车机同步页并检查是否已有旧配对。");
            send(socket, "KEY2 " + reveal);
            String response = readLine(socket.getInputStream(), 168);
            String[] fields = response.split(" ", -1);
            if (fields.length != 3 || !"KEY2".equals(fields[0]) || !isHex(fields[1], 130)
                    || !fields[1].startsWith("04") || !isHex(fields[2], 32))
                throw new IOException("配对响应格式不正确。");
            String serverReveal = fields[1] + " " + fields[2];
            if (!MessageDigest.isEqual(unhex(commit.substring(6)), sha(ascii("EADO2 S " + serverReveal))))
                throw new GeneralSecurityException("无法验证车机配对，号码不同请拒绝。");
            ECPublicKey peer = publicPoint(unhex(fields[1]), own.getParams());
            KeyAgreement agreement = KeyAgreement.getInstance("ECDH");
            agreement.init(pair.getPrivate()); agreement.doPhase(peer, true);
            byte[] secret = agreement.generateSecret();
            if (secret.length != 32) throw new GeneralSecurityException("不支持的配对密钥格式");
            String transcript = "EADO2 " + reveal + " " + serverReveal;
            byte[] key = mac(secret, "KEY " + transcript);
            byte[] code = mac(secret, "CODE " + transcript);
            long number = ((code[0] & 255L) << 24) | ((code[1] & 255L) << 16)
                    | ((code[2] & 255L) << 8) | (code[3] & 255L);
            Arrays.fill(secret, (byte) 0);
            return new Session(address, key, mac(key, "EADO3 REMEMBER"),
                    String.format(Locale.US, "%06d", number % 1_000_000));
        });
    }

    private Session resumeWire(final String address, final byte[] remembered, final long owner) throws Exception {
        final String clientNonce = nonce();
        return exchange(address, 4_000, owner, socket -> {
            send(socket, "R3 " + clientNonce + " " + hex(mac(remembered, "EADO3 R " + clientNonce)));
            String[] fields = readLine(socket.getInputStream(), 100).split(" ", -1);
            if (fields.length != 3 || !"R3".equals(fields[0]) || !isHex(fields[1], 32)
                    || !isHex(fields[2], 64)) throw new IOException("车机配对已失效，请核对后重新配对。");
            String transcript = clientNonce + " " + fields[1];
            if (!MessageDigest.isEqual(unhex(fields[2]), mac(remembered, "EADO3 S " + transcript)))
                throw new GeneralSecurityException("该设备不是原来配对的车机。");
            return new Session(address, mac(remembered, "EADO3 KEY " + transcript), remembered.clone(), "");
        });
    }

    private Session resumeSaved(String requested, long owner) throws Exception {
        byte[] remembered = loadRemembered();
        try {
            String initial = requested == null || requested.trim().isEmpty() ? rememberedAddress() : normalizeAddress(requested);
            Exception failure = null;
            if (initial != null) {
                try {
                    Session resumed = resumeWire(initial, remembered, owner);
                    commitSession(resumed, owner); return resumed;
                } catch (Exception error) { check(owner); failure = error; }
            }
            if (requested != null && !requested.trim().isEmpty()) throw failure == null
                    ? new IOException("请输入车机地址。") : failure;
            List<Endpoint> found = discoverBlocking(owner);
            int attempts = 0;
            for (Endpoint endpoint : found) {
                check(owner);
                if (endpoint.address.equals(initial)) continue;
                if (attempts++ >= 4) break;
                try {
                    Session resumed = resumeWire(endpoint.address, remembered, owner);
                    commitSession(resumed, owner); return resumed;
                } catch (Exception error) { check(owner); failure = error; }
            }
            throw new IOException("未连接到已配对车机，请检查热点连接，或填写车机当前显示的地址。", failure);
        } finally { Arrays.fill(remembered, (byte) 0); }
    }

    private void commitSession(Session resumed, long owner) throws IOException {
        synchronized (lock) {
            check(owner);
            if (!preferences.edit().putString("address", resumed.address).commit())
                throw new IOException("已连接，但未能记住车机新地址。");
            session = resumed; candidate = null;
        }
    }

    private SyncResult synchronize(DurableImporter importer, long owner) throws Exception {
        Session selected;
        synchronized (lock) { selected = session; }
        if (selected == null || SystemClock.elapsedRealtime() - selected.created > 540_000)
            selected = resumeSaved(null, owner);
        List<String> names;
        try { names = list(selected, owner); }
        catch (IOException expired) { check(owner); selected = resumeSaved(null, owner); names = list(selected, owner); }
        boolean supported = capabilities(selected, owner);
        int received = 0, acknowledged = 0, failed = 0, visited = 0;
        long began = SystemClock.elapsedRealtime();
        String snapshot = hex(sha(String.join("\n", names).getBytes(UTF8)));
        int start = !supported && snapshot.equals(legacyList) ? Math.min(legacyOffset, names.size()) : 0;
        boolean disconnected = false;
        for (int index = start; index < names.size() && visited < 40; index++) {
            if (SystemClock.elapsedRealtime() - began >= 75_000) break;
            check(owner);
            String name = names.get(index);
            final byte[] bytes;
            try { bytes = request(selected, "GET " + name, MAX_GPX, 20_000, owner); }
            catch (IOException error) { check(owner); disconnected = true; break; }
            try {
                // Give the importer its own bytes: a callback cannot alter the digest used for the ACK.
                String digest = hex(sha(bytes));
                byte[] importedBytes = bytes.clone();
                importer.importGpx(importedBytes, name, SOURCE_CAR);
                if (!Arrays.equals(bytes, importedBytes)) throw new IOException("保存回调改变了原始GPX，未发送清理回执。");
                check(owner); received++;
                if (supported) {
                    try {
                        if (acknowledge(selected, name, digest, owner)) acknowledged++;
                    } catch (IOException error) { check(owner); disconnected = true; visited++; break; }
                }
            } catch (InterruptedIOException cancelled) { throw cancelled; }
            catch (Exception invalidOrUnsaved) { check(owner); failed++; }
            visited++;
        }
        int pending = supported ? names.size() - acknowledged : Math.max(0, names.size() - start - visited);
        boolean more = supported ? pending > 0 : pending > 0 || failed > 0;
        if (!supported) {
            legacyList = snapshot;
            legacyOffset = start + visited >= names.size() ? 0 : start + visited;
        } else { legacyList = ""; legacyOffset = 0; }
        String message = "手机已保存 " + received + " 条车机行程";
        if (supported) message += "，已确认清理车机副本 " + acknowledged + " 条";
        else message += "；此车机版本不支持保存后自动清理，原文件保留";
        if (failed > 0) message += "，" + failed + " 条未能保存，已保留在车机";
        if (pending > 0) message += "，仍有 " + pending + " 条待确认或补传";
        if (disconnected) message += "。连接中断，可重新连接后继续";
        return new SyncResult(received, acknowledged, failed, pending, supported, more, message + "。");
    }

    private List<String> list(Session selected, long owner) throws Exception {
        byte[] bytes = request(selected, "LIST", 256 * 1024, 20_000, owner);
        final String text;
        try { text = UTF8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString(); }
        catch (CharacterCodingException invalid) { throw new IOException("车机文件列表编码无效。"); }
        List<String> names = new ArrayList<>();
        Set<String> unique = new HashSet<>();
        if (text.isEmpty()) return names;
        String[] lines = text.split("\n", -1);
        for (int index = 0; index < lines.length; index++) {
            String name = lines[index];
            if (name.isEmpty() && index == lines.length - 1) continue;
            if (!validName(name)) throw new IOException("车机文件列表格式无效。");
            if (unique.add(name)) {
                if (names.size() >= 4096) throw new IOException("车机文件列表过大。");
                names.add(name);
            }
        }
        return names;
    }

    private boolean capabilities(Session selected, long owner) throws Exception {
        try {
            String text = new String(request(selected, "CAPS", 1024, 2_000, owner), UTF8);
            for (String line : text.split("\n")) if ("ACK_SHA256_V1".equals(line)) return true;
            return false;
        } catch (EOFException | SocketTimeoutException | RejectedException oldServer) {
            check(owner); return false;
        }
    }

    private boolean acknowledge(Session selected, String name, String digest, long owner) throws Exception {
        String text = new String(request(selected, "ACK " + name + " " + digest, 128, 20_000, owner), ASCII);
        if ("OK\n".equals(text) || "ALREADY_ABSENT\n".equals(text)) return true;
        if ("NOT_READY\n".equals(text) || "HASH_MISMATCH\n".equals(text) || "DELETE_FAILED\n".equals(text)) return false;
        throw new IOException("车机保存回执格式无效，未确认清理。");
    }

    private byte[] request(final Session selected, final String command, final int maxBytes,
                           int timeout, long owner) throws Exception {
        final String nonce = nonce();
        final byte[] aad = ascii("EADO1 " + nonce + " " + command);
        final String proof = hex(mac(selected.key, new String(aad, ASCII)));
        return exchange(selected.address, timeout, owner, socket -> {
            send(socket, "EADO1 " + nonce + " " + proof + " " + command);
            DataInputStream input = new DataInputStream(socket.getInputStream());
            int length = input.readInt();
            if (length == 0) throw new RejectedException("车机未接受同步，请确认配对或重新连接。");
            if (length < 28 || length > maxBytes + 28) throw new IOException("车机数据帧大小无效。");
            byte[] frame = new byte[length]; input.readFully(frame);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(selected.key, "AES"),
                    new GCMParameterSpec(128, Arrays.copyOfRange(frame, 0, 12)));
            cipher.updateAAD(aad);
            return cipher.doFinal(frame, 12, frame.length - 12);
        });
    }

    private <T> T exchange(String address, int timeout, long owner, Wire<T> operation) throws Exception {
        check(owner);
        InetSocketAddress target = parseAddress(address);
        final Socket socket = new Socket();
        synchronized (lock) { check(owner); active = socket; }
        AtomicBoolean timedOut = new AtomicBoolean();
        ScheduledFuture<?> deadline = deadlines.schedule(() -> { timedOut.set(true); closeSocket(socket); }, timeout, TimeUnit.MILLISECONDS);
        try {
            socket.setSoTimeout(timeout);
            socket.connect(target, Math.min(4_000, timeout));
            check(owner);
            T value = operation.run(socket);
            check(owner);
            return value;
        } catch (IOException error) {
            check(owner);
            if (timedOut.get()) throw new SocketTimeoutException("与车机通信超时，请检查热点连接。");
            throw error;
        } finally {
            deadline.cancel(false); closeSocket(socket);
            synchronized (lock) { if (active == socket) active = null; }
        }
    }

    private static final class RejectedException extends IOException {
        RejectedException(String message) { super(message); }
    }

    private void saveRemembered(Session approved, long owner) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, storageKey());
        cipher.updateAAD(ascii("EADO PHONE PAIR V1"));
        byte[] encrypted = cipher.doFinal(approved.remembered);
        byte[] frame = new byte[12 + encrypted.length];
        System.arraycopy(cipher.getIV(), 0, frame, 0, 12);
        System.arraycopy(encrypted, 0, frame, 12, encrypted.length);
        synchronized (lock) {
            check(owner);
            if (!preferences.edit().putString("sealed", Base64.encodeToString(frame, Base64.NO_WRAP))
                    .putString("address", approved.address).commit())
                throw new IOException("配对已通过，但手机未能安全保存，请重试确认。");
        }
    }

    private byte[] loadRemembered() throws Exception {
        String encoded = preferences.getString("sealed", null);
        if (encoded == null) throw new IOException("尚未配对，请先核对车机的六位码。");
        try {
            byte[] frame = Base64.decode(encoded, Base64.NO_WRAP);
            if (frame.length != 60) throw new GeneralSecurityException("invalid paired frame");
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, storageKey(),
                    new GCMParameterSpec(128, Arrays.copyOfRange(frame, 0, 12)));
            cipher.updateAAD(ascii("EADO PHONE PAIR V1"));
            byte[] key = cipher.doFinal(frame, 12, frame.length - 12);
            if (key.length != 32) throw new GeneralSecurityException("invalid paired key");
            return key;
        } catch (Exception invalid) { throw new IOException("已保存配对不可用，请在两端明确忘记旧配对后重新配对。", invalid); }
    }

    private SecretKey storageKey() throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore"); store.load(null);
        if (store.containsAlias(KEY_ALIAS)) return (SecretKey) store.getKey(KEY_ALIAS, null);
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true).build());
        return generator.generateKey();
    }

    private Browser startBrowser(Callback<List<Endpoint>> callback) {
        if (callback == null) throw new IllegalArgumentException("缺少发现回调");
        stopDiscovery();
        Browser next = new Browser(callback);
        synchronized (lock) { if (closed) throw new IllegalStateException("同步客户端已关闭"); browser = next; }
        main.post(next::start);
        return next;
    }

    private List<Endpoint> discoverBlocking(long owner) throws Exception {
        final CountDownLatch ready = new CountDownLatch(1);
        final AtomicReference<List<Endpoint>> result = new AtomicReference<>(Collections.emptyList());
        Browser finding = startBrowser(new Callback<List<Endpoint>>() {
            @Override public void onSuccess(List<Endpoint> value) { result.set(value); ready.countDown(); }
            @Override public void onError(Exception error) { ready.countDown(); }
        });
        try {
            long end = SystemClock.elapsedRealtime() + 5_000;
            while (SystemClock.elapsedRealtime() < end && !ready.await(150, TimeUnit.MILLISECONDS)) check(owner);
            check(owner); return result.get();
        } finally { main.post(finding::cancel); }
    }

    /** All mutable browser state is owned by the main looper. */
    private final class Browser implements NsdManager.DiscoveryListener {
        Callback<List<Endpoint>> callback;
        final List<Endpoint> results = new ArrayList<>();
        final ArrayDeque<NsdServiceInfo> queue = new ArrayDeque<>();
        final Set<String> found = new HashSet<>();
        NsdManager manager;
        WifiManager.MulticastLock multicast;
        boolean finished, started, resolving;
        final Runnable timeout = () -> finish(null);

        Browser(Callback<List<Endpoint>> callback) { this.callback = callback; }
        void start() {
            synchronized (lock) { if (closed || browser != this) return; }
            manager = (NsdManager) context.getSystemService(Context.NSD_SERVICE);
            if (manager == null) { finish(new IOException("系统不支持自动发现，请手动填写车机地址。")); return; }
            try {
                WifiManager wifi = (WifiManager) context.getSystemService(Context.WIFI_SERVICE);
                if (wifi != null) {
                    multicast = wifi.createMulticastLock("eado-phone-discovery");
                    multicast.setReferenceCounted(false); multicast.acquire();
                }
            } catch (RuntimeException optionalPermission) { multicast = null; }
            main.postDelayed(timeout, 4_000);
            try { started = true; manager.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, this); }
            catch (RuntimeException unavailable) { finish(new IOException("自动发现不可用，请手动填写车机地址。")); }
        }
        void cancel() { finish(null, false); }
        void finish(Exception error) { finish(error, true); }
        void finish(Exception error, boolean deliver) {
            if (finished) return;
            finished = true; main.removeCallbacks(timeout);
            if (started && manager != null) try { manager.stopServiceDiscovery(this); } catch (RuntimeException ignored) { }
            if (multicast != null) {
                try { if (multicast.isHeld()) multicast.release(); } catch (RuntimeException ignored) { }
                multicast = null;
            }
            queue.clear();
            boolean owned;
            synchronized (lock) { owned = browser == this && !closed; if (browser == this) browser = null; }
            Callback<List<Endpoint>> finishedCallback = callback;
            callback = null;
            if (deliver && owned) {
                if (error == null) finishedCallback.onSuccess(Collections.unmodifiableList(new ArrayList<>(results)));
                else finishedCallback.onError(error);
            }
        }
        @Override public void onDiscoveryStarted(String type) {
            main.post(() -> {
                if (finished && manager != null) try { manager.stopServiceDiscovery(this); } catch (RuntimeException ignored) { }
            });
        }
        @Override public void onDiscoveryStopped(String type) { }
        @Override public void onStartDiscoveryFailed(String type, int error) {
            main.post(() -> finish(new IOException("自动发现未启动，请手动填写车机地址。")));
        }
        @Override public void onStopDiscoveryFailed(String type, int error) { }
        @Override public void onServiceLost(NsdServiceInfo info) { }
        @Override public void onServiceFound(NsdServiceInfo info) {
            main.post(() -> {
                if (finished || info == null || !SERVICE_TYPE.equals(withDot(info.getServiceType()))) return;
                String key = info.getServiceName() + "|" + info.getServiceType();
                if (found.size() >= 12 || !found.add(key)) return;
                queue.add(info); resolveNext();
            });
        }
        void resolveNext() {
            if (finished || resolving || queue.isEmpty()) return;
            resolving = true;
            NsdServiceInfo info = queue.removeFirst();
            try {
                manager.resolveService(info, new NsdManager.ResolveListener() {
                    @Override public void onResolveFailed(NsdServiceInfo failed, int code) {
                        main.post(() -> { resolving = false; resolveNext(); });
                    }
                    @Override public void onServiceResolved(NsdServiceInfo resolved) {
                        main.post(() -> {
                            resolving = false;
                            if (finished) return;
                            InetAddress host = resolved == null ? null : resolved.getHost();
                            if (host instanceof Inet4Address && privateAddress(host.getAddress())
                                    && resolved.getPort() > 0 && resolved.getPort() <= 65535) {
                                String address = host.getHostAddress() + ":" + resolved.getPort();
                                boolean duplicate = false;
                                for (Endpoint old : results) if (old.address.equals(address)) duplicate = true;
                                if (!duplicate && results.size() < 6) results.add(new Endpoint(resolved.getServiceName(), address));
                            }
                            if (results.size() >= 6) finish(null); else resolveNext();
                        });
                    }
                });
            } catch (RuntimeException unavailable) { resolving = false; resolveNext(); }
        }
    }

    private static String withDot(String value) { return value == null || value.endsWith(".") ? value : value + "."; }
    private static String normalizeAddress(String value) {
        InetSocketAddress parsed = parseAddress(value);
        return parsed.getAddress().getHostAddress() + ":" + parsed.getPort();
    }
    private static InetSocketAddress parseAddress(String value) {
        if (value == null) throw new IllegalArgumentException("请输入车机显示的局域网 IPv4 地址和端口。");
        String[] parts = value.trim().split(":", -1);
        if (parts.length != 2 || !parts[1].matches("[0-9]{1,5}"))
            throw new IllegalArgumentException("地址格式应为局域网 IPv4:端口。");
        String[] numbers = parts[0].split("\\.", -1);
        if (numbers.length != 4) throw new IllegalArgumentException("只支持车机局域网 IPv4 地址。");
        byte[] bytes = new byte[4];
        for (int index = 0; index < 4; index++) {
            if (!numbers[index].matches("[0-9]{1,3}")) throw new IllegalArgumentException("IPv4 地址无效。");
            int octet = Integer.parseInt(numbers[index]);
            if (octet > 255) throw new IllegalArgumentException("IPv4 地址无效。");
            bytes[index] = (byte) octet;
        }
        int port = Integer.parseInt(parts[1]);
        if (!privateAddress(bytes) || port < 1 || port > 65535)
            throw new IllegalArgumentException("只允许车机局域网地址和有效端口。");
        try { return new InetSocketAddress(InetAddress.getByAddress(bytes), port); }
        catch (IOException impossible) { throw new IllegalArgumentException("IPv4 地址无效。"); }
    }
    private static boolean privateAddress(byte[] b) {
        return b.length == 4 && ((b[0] & 255) == 10
                || ((b[0] & 255) == 172 && (b[1] & 255) >= 16 && (b[1] & 255) <= 31)
                || ((b[0] & 255) == 192 && (b[1] & 255) == 168));
    }
    private static boolean validName(String name) { return name != null && name.length() <= 48 && FILENAME.matcher(name).matches(); }
    private String nonce() { byte[] bytes = new byte[16]; random.nextBytes(bytes); return hex(bytes); }
    private static byte[] ascii(String text) { return text.getBytes(ASCII); }
    private static byte[] sha(byte[] bytes) throws GeneralSecurityException { return MessageDigest.getInstance("SHA-256").digest(bytes); }
    private static byte[] mac(byte[] key, String text) throws GeneralSecurityException {
        Mac mac = Mac.getInstance("HmacSHA256"); mac.init(new SecretKeySpec(key, "HmacSHA256")); return mac.doFinal(ascii(text));
    }
    private static String hex(byte[] bytes) {
        char[] chars = new char[bytes.length * 2];
        for (int i = 0; i < bytes.length; i++) { chars[i * 2] = HEX[(bytes[i] & 255) >>> 4]; chars[i * 2 + 1] = HEX[bytes[i] & 15]; }
        return new String(chars);
    }
    private static boolean isHex(String value, int length) {
        if (value == null || value.length() != length) return false;
        for (int i = 0; i < value.length(); i++) { char c = value.charAt(i); if (!(c >= '0' && c <= '9' || c >= 'a' && c <= 'f')) return false; }
        return true;
    }
    private static byte[] unhex(String value) throws IOException {
        if ((value.length() & 1) != 0 || !isHex(value, value.length())) throw new IOException("密钥格式无效。");
        byte[] bytes = new byte[value.length() / 2];
        for (int i = 0; i < bytes.length; i++) bytes[i] = (byte) Integer.parseInt(value.substring(i * 2, i * 2 + 2), 16);
        return bytes;
    }
    private static byte[] pointBytes(ECPublicKey key) {
        byte[] out = new byte[65]; out[0] = 4;
        coordinate(key.getW().getAffineX(), out, 1); coordinate(key.getW().getAffineY(), out, 33); return out;
    }
    private static void coordinate(BigInteger value, byte[] out, int offset) {
        byte[] bytes = value.toByteArray(); int count = Math.min(32, bytes.length);
        System.arraycopy(bytes, bytes.length - count, out, offset + 32 - count, count);
    }
    private static ECPublicKey publicPoint(byte[] bytes, ECParameterSpec parameters) throws Exception {
        if (bytes.length != 65 || bytes[0] != 4) throw new GeneralSecurityException("曲线点格式无效");
        BigInteger x = new BigInteger(1, Arrays.copyOfRange(bytes, 1, 33));
        BigInteger y = new BigInteger(1, Arrays.copyOfRange(bytes, 33, 65));
        BigInteger p = ((ECFieldFp) parameters.getCurve().getField()).getP();
        if (x.compareTo(p) >= 0 || y.compareTo(p) >= 0 || !y.multiply(y).mod(p).equals(
                x.multiply(x).multiply(x).add(parameters.getCurve().getA().multiply(x)).add(parameters.getCurve().getB()).mod(p)))
            throw new GeneralSecurityException("曲线点不在有效曲线上");
        return (ECPublicKey) KeyFactory.getInstance("EC").generatePublic(new ECPublicKeySpec(new ECPoint(x, y), parameters));
    }
    private static void send(Socket socket, String line) throws IOException { socket.getOutputStream().write(ascii(line + "\n")); socket.getOutputStream().flush(); }
    private static String readLine(InputStream input, int exactLength) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        for (int index = 0; index <= exactLength; index++) {
            int symbol = input.read();
            if (symbol < 0) throw new EOFException("车机关闭了连接，请检查是否接受配对。");
            if (symbol == '\n') {
                if (bytes.size() != exactLength) throw new IOException("配对响应长度无效。");
                return new String(bytes.toByteArray(), ASCII);
            }
            if (symbol < 32 || symbol > 126) throw new IOException("配对响应编码无效。");
            bytes.write(symbol);
        }
        throw new IOException("配对响应过长。");
    }
    private static void closeSocket(Closeable socket) { if (socket != null) try { socket.close(); } catch (IOException ignored) { } }
    private static ThreadFactory threads(final String name) {
        return task -> { Thread thread = new Thread(task, name); thread.setDaemon(true); return thread; };
    }
}
