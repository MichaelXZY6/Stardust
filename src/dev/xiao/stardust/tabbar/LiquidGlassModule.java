package dev.xiao.stardust.tabbar;

import android.app.Activity;
import android.app.Instrumentation;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Member;
import java.lang.reflect.Method;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

/**
 * 底栏那一套的入口。这个文件夹里别的文件是从 liuran001/WeChat-LiquidGlass（0.2.3，MIT 许可，全文见同目录的
 * LICENSE-WeChat-LiquidGlass.txt）原样搬来的，只改了包名、HostApp 里去掉了 QQ；作者 2026-12-04 定的：那个模块删掉、底栏我们自己做、
 * 只要微信、直接搬。
 *
 * 只有这个文件是重写的：原模块用的是新式的模块接口（libxposed 102），我们这个模块用的是老式接口，这里把原来那几个
 * “挂钩子”的入口（hookAfter / hookIntercept / Chain）用老式接口照原样的规矩补出来，别的文件一行不用动：
 *   - 回调里出的错不许漏到微信自己的调用里（原来的 PROTECTIVE）：记日志；还没放行过原方法就照常放行一次；
 *   - 微信自己的方法抛的错照原样抛回去（比如翻页控件在假拖动中拒绝 setCurrentItem）。
 */
public final class LiquidGlassModule {
    private LiquidGlassModule() {}

    static final String TAG = "LiquidGlass";

    private static volatile HostApp sApp;
    private static volatile int sResumeHits;
    private static boolean started;

    static HostApp app() {
        return sApp;
    }

    /** 原模块的调用链：取参数、取对象、放行原方法。 */
    interface Chain {
        Object getArg(int i);

        java.util.List<Object> getArgs();

        Object getThisObject();

        Object proceed() throws Throwable;
    }

    interface InterceptCallback {
        Object intercept(Chain chain) throws Throwable;
    }

    interface AfterCallback {
        void after(Chain chain) throws Throwable;
    }

    private static final class Call implements Chain {
        final XC_MethodHook.MethodHookParam p;
        boolean proceeded;
        Throwable hostError;

        Call(XC_MethodHook.MethodHookParam p) {
            this.p = p;
        }

        @Override public Object getArg(int i) { return p.args[i]; }
        @Override public java.util.List<Object> getArgs() { return java.util.Arrays.asList(p.args); }
        @Override public Object getThisObject() { return p.thisObject; }

        @Override
        public Object proceed() throws Throwable {
            proceeded = true;
            try {
                return XposedBridge.invokeOriginalMethod(p.method, p.thisObject, p.args);
            } catch (InvocationTargetException e) {
                hostError = e.getCause() != null ? e.getCause() : e;
                throw hostError;
            }
        }
    }

    /** 原方法跑完之后叫 fn，不动它的结果。 */
    static void hookAfter(Member ex, final AfterCallback fn) {
        XposedBridge.hookMethod(ex, new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam p) {
                try {
                    fn.after(new Call(p));
                } catch (Throwable t) {
                    logErr("after-hook failed", t);
                }
            }
        });
    }

    /** 整个调用交给 fn：它可以改参数、换结果、或者干脆不放行。 */
    static void hookIntercept(Member ex, final InterceptCallback fn) {
        XposedBridge.hookMethod(ex, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam p) {
                Call c = new Call(p);
                try {
                    p.setResult(fn.intercept(c));
                } catch (Throwable t) {
                    if (c.hostError == t) {
                        p.setThrowable(t);               // 微信自己的方法抛的：原样抛回去
                        return;
                    }
                    logErr("intercept-hook failed", t);
                    if (c.proceeded) p.setResult(null);  // 原方法已经跑过了，不能再跑一遍
                    // 没放行过：什么都不设，照常走原方法
                }
            }
        });
    }

    /** 微信主进程里、它的 Application.onCreate 跑完之后调一次。 */
    public static synchronized void start(ClassLoader loader) {
        if (started) return;
        started = true;
        final HostApp app = HostApp.WECHAT;
        sApp = app;
        try {
            Method callOnResume = Instrumentation.class.getMethod("callActivityOnResume", Activity.class);
            hookAfter(callOnResume, chain -> {
                Object arg0 = chain.getArg(0);
                if (!(arg0 instanceof Activity)) return;
                Activity activity = (Activity) arg0;
                if (!app.launcherActivity.equals(arg0.getClass().getName())) return;
                GlassConfig.load(activity);
                sResumeHits++;
                if (sResumeHits <= 3 || sResumeHits % 20 == 0) log(android.util.Log.INFO, "home activity onResume #" + sResumeHits);
                LiquidGlassInstaller.scheduleInstall(activity);
            });
        } catch (Throwable t) {
            logErr("install resume hook failed", t);
        }
        try {
            TabBarBridge.install(app, loader);
        } catch (Throwable t) {
            logErr("tab bar bridge failed", t);
        }
        log(android.util.Log.INFO, "tab bar: started in " + app);
    }

    static void log(int prio, String msg) {
        android.util.Log.println(prio, TAG, msg);
    }

    static void logErr(String msg, Throwable t) {
        android.util.Log.e(TAG, msg, t);
    }
}
