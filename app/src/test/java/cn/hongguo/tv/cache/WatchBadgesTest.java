package cn.hongguo.tv.cache;

import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import org.junit.Test;
import static org.junit.Assert.*;

public class WatchBadgesTest {
    private static Map<String, Set<Integer>> family(String title, Integer... seasons) {
        Map<String, Set<Integer>> families = new HashMap<>();
        Set<Integer> set = new HashSet<>();
        Collections.addAll(set, seasons);
        families.put(WatchBadges.familyKey(title), set);
        return families;
    }

    @Test public void seasonTitlesNormalizeAndExtractChineseArabicAndBracketNumbers() {
        assertEquals("某某", WatchBadges.familyKey("某某第二季"));
        assertEquals(2, WatchBadges.seasonOf("某某第二季"));
        assertEquals("某某", WatchBadges.familyKey("某某 第2季"));
        assertEquals(2, WatchBadges.seasonOf("某某 第2季"));
        assertEquals("某某", WatchBadges.familyKey("某某 (3)"));
        assertEquals(3, WatchBadges.seasonOf("某某 (3)"));
        assertEquals("某某", WatchBadges.familyKey("某某第２季"));
        assertEquals(2, WatchBadges.seasonOf("某某第２季"));
        assertEquals(1, WatchBadges.seasonOf("某某番外"));
        assertEquals("某某番外", WatchBadges.familyKey("某某番外"));
    }

    @Test public void completionRequiresLastEpisodeAndEndPosition() {
        assertTrue(WatchBadges.finished(159, 159, 100000, 100000));
        assertTrue(WatchBadges.finished(159, 159, 97000, 100000));
        assertFalse(WatchBadges.finished(159, 159, 96999, 100000));
        assertFalse(WatchBadges.finished(158, 159, 100000, 100000));
        assertFalse(WatchBadges.finished(159, 0, 100000, 100000));
        assertFalse(WatchBadges.finished(159, 159, 100000, 0));
    }

    @Test public void unwatchedSingleSeasonHasNoSeasonBadgeAndNoProgress() {
        WatchBadge badge = WatchBadges.compute(
                new WatchBadges.Query("7708355462780947518", "测试剧", 70), null,
                Collections.<String, Set<Integer>>emptyMap());
        assertFalse(badge.watched);
        assertEquals(70, badge.totalEpisodes);
        assertFalse(badge.multiSeason);
        assertEquals("", WatchBadges.seasonText(badge));
        assertEquals("", WatchBadges.summary(badge));
        assertEquals("", WatchBadges.stateText(badge));
        assertEquals(0, WatchBadges.percent(badge));
    }

    @Test public void unseenCurrentSeasonStillShowsTheWatchedSeasonOfTheSameSeries() {
        WatchBadge badge = WatchBadges.compute(
                new WatchBadges.Query("7708355462780947519", "星光第三季", 80), null,
                family("星光第一季", 1, 2));
        assertFalse(badge.watched);
        assertTrue(badge.multiSeason);
        assertEquals(2, badge.watchedSeason);
        assertEquals("看到第2季", WatchBadges.seasonText(badge));
        assertEquals("看到第2季", WatchBadges.summary(badge));
        assertEquals("", WatchBadges.posterStateText(badge));
    }

    @Test public void multiSeasonWatchingShowsSeasonAndEpisodeProgress() {
        WatchBadges.Row row = new WatchBadges.Row();
        row.title = "星光第二季";
        row.episode = 30; row.total = 80; row.duration = 100000; row.position = 40000;
        WatchBadge badge = WatchBadges.compute(
                new WatchBadges.Query("7708355462780947520", "星光第二季", 80), row,
                family("星光第一季", 1, 2));
        assertTrue(badge.watched);
        assertFalse(badge.finished);
        assertEquals(2, badge.watchedSeason);
        assertEquals("看到第2季", WatchBadges.seasonText(badge));
        assertEquals("第30集/共80集", WatchBadges.progressText(badge));
        assertEquals("看到第30集", WatchBadges.stateText(badge));
        assertEquals("看到第2季 · 第30集/共80集", WatchBadges.summary(badge));
        assertEquals("", WatchBadges.posterStateText(badge));
        assertEquals(38, WatchBadges.percent(badge));
    }

    @Test public void finishedWorkShowsFinishedStateWithProgress() {
        WatchBadges.Row row = new WatchBadges.Row();
        row.title = "星光第二季";
        row.episode = 80; row.total = 80; row.duration = 100000; row.position = 100000;
        WatchBadge badge = WatchBadges.compute(
                new WatchBadges.Query("7708355462780947520", "星光第二季", 80), row,
                family("星光第一季", 1, 2));
        assertTrue(badge.finished);
        assertEquals("已看完", WatchBadges.stateText(badge));
        assertEquals("已看完", WatchBadges.posterStateText(badge));
        assertEquals("看到第2季 · 已看完 · 第80集/共80集", WatchBadges.summary(badge));
        assertEquals(100, WatchBadges.percent(badge));
    }

    @Test public void singleSeasonInProgressHasNoSeasonBadge() {
        WatchBadges.Row row = new WatchBadges.Row();
        row.title = "测试剧";
        row.episode = 12; row.total = 70; row.duration = 100000; row.position = 12000;
        WatchBadge badge = WatchBadges.compute(
                new WatchBadges.Query("7708355462780947518", "测试剧", 70), row,
                family("测试剧", 1));
        assertFalse(badge.multiSeason);
        assertEquals("", WatchBadges.seasonText(badge));
        assertEquals("第12集/共70集", WatchBadges.summary(badge));
        assertEquals("", WatchBadges.posterStateText(badge));
    }

    @Test public void missingStoredTotalFallsBackToCatalogEpisodeCount() {
        WatchBadges.Row row = new WatchBadges.Row();
        row.title = "测试剧";
        row.episode = 5; row.total = 0; row.duration = 100000; row.position = 10000;
        WatchBadge badge = WatchBadges.compute(
                new WatchBadges.Query("7708355462780947518", "测试剧", 60), row, null);
        assertEquals(60, badge.totalEpisodes);
        assertEquals("第5集/共60集", WatchBadges.progressText(badge));
        assertFalse(badge.finished);
    }

    @Test public void percentIsBoundedForShortAndLongPositions() {
        WatchBadge badge = new WatchBadge();
        badge.watched = true;
        badge.episode = 1;
        badge.totalEpisodes = 1000;
        assertEquals(2, WatchBadges.percent(badge));
        badge.episode = 2000;
        assertEquals(100, WatchBadges.percent(badge));
    }
}
