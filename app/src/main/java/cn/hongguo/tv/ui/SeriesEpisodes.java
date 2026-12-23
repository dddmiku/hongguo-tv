package cn.hongguo.tv.ui;

import android.content.Context;
import android.content.Intent;
import cn.hongguo.tv.api.Api;
import java.io.IOException;
import org.json.JSONArray;
import org.json.JSONObject;

/** The playable list and its display metadata, shared by detail and home resume. */
final class SeriesEpisodes {
    @FunctionalInterface
    interface Source { JSONObject episodes(String seriesId) throws IOException; }

    final JSONArray rows;
    final String title, cover, intro;
    final JSONObject metadata;

    private SeriesEpisodes(JSONArray rows, String title, String cover, String intro, JSONObject metadata) {
        this.rows = rows;
        this.title = title;
        this.cover = cover;
        this.intro = intro;
        this.metadata = metadata == null ? new JSONObject() : metadata;
    }

    static SeriesEpisodes load(Source source, Api.Series series) throws IOException {
        return fromResponse(source.episodes(series.seriesId), series);
    }

    static SeriesEpisodes fromResponse(JSONObject response, Api.Series series) throws IOException {
        if (response == null || response.optInt("code", response.optInt("status_code", 0)) != 0) {
            throw new IOException("剧集暂时无法加载");
        }
        JSONObject node = Api.episodeNode(response, series.seriesId);
        if (node == null) throw new IOException("剧集暂时无法加载");
        JSONObject metadata = node.optJSONObject("video_data");
        if (metadata == null) metadata = node;
        String entryId = node.optString("series_id", "");
        String videoId = metadata.optString("series_id", "");
        if ((!entryId.isEmpty() && !series.seriesId.equals(entryId))
                || (!videoId.isEmpty() && !series.seriesId.equals(videoId))) {
            throw new IOException("剧集暂时无法加载");
        }
        String title = first(metadata, "series_title", "title");
        String cover = first(metadata, "series_cover", "cover", "thumb_url");
        String intro = first(metadata, "series_intro", "intro", "video_desc");
        return new SeriesEpisodes(Api.parseEpisodes(response, series.seriesId),
                title.isEmpty() ? series.title : title,
                cover.isEmpty() ? series.cover : cover,
                intro.isEmpty() ? series.intro : intro,
                metadata);
    }

    private static String first(JSONObject value, String... names) {
        if (value == null) return "";
        for (String name : names) {
            Object raw = value.opt(name);
            if (raw == null || raw == JSONObject.NULL) continue;
            String text = String.valueOf(raw).trim();
            if (!text.isEmpty() && !"null".equalsIgnoreCase(text)) return text;
        }
        return "";
    }

    /** An upcoming title can still show real list metadata without pretending it has episodes. */
    static SeriesEpisodes unavailable(Api.Series series) {
        return new SeriesEpisodes(new JSONArray(), series.title, series.cover, series.intro, null);
    }

    static Intent playback(Context context, Api.Series series, JSONArray rows, int episode, long position) {
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.optJSONObject(i);
            if (row != null && row.optInt("num", i + 1) == episode) {
                return PlayerActivity.intent(context, series.seriesId, series.title, series.cover, rows.toString())
                        .putExtra(PlayerActivity.EXTRA_START_INDEX, i)
                        .putExtra("start_position_ms", position);
            }
        }
        return null;
    }
}
