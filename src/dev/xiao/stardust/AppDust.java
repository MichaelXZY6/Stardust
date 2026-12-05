package dev.xiao.stardust;

import android.animation.LayoutTransition;
import android.graphics.Bitmap;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * “粒子”页：一段假的聊天（内容是写死的示例），把模块在微信里的三种粒子动画各演一遍。用的是同一个 Dust，没有另写。
 *   点一条消息      碎成星尘被风吹走，下面的消息滑上来补位（微信里：删除消息）
 *   “发一条”        新消息由粒子拼出来（微信里：发消息、收到消息）
 *   “对方撤回”      气泡碎掉 → 出现“对方撤回了一条消息” → 提示字再碎掉、原消息拼回来，变淡并带一个小红标（微信里：防撤回）
 */
final class AppDust {
    private AppDust() {}

    private static final String[][] SEED = {
            {"L", "在吗？给你看个好玩的"},
            {"R", "什么东西"},
            {"L", "删掉的消息会变成星尘 ✨"},
            {"R", "那发出去的呢"},
            {"L", "也是一粒一粒拼出来的"}};
    private static final String[] MORE = {"收到，好看", "再来一条", "今晚的星星真好看", "这条是拼出来的", "点我，我就碎给你看"};

    static AppActivity.Page build(final AppActivity a) {
        final AppActivity.Page page = new AppActivity.Page();
        final Handler main = new Handler(Looper.getMainLooper());
        final LinearLayout col = new LinearLayout(a);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(Ui.dp(24f), a.top() + Ui.dp(6f), Ui.dp(24f), a.bottom());
        final TextView head = AppActivity.text(a, 30f, 0xFFFFFFFF, true);
        head.setText("化作星尘");
        col.addView(head);
        col.addView(AppActivity.body(a, "点一条消息，它会碎成星尘被风吹走。每一粒的位置都是时间的函数，所以倒着放就是原路飞回来——发消息、撤回后的重组用的就是这个。",
                AppActivity.INK2), AppActivity.lp(AppActivity.MATCH, AppActivity.WRAP, 12f));

        final LinearLayout chat = chat(a);
        final FrameLayout box = new FrameLayout(a);
        box.addView(chat, new FrameLayout.LayoutParams(AppActivity.MATCH, AppActivity.WRAP, Gravity.BOTTOM));
        col.addView(box, new LinearLayout.LayoutParams(AppActivity.MATCH, 0, 1f));

        final int[] sent = {0};
        final boolean[] busy = {false};
        final Runnable[] seed = new Runnable[1];
        seed[0] = () -> {
            chat.removeAllViews();
            for (String[] m : SEED) chat.addView(row(a, chat, "R".equals(m[0]), m[1]), AppActivity.lp(AppActivity.MATCH, AppActivity.WRAP, 10f));
        };
        seed[0].run();

        final LinearLayout keys = new LinearLayout(a);
        keys.setOrientation(LinearLayout.HORIZONTAL);
        keys.setGravity(Gravity.CENTER_HORIZONTAL);
        final TextView send = AppActivity.chip(a, "发一条", () -> {
            while (chat.getChildCount() >= 6) chat.removeViewAt(0);
            final boolean mine = (sent[0] & 1) == 0;
            send(a, chat, mine, MORE[sent[0]++ % MORE.length]);
        });
        final TextView recall = AppActivity.chip(a, "对方撤回", () -> {
            if (busy[0]) return;
            View target = null;
            for (int i = chat.getChildCount() - 1; i >= 0 && target == null; i--) {
                final View r = chat.getChildAt(i);
                if (Boolean.FALSE.equals(r.getTag()) && r.findViewWithTag("line").getVisibility() == View.VISIBLE
                        && r.findViewWithTag("badge").getVisibility() != View.VISIBLE) target = r;
            }
            if (target == null) return;
            busy[0] = true;
            final View line = target.findViewWithTag("line"), note = target.findViewWithTag("note"), badge = target.findViewWithTag("badge");
            final View bubble = target.findViewWithTag("bubble");
            // 1. 气泡碎掉，露出“对方撤回了一条消息”
            blow(line, () -> {
                note.setAlpha(0f);
                note.setVisibility(View.VISIBLE);
                note.animate().alpha(1f).setDuration(260L).start();
            });
            // 2. 过一会儿：提示字碎掉，原消息拼回来（变淡、带小红标）
            main.postDelayed(() -> {
                if (!note.isAttachedToWindow()) {
                    busy[0] = false;
                    return;
                }
                blow(note, null);
                final Bitmap bmp = Dust.shot(line, 0.4f);
                final int[] at = new int[2];
                line.getLocationOnScreen(at);
                final Runnable back = () -> {
                    bubble.setAlpha(0.4f);
                    line.setVisibility(View.VISIBLE);
                    badge.setScaleX(0f);
                    badge.setScaleY(0f);
                    badge.setVisibility(View.VISIBLE);
                    badge.animate().scaleX(1f).scaleY(1f).setDuration(260L).start();
                    busy[0] = false;
                };
                if (Dust.playIn(line, bmp, at[0], at[1], line, back) == null) back.run();
            }, 2300L);
        });
        final TextView reset = AppActivity.chip(a, "复原", () -> {
            if (!busy[0]) seed[0].run();
        });
        final LinearLayout.LayoutParams kp = new LinearLayout.LayoutParams(AppActivity.WRAP, AppActivity.WRAP);
        kp.rightMargin = Ui.dp(10f);
        keys.addView(send, kp);
        keys.addView(recall, kp);
        keys.addView(reset);
        col.addView(keys, AppActivity.lp(AppActivity.MATCH, AppActivity.WRAP, 18f));
        final TextView hint = AppActivity.text(a, 12f, AppActivity.INK3, false);
        hint.setText("示例对话，不是真的聊天记录");
        hint.setGravity(Gravity.CENTER);
        col.addView(hint, AppActivity.lp(AppActivity.MATCH, AppActivity.WRAP, 10f));
        page.content = col;
        return page;
    }

    /** 加一条新消息，由粒子拼出来。 */
    static void send(final AppActivity a, final LinearLayout chat, boolean mine, String words) {
        final View r = row(a, chat, mine, words);
        final View line = r.findViewWithTag("line");
        line.setVisibility(View.INVISIBLE);
        chat.addView(r, AppActivity.lp(AppActivity.MATCH, AppActivity.WRAP, 10f));
        line.postDelayed(() -> {
            if (line.getWidth() <= 0 || !line.isAttachedToWindow()) {
                line.setVisibility(View.VISIBLE);
                return;
            }
            final Bitmap bmp = Dust.shot(line);
            final int[] at = new int[2];
            line.getLocationOnScreen(at);
            if (Dust.playIn(line, bmp, at[0], at[1], line, () -> line.setVisibility(View.VISIBLE)) == null) line.setVisibility(View.VISIBLE);
        }, 300L);
    }

    /** 一段会自己补位的假聊天（删掉一行，下面的滑上来）。 */
    static LinearLayout chat(AppActivity a) {
        final LinearLayout chat = new LinearLayout(a);
        chat.setOrientation(LinearLayout.VERTICAL);
        final LayoutTransition lt = new LayoutTransition();
        lt.disableTransitionType(LayoutTransition.APPEARING);
        lt.disableTransitionType(LayoutTransition.DISAPPEARING);
        lt.setDuration(260L);
        chat.setLayoutTransition(lt);
        return chat;
    }

    /** 把一个视图现在的样子碎成星尘吹走；视图当场藏起来（位置还占着）。 */
    static void blow(View v, Runnable done) {
        if (v.getWidth() <= 0 || !v.isAttachedToWindow()) {
            v.setVisibility(View.INVISIBLE);
            if (done != null) done.run();
            return;
        }
        final Bitmap bmp = Dust.shot(v);
        final int[] at = new int[2];
        v.getLocationOnScreen(at);
        v.setVisibility(View.INVISIBLE);
        if (Dust.play(v, bmp, at[0], at[1], Dust.OUT, null, done) == null && done != null) done.run();
    }

    /**
     * 一行消息：气泡（对方的靠左、灰；自己的靠右、绿）＋藏着的小红标，同一个位置还叠着一行藏着的“对方撤回了一条消息”。
     * 整行的标记 = 是不是自己发的；里面几个部件用标记名找（line / bubble / badge / note）。点气泡 = 删掉这一条。
     */
    static View row(final AppActivity a, final LinearLayout chat, boolean mine, String words) {
        final FrameLayout row = new FrameLayout(a);
        row.setTag(mine);
        final LinearLayout line = new LinearLayout(a);
        line.setOrientation(LinearLayout.HORIZONTAL);
        line.setGravity(Gravity.BOTTOM);
        line.setTag("line");
        final TextView bubble = AppActivity.text(a, 16f, mine ? 0xFF06210F : AppActivity.INK, false);
        bubble.setText(words);
        bubble.setTag("bubble");
        bubble.setPadding(Ui.dp(14f), Ui.dp(11f), Ui.dp(14f), Ui.dp(11f));
        bubble.setBackground(AppActivity.round(mine ? 0xFF4ADE80 : 0xFF2A2B38, 18f));
        bubble.setMaxWidth(Ui.dp(230f));
        final TextView badge = AppActivity.text(a, 11f, 0xFFEF9A9A, true);
        badge.setText("撤");
        badge.setGravity(Gravity.CENTER);
        badge.setTag("badge");
        badge.setBackground(AppActivity.round(0xFF3E1C1C, 11f));
        badge.setVisibility(View.GONE);
        final LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(Ui.dp(22f), Ui.dp(22f));
        bp.leftMargin = Ui.dp(4f);
        line.addView(bubble, new LinearLayout.LayoutParams(AppActivity.WRAP, AppActivity.WRAP));
        line.addView(badge, bp);
        row.addView(line, new FrameLayout.LayoutParams(AppActivity.WRAP, AppActivity.WRAP, mine ? Gravity.END : Gravity.START));
        final TextView note = AppActivity.text(a, 12f, AppActivity.INK3, false);
        note.setText("对方撤回了一条消息");
        note.setTag("note");
        note.setVisibility(View.INVISIBLE);
        row.addView(note, new FrameLayout.LayoutParams(AppActivity.WRAP, AppActivity.WRAP, Gravity.CENTER));
        bubble.setOnClickListener(v -> {
            if (line.getVisibility() != View.VISIBLE) return;
            blow(line, () -> chat.removeView(row));
        });
        return row;
    }
}
