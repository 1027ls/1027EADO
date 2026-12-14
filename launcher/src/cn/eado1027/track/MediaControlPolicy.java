package cn.eado1027.track;

/** Targeted, one-shot user control intent; independent from Android framework objects. */
public final class MediaControlPolicy {
    public enum Command { PLAY, PAUSE, PREVIOUS, NEXT }
    private MediaControlPolicy() { }

    public static Command wanted(int keyCode, boolean playingKnown, boolean playing) {
        if (keyCode == 88) return Command.PREVIOUS;
        if (keyCode == 87) return Command.NEXT;
        if (keyCode == 126) return Command.PLAY;
        if (keyCode == 127) return Command.PAUSE;
        if (keyCode == 85) return playingKnown && playing ? Command.PAUSE : Command.PLAY;
        return null;
    }

    public static boolean mayLaunchTarget(Command command) { return command == Command.PLAY; }

    public static int targetKey(Command command) {
        if (command == Command.PREVIOUS) return 88;
        if (command == Command.NEXT) return 87;
        if (command == Command.PAUSE) return 127;
        return 126;
    }

    public static boolean hasDirectAction(Command command, long actions) {
        long action = command == Command.PLAY ? 4L : command == Command.PAUSE ? 2L
                : command == Command.PREVIOUS ? 16L : command == Command.NEXT ? 32L : 0L;
        return action != 0L && (actions & action) != 0L;
    }

    public static boolean advertisesToggle(long actions) { return (actions & (2L | 4L | 512L)) != 0L; }

    /** An unchanged playing anchor cannot establish playback beyond this track's end. */
    public static boolean expiredAnchor(long position, long duration, long updated, float speed, long now) {
        if (position < 0 || duration <= 0 || updated <= 0 || now < updated
                || Float.isNaN(speed) || Float.isInfinite(speed) || speed <= 0f) return false;
        return position + (now - updated) * (double) speed > duration + 3000.0;
    }

    public static final class Pending {
        private String target = "";
        private Command command;
        private long at, version;
        public long replace(String packageName, Command next, long elapsedMillis) {
            version++;
            target = packageName == null ? "" : packageName;
            command = target.isEmpty() ? null : next;
            at = elapsedMillis;
            return version;
        }
        public boolean isCurrent(long request) { return command != null && request == version; }
        public boolean hasPending() { return command != null; }
        public Command peek(String packageName, long elapsedMillis) {
            return command != null && target.equals(packageName) && elapsedMillis >= at
                    && elapsedMillis - at <= 4000L ? command : null;
        }
        public long remaining(String packageName, long elapsedMillis) {
            return peek(packageName, elapsedMillis) == null ? 0L : 4000L - (elapsedMillis - at);
        }
        public Command take(String packageName, long elapsedMillis) {
            Command result = peek(packageName, elapsedMillis);
            cancel(); return result;
        }
        public void cancel() { version++; target = ""; command = null; }
    }
}
