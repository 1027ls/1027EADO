package cn.eado1027.track;

/** Session ownership survives late destruction callbacks from an older desktop. */
final class DesktopSessionPolicy {
    private long generation;
    private boolean active;
    long begin() { generation++; active = true; return generation; }
    boolean end(long owner) {
        if (!active || owner != generation) return false;
        active = false;
        return true;
    }
    long current() { return generation; }
    boolean isActive() { return active; }
}
