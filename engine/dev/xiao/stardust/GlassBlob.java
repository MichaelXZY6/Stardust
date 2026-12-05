/*
 * 融合玻璃。几块形状在同一个着色器里按平滑并集合成一块，所以靠近时像水珠一样连上、拉开时断开。
 * 着色器全文和出处（LiquidGlass 的多形状 AGSL，Apache 2.0；Kyant 的折射，Apache 2.0；studio 的 smin，MIT）见 GlassBlobMath 的文件头。
 * 手感（按下鼓起、跟手拉伸、松手回弹）的数全部出自 GlassControlMath（Kyant 原版按钮、开关）。许可全文见工程根目录的 第三方许可.md。
 */
package dev.xiao.stardust;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RuntimeShader;
import android.util.Log;
import android.view.Choreographer;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewParent;

/**
 * 一个视图里装最多 8 块（MAX）会融合的形状（圆角矩形；圆、胶囊是它的特例），共用一张底图、一个着色器。
 * 只加过 ≤ 4 块时用四块那支着色器（GlassBlobMath.AGSL，已经在作者手机上编过），画法、设的 uniform 和第四步一模一样；
 * 加了第 5 块，这一个 GlassBlob 才换成八块那支（GlassBlobMath.AGSL8，没在真机上编过）。
 *
 * 用法：
 *   GlassBlob b = new GlassBlob(context, scene);          // scene：玻璃后面是什么（GlassScene 等，同 GlassView）
 *   int i = b.add(中心x, 中心y, 宽, 高, 圆角);              // 视图坐标、像素；返回第几块（0..MAX-1）
 *   b.draggable(i, true);                                 // 能拖着走（水珠）；默认是按钮式（被粘着挪一点、朝拖的方向拉长）
 *   b.fill(i, argb, 透明度);                               // 铺在这块玻璃上的颜色（0 = 透明款；着色款传 着色, 0.75）
 *   b.onTap(i, () -> …);  b.onMiss(() -> …);              // 点了这一块 / 按下的地方哪一块都不是（这时事件照样漏给下面）
 *   b.place(i, …) / b.snap(i, …)                          // 弹过去（带过冲）/ 直接跳过去
 *   b.hide(i, 退到x, 退到y) / b.show(i, 从x, 从y)            // 缩成一个点收起 / 从一个点长出来（再 place 到要去的地方）
 *   b.merge(k)                                            // 融合的软硬（像素），挂在弹簧上慢慢变
 *   b.onLayout((blob, w, h) -> …)                         // 视图有了大小（或大小变了）时摆形状
 *   b.onContent((c, blob) -> …)                           // 玻璃画完之后画字和图标（视图坐标；用 x(i) y(i) halfWidth(i)… 取这一帧的样子）
 *   b.sheen(i, GlassSheen.GLASS)                          // 这一块加 SHEEN（菲涅尔 + 眩光 + 暗边），null = 不加（默认）
 *   b.outline(GlassKit.lightRing())                       // 浅色主题纯色底上的 1dp 细边（裁决 7；深色传 0 = 不描，默认 0）
 *   b.press(i, x, y) / b.drag(i, x, y) / b.unpress(i)       // 外面自己管手势时（GlassKit.KeyGroup）：按下、手指挪了、松手，手感和自己管时一样
 *   b.rigid(i, true)                                      // 这一块不 duang（输入框）：不鼓、不跟手、拖不动、融上断开不晃，照样参加融合；按在它上面的触摸漏给下面
 *   b.onFrame(() -> …)                                    // 每出一帧、形状算完之后叫一次（不画东西）；弹簧都停了就不再叫；回调里可以调 place，不会重复排帧
 *   b.mapX(i, px) mapY(i, py)                             // 摆的坐标（place / snap 给的）里的一点这一帧该在哪：面板里的字和键跟着玻璃动，优先用这个
 *   b.shiftX(i) shiftY(i) scaleX(i) scaleY(i)             // 这一帧相对“摆的位置和大小”的位移和缩放（缩放围着这一帧的中心，见 scaleX 的说明）
 *   b.blur(dp)                                            // 整个 GlassBlob 的模糊半径，默认 2dp（BLUR_DP）
 *
 * 大块（短边 > 100dp 的面板）按住拖：鼓起、拉伸、被粘着挪都按尺寸封顶（GlassBlobMath“大块”那一节，数是 原工程 自己定的）；
 * 短边 ≤ 100dp 的块手感和 Kyant 原版一个数都不差。
 *
 * 融合的软硬：默认 k = 8dp（DEFAULT_K_DP，作者 2026-12-04 在真机上定的“把引力整体调低一个档次”）。摆形状时让平时的缝 ≥ k：
 * 两块平时各是各的、互不吸引，按下鼓起、长菜单、挤出发送圆那一下才融（开工卡/2026-12-04-融合加duang样板.md 最后一节）。
 *
 * 画法：自己是一块铺满整个视图的 GlassSurface（纯矩形、增艳、模糊 2dp、不挂引擎的折射和亮边阴影），
 * 引擎留给自定义着色器的那一级（tail）挂 GlassBlobMath.AGSL：形状、折射、亮边、外阴影、抗锯齿全在着色器里，按距离场出覆盖率。
 * 所以外阴影只画在这个视图里面：形状离视图边要留够 52dp（阴影伸出去的距离），不然阴影被切掉一截。
 *
 * 着色器编不过（或者设参数时出错）：不崩，退成几块半透明圆角色块，打一行 Log.w("Stardust", "glass: blob shader failed: 系统给的原文")；
 * 编过了打一行 "glass: blob shader ok"（整个进程各打一次）。引擎的总开关关了（GlassSurface.setEnabled(false)）也画色块。
 * 八块那支编不过（或设参数出错）：整个进程只试一次、打一行 Log.w("Stardust", "glass: blob8 shader failed: 系统给的原文")，
 * 这个 GlassBlob 的前四块照旧走四块那支，第 5～8 块画半透明圆角色块，不崩；之后再加第 5 块的 GlassBlob 不再试，直接这样画。
 * 编过了打一行 Log.i("Stardust", "glass: blob8 shader ok")（整个进程一次）。
 *
 * SHEEN、浅色细边（outline）是每块各画一笔（不是按合起来的距离场画）：平时各是各的时候和单块一模一样；某块和别的块之间的缝
 * 小于融合软硬 k（碰上、叠住、包在里面）时，它那一笔按缝的大小淡掉（GlassBlobMath.edgeVisible，约 0.06 秒的指数淡入淡出），
 * 免得老轮廓上的光圈、暗线露在合起来的玻璃里面。所以键组按下、加号菜单长出来、挤发送圆的那几帧，融着的那几块没有 SHEEN、没有细边，
 * 拉开了再淡回来。按合起来的距离场在 BLOB 着色器里画（设计六·1 的原意）要改那段已经在作者手机上编过的着色器、还要多算法线，
 * 没有真机验不了编不编得过、贵不贵，这一轮没动。
 *
 * 位移、缩放：照 GlassView 覆写了 setTranslationX / Y、setScaleX / Y（键盘每帧改 translationY 时引擎跟得上）；用 View.animate() 挪它
 * 或它的祖先之前照旧调 GlassKit.motion(view)。
 *
 * 静止时一帧不出：所有弹簧都停了就不再挂帧回调。手指落在某一块上（或融出来的颈部上，归最近的那块），这次触摸就归它
 * （不许上级拦），和 GlassButton 一样。同一时间只跟一根手指、只拖一块；第二根手指按在别的块上不起作用。
 */
final class GlassBlob extends View implements Choreographer.FrameCallback {
    interface Painter {
        void paint(Canvas c, GlassBlob blob);
    }

    interface Layout {
        void layout(GlassBlob blob, int width, int height);
    }

    static final int MAX = GlassBlobMath.MAX;
    /** 默认的融合软硬（dp）：8。作者 2026-12-04 定的口径，见类头。 */
    static final float DEFAULT_K_DP = 8f;

    private static boolean FAILED, LOGGED_OK;
    /** 八块那支：整个进程只要失败过一次就不再试；编过了只打一次 ok。 */
    private static boolean FAILED8, LOGGED8_OK;
    private static final Paint BLOCK = new Paint(Paint.ANTI_ALIAS_FLAG);
    private static final float[] RGBA = new float[4];

    final GlassSurface glass;
    /** 现在挂在玻璃上的那支（shader4 或 shader8）。 */
    private RuntimeShader shader;
    /** 四块那支（构造时编）；八块那支（加第 5 块时才编，编不过是 null）。 */
    private RuntimeShader shader4, shader8;
    /** 已经试过换八块那支（每个 GlassBlob 最多试一次）；八块那支设参数出错了、下一次 onDraw 换回四块那支。 */
    private boolean tried8, downgrade;
    private boolean broken, released;
    /** 这一帧引擎画的是退路色块（总开关关着）：那时不再另补第 5～8 块的色块。 */
    private boolean drewFallback;
    /** 整个 GlassBlob 的模糊半径（dp）。 */
    private float blurDp = GlassBlobMath.BLUR_DP;
    private Runnable frame;

    private final GlassBlobMath.Shape[] shapes = new GlassBlobMath.Shape[MAX];
    private final int[] fillArgb = new int[MAX];
    private final float[] fillAlpha = new float[MAX];
    private final Runnable[] taps = new Runnable[MAX];
    private final GlassSheenMath.Preset[] sheens = new GlassSheenMath.Preset[MAX];
    /** 每块各画的 SHEEN / 细边现在是几成（融着时淡掉，见 GlassBlobMath.edgeVisible）。 */
    private final float[] edgeFade = new float[MAX];
    private int outline;
    private static final Paint RING = new Paint(Paint.ANTI_ALIAS_FLAG);

    static {
        RING.setStyle(Paint.Style.STROKE);
    }
    private int count;
    private final GlassBlobMath.Spring merge;
    private final GlassBlobMath.Links links = new GlassBlobMath.Links();
    private Runnable miss;
    private Painter content;
    private Layout layout;

    // 手势
    private int active = -1, pointer = -1;
    private float grabX, grabY, downX, downY;
    private boolean tapAlive;
    private final float slop, minTouch;

    // 帧
    private final GlassBlobMath.FrameGate gate = new GlassBlobMath.FrameGate();
    private long last;

    private final GlassSurface.Uniforms uniforms = (s, g) -> push(s, g.padding(), s != null && s == shader8 ? MAX : GlassBlobMath.MAX4);
    private final GlassSurface.Painter blocks = (c, g) -> {
        drewFallback = true;
        drawBlocks(c, 0, count);
    };

    GlassBlob(Context c, GlassSource source) {
        super(c);
        slop = ViewConfiguration.get(c).getScaledTouchSlop();
        minTouch = Ui.dpf(GlassControlMath.MIN_TOUCH_DP);
        merge = new GlassBlobMath.Spring(Ui.dpf(DEFAULT_K_DP), GlassBlobMath.MERGE_K, GlassBlobMath.MERGE_Z, GlassBlobMath.MERGE_EPS);
        glass = new GlassSurface(this, source);
        glass.rect().vibrancy().blur(Ui.dpf(blurDp)).lens(0f, 0f).mask(0, 0, 0f)
                .surface(0).tint(0).plain()
                .fallback(GlassSurface.FALLBACK_NONE).onFallback(blocks);
        shader = shader4 = compile();
        if (shader != null) glass.tail(shader, GlassBlobMath.INPUT, uniforms);
        setSoundEffectsEnabled(false);
    }

    // ================================================================= 着色器

    /** 编一份（每个 GlassBlob 一份，参数互不串）。编不过、或者试设一遍参数就出错：记下来、打日志、返回 null，之后不再试。 */
    private RuntimeShader compile() {
        if (FAILED) return null;
        RuntimeShader s;
        try {
            s = new RuntimeShader(GlassBlobMath.AGSL);
        } catch (Throwable t) {
            fail(t);
            return null;
        }
        // 先按“全是空位”试设一遍：名字写错、被编译器删掉的 uniform 在这里就会抛，不留到画的时候
        if (!push(s, 0, GlassBlobMath.MAX4)) return null;
        if (!LOGGED_OK) {
            LOGGED_OK = true;
            Log.i("Stardust", "glass: blob shader ok");
        }
        return s;
    }

    private void fail(Throwable t) {
        if (!FAILED) Log.w("Stardust", "glass: blob shader failed: " + t);
        FAILED = true;
        broken = true;
        shader = null;
    }

    /**
     * 加了第 5 块：试换八块那支。四块那支本来就没在用（编不过、出过错）就不试，照旧全画色块。
     * 八块那支编不过：前四块照旧四块那支，第 5～8 块在 onDraw 里补色块（drawBlocks(c, 4, count)）。
     */
    private void upgrade() {
        if (tried8 || shader == null || broken) return;
        tried8 = true;
        RuntimeShader s = compile8();
        if (s == null) return;
        shader8 = shader = s;
        glass.tail(s, GlassBlobMath.INPUT, uniforms);
    }

    /**
     * 自测用（主控装机后看真机上编不编得过）：只把八块那支着色器编一遍，不画、不改任何状态，日志里打结果。
     * 手机上：StandbyService --es glass blob8。
     */
    static boolean probe8() {
        try {
            new RuntimeShader(GlassBlobMath.AGSL8);
            Log.i("Stardust", "glass: blob8 shader compiles (probe)");
            return true;
        } catch (Throwable t) {
            Log.w("Stardust", "glass: blob8 shader failed (probe): " + t);
            return false;
        }
    }

    /** 编一份八块那支，和 compile() 同一个路数：编、按全是空位试设一遍。失败的话整个进程不再试。 */
    private RuntimeShader compile8() {
        if (FAILED8) return null;
        RuntimeShader s;
        try {
            s = new RuntimeShader(GlassBlobMath.AGSL8);
        } catch (Throwable t) {
            fail8(t);
            return null;
        }
        if (!push(s, 0, MAX)) return null;
        if (!LOGGED8_OK) {
            LOGGED8_OK = true;
            Log.i("Stardust", "glass: blob8 shader ok");
        }
        return s;
    }

    /** 八块那支出错：打一次日志、整个进程不再试；正挂着它的话，下一次 onDraw 换回四块那支（这里可能正在引擎建效果的半路上，不当场换）。 */
    private void fail8(Throwable t) {
        if (!FAILED8) Log.w("Stardust", "glass: blob8 shader failed: " + t);
        FAILED8 = true;
        if (shader8 != null && shader == shader8) downgrade = true;
        shader8 = null;
    }

    /** 现在挂着的那支装几块。 */
    private int slots() {
        return shader8 != null && shader == shader8 ? MAX : GlassBlobMath.MAX4;
    }

    /**
     * 省着用（主控 2026-12-04，GlassFlags.blobLean）：这个 GlassBlob 加过第 5 块、八块那支也编过了，但**这一帧看得见的不超过四块**
     * （比如输入区：加号菜单收着时只有加号、输入框、麦克风、发送）——就挂四块那支，四个槽位依次装看得见的块；看得见的超过四块
     * 那一帧再换回八块那支。八块那支每个像素要多算四块的距离、梯度、亮边，实测输入区滚动时显卡每帧多 2 毫秒左右。
     * 两支着色器逐句同文（八块那支是四块那支续写出来的），藏着的块停在很远的地方不参与，所以换的那一帧长相不变。
     * true = 现在挂的是四块那支、并且是“省着用”挂上去的（看得见的块全在这支里，不用另补色块）。
     */
    private boolean lean() {
        return shader8 != null && shader4 != null && shader == shader4 && count > GlassBlobMath.MAX4 && !broken;
    }

    private int shownCount() {
        int n = 0;
        for (int i = 0; i < count; i++) if (shapes[i].visible()) n++;
        return n;
    }

    /** 每次形状变了之后挑一遍该挂哪一支；换了返回 true（glass.tail 已经让效果重建，不用再 tailChanged）。只在两支都能用时才挑。 */
    private boolean pick() {
        if (shader8 == null || shader4 == null || broken || downgrade || count <= GlassBlobMath.MAX4) return false;
        final RuntimeShader want = GlassFlags.blobLean && shownCount() <= GlassBlobMath.MAX4 ? shader4 : shader8;
        if (want == shader) return false;
        shader = want;
        glass.tail(want, GlassBlobMath.INPUT, uniforms);
        return true;
    }

    /**
     * 每帧设一遍全部 uniform（引擎建效果之前叫它）。n = 这支着色器装几块（4 或 8），只设前 n 块。
     * 出错返回 false：四块那支出错改走色块；八块那支出错换回四块那支（fail8）。
     */
    private boolean push(RuntimeShader s, int pad, int n) {
        try {
            s.setFloatUniform("offset", -pad, -pad);
            // 省着用（lean()）：四块那支的四个槽位依次装“看得见的”块，藏着的不占槽位；别的时候槽位 = 块的序号
            final boolean lean = n == GlassBlobMath.MAX4 && s == shader4 && lean();
            int next = 0;
            for (int slot = 0; slot < n; slot++) {
                int i = slot;
                if (lean) {
                    while (next < count && !shapes[next].visible()) next++;
                    i = next < count ? next++ : count;
                }
                GlassBlobMath.Shape sh = i < count ? shapes[i] : null;
                if (sh == null || !sh.visible()) {
                    s.setFloatUniform(GlassBlobMath.SHAPE_U[slot], GlassBlobMath.PARKED, GlassBlobMath.PARKED, 1f, 1f);
                    s.setFloatUniform(GlassBlobMath.WARP_U[slot], 1f, 0f, 0f, 1f);
                    s.setFloatUniform(GlassBlobMath.CORNER_U[slot], 0f, 1f);
                    s.setFloatUniform(GlassBlobMath.FILL_U[slot], 0f, 0f, 0f, 0f);
                    s.setFloatUniform(GlassBlobMath.GLOW_U[slot], 0f);
                    continue;
                }
                s.setFloatUniform(GlassBlobMath.SHAPE_U[slot], sh.cx, sh.cy, sh.hw, sh.hh);
                s.setFloatUniform(GlassBlobMath.WARP_U[slot], sh.warp[0], sh.warp[1], sh.warp[2], sh.warp[3]);
                s.setFloatUniform(GlassBlobMath.CORNER_U[slot], sh.radius, sh.distanceScale);
                GlassBlobMath.premultiplied(fillArgb[i], fillAlpha[i], RGBA, 0);
                s.setFloatUniform(GlassBlobMath.FILL_U[slot], RGBA[0], RGBA[1], RGBA[2], RGBA[3]);
                s.setFloatUniform(GlassBlobMath.GLOW_U[slot], GlassBlobMath.GLOW_FLAT * Math.max(0f, sh.press.x));      // 和引擎一样不夹上限：按下过冲时一起过冲
            }
            s.setFloatUniform("merge", Math.max(0.5f, merge.x));
            s.setFloatUniform("refractionHeight", Ui.dpf(GlassBlobMath.LENS_HEIGHT_DP));
            s.setFloatUniform("refractionAmount", -Ui.dpf(GlassBlobMath.LENS_AMOUNT_DP));
            s.setFloatUniform("rimWidth", GlassBlobMath.rimWidth(Ui.dpf(GlassBlobMath.RIM_WIDTH_DP)));
            s.setFloatUniform("rimSoft", GlassBlobMath.blurSigma(Ui.dpf(GlassBlobMath.RIM_BLUR_DP)));
            s.setFloatUniform("rimAlpha", GlassBlobMath.RIM_ALPHA);
            s.setFloatUniform("rimFalloff", GlassBlobMath.RIM_FALLOFF);
            final double a = Math.toRadians(GlassBlobMath.RIM_ANGLE_DEG);
            s.setFloatUniform("lightDir", (float) Math.cos(a), (float) Math.sin(a));
            final float shadowR = Ui.dpf(GlassBlobMath.SHADOW_DP);
            s.setFloatUniform("shadowShift", 0f, Ui.dpf(GlassBlobMath.SHADOW_DY_DP), GlassBlobMath.shadowSpread(shadowR), GlassBlobMath.SHADOW_ALPHA);
            pushTouch(s, lean ? MAX : n);            // 省着用时看得见的块都在这支里：手指那团光不按序号挡
            return true;
        } catch (Throwable t) {
            // 可能正在引擎建效果的半路上（这个回调就是它叫的）：这里只记下来，玻璃在下一次 onDraw 里再放掉（八块那支：换回四块那支）
            if (n > GlassBlobMath.MAX4) {
                fail8(t);
                postInvalidateOnAnimation();
                return false;
            }
            fail(t);
            postInvalidateOnAnimation();
            return false;
        }
    }

    /** 手指那团光（GlassTouch.Highlight.paint 的着色器那一笔：白 15% × 进度，半径 = 短边 × 1.5，位置夹在这块的范围里）。 */
    private void pushTouch(RuntimeShader s, int n) {
        // 和第四步一样取“正按着的那块，没有就上次按的那块”；只有这支着色器装得下它（序号 < n）才画那团光
        final int at = active >= 0 ? active : touched;
        GlassBlobMath.Shape sh = at >= 0 && at < count && at < n ? shapes[at] : null;
        if (sh == null || !sh.visible() || !(sh.press.x > 0f)) {
            s.setFloatUniform("touchPoint", 0f, 0f, 0f, 1f);
            return;
        }
        float px, py;
        if (sh.drags()) {
            // 拖着走的：光停在手指按住这块的那个落点上（手指和形状一起走）
            px = sh.cx + GlassControlMath.clamp(grabX, -sh.hw, sh.hw);
            py = sh.cy + GlassControlMath.clamp(grabY, -sh.hh, sh.hh);
        } else {
            // 按钮式：光斑 = 按下点 + 跟手位移（GlassTouch.Highlight 的 x() / y()），夹在这块的范围里
            px = GlassControlMath.clamp(sh.startX + sh.offX.x, sh.cx - sh.hw, sh.cx + sh.hw);
            py = GlassControlMath.clamp(sh.startY + sh.offY.x, sh.cy - sh.hh, sh.cy + sh.hh);
        }
        float alpha = GlassBlobMath.GLOW_SPOT * sh.press.x;       // 同 GlassTouch.Highlight.paint：不夹上限
        float radius = Math.max(1f, 2f * Math.min(sh.hw, sh.hh) * GlassBlobMath.GLOW_RADIUS_TIMES);
        s.setFloatUniform("touchPoint", px, py, alpha, radius);
    }

    private int touched = -1;

    /** 着色器真的在用（编过了、没出过错）。 */
    boolean shaderOk() {
        return shader != null && !broken;
    }

    // ================================================================= 对外

    int add(float cx, float cy, float w, float h, float radius) {
        if (count >= MAX) throw new IllegalStateException("GlassBlob holds at most " + MAX + " shapes");
        shapes[count] = new GlassBlobMath.Shape(cx, cy, w, h, radius);
        fillAlpha[count] = 1f;
        edgeFade[count] = 1f;
        count++;
        links.forget();
        if (count > GlassBlobMath.MAX4) upgrade();
        changed();
        return count - 1;
    }

    int count() {
        return count;
    }

    GlassBlob draggable(int i, boolean yes) {
        shapes[i].draggable = yes;
        return this;
    }

    /**
     * 这一块不 duang：不鼓、不跟手、不被拖（draggable 也拖不动）、不朝拖的方向拉长，融上 / 断开时也不晃，但照样在平滑并集里参加融合
     * （输入框用——作者 2026-12-04：“输入框不可以 duang duang 的”）。手指按在它上面：这次触摸不归 GlassBlob，漏给下面的视图
     * （比如输入框的 EditText），也不叫 onMiss。press / drag 对它不起作用。设成 true 时它正在动的手感当场归零。
     */
    GlassBlob rigid(int i, boolean yes) {
        shapes[i].rigid(yes);
        if (yes && active == i) cancelTouch();
        return changed();
    }

    boolean rigid(int i) {
        return shapes[i].rigid;
    }

    /** 整个 GlassBlob 的模糊半径（dp），默认 2dp（GlassBlobMath.BLUR_DP，按钮配方）。默认时和第四步逐像素一样。 */
    GlassBlob blur(float dp) {
        blurDp = Math.max(0f, dp);
        glass.blur(Ui.dpf(blurDp));
        invalidate();
        return this;
    }

    float blur() {
        return blurDp;
    }

    /**
     * 每出一帧、形状算完之后叫一次（不画东西；面板里的字跟着动用）。所有弹簧停了就不再叫；拆下窗口时各块归位后也叫一次。null = 不要。
     * 回调里可以调 place / snap / fill 这些：不会当场多挂帧；place 同一个值（弹簧不动）不会让它停不下来，真的挪了才接着出帧。
     */
    GlassBlob onFrame(Runnable r) {
        frame = r;
        return this;
    }

    GlassBlob fill(int i, int argb, float alpha) {
        fillArgb[i] = argb;
        fillAlpha[i] = alpha;
        changed();
        return this;
    }

    /** 这一块加不加 SHEEN（GlassSheen 的档；null = 不加）。底色按这块的铺色算（透明款铺色为 0 时眩光按白色相加的“玻璃”档最合适）。 */
    GlassBlob sheen(int i, GlassSheenMath.Preset p) {
        sheens[i] = p;
        if (p != null) GlassSheen.warm();
        invalidate();
        return this;
    }

    /**
     * 浅色主题、纯色底上显形用的细边（第三步裁决 7）：每块贴着内沿描 1dp，颜色传 GlassKit.lightRing()（深色主题是 0 = 不描）。
     * 和 SHEEN 一样每块各描一笔，融着的那几帧淡掉（不然老轮廓的线会露在合起来的玻璃里面）。默认 0。
     */
    GlassBlob outline(int argb) {
        if (outline == argb) return this;
        outline = argb;
        invalidate();
        return this;
    }

    // ---- 外面自己管手势（GlassKit.KeyGroup：整组的触摸由它判，这里只出手感）----

    /** 按下第 i 块（视图坐标）：鼓起、手指那团光，和自己管手势时一样。 */
    GlassBlob press(int i, float x, float y) {
        touched = i;
        shapes[i].pressAt(x, y);
        return changed();
    }

    /** 手指挪到 (x, y)：按钮式的跟手形变。 */
    GlassBlob drag(int i, float x, float y) {
        GlassBlobMath.Shape s = shapes[i];
        s.moveTo(x, y, s.x.target, s.y.target);
        return changed();
    }

    /** 松手：回弹。 */
    GlassBlob unpress(int i) {
        shapes[i].release();
        return changed();
    }

    /** 给第 i 块一下鼓起的冲量（和融上 / 断开时给的是同一种：正的先鼓再弹回；rigid 的不理）。 */
    GlassBlob kick(int i, float dv) {
        if (!shapes[i].rigid) shapes[i].bulge.kick(dv);
        return changed();
    }

    GlassBlob onTap(int i, Runnable r) {
        taps[i] = r;
        return this;
    }

    GlassBlob onMiss(Runnable r) {
        miss = r;
        return this;
    }

    GlassBlob onContent(Painter p) {
        content = p;
        invalidate();
        return this;
    }

    GlassBlob onLayout(Layout l) {
        layout = l;
        if (l != null && getWidth() > 0 && getHeight() > 0) l.layout(this, getWidth(), getHeight());
        return this;
    }

    GlassBlob place(int i, float cx, float cy, float w, float h, float radius) {
        shapes[i].place(cx, cy, w, h, radius);
        return changed();
    }

    /** 同 place，位置、宽高、圆角都用给的弹簧 (刚度, 阻尼比)。 */
    GlassBlob place(int i, float cx, float cy, float w, float h, float radius, float stiffness, float ratio) {
        shapes[i].place(cx, cy, w, h, radius, stiffness, ratio);
        return changed();
    }

    /** 所有块整体平移（承载的视图自己长了一截、原点挪了时用）：弹簧的进度不动。 */
    GlassBlob shift(float dx, float dy) {
        for (int i = 0; i < count; i++) shapes[i].shift(dx, dy);
        return changed();
    }

    GlassBlob snap(int i, float cx, float cy, float w, float h, float radius) {
        GlassBlobMath.Shape s = shapes[i];
        s.snap(cx, cy, w, h, radius);
        s.present = true;
        s.parked = false;
        if (active == i) cancelTouch();
        links.forget();
        return changed();
    }

    GlassBlob hide(int i, float toX, float toY) {
        shapes[i].hideInto(toX, toY);
        return changed();
    }

    GlassBlob show(int i, float fromX, float fromY) {
        shapes[i].showFrom(fromX, fromY);
        return changed();
    }

    boolean shown(int i) {
        return shapes[i].present;
    }

    /** 这一对照样融，只是连上 / 断开时不 duang。 */
    GlassBlob quiet(int a, int b) {
        links.quiet(a, b, true);
        return this;
    }

    /** 融合的软硬 k（像素）。挂在弹簧上（300 / 1），不硬切。 */
    GlassBlob merge(float k) {
        merge.to(k);
        return changed();
    }

    GlassBlob snapMerge(float k) {
        merge.snap(k);
        return changed();
    }

    // ---- 这一帧的样子（onContent 里用；视图坐标、像素）----

    float x(int i) {
        return shapes[i].cx;
    }

    float y(int i) {
        return shapes[i].cy;
    }

    float halfWidth(int i) {
        return shapes[i].hw;
    }

    float halfHeight(int i) {
        return shapes[i].hh;
    }

    float radius(int i) {
        return shapes[i].radius;
    }

    /** 没有按下、鼓起、拉伸时的宽高（弹簧现在的值），算“长到几成了”用。 */
    float baseWidth(int i) {
        return shapes[i].w.x;
    }

    float baseHeight(int i) {
        return shapes[i].h.x;
    }

    boolean visible(int i) {
        return shapes[i].visible();
    }

    /**
     * 这一帧的中心相对“摆的位置”（最近一次 place / snap 给的）挪了多少像素：鼓起时的粘着挪、弹过去的半路、拖着走的滞后、
     * 收起时退向收起点都算在里面。
     */
    float shiftX(int i) {
        return shapes[i].shiftX();
    }

    float shiftY(int i) {
        return shapes[i].shiftY();
    }

    /**
     * 这一帧的宽相对“摆的大小”的倍数（按下鼓起、朝拖的方向拉长、拖着走的拉伸都算在里面；收起时从 1 一路缩到 0；摆的宽是 0 时返回 0）。
     * 拖着走的拉伸取形变矩阵的对角，斜着拖时是近似。
     * 注意缩放是围着这一帧的中心 (x(i), y(i)) 的，不是围着子视图自己的中心：面板里一个子视图中心离摆的中心 (dx, dy) 时，
     * translationX = shiftX + dx·(scaleX − 1)，setScaleX(scaleX)，pivot 放在子视图中心（Y 同理）。直接用 mapX / mapY 更省事。
     */
    float scaleX(int i) {
        return shapes[i].scaleX();
    }

    float scaleY(int i) {
        return shapes[i].scaleY();
    }

    /** 摆的坐标里的一点 px（比如面板里一个键的中心 x）这一帧该在哪个像素：x(i) + (px − 摆的中心x) × scaleX(i)。 */
    float mapX(int i, float px) {
        return shapes[i].mapX(px);
    }

    float mapY(int i, float py) {
        return shapes[i].mapY(py);
    }

    boolean linked(int a, int b) {
        return links.linked(a, b);
    }

    // ================================================================= 帧

    private GlassBlob changed() {
        for (int i = 0; i < count; i++) shapes[i].look(Ui.dpf(GlassBlobMath.GROW_DP));
        schedule();
        refresh();
        return this;
    }

    private void schedule() {
        if (!isAttachedToWindow() || !gate.ask()) return;
        last = 0L;
        Choreographer.getInstance().postFrameCallback(this);
    }

    private void refresh() {
        if (shaderOk() && !pick()) glass.tailChanged();
        invalidate();
    }

    @Override
    public void doFrame(long nanos) {
        gate.begin();
        if (!isAttachedToWindow()) {
            gate.drop();
            return;
        }
        final float dt = GlassBlobMath.frameDt(last, nanos);
        last = nanos;
        boolean busy = merge.step(dt);
        final float grow = Ui.dpf(GlassBlobMath.GROW_DP);
        for (int i = 0; i < count; i++) {
            if (shapes[i].step(dt)) busy = true;
            shapes[i].look(grow);
        }
        if (links.update(shapes, count, merge.x, Ui.dpf(GlassBlobMath.LINK_HYSTERESIS_DP)) > 0) busy = true;
        if (stepEdges(dt)) busy = true;
        refresh();
        boolean again;
        try {
            if (frame != null) frame.run();     // 回调里走 changed() 的只在 gate 里记一笔，不当场挂帧
        } finally {
            again = gate.end(busy, pending());
        }
        if (again) {
            Choreographer.getInstance().postFrameCallback(this);
        } else if (!gate.posted()) {
            last = 0L;
        }
    }

    /** 还有没有东西在动：融合软硬、各块弹簧、要淡进淡出的细边 / SHEEN（onFrame 回调里改了东西之后看）。 */
    private boolean pending() {
        if (merge.moving()) return true;
        for (int i = 0; i < count; i++) if (shapes[i].moving()) return true;
        if (!edgesWanted()) return false;
        final float k = Math.max(0.5f, merge.x);
        for (int i = 0; i < count; i++) if (edgeFade[i] != GlassBlobMath.edgeVisible(shapes, count, i, k)) return true;
        return false;
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        changed();
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        cancelTouch();                    // 先收手势（它会 schedule），再把帧回调摘掉
        Choreographer.getInstance().removeFrameCallback(this);
        gate.drop();
        last = 0L;
        for (int i = 0; i < count; i++) {
            shapes[i].press.snap(0f);
            shapes[i].bulge.snap(0f);
            shapes[i].offX.snap(0f);
            shapes[i].offY.snap(0f);
            shapes[i].still();
            shapes[i].look(Ui.dpf(GlassBlobMath.GROW_DP));
        }
        if (frame != null) {
            frame.run();                  // 外面靠读数挪的字和图标同步回到摆的位置，不停在拆下前最后一帧
            Choreographer.getInstance().removeFrameCallback(this);    // 回调里要是又排了帧（这时还算挂着窗口），摘掉
            gate.drop();
        }
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldW, int oldH) {
        super.onSizeChanged(w, h, oldW, oldH);
        glass.bounds(0f, 0f, w, h);
        if (layout != null && w > 0 && h > 0) layout.layout(this, w, h);
        changed();
    }

    /** 每块各画的 SHEEN / 细边往这一帧的目标走一步；返回还没走到的（要再来一帧）。没挂 SHEEN 也没细边就不算。 */
    private boolean stepEdges(float dt) {
        if (!edgesWanted()) return false;
        boolean busy = false;
        final float k = Math.max(0.5f, merge.x);
        for (int i = 0; i < count; i++) {
            final float target = GlassBlobMath.edgeVisible(shapes, count, i, k);
            edgeFade[i] = GlassBlobMath.edgeFadeStep(edgeFade[i], target, dt);
            if (edgeFade[i] != target) busy = true;
        }
        return busy;
    }

    private boolean edgesWanted() {
        if ((outline >>> 24) != 0) return true;
        for (int i = 0; i < count; i++) if (sheens[i] != null) return true;
        return false;
    }

    // ================================================================= 画

    @Override
    protected void onDraw(Canvas c) {
        if (downgrade) {
            // 八块那支设参数出错了：换回四块那支（前四块照旧是玻璃，后面的画色块）
            downgrade = false;
            if (shader4 != null && !broken) {
                shader = shader4;
                glass.tail(shader4, GlassBlobMath.INPUT, uniforms);
            }
        }
        if (shaderOk()) {
            pick();                       // 开关（GlassFlags.blobLean）当场改了也在这里跟上；没变就什么都不做
            drewFallback = false;
            glass.draw(c);
            // 四块那支装不下的（八块那支编不过时的第 5～8 块）：画半透明圆角色块
            final int n = slots();
            if (count > n && !drewFallback && !lean()) drawBlocks(c, n, count);
        } else {
            if (!released) {
                released = true;
                glass.release();          // 不再取底图、不再听来源
            }
            drawBlocks(c, 0, count);
        }
        drawSheens(c);
        if (content != null) content.paint(c, this);
    }

    /**
     * 每块各画一笔 SHEEN 和细边（这一帧的样子，不看拉伸；拉伸只在拖着走的水珠上有）。乘 edgeFade：这块和别的块融着时淡掉，
     * 免得老轮廓上的那圈光、暗线、细边露在合起来的玻璃里面（GlassBlobMath.edgeVisible）。
     */
    private void drawSheens(Canvas c) {
        final boolean ring = (outline >>> 24) != 0;
        final float line = Math.max(1f, Ui.dpf(1f));
        for (int i = 0; i < count; i++) {
            final GlassSheenMath.Preset p = sheens[i];
            final GlassBlobMath.Shape s = shapes[i];
            if ((p == null && !ring) || !s.visible()) continue;
            final float fade = edgeFade[i];
            if (fade <= 0.004f) continue;
            if (p != null) {
                final int base = (fillArgb[i] >>> 24) != 0 && fillAlpha[i] >= 1f ? fillArgb[i] : 0xFFFFFFFF;
                GlassSheen.draw(c, s.cx - s.hw, s.cy - s.hh, s.cx + s.hw, s.cy + s.hh, s.radius, p, base, fade);
            }
            if (ring && s.hw > line && s.hh > line) {
                RING.setColor(Ui.alpha(outline, fade));
                RING.setStrokeWidth(line);
                final float in = line / 2f, rr = Math.max(0f, s.radius - in);
                c.drawRoundRect(s.cx - s.hw + in, s.cy - s.hh + in, s.cx + s.hw - in, s.cy + s.hh - in, rr, rr, RING);
            }
        }
    }

    /** 退路：第 from..to-1 块各一个半透明圆角色块（引擎的退路色：表面色提到 86%，这里用 Ui.surface），再铺这块自己的颜色。不画拉伸。 */
    private void drawBlocks(Canvas c, int from, int to) {
        final int base = (Ui.surface & 0x00FFFFFF) | 0xDB000000;
        for (int i = from; i < to; i++) {
            GlassBlobMath.Shape s = shapes[i];
            if (!s.visible()) continue;
            BLOCK.setColor(base);
            c.drawRoundRect(s.cx - s.hw, s.cy - s.hh, s.cx + s.hw, s.cy + s.hh, s.radius, s.radius, BLOCK);
            if ((fillArgb[i] >>> 24) != 0 && fillAlpha[i] > 0f) {
                BLOCK.setColor(Ui.alpha(fillArgb[i], fillAlpha[i]));
                c.drawRoundRect(s.cx - s.hw, s.cy - s.hh, s.cx + s.hw, s.cy + s.hh, s.radius, s.radius, BLOCK);
            }
        }
    }

    // ================================================================= 触摸

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: {
                if (!isEnabled()) return false;
                final float x = e.getX(), y = e.getY();
                final int i = GlassBlobMath.hit(shapes, count, x, y, minTouch, Math.max(0.5f, merge.x));
                if (i < 0) {
                    if (miss != null) post(miss);
                    return false;                       // 哪一块都不是：事件漏给下面
                }
                if (shapes[i].rigid) return false;      // 按在不 duang 的那块（输入框）上：漏给下面的视图，不算 miss
                ViewParent p = getParent();
                if (p != null) p.requestDisallowInterceptTouchEvent(true);     // 落在形状上，这次触摸归它
                active = touched = i;
                pointer = e.getPointerId(0);
                downX = x;
                downY = y;
                GlassBlobMath.Shape s = shapes[i];
                grabX = x - s.x.x;
                grabY = y - s.y.x;
                tapAlive = true;
                s.pressAt(x, y);
                changed();
                return true;
            }
            case MotionEvent.ACTION_MOVE: {
                if (active < 0) return false;
                final int at = e.findPointerIndex(pointer);
                if (at < 0) return true;
                final float x = e.getX(at), y = e.getY(at);
                GlassBlobMath.Shape s = shapes[active];
                if (tapAlive) {
                    if (s.drags()) {
                        if (Math.hypot(x - downX, y - downY) > slop) tapAlive = false;
                    } else {
                        // GlassButton 的规矩：手指挪出“这块的范围 + 补到 48dp 的那一圈”，这次就不算点击了
                        float w = s.w.target, h = s.h.target;
                        if (GlassControlMath.outOfBounds(x - (s.x.target - w / 2f), y - (s.y.target - h / 2f), w, h, minTouch)) tapAlive = false;
                    }
                }
                float tx = x - grabX, ty = y - grabY;
                if (s.drags()) {
                    // 拖着走的不出视图（连阴影在内要留的边由页面自己定，这里只保证整块看得见）
                    tx = GlassControlMath.clamp(tx, s.w.x / 2f, Math.max(s.w.x / 2f, getWidth() - s.w.x / 2f));
                    ty = GlassControlMath.clamp(ty, s.h.x / 2f, Math.max(s.h.x / 2f, getHeight() - s.h.x / 2f));
                }
                s.moveTo(x, y, tx, ty);
                changed();
                return true;
            }
            case MotionEvent.ACTION_POINTER_UP: {
                if (active < 0) return false;
                final int up = e.getActionIndex();
                if (e.getPointerId(up) == pointer) {
                    // 正在跟的那根抬起了，还有别的手指按着：改跟那一根（从它现在的位置接着算，不跳），这次不再算点击
                    final int other = up == 0 ? 1 : 0;
                    pointer = e.getPointerId(other);
                    GlassBlobMath.Shape s = shapes[active];
                    final float ox = e.getX(other), oy = e.getY(other);
                    grabX = ox - s.x.target;
                    grabY = oy - s.y.target;
                    s.startX = ox - s.offX.x;      // 按钮式：跟手位移、光斑接着现在的值
                    s.startY = oy - s.offY.x;
                    tapAlive = false;
                }
                return true;
            }
            case MotionEvent.ACTION_UP: {
                if (active < 0) return false;
                final int i = active;
                final boolean tap = tapAlive;
                active = -1;
                pointer = -1;
                tapAlive = false;
                shapes[i].release();
                changed();
                if (tap && taps[i] != null) post(taps[i]);
                return true;
            }
            case MotionEvent.ACTION_CANCEL: {
                cancelTouch();
                return true;
            }
            default:
                return active >= 0;
        }
    }

    // 视图自己的位移、缩放变了（键盘每帧改 translationY）：底图要留在原地，告诉引擎接下来几帧核对位置（同 GlassView）。
    // 用 View.animate() 的话这几个方法不会被调到，动之前先调一次 GlassKit.motion(view)。

    @Override
    public void setTranslationX(float v) {
        super.setTranslationX(v);
        if (glass != null) glass.hostMoved();
    }

    @Override
    public void setTranslationY(float v) {
        super.setTranslationY(v);
        if (glass != null) glass.hostMoved();
    }

    @Override
    public void setScaleX(float v) {
        super.setScaleX(v);
        if (glass != null) glass.hostMoved();
    }

    @Override
    public void setScaleY(float v) {
        super.setScaleY(v);
        if (glass != null) glass.hostMoved();
    }

    private void cancelTouch() {
        if (active < 0) return;
        shapes[active].release();
        active = -1;
        pointer = -1;
        tapAlive = false;
        changed();
    }
}
