package cn.eado1027.track;

import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Build;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.util.Locale;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** Bounded, in-memory artwork loading for a URI explicitly supplied by the chosen player. */
public final class CoverArtLoader {
    public interface Callback { void onArtwork(Bitmap artwork); }
    private static final int MAX_BYTES = 2 * 1024 * 1024;
    private static final long TIMEOUT_MILLIS = 10000L;
    private final Context app;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ThreadPoolExecutor worker = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
            new LinkedBlockingQueue<Runnable>(1), new ThreadFactory() {
        @Override public Thread newThread(Runnable work) {
            Thread thread = new Thread(work, "1027EADO-cover");
            thread.setDaemon(true); return thread;
        }
    });
    private volatile Request active;
    private volatile boolean released;

    public CoverArtLoader(Context context) {
        Context application = context.getApplicationContext();
        app = application == null ? context : application;
    }

    /** Caller owns package/track/generation matching. No URI is logged or persisted. */
    public void load(String metadataUri, final Callback callback) {
        cancel();
        String accepted = supportedUri(metadataUri);
        if (released || accepted.isEmpty()) {
            if (!released && callback != null) callback.onArtwork(null);
            return;
        }
        final Request request = new Request(accepted, callback);
        active = request;
        request.timeout = new Runnable() { @Override public void run() {
            if (active != request || released) return;
            Callback done = request.callback;
            cancel();
            if (done != null) done.onArtwork(null);
        }};
        main.postDelayed(request.timeout, TIMEOUT_MILLIS);
        worker.purge();
        try {
            request.future = worker.submit(new Runnable() { @Override public void run() {
                Bitmap artwork = null;
                try { artwork = decode(read(request)); }
                catch (IOException | RuntimeException | OutOfMemoryError ignored) { }
                finally { request.close(); }
                final Bitmap result = artwork;
                main.post(new Runnable() { @Override public void run() {
                    if (active != request || request.cancelled || released) {
                        if (result != null && !result.isRecycled()) result.recycle();
                        return;
                    }
                    active = null;
                    main.removeCallbacks(request.timeout);
                    Callback done = request.callback;
                    request.callback = null;
                    if (done != null) done.onArtwork(result);
                }});
            }});
        } catch (RejectedExecutionException busy) {
            cancel();
            if (callback != null) callback.onArtwork(null);
        }
    }

    public void cancel() {
        Request request = active;
        active = null;
        if (request == null) return;
        request.cancelled = true;
        request.callback = null;
        main.removeCallbacks(request.timeout);
        request.signal.cancel();
        Future<?> future = request.future;
        if (future != null) future.cancel(true);
        request.close();
        worker.purge();
    }

    public void release() { released = true; cancel(); worker.shutdownNow(); }

    static String supportedUri(String value) {
        if (value == null) return "";
        String text = value.trim();
        if (text.isEmpty() || text.length() > 4096) return "";
        try {
            URI parsed = new URI(text);
            String scheme = parsed.getScheme();
            if (scheme == null || parsed.getRawUserInfo() != null) return "";
            scheme = scheme.toLowerCase(Locale.US);
            if ("https".equals(scheme)) return parsed.getHost() == null ? "" : text;
            if ("content".equals(scheme) || "android.resource".equals(scheme))
                return parsed.getRawAuthority() == null || parsed.getRawAuthority().isEmpty() ? "" : text;
        } catch (Exception ignored) { }
        return "";
    }

    /** Return 0 for invalid/decompression-bomb dimensions before allocating pixels. */
    static int sampleSize(int width, int height) {
        if (width <= 0 || height <= 0 || width > 8192 || height > 8192
                || (long) width * height > 16L * 1024 * 1024) return 0;
        int sample = 1;
        while (Math.max(width, height) / sample > 768) sample *= 2;
        return sample;
    }

    private byte[] read(Request request) throws IOException {
        Uri uri = Uri.parse(request.uri);
        if ("https".equalsIgnoreCase(uri.getScheme())) openNetwork(request);
        else {
            request.check();
            AssetFileDescriptor descriptor = Build.VERSION.SDK_INT >= 19
                    ? Api19.open(app, uri, request.signal)
                    : app.getContentResolver().openAssetFileDescriptor(uri, "r");
            if (descriptor == null) throw new IOException("Artwork unavailable");
            request.descriptor = descriptor;
            request.check();
            if (descriptor.getLength() > MAX_BYTES) throw new IOException("Artwork is too large");
            request.stream = descriptor.createInputStream();
        }
        request.check();
        if (request.stream == null) throw new IOException("Artwork unavailable");
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(16384);
        byte[] block = new byte[8192];
        while (true) {
            request.check();
            int count = request.stream.read(block);
            if (count == -1) break;
            if (count == 0) continue;
            if (bytes.size() > MAX_BYTES - count) throw new IOException("Artwork is too large");
            bytes.write(block, 0, count);
        }
        return bytes.toByteArray();
    }

    private void openNetwork(Request request) throws IOException {
        URL url = new URL(request.uri);
        for (int redirect = 0; redirect <= 3; redirect++) {
            request.check();
            if (!"https".equalsIgnoreCase(url.getProtocol())) throw new IOException("Unsupported artwork source");
            HttpURLConnection connection = (HttpURLConnection) url.openConnection();
            request.connection = connection;
            connection.setConnectTimeout(5000);
            connection.setReadTimeout(5000);
            connection.setInstanceFollowRedirects(false);
            connection.setRequestProperty("Accept", "image/*");
            connection.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android) 1027EADO");
            int status = connection.getResponseCode();
            if (status >= 300 && status <= 399) {
                String location = connection.getHeaderField("Location");
                connection.disconnect(); request.connection = null;
                if (redirect == 3 || location == null) throw new IOException("Artwork redirect unavailable");
                URL next = new URL(url, location);
                if (supportedUri(next.toString()).isEmpty()) throw new IOException("Unsupported artwork redirect");
                url = next; continue;
            }
            if (status != 200 || connection.getContentLength() > MAX_BYTES)
                throw new IOException("Artwork unavailable");
            request.stream = connection.getInputStream();
            return;
        }
        throw new IOException("Artwork unavailable");
    }

    private static Bitmap decode(byte[] bytes) {
        if (bytes.length == 0) return null;
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(bytes, 0, bytes.length, bounds);
        int sample = sampleSize(bounds.outWidth, bounds.outHeight);
        if (sample == 0) return null;
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inSampleSize = sample;
        options.inPreferredConfig = Bitmap.Config.ARGB_8888;
        Bitmap bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
        if (bitmap == null) return null;
        int largest = Math.max(bitmap.getWidth(), bitmap.getHeight());
        if (largest <= 384) return bitmap;
        float scale = 384f / largest;
        Bitmap scaled;
        try {
            scaled = Bitmap.createScaledBitmap(bitmap, Math.max(1, Math.round(bitmap.getWidth() * scale)),
                    Math.max(1, Math.round(bitmap.getHeight() * scale)), true);
        } finally { bitmap.recycle(); }
        return scaled;
    }

    private static void close(Closeable value) {
        if (value != null) try { value.close(); } catch (IOException | RuntimeException ignored) { }
    }

    private static final class Request {
        final String uri;
        final long deadline = SystemClock.elapsedRealtime() + TIMEOUT_MILLIS;
        final CancellationSignal signal = new CancellationSignal();
        volatile boolean cancelled;
        volatile InputStream stream;
        volatile HttpURLConnection connection;
        volatile AssetFileDescriptor descriptor;
        volatile Callback callback;
        Future<?> future;
        Runnable timeout;
        Request(String uri, Callback callback) { this.uri = uri; this.callback = callback; }
        void check() throws IOException {
            if (cancelled || Thread.currentThread().isInterrupted() || signal.isCanceled()
                    || SystemClock.elapsedRealtime() >= deadline) throw new IOException("Artwork request ended");
        }
        void close() {
            InputStream oldStream = stream; stream = null; CoverArtLoader.close(oldStream);
            AssetFileDescriptor oldDescriptor = descriptor; descriptor = null; CoverArtLoader.close(oldDescriptor);
            HttpURLConnection oldConnection = connection; connection = null;
            if (oldConnection != null) oldConnection.disconnect();
        }
    }
    private static final class Api19 {
        static AssetFileDescriptor open(Context context, Uri uri, CancellationSignal signal) throws IOException {
            return context.getContentResolver().openAssetFileDescriptor(uri, "r", signal);
        }
    }
}
