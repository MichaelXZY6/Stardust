package dev.xiao.stardust;

import android.content.Context;
import android.util.Log;

/**
 * 两边共用的那点东西：日志、动画快慢、当前的 Context。
 * “两边”= 被注入的微信进程（入口在 Entry）和星尘自己的应用（AppActivity）。这个类不碰 Xposed 的任何类，所以两边都加载得了。
 */
final class Main {
    private Main() {}

    static final String TAG = "Stardust";
    static final String MM = "com.tencent.mm";
    static final String VERSION = "0.1.3";
    static Context app;
    static ClassLoader loader;

    // 日志
    /**
     * 动画的快慢。引擎里所有弹簧、融合玻璃的帧间隔都乘它（GlassBlobMath.timeScale），输入栏自己那几根弹簧也乘。
     * 默认 0.6 倍（看着更从容）；当场可调：speed（1 = 原速）。
     */
    static float speed() {
        final float v = Math.max(0.05f, Math.min(4f, Tune.f("speed", 0.6f)));
        if (GlassBlobMath.timeScale != v) GlassBlobMath.timeScale = v;
        return v;
    }

    static void i(String m) {
        Log.i(TAG, m);
    }

    static void w(String m) {
        Log.w(TAG, m);
    }

    static void w(String m, Throwable t) {
        Log.w(TAG, m, t);
    }

    static void e(String m) {
        Log.e(TAG, m);
    }

    static void e(String m, Throwable t) {
        Log.e(TAG, m, t);
    }
}
