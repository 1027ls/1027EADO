package cn.eado1027.track;

/** A failed request and a revoked vehicle grant have different lifetimes. */
final class ReverseSessionPolicy {
    enum Binding { MATCH, INCOMPLETE, CHANGED }

    static Binding binding(String expected, int count, boolean matched) {
        if (expected == null || expected.isEmpty() || count <= 0) return Binding.INCOMPLETE;
        return matched ? Binding.MATCH : Binding.CHANGED;
    }

    static boolean pauseOnRejection(boolean controlWritten, boolean accessDenied) {
        // Preparing a challenge or fetching a key does not submit the PIN.
        return controlWritten || accessDenied;
    }

    static boolean mayRenew(boolean alreadyRenewed, boolean current, boolean sameNetwork) {
        return !alreadyRenewed && current && sameNetwork;
    }

    static boolean needsRefresh(long now, long expires, boolean forced) {
        return forced || expires <= now + 60_000L;
    }

    private ReverseSessionPolicy() {}
}
