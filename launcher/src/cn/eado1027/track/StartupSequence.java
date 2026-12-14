package cn.eado1027.track;

/**
 * Fixed, persisted startup sequence. All methods and scheduler callbacks must run
 * on the same thread. This class has no Android dependency and grants no launch
 * permission: Host must enforce the current platform and device restrictions.
 */
public final class StartupSequence {
    public static final long APP_DELAY_MILLIS = 1000L;
    public static final long MAX_RUN_AGE_MILLIS = 30000L;
    private static final long HOME_CONFIRM_RETRY_MILLIS = 700L;
    private static final int MAX_HOME_CONFIRM_ATTEMPTS = 6;

    public enum Step { MAP, MUSIC, HOME }
    public enum Phase {
        WAITING_MAP, MAP_CLAIMED, WAITING_MUSIC, MUSIC_CLAIMED,
        WAITING_HOME, HOME_CLAIMED, COMPLETED, CANCELLED
    }
    public enum LaunchResult { DISPATCHED, NOT_FOUND, BLOCKED, FAILED }

    public interface Clock { long elapsedRealtime(); }
    public interface Cancellable { void cancel(); }
    public interface Scheduler {
        /** Enqueue on the owning thread; even delay 0 must not execute inline. */
        Cancellable schedule(Runnable callback, long delayMillis);
    }
    public interface Store {
        Snapshot load();
        /** Must durably finish before returning, or throw on failure. */
        void save(Snapshot value);
    }
    public interface Host {
        boolean isInteractiveAndUnlocked();
        boolean isDesktopVisible();
        /** Check current visibility / granted exception, not merely target SDK. */
        boolean canLaunch(Step step);
        /**
         * HOME receives an empty package name and must target this desktop
         * explicitly. DISPATCHED means a request was submitted, not that Android
         * or a vendor ROM necessarily displayed the target activity.
         * BLOCKED is only for a request known NOT to have been submitted.
         */
        LaunchResult launch(Step step, String packageName);
        void onStateChanged(Snapshot value);
    }

    public static final class Config {
        public final String mapPackage;
        public final String musicPackage;

        public Config(String mapPackage, String musicPackage) {
            this.mapPackage = clean(mapPackage);
            this.musicPackage = clean(musicPackage);
        }

        @Override public boolean equals(Object other) {
            if (!(other instanceof Config)) return false;
            Config value = (Config) other;
            return mapPackage.equals(value.mapPackage)
                    && musicPackage.equals(value.musicPackage);
        }

        @Override public int hashCode() {
            return 31 * mapPackage.hashCode() + musicPackage.hashCode();
        }
    }

    /** Persist every field together. Negative times mean the desktop has not begun. */
    public static final class Snapshot {
        public final String runKey;
        public final Config config;
        public final Phase phase;
        public final long dueAtElapsedMillis;
        public final long startedAtElapsedMillis;
        public final long lastObservedElapsedMillis;
        public final boolean blocked;
        public final String message;

        public Snapshot(String runKey, Config config, Phase phase,
                long dueAtElapsedMillis, long startedAtElapsedMillis,
                long lastObservedElapsedMillis, boolean blocked, String message) {
            if (clean(runKey).length() == 0 || config == null || phase == null) {
                throw new IllegalArgumentException("Invalid startup snapshot");
            }
            this.runKey = runKey;
            this.config = config;
            this.phase = phase;
            this.dueAtElapsedMillis = dueAtElapsedMillis;
            this.startedAtElapsedMillis = startedAtElapsedMillis;
            this.lastObservedElapsedMillis = lastObservedElapsedMillis;
            this.blocked = blocked;
            this.message = clean(message);
        }

        public boolean isTerminal() {
            return phase == Phase.COMPLETED || phase == Phase.CANCELLED;
        }
    }

    private final Clock clock;
    private final Scheduler scheduler;
    private final Host host;
    private final Store store;
    private Snapshot state;
    private Cancellable pending;
    private long generation;
    private boolean disposed;
    private boolean storageFailed;
    private boolean performingLaunch;
    private boolean conditionsChangedDuringLaunch;
    private int homeConfirmAttempts;

    public StartupSequence(Clock clock, Scheduler scheduler, Host host, Store store) {
        if (clock == null || scheduler == null || host == null || store == null) {
            throw new IllegalArgumentException("Startup dependencies are required");
        }
        this.clock = clock;
        this.scheduler = scheduler;
        this.host = host;
        this.store = store;
        try {
            state = store.load();
        } catch (RuntimeException failure) {
            storageFailed = true;
        }
    }

    /** Same runKey is idempotent, including after return-home and process restart. */
    public void startIfNeeded(String runKey, Config config) {
        if (disposed) return;
        if (clean(runKey).length() == 0 || config == null) {
            throw new IllegalArgumentException("runKey and config are required");
        }
        if (performingLaunch) {
            if (state != null && state.runKey.equals(runKey) && state.config.equals(config)) {
                conditionsChangedDuringLaunch = true;
                return;
            }
            throw new IllegalStateException("Do not start a new run inside launch()");
        }
        long now = clock.elapsedRealtime();
        if (storageFailed) {
            state = new Snapshot(runKey, config, Phase.CANCELLED, -1, -1,
                    now, false, "启动状态保存不可用，未自动打开应用");
            notifyHost();
            return;
        }
        if (state != null && state.runKey.equals(runKey)) {
            if (state.isTerminal()) {
                notifyHost();
                return;
            }
            if (!state.config.equals(config)) {
                cancel("默认应用已更改，本次启动流程已停止");
                return;
            }
            if (now < state.lastObservedElapsedMillis) {
                cancel("设备启动周期已变化，等待新的启动标识");
                return;
            }
            clearPending();
            Phase recoveredPhase = state.phase;
            recoverClaimedStep(now);
            if (recoveredPhase == Phase.MUSIC_CLAIMED) {
                schedule(0L);
                return;
            }
            pump();
            return;
        }
        clearPending();
        if (persist(new Snapshot(runKey, config, Phase.WAITING_MAP,
                -1, -1, now, false, "等待桌面显示"))) {
            pump();
        }
    }

    /** Call on visibility/unlock/permission changes; no polling or new run key. */
    public void onConditionsChanged() {
        if (disposed || state == null || state.isTerminal()) return;
        if (performingLaunch) {
            conditionsChangedDuringLaunch = true;
            return;
        }
        clearPending();
        pump();
    }

    /** Settings changes never restart or continue a sequence with stale targets. */
    public void onConfigurationChanged(Config config) {
        if (config == null) throw new IllegalArgumentException("config is required");
        if (!disposed && state != null && !state.isTerminal()
                && !state.config.equals(config)) {
            cancel("默认应用已更改，本次启动流程已停止");
        }
    }

    public void cancel(String reason) {
        if (disposed || state == null || state.isTerminal()) return;
        clearPending();
        persist(copy(Phase.CANCELLED, -1, false,
                clean(reason).length() == 0 ? "启动流程已取消" : reason,
                clock.elapsedRealtime()));
    }

    /** Detach an Activity owner without cancelling the persisted logical run. */
    public void dispose() {
        clearPending();
        disposed = true;
    }

    public Snapshot snapshot() { return state; }

    private void recoverClaimedStep(long now) {
        if (state == null || state.isTerminal()) return;
        if (state.phase == Phase.MAP_CLAIMED) {
            persist(copy(Phase.WAITING_MUSIC, state.dueAtElapsedMillis, false,
                    "恢复启动流程；不重复调用高德", now));
        } else if (state.phase == Phase.MUSIC_CLAIMED) {
            persist(copy(Phase.WAITING_HOME, now, false,
                    "恢复启动流程；不重复调用音乐", now));
        } else if (state.phase == Phase.HOME_CLAIMED) {
            homeConfirmAttempts = 0;
            persist(copy(Phase.WAITING_HOME, now, false,
                    "恢复启动流程；重新确认返回桌面", now));
        }
    }

    private void pump() {
        if (disposed || storageFailed || state == null || state.isTerminal()) return;
        long now = clock.elapsedRealtime();
        if (now < state.lastObservedElapsedMillis) {
            cancel("设备启动周期已变化，等待新的启动标识");
            return;
        }
        if (state.startedAtElapsedMillis >= 0
                && now - state.startedAtElapsedMillis >= MAX_RUN_AGE_MILLIS) {
            cancel("启动流程已过期，未继续打开应用");
            return;
        }
        if (!host.isInteractiveAndUnlocked()) {
            block("等待屏幕亮起并解锁", now);
            return;
        }
        if (state.phase == Phase.WAITING_MAP) {
            if (!host.isDesktopVisible()) {
                block("等待桌面显示", now);
                return;
            }
            if (state.dueAtElapsedMillis < 0) {
                Snapshot next = new Snapshot(state.runKey, state.config,
                        Phase.WAITING_MAP, now + APP_DELAY_MILLIS, now,
                        now, false, "1秒后打开高德");
                if (!persist(next) || state != next) return;
            }
        }
        if (state.dueAtElapsedMillis > now) {
            schedule(state.dueAtElapsedMillis - now);
            return;
        }
        if (state.phase == Phase.WAITING_MAP) {
            dispatch(Step.MAP, state.config.mapPackage, now);
        } else if (state.phase == Phase.WAITING_MUSIC) {
            dispatch(Step.MUSIC, state.config.musicPackage, now);
        } else if (state.phase == Phase.WAITING_HOME) {
            if (host.isDesktopVisible()) {
                persist(copy(Phase.COMPLETED, -1, false, "启动流程完成", now));
            } else {
                dispatch(Step.HOME, "", now);
            }
        }
    }

    private void dispatch(Step step, String packageName, long now) {
        if (step != Step.HOME && packageName.length() == 0) {
            advance(step, LaunchResult.NOT_FOUND, now);
            return;
        }
        if (!host.canLaunch(step)) {
            if (step == Step.HOME) {
                homeConfirmAttempts++;
                scheduleHomeConfirmation(now, true, "等待系统允许返回桌面");
            } else {
                block("等待允许打开应用的前台状态或权限", now);
            }
            return;
        }
        Phase waitingPhase = state.phase;
        long waitingDue = state.dueAtElapsedMillis;
        Phase claimed = step == Step.MAP ? Phase.MAP_CLAIMED
                : step == Step.MUSIC ? Phase.MUSIC_CLAIMED : Phase.HOME_CLAIMED;
        long recoveryDue = step == Step.MAP ? now + APP_DELAY_MILLIS : now;
        Snapshot claim = copy(claimed, recoveryDue, false, "正在打开应用", now);
        if (!persist(claim) || state != claim || disposed) return;
        if (step == Step.HOME) homeConfirmAttempts++;
        LaunchResult result;
        performingLaunch = true;
        try {
            result = host.launch(step, packageName);
            if (result == null) result = LaunchResult.FAILED;
        } catch (RuntimeException failure) {
            result = LaunchResult.FAILED;
        } finally {
            performingLaunch = false;
        }
        if (disposed || state != claim) return;
        now = clock.elapsedRealtime();
        if (result == LaunchResult.BLOCKED && step != Step.HOME) {
            persist(copy(waitingPhase, waitingDue, true,
                    "系统暂不允许打开应用，等待前台或权限变化", now));
        } else {
            advance(step, result, now);
        }
        if (conditionsChangedDuringLaunch) {
            conditionsChangedDuringLaunch = false;
            onConditionsChanged();
        }
    }

    private void advance(Step step, LaunchResult result, long now) {
        if (step == Step.HOME) {
            if (host.isDesktopVisible()) {
                persist(copy(Phase.COMPLETED, -1, false, "启动流程完成", now));
            } else if (homeConfirmAttempts >= MAX_HOME_CONFIRM_ATTEMPTS) {
                persist(copy(Phase.CANCELLED, -1, false,
                        "系统未确认桌面显示，已停止自动流程", now));
            } else {
                String message = result == LaunchResult.BLOCKED
                        ? "等待系统允许返回桌面" : "正在确认桌面显示";
                scheduleHomeConfirmation(now, result == LaunchResult.BLOCKED, message);
            }
            return;
        }
        Phase nextPhase = step == Step.MAP ? Phase.WAITING_MUSIC
                : Phase.WAITING_HOME;
        long due = step == Step.MAP ? now + APP_DELAY_MILLIS
                : now + (result == LaunchResult.DISPATCHED ? APP_DELAY_MILLIS : 0L);
        String message = result == LaunchResult.NOT_FOUND ? "应用未安装，已跳过"
                : result == LaunchResult.FAILED ? "应用打开失败，已跳过"
                : "已发起打开应用";
        Snapshot next = copy(nextPhase, due, false, message, now);
        if (persist(next) && state == next && !next.isTerminal()) {
            // A dispatched music app gets one full second to start before returning home.
            // Missing/failed music still returns on the next queue turn without an extra wait.
            schedule(Math.max(0L, due - clock.elapsedRealtime()));
        }
    }

    private void scheduleHomeConfirmation(long now, boolean blocked, String message) {
        if (homeConfirmAttempts >= MAX_HOME_CONFIRM_ATTEMPTS) {
            persist(copy(Phase.CANCELLED, -1, false,
                    "系统未确认桌面显示，已停止自动流程", now));
            return;
        }
        long due = now + HOME_CONFIRM_RETRY_MILLIS;
        Snapshot next = copy(Phase.WAITING_HOME, due, blocked, message, now);
        if (persist(next) && state == next) schedule(HOME_CONFIRM_RETRY_MILLIS);
    }

    private void block(String message, long now) {
        if (state.blocked && state.message.equals(message)) return;
        persist(copy(state.phase, state.dueAtElapsedMillis, true, message, now));
    }

    private Snapshot copy(Phase phase, long due, boolean blocked,
            String message, long now) {
        return new Snapshot(state.runKey, state.config, phase, due,
                state.startedAtElapsedMillis, now, blocked, message);
    }

    private boolean persist(Snapshot next) {
        if (disposed || storageFailed) return false;
        try {
            store.save(next);
            state = next;
            notifyHost();
            return true;
        } catch (RuntimeException failure) {
            clearPending();
            storageFailed = true;
            state = new Snapshot(next.runKey, next.config, Phase.CANCELLED,
                    -1, next.startedAtElapsedMillis, clock.elapsedRealtime(),
                    false, "启动状态保存失败，未继续打开应用");
            notifyHost();
            return false;
        }
    }

    private void notifyHost() {
        try { host.onStateChanged(state); } catch (RuntimeException ignored) { }
    }

    private void schedule(long delay) {
        if (disposed || storageFailed || state == null || state.isTerminal()) return;
        clearPending();
        final long expected = generation;
        try {
            pending = scheduler.schedule(new Runnable() {
                @Override public void run() {
                    if (disposed || generation != expected) return;
                    pending = null;
                    pump();
                }
            }, Math.max(0L, delay));
        } catch (RuntimeException failure) {
            cancel("启动计时不可用，本次流程已停止");
        }
    }

    private void clearPending() {
        generation++;
        if (pending != null) {
            try { pending.cancel(); } catch (RuntimeException ignored) { }
            pending = null;
        }
    }

    private static String clean(String value) {
        return value == null ? "" : value.trim();
    }
}
