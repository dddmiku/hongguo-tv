package cn.hongguo.tv.ui;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.util.TypedValue;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.HorizontalScrollView;
import android.widget.ScrollView;

/**
 * TV 焦点样式。
 *
 * 为什么这是 TV 应用的头等大事：
 *   电视只有遥控器，没有触摸、没有鼠标悬停。用户完全靠「焦点框在哪」
 *   判断「按确定会打开什么」。没有焦点态 = 应用不可用 —— 不是体验问题，
 *   是功能问题。
 *
 * 规范要点（Android TV 设计指南）：
 *   1. 焦点态必须显著：描边 + 提亮 + 抬层级，三者至少用两个。
 *      纯换色在低端电视的色域下几乎看不出来。
 *   2. 焦点态**不能改变卡片尺寸**。原实现用 scaleX/scaleY(1.05) 实现「放大」，
 *      代价是聚焦卡比同排其他卡大一圈 —— 用户看到的是「有些剧图大小不一」，
 *      而不是「这一张被选中了」。位移还会让卡片超出父容器边界，
 *      底部的描边被裁掉（实测白框只有左/上/右三边，底边 0px），
 *      看起来像渲染坏了。
 *   3. 常态要有可识别性：用户得知道「这里可以按」，所以常态也要有
 *      轻微边框或背景，不能和背景糊在一起。
 */
final class TvFocus {

    /** 品牌红。 */
    static final int ACCENT = 0xFFECC98E;
    /** 高亮聚焦金框。 */
    static final int ACCENT_BRIGHT = 0xFFFFE7BA;
    /** 卡片/条目常态背景。 */
    static final int SURFACE = 0xFF162338;
    /** 焦点态背景。 */
    static final int FOCUSED = 0xFF263954;
    /** 页面底色（比卡片更暗，形成层次）。 */
    static final int BG = 0xFF0A111D;
    /** 主文字。 */
    static final int TEXT = 0xFFF5F5F5;
    /** 次要文字。 */
    static final int TEXT_DIM = 0xFFA8B5C6;
    /** 三级文字（分区标题、说明）。 */
    static final int TEXT_FAINT = 0xFF8293AA;

    private TvFocus() {
    }

    /**
     * 给一个卡片类 View 套上焦点样式：焦点时品牌红描边 + 背景提亮 + 抬层级。
     *
     * 不做缩放。电视上焦点必须极显著，但「显著」不等于「变大」：
     *   · 放大 5% 会让聚焦卡比同排其他卡大一圈，看起来像封面尺寸不一致；
     *   · 放大后的卡片会压住相邻卡片的边缘，横向滚动时还会被父容器裁掉描边
     *     （实测底边描边整条丢失，只剩左/上/右三面白框）。
     * 改用 2dp 品牌红描边 + 背景提亮 + elevation，四边完整、尺寸不变。
     *
     * @param radiusDp 圆角
     */
    static void applyCard(View v, Context ctx, int radiusDp) {
        v.setFocusable(true);
        v.setFocusableInTouchMode(true);
        v.setClickable(true);
        v.setBackground(stateBg(ctx, radiusDp, SURFACE, FOCUSED, 0xFF2A3C56, ACCENT_BRIGHT));
        // 焦点时只抬层级（让阴影盖住相邻卡片），不改 scale。
        // 3dp 的轻微上浮足够让卡片「跳出来」，且不会改变占位尺寸。
        v.setOnFocusChangeListener((view, has) -> {
            view.animate()
                    .translationZ(has ? dp(ctx, 4) : 0)
                    .setDuration(120)
                    .start();
            view.setElevation(has ? dp(ctx, 12) : 0);
            if (has) {
                scrollIntoView(view);
            }
        });
        // 描边 2dp 画在视图内部（GradientDrawable.setStroke 向内），
        // 不需要越界，理论上不会被裁。但父链若 clipToPadding=true，
        // elevation 阴影仍会被切，保持不裁剪。
        disableClipping(v);
        enableSingleTapActivation(v);
    }

    /**
     * 电视遥控器焦点居中滚动：
     * 当卡片在 HorizontalScrollView 或 ScrollView 内获焦时，自动平滑滚入舒适可见区，
     * 避免卡片紧贴屏幕边缘或半截被裁，同时不影响垂直页面的正常导航。
     */
    static void scrollIntoView(View view) {
        if (view == null) return;
        view.post(() -> {
            if (!view.isFocused() || !view.isAttachedToWindow()) return;
            ViewParent p = view.getParent();
            int guard = 0;
            while (p instanceof ViewGroup && guard++ < 8) {
                if (p instanceof HorizontalScrollView) {
                    HorizontalScrollView hsv = (HorizontalScrollView) p;
                    int vw = hsv.getWidth();
                    if (vw > 0) {
                        int left = relativeLeft(view, hsv);
                        int target = left + view.getWidth() / 2 - vw / 2;
                        int maxScroll = hsv.getChildCount() > 0
                                ? Math.max(0, hsv.getChildAt(0).getWidth() - vw) : 0;
                        hsv.smoothScrollTo(Math.max(0, Math.min(target, maxScroll)), 0);
                    }
                } else if (p instanceof ScrollView) {
                    ScrollView sv = (ScrollView) p;
                    int vh = sv.getHeight();
                    if (vh > 0) {
                        int top = relativeTop(view, sv);
                        int bottom = top + view.getHeight();
                        int cur = sv.getScrollY();
                        int margin = dp(view.getContext(), 28);
                        if (top < cur + margin) {
                            sv.smoothScrollTo(0, Math.max(0, top - margin));
                        } else if (bottom > cur + vh - margin) {
                            int maxScroll = sv.getChildCount() > 0
                                    ? Math.max(0, sv.getChildAt(0).getHeight() - vh) : 0;
                            sv.smoothScrollTo(0, Math.min(maxScroll, bottom - vh + margin));
                        }
                    }
                    break;
                }
                p = p.getParent();
            }
        });
    }

    private static int relativeLeft(View view, ViewGroup ancestor) {
        int left = view.getLeft();
        ViewParent parent = view.getParent();
        while (parent instanceof View && parent != ancestor) {
            left += ((View) parent).getLeft();
            parent = parent.getParent();
        }
        return left;
    }

    private static int relativeTop(View view, ViewGroup ancestor) {
        int top = view.getTop();
        ViewParent parent = view.getParent();
        while (parent instanceof View && parent != ancestor) {
            top += ((View) parent).getTop();
            parent = parent.getParent();
        }
        return top;
    }

    /**
     * In touch mode a focusableInTouchMode View consumes the first tap just to
     * acquire focus. That is useful for remote focus behavior, but on a phone
     * it makes every control look dead until a second tap. Let the normal
     * down/focus path run, then activate the newly focused control once on up.
     * Already-focused controls keep the standard click path untouched.
     */
    static void enableSingleTapActivation(final View view) {
        if (view == null) return;
        final int touchSlop = ViewConfiguration.get(view.getContext()).getScaledTouchSlop();
        final float touchSlopSquared = (float) touchSlop * touchSlop;
        view.setOnTouchListener(new View.OnTouchListener() {
            private float downX;
            private float downY;
            private boolean activateOnUp;
            private boolean firstTapGesture;

            @Override public boolean onTouch(View v, MotionEvent event) {
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downX = event.getRawX();
                        downY = event.getRawY();
                        activateOnUp = v.isEnabled() && v.isClickable()
                                && v.isFocusableInTouchMode() && !v.isFocused()
                                && event.getPointerCount() == 1;
                        firstTapGesture = activateOnUp;
                        return false;
                    case MotionEvent.ACTION_POINTER_DOWN:
                        if (activateOnUp) cancelPending(v);
                        return false;
                    case MotionEvent.ACTION_MOVE:
                        if (activateOnUp && (event.getPointerCount() != 1
                                || distanceSquared(event) > touchSlopSquared)) {
                            cancelPending(v);
                        }
                        return false;
                    case MotionEvent.ACTION_CANCEL:
                        activateOnUp = false;
                        firstTapGesture = false;
                        return false;
                    case MotionEvent.ACTION_UP:
                        boolean activate = activateOnUp
                                && event.getPointerCount() == 1
                                && distanceSquared(event) <= touchSlopSquared
                                && inside(v, event)
                                && v.isEnabled() && v.isClickable();
                        activateOnUp = false;
                        boolean consume = firstTapGesture;
                        firstTapGesture = false;
                        if (activate) {
                            if (!v.isFocused()) v.requestFocusFromTouch();
                            v.setPressed(false);
                            v.cancelLongPress();
                            v.performClick();
                        }
                        // Once the bridge owned an unfocused first tap, keep
                        // the matching up event from falling through to a
                        // second click path.
                        return consume;
                    default:
                        return false;
                }
            }

            private float distanceSquared(MotionEvent event) {
                float dx = event.getRawX() - downX;
                float dy = event.getRawY() - downY;
                return dx * dx + dy * dy;
            }

            private boolean inside(View v, MotionEvent event) {
                float x = event.getX();
                float y = event.getY();
                return x >= 0 && y >= 0 && x <= v.getWidth() && y <= v.getHeight();
            }

            private void cancelPending(View v) {
                activateOnUp = false;
                v.setPressed(false);
                v.cancelLongPress();
            }
        });
    }

    /**
     * 关闭 View 及其父链的裁剪。
     *
     * 卡片放大后会超出自身边界，如果祖先容器 clipChildren=true，
     * 超出的描边/阴影会被切掉，看起来像「凭空多出一条白边」。
     * 一路往上关掉裁剪，直到遇到 DecorView。
     */
    private static void disableClipping(View v) {
        ViewParent p = v.getParent();
        int guard = 0;
        while (p instanceof ViewGroup && guard++ < 8) {
            ViewGroup g = (ViewGroup) p;
            g.setClipChildren(false);
            g.setClipToPadding(false);
            p = g.getParent();
        }
    }

    /**
     * 给导航条目套焦点样式：背景提亮 + 品牌红描边（由调用方的背景负责）。
     *
     * 不做位移动画。原实现是「焦点时右移 6dp」——那套是为左侧竖排
     * 导航设计的（竖条在屏幕边缘，横向位移不越界）。现在导航条在顶部
     * 横排，横向位移会把相邻项顶开、还会和自动滚动打架。
     * 焦点态完全交给背景色 + 描边表达，足够了。
     */
    static void applyRailItem(View v, Context ctx) {
        v.setFocusable(true);
        v.setClickable(true);
    }

    /**
     * 生成四态背景：常态 / 焦点 / 按下 / 选中。
     *
     * @param normalColor 常态填充
     * @param focusColor  焦点填充
     * @param normalStroke 常态描边
     * @param focusStroke  焦点描边
     */
    static StateListDrawable stateBg(Context ctx, int radiusDp, int normalColor,
                                     int focusColor, int normalStroke, int focusStroke) {
        StateListDrawable d = new StateListDrawable();
        // 顺序重要：先匹配更具体的状态
        d.addState(new int[]{android.R.attr.state_focused},
                round(ctx, radiusDp, focusColor, focusStroke, 2));
        d.addState(new int[]{android.R.attr.state_pressed},
                round(ctx, radiusDp, focusColor, focusStroke, 2));
        d.addState(new int[]{}, round(ctx, radiusDp, normalColor, normalStroke, 1));
        return d;
    }

    /** 导航条目专用：焦点时左侧红条。 */
    static StateListDrawable railBg(Context ctx, int radiusDp) {
        StateListDrawable d = new StateListDrawable();
        d.addState(new int[]{android.R.attr.state_focused},
                round(ctx, radiusDp, 0xFF331A1A, ACCENT, 2));
        d.addState(new int[]{android.R.attr.state_selected},
                round(ctx, radiusDp, 0xFF2C1414, ACCENT, 2));
        d.addState(new int[]{}, round(ctx, radiusDp, 0x00000000, 0x00000000, 0));
        return d;
    }

    /** 圆角矩形，可带描边。 */
    static GradientDrawable round(Context ctx, int radiusDp, int fill,
                                  int stroke, int strokeDp) {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.RECTANGLE);
        g.setCornerRadius(dp(ctx, radiusDp));
        g.setColor(fill);
        if (strokeDp > 0 && stroke != 0) {
            g.setStroke(dp(ctx, strokeDp), stroke);
        }
        return g;
    }

    static int dp(Context ctx, int v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                ctx.getResources().getDisplayMetrics());
    }

    /**
     * 建立「左右在行内走、上下跨行」的焦点图。
     *
     * 为什么要手写而不是靠系统默认：
     *   系统默认的方向键搜索是「按几何位置找最近的 focusable」，
     *   在横向滚动行里会出问题 —— 上一行滚到一半时，按「下」可能落到
     *   同一行更右边的卡片，而不是下一行。电视上这是最影响手感的缺陷。
     *   显式设 nextFocusDown/Up 让它按「行」跳转。
     *
     * @param rows 每一行的卡片列表（按显示顺序）
     */
    static void linkRows(java.util.List<java.util.List<View>> rows) {
        for (int r = 0; r < rows.size(); r++) {
            java.util.List<View> row = rows.get(r);
            java.util.List<View> up = r > 0 ? rows.get(r - 1) : null;
            java.util.List<View> down = r + 1 < rows.size() ? rows.get(r + 1) : null;
            for (int i = 0; i < row.size(); i++) {
                View v = row.get(i);
                // 行内左右
                if (i > 0) {
                    v.setNextFocusLeftId(row.get(i - 1).getId());
                } else v.setNextFocusLeftId(v.getId());
                if (i + 1 < row.size()) {
                    v.setNextFocusRightId(row.get(i + 1).getId());
                } else v.setNextFocusRightId(v.getId());
                // 跨行上下：优先同列，列数不够就退到该行最后一个
                if (up != null && !up.isEmpty()) {
                    v.setNextFocusUpId(up.get(Math.min(i, up.size() - 1)).getId());
                }
                if (down != null && !down.isEmpty()) {
                    v.setNextFocusDownId(down.get(Math.min(i, down.size() - 1)).getId());
                }
            }
        }
    }

    /** 确保 View 有 id（nextFocus 需要）。 */
    static void ensureId(View v, int id) {
        if (v.getId() == View.NO_ID) {
            v.setId(id);
        }
    }
}
