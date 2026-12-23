package cn.hongguo.tv.cache;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import static org.junit.Assert.*;

public class DetailCacheTest {
    private static final String SID = "7708355462780947518";
    private Path dir;

    @Before public void setUp() throws Exception {
        dir = Files.createTempDirectory("hg-detail-test");
    }

    @After public void tearDown() throws Exception {
        File[] files = dir.toFile().listFiles();
        if (files != null) for (File f : files) f.delete();
        Files.deleteIfExists(dir);
    }

    private static JSONObject response(String sid, String title) throws Exception {
        JSONObject video = new JSONObject().put("series_id", sid).put("series_title", title)
                .put("series_intro", "官方简介").put("series_cover", "https://example.invalid/c.jpg")
                .put("episode_cnt", 2).put("video_list", new JSONArray()
                        .put(new JSONObject().put("vid", "11223344").put("vid_index", 1).put("title", "第1集"))
                        .put(new JSONObject().put("vid", "11223345").put("vid_index", 2).put("title", "第2集")));
        return new JSONObject().put("code", 0).put("data",
                new JSONObject().put(sid, new JSONObject().put("series_id", sid).put("video_data", video)));
    }

    @Test public void validDetailIsCachedFreshAndSurvivesReopen() throws Exception {
        DetailCache cache = new DetailCache(dir.toFile());
        assertTrue(DetailCache.usable(SID, response(SID, "测试剧")));
        assertTrue(cache.put(SID, response(SID, "测试剧")));
        DetailCache.Entry entry = new DetailCache(dir.toFile()).get(SID);
        assertNotNull(entry);
        assertTrue(entry.fresh);
        assertEquals("测试剧", entry.response.getJSONObject("data").getJSONObject(SID)
                .getJSONObject("video_data").optString("series_title"));
    }

    @Test public void staleEntryIsReturnedWithFreshFalse() throws Exception {
        DetailCache cache = new DetailCache(dir.toFile());
        assertTrue(cache.put(SID, response(SID, "测试剧")));
        File file = cache.file(SID);
        JSONObject wrapper = new JSONObject(new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8));
        wrapper.put("at", System.currentTimeMillis() - DetailCache.FRESH_MS - 1000);
        Files.write(file.toPath(), wrapper.toString().getBytes(StandardCharsets.UTF_8));
        DetailCache.Entry entry = new DetailCache(dir.toFile()).get(SID);
        assertNotNull(entry);
        assertFalse(entry.fresh);
    }

    @Test public void expiredEntryIsDeleted() throws Exception {
        DetailCache cache = new DetailCache(dir.toFile());
        assertTrue(cache.put(SID, response(SID, "测试剧")));
        File file = cache.file(SID);
        JSONObject wrapper = new JSONObject(new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8));
        wrapper.put("at", System.currentTimeMillis() - 15L * 86400000);
        Files.write(file.toPath(), wrapper.toString().getBytes(StandardCharsets.UTF_8));
        assertNull(new DetailCache(dir.toFile()).get(SID));
        assertFalse(file.exists());
    }

    @Test public void invalidEmptyOrMismatchedDetailsAreNeverStored() throws Exception {
        DetailCache cache = new DetailCache(dir.toFile());
        assertFalse(DetailCache.usable(SID, new JSONObject().put("code", 1020)));
        assertFalse(DetailCache.usable(SID, new JSONObject().put("code", 0).put("data", new JSONObject())));
        assertFalse(DetailCache.usable(SID, response("7708355462780947519", "别人的剧")));
        assertFalse(cache.put(SID, new JSONObject().put("code", 1020)));
        assertFalse(cache.put(SID, new JSONObject().put("code", 0).put("data", new JSONObject())));
        assertNull(cache.get(SID));
    }
}
