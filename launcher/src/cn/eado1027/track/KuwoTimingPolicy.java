package cn.eado1027.track;

/** Exact player identity and freshness for read-only playback clock replacement. */
public final class KuwoTimingPolicy {
    public static final long MAX_SAMPLE_AGE_MS = 2500L;
    private KuwoTimingPolicy() { }
    public static final class Identity {
        public final String packageName, id, title, artist, album;
        public Identity(String pkg, String id, String title, String artist, String album) {
            packageName = text(pkg); this.id = text(id); this.title = text(title);
            this.artist = text(artist); this.album = text(album);
        }
    }
    public static boolean same(Identity target, Identity snapshot) {
        return target != null && snapshot != null && !target.packageName.isEmpty()
                && target.packageName.equals(snapshot.packageName) && !target.id.isEmpty() && target.id.equals(snapshot.id)
                && !target.title.isEmpty() && target.title.equals(snapshot.title)
                && target.artist.equals(snapshot.artist) && target.album.equals(snapshot.album);
    }
    public static boolean exactKind(int type, String mode, boolean verified) {
        return verified && (type == 4 && "CHAPTER_RID".equals(mode) || type == 1 && "MUSIC_RID".equals(mode));
    }
    public static boolean fresh(long observed, long now) {
        return observed > 0 && now >= observed && now - observed <= MAX_SAMPLE_AGE_MS;
    }
    public static boolean usableClock(int type, String mode, boolean available, boolean verified,
            long position, long duration, long observed, long now) {
        return available && exactKind(type, mode, verified) && fresh(observed, now)
                && position >= 0 && duration > 0 && position <= duration;
    }
    public static boolean onlineMusic(int type) { return type == 1; }
    private static String text(String value) { return value == null ? "" : value.trim(); }
}
