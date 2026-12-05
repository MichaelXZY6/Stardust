package dev.xiao.stardust;

import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.SpannableString;
import android.text.style.ForegroundColorSpan;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 第一次打开时的引导：开场之后、进四页之前走一遍，走完记下来，以后不再出现（“检查”页里可以重新走）。
 * 一步一屏，每屏只有一颗玻璃键，用户照着点就行：
 *   1 玻璃    必须亲手拖一下水珠（不拖，下一步点不了）
 *   2 粒子    必须亲手点碎一条消息，再看一条新消息拼出来
 *   3 环境    系统、微信版本、着色器；顺便问一下模块是不是已经在微信里了（已经在就直接跳到最后）
 *   4 root    请求 root。只用来做第 5、6 步那两件事（命令写死在 AppRoot 的说明里）
 *   5 激活    用模块管理器的命令行启用星尘、把微信加进作用域（Vector 带这个命令行；没有就改成手动，告诉用户点哪儿）
 *   6 重启    强行停止微信、再打开它；用户看一眼玻璃，回到这里
 *   7 确认    问微信里的模块在不在；在 = 完成
 * 前两步是演示，跳不过；后面几步不想给 root 可以走手动。
 */
final class AppGuide {
    private static final int GLASS = 0, DUST = 1, ENV = 2, ROOT = 3, ACTIVATE = 4, RESTART = 5, DONE = 6, STEPS = 7;
    private static final String PREFS = "stardust", KEY = "guided", SELF = "dev.xiao.stardust";
    private static final String ACTIVATE_CMD = "C=/data/adb/lspd/cli; [ -x \"$C\" ] || { echo NOCLI; exit 3; }; "
            + "\"$C\" modules enable " + SELF + "; \"$C\" scope add " + SELF + " " + AppCheck.MM + "/0; "
            + "echo ==SCOPE; \"$C\" --json scope ls " + SELF + "; echo ==MODS; \"$C\" --json modules ls";

    static boolean needed(Context c) {
        return !c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY, false);
    }

    static void forget(Context c) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(KEY).apply();
    }

    private final AppActivity a;
    private final FrameLayout root;
    private final Runnable finished;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final View[] dots = new View[STEPS];
    private FrameLayout box, stage;
    private GlassBlob btn, drops;
    private TextView link;
    private View current;
    private String label = "";
    private Runnable action, linkAction;
    private boolean ready, rooted, manual, waiting, closed;
    private int step = -1, run;

    AppGuide(AppActivity a, FrameLayout root, Runnable finished) {
        this.a = a;
        this.root = root;
        this.finished = finished;
    }

    void start() {
        box = new FrameLayout(a);
        box.setClickable(true);                 // 引导开着时，下面的东西点不到
        stage = new FrameLayout(a);
        box.addView(stage, new FrameLayout.LayoutParams(AppActivity.MATCH, AppActivity.MATCH));

        // 顶上一排小点：走到第几步
        final LinearLayout row = new LinearLayout(a);
        row.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < STEPS; i++) {
            dots[i] = new View(a);
            final LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(Ui.dp(18f), Ui.dp(4f));
            p.rightMargin = Ui.dp(6f);
            row.addView(dots[i], p);
        }
        final FrameLayout.LayoutParams rp = new FrameLayout.LayoutParams(AppActivity.WRAP, AppActivity.WRAP, Gravity.TOP | Gravity.START);
        rp.leftMargin = Ui.dp(28f);
        rp.topMargin = a.insetTop + Ui.dp(26f);
        box.addView(row, rp);

        // 底下那颗玻璃键
        btn = new GlassBlob(a, a.scene());
        btn.add(0f, 0f, 1f, 1f, 0.5f);
        btn.sheen(0, GlassSheen.GLASS);
        btn.onLayout((b, w, h) -> b.snap(0, w / 2f, h - a.insetBottom - Ui.dpf(104f), Ui.dpf(220f), Ui.dpf(56f), Ui.dpf(28f)));
        final Paint ink = new Paint(Paint.ANTI_ALIAS_FLAG);
        ink.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        ink.setTextSize(Ui.dpf(16f));
        ink.setTextAlign(Paint.Align.CENTER);
        btn.onContent((c, b) -> {
            if (!b.visible(0)) return;
            ink.setColor(Ui.alpha(0xFFFFFFFF, ready ? 1f : 0.5f));
            c.drawText(label, b.x(0), b.y(0) + ink.getTextSize() * 0.36f, ink);
        });
        btn.onTap(0, () -> {
            if (ready && action != null) action.run();
        });
        box.addView(btn, new FrameLayout.LayoutParams(AppActivity.MATCH, AppActivity.MATCH));

        link = AppActivity.text(a, 13f, AppActivity.INK2, false);
        link.setGravity(Gravity.CENTER);
        link.setPadding(Ui.dp(20f), Ui.dp(12f), Ui.dp(20f), Ui.dp(12f));
        link.setOnClickListener(v -> {
            if (linkAction != null) linkAction.run();
        });
        final FrameLayout.LayoutParams lk = new FrameLayout.LayoutParams(AppActivity.WRAP, AppActivity.WRAP, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        lk.bottomMargin = a.insetBottom + Ui.dp(22f);
        box.addView(link, lk);

        box.setAlpha(0f);
        root.addView(box, new FrameLayout.LayoutParams(AppActivity.MATCH, AppActivity.MATCH));
        box.animate().alpha(1f).setDuration(350L).start();
        show(GLASS);
    }

    /** 界面回到前台：第 6 步里用户去看了微信再回来，就往下走。 */
    void resumed() {
        if (waiting && step == RESTART) {
            waiting = false;
            show(DONE);
        }
    }

    // ------------------------------------------------------------------ 一步一屏

    private void button(String text, boolean on, Runnable does) {
        label = text;
        ready = on;
        action = does;
        btn.fill(0, on ? AppActivity.ACCENT : GlassRecipeMath.barContainer(true), on ? GlassBlobMath.TINT_ALPHA : 1f);
        if (on && btn.getWidth() > 0) btn.kick(0, GlassBlobMath.MERGE_KICK);
        btn.invalidate();
    }

    private void link(String text, Runnable does) {
        linkAction = does;
        link.setText(text == null ? "" : text);
        link.setVisibility(text == null ? View.INVISIBLE : View.VISIBLE);
    }

    private void show(int next) {
        if (closed) return;
        step = next;
        run++;
        a.words(next == GLASS ? 1f : next == DUST ? 0.6f : 0.3f);
        for (int i = 0; i < STEPS; i++) dots[i].setBackground(AppActivity.round(i <= step ? AppActivity.GOLD : 0x33FFFFFF, 2f));
        if (drops != null && next != GLASS) {
            final GlassBlob gone = drops;
            drops = null;
            for (int i = 0; i < gone.count(); i++) gone.hide(i, gone.getWidth() / 2f, -Ui.dpf(80f));
            main.postDelayed(() -> box.removeView(gone), 500L);
        }
        final View old = current;
        if (old != null) old.animate().alpha(0f).translationX(-Ui.dpf(40f)).setDuration(180L).withEndAction(() -> stage.removeView(old)).start();
        link(null, null);
        final LinearLayout col = new LinearLayout(a);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(Ui.dp(28f), a.insetTop + Ui.dp(64f), Ui.dp(28f), a.insetBottom + Ui.dp(170f));
        current = col;
        switch (next) {
            case GLASS: glass(col); break;
            case DUST: dust(col); break;
            case ENV: env(col); break;
            case ROOT: rootStep(col); break;
            case ACTIVATE: activate(col); break;
            case RESTART: restart(col); break;
            default: done(col); break;
        }
        col.setAlpha(0f);
        col.setTranslationX(Ui.dpf(40f));
        stage.addView(col, new FrameLayout.LayoutParams(AppActivity.MATCH, AppActivity.MATCH));
        col.animate().alpha(1f).translationX(0f).setDuration(260L).setStartDelay(old == null ? 0L : 120L).start();
    }

    private TextView head(LinearLayout col, String small, String big, String words) {
        final TextView s = AppActivity.text(a, 12f, AppActivity.GOLD, false);
        s.setText(small);
        s.setLetterSpacing(0.1f);
        col.addView(s);
        final TextView t = AppActivity.text(a, 30f, 0xFFFFFFFF, true);
        t.setText(big);
        col.addView(t, AppActivity.lp(AppActivity.WRAP, AppActivity.WRAP, 10f));
        final TextView w = AppActivity.body(a, words, AppActivity.INK2);
        col.addView(w, AppActivity.lp(AppActivity.MATCH, AppActivity.WRAP, 14f));
        return w;
    }

    /** 一行带色点的结论，底下一句小字。 */
    private TextView[] mark(LinearLayout col, float topDp) {
        final TextView x = AppActivity.text(a, 15f, AppActivity.INK, false), y = AppActivity.body(a, "", AppActivity.INK2);
        y.setTextSize(13f);
        y.setPadding(Ui.dp(22f), 0, 0, 0);
        col.addView(x, AppActivity.lp(AppActivity.MATCH, AppActivity.WRAP, topDp));
        col.addView(y, AppActivity.lp(AppActivity.MATCH, AppActivity.WRAP, 7f));
        y.setVisibility(View.GONE);
        return new TextView[]{x, y};
    }

    private static void say(TextView[] l, int color, String what, String why) {
        final SpannableString s = new SpannableString("●  " + what);
        s.setSpan(new ForegroundColorSpan(color), 0, 1, 0);
        l[0].setText(s);
        l[1].setText(why == null ? "" : why);
        l[1].setVisibility(why == null || why.isEmpty() ? View.GONE : View.VISIBLE);
    }

    // ---- 1 玻璃
    private void glass(LinearLayout col) {
        head(col, "第 1 步 · 玻璃", "先摸一摸", "拖动下面的水珠，让两颗碰在一起。它们会像水滴一样融成一片——以后微信的输入栏就是这个手感。");
        button("先拖一拖水珠", false, null);
        final GlassBlob d = new GlassBlob(a, a.scene());
        drops = d;
        final float[] hx = new float[3], hy = new float[3];
        for (int i = 0; i < 3; i++) {
            d.add(0f, 0f, 1f, 1f, 0.5f);
            d.draggable(i, true);
            d.sheen(i, GlassSheen.GLASS);
        }
        d.fill(2, AppActivity.ACCENT, GlassBlobMath.TINT_ALPHA);
        d.onLayout((b, w, h) -> {
            hx[0] = w * 0.25f;
            hy[0] = h * 0.30f;
            hx[1] = w * 0.68f;
            hy[1] = h * 0.44f;
            hx[2] = w * 0.36f;
            hy[2] = h * 0.72f;
            b.snap(0, hx[0], hy[0], Ui.dpf(72f), Ui.dpf(72f), Ui.dpf(36f));
            b.snap(1, hx[1], hy[1], Ui.dpf(132f), Ui.dpf(64f), Ui.dpf(32f));
            b.snap(2, hx[2], hy[2], Ui.dpf(92f), Ui.dpf(92f), Ui.dpf(46f));
        });
        final int mine = run;
        final boolean[] moved = {false};
        d.onFrame(() -> {
            if (moved[0] || run != mine || d.getWidth() <= 0) return;
            boolean yes = d.linked(0, 1) || d.linked(1, 2) || d.linked(0, 2);
            for (int i = 0; i < 3 && !yes; i++) yes = Math.hypot(d.x(i) - hx[i], d.y(i) - hy[i]) > Ui.dpf(48f);
            if (!yes) return;
            moved[0] = true;
            main.postDelayed(() -> {
                if (run == mine) button("下一步", true, () -> show(DUST));
            }, 500L);
        });
        final FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(AppActivity.MATCH, AppActivity.MATCH);
        p.topMargin = a.insetTop + Ui.dp(210f);
        p.bottomMargin = a.insetBottom + Ui.dp(150f);
        box.addView(d, box.indexOfChild(btn), p);
    }

    // ---- 2 粒子
    private void dust(LinearLayout col) {
        head(col, "第 2 步 · 粒子", "再点一下", "点下面任意一条消息，它会碎成星尘被风吹走。以后在微信里删消息就是这样。");
        button("先点一条消息", false, null);
        final LinearLayout chat = AppDust.chat(a);
        chat.addView(AppDust.row(a, chat, false, "点我一下试试"), AppActivity.lp(AppActivity.MATCH, AppActivity.WRAP, 26f));
        chat.addView(AppDust.row(a, chat, true, "我也可以点"), AppActivity.lp(AppActivity.MATCH, AppActivity.WRAP, 10f));
        chat.addView(AppDust.row(a, chat, false, "删掉的消息会化作星尘 ✨"), AppActivity.lp(AppActivity.MATCH, AppActivity.WRAP, 10f));
        col.addView(chat, new LinearLayout.LayoutParams(AppActivity.MATCH, AppActivity.WRAP));
        final int mine = run;
        final boolean[] once = {false};
        chat.setOnHierarchyChangeListener(new ViewGroup.OnHierarchyChangeListener() {
            @Override
            public void onChildViewAdded(View parent, View child) {}

            @Override
            public void onChildViewRemoved(View parent, View child) {
                if (once[0] || run != mine) return;
                once[0] = true;
                main.postDelayed(() -> {
                    if (run != mine) return;
                    AppDust.send(a, chat, true, "发出去的消息，是这样拼出来的");
                }, 500L);
                main.postDelayed(() -> {
                    if (run == mine) button("下一步", true, () -> show(ENV));
                }, 2400L);
            }
        });
    }

    // ---- 3 环境
    private void env(LinearLayout col) {
        head(col, "第 3 步 · 环境", "看看这台手机", "演示看完了。接下来把模块装进微信，先确认这台手机用得了。");
        button("正在检查…", false, null);
        final TextView[] sys = mark(col, 22f), wx = mark(col, 20f), gl = mark(col, 20f), mod = mark(col, 20f);
        final int mine = run;
        final String ver = AppCheck.version(a, AppCheck.MM);
        main.postDelayed(() -> say(sys, AppActivity.OK, "安卓 " + Build.VERSION.RELEASE, "满足要求（安卓 13 及以上）。"), 300L);
        main.postDelayed(() -> {
            if (ver == null) say(wx, AppActivity.BAD, "没有找到微信", "先装上微信再来。");
            else if (ver.startsWith(AppCheck.TESTED)) say(wx, AppActivity.OK, "微信 " + ver, "就是作者验证过的版本。");
            else say(wx, AppActivity.WARN, "微信 " + ver, "作者只在 " + AppCheck.TESTED + " 上验证过，这个版本上个别功能可能不生效。可以继续。");
        }, 650L);
        main.postDelayed(() -> say(gl, btn.shaderOk() ? AppActivity.OK : AppActivity.WARN, btn.shaderOk() ? "玻璃着色器可用" : "玻璃着色器没编过",
                btn.shaderOk() ? null : "玻璃会退成半透明色块，别的功能不受影响。"), 1000L);
        main.postDelayed(() -> {
            if (run != mine) return;
            say(mod, AppActivity.INK3, "看看模块是不是已经在微信里…", null);
            final boolean[] got = {false};
            AppCheck.ask(a, main, b -> {
                if (run != mine || got[0]) return;
                got[0] = true;
                if (b != null && b.getBoolean("hooked")) {
                    say(mod, AppActivity.OK, "模块已经在微信里生效", "不用再激活了。");
                    button("直接完成", true, () -> show(DONE));
                } else {
                    say(mod, AppActivity.INK3, "模块还没在微信里", "正常，接下来几步就是把它装进去。");
                    button("下一步", ver != null, () -> show(ROOT));
                }
            });
            main.postDelayed(() -> {
                if (run != mine || got[0]) return;
                got[0] = true;
                say(mod, AppActivity.INK3, "模块还没在微信里", "正常，接下来几步就是把它装进去。");
                button("下一步", ver != null, () -> show(ROOT));
            }, 2500L);
        }, 1350L);
    }

    // ---- 4 root
    private void rootStep(LinearLayout col) {
        head(col, "第 4 步 · 授权", "借一下 root", "只用来做两件事：\n① 在模块管理器里启用星尘、勾上微信；\n② 强行停止微信，让它带着模块重新启动。\n别的都不碰。");
        final TextView[] st = mark(col, 22f);
        final int mine = run;
        final Runnable[] ask = new Runnable[1];
        ask[0] = () -> {
            button("正在请求…", false, null);
            say(st, AppActivity.INK3, "正在请求 root", "如果弹出授权框，请点“允许”。");
            AppRoot.run("id", 40000L, (code, out) -> {
                if (run != mine) return;
                if (out != null && out.contains("uid=0")) {
                    rooted = true;
                    say(st, AppActivity.OK, "拿到 root 了", null);
                    button("下一步", true, () -> show(ACTIVATE));
                    main.postDelayed(() -> {
                        if (run == mine) show(ACTIVATE);
                    }, 800L);
                } else {
                    say(st, AppActivity.WARN, "没有拿到 root",
                            "· Magisk：会弹出授权框，点“允许”。没弹就到 Magisk 的“超级用户”里把“星尘”打开。\n"
                                    + "· KernelSU、APatch：不会弹框。打开它的管理器 →“超级用户”→ 把“星尘”打开，再回来点“再试一次”。");
                    button("再试一次", true, ask[0]);
                }
            });
        };
        button("授权", true, ask[0]);
        link("不给 root，我自己手动来", () -> {
            manual = true;
            show(ACTIVATE);
        });
    }

    // ---- 5 激活
    private void activate(LinearLayout col) {
        final int mine = run;
        if (!rooted || manual) {
            head(col, "第 5 步 · 激活", "手动勾两下", "① 打开 LSPosed / Vector 管理器 →“模块”→ 打开“星尘”的开关。\n② 作用域只勾“微信”（一般已经自动勾好）。\n做完回到这里。");
            button("我勾好了", true, () -> show(RESTART));
            return;
        }
        head(col, "第 5 步 · 激活", "一键激活", "点一下，星尘会在模块管理器里启用自己，并把微信加进作用域。等于替你在管理器里点那两下。");
        final TextView[] st = mark(col, 22f);
        final Runnable[] go = new Runnable[1];
        go[0] = () -> {
            button("正在激活…", false, null);
            say(st, AppActivity.INK3, "正在和模块管理器说话", null);
            AppRoot.run(ACTIVATE_CMD, 30000L, (code, out) -> {
                if (run != mine) return;
                final String o = out == null ? "" : out;
                final int sc = o.indexOf("==SCOPE"), md = o.indexOf("==MODS");
                final boolean scoped = sc >= 0 && md > sc && o.substring(sc, md).contains("\"" + AppCheck.MM + "\"");
                boolean enabled = false;
                if (md >= 0) {
                    final Matcher m = Pattern.compile("\"PACKAGE\"\\s*:\\s*\"" + Pattern.quote(SELF) + "\"[^}]*?\"STATUS\"\\s*:\\s*\"(\\w+)\"").matcher(o.substring(md));
                    while (m.find()) enabled |= "enabled".equalsIgnoreCase(m.group(1));
                }
                if (scoped && enabled) {
                    say(st, AppActivity.OK, "已启用，作用域：微信", "微信有分身的话，分身要自己到管理器里再勾一下。");
                    button("下一步", true, () -> show(RESTART));
                    main.postDelayed(() -> {
                        if (run == mine) show(RESTART);
                    }, 1100L);
                } else if (o.contains("NOCLI")) {
                    say(st, AppActivity.WARN, "这个模块管理器没有命令行", "只好手动来，很快。");
                    manual = true;
                    button("改成手动", true, () -> show(ACTIVATE));
                } else {
                    say(st, AppActivity.WARN, "没激活成", "管理器没有照做（启用：" + (enabled ? "成了" : "没成") + "，作用域：" + (scoped ? "成了" : "没成") + "）。可以再试一次，或者手动来。");
                    button("再试一次", true, go[0]);
                    link("改成手动", () -> {
                        manual = true;
                        show(ACTIVATE);
                    });
                }
            });
        };
        button("一键激活", true, go[0]);
    }

    // ---- 6 重启微信
    private void restart(LinearLayout col) {
        final int mine = run;
        if (rooted) {
            head(col, "第 6 步 · 重启微信", "让微信重新来过", "模块要等微信重新启动才进得去。点一下：微信会被强行停止，然后重新打开。\n\n看一眼输入栏和底栏是不是变成了玻璃，再回到星尘。");
        } else {
            head(col, "第 6 步 · 重启微信", "让微信重新来过", "点一下会打开微信的系统设置页：在那里点“强行停止”，然后打开微信。\n\n看一眼输入栏和底栏是不是变成了玻璃，再回到星尘。");
        }
        final TextView warn = AppActivity.text(a, 12f, AppActivity.INK3, false);
        warn.setText("正在进行的语音、视频通话会断开。");
        col.addView(warn, AppActivity.lp(AppActivity.MATCH, AppActivity.WRAP, 14f));
        button(rooted ? "重启微信" : "去强行停止", true, () -> {
            if (!rooted) {
                waiting = true;
                try {
                    a.startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + AppCheck.MM)));
                } catch (Throwable ignored) {
                }
                return;
            }
            button("正在重启…", false, null);
            AppRoot.run("am force-stop " + AppCheck.MM, 15000L, (code, out) -> main.postDelayed(() -> {
                if (run != mine) return;
                waiting = true;
                try {
                    final Intent i = a.getPackageManager().getLaunchIntentForPackage(AppCheck.MM);
                    if (i != null) a.startActivity(i);
                } catch (Throwable ignored) {
                }
                button("回来了，去确认", true, () -> show(DONE));
            }, 1500L));
        });
        link("微信已经重启过了", () -> show(DONE));
    }

    // ---- 7 确认
    private void done(final LinearLayout col) {
        final int mine = run;
        final TextView big = AppActivity.text(a, 34f, 0xFFFFFFFF, true);
        final TextView small = AppActivity.text(a, 12f, AppActivity.GOLD, false);
        small.setText("第 7 步 · 确认");
        small.setLetterSpacing(0.1f);
        col.addView(small);
        big.setText("正在确认…");
        col.addView(big, AppActivity.lp(AppActivity.WRAP, AppActivity.WRAP, 10f));
        final TextView[] st = mark(col, 22f), anti = mark(col, 20f), clash = mark(col, 20f);
        button("正在问微信…", false, null);
        final int[] tries = {0};
        final Runnable[] ask = new Runnable[1];
        ask[0] = () -> AppCheck.ask(a, main, b -> {
            if (run != mine) return;
            if (b != null && b.getBoolean("hooked")) {
                success(big, st, anti, clash, b);
                return;
            }
            if (++tries[0] < 10) {
                main.postDelayed(ask[0], 1000L);
                return;
            }
            big.setText("还没收到回应");
            say(st, AppActivity.WARN, "微信里的模块没有回话",
                    "常见原因：微信还没完全启动（打开它再回来）；模块管理器里“星尘”没开或没勾微信；刚装完太快重启（等几秒再强行停止一次）。");
            button("再查一次", true, () -> show(DONE));
            link("先进去看看", this::finish);
        });
        ask[0].run();
    }

    private void success(TextView big, TextView[] st, TextView[] anti, TextView[] clash, Bundle b) {
        big.setText("星尘已生效");
        // 标题自己也由粒子拼一遍
        big.setVisibility(View.INVISIBLE);
        big.post(() -> {
            if (big.getWidth() <= 0 || !big.isAttachedToWindow()) {
                big.setVisibility(View.VISIBLE);
                return;
            }
            final Bitmap bmp = Dust.shot(big);
            final int[] at = new int[2];
            big.getLocationOnScreen(at);
            if (Dust.playIn(big, bmp, at[0], at[1], big, () -> big.setVisibility(View.VISIBLE)) == null) big.setVisibility(View.VISIBLE);
        });
        say(st, AppActivity.OK, "模块在微信里跑着", "星尘 " + b.getString("version", "?") + " · 微信 " + b.getString("wechat", "?"));
        say(anti, AppActivity.OK, b.getBoolean("wekit") && !b.getBoolean("antirecall") ? "防撤回：交给 WeKit" : b.getBoolean("antirecall") ? "防撤回：星尘自己拦" : "防撤回：关着",
                b.getBoolean("wekit") && !b.getBoolean("antirecall") ? "微信里有 WeKit 在运行。请确认它的“防撤回”开着。" : null);
        final ArrayList<String> all = new ArrayList<>();
        final ArrayList<String> mods = b.getStringArrayList("mods");
        if (mods != null) all.addAll(mods);
        for (String[] k : AppCheck.KNOWN) if (!all.contains(k[0]) && AppCheck.version(a, k[0]) != null) all.add(k[0]);
        int risky = 0;
        for (String p : all) if (!p.contains("wekit")) risky++;
        if (risky > 0) say(clash, AppActivity.WARN, "有 " + risky + " 个别的模块可能会打架", "进去后到“检查”页，每一个都写了怎么解决。");
        else say(clash, AppActivity.OK, "没发现会打架的模块", null);
        button("开始使用", true, this::finish);
        link(null, null);
    }

    private void finish() {
        if (closed) return;
        closed = true;
        run++;
        a.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY, true).apply();
        btn.hide(0, btn.getWidth() / 2f, btn.getHeight() + Ui.dpf(60f));
        box.animate().alpha(0f).setDuration(320L).withEndAction(() -> {
            root.removeView(box);
            finished.run();
        }).start();
    }
}
