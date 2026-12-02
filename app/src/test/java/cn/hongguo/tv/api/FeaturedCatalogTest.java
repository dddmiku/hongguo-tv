package cn.hongguo.tv.api;

import java.io.IOException;
import java.util.Collections;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

public class FeaturedCatalogTest {
    private final List<Api.Series> publicHot = Collections.singletonList(new Api.Series());

    @Test public void guestColdStartCanShowHotWorksWhenCategoryServiceFails() throws Exception {
        assertSame(publicHot, FeaturedCatalog.hot(() -> { throw new IOException("category unavailable"); }, () -> publicHot));
    }

    @Test public void emptyCategoryAlsoTriesPublicHot() throws Exception {
        assertSame(publicHot, FeaturedCatalog.hot(Collections::emptyList, () -> publicHot));
    }

    @Test public void healthyCategoryNeedsNoOtherRequest() throws Exception {
        assertSame(publicHot, FeaturedCatalog.hot(() -> publicHot, () -> { throw new AssertionError("unexpected website request"); }));
    }

    @Test public void failingBothSourcesCanRetry() throws Exception {
        FeaturedCatalog.Source offline = () -> { throw new IOException("offline"); };
        assertThrows(IOException.class, () -> FeaturedCatalog.hot(offline, offline));
        assertSame(publicHot, FeaturedCatalog.hot(offline, () -> publicHot));
    }

    @Test public void picksRequestedGenreAndMapsUsableDistinctSeries() throws Exception {
        JSONObject good = new JSONObject().put("series_id", "7634567890123456789")
                .put("series_title", "短剧甲").put("series_cover", "https://example.org/cover.jpg")
                .put("series_intro", "简介").put("episode_cnt", 16);
        JSONObject other = new JSONObject().put("series_id", "7634567890123456777").put("series_title", "漫剧乙");
        JSONArray human = new JSONArray().put(good).put(good).put(JSONObject.NULL)
                .put(new JSONObject().put("series_id", "bad").put("series_title", "无效"))
                .put(new JSONObject().put("series_id", "7634567890123456111"));
        String html = publicPage(new JSONArray().put(section("comic", new JSONArray().put(other)))
                .put(section("human", human)));
        List<Api.Series> rows = FeaturedCatalog.parseHot(html, 0);
        assertEquals(1, rows.size());
        Api.Series row = rows.get(0);
        assertEquals("7634567890123456789", row.seriesId);
        assertEquals("短剧甲", row.title);
        assertEquals("https://example.org/cover.jpg", row.cover);
        assertEquals("简介", row.intro);
        assertEquals(16, row.episodeCount);
        assertEquals("漫剧乙", FeaturedCatalog.parseHot(html, 1).get(0).title);
        assertThrows(IOException.class, () -> FeaturedCatalog.parseHot(html, 2));
    }

    @Test public void missingRouterDataOrVideoListCanBeHandledAsSourceFailure() throws Exception {
        assertThrows(IOException.class, () -> FeaturedCatalog.parseHot("<html>offline</html>", 0));
        assertThrows(IOException.class, () -> FeaturedCatalog.parseHot("<script>_ROUTER_DATA = {}</script>", 0));
        String missingRows = publicPage(new JSONArray().put(new JSONObject().put("tab_type", "human")));
        assertThrows(IOException.class, () -> FeaturedCatalog.parseHot(missingRows, 0));
    }

    private static JSONObject section(String tab, JSONArray rows) throws Exception {
        return new JSONObject().put("tab_type", tab).put("video_list", rows);
    }

    private static String publicPage(JSONArray sections) throws Exception {
        JSONObject page = new JSONObject().put("homeSections", sections);
        JSONObject data = new JSONObject().put("loaderData", new JSONObject().put("page", page));
        return "<html><script type='text/javascript'> window._ROUTER_DATA = " + data + ";</script></html>";
    }
}
