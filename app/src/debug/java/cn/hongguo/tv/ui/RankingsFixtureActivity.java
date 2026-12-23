package cn.hongguo.tv.ui;

import android.os.Bundle;
import cn.hongguo.tv.account.Account;
import cn.hongguo.tv.api.Api;
import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** Isolated data for board switching, request races and remote focus. */
public final class RankingsFixtureActivity extends RankingsActivity {
    public final List<String> requests = new CopyOnWriteArrayList<>();
    public final CountDownLatch slowStarted = new CountDownLatch(1);
    public final CountDownLatch releaseSlow = new CountDownLatch(1);
    public final CountDownLatch slowFinished = new CountDownLatch(1);
    public final AtomicInteger newAttempts = new AtomicInteger();
    public volatile boolean slowNew, failSlow, failNewOnce, emptyNew;

    @Override protected void onCreate(Bundle saved) {
        if (!getPackageName().endsWith(".qa") || Account.load(this).loggedIn())
            throw new IllegalStateException("排行榜夹具仅限未登录的独立 QA 包");
        super.onCreate(saved);
    }

    @Override protected RankSource openRankSource(String category, String board,
                                                  String panel, String background) throws Exception {
        requests.add(category + "/" + board);
        if ("new".equals(board)) {
            int attempt = newAttempts.incrementAndGet();
            if (slowNew) {
                slowStarted.countDown();
                try {
                    if (!releaseSlow.await(10, TimeUnit.SECONDS)) throw new IOException("受控等待超时");
                    if (failSlow) throw new IOException("旧榜单的受控错误");
                    return listRankSource(result("旧榜单结果"));
                } finally { slowFinished.countDown(); }
            }
            if (failNewOnce && attempt == 1) throw new IOException("受控加载失败");
            if (emptyNew) return listRankSource(Collections.emptyList());
        }
        return listRankSource(result(category + "/" + board));
    }

    private List<Api.Series> result(String title) {
        java.util.ArrayList<Api.Series> result = new java.util.ArrayList<>();
        int count = Math.max(1, Math.min(99, getIntent().getIntExtra("fixture_count", 1)));
        for (int i = 0; i < count; i++) {
        Api.Series series = new Api.Series();
        series.seriesId = new java.math.BigInteger("9913377000000000081").add(java.math.BigInteger.valueOf(i)).toString();
        series.title = title + (count > 1 ? " 长标题验证：更新到最新一季" : "");
        series.episodeCount = 12;
        series.rank = i + 1;
        series.category = "漫剧 · 更新至第11季 · 玄幻";
        series.hot = "983万推荐";
        series.recommendText = "983万推荐";
        series.heatText = "4373万热度";
        series.likeText = "387.2万点赞";
        series.favoriteText = "566.9万收藏";
        series.score = "8.8";
        series.actors.add("方洛");
        series.actors.add("楚涵雅");
        series.tags.add("玄幻");
        series.tags.add("逆袭");
        result.add(series);
        }
        return result;
    }
}
