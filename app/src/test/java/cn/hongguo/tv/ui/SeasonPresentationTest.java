package cn.hongguo.tv.ui;

import cn.hongguo.tv.api.Api;
import cn.hongguo.tv.cache.SeasonRepository;

import org.junit.Test;

import java.lang.reflect.Constructor;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class SeasonPresentationTest {

    private static SeasonRepository.Season season(String id, int number, int count) throws Exception {
        Api.Series series = new Api.Series();
        series.seriesId = id;
        series.title = "测试第 " + number + " 季";
        series.episodeCount = count;
        Constructor<SeasonRepository.Season> constructor = SeasonRepository.Season.class
                .getDeclaredConstructor(int.class, Api.Series.class, int.class);
        constructor.setAccessible(true);
        return constructor.newInstance(number, series, count > 0 ? 1 : 0);
    }

    private static SeasonRepository.Overview overview(String currentId, boolean complete,
                                                       List<SeasonRepository.Season> items,
                                                       SeasonRepository.Season current,
                                                       SeasonRepository.Season next) throws Exception {
        Constructor<SeasonRepository.Overview> constructor = SeasonRepository.Overview.class
                .getDeclaredConstructor(String.class, String.class, String.class, List.class,
                        SeasonRepository.Season.class, SeasonRepository.Season.class,
                        boolean.class, boolean.class, String.class);
        constructor.setAccessible(true);
        return constructor.newInstance(currentId, items.size() > 1 ? "found" : "single", "official",
                items, current, next, false, complete, "mobile");
    }

    @Test public void reservedNonCurrentSeasonIsNeverRenderedOrSelectable() throws Exception {
        SeasonRepository.Season first = season("11111111", 1, 12);
        SeasonRepository.Season reserved = season("22222222", 2, 0);
        SeasonRepository.Season third = season("33333333", 3, 31);
        SeasonRepository.Overview overview = overview(first.series.seriesId, true,
                Arrays.asList(first, reserved, third), first, reserved);

        List<SeasonRepository.Season> visible = SeasonPresentation.visibleSeasons(
                overview, first.series.seriesId);
        assertEquals(2, visible.size());
        assertEquals(first.series.seriesId, visible.get(0).series.seriesId);
        assertEquals(third.series.seriesId, visible.get(1).series.seriesId);
        assertFalse(SeasonPresentation.isPlayable(reserved));
        assertEquals("即将上线", SeasonPresentation.episodeCountText(reserved.series.episodeCount));
        assertFalse(SeasonPresentation.detailCardText(reserved, false).contains("0 集"));
        assertFalse(SeasonPresentation.playerCellText(reserved, false).contains("0 集"));
        assertFalse(SeasonPresentation.playerDescription(reserved, false).contains("0 集"));
        assertNull(SeasonPresentation.playableNext(overview));
        assertFalse(SeasonPresentation.hideSeasonSection(overview, visible));
    }

    @Test public void currentReservationIsKeptButShownAsUpcoming() throws Exception {
        SeasonRepository.Season current = season("11111111", 1, 0);
        SeasonRepository.Overview overview = overview(current.series.seriesId, true,
                Arrays.asList(current), current, null);
        List<SeasonRepository.Season> visible = SeasonPresentation.visibleSeasons(
                overview, current.series.seriesId);
        assertEquals(1, visible.size());
        assertEquals(current.series.seriesId, visible.get(0).series.seriesId);
        assertTrue(SeasonPresentation.hideSeasonSection(overview, visible));
        String text = SeasonPresentation.detailCardText(current, true);
        assertTrue(text.contains("即将上线"));
        assertFalse(text.contains("0 集"));
        assertFalse(SeasonPresentation.detailDescription(current, true).contains("0 集"));
        assertFalse(SeasonPresentation.playerCellText(current, true).contains("0 集"));
        assertFalse(SeasonPresentation.playerDescription(current, true).contains("0 集"));
    }

    @Test public void onePlayableSeasonHidesSectionOnlyWhenOverviewIsComplete() throws Exception {
        SeasonRepository.Season current = season("11111111", 1, 12);
        List<SeasonRepository.Season> visible = new ArrayList<>();
        visible.add(current);
        assertTrue(SeasonPresentation.hideSeasonSection(
                overview(current.series.seriesId, true, visible, current, null), visible));
        assertFalse(SeasonPresentation.hideSeasonSection(
                overview(current.series.seriesId, false, visible, current, null), visible));
    }
}
