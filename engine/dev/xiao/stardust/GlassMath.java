package dev.xiao.stardust;

/**
 * 液态玻璃引擎里“只是算数”的那部分，单独放一个不碰任何安卓类的文件，好在电脑上直接测（tools/glasstest/run.sh）。
 * 公式都照 Kyant0/AndroidLiquidGlass（Apache-2.0，提交 e09a0cb）的源码搬，每个方法注明出处；规格见 开工卡/液态玻璃/01。
 *
 * 用法（全是静态方法，不产生对象）：
 *   colorControls(亮度, 对比度, 饱和度, out20)   填一张 4×5 的颜色矩阵（按行排，末列是 0..255 刻度的加数）
 *   VIBRANCY_SATURATION                          原版“增艳”就是饱和度 1.5
 *   padding(…)                                   效果链要多录多宽的一圈边（原版 blur / lens 里的规则）
 *   luma(argb) / luma(r, g, b)                   亮度 0..1（0.2126 R + 0.7152 G + 0.0722 B）
 *   cornerRadius(r, w, h)                        圆角不超过短边的一半
 *   highlightStroke(宽度像素, w, h)              亮边画笔的线宽：ceil(min(宽度, 短边/2)) × 2
 *   shadowLayerSize(边长, 半径, 偏移)            外阴影那一层的边长：ceil(边长 + 4×半径 + 偏移)
 *   shadowReach(半径, 偏移)                      外阴影最远伸到形状外面多远（控件算透明留边用）
 *   probeIndex(i, 边长)                          量亮度取 5×5 个点时第 i 个点的下标
 */
final class GlassMath {
    /** 原版 vibrancy() = colorControls(saturation = 1.5)（effects/ColorFilter.kt:41-45）。 */
    static final float VIBRANCY_SATURATION = 1.5f;

    private GlassMath() {}

    /** 三个都是默认值（亮度 0、对比度 1、饱和度 1）时原版什么都不挂（effects/ColorFilter.kt:34-36）。 */
    static boolean identityControls(float brightness, float contrast, float saturation) {
        return brightness == 0f && contrast == 1f && saturation == 1f;
    }

    /**
     * 亮度 / 对比度 / 饱和度的颜色矩阵（effects/ColorFilter.kt:47-75，逐行照搬，连运算次序都不改，免得浮点末位不一样）。
     * out 至少 20 个数：4 行 5 列按行排，可以直接交给 android.graphics.ColorMatrixColorFilter。
     */
    static void colorControls(float brightness, float contrast, float saturation, float[] out) {
        float invSat = 1f - saturation;
        float r = 0.213f * invSat;
        float g = 0.715f * invSat;
        float b = 0.072f * invSat;

        float c = contrast;
        float t = (0.5f - c * 0.5f + brightness) * 255f;
        float s = saturation;

        float cr = c * r;
        float cg = c * g;
        float cb = c * b;
        float cs = c * s;

        out[0] = cr + cs; out[1] = cg;      out[2] = cb;      out[3] = 0f;  out[4] = t;
        out[5] = cr;      out[6] = cg + cs; out[7] = cb;      out[8] = 0f;  out[9] = t;
        out[10] = cr;     out[11] = cg;     out[12] = cb + cs; out[13] = 0f; out[14] = t;
        out[15] = 0f;     out[16] = 0f;     out[17] = 0f;     out[18] = 1f; out[19] = 0f;
    }

    /**
     * 效果层四周要多录多宽（像素，还没取整）。顺序固定是 调色 → 模糊 → 折射：
     *   模糊：边缘处理不是 Clamp，或者它前面已经有别的效果（调色），就把边至少提到模糊半径（effects/Blur.kt:16-20）；
     *   折射：这时边 > 0 就减掉折射带宽，不够减归零（effects/Lens.kt:25-27）。
     * blur ≤ 0 表示没有模糊；lens 为 false 表示没有折射（带宽或强度 ≤ 0，或着色器不可用）。
     */
    static float padding(boolean hasColorFilter, float blur, boolean clampEdge, boolean lens, float lensHeight) {
        float p = 0f;
        if (blur > 0f && (!clampEdge || hasColorFilter) && blur > p) p = blur;
        if (lens && p > 0f) p = Math.max(p - lensHeight, 0f);
        return p;
    }

    /** 折射两项都要大于 0 才挂（effects/Lens.kt:23）。 */
    static boolean lensActive(float height, float amount) {
        return height > 0f && amount > 0f;
    }

    /** 亮度，r g b 是 0..1（destinations/AdaptiveLuminanceGlassContent.kt:61-66）。 */
    static float luma(float r, float g, float b) {
        return 0.2126f * r + 0.7152f * g + 0.0722f * b;
    }

    /** 一个 0xAARRGGBB 颜色的亮度 0..1，不看透明度（原版也只取 R、G、B）。 */
    static float luma(int argb) {
        return luma(((argb >> 16) & 0xFF) / 255f, ((argb >> 8) & 0xFF) / 255f, (argb & 0xFF) / 255f);
    }

    /** 圆角最多取到短边的一半（effects/Lens.kt:76-86 的 fastCoerceAtMost(maxRadius)）；负数当 0。 */
    static float cornerRadius(float radius, float w, float h) {
        float max = Math.min(w, h) / 2f;
        return radius < 0f ? 0f : Math.min(radius, max);
    }

    /** 亮边的线宽：先夹到短边的一半、向上取整到整像素，再乘 2（外面一半随后被形状裁掉）（highlight/HighlightModifier.kt:153）。 */
    static float highlightStroke(float widthPx, float w, float h) {
        return (float) Math.ceil(Math.min(widthPx, Math.min(w, h) / 2f)) * 2f;
    }

    /** 外阴影那一层的边长（shadow/ShadowModifier.kt:85-88）：ceil(玻璃边长 + 4×模糊半径 + 这个方向的偏移)，至少 1。 */
    static int shadowLayerSize(float side, float radius, float offset) {
        return Math.max(1, (int) Math.ceil(side + radius * 4f + offset));
    }

    /** 线性插值，写法和 Compose 的 lerp 一样：(1 − t) × a + t × b。 */
    static float lerp(float a, float b, float t) {
        return (1f - t) * a + t * b;
    }

    /**
     * 外阴影最远能伸到形状外面多远（像素），控件算“自带的透明留边”用：原版那一层往四周各铺 2×模糊半径，再加上偏移
     * （shadow/ShadowModifier.kt:85-88、96、105）；带模糊的画笔实际只晕到约 1.73×半径 + 1.5 像素（标准差 = 0.57735×半径 + 0.5，取三倍），
     * 所以留 2×半径 + |偏移| 一定够。默认阴影（24dp、往下 4dp）= 上、左、右各 48dp，下 52dp。
     */
    static float shadowReach(float radius, float offset) {
        return radius * 2f + Math.abs(offset);
    }

    /**
     * 量亮度时在一个边长 side 的方格图上取 5×5 个点，第 i 个（0..4）点的下标：每一格的正中（原版把图不带过滤地缩成 5×5，
     * 等于每格取一个点，app/src/androidMain/…/catalog/utils/Bitmap.kt:8-12）。
     */
    static int probeIndex(int i, int side) {
        return Math.min(side - 1, (int) ((i + 0.5f) * side / 5f));
    }

    /** GlassView.layerCard 的三档：跟着规矩走 / 指定进层 / 指定不进层。 */
    static final int LAYER_AUTO = 0, LAYER_ON = 1, LAYER_OFF = -1;

    /**
     * GlassView 这一遍该不该“整块进层”（GlassFlags.panelLayer，性能/06 修法 1），除了画布那一头（GlassSurface.cardable）以外的全部条件：
     * 开关开着；没被指定不进层；指定进层，或者（默认）在滚动容器里——进层省的是滚动时每帧重画的裁剪蒙版，不在滚动容器里的
     * （状态条胶囊、输入胶囊、输入条、提问卡）省不了什么，又会在缩放回弹时变成“贴图缩放”，所以默认不进；
     * 自己和祖先都没在缩放（缩放时层是按贴图缩放的，字会发虚）；有孩子；不取底图；有大小且不超过上限；在窗口附近。
     */
    static boolean cardLayer(boolean flagOn, int mode, boolean inScroller, boolean scaled, int children, boolean noSource,
                             int w, int h, int max, boolean near) {
        if (!flagOn || mode == LAYER_OFF) return false;
        if (mode != LAYER_ON && !inScroller) return false;
        return !scaled && children > 0 && noSource && w > 0 && h > 0 && w <= max && h <= max && near;
    }
}
