package cn.eado1027.track;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.AudioPlaybackConfiguration;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import java.util.List;

/** Couples the selected Amap guidance with the selected Kuwo player's own gain. */
final class NavigationAudioDucking {
    private static final String TAG = "EadoNaviDuck";
    private static final String AMAP_STATUS = "AUTONAVI_STANDARD_BROADCAST_SEND";
    private static final int TTS_STATUS = 10019, TTS_STARTED = 13, TTS_FINISHED = 14;
    private static final long CUE_TIMEOUT_MS = 8000L, RELEASE_TAIL_MS = 240L;

    private final Context context;
    private final AudioManager audio;
    private final KuwoDuckingGain gain;
    private final Handler main = new Handler(Looper.getMainLooper());
    private int playbackType;
    private boolean enabled, registeredReceiver, registeredPlayback, cueActive, voiceActive, vehicleVoiceActive;
    private final Runnable endCue = () -> { cueActive = false; updateGain(); };
    private final Runnable expireVehicle = () -> {
        Log.w(TAG, "vehicle announcement end missing, releasing gain");
        setVehicleVoiceActive(false);
    };
    private final Runnable finishDucking = this::releaseMusicIfQuiet;
    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent event) {
            if (!enabled || event == null || !AMAP_STATUS.equals(event.getAction())
                    || event.getIntExtra("KEY_TYPE", 0) != TTS_STATUS) return;
            int state = event.getIntExtra("EXTRA_STATE", 0);
            if (state == TTS_STARTED) {
                cueActive = true;
                main.removeCallbacks(endCue);
                main.postDelayed(endCue, CUE_TIMEOUT_MS);
            } else if (state == TTS_FINISHED) {
                cueActive = false;
                main.removeCallbacks(endCue);
            } else return;
            if (playbackType != 0) Log.d(TAG, "guidance cue=" + cueActive);
            updateGain();
        }
    };
    private final AudioManager.AudioPlaybackCallback playback = new AudioManager.AudioPlaybackCallback() {
        @Override public void onPlaybackConfigChanged(List<AudioPlaybackConfiguration> playing) {
            if (enabled) updatePlayback(playing);
        }
    };

    NavigationAudioDucking(Context context) {
        this.context = context.getApplicationContext();
        audio = (AudioManager) this.context.getSystemService(Context.AUDIO_SERVICE);
        gain = new KuwoDuckingGain(this.context);
    }

    void setEnabled(boolean value) {
        if (enabled == value) return;
        enabled = value;
        if (!value) {
            if (registeredReceiver) context.unregisterReceiver(receiver);
            if (registeredPlayback) audio.unregisterAudioPlaybackCallback(playback);
            registeredReceiver = registeredPlayback = cueActive = voiceActive = false;
            main.removeCallbacks(endCue);
            // An event can still be playing while the map provider changes.
            main.removeCallbacks(finishDucking);
            updateGain();
            return;
        }
        gain.setTarget(playbackType);
        IntentFilter filter = new IntentFilter(AMAP_STATUS);
        try {
            if (Build.VERSION.SDK_INT >= 33) context.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED);
            else context.registerReceiver(receiver, filter);
            registeredReceiver = true;
        } catch (RuntimeException unavailable) {
            Log.w(TAG, "Amap guidance broadcasts unavailable", unavailable);
        }
        if (audio != null) {
            try {
                audio.registerAudioPlaybackCallback(playback, main);
                registeredPlayback = true;
                updatePlayback(audio.getActivePlaybackConfigurations());
            } catch (RuntimeException unavailable) {
                Log.w(TAG, "Navigation playback monitoring unavailable", unavailable);
            }
        }
    }

    void setKuwoPlaybackType(int type) {
        if (playbackType == type) return;
        playbackType = type;
        gain.setTarget(type);
        updateGain();
    }

    void setVehicleVoiceActive(boolean active) {
        main.removeCallbacks(expireVehicle);
        if (active) main.postDelayed(expireVehicle, CUE_TIMEOUT_MS);
        if (!active && !vehicleVoiceActive) return;
        vehicleVoiceActive = active;
        Log.d(TAG, "vehicle=" + active + " cue=" + cueActive + " playback=" + voiceActive);
        updateGain();
    }

    void release() {
        vehicleVoiceActive = false;
        setEnabled(false);
        main.removeCallbacksAndMessages(null);
        gain.release();
    }

    private void updatePlayback(List<AudioPlaybackConfiguration> active) {
        boolean speaking = false;
        if (active != null) for (AudioPlaybackConfiguration player : active) {
            if (player == null) continue;
            AudioAttributes attributes = player.getAudioAttributes();
            if (attributes != null && attributes.getUsage() == AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE
                    && attributes.getContentType() == AudioAttributes.CONTENT_TYPE_SPEECH) {
                speaking = true;
                break;
            }
        }
        if (voiceActive == speaking) return;
        voiceActive = speaking;
        if (!speaking) {
            cueActive = false;
            main.removeCallbacks(endCue);
        }
        updateGain();
    }

    private void updateGain() {
        main.removeCallbacks(finishDucking);
        if (playbackType == 0) gain.setDucked(false);
        else if (vehicleVoiceActive || enabled && (cueActive || voiceActive)) gain.setDucked(true);
        else main.postDelayed(finishDucking, RELEASE_TAIL_MS);
    }

    private void releaseMusicIfQuiet() {
        if (!vehicleVoiceActive && !cueActive && !voiceActive) gain.setDucked(false);
    }
}
