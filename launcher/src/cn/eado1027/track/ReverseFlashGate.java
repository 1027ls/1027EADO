package cn.eado1027.track;

/** One confirmed action may reserve one write. There is deliberately no retry queue. */
final class ReverseFlashGate {
    interface Condition { boolean valid(); }
    static final int COOLDOWN_SECONDS = 5;
    private static final long COOLDOWN_MS = COOLDOWN_SECONDS * 1000L;
    private long epoch, lastWrite = -1;
    private Ticket live;

    synchronized void revoke() { epoch++; live = null; }

    synchronized int waitSeconds(long now) {
        if (lastWrite < 0) return 0;
        return (int) ((Math.max(0L, COOLDOWN_MS - (now - lastWrite)) + 999L) / 1000L);
    }

    /** Local authorization is scoped to a bound vehicle. Pausing must not erase consent. */
    static boolean hasGrant(boolean signedIn, int boundIndex, String pin) {
        return signedIn && boundIndex >= 0 && pin != null && pin.matches("[0-9]{4,12}");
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
