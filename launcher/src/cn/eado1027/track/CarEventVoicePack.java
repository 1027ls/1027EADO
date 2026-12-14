package cn.eado1027.track;

import android.content.Context;

enum CarEventVoicePack {
    WARM("warm", "婷婷女声", "warm/");

    static final String PREFERENCE = "car-event-voice-pack";
    final String key;
    final String label;
    private final String subdirectory;

    CarEventVoicePack(String key, String label, String subdirectory) {
        this.key = key;
        this.label = label;
        this.subdirectory = subdirectory;
    }

    static CarEventVoicePack selected(Context context) {
        String key = LauncherPreferences.prefs(context).getString(PREFERENCE, WARM.key);
        for (CarEventVoicePack pack : values()) {
            if (pack.key.equals(key)) return pack;
        }
        return WARM;
    }

    String assetPath(String relativeName) {
        return "car-event-voice/" + subdirectory + relativeName;
    }
}
