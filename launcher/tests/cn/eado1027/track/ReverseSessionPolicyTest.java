package cn.eado1027.track;

import static cn.eado1027.track.ReverseSessionPolicy.*;
import static cn.eado1027.track.ReverseSessionPolicy.Binding.*;

public final class ReverseSessionPolicyTest {
    private static void check(boolean ok) {
        if (!ok) throw new AssertionError();
    }

    public static void main(String[] args) {
        check(binding("vehicle-a", 0, false) == INCOMPLETE);
        check(binding(null, 1, true) == INCOMPLETE);
        check(binding("", 1, false) == INCOMPLETE);
        check(binding("vehicle-a", 1, false) == CHANGED);
        check(binding("vehicle-a", 2, true) == MATCH);
        check(!pauseOnRejection(false, false));
        check(pauseOnRejection(true, false));
        check(pauseOnRejection(false, true));
        check(pauseOnRejection(true, true));
        check(mayRenew(false, true, true));
        check(!mayRenew(true, true, true));
        check(!mayRenew(false, false, true));
        check(!mayRenew(false, true, false));
        check(!needsRefresh(10, 60011, false));
        check(needsRefresh(10, 60010, false));
        check(needsRefresh(10, 60011, true));
        check(needsRefresh(10, 0, false));
        System.out.println("ReverseSessionPolicy: 17 binding, pause, network and expiry checks passed");
    }
}
