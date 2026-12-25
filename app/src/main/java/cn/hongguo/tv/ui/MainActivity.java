package cn.hongguo.tv.ui;

import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.text.TextUtils;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import cn.hongguo.tv.account.Account;
import cn.hongguo.tv.api.Api;
import cn.hongguo.tv.api.FeaturedCatalog;
import cn.hongguo.tv.cache.CatalogRepository;
import cn.hongguo.tv.cache.DetailCache;
import cn.hongguo.tv.cache.LibraryRepository;
import cn.hongguo.tv.cache.WatchBadge;
import cn.hongguo.tv.cache.WatchBadges;
import cn.hongguo.tv.cache.WatchRecord;
import cn.hongguo.tv.update.Updater;
import cn.hongguo.tv.update.UpdateMonitorRuntime;

/** Living-room discovery and a separate filtered library, with stable remote focus. */
public class MainActivity extends TvActivity {
    private static final String TAG="HgTV";
    private static final String[] GENRES={"短剧","漫剧","AI 短剧"};
    private final ExecutorService loaders=Executors.newFixedThreadPool(3);
    private final ExecutorService resumeLoader = Executors.newSingleThreadExecutor();
    private final ExecutorService prefetchLoader = Executors.newSingleThreadExecutor();
    private final java.util.Set<String> prefetching = java.util.Collections.newSetFromMap(
            new java.util.concurrent.ConcurrentHashMap<String, Boolean>());
    private final android.os.Handler focusHandler = new android.os.Handler(android.os.Looper.getMainLooper());
    private String prefetchSid = "";
    private final Runnable prefetchRun = () -> { if (!prefetchSid.isEmpty()) prefetchDetail(prefetchSid); };
    private final Map<String,List<Api.Series>> sections=new LinkedHashMap<>();
    private Map<String,WatchBadge> badges=new HashMap<>();
    private final List<List<View>> focusRows=new ArrayList<>();
    private final Map<View,SpotlightEntry> spotlightMap=new HashMap<>();
    private Api.Series spotlightSeries;
    private ImageView heroPoster;
    private TextView heroTag,heroTitle,heroMeta,heroIntro;
    private final List<TextView> navigation=new ArrayList<>();
    private final Map<Integer,List<String[]>> themeCache=new HashMap<>();
    private List<String[]> themes=new ArrayList<>();
    private Api api;
    private SeriesEpisodes.Source resumeSource;
    private CatalogRepository catalogs;
    private LibraryRepository library;
    private LinearLayout content,header,root;
    private ScrollView scroll;
    private TextView status,updateBtn,accountBtn;
    private View firstAction;
    private int page,genre,offset;
    private int browseColumns,layoutWidth;
    private String theme="",sort="hot_score",themeName="全部题材";
    private int generation;
    private int pendingHomeRails;
    private boolean homeUpdated, homeFailed;
    private boolean initiallyFocused,userNavigated,loadingMore;
    private boolean moreAvailable;
    private boolean resumed;
    private ResumeRequest resumeRequest;
    private final Runnable libraryChanged=()->{if(!isFinishing()&&!isDestroyed()){updateAccount();render();}};
    private boolean updateUiBusy;
    private final cn.hongguo.tv.update.ApkInstaller.Handoff updateHandoff = new cn.hongguo.tv.update.ApkInstaller.Handoff();
    private final UpdateMonitorRuntime.PromptSink updatePromptSink = new UpdateMonitorRuntime.PromptSink() {
        @Override public void onUpdateBadge(boolean available) {
            if (updateBtn == null) return;
            updateBtn.setText(available ? "更新 •" : "更新");
            updateBtn.setTextColor(available ? TvUi.ACCENT : TvUi.DIM);
        }

        @Override public void onAutoUpdatePrompt(Updater.Result result) {
            if (!resumed || isFinishing() || isDestroyed()) return;
            showUpdateDialog(result);
        }
    };

    private static final class SpotlightEntry {
        final Api.Series series;
        final String sectionLabel;
        SpotlightEntry(Api.Series series, String sectionLabel) {
            this.series = series; this.sectionLabel = sectionLabel;
        }
    }

    @Override protected void onCreate(Bundle saved){
        super.onCreate(saved);cn.hongguo.tv.sign.RequestSigner.bind(this);
        api=new Api(this);catalogs=new CatalogRepository(this);library=LibraryRepository.get(this);
        resumeSource = api::episodes;
        if(saved!=null){page=saved.getInt("page");genre=saved.getInt("genre");theme=saved.getString("theme","");themeName=saved.getString("themeName","全部题材");sort=saved.getString("sort","hot_score");}
        buildUi();load(false);loadThemes();
        cn.hongguo.tv.update.ApkInstaller.cleanOld(this);
        if(cn.hongguo.tv.BuildConfig.DEBUG){android.util.DisplayMetrics metrics=getResources().getDisplayMetrics();Log.i("HgQA","density="+metrics.density+" scaled="+metrics.scaledDensity+" fontScale="+getResources().getConfiguration().fontScale);}

    }

    private void buildUi(){
        root=TvUi.column(this);root.setBackground(TvUi.screenBackdrop());root.setPadding(dp(48),dp(12),dp(48),dp(8));
        header=TvUi.row(this);root.addView(header,new LinearLayout.LayoutParams(-1,dp(46)));buildHeader();
        LinearLayout statusRow=TvUi.row(this);statusRow.setPadding(0,dp(2),0,dp(2));
        status=TvUi.text(this,"好故事，值得在大屏上看。",12,TvUi.DIM);status.setSingleLine(true);status.setEllipsize(TextUtils.TruncateAt.END);
        statusRow.addView(status,new LinearLayout.LayoutParams(0,-2,1));
        TextView remoteHint=TvUi.text(this,"方向键 导航 · 确定 查看 · 返回 顶部",11,TvUi.FAINT);
        remoteHint.setPadding(dp(16),0,0,0);
        statusRow.addView(remoteHint);
        root.addView(statusRow,new LinearLayout.LayoutParams(-1,dp(20)));
        scroll=new ScrollView(this);scroll.setFocusable(false);scroll.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);scroll.setClipToPadding(false);scroll.setVerticalScrollBarEnabled(false);
        content=TvUi.column(this);content.setPadding(0,dp(2),0,dp(8));content.setClipChildren(false);content.setClipToPadding(false);
        content.addOnLayoutChangeListener((v,l,t,r,b,oldL,oldT,oldR,oldB)->onContentWidthChanged(r-l));
        content.getViewTreeObserver().addOnGlobalFocusChangeListener((oldFocus,newFocus)->schedulePrefetch(newFocus));
        scroll.addView(content,new ScrollView.LayoutParams(-1,-2));root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        setContentView(root);navigation.get(0).requestFocus();
    }

    private void buildHeader(){
        View old=getCurrentFocus();String oldTag=old==null?null:old.getTag() instanceof String?(String)old.getTag():null;header.removeAllViews();navigation.clear();
        TextView brand=TvUi.heading(this,"红果客厅",22);brand.setTextColor(TvUi.ACCENT);brand.setSingleLine(true);
        header.addView(brand,new LinearLayout.LayoutParams(-2,-2));
        View divider=new View(this);divider.setBackgroundColor(TvUi.STROKE);
        LinearLayout.LayoutParams divParams=new LinearLayout.LayoutParams(dp(1),dp(20));divParams.setMargins(dp(14),0,dp(10),0);
        header.addView(divider,divParams);
        addNav("精选",page==0,()->switchPage(0),"nav-home",16,14);addNav("片库",page==1,()->switchPage(1),"nav-browse",16,14);
        addNav("排行",false,()->{userNavigated=true;startActivity(new Intent(this,RankingsActivity.class));},"nav-rank",16,14);
        addNav("追剧",false,()->startActivity(LibraryActivity.intent(this,true)),"nav-favorites",16,14);
        addNav("历史",false,()->startActivity(LibraryActivity.intent(this,false)),"nav-history",16,14);
        header.addView(new View(this),new LinearLayout.LayoutParams(0,1,1));
        addNav("搜索",false,()->startActivity(new Intent(this,SearchActivity.class)),"nav-search",15,12);
        accountBtn=addNav(Account.load(this).loggedIn()?"账号":"登录",false,()->startActivity(new Intent(this,AccountActivity.class)),"nav-account",15,12);
        addNav("设置",false,()->startActivity(new Intent(this,SettingsActivity.class)),"nav-settings",15,12);
        updateBtn=addNav("更新",false,this::checkUpdate,"nav-update",15,12);linkNavigation();
        if(oldTag!=null){View restored=header.findViewWithTag(oldTag);if(restored!=null)restored.requestFocus();}
    }
    private TextView addNav(String title,boolean selected,Runnable action,String tag,int textSize,int padH){TextView b=TvUi.tab(this,title,selected,action);b.setTextSize(textSize);b.setTag(tag);b.setPadding(dp(padH),0,dp(padH),0);header.addView(b,new LinearLayout.LayoutParams(-2,dp(44)));navigation.add(b);return b;}
    private void updateAccount(){if(accountBtn!=null){String value=Account.load(this).loggedIn()?"账号":"登录";accountBtn.setText(value);accountBtn.setContentDescription(value);}}
    private void switchPage(int next){if(page==next){if(firstAction!=null)firstAction.requestFocus();return;}page=next;scroll.scrollTo(0,0);sections.clear();buildHeader();load(false);}
    private void linkNavigation(){for(int i=0;i<navigation.size();i++){TextView v=navigation.get(i);v.setNextFocusLeftId(navigation.get(Math.max(0,i-1)).getId());v.setNextFocusRightId(navigation.get(Math.min(navigation.size()-1,i+1)).getId());if(firstAction!=null)v.setNextFocusDownId(firstAction.getId());}}

    private void loadThemes(){
        final int selected=genre;
        if(themeCache.containsKey(selected)){themes=themeCache.get(selected);if(page==1)render();return;}
        loaders.execute(()->{try{List<String[]> result=api.themes(selected);runOnUiThread(()->{if(isDestroyed())return;themeCache.put(selected,result);if(genre==selected){themes=result;if(page==1)render();}});}catch(Exception e){runOnUiThread(()->{if(genre==selected&&page==1)setStatus("题材暂时无法刷新，可以继续浏览片库。" );});}});
    }

    private void load(boolean refresh){
        final int request=++generation,selectedGenre=genre;final String selectedTheme=page==0?"":theme;final int selectedPage=page;
        offset=0;loadingMore=false;moreAvailable=false;sections.clear();
        String[] ordering=page==0?new String[]{"hot_score","online_time"}:new String[]{sort};
        pendingHomeRails=selectedPage==0?ordering.length:0;
        homeUpdated=false;
        homeFailed=false;
        for(String order:ordering){
            List<Api.Series> hit=catalogs.cached(genre,selectedTheme,order);
            if(selectedPage==0 && "hot_score".equals(order)) {
                List<Api.Series> featured=catalogs.cached(genre,"","featured_hot");
                if(!featured.isEmpty())hit=featured;
            }
            if(!hit.isEmpty())sections.put(order,hit);
        }
        render();setStatus(sections.isEmpty()?"正在找好故事…":"片单已就绪，正在刷新。");
        for(String order:ordering)loaders.execute(()->{
            try{
                if(selectedPage==0){
                    boolean hot="hot_score".equals(order);
                    FeaturedCatalog.Source primary=()->loadFeaturedCategory(selectedGenre,order);
                    List<Api.Series> items=hot?FeaturedCatalog.hot(primary,()->FeaturedCatalog.officialHot(selectedGenre)):primary.read();
                    // A successful empty reply is authoritative: replace the
                    // corresponding snapshots so a later offline launch cannot
                    // resurrect a rail that the service has removed. Keep
                    // failed requests on the old snapshot (the catch below).
                    catalogs.save(selectedGenre,"",hot?"featured_hot":order,items);
                    if(hot&&items.isEmpty())catalogs.save(selectedGenre,"","hot_score",items);
                    runOnUiThread(()->{
                        if(request!=generation||isDestroyed())return;
                        if(!items.isEmpty())sections.put(order,items);
                        else sections.remove(order);
                        finishHomeRail(selectedGenre,!items.isEmpty(),false);
                    });
                }else{
                    Api.BrowsePage batch=requestBrowse(selectedGenre,selectedTheme,order,0,18);
                    catalogs.save(selectedGenre,selectedTheme,order,batch.items);
                    runOnUiThread(()->{
                        if(request!=generation||isDestroyed())return;
                        offset=batch.nextOffset;
                        moreAvailable=batch.hasMore;
                        if(!batch.items.isEmpty()||batch.hasMore)sections.put(order,batch.items);
                        else sections.remove(order);
                        render();
                        setStatus(batch.items.isEmpty()?"这个分类暂时没有内容，试试其他题材。":GENRES[selectedGenre]+" · "+themeName);
                    });
                }
            }catch(Exception e){runOnUiThread(()->{
                if(request!=generation||isDestroyed())return;
                if(selectedPage==0){finishHomeRail(selectedGenre,false,true);return;}
                setStatus(sections.isEmpty()?"片单暂时加载失败，按下方重试。":"暂时无法刷新，已保留当前片单。");
                render();
            });}
        });
    }

    List<Api.Series> loadFeaturedCategory(int selectedGenre, String order) throws java.io.IOException {
        return api.browse(selectedGenre, "", order, 0, 18).items;
    }

    /** Keep the first-page response boundary controllable in isolated catalog regressions. */
    Api.BrowsePage requestBrowse(int selectedGenre, String selectedTheme, String order, int start, int count)
            throws java.io.IOException {
        return api.browse(selectedGenre, selectedTheme, order, start, count);
    }

    private void finishHomeRail(int selectedGenre, boolean hasNewItems, boolean failed){
        pendingHomeRails--;
        homeUpdated|=hasNewItems;
        homeFailed|=failed;
        render();
        if(homeUpdated)setStatus("精选好剧 · "+GENRES[selectedGenre]);
        else if(pendingHomeRails==0){
            if(!sections.isEmpty())setStatus("已保留当前片单。");
            else if(homeFailed)setStatus("片单暂时加载失败，按下方重试。");
            else setStatus("这个分类暂时没有内容，稍后可重试。");
        }
    }

    private void render(){
        View previous=getCurrentFocus();Object focusTag=previous==null?null:previous.getTag();boolean contentFocus=isWithin(previous,content);int scrollY=scroll.getScrollY();
        List<Api.Series> visible=new ArrayList<>();
        for(List<Api.Series> items:sections.values())visible.addAll(items);
        badges=library.store().watchBadges(library.owner(),visible);
        content.removeAllViews();focusRows.clear();spotlightMap.clear();spotlightSeries=null;heroPoster=null;heroTag=null;heroTitle=null;heroMeta=null;heroIntro=null;firstAction=null;
        if(page==1){filters();for(List<Api.Series> items:sections.values())grid(items);}
        else{
            List<Api.Series> hot=sections.get("hot_score"),fresh=sections.get("online_time");
            Api.Series featured=hot!=null&&!hot.isEmpty()?hot.get(0):fresh!=null&&!fresh.isEmpty()?fresh.get(0):null;
            if(featured!=null)hero(featured);
            String owner = library.owner();
            List<WatchRecord> recent=library.store().page(owner,"",0,3);if(!recent.isEmpty())recent(recent, owner);
            if(hot!=null&&!hot.isEmpty())rail("hot_score","正在热播",hot);
            if(fresh!=null&&!fresh.isEmpty())rail("online_time","新鲜上架",fresh);
        }
        if(sections.isEmpty()){LinearLayout empty=TvUi.column(this);empty.setPadding(dp(22),dp(22),dp(22),dp(20));empty.setBackground(TvFocus.round(this,16,TvUi.SURFACE,0,0));empty.addView(TvUi.heading(this,"好故事正在路上",22));TextView message=TvUi.text(this,"浏览片单无需登录。请检查网络后重试，本机历史仍可离线查看。",14,TvUi.DIM);message.setPadding(0,dp(8),0,dp(14));empty.addView(message);TextView retry=TvUi.button(this,"重新加载",true,()->load(true));retry.setTag("retry-catalog");empty.addView(retry);content.addView(empty);focusRows.add(java.util.Collections.singletonList(retry));if(firstAction==null)firstAction=retry;}
        TvFocus.linkRows(focusRows);linkNavigation();
        if(!focusRows.isEmpty())for(View v:focusRows.get(0))v.setNextFocusUpId(navigation.get(page).getId());
        content.post(()->{if(isDestroyed())return;if(contentFocus&&focusTag!=null){View restored=content.findViewWithTag(focusTag);if(restored!=null){restored.requestFocus();scroll.scrollTo(0,scrollY);}else if(firstAction!=null)firstAction.requestFocus();}else if(!initiallyFocused&&!userNavigated&& !sections.isEmpty()&&firstAction!=null){firstAction.requestFocus();initiallyFocused=true;}else scroll.scrollTo(0,scrollY);});
    }
    private boolean isWithin(View view,ViewGroup parent){while(view!=null){if(view==parent)return true;android.view.ViewParent p=view.getParent();view=p instanceof View?(View)p:null;}return false;}

    private void hero(Api.Series s){
        LinearLayout hero=TvUi.row(this);
        GradientDrawable bg=TvUi.backdrop();bg.setCornerRadius(dp(16));bg.setStroke(dp(1),0x55ECC98E);
        hero.setBackground(bg);hero.setPadding(dp(18),dp(10),dp(18),dp(10));
        heroPoster=TvUi.poster(this,s.cover,80,106);
        hero.addView(heroPoster);
        LinearLayout copy=TvUi.column(this);copy.setPadding(dp(18),0,dp(16),0);
        heroTag=TvUi.pill(this,"今夜主推 · 精选好剧",TvUi.ACCENT,TvUi.ACCENT_SOFT,0x55ECC98E);
        copy.addView(heroTag,new LinearLayout.LayoutParams(-2,-2));
        heroTitle=TvUi.heading(this,s.title,22);heroTitle.setMaxLines(1);heroTitle.setEllipsize(TextUtils.TruncateAt.END);heroTitle.setPadding(0,dp(4),0,dp(2));
        copy.addView(heroTitle);
        heroMeta=TvUi.text(this,"",13,TvUi.ACCENT);heroMeta.setMaxLines(1);heroMeta.setEllipsize(TextUtils.TruncateAt.END);heroMeta.setPadding(0,dp(1),0,dp(2));
        copy.addView(heroMeta);
        heroIntro=TvUi.text(this,"",12,TvUi.DIM);heroIntro.setMaxLines(2);heroIntro.setEllipsize(TextUtils.TruncateAt.END);heroIntro.setLineSpacing(dp(1),1f);
        copy.addView(heroIntro);
        bindSpotlight(s,"今夜主推 · 精选好剧");
        TextView play=TvUi.button(this,"选集播放  ›",true,()->SeriesDialog.show(this,spotlightSeries!=null?spotlightSeries:s,library));
        play.setTag("hero:"+s.seriesId);play.setTextSize(15);play.setTypeface(Typeface.DEFAULT,Typeface.BOLD);
        firstAction=play;focusRows.add(java.util.Collections.singletonList(play));
        hero.addView(copy,new LinearLayout.LayoutParams(0,-2,1));
        hero.addView(play,new LinearLayout.LayoutParams(dp(144),dp(46)));
        content.addView(hero,new LinearLayout.LayoutParams(-1,-2));
    }

    private void bindSpotlight(Api.Series s,String label){
        if(s==null||heroTitle==null)return;
        spotlightSeries=s;
        if(heroPoster!=null)ImageLoader.load(heroPoster,s.cover);
        if(heroTag!=null)heroTag.setText(label==null||label.isEmpty()?"今夜主推 · 精选好剧":label);
        heroTitle.setText(s.title);
        StringBuilder meta=new StringBuilder();
        if(s.episodeCount>0)meta.append(s.episodeCount).append(" 集");
        String cat=!s.category.isEmpty()?s.category:GENRES[genre];
        if(!cat.isEmpty()){if(meta.length()>0)meta.append("  ·  ");meta.append(cat);}
        String metric=s.cardMetricLine();
        if(!metric.isEmpty()){if(meta.length()>0)meta.append("  ·  ");meta.append(metric);}
        String watchSummary=WatchBadges.summary(badges.get(s.seriesId));
        if(!watchSummary.isEmpty()){if(meta.length()>0)meta.append("  ·  ");meta.append(watchSummary);}
        if(heroMeta!=null)heroMeta.setText(meta.toString());
        if(heroIntro!=null){
            String desc=s.intro==null?"":s.intro.trim();
            heroIntro.setText(desc.isEmpty()?"大屏高清连播，支持选集、多季切换与进度同步。":desc);
        }
    }

    private void recent(List<WatchRecord> rows, String owner){
        LinearLayout line=TvUi.row(this);line.setPadding(0,dp(6),0,0);List<View> focus=new ArrayList<>();
        int count=Math.min(rows.size(),3);
        for(int i=0;i<count;i++){
            WatchRecord r=rows.get(i);
            String title=r.title.isEmpty()?"继续上次的故事":r.title;
            LinearLayout card=TvUi.row(this);
            card.setId(View.generateViewId());
            card.setTag("recent:"+r.seriesId);
            card.setContentDescription("继续观看 "+title+" 第 "+r.episode+" 集");
            card.setPadding(dp(8),dp(4),dp(10),dp(4));
            TvFocus.applyCard(card,this,12);
            ImageView thumb=TvUi.poster(this,r.cover,30,38);
            thumb.setBackground(TvFocus.round(this,6,0xFF213046,0,0));
            card.addView(thumb);
            LinearLayout info=TvUi.column(this);info.setPadding(dp(10),0,0,0);
            TextView name=TvUi.heading(this,title,13);name.setSingleLine(true);name.setEllipsize(TextUtils.TruncateAt.END);
            info.addView(name);
            String epText="第 "+r.episode+" 集"+(r.position>0?" · "+TvUi.time(r.position):"");
            TextView sub=TvUi.text(this,epText,11,TvUi.ACCENT);sub.setSingleLine(true);sub.setEllipsize(TextUtils.TruncateAt.END);sub.setPadding(0,dp(1),0,dp(3));
            info.addView(sub);
            int pct=r.total>0?Math.max(8,Math.min(100,(int)Math.round(r.episode*100.0/r.total)))
                    :(r.duration>0?Math.max(8,Math.min(100,(int)Math.round(r.position*100.0/r.duration))):24);
            LinearLayout bar=new LinearLayout(this);bar.setOrientation(LinearLayout.HORIZONTAL);bar.setBackgroundColor(0x33FFFFFF);
            View fill=new View(this);fill.setBackgroundColor(TvUi.ACCENT);
            bar.addView(fill,new LinearLayout.LayoutParams(0,ViewGroup.LayoutParams.MATCH_PARENT,pct));
            if(pct<100)bar.addView(new View(this),new LinearLayout.LayoutParams(0,ViewGroup.LayoutParams.MATCH_PARENT,100-pct));
            info.addView(bar,new LinearLayout.LayoutParams(-1,dp(2)));
            card.addView(info,new LinearLayout.LayoutParams(0,-2,1));
            card.setOnClickListener(v->resumeFromHome(owner,r.seriesId));
            LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(0,dp(48),1);
            p.setMargins(0,0,i==count-1?0:dp(10),0);
            line.addView(card,p);
            focus.add(card);
        }
        content.addView(line);focusRows.add(focus);
        if (firstAction == null) firstAction = focus.get(0);
    }

    private static final class ResumeRequest {
        final Api.Series series;
        final String owner, sessionIdentity;
        final AlertDialog dialog;
        Future<?> work;

        ResumeRequest(Api.Series series, Account account, AlertDialog dialog) {
            this.series = series;
            this.owner = account.libraryKey();
            this.sessionIdentity = account.sessionIdentity();
            this.dialog = dialog;
        }
    }

    private void resumeFromHome(String owner, String seriesId) {
        if (!resumed || page != 0 || isFinishing() || isDestroyed() || resumeRequest != null) return;
        Account account = Account.load(this);
        if (!account.libraryKey().equals(owner)) return;
        WatchRecord record = library.store().find(owner, seriesId);
        if (record == null) return;

        Api.Series series = new Api.Series();
        series.seriesId = seriesId;
        series.title = record.title.isEmpty() ? "继续上次的故事" : record.title;
        series.cover = record.cover;
        series.episodeCount = record.total;

        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("继续观看")
                .setMessage("正在加载剧集…")
                .setPositiveButton("重试", null)
                .setNegativeButton("取消", null)
                .create();
        ResumeRequest request = new ResumeRequest(series, account, dialog);
        resumeRequest = request;
        dialog.setOnCancelListener(unused -> clearResume(request));
        dialog.setOnDismissListener(unused -> clearResume(request));
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener(unused -> clearResume(request));
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(unused -> loadResume(request));
        loadResume(request);
    }

    private boolean canResume(ResumeRequest request) {
        return resumeRequest == request && request.dialog.isShowing() && resumed && page == 0
                && !isFinishing() && !isDestroyed()
                && request.sessionIdentity.equals(Account.load(this).sessionIdentity());
    }

    private void loadResume(ResumeRequest request) {
        if (!canResume(request)) {
            clearResume(request);
            return;
        }
        request.dialog.setMessage("正在加载剧集…");
        request.dialog.getButton(AlertDialog.BUTTON_POSITIVE).setVisibility(View.INVISIBLE);
        request.dialog.getButton(AlertDialog.BUTTON_NEGATIVE).requestFocus();
        request.work = resumeLoader.submit(() -> {
            try {
                SeriesEpisodes result = SeriesEpisodes.load(resumeSource, request.series);
                runOnUiThread(() -> finishResume(request, result));
            } catch (Exception error) {
                runOnUiThread(() -> {
                    if (!canResume(request)) {
                        clearResume(request);
                        return;
                    }
                    request.dialog.setMessage("暂时未能加载剧集，请重试。");
                    View retry = request.dialog.getButton(AlertDialog.BUTTON_POSITIVE);
                    retry.setVisibility(View.VISIBLE);
                    retry.requestFocus();
                });
            }
        });
    }

    private void finishResume(ResumeRequest request, SeriesEpisodes result) {
        if (!canResume(request)) {
            clearResume(request);
            return;
        }
        WatchRecord record = library.store().find(request.owner, request.series.seriesId);
        if (record == null) {
            clearResume(request);
            return;
        }
        if (!result.title.isEmpty()) request.series.title = result.title;
        if (!result.cover.isEmpty()) request.series.cover = result.cover;
        Intent intent = SeriesEpisodes.playback(this, request.series, result.rows, record.episode, record.position);
        clearResume(request);
        if (intent == null) {
            SeriesDialog.showAfterMissingResume(this, request.series, library, result);
        } else {
            startActivity(intent);
        }
    }

    private void clearResume(ResumeRequest request) {
        if (request == null || resumeRequest != request) return;
        resumeRequest = null;
        if (request.work != null) request.work.cancel(true);
        request.dialog.dismiss();
    }
    private void sectionTitle(String value){LinearLayout row=TvUi.row(this);row.setPadding(0,dp(6),0,dp(4));row.addView(TvUi.heading(this,value,19),new LinearLayout.LayoutParams(0,-2,1));row.addView(TvUi.text(this,"左右浏览 · 确定查看",12,TvUi.FAINT));content.addView(row);}
    private void rail(String section,String title,List<Api.Series> items){
        sectionTitle(title);HorizontalScrollView sv=new HorizontalScrollView(this);sv.setHorizontalScrollBarEnabled(false);sv.setFocusable(false);sv.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);sv.setClipToPadding(false);sv.setClipChildren(false);
        LinearLayout row=TvUi.row(this);List<View> focus=new ArrayList<>();
        for(Api.Series s:items){
            View card=card(s,116,142,14,2,11,section);
            spotlightMap.put(card,new SpotlightEntry(s,title));
            LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(dp(128),-2);p.setMargins(0,0,dp(10),dp(2));row.addView(card,p);focus.add(card);
        }
        sv.addView(row);content.addView(sv,new LinearLayout.LayoutParams(-1,-2));focusRows.add(focus);
    }
    private View card(Api.Series s,int posterWidth,int posterHeight,int titleSize,int titleLines,int metaSize,String section){
        LinearLayout card=TvUi.column(this);boolean rail="hot_score".equals(section)||"online_time".equals(section);card.setId(View.generateViewId());card.setTag("series:"+s.seriesId+":"+section);card.setGravity(rail?Gravity.START:Gravity.CENTER_HORIZONTAL);card.setPadding(dp(6),dp(5),dp(6),dp(6));TvFocus.applyCard(card,this,12);
        WatchBadge badge=badges.get(s.seriesId);String summary=WatchBadges.summary(badge);
        card.setContentDescription(s.title+(s.episodeCount>0?"，"+s.episodeCount+" 集":"")+(summary.isEmpty()?"":"，"+summary));
        card.addView(WatchBadgeView.poster(this,s,posterWidth,posterHeight,badge));
        TextView title=TvUi.heading(this,s.title,titleSize);title.setMaxLines(titleLines);title.setMinLines(titleLines);title.setGravity(rail?Gravity.START:Gravity.CENTER_HORIZONTAL);title.setEllipsize(TextUtils.TruncateAt.END);title.setPadding(dp(2),dp(4),dp(2),0);card.addView(title);
        boolean watched=badge!=null&&badge.watched;String progress=WatchBadges.progressText(badge);
        String metricText=s.cardMetricLine();
        String subtitle;
        if(watched){
            subtitle=progress.isEmpty()?summary:progress;
        }else{
            String base=s.episodeCount>0?s.episodeCount+" 集":s.category;
            if(base.isEmpty())subtitle=metricText;
            else subtitle=metricText.isEmpty()?base:base+" · "+metricText;
        }
        TextView meta=TvUi.text(this,subtitle,metaSize,watched?TvUi.ACCENT:TvUi.DIM);meta.setGravity(rail?Gravity.START:Gravity.CENTER_HORIZONTAL);meta.setPadding(dp(2),dp(3),dp(2),0);meta.setSingleLine();meta.setEllipsize(TextUtils.TruncateAt.END);
        if(!metricText.isEmpty())meta.setTag("series-metric:"+s.seriesId);
        card.addView(meta);
        card.setOnClickListener(v->SeriesDialog.show(this,s,library));return card;
    }

    private void filters(){
        LinearLayout toolbar=TvUi.row(this);List<View> toolbarFocus=new ArrayList<>();
        TextView heading=TvUi.heading(this,"探索片库",20);heading.setPadding(0,0,dp(12),0);toolbar.addView(heading);
        for(int i=0;i<GENRES.length;i++){final int selected=i;TextView button=TvUi.tab(this,GENRES[i],genre==i,()->{if(genre!=selected){genre=selected;theme="";themeName="全部题材";themes=new ArrayList<>();load(false);loadThemes();}});button.setPadding(dp(10),0,dp(10),0);button.setTag("genre:"+i);toolbar.addView(button,new LinearLayout.LayoutParams(-2,dp(44)));toolbarFocus.add(button);}
        String[][] orders={{"热门","hot_score"},{"最新","online_time"},{"最多追剧","hot_collect"}};
        for(String[] order:orders){TextView b=TvUi.tab(this,order[0],sort.equals(order[1]),()->{sort=order[1];load(false);});b.setPadding(dp(10),0,dp(10),0);b.setTag("sort:"+order[1]);toolbar.addView(b,new LinearLayout.LayoutParams(-2,dp(44)));toolbarFocus.add(b);}
        toolbar.addView(new View(this),new LinearLayout.LayoutParams(0,1,1));TextView refresh=TvUi.button(this,"刷新片单",false,()->load(true));refresh.setTag("refresh-catalog");toolbar.addView(refresh);toolbarFocus.add(refresh);toolbar.setPadding(0,0,0,dp(4));
        HorizontalScrollView toolbarScroll=new HorizontalScrollView(this);toolbarScroll.setFocusable(false);toolbarScroll.setHorizontalScrollBarEnabled(false);toolbarScroll.setFillViewport(true);toolbarScroll.addView(toolbar,new android.widget.FrameLayout.LayoutParams(-1,-2));content.addView(toolbarScroll);focusRows.add(toolbarFocus);firstAction=toolbar.findViewWithTag("genre:"+genre);
        HorizontalScrollView themesScroll=new HorizontalScrollView(this);themesScroll.setFocusable(false);themesScroll.setHorizontalScrollBarEnabled(false);LinearLayout themeRow=TvUi.row(this);List<View> themeFocus=new ArrayList<>();
        addTheme(themeRow,themeFocus,"全部题材","");for(String[] t:themes)if(t.length>=2&&!t[1].isEmpty())addTheme(themeRow,themeFocus,t[0],t[1]);themeRow.setPadding(0,0,0,dp(6));themesScroll.addView(themeRow);content.addView(themesScroll);focusRows.add(themeFocus);
    }
    private void addTheme(LinearLayout row,List<View> focus,String name,String id){TextView b=TvUi.tab(this,name,theme.equals(id),()->{theme=id;themeName=name;load(false);});b.setPadding(dp(10),0,dp(10),0);b.setTag("theme:"+id);row.addView(b,new LinearLayout.LayoutParams(-2,dp(44)));focus.add(b);}
    private void grid(List<Api.Series> items){
        int width=content.getWidth()>0?content.getWidth():Math.max(dp(240),getResources().getDisplayMetrics().widthPixels-dp(96));
        final int cols=columnsForBrowse(width);browseColumns=cols;final int gap=dp(12);
        for(int from=0;from<items.size();from+=cols){LinearLayout row=TvUi.row(this);List<View> focus=new ArrayList<>();for(int i=0;i<cols;i++){if(from+i<items.size()){View card=card(items.get(from+i),128,164,14,2,11,"browse");LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(0,-2,1);p.setMargins(0,0,i==cols-1?0:gap,dp(10));row.addView(card,p);focus.add(card);}else{View spacer=new View(this);LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(0,1,1);p.setMargins(0,0,i==cols-1?0:gap,0);row.addView(spacer,p);}}content.addView(row);focusRows.add(focus);}
        if (moreAvailable) {
            TextView more=TvUi.button(this,loadingMore?"加载中…":"查看更多",false,this::loadMore);more.setTag("catalog-more");more.setEnabled(!loadingMore);content.addView(more,new LinearLayout.LayoutParams(dp(160),dp(44)));focusRows.add(java.util.Collections.singletonList(more));
        }
    }
    private int columnsForBrowse(int widthPx){
        int gap=dp(12),minCard=dp(156);
        return Math.max(1,Math.min(5,(widthPx+gap)/(minCard+gap)));
    }
    private void onContentWidthChanged(int width){
        if(width<=0||width==layoutWidth)return;
        layoutWidth=width;int next=columnsForBrowse(width);
        if(next!=browseColumns&&page==1&&!isDestroyed()){browseColumns=next;content.post(()->{if(page==1&&!isDestroyed())render();});}
        else browseColumns=next;
    }
    private void loadMore(){
        if (loadingMore || !moreAvailable) return;
        loadingMore = true;
        int request = generation, start = offset, selectedGenre = genre;
        String selectedTheme = theme, selectedSort = sort;
        render();
        loaders.execute(() -> {
            try {
                Api.BrowsePage next = api.browse(selectedGenre, selectedTheme, selectedSort, start, 18);
                runOnUiThread(() -> {
                    if (request != generation || isFinishing() || isDestroyed()) return;
                    loadingMore = false;
                    offset = next.nextOffset;
                    moreAvailable = next.hasMore;
                    List<Api.Series> rows = sections.get(selectedSort);
                    if (rows == null) return;
                    java.util.Set<String> seen = new java.util.HashSet<>();
                    for (Api.Series item : rows) seen.add(item.seriesId);
                    for (Api.Series item : next.items) if (seen.add(item.seriesId)) rows.add(item);
                    render();
                    setStatus(moreAvailable ? "已加载 " + rows.size() + " 部作品" : "已经看到这一分类的末尾。");
                });
            } catch (Exception e) {
                runOnUiThread(() -> {
                    if (request != generation || isFinishing() || isDestroyed()) return;
                    loadingMore = false;
                    render();
                    setStatus("下一页暂时加载失败，可以再次点查看更多。");
                });
            }
        });
    }

    @Override protected void onResume(){super.onResume();resumed=true;if(library!=null){library.observe(libraryChanged);updateAccount();library.sync(false);library.uploadPending();resumePendingInstall();if(!sections.isEmpty())render();}UpdateMonitorRuntime.get(this).attach(this,updatePromptSink);}
    @Override protected void onPause(){resumed=false;UpdateMonitorRuntime.get(this).detach(this);clearResume(resumeRequest);if(library!=null)library.unobserve(libraryChanged);super.onPause();}
    @Override protected void onDestroy(){UpdateMonitorRuntime.get(this).detach(this);generation++;focusHandler.removeCallbacks(prefetchRun);loaders.shutdownNow();resumeLoader.shutdownNow();prefetchLoader.shutdownNow();if(library!=null)library.unobserve(libraryChanged);super.onDestroy();}
    @Override protected void onSaveInstanceState(Bundle state){state.putInt("page",page);state.putInt("genre",genre);state.putString("theme",theme);state.putString("themeName",themeName);state.putString("sort",sort);super.onSaveInstanceState(state);}
    @Override public boolean dispatchKeyEvent(KeyEvent event){if(event.getAction()==KeyEvent.ACTION_DOWN)userNavigated=true;return super.dispatchKeyEvent(event);}
    @Override public void onBackPressed(){if(scroll.getScrollY()>0){scroll.smoothScrollTo(0,0);navigation.get(page).requestFocus();return;}if(page==1){switchPage(0);return;}super.onBackPressed();}
    private void setStatus(String text){runOnUiThread(()->{if(!isDestroyed()&&status!=null)status.setText(text);});}
    private void schedulePrefetch(View view){
        if(page==0&&view!=null){
            SpotlightEntry entry=spotlightMap.get(view);
            if(entry!=null)bindSpotlight(entry.series,entry.sectionLabel);
        }
        String sid="";Object tag=view==null?null:view.getTag();
        if(tag instanceof String){String value=(String)tag;if(value.startsWith("series:")){int start="series:".length(),end=value.indexOf(':',start);if(end>start)sid=value.substring(start,end);}}
        if(!sid.matches("[0-9]{8,24}"))sid="";
        focusHandler.removeCallbacks(prefetchRun);prefetchSid=sid;
        if(!sid.isEmpty())focusHandler.postDelayed(prefetchRun,250);
    }
    private void prefetchDetail(String sid){
        if(!resumed||isFinishing()||isDestroyed()||sid.isEmpty()||prefetching.contains(sid))return;
        DetailCache cache=new DetailCache(this);
        DetailCache.Entry entry=cache.get(sid);
        if(entry!=null&&entry.fresh)return;
        if(!prefetching.add(sid))return;
        prefetchLoader.execute(()->{try{org.json.JSONObject response=api.episodes(sid);if(DetailCache.usable(sid,response))cache.put(sid,response);}catch(Exception ignored){ }finally{prefetching.remove(sid);}});
    }
    private int dp(int value){return TvUi.dp(this,value);}
    // Existing update download, checksum and unknown-source handoff are appended below.

    private void resumePendingInstall() {
        if (updateHandoff.resume(this) == cn.hongguo.tv.update.ApkInstaller.InstallResult.FAILED) {
            setStatus("无法安装更新，请重新检查更新。");
        }
    }

    private void startInstall(java.io.File apk, String version) {
        if (!resumed || isFinishing() || isDestroyed()) return;
        if (updateHandoff.start(this, apk, version) == cn.hongguo.tv.update.ApkInstaller.InstallResult.FAILED) {
            setStatus("安装包与当前应用不匹配，或系统安装器不可用。");
        }
    }


    private void checkUpdate() {
        // 连点是「对话框一闪就没」的直接原因：每点一次都新开一个线程 + 新弹一个
        // 对话框，叠在一起之后用户按一次返回，看到的就是「刚弹出来就没了」。
        if (updateUiBusy) {
            setStatus("正在检查更新…");
            return;
        }
        updateUiBusy = true;
        setStatus("检查更新…");
        new Thread(() -> {
            cn.hongguo.tv.update.Updater.Result r =
                    cn.hongguo.tv.update.Updater.check(this);
            runOnUiThread(() -> {
                updateUiBusy = false;
                if (!resumed || isFinishing() || isDestroyed()) return;
                setStatus(r.message());
                if (!r.ok) {
                    new android.app.AlertDialog.Builder(this)
                            .setTitle("检查更新失败")
                            .setMessage(r.error)
                            .setPositiveButton("知道了", null)
                            .show();
                    return;
                }
                UpdateMonitorRuntime.get(this).recordManualResult(r);
                if (!r.updateAvailable) {
                    new android.app.AlertDialog.Builder(this)
                            .setTitle("已是最新版本")
                            .setMessage("当前版本 " + r.current)
                            .setPositiveButton("知道了", null)
                            .show();
                    return;
                }
                showUpdateDialog(r);
            });
        }, "update-check").start();
    }

    /** 发现新版：确认后直接下载安装，不再让用户去浏览器。 */
    private void showUpdateDialog(cn.hongguo.tv.update.Updater.Result r) {
        String msg = r.notes.isEmpty() ? "是否下载并安装？" : r.notes;
        if (r.size > 0) {
            msg += "\n\n安装包 " + (r.size / 1024 / 1024) + "MB";
        }
        new android.app.AlertDialog.Builder(this)
                .setTitle("发现新版本 " + r.latest)
                .setMessage(msg)
                .setPositiveButton("下载并安装", (d, w) -> downloadAndInstall(r))
                .setNeutralButton("用浏览器下载", (d, w) ->
                        cn.hongguo.tv.update.Updater.openDownloadPage(this, r.pageUrl))
                .setNegativeButton("稍后", null)
                .show();
    }

    /**
     * 下载 APK 并调起安装器。
     *
     * 进度用不可取消的对话框显示，下载完成后自动跳到系统安装器。
     * 失败时给出具体原因（镜像全挂 / sha256 不匹配），不要静默。
     */
    private void downloadAndInstall(cn.hongguo.tv.update.Updater.Result r) {
        if (r.apkUrl.isEmpty()) {
            new android.app.AlertDialog.Builder(this)
                    .setTitle("无法下载")
                    .setMessage("更新信息里没有安装包地址，请用浏览器下载。")
                    .setPositiveButton("知道了", null)
                    .show();
            return;
        }
        java.io.File dir = new java.io.File(getCacheDir(), "updates");
        if (!dir.isDirectory() && !dir.mkdirs()) {
            setStatus("无法创建下载目录");
            return;
        }
            // 复用已下载的安装包（进程被杀后重启时也能续上）。
            java.io.File cached =
                    cn.hongguo.tv.update.ApkInstaller.findPending(this, r.latest);
            if (cached != null
                    && cached.length() == r.size && sha256Matches(cached, r.sha256)) {
                Log.i(TAG, "复用已下载的安装包 " + cached.getName());
                setStatus("已下载完成，正在安装 " + r.latest + "…");
                startInstall(cached, r.latest);
                return;
            }
            downloadThenInstall(r);
    }

    /**
     * 真正执行下载。与 downloadAndInstall 分开，是为了让「已经下好」的
     * 分支不必再构造进度对话框。
     */
    private void downloadThenInstall(cn.hongguo.tv.update.Updater.Result r) {
        java.io.File dir = new java.io.File(getCacheDir(), "updates");
        final java.io.File dst = new java.io.File(dir, "hongguo-tv-" + r.latest + ".apk");

        final android.app.ProgressDialog pd = new android.app.ProgressDialog(this);
        pd.setTitle("下载更新 " + r.latest);
        pd.setMessage("准备中…");
        pd.setProgressStyle(android.app.ProgressDialog.STYLE_HORIZONTAL);
        pd.setMax(100);
        pd.setCancelable(false);
        pd.show();

        new Thread(() -> cn.hongguo.tv.update.ApkInstaller.download(
                r.apkUrl, r.sha256, r.size, dst,
                new cn.hongguo.tv.update.ApkInstaller.Progress() {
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
                            new android.app.AlertDialog.Builder(MainActivity.this)
                                    .setTitle("下载失败")
                                    .setMessage(message + "\n\n可以改用浏览器下载。")
                                    .setPositiveButton("用浏览器", (d, w) ->
                                            cn.hongguo.tv.update.Updater
                                                    .openDownloadPage(MainActivity.this,
                                                            r.pageUrl))
                                    .setNegativeButton("取消", null)
                                    .show();
                        });
                    }

                    @Override
                    public void onDone(java.io.File apk) {
                        runOnUiThread(() -> {
                            if (isFinishing() || isDestroyed()) return;
                            pd.dismiss();
                            setStatus("下载完成，正在安装…");
                            startInstall(apk, r.latest);
                        });
                    }
                }), "update-download").start();
    }

    private static boolean sha256Matches(java.io.File f, String expect) {
        try {
            return expect.equalsIgnoreCase(
                    cn.hongguo.tv.update.ApkInstaller.sha256(f));
        } catch (Throwable e) {
            return false;
        }
    }


}
