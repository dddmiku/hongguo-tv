package cn.hongguo.tv.cache;

import android.content.Context;
import cn.hongguo.tv.api.Api;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import org.json.JSONObject;

/**
 * Per-series episode-detail cache (raw upstream response), atomic JSON files
 * named by the series id hash. Entries are fresh for 5 minutes; older entries
 * (up to 14 days) may be shown while a background refresh runs. Invalid or
 * empty details are never written.
 */
public final class DetailCache {
    public static final long FRESH_MS = 5L * 60 * 1000;
    static final long MAX_AGE_MS = 14L * 86400000;
    static final int MAX_FILE_BYTES = 4 * 1024 * 1024;
    static final int MAX_FILES = 120;
    private static final int VERSION = 1;

    public static final class Entry {
        public final JSONObject response;
        public final boolean fresh;
        Entry(JSONObject response, boolean fresh) { this.response = response; this.fresh = fresh; }
    }

    private final File directory;

    public DetailCache(Context context) {
        this(new File(context.getCacheDir(), "detail-v1"));
    }

    public DetailCache(File directory) {
        this.directory = directory;
        if (!directory.isDirectory()) directory.mkdirs();
    }

    File file(String sid) {
        return new File(directory, CoverCacheKey.sha256("series\n" + sid) + ".json");
    }

    public synchronized Entry get(String sid) {
        if (sid == null || !sid.matches("[0-9]{8,24}")) return null;
        File source = file(sid);
        if (!source.isFile() || source.length() <= 0 || source.length() > MAX_FILE_BYTES) return null;
        byte[] payload;
        try (FileInputStream in = new FileInputStream(source)) {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int count;
            while ((count = in.read(buffer)) != -1) {
                bytes.write(buffer, 0, count);
                if (bytes.size() > MAX_FILE_BYTES) return null;
            }
            payload = bytes.toByteArray();
        } catch (Exception ignored) {
            return null;
        }
        try {
            JSONObject wrapper = new JSONObject(new String(payload, StandardCharsets.UTF_8));
            if (wrapper.optInt("version") != VERSION || !sid.equals(wrapper.optString("sid", ""))) return null;
            long at = wrapper.optLong("at", 0), now = System.currentTimeMillis();
            if (at <= 0 || at > now + 60000L || now - at > MAX_AGE_MS) {
                source.delete();
                return null;
            }
            JSONObject response = wrapper.optJSONObject("response");
            if (response == null) return null;
            source.setLastModified(now);
            return new Entry(response, now - at <= FRESH_MS);
        } catch (Exception ignored) {
            return null;
        }
    }

    public synchronized boolean put(String sid, JSONObject response) {
        if (sid == null || !sid.matches("[0-9]{8,24}") || !usable(sid, response)) return false;
        if (!directory.isDirectory() && !directory.mkdirs()) return false;
        File dst = file(sid), part = new File(dst.getPath() + ".part");
        try {
            JSONObject wrapper = new JSONObject().put("version", VERSION)
                    .put("at", System.currentTimeMillis()).put("sid", sid).put("response", response);
            byte[] payload = wrapper.toString().getBytes(StandardCharsets.UTF_8);
            if (payload.length > MAX_FILE_BYTES) return false;
            try (FileOutputStream out = new FileOutputStream(part)) {
                out.write(payload);
                out.getFD().sync();
            }
            if (!replace(part, dst)) { part.delete(); return false; }
            dst.setLastModified(System.currentTimeMillis());
            prune();
            return true;
        } catch (Exception ignored) {
            part.delete();
            return false;
        }
    }

    private static boolean replace(File part, File dst) {
        if (part.renameTo(dst)) return true;
        if (dst.exists()) dst.delete();
        return part.renameTo(dst);
    }

    public synchronized void remove(String sid) {
        if (sid == null || !sid.matches("[0-9]{8,24}")) return;
        file(sid).delete();
    }

    public synchronized long usedBytes() {
        File[] files = directory.listFiles();
        if (files == null) return 0L;
        long total = 0L;
        for (File file : files) {
            if (file.isFile()) {
                total += file.length();
            }
        }
        return total;
    }

    public synchronized void clear() {
        File[] files = directory.listFiles();
        if (files == null) return;
        for (File file : files) {
            if (file.isFile()) {
                file.delete();
            }
        }
    }

    private void prune() {
        File[] files = directory.listFiles((dir, name) -> name.endsWith(".json"));
        if (files == null || files.length <= MAX_FILES) return;
        java.util.Arrays.sort(files, java.util.Comparator.comparingLong(File::lastModified));
        for (int i = 0; i < files.length - MAX_FILES; i++) files[i].delete();
    }

    /** Same identity/code checks as SeriesEpisodes.load; empty or mismatched details are not cached. */
    public static boolean usable(String sid, JSONObject response) {
        if (response == null || response.optInt("code", response.optInt("status_code", 0)) != 0) return false;
        JSONObject node = Api.episodeNode(response, sid);
        if (node == null || node.length() == 0) return false;
        JSONObject metadata = node.optJSONObject("video_data");
        if (metadata == null) metadata = node;
        String entryId = node.optString("series_id", "");
        String videoId = metadata.optString("series_id", "");
        if ((!entryId.isEmpty() && !sid.equals(entryId))
                || (!videoId.isEmpty() && !sid.equals(videoId))) return false;
        return node.length() > 0;
    }
}
