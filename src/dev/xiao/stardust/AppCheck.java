package dev.xiao.stardust;

import android.app.BroadcastOptions;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.LinkedHashSet;

/**
 * “检查”页：装好了没有、哪里会打架、怎么解决。
 *
 * 模块在微信的进程里，这个界面在自己的进程里，两边隔着。问法：给微信发一条有序广播（dev.xiao.stardust.STATUS），
 * 模块在微信主进程里的接收器把现状写进广播的结果带回来（Probe.status：版本、钩子挂没挂上、防撤回归谁、
 * 微信里还跑着哪些别的模块）。带不回来 = 微信没开着，或者模块没在微信里生效。带回来的东西里没有任何聊天内容。
 *
 * 冲突的模块两头找：这边按包名看装没装（清单里登记了要看的那几个，别的应用这边看不到）；
 * 微信那边按进程里实际加载了谁来报（带原生库或资源的模块都看得到，不限于认识的那几个）。
 *
 * 开关：点了就给微信发一条“改并存下来”的广播（dev.xiao.stardust.SET，keep = true），模块写进微信私有目录的一个小文件，
 * 微信每次启动读回来（Tune.load / Tune.keep）。安卓 14 起模块只认这个应用发来的。
 */
final class AppCheck {
    private AppCheck() {}

    static final String MM = "com.tencent.mm", TESTED = "8.0.78";

    /** 认识的、会和星尘碰到一起的模块：包名、名字、会怎样、怎么办。 */
    static final String[][] KNOWN = {
            {"dev.ujhhgtg.wekit", "WeKit",
                    "可以一起用。防撤回自动交给 WeKit：只要它在微信里运行，星尘内置的防撤回就不拦，只负责撤回时的动画。",
                    "请确认 WeKit 里的“防撤回”是开着的，否则两边都不拦。想让星尘自己拦，把下面“内置防撤回”改成“总是开”。"},
            {"moe.ouom.wekit", "WeKit（上游版）",
                    "和 WeKit 一样处理：它在微信里运行时，防撤回交给它。",
                    "请确认它的“防撤回”开着；或者把下面“内置防撤回”改成“总是开”。"},
            {"io.github.liuran001.mmliquidglass", "WeChat-LiquidGlass",
                    "会打架：星尘的玻璃底栏就是照它移植的，两边同时开，底栏会被换两次。",
                    "二选一：在 LSPosed / Vector 里对微信停用它；或者把下面的“底栏玻璃”关掉，底栏交给它（重启微信生效）。"},
            {"me.hd.wauxv", "WAuxiliary",
                    "没有一起测过。它也带防撤回，两边都开时同一条撤回可能被各记一次。",
                    "防撤回只留一边：在它那边关，或者把下面“内置防撤回”改成“关”。"}};

    static AppActivity.Page build(final AppActivity a) {
        final Handler main = new Handler(Looper.getMainLooper());
        final ScrollView scroll = new ScrollView(a);
        scroll.setClipToPadding(false);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setPadding(Ui.dp(20f), a.top() + Ui.dp(6f), Ui.dp(20f), a.bottom() + Ui.dp(8f));
        final LinearLayout col = new LinearLayout(a);
        col.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(col, new ScrollView.LayoutParams(AppActivity.MATCH, AppActivity.WRAP));

        // ---- 三步 ----
        final LinearLayout steps = AppActivity.card(a);
        steps.addView(caption(a, "三步装好"));
        steps.addView(AppActivity.body(a, "① 打开 LSPosed / Vector 管理器 →“模块”→ 打开“星尘”。\n"
                + "② 作用域只勾“微信”（一般已经自动勾好）。\n"
                + "③ 到系统设置里把微信“强行停止”，再打开微信。输入栏和底栏变成玻璃，就是装好了。", AppActivity.INK2),
                AppActivity.lp(AppActivity.MATCH, AppActivity.WRAP, 10f));
        col.addView(steps);

        // ---- 现状 ----
        final LinearLayout now = AppActivity.card(a);
        now.addView(caption(a, "现在的情况"));
        final TextView[] sys = line(a, now), wx = line(a, now), mod = line(a, now);
        final LinearLayout keys = new LinearLayout(a);
        keys.setOrientation(LinearLayout.HORIZONTAL);
        now.addView(keys, AppActivity.lp(AppActivity.WRAP, AppActivity.WRAP, 14f));
        col.addView(now, AppActivity.lp(AppActivity.MATCH, AppActivity.WRAP, 14f));

        // ---- 冲突 ----
        final LinearLayout clash = AppActivity.card(a);
        clash.addView(caption(a, "会不会和别的模块打架"));
        final LinearLayout clashList = new LinearLayout(a);
        clashList.setOrientation(LinearLayout.VERTICAL);
        clash.addView(clashList);
        col.addView(clash, AppActivity.lp(AppActivity.MATCH, AppActivity.WRAP, 14f));

        // ---- 开关 ----
        final LinearLayout sw = AppActivity.card(a);
        sw.addView(caption(a, "开关"));
        final TextView swNote = AppActivity.body(a, "", AppActivity.INK3);
        sw.addView(swNote, AppActivity.lp(AppActivity.MATCH, AppActivity.WRAP, 8f));
        final Choice[] choices = {
                new Choice("antirecall", "内置防撤回", new String[]{"自动", "总是开", "关"}, new float[]{-1f, 1f, 0f}, -1f,
                        "自动：微信里有 WeKit 就交给它，没有才自己拦。"),
                new Choice("tabbar", "底栏玻璃", new String[]{"开", "关"}, new float[]{1f, 0f}, 1f, "改完要强行停止微信再打开。"),
                new Choice("dust", "粒子动画", new String[]{"开", "关"}, new float[]{1f, 0f}, 1f, "删除、发消息、撤回时的粒子。"),
                new Choice("speed", "玻璃动画速度", new String[]{"0.6×", "0.8×", "原速"}, new float[]{0.6f, 0.8f, 1f}, 0.6f, "默认 0.6 倍，看着更从容。")};
        final Runnable[] refresh = new Runnable[1];
        for (Choice ch : choices) ch.add(a, sw, () -> main.postDelayed(refresh[0], 350L));
        col.addView(sw, AppActivity.lp(AppActivity.MATCH, AppActivity.WRAP, 14f));

        // ---- 看不到效果 ----
        final LinearLayout help = AppActivity.card(a);
        help.addView(caption(a, "装了却看不到效果？"));
        help.addView(AppActivity.body(a, "· 模块管理器里“星尘”的开关要开着，作用域里要勾着微信。\n"
                + "· 改完一定要“强行停止”微信再开，光划掉后台不算。\n"
                + "· 刚装完等几秒再重启微信：管理器要一点时间才认到新装的模块。\n"
                + "· 微信不是 " + TESTED + "：玻璃和粒子大多还在，个别功能可能悄悄不生效，这是按版本适配的问题。\n"
                + "· 安卓 13 以下用不了：玻璃要靠系统的着色器接口。\n"
                + "· 微信有分身：分身也要在模块管理器里单独勾上。", AppActivity.INK2),
                AppActivity.lp(AppActivity.MATCH, AppActivity.WRAP, 10f));
        col.addView(help, AppActivity.lp(AppActivity.MATCH, AppActivity.WRAP, 14f));

        refresh[0] = () -> {
            // 系统
            set(sys, AppActivity.OK, "安卓 " + Build.VERSION.RELEASE, "系统满足要求（安卓 13 及以上）。");
            // 微信
            final String ver = version(a, MM);
            if (ver == null) set(wx, AppActivity.BAD, "没有找到微信", "这台手机上没装微信（或者装在了这个界面看不到的地方）。");
            else if (ver.startsWith(TESTED)) set(wx, AppActivity.OK, "微信 " + ver, "就是作者验证过的版本。");
            else set(wx, AppActivity.WARN, "微信 " + ver, "作者只在 " + TESTED + " 上验证过。这个版本上个别功能可能不生效。");
            // 冲突：先按“装没装”列，等微信那边回话再补上“实际在微信里跑着的”
            final LinkedHashSet<String> installed = new LinkedHashSet<>();
            for (String[] k : KNOWN) if (version(a, k[0]) != null) installed.add(k[0]);
            clashes(a, clashList, installed, null);
            // 模块
            set(mod, AppActivity.INK3, "正在问微信里的模块…", "");
            final boolean[] answered = {false};
            ask(a, main, b -> {
                answered[0] = true;
                final boolean ok = b != null;
                for (Choice ch : choices) ch.enable(ok, ok ? b.getBundle("saved") : null);
                if (!ok) {
                    set(mod, AppActivity.WARN, "微信里没有回应",
                            ver == null ? "先装上微信。" : "两种可能：微信现在没开着；或者模块还没在微信里生效（照上面三步做）。打开微信后回到这里再查一次。");
                    swNote.setText("开关要等模块在微信里生效之后才能改。");
                    return;
                }
                final boolean hooked = b.getBoolean("hooked");
                set(mod, hooked ? AppActivity.OK : AppActivity.WARN, hooked ? "模块已在微信里生效" : "模块已加载，还没挂上",
                        "星尘 " + b.getString("version", "?") + "（" + b.getString("build", "?") + "）。防撤回："
                                + (b.getBoolean("wekit") && !b.getBoolean("antirecall") ? "交给 WeKit"
                                : b.getBoolean("antirecall") ? "星尘自己拦" : "关着") + "；底栏玻璃：" + (b.getBoolean("tabbar") ? "开" : "关") + "。");
                swNote.setText("改了当场存进微信里，重启微信也还在。带“重启”字样的要强行停止微信再打开才生效。");
                final ArrayList<String> mods = b.getStringArrayList("mods");
                clashes(a, clashList, installed, mods == null ? new ArrayList<String>() : mods);
            });
            main.postDelayed(() -> {
                if (!answered[0]) set(mod, AppActivity.WARN, "微信里没有回应", "微信没开着，或者模块还没在微信里生效。打开微信后回到这里再查一次。");
            }, 3000L);
        };

        final LinearLayout.LayoutParams kp = new LinearLayout.LayoutParams(AppActivity.WRAP, AppActivity.WRAP);
        kp.rightMargin = Ui.dp(10f);
        keys.addView(AppActivity.chip(a, "重新检查", () -> refresh[0].run()), kp);
        keys.addView(AppActivity.chip(a, "打开微信", () -> {
            try {
                final Intent i = a.getPackageManager().getLaunchIntentForPackage(MM);
                if (i != null) a.startActivity(i);
            } catch (Throwable ignored) {
            }
        }), kp);
        keys.addView(AppActivity.chip(a, "重新引导", a::guideAgain));

        final AppActivity.Page page = new AppActivity.Page() {
            @Override
            void shown() {
                refresh[0].run();
            }
        };
        page.content = scroll;
        return page;
    }

    // ------------------------------------------------------------------ 和微信里的模块说话

    interface Got {
        void got(Bundle status);
    }

    private static Bundle identity() {
        // 安卓 14 起：让收广播的那一头知道是谁发的（模块只认这个应用发来的“存下来”）
        return Build.VERSION.SDK_INT >= 34 ? BroadcastOptions.makeBasic().setShareIdentityEnabled(true).toBundle() : null;
    }

    static void ask(Context c, Handler main, final Got cb) {
        try {
            final Intent i = new Intent("dev.xiao.stardust.STATUS").setPackage(MM).addFlags(Intent.FLAG_RECEIVER_FOREGROUND);
            c.sendOrderedBroadcast(i, null, identity(), new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    cb.got(getResultCode() == 1 ? getResultExtras(false) : null);
                }
            }, main, 0, null, null);
        } catch (Throwable t) {
            Main.w("app: cannot ask WeChat: " + t);
            cb.got(null);
        }
    }

    static void keep(Context c, String key, float v) {
        try {
            final Intent i = new Intent("dev.xiao.stardust.SET").setPackage(MM).addFlags(Intent.FLAG_RECEIVER_FOREGROUND);
            i.putExtra("k", key).putExtra("v", v).putExtra("keep", true);
            c.sendBroadcast(i, null, identity());
        } catch (Throwable t) {
            Main.w("app: cannot send a setting to WeChat: " + t);
        }
    }

    static String version(Context c, String pkg) {
        try {
            final PackageInfo p = c.getPackageManager().getPackageInfo(pkg, 0);
            return p.versionName == null ? "" : p.versionName;
        } catch (Throwable t) {
            return null;
        }
    }

    // ------------------------------------------------------------------ 画面上的小件

    private static TextView caption(Context c, String s) {
        final TextView t = AppActivity.text(c, 16f, AppActivity.INK, true);
        t.setText(s);
        return t;
    }

    /** 一行状态：[0] 带色点的结论，[1] 底下一句说明。 */
    private static TextView[] line(Context c, LinearLayout into) {
        final TextView a = AppActivity.text(c, 15f, AppActivity.INK, false), b = AppActivity.body(c, "", AppActivity.INK3);
        b.setTextSize(13f);
        into.addView(a, AppActivity.lp(AppActivity.MATCH, AppActivity.WRAP, 14f));
        into.addView(b, AppActivity.lp(AppActivity.MATCH, AppActivity.WRAP, 4f));
        return new TextView[]{a, b};
    }

    private static void set(TextView[] l, int color, String what, String why) {
        final android.text.SpannableString s = new android.text.SpannableString("●  " + what);
        s.setSpan(new android.text.style.ForegroundColorSpan(color), 0, 1, 0);
        l[0].setText(s);
        l[1].setText(why);
        l[1].setVisibility(why.isEmpty() ? View.GONE : View.VISIBLE);
    }

    /** 冲突清单。running = 微信那边报上来的“实际在微信里跑着的包名”（null = 还没问到）。 */
    private static void clashes(Context c, LinearLayout list, LinkedHashSet<String> installed, ArrayList<String> running) {
        list.removeAllViews();
        final LinkedHashSet<String> all = new LinkedHashSet<>(installed);
        if (running != null) all.addAll(running);
        int shown = 0;
        for (String pkg : all) {
            String[] k = null;
            for (String[] x : KNOWN) if (x[0].equals(pkg)) k = x;
            final boolean in = running != null && running.contains(pkg);
            final String where = in ? "正在微信里运行" : running == null ? "已安装" : "已安装（没看到它在微信里运行）";
            final TextView[] l = line(c, list);
            if (k != null) {
                set(l, pkg.contains("wekit") ? AppActivity.OK : AppActivity.WARN, k[1] + " · " + where, k[2] + "\n解决：" + k[3]);
            } else {
                set(l, AppActivity.WARN, pkg + " · " + where,
                        "不认识的模块，没有一起测过。\n解决：如果输入栏、底栏、弹窗或删除动画显示不对，先在 LSPosed / Vector 里对微信停用它试试，确认是不是它。");
            }
            shown++;
        }
        if (shown == 0) {
            final TextView[] l = line(c, list);
            set(l, AppActivity.OK, running == null ? "没发现已知会冲突的模块" : "没发现别的模块",
                    running == null ? "这里只认得几个已知的模块；模块在微信里生效后，还会再看一遍微信里实际加载了谁。"
                            : "已知的几个都没装，微信里也没看到别的模块。（只有代码、不带原生库和资源的模块这里看不到。）");
        }
    }

    /** 一个开关：一行名字，底下一排选项。 */
    private static final class Choice {
        final String key, name, note;
        final String[] labels;
        final float[] values;
        final float def;
        private TextView[] keys;
        private TextView title;
        private float value;
        private boolean enabled;

        Choice(String key, String name, String[] labels, float[] values, float def, String note) {
            this.key = key;
            this.name = name;
            this.labels = labels;
            this.values = values;
            this.def = def;
            this.note = note;
            this.value = def;
        }

        void add(final Context c, LinearLayout into, final Runnable changed) {
            title = AppActivity.text(c, 15f, AppActivity.INK, false);
            title.setText(name);
            into.addView(title, AppActivity.lp(AppActivity.MATCH, AppActivity.WRAP, 16f));
            final TextView n = AppActivity.text(c, 12f, AppActivity.INK3, false);
            n.setText(note);
            into.addView(n, AppActivity.lp(AppActivity.MATCH, AppActivity.WRAP, 4f));
            final LinearLayout rowV = new LinearLayout(c);
            rowV.setOrientation(LinearLayout.HORIZONTAL);
            rowV.setGravity(Gravity.START);
            keys = new TextView[labels.length];
            for (int i = 0; i < labels.length; i++) {
                final int at = i;
                keys[i] = AppActivity.chip(c, labels[i], () -> {
                    if (!enabled) return;
                    value = values[at];
                    keep(c, key, value);
                    style();
                    changed.run();
                });
                final LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(AppActivity.WRAP, AppActivity.WRAP);
                p.rightMargin = Ui.dp(8f);
                rowV.addView(keys[i], p);
            }
            into.addView(rowV, AppActivity.lp(AppActivity.WRAP, AppActivity.WRAP, 8f));
            style();
        }

        void enable(boolean on, Bundle saved) {
            enabled = on;
            if (on) value = saved != null && saved.containsKey(key) ? saved.getFloat(key) : def;
            style();
        }

        private void style() {
            for (int i = 0; i < keys.length; i++) {
                final boolean sel = enabled && Math.abs(values[i] - value) < 0.01f;
                keys[i].setTextColor(sel ? 0xFF14101F : AppActivity.INK2);
                keys[i].setBackground(sel ? AppActivity.round(AppActivity.GOLD, 18f) : AppActivity.round(0x24FFFFFF, 18f));
                keys[i].setAlpha(enabled ? 1f : 0.45f);
            }
            title.setAlpha(enabled ? 1f : 0.6f);
        }
    }
}
