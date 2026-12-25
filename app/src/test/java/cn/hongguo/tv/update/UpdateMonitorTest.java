package cn.hongguo.tv.update;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

public class UpdateMonitorTest {

    private static final class FakeClock implements UpdateMonitor.Clock {
        long now;

        @Override public long now() {
            return now;
        }

        void advance(long millis) {
            now += millis;
        }
    }

    private static final class MemoryStore implements UpdateMonitor.Store {
        UpdateMonitor.State state;

        @Override public UpdateMonitor.State load() {
            return state == null ? null : state.copy();
        }

        @Override public void save(UpdateMonitor.State next) {
            state = next.copy();
        }
    }

    private static Updater.Result update(int code, String version) {
        Updater.Result result = new Updater.Result();
        result.ok = true;
        result.latestCode = code;
        result.latest = version;
        result.updateAvailable = true;
        return result;
    }

    private static Updater.Result failure() {
        Updater.Result result = new Updater.Result();
        result.ok = false;
        result.error = "offline";
        return result;
    }

    private static Updater.Result run(UpdateMonitor monitor, Updater.Result result) {
        assertTrue(monitor.beginCheck());
        return monitor.completeCheck(result);
    }

    @Test public void firstCheckIsImmediateAndSingleFlightIsEnforced() {
        FakeClock clock = new FakeClock();
        UpdateMonitor monitor = new UpdateMonitor(clock, new MemoryStore());

        assertTrue(monitor.shouldCheck());
        assertEquals(0L, monitor.nextCheckDelayMs());
        assertTrue(monitor.beginCheck());
        assertTrue(monitor.isInFlight());
        assertFalse(monitor.beginCheck());
        assertEquals(-1L, monitor.nextCheckDelayMs());

        Updater.Result none = new Updater.Result();
        none.ok = true;
        assertNull(monitor.completeCheck(none));
        assertFalse(monitor.isInFlight());
        assertFalse(monitor.shouldCheck());
        assertEquals(UpdateMonitor.CHECK_INTERVAL_MS, monitor.nextCheckDelayMs());

        clock.advance(UpdateMonitor.CHECK_INTERVAL_MS);
        assertTrue(monitor.shouldCheck());
        assertEquals(0L, monitor.nextCheckDelayMs());
    }

    @Test public void promptsOnceForSameVersionAndAgainForNewVersion() {
        FakeClock clock = new FakeClock();
        MemoryStore store = new MemoryStore();
        UpdateMonitor monitor = new UpdateMonitor(clock, store);
        Updater.Result first = update(47, "1.3.31");

        assertSame(first, run(monitor, first));
        assertTrue(monitor.hasPendingPrompt());
        assertSame(first, monitor.availableUpdate());
        assertSame(first, monitor.takeAutoPrompt(true));
        assertFalse(monitor.hasPendingPrompt());
        assertEquals("47:1.3.31", monitor.stateSnapshot().lastPromptedKey);

        clock.advance(UpdateMonitor.CHECK_INTERVAL_MS);
        assertNull(run(monitor, first));
        assertFalse(monitor.hasPendingPrompt());
        assertSame(first, monitor.availableUpdate());
        assertNull(monitor.takeAutoPrompt(true));

        clock.advance(UpdateMonitor.CHECK_INTERVAL_MS);
        Updater.Result second = update(48, "1.3.32");
        assertSame(second, run(monitor, second));
        assertSame(second, monitor.takeAutoPrompt(true));
        assertEquals("48:1.3.32", monitor.stateSnapshot().lastPromptedKey);

        // 进程重启后仍由持久化状态阻止同一版本再次自动弹出。
        UpdateMonitor restarted = new UpdateMonitor(clock, store);
        clock.advance(UpdateMonitor.CHECK_INTERVAL_MS);
        assertNull(run(restarted, second));
        assertNull(restarted.takeAutoPrompt(true));
    }

    @Test public void playbackDefersPromptUntilMainActivityCanShowIt() {
        FakeClock clock = new FakeClock();
        UpdateMonitor monitor = new UpdateMonitor(clock, new MemoryStore());
        Updater.Result update = update(47, "1.3.31");

        assertSame(update, run(monitor, update));
        assertNull(monitor.takeAutoPrompt(false));
        assertTrue(monitor.hasPendingPrompt());
        assertEquals(-1L, monitor.nextCheckDelayMs());
        assertFalse(monitor.shouldCheck());

        assertSame(update, monitor.takeAutoPrompt(true));
        assertFalse(monitor.hasPendingPrompt());
        assertEquals("47:1.3.31", monitor.stateSnapshot().lastPromptedKey);
    }

    @Test public void manualCheckMarksVersionPromptedAndClearsStalePending() {
        FakeClock clock = new FakeClock();
        UpdateMonitor monitor = new UpdateMonitor(clock, new MemoryStore());
        Updater.Result update = update(47, "1.3.31");

        assertSame(update, run(monitor, update));
        assertTrue(monitor.hasPendingPrompt());
        monitor.recordManualResult(update);
        assertFalse(monitor.hasPendingPrompt());
        assertSame(update, monitor.availableUpdate());
        assertEquals("47:1.3.31", monitor.stateSnapshot().lastPromptedKey);
        assertNull(monitor.takeAutoPrompt(true));

        Updater.Result none = new Updater.Result();
        none.ok = true;
        monitor.recordManualResult(none);
        assertNull(monitor.availableUpdate());
        assertEquals("", monitor.stateSnapshot().lastSeenKey);
        assertEquals(UpdateMonitor.CHECK_INTERVAL_MS, monitor.nextCheckDelayMs());
    }

    @Test public void disabledAutoCheckSkipsSchedulingAndPrompting() {
        FakeClock clock = new FakeClock();
        UpdateMonitor monitor = new UpdateMonitor(clock, new MemoryStore());
        monitor.setEnabled(false);

        assertFalse(monitor.shouldCheck());
        assertEquals(-1L, monitor.nextCheckDelayMs());
        assertFalse(monitor.beginCheck());

        monitor.setEnabled(true);
        Updater.Result update = update(47, "1.3.31");
        assertSame(update, run(monitor, update));
        monitor.setEnabled(false);
        assertNull(monitor.takeAutoPrompt(true));
        assertTrue(monitor.hasPendingPrompt());

        monitor.setEnabled(true);
        assertSame(update, monitor.takeAutoPrompt(true));
    }

    @Test public void failuresBackOffExponentiallyAndSuccessResets() {
        FakeClock clock = new FakeClock();
        UpdateMonitor monitor = new UpdateMonitor(clock, new MemoryStore());

        assertNull(run(monitor, failure()));
        assertEquals(60_000L, monitor.nextCheckDelayMs());
        assertFalse(monitor.shouldCheck());
        clock.advance(59_999L);
        assertFalse(monitor.shouldCheck());
        clock.advance(1L);
        assertTrue(monitor.shouldCheck());

        assertNull(run(monitor, failure()));
        assertEquals(120_000L, monitor.nextCheckDelayMs());
        clock.advance(120_000L);

        assertNull(run(monitor, failure()));
        assertEquals(240_000L, monitor.nextCheckDelayMs());
        assertEquals(3, monitor.stateSnapshot().failures);
        clock.advance(240_000L);

        Updater.Result none = new Updater.Result();
        none.ok = true;
        assertNull(run(monitor, none));
        assertEquals(0, monitor.stateSnapshot().failures);
        assertEquals(UpdateMonitor.CHECK_INTERVAL_MS, monitor.nextCheckDelayMs());
    }

    @Test public void retryDelayCapsAtCheckInterval() {
        assertEquals(60_000L, UpdateMonitor.retryDelayMs(1));
        assertEquals(120_000L, UpdateMonitor.retryDelayMs(2));
        assertEquals(240_000L, UpdateMonitor.retryDelayMs(3));
        assertEquals(480_000L, UpdateMonitor.retryDelayMs(4));
        assertEquals(UpdateMonitor.MAX_RETRY_MS, UpdateMonitor.retryDelayMs(5));
        assertEquals(UpdateMonitor.MAX_RETRY_MS, UpdateMonitor.retryDelayMs(30));
    }

    @Test public void incompletePersistedDiscoveryTriggersImmediateRecheckAfterRestart() {
        FakeClock clock = new FakeClock();
        MemoryStore store = new MemoryStore();
        UpdateMonitor first = new UpdateMonitor(clock, store);
        Updater.Result update = update(47, "1.3.31");
        assertNotNull(run(first, update));
        // 模拟进程在提示前被杀：内存 pending 丢失，但 lastSeenKey 已持久化。
        UpdateMonitor restarted = new UpdateMonitor(clock, store);
        assertFalse(restarted.hasPendingPrompt());
        assertTrue(restarted.shouldCheck());
        assertEquals(0L, restarted.nextCheckDelayMs());
        assertSame(update, run(restarted, update));
        assertSame(update, restarted.takeAutoPrompt(true));
    }
}
