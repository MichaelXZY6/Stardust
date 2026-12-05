package dev.xiao.stardust;

import android.app.Application;
import android.content.Context;
import android.util.Log;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/** 模块入口：微信每个进程起来时进来一次。 */
public final class Main implements IXposedHookLoadPackage {
    static final String TAG = "Stardust";
    static final String MM = "com.tencent.mm";
    static Context app;
    static ClassLoader loader;
    private static boolean hooked;

    @Override
    public void handleLoadPackage(final XC_LoadPackage.LoadPackageParam lp) {
        if (!MM.equals(lp.packageName)) return;
        loader = lp.classLoader;
        final String process = lp.processName;
        try {
            XposedHelpers.findAndHookMethod(Application.class, "attach", Context.class, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam p) {
                    if (app != null) return;
                    app = (Application) p.thisObject;
                    i("loaded in " + process);
                    Probe.install(app);
                    speed();
                }
            });
            // 微信自己的类等它的 Application.onCreate 跑完再找：那时候类加载器才是最终的那一个
            XposedHelpers.findAndHookMethod(android.app.Instrumentation.class, "callApplicationOnCreate", Application.class, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam p) {
                    if (hooked || !MM.equals(process)) return;
                    hooked = true;
                    ClassLoader cl = ((Application) p.args[0]).getClassLoader();
                    if (cl != null) loader = cl;
                    ChatBar.hook(loader);
                    Popups.hook((Application) p.args[0]);
                    Trace.hook(loader);
                    Vanish.hook((Application) p.args[0]);      // 删东西时的粒子消散
                    Recall.hook((Application) p.args[0], loader);   // 对方撤回时的消散与重组（配合 WeKit 防撤回）
                    if (Tune.f("tabbar", 1f) > 0.5f) dev.xiao.stardust.tabbar.LiquidGlassModule.start(loader);     // 底栏（搬来的那一套）
                }
            });
        } catch (Throwable t) {
            e("init failed", t);
        }
    }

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
