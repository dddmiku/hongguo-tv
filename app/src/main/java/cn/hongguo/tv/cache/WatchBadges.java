package cn.hongguo.tv.cache;

import cn.hongguo.tv.api.SeasonMatcher;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Pure watch-badge rules shared by list cards and detail.
 *
 * Mirrors the desktop card semantics after 1.5.40:
 * - multi-season works only show "看到第 N 季" (never a "第 N 季" current-season tag);
 * - single-season or never-watched works show no season badge;
 * - in-progress works show "第 N 集/共 M 集" plus a progress bar;
 * - completed works show "已看完".
 */
public final class WatchBadges {
    /** Tolerate an EOS position that lands a moment before the reported duration. */
    static final long COMPLETION_TOLERANCE_MS = 3000;

    private WatchBadges() { }

    public static final class Query {
        public final String id, title;
        public final int totalEpisodes;

        public Query(String id, String title, int totalEpisodes) {
            this.id = id == null ? "" : id;
            this.title = title == null ? "" : title;
            this.totalEpisodes = Math.max(0, totalEpisodes);
        }
    }

    public static final class Row {
        public String title = "";
        public int episode;
        public int total;
        public long position, duration;
    }

    public static String familyKey(String title) {
        if (title == null) return "";
        SeasonMatcher.Title parsed = SeasonMatcher.parseTitle(title);
        String base = parsed.base == null ? "" : parsed.base.trim().replaceAll("\\s+", " ");
        return base.toLowerCase(Locale.ROOT);
    }

    public static int seasonOf(String title) {
        if (title == null) return 1;
        int season = SeasonMatcher.parseTitle(title).index;
        return season > 0 ? season : 1;
    }

    public static boolean finished(int episode, int total, long position, long duration) {
        return total > 0 && episode >= total && duration > 0
                && position >= Math.max(0, duration - COMPLETION_TOLERANCE_MS);
    }

    /** Build the badge for one visible work from its history row (nullable) and family seasons. */
    public static WatchBadge compute(Query query, Row row, Map<String, Set<Integer>> families) {
        WatchBadge badge = new WatchBadge();
        int season = seasonOf(query.title);
        String key = familyKey(query.title);
        Set<Integer> known = key.isEmpty() || families == null ? null : families.get(key);
        int maxKnown = 0;
        if (known != null) {
            for (Integer value : known) if (value != null && value > maxKnown) maxKnown = value;
        }
        boolean multiSeason = Math.max(season, maxKnown) >= 2;
        badge.season = season;
        badge.watchedSeason = maxKnown;
        badge.multiSeason = multiSeason;
        badge.totalEpisodes = query.totalEpisodes;
        if (row == null) return badge;
        badge.watched = true;
        badge.episode = Math.max(0, row.episode);
        badge.totalEpisodes = row.total > 0 ? row.total : query.totalEpisodes;
        badge.finished = finished(row.episode, badge.totalEpisodes, row.position, row.duration);
        badge.watchedSeason = Math.max(maxKnown, season);
        badge.multiSeason = multiSeason || season >= 2;
        return badge;
    }

    public static String seasonText(WatchBadge badge) {
        return badge != null && badge.multiSeason && badge.watchedSeason > 0
                ? "看到第" + badge.watchedSeason + "季" : "";
    }

    public static String stateText(WatchBadge badge) {
        if (badge == null || !badge.watched) return "";
        return badge.finished ? "已看完" : "看到第" + badge.episode + "集";
    }

    public static String progressText(WatchBadge badge) {
        if (badge == null || !badge.watched || badge.totalEpisodes <= 0) return "";
        return "第" + badge.episode + "集/共" + badge.totalEpisodes + "集";
    }

    public static int percent(WatchBadge badge) {
        if (badge == null || !badge.watched || badge.totalEpisodes <= 0) return 0;
        int pct = (int) Math.round(Math.max(0, badge.episode) * 100.0 / badge.totalEpisodes);
        return Math.max(2, Math.min(100, pct));
    }

    /** Poster overlay footer: only the completed state block (progress lives under the title). */
    public static String posterStateText(WatchBadge badge) {
        return badge != null && badge.watched && badge.finished ? "已看完" : "";
    }

    /** Text for small card lines: 看到第N季 · 已看完 · 第N集/共M集. */
    public static String summary(WatchBadge badge) {
        if (badge == null) return "";
        List<String> parts = new ArrayList<>();
        add(parts, seasonText(badge));
        if (badge.watched) {
            String progress = progressText(badge);
            if (badge.finished) add(parts, "已看完");
            if (!progress.isEmpty()) add(parts, progress);
            else if (!badge.finished) add(parts, stateText(badge));
        }
        return join(parts);
    }

    private static void add(List<String> values, String value) {
        if (value != null && !value.isEmpty() && !values.contains(value)) values.add(value);
    }

    private static String join(List<String> values) {
        StringBuilder builder = new StringBuilder();
        for (String value : values) {
            if (value == null || value.isEmpty()) continue;
            if (builder.length() > 0) builder.append(" · ");
            builder.append(value);
        }
        return builder.toString();
    }
}
