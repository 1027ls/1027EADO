package cn.eado1027.phone;

/** Cancellation invalidates publication but never permits a second in-flight network job. */
final class CameraPreviewRequest {
    static final class Ticket {
        final String scope;
        final long generation;
        private boolean cancelled;
        Ticket(String scope, long generation) { this.scope = scope; this.generation = generation; }
    }
    private Ticket current, flight;
    synchronized Ticket begin(String scope, long generation) {
        if (flight != null || scope == null || scope.isEmpty()) return null;
        current = flight = new Ticket(scope, generation); return current;
    }
    synchronized void cancel() { if (current != null) current.cancelled = true; }
    synchronized boolean current(Ticket ticket) { return ticket != null && current == ticket && !ticket.cancelled; }
    synchronized void finish(Ticket ticket) { if (flight == ticket) flight = null; }
}
