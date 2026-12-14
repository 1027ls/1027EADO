package cn.eado1027.track;

import android.Manifest;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.media.AudioManager;
import android.media.audiofx.Visualizer;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.SystemClock;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Locale;

/** One foreground-only system-output analyzer, shared by desktop and player.
 * Raw callback bytes are consumed immediately. Only aggregate magnitudes leave the analyzer.
 */
public final class MusicRhythmController {
    public static final int STYLE_BARS = 0, STYLE_WAVE = 1, STYLE_RING = 2;
    private static final String PREFS = "music-rhythm-v1", STYLE = "style";
    public interface Listener { void onRhythmFrame(Frame frame); }

    public static final class Frame {
        public final boolean available, hasSignal;
        public final float level;
        public final String message;
        public final long timestampElapsedMillis;
        public final int style;
        private final float[] bands;
        private Frame(boolean available, boolean signal, float level, float[] bands,
                      String message, long timestamp, int style) {
            this.available = available; this.hasSignal = available && signal;
            this.level = this.hasSignal ? MusicRhythmPolicy.clamp(level) : 0f;
            this.bands = new float[MusicRhythmPolicy.BAND_COUNT];
            if (this.hasSignal && bands != null) for (int i = 0; i < Math.min(bands.length, this.bands.length); i++)
                this.bands[i] = MusicRhythmPolicy.clamp(bands[i]);
            this.message = message == null ? "" : message;
            this.timestampElapsedMillis = timestamp; this.style = style;
        }
        public float[] copyBands() { return bands.clone(); }
    }

    private final Context app;
    private final SharedPreferences prefs;
    private final Handler main = new Handler(Looper.getMainLooper());
    private Listener listener;
    private final ArrayList<Listener> observers = new ArrayList<Listener>();
    private volatile int generation, pullGeneration, pullFailures;
    // Only this lock may surround native calls. Native callbacks never acquire it or wait for main.
    // HandlerThread.quit() cancels queued work, but does not finish an already-running native read.
    private final Object engineLock = new Object();
    private Visualizer visualizer;
    private HandlerThread pullThread;
    private ExternalMusicController.State music;
    private volatile Frame frame;
    private int style, captureSize, sampleRate, scalingMode = Visualizer.SCALING_MODE_NORMALIZED;
    private int activeSession, rejectedPreferredSession = -1, lastAttemptedSession = -1;
    private boolean visible, released;
    private String trackKey = "", failedTrackKey, source = "尚未采集", lastFailure = "";
    private volatile long openedAt, lastCallbackAt;
    private long lastCaptureAt, lastSignalAt, waveformAt, fftAt, lastPublishedAt, audioInfoAt;
    private int waveformCount, fftCount, pullCount, mediaVolume = -1, maxVolume = -1;
    private boolean systemMusicActive;
    private boolean captureLogged;
    private MusicRhythmPolicy.Spectrum waveform, fft;
    private volatile String diagnostics = "尚未采集";

    public MusicRhythmController(Context context, Listener listener) {
        Context application = context.getApplicationContext(); app = application == null ? context : application;
        prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE); this.listener = listener;
        style = validStyle(prefs.getInt(STYLE, STYLE_BARS)); frame = quiet(false, "等待播放");
    }

    public static boolean hasAudioPermission(Context context) {
        return context.checkCallingOrSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
    }
    public static String[] styleNames() { return new String[]{"能量柱", "镜像音波", "能量声环"}; }
    public Frame getFrame() { return frame; }
    public int getStyle() { return style; }
    /** Settings-only snapshot. Never contains audio bytes, media IDs, URLs or device identifiers. */
    public String getDiagnostics() {
        if (Looper.myLooper() == main.getLooper()) updateDiagnostics();
        return diagnostics;
    }
    public void addObserver(final Listener observer) { onMain(new Runnable() { @Override public void run() {
        if (!released && observer != null && !observers.contains(observer)) { observers.add(observer); observer.onRhythmFrame(frame); }
    } }); }
    public void removeObserver(final Listener observer) { onMain(new Runnable() { @Override public void run() { observers.remove(observer); } }); }

    public void start() { onMain(new Runnable() { @Override public void run() {
        if (released || visible) return;
        visible = true; failedTrackKey = null; reconcile(); armWatchdog();
    } }); }
    public void stop() { onMain(new Runnable() { @Override public void run() {
        visible = false; main.removeCallbacks(watchdog); closeAnalyzer(); emit(quiet(false, "律动已暂停"));
    } }); }
    public void refresh() { onMain(new Runnable() { @Override public void run() {
        if (released) return;
        failedTrackKey = null; rejectedPreferredSession = -1; lastFailure = ""; closeAnalyzer(); reconcile(); if (visible) armWatchdog();
    } }); }
    public void setState(final ExternalMusicController.State state) { onMain(new Runnable() { @Override public void run() {
        if (released) return;
        String next = identity(state);
        boolean wasPlaying = music != null && music.playingKnown && music.playing;
        boolean nowPlaying = state != null && state.playingKnown && state.playing;
        if (!next.equals(trackKey) || wasPlaying != nowPlaying) {
            failedTrackKey = null; rejectedPreferredSession = -1; closeAnalyzer();
        }
        trackKey = next; music = state; reconcile();
    } }); }
    public void setStyle(final int value) { onMain(new Runnable() { @Override public void run() {
        if (released) return;
        int next = validStyle(value); if (style == next || !prefs.edit().putInt(STYLE, next).commit()) return;
        style = next; Frame old = frame;
        emit(new Frame(old.available, old.hasSignal, old.level, old.copyBands(), old.message, old.timestampElapsedMillis, style));
    } }); }
    public void release() { onMain(new Runnable() { @Override public void run() {
        if (released) return;
        visible = false; main.removeCallbacks(watchdog); closeAnalyzer(); frame = quiet(false, "律动已停止");
        listener = null; observers.clear(); music = null; released = true;
    } }); }

    private void reconcile() {
        if (released) return;
        if (!visible) { closeAnalyzer(); emit(quiet(false, "律动已暂停")); return; }
        if (!hasAudioPermission(app)) { closeAnalyzer(); emit(quiet(false, "请开启音频分析权限")); return; }
        if (app.checkCallingOrSelfPermission(Manifest.permission.MODIFY_AUDIO_SETTINGS) != PackageManager.PERMISSION_GRANTED) {
            closeAnalyzer(); emit(quiet(false, "缺少系统混音分析权限")); return;
        }
        if (!mayBePlaying()) { closeAnalyzer(); emit(quiet(false, "等待音乐播放")); return; }
        if (requestedSession() != lastAttemptedSession) failedTrackKey = null;
        if (visualizer != null && activeSession != requestedSession()) closeAnalyzer();
        if (visualizer == null && !trackKey.equals(failedTrackKey)) openAnalyzer();
    }

    /** Only the selected Kuwo player's exact-RID-verified, fresh public getter is eligible.
     * Missing/stale/unsupported session IDs fall back to the ordinary output mix; never scan.
     */
    private int preferredSession() {
        if (music == null || !KuwoPlaybackClient.PACKAGE.equals(music.packageName) || music.audioSessionId <= 0) return 0;
        long now = SystemClock.elapsedRealtime(), at = music.audioSessionUpdatedAtElapsedMs;
        return at > 0 && at <= now && now - at <= KuwoTimingPolicy.MAX_SAMPLE_AGE_MS ? music.audioSessionId : 0;
    }
    private int requestedSession() {
        int preferred = preferredSession();
        return preferred > 0 && preferred != rejectedPreferredSession ? preferred : 0;
    }

    private boolean mayBePlaying() {
        if (music == null || music.packageName.isEmpty()) return false;
        if (music.playingKnown) return music.playing;
        updateAudioInfo(); return systemMusicActive;
    }

    private void openAnalyzer() {
        // The previous engine must have completed disable/unregister/release before constructing
        // another session-0 effect. All lifecycle entry points are serialized on main as well.
        synchronized (engineLock) { openAnalyzerLocked(); }
    }

    private void openAnalyzerLocked() {
        final int request = ++generation;
        final int audioSession = requestedSession();
        lastAttemptedSession = audioSession;
        Visualizer candidate = null;
        String stage = "创建系统混音分析器";
        try {
            int[] range = Visualizer.getCaptureSizeRange();
            captureSize = range == null || range.length < 2 ? 0 : MusicRhythmPolicy.captureSize(range[0], range[1]);
            if (captureSize == 0) throw new UnsupportedOperationException("capture size");
            candidate = new Visualizer(audioSession);
            stage = "禁用分析器"; requireSuccess(candidate.setEnabled(false), stage);
            stage = "配置采样大小"; requireSuccess(candidate.setCaptureSize(captureSize), stage);
            stage = "配置归一化采样";
            int normalized = candidate.setScalingMode(Visualizer.SCALING_MODE_NORMALIZED);
            scalingMode = Visualizer.SCALING_MODE_NORMALIZED;
            lastFailure = "";
            if (normalized != Visualizer.SUCCESS) {
                scalingMode = Visualizer.SCALING_MODE_AS_PLAYED;
                requireSuccess(candidate.setScalingMode(scalingMode), stage);
                lastFailure = "归一化返回 " + normalized + "，已退回随播放音量采样";
            }
            sampleRate = candidate.getSamplingRate();
            visualizer = candidate;
            activeSession = audioSession;
            openedAt = SystemClock.elapsedRealtime(); lastCaptureAt = lastSignalAt = 0;
            waveformAt = fftAt = lastCallbackAt = lastPublishedAt = 0;
            waveformCount = fftCount = pullCount = pullFailures = 0;
            captureLogged = false;
            waveform = fft = null; source = "等待回调";
            stage = "注册音频回调";
            int rate = Math.min(20000, Visualizer.getMaxCaptureRate());
            int registered = rate <= 0 ? Visualizer.ERROR_BAD_VALUE : candidate.setDataCaptureListener(new Visualizer.OnDataCaptureListener() {
                @Override public void onWaveFormDataCapture(Visualizer v, byte[] bytes, int rate) {
                    if (request != generation) return;
                    final MusicRhythmPolicy.Spectrum value = MusicRhythmPolicy.waveform(bytes);
                    final long at = SystemClock.elapsedRealtime();
                    onMain(new Runnable() { @Override public void run() {
                        if (!current(request)) return;
                        if (at >= waveformAt) { waveform = value; waveformAt = at; }
                        waveformCount++; lastCallbackAt = Math.max(lastCallbackAt, at); lastCaptureAt = Math.max(lastCaptureAt, at);
                        publishCapture(SystemClock.elapsedRealtime(), false);
                    } });
                }
                @Override public void onFftDataCapture(Visualizer v, byte[] bytes, int rate) {
                    if (request != generation) return;
                    final MusicRhythmPolicy.Spectrum value = MusicRhythmPolicy.fft(bytes, rate);
                    final long at = SystemClock.elapsedRealtime();
                    onMain(new Runnable() { @Override public void run() {
                        if (!current(request)) return;
                        if (at >= fftAt) { fft = value; fftAt = at; }
                        fftCount++; lastCallbackAt = Math.max(lastCallbackAt, at); lastCaptureAt = Math.max(lastCaptureAt, at);
                        publishCapture(SystemClock.elapsedRealtime(), false);
                    } });
                }
            }, rate, true, true);
            if (registered != Visualizer.SUCCESS) lastFailure = "回调注册返回 " + registered + "，改用主动读取";
            stage = "启用音频采样"; requireSuccess(candidate.setEnabled(true), stage);
            android.util.Log.i("EadoRhythm", "preferredSession=" + preferredSession()
                    + " activeSession=" + activeSession + " captureSize=" + captureSize
                    + " normalized=" + (scalingMode == Visualizer.SCALING_MODE_NORMALIZED));
            emit(quiet(true, "等待真实音频信号"));
            if (registered != Visualizer.SUCCESS) startPulling(request);
        } catch (SecurityException failure) {
            if (visualizer == null && candidate != null) releaseNative(candidate);
            failOpen(stage + "受系统安全限制", stage + ": SecurityException", audioSession);
        } catch (RuntimeException | LinkageError failure) {
            if (visualizer == null && candidate != null) releaseNative(candidate);
            failOpen("系统音频分析未能开启，可重新检测", stage + ": " + failure.getClass().getSimpleName()
                    + (failure instanceof NativeStatusException ? " " + ((NativeStatusException) failure).status : ""), audioSession);
        }
    }

    private boolean current(int request) { return request == generation && visualizer != null && visible && !released; }

    private void publishCapture(long now, boolean pulled) {
        if (!hasAudioPermission(app)) { reconcile(); return; }
        MusicRhythmPolicy.Capture selected = MusicRhythmPolicy.choose(waveform, waveformAt, fft, fftAt, now);
        MusicRhythmPolicy.Spectrum data = selected.spectrum;
        if (data.hasSignal) lastSignalAt = selected.fromFft ? fftAt : waveformAt;
        source = (pulled ? "主动读取 · " : "回调 · ") + (selected.fromFft ? "FFT频谱" : data.hasSignal ? "波形分段能量" : "缓冲区暂无有效能量");
        if (now - lastPublishedAt < 50 && frame.hasSignal == data.hasSignal) return;
        lastPublishedAt = now;
        long observed = data.hasSignal ? selected.fromFft ? fftAt : waveformAt : now;
        emit(new Frame(true, data.hasSignal, MusicRhythmPolicy.displayLevel(data.rms), data.bands,
                data.hasSignal ? "真实音频律动运行中" : "等待真实音频能量，声音恢复后自动继续", observed, style));
    }

    private void startPulling(final int request) {
        if (!current(request) || pullThread != null) return;
        final Visualizer engine = visualizer;
        final int pull = ++pullGeneration;
        HandlerThread thread = new HandlerThread("eado-rhythm-pull"); thread.start(); pullThread = thread;
        final Handler work = new Handler(thread.getLooper());
        final byte[] waveBytes = new byte[captureSize], fftBytes = new byte[captureSize];
        work.post(new Runnable() { @Override public void run() {
            if (request != generation || pull != pullGeneration) return;
            long now = SystemClock.elapsedRealtime();
            // Once native callbacks resume, stop pulling actual buffers; leave only a low-rate check.
            if (lastCallbackAt > 0 && now >= lastCallbackAt && now - lastCallbackAt < MusicRhythmPolicy.POLL_AFTER_MS) {
                work.postDelayed(this, 1000); return;
            }
            int waveResult = Visualizer.ERROR, fftResult = Visualizer.ERROR;
            MusicRhythmPolicy.Spectrum waveValue = null, fftValue = null;
            try {
                synchronized (engineLock) {
                    // The queued task can have passed its first guard just before stop/refresh.
                    // Recheck while holding the same boundary as native release and recreation.
                    if (request != generation || pull != pullGeneration) return;
                    waveResult = engine.getWaveForm(waveBytes); fftResult = engine.getFft(fftBytes);
                    if (waveResult == Visualizer.SUCCESS) waveValue = MusicRhythmPolicy.waveform(waveBytes);
                    if (fftResult == Visualizer.SUCCESS) fftValue = MusicRhythmPolicy.fft(fftBytes, sampleRate);
                }
            } catch (RuntimeException ignored) { }
            finally { Arrays.fill(waveBytes, (byte) 0); Arrays.fill(fftBytes, (byte) 0); }
            final int waveStatus = waveResult, fftStatus = fftResult;
            final MusicRhythmPolicy.Spectrum w = waveValue, f = fftValue;
            final long at = SystemClock.elapsedRealtime();
            onMain(new Runnable() { @Override public void run() {
                if (!current(request) || pull != pullGeneration) return;
                pullCount++;
                if (w != null || f != null) {
                    pullFailures = 0; lastCaptureAt = Math.max(lastCaptureAt, at);
                    if (w != null && at >= waveformAt) { waveform = w; waveformAt = at; }
                    if (f != null && at >= fftAt) { fft = f; fftAt = at; }
                    publishCapture(SystemClock.elapsedRealtime(), true);
                } else {
                    pullFailures++; lastFailure = "主动读取 waveform=" + waveStatus + "，FFT=" + fftStatus;
                    emit(quiet(true, "系统没有返回可分析音频，保持静态"));
                }
            } });
            if (request == generation && pull == pullGeneration) work.postDelayed(this, pullFailures > 2 ? 500 : 100);
        } });
    }

    private void armWatchdog() { main.removeCallbacks(watchdog); if (visible && !released) main.postDelayed(watchdog, 1000); }
    private final Runnable watchdog = new Runnable() { @Override public void run() {
        if (released || !visible) return;
        updateAudioInfo();
        reconcile();
        if (visualizer != null) {
            long now = SystemClock.elapsedRealtime();
            if (!captureLogged && now - openedAt >= 3000 && DesktopFullscreen.hasVehicleBar()) {
                captureLogged = true;
                android.util.Log.i("EadoRhythm", "wave=" + waveformCount + " fft=" + fftCount
                        + " pull=" + pullCount + " signal=" + (lastSignalAt > 0)
                        + " preferredSession=" + preferredSession() + " activeSession=" + activeSession
                        + String.format(Locale.US, " waveRms=%.6f fftRms=%.6f",
                            waveform == null ? 0f : waveform.rms, fft == null ? 0f : fft.rms)
                        + " mediaVolume=" + mediaVolume + " music=" + systemMusicActive);
            }
            if (MusicRhythmPolicy.shouldPoll(openedAt, lastCallbackAt, now)) startPulling(generation);
            if (frame.hasSignal && now - frame.timestampElapsedMillis > 500) emit(quiet(true, "等待新的真实音频采样"));
            else if (now - (lastCaptureAt > 0 ? lastCaptureAt : openedAt) >= 3000)
                emit(quiet(true, "系统未返回音频，正在尝试直接读取"));
            // Silence does not close or permanently blacklist a track: later sound can recover.
        }
        armWatchdog();
    } };

    private void failOpen(String message, String detail, int requestedSession) {
        android.util.Log.w("EadoRhythm", detail);
        if (requestedSession > 0) {
            rejectedPreferredSession = requestedSession;
            lastFailure = detail; closeAnalyzer();
            // An unsupported private player session must not disable the standard source.
            // Serialized by the same native boundary, with the old generation already invalid.
            openAnalyzer(); return;
        }
        failedTrackKey = trackKey; lastFailure = detail; closeAnalyzer(); emit(quiet(false, message));
    }
    private void closeAnalyzer() {
        generation++; pullGeneration++;
        HandlerThread worker = pullThread; pullThread = null;
        if (worker != null) worker.quit();
        Visualizer old = visualizer; visualizer = null;
        // Do not join the worker from main: its pending Java results only post to main. Waiting
        // for this short native boundary also finishes an in-flight pair of reads before release.
        synchronized (engineLock) { if (old != null) releaseNative(old); }
        activeSession = 0;
        waveform = fft = null;
    }
    private static void releaseNative(Visualizer value) {
        // Android 10's native setCaptureCallBack rejects changes while enabled. Unregistering
        // first silently fails, so release can leave the previous capture thread winding down
        // while refresh constructs another effect. Disable first, then unregister (which waits
        // for the native capture thread), and only then release the JNI/native object.
        try { value.setEnabled(false); } catch (RuntimeException ignored) { }
        try { value.setDataCaptureListener(null, 0, false, false); } catch (RuntimeException ignored) { }
        try { value.release(); } catch (RuntimeException ignored) { }
    }

    private void updateAudioInfo() {
        long now = SystemClock.elapsedRealtime();
        if (audioInfoAt > 0 && now >= audioInfoAt && now - audioInfoAt < 1000) return;
        audioInfoAt = now;
        try {
            AudioManager audio = (AudioManager) app.getSystemService(Context.AUDIO_SERVICE);
            if (audio == null) return;
            mediaVolume = audio.getStreamVolume(AudioManager.STREAM_MUSIC);
            maxVolume = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC); systemMusicActive = audio.isMusicActive();
        } catch (RuntimeException ignored) { mediaVolume = maxVolume = -1; systemMusicActive = false; }
    }
    private void updateDiagnostics() {
        updateAudioInfo(); long now = SystemClock.elapsedRealtime();
        float wave = waveform == null ? 0f : waveform.rms, frequency = fft == null ? 0f : fft.rms;
        String volume = mediaVolume < 0 ? "未知" : mediaVolume + "/" + maxVolume;
        diagnostics = (activeSession > 0 ? "所选播放器音轨" : "系统输出混音") + " · session " + activeSession
                + " · preferredSession " + preferredSession() + "\n" + (visible ? "桌面前台" : "桌面已暂停")
                + " · " + (visualizer != null ? "分析器已建立" : "分析器未建立") + "\n"
                + (scalingMode == Visualizer.SCALING_MODE_NORMALIZED ? "归一化真实采样（不随媒体音量缩小）" : "随实际播放音量采样")
                + "\n媒体音量 " + volume + " · 系统音乐输出 " + (systemMusicActive ? "活跃" : "未确认")
                + "\n来源：" + source + "\n波形回调 " + waveformCount + " · FFT回调 " + fftCount + " · 主动读取 " + pullCount
                + String.format(Locale.US, "\n原始RMS：wave %.4f / FFT %.4f", wave, frequency)
                + "\n最近采样 " + (lastCaptureAt <= 0 ? "无" : Math.max(0, now - lastCaptureAt) + "ms前")
                + (lastFailure.isEmpty() ? "" : "\n最近返回：" + lastFailure)
                + (visualizer != null && now - (lastSignalAt > 0 ? lastSignalAt : openedAt) > 5000
                    ? "\n持续无有效能量：可检查播放器硬件直通/卸载或音效输出；系统可能未暴露这条音频路径。" : "");
    }
    private Frame quiet(boolean available, String message) {
        return new Frame(available, false, 0f, null, message, SystemClock.elapsedRealtime(), style);
    }
    private void emit(Frame next) {
        frame = next;
        if (listener != null) listener.onRhythmFrame(next);
        for (Listener observer : new ArrayList<Listener>(observers)) observer.onRhythmFrame(next);
    }
    private static int validStyle(int value) { return value >= 0 && value <= 2 ? value : STYLE_BARS; }
    private static void requireSuccess(int result, String stage) { if (result != Visualizer.SUCCESS) throw new NativeStatusException(stage, result); }
    private static final class NativeStatusException extends IllegalStateException {
        final int status;
        NativeStatusException(String stage, int status) { super(stage); this.status = status; }
    }
    private static String identity(ExternalMusicController.State state) {
        return state == null ? "" : state.packageName + "\n" + state.mediaId + "\n" + state.title + "\n" + state.artist + "\n" + state.album;
    }
    private void onMain(Runnable work) { if (Looper.myLooper() == Looper.getMainLooper()) work.run(); else main.post(work); }
}
