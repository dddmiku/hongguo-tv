package cn.hongguo.tv.ui;

import android.os.Bundle;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.FrameLayout;
import android.widget.GridLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import cn.hongguo.tv.api.Api;
import cn.hongguo.tv.cache.LibraryRepository;
import cn.hongguo.tv.cache.WatchBadge;
import cn.hongguo.tv.cache.WatchBadges;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/** Official rankings, with separate category and board controls for the remote. */
public class RankingsActivity extends TvActivity {
    private static final int RANK_LIMIT = 99;
    private static final int RANK_FIRST_BATCH = 10;
    private static final int RANK_CONTINUE_BATCH = 27;
    private final ExecutorService loader = Executors.newFixedThreadPool(2);
    private final List<List<View>> focusRows = new ArrayList<>();
    private final List<Api.Series> rows = new ArrayList<>();
    private final Set<String> rowIds = new HashSet<>();
    private Map<String, WatchBadge> badges = new HashMap<>();
    private Api api;
    private LibraryRepository library;
    private LinearLayout categories, boards;
    private HorizontalScrollView boardsScroll;
    private GridLayout results;
    private int columns = 3;
    private ScrollView resultsScroll;
    private TextView back, status, filterTab;
    private String category = "series", board = "recommend";
    private String panel = "", background = "", panelName = "", backgroundName = "";
    private Api.RankPanel panelOptions = Api.RankPanel.EMPTY;
    private int generation;
    private RankSource source;
    private Future<?> rankTask;
    private boolean rankLoading, moreFailed;

    /** Incremental board reader; tests replace it to control each batch. */
    protected interface RankSource {
        List<Api.Series> next(int limit) throws Exception;
        boolean done();
    }

    /** Controlled fixtures can serve one complete pre-built list as a single batch. */
    protected static RankSource listRankSource(final List<Api.Series> items) {
        final List<Api.Series> copy = new ArrayList<>(items == null
                ? java.util.Collections.<Api.Series>emptyList() : items);
        return new RankSource() {
            private boolean served;
            @Override public List<Api.Series> next(int limit) {
                if (served) return new ArrayList<>();
                served = true;
                return new ArrayList<>(copy);
            }
            @Override public boolean done() { return served; }
        };
    }

    protected RankSource openRankSource(String category, String board, String panel, String background)
            throws Exception {
        final Api.RankCursor cursor = api.openRank(category, board, panel, background);
        return new RankSource() {
            @Override public List<Api.Series> next(int limit) throws Exception { return cursor.next(limit); }
            @Override public boolean done() { return cursor.done(); }
        };
    }

    protected List<Api.Series> currentRows() { return new ArrayList<>(rows); }

    /** Fixture hook: called on the UI thread after each rendered batch and at completion. */
    protected void onRankRowsChanged(boolean complete) { }

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        cn.hongguo.tv.sign.RequestSigner.bind(this);
        api = new Api(this);
        library = LibraryRepository.get(this);
        if (saved != null) {
            category = saved.getString("rank-category", "series");
            board = saved.getString("rank-board", "recommend");
            panel = saved.getString("rank-panel", "");
            background = saved.getString("rank-background", "");
            panelName = saved.getString("rank-panel-name", "");
            backgroundName = saved.getString("rank-background-name", "");
        }
        if (!"series".equals(category) && !"comic".equals(category)
                && !"short_play".equals(category) && !"ai_series".equals(category)) category = "series";
        if (!validBoard(category, board)) board = "recommend";
        if (!validFilter(panel)) panel = "";
        if (!validFilter(background)) background = "";
        buildUi();
        load();
    }

    private static boolean validBoard(String category, String board) {
        return Api.supportsRankBoard(category, board);
    }

    private static boolean validFilter(String value) {
        return value == null || value.isEmpty() || value.matches("[A-Za-z0-9_,-]{1,160}");
    }

    private void buildUi() {
        LinearLayout root = TvUi.column(this);
        root.setBackgroundColor(TvUi.BG);
        root.setPadding(dp(32), dp(16), dp(32), dp(16));
        LinearLayout header = TvUi.row(this);
        back = TvUi.button(this, "‹ 返回", false, this::finish);
        back.setMinHeight(dp(36));
        back.setTextSize(15);
        back.setTag("rank-back");
        header.addView(back, new LinearLayout.LayoutParams(dp(76), dp(36)));
        TextView title = TvUi.heading(this, "排行榜", 23);
        title.setPadding(dp(16), 0, 0, 0);
        header.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        categories = TvUi.row(this);
        header.addView(categories);
        root.addView(header, new LinearLayout.LayoutParams(-1, dp(40)));
        LinearLayout filters = TvUi.row(this);
        filters.setPadding(0, dp(8), 0, dp(8));
        boards = TvUi.row(this);
        boardsScroll = new HorizontalScrollView(this);
        boardsScroll.setFocusable(false);
        boardsScroll.setHorizontalScrollBarEnabled(false);
        boardsScroll.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
        boardsScroll.setClipToPadding(false);
        boardsScroll.setClipChildren(false);
        boardsScroll.addView(boards, new HorizontalScrollView.LayoutParams(-2, -1));
        filters.addView(boardsScroll, new LinearLayout.LayoutParams(0, -1, 1));
        status = TvUi.text(this, "正在加载官方榜单…", 12, TvUi.DIM);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        status.setPadding(dp(12), 0, 0, 0);
        status.setSingleLine();
        status.setEllipsize(TextUtils.TruncateAt.END);
        status.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        filters.addView(status, new LinearLayout.LayoutParams(dp(130), -1));
        root.addView(filters, new LinearLayout.LayoutParams(-1, dp(52)));
        resultsScroll = new ScrollView(this);
        resultsScroll.setFocusable(false);
        resultsScroll.setVerticalScrollBarEnabled(false);
        results = new GridLayout(this);
        results.setColumnCount(columns);
        results.setAlignmentMode(GridLayout.ALIGN_BOUNDS);
        resultsScroll.addView(results, new ScrollView.LayoutParams(-1, -2));
        resultsScroll.addOnLayoutChangeListener((v, l, t, r, b, oldL, oldT, oldR, oldB) -> {
            if (r - l != oldR - oldL || b - t != oldB - oldT) layoutResults();
        });
        root.addView(resultsScroll, new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(root);
        renderControls();
        categories.findViewWithTag("rank-category:" + category).requestFocus();
    }

    private void renderControls() {
        View focused = getCurrentFocus();
        Object tag = focused == null ? null : focused.getTag();
        categories.removeAllViews();
        boards.removeAllViews();
        String[][] types = {{"系列剧", "series"}, {"漫剧", "comic"},
                {"真人剧", "short_play"}, {"AI 剧", "ai_series"}};
        for (String[] type : types) {
            TextView tab = TvUi.tab(this, type[0], category.equals(type[1]), () -> {
                if (category.equals(type[1])) return;
                category = type[1];
                if (!validBoard(category, board)) board = "recommend";
                clearFilters();
                renderControls();
                load();
            });
            compactTab(tab);
            tab.setTag("rank-category:" + type[1]);
            categories.addView(tab);
        }
        for (String[] choice : Api.rankBoards(category)) {
            TextView tab = TvUi.tab(this, choice[1], board.equals(choice[0]), () -> {
                if (board.equals(choice[0])) return;
                board = choice[0];
                clearFilters();
                renderControls();
                load();
            });
            compactTab(tab);
            tab.setTag("rank-board:" + choice[0]);
            boards.addView(tab);
        }
        filterTab = TvUi.tab(this, "分类 ∨", !panel.isEmpty() || !background.isEmpty(), this::openFilterMenu);
        filterTab.setTextSize(14);
        filterTab.setMinHeight(dp(36));
        filterTab.setPadding(dp(10), 0, dp(10), 0);
        filterTab.setLayoutParams(new LinearLayout.LayoutParams(-2, dp(36)));
        filterTab.setTag("rank-filter");
        boards.addView(filterTab);
        updateFilterTab();
        linkFocus();
        View restored = tag == null ? null : getWindow().getDecorView().findViewWithTag(tag);
        if (restored != null) restored.requestFocus();
        else if (focused != null) {
            View selected = boards.findViewWithTag("rank-board:" + board);
            if (selected != null) selected.requestFocus();
        }
    }

    private void clearFilters() {
        panel = "";
        background = "";
        panelName = "";
        backgroundName = "";
        panelOptions = Api.RankPanel.EMPTY;
    }

    private void updateFilterTab() {
        if (filterTab == null) return;
        boolean hasOptions = panelOptions != null && !panelOptions.isEmpty();
        filterTab.setVisibility(hasOptions ? View.VISIBLE : View.GONE);
        String selected = joinFilterNames(panelName, backgroundName);
        filterTab.setText(selected.isEmpty() ? "分类 ∨" : "分类 · " + selected + " ∨");
        filterTab.setSelected(!selected.isEmpty());
        filterTab.setContentDescription(selected.isEmpty() ? "榜单分类" : "榜单分类，已选 " + selected);
    }

    private static String joinFilterNames(String first, String second) {
        if (first == null || first.isEmpty()) return second == null ? "" : second;
        if (second == null || second.isEmpty()) return first;
        return first + " / " + second;
    }

    private static final class FilterChoice {
        final String id, name;
        FilterChoice(String id, String name) { this.id = id; this.name = name; }
    }

    private void openFilterMenu() {
        if (panelOptions == null || panelOptions.isEmpty()) return;
        final String[] next = {panel, panelName, background, backgroundName};
        final Runnable apply = () -> {
            panel = next[0];
            panelName = next[1];
            background = next[2];
            backgroundName = next[3];
            applyFilters();
        };
        if (!panelOptions.groups.isEmpty()) {
            chooseFilter("榜单分类", panelOptions.groups, panel, choice -> {
                next[0] = choice.id;
                next[1] = choice.id.isEmpty() ? "" : choice.name;
                if (!panelOptions.backgrounds.isEmpty()) {
                    chooseFilter("榜单时间", panelOptions.backgrounds, background, picked -> {
                        next[2] = picked.id;
                        next[3] = picked.id.isEmpty() ? "" : picked.name;
                        apply.run();
                    });
                } else apply.run();
            });
        } else if (!panelOptions.backgrounds.isEmpty()) {
            chooseFilter("榜单时间", panelOptions.backgrounds, background, picked -> {
                next[2] = picked.id;
                next[3] = picked.id.isEmpty() ? "" : picked.name;
                apply.run();
            });
        }
    }

    private void chooseFilter(String title, List<Api.RankGroup> groups, String current,
                              java.util.function.Consumer<FilterChoice> next) {
        final List<FilterChoice> choices = new ArrayList<>();
        choices.add(new FilterChoice("", "全部"));
        for (Api.RankGroup group : groups) {
            boolean prefix = groups.size() > 1 && group.name != null && !group.name.isEmpty();
            for (Api.RankOption option : group.items) {
                if (option.id.isEmpty()) continue;
                String label = prefix ? group.name + " · " + option.name : option.name;
                choices.add(new FilterChoice(option.id, label));
                if (choices.size() >= 60) break;
            }
            if (choices.size() >= 60) break;
        }
        String[] labels = new String[choices.size()];
        for (int i = 0; i < choices.size(); i++) {
            String label = choices.get(i).name;
            labels[i] = choices.get(i).id.equals(current) ? "✓ " + label : label;
        }
        new android.app.AlertDialog.Builder(this).setTitle(title)
                .setItems(labels, (dialog, which) -> {
                    next.accept(choices.get(which));
                }).setNegativeButton("取消", null).show();
    }

    private void applyFilters() {
        updateFilterTab();
        load();
    }

    private void compactTab(TextView tab) {
        tab.setTextSize(15);
        tab.setMinHeight(dp(36));
        tab.setPadding(dp(14), 0, dp(14), 0);
        tab.setLayoutParams(new LinearLayout.LayoutParams(-2, dp(36)));
    }

    private void load() {
        final int request = ++generation;
        final String selectedCategory = category, selectedBoard = board;
        final String selectedPanel = panel, selectedBackground = background;
        if (rankTask != null) rankTask.cancel(true);
        source = null;
        rankLoading = true;
        moreFailed = false;
        rows.clear();
        rowIds.clear();
        badges = new HashMap<>();
        boolean resultFocused = results.hasFocus();
        results.removeAllViews();
        if (resultFocused) {
            View boardTab = boards.findViewWithTag("rank-board:" + board);
            if (boardTab != null) boardTab.requestFocus();
        }
        resultsScroll.scrollTo(0, 0);
        status.setText(label() + " · 正在加载…");
        linkFocus();
        rankTask = loader.submit(() -> {
            try {
                final RankSource opened = openRankSource(selectedCategory, selectedBoard,
                        selectedPanel, selectedBackground);
                final List<Api.Series> first = opened.next(RANK_FIRST_BATCH);
                runOnUiThread(() -> {
                    if (request != generation || isFinishing() || isDestroyed()) return;
                    rankLoading = false;
                    panelOptions = api.rankPanel(selectedCategory, selectedBoard);
                    updateFilterTab();
                    linkFocus();
                    source = opened;
                    appendUnique(first);
                    if (rows.isEmpty()) {
                        rankLoading = false;
                        showRetry(opened.done()
                                ? "这个榜单暂时没有内容，可稍后刷新。"
                                : "榜单暂时加载失败，请重试。");
                        return;
                    }
                    renderRows();
                    if (opened.done() || rows.size() >= RANK_LIMIT) rankDone();
                    else loadMoreRanks(request, opened);
                });
            } catch (Exception error) {
                runOnUiThread(() -> {
                    if (request != generation || isFinishing() || isDestroyed()) return;
                    rankLoading = false;
                    showRetry("榜单暂时加载失败，请重试。");
                });
            }
        });
    }

    /** Append one automatic continuation batch while the first screen is already visible. */
    private void loadMoreRanks(final int request, final RankSource active) {
        if (rows.size() >= RANK_LIMIT || active.done()) {
            rankDone();
            return;
        }
        rankLoading = true;
        moreFailed = false;
        status.setText(label() + " · 官方排序 · " + rows.size() + " 部 · 正在补齐…");
        rankTask = loader.submit(() -> {
            try {
                final List<Api.Series> batch = active.next(RANK_CONTINUE_BATCH);
                final boolean complete = active.done();
                runOnUiThread(() -> {
                    if (request != generation || isFinishing() || isDestroyed()) return;
                    rankLoading = false;
                    int before = rows.size();
                    appendUnique(batch);
                    if (rows.size() > before) appendRowViews(before);
                    if (complete || rows.size() >= RANK_LIMIT || batch.isEmpty()) {
                        removeRetryMore();
                        rankDone();
                    } else {
                        loadMoreRanks(request, active);
                    }
                });
            } catch (Exception error) {
                runOnUiThread(() -> {
                    if (request != generation || isFinishing() || isDestroyed()) return;
                    rankLoading = false;
                    moreFailed = true;
                    status.setText(label() + " · 已加载 " + rows.size() + " 部 · 补批失败");
                    appendRetryMore();
                });
            }
        });
    }

    private void appendUnique(List<Api.Series> batch) {
        if (batch == null) return;
        for (Api.Series series : batch) {
            if (series == null || series.seriesId == null || series.seriesId.isEmpty()) continue;
            if (rows.size() >= RANK_LIMIT) break;
            if (!rowIds.add(series.seriesId)) continue;
            series.rank = rows.size() + 1;
            rows.add(series);
        }
    }

    private void renderRows() {
        results.removeAllViews();
        badges = library.store().watchBadges(library.owner(), rows);
        for (Api.Series series : rows) results.addView(rankRow(series, badges.get(series.seriesId)));
        layoutResults();
        onRankRowsChanged(false);
    }

    private void appendRowViews(int from) {
        if (from < 0 || from >= rows.size()) return;
        badges = library.store().watchBadges(library.owner(), rows);
        for (int i = from; i < rows.size(); i++) {
            Api.Series series = rows.get(i);
            results.addView(rankRow(series, badges.get(series.seriesId)));
        }
        layoutResults();
        onRankRowsChanged(false);
    }

    private void removeRetryMore() {
        View retry = results.findViewWithTag("rank-more-retry");
        if (retry != null) results.removeView(retry);
    }

    private void appendRetryMore() {
        removeRetryMore();
        TextView retry = TvUi.button(this, "重试补齐榜单", true, () -> {
            if (source == null || source.done() || rows.size() >= RANK_LIMIT) return;
            removeRetryMore();
            loadMoreRanks(generation, source);
        });
        retry.setTag("rank-more-retry");
        results.addView(retry);
        layoutResults();
    }

    private String label() {
        String selected = Api.rankBoardTitle(category, board);
        String type = Api.rankCategoryTitle(category) + " · " + (selected.isEmpty() ? board : selected);
        String filtered = joinFilterNames(panelName, backgroundName);
        return filtered.isEmpty() ? type : type + " · " + filtered;
    }

    private void rankDone() {
        status.setText(label() + " · 官方排序 · " + rows.size() + " 部");
        linkFocus();
        onRankRowsChanged(true);
    }

    private void showRetry(String message) {
        results.removeAllViews();
        status.setText(label() + " · " + message);
        TextView retry = TvUi.button(this, "重新加载榜单", true, this::load);
        retry.setTag("rank-retry");
        results.addView(retry);
        layoutResults();
        onRankRowsChanged(true);
    }

    private void layoutResults() {
        int width = resultsScroll.getWidth() - resultsScroll.getPaddingLeft() - resultsScroll.getPaddingRight();
        int height = resultsScroll.getHeight() - resultsScroll.getPaddingTop() - resultsScroll.getPaddingBottom();
        if (width <= 0 || height <= 0) return;
        columns = Math.max(1, Math.min(3, (width + dp(8)) / dp(280)));
        // Clear explicit old row/column specs before reducing the column count.
        for (int i = 0; i < results.getChildCount(); i++)
            results.getChildAt(i).setLayoutParams(new GridLayout.LayoutParams());
        results.setColumnCount(columns);
        int cellWidth = (width - dp(8) * (columns - 1)) / columns;
        // Four rows fit the actual viewport, including gaps. A wide phone can
        // have much less vertical space than a 16:9 TV after density fitting.
        int cellHeight = Math.min(dp(96), Math.max(1, (height - dp(8) * 3) / 4));
        int verticalPadding = cellHeight < dp(96) ? dp(4) : dp(8);
        for (int i = 0; i < results.getChildCount(); i++) {
            View item = results.getChildAt(i);
            if (!(item instanceof LinearLayout)) continue;
            LinearLayout row = (LinearLayout) item;
            row.setPadding(dp(8), verticalPadding, dp(10), verticalPadding);
            View copy = row.getChildAt(1);
            int copyWidth = Math.max(1, cellWidth - row.getPaddingLeft() - row.getPaddingRight() - dp(50));
            copy.measure(View.MeasureSpec.makeMeasureSpec(copyWidth, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
            // Preserve two-line titles and both metadata lines when larger
            // system fonts need more height than the four-row budget permits.
            cellHeight = Math.max(cellHeight, copy.getMeasuredHeight() + verticalPadding * 2);
        }
        for (int i = 0; i < results.getChildCount(); i++) {
            View item = results.getChildAt(i);
            GridLayout.LayoutParams params = new GridLayout.LayoutParams(
                    GridLayout.spec(i / columns), GridLayout.spec(i % columns));
            params.width = cellWidth;
            params.height = item instanceof LinearLayout ? cellHeight : dp(44);
            params.setMargins(0, 0, i % columns + 1 < columns ? dp(8) : 0, dp(8));
            item.setLayoutParams(params);
            if (item instanceof LinearLayout) {
                View cover = ((LinearLayout) item).getChildAt(0);
                LinearLayout.LayoutParams coverParams = (LinearLayout.LayoutParams) cover.getLayoutParams();
                coverParams.height = Math.min(dp(68), cellHeight - verticalPadding * 2);
                cover.setLayoutParams(coverParams);
            }
        }
        linkFocus();
    }

    private View rankRow(Api.Series series, WatchBadge badge) {
        LinearLayout row = TvUi.row(this);
        row.setId(View.generateViewId());
        row.setTag("rank-item:" + series.seriesId);
        String summary = series.metricLine();
        String watchSummary = WatchBadges.summary(badge);
        row.setContentDescription("第 " + series.rank + " 名，" + series.title
                + (series.category.isEmpty() ? "" : "，" + series.category)
                + (summary.isEmpty() ? ("，" + series.hot) : "，" + summary)
                + (watchSummary.isEmpty() ? "" : "，" + watchSummary));
        row.setPadding(dp(8), dp(8), dp(10), dp(8));
        TvFocus.applyCard(row, this, 10);
        FrameLayout cover = new FrameLayout(this);
        cover.addView(TvUi.poster(this, series.cover, 50, 68), new FrameLayout.LayoutParams(-1, -1));
        TextView rank = TvUi.heading(this, String.valueOf(series.rank), 14);
        rank.setGravity(Gravity.CENTER);
        rank.setTextColor(series.rank <= 3 ? TvUi.BG : TvUi.TEXT);
        rank.setBackground(TvFocus.round(this, 5, series.rank <= 3 ? TvUi.ACCENT : 0xE6182438, 0, 0));
        cover.addView(rank, new FrameLayout.LayoutParams(dp(25), dp(23), Gravity.TOP | Gravity.START));
        int percent = WatchBadges.percent(badge);
        if (percent > 0) {
            LinearLayout bar = new LinearLayout(this);
            bar.setOrientation(LinearLayout.HORIZONTAL);
            bar.setBackgroundColor(0x66000000);
            View fill = new View(this);
            fill.setBackgroundColor(TvUi.ACCENT);
            bar.addView(fill, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, percent));
            View rest = new View(this);
            bar.addView(rest, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 100 - percent));
            cover.addView(bar, new FrameLayout.LayoutParams(-1, dp(2), Gravity.BOTTOM));
        }
        row.addView(cover, new LinearLayout.LayoutParams(dp(50), dp(68)));
        LinearLayout copy = TvUi.column(this);
        copy.setGravity(Gravity.CENTER_VERTICAL);
        copy.setPadding(dp(10), 0, 0, 0);
        String primary = series.primaryMetric();
        LinearLayout titleRow = TvUi.row(this);
        TextView title = TvUi.heading(this, series.title, 15);
        title.setMaxLines(2);
        title.setEllipsize(TextUtils.TruncateAt.END);
        titleRow.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        if (!primary.isEmpty()) {
            TextView primaryBadge = TvUi.text(this, primary, 11, TvUi.ACCENT);
            primaryBadge.setSingleLine(true);
            primaryBadge.setEllipsize(TextUtils.TruncateAt.END);
            primaryBadge.setMaxWidth(dp(86));
            primaryBadge.setPadding(dp(6), 0, 0, 0);
            primaryBadge.setTag("rank-primary:" + series.seriesId);
            titleRow.addView(primaryBadge, new LinearLayout.LayoutParams(-2, -2));
        }
        copy.addView(titleRow);
        String detail;
        if (!series.actors.isEmpty()) detail = join(series.actors, 3);
        else if (!series.category.isEmpty()) detail = series.category;
        else detail = series.episodeCount > 0 ? series.episodeCount + " 集" : "选集与分季";
        if (!watchSummary.isEmpty()) detail = detail.isEmpty() ? watchSummary : watchSummary + " · " + detail;
        TextView meta = TvUi.text(this, detail, 11, TvUi.DIM);
        meta.setSingleLine();
        meta.setEllipsize(TextUtils.TruncateAt.END);
        meta.setPadding(0, dp(3), 0, dp(1));
        copy.addView(meta);
        String metrics = series.secondaryMetricLine();
        if (metrics.isEmpty() && primary.isEmpty()) {
            metrics = summary.isEmpty() ? (series.hot.isEmpty() ? series.intro : series.hot) : summary;
        }
        TextView metric = TvUi.text(this, metrics, 11, TvUi.ACCENT);
        metric.setMaxLines(2);
        metric.setEllipsize(TextUtils.TruncateAt.END);
        metric.setTag("rank-metrics:" + series.seriesId);
        if (!TextUtils.isEmpty(metric.getText())) copy.addView(metric);
        row.addView(copy, new LinearLayout.LayoutParams(0, -1, 1));
        row.setOnClickListener(view -> SeriesDialog.show(this, series, library));
        return row;
    }

    private static String join(List<String> values, int limit) {
        StringBuilder builder = new StringBuilder();
        for (int i = 0; i < values.size() && i < limit; i++) {
            String value = values.get(i);
            if (value == null || value.isEmpty()) continue;
            if (builder.length() > 0) builder.append(" · ");
            builder.append(value);
        }
        return builder.toString();
    }

    private void linkFocus() {
        focusRows.clear();
        List<View> categoryRow = new ArrayList<>(), boardRow = new ArrayList<>();
        categoryRow.add(back);
        for (int index = 0; index < categories.getChildCount(); index++)
            if (categories.getChildAt(index).getVisibility() == View.VISIBLE) categoryRow.add(categories.getChildAt(index));
        for (int index = 0; index < boards.getChildCount(); index++)
            if (boards.getChildAt(index).getVisibility() == View.VISIBLE) boardRow.add(boards.getChildAt(index));
        if (!categoryRow.isEmpty()) focusRows.add(categoryRow);
        if (!boardRow.isEmpty()) focusRows.add(boardRow);
        for (int index = 0; index < results.getChildCount(); index += columns) {
            List<View> row = new ArrayList<>();
            for (int cell = index; cell < Math.min(index + columns, results.getChildCount()); cell++)
                row.add(results.getChildAt(cell));
            focusRows.add(row);
        }
        TvFocus.linkRows(focusRows);
        View selectedBoard = boards.findViewWithTag("rank-board:" + board);
        View selectedCategory = categories.findViewWithTag("rank-category:" + category);
        for (View tab : categoryRow) {
            tab.setNextFocusUpId(tab.getId());
            if (selectedBoard != null) tab.setNextFocusDownId(selectedBoard.getId());
        }
        for (View tab : boardRow) {
            if (selectedCategory != null) tab.setNextFocusUpId(selectedCategory.getId());
            tab.setNextFocusDownId(results.getChildCount() > 0 ? results.getChildAt(0).getId() : tab.getId());
        }
        for (int i = 0; i < Math.min(columns, results.getChildCount()); i++)
            if (selectedBoard != null) results.getChildAt(i).setNextFocusUpId(selectedBoard.getId());
        if (results.getChildCount() > 0) {
            int lastRow = (results.getChildCount() - 1) / columns * columns;
            for (int i = lastRow; i < results.getChildCount(); i++)
                results.getChildAt(i).setNextFocusDownId(results.getChildAt(i).getId());
        }
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        state.putString("rank-category", category);
        state.putString("rank-board", board);
        state.putString("rank-panel", panel);
        state.putString("rank-background", background);
        state.putString("rank-panel-name", panelName);
        state.putString("rank-background-name", backgroundName);
        super.onSaveInstanceState(state);
    }

    @Override protected void onResume() {
        super.onResume();
        if (rows.isEmpty() || results.getChildCount() == 0 || isFinishing() || isDestroyed()) return;
        View focused = getCurrentFocus();
        Object focusTag = focused == null ? null : focused.getTag();
        int scrollY = resultsScroll.getScrollY();
        renderRows();
        if (!rankLoading && source != null) {
            if (moreFailed) appendRetryMore();
            else if (!source.done() && rows.size() < RANK_LIMIT) loadMoreRanks(generation, source);
            else onRankRowsChanged(true);
        }
        if (focusTag != null) {
            View restored = results.findViewWithTag(focusTag);
            if (restored != null) restored.requestFocus();
        }
        resultsScroll.post(() -> {
            if (!isDestroyed()) resultsScroll.scrollTo(0, scrollY);
        });
    }

    @Override protected void onDestroy() {
        generation++;
        if (rankTask != null) rankTask.cancel(true);
        loader.shutdownNow();
        super.onDestroy();
    }

    private int dp(int value) { return TvUi.dp(this, value); }
}
