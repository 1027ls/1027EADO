package cn.eado1027.track;

public final class MediaControlPolicyTest {
    private static int checks;
    public static void main(String[] args) {
        check(MediaControlPolicy.wanted(85, true, false) == MediaControlPolicy.Command.PLAY, "paused tap requests play");
        check(MediaControlPolicy.wanted(85, true, true) == MediaControlPolicy.Command.PAUSE, "playing tap requests pause");
        check(MediaControlPolicy.wanted(85, false, false) == MediaControlPolicy.Command.PLAY, "cold unknown tap is an explicit play");
        check(MediaControlPolicy.wanted(126, true, true) == MediaControlPolicy.Command.PLAY, "idempotent play remains play");
        check(MediaControlPolicy.wanted(127, true, false) == MediaControlPolicy.Command.PAUSE, "idempotent pause remains pause");
        check(MediaControlPolicy.wanted(24, true, true) == null, "volume is never a player command");
        check(MediaControlPolicy.advertisesToggle(4L), "PLAY without known playback state is actionable");
        check(MediaControlPolicy.advertisesToggle(2L), "PAUSE is actionable");
        check(MediaControlPolicy.advertisesToggle(512L), "PLAY_PAUSE action");
        check(!MediaControlPolicy.advertisesToggle(256L), "seek alone does not advertise toggle");
        check(MediaControlPolicy.hasDirectAction(MediaControlPolicy.Command.PLAY, 4L), "direct play");
        check(!MediaControlPolicy.hasDirectAction(MediaControlPolicy.Command.PLAY, 2L), "no fake advertised play");
        check(MediaControlPolicy.targetKey(MediaControlPolicy.Command.PLAY) == 126, "explicit play fallback never toggles pause");
        check(MediaControlPolicy.targetKey(MediaControlPolicy.Command.PAUSE) == 127, "explicit pause fallback");
        MediaControlPolicy.Pending pending = new MediaControlPolicy.Pending();
        check(!pending.hasPending() && pending.take("music.app", 0) == null, "passive connection never produces play");
        long first = pending.replace("music.app", MediaControlPolicy.Command.PLAY, 100);
        check(pending.isCurrent(first), "queued user request");
        check(pending.take("music.app", 500) == MediaControlPolicy.Command.PLAY, "one queued play survives connection");
        check(pending.take("music.app", 600) == null, "callback cannot dispatch twice");
        pending.replace("music.app", MediaControlPolicy.Command.PLAY, 1000);
        check(pending.take("other.app", 1100) == null, "other player cannot consume request");
        check(pending.take("music.app", 1200) == null, "wrong player invalidates stale request");
        long old = pending.replace("music.app", MediaControlPolicy.Command.PLAY, 2000);
        long latest = pending.replace("music.app", MediaControlPolicy.Command.PAUSE, 2100);
        check(!pending.isCurrent(old) && pending.isCurrent(latest), "new user intent replaces old pending action");
        check(pending.take("music.app", 2200) == MediaControlPolicy.Command.PAUSE, "latest pause is preserved");
        pending.replace("music.app", MediaControlPolicy.Command.PLAY, 3000);
        check(pending.take("music.app", 7001) == null, "late connection cannot start playback");
        pending.replace("music.app", MediaControlPolicy.Command.PLAY, 8000);
        pending.cancel();
        check(pending.take("music.app", 8100) == null, "stop/switch/dispose cancels queued user control");
        pending.replace("music.app", MediaControlPolicy.Command.PLAY, 10000);
        check(pending.take("music.app", 9000) == null, "clock rollback invalidates old command");
        check(MediaControlPolicy.wanted(87, false, false) == MediaControlPolicy.Command.NEXT
                && MediaControlPolicy.wanted(88, false, false) == MediaControlPolicy.Command.PREVIOUS, "skip intent stays explicit");
        check(!MediaControlPolicy.expiredAnchor(360, 202000, 1000, 1f, 10000), "fresh real anchor remains known");
        check(MediaControlPolicy.expiredAnchor(360, 202000, 1000, 1f, 206001), "stale playing past end becomes unknown");
        check(!MediaControlPolicy.expiredAnchor(360, -1, 1000, 1f, 999999), "unknown duration cannot prove stopped");
        check(!MediaControlPolicy.expiredAnchor(360, 202000, 0, 1f, 999999), "missing timestamp cannot prove stopped");
        check(!MediaControlPolicy.expiredAnchor(360, 202000, 1000, 0f, 999999), "paused anchor does not expire as playing");
        check(!MediaControlPolicy.expiredAnchor(360, 202000, 1000, Float.NaN, 999999), "invalid speed never creates false stale evidence");
        check(MediaControlPolicy.mayLaunchTarget(MediaControlPolicy.Command.PLAY), "only explicit play can open the selected app");
        check(!MediaControlPolicy.mayLaunchTarget(MediaControlPolicy.Command.PAUSE)
                && !MediaControlPolicy.mayLaunchTarget(MediaControlPolicy.Command.NEXT), "pause/skip never cold-launch or auto-play");
        pending.replace("music.app", MediaControlPolicy.Command.PLAY, 20000);
        check(pending.peek("music.app", 20300) == MediaControlPolicy.Command.PLAY, "failed connection may inspect without losing play");
        check(pending.peek("music.app", 21200) == MediaControlPolicy.Command.PLAY, "same tap survives one cold reconnect");
        check(pending.remaining("music.app", 21200) == 2800L, "reconnect does not reset original four-second deadline");
        check(pending.peek("other.app", 21200) == null, "handoff is restricted to exact selected app");
        check(pending.take("music.app", 23500) == MediaControlPolicy.Command.PLAY
                && pending.take("music.app", 23501) == null, "cold play is still consumed once");
        pending.replace("music.app", MediaControlPolicy.Command.PLAY, 30000);
        check(pending.peek("music.app", 34001) == null && pending.remaining("music.app", 34001) == 0,
                "returning after deadline cannot trigger delayed playback");
        System.out.println("MediaControlPolicyTest: " + checks + " checks passed");
    }
    private static void check(boolean value, String message) {
        checks++; if (!value) throw new AssertionError(message);
    }
}
