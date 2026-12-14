package cn.eado1027.track;

import java.io.File;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.nio.file.Files;

/** Start the actual Android server with synthetic data for the Swift interoperability check. */
public final class CarHotspotJavaFixture {
    public static void main(String[] args) throws Exception {
        if (args.length != 1) throw new IllegalArgumentException("Provide this Mac's private IPv4 address");
        Inet4Address ip = (Inet4Address) InetAddress.getByName(args[0]);
        File directory = Files.createTempDirectory("eado-interop-").toFile();
        directory.deleteOnExit();
        TripStore store = new TripStore(directory);
        store.begin(1700000000000L);
        store.append(39.90, 116.40, 1700000000000L);
        store.append(39.91, 116.42, 1700000005000L);
        store.finish();
        for (File trip : store.list()) trip.deleteOnExit();
        byte[] rememberedKey;
        BufferedReader input = new BufferedReader(new InputStreamReader(System.in));
        try (TrackHotspotServer server = new TrackHotspotServer(directory, ip, 24, 0, 15000L)) {
            Thread worker = new Thread(server::serve, "java-interop-listener");
            worker.setDaemon(true);
            worker.start();
            System.out.println(ip.getHostAddress() + ":" + server.port());
            System.out.flush();
            long until = System.nanoTime() + 10_000_000_000L;
            TrackHotspotServer.Pairing pending;
            while ((pending = server.pendingPairing()) == null && System.nanoTime() < until) Thread.sleep(25L);
            if (pending == null) throw new IllegalStateException("No validated pending pairing");
            System.out.println("Java pairing code: " + pending.code);
            System.out.flush();
            if (!"approve".equals(input.readLine()) || !server.approvePairing(pending)) {
                throw new IllegalStateException("No fixture approval");
            }
            rememberedKey = server.rememberedKey();
            if (rememberedKey == null || rememberedKey.length != 32) throw new IllegalStateException("Peer was not remembered");
            System.out.println("approved");
            System.out.flush();
            if (!"restart".equals(input.readLine())) throw new IllegalStateException("No cross-client restart request");
        }
        try (TrackHotspotServer restarted = new TrackHotspotServer(directory, ip, 24, 0, 15000L, rememberedKey, false)) {
            Thread worker = new Thread(restarted::serve, "java-interop-restarted");
            worker.setDaemon(true);
            worker.start();
            System.out.println(ip.getHostAddress() + ":" + restarted.port());
            System.out.flush();
            input.readLine();
        }
    }
}
