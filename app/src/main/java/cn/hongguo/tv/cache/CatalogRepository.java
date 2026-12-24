package cn.hongguo.tv.cache;

import android.content.Context;
import cn.hongguo.tv.api.Api;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Complete first-page catalog snapshots: one hash-named JSON file per query,
 * written atomically and bounded by age and count.
 *
 * The old snapshot only kept poster/title fields and therefore lost real
 * metrics, tags, cast and premiere data after a restart. Version 2 persists
 * every field the card and detail use; corrupt or expired files are ignored.
 */
public final class CatalogRepository {
    static final int VERSION = 2;
    static final long TTL_MS = 14L * 86400000;
    static final int MAX_FILES = 60;
    static final int MAX_FILE_BYTES = 4 * 1024 * 1024;
    static final long MAX_TOTAL_BYTES = 32L * 1024 * 1024;

    private final File directory;

    public CatalogRepository(Context context) {
        this(new File(context.getCacheDir(), "catalog-v1"));
    }

    /** Visible for local tests so the real file format can be exercised without Android. */
    public CatalogRepository(File directory) {
        this.directory = directory;
        if (!directory.isDirectory()) directory.mkdirs();
    }

    private static String hash(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(digest.length * 2);
            for (byte b : digest) hex.append(String.format("%02x", b & 0xff));
            return hex.toString();
        } catch (Exception error) {
            throw new IllegalStateException(error);
        }
    }

    File file(int genre, String theme, String sort) {
        String key = genre + "\n" + (theme == null ? "" : theme) + "\n" + (sort == null ? "" : sort);
        return new File(directory, hash(key) + ".json");
    }

    public synchronized List<Api.Series> cached(int genre, String theme, String sort) {
        List<Api.Series> out = new ArrayList<>();
        File source = file(genre, theme, sort);
        if (!source.isFile() || source.length() <= 0 || source.length() > MAX_FILE_BYTES) return out;
        byte[] payload;
        try (FileInputStream in = new FileInputStream(source)) {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int count;
            while ((count = in.read(buffer)) != -1) {
                bytes.write(buffer, 0, count);
                if (bytes.size() > MAX_FILE_BYTES) return out;
            }
            payload = bytes.toByteArray();
        } catch (Exception ignored) {
            return out;
        }
        try {
            JSONObject data = new JSONObject(new String(payload, StandardCharsets.UTF_8));
            if (data.optInt("version") != VERSION) return out;
            long at = data.optLong("at", 0);
            long now = System.currentTimeMillis();
            if (at <= 0 || at > now + 86400000L || now - at > TTL_MS) {
                source.delete();
                return out;
            }
            JSONArray rows = data.optJSONArray("items");
            if (rows == null) return out;
            for (int i = 0; i < rows.length(); i++) {
                Api.Series series = decode(rows.optJSONObject(i));
                if (series != null) out.add(series);
            }
            source.setLastModified(now);
        } catch (Exception ignored) { }
        return out;
    }

    public synchronized void save(int genre, String theme, String sort, List<Api.Series> items) {
        File dst = file(genre, theme, sort);
        File part = new File(dst.getPath() + ".part");
        try {
            JSONArray rows = new JSONArray();
            if (items != null) for (Api.Series series : items) {
                JSONObject row = encode(series);
                if (row != null) rows.put(row);
            }
            JSONObject data = new JSONObject().put("version", VERSION)
                    .put("at", System.currentTimeMillis()).put("items", rows);
            try (FileOutputStream out = new FileOutputStream(part)) {
                out.write(data.toString().getBytes(StandardCharsets.UTF_8));
                out.getFD().sync();
            }
            if (!replace(part, dst)) { part.delete(); return; }
            dst.setLastModified(System.currentTimeMillis());
            prune();
        } catch (Exception ignored) {
            part.delete();
        }
    }

    /** Remove one query's snapshot (used by isolated QA fixtures resetting their own cache dir). */
    public synchronized void remove(int genre, String theme, String sort) {
        File target = file(genre, theme, sort);
        if (target.exists()) target.delete();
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

    private static boolean replace(File part, File dst) {
        if (part.renameTo(dst)) return true;
        if (dst.exists()) dst.delete();
        return part.renameTo(dst);
    }

    private void prune() {
        File[] files = directory.listFiles((dir, name) -> name.endsWith(".json"));
        if (files == null || files.length == 0) return;
        long total = 0;
        for (File file : files) total += file.length();
        if (files.length <= MAX_FILES && total <= MAX_TOTAL_BYTES) return;
        Arrays.sort(files, Comparator.comparingLong(File::lastModified));
        int kept = 0;
        long keptBytes = 0;
        for (int i = files.length - 1; i >= 0; i--) {
            File file = files[i];
            long length = file.length();
            if (kept < MAX_FILES && (kept == 0 || keptBytes + length <= MAX_TOTAL_BYTES)) {
                keptBytes += length;
                kept++;
            } else {
                file.delete();
            }
        }
    }

    private static JSONObject encode(Api.Series series) throws Exception {
        if (series == null || series.seriesId == null || series.seriesId.isEmpty()) return null;
        JSONObject row = new JSONObject();
        row.put("series_id", series.seriesId);
        row.put("title", series.title);
        row.put("cover", series.cover);
        row.put("video_desc", series.intro);
        row.put("episode_cnt", series.episodeCount);
        row.put("rank", series.rank);
        row.put("hot", series.hot);
        row.put("category", series.category);
        row.put("premiere", series.premiere);
        row.put("score", series.score);
        row.put("score_count", series.scoreCount);
        row.put("score_count_text", series.scoreCountText);
        row.put("heat_count", series.heatCount);
        row.put("follow_count", series.followCount);
        row.put("comment_count", series.commentCount);
        row.put("recommend_text", series.recommendText);
        row.put("heat_text", series.heatText);
        row.put("like_text", series.likeText);
        row.put("favorite_text", series.favoriteText);
        row.put("expect_text", series.expectText);
        row.put("reserve_text", series.reserveText);
        row.put("copyright", series.copyright);
        row.put("producer", series.producer);
        row.put("producer_avatar", series.producerAvatar);
        row.put("status", series.status);
        row.put("tags", new JSONArray(series.tags == null ? new ArrayList<String>() : series.tags));
        row.put("actors", new JSONArray(series.actors == null ? new ArrayList<String>() : series.actors));
        JSONArray cast = new JSONArray();
        if (series.cast != null) for (Api.Series.Cast member : series.cast) {
            if (member == null) continue;
            cast.put(new JSONObject().put("name", member.name).put("role", member.role)
                    .put("avatar", member.avatar).put("type", member.type));
        }
        row.put("cast", cast);
        return row;
    }

    private static Api.Series decode(JSONObject row) {
        if (row == null) return null;
        String id = row.optString("series_id", "");
        String title = row.optString("title", "");
        if (id.isEmpty() || title.isEmpty()) return null;
        Api.Series series = new Api.Series();
        series.seriesId = id;
        series.title = title;
        series.cover = row.optString("cover", "");
        series.intro = row.optString("video_desc", "");
        series.episodeCount = row.optInt("episode_cnt", 0);
        series.rank = row.optInt("rank", 0);
        series.hot = row.optString("hot", "");
        series.category = row.optString("category", "");
        series.premiere = row.optString("premiere", "");
        series.score = row.optString("score", "");
        series.scoreCount = row.optLong("score_count", 0);
        series.scoreCountText = row.optString("score_count_text", "");
        series.heatCount = row.optLong("heat_count", 0);
        series.followCount = row.optLong("follow_count", 0);
        series.commentCount = row.optLong("comment_count", 0);
        series.recommendText = row.optString("recommend_text", "");
        series.heatText = row.optString("heat_text", "");
        series.likeText = row.optString("like_text", "");
        series.favoriteText = row.optString("favorite_text", "");
        series.expectText = row.optString("expect_text", "");
        series.reserveText = row.optString("reserve_text", "");
        series.copyright = row.optString("copyright", "");
        series.producer = row.optString("producer", "");
        series.producerAvatar = row.optString("producer_avatar", "");
        series.status = row.optString("status", "");
        readStrings(row.optJSONArray("tags"), series.tags);
        readStrings(row.optJSONArray("actors"), series.actors);
        JSONArray cast = row.optJSONArray("cast");
        if (cast != null) for (int i = 0; i < cast.length() && series.cast.size() < 20; i++) {
            JSONObject item = cast.optJSONObject(i);
            if (item == null) continue;
            Api.Series.Cast member = new Api.Series.Cast();
            member.name = item.optString("name", "");
            member.role = item.optString("role", "");
            member.avatar = item.optString("avatar", "");
            member.type = item.optString("type", "");
            if (!member.name.isEmpty()) series.cast.add(member);
        }
        return series;
    }

    private static void readStrings(JSONArray array, List<String> out) {
        if (array == null) return;
        for (int i = 0; i < array.length() && out.size() < 40; i++) {
            String value = array.optString(i, "").trim();
            if (!value.isEmpty() && !out.contains(value)) out.add(value);
        }
    }
}
