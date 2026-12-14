package cn.eado1027.track;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.Charset;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;
import java.util.regex.Pattern;

/** One writer owns a journal; independent instances may list completed files. */
public final class TripStore {
    /** Shared by independent recorder/server/UI instances in this process. */
    private static final Object COMPLETED_LOCK = new Object();
    private static final String JOURNAL = ".journal";
    private static final String GPX = ".gpx";
    private static final Pattern SAVED_NAME = Pattern.compile("trip-[0-9]{1,19}(?:-[0-9]{1,10})?\\.gpx");
    private static final long SYNC_MS = 15_000;
    private static final long BREAK_MS = 90_000;
    private static final long MAX_TIME_MS = 253_402_300_799_999L;

    private final File directory;
    private File active;
    private FileOutputStream writer;
    private long lastTime;
    private long syncAt;
    private int unsynced;

    public TripStore(File tripsDir) {
        directory = tripsDir;
    }

    public boolean isOpen() {
        return writer != null;
    }

    public File[] list() {
        File[] files = directory.listFiles(file -> SAVED_NAME.matcher(file.getName()).matches() && file.isFile());
        if (files == null) return new File[0];
        Arrays.sort(files, (a, b) -> {
            int newerFirst = Long.compare(b.lastModified(), a.lastModified());
            return newerFirst == 0 ? b.getName().compareTo(a.getName()) : newerFirst;
        });
        return files;
    }

    /** Delete one explicitly selected, finalized GPX confined to the private trip directory. */
    public boolean deleteCompleted(String name) throws IOException {
        synchronized (COMPLETED_LOCK) { return deleteCompletedLocked(name); }
    }

    private boolean deleteCompletedLocked(String name) throws IOException {
        if (name == null || !SAVED_NAME.matcher(name).matches()) return false;
        File root = directory.getCanonicalFile();
        File file = new File(root, name);
        if (!file.equals(file.getCanonicalFile()) || !file.isFile()) return false;
        String stem = name.substring(0, name.length() - GPX.length());
        // Do not let recovery resurrect a file while this name still has a journal.
        if (new File(root, stem + JOURNAL).exists() || new File(root, stem + ".gpx.tmp").exists()) return false;
        return file.delete();
    }

    public enum Acknowledgement { DELETED, ALREADY_ABSENT, NOT_READY, HASH_MISMATCH, DELETE_FAILED }

    /**
     * Called only after an authenticated client explicitly reports durable saving.
     * SHA-256 binds that report to the exact original GPX, not merely its filename.
     */
    public Acknowledgement acknowledgeCompleted(String name, String sha256, long maximumBytes) throws IOException {
        synchronized (COMPLETED_LOCK) {
            if (name == null || !SAVED_NAME.matcher(name).matches() || sha256 == null
                    || !sha256.matches("[0-9a-f]{64}") || maximumBytes <= 0) return Acknowledgement.NOT_READY;
            File root = directory.getCanonicalFile();
            File file = new File(root, name);
            if (!file.equals(file.getCanonicalFile())) return Acknowledgement.NOT_READY;
            String stem = name.substring(0, name.length() - GPX.length());
            File journal = new File(root, stem + JOURNAL), temporary = new File(root, stem + ".gpx.tmp");
            if (journal.exists() || temporary.exists()) return Acknowledgement.NOT_READY;
            if (!file.exists()) return Acknowledgement.ALREADY_ABSENT;
            if (!file.isFile() || file.length() <= 0 || file.length() > maximumBytes) return Acknowledgement.NOT_READY;
            MessageDigest digest;
            try { digest = MessageDigest.getInstance("SHA-256"); }
            catch (NoSuchAlgorithmException unavailable) { throw new IOException("SHA-256 unavailable", unavailable); }
            long bytes = 0;
            try (FileInputStream input = new FileInputStream(file)) {
                byte[] buffer = new byte[8192];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    bytes += count;
                    if (bytes > maximumBytes) return Acknowledgement.NOT_READY;
                    digest.update(buffer, 0, count);
                }
            }
            byte[] expected = new byte[32];
            for (int i = 0; i < expected.length; i++) expected[i] = (byte)
                    ((Character.digit(sha256.charAt(i * 2), 16) << 4) | Character.digit(sha256.charAt(i * 2 + 1), 16));
            if (!MessageDigest.isEqual(expected, digest.digest())) return Acknowledgement.HASH_MISMATCH;
            // The same lock also covers reservation and publication, so no new
            // active journal can appear between this check and deleting this GPX.
            if (journal.exists() || temporary.exists() || !file.equals(file.getCanonicalFile())
                    || file.length() != bytes) return Acknowledgement.NOT_READY;
            if (file.delete()) return Acknowledgement.DELETED;
            return file.exists() ? Acknowledgement.DELETE_FAILED : Acknowledgement.ALREADY_ABSENT;
        }
    }

    public void recover() throws IOException {
        if (isOpen()) throw new IOException("Cannot recover while a trip is open");
        File[] journals = directory.listFiles((dir, name) -> name.startsWith("trip-") && name.endsWith(JOURNAL));
        if (journals == null) return;
        IOException failed = null;
        for (File journal : journals) {
            try {
                finalizeJournal(journal);
            } catch (IOException e) {
                if (failed == null) failed = e;
            }
        }
        if (failed != null) throw failed;
    }

    public void begin(long timeMs) throws IOException {
        synchronized (COMPLETED_LOCK) { beginLocked(timeMs); }
    }

    private void beginLocked(long timeMs) throws IOException {
        if (isOpen()) throw new IOException("A trip is already open");
        if (!validTime(timeMs)) throw new IOException("Invalid trip time");
        if (!directory.isDirectory() && !directory.mkdirs() && !directory.isDirectory()) {
            throw new IOException("Cannot create trip directory");
        }
        String base = "trip-" + timeMs;
        for (int i = 0; i < 1_000; i++) {
            String stem = i == 0 ? base : base + "-" + i;
            if (new File(directory, stem + GPX).exists()) continue;
            File journal = new File(directory, stem + JOURNAL);
            if (!journal.createNewFile()) continue;
            writer = new FileOutputStream(journal, true);
            active = journal;
            lastTime = 0;
            unsynced = 0;
            syncAt = monotonicMs();
            return;
        }
        throw new IOException("Cannot reserve trip file");
    }

    public void append(double lat, double lon, long timeMs) throws IOException {
        if (!isOpen()) throw new IOException("No trip is open");
        if (!validTime(timeMs) || timeMs <= lastTime || !validPoint(lat, lon)) return;
        long now = monotonicMs();
        // End marker makes a partially-written last line distinguishable from a valid point.
        String row = timeMs + "," + lat + "," + lon + ";\n";
        writer.write(row.getBytes(Charset.forName("US-ASCII")));
        unsynced++;
        if (lastTime == 0 || unsynced >= 4 || now - syncAt >= SYNC_MS) sync(now);
        lastTime = timeMs;
    }

    /** Optional timer hook: persist even when no newer fix arrives. */
    public void checkpoint() throws IOException {
        if (unsynced == 0 || !isOpen()) return;
        long now = monotonicMs();
        if (now - syncAt >= SYNC_MS) sync(now);
    }

    /** Immediately persist pending fixes without ending the active trip. */
    public void flushPending() throws IOException {
        if (!isOpen() || unsynced == 0) return;
        sync(monotonicMs());
    }

    public void finish() throws IOException {
        if (!isOpen()) return;
        File journal = active;
        FileOutputStream output = writer;
        try (FileOutputStream closing = output) {
            flushPending();
        } finally {
            writer = null;
            active = null;
            unsynced = 0;
        }
        finalizeJournal(journal);
    }

    private void sync(long now) throws IOException {
        writer.getFD().sync();
        unsynced = 0;
        syncAt = now;
    }

    private static long monotonicMs() {
        return System.nanoTime() / 1_000_000;
    }

    private static boolean validTime(long timeMs) {
        return timeMs > 0 && timeMs <= MAX_TIME_MS;
    }

    private static boolean validPoint(double latitude, double longitude) {
        return latitude >= -90 && latitude <= 90 && longitude >= -180 && longitude <= 180;
    }

    private void finalizeJournal(File journal) throws IOException {
        synchronized (COMPLETED_LOCK) { finalizeJournalLocked(journal); }
    }

    private void finalizeJournalLocked(File journal) throws IOException {
        String name = journal.getName();
        String stem = name.substring(0, name.length() - JOURNAL.length());
        File target = new File(directory, stem + GPX);
        File temp = new File(directory, stem + ".gpx.tmp");
        if (target.isFile()) {
            remove(temp);
            remove(journal);
            return;
        }
        int count = 0;
        long last = 0;
        SimpleDateFormat utc = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US);
        utc.setTimeZone(TimeZone.getTimeZone("UTC"));
        try (BufferedReader input = new BufferedReader(new InputStreamReader(new FileInputStream(journal), Charset.forName("US-ASCII")));
             FileOutputStream raw = new FileOutputStream(temp);
             BufferedWriter gpx = new BufferedWriter(new OutputStreamWriter(raw, Charset.forName("UTF-8")))) {
            gpx.write("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                    + "<gpx version=\"1.1\" creator=\"1027EADO\" xmlns=\"http://www.topografix.com/GPX/1/1\">\n"
                    + "<trk><trkseg>\n");
            String row;
            while ((row = input.readLine()) != null) {
                int first = row.indexOf(',');
                int second = row.indexOf(',', first + 1);
                if (first < 1 || second <= first + 1 || !row.endsWith(";") || row.length() <= second + 2) continue;
                long time;
                double lat;
                double lon;
                try {
                    time = Long.parseLong(row.substring(0, first));
                    lat = Double.parseDouble(row.substring(first + 1, second));
                    lon = Double.parseDouble(row.substring(second + 1, row.length() - 1));
                } catch (NumberFormatException badRow) {
                    continue;
                }
                if (!validTime(time) || time <= last || !validPoint(lat, lon)) continue;
                if (last != 0 && time - last > BREAK_MS) gpx.write("</trkseg><trkseg>\n");
                if (lon == 180) lon = -180; // Equivalent meridian; GPX excludes positive 180.
                // BigDecimal prevents scientific notation (not valid GPX decimal attributes).
                gpx.write("<trkpt lat=\"" + java.math.BigDecimal.valueOf(lat).toPlainString()
                        + "\" lon=\"" + java.math.BigDecimal.valueOf(lon).toPlainString()
                        + "\"><time>" + utc.format(new Date(time)) + "</time></trkpt>\n");
                last = time;
                count++;
            }
            gpx.write("</trkseg></trk>\n</gpx>\n");
            gpx.flush();
            if (count >= 2) raw.getFD().sync();
        }
        if (count < 2) {
            remove(temp);
        } else {
            if (!temp.renameTo(target)) throw new IOException("Cannot publish GPX file");
            target.setLastModified(last);
        }
        remove(journal);
    }

    private static void remove(File file) throws IOException {
        if (file.exists() && !file.delete() && file.exists()) throw new IOException("Cannot remove trip journal artifact");
    }
}
