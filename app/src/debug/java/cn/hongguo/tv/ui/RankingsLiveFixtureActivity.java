package cn.hongguo.tv.ui;

import android.os.Bundle;
import cn.hongguo.tv.account.Account;
import cn.hongguo.tv.api.Api;
import java.util.ArrayList;
import java.util.List;

/** Records the same real response delivered to the production rankings view. */
public final class RankingsLiveFixtureActivity extends RankingsActivity {
    public volatile List<Api.Series> returned;
    public volatile boolean finished;

    @Override protected void onCreate(Bundle saved) {
        if (!getPackageName().endsWith(".qa") || Account.load(this).loggedIn())
            throw new IllegalStateException("实时排行榜验收仅限未登录的独立 QA 包");
        super.onCreate(saved);
    }

    @Override protected RankSource openRankSource(String category, String board,
                                                  String panel, String background) throws Exception {
        final RankSource inner = super.openRankSource(category, board, panel, background);
        return new RankSource() {
            @Override public List<Api.Series> next(int limit) throws Exception {
                return inner.next(limit);
            }
            @Override public boolean done() { return inner.done(); }
        };
    }

    @Override protected void onRankRowsChanged(boolean complete) {
        returned = currentRows();
        finished = complete;
    }
}
