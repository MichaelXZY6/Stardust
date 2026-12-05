package dev.xiao.stardust;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.TextView;

import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Field;
import java.util.ArrayList;

/**
 * 开发用的探查口：电脑上发一条广播，把微信这个进程里每一扇窗（页面、对话框、弹出菜单）的视图树写成一个文本文件。
 * 微信不让系统的无障碍工具看它的界面，适配新版本、找新弹窗都靠它。平时不收广播就什么都不做。
 *
 *   adb shell am broadcast -a dev.xiao.stardust.DUMP -p com.tencent.mm            当场写
 *   adb shell am broadcast -a dev.xiao.stardust.DUMP -p com.tencent.mm --ei delay 3000   3 秒后写（留时间去长按、点开弹窗）
 *   adb shell su -c 'cat /data/data/com.tencent.mm/cache/stardust-dump.txt'
 */
final class Probe {
    private Probe() {}

    static void install(final Context app) {
        try {
            IntentFilter f = new IntentFilter("dev.xiao.stardust.DUMP");
            f.addAction("dev.xiao.stardust.SET");
            f.addAction("dev.xiao.stardust.STATUS");
            app.registerReceiver(new BroadcastReceiver() {
                @Override
                public void onReceive(Context c, final Intent i) {
                    if ("dev.xiao.stardust.SET".equals(i.getAction())) {
                        final String k = i.getStringExtra("k");
                        // 两个不是“改数”的指令：check.rows = 报一下当前页面的列表认不认得出每一行；dust.test = 拿屏幕中间那一行演一遍消散再重组（不删任何东西）
                        if ("check.rows".equals(k)) new Handler(Looper.getMainLooper()).post(Vanish::report);
                        else if ("dust.test".equals(k)) new Handler(Looper.getMainLooper()).post(Vanish::demo);
                        else if ("send.test".equals(k)) new Handler(Looper.getMainLooper()).post(Send::demo);
                        else if ("recall.test".equals(k)) {
                            final float v = i.getFloatExtra("v", 1f);
                            new Handler(Looper.getMainLooper()).post(() -> Recall.test(v));
                        }
                        else if (i.getBooleanExtra("keep", false)) {
                            // 要存下来的改动只认星尘自己的应用（安卓 14 起广播能带上发的人是谁；13 上问不到，照收）
                            final boolean ours = android.os.Build.VERSION.SDK_INT < 34 || "dev.xiao.stardust".equals(getSentFromPackage());
                            if (ours) Tune.keep(k, i.getFloatExtra("v", Float.NaN));
                            else Main.w("tune: a saved change from an unknown sender was ignored");
                        }
                        else Tune.set(k, i.getFloatExtra("v", Float.NaN));
                        return;
                    }
                    if ("dev.xiao.stardust.STATUS".equals(i.getAction())) {
                        // 星尘的应用来问“模块在微信里跑着吗”：只有主进程答，答案放在这条有序广播的结果里带回去
                        if (isOrderedBroadcast() && Main.MM.equals(android.app.Application.getProcessName())) {
                            setResultCode(1);
                            setResultExtras(status(app));
                        }
                        return;
                    }
                    int delay = i.getIntExtra("delay", 0);
                    new Handler(Looper.getMainLooper()).postDelayed(() -> dump(app), delay);
                }
            }, f, Context.RECEIVER_EXPORTED);
        } catch (Throwable t) {
            Main.w("probe: " + t);
        }
    }

    /** 给星尘的应用看的现状：模块版本、微信版本、钩子挂没挂上、防撤回归谁、微信里还跑着哪些别的模块、存着哪些开关。不含任何聊天内容。 */
    static android.os.Bundle status(Context app) {
        final android.os.Bundle b = new android.os.Bundle();
        b.putString("version", Main.VERSION);
        b.putString("build", ChatBar.BUILD);
        b.putBoolean("hooked", Entry.hooked);
        try {
            b.putString("wechat", app.getPackageManager().getPackageInfo(app.getPackageName(), 0).versionName);
        } catch (Throwable ignored) {
        }
        b.putBoolean("wekit", AntiRecall.wekit());
        b.putBoolean("antirecall", AntiRecall.on());
        b.putBoolean("tabbar", Tune.f("tabbar", 1f) > 0.5f);
        b.putStringArrayList("mods", others());
        b.putBundle("saved", Tune.saved());
        return b;
    }

    /**
     * 微信这个进程里还映射着哪些别的安装包（包名）。别的模块只要带原生库或自己的资源，它的安装包就会出现在映射表里；
     * 只有代码、没有原生库和资源的模块看不到（星尘自己就是这样）。浏览器内核这类系统组件不算。
     */
    static ArrayList<String> others() {
        final ArrayList<String> out = new ArrayList<>();
        try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.FileReader("/proc/self/maps"))) {
            String line;
            while ((line = r.readLine()) != null) {
                final int at = line.indexOf("/data/app/");
                if (at < 0) continue;
                final String[] seg = line.substring(at + 10).split("/");
                String name = seg.length > 0 && seg[0].startsWith("~~") ? (seg.length > 1 ? seg[1] : "") : (seg.length > 0 ? seg[0] : "");
                final int dash = name.indexOf('-');
                if (dash > 0) name = name.substring(0, dash);
                if (name.isEmpty() || out.contains(name) || name.equals(Main.MM) || name.equals("dev.xiao.stardust")) continue;
                if (name.contains("webview") || name.contains("trichrome") || name.contains("chrome") || name.startsWith("com.google.android.gms")) continue;
                out.add(name);
                if (out.size() >= 24) break;
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    /** 这个进程里所有窗口的根视图，从下到上。 */
    @SuppressWarnings("unchecked")
    static ArrayList<View> roots() {
        ArrayList<View> out = new ArrayList<>();
        try {
            Class<?> g = Class.forName("android.view.WindowManagerGlobal");
            Object wmg = g.getMethod("getInstance").invoke(null);
            Field f = g.getDeclaredField("mViews");
            f.setAccessible(true);
            out.addAll((ArrayList<View>) f.get(wmg));
        } catch (Throwable t) {
            Main.w("roots: " + t);
        }
        return out;
    }

    static void dump(Context app) {
        StringBuilder sb = new StringBuilder(1 << 16);
        try {
            for (View root : roots()) {
                sb.append("==== WINDOW ");
                ViewGroup.LayoutParams lp = root.getLayoutParams();
                if (lp instanceof WindowManager.LayoutParams) {
                    WindowManager.LayoutParams w = (WindowManager.LayoutParams) lp;
                    sb.append("title=").append(w.getTitle()).append(" type=").append(w.type)
                            .append(" flags=0x").append(Integer.toHexString(w.flags))
                            .append(" dim=").append(w.dimAmount).append(" anim=0x").append(Integer.toHexString(w.windowAnimations))
                            .append(" x=").append(w.x).append(" y=").append(w.y).append(" w=").append(w.width).append(" h=").append(w.height)
                            .append(" gravity=0x").append(Integer.toHexString(w.gravity));
                }
                int[] at = new int[2];
                root.getLocationOnScreen(at);
                sb.append(" screen=").append(at[0]).append(',').append(at[1]).append(" hw=").append(root.isHardwareAccelerated()).append('\n');
                walk(root, 0, sb);
            }
        } catch (Throwable t) {
            sb.append("\nERROR ").append(Log.getStackTraceString(t));
        }
        try (FileOutputStream o = new FileOutputStream(new File(app.getCacheDir(), "stardust-dump.txt"))) {
            o.write(sb.toString().getBytes("UTF-8"));
        } catch (Throwable t) {
            Main.w("dump write: " + t);
        }
        Main.i("probe: dumped " + sb.length() + " chars");
    }

    /**
     * 新开的每一扇小窗自动记一笔（追加到 cache/stardust-windows.txt，超过 600KB 从头再记）：适配新弹窗时看它长什么样用，
     * 作者照常用手机就行，不用电脑上去点。
     *   adb shell su -c 'cat /data/data/com.tencent.mm/cache/stardust-windows.txt'
     */
    static void note(View root, WindowManager.LayoutParams w) {
        if (Main.app == null || Tune.f("probe.note", 0f) < 0.5f) return;      // 默认不记（会把弹窗上的字写进文件）：开发时用 probe.note 1 打开
        try {
            StringBuilder sb = new StringBuilder(4096);
            int[] at = new int[2];
            root.getLocationOnScreen(at);
            sb.append("==== WINDOW ").append(new java.text.SimpleDateFormat("HH:mm:ss").format(new java.util.Date()))
                    .append(" title=").append(w.getTitle()).append(" type=").append(w.type)
                    .append(" flags=0x").append(Integer.toHexString(w.flags)).append(" dim=").append(w.dimAmount)
                    .append(" w=").append(w.width).append(" h=").append(w.height).append(" gravity=0x").append(Integer.toHexString(w.gravity))
                    .append(" screen=").append(at[0]).append(',').append(at[1]).append('\n');
            walk(root, 0, sb);
            File f = new File(Main.app.getCacheDir(), "stardust-windows.txt");
            try (FileOutputStream o = new FileOutputStream(f, f.length() < 600_000)) {
                o.write(sb.toString().getBytes("UTF-8"));
            }
        } catch (Throwable t) {
            Main.w("note: " + t);
        }
    }

    /** 调试用：最近一个“整块自己画”的对话框的小图（只有对话框自己，四分之一大），存到缓存目录，覆盖上一张。 */
    static void thumb(android.graphics.Bitmap b) {
        if (Main.app == null || b == null) return;
        try (FileOutputStream o = new FileOutputStream(new File(Main.app.getCacheDir(), "stardust-dialog.png"))) {
            b.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, o);
        } catch (Throwable t) {
            Main.w("thumb: " + t);
        }
    }

    private static String supers(Class<?> c) {
        StringBuilder sb = new StringBuilder();
        for (Class<?> k = c.getSuperclass(); k != null && k != Object.class; k = k.getSuperclass()) {
            String n = k.getName();
            sb.append('<').append(n);
            if (n.startsWith("android.") || n.startsWith("androidx.")) break;
        }
        return sb.toString();
    }

    static String bg(Drawable d) {
        if (d == null) return "-";
        if (d instanceof ColorDrawable) return "#" + Integer.toHexString(((ColorDrawable) d).getColor());
        if (d instanceof Pieces) return "GLASS";
        if (d instanceof android.graphics.drawable.GradientDrawable) {
            android.graphics.drawable.GradientDrawable g = (android.graphics.drawable.GradientDrawable) d;
            String c = g.getColor() != null ? "#" + Integer.toHexString(g.getColor().getDefaultColor()) : "?";
            return "Gradient(" + c + ",r=" + g.getCornerRadius() + ")";
        }
        if (d instanceof android.graphics.drawable.InsetDrawable) return "Inset(" + bg(((android.graphics.drawable.InsetDrawable) d).getDrawable()) + ")";
        if (d instanceof android.graphics.drawable.LayerDrawable) {
            android.graphics.drawable.LayerDrawable l = (android.graphics.drawable.LayerDrawable) d;
            StringBuilder sb = new StringBuilder(d.getClass().getSimpleName()).append('[');
            for (int i = 0; i < Math.min(3, l.getNumberOfLayers()); i++) sb.append(bg(l.getDrawable(i))).append(i + 1 < l.getNumberOfLayers() ? "," : "");
            return sb.append(']').toString();
        }
        if (d instanceof android.graphics.drawable.StateListDrawable) return "StateList(" + bg(d.getCurrent()) + ")";
        return d.getClass().getName();
    }

    private static void walk(View v, int depth, StringBuilder sb) {
        for (int i = 0; i < depth; i++) sb.append(' ');
        String n = v.getClass().getName();
        sb.append(n);
        if (!n.startsWith("android.")) sb.append(supers(v.getClass()));
        int vis = v.getVisibility();
        sb.append(vis == View.VISIBLE ? " V" : vis == View.INVISIBLE ? " I" : " G");
        sb.append(' ').append(v.getLeft()).append(',').append(v.getTop()).append('-').append(v.getRight()).append(',').append(v.getBottom());
        if (v.getId() != View.NO_ID) {
            try {
                sb.append(" #").append(v.getResources().getResourceEntryName(v.getId()));
            } catch (Throwable t) {
                sb.append(" #0x").append(Integer.toHexString(v.getId()));
            }
        }
        if (v.getAlpha() != 1f) sb.append(" a=").append(v.getAlpha());
        if (v.getTranslationX() != 0f || v.getTranslationY() != 0f) sb.append(" tr=").append(v.getTranslationX()).append(',').append(v.getTranslationY());
        if (v.getScaleX() != 1f || v.getScaleY() != 1f) sb.append(" sc=").append(v.getScaleX()).append(',').append(v.getScaleY());
        if (v.getScrollX() != 0 || v.getScrollY() != 0) sb.append(" scroll=").append(v.getScrollX()).append(',').append(v.getScrollY());
        if (v.getPaddingLeft() != 0 || v.getPaddingTop() != 0 || v.getPaddingRight() != 0 || v.getPaddingBottom() != 0)
            sb.append(" pad=").append(v.getPaddingLeft()).append(',').append(v.getPaddingTop()).append(',').append(v.getPaddingRight()).append(',').append(v.getPaddingBottom());
        if (v.getElevation() != 0f) sb.append(" elev=").append(v.getElevation());
        if (v.getBackground() != null) sb.append(" bg=").append(bg(v.getBackground()));
        if (v.getClipToOutline()) sb.append(" clipOutline");
        ViewGroup.LayoutParams lp = v.getLayoutParams();
        if (lp != null && depth > 0) {
            String ln = lp.getClass().getName();
            sb.append(" lp=").append(ln.substring(ln.lastIndexOf('.') + 1)).append('[').append(lp.width).append('x').append(lp.height);
            if (lp instanceof ViewGroup.MarginLayoutParams) {
                ViewGroup.MarginLayoutParams m = (ViewGroup.MarginLayoutParams) lp;
                if (m.leftMargin != 0 || m.topMargin != 0 || m.rightMargin != 0 || m.bottomMargin != 0)
                    sb.append(" m=").append(m.leftMargin).append(',').append(m.topMargin).append(',').append(m.rightMargin).append(',').append(m.bottomMargin);
            }
            if (lp instanceof android.widget.LinearLayout.LayoutParams) {
                float w = ((android.widget.LinearLayout.LayoutParams) lp).weight;
                if (w != 0f) sb.append(" wt=").append(w);
            }
            sb.append(']');
        }
        if (v instanceof TextView) {
            CharSequence t = ((TextView) v).getText();
            if (t != null && t.length() > 0) sb.append(" T=").append(t.length() > 14 ? t.subSequence(0, 14) : t);
        }
        if (v.getContentDescription() != null) sb.append(" D=").append(v.getContentDescription());
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            if (!g.getClipChildren()) sb.append(" noClipChildren");
            if (!g.getClipToPadding()) sb.append(" noClipToPadding");
            sb.append('\n');
            for (int i = 0; i < g.getChildCount(); i++) walk(g.getChildAt(i), depth + 1, sb);
        } else {
            sb.append('\n');
        }
    }
}
