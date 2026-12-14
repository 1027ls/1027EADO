package cn.eado1027.track;

import android.content.Context;
import android.media.AudioManager;
import android.media.ToneGenerator;

/** Short local cue for parsed vehicle events; no remote audio or user data. */
public final class CarEventCue {
    private static ToneGenerator tone;

    public static synchronized void play(Context context, Events.Event event) {
        if (context == null || event == null) return;
        try {
            if (tone == null) tone = new ToneGenerator(AudioManager.STREAM_NOTIFICATION, 72);
            int kind = ToneGenerator.TONE_PROP_BEEP;
            if (Events.G_ENGINE.equals(event.group)) kind = ToneGenerator.TONE_PROP_ACK;
            else if (Events.G_SPEED.equals(event.group)) kind = ToneGenerator.TONE_PROP_NACK;
            tone.startTone(kind, 90);
        } catch (RuntimeException ignored) { }
    }

    public static synchronized void release() {
        if (tone != null) { try { tone.release(); } catch (RuntimeException ignored) { } tone = null; }
    }

    private CarEventCue() { }
}
