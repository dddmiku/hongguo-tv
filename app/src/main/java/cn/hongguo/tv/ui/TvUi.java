package cn.hongguo.tv.ui;

import android.app.Activity;
import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.text.TextUtils;

/**
 * 客厅大屏统一设计系统（10-foot TV UI 2.0）。
 *
 * 视觉规范：
 *   - 暗场影院渐变底色，降低客厅观影时的视觉疲劳；
 *   - 暖金高光主强调色 + 清晰 2dp 聚焦金框 + 层级阴影，3 米外焦点一眼可见；
 *   - 全页面统一安全边距（48dp）与组件圆角/字号阶梯。
 */
final class TvUi {
    static final int BG = 0xFF0A111D;
    static final int BG_ELEVATED = 0xFF111C2E;
    static final int SURFACE = 0xFF162338;
    static final int SURFACE_SOFT = 0xCC162338;
    static final int STROKE = 0xFF2B3D57;
    static final int TEXT = 0xFFF4F3EE;
    static final int DIM = 0xFFA6B4C8;
    static final int FAINT = 0xFF7B8CA4;
    static final int ACCENT = 0xFFECC98E;
    static final int ACCENT_BRIGHT = 0xFFFFE7BA;
    static final int ACCENT_SOFT = 0x2EECC98E;

    private TvUi(){ }
    static int dp(Context c,int value){return TvFocus.dp(c,value);}
    static TextView text(Context c,String value,int size,int color){TextView t=new TextView(c);t.setText(value);t.setTextSize(size);t.setTextColor(color);t.setFontFeatureSettings("tnum");t.setIncludeFontPadding(false);return t;}
    static TextView heading(Context c,String value,int size){TextView t=text(c,value,size,TEXT);t.setTypeface(Typeface.DEFAULT,Typeface.BOLD);return t;}
    static LinearLayout column(Context c){LinearLayout l=new LinearLayout(c);l.setOrientation(LinearLayout.VERTICAL);return l;}
    static LinearLayout row(Context c){LinearLayout l=new LinearLayout(c);l.setOrientation(LinearLayout.HORIZONTAL);l.setGravity(Gravity.CENTER_VERTICAL);l.setClipToPadding(false);l.setClipChildren(false);return l;}
    static TextView button(Context c,String value,boolean primary,Runnable action){
        TextView t=text(c,value,15,primary?BG:TEXT);
        if(primary)t.setTypeface(Typeface.DEFAULT,Typeface.BOLD);
        t.setGravity(Gravity.CENTER);t.setPadding(dp(c,18),0,dp(c,18),0);t.setId(View.generateViewId());t.setFocusable(true);t.setClickable(true);t.setMinHeight(dp(c,44));
        t.setFocusableInTouchMode(true);
        t.setBackground(TvFocus.stateBg(c,12,primary?ACCENT:SURFACE,primary?0xFFFCE6BE:0xFF283B56,primary?ACCENT:STROKE,ACCENT_BRIGHT));
        t.setOnClickListener(v->action.run());t.setContentDescription(value);
        TvFocus.enableSingleTapActivation(t);return t;
    }
    /** 为需要保留 android.widget.Button 类型的控件套用统一 TV 大屏按钮外观。 */
    static void styleButton(Button b, Context c, boolean primary){
        b.setAllCaps(false);
        b.setTextSize(15);
        b.setTextColor(primary ? BG : TEXT);
        if (primary) b.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        b.setGravity(Gravity.CENTER);
        b.setIncludeFontPadding(false);
        b.setPadding(dp(c, 18), 0, dp(c, 18), 0);
        b.setMinHeight(dp(c, 44));
        b.setMinimumHeight(dp(c, 44));
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setFocusable(true);
        b.setFocusableInTouchMode(true);
        b.setClickable(true);
        b.setStateListAnimator(null);
        b.setBackground(TvFocus.stateBg(c, 12, primary ? ACCENT : SURFACE,
                primary ? 0xFFFCE6BE : 0xFF283B56, primary ? ACCENT : STROKE, ACCENT_BRIGHT));
        TvFocus.enableSingleTapActivation(b);
    }
    static TextView tab(Context c,String value,boolean selected,Runnable action){
        TextView t=button(c,value,false,action);t.setSelected(selected);t.setTextColor(selected?ACCENT:DIM);
        if(selected)t.setTypeface(Typeface.DEFAULT,Typeface.BOLD);
        android.graphics.drawable.StateListDrawable bg=new android.graphics.drawable.StateListDrawable();
        bg.addState(new int[]{android.R.attr.state_focused},TvFocus.round(c,12,0xFF2B3E5A,ACCENT_BRIGHT,2));
        bg.addState(new int[]{android.R.attr.state_selected},TvFocus.round(c,12,0xFF203048,ACCENT,1));
        bg.addState(new int[]{},TvFocus.round(c,12,0x00000000,0,0));t.setBackground(bg);return t;
    }
    /** 轻量化信息胶囊（用于题材、热度、主推标签等只读信息）。 */
    static TextView pill(Context c, String value, int textColor, int fillColor, int strokeColor) {
        TextView t = text(c, value, 11, textColor);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        t.setPadding(dp(c, 8), dp(c, 3), dp(c, 8), dp(c, 3));
        t.setBackground(TvFocus.round(c, 999, fillColor, strokeColor, strokeColor == 0 ? 0 : 1));
        return t;
    }
    static ImageView poster(Context c,String url,int width,int height){ImageView v=new ImageView(c);v.setScaleType(ImageView.ScaleType.CENTER_CROP);v.setBackground(TvFocus.round(c,10,0xFF213046,0,0));v.setClipToOutline(true);v.setLayoutParams(new LinearLayout.LayoutParams(dp(c,width),dp(c,height)));ImageLoader.load(v,url);return v;}
    static LinearLayout header(Activity a,String title){
        LinearLayout row=row(a);TextView back=button(a,"‹  返回",false,a::finish);row.addView(back,new LinearLayout.LayoutParams(dp(a,96),dp(a,44)));
        TextView name=heading(a,title,26);name.setPadding(dp(a,22),0,0,0);row.addView(name,new LinearLayout.LayoutParams(0,dp(a,48),1));name.setGravity(Gravity.CENTER_VERTICAL);return row;
    }
    /** 全屏暗场客厅渐变背景。 */
    static GradientDrawable screenBackdrop() {
        return new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{0xFF121E33, 0xFF0C1525, 0xFF080E19});
    }
    /** 焦点舞台 / 强调容器的暖金微光深海渐变背景。 */
    static GradientDrawable backdrop(){return new GradientDrawable(GradientDrawable.Orientation.TL_BR,new int[]{0xFF243652,0xFF16243A,0xFF0F1828});}
    static String time(long milliseconds){long seconds=Math.max(0,milliseconds/1000);return String.format(java.util.Locale.US,"%d:%02d",seconds/60,seconds%60);}
    static void margins(View view,Context c,int left,int top,int right,int bottom){LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,ViewGroup.LayoutParams.WRAP_CONTENT);p.setMargins(dp(c,left),dp(c,top),dp(c,right),dp(c,bottom));view.setLayoutParams(p);}
}
