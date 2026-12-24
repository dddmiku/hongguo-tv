package cn.hongguo.tv.ui;

import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.test.InstrumentationTestCase;
import android.view.KeyEvent;
import android.view.PixelCopy;
import android.view.View;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Field;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import cn.hongguo.tv.cache.PlayerPreferences;

/**
 * 客厅 TV 设置页真机/模拟器验收。
 *
 * 参考 SettingsActivity 的四个分组与 PlayerPreferences 兼容存储契约。
 * 流程：
 * 1) 备份并重置 QA 隔离进程的设置偏好；
 * 2) 验证左栏、右栏焦点链、滚动裁剪、返回键；
 * 3) 验证画质/倍速/比例/连播持久化、缓存上限与清理、自动更新开关；
 * 4) 无论成功失败都恢复原设置，不触碰账号与观看记录。
 */
public final class SettingsDeviceTest extends InstrumentationTestCase {

    private static final String PREFS_PLAYER_LOCAL = "ui.PlayerActivity";

    private static final String[] PREFS = {
            PlayerPreferences.PREFS_PLAYER,
            PREFS_PLAYER_LOCAL,
            PlayerPreferences.PREFS_PROGRESS,
            PlayerPreferences.PREFS_SETTINGS,
            "ui.SettingsActivity",
            "cn.hongguo.tv.ui.SettingsActivity",
    };

    private SettingsActivity activity;
    private MainActivity homeActivity;
    private final Map<String, Map<String, ?>> backups = new HashMap<>();

    private <T> T main(Supplier<T> action) {
        AtomicReference<T> result = new AtomicReference<>();
        getInstrumentation().runOnMainSync(() -> result.set(action.get()));
        return result.get();
    }

    private void waitFor(String label, Supplier<Boolean> condition, long timeoutMs) throws Exception {
        long deadline = SystemClock.uptimeMillis() + timeoutMs;
        while (SystemClock.uptimeMillis() < deadline) {
            if (main(condition)) return;
            SystemClock.sleep(50);
        }
        fail(label);
    }

    private void key(int keyCode) {
        getInstrumentation().sendKeyDownUpSync(keyCode);
        getInstrumentation().waitForIdleSync();
    }

    private View view(String tag) {
        return activity.getWindow().getDecorView().findViewWithTag(tag);
    }

    private View homeView(String tag) {
        return homeActivity.getWindow().getDecorView().findViewWithTag(tag);
    }

    private void expectFocused(String tag) throws Exception {
        waitFor("焦点没有落到 " + tag, () -> {
            View focused = activity.getCurrentFocus();
            return focused != null && tag.equals(String.valueOf(focused.getTag()));
        }, 3000);
    }

    private void focus(String tag) throws Exception {
        View target = main(() -> view(tag));
        assertNotNull("找不到设置控件 " + tag, target);
        main(() -> {
            assertTrue("设置控件不可聚焦 " + tag, target.requestFocus());
            return null;
        });
        getInstrumentation().waitForIdleSync();
        expectFocused(tag);
    }

    private void click(String tag) throws Exception {
        focus(tag);
        key(KeyEvent.KEYCODE_DPAD_CENTER);
    }

    private String status() {
        TextView status = (TextView) field("statusView");
        return status == null ? "" : status.getText().toString();
    }

    private void captureWindow(String name) throws Exception {
        if (android.os.Build.VERSION.SDK_INT < 26) return;
        View decor = main(() -> activity.getWindow().getDecorView());
        Bitmap bitmap = main(() -> Bitmap.createBitmap(
                decor.getWidth(), decor.getHeight(), Bitmap.Config.ARGB_8888));
        CountDownLatch copied = new CountDownLatch(1);
        AtomicInteger result = new AtomicInteger(-1);
        try {
            PixelCopy.request(activity.getWindow(), bitmap,
                    code -> { result.set(code); copied.countDown(); },
                    new Handler(Looper.getMainLooper()));
            assertTrue("设置页截图超时", copied.await(5, TimeUnit.SECONDS));
            assertEquals("设置页截图失败", PixelCopy.SUCCESS, result.get());
            File directory = activity.getExternalFilesDir(null);
            assertNotNull("设置页截图目录不可用", directory);
            try (FileOutputStream output = new FileOutputStream(new File(directory, name + ".png"))) {
                assertTrue("设置页截图编码失败",
                        bitmap.compress(Bitmap.CompressFormat.PNG, 100, output));
            }
        } finally {
            bitmap.recycle();
        }
    }

    private Object field(String name) {
        try {
            Field field = SettingsActivity.class.getDeclaredField(name);
            field.setAccessible(true);
            return field.get(activity);
        } catch (Exception error) {
            throw new AssertionError(error);
        }
    }

    private void startSettings() throws Exception {
        Intent intent = new Intent(getInstrumentation().getTargetContext(), SettingsActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        activity = (SettingsActivity) getInstrumentation().startActivitySync(intent);
        waitFor("设置页没有获得焦点", () -> activity.getCurrentFocus() != null, 5000);
        waitFor("设置页首项没有默认聚焦", () -> {
            View focused = activity.getCurrentFocus();
            return focused != null && "settings-tab:playback".equals(focused.getTag());
        }, 5000);
    }

    private void resetSettings() {
        SharedPreferences.Editor player = getInstrumentation().getTargetContext()
                .getSharedPreferences(PlayerPreferences.PREFS_PLAYER, Context.MODE_PRIVATE).edit();
        player.putInt(PlayerPreferences.KEY_QUALITY, PlayerPreferences.DEFAULT_QUALITY)
                .putInt(PlayerPreferences.KEY_SPEED, PlayerPreferences.DEFAULT_SPEED)
                .putBoolean(PlayerPreferences.KEY_AUTOPLAY, PlayerPreferences.DEFAULT_AUTOPLAY).commit();
        SharedPreferences.Editor local = getInstrumentation().getTargetContext()
                .getSharedPreferences(PREFS_PLAYER_LOCAL, Context.MODE_PRIVATE).edit();
        local.putInt(PlayerPreferences.KEY_QUALITY, PlayerPreferences.DEFAULT_QUALITY)
                .putInt(PlayerPreferences.KEY_SPEED, PlayerPreferences.DEFAULT_SPEED)
                .putBoolean(PlayerPreferences.KEY_AUTOPLAY, PlayerPreferences.DEFAULT_AUTOPLAY).commit();
        getInstrumentation().getTargetContext()
                .getSharedPreferences(PlayerPreferences.PREFS_PROGRESS, Context.MODE_PRIVATE).edit()
                .putInt(PlayerPreferences.KEY_ASPECT_MODE, PlayerPreferences.DEFAULT_ASPECT).commit();
        getInstrumentation().getTargetContext()
                .getSharedPreferences(PlayerPreferences.PREFS_SETTINGS, Context.MODE_PRIVATE).edit()
                .putInt(PlayerPreferences.KEY_MEDIA_CACHE_MB, PlayerPreferences.DEFAULT_MEDIA_CACHE_MB)
                .putBoolean(PlayerPreferences.KEY_AUTO_CHECK_UPDATE, PlayerPreferences.DEFAULT_AUTO_CHECK_UPDATE)
                .commit();
    }

    private void restoreSettings() {
        for (Map.Entry<String, Map<String, ?>> entry : backups.entrySet()) {
            SharedPreferences.Editor editor = getInstrumentation().getTargetContext()
                    .getSharedPreferences(entry.getKey(), Context.MODE_PRIVATE).edit().clear();
            for (Map.Entry<String, ?> value : entry.getValue().entrySet()) {
                if (value.getValue() instanceof Boolean) {
                    editor.putBoolean(value.getKey(), (Boolean) value.getValue());
                } else if (value.getValue() instanceof Integer) {
                    editor.putInt(value.getKey(), (Integer) value.getValue());
                } else if (value.getValue() instanceof Long) {
                    editor.putLong(value.getKey(), (Long) value.getValue());
                } else if (value.getValue() instanceof Float) {
                    editor.putFloat(value.getKey(), (Float) value.getValue());
                } else if (value.getValue() instanceof String) {
                    editor.putString(value.getKey(), (String) value.getValue());
                }
            }
            editor.commit();
        }
    }

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        QaAccountFixture.requireAnonymous(getInstrumentation().getTargetContext());
        for (String name : PREFS) {
            backups.put(name, new HashMap<>(getInstrumentation().getTargetContext()
                    .getSharedPreferences(name, Context.MODE_PRIVATE).getAll()));
        }
        resetSettings();
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            if (activity != null) QaAccountFixture.finish(getInstrumentation(), activity);
            if (homeActivity != null) QaAccountFixture.finish(getInstrumentation(), homeActivity);
        } finally {
            restoreSettings();
            super.tearDown();
        }
    }

    public void testHomeSettingsEntryOpensSettingsAndBackReturns() throws Exception {
        Intent intent = new Intent(getInstrumentation().getTargetContext(), MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        homeActivity = (MainActivity) getInstrumentation().startActivitySync(intent);
        waitFor("首页顶栏没有渲染设置入口", () -> {
            View entry = homeView("nav-settings");
            return entry != null && entry.isShown() && entry.getWidth() > 0
                    && entry.isFocusable() && entry.isClickable();
        }, 8000);
        View entry = main(() -> homeView("nav-settings"));
        assertEquals("设置", String.valueOf(entry.getContentDescription()));

        Instrumentation.ActivityMonitor monitor = getInstrumentation().addMonitor(
                SettingsActivity.class.getName(), null, false);
        try {
            main(() -> {
                entry.requestFocus();
                entry.performClick();
                return null;
            });
            activity = (SettingsActivity) getInstrumentation()
                    .waitForMonitorWithTimeout(monitor, 5000);
            assertNotNull("首页设置入口没有打开设置页", activity);
            waitFor("设置页窗口没有获得焦点", activity::hasWindowFocus, 5000);
            expectFocused("settings-tab:playback");
            key(KeyEvent.KEYCODE_BACK);
            waitFor("设置页返回后没有关闭", activity::isDestroyed, 5000);
            activity = null;
            waitFor("返回首页后窗口没有恢复焦点", () -> homeActivity.getCurrentFocus() != null, 5000);
        } finally {
            getInstrumentation().removeMonitor(monitor);
        }
    }

    public void testRemoteFocusChainAndViewportClipping() throws Exception {
        startSettings();
        expectFocused("settings-tab:playback");

        key(KeyEvent.KEYCODE_DPAD_RIGHT);
        expectFocused("settings-quality:0");
        key(KeyEvent.KEYCODE_DPAD_RIGHT);
        expectFocused("settings-quality:1");
        key(KeyEvent.KEYCODE_DPAD_DOWN);
        expectFocused("settings-speed:1");
        key(KeyEvent.KEYCODE_DPAD_DOWN);
        expectFocused("settings-aspect:1");
        key(KeyEvent.KEYCODE_DPAD_DOWN);
        expectFocused("settings-autoplay:off");
        key(KeyEvent.KEYCODE_DPAD_LEFT);
        expectFocused("settings-autoplay:on");
        key(KeyEvent.KEYCODE_DPAD_LEFT);
        expectFocused("settings-tab:playback");

        key(KeyEvent.KEYCODE_DPAD_DOWN);
        expectFocused("settings-tab:storage");
        key(KeyEvent.KEYCODE_DPAD_RIGHT);
        expectFocused("settings-cache-limit:512");
        key(KeyEvent.KEYCODE_DPAD_DOWN);
        expectFocused("settings-clear-media");
        key(KeyEvent.KEYCODE_DPAD_RIGHT);
        expectFocused("settings-clear-meta");
        key(KeyEvent.KEYCODE_DPAD_RIGHT);
        expectFocused("settings-clear-all");

        ScrollView scroll = (ScrollView) main(() -> field("detailScroll"));
        assertTrue("滚动内容必须裁剪在 ScrollView 内，不能绘制到顶栏", main(scroll::getClipChildren));
        waitFor("存储页焦点控件没有滚入可视区", () -> {
            View focused = activity.getCurrentFocus();
            if (focused == null) return false;
            Rect item = new Rect();
            Rect viewport = new Rect();
            return focused.getGlobalVisibleRect(item) && scroll.getGlobalVisibleRect(viewport)
                    && item.top >= viewport.top && item.bottom <= viewport.bottom;
        }, 3000);
        Rect viewport = new Rect();
        Rect focusedRect = new Rect();
        main(() -> {
            scroll.getGlobalVisibleRect(viewport);
            activity.getCurrentFocus().getGlobalVisibleRect(focusedRect);
            return null;
        });
        android.os.Bundle evidence = new android.os.Bundle();
        evidence.putInt("scrollViewportTop", viewport.top);
        evidence.putInt("scrollViewportBottom", viewport.bottom);
        evidence.putInt("focusedTop", focusedRect.top);
        evidence.putInt("focusedBottom", focusedRect.bottom);
        evidence.putBoolean("clipChildren", main(scroll::getClipChildren));
        getInstrumentation().sendStatus(2, evidence);
        captureWindow("settings-storage");

        focus("settings-tab:account");
        waitFor("账号分组没有渲染", () -> view("settings-open-account") != null, 3000);
        waitFor("账号状态没有完成读取", () -> view("settings-open-account") != null
                && !String.valueOf(((TextView) field("accountNameView")).getText()).equals("读取中…"), 5000);
        captureWindow("settings-account");
        key(KeyEvent.KEYCODE_DPAD_RIGHT);
        expectFocused("settings-open-account");
        key(KeyEvent.KEYCODE_DPAD_RIGHT);
        expectFocused("settings-open-favorites");
        key(KeyEvent.KEYCODE_DPAD_RIGHT);
        expectFocused("settings-open-history");

        focus("settings-tab:about");
        waitFor("关于分组没有渲染", () -> view("settings-auto-update:on") != null, 3000);
        captureWindow("settings-about");
        key(KeyEvent.KEYCODE_DPAD_RIGHT);
        expectFocused("settings-auto-update:on");
        key(KeyEvent.KEYCODE_DPAD_DOWN);
        expectFocused("settings-check-update");

        key(KeyEvent.KEYCODE_BACK);
        waitFor("返回键没有退出设置页", activity::isDestroyed, 5000);
        activity = null;
    }

    public void testPreferencesCacheActionsAndAutoUpdatePersist() throws Exception {
        startSettings();
        click("settings-quality:1");
        click("settings-speed:2");
        click("settings-aspect:1");
        click("settings-autoplay:off");

        Context context = getInstrumentation().getTargetContext();
        assertEquals(1, PlayerPreferences.quality(context));
        assertEquals(2, PlayerPreferences.speed(context));
        assertEquals(1, PlayerPreferences.aspectMode(context));
        assertFalse(PlayerPreferences.autoplay(context));
        SharedPreferences legacy = context.getSharedPreferences(
                PREFS_PLAYER_LOCAL, Context.MODE_PRIVATE);
        assertEquals(1, legacy.getInt(PlayerPreferences.KEY_QUALITY, -1));
        assertEquals(2, legacy.getInt(PlayerPreferences.KEY_SPEED, -1));
        assertFalse(legacy.getBoolean(PlayerPreferences.KEY_AUTOPLAY, true));

        QaAccountFixture.finish(getInstrumentation(), activity);
        activity = null;
        startSettings();
        assertTrue(main(() -> view("settings-quality:1").isSelected()));
        assertTrue(main(() -> view("settings-speed:2").isSelected()));
        assertTrue(main(() -> view("settings-aspect:1").isSelected()));
        assertTrue(main(() -> view("settings-autoplay:off").isSelected()));

        focus("settings-tab:storage");
        waitFor("清理视频缓存按钮没有出现", () -> view("settings-clear-media") != null, 3000);
        click("settings-cache-limit:512");
        waitFor("缓存上限没有保存", () -> PlayerPreferences.mediaCacheLimitMb(context) == 512, 3000);
        waitFor("切换缓存上限后没有完成整理", () -> status().contains("当前视频占用"), 5000);
        click("settings-clear-all");
        waitFor("一键清理没有完成", () -> status().contains("已清理全部缓存"), 5000);

        focus("settings-tab:about");
        waitFor("自动更新开关没有出现", () -> view("settings-auto-update:off") != null, 3000);
        click("settings-auto-update:off");
        assertFalse(PlayerPreferences.autoCheckUpdate(context));
        click("settings-auto-update:on");
        assertTrue(PlayerPreferences.autoCheckUpdate(context));

        click("settings-back");
        waitFor("返回按钮没有退出设置页", activity::isDestroyed, 5000);
        activity = null;
    }
}
