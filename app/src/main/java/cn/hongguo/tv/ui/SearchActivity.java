package cn.hongguo.tv.ui;

import android.os.Bundle;
import android.graphics.Typeface;
import android.text.InputType;
import android.text.TextUtils;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.GridLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONObject;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import cn.hongguo.tv.account.DeviceIdentity;
import cn.hongguo.tv.api.Api;
import cn.hongguo.tv.api.SearchProtocol;
import cn.hongguo.tv.cache.LibraryRepository;
import cn.hongguo.tv.cache.WatchBadge;
import cn.hongguo.tv.cache.WatchBadges;

/**
 * 搜索页。从首页顶栏进入。
 *
 * 为什么独立成一个页面而不是嵌在首页：
 *   首页现在是内容流（封面卡片 + 分区），塞一个输入框会把首屏内容压掉；
 *   而且手机上软键盘弹出时，首页那套横向卡片布局会被挤得没法看。
 *   搜索独立成页，键盘收起后整屏都是结果。
 */
public class SearchActivity extends TvActivity {

    private static final String TAG = "HgSearch";

    private EditText input;
    private Button go;
    private TextView status;
    private int generation;
    private int focusRevision;
    private ScrollView resultsScroll;
    private GridLayout results;
    private int columns = 3;
    private int layoutWidth;
    private int layoutCount = -1;

    private Api api;
    private LibraryRepository library;
    private java.util.Map<String,WatchBadge> badges=new java.util.HashMap<>();
    private List<Api.Series> shownMatches;
    private String shownQuery="",shownSource="";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setSoftInputMode(
                android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        api = new Api(this);
        library = LibraryRepository.get(this);
        buildUi();
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackground(TvUi.screenBackdrop());
        // 与首页一致的安全边距：电视 overscan 会裁掉边缘，
        // 交互元素必须留在 5%（约 48dp）以内。
        root.setPadding(dp(48), dp(20), dp(48), dp(16));
        root.setClipChildren(false);
        root.setClipToPadding(false);

        LinearLayout titleBar = TvUi.row(this);
        titleBar.setPadding(0, 0, 0, dp(10));
        TextView heading = TvUi.heading(this, "搜索短剧", 22);
        titleBar.addView(heading, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView tip = TvUi.text(this, "输入剧名 · 确认搜索 · 方向键选剧", 12, TvUi.FAINT);
        tip.setSingleLine(true);
        tip.setEllipsize(TextUtils.TruncateAt.END);
        titleBar.addView(tip, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(titleBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout bar = TvUi.row(this);

        Button back = new Button(this);
        back.setId(View.generateViewId());
        back.setText("‹ 返回");
        TvUi.styleButton(back, this, false);
        back.setOnClickListener(v -> finish());
        LinearLayout.LayoutParams backLp = new LinearLayout.LayoutParams(dp(92), dp(46));
        backLp.setMargins(0, 0, dp(12), 0);
        bar.addView(back, backLp);

        input = new EditText(this);
        input.setId(View.generateViewId());
        input.setHint("搜索剧名");
        input.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        input.setTextColor(TvUi.TEXT);
        input.setHintTextColor(TvUi.DIM);
        input.setGravity(Gravity.CENTER_VERTICAL);
        input.setBackground(TvFocus.stateBg(this, 12, TvUi.SURFACE, TvFocus.FOCUSED, TvUi.STROKE, TvUi.ACCENT_BRIGHT));
        input.setPadding(dp(16), dp(8), dp(16), dp(8));
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_TEXT);
        input.setImeOptions(EditorInfo.IME_ACTION_SEARCH
                | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        // 只设 setSingleLine 不够：部分输入法（实测 vivo 自带）会吃掉回车，
        // 必须同时声明 IME_ACTION_SEARCH 并监听 KeyEvent。
        input.setOnEditorActionListener((v, actionId, ev) -> {
            if (actionId == EditorInfo.IME_ACTION_SEARCH
                    || actionId == EditorInfo.IME_ACTION_DONE
                    || (ev != null && ev.getKeyCode() == KeyEvent.KEYCODE_ENTER)) {
                doSearch(input.getText().toString().trim());
                return true;
            }
            return false;
        });
        input.setOnKeyListener((v, keyCode, ev) -> {
            if (keyCode == KeyEvent.KEYCODE_ENTER || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER) {
                if (ev.getAction() == KeyEvent.ACTION_DOWN && ev.getRepeatCount() == 0) {
                    doSearch(input.getText().toString().trim());
                }
                return true;
            }
            return false;
        });
        bar.addView(input, new LinearLayout.LayoutParams(0, dp(46), 1f));

        go = new Button(this);
        go.setId(View.generateViewId());
        go.setText("搜索");
        TvUi.styleButton(go, this, true);
        go.setOnFocusChangeListener((v, focused) -> { if (!focused) focusRevision++; });
        go.setOnClickListener(v -> doSearch(input.getText().toString().trim()));
        LinearLayout.LayoutParams goLp = new LinearLayout.LayoutParams(dp(96), dp(46));
        goLp.setMargins(dp(12), 0, 0, 0);
        bar.addView(go, goLp);

        back.setNextFocusLeftId(back.getId());
        back.setNextFocusRightId(input.getId());
        back.setNextFocusUpId(back.getId());
        input.setNextFocusLeftId(back.getId());
        input.setNextFocusRightId(go.getId());
        input.setNextFocusUpId(input.getId());
        go.setNextFocusLeftId(input.getId());
        go.setNextFocusRightId(go.getId());
        go.setNextFocusUpId(go.getId());

        root.addView(bar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(46)));

        status = new TextView(this);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        status.setTextColor(TvUi.DIM);
        status.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        status.setPadding(0, dp(8), 0, dp(8));
        root.addView(status);

        resultsScroll = new ScrollView(this);
        resultsScroll.setFocusable(false);
        resultsScroll.setVerticalScrollBarEnabled(false);
        resultsScroll.setClipChildren(false);
        resultsScroll.setClipToPadding(false);
        results = new GridLayout(this);
        results.setColumnCount(columns);
        results.setAlignmentMode(GridLayout.ALIGN_BOUNDS);
        results.setClipChildren(false);
        results.setClipToPadding(false);
        resultsScroll.addView(results, new ScrollView.LayoutParams(-1, -2));
        resultsScroll.addOnLayoutChangeListener((v, l, t, r, b, oldL, oldT, oldR, oldB) -> {
            if (r - l != oldR - oldL || b - t != oldB - oldT) layoutResults();
        });
        root.addView(resultsScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        setContentView(root);
        input.requestFocus();
    }

    private void doSearch(String q) {
        if (q.isEmpty() || isFinishing() || isDestroyed()) {
            return;
        }
        go.requestFocus();
        hideKeyboard();
        results.removeAllViews();
        shownMatches = null;
        badges = new java.util.HashMap<>();
        layoutCount = -1;
        resultsScroll.scrollTo(0, 0);
        go.setNextFocusDownId(View.NO_ID);
        input.setNextFocusDownId(View.NO_ID);
        setStatus("搜索中…");
        final int request = ++generation;
        final int submittedFocus = focusRevision;
        new Thread(() -> {
            List<Api.Series> matches = null;
            String failure = null;
            String source = "";
            try {
                JSONObject response = requestSearch(q);
                matches = parseSearch(response);
                source = response.optString("_tv_search_source", "");
            } catch (DeviceIdentity.IdentityNotReadyException notReady) {
                failure = notReady.getMessage();
                Log.w(TAG, "设备身份尚未就绪");
            } catch (SearchProtocol.SearchException restricted) {
                failure = restricted.getMessage();
                Log.w(TAG, "搜索请求受限");
            } catch (Exception e) {
                Log.w(TAG, "搜索请求失败");
            }
            List<Api.Series> returned = matches;
            String diagnostic = failure;
            String returnedSource = source;
            publishSearch(request, () -> renderResults(q, returned, submittedFocus, diagnostic, returnedSource));
        }, "search").start();
    }

    private void renderResults(String query, List<Api.Series> matches, int submittedFocus, String failure, String source) {
        if (matches == null && failure == null && searchInitializationPaused()) {
            setStatus("本机缺少兼容组件，设备初始化已暂停。请等待兼容版本并覆盖更新，保留应用数据。");
            results.addView(TvUi.button(this, "返回", true, this::finish));
        } else if (matches == null) {
            setStatus(failure == null ? "搜索暂时失败" : failure);
            results.addView(TvUi.button(this, "重试搜索", true, () -> {
                input.setText(query);
                doSearch(query);
            }));
        } else if (matches.isEmpty()) {
            setStatus("没有找到短剧");
            results.addView(TvUi.button(this, "修改关键词", true, () -> {
                input.requestFocus();
                input.selectAll();
                android.view.inputmethod.InputMethodManager keyboard = getSystemService(android.view.inputmethod.InputMethodManager.class);
                if (keyboard != null) keyboard.showSoftInput(input, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT);
            }));
        } else {
            String origin = "official-web-suggestion".equals(source)
                    ? " · 官网建议，最多展示 8 部，可细化关键词"
                    : "official-web".equals(source) ? " · 官网结果，最多展示 10 部，可重新搜索" : "";
            setStatus("找到 " + matches.size() + " 部" + origin);
            shownMatches = matches;
            shownQuery = query;
            shownSource = source;
            badges = library.store().watchBadges(library.owner(), matches);
            for (Api.Series series : matches) results.addView(card(series));
        }
        layoutResults();
        View first = results.getChildAt(0);
        if (first == null) return;
        if (first.getId() == View.NO_ID) first.setId(View.generateViewId());
        go.setNextFocusDownId(first.getId());
        input.setNextFocusDownId(first.getId());
        first.setNextFocusUpId(go.getId());
        if (go.hasFocus() && focusRevision == submittedFocus && query.equals(input.getText().toString().trim())) {
            first.requestFocus();
        }
    }

    private void publishSearch(int request, Runnable result) {
        runOnUiThread(() -> {
            if (request != generation || isFinishing() || isDestroyed()) return;
            result.run();
        });
    }

    /** The debug fixture overrides transport while keeping the real worker and UI callbacks. */
    protected JSONObject requestSearch(String query) throws Exception {
        return api.search(query);
    }

    protected boolean searchInitializationPaused() {
        // An existing installation may still have a usable identity during migration.
        return "PENDING_REGISTRAR_UNAVAILABLE".equals(DeviceIdentity.status());
    }

    /** Search and season discovery share the same drama-only response contract. */
    private List<Api.Series> parseSearch(JSONObject response) throws IOException {
        SearchProtocol.Page page = SearchProtocol.page(response);
        if (!page.complete && page.items.isEmpty()) throw new IOException("搜索响应暂时不可用");
        return page.items;
    }

    /** Series-ranking style: compact horizontal posters, three works per TV row. */
    private View card(Api.Series s) {
        LinearLayout row = TvUi.row(this);
        row.setPadding(dp(10), dp(8), dp(12), dp(8));
        row.setId(View.generateViewId());
        row.setTag(s);
        row.setContentDescription(s.title);
        row.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        TvFocus.applyCard(row, this, 12);

        WatchBadge badge = badges.get(s.seriesId);
        row.addView(WatchBadgeView.poster(this, s, 56, 76, badge),
                new LinearLayout.LayoutParams(dp(56), dp(76)));

        LinearLayout text = new LinearLayout(this);
        text.setOrientation(LinearLayout.VERTICAL);
        text.setGravity(Gravity.CENTER_VERTICAL);
        text.setPadding(dp(12), 0, 0, 0);

        TextView t = TvUi.heading(this, s.title, 15);
        t.setMaxLines(2);
        t.setEllipsize(TextUtils.TruncateAt.END);
        text.addView(t);

        TextView total = TvUi.text(this, s.episodeCount > 0 ? s.episodeCount + " 集" : "选集与分季", 12, TvUi.DIM);
        total.setSingleLine();
        total.setEllipsize(TextUtils.TruncateAt.END);
        total.setPadding(0, dp(4), 0, 0);
        text.addView(total);

        String metric = s.metricLine();
        if (!metric.isEmpty()) {
            TextView metricView = TvUi.text(this, metric, 11, TvUi.FAINT);
            metricView.setSingleLine();
            metricView.setEllipsize(TextUtils.TruncateAt.END);
            metricView.setPadding(0, dp(2), 0, 0);
            metricView.setTag("search-metric:" + s.seriesId);
            text.addView(metricView);
        }

        String summary = WatchBadges.summary(badge);
        if (!summary.isEmpty()) {
            TextView p = TvUi.text(this, summary, 11, TvUi.ACCENT);
            p.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
            p.setSingleLine();
            p.setEllipsize(TextUtils.TruncateAt.END);
            p.setPadding(0, dp(3), 0, 0);
            p.setTag("search-watch:" + s.seriesId);
            text.addView(p);
        }
        row.addView(text, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.setOnClickListener(v -> SeriesDialog.show(this,s,cn.hongguo.tv.cache.LibraryRepository.get(this)));
        return row;
    }

    /** Resize the existing cards only: keyboard changes never reload data or steal focus. */
    private void layoutResults() {
        int width = resultsScroll.getWidth() - resultsScroll.getPaddingLeft() - resultsScroll.getPaddingRight();
        int count = results.getChildCount();
        if (width <= 0 || count == 0) return;
        if (layoutWidth == width && layoutCount == count) return;
        layoutWidth = width;
        layoutCount = count;
        boolean cards = results.getChildAt(0).getTag() instanceof Api.Series;
        int gap = dp(8);
        columns = cards ? Math.max(1, Math.min(3, (width + gap) / (dp(280) + gap))) : 1;
        // GridLayout rejects obsolete explicit column specs when shrinking to
        // fewer columns. Clear them first, then assign the new row/column map.
        for (int i = 0; i < count; i++) results.getChildAt(i).setLayoutParams(new GridLayout.LayoutParams());
        results.setColumnCount(columns);
        int cellWidth = Math.max(1, (width - gap * (columns - 1)) / columns);
        int cellHeight = dp(96);
        if (cards) for (int i = 0; i < count; i++) {
            LinearLayout item = (LinearLayout) results.getChildAt(i);
            View copy = item.getChildAt(1);
            int copyWidth = Math.max(1, cellWidth - item.getPaddingLeft() - item.getPaddingRight() - dp(56));
            copy.measure(View.MeasureSpec.makeMeasureSpec(copyWidth, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
            cellHeight = Math.max(cellHeight, copy.getMeasuredHeight() + item.getPaddingTop() + item.getPaddingBottom());
        }
        for (int i = 0; i < count; i++) {
            GridLayout.LayoutParams params = new GridLayout.LayoutParams(
                    GridLayout.spec(i / columns), GridLayout.spec(i % columns));
            params.width = cellWidth;
            // Text is never compressed to the keyboard-reduced viewport height.
            params.height = cards ? cellHeight : ViewGroup.LayoutParams.WRAP_CONTENT;
            params.setMargins(0, 0, i % columns + 1 < columns ? gap : 0, gap);
            results.getChildAt(i).setLayoutParams(params);
        }
        linkResultFocus();
    }

    private void linkResultFocus() {
        List<List<View>> rows = new ArrayList<>();
        for (int start = 0; start < results.getChildCount(); start += columns) {
            List<View> row = new ArrayList<>();
            for (int i = start; i < Math.min(start + columns, results.getChildCount()); i++) {
                View card = results.getChildAt(i);
                if (card.getId() == View.NO_ID) card.setId(View.generateViewId());
                // Clear old first/last-row links too; linkRows does not clear
                // those when a viewport change moves a card to another row.
                card.setNextFocusLeftId(card.getId());
                card.setNextFocusRightId(card.getId());
                card.setNextFocusUpId(card.getId());
                card.setNextFocusDownId(card.getId());
                row.add(card);
            }
            rows.add(row);
        }
        TvFocus.linkRows(rows);
        if (!rows.isEmpty()) {
            for (View firstRow : rows.get(0)) firstRow.setNextFocusUpId(go.getId());
            View first = rows.get(0).get(0);
            go.setNextFocusDownId(first.getId());
            input.setNextFocusDownId(first.getId());
        }
    }

    private void hideKeyboard() {
        try {
            android.view.inputmethod.InputMethodManager imm =
                    (android.view.inputmethod.InputMethodManager)
                            getSystemService(INPUT_METHOD_SERVICE);
            if (imm != null) {
                imm.hideSoftInputFromWindow(input.getWindowToken(), 0);
            }
        } catch (Throwable ignored) {
        }
    }

    private void setStatus(String s) {
        status.setText(s);
    }

    @Override protected void onDestroy(){generation++;super.onDestroy();}

    @Override protected void onResume() {
        super.onResume();
        if (shownMatches == null || shownMatches.isEmpty() || isFinishing() || isDestroyed()) return;
        View focused = getCurrentFocus();
        String focusSid = focused != null && focused.getTag() instanceof Api.Series
                ? ((Api.Series) focused.getTag()).seriesId : "";
        layoutCount = -1;
        renderResults(shownQuery, shownMatches, focusRevision, null, shownSource);
        if (!focusSid.isEmpty()) {
            for (int i = 0; i < results.getChildCount(); i++) {
                View child = results.getChildAt(i);
                if (child.getTag() instanceof Api.Series
                        && focusSid.equals(((Api.Series) child.getTag()).seriesId)) {
                    child.requestFocus();
                    break;
                }
            }
        }
    }

    private int dp(int v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                getResources().getDisplayMetrics());
    }
}
