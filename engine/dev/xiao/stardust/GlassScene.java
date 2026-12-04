package dev.xiao.stardust;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RecordingCanvas;
import android.graphics.RenderEffect;
import android.graphics.RenderNode;
import android.util.Log;
import android.view.View;
import android.view.ViewParent;
import android.widget.FrameLayout;

/**
 * 底板容器：把“会被玻璃看到的内容”放进它里面，玻璃放在它**外面**（兄弟，或兄弟的后代），它就是那些玻璃的来源。
 *
 * ── 第一条规矩：底板只该装背景 ──
 *   底板里放的是“玻璃背后的那一层”：壁纸、底色、会滚的正文。**玻璃自己、别的控件、一直在动的东西都放在底板外面**，当它的兄弟。
 *   原版就是这样摆的：只有壁纸那张图挂着 layerBackdrop，页面内容和玻璃都是它的兄弟（BackdropDemoScaffold.kt:66-95）。
 *   为什么：每块玻璃都把整块底板再引用一遍。底板里任何一个节点这一帧动了，系统沿玻璃那条路第二次走到它时不再算精确的损伤，
 *   直接按“它父节点的整块”算（frameworks/base libs/hwui/RenderNode.cpp:227-233）——碰得到这一块的每块玻璃，底图层整层重渲、
 *   效果链整条重算；同步阶段还要把整块底板的子树按“玻璃块数 + 1”遍走。底板里东西越少、越不动，玻璃越便宜。
 *   三种摆法：
 *     1. 常规：背景一层进底板，玻璃全部在外面当兄弟。现成的台子：
 *            GlassScene.Stage stage = new GlassScene.Stage(context);
 *            stage.scene.setBaseColor(Ui.bg);
 *            stage.background(壁纸或自己画的彩色底);            // 只有它进底板
 *            stage.addView(new GlassButton(context, stage.scene), …);   // 玻璃、文字、别的控件都直接加在台子上
 *     2. 玻璃叠玻璃（上面那块要透出下面那块）：上面那块的来源用 GlassSource.stack(底板, 下面那块.exported())，或者下面那块自己录的一小层
 *        （GlassSource.Layer）——不要为了这个把下面那块玻璃放进底板。
 *     3. 底板里非放不可的会变的东西（正在出字的那一行、跳的数字）：外面包一个和它一样大的容器并让容器裁孩子——损伤放大到的是
 *        父节点的边界，父节点小，离得远的玻璃就碰不到。
 *   玻璃的容器别 setClipChildren(false)（控件自带透明留边就是为了不用它）：不裁孩子的节点一重录，损伤就是整扇窗。
 *   检测：一块正在给玻璃当来源的底板里面又坐着玻璃的宿主时，留一行日志（只提醒，不拦——“大底板包着整页、给对话框取景”是有意的摆法，
 *   但那一页的玻璃一动，对话框的底图就要整层重算，心里要有数）。
 * 对应 Kyant0/AndroidLiquidGlass（Apache-2.0，提交 e09a0cb）的 LayerBackdrop + Modifier.layerBackdrop
 * （backdrops/LayerBackdrop.kt、LayerBackdropModifier.kt）；“独立节点录视图、孩子按引用”的取景主意来自
 * QmDeve/AndroidLiquidGlassView（MIT）。结构和一帧里的流程见 开工卡/液态玻璃/02 第 5.2、5.3 节，规矩见 04 第 5.2 节。
 *
 * 用法：
 *   GlassScene scene = new GlassScene(context);
 *   scene.setBaseColor(Ui.bg);                    // 不透明的底色也要录进去，玻璃才不会看到“空”。别用 setBackground：那个玻璃看不到
 *   scene.addView(会滚的列表 / 壁纸 / 任何内容);   // 底板自己不要滚动，会滚的 ScrollView 放它里面
 *   root.addView(scene);
 *   root.addView(new GlassView(context, scene));  // 玻璃是它的兄弟，盖在上面
 *   scene.setVeil(0x3B29293A);                    // 可选：盖在全部内容上面的一层颜色（对话框背后的压暗）。它在被录的那一层里，
 *                                                 // 所以屏幕上看得到、玻璃折射到的也是压暗之后的画面（原版 DialogContent.kt:49-53）
 *   scene.setContentEffect(RenderEffect…);        // 可选：整块内容再套一个效果（控制中心背后整体微糊，ControlCenterContent.kt:194-201）。
 *                                                 // 有没有玻璃登记着都管用；只有软件画布上不管用（原工程 没有软件画布的路）
 *   scene.setContentEffect(模糊效果, true);        // 同上，并且明说“这个效果是模糊这一类、结果会铺到边界外面的”：这时模糊好的整块内容留一张图
 *                                                 // （GlassFlags.sceneCache），上屏和每块玻璃取景都贴它，不再各自重糊一遍
 *
 * 怎么省的：
 *   - 内容只录一次（录的是“我画孩子的那一遍”，孩子们各自的显示列表是按引用挂进来的），屏幕上画的和玻璃看到的是同一个节点；
 *     里面的东西怎么变（滚动、文字更新）都不用重录，画面自己跟着变。
 *   - 没有玻璃登记着、也没套效果的时候照常画，一条多余的指令都没有。
 *   - 不每帧去量玻璃的位置：整块底板在窗口上只听“有视图滚动了”“重新排版了”，有动静才核对（由 GlassSource.Clients 管）。
 *   - 整块套了模糊时（setContentEffect(效果, true)）：模糊好的结果留在一张不带效果的离屏层里。这台手机上系统不替带效果的节点留结果
 *     （开工卡/液态玻璃/性能/00 结论 1），不留的话屏幕每重画一次、每块玻璃每重算一次，都要把整块底板重新糊一遍。
 *     底板里面有东西在动的那几帧这一层只是原样把内容画出去（每帧都要重渲的层只是多一趟离屏），停下来 160 毫秒后再留。
 *
 * 规矩（违反了不会崩，那块玻璃退回兜底色块并留一行日志）：
 *   - 玻璃的宿主视图不能在这块底板里面（会把玻璃自己录进去成环）。
 *   - 玻璃和底板要在同一扇窗里。
 *   - 一直在动的东西（转圈、吉祥物）尽量别放进底板：底板里任何地方动一下，取这块底板的所有玻璃这一帧都要重算。
 *   - 底板可以套底板（小底板放在大底板里面，或者放在大底板外面那一层里都行），没有环。
 *     只有一种摆法会成环、而且引擎查不出来：甲底板里面有一块玻璃取的是乙底板，乙底板里面又有一块玻璃取的是甲底板。别这样摆。
 *   - 玻璃导出的画面（glass.exported()）里带着那块玻璃的底图，所以“坐在某块底板里面的玻璃”也不能用“取这块底板的玻璃”导出的画面；
 *     这一种引擎查得到（GlassSurface 里 Export.accepts 会顺着问到底板这里来）。
 *
 * 对外的方法：setBaseColor(argb)、setVeil(argb)、setContentEffect(效果或 null)；其余是给 GlassSurface 用的 GlassSource 接口。
 *
 * 设置面板拉起 / 收回（GlassFlags.sheetStill，性能/06 第八节第 1 条）：
 *   scene.pose(孩子, 缩放, 往下挪, 圆角, 模糊半径)   把直接孩子（主界面）录成一张图，之后只改这张图的属性；模糊好的结果再留一张（四周多 1 像素），
 *                                                 停稳后屏幕和取这块底板的玻璃都只贴图。返回 false = 没留（开关关着等），自己照原来的办法设在孩子身上。
 *                                                 孩子里面有东西重画：动画中攒着，停稳 120 毫秒后重录。和直接在孩子上设这些属性比，停稳时只差 1 级（样板页实测）
 *   scene.releaseStill(孩子)                     不留了（面板收好）：图扔掉，孩子自己重录一次。离开窗口时自动做
 *
 * RERECORD：总开关，默认关。真机上万一发现“后面的内容变了、玻璃里的画面没跟着变”（02 第 6 节第 2 项），把它打开：
 *   之后每一帧开画之前把每块玻璃那两三条指令重录一遍（主线程上几乎不花时间，显卡那边每帧都要重算）。
 */
final class GlassScene extends FrameLayout implements GlassSource {
    static boolean RERECORD;
    /**
     * 一块底板上带底图的玻璃先按最多这么多块设计（开工卡“主控的裁决”第 9 条）；超了只是留一行日志，不拦。
     * 这是给“同时在屏幕上”的玻璃定的预算：滚到窗口外面老远的那些引擎不挂它们的效果节点，不花钱（GlassSurface 的“怎么省的”），
     * 但这里数的是登记着的块数，长页面上会多数。控制中心原版就是十一块，照原版摆，这行日志对它只是提醒。
     */
    static final int LIMIT = 8;

    private final RenderNode content = new RenderNode("stardust-glass-scene");
    private final Clients clients = new Clients(true);
    private final Matrix mine = new Matrix(), rel = new Matrix();
    private final Paint base = new Paint();
    private int baseColor, veil;
    private boolean recorded, warned, crowded, hasEffect, toldInside;
    private int glassInside;

    // GlassFlags.sceneCache：套了模糊的整块内容留一张图
    private static final long CHURN_GAP_MS = 100L, CALM_MS = 160L;
    private RenderNode kept;
    private int keptW = -1, keptH;
    private boolean spreads, loose, keptLayer, busy, calmPosted;
    private int churnRun;
    private long churnAt;
    private final Runnable calm = this::onCalm;

    GlassScene(Context c) {
        super(c);
    }

    /**
     * 现成的摆法（第一条规矩）：台子最底下是一块底板，背景放进底板（background），玻璃和别的内容都直接 addView 到台子上——
     * 它们盖在底板上面、是底板的兄弟。玻璃的来源传 stage.scene。
     */
    static final class Stage extends FrameLayout {
        final GlassScene scene;

        Stage(Context c) {
            super(c);
            scene = new GlassScene(c);
            addView(scene, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        }

        /** 把一层背景放进底板（铺满）。可以放几层，后放的在上面。 */
        Stage background(View v) {
            scene.addView(v, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
            return this;
        }
    }

    /** 一块玻璃的宿主挂上 / 离开窗口时，它头上的每块底板各收到一次（GlassSurface 调）。 */
    void glassInside(int delta) {
        glassInside = Math.max(0, glassInside + delta);
        tellInside();
    }

    private void tellInside() {
        if (toldInside || glassInside <= 0 || clients.isEmpty()) return;
        toldInside = true;
        Log.w("Stardust", "glass: a scene that is being used as a backdrop also contains " + glassInside
                + " glass host(s); a scene should hold only the background - every change inside it re-renders the glass that looks at it");
    }

    void setBaseColor(int argb) {
        if (baseColor == argb) return;
        baseColor = argb;
        invalidate();
    }

    void setVeil(int argb) {
        if (veil == argb) return;
        veil = argb;
        invalidate();
    }

    void setContentEffect(RenderEffect effect) {
        setContentEffect(effect, false);
    }

    /**
     * blurLike = 这个效果是模糊这一类：结果会铺到底板边界外面（一圈调色那种止于边界的不算）。只有这一类才留图——
     * 贴留着的图和直接画带效果的节点要逐像素一样，靠的是“边界外那一行也有结果”，见 GlassSurface.cacheModes 上的说明。
     */
    void setContentEffect(RenderEffect effect, boolean blurLike) {
        if (effect == null && !hasEffect) return;
        hasEffect = effect != null;
        spreads = hasEffect && blurLike;
        content.setRenderEffect(effect);
        noteChurn();
        invalidate();          // 没有玻璃登记着的时候，要从“照常画”换成“录进节点再画”，效果才有地方套
    }

    // ---- GlassFlags.sheetStill：设置面板拉起 / 收回时，背后的主界面留成一张图（性能/06 第八节）----
    /** 孩子这么久没换姿势（pose）算停稳了：停稳后里面有东西变，当场重录那张图；动画中的变化攒到停稳再录。 */
    private static final long STILL_SETTLE_MS = 120L;
    private View stillChild;
    private RenderNode stillOuter, stillBlur, stillKept;
    private final android.graphics.Outline stillLine = new android.graphics.Outline();
    private float stillScale = Float.NaN, stillTy, stillRadius = -1f, stillBlurPx = -1f;
    private int stillW = -1, stillH = -1;
    private boolean stillEmpty, stillStale, stillPosted;
    private long stillAt;
    private final Runnable stillCheck = this::onStillCheck;

    /**
     * 设置面板用（SettingsSheet.applyPosition）：直接孩子 child 的“缩小、往上挪、切圆角、变糊”交给底板来画——
     * 第一次调时把 child 录成一张图（一张硬件层，里面的孩子按引用挂着），之后只改这张图的属性：缩放 scale（支点在正中）、
     * 往下挪 ty、轮廓圆角 radius（按 child 的边界切）、模糊半径 blur（像素，小于 0.5 不糊）。模糊好的结果再留一张图
     * （四周各多 1 像素，和 sceneCache 同一个办法），所以停稳以后屏幕和取这块底板的玻璃都只贴图，不再每次合成都重糊整屏。
     * 留着的这段时间 child 自己的视图属性不该再动（调用的人把它的缩放、模糊放回原样）；child 里面有东西重画时：
     * 动画中先不录（只动这张图），停稳后（STILL_SETTLE_MS 没再调 pose）当场重录——画面和直接画 child 一样跟着变。
     * 返回 false = 这一次没留（开关关着、不是直接孩子、没挂窗口、软件画布），调用的人照原来的办法把这些属性设在 child 上。
     * 用完（面板收好）调 releaseStill(child)：图扔掉，child 自己重录一次。
     */
    boolean pose(View child, float scale, float ty, float radius, float blur) {
        if (!GlassFlags.sheetStill || child == null || child.getParent() != this || !isAttachedToWindow() || !isHardwareAccelerated()
                || child.getWidth() <= 0 || child.getHeight() <= 0) {
            releaseStill(stillChild);
            return false;
        }
        if (stillChild != child) {
            releaseStill(stillChild);
            if (stillOuter == null) {
                stillOuter = new RenderNode("stardust-still");
                stillBlur = new RenderNode("stardust-still-blur");
                stillKept = new RenderNode("stardust-still-kept");
            }
            stillOuter.setClipToBounds(true);       // 底板裁孩子：child 自己的节点原来就按边界裁
            stillOuter.setClipToOutline(true);
            stillBlur.setUseCompositingLayer(true, null);   // child 的画面一张层：图上的属性怎么变都不重渲它
            stillBlur.setClipToBounds(false);       // 模糊的结果要铺到边界外那一圈，留着的图里才有（同 sceneCache）
            stillKept.setUseCompositingLayer(true, null);   // 模糊好的那张
            stillKept.setClipToBounds(true);
            stillChild = child;
            stillEmpty = true;
            stillStale = false;
            stillW = stillH = -1;
            stillScale = Float.NaN;
            stillRadius = stillBlurPx = -1f;
        }
        stillAt = android.os.SystemClock.uptimeMillis();
        boolean moved = false;
        if (scale != stillScale) {
            stillScale = scale;
            stillOuter.setScaleX(scale);
            stillOuter.setScaleY(scale);
            moved = true;
        }
        if (ty != stillTy) {
            stillTy = ty;
            stillOuter.setTranslationY(ty);
            moved = true;
        }
        if (radius != stillRadius) {
            stillRadius = radius;
            if (stillW > 0) stillLine(stillW, stillH);
            moved = true;
        }
        if (blur != stillBlurPx) {
            final boolean was = stillBlurPx >= 0.5f, now = blur >= 0.5f;
            stillBlurPx = blur;
            if (now || was) stillBlur.setRenderEffect(now ? RenderEffect.createBlurEffect(blur, blur, android.graphics.Shader.TileMode.CLAMP) : null);
            moved = true;
        }
        if (moved || stillEmpty) invalidate();      // 节点属性要等下一帧才交出去：让这块底板出一帧（只重录几条指令）
        return true;
    }

    /** 不再留 child 那张图（面板收好了、开关关了）：图扔掉，child 自己整层重录一次（留着时它的“已画”标记是录那张图时清的）。 */
    void releaseStill(View child) {
        if (stillChild == null || (child != null && child != stillChild)) return;
        final View was = stillChild;
        stillChild = null;
        removeCallbacks(stillCheck);
        stillPosted = false;
        stillOuter.discardDisplayList();
        stillKept.discardDisplayList();
        stillBlur.discardDisplayList();
        stillBlur.setRenderEffect(null);
        stillW = stillH = -1;
        was.invalidate();
        invalidate();
    }

    /** 现在是不是正把 child 留成图（自测、SettingsSheet 用）。 */
    boolean isStill(View child) {
        return child != null && child == stillChild;
    }

    private void stillLine(int w, int h) {
        stillLine.setRoundRect(0, 0, w, h, Math.max(0f, stillRadius));
        stillOuter.setOutline(stillLine);
    }

    private boolean stillSettled() {
        return android.os.SystemClock.uptimeMillis() - stillAt >= STILL_SETTLE_MS;
    }

    private void onStillCheck() {
        stillPosted = false;
        if (stillChild == null || !stillStale) return;
        final long left = STILL_SETTLE_MS - (android.os.SystemClock.uptimeMillis() - stillAt);
        if (left <= 0) invalidate();
        else {
            stillPosted = true;
            postDelayed(stillCheck, left);
        }
    }

    /** 录 / 重录留着的那张图。child.draw 录的是“它画自己和孩子的那一遍”，孩子们的节点按引用挂进来（和 dispatchDraw 一样）。 */
    private void recordStill(View child) {
        final int w = child.getWidth(), h = child.getHeight();
        stillOuter.setPosition(child.getLeft(), child.getTop(), child.getRight(), child.getBottom());
        stillBlur.setPosition(0, 0, w, h);
        RecordingCanvas rc = stillBlur.beginRecording(w, h);
        try {
            final int sx = child.getScrollX(), sy = child.getScrollY();
            if (sx != 0 || sy != 0) rc.translate(-sx, -sy);
            child.draw(rc);
        } finally {
            stillBlur.endRecording();
        }
        if (w != stillW || h != stillH || !stillKept.hasDisplayList() || !stillOuter.hasDisplayList()) {
            stillW = w;
            stillH = h;
            stillKept.setPosition(0, 0, w + 2, h + 2);
            RecordingCanvas kc = stillKept.beginRecording(w + 2, h + 2);
            try {
                kc.translate(1f, 1f);                // 整数像素：模糊结果 1:1 拷进来，四周各多 1 像素
                kc.drawRenderNode(stillBlur);
            } finally {
                stillKept.endRecording();
            }
            RecordingCanvas oc = stillOuter.beginRecording(w, h);
            try {
                // 不再补一刀 clipRect：外面这个节点自己按边界裁（setClipToBounds），实测这样和直接画 child 只差 1 级；
                // 补一刀不抗锯齿的 clipRect 时左右两条边在缩放后的小数像素上差到 4 级（性能/06 第八节第 1 条）
                oc.translate(-1f, -1f);
                oc.drawRenderNode(stillKept);
            } finally {
                stillOuter.endRecording();
            }
            stillLine(w, h);
        }
        stillEmpty = false;
        stillStale = false;
    }

    @Override
    protected boolean drawChild(Canvas c, View child, long drawingTime) {
        if (child == stillChild && child.getVisibility() == VISIBLE && c.isHardwareAccelerated()) {
            if (stillEmpty || child.getWidth() != stillW || child.getHeight() != stillH || !stillBlur.hasDisplayList()
                    || (stillStale && stillSettled())) recordStill(child);
            c.drawRenderNode(stillOuter);
            return false;
        }
        return super.drawChild(c, child, drawingTime);
    }

    /** 底板里面有东西要重画（滚动、文字更新、动画）：留着的那张图这一帧要重渲。连着来就先不留。 */
    @Override
    public void onDescendantInvalidated(View child, View target) {
        if (child != null && child == stillChild) {
            // 留成图的那个孩子里面有东西要重画：不往上传（不然整窗跟着重录它那一整棵）。停稳了就重录那张图，动画中攒到停稳
            stillStale = true;
            if (stillSettled()) invalidate();
            else if (!stillPosted) {
                stillPosted = true;
                postDelayed(stillCheck, Math.max(1L, STILL_SETTLE_MS - (android.os.SystemClock.uptimeMillis() - stillAt)));
            }
            return;
        }
        if (kept != null && loose) noteChurn();
        super.onDescendantInvalidated(child, target);
    }

    private void noteChurn() {
        if (kept == null) return;
        final long now = android.os.SystemClock.uptimeMillis();
        if (now - churnAt < 4L) return;                  // 同一帧里的第二个通知不另算
        churnRun = now - churnAt <= CHURN_GAP_MS ? churnRun + 1 : 1;
        churnAt = now;
        if (churnRun >= 2 && !busy) {
            busy = true;
            keptMode();
        }
        if (busy && !calmPosted) {
            calmPosted = true;
            postDelayed(calm, CALM_MS);
        }
    }

    /** 有一阵没动了：重新留图。只改节点属性，不要求出帧。 */
    private void onCalm() {
        calmPosted = false;
        if (!busy) return;
        final long idle = android.os.SystemClock.uptimeMillis() - churnAt;
        if (idle < CALM_MS) {
            calmPosted = true;
            postDelayed(calm, CALM_MS - idle);
            return;
        }
        busy = false;
        churnRun = 0;
        keptMode();
    }

    /** 留着的那一层现在当不当缓存用：不当的时候它只是一段指令，原样把带效果的内容节点画出去（和没有这一层是同一套指令）。 */
    private void keptMode() {
        if (kept == null) return;
        final boolean layer = !busy;
        if (layer == keptLayer) return;
        keptLayer = layer;
        kept.setUseCompositingLayer(layer, null);
        kept.setClipToBounds(layer);         // 当缓存时按边界裁（损伤区只有这一块）；原样画出去时不裁，内容节点那一刀在用它的地方补
    }

    @Override
    protected void dispatchDraw(Canvas c) {
        final int w = getWidth(), h = getHeight(), sx = getScrollX(), sy = getScrollY();
        if ((clients.isEmpty() && !hasEffect) || !c.isHardwareAccelerated() || w <= 0 || h <= 0) {
            // 没有玻璃在看、也没套效果（或者是软件画布）：照常画
            if (recorded) {
                recorded = false;
                content.discardDisplayList();
            }
            if (baseColor != 0) {
                base.setColor(baseColor);
                c.drawRect(sx, sy, sx + w, sy + h, base);
            }
            super.dispatchDraw(c);
            if (veil != 0) {
                base.setColor(veil);
                c.drawRect(sx, sy, sx + w, sy + h, base);
            }
            return;
        }
        content.setPosition(0, 0, w, h);                 // 每次录之前都要设：节点没有大小就是 0×0，而上屏用的正是这个节点
        // GlassFlags.sceneCache：套了模糊、容器又裁孩子时，模糊好的整块内容留一张图（四周各多 1 像素）。这时内容节点不再按自己的边界裁
        // （边界外那一行才进得了那张图），它原来自己裁的那一刀——同一个矩形、同样不抗锯齿——改由每个画它的地方补上：下面上屏的那一句，
        // 和 draw(c, g) 里给玻璃取景的那一句。
        final boolean cache = GlassFlags.sceneCache && spreads && getClipChildren();
        if (cache != loose) {
            loose = cache;
            clients.later();                             // 玻璃录下的“怎么取景”跟着换一种（stamp 里带着 loose，它们下一帧重录）
        }
        if (cache) noteChurn();                          // 底板自己重录了（压暗、底色、孩子增减）：留着的图这一帧要重渲
        content.setClipToBounds(getClipChildren() && !cache);      // 和平常画孩子时一样：容器裁孩子，节点就按自己的边界裁
        RecordingCanvas rc = content.beginRecording(w, h);
        try {
            if (baseColor != 0) rc.drawColor(baseColor);
            if (sx != 0 || sy != 0) rc.translate(-sx, -sy);
            super.dispatchDraw(rc);                      // 孩子们以各自的 RenderNode 被引用进来；高度阴影也在（dispatchDraw 自己开关 Z）
            if (sx != 0 || sy != 0) rc.translate(sx, sy);
            if (veil != 0) rc.drawColor(veil);
        } finally {
            content.endRecording();
        }
        if (cache) {
            if (kept == null) {
                kept = new RenderNode("stardust-glass-scene-kept");
                kept.setClipToBounds(false);
                keptLayer = false;
                keptMode();
            }
            if (keptW != w || keptH != h || !kept.hasDisplayList()) {
                keptW = w;
                keptH = h;
                kept.setPosition(0, 0, w + 2, h + 2);
                RecordingCanvas kc = kept.beginRecording(w + 2, h + 2);
                try {
                    kc.translate(1f, 1f);                // 整数像素：模糊结果 1:1 拷进来
                    kc.drawRenderNode(content);
                } finally {
                    kept.endRecording();
                }
            }
            c.save();
            c.translate(sx - 1, sy - 1);
            c.clipRect(1, 1, w + 1, h + 1);              // 内容节点原来自己裁的那一刀
            c.drawRenderNode(kept);
            c.restore();
        } else if (sx != 0 || sy != 0) {
            c.save();
            c.translate(sx, sy);
            c.drawRenderNode(content);
            c.restore();
        } else {
            c.drawRenderNode(content);
        }
        if (!recorded) {
            recorded = true;
            clients.later();                             // 之前因为没有底图画成色块的玻璃，下一帧换成真的
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        releaseStill(stillChild);
        recorded = false;
        content.discardDisplayList();
        if (kept != null) kept.discardDisplayList();
        removeCallbacks(calm);
        calmPosted = false;
        busy = false;
        churnRun = 0;
        keptMode();
        clients.dirty();
        super.onDetachedFromWindow();
    }

    // ---- GlassSource ----

    /** 底板坐标 → 这块玻璃自己的坐标：两边都取“自己 → 屏幕”的整张矩阵相除，平移、缩放、旋转、父级的变换和滚动一起对上。 */
    private Matrix relation(GlassSurface g) {
        mine.reset();
        transformMatrixToGlobal(mine);
        rel.set(g.screenToGlass());
        rel.preConcat(mine);
        return rel;
    }

    @Override
    public boolean draw(Canvas c, GlassSurface g) {
        if (!recorded) return false;
        if (!content.hasDisplayList()) {
            // 系统把很久没画的节点内容丢了：让自己重录，这一帧玻璃先画色块
            recorded = false;
            postInvalidateOnAnimation();
            return false;
        }
        if (g.host().getRootView() != getRootView()) {
            if (!warned) {
                warned = true;
                Log.w("Stardust", "glass: scene and glass are in different windows, glass falls back to a plain fill");
            }
            return false;
        }
        c.save();
        c.concat(relation(g));
        if (loose && kept != null) {
            // 留着图的时候玻璃取景也贴那一张（它自己是一层不带效果的图，贴一次不用重糊）；裁的那一刀同上
            c.translate(-1f, -1f);
            c.clipRect(1, 1, getWidth() + 1, getHeight() + 1);
            c.drawRenderNode(kept);
        } else {
            c.drawRenderNode(content);
        }
        c.restore();
        return true;
    }

    @Override
    public int stamp(GlassSurface g, float[] out, int at) {
        at = GlassSurface.put(relation(g), out, at);
        if (at < out.length) out[at++] = recorded ? (loose && kept != null ? 2f : 1f) : 0f;
        if (loose && kept != null && at + 2 <= out.length) {
            // 留着图的时候，按底板边界裁的那一刀录在玻璃那边：底板大小变了，那边要跟着重录
            out[at++] = getWidth();
            out[at++] = getHeight();
        }
        return at;
    }

    @Override
    public boolean accepts(GlassSurface g) {
        View host = g.host();
        boolean inside = host == this;
        for (ViewParent p = host.getParent(); !inside && p != null; p = p.getParent()) inside = p == this;
        if (inside) Log.w("Stardust", "glass: the glass view sits inside its own scene (it would record itself), falls back to a plain fill");
        return !inside;
    }

    @Override
    public void attach(GlassSurface g) {
        boolean first = clients.isEmpty();
        clients.add(g);
        if (first) invalidate();          // 从“照常画”换成“录下来再画”
        tellInside();
        if (clients.size() > LIMIT && !crowded) {
            crowded = true;
            Log.w("Stardust", "glass: more than " + LIMIT + " glass surfaces share one scene; every one that is on screen re-blurs whenever anything inside the scene changes");
        }
    }

    @Override
    public void detach(GlassSurface g) {
        clients.remove(g);
        if (clients.isEmpty()) invalidate();
    }

    @Override
    public void nudge() {
        clients.watch();
    }

    /** 视图内容的亮度没法当场读出来；要量用 glass.probeLuminance（另画一张很小的图去读）。 */
    @Override
    public float luminance(GlassSurface g) {
        return Float.NaN;
    }
}
