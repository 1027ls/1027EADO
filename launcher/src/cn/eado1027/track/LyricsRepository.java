package cn.eado1027.track;

import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.security.MessageDigest;
import java.util.HashSet;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/** Reads only a person-selected content URI or its immediate directory children.
 * Persistable URI permission must be taken by the host after its SAF selection.
 */
public final class LyricsRepository {
    public interface Callback { void onLyrics(Result result); }
    public static final class Result {
        public final String lyrics, source, error;
        Result(String text, String source, String error) { lyrics = text; this.source = source; this.error = error; }
    }
    private final Context context;
    private final SharedPreferences prefs;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final AtomicLong serial = new AtomicLong();
    private final ThreadPoolExecutor worker = new ThreadPoolExecutor(0, 1, 10, TimeUnit.SECONDS,
            new LinkedBlockingQueue<Runnable>(1), new ThreadFactory() {
                @Override public Thread newThread(Runnable work) { Thread t = new Thread(work, "eado-local-lyrics"); t.setDaemon(true); return t; }
            }, new ThreadPoolExecutor.DiscardOldestPolicy());
    private Future<?> pending;
    public LyricsRepository(Context context) {
        this.context = context.getApplicationContext();
        prefs = this.context.getSharedPreferences("local-lyrics-v1", Context.MODE_PRIVATE);
    }
    public static String trackKey(String pkg, String title, String artist, String album) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest((pkg + "\n" + title + "\n" + artist + "\n" + album)
                    .getBytes(Charset.forName("UTF-8")));
            StringBuilder key = new StringBuilder();
            for (byte b : digest) key.append(String.format(java.util.Locale.ROOT, "%02x", b & 255));
            return key.toString();
        } catch (Exception impossible) { throw new IllegalStateException(impossible); }
    }
    public void setFile(Uri uri, String trackKey) {
        requireContent(uri);
        cancel(); prefs.edit().putString("file", uri.toString()).putString("file-track", trackKey)
                .remove("tree").apply();
    }
    public void setDirectory(Uri uri) {
        requireContent(uri);
        if (Build.VERSION.SDK_INT < 21) throw new IllegalArgumentException("歌词目录选择需要 Android 5.0+");
        cancel(); prefs.edit().putString("tree", uri.toString()).remove("file").remove("file-track").apply();
    }
    public void clear() { cancel(); prefs.edit().clear().apply(); }
    public void cancel() {
        serial.incrementAndGet();
        if (pending != null) pending.cancel(true);
        pending = null;
    }
    public void request(final String trackKey, final String title, final String artist, final Callback callback) {
        cancel();
        final long request = serial.get();
        final String file = prefs.getString("file", ""), bound = prefs.getString("file-track", ""), tree = prefs.getString("tree", "");
        pending = worker.submit(new Runnable() {
            @Override public void run() {
                Result result;
                try {
                    if (!file.isEmpty() && trackKey.equals(bound)) result = read(Uri.parse(file), "本地 LRC 文件");
                    else if (!tree.isEmpty() && Build.VERSION.SDK_INT >= 21) {
                        Uri match = Api21.find(context, Uri.parse(tree), title, artist);
                        result = match == null ? new Result("", "", "所选目录没有匹配当前歌曲的 LRC") : read(match, "所选 LRC 目录");
                    } else result = new Result("", "", file.isEmpty() ? "播放器未提供歌词，可导入本地 LRC" : "本地 LRC 属于另一首歌");
                } catch (SecurityException denied) { result = new Result("", "", "歌词文件授权已失效，请重新选择"); }
                catch (Exception failure) { result = new Result("", "", failure.getMessage() == null ? "无法读取本地歌词" : failure.getMessage()); }
                final Result ready = result;
                main.post(new Runnable() { @Override public void run() { if (serial.get() == request) callback.onLyrics(ready); } });
            }
        });
    }
    private Result read(Uri uri, String source) throws IOException {
        requireContent(uri);
        try (Cursor metadata = context.getContentResolver().query(uri,
                new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (metadata != null && metadata.moveToFirst()) {
                String name = metadata.getString(0);
                if (name != null && !name.toLowerCase(java.util.Locale.ROOT).endsWith(".lrc"))
                    throw new IOException("请选择 .lrc 歌词文件");
            }
        }
        try (InputStream in = context.getContentResolver().openInputStream(uri)) {
            if (in == null) throw new IOException("无法打开歌词文件");
            ByteArrayOutputStream data = new ByteArrayOutputStream();
            byte[] chunk = new byte[4096];
            for (int size; (size = in.read(chunk)) != -1;) {
                if (Thread.currentThread().isInterrupted()) throw new IOException("歌词读取已取消");
                if (data.size() + size > LrcParser.MAX_CHARACTERS) throw new IOException("歌词文件超过 1 MB");
                data.write(chunk, 0, size);
            }
            String text = LrcParser.decode(data.toByteArray());
            LrcParser.Result parsed = LrcParser.parse(text);
            if (!parsed.error.isEmpty()) throw new IOException(parsed.error);
            if (parsed.plainText.trim().isEmpty()) return new Result("", source, "所选文件没有歌词文本");
            return new Result(text, source, "");
        }
    }
    private static void requireContent(Uri uri) {
        if (uri == null || !"content".equals(uri.getScheme())) throw new IllegalArgumentException("请通过系统文件选择器选择歌词");
    }
    private static final class Api21 {
        static Uri find(Context context, Uri tree, String title, String artist) throws IOException {
            requireContent(tree);
            String parent = DocumentsContract.getTreeDocumentId(tree);
            Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parent);
            String[] projection = {DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME};
            Uri best = null; int bestScore = 0, count = 0; boolean ambiguous = false;
            HashSet<String> seen = new HashSet<String>();
            try (Cursor rows = context.getContentResolver().query(children, projection, null, null, null)) {
                if (rows == null) throw new IOException("无法打开所选歌词目录");
                while (rows.moveToNext()) {
                    if (++count > 500) throw new IOException("所选目录超过 500 项，请直接选择歌词文件");
                    String id = rows.getString(0), name = rows.getString(1);
                    if (!seen.add(id)) continue;
                    int score = LrcFileMatcher.score(name, title, artist);
                    if (score > bestScore) { bestScore = score; best = DocumentsContract.buildDocumentUriUsingTree(tree, id); ambiguous = false; }
                    else if (score > 0 && score == bestScore) ambiguous = true;
                }
            }
            if (ambiguous) throw new IOException("目录内有多个同名歌词，请直接选择文件");
            return best;
        }
    }
}
