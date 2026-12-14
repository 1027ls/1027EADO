package cn.eado1027.track;

import java.util.Locale;

/** Exact filename matching within one user-selected directory; no fuzzy guessing. */
public final class LrcFileMatcher {
    private LrcFileMatcher() { }
    public static int score(String filename, String title, String artist) {
        String name = normalize(filename), song = normalize(title), singer = normalize(artist);
        if (!name.endsWith(".lrc") || song.isEmpty()) return 0;
        name = name.substring(0, name.length() - 4);
        if (!singer.isEmpty() && (name.equals(singer + "-" + song) || name.equals(song + "-" + singer))) return 2;
        return name.equals(song) ? 1 : 0;
    }
    private static String normalize(String value) {
        return value == null ? "" : value.toLowerCase(Locale.ROOT).replaceAll("[\\\\/:*?\"<>|]", "")
                .replaceAll("\\s+", "").trim();
    }
}
