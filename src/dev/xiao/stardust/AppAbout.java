package dev.xiao.stardust;

import android.content.Intent;
import android.net.Uri;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * “声明”页：这是什么、不是什么；风险；隐私；防撤回的说明；许可和致谢；作者。
 * 致谢和许可的内容以仓库里的 README、NOTICE、THIRD_PARTY_NOTICES.md 为准，这里是它们的简写，改那边时这里也要跟着改。
 */
final class AppAbout {
    private AppAbout() {}

    private static final String REPO = "https://github.com/MichaelXZY6/Stardust";

    static AppActivity.Page build(final AppActivity a) {
        final ScrollView scroll = new ScrollView(a);
        scroll.setClipToPadding(false);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setPadding(Ui.dp(20f), a.top() + Ui.dp(6f), Ui.dp(20f), a.bottom() + Ui.dp(8f));
        final LinearLayout col = new LinearLayout(a);
        col.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(col, new ScrollView.LayoutParams(AppActivity.MATCH, AppActivity.WRAP));

        section(a, col, "这是什么",
                "星尘是一个 Xposed 模块（LSPosed / Vector）。它在微信自己的进程里，把输入栏、底栏和各种弹出界面换成液态玻璃；"
                        + "删除、发消息、撤回时放粒子动画；并内置防撤回。\n\n"
                        + "它不是微信的一部分，和腾讯、微信没有任何关系。“微信”是腾讯公司的商标。", 0f);
        section(a, col, "风险自负",
                "本项目仅供学习和个人使用。它在运行时修改第三方应用的外观和行为，这可能违反该应用的服务条款；"
                        + "使用它带来的任何后果（包括账号受限）由使用者自己承担。\n\n"
                        + "软件按“原样”提供，不附带任何担保。作者只在一台手机、一个微信版本（8.0.78）上用过，"
                        + "别的机型和版本上可能有功能不生效。", 14f);
        section(a, col, "隐私",
                "· 不联网：模块和这个界面都没有申请任何权限，也没有一行联网的代码。\n"
                        + "· root：只有首次引导会请求，只做三件事——在模块管理器里启用星尘、把微信加进作用域、强行停止微信。"
                        + "可以不给，改成自己手动勾。\n"
                        + "· 不读、不传、不存你的聊天内容。动画只是把屏幕上已经显示的那一块画面拍成图再放出来。\n"
                        + "· 防撤回只在本机记一份“哪几条消息被撤回过”的编号（不含内容），存在微信自己的私有目录里。\n"
                        + "· 这个界面上的对话是写死的示例，不是你的聊天记录。", 14f);
        section(a, col, "关于防撤回",
                "对方撤回的消息会留在你这边的聊天里，变淡并带一个小红标；只有你自己看得到，对方那边显示的仍然是“已撤回”。"
                        + "你自己的撤回不受影响。\n\n"
                        + "对方撤回，通常是不想让这条消息继续被看到。留下来的内容请自己看看就好，不要拿去转发、截图传播或者用来为难别人。\n\n"
                        + "如果微信里同时运行着 WeKit，防撤回会自动交给 WeKit，星尘只负责动画。", 14f);
        section(a, col, "许可与致谢",
                "星尘以 GNU 通用公共许可证第 3 版（GPL-3.0）开源，源码在下面的仓库里。\n\n"
                        + "防撤回移植自 WeKit（Ujhhgtg/WeKit，GPL-3.0）的 AntiMessageRecall.kt：拦撤回的办法、气泡变淡的程度、小标的颜色都出自它。"
                        + "这也是整个项目采用 GPL-3.0 的原因。谢谢。\n\n"
                        + "还用到了照下面这些项目写的代码：\n"
                        + "· Kyant0/AndroidLiquidGlass、Kyant0/Shapes —— Apache-2.0\n"
                        + "· Abdullajon1881/LiquidGlass —— Apache-2.0\n"
                        + "· QmDeve/AndroidLiquidGlassView —— MIT\n"
                        + "· iyinchao/liquid-glass-studio —— MIT\n"
                        + "· liuran001/WeChat-LiquidGlass —— MIT（玻璃底栏）\n\n"
                        + "只参考了样子、没有用代码的：Telegram 的 ThanosEffect（消散的观感）。\n\n"
                        + "各家取了什么、改了什么，以及许可全文，见仓库里的 THIRD_PARTY_NOTICES.md 和 licenses/。", 14f);

        final LinearLayout who = AppActivity.card(a);
        final TextView name = AppActivity.text(a, 22f, AppActivity.GOLD, true);
        name.setText("✦ " + AppBackdrop.MARK);
        name.setLetterSpacing(0.08f);
        who.addView(name);
        who.addView(AppActivity.body(a, "星尘 Stardust " + Main.VERSION + "\n设计与实现：" + AppBackdrop.MARK, AppActivity.INK2),
                AppActivity.lp(AppActivity.MATCH, AppActivity.WRAP, 10f));
        final LinearLayout keys = new LinearLayout(a);
        keys.setOrientation(LinearLayout.HORIZONTAL);
        keys.addView(AppActivity.chip(a, "打开 GitHub 仓库", () -> {
            try {
                a.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(REPO)));
            } catch (Throwable ignored) {
            }
        }));
        who.addView(keys, AppActivity.lp(AppActivity.WRAP, AppActivity.WRAP, 14f));
        final TextView url = AppActivity.text(a, 12f, AppActivity.INK3, false);
        url.setText(REPO);
        url.setTextIsSelectable(true);
        who.addView(url, AppActivity.lp(AppActivity.MATCH, AppActivity.WRAP, 10f));
        col.addView(who, AppActivity.lp(AppActivity.MATCH, AppActivity.WRAP, 14f));

        final TextView end = AppActivity.text(a, 11f, AppActivity.INK3, false);
        end.setText("与腾讯、微信无关 · 使用后果自负");
        end.setGravity(Gravity.CENTER);
        col.addView(end, AppActivity.lp(AppActivity.MATCH, AppActivity.WRAP, 18f));

        final AppActivity.Page page = new AppActivity.Page();
        page.content = scroll;
        return page;
    }

    private static void section(AppActivity a, LinearLayout col, String title, String words, float topDp) {
        final LinearLayout card = AppActivity.card(a);
        final TextView t = AppActivity.text(a, 16f, AppActivity.INK, true);
        t.setText(title);
        card.addView(t);
        card.addView(AppActivity.body(a, words, AppActivity.INK2), AppActivity.lp(AppActivity.MATCH, AppActivity.WRAP, 10f));
        col.addView(card, AppActivity.lp(AppActivity.MATCH, AppActivity.WRAP, topDp));
    }
}
