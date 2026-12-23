package cn.hongguo.tv.cache;

import cn.hongguo.tv.api.Api;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import static org.junit.Assert.*;

public class CatalogRepositoryTest {
    private Path dir;

    @Before public void setUp() throws Exception {
        dir = Files.createTempDirectory("hg-catalog-test");
    }

    @After public void tearDown() throws Exception {
        File[] files = dir.toFile().listFiles();
        if (files != null) for (File f : files) f.delete();
        Files.deleteIfExists(dir);
    }

    private static Api.Series sample() {
        Api.Series s = new Api.Series();
        s.seriesId = "7708355462780947518";
        s.title = "测试剧";
        s.cover = "https://p3-reading-sign.fqnovelpic.com/novel-pic/0123456789abcdef~tplv-a.image";
        s.intro = "简介";
        s.episodeCount = 159;
        s.rank = 3;
        s.hot = "993万推荐";
        s.category = "都市 · 逆袭";
        s.premiere = "今日上新";
        s.score = "8.6";
        s.scoreCount = 937;
        s.scoreCountText = "937人评分";
        s.heatCount = 43800000L;
        s.followCount = 613000L;
        s.commentCount = 698L;
        s.recommendText = "993万推荐";
        s.heatText = "4373万热度";
        s.likeText = "387.2万点赞";
        s.favoriteText = "61.3万收藏";
        s.expectText = "1452万期待";
        s.reserveText = "454.2万人预约";
        s.copyright = "版权方";
        s.producer = "出品方";
        s.producerAvatar = "avatar";
        s.status = "已完结";
        s.tags.add("都市");
        s.tags.add("逆袭");
        s.actors.add("方洛");
        Api.Series.Cast cast = new Api.Series.Cast();
        cast.name = "方洛"; cast.role = "男主"; cast.type = "主演"; cast.avatar = "a";
        s.cast.add(cast);
        return s;
    }

    @Test public void snapshotRoundTripKeepsEveryCardMetricTagAndCast() {
        CatalogRepository repository = new CatalogRepository(dir.toFile());
        repository.save(0, "cate_7", "hot_score", Collections.singletonList(sample()));
        List<Api.Series> restored = new CatalogRepository(dir.toFile()).cached(0, "cate_7", "hot_score");
        assertEquals(1, restored.size());
        Api.Series s = restored.get(0);
        assertEquals("7708355462780947518", s.seriesId);
        assertEquals("测试剧", s.title);
        assertEquals(159, s.episodeCount);
        assertEquals(3, s.rank);
        assertEquals("8.6", s.score);
        assertEquals(937, s.scoreCount);
        assertEquals("937人评分", s.scoreCountText);
        assertEquals(43800000L, s.heatCount);
        assertEquals(613000L, s.followCount);
        assertEquals(698L, s.commentCount);
        assertEquals("993万推荐", s.recommendText);
        assertEquals("4373万热度", s.heatText);
        assertEquals("387.2万点赞", s.likeText);
        assertEquals("61.3万收藏", s.favoriteText);
        assertEquals("1452万期待", s.expectText);
        assertEquals("454.2万人预约", s.reserveText);
        assertEquals("版权方", s.copyright);
        assertEquals("出品方", s.producer);
        assertEquals("已完结", s.status);
        assertEquals("今日上新", s.premiere);
        assertEquals(Arrays.asList("都市", "逆袭"), s.tags);
        assertEquals(Collections.singletonList("方洛"), s.actors);
        assertEquals(1, s.cast.size());
        assertEquals("男主", s.cast.get(0).role);
        assertEquals("主演", s.cast.get(0).type);
    }

    @Test public void emptySuccessReplyReplacesTheSavedSnapshot() {
        CatalogRepository repository = new CatalogRepository(dir.toFile());
        repository.save(0, "", "hot_score", Collections.singletonList(sample()));
        repository.save(0, "", "hot_score", Collections.<Api.Series>emptyList());
        assertTrue(repository.cached(0, "", "hot_score").isEmpty());
    }

    @Test public void queryKeysAreHashedSoSimilarThemesNeverCollide() {
        CatalogRepository repository = new CatalogRepository(dir.toFile());
        repository.save(0, "cate_1", "hot_score", Collections.singletonList(sample()));
        assertTrue(repository.cached(0, "cate1", "hot_score").isEmpty());
        assertEquals(1, repository.cached(0, "cate_1", "hot_score").size());
        assertNotEquals(repository.file(0, "cate_1", "hot_score").getName(),
                repository.file(0, "cate1", "hot_score").getName());
    }

    @Test public void corruptOrExpiredSnapshotsAreIgnored() throws Exception {
        CatalogRepository repository = new CatalogRepository(dir.toFile());
        File file = repository.file(0, "", "hot_score");
        Files.write(file.toPath(), "{not-json".getBytes(StandardCharsets.UTF_8));
        assertTrue(repository.cached(0, "", "hot_score").isEmpty());
        repository.save(0, "", "hot_score", Collections.singletonList(sample()));
        JSONObject data = new JSONObject(new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8));
        data.put("at", System.currentTimeMillis() - 15L * 86400000);
        Files.write(file.toPath(), data.toString().getBytes(StandardCharsets.UTF_8));
        assertTrue(repository.cached(0, "", "hot_score").isEmpty());
        assertFalse(file.exists());
    }

    @Test public void snapshotCountIsBoundedByPruningOldestFiles() {
        CatalogRepository repository = new CatalogRepository(dir.toFile());
        for (int i = 0; i < 70; i++) {
            repository.save(0, "", "sort-" + i, Collections.singletonList(sample()));
        }
        File[] files = dir.toFile().listFiles((d, name) -> name.endsWith(".json"));
        assertNotNull(files);
        assertTrue("catalog snapshot count should stay bounded, was " + files.length,
                files.length <= 60);
    }
}
