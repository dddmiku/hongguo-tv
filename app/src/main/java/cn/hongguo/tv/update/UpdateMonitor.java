package cn.hongguo.tv.update;

/**
 * 前台自动更新状态机。
 *
 * 负责节流、单飞、失败退避与“同一 versionCode/version 只自动提示一次”。
 * 不依赖 Android 类，时间与持久化由调用方注入，便于 JVM 单测覆盖完整状态迁移。
 */
public final class UpdateMonitor {

    public static final long CHECK_INTERVAL_MS = 15L * 60L * 1000L;
    public static final long INITIAL_RETRY_MS = 60L * 1000L;
    public static final long MAX_RETRY_MS = CHECK_INTERVAL_MS;

    public interface Clock {
        long now();
    }

    public interface Store {
        State load();

        void save(State state);
    }

    public static final class State {
        public long lastSuccessAt;
        public long nextAttemptAt;
        public int failures;
        public String lastSeenKey = "";
        public String lastPromptedKey = "";

        public State copy() {
            State copy = new State();
            copy.lastSuccessAt = lastSuccessAt;
            copy.nextAttemptAt = nextAttemptAt;
            copy.failures = failures;
            copy.lastSeenKey = lastSeenKey == null ? "" : lastSeenKey;
            copy.lastPromptedKey = lastPromptedKey == null ? "" : lastPromptedKey;
            return copy;
        }
    }

    private final Clock clock;
    private final Store store;
    private State state;
    private boolean enabled = true;
    private boolean inFlight;
    private Updater.Result pendingPrompt;
    private Updater.Result available;

    public UpdateMonitor(Clock clock, Store store) {
        if (clock == null || store == null) {
            throw new IllegalArgumentException("clock/store required");
        }
        this.clock = clock;
        this.store = store;
        State loaded = store.load();
        this.state = loaded == null ? new State() : loaded.copy();
        if (this.state.nextAttemptAt < 0) this.state.nextAttemptAt = 0;
        if (this.state.failures < 0) this.state.failures = 0;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public boolean isInFlight() {
        return inFlight;
    }

    public boolean hasPendingPrompt() {
        return pendingPrompt != null;
    }

    public Updater.Result availableUpdate() {
        return available;
    }

    /** 是否到了可以发起下一次自动检查的时间。 */
    public boolean shouldCheck() {
        if (!enabled || inFlight || pendingPrompt != null) return false;
        if (hasUnpromptedSeen()) return true;
        return clock.now() >= state.nextAttemptAt;
    }

    /** 距离下一次自动检查的毫秒数；-1 表示当前不应调度。 */
    public long nextCheckDelayMs() {
        if (!enabled || inFlight || pendingPrompt != null) return -1;
        if (hasUnpromptedSeen()) return 0;
        return Math.max(0L, state.nextAttemptAt - clock.now());
    }

    /** 单飞入口：只有到期且当前没有请求时才返回 true。 */
    public boolean beginCheck() {
        if (!shouldCheck()) return false;
        inFlight = true;
        return true;
    }

    /**
     * 完成一次自动检查。成功后有新版则挂起待提示结果；失败则按指数退避安排下次检查。
     */
    public Updater.Result completeCheck(Updater.Result result) {
        if (!inFlight) {
            throw new IllegalStateException("check not started");
        }
        inFlight = false;
        long now = clock.now();
        if (result == null || !result.ok) {
            state.failures = Math.min(state.failures + 1, 30);
            state.nextAttemptAt = now + retryDelayMs(state.failures);
            state.lastSeenKey = "";
            save();
            return null;
        }

        state.failures = 0;
        state.lastSuccessAt = now;
        state.nextAttemptAt = now + CHECK_INTERVAL_MS;
        if (!result.updateAvailable) {
            state.lastSeenKey = "";
            pendingPrompt = null;
            available = null;
            save();
            return null;
        }

        String key = result.updateKey();
        available = result;
        if (key.isEmpty()) {
            state.lastSeenKey = "";
            pendingPrompt = null;
        } else {
            state.lastSeenKey = key;
            pendingPrompt = key.equals(state.lastPromptedKey) ? null : result;
        }
        save();
        return pendingPrompt;
    }

    /**
     * 取出一次性自动提示。只有调用方确认可以展示时才消费；消费即视为已提示，
     * 用户随后点“稍后”或关闭弹窗都不会让同一版本再次自动弹出。
     */
    public Updater.Result takeAutoPrompt(boolean canPrompt) {
        if (!enabled || !canPrompt || pendingPrompt == null) return null;
        Updater.Result result = pendingPrompt;
        pendingPrompt = null;
        String key = result.updateKey();
        if (key.isEmpty() || key.equals(state.lastPromptedKey)) return null;
        state.lastPromptedKey = key;
        save();
        return result;
    }

    /**
     * 手动检查也参与去重：用户已经看到结果后，回到首页不再自动弹同一版本。
     */
    public void recordManualResult(Updater.Result result) {
        if (result == null || !result.ok) return;
        long now = clock.now();
        state.lastSuccessAt = now;
        state.nextAttemptAt = now + CHECK_INTERVAL_MS;
        state.failures = 0;
        if (!result.updateAvailable) {
            state.lastSeenKey = "";
            pendingPrompt = null;
            available = null;
            save();
            return;
        }
        String key = result.updateKey();
        available = result;
        pendingPrompt = null;
        state.lastSeenKey = key;
        if (!key.isEmpty()) state.lastPromptedKey = key;
        save();
    }

    public State stateSnapshot() {
        return state.copy();
    }

    static long retryDelayMs(int failures) {
        long delay = INITIAL_RETRY_MS;
        for (int i = 1; i < failures && delay < MAX_RETRY_MS; i++) {
            delay = Math.min(MAX_RETRY_MS, delay * 2L);
        }
        return Math.min(MAX_RETRY_MS, delay);
    }

    private boolean hasUnpromptedSeen() {
        return !state.lastSeenKey.isEmpty()
                && !state.lastSeenKey.equals(state.lastPromptedKey);
    }

    private void save() {
        store.save(state.copy());
    }
}
