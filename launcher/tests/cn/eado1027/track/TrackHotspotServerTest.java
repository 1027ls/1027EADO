package cn.eado1027.track;

import java.io.BufferedReader;
import java.io.DataInputStream;
import java.io.File;
import java.io.InputStreamReader;
import java.math.BigInteger;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.ECPoint;
import java.security.spec.ECPublicKeySpec;
import java.util.Arrays;
import java.util.Locale;
import javax.crypto.Cipher;
import javax.crypto.KeyAgreement;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

final class TrackHotspotServerTest {
    public static void main(String[] args) throws Exception {
        TrackHotspotServer.Recovery recovery = new TrackHotspotServer.Recovery();
        for (long expected : new long[]{1000,2000,4000,8000,16000,30000,30000})
            require(recovery.next(true, false) == expected, "bounded retry");
        require(recovery.next(true, true) == 30000 && recovery.next(true, false) == 1000, "recovered");
        require(recovery.next(false, false) == -1 && recovery.next(true, false) == 1000, "disable cancels");
        File dir = Files.createTempDirectory("eado-hotspot-test").toFile();
        Inet4Address loopback = (Inet4Address) InetAddress.getByName("127.0.0.1");
        try (TrackHotspotServer server = new TrackHotspotServer(dir, loopback, 8, 0, 60_000L)) {
            Thread worker = new Thread(server::serve);
            worker.setDaemon(true);
            worker.start();

            TripStore archive = new TripStore(dir);
            archive.begin(1796112000000L);
            archive.append(10.1, 20.3, 1796112000000L);
            archive.append(10.1005, 20.3005, 1796112002000L);
            archive.finish();
            File saved = archive.list()[0];
            archive.begin(1796113000000L);
            archive.append(10.11, 20.31, 1796113000000L);

            byte[] wrongKey = MessageDigest.getInstance("SHA-256").digest(ascii("WRONG"));
            require(query(server.port(), wrongKey, "LIST", 1) == null, "invalid credentials");
            require(pair(server.port(), true) == null && server.pendingPairing() == null, "commitment checked");
            require(invalidPoint(server.port()), "off-curve point rejected");
            require(server.pendingPairing() == null, "off-curve point did not create request");
            ClientPairing discarded = pair(server.port(), false);
            require(discarded != null, "first negotiation completed");
            TrackHotspotServer.Pairing rejected = server.pendingPairing();
            require(rejected != null && rejected.code.equals(discarded.code), "independently derived comparison values");
            require(server.rejectPairing(rejected) && server.pendingPairing() == null, "explicit reject clears request");
            require(query(server.port(), discarded.key, "LIST", 2) == null, "rejected peer cannot read");

            ClientPairing accepted = pair(server.port(), false);
            require(accepted != null && accepted.code.matches("[0-9]{6}"), "exactly six digits");
            TrackHotspotServer.Pairing pending = server.pendingPairing();
            require(pending != null && pending.code.equals(accepted.code), "both displays agree");
            require(query(server.port(), accepted.key, "LIST", 1) == null, "valid DH key cannot read before confirmation");
            byte[] derivedTrust = hmac(accepted.key, "EADO3 REMEMBER");
            require(resume(server.port(), derivedTrust, 10) == null, "valid trust cannot resume before confirmation");
            require(pair(server.port(), false) == null, "second peer cannot replace displayed request");
            require(!server.approvePairing(rejected) && server.approvePairing(pending), "confirm exact visible request");
            require(server.isPaired() && server.pendingPairing() == null, "only approved session authorizes data access");
            byte[] key = accepted.key;
            String filename = saved.getName();
            require((filename + "\n").equals(new String(query(server.port(), key, "LIST", 1),
                    StandardCharsets.UTF_8)), "only finished trip is indexed");
            require(query(server.port(), key, "LIST", 1) == null, "replay prevention");
            require(Arrays.equals(Files.readAllBytes(saved.toPath()), query(server.port(), key,
                    "GET " + filename, 2)), "encrypted GPX matches original bytes");
            require(saved.isFile(), "legacy GET completion never deletes the local file");
            sendWithoutReading(server.port(), key, "GET " + filename, 30);
            require("ACK_SHA256_V1\n".equals(text(query(server.port(), key, "CAPS", 31)))
                    && saved.isFile(), "GET disconnect is not a durable-save ACK");
            require(query(server.port(), key, "GET ../" + filename, 3) == null, "cannot request parent files");
            require(query(server.port(), key, "GET trip-1796113000000.gpx", 4) == null, "cannot read active journal");
            require(query(server.port(), discarded.key, "LIST", 5) == null, "previous rejected peer's key stays rejected");
            require(pair(server.port(), false) == null, "no replacement after approval");
            byte[] remembered = server.rememberedKey();
            require(Arrays.equals(derivedTrust, remembered), "both sides derive the same remembered peer key");
            byte[] resumeKey = resume(server.port(), remembered, 10);
            require(resumeKey != null, "trusted peer resumes");
            require(resume(server.port(), remembered, 10) == null, "replayed reconnect cannot replace active session");
            require(query(server.port(), resumeKey, "LIST", 1) != null, "replayed reconnect cannot break current transfer");
            require(query(server.port(), key, "LIST", 6) != null, "first sync can finish during shared lifecycle");
            require(resume(server.port(), wrongKey, 11) == null, "unknown peer cannot resume");
            require(TrackHotspotServer.sameSubnet((Inet4Address) InetAddress.getByName("172.20.10.3"),
                    InetAddress.getByName("172.20.10.1"), 28), "iPhone hotspot peer");
            require(!TrackHotspotServer.sameSubnet((Inet4Address) InetAddress.getByName("172.20.10.3"),
                    InetAddress.getByName("172.20.10.30"), 28), "out-of-subnet peer");
            archive.append(10.1105, 20.3105, 1796113002000L);
            archive.finish();
            File previouslyDownloaded = new File(dir, "trip-1796113000000.gpx");
            byte[] priorDownload = query(server.port(), key, "GET " + previouslyDownloaded.getName(), 7);
            require(Arrays.equals(Files.readAllBytes(previouslyDownloaded.toPath()), priorDownload)
                    && previouslyDownloaded.isFile(), "earlier server download remains until saved ACK");
            server.close();
            worker.join(2000L);
            require(!worker.isAlive(), "closed session exits");

            try (TrackHotspotServer restarted = new TrackHotspotServer(dir, loopback, 8, 0, 60_000L,
                    remembered, false)) {
                Thread automatic = new Thread(restarted::serve);
                automatic.setDaemon(true);
                automatic.start();
                require(pair(restarted.port(), false) == null, "automatic listener rejects unknown pairing");
                require(query(restarted.port(), resumeKey, "LIST", 1) == null, "previous transport key cannot read after restart");
                byte[] newKey = resume(restarted.port(), remembered, 12);
                require(newKey != null && !Arrays.equals(resumeKey, newKey), "reconnect gets independent transport key");
                require(Arrays.equals(Files.readAllBytes(saved.toPath()), query(restarted.port(), newKey,
                        "GET " + filename, 1)), "remembered client automatically reads archived GPX");
                require("ACK_SHA256_V1\n".equals(text(query(restarted.port(), newKey, "CAPS", 2))), "capability survives reconnect");
                String digest = hex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(saved.toPath())));
                String wrongDigest = (digest.charAt(0) == '0' ? "1" : "0") + digest.substring(1);
                require("HASH_MISMATCH\n".equals(text(query(restarted.port(), newKey,
                        "ACK " + filename + " " + wrongDigest, 3))) && saved.isFile(), "ACK is bound to exact saved bytes");
                require(query(restarted.port(), wrongKey, "ACK " + filename + " " + digest, 4) == null
                        && saved.isFile(), "unauthorized ACK cannot delete");
                require(query(restarted.port(), newKey, "ACK ../" + filename + " " + digest, 5) == null
                        && saved.isFile(), "ACK path traversal rejected");
                require("OK\n".equals(text(query(restarted.port(), newKey, "ACK " + filename + " " + digest, 6)))
                        && !saved.exists() && previouslyDownloaded.isFile(), "ACK removes only its specified saved file");
                require(query(restarted.port(), newKey, "ACK " + filename + " " + digest, 6) == null,
                        "authenticated ACK replay nonce is rejected");
                require("ALREADY_ABSENT\n".equals(text(query(restarted.port(), newKey,
                        "ACK " + filename + " " + digest, 7))), "fresh-nonce repeated ACK is idempotent");
                require(text(query(restarted.port(), newKey, "LIST", 8)).equals(previouslyDownloaded.getName() + "\n"),
                        "unsent files remain indexed after another ACK");
                archive.begin(1796114000000L);
                archive.append(10.2, 20.4, 1796114000000L);
                require("NOT_READY\n".equals(text(query(restarted.port(), newKey,
                        "ACK trip-1796114000000.gpx " + digest, 9))) && archive.isOpen(), "active trip survives ACK");
                archive.append(10.2005, 20.4005, 1796114001000L);
                archive.finish();
                String pendingDigest = hex(MessageDigest.getInstance("SHA-256").digest(priorDownload));
                sendWithoutReading(restarted.port(), newKey,
                        "ACK " + previouslyDownloaded.getName() + " " + pendingDigest, 10);
                require("ALREADY_ABSENT\n".equals(text(query(restarted.port(), newKey,
                        "ACK " + previouslyDownloaded.getName() + " " + pendingDigest, 11)))
                        && !previouslyDownloaded.exists(), "lost ACK response safely retries across service restart");
                require(text(query(restarted.port(), newKey, "LIST", 12)).equals("trip-1796114000000.gpx\n"),
                        "new unsent trip remains after all prior saved receipts");
                restarted.close();
                automatic.join(2000L);
                require(!automatic.isAlive(), "automatic listener closes");
            }
            System.out.println("TrackHotspotServerTest passed");
        } finally {
            File[] files = dir.listFiles();
            if (files != null) for (File file : files) Files.deleteIfExists(file.toPath());
            Files.deleteIfExists(dir.toPath());
        }
    }

    private static final class ClientPairing {
        final String code;
        final byte[] key;
        ClientPairing(String code, byte[] key) { this.code = code; this.key = key; }
    }

    private static ClientPairing pair(int port, boolean wrongCommitment) throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
        generator.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair pair = generator.generateKeyPair();
        ECPublicKey own = (ECPublicKey) pair.getPublic();
        byte[] salt = new byte[16];
        new SecureRandom().nextBytes(salt);
        String reveal = String.format(Locale.ROOT, "04%064x%064x %s", own.getW().getAffineX(),
                own.getW().getAffineY(), hex(salt));
        try (Socket client = new Socket("127.0.0.1", port)) {
            client.setSoTimeout(4000);
            BufferedReader response = new BufferedReader(new InputStreamReader(client.getInputStream(),
                    StandardCharsets.US_ASCII));
            writeLine(client, "PAIR2 " + commit("C", wrongCommitment ? reveal + "!" : reveal));
            String committed = response.readLine();
            if (committed == null) return null;
            require(committed.matches("PAIR2 [0-9a-f]{64}"), "server commitment");
            writeLine(client, "KEY2 " + reveal);
            String opened = response.readLine();
            if (opened == null) return null;
            require(opened.matches("KEY2 04[0-9a-f]{128} [0-9a-f]{32}"), "server reveal");
            String peer = opened.substring(5);
            require(committed.substring(6).equals(commit("S", peer)), "server reveal opens commitment");
            ECPoint point = new ECPoint(new BigInteger(peer.substring(2, 66), 16),
                    new BigInteger(peer.substring(66, 130), 16));
            KeyAgreement ecdh = KeyAgreement.getInstance("ECDH");
            ecdh.init(pair.getPrivate());
            ecdh.doPhase(KeyFactory.getInstance("EC").generatePublic(new ECPublicKeySpec(point, own.getParams())), true);
            byte[] secret = ecdh.generateSecret();
            String transcript = "EADO2 " + reveal + " " + peer;
            byte[] code = hmac(secret, "CODE " + transcript);
            long prefix = Integer.toUnsignedLong(java.nio.ByteBuffer.wrap(code).getInt());
            return new ClientPairing(String.format(Locale.ROOT, "%06d", prefix % 1_000_000L),
                    hmac(secret, "KEY " + transcript));
        }
    }

    private static boolean invalidPoint(int port) throws Exception {
        try (Socket client = new Socket("127.0.0.1", port)) {
            client.setSoTimeout(4000);
            BufferedReader response = new BufferedReader(new InputStreamReader(client.getInputStream(),
                    StandardCharsets.US_ASCII));
            String reveal = String.format(Locale.ROOT, "04%064x%064x %032x", 0, 0, 0);
            writeLine(client, "PAIR2 " + commit("C", reveal));
            require(response.readLine().startsWith("PAIR2 "), "server commits before client reveal");
            writeLine(client, "KEY2 " + reveal);
            return response.readLine() == null;
        }
    }

    private static void writeLine(Socket socket, String line) throws Exception {
        socket.getOutputStream().write(ascii(line + "\n"));
        socket.getOutputStream().flush();
    }

    private static byte[] resume(int port, byte[] trust, int sequence) throws Exception {
        String clientNonce = String.format(Locale.ROOT, "%032x", sequence);
        try (Socket socket = new Socket("127.0.0.1", port)) {
            socket.setSoTimeout(4000);
            writeLine(socket, "R3 " + clientNonce + " " + hex(hmac(trust, "EADO3 R " + clientNonce)));
            BufferedReader reader = new BufferedReader(new InputStreamReader(socket.getInputStream(),
                    StandardCharsets.US_ASCII));
            String response = reader.readLine();
            if (response == null) return null;
            require(response.matches("R3 [0-9a-f]{32} [0-9a-f]{64}"), "resume response format");
            String[] fields = response.split(" ");
            String suffix = clientNonce + " " + fields[1];
            require(hex(hmac(trust, "EADO3 S " + suffix)).equals(fields[2]), "resume server authentication");
            return hmac(trust, "EADO3 KEY " + suffix);
        }
    }

    private static byte[] hmac(byte[] key, String text) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key, "HmacSHA256"));
        return mac.doFinal(ascii(text));
    }

    private static String commit(String role, String reveal) throws Exception {
        return hex(MessageDigest.getInstance("SHA-256").digest(ascii("EADO2 " + role + " " + reveal)));
    }

    private static String hex(byte[] data) {
        StringBuilder text = new StringBuilder();
        for (byte octet : data) text.append(String.format(Locale.ROOT, "%02x", octet & 255));
        return text.toString();
    }

    private static byte[] query(int port, byte[] key, String command, int requestID) throws Exception {
        String nonce = String.format(Locale.ROOT, "%032x", requestID);
        byte[] aad = ascii("EADO1 " + nonce + " " + command);
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key, "HmacSHA256"));
        StringBuilder proof = new StringBuilder();
        for (byte octet : mac.doFinal(aad)) proof.append(String.format(Locale.ROOT, "%02x", octet & 0xff));
        try (Socket client = new Socket("127.0.0.1", port)) {
            client.setSoTimeout(4000);
            client.getOutputStream().write(ascii("EADO1 " + nonce + " " + proof + " " + command + "\n"));
            DataInputStream response = new DataInputStream(client.getInputStream());
            int first = response.read();
            if (first < 0) return null;
            int length = (first << 24) | (response.readUnsignedByte() << 16)
                    | (response.readUnsignedByte() << 8) | response.readUnsignedByte();
            require(length >= 28 && length <= TrackHotspotServer.MAX_GPX_BYTES + 28, "authenticated response length");
            byte[] iv = new byte[12], sealed = new byte[length - 12];
            response.readFully(iv);
            response.readFully(sealed);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, iv));
            cipher.updateAAD(aad);
            return cipher.doFinal(sealed);
        }
    }

    private static void sendWithoutReading(int port, byte[] key, String command, int requestID) throws Exception {
        String nonce = String.format(Locale.ROOT, "%032x", requestID);
        String aad = "EADO1 " + nonce + " " + command;
        try (Socket client = new Socket("127.0.0.1", port)) {
            client.setSoTimeout(4000);
            writeLine(client, "EADO1 " + nonce + " " + hex(hmac(key, aad)) + " " + command);
            // Receiving only the first frame byte proves server processing while
            // deliberately losing the authenticated response body.
            require(client.getInputStream().read() >= 0, "response began before connection loss");
        }
    }

    private static String text(byte[] value) { return value == null ? null : new String(value, StandardCharsets.UTF_8); }

    private static byte[] ascii(String text) { return text.getBytes(StandardCharsets.US_ASCII); }

    private static void require(boolean predicate, String condition) {
        if (!predicate) throw new AssertionError(condition);
    }
}
