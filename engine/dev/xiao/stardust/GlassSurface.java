/*
 * 一块玻璃怎么画：流程、默认值、每一步的算法照搬自 Kyant0/AndroidLiquidGlass（提交 e09a0cb，Apache License 2.0，Copyright 2025 Kyant）的
 *   backdrop/src/commonMain/kotlin/com/kyant/backdrop/DrawBackdropModifier.kt          （总装、留边、导出）
 *   …/effects/Blur.kt、Lens.kt、ColorFilter.kt、RenderEffect.kt                          （效果链）
 *   …/highlight/Highlight.kt、HighlightStyle.kt、HighlightModifier.kt                   （亮边）
 *   …/shadow/Shadow.kt、ShadowModifier.kt、InnerShadow.kt、InnerShadowModifier.kt       （外阴影、内阴影）
 *   …/backdrops/LayerBackdrop.kt、internal/InverseLayerScope.kt                         （反变换）
 * 轮廓（裁剪、亮边、内外阴影描的那条线）是 Kyant 形状库的连续曲率圆角，算法在 GlassShape.java（出处写在那个文件头上）。
 * 许可全文见工程根目录的 第三方许可.md。“独立节点录背后的画面、节点上套效果链”的取景主意来自
 * QmDeve/AndroidLiquidGlassView（MIT）。结构见 开工卡/液态玻璃/02 第 5 节和第二步开工卡“主控的裁决”。
 */
package dev.xiao.stardust;

import android.graphics.BlendMode;
import android.graphics.BlurMaskFilter;
import android.graphics.Canvas;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.PorterDuff;
import android.graphics.RecordingCanvas;
import android.graphics.RectF;
import android.graphics.RenderEffect;
import android.graphics.RenderNode;
import android.graphics.RuntimeShader;
import android.graphics.Shader;
import android.media.Image;
import android.media.ImageReader;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.Surface;
import android.view.View;
import android.view.ViewParent;
import android.view.ViewTreeObserver;

import java.nio.ByteBuffer;
import java.util.ArrayList;

/**
 * 一块玻璃。它不是视图，是“画的人”手里的一个对象：一个自绘视图里可以有好几块（开关的珠子、标签栏的底板和选中块），
 * 整块铺满一个容器时用现成的 GlassView。所有尺寸都是像素；所有方法只在主线程调。
 *
 * ── 屏幕上从下到上（和原版一样）──
 *   外阴影（形状外面一圈，正下方挖空）
 *   → 玻璃体，整体裁进形状：onBehind → 背后的画面［调色 → 模糊 → 折射 →（遮罩 / 自定义着色器）］→ 着色 → 表面色 → onSurface → onContent
 *     → 你自己画的内容 / 子视图 → onFront
 *   → 亮边 → 内阴影（这两样盖在内容上面，所以要分“孩子之前”“孩子之后”两个入口）
 *
 * ── 最短的用法（自绘视图里）──
 *   GlassSurface g = new GlassSurface(this, source);          // this = 宿主视图；source 见 GlassSource
 *   g.bounds(x, y, w, h).capsule().vibrancy().blur(Ui.dpf(2)).lens(Ui.dpf(12), Ui.dpf(24));
 *   @Override protected void onDraw(Canvas c) {
 *       g.drawBack(c);                                        // 孩子之前：外阴影、底图、表面、onContent
 *       int n = g.beginContent(c); …画字和图标（原点在玻璃左上角，跟着玻璃一起缩放，已裁进形状）…; c.restoreToCount(n);
 *       g.drawFront(c);                                       // 孩子之后：onFront、亮边、内阴影
 *   }
 *   没有内容要夹在中间就直接 g.draw(c)。宿主离开窗口、再挂回来都不用管（它自己听着）；彻底不用了调 g.release()。
 *
 * ── 参数（每个都返回自己，可以连着写；值没变什么都不做，变了才打脏标记并让宿主重画，所以可以每帧照设，不产生对象）──
 *   位置和形状
 *     bounds(x, y, w, h)              这块玻璃在宿主视图里的位置和大小。静止时尽量落在整像素上，底图才不会被重采样得发虚
 *     radius(r) / radii(左上, 右上, 右下, 左下) / capsule() / rect()
 *                                     圆角（自动夹到短边的一半）；capsule = 胶囊；rect = 纯矩形（渐进模糊用，不要给它加折射）。
 *                                     **圆角是连续曲率的**（原版的 RoundedRectangle / Capsule 默认就是；只有正圆走普通圆弧），
 *                                     裁剪、亮边、内外阴影都沿这条轮廓；折射和亮边着色器里的距离函数原版按普通圆弧算，没动
 *     scale(sx, sy) / pivot(px, py) / pivotCenter() / offset(tx, ty)
 *                                     这块玻璃自己的缩放、支点（玻璃自己的坐标，默认在正中）、位移——原版的 layerBlock。
 *                                     外阴影、亮边、内阴影、内容一起跟着变；**底图留在原地不跟着变**（反变换）。
 *                                     整个宿主视图的 setScaleX / setTranslationX … 不用告诉它，它按整张矩阵自己算
 *   效果链（顺序固定：调色 → 模糊 → 折射 → 遮罩 / 自定义；留边按原版的规则自己算）
 *     colorControls(亮度, 对比度, 饱和度) / vibrancy() / noColorFilter()     vibrancy = 饱和度 1.5
 *     blur(半径)                      大于 0 就挂
 *     lens(带宽, 强度) / lens(带宽, 强度, 景深, 色散)                        两个数都大于 0 才挂；强度传正数
 *     mask(GlassShaders.MASK 或 MASK_UP, 着色, 强度) / mask(0, 0, 0) 取消    渐进模糊的透明度遮罩（原版强度 0.8）
 *     tail(着色器, "输入画面的名字", 设 uniform 的回调) / tailChanged()       接在最后的自定义着色器；回调依赖的数变了调 tailChanged
 *     resolution(k)                   效果层按几分之一的分辨率算（默认 1 = 和原版一样）。大块重模糊的玻璃量出来不够快时的后手，见方法上的说明；
 *                                     自定义着色器里按像素算的 uniform 要自己乘 g.resolution()
 *   表面（从下到上：着色 → 表面色 → onSurface，原版 LiquidButton.kt:91-98 的次序）
 *     tint(argb)                      着色款按钮：先“只换色相”铺一层，再铺 argb 的红绿蓝 @ 75%（透明度就是 0.75，不再乘 argb 自己的）；0 = 不要
 *     surface(argb)                   铺在最上面的颜色（原版各处的 onDrawSurface）。**完全不透明时自动不取底图、不建效果**
 *                                     （开关的珠子平时是不透明的白，一排开关就不各占一张离屏层）
 *     fallback(argb)                  画不了玻璃时垫在最下面的色块（代替底图；这时不再另铺表面色，着色照铺）。
 *                                     0（默认）= 表面色（没有就用 Ui.surface）提到 86% 不透明；
 *                                     GlassSurface.FALLBACK_NONE = 明说不要色块（这时表面色照常铺），本来就该透着后面的那种玻璃用
 *     onFallback(Painter)             画不了玻璃的那几帧替你调（在色块之后、着色之前）：退路要画点别的（一道渐变）就挂在这里，
 *                                     不用自己去猜“现在是不是玻璃”
 *     skipBackdrop(true)              你自己知道底图会被盖住时可以明说不取
 *     onBehind / onSurface / onContent / onFront(Painter)
 *                                     四个钩子，画布原点在玻璃左上角、已裁进形状。跟手高光挂 onContent（表面之后、内容之前）。
 *                                     同一个对象重复设不算变；每次 new 一个新的会每次都重画，别在每帧里这么干
 *   亮边（默认：DEFAULT 样式、0.5dp 宽、0.25dp 模糊、白 50%、相加、45°、衰减 1）
 *     highlight(NONE / PLAIN / DEFAULT / AMBIENT) / highlight(样式, 宽, 模糊) / highlightAlpha(a)
 *     highlightColor(argb，0 = 按样式：PLAIN 白 38%、DEFAULT 白 50%、AMBIENT 白 38%) / highlightAngle(度) / highlightFalloff(f)
 *                                     着色器拿到的圆角永远是“短边的一半”（原版如此）；线沿真实轮廓描
 *   外阴影（默认：24dp 模糊、往下 4dp、黑 10%）
 *     shadow(半径, argb)（偏移 = 往下 半径/6）/ shadow(半径, dx, dy, argb) / shadowAlpha(a) / noShadow()
 *                                     它画在形状外面：宿主视图要留够透明的边（GlassMath.shadowReach），或者父容器不裁孩子
 *   内阴影（默认没有）
 *     innerShadow(半径)（偏移 = 往下一个半径、黑 15%）/ innerShadow(半径, dx, dy, argb) / innerShadowAlpha(a) / noInnerShadow()
 *   plain()                           不要亮边、外阴影、内阴影（原版 drawPlainBackdrop）
 *
 * ── 画 ──
 *   draw(c)                         没有内容要夹在中间：一句画完（最省：整块进它自己的节点，只挪位置、只改亮边角度时宿主视图不用重录）
 *   int s = open(c); Canvas k = canvas(c); …往 k 上画内容…; close(c, s)
 *                                   有内容要夹在中间（k 平时就是 c；GlassFlags.body 开着时是玻璃体那一层的画布）：外阴影、底图、表面、onContent → 你的内容（玻璃自己的坐标，已裁进形状）→ onFront、亮边、内阴影。
 *                                   **一块玻璃从头到尾只开一次形状裁剪**（连续曲率的裁剪每开一次，渲染线程就要在处理器上画一张蒙版再上传）。
 *                                   子视图要用宿主坐标：open 之后 int k = beginChildren(c); …; c.restoreToCount(k)（GlassView 就是这么画孩子的）
 *   drawBack(c) / drawFront(c)      老入口，画出来一样，但主体、内容、onFront、亮边、内阴影各裁一次。新写的地方用 open / close
 *   beginContent(c)                 存档 + 套上这块玻璃的变换 + 裁进形状；之后的坐标是玻璃自己的。用 c.restoreToCount(返回值) 收尾
 *   beginClip(c)                    只裁进形状，坐标还是宿主的（GlassView 画子视图用）
 *
 * ── 别的 ──
 *   exported()                      把“这块玻璃画出来的样子”（不含内容、亮边、阴影）当别人的来源：玻璃面板上的小玻璃件用
 *   probeLuminance(回调)            量这块玻璃背后的平均亮度 0..1（取 5×5 个点）；量不出来回调 NaN。什么时候调都行：
 *                                   纯色、截屏当场回来；视图内容要另画一张小图去读，它自己等到“窗口刚交完一帧”的时候才画（见方法上的说明），
 *                                   一两帧之后回来。一秒一次够了（原版也是约一秒一次）
 *   source(来源) / source()         换来源 / 现在的来源
 *   outline()                       这块玻璃的轮廓（一条路径，玻璃自己的坐标）：钩子里描边、点没点中用 GlassShape.contains
 *   width() height() x() y() host() padding() resolution() isGlass()（上一次是不是真画成了玻璃；滚到窗口外面老远时也是 false）
 *   hostToGlass() screenToGlass() glassToScreen()   三张矩阵（写来源的人用）
 *   sourceChanged()                 来源的内容或位置变了而它自己发现不了时，叫它重录
 *
 *   GlassSurface.motion(view)       要用视图自己的属性挪动玻璃的宿主或它的祖先之前调一次（见方法上的说明）；滚动、排版、GlassView 自己的位移缩放不用调
 *
 * ── 总开关 ──
 *   GlassSurface.setEnabled(false)  所有玻璃退成半透明圆角色块（阴影、亮边照画），样板页的“强制走退路”用它
 *   GlassSurface.liveCount()        现在挂在窗口上的玻璃有几块
 *   GlassSurface.cover(页面, true / false)
 *                                   一整页不透明的东西（抽屉、“电脑上的对话”）完全盖住了同一扇窗里别的玻璃：盖着的这段时间里，
 *                                   这扇窗里所有“不在这一页里面”的玻璃都停下来（不取底图、不比位置，只垫兜底色块——反正看不见），
 *                                   收起之前调 false 恢复。页面离开窗口时自动作废（底下当场恢复）；页面还没挂上窗口时调 true，挂上那一刻生效。
 *                                   第三步卡裁决 12；地基加的，原版没有
 *   GlassSurface.hold(子树, true / false)
 *                                   和 cover 相反：只停子树里的玻璃（宿主是它或在它里面），别的照常；之后挂上的也算，子树离开窗口自动作废。
 *                                   修正那一轮加的，原版没有
 *
 * ── 怎么省的 ──
 *   - 参数、尺寸没变不重建效果；“调色 + 模糊”那一级单独缓存，只有折射在动时不重建它。
 *   - 位置没变不重录；重录也只有两三条指令（挪坐标、画来源的节点）。位置用整张矩阵比：有人通知“可能挪了”时比一次，
 *     变了才让宿主重画；画的时候再比一次（这时祖先的滚动位置才是这一帧的）。GlassFlags.push 关着时是改之前的做法：
 *     每帧开画之前来源统一问一遍，画的时候不一样就自己要求下一帧接着来。
 *   - 外阴影录在一个带离屏缓存的节点里，尺寸和参数不变就一直用那张图；改透明度不重画。
 *   - onDraw 里不 new：画笔、路径、矩阵、数组都是现成的。参数在动画的那几帧每帧要新建效果对象，原版也是这样。
 *   - 不开任何视图级硬件层。
 *   - 加完效果的底图、模糊好的内阴影各留在一张不带效果的离屏层里（GlassFlags.effectCache / inner）：别处引起整窗重画时，没变的玻璃只是贴图，
 *     不重跑调色、模糊、折射。测试机（高通、GL、驱动 530）上系统自己不留这张图，见 开工卡/液态玻璃/性能/00 结论 1。
 *     这两张图只在“贴图和直接画保证逐像素一样”的摆法下才当缓存用；底图连着几帧在变（滚动、位移动画）时也先不留——那时每帧都要重渲的层
 *     只是多一趟离屏。切换只改节点属性，宿主不重录（cacheModes）。
 *   - 看不见的宿主（自己或祖先被藏起来）：设参数只记值，不重画、不让窗口出帧；重新显示的那一帧再画（GlassFlags.push）。
 *   - 不轮询、不追帧（GlassFlags.push）：位置变化靠通知——滚动、重新排版、玻璃自己的设置方法、GlassView 的位移缩放；通知来了
 *     只在接下来几帧开画之前核对位置，位置变了也只重录底图那两三条指令，不叫宿主重画。静止时一帧不出、一行代码不跑。
 *   - 整块玻璃在窗口外面老远（超出窗口长边的四分之一）时不比位置、不叫宿主重画、不把效果节点挂进画面——系统就不替它留离屏图、
 *     也不每帧重算它的模糊。往回滚、离窗口还有一段的时候就恢复，看不出来。长页面里滚出去的玻璃不花钱靠的是这一条。
 *
 * ── 和原版做法不一样的地方（观感按原版；真机上对着原版的演示包看一眼）──
 *   - 留边向上取整到整像素，录制、摆放、折射着色器的 offset 用同一个数（原版画布挪的是小数、图层摆的是截掉小数的整数，差不到一像素）。
 *   - 亮边只画一笔，叠加方式和透明度直接设在画笔上（原版另开一层再贴回去，算出来一样）。
 *   - 玻璃体用画布的裁剪裁进形状（原版是一个按形状裁剪的离屏层：轮廓那一圈抗锯齿像素的算法不一样，里面一样。
 *     原版那样的画法做在 GlassFlags.body 后面，默认关着，要作者点头，见 开工卡/液态玻璃/性能/00 第三节第 1 项）。
 *     默认留住的只是“加完效果的底图”那一张。
 *   - 反变换用“玻璃 → 屏幕”的整张矩阵求逆：祖先视图的缩放、旋转也一并反掉，底图永远留在屏幕上的原位。
 *     原版只反掉这块玻璃自己 layerBlock 里的缩放和旋转（祖先被缩放时它的底图会跟着缩）；要搬的那几个控件里祖先都不缩放，看不出差别。
 *   - 外阴影录进带离屏缓存的节点，不是每次重画都另开一层（画出来一样）。
 *   - 着色器编不过时：折射那一级不挂，调色、模糊、表面色照旧（原版也是直接跳过那一级）；不会整块退成色块。
 *     例外是渐进模糊的遮罩（mask）：少了它剩下的是一块边缘齐刷刷的模糊，比不画还难看，所以遮罩那段编不过就整块算“画不了玻璃”，走退路。
 *   - 原版没有“画不了玻璃”这条路（fallback / onFallback / 总开关），是这里加的。
 */
final class GlassSurface {
    /** 钩子：c 的原点在玻璃左上角，单位像素，已经裁进形状。 */
    interface Painter {
        void paint(Canvas c, GlassSurface g);
    }

    /** 给自定义着色器设 uniform（建效果之前调）。 */
    interface Uniforms {
        void set(RuntimeShader s, GlassSurface g);
    }

    /** 亮度的回调：0..1；量不出来是 Float.NaN。 */
    interface Luma {
        void luminance(float value);
    }

    static final int NONE = 0, PLAIN = 1, DEFAULT = 2, AMBIENT = 3;

    /** 给 fallback 用：画不了玻璃时不要垫色块（任何“透明度是 0、但不等于 0”的颜色都是这个意思）。 */
    static final int FALLBACK_NONE = 0x00FFFFFF;
    /** 着色那一层的透明度：原版 tint.copy(alpha = 0.75f)，换成 0..255 是 191。 */
    private static final int TINT_ALPHA = 191;
    /** 离窗口多远算“老远”：窗口长边的几分之一。惯性滚动时开画之前量到的位置慢一帧（最快一帧两三百像素），留这么多绰绰有余。 */
    private static final float CULL_MARGIN = 0.25f;
    /** 出去的线比回来的线远一点（GlassFlags.cull）：停在线上的玻璃不会反复“摘掉、挂回”，每摘一次系统就销毁一次它的离屏层。 */
    private static final float CULL_MARGIN_OUT = 0.35f;
    private static final int SOFT_MOVE = 1, SOFT_LOOK = 2;
    /** 成品层四周比玻璃的外接框多留的像素（主控裁决：各外扩 1 像素）。 */
    private static final int KEPT_EDGE = 1;
    /** 两次“底图重录 / 效果重建”隔得不超过这么久算连着；连着两次，成品层就先不当缓存用。 */
    private static final long CHURN_GAP_MS = 100L;
    /** 底图这么久没再变，成品层重新当缓存用。 */
    private static final long CALM_MS = 160L;
    private static final long PROBE_WAIT_MS = 300L;

    private static boolean ENABLED = true;
    private static final ArrayList<GlassSurface> LIVE = new ArrayList<>();

    private static final int STAMP = 48, PROBE = 40;
    private static final float[] M9 = new float[9];
    private static final RectF BOX = new RectF();
    private static final int[] AT = new int[2];
    private static final float[] HL_LAST = new float[12];      // 共用的两段亮边着色器上一次设的参数（各 6 个数）
    private static final Paint FILL = new Paint();
    private static final Paint HUE = new Paint();
    private static final Paint LINE = new Paint(Paint.ANTI_ALIAS_FLAG);
    private static final Paint SOFT = new Paint(Paint.ANTI_ALIAS_FLAG);
    private static final Paint SOLID = new Paint(Paint.ANTI_ALIAS_FLAG);
    private static final Paint CLEAR = new Paint(Paint.ANTI_ALIAS_FLAG);
    private static final Paint LAYER = new Paint();
    private static final Paint PLUS = new Paint();
    private static ColorMatrixColorFilter VIBRANT;

    static {
        HUE.setBlendMode(BlendMode.HUE);
        LINE.setStyle(Paint.Style.STROKE);
        CLEAR.setBlendMode(BlendMode.CLEAR);
        PLUS.setBlendMode(BlendMode.PLUS);
        GlassFlags.onChange = GlassSurface::flagsChanged;
    }

    /** GlassFlags 的开关在界面已经建好之后被改了：成品层作废，所有玻璃的宿主重画一遍。 */
    static void flagsChanged() {
        for (int i = 0, n = LIVE.size(); i < n; i++) {
            final GlassSurface g = LIVE.get(i);
            g.keptW = -1;
            g.innerKeptW = -1;
            g.hlKey[0] = Float.NaN;
            if (g.source != null) g.source.nudge();
            g.host.invalidate();
        }
    }

    /**
     * 有东西要用视图自己的属性挪动玻璃的宿主或它的祖先（View.animate()、给非 GlassView 的容器 setTranslationY 这一类）时，动之前调一次：
     * 同一扇窗里的玻璃接下来几帧每帧核对一次位置，位置不再变就自己停。滚动、重新排版、玻璃自己的设置方法、GlassView 自己的
     * setTranslationX / setScaleX … 不用调，引擎自己知道。GlassFlags.push 关着时什么都不做（那时每帧都在量）。
     */
    static void motion(View anyViewInThatWindow) {
        if (!GlassFlags.push || anyViewInThatWindow == null) return;
        final View root = anyViewInThatWindow.getRootView();
        for (int i = 0, n = LIVE.size(); i < n; i++) {
            final GlassSurface g = LIVE.get(i);
            if (g.source != null && g.host.getRootView() == root) g.source.nudge();
        }
    }

    static void setEnabled(boolean on) {
        if (ENABLED == on) return;
        ENABLED = on;
        for (int i = 0, n = LIVE.size(); i < n; i++) LIVE.get(i).host.invalidate();
    }

    static boolean enabled() {
        return ENABLED;
    }

    static int liveCount() {
        return LIVE.size();
    }

    /** 正盖着别的玻璃的整页（cover）。弱引用：页面被扔掉了就自动不算。 */
    private static final ArrayList<java.lang.ref.WeakReference<View>> COVERS = new ArrayList<>(2);

    /**
     * 一整页不透明的东西盖住 / 不再盖住同一扇窗里别的玻璃（见类头“总开关”一节）。盖着的时候，那扇窗里宿主不在 page 里面的玻璃
     * 照“画不了玻璃”画（兜底色块，不取底图、不建效果、不比位置），所以底下的列表在滚、在出字时它们不再跟着重算。
     * 页面开始收起之前调 false，玻璃在露出来之前就恢复。同一页重复调没关系。
     */
    static void cover(View page, boolean on) {
        if (page == null) return;
        if (!track(COVERS, page, on)) return;
        refreshAllHeld();
    }

    /**
     * 只停“这一块”（subtree 自己或它里面的宿主）的玻璃，别的不管：on = true 时它们照“画不了玻璃”画（兜底色块，不取底图、不建效果、不比位置），
     * false 恢复。和 cover 正好相反——cover 停的是“不在这一页里面的”。之后才挂上来的玻璃只要在 subtree 里面也算；subtree 离开窗口时自动作废。
     * 修正那一轮加的（裁决 12 的“一扇窗里带底图的玻璃最多 8 块”：被不透明的东西挡着、自己又看不出差别的那几块先停下）。原版没有。
     */
    static void hold(View subtree, boolean on) {
        if (subtree == null) return;
        if (!track(HOLDS, subtree, on)) return;
        refreshAllHeld();
    }

    /** 只停的那几块（hold）。弱引用。 */
    private static final ArrayList<java.lang.ref.WeakReference<View>> HOLDS = new ArrayList<>(2);

    /**
     * 记下 / 去掉一页（list 是 COVERS 或 HOLDS），返回有没有变。记下时顺带听着它挂上、离开窗口：还没挂上就调了 true 的，
     * 挂上的那一刻才真的停（原来那一刻不再核对，要调用的人自己 post 再调一次）；离开窗口时底下的玻璃当场恢复（原来要等下一次谁调 cover）。
     */
    private static boolean track(ArrayList<java.lang.ref.WeakReference<View>> list, View page, boolean on) {
        boolean known = false, changed = false;
        for (int i = list.size() - 1; i >= 0; i--) {
            final View v = list.get(i).get();
            if (v == null) list.remove(i);
            else if (v == page) {
                known = true;
                if (!on) {
                    list.remove(i);
                    changed = true;
                }
            }
        }
        if (on && !known) {
            list.add(new java.lang.ref.WeakReference<>(page));
            changed = true;
        }
        if (on && page.getTag(R.id.glass_cover) == null) {
            page.setTag(R.id.glass_cover, PAGE_WATCH);
            page.addOnAttachStateChangeListener(PAGE_WATCH);
        }
        return changed || on;          // 重复调 true 也再核对一遍（中间可能有玻璃换了地方）
    }

    /** 盖着 / 停着的页挂上、离开窗口时让所有玻璃重新核对一遍。一个对象给所有页共用，不持有任何页。 */
    private static final View.OnAttachStateChangeListener PAGE_WATCH = new View.OnAttachStateChangeListener() {
        @Override
        public void onViewAttachedToWindow(View v) {
            refreshAllHeld();
        }

        @Override
        public void onViewDetachedFromWindow(View v) {
            // 这时它还算挂着（isAttachedToWindow 要等这一串回调走完才变），所以等这一轮消息走完再核对
            MAIN.post(GlassSurface::refreshAllHeld);
        }
    };

    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private static void refreshAllHeld() {
        for (int i = 0, n = LIVE.size(); i < n; i++) LIVE.get(i).refreshHeld();
    }

    /** 现在这块玻璃是不是被某一整页盖着，或者被 hold 停着。 */
    private boolean coveredNow() {
        if (COVERS.isEmpty() && HOLDS.isEmpty()) return false;
        final View root = host.getRootView();
        for (int i = 0, n = COVERS.size(); i < n; i++) {
            final View page = COVERS.get(i).get();
            if (page == null || !page.isAttachedToWindow() || page.getRootView() != root || page == host) continue;
            if (!within(host, page)) return true;
        }
        for (int i = 0, n = HOLDS.size(); i < n; i++) {
            final View page = HOLDS.get(i).get();
            if (page == null || !page.isAttachedToWindow() || page.getRootView() != root) continue;
            if (page == host || within(host, page)) return true;
        }
        return false;
    }

    private static boolean within(View host, View page) {
        for (ViewParent p = host.getParent(); p != null; p = p.getParent()) if (p == page) return true;
        return false;
    }

    private void refreshHeld() {
        final boolean now = attached && coveredNow();
        if (now == held) return;
        held = now;
        recLen = -1;
        if (attached) redraw();
    }

    private final View host;
    private GlassSource source;
    private boolean attached, accepted, released;
    private boolean held;                    // 被一整页盖着（cover）：照“画不了玻璃”画

    // 位置、形状
    private float x, y, w, h;
    private final float[] want = {Float.MAX_VALUE, Float.MAX_VALUE, Float.MAX_VALUE, Float.MAX_VALUE};   // 要的圆角：左上、右上、右下、左下
    private final float[] corners = new float[4];      // 夹过的
    private boolean rect, shapeDirty = true;
    private final Path shape = new Path();             // 轮廓（GlassShape 算的）；尺寸和圆角不变就一直是这一个对象
    private int kind = GlassShape.RECT;                // 轮廓是哪一种：矩形 / 正圆 / 连续曲率

    // 自己的变换
    private float sx = 1f, sy = 1f, px = Float.NaN, py = Float.NaN, tx, ty;
    private boolean plainMove = true, localDirty = true, screenStale = true;
    private final Matrix local = new Matrix(), localInv = new Matrix(), toScreen = new Matrix(), fromScreen = new Matrix();

    // 效果链
    private float brightness, contrast = 1f, saturation = 1f;
    private ColorMatrixColorFilter filter;
    private final float[] matrix = new float[20];
    private float blur, lensHeight, lensAmount;
    private boolean depth, dispersion;
    private int mask, maskTint;
    private float maskIntensity;
    private RuntimeShader tail;
    private String tailInput;
    private Uniforms tailUniforms;
    /** 上次建效果时 tail 前面那一截（tailUniformsChanged 只重建最后一节时接在它后面）；建的时候有没有 tail。 */
    private RenderEffect beforeTail;
    private boolean tailBuilt;
    private boolean effectDirty = true, stageDirty = true, filterDirty;
    private RenderEffect stage;
    private int pad;
    private float res = 1f;
    private final float[] scaled = new float[4];
    private final RuntimeShader[] mine = new RuntimeShader[GlassShaders.COUNT];

    // 表面
    private int surface, tint, fallback;
    private boolean skip;
    private Painter behind, surfacePainter, content, front, fallbackPainter;

    // 亮边
    private int hlStyle = DEFAULT, hlColor;
    private float hlWidth = Ui.dpf(0.5f), hlBlur = Ui.dpf(0.25f), hlAlpha = 1f, hlAngle = 45f, hlFalloff = 1f;
    private BlurMaskFilter hlFilter;
    private float hlFilterFor = -1f;
    private float[] hlMine;

    // 外阴影
    private boolean shOn = true, shDirty = true;
    private float shRadius = Ui.dpf(24f), shDx, shDy = Ui.dpf(24f) / 6f, shAlpha = 1f;
    private int shColor = 0x1A000000;
    private BlurMaskFilter shFilter;
    private float shFilterFor = -1f;

    // 内阴影
    private boolean inOn, inDirty = true;
    private float inRadius, inDx, inDy, inAlpha = 1f, inBlurFor = -1f;
    private int inColor = 0x26000000;

    private final RenderNode effect = new RenderNode("stardust-glass");
    private RenderNode shadowNode, innerNode;
    private Export export;

    // 省的那几层（各自的开关见 GlassFlags）
    private RenderNode kept;                 // effectCache：加完效果的底图留成一张图
    private int keptW = -1, keptH, keptPad;
    private boolean keptLayer, keptBusy, effectLoose, churn, calmPosted;
    private int churnRun;
    private long churnAt;
    private final Runnable calm = this::onCalm;
    private RenderNode innerKept;            // inner：内阴影模糊好的结果留成一张图
    private int innerKeptW = -1, innerKeptH;
    private boolean innerLayer, innerCached;
    private RenderNode body;                 // body（默认关）：整个玻璃体的层
    private RecordingCanvas bodyCanvas;      // 正录着玻璃体那一层（open 和 close 之间）
    private boolean inBody;                  // 上一次画的时候底图是不是画进了玻璃体那一层
    private boolean hiddenPending;           // 看不见的时候有参数变过：记着，重新看得见的那一帧再重画
    private RenderNode hlNode;               // highlight（默认关）：亮边的层
    private final float[] hlKey = {Float.NaN, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f};
    private boolean hlLayerPlus;
    private RenderNode outer;                // props：没有夹着内容的整块玻璃
    private boolean outerLive;               // 宿主现在的显示列表里画的是不是 outer（是，才能不叫宿主重录）
    private int soft, shapeGen;
    private boolean softArmed, softPass, movingAtDraw, effectOn;
    private ViewTreeObserver softObserver;
    private ArrayList<GlassScene> above;     // 宿主头上的底板（挂在窗口上的时候）
    private final ViewTreeObserver.OnPreDrawListener softRunner = new ViewTreeObserver.OnPreDrawListener() {
        @Override
        public boolean onPreDraw() {
            if (hiddenPending) {
                if (attached && !host.isShown()) return true;      // 还看不见：接着等。监听留着——窗口不出帧它就不会被调
                hiddenPending = false;
                if (attached) {
                    soft = 0;
                    redraw();                                  // 重新看得见了：宿主重画一次，记下的值都在这一遍里
                }
            }
            disarmSoft();
            applySoft();
            return true;
        }
    };

    // 上次录的时候、这一帧开画之前，各自“决定怎么录”的那些数
    private final float[] rec = new float[STAMP], pre = new float[STAMP], tmp = new float[STAMP];
    private int recLen = -1, preLen = -1, chase;
    private boolean recOk, lastGlass, asked, culled;

    // 量亮度
    private ImageReader reader;
    private Luma pending, reading;
    private boolean probeEmpty, probeArmed;
    private long probeDeadline;
    private final Runnable probeCommit = this::onProbeFrame, probeGiveUp = this::onProbeTimeout;

    private final View.OnAttachStateChangeListener watcher = new View.OnAttachStateChangeListener() {
        @Override
        public void onViewAttachedToWindow(View v) {
            attach();
        }

        @Override
        public void onViewDetachedFromWindow(View v) {
            detach();
        }
    };

    GlassSurface(View host, GlassSource source) {
        this.host = host;
        this.source = source;
        host.addOnAttachStateChangeListener(watcher);
        if (host.isAttachedToWindow()) attach();
    }

    // ================================================================= 挂上、摘下

    private void attach() {
        if (attached || released) return;
        attached = true;
        LIVE.add(this);
        accepted = source != null && source.accepts(this);
        if (accepted) source.attach(this);
        tellScenes(1);
        held = coveredNow();
        recLen = -1;
        preLen = -1;
        asked = false;
        culled = false;
        movingAtDraw = false;
        outerLive = false;
        keptW = -1;
        innerKeptW = -1;
        hlKey[0] = Float.NaN;
        shDirty = inDirty = effectDirty = stageDirty = true;
        host.invalidate();
    }

    private void detach() {
        if (!attached) return;
        attached = false;
        LIVE.remove(this);
        if (accepted) source.detach(this);
        accepted = false;
        tellScenes(-1);
        held = false;
        effect.discardDisplayList();
        if (shadowNode != null) shadowNode.discardDisplayList();
        if (innerNode != null) innerNode.discardDisplayList();
        if (export != null) export.node.discardDisplayList();
        if (kept != null) kept.discardDisplayList();
        if (innerKept != null) innerKept.discardDisplayList();
        if (hlNode != null) hlNode.discardDisplayList();
        if (outer != null) outer.discardDisplayList();
        if (bodyCanvas != null) {
            bodyCanvas = null;
            body.endRecording();
        }
        if (body != null) body.discardDisplayList();
        outerLive = false;
        soft = 0;
        hiddenPending = false;
        disarmSoft();
        host.removeCallbacks(calm);
        calmPosted = false;
        keptBusy = false;
        churnRun = 0;
        recLen = -1;
        preLen = -1;
        closeProbe();
    }

    /** 宿主头上的每一块底板都知道“我里面坐着一块玻璃”（底板只该装背景；它自己决定要不要留一行日志）。挂上时记下是哪几块，摘下时照着减。 */
    private void tellScenes(int delta) {
        if (delta > 0) {
            for (ViewParent p = host.getParent(); p != null; p = p.getParent()) {
                if (p instanceof GlassScene) {
                    if (above == null) above = new ArrayList<>(2);
                    above.add((GlassScene) p);
                    ((GlassScene) p).glassInside(1);
                }
            }
        } else if (above != null) {
            for (int i = 0, n = above.size(); i < n; i++) above.get(i).glassInside(-1);
            above.clear();
        }
    }

    /** 彻底不用了：从来源那里注销、放掉录下的东西，也不再听宿主挂没挂在窗口上。 */
    void release() {
        detach();
        released = true;
        host.removeOnAttachStateChangeListener(watcher);
    }

    GlassSurface source(GlassSource s) {
        if (s == source) return this;
        if (attached && accepted) source.detach(this);
        source = s;
        accepted = attached && s != null && s.accepts(this);
        if (accepted) s.attach(this);
        recLen = -1;
        host.invalidate();
        return this;
    }

    GlassSource source() {
        return source;
    }

    View host() {
        return host;
    }

    // ================================================================= 位置、形状、变换

    GlassSurface bounds(float x, float y, float w, float h) {
        if (this.x == x && this.y == y && this.w == w && this.h == h) return this;
        final boolean resized = this.w != w || this.h != h;
        if (resized) {
            shapeDirty = shDirty = inDirty = effectDirty = true;
        }
        this.x = x;
        this.y = y;
        this.w = w;
        this.h = h;
        if (!resized) return moved();
        localDirty = true;
        screenStale = true;
        redraw();
        return this;
    }

    GlassSurface radius(float r) {
        return radii(r, r, r, r);
    }

    GlassSurface capsule() {
        return radii(Float.MAX_VALUE, Float.MAX_VALUE, Float.MAX_VALUE, Float.MAX_VALUE);
    }

    GlassSurface radii(float topLeft, float topRight, float bottomRight, float bottomLeft) {
        if (!rect && want[0] == topLeft && want[1] == topRight && want[2] == bottomRight && want[3] == bottomLeft) return this;
        rect = false;
        want[0] = topLeft;
        want[1] = topRight;
        want[2] = bottomRight;
        want[3] = bottomLeft;
        shapeDirty = shDirty = inDirty = effectDirty = true;
        host.invalidate();
        return this;
    }

    GlassSurface rect() {
        if (rect) return this;
        rect = true;
        shapeDirty = shDirty = inDirty = effectDirty = true;
        host.invalidate();
        return this;
    }

    GlassSurface scale(float scaleX, float scaleY) {
        if (sx == scaleX && sy == scaleY) return this;
        sx = scaleX;
        sy = scaleY;
        return moved();
    }

    GlassSurface pivot(float pivotX, float pivotY) {
        if (px == pivotX && py == pivotY) return this;
        px = pivotX;
        py = pivotY;
        return moved();
    }

    GlassSurface pivotCenter() {
        if (Float.isNaN(px) && Float.isNaN(py)) return this;
        px = py = Float.NaN;
        return moved();
    }

    GlassSurface offset(float translateX, float translateY) {
        if (tx == translateX && ty == translateY) return this;
        tx = translateX;
        ty = translateY;
        return moved();
    }

    /** 只是位置、缩放、支点变了（大小和长相没变）。 */
    private GlassSurface moved() {
        localDirty = true;
        screenStale = true;
        touch(SOFT_MOVE);
        return this;
    }

    // ================================================================= 重画：叫宿主重录，还是只动自己的节点

    /** 叫宿主视图重录（改之前所有设置方法走的路）。 */
    private void redraw() {
        GlassFlags.count(GlassFlags.HARD);
        host.invalidate();
    }

    /**
     * 只影响这块玻璃自己长相的参数变了（亮边的角度、透明度这一类）。
     * 在窗口外面老远的不画（00 第 4 条）：值已经记下了，回到窗口附近时本来就会重画一次。
     */
    private GlassSurface look() {
        if (GlassFlags.push && culled && attached) return this;
        touch(SOFT_LOOK);
        return this;
    }

    /** 宿主是个不带孩子的视图、而且已经被打了“要重画”的标记：它这一帧反正要重录，整块节点会跟着重录一遍。 */
    private boolean hostWillRecord() {
        return asked || (!(host instanceof android.view.ViewGroup) && host.isDirty());
    }

    private void armSoft() {
        if (softArmed) return;
        softObserver = host.getViewTreeObserver();
        softObserver.addOnPreDrawListener(softRunner);
        softArmed = true;
    }

    /**
     * 位置或长相变了。整块玻璃录在自己的节点里时（outerLive）：记下来，等这一帧开画之前统一处理一次——只挪位置就只改节点属性，
     * 长相变了就重录那一个节点——宿主视图不重录；并让窗口出一帧。否则照旧叫宿主重录。
     */
    private void touch(int what) {
        if (GlassFlags.push && attached && !host.isShown()) {
            // 看不见（自己或者哪个祖先藏起来了）：值已经记下了，不重画、不让窗口出帧（主控裁决第 5 条）。
            // 重新显示的那一帧开画之前叫宿主重画一次——祖先重新显示时，系统并不会让没打过标记的后代重录。
            hiddenPending = true;
            armSoft();
            return;
        }
        if (!GlassFlags.props || !outerLive || !attached) {
            redraw();
            return;
        }
        if (hostWillRecord()) return;          // 宿主这一帧反正要重录：那一遍把位置、长相都办了，不用再走一遍软的
        if (what == SOFT_MOVE) {
            // 取了底图的玻璃挪了：底图要留在原地，反正得让宿主重画去重录底图——当场核对、当场叫（和改之前的设置方法一样），
            // 不要等到开画之前再绕一圈；标签栏在自己的“安静”窗口里设位置，这样它留着的副本层也不会被误作废
            positionCheck(false);
            if (asked) return;
        }
        soft |= what;
        armSoft();
        kick();
    }

    private void disarmSoft() {
        if (!softArmed) return;
        softArmed = false;
        if (softObserver != null && softObserver.isAlive()) softObserver.removeOnPreDrawListener(softRunner);
        softObserver = null;
    }

    /**
     * 让窗口出一帧，但不给宿主打“要重录”的标记（Compose 改图层属性时走的也是这条路）：
     * 祖先们只是知道“下面有东西变了”，没有哪个视图因此重录；渲染线程同步时自己会看到这块玻璃的节点变了。
     */
    private void kick() {
        GlassFlags.count(GlassFlags.SOFT);
        final ViewParent p = host.getParent();
        if (p != null && host.isAttachedToWindow()) p.onDescendantInvalidated(host, host);
        else host.invalidate();
    }

    private void applySoft() {
        final int what = soft;
        soft = 0;
        if (what == 0 || !attached) return;
        if (hostWillRecord()) return;        // 宿主这一帧要重录：整块节点跟着重录，这里不用先录一遍
        if (!outerLive || !GlassFlags.props || outer == null || w <= 0f || h <= 0f || sx == 0f || sy == 0f) {
            redraw();
            return;
        }
        final boolean was = lastGlass;
        if ((what & SOFT_LOOK) != 0) {
            softPass = true;
            try {
                recordOuter();
            } finally {
                softPass = false;
            }
        } else {
            syncLocal();
            placeOuter();                    // 位移缩放只是节点的属性，宿主不用重录
            positionCheck(false);            // 取了底图的玻璃：背后的画面要留在原地，相对位置变了就让宿主重画一次去重录底图（改之前也是）
            cacheModes();                    // 摆法变了：留着的那两张图还能不能照贴
        }
        if (lastGlass != was) redraw();      // 画法换了（玻璃 ↔ 色块）：宿主可能跟着要换别的画法
    }

    float x() {
        return x;
    }

    float y() {
        return y;
    }

    float width() {
        return w;
    }

    float height() {
        return h;
    }

    float resolution() {
        return res;
    }

    /** 效果层四周多录了几个像素（已取整；resolution 不是 1 时是缩小之后的像素）。 */
    int padding() {
        return pad;
    }

    boolean isGlass() {
        return lastGlass;
    }

    // ================================================================= 效果链

    GlassSurface colorControls(float brightness, float contrast, float saturation) {
        if (this.brightness == brightness && this.contrast == contrast && this.saturation == saturation) return this;
        this.brightness = brightness;
        this.contrast = contrast;
        this.saturation = saturation;
        filterDirty = true;
        return restage();
    }

    GlassSurface vibrancy() {
        return colorControls(0f, 1f, GlassMath.VIBRANCY_SATURATION);
    }

    GlassSurface noColorFilter() {
        return colorControls(0f, 1f, 1f);
    }

    GlassSurface blur(float radius) {
        if (radius < 0f) radius = 0f;
        if (blur == radius) return this;
        blur = radius;
        return restage();
    }

    GlassSurface lens(float height, float amount) {
        return lens(height, amount, false, false);
    }

    GlassSurface lens(float height, float amount, boolean depthEffect, boolean chromaticAberration) {
        if (lensHeight == height && lensAmount == amount && depth == depthEffect && dispersion == chromaticAberration) return this;
        lensHeight = height;
        lensAmount = amount;
        depth = depthEffect;
        dispersion = chromaticAberration;
        return reeffect();
    }

    GlassSurface mask(int kind, int tintArgb, float intensity) {
        if (mask == kind && maskTint == tintArgb && maskIntensity == intensity) return this;
        mask = kind;
        maskTint = tintArgb;
        maskIntensity = intensity;
        return reeffect();
    }

    GlassSurface tail(RuntimeShader shader, String inputName, Uniforms uniforms) {
        tail = shader;
        tailInput = inputName;
        tailUniforms = uniforms;
        return reeffect();
    }

    GlassSurface tailChanged() {
        return reeffect();
    }

    /**
     * 只换了 tail 那段着色器的 uniform（回调依赖的数变了；着色器、输入名、玻璃大小和别的效果参数都没变）——每帧都在变的那种
     * （融合水珠的形状、位置）用它代替 tailChanged()。GlassFlags.softTail 开着时：前面的调色 / 模糊 / 折射效果对象照旧用，
     * 只重跑一遍 uniform 回调、重建最后那一节，挂回效果节点；宿主视图不重录，只让窗口出一帧（和挪位置的软更新同一条路）。
     * 返回 true = 这样软着办了，调用处**不用再 invalidate()**（自己别的东西变了另说）；
     * 返回 false = 现在办不了（开关关着、效果还没建过或别的参数也脏了、这一帧画的是退路色块、有别的玻璃拿我的导出当底图……），
     * 已经照 tailChanged() 办了（宿主会重画），调用处照旧。
     *   if (!glass.tailUniformsChanged()) invalidate();   // 融合水珠每帧这么写；GlassBlob 现在是 tailChanged() + invalidate()
     */
    boolean tailUniformsChanged() {
        if (!GlassFlags.softTail || tail == null || !tailBuilt || effectDirty || stageDirty || !attached || !accepted || !lastGlass
                || !host.isShown() || (export != null && !export.clients.isEmpty())) {
            reeffect();
            return false;
        }
        if (tailUniforms != null) tailUniforms.set(tail, this);
        effect.setRenderEffect(chain(beforeTail, RenderEffect.createRuntimeShaderEffect(tail, tailInput)));
        churn = true;                       // 和整条重建一样算“效果在变”：连着变时成品层先不当缓存用（见 noteChurn）
        if (kept != null) {
            noteChurn();
            cacheModes();
        }
        GlassFlags.count(GlassFlags.TAIL);
        kick();
        return true;
    }

    /**
     * 效果层按几分之一的分辨率算：1（默认）= 原样，和原版一样；0.5 = 长宽各一半，模糊和着色器要算的像素只剩四分之一。
     * 给“模糊很重的整宽大块玻璃”（面板、输入条这类 8dp 以上的模糊）在真机上量出来不够快时用——里面本来就是糊的，缩一半看不出来；
     * 模糊很小、要看清折射细节的小件（按钮 2dp）别用，会发虚。原版没有这一档（04 第 5.2 节第 13 条、片段 5）。
     */
    GlassSurface resolution(float k) {
        k = Math.max(0.1f, Math.min(1f, k));
        if (res == k) return this;
        res = k;
        return restage();
    }

    private GlassSurface restage() {
        stageDirty = true;
        return reeffect();
    }

    private GlassSurface reeffect() {
        effectDirty = true;
        host.invalidate();
        return this;
    }

    // ================================================================= 表面

    GlassSurface surface(int argb) {
        if (surface == argb) return this;
        surface = argb;
        host.invalidate();
        return this;
    }

    GlassSurface tint(int argb) {
        if (tint == argb) return this;
        tint = argb;
        host.invalidate();
        return this;
    }

    GlassSurface fallback(int argb) {
        if (fallback == argb) return this;
        fallback = argb;
        host.invalidate();
        return this;
    }

    GlassSurface skipBackdrop(boolean yes) {
        if (skip == yes) return this;
        skip = yes;
        host.invalidate();
        return this;
    }

    GlassSurface onBehind(Painter p) {
        if (behind == p) return this;
        behind = p;
        host.invalidate();
        return this;
    }

    GlassSurface onSurface(Painter p) {
        if (surfacePainter == p) return this;
        surfacePainter = p;
        host.invalidate();
        return this;
    }

    GlassSurface onContent(Painter p) {
        if (content == p) return this;
        content = p;
        host.invalidate();
        return this;
    }

    GlassSurface onFront(Painter p) {
        if (front == p) return this;
        front = p;
        host.invalidate();
        return this;
    }

    /** 画不了玻璃的那几帧（总开关关了、软件画布、来源给不出画面、遮罩着色器编不过）替你调；画成了玻璃、或者表面不透明时不调。 */
    GlassSurface onFallback(Painter p) {
        if (fallbackPainter == p) return this;
        fallbackPainter = p;
        host.invalidate();
        return this;
    }

    // ================================================================= 亮边、阴影

    GlassSurface highlight(int style) {
        if (hlStyle == style) return this;
        hlStyle = style;
        return look();
    }

    GlassSurface highlight(int style, float width, float blurRadius) {
        if (hlStyle == style && hlWidth == width && hlBlur == blurRadius) return this;
        hlStyle = style;
        hlWidth = width;
        hlBlur = blurRadius;
        return look();
    }

    GlassSurface highlightAlpha(float alpha) {
        if (hlAlpha == alpha) return this;
        hlAlpha = alpha;
        return look();
    }

    GlassSurface highlightColor(int argb) {
        if (hlColor == argb) return this;
        hlColor = argb;
        return look();
    }

    GlassSurface highlightAngle(float degrees) {
        if (hlAngle == degrees) return this;
        hlAngle = degrees;
        return look();
    }

    GlassSurface highlightFalloff(float falloff) {
        if (hlFalloff == falloff) return this;
        hlFalloff = falloff;
        return look();
    }

    /** 偏移照原版的默认：往下 半径 / 6（shadow/Shadow.kt:16）。 */
    GlassSurface shadow(float radius, int argb) {
        return shadow(radius, 0f, radius / 6f, argb);
    }

    GlassSurface shadow(float radius, float dx, float dy, int argb) {
        if (shOn && shRadius == radius && shDx == dx && shDy == dy && shColor == argb) return this;
        shOn = true;
        shRadius = radius;
        shDx = dx;
        shDy = dy;
        shColor = argb;
        shDirty = true;
        host.invalidate();
        return this;
    }

    GlassSurface shadowAlpha(float alpha) {
        if (shAlpha == alpha) return this;
        shAlpha = alpha;
        return look();
    }

    GlassSurface noShadow() {
        if (!shOn) return this;
        shOn = false;
        host.invalidate();
        return this;
    }

    /** 偏移和颜色照原版的默认：往下一个半径、黑 15%（shadow/InnerShadow.kt:18-20）。 */
    GlassSurface innerShadow(float radius) {
        return innerShadow(radius, 0f, radius, 0x26000000);
    }

    GlassSurface innerShadow(float radius, float dx, float dy, int argb) {
        if (inOn && inRadius == radius && inDx == dx && inDy == dy && inColor == argb) return this;
        inOn = true;
        inRadius = radius;
        inDx = dx;
        inDy = dy;
        inColor = argb;
        inDirty = true;
        host.invalidate();
        return this;
    }

    GlassSurface innerShadowAlpha(float alpha) {
        if (inAlpha == alpha) return this;
        inAlpha = alpha;
        return look();
    }

    GlassSurface noInnerShadow() {
        if (!inOn) return this;
        inOn = false;
        host.invalidate();
        return this;
    }

    GlassSurface plain() {
        return highlight(NONE).noShadow().noInnerShadow();
    }

    // ================================================================= 矩阵

    private void syncLocal() {
        if (shapeDirty) {
            shapeDirty = false;
            shapeGen++;
            float max = Math.min(w, h) / 2f;
            for (int i = 0; i < 4; i++) {
                float r = rect ? 0f : GlassMath.cornerRadius(want[i], w, h);
                corners[i] = Math.min(r, max);
            }
            final boolean uniform = corners[0] == corners[1] && corners[1] == corners[2] && corners[2] == corners[3];
            // 轮廓交给 GlassShape：矩形、正圆（正方形且圆角顶到头）还是连续曲率，照原版形状库的判断
            if (rect) {
                shape.rewind();
                shape.addRect(0f, 0f, w, h, Path.Direction.CW);
                kind = GlassShape.RECT;
            } else if (uniform) {
                kind = GlassShape.rounded(shape, w, h, corners[0]);
            } else {
                kind = GlassShape.rounded(shape, w, h, corners[0], corners[1], corners[2], corners[3]);
            }
        }
        if (localDirty) {
            localDirty = false;
            plainMove = sx == 1f && sy == 1f;
            local.reset();
            if (!plainMove) local.setScale(sx, sy, Float.isNaN(px) ? w / 2f : px, Float.isNaN(py) ? h / 2f : py);
            local.postTranslate(x + tx, y + ty);
            if (!local.invert(localInv)) localInv.reset();
        }
    }

    private void syncScreen() {
        syncLocal();
        if (!screenStale) return;
        screenStale = false;
        toScreen.reset();
        host.transformMatrixToGlobal(toScreen);          // 宿主自己的坐标 → 屏幕：平移、缩放、旋转、祖先的滚动都在里面
        int scrollX = host.getScrollX(), scrollY = host.getScrollY();
        if (scrollX != 0 || scrollY != 0) toScreen.preTranslate(-scrollX, -scrollY);
        toScreen.preConcat(local);
        if (!toScreen.invert(fromScreen)) fromScreen.reset();
    }

    /**
     * 这块玻璃的轮廓（玻璃自己的坐标，左上角在原点）：钩子里要贴着边描一圈、或者按同一个形状再填一块时用它，就和玻璃的边严丝合缝。
     * 返回的是内部对象，别改；尺寸和圆角不变它就不变。
     */
    Path outline() {
        syncLocal();
        return shape;
    }

    /** 宿主视图的画图坐标 → 这块玻璃自己的坐标。返回的是内部对象，别改、别留着。 */
    Matrix hostToGlass() {
        syncLocal();
        return localInv;
    }

    /** 屏幕坐标 → 这块玻璃自己的坐标（每帧现算，祖先滚到哪就是哪）。返回的是内部对象。 */
    Matrix screenToGlass() {
        syncScreen();
        return fromScreen;
    }

    /** 这块玻璃自己的坐标 → 屏幕坐标。返回的是内部对象。 */
    Matrix glassToScreen() {
        syncScreen();
        return toScreen;
    }

    /** 把一张矩阵的六个数写进 out（来源写自己的 stamp 时用）；写不下就不写。 */
    static int put(Matrix m, float[] out, int at) {
        if (at + 6 > out.length) return at;
        m.getValues(M9);
        out[at++] = M9[Matrix.MSCALE_X];
        out[at++] = M9[Matrix.MSKEW_X];
        out[at++] = M9[Matrix.MTRANS_X];
        out[at++] = M9[Matrix.MSKEW_Y];
        out[at++] = M9[Matrix.MSCALE_Y];
        out[at++] = M9[Matrix.MTRANS_Y];
        return at;
    }

    // ================================================================= 每帧开画之前（来源统一来问）

    /**
     * 来源的 pre-draw 监听里调：位置变了没有？变了就让宿主重画。不录任何东西。
     * rec 里记的是“上一次去录的时候”的那些数（录成了没有另记在 recOk）：没录成也记着，这样只有来源那边真的变了才再试，
     * 不会每一帧都空转着要求重画。asked = 已经要求过重画、还没轮到画：这期间不重复要求。
     */
    void preDraw() {
        preLen = -1;
        if (!attached || !accepted || !ENABLED || held || w <= 0f || h <= 0f || hidden() || !host.isShown()) return;
        screenStale = true;
        final boolean far = farAway();
        if (far != culled) {
            culled = far;
            asked = true;
            host.invalidate();          // 换一种画法：出去了就把效果节点从画面里摘掉，回来了再挂上
        }
        if (culled) return;             // 在窗口外面老远：不比位置、不重画、不重录
        preLen = stamp(pre);
        if (!same(pre, preLen, rec, recLen)) {
            if (!asked) {
                asked = true;
                host.invalidate();
            }
        } else if (GlassScene.RERECORD && recOk && lastGlass) {
            // 兜底开关：不指望系统自己发现“后面变了”，每帧把那两三条指令重录一遍
            recOk = record();
        }
    }

    /**
     * 整块玻璃是不是在窗口外面老远（长页面里滚出去了）。按屏幕坐标比：玻璃的四个角映到屏幕上的外接框，和窗口的框各自外扩一圈之后不相交。
     * 只看窗口，不看中间哪一层容器的裁剪（被小滚动框裁掉、但还在窗口范围里的玻璃照常画）。
     */
    private boolean farAway() {
        final View root = host.getRootView();
        final int rw = root.getWidth(), rh = root.getHeight();
        if (rw <= 0 || rh <= 0) return false;
        syncScreen();
        BOX.set(0f, 0f, w, h);
        toScreen.mapRect(BOX);
        root.getLocationOnScreen(AT);
        final float m = Math.max(rw, rh) * (GlassFlags.cull && !culled ? CULL_MARGIN_OUT : CULL_MARGIN);
        return BOX.right < AT[0] - m || BOX.bottom < AT[1] - m || BOX.left > AT[0] + rw + m || BOX.top > AT[1] + rh + m;
    }

    /**
     * GlassFlags.push 开着时代替 preDraw：不是每帧都调，有人通知“可能挪了”（滚动、排版、位移缩放）才调。
     * 返回这块玻璃相对来源是不是变了；变了就叫宿主重画一次（和改之前一样由宿主在“画”的阶段重录底图——那时祖先的滚动位置才是这一帧的）。
     *
     * 惯性滚动：滚动位置是在画的阶段才往前走的，所以“开画之前量到的”永远是上一帧的终点。改之前靠追帧（对不上就自己要求下一帧）；
     * 现在：上一次画的时候发现位置和录的不一样（movingAtDraw），下一次**滚动通知**来了就再重画一次，直到画的时候不再变。
     * 滚动通知只在真有视图滚了之后才有，所以这里从不自己要求出帧，也不会空转。
     */
    boolean positionCheck(boolean scrolled) {
        if (!attached || !accepted || !ENABLED || held || w <= 0f || h <= 0f || hidden() || !host.isShown()) return false;
        screenStale = true;
        final boolean far = farAway();
        if (far != culled) {
            culled = far;
            asked = true;
            redraw();                   // 换一种画法：出去了把效果节点从画面里摘掉，回来了再挂上
            return true;
        }
        if (culled) return false;
        cacheModes();                   // 有人说“可能挪了”（祖先在做位移缩放动画之类）：留着的图还能不能照贴，跟着核对一次
        final int n = stamp(tmp);
        final boolean changed = !same(tmp, n, rec, recLen);
        if (!changed && !(scrolled && movingAtDraw)) return false;
        if (!asked) {
            asked = true;
            redraw();
        }
        return changed;
    }

    /** 现在是不是因为在窗口外面老远而没画成玻璃（来源那边据此决定要不要留着“开画之前看一眼”的监听）。 */
    boolean away() {
        return attached && culled;
    }

    /** 宿主视图自己的位移 / 缩放 / 旋转属性变了（GlassView 替你调）：接下来几帧核对位置。 */
    void hostMoved() {
        screenStale = true;
        if (GlassFlags.push && attached && accepted && source != null) source.nudge();
    }

    /** 来源的内容或位置换了：重录、重画。 */
    void sourceChanged() {
        recLen = -1;
        asked = false;
        screenStale = true;
        host.invalidate();
    }

    private int stamp(float[] out) {
        int n = source.stamp(this, out, 0);
        if (n + 4 <= out.length) {
            out[n++] = pad;
            out[n++] = w;
            out[n++] = h;
            out[n++] = res;
        }
        return n;
    }

    private static boolean same(float[] a, int an, float[] b, int bn) {
        if (an != bn || an < 0) return false;
        for (int i = 0; i < an; i++) if (a[i] != b[i]) return false;
        return true;
    }

    private int copy(float[] from, int n) {
        System.arraycopy(from, 0, rec, 0, n);
        return n;
    }

    // ================================================================= 画

    /**
     * 没有内容要夹在中间的玻璃，一句画完。
     * 硬件画布上（GlassFlags.props）：整块录进它自己的节点，位移缩放是节点的属性，宿主里只留一条引用——之后只挪位置、
     * 只改亮边角度这一类，不用宿主重录。录进去的指令、套的矩阵和直接往宿主画布上画是同一套。
     */
    void draw(Canvas c) {
        if (w <= 0f || h <= 0f || sx == 0f || sy == 0f) {
            outerLive = false;
            return;
        }
        if (GlassFlags.props && c.isHardwareAccelerated()) {
            recordOuter();
            c.drawRenderNode(outer);
            outerLive = true;
            soft = 0;                      // 记着没办的都在这一遍里办了
            return;
        }
        if (GlassFlags.oneClip) {
            close(c, open(c));
        } else {
            drawBack(c);
            drawFront(c);
        }
    }

    /**
     * 新入口（一块玻璃只开一次形状裁剪）：外阴影 → 套上玻璃的变换、裁进形状 → 底图、着色、表面色、onSurface、onContent。
     * 返回存档号。之后往 canvas(c) 给的那张画布上画内容（坐标是玻璃自己的，已经裁好；自己 save 的要自己 restore），画完调 close(c, 存档号)。
     * 要画宿主坐标的东西（子视图）：open 之后 Canvas k = canvas(c); int n = beginChildren(k); …; k.restoreToCount(n)。
     * 和 drawBack + beginContent + drawFront 画出来一样：每一笔受到的是同一条路径、同一个矩阵的裁剪，只是不反复“存档、裁、收”。
     */
    int open(Canvas c) {
        outerLive = false;
        final int save = c.save();
        syncLocal();
        if (plainMove) c.translate(x + tx, y + ty);
        else c.concat(local);
        if (w <= 0f || h <= 0f || sx == 0f || sy == 0f) {
            clip(c);                       // 和原来的 beginContent 一样：没有大小的玻璃，内容被裁光
            return save;
        }
        screenStale = true;
        asked = false;
        paintBack(c, c.isHardwareAccelerated(), true);
        return save;
    }

    // ---- GlassView 的 GlassFlags.panelLayer：不取底图的卡片整块进一张层 ----

    private RenderNode hlCard;
    private boolean hlCardPlus;
    private int cardBase, cardKids;

    /**
     * 能不能走 openCard / closeCard：画在硬件加速的录制画布上、oneClip 开着、body 关着、不取底图、没有内阴影
     * （亮边要挪到层外面画，内阴影本来在亮边上面，挪了次序就反了）、有大小；GlassFlags.highlight（亮边留在自己层里的另一种画法，
     * 要作者点头）开着时也不走，免得进层的卡片和别的玻璃亮边画法不一样。
     */
    boolean cardable(Canvas c) {
        return c instanceof RecordingCanvas && c.isHardwareAccelerated() && GlassFlags.oneClip && !GlassFlags.body && !GlassFlags.highlight && source == null
                && !(inOn && inAlpha > 0f && (inColor >>> 24) != 0) && w > 0f && h > 0f && sx != 0f && sy != 0f;
    }

    /**
     * 卡片版的 open（性能/06 修法 1）：外阴影直接画在 c 上；玻璃体（色块 / 表面色、onContent、孩子、onFront）录进 node 这一张
     * 宿主那么大的层，**形状裁剪在层里面**——层里的坐标不随滚动变，裁剪蒙版只在层重渲时画，滚动时一张都不用；
     * 亮边（相加混合）不能进这张层（画进透明的层再贴上去，轮廓那一圈会和直接画差几十级，实测），
     * 它在 closeCard 里按形状预先裁好放进自己的层，层用“相加”贴回去：形状里面逐位相同，轮廓那一圈 ±1 级。
     * 返回孩子画到哪：层的录制画布，已经裁进形状、坐标换回宿主的。先用 cardable 问过再调。
     */
    Canvas openCard(Canvas c, RenderNode node, int hostW, int hostH) {
        outerLive = false;
        inBody = false;
        syncLocal();
        screenStale = true;
        asked = false;
        final int n = c.save();
        if (plainMove) c.translate(x + tx, y + ty);
        else c.concat(local);
        drawShadow(c, true);
        c.restoreToCount(n);
        node.setPosition(0, 0, hostW, hostH);
        final RecordingCanvas rc = node.beginRecording(hostW, hostH);
        cardBase = rc.save();
        if (plainMove) rc.translate(x + tx, y + ty);
        else rc.concat(local);
        clip(rc);
        final boolean glass = ENABLED && !culled && !held && !hidden() && prepare();
        paintBody(rc, glass, true);
        if (content != null) {
            final int m = rc.save();
            content.paint(rc, this);
            rc.restoreToCount(m);
        }
        lastGlass = glass;
        if (export != null) recordExport(glass);
        cardKids = rc.save();
        if (plainMove) rc.translate(-(x + tx), -(y + ty));
        else rc.concat(localInv);
        return rc;
    }

    /** 卡片版的 close：onFront 进层、收层、贴层；亮边在自己的“相加”层里贴在上面。k 是 openCard 返回的那张。 */
    void closeCard(Canvas c, RenderNode node, Canvas k) {
        k.restoreToCount(cardKids);
        if (front != null) {
            final int n = k.save();
            front.paint(k, this);
            k.restoreToCount(n);
        }
        int base = 0, alpha = 0;
        if (hlStyle != NONE && hlWidth > 0f && hlAlpha > 0f) {
            base = hlColor != 0 ? hlColor : hlStyle == DEFAULT ? 0x80FFFFFF : 0x61FFFFFF;
            alpha = Math.round((base >>> 24) * Math.min(1f, hlAlpha));
        }
        if (alpha > 0 && hlStyle == AMBIENT) strokeHighlight(k, true, base, alpha, null, false);   // 普通叠加：留在层里，次序不变
        k.restoreToCount(cardBase);
        node.endRecording();
        c.drawRenderNode(node);
        if (alpha > 0 && hlStyle != AMBIENT) {
            if (hlCard == null) hlCard = new RenderNode("stardust-glass-card-highlight");
            if (!hlCardPlus) {
                hlCardPlus = true;
                hlCard.setUseCompositingLayer(true, PLUS);
            }
            // 层只开玻璃形状的外接框那么大（亮边裁在形状里，出不去）：只平移时按整像素对齐框住形状，层里的小数位移和原来一样，
            // 像素逐位不变；带缩放 / 旋转的少见情况照旧开宿主那么大
            int l = 0, t = 0, hw = Math.max(1, node.getWidth()), hh = Math.max(1, node.getHeight());
            if (plainMove) {
                l = (int) Math.floor(x + tx);
                t = (int) Math.floor(y + ty);
                hw = Math.max(1, (int) Math.ceil(x + tx + w) - l);
                hh = Math.max(1, (int) Math.ceil(y + ty + h) - t);
            }
            hlCard.setPosition(l, t, l + hw, t + hh);
            final RecordingCanvas rc = hlCard.beginRecording(hw, hh);
            try {
                if (plainMove) rc.translate(x + tx - l, y + ty - t);
                else rc.concat(local);
                clip(rc);
                strokeHighlight(rc, true, base, alpha, null, false);
            } finally {
                hlCard.endRecording();
            }
            c.drawRenderNode(hlCard);
        }
    }

    /** 卡片不再进层（滚远了、开始缩放、离开窗口）：亮边那张层的显示列表放掉。 */
    void releaseCard() {
        if (hlCard != null) hlCard.discardDisplayList();
    }

    /** open 的另一半：onFront → 亮边 → 内阴影（都还在 open 开的那一次裁剪里），然后收。 */
    void close(Canvas c, int save) {
        if (w > 0f && h > 0f && sx != 0f && sy != 0f) paintFront(c, c.isHardwareAccelerated(), true);
        c.restoreToCount(save);
    }

    /** open 之后、画子视图之前：坐标换回宿主的，裁剪留着。用 c.restoreToCount(返回值) 收尾。 */
    int beginChildren(Canvas c) {
        final int save = c.save();
        if (plainMove) c.translate(-(x + tx), -(y + ty));
        else c.concat(localInv);
        return save;
    }

    /** 孩子之前：外阴影 → 裁进形状［onBehind → 底图经效果链 → 着色 → 表面色 → onSurface → onContent］。 */
    void drawBack(Canvas c) {
        outerLive = false;
        if (w <= 0f || h <= 0f || sx == 0f || sy == 0f) return;
        final boolean hw = c.isHardwareAccelerated();
        syncLocal();
        screenStale = true;
        asked = false;
        final int save = c.save();
        if (plainMove) c.translate(x + tx, y + ty);
        else c.concat(local);
        paintBack(c, hw, false);
        c.restoreToCount(save);
    }

    /** 孩子之后：onFront（裁进形状）→ 亮边 → 内阴影。 */
    void drawFront(Canvas c) {
        if (w <= 0f || h <= 0f || sx == 0f || sy == 0f) return;
        final boolean hw = c.isHardwareAccelerated();
        syncLocal();
        final int save = c.save();
        if (plainMove) c.translate(x + tx, y + ty);
        else c.concat(local);
        paintFront(c, hw, false);
        c.restoreToCount(save);
    }

    /**
     * 变换已经套好：外阴影 → 存档、裁进形状 → 主体 → onContent。once = 那次裁剪留着不收（后面的 front、亮边、内阴影接着用）；
     * 不是 once 时由调用的人 restoreToCount 一并收掉（和改之前一样）。
     */
    private void paintBack(Canvas c, boolean hw, boolean once) {
        drawShadow(c, hw);
        // GlassFlags.body（默认关，裁决第 3 条）：玻璃体不直接画在 c 上，画进它自己那一层；那一层在 paintFront 里按形状裁着贴回 c
        inBody = once && hw && GlassFlags.body;
        final Canvas k;
        if (inBody) {
            k = beginBody();
        } else {
            k = c;
            c.save();
            clip(c);
        }
        final boolean glass = hw && ENABLED && !culled && !held && !hidden() && prepare();
        paintBody(k, glass, hw);
        if (content != null) {
            if (once) {
                final int n = k.save();
                content.paint(k, this);
                k.restoreToCount(n);
            } else {
                content.paint(k, this);
            }
        }
        lastGlass = glass;
        if (export != null && hw) recordExport(glass);
    }

    private void paintFront(Canvas c, boolean hw, boolean once) {
        final Canvas k = bodyCanvas != null ? bodyCanvas : c;
        if (front != null) {
            final int n = k.save();
            if (!once) clip(k);
            front.paint(k, this);
            k.restoreToCount(n);
        }
        if (bodyCanvas != null) {
            // 玻璃体那一层录完了：在这一次形状裁剪里贴回去，亮边、内阴影接着用同一次裁剪（存档由调用的人一并收掉）
            bodyCanvas = null;
            body.endRecording();
            c.save();
            clip(c);
            c.drawRenderNode(body);
        }
        drawHighlight(c, hw, !once);
        if (hw) drawInnerShadow(c, !once);
    }

    /**
     * GlassFlags.body：开始录玻璃体那一层（原版 DrawBackdropModifier.kt:254-258 那个按形状裁剪的离屏层）。
     * 大小 = 玻璃的外接框，坐标是玻璃自己的；里面不裁形状，形状在贴回去的那一步裁一次。
     */
    private Canvas beginBody() {
        if (body == null) {
            body = new RenderNode("stardust-glass-body");
            body.setUseCompositingLayer(true, null);
        }
        if (bodyCanvas != null) body.endRecording();        // 上一次 open 之后没等到 close（中间抛了异常）：先收掉
        final int nw = Math.max(1, (int) Math.ceil(w)), nh = Math.max(1, (int) Math.ceil(h));
        body.setPosition(0, 0, nw, nh);
        bodyCanvas = body.beginRecording(nw, nh);
        return bodyCanvas;
    }

    /**
     * open 之后、close 之前：夹在中间的内容该往哪张画布上画。平时就是 c 自己；GlassFlags.body 开着时是玻璃体那一层的画布
     * （内容要和底图、表面色在同一层里，一起被形状裁一次）。beginChildren 也要用它返回的这一张。
     */
    Canvas canvas(Canvas c) {
        return bodyCanvas != null ? bodyCanvas : c;
    }

    // ---- 整块玻璃自己的节点（GlassFlags.props）----

    /** 位移、缩放、支点设在节点上：系统拼出来的矩阵 = 平移(x + tx, y + ty) × 以支点缩放，和 local 是同一张。 */
    private void placeOuter() {
        outer.setPosition(0, 0, Math.max(1, (int) Math.ceil(w)), Math.max(1, (int) Math.ceil(h)));
        outer.setPivotX(Float.isNaN(px) ? w / 2f : px);
        outer.setPivotY(Float.isNaN(py) ? h / 2f : py);
        outer.setScaleX(sx);
        outer.setScaleY(sy);
        outer.setTranslationX(x + tx);
        outer.setTranslationY(y + ty);
    }

    private void recordOuter() {
        if (outer == null) {
            outer = new RenderNode("stardust-glass-outer");
            outer.setClipToBounds(false);        // 外阴影画在形状外面；这个节点不开离屏层，只是一段指令
        }
        syncLocal();
        screenStale = true;
        asked = false;
        placeOuter();
        GlassFlags.count(GlassFlags.OUTER);
        final boolean once = GlassFlags.oneClip;
        RecordingCanvas rc = outer.beginRecording();
        try {
            final int save = rc.save();
            paintBack(rc, true, once);
            if (!once) rc.restoreToCount(save);
            paintFront(rc, true, once);
            rc.restoreToCount(save);
        } finally {
            outer.endRecording();
        }
    }

    int beginContent(Canvas c) {
        outerLive = false;
        syncLocal();
        final int save = c.save();
        if (plainMove) c.translate(x + tx, y + ty);
        else c.concat(local);
        clip(c);
        return save;
    }

    int beginClip(Canvas c) {
        outerLive = false;
        syncLocal();
        final int save = c.save();
        if (plainMove) {
            c.translate(x + tx, y + ty);
            clip(c);
            c.translate(-(x + tx), -(y + ty));
        } else {
            c.concat(local);
            clip(c);
            c.concat(localInv);
        }
        return save;
    }

    private void clip(Canvas c) {
        if (kind == GlassShape.RECT) c.clipRect(0f, 0f, w, h);
        else c.clipPath(shape);
    }

    /** 沿轮廓画一笔（阴影、亮边、内阴影都走这里）。正圆和矩形用系统现成的画法，连续曲率的画那条路径。 */
    private void drawShape(Canvas c, Paint p) {
        if (kind == GlassShape.RECT) c.drawRect(0f, 0f, w, h, p);
        else if (kind == GlassShape.ROUND) c.drawRoundRect(0f, 0f, w, h, corners[0], corners[0], p);
        else c.drawPath(shape, p);
    }

    /** 表面完全不透明（或者明说了不取）：底图反正看不见，不录、不建效果。 */
    private boolean hidden() {
        return skip || (surface >>> 24) == 0xFF;
    }

    private void fill(Canvas c, int argb) {
        FILL.setColor(argb);
        c.drawRect(0f, 0f, w, h, FILL);
    }

    private int fallbackColor() {
        if (fallback != 0) return fallback;
        int base = (surface >>> 24) != 0 ? surface : Ui.surface;
        return (base & 0x00FFFFFF) | 0xDB000000;
    }

    /**
     * 裁剪里面、内容之前的那几层。画进屏幕和画进“导出”的那一份用同一段。
     * 次序照原版 LiquidButton.kt:91-98：底图 → 着色（先只换色相，再铺 75%）→ 表面色。
     * 画不了玻璃时：色块代替“底图 + 表面色”垫在最下面（明说不要色块的，表面色照常铺），然后 onFallback，着色照铺。
     */
    private void paintBody(Canvas c, boolean glass, boolean cached) {
        if (behind != null) behind.paint(c, this);
        boolean block = false;
        if (glass) {
            // 画效果节点本身（改之前），或者画“留着效果结果的那张图”（GlassFlags.effectCache）：后者在效果节点的坐标里往里收 pad − 1，
            // 所以摆的位置从 −pad 变成 −1，别的一样
            // 效果节点上没挂任何效果时（不调色、不模糊、不折射）它只是一段指令，没有“结果”可留，照旧直接画
            final boolean keep = cached && GlassFlags.effectCache && effectOn;
            // 留边是 0（只有遮罩 / 自定义着色器 / 调色）的玻璃要进成品层时：效果节点不再按自己的边界裁，边界外那一行才进得了成品层；
            // 节点原来自己裁的那一刀（同一个矩形、同样不抗锯齿）改由每个画它的地方补上，画出来不变
            final boolean loose = GlassFlags.effectCache && effectOn && pad == 0;
            if (loose != effectLoose) {
                effectLoose = loose;
                effect.setClipToBounds(!loose);
            }
            final RenderNode node = keep ? kept() : effect;
            final int o = keep ? KEPT_EDGE : pad;
            if (keep) {
                noteChurn();
                cacheModes();
            }
            if (res != 1f || loose) {
                c.save();
                if (res != 1f) c.scale(1f / res, 1f / res);
                if (o != 0) c.translate(-o, -o);
                if (loose) c.clipRect(o, o, o + nodeW(), o + nodeH());
                c.drawRenderNode(node);
                c.restore();
            } else if (o != 0) {
                c.translate(-o, -o);
                c.drawRenderNode(node);
                c.translate(o, o);
            } else {
                c.drawRenderNode(node);
            }
        } else if (!hidden()) {
            block = fallback == 0 || (fallback >>> 24) != 0;
            if (block) fill(c, fallbackColor());
            if (fallbackPainter != null) fallbackPainter.paint(c, this);
        }
        if ((tint >>> 24) != 0) {
            // 原版着色款按钮：drawRect(tint, blendMode = Hue)，再 drawRect(tint.copy(alpha = 0.75f))——第二层的透明度就是 0.75，不乘 tint 自己的
            HUE.setColor(tint);
            c.drawRect(0f, 0f, w, h, HUE);
            FILL.setColor(tint);
            FILL.setAlpha(TINT_ALPHA);
            c.drawRect(0f, 0f, w, h, FILL);
        }
        if (!block && (surface >>> 24) != 0) fill(c, surface);
        if (surfacePainter != null) surfacePainter.paint(c, this);
    }

    // ---- 底图：录、建效果 ----

    /**
     * 留着“加完效果的底图”的那一层（GlassFlags.effectCache；原版每块玻璃外面本来就有一层留着结果，DrawBackdropModifier.kt:254-258）。
     * 这台手机上系统不替带效果的节点留结果：只要这块屏幕被重画，调色 → 模糊 → 折射就整条重算（开工卡/液态玻璃/性能/00 结论 1）。
     * 所以外面再套一个不带效果的离屏层，里面只有一句“画效果节点”：效果节点没变，这一层就不重渲，整窗重画时只是贴它。
     * 背后的画面变了、效果对象换了，损伤由系统自己传上来，这里不用管；只有大小、留边变了才重录这一句。
     * 大小 = 玻璃的外接框四周各多 1 像素（主控裁决；留边是 0 的玻璃也一样）：玻璃落在小数像素上时，边上那一列取样要用到边界外一行的
     * 真邻居——直接画效果节点时系统算出来的结果本来就带着这一行，成品层也得带着，两边才逐像素一样。
     * 轮廓的裁剪不在这一层里，还在贴上屏的那一步做，所以轮廓那一圈也不变。
     * 宿主的显示列表里永远是“画这个节点”；它当不当缓存用是节点自己的属性（见 cacheModes），切换不用宿主重录。
     */
    private RenderNode kept() {
        if (kept == null) {
            kept = new RenderNode("stardust-glass-kept");
            kept.setClipToBounds(false);
            keptLayer = false;
        }
        final int kw = nodeW() - (pad - KEPT_EDGE) * 2, kh = nodeH() - (pad - KEPT_EDGE) * 2;
        if (kw != keptW || kh != keptH || pad != keptPad || !kept.hasDisplayList()) {
            keptW = kw;
            keptH = kh;
            keptPad = pad;
            GlassFlags.count(GlassFlags.KEPT);
            kept.setPosition(0, 0, kw, kh);
            RecordingCanvas rc = kept.beginRecording(kw, kh);
            try {
                if (pad != KEPT_EDGE) rc.translate(KEPT_EDGE - pad, KEPT_EDGE - pad);      // 整数像素：效果结果 1:1 拷进来
                rc.drawRenderNode(effect);
            } finally {
                kept.endRecording();
            }
        }
        return kept;
    }

    /** 这一遍画的时候底图重录了、或者效果重建了：连着两遍这样，成品层先不当缓存用（每帧都要重渲的层只是多一趟离屏）。 */
    private void noteChurn() {
        if (!churn) return;
        churn = false;
        final long now = SystemClock.uptimeMillis();
        churnRun = now - churnAt <= CHURN_GAP_MS ? churnRun + 1 : 1;
        churnAt = now;
        if (churnRun >= 2) keptBusy = true;
        if (keptBusy && !calmPosted) {
            calmPosted = true;
            host.postDelayed(calm, CALM_MS);
        }
    }

    /** 底图有一阵没变了：成品层重新当缓存用。只改节点属性，不要求出帧——下一次有帧的时候它才渲这一张，画出来和原样画是一样的。 */
    private void onCalm() {
        calmPosted = false;
        if (!attached || !keptBusy) return;
        final long idle = SystemClock.uptimeMillis() - churnAt;
        if (idle < CALM_MS) {
            calmPosted = true;
            host.postDelayed(calm, CALM_MS - idle);
            return;
        }
        keptBusy = false;
        churnRun = 0;
        cacheModes();
    }

    /**
     * 留着的两张图（加完效果的底图、模糊好的内阴影）现在当不当缓存用。两种状态画出来必须逐像素一样，所以只在下面这些摆法下才当缓存：
     *   - 整像素、原大地贴（贴图 = 逐个像素照抄）；或者
     *   - 效果的结果会铺到节点边界外面（模糊、着色器），并且取样够不到“外一行”以外：没有旋转斜切、没有缩小；
     *     落笔处另有一刀按边界的硬裁剪时（留边为 0 的底图、不透明的内阴影）像素中心都在边界里面，什么摆法都只够到外一行。
     * 别的摆法（正在缩小、旋转；只有调色的效果落在小数像素上）以及底图连着在变的那几帧：节点改成不开离屏层，
     * 原样把里面那个带效果的节点画出去——和没有这一层是同一套指令。切换只是节点属性，宿主不用重录。
     * 画的时候、软更新之后、有人通知“可能挪了”时各核对一次；祖先用视图属性做缩放 / 旋转动画又没调 GlassSurface.motion 的，这里看不到。
     */
    private void cacheModes() {
        if (kept == null && innerKept == null) return;
        float a = 1f, d = 1f, ex = 0f, ey = 0f;
        boolean straight = true;
        syncScreen();
        toScreen.getValues(M9);
        final boolean flat = M9[Matrix.MSKEW_X] == 0f && M9[Matrix.MSKEW_Y] == 0f;
        final float ka = M9[Matrix.MSCALE_X], kd = M9[Matrix.MSCALE_Y], kx = M9[Matrix.MTRANS_X], ky = M9[Matrix.MTRANS_Y];
        if (kept != null) {
            if (inBody) {
                a = d = 1f / res;                    // 画在玻璃体那一层里：原点对着整像素，只有分辨率那一下放大
            } else {
                straight = flat;
                a = ka / res;
                d = kd / res;
                ex = kx;
                ey = ky;
            }
            final boolean spreads = blur > 0f || lensOn() || mask == GlassShaders.MASK || mask == GlassShaders.MASK_UP || tail != null;
            final boolean layer = !keptBusy && exact(straight, a, d, ex, ey, spreads, pad == 0);
            if (layer != keptLayer) {
                keptLayer = layer;
                kept.setUseCompositingLayer(layer, null);
                // 当缓存时按自己的边界裁（和改之前一样；那几种摆法下落笔的像素都在边界里面，裁不裁画出来一样，但损伤区因此只有这一块）；
                // 原样画出去时不能裁——它只是一段指令，里面的效果节点自己管自己
                kept.setClipToBounds(layer);
                if (!layer) GlassFlags.count(GlassFlags.BYPASS);
            }
        }
        if (innerKept != null && innerCached) {
            final boolean layer = exact(flat, ka, kd, kx, ky, true, inAlpha >= 1f);
            if (layer != innerLayer) {
                innerLayer = layer;
                innerMode();
            }
        }
    }

    private static boolean exact(boolean straight, float a, float d, float ex, float ey, boolean spreads, boolean hardClip) {
        if (straight && a == 1f && d == 1f && ex == Math.rint(ex) && ey == Math.rint(ey)) return true;
        if (!spreads) return false;
        if (hardClip) return true;
        return straight && a >= 1f && d >= 1f;
    }

    /**
     * 内阴影那两个节点的属性，按“留着的那张图当不当缓存用”摆：
     *   当：外层是离屏层、透明度在外层；里层透明度 1、不按边界裁（边界外一行要进外层那张图）。
     *   不当：外层只是一段指令；里层和改之前一模一样（自己带透明度、按边界裁）。
     */
    private void innerMode() {
        final float alpha = Math.min(1f, inAlpha);
        innerKept.setUseCompositingLayer(innerLayer, null);
        innerKept.setClipToBounds(innerLayer);          // 当缓存时按边界裁（损伤区只有这一块）；原样画出去时不裁，里层自己管
        innerKept.setAlpha(innerLayer ? alpha : 1f);
        innerNode.setAlpha(innerLayer ? 1f : alpha);
        innerNode.setClipToBounds(!innerLayer);
    }

    /** 该录的录、该建的建；返回 false = 现在画不成玻璃（来源不合格、给不出画面）。 */
    private boolean prepare() {
        if (!attached || !accepted) return false;
        // 要了遮罩而那段着色器编不过：少了遮罩剩下的是一块齐边的模糊，不如不画，整块走退路
        if ((mask == GlassShaders.MASK || mask == GlassShaders.MASK_UP) && !GlassShaders.available(mask)) {
            // 照样记下“这一次是按哪些数去画的”：不记的话，核对位置的人永远觉得“和上次录的不一样”，每核对一次就叫宿主重画一次
            recLen = copy(tmp, stamp(tmp));
            recOk = false;
            preLen = -1;
            return false;
        }
        if (effectDirty) measurePadding();
        int n = stamp(tmp);
        final boolean shifted = !same(tmp, n, rec, recLen);
        churn = false;
        if (shifted || (recOk && !effect.hasDisplayList())) {
            churn = true;
            recOk = record();
            recLen = copy(tmp, n);
            // 画到这儿才发现挪了（没人通知：祖先在用视图属性做动画之类）：接下来几帧开画之前盯着位置，不变了自己停
            if (shifted && GlassFlags.push && source != null) source.nudge();
        }
        if (!softPass) movingAtDraw = shifted;      // 只有宿主真在画的这一遍算数（见 positionCheck）
        if (preLen >= 0) {
            // 开画之前量的和现在量的不一样：祖先正在惯性滚动（滚动位置是在“画”的阶段才更新的），下一帧接着来，直到两次一样。
            // 上限是防万一：真有哪里每帧都对不上，也不至于永远空转
            if (same(pre, preLen, tmp, n)) chase = 0;
            else if (chase++ < 1200) {
                GlassFlags.count(GlassFlags.CHASE);
                host.postInvalidateOnAnimation();
            }
            preLen = -1;
        }
        if (!recOk) return false;        // 来源现在给不出画面（底板还没录过）：先画色块；它那边一变，上面的数就变，自然会再试
        if (effectDirty) {
            churn = true;
            buildEffect();
        }
        return true;
    }

    private int nodeW() {
        return (int) Math.ceil(w * res) + pad * 2;
    }

    private int nodeH() {
        return (int) Math.ceil(h * res) + pad * 2;
    }

    private boolean record() {
        GlassFlags.count(GlassFlags.BACKDROP);
        final int nw = nodeW(), nh = nodeH();
        effect.setPosition(0, 0, nw, nh);
        RecordingCanvas rc = effect.beginRecording(nw, nh);
        boolean ok = false;
        try {
            if (pad != 0) rc.translate(pad, pad);
            if (res != 1f) rc.scale(res, res);
            ok = source.draw(rc, this);
        } catch (RuntimeException e) {
            Log.w("Stardust", "glass: recording the backdrop failed: " + e);
        } finally {
            effect.endRecording();
        }
        return ok;
    }

    private boolean lensOn() {
        return GlassMath.lensActive(lensHeight, lensAmount)
                && GlassShaders.available(dispersion ? GlassShaders.LENS_DISPERSION : GlassShaders.LENS);
    }

    private void measurePadding() {
        boolean hasFilter = !GlassMath.identityControls(brightness, contrast, saturation);
        pad = (int) Math.ceil(GlassMath.padding(hasFilter, blur, true, lensOn(), lensHeight) * res);
    }

    private void buildEffect() {
        effectDirty = false;
        if (stageDirty) {
            stageDirty = false;
            RenderEffect e = null;
            if (!GlassMath.identityControls(brightness, contrast, saturation)) {
                e = RenderEffect.createColorFilterEffect(colorFilter());
            }
            if (blur > 0f) {
                float r = blur * res;
                e = e == null ? RenderEffect.createBlurEffect(r, r, Shader.TileMode.CLAMP)
                        : RenderEffect.createBlurEffect(r, r, e, Shader.TileMode.CLAMP);
            }
            stage = e;
        }
        RenderEffect e = stage;
        if (lensOn()) {
            RuntimeShader s = GlassShaders.obtain(dispersion ? GlassShaders.LENS_DISPERSION : GlassShaders.LENS, mine);
            if (s != null) {
                for (int i = 0; i < 4; i++) scaled[i] = corners[i] * res;
                s.setFloatUniform("size", w * res, h * res);
                s.setFloatUniform("offset", -pad, -pad);
                s.setFloatUniform("cornerRadii", scaled);
                s.setFloatUniform("refractionHeight", lensHeight * res);
                s.setFloatUniform("refractionAmount", -lensAmount * res);
                s.setFloatUniform("depthEffect", depth ? 1f : 0f);
                if (dispersion) s.setFloatUniform("chromaticAberration", 1f);
                e = chain(e, RenderEffect.createRuntimeShaderEffect(s, "content"));
            }
        }
        if (mask == GlassShaders.MASK || mask == GlassShaders.MASK_UP) {
            RuntimeShader s = GlassShaders.obtain(mask, mine);
            if (s != null) {
                s.setFloatUniform("size", w * res, h * res);
                // 遮罩的着色原版只用过不透明的颜色（白、808080），乘不乘都一样；原工程 自己给半透明着色时要乘好了才对，所以这里固定先乘
                GlassShaders.color(s, "tint", maskTint, 1f, true);
                s.setFloatUniform("tintIntensity", maskIntensity);
                e = chain(e, RenderEffect.createRuntimeShaderEffect(s, "content"));
            }
        }
        beforeTail = e;
        tailBuilt = tail != null;
        if (tail != null) {
            if (tailUniforms != null) tailUniforms.set(tail, this);
            e = chain(e, RenderEffect.createRuntimeShaderEffect(tail, tailInput));
        }
        effect.setRenderEffect(e);
        effectOn = e != null;
    }

    /** 接在已有效果的后面：先做已有的，再做新的（原版 internal/RenderEffect.kt 的 chain）。 */
    private static RenderEffect chain(RenderEffect before, RenderEffect next) {
        return before == null ? next : RenderEffect.createChainEffect(next, before);
    }

    private ColorMatrixColorFilter colorFilter() {
        if (brightness == 0f && contrast == 1f && saturation == GlassMath.VIBRANCY_SATURATION) {
            if (VIBRANT == null) {
                GlassMath.colorControls(0f, 1f, GlassMath.VIBRANCY_SATURATION, matrix);
                VIBRANT = new ColorMatrixColorFilter(matrix);
            }
            return VIBRANT;
        }
        if (filter == null || filterDirty) {
            filterDirty = false;
            GlassMath.colorControls(brightness, contrast, saturation, matrix);
            filter = new ColorMatrixColorFilter(matrix);
        }
        return filter;
    }

    // ---- 外阴影（shadow/ShadowModifier.kt:73-111）----

    private void drawShadow(Canvas c, boolean hw) {
        if (!shOn || shAlpha <= 0f || (shColor >>> 24) == 0) return;
        final float r = shRadius;
        if (!hw) {
            // 软件画布：没有节点可用，开一层照样画
            LAYER.setAlpha(Math.round(Math.min(1f, shAlpha) * 255f));
            int layer = c.saveLayer(-2f * r, -2f * r, w + 2f * r + shDx, h + 2f * r + shDy, LAYER);
            paintShadow(c);
            c.restoreToCount(layer);
            return;
        }
        if (shadowNode == null) {
            shadowNode = new RenderNode("stardust-glass-shadow");
            shadowNode.setUseCompositingLayer(true, null);      // 挖洞要关在自己的离屏层里；这张图尺寸不变就一直留着用
        }
        if (shDirty || !shadowNode.hasDisplayList()) {
            shDirty = false;
            int lw = GlassMath.shadowLayerSize(w, r, shDx), lh = GlassMath.shadowLayerSize(h, r, shDy);
            shadowNode.setPosition(0, 0, lw, lh);
            RecordingCanvas rc = shadowNode.beginRecording(lw, lh);
            try {
                rc.translate(r * 2f, r * 2f);
                paintShadow(rc);
            } finally {
                shadowNode.endRecording();
            }
        }
        shadowNode.setAlpha(Math.min(1f, shAlpha));
        c.translate(-r * 2f, -r * 2f);
        c.drawRenderNode(shadowNode);
        c.translate(r * 2f, r * 2f);
    }

    /** 原点在玻璃左上角：偏移处画一个带模糊的实心形状，再把没偏移的原形状挖掉。 */
    private void paintShadow(Canvas c) {
        if (shRadius > 0f && shFilterFor != shRadius) {
            shFilterFor = shRadius;
            shFilter = new BlurMaskFilter(shRadius, BlurMaskFilter.Blur.NORMAL);
        }
        SOFT.setColor(shColor);
        SOFT.setMaskFilter(shRadius > 0f ? shFilter : null);
        c.translate(shDx, shDy);
        drawShape(c, SOFT);
        c.translate(-shDx, -shDy);
        SOFT.setMaskFilter(null);
        drawShape(c, CLEAR);
    }

    // ---- 亮边（highlight/HighlightModifier.kt:87-165、HighlightStyle.kt）----

    private void drawHighlight(Canvas c, boolean hw, boolean needClip) {
        if (hlStyle == NONE || hlWidth <= 0f || hlAlpha <= 0f) return;
        int base = hlColor != 0 ? hlColor : hlStyle == DEFAULT ? 0x80FFFFFF : 0x61FFFFFF;
        int alpha = Math.round((base >>> 24) * Math.min(1f, hlAlpha));
        if (alpha <= 0) return;
        if (hw && GlassFlags.highlight && hlStyle != AMBIENT) {
            // 默认关着的那条路（要作者点头）：亮边留在自己的层里，相加混合挂在层上
            if (needClip) {
                c.save();
                clip(c);
                c.drawRenderNode(highlightLayer(base, alpha));
                c.restore();
            } else {
                c.drawRenderNode(highlightLayer(base, alpha));
            }
            return;
        }
        strokeHighlight(c, hw, base, alpha, hlStyle == AMBIENT ? null : BlendMode.PLUS, needClip);
    }

    /** 亮边那一笔。needClip = 自己存档、裁进形状再画（线宽是两倍，裁掉外面一半，只留贴着内沿的那一半）；否则外面已经裁好了。 */
    private void strokeHighlight(Canvas c, boolean hw, int base, int alpha, BlendMode blend, boolean needClip) {
        if (hlBlur > 0f && hlFilterFor != hlBlur) {
            hlFilterFor = hlBlur;
            hlFilter = new BlurMaskFilter(hlBlur, BlurMaskFilter.Blur.NORMAL);
        }
        RuntimeShader s = hw && hlStyle != PLAIN ? highlightShader(base | 0xFF000000) : null;
        LINE.setStrokeWidth(GlassMath.highlightStroke(hlWidth, w, h));
        LINE.setColor(base | 0xFF000000);
        LINE.setAlpha(alpha);
        LINE.setMaskFilter(hlBlur > 0f ? hlFilter : null);
        LINE.setShader(s);
        LINE.setBlendMode(blend);
        if (needClip) {
            c.save();
            clip(c);
            drawShape(c, LINE);
            c.restore();
        } else {
            drawShape(c, LINE);
        }
        LINE.setShader(null);
        LINE.setMaskFilter(null);
    }

    /**
     * GlassFlags.highlight（默认关）：亮边那一笔按普通叠加画进一张透明的离屏层，层用“相加”贴回去；裁剪留在贴的那一步。
     * 只在线宽、模糊、颜色、透明度、角度、衰减、形状、尺寸变了才重录。形状里面和直接画逐位相同（相加之前先量化，结果一样）；
     * 轮廓那一圈先量化再乘裁剪覆盖率，可能差 ±1 级；玻璃停在小数像素上、或者正在缩放时，是贴一张图而不是重新描一遍，差得更多。
     * 所以默认关着，留给主控在真机上截图比对。环境高光（AMBIENT，普通叠加）不走这条路。
     */
    private RenderNode highlightLayer(int base, int alpha) {
        if (hlNode == null) hlNode = new RenderNode("stardust-glass-highlight");
        if (!hlLayerPlus) {
            hlLayerPlus = true;
            hlNode.setUseCompositingLayer(true, PLUS);
        }
        final float[] k = hlKey;
        if (k[0] != w || k[1] != h || k[2] != shapeGen || k[3] != hlStyle || k[4] != hlWidth || k[5] != hlBlur
                || k[6] != (base & 0xFFFFFF) || k[7] != alpha || k[8] != hlAngle || k[9] != hlFalloff || k[10] != (base >>> 24)
                || !hlNode.hasDisplayList()) {
            k[0] = w;
            k[1] = h;
            k[2] = shapeGen;
            k[3] = hlStyle;
            k[4] = hlWidth;
            k[5] = hlBlur;
            k[6] = base & 0xFFFFFF;
            k[10] = base >>> 24;
            k[7] = alpha;
            k[8] = hlAngle;
            k[9] = hlFalloff;
            final int nw = Math.max(1, (int) Math.ceil(w)), nh = Math.max(1, (int) Math.ceil(h));
            hlNode.setPosition(0, 0, nw, nh);
            RecordingCanvas rc = hlNode.beginRecording(nw, nh);
            try {
                strokeHighlight(rc, true, base, alpha, null, false);
            } finally {
                hlNode.endRecording();
            }
        }
        return hlNode;
    }

    /**
     * 亮边的着色器，参数设好了的。上一次设的值记着（共用的记在静态数组里，自己建的记在自己身上）：一样就不再设，
     * 着色器底下那个对象也就不用重建——一排一样大的开关、按钮，画亮边时一个 uniform 都不用碰。
     */
    private RuntimeShader highlightShader(int opaque) {
        final boolean def = hlStyle == DEFAULT;
        RuntimeShader s = GlassShaders.obtain(def ? GlassShaders.HIGHLIGHT : GlassShaders.AMBIENT, mine);
        if (s == null) return null;
        if (!GlassShaders.SHARED && hlMine == null) hlMine = new float[12];
        final float[] last = GlassShaders.SHARED ? HL_LAST : hlMine;
        final int o = def ? 0 : 6;
        final float half = Math.min(w, h) / 2f;          // 永远是短边的一半，不是真实的圆角（原版 HighlightStyle.kt:115-118）
        final float angle = (def ? hlAngle : 45f) * (float) (Math.PI / 180f), falloff = def ? hlFalloff : 1f;
        final float color = def ? Float.intBitsToFloat(opaque & 0x00FFFFFF) : 0f;
        if (last[o] != w || last[o + 1] != h || last[o + 2] != half) {
            last[o] = w;
            last[o + 1] = h;
            last[o + 2] = half;
            s.setFloatUniform("size", w, h);
            s.setFloatUniform("cornerRadii", half, half, half, half);
        }
        if (last[o + 3] != angle || last[o + 4] != falloff) {
            last[o + 3] = angle;
            last[o + 4] = falloff;
            s.setFloatUniform("angle", angle);
            s.setFloatUniform("falloff", falloff);
        }
        // 颜色单独比：设颜色那个系统接口内部要建几个小对象，颜色几乎从来不变，别让它跟着尺寸一起每次都设
        if (def && (last[o + 5] == 0f || Float.floatToRawIntBits(last[o + 5]) != Float.floatToRawIntBits(color))) {
            last[o + 5] = color;
            GlassShaders.color(s, "color", opaque);
        }
        return s;
    }

    // ---- 内阴影（shadow/InnerShadowModifier.kt:78-133）----

    private void drawInnerShadow(Canvas c, boolean needClip) {
        if (!inOn || inAlpha <= 0f || (inColor >>> 24) == 0) return;
        if (innerNode == null) {
            innerNode = new RenderNode("stardust-glass-inner");
            innerNode.setUseCompositingLayer(true, null);       // 同样要挖洞
        }
        if (inBlurFor != inRadius) {
            inBlurFor = inRadius;
            innerNode.setRenderEffect(inRadius > 0f
                    ? RenderEffect.createBlurEffect(inRadius, inRadius, Shader.TileMode.DECAL) : null);
        }
        if (inDirty || !innerNode.hasDisplayList()) {
            inDirty = false;
            int nw = (int) Math.ceil(w), nh = (int) Math.ceil(h);
            innerNode.setPosition(0, 0, nw, nh);
            RecordingCanvas rc = innerNode.beginRecording(nw, nh);
            try {
                clip(rc);
                SOLID.setColor(inColor);
                drawShape(rc, SOLID);
                rc.translate(inDx, inDy);
                drawShape(rc, CLEAR);
            } finally {
                innerNode.endRecording();
            }
        }
        // GlassFlags.inner：内阴影那一层上挂着模糊，这台手机上每次贴它都要重新模糊一遍（00 第 2 条）。外面再套一个不带效果的层，
        // 里面只有一句“画 innerNode”（原位、原大、不透明度 1，所以是模糊结果的 1:1 拷贝）；透明度挪到外面这一层上——
        // 贴上屏那一步的算式和改之前是同一个，改透明度两层都不用重渲。
        // 外层四周各多 1 像素：玻璃落在小数像素上时边上那一列要取到边界外一行，直接画 innerNode 时系统算的结果带着这一行，这里也得带着。
        // 里层原来自己按边界裁的那一刀（只在不透明时有；半透明的层系统不裁）改由下面补上，同一个矩形、同样不抗锯齿。
        // 外层当不当缓存用是节点属性（cacheModes / innerMode）：正在缩小、旋转的半透明内阴影不当，原样把 innerNode 画出去。
        final boolean keep = GlassFlags.inner && inRadius > 0f;       // 没有模糊就没有要留的结果
        if (keep != innerCached) {
            innerCached = keep;
            if (!keep) innerNode.setClipToBounds(true);
            else innerLayer = false;
        }
        if (!keep) {
            innerNode.setAlpha(Math.min(1f, inAlpha));
            if (needClip) {
                c.save();
                clip(c);
                c.drawRenderNode(innerNode);
                c.restore();
            } else {
                c.drawRenderNode(innerNode);
            }
            return;
        }
        if (innerKept == null) innerKept = new RenderNode("stardust-glass-inner-kept");
        final int nw = (int) Math.ceil(w), nh = (int) Math.ceil(h);
        if (nw != innerKeptW || nh != innerKeptH || !innerKept.hasDisplayList()) {
            innerKeptW = nw;
            innerKeptH = nh;
            innerKept.setPosition(0, 0, nw + 2, nh + 2);
            RecordingCanvas rc = innerKept.beginRecording(nw + 2, nh + 2);
            try {
                rc.translate(1f, 1f);                  // 整数像素：模糊结果 1:1 拷进来
                rc.drawRenderNode(innerNode);
            } finally {
                innerKept.endRecording();
            }
        }
        innerMode();                                   // 透明度可能刚变：两个节点的属性按现在的状态摆一遍
        cacheModes();
        final int save = c.save();
        if (needClip) clip(c);
        c.translate(-1f, -1f);
        if (inAlpha >= 1f) c.clipRect(1, 1, nw + 1, nh + 1);
        c.drawRenderNode(innerKept);
        c.restoreToCount(save);
    }

    // ================================================================= 导出：这块玻璃当别人的来源

    /** 原版 exportedBackdrop（DrawBackdropModifier.kt:327-334）。第一次调之后，这块玻璃每次画完都顺手另录一份。 */
    GlassSource exported() {
        if (export == null) {
            export = new Export();
            host.invalidate();
        }
        return export;
    }

    private void recordExport(boolean glass) {
        RenderNode n = export.node;
        boolean first = !n.hasDisplayList();
        int nw = (int) Math.ceil(w), nh = (int) Math.ceil(h);
        n.setPosition(0, 0, nw, nh);
        RecordingCanvas rc = n.beginRecording(nw, nh);
        try {
            paintBody(rc, glass, false);
            if (front != null) front.paint(rc, this);
        } finally {
            n.endRecording();
        }
        if (first) export.clients.later();
    }

    private final class Export implements GlassSource {
        final RenderNode node = new RenderNode("stardust-glass-export");
        final Clients clients = new Clients(true);
        private final Matrix rel = new Matrix();
        private boolean asking;

        /** 导出那块玻璃的坐标 → 用它的那块玻璃的坐标。 */
        private Matrix relation(GlassSurface g) {
            screenStale = true;
            rel.set(g.screenToGlass());
            rel.preConcat(glassToScreen());
            return rel;
        }

        @Override
        public boolean draw(Canvas c, GlassSurface g) {
            if (!node.hasDisplayList()) return false;
            c.save();
            c.concat(relation(g));
            c.drawRenderNode(node);
            c.restore();
            return true;
        }

        @Override
        public int stamp(GlassSurface g, float[] out, int at) {
            at = put(relation(g), out, at);
            if (at < out.length) out[at++] = node.hasDisplayList() ? 1f : 0f;
            return at;
        }

        /**
         * 自己不能用自己导出的；除此之外，导出的这一份里画着我的底图，所以**我的来源不收的玻璃，我导出的也不能给它**
         * （比如它坐在我取景的那块底板里面：底板 → 它 → 我的导出 → 我的底图 → 底板，成环）。一层层问下去，导出套导出绕回来的也查得到。
         */
        @Override
        public boolean accepts(GlassSurface g) {
            if (g == GlassSurface.this) {
                Log.w("Stardust", "glass: a glass cannot use its own exported picture as its backdrop, falls back to a plain fill");
                return false;
            }
            if (asking) {
                Log.w("Stardust", "glass: exported backdrops refer to each other in a circle, falls back to a plain fill");
                return false;
            }
            if (source == null) return true;
            asking = true;
            try {
                return source.accepts(g);
            } finally {
                asking = false;
            }
        }

        @Override
        public void attach(GlassSurface g) {
            clients.add(g);
        }

        @Override
        public void detach(GlassSurface g) {
            clients.remove(g);
        }

        @Override
        public void nudge() {
            clients.watch();
        }

        @Override
        public float luminance(GlassSurface g) {
            return Float.NaN;
        }
    }

    // ================================================================= 量背后的亮度

    /**
     * 原版每秒把背后那块（没加效果的）画面读回来、缩成 5×5、求平均亮度（destinations/AdaptiveLuminanceGlassContent.kt:56-68）。
     * 这里：来源自己说得出（纯色、带小图的截屏）就直接用，当场回调；说不出（视图内容）就把来源另画进一张 40×40 的小图，取 5×5 个点。
     * 上一次还没回来又调，上一次的回调作废。
     *
     * 另画那张小图用的是另一个渲染器，画的却是窗口里正在用的那些节点。节点上“改了还没交给渲染线程”的东西，谁先来同步就被谁领走——
     * 要是被这张小图领走了，窗口那边就不知道那块东西变过，可能漏画一帧。所以不在调用的当场画，而是：
     *   1. 让宿主重画一下（保证窗口会出一帧），等窗口**刚交完这一帧**的那一刻（这时该交的都交了）；
     *   2. 那一刻要是又有人改了东西（整棵视图树上有待重画的标记），就再等下一帧；
     *   3. 等了 300 毫秒还没等到干净的一刻（窗口不出帧 = 没在显示；或者一直在动）：这一次算量不出来，回调 NaN，调用方下次再试。
     */
    void probeLuminance(Luma callback) {
        if (callback == null) return;
        cancelProbe();
        if (!attached || !accepted || w <= 0f || h <= 0f) {
            callback.luminance(Float.NaN);
            return;
        }
        screenStale = true;
        float known = source.luminance(this);
        if (!Float.isNaN(known)) {
            callback.luminance(known);
            return;
        }
        pending = callback;
        probeDeadline = android.os.SystemClock.uptimeMillis() + PROBE_WAIT_MS;
        probeArmed = true;
        if (GlassFlags.push && !host.getRootView().isDirty()) {
            // 整棵视图树现在是干净的（没有等着重画的东西，上一帧该交的都交了）：这正是下面要等的那一刻，直接量，
            // 不为了量亮度让窗口白出一帧——背后没变的时候，自适应亮度那一页静止时一帧不出
            onProbeFrame();
            return;
        }
        host.getViewTreeObserver().registerFrameCommitCallback(probeCommit);
        host.postDelayed(probeGiveUp, PROBE_WAIT_MS);
        host.invalidate();
    }

    /** 窗口刚交完一帧（系统把这个回调插在主线程队列的最前面）。 */
    private void onProbeFrame() {
        if (!probeArmed) return;
        final Luma cb = pending;
        if (cb == null || !attached || !accepted || w <= 0f || h <= 0f) {
            cancelProbe();
            if (cb != null) cb.luminance(Float.NaN);
            return;
        }
        if (host.getRootView().isDirty()) {
            // 这一帧交完之后又有东西变了：这时候去画会把它们领走。下一帧已经排上了，等它
            if (android.os.SystemClock.uptimeMillis() < probeDeadline) {
                host.getViewTreeObserver().registerFrameCommitCallback(probeCommit);
            }
            return;
        }
        probeArmed = false;
        host.removeCallbacks(probeGiveUp);
        pending = null;
        try {
            if (reader == null) {
                reader = ImageReader.newInstance(PROBE, PROBE, PixelFormat.RGBA_8888, 2);
                reader.setOnImageAvailableListener(this::onProbe, new Handler(Looper.getMainLooper()));
            }
            screenStale = true;
            reading = cb;
            Surface s = reader.getSurface();
            Canvas c = s.lockHardwareCanvas();
            boolean ok = false;
            try {
                c.drawColor(0, PorterDuff.Mode.CLEAR);
                c.scale(PROBE / w, PROBE / h);
                ok = source.draw(c, this);
            } finally {
                probeEmpty = !ok;
                s.unlockCanvasAndPost(c);
            }
        } catch (Throwable t) {
            Log.w("Stardust", "glass: luminance probe failed: " + t);
            reading = null;
            cb.luminance(Float.NaN);
        }
    }

    private void onProbeTimeout() {
        if (!probeArmed) return;
        final Luma cb = pending;
        cancelProbe();
        if (cb != null) cb.luminance(Float.NaN);
    }

    /** 作废还没回来的那一次（不回调）。 */
    private void cancelProbe() {
        pending = null;
        reading = null;
        if (!probeArmed) return;
        probeArmed = false;
        host.removeCallbacks(probeGiveUp);
        try {
            host.getViewTreeObserver().unregisterFrameCommitCallback(probeCommit);
        } catch (RuntimeException ignored) {
            // 监听名单已经换了一份：留在旧名单里的那一个到时候发现 probeArmed 是 false，什么都不做
        }
    }

    private void onProbe(ImageReader r) {
        float value = Float.NaN;
        Image image = null;
        try {
            image = r.acquireLatestImage();
            if (image != null && !probeEmpty) {
                Image.Plane plane = image.getPlanes()[0];
                ByteBuffer buf = plane.getBuffer();
                int row = plane.getRowStride(), px = plane.getPixelStride();
                float sum = 0f;
                for (int j = 0; j < 5; j++) {
                    for (int i = 0; i < 5; i++) {
                        int at = GlassMath.probeIndex(j, PROBE) * row + GlassMath.probeIndex(i, PROBE) * px;
                        sum += GlassMath.luma((buf.get(at) & 0xFF) / 255f, (buf.get(at + 1) & 0xFF) / 255f, (buf.get(at + 2) & 0xFF) / 255f);
                    }
                }
                value = sum / 25f;
            }
        } catch (Throwable t) {
            Log.w("Stardust", "glass: luminance probe read failed: " + t);
        } finally {
            if (image != null) image.close();
        }
        Luma cb = reading;
        reading = null;
        if (cb != null) cb.luminance(value);
    }

    private void closeProbe() {
        cancelProbe();
        if (reader != null) {
            try {
                reader.close();
            } catch (Throwable ignored) {
                // 关不掉也没什么可做的
            }
            reader = null;
        }
    }
}
