/*
 * 这些配方的数值照搬自 Kyant0/AndroidLiquidGlass（提交 e09a0cb，Apache License 2.0，Copyright 2025 Kyant）示例程序的
 *   app/src/commonMain/kotlin/com/kyant/backdrop/catalog/destinations/DialogContent.kt、ProgressiveBlurContent.kt、
 *   AdaptiveLuminanceGlassContent.kt、ControlCenterContent.kt、ScrollContainerContent.kt 和 components/LiquidBottomTabs.kt。
 * 许可全文见工程根目录的 第三方许可.md。
 */
package dev.xiao.stardust;

import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RenderEffect;
import android.graphics.Shader;
import android.graphics.drawable.RippleDrawable;
import android.view.View;

import static dev.xiao.stardust.GlassRecipeMath.*;

/**
 * 几种面板的现成配方：给一块 GlassSurface（一般是 GlassView 的 glass）一次设好原版的全部参数。
 * 数值都在 GlassRecipeMath 里（带原版的行号），这里只管往玻璃上设。规格见 开工卡/液态玻璃/01 第 5.5–5.10 节。
 *
 * 用法（每个方法都把这块玻璃的效果链、表面、亮边、阴影**全部**设一遍，所以可以在换主题时对同一块玻璃再调一次；
 * 值没变的那些引擎自己会跳过）：
 *
 *   GlassView v = new GlassView(context, scene);
 *   GlassRecipes.dialog(v.glass, Ui.dark);               对话框的面板。成套的对话框（标题、正文、两个键）用 GlassDialog
 *   GlassRecipes.floatingBar(v.glass, Ui.dark);          悬浮栏（顶栏、输入条）。原版没有现成的“悬浮栏”，这是照标签栏底板那一层的配方拼的
 *   GlassRecipes.scrollCard(v.glass);                    原版滚动容器里的卡片：只有增艳和折射，不糊、不铺色，上面别放字
 *   GlassRecipes.progressiveBlur(v.glass, Ui.dark);      渐进模糊，上实下虚（顶栏下沿）。原版
 *   GlassRecipes.progressiveBlurUp(v.glass, Ui.dark);    渐进模糊，上虚下实（输入条上沿）。**推导出来的，不是原版的**
 *   GlassRecipes.progressiveBlur(v.glass, 着色, 倒不倒);  同上，着色自己给（01 的建议：换成那一处的底色，淡出的一头正好接上内容区）
 *   GlassRecipes.tile(v.glass, 进度, 重力角度);           控制中心的一个格子。整套格子和进出的动画用 GlassControlCenter
 *   GlassRecipes.adaptive(v.glass, 亮度);                 随背后明暗变深浅的玻璃在某个亮度下的样子。量亮度、过渡用 GlassAdaptive
 *
 *   scene.setVeil(GlassRecipes.dialogDim(Ui.dark));      对话框背后的压暗（盖在被录的那一层里，玻璃折射到的也是压暗之后的画面）
 *   GlassRecipes.controlCenterBackdrop(scene, 进度);      控制中心背后的压暗 + 整体微糊
 *   GlassRecipes.rippleFill(底色, 深色吗)                 对话框里那种“普通色块 + 水波纹”的胶囊键的背景
 *
 * 形状：每个配方设了原版的圆角（对话框 48dp、悬浮栏胶囊、卡片 32dp、渐进模糊纯矩形、格子 34dp、自适应 24dp）；
 * 要别的形状，调完配方再调 glass.radius(…) / radii(…) / capsule()。圆角是连续曲率的（引擎的 radius / capsule 现在画的就是原版那种，
 * 配方不用另做什么；控制中心里 68dp 见方、圆角 34dp 的小格是正圆，和原版一样走普通圆弧）。
 *
 * 外阴影画在玻璃的形状外面。对话框、悬浮栏、卡片、自适应玻璃用的是原版默认阴影（24dp 模糊、往下 4dp、黑 10%），
 * 放进会裁剪孩子的容器里要给 GlassView 留边：shadowOutset(v)（上 / 左 / 右 48dp、下 52dp）。渐进模糊和控制中心的格子没有外阴影，不用留。
 *
 * 画不成玻璃时（软件画布、总开关关了、来源不合格）引擎退成一块半透明圆角色块，亮边和阴影照画。各配方的退路：
 *   对话框、悬浮栏      表面色提到 86% 不透明（引擎默认）
 *   卡片、控制中心的格子  黑 @ 25%（原版这两样几乎不铺色，照引擎默认会变成一块近乎不透明的色块）——这是这里定的，原版没有这条路
 *   渐进模糊            不要色块（GlassSurface.FALLBACK_NONE），只画“着色 × 遮罩 × 强度”那一半（一条往一头淡出的渐变，挂在引擎的 onFallback 上），
 *                       不画糊掉的背景——同上，这里定的。遮罩着色器编不过时引擎自己就按“画不了玻璃”走这条路
 *   自适应玻璃          见 GlassAdaptive
 */
final class GlassRecipes {
    private GlassRecipes() {}

    // ================================================================= 对话框

    /**
     * 对话框的面板（DialogContent.kt:55-71）：圆角 48dp；调色（浅色调亮 0.2、饱和度 1.5）→ 模糊（浅 16dp / 深 8dp）→
     * 折射（带宽 24dp、强度 48dp、开景深）；Plain 亮边（整圈白 38%）；默认外阴影；表面铺面板底色（浅 FAFAFA @ 60% / 深 121212 @ 40%）。
     */
    static GlassSurface dialog(GlassSurface g, boolean dark) {
        g.radius(Ui.dpf(DIALOG_RADIUS_DP))
                .colorControls(dialogBrightness(dark), 1f, DIALOG_SATURATION)
                .blur(Ui.dpf(dialogBlurDp(dark)))
                .lens(Ui.dpf(DIALOG_LENS_HEIGHT_DP), Ui.dpf(DIALOG_LENS_AMOUNT_DP), true, false)
                .mask(0, 0, 0f)
                .surface(dialogContainer(dark)).tint(0).fallback(0).onFallback(null).skipBackdrop(false);
        return edges(g, GlassSurface.PLAIN, 45f, 1f, true);
    }

    /** 对话框背后的压暗色（DialogContent.kt:45-53）：浅 29293A @ 23%，深 121212 @ 56%。交给 GlassScene.setVeil。 */
    static int dialogDim(boolean dark) {
        return GlassRecipeMath.dialogDim(dark);
    }

    // ================================================================= 悬浮栏、滚动卡片

    /**
     * 悬浮栏（LiquidBottomTabs.kt:161-181 的底板那一层；01 第 5.8 节的拼法）：胶囊；增艳 → 模糊 8dp → 折射（带宽 24dp、强度 24dp）；
     * 默认亮边、默认外阴影；表面铺底板色（浅 FAFAFA @ 40% / 深 121212 @ 40%）。原版高 64dp、内边距 4dp。
     * 提醒（05 第五·1 节算过）：40% 的底色压在深色照片或白图上，正文字的对比度只有 2.4～2.8，上面放字要先在样板页的最坏底图上看。
     */
    static GlassSurface floatingBar(GlassSurface g, boolean dark) {
        g.capsule()
                .vibrancy()
                .blur(Ui.dpf(BAR_BLUR_DP))
                .lens(Ui.dpf(BAR_LENS_HEIGHT_DP), Ui.dpf(BAR_LENS_AMOUNT_DP), false, false)
                .mask(0, 0, 0f)
                .surface(barContainer(dark)).tint(0).fallback(0).onFallback(null).skipBackdrop(false);
        return edges(g, GlassSurface.DEFAULT, 45f, 1f, true);
    }

    /**
     * 原版滚动容器里的卡片（ScrollContainerContent.kt:36-47）：圆角 32dp；增艳 → 折射（带宽 16dp、强度 32dp），**没有模糊**；
     * 默认亮边、默认外阴影；不铺颜色。原版高 160dp。它没经过“压字”的考验，上面别放字。
     */
    static GlassSurface scrollCard(GlassSurface g) {
        g.radius(Ui.dpf(CARD_RADIUS_DP))
                .vibrancy()
                .blur(0f)
                .lens(Ui.dpf(CARD_LENS_HEIGHT_DP), Ui.dpf(CARD_LENS_AMOUNT_DP), false, false)
                .mask(0, 0, 0f)
                .surface(0).tint(0).fallback(0x40000000).onFallback(null).skipBackdrop(false);
        return edges(g, GlassSurface.DEFAULT, 45f, 1f, true);
    }

    // ================================================================= 渐进模糊

    /** 原版的渐进模糊，上实下虚（ProgressiveBlurContent.kt:34-64）：着色浅色主题白、深色主题 808080。原版那一条高 128dp、宽撑满。 */
    static GlassSurface progressiveBlur(GlassSurface g, boolean dark) {
        return progressiveBlur(g, progressiveTint(dark), false);
    }

    /** 倒过来的，上虚下实，给输入条上沿用。**不是原版的**：照 01 第 5.7 节的改法从原版遮罩推导出来的（GlassShaders.MASK_UP）。 */
    static GlassSurface progressiveBlurUp(GlassSurface g, boolean dark) {
        return progressiveBlur(g, progressiveTint(dark), true);
    }

    /**
     * 渐进模糊，着色自己给。配方：纯矩形；没有亮边、没有阴影（原版 drawPlainBackdrop）；模糊 4dp → 透明度遮罩着色器（着色强度 0.8）。
     * 效果：实的那半截是“糊掉的背景 20% + 着色 80%”，另外半截逐渐淡出到全透明。它不是“越往一头越糊”。
     * up = false 是原版的方向（上实下虚）；true 是推导出来的反方向。矩形不能加折射，别给它调 lens。
     */
    static GlassSurface progressiveBlur(GlassSurface g, int tint, boolean up) {
        final int kind = up ? GlassShaders.MASK_UP : GlassShaders.MASK;
        g.rect()
                .noColorFilter()
                .blur(Ui.dpf(PROGRESSIVE_BLUR_DP))
                .lens(0f, 0f, false, false)
                .mask(kind, tint, PROGRESSIVE_TINT_INTENSITY)
                .surface(0).tint(0)
                .fallback(GlassSurface.FALLBACK_NONE)             // 退路不要引擎那块色块（它没有淡出的一头）
                .skipBackdrop(false)
                .onFallback(fade(g, tint, up));                   // 画不了玻璃的时候引擎来叫它画渐变（遮罩着色器编不过也算）
        return g.plain();
    }

    /**
     * 同一块玻璃、同样的着色和方向再调一次配方时，还用上次那个画渐变的对象（引擎看到是同一个就什么都不做）。
     * 记“上次是哪块玻璃”用弱引用：原来是强引用，最后一块调过的玻璃（主界面的渐进模糊）经由宿主拿住整个界面，
     * 界面销毁后没有新的接着建时整棵视图树留在内存里（修正那一轮改的；画法不变）。
     */
    private static java.lang.ref.WeakReference<GlassSurface> fadeFor;
    private static Fade fadeLast;

    private static Fade fade(GlassSurface g, int tint, boolean up) {
        if (fadeFor != null && fadeFor.get() == g && fadeLast != null && fadeLast.tint == tint && fadeLast.up == up) return fadeLast;
        fadeFor = new java.lang.ref.WeakReference<>(g);
        fadeLast = new Fade(tint, up);
        return fadeLast;
    }

    /**
     * 渐进模糊画不成玻璃时的样子：只画着色器输出里“着色 × 遮罩 × 强度”那一半，一条往一头淡出的渐变（和现在顶栏下沿的 Ui.fade 是一个意思）。
     * 什么时候画由引擎定（GlassSurface.onFallback）：软件画布、总开关关了、遮罩着色器不可用、来源还没准备好的那一两帧。
     */
    private static final class Fade implements GlassSurface.Painter {
        private static final int STOPS = 9;
        private final Paint paint = new Paint();
        private final int tint;
        private final boolean up;
        private float builtFor = -1f;

        Fade(int tint, boolean up) {
            this.tint = tint;
            this.up = up;
        }

        @Override
        public void paint(Canvas c, GlassSurface g) {
            final float h = g.height();
            if (h <= 0f) return;
            if (builtFor != h) {
                builtFor = h;
                int[] colors = new int[STOPS];
                float[] at = new float[STOPS];
                for (int i = 0; i < STOPS; i++) {
                    at[i] = i / (float) (STOPS - 1);
                    float a = up ? maskAlphaUp(at[i] * h, h) : maskAlpha(at[i] * h, h);
                    colors[i] = Ui.alpha(tint, a * PROGRESSIVE_TINT_INTENSITY);
                }
                paint.setShader(new LinearGradient(0f, 0f, 0f, h, colors, at, Shader.TileMode.CLAMP));
            }
            c.drawRect(0f, 0f, g.width(), h, paint);
        }
    }

    // ================================================================= 随背后明暗变深浅

    /**
     * 随背后明暗变深浅的玻璃在亮度 luminance（0 全黑 … 1 全白）下的样子（AdaptiveLuminanceGlassContent.kt:90-110）：
     * 圆角 24dp；调色（亮度、对比度按下面的式子，饱和度 1.5）→ 模糊 → 折射（带宽 24dp、强度 = 短边的一半、开景深）；Plain 亮边；默认外阴影；不铺颜色。
     *   l = (亮度 × 2 − 1)，再 l = sign(l) × l²
     *   背后偏亮（l > 0）：亮度 0.1 → 0.5，对比度 1 → 0，模糊 8dp → 16dp（越亮越“奶白”）
     *   背后偏暗（l ≤ 0）：亮度 0.1 → −0.2，对比度 1，模糊 8dp → 2dp（越暗越“通透”）
     * 每帧调都行（过渡的那 1 秒里 GlassAdaptive 就是每帧调它）；折射强度跟着玻璃的大小走，所以玻璃排好版之后要再调一次。
     */
    static GlassSurface adaptive(GlassSurface g, float luminance) {
        final float l = adaptiveL(luminance);
        g.radius(Ui.dpf(ADAPTIVE_RADIUS_DP))
                .colorControls(adaptiveBrightness(l), adaptiveContrast(l), ADAPTIVE_SATURATION)
                .blur(adaptiveBlur(l, Ui.dpf(ADAPTIVE_BLUR_MID_DP), Ui.dpf(ADAPTIVE_BLUR_BRIGHT_DP), Ui.dpf(ADAPTIVE_BLUR_DARK_DP)))
                .lens(Ui.dpf(ADAPTIVE_LENS_HEIGHT_DP), Math.min(g.width(), g.height()) / 2f, true, false)
                .mask(0, 0, 0f)
                .surface(0).tint(0).onFallback(null).skipBackdrop(false);
        return edges(g, GlassSurface.PLAIN, 45f, 1f, true);
    }

    // ================================================================= 控制中心

    /**
     * 控制中心的一个格子（ControlCenterContent.kt:97-124）：圆角 34dp（小格边长的一半，大格、长格也用它）；
     * 增艳 → 折射（带宽 24dp × safe、强度 48dp × safe、开景深），格子自己**不加模糊**；默认样式的亮边但角度 = 重力方向、衰减 2；
     * **不要外阴影**；表面铺黑 @ 5%（原版有一个长格连这层都没铺：调完再 glass.surface(0)）。
     * safe = 出场进度（夹在 0..1，完全展开是 1）；gravityAngle = 重力方向的角度（不听传感器就给 45，那是原版的初值）。
     * 格子整体的位移、透明度、拉长是视图自己的变换，见 GlassControlCenter。
     */
    static GlassSurface tile(GlassSurface g, float safe, float gravityAngle) {
        g.radius(Ui.dpf(CC_RADIUS_DP))
                .vibrancy()
                .blur(0f)
                .lens(Ui.dpf(CC_LENS_HEIGHT_DP) * safe, Ui.dpf(CC_LENS_AMOUNT_DP) * safe, true, false)
                .mask(0, 0, 0f)
                .surface(CC_CONTAINER).tint(0).fallback(0x40000000).onFallback(null).skipBackdrop(false);
        return edges(g, GlassSurface.DEFAULT, gravityAngle, CC_HIGHLIGHT_FALLOFF, false);
    }

    /**
     * 控制中心背后的那两样（ControlCenterContent.kt:188-201）：整张背景盖“黑 @ (40% × safe)”，再整体模糊 4dp × safe。
     * 两样都在被录的那一层里，所以格子折射到的是压暗、微糊之后的画面。safe 在动的那几帧每帧要新建一个模糊效果，原版也是这样。
     */
    static void controlCenterBackdrop(GlassScene scene, float safe) {
        scene.setVeil(ccDim(safe));
        float radius = Ui.dpf(CC_BACK_BLUR_DP) * safe;
        scene.setContentEffect(radius > 0f ? RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.CLAMP) : null, true);
    }

    // ================================================================= 小东西

    /** 亮边、阴影这一组一次设全：亮边 0.5dp 宽、0.25dp 模糊、不另给颜色（按样式），外阴影要么是原版默认的、要么没有，没有内阴影。 */
    private static GlassSurface edges(GlassSurface g, int highlight, float angle, float falloff, boolean shadow) {
        g.highlight(highlight, Ui.dpf(0.5f), Ui.dpf(0.25f)).highlightAlpha(1f).highlightColor(0).highlightAngle(angle).highlightFalloff(falloff);
        if (shadow) g.shadow(Ui.dpf(24f), 0x1A000000).shadowAlpha(1f);
        else g.noShadow();
        return g.noInnerShadow();
    }

    /** 给带默认外阴影的 GlassView 留够透明的边（上 / 左 / 右 48dp、下 52dp），放进会裁剪孩子的容器里阴影也不会被切。 */
    static GlassView shadowOutset(GlassView v) {
        int side = (int) Math.ceil(GlassMath.shadowReach(Ui.dpf(24f), 0f));
        int bottom = (int) Math.ceil(GlassMath.shadowReach(Ui.dpf(24f), Ui.dpf(4f)));
        return v.setOutset(side, side, side, bottom);
    }

    /**
     * 对话框里那两个键的背景（DialogContent.kt:104-135）：胶囊色块 + 水波纹，不是玻璃。胶囊是连续曲率的（原版 clip(Capsule())），
     * 色块和水波纹的遮罩都按 GlassShape 的轮廓画。水波纹浅色主题黑、深色主题白，按下 10%
     * （Ripple.kt:58-64、MainContent.kt:33）。原版在安卓上用的就是系统的 RippleDrawable，这里是同一个东西；
     * 波纹最后长到“对角线的一半 + 10dp”，要等视图有了大小才知道，所以随后调一次 rippleRadius(视图)。
     */
    static RippleDrawable rippleFill(int fill, boolean dark) {
        return new RippleDrawable(ColorStateList.valueOf(ripple(dark)),
                new GlassShape.Fill(fill, Float.MAX_VALUE), new GlassShape.Fill(0xFFFFFFFF, Float.MAX_VALUE));
    }

    /** 让视图的水波纹背景长到原版那么大（视图每次排版后自己重设）。 */
    static void rippleRadius(View v) {
        v.addOnLayoutChangeListener((view, l, t, r, b, ol, ot, or, ob) -> {
            if (view.getBackground() instanceof RippleDrawable) {
                ((RippleDrawable) view.getBackground()).setRadius(Math.round(GlassRecipeMath.rippleRadius(r - l, b - t, Ui.dpf(10f))));
            }
        });
    }
}
