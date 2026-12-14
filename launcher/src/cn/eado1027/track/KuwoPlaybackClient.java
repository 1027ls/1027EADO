package cn.eado1027.track;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;
import android.os.SystemClock;
import org.json.JSONObject;

/** Foreground-only, read-only Kuwo getters. No audio focus, playback/seek command or URL access.
 * AutoSdk music and the chapter process have independent identities and clocks. A chapter's
 * standard MediaSession duration can come from the unrelated music controller, so only the
 * chapter service's exact current chapter RID is allowed to replace it.
 */
public final class KuwoPlaybackClient {
    public static final String PACKAGE = "cn.etouch.ecalendar.chancar";
    private static final String AUTO_DESCRIPTOR = "cn.kuwo.autosdk.IAutoSdkAidlInterface";
    private static final String CHAPTER_DESCRIPTOR = "cn.kuwo.service.remote.AIDLPlayContentInterface";
    private static final long POLL_MS = 1000L, MAX_SAMPLE_AGE_MS = 2000L;
    public interface Listener { void onSnapshot(Snapshot value); }

    public static final class Snapshot {
        public final String packageName, mediaId, title, artist, album, status, identityMode;
        public final long positionMs, durationMs, observedAtElapsedMs, sdkRid;
        public final boolean available, identityVerified, playingKnown, playing, speedKnown;
        public final float playbackSpeed;
        /** 4=chapter; 1=verified positive-RID music; -1=not established. */
        public final int contentType;
        public final int audioSessionId;
        private Snapshot(Target target, long position, long duration, long at, long rid,
                         int type, boolean available, boolean verified, String mode, String status) {
            this(target, position, duration, at, rid, type, available, verified, mode, status, 0f, false, false, false);
        }
        private Snapshot(Target target, long position, long duration, long at, long rid,
                         int type, boolean available, boolean verified, String mode, String status,
                         float speed, boolean speedKnown, boolean playingKnown, boolean playing) {
            this(target, position, duration, at, rid, type, available, verified, mode, status,
                    speed, speedKnown, playingKnown, playing, -1);
        }
        private Snapshot(Target target, long position, long duration, long at, long rid,
                         int type, boolean available, boolean verified, String mode, String status,
                         float speed, boolean speedKnown, boolean playingKnown, boolean playing, int audioSessionId) {
            this.audioSessionId = audioSessionId > 0 ? audioSessionId : -1;
            packageName = target.packageName; mediaId = target.mediaId; title = target.title;
            artist = target.artist; album = target.album; positionMs = position; durationMs = duration;
            observedAtElapsedMs = at; sdkRid = rid; contentType = type;
            this.available = available; identityVerified = verified; identityMode = mode; this.status = status;
            playbackSpeed = speedKnown ? speed : 0f; this.speedKnown = speedKnown;
            this.playingKnown = playingKnown; this.playing = playingKnown && playing;
        }
    }

    private final Context context;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Endpoint auto = new Endpoint("cn.kuwo.autosdk.AutoSdkService", AUTO_DESCRIPTOR);
    private final Endpoint chapter = new Endpoint("cn.kuwo.changtingkit.service.RemoteService", CHAPTER_DESCRIPTOR);
    private final Endpoint musicRemote = new Endpoint("cn.kuwo.service.remote.RemoteService", CHAPTER_DESCRIPTOR);
    private Listener listener;
    private HandlerThread workerThread;
    private Handler work;
    private ExternalMusicController.State state;
    private volatile Snapshot snapshot;
    private long generation, sampleGeneration, workId;
    private boolean started, released, busy;
    private String knownChapterKey = "";

    public KuwoPlaybackClient(Context context, Listener listener) {
        Context app = context.getApplicationContext(); this.context = app == null ? context : app;
        this.listener = listener; snapshot = unavailable(new Target(null), "等待酷我媒体", -1);
    }
    public Snapshot getSnapshot() { return snapshot; }
    public void start() { onMain(new Runnable() { @Override public void run() {
        if (released || started) return; started = true; generation++; reconcile();
    } }); }
    public void stop() { onMain(new Runnable() { @Override public void run() {
        if (released) return; started = false; invalidateSample(); generation++;
        auto.disconnect(); chapter.disconnect(); musicRemote.disconnect(); emit(unavailable(new Target(state), "读取已暂停", knownType()));
    } }); }
    public void refresh() { onMain(new Runnable() { @Override public void run() {
        if (released) return; invalidateSample(); reconcile();
    } }); }
    public void setState(final ExternalMusicController.State value) { onMain(new Runnable() { @Override public void run() {
        if (released) return;
        Target previous = new Target(state), next = new Target(value); state = value;
        if (!previous.key.equals(next.key)) {
            invalidateSample(); knownChapterKey = "";
            emit(unavailable(next, "等待匹配当前媒体", -1));
            if (!previous.packageName.equals(next.packageName)) { generation++; auto.disconnect(); chapter.disconnect(); musicRemote.disconnect(); }
            reconcile();
        }
    } }); }
    public void release() { onMain(new Runnable() { @Override public void run() {
        if (released) return; started = false; released = true; generation++; invalidateSample();
        auto.disconnect(); chapter.disconnect(); musicRemote.disconnect();
        if (workerThread != null) workerThread.quit(); workerThread = null; work = null;
        listener = null; state = null;
    } }); }

    private void invalidateSample() {
        sampleGeneration++; workId++; busy = false;
        main.removeCallbacks(poll); main.removeCallbacks(sampleTimeout);
        if (work != null) work.removeCallbacksAndMessages(null);
    }
    private void reconcile() {
        if (released || !started) return;
        if (!new Target(state).eligible()) {
            auto.disconnect(); chapter.disconnect(); musicRemote.disconnect();
            emit(unavailable(new Target(state), "当前媒体不适用酷我只读接口", -1)); return;
        }
        if (work == null) {
            workerThread = new HandlerThread("eado-kuwo-playback"); workerThread.start();
            work = new Handler(workerThread.getLooper());
        }
        auto.connect(); chapter.connect(); musicRemote.connect(); schedule(0);
    }
    private void schedule(long delay) {
        main.removeCallbacks(poll);
        if (started && !released && new Target(state).eligible()) main.postDelayed(poll, delay);
    }
    private final Runnable poll = new Runnable() { @Override public void run() {
        if (!started || released) return;
        final Target expected = new Target(state);
        if (!expected.eligible()) return;
        if (busy || (auto.binder == null && chapter.binder == null)) { schedule(POLL_MS); return; }
        final IBinder autoBinder = auto.binder, chapterBinder = chapter.binder, musicBinder = musicRemote.binder;
        final long life = generation, sample = sampleGeneration, job = ++workId, began = SystemClock.elapsedRealtime();
        busy = true; main.removeCallbacks(sampleTimeout); main.postDelayed(sampleTimeout, MAX_SAMPLE_AGE_MS);
        work.post(new Runnable() { @Override public void run() {
            Snapshot result = null; String failure = "当前媒体身份尚未匹配";
            if (chapterBinder != null) try { result = readChapter(chapterBinder, expected); }
            catch (Exception unavailable) { failure = "章节接口：" + unavailable.getClass().getSimpleName(); }
            if (result == null && autoBinder != null) try { result = readMusic(autoBinder, musicBinder, expected); }
            catch (Exception unavailable) { failure = "媒体接口：" + unavailable.getClass().getSimpleName(); }
            final Snapshot measured = result;
            final String message = failure;
            main.post(new Runnable() { @Override public void run() {
                if (!started || released || generation != life || sampleGeneration != sample || workId != job
                        || !expected.key.equals(new Target(state).key)) return;
                busy = false; main.removeCallbacks(sampleTimeout);
                long now = SystemClock.elapsedRealtime();
                if (now < began || now - began > MAX_SAMPLE_AGE_MS) {
                    emit(unavailable(expected, "只读接口响应已过期", knownType()));
                } else if (measured != null) {
                    if (measured.contentType == 4) knownChapterKey = expected.key;
                    emit(measured);
                } else emit(unavailable(expected, message, knownType()));
                schedule(POLL_MS);
            } });
        } });
    } };
    private final Runnable sampleTimeout = new Runnable() { @Override public void run() {
        if (started && !released && busy) {
            // A synchronous remote Binder cannot be interrupted safely. Keep this single worker
            // busy until it returns; do not create replacement threads or queue repeated calls.
            emit(unavailable(new Target(state), "只读接口响应超时", knownType()));
        }
    } };

    private final class Endpoint {
        final String className, descriptor;
        boolean bound; IBinder binder; ServiceConnection connection;
        Endpoint(String cls, String descriptor) { className = cls; this.descriptor = descriptor; }
        void connect() {
            if (bound || !started || released) return;
            final long life = generation;
            final ServiceConnection attempt = new ServiceConnection() {
                private boolean current() { return connection == this && bound && started && !released && generation == life; }
                @Override public void onServiceConnected(ComponentName name, IBinder value) {
                    if (!current() || !PACKAGE.equals(name.getPackageName()) || !className.equals(name.getClassName())) return;
                    binder = value; schedule(0);
                }
                @Override public void onServiceDisconnected(ComponentName name) {
                    if (!current()) return;
                    binder = null; invalidateSample();
                    emit(unavailable(new Target(state), "只读媒体连接已断开", knownType())); schedule(POLL_MS);
                }
                public void onBindingDied(ComponentName name) {
                    if (!current()) return;
                    disconnect(); invalidateSample(); emit(unavailable(new Target(state), "只读媒体连接已结束", knownType()));
                }
                public void onNullBinding(ComponentName name) {
                    if (!current()) return;
                    disconnect(); emit(unavailable(new Target(state), "只读媒体接口未提供连接", knownType()));
                }
            };
            connection = attempt;
            try { bound = context.bindService(new Intent().setComponent(new ComponentName(PACKAGE, className)),
                    attempt, Context.BIND_AUTO_CREATE); }
            catch (RuntimeException unavailable) { bound = false; }
            if (!bound && connection == attempt) connection = null;
        }
        void disconnect() {
            binder = null;
            ServiceConnection old = connection; connection = null;
            if (bound) { bound = false; try { context.unbindService(old); } catch (RuntimeException ignored) { } }
        }
    }

    private static Snapshot readChapter(IBinder binder, Target expected) throws Exception {
        requireDescriptor(binder, CHAPTER_DESCRIPTOR);
        Identity before = chapterIdentity(binder);
        if (before == null || before.type != 4 || !before.matches(expected)) return null;
        int duration, position;
        try {
            duration = number(binder, CHAPTER_DESCRIPTOR, 12, true);
            position = number(binder, CHAPTER_DESCRIPTOR, 13, true);
        } catch (Exception unavailable) {
            return new Snapshot(expected, -1, -1, SystemClock.elapsedRealtime(), before.rid,
                    4, false, true, "CHAPTER_RID", "章节身份已匹配，播放时钟未能读取");
        }
        // These are read-only primitive getters too. PlayProxy status is NOT MediaSession status:
        // INIT=0, PLAYING=1, BUFFERING=2, PAUSE=3, STOP=4 (local enum verified in this APK).
        int remoteStatus = -1; float speed = 0f;
        try { remoteStatus = number(binder, CHAPTER_DESCRIPTOR, 11, true); } catch (Exception unavailable) { }
        try { speed = chapterSpeed(binder); } catch (Exception unavailable) { }
        int audioSession = -1;
        try { audioSession = contentNumber(binder, 30, 4); } catch (Exception unavailable) { }
        Identity after = chapterIdentity(binder);
        if (after == null || !before.same(after) || !after.matches(expected)) return null;
        Snapshot clock = measured(expected, position, duration, before.rid, 4, "CHAPTER_RID");
        boolean knownSpeed = !Float.isNaN(speed) && !Float.isInfinite(speed) && speed >= .25f && speed <= 8f;
        boolean knownPlaying = remoteStatus >= 0 && remoteStatus <= 4;
        return new Snapshot(expected, clock.positionMs, clock.durationMs, clock.observedAtElapsedMs,
                before.rid, 4, clock.available, true, "CHAPTER_RID", clock.status,
                speed, knownSpeed, knownPlaying, remoteStatus == 1, audioSession);
    }
    private static Snapshot readMusic(IBinder binder, IBinder musicBinder, Target expected) throws Exception {
        requireDescriptor(binder, AUTO_DESCRIPTOR);
        Identity before = musicIdentity(binder);
        // A chapter's AutoSdk Music only contains text and RID=0. Never treat it as music identity.
        if (before == null || before.rid <= 0 || !before.matches(expected)) return null;
        int position = number(binder, AUTO_DESCRIPTOR, 4, false);
        int duration = number(binder, AUTO_DESCRIPTOR, 5, false);
        int audioSession = -1;
        // The music process has its own manager. Its session is accepted only while both
        // independent interfaces still identify this exact selected RID/name/type.
        if (musicBinder != null) try {
            requireDescriptor(musicBinder, CHAPTER_DESCRIPTOR);
            Identity remoteBefore = contentIdentity(musicBinder, 1);
            if (remoteBefore != null && remoteBefore.type == 1 && remoteBefore.matches(expected)) {
                int session = contentNumber(musicBinder, 30, 1);
                Identity remoteAfter = contentIdentity(musicBinder, 1);
                if (remoteAfter != null && remoteBefore.same(remoteAfter) && remoteAfter.matches(expected))
                    audioSession = session;
            }
        } catch (Exception unavailable) { }
        Identity after = musicIdentity(binder);
        if (after == null || !before.same(after) || !after.matches(expected)) return null;
        Snapshot clock = measured(expected, position, duration, before.rid, 1, "MUSIC_RID");
        return new Snapshot(expected, clock.positionMs, clock.durationMs, clock.observedAtElapsedMs,
                before.rid, 1, clock.available, true, "MUSIC_RID", clock.status,
                0f, false, false, false, audioSession);
    }
    private static Snapshot measured(Target target, int position, int duration, long rid, int type, String mode) {
        boolean valid = duration > 0 && position >= 0 && (long) position <= (long) duration + 2000L;
        return new Snapshot(target, valid ? Math.min(position, duration) : -1, valid ? duration : -1,
                SystemClock.elapsedRealtime(), rid, type, valid, true, mode, valid ? "已读取真实播放时钟" : "播放时钟尚未就绪");
    }
    private static void requireDescriptor(IBinder binder, String descriptor) throws Exception {
        if (binder == null || !binder.isBinderAlive() || !descriptor.equals(binder.getInterfaceDescriptor()))
            throw new SecurityException("Unexpected media interface");
    }
    private static int number(IBinder binder, String descriptor, int transaction, boolean chapter) throws Exception {
        Parcel data = Parcel.obtain(), reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(descriptor); if (chapter) data.writeInt(4);
            if (!binder.transact(transaction, data, reply, 0)) throw new IllegalStateException("Getter unavailable");
            reply.readException(); return reply.readInt();
        } finally { data.recycle(); reply.recycle(); }
    }
    private static float chapterSpeed(IBinder binder) throws Exception {
        Parcel data = Parcel.obtain(), reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(CHAPTER_DESCRIPTOR); data.writeInt(4);
            if (!binder.transact(34, data, reply, 0)) throw new IllegalStateException("Speed getter unavailable");
            reply.readException(); return reply.readFloat();
        } finally { data.recycle(); reply.recycle(); }
    }
    private static Identity musicIdentity(IBinder binder) throws Exception {
        Parcel data = Parcel.obtain(), reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(AUTO_DESCRIPTOR);
            if (!binder.transact(3, data, reply, 0)) return null;
            reply.readException(); if (reply.readInt() == 0) return null;
            reply.readLong(); long rid = reply.readLong(); String title = reply.readString(), artist = reply.readString();
            reply.readLong(); String album = reply.readString();
            return new Identity(rid, title, artist, album, 1);
        } finally { data.recycle(); reply.recycle(); }
    }
    private static int contentNumber(IBinder binder, int transaction, int type) throws Exception {
        Parcel data = Parcel.obtain(), reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(CHAPTER_DESCRIPTOR); data.writeInt(type);
            if (!binder.transact(transaction, data, reply, 0)) throw new IllegalStateException("Getter unavailable");
            reply.readException(); return reply.readInt();
        } finally { data.recycle(); reply.recycle(); }
    }
    private static Identity chapterIdentity(IBinder binder) throws Exception { return contentIdentity(binder, 4); }
    private static Identity contentIdentity(IBinder binder, int type) throws Exception {
        Parcel data = Parcel.obtain(), reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(CHAPTER_DESCRIPTOR); data.writeInt(type);
            if (!binder.transact(21, data, reply, 0)) return null;
            reply.readException(); if (reply.readInt() == 0) return null;
            String raw = reply.readString(); if (raw == null || raw.length() > 262144) return null;
            JSONObject outer = new JSONObject(raw); Object content = outer.opt("content");
            JSONObject value = content instanceof JSONObject ? (JSONObject) content : new JSONObject(String.valueOf(content));
            JSONObject extra = value.optJSONObject("extraInfos");
            if (extra == null && value.opt("extraInfos") instanceof String)
                extra = new JSONObject(value.optString("extraInfos"));
            return new Identity(value.optLong("id", 0), value.optString("name"),
                    extra == null ? "" : extra.optString(type == 4 ? "mArtist" : "artist"),
                    extra == null ? "" : extra.optString(type == 4 ? "book_title" : "album"), value.optInt("contentType", -1));
        } finally { data.recycle(); reply.recycle(); }
    }
    private static final class Identity {
        final long rid; final String title, artist, album; final int type;
        Identity(long rid, String title, String artist, String album, int type) {
            this.rid = rid; this.title = clean(title); this.artist = clean(artist); this.album = clean(album); this.type = type;
        }
        boolean matches(Target target) {
            return rid > 0 && target.rid == rid && !title.isEmpty() && title.equals(target.title)
                    // Chapter extras use BookBean.mArtist/mTitle; MediaSession uses the
                    // chapter's mArtist/mBookName. These are different models, not comparable
                    // artist/album identifiers. Exact chapter RID/name/type and SDK before/after
                    // stability still apply, together with the complete target-generation guard.
                    && (type == 4 || artist.isEmpty() || artist.equals(target.artist))
                    && (type == 4 || album.isEmpty() || album.equals(target.album));
        }
        boolean same(Identity other) { return rid == other.rid && type == other.type && title.equals(other.title)
                && artist.equals(other.artist) && album.equals(other.album); }
    }
    private static final class Target {
        final String packageName, mediaId, title, artist, album, key; final long rid;
        Target(ExternalMusicController.State state) {
            packageName = state == null ? "" : clean(state.packageName); mediaId = state == null ? "" : clean(state.mediaId);
            title = state == null ? "" : clean(state.title); artist = state == null ? "" : clean(state.artist);
            album = state == null ? "" : clean(state.album); long parsed = 0;
            if (mediaId.matches("[0-9]{1,18}")) try { parsed = Long.parseLong(mediaId); } catch (NumberFormatException ignored) { }
            rid = parsed; key = packageName + "\n" + mediaId + "\n" + title + "\n" + artist + "\n" + album;
        }
        boolean eligible() { return PACKAGE.equals(packageName) && rid > 0 && !title.isEmpty(); }
    }
    private int knownType() { return knownChapterKey.equals(new Target(state).key) ? 4 : -1; }
    private static Snapshot unavailable(Target target, String message, int knownType) {
        return new Snapshot(target, -1, -1, SystemClock.elapsedRealtime(), 0, knownType, false, false, "", message);
    }
    private void emit(Snapshot value) { snapshot = value; if (listener != null) listener.onSnapshot(value); }
    private static String clean(String value) { return value == null ? "" : value.trim(); }
    private void onMain(Runnable action) { if (Looper.myLooper() == main.getLooper()) action.run(); else main.post(action); }
}
