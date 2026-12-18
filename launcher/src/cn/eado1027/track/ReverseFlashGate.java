package cn.eado1027.track;

/** One live shift may reserve one write. There is deliberately no retry queue. */
final class ReverseFlashGate {
    interface Condition { boolean valid(); }
    private static final long COOLDOWN_MS = 30_000L;
    private long epoch, lastWrite = -1;
    private Ticket live;

    synchronized void revoke() { epoch++; live = null; }

    synchronized Ticket begin(long now, boolean enabled, Condition current) {
        if (!enabled || live != null || !current.valid()
                || (lastWrite >= 0 && now - lastWrite < COOLDOWN_MS)) return null;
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
