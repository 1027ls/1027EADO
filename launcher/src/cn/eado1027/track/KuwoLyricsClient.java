package cn.eado1027.track;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.json.JSONArray;
import org.json.JSONObject;

/** Kuwo's public HTTPS lyrics endpoint recovered from qzm's own URL construction.
 * No account, cookie, SDK key, player storage, or original application code is used.
 * All callbacks are on the main thread; a replacement request invalidates older work.
 */
public final class KuwoLyricsClient {
    public interface Callback { void onResult(Result result); }

    public static final class Result {
        public final String mediaId, title, artist, lrc, source, message, artworkUri;
        public final boolean success;
        private Result(String id, String title, String artist, String lrc, String message) {
            this(id, title, artist, lrc, message, "");
        }
        private Result(String id, String title, String artist, String lrc, String message, String artworkUri) {
            this.mediaId = clean(id); this.title = clean(title); this.artist = clean(artist);
            this.lrc = lrc == null ? "" : lrc;
            this.success = !this.lrc.isEmpty();
            this.source = this.success ? "酷我在线歌词" : "";
            this.message = clean(message);
            this.artworkUri = artworkUri == null ? "" : artworkUri;
        }
    }

    static final int MAX_RESPONSE_BYTES = 1024 * 1024;
    static final int MAX_LRC_CHARS = 256 * 1024;
    static final int MAX_LINES = 4000;
    static final long MAX_TIME_MS = 24L * 60L * 60L * 1000L;
    private static final long TIMEOUT_MS = 6000L;
    private static final long SUCCESS_CACHE_MS = 24L * 60L * 60L * 1000L;
    private static final long FAILURE_CACHE_MS = 30L * 1000L;
    private static final String ENDPOINT = "https://m.kuwo.cn/newh5/singles/songinfoandlrc?httpsStatus=1&musicId=";
    // The current official play_detail page's getLyric() uses this same-provider route.
    private static final String CURRENT_ENDPOINT = "https://www.kuwo.cn/openapi/v1/www/lyric/getlyric?musicId=";
    private static final Charset UTF8 = Charset.forName("UTF-8");
    private final Object lock = new Object();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newFixedThreadPool(2, threads("eado-kuwo-lyrics"));
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(threads("eado-kuwo-deadline"));
    private final LinkedHashMap<String, CacheEntry> cache = new LinkedHashMap<String, CacheEntry>(16, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, CacheEntry> entry) { return size() > 24; }
    };
    private Job active;
    private long generation;
    private boolean released;

    public KuwoLyricsClient(Context context) { }

    /** This package is the supplied and physically verified Kuwo build. */
    public static boolean isSupportedPackage(String packageName) {
        return "cn.etouch.ecalendar.chancar".equals(packageName);
    }

    /** Only an exact numeric Kuwo rid is accepted, never a guessed first search result. */
    public void request(String playerPackage, String mediaId, String title, String artist, Callback callback) {
        if (callback == null) return;
        final Job job;
        final Job previous;
        final CacheEntry cached;
        synchronized (lock) {
            if (released) return;
            previous = active;
            job = new Job(++generation, clean(mediaId), clean(title), clean(artist), callback);
            active = job;
            CacheEntry value = cache.get(job.id);
            cached = value != null && value.expiresAt > now() ? value : null;
        }
        cancelJob(previous);
        if (!isSupportedPackage(playerPackage)) {
            deliver(job, failure(job, "当前播放器不支持酷我在线歌词"), false); return;
        }
        if (!validMediaId(job.id)) {
            deliver(job, failure(job, "酷我尚未提供有效歌曲 ID"), false); return;
        }
        if (cached != null) {
            deliver(job, new Result(job.id, job.title, job.artist, cached.result.lrc,
                    cached.result.message, cached.result.artworkUri), false);
            return;
        }
        synchronized (lock) {
            if (!isCurrent(job)) return;
            job.deadline = timer.schedule(new Runnable() {
                @Override public void run() {
                    job.timedOut = true;
                    deliver(job, failure(job, "酷我歌词连接超时，可稍后重试"), true);
                    closeConnection(job);
                    Future<?> pending = job.future;
                    if (pending != null) pending.cancel(true);
                }
            }, TIMEOUT_MS, TimeUnit.MILLISECONDS);
            job.future = worker.submit(new Runnable() {
                @Override public void run() { fetch(job); }
            });
        }
    }

    public void cancel() {
        final Job previous;
        synchronized (lock) { previous = active; active = null; generation++; }
        cancelJob(previous);
    }

    /** Clear one song's cached result so an explicit refresh may request it again. */
    public void invalidate(String mediaId) {
        synchronized (lock) { cache.remove(clean(mediaId)); }
    }

    public void release() {
        synchronized (lock) { if (released) return; released = true; }
        cancel(); worker.shutdownNow(); timer.shutdownNow();
        synchronized (lock) { cache.clear(); }
    }

    private void fetch(Job job) {
        Result result = null;
        try { result = download(job, false); }
        catch (Exception ignored) { }
        // The old qzm endpoint now returns business status 301 for some valid rids.
        // Only the current official Kuwo page's exact-rid route is tried as fallback.
        // Both attempts share the original six-second deadline and cancellation token.
        if (!job.cancelled && !job.timedOut && (result == null || !result.success)) {
            try { result = combineResponses(result, download(job, true)); }
            catch (Exception ignored) { }
        }
        if (!job.cancelled && !job.timedOut) {
            deliver(job, result == null ? failure(job, "暂时无法获取酷我歌词，可稍后重试") : result, true);
        }
    }

    private Result download(Job job, boolean currentSite) throws IOException {
        HttpURLConnection connection = null;
        try {
            if (job.cancelled || job.timedOut) throw new IOException("cancelled");
            connection = (HttpURLConnection) new URL((currentSite ? CURRENT_ENDPOINT : ENDPOINT) + job.id).openConnection();
            job.connection = connection;
            if (job.cancelled || job.timedOut) throw new IOException("cancelled");
            // Reserve most of the shared deadline for the current official route.
            int attemptTimeout = currentSite ? (int) TIMEOUT_MS : 1800;
            connection.setConnectTimeout(attemptTimeout);
            connection.setReadTimeout(attemptTimeout);
            connection.setInstanceFollowRedirects(false);
            connection.setRequestProperty("Accept", "application/json");
            connection.setRequestProperty("User-Agent", currentSite ? "Mozilla/5.0" : "Mozilla/5.0 (Android; 1027EADO)");
            if (currentSite) connection.setRequestProperty("Referer", "https://www.kuwo.cn/play_detail/" + job.id);
            connection.setUseCaches(false);
            int status = connection.getResponseCode();
            if (status != 200) throw new IOException("http");
            int length = connection.getContentLength();
            if (length > MAX_RESPONSE_BYTES) throw new IOException("large");
            InputStream stream = connection.getInputStream();
            String json;
            try { json = readBounded(stream, job); }
            finally { try { stream.close(); } catch (IOException ignored) { } }
            return parseResponse(json, job.id, job.title, job.artist);
        } finally {
            if (connection != null) connection.disconnect();
            if (job.connection == connection) job.connection = null;
        }
    }

    private static String readBounded(InputStream stream, Job job) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        byte[] buffer = new byte[4096];
        int count;
        while ((count = stream.read(buffer)) != -1) {
            if (job.cancelled || job.timedOut || Thread.currentThread().isInterrupted()) throw new IOException("cancelled");
            if (bytes.size() + count > MAX_RESPONSE_BYTES) throw new IOException("large");
            bytes.write(buffer, 0, count);
        }
        return new String(bytes.toByteArray(), UTF8);
    }

    /** Pure JSON-to-LRC conversion. Exposed for offline fixture validation. */
    public static Result parseResponse(String json, String mediaId, String title, String artist) {
        String id = clean(mediaId);
        if (!validMediaId(id)) return new Result(id, title, artist, "", "酷我尚未提供有效歌曲 ID");
        if (json == null || json.length() > MAX_RESPONSE_BYTES) return new Result(id, title, artist, "", "酷我歌词响应过大或为空");
        try {
            JSONObject root = new JSONObject(json);
            String status = root.optString("status", "");
            boolean ok = "200".equals(status) || (status.isEmpty() && "200".equals(root.optString("code", "")) && root.optBoolean("success", true));
            if (!ok) return new Result(id, title, artist, "", "酷我暂未返回这首歌的歌词");
            JSONObject data = root.optJSONObject("data");
            if (data == null) return new Result(id, title, artist, "", "酷我尚未提供这首歌的歌词");
            JSONObject song = data.optJSONObject("songinfo");
            String artworkUri = "";
            if (song != null) {
                String returnedId = first(song, "rid", "musicId", "musicrid");
                if (!returnedId.isEmpty() && validMediaId(returnedId) && !id.equals(returnedId)) {
                    return new Result(id, title, artist, "", "酷我返回的歌曲不匹配");
                }
                // qzm's h0 reads data.songinfo.pic from this same exact-rid
                // response. Require a positive identity match before exposing
                // its URI; absent/invalid IDs must never lend another song art.
                if (id.equals(returnedId)) artworkUri = safeArtworkUri(song.optString("pic", ""));
            }
            JSONArray lines = data.optJSONArray("lrclist");
            if (lines == null || lines.length() == 0)
                return new Result(id, title, artist, "", "酷我尚未提供这首歌的歌词", artworkUri);
            if (lines.length() > MAX_LINES) return new Result(id, title, artist, "", "酷我歌词行数超出限制");
            List<Line> parsed = new ArrayList<Line>();
            int chars = 0;
            for (int i = 0; i < lines.length(); i++) {
                JSONObject row = lines.optJSONObject(i);
                if (row == null) continue;
                long time = parseTime(row.optString("time", ""));
                String text = row.optString("lineLyric", "").replace('\r', ' ').replace('\n', ' ').replace('\u0000', ' ').trim();
                if (time < 0 || text.isEmpty()) continue;
                // Embedded timestamps cannot inject a second lyric timeline.
                text = text.replace('[', '［').replace(']', '］');
                chars += text.length() + 18;
                if (chars > MAX_LRC_CHARS) return new Result(id, title, artist, "", "酷我歌词长度超出限制");
                parsed.add(new Line(time, text));
            }
            Collections.sort(parsed, new Comparator<Line>() {
                @Override public int compare(Line a, Line b) { return a.time < b.time ? -1 : a.time == b.time ? 0 : 1; }
            });
            StringBuilder lrc = new StringBuilder();
            for (Line line : parsed) lrc.append(formatTime(line.time)).append(line.text).append('\n');
            return new Result(id, title, artist, lrc.toString(),
                    lrc.length() == 0 ? "酷我尚未提供可用的逐行歌词" : "", artworkUri);
        } catch (Exception error) {
            return new Result(id, title, artist, "", "酷我歌词格式暂不支持");
        }
    }

    /** A same-request official lyric fallback need not repeat the verified cover. */
    static Result combineResponses(Result previous, Result next) {
        if (next == null) return previous;
        if (previous == null || !previous.mediaId.equals(next.mediaId)
                || !previous.title.equals(next.title) || !previous.artist.equals(next.artist)
                || previous.artworkUri.isEmpty() || !next.artworkUri.isEmpty()) return next;
        return new Result(next.mediaId, next.title, next.artist, next.lrc, next.message, previous.artworkUri);
    }

    private static String safeArtworkUri(String supplied) {
        String value = clean(supplied);
        if (value.isEmpty() || value.length() > 4096) return "";
        try {
            URI uri = new URI(value);
            String scheme = uri.getScheme();
            if ((!"https".equalsIgnoreCase(scheme) && !"http".equalsIgnoreCase(scheme))
                    || uri.isOpaque() || uri.getHost() == null || uri.getHost().isEmpty()
                    || uri.getRawUserInfo() != null) return "";
            return value;
        } catch (Exception malformed) { return ""; }
    }

    private void deliver(final Job job, final Result result, boolean remember) {
        synchronized (lock) {
            if (!isCurrent(job) || job.cancelled || !job.completed.compareAndSet(false, true)) return;
            if (job.deadline != null) job.deadline.cancel(false);
            if (remember) cache.put(job.id, new CacheEntry(result, now() + (result.success ? SUCCESS_CACHE_MS : FAILURE_CACHE_MS)));
        }
        main.post(new Runnable() {
            @Override public void run() {
                synchronized (lock) { if (!isCurrent(job) || job.cancelled) return; }
                job.callback.onResult(result);
            }
        });
    }

    private boolean isCurrent(Job job) { return !released && active == job && generation == job.generation; }
    private static Result failure(Job job, String message) { return new Result(job.id, job.title, job.artist, "", message); }
    private static void cancelJob(Job job) {
        if (job == null) return;
        job.cancelled = true;
        if (job.deadline != null) job.deadline.cancel(false);
        if (job.future != null) job.future.cancel(true);
        closeConnection(job);
    }
    private static void closeConnection(Job job) { HttpURLConnection value = job.connection; if (value != null) value.disconnect(); }
    static boolean validMediaId(String id) { return id != null && id.matches("[1-9][0-9]{0,11}"); }
    static long parseTime(String seconds) {
        try {
            if (seconds == null || seconds.length() > 24) return -1;
            BigDecimal value = new BigDecimal(seconds);
            if (value.signum() < 0 || value.compareTo(BigDecimal.valueOf(MAX_TIME_MS / 1000L)) > 0) return -1;
            return value.multiply(BigDecimal.valueOf(1000L)).setScale(0, RoundingMode.HALF_UP).longValueExact();
        } catch (Exception error) { return -1; }
    }
    private static String formatTime(long ms) {
        // Three timestamp components also support unusually long audio without minute overflow.
        if (ms >= 3600000L) return String.format(Locale.US, "[%02d:%02d:%02d.%03d]", ms / 3600000L, ms / 60000L % 60L, ms / 1000L % 60L, ms % 1000L);
        return String.format(Locale.US, "[%02d:%02d.%03d]", ms / 60000L, ms / 1000L % 60L, ms % 1000L);
    }
    private static String first(JSONObject object, String... keys) {
        for (String key : keys) { String value = object.optString(key, ""); if (!value.isEmpty() && !"null".equals(value)) return value; }
        return "";
    }
    private static long now() { return java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime()); }
    private static String clean(String value) { return value == null ? "" : value.trim(); }
    private static ThreadFactory threads(final String name) {
        return new ThreadFactory() {
            @Override public Thread newThread(Runnable task) { Thread thread = new Thread(task, name); thread.setDaemon(true); return thread; }
        };
    }
    private static final class Line { final long time; final String text; Line(long time, String text) { this.time = time; this.text = text; } }
    private static final class CacheEntry { final Result result; final long expiresAt; CacheEntry(Result value, long expires) { result = value; expiresAt = expires; } }
    private static final class Job {
        final long generation; final String id, title, artist; final Callback callback;
        final AtomicBoolean completed = new AtomicBoolean();
        volatile boolean cancelled, timedOut;
        volatile HttpURLConnection connection;
        volatile Future<?> future;
        volatile ScheduledFuture<?> deadline;
        Job(long generation, String id, String title, String artist, Callback callback) {
            this.generation = generation; this.id = id; this.title = title; this.artist = artist; this.callback = callback;
        }
    }
}
