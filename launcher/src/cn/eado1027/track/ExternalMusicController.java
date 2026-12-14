package cn.eado1027.track;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.KeyEvent;
import android.net.Uri;
import java.util.Locale;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;

/** External-player adapter. Public methods are called on the UI thread.
 * No audio focus, automatic playback or global media-key dispatch.
 * Kuwo lyrics use the exact public HTTPS/rid path recovered from qzm.
 */
public final class ExternalMusicController {
    public interface Callback { void onStateChanged(State state); }

    public static final class State {
        public final String packageName, appName, title, artist, album, message, mediaId;
        public final Bitmap artwork;
        public final boolean playing, playingKnown, canControl, permissionRequired;
        public final boolean canPrevious, canToggle, canNext;
        public final long positionMs, durationMs, positionUpdatedAtElapsedMs;
        /** Positive only for a fresh, exact-RID-verified read-only player getter. */
        public final int audioSessionId;
        public final long audioSessionUpdatedAtElapsedMs;
        public final float playbackSpeed;
        public final boolean positionKnown, canSeek;
        public final String lyrics, lyricsSource;
        public final int repeatMode, shuffleMode;
        public final boolean canSetRepeatMode, canSetShuffleMode;
        State(String pkg, String label, String title, String artist, String album, Bitmap art,
              boolean playing, boolean known, boolean previous, boolean toggle, boolean next,
              boolean permission, String message) {
            this(pkg, label, title, artist, album, art, playing, known, previous, toggle, next,
                    permission, message, -1, -1, 0, 0, false, false, "", "", -1, -1, false, false, "");
        }
        State(String pkg, String label, String title, String artist, String album, Bitmap art,
              boolean playing, boolean known, boolean previous, boolean toggle, boolean next,
              boolean permission, String message, long position, long duration, long updated,
              float speed, boolean positionKnown, boolean canSeek, String lyrics, String lyricsSource,
              int repeat, int shuffle, boolean canRepeat, boolean canShuffle, String mediaId) {
            this(pkg, label, title, artist, album, art, playing, known, previous, toggle, next,
                    permission, message, position, duration, updated, speed, positionKnown, canSeek,
                    lyrics, lyricsSource, repeat, shuffle, canRepeat, canShuffle, mediaId, -1, 0);
        }
        private State(String pkg, String label, String title, String artist, String album, Bitmap art,
              boolean playing, boolean known, boolean previous, boolean toggle, boolean next,
              boolean permission, String message, long position, long duration, long updated,
              float speed, boolean positionKnown, boolean canSeek, String lyrics, String lyricsSource,
              int repeat, int shuffle, boolean canRepeat, boolean canShuffle, String mediaId,
              int audioSessionId, long audioSessionUpdatedAtElapsedMs) {
            this.audioSessionId = audioSessionId > 0 ? audioSessionId : -1;
            this.audioSessionUpdatedAtElapsedMs = this.audioSessionId > 0 ? audioSessionUpdatedAtElapsedMs : 0;
            this.packageName = pkg; this.appName = label; this.title = clean(title);
            this.mediaId = clean(mediaId);
            this.artist = clean(artist); this.album = clean(album); this.artwork = art;
            this.playing = playing; this.playingKnown = known;
            this.canPrevious = previous; this.canToggle = toggle; this.canNext = next;
            this.canControl = previous || toggle || next; this.permissionRequired = permission;
            this.message = message;
            this.positionMs = position; this.durationMs = duration; this.positionUpdatedAtElapsedMs = updated;
            this.playbackSpeed = speed; this.positionKnown = positionKnown; this.canSeek = canSeek;
            this.lyrics = lyrics == null ? "" : lyrics; this.lyricsSource = lyricsSource == null ? "" : lyricsSource;
            this.repeatMode = repeat; this.shuffleMode = shuffle;
            this.canSetRepeatMode = canRepeat; this.canSetShuffleMode = canShuffle;
        }
        State withAudioSession(int sessionId, long observedAt) {
            return new State(packageName, appName, title, artist, album, artwork, playing, playingKnown,
                    canPrevious, canToggle, canNext, permissionRequired, message, positionMs, durationMs,
                    positionUpdatedAtElapsedMs, playbackSpeed, positionKnown, canSeek, lyrics, lyricsSource,
                    repeatMode, shuffleMode, canSetRepeatMode, canSetShuffleMode, mediaId, sessionId, observedAt);
        }
        State withLyrics(String text, String source) {
            return new State(packageName, appName, title, artist, album, artwork, playing, playingKnown,
                    canPrevious, canToggle, canNext, permissionRequired, message, positionMs, durationMs,
                    positionUpdatedAtElapsedMs, playbackSpeed, positionKnown, canSeek, text, source,
                    repeatMode, shuffleMode, canSetRepeatMode, canSetShuffleMode, mediaId, audioSessionId, audioSessionUpdatedAtElapsedMs);
        }
        State withArtwork(Bitmap artwork) {
            return new State(packageName, appName, title, artist, album, artwork, playing, playingKnown,
                    canPrevious, canToggle, canNext, permissionRequired, message, positionMs, durationMs,
                    positionUpdatedAtElapsedMs, playbackSpeed, positionKnown, canSeek, lyrics, lyricsSource,
                    repeatMode, shuffleMode, canSetRepeatMode, canSetShuffleMode, mediaId, audioSessionId, audioSessionUpdatedAtElapsedMs);
        }
        State withPlaybackClock(boolean playing, boolean known, long position, long duration, long updated,
                                float speed, boolean positionKnown, boolean canSeek) {
            return new State(packageName, appName, title, artist, album, artwork, playing, known,
                    canPrevious, canToggle, canNext, permissionRequired, message, position, duration,
                    updated, speed, positionKnown, canSeek, lyrics, lyricsSource, repeatMode, shuffleMode,
                    canSetRepeatMode, canSetShuffleMode, mediaId, audioSessionId, audioSessionUpdatedAtElapsedMs);
        }
        State withMessage(String message) {
            return new State(packageName, appName, title, artist, album, artwork, playing, playingKnown,
                    canPrevious, canToggle, canNext, permissionRequired, message, positionMs, durationMs,
                    positionUpdatedAtElapsedMs, playbackSpeed, positionKnown, canSeek, lyrics, lyricsSource,
                    repeatMode, shuffleMode, canSetRepeatMode, canSetShuffleMode, mediaId, audioSessionId, audioSessionUpdatedAtElapsedMs);
        }
    }

    /** Only the explicitly selected package's notification is retained, in memory. */
    static final class NotificationSnapshot {
        final String packageName, id, title, artist;
        final Bitmap artwork;
        final long postedAt;
        NotificationSnapshot(String pkg, String id, String title, String artist, Bitmap art, long at) {
            this.packageName = pkg; this.id = id; this.title = clean(title); this.artist = clean(artist);
            this.artwork = boundedArtwork(art); this.postedAt = at;
        }
    }

    private interface SessionBridge {
        void refresh(); void stop(); boolean command(int keyCode);
        boolean seekTo(long position); boolean setMode(boolean shuffle, int mode);
        boolean hasUserHandoff();
    }
    private final Context context;
    private final Callback callback;
    private final Handler main = new Handler(Looper.getMainLooper());
    private String selectedPackage = "";
    private boolean started, stopAfterUserControl;
    private SessionBridge bridge;
    private final LyricsRepository lyricsRepository;
    private final KuwoLyricsClient kuwoLyrics;
    private final KuwoArtworkClient officialArtworkClient;
    private final KuwoPlaybackClient kuwoPlayback;
    private KuwoPlaybackClient.Snapshot kuwoTiming;
    private State nativeSessionState;
    private String nativeSessionArtworkUri = "", timingKey = "", lastTimingDiagnostic = "";
    private int knownContentType = -1;
    private boolean publishingNativeState;
    private String timingStage = "idle", lastSnapshotDiagnostic = "";
    private Runnable timingExpiry;
    private final CoverArtLoader coverArt;
    private String coverArtworkKey = "", rawMetadataArtworkUri = "";
    private Bitmap coverArtwork;
    private boolean coverLoading;
    private int coverAttempts;
    private final CoverArtworkPolicy.RetryBudget artworkRetryBudget = new CoverArtworkPolicy.RetryBudget();
    private Runnable artworkRetry;
    private CoverArtworkPolicy.Track verifiedArtworkTrack;
    private Bitmap verifiedArtwork;
    // Six bounded 384px images (at most about 3.5 MiB); never recycle an image
    // still referenced by a view or the player's own metadata.
    private final LinkedHashMap<String, Bitmap> artworkCache = new LinkedHashMap<String, Bitmap>(8, .75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, Bitmap> entry) { return size() > 6; }
    };
    private final LinkedHashSet<String> failedArtworkUris = new LinkedHashSet<String>();
    private String artworkOwnerKey = "";
    private long artworkGeneration;
    private String autoLyricsKey = "";
    private KuwoLyricsClient.Result autoLyrics;
    private String officialArtworkKey = "";
    private KuwoArtworkClient.Result officialArtwork;
    private State rawState;
    private String localLyricsKey = "";
    private LyricsRepository.Result localLyrics;
    private State state = new State("", "", "", "", "", null, false, false,
            false, false, false, false, "请先选择音乐 App");
    private final Runnable notificationChanged = new Runnable() {
        @Override public void run() { if (started) refresh(); }
    };

    public ExternalMusicController(Context context, Callback callback) {
        this.context = context.getApplicationContext(); this.callback = callback;
        lyricsRepository = new LyricsRepository(this.context);
        kuwoLyrics = new KuwoLyricsClient(this.context);
        officialArtworkClient = new KuwoArtworkClient(this.context);
        coverArt = new CoverArtLoader(this.context);
        rawState = state;
        kuwoPlayback = new KuwoPlaybackClient(this.context, new KuwoPlaybackClient.Listener() {
            @Override public void onSnapshot(KuwoPlaybackClient.Snapshot value) { acceptKuwoTiming(value); }
        });
    }

    public State getState() { return state; }

    int navigationDuckingContentType() {
        if (!KuwoPlaybackClient.PACKAGE.equals(selectedPackage)) return 0;
        State current = nativeSessionState == null ? state : nativeSessionState;
        if (!KuwoPlaybackClient.PACKAGE.equals(current.packageName)) return 0;
        if (knownContentType == 4 && kuwoTiming != null && kuwoTiming.playingKnown
                && KuwoTimingPolicy.fresh(kuwoTiming.observedAtElapsedMs, SystemClock.elapsedRealtime()))
            return kuwoTiming.playing ? 4 : 0;
        if (!current.playingKnown || !current.playing) return 0;
        return knownContentType == 4 ? 4 : 1;
    }

    public void setPackage(String packageName) {
        String next = packageName == null ? "" : packageName.trim();
        if (!next.isEmpty() && !next.matches("[A-Za-z0-9_]+(?:\\.[A-Za-z0-9_]+)+")) next = "";
        if (!selectedPackage.equals(next)) {
            if (stopAfterUserControl) stopNow();
            clearArtwork(); clearTiming("package-change"); knownContentType = -1; timingKey = "";
            kuwoPlayback.stop();
            if (bridge != null) bridge.stop();
            bridge = null; selectedPackage = next;
            if (Build.VERSION.SDK_INT >= 18) Api18.configure(context, next);
        }
        if (started) { kuwoPlayback.setState(null); kuwoPlayback.start(); }
        refresh();
    }

    public void start() {
        stopAfterUserControl = false;
        if (!started) {
            started = true;
            if (Build.VERSION.SDK_INT >= 18) {
                Api18.configure(context, selectedPackage);
                Api18.observe(notificationChanged, true);
            }
        }
        if (Build.VERSION.SDK_INT >= 18) Api18.observe(notificationChanged, true);
        kuwoPlayback.start();
        refresh();
    }

    public void stop() {
        // Opening the selected player is the consequence of this foreground tap.
        // Keep only that bounded one-shot request alive across the resulting pause.
        if (bridge != null && bridge.hasUserHandoff()) {
            stopAfterUserControl = true;
            if (Build.VERSION.SDK_INT >= 18) Api18.observe(notificationChanged, false);
            main.removeCallbacks(notificationChanged);
            return;
        }
        stopNow();
    }
    private void finishUserControl() {
        if (stopAfterUserControl) stopNow();
    }
    private void stopNow() {
        stopAfterUserControl = false; started = false;
        clearTiming("stop"); kuwoPlayback.stop();
        clearArtwork();
        lyricsRepository.cancel(); localLyricsKey = ""; localLyrics = null;
        kuwoLyrics.cancel(); autoLyricsKey = ""; autoLyrics = null;
        if (bridge != null) bridge.stop();
        bridge = null;
        if (Build.VERSION.SDK_INT >= 18) Api18.observe(notificationChanged, false);
        main.removeCallbacks(notificationChanged);
    }

    public void release() { stopNow(); artworkCache.clear(); kuwoLyrics.release(); officialArtworkClient.release(); kuwoPlayback.release(); coverArt.release(); }
    public void retryLyrics() {
        cancelArtworkRetry();
        if (rawState.artwork == null && !coverLoading) coverAttempts = 0;
        kuwoLyrics.cancel();
        kuwoLyrics.invalidate(state.mediaId);
        officialArtworkClient.invalidate(state.mediaId);
        officialArtworkClient.cancel(); officialArtworkKey = ""; officialArtwork = null;
        autoLyricsKey = ""; autoLyrics = null;
        if (started) refresh();
    }

    public boolean hasNotificationAccess() {
        if (Build.VERSION.SDK_INT < 18) return false;
        try {
            String value = Settings.Secure.getString(context.getContentResolver(), "enabled_notification_listeners");
            ComponentName mine = new ComponentName(context.getPackageName(),
                    context.getPackageName() + ".LauncherMediaListenerService");
            if (value != null) for (String entry : value.split(":")) {
                ComponentName component = ComponentName.unflattenFromString(entry);
                if (mine.equals(component)) return true;
            }
        } catch (RuntimeException ignored) { }
        return false;
    }

    /** The caller opens this only after the person chooses notification access. */
    public Intent getNotificationAccessIntent() {
        Intent intent = new Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS");
        if (Build.VERSION.SDK_INT < 18 || intent.resolveActivity(context.getPackageManager()) == null)
            intent = new Intent(Settings.ACTION_SETTINGS);
        return intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
    }

    public void refresh() {
        if (!started) {
            publishEmpty("音乐挂载已暂停", false); return;
        }
        if (selectedPackage.isEmpty()) { publishEmpty("请先选择音乐 App", false); return; }
        if (!isInstalled()) { publishEmpty("所选音乐 App 不可用，请重新选择", false); return; }
        if (Build.VERSION.SDK_INT >= 21) {
            if (bridge == null) bridge = new Api21(this);
            bridge.refresh();
        } else {
            publishLegacy("");
        }
    }

    public boolean previous() { return command(KeyEvent.KEYCODE_MEDIA_PREVIOUS); }
    public boolean toggle() { return command(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE); }
    public boolean next() { return command(KeyEvent.KEYCODE_MEDIA_NEXT); }
    public boolean seekTo(long positionMs) {
        if (!started || Build.VERSION.SDK_INT < 21 || positionMs < 0) return false;
        if (bridge == null) refresh();
        return bridge != null && bridge.seekTo(positionMs);
    }
    public boolean setRepeatMode(int mode) { return setMode(false, mode); }
    public boolean setShuffleMode(int mode) { return setMode(true, mode); }
    private boolean setMode(boolean shuffle, int mode) {
        if (!started || Build.VERSION.SDK_INT < 21 ) return false;
        if (bridge == null) refresh();
        return bridge != null && bridge.setMode(shuffle, mode);
    }
    public boolean setLyricsFile(Uri uri) {
        if (state.title.isEmpty()) return false;
        try { lyricsRepository.setFile(uri, lyricsKey(state)); resetLocalLyrics(); return true; }
        catch (IllegalArgumentException unavailable) { return false; }
    }
    public boolean setLyricsDirectory(Uri uri) {
        try { lyricsRepository.setDirectory(uri); resetLocalLyrics(); return true; }
        catch (IllegalArgumentException unavailable) { return false; }
    }
    public void clearLocalLyrics() { lyricsRepository.clear(); resetLocalLyrics(); }
    private void resetLocalLyrics() { localLyricsKey = ""; localLyrics = null; if (started) refresh(); }

    private boolean command(int keyCode) {
        if (!started || !isInstalled() || selectedPackage.isEmpty()) {
            publishEmpty("请先选择并打开音乐 App", false); return false;
        }
        if (Build.VERSION.SDK_INT >= 21) {
            if (bridge == null) { refresh(); }
            return bridge != null && bridge.command(keyCode);
        }
        ComponentName receiver = legacyReceiver();
        if (receiver == null) {
            publishLegacy("所选 App 未开放可接收的媒体按键入口"); return false;
        }
        try {
            long now = SystemClock.uptimeMillis();
            Intent down = new Intent(Intent.ACTION_MEDIA_BUTTON).setComponent(receiver)
                    .putExtra(Intent.EXTRA_KEY_EVENT, new KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0));
            Intent up = new Intent(Intent.ACTION_MEDIA_BUTTON).setComponent(receiver)
                    .putExtra(Intent.EXTRA_KEY_EVENT, new KeyEvent(now, now + 1, KeyEvent.ACTION_UP, keyCode, 0));
            context.sendOrderedBroadcast(down, null);
            context.sendOrderedBroadcast(up, null);
            publishLegacy("已向所选 App 发送媒体按键，等待对方更新；无法确认执行结果");
            return true;
        } catch (RuntimeException failure) {
            publishLegacy("所选 App 未接受媒体按键"); return false;
        }
    }

    private void publishLegacy(String message) {
        NotificationSnapshot n = notificationSnapshot();
        boolean access = Build.VERSION.SDK_INT >= 18 && hasNotificationAccess();
        boolean canSend = legacyReceiver() != null;
        if (message.isEmpty()) message = Build.VERSION.SDK_INT < 18
                ? "当前系统无法读取音乐通知；仅支持向所选 App 发送媒体按键"
                : !access ? "可定向发送媒体按键；开启通知访问后可读取所选 App 通知"
                : n == null ? "等待所选 App 的音乐通知；当前系统无法确认播放状态"
                : "信息来自所选 App 通知；当前系统无法确认播放状态";
        publish(new State(selectedPackage, appName(), n == null ? "" : n.title,
                n == null ? "" : n.artist, "", n == null ? null : n.artwork,
                false, false, canSend, canSend, canSend, Build.VERSION.SDK_INT >= 18 && !access, message));
    }

    private ComponentName legacyReceiver() {
        if (selectedPackage.isEmpty()) return null;
        try {
            Intent query = new Intent(Intent.ACTION_MEDIA_BUTTON).setPackage(selectedPackage);
            List<ResolveInfo> receivers = context.getPackageManager().queryBroadcastReceivers(query, 0);
            if (receivers != null) for (ResolveInfo item : receivers) {
                ActivityInfo info = item.activityInfo;
                if (info != null && info.enabled && info.exported && selectedPackage.equals(info.packageName)
                        && (info.permission == null || info.permission.isEmpty()
                        || context.checkCallingOrSelfPermission(info.permission) == PackageManager.PERMISSION_GRANTED))
                    return new ComponentName(info.packageName, info.name);
            }
        } catch (RuntimeException ignored) { }
        return null;
    }

    private NotificationSnapshot notificationSnapshot() {
        if (Build.VERSION.SDK_INT < 18 || !hasNotificationAccess()) return null;
        NotificationSnapshot snapshot = Api18.snapshot();
        return snapshot != null && selectedPackage.equals(snapshot.packageName) ? snapshot : null;
    }
    private boolean isInstalled() {
        if (selectedPackage.isEmpty()) return false;
        try { return context.getPackageManager().getApplicationInfo(selectedPackage, 0).enabled; }
        catch (PackageManager.NameNotFoundException | RuntimeException ignored) { return false; }
    }
    private String appName() {
        if (selectedPackage.isEmpty()) return "";
        try {
            ApplicationInfo info = context.getPackageManager().getApplicationInfo(selectedPackage, 0);
            return clean(String.valueOf(context.getPackageManager().getApplicationLabel(info)));
        } catch (PackageManager.NameNotFoundException | RuntimeException ignored) { return selectedPackage; }
    }
    private static KuwoTimingPolicy.Identity timingIdentity(State value) {
        return value == null ? null : new KuwoTimingPolicy.Identity(value.packageName, value.mediaId, value.title, value.artist, value.album);
    }
    private static KuwoTimingPolicy.Identity timingIdentity(KuwoPlaybackClient.Snapshot value) {
        return value == null ? null : new KuwoTimingPolicy.Identity(value.packageName, value.mediaId, value.title, value.artist, value.album);
    }
    private void clearTiming(String reason) {
        if (nativeSessionState != null) android.util.Log.i("EadoMusic", "target=" + selectedPackage
                + " timing native cleared reason=" + reason + " rid=" + nativeSessionState.mediaId);
        if (timingExpiry != null) main.removeCallbacks(timingExpiry);
        timingExpiry = null; kuwoTiming = null; nativeSessionState = null; nativeSessionArtworkUri = "";
    }
    private boolean onlineMusicAllowed(State value) {
        return KuwoLyricsClient.isSupportedPackage(value.packageName) && timingKey.equals(artworkTrackKey(value))
                && KuwoTimingPolicy.onlineMusic(knownContentType);
    }
    private void discardOnlineMusicResults() {
        artworkGeneration++;
        cancelArtworkRetry();
        kuwoLyrics.cancel(); autoLyricsKey = ""; autoLyrics = null;
        officialArtworkClient.cancel(); officialArtworkKey = ""; officialArtwork = null;
        // These may contain a colliding ordinary-music ID. Recover only native metadata/notification art.
        coverArt.cancel(); coverArtworkKey = ""; coverArtwork = null; coverLoading = false;
        coverAttempts = 0; verifiedArtwork = null; verifiedArtworkTrack = null;
        if (nativeSessionState != null && nativeSessionState.artwork != null)
            rememberArtwork(artworkIdentity(nativeSessionState), nativeSessionState.artwork);
    }
    private void acceptKuwoTiming(KuwoPlaybackClient.Snapshot value) {
        String guard = value == null ? "null-snapshot" : !started ? "stopped" : nativeSessionState == null ? "no-native-state"
                : !selectedPackage.equals(value.packageName) ? "package-changed"
                : !KuwoTimingPolicy.same(timingIdentity(nativeSessionState), timingIdentity(value)) ? "identity-changed" : "accepted";
        String diagnostic = "snapshot guard=" + guard + (value == null ? "" : " rid=" + value.mediaId
                + " type=" + value.contentType + " mode=" + value.identityMode + " verified=" + value.identityVerified
                + " available=" + value.available + " status=" + value.status);
        if (!diagnostic.equals(lastSnapshotDiagnostic)) {
            lastSnapshotDiagnostic = diagnostic; android.util.Log.i("EadoMusic", "target=" + selectedPackage + " " + diagnostic);
        }
        if (!"accepted".equals(guard)) return;
        kuwoTiming = value;
        if (KuwoTimingPolicy.exactKind(value.contentType, value.identityMode, value.identityVerified)) {
            boolean becameChapter = value.contentType == 4 && knownContentType != 4;
            knownContentType = value.contentType;
            if (becameChapter) discardOnlineMusicResults();
        }
        if (timingExpiry != null) main.removeCallbacks(timingExpiry);
        if (value.available) {
            timingExpiry = new Runnable() { @Override public void run() {
                timingExpiry = null;
                if (started && nativeSessionState != null) publishTimedState();
            }};
            main.postDelayed(timingExpiry, KuwoTimingPolicy.MAX_SAMPLE_AGE_MS + 1L);
        } else timingExpiry = null;
        if (!publishingNativeState) publishTimedState();
    }
    private State acceptNativeSession(State value, String artworkUri) {
        timingStage = "native.key";
        String key = artworkTrackKey(value);
        if (!key.equals(timingKey)) {
            timingKey = key; knownContentType = -1; kuwoTiming = null;
            if (timingExpiry != null) main.removeCallbacks(timingExpiry);
            timingExpiry = null;
        }
        nativeSessionState = value; nativeSessionArtworkUri = artworkUri;
        publishingNativeState = true;
        try {
            timingStage = "native.client-set-state"; kuwoPlayback.setState(value);
            timingStage = "native.publish-clock"; return publishTimedState();
        } finally { publishingNativeState = false; }
    }
    private State publishTimedState() {
        timingStage = "clock.native-state";
        State value = nativeSessionState;
        if (value == null) return rawState;
        KuwoPlaybackClient.Snapshot measured = kuwoTiming;
        timingStage = "clock.snapshot-identity";
        boolean same = KuwoTimingPolicy.same(timingIdentity(value), timingIdentity(measured));
        boolean usable = same && KuwoTimingPolicy.usableClock(measured.contentType, measured.identityMode,
                measured.available, measured.identityVerified, measured.positionMs, measured.durationMs,
                measured.observedAtElapsedMs, SystemClock.elapsedRealtime());
        timingStage = "clock.copy-state";
        String source = "metadata";
        if (usable) {
            boolean chapter = measured.contentType == 4;
            boolean playing = chapter ? measured.playingKnown && measured.playing : value.playing;
            boolean known = chapter ? measured.playingKnown : value.playingKnown;
            float speed = chapter ? playing && measured.speedKnown ? measured.playbackSpeed : 0f : value.playbackSpeed;
            value = value.withPlaybackClock(playing, known, measured.positionMs, measured.durationMs,
                    measured.observedAtElapsedMs, speed, true, chapter ? false : value.canSeek);
            source = measured.identityMode;
        } else if (KuwoLyricsClient.isSupportedPackage(value.packageName)
                && knownContentType != 1 && timingKey.equals(artworkTrackKey(value))) {
            // Before the type getter answers this numeric ID might identify a chapter.
            // A music-controller duration cannot establish that chapter's total length.
            boolean staleNative = MediaControlPolicy.expiredAnchor(value.positionMs, value.durationMs,
                    value.positionUpdatedAtElapsedMs, value.playbackSpeed, SystemClock.elapsedRealtime());
            value = value.withPlaybackClock(knownContentType == 4 || staleNative ? false : value.playing,
                    knownContentType == 4 || staleNative ? false : value.playingKnown, -1, -1, 0, 0f, false, false);
            source = knownContentType == 4 ? "chapter-unavailable" : "kuwo-type-unconfirmed";
        }
        timingStage = "clock.anchor-expiry";
        if (value.playing && MediaControlPolicy.expiredAnchor(value.positionMs, value.durationMs,
                value.positionUpdatedAtElapsedMs, value.playbackSpeed, SystemClock.elapsedRealtime()))
            value = value.withPlaybackClock(false, false, value.positionMs, value.durationMs,
                    value.positionUpdatedAtElapsedMs, 0f, false, false).withMessage("播放器状态待更新");
        value = value.withAudioSession(usable && measured.audioSessionId > 0 ? measured.audioSessionId : -1,
                usable ? measured.observedAtElapsedMs : 0);
        timingStage = "clock.diagnostic";
        String diagnostic = "timing source=" + source + " rid=" + value.mediaId + " duration=" + value.durationMs
                + " position=" + value.positionMs + " type=" + knownContentType;
        if (!diagnostic.equals(lastTimingDiagnostic)) {
            lastTimingDiagnostic = diagnostic; android.util.Log.i("EadoMusic", "target=" + selectedPackage + " " + diagnostic);
        }
        timingStage = "clock.publish-ui";
        publish(value, nativeSessionArtworkUri); timingStage = "clock.done"; return value;
    }
    private void publishEmpty(String message, boolean permission) {
        publish(new State(selectedPackage, appName(), "", "", "", null,
                false, false, false, false, false, permission, message));
    }
    private void controlMessage(String message) {
        rawState = rawState.withMessage(message);
        state = state.withMessage(message);
        if (callback != null) callback.onStateChanged(state);
    }
    private void publish(State next) {
        clearTiming("no-session-publish"); kuwoPlayback.setState(next);
        publish(next, "");
    }
    private void publish(State next, String metadataArtworkUri) {
        final String track = artworkTrackKey(next);
        if (!track.equals(artworkOwnerKey)) {
            artworkOwnerKey = track; artworkGeneration++;
            failedArtworkUris.clear(); cancelArtworkRetry();
        }
        rawMetadataArtworkUri = CoverArtLoader.supportedUri(metadataArtworkUri);
        CoverArtworkPolicy.Track candidateTrack = artworkIdentity(next);
        if (verifiedArtwork != null && (verifiedArtwork.isRecycled() || isKnownMusicPlaceholder(verifiedArtwork)
                || !CoverArtworkPolicy.sameTrack(verifiedArtworkTrack, candidateTrack))) {
            verifiedArtwork = null; verifiedArtworkTrack = null;
        }
        Bitmap offeredArtwork = boundedArtwork(next.artwork);
        if (isKnownMusicPlaceholder(offeredArtwork)) { offeredArtwork = null; next = next.withArtwork(null); }
        if (offeredArtwork != null) rememberArtwork(candidateTrack, offeredArtwork);
        else if (verifiedArtwork == null) {
            Bitmap cached = artworkCache.get(cachedArtworkKey(candidateTrack));
            if (cached != null && !cached.isRecycled() && !isKnownMusicPlaceholder(cached))
                rememberArtwork(candidateTrack, cached);
        }
        String fallbackUri = matchingLyricsArtworkUri(next);
        if (!availableArtworkUri(fallbackUri)) fallbackUri = matchingOfficialArtworkUri(next);
        final String uri = availableArtworkUri(rawMetadataArtworkUri) ? rawMetadataArtworkUri
                : availableArtworkUri(fallbackUri) ? fallbackUri : "";
        final long artworkOwner = artworkGeneration;
        if (!artworkRetryBudget.isTrack(track)) cancelArtworkRetry();
        final String artworkRequestKey = offeredArtwork == null && !next.title.isEmpty() && !uri.isEmpty()
                ? track + "\n" + uri : "";
        boolean newArtworkKey = !artworkRequestKey.equals(coverArtworkKey);
        if (newArtworkKey) {
            coverArt.cancel();
            coverArtworkKey = artworkRequestKey;
            coverArtwork = null; coverLoading = false; coverAttempts = 0;
        }
        // Repeated metadata refreshes do not bypass the finite automatic retry budget.
        boolean requestArtwork = !artworkRequestKey.isEmpty() && !coverLoading && coverArtwork == null
                && verifiedArtwork == null && coverAttempts == 0;
        if (!artworkRequestKey.isEmpty() && coverArtwork != null)
            rememberArtwork(candidateTrack, coverArtwork);
        if (offeredArtwork != null) next = next.withArtwork(offeredArtwork);
        else if (verifiedArtwork != null) next = next.withArtwork(verifiedArtwork);
        rawState = next;
        if (!next.lyrics.isEmpty() || next.title.isEmpty()) {
            kuwoLyrics.cancel(); autoLyricsKey = ""; autoLyrics = null;
            state = next;
        } else {
            final String key = lyricsKey(next);
            final String requestKey = key + "|" + next.mediaId;
            if (onlineMusicAllowed(next)) {
                if (!requestKey.equals(autoLyricsKey)) {
                    autoLyricsKey = requestKey; autoLyrics = null;
                    kuwoLyrics.request(next.packageName, next.mediaId, next.title, next.artist,
                            new KuwoLyricsClient.Callback() {
                        @Override public void onResult(KuwoLyricsClient.Result result) {
                            if (!started || !requestKey.equals(autoLyricsKey)
                                    || !requestKey.equals(lyricsKey(rawState) + "|" + rawState.mediaId)
                                    || !rawState.lyrics.isEmpty()) return;
                            autoLyrics = result; publishResolvedLyrics();
                        }
                    });
                }
            } else if (!autoLyricsKey.isEmpty()) {
                kuwoLyrics.cancel(); autoLyricsKey = ""; autoLyrics = null;
            }
            if (!key.equals(localLyricsKey)) {
                localLyricsKey = key; localLyrics = null;
                lyricsRepository.request(key, next.title, next.artist, new LyricsRepository.Callback() {
                    @Override public void onLyrics(LyricsRepository.Result result) {
                        if (!started || !key.equals(localLyricsKey) || !key.equals(lyricsKey(rawState))
                                || !rawState.lyrics.isEmpty()) return;
                        localLyrics = result; publishResolvedLyrics();
                    }
                });
            }
            state = resolveLyrics(next);
        }
        if (rawState.artwork != null) cancelArtworkRetry();
        if (callback != null) callback.onStateChanged(state);
        requestOfficialArtworkIfNeeded();
        if (requestArtwork && started && artworkRequestKey.equals(coverArtworkKey)) {
            coverLoading = true; coverAttempts++;
            android.util.Log.i("EadoMusic", "cover request target=" + selectedPackage + " attempt=" + coverAttempts);
            coverArt.load(uri, new CoverArtLoader.Callback() {
                @Override public void onArtwork(Bitmap artwork) {
                    if (!started || artworkOwner != artworkGeneration || !artworkRequestKey.equals(coverArtworkKey)
                            || !selectedPackage.equals(rawState.packageName)
                            || !track.equals(artworkTrackKey(rawState))) return;
                    coverLoading = false; coverArtwork = boundedArtwork(artwork);
                    if (isKnownMusicPlaceholder(coverArtwork)) coverArtwork = null;
                    android.util.Log.i("EadoMusic", "cover result target=" + selectedPackage + " success=" + (coverArtwork != null));
                    if (coverArtwork != null) rememberArtwork(artworkIdentity(rawState), coverArtwork);
                    else {
                        failedArtworkUris.add(uri);
                        if (failedArtworkUris.size() > 8)
                            failedArtworkUris.remove(failedArtworkUris.iterator().next());
                    }
                    rawState = rawState.withArtwork(verifiedArtwork != null
                            && CoverArtworkPolicy.sameTrack(verifiedArtworkTrack, artworkIdentity(rawState))
                            ? verifiedArtwork : null);
                    // A dead metadata/content URI must not pin this song to the
                    // same failed source forever. Try its verified alternative now.
                    if (coverArtwork == null && nativeSessionState != null) publishTimedState();
                    else publishResolvedLyrics();
                    if (coverArtwork == null) armArtworkRetry(); else cancelArtworkRetry();
                }
            });
        }
    }
    private void cancelArtworkRetry() {
        if (artworkRetry != null) main.removeCallbacks(artworkRetry);
        artworkRetry = null; artworkRetryBudget.cancel();
    }
    private void armArtworkRetry() {
        if (!started || nativeSessionState == null || !selectedPackage.equals(rawState.packageName)
                || !onlineMusicAllowed(rawState) || rawState.artwork != null) { cancelArtworkRetry(); return; }
        final String key = artworkTrackKey(rawState);
        artworkRetryBudget.bind(key);
        if (coverLoading || (!officialArtworkKey.isEmpty() && officialArtwork == null)) return;
        if (artworkRetry != null || artworkRetryBudget.nextDelay() < 0) return;
        final long token = artworkRetryBudget.token();
        final String target = selectedPackage;
        long delay = artworkRetryBudget.nextDelay();
        artworkRetry = new Runnable() { @Override public void run() {
            artworkRetry = null;
            if (!started || nativeSessionState == null || !target.equals(selectedPackage)
                    || !key.equals(artworkTrackKey(rawState)) || !onlineMusicAllowed(rawState)
                    || rawState.artwork != null || !artworkRetryBudget.current(key, token)) { cancelArtworkRetry(); return; }
            if (coverLoading) return; // An already-running real source owns the result; never stack requests.
            if (!artworkRetryBudget.claim(key, token)) return;
            if (officialArtwork != null && !officialArtwork.success) {
                officialArtworkClient.invalidate(rawState.mediaId);
                officialArtworkClient.cancel(); officialArtworkKey = ""; officialArtwork = null;
            }
            // Keep a successful exact source URI. Retry its real image once in this round.
            if (coverArtwork == null) coverAttempts = 0;
            failedArtworkUris.clear();
            android.util.Log.i("EadoMusic", "target=" + target + " cover bounded retry rid=" + rawState.mediaId);
            publishTimedState();
        }};
        main.postDelayed(artworkRetry, delay);
    }
    private void clearArtwork() {
        artworkGeneration++; artworkOwnerKey = ""; failedArtworkUris.clear();
        cancelArtworkRetry();
        officialArtworkClient.cancel(); officialArtworkKey = ""; officialArtwork = null;
        coverArt.cancel(); coverArtworkKey = ""; rawMetadataArtworkUri = ""; coverArtwork = null;
        coverLoading = false; coverAttempts = 0;
        verifiedArtwork = null; verifiedArtworkTrack = null;
    }
    private boolean isKnownMusicPlaceholder(Bitmap artwork) {
        return KuwoLyricsClient.isSupportedPackage(selectedPackage) && KuwoPlaceholderArtwork.isKnownPlaceholder(artwork);
    }
    private void rememberArtwork(CoverArtworkPolicy.Track track, Bitmap artwork) {
        if (artwork == null || artwork.isRecycled() || isKnownMusicPlaceholder(artwork)) return;
        verifiedArtworkTrack = CoverArtworkPolicy.retainKnownFields(verifiedArtworkTrack, track);
        verifiedArtwork = artwork;
        String key = cachedArtworkKey(verifiedArtworkTrack);
        if (!key.isEmpty()) artworkCache.put(key, artwork);
    }
    private String cachedArtworkKey(CoverArtworkPolicy.Track track) {
        if (track == null || track.packageName.isEmpty() || track.title.isEmpty() || track.artist.isEmpty()) return "";
        int kind = KuwoLyricsClient.isSupportedPackage(track.packageName) ? knownContentType : 0;
        // A numeric Kuwo music ID can collide with a chapter ID. Do not borrow
        // an online-music image while the current content type is still unknown.
        if (kind != 0 && kind != 1 && kind != 4) return "";
        return track.packageName + "\n" + kind + "\n" + track.mediaId + "\n"
                + LyricsRepository.trackKey(track.packageName, track.title, track.artist, track.album);
    }
    private boolean availableArtworkUri(String uri) {
        return uri != null && !uri.isEmpty() && !failedArtworkUris.contains(uri);
    }
    private static CoverArtworkPolicy.Track artworkIdentity(State value) {
        return new CoverArtworkPolicy.Track(value.packageName, value.mediaId, value.title, value.artist, value.album);
    }
    private String artworkTrackKey(State value) {
        return value.packageName + "\n" + value.mediaId + "\n" + lyricsKey(value);
    }
    private Bitmap matchingNotificationArtwork(String title, String artist) {
        NotificationSnapshot notification = notificationSnapshot();
        String song = clean(title), singer = clean(artist);
        return notification != null && !song.isEmpty() && !singer.isEmpty()
                && song.equals(notification.title) && singer.equals(notification.artist)
                ? isKnownMusicPlaceholder(notification.artwork) ? null : notification.artwork : null;
    }
    private State resolveLyrics(State value) {
        if (!value.lyrics.isEmpty() || value.title.isEmpty()) return value;
        boolean supported = onlineMusicAllowed(value);
        if (supported && autoLyrics != null && autoLyrics.success)
            return value.withLyrics(autoLyrics.lrc, autoLyrics.source);
        if (localLyrics != null && !localLyrics.lyrics.isEmpty())
            return value.withLyrics(localLyrics.lyrics, localLyrics.source);
        if (supported) return value.withLyrics("", autoLyrics == null ? "正在从酷我获取歌词" : autoLyrics.message);
        return value.withLyrics("", localLyrics == null ? "正在检查本地歌词"
                : localLyrics.error.isEmpty() ? localLyrics.source : localLyrics.error);
    }
    private String matchingLyricsArtworkUri(State value) {
        if (autoLyrics == null || !onlineMusicAllowed(value)
                || !selectedPackage.equals(value.packageName)
                || !autoLyricsKey.equals(lyricsKey(value) + "|" + value.mediaId)
                || !value.mediaId.equals(autoLyrics.mediaId)) return "";
        return CoverArtLoader.supportedUri(autoLyrics.artworkUri);
    }
    private String matchingOfficialArtworkUri(State value) {
        if (officialArtwork == null || !officialArtwork.success || !onlineMusicAllowed(value)
                || !officialArtworkKey.equals(artworkTrackKey(value))
                || !CoverArtworkPolicy.matchesLookup(artworkIdentity(value), selectedPackage,
                    officialArtwork.mediaId, officialArtwork.title, officialArtwork.artist)) return "";
        return CoverArtLoader.supportedUri(officialArtwork.artworkUri);
    }
    private void requestOfficialArtworkIfNeeded() {
        final State current = rawState;
        final String requestKey = artworkTrackKey(current);
        if (!officialArtworkKey.isEmpty() && !officialArtworkKey.equals(requestKey)) {
            officialArtworkClient.cancel(); officialArtworkKey = ""; officialArtwork = null;
        }
        if (!started || current.artwork != null || availableArtworkUri(rawMetadataArtworkUri)
                || availableArtworkUri(matchingLyricsArtworkUri(current))
                || !onlineMusicAllowed(current)
                || !current.packageName.equals(selectedPackage)
                || !current.mediaId.matches("[1-9][0-9]*") || current.title.isEmpty() || current.artist.isEmpty()
                || requestKey.equals(officialArtworkKey)) return;
        officialArtworkKey = requestKey; officialArtwork = null;
        final long artworkOwner = artworkGeneration;
        final String target = current.packageName;
        android.util.Log.i("EadoMusic", "official cover lookup target=" + target + " rid=" + current.mediaId);
        officialArtworkClient.request(target, current.mediaId, current.title, current.artist,
                new KuwoArtworkClient.Callback() { @Override public void onResult(KuwoArtworkClient.Result result) {
                    if (!started || artworkOwner != artworkGeneration || !target.equals(selectedPackage) || !requestKey.equals(officialArtworkKey)
                            || !requestKey.equals(artworkTrackKey(rawState))
                            || !CoverArtworkPolicy.matchesLookup(artworkIdentity(rawState), target,
                                result.mediaId, result.title, result.artist)) return;
                    officialArtwork = result;
                    android.util.Log.i("EadoMusic", "official cover result target=" + target + " rid=" + result.mediaId
                            + " success=" + result.success);
                    // Metadata or an exact notification may have arrived while the page was loading.
                    // Publishing keeps their bitmap/URI ahead of this lower-priority source.
                    publishResolvedLyrics();
                    if (!result.success) armArtworkRetry();
                }});
    }
    private void publishResolvedLyrics() {
        // Lyrics and cover share the same exact-rid request and generation.
        // Do not infer an image URL or reuse another song's successful result.
        if (rawState.artwork == null && (!matchingLyricsArtworkUri(rawState).isEmpty()
                || !matchingOfficialArtworkUri(rawState).isEmpty())) {
            publish(rawState, rawMetadataArtworkUri); return;
        }
        state = resolveLyrics(rawState);
        if (callback != null) callback.onStateChanged(state);
    }
    private String lyricsKey(State value) { return LyricsRepository.trackKey(value.packageName, value.title, value.artist, value.album); }
    static String clean(String text) {
        if (text == null) return "";
        String value = text.trim();
        return value.length() > 256 ? value.substring(0, 256) : value;
    }
    static Bitmap boundedArtwork(Bitmap bitmap) {
        if (bitmap == null || bitmap.isRecycled()) return null;
        try {
            int w = bitmap.getWidth(), h = bitmap.getHeight();
            if (w <= 0 || h <= 0) return null;
            double factor = Math.min(1.0, 384.0 / Math.max(w, h));
            return factor == 1.0 ? bitmap : Bitmap.createScaledBitmap(bitmap,
                    Math.max(1, (int)(w * factor)), Math.max(1, (int)(h * factor)), true);
        } catch (RuntimeException | OutOfMemoryError ignored) { return null; }
    }

    /** API-isolated: Android 17 never resolves the notification-listener class. */
    private static final class Api18 {
        static void configure(Context c, String pkg) { LauncherMediaListenerService.configure(c, pkg); }
        static void observe(Runnable callback, boolean add) {
            if (add) LauncherMediaListenerService.addObserver(callback);
            else LauncherMediaListenerService.removeObserver(callback);
        }
        static NotificationSnapshot snapshot() { return LauncherMediaListenerService.snapshot(); }
    }

    /** API-isolated: Android 17–20 never resolves MediaSession/MediaController. */
    private static final class Api21 implements SessionBridge {
        private final ExternalMusicController owner;
        private final android.media.session.MediaSessionManager manager;
        private android.media.session.MediaController selected;
        private final PlaybackTimeline.TrackGuard trackGuard = new PlaybackTimeline.TrackGuard();
        private static final String REPEAT_ACTION = "android.support.v4.media.session.action.SET_REPEAT_MODE";
        private static final String SHUFFLE_ACTION = "android.support.v4.media.session.action.SET_SHUFFLE_MODE";
        private static final String REPEAT_ARGUMENT = "android.support.v4.media.session.action.ARGUMENT_REPEAT_MODE";
        private static final String SHUFFLE_ARGUMENT = "android.support.v4.media.session.action.ARGUMENT_SHUFFLE_MODE";
        private boolean listening;
        private boolean refreshing;
        private android.media.browse.MediaBrowser browser;
        private android.media.session.MediaController browserSession;
        private boolean browserConnecting, browserAttempted;
        private int browserGeneration;
        private final MediaControlPolicy.Pending pendingControl = new MediaControlPolicy.Pending();
        private Runnable connectionDeadline, freshnessCheck, coldRetry, coldDeadline;
        private boolean coldLaunched;
        private long followupGeneration;
        private String lastDiagnostic = "", lastMetadataKeys = "", lastReadFailure = "";
        private void log(String text) { android.util.Log.i("EadoMusic", "target=" + owner.selectedPackage + " " + text); }
        private final android.media.session.MediaSessionManager.OnActiveSessionsChangedListener sessionsChanged =
                new android.media.session.MediaSessionManager.OnActiveSessionsChangedListener() {
                    @Override public void onActiveSessionsChanged(List<android.media.session.MediaController> ignored) {
                        if (owner.started && owner.bridge == Api21.this) refresh();
                    }
                };
        private final android.media.session.MediaController.Callback changed =
                new android.media.session.MediaController.Callback() {
                    @Override public void onMetadataChanged(android.media.MediaMetadata ignored) { updateState(""); }
                    @Override public void onPlaybackStateChanged(android.media.session.PlaybackState ignored) { updateState(""); }
                    @Override public void onExtrasChanged(Bundle ignored) { updateState(""); }
                    @Override public void onSessionDestroyed() {
                        if (owner.bridge != Api21.this) return;
                        if (browserSession != null && selected != null
                                && browserSession.getSessionToken().equals(selected.getSessionToken())) closeBrowser();
                        detach(); if (owner.started) refresh();
                    }
                };
        Api21(ExternalMusicController owner) {
            this.owner = owner;
            this.manager = (android.media.session.MediaSessionManager) owner.context.getSystemService(Context.MEDIA_SESSION_SERVICE);
        }
        @Override public void refresh() {
            if (refreshing || !owner.started || owner.bridge != this) return;
            refreshing = true;
            try {
                ComponentName listener = new ComponentName(owner.context.getPackageName(),
                        owner.context.getPackageName() + ".LauncherMediaListenerService");
                List<android.media.session.MediaController> sessions = null;
                if (manager != null && owner.hasNotificationAccess()) {
                    try {
                        if (!listening) {
                            manager.addOnActiveSessionsChangedListener(sessionsChanged, listener, owner.main);
                            listening = true;
                        }
                        sessions = manager.getActiveSessions(listener);
                    } catch (SecurityException denied) {
                        if (listening) try { manager.removeOnActiveSessionsChangedListener(sessionsChanged); }
                        catch (RuntimeException ignored) { }
                        listening = false;
                    }
                } else if (listening && manager != null) {
                    try { manager.removeOnActiveSessionsChangedListener(sessionsChanged); } catch (RuntimeException ignored) { }
                    listening = false;
                }
                android.media.session.MediaController candidate = null;
                if (sessions != null) for (android.media.session.MediaController item : sessions) {
                    if (!owner.selectedPackage.equals(item.getPackageName())) continue;
                    if (candidate == null || prefer(item, candidate)) candidate = item;
                }
                // A public browser's token is bound to the explicitly selected
                // service, rather than whichever legacy session happened to rank first.
                if (browserSession != null && owner.selectedPackage.equals(browserSession.getPackageName())) candidate = browserSession;
                select(candidate);
                ensureBrowser(false);
                updateState("");
                if (coldLaunched && selected != null) dispatchPending();
            } catch (RuntimeException failure) {
                detach(); owner.publishEmpty("所选 App 的媒体会话暂不可用", false);
            } finally { refreshing = false; }
        }
        @Override public void stop() {
            followupGeneration++;
            clearColdHandoff(); closeBrowser();
            if (freshnessCheck != null) owner.main.removeCallbacks(freshnessCheck);
            freshnessCheck = null;
            detach();
            if (listening && manager != null) try { manager.removeOnActiveSessionsChangedListener(sessionsChanged); }
            catch (RuntimeException ignored) { }
            listening = false;
        }
        private static boolean prefer(android.media.session.MediaController candidate,
                                      android.media.session.MediaController current) {
            android.media.session.PlaybackState a = candidate.getPlaybackState(), b = current.getPlaybackState();
            int ar = rank(a), br = rank(b);
            return ar != br ? ar > br : (a == null ? 0 : a.getLastPositionUpdateTime())
                    > (b == null ? 0 : b.getLastPositionUpdateTime());
        }
        private static int rank(android.media.session.PlaybackState value) {
            if (value == null) return 0;
            int state = value.getState();
            return state == android.media.session.PlaybackState.STATE_PLAYING ? 3
                    : state == android.media.session.PlaybackState.STATE_BUFFERING
                    || state == android.media.session.PlaybackState.STATE_CONNECTING ? 2
                    : state == android.media.session.PlaybackState.STATE_PAUSED ? 1 : 0;
        }
        private void select(android.media.session.MediaController candidate) {
            if (selected == null ? candidate == null : candidate != null
                    && selected.getSessionToken().equals(candidate.getSessionToken())) return;
            detach();
            selected = candidate;
            if (selected != null) selected.registerCallback(changed, owner.main);
        }
        private ComponentName browserComponent() {
            Intent query = new Intent("android.media.browse.MediaBrowserService").setPackage(owner.selectedPackage);
            List<ResolveInfo> services = owner.context.getPackageManager().queryIntentServices(query, 0);
            ComponentName first = null;
            if (services != null) for (ResolveInfo result : services) {
                ServiceInfo info = result.serviceInfo;
                if (info == null || !info.enabled || !info.exported
                        || !owner.selectedPackage.equals(info.packageName)
                        || (info.permission != null && !info.permission.isEmpty()
                        && owner.context.checkCallingOrSelfPermission(info.permission) != PackageManager.PERMISSION_GRANTED)) continue;
                ComponentName component = new ComponentName(info.packageName, info.name);
                // This exact public service was verified in the locally supplied Kuwo manifest.
                if ("cn.kuwo.mod.mediaSession.KwMediaSessionService".equals(info.name)) return component;
                if (first == null) first = component;
            }
            return first;
        }
        private boolean ensureBrowser(boolean explicitRetry) {
            if (!owner.started || owner.bridge != this) return false;
            if (browserSession != null || browserConnecting) return true;
            if (browserAttempted && !explicitRetry) return false;
            browserAttempted = true;
            final ComponentName component;
            try { component = browserComponent(); } catch (RuntimeException denied) { return false; }
            if (component == null) return false;
            disconnectBrowser(false);
            final int generation = ++browserGeneration;
            final String target = owner.selectedPackage;
            browserConnecting = true;
            log("browser connect service=" + component.getClassName());
            try {
                browser = new android.media.browse.MediaBrowser(owner.context, component,
                        new android.media.browse.MediaBrowser.ConnectionCallback() {
                    private boolean current() {
                        return generation == browserGeneration && owner.started && owner.bridge == Api21.this
                                && target.equals(owner.selectedPackage);
                    }
                    @Override public void onConnected() {
                        if (!current()) return;
                        try {
                            android.media.session.MediaController controller = new android.media.session.MediaController(
                                    owner.context, browser.getSessionToken());
                            if (!target.equals(controller.getPackageName())) { connectionFailed(generation); return; }
                            browserSession = controller; browserConnecting = false;
                            log("browser connected");
                            clearConnectionDeadline(); select(controller); updateState("");
                            dispatchPending();
                        } catch (RuntimeException invalidToken) { connectionFailed(generation); }
                    }
                    @Override public void onConnectionFailed() { if (current()) connectionFailed(generation); }
                    @Override public void onConnectionSuspended() { if (current()) connectionFailed(generation); }
                }, null);
                browser.connect();
                armConnectionDeadline();
                return true;
            } catch (RuntimeException denied) { log("browser rejected " + denied.getClass().getSimpleName()); disconnectBrowser(false); return false; }
        }
        private void clearConnectionDeadline() {
            if (connectionDeadline != null) owner.main.removeCallbacks(connectionDeadline);
            connectionDeadline = null;
        }
        private void armConnectionDeadline() {
            clearConnectionDeadline();
            final int generation = browserGeneration;
            connectionDeadline = new Runnable() { @Override public void run() {
                if (owner.started && owner.bridge == Api21.this && generation == browserGeneration && browserConnecting)
                    connectionFailed(generation);
            }};
            long wait = pendingControl.hasPending()
                    ? pendingControl.remaining(owner.selectedPackage, SystemClock.elapsedRealtime()) : 4000L;
            owner.main.postDelayed(connectionDeadline, Math.max(1L, wait));
        }
        private void connectionFailed(int generation) {
            if (generation != browserGeneration) return;
            MediaControlPolicy.Command request = pendingControl.peek(owner.selectedPackage, SystemClock.elapsedRealtime());
            log("browser disconnected/failed pending=" + (request != null));
            boolean usedBrowser = browserSession != null && selected != null
                    && browserSession.getSessionToken().equals(selected.getSessionToken());
            disconnectBrowser(false);
            if (usedBrowser) detach();
            refresh(); // No automatic reconnect loop: only this tap may recover a cold app.
            if (!owner.started || owner.bridge != this || (request != null && !pendingControl.hasPending())) return;
            if (request == null) { completeHandoff(); return; }
            if (selected != null || owner.legacyReceiver() != null) {
                dispatchPending(); return;
            }
            if (!coldLaunched && MediaControlPolicy.mayLaunchTarget(request) && launchForPendingPlay()) return;
            if (!coldLaunched) {
                pendingControl.cancel(); owner.controlMessage("无法连接所选播放器，请先在播放器中确认播放");
                owner.finishUserControl();
            }
            // A cold launch gets one reconnect; its original 4s deadline remains authoritative.
        }
        private void closeBrowser() { disconnectBrowser(true); }
        private void disconnectBrowser(boolean cancelRequest) {
            browserGeneration++;
            if (cancelRequest) pendingControl.cancel();
            clearConnectionDeadline();
            android.media.browse.MediaBrowser old = browser;
            browser = null; browserSession = null; browserConnecting = false;
            if (old != null) try { old.disconnect(); } catch (RuntimeException ignored) { }
        }
        @Override public boolean hasUserHandoff() {
            return coldLaunched && pendingControl.peek(owner.selectedPackage, SystemClock.elapsedRealtime()) != null;
        }
        private void clearColdHandoff() {
            coldLaunched = false;
            if (coldRetry != null) owner.main.removeCallbacks(coldRetry);
            if (coldDeadline != null) owner.main.removeCallbacks(coldDeadline);
            coldRetry = coldDeadline = null;
        }
        private void completeHandoff() {
            clearColdHandoff(); pendingControl.cancel(); owner.finishUserControl();
        }
        private void dispatchPending() {
            MediaControlPolicy.Command request = pendingControl.take(owner.selectedPackage, SystemClock.elapsedRealtime());
            if (request != null && !dispatch(request)) owner.controlMessage("所选播放器尚未接受本次操作");
            completeHandoff();
        }
        private void armColdStartCheck() {
            // A service that never answers must not swallow a foreground PLAY tap.
            // Ordinary onPause still cancels this check before any app was launched.
            if (pendingControl.peek(owner.selectedPackage, SystemClock.elapsedRealtime()) != MediaControlPolicy.Command.PLAY) return;
            coldRetry = new Runnable() { @Override public void run() {
                coldRetry = null;
                if (!owner.started || owner.bridge != Api21.this || !pendingControl.hasPending()) return;
                if (selected != null) dispatchPending(); else launchForPendingPlay();
            }};
            owner.main.postDelayed(coldRetry, 800L);
        }
        private boolean launchForPendingPlay() {
            long remaining = pendingControl.remaining(owner.selectedPackage, SystemClock.elapsedRealtime());
            if (coldLaunched || remaining <= 0 || pendingControl.peek(owner.selectedPackage,
                    SystemClock.elapsedRealtime()) != MediaControlPolicy.Command.PLAY) return false;
            Intent launch = owner.context.getPackageManager().getLaunchIntentForPackage(owner.selectedPackage);
            if (launch == null || launch.getComponent() == null
                    || !owner.selectedPackage.equals(launch.getComponent().getPackageName())) return false;
            if (coldRetry != null) owner.main.removeCallbacks(coldRetry);
            coldRetry = null;
            coldLaunched = true; // Set before launch: the resulting onPause must not discard this tap.
            coldDeadline = new Runnable() { @Override public void run() {
                if (owner.bridge != Api21.this || !coldLaunched) return;
                log("cold play timed out");
                pendingControl.cancel(); clearColdHandoff(); disconnectBrowser(false);
                owner.controlMessage("播放器已打开，暂未建立可控制会话"); owner.finishUserControl();
            }};
            owner.main.postDelayed(coldDeadline, Math.max(1L, remaining));
            try {
                owner.context.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                log("cold play opened selected app");
            } catch (RuntimeException denied) {
                log("cold launch rejected " + denied.getClass().getSimpleName());
                clearColdHandoff(); return false;
            }
            coldRetry = new Runnable() { @Override public void run() {
                coldRetry = null;
                if (!owner.started || owner.bridge != Api21.this || !hasUserHandoff()) return;
                refresh();
                if (!coldLaunched || !pendingControl.hasPending()) return;
                if (selected != null) { dispatchPending(); return; }
                log("cold play single reconnect");
                disconnectBrowser(false); ensureBrowser(true);
            }};
            owner.main.postDelayed(coldRetry, Math.min(1200L, Math.max(1L, remaining - 1L)));
            owner.controlMessage("正在打开所选播放器并执行本次播放");
            return true;
        }
        private void detach() {
            android.media.session.MediaController old = selected; selected = null;
            trackGuard.reset();
            if (freshnessCheck != null) owner.main.removeCallbacks(freshnessCheck);
            freshnessCheck = null;
            if (old != null) try { old.unregisterCallback(changed); } catch (RuntimeException ignored) { }
        }
        private void updateState(String message) {
            if (!owner.started || owner.bridge != this) return;
            if (selected == null || !owner.selectedPackage.equals(selected.getPackageName())) {
                NotificationSnapshot n = owner.notificationSnapshot();
                owner.publish(new State(owner.selectedPackage, owner.appName(), n == null ? "" : n.title,
                        n == null ? "" : n.artist, "", n == null ? null : n.artwork,
                        false, false, false, false, false, !owner.hasNotificationAccess() && !browserConnecting,
                        !message.isEmpty() ? message : browserConnecting ? "正在连接所选音乐 App"
                                : "所选 App 尚未提供可用媒体会话"));
                return;
            }
            String stage = "metadata";
            try {
                android.media.MediaMetadata metadata = selected.getMetadata();
                android.media.session.PlaybackState playback = selected.getPlaybackState();
                String title = "", artist = "", album = "", mediaId = ""; Bitmap artwork = null;
                long duration = -1;
                String metadataKeys = metadata == null ? "none" : new java.util.ArrayList<String>(metadata.keySet()).toString();
                if (!metadataKeys.equals(lastMetadataKeys)) {
                    lastMetadataKeys = metadataKeys;
                    log("metadata keys=" + (metadataKeys.length() > 1200 ? metadataKeys.substring(0, 1200) : metadataKeys));
                }
                if (metadata != null) {
                    title = metadata.getString(android.media.MediaMetadata.METADATA_KEY_TITLE);
                    if (title == null || title.isEmpty()) title = metadata.getString(android.media.MediaMetadata.METADATA_KEY_DISPLAY_TITLE);
                    artist = metadata.getString(android.media.MediaMetadata.METADATA_KEY_ARTIST);
                    if (artist == null || artist.isEmpty()) artist = metadata.getString(android.media.MediaMetadata.METADATA_KEY_ALBUM_ARTIST);
                    album = metadata.getString(android.media.MediaMetadata.METADATA_KEY_ALBUM);
                    mediaId = metadata.getString(android.media.MediaMetadata.METADATA_KEY_MEDIA_ID);
                    if (metadata.containsKey(android.media.MediaMetadata.METADATA_KEY_DURATION))
                        duration = Math.max(0, metadata.getLong(android.media.MediaMetadata.METADATA_KEY_DURATION));
                    artwork = metadata.getBitmap(android.media.MediaMetadata.METADATA_KEY_ART);
                    if (artwork == null) artwork = metadata.getBitmap(android.media.MediaMetadata.METADATA_KEY_ALBUM_ART);
                    // A generic display icon must not mask the player's real album-art URI.
                    if (artwork == null && explicitArtworkUri(metadata).isEmpty())
                        artwork = metadata.getBitmap(android.media.MediaMetadata.METADATA_KEY_DISPLAY_ICON);
                }
                if (owner.isKnownMusicPlaceholder(artwork)) artwork = null;
                if (artwork == null) artwork = owner.matchingNotificationArtwork(title, artist);
                String artworkUri = artwork == null ? metadataArtworkUri(metadata) : "";
                int status = playback == null ? -1 : playback.getState();
                boolean playing = status == android.media.session.PlaybackState.STATE_PLAYING;
                boolean known = playing || status == android.media.session.PlaybackState.STATE_PAUSED
                        || status == android.media.session.PlaybackState.STATE_STOPPED;
                long actions = playback == null ? 0 : playback.getActions();
                boolean previous = (actions & android.media.session.PlaybackState.ACTION_SKIP_TO_PREVIOUS) != 0;
                boolean next = (actions & android.media.session.PlaybackState.ACTION_SKIP_TO_NEXT) != 0;
                boolean toggle = MediaControlPolicy.advertisesToggle(actions);
                long position = playback == null ? -1 : playback.getPosition();
                long updated = playback == null ? 0 : playback.getLastPositionUpdateTime();
                boolean advancing = playing || status == android.media.session.PlaybackState.STATE_FAST_FORWARDING
                        || status == android.media.session.PlaybackState.STATE_REWINDING;
                float speed = playback == null || !advancing ? 0 : playback.getPlaybackSpeed();
                long now = SystemClock.elapsedRealtime();
                String identity = mediaId == null || mediaId.isEmpty()
                        ? clean(title) + "\n" + clean(artist) + "\n" + clean(album) : mediaId;
                boolean positionKnown = PlaybackTimeline.positionAt(position, duration, updated, speed, true, now) >= 0
                        && trackGuard.accept(identity, position, updated, now);
                boolean stale = playing && MediaControlPolicy.expiredAnchor(position, duration, updated, speed, now);
                boolean canSeek = (actions & android.media.session.PlaybackState.ACTION_SEEK_TO) != 0;

                String diagnostic = "state=" + status + " rid=" + clean(mediaId) + " duration=" + duration
                        + " updated=" + updated + " position=" + position
                        + " stale=" + stale + " artwork=" + (artwork != null ? "bitmap" : artworkUri.isEmpty() ? "none" : "uri");
                if (!diagnostic.equals(lastDiagnostic)) { lastDiagnostic = diagnostic; log(diagnostic); }
                stage = "session-extras";
                Bundle extras = selected.getExtras();
                stage = "playback-extras";
                Bundle playbackExtras = Build.VERSION.SDK_INT >= 22 && playback != null ? Api22.extras(playback) : null;
                stage = "metadata-lyrics";
                String lyrics = metadataLyrics(metadata);
                String lyricSource = lyrics.isEmpty() ? "" : "播放器媒体信息";
                if (lyrics.isEmpty()) {
                    stage = "bundle-lyrics";
                    lyrics = bundleLyrics(extras);
                    if (lyrics.isEmpty()) lyrics = bundleLyrics(playbackExtras);
                    if (!lyrics.isEmpty()) lyricSource = "播放器会话信息";
                }
                stage = "playback-modes";
                int repeat = mode(extras, false), shuffle = mode(extras, true);
                if (repeat < 0) repeat = mode(playbackExtras, false);
                if (shuffle < 0) shuffle = mode(playbackExtras, true);
                stage = "state-build/custom-actions";
                State original = new State(owner.selectedPackage, owner.appName(), title, artist, album,
                        boundedArtwork(artwork), playing, known, previous, toggle, next, false,
                        message.isEmpty() ? (playback == null ? "所选 App 暂未提供播放状态" : "已挂载所选 App 的媒体会话") : message,
                        position, duration, updated, speed, positionKnown, canSeek, lyrics, lyricSource,
                        repeat, shuffle, hasAction(playback, REPEAT_ACTION), hasAction(playback, SHUFFLE_ACTION), mediaId);
                stage = "accept-native";
                State published = owner.acceptNativeSession(original, artworkUri);
                stage = "freshness-schedule";
                scheduleFreshness(published.playing, published.positionMs, published.durationMs,
                        published.positionUpdatedAtElapsedMs, published.playbackSpeed, SystemClock.elapsedRealtime());
                lastReadFailure = "";
            } catch (RuntimeException failure) {
                String fingerprint = stage + "/" + owner.timingStage + "/" + failure.getClass().getName();
                if (!fingerprint.equals(lastReadFailure)) {
                    lastReadFailure = fingerprint;
                    android.util.Log.e("EadoMusic", safeFailure("target=" + owner.selectedPackage + " read-stage="
                            + stage + " timing-stage=" + owner.timingStage, failure));
                }
                detach(); owner.publishEmpty("读取所选 App 的媒体信息失败", false);
            }
        }
        private static String safeFailure(String stage, RuntimeException failure) {
            StringBuilder diagnostic = new StringBuilder(stage);
            Throwable cause = failure;
            for (int depth = 0; cause != null && depth < 4; depth++, cause = cause.getCause()) {
                diagnostic.append("\n").append(depth == 0 ? "exception=" : "cause=").append(cause.getClass().getName());
                StackTraceElement[] frames = cause.getStackTrace();
                for (int i = 0; i < Math.min(18, frames.length); i++) diagnostic.append("\n at ").append(frames[i]);
            }
            return diagnostic.toString();
        }
        private void scheduleFreshness(boolean playing, long position, long duration, long updated, float speed, long now) {
            if (freshnessCheck != null) owner.main.removeCallbacks(freshnessCheck);
            freshnessCheck = null;
            if (!playing || position < 0 || duration <= 0 || updated <= 0 || now < updated
                    || Float.isNaN(speed) || Float.isInfinite(speed) || speed <= 0f) return;
            double wait = (duration + 3001.0 - position) / speed - (now - updated);
            if (wait <= 0 || wait > 12L * 60L * 60L * 1000L) return;
            freshnessCheck = new Runnable() { @Override public void run() {
                freshnessCheck = null;
                if (owner.started && owner.bridge == Api21.this) updateState("");
            }};
            owner.main.postDelayed(freshnessCheck, Math.max(1L, (long)Math.ceil(wait)));
        }
        private static String explicitArtworkUri(android.media.MediaMetadata metadata) {
            if (metadata == null) return "";
            for (String key : new String[]{android.media.MediaMetadata.METADATA_KEY_ART_URI,
                    android.media.MediaMetadata.METADATA_KEY_ALBUM_ART_URI}) {
                try {
                    String value = CoverArtLoader.supportedUri(metadata.getString(key));
                    if (!value.isEmpty()) return value;
                } catch (RuntimeException malformed) { }
            }
            return "";
        }
        private static String metadataArtworkUri(android.media.MediaMetadata metadata) {
            if (metadata == null) return "";
            for (String key : new String[]{android.media.MediaMetadata.METADATA_KEY_ART_URI,
                    android.media.MediaMetadata.METADATA_KEY_ALBUM_ART_URI,
                    android.media.MediaMetadata.METADATA_KEY_DISPLAY_ICON_URI}) {
                try {
                    String value = CoverArtLoader.supportedUri(metadata.getString(key));
                    if (!value.isEmpty()) return value;
                } catch (RuntimeException malformed) { }
            }
            return "";
        }
        private static String metadataLyrics(android.media.MediaMetadata metadata) {
            if (metadata == null) return "";
            for (String key : metadata.keySet()) if (lyricKey(key)) {
                try { String found = validLyrics(metadata.getString(key)); if (!found.isEmpty()) return found; }
                catch (RuntimeException malformed) { }
            }
            return "";
        }
        private static String bundleLyrics(Bundle extras) {
            if (extras == null) return "";
            try {
                for (String key : extras.keySet()) if (lyricKey(key)) {
                    Object value = extras.get(key);
                    if (value instanceof CharSequence) {
                        String found = validLyrics(value.toString()); if (!found.isEmpty()) return found;
                    }
                }
            } catch (RuntimeException malformed) { }
            return "";
        }
        private static boolean lyricKey(String key) {
            if (key == null) return false;
            String lower = key.toLowerCase(Locale.ROOT);
            // Do not mistake lyric URLs, format names or availability flags for text.
            return lower.equals("lyric") || lower.equals("lyrics") || lower.equals("lrc")
                    || lower.endsWith(".lyric") || lower.endsWith(".lyrics") || lower.endsWith(".lrc")
                    || lower.endsWith("_lyric") || lower.endsWith("_lyrics") || lower.endsWith("_lrc")
                    || lower.endsWith("lyrics_text") || lower.endsWith("lyric_text") || lower.endsWith("lrc_content");
        }
        private static String validLyrics(String text) {
            if (text == null || text.length() > LrcParser.MAX_CHARACTERS) return "";
            text = text.trim();
            // A URL/path is a locator, not lyrics or authority to access a service.
            String lower = text.toLowerCase(Locale.ROOT);
            if (lower.startsWith("http:") || lower.startsWith("https:") || lower.startsWith("content:")
                    || lower.startsWith("file:") || lower.startsWith("/")) return "";
            return text;
        }
        private static boolean hasAction(android.media.session.PlaybackState playback, String action) {
            if (playback == null || playback.getCustomActions() == null) return false;
            for (android.media.session.PlaybackState.CustomAction item : playback.getCustomActions())
                if (item != null && action.equals(item.getAction())) return true;
            return false;
        }
        private static int mode(Bundle extras, boolean shuffle) {
            if (extras == null) return -1;
            String[] keys = shuffle ? new String[]{"android.support.v4.media.session.EXTRA_SHUFFLE_MODE", SHUFFLE_ARGUMENT}
                    : new String[]{"android.support.v4.media.session.EXTRA_REPEAT_MODE", REPEAT_ARGUMENT};
            try {
                for (String key : keys) if (extras.containsKey(key)) {
                    Object value = extras.get(key);
                    if (value instanceof Integer) {
                        int mode = ((Integer)value).intValue();
                        if (mode >= 0 && mode <= (shuffle ? 2 : 3)) return mode;
                    }
                }
            } catch (RuntimeException malformed) { }
            return -1;
        }
        @Override public boolean seekTo(long position) {
            refresh();
            if (selected == null || !owner.selectedPackage.equals(selected.getPackageName()) || !owner.state.canSeek || position < 0) return false;
            try {
                long target = owner.state.durationMs >= 0 ? Math.min(position, owner.state.durationMs) : position;
                selected.getTransportControls().seekTo(target);
                updateState("已请求定位播放进度，等待播放器确认"); return true;
            } catch (RuntimeException rejected) { updateState("播放器未接受进度调整"); return false; }
        }
        @Override public boolean setMode(boolean shuffle, int mode) {
            refresh();
            if (selected == null || !owner.selectedPackage.equals(selected.getPackageName())
                    || mode < 0 || mode > (shuffle ? 2 : 3)) return false;
            if (!(shuffle ? owner.state.canSetShuffleMode : owner.state.canSetRepeatMode)) return false;
            try {
                Bundle arguments = new Bundle();
                arguments.putInt(shuffle ? SHUFFLE_ARGUMENT : REPEAT_ARGUMENT, mode);
                selected.getTransportControls().sendCustomAction(shuffle ? SHUFFLE_ACTION : REPEAT_ACTION, arguments);
                updateState("已请求更改播放模式，等待播放器确认"); return true;
            } catch (RuntimeException rejected) { updateState("播放器未接受播放模式调整"); return false; }
        }
        private static final class Api22 {
            static Bundle extras(android.media.session.PlaybackState state) { return state.getExtras(); }
        }
        @Override public boolean command(int keyCode) {
            MediaControlPolicy.Command wanted = MediaControlPolicy.wanted(keyCode,
                    owner.state.playingKnown, owner.state.playing);
            if (wanted == null) return false;
            log("user command=" + wanted);
            clearColdHandoff();
            pendingControl.replace(owner.selectedPackage, wanted, SystemClock.elapsedRealtime());
            refresh();
            if (selected != null) { dispatchPending(); return true; }
            if (browserConnecting || (ensureBrowser(true) && browserConnecting)) {
                armConnectionDeadline(); armColdStartCheck();
                owner.controlMessage("正在连接所选播放器，随后执行本次操作"); return true;
            }
            if (owner.legacyReceiver() != null) { dispatchPending(); return true; }
            if (MediaControlPolicy.mayLaunchTarget(wanted) && launchForPendingPlay()) return true;
            pendingControl.cancel(); owner.finishUserControl(); return false;
        }
        private boolean dispatch(MediaControlPolicy.Command wanted) {
            if (!owner.started || owner.bridge != this) return false;
            if (selected == null || !owner.selectedPackage.equals(selected.getPackageName()))
                return dispatchToReceiver(wanted);
            try {
                // Actions are hints from potentially stale state, not permission checks.
                // One direct command targets this token; never follow it with a second toggle.
                android.media.session.MediaController.TransportControls controls = selected.getTransportControls();
                if (wanted == MediaControlPolicy.Command.PREVIOUS) controls.skipToPrevious();
                else if (wanted == MediaControlPolicy.Command.NEXT) controls.skipToNext();
                else if (wanted == MediaControlPolicy.Command.PAUSE) controls.pause();
                else controls.play();
                log("dispatch token command=" + wanted);
                updateState("已向所选 App 请求控制，等待播放器更新");
                followup();
                return true; // Submitted is not confirmation of actual playback.
            } catch (RuntimeException failure) {
                log("dispatch failed " + failure.getClass().getSimpleName());
                owner.controlMessage("所选 App 未接受这项控制请求"); return false;
            }
        }
        private boolean dispatchToReceiver(MediaControlPolicy.Command wanted) {
            ComponentName receiver = owner.legacyReceiver();
            if (receiver == null) return false;
            try {
                long now = SystemClock.uptimeMillis();
                int key = MediaControlPolicy.targetKey(wanted);
                owner.context.sendOrderedBroadcast(new Intent(Intent.ACTION_MEDIA_BUTTON).setComponent(receiver)
                        .putExtra(Intent.EXTRA_KEY_EVENT, new KeyEvent(now, now, KeyEvent.ACTION_DOWN, key, 0)), null);
                owner.context.sendOrderedBroadcast(new Intent(Intent.ACTION_MEDIA_BUTTON).setComponent(receiver)
                        .putExtra(Intent.EXTRA_KEY_EVENT, new KeyEvent(now, now + 1, KeyEvent.ACTION_UP, key, 0)), null);
                log("dispatch receiver command=" + wanted);
                owner.controlMessage("已向所选 App 发送定向媒体按键，等待对方更新");
                followup(); return true;
            } catch (RuntimeException rejected) { return false; }
        }
        private void followup() {
            final long generation = ++followupGeneration;
            for (long delay : new long[]{180L, 750L, 1800L}) owner.main.postDelayed(new Runnable() {
                @Override public void run() {
                    if (owner.started && owner.bridge == Api21.this && generation == followupGeneration) refresh();
                }
            }, delay);
        }
    }
}
