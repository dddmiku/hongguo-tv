package cn.hongguo.tv.ui;

import android.content.Context;
import android.graphics.Color;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import cn.hongguo.tv.api.Api;
import cn.hongguo.tv.cache.WatchBadge;
import cn.hongguo.tv.cache.WatchBadges;

/**
 * TV card badge layout (aligned with desktop 1.5.40, adapted for the remote):
 * - poster top-right: "看到第 N 季" only for multi-season works with a watched season;
 * - poster bottom-left: "已看完" only when the work is finished;
 * - poster bottom edge: progress bar (2dp);
 * - progress text "第 N 集/共 M 集" goes on the card's own meta line under the title
 *   because TV cards are much narrower than desktop posters.
 */
final class WatchBadgeView {
    private WatchBadgeView() { }

    static FrameLayout poster(Context context, Api.Series series, int widthDp, int heightDp,
                              WatchBadge badge) {
        FrameLayout box = new FrameLayout(context);
        box.setClipChildren(false);
        box.setClipToPadding(false);
        int width = TvFocus.dp(context, widthDp), height = TvFocus.dp(context, heightDp);
        ImageView image = TvUi.poster(context, series.cover, widthDp, heightDp);
        box.addView(image, new FrameLayout.LayoutParams(width, height));
        decorate(box, context, badge, widthDp, heightDp);
        return box;
    }

    static void decorate(FrameLayout box, Context context, WatchBadge badge, int widthDp, int heightDp) {
        if (box == null || context == null || badge == null) return;
        int chipSize = widthDp >= 100 ? 10 : 8;
        int inset = widthDp >= 100 ? 4 : 2;
        String season = WatchBadges.seasonText(badge);
        if (!season.isEmpty()) {
            TextView chip = chip(context, season, 0xFFFFFFFF, 0xE6131F30, chipSize);
            chip.setMaxWidth(TvFocus.dp(context, Math.max(30, widthDp - inset * 2)));
            chip.setTag("watch-season");
            FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT,
                    Gravity.TOP | Gravity.END);
            params.setMargins(0, TvFocus.dp(context, inset), TvFocus.dp(context, inset), 0);
            box.addView(chip, params);
        }
        String state = WatchBadges.posterStateText(badge);
        if (!state.isEmpty()) {
            TextView chip = chip(context, state, 0xFF0A111D, 0xF5ECC98E, chipSize);
            chip.setMaxWidth(TvFocus.dp(context, Math.max(30, widthDp - inset * 2)));
            chip.setTag("watch-state");
            FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT,
                    Gravity.BOTTOM | Gravity.START);
            params.setMargins(TvFocus.dp(context, inset), 0, 0, TvFocus.dp(context, inset + 2));
            box.addView(chip, params);
        }
        int percent = WatchBadges.percent(badge);
        if (percent > 0) {
            LinearLayout bar = new LinearLayout(context);
            bar.setTag("watch-bar");
            bar.setOrientation(LinearLayout.HORIZONTAL);
            bar.setBackgroundColor(0x88000000);
            View fill = new View(context);
            fill.setBackgroundColor(TvUi.ACCENT);
            bar.addView(fill, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, percent));
            View rest = new View(context);
            bar.addView(rest, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 100 - percent));
            FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, TvFocus.dp(context, widthDp >= 100 ? 3 : 2), Gravity.BOTTOM);
            box.addView(bar, params);
        }
    }

    private static TextView chip(Context context, String text, int textColor, int background, int size) {
        TextView view = TvUi.text(context, text, size, textColor);
        view.setSingleLine(true);
        view.setEllipsize(TextUtils.TruncateAt.END);
        view.setBackground(TvFocus.round(context, 4, background, 0, 0));
        view.setPadding(TvFocus.dp(context, 4), TvFocus.dp(context, 1),
                TvFocus.dp(context, 4), TvFocus.dp(context, 1));
        return view;
    }
}
