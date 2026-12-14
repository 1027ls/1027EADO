package cn.eado1027.track;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.Charset;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/** Independent official-page artwork lookup; never delays lyrics or uses account credentials. */
public final class KuwoArtworkClient {
    public interface Callback { void onResult(Result result); }
    public static final class Result {
        public final String mediaId, title, artist, artworkUri, message;
        public final boolean success;
        private Result(String id, String title, String artist, String uri, String message) {
            mediaId = id; this.title = title; this.artist = artist; artworkUri = uri; this.message = message;
            success = !uri.isEmpty();
        }
    }
    private static final long TIMEOUT_MS = 6000L;
    private final Object lock = new Object();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newFixedThreadPool(2, threads("eado-kuwo-cover"));
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(threads("eado-kuwo-cover-deadline"));
    private final LinkedHashMap<String, CacheEntry> cache = new LinkedHashMap<String, CacheEntry>(16, .75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, CacheEntry> entry) { return size() > 24; }
    };
    private Job active;
    private long generation;
    private boolean released;
    public KuwoArtworkClient(Context context) { }

    public void request(String playerPackage, String mediaId, String title, String artist, Callback callback) {
        if (callback == null) return;
        final Job job; final Job old; final CacheEntry cached;
        synchronized (lock) {
            if (released) return;
            old = active; job = new Job(++generation, clean(mediaId), clean(title), clean(artist), callback); active = job;
            CacheEntry entry = cache.get(job.key()); cached = entry != null && entry.expiresAt > now() ? entry : null;
        }
        cancelJob(old);
        if (!KuwoLyricsClient.isSupportedPackage(playerPackage) || !KuwoArtworkPageParser.validId(job.id)
                || job.title.isEmpty() || job.artist.isEmpty()) { deliver(job, failure(job), false); return; }
        if (cached != null) { deliver(job, cached.result, false); return; }
        synchronized (lock) {
            if (!current(job)) return;
            job.deadline = timer.schedule(new Runnable() { @Override public void run() {
                job.timedOut = true; deliver(job, failure(job), true); disconnect(job);
                Future<?> future = job.future; if (future != null) future.cancel(true);
            } }, TIMEOUT_MS, TimeUnit.MILLISECONDS);
            job.future = worker.submit(new Runnable() { @Override public void run() { fetch(job); } });
        }
    }
    public void cancel() {
        Job old; synchronized (lock) { old = active; active = null; generation++; } cancelJob(old);
    }
    public void invalidate(String mediaId) {
        String id = clean(mediaId);
        synchronized (lock) {
            Iterator<CacheEntry> entries = cache.values().iterator();
            while (entries.hasNext()) if (id.equals(entries.next().result.mediaId)) entries.remove();
        }
    }
    public void release() {
        synchronized (lock) { if (released) return; released = true; }
        cancel(); worker.shutdownNow(); timer.shutdownNow(); synchronized (lock) { cache.clear(); }
    }
    private void fetch(Job job) {
        HttpURLConnection connection = null; Result result = failure(job);
        try {
            if (job.cancelled || job.timedOut) return;
            connection = (HttpURLConnection) new URL("https://www.kuwo.cn/play_detail/" + job.id).openConnection();
            job.connection = connection;
            if (job.cancelled || job.timedOut) return;
            connection.setConnectTimeout((int) TIMEOUT_MS); connection.setReadTimeout((int) TIMEOUT_MS);
            connection.setInstanceFollowRedirects(false); connection.setUseCaches(false);
            connection.setRequestProperty("User-Agent", "Mozilla/5.0");
            connection.setRequestProperty("Accept", "text/html");
            if (connection.getResponseCode() != 200 || connection.getContentLength() > KuwoArtworkPageParser.MAX_PAGE_BYTES)
                throw new IOException("Unavailable page");
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            InputStream stream = connection.getInputStream();
            try {
                byte[] buffer = new byte[4096]; int count;
                while ((count = stream.read(buffer)) != -1) {
                    if (job.cancelled || job.timedOut || Thread.currentThread().isInterrupted()) throw new IOException("Cancelled");
                    if (bytes.size() + count > KuwoArtworkPageParser.MAX_PAGE_BYTES) throw new IOException("Page too large");
                    bytes.write(buffer, 0, count);
                }
            } finally { try { stream.close(); } catch (IOException ignored) { } }
            KuwoArtworkPageParser.Result parsed = KuwoArtworkPageParser.parse(new String(bytes.toByteArray(), Charset.forName("UTF-8")),
                    job.id, job.title, job.artist);
            result = new Result(job.id, job.title, job.artist, parsed.artworkUri, parsed.message);
        } catch (Exception unavailable) { }
        finally { if (connection != null) connection.disconnect(); if (job.connection == connection) job.connection = null; }
        if (!job.cancelled && !job.timedOut) deliver(job, result, true);
    }
    private void deliver(final Job job, final Result result, boolean remember) {
        synchronized (lock) {
            if (!current(job) || job.cancelled || !job.completed.compareAndSet(false, true)) return;
            if (job.deadline != null) job.deadline.cancel(false);
            if (remember) cache.put(job.key(), new CacheEntry(result, now() + (result.success ? 86400000L : 30000L)));
        }
        main.post(new Runnable() { @Override public void run() {
            synchronized (lock) { if (!current(job) || job.cancelled) return; }
            job.callback.onResult(result);
        } });
    }
    private boolean current(Job job) { return !released && active == job && generation == job.generation; }
    private static Result failure(Job job) { return new Result(job.id, job.title, job.artist, "", "酷我官网尚未提供可核验的封面"); }
    private static void cancelJob(Job job) {
        if (job == null) return;
        job.cancelled = true; if (job.deadline != null) job.deadline.cancel(false);
        if (job.future != null) job.future.cancel(true); disconnect(job);
    }
    private static void disconnect(Job job) { HttpURLConnection connection = job.connection; if (connection != null) connection.disconnect(); }
    private static String clean(String value) { return value == null ? "" : value.trim(); }
    private static long now() { return TimeUnit.NANOSECONDS.toMillis(System.nanoTime()); }
    private static ThreadFactory threads(final String name) { return new ThreadFactory() {
        @Override public Thread newThread(Runnable action) { Thread thread = new Thread(action, name); thread.setDaemon(true); return thread; }
    }; }
    private static final class CacheEntry {
        final Result result; final long expiresAt;
        CacheEntry(Result result, long expiresAt) { this.result = result; this.expiresAt = expiresAt; }
    }
    private static final class Job {
        final long generation; final String id, title, artist; final Callback callback;
        final AtomicBoolean completed = new AtomicBoolean();
        volatile boolean cancelled, timedOut;
        volatile HttpURLConnection connection; volatile Future<?> future; volatile ScheduledFuture<?> deadline;
        Job(long generation, String id, String title, String artist, Callback callback) {
            this.generation = generation; this.id = id; this.title = title; this.artist = artist; this.callback = callback;
        }
        String key() { return id + '\n' + title + '\n' + artist; }
    }
}
