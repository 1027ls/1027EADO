package cn.eado1027.track;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.Charset;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/** Numeric radar diagnostics only. No disk access or waiting for space on the caller thread. */
final class DriveRadarLog {
    private static final int LIMIT = 512 * 1024;
    private static final Charset ASCII = Charset.forName("US-ASCII");
    private static final byte[] HEADER = "time,kind,hal_timestamp_ns,value\r\n".getBytes(ASCII);
    private static final Pattern KIND = Pattern.compile("[A-Z_0-9]{1,40}");
    private static final String NUMBER = "-?[0-9]++(?:\\.[0-9]++)?";
    private static final Pattern NUMBERS = Pattern.compile(" *+" + NUMBER + "(?: *+, *+" + NUMBER + ")*+ *+");

    // One bounded writer, including across desktop service restarts. Drop overflow, never run on UI.
    private static final ThreadPoolExecutor WRITER = new ThreadPoolExecutor(
            1, 1, 10L, TimeUnit.SECONDS, new ArrayBlockingQueue<Runnable>(256), task -> {
                Thread thread = new Thread(task, "eado-radar-log");
                thread.setDaemon(true);
                return thread;
            }, new ThreadPoolExecutor.AbortPolicy());
    static { WRITER.allowCoreThreadTimeOut(true); }

    private static final String CURRENT = "drive.csv", PREVIOUS = "previous.csv";
    private final File directory;

    DriveRadarLog(File directory) {
        this.directory = directory;
    }

    void record(String kind, long ns, String value) {
        if (directory == null || ns < 0 || kind == null || kind.length() > 40
                || !KIND.matcher(kind).matches() || !validValue(value)) return;
        long wallTime = System.currentTimeMillis();
        try {
            WRITER.execute(() -> {
                try {
                    String time = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
                            .format(new Date(wallTime));
                    String line = time + "," + kind + "," + (ns == 0 ? "0" : "ns:" + ns)
                            + ",\"" + value + "\"\r\n";
                    append(line.getBytes(ASCII));
                } catch (IOException | RuntimeException ignored) {
                    // The removable volume may disappear during a drive.
                }
            });
        } catch (RuntimeException ignored) { }
    }

    interface Storage { File root(boolean external); }
    interface Callback { void done(Usage result); }
    static final class Usage {
        long bytes, removed;
        boolean incomplete;
    }

    // Queue maintenance behind prior writes, including writes from a previous service instance.
    static boolean manage(Storage storage, boolean clear, Callback callback) {
        try {
            WRITER.execute(() -> {
                Usage usage = new Usage();
                for (boolean external : new boolean[]{false, true}) {
                    try {
                        File root = storage.root(external);
                        if (root == null) { usage.incomplete = true; continue; }
                        File dir = new File(root.getCanonicalFile(), "drive-radar");
                        if (!dir.exists()) continue;
                        if (!dir.equals(dir.getCanonicalFile()) || !dir.isDirectory() || !dir.canRead()) {
                            usage.incomplete = true;
                            continue;
                        }
                        for (String name : new String[]{PREVIOUS, CURRENT}) {
                            File log = new File(dir, name);
                            if (!log.exists()) continue;
                            if (!ours(log)) { usage.incomplete = true; continue; }
                            long size = log.length();
                            if (clear && log.delete()) usage.removed += size;
                            else {
                                usage.bytes += size;
                                if (clear) usage.incomplete = true;
                            }
                        }
                    } catch (IOException | RuntimeException unavailable) {
                        usage.incomplete = true;
                    }
                }
                callback.done(usage);
            });
            return true;
        } catch (RuntimeException busy) {
            return false;
        }
    }

    private static boolean validValue(String value) {
        if (value == null || value.length() > 512) return false;
        if (value.isEmpty()) return true;
        if (value.startsWith("[") && value.endsWith("]")) {
            value = value.substring(1, value.length() - 1);
            if (value.isEmpty()) return true;
        }
        return NUMBERS.matcher(value).matches();
    }

    private void append(byte[] row) throws IOException {
        File dir = directory.getCanonicalFile();
        if (!dir.isDirectory() && !dir.mkdirs()) return;
        File current = new File(dir, CURRENT);
        boolean create = !current.exists();
        if (!create) {
            if (!ours(current)) return;
            if (current.length() + row.length > LIMIT) {
                File previous = new File(dir, PREVIOUS);
                if (previous.exists() && !ours(previous)) return;
                if (!current.renameTo(previous)) return;
                create = true;
            }
        }
        if (create && !current.createNewFile()) return;
        try (FileOutputStream out = new FileOutputStream(current, true)) {
            if (create) out.write(HEADER);
            out.write(row);
        }
    }

    private static boolean ours(File file) throws IOException {
        if (!file.isFile() || !file.equals(file.getCanonicalFile())) return false;
        try (FileInputStream in = new FileInputStream(file)) {
            byte[] header = new byte[HEADER.length];
            int n = in.read(header);
            return n == HEADER.length && java.util.Arrays.equals(header, HEADER);
        }
    }
}
