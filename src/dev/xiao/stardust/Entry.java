package dev.xiao.stardust;

import android.app.Application;
import android.content.Context;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * 模块入口（assets/xposed_init 指着这里）：微信每个进程起来时进来一次。
 * 单独一个类：它实现的是 Xposed 的接口，只有在被注入的进程里才加载得了；星尘自己的应用（AppActivity）里没有这些类，
 * 那边用的日志和开关都在 Main 里，不碰这个类。
 */
public final class Entry implements IXposedHookLoadPackage {
    /** 微信主进程里的钩子都挂上了。 */
    static boolean hooked;

    @Override
    public void handleLoadPackage(final XC_LoadPackage.LoadPackageParam lp) {
        if (!Main.MM.equals(lp.packageName)) return;
        Main.loader = lp.classLoader;
        final String process = lp.processName;
        try {
            XposedHelpers.findAndHookMethod(Application.class, "attach", Context.class, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam p) {
                    if (Main.app != null) return;
                    Main.app = (Application) p.thisObject;
                    Main.i("loaded in " + process);
                    Tune.load(Main.app);          // 应用里存下来的开关：要赶在下面读 tabbar 之前
                    Probe.install(Main.app);
                    Main.speed();
                }
            });
            // 微信自己的类等它的 Application.onCreate 跑完再找：那时候类加载器才是最终的那一个
            XposedHelpers.findAndHookMethod(android.app.Instrumentation.class, "callApplicationOnCreate", Application.class, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam p) {
                    if (hooked || !Main.MM.equals(process)) return;
                    hooked = true;
                    ClassLoader cl = ((Application) p.args[0]).getClassLoader();
                    if (cl != null) Main.loader = cl;
                    ChatBar.hook(Main.loader);
                    Popups.hook((Application) p.args[0]);
                    Trace.hook(Main.loader);
                    Vanish.hook((Application) p.args[0]);      // 删东西时的粒子消散
                    Recall.hook((Application) p.args[0], Main.loader);   // 对方撤回时的消散与重组（内置防撤回，或者配合 WeKit 的）
                    if (Tune.f("tabbar", 1f) > 0.5f) dev.xiao.stardust.tabbar.LiquidGlassModule.start(Main.loader);     // 底栏（搬来的那一套）
                }
            });
        } catch (Throwable t) {
            Main.e("init failed", t);
        }
    }
}
