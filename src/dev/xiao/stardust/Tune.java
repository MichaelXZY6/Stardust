package dev.xiao.stardust;

import android.util.Log;

import java.util.HashMap;

/**
 * 不重装就能改的数：adb shell am broadcast -a dev.xiao.stardust.SET -p com.tencent.mm --es k 名字 --ef v 数值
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

    // ---- 存下来的（星尘应用里的开关）：写在微信私有目录的一个小文本文件里，一行“名字=数”，微信每次启动读一遍 ----
    private static final HashMap<String, Float> saved = new HashMap<>();
    private static java.io.File store;

    static void load(android.content.Context app) {
        try {
            store = new java.io.File(app.getFilesDir(), "stardust-tune");
            if (!store.isFile()) return;
            for (String line : new String(java.nio.file.Files.readAllBytes(store.toPath()), java.nio.charset.StandardCharsets.UTF_8).split("\n")) {
                final int eq = line.indexOf('=');
                if (eq <= 0) continue;
                try {
                    final float v = Float.parseFloat(line.substring(eq + 1).trim());
                    saved.put(line.substring(0, eq).trim(), v);
                    map.put(line.substring(0, eq).trim(), v);
                } catch (NumberFormatException ignored) {
                }
            }
            generation++;
            Log.i("Stardust", "tune: " + saved.size() + " saved setting(s) loaded");
        } catch (Throwable t) {
            Log.w("Stardust", "tune: cannot read saved settings: " + t);
        }
    }

    /** 改一个数并存下来（NaN = 删掉这一项，回到默认）。只有星尘自己的应用发来的才走这里，见 Probe。 */
    static synchronized void keep(String k, float v) {
        if (k == null || k.isEmpty() || k.length() > 40 || k.indexOf('=') >= 0 || k.indexOf('\n') >= 0) return;
        set(k, v);
        if (Float.isNaN(v)) saved.remove(k); else saved.put(k, v);
        if (store == null || saved.size() > 200) return;
        final StringBuilder b = new StringBuilder();
        for (java.util.Map.Entry<String, Float> e : saved.entrySet()) b.append(e.getKey()).append('=').append(e.getValue()).append('\n');
        try {
            java.nio.file.Files.write(store.toPath(), b.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
        } catch (Throwable t) {
            Log.w("Stardust", "tune: cannot save: " + t);
        }
    }

    /** 存着的那些，给应用看现在各项是什么。 */
    static synchronized android.os.Bundle saved() {
        final android.os.Bundle b = new android.os.Bundle();
        for (java.util.Map.Entry<String, Float> e : saved.entrySet()) b.putFloat(e.getKey(), e.getValue());
        return b;
    }

    static void set(String k, float v) {
        if (k == null) return;
        if (Float.isNaN(v)) map.remove(k); else map.put(k, v);
        generation++;
        Main.i("tune: " + k + " = " + v);
    }
}
