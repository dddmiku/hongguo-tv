package cn.hongguo.tv.ui;

import android.content.Intent;
import android.os.SystemClock;
import android.test.InstrumentationTestCase;
import android.view.View;
import android.view.ViewGroup;
import android.widget.HorizontalScrollView;
import android.widget.TextView;
import cn.hongguo.tv.account.Account;
import cn.hongguo.tv.cache.CatalogRepository;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

/** Successful empty responses replace snapshots; transport failures preserve them. */
public final class CatalogRefreshDeviceTest extends InstrumentationTestCase {
    private CatalogRefreshFixtureActivity activity;

    public void testBrowseEmptySuccessRemovesCachedCards() throws Exception {
        open(false, false, true);
        assertNotNull("请求前未显示旧片单", onUi(() -> card("browse")));
        activity.release.countDown();
        awaitText("这个分类暂时没有内容，试试其他题材。");
        assertNull("成功空响应仍展示过期片单", onUi(() -> card("browse")));
    }

    public void testBrowseEmptySnapshotDoesNotReturnAfterOfflineRestart() throws Exception {
        open(false, false, true);
        activity.release.countDown();
        awaitText("这个分类暂时没有内容，试试其他题材。");
        assertTrue("成功空响应没有替换片单快照",
                new CatalogRepository(activity).cached(0, "", "hot_score").isEmpty());
        closeActivity();
        open(false, true, false);
        activity.release.countDown();
        awaitText("片单暂时加载失败，按下方重试。");
        assertNull("离线重开复活了已被空响应替换的片单", onUi(() -> card("browse")));
    }

    public void testBrowseFailureKeepsCachedCards() throws Exception {
        open(false, true, true);
        activity.release.countDown();
        awaitText("暂时无法刷新，已保留当前片单。");
        assertNotNull("失败响应清空了可用片单", onUi(() -> card("browse")));
        assertFalse(new CatalogRepository(activity).cached(0, "", "hot_score").isEmpty());
    }

    public void testHomeEmptyFreshReplyRemovesOnlyStaleFreshRail() throws Exception {
        open(true, false, true);
        assertNotNull("请求前未显示旧上新栏", onUi(() -> card("online_time")));
        activity.release.countDown();
        awaitUi("首页回复未完成", () -> pendingRails() == 0);
        assertNull("成功空响应仍展示过期上新栏", onUi(() -> card("online_time")));
        assertNotNull("清空上新栏误删健康热播栏", onUi(() -> activity.getWindow().getDecorView()
                .findViewWithTag("series:" + CatalogRefreshFixtureActivity.HOT_ID + ":hot_score")));
        assertTrue("成功空响应没有替换上新快照",
                new CatalogRepository(activity).cached(0, "", "online_time").isEmpty());
    }

    public void testHomeFreshFailureKeepsCachedFreshRail() throws Exception {
        open(true, true, true);
        activity.release.countDown();
        awaitUi("首页回复未完成", () -> pendingRails() == 0);
        assertNotNull("上新读取失败清空了旧片单", onUi(() -> card("online_time")));
        assertFalse(new CatalogRepository(activity).cached(0, "", "online_time").isEmpty());
    }

    public void testDenseBrowseShowsCompactTwoRowGrid() throws Exception {
        openDense(false);
        awaitUi("密集片库没有渲染 18 部作品", () -> cardsStarting("series:").size() == 18);
        awaitUi("密集片库布局未完成", () -> {
            View first = activity.getWindow().getDecorView()
                    .findViewWithTag("series:9913380000000000000:browse");
            View scroll = field(MainActivity.class, activity, "scroll");
            return first != null && first.getHeight() > 0 && first.getWidth() > 0
                    && scroll != null && scroll.getHeight() > 0;
        });
        getInstrumentation().waitForIdleSync();
        onUi(() -> {
            int columns = integerField(MainActivity.class, activity, "browseColumns");
            assertTrue("片库应使用 4-5 列电视大海报布局，实际 " + columns, columns >= 4 && columns <= 5);
            ViewGroup content = (ViewGroup) field(MainActivity.class, activity, "content");
            List<ViewGroup> rows = cardRows(content);
            int expectedRows = (18 + columns - 1) / columns;
            assertEquals("18 部作品应按响应式列数正确分行", expectedRows, rows.size());
            ViewGroup firstRow = rows.get(0);
            assertEquals("首行应填满响应式列数", columns, firstRow.getChildCount());
            for (int i = 0; i < firstRow.getChildCount(); i++) {
                View card = firstRow.getChildAt(i);
                assertTrue("首行混入了非作品空间", String.valueOf(card.getTag()).startsWith("series:"));
                assertTrue("卡片高度仍占用过多屏幕", card.getHeight() <= dp(256));
            }
            View first = firstRow.getChildAt(0);
            View secondRowCard = rows.get(1).getChildAt(0);
            View scroll = (View) field(MainActivity.class, activity, "scroll");
            int[] scrollAt = new int[2], firstAt = new int[2], secondAt = new int[2];
            scroll.getLocationInWindow(scrollAt);
            first.getLocationInWindow(firstAt);
            secondRowCard.getLocationInWindow(secondAt);
            int viewportBottom = scrollAt[1] + scroll.getHeight();
            assertTrue("首行作品未完整显示", firstAt[1] + first.getHeight() <= viewportBottom);
            assertTrue("片库第二行应露出引导翻阅，不能只剩一行", secondAt[1] < viewportBottom);
            TextView title = firstTextView(first, "受控片单长标题");
            assertNotNull("首张卡片没有显示标题", title);
            assertEquals("标题应保留两行", 2, title.getMaxLines());
            assertEquals("长标题实际应占两行", 2, title.getLineCount());
            assertTrue("长标题被卡片裁切", title.getBottom() <= first.getHeight());
            return null;
        });
    }

    public void testDenseHomeShowsCompactHeroAndVisibleRail() throws Exception {
        openDense(true);
        String firstId = "9913380000000000000";
        awaitUi("密集首页没有渲染热播栏", () -> activity.getWindow().getDecorView()
                .findViewWithTag("series:" + firstId + ":hot_score") != null);
        awaitUi("密集首页布局未完成", () -> {
            View first = activity.getWindow().getDecorView()
                    .findViewWithTag("series:" + firstId + ":hot_score");
            return first != null && first.getHeight() > 0;
        });
        getInstrumentation().waitForIdleSync();
        onUi(() -> {
            View root = activity.getWindow().getDecorView();
            View hero = root.findViewWithTag("hero:" + firstId);
            assertNotNull("首页主推入口消失", hero);
            View heroPanel = (View) hero.getParent();
            assertTrue("首页主推仍过高", heroPanel.getHeight() <= dp(176));
            View first = root.findViewWithTag("series:" + firstId + ":hot_score");
            assertTrue("横栏卡片仍过高", first.getHeight() <= dp(240));
            ViewGroup rail = (ViewGroup) first.getParent();
            assertEquals("热播栏作品数变化", 18, rail.getChildCount());
            HorizontalScrollView railScroll = (HorizontalScrollView) rail.getParent();
            int[] scrollAt = new int[2], cardAt = new int[2];
            railScroll.getLocationInWindow(scrollAt);
            int railRight = scrollAt[0] + railScroll.getWidth();
            int visible = 0;
            for (int i = 0; i < rail.getChildCount(); i++) {
                View card = rail.getChildAt(i);
                card.getLocationInWindow(cardAt);
                if (cardAt[0] + card.getWidth() <= railRight) visible++;
            }
            assertTrue("首屏横栏只露出少量大图，实际完整可见=" + visible, visible >= 5);
            first.getLocationInWindow(cardAt);
            View scroll = (View) field(MainActivity.class, activity, "scroll");
            int[] viewAt = new int[2];
            scroll.getLocationInWindow(viewAt);
            assertTrue("第一栏被大图挤出首屏",
                    cardAt[1] + first.getHeight() <= viewAt[1] + scroll.getHeight());
            return null;
        });
    }

    private void open(boolean home, boolean fail, boolean seed) throws Exception {
        assertTrue(getInstrumentation().getTargetContext().getPackageName().endsWith(".qa"));
        assertFalse(Account.load(getInstrumentation().getTargetContext()).loggedIn());
        activity = (CatalogRefreshFixtureActivity) getInstrumentation().startActivitySync(
                new Intent(getInstrumentation().getTargetContext(), CatalogRefreshFixtureActivity.class)
                        .putExtra("home", home).putExtra("fail", fail).putExtra("seed", seed)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
        assertTrue("片单请求未启动", activity.started.await(5, TimeUnit.SECONDS));
        getInstrumentation().waitForIdleSync();
    }

    private void openDense(boolean home) throws Exception {
        assertTrue(getInstrumentation().getTargetContext().getPackageName().endsWith(".qa"));
        assertFalse(Account.load(getInstrumentation().getTargetContext()).loggedIn());
        activity = (CatalogRefreshFixtureActivity) getInstrumentation().startActivitySync(
                new Intent(getInstrumentation().getTargetContext(), CatalogRefreshFixtureActivity.class)
                        .putExtra("home", home)
                        .putExtra(CatalogRefreshFixtureActivity.EXTRA_DENSE, true)
                        .putExtra("seed", false)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
        getInstrumentation().waitForIdleSync();
    }

    private View card(String section) {
        return activity.getWindow().getDecorView().findViewWithTag(
                "series:" + CatalogRefreshFixtureActivity.OLD_ID + ":" + section);
    }

    private List<View> cardsStarting(String prefix) {
        List<View> result = new ArrayList<>();
        collectCards(activity.getWindow().getDecorView(), prefix, result);
        return result;
    }

    private static void collectCards(View view, String prefix, List<View> result) {
        if (view.getTag() instanceof String && ((String) view.getTag()).startsWith(prefix)) result.add(view);
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) collectCards(group.getChildAt(i), prefix, result);
        }
    }

    private static List<ViewGroup> cardRows(ViewGroup content) {
        List<ViewGroup> rows = new ArrayList<>();
        for (int i = 0; i < content.getChildCount(); i++) {
            View child = content.getChildAt(i);
            if (!(child instanceof ViewGroup)) continue;
            ViewGroup group = (ViewGroup) child;
            boolean row = false;
            for (int j = 0; j < group.getChildCount(); j++) {
                if (group.getChildAt(j).getTag() instanceof String
                        && String.valueOf(group.getChildAt(j).getTag()).startsWith("series:")) {
                    row = true;
                    break;
                }
            }
            if (row) rows.add(group);
        }
        return rows;
    }

    private static TextView firstTextView(View view, String prefix) {
        if (view instanceof TextView && ((TextView) view).getText().toString().startsWith(prefix)) {
            return (TextView) view;
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                TextView found = firstTextView(group.getChildAt(i), prefix);
                if (found != null) return found;
            }
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    private static <T> T field(Class<?> type, Object target, String name) throws Exception {
        java.lang.reflect.Field field = type.getDeclaredField(name);
        field.setAccessible(true);
        return (T) field.get(target);
    }

    private static int integerField(Class<?> type, Object target, String name) throws Exception {
        java.lang.reflect.Field field = type.getDeclaredField(name);
        field.setAccessible(true);
        return field.getInt(target);
    }

    private int dp(int value) {
        return Math.round(value * activity.getResources().getDisplayMetrics().density);
    }

    private int pendingRails() throws Exception {
        java.lang.reflect.Field field = MainActivity.class.getDeclaredField("pendingHomeRails");
        field.setAccessible(true);
        return field.getInt(activity);
    }

    private void awaitText(String text) throws Exception {
        awaitUi("片单状态未显示：" + text, () -> hasText(activity.getWindow().getDecorView(), text));
    }

    private static boolean hasText(View view, String text) {
        if (view instanceof TextView && text.contentEquals(((TextView) view).getText())) return true;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int index = 0; index < group.getChildCount(); index++)
                if (hasText(group.getChildAt(index), text)) return true;
        }
        return false;
    }

    private <T> T onUi(Callable<T> action) throws Exception {
        FutureTask<T> task = new FutureTask<>(action);
        getInstrumentation().runOnMainSync(task);
        return task.get();
    }

    private void awaitUi(String description, Callable<Boolean> condition) throws Exception {
        long deadline = SystemClock.elapsedRealtime() + 6000;
        do {
            if (onUi(condition)) return;
            SystemClock.sleep(25);
        } while (SystemClock.elapsedRealtime() < deadline);
        fail(description);
    }

    private void closeActivity() throws Exception {
        if (activity == null) return;
        activity.release.countDown();
        onUi(() -> { activity.finish(); return null; });
        awaitUi("片单验收页面没有销毁", activity::isDestroyed);
        activity = null;
    }

    @Override protected void tearDown() throws Exception {
        try { closeActivity(); }
        finally { super.tearDown(); }
    }
}
