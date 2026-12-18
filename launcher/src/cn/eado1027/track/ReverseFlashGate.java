package cn.eado1027.track;

/** One confirmed action may reserve one write. There is deliberately no retry queue. */
final class ReverseFlashGate {
    interface Condition { boolean valid(); }
    private static final long COOLDOWN_MS = 30_000L;
    private long epoch, lastWrite = -1;
    private Ticket live;

    synchronized void revoke() { epoch++; live = null; }

    synchronized int waitSeconds(long now) {
        if (lastWrite < 0) return 0;
        return (int) ((Math.max(0L, COOLDOWN_MS - (now - lastWrite)) + 999L) / 1000L);
    }

    // A foreground user action on a phone is independent of an OEM gear observation.
    static boolean permitsManual(boolean vehicle, boolean signedIn, boolean automatic,
                                 int index, int count, String pin) {
        return !vehicle && signedIn && !automatic && index >= 0 && index < count
                && pin != null && pin.matches("[0-9]{4,12}");
    }

    synchronized Ticket begin(long now, boolean enabled, Condition current) {
        if (!enabled || live != null || waitSeconds(now) > 0 || !current.valid()) return null;
        live = new Ticket(epoch, current);
        return live;
    }

    final class Ticket {
        private final long version;
        private final Condition current;
        private boolean written;
        private Ticket(long version, Condition current) { this.version = version; this.current = current; }

        boolean valid() {
            synchronized (ReverseFlashGate.this) {
                return live == this && version == epoch && !written && current.valid();
            }
        }

        boolean reserve(long now) {
            synchronized (ReverseFlashGate.this) {
                if (!valid()) return false;
                lastWrite = now;
                written = true;
                return true;
            }
        }

        boolean attempted() { synchronized (ReverseFlashGate.this) { return written; } }

        void finish() {
            synchronized (ReverseFlashGate.this) { if (live == this) live = null; }
        }
    }
}
