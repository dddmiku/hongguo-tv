package cn.hongguo.tv.ui;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.media.MediaPlayer;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.GridLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import cn.hongguo.tv.api.Api;
import cn.hongguo.tv.cache.MediaCache;
import cn.hongguo.tv.cache.PlayProgress;
import cn.hongguo.tv.media.EpisodePreparer;
import cn.hongguo.tv.media.TrackPicker;
import cn.hongguo.tv.media.SeasonPlaybackCoordinator;
import cn.hongguo.tv.media.PreparationCancellation;
import cn.hongguo.tv.media.PlaybackEndGuard;
import cn.hongguo.tv.cache.SeasonRepository;

/**
 * 播放页：连续播放 + 进度记忆 + 清晰度切换 + 倍速。
 *
 * 电视遥控器交互：
 *   确定 / 播放暂停 —— 暂停或继续
 *   左 / 右        —— 快退 / 快进 10 秒
 *   上 / 菜单 / M  —— 底部快捷设置，不暂停视频
 *   下             —— 选集
 *   设置打开时左右选项目，确定直接选档；返回逐层收起后才退出播放。
 *
 * 为什么用 MediaPlayer 而不是 ExoPlayer：
 *   包体约束。解密后已是标准 mp4（hvc1 + mp4a），系统解码器够用。
 *   老电视对 H.265 的支持依赖厂商，TrackPicker 已先问过系统解码能力。
 */
public class PlayerActivity extends TvActivity implements SurfaceHolder.Callback {

    private static final String TAG = "HgPlayer";

    public static final String EXTRA_SERIES_ID = "series_id";
    public static final String EXTRA_TITLE = "title";
    public static final String EXTRA_COVER = "cover";
    public static final String EXTRA_EPISODES = "episodes";
    public static final String EXTRA_START_INDEX = "start_index";
    private static final String STATE_IDENTITY = "playback_identity";
    private static final String STATE_POSITION = "start_position_ms";

    private static final int SEEK_MS = 10000;
    /** 进度自动保存间隔。 */
    private static final long SAVE_INTERVAL_MS = 5000;
    /** 可用倍速。 */
    private static final float[] SPEEDS = {1.0f, 1.25f, 1.5f, 2.0f};

    private SurfaceView surface;
    private TextView status;
    private TextView titleView;
    private TextView timeView;
    private TextView qualityView;
    /** 收藏按钮：显示当前是否已收藏，点击切换。 */
    private TextView favView;
    /** 当前剧是否在云端书架里；未登录或还没查过时为 false。 */
    private volatile boolean favorited;
    private boolean favoriteBusy;
    /** 是否已经成功查过一次书架状态（决定按钮文案能不能信）。 */
    private volatile boolean favoriteKnown;
    /** 系列封面（进度上报用，让手机端历史里也有图）。 */
    private String seriesCover = "";
    private ProgressBar bar;
    private LinearLayout overlay;

    private MediaPlayer player;
    private boolean prepared;
    private boolean surfaceReady;
    private File pendingFile;

    private final Handler ui = new Handler(Looper.getMainLooper());

    private Api api;
    private MediaCache cache;
    private PlayProgress progress;
    private EpisodePreparer preparer;
    /** 账号接口：登录后把进度同步到云端（手机「历史」页能看到）。 */
    private cn.hongguo.tv.account.AccountApi account;
    /** 云端已知的最新集号；0 表示还没读过。 */
    private volatile int cloudEpisode;
    /** 上一次上报的「集号|位置」，避免每个 tick 都打一次网络。 */
    private String lastReported = "";

    private String seriesId;
    private String seriesTitle;
    private final List<Ep> episodes = new ArrayList<>();
    private int index;
    private volatile int loadGeneration;
    private cn.hongguo.tv.cache.LibraryRepository library;
    private String playbackOwner;
    private long requestedStartPosition=-1;
    private boolean forceFlush;
    private boolean autoplay=true;
    private boolean foreground;
    private LinearLayout quickSettings, quickCategories, quickOptions;
    private HorizontalScrollView quickCategoryScroll;
    private HorizontalScrollView quickOptionScroll;
    private TextView quickHint;
    private final List<TextView> quickButtons = new ArrayList<>();
    private final List<TextView> quickChoices = new ArrayList<>();
    private String quickGroup = "";
    private int quickRoutedKey;
    private android.app.AlertDialog episodePicker;
    private android.app.AlertDialog seasonPicker;
    private TextView seasonsView;
    private TextView seasonsQuickButton;
    private SeasonRepository seasons;
    private SeasonRepository.Overview seasonOverview;
    private final SeasonPlaybackCoordinator seasonPlayback = new SeasonPlaybackCoordinator();
    private final PlaybackEndGuard playbackEnd = new PlaybackEndGuard();
    private int completedPosition = -1;
    /** EpisodePreparer writes fixed cache files; serialize preparation without another decoder. */
    private static final Object preparationLock = new Object();
    private PreparationCancellation episodePreparation, seasonPreparation;
    /** One file-only warm job; selection adopts the same download/decryption. */
    private EpisodeLoad nextEpisodeLoad, activeEpisodeLoad;
    private static final class EpisodeLoad {
        final String series, identity, vid;
        final int episodeIndex, number, cap;
        final PreparationCancellation cancellation = new PreparationCancellation();
        File file;
        String definition = "";
        int request;
        volatile boolean finished;
        EpisodeLoad(String series, String identity, Ep episode, int index, int cap) {
            this.series=series;this.identity=identity;this.vid=episode.vid;
            this.number=episode.num;this.episodeIndex=index;this.cap=cap;
        }
    }
    private boolean overviewBusy, showSeasonsWhenReady, nextPreparing, switchingSeason;
    private String overviewError = "", nextError = "";
    private SeasonTarget nextTarget;
    private SeasonRepository.Season retrySeason;
    private String playbackIdentity;
    private int favoriteGeneration;
    private boolean userPaused, seeking, armAfterSeekAdvance;
    private boolean playbackWanted = true;
    private boolean preparingPlayer, playbackFailed, pendingAutoAdvance;
    private int seekSettledPosition;
    private PlayerPlaybackSession playbackSession;
    private long lastSessionUpdateMs;

    private static final class SeasonTarget {
        SeasonRepository.Season season;
        List<Ep> episodes;
        File file;
        String definition;
        int cap, firstIndex;
    }


    /** 当前清晰度上限，用于切换。 */
    private int capIndex;
    /** Test-visible playback state; harmless in production. */
    volatile int playbackPositionProbe;
    volatile int playbackDurationProbe;
    volatile String playbackStatusProbe = "";
    private static final int[] CAPS = {1080, 720, 480};
    private static final String[] CAP_NAMES = {"1080p", "720p", "480p"};
    /** 当前倍速下标。 */
    private int speedIndex;

    /** 实际选中的清晰度名（TrackPicker 可能因设备能力降档）。 */
    private String actualDefinition = "";

    private final Runnable saveTick = new Runnable() {
        @Override
        public void run() {
            if (!foreground || isFinishing() || isDestroyed()) return;
            saveProgress();
            ui.postDelayed(this, SAVE_INTERVAL_MS);
        }
    };

    private static final class Ep {
        String vid;
        int num;
        String title;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        String identity = cn.hongguo.tv.account.Account.load(this).sessionIdentity();
        if (savedInstanceState != null && savedInstanceState.containsKey(EXTRA_SERIES_ID)) {
            if (!identity.equals(savedInstanceState.getString(STATE_IDENTITY, ""))) { finish(); return; }
            restorePlaybackIntent(savedInstanceState);
        }
        String intentIdentity = getIntent().getStringExtra(STATE_IDENTITY);
        if (intentIdentity != null && !identity.equals(intentIdentity)) { finish(); return; }
        getIntent().putExtra(STATE_IDENTITY, identity);
        cn.hongguo.tv.sign.RequestSigner.bind(this);
        seriesId = getIntent().getStringExtra(EXTRA_SERIES_ID);
        seriesTitle = getIntent().getStringExtra(EXTRA_TITLE);
        seriesCover = getIntent().getStringExtra(EXTRA_COVER);
        if (seriesCover == null) {
            seriesCover = "";
        }
        parseEpisodes(getIntent().getStringExtra(EXTRA_EPISODES));
        if (episodes.isEmpty()) {
            finish();
            return;
        }

        api = new Api(this);
        cache = new MediaCache(this);
        progress = new PlayProgress(this);
        playbackSession = new PlayerPlaybackSession(this);
        library = cn.hongguo.tv.cache.LibraryRepository.get(this);
        playbackOwner = library.owner();
        playbackIdentity = cn.hongguo.tv.account.Account.load(this).sessionIdentity();
        seasons = new SeasonRepository(api);
        seasonPlayback.enter(seriesId, playbackIdentity);
        requestedStartPosition = getIntent().getLongExtra("start_position_ms",-1);
        autoplay = cn.hongguo.tv.cache.PlayerPreferences.autoplay(this);
        capIndex = Math.max(0, Math.min(CAPS.length - 1, cn.hongguo.tv.cache.PlayerPreferences.quality(this)));
        speedIndex = Math.max(0, Math.min(SPEEDS.length - 1, cn.hongguo.tv.cache.PlayerPreferences.speed(this)));
        preparer = new EpisodePreparer(cache);
        account = new cn.hongguo.tv.account.AccountApi(this);
        // 沿用上次选的画面比例模式
        aspectMode = progress.aspectMode();
        if (savedInstanceState != null && savedInstanceState.containsKey(EXTRA_SERIES_ID)) {
            capIndex = Math.max(0, Math.min(CAPS.length - 1, savedInstanceState.getInt("player_quality", capIndex)));
            speedIndex = Math.max(0, Math.min(SPEEDS.length - 1, savedInstanceState.getInt("player_speed", speedIndex)));
            aspectMode = Math.max(0, Math.min(MODE_NAMES.length - 1, savedInstanceState.getInt("player_aspect", aspectMode)));
            autoplay = savedInstanceState.getBoolean("player_autoplay", autoplay);
            playbackWanted = savedInstanceState.getBoolean("player_wanted", true);
        }

        buildUi();

        // 续播：优先用 Intent 指定的集，否则用记忆里的集
        int start = getIntent().getIntExtra(EXTRA_START_INDEX, -1);
        if (start < 0) {
            start = indexOfEpisode(progress.episode(seriesId));
        }
        index = Math.max(0, Math.min(start, episodes.size() - 1));
        // 后台读一次云端最新集号，用于进度合并保护（不阻塞播放）
        library.uploadPending();
        // 后台查一次收藏状态（未登录会立刻返回，不发请求）
        loadFavoriteState();
    }

    private void buildUi() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        // Surface 包一层裁剪容器：「填充」模式下 Surface 会比屏幕大，
        // 不裁剪会溢出到别的界面之上。clipChildren 让超出部分被切掉，
        // 这正是「填充」想要的视觉效果（放大后裁边）。
        FrameLayout videoBox = new FrameLayout(this);
        videoBox.setClipChildren(true);
        videoBox.setClipToPadding(true);

        surface = new SurfaceView(this);
        surface.getHolder().addCallback(this);
        videoBox.addView(surface, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        root.addView(videoBox, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // 控制层放在**底部**。
        //
        // 为什么在下面：竖屏短剧的画面居中、上下都有黑边，信息放顶部会
        // 压在画面上方的大片黑边里，离画面太远看着散。放底部是播放器
        // 的通行做法（进度条本来就在底部，标题紧贴它更自然）。
        //
        // 外层用 FrameLayout 让内容贴底；内层 LinearLayout 排内容。
        FrameLayout bottomBar = new FrameLayout(this);
        // 不要给控制栏加渐变背景。
        //
        // 早先用黑色渐变「保证文字可读」，但它会永久压暗画面底部 ——
        // 控制栏淡出后那层渐变还在（alpha 动画作用在 overlay 上，
        // bottomBar 的背景不受影响），观感很差。
        // 现在只在控制栏实际显示时给 overlay 一个半透明底，
        // 隐藏后画面上不留任何遮挡。
        bottomBar.setBackgroundColor(Color.TRANSPARENT);

        overlay = new LinearLayout(this);
        overlay.setOrientation(LinearLayout.VERTICAL);
        // 半透明底只挂在 overlay 上，跟着 alpha 动画一起淡出。
        // 顶部透明到底部深海蓝暗场渐变，与画面自然融合且隐藏后画面无任何遮挡。
        GradientDrawable ovBg = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0x000A111D, 0xCC0A111D, 0xF20A111D});
        overlay.setBackground(ovBg);
        // 安全边距：电视 overscan 会裁边，信息必须留在 5%（约 48dp）以内。
        overlay.setPadding(dp(48), dp(28), dp(48), dp(28));
        FrameLayout.LayoutParams ovlp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        ovlp.gravity = Gravity.BOTTOM;
        bottomBar.addView(overlay, ovlp);

        titleView = new TextView(this);
        titleView.setTextColor(TvUi.TEXT);
        titleView.setTextSize(24);
        titleView.setTypeface(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD);
        titleView.setIncludeFontPadding(false);
        titleView.setMaxLines(1);
        titleView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        overlay.addView(titleView);

        // 状态 + 时间 + 清晰度 放同一行，横向排列更紧凑
        LinearLayout infoRow = new LinearLayout(this);
        infoRow.setOrientation(LinearLayout.HORIZONTAL);
        infoRow.setGravity(Gravity.CENTER_VERTICAL);
        infoRow.setPadding(0, dp(10), 0, dp(10));

        status = new TextView(this);
        status.setTextColor(TvUi.DIM);
        status.setTextSize(14);
        infoRow.addView(status);

        timeView = new TextView(this);
        timeView.setTextColor(0xFFD2DCEB);
        timeView.setTextSize(14);
        timeView.setFontFeatureSettings("tnum");
        timeView.setPadding(dp(16), 0, 0, 0);
        infoRow.addView(timeView);

        // 清晰度标签：当前档位 + 点击切换入口。
        // 之前只能用遥控器按菜单键切，屏幕上没提示，用户不知道有这功能。
        //
        // 注意：这个 View 不能抢焦点。播放页的所有按键都由 Activity
        // 的 onKeyDown 统一处理，如果它变成 focusable，按确定会先落到
        // 它身上触发切换清晰度（实测踩过：按确定想暂停，结果换了档）。
        qualityView = new TextView(this);
        qualityView.setTextColor(TvUi.TEXT);
        qualityView.setTextSize(13);
        qualityView.setIncludeFontPadding(false);
        qualityView.setPadding(dp(12), dp(5), dp(12), dp(5));
        qualityView.setFocusable(false);
        qualityView.setFocusableInTouchMode(false);
        qualityView.setBackground(TvFocus.round(this, 999, TvUi.SURFACE, TvUi.STROKE, 1));
        // 点击当前画质直接显示全部档位；遥控器上键进入同一快捷条。
        qualityView.setOnClickListener(v -> { showPlaybackMenu(); showQuickOptions("quality"); });
        LinearLayout.LayoutParams qlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        qlp.setMargins(dp(16), 0, 0, 0);
        infoRow.addView(qualityView, qlp);

        TextView episodeView = overlayAction("选集", this::showEpisodePicker);
        LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        elp.setMargins(dp(10), 0, 0, 0);
        infoRow.addView(episodeView, elp);
        seasonsView = overlayAction("全部季", this::showSeasonPicker);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.setMargins(dp(10), 0, 0, 0);
        infoRow.addView(seasonsView, slp);

        // 收藏按钮：遥控器按 F（菜单键已被清晰度占用），或鼠标点击。
        // 和 qualityView 一样不能 focusable —— 播放页所有按键由 onKeyDown
        // 统一处理，可聚焦的子 View 会先吃掉确定键。
        favView = new TextView(this);
        favView.setTextColor(TvUi.TEXT);
        favView.setTextSize(13);
        favView.setIncludeFontPadding(false);
        favView.setPadding(dp(12), dp(5), dp(12), dp(5));
        favView.setFocusable(false);
        favView.setFocusableInTouchMode(false);
        favView.setBackground(TvFocus.round(this, 999, TvUi.SURFACE, TvUi.STROKE, 1));
        favView.setOnClickListener(v -> toggleFavorite());
        LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        flp.setMargins(dp(10), 0, 0, 0);
        infoRow.addView(favView, flp);
        updateFavoriteLabel();

        overlay.addView(infoRow);

        bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(1000);
        bar.setProgressTintList(android.content.res.ColorStateList.valueOf(TvUi.ACCENT));
        bar.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(0x4DFFFFFF));
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(4));
        blp.topMargin = dp(2);
        overlay.addView(bar, blp);
        TextView hint=TvUi.text(this,"确定  暂停/继续    左右  快进退    上/菜单  快捷设置    下  选集",13,TvUi.DIM);
        hint.setPadding(0,dp(12),0,0);overlay.addView(hint);

        // bottomBar 自己必须贴底。
        //
        // 早先只给内部的 overlay 设了 gravity=BOTTOM，但 bottomBar 本身
        // 是 WRAP_CONTENT 且没设 gravity，FrameLayout 默认把它放顶部 ——
        // 结果整块控制栏跑到屏幕上方，还压了一条黑渐变在画面上。
        // 外层 LayoutParams 的 gravity 才是决定位置的那个。
        FrameLayout.LayoutParams barLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        barLp.gravity = Gravity.BOTTOM;
        root.addView(bottomBar, barLp);

        buildQuickSettings(root);

        setContentView(root);
    }

    /** A two-row, bottom-anchored control surface, never a dimming modal window. */
    private void buildQuickSettings(FrameLayout root) {
        quickSettings = TvUi.column(this);
        quickSettings.setTag("player-quick-settings");
        quickSettings.setPadding(dp(48), dp(12), dp(48), dp(24));
        GradientDrawable qsBg = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xF00D1729, 0xFA09101D});
        float qsRadius = dp(16);
        qsBg.setCornerRadii(new float[]{qsRadius, qsRadius, qsRadius, qsRadius, 0, 0, 0, 0});
        qsBg.setStroke(dp(1), 0x44ECC98E);
        quickSettings.setBackground(qsBg);
        quickSettings.setVisibility(View.GONE);
        quickCategories = TvUi.row(this);
        quickCategories.setTag("player-quick-categories");
        for (String group : new String[]{"quality", "speed", "aspect", "autoplay", "episodes", "seasons", "favorite", "return"}) {
            TextView button = TvUi.button(this, "", false, () -> selectQuickCategory(group));
            button.setTag("player-quick:" + group);
            button.setTextSize(12);
            button.setMaxLines(2);
            button.setEllipsize(android.text.TextUtils.TruncateAt.END);
            button.setPadding(dp(6), 0, dp(6), 0);
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(dp(88), ViewGroup.LayoutParams.WRAP_CONTENT);
            params.setMargins(0, 0, "return".equals(group) ? 0 : dp(6), 0);
            quickCategories.addView(button, params);
            quickButtons.add(button);
            if ("seasons".equals(group)) seasonsQuickButton = button;
        }
        quickCategoryScroll = new HorizontalScrollView(this);
        quickCategoryScroll.setTag("player-quick-category-scroll");
        quickCategoryScroll.setFocusable(false);
        quickCategoryScroll.setHorizontalScrollBarEnabled(false);
        quickCategoryScroll.setFillViewport(true);
        quickCategoryScroll.setSmoothScrollingEnabled(false);
        quickCategoryScroll.addView(quickCategories, new FrameLayout.LayoutParams(-1, -2));
        quickCategoryScroll.addOnLayoutChangeListener((v, l, t, r, b, oldL, oldT, oldR, oldB) -> {
            if (r - l != oldR - oldL) layoutQuickCategories();
        });
        quickSettings.addView(quickCategoryScroll, new LinearLayout.LayoutParams(-1, -2));
        quickOptions = TvUi.row(this);
        quickOptions.setTag("player-quick-options");
        quickOptions.setVisibility(View.GONE);
        quickOptionScroll = new HorizontalScrollView(this);
        quickOptionScroll.setTag("player-quick-option-scroll");
        quickOptionScroll.setFocusable(false);
        quickOptionScroll.setHorizontalScrollBarEnabled(false);
        quickOptionScroll.setFillViewport(true);
        quickOptionScroll.setSmoothScrollingEnabled(false);
        quickOptionScroll.setVisibility(View.GONE);
        quickOptionScroll.addView(quickOptions, new FrameLayout.LayoutParams(-1, -2));
        quickOptionScroll.addOnLayoutChangeListener((v, l, t, r, b, oldL, oldT, oldR, oldB) -> {
            if (r - l != oldR - oldL) layoutQuickOptions();
        });
        LinearLayout.LayoutParams optionParams = new LinearLayout.LayoutParams(-1, -2);
        optionParams.topMargin = dp(8);
        quickSettings.addView(quickOptionScroll, optionParams);
        quickHint = TvUi.text(this, "左右选设置 · 确定选档 · 返回回画面", 12, TvUi.DIM);
        quickHint.setTag("player-quick-hint");
        quickHint.setMaxLines(2);
        quickHint.setPadding(0, dp(8), 0, 0);
        quickSettings.addView(quickHint, new LinearLayout.LayoutParams(-1, -2));
        FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
        root.addView(quickSettings, params);
        updateQuickLabels();
    }

    private boolean quickSettingsVisible() {
        return quickSettings != null && quickSettings.getVisibility() == View.VISIBLE;
    }

    private void updateQuickLabels() {
        if (quickButtons.isEmpty()) return;
        String actual = actualDefinition == null ? "" : actualDefinition;
        String[] labels = {"清晰度\n" + CAP_NAMES[capIndex], "倍速\n" + trimSpeed() + "×",
                "画面\n" + MODE_NAMES[aspectMode], "连播\n" + (autoplay ? "开启" : "关闭"),
                "选集\n第 " + (episodes.isEmpty() ? 1 : episodes.get(index).num) + " 集",
                "全部季", favoriteBusy ? "追剧\n确认中" : favorited ? "已追剧" : "追剧", "返回播放"};
        for (int i = 0; i < quickButtons.size(); i++) {
            TextView button = quickButtons.get(i);
            button.setText(labels[i]);
            button.setContentDescription(labels[i].replace('\n', ' '));
        }
        layoutQuickCategories();
        layoutQuickOptions();
        if ("quality".equals(quickGroup)) quickHint.setText("选择画质上限 · 当前画面 "
                + (actual.isEmpty() ? "正在准备" : actual) + "，实际以片源和设备解码能力为准");
        else if ("speed".equals(quickGroup)) quickHint.setText("左右直接选倍速 · 确定应用 · 不重新取流");
        else if ("aspect".equals(quickGroup)) quickHint.setText("适应保留完整画面 · 填充可裁边 · 拉伸铺满");
        else if ("autoplay".equals(quickGroup)) quickHint.setText("直接选择自动连播状态 · 当前剧集继续播放");
        else quickHint.setText("左右选设置 · 确定选档 · 返回回画面");
    }

    /** Lay out visible quick controls; narrow/large-font stages scroll the same single row. */
    private void layoutQuickCategories() {
        if (quickCategoryScroll == null || quickButtons.isEmpty()) return;
        List<TextView> visible = new ArrayList<>();
        for (TextView button : quickButtons) if (button.getVisibility() == View.VISIBLE) visible.add(button);
        if (visible.isEmpty()) return;
        int width = quickCategoryScroll.getWidth() - quickCategoryScroll.getPaddingLeft()
                - quickCategoryScroll.getPaddingRight();
        if (width <= 0) return;
        int gap = dp(6), minimumWidth = dp(88), minimumHeight = dp(44);
        for (TextView button : visible) {
            float textWidth = 0;
            for (String line : button.getText().toString().split("\\n", -1))
                textWidth = Math.max(textWidth, button.getPaint().measureText(line));
            minimumWidth = Math.max(minimumWidth, (int) Math.ceil(textWidth)
                    + button.getCompoundPaddingLeft() + button.getCompoundPaddingRight());
            android.graphics.Paint.FontMetricsInt metrics = button.getPaint().getFontMetricsInt();
            minimumHeight = Math.max(minimumHeight, (metrics.descent - metrics.ascent) * 2
                    + button.getCompoundPaddingTop() + button.getCompoundPaddingBottom());
        }
        int cellWidth = Math.max(minimumWidth, (width - gap * (visible.size() - 1)) / visible.size());
        int rowWidth = Math.max(width, cellWidth * visible.size() + gap * (visible.size() - 1));
        ViewGroup.LayoutParams previous = quickCategories.getLayoutParams();
        if (previous == null || previous.width != rowWidth || previous.height != ViewGroup.LayoutParams.WRAP_CONTENT)
            quickCategories.setLayoutParams(new FrameLayout.LayoutParams(rowWidth, ViewGroup.LayoutParams.WRAP_CONTENT));
        for (int i = 0; i < visible.size(); i++) {
            TextView button = visible.get(i);
            if (button.getMinHeight() != minimumHeight) button.setMinHeight(minimumHeight);
            LinearLayout.LayoutParams params = (LinearLayout.LayoutParams) button.getLayoutParams();
            int margin = i + 1 == visible.size() ? 0 : gap;
            if (params.width != cellWidth || params.height != ViewGroup.LayoutParams.WRAP_CONTENT
                    || params.weight != 0f || params.rightMargin != margin) {
                params = new LinearLayout.LayoutParams(cellWidth, ViewGroup.LayoutParams.WRAP_CONTENT);
                params.setMargins(0, 0, margin, 0);
                button.setLayoutParams(params);
            }
        }
    }

    private void selectQuickCategory(String group) {
        if (!quickSettingsVisible() || !playbackUiActive()) return;
        if ("episodes".equals(group)) { closeQuickSettings(); showEpisodePicker(); }
        else if ("seasons".equals(group)) { closeQuickSettings(); showSeasonPicker(); }
        else if ("favorite".equals(group)) { closeQuickSettings(); toggleFavorite(); }
        else if ("return".equals(group)) closeQuickSettings();
        else showQuickOptions(group);
    }

    /** Preserve each full direct-choice label; narrow/large fonts scroll without wrapping or cropping. */
    private void layoutQuickOptions() {
        if (quickOptionScroll == null || quickChoices.isEmpty()) return;
        int width = quickOptionScroll.getWidth() - quickOptionScroll.getPaddingLeft()
                - quickOptionScroll.getPaddingRight();
        if (width <= 0) return;
        int gap = dp(8), minimumWidth = dp(88), minimumHeight = dp(44);
        for (TextView option : quickChoices) {
            minimumWidth = Math.max(minimumWidth, (int) Math.ceil(option.getPaint().measureText(option.getText().toString()))
                    + option.getCompoundPaddingLeft() + option.getCompoundPaddingRight());
            android.graphics.Paint.FontMetricsInt metrics = option.getPaint().getFontMetricsInt();
            minimumHeight = Math.max(minimumHeight, metrics.descent - metrics.ascent
                    + option.getCompoundPaddingTop() + option.getCompoundPaddingBottom());
        }
        int cellWidth = Math.max(minimumWidth, (width - gap * (quickChoices.size() - 1)) / quickChoices.size());
        int rowWidth = Math.max(width, cellWidth * quickChoices.size() + gap * (quickChoices.size() - 1));
        ViewGroup.LayoutParams previous = quickOptions.getLayoutParams();
        if (previous == null || previous.width != rowWidth || previous.height != ViewGroup.LayoutParams.WRAP_CONTENT)
            quickOptions.setLayoutParams(new FrameLayout.LayoutParams(rowWidth, ViewGroup.LayoutParams.WRAP_CONTENT));
        for (int i = 0; i < quickChoices.size(); i++) {
            TextView option = quickChoices.get(i);
            if (option.getMinHeight() != minimumHeight) option.setMinHeight(minimumHeight);
            LinearLayout.LayoutParams params = (LinearLayout.LayoutParams) option.getLayoutParams();
            int margin = i + 1 == quickChoices.size() ? 0 : gap;
            if (params.width != cellWidth || params.height != ViewGroup.LayoutParams.WRAP_CONTENT
                    || params.weight != 0f || params.rightMargin != margin) {
                params = new LinearLayout.LayoutParams(cellWidth, ViewGroup.LayoutParams.WRAP_CONTENT);
                params.setMargins(0, 0, margin, 0);
                option.setLayoutParams(params);
            }
        }
    }

    private void showQuickOptions(String group) {
        if (!quickSettingsVisible()) return;
        String[] labels;
        int selected;
        if ("quality".equals(group)) { labels = CAP_NAMES; selected = capIndex; }
        else if ("speed".equals(group)) { labels = new String[]{"1×", "1.25×", "1.5×", "2×"}; selected = speedIndex; }
        else if ("aspect".equals(group)) { labels = MODE_NAMES; selected = aspectMode; }
        else if ("autoplay".equals(group)) { labels = new String[]{"开启连播", "关闭连播"}; selected = autoplay ? 0 : 1; }
        else return;
        quickGroup = group;
        quickOptions.removeAllViews(); quickChoices.clear();
        for (int i = 0; i < labels.length; i++) {
            final int choice = i;
            TextView option = TvUi.tab(this, labels[i] + (i == selected ? " · 已选" : ""),
                    i == selected, () -> applyQuickChoice(group, choice));
            option.setTag("player-option:" + group + ":" + i);
            option.setTextSize(14); option.setMaxLines(1);
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(dp(88), ViewGroup.LayoutParams.WRAP_CONTENT);
            params.setMargins(0, 0, i + 1 == labels.length ? 0 : dp(8), 0);
            quickOptions.addView(option, params); quickChoices.add(option);
        }
        quickOptions.setVisibility(View.VISIBLE);
        quickOptionScroll.setVisibility(View.VISIBLE);
        updateQuickLabels();
        quickChoices.get(selected).requestFocus();
    }

    private void applyQuickChoice(String group, int choice) {
        if (!quickSettingsVisible() || !playbackUiActive()) return;
        closeQuickSettings();
        if ("quality".equals(group)) selectQuality(choice);
        else if ("speed".equals(group)) selectSpeed(choice);
        else if ("aspect".equals(group)) selectAspect(choice);
        else if ("autoplay".equals(group) && autoplay != (choice == 0)) toggleAutoplay();
    }

    private void closeQuickSettings() {
        if (quickSettings == null) return;
        boolean wasOpen = quickSettingsVisible();
        quickSettings.setVisibility(View.GONE);
        quickOptions.removeAllViews(); quickOptions.setVisibility(View.GONE); quickChoices.clear();
        quickOptionScroll.setVisibility(View.GONE);
        quickGroup = "";
        if (wasOpen && overlay != null) {
            boolean playing = false;
            try { playing = prepared && player != null && !userPaused && player.isPlaying(); }
            catch (IllegalStateException ignored) { }
            // Closing settings on normal playback clears the picture. Loading,
            // failed preparation or a deliberate pause must retain its feedback.
            overlay.animate().cancel(); overlay.setVisibility(View.VISIBLE); overlay.setAlpha(playing ? 0f : 1f);
        }
        ui.removeCallbacks(hideOverlay);
    }

    private boolean quickKey(int code, KeyEvent event) {
        if (!quickSettingsVisible()) return false;
        switch (code) {
            case KeyEvent.KEYCODE_BACK:
                if (event.getRepeatCount() != 0) return true;
                if (!quickGroup.isEmpty()) {
                    String group = quickGroup;
                    quickOptions.removeAllViews(); quickOptions.setVisibility(View.GONE); quickChoices.clear();
                    quickOptionScroll.setVisibility(View.GONE);
                    quickGroup = ""; updateQuickLabels();
                    View category = quickSettings.findViewWithTag("player-quick:" + group);
                    if (category != null) category.requestFocus();
                } else closeQuickSettings();
                return true;
            case KeyEvent.KEYCODE_MENU:
            case KeyEvent.KEYCODE_M:
                if (event.getRepeatCount() == 0) closeQuickSettings();
                return true;
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                List<TextView> row = quickChoices.contains(getCurrentFocus()) ? quickChoices : quickButtons;
                int position = row.indexOf(getCurrentFocus());
                if (position < 0) position = 0;
                position = Math.max(0, Math.min(row.size() - 1, position + (code == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : -1)));
                row.get(position).requestFocus();
                return true;
            case KeyEvent.KEYCODE_DPAD_UP:
                if (!quickGroup.isEmpty()) {
                    View category = quickSettings.findViewWithTag("player-quick:" + quickGroup);
                    if (category != null) category.requestFocus();
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (event.getRepeatCount() != 0) return true;
                if (quickChoices.contains(getCurrentFocus())) closeQuickSettings();
                else {
                    View focus = getCurrentFocus();
                    if (focus != null && focus.getTag() instanceof String) {
                        String group = ((String) focus.getTag()).substring("player-quick:".length());
                        if (group.equals(quickGroup) && !quickChoices.isEmpty()) {
                            for (TextView choice : quickChoices) if (choice.isSelected()) { choice.requestFocus(); break; }
                        } else selectQuickCategory(group);
                    }
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
            case KeyEvent.KEYCODE_BUTTON_A:
            case KeyEvent.KEYCODE_BUTTON_SELECT:
                if (event.getRepeatCount() == 0) {
                    View focus = getCurrentFocus();
                    if (focus != null && (quickButtons.contains(focus) || quickChoices.contains(focus))) focus.performClick();
                }
                return true;
            default: return false;
        }
    }

    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        if (event.getAction() == KeyEvent.ACTION_UP && event.getKeyCode() == quickRoutedKey) {
            quickRoutedKey = 0;
            return true;
        }
        if (quickSettingsVisible()) {
            int code = event.getKeyCode();
            if (event.getAction() == KeyEvent.ACTION_DOWN && quickKey(code, event)) { quickRoutedKey = code; return true; }
            if (event.getAction() == KeyEvent.ACTION_UP && (code == KeyEvent.KEYCODE_BACK
                    || code == KeyEvent.KEYCODE_MENU || code == KeyEvent.KEYCODE_M
                    || code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT
                    || code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN
                    || code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER
                    || code == KeyEvent.KEYCODE_NUMPAD_ENTER || code == KeyEvent.KEYCODE_BUTTON_A
                    || code == KeyEvent.KEYCODE_BUTTON_SELECT)) return true;
        }
        return super.dispatchKeyEvent(event);
    }

    private TextView overlayAction(String label, Runnable action) {
        TextView view = new TextView(this);
        view.setText(label);
        view.setTextColor(TvUi.TEXT);
        view.setTextSize(13);
        view.setIncludeFontPadding(false);
        view.setPadding(dp(12), dp(5), dp(12), dp(5));
        view.setFocusable(false);
        view.setFocusableInTouchMode(false);
        view.setBackground(TvFocus.round(this, 999, TvUi.SURFACE, TvUi.STROKE, 1));
        view.setOnClickListener(v -> action.run());
        return view;
    }

    // ------------------------------------------------------------ 播放控制

    private void play(int i) {
        if (!playbackUiActive() || i < 0 || i >= episodes.size()) {
            return;
        }
        playbackFailed = false;
        preparingPlayer = false;
        pendingAutoAdvance = false;
        flushProgress();
        cancelEpisodePreparation();
        cancelSeasonWork();
        nextError = ""; retrySeason = null;
        EpisodeLoad warm = nextEpisodeLoad;
        if (!matches(warm, i)) { cancelNextEpisode(); warm = null; }
        else nextEpisodeLoad = null;
        index = i;
        Ep ep = episodes.get(i);
        final int request = ++loadGeneration;
        // Keep the last decoded frame during download/decryption. Save the old
        // episode above, then prevent further progress writes under the new index.
        if (player != null && prepared) { try { player.pause(); } catch (IllegalStateException ignored) { } }
        prepared = false; pendingFile = null;
        ui.removeCallbacks(ticker); ui.removeCallbacks(hideOverlay);
        setStatus("第 " + ep.num + " 集 准备中…");
        titleView.setText(seriesTitle + "  第 " + ep.num + " 集");
        bar.setProgress(0); timeView.setText("");
        final EpisodeLoad job = warm != null ? warm : new EpisodeLoad(seriesId, playbackIdentity, ep, i, CAPS[capIndex]);
        job.request = request; activeEpisodeLoad = job; episodePreparation = job.cancellation;
        if (job.file != null && job.file.isFile() && job.file.length() > 0) acceptEpisode(job);
        else if (warm == null || job.finished || job.file != null) loadEpisode(job);
        refreshKeepScreenOn();
        checkSeasonTail();
    }

    private boolean matches(EpisodeLoad job, int selected) {
        return job != null && !job.cancellation.cancelled() && selected >= 0 && selected < episodes.size()
                && job.series.equals(seriesId) && job.identity.equals(playbackIdentity)
                && job.cap == CAPS[capIndex] && job.episodeIndex == selected && job.vid.equals(episodes.get(selected).vid);
    }

    private boolean ownsEpisode(EpisodeLoad job) {
        return playbackUiActive() && foreground && samePlaybackAccount()
                && !job.cancellation.cancelled() && job.series.equals(seriesId) && job.identity.equals(playbackIdentity)
                && job.cap == CAPS[capIndex] && (nextEpisodeLoad == job || activeEpisodeLoad == job);
    }

    private void acceptEpisode(EpisodeLoad job) {
        if (!ownsEpisode(job) || activeEpisodeLoad != job || job.request != loadGeneration || index != job.episodeIndex) return;
        activeEpisodeLoad = null; episodePreparation = null;
        actualDefinition = job.definition; updateQualityLabel();
        startPlayback(job.file, job.number);
    }

    protected TrackPicker.Track episodeTrack(String vid, int cap) throws Exception {
        JSONObject model = Api.findVideoModel(episodeVideoModel(vid), vid);
        if (model == null) throw new java.io.IOException("取流失败");
        try { return TrackPicker.pick(model, cap); }
        catch (TrackPicker.NoDecodableTrackException noTrack) {
            JSONObject compatible = compatibleEpisodeVideoModel(model, vid);
            JSONObject fallback = compatible == null ? null : Api.findVideoModel(compatible, vid);
            if (fallback == null) fallback = compatible;
            if (fallback == null) throw noTrack;
            return TrackPicker.pick(fallback, cap);
        }
    }

    protected JSONObject episodeVideoModel(String vid) throws Exception { return api.videoModel(vid); }
    protected JSONObject compatibleEpisodeVideoModel(JSONObject model, String vid) throws Exception {
        return api.compatibleVideoModel(model, vid);
    }
    protected JSONArray seasonEpisodes(String sid) throws Exception {
        return Api.parseEpisodes(api.episodes(sid), sid);
    }

    private void loadEpisode(EpisodeLoad job) {
        new Thread(() -> {
            try {
                job.cancellation.bindWorker();
                final TrackPicker.Track selected = episodeTrack(job.vid, job.cap);
                final String[] definition = {selected.definition};
                job.cancellation.check();
                synchronized (preparationLock) {
                    job.cancellation.check();
                    preparer.prepare(job.vid, selected, job.cancellation, new EpisodePreparer.Listener() {
                        @Override public void onProgress(String stage, int pct) {
                            ui.post(() -> {
                                if (ownsEpisode(job) && activeEpisodeLoad == job && job.request == loadGeneration)
                                    setStatus("第 " + job.number + " 集 " + stage + (pct > 0 && pct < 100 ? " " + pct + "%" : ""));
                            });
                        }
                        @Override public void onDone(File file) {
                            ui.post(() -> {
                                if (!ownsEpisode(job)) return;
                                job.file = file; job.definition = definition[0];
                                acceptEpisode(job);
                            });
                        }
                        @Override public void onError(String message) { episodeFailed(job, message); }
                    }, () -> { TrackPicker.Track fresh = episodeTrack(job.vid, job.cap); definition[0] = fresh.definition; return fresh; });
                }
            } catch (Throwable failure) {
                if (!job.cancellation.cancelled()) {
                    String message = failure.getMessage();
                    episodeFailed(job, message == null || message.isEmpty() ? "取流失败，请稍后重试" : message);
                }
            } finally {
                job.finished = true;
                job.cancellation.finished();
            }
        }, job.request == 0 ? "episode-prefetch" : "episode-load").start();
    }

    private void episodeFailed(EpisodeLoad job, String message) {
        ui.post(() -> {
            if (!ownsEpisode(job)) return;
            if (nextEpisodeLoad == job) nextEpisodeLoad = null;
            if (activeEpisodeLoad == job && job.request == loadGeneration) {
                activeEpisodeLoad = null; episodePreparation = null; fail(message);
            }
        });
    }

    private void preloadNextEpisode() {
        if (!foreground || !prepared || activeEpisodeLoad != null || !playbackUiActive() || !samePlaybackAccount()
                || index + 1 >= episodes.size()) return;
        if (matches(nextEpisodeLoad, index + 1)) return;
        cancelNextEpisode();
        EpisodeLoad job = new EpisodeLoad(seriesId, playbackIdentity, episodes.get(index + 1), index + 1, CAPS[capIndex]);
        nextEpisodeLoad = job; loadEpisode(job);
    }

    private void cancelNextEpisode() {
        if (nextEpisodeLoad != null) { nextEpisodeLoad.cancellation.cancel(); nextEpisodeLoad = null; }
    }

    /** Check lifetime and request generation together on the same thread that owns the views. */
    private void postLoad(int request, Runnable action) {
        ui.post(() -> {
            if (request == loadGeneration && playbackUiActive() && foreground && samePlaybackAccount()) action.run();
        });
    }

    private boolean playbackUiActive() {
        return status != null && !isFinishing() && !isDestroyed();
    }

    private boolean playerPlayingSafely() {
        if (player == null || !prepared) return false;
        try {
            return player.isPlaying();
        } catch (IllegalStateException error) {
            return false;
        }
    }

    private boolean playbackLoading() {
        return activeEpisodeLoad != null || pendingFile != null || preparingPlayer || pendingAutoAdvance
                || switchingSeason || autoplay && nextPreparing
                || seasonPlayback.ended() && overviewBusy;
    }

    /**
     * Keep the screen awake only while this foreground player is playing or
     * loading the next item. The window flag is cleared for pause, failure,
     * background, natural stop and destruction so system screen-saver timing
     * returns to normal.
     */
    private void refreshKeepScreenOn() {
        android.view.Window window = getWindow();
        if (window == null) return;
        boolean playing = playerPlayingSafely();
        boolean keep = PlayerScreenAwakePolicy.shouldKeepAwake(
                foreground, playbackUiActive(), playbackWanted, userPaused, playbackFailed,
                playing, playbackLoading());
        try {
            if (keep) {
                window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            } else {
                window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            }
        } catch (RuntimeException error) {
            Log.w(TAG, "设置播放常亮状态失败", error);
        }
        if (playbackSession != null && keep) {
            String title = seriesTitle == null ? "" : seriesTitle;
            if (!episodes.isEmpty() && index >= 0 && index < episodes.size())
                title += " 第 " + episodes.get(index).num + " 集";
            if (playing && !userPaused && !playbackFailed) {
                int position = 0, duration = 0;
                try {
                    if (player != null) {
                        position = Math.max(0, player.getCurrentPosition());
                        duration = Math.max(0, player.getDuration());
                    }
                } catch (IllegalStateException ignored) { }
                lastSessionUpdateMs = android.os.SystemClock.elapsedRealtime();
                playbackSession.update(android.media.session.PlaybackState.STATE_PLAYING,
                        title, position, duration);
            } else {
                lastSessionUpdateMs = android.os.SystemClock.elapsedRealtime();
                playbackSession.update(android.media.session.PlaybackState.STATE_BUFFERING,
                        title, currentPlaybackPosition(), 0);
            }
        } else if (playbackSession != null) {
            playbackSession.deactivate();
        }
    }

    private boolean currentPlayer(MediaPlayer candidate, int request) {
        return candidate == player && request == loadGeneration && playbackUiActive()
                && foreground && samePlaybackAccount();
    }

    private void startPlayback(File f, int epNum) {
        if (!playbackUiActive() || !foreground || !samePlaybackAccount()) return;
        if (!surfaceReady) {
            pendingFile = f;
            refreshKeepScreenOn();
            return;
        }
        releasePlayer();
        playbackFailed = false;
        preparingPlayer = true;
        refreshKeepScreenOn();
        final int request = loadGeneration;
        playbackPositionProbe = 0; playbackDurationProbe = 0;
        playbackEnd.reset(); completedPosition = -1;
        try {
            player = new MediaPlayer();
            player.setAudioAttributes(new android.media.AudioAttributes.Builder()
                    .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                    .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MOVIE)
                    .build());
            player.setDisplay(surface.getHolder());
            player.setDataSource(f.getAbsolutePath());
            player.setOnVideoSizeChangedListener((mp, w, h) -> {
                if (!currentPlayer(mp, request)) return;
                // 按视频真实宽高比调整 Surface，不做拉伸。
                //
                // 红果的短剧原始素材是竖屏 9:16，但上游把它装进 16:9 容器
                // 再返回（实测 1920x1080 的片子里画面是竖的，两侧黑边）。
                // 这里用 MediaPlayer 报的真实宽高来定 Surface 尺寸，
                // 竖屏素材就能铺满屏幕高度而不是被压成中间一条。
                applyAspect(w, h);
            });
            player.setOnPreparedListener(mp -> {
                if (!currentPlayer(mp, request)) return;
                prepared = true;
                preparingPlayer = false;
                // 续播：同一集重进时回到上次位置
                long dur = mp.getDuration();
                long at = resumeTarget(epNum, dur);
                if (at > 0) {
                    mp.seekTo((int) at);
                }
                setStatus("播放中" + (at > 0 ? "（续播）" : ""));
                userPaused = !playbackWanted;
                seeking = false;
                armAfterSeekAdvance = false;
                if (!userPaused) {
                    seasonPlayback.armCompletion();
                    if(foreground)mp.start();
                } else setStatus("已暂停");
                if (SPEEDS[speedIndex] != 1.0f) {
                    applySpeed();
                }
                startTicker();
                scheduleHideOverlay();
                refreshKeepScreenOn();
                preloadNextEpisode();
                checkSeasonTail();
            });
            player.setOnCompletionListener(mp -> {
                if (!currentPlayer(mp, request) || !seasonPlayback.completionArmed()
                        || userPaused || seeking || completedPosition >= 0 || !completedNearEnd(mp)) return;
                handleNaturalCompletion(mp, request);
            });
            player.setOnSeekCompleteListener(mp -> {
                if (!currentPlayer(mp, request) || !seeking) return;
                ui.removeCallbacks(seekWatchdog);
                seeking = false;
                seekSettledPosition = mp.getCurrentPosition();
                armAfterSeekAdvance = !userPaused;
                if (armAfterSeekAdvance) ui.postDelayed(armSeekCompletion, 100);
                checkSeasonTail();
            });
            player.setOnErrorListener((mp, what, extra) -> {
                if (!currentPlayer(mp, request)) return true;
                Log.e(TAG, "MediaPlayer 错误 what=" + what + " extra=" + extra);
                fail("播放失败（" + what + "/" + extra + "）");
                return true;
            });
            player.prepareAsync();
        } catch (Throwable e) {
            Log.e(TAG, "起播异常", e);
            preparingPlayer = false;
            fail("无法播放：" + e.getMessage());
        }
    }

    private boolean completedNearEnd(MediaPlayer decoder) {
        try {
            int duration = decoder.getDuration();
            return playbackEnd.nearEnd(decoder.getCurrentPosition(), duration,
                    android.os.SystemClock.elapsedRealtime(), decoder.isPlaying());
        } catch (IllegalStateException error) { return false; }
    }

    /**
     * Handles natural episode completion outside the native MediaPlayer callback
     * stack so releasing the old decoder and attaching the next one to the same
     * SurfaceHolder never re-enters NuPlayer's completion dispatch.
     */
    private void handleNaturalCompletion(MediaPlayer mp, int request) {
        int dur = 0;
        try {
            dur = mp.getDuration();
        } catch (IllegalStateException ignored) { }
        if (dur <= 0 && playbackDurationProbe > 0) dur = playbackDurationProbe;
        completedPosition = Math.max(0, dur);
        flushProgress();
        ui.removeCallbacks(ticker);
        if (!foreground || switchingSeason) {
            refreshKeepScreenOn();
            return;
        }
        if (!autoplay) {
            setStatus("本集播放完毕");
            showOverlay();
            refreshKeepScreenOn();
            return;
        }
        pendingAutoAdvance = true;
        refreshKeepScreenOn();
        ui.post(() -> {
            if (request != loadGeneration || !playbackUiActive() || !foreground
                    || !samePlaybackAccount() || userPaused || switchingSeason) {
                pendingAutoAdvance = false;
                refreshKeepScreenOn();
                return;
            }
            advanceAfterCompletion();
        });
    }

    private void advanceAfterCompletion() {
        pendingAutoAdvance = false;
        if (!autoplay) {
            setStatus("本集播放完毕");
            showOverlay();
            refreshKeepScreenOn();
            return;
        }
        if (index + 1 < episodes.size()) {
            play(index + 1);
        } else {
            seasonPlayback.completed();
            continueAtSeasonEnd();
        }
    }

    /**
     * 画面比例模式。
     *
     * 为什么需要手动切换：
     *   红果上游把竖屏素材（9:16）装进 16:9 容器再返回，MediaPlayer 上报的
     *   宽高是 1920x1080，但画面内容只占中间一条竖条。这种「容器比例 ≠
     *   内容比例」的情况，靠 API 拿不到真实内容比例，只能让用户选。
     *
     * 三种模式覆盖所有场景：
     *   适应（FIT）  —— 保持比例完整显示，可能有黑边。默认。
     *   填充（FILL） —— 铺满屏幕，超出部分裁掉。竖屏素材选这个才铺满。
     *   拉伸（STRETCH）—— 变形铺满。画面有人脸时不建议，但有些用户偏好。
     */
    private static final int MODE_FIT = 0;
    private static final int MODE_FILL = 1;
    private static final int MODE_STRETCH = 2;
    private static final String[] MODE_NAMES = {"适应", "填充", "拉伸"};

    private int aspectMode = MODE_FIT;
    private int lastVideoW;
    private int lastVideoH;

    /**
     * 按视频宽高比 + 当前模式设置 Surface 尺寸。
     *
     * 用 CENTER 定位而不是拉伸：拉伸会让人脸变形，竖屏短剧里特别明显。
     */
    private void applyAspect(int videoW, int videoH) {
        if (videoW <= 0 || videoH <= 0) {
            return;
        }
        lastVideoW = videoW;
        lastVideoH = videoH;
        int screenW = getResources().getDisplayMetrics().widthPixels;
        int screenH = getResources().getDisplayMetrics().heightPixels;
        float videoRatio = (float) videoW / videoH;
        float screenRatio = (float) screenW / screenH;

        int w;
        int h;
        switch (aspectMode) {
            case MODE_FILL:
                // 铺满：取能覆盖屏幕的最大尺寸，超出部分由父容器裁掉
                if (videoRatio > screenRatio) {
                    h = screenH;
                    w = (int) (screenH * videoRatio);
                } else {
                    w = screenW;
                    h = (int) (screenW / videoRatio);
                }
                break;
            case MODE_STRETCH:
                w = screenW;
                h = screenH;
                break;
            case MODE_FIT:
            default:
                // 适应：完整显示，不裁不拉
                if (videoRatio > screenRatio) {
                    w = screenW;
                    h = (int) (screenW / videoRatio);
                } else {
                    h = screenH;
                    w = (int) (screenH * videoRatio);
                }
                break;
        }
        Log.i(TAG, "画面 " + videoW + "x" + videoH + " 模式=" + MODE_NAMES[aspectMode]
                + " -> surface " + w + "x" + h);

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(w, h);
        lp.gravity = Gravity.CENTER;
        surface.setLayoutParams(lp);
    }

    /** 切换画面比例模式。选择会记住，下次播放自动沿用。 */
    private void cycleAspect() {
        selectAspect((aspectMode + 1) % MODE_NAMES.length);
    }

    private void selectAspect(int selected) {
        if (selected < 0 || selected >= MODE_NAMES.length || selected == aspectMode) return;
        aspectMode = selected;
        progress.saveAspectMode(aspectMode);
        if (lastVideoW > 0) {
            applyAspect(lastVideoW, lastVideoH);
        }
        setStatus("画面：" + MODE_NAMES[aspectMode]);
        updateQuickLabels();
    }

    /** 计算续播起点。duration 未知时按 0 处理。 */
    private long resumeTarget(int epNum, long durationMs) {
        if(requestedStartPosition>=0){long at=requestedStartPosition;requestedStartPosition=-1;return durationMs>0?Math.min(at,Math.max(0,durationMs-300)):at;}
        return progress.resumeAt(seriesId, epNum, durationMs);
    }

    /** 进度条刷新。 */
    private void startTicker() {
        ui.removeCallbacks(ticker);
        ui.post(ticker);
    }

    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            if (player != null && prepared) {
                try {
                    boolean playing = player.isPlaying();
                    int pos = completedPosition >= 0 ? completedPosition : player.getCurrentPosition();
                    int dur = player.getDuration();
                    long now = android.os.SystemClock.elapsedRealtime();
                    playbackEnd.sample(pos, dur, now, SPEEDS[speedIndex], playing);
                    playbackPositionProbe = pos;
                    playbackDurationProbe = dur;
                    if (armAfterSeekAdvance && !userPaused && playing
                            && (pos > seekSettledPosition + 100
                            || (dur > 0 && pos >= Math.max(0, dur - 1500)))) {
                        armAfterSeekAdvance = false;
                        seasonPlayback.armCompletion();
                    }
                    if (completedPosition < 0 && !userPaused && !seeking && playbackWanted
                            && seasonPlayback.completionArmed()
                            && playbackEnd.stalledAtEnd(pos, dur, now, playing)) {
                        Log.i(TAG, "检测到集尾停播，触发兜底连播 pos=" + pos + " dur=" + dur);
                        handleNaturalCompletion(player, loadGeneration);
                        return;
                    }
                    if (dur > 0) {
                        bar.setProgress((int) (pos * 1000L / dur));
                        timeView.setText(String.format(Locale.US, "%s / %s  %s×",
                                fmt(pos), fmt(dur), trimSpeed()));
                    }
                    if (now - lastSessionUpdateMs >= 1000) refreshKeepScreenOn();
                } catch (Throwable ignored) {
                }
                ui.postDelayed(this, 500);
            }
        }
    };

    private final Runnable armSeekCompletion = new Runnable() {
        @Override public void run() {
            if (!armAfterSeekAdvance || !foreground || userPaused || seeking || !prepared
                    || player == null || !samePlaybackAccount()) return;
            try {
                if (!player.isPlaying()) return;
                int pos = player.getCurrentPosition();
                int dur = player.getDuration();
                if (pos > seekSettledPosition + 100 || (dur > 0 && pos >= Math.max(0, dur - 1500))) {
                    armAfterSeekAdvance = false;
                    seasonPlayback.armCompletion();
                } else ui.postDelayed(this, 100);
            } catch (IllegalStateException ignored) { }
        }
    };

    private final Runnable seekWatchdog = new Runnable() {
        @Override public void run() {
            if (!seeking || !foreground || !prepared || player == null || !samePlaybackAccount()) return;
            seeking = false;
            if (!userPaused && playerPlayingSafely()) {
                seasonPlayback.armCompletion();
            }
            checkSeasonTail();
        }
    };

    private static String fmt(int ms) {
        int s = Math.max(0, ms) / 1000;
        return String.format(Locale.US, "%d:%02d", s / 60, s % 60);
    }

    private String trimSpeed() {
        float f = SPEEDS[speedIndex];
        return f == Math.round(f) ? String.valueOf((int) f)
                : String.valueOf(f).replaceAll("0+$", "").replaceAll("\\.$", "");
    }

    /** 应用当前倍速。低于 Android 6 的 setPlaybackParams 不可用，忽略即可。 */
    private void applySpeed() {
        if (player == null || !prepared) {
            return;
        }
        try {
            boolean wasPlaying=player.isPlaying();
            android.media.PlaybackParams p = player.getPlaybackParams();
            p.setSpeed(SPEEDS[speedIndex]);
            player.setPlaybackParams(p);
            if(!wasPlaying)player.pause();
        } catch (Throwable e) {
            Log.w(TAG, "倍速设置失败", e);
        }
    }

    private void saveProgress() {
        if(player==null||!prepared||library==null||!samePlaybackAccount())return;
        try {
            cn.hongguo.tv.cache.WatchRecord r=new cn.hongguo.tv.cache.WatchRecord();
            r.seriesId=seriesId;r.title=seriesTitle==null?"":seriesTitle;r.cover=seriesCover;
            r.episode=episodes.get(index).num;r.vid=episodes.get(index).vid;r.total=episodes.size();
            r.position=completedPosition>=0?completedPosition:Math.max(0,player.getCurrentPosition());r.duration=Math.max(0,player.getDuration());r.watchedAt=System.currentTimeMillis();
            library.save(r,forceFlush);
        }catch(RuntimeException e){Log.w(TAG,"本机观看位置保存失败",e);}
    }

    private void flushProgress(){forceFlush=true;try{saveProgress();}finally{forceFlush=false;}}

    private boolean samePlaybackAccount() {
        return library != null && playbackOwner != null && playbackOwner.equals(library.owner())
                && playbackIdentity.equals(cn.hongguo.tv.account.Account.load(this).sessionIdentity());
    }

    private boolean currentSeasonWork(SeasonPlaybackCoordinator.Ticket ticket) {
        return playbackUiActive() && samePlaybackAccount()
                && seasonPlayback.accepts(ticket, seriesId, playbackIdentity, foreground);
    }

    /** Do not retain an automatic jump across pause, seek, episode choice or another season choice. */
    private void cancelSeasonWork() {
        seasonPlayback.cancel();
        playbackEnd.reset();
        pendingAutoAdvance = false;
        if (seasonPreparation != null) { seasonPreparation.cancel(); seasonPreparation = null; }
        seeking = false;
        armAfterSeekAdvance = false;
        ui.removeCallbacks(armSeekCompletion);
        ui.removeCallbacks(seekWatchdog);
        overviewBusy = false;
        showSeasonsWhenReady = false;
        nextPreparing = false;
        switchingSeason = false;
        updateSeasonLabel();
    }

    private void cancelEpisodePreparation() {
        activeEpisodeLoad = null;
        if (episodePreparation != null) { episodePreparation.cancel(); episodePreparation = null; }
    }

    private void updateSeasonLabel() {
        List<SeasonRepository.Season> visible = SeasonPresentation.visibleSeasons(seasonOverview, seriesId);
        boolean hide = SeasonPresentation.hideSeasonSection(seasonOverview, visible)
                && (seasonOverview == null || !"ambiguous".equals(seasonOverview.status));
        if (seasonsView != null) {
            seasonsView.setVisibility(hide ? View.GONE : View.VISIBLE);
            seasonsView.setText(overviewBusy ? "全部季 · 查询中"
                    : !overviewError.isEmpty() ? "全部季 · 重试"
                    : seasonOverview != null && !seasonOverview.complete ? "已找到 " + visible.size() + " 季 · 刷新" : "全部季");
        }
        if (seasonsQuickButton != null) {
            int visibility = hide ? View.GONE : View.VISIBLE;
            if (seasonsQuickButton.getVisibility() != visibility) {
                seasonsQuickButton.setVisibility(visibility);
                layoutQuickCategories();
            }
        }
    }

    private void checkSeasonTail() {
        if (foreground && !episodes.isEmpty() && index >= Math.max(0, episodes.size() - 3))
            loadSeasonOverview(false, false);
    }

    private void loadSeasonOverview(boolean refresh, boolean showPicker) {
        if (!foreground || !playbackUiActive() || !samePlaybackAccount()) return;
        if (!refresh && seasonOverview != null && seriesId.equals(seasonOverview.seriesId)) {
            if (showPicker) displaySeasonPicker();
            prepareNextSeason();
            return;
        }
        if (overviewBusy) { showSeasonsWhenReady |= showPicker; return; }
        overviewBusy = true;
        showSeasonsWhenReady = showPicker;
        overviewError = "";
        updateSeasonLabel();
        final SeasonPlaybackCoordinator.Ticket ticket = seasonPlayback.ticket();
        new Thread(() -> {
            try {
                SeasonRepository.Overview result = seasons.overview(ticket.seriesId, refresh);
                ui.post(() -> {
                    if (!currentSeasonWork(ticket)) return;
                    overviewBusy = false;
                    seasonOverview = result;
                    updateSeasonLabel();
                    if (showSeasonsWhenReady) { showSeasonsWhenReady = false; displaySeasonPicker(); }
                    prepareNextSeason();
                    if (seasonPlayback.ended()) continueAtSeasonEnd();
                    refreshKeepScreenOn();
                });
            } catch (Exception error) {
                ui.post(() -> {
                    if (!currentSeasonWork(ticket)) return;
                    overviewBusy = false;
                    overviewError = "暂时读取不到全部季，请重试";
                    updateSeasonLabel();
                    if (showSeasonsWhenReady || seasonPlayback.ended()) {
                        showSeasonsWhenReady = false;
                        setStatus(overviewError);
                        showOverlay();
                    }
                    refreshKeepScreenOn();
                });
            }
        }, "season-overview").start();
    }

    private void showSeasonPicker() {
        if (!foreground || !playbackUiActive()) return;
        showOverlay();
        if (seasonPicker != null && seasonPicker.isShowing()) return;
        // Opening a partial result explicitly refreshes both repository and Activity-local snapshots.
        loadSeasonOverview(!overviewError.isEmpty() || seasonOverview != null && !seasonOverview.complete, true);
    }

    private void displaySeasonPicker() {
        List<SeasonRepository.Season> items = SeasonPresentation.visibleSeasons(seasonOverview, seriesId);
        boolean ambiguous = seasonOverview != null && "ambiguous".equals(seasonOverview.status);
        if (seasonOverview == null || items.isEmpty()
                || SeasonPresentation.hideSeasonSection(seasonOverview, items) && !ambiguous
                || seasonPicker != null && seasonPicker.isShowing()) return;
        List<PickerCell> cells = new ArrayList<>();
        for (int i = 0; i < items.size(); i++) {
            SeasonRepository.Season season = items.get(i);
            boolean current = seriesId.equals(season.series.seriesId);
            final int choice = i;
            String label = SeasonPresentation.playerCellText(season, current);
            cells.add(new PickerCell(label, "player-season:" + season.series.seriesId,
                    SeasonPresentation.playerDescription(season, current),
                    current, () -> {
                if (seasonPicker != null) seasonPicker.dismiss();
                selectSeason(items.get(choice));
            }));
        }
        PickerGrid picker = buildPickerGrid(cells, 3, 190,
                72, 14, 4, true, "player-season-panel", "player-season-scroll",
                "player-season-grid");
        android.app.AlertDialog.Builder builder = new android.app.AlertDialog.Builder(this)
                .setTitle(seasonOverview.complete ? "全部季" : "已找到 " + items.size() + " 季 · 可刷新")
                .setView(picker.panel)
                .setNegativeButton("返回播放", null)
                .setNeutralButton("刷新", (dialog, which) -> loadSeasonOverview(true, true));
        if (!nextError.isEmpty() && retrySeason != null)
            builder.setPositiveButton("重试切季", (dialog, which) -> selectSeason(retrySeason));
        seasonPicker = builder.show();
        focusPickerWindow(seasonPicker, picker);
    }

    private void prepareNextSeason() {
        if (!foreground || !prepared || switchingSeason || episodes.isEmpty() || index != episodes.size() - 1
                || seasonOverview == null || SeasonPresentation.playableNext(seasonOverview) == null || nextPreparing
                || !nextError.isEmpty()) return;
        SeasonRepository.Season next = SeasonPresentation.playableNext(seasonOverview);
        if (nextTarget != null && nextTarget.cap == CAPS[capIndex]
                && next.series.seriesId.equals(nextTarget.season.series.seriesId)) return;
        nextPreparing = true;
        refreshKeepScreenOn();
        final SeasonPlaybackCoordinator.Ticket ticket = seasonPlayback.ticket();
        prepareSeasonTarget(next, ticket, false);
    }

    private void selectSeason(SeasonRepository.Season season) {
        if (!foreground || !samePlaybackAccount()) return;
        if (season == null || season.series == null
                || !seriesId.equals(season.series.seriesId) && !SeasonPresentation.isPlayable(season)) return;
        cancelNextEpisode();
        if (seriesId.equals(season.series.seriesId)) {
            requestedStartPosition = 0;
            play(indexOfEpisode(season.firstEpisode));
            return;
        }
        if (!prepared) {
            cancelEpisodePreparation();
            ++loadGeneration;
            releasePlayer();
        }
        cancelSeasonWork();
        switchingSeason = true;
        refreshKeepScreenOn();
        nextError = "";
        retrySeason = null;
        setStatus("正在准备第 " + season.number + " 季…");
        showOverlay();
        SeasonPlaybackCoordinator.Ticket ticket = seasonPlayback.ticket();
        if (nextTarget != null && nextTarget.cap == CAPS[capIndex]
                && season.series.seriesId.equals(nextTarget.season.series.seriesId)) {
            switchToSeason(nextTarget, ticket);
        } else prepareSeasonTarget(season, ticket, true);
    }

    /** Resolve and decrypt the first episode using the same cache path as normal episode playback. */
    private void prepareSeasonTarget(SeasonRepository.Season season,
                                     SeasonPlaybackCoordinator.Ticket ticket, boolean manual) {
        final int cap = CAPS[capIndex];
        final PreparationCancellation cancellation = new PreparationCancellation();
        seasonPreparation = cancellation;
        new Thread(() -> {
            try {
                JSONArray json = seasonEpisodes(season.series.seriesId);
                List<Ep> targetEpisodes = readEpisodes(json.toString());
                if (targetEpisodes.isEmpty()) throw new java.io.IOException("下一季暂无可播放集数");
                if (!seasonPlayback.isCurrent(ticket)) return;
                int first = 0;
                for (int i = 0; i < targetEpisodes.size(); i++)
                    if (targetEpisodes.get(i).num == season.firstEpisode) { first = i; break; }
                Ep episode = targetEpisodes.get(first);
                TrackPicker.Track track = episodeTrack(episode.vid, cap);
                SeasonTarget target = new SeasonTarget();
                target.season = season; target.episodes = targetEpisodes; target.definition = track.definition;
                target.cap = cap; target.firstIndex = first;
                synchronized (preparationLock) {
                    if (!seasonPlayback.isCurrent(ticket) || cancellation.cancelled()) return;
                    // The UI validates again before adopting this cache file. No player is created here.
                    preparer.prepare(episode.vid, track, cancellation, new EpisodePreparer.Listener() {
                        @Override public void onProgress(String stage, int percent) {
                            if (manual) ui.post(() -> {
                                if (currentSeasonWork(ticket)) setStatus("第 " + season.number + " 季 · " + stage);
                            });
                        }
                        @Override public void onDone(File file) {
                            target.file = file;
                            ui.post(() -> {
                                if (!currentSeasonWork(ticket)) return;
                                nextPreparing = false;
                                nextError = "";
                                if (manual) switchToSeason(target, ticket);
                                else {
                                    nextTarget = target;
                                    if (seasonPlayback.ended()) continueAtSeasonEnd();
                                }
                                refreshKeepScreenOn();
                            });
                        }
                        @Override public void onError(String message) { seasonTargetFailed(ticket, manual, season); }
                    }, () -> {
                        TrackPicker.Track fresh = episodeTrack(episode.vid, cap);
                        target.definition = fresh.definition;
                        return fresh;
                    });
                }
            } catch (Exception error) { seasonTargetFailed(ticket, manual, season); }
        }, manual ? "season-switch" : "season-prefetch").start();
    }

    private void seasonTargetFailed(SeasonPlaybackCoordinator.Ticket ticket, boolean manual,
                                    SeasonRepository.Season season) {
        ui.post(() -> {
            if (!currentSeasonWork(ticket)) return;
            nextPreparing = false;
            switchingSeason = false;
            nextError = "下一季暂时加载失败，可在全部季中重试";
            retrySeason = season;
            if (manual || seasonPlayback.ended()) {
                setStatus(nextError);
                showOverlay();
            }
            refreshKeepScreenOn();
        });
    }

    private void continueAtSeasonEnd() {
        if (!seasonPlayback.canContinue(seasonPlayback.ticket(), seriesId, playbackIdentity,
                foreground && playbackUiActive() && samePlaybackAccount(), autoplay) || switchingSeason) {
            refreshKeepScreenOn();
            return;
        }
        if (seasonOverview == null || !seriesId.equals(seasonOverview.seriesId)) {
            setStatus(overviewError.isEmpty() ? "本季播放完毕 · 正在查找下一季…" : overviewError);
            if (overviewError.isEmpty()) loadSeasonOverview(false, false);
        } else if (SeasonPresentation.playableNext(seasonOverview) == null) {
            if (seasonOverview.complete) seasonPlayback.consumed();
            setStatus(seasonOverview.complete ? "本季播放完毕 · 暂未发现下一季"
                    : "本季播放完毕 · 下一季尚未确认，可刷新季信息");
            showOverlay();
        } else if (!nextError.isEmpty()) {
            setStatus(nextError);
            showOverlay();
        } else if (nextTarget != null && nextTarget.cap == CAPS[capIndex]
                && seasonOverview.next.series.seriesId.equals(nextTarget.season.series.seriesId)) {
            switchToSeason(nextTarget, seasonPlayback.ticket());
        } else {
            setStatus("本季播放完毕 · 正在准备下一季…");
            prepareNextSeason();
        }
        refreshKeepScreenOn();
    }

    private void switchToSeason(SeasonTarget target, SeasonPlaybackCoordinator.Ticket ticket) {
        if (!currentSeasonWork(ticket) || target.file == null || !target.file.isFile()) return;
        // Save using the old season fields before replacing any progress or favorite ownership.
        flushProgress();
        cancelNextEpisode();
        ++loadGeneration;
        ++favoriteGeneration;
        if (episodePicker != null) { episodePicker.dismiss(); episodePicker = null; }
        if (seasonPicker != null) { seasonPicker.dismiss(); seasonPicker = null; }
        closeQuickSettings();
        pendingAutoAdvance = false;
        releasePlayer();
        seriesId = target.season.series.seriesId;
        seriesTitle = target.season.series.title;
        seriesCover = target.season.series.cover == null ? "" : target.season.series.cover;
        episodes.clear(); episodes.addAll(target.episodes);
        index = target.firstIndex;
        requestedStartPosition = 0;
        updatePlaybackIntent(0);
        actualDefinition = target.definition;
        seasonPlayback.enter(seriesId, playbackIdentity);
        seasonOverview = null; overviewError = ""; nextError = ""; nextTarget = null;
        retrySeason = null;
        overviewBusy = false; nextPreparing = false; switchingSeason = false;
        favorited = false; favoriteKnown = false; favoriteBusy = false;
        titleView.setText(seriesTitle + "  第 " + episodes.get(index).num + " 集");
        timeView.setText(""); bar.setProgress(0);
        updateQualityLabel(); updateFavoriteLabel(); updateSeasonLabel();
        setStatus("第 " + target.season.number + " 季准备就绪");
        startPlayback(target.file, episodes.get(index).num);
        refreshKeepScreenOn();
        loadFavoriteState();
        checkSeasonTail();
    }

    // ------------------------------------------------------------ Control visibility

    private static final long OVERLAY_HIDE_MS = 3000;

    private final Runnable hideOverlay = () -> {
        if (overlay == null || quickSettingsVisible() || player == null || !prepared || !foreground || userPaused) return;
        try {
            if (player.isPlaying()) overlay.animate().alpha(0f).setDuration(250).start();
        } catch (IllegalStateException ignored) { }
    };

    /** 播放开始后隐藏叠加层；播放控制操作会重新显示。 */
    private void scheduleHideOverlay() {
        ui.removeCallbacks(hideOverlay);
        if (quickSettingsVisible()) return;
        // 暂停时不自动隐藏：用户暂停通常就是想看进度/切清晰度，
        // 3 秒后把界面藏起来反而碍事。
        if (player != null && prepared) {
            try {
                if (!player.isPlaying()) {
                    return;
                }
            } catch (Throwable ignored) {
            }
        }
        ui.postDelayed(hideOverlay, OVERLAY_HIDE_MS);
    }

    /** 显示叠加层并重置隐藏计时。 */
    private void showOverlay() {
        if (quickSettingsVisible()) { updateQuickLabels(); return; }
        if (overlay != null) {
            overlay.animate().alpha(1f).setDuration(150).start();
        }
        scheduleHideOverlay();
    }

    private void fail(String msg) {
        playbackFailed = true;
        preparingPlayer = false;
        setStatus("✗ " + msg);
        if (quickSettingsVisible()) quickHint.setText("播放准备失败 · 返回查看状态");
        else showOverlay();
        refreshKeepScreenOn();
    }

    private void setStatus(String s) {
        playbackStatusProbe = s == null ? "" : s;
        if (!playbackUiActive()) return;
        status.setText(s);
        Log.i(TAG, s);
    }

    private void releasePlayer() {
        prepared = false;
        preparingPlayer = false;
        pendingAutoAdvance = false;
        pendingFile = null;
        ui.removeCallbacks(ticker);
        ui.removeCallbacks(seekWatchdog);
        MediaPlayer previous = player;
        player = null;
        if (previous != null) {
            previous.setOnPreparedListener(null);
            previous.setOnCompletionListener(null);
            previous.setOnErrorListener(null);
            previous.setOnVideoSizeChangedListener(null);
            previous.setOnSeekCompleteListener(null);
            try { previous.reset(); } catch (Throwable ignored) { }
            try { previous.release(); } catch (Throwable ignored) { }
        }
    }

    // ------------------------------------------------------------ 清晰度 / 倍速

    /** 切下一档清晰度并从当前位置续播。 */
    private void cycleQuality() {
        selectQuality((capIndex + 1) % CAPS.length);
    }

    /** Direct target choice: choosing the current cap never reloads the source. */
    private void selectQuality(int selected) {
        if (selected < 0 || selected >= CAPS.length || selected == capIndex) return;
        long at = currentPlaybackPosition();
        capIndex = selected;
        cn.hongguo.tv.cache.PlayerPreferences.setQuality(this, capIndex);
        actualDefinition = "";
        setStatus("切换到 " + CAP_NAMES[capIndex] + "…");
        updateQualityLabel();
        // 换档后缓存键变了，会重新下载解密；位置靠进度记忆带过去
        requestedStartPosition=at;
        play(index);
        showOverlay();
    }

    /** 刷新清晰度标签。actualDefinition 是实际选中的档位（可能因设备能力降级）。 */
    private void updateQualityLabel() {
        if (qualityView == null) {
            return;
        }
        String text = actualDefinition != null && !actualDefinition.isEmpty()
                ? actualDefinition : CAP_NAMES[capIndex];
        qualityView.setText("清晰度 " + text);
        updateQuickLabels();
    }

    /** 切下一档倍速。 */
    private void cycleSpeed() {
        selectSpeed((speedIndex + 1) % SPEEDS.length);
    }

    private void selectSpeed(int selected) {
        if (selected < 0 || selected >= SPEEDS.length || selected == speedIndex) return;
        speedIndex = selected;
        cn.hongguo.tv.cache.PlayerPreferences.setSpeed(this, speedIndex);
        applySpeed();
        setStatus("倍速 " + trimSpeed() + "×");
        updateQuickLabels();
        showOverlay();
    }

    // ------------------------------------------------------------ 收藏

    /**
     * 切换收藏状态。
     *
     * 未登录时直接提示去账号页登录 —— 收藏是云端行为，没有账号就没有
     * 可写的地方，静默失败会让用户以为收藏成功了。
     */
    private void toggleFavorite() {
        showOverlay();
        cn.hongguo.tv.account.Account a = cn.hongguo.tv.account.Account.load(this);
        if (!a.loggedIn()) {
            setStatus("登录后才能收藏");
            return;
        }
        if(favoriteBusy)return;
        if(!favoriteKnown){loadFavoriteState();setStatus("正在确认追剧状态…");return;}
        favoriteBusy=true;
        updateFavoriteLabel();
        final boolean target = !favorited;
        setStatus(target ? "正在加入收藏…" : "正在取消收藏…");
        Api.Series item=new Api.Series();item.seriesId=seriesId;item.title=seriesTitle;item.cover=seriesCover;item.episodeCount=episodes.size();
        final int request = ++favoriteGeneration;
        final String sid = seriesId;
        library.favorite(item,target,result->postFavorite(request,sid,()->{favoriteBusy=false;favoriteKnown=result.known;if(result.known)favorited=result.enabled;updateFavoriteLabel();setStatus(result.ok()?(result.enabled?"已加入追剧":"已取消追剧"):result.error);}));
    }

    /** 读一次云端书架，确定当前剧是否已收藏。失败保持「收藏」文案（不谎报已收藏）。 */
    private void loadFavoriteState() {
        cn.hongguo.tv.account.Account a = cn.hongguo.tv.account.Account.load(this);
        if (!a.loggedIn()) {
            favoriteKnown = true;
            favorited = false;
            updateFavoriteLabel();
            return;
        }
        if(favoriteBusy)return;
        favoriteBusy=true;updateFavoriteLabel();
        Api.Series item=new Api.Series();item.seriesId=seriesId;
        final int request = ++favoriteGeneration;
        final String sid = seriesId;
        library.loadFavorite(item,result->postFavorite(request,sid,()->{favoriteBusy=false;favoriteKnown=result.known;if(result.known)favorited=result.enabled;updateFavoriteLabel();}));
    }

    private void postFavorite(int request, String sid, Runnable action) {
        ui.post(() -> {
            if (request == favoriteGeneration && sid.equals(seriesId) && foreground
                    && playbackUiActive() && samePlaybackAccount()) action.run();
        });
    }

    private void updateFavoriteLabel() {
        if (favView == null || isFinishing() || isDestroyed()) {
            return;
        }
        favView.setText(favoriteBusy?"确认中…":!favoriteKnown?"重试追剧状态":favorited?"已追剧":"追剧");
        favView.setEnabled(!favoriteBusy);
        favView.setTextColor(favorited ? TvUi.ACCENT_BRIGHT : TvUi.TEXT);
        favView.setBackground(TvFocus.round(this, 999,
                favorited ? 0xCC3A2D18 : TvUi.SURFACE,
                favorited ? TvUi.ACCENT : TvUi.STROKE, 1));
        updateQuickLabels();
    }

    // ------------------------------------------------------------ 遥控器

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (quickKey(keyCode, event)) return true;
        // 只有播放器处理的操作显示反馈，不因系统或未知按键遮挡画面。
        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
            case KeyEvent.KEYCODE_BUTTON_A:
            case KeyEvent.KEYCODE_BUTTON_SELECT:
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
                if (event.getRepeatCount() == 0) togglePause();
                return true;
            case KeyEvent.KEYCODE_DPAD_LEFT:
                showOverlay();
                seekBy(-SEEK_MS);
                return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                showOverlay();
                seekBy(SEEK_MS);
                return true;
            case KeyEvent.KEYCODE_DPAD_UP:
                if (event.getRepeatCount() != 0) return true;
                showOverlay();
                showPlaybackMenu();
                return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (event.getRepeatCount() != 0) return true;
                showOverlay();
                showEpisodePicker();
                return true;
            case KeyEvent.KEYCODE_MENU:
            case KeyEvent.KEYCODE_M:
                if (event.getRepeatCount() != 0) return true;
                showOverlay();
                showPlaybackMenu();
                return true;
            case KeyEvent.KEYCODE_S:
                showOverlay();
                cycleSpeed();
                return true;
            case KeyEvent.KEYCODE_F:
                toggleFavorite();
                return true;
            case KeyEvent.KEYCODE_A:
                // 画面比例：适应 / 填充 / 拉伸
                showOverlay();
                cycleAspect();
                return true;
            default:
                return super.onKeyDown(keyCode, event);
        }
    }

    private void showPlaybackMenu(){
        if (!playbackUiActive()) return;
        if (quickSettingsVisible()) return;
        ui.removeCallbacks(hideOverlay);
        overlay.animate().cancel(); overlay.setAlpha(0f); overlay.setVisibility(View.GONE);
        quickOptions.removeAllViews(); quickOptions.setVisibility(View.GONE); quickChoices.clear(); quickGroup = "";
        quickOptionScroll.setVisibility(View.GONE);
        updateQuickLabels();
        quickSettings.setVisibility(View.VISIBLE);
        quickButtons.get(0).requestFocus();
    }

    private void toggleAutoplay() {
        autoplay = !autoplay;
        cn.hongguo.tv.cache.PlayerPreferences.setAutoplay(this, autoplay);
        if (!autoplay) {
            cancelSeasonWork();
            // Disabling continuation must still allow the current episode's natural end UI.
            try { if (prepared && player != null && player.isPlaying() && !userPaused && !seeking)
                seasonPlayback.armCompletion(); } catch (IllegalStateException ignored) { }
        } else {
            try { if (prepared && player != null && player.isPlaying() && !userPaused && !seeking)
                seasonPlayback.armCompletion(); } catch (IllegalStateException ignored) { }
            checkSeasonTail();
        }
        setStatus(autoplay ? "自动连播已开启" : "自动连播已关闭");
        updateQuickLabels();
        refreshKeepScreenOn();
    }
    private void showEpisodePicker(){
        if (!playbackUiActive() || episodePicker != null && episodePicker.isShowing()) return;
        if (episodes.isEmpty()) return;
        List<PickerCell> cells = new ArrayList<>();
        int selected = Math.max(0, Math.min(index, episodes.size() - 1));
        for (int i = 0; i < episodes.size(); i++) {
            final int choice = i;
            Ep episode = episodes.get(i);
            boolean current = i == selected;
            String label = String.format(Locale.US, "%02d", episode.num);
            cells.add(new PickerCell(label, "player-episode:" + episode.num,
                    (current ? "当前集，第 " : "播放第 ") + episode.num + " 集",
                    current, () -> {
                if (episodePicker != null) episodePicker.dismiss();
                requestedStartPosition = 0;
                play(choice);
            }));
        }
        PickerGrid picker = buildPickerGrid(cells, 12, 48,
                40, 13, 1, false, "player-episode-panel", "player-episode-scroll",
                "player-episode-grid");
        episodePicker = new android.app.AlertDialog.Builder(this)
                .setTitle("选集")
                .setView(picker.panel)
                .setNegativeButton("返回播放", null)
                .show();
        focusPickerWindow(episodePicker, picker);
    }

    private static final class PickerCell {
        final String label, tag, description;
        final boolean selected;
        final Runnable action;

        PickerCell(String label, String tag, String description, boolean selected, Runnable action) {
            this.label = label;
            this.tag = tag;
            this.description = description;
            this.selected = selected;
            this.action = action;
        }
    }

    private static final class PickerGrid {
        final LinearLayout panel;
        final ScrollView scroll;
        final GridLayout grid;
        final List<View> buttons;

        PickerGrid(LinearLayout panel, ScrollView scroll, GridLayout grid, List<View> buttons) {
            this.panel = panel;
            this.scroll = scroll;
            this.grid = grid;
            this.buttons = buttons;
        }
    }

    /** Compact, focus-linked grid used by episode and season selection. */
    private PickerGrid buildPickerGrid(List<PickerCell> cells, int maxColumns,
                                       int minCellWidthDp, int minCellHeightDp, int textSizeSp,
                                       int maxLines, boolean cardText, String panelTag,
                                       String scrollTag, String gridTag) {
        int gap = dp(6);
        int dialogWidth = pickerDialogWidth();
        int usableWidth = Math.max(1, dialogWidth - dp(72));
        int longest = 0;
        android.text.TextPaint paint = new android.text.TextPaint();
        paint.setTextSize(android.util.TypedValue.applyDimension(
                android.util.TypedValue.COMPLEX_UNIT_SP, textSizeSp,
                getResources().getDisplayMetrics()));
        if (!cardText) {
            for (PickerCell cell : cells) {
                longest = Math.max(longest, (int) Math.ceil(paint.measureText(cell.label)));
            }
        }
        int minCell = Math.max(dp(minCellWidthDp), longest + dp(12));
        int columns = Math.max(1, Math.min(maxColumns, (usableWidth + gap) / (minCell + gap)));
        int cellWidth = Math.max(1, (usableWidth - gap * (columns - 1)) / columns);
        int maxContentHeight = pickerContentHeight();
        int rowCount = Math.max(1, (cells.size() + columns - 1) / columns);
        android.graphics.Paint.FontMetricsInt metrics = paint.getFontMetricsInt();
        int estimatedCellHeight = Math.max(dp(minCellHeightDp),
                (metrics.descent - metrics.ascent) * maxLines + dp(cardText ? 16 : 10));
        int desiredHeight = Math.min(maxContentHeight,
                rowCount * (estimatedCellHeight + gap) + dp(12));

        LinearLayout panel = TvUi.column(this);
        panel.setTag(panelTag);
        panel.setPadding(dp(16), dp(8), dp(16), dp(8));
        ScrollView scroll = new ScrollView(this);
        scroll.setTag(scrollTag);
        scroll.setFocusable(false);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setClipToPadding(false);
        GridLayout grid = new GridLayout(this);
        grid.setTag(gridTag);
        grid.setColumnCount(columns);
        grid.setRowCount(rowCount);
        grid.setAlignmentMode(GridLayout.ALIGN_BOUNDS);
        grid.setUseDefaultMargins(false);
        grid.setPadding(dp(4), dp(4), dp(4), dp(4));
        grid.setClipChildren(false);
        grid.setClipToPadding(false);

        List<List<View>> rows = new ArrayList<>();
        List<View> buttons = new ArrayList<>();
        for (int i = 0; i < cells.size(); i++) {
            PickerCell cell = cells.get(i);
            if (i % columns == 0) rows.add(new ArrayList<>());
            TextView button = TvUi.tab(this, cell.label, cell.selected, cell.action);
            android.graphics.drawable.StateListDrawable cellBg = new android.graphics.drawable.StateListDrawable();
            cellBg.addState(new int[]{android.R.attr.state_focused},
                    TvFocus.round(this, 10, 0xFF2B3E5A, TvUi.ACCENT_BRIGHT, 2));
            cellBg.addState(new int[]{android.R.attr.state_pressed},
                    TvFocus.round(this, 10, 0xFF2B3E5A, TvUi.ACCENT_BRIGHT, 2));
            cellBg.addState(new int[]{android.R.attr.state_selected},
                    TvFocus.round(this, 10, 0xFF203048, TvUi.ACCENT, 1));
            cellBg.addState(new int[]{},
                    TvFocus.round(this, 10, TvUi.SURFACE, TvUi.STROKE, 1));
            button.setBackground(cellBg);
            if (!cell.selected) button.setTextColor(TvUi.TEXT);
            button.setTag(cell.tag);
            button.setContentDescription(cell.description);
            button.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, textSizeSp);
            button.setMaxLines(maxLines);
            button.setEllipsize(android.text.TextUtils.TruncateAt.END);
            button.setMinHeight(dp(minCellHeightDp));
            button.setPadding(dp(cardText ? 10 : 3), dp(cardText ? 8 : 5),
                    dp(cardText ? 10 : 3), dp(cardText ? 8 : 5));
            if (cardText) button.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            GridLayout.LayoutParams params = new GridLayout.LayoutParams(
                    GridLayout.spec(rows.size() - 1), GridLayout.spec(i % columns));
            params.width = cellWidth;
            params.height = ViewGroup.LayoutParams.WRAP_CONTENT;
            params.setMargins(0, 0, i % columns == columns - 1 ? 0 : gap, gap);
            grid.addView(button, params);
            rows.get(rows.size() - 1).add(button);
            buttons.add(button);
        }
        TvFocus.linkRows(rows);
        scroll.addView(grid, new ScrollView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        panel.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                desiredHeight));
        return new PickerGrid(panel, scroll, grid, buttons);
    }

    private int pickerDialogWidth() {
        int screenWidth = getResources().getDisplayMetrics().widthPixels;
        return Math.min(dp(760), (int) (screenWidth * 0.92f));
    }

    private int pickerContentHeight() {
        android.util.DisplayMetrics metrics = getResources().getDisplayMetrics();
        float fontScale = getResources().getConfiguration().fontScale;
        int chrome = dp(fontScale > 1.4f ? 160 : 120);
        int dialogHeight = (int) (metrics.heightPixels * 0.88f);
        return Math.max(dp(160), Math.min(dp(360), dialogHeight - chrome));
    }

    private void focusPickerWindow(android.app.AlertDialog picker, PickerGrid content) {
        if (picker == null || content == null || content.buttons.isEmpty()) return;
        int selected = -1;
        for (int i = 0; i < content.buttons.size(); i++) {
            if (content.buttons.get(i).isSelected()) { selected = i; break; }
        }
        if (selected < 0) selected = 0;
        final View target = content.buttons.get(selected);
        android.view.Window window = picker.getWindow();
        View decor = window == null ? null : window.getDecorView();
        final Runnable apply = () -> {
            if (!picker.isShowing() || !target.isAttachedToWindow()) return;
            target.requestFocus();
            content.scroll.post(() -> {
                int offset = Math.max(0, target.getTop() - content.scroll.getHeight() / 3);
                content.scroll.scrollTo(0, offset);
            });
        };
        if (decor != null) {
            if (target.getWidth() > 0) decor.post(apply);
            else {
                final android.view.ViewTreeObserver observer = target.getViewTreeObserver();
                android.view.ViewTreeObserver.OnGlobalLayoutListener listener =
                        new android.view.ViewTreeObserver.OnGlobalLayoutListener() {
                            @Override public void onGlobalLayout() {
                                if (!picker.isShowing() || !target.isAttachedToWindow()) {
                                    observer.removeOnGlobalLayoutListener(this);
                                    return;
                                }
                                if (target.getWidth() <= 0) return;
                                if (observer.isAlive()) observer.removeOnGlobalLayoutListener(this);
                                apply.run();
                            }
                        };
                observer.addOnGlobalLayoutListener(listener);
            }
        }
        if (window != null) window.setLayout(pickerDialogWidth(), ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private void togglePause() {
        if (player == null || !prepared) {
            if (activeEpisodeLoad != null || pendingFile != null || preparingPlayer) {
                playbackWanted = !playbackWanted;
                userPaused = !playbackWanted;
                if (playbackWanted) playbackFailed = false;
            }
            refreshKeepScreenOn();
            showOverlay();
            return;
        }
        try {
            pendingAutoAdvance = false;
            cancelSeasonWork();
            if (player.isPlaying()) {
                playbackWanted = false;
                userPaused = true;
                player.pause();
                setStatus("已暂停");
                flushProgress();
            } else {
                playbackWanted = true;
                userPaused = false;
                playbackFailed = false;
                completedPosition = -1;
                player.start();
                seasonPlayback.armCompletion();
                setStatus("播放中");
                checkSeasonTail();
            }
        } catch (Throwable e) {
            Log.w(TAG, "暂停切换失败", e);
        } finally {
            refreshKeepScreenOn();
            // 状态切换完成后再计时：暂停保留控制栏，继续播放重新自动收起。
            showOverlay();
        }
    }

    private void seekBy(int deltaMs) {
        if (player == null || !prepared) {
            return;
        }
        try {
            cancelSeasonWork();
            seeking = true;
            armAfterSeekAdvance = false;
            ui.removeCallbacks(seekWatchdog);
            ui.postDelayed(seekWatchdog, 1500);
            int pos = completedPosition >= 0 ? completedPosition : player.getCurrentPosition();
            completedPosition = -1;
            int dur = player.getDuration();
            int target = Math.max(0, Math.min(dur, pos + deltaMs));
            player.seekTo(target);
            // 只更新时间那一行，不要覆盖 status。
            // 早先这里调 setStatus(时间)，会和 timeView 的时间叠在一起，
            // 出现「1:22 / 1:29  1:24 / 1:29」这种重复显示。
            timeView.setText(String.format(Locale.US, "%s / %s  %s×",
                    fmt(target), fmt(dur), trimSpeed()));
        } catch (Throwable e) {
            Log.w(TAG, "seek 失败", e);
        }
    }

    // ------------------------------------------------------------ Surface

    @Override
    public void surfaceCreated(SurfaceHolder holder) {
        if (!playbackUiActive()) return;
        surfaceReady = true;
        if (pendingFile != null) {
            File f = pendingFile;
            pendingFile = null;
            startPlayback(f, episodes.get(index).num);
        }
    }

    @Override
    public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
    }

    @Override
    public void surfaceDestroyed(SurfaceHolder holder) {
        surfaceReady = false;
        cancelNextEpisode();
        cancelSeasonWork();
    }

    // ------------------------------------------------------------ 生命周期

    private String serializedEpisodes() {
        JSONArray items = new JSONArray();
        for (Ep episode : episodes) {
            JSONObject item = new JSONObject();
            try {
                item.put("vid", episode.vid); item.put("num", episode.num); item.put("title", episode.title);
                items.put(item);
            } catch (org.json.JSONException error) { throw new IllegalStateException("集列表保存失败"); }
        }
        return items.toString();
    }

    private long currentPlaybackPosition() {
        try { if (player != null && prepared) return completedPosition >= 0 ? completedPosition : Math.max(0, player.getCurrentPosition()); }
        catch (IllegalStateException ignored) { }
        if (requestedStartPosition >= 0) return requestedStartPosition;
        if (progress != null && !episodes.isEmpty() && progress.episode(seriesId) == episodes.get(index).num)
            return progress.position(seriesId);
        return 0;
    }

    private void updatePlaybackIntent(long position) {
        Intent current = new Intent(getIntent());
        current.putExtra(EXTRA_SERIES_ID, seriesId).putExtra(EXTRA_TITLE, seriesTitle)
                .putExtra(EXTRA_COVER, seriesCover).putExtra(EXTRA_EPISODES, serializedEpisodes())
                .putExtra(EXTRA_START_INDEX, index).putExtra(STATE_POSITION, Math.max(0, position))
                .putExtra(STATE_IDENTITY, playbackIdentity);
        setIntent(current);
    }

    private void restorePlaybackIntent(Bundle state) {
        Intent current = new Intent(getIntent());
        current.putExtra(EXTRA_SERIES_ID, state.getString(EXTRA_SERIES_ID))
                .putExtra(EXTRA_TITLE, state.getString(EXTRA_TITLE))
                .putExtra(EXTRA_COVER, state.getString(EXTRA_COVER))
                .putExtra(EXTRA_EPISODES, state.getString(EXTRA_EPISODES))
                .putExtra(EXTRA_START_INDEX, state.getInt(EXTRA_START_INDEX))
                .putExtra(STATE_POSITION, state.getLong(STATE_POSITION))
                .putExtra(STATE_IDENTITY, state.getString(STATE_IDENTITY));
        setIntent(current);
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        if (episodes.isEmpty() || !samePlaybackAccount()) return;
        long position = currentPlaybackPosition();
        updatePlaybackIntent(position);
        state.putString(EXTRA_SERIES_ID, seriesId); state.putString(EXTRA_TITLE, seriesTitle);
        state.putString(EXTRA_COVER, seriesCover); state.putString(EXTRA_EPISODES, serializedEpisodes());
        state.putInt(EXTRA_START_INDEX, index); state.putLong(STATE_POSITION, position);
        state.putString(STATE_IDENTITY, playbackIdentity);
        state.putInt("player_quality", capIndex); state.putInt("player_speed", speedIndex);
        state.putInt("player_aspect", aspectMode); state.putBoolean("player_autoplay", autoplay);
        state.putBoolean("player_wanted", playbackWanted);
    }

    @Override
    protected void onPause() {
        closeQuickSettings();
        foreground=false;
        pendingAutoAdvance = false;
        cancelEpisodePreparation();
        cancelNextEpisode();
        cancelSeasonWork();
        userPaused = true;
        seeking = false;
        armAfterSeekAdvance = false;
        ++favoriteGeneration;
        if (favoriteBusy) favoriteKnown = false;
        favoriteBusy = false;
        if (!prepared) ++loadGeneration;
        super.onPause();
        flushProgress();
        ui.removeCallbacks(saveTick);
        ui.removeCallbacks(ticker);
        ui.removeCallbacks(hideOverlay);
        ui.removeCallbacks(seekWatchdog);
        if (player != null && prepared) {
            try {
                player.pause();
            } catch (Throwable ignored) {
            }
        } else if (player != null) {
            releasePlayer();
        }
        refreshKeepScreenOn();
    }

    @Override
    protected void onResume() {
        super.onResume();
        foreground=true;
        if(library!=null&&!samePlaybackAccount()){finish();return;}
        ui.removeCallbacks(saveTick);
        ui.postDelayed(saveTick, SAVE_INTERVAL_MS);
        if (player != null && prepared) {
            startTicker();
            preloadNextEpisode();
        } else if (!episodes.isEmpty() && status != null) play(index);
        checkSeasonTail();
        if (!favoriteKnown) loadFavoriteState();
        refreshKeepScreenOn();
    }

    @Override
    protected void onDestroy() {
        loadGeneration++;
        cancelEpisodePreparation();
        cancelNextEpisode();
        ++favoriteGeneration;
        cancelSeasonWork();
        foreground = false;
        flushProgress();
        ui.removeCallbacksAndMessages(null);
        if (overlay != null) overlay.animate().cancel();
        closeQuickSettings();
        if (episodePicker != null) episodePicker.dismiss();
        if (seasonPicker != null) seasonPicker.dismiss();
        releasePlayer();
        if (cache != null) new Thread(() -> { synchronized (preparationLock) { cache.trim(); } }, "cache-trim").start();
        if (playbackSession != null) playbackSession.release();
        refreshKeepScreenOn();
        super.onDestroy();
    }

    // ------------------------------------------------------------ 入参

    private void parseEpisodes(String json) {
        episodes.addAll(readEpisodes(json));
    }

    private static List<Ep> readEpisodes(String json) {
        List<Ep> parsed = new ArrayList<>();
        if (json == null) {
            return parsed;
        }
        try {
            JSONArray arr = new JSONArray(json);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) {
                    continue;
                }
                Ep e = new Ep();
                e.vid = o.optString("vid");
                e.num = o.optInt("num", i + 1);
                e.title = o.optString("title");
                if (!e.vid.isEmpty()) {
                    parsed.add(e);
                }
            }
        } catch (Exception e) {
            Log.e(TAG, "集列表解析失败", e);
        }
        return parsed;
    }

    /** 集号 → 列表下标。找不到返回 0。 */
    private int indexOfEpisode(int num) {
        for (int i = 0; i < episodes.size(); i++) {
            if (episodes.get(i).num == num) {
                return i;
            }
        }
        return 0;
    }

    /** 供其它页面跳转用。 */
    public static Intent intent(android.content.Context ctx, String seriesId,
                                String title, String episodesJson) {
        return intent(ctx, seriesId, title, "", episodesJson);
    }

    /** 带封面的跳转：云端历史有封面，手机端列表才有图。 */
    public static Intent intent(android.content.Context ctx, String seriesId,
                                String title, String cover, String episodesJson) {
        Intent i = new Intent(ctx, PlayerActivity.class);
        i.putExtra(EXTRA_SERIES_ID, seriesId);
        i.putExtra(EXTRA_TITLE, title);
        i.putExtra(EXTRA_COVER, cover == null ? "" : cover);
        i.putExtra(EXTRA_EPISODES, episodesJson);
        return i;
    }

    private int dp(int v) {
        return (int) android.util.TypedValue.applyDimension(
                android.util.TypedValue.COMPLEX_UNIT_DIP, v,
                getResources().getDisplayMetrics());
    }
}
