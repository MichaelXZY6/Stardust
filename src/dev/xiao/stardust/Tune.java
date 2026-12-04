package dev.xiao.stardust;

import android.util.Log;

import java.util.HashMap;

/**
 * 开发时不重装就能改的数：adb shell am broadcast -a dev.xiao.stardust.SET -p com.tencent.mm --es k 名字 --ef v 数值
 * 代码里用 Tune.f("名字", 默认值) 取。没设过就是默认值；设了之后要让那块界面重画一次才看得到。
 */
final class Tune {
    private static final HashMap<String, Float> map = new HashMap<>();
    static int generation;

    private Tune() {}

    static float f(String k, float def) {
        Float v = map.get(k);
        return v == null ? def : v;
    }

    static void set(String k, float v) {
        if (k == null) return;
        if (Float.isNaN(v)) map.remove(k); else map.put(k, v);
        generation++;
        Main.i("tune: " + k + " = " + v);
    }
}
