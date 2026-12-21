package cn.eado1027.track;

import java.io.File;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;

public final class DriveRadarLogTest {
    private static final int LIMIT = 512 * 1024;
    private static final String HEADER = "time,kind,hal_timestamp_ns,value\r\n";

    public static void main(String[] args) throws Exception {
        File root = Files.createTempDirectory("radar-test-").toFile();
        try {
            File dir = new File(root, "logs");
            File current = new File(dir, "drive.csv");
            File previous = new File(dir, "previous.csv");
            DriveRadarLog log = new DriveRadarLog(dir);
            for (String kind : new String[]{null, "", "=CMD", "G,1", "lower", "A\n", repeat(41)}) {
                log.record(kind, 1, "1");
            }
            for (String value : new String[]{null, "raw log", "1\n2", "1\r", "\"1\"", "=1", "+2",
                    "-1-2", " -1+1", "1, @cmd", "\t9", repeat(513), "[1, 2"}) {
                log.record("BAD", 0, value);
            }
            log.record("BAD", -1, "1");
            log.record("RADAR_16", 1082182417450043L, "[0, -1, 127, 15]");
            log.record("SPEED", 0, "4.25");
            log.record("END", 0, "");
            String first = await(current, ",END,0,\"\"\r\n");
            check(first.startsWith(HEADER), "header");
            check(first.split("\r\n").length == 4, "reject malformed or unsafe data");
            check(first.substring(HEADER.length(), HEADER.length() + 23)
                    .matches("[0-9]{4}-[0-9]{2}-[0-9]{2} [0-9]{2}:[0-9]{2}:[0-9]{2}\\.[0-9]{3}"), "time");
            check(first.contains(",RADAR_16,ns:1082182417450043,\"[0, -1, 127, 15]\"\r\n"), "ns and CSV");
            check(first.contains(",SPEED,0,\"4.25\"\r\n"), "decimal");

            for (int i = 1; i <= 2; i++) {
                try (RandomAccessFile file = new RandomAccessFile(current, "rw")) {
                    file.setLength(LIMIT - 1);
                }
                log.record("TURN", i, "-1");
                String rotated = await(current, ",TURN,ns:" + i + ",\"-1\"\r\n");
                check(rotated.startsWith(HEADER) && current.length() < LIMIT, "fresh current");
                check(previous.length() == LIMIT - 1 && dir.list().length == 2, "bounded history");
            }
            check(read(previous).contains(",TURN,ns:1,"), "keep only previous generation");

            File foreign = new File(root, "drive.csv");
            Files.write(foreign.toPath(), "unrelated".getBytes(StandardCharsets.US_ASCII));
            new DriveRadarLog(null).record("R", 0, "1");
            new DriveRadarLog(foreign).record("R", 0, "1");
            new DriveRadarLog(root).record("R", 0, "1");
            log.record("ALIVE", 0, "0");
            await(current, ",ALIVE,0,\"0\"\r\n");
            check(read(foreign).equals("unrelated"), "preserve unrelated file");
            testCleanup(root);
            System.out.println("DriveRadarLogTest: CSV, rotation, storage failure, safe cleanup and resume passed");
        } finally {
            clean(root);
        }
    }

    private static void testCleanup(File root) throws Exception {
        File ext = new File(root, "external");
        File local = new File(root, "drive-radar"), other = new File(ext, "drive-radar");
        DriveRadarLog.Storage paths = external -> external ? ext : root;
        DriveRadarLog writer = new DriveRadarLog(local);
        writer.record("START", 0, "");
        new DriveRadarLog(other).record("RADAR", 1, "3");
        check(manage(paths, false).bytes > 0, "queued behind writes");
        File current = new File(local, "drive.csv"), previous = new File(local, "previous.csv");
        Files.copy(current.toPath(), previous.toPath());
        File remote = new File(other, "drive.csv");
        File keep = new File(local, "trip.gpx");
        Files.copy(current.toPath(), keep.toPath());
        long expected = current.length() + previous.length() + remote.length();
        check(manage(paths, false).bytes == expected, "count only both owned generations");
        DriveRadarLog.Usage cleared = manage(paths, true);
        check(!cleared.incomplete && cleared.removed == expected && cleared.bytes == 0, "freed size");
        check(keep.exists() && !remote.exists() && !current.exists() && !previous.exists(), "scope");
        check(manage(paths, true).removed == 0, "repeat safely");
        writer.record("RESUME", 0, "1");
        check(manage(paths, false).bytes > 0 && read(current).contains("RESUME"), "resume");
        Files.write(previous.toPath(), "unrelated".getBytes(StandardCharsets.US_ASCII));
        Files.createSymbolicLink(remote.toPath(), keep.toPath());
        check(manage(paths, true).incomplete && keep.exists() && Files.isSymbolicLink(remote.toPath())
                && read(previous).equals("unrelated"), "skip symlinks and unowned CSV");
        check(manage(external -> external ? null : ext, false).incomplete, "missing volume");
    }

    private static DriveRadarLog.Usage manage(DriveRadarLog.Storage paths, boolean clear) throws Exception {
        java.util.concurrent.ArrayBlockingQueue<DriveRadarLog.Usage> result =
                new java.util.concurrent.ArrayBlockingQueue<>(1);
        check(DriveRadarLog.manage(paths, clear, result::add), "accepted");
        DriveRadarLog.Usage usage = result.poll(5, java.util.concurrent.TimeUnit.SECONDS);
        check(usage != null, "maintenance callback");
        return usage;
    }

    private static String repeat(int length) {
        char[] text = new char[length];
        Arrays.fill(text, '9');
        return new String(text);
    }

    private static String await(File file, String suffix) throws Exception {
        long deadline = System.nanoTime() + 5_000_000_000L;
        do {
            if (file.isFile()) {
                try {
                    String text = read(file);
                    if (text.endsWith(suffix)) return text;
                } catch (java.nio.file.NoSuchFileException rotating) { }
            }
            Thread.sleep(10);
        } while (System.nanoTime() < deadline);
        throw new AssertionError("No appended row " + suffix);
    }

    private static String read(File file) throws Exception {
        return new String(Files.readAllBytes(file.toPath()), StandardCharsets.US_ASCII);
    }

    private static void clean(File file) throws Exception {
        File[] children = file.listFiles();
        if (children != null) for (File child : children) clean(child);
        Files.deleteIfExists(file.toPath());
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
}
