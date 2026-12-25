package cn.hongguo.tv.update;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.test.InstrumentationTestCase;
import android.view.KeyEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import cn.hongguo.tv.cache.PlayerPreferences;
import cn.hongguo.tv.ui.MainActivity;
import cn.hongguo.tv.ui.SettingsActivity;

/**
 * 红果 TV 在线更新广播设备验收。
 *
 * 参考 1.3.31 UpdateMonitor/UpdateMonitorRuntime 与 HomeResumeDeviceTest 的设备弹窗检查方式。
 * 流程：
 * 1) 清空隔离 QA 的更新状态并替换网络检查器，验证首页自动弹出一次新版本；
 * 2) 关闭弹窗后保留 versionCode/version 去重键，强制再次检查也不重复弹；
 * 3) 先停留在设置页时只挂起结果，不弹窗；进入首页后补弹一次。
 * 参数与依赖：仅运行在 cn.hongguo.tv.qa 隔离包，不访问真实更新网络。
 */
public class UpdatePromptDeviceTest extends InstrumentationTestCase {
    private static final String STATE_PREFS = "hg_update_state";
    private static final String VERSION = "1.3.32";
    private static final int VERSION_CODE = 48;
    private static final String SECOND_VERSION = "1.3.33";
    private static final int SECOND_VERSION_CODE = 49;

    private Context context;
    private Activity home;
    private Activity settings;
    private String latestVersion = VERSION;
    private int latestCode = VERSION_CODE;

    @Override protected void setUp() throws Exception {
        super.setUp();
        context = getInstrumentation().getTargetContext();
        assertTrue(context.getPackageName().endsWith(".qa"));
        resetState();
        PlayerPreferences.setAutoCheckUpdate(context, true);
        resetRuntime();
    }

    @Override protected void tearDown() throws Exception {
        try {
            if (home != null) finish(home);
            if (settings != null) finish(settings);
            UpdateMonitorRuntime.get(context).setCheckerForTest(null);
            resetState();
            UpdateMonitorRuntime.get(context).resetMonitorForTest();
            getInstrumentation().waitForIdleSync();
        } finally {
            super.tearDown();
        }
    }

    public void testAutoPromptOncePersistsAndCanShowAfterSettingsPage() throws Exception {
        home = launch(MainActivity.class);
        waitForText("发现新版本 " + VERSION, true);
        assertEquals(VERSION_CODE + ":" + VERSION, state().getString("last_prompted_key", ""));

        getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
        waitForText("发现新版本 " + VERSION, false);
        long firstSuccess = state().getLong("last_success_at", 0L);
        // 允许下一次检查立刻触发，但同一版本应被持久化去重键拦截。
        state().edit().putLong("next_attempt_at", 0L).putLong("last_success_at", 0L).commit();
        UpdateMonitorRuntime.get(context).resetMonitorForTest();
        finish(home);
        home = launch(MainActivity.class);
        waitFor("同一版本再次触发自动检查", () -> state().getLong("last_success_at", 0L) > firstSuccess);
        assertFalse("同一版本重复弹出自动更新提示", hasText("发现新版本 " + VERSION));

        finish(home);
        resetState();
        latestVersion = SECOND_VERSION;
        latestCode = SECOND_VERSION_CODE;
        resetRuntime();
        settings = launch(SettingsActivity.class);
        waitFor("设置页没有进入前台", settings::hasWindowFocus);
        waitFor("设置页未完成挂起更新检查", () -> state().getString("last_seen_key", "")
                .equals(SECOND_VERSION_CODE + ":" + SECOND_VERSION));
        assertFalse("非首页不应弹出更新提示", hasText("发现新版本 " + SECOND_VERSION));

        home = launch(MainActivity.class);
        waitForText("发现新版本 " + SECOND_VERSION, true);
        assertEquals(SECOND_VERSION_CODE + ":" + SECOND_VERSION,
                state().getString("last_prompted_key", ""));
    }

    private Updater.Result fakeUpdate(Context ignored) {
        Updater.Result result = new Updater.Result();
        result.ok = true;
        result.current = Updater.currentVersion(context);
        result.currentCode = 47;
        result.latest = latestVersion;
        result.latestCode = latestCode;
        result.updateAvailable = true;
        result.notes = "设备验收更新说明";
        result.apkUrl = "https://github.com/ddmiku/hongguo-tv/releases/download/v" + latestVersion
                + "/hongguo-tv-" + latestVersion + ".APK";
        result.sha256 = "a".repeat(64);
        result.size = 3358334L;
        return result;
    }

    private SharedPreferences state() {
        return context.getSharedPreferences(STATE_PREFS, Context.MODE_PRIVATE);
    }

    private void resetState() {
        state().edit().clear().commit();
    }

    private void resetRuntime() {
        UpdateMonitorRuntime runtime = UpdateMonitorRuntime.get(context);
        runtime.resetMonitorForTest();
        runtime.setCheckerForTest(this::fakeUpdate);
    }

    private <T extends Activity> T launch(Class<T> type) {
        return type.cast(getInstrumentation().startActivitySync(new Intent(context, type)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP)));
    }

    private void finish(Activity activity) throws Exception {
        if (activity == null || activity.isDestroyed()) return;
        main(() -> { activity.finish(); return null; });
        waitFor("Activity 没有销毁", activity::isDestroyed);
    }

    private boolean hasText(String text) {
        AccessibilityNodeInfo root = getInstrumentation().getUiAutomation().getRootInActiveWindow();
        if (root == null) return false;
        try {
            return !root.findAccessibilityNodeInfosByText(text).isEmpty();
        } finally {
            root.recycle();
        }
    }

    private void waitForText(String text, boolean expected) throws Exception {
        waitFor((expected ? "未显示：" : "未关闭：") + text, () -> hasText(text) == expected);
    }

    private <T> T main(Supplier<T> operation) {
        AtomicReference<T> result = new AtomicReference<>();
        getInstrumentation().runOnMainSync(() -> result.set(operation.get()));
        return result.get();
    }

    private void waitFor(String reason, Supplier<Boolean> predicate) throws Exception {
        long until = System.currentTimeMillis() + 8000L;
        while (System.currentTimeMillis() < until) {
            if (main(predicate)) return;
            Thread.sleep(25);
        }
        fail(reason);
    }
}
