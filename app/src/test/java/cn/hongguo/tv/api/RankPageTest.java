package cn.hongguo.tv.api;

import java.io.IOException;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

public class RankPageTest {
    @Test public void seriesUsesTheConfirmedOfficialRecommendationAndNewSeasonBoards() {
        Map<String, String> recommend = Api.rankQuery("series", "recommend", 0, "test-session");
        assertEquals("7470092475068071998", recommend.get("cell_id"));
        assertEquals("26", recommend.get("tab_type"));
        assertEquals("series_album", recommend.get("selected_items"));
        assertEquals("series_album_hot_sc", recommend.get("sub_selected_items"));
        assertFalse(recommend.containsKey("offset"));
        Map<String, String> fresh = Api.rankQuery("series", "new", 10, "test-session");
        assertEquals("series_album_new_rank", fresh.get("sub_selected_items"));
        assertEquals("10", fresh.get("offset"));
    }

    @Test public void existingComicBoardsKeepTheirOriginalParameters() {
        assertEquals("comic_series_hot_rank", Api.rankQuery("comic", "recommend", 0, "s").get("sub_selected_items"));
        assertEquals("comic_series_hot_play", Api.rankQuery("comic", "hot", 0, "s").get("sub_selected_items"));
        assertEquals("comic_series_new_rank", Api.rankQuery("comic", "new", 0, "s").get("sub_selected_items"));
        assertEquals("comic_series_rank", Api.rankQuery("comic", "new", 0, "s").get("selected_items"));
        assertEquals("comic_series_subscribe", Api.rankQuery("comic", "subscribe", 0, "s").get("sub_selected_items"));
        assertEquals("comic_series_hot_search", Api.rankQuery("comic", "hot_search", 0, "s").get("sub_selected_items"));
    }

    @Test public void allOfficialHumanAndAiBoardsUseTheRankingCell() {
        String[][] human = {
                {"recommend", "human_hot_sc"}, {"hot", "human_hot_play"}, {"new", "human_new_rank"},
                {"subscribe", "human_subscribe"}, {"hot_search", "human_hot_search"},
                {"must_watch", "human_must_watch"}, {"followed", "human_followed"}};
        for (String[] board : human) {
            Map<String, String> query = Api.rankQuery("short_play", board[0], 0, "s");
            assertEquals("human", query.get("selected_items"));
            assertEquals(board[1], query.get("sub_selected_items"));
        }
        String[][] ai = {
                {"recommend", "ai_playlet_hot_sc"}, {"hot", "ai_playlet_hot_play"}, {"new", "ai_playlet_new_rank"},
                {"subscribe", "ai_playlet_subscribe"}, {"hot_search", "ai_playlet_hot_search"},
                {"must_watch", "ai_playlet_must_watch"}, {"followed", "ai_playlet_followed"}};
        for (String[] board : ai) {
            Map<String, String> query = Api.rankQuery("ai_series", board[0], 0, "s");
            assertEquals("ai_playlet", query.get("selected_items"));
            assertEquals(board[1], query.get("sub_selected_items"));
        }
    }

    @Test public void panelAndBackgroundFiltersSurvivePagination() {
        Map<String, String> query = Api.rankQuery("short_play", "hot", 20, "session",
                "gender_male,cate_739", "date_202611");
        assertEquals("human", query.get("selected_items"));
        assertEquals("human_hot_play", query.get("sub_selected_items"));
        assertEquals("gender_male,cate_739", query.get("panel_selected_items"));
        assertEquals("date_202611", query.get("background_selected_items"));
        assertEquals("20", query.get("offset"));
        assertEquals("session", query.get("session_uuid"));
    }

    @Test public void panelGroupsAreMatchedToTheActiveCategoryAndBoard() throws Exception {
        JSONObject reply = new JSONObject().put("code", 0).put("data", new JSONObject()
                .put("cell_view", new JSONObject().put("cell_selector",
                        selector("human", "human_hot_play", "gender_male", "date_202611"))));
        Api.RankPanel panel = Api.rankPanel(reply, "short_play", "hot");
        assertEquals(1, panel.groups.size());
        assertEquals("综合", panel.groups.get(0).name);
        assertEquals("女频", panel.groups.get(0).items.get(0).name);
        assertEquals("gender_female", panel.groups.get(0).items.get(0).id);
        assertEquals(1, panel.backgrounds.size());
        assertEquals("date_202611", panel.backgrounds.get(0).items.get(0).id);
        assertTrue(Api.rankPanel(reply, "short_play", "new").isEmpty());
        assertTrue(Api.rankPanel(reply, "ai_series", "hot").isEmpty());
    }

    @Test public void rowMetricsAndThemeAndActorFieldsAreParsedWithoutGuessing() throws Exception {
        JSONObject video = video().put("score", "8.4").put("score_count", 937)
                .put("play_cnt", 1024).put("copyright", "天津元初传媒有限公司")
                .put("sub_title_list", new JSONArray()
                        .put(new JSONObject().put("content", "奇幻").put("data_type", 3))
                        .put(new JSONObject().put("content", "更新至第3季"))
                        .put(new JSONObject().put("content", "方洛").put("data_type", 23))
                        .put(new JSONObject().put("content", "楚涵雅").put("data_type", 23)))
                .put("rec_text_item", new JSONObject().put("RecommendText", "993万推荐"))
                .put("secondary_info_list", new JSONArray()
                        .put(new JSONObject().put("rec_type", 50).put("content", "4373万热度"))
                        .put(new JSONObject().put("rec_type", 0).put("content", "387.2万点赞"))
                        .put(new JSONObject().put("rec_type", 5).put("content", "566.9万收藏"))
                        .put(new JSONObject().put("rec_type", 21).put("content", "937人评分")));
        Api.Series row = Api.rankPage(reply(new JSONArray().put(cell(video)), false, 1), "short_play", 0).items.get(0);
        assertEquals("8.4", row.score);
        assertEquals("937人评分", row.scoreCountDisplay());
        assertEquals("993万推荐", row.recommendText);
        assertEquals("4373万热度", row.heatText);
        assertEquals("387.2万点赞", row.likeText);
        assertEquals("566.9万收藏", row.favoriteText);
        assertEquals(0, row.heatCount);
        assertEquals(1, row.tags.size());
        assertEquals("奇幻", row.tags.get(0));
        assertFalse(row.tags.contains("更新至第3季"));
        assertFalse(row.tags.contains("方洛"));
        assertEquals(2, row.actors.size());
        assertEquals("方洛", row.actors.get(0));
        assertEquals("天津元初传媒有限公司", row.copyright);
        assertTrue(row.metricLine().contains("993万推荐"));
        assertTrue(row.metricLine().contains("387.2万点赞"));
    }

    @Test public void detailMetadataUsesRealFieldsAndNeverInvntsMissingTotals() throws Exception {
        Api.Series row = Api.rankPage(reply(new JSONArray().put(cell(video().put("score", "8.6"))), false, 1),
                "short_play", 0).items.get(0);
        JSONObject detail = new JSONObject().put("episode_cnt", 112).put("series_status", 1)
                .put("series_play_cnt", 43980000L).put("followed_cnt", 613000L)
                .put("copyright", "点燃剧场")
                .put("category_schema", "[{\"name\":\"青春\"},{\"name\":\"校园生活\"}]")
                .put("celebrities", new JSONArray()
                        .put(new JSONObject().put("nickname", "方洛").put("role_name", "男主")
                                .put("celebrity_type", 1).put("sub_title", "主演"))
                        .put(new JSONObject().put("nickname", "楚涵雅").put("role_name", "女主")
                                .put("celebrity_type", 2).put("role_type", 1)))
                .put("video_list", new JSONArray().put(new JSONObject().put("comment_count", 25)));
        Api.Series.applyDetailMetadata(row, detail);
        assertEquals("8.6", row.score);
        assertEquals(43980000L, row.heatCount);
        assertEquals("4398万", row.detailHeatDisplay());
        assertEquals("61.3万", row.detailFollowDisplay());
        assertEquals(0, row.commentCount);
        assertTrue(row.detailCommentDisplay().isEmpty());
        assertEquals("已完结", row.status);
        assertEquals("青春", row.tags.get(0));
        assertEquals(2, row.cast.size());
        assertEquals("主演", row.cast.get(0).type);
        assertEquals("男主", row.cast.get(0).role);
        assertEquals("配角", row.cast.get(1).type);
    }

    @Test public void untypedSubtitleFallbackFiltersActorsStatusAndMetricNoise() throws Exception {
        JSONObject video = video().put("sub_title_list", new JSONArray()
                .put(new JSONObject().put("content", "都市"))
                .put(new JSONObject().put("content", "更新至第3季"))
                .put(new JSONObject().put("content", "方洛").put("data_type", 23))
                .put(new JSONObject().put("content", "4373万热度"))
                .put(new JSONObject().put("content", "全 88 集")));
        Api.Series row = Api.rankPage(reply(new JSONArray().put(cell(video)), false, 1),
                "short_play", 0).items.get(0);
        assertEquals(1, row.tags.size());
        assertEquals("都市", row.tags.get(0));
    }

    @Test public void detailTitlesNeverReplaceThemeTagsWithActorOrStatusNoise() throws Exception {
        Api.Series row = Api.rankPage(reply(new JSONArray().put(cell(video())), false, 1),
                "short_play", 0).items.get(0);
        row.tags.add("奇幻");
        JSONObject detail = new JSONObject().put("sub_title_list", new JSONArray()
                .put(new JSONObject().put("content", "更新至第5季"))
                .put(new JSONObject().put("content", "方洛").put("data_type", 23))
                .put(new JSONObject().put("content", "红果热度值 4398万")));
        Api.Series.applyDetailMetadata(row, detail);
        assertEquals(1, row.tags.size());
        assertEquals("奇幻", row.tags.get(0));
    }

    @Test public void zeroScoreIsMissingAndNeverOverwritesRealValue() throws Exception {
        Api.Series row = Api.rankPage(reply(new JSONArray().put(cell(video().put("score", "0"))), false, 1),
                "short_play", 0).items.get(0);
        assertEquals("", row.score);
        assertEquals("", row.scoreDisplay());
        row.score = "8.6";
        Api.Series.applyDetailMetadata(row, new JSONObject().put("score", "0")
                .put("secondary_info_list", new JSONArray().put(
                        new JSONObject().put("rec_type", 21).put("content", "0.0分"))));
        assertEquals("8.6", row.score);
        Api.SeriesSupplement extra = new Api.SeriesSupplement();
        extra.score = "0";
        Api.Series.applySupplement(row, extra);
        assertEquals("8.6", row.score);
        extra.score = "评分 0分";
        Api.Series.applySupplement(row, extra);
        assertEquals("8.6", row.score);
        Api.Series unrated = new Api.Series();
        unrated.score = "0.0";
        assertEquals("", unrated.scoreDisplay());
    }

    @Test public void nullSeriesStatusIsHiddenAndNeverCreatesLiteralNull() throws Exception {
        JSONObject video = video().put("series_status", JSONObject.NULL);
        Api.Series row = Api.rankPage(reply(new JSONArray().put(cell(video)), false, 1),
                "short_play", 0).items.get(0);
        assertEquals("", row.status);
        row.status = "已完结";
        Api.Series.applyDetailMetadata(row, new JSONObject().put("series_status", JSONObject.NULL));
        assertEquals("已完结", row.status);
        Api.Series stringNull = Api.rankPage(reply(new JSONArray().put(cell(video().put("series_status", "null"))), false, 1),
                "short_play", 0).items.get(0);
        assertEquals("", stringNull.status);
    }

    @Test public void officialRankingAggregatesPagesWithContinuationAndFilters() throws Exception {
        List<String> urls = new ArrayList<>();
        FakeTransport transport = new FakeTransport(url -> {
            urls.add(url);
            int offset = queryInt(url, "offset");
            int page = offset / 10;
            JSONArray cells = new JSONArray();
            for (int i = 0; i < 10; i++) {
                long id = 8800000000000000000L + page * 10 + i;
                cells.put(cell(video().put("series_id", String.valueOf(id)).put("title", "榜单" + id)));
            }
            JSONObject data = new JSONObject().put("has_more", page < 9).put("next_offset", offset + 10)
                    .put("session_id", "server-session").put("rank_version", "9")
                    .put("cell_view", new JSONObject().put("cell_data", cells)
                            .put("has_more", page < 9).put("next_offset", offset + 10));
            if (page == 0) data.getJSONObject("cell_view")
                    .put("cell_selector", selector("human", "human_hot_play", "gender_male", "date_202611"));
            return new Api.Reply(200, new JSONObject().put("code", 0).put("data", data).toString());
        });
        Api api = new Api(transport, null, () -> new String[]{"d", "i", "c", "", ""},
                () -> Api.Credentials.EMPTY, (url, headers, body) -> { }, () -> 0L);
        List<Api.Series> rows = api.rank("short_play", "hot", 99, "gender_male,cate_739", "date_202611");
        assertEquals(99, rows.size());
        assertEquals(1, rows.get(0).rank);
        assertEquals(99, rows.get(98).rank);
        assertEquals(10, urls.size());
        for (int i = 0; i < urls.size(); i++) {
            assertTrue(urls.get(i).contains("selected_items=human"));
            assertTrue(urls.get(i).contains("sub_selected_items=human_hot_play"));
            assertTrue(urls.get(i).contains("panel_selected_items=gender_male%2Ccate_739")
                    || urls.get(i).contains("panel_selected_items=gender_male,cate_739"));
            assertTrue(urls.get(i).contains("background_selected_items=date_202611"));
            if (i > 0) {
                assertTrue(urls.get(i).contains("session_id=server-session"));
                assertTrue(urls.get(i).contains("rank_version=9"));
            }
        }
        assertEquals("gender_female", api.rankPanel("short_play", "hot").groups.get(0).items.get(0).id);
    }

    @Test public void supplementEndpointsMapRatingCommentsCastAndProducerIndependently() throws Exception {
        Api api = new Api(new FakeTransport(url -> { throw new IOException("unused"); }), null,
                () -> new String[]{"d", "i", "c", "", ""}, () -> Api.Credentials.EMPTY,
                (url, headers, body) -> { }, () -> 0L);
        List<String> paths = new ArrayList<>();
        Api.SeriesSupplement extra = api.seriesSupplement("7708355462780947518", 6000,
                (path, query, connect, read) -> {
                    paths.add(path + "?" + query);
                    if (path.contains("novel_comment")) {
                        assertEquals("7708355462780947518", query.get("book_id"));
                        return new JSONObject().put("code", 0).put("data", new JSONObject()
                                .put("book_info", new JSONObject().put("score", "8.6"))
                                .put("score_cnt", 937).put("comment_cnt", 698));
                    }
                    assertEquals("7708355462780947518", query.get("series_id"));
                    assertEquals("3", query.get("list_type"));
                    return new JSONObject().put("code", 0).put("data", new JSONObject()
                            .put("main_creator_user_list", new JSONArray()
                                    .put(new JSONObject().put("group_type", "主演").put("ugc_user_infos", new JSONArray()
                                            .put(new JSONObject().put("base_info", new JSONObject()
                                                    .put("user_name", "方洛").put("user_avatar", "a")
                                                    .put("description", "男主")))))
                                    .put(new JSONObject().put("group_type", "配角").put("ugc_user_infos", new JSONArray()
                                            .put(new JSONObject().put("base_info", new JSONObject()
                                                    .put("user_name", "楚涵雅").put("user_avatar", "b")
                                                    .put("description", "女主")))))
                                    .put(new JSONObject().put("group_type", "出品方").put("ugc_user_infos", new JSONArray()
                                            .put(new JSONObject().put("base_info", new JSONObject()
                                                    .put("user_name", "点燃剧场").put("user_avatar", "p")))))));
                });
        assertEquals(2, paths.size());
        assertEquals("8.6", extra.score);
        assertEquals(937, extra.scoreCount);
        assertEquals(698, extra.commentCount);
        assertEquals("点燃剧场", extra.producer);
        assertEquals("p", extra.producerAvatar);
        assertEquals(2, extra.cast.size());
        assertEquals("主演", extra.cast.get(0).type);
        assertEquals("", extra.cast.get(0).role);
        Api.Series row = new Api.Series();
        Api.Series.applySupplement(row, extra);
        assertEquals("8.6分", row.scoreDisplay());
        assertEquals("937人评分", row.scoreCountDisplay());
        assertEquals("698", row.detailCommentDisplay());
        assertTrue(row.castLine().contains("方洛"));
        assertFalse(row.castLine().contains("男主"));
    }

    @Test public void supplementFailuresDoNotDiscardTheOtherEndpoint() throws Exception {
        Api api = new Api(new FakeTransport(url -> { throw new IOException("unused"); }), null,
                () -> new String[]{"d", "i", "c", "", ""}, () -> Api.Credentials.EMPTY,
                (url, headers, body) -> { }, () -> 0L);
        Api.SeriesSupplement extra = api.seriesSupplement("7708355462780947518", 6000,
                (path, query, connect, read) -> {
                    if (path.contains("novel_comment")) throw new IOException("rating unavailable");
                    return new JSONObject().put("code", 0).put("data", new JSONObject()
                            .put("main_creator_user_list", new JSONArray().put(new JSONObject()
                                    .put("group_type", "主演").put("ugc_user_infos", new JSONArray()
                                            .put(new JSONObject().put("base_info", new JSONObject()
                                                    .put("user_name", "方洛")))))));
                });
        assertTrue(extra.score.isEmpty());
        assertEquals(0, extra.scoreCount);
        assertEquals(1, extra.cast.size());
    }

    @Test public void zeroRatingInSupplementIsIgnored() throws Exception {
        Api api = new Api(new FakeTransport(url -> { throw new IOException("unused"); }), null,
                () -> new String[]{"d", "i", "c", "", ""}, () -> Api.Credentials.EMPTY,
                (url, headers, body) -> { }, () -> 0L);
        Api.SeriesSupplement extra = api.seriesSupplement("7708355462780947518", 6000,
                (path, query, connect, read) -> {
                    if (path.contains("novel_comment")) {
                        return new JSONObject().put("code", 0).put("data", new JSONObject()
                                .put("book_info", new JSONObject().put("score", "0"))
                                .put("score_cnt", 0).put("comment_cnt", 0));
                    }
                    return new JSONObject().put("code", 0).put("data", new JSONObject());
                });
        assertTrue(extra.score.isEmpty());
        assertTrue(extra.isEmpty());
    }

    @Test(expected = IllegalArgumentException.class) public void seriesHasNoInventedHotPlayBoard() {
        Api.rankQuery("series", "hot", 0, "s");
    }

    @Test public void albumOpensTheOfficialFirstSeasonAndKeepsSeasonAndRecommendationLabels() throws Exception {
        JSONObject video = video().put("jump_schema", "dragon8662://videoDetail?video_series_id=7691938290202577944")
                .put("sub_title_list", new JSONArray().put(new JSONObject().put("content", "漫剧"))
                        .put(new JSONObject().put("content", "更新至第3季")))
                .put("rec_text_item", new JSONObject().put("RecommendText", "994万推荐"));
        Api.RankPage page = Api.rankPage(reply(new JSONArray().put(cell(video)), true, 10), "series", 0);
        assertEquals(1, page.items.size());
        Api.Series row = page.items.get(0);
        assertEquals("7691938290202577944", row.seriesId);
        assertEquals(0, row.episodeCount);
        assertEquals("漫剧 · 更新至第3季", row.category);
        assertEquals("994万推荐", row.hot);
        assertTrue(page.hasMore);
        assertEquals(10, page.nextOffset);
    }

    @Test public void invalidRoutesCannotReplaceThePlayableSeriesId() throws Exception {
        String[] routes = {"https://videoDetail?video_series_id=123", "dragon8662://other?video_series_id=123",
                "dragon8662://videoDetail?video_series_id=wrong", "dragon8662://videoDetail?other_id=123"};
        for (String route : routes) {
            Api.Series row = Api.rankPage(reply(new JSONArray().put(cell(video().put("jump_schema", route))), false, 1), "series", 0).items.get(0);
            assertEquals("7708355462780947518", row.seriesId);
            assertEquals(207, row.episodeCount);
        }
    }

    @Test public void comicDoesNotApplyTheSeriesAlbumEntryRoute() throws Exception {
        JSONObject video = video().put("jump_schema", "dragon8662://videoDetail?video_series_id=7691938290202577944");
        Api.Series row = Api.rankPage(reply(new JSONArray().put(cell(video)), false, 1), "comic", 0).items.get(0);
        assertEquals("7708355462780947518", row.seriesId);
        assertEquals(207, row.episodeCount);
    }

    @Test public void rawRowsAdvanceTheCursorEvenWhenDeduplicatedOrInvalid() throws Exception {
        JSONArray cells = new JSONArray().put(cell(video())).put(new JSONObject()).put(cell(video()));
        JSONObject response = reply(cells, true, 0);
        response.getJSONObject("data").getJSONObject("cell_view").remove("next_offset");
        Api.RankPage page = Api.rankPage(response, "series", 20);
        assertEquals(1, page.items.size());
        assertEquals(23, page.nextOffset);
        assertTrue(page.hasMore);
        response.getJSONObject("data").getJSONObject("cell_view").put("next_offset", 20);
        assertFalse(Api.rankPage(response, "series", 20).hasMore);
    }

    @Test public void validEmptyBoardIsDifferentFromAnError() throws Exception {
        Api.RankPage page = Api.rankPage(reply(new JSONArray(), false, 0), "series", 0);
        assertTrue(page.items.isEmpty());
        assertFalse(page.hasMore);
    }

    @Test(expected = IOException.class) public void businessFailureIsReportedForRetry() throws Exception {
        Api.rankPage(new JSONObject().put("code", 1020), "series", 0);
    }

    @Test(expected = IOException.class) public void malformedSuccessIsReportedForRetry() throws Exception {
        Api.rankPage(new JSONObject().put("code", 0).put("data", new JSONObject()), "series", 0);
    }

    private JSONObject video() throws Exception {
        return new JSONObject().put("series_id", "7708355462780947518")
                .put("title", "受控系列剧").put("episode_cnt", 207);
    }
    private JSONObject cell(JSONObject video) throws Exception {
        return new JSONObject().put("video_data", new JSONArray().put(video));
    }
    private JSONObject reply(JSONArray cells, boolean more, int next) throws Exception {
        return new JSONObject().put("code", 0).put("data", new JSONObject().put("cell_view",
                new JSONObject().put("cell_data", cells).put("has_more", more).put("next_offset", next)));
    }
    private JSONObject selector(String outerId, String subId, String panelId, String backgroundId) throws Exception {
        JSONObject panel = new JSONObject().put("inner_rows", new JSONArray().put(new JSONObject()
                .put("row_name", "综合").put("type", "other").put("items", new JSONArray()
                        .put(new JSONObject().put("show_name", "女频").put("selector_item_id", "gender_female"))
                        .put(new JSONObject().put("show_name", "男频").put("selector_item_id", panelId)))));
        JSONObject background = new JSONObject().put("inner_rows", new JSONArray().put(new JSONObject()
                .put("row_name", "榜单月份").put("type", "month").put("items", new JSONArray()
                        .put(new JSONObject().put("show_name", "11月").put("selector_item_id", backgroundId)))));
        JSONObject board = new JSONObject().put("selector_item_id", subId)
                .put("panel_selector", panel).put("background_selector", background);
        JSONObject category = new JSONObject().put("selector_item_id", outerId)
                .put("sub_cell_selector", new JSONObject().put("outer_row",
                        new JSONObject().put("items", new JSONArray().put(board))));
        return new JSONObject().put("outer_row", new JSONObject()
                .put("items", new JSONArray().put(category)));
    }
    private static int queryInt(String url, String name) throws Exception {
        String query = new URL(url).getQuery();
        if (query == null) return 0;
        for (String part : query.split("&")) {
            String[] pair = part.split("=", 2);
            if (pair.length == 2 && name.equals(pair[0])) return Integer.parseInt(pair[1]);
        }
        return 0;
    }

    private interface Responder { Api.Reply respond(String url) throws Exception; }

    private static final class FakeTransport implements Api.Transport {
        final Responder responder;
        FakeTransport(Responder responder) { this.responder = responder; }
        @Override public Api.Reply get(String url, Map<String, String> headers,
                                       cn.hongguo.tv.net.Http.Signer signer) throws IOException {
            if (signer != null) signer.sign(url, headers, null);
            try { return responder.respond(url); }
            catch (IOException error) { throw error; }
            catch (Exception error) { throw new IOException(error); }
        }
        @Override public Api.Reply post(String url, Map<String, String> headers, byte[] body,
                                        cn.hongguo.tv.net.Http.Signer signer) throws IOException {
            if (signer != null) signer.sign(url, headers, body);
            try { return responder.respond(url); }
            catch (IOException error) { throw error; }
            catch (Exception error) { throw new IOException(error); }
        }
    }

    @Test public void dataLevelPaginationFieldsAreUsedWhenCellViewOmitsThem() throws Exception {
        JSONObject reply = new JSONObject().put("code", 0).put("data", new JSONObject()
                .put("cell_view", new JSONObject().put("cell_data", new JSONArray().put(cell(video()))))
                .put("has_more", true).put("next_offset", 21));
        Api.RankPage page = Api.rankPage(reply, "series", 20);
        assertEquals(1, page.items.size());
        assertEquals(21, page.nextOffset);
        assertTrue(page.hasMore);
    }

    @Test public void serverIssuedContinuationIsReadFromDataThenCellView() throws Exception {
        JSONObject reply = new JSONObject().put("code", 0).put("data", new JSONObject()
                .put("session_id", "server-session").put("rank_version", "7")
                .put("cell_view", new JSONObject().put("cell_data", new JSONArray()).put("session_id", "ignored")));
        JSONObject continuation = Api.rankContinuation(reply);
        assertEquals("server-session", continuation.optString("session_id"));
        assertEquals("7", continuation.optString("rank_version"));
    }

    @Test public void metricsParseExpectationReservationAndNeverRelabelSharesAsLikes() throws Exception {
        JSONObject video = video()
                .put("rec_text_item", new JSONObject().put("RecommendText", "1452万期待"))
                .put("secondary_info_list", new JSONArray()
                        .put(new JSONObject().put("content", "454.2万人预约"))
                        .put(new JSONObject().put("rec_type", 0).put("content", "12.3万分享"))
                        .put(new JSONObject().put("rec_type", 50).put("content", "4373万热度"))
                        .put(new JSONObject().put("rec_type", 21).put("content", "评分8.6")));
        Api.Series row = Api.rankPage(reply(new JSONArray().put(cell(video)), false, 1),
                "short_play", 0).items.get(0);
        assertEquals("1452万期待", row.expectText);
        assertEquals("454.2万人预约", row.reserveText);
        assertEquals("", row.likeText);
        assertEquals("4373万热度", row.heatText);
        assertEquals("4373万热度", row.cardMetricLine());
        assertEquals("8.6", row.score);
        assertTrue(row.metricLine().contains("1452万期待"));
        assertTrue(row.metricLine().contains("454.2万人预约"));
        assertEquals("4373万热度", row.primaryMetric());

        Api.Series onlyExpect = Api.rankPage(reply(new JSONArray().put(cell(video()
                .put("rec_text_item", new JSONObject().put("RecommendText", "1452万期待")))),
                false, 1), "short_play", 0).items.get(0);
        assertEquals("1452万期待", onlyExpect.primaryMetric());
        assertEquals("1452万期待", onlyExpect.cardMetricLine());
        assertEquals("", onlyExpect.secondaryMetricLine());
    }

    @Test public void browseCellHotValueFallsBackWhileSeasonAndHotNoiseStayOutOfTags() throws Exception {
        JSONObject row = new JSONObject().put("series_id", "7708355462780947518").put("title", "测试")
                .put("sub_title_list", new JSONArray()
                        .put(new JSONObject().put("content", "第1季").put("data_type", 0))
                        .put(new JSONObject().put("content", "1234.5万").put("data_type", 27))
                        .put(new JSONObject().put("content", "奇幻").put("data_type", 3)));
        JSONObject data = new JSONObject().put("video_data", new JSONArray().put(row));
        Api.Series series = Api.browsePage(new JSONObject().put("code", 0).put("data", data), 0, 18)
                .items.get(0);
        assertEquals("1234.5万热度", series.heatText);
        assertEquals(1, series.tags.size());
        assertEquals("奇幻", series.tags.get(0));
    }

    @Test public void seasonLabelCastAndHotValueAreExcludedFromRankCategoryAndTags() throws Exception {
        JSONObject video = video().put("sub_title_list", new JSONArray()
                .put(new JSONObject().put("content", "第1季").put("data_type", 0))
                .put(new JSONObject().put("content", "更新至第3季"))
                .put(new JSONObject().put("content", "方洛").put("data_type", 23))
                .put(new JSONObject().put("content", "奇幻").put("data_type", 3))
                .put(new JSONObject().put("content", "红果热度值 4398万").put("data_type", 27)));
        Api.Series row = Api.rankPage(reply(new JSONArray().put(cell(video)), false, 1),
                "short_play", 0).items.get(0);
        assertEquals("更新至第3季 · 奇幻", row.category);
        assertEquals(1, row.tags.size());
        assertEquals("奇幻", row.tags.get(0));
    }

    @Test public void rankCursorStreamsSmallBatchesAndContinuesWithTheSameSession() throws Exception {
        List<String> urls = new ArrayList<>();
        FakeTransport transport = new FakeTransport(url -> {
            urls.add(url);
            int offset = queryInt(url, "offset");
            int page = offset / 10;
            JSONArray cells = new JSONArray();
            for (int i = 0; i < 10; i++) {
                long id = 8800000000000000000L + page * 10 + i;
                cells.put(cell(video().put("series_id", String.valueOf(id)).put("title", "榜单" + id)));
            }
            JSONObject data = new JSONObject().put("has_more", page < 4).put("next_offset", offset + 10)
                    .put("session_id", "server-session").put("rank_version", "9")
                    .put("cell_view", new JSONObject().put("cell_data", cells)
                            .put("has_more", page < 4).put("next_offset", offset + 10));
            return new Api.Reply(200, new JSONObject().put("code", 0).put("data", data).toString());
        });
        Api api = new Api(transport, null, () -> new String[]{"d", "i", "c", "", ""},
                () -> Api.Credentials.EMPTY, (url, headers, body) -> { }, () -> 0L);
        Api.RankCursor cursor = api.openRank("short_play", "hot", "", "");
        List<Api.Series> first = cursor.next(10);
        assertEquals(10, first.size());
        assertEquals(1, first.get(0).rank);
        assertFalse(cursor.done());
        assertEquals(1, urls.size());

        List<Api.Series> second = cursor.next(27);
        assertTrue("a page granular batch may exceed the requested size", second.size() >= 27);
        assertEquals(11, second.get(0).rank);
        assertTrue(urls.get(1).contains("session_id=server-session"));
        assertTrue(urls.get(1).contains("rank_version=9"));

        java.util.Set<String> ids = new java.util.HashSet<>();
        for (Api.Series series : first) assertTrue(ids.add(series.seriesId));
        for (Api.Series series : second) assertTrue(ids.add(series.seriesId));
        int guard = 0;
        while (!cursor.done() && guard++ < 10) {
            for (Api.Series series : cursor.next(27)) assertTrue(ids.add(series.seriesId));
        }
        assertTrue(cursor.done());
        assertTrue(cursor.next(27).isEmpty());
        assertEquals(50, ids.size());
        assertEquals(5, urls.size());
    }

    @Test public void rankCursorMarksEmptyOrSinglePageBoardsDone() throws Exception {
        List<String> urls = new ArrayList<>();
        FakeTransport transport = new FakeTransport(url -> {
            urls.add(url);
            JSONArray cells = new JSONArray().put(cell(video()));
            return new Api.Reply(200, new JSONObject().put("code", 0).put("data",
                    new JSONObject().put("cell_view", new JSONObject().put("cell_data", cells)
                            .put("has_more", false).put("next_offset", 1))).toString());
        });
        Api api = new Api(transport, null, () -> new String[]{"d", "i", "c", "", ""},
                () -> Api.Credentials.EMPTY, (url, headers, body) -> { }, () -> 0L);
        Api.RankCursor cursor = api.openRank("series", "recommend", "", "");
        assertEquals(1, cursor.next(10).size());
        assertTrue(cursor.done());
        assertTrue(cursor.next(10).isEmpty());
        assertEquals(1, urls.size());
    }
}
