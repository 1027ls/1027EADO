package cn.eado1027.track;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigInteger;
import java.net.BindException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.Charset;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECFieldFp;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.ECParameterSpec;
import java.security.spec.ECPoint;
import java.security.spec.ECPublicKeySpec;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.Timer;
import java.util.TimerTask;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import javax.crypto.Cipher;
import javax.crypto.KeyAgreement;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/** Authenticated access to saved trips; only an explicit durable-save ACK permits deletion. */
final class TrackHotspotServer implements Closeable {
    static final int PORT = 41827;

    // The car can receive a Wi-Fi callback before DHCP completes. Keep one
    // bounded retry timer while requested, even if no further callback arrives.
    static final class Recovery {
        private long delay = 1000L;
        long next(boolean needed, boolean ready) {
            if (!needed || ready) {
                delay = 1000L;
                return needed ? 30000L : -1L;
            }
            long wait = delay;
            delay = Math.min(30000L, 2L * delay);
            return wait;
        }
    }
    static final int MAX_GPX_BYTES = 8 * 1024 * 1024 - 28; // Include GCM IV and tag in wire limit.
    private static final int MAX_IDS = 2500;
    private static final int MAX_REQUESTS = 8192;
    private static final int MAX_RESUMES = 8192;
    private static final int MAX_REQUEST_BYTES = 240;
    private static final int CLIENT_TIMEOUT_MS = 15_000;
    private static final String PREFIX = "EADO1";
    private static final char[] HEX = "0123456789abcdef".toCharArray();
    private static final long PENDING_NS = TimeUnit.SECONDS.toNanos(120);
    private static final long SESSION_NS = TimeUnit.MINUTES.toNanos(10);
    private static final Pattern NONCE = Pattern.compile("[0-9a-f]{32}");
    private static final Pattern AUTH = Pattern.compile("[0-9a-f]{64}");
    private static final Pattern REVEAL = Pattern.compile("04[0-9a-f]{128} [0-9a-f]{32}");
    private static final Pattern ID = Pattern.compile("trip-[0-9]{1,19}(?:-[0-9]{1,10})?\\.gpx");

    private final File archive;
    private final Inet4Address address;
    private final int subnetPrefix;
    private final SecureRandom random = new SecureRandom();
    private final ServerSocket listener;
    private final Timer deadlines = new Timer("sync-deadline", true);
    private final long endNanos;
    private final Set<String> seen = new HashSet<>();
    private final Set<String> resumedSeen = new HashSet<>();
    private final Set<String> resumeRequests = new HashSet<>();
    private boolean closed;
    private Socket current;
    private Pairing pending;
    private byte[] key;
    private byte[] resumeKey;
    private byte[] resumedKey;
    private long keyExpires;
    private long resumedKeyExpires;
    private boolean pairingAllowed;

    TrackHotspotServer(File directory, Inet4Address address, int subnetPrefix, int preferredPort, long lifetimeMillis)
            throws IOException {
        this(directory, address, subnetPrefix, preferredPort, lifetimeMillis, null, true);
    }

    TrackHotspotServer(File directory, Inet4Address address, int subnetPrefix, int preferredPort, long lifetimeMillis,
            byte[] remembered, boolean allowPairing) throws IOException {
        this.archive = directory.getCanonicalFile();
        this.address = address;
        this.subnetPrefix = subnetPrefix > 0 && subnetPrefix < 32 ? subnetPrefix : 24;
        long lifetime = Math.max(0L, Math.min(600_000L, lifetimeMillis));
        this.endNanos = lifetime == 0L ? 0L : System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(lifetime);
        this.resumeKey = remembered != null && remembered.length == 32 ? remembered.clone() : null;
        this.pairingAllowed = allowPairing;
        try {
            listener = open(address, preferredPort);
        } catch (IOException error) {
            deadlines.cancel();
            throw error;
        }
        if (lifetime != 0L) {
            deadlines.schedule(new TimerTask() {
                @Override public void run() { close(); }
            }, lifetime);
        }
    }

    private boolean expired() { return endNanos != 0L && System.nanoTime() - endNanos >= 0; }

    private static ServerSocket open(Inet4Address address, int preferredPort) throws IOException {
        try {
            return bind(address, preferredPort);
        } catch (BindException occupied) {
            if (preferredPort == 0) throw occupied;
            return bind(address, 0);
        }
    }

    private static ServerSocket bind(Inet4Address address, int port) throws IOException {
        ServerSocket socket = new ServerSocket();
        try {
            socket.setReuseAddress(true);
            socket.bind(new InetSocketAddress(address, port), 3);
            socket.setSoTimeout(1000);
            return socket;
        } catch (IOException error) {
            closeSocket(socket);
            throw error;
        }
    }

    String address() { return address.getHostAddress() + ":" + listener.getLocalPort(); }
    int port() { return listener.getLocalPort(); }

    static final class Pairing {
        final String code;
        private final byte[] key;
        private final long deadline = System.nanoTime() + PENDING_NS;

        private Pairing(String code, byte[] key) {
            this.code = code;
            this.key = key;
        }
    }

    synchronized Pairing pendingPairing() {
        if (pending != null && System.nanoTime() - pending.deadline >= 0) clearPending();
        return pending;
    }

    synchronized boolean approvePairing(Pairing visible) {
        if (closed || !pairingAllowed || visible == null || visible != pendingPairing()
                || key != null || resumeKey != null) return false;
        try {
            resumeKey = mac(visible.key, "EADO3 REMEMBER");
        } catch (GeneralSecurityException error) {
            return false;
        }
        key = visible.key.clone();
        keyExpires = System.nanoTime() + SESSION_NS;
        clearPending();
        return true;
    }

    synchronized boolean rejectPairing(Pairing visible) {
        if (visible == null || visible != pendingPairing()) return false;
        clearPending();
        return true;
    }

    synchronized boolean isPaired() { return resumeKey != null && !closed; }

    synchronized byte[] rememberedKey() { return resumeKey == null ? null : resumeKey.clone(); }

    synchronized void allowPairing(boolean enabled) {
        pairingAllowed = enabled;
        if (!enabled) clearPending();
    }

    private void clearPending() {
        if (pending != null) Arrays.fill(pending.key, (byte) 0);
        pending = null;
    }

    private synchronized byte[] authorizedKey(String nonce, String aad, byte[] proof)
            throws GeneralSecurityException {
        if (closed) return null;
        long now = System.nanoTime();
        if (key != null && now - keyExpires >= 0) { Arrays.fill(key, (byte) 0); key = null; }
        if (resumedKey != null && now - resumedKeyExpires >= 0) {
            Arrays.fill(resumedKey, (byte) 0);
            resumedKey = null;
        }
        if (resumedKey != null && MessageDigest.isEqual(mac(resumedKey, aad), proof)) {
            return resumedSeen.size() < MAX_REQUESTS && resumedSeen.add(nonce) ? resumedKey.clone() : null;
        }
        if (key != null && MessageDigest.isEqual(mac(key, aad), proof)) {
            return seen.size() < MAX_REQUESTS && seen.add(nonce) ? key.clone() : null;
        }
        return null;
    }

    /** Called only from one worker thread. All socket I/O happens off the UI thread. */
    void serve() {
        try {
            while (!expired()) {
                Socket accepted;
                try { accepted = listener.accept(); }
                catch (SocketTimeoutException expired) { continue; }
                try (Socket connection = accepted) {
                    if (expired()) break;
                    if (!sameSubnet(address, connection.getInetAddress(), subnetPrefix)) continue;
                    TimerTask limit = new TimerTask() {
                        @Override public void run() { closeSocket(connection); }
                    };
                    synchronized (this) {
                        if (closed) break;
                        current = connection;
                        deadlines.schedule(limit, CLIENT_TIMEOUT_MS);
                    }
                    try {
                        connection.setSoTimeout(2000);
                        serveOne(connection);
                    } catch (IOException | GeneralSecurityException ignored) {
                        // Malformed/unauthenticated clients learn nothing about the archive.
                    } finally {
                        synchronized (this) {
                            limit.cancel();
                            deadlines.purge();
                            current = null;
                        }
                    }
                }
            }
        } catch (IOException ignored) {
            // Closing the session also unblocks accept().
        } finally {
            close();
        }
    }

    private void serveOne(Socket connection) throws IOException, GeneralSecurityException {
        InputStream input = new BufferedInputStream(connection.getInputStream(), 256);
        String request = readLine(input);
        if (request == null || expired()) return;
        if (request.startsWith("PAIR2 ")) {
            pair(connection, input, request.substring(6));
            return;
        }
        if (request.startsWith("R3 ")) {
            resume(connection, request);
            return;
        }
        String[] fields = request.split(" ", 4);
        if (fields.length != 4 || !PREFIX.equals(fields[0]) || !NONCE.matcher(fields[1]).matches()
                || !AUTH.matcher(fields[2]).matches()) return;
        String command = fields[3];
        boolean list = "LIST".equals(command);
        boolean capabilities = "CAPS".equals(command);
        String[] acknowledgement = command.startsWith("ACK ") ? command.split(" ", -1) : null;
        boolean ack = acknowledgement != null && acknowledgement.length == 3
                && ID.matcher(acknowledgement[1]).matches() && AUTH.matcher(acknowledgement[2]).matches();
        if (!list && !capabilities && !ack
                && (!command.startsWith("GET ") || !ID.matcher(command.substring(4)).matches())) return;

        String aad = PREFIX + " " + fields[1] + " " + command;
        byte[] sessionKey = authorizedKey(fields[1], aad, unhex(fields[2]));
        if (sessionKey == null) return;
        try {
            serveAuthorized(connection, command, list, aad, sessionKey);
        } finally {
            Arrays.fill(sessionKey, (byte) 0);
        }
    }

    private void serveAuthorized(Socket connection, String command, boolean list, String aad, byte[] sessionKey)
            throws IOException, GeneralSecurityException {
        if ("CAPS".equals(command)) {
            writePayload(connection, "ACK_SHA256_V1\n", aad, sessionKey);
            return;
        }
        if (command.startsWith("ACK ")) {
            String[] fields = command.split(" ", -1);
            String result;
            try {
                TripStore.Acknowledgement saved = new TripStore(archive)
                        .acknowledgeCompleted(fields[1], fields[2], MAX_GPX_BYTES);
                switch (saved) {
                    case DELETED: result = "OK"; break;
                    case ALREADY_ABSENT: result = "ALREADY_ABSENT"; break;
                    case HASH_MISMATCH: result = "HASH_MISMATCH"; break;
                    case NOT_READY: result = "NOT_READY"; break;
                    default: result = "DELETE_FAILED";
                }
            } catch (IOException failed) { result = "DELETE_FAILED"; }
            writePayload(connection, result + "\n", aad, sessionKey);
            return;
        }
        if (list) {
            byte[] names = listPayload();
            try (InputStream source = new ByteArrayInputStream(names)) {
                writeBox(connection, source, names.length, ascii(aad), sessionKey);
            }
            return;
        }

        File file = new File(archive, command.substring(4)).getCanonicalFile();
        if (!archive.equals(file.getParentFile()) || !file.isFile()) return;
        long size = file.length();
        if (size <= 0 || size > MAX_GPX_BYTES) return;
        try (InputStream source = new FileInputStream(file)) {
            writeBox(connection, source, (int) size, ascii(aad), sessionKey);
        }
    }

    private void writePayload(Socket connection, String value, String aad, byte[] sessionKey)
            throws IOException, GeneralSecurityException {
        byte[] bytes = value.getBytes(Charset.forName("UTF-8"));
        try (InputStream input = new ByteArrayInputStream(bytes)) {
            writeBox(connection, input, bytes.length, ascii(aad), sessionKey);
        }
    }

    private synchronized void resume(Socket connection, String request)
            throws IOException, GeneralSecurityException {
        String[] fields = request.split(" ", -1);
        if (closed || resumeKey == null || fields.length != 3 || !NONCE.matcher(fields[1]).matches()
                || !AUTH.matcher(fields[2]).matches() || resumeRequests.size() >= MAX_RESUMES) return;
        String clientNonce = fields[1];
        if (!MessageDigest.isEqual(mac(resumeKey, "EADO3 R " + clientNonce), unhex(fields[2]))
                || !resumeRequests.add(clientNonce)) return;
        byte[] salt = new byte[16];
        random.nextBytes(salt);
        String serverNonce = hex(salt);
        String suffix = clientNonce + " " + serverNonce;
        byte[] negotiated = mac(resumeKey, "EADO3 KEY " + suffix);
        try {
            writeLine(connection, "R3 " + serverNonce + " " + hex(mac(resumeKey, "EADO3 S " + suffix)));
            if (resumedKey != null) Arrays.fill(resumedKey, (byte) 0);
            resumedKey = negotiated;
            resumedKeyExpires = System.nanoTime() + SESSION_NS;
            resumedSeen.clear();
        } catch (IOException error) {
            Arrays.fill(negotiated, (byte) 0);
            throw error;
        }
    }

    private void pair(Socket connection, InputStream input, String commitment)
            throws IOException, GeneralSecurityException {
        if (!AUTH.matcher(commitment).matches()) return;
        synchronized (this) {
            if (closed || !pairingAllowed || resumeKey != null || pendingPairing() != null) return;
        }
        KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
        generator.initialize(new ECGenParameterSpec("secp256r1"), random);
        KeyPair pair = generator.generateKeyPair();
        ECPublicKey own = (ECPublicKey) pair.getPublic();
        byte[] salt = new byte[16];
        random.nextBytes(salt);
        String reveal = hex(wirePoint(own.getW())) + " " + hex(salt);
        writeLine(connection, "PAIR2 " + hex(commit("S", reveal)));

        String line = readLine(input);
        if (line == null || !line.startsWith("KEY2 ")) return;
        String peer = line.substring(5);
        if (!REVEAL.matcher(peer).matches()
                || !MessageDigest.isEqual(commit("C", peer), unhex(commitment))) return;
        KeyAgreement agreement = KeyAgreement.getInstance("ECDH");
        agreement.init(pair.getPrivate());
        agreement.doPhase(publicKey(peer, own.getParams()), true);
        byte[] secret = agreement.generateSecret();
        if (secret.length != 32) throw new GeneralSecurityException("Unexpected ECDH size");
        String transcript = "EADO2 " + peer + " " + reveal;
        Pairing request;
        try {
            request = new Pairing(comparison(secret, transcript), mac(secret, "KEY " + transcript));
        } finally {
            Arrays.fill(secret, (byte) 0);
        }
        synchronized (this) {
            if (closed || !pairingAllowed || resumeKey != null || pendingPairing() != null) {
                Arrays.fill(request.key, (byte) 0);
                return;
            }
            pending = request;
        }
        try { writeLine(connection, "KEY2 " + reveal); }
        catch (IOException error) { rejectPairing(request); throw error; }
    }

    private static void writeLine(Socket connection, String line) throws IOException {
        java.io.OutputStream output = connection.getOutputStream();
        output.write(ascii(line + "\n"));
        output.flush();
    }

    private static java.security.PublicKey publicKey(String reveal, ECParameterSpec parameters)
            throws GeneralSecurityException {
        BigInteger x = new BigInteger(reveal.substring(2, 66), 16);
        BigInteger y = new BigInteger(reveal.substring(66, 130), 16);
        BigInteger p = ((ECFieldFp) parameters.getCurve().getField()).getP();
        if (x.compareTo(p) >= 0 || y.compareTo(p) >= 0
                || !y.multiply(y).mod(p).equals(x.pow(3)
                   .add(parameters.getCurve().getA().multiply(x)).add(parameters.getCurve().getB()).mod(p))) {
            throw new GeneralSecurityException("Invalid P-256 point");
        }
        return KeyFactory.getInstance("EC").generatePublic(new ECPublicKeySpec(new ECPoint(x, y), parameters));
    }

    private static byte[] wirePoint(ECPoint point) throws GeneralSecurityException {
        byte[] x = point.getAffineX().toByteArray(), y = point.getAffineY().toByteArray();
        byte[] bytes = new byte[65];
        bytes[0] = 4;
        int xLength = Math.min(32, x.length), yLength = Math.min(32, y.length);
        System.arraycopy(x, x.length - xLength, bytes, 33 - xLength, xLength);
        System.arraycopy(y, y.length - yLength, bytes, 65 - yLength, yLength);
        return bytes;
    }

    private static byte[] commit(String role, String reveal) throws GeneralSecurityException {
        return MessageDigest.getInstance("SHA-256").digest(ascii("EADO2 " + role + " " + reveal));
    }

    private static byte[] mac(byte[] secret, String message) throws GeneralSecurityException {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret, "HmacSHA256"));
        return mac.doFinal(ascii(message));
    }

    private static String comparison(byte[] secret, String transcript) throws GeneralSecurityException {
        byte[] result = mac(secret, "CODE " + transcript);
        long prefix = 0;
        for (int i = 0; i < 4; i++) prefix = (prefix << 8) | (result[i] & 255);
        return String.format(Locale.ROOT, "%06d", prefix % 1_000_000L);
    }

    private byte[] listPayload() {
        StringBuilder names = new StringBuilder();
        int count = 0;
        for (File file : new TripStore(archive).list()) {
            String name = file.getName();
            if (!ID.matcher(name).matches() || !file.isFile() || file.length() == 0
                    || file.length() > MAX_GPX_BYTES) continue;
            names.append(name).append('\n');
            if (++count == MAX_IDS) break;
        }
        return names.toString().getBytes(Charset.forName("UTF-8"));
    }

    private void writeBox(Socket connection, InputStream source, int length, byte[] aad, byte[] sessionKey)
            throws IOException, GeneralSecurityException {
        byte[] nonce = new byte[12];
        random.nextBytes(nonce);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(sessionKey, "AES"), new GCMParameterSpec(128, nonce));
        cipher.updateAAD(aad);
        DataOutputStream output = new DataOutputStream(new BufferedOutputStream(connection.getOutputStream()));
        output.writeInt(length + 12 + 16);
        output.write(nonce);
        byte[] buffer = new byte[8192];
        while (length > 0) {
            int count = source.read(buffer, 0, Math.min(buffer.length, length));
            if (count < 0) throw new EOFException("Incomplete archive file");
            length -= count;
            byte[] encrypted = cipher.update(buffer, 0, count);
            if (encrypted != null) output.write(encrypted);
        }
        output.write(cipher.doFinal());
        output.flush();
    }

    private static String readLine(InputStream input) throws IOException {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(160);
        for (int i = 0; i < MAX_REQUEST_BYTES; i++) {
            if (System.nanoTime() - end >= 0) throw new SocketTimeoutException();
            int symbol = input.read();
            if (symbol == '\n') return new String(bytes.toByteArray(), Charset.forName("US-ASCII"));
            if (symbol < 32 || symbol > 126) return null;
            bytes.write(symbol);
        }
        return null;
    }

    private static byte[] ascii(String text) { return text.getBytes(Charset.forName("US-ASCII")); }

    private static String hex(byte[] bytes) {
        char[] text = new char[2 * bytes.length];
        for (int i = 0; i < bytes.length; i++) {
            text[2 * i] = HEX[(bytes[i] & 255) >>> 4];
            text[2 * i + 1] = HEX[bytes[i] & 15];
        }
        return new String(text);
    }

    private static byte[] unhex(String text) {
        byte[] output = new byte[text.length() / 2];
        for (int i = 0; i < output.length; i++) {
            output[i] = (byte) ((Character.digit(text.charAt(2 * i), 16) << 4)
                    | Character.digit(text.charAt(2 * i + 1), 16));
        }
        return output;
    }

    static boolean sameSubnet(Inet4Address local, InetAddress peer, int prefix) {
        if (!(peer instanceof Inet4Address)) return false;
        byte[] a = local.getAddress(), b = peer.getAddress();
        for (int i = 0; i < 4 && prefix > 0; i++, prefix -= 8) {
            int mask = (0xff << (8 - Math.min(8, prefix))) & 0xff;
            if (((a[i] ^ b[i]) & mask) != 0) return false;
        }
        return true;
    }

    @Override public synchronized void close() {
        if (closed) return;
        closed = true;
        clearPending();
        if (key != null) Arrays.fill(key, (byte) 0);
        if (resumeKey != null) Arrays.fill(resumeKey, (byte) 0);
        if (resumedKey != null) Arrays.fill(resumedKey, (byte) 0);
        key = null;
        resumeKey = null;
        resumedKey = null;
        closeSocket(listener);
        closeSocket(current);
        deadlines.cancel();
    }

    private static void closeSocket(Closeable socket) {
        if (socket != null) {
            try { socket.close(); } catch (IOException ignored) { }
        }
    }
}
