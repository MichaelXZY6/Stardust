package dev.xiao.stardust;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.RenderNode;
import android.widget.FrameLayout;

/**
 * 一层薄壳：一个 FrameLayout，里面铺一块 GlassSurface，孩子照普通 FrameLayout 排。顶栏、输入条、面板、卡片、对话框用它；
 * 按钮、开关、滑块这些自绘小件直接用 GlassSurface。结构见 开工卡/液态玻璃/02 第 5.2 节。
 *
 * 用法：
 *   GlassView bar = new GlassView(context, scene);        // scene：GlassScene / GlassShot / GlassFill / GlassSource.stack(…) / 别的玻璃的 exported()
 *   bar.glass.radius(Ui.dpf(48)).vibrancy().blur(Ui.dpf(8)).lens(Ui.dpf(24), Ui.dpf(24)).surface(0x66FAFAFA);
 *   bar.addView(标题);                                     // 孩子画在表面色上面、亮边下面，并且被裁进玻璃的形状
 *   root.addView(bar);                                    // 放在底板（GlassScene）**外面**，当它的兄弟
 *
 *   bar.glass            那块玻璃，所有参数都在它身上调（见 GlassSurface 的类头）
 *   bar.setOutset(l, t, r, b) / setOutset(all)
 *                        自带的透明留边（像素）：玻璃的形状比视图小这么一圈，外阴影就画在这一圈里，放进会裁剪孩子的容器也不会被切。
 *                        孩子跟着缩进去（内部就是设了同样大小的内边距）。默认 0：那样外阴影要靠父容器 setClipChildren(false) 才露得出来。
 *                        默认阴影（24dp、往下 4dp）要留 上 / 左 / 右 48dp、下 52dp（GlassMath.shadowReach）；阴影小就少留，不要阴影就不用留。
 *
 * 整块的缩放、位移、透明度直接用视图自己的：setScaleX / setTranslationY / setAlpha / Spring.of(view, …)。
 * 玻璃里的底图会留在原地不跟着缩（这几个设置方法会告诉引擎“我挪了”，它接着几帧按整张矩阵核对位置）。
 * 用 View.animate() 或者挪的是它的祖先容器时，引擎收不到通知：动之前调一次 GlassSurface.motion(view)。
 * 别给它设 elevation（玻璃是透的，系统的高度阴影调不成原版那样），别 setClipToOutline（会把外阴影一起裁掉），别设硬件层。
 * 背景（setBackground）画在玻璃下面，一般不要设。
 *
 * 不取底图（来源是 null）、又有孩子、**放在滚动容器里**的（设置面板的分组卡片）整块画进一张自己的层（GlassFlags.panelLayer，性能/06 修法 1）：
 * 连续曲率的形状裁剪里每个孩子都要渲染线程在处理器上另画一张裁剪蒙版，一滚动位置变了就全部重画重传；裁剪挪进层里以后，
 * 层里的坐标不随滚动变，滚动只是挪这张图。孩子在动时层照常重渲（只重渲变了的那块）。外阴影照旧直接画，亮边（相加混合）
 * 预先裁好放进自己的“相加”层贴在上面——逐像素比过：只有开关边上几十个像素差 1 级（性能/06）。
 * 调用处什么都不用改；来源换成真的底板、有内阴影、亮边层开关（GlassFlags.highlight）开着时自己改回直接画（GlassSurface.cardable）。
 * 范围（审查后收窄）：默认只给滚动容器（ScrollView、列表）里的进层——省的就是滚动时的蒙版；状态条胶囊、输入胶囊、输入条、提问卡
 * 不在滚动容器里，照旧直接画。自己或任何一级祖先正在缩放（scaleX / scaleY 不是 1）时也不进层（层缩放是贴图缩放，字会发虚）。
 * 要改默认：layerCard(true) 指定进层 / layerCard(false) 指定不进。条件全在 GlassMath.cardLayer（电脑上测过）。
 */
class GlassView extends FrameLayout {
    final GlassSurface glass;
    private int outL, outT, outR, outB;
    /** GlassFlags.panelLayer：整块卡片画进的那张层；上一遍画时进没进层。 */
    private RenderNode cardNode;
    private boolean layered;
    /** layerCard 指定的档（GlassMath.LAYER_AUTO / ON / OFF）；挂上窗口时记下有没有滚动容器祖先。 */
    private int layerMode = GlassMath.LAYER_AUTO;
    private boolean inScroller;
    /** 层的长宽上限（像素）：再大的不留（显存、贴图尺寸上限）。整屏 1440×3216 以内都留得下。 */
    private static final int LAYER_MAX = 4096;

    GlassView(Context c, GlassSource source) {
        super(c);
        glass = new GlassSurface(this, source);
    }

    GlassView setOutset(int all) {
        return setOutset(all, all, all, all);
    }

    GlassView setOutset(int left, int top, int right, int bottom) {
        outL = left;
        outT = top;
        outR = right;
        outB = bottom;
        setPadding(left, top, right, bottom);
        place(getWidth(), getHeight());
        return this;
    }

    private void place(int w, int h) {
        glass.bounds(outL, outT, Math.max(0, w - outL - outR), Math.max(0, h - outT - outB));
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldW, int oldH) {
        super.onSizeChanged(w, h, oldW, oldH);
        place(w, h);
    }

    // ---- 不取底图的卡片整块进一张层（GlassFlags.panelLayer）----

    /** 指定这块进不进层（默认跟着规矩：在滚动容器里才进，见类头）。true = 不在滚动容器里也进；false = 不进。 */
    GlassView layerCard(boolean on) {
        layerMode = on ? GlassMath.LAYER_ON : GlassMath.LAYER_OFF;
        invalidate();
        return this;
    }

    /** 这一遍走不走“整块进层”：视图这头的条件（GlassMath.cardLayer）＋玻璃那头也认（GlassSurface.cardable：录制画布、不取底图、没有内阴影……）。 */
    private boolean cardLayer(Canvas c) {
        return wantNow && glass.cardable(c);
    }

    /** 可能走“整块进层”的那种（开关开着、没指定不进、有孩子、不取底图）：只有这种要每帧核对条件变没变。 */
    private boolean eligible() {
        return GlassFlags.panelLayer && layerMode != GlassMath.LAYER_OFF && getChildCount() > 0 && glass.source() == null;
    }

    /** 视图这头现在该不该进层（GlassMath.cardLayer）；在不在窗口附近最贵，放最后、前面不过就不量。 */
    private boolean wantLayer() {
        final int w = getWidth(), h = getHeight();
        return GlassMath.cardLayer(GlassFlags.panelLayer, layerMode, inScroller, scaled(), getChildCount(), glass.source() == null,
                w, h, LAYER_MAX, true) && nearNow();
    }

    /** 自己或哪一级祖先正在缩放。 */
    private boolean scaled() {
        android.view.ViewParent p = this;
        while (p instanceof android.view.View) {
            final android.view.View v = (android.view.View) p;
            if (v.getScaleX() != 1f || v.getScaleY() != 1f) return true;
            p = v.getParent();
        }
        return false;
    }

    private static boolean scrollerAbove(android.view.View v) {
        for (android.view.ViewParent p = v.getParent(); p != null; p = p.getParent()) {
            if (p instanceof android.widget.ScrollView || p instanceof android.widget.HorizontalScrollView || p instanceof android.widget.AbsListView) return true;
        }
        return false;
    }

    /**
     * 在不在窗口附近（上下各多半屏）。离得远的卡片不留层：系统会替树里每一张层都渲染、占着显存，哪怕它在滚动容器外面看不见——
     * 设置面板一拉起，九张卡片的层挤在第一帧里建，那一帧多出一百来毫秒（实测）。所以只给附近的留，滚近了再建、滚远了放掉。
     */
    private boolean nearNow() {
        getLocationInWindow(AT);
        final int wh = getRootView().getHeight();
        final int m = wh / 2;
        return AT[1] + getHeight() > -m && AT[1] < wh + m;
    }

    private static final int[] AT = new int[2];
    /** 上一遍画的时候算的“该进层”；每帧开画前比一次，变了（滚近滚远、祖先开始 / 停止缩放）才让它重录一次（换画法）。 */
    private boolean wantNow;
    private android.view.ViewTreeObserver nearObserver;
    private final android.view.ViewTreeObserver.OnPreDrawListener nearWatch = () -> {
        // 自己或祖先藏着时不比（藏着的不画，wantNow 记不上新值；不挡的话每帧都会叫一次重画、窗口停不下来）
        if ((eligible() || wantNow) && getWidth() > 0 && isShown() && wantLayer() != wantNow) invalidate();
        return true;
    };

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        inScroller = scrollerAbove(this);
        nearObserver = getViewTreeObserver();
        nearObserver.addOnPreDrawListener(nearWatch);
    }

    private void drawCard(Canvas c) {
        if (cardNode == null) {
            cardNode = new RenderNode("stardust-glass-card");
            cardNode.setUseCompositingLayer(true, null);
            cardNode.setClipToBounds(true);
        }
        final Canvas k = glass.openCard(c, cardNode, getWidth(), getHeight());
        try {
            super.dispatchDraw(k);               // 孩子各自的节点照常录、照常各自更新；层里只是“画这几个孩子”
        } finally {
            glass.closeCard(c, cardNode, k);     // 孩子抛异常也要把层收掉，不然下一次 beginRecording 会因为“还在录”抛异常
        }
        layered = true;
    }

    /** 上一遍画的时候孩子是不是进了层（测试、日志用）。 */
    boolean layered() {
        return layered;
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        if (nearObserver != null && nearObserver.isAlive()) nearObserver.removeOnPreDrawListener(nearWatch);
        nearObserver = null;
        if (cardNode != null) cardNode.discardDisplayList();   // 层跟着释放；挂回来重画时再录
        glass.releaseCard();
        layered = false;
    }

    @Override
    protected void dispatchDraw(Canvas c) {
        // 每一条画法都先记下“这一遍在不在附近”：开画前的核对只在它变了时叫重录，不会因为哪条路没记而每帧都叫
        wantNow = eligible() && wantLayer();
        final boolean kids = getChildCount() > 0 || !GlassFlags.childClip;
        if (!GlassFlags.oneClip || glass.width() <= 0f || glass.height() <= 0f) {
            // 改之前的画法：主体、孩子、亮边、内阴影各裁一次
            glass.drawBack(c);                 // 孩子之前：外阴影、底图、表面
            if (kids) {
                int save = glass.beginClip(c); // 孩子也裁进形状（原版玻璃体整体在一个按形状裁剪的层里）
                super.dispatchDraw(c);
                c.restoreToCount(save);
            } else {
                super.dispatchDraw(c);
            }
            glass.drawFront(c);                // 孩子之后：亮边、内阴影
            return;
        }
        if (!kids) {
            // 没有孩子：不为孩子开裁剪，整块交给玻璃自己画（它录进自己的节点，之后只挪位置、只改亮边角度时这个视图不用重录）
            glass.draw(c);
            super.dispatchDraw(c);
            return;
        }
        if (cardLayer(c)) {
            drawCard(c);                           // GlassFlags.panelLayer：不取底图的卡片整块进一张层，裁剪在层里面
            return;
        }
        if (layered) {
            layered = false;
            if (cardNode != null) cardNode.discardDisplayList();   // 滚远了 / 开关关了 / 开始缩放了：层放掉
            glass.releaseCard();
        }
        // 有孩子：整块玻璃只开一次形状裁剪——主体、孩子、亮边、内阴影都在这一次里面
        final int save = glass.open(c);
        final Canvas k = glass.canvas(c);          // 孩子画到哪：平时就是 c；GlassFlags.body 开着时是玻璃体那一层
        final int back = glass.beginChildren(k);   // 孩子用宿主的坐标
        super.dispatchDraw(k);
        k.restoreToCount(back);
        glass.close(c, save);
    }

    // 视图自己的位移、缩放、旋转变了：玻璃里的底图要留在原地，告诉引擎接下来几帧核对位置（它不再每帧自己量）。
    // 用 View.animate() 的话这几个方法不会被调到，动之前先调一次 GlassSurface.motion(view)。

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

    @Override
    public void setRotation(float v) {
        super.setRotation(v);
        if (glass != null) glass.hostMoved();
    }

    @Override
    public void setPivotX(float v) {
        super.setPivotX(v);
        if (glass != null) glass.hostMoved();
    }

    @Override
    public void setPivotY(float v) {
        super.setPivotY(v);
        if (glass != null) glass.hostMoved();
    }
}
