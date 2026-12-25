package cn.hongguo.tv.ui;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import cn.hongguo.tv.cache.SeasonRepository;

/**
 * 季卡与播放器季选择器的展示规则。
 *
 * 预约季（非当前且 episodeCount<=0）不进入可选列表；当前预约季仍保留，但文案显示
 * “即将上线”，任何路径都不能生成“0 集”季卡。
 */
public final class SeasonPresentation {
    private SeasonPresentation() { }

    public static List<SeasonRepository.Season> visibleSeasons(
            SeasonRepository.Overview overview, String currentSeriesId) {
        if (overview == null || overview.items == null) return Collections.emptyList();
        String current = currentSeriesId == null ? "" : currentSeriesId;
        if (current.isEmpty() && overview.current != null && overview.current.series != null) {
            current = overview.current.series.seriesId == null ? "" : overview.current.series.seriesId;
        }
        List<SeasonRepository.Season> visible = new ArrayList<>();
        for (SeasonRepository.Season season : overview.items) {
            if (season == null || season.series == null) continue;
            boolean selected = current.equals(season.series.seriesId);
            if (selected || isPlayable(season)) visible.add(season);
        }
        return Collections.unmodifiableList(visible);
    }

    public static boolean isPlayable(SeasonRepository.Season season) {
        return season != null && season.series != null && season.series.episodeCount > 0;
    }

    public static String episodeCountText(int episodeCount) {
        return episodeCount > 0 ? episodeCount + " 集" : "即将上线";
    }

    public static String detailCardText(SeasonRepository.Season season, boolean current) {
        return "第 " + season.number + " 季" + (current ? " · 当前" : "")
                + " · " + episodeCountText(season.series.episodeCount)
                + "\n" + season.series.title;
    }

    public static String detailDescription(SeasonRepository.Season season, boolean current) {
        return "查看第 " + season.number + " 季，" + season.series.title + "，"
                + (isPlayable(season) ? "共 " + season.series.episodeCount + " 集" : "即将上线");
    }

    public static String playerCellText(SeasonRepository.Season season, boolean current) {
        return "第 " + season.number + " 季" + (current ? " · 正在播放" : "")
                + "\n" + season.series.title
                + "\n" + episodeCountText(season.series.episodeCount);
    }

    public static String playerDescription(SeasonRepository.Season season, boolean current) {
        return "第 " + season.number + " 季，" + season.series.title + "，"
                + (isPlayable(season) ? season.series.episodeCount + " 集" : "即将上线")
                + (current ? "，正在播放" : "");
    }

    public static boolean hideSeasonSection(
            SeasonRepository.Overview overview, List<SeasonRepository.Season> visible) {
        return overview != null && overview.complete && (visible == null || visible.size() <= 1);
    }

    public static SeasonRepository.Season playableNext(SeasonRepository.Overview overview) {
        if (overview == null || !isPlayable(overview.next)) return null;
        return overview.next;
    }
}
