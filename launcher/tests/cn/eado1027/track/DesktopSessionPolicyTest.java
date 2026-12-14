package cn.eado1027.track;

public final class DesktopSessionPolicyTest {
    public static void main(String[] args) {
        DesktopSessionPolicy p = new DesktopSessionPolicy();
        check(!p.isActive());
        long old = p.begin();
        check(p.isActive());
        check(p.end(old));
        check(!p.isActive());
        long current = p.begin();
        check(current != old && p.isActive());
        // Regression: an older Activity's late onDestroy must not stop a reopened home.
        check(!p.end(old));
        check(p.isActive());
        check(p.end(current));
        check(!p.end(current));
        check(!p.isActive());
        long replacement = p.begin();
        long newest = p.begin();
        // Configuration/replacement callbacks can also overlap without an explicit exit.
        check(!p.end(replacement));
        check(p.isActive());
        check(p.end(newest));
        check(!p.isActive());
        System.out.println("DesktopSessionPolicyTest: 14 ownership and close/reopen checks passed");
    }
    private static void check(boolean result) { if (!result) throw new AssertionError(); }
}
