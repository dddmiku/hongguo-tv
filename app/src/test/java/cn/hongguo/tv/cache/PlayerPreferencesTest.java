package cn.hongguo.tv.cache;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;

import cn.hongguo.tv.api.Api;

import static org.junit.Assert.*;

public class PlayerPreferencesTest {

    @Test
    public void constantsAndDefaultsMatchContract() {
        assertEquals("cn.hongguo.tv.ui.PlayerActivity", PlayerPreferences.PREFS_PLAYER);
        assertEquals("hg_progress", PlayerPreferences.PREFS_PROGRESS);
        assertEquals("hg_tv_settings", PlayerPreferences.PREFS_SETTINGS);

        assertArrayEquals(new String[]{"1080p", "720p", "480p"}, PlayerPreferences.QUALITY_LABELS);
        assertArrayEquals(new String[]{"1×", "1.25×", "1.5×", "2×"}, PlayerPreferences.SPEED_LABELS);
        assertArrayEquals(new String[]{"适应", "填充", "拉伸"}, PlayerPreferences.ASPECT_LABELS);
        assertArrayEquals(new int[]{512, 1024, 2048, 4096}, PlayerPreferences.CACHE_MB_OPTIONS);

        assertEquals(0, PlayerPreferences.DEFAULT_QUALITY);
        assertEquals(0, PlayerPreferences.DEFAULT_SPEED);
        assertEquals(0, PlayerPreferences.DEFAULT_ASPECT);
        assertTrue(PlayerPreferences.DEFAULT_AUTOPLAY);
        assertEquals(2048, PlayerPreferences.DEFAULT_MEDIA_CACHE_MB);
        assertTrue(PlayerPreferences.DEFAULT_AUTO_CHECK_UPDATE);
    }

    @Test
    public void clampBoundsForQualitySpeedAndAspect() {
        assertEquals(0, PlayerPreferences.clampQuality(-5));
        assertEquals(0, PlayerPreferences.clampQuality(0));
        assertEquals(1, PlayerPreferences.clampQuality(1));
        assertEquals(2, PlayerPreferences.clampQuality(2));
        assertEquals(2, PlayerPreferences.clampQuality(99));

        assertEquals(0, PlayerPreferences.clampSpeed(-1));
        assertEquals(0, PlayerPreferences.clampSpeed(0));
        assertEquals(2, PlayerPreferences.clampSpeed(2));
        assertEquals(3, PlayerPreferences.clampSpeed(3));
        assertEquals(3, PlayerPreferences.clampSpeed(10));

        assertEquals(0, PlayerPreferences.clampAspect(-3));
        assertEquals(0, PlayerPreferences.clampAspect(0));
        assertEquals(1, PlayerPreferences.clampAspect(1));
        assertEquals(2, PlayerPreferences.clampAspect(2));
        assertEquals(2, PlayerPreferences.clampAspect(8));
    }

    @Test
    public void cacheLimitNormalizationAndBytesConversion() {
        assertEquals(512, PlayerPreferences.normalizeCacheMb(512));
        assertEquals(1024, PlayerPreferences.normalizeCacheMb(1024));
        assertEquals(2048, PlayerPreferences.normalizeCacheMb(2048));
        assertEquals(4096, PlayerPreferences.normalizeCacheMb(4096));

        // 非法或越界档位回退默认 2048 MB
        assertEquals(2048, PlayerPreferences.normalizeCacheMb(0));
        assertEquals(2048, PlayerPreferences.normalizeCacheMb(-512));
        assertEquals(2048, PlayerPreferences.normalizeCacheMb(768));
        assertEquals(2048, PlayerPreferences.normalizeCacheMb(8192));

        assertEquals(512L * 1024L * 1024L, PlayerPreferences.bytesForCacheMb(512));
        assertEquals(2048L * 1024L * 1024L, PlayerPreferences.bytesForCacheMb(2048));
        assertEquals(4096L * 1024L * 1024L, PlayerPreferences.bytesForCacheMb(4096));
        assertEquals(2048L * 1024L * 1024L, PlayerPreferences.bytesForCacheMb(-1));

        assertEquals("512 MB", PlayerPreferences.formatCacheOptionLabel(512));
        assertEquals("1 GB", PlayerPreferences.formatCacheOptionLabel(1024));
        assertEquals("2 GB", PlayerPreferences.formatCacheOptionLabel(2048));
        assertEquals("4 GB", PlayerPreferences.formatCacheOptionLabel(4096));
        assertEquals("2 GB", PlayerPreferences.formatCacheOptionLabel(999));
    }

    @Test
    public void formatBytesAndUsagePercent() {
        assertEquals("0 B", PlayerPreferences.formatBytes(-10));
        assertEquals("0 B", PlayerPreferences.formatBytes(0));
        assertEquals("512 B", PlayerPreferences.formatBytes(512));
        assertEquals("1023 B", PlayerPreferences.formatBytes(1023));
        assertEquals("1.0 KB", PlayerPreferences.formatBytes(1024));
        assertEquals("1.5 KB", PlayerPreferences.formatBytes(1536));
        assertEquals("1.0 MB", PlayerPreferences.formatBytes(1024L * 1024L));
        assertEquals("12.5 MB", PlayerPreferences.formatBytes(12L * 1024L * 1024L + 512L * 1024L));
        assertEquals("1.00 GB", PlayerPreferences.formatBytes(1024L * 1024L * 1024L));
        assertEquals("2.50 GB", PlayerPreferences.formatBytes(2560L * 1024L * 1024L));

        assertEquals(0, PlayerPreferences.cacheUsagePercent(-1, 100));
        assertEquals(0, PlayerPreferences.cacheUsagePercent(0, 100));
        assertEquals(0, PlayerPreferences.cacheUsagePercent(50, 0));
        assertEquals(0, PlayerPreferences.cacheUsagePercent(50, -10));
        assertEquals(25, PlayerPreferences.cacheUsagePercent(256, 1024));
        assertEquals(100, PlayerPreferences.cacheUsagePercent(1024, 1024));
        assertEquals(100, PlayerPreferences.cacheUsagePercent(4096, 1024));
    }

    @Test
    public void nullContextReturnsDefaultsSafely() {
        assertEquals(0, PlayerPreferences.quality(null));
        assertEquals(0, PlayerPreferences.speed(null));
        assertEquals(0, PlayerPreferences.aspectMode(null));
        assertTrue(PlayerPreferences.autoplay(null));
        assertEquals(2048, PlayerPreferences.mediaCacheLimitMb(null));
        assertEquals(2048L * 1024L * 1024L, PlayerPreferences.mediaCacheMaxBytes(null));
        assertTrue(PlayerPreferences.autoCheckUpdate(null));

        // 写操作遇到 null 不抛异常
        PlayerPreferences.setQuality(null, 2);
        PlayerPreferences.setSpeed(null, 3);
        PlayerPreferences.setAspectMode(null, 1);
        PlayerPreferences.setAutoplay(null, false);
        PlayerPreferences.setMediaCacheLimitMb(null, 512);
        PlayerPreferences.setAutoCheckUpdate(null, false);
        assertEquals(0L, CoverDiskCache.usedBytes(null));
        CoverDiskCache.clear(null);
    }

    @Test
    public void detailAndCatalogCachesTrackUsedBytesAndClear() throws Exception {
        Path detailDir = Files.createTempDirectory("hg-detail-stats");
        Path catalogDir = Files.createTempDirectory("hg-catalog-stats");
        try {
            DetailCache detailCache = new DetailCache(detailDir.toFile());
            assertEquals(0L, detailCache.usedBytes());
            String sid = "7708355462780947518";
            JSONObject video = new JSONObject().put("series_id", sid).put("series_title", "测试剧")
                    .put("episode_cnt", 1).put("video_list", new JSONArray()
                            .put(new JSONObject().put("vid", "11223344").put("vid_index", 1).put("title", "第1集")));
            JSONObject resp = new JSONObject().put("code", 0).put("data",
                    new JSONObject().put(sid, new JSONObject().put("series_id", sid).put("video_data", video)));
            assertTrue(detailCache.put(sid, resp));
            assertTrue(detailCache.usedBytes() > 0L);
            detailCache.clear();
            assertEquals(0L, detailCache.usedBytes());
            assertNull(detailCache.get(sid));

            CatalogRepository catalog = new CatalogRepository(catalogDir.toFile());
            assertEquals(0L, catalog.usedBytes());
            Api.Series s = new Api.Series();
            s.seriesId = sid;
            s.title = "测试剧";
            catalog.save(0, "", "hot_score", Collections.singletonList(s));
            assertTrue(catalog.usedBytes() > 0L);
            catalog.clear();
            assertEquals(0L, catalog.usedBytes());
            assertTrue(catalog.cached(0, "", "hot_score").isEmpty());
        } finally {
            deleteDirectory(detailDir.toFile());
            deleteDirectory(catalogDir.toFile());
        }
    }

    private static void deleteDirectory(File dir) {
        File[] files = dir.listFiles();
        if (files != null) {
            for (File f : files) {
                f.delete();
            }
        }
        dir.delete();
    }
}
