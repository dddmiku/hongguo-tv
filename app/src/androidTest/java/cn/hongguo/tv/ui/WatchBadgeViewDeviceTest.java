package cn.hongguo.tv.ui;

import android.content.Context;
import android.test.InstrumentationTestCase;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import cn.hongguo.tv.api.Api;
import cn.hongguo.tv.cache.WatchBadge;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

/** Real poster overlay rendering for the desktop 1.5.40 card badge rules. */
public class WatchBadgeViewDeviceTest extends InstrumentationTestCase {
    private Context context;

    @Override protected void setUp() throws Exception {
        super.setUp();
        context = getInstrumentation().getTargetContext();
        assertTrue(context.getPackageName().endsWith(".qa"));
    }

    private <T> T main(Supplier<T> action) {
        AtomicReference<T> value = new AtomicReference<>();
        getInstrumentation().runOnMainSync(() -> value.set(action.get()));
        return value.get();
    }

    private static Api.Series series(String title) {
        Api.Series series = new Api.Series();
        series.seriesId = "7708355462780947518";
        series.title = title;
        return series;
    }

    private FrameLayout poster(String title, WatchBadge badge) {
        return main(() -> WatchBadgeView.poster(context, series(title), 72, 96, badge));
    }

    private static String text(FrameLayout poster, String tag) {
        View view = poster.findViewWithTag(tag);
        return view instanceof TextView ? ((TextView) view).getText().toString() : null;
    }

    private static float barWeight(FrameLayout poster) {
        View view = poster.findViewWithTag("watch-bar");
        if (!(view instanceof LinearLayout)) return -1;
        LinearLayout bar = (LinearLayout) view;
        LinearLayout.LayoutParams fill = (LinearLayout.LayoutParams) bar.getChildAt(0).getLayoutParams();
        return fill.weight;
    }

    public void testFinishedMultiSeasonPosterShowsSeasonFinishedAndFullBar() {
        WatchBadge badge = new WatchBadge();
        badge.watched = true; badge.finished = true; badge.episode = 80;
        badge.totalEpisodes = 80; badge.season = 2; badge.watchedSeason = 2; badge.multiSeason = true;
        FrameLayout poster = poster("星光第二季", badge);
        assertEquals("看到第2季", text(poster, "watch-season"));
        assertEquals("已看完", text(poster, "watch-state"));
        assertEquals(100f, barWeight(poster), 0.01f);
    }

    public void testWatchingSingleSeasonPosterShowsOnlyProgressBar() {
        WatchBadge badge = new WatchBadge();
        badge.watched = true; badge.episode = 12; badge.totalEpisodes = 70; badge.season = 1;
        FrameLayout poster = poster("测试剧", badge);
        assertNull("single season must not show a season chip", poster.findViewWithTag("watch-season"));
        assertNull("in-progress card must not show the finished state block", poster.findViewWithTag("watch-state"));
        assertEquals(17f, barWeight(poster), 0.01f);
    }

    public void testUnwatchedSingleSeasonPosterHasNoBadges() {
        WatchBadge badge = new WatchBadge();
        badge.season = 1; badge.totalEpisodes = 70;
        FrameLayout poster = poster("测试剧", badge);
        assertNull(poster.findViewWithTag("watch-season"));
        assertNull(poster.findViewWithTag("watch-state"));
        assertNull(poster.findViewWithTag("watch-bar"));
    }

    public void testUnwatchedCurrentSeasonStillShowsWatchedFamilySeason() {
        WatchBadge badge = new WatchBadge();
        badge.season = 3; badge.watchedSeason = 1; badge.multiSeason = true;
        FrameLayout poster = poster("星光第三季", badge);
        assertEquals("看到第1季", text(poster, "watch-season"));
        assertNull(poster.findViewWithTag("watch-state"));
        assertNull(poster.findViewWithTag("watch-bar"));
    }
}
