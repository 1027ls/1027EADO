package cn.eado1027.track;

/** Absolute per-utterance levels. Never scale a previous playback or a shared stream. */
final class VoiceVolume {
    static final int NORMAL = 5, DEFAULT = 8, MAX = 9;
    private VoiceVolume() {}

    static int phone(int level) { return Math.max(1, Math.min(NORMAL, level)); }
    static int vehicle(int level) { return Math.max(1, Math.min(MAX, level)); }
    static int upgrade(int old) { return old == NORMAL ? DEFAULT : vehicle(old); }

    static String tagged(String phrase, int level) {
        // Set the level on every request, even after cancellation. Restore the
        // synthesizer's neutral level after the phrase for other clients.
        return "[v" + vehicle(level) + "]" + phrase + "[v5]";
    }

    // AudioTrack gain tops out at 1. For native TTS fallback, boost only this
    // fresh PCM16LE clip, within its peak headroom. Never clip or attenuate it.
    static float recordingGain(byte[] pcm, int level) {
        level = vehicle(level);
        if (level <= NORMAL) return level / (float) NORMAL;
        int peak = 0;
        for (int i = 0; i + 1 < pcm.length; i += 2)
            peak = Math.max(peak, Math.abs(sample(pcm, i)));
        if (peak == 0 || peak >= 32767) return 1f;
        float gain = Math.min(level / (float) NORMAL, 32767f / peak);
        for (int i = 0; i + 1 < pcm.length; i += 2) {
            int value = Math.round(sample(pcm, i) * gain);
            pcm[i] = (byte) value;
            pcm[i + 1] = (byte) (value >> 8);
        }
        return 1f;
    }

    private static int sample(byte[] pcm, int i) {
        return (pcm[i] & 255) | (pcm[i + 1] << 8);
    }
}
