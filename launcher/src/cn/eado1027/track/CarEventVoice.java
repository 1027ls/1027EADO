package cn.eado1027.track;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.media.AudioAttributes;
import android.media.AudioDeviceInfo;
import android.media.AudioFocusRequest;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Locale;
import java.util.Properties;

/**
 * Local Chinese voice cues for vehicle events.
 *
 * Uses a single native voice on the supported Chang'an head unit.
 * Bundled recordings are available on other devices.
 */
public final class CarEventVoice {
    private static final String TAG = "EadoCarEventVoice";
    private static final long SAME_EVENT_GAP_MS = 1200L;
    private static final long SPEED_EVENT_GAP_MS = 5000L;
    private static final long FOCUS_TIMEOUT_MS = 8000L;
    private static final long TTS_INIT_TIMEOUT_MS = 1500L;
    private static final long TTS_START_TIMEOUT_MS = 1200L;
    private static final long QUEUE_MAX_AGE_MS = 4800L;
    private static final int RECORDING_RATE = 48000;
    private static final int RECORDING_FRAME_BYTES = 4;  // stereo PCM16
    private static final int MAX_RECORDING_BYTES = 4 * RECORDING_RATE * RECORDING_FRAME_BYTES;
    private static final long RECORDING_POLL_MS = 65L;
    private static final long RECORDING_HEAD_TIMEOUT_MS = 450L;
    private static final long RECORDING_RETRY_DELAY_MS = 180L;
    private static final int MAX_PENDING_RECORDINGS = 6;
    private static final int DEFAULT_AUDIO_STREAM = 10;
    private static final int DEFAULT_FALLBACK_STREAM = AudioManager.STREAM_MUSIC;
    private static final String CONFIG_FILE = "car_event_voice.properties";
    public static final String PREF_ENABLED = "car-event-voice-enabled";
    public static final String PREF_PHRASE_PREFIX = "car-event-phrase.";
    public static final String PREF_AUDIO_STREAM = "car-event-audio-stream";
    public static final String PREF_FALLBACK_STREAM = "car-event-fallback-stream";
    public static final String PREF_SPEECH_RATE = "car-event-speech-rate";
    public static final String PREF_SPEECH_PITCH = "car-event-speech-pitch";
    public static final String PREF_VOLUME = "car-event-volume";
    static final int MAX_VOICE_VOLUME = 5;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private static TextToSpeech tts;
    private static VehicleTextSpeech vehicleSpeech;
    private static Announcement vehicleAnnouncement;
    private static AudioTrack recorded;
    private static Announcement recordingAnnouncement;
    private static String recordingCaption;
    private static int recordingStream;
    private static boolean recordingRetry;
    private static long recordingLastFrames;
    private static long recordingLastProgress;
    private static Runnable pendingPlaybackRetry;
    private static PlaybackDucking recordingDucking;
    private static int recordingFrames;
    private static long recordingDeadline;
    private static final ArrayList<Announcement> recordingQueue = new ArrayList<>(MAX_PENDING_RECORDINGS);
    private static Context app;
    private static AudioManager audio;
    private static AudioManager.OnAudioFocusChangeListener focusListener;
    private static AudioFocusRequest focusRequest;
    private static boolean initializing;
    private static boolean ready;
    private static boolean unavailable;
    private static boolean focusHeld;
    private static int audioStream = DEFAULT_AUDIO_STREAM;
    private static int fallbackAudioStream = DEFAULT_FALLBACK_STREAM;
    private static float speechRate = 1.0f;
    private static float speechPitch = 1.0f;
    private static Properties phrases;
    private static Properties defaultPhrases;
    private static boolean configLoaded;
    private static Announcement pending;
    private static Announcement starting;
    private static String activeUtterance;
    private static long nextUtterance;
    private static int ttsGeneration;
    private static String lastKey = "";
    private static long lastAt;
    private static final Runnable releaseFocusTask = new Runnable() {
        @Override public void run() {
            if (starting != null) {
                retrySpeech(activeUtterance, starting, app);
            } else completeSpeech(activeUtterance);
        }
    };
    private static final Runnable ttsInitTimeout = () -> failInit("TTS initialization timed out");
    private static final Runnable checkRecording = CarEventVoice::checkRecordingPlayback;

    interface SpeechStart {
        void onSpeechStart(String text);
    }

    interface PlaybackDucking {
        boolean begin();
        void end();
    }

    private static final class Announcement {
        final Events.Event event;
        final String text;
        final Float acTemperature;
        final Integer acFan;
        final boolean customText;
        final CarEventVoicePack previewPack;
        final SpeechStart speechStart;
        final PlaybackDucking playbackDucking;
        final int volume;
        final long queuedAt = SystemClock.uptimeMillis();
        boolean reportedStart;

        Announcement(Events.Event event, String text, Float acTemperature, Integer acFan, boolean customText,
                SpeechStart speechStart, PlaybackDucking playbackDucking, CarEventVoicePack previewPack, int volume) {
            this.event = event;
            this.text = text;
            this.acTemperature = acTemperature;
            this.acFan = acFan;
            this.customText = customText;
            this.speechStart = speechStart;
            this.playbackDucking = playbackDucking;
            this.previewPack = previewPack;
            this.volume = volume;
        }
    }

    private static final class Recording {
        final byte[] pcm;
        final String caption;
        final String asset;

        Recording(byte[] pcm, String caption, String asset) {
            this.pcm = pcm;
            this.caption = caption;
            this.asset = asset;
        }
    }

    public static void speak(final Context context, final Events.Event event,
            final CarState.Snapshot state, final SpeechStart speechStart) {
        speak(context, event, state, speechStart, null);
    }

    public static void speak(final Context context, final Events.Event event,
            final CarState.Snapshot state, final SpeechStart speechStart, final PlaybackDucking playbackDucking) {
        if (context == null || event == null) return;
        final long now = SystemClock.uptimeMillis();
        synchronized (CarEventVoice.class) {
            long gap = Events.G_SPEED.equals(event.group) ? SPEED_EVENT_GAP_MS : SAME_EVENT_GAP_MS;
            if (Events.G_LIGHT.equals(event.group) || Events.G_CLOSURE.equals(event.group)
                    || isAcAdjustment(event)) gap = 0L;
            if (event.key.equals(lastKey) && now - lastAt < gap) return;
            lastKey = event.key;
            lastAt = now;
        }
        MAIN.post(new Runnable() {
            @Override public void run() {
                Context application = context.getApplicationContext();
                Context target = application == null ? context : application;
                loadConfig(target);
                String text = phrase(event, state);
                if (!text.isEmpty()) {
                    Float acTemperature = state == null ? null : state.acTemperature;
                    Integer acFan = state == null ? null : state.acFan;
                    boolean custom = !templateFor(event, phrases).equals(templateFor(event, defaultPhrases));
                    speakOnMain(target, new Announcement(event, text, acTemperature, acFan, custom,
                            speechStart, playbackDucking, null, configuredVolume(target)));
                }
            }
        });
    }

    static void previewBuiltIn(Context context, CarEventVoicePack pack, PlaybackDucking ducking, int volume) {
        Context target = context.getApplicationContext();
        if (target == null) target = context;
        final Context appContext = target;
        MAIN.post(() -> {
            boolean factoryVoice = usesVehicleVoice();
            Events.Event example = Events.get(factoryVoice ? "ac_fan" : "engine_start");
            String text = factoryVoice ? "风量三档。" : example.offlineText;
            speakOnMain(appContext, new Announcement(example, text, null, null, false, null, ducking, pack, volume));
        });
    }

    public static void reload(Context context) {
        release();
    }

    public static String configuredTemplate(Context context, Events.Event event) {
        if (event == null) return "";
        loadConfig(context);
        return templateFor(event, phrases);
    }

    static String configuredValue(Context context, String key, String fallback) {
        loadConfig(context);
        String value = phrases == null ? null : phrases.getProperty(key);
        return value == null || value.trim().length() == 0 ? fallback : value;
    }

    static int configuredVolume(Context context) {
        return Math.max(1, Math.min(MAX_VOICE_VOLUME,
                LauncherPreferences.prefs(context).getInt(PREF_VOLUME, MAX_VOICE_VOLUME)));
    }

    public static void release() {
        MAIN.post(new Runnable() {
            @Override public void run() {
                pending = null;
                starting = null;
                activeUtterance = null;
                if (pendingPlaybackRetry != null) MAIN.removeCallbacks(pendingPlaybackRetry);
                pendingPlaybackRetry = null;
                vehicleAnnouncement = null;
                if (vehicleSpeech != null) {
                    vehicleSpeech.release();
                    vehicleSpeech = null;
                }
                recordingQueue.clear();
                ttsGeneration++;
                MAIN.removeCallbacks(ttsInitTimeout);
                stopRecording();
                MAIN.removeCallbacks(releaseFocusTask);
                abandonFocus();
                if (tts != null) {
                    try { tts.stop(); } catch (RuntimeException ignored) { }
                    try { tts.shutdown(); } catch (RuntimeException ignored) { }
                }
                tts = null;
                app = null;
                audio = null;
                focusListener = null;
                focusRequest = null;
                phrases = null;
                defaultPhrases = null;
                configLoaded = false;
                audioStream = DEFAULT_AUDIO_STREAM;
                fallbackAudioStream = DEFAULT_FALLBACK_STREAM;
                speechRate = 1.0f;
                speechPitch = 1.0f;
                initializing = false;
                ready = false;
                unavailable = false;
            }
        });
    }

    private static void speakOnMain(Context context, Announcement announcement) {
        if (context == null || !isCurrent(context, announcement)) return;
        if (app == null) app = context;
        loadConfig(context);
        if (hasActivePlayback()) {
            queueRecording(announcement);
            return;
        }
        if (usesVehicleVoice()) {
            playVehicleVoice(context, announcement, false);
            return;
        }
        if (!announcement.customText && !Events.G_REAR.equals(announcement.event.group)) {
            playRecording(context, announcement);
            return;
        }
        pending = announcement;
        ensureTts(context);
        if (!ready) {
            if (unavailable && pending == announcement) {
                pending = null;
                playRecording(context, announcement);
            }
            return;
        }
        pending = null;
        speakReady(announcement, context);
    }

    private static boolean hasActivePlayback() {
        return recorded != null || vehicleAnnouncement != null || activeUtterance != null
                || pending != null || pendingPlaybackRetry != null;
    }

    static boolean usesVehicleVoice() {
        return DesktopStartupController.vehicleProfile();
    }

    private static boolean isAcAdjustment(Events.Event event) {
        return "ac_temp".equals(event.key) || "ac_fan".equals(event.key);
    }

    private static void queueRecording(Announcement announcement) {
        boolean isGear = Events.G_GEAR.equals(announcement.event.group);
        int lowestPriority = Integer.MAX_VALUE;
        int oldestAtLowestPriority = 0;
        for (int index = 0; index < recordingQueue.size(); index++) {
            Announcement pending = recordingQueue.get(index);
            if ((isAcAdjustment(announcement.event) && pending.event.key.equals(announcement.event.key))
                    || (isGear && Events.G_GEAR.equals(pending.event.group))) {
                recordingQueue.set(index, announcement);
                return;
            }
            int priority = recordingPriority(pending.event);
            if (priority < lowestPriority) {
                lowestPriority = priority;
                oldestAtLowestPriority = index;
            }
        }
        if (recordingQueue.size() == MAX_PENDING_RECORDINGS) {
            if (recordingPriority(announcement.event) < lowestPriority) {
                Log.d(TAG, "Offline voice queue full; dropped event=" + announcement.event.key);
                return;
            }
            Announcement evicted = recordingQueue.remove(oldestAtLowestPriority);
            Log.d(TAG, "Offline voice queue full; evicted event=" + evicted.event.key);
        }
        recordingQueue.add(announcement);
    }

    private static int recordingPriority(Events.Event event) {
        if (Events.G_ENGINE.equals(event.group) || Events.G_SPEED.equals(event.group)
                || Events.G_REAR.equals(event.group) || Events.G_CLOSURE.equals(event.group)) return 3;
        if (Events.G_LIGHT.equals(event.group) || Events.G_GEAR.equals(event.group)) return 2;
        if (isAcAdjustment(event)) return 0;
        return 1;
    }

    private static void ensureTts(Context context) {
        if (tts != null || initializing || unavailable) return;
        app = context.getApplicationContext() == null ? context : context.getApplicationContext();
        audio = (AudioManager) app.getSystemService(Context.AUDIO_SERVICE);
        initializing = true;
        final int generation = ++ttsGeneration;
        try {
            if (app.getPackageManager().queryIntentServices(new Intent(
                    TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE), 0).isEmpty()) {
                failInit("No installed TTS engine");
                return;
            }
            tts = new TextToSpeech(app, new TextToSpeech.OnInitListener() {
                @Override public void onInit(int status) {
                    MAIN.post(new Runnable() {
                        @Override public void run() { if (generation == ttsGeneration) finishInit(status); }
                    });
                }
            });
            tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                @Override public void onStart(String utteranceId) {
                    MAIN.post(() -> notifySpeechStart(utteranceId));
                }
                @Override public void onDone(String utteranceId) {
                    MAIN.post(() -> completeSpeech(utteranceId));
                }
                @Override public void onError(String utteranceId) {
                    MAIN.post(() -> handleTtsError(utteranceId));
                }
                @Override public void onStop(String utteranceId, boolean interrupted) {
                    MAIN.post(() -> handleTtsError(utteranceId));
                }
            });
            MAIN.postDelayed(ttsInitTimeout, TTS_INIT_TIMEOUT_MS);
        } catch (RuntimeException unavailableEngine) {
            failInit("TTS initialization failed");
        }
    }

    private static void finishInit(int status) {
        initializing = false;
        MAIN.removeCallbacks(ttsInitTimeout);
        if (tts == null || status != TextToSpeech.SUCCESS) {
            failInit("TTS engine could not bind");
            return;
        }
        try {
            int language = tts.setLanguage(Locale.SIMPLIFIED_CHINESE);
            if (language == TextToSpeech.LANG_MISSING_DATA || language == TextToSpeech.LANG_NOT_SUPPORTED) {
                failInit("TTS engine lacks Chinese voice data");
                return;
            }
            tts.setSpeechRate(speechRate);
            tts.setPitch(speechPitch);
            if (Build.VERSION.SDK_INT >= 21) {
                tts.setAudioAttributes(audioAttributes(audioStream));
            }
            ready = true;
            Announcement announcement = pending;
            pending = null;
            if (announcement != null && isCurrent(app, announcement)) speakReady(announcement, app);
            else playNextRecording();
        } catch (RuntimeException unavailableEngine) {
            failInit("TTS engine could not configure Chinese speech");
        }
    }

    private static void failInit(String reason) {
        Log.i(TAG, reason + "; using offline recordings");
        initializing = false;
        unavailable = true;
        ready = false;
        ttsGeneration++;
        MAIN.removeCallbacks(ttsInitTimeout);
        if (tts != null) {
            try { tts.shutdown(); } catch (RuntimeException ignored) { }
            tts = null;
        }
        Announcement announcement = pending;
        pending = null;
        if (announcement != null && app != null && isCurrent(app, announcement)) {
            playRecording(app, announcement);
        } else playNextRecording();
    }

    private static void speakReady(Announcement announcement, Context context) {
        if (tts == null || !ready || !requestFocus()) {
            playRecording(context, announcement);
            return;
        }
        String utterance = "eado-car-event-" + ++nextUtterance;
        activeUtterance = utterance;
        starting = announcement;
        try {
            int result;
            float gain = announcement.volume / (float) MAX_VOICE_VOLUME;
            if (Build.VERSION.SDK_INT >= 21) {
                Bundle params = new Bundle();
                params.putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, gain);
                result = tts.speak(announcement.text, TextToSpeech.QUEUE_FLUSH, params, utterance);
            } else {
                HashMap<String, String> params = new HashMap<String, String>();
                params.put(TextToSpeech.Engine.KEY_PARAM_STREAM, Integer.toString(audioStream));
                params.put(TextToSpeech.Engine.KEY_PARAM_VOLUME, Float.toString(gain));
                params.put(TextToSpeech.Engine.KEY_PARAM_UTTERANCE_ID, utterance);
                result = tts.speak(announcement.text, TextToSpeech.QUEUE_FLUSH, params);
            }
            if (result == TextToSpeech.ERROR) {
                retrySpeech(utterance, announcement, context);
            } else {
                MAIN.removeCallbacks(releaseFocusTask);
                MAIN.postDelayed(releaseFocusTask, TTS_START_TIMEOUT_MS);
            }
        } catch (RuntimeException unavailableEngine) {
            retrySpeech(utterance, announcement, context);
        }
    }

    private static void retrySpeech(String utterance, Announcement announcement, Context context) {
        finishSpeech(utterance);
        if (tts != null) {
            try { tts.stop(); } catch (RuntimeException ignored) { }
        }
        if (audioStream == fallbackAudioStream) {
            playRecording(context, announcement);
            return;
        }
        audioStream = fallbackAudioStream;
        focusRequest = null;
        if (Build.VERSION.SDK_INT >= 21) {
            try { tts.setAudioAttributes(audioAttributes(audioStream)); }
            catch (RuntimeException unsupported) { playRecording(context, announcement); return; }
        }
        speakReady(announcement, context);
    }

    private static void notifySpeechStart(String utterance) {
        if (utterance == null || !utterance.equals(activeUtterance) || starting == null) return;
        Announcement announcement = starting;
        starting = null;
        MAIN.removeCallbacks(releaseFocusTask);
        MAIN.postDelayed(releaseFocusTask, FOCUS_TIMEOUT_MS);
        notifyStarted(announcement, announcement.text, "Android TTS");
    }

    private static void handleTtsError(String utterance) {
        if (utterance == null || !utterance.equals(activeUtterance)) return;
        Log.w(TAG, "TTS playback error");
        if (starting != null) retrySpeech(utterance, starting, app);
        else completeSpeech(utterance);
    }

    private static void completeSpeech(String utterance) {
        if (utterance == null || !utterance.equals(activeUtterance)) return;
        if (starting != null) {
            retrySpeech(utterance, starting, app);
            return;
        }
        finishSpeech(utterance);
        playNextRecording();
    }

    private static void finishSpeech(String utterance) {
        if (utterance == null || !utterance.equals(activeUtterance)) return;
        activeUtterance = null;
        starting = null;
        MAIN.removeCallbacks(releaseFocusTask);
        abandonFocus();
    }

    private static void playVehicleVoice(Context context, Announcement announcement, boolean retried) {
        if (vehicleSpeech == null) vehicleSpeech = new VehicleTextSpeech(context);
        vehicleAnnouncement = announcement;
        if (vehicleSpeech.speak(announcement.text, announcement.volume, new VehicleTextSpeech.Listener() {
            @Override public boolean canStart() {
                return !Events.G_REAR.equals(announcement.event.group) || isCurrent(context, announcement);
            }

            @Override public void onStarted() {
                if (vehicleAnnouncement != announcement) return;
                beginRecordingDucking(announcement.playbackDucking);
                notifyStarted(announcement, announcement.text, "vehicle TTS");
            }

            @Override public void onFinished(boolean started) {
                if (vehicleAnnouncement != announcement) return;
                if (started) {
                    vehicleAnnouncement = null;
                    stopRecording();
                    Log.i(TAG, "Native vehicle TTS finished event=" + announcement.event.key);
                    playNextRecording();
                } else {
                    handleVehicleVoiceFailure(context, announcement, retried);
                }
            }
        })) return;
        handleVehicleVoiceFailure(context, announcement, retried);
    }

    private static void handleVehicleVoiceFailure(Context context, Announcement announcement, boolean retried) {
        vehicleAnnouncement = null;
        stopRecording();
        if (Events.G_REAR.equals(announcement.event.group) && !isCurrent(context, announcement)) {
            playNextRecording();
            return;
        }
        if (!retried) {
            scheduleRetry(context, announcement, () -> playVehicleVoice(context, announcement, true));
            return;
        }
        Log.w(TAG, "Native vehicle TTS unavailable after retry event=" + announcement.event.key);
        if (RadarSignals.EVENT.equals(announcement.event.key)) fallbackCue(context, announcement.event.key);
        showCaption(announcement, announcement.text);
        playNextRecording();
    }

    private static void playRecording(Context context, Announcement announcement) {
        playRecording(context, announcement, false);
    }

    private static void playRecording(Context context, Announcement announcement, boolean useFallbackStream) {
        if (context == null) return;
        // The new event uses native speech or system TTS. No recorded clip exists.
        if (Events.G_REAR.equals(announcement.event.group)) {
            if (isCurrent(context, announcement)) {
                showCaption(announcement, announcement.text);
                fallbackCue(context, announcement.event.key);
            }
            playNextRecording();
            return;
        }
        if (app == null) app = context;
        if (audio == null) audio = (AudioManager) app.getSystemService(Context.AUDIO_SERVICE);
        final int stream = useFallbackStream || isSilentRecordingStream(audioStream)
                ? recordingFallbackStream() : audioStream;
        CarEventVoicePack pack = announcement.previewPack != null
                ? announcement.previewPack : CarEventVoicePack.selected(context);
        String asset = announcement.event.key + ".pcm";
        try {
            Recording clip = loadRecording(context, announcement, pack, asset);
            byte[] pcm = clip.pcm;
            AudioAttributes attributes = Build.VERSION.SDK_INT >= 21 ? recordingAttributes(stream) : null;
            boolean playerDucking = beginRecordingDucking(announcement.playbackDucking);
            if (!playerDucking && !takeFocus(stream, attributes)) {
                Log.w(TAG, "Offline voice audio focus unavailable event=" + announcement.event.key
                        + " stream=" + stream);
                retryRecording(context, announcement, useFallbackStream);
                return;
            }
            AudioTrack track = createRecordingTrack(stream, attributes, pcm.length);
            recorded = track;
            float gain = announcement.volume / (float) MAX_VOICE_VOLUME;
            if (Build.VERSION.SDK_INT >= 21) track.setVolume(gain);
            else track.setStereoVolume(gain, gain);
            int written = track.write(pcm, 0, pcm.length);
            if (written != pcm.length || track.getState() != AudioTrack.STATE_INITIALIZED) {
                throw new IllegalStateException("AudioTrack write returned " + written);
            }
            track.play();
            if (track.getPlayState() != AudioTrack.PLAYSTATE_PLAYING) {
                throw new IllegalStateException("AudioTrack did not enter playing state");
            }
            recordingFrames = pcm.length / RECORDING_FRAME_BYTES;
            long duration = (recordingFrames * 1000L + RECORDING_RATE - 1) / RECORDING_RATE;
            recordingAnnouncement = announcement;
            recordingCaption = clip.caption;
            recordingStream = stream;
            recordingRetry = useFallbackStream;
            recordingLastFrames = 0;
            recordingLastProgress = SystemClock.uptimeMillis();
            recordingDeadline = recordingLastProgress + duration + 2 * RECORDING_HEAD_TIMEOUT_MS;
            MAIN.postDelayed(checkRecording, RECORDING_POLL_MS);
            Log.i(TAG, "Offline PCM queued to audio track event=" + announcement.event.key + " stream=" + stream
                    + " frames=" + recordingFrames + " durationMs=" + duration
                    + " session=" + track.getAudioSessionId() + " focus=" + (playerDucking ? "player" : "system")
                    + " asset=" + clip.asset);
        } catch (IOException missingAsset) {
            Log.w(TAG, "Offline voice asset unavailable: " + asset);
            stopRecording();
            abandonFocus();
            fallbackCue(context, announcement.event.key);
            playNextRecording();
        } catch (RuntimeException unsupportedPlayer) {
            Log.w(TAG, "Offline PCM voice could not start event=" + announcement.event.key
                    + " stream=" + stream, unsupportedPlayer);
            retryRecording(context, announcement, useFallbackStream);
        }
    }

    private static Recording loadRecording(Context context, Announcement announcement,
            CarEventVoicePack pack, String defaultAsset)
            throws IOException {
        Float temperature = announcement.acTemperature;
        if ("ac_temp".equals(announcement.event.key) && temperature != null
                && temperature >= 16f && temperature <= 32f) {
            int tenths = Math.round(temperature * 10);
            if (tenths % 5 == 0 && temperature == tenths / 10f) {
                String asset = "temperature/" + tenths + ".pcm";
                try {
                    return readVoicePackRecording(context, pack, asset, "温度 " + format(temperature) + " 度。");
                } catch (IOException unavailable) {
                    Log.w(TAG, "Offline temperature clip unavailable: " + asset);
                }
            }
        }
        Integer fan = announcement.acFan;
        if ("ac_fan".equals(announcement.event.key) && fan != null && fan >= 0 && fan <= 12) {
            String asset = "fan/" + fan + ".pcm";
            return readVoicePackRecording(context, pack, asset, "风量 " + fan + " 档。");
        }
        return readVoicePackRecording(context, pack, defaultAsset, announcement.event.offlineText);
    }

    private static Recording readVoicePackRecording(Context context, CarEventVoicePack pack,
            String relative, String caption) throws IOException {
        String path = pack.assetPath(relative);
        return new Recording(readRecording(context, path), caption, path);
    }

    private static byte[] readRecording(Context context, String asset) throws IOException {
        try (InputStream input = context.getAssets().open(asset);
                ByteArrayOutputStream output = new ByteArrayOutputStream(192000)) {
            byte[] buffer = new byte[8192];
            int count;
            while ((count = input.read(buffer)) != -1) {
                if (output.size() + count > MAX_RECORDING_BYTES) throw new IOException("Clip is too long");
                output.write(buffer, 0, count);
            }
            if (output.size() == 0 || output.size() % RECORDING_FRAME_BYTES != 0) {
                throw new IOException("Invalid PCM frame count");
            }
            return output.toByteArray();
        }
    }

    private static AudioAttributes recordingAttributes(int stream) {
        if (stream == AudioManager.STREAM_MUSIC) {
            return new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build();
        }
        if (stream == DEFAULT_AUDIO_STREAM) {
            return new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build();
        }
        return audioAttributes(stream);
    }

    private static AudioTrack createRecordingTrack(int stream, AudioAttributes attributes, int bytes) {
        if (Build.VERSION.SDK_INT >= 21) {
            AudioFormat format = new AudioFormat.Builder().setSampleRate(RECORDING_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build();
            return new AudioTrack(attributes, format, bytes, AudioTrack.MODE_STATIC,
                    AudioManager.AUDIO_SESSION_ID_GENERATE);
        }
        return new AudioTrack(stream, RECORDING_RATE, AudioFormat.CHANNEL_OUT_STEREO,
                AudioFormat.ENCODING_PCM_16BIT, bytes, AudioTrack.MODE_STATIC);
    }

    private static void checkRecordingPlayback() {
        AudioTrack track = recorded;
        Announcement announcement = recordingAnnouncement;
        if (track == null || announcement == null) return;
        long now = SystemClock.uptimeMillis();
        long frames = 0L;
        try { frames = track.getPlaybackHeadPosition() & 0xffffffffL; }
        catch (RuntimeException unavailable) { Log.w(TAG, "Offline PCM playback position unavailable", unavailable); }
        if (frames > recordingLastFrames) {
            recordingLastFrames = frames;
            recordingLastProgress = now;
            notifyStarted(announcement, recordingCaption, "offline PCM");
        }
        if (frames < recordingFrames) {
            if (now - recordingLastProgress < RECORDING_HEAD_TIMEOUT_MS && now < recordingDeadline) {
                MAIN.postDelayed(checkRecording, RECORDING_POLL_MS);
            } else {
                Log.w(TAG, "Offline PCM stalled event=" + announcement.event.key + " stream="
                        + recordingStream + " frames=" + frames + "/" + recordingFrames);
                retryRecording(app, announcement, recordingRetry);
            }
            return;
        }
        String route = "unknown";
        if (Build.VERSION.SDK_INT >= 23) {
            try {
                AudioDeviceInfo device = track.getRoutedDevice();
                if (device != null) route = Integer.toString(device.getType());
            } catch (RuntimeException ignored) { }
        }
        Log.i(TAG, "Offline PCM voice finished frames=" + frames + "/" + recordingFrames + " route=" + route);
        stopRecording();
        playNextRecording();
    }

    private static void notifyStarted(Announcement announcement, String caption, String backend) {
        if (announcement.reportedStart) return;
        announcement.reportedStart = true;
        Log.i(TAG, "Voice started event=" + announcement.event.key + " backend=" + backend
                + " volumeLevel=" + announcement.volume
                + " waitMs=" + (SystemClock.uptimeMillis() - announcement.queuedAt));
        showCaption(announcement, caption);
    }

    private static void showCaption(Announcement announcement, String caption) {
        if (announcement.speechStart == null) return;
        if (RadarSignals.EVENT.equals(announcement.event.key)) {
            if (app == null || !Engine.get(app).driveRadarCurrent()) return;
        } else if (Events.G_REAR.equals(announcement.event.group)
                && (app == null || !Engine.get(app).rearWarningCurrent())) return;
        try {
            announcement.speechStart.onSpeechStart(caption);
        } catch (RuntimeException failure) {
            Log.w(TAG, "Voice caption unavailable event=" + announcement.event.key, failure);
        }
    }

    private static void retryRecording(Context context, Announcement announcement, boolean alreadyRetried) {
        stopRecording();
        if (!alreadyRetried && context != null) {
            scheduleRetry(context, announcement, () -> playRecording(context, announcement, true));
        } else {
            Log.w(TAG, "Voice playback unavailable after retry event=" + announcement.event.key);
            fallbackCue(context, announcement.event.key);
            playNextRecording();
        }
    }

    private static void scheduleRetry(Context context, Announcement announcement, Runnable retry) {
        pendingPlaybackRetry = () -> {
            pendingPlaybackRetry = null;
            if (isCurrent(context, announcement)) retry.run();
            else playNextRecording();
        };
        MAIN.postDelayed(pendingPlaybackRetry, RECORDING_RETRY_DELAY_MS);
    }

    private static void playNextRecording() {
        if (hasActivePlayback() || app == null) return;
        while (!recordingQueue.isEmpty()) {
            int pick = 0;
            for (int i = 1; i < recordingQueue.size(); i++) {
                if (recordingPriority(recordingQueue.get(i).event)
                        > recordingPriority(recordingQueue.get(pick).event)) pick = i;
            }
            Announcement queued = recordingQueue.remove(pick);
            if (isCurrent(app, queued)) {
                speakOnMain(app, queued);
                return;
            }
        }
    }

    private static boolean isCurrent(Context context, Announcement announcement) {
        if (SystemClock.uptimeMillis() - announcement.queuedAt > QUEUE_MAX_AGE_MS) {
            Log.i(TAG, "Voice event expired before playback event=" + announcement.event.key);
            return false;
        }
        if (RadarSignals.EVENT.equals(announcement.event.key)) {
            return SystemClock.uptimeMillis() - announcement.queuedAt <= RadarSignals.PROMPT_MS
                    && Engine.get(context).driveRadarCurrent();
        }
        if (Events.G_REAR.equals(announcement.event.group)) {
            return SystemClock.uptimeMillis() - announcement.queuedAt <= RearProximity.FRESH_MS
                    && Engine.get(context).rearWarningCurrent();
        }
        if (!Events.G_GEAR.equals(announcement.event.group)) return true;
        Engine engine = Engine.get(context);
        String gear = engine.snapshot().gear;
        boolean current = engine.isRunning() && gear != null
                && announcement.event.key.equalsIgnoreCase("gear_" + gear);
        if (!current) Log.i(TAG, "Gear announcement superseded event=" + announcement.event.key);
        return current;
    }

    private static int recordingFallbackStream() {
        return isSilentRecordingStream(fallbackAudioStream) ? DEFAULT_FALLBACK_STREAM : fallbackAudioStream;
    }

    private static boolean isSilentRecordingStream(int stream) {
        return stream == DEFAULT_AUDIO_STREAM && "changan_car".equals(Build.PRODUCT);
    }

    private static void stopRecording() {
        AudioTrack old = recorded;
        recorded = null;
        recordingAnnouncement = null;
        recordingCaption = null;
        MAIN.removeCallbacks(checkRecording);
        if (old != null) {
            try { old.stop(); } catch (RuntimeException ignored) { }
            try { old.release(); } catch (RuntimeException ignored) { }
        }
        PlaybackDucking ducking = recordingDucking;
        recordingDucking = null;
        if (ducking != null) endRecordingDucking(ducking);
        abandonFocus();
    }

    private static boolean beginRecordingDucking(PlaybackDucking ducking) {
        if (ducking == null) return false;
        try {
            if (!ducking.begin()) return false;
            recordingDucking = ducking;
            return true;
        } catch (RuntimeException failed) {
            endRecordingDucking(ducking);
            Log.w(TAG, "Player ducking could not start", failed);
            return false;
        }
    }

    private static void endRecordingDucking(PlaybackDucking ducking) {
        try { ducking.end(); }
        catch (RuntimeException failed) { Log.w(TAG, "Player ducking could not end", failed); }
    }

    private static boolean requestFocus() {
        if (takeFocus(audioStream, null)) return true;
        if (audioStream == fallbackAudioStream) return false;
        audioStream = fallbackAudioStream;
        try {
            if (tts != null && Build.VERSION.SDK_INT >= 21) tts.setAudioAttributes(audioAttributes(audioStream));
            return takeFocus(audioStream, null);
        } catch (RuntimeException unavailableFocus) {
            return false;
        }
    }

    private static boolean takeFocus(int stream, AudioAttributes attributes) {
        if (audio == null) return false;
        if (focusHeld) return true;
        if (focusListener == null) focusListener = new AudioManager.OnAudioFocusChangeListener() {
            @Override public void onAudioFocusChange(int change) {
                if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
                    MAIN.post(new Runnable() { @Override public void run() { abandonFocus(); } });
            }
        };
        try {
            focusHeld = requestFocusOnStream(stream, attributes) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
            return focusHeld;
        } catch (RuntimeException unavailableFocus) {
            return false;
        }
    }

    private static int requestFocusOnStream(int stream, AudioAttributes attributes) {
        if (Build.VERSION.SDK_INT >= 26) {
            focusRequest = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                    .setAudioAttributes(attributes == null ? audioAttributes(stream) : attributes)
                    .setOnAudioFocusChangeListener(focusListener, MAIN)
                    .build();
            return audio.requestAudioFocus(focusRequest);
        }
        return audio.requestAudioFocus(focusListener, stream,
                AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK);
    }

    private static void abandonFocus() {
        if (!focusHeld || audio == null) return;
        try {
            if (Build.VERSION.SDK_INT >= 26 && focusRequest != null) audio.abandonAudioFocusRequest(focusRequest);
            else if (focusListener != null) audio.abandonAudioFocus(focusListener);
        } catch (RuntimeException ignored) { }
        focusHeld = false;
    }

    private static String phrase(Events.Event event, CarState.Snapshot state) {
        if (event == null) return "";
        String template = templateFor(event, phrases);
        boolean missingTemperature = template.contains("{temperature}") && (state == null || state.acTemperature == null);
        boolean missingFan = template.contains("{fan}") && (state == null || state.acFan == null);
        if (missingTemperature || missingFan) {
            return event.offlineText;
        }
        String text = template.replace("{label}", event.label == null ? "" : event.label);
        text = text.replace("{temperature}", state == null || state.acTemperature == null
                ? "" : format(state.acTemperature));
        text = text.replace("{fan}", state == null || state.acFan == null
                ? "" : Integer.toString(state.acFan));
        return text.trim();
    }

    private static String templateFor(Events.Event event, Properties source) {
        String text = source == null ? null : source.getProperty(event.key);
        return text == null || text.trim().isEmpty() ? event.offlineText : text.trim();
    }

    private static String migrateTemplate(Events.Event event, String value) {
        if (value == null) return "";
        String compact = value.replace(" ", "").replace("。", "").trim();
        boolean oldTemperature = "ac_temp".equals(event.key) && "空调已调到{temperature}度".equals(compact);
        boolean oldFan = "ac_fan".equals(event.key) && "空调风量调整至{fan}档".equals(compact);
        if (event.previousDefault.equals(value.trim()) || oldTemperature || oldFan) {
            return templateFor(event, defaultPhrases);
        }
        return value;
    }

    private static void fallbackCue(Context context, String key) {
        if (context == null || !LauncherPreferences.prefs(context).getBoolean(
                "car-event-cue-enabled", DesktopFullscreen.hasVehicleBar())) return;
        CarEventCue.play(context, Events.get(key));
    }

    private static AudioAttributes audioAttributes(int stream) {
        try {
            AudioAttributes.Builder builder = new AudioAttributes.Builder();
            if (Build.VERSION.SDK_INT >= 21) builder.setLegacyStreamType(stream);
            return builder.setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build();
        } catch (RuntimeException unsupportedStream) {
            return new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build();
        }
    }

    private static void loadConfig(Context context) {
        if (configLoaded || context == null) return;
        configLoaded = true;
        phrases = new Properties();
        InputStream builtIn = null;
        try {
            builtIn = context.getResources().openRawResource(R.raw.car_event_voice);
            phrases.load(new InputStreamReader(builtIn, "UTF-8"));
        } catch (Exception ignored) {
        } finally {
            if (builtIn != null) try { builtIn.close(); } catch (Exception ignored) { }
        }
        defaultPhrases = new Properties();
        defaultPhrases.putAll(phrases);
        File externalDir = context.getExternalFilesDir(null);
        if (externalDir != null) {
            File external = new File(externalDir, CONFIG_FILE);
            if (external.isFile()) {
                InputStream override = null;
                try {
                    override = new FileInputStream(external);
                    Properties values = new Properties();
                    values.load(new InputStreamReader(override, "UTF-8"));
                    phrases.putAll(values);
                } catch (Exception ignored) {
                } finally {
                    if (override != null) try { override.close(); } catch (Exception ignored) { }
                }
            }
        }
        SharedPreferences saved = LauncherPreferences.prefs(context);
        for (Events.Event event : Events.ALL) {
            String key = PREF_PHRASE_PREFIX + event.key;
            if (saved.contains(key)) phrases.setProperty(event.key, migrateTemplate(event, saved.getString(key, "")));
            else if (phrases.containsKey(event.key)) {
                phrases.setProperty(event.key, migrateTemplate(event, phrases.getProperty(event.key)));
            }
        }
        if (saved.contains(PREF_AUDIO_STREAM)) phrases.setProperty("audio_stream",
                saved.getString(PREF_AUDIO_STREAM, "10"));
        if (saved.contains(PREF_FALLBACK_STREAM)) phrases.setProperty("fallback_audio_stream",
                saved.getString(PREF_FALLBACK_STREAM, "3"));
        if (saved.contains(PREF_SPEECH_RATE)) phrases.setProperty("speech_rate",
                saved.getString(PREF_SPEECH_RATE, "1.0"));
        if (saved.contains(PREF_SPEECH_PITCH)) phrases.setProperty("speech_pitch",
                saved.getString(PREF_SPEECH_PITCH, "1.0"));
        audioStream = intValue(phrases.getProperty("audio_stream"), DEFAULT_AUDIO_STREAM);
        fallbackAudioStream = intValue(phrases.getProperty("fallback_audio_stream"), DEFAULT_FALLBACK_STREAM);
        if (audioStream < 0 || audioStream > 20) audioStream = DEFAULT_AUDIO_STREAM;
        if (fallbackAudioStream < 0 || fallbackAudioStream > 20) fallbackAudioStream = DEFAULT_FALLBACK_STREAM;
        speechRate = floatValue(phrases.getProperty("speech_rate"), 1.0f, .5f, 2.0f);
        speechPitch = floatValue(phrases.getProperty("speech_pitch"), 1.0f, .5f, 2.0f);
    }

    private static int intValue(String raw, int fallback) {
        try { return Integer.parseInt(raw == null ? "" : raw.trim()); }
        catch (RuntimeException invalid) { return fallback; }
    }

    private static float floatValue(String raw, float fallback, float min, float max) {
        try { return Math.max(min, Math.min(max, Float.parseFloat(raw.trim()))); }
        catch (RuntimeException invalid) { return fallback; }
    }

    private static String format(float value) {
        return value == Math.round(value) ? Integer.toString(Math.round(value))
                : String.format(Locale.CHINA, "%.1f", value);
    }

    private CarEventVoice() { }
}
