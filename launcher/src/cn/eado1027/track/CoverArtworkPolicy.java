package cn.eado1027.track;

/** Identity guard for retaining verified artwork across a player's partial updates. */
public final class CoverArtworkPolicy {
    private CoverArtworkPolicy() { }
    public static final class Track {
        public final String packageName, mediaId, title, artist, album;
        public Track(String packageName, String mediaId, String title, String artist, String album) {
            this.packageName = clean(packageName); this.mediaId = clean(mediaId);
            this.title = clean(title); this.artist = clean(artist); this.album = clean(album);
        }
    }

    public static boolean sameTrack(Track verified, Track current) {
        if (verified == null || current == null || verified.packageName.isEmpty()
                || !verified.packageName.equals(current.packageName)
                || verified.title.isEmpty() || current.title.isEmpty()
                || verified.artist.isEmpty() || current.artist.isEmpty()
                || !verified.title.equals(current.title) || !verified.artist.equals(current.artist)) return false;
        if (!verified.mediaId.isEmpty() && !current.mediaId.isEmpty()) {
            if (!verified.mediaId.equals(current.mediaId)) return false;
            return verified.album.isEmpty() || current.album.isEmpty() || verified.album.equals(current.album);
        }
        // A missing ID is tolerated only with an exact remaining metadata identity.
        // The caller must retain the original verified Track, not replace its known
        // ID with this less complete update.
        return verified.album.equals(current.album);
    }

    /** Remote artwork requires an exact nonempty ID and text identity, not partial-update tolerance. */
    public static boolean matchesLookup(Track current, String packageName, String mediaId, String title, String artist) {
        return current != null && !current.packageName.isEmpty() && current.packageName.equals(clean(packageName))
                && !current.mediaId.isEmpty() && current.mediaId.equals(clean(mediaId))
                && !current.title.isEmpty() && current.title.equals(clean(title))
                && !current.artist.isEmpty() && current.artist.equals(clean(artist));
    }

    public static Track retainKnownFields(Track verified, Track current) {
        if (!sameTrack(verified, current)) return current;
        return new Track(current.packageName,
                current.mediaId.isEmpty() ? verified.mediaId : current.mediaId,
                current.title, current.artist,
                current.album.isEmpty() ? verified.album : current.album);
    }

    /** At most two automatic retries after the initial attempt, scoped to one exact track. */
    public static final class RetryBudget {
        private String track = "";
        private int retries;
        private long generation;
        public void bind(String key) {
            key = clean(key);
            if (!track.equals(key)) { track = key; retries = 0; generation++; }
        }
        public boolean isTrack(String key) { return !track.isEmpty() && track.equals(key); }
        public long token() { return generation; }
        public boolean current(String key, long token) { return isTrack(key) && generation == token; }
        public long nextDelay() { return track.isEmpty() || retries >= 2 ? -1L : retries == 0 ? 2000L : 5000L; }
        public boolean claim(String key, long token) {
            if (!current(key, token) || nextDelay() < 0) return false;
            retries++; return true;
        }
        public void cancel() { track = ""; retries = 0; generation++; }
    }

    private static String clean(String value) { return value == null ? "" : value.trim(); }
}
