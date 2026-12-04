package dev.xiao.stardust;

import android.util.Log;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

/**
 * 只看不动的探针：微信从“消息”那张表里删东西时记一行日志（哪张表、条件、删掉几行、谁调的）。
 * 不改参数、不改结果。查“点了删除没反应”是哪一层拦的时候用；Tune "trace" 设 0 就不记。
 */
final class Trace {
    private Trace() {}

    /** 日志里不留人名、号码：引号里的内容和长数字都遮掉，只留语句的形状。 */
    private static String mask(Object where) {
        return where == null ? "null" : String.valueOf(where).replaceAll("'[^']*'", "'…'").replaceAll("\\d{5,}", "#");
    }

    static void hook(ClassLoader cl) {
        final XC_MethodHook del = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam p) {
                final Object table = p.args[0];
                if (!(table instanceof String) || !((String) table).toLowerCase().contains("message")) return;
                final Object[] a = p.args.length > 2 && p.args[2] instanceof Object[] ? (Object[]) p.args[2] : null;
                if ("message".equals(table) && p.getThrowable() == null) Vanish.dbDeleted(p.args[1] instanceof String ? (String) p.args[1] : null, a);
                if (Tune.f("trace", 0f) > 0.5f) Main.i("trace: delete from " + table + " where " + mask(p.args[1]) + " args=" + (a == null ? 0 : a.length)
                        + " -> " + (p.getThrowable() != null ? "threw " + p.getThrowable() : String.valueOf(p.getResult())) + " | " + who());
            }
        };
        final XC_MethodHook sql = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam p) {
                if (!(p.args[0] instanceof String)) return;
                final String s = (String) p.args[0];
                if (s.length() < 12 || !s.regionMatches(true, 0, "delete", 0, 6) || !s.toLowerCase().contains("message")) return;
                // 直接写成一句话的删法（一次删好几条时可能走这里）：表名正好是 message 才算删聊天消息
                if (p.getThrowable() == null && s.toLowerCase().matches("delete\\s+from\\s+message\\s.*")) {
                    Vanish.dbDeleted(s, p.args.length > 1 && p.args[1] instanceof Object[] ? (Object[]) p.args[1] : null);
                }
                if (Tune.f("trace", 0f) < 0.5f) return;
                Main.i("trace: sql " + mask(s.length() > 120 ? s.substring(0, 120) : s)
                        + " -> " + (p.getThrowable() != null ? "threw " + p.getThrowable() : "ok") + " | " + who());
            }
        };
        int n = 0;
        for (String name : new String[]{"com.tencent.wcdb.database.SQLiteDatabase", "com.tencent.wcdb.compat.SQLiteDatabase"}) {
            try {
                final Class<?> c = Class.forName(name, false, cl);
                n += XposedBridge.hookAllMethods(c, "delete", del).size();
                n += XposedBridge.hookAllMethods(c, "execSQL", sql).size();
            } catch (Throwable t) {
                Main.w("trace: " + name + ": " + t);
            }
        }
        Main.i("trace: watching message deletes (" + n + " entry points)");
    }

    /** 是谁调的：调用栈里数据库那一层往外的几层（钩子框架自己的那几层跳过）。 */
    private static String who() {
        final StackTraceElement[] st = new Throwable().getStackTrace();
        final StringBuilder b = new StringBuilder();
        int k = 0;
        boolean past = false;
        for (StackTraceElement e : st) {
            final String c = e.getClassName();
            if (!past) {
                // 被挂的那个方法在栈里的名字是框架起的（Vector_ / LSPHooker_ 开头），过了它才是真正的调用方
                if (c.startsWith("Vector_") || c.startsWith("LSPHooker_")) past = true;
                continue;
            }
            if (c.startsWith("com.tencent.wcdb") || c.startsWith("java.") || c.startsWith("android.") || c.startsWith("com.android.") || c.startsWith("dalvik.")) continue;
            b.append(k == 0 ? "" : " < ").append(c).append('.').append(e.getMethodName());
            if (++k >= 8) break;
        }
        return b.toString();
    }
}
