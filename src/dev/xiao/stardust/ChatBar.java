package dev.xiao.stardust;

import android.app.Activity;
import android.graphics.RectF;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.util.Log;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.LinearLayout;

import java.util.ArrayList;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * 聊天页的输入栏。微信的按钮、输入框一个不换（功能都是它自己的），只做四件事：
 *   1. 输入栏那几层不透明的底色拿掉；
 *   2. 聊天内容往下伸到输入栏底下（给输入栏一个负的上边距：排版时它少占这么多地方，内容那一层就长这么多，输入栏自己的位置不变；
 *      再把列表的下留白加回来，最后一条消息照样停在输入栏上方）；
 *   3. 在按钮、输入框背后放一块融合玻璃（引擎的 GlassBlob，最多四块）：语音键、输入框、麦克风、最右那一个（加号；有字时变成发送键）。
 *      大小和间距照作者 2026-12-04 给的比例（见 measure）：微信自己排的位置不合这个比例，所以控件是“挪过去”的（只改位移，不动它的排版），
 *      挪过的控件手指按不准原来的位置，这里把落在它那块玻璃上的触摸直接交给它（touch / forward）；
 *   4. 手感：手指按在哪一块上，哪一块鼓起、跟手拉伸、松手回弹（duang），上面微信自己的图标跟着一起动。
 *      触摸照旧归微信的控件，这里只是旁听（挂在页面的触摸入口上），不抢、不拦。
 * 哪里是按钮、哪里是输入框是照控件的种类认的，不靠微信那些会随版本变的编号。
 *
 * 结构（微信 8.0.78 实查）：
 *   ChattingScrollLayout（竖排）
 *     ChattingContent        聊天背景 + 消息列表（权重 1）
 *     ChatFooter             下边距是“负的面板高度”，面板平时藏在屏幕外
 *       ├ 融合玻璃（这里加的，垫在最下面；上沿伸出输入栏一截，给阴影留地方）
 *       └ 竖排容器（原来铺着整块底色）
 *           ├ 输入栏区
 *           ├ 一小条空白
 *           └ ChatFooterBottom  加号面板 / 表情面板 / 键盘占位
 */
final class ChatBar implements ViewTreeObserver.OnPreDrawListener, View.OnAttachStateChangeListener {
    static final String FOOTER = "com.tencent.mm.pluginsdk.ui.chat.ChatFooter";
    /** 四块各管什么：语音键、输入框（表情在里面）、麦克风、最右那一个（加号或发送键）。 */
    private static final int LEFT = 0, FIELD = 1, MIC = 2, END = 3, SLOTS = 4;
    /**
     * 融合的软硬（dp）。引擎默认 8：两块之间的缝小于它的一半（4dp）就算“连上了”，连上、断开各 duang 一下。
     * 微信输入栏里几块之间的缝正好 4dp，卡在线上——切换语音 / 键盘、出发送键时稍微一动就连上又断开，看着像抽了一下
     * （作者 2026-12-04：“引力有点大，吸了一下”）。调到 5：平时各是各的，按下鼓起来那一下才融。
     */
    private static final float MERGE_DP = 5f;
    private static final ArrayList<ChatBar> LIVE = new ArrayList<>();
    private static boolean touchHooked;

    static void hook(ClassLoader cl) {
        Class<?> k = XposedHelpers.findClassIfExists(FOOTER, cl);
        if (k == null) {
            Main.w("chat bar: ChatFooter class not found in this build");
            return;
        }
        XposedBridge.hookAllConstructors(k, new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam p) {
                try {
                    View v = (View) p.thisObject;
                    if (v.getTag(R.id.stardust) == null) v.setTag(R.id.stardust, new ChatBar((ViewGroup) v));
                } catch (Throwable t) {
                    Main.w("chat bar: " + t);
                }
            }
        });
        if (!touchHooked) {
            touchHooked = true;
            XposedHelpers.findAndHookMethod(Activity.class, "dispatchTouchEvent", MotionEvent.class, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam p) {
                    boolean eaten = false;
                    for (int i = 0; i < LIVE.size(); i++) eaten |= LIVE.get(i).touch((MotionEvent) p.args[0]);
                    if (eaten) p.setResult(Boolean.TRUE);        // 这次触摸已经直接交给被挪过的那个控件了，不再走微信自己的分发
                }
            });
        }
    }

    private final ViewGroup footer;
    private ViewGroup stack, host;          // 竖排容器、输入栏区
    private View content, list;
    private GlassBlob blob;
    private ViewSource source;
    private final RectF r = new RectF();
    private int room;                        // 融合玻璃上下各多出来的一截（阴影）
    private int listBase = -1, listSet = -1;
    private boolean failed, darkSeen;
    private int tuneSeen = -1;

    // 这一遍量出来的四块（融合玻璃自己的坐标）：l, t, r, b；w <= 0 = 这一块现在没有
    private final float[] want = new float[SLOTS * 4], have = new float[SLOTS * 4];
    private final boolean[] shown = new boolean[SLOTS];
    private boolean placed;
    /**
     * 一个被这里重新摆过位置的微信控件：坐在某一块玻璃上，跟着这一块一起鼓、一起晃。
     * 微信排版排出来的位置不变，这里只加位移和缩放；所以量位置一律量“排版排出来的”（V.rectIn），不会和自己加的位移打架。
     */
    private static final class Ctl {
        View v;             // 被挪动、缩放的那个视图
        View anchor;        // 它里面真正的那个键（一般就是它自己；麦克风是外面一层带着里面的图标一起挪）
        int slot;
        boolean edge;       // 贴着输入框右端走（表情）
        float bx, by, bs;   // 排版位置 → 现在该在的位置；图标放大倍数
        float cx, cy;       // 现在该在的中心（融合玻璃的坐标）
        float l, t, r, b;   // 手指落在这个范围里（融合玻璃的坐标）= 按的是它
    }

    private final ArrayList<Ctl> ctls = new ArrayList<>();
    private int nCtl;
    private final ArrayList<View> icons = new ArrayList<>();
    private View fieldBox, sendKey, talkKey, micKey, edit;
    private boolean endSend, sendShown;
    private int pressed = -1;
    private final int[] at = new int[2];
    // 正直接交给某个控件的这次触摸
    private View grabbed, grabAnchor;
    private float gl, gt, gr, gb;
    private final android.graphics.Matrix mat = new android.graphics.Matrix(), inv = new android.graphics.Matrix();
    private final float[] pt = new float[2];
    private long fightT;
    private int fights;

    private ChatBar(ViewGroup footer) {
        this.footer = footer;
        footer.addOnAttachStateChangeListener(this);
        if (footer.isAttachedToWindow()) onViewAttachedToWindow(footer);
    }

    @Override
    public void onViewAttachedToWindow(View v) {
        ViewTreeObserver o = footer.getViewTreeObserver();
        o.removeOnPreDrawListener(this);
        o.addOnPreDrawListener(this);
        if (!LIVE.contains(this)) LIVE.add(this);
    }

    @Override
    public void onViewDetachedFromWindow(View v) {
        footer.getViewTreeObserver().removeOnPreDrawListener(this);
        LIVE.remove(this);
        if (pressed >= 0 && blob != null) blob.unpress(pressed);
        pressed = -1;
    }

    @Override
    public boolean onPreDraw() {
        if (failed) return true;
        try {
            sync();
        } catch (Throwable t) {
            failed = true;
            Main.e("chat bar: giving up on this footer", t);
        }
        return true;
    }

    // ---------------------------------------------------------------- 找到各个部分

    private boolean resolve() {
        if (host != null) return true;
        if (footer.getWidth() <= 0 || !(footer.getParent() instanceof LinearLayout) || !(footer instanceof FrameLayout)) return false;
        View bottom = V.find(footer, v -> V.nameHas(v, "ChatFooterBottom"));
        if (bottom == null || !(bottom.getParent() instanceof LinearLayout)) return false;
        ViewGroup st = (ViewGroup) bottom.getParent();
        if (st.getChildCount() < 2 || !(st.getChildAt(0) instanceof ViewGroup)) return false;
        ViewGroup parent = (ViewGroup) footer.getParent();
        View c = null;
        for (int i = 0; i < parent.getChildCount(); i++) {
            View k = parent.getChildAt(i);
            if (k != footer && V.nameHas(k, "ChattingContent")) c = k;
        }
        if (c == null) return false;
        stack = st;
        host = (ViewGroup) st.getChildAt(0);
        content = c;
        list = V.find(c, v -> V.isA(v, "androidx.recyclerview.widget.RecyclerView"));
        Ui.sync(footer.getContext());
        source = new ViewSource(content);
        room = Ui.dp(52f);

        blob = new GlassBlob(footer.getContext(), source);
        blob.setEnabled(false);                       // 触摸不归它：微信的控件照常收，这里旁听着喂给它（touch）
        blob.snapMerge(Ui.dpf(Tune.f("bar.merge", MERGE_DP)));
        for (int i = 0; i < SLOTS; i++) {
            blob.add(0f, 0f, 1f, 1f, 0.5f);
            blob.snap(i, 0f, 0f, 0f, 0f, 0f).hide(i, 0f, 0f);
        }
        blob.onContent((cv, b) -> ride());
        Volume.attach(blob);                          // 立体那一层（斜面明暗、色散、贴地影、跟倾斜走的光）
        paint();
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1);
        lp.topMargin = -room;
        blob.setTranslationZ(-1f);                    // 加在最后、画在最前面：不挪动微信自己那几个孩子的次序
        ((FrameLayout) footer).addView(blob, lp);
        parent.setClipChildren(false);                // 玻璃的上沿伸出输入栏，父容器不能把它裁掉
        Main.i("chat bar: attached, density=" + Ui.density + " dark=" + Ui.dark + " list=" + (list != null)
                + " shader=" + blob.shaderOk());
        return true;
    }

    /** 玻璃上铺的颜色：跟着深浅模式；Tune 改了数也重铺。 */
    private void paint() {
        darkSeen = Ui.dark;
        tuneSeen = Tune.generation;
        final int surface = Looks.barFill();
        for (int i = 0; i < SLOTS; i++) {
            if (i == END && sendShown) blob.fill(i, Ui.BRAND, Tune.f("bar.sendAlpha", 0.75f));
            else blob.fill(i, surface, 1f);
            blob.sheen(i, GlassSheen.GLASS);
        }
        blob.outline(Ui.dark ? 0 : 0x1F000000);
        blob.glass.blur(Ui.dpf(Looks.blurDp("bar.blobBlur", GlassBlobMath.BLUR_DP)));     // 引擎默认带 2dp 的糊，磨砂关着时去掉
        blob.merge(Ui.dpf(Tune.f("bar.merge", MERGE_DP)));
    }

    // ---------------------------------------------------------------- 每一帧开画之前核对一遍（都很便宜；没变就什么都不做）

    private void sync() {
        if (!resolve()) return;
        Ui.sync(footer.getContext());
        if (darkSeen != Ui.dark || tuneSeen != Tune.generation) paint();
        strip();
        measure();
        apply();
        extend();
    }

    /** 拿掉输入栏那几层不透明的底：竖排容器的整块底色、输入栏区里每一行自己的底图（带一条分隔线的那张）。 */
    private void strip() {
        Drawable d = stack.getBackground();
        if (d instanceof ColorDrawable && ((ColorDrawable) d).getColor() != 0) stack.setBackgroundColor(0);
        for (int i = 0; i < host.getChildCount(); i++) {
            View row = host.getChildAt(i);
            if (row.getBackground() != null && row.getVisibility() == View.VISIBLE && row instanceof LinearLayout) row.setBackground(null);
        }
    }

    private static final Object PLUS = "plus";
    private final ArrayList<View> joiners = new ArrayList<>();
    private boolean plusKnown, loneRight;

    private Ctl ctl(View v, View anchor, int slot) {
        Ctl c;
        if (nCtl < ctls.size()) c = ctls.get(nCtl);
        else ctls.add(c = new Ctl());
        nCtl++;
        c.v = v;
        c.anchor = anchor;
        c.slot = slot;
        c.edge = false;
        c.bx = c.by = 0f;
        c.bs = 1f;
        free(v);
        return c;
    }

    /** 一个正圆的键：玻璃直径 d，中心在 (cx, cy)（输入栏区的坐标）。调之前 r 里要是 anchor 排版排出来的位置。 */
    private void circle(int slot, View v, View anchor, float cx, float cy, float d, float ox, float oy, float scale) {
        Ctl c = ctl(v, anchor, slot);
        c.bx = cx - r.centerX();
        c.by = cy - r.centerY();
        c.bs = scale;
        c.cx = cx + ox;
        c.cy = cy + oy;
        set(slot, cx - d / 2f + ox, cy - d / 2f + oy, cx + d / 2f + ox, cy + d / 2f + oy);
        final int k = slot * 4;
        c.l = want[k];
        c.t = want[k + 1];
        c.r = want[k + 2];
        c.b = want[k + 3];
    }

    /**
     * 量一遍：哪些控件现在看得见，按作者 2026-12-04 给的比例排好，归到四块里。
     *
     *   语音键 44 正圆 ｜ 输入框 高 44、圆角 22，宽度吃掉剩下的（表情在它右端里面） ｜ 麦克风 34 正圆 ｜ 加号 44 正圆
     *   有字时最右那个换成发送键：34 正圆、微信绿、里面一个 20 的箭头。两边留 8，块和块之间留 6
     *   （屏宽 360 时正好是 8 + 44 + 6 + 204 + 6 + 34 + 6 + 44 + 8）。
     *   输入框里的字 16.5，左右内边距 14、上下 10。图标 22（微信的加号、语音、表情本来就是这么大；麦克风原来 18，放大到 22）。
     * 每个数都能当场改（Tune：bar.margin / bar.gap / bar.big / bar.small / bar.fieldH / bar.fieldR / bar.padX / bar.padY / bar.textSp / bar.micScale）。
     */
    private void measure() {
        icons.clear();
        fieldBox = sendKey = talkKey = micKey = edit = null;
        collect(host);
        for (int i = 0; i < SLOTS * 4; i++) want[i] = 0f;
        nCtl = 0;
        endSend = false;
        // 融合玻璃在输入栏里的位置：左上角 = 输入栏左上角往上 room
        V.rectIn(host, footer, r);
        final float ox = r.left, oy = r.top + room;
        final float W = host.getWidth();
        final float m = Ui.dpf(Tune.f("bar.margin", 8f)), gap = Ui.dpf(Tune.f("bar.gap", 6f));
        final float big = Ui.dpf(Tune.f("bar.big", 44f)), small = Ui.dpf(Tune.f("bar.small", 34f)), fh = Ui.dpf(Tune.f("bar.fieldH", 44f));
        final float iconScale = Tune.f("bar.iconScale", 1f);
        final View f = fieldBox != null ? fieldBox : talkKey;
        if (f == null || !V.rectIn(f, host, r)) return;
        final float fTop = r.top, fBot = r.bottom, fMid = r.centerX();

        // 认图标：输入框左边的是语音键；右边最靠外的是加号，其余的（表情）进输入框。
        // 加号认一次记一次（同时看到两个以上时最右的那个），之后只剩一个图标也不会认错
        View voice = null, plus = null, last = null;
        int rights = 0;
        float far = -1f;
        for (int i = 0; i < icons.size(); i++) {
            View v = icons.get(i);
            if (!V.rectIn(v, host, r)) continue;
            if (r.centerX() < fMid) {
                if (voice == null) voice = v;
                continue;
            }
            rights++;
            if (r.centerX() > far) {
                far = r.centerX();
                last = v;
            }
        }
        if (rights >= 2 && last != null) {
            if (last.getTag(R.id.stardust) != PLUS) last.setTag(R.id.stardust, PLUS);
            plusKnown = true;
        }
        loneRight = rights == 1 && !plusKnown && sendKey == null;
        joiners.clear();
        for (int i = 0; i < icons.size(); i++) {
            View v = icons.get(i);
            if (v == voice || !V.rectIn(v, host, r) || r.centerX() < fMid) continue;
            if (v.getTag(R.id.stardust) == PLUS || loneRight) plus = v;
            else joiners.add(v);
        }

        // 从右往左排：最右那一个（发送键或加号）→ 麦克风 → 剩下的归输入框
        float x = W - m, rowY = Float.NaN;
        if (sendKey != null && V.rectIn(sendKey, host, r)) {
            rowY = r.centerY();
            circle(END, sendKey, sendKey, x - small / 2f, rowY, small, ox, oy, 1f);
            x -= small + gap;
            endSend = true;
        } else if (plus != null && V.rectIn(plus, host, r)) {
            rowY = r.centerY();
            circle(END, plus, plus, x - big / 2f, rowY, big, ox, oy, iconScale);
            x -= big + gap;
        }
        if (micKey != null && V.rectIn(micKey, host, r)) {
            // 麦克风外面套着几层（听写时的底、提示字）：从“输入框那一层的直接孩子”整个挪，里面的东西一起走
            View mover = micKey;
            for (android.view.ViewParent p = micKey.getParent(); p instanceof View && p != host; p = p.getParent()) {
                if (((View) p).getParent() == fieldBox) {
                    mover = (View) p;
                    break;
                }
            }
            final float my = Float.isNaN(rowY) ? r.centerY() : rowY;
            circle(MIC, mover, micKey, x - small / 2f, my, small, ox, oy, Tune.f("bar.micScale", 1.22f));
            if (Float.isNaN(rowY)) rowY = my;
            x -= small + gap;
            if (mover != micKey && V.rectIn(micKey, mover, r)) {       // 缩放的支点放在图标正中，不然一放大就偏
                if (mover.getPivotX() != r.centerX()) mover.setPivotX(r.centerX());
                if (mover.getPivotY() != r.centerY()) mover.setPivotY(r.centerY());
            }
        }
        final float pillR = x;
        float pillL = m;
        if (voice != null && V.rectIn(voice, host, r)) {
            if (Float.isNaN(rowY)) rowY = r.centerY();
            circle(LEFT, voice, voice, m + big / 2f, r.centerY(), big, ox, oy, iconScale);
            pillL = m + big + gap;
        }
        // 输入框：一行时高 44（正好是胶囊），和两边的圆底对齐；字多了往上长
        float bot = Float.isNaN(rowY) ? fBot : Math.max(fBot, rowY + fh / 2f);
        float top = Math.min(fTop, bot - fh);
        if (pillR - pillL < fh) return;                 // 挤得放不下了（不该发生）：这一遍什么都不画
        set(FIELD, pillL + ox, top + oy, pillR + ox, bot + oy);
        final float capY = bot - fh / 2f;

        // 表情：坐在输入框右端的圆头正中（再有别的就往左排）
        float ex = pillR - fh / 2f, textR = pillR - Ui.dpf(Tune.f("bar.padX", 14f));
        for (int i = joiners.size() - 1; i >= 0; i--) {
            View v = joiners.get(i);
            if (!V.rectIn(v, host, r)) continue;
            Ctl c = ctl(v, v, FIELD);
            c.edge = true;
            c.bx = ex - r.centerX();
            c.by = capY - r.centerY();
            c.bs = iconScale;
            c.cx = ex + ox;
            c.cy = capY + oy;
            final float half = Math.max(r.width() / 2f + Ui.dpf(3f), Ui.dpf(18f));
            c.l = ex - half + ox;
            c.r = ex + half + ox;
            c.t = capY - fh / 2f + oy;
            c.b = capY + fh / 2f + oy;
            textR = ex - r.width() / 2f - Ui.dpf(2f);
            ex -= 2f * half;
        }
        if (f == talkKey) {
            // “按住 说话”：整条输入框都是它
            V.rectIn(talkKey, host, r);
            Ctl c = ctl(talkKey, talkKey, FIELD);
            c.bx = (pillL + textR) / 2f - r.centerX();
            c.by = (top + bot) / 2f - r.centerY();
            c.cx = (pillL + textR) / 2f + ox;
            c.cy = (top + bot) / 2f + oy;
            c.l = pillL + ox;
            c.r = textR + ox;
            c.t = top + oy;
            c.b = bot + oy;
        } else {
            shape(pillL, textR);
        }
        if (endSend != sendShown) {
            sendShown = endSend;
            blob.fill(END, endSend ? Ui.BRAND : Looks.barFill(), endSend ? Tune.f("bar.sendAlpha", 0.75f) : 1f);
        }
    }

    /**
     * 输入框里的字：微信的输入框比玻璃那一条宽（左边伸到语音键底下，右边伸到麦克风底下），用内边距把字收进玻璃里——
     * 左边离玻璃 14，右边到表情为止，上下各 10；字号 16.5。微信要是自己又改回去，一秒里最多跟它争几次，不死磕。
     */
    private void shape(float pillL, float textR) {
        if (!(edit instanceof android.widget.TextView) || !V.rectIn(edit, host, r)) return;
        final android.widget.TextView tv = (android.widget.TextView) edit;
        final int pl = Math.max(0, Math.round(pillL + Ui.dpf(Tune.f("bar.padX", 14f)) - r.left));
        final int pr = Math.max(0, Math.round(r.right - textR));
        final int pv = Ui.dp(Tune.f("bar.padY", 10f));
        final float sp = Tune.f("bar.textSp", 16.5f);
        final float px = sp * tv.getResources().getDisplayMetrics().scaledDensity;
        final boolean pad = tv.getPaddingLeft() != pl || tv.getPaddingRight() != pr || tv.getPaddingTop() != pv || tv.getPaddingBottom() != pv;
        final boolean size = sp > 0f && Math.abs(tv.getTextSize() - px) > 0.6f;
        if (!pad && !size) return;
        final long now = android.os.SystemClock.uptimeMillis();
        if (now - fightT > 1000L) {
            fightT = now;
            fights = 0;
        }
        if (fights++ > 6) return;
        if (pad) tv.setPadding(pl, pv, pr, pv);
        if (size) tv.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, px);
    }

    /**
     * 这个控件要跟着玻璃鼓起来、被拖出去：从它往上一直到输入栏，每一层都不许裁孩子，不然拖出自己那一格的那一半就没了
     * （作者 2026-12-04 指出的：拖拽时图标只剩一半）。每个控件只办一次。
     */
    private void free(View v) {
        if (v.getTag(R.id.stardust_free) != null) return;
        v.setTag(R.id.stardust_free, Boolean.TRUE);
        for (android.view.ViewParent p = v.getParent(); p instanceof ViewGroup; p = p.getParent()) {
            ViewGroup g = (ViewGroup) p;
            g.setClipChildren(false);
            g.setClipToPadding(false);
            if (g == footer) break;
        }
    }

    private void set(int slot, float l, float t, float rr, float b) {
        int k = slot * 4;
        want[k] = Math.round(l);
        want[k + 1] = Math.round(t);
        want[k + 2] = Math.round(rr);
        want[k + 3] = Math.round(b);
    }

    private void collect(View v) {
        if (v.getVisibility() != View.VISIBLE || v.getAlpha() < 0.5f || v.getWidth() <= 0 || v.getHeight() <= 0) return;
        if (v instanceof ImageButton) {
            icons.add(v);
            return;
        }
        if (V.nameHas(v, "SpeechInputLayout")) {          // 输入框里的麦克风（听写）
            micKey = v;
            return;
        }
        if (v instanceof EditText) {
            edit = v;
            // 输入框：往上找到带着底图的那一层（圆角灰底），玻璃照它的大小铺，底图拿掉
            View box = v;
            for (View cur = v; cur != host && cur.getParent() instanceof View; cur = (View) cur.getParent()) {
                if (cur.getBackground() != null) {
                    box = cur;
                    cur.setBackground(null);
                    break;
                }
                if (cur.getTag(R.id.stardust) == Boolean.TRUE) {
                    box = cur;
                    break;
                }
                if (cur.getWidth() > v.getWidth() + Ui.dp(40)) break;
            }
            box.setTag(R.id.stardust, Boolean.TRUE);       // 底图已经拿掉了，下一遍照这个记号认
            fieldBox = box;
            return;
        }
        if (v instanceof Button) {
            // “按住 说话”和“发送”：各自一块，自己的底图拿掉。发送键是带微信绿的玻璃
            CharSequence t = ((Button) v).getText();
            boolean send = t != null && (t.toString().contains("发送") || t.toString().equalsIgnoreCase("send"));
            if (v.getBackground() != null) v.setBackground(null);
            if (send) {
                sendKey = v;
                // 发送键照作者给的样子：一个圆里一个箭头。字还留着（读屏、认它是不是发送键都靠这两个字），只是不画
                if (Tune.f("bar.sendIcon", 1f) > 0.5f) {
                    if (((Button) v).getCurrentTextColor() != 0) ((Button) v).setTextColor(0);
                    if (!(v.getForeground() instanceof Arrow)) v.setForeground(new Arrow());
                }
            } else {
                talkKey = v;
            }
            return;
        }
        if (v.getClass() == View.class && v.getBackground() instanceof BitmapDrawable) {
            v.setVisibility(View.INVISIBLE);      // 输入框右侧盖在字上的那块渐隐遮片：颜色是原来灰底的，放在玻璃上是一团黑
            return;
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) collect(g.getChildAt(i));
        }
    }

    /** 把量出来的四块交给融合玻璃：头一回直接摆好；之后变了就弹过去（带过冲），新出现的从旁边那块里长出来，没了的缩回去。 */
    private void apply() {
        // 融合玻璃自己的大小：输入栏区 + 下面那条空白，上下各多 room
        int h = host.getHeight() + 2 * room;
        for (int i = 1; i < stack.getChildCount(); i++) {
            View k = stack.getChildAt(i);
            if (V.nameHas(k, "ChatFooterBottom")) break;
            if (k.getVisibility() != View.GONE) h += k.getHeight();
        }
        ViewGroup.LayoutParams lp = blob.getLayoutParams();
        if (lp.height != h) {
            lp.height = h;
            blob.setLayoutParams(lp);
        }
        final float fieldR = Ui.dpf(Tune.f("bar.fieldR", 22f));
        for (int i = 0; i < SLOTS; i++) {
            int k = i * 4;
            float w = want[k + 2] - want[k], hh = want[k + 3] - want[k + 1];
            boolean on = w > 0f && hh > 0f;
            boolean same = on == shown[i] && want[k] == have[k] && want[k + 1] == have[k + 1] && want[k + 2] == have[k + 2] && want[k + 3] == have[k + 3];
            if (same && placed) continue;
            float cx = (want[k] + want[k + 2]) / 2f, cy = (want[k + 1] + want[k + 3]) / 2f;
            float rad = i == FIELD ? Math.min(fieldR, Math.min(w, hh) / 2f) : Math.min(w, hh) / 2f;
            if (on) {
                if (!placed) {
                    blob.snap(i, cx, cy, w, hh, rad);
                } else if (!shown[i]) {
                    // 从哪长出来：麦克风从输入框右端里挤出来；别的从自己的位置原地长大
                    float fx = cx, fy = cy;
                    if (i == MIC && shown[FIELD]) fx = have[FIELD * 4 + 2] - hh / 2f;
                    blob.show(i, fx, fy).place(i, cx, cy, w, hh, rad);
                } else {
                    // 微信自己排版换了位置（切语音 / 键盘、输入框变宽变窄）：稳稳地挪过去，不过冲——过冲会蹭到旁边那块、吸一下
                    blob.place(i, cx, cy, w, hh, rad, Tune.f("bar.moveK", 420f), 1f);
                }
            } else if (shown[i]) {
                float tx = (have[k] + have[k + 2]) / 2f, ty = (have[k + 1] + have[k + 3]) / 2f;
                // 麦克风没了（开始打字）：缩回输入框右端里去
                if (i == MIC && want[FIELD * 4 + 2] > want[FIELD * 4]) tx = want[FIELD * 4 + 2] - (have[k + 3] - have[k + 1]) / 2f;
                blob.hide(i, tx, ty);
            }
            shown[i] = on;
            System.arraycopy(want, k, have, k, 4);
        }
        if (!placed && blob.getWidth() > 0) placed = true;
        ride();              // 挪过去的控件每一遍都摆一次（玻璃不动的时候它自己不重画，不会替我们叫）
    }

    /**
     * 坐在玻璃上的微信控件跟着各自那一块动：先挪到这个比例里它该在的位置，再加上这一块鼓多大它放多大、这一块被拖歪了它跟着挪。
     * 每一遍排版后跑一次，融合玻璃重画的那些帧里也跑。
     */
    private void ride() {
        for (int n = 0; n < nCtl; n++) {
            final Ctl c = ctls.get(n);
            final int i = c.slot, k = i * 4;
            final float w = have[k + 2] - have[k], h = have[k + 3] - have[k + 1];
            if (w <= 0f || h <= 0f || !shown[i]) {
                put(c.v, c.bx, c.by, c.bs, c.bs);
                continue;
            }
            final float restX = (have[k] + have[k + 2]) / 2f, restY = (have[k + 1] + have[k + 3]) / 2f;
            final float bw = Math.max(1f, blob.baseWidth(i)), bh = Math.max(1f, blob.baseHeight(i));
            float sx = Math.max(0f, Math.min(1.6f, blob.halfWidth(i) * 2f / bw));
            final float sy = Math.max(0f, Math.min(1.6f, blob.halfHeight(i) * 2f / bh));
            final float dx = blob.x(i) - restX, dy = blob.y(i) - restY;
            final float offY = c.cy - restY;
            if (c.edge) {
                // 贴着输入框右端：右端走到哪它跟到哪（输入框变宽变窄的那一下不把它压扁）
                final float edge = blob.x(i) + blob.halfWidth(i) - have[k + 2];
                put(c.v, c.bx + edge, c.by + dy + offY * (sy - 1f), c.bs * sy, c.bs * sy);
                continue;
            }
            if (i == FIELD) sx = sy;                    // “按住 说话”的字：不跟着横向拉扁
            // 控件离这一块中心有多远，就按同一个倍数被带着走多远
            final float offX = c.cx - restX;
            put(c.v, c.bx + dx + offX * (sx - 1f), c.by + dy + offY * (sy - 1f), c.bs * sx, c.bs * sy);
        }
    }

    private static void put(View v, float tx, float ty, float sx, float sy) {
        if (Math.abs(v.getTranslationX() - tx) > 0.01f) v.setTranslationX(tx);
        if (Math.abs(v.getTranslationY() - ty) > 0.01f) v.setTranslationY(ty);
        if (Math.abs(v.getScaleX() - sx) > 0.0005f) v.setScaleX(sx);
        if (Math.abs(v.getScaleY() - sy) > 0.0005f) v.setScaleY(sy);
    }

    // ---------------------------------------------------------------- 旁听触摸：手指按在哪一块上，哪一块 duang

    /** 返回 true = 这次触摸已经直接交给某个被挪过的控件了。 */
    private boolean touch(MotionEvent e) {
        if (blob == null || failed) return false;
        final int a = e.getActionMasked();
        if (a == MotionEvent.ACTION_DOWN) {
            pressed = -1;
            grabbed = null;
            if (!blob.isShown() || blob.getWindowVisibility() != View.VISIBLE) return false;
            blob.getLocationOnScreen(at);
            float x = e.getRawX() - at[0], y = e.getRawY() - at[1];
            for (int i = 0; i < SLOTS; i++) {
                int k = i * 4;
                if (shown[i] && x >= have[k] && x <= have[k + 2] && y >= have[k + 1] && y <= have[k + 3]) {
                    pressed = i;
                    blob.press(i, x, y);
                    break;
                }
            }
            // 落在哪个被挪过的控件上：圆的键、表情先认，“按住 说话”那一整条最后
            for (int pass = 0; pass < 2 && grabbed == null; pass++) {
                for (int n = 0; n < nCtl; n++) {
                    final Ctl c = ctls.get(n);
                    final boolean wide = c.slot == FIELD && !c.edge;
                    if (wide != (pass == 1) || !c.v.isShown() || x < c.l || x > c.r || y < c.t || y > c.b) continue;
                    grabbed = c.v;
                    grabAnchor = c.anchor;
                    gl = c.l;
                    gt = c.t;
                    gr = c.r;
                    gb = c.b;
                    break;
                }
            }
        } else if (pressed >= 0) {
            if (a == MotionEvent.ACTION_MOVE) {
                blob.getLocationOnScreen(at);
                blob.drag(pressed, e.getRawX() - at[0], e.getRawY() - at[1]);
            } else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
                blob.unpress(pressed);
                pressed = -1;
            }
        }
        if (grabbed == null) return false;
        try {
            forward(e);
        } catch (Throwable t) {
            Main.w("chat bar: forwarding a touch failed: " + t);
        }
        if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) grabbed = grabAnchor = null;
        return true;
    }

    /**
     * 把这次触摸直接交给被挪过的控件。它是用位移挪过去的，微信按排版分发触摸时找不到它（会落到输入框或者旁边的空当上），
     * 所以绕开分发，换算成它自己的坐标递给它。手指还在这一块玻璃的范围里时，一律算作按在键上（玻璃比键本身大一圈）。
     */
    private void forward(MotionEvent e) {
        final View t = grabbed;
        if (!t.isAttachedToWindow()) return;
        mat.reset();
        t.transformMatrixToGlobal(mat);
        if (!mat.invert(inv)) return;
        pt[0] = e.getRawX();
        pt[1] = e.getRawY();
        inv.mapPoints(pt);
        blob.getLocationOnScreen(at);
        final float x = e.getRawX() - at[0], y = e.getRawY() - at[1];
        if (x >= gl && x <= gr && y >= gt && y <= gb) {
            float al = 0f, au = 0f, ar = t.getWidth(), ab = t.getHeight();
            if (grabAnchor != null && grabAnchor != t && V.rectIn(grabAnchor, t, r)) {
                al = r.left;
                au = r.top;
                ar = r.right;
                ab = r.bottom;
            }
            pt[0] = Math.max(al + 1f, Math.min(ar - 1f, pt[0]));
            pt[1] = Math.max(au + 1f, Math.min(ab - 1f, pt[1]));
        }
        final MotionEvent c = MotionEvent.obtain(e);
        try {
            c.setLocation(pt[0], pt[1]);
            t.dispatchTouchEvent(c);
        } finally {
            c.recycle();
        }
    }

    /** 发送键里的箭头：白色，朝上，20dp 见方。 */
    private static final class Arrow extends Drawable {
        private final android.graphics.Paint p = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.Path path = new android.graphics.Path();

        Arrow() {
            p.setStyle(android.graphics.Paint.Style.STROKE);
            p.setStrokeCap(android.graphics.Paint.Cap.ROUND);
            p.setStrokeJoin(android.graphics.Paint.Join.ROUND);
            p.setColor(0xFFFFFFFF);
        }

        @Override
        public void draw(android.graphics.Canvas c) {
            final android.graphics.Rect b = getBounds();
            final float s = Ui.dpf(Tune.f("bar.sendIconDp", 20f)), cx = b.exactCenterX(), cy = b.exactCenterY();
            p.setStrokeWidth(s * 0.115f);
            path.rewind();
            path.moveTo(cx, cy + s * 0.36f);
            path.lineTo(cx, cy - s * 0.36f);
            path.moveTo(cx - s * 0.30f, cy - s * 0.06f);
            path.lineTo(cx, cy - s * 0.36f);
            path.lineTo(cx + s * 0.30f, cy - s * 0.06f);
            c.drawPath(path, p);
        }

        @Override
        public void setAlpha(int alpha) {
            p.setAlpha(alpha);
        }

        @Override
        public void setColorFilter(android.graphics.ColorFilter cf) {
            p.setColorFilter(cf);
        }

        @Override
        public int getOpacity() {
            return android.graphics.PixelFormat.TRANSLUCENT;
        }
    }

    /** 聊天内容往下伸到输入栏底下，伸多少 = 输入栏区加它下面那条空白的高度；列表的下留白加同样多。 */
    private void extend() {
        int ext = host.getHeight();
        for (int i = 1; i < stack.getChildCount(); i++) {
            View k = stack.getChildAt(i);
            if (V.nameHas(k, "ChatFooterBottom")) break;
            if (k.getVisibility() != View.GONE) ext += k.getHeight();
        }
        ViewGroup.LayoutParams lp = footer.getLayoutParams();
        if (lp instanceof ViewGroup.MarginLayoutParams) {
            ViewGroup.MarginLayoutParams m = (ViewGroup.MarginLayoutParams) lp;
            if (m.topMargin != -ext) {
                m.topMargin = -ext;
                footer.setLayoutParams(m);
            }
        }
        if (list != null) {
            int cur = list.getPaddingBottom();
            if (listSet < 0 || cur != listSet) listBase = cur;      // 不是我设的那个数：微信自己改过，记作它的本来值
            int set = listBase + ext;
            if (cur != set) {
                list.setPadding(list.getPaddingLeft(), list.getPaddingTop(), list.getPaddingRight(), set);
                if (list instanceof ViewGroup) ((ViewGroup) list).setClipToPadding(false);
            }
            listSet = set;
        }
    }
}
