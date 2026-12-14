package cn.eado1027.phone;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.http.HttpResponseCache;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.LruCache;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** HTTPS street tiles for an open, explicitly enabled map viewport. */
final class StreetTiles {
    private static final int MAX_IMAGE_BYTES = 512 * 1024;
    private static final int CACHE_BYTES = 24 * 1024 * 1024;
    private static final LruCache<String, Bitmap> decoded = new LruCache<String, Bitmap>(8 * 1024 * 1024) {
        @Override protected int sizeOf(String key, Bitmap tile) { return tile.getAllocationByteCount(); }
    };
    private static final ThreadPoolExecutor worker = new ThreadPoolExecutor(2, 2, 20, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(18));
    private static final Object CACHE_LOCK = new Object();
    private static long limitUntil;
    static { worker.allowCoreThreadTimeOut(true); }

    private final Context context;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Set<String> pending = new HashSet<>();
    private final HashMap<String, Long> cooldown = new HashMap<>();
    private final Runnable redrawn;
    private volatile int generation;

    StreetTiles(Context context, Runnable redrawn) {
        this.context = context.getApplicationContext();
        this.redrawn = redrawn;
    }

    void discardRequests() {
        generation++;
        pending.clear();
    }

    Bitmap tile(int zoom, int x, int y, boolean request) {
        String path = zoom + "/" + x + "/" + y + ".png";
        Bitmap cached = decoded.get(path);
        if (cached != null || !request || pending.contains(path) || pending.size() >= 18) return cached;
        Long blocked = cooldown.get(path);
        if (blocked != null && blocked > SystemClock.elapsedRealtime()) return null;
        pending.add(path);
        int owner = generation;
        try {
            worker.execute(() -> {
                if (generation != owner) return;
                Bitmap image = download(path);
                main.post(() -> {
                    if (generation != owner) return;
                    pending.remove(path);
                    if (image == null) {
                        if (cooldown.size() >= 128) cooldown.clear();
                        cooldown.put(path, SystemClock.elapsedRealtime() + 30_000L);
                    } else {
                        decoded.put(path, image);
                    }
                    redrawn.run();
                });
            });
        } catch (RejectedExecutionException ignored) {
            pending.remove(path);
        }
        return null;
    }

    private Bitmap download(String path) {
        HttpURLConnection connection = null;
        try {
            synchronized (CACHE_LOCK) {
                if (limitUntil > SystemClock.elapsedRealtime()) return null;
                if (HttpResponseCache.getInstalled() == null) {
                    HttpResponseCache.install(new File(context.getCacheDir(), "street-tile-http"), CACHE_BYTES);
                }
            }
            connection = (HttpURLConnection) new URL("https://tile.openstreetmap.org/" + path).openConnection();
            connection.setRequestProperty("User-Agent", "1027EADO/1.1 (cn.eado1027.phone; Android)");
            connection.setConnectTimeout(4000);
            connection.setReadTimeout(4500);
            connection.setInstanceFollowRedirects(false);
            connection.setUseCaches(true);
            int status = connection.getResponseCode();
            if (status == 429 || status == 403) {
                synchronized (CACHE_LOCK) { limitUntil = SystemClock.elapsedRealtime() + 5 * 60_000L; }
                return null;
            }
            if (status != HttpURLConnection.HTTP_OK || connection.getContentLength() > MAX_IMAGE_BYTES) return null;
            byte[] data;
            try (InputStream input = connection.getInputStream();
                 ByteArrayOutputStream output = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[8192];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    if (output.size() + count > MAX_IMAGE_BYTES) return null;
                    output.write(buffer, 0, count);
                }
                data = output.toByteArray();
            }
            BitmapFactory.Options properties = new BitmapFactory.Options();
            properties.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(data, 0, data.length, properties);
            if (properties.outWidth != 256 || properties.outHeight != 256 || !"image/png".equals(properties.outMimeType))
                return null;
            return BitmapFactory.decodeByteArray(data, 0, data.length);
        } catch (IOException | RuntimeException unavailable) {
            return null;
        } finally {
            if (connection != null) connection.disconnect();
        }
    }
}
