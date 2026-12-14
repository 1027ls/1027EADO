package cn.eado1027.track;

import android.content.Context;
import android.content.SharedPreferences;
import java.util.Locale;

/** One lyric color shared by the desktop strip and full player; theme changes never replace a manual color. */
public final class LyricsColorPreferences {
    public static final String PREFS_NAME = "player-display-v1";
    public static final String KEY_COLOR = "lyric-font-color";
    public static final String FOLLOW_THEME = "theme";
    private LyricsColorPreferences() { }
    public static SharedPreferences prefs(Context context) { return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE); }
    public static String getColor(Context context) { return normalize(prefs(context).getString(KEY_COLOR, FOLLOW_THEME)); }
    public static boolean isTheme(Context context) { return FOLLOW_THEME.equals(getColor(context)); }
    public static boolean setColor(Context context, String value) {
        String next = normalize(value);
        if (!FOLLOW_THEME.equalsIgnoreCase(value == null ? "" : value.trim()) && FOLLOW_THEME.equals(next)) return false;
        prefs(context).edit().putString(KEY_COLOR, next).apply(); return true;
    }
    public static String normalize(String value) {
        if (value == null || FOLLOW_THEME.equalsIgnoreCase(value.trim())) return FOLLOW_THEME;
        String color = value.trim(); if (color.matches("[0-9A-Fa-f]{6}")) color = "#" + color;
        return color.matches("#[0-9A-Fa-f]{6}") ? color.toUpperCase(Locale.US) : FOLLOW_THEME;
    }
    public static int activeColor(Context context, boolean night) {
        String value = getColor(context);
        return FOLLOW_THEME.equals(value) ? CockpitTheme.accent(night) : (int)(0xFF000000L | Long.parseLong(value.substring(1), 16));
    }
    public static int foregroundColor(Context context, boolean night) {
        return isTheme(context) ? CockpitTheme.foreground(night) : activeColor(context, night);
    }
    public static int inactiveColor(Context context, boolean night) {
        return isTheme(context) ? CockpitTheme.secondary(night) : soften(activeColor(context, night), night, .29f);
    }
    public static int distantColor(Context context, boolean night) {
        return isTheme(context) ? (night ? 0xFF687993 : 0xFF92A2B8) : soften(activeColor(context, night), night, .49f);
    }
    private static int soften(int color, boolean night, float amount) {
        int background = night ? 0xFF1C2736 : 0xFFF7FAFF;
        int red = Math.round(((color >> 16) & 255) * (1 - amount) + ((background >> 16) & 255) * amount);
        int green = Math.round(((color >> 8) & 255) * (1 - amount) + ((background >> 8) & 255) * amount);
        int blue = Math.round((color & 255) * (1 - amount) + (background & 255) * amount);
        return 0xFF000000 | red << 16 | green << 8 | blue;
    }
}
