package cn.hongguo.tv.ui;

import android.app.AlertDialog;
import android.app.ProgressDialog;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.StateListDrawable;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import cn.hongguo.tv.BuildConfig;
import cn.hongguo.tv.account.Account;
import cn.hongguo.tv.cache.CatalogRepository;
import cn.hongguo.tv.cache.CoverDiskCache;
import cn.hongguo.tv.cache.DetailCache;
import cn.hongguo.tv.cache.HistoryStore;
import cn.hongguo.tv.cache.LibraryRepository;
import cn.hongguo.tv.cache.MediaCache;
import cn.hongguo.tv.cache.PlayerPreferences;
import cn.hongguo.tv.update.ApkInstaller;
import cn.hongguo.tv.update.Updater;
import cn.hongguo.tv.update.UpdateMonitorRuntime;

/**
 * 10-foot 客厅大屏设置页（TV UI 2.0）。
 *
 * 采用经典左栏分组 + 右栏暗场卡片布局，覆盖：
 *   1) 播放偏好（默认清晰度 / 倍速 / 画面比例 / 自动连播）
 *   2) 存储与缓存（异步空间统计 / 缓存上限档位与自动修剪 / 分项与一键清理）
 *   3) 账号与数据（账号状态 / 本机历史与追剧统计 / 快捷入口）
 *   4) 更新与关于（版本信息 / 自动检查更新开关 / 立即检查下载安装 / 遥控器按键指南）
 */
public class SettingsActivity extends TvActivity {

    private static final String STATE_TAB = "settings_tab";
    private static final String TAB_PLAYBACK = "playback";
    private static final String TAB_STORAGE = "storage";
    private static final String TAB_ACCOUNT = "account";
    private static final String TAB_ABOUT = "about";

    private static final String[][] TABS = {
            {TAB_PLAYBACK, "播放偏好", "默认画质、倍速、画面比例与自动连播"},
            {TAB_STORAGE, "存储与缓存", "管理视频、封面与片单缓存，不影响账号与记录"},
            {TAB_ACCOUNT, "账号与数据", "查看登录态、追剧与观看历史快捷入口"},
            {TAB_ABOUT, "更新与关于", "版本信息、自动更新开关与遥控器按键指南"},
    };

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final ApkInstaller.Handoff updateHandoff = new ApkInstaller.Handoff();
    private final List<TextView> tabButtons = new ArrayList<>();

    private TextView backBtn;
    private TextView statusView;
    private ScrollView detailScroll;
    private LinearLayout detailContent;
    private View firstRightFocus;

    private String activeTab = TAB_PLAYBACK;
    private boolean foreground;
    private boolean cacheBusy;
    private boolean updateBusy;

    // 存储页动态视图引用（原地刷新不丢焦点）
    private TextView mediaSizeView;
    private ProgressBar mediaProgressBar;
    private TextView coverSizeView;
    private TextView metaSizeView;
    private TextView totalSizeView;
    private StorageSnapshot lastStorage;

    // 账号页动态视图引用（原地刷新不丢焦点）
    private TextView accountNameView;
    private TextView accountBadgeView;
    private TextView accountSubView;
    private TextView historyCountView;
    private TextView favoritesCountView;

    private static final class StorageSnapshot {
        final long mediaBytes;
        final int mediaFiles;
        final long coverBytes;
        final long metaBytes;
        final long maxMediaBytes;

        StorageSnapshot(long mediaBytes, int mediaFiles, long coverBytes, long metaBytes, long maxMediaBytes) {
            this.mediaBytes = mediaBytes;
            this.mediaFiles = mediaFiles;
            this.coverBytes = coverBytes;
            this.metaBytes = metaBytes;
            this.maxMediaBytes = maxMediaBytes;
        }

        long totalBytes() {
            return mediaBytes + coverBytes + metaBytes;
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (savedInstanceState != null) {
            String restored = savedInstanceState.getString(STATE_TAB, TAB_PLAYBACK);
            if (isValidTab(restored)) {
                activeTab = restored;
            }
        }
        buildUi();
        renderDetail();
        TextView initialTab = findTabButton(activeTab);
        if (initialTab != null) {
            initialTab.requestFocus();
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        outState.putString(STATE_TAB, activeTab);
        super.onSaveInstanceState(outState);
    }

    @Override
    protected void onResume() {
        super.onResume();
        foreground = true;
        if (TAB_STORAGE.equals(activeTab)) {
            refreshStorageStats();
        } else if (TAB_ACCOUNT.equals(activeTab)) {
            refreshAccountStats();
        }
        if (updateHandoff.resume(this) == ApkInstaller.InstallResult.FAILED) {
            setStatus("无法安装更新，请重新检查更新。");
        }
    }

    @Override
    protected void onPause() {
        foreground = false;
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        worker.shutdownNow();
        super.onDestroy();
    }

    private void buildUi() {
        LinearLayout root = TvUi.column(this);
        root.setBackground(TvUi.screenBackdrop());
        root.setPadding(dp(48), dp(16), dp(48), dp(16));
        root.setClipChildren(false);
        root.setClipToPadding(false);

        // 顶栏：返回 + 24sp 标题 + 右侧遥控器提示
        LinearLayout header = TvUi.row(this);
        backBtn = TvUi.button(this, "‹  返回", false, this::finish);
        backBtn.setTag("settings-back");
        backBtn.setMinHeight(dp(44));
        backBtn.setNextFocusLeftId(backBtn.getId());
        backBtn.setNextFocusRightId(backBtn.getId());
        backBtn.setNextFocusUpId(backBtn.getId());
        header.addView(backBtn, new LinearLayout.LayoutParams(dp(96), dp(44)));

        TextView title = TvUi.heading(this, "设置", 24);
        title.setGravity(Gravity.CENTER_VERTICAL);
        title.setPadding(dp(20), 0, 0, 0);
        header.addView(title, new LinearLayout.LayoutParams(0, dp(44), 1f));

        TextView remoteHint = TvUi.text(this, "方向键 切换 · 确定 修改 · 返回 上级", 12, TvUi.FAINT);
        remoteHint.setSingleLine(true);
        remoteHint.setEllipsize(TextUtils.TruncateAt.END);
        header.addView(remoteHint, new LinearLayout.LayoutParams(-2, -2));
        root.addView(header, new LinearLayout.LayoutParams(-1, dp(48)));

        // 状态反馈条
        statusView = TvUi.text(this, tabSubtitle(activeTab), 12, TvUi.DIM);
        statusView.setSingleLine(true);
        statusView.setEllipsize(TextUtils.TruncateAt.END);
        statusView.setPadding(0, dp(4), 0, dp(10));
        root.addView(statusView, new LinearLayout.LayoutParams(-1, -2));

        // 左右分栏主体
        LinearLayout body = TvUi.row(this);
        body.setGravity(Gravity.TOP);
        body.setClipChildren(true);
        body.setClipToPadding(false);

        // 左栏导航（宽 210dp）
        LinearLayout leftRail = TvUi.column(this);
        leftRail.setBackground(TvFocus.round(this, 16, TvUi.BG_ELEVATED, TvUi.STROKE, 1));
        leftRail.setPadding(dp(12), dp(14), dp(12), dp(14));
        leftRail.setClipChildren(false);
        leftRail.setClipToPadding(false);

        tabButtons.clear();
        for (int i = 0; i < TABS.length; i++) {
            final String tabKey = TABS[i][0];
            final String tabLabel = TABS[i][1];
            TextView tabBtn = buildLeftTab(tabKey, tabLabel);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, dp(48));
            if (i < TABS.length - 1) {
                lp.bottomMargin = dp(8);
            }
            leftRail.addView(tabBtn, lp);
            tabButtons.add(tabBtn);
        }
        LinearLayout.LayoutParams railLp = new LinearLayout.LayoutParams(dp(210), -1);
        railLp.rightMargin = dp(20);
        body.addView(leftRail, railLp);

        // 右栏滚动内容区
        detailScroll = new ScrollView(this);
        detailScroll.setFocusable(false);
        detailScroll.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
        detailScroll.setVerticalScrollBarEnabled(false);
        detailScroll.setClipToPadding(true);
        // Keep the scroll viewport clipped to its own bounds. Disabling clipping
        // here lets scrolled cards draw over the header and status rows.
        detailScroll.setClipChildren(true);

        detailContent = TvUi.column(this);
        detailContent.setClipChildren(false);
        detailContent.setClipToPadding(false);
        detailContent.setPadding(0, 0, 0, dp(8));
        detailScroll.addView(detailContent, new ScrollView.LayoutParams(-1, -2));
        body.addView(detailScroll, new LinearLayout.LayoutParams(0, -1, 1f));

        root.addView(body, new LinearLayout.LayoutParams(-1, 0, 1f));
        setContentView(root);
    }

    private TextView buildLeftTab(final String tabKey, String label) {
        TextView btn = TvUi.text(this, label, 16, TvUi.DIM);
        btn.setId(View.generateViewId());
        btn.setTag("settings-tab:" + tabKey);
        btn.setContentDescription(label);
        btn.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        btn.setSingleLine(true);
        btn.setEllipsize(TextUtils.TruncateAt.END);
        btn.setPadding(dp(16), 0, dp(16), 0);
        btn.setFocusable(true);
        btn.setFocusableInTouchMode(true);
        btn.setClickable(true);
        btn.setBackground(tabBackground());
        TvFocus.enableSingleTapActivation(btn);

        btn.setOnFocusChangeListener((v, hasFocus) -> {
            if (hasFocus && !activeTab.equals(tabKey)) {
                selectTab(tabKey, false);
            }
        });
        btn.setOnClickListener(v -> {
            if (!activeTab.equals(tabKey)) {
                selectTab(tabKey, false);
            } else if (firstRightFocus != null) {
                firstRightFocus.requestFocus();
            }
        });
        return btn;
    }

    private void selectTab(String tabKey, boolean focusContent) {
        if (!isValidTab(tabKey)) return;
        activeTab = tabKey;
        updateTabStyles();
        renderDetail();
        setStatus(tabSubtitle(activeTab));
        if (focusContent && firstRightFocus != null) {
            firstRightFocus.requestFocus();
        }
    }

    private void updateTabStyles() {
        for (int i = 0; i < tabButtons.size(); i++) {
            TextView btn = tabButtons.get(i);
            boolean selected = TABS[i][0].equals(activeTab);
            btn.setSelected(selected);
            btn.setTextColor(selected ? TvUi.ACCENT : TvUi.DIM);
            btn.setTypeface(Typeface.DEFAULT, selected ? Typeface.BOLD : Typeface.NORMAL);
        }
    }

    private void renderDetail() {
        updateTabStyles();
        detailContent.removeAllViews();
        detailScroll.scrollTo(0, 0);
        firstRightFocus = null;
        clearDynamicRefs();

        List<List<View>> rightRows = new ArrayList<>();
        if (TAB_PLAYBACK.equals(activeTab)) {
            buildPlaybackPanel(rightRows);
        } else if (TAB_STORAGE.equals(activeTab)) {
            buildStoragePanel(rightRows);
        } else if (TAB_ACCOUNT.equals(activeTab)) {
            buildAccountPanel(rightRows);
        } else {
            buildAboutPanel(rightRows);
        }
        wireFocusGraph(rightRows);
    }

    private void clearDynamicRefs() {
        mediaSizeView = null;
        mediaProgressBar = null;
        coverSizeView = null;
        metaSizeView = null;
        totalSizeView = null;
        accountNameView = null;
        accountBadgeView = null;
        accountSubView = null;
        historyCountView = null;
        favoritesCountView = null;
    }

    private void wireFocusGraph(List<List<View>> rightRows) {
        TextView currentTabBtn = findTabButton(activeTab);
        if (currentTabBtn == null && !tabButtons.isEmpty()) {
            currentTabBtn = tabButtons.get(0);
        }
        if (currentTabBtn != null) {
            backBtn.setNextFocusDownId(currentTabBtn.getId());
        }

        firstRightFocus = (!rightRows.isEmpty() && !rightRows.get(0).isEmpty())
                ? rightRows.get(0).get(0) : null;

        // 左栏焦点链：上下贯通，顶项接返回按钮，右侧全部通向内容区首控件
        for (int i = 0; i < tabButtons.size(); i++) {
            TextView btn = tabButtons.get(i);
            btn.setNextFocusLeftId(btn.getId());
            btn.setNextFocusUpId(i == 0 ? backBtn.getId() : tabButtons.get(i - 1).getId());
            btn.setNextFocusDownId(i + 1 < tabButtons.size() ? tabButtons.get(i + 1).getId() : btn.getId());
            btn.setNextFocusRightId(firstRightFocus != null ? firstRightFocus.getId() : btn.getId());
        }

        if (rightRows.isEmpty()) return;

        TvFocus.linkRows(rightRows);
        int backTabId = currentTabBtn != null ? currentTabBtn.getId() : backBtn.getId();
        for (int r = 0; r < rightRows.size(); r++) {
            List<View> row = rightRows.get(r);
            if (row.isEmpty()) continue;
            // 每行最左项按左键回到当前左栏分组
            row.get(0).setNextFocusLeftId(backTabId);
            if (r == 0) {
                for (View v : row) {
                    v.setNextFocusUpId(backBtn.getId());
                }
            }
            if (r == rightRows.size() - 1) {
                for (View v : row) {
                    v.setNextFocusDownId(v.getId());
                }
            }
        }
    }

    // ------------------------------------------------------------ 分组 1：播放偏好

    private void buildPlaybackPanel(List<List<View>> rightRows) {
        // 卡片 1：默认清晰度 + 默认倍速
        LinearLayout card1 = createCard();
        card1.addView(cardTitle("画质与倍速"));

        addSettingHeading(card1, "默认清晰度",
                "起播时优先选用不超过该上限的清晰度，设备不支持时自动兼容降档。", false);
        int currentQuality = PlayerPreferences.quality(this);
        List<TextView> qualityGroup = new ArrayList<>();
        LinearLayout qualityRow = optionRow();
        for (int i = 0; i < PlayerPreferences.QUALITY_LABELS.length; i++) {
            final int choice = i;
            String label = PlayerPreferences.QUALITY_LABELS[i];
            TextView pill = optionPill(label, "settings-quality:" + i, choice == currentQuality, () -> {
                PlayerPreferences.setQuality(this, choice);
                markSelected(qualityGroup, choice);
                setStatus("默认清晰度已设为 " + label);
            });
            addPillToRow(qualityRow, pill, i < PlayerPreferences.QUALITY_LABELS.length - 1);
            qualityGroup.add(pill);
        }
        card1.addView(qualityRow);
        rightRows.add(new ArrayList<>(qualityGroup));

        addSettingHeading(card1, "默认倍速",
                "进入播放页时自动按所选倍速起播，播放过程中仍可通过快捷设置即时切换。", true);
        int currentSpeed = PlayerPreferences.speed(this);
        List<TextView> speedGroup = new ArrayList<>();
        LinearLayout speedRow = optionRow();
        for (int i = 0; i < PlayerPreferences.SPEED_LABELS.length; i++) {
            final int choice = i;
            String label = PlayerPreferences.SPEED_LABELS[i];
            TextView pill = optionPill(label, "settings-speed:" + i, choice == currentSpeed, () -> {
                PlayerPreferences.setSpeed(this, choice);
                markSelected(speedGroup, choice);
                setStatus("默认倍速已设为 " + label);
            });
            addPillToRow(speedRow, pill, i < PlayerPreferences.SPEED_LABELS.length - 1);
            speedGroup.add(pill);
        }
        card1.addView(speedRow);
        rightRows.add(new ArrayList<>(speedGroup));
        addCardToDetail(card1, true);

        // 卡片 2：画面比例 + 自动连播
        LinearLayout card2 = createCard();
        card2.addView(cardTitle("画面与连播"));

        addSettingHeading(card2, "画面比例",
                "适应保留完整画面 · 填充放大裁边铺满屏幕 · 拉伸适配屏幕宽高。", false);
        int currentAspect = PlayerPreferences.aspectMode(this);
        List<TextView> aspectGroup = new ArrayList<>();
        LinearLayout aspectRow = optionRow();
        for (int i = 0; i < PlayerPreferences.ASPECT_LABELS.length; i++) {
            final int choice = i;
            String label = PlayerPreferences.ASPECT_LABELS[i];
            TextView pill = optionPill(label, "settings-aspect:" + i, choice == currentAspect, () -> {
                PlayerPreferences.setAspectMode(this, choice);
                markSelected(aspectGroup, choice);
                setStatus("画面比例已设为 " + label);
            });
            addPillToRow(aspectRow, pill, i < PlayerPreferences.ASPECT_LABELS.length - 1);
            aspectGroup.add(pill);
        }
        card2.addView(aspectRow);
        rightRows.add(new ArrayList<>(aspectGroup));

        addSettingHeading(card2, "自动连播",
                "开启后单集播完自动切下一集，季末自动续播下一季；关闭后每集播完停在当前集。", true);
        boolean currentAutoplay = PlayerPreferences.autoplay(this);
        List<TextView> autoplayGroup = new ArrayList<>();
        LinearLayout autoplayRow = optionRow();
        TextView autoOn = optionPill("开启", "settings-autoplay:on", currentAutoplay, () -> {
            PlayerPreferences.setAutoplay(this, true);
            markSelected(autoplayGroup, 0);
            setStatus("已开启自动连播与季末自动续播下一季");
        });
        TextView autoOff = optionPill("关闭", "settings-autoplay:off", !currentAutoplay, () -> {
            PlayerPreferences.setAutoplay(this, false);
            markSelected(autoplayGroup, 1);
            setStatus("已关闭自动连播");
        });
        addPillToRow(autoplayRow, autoOn, true);
        addPillToRow(autoplayRow, autoOff, false);
        autoplayGroup.add(autoOn);
        autoplayGroup.add(autoOff);
        card2.addView(autoplayRow);
        rightRows.add(new ArrayList<>(autoplayGroup));
        addCardToDetail(card2, false);
    }

    // ------------------------------------------------------------ 分组 2：存储与缓存

    private void buildStoragePanel(List<List<View>> rightRows) {
        // 卡片 1：缓存概览
        LinearLayout overviewCard = createCard();
        overviewCard.addView(cardTitle("缓存占用概览"));

        LinearLayout mediaHeader = TvUi.row(this);
        mediaHeader.setPadding(0, dp(10), 0, dp(4));
        TextView mediaLabel = TvUi.text(this, "视频缓存", 14, TvUi.TEXT);
        mediaHeader.addView(mediaLabel, new LinearLayout.LayoutParams(0, -2, 1f));
        mediaSizeView = TvUi.text(this, "统计中…", 13, TvUi.DIM);
        mediaHeader.addView(mediaSizeView, new LinearLayout.LayoutParams(-2, -2));
        overviewCard.addView(mediaHeader);

        mediaProgressBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        mediaProgressBar.setMax(100);
        mediaProgressBar.setProgress(0);
        mediaProgressBar.setProgressTintList(ColorStateList.valueOf(TvUi.ACCENT));
        mediaProgressBar.setProgressBackgroundTintList(ColorStateList.valueOf(0xFF22324A));
        LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(-1, dp(6));
        barLp.bottomMargin = dp(10);
        overviewCard.addView(mediaProgressBar, barLp);

        coverSizeView = addMetricLine(overviewCard, "封面缓存", "统计中…", TvUi.DIM);
        metaSizeView = addMetricLine(overviewCard, "片单与详情缓存", "统计中…", TvUi.DIM);

        View divider = new View(this);
        divider.setBackgroundColor(TvUi.STROKE);
        LinearLayout.LayoutParams divLp = new LinearLayout.LayoutParams(-1, dp(1));
        divLp.topMargin = dp(8);
        divLp.bottomMargin = dp(8);
        overviewCard.addView(divider, divLp);

        totalSizeView = addMetricLine(overviewCard, "总计占用", "统计中…", TvUi.ACCENT);
        totalSizeView.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        totalSizeView.setTextSize(15);

        TextView safeHint = TvUi.text(this, "清理缓存不会影响账号、观看历史和追剧。", 12, TvUi.FAINT);
        safeHint.setPadding(0, dp(8), 0, 0);
        overviewCard.addView(safeHint);
        addCardToDetail(overviewCard, true);

        // 卡片 2：视频缓存上限
        LinearLayout limitCard = createCard();
        limitCard.addView(cardTitle("视频缓存上限"));
        TextView limitSub = TvUi.text(this,
                "超上限后按最久未访问自动淘汰旧视频，切换上限会立即在后台修剪缓存。", 12, TvUi.DIM);
        limitSub.setPadding(0, dp(4), 0, dp(10));
        limitCard.addView(limitSub);

        int currentLimitMb = PlayerPreferences.mediaCacheLimitMb(this);
        List<TextView> limitGroup = new ArrayList<>();
        LinearLayout limitRow = optionRow();
        for (int i = 0; i < PlayerPreferences.CACHE_MB_OPTIONS.length; i++) {
            final int optionIndex = i;
            final int mb = PlayerPreferences.CACHE_MB_OPTIONS[i];
            String label = PlayerPreferences.formatCacheOptionLabel(mb);
            TextView pill = optionPill(label, "settings-cache-limit:" + mb, mb == currentLimitMb, () -> {
                PlayerPreferences.setMediaCacheLimitMb(this, mb);
                markSelected(limitGroup, optionIndex);
                setStatus("视频缓存上限已设为 " + label + "，正在整理缓存…");
                trimMediaCacheAndRefresh(label);
            });
            addPillToRow(limitRow, pill, i < PlayerPreferences.CACHE_MB_OPTIONS.length - 1);
            limitGroup.add(pill);
        }
        limitCard.addView(limitRow);
        rightRows.add(new ArrayList<>(limitGroup));
        addCardToDetail(limitCard, true);

        // 卡片 3：清理操作
        LinearLayout cleanCard = createCard();
        cleanCard.addView(cardTitle("清理缓存"));
        TextView cleanSub = TvUi.text(this,
                "视频缓存为已解密的剧集文件，清理后再次播放会重新下载；封面与片单清理后将按需重新拉取。",
                12, TvUi.DIM);
        cleanSub.setPadding(0, dp(4), 0, dp(12));
        cleanCard.addView(cleanSub);

        LinearLayout actionRow = optionRow();
        TextView clearMediaBtn = actionButton("清理视频缓存", "settings-clear-media", false,
                () -> clearCaches(true, false, "已清理视频缓存"));
        TextView clearMetaBtn = actionButton("清理封面与片单缓存", "settings-clear-meta", false,
                () -> clearCaches(false, true, "已清理封面与片单缓存"));
        TextView clearAllBtn = actionButton("一键清理全部缓存", "settings-clear-all", true,
                () -> clearCaches(true, true, "已清理全部缓存，账号与观看记录不受影响"));

        addPillToRow(actionRow, clearMediaBtn, true);
        addPillToRow(actionRow, clearMetaBtn, true);
        addPillToRow(actionRow, clearAllBtn, false);
        cleanCard.addView(actionRow);
        rightRows.add(Arrays.asList(clearMediaBtn, clearMetaBtn, clearAllBtn));
        addCardToDetail(cleanCard, false);

        if (lastStorage != null) {
            bindStorageSnapshot(lastStorage);
        }
        refreshStorageStats();
    }

    private void refreshStorageStats() {
        worker.execute(() -> {
            StorageSnapshot snapshot = collectStorageSnapshot();
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                lastStorage = snapshot;
                bindStorageSnapshot(snapshot);
            });
        });
    }

    private void trimMediaCacheAndRefresh(String label) {
        worker.execute(() -> {
            new MediaCache(this).trim();
            StorageSnapshot snapshot = collectStorageSnapshot();
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                lastStorage = snapshot;
                bindStorageSnapshot(snapshot);
                setStatus("视频缓存上限已设为 " + label + "，当前视频占用 "
                        + PlayerPreferences.formatBytes(snapshot.mediaBytes));
            });
        });
    }

    private void clearCaches(boolean media, boolean meta, String doneMessage) {
        if (cacheBusy) {
            setStatus("正在清理缓存，请稍候…");
            return;
        }
        cacheBusy = true;
        setStatus("正在清理缓存…");
        worker.execute(() -> {
            try {
                if (media) {
                    new MediaCache(this).clear();
                }
                if (meta) {
                    CoverDiskCache.clear(this);
                    new CatalogRepository(this).clear();
                    new DetailCache(this).clear();
                }
                StorageSnapshot snapshot = collectStorageSnapshot();
                runOnUiThread(() -> {
                    cacheBusy = false;
                    if (isFinishing() || isDestroyed()) return;
                    lastStorage = snapshot;
                    bindStorageSnapshot(snapshot);
                    setStatus(doneMessage);
                });
            } catch (Throwable error) {
                runOnUiThread(() -> {
                    cacheBusy = false;
                    if (isFinishing() || isDestroyed()) return;
                    setStatus("清理缓存失败，请稍后重试。");
                });
            }
        });
    }

    private StorageSnapshot collectStorageSnapshot() {
        MediaCache mediaCache = new MediaCache(this);
        long mediaBytes = mediaCache.usedBytes();
        int mediaFiles = mediaCache.fileCount();
        long coverBytes = CoverDiskCache.usedBytes(this);
        long catalogBytes = new CatalogRepository(this).usedBytes();
        long detailBytes = new DetailCache(this).usedBytes();
        long maxBytes = PlayerPreferences.mediaCacheMaxBytes(this);
        return new StorageSnapshot(mediaBytes, mediaFiles, coverBytes, catalogBytes + detailBytes, maxBytes);
    }

    private void bindStorageSnapshot(StorageSnapshot snapshot) {
        if (snapshot == null || mediaSizeView == null) return;
        String mediaText = PlayerPreferences.formatBytes(snapshot.mediaBytes)
                + "（" + snapshot.mediaFiles + " 个文件） / 上限 "
                + PlayerPreferences.formatBytes(snapshot.maxMediaBytes);
        mediaSizeView.setText(mediaText);
        if (mediaProgressBar != null) {
            mediaProgressBar.setProgress(PlayerPreferences.cacheUsagePercent(
                    snapshot.mediaBytes, snapshot.maxMediaBytes));
        }
        if (coverSizeView != null) {
            coverSizeView.setText(PlayerPreferences.formatBytes(snapshot.coverBytes));
        }
        if (metaSizeView != null) {
            metaSizeView.setText(PlayerPreferences.formatBytes(snapshot.metaBytes));
        }
        if (totalSizeView != null) {
            totalSizeView.setText(PlayerPreferences.formatBytes(snapshot.totalBytes()));
        }
    }

    // ------------------------------------------------------------ 分组 3：账号与数据

    private void buildAccountPanel(List<List<View>> rightRows) {
        // 卡片 1：当前账号状态
        LinearLayout statusCard = createCard();
        statusCard.addView(cardTitle("当前账号状态"));

        LinearLayout identityRow = TvUi.row(this);
        identityRow.setPadding(0, dp(10), 0, dp(4));
        accountNameView = TvUi.heading(this, "读取中…", 20);
        accountNameView.setSingleLine(true);
        accountNameView.setEllipsize(TextUtils.TruncateAt.END);
        identityRow.addView(accountNameView, new LinearLayout.LayoutParams(0, -2, 1f));

        accountBadgeView = TvUi.pill(this, "本机模式", TvUi.DIM, TvUi.SURFACE, TvUi.STROKE);
        identityRow.addView(accountBadgeView, new LinearLayout.LayoutParams(-2, -2));
        statusCard.addView(identityRow);

        accountSubView = TvUi.text(this, "", 13, TvUi.DIM);
        accountSubView.setPadding(0, dp(2), 0, dp(14));
        statusCard.addView(accountSubView);

        LinearLayout statsRow = TvUi.row(this);
        LinearLayout historyBox = statTile("观看历史");
        historyCountView = (TextView) historyBox.getTag();
        LinearLayout favBox = statTile("我的追剧");
        favoritesCountView = (TextView) favBox.getTag();
        LinearLayout.LayoutParams leftTileLp = new LinearLayout.LayoutParams(0, -2, 1f);
        leftTileLp.rightMargin = dp(12);
        statsRow.addView(historyBox, leftTileLp);
        statsRow.addView(favBox, new LinearLayout.LayoutParams(0, -2, 1f));
        statusCard.addView(statsRow);
        addCardToDetail(statusCard, true);

        // 卡片 2：快捷入口
        LinearLayout shortcutCard = createCard();
        shortcutCard.addView(cardTitle("快捷操作"));
        TextView shortcutSub = TvUi.text(this,
                "支持电视扫码登录与手机验证码登录；本机观看记录和追剧数据按账号独立保存。", 12, TvUi.DIM);
        shortcutSub.setPadding(0, dp(4), 0, dp(12));
        shortcutCard.addView(shortcutSub);

        LinearLayout btnRow = optionRow();
        TextView accountBtn = actionButton("账号与扫码登录", "settings-open-account", true,
                () -> startActivity(new Intent(this, AccountActivity.class)));
        TextView favoritesBtn = actionButton("我的追剧", "settings-open-favorites", false,
                () -> startActivity(LibraryActivity.intent(this, true)));
        TextView historyBtn = actionButton("观看历史", "settings-open-history", false,
                () -> startActivity(LibraryActivity.intent(this, false)));

        addPillToRow(btnRow, accountBtn, true);
        addPillToRow(btnRow, favoritesBtn, true);
        addPillToRow(btnRow, historyBtn, false);
        shortcutCard.addView(btnRow);
        rightRows.add(Arrays.asList(accountBtn, favoritesBtn, historyBtn));
        addCardToDetail(shortcutCard, false);

        refreshAccountStats();
    }

    private void refreshAccountStats() {
        worker.execute(() -> {
            Account account = Account.load(this);
            LibraryRepository library = LibraryRepository.get(this);
            String owner = library.owner();
            HistoryStore store = library.store();
            int historyCount = store.count(owner);
            int favCount = store.favorites(owner).size();
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed() || accountNameView == null) return;
                if (account.loggedIn()) {
                    accountNameView.setText(account.displayName());
                    accountBadgeView.setText("已登录 · 云端同步");
                    accountBadgeView.setTextColor(TvUi.ACCENT);
                    accountBadgeView.setBackground(TvFocus.round(this, 999, TvUi.ACCENT_SOFT, TvUi.ACCENT, 1));
                    String uidText = account.uid.isEmpty() ? "已绑定当前红果会话" : "UID：" + account.uid;
                    accountSubView.setText(uidText + "  ·  观看进度与追剧自动与手机端同步");
                } else {
                    accountNameView.setText("未登录 · 本机模式");
                    accountBadgeView.setText("本机模式");
                    accountBadgeView.setTextColor(TvUi.DIM);
                    accountBadgeView.setBackground(TvFocus.round(this, 999, TvUi.SURFACE, TvUi.STROKE, 1));
                    accountSubView.setText("无需登录即可流畅看剧；登录后可跨设备同步历史与追剧。");
                }
                if (historyCountView != null) {
                    historyCountView.setText(historyCount + " 部");
                }
                if (favoritesCountView != null) {
                    favoritesCountView.setText(favCount + " 部");
                }
            });
        });
    }

    // ------------------------------------------------------------ 分组 4：更新与关于

    private void buildAboutPanel(List<List<View>> rightRows) {
        // 卡片 1：应用信息
        LinearLayout infoCard = createCard();
        infoCard.addView(cardTitle("应用信息"));
        addMetricLine(infoCard, "应用名称", "红果客厅 TV", TvUi.TEXT);
        addMetricLine(infoCard, "当前版本",
                BuildConfig.VERSION_NAME + "（versionCode " + BuildConfig.VERSION_CODE + "）", TvUi.ACCENT);
        addMetricLine(infoCard, "应用包名", "cn.hongguo.tv", TvUi.DIM);
        addCardToDetail(infoCard, true);

        // 卡片 2：更新设置
        LinearLayout updateCard = createCard();
        updateCard.addView(cardTitle("版本更新"));
        addSettingHeading(updateCard, "在线自动检查更新",
                "开启后应用在前台时每 15 分钟检查一次，新版本仅主动提示一次；播放中不打断。", false);

        boolean autoUpdate = PlayerPreferences.autoCheckUpdate(this);
        List<TextView> autoUpdateGroup = new ArrayList<>();
        LinearLayout switchRow = optionRow();
        TextView autoOn = optionPill("开启", "settings-auto-update:on", autoUpdate, () -> {
            PlayerPreferences.setAutoCheckUpdate(this, true);
            UpdateMonitorRuntime.get(this).refreshSettings();
            markSelected(autoUpdateGroup, 0);
            setStatus("已开启在线自动检查更新");
        });
        TextView autoOff = optionPill("关闭", "settings-auto-update:off", !autoUpdate, () -> {
            PlayerPreferences.setAutoCheckUpdate(this, false);
            UpdateMonitorRuntime.get(this).refreshSettings();
            markSelected(autoUpdateGroup, 1);
            setStatus("已关闭在线自动检查更新，仍可随时手动检查");
        });
        addPillToRow(switchRow, autoOn, true);
        addPillToRow(switchRow, autoOff, false);
        autoUpdateGroup.add(autoOn);
        autoUpdateGroup.add(autoOff);
        updateCard.addView(switchRow);
        rightRows.add(new ArrayList<>(autoUpdateGroup));

        LinearLayout checkRow = optionRow();
        checkRow.setPadding(0, dp(12), 0, 0);
        TextView checkBtn = actionButton("立即检查更新", "settings-check-update", true, this::checkUpdate);
        checkRow.addView(checkBtn, new LinearLayout.LayoutParams(-2, dp(44)));
        updateCard.addView(checkRow);
        rightRows.add(Collections.singletonList(checkBtn));
        addCardToDetail(updateCard, true);

        // 卡片 3：遥控器按键指南
        LinearLayout guideCard = createCard();
        guideCard.addView(cardTitle("遥控器按键指南"));
        addGuideRow(guideCard, "方向键（上 / 下 / 左 / 右）", "移动焦点、浏览片单、在设置页切换分组与选项");
        addGuideRow(guideCard, "确定键（OK / Enter）", "确认选择；播放页按确定键暂停或继续播放");
        addGuideRow(guideCard, "播放中 · 上键 / 菜单键", "唤起底部快捷设置（清晰度、倍速、画面、连播）");
        addGuideRow(guideCard, "播放中 · 左 / 右键", "快退或快进 10 秒");
        addGuideRow(guideCard, "播放中 · 下键", "快速打开选集列表");
        addGuideRow(guideCard, "返回键（Back）", "逐层收起弹窗与快捷栏，或返回上一页");
        addCardToDetail(guideCard, false);
    }

    // ------------------------------------------------------------ 更新检查与下载安装

    private void checkUpdate() {
        if (updateBusy) {
            setStatus("正在检查更新…");
            return;
        }
        updateBusy = true;
        setStatus("正在检查更新…");
        new Thread(() -> {
            Updater.Result r = Updater.check(this);
            runOnUiThread(() -> {
                updateBusy = false;
                if (!foreground || isFinishing() || isDestroyed()) return;
                setStatus(r.message());
                if (!r.ok) {
                    new AlertDialog.Builder(this)
                            .setTitle("检查更新失败")
                            .setMessage(r.error)
                            .setPositiveButton("知道了", null)
                            .show();
                    return;
                }
                UpdateMonitorRuntime.get(this).recordManualResult(r);
                if (!r.updateAvailable) {
                    ApkInstaller.cleanOld(this);
                    new AlertDialog.Builder(this)
                            .setTitle("已是最新版本")
                            .setMessage("当前版本 " + r.current)
                            .setPositiveButton("知道了", null)
                            .show();
                    return;
                }
                showUpdateDialog(r);
            });
        }, "settings-update-check").start();
    }

    private void showUpdateDialog(Updater.Result r) {
        String msg = r.notes.isEmpty() ? "是否下载并安装？" : r.notes;
        if (r.size > 0) {
            msg += "\n\n安装包 " + (r.size / 1024 / 1024) + "MB";
        }
        new AlertDialog.Builder(this)
                .setTitle("发现新版本 " + r.latest)
                .setMessage(msg)
                .setPositiveButton("下载并安装", (d, w) -> downloadAndInstall(r))
                .setNeutralButton("用浏览器下载", (d, w) -> Updater.openDownloadPage(this, r.pageUrl))
                .setNegativeButton("稍后", null)
                .show();
    }

    private void startInstall(File apk, String version) {
        if (!foreground || isFinishing() || isDestroyed()) return;
        if (updateHandoff.start(this, apk, version) == ApkInstaller.InstallResult.FAILED) {
            setStatus("安装包与当前应用不匹配，或系统安装器不可用。");
        }
    }

    private void downloadAndInstall(Updater.Result r) {
        if (r.apkUrl.isEmpty()) {
            new AlertDialog.Builder(this)
                    .setTitle("无法下载")
                    .setMessage("更新信息里没有安装包地址，请用浏览器下载。")
                    .setPositiveButton("知道了", null)
                    .show();
            return;
        }
        File dir = new File(getCacheDir(), "updates");
        if (!dir.isDirectory() && !dir.mkdirs()) {
            setStatus("无法创建下载目录");
            return;
        }
        File cached = ApkInstaller.findPending(this, r.latest);
        if (cached != null && cached.length() == r.size && sha256Matches(cached, r.sha256)) {
            setStatus("已下载完成，正在安装 " + r.latest + "…");
            startInstall(cached, r.latest);
            return;
        }
        File dst = new File(dir, "hongguo-tv-" + r.latest + ".apk");
        ProgressDialog pd = new ProgressDialog(this);
        pd.setTitle("下载更新 " + r.latest);
        pd.setMessage("准备中…");
        pd.setProgressStyle(ProgressDialog.STYLE_HORIZONTAL);
        pd.setMax(100);
        pd.setCancelable(false);
        pd.show();

        new Thread(() -> ApkInstaller.download(r.apkUrl, r.sha256, r.size, dst, new ApkInstaller.Progress() {
            @Override
            public void onProgress(int pct, long done, long total) {
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    pd.setProgress(pct);
                    pd.setMessage(pct + "%  " + (done / 1024 / 1024)
                            + " / " + (total / 1024 / 1024) + " MB");
                });
            }

            @Override
            public void onError(String message) {
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    pd.dismiss();
                    setStatus(message);
                    new AlertDialog.Builder(SettingsActivity.this)
                            .setTitle("下载失败")
                            .setMessage(message + "\n\n可以改用浏览器下载。")
                            .setPositiveButton("用浏览器", (d, w) ->
                                    Updater.openDownloadPage(SettingsActivity.this, r.pageUrl))
                            .setNegativeButton("取消", null)
                            .show();
                });
            }

            @Override
            public void onDone(File apk) {
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    pd.dismiss();
                    setStatus("下载完成，正在安装…");
                    startInstall(apk, r.latest);
                });
            }
        }), "settings-update-download").start();
    }

    private static boolean sha256Matches(File f, String expect) {
        try {
            return expect.equalsIgnoreCase(ApkInstaller.sha256(f));
        } catch (Throwable e) {
            return false;
        }
    }

    // ------------------------------------------------------------ UI 组件工厂

    private LinearLayout createCard() {
        LinearLayout card = TvUi.column(this);
        card.setBackground(TvFocus.round(this, 16, TvUi.BG_ELEVATED, TvUi.STROKE, 1));
        card.setPadding(dp(20), dp(16), dp(20), dp(16));
        card.setClipChildren(false);
        card.setClipToPadding(false);
        return card;
    }

    private void addCardToDetail(LinearLayout card, boolean withBottomGap) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        if (withBottomGap) {
            lp.bottomMargin = dp(14);
        }
        detailContent.addView(card, lp);
    }

    private TextView cardTitle(String text) {
        TextView title = TvUi.heading(this, text, 18);
        title.setTextColor(TvUi.TEXT);
        return title;
    }

    private void addSettingHeading(LinearLayout card, String title, String subtitle, boolean topSpacing) {
        TextView label = TvUi.heading(this, title, 15);
        label.setPadding(0, dp(topSpacing ? 16 : 10), 0, dp(3));
        card.addView(label);
        TextView desc = TvUi.text(this, subtitle, 12, TvUi.DIM);
        desc.setPadding(0, 0, 0, dp(10));
        card.addView(desc);
    }

    private LinearLayout optionRow() {
        LinearLayout row = TvUi.row(this);
        row.setClipChildren(false);
        row.setClipToPadding(false);
        return row;
    }

    private TextView optionPill(String label, String tag, boolean selected, Runnable action) {
        TextView pill = TvUi.text(this, label, 14, selected ? TvUi.ACCENT : TvUi.TEXT);
        if (selected) {
            pill.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        }
        pill.setId(View.generateViewId());
        pill.setTag(tag);
        pill.setContentDescription(label);
        pill.setGravity(Gravity.CENTER);
        pill.setSingleLine(true);
        pill.setEllipsize(TextUtils.TruncateAt.END);
        pill.setMinWidth(dp(84));
        pill.setMinHeight(dp(42));
        pill.setPadding(dp(18), 0, dp(18), 0);
        pill.setFocusable(true);
        pill.setFocusableInTouchMode(true);
        pill.setClickable(true);
        pill.setSelected(selected);
        pill.setBackground(optionPillBackground());
        pill.setOnClickListener(v -> action.run());
        pill.setOnFocusChangeListener((v, hasFocus) -> {
            if (hasFocus) TvFocus.scrollIntoView(v);
        });
        TvFocus.enableSingleTapActivation(pill);
        return pill;
    }

    private TextView actionButton(String label, String tag, boolean primary, Runnable action) {
        TextView btn = TvUi.button(this, label, primary, action);
        btn.setTag(tag);
        btn.setTextSize(14);
        btn.setSingleLine(true);
        btn.setEllipsize(TextUtils.TruncateAt.END);
        btn.setPadding(dp(16), 0, dp(16), 0);
        btn.setMinHeight(dp(44));
        btn.setOnFocusChangeListener((v, hasFocus) -> {
            if (hasFocus) TvFocus.scrollIntoView(v);
        });
        return btn;
    }

    private void addPillToRow(LinearLayout row, View pill, boolean withRightGap) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, dp(44));
        if (withRightGap) {
            lp.rightMargin = dp(10);
        }
        row.addView(pill, lp);
    }

    private void markSelected(List<TextView> group, int selectedIndex) {
        for (int i = 0; i < group.size(); i++) {
            TextView pill = group.get(i);
            boolean selected = i == selectedIndex;
            pill.setSelected(selected);
            pill.setTextColor(selected ? TvUi.ACCENT : TvUi.TEXT);
            pill.setTypeface(Typeface.DEFAULT, selected ? Typeface.BOLD : Typeface.NORMAL);
        }
    }

    private TextView addMetricLine(LinearLayout card, String label, String initialValue, int valueColor) {
        LinearLayout row = TvUi.row(this);
        row.setPadding(0, dp(8), 0, dp(2));
        TextView k = TvUi.text(this, label, 14, TvUi.DIM);
        row.addView(k, new LinearLayout.LayoutParams(0, -2, 1f));
        TextView v = TvUi.text(this, initialValue, 14, valueColor);
        v.setSingleLine(true);
        v.setEllipsize(TextUtils.TruncateAt.END);
        row.addView(v, new LinearLayout.LayoutParams(-2, -2));
        card.addView(row);
        return v;
    }

    private LinearLayout statTile(String label) {
        LinearLayout box = TvUi.column(this);
        box.setBackground(TvFocus.round(this, 12, TvUi.SURFACE, TvUi.STROKE, 1));
        box.setPadding(dp(16), dp(12), dp(16), dp(12));
        TextView title = TvUi.text(this, label, 12, TvUi.DIM);
        box.addView(title);
        TextView value = TvUi.heading(this, "0 部", 20);
        value.setTextColor(TvUi.ACCENT);
        value.setPadding(0, dp(4), 0, 0);
        box.addView(value);
        box.setTag(value);
        return box;
    }

    private void addGuideRow(LinearLayout card, String keyLabel, String desc) {
        LinearLayout row = TvUi.row(this);
        row.setPadding(0, dp(8), 0, dp(2));
        TextView keyPill = TvUi.pill(this, keyLabel, TvUi.ACCENT, TvUi.SURFACE, TvUi.STROKE);
        keyPill.setTextSize(12);
        keyPill.setPadding(dp(10), dp(4), dp(10), dp(4));
        LinearLayout.LayoutParams keyLp = new LinearLayout.LayoutParams(-2, -2);
        keyLp.rightMargin = dp(12);
        row.addView(keyPill, keyLp);

        TextView descView = TvUi.text(this, desc, 13, TvUi.DIM);
        row.addView(descView, new LinearLayout.LayoutParams(0, -2, 1f));
        card.addView(row);
    }

    private StateListDrawable tabBackground() {
        StateListDrawable bg = new StateListDrawable();
        bg.addState(new int[]{android.R.attr.state_focused},
                TvFocus.round(this, 12, 0xFF2B3E5A, TvUi.ACCENT_BRIGHT, 2));
        bg.addState(new int[]{android.R.attr.state_pressed},
                TvFocus.round(this, 12, 0xFF2B3E5A, TvUi.ACCENT_BRIGHT, 2));
        bg.addState(new int[]{android.R.attr.state_selected},
                TvFocus.round(this, 12, 0xFF203048, TvUi.ACCENT, 1));
        bg.addState(new int[]{},
                TvFocus.round(this, 12, 0x00000000, 0, 0));
        return bg;
    }

    private StateListDrawable optionPillBackground() {
        StateListDrawable bg = new StateListDrawable();
        bg.addState(new int[]{android.R.attr.state_focused},
                TvFocus.round(this, 12, 0xFF2B3E5A, TvUi.ACCENT_BRIGHT, 2));
        bg.addState(new int[]{android.R.attr.state_pressed},
                TvFocus.round(this, 12, 0xFF2B3E5A, TvUi.ACCENT_BRIGHT, 2));
        bg.addState(new int[]{android.R.attr.state_selected},
                TvFocus.round(this, 12, 0xFF203048, TvUi.ACCENT, 1));
        bg.addState(new int[]{},
                TvFocus.round(this, 12, TvUi.SURFACE, TvUi.STROKE, 1));
        return bg;
    }

    private TextView findTabButton(String tabKey) {
        for (int i = 0; i < TABS.length && i < tabButtons.size(); i++) {
            if (TABS[i][0].equals(tabKey)) {
                return tabButtons.get(i);
            }
        }
        return null;
    }

    private static boolean isValidTab(String tabKey) {
        for (String[] tab : TABS) {
            if (tab[0].equals(tabKey)) return true;
        }
        return false;
    }

    private static String tabSubtitle(String tabKey) {
        for (String[] tab : TABS) {
            if (tab[0].equals(tabKey)) return tab[2];
        }
        return "";
    }

    private void setStatus(String text) {
        if (statusView != null && !isDestroyed()) {
            statusView.setText(text);
        }
    }

    private int dp(int value) {
        return TvUi.dp(this, value);
    }
}
