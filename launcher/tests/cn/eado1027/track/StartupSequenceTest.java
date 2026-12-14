package cn.eado1027.track;

import java.util.ArrayList;
import java.util.List;
import java.util.PriorityQueue;

/** Standalone behavioral checks: javac + java, no Android or test dependency. */
public final class StartupSequenceTest {
    private static int checks;
    private static final StartupSequence.Config CONFIG =
            new StartupSequence.Config("amap", "music");

    public static void main(String[] args) {
        timingAndSeparateReturnTurn();
        missingAppsAreSkipped();
        failedMusicReturnsPromptly();
        waitingHomeRetainsDelayAfterRecreation();
        floatingBallCancellationPreventsReturnHome();
        emptyAppsDoNotLaunch();
        returnHomeDoesNotRestart();
        recreatePreservesRemainingDelay();
        recoverClaimsDoesNotRepeatEffects();
        blockedBackgroundLaunchWaitsForAnEvent();
        hostBlockedResultDoesNotAdvance();
        initialLockedOrHiddenDoesNotBeginCountdown();
        cancellationInvalidatesStaleCallbacks();
        launchExceptionStillAdvancesOnce();
        changedAppsCancelTheOldPlan();
        storageFailurePreventsExternalEffects();
        oldContextExpiresInsteadOfStealingFocus();
        elapsedClockResetDoesNotReplay();
        lifecycleCallbackInsideLaunchIsSafe();
        newRunKeyExplicitlyRestarts();
        vehicleWakeStartsCompanionAppsOnce();
        System.out.println("StartupSequenceTest passed: " + checks + " checks");
    }

    private static void timingAndSeparateReturnTurn() {
        Fixture f = new Fixture();
        f.start();
        f.advanceTo(999);
        equal(0, f.calls.size(), "nothing before first second");
        f.runNext();
        equal("MAP:amap@1000", f.calls.get(0), "map at first second");
        f.advanceTo(1999);
        equal(1, f.calls.size(), "full second between apps");
        f.runNext();
        equal("MUSIC:music@2000", f.calls.get(1), "music at second second");
        equal(2, f.calls.size(), "return must not be inline in music callback");
        equal(StartupSequence.Phase.WAITING_HOME, f.sequence.snapshot().phase,
                "home has its own queued turn");
        f.advanceTo(2999);
        equal(2, f.calls.size(), "dispatched music gets its full second to start");
        f.runNext();
        equal("HOME:@3000", f.calls.get(2), "return a full second after music");
        equal(StartupSequence.Phase.COMPLETED, f.sequence.snapshot().phase, "done");
    }

    private static void missingAppsAreSkipped() {
        Fixture f = new Fixture();
        f.mapResult = StartupSequence.LaunchResult.NOT_FOUND;
        f.start();
        f.advanceTo(3000);
        equal(3, f.calls.size(), "missing map does not strand music/home");
        equal("MUSIC:music@2000", f.calls.get(1), "missing map keeps timing");
        Fixture music = new Fixture();
        music.musicResult = StartupSequence.LaunchResult.NOT_FOUND;
        music.start();
        music.advanceTo(2000);
        equal("HOME:@2000", music.calls.get(2), "missing music returns home");
    }

    private static void failedMusicReturnsPromptly() {
        Fixture failure = new Fixture();
        failure.musicResult = StartupSequence.LaunchResult.FAILED;
        failure.start(); failure.advanceTo(2000);
        equal("HOME:@2000", failure.calls.get(2), "failed music does not add a startup wait");
        Fixture exception = new Fixture();
        exception.throwMusic = true;
        exception.start(); exception.advanceTo(2000);
        equal("HOME:@2000", exception.calls.get(2), "throwing music returns promptly too");
    }

    private static void waitingHomeRetainsDelayAfterRecreation() {
        Fixture f = new Fixture();
        f.start(); f.advanceTo(2200);
        equal(StartupSequence.Phase.WAITING_HOME, f.saved.phase, "home wait is persisted");
        equal(3000L, f.saved.dueAtElapsedMillis, "home deadline persisted after actual dispatch");
        f.recreate(); f.start(); f.advanceTo(2999);
        equal(2, f.calls.size(), "reconstruction keeps remaining music startup time");
        f.advanceTo(3000);
        equal("HOME:@3000", f.calls.get(2), "reconstruction returns at original deadline");
    }

    private static void floatingBallCancellationPreventsReturnHome() {
        for (long tapAt : new long[]{2000L, 2999L}) {
            Fixture f = new Fixture();
            f.start(); f.advanceTo(tapAt);
            equal(StartupSequence.Phase.WAITING_HOME, f.sequence.snapshot().phase, "ball tap can cancel waiting-home phase");
            f.sequence.cancel("floating ball user action");
            f.runCancelledCallbacks = true;
            f.sequence.onConditionsChanged();
            f.sequence.startIfNeeded("boot", CONFIG);
            f.advanceTo(10000);
            equal(2, f.calls.size(), "stale home timer cannot steal focus after ball cancellation");
            equal(StartupSequence.Phase.CANCELLED, f.sequence.snapshot().phase, "ball cancellation remains terminal");
            truth(!f.visible, "cancel does not bring desktop over user's current app");
        }
    }

    private static void emptyAppsDoNotLaunch() {
        Fixture f = new Fixture();
        f.sequence.startIfNeeded("boot", new StartupSequence.Config("", null));
        f.advanceTo(2000);
        equal(0, f.calls.size(), "blank targets never reach launch host");
        equal(StartupSequence.Phase.COMPLETED, f.sequence.snapshot().phase,
                "already-visible home completes without starting itself");
    }

    private static void returnHomeDoesNotRestart() {
        Fixture f = new Fixture();
        f.start();
        f.advanceTo(3000);
        f.sequence.startIfNeeded("boot", CONFIG);
        f.sequence.onConditionsChanged();
        f.advanceTo(10000);
        equal(3, f.calls.size(), "onResume does not loop");
        f.recreate();
        f.start();
        f.advanceTo(12000);
        equal(3, f.calls.size(), "process recreation keeps completed run");
    }

    private static void recreatePreservesRemainingDelay() {
        Fixture f = new Fixture();
        f.start();
        f.advanceTo(400);
        f.recreate();
        f.start();
        f.advanceTo(999);
        equal(0, f.calls.size(), "recreated page preserves pending deadline");
        f.advanceTo(1200);
        equal(1, f.calls.size(), "map launched exactly once");
        f.recreate();
        f.start();
        f.advanceTo(1999);
        equal(1, f.calls.size(), "music deadline survives process recreation");
        f.advanceTo(2000);
        equal(2, f.calls.size(), "remaining music resumes without map repeat");
        f.advanceTo(3000);
        equal(3, f.calls.size(), "return follows dispatched music's remaining second");
    }

    private static void recoverClaimsDoesNotRepeatEffects() {
        Fixture map = new Fixture();
        map.now = 1500;
        map.saved = snapshot(StartupSequence.Phase.MAP_CLAIMED, 2000, 0, 1000);
        map.recreate();
        map.start();
        map.advanceTo(2000);
        equal("MUSIC:music@2000", map.calls.get(0), "claimed map is not retried");
        Fixture music = new Fixture();
        music.now = 2200;
        music.visible = false;
        music.saved = snapshot(StartupSequence.Phase.MUSIC_CLAIMED, 2000, 0, 2000);
        music.recreate();
        music.start();
        music.runNext();
        equal("HOME:@2200", music.calls.get(0), "claimed music only returns home");
        Fixture home = new Fixture();
        home.now = 2300;
        home.saved = snapshot(StartupSequence.Phase.HOME_CLAIMED, 2000, 0, 2000);
        home.recreate();
        home.start();
        equal(0, home.calls.size(), "claimed home never replays");
        equal(StartupSequence.Phase.COMPLETED, home.sequence.snapshot().phase,
                "claimed return is terminal on recovery");
    }

    private static void blockedBackgroundLaunchWaitsForAnEvent() {
        Fixture f = new Fixture();
        f.start();
        f.advanceTo(1000);
        f.gate = false;
        f.advanceTo(2000);
        equal(1, f.calls.size(), "no permission means no music side effect");
        truth(f.sequence.snapshot().blocked, "blocked state is retained");
        equal(0, f.activeCallbacks(), "no repeated permission polling");
        f.advanceTo(2500);
        f.gate = true;
        f.sequence.onConditionsChanged();
        f.advanceTo(2500);
        equal("MUSIC:music@2500", f.calls.get(1), "real event resumes blocked step");
        equal(2, f.calls.size(), "resumed music also receives startup delay");
        f.advanceTo(3500);
        equal(3, f.calls.size(), "then returns once");
    }

    private static void hostBlockedResultDoesNotAdvance() {
        Fixture f = new Fixture();
        f.musicResult = StartupSequence.LaunchResult.BLOCKED;
        f.start();
        f.advanceTo(2000);
        equal(StartupSequence.Phase.WAITING_MUSIC, f.sequence.snapshot().phase,
                "known undispatched request keeps its step");
        equal(2, f.calls.size(), "blocked music does not issue return");
        f.musicResult = StartupSequence.LaunchResult.DISPATCHED;
        f.sequence.onConditionsChanged();
        f.advanceTo(2000);
        equal(3, f.calls.size(), "event retries only known-undispatched music step");
        f.advanceTo(3000);
        equal(4, f.calls.size(), "successful retry returns once after delay");
        equal("HOME:@3000", f.calls.get(3), "retry then delayed home");
    }

    private static void initialLockedOrHiddenDoesNotBeginCountdown() {
        Fixture f = new Fixture();
        f.interactive = false;
        f.visible = false;
        f.start();
        f.advanceTo(50000);
        equal(-1L, f.sequence.snapshot().startedAtElapsedMillis,
                "locked boot does not begin a stale thirty-second context");
        f.interactive = true;
        f.sequence.onConditionsChanged();
        f.advanceTo(51000);
        equal(0, f.calls.size(), "unlocked background does not start map");
        f.visible = true;
        f.sequence.onConditionsChanged();
        f.advanceTo(51999);
        equal(0, f.calls.size(), "first second starts when home actually visible");
        f.advanceTo(52000);
        equal("MAP:amap@52000", f.calls.get(0), "unlocked desktop starts fixed flow");
    }

    private static void cancellationInvalidatesStaleCallbacks() {
        Fixture f = new Fixture();
        f.start();
        f.sequence.cancel("user stopped");
        f.runCancelledCallbacks = true;
        f.advanceTo(2000);
        equal(0, f.calls.size(), "a cancelled scheduler callback cannot launch");
        equal(StartupSequence.Phase.CANCELLED, f.sequence.snapshot().phase, "cancelled");
    }

    private static void launchExceptionStillAdvancesOnce() {
        Fixture f = new Fixture();
        f.throwMap = true;
        f.start();
        f.advanceTo(3000);
        equal(3, f.calls.size(), "failed app does not prevent next app and home");
        equal("MUSIC:music@2000", f.calls.get(1), "failure maintains fixed order");
    }

    private static void changedAppsCancelTheOldPlan() {
        Fixture f = new Fixture();
        f.start();
        f.sequence.onConfigurationChanged(new StartupSequence.Config("amap", "other"));
        f.advanceTo(2000);
        equal(0, f.calls.size(), "old configured package is never launched");
        f.sequence.startIfNeeded("boot", new StartupSequence.Config("amap", "other"));
        f.advanceTo(3000);
        equal(0, f.calls.size(), "settings update does not silently restart terminal run");
        Fixture restore = new Fixture();
        restore.start();
        restore.recreate();
        restore.sequence.startIfNeeded("boot", new StartupSequence.Config("amap", "other"));
        restore.advanceTo(2000);
        equal(StartupSequence.Phase.CANCELLED, restore.sequence.snapshot().phase,
                "reconstruction checks fresh config against persisted plan");
    }

    private static void storageFailurePreventsExternalEffects() {
        Fixture f = new Fixture();
        f.failSavePhase = StartupSequence.Phase.MAP_CLAIMED;
        f.start();
        f.advanceTo(2000);
        equal(0, f.calls.size(), "claim must be durable before opening external app");
        equal(StartupSequence.Phase.CANCELLED, f.sequence.snapshot().phase,
                "storage failure cancels in memory");
    }

    private static void oldContextExpiresInsteadOfStealingFocus() {
        Fixture f = new Fixture();
        f.start();
        f.advanceTo(1000);
        f.interactive = false;
        f.sequence.onConditionsChanged();
        f.advanceTo(40000);
        f.interactive = true;
        f.sequence.onConditionsChanged();
        equal(1, f.calls.size(), "late unlock does not reopen music over other apps");
        equal(StartupSequence.Phase.CANCELLED, f.sequence.snapshot().phase, "expired");
    }

    private static void elapsedClockResetDoesNotReplay() {
        Fixture f = new Fixture();
        f.saved = snapshot(StartupSequence.Phase.MAP_CLAIMED, 9000, 7000, 8000);
        f.now = 100;
        f.recreate();
        f.start();
        equal(StartupSequence.Phase.CANCELLED, f.sequence.snapshot().phase,
                "a stale same-key claimed step must not mask monotonic clock reset");
        equal(0, f.calls.size(), "clock reset causes no effects");
    }

    private static void lifecycleCallbackInsideLaunchIsSafe() {
        Fixture f = new Fixture();
        f.notifyInsideLaunch = true;
        f.restartInsideLaunch = true;
        f.start();
        f.advanceTo(3000);
        equal(3, f.calls.size(), "onPause during startActivity cannot duplicate steps");
        equal(StartupSequence.Phase.COMPLETED, f.sequence.snapshot().phase, "reentrant lifecycle done");
    }

    private static void newRunKeyExplicitlyRestarts() {
        Fixture f = new Fixture();
        f.start();
        f.advanceTo(3000);
        f.sequence.startIfNeeded("manual-retry", new StartupSequence.Config("amap2", "music2"));
        f.advanceTo(6000);
        equal(6, f.calls.size(), "explicit new key runs exactly one additional flow");
        equal("MAP:amap2@4000", f.calls.get(3), "fresh targets next manual cycle");
    }

    private static void vehicleWakeStartsCompanionAppsOnce() {
        Fixture f = new Fixture();
        f.start();
        f.advanceTo(3000);
        DesktopWakePolicy wake = new DesktopWakePolicy();
        wake.screenOff(4000, true);
        f.advanceTo(7000);
        equal(true, wake.takeWake(7000, true, true), "one wake arms the startup");
        wake.awaitHome();
        equal(false, wake.takeHomeConfirmation(false), "welcome screen holds the startup");
        if (wake.takeHomeConfirmation(true)) f.sequence.startIfNeeded("boot:wake", CONFIG);
        f.advanceTo(10000);
        equal("MAP:amap@8000", f.calls.get(3), "map starts after Home regains focus");
        equal("MUSIC:music@9000", f.calls.get(4), "music follows map");
        equal("HOME:@10000", f.calls.get(5), "desktop follows music");
        equal(false, wake.takeWake(10001, true, true), "duplicate screen-on has no sleep to consume");
        equal(false, wake.takeHomeConfirmation(true), "returning from the apps does not repeat startup");
        f.sequence.startIfNeeded("boot:wake", CONFIG);
        f.advanceTo(14000);
        equal(6, f.calls.size(), "same wake keeps already-completed app launches");
    }

    private static StartupSequence.Snapshot snapshot(StartupSequence.Phase phase,
            long due, long started, long last) {
        return new StartupSequence.Snapshot("boot", CONFIG, phase, due, started,
                last, false, "retained");
    }

    private static void truth(boolean value, String message) {
        checks++;
        if (!value) throw new AssertionError(message);
    }

    private static void equal(Object expected, Object actual, String message) {
        checks++;
        if (!expected.equals(actual)) {
            throw new AssertionError(message + ": expected=" + expected + " actual=" + actual);
        }
    }

    private static final class Event implements Comparable<Event>, StartupSequence.Cancellable {
        final long when;
        final int order;
        final Runnable callback;
        boolean cancelled;
        Event(long when, int order, Runnable callback) {
            this.when = when; this.order = order; this.callback = callback;
        }
        @Override public int compareTo(Event other) {
            if (when < other.when) return -1;
            if (when > other.when) return 1;
            return order < other.order ? -1 : order == other.order ? 0 : 1;
        }
        @Override public void cancel() { cancelled = true; }
    }

    private static final class Fixture implements StartupSequence.Clock,
            StartupSequence.Scheduler, StartupSequence.Host, StartupSequence.Store {
        long now;
        int order;
        boolean interactive = true;
        boolean visible = true;
        boolean gate = true;
        boolean throwMap;
        boolean throwMusic;
        boolean notifyInsideLaunch;
        boolean restartInsideLaunch;
        boolean runCancelledCallbacks;
        StartupSequence.LaunchResult mapResult = StartupSequence.LaunchResult.DISPATCHED;
        StartupSequence.LaunchResult musicResult = StartupSequence.LaunchResult.DISPATCHED;
        StartupSequence.Phase failSavePhase;
        StartupSequence.Snapshot saved;
        StartupSequence sequence;
        final PriorityQueue<Event> events = new PriorityQueue<Event>();
        final List<String> calls = new ArrayList<String>();
        Fixture() { recreate(); }
        void recreate() {
            if (sequence != null) sequence.dispose();
            sequence = new StartupSequence(this, this, this, this);
        }
        void start() { sequence.startIfNeeded("boot", CONFIG); }
        @Override public long elapsedRealtime() { return now; }
        @Override public StartupSequence.Cancellable schedule(Runnable callback, long delay) {
            Event event = new Event(now + delay, order++, callback);
            events.add(event);
            return event;
        }
        @Override public boolean isInteractiveAndUnlocked() { return interactive; }
        @Override public boolean isDesktopVisible() { return visible; }
        @Override public boolean canLaunch(StartupSequence.Step step) { return gate; }
        @Override public StartupSequence.LaunchResult launch(StartupSequence.Step step, String pkg) {
            calls.add(step + ":" + pkg + "@" + now);
            if (step == StartupSequence.Step.HOME) visible = true;
            else visible = false;
            if (notifyInsideLaunch) sequence.onConditionsChanged();
            if (restartInsideLaunch) sequence.startIfNeeded("boot", CONFIG);
            if ((throwMap && step == StartupSequence.Step.MAP)
                    || (throwMusic && step == StartupSequence.Step.MUSIC)) throw new IllegalStateException("unavailable");
            return step == StartupSequence.Step.MAP ? mapResult
                    : step == StartupSequence.Step.MUSIC ? musicResult
                    : StartupSequence.LaunchResult.DISPATCHED;
        }
        @Override public void onStateChanged(StartupSequence.Snapshot value) { }
        @Override public StartupSequence.Snapshot load() { return saved; }
        @Override public void save(StartupSequence.Snapshot value) {
            if (value.phase == failSavePhase) throw new IllegalStateException("storage unavailable");
            saved = value;
        }
        void advanceTo(long target) {
            if (target < now) throw new IllegalArgumentException("time moves backwards");
            while (!events.isEmpty()) {
                if (events.peek().cancelled && !runCancelledCallbacks) {
                    events.poll();
                    continue;
                }
                if (events.peek().when > target) break;
                runNext();
            }
            now = target;
        }
        void runNext() {
            Event event;
            do {
                event = events.poll();
                if (event == null) throw new AssertionError("No queued event");
            } while (event.cancelled && !runCancelledCallbacks);
            now = Math.max(now, event.when);
            event.callback.run();
        }
        int activeCallbacks() {
            int count = 0;
            for (Event event : events) if (!event.cancelled) count++;
            return count;
        }
    }
}
