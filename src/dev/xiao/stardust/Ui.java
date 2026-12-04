package dev.xiao.stardust;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;

/**
 * 引擎要用的那几个尺寸和颜色。原工程里的 Ui 管四家配色和一堆造视图的工具，这里只留引擎碰得到的，颜色换成微信自己的。
 * 每次有界面要上玻璃之前调一次 sync(context)：深浅模式、屏幕密度都以微信那一刻的为准。
 */
final class Ui {
    /** 微信绿。 */
    static int BRAND = 0xFF07C160;
    static float density = 1f;
    static boolean dark;
    static int bg, surface, ink, ink2;

    private Ui() {}

    static void sync(Context c) {
        density = c.getResources().getDisplayMetrics().density;
        dark = (c.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        bg = dark ? 0xFF111111 : 0xFFEDEDED;
        surface = dark ? 0xFF2C2C2C : 0xFFFFFFFF;
        ink = dark ? 0xE6FFFFFF : 0xE6000000;
        ink2 = dark ? 0x80FFFFFF : 0x80000000;
    }

    static int dp(float v) { return Math.round(v * density); }

    static float dpf(float v) { return v * density; }

    static int alpha(int color, float a) {
        int al = Math.round(Color.alpha(color) * Math.max(0f, Math.min(1f, a)));
        return (color & 0x00FFFFFF) | (al << 24);
    }

    static int mix(int a, int b, float t) {
        t = Math.max(0f, Math.min(1f, t));
        int aa = Color.alpha(a), ar = Color.red(a), ag = Color.green(a), ab = Color.blue(a);
        int ba = Color.alpha(b), br = Color.red(b), bgc = Color.green(b), bb = Color.blue(b);
        return Color.argb(Math.round(aa + (ba - aa) * t), Math.round(ar + (br - ar) * t),
                Math.round(ag + (bgc - ag) * t), Math.round(ab + (bb - ab) * t));
    }

    static GradientDrawable fade(int from, int to) {
        return new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{from, to});
    }
}
