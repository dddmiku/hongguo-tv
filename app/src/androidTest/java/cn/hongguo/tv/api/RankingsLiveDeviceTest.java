package cn.hongguo.tv.api;

import android.test.InstrumentationTestCase;
import android.app.Activity;
import android.content.Intent;
import android.graphics.Rect;
import android.view.KeyEvent;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.ViewGroup;
import cn.hongguo.tv.account.Account;
import cn.hongguo.tv.sign.RequestSigner;
import cn.hongguo.tv.ui.RankingsActivity;
import cn.hongguo.tv.ui.RankingsLiveFixtureActivity;
import java.lang.reflect.Field;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import org.json.JSONArray;
import org.json.JSONObject;

/** Guest-only live API checks, including the series entry's playable episode metadata. */
public class RankingsLiveDeviceTest extends InstrumentationTestCase {
    private Api api;
    @Override protected void setUp() throws Exception {
        super.setUp();
        assertTrue(getInstrumentation().getTargetContext().getPackageName().endsWith(".qa"));
        assertFalse(Account.load(getInstrumentation().getTargetContext()).loggedIn());
        RequestSigner.bind(getInstrumentation().getTargetContext());
        api = new Api(getInstrumentation().getTargetContext());
    }

    public void testSeriesRecommendationReturnsRankedSeriesAndAPlayableEntry() throws Exception {
        List<Api.Series> rows = verify("series", "recommend");
        Api.Series first = rows.get(0);
        assertTrue("官方系列剧季说明缺失", first.category.contains("季"));
        assertFalse("官方推荐信息缺失", first.hot.isEmpty());
        JSONObject detail = api.episodes(first.seriesId);
        JSONObject data = detail.optJSONObject("data");
        JSONObject entry = data == null ? null : data.optJSONObject(first.seriesId);
        assertNotNull("系列入口无法加载真实剧集", entry);
        JSONObject videoData = entry.optJSONObject("video_data");
        assertNotNull("系列入口没有剧集元数据", videoData);
        assertTrue("系列入口可播放集列表为空", Api.parseEpisodes(detail, first.seriesId).length() > 0);
        Api.Series.applyDetailMetadata(first, videoData);
        if (videoData.optLong("series_play_cnt", 0) > 0)
            assertEquals(videoData.optLong("series_play_cnt"), first.heatCount);
        if (videoData.optLong("followed_cnt", 0) > 0)
            assertEquals(videoData.optLong("followed_cnt"), first.followCount);
        JSONArray celebrities = videoData.optJSONArray("celebrities");
        if (celebrities != null && celebrities.length() > 0)
            assertFalse("详情未解析真实演员", first.cast.isEmpty());
        if (!videoData.optString("category_schema", "").isEmpty())
            assertFalse("详情未解析真实标签", first.tags.isEmpty());
        Api.SeriesSupplement extra = api.seriesSupplement(first.seriesId, 6000);
        assertFalse("评分与主创补充接口没有返回有效数据", extra.isEmpty());
    }

    public void testNewSeasonBoardReturnsOfficialSeasonDescriptions() throws Exception {
        List<Api.Series> rows = verify("series", "new");
        assertTrue(rows.get(0).category.contains("季"));
        assertFalse(rows.get(0).hot.isEmpty());
    }

    public void testExistingComicRecommendationStillWorks() throws Exception {
        verify("comic", "recommend");
        assertFalse("漫剧推荐榜缺少官方分类面板", api.rankPanel("comic", "recommend").isEmpty());
        List<Api.Series> filtered = api.rank("comic", "hot", 10, "gender_female", "");
        assertEquals("女频分类榜不足10项", 10, filtered.size());
        for (int i = 0; i < filtered.size(); i++) assertEquals(i + 1, filtered.get(i).rank);
    }

    public void testRealPanelMenuOpensForComicHotBoard() throws Exception {
        RankingsLiveFixtureActivity activity = (RankingsLiveFixtureActivity) getInstrumentation().startActivitySync(
                new Intent(getInstrumentation().getTargetContext(), RankingsLiveFixtureActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
        try {
            Field resultField = RankingsActivity.class.getDeclaredField("results");
            resultField.setAccessible(true);
            Field statusField = RankingsActivity.class.getDeclaredField("status");
            statusField.setAccessible(true);
            waitFor("系列榜未加载", () -> activity.returned != null && activity.finished
                    && main(() -> ((ViewGroup) get(resultField, activity)).getChildCount() > 0));
            click(activity, "rank-category:comic");
            waitFor("漫剧分类未显示热播榜", () -> main(() -> activity.getWindow().getDecorView()
                    .findViewWithTag("rank-board:hot") != null));
            click(activity, "rank-board:hot");
            waitFor("漫剧热播榜未加载", () -> main(() -> {
                android.widget.TextView status = (android.widget.TextView) get(statusField, activity);
                return activity.returned != null && status.getText().toString().contains("热播榜")
                        && !status.getText().toString().contains("正在加载");
            }));
            waitFor("分类入口没有显示", () -> main(() -> {
                View filter = activity.getWindow().getDecorView().findViewWithTag("rank-filter");
                return filter != null && filter.isShown();
            }));
            click(activity, "rank-filter");
            waitFor("分类菜单没有打开", () -> accessible("女频") || accessible("男频"));
            getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
            waitFor("关闭分类菜单后未回到榜单", activity::hasWindowFocus);
        } finally {
            if (!activity.hasWindowFocus()) getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
            main(() -> { activity.finish(); return null; });
            getInstrumentation().waitForIdleSync();
        }
    }

    public void testActualRankingsScreenLoadsAvailableTopNinetyNineAndOpensPlayableEpisodes() throws Exception {
        RankingsLiveFixtureActivity activity = (RankingsLiveFixtureActivity) getInstrumentation().startActivitySync(
                new Intent(getInstrumentation().getTargetContext(), RankingsLiveFixtureActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
        try {
            Field property = RankingsActivity.class.getDeclaredField("results");
            property.setAccessible(true);
            ViewGroup results = (ViewGroup) property.get(activity);
            waitFor("真实排行榜请求未结束", () -> activity.returned != null && activity.finished
                    && main(() -> results.getChildCount() == activity.returned.size()));
            List<Api.Series> expected = activity.returned;
            assertTrue("真实榜单没有可用条目或超过 99", expected.size() > 0 && expected.size() <= 99);
            Field statusProperty = RankingsActivity.class.getDeclaredField("status");
            statusProperty.setAccessible(true);
            android.widget.TextView statusView = (android.widget.TextView) statusProperty.get(activity);
            android.os.Bundle rendered = new android.os.Bundle();
            rendered.putInt("renderedRankingRows", main(results::getChildCount));
            rendered.putString("rankingStatus", main(() -> statusView.getText().toString()));
            getInstrumentation().sendStatus(2, rendered);
            assertEquals("真实排行榜与上游可用条目不符", expected.size(), (int) main(results::getChildCount));
            for (int index = 0; index < expected.size(); index++) {
                final int position = index;
                assertEquals("页面改变了同次官方响应的排序", "rank-item:" + expected.get(index).seriesId,
                        main(() -> results.getChildAt(position).getTag()));
            }
            assertTrue(main(() -> activity.getWindow().getDecorView().findViewWithTag("rank-category:series").isShown()));
            assertTrue(main(() -> activity.getWindow().getDecorView().findViewWithTag("rank-board:new").isShown()));
            assertTrue(main(() -> {
                Rect visible = new Rect();
                View first = results.getChildAt(0);
                return first.getGlobalVisibleRect(visible) && visible.width() > 0
                        && visible.left >= 0 && visible.right <= activity.getResources().getDisplayMetrics().widthPixels
                        && first.getContentDescription().toString().startsWith("第 1 名");
            }));
            waitFor("真实首屏未完整显示 12 部作品", () -> main(() -> {
                int visible=0;Rect bounds=new Rect();
                for(int i=0;i<results.getChildCount();i++){
                    View card=results.getChildAt(i);
                    if(card.getGlobalVisibleRect(bounds)&&bounds.width()==card.getWidth()&&bounds.height()==card.getHeight())visible++;
                }
                return visible>=Math.min(12,expected.size());
            }));
            main(() -> results.getChildAt(0).requestFocus());
            // Capture this Activity's actual window; emulator apps may use separate displays.
            Thread.sleep(1200);
            main(() -> {
                View decor=activity.getWindow().getDecorView();
                android.graphics.Bitmap bitmap=android.graphics.Bitmap.createBitmap(decor.getWidth(),decor.getHeight(),android.graphics.Bitmap.Config.ARGB_8888);
                decor.draw(new android.graphics.Canvas(bitmap));
                try(java.io.FileOutputStream out=new java.io.FileOutputStream(new java.io.File(activity.getFilesDir(),"rank-grid.png"))){
                    if(!bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,out))throw new AssertionError("Screenshot failed");
                }catch(java.io.IOException error){throw new AssertionError(error);}finally{bitmap.recycle();}
                return null;
            });
            main(() -> { View first = results.getChildAt(0); first.requestFocus(); return first.performClick(); });
            waitFor("系列剧入口没有实际载入可选的第一集", () -> {
                AccessibilityNodeInfo root = getInstrumentation().getUiAutomation().getRootInActiveWindow();
                if (root == null) return false;
                try { return !root.findAccessibilityNodeInfosByText("播放第 1 集").isEmpty(); }
                finally { root.recycle(); }
            });
            waitFor("详情没有展示真实热度与收藏统计", () -> accessible("红果热度值"));
            waitFor("详情没有加载真实评分或主创信息", () -> accessible("主演") || accessible("出品方"));
            getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
            waitFor("关闭详情后未回到排行榜", activity::hasWindowFocus);
            assertTrue(main(() -> activity.getCurrentFocus() == results.getChildAt(0)));
        } finally {
            if (!activity.hasWindowFocus()) getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
            main(() -> { activity.finish(); return null; });
            getInstrumentation().waitForIdleSync();
        }
    }

    private <T> T main(Supplier<T> action) {
        AtomicReference<T> result = new AtomicReference<>();
        getInstrumentation().runOnMainSync(() -> result.set(action.get()));
        return result.get();
    }

    private void waitFor(String message, Supplier<Boolean> condition) throws Exception {
        long deadline = System.currentTimeMillis() + 60000;
        while (System.currentTimeMillis() < deadline) {
            if (condition.get()) return;
            Thread.sleep(50);
        }
        fail(message);
    }

    private boolean accessible(String text) {
        AccessibilityNodeInfo root = getInstrumentation().getUiAutomation().getRootInActiveWindow();
        if (root == null) return false;
        try { return !root.findAccessibilityNodeInfosByText(text).isEmpty(); }
        finally { root.recycle(); }
    }

    private Object get(Field field, Object target) {
        try { return field.get(target); }
        catch (IllegalAccessException error) { throw new AssertionError(error); }
    }

    private void click(Activity activity, String tag) {
        assertTrue("控件不可操作：" + tag, main(() -> {
            View target = activity.getWindow().getDecorView().findViewWithTag(tag);
            if (target == null) return false;
            target.requestFocus();
            return target.performClick();
        }));
    }

    private List<Api.Series> verify(String category, String board) throws Exception {
        List<Api.Series> rows = api.rank(category, board, 12);
        assertEquals("跨页榜单不足12项", 12, rows.size());
        Set<String> ids = new HashSet<>();
        for (int index = 0; index < rows.size(); index++) {
            Api.Series row = rows.get(index);
            assertTrue(row.seriesId.matches("[0-9]+"));
            assertFalse(row.title.isEmpty());
            assertEquals(index + 1, row.rank);
            assertTrue("榜单包含重复系列", ids.add(row.seriesId));
        }
        return rows;
    }
}
