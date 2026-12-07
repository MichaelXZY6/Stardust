package dev.xiao.stardust;

import android.app.Activity;
import android.graphics.Outline;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.util.Log;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.ViewTreeObserver;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.LinearLayout;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.WeakHashMap;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * 聊天页的输入栏。微信的按钮、输入框、加号面板、表情面板一个不换（功能都是它自己的），只管它们长什么样、摆在哪：
 *   1. 输入栏那几层不透明的底色拿掉；
 *   2. 聊天内容往下伸到输入栏底下（给输入栏一个负的上边距：排版时它少占这么多地方，内容那一层就长这么多，输入栏自己的位置不变；
 *      再把列表的下留白加回来，最后一条消息照样停在输入栏上方）；
 *   3. 在按钮、输入框背后放一块融合玻璃（引擎的 GlassBlob，最多四块）：语音键、输入框、最右那一个（加号；有字时变成发送键），
 *      还有一块留给弹出的页面。表情、麦克风都坐在输入框里面。
 *      大小和间距照作者 2026-12-04 给的比例（见 measure）：微信自己排的位置不合这个比例，所以控件是“挪过去”的（只改位移，不动它的排版），
 *      挪过的控件手指按不准原来的位置，这里把落在它那块玻璃上的触摸直接交给它（touch / forward）；
 *   4. 手感：手指按在哪一块上，哪一块鼓起、跟手拉伸、松手回弹（duang），上面微信自己的图标跟着一起动。
 *      触摸照旧归微信的控件，这里只是旁听（挂在页面的触摸入口上），不抢、不拦。
 * 哪里是按钮、哪里是输入框是照控件的种类认的，不靠微信那些会随版本变的编号。
 *
 * 2026-12-05 作者看了一段别人做的液态玻璃微信的视频，照着提的四样：
 *   甲 字多了一行装不下：几颗键和输入框融成一整块，字排在上面，键留在底下那一排（见 measure 的“融成一块”）。
 *   乙 切语音 / 键盘：只有输入框自己上下弹一下、被点的那颗键鼓一下，别的不动。
 *   丙 点加号：加号那颗圆自己长大成一页，里面是微信的加号面板；它原来的位置让给输入框。点表情：从输入框里的表情键上长出一页，
 *      里面是微信的表情面板。输入栏留在屏幕最底下不动，聊天内容也不动，页面浮在上面（见 pop / panel）。弹簧带过冲，不是匀速。
 *   丁 这一页和融成的大块，圆角走引擎 GlassShape 的连续曲率（Volume 里把那条曲线加进了着色器的距离）；页面里的内容也按同一条轮廓裁。
 *
 * 2026-12-05 晚 作者看了上面这一版说“你做的一般，直接用我的吧”：排版尺寸、四种样子（空 / 有字 / 多行 / 按住说话）、弹簧、
 *   加号卡片、表情卡片、触摸手感，全部照他 原工程 工程里的 GlassDemoWx.java 搬（数字见下面那一组常量，和他那份开头的注释一一对应）。
 *   和他那份不同的只有一处：里面的输入框、按钮、两张卡片的内容还是微信自己的（功能要靠它们），这里只管把它们摆到他定的位置上。
 *
 * 2026-12-05 下午 作者装上之后提了三样（“一抽一抽的”“加号出来的窗口很小，做的和表情的一样大”“不可以左右滑动了，被 duang 吞掉了”），
 *   并且要“完全按照”测试页（GlassDemoWx）来：
 *   一抽一抽  录像逐帧量过：微信是在“画”的那一步才挪面板的，开画之前量到的永远是上一帧的位置，输入栏的补偿就晚一帧——
 *             面板这一帧挪多少，输入栏和聊天内容就错开多少（最多一百七十像素）：开的时候被带上去，收的时候沉下去，停了才回来。
 *             现在在画的那一步里再量一次、当场补上（lateFix）；补不上时退一步按上一帧的速度往前估一帧（audit）。
 *   一样大    加号那张卡片和表情那张同宽同高，微信那一页原样大小放在正中。
 *   左右滑    卡片里横着滑：玻璃马上松手，触摸全归微信那一页（翻页、滑表情）；竖着拖加号那张还是整块跟手。
 *   照测试页  手指一点加号 / 表情，玻璃卡片马上长，不等微信把那一页亮出来（intent）；加号卡片开着点表情 = 收加号、就地长表情；
 *             表情卡片从手指点的那一点长出来；卡片里的内容用弹簧淡入淡出（开 300、关 700）。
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
    /**
     * 四块各管什么：语音键、输入框（表情、麦克风在里面）、表情那一页（bar.micIn 设成 0 时平时是单放的麦克风）、
     * 最右那一个（加号或发送键；加号那一页就是它自己长大的）。
     */
    private static final int LEFT = 0, FIELD = 1, MIC = 2, END = 3, SLOTS = 4;
    /** 手指落下时先看哪一块：小的键先认，输入框那一大块最后（融成一块之后几颗键都在它里面）。 */
    private static final int[] ORDER = {END, MIC, LEFT, FIELD};
    /**
     * 融合的软硬（dp）。引擎默认 8：两块之间的缝小于它的一半（4dp）就算“连上了”，连上、断开各 duang 一下。
     * 微信输入栏里几块之间的缝正好 4dp，卡在线上——切换语音 / 键盘、出发送键时稍微一动就连上又断开，看着像抽了一下
     * （作者 2026-12-04：“引力有点大，吸了一下”）。调到 5：平时各是各的，按下鼓起来那一下才融。
     */
    private static final float MERGE_DP = 6f;

    // ---- 排版尺寸、弹簧：照作者那份 GlassDemoWx（原工程“玻璃测试”里的「微信式输入区」）原样搬来。2026-12-05 作者：“直接用我的吧” ----
    private static final float SIDE_DP = 8f, GAP_DP = 6f, ROW_DP = 44f, FIELD_R_DP = 22f;
    private static final float TEXT_PAD_L_DP = 14f, TEXT_PAD_V_DP = 11f, TEXT_ICON_GAP_DP = 6f, ICON_DP = 22f, MIC_ICON_DP = 20f;
    private static final float EMOJI_RIGHT_DP = 21.5f, ICON_STEP_DP = 33f;
    private static final float SEND_W_DP = 46f, SEND_H_DP = 28f, SEND_INSET_DP = 8f, SEND_EMOJI_DP = 19f;
    private static final float PANEL_PAD_TOP_DP = 2f, PANEL_OVERLAP_DP = 6f;
    private static final float CARD_W_DP = 300f, CARD_H_DP = 188f, EMOJI_H_DP = 196f, CARD_R_DP = 28f, CARD_GAP_DP = 8f;
    private static final float EXPAND_STEP_DP = 40f;
    private static final float CARD_OPEN_K = 420f, CARD_OPEN_Z = 0.62f, CARD_CLOSE_K = 600f, CARD_CLOSE_Z = 1f;
    private static final float GROW_K = 420f, GROW_Z = 0.62f, ICON_K = 500f, ICON_Z = 1f, SEND_K = 520f, SEND_Z = 0.6f, TEXT_K = 420f, TEXT_Z = 1f;
    /** 输入区的样子：空着、有字、多行、按住说话。 */
    private static final int EMPTY = 0, TYPED = 1, MULTI = 2, TALK = 3;
    /** 一个被挪动的微信控件怎么跟：跟着自己那块玻璃（语音、加号）；定在算好的位置（表情、麦克风、发送、多行时的语音）；“按住 说话”。 */
    private static final int K_BLOB = 0, K_FIXED = 1, K_TALK = 2;
    private int mode = -1;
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
                    TopBar.touch((Activity) p.thisObject, (MotionEvent) p.args[0]);      // 主页顶栏那几颗玻璃的手感（只旁听）
                    boolean eaten = false;
                    for (int i = 0; i < LIVE.size(); i++) eaten |= LIVE.get(i).touch((MotionEvent) p.args[0]);
                    if (eaten) p.setResult(Boolean.TRUE);        // 这次触摸已经直接交给被挪过的那个控件了，不再走微信自己的分发
                }
            });
        }
    }

    private final ViewGroup footer;
    private ViewGroup stack, host, parent;  // 竖排容器、输入栏区、输入栏和聊天内容共同的上一层
    private View content, list, bottom;     // 聊天内容、消息列表、放面板的那一格（ChatFooterBottom）
    private GlassBlob blob;
    private ViewSource source;
    private final RectF r = new RectF();
    private int room;                        // 融合玻璃上下各多出来的一截（阴影）
    private int listBase = -1, listSet = -1;
    private boolean failed, darkSeen, skip;
    private int skips;
    private int tuneSeen = -1;

    // 这一遍量出来的四块（融合玻璃自己的坐标）：l, t, r, b；w <= 0 = 这一块现在没有
    private final float[] want = new float[SLOTS * 4], have = new float[SLOTS * 4];
    private final boolean[] shown = new boolean[SLOTS];
    /** 这一块现在是一张弹出的页面（不是键）。 */
    private final boolean[] page = new boolean[SLOTS], pageWas = new boolean[SLOTS];
    private final int[] fillKind = {-1, -1, -1, -1};
    private boolean placed;

    /**
     * 一个被这里重新摆过位置的微信控件：坐在某一块玻璃上，跟着这一块一起鼓、一起晃。
     * 微信排版排出来的位置不变，这里只加位移和缩放；所以量位置一律量“排版排出来的”（V.rectIn），不会和自己加的位移打架。
     */
    private static final class Ctl {
        int seenEdge = Integer.MIN_VALUE, seenGap = Integer.MIN_VALUE;   // 核对用：上一次打出来的数
        View v;             // 被挪动、缩放的那个视图
        View anchor;        // 它里面真正的那个键（一般就是它自己；麦克风是外面一层带着里面的图标一起挪）
        int slot;
        boolean rider;      // 坐在输入框那一块里（表情、麦克风、“按住 说话”；融成一块之后语音键、加号也是）
        boolean wide;       // “按住 说话”：整条都是它，认触摸时排在最后
        float lx, ly;       // 排版排出来的中心（输入栏区的坐标）
        float tx, ty;       // 该在的中心（输入栏区的坐标）
        float bs;           // 图标放大倍数
        float cx, cy;       // 该在的中心（融合玻璃的坐标）
        float l, t, r, b;   // 手指落在这个范围里（融合玻璃的坐标）= 按的是它
        int kind;           // K_BLOB / K_FIXED / K_TALK
        boolean emoji;      // 表情键
        float alpha = 1f;   // 该有几成不透明（弹簧过去）；0 = 现在不该看见、也不接触摸
    }

    /** 一个被挪动的控件身上的几根弹簧：横向挪位（排版一步到位，用位移补上差的那截）、透明度、大小。 */
    private static final class Anim {
        final GlassBlobMath.Spring slide = new GlassBlobMath.Spring(0f, GROW_K, 1f, 0.3f);
        final GlassBlobMath.Spring alpha = new GlassBlobMath.Spring(1f, ICON_K, ICON_Z, 0.004f);
        final GlassBlobMath.Spring scale = new GlassBlobMath.Spring(1f, ICON_K, ICON_Z, 0.004f);
        float lastX = Float.NaN;
    }

    private final WeakHashMap<View, Anim> anims = new WeakHashMap<>();
    // 字（微信的输入框）：换样子时一步排到位，用位移弹簧补上差的那截（不过冲，字不晃）
    private final GlassBlobMath.Spring textSX = new GlassBlobMath.Spring(0f, TEXT_K, TEXT_Z, 0.3f), textSY = new GlassBlobMath.Spring(0f, TEXT_K, TEXT_Z, 0.3f);
    private float textX = Float.NaN, textY;
    private boolean textCut;
    private final android.graphics.Rect clipR = new android.graphics.Rect();
    // 触摸：这一下归谁
    private static final int R_NONE = 0, R_CARD = 1, R_EAT = 2;
    private int route;
    private boolean blobTook, cardCancelled, cardEat;
    private float downX, downY;

    private Anim anim(View v) {
        Anim a = anims.get(v);
        if (a == null) anims.put(v, a = new Anim());
        return a;
    }

    private final ArrayList<Ctl> ctls = new ArrayList<>();
    private int nCtl;
    private final ArrayList<View> icons = new ArrayList<>();
    private View fieldBox, sendKey, talkKey, micKey, edit, plusView;
    private boolean endSend, sendShown;
    private final int[] at = new int[2];
    // 正直接交给某个控件的这次触摸
    private View grabbed, grabAnchor;
    private float gl, gt, gr, gb;
    private final android.graphics.Matrix mat = new android.graphics.Matrix(), inv = new android.graphics.Matrix();
    private final float[] pt = new float[2];
    private long fightT;
    private int fights;

    // ---- 融成一块、切语音的那一弹 ----
    private boolean merged, talkWas, fading;
    private long modeAt;
    private int textGen, textSeen = -1;
    private float textWidthSeen;
    private boolean textOver;
    private boolean easing;
    private float dt = 0.016f;
    private long frameT;

    // ---- 弹出的页面 ----
    private int popKind;                     // 0 没开；1 加号那一页；2 表情那一页
    private int popSlot = -1;                // 页面是哪一块玻璃
    private long popAt;
    private float panelP, shiftY;            // 面板在屏幕里露出多高；输入栏现在往下沉了多少
    private boolean sunk, popLayout;         // 输入栏沉在底下（或者正在浮回去）；聊天内容现在按“页面开着”的排法
    private final GlassBlobMath.Spring lift = new GlassBlobMath.Spring(0f, 380f, 0.85f, 0.5f);
    private float emojiX = Float.NaN, emojiY;
    private boolean dressed;
    private final Clip clip = new Clip();
    private final ArrayList<Object[]> bared = new ArrayList<>();
    private long bareUntil, noteT;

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
        blobTook = false;
        route = R_NONE;
    }

    @Override
    public boolean onPreDraw() {
        if (failed) return true;
        skip = false;
        try {
            sync();
        } catch (Throwable t) {
            failed = true;
            Main.e("chat bar: giving up on this footer", t);
            try {
                undo();
            } catch (Throwable ignored) {
            }
        }
        // 这一遍改了排版（页面开 / 关时聊天内容那一层要换个高度）：这一帧不画，等排完再画，不然闪一帧排错的
        if (skip && skips < 3) {
            skips++;
            return false;
        }
        skips = 0;
        return true;
    }

    /** 出了错不再管这一条输入栏：把挪过的东西放回原处，微信自己照常用。 */
    private void undo() {
        unfit();
        if (wideView != null) margins(wideView, wideBaseL, wideBaseR);
        if (host != null) host.setTranslationY(0f);
        if (list != null) list.setTranslationY(0f);
        if (plusView != null) {
            plusView.setAlpha(1f);
            plusView.setRotation(0f);
        }
        if (stack != null) {
            for (int i = 1; i < stack.getChildCount(); i++) {
                final View k = stack.getChildAt(i);
                if (k == bottom) break;
                k.setTranslationY(0f);
            }
        }
        if (list != null && list.getParent() instanceof View && ((View) list.getParent()).getParent() instanceof ViewGroup)
            ((ViewGroup) ((View) list.getParent()).getParent()).setClipChildren(true);
        if (bottom != null) bottom.setAlpha(1f);
        undress();
        restoreBacks();
    }

    // ---------------------------------------------------------------- 找到各个部分

    private boolean resolve() {
        if (host != null) return true;
        if (footer.getWidth() <= 0 || !(footer.getParent() instanceof LinearLayout) || !(footer instanceof FrameLayout)) return false;
        View bt = V.find(footer, v -> V.nameHas(v, "ChatFooterBottom"));
        if (bt == null || !(bt.getParent() instanceof LinearLayout)) return false;
        ViewGroup st = (ViewGroup) bt.getParent();
        if (st.getChildCount() < 2 || !(st.getChildAt(0) instanceof ViewGroup)) return false;
        ViewGroup pr = (ViewGroup) footer.getParent();
        View c = null;
        for (int i = 0; i < pr.getChildCount(); i++) {
            View k = pr.getChildAt(i);
            if (k != footer && V.nameHas(k, "ChattingContent")) c = k;
        }
        if (c == null) return false;
        stack = st;
        host = (ViewGroup) st.getChildAt(0);
        parent = pr;
        bottom = bt;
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
        // 手感用 GlassBlob 自己那套（按下鼓起、跟手、回弹，按一块会碰到旁边的）：照作者那份，不设 quiet、不自己算跟手
        blob.onContent((cv, b) -> ride());
        Volume.attach(blob);                          // 立体那一层（斜面明暗、色散、贴地影、跟倾斜走的光）、连续曲率的圆角
        paint();
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1);
        lp.topMargin = -room;
        blob.setTranslationZ(-1f);                    // 加在最后、画在最前面：不挪动微信自己那几个孩子的次序
        ((FrameLayout) footer).addView(blob, lp);
        // 画的那一步里再核对一次位置用的小视图（见 lateFix）。排在融合玻璃前面：玻璃录底图时，位置已经是补过的
        lateView = new View(footer.getContext()) {
            @Override
            protected void onDraw(android.graphics.Canvas c) {
                lateFix();
            }
        };
        lateView.setTranslationZ(-2f);
        ((FrameLayout) footer).addView(lateView, ((FrameLayout) footer).indexOfChild(blob), new FrameLayout.LayoutParams(1, 1));
        pr.setClipChildren(false);                    // 玻璃的上沿伸出输入栏，父容器不能把它裁掉
        Main.i("chat bar: attached, density=" + Ui.density + " dark=" + Ui.dark + " list=" + (list != null)
                + " shader=" + blob.shaderOk() + " build=" + BUILD + " bar#" + Integer.toHexString(System.identityHashCode(this)));
        return true;
    }

    /**
     * 卡片上铺的颜色：和长按菜单那张卡片同一个底色（#1C1C1E / #FAFAFA），比它稍厚一点（那张有 5dp 的磨砂，融合玻璃这一层只有 2dp）。
     * 后面的聊天内容还透得过来、边上看得到折射，上面的图标和字也读得清。card.fill 0 = 和输入栏一样薄。
     */
    private static int pageFill() {
        final float a = Tune.f("card.fill", 0f);
        return Ui.dark ? Ui.alpha(0xFF1C1C1E, a) : Ui.alpha(0xFFFAFAFA, a);
    }

    /** 玻璃上铺的颜色：跟着深浅模式；Tune 改了数也重铺。 */
    private void paint() {
        darkSeen = Ui.dark;
        tuneSeen = Tune.generation;
        // 每块各画一笔的边缘光：默认不画了（作者 2026-12-05 嫌高光怪；它和着色器里那圈细亮边叠成两圈，也不跟着融合后的轮廓走）。
        // bar.sheen 给个大于 0 的数能要回来（就是那一笔的强度，原来是 0.45）
        final float sheen = Tune.f("bar.sheen", 0f);
        if (sheen > 0.01f) GlassSheen.KEY_STRENGTH = sheen;
        for (int i = 0; i < SLOTS; i++) {
            fillKind[i] = -1;
            blob.sheen(i, sheen > 0.01f ? GlassSheen.GLASS : null);
        }
        fills();
        blob.outline(Looks.ring());
        blob.glass.blur(Ui.dpf(Looks.blurDp("bar.blobBlur", GlassBlobMath.BLUR_DP)));     // 引擎默认带 2dp 的糊，磨砂关着时去掉
        blob.merge(Ui.dpf(Tune.f("bar.merge", MERGE_DP)));
    }

    /** 每块该铺哪种颜色：发送键是微信绿，页面是厚一点的底，其余是输入栏那层薄的。变了才重铺。 */
    private void fills() {
        for (int i = 0; i < SLOTS; i++) {
            final int kind = page[i] && Tune.f("card.fill", 0f) > 0.01f ? 2 : 0;
            if (kind == fillKind[i]) continue;
            fillKind[i] = kind;
            if (kind == 1) blob.fill(i, Ui.BRAND, Tune.f("bar.sendAlpha", 0.75f));
            else if (kind == 2) blob.fill(i, pageFill(), 1f);
            else blob.fill(i, Looks.barFill(), 1f);
        }
    }

    // ---------------------------------------------------------------- 每一帧开画之前核对一遍（都很便宜；没变就什么都不做）

    private void sync() {
        if (!resolve()) return;
        Ui.sync(footer.getContext());
        if (darkSeen != Ui.dark || tuneSeen != Tune.generation) paint();
        final long now = android.os.SystemClock.uptimeMillis();
        dt = Math.min(0.034f, Math.max(0.004f, (now - frameT) / 1000f)) * Main.speed();   // 快慢（作者 2026-12-05：0.6 倍）
        frameT = now;
        easing = false;
        frameSeq++;
        strip();
        pop(now);
        measure(now);
        apply(now);
        extend();
        panel(now);
        if (easing || lift.moving() || fading) footer.postInvalidateOnAnimation();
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
    // 坐在输入框右端里面的那几个（从右往左）：视图、里面真正的键、放大倍数、占的半宽、排版排出来的中心
    private final View[] inV = new View[4], inA = new View[4];
    private final float[] inS = new float[4], inHalf = new float[4], inLx = new float[4], inLy = new float[4];
    private int nIn;

    private Ctl ctl(View v, View anchor, int slot) {
        Ctl c;
        if (nCtl < ctls.size()) c = ctls.get(nCtl);
        else ctls.add(c = new Ctl());
        nCtl++;
        c.v = v;
        c.anchor = anchor;
        c.slot = slot;
        c.rider = c.wide = c.emoji = false;
        c.kind = K_BLOB;
        c.alpha = 1f;
        c.lx = c.ly = c.tx = c.ty = 0f;
        c.bs = 1f;
        free(v);
        return c;
    }

    /** 一个正圆的键：玻璃直径 d，中心在 (cx, cy)（输入栏区的坐标）。调之前 r 里要是 anchor 排版排出来的位置。 */
    private Ctl circle(int slot, View v, View anchor, float cx, float cy, float d, float ox, float oy, float scale) {
        Ctl c = ctl(v, anchor, slot);
        c.kind = K_BLOB;
        c.lx = r.centerX();
        c.ly = r.centerY();
        c.tx = cx;
        c.ty = cy;
        c.bs = scale;
        c.cx = cx + ox;
        c.cy = cy + oy;
        set(slot, cx - d / 2f + ox, cy - d / 2f + oy, cx + d / 2f + ox, cy + d / 2f + oy);
        final int k = slot * 4;
        c.l = want[k];
        c.t = want[k + 1];
        c.r = want[k + 2];
        c.b = want[k + 3];
        return c;
    }

    /** 坐在输入框那一块里的一个键：中心在 (cx, cy)（输入栏区的坐标），手指落在左右各 half、上下一个键高的范围里算按它。 */
    private Ctl rider(View v, View anchor, float lx, float ly, float cx, float cy, float half, float keyH, float ox, float oy, float scale) {
        Ctl c = ctl(v, anchor, FIELD);
        c.rider = true;
        c.kind = K_FIXED;
        c.lx = lx;
        c.ly = ly;
        c.tx = cx;
        c.ty = cy;
        c.bs = scale;
        c.cx = cx + ox;
        c.cy = cy + oy;
        c.l = cx - half + ox;
        c.r = cx + half + ox;
        c.t = cy - keyH / 2f + oy;
        c.b = cy + keyH / 2f + oy;
        return c;
    }

    private void inside(View v, View anchor, float scale, float half) {
        if (nIn >= inV.length) return;
        inV[nIn] = v;
        inA[nIn] = anchor;
        inS[nIn] = scale;
        inHalf[nIn] = half;
        inLx[nIn] = r.centerX();
        inLy[nIn] = r.centerY();
        nIn++;
    }

    /**
     * 量一遍：哪些控件现在看得见，照作者那份（原工程的 GlassDemoWx.onMeasure）排好，归到几块里。数字都在最上面那组常量里。
     *
     *   空着        语音 44 正圆 ｜ 输入框 高 44、圆角 22（右端里面：麦克风、表情） ｜ 加号 44 正圆。两边留 8，块和块之间留 6。
     *   有字        输入框伸到右边顶头，把加号吞掉（加号缩进自己的圆心）；右端里面是表情 + 一颗 46 × 28 的绿色「发送」；麦克风淡掉。
     *   多行        字里有换行，或者一行排不进“有字”那条胶囊：输入框长成左右各留 8 的一整块面板，语音那颗圆也缩进圆心；
     *               字在上面占满宽，最底下一排左边语音、右边表情 +「发送」；一行一行往上长。
     *   按住说话    和空着一个排法，输入框里是“按住 说话”。
     *   加号卡片    加号那块玻璃自己长成一张卡片（和表情那张同宽同高、浮在输入框上面 8），输入框伸过去补它的位置，加号图标淡掉。
     *   表情卡片    另一块玻璃从表情键那一点长出来，左右顶到边。
     * “装不装得下”是按“有字”那条胶囊的宽度量的，和现在是哪种样子无关，所以不会来回跳。
     *
     * 能当场改的数（Tune）：bar.margin / bar.gap / bar.big / bar.fieldR / bar.micScale / bar.iconScale / bar.growK / bar.growZ /
     * card.gap / card.radius / card.k / card.z / card.fill / card.press；bar.fuse 0 = 不长成多行面板；card 0 = 不要卡片（回到微信自己的面板）；
     * card.eager 0 = 点了加号 / 表情不先开玻璃，等微信那一页出来；bar.late 0 = 画的时候不补位置；bar.predict 1 / 0 = 一直 / 从不往前估一帧；
     * bar.trace 1 = 面板在动的每一帧记一行位置。
     */
    private void measure(long now) {
        icons.clear();
        fieldBox = sendKey = talkKey = micKey = edit = expandKey = null;
        collect(host);
        for (int i = 0; i < SLOTS * 4; i++) want[i] = 0f;
        for (int i = 0; i < SLOTS; i++) page[i] = false;
        nCtl = 0;
        // 融合玻璃在输入栏里的位置：左上角 = 输入栏左上角往上 room；输入栏沉下去多少，这几块跟着往下多少
        V.rectIn(host, footer, r);
        final float ox = r.left, oy = r.top + room + up;
        rox = ox;
        roy = oy;
        final float W = host.getWidth();
        final float m = Ui.dpf(Tune.f("bar.margin", SIDE_DP)), gap = Ui.dpf(Tune.f("bar.gap", GAP_DP));
        final float big = Ui.dpf(Tune.f("bar.big", ROW_DP));
        final float iconScale = Tune.f("bar.iconScale", 1f);
        final View f = fieldBox != null ? fieldBox : talkKey;
        if (f == null || !V.rectIn(f, host, r)) return;
        final float fTop = r.top, fBot = r.bottom, fMid = r.centerX();
        final boolean talk = f == talkKey;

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
        if (plus != null) plusView = plus;

        // 这一排上有谁
        float rowY = Float.NaN;
        final boolean hasSend = sendKey != null && V.rectIn(sendKey, host, r);
        if (hasSend) rowY = r.centerY();
        final boolean hasPlus = !hasSend && plus != null && V.rectIn(plus, host, r);
        if (hasPlus && Float.isNaN(rowY)) rowY = r.centerY();
        final boolean hasVoice = voice != null && V.rectIn(voice, host, r);
        if (hasVoice && Float.isNaN(rowY)) rowY = r.centerY();
        final boolean hasMic = micKey != null && V.rectIn(micKey, host, r);
        View micMover = micKey;
        if (hasMic) {
            // 麦克风外面套着几层（听写时的底、提示字）：从“输入框那一层的直接孩子”整个挪，里面的东西一起走
            for (android.view.ViewParent p = micKey.getParent(); p instanceof View && p != host; p = p.getParent()) {
                if (((View) p).getParent() == fieldBox) {
                    micMover = (View) p;
                    break;
                }
            }
            if (micMover != micKey && V.rectIn(micKey, micMover, r)) {       // 缩放的支点放在图标正中，不然一放大就偏
                if (micMover.getPivotX() != r.centerX()) micMover.setPivotX(r.centerX());
                if (micMover.getPivotY() != r.centerY()) micMover.setPivotY(r.centerY());
            }
        }

        // ---- 现在是哪个样子（GlassDemoWx.modeNow）：多行不看排出来的行数（面板比胶囊宽，按行数判会来回跳），
        //      字里有换行，或者一行排不进“有字”那个样子的胶囊，就是多行
        final float side = m, row = big;
        final float flKeys = hasVoice ? side + row + gap : side;
        int md = talk ? TALK : hasSend ? TYPED : EMPTY;
        if (md == TYPED && Tune.f("bar.fuse", 1f) > 0.5f && edit instanceof android.widget.TextView) {
            final float typedW = (W - side) - Ui.dpf(SEND_INSET_DP + SEND_W_DP + SEND_EMOJI_DP + ICON_DP / 2f + TEXT_ICON_GAP_DP) - (flKeys + Ui.dpf(TEXT_PAD_L_DP));
            if (overflows((android.widget.TextView) edit, typedW)) md = MULTI;
        }
        if (md != mode) {
            Main.i("chat bar: mode " + mode + " -> " + md + " (0 empty, 1 typed, 2 multi-line, 3 hold-to-talk) bar#" + Integer.toHexString(System.identityHashCode(this)));
            mode = md;
            modeAt = now;
        }
        merged = md == MULTI;
        if (talk != talkWas) {
            talkWas = talk;
            if (placed) blob.kick(FIELD, GlassBlobMath.MERGE_KICK);      // 切语音 / 文字：输入框跟着 duang 一下（GlassDemoWx.toggleVoice）
        }

        // ---- 各块在哪（GlassDemoWx.onMeasure；坐标是输入栏区的）----
        final boolean cardOpen = popKind == 1 && cardH > 1f;                          // 加号长成了卡片：输入框伸过去补加号的位置
        final boolean bare = md == EMPTY || md == TALK;                               // 加号在不在（按住说话和空着一个排法）
        final float bot = Float.isNaN(rowY) ? fBot : Math.max(fBot, rowY + row / 2f);
        final float top = md == TALK ? bot - row : Math.min(fTop, bot - row);
        final float cy = bot - row / 2f;                                               // 最底下那一排的中线
        final float voiceCx = side + row / 2f, plusCx = W - side - row / 2f, slotR = W - side - row - gap;
        final float fr = bare && !cardOpen ? slotR : W - side;
        final float fl = md == MULTI ? side : flKeys;
        if (fr - fl < row) return;                        // 挤得放不下了（不该发生）：这一遍什么都不画
        final float sendCx = (W - side) - Ui.dpf(SEND_INSET_DP + SEND_W_DP / 2f);
        final float emojiCx = bare ? fr - Ui.dpf(EMOJI_RIGHT_DP) : (W - side) - Ui.dpf(SEND_INSET_DP + SEND_W_DP + SEND_EMOJI_DP);
        final float micCx = (md == EMPTY ? fr : slotR) - Ui.dpf(EMOJI_RIGHT_DP + ICON_STEP_DP);     // 只在空着时看得见
        pillEdge = fr;
        fieldBot = bot;

        // 语音：平时是自己那颗圆；多行时那颗圆缩进圆心，图标留在面板左下角
        if (hasVoice && V.rectIn(voice, host, r)) {
            if (md != MULTI) circle(LEFT, voice, voice, voiceCx, cy, row, ox, oy, iconScale);
            else rider(voice, voice, r.centerX(), r.centerY(), voiceCx, cy, row / 2f, row, ox, oy, iconScale);
        }
        // 加号：有字时被输入框吞掉（微信自己把它换成了发送键）；长成卡片时图标淡掉
        if (hasPlus && V.rectIn(plus, host, r)) {
            final Ctl c = circle(END, plus, plus, plusCx, cy, row, ox, oy, iconScale);
            c.alpha = cardOpen ? 0f : 1f;
            plusX = plusCx + ox;
            plusY = cy + oy;
        }
        // 「发送」：输入框右端里面一颗绿色小胶囊，冒出来带一点过冲
        if (hasSend && V.rectIn(sendKey, host, r)) {
            rider(sendKey, sendKey, r.centerX(), r.centerY(), sendCx, cy, Ui.dpf(SEND_W_DP / 2f + 3f), row, ox, oy, 1f);
            if (!sendShown && placed) {
                final Anim a = anim(sendKey);
                a.alpha.snap(0f);
                a.scale.snap(0.5f);
                a.scale.config(SEND_K, SEND_Z);
            }
        }
        sendShown = hasSend;
        // 表情：空着时在输入框右端，有字时在「发送」左边
        emojiX = Float.NaN;
        int nj = 0;
        for (int i = joiners.size() - 1; i >= 0; i--) {
            final View v = joiners.get(i);
            if (!V.rectIn(v, host, r)) continue;
            final float cx = emojiCx - nj * Ui.dpf(ICON_STEP_DP);
            final Ctl c = rider(v, v, r.centerX(), r.centerY(), cx, cy, Ui.dpf(ICON_STEP_DP / 2f), row, ox, oy, iconScale);
            c.emoji = true;
            if (nj == 0) {
                emojiX = cx + ox;
                emojiY = cy + oy;
            }
            nj++;
        }
        // 语音转文字（麦克风）：在表情左边，只在空着时看得见、点得到
        if (hasMic && V.rectIn(micKey, host, r)) {
            final Ctl c = rider(micMover, micKey, r.centerX(), r.centerY(), micCx - Math.max(0, nj - 1) * Ui.dpf(ICON_STEP_DP), cy, Ui.dpf(ICON_STEP_DP / 2f), row, ox, oy,
                    Tune.f("bar.micScale", 1.11f));
            c.alpha = md == EMPTY ? 1f : 0f;
        }
        // 输入框那一块
        set(FIELD, fl + ox, top + oy, fr + ox, bot + oy);
        // 字的右边界
        final float iconEdge = Ui.dpf(ICON_DP / 2f + TEXT_ICON_GAP_DP);
        final float textR = md == MULTI ? fr - Ui.dpf(TEXT_PAD_L_DP)
                : md == TYPED || !hasMic ? emojiCx - Math.max(0, nj - 1) * Ui.dpf(ICON_STEP_DP) - iconEdge
                : micCx - Ui.dpf(MIC_ICON_DP / 2f + TEXT_ICON_GAP_DP);
        if (talk) {
            // “按住 说话”：整条输入框（表情左边）都是它
            V.rectIn(talkKey, host, r);
            final float tl = fl + Ui.dpf(TEXT_PAD_L_DP), tr = emojiCx - Ui.dpf(ICON_DP);
            final Ctl c = rider(talkKey, talkKey, r.centerX(), r.centerY(), (tl + tr) / 2f, (top + bot) / 2f, (tr - tl) / 2f, bot - top, ox, oy, 1f);
            c.kind = K_TALK;
            c.wide = true;
            c.l = fl + ox;
            widen(false, W);
        } else if (md == MULTI) {
            // 面板：字在上面占满宽，底下那一排放键（字的下留白和那一排叠掉 6）
            widen(true, W);
            // 微信的“全屏输入”键原来坐在左上角，字占满宽之后正好压在第一行字上：挪到底下那一排、语音键右边
            if (expandKey != null && V.rectIn(expandKey, host, r)) {
                rider(expandKey, expandKey, r.centerX(), r.centerY(), hasVoice ? voiceCx + Ui.dpf(EXPAND_STEP_DP) : voiceCx, cy,
                        Ui.dpf(ICON_STEP_DP / 2f), row, ox, oy, 1f);
            }
            shape(fl, textR, Ui.dp(PANEL_PAD_TOP_DP + TEXT_PAD_V_DP), Math.round(row + Ui.dpf(TEXT_PAD_V_DP - PANEL_OVERLAP_DP)));
        } else {
            widen(false, W);
            shape(fl, textR, -1, -1);
        }

        // 卡片（浮在输入框上面 8）：两张一样大，左右顶到边。加号那张是加号那块玻璃自己长成的；表情那张另占一块，从表情键长出来。
        // 里面是微信自己那一页，照卡片的宽缩一点；微信那一页还没亮出来时玻璃先长（见 pop 里的 intent）
        popSlot = -1;
        if (popKind != 0 && cardH > 1f) {
            final float cb = top + oy - Ui.dpf(Tune.f("card.gap", CARD_GAP_DP));
            if (popKind == 1) {
                set(END, W - side - cardWidth(1) + ox, cb - cardH, W - side + ox, cb);        // 加号那张靠右
                page[END] = true;
                popSlot = END;
            } else {
                set(MIC, side + ox, cb - cardH, W - side + ox, cb);
                page[MIC] = true;
                popSlot = MIC;
                if (tapKind == 2 && now - tapAt < 1500L && !Float.isNaN(emoTapX)) {
                    fromX = emoTapX;                  // 从手指点的那一点长出来（加号卡片开着时，表情键坐在加号让出来的位置上）
                    fromY = emoTapY;
                } else if (!Float.isNaN(emojiX)) {
                    fromX = emojiX;
                    fromY = emojiY;
                } else {
                    fromX = fr - Ui.dpf(EMOJI_RIGHT_DP) + ox;
                    fromY = cy + oy;
                }
            }
        }
        fills();
    }

    /**
     * 卡片多大：和测试页（GlassDemoWx）一样——加号那张 300 × 188、靠右；表情那张左右各留 8、高 196。
     * （1205q 两张都做成表情面板那么大，作者 2026-12-05 下午：“把表情包和那个+的窗口改小吧，改成那个 demo 版本一样的，这个大的看着难受”。）
     * 测试页那块屏是 360dp 宽，微信自己把屏当 400dp 用，同一个 dp 数在微信里小一成；这里按屏宽折算，卡片占屏幕的比例和测试页一样。
     */
    private float cardUnit() {
        return host.getWidth() / 360f;
    }

    private float cardWidth(int kind) {
        final float full = host.getWidth() - 2f * Ui.dpf(Tune.f("bar.margin", SIDE_DP));
        return kind == 1 ? Math.min(full, Tune.f("card.w", CARD_W_DP) * cardUnit()) : full;
    }

    private float cardHeight(int kind) {
        return kind == 1 ? Tune.f("card.h", CARD_H_DP) * cardUnit() : Tune.f("card.emojiH", EMOJI_H_DP) * cardUnit();
    }

    static final String BUILD = "1205r";
    private float plusX = Float.NaN, plusY, fromX, fromY;   // 加号的中心；卡片从哪长出来（融合玻璃的坐标）
    private float rox, roy, pillEdge, fieldBot;             // 上一遍量的：玻璃层的原点、一行时输入框的右沿、输入框的下沿（输入栏区的坐标）
    private int up;                                         // 融合玻璃这个视图为了装下卡片往上多长了多少
    private float cardH, cardVis;                           // 卡片多高（屏幕上的像素）；对应面板里从上往下多少（面板自己的像素）
    private boolean follow = true;                          // 表情、麦克风现在贴着输入框右沿走
    private final RectF tmp = new RectF();
    private float scanLo, scanHi;
    private long cardScanT;
    private float cardOff, kidVis, kidOff;        // 卡片上沿对着面板里的哪一行（相对那一页的上沿，面板自己的像素，可以是负的）；正摆在卡片里的那一页用的两个数
    private final GlassBlobMath.Spring pageA = new GlassBlobMath.Spring(0f, 300f, 1f, 0.004f);      // 卡片里内容的透明度（测试页：开 300、关 700，都不过冲）
    private View wideView, expandKey;
    private int wideBaseL, wideBaseR, wideTries;
    private long wideT;

    /**
     * 融成一块时把输入框撑到整排那么宽（作者 2026-12-05：融成一块是为了“输入更多的文字”，结果“居然把这两边空出来”）。
     * 微信那一排是横排的：语音键 ｜ 输入框那一格 ｜ 表情 ｜ 加号 / 发送，输入框只占中间。这里给输入框那一格左右各加一个负的边距，
     * 它就伸到两边的键底下去（两边的键位置不变；按键的触摸本来就是这里直接转交的，不会被它挡住）。
     * 一秒里撑了几回都没变宽（微信那一排换了排法）就歇一秒再试。
     */
    private void widen(boolean on, float W) {
        if (!on) {
            if (wideView != null) margins(wideView, wideBaseL, wideBaseR);
            return;
        }
        if (!(edit instanceof android.widget.TextView)) return;
        // 输入框往上，找到直接排在那一排里的那一层（它的上一层差不多和整排一样宽）
        View cell = edit;
        boolean mine = false;
        if (wideView != null) {
            for (View cur = edit; cur != null && cur != host; cur = cur.getParent() instanceof View ? (View) cur.getParent() : null) {
                if (cur == wideView) {
                    mine = true;
                    break;
                }
            }
        }
        if (mine) cell = wideView;                           // 已经撑开的那一格：还是它（它现在和整排一样宽了，照宽度认不出来）
        else while (cell.getParent() instanceof View && cell.getParent() != host && ((View) cell.getParent()).getWidth() < W * 0.95f) cell = (View) cell.getParent();
        if (!(cell.getLayoutParams() instanceof ViewGroup.MarginLayoutParams)) return;
        final ViewGroup.MarginLayoutParams lp = (ViewGroup.MarginLayoutParams) cell.getLayoutParams();
        if (cell != wideView) {
            if (wideView != null) margins(wideView, wideBaseL, wideBaseR);
            wideView = cell;
            wideBaseL = lp.leftMargin;
            wideBaseR = lp.rightMargin;
        }
        // 上一回改的还没排出来：这一遍量到的还是旧位置，先不看（1205q 以前在这儿照旧位置又加一遍，来回几次就认定“撑不开”，再也不撑了）
        if (cell.isLayoutRequested() || edit.isLayoutRequested() || !V.rectIn(edit, host, r)) return;
        // 现在实际多撑了多少，照边距自己读（微信要是把边距改回去了，这里就是 0）；量的是输入框自己：它左右都要顶到头
        // （它右边有时还坐着一个小图标的位置，光把那一格撑到头，字的右边还是空一截）
        final int addL = wideBaseL - lp.leftMargin, addR = wideBaseR - lp.rightMargin;
        final int needL = Math.max(0, Math.round(r.left) + addL), needR = Math.max(0, Math.round(W - r.right) + addR);
        if (Math.abs(needL - addL) <= 1 && Math.abs(needR - addR) <= 1) return;
        final long now = android.os.SystemClock.uptimeMillis();
        if (now - wideT > 1000L) {
            wideT = now;
            wideTries = 0;
        }
        if (wideTries++ > 5) return;                         // 一秒里改了好几回还不对：歇一秒再看，不死磕
        Main.i("chat bar: widening the text cell " + cell.getClass().getSimpleName() + " in " + ((View) cell.getParent()).getClass().getSimpleName()
                + " (text box now " + Math.round(r.left) + ".." + Math.round(r.right) + " of " + Math.round(W) + ", already added " + addL + " / " + addR
                + ") to " + needL + " / " + needR + ", try " + wideTries);
        margins(cell, wideBaseL - needL, wideBaseR - needR);
        free(cell);
    }

    private static void margins(View v, int left, int right) {
        final ViewGroup.MarginLayoutParams lp = (ViewGroup.MarginLayoutParams) v.getLayoutParams();
        if (lp.leftMargin == left && lp.rightMargin == right) return;
        lp.leftMargin = left;
        lp.rightMargin = right;
        v.setLayoutParams(lp);
    }

    /** 输入框里的字一行（宽 width）装不装得下。字没变、宽没变就用上次的结论。 */
    private boolean overflows(android.widget.TextView tv, float width) {
        if (tv.getTag(R.id.stardust_text) != this) {
            tv.setTag(R.id.stardust_text, this);            // 这个输入框已经挂上“字变了”的通知
            tv.addTextChangedListener(new android.text.TextWatcher() {
                @Override
                public void beforeTextChanged(CharSequence s, int a, int b, int c) {
                }

                @Override
                public void onTextChanged(CharSequence s, int a, int b, int c) {
                    textGen++;
                }

                @Override
                public void afterTextChanged(android.text.Editable s) {
                }
            });
            textSeen = -1;
        }
        if (textSeen == textGen && Math.abs(textWidthSeen - width) < 0.5f) return textOver;
        textSeen = textGen;
        textWidthSeen = width;
        final CharSequence t = tv.getText();
        boolean over = false;
        if (t != null && t.length() > 0) {
            over = android.text.TextUtils.indexOf(t, '\n') >= 0 || android.text.Layout.getDesiredWidth(t, tv.getPaint()) > width - 1f;
        }
        textOver = over;
        return over;
    }

    /**
     * 输入框里的字：微信的输入框比玻璃那一条宽（左边伸到语音键底下，右边伸到麦克风底下），用内边距把字收进玻璃里——
     * 左边离玻璃 14，右边到表情为止，上下各 10；字号 16.5。bottom >= 0 时下边距用它（融成一块：底下那一排是放键的）。
     * 微信要是自己又改回去，一秒里最多跟它争几次，不死磕。
     */
    private void shape(float pillL, float textR, int topPad, int bottomPad) {
        if (!(edit instanceof android.widget.TextView) || !V.rectIn(edit, host, r)) return;
        final android.widget.TextView tv = (android.widget.TextView) edit;
        final int pl = Math.max(0, Math.round(pillL + Ui.dpf(Tune.f("bar.padX", TEXT_PAD_L_DP)) - r.left));
        final int pr = Math.max(0, Math.round(r.right - textR));
        final int pv0 = Ui.dp(Tune.f("bar.padY", TEXT_PAD_V_DP));
        final int pv = topPad >= 0 ? topPad : pv0;
        final int pb = bottomPad >= 0 ? bottomPad : pv0;
        final float sp = Tune.f("bar.textSp", 16.5f);
        final float px = sp * tv.getResources().getDisplayMetrics().scaledDensity;
        final boolean pad = tv.getPaddingLeft() != pl || tv.getPaddingRight() != pr || tv.getPaddingTop() != pv || tv.getPaddingBottom() != pb;
        final boolean size = sp > 0f && Math.abs(tv.getTextSize() - px) > 0.6f;
        if (!pad && !size) return;
        final long now = android.os.SystemClock.uptimeMillis();
        if (now - fightT > 1000L) {
            fightT = now;
            fights = 0;
        }
        if (fights++ > 6) return;
        if (pad) tv.setPadding(pl, pv, pr, pb);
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
        // 加号那一页开着时加号图标是淡掉的，照样要认它（位置还得留着）
        if (v.getVisibility() != View.VISIBLE || v.getWidth() <= 0 || v.getHeight() <= 0) return;
        // 淡掉的不认——除非是这里自己淡掉的（被挪过的控件都带着记号：卡片开着时的加号、有字时的麦克风）
        if (v.getAlpha() < 0.5f && v != plusView && v.getTag(R.id.stardust_free) == null) return;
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
            if (send) {
                sendKey = v;
                // 「发送」照作者那份：46 × 28 的绿色小胶囊、白字。字还是微信自己的
                if (!(v.getBackground() instanceof Pill)) v.setBackground(new Pill());
                if (v.getForeground() != null) v.setForeground(null);
                if (((Button) v).getCurrentTextColor() != 0xFFFFFFFF) ((Button) v).setTextColor(0xFFFFFFFF);
            } else {
                if (v.getBackground() != null) v.setBackground(null);
                talkKey = v;
            }
            return;
        }
        if (v instanceof android.widget.ImageView) {
            // “进入全屏输入”那个小键（字多了微信自己亮出来的，坐在语音键上面）：记下来，多行时挪到底下那一排
            final CharSequence d = v.getContentDescription();
            if (d != null && (d.toString().contains("全屏") || d.toString().toLowerCase().contains("full"))) {
                final android.view.ViewParent p = v.getParent();
                expandKey = p instanceof FrameLayout && p != host && ((ViewGroup) p).getChildCount() == 1 ? (View) p : v;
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

    /**
     * 把量出来的几块交给融合玻璃：头一回直接摆好；之后变了就过去——
     *   换了样子的那半秒（融成一块 / 分开、页面开 / 关）：弹过去，带过冲（非线性；作者 2026-12-05 点名要的）；
     *   平时微信自己排版挪了位置（输入框变宽变窄、长高）：稳稳地挪，不过冲——过冲会蹭到旁边那块、吸一下；
     *   新出现的从旁边长出来，没了的缩回去。
     */
    private void apply(long now) {
        // 融合玻璃自己的大小：输入栏区 + 下面那条空白，上下各多 room；页面开着（输入栏沉在底下）时再往下盖住面板那一格
        int h = host.getHeight() + 2 * room;
        for (int i = 1; i < stack.getChildCount(); i++) {
            View k = stack.getChildAt(i);
            if (k == bottom) break;
            if (k.getVisibility() != View.GONE) h += k.getHeight();
        }
        h += up;
        ViewGroup.MarginLayoutParams lp = (ViewGroup.MarginLayoutParams) blob.getLayoutParams();
        if (lp.height != h || lp.topMargin != -(room + up)) {
            lp.height = h;
            lp.topMargin = -(room + up);
            blob.setLayoutParams(lp);
        }
        // 输入栏沉下去多少，整层玻璃跟着下去多少（每块自己的坐标不变，不用一帧帧去追微信那段平移）
        if (blob.getTranslationY() != shiftY) blob.setTranslationY(shiftY);
        // 怎么过去（GlassDemoWx.onLayout）：输入框变宽、变高、合成面板都走带过冲的弹簧；加号 / 语音被吞是缩进自己的圆心、回来时从圆心长出来；
        // 加号长成卡片 420 / 0.62（带过冲），缩回成加号 600 / 1（不回弹）；表情卡片从表情键那一点长出来、缩回去
        final float fieldR = Ui.dpf(Tune.f("bar.fieldR", FIELD_R_DP)), pageR = Ui.dpf(Tune.f("card.radius", CARD_R_DP));
        final float popK = Tune.f("card.k", CARD_OPEN_K), popZ = Tune.f("card.z", CARD_OPEN_Z);
        final float growK = Tune.f("bar.growK", GROW_K), growZ = Tune.f("bar.growZ", GROW_Z);
        for (int i = 0; i < SLOTS; i++) {
            int k = i * 4;
            float w = want[k + 2] - want[k], hh = want[k + 3] - want[k + 1];
            boolean on = w > 0f && hh > 0f;
            boolean same = on == shown[i] && want[k] == have[k] && want[k + 1] == have[k + 1] && want[k + 2] == have[k + 2] && want[k + 3] == have[k + 3]
                    && page[i] == pageWas[i];
            if (same && placed) continue;
            float cx = (want[k] + want[k + 2]) / 2f, cy = (want[k + 1] + want[k + 3]) / 2f;
            float rad = page[i] ? Math.min(pageR, Math.min(w, hh) / 2f) : i == FIELD ? Math.min(fieldR, Math.min(w, hh) / 2f) : Math.min(w, hh) / 2f;
            if (on) {
                if (!placed) {
                    blob.snap(i, cx, cy, w, hh, rad);
                } else if (!shown[i]) {
                    if (page[i]) blob.show(i, fromX, fromY).place(i, cx, cy, w, hh, rad, popK, popZ);
                    else blob.show(i, cx, cy).place(i, cx, cy, w, hh, rad, growK, growZ);
                } else if (page[i] && !pageWas[i]) {
                    blob.place(i, cx, cy, w, hh, rad, popK, popZ);                               // 加号长成卡片
                } else if (!page[i] && pageWas[i]) {
                    blob.place(i, cx, cy, w, hh, rad, CARD_CLOSE_K, CARD_CLOSE_Z);               // 卡片缩回成加号
                } else {
                    blob.place(i, cx, cy, w, hh, rad, growK, growZ);
                }
            } else if (shown[i]) {
                float tx = (have[k] + have[k + 2]) / 2f, ty = (have[k + 1] + have[k + 3]) / 2f;
                if (pageWas[i]) {
                    // 卡片没了：缩回它长出来的那一点
                    if (i == END && !Float.isNaN(plusX)) {
                        tx = plusX;
                        ty = plusY;
                    } else {
                        tx = fromX;
                        ty = fromY;
                    }
                }
                blob.hide(i, tx, ty);
            }
            shown[i] = on;
            pageWas[i] = page[i];
            System.arraycopy(want, k, have, k, 4);
        }
        if (!placed && blob.getWidth() > 0) placed = true;
        ride(true);          // 挪过去的控件每一遍都摆一次（玻璃不动的时候它自己不重画，不会替我们叫）
    }

    private void ride() {
        ride(false);
    }

    /**
     * 微信的控件摆到这个排法里它该在的位置（GlassDemoWx.onLayout 的后半 + follow）：
     *   语音、加号   跟着各自那块玻璃这一帧的位置和大小（按下鼓起、跟手、被吞时缩小）；那块不在（被吞了）就留在原位不跟；
     *   表情、麦克风、「发送」、多行时的语音   定在算好的位置；位置变了是一步到位，用位移弹簧补上差的那截；淡入淡出、「发送」冒出来各有弹簧；
     *   字   换样子时一步排到位，用位移弹簧补上（不过冲）；玻璃往上长要几帧，还没长到的那截字先裁掉，跟着玻璃的上沿露出来。
     * step = 这一帧推一步弹簧（每遍排版后一次）；融合玻璃自己重画的帧里只照现在的数摆一遍。
     */
    private void ride(boolean step) {
        final float row = Ui.dpf(Tune.f("bar.big", ROW_DP));
        for (int n = 0; n < nCtl; n++) {
            final Ctl c = ctls.get(n);
            final Anim a = anim(c.v);
            if (step) {
                if (c.kind != K_BLOB) {
                    if (placed && !Float.isNaN(a.lastX) && Math.abs(a.lastX - c.tx) > 0.5f) {
                        a.slide.snap(a.slide.x + a.lastX - c.tx);
                        a.slide.to(0f);
                    }
                    a.lastX = c.tx;
                } else {
                    a.lastX = Float.NaN;
                    a.slide.snap(0f);
                }
                if (placed) a.alpha.to(c.alpha);
                else a.alpha.snap(c.alpha);
                a.scale.to(1f);
                boolean moving = false;
                if (a.slide.moving()) moving |= a.slide.step(dt);
                if (a.alpha.moving()) moving |= a.alpha.step(dt);
                if (a.scale.moving()) moving |= a.scale.step(dt);
                if (!a.scale.moving()) a.scale.config(ICON_K, ICON_Z);
                if (moving) easing = true;
            }
            float tx = c.tx - c.lx, ty = c.ty - c.ly, sx = c.bs, sy = c.bs;
            final int i = c.slot;
            if (c.kind == K_BLOB) {
                if (shown[i] && blob.visible(i)) {
                    tx += blob.x(i) - c.cx;
                    ty += blob.y(i) - c.cy;
                    final float sc = Math.max(0f, Math.min(1.4f, 2f * blob.halfHeight(i) / row));
                    sx *= sc;
                    sy *= sc;
                }
            } else {
                tx += a.slide.x;
                sx *= a.scale.x;
                sy *= a.scale.x;
            }
            put(c.v, tx, ty, sx, sy);
            final float al = Math.max(0f, Math.min(1f, a.alpha.x));
            if (Math.abs(c.v.getAlpha() - al) > 0.004f) c.v.setAlpha(al);
        }
        // ---- 字 ----
        if (edit == null || !shown[FIELD]) return;
        if (step && V.rectIn(edit, host, r)) {
            final float nx = r.left + edit.getPaddingLeft(), ny = r.top + edit.getPaddingTop();
            if (placed && !Float.isNaN(textX) && frameT - modeAt < 400L && (Math.abs(nx - textX) > 1f || Math.abs(ny - textY) > 1f)) {
                textSX.snap(textSX.x + textX - nx);
                textSX.to(0f);
                textSY.snap(textSY.x + textY - ny);
                textSY.to(0f);
            }
            textX = nx;
            textY = ny;
            boolean moving = false;
            if (textSX.moving()) moving |= textSX.step(dt);
            if (textSY.moving()) moving |= textSY.step(dt);
            if (moving) easing = true;
            if (Math.abs(edit.getTranslationX() - textSX.x) > 0.01f) edit.setTranslationX(textSX.x);
            if (Math.abs(edit.getTranslationY() - textSY.x) > 0.01f) edit.setTranslationY(textSY.x);
        }
        edit.getLocationOnScreen(at);
        final int ey = at[1];
        blob.getLocationOnScreen(at);
        final int cutPx = Math.round(at[1] + blob.y(FIELD) - blob.halfHeight(FIELD) - ey);
        if (cutPx > 0 && cutPx < edit.getHeight()) {
            clipR.set(0, cutPx, edit.getWidth(), edit.getHeight());
            edit.setClipBounds(clipR);
            textCut = true;
        } else if (textCut) {
            edit.setClipBounds(null);
            textCut = false;
        }
    }

    private static void put(View v, float tx, float ty, float sx, float sy) {
        if (Math.abs(v.getTranslationX() - tx) > 0.01f) v.setTranslationX(tx);
        if (Math.abs(v.getTranslationY() - ty) > 0.01f) v.setTranslationY(ty);
        if (Math.abs(v.getScaleX() - sx) > 0.0005f) v.setScaleX(sx);
        if (Math.abs(v.getScaleY() - sy) > 0.0005f) v.setScaleY(sy);
    }

    // ---------------------------------------------------------------- 旁听触摸：手指按在哪一块上，哪一块 duang

    /**
     * 把触摸原样交给 GlassBlob 自己的那套手感（按下鼓起、跟手、朝拖的方向拉长、松手回弹、碰到旁边的块）——GlassDemoWx.feed。
     * 它平时是 disabled（不参加视图分发），只在按下的这一下临时打开让它认这次触摸；之后的移动、抬起它不看 enabled。
     */
    private void feed(MotionEvent e) {
        final int a = e.getActionMasked();
        if (a != MotionEvent.ACTION_DOWN && !blobTook) return;
        blob.getLocationOnScreen(at);
        final MotionEvent c = MotionEvent.obtain(e);
        try {
            c.setLocation(e.getRawX() - at[0], e.getRawY() - at[1]);
            if (a == MotionEvent.ACTION_DOWN) {
                blob.setEnabled(true);
                blobTook = blob.onTouchEvent(c);
                blob.setEnabled(false);
            } else {
                blob.onTouchEvent(c);
                if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) blobTook = false;
            }
        } finally {
            c.recycle();
        }
    }

    /** 让玻璃松手（卡片里开始滑表情、翻页了：之后这次触摸不再喂给它）。 */
    private void release(MotionEvent e) {
        if (!blobTook) return;
        final MotionEvent c = MotionEvent.obtain(e);
        try {
            c.setAction(MotionEvent.ACTION_CANCEL);
            feed(c);
        } finally {
            c.recycle();
        }
        blobTook = false;
    }

    private static boolean scrollsSideways(View v, int dir, int depth) {
        if (v.getVisibility() != View.VISIBLE) return false;
        if (v.canScrollHorizontally(dir)) return true;
        if (depth >= 8 || !(v instanceof ViewGroup)) return false;
        final ViewGroup g = (ViewGroup) v;
        for (int i = 0; i < g.getChildCount(); i++) if (scrollsSideways(g.getChildAt(i), dir, depth + 1)) return true;
        return false;
    }

    /**
     * 页面的触摸入口（GlassDemoWx.Bar.dispatchTouchEvent 的路数）。返回 true = 这次触摸这里办完了，不再走微信自己的分发。
     *   加号卡片开着、点在卡片外面的输入栏上：只收卡片，这一下不传下去（点的是表情键：让微信换成表情那一页，玻璃这边就地长出表情卡片）；
     *   按在卡片上：整块鼓起，事件照样归里面微信那一页；横着滑一过起步的那一点点（8dp）玻璃就松手，让那一页翻；
     *   加号那张竖着拖开了（24dp）：给里面补一个取消，之后只拖卡片、松手不算点；表情那张：里面要滑，怎么滑玻璃都松手；
     *   其余：喂给玻璃，同时按原来的办法把落在被挪过的控件上的触摸直接转交给它。
     */
    private boolean touch(MotionEvent e) {
        if (blob == null || failed) return false;
        final int a = e.getActionMasked();
        if (a == MotionEvent.ACTION_DOWN) {
            route = R_NONE;
            blobTook = cardCancelled = cardEat = false;
            grabbed = null;
            grabKind = 0;
            if (!blob.isShown() || blob.getWindowVisibility() != View.VISIBLE) return false;
            blob.getLocationOnScreen(at);
            final float x = e.getRawX() - at[0], y = e.getRawY() - at[1];
            downX = x;
            downY = y;
            if (popKind != 0 && popSlot >= 0 && shown[popSlot] && page[popSlot]) {
                final int k = popSlot * 4;
                if (x >= have[k] && x <= have[k + 2] && y >= have[k + 1] && y <= have[k + 3]) {
                    if (popChild == null) {                   // 玻璃先开了、微信那一页还没亮出来：这一下不往下传（卡片底下是聊天内容）
                        route = R_EAT;
                        return true;
                    }
                    route = R_CARD;
                    feed(e);
                    return false;
                }
                if (popKind == 1 && x >= 0f && x <= blob.getWidth() && y >= have[k + 1] && y <= blob.getHeight()) {    // 卡片旁边、下面的输入栏
                    Ctl onEmoji = null;
                    for (int n = 0; n < nCtl; n++) {
                        final Ctl c = ctls.get(n);
                        if (c.emoji && c.v.isShown() && x >= c.l && x <= c.r && y >= c.t && y <= c.b) onEmoji = c;
                    }
                    if (onEmoji == null) {
                        route = R_EAT;
                        closeCard();
                        return true;
                    }
                }
            }
            feed(e);
            // 落在哪个被挪过的控件上：圆的键、表情先认，“按住 说话”那一整条最后
            for (int pass = 0; pass < 2 && grabbed == null; pass++) {
                for (int n = 0; n < nCtl; n++) {
                    final Ctl c = ctls.get(n);
                    if (c.wide != (pass == 1) || c.alpha < 0.5f || !c.v.isShown() || x < c.l || x > c.r || y < c.t || y > c.b) continue;
                    grabbed = c.v;
                    grabAnchor = c.anchor;
                    // 记下点的是加号还是表情：手指一按下就先把玻璃的画布长到装得下卡片（见 pop）
                    if (c.anchor == plusView) {
                        tapKind = grabKind = 1;
                        tapFrom = popKind;
                        tapAt = android.os.SystemClock.uptimeMillis();
                    } else if (c.emoji) {
                        tapKind = grabKind = 2;
                        tapFrom = popKind;
                        tapAt = android.os.SystemClock.uptimeMillis();
                        emoTapX = c.cx;
                        emoTapY = c.cy;
                    }
                    gl = c.l;
                    gt = c.t;
                    gr = c.r;
                    gb = c.b;
                    break;
                }
            }
        } else if (route == R_EAT) {
            if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) route = R_NONE;
            return true;
        } else if (route == R_CARD) {
            final boolean end = a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL;
            if (a == MotionEvent.ACTION_MOVE && !cardCancelled) {
                blob.getLocationOnScreen(at);
                final float dx = e.getRawX() - at[0] - downX, dy = e.getRawY() - at[1] - downY;
                final float slop = Ui.dpf(8f), ax = Math.abs(dx), ay = Math.abs(dy);
                // 横着滑（加号那页翻页、表情那页换一组）、表情那页里竖着滑：一过起步的那一点点就让玻璃松手，触摸全归微信那一页。
                // 不看那一页“还能不能滚”——微信翻页的那个控件不报这个，原来就是因为问它才把横滑吞掉的（作者 2026-12-05）
                if (popKind == 2 ? (ax > slop || ay > slop) : (ax > slop && ax > ay)) {
                    cardCancelled = true;
                    release(e);
                } else if (Math.hypot(dx, dy) > Ui.dpf(24f)) {
                    cardCancelled = true;
                    if (Tune.f("card.press", 1f) < 0.5f) {
                        release(e);
                    } else {
                        feed(e);
                        e.setAction(MotionEvent.ACTION_CANCEL);   // 竖着拖开了加号那张：给里面的格子补一个取消；之后只拖卡片、松手不算点
                        cardEat = true;
                        return false;
                    }
                }
            }
            feed(e);
            if (end) route = R_NONE;
            return cardEat;
        } else {
            feed(e);
        }
        if (grabbed == null) return false;
        if (a == MotionEvent.ACTION_UP && grabKind != 0) intent(e);
        try {
            forward(e);
        } catch (Throwable t) {
            Main.w("chat bar: forwarding a touch failed: " + t);
        }
        if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) grabbed = grabAnchor = null;
        return true;
    }

    /**
     * 手指在加号 / 表情键上抬起来（算点了一下）：玻璃卡片马上开，不等微信把那一页亮出来——测试页就是点下去就开。
     * 表情卡片开着时点表情键是换回键盘，不算；键盘开着时的衔接照旧交给微信那一页亮出来再认。card.eager 0 = 关掉这一条。
     */
    private void intent(MotionEvent e) {
        final long now = android.os.SystemClock.uptimeMillis();
        blob.getLocationOnScreen(at);
        final float x = e.getRawX() - at[0], y = e.getRawY() - at[1];
        if (x < gl || x > gr || y < gt || y > gb || now - tapAt > 500L) return;       // 滑出去了、按太久：不算点
        if (grabKind == tapFrom || ime() || Tune.f("card", 1f) < 0.5f || Tune.f("card.eager", 1f) < 0.5f) return;
        intentKind = grabKind;
        intentAt = now;
    }

    /**
     * 收起加号卡片（点在卡片外面的输入栏上时）：替用户按一下返回——微信在面板开着时，返回就是收面板。
     * 只在认出加号那一页确实开着时才走到这里，不会把聊天页退出去。
     */
    private void closeCard() {
        Activity act = null;
        for (android.content.Context c = footer.getContext(); c instanceof android.content.ContextWrapper; c = ((android.content.ContextWrapper) c).getBaseContext()) {
            if (c instanceof Activity) {
                act = (Activity) c;
                break;
            }
        }
        if (act == null) return;
        intentKind = 0;
        try {
            final long t = android.os.SystemClock.uptimeMillis();
            act.dispatchKeyEvent(new android.view.KeyEvent(t, t, android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_BACK, 0));
            act.dispatchKeyEvent(new android.view.KeyEvent(t, t, android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_BACK, 0));
            Main.i("chat bar: tapped outside the plus card, card closed");
        } catch (Throwable t) {
            Main.w("chat bar: closing the card failed: " + t);
        }
    }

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

    /** 「发送」的底：46 × 28 的微信绿胶囊，画在键的正中（键本身多大不管）。 */
    private static final class Pill extends Drawable {
        private final android.graphics.Paint p = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);

        @Override
        public void draw(android.graphics.Canvas c) {
            final float w = Ui.dpf(SEND_W_DP), h = Ui.dpf(SEND_H_DP), cx = getBounds().exactCenterX(), cy = getBounds().exactCenterY();
            p.setColor(Ui.BRAND);
            c.drawRoundRect(cx - w / 2f, cy - h / 2f, cx + w / 2f, cy + h / 2f, h / 2f, h / 2f, p);
        }

        @Override
        public void setAlpha(int alpha) {
        }

        @Override
        public void setColorFilter(android.graphics.ColorFilter cf) {
        }

        @Override
        public int getOpacity() {
            return android.graphics.PixelFormat.TRANSLUCENT;
        }
    }

    // ---------------------------------------------------------------- 弹出的页面（加号、表情）

    private boolean ime() {
        final WindowInsets wi = footer.getRootWindowInsets();
        return wi != null && wi.isVisible(WindowInsets.Type.ime());
    }

    /** 面板那一格里现在亮着的那块面板（加号面板优先认）；一块都没亮 = 那一格只是给键盘占位。 */
    private View panelChild() {
        if (!(bottom instanceof ViewGroup) || bottom.getVisibility() != View.VISIBLE) return null;
        final ViewGroup g = (ViewGroup) bottom;
        View best = null;
        for (int i = 0; i < g.getChildCount(); i++) {
            final View k = g.getChildAt(i);
            if (k.getVisibility() != View.VISIBLE || k.getWidth() <= 0 || k.getHeight() < Ui.dp(48f)) continue;
            if (V.nameHas(k, "AppPanel")) return k;
            best = k;
        }
        return best;
    }

    private static boolean hasAppPanel(View v, int depth) {
        if (v.getVisibility() != View.VISIBLE) return false;
        if (V.nameHas(v, "AppPanel")) return true;
        if (depth >= 3 || !(v instanceof ViewGroup)) return false;
        final ViewGroup g = (ViewGroup) v;
        for (int i = 0; i < g.getChildCount(); i++) if (hasAppPanel(g.getChildAt(i), depth + 1)) return true;
        return false;
    }

    private View popChild;
    private long tapNote, whereT;
    private float bandLo, bandHi;                // 加号那一页里图标从哪到哪（那一页自己的像素）
    private View fitView;                        // 表情那一页：高被这里改成了卡片那么高
    private int fitOrig, fitTries;
    private boolean fitSet;

    /** 把表情那一页改成 h 那么高（它原来铺满面板那一格）。微信要是老改回去（4 回）就不争了，卡片里只露它顶上那一截。card.fit 0 = 不改。 */
    private void fit(View kid, float h) {
        if (Tune.f("card.fit", 1f) < 0.5f || fitTries > 4) {
            if (fitSet) unfit();
            return;
        }
        final ViewGroup.LayoutParams lp = kid.getLayoutParams();
        if (lp == null) return;
        final int want = Math.round(h);
        if (fitView != kid) {
            unfit();
            fitView = kid;
            fitOrig = lp.height;
        }
        if (lp.height == want) return;
        if (fitSet) fitTries++;                  // 改过了又被改回去
        Main.i("chat bar: emoji page " + kid.getClass().getSimpleName() + " " + kid.getWidth() + "x" + kid.getHeight() + " (layout height " + lp.height
                + ") -> " + want + "px tall to fit the card, try " + fitTries);
        lp.height = want;
        kid.setLayoutParams(lp);
        fitSet = true;
    }

    private void unfit() {
        if (fitView != null && fitSet) {
            final ViewGroup.LayoutParams lp = fitView.getLayoutParams();
            if (lp != null && lp.height != fitOrig) {
                lp.height = fitOrig;
                fitView.setLayoutParams(lp);
            }
        }
        fitView = null;
        fitSet = false;
    }
    private int tapKind;
    private long tapAt, calmAt;
    private int tapFrom, grabKind;               // 点下去那一刻开着哪张卡片；这次触摸按住的是加号（1）还是表情（2）
    private int intentKind;                      // 手指点了加号 / 表情、微信那一页还没亮出来：玻璃先照这个开
    private long intentAt;
    private float emoTapX = Float.NaN, emoTapY;  // 表情键被点的那一刻在哪（融合玻璃的坐标）
    private View visPrev;
    private long stillAt, fallAt;
    private boolean settled;

    /**
     * 卡片开没开、输入栏该沉多少（作者 2026-12-05：加号和表情“改成一个弹出的水滴界面”，“点一下那个加号，它放大，展示页面，
     * 然后它原本的位置被输入框占，要非线性动画”；看过头一版又说：“加号原本是在底部弹出一个窗口，把这个窗口删了，
     * 改成一个弹出的卡片窗口，表情也一样”，样子照长按消息的那张玻璃卡片）。
     *
     * 微信自己的做法：点加号 / 表情，把输入栏底下那一格（ChatFooterBottom）从屏幕外提上来，里面亮出加号面板或表情面板，
     * 输入栏被顶到面板上面，聊天内容跟着缩短。这里功能一样不换（面板还是微信那块，点哪个都是它自己在办），只改摆法：
     *   输入栏  加一个向下的位移，沉回屏幕最底下；
     *   面板    缩一点、挪到输入栏上方、按玻璃的轮廓裁掉四角，放进一张从键上长出来的玻璃页里（panel）；
     *   聊天内容  上边距多扣掉面板那么高，排版上和没开面板时一样长，一点不动（extend）。
     * 键盘开着的时候那一格只是占位，一块面板都没亮（并且系统说键盘在）——那时什么都不改，和原来一样。
     * 从键盘换到表情页、从表情页换回键盘：输入栏不是跳，是带着弹簧沉下去 / 浮上来，聊天列表跟着同一个量走。
     * pop 设成 0 整个关掉，回到微信原来的面板。
     */
    private void pop(long now) {
        // 面板那一格现在在屏幕里露出多高。微信 8.0.78 开面板、起键盘都是把整个输入栏区（连同聊天列表）往上“平移”，不改排版，
        // 所以照屏幕上的实际位置量（2026-12-05 头两版照排版位置量，永远是 0，卡片一次都没出来）
        final float raw = showing();
        audit(raw, now);
        // 兜底：画的那一步里补不上（微信挪得比那还晚）时，按上一帧走了多少往前估一帧
        float P = raw;
        if (predicting() && Math.abs(raw - rawPrev) > 0.5f) P = Math.max(0f, Math.min(bottom.getHeight(), raw + (raw - rawPrev)));
        rawPrev = raw;
        final boolean on = Tune.f("card", 1f) > 0.5f, imeUp = ime();
        final View vis = P >= 1f ? panelChild() : null;          // 亮着的那块面板；没有 = 那一格只是给键盘占位
        if (vis != null) LogSend.offer(vis);                    // 和作者的聊天里，加号面板多一格“上传完整日志”
        final boolean falling = P < pPrev - 0.5f;
        if (falling) fallAt = now;
        if (Math.abs(P - pPrev) > 0.5f || vis != visPrev) stillAt = now;
        // 正在收：面板还亮着，但那一格在往下降。这时就当卡片关了，不等它降到底（等的话卡片要晚小半秒才收）。
        //   停稳过的面板一开始降就算（settled）；刚换上来的面板（从表情那页换到加号那页，那一格从高的降到矮的）要降到露不全才算；
        //   换了一块面板、又往上升了：不是在收
        if (vis == null || vis != visPrev) {
            closing = false;
            settled = false;
        } else if (falling) {
            if (settled || P < Math.min(vis.getHeight(), bottom.getHeight()) - Ui.dpf(1f)) closing = true;
        } else if (P > pPrev + 0.5f) {
            closing = false;
            settled = false;
        } else if (!closing && now - stillAt > 120L) {
            settled = true;
        }
        pPrev = P;
        visPrev = vis;
        int real = 0;                                            // 微信那边现在亮着哪一页
        if (on && vis != null && !closing) {
            if (V.nameHas(vis, "AppPanel")) real = 1;
            else if (vis == popChild && popKind != 0) real = popKind;                 // 还是那块面板：不重认
            else if (hasAppPanel(vis, 0)) real = 1;
            else real = 2;
        }
        // 手指刚点了加号 / 表情（intent）：玻璃马上照点的那一个开，不等微信那一页亮出来；微信跟上了、等太久了、键盘起来了就作废
        if (intentKind != 0 && (real == intentKind || now - intentAt > 900L || !on || (imeUp && real == 0))) intentKind = 0;
        final int kind = intentKind != 0 ? intentKind : real;
        final View child = kind != 0 && kind == real ? vis : null;                    // 能摆进卡片的那一页（微信还没换过来时没有）
        if (real == 0 && tapKind != 0 && now - tapAt < 1500L && now - tapNote > 250L && Tune.f("bar.where", 0f) > 0.5f) {
            tapNote = now;
            Main.i("chat bar: " + (tapKind == 1 ? "plus" : "emoji") + " tapped " + (now - tapAt) + "ms ago, no card: showing=" + Math.round(P) + "px keyboard=" + imeUp
                    + " closing=" + closing + " kids: " + kids(bottom));
        }
        if (Tune.f("bar.where", 0f) > 0.5f && now - whereT > 700L) {
            whereT = now;
            Main.i("chat bar: where | showing=" + Math.round(P) + " keyboard=" + imeUp + " kids: " + kids(bottom) + " | " + where());
        }
        if (!on && !bared.isEmpty()) restoreBacks();
        final boolean kindChanged = kind != popKind;
        if (kindChanged) {
            popKind = kind;
            popAt = modeAt = now;
            Main.i("chat bar: card " + (kind == 1 ? "plus" : kind == 2 ? "emoji" : "closed") + (kind != real ? " (ahead of wechat, which shows " + real + ")" : "") + ", panel="
                    + (vis == null ? "-" : vis.getClass().getSimpleName() + " " + vis.getWidth() + "x" + vis.getHeight()) + ", " + Math.round(P) + "px of "
                    + bottom.getHeight() + " showing, keyboard=" + imeUp + " closing=" + closing);
        }
        final boolean childChanged = child != popChild;
        if (childChanged && child != null) bareUntil = now + 800L;
        popChild = child;
        panelP = P;
        // 卡片多大：两张同宽（左右顶到边）同高。高跟表情那张走——它是面板里实际有东西的那一截，照卡片的宽缩一点；
        // 加号那一页比它矮，原样大小摆在正中（cardOff = 卡片上沿对着那一页上沿往上多少）
        final float cw = cardWidth(kind);
        if (kind != 0) cardH = cardHeight(kind);                 // 玻璃的大小是定死的（微信那一页还没亮出来时玻璃先长）
        if (child != null && child.getWidth() > 0) {
            // 微信那一页照卡片的宽等比缩，卡片里露出其中 cardVis 那么高的一截
            cardVis = cardH * child.getWidth() / cw;
            if (kind == 2) {
                // 表情：从那一页的顶上露起；把那一页自己也改成这么高，它底下那排（删除、发送）和最后几行表情才不会被裁在卡片外面
                cardOff = 0f;
                fit(child, cardVis);
            } else {
                // 加号：露出图标那一截（上下居中）；图标比卡片还高就从图标顶上露起
                if (bandHi <= 0f || childChanged || (now - cardScanT > 300L && now - popAt < 2000L)) {
                    cardScanT = now;
                    contentHeight(child);
                    final boolean first = bandHi <= 0f || childChanged;
                    bandLo = scanHi > 0f ? scanLo : 0f;
                    bandHi = scanHi > 0f ? scanHi : child.getHeight();
                    if (first) Main.i("chat bar: plus card " + Math.round(cw) + "x" + Math.round(cardH) + ", page " + child.getWidth() + "x" + child.getHeight()
                            + ", icons from " + Math.round(bandLo) + " to " + Math.round(bandHi) + ", showing " + Math.round(cardVis) + "px of it");
                }
                final float band = bandHi - bandLo;
                cardOff = band <= cardVis ? (bandLo + bandHi - cardVis) / 2f : bandLo - Ui.dpf(8f);
            }
        }
        if (kind != 2 && fitView != null && now - popAt > 900L) unfit();          // 表情卡片关了一会儿：那一页的高还给微信
        // 融合玻璃这个视图要往上长到装得下卡片；关了之后等它缩回去、没人按着了再缩回来。长、缩的那一下每块换个坐标（引擎 shift），
        // 正在回弹的键不会被打断；这一帧不画，排完版再画
        // 手指刚按到加号 / 表情键上就先长好（照作者现成那份的做法）：换大小那一下要重建玻璃的几层画布，会顿一下，
        // 放在按下的那一刻，松手后卡片弹出来时就不顿了
        int wantUp = up;
        final float slack = Ui.dpf(Tune.f("card.gap", 8f)) + Ui.dpf(4f);
        if (kind != 0) {
            wantUp = Math.max(up, (int) Math.ceil(cardH + slack));
        } else if (on && tapKind != 0 && now - tapAt < 600L && up == 0 && bottom.getWidth() > 0) {
            wantUp = (int) Math.ceil(Math.max(cardHeight(1), cardHeight(2)) + slack);
        } else if (up > 0 && !sunk && !blobTook && now - popAt > 900L && now - tapAt > 600L && !blob.visible(MIC) && !pageWas[END]
                && (!blob.visible(END) || blob.halfHeight(END) < Ui.dpf(ROW_DP))) {
            wantUp = 0;
        }
        if (wantUp != up) {
            final int d = wantUp - up;
            up = wantUp;
            blob.shift(0f, d);
            for (int i = 0; i < SLOTS; i++) {
                have[i * 4 + 1] += d;
                have[i * 4 + 3] += d;
            }
            fromY += d;
            plusY += d;
            emojiY += d;
            emoTapY += d;
            gt += d;
            gb += d;
            final ViewGroup.MarginLayoutParams lp = (ViewGroup.MarginLayoutParams) blob.getLayoutParams();
            lp.topMargin = -(room + up);
            lp.height += d;
            blob.setLayoutParams(lp);
            skip = true;
        }
        // 输入栏离“沉到底”还有多高：
        //   卡片开着，或者手指刚点了加号 / 表情、正等那一页出来 → 0（待在最底下；微信把它往上带多少，这里就按回去多少）；
        //   卡片刚关、那一格换成了给键盘占位 → 弹回那么高（浮到键盘上面），到了就交还给微信；
        //   卡片刚关、面板在往下收 → 留在 0，微信把那一格降到底就交还；
        //   平时 → 跟着微信走，不加戏
        final boolean expecting = on && kind == 0 && tapKind != 0 && tapFrom != tapKind && now - tapAt < 700L && !imeUp;
        // 给键盘占位：没有面板亮着，并且键盘在；键盘还没报上来的话，要那一格不在往下降、并且原样待了一小会儿才算
        // （收卡片时微信会先把那一页藏掉、再把那一格降下去——那不是占位，原来在这儿把输入栏往上弹过一下）
        final boolean holder = vis == null && P > 0.5f && (imeUp || (now - fallAt > 250L && now - stillAt > 150L));
        if (kind != 0 || expecting) {
            sunk = true;
            lift.to(0f);
        } else if (sunk) {
            lift.to(holder ? P : 0f);
        } else {
            lift.snap(P);
        }
        if (lift.moving()) lift.step(dt);
        if (kind == 0 && !expecting && sunk && vis == null && (P < 1f || (holder && lift.x >= P - 0.5f))) {
            sunk = false;
            lift.snap(P);
        }
        shiftY = P - Math.max(0f, Math.min(P, lift.x));
        if (Tune.f("bar.trace", 0f) > 0.5f && (P > 0.5f || sunk || now - tapAt < 1500L || now - traceT < 600L)) {
            if (P > 0.5f || sunk) traceT = now;
            Main.i("chat bar: trace t=" + (now % 100000L) + " P=" + Math.round(P) + " raw=" + Math.round(raw) + " lift=" + Math.round(lift.x) + " shift=" + Math.round(shiftY)
                    + " kind=" + kind + "/" + real + " vis=" + (vis == null ? "-" : vis.getClass().getSimpleName()) + " closing=" + closing + " sunk=" + sunk + " ime=" + imeUp
                    + " late=" + Math.round(lateDelta) + " | " + chain());
        }
        if (host.getTranslationY() != shiftY) host.setTranslationY(shiftY);
        for (int i = 1; i < stack.getChildCount(); i++) {
            final View k = stack.getChildAt(i);
            if (k == bottom) break;
            if (k.getTranslationY() != shiftY) k.setTranslationY(shiftY);
        }
        // 面板在动、卡片开着、刚点过键：这一帧画的时候再核对一次位置（lateFix），画完再量一次留着下一帧对账（audit）
        if (lateView != null && (P > 0.5f || sunk || now - tapAt < 1500L || now - moveAt < 500L)) {
            lateView.invalidate();
            armedSeq = frameSeq;
            footer.removeCallbacks(afterDraw);
            footer.post(afterDraw);
        }
    }

    // ---------------------------------------------------------------- 微信是在“画”的那一步才挪面板的：补上慢的那一帧

    private View lateView;
    private int frameSeq, armedSeq = -1, lateSeq = -1, afterSeq = -1;
    private float rawPrev, preP, lateP, afterP, lateDelta, lateMax;
    private int lateFixed, lateMissed, lateNotRun;
    private long moveAt;
    private boolean predict, lateWarned;
    private final RectF pr = new RectF();
    private final int[] pxy = new int[2];
    private final Runnable afterDraw = new Runnable() {
        @Override
        public void run() {
            try {
                if (host == null || failed) return;
                afterP = showing();
                afterSeq = frameSeq;
            } catch (Throwable ignored) {
            }
        }
    };

    /** 面板那一格（ChatFooterBottom）现在在屏幕里露出多高：照窗口里的实际位置量（微信的平移算在里面，这里自己加的位移不算）。 */
    private float showing() {
        if (!V.rectIn(bottom, footer, pr)) return 0f;
        footer.getLocationInWindow(pxy);
        final int fy = pxy[1];
        parent.getLocationInWindow(pxy);
        return Math.max(0f, Math.min(bottom.getHeight(), pxy[1] + parent.getHeight() - (fy + pr.top)));
    }

    /** bar.predict：-1（默认）自动——画的时候补不上才往前估；0 不估；1 一直估。 */
    private boolean predicting() {
        final float v = Tune.f("bar.predict", -1f);
        return v < -0.5f ? predict : v > 0.5f;
    }

    /**
     * 这一帧画到这儿（这个小视图排在输入栏那几层前面）时再量一次面板的位置。
     * 微信的面板是在“画”的那一步才往前挪的（和列表惯性滚动一个路数），开画之前（pop）量到的是上一帧的位置；
     * 照那个数去按住输入栏，就永远晚一帧——面板这一帧挪了多少，输入栏和聊天内容就错开多少。
     * 这里发现又挪了，就把输入栏、融合玻璃、聊天列表、卡片里那一页的位移当场补上（位移是画完才交给显卡的，这一帧就生效）。
     * bar.late 0 = 不补（回到原来的样子，对比用）。
     */
    private void lateFix() {
        if (failed || host == null || blob == null) return;
        try {
            lateSeq = frameSeq;
            lateDelta = 0f;
            final float P = showing();
            lateP = P;
            if (!sunk || predicting() || Tune.f("bar.late", 1f) < 0.5f) return;
            final float ns = P - Math.max(0f, Math.min(P, lift.x));
            final float d = ns - shiftY;
            if (Math.abs(d) < 0.5f) return;
            lateDelta = d;
            if (Math.abs(d) > lateMax) lateMax = Math.abs(d);
            shiftY = ns;
            panelP = P;
            host.setTranslationY(ns);
            for (int i = 1; i < stack.getChildCount(); i++) {
                final View k = stack.getChildAt(i);
                if (k == bottom) break;
                k.setTranslationY(ns);
            }
            blob.setTranslationY(ns);
            if (list != null) list.setTranslationY(ns);
            if (dressed) bottom.setTranslationY(bottom.getTranslationY() + d);
        } catch (Throwable t) {
            if (!lateWarned) {
                lateWarned = true;
                Main.w("chat bar: late fix failed: " + t);
            }
        }
    }

    /**
     * 对账（每帧开画之前）：上一帧画的时候补上了没有。面板动完之后记一行日志：补了几帧、有几帧没补上、最大的一步多少像素。
     * 没补上的占了多数（微信挪得比我们那个小视图还晚，或者小视图没被画到）：之后改成按上一帧走了多少往前估一帧（predict）。
     */
    private void audit(float raw, long now) {
        if (armedSeq == frameSeq - 1) {
            final boolean ran = lateSeq == armedSeq;
            if (ran && lateDelta != 0f) lateFixed++;
            if (afterSeq == armedSeq && Math.abs(afterP - (ran ? lateP : preP)) > 0.5f) {
                if (ran) lateMissed++;
                else lateNotRun++;
            }
        }
        if (Math.abs(raw - preP) > 0.5f) {
            moveAt = now;
        } else if (now - moveAt > 500L && (lateFixed | lateMissed | lateNotRun) != 0) {
            Main.i("chat bar: panel moved; frames fixed while drawing=" + lateFixed + ", missed=" + lateMissed + ", late view not drawn=" + lateNotRun
                    + ", biggest late step=" + Math.round(lateMax) + "px" + (predicting() ? ", predicting" : ""));
            if (!predict && lateMissed + lateNotRun >= 3 && lateMissed + lateNotRun > lateFixed) {
                predict = true;
                Main.w("chat bar: wechat moves the panel later than the late view is drawn; predicting one frame ahead from now on");
            }
            lateFixed = lateMissed = lateNotRun = 0;
            lateMax = 0f;
        }
        preP = raw;
    }

    /** 面板里从上往下多少是有东西的（图标、字、翻页的小点），下面留和上面一样多的边。找不到就是整块。 */
    private float contentHeight(View kid) {
        scanLo = Float.MAX_VALUE;
        scanHi = 0f;
        scan(kid, kid, 0);
        if (scanHi <= 0f) return kid.getHeight();
        final float pad = Math.max(Ui.dpf(14f), Math.min(scanLo, Ui.dpf(28f)));
        return Math.max(Ui.dpf(96f), Math.min(kid.getHeight(), scanHi + pad));
    }

    private void scan(View v, View root, int depth) {
        if (v.getVisibility() != View.VISIBLE || v.getWidth() <= 0 || v.getHeight() <= 0) return;
        if (v instanceof ViewGroup && ((ViewGroup) v).getChildCount() > 0) {
            if (depth >= 12) return;
            final ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) scan(g.getChildAt(i), root, depth + 1);
            return;
        }
        final boolean leaf = (v instanceof android.widget.ImageView && ((android.widget.ImageView) v).getDrawable() != null)
                || (v instanceof android.widget.TextView && ((android.widget.TextView) v).length() > 0);
        if (!leaf || !V.rectIn(v, root, tmp)) return;
        if (tmp.right <= 1f || tmp.left >= root.getWidth() - 1f) return;          // 别的页上的（横着排在屏幕外面）
        scanLo = Math.min(scanLo, tmp.top);
        scanHi = Math.max(scanHi, tmp.bottom);
    }

    private boolean closing;
    private float pPrev;

    private long traceT;

    /** 诊断（bar.trace 1）：输入栏、聊天列表往上各几层，每层现在的位移、窗口里的位置、身上有没有老式的视图动画。 */
    private String chain() {
        final StringBuilder sb = new StringBuilder();
        final int[] q = new int[2];
        View c = bottom;
        for (int i = 0; i < 7 && c != null; i++) {
            c.getLocationInWindow(q);
            sb.append(c.getClass().getSimpleName()).append(" ty=").append(Math.round(c.getTranslationY())).append(" y=").append(q[1]).append(" top=").append(c.getTop())
                    .append(c.getVisibility() == View.VISIBLE ? "" : " hidden").append(c.getAnimation() != null ? " ANIM" : "").append(" / ");
            c = c.getParent() instanceof View ? (View) c.getParent() : null;
        }
        sb.append("| list: ");
        c = list != null ? list : content;
        for (int i = 0; i < 4 && c != null; i++) {
            c.getLocationInWindow(q);
            sb.append(c.getClass().getSimpleName()).append(" ty=").append(Math.round(c.getTranslationY())).append(" y=").append(q[1]).append(c.getAnimation() != null ? " ANIM" : "").append(" / ");
            if (c == content) break;
            c = c.getParent() instanceof View ? (View) c.getParent() : null;
        }
        return sb.toString();
    }

    /** 诊断：从面板那一格往上，每一层排在哪、滚了多少、挪了多少、边距多少。 */
    private String where() {
        final StringBuilder sb = new StringBuilder();
        final int[] xy = new int[2];
        View cur = bottom;
        for (int i = 0; i < 6 && cur != null; i++) {
            cur.getLocationInWindow(xy);
            sb.append(cur.getClass().getSimpleName()).append(" top=").append(cur.getTop()).append(" h=").append(cur.getHeight()).append(" scrollY=").append(cur.getScrollY())
                    .append(" ty=").append(Math.round(cur.getTranslationY())).append(" winY=").append(xy[1]);
            if (cur.getLayoutParams() instanceof ViewGroup.MarginLayoutParams) {
                final ViewGroup.MarginLayoutParams m = (ViewGroup.MarginLayoutParams) cur.getLayoutParams();
                sb.append(" mt=").append(m.topMargin).append(" mb=").append(m.bottomMargin);
            }
            sb.append(" pb=").append(cur.getPaddingBottom()).append(" / ");
            if (cur == parent) break;
            cur = cur.getParent() instanceof View ? (View) cur.getParent() : null;
        }
        final int[] q = new int[2];
        View c = list != null ? list : content;
        for (int i = 0; i < 8 && c != null; i++) {
            c.getLocationInWindow(q);
            sb.append(c == list ? "list " : c == content ? "content " : "").append(c.getClass().getSimpleName()).append(" top=").append(c.getTop()).append(" h=").append(c.getHeight())
                    .append(" ty=").append(Math.round(c.getTranslationY())).append(" scrollY=").append(c.getScrollY()).append(" winY=").append(q[1])
                    .append(" pb=").append(c.getPaddingBottom());
            if (c.getLayoutParams() instanceof ViewGroup.MarginLayoutParams) sb.append(" mb=").append(((ViewGroup.MarginLayoutParams) c.getLayoutParams()).bottomMargin);
            sb.append(" / ");
            if (c == content) break;
            c = c.getParent() instanceof View ? (View) c.getParent() : null;
        }
        return sb.toString();
    }

    private static String kids(View v) {
        if (!(v instanceof ViewGroup)) return v.getClass().getSimpleName();
        final ViewGroup g = (ViewGroup) v;
        final StringBuilder sb = new StringBuilder();
        for (int i = 0; i < g.getChildCount() && i < 8; i++) {
            final View k = g.getChildAt(i);
            sb.append(k.getClass().getSimpleName()).append(k.getVisibility() == View.VISIBLE ? "" : k.getVisibility() == View.GONE ? "(gone)" : "(hidden)")
                    .append(' ').append(k.getWidth()).append('x').append(k.getHeight()).append("; ");
        }
        return sb.toString();
    }

    /** 页面里的内容按玻璃的轮廓裁：圆角走引擎 GlassShape 的连续曲率（和着色器里那条一致）。 */
    private static final class Clip extends ViewOutlineProvider {
        private final Path path = new Path();
        private float l, t, w, h, radius = -1f;

        void set(View v, float left, float top, float width, float height, float r) {
            if (Math.abs(r - radius) < 0.5f && l == left && t == top && w == width && h == height) return;
            radius = r;
            l = left;
            t = top;
            w = width;
            h = height;
            v.invalidateOutline();
        }

        @Override
        public void getOutline(View v, Outline o) {
            if (w <= 0f || h <= 0f) return;
            // 系统只肯照圆角矩形裁（任意路径的轮廓它不裁）。玻璃自己的轮廓是连续曲率的，和圆弧差不到圆角的 2%，内容又到不了角上，看不出来
            final float r = Math.max(0f, Math.min(radius, Math.min(w, h) / 2f));
            o.setRoundRect(Math.round(l), Math.round(t), Math.round(l + w), Math.round(t + h), r);
        }
    }

    /**
     * 微信的面板摆进那张玻璃页里：玻璃这一帧长到多大、在哪，面板就缩放、挪到哪（玻璃还小的时候面板是压扁的、透明的，
     * 长过一半才淡进来）；四角按玻璃的轮廓裁掉；面板自己那几层不透明的底拿掉，底下的玻璃才看得见。
     */
    private void panel(long now) {
        final boolean open = popKind != 0 && popChild != null && popSlot >= 0 && page[popSlot] && shown[popSlot];
        // 内容的透明度（照作者那份测试页）：开的时候晚 110 毫秒才淡入（玻璃先长到大半），弹簧 300、不过冲；关的时候弹簧 700 淡掉
        if (open) {
            if (cardKid != popChild) pageA.snap(0f);          // 换了一页：从透明开始
            cardKid = popChild;
            cardSlot = popSlot;
            cardW = have[popSlot * 4 + 2] - have[popSlot * 4];
            kidVis = cardVis;
            kidOff = cardOff;
            if (now - popAt >= 110L) pageA.config(300f, 1f).to(1f);
        } else if (pageA.x > 0f || pageA.moving()) {
            pageA.config(700f, 1f).to(0f);
        }
        if (pageA.moving()) pageA.step(dt);
        final float a = Math.max(0f, Math.min(1f, pageA.x));
        final int i = cardSlot;
        final View kid = cardKid;
        fading = kid != null && (pageA.moving() || (open && a < 1f));
        // 开着，或者刚关、内容还没淡完的那一小会儿
        final boolean live = kid != null && blob.visible(i) && kid.getWidth() > 0 && kidVis > 1f && cardW > 1f
                && (open || (a > 0.01f && kid.getVisibility() == View.VISIBLE));
        if (!live || !V.rectIn(bottom, footer, r)) {
            cardKid = null;
            fading = false;
            pageA.snap(0f);
            undress();
            // 输入栏沉在底下、而那一页没摆在卡片里（卡片刚关还没交还给微信；玻璃先开了、微信那一页还没换过来）：
            // 面板要是亮着，会按原样盖在输入栏上，先藏着
            final float al = sunk ? 0f : 1f;
            if (bottom.getAlpha() != al) bottom.setAlpha(al);
            return;
        }
        // 面板在那一格里的位置（一般就是左上角）；卡片对着它从 kidOff 那一行起、往下 kidVis 那么高的一截（加号那一页比卡片矮：上下各空一截）
        final float kl = kid.getLeft(), kt = kid.getTop() + kidOff, kw = kid.getWidth();
        final float hw = blob.halfWidth(i), hh = blob.halfHeight(i);
        final float left = blob.x(i) - hw + blob.getLeft(), top = blob.y(i) - hh + blob.getTop() + blob.getTranslationY();
        final float sx = Math.max(0.02f, 2f * hw / kw), sy = Math.max(0.02f, 2f * hh / kidVis);
        if (bottom.getPivotX() != 0f) bottom.setPivotX(0f);
        if (bottom.getPivotY() != 0f) bottom.setPivotY(0f);
        bottom.setScaleX(sx);
        bottom.setScaleY(sy);
        bottom.setTranslationX(left - r.left - kl * sx);
        bottom.setTranslationY(top - r.top - kt * sy);
        if (bottom.getAlpha() != a) bottom.setAlpha(a);
        clip.set(bottom, kl, kt, kw, kidVis, blob.radius(i) / Math.min(sx, sy));
        if (!dressed) {
            dressed = true;
            bottom.setOutlineProvider(clip);
            bottom.setClipToOutline(true);
        }
        if (now < bareUntil) bare(bottom, 0);
    }

    private View cardKid;
    private int cardSlot = MIC;
    private float cardW;

    private void undress() {
        if (!dressed) return;
        dressed = false;
        bottom.setScaleX(1f);
        bottom.setScaleY(1f);
        bottom.setTranslationX(0f);
        bottom.setTranslationY(0f);
        bottom.setClipToOutline(false);
        bottom.setOutlineProvider(ViewOutlineProvider.BACKGROUND);
    }

    /** 面板里大块的不透明底（整页的底色、一整条的底）拿掉，记下来（card 关掉时放回去）。小东西（一格图标自己的底）不动。 */
    private void bare(View v, int depth) {
        if (v.getVisibility() != View.VISIBLE) return;
        final Drawable d = v.getBackground();
        // 矮的（不到 56dp，比如表情页里带一道小横杠的那一条）要几乎通栏才算“页面的底”，免得把搜索框这类控件自己的底也拿掉
        final boolean tall = v.getHeight() >= Ui.dp(56f);
        if (d != null && v.getWidth() >= bottom.getWidth() * (tall ? 0.6f : 0.95f) && v.getHeight() >= Ui.dp(12f) && solid(d)) {
            bared.add(new Object[]{new WeakReference<>(v), d});
            v.setBackground(null);
            Main.i("chat bar: page background removed from " + v.getClass().getSimpleName() + " (" + d.getClass().getSimpleName() + ")");
        }
        if (!tall || depth >= 6 || !(v instanceof ViewGroup)) return;
        final ViewGroup g = (ViewGroup) v;
        for (int i = 0; i < g.getChildCount(); i++) {
            final View k = g.getChildAt(i);
            if (k.getHeight() >= Ui.dp(12f)) bare(k, depth + 1);
        }
    }

    private static boolean solid(Drawable d) {
        if (d instanceof ColorDrawable) return (((ColorDrawable) d).getColor() >>> 24) > 0x20;
        return d.getOpacity() != android.graphics.PixelFormat.TRANSPARENT;
    }

    private void restoreBacks() {
        for (int i = 0; i < bared.size(); i++) {
            final Object[] e = bared.get(i);
            final View v = (View) ((WeakReference<?>) e[0]).get();
            if (v != null && v.getBackground() == null) v.setBackground((Drawable) e[1]);
        }
        bared.clear();
    }

    /**
     * 聊天内容往下伸到输入栏底下，伸多少 = 输入栏区加它下面那条空白的高度；列表的下留白加同样多。
     * 页面开着（或者输入栏还沉在底下没浮回去）：再多伸面板露出来的那么高——聊天内容和没开面板时一样长，一点不动；
     * 那时输入栏离“沉到底”还差多少，列表就整体往上挪多少（从键盘换到页面、换回来的那一下，列表和输入栏一起走，不跳）。
     */
    private void extend() {
        int ext = host.getHeight();
        for (int i = 1; i < stack.getChildCount(); i++) {
            View k = stack.getChildAt(i);
            if (k == bottom) break;
            if (k.getVisibility() != View.GONE) ext += k.getHeight();
        }
        final int top = -ext;
        ViewGroup.LayoutParams lp = footer.getLayoutParams();
        if (lp instanceof ViewGroup.MarginLayoutParams) {
            ViewGroup.MarginLayoutParams m = (ViewGroup.MarginLayoutParams) lp;
            if (m.topMargin != top) {
                m.topMargin = top;
                footer.setLayoutParams(m);
            }
        }
        if (list != null) {
            // 微信把聊天列表外面那一层和输入栏区一起往上平移了；输入栏沉下去多少，列表就挪回来多少——卡片开着时聊天内容待在原地
            if (list.getTranslationY() != shiftY) list.setTranslationY(shiftY);
            // 挪回来的那一截超出了它外面那一层（微信往上平移的那一层）的范围，不放开会被裁掉——卡片后面就是一片黑，
            // 玻璃没东西可折射（2026-12-05 作者看到的“没有液态玻璃”就是这个）。一层视图裁不裁自己，听的是它上一层的开关，
            // 所以要放开的是“被平移的那一层”的上一层
            if (list.getParent() instanceof View && ((View) list.getParent()).getParent() instanceof ViewGroup) {
                final ViewGroup outer = (ViewGroup) ((View) list.getParent()).getParent();
                final boolean free = shiftY > 0.5f;
                if (free == outer.getClipChildren()) outer.setClipChildren(!free);
            }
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
