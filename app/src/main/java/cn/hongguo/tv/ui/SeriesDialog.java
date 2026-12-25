package cn.hongguo.tv.ui;

import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import cn.hongguo.tv.account.Account;
import cn.hongguo.tv.account.AccountApi;
import cn.hongguo.tv.api.Api;
import cn.hongguo.tv.cache.LibraryRepository;
import cn.hongguo.tv.cache.SeasonRepository;
import cn.hongguo.tv.cache.DetailCache;
import cn.hongguo.tv.cache.WatchBadge;
import cn.hongguo.tv.cache.WatchBadges;
import cn.hongguo.tv.cache.WatchRecord;

/** A remote-accessible detail sheet. Opening a sheet never records a viewing. */
final class SeriesDialog {
    static SeriesDialog show(TvActivity activity,Api.Series series,LibraryRepository library){SeriesDialog sheet=new SeriesDialog(activity,series,library);sheet.show(null);return sheet;}
    static void showAfterMissingResume(TvActivity activity, Api.Series series, LibraryRepository library,
                                       SeriesEpisodes available) {
        new SeriesDialog(activity, series, library).show(available);
    }
    private final TvActivity activity;
    private Api.Series series;
    private final LibraryRepository library;
    private final ExecutorService loader=Executors.newFixedThreadPool(2);
    private final ExecutorService supplementLoader=Executors.newFixedThreadPool(1);
    private final Api api;
    private final SeasonRepository seasons;
    private SeasonRepository.Overview overview;
    private String seasonError="";
    private boolean seasonsLoading;
    private int generation;
    private AlertDialog dialog;
    private LinearLayout body;
    private TextView status;
    private JSONArray episodes=new JSONArray();
    private volatile boolean dismissed;
    private boolean favoriteBusy;
    private boolean favoriteKnown;
    private boolean saved;
    private boolean missingResume;
    private boolean episodeFailed;
    private String intro="";
    private final Runnable updated=this::render;
    private SeriesDialog(TvActivity a,Api.Series s,LibraryRepository l){activity=a;series=s;library=l;intro=s.intro;api=new Api(a);seasons=new SeasonRepository(api);}
    private void show(SeriesEpisodes available){
        missingResume = available != null;
        LinearLayout page=TvUi.column(activity);
        GradientDrawable sheetBg=TvUi.screenBackdrop();sheetBg.setCornerRadius(dp(20));sheetBg.setStroke(dp(1),0x55ECC98E);
        page.setBackground(sheetBg);page.setPadding(dp(24),dp(14),dp(24),dp(14));
        LinearLayout top=TvUi.row(activity);top.setPadding(0,0,0,dp(8));
        View bar=new View(activity);bar.setBackground(TvFocus.round(activity,2,TvUi.ACCENT,0,0));
        LinearLayout.LayoutParams barParams=new LinearLayout.LayoutParams(dp(4),dp(18));barParams.setMargins(0,0,dp(10),0);
        top.addView(bar,barParams);
        top.addView(TvUi.heading(activity,"故事详情",22),new LinearLayout.LayoutParams(-2,-2));
        status=TvUi.text(activity,"正在加载剧集…",13,TvUi.DIM);status.setMaxLines(1);status.setEllipsize(TextUtils.TruncateAt.END);status.setPadding(dp(14),0,dp(12),0);top.addView(status,new LinearLayout.LayoutParams(0,-2,1));
        TextView close=TvUi.button(activity,"关闭",false,()->dialog.dismiss());close.setTextSize(14);close.setPadding(dp(14),0,dp(14),0);close.setMinHeight(dp(36));top.addView(close,new LinearLayout.LayoutParams(dp(80),dp(36)));page.addView(top);
        ScrollView scroll=new ScrollView(activity);scroll.setFocusable(false);scroll.setVerticalScrollBarEnabled(false);scroll.setClipToPadding(false);
        body=TvUi.column(activity);body.setClipChildren(false);body.setClipToPadding(false);body.setPadding(0,0,0,dp(6));scroll.addView(body);page.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        dialog=new AlertDialog.Builder(activity).create();dialog.setView(page,0,0,0,0);dialog.setOnDismissListener(d->{dismissed=true;generation++;library.unobserve(updated);loader.shutdownNow();supplementLoader.shutdownNow();});dialog.show();
        if(dialog.getWindow()!=null){
            DisplayMetrics dm=activity.getResources().getDisplayMetrics();
            dialog.getWindow().setBackgroundDrawableResource(android.R.color.transparent);
            dialog.getWindow().setLayout(Math.min(dp(868),(int)(dm.widthPixels*0.94f)),Math.min(dp(496),(int)(dm.heightPixels*0.92f)));
        }
        library.observe(updated);render();
        loadCurrent(available);
    }
    private boolean active(int request,String sid){return !dismissed&&!activity.isFinishing()&&!activity.isDestroyed()&&request==generation&&series.seriesId.equals(sid);}
    private void loadCurrent(SeriesEpisodes available){
        final int request=++generation;final Api.Series selected=series;final String sid=selected.seriesId;
        episodeFailed=false;
        status.setText("正在加载这一季…");favoriteBusy=false;favoriteKnown=false;saved=false;
        library.loadFavorite(selected,result->{if(!active(request,sid))return;favoriteKnown=result.known;saved=result.enabled;render();});
        loadOverview(false,request,sid);
        supplementLoader.execute(() -> {
            Api.SeriesSupplement extra = api.seriesSupplement(sid, 6000);
            if (extra.isEmpty()) return;
            activity.runOnUiThread(() -> {
                if (!active(request, sid)) return;
                Api.Series.applySupplement(series, extra);
                render();
            });
        });
        loader.execute(()->{
            try{
                if (available != null) { publishEpisodes(request, sid, available, true); return; }
                DetailCache cache = new DetailCache(activity);
                DetailCache.Entry cached = cache.get(sid);
                SeriesEpisodes cachedResult = null;
                if (cached != null) {
                    try { cachedResult = SeriesEpisodes.fromResponse(cached.response, selected); }
                    catch (Exception invalid) { cache.remove(sid); }
                }
                if (cachedResult != null && cached.fresh) {
                    publishEpisodes(request, sid, cachedResult, true);
                    return;
                }
                if (cachedResult != null) {
                    // Stale detail paints immediately; this worker then refreshes it silently.
                    publishEpisodes(request, sid, cachedResult, false);
                    try {
                        JSONObject fresh = api.episodes(sid);
                        SeriesEpisodes updated = SeriesEpisodes.fromResponse(fresh, selected);
                        if (DetailCache.usable(sid, fresh)) cache.put(sid, fresh);
                        publishEpisodes(request, sid, updated, true);
                    } catch (Exception ignored) { }
                    return;
                }
                JSONObject response = api.episodes(sid);
                SeriesEpisodes result = SeriesEpisodes.fromResponse(response, selected);
                if (DetailCache.usable(sid, response)) cache.put(sid, response);
                publishEpisodes(request, sid, result, true);
            }catch(Exception e){
                activity.runOnUiThread(()->{
                    if(!active(request,sid))return;
                    episodeFailed=true;
                    episodes=new JSONArray();
                    status.setText(episodeStatusText(true, missingResume, 0));
                    render();
                });
            }
        });
    }

    private void publishEpisodes(int request, String sid, SeriesEpisodes result, boolean syncRemote) {
        activity.runOnUiThread(() -> {
            if (!active(request, sid)) return;
            episodeFailed=false;
            episodes = result.rows;
            intro = result.intro;
            series.episodeCount = episodes.length();
            if (!result.title.isEmpty()) series.title = result.title;
            if (!result.cover.isEmpty()) series.cover = result.cover;
            Api.Series.applyDetailMetadata(series, result.metadata);
            status.setText(episodeStatusText(false, missingResume, episodes.length()));
            render();
        });
        if (!syncRemote) return;
        Account snapshot=Account.load(activity);
        if(snapshot.loggedIn()){
            try{WatchRecord remote=new AccountApi(activity).resume(snapshot,sid);if(remote!=null&&snapshot.sessionIdentity().equals(Account.load(activity).sessionIdentity())){library.store().merge(snapshot.libraryKey(),remote,false);activity.runOnUiThread(()->{if(active(request,sid))render();});}}catch(Exception ignored){ }
        }
    }
    private void loadOverview(boolean refresh,int request,String sid){
        if(dismissed||loader.isShutdown())return;seasonsLoading=true;seasonError="";
        loader.execute(()->{try{SeasonRepository.Overview result=seasons.overview(sid,refresh);activity.runOnUiThread(()->{if(!active(request,sid))return;overview=result;seasonsLoading=false;render();});}catch(Exception error){activity.runOnUiThread(()->{if(!active(request,sid))return;seasonsLoading=false;seasonError="季信息暂时未能加载，当前剧集可正常播放。";render();});}});
    }
    private void selectSeason(Api.Series selected){
        if(dismissed||selected==null||selected.seriesId==null||selected.seriesId.equals(series.seriesId))return;
        if(selected.episodeCount<=0)return;
        missingResume=false;episodeFailed=false;series=selected;intro=selected.intro;episodes=new JSONArray();render();loadCurrent(null);
    }
    private void render(){
        if(dismissed||body==null)return;View old=dialog.getCurrentFocus();Object tag=old==null?null:old.getTag();body.removeAllViews();
        LinearLayout hero=TvUi.row(activity);hero.setGravity(Gravity.TOP);
        View cover=TvUi.poster(activity,series.cover,74,98);cover.setTag("detail-cover");
        LinearLayout.LayoutParams coverParams=new LinearLayout.LayoutParams(dp(74),dp(98));coverParams.setMargins(0,dp(2),0,0);
        hero.addView(cover,coverParams);
        LinearLayout copy=TvUi.column(activity);copy.setPadding(dp(16),0,0,0);
        TextView title=TvUi.heading(activity,series.title,22);title.setMaxLines(2);title.setEllipsize(TextUtils.TruncateAt.END);copy.addView(title);
        LinearLayout metaRow=TvUi.row(activity);metaRow.setPadding(0,dp(5),0,dp(4));
        String epLabel=series.episodeCount>0?"全 "+series.episodeCount+" 集":"剧集信息";
        TextView epPill=TvUi.pill(activity,epLabel,TvUi.ACCENT,TvUi.ACCENT_SOFT,0x55ECC98E);
        metaRow.addView(epPill);
        if(!series.category.isEmpty()){
            TextView catPill=TvUi.pill(activity,series.category,TvUi.TEXT,TvUi.SURFACE,TvUi.STROKE);
            TvUi.margins(catPill,activity,8,0,0,0);
            metaRow.addView(catPill);
        }
        WatchBadge badge=library.store().watchBadges(library.owner(),java.util.Collections.singletonList(series)).get(series.seriesId);
        String watchSummary=WatchBadges.summary(badge);
        if(!watchSummary.isEmpty()){
            TextView watch=TvUi.pill(activity,watchSummary,TvUi.ACCENT_BRIGHT,0x33ECC98E,0x66ECC98E);
            watch.setTag("detail-watch");
            TvUi.margins(watch,activity,8,0,0,0);
            metaRow.addView(watch);
        }
        copy.addView(metaRow);
        TextView plot=TvUi.text(activity,intro.isEmpty()?"从第一集开始，看看这个故事。":intro,12,TvUi.DIM);plot.setMaxLines(2);plot.setEllipsize(TextUtils.TruncateAt.END);plot.setLineSpacing(dp(2),1f);copy.addView(plot);
        List<List<View>> focus=new ArrayList<>();
        LinearLayout actions=TvUi.row(activity);actions.setPadding(0,dp(8),0,0);actions.setTag("detail-actions");List<View> buttons=new ArrayList<>();WatchRecord record=library.store().find(library.owner(),series.seriesId);
        boolean showResume = record != null && !missingResume;
        if(showResume){TextView resume=TvUi.button(activity,"继续第 "+record.episode+" 集 · "+TvUi.time(record.position),true,()->play(record.episode,record.position));resume.setTag("detail-resume");resume.setMinHeight(dp(38));resume.setTextSize(14);resume.setEnabled(episodes.length()>0);actions.addView(resume,new LinearLayout.LayoutParams(-2,dp(38)));buttons.add(resume);}
        JSONObject firstEpisode = episodes.optJSONObject(0);
        if (!missingResume) {
            int firstNumber = firstEpisode == null ? 1 : firstEpisode.optInt("num", 1);
            String firstLabel = record == null ? "立即播放" : firstNumber == 1 ? "从第一集看" : "从第 " + firstNumber + " 集看";
            TextView first=TvUi.button(activity,firstLabel,record==null,()->play(firstNumber,0));first.setTag("detail-first");first.setMinHeight(dp(38));first.setTextSize(14);first.setEnabled(firstEpisode!=null);
            LinearLayout.LayoutParams fp=new LinearLayout.LayoutParams(-2,dp(38));fp.setMargins(showResume?dp(10):0,0,dp(10),0);
            actions.addView(first,fp);buttons.add(first);
        }
        TextView favorite=TvUi.button(activity,!favoriteKnown?"确认追剧状态":saved?"已追剧":"加入追剧",false,()->favorite(!saved));favorite.setTag("detail-favorite");favorite.setMinHeight(dp(38));favorite.setTextSize(14);favorite.setEnabled(!favoriteBusy);actions.addView(favorite,new LinearLayout.LayoutParams(-2,dp(38)));buttons.add(favorite);
        copy.addView(actions);focus.add(buttons);
        hero.addView(copy,new LinearLayout.LayoutParams(0,-2,1));body.addView(hero);
        renderMetrics();
        if(episodeFailed){
            LinearLayout retryRow=TvUi.row(activity);retryRow.setTag("detail-episodes-retry-row");retryRow.setPadding(0,dp(6),0,dp(4));
            TextView retry=TvUi.button(activity,"重试剧集",true,()->{loadCurrent(null);render();});
            retry.setTag("detail-episodes-retry");
            retryRow.addView(retry,new LinearLayout.LayoutParams(-2,dp(36)));
            body.addView(retryRow);
            focus.add(java.util.Collections.singletonList(retry));
        }
        renderSeasons(focus);
        TextView heading=TvUi.heading(activity,"选集"+(episodes.length()>0?" · "+episodes.length()+" 集":""),16);heading.setPadding(0,dp(8),0,dp(5));heading.setTag("detail-episodes-heading");body.addView(heading);
        final int columns=13;
        for(int from=0;from<episodes.length();from+=columns){LinearLayout row=TvUi.row(activity);row.setTag("detail-episode-row:"+(from/columns));List<View> cells=new ArrayList<>();for(int i=0;i<columns;i++){JSONObject episode=episodes.optJSONObject(from+i);if(episode==null)break;int number=episode.optInt("num",from+i+1);TextView button=TvUi.tab(activity,String.format(java.util.Locale.US,"%02d",number),record!=null&&record.episode==number,()->play(number,0));button.setTextSize(14);button.setPadding(0,0,0,0);button.setMinHeight(dp(34));button.setTag("detail-ep:"+number);button.setContentDescription("播放第 "+number+" 集");LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(0,dp(40),1);p.setMargins(0,0,i==columns-1?0:dp(6),dp(5));row.addView(button,p);cells.add(button);}for(int i=cells.size();i<columns;i++){LinearLayout.LayoutParams sp=new LinearLayout.LayoutParams(0,1,1);sp.setMargins(0,0,i==columns-1?0:dp(6),0);row.addView(new View(activity),sp);}body.addView(row);focus.add(cells);}
        renderDossier();
        TvFocus.linkRows(focus);
        View restored = tag == null ? null : body.findViewWithTag(tag);
        if (restored != null) restored.requestFocus();
        else if (missingResume && firstEpisode != null) {
            View firstSelection = body.findViewWithTag("detail-ep:" + firstEpisode.optInt("num", 1));
            if (firstSelection != null) firstSelection.requestFocus();
        } else if (episodeFailed) {
            View retry = body.findViewWithTag("detail-episodes-retry");
            if (retry != null) retry.requestFocus();
        } else if (episodes.length() > 0 && !buttons.isEmpty()) buttons.get(0).requestFocus();
    }
    private void renderMetrics(){
        List<String[]> metrics=new ArrayList<>();
        String score=series.scoreDisplay();
        if(!score.isEmpty()){
            String count=series.scoreCountDisplay();
            metrics.add(new String[]{score,count.isEmpty()?"评分":count});
        }
        String heat=series.detailHeatDisplay();
        if(!heat.isEmpty()) metrics.add(new String[]{heat,"红果热度值"});
        String follow=series.detailFollowDisplay();
        if(!follow.isEmpty()) metrics.add(new String[]{follow,"累计收藏量"});
        String comments=series.detailCommentDisplay();
        if(!comments.isEmpty()) metrics.add(new String[]{comments,"剧评"});
        if(!series.likeText.isEmpty()) metrics.add(new String[]{series.likeText,"累计点赞"});
        if(!series.expectText.isEmpty()) metrics.add(new String[]{series.expectText,"期待"});
        if(!series.reserveText.isEmpty()) metrics.add(new String[]{series.reserveText,"预约"});
        if(metrics.isEmpty())return;
        LinearLayout row=TvUi.row(activity);row.setTag("detail-metrics");row.setPadding(0,dp(8),0,dp(2));
        for(int i=0;i<metrics.size();i++){
            String[] metric=metrics.get(i);
            LinearLayout cell=TvUi.column(activity);
            cell.setBackground(TvFocus.round(activity,10,TvUi.SURFACE,TvUi.STROKE,1));
            cell.setGravity(Gravity.CENTER_VERTICAL);
            cell.setPadding(dp(12),dp(7),dp(12),dp(7));
            TextView value=TvUi.heading(activity,metric[0],16);
            if(i==0)value.setTextColor(TvUi.ACCENT);
            value.setMaxLines(1);value.setEllipsize(TextUtils.TruncateAt.END);cell.addView(value);
            TextView label=TvUi.text(activity,metric[1],11,TvUi.DIM);label.setSingleLine(true);label.setEllipsize(TextUtils.TruncateAt.END);label.setPadding(0,dp(2),0,0);cell.addView(label);
            LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(0,ViewGroup.LayoutParams.WRAP_CONTENT,1);
            p.setMargins(0,0,i==metrics.size()-1?0:dp(8),0);
            row.addView(cell,p);
        }
        body.addView(row);
    }
    private void renderDossier(){
        boolean hasTags=!series.status.isEmpty()||!join(series.tags,3).isEmpty();
        boolean hasCredits=!series.cast.isEmpty()||!series.producer.isEmpty()||!series.copyright.isEmpty();
        if(!hasTags&&!hasCredits)return;
        LinearLayout card=TvUi.column(activity);
        card.setBackground(TvFocus.round(activity,14,TvUi.BG_ELEVATED,TvUi.STROKE,1));
        card.setPadding(dp(16),dp(12),dp(16),dp(12));
        if(hasTags)renderTags(card);
        if(hasCredits)renderCredits(card);
        LinearLayout.LayoutParams params=new LinearLayout.LayoutParams(-1,-2);
        params.setMargins(0,dp(12),0,0);
        body.addView(card,params);
    }
    private void renderTags(LinearLayout container){
        String status=series.status;
        String tags=join(series.tags,3);
        if(status.isEmpty()&&tags.isEmpty())return;
        LinearLayout block=TvUi.column(activity);block.setTag("detail-info");block.setPadding(0,0,0,dp(4));
        block.addView(TvUi.heading(activity,"基本信息",14));
        List<String> basic=new ArrayList<>();
        if(!status.isEmpty())basic.add(status);
        if(series.episodeCount>0)basic.add("全 "+series.episodeCount+" 集");
        if(!series.category.isEmpty()&&!tags.contains(series.category))basic.add(series.category);
        if(!basic.isEmpty()){TextView line=TvUi.text(activity,join(basic,3),13,TvUi.DIM);line.setMaxLines(2);line.setEllipsize(TextUtils.TruncateAt.END);line.setPadding(0,dp(4),0,0);block.addView(line);}
        if(!tags.isEmpty()){
            TextView line=TvUi.text(activity,tags,13,TvUi.ACCENT);line.setTag("detail-tags");line.setMaxLines(2);line.setEllipsize(TextUtils.TruncateAt.END);line.setPadding(0,dp(5),0,0);block.addView(line);
        }
        container.addView(block);
    }
    private void renderCredits(LinearLayout container){
        if(series.cast.isEmpty()&&series.producer.isEmpty()&&series.copyright.isEmpty())return;
        LinearLayout block=TvUi.column(activity);block.setTag("detail-credits");block.setPadding(0,dp(6),0,dp(2));
        if(!series.cast.isEmpty()){
            java.util.LinkedHashMap<String,List<String>> groups=new java.util.LinkedHashMap<>();
            for(Api.Series.Cast member:series.cast){
                if(member.name.isEmpty())continue;
                String role=member.type;
                if(!role.contains("主演")&&!role.contains("配角")&&!role.contains("出演")&&!role.contains("参演")
                        &&!role.contains("客串")&&!role.contains("配音")&&!role.contains("导演")
                        &&!role.contains("编剧")&&!role.contains("出品"))role="演员";
                String label=member.name+(member.role.isEmpty()||member.role.equals(member.name)?"":"（"+member.role+"）");
                List<String> names=groups.get(role);if(names==null){names=new ArrayList<>();groups.put(role,names);}if(!names.contains(label))names.add(label);
            }
            for(java.util.Map.Entry<String,List<String>> entry:groups.entrySet()){
                TextView line=TvUi.text(activity,entry.getKey()+"："+join(entry.getValue(),6),13,TvUi.DIM);
                line.setTag("detail-cast");line.setMaxLines(2);line.setEllipsize(android.text.TextUtils.TruncateAt.END);line.setPadding(0,dp(3),0,0);block.addView(line);
            }
        }
        if(!series.producer.isEmpty()){
            TextView line=TvUi.text(activity,"出品方："+series.producer,13,TvUi.DIM);line.setTag("detail-producer");line.setMaxLines(2);line.setEllipsize(android.text.TextUtils.TruncateAt.END);line.setPadding(0,dp(3),0,0);block.addView(line);
        }else if(!series.copyright.isEmpty()){
            TextView line=TvUi.text(activity,"版权方："+series.copyright,13,TvUi.DIM);line.setTag("detail-copyright");line.setMaxLines(2);line.setEllipsize(android.text.TextUtils.TruncateAt.END);line.setPadding(0,dp(3),0,0);block.addView(line);
        }
        container.addView(block);
    }
    private static String join(List<String> values,int limit){StringBuilder builder=new StringBuilder();for(int i=0;i<values.size()&&i<limit;i++){String value=values.get(i);if(value==null||value.isEmpty())continue;if(builder.length()>0)builder.append(" · ");builder.append(value);}return builder.toString();}
    private void renderSeasons(List<List<View>> focus){
        List<SeasonRepository.Season> items=SeasonPresentation.visibleSeasons(overview,series.seriesId);
        boolean ambiguous=overview!=null&&"ambiguous".equals(overview.status);
        if(!seasonsLoading&&seasonError.isEmpty()&&(overview==null||SeasonPresentation.hideSeasonSection(overview,items)&&!ambiguous))return;
        String seasonLabel=overview!=null&&!overview.complete?"已找到 "+items.size()+" 季":"全部季";
        LinearLayout header=TvUi.row(activity);header.setTag("detail-seasons-header");header.setPadding(0,dp(8),0,dp(4));
        TextView label=TvUi.heading(activity,seasonLabel,16);label.setTag("detail-seasons-heading");header.addView(label);
        if(overview!=null&&!overview.complete&&seasonError.isEmpty()){
            TextView note=TvUi.text(activity,"其他季尚未确认，可刷新继续查找。",12,TvUi.DIM);note.setSingleLine(true);note.setEllipsize(android.text.TextUtils.TruncateAt.END);note.setPadding(dp(10),0,dp(8),0);header.addView(note,new LinearLayout.LayoutParams(0,-2,1));
            TextView retry=compactButton(seasonsLoading?"查询中…":"刷新季信息",()->{loadOverview(true,generation,series.seriesId);render();});retry.setTag("detail-seasons-retry");retry.setEnabled(!seasonsLoading);header.addView(retry,new LinearLayout.LayoutParams(-2,dp(34)));focus.add(java.util.Collections.singletonList(retry));
        }
        if(!seasonError.isEmpty()){
            TextView error=TvUi.text(activity,seasonError,12,TvUi.DIM);error.setSingleLine(true);error.setEllipsize(android.text.TextUtils.TruncateAt.END);error.setPadding(dp(10),0,dp(8),0);header.addView(error,new LinearLayout.LayoutParams(0,-2,1));
            TextView retry=compactButton("重试季信息",()->{loadOverview(true,generation,series.seriesId);render();});retry.setTag("detail-seasons-retry");header.addView(retry,new LinearLayout.LayoutParams(-2,dp(34)));focus.add(java.util.Collections.singletonList(retry));
        }else if(overview!=null&&"ambiguous".equals(overview.status)){
            TextView note=TvUi.text(activity,"存在不同版本，暂未合并为同一季列表。",12,TvUi.DIM);note.setSingleLine(true);note.setEllipsize(android.text.TextUtils.TruncateAt.END);note.setPadding(dp(10),0,0,0);header.addView(note,new LinearLayout.LayoutParams(0,-2,1));
        }else if(overview==null){
            TextView waiting=TvUi.text(activity,"正在查找其他季及各季集数…",12,TvUi.DIM);waiting.setSingleLine(true);waiting.setEllipsize(android.text.TextUtils.TruncateAt.END);waiting.setPadding(dp(10),0,0,0);header.addView(waiting,new LinearLayout.LayoutParams(0,-2,1));
        }
        body.addView(header);
        if(!seasonError.isEmpty()||overview==null||ambiguous)return;
        if(items.isEmpty()||SeasonPresentation.hideSeasonSection(overview,items))return;
        android.widget.HorizontalScrollView seasonScroll=new android.widget.HorizontalScrollView(activity);
        seasonScroll.setTag("detail-seasons-row");seasonScroll.setFocusable(false);seasonScroll.setHorizontalScrollBarEnabled(false);seasonScroll.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);seasonScroll.setClipToPadding(false);seasonScroll.setClipChildren(false);
        LinearLayout seasonRow=TvUi.row(activity);List<View> cells=new ArrayList<>();
        for(int i=0;i<items.size();i++){
            SeasonRepository.Season season=items.get(i);boolean selected=season.series.seriesId.equals(series.seriesId);
            String text=SeasonPresentation.detailCardText(season,selected);
            TextView card=TvUi.tab(activity,text,selected,()->selectSeason(season.series));card.setTag("detail-season:"+season.series.seriesId);card.setContentDescription(SeasonPresentation.detailDescription(season,selected));card.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);card.setPadding(dp(10),dp(4),dp(10),dp(4));card.setTextSize(13);card.setMaxLines(2);card.setEllipsize(android.text.TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams params=new LinearLayout.LayoutParams(dp(236),dp(56));params.setMargins(0,0,dp(8),0);seasonRow.addView(card,params);cells.add(card);
        }
        seasonScroll.addView(seasonRow,new android.widget.FrameLayout.LayoutParams(-2,-2));body.addView(seasonScroll,new LinearLayout.LayoutParams(-1,-2));focus.add(cells);
    }
    private TextView compactButton(String text,Runnable action){TextView button=TvUi.button(activity,text,false,action);button.setTextSize(12);button.setPadding(dp(10),0,dp(10),0);button.setMinHeight(dp(34));return button;}
    static String episodeStatusText(boolean failed, boolean missingResume, int episodeCount) {
        if (failed) return "剧集暂时加载失败，请稍后重试。";
        if (episodeCount == 0) return missingResume ? "上次观看的集数暂不可播放，暂无其他可选集数。" : "暂无可播放的剧集。";
        return missingResume ? "上次观看的集数暂不可播放，请重新选集。" : "选择任意一集，或切换其他季继续看。";
    }
    private void favorite(boolean enabled){
        if(!Account.load(activity).loggedIn()){status.setText("登录后可以追剧，观看记录仍会保存在本机。");return;}
        if(favoriteBusy)return;final int request=generation;final String sid=series.seriesId;
        if(!favoriteKnown){favoriteBusy=true;status.setText("正在确认追剧状态…");library.loadFavorite(series,result->{if(!active(request,sid))return;favoriteBusy=false;favoriteKnown=result.known;saved=result.enabled;status.setText(result.ok()?"追剧状态已确认":result.error);render();});return;}
        favoriteBusy=true;render();status.setText("正在更新追剧…");
        library.favorite(series,enabled,result->{if(!active(request,sid))return;favoriteBusy=false;favoriteKnown=result.known;if(result.known)saved=result.enabled;status.setText(result.ok()?(result.enabled?"已加入追剧":"已取消追剧"):result.error);render();});
    }
    private void play(int episode,long position){
        Intent intent = SeriesEpisodes.playback(activity, series, episodes, episode, position);
        if(intent==null){status.setText("这一集暂时不可播放，请重新选集。");return;}
        dialog.dismiss();activity.startActivity(intent);
    }
    private int dp(int value){return TvUi.dp(activity,value);}
}
