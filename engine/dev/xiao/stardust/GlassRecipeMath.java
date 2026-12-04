/*
 * 这个文件里的数和公式照搬自 Kyant0/AndroidLiquidGlass（提交 e09a0cb，Apache License 2.0，Copyright 2025 Kyant）示例程序的
 *   app/src/commonMain/kotlin/com/kyant/backdrop/catalog/destinations/DialogContent.kt
 *   …/destinations/ProgressiveBlurContent.kt
 *   …/destinations/AdaptiveLuminanceGlassContent.kt
 *   …/destinations/ControlCenterContent.kt
 *   …/components/LiquidBottomTabs.kt（只取底板那一层的配方）、…/destinations/ScrollContainerContent.kt
 *   …/utils/ProgressConverter.kt、app/src/androidMain/…/catalog/utils/UISensor.kt
 * 许可全文见工程根目录的 第三方许可.md。
 */
package dev.xiao.stardust;

/**
 * 面板配方里“只是数和算数”的那部分：每个配方的原版数值、随背后明暗变化的那套公式、渐进模糊的遮罩函数、
 * 控制中心进出的换算、两条缓动曲线。不碰任何安卓类，电脑上直接测（tools/glassrecipetest/run.sh）。
 * 真正把这些数设到玻璃上的是 GlassRecipes / GlassDialog / GlassAdaptive / GlassControlCenter。
 *
 * 带 _DP 的常量单位是 dp，用的地方自己乘密度；颜色是 0xAARRGGBB。每个数后面括号里是原版的文件和行号。
 * 规格见 开工卡/液态玻璃/01 第 5.5–5.10 节；这里以原版源码为准逐行核过。
 */
final class GlassRecipeMath {
    private GlassRecipeMath() {}

    // ================================================================= 公用

    /** 强调色：原版示例里写死的 iOS 蓝（DialogContent.kt:39-41、ControlCenterContent.kt:61-63）。原工程里一般换成 Ui.BRAND。 */
    static int accent(boolean dark) {
        return dark ? 0xFF0091FF : 0xFF0088FF;
    }

    /** 文字色：浅色主题黑、深色主题白（DialogContent.kt:38、ProgressiveBlurContent.kt:26）。 */
    static int content(boolean dark) {
        return dark ? 0xFFFFFFFF : 0xFF000000;
    }

    /**
     * Compose 的 Color.copy(alpha = a)：把透明度**换成** a（不是乘上去），存成 8 位时是 (int)(a × 255 + 0.5)。
     * 比如 0.68 → 173（0xAD）、0.23 → 59（0x3B）、0.05 → 13（0x0D）。rgb 的最高 8 位不看。
     */
    static int withAlpha(int rgb, float a) {
        int alpha = (int) (clamp(a, 0f, 1f) * 255f + 0.5f);
        return (rgb & 0x00FFFFFF) | (alpha << 24);
    }

    static float clamp(float v, float lo, float hi) {
        return v < lo ? lo : Math.min(v, hi);
    }

    /** 水波纹（Ripple.kt:58-64、MainContent.kt:33）：浅色主题黑、深色主题白，按下时 10%。只给对话框里那两个普通色块键用。 */
    static int ripple(boolean dark) {
        return withAlpha(dark ? 0xFFFFFF : 0x000000, 0.1f);
    }

    /** 有边界的水波纹最后长到多大：盖住整块的半径（对角线的一半）再加 10dp（Compose 的 getRippleEndRadius）。 */
    static float rippleRadius(float w, float h, float tenDp) {
        return (float) Math.sqrt(w * w + h * h) / 2f + tenDp;
    }

    // ================================================================= 对话框（DialogContent.kt）

    static final float DIALOG_MARGIN_DP = 40f;            // 57 行：四周各留 40dp，宽度撑满
    static final float DIALOG_RADIUS_DP = 48f;            // 60 行
    static final float DIALOG_SATURATION = 1.5f;          // 64 行
    static final float DIALOG_LENS_HEIGHT_DP = 24f;       // 67 行：折射带宽
    static final float DIALOG_LENS_AMOUNT_DP = 48f;       // 67 行：折射强度；开景深
    static final float DIALOG_TITLE_SP = 24f;             // 77 行，中等字重
    static final float DIALOG_BODY_SP = 15f;              // 93 行
    static final float DIALOG_BODY_ALPHA = 0.68f;         // 93 行
    static final int DIALOG_BODY_LINES = 5;               // 94 行
    static final float DIALOG_BUTTON_SP = 16f;            // 117、133 行
    static final float DIALOG_BUTTON_HEIGHT_DP = 48f;     // 109、125 行
    static final float DIALOG_BUTTON_GAP_DP = 16f;        // 101 行
    static final float DIALOG_BUTTON_PAD_DP = 16f;        // 111、127 行：键里左右各 16dp
    /** 标题的内边距：左、上、右、下（76 行）。 */
    static final float[] DIALOG_TITLE_PAD_DP = {28f, 24f, 28f, 12f};
    /** 正文的内边距（92 行）。 */
    static final float[] DIALOG_BODY_PAD_DP = {24f, 12f, 24f, 12f};
    /** 按钮那一行的内边距（99 行）。 */
    static final float[] DIALOG_ROW_PAD_DP = {24f, 12f, 24f, 24f};

    /** 调亮：浅色 +0.2，深色 0（63 行）。 */
    static float dialogBrightness(boolean dark) {
        return dark ? 0f : 0.2f;
    }

    /** 模糊：浅色 16dp，深色 8dp（66 行）。 */
    static float dialogBlurDp(boolean dark) {
        return dark ? 8f : 16f;
    }

    /** 面板底色：浅 0xFFFAFAFA @ 60%，深 0xFF121212 @ 40%（42-44 行）。 */
    static int dialogContainer(boolean dark) {
        return dark ? withAlpha(0x121212, 0.4f) : withAlpha(0xFAFAFA, 0.6f);
    }

    /** 背后压暗：浅 0xFF29293A @ 23%，深 0xFF121212 @ 56%（45-47 行）。 */
    static int dialogDim(boolean dark) {
        return dark ? withAlpha(0x121212, 0.56f) : withAlpha(0x29293A, 0.23f);
    }

    /** 正文的颜色：文字色 @ 68%（93 行）。 */
    static int dialogBody(boolean dark) {
        return withAlpha(content(dark), DIALOG_BODY_ALPHA);
    }

    /** “取消”的底色：面板底色的透明度换成 20%（107 行 containerColor.copy(0.2f)）。 */
    static int dialogCancelFill(boolean dark) {
        return withAlpha(dialogContainer(dark), 0.2f);
    }

    // ================================================================= 渐进模糊（ProgressiveBlurContent.kt）

    static final float PROGRESSIVE_HEIGHT_DP = 128f;      // 63 行
    static final float PROGRESSIVE_BLUR_DP = 4f;          // 40 行
    static final float PROGRESSIVE_TINT_INTENSITY = 0.8f; // 59 行
    static final float PROGRESSIVE_LABEL_SP = 16f;        // 67 行

    /** 着色：浅色主题白，深色主题 0xFF808080（27 行）。 */
    static int progressiveTint(boolean dark) {
        return dark ? 0xFF808080 : 0xFFFFFFFF;
    }

    /** GLSL 的 smoothstep，要求 e0 < e1：t = clamp((x − e0) / (e1 − e0), 0, 1)，返回 t²(3 − 2t)。 */
    static float smoothstep(float e0, float e1, float x) {
        float t = clamp((x - e0) / (e1 - e0), 0f, 1f);
        return t * t * (3f - 2f * t);
    }

    /**
     * 原版的遮罩（上实下虚）：着色器里是 smoothstep(size.y, size.y × 0.5, coord.y)（51-52 行），两个边界倒着写；
     * 引擎按主控的裁决改写成 1 − smoothstep(size.y × 0.5, size.y, coord.y)，逐点相等。y 从上往下数，h 是这一条的高。
     * 上半截是 1，从中线往下逐渐降到底边的 0。
     */
    static float maskAlpha(float y, float h) {
        return 1f - smoothstep(h * 0.5f, h, y);
    }

    /**
     * 倒过来的遮罩（上虚下实）：smoothstep(0, size.y × 0.5, coord.y)。**不是原版的**，是照 01 第 5.7 节的改法推导出来的，
     * 给输入条上沿用。它正好是原版那条上下翻过来：maskAlphaUp(y, h) = maskAlpha(h − y, h)。
     */
    static float maskAlphaUp(float y, float h) {
        return smoothstep(0f, h * 0.5f, y);
    }

    /**
     * 遮罩着色器最后一行（53 行）：mix(content × blurAlpha, tint × tintAlpha, tintIntensity)。
     * content、tint、out 都是乘过透明度的 r g b a 四个数；两处遮罩在原版里是同一个值，这里合成一个 a。
     */
    static void maskPixel(float[] content, float[] tint, float a, float intensity, float[] out) {
        for (int i = 0; i < 4; i++) out[i] = content[i] * a * (1f - intensity) + tint[i] * a * intensity;
    }

    // ================================================================= 悬浮栏（LiquidBottomTabs.kt 的底板那一层）和滚动卡片

    static final float BAR_HEIGHT_DP = 64f;               // LiquidBottomTabs.kt:183
    static final float BAR_PADDING_DP = 4f;               // 185 行
    static final float BAR_BLUR_DP = 8f;                  // 168 行
    static final float BAR_LENS_HEIGHT_DP = 24f;          // 169 行
    static final float BAR_LENS_AMOUNT_DP = 24f;          // 169 行

    /** 底板色：浅 0xFFFAFAFA @ 40%，深 0xFF121212 @ 40%（LiquidBottomTabs.kt:72-74）。 */
    static int barContainer(boolean dark) {
        return withAlpha(dark ? 0x121212 : 0xFAFAFA, 0.4f);
    }

    static final float CARD_RADIUS_DP = 32f;              // ScrollContainerContent.kt:40
    static final float CARD_HEIGHT_DP = 160f;             // 46 行
    static final float CARD_LENS_HEIGHT_DP = 16f;         // 43 行
    static final float CARD_LENS_AMOUNT_DP = 32f;         // 43 行

    // ================================================================= 随背后明暗变深浅（AdaptiveLuminanceGlassContent.kt）

    static final float ADAPTIVE_RADIUS_DP = 24f;          // 92 行
    static final float ADAPTIVE_SIZE_DP = 160f;           // 151 行
    static final float ADAPTIVE_SATURATION = 1.5f;        // 102 行
    static final float ADAPTIVE_LENS_HEIGHT_DP = 24f;     // 108 行；强度 = 短边的一半，开景深
    static final float ADAPTIVE_LABEL_SP = 16f;           // 157 行
    static final int ADAPTIVE_TWEEN_MS = 1000;            // 72、77 行
    static final float ADAPTIVE_BLUR_MID_DP = 8f, ADAPTIVE_BLUR_BRIGHT_DP = 16f, ADAPTIVE_BLUR_DARK_DP = 2f;    // 105-106 行

    /** 初值：浅色主题亮度 1（配黑字），深色主题 0（配白字）（50-55 行）。 */
    static float adaptiveInitial(boolean dark) {
        return dark ? 0f : 1f;
    }

    /**
     * 一组像素的平均亮度（57-68 行）：每个像素 0.2126 R + 0.7152 G + 0.0722 B（R、G、B 是 0..1，透明度不看），再求平均。
     * 原版是把背后那块缩成 5×5（不带过滤）读出 25 个像素；按 double 加，和原版一样。
     */
    static double averageLuminance(int[] argb, int count) {
        double sum = 0.0;
        for (int i = 0; i < count; i++) {
            int p = argb[i];
            float r = (p >> 16 & 0xFF) / 255f;
            float g = (p >> 8 & 0xFF) / 255f;
            float b = (p & 0xFF) / 255f;
            sum += 0.2126 * r + 0.7152 * g + 0.0722 * b;
        }
        return sum / count;
    }

    /** 字用黑还是白（71 行）：平均亮度 **大于** 0.5 用黑，否则（包括正好 0.5）用白。 */
    static boolean adaptiveBlackText(double luminance) {
        return luminance > 0.5f;
    }

    /** 94 行：l = lum × 2 − 1，再 l = sign(l) × l × l。−1（全黑）… +1（全白），中间地带变化小。 */
    static float adaptiveL(float luminance) {
        float it = luminance * 2f - 1f;
        return Math.signum(it) * it * it;
    }

    /** 96-98 行：背后偏亮 0.1 → 0.5，偏暗 0.1 → −0.2。 */
    static float adaptiveBrightness(float l) {
        return l > 0f ? GlassMath.lerp(0.1f, 0.5f, l) : GlassMath.lerp(0.1f, -0.2f, -l);
    }

    /** 99-101 行：背后偏亮 1 → 0，偏暗一直是 1。 */
    static float adaptiveContrast(float l) {
        return l > 0f ? GlassMath.lerp(1f, 0f, l) : 1f;
    }

    /** 104-107 行：背后偏亮 8dp → 16dp，偏暗 8dp → 2dp。三个参数是这三档换成像素之后的值（原版也是先换像素再插值）。 */
    static float adaptiveBlur(float l, float mid, float bright, float dark) {
        return l > 0f ? GlassMath.lerp(mid, bright, l) : GlassMath.lerp(mid, dark, -l);
    }

    /**
     * 字的颜色在黑白之间过渡时走的路（69-74 行的 Animatable(Color)）：Compose 的颜色动画是在 Oklab 色彩空间里插值的，
     * 黑白之间只有明度 L 在变（0 = 黑，1 = 白）。这里把 L 换回屏幕上的灰度 0..1：线性亮度 = L³，再套 sRGB 的传递曲线。
     * 所以过渡到一半时不是 50% 灰，而是约 39% 的灰（99/255）。
     */
    static float oklabToGray(float lightness) {
        float l = clamp(lightness, 0f, 1f);
        float linear = l * l * l;
        return linear <= 0.0031308f ? 12.92f * linear : 1.055f * (float) Math.pow(linear, 1.0 / 2.4) - 0.055f;
    }

    /** 上面那个的反函数：屏幕上的灰度 0..1 → Oklab 的明度。 */
    static float grayToOklab(float gray) {
        float g = clamp(gray, 0f, 1f);
        float linear = g <= 0.04045f ? g / 12.92f : (float) Math.pow((g + 0.055f) / 1.055f, 2.4);
        return (float) Math.cbrt(linear);
    }

    /** 灰度 0..1 → 不透明的 0xFFgggggg。 */
    static int grayColor(float gray) {
        int v = (int) (clamp(gray, 0f, 1f) * 255f + 0.5f);
        return 0xFF000000 | (v << 16) | (v << 8) | v;
    }

    // ================================================================= 控制中心（ControlCenterContent.kt）

    static final float CC_SPACING_DP = 16f;               // 67 行
    static final float CC_ITEM_DP = 68f;                  // 68 行
    static final float CC_TWO_SPAN_DP = CC_ITEM_DP * 2f + CC_SPACING_DP;      // 69 行 = 152
    static final float CC_RADIUS_DP = CC_ITEM_DP / 2f;    // 70 行 = 34（大格、长格也用这个圆角）
    static final float CC_INNER_DP = 56f;                 // 72 行：格子里的小圆钮
    static final float CC_ICON_SCALE = 0.8f;              // 74 行：小圆钮里的图标
    static final float CC_ICON_DP = 24f;                  // FlightIcon.kt:15-16
    static final float CC_TOP_DP = 80f;                   // 206 行
    static final float CC_LENS_HEIGHT_DP = 24f;           // 120 行，× 进度
    static final float CC_LENS_AMOUNT_DP = 48f;           // 121 行，× 进度；开景深
    static final float CC_HIGHLIGHT_FALLOFF = 2f;         // 103 行；角度 = 重力方向
    static final float CC_GRAVITY_INITIAL = 45f;          // UISensor.kt:36
    static final float CC_SHIFT_DP = 48f;                 // 110 行：出场时从上面 48dp 处落下来
    static final float CC_STRETCH = 0.1f;                 // 112-113 行
    static final float CC_BIG_GAP_EXTRA_DP = 32f;         // 131 行
    static final float CC_SMALL_GAP_EXTRA_DP = 16f;       // 141 行
    static final float CC_BACK_BLUR_DP = 4f;              // 197 行：背后整体模糊 4dp × 进度
    static final float CC_MAX_DRAG_PX = 1000f;            // 95 行：是**像素**，不是 dp
    static final float CC_STIFFNESS = 300f;               // 172、174、182 行
    static final float CC_OPEN_DAMPING = 0.5f, CC_OPEN_EPS = 0.5f / CC_MAX_DRAG_PX;      // 172 行：展开会过冲
    static final float CC_CLOSE_DAMPING = 1f, CC_CLOSE_EPS = 0.01f;                      // 174、182 行
    static final int CC_CONTAINER = 0x0D000000;           // 64 行：黑 @ 5%
    static final int CC_DIM = 0x66000000;                 // 65 行：黑 @ 40%
    static final int CC_INACTIVE = 0x33FFFFFF;            // 76 行：没开的小圆钮，白 @ 20%
    static final int CC_ICON = 0xFFFFFFFF;                // 80 行

    /** 过冲换算（ProgressConverter.kt:13-16）：(1 − e^(−|x|)) × x 的正负号。越拖越拖不动，永远到不了 ±1。 */
    static float convert(float x) {
        return (1f - (float) Math.exp(-Math.abs(x))) * Math.signum(x);
    }

    /** 显示用的进度（85-94 行）：没出头照原值，出了头的部分用 convert 压一下。 */
    static float ccProgress(float enter) {
        if (enter < 0f) return convert(enter);
        if (enter <= 1f) return enter;
        return 1f + convert(enter - 1f);
    }

    /** 过冲量：max(progress − 1, 0)。 */
    static float ccOver(float progress) {
        return Math.max(progress - 1f, 0f);
    }

    /** 过冲时格子横向除以、纵向乘以的那个数（112-113 行）。 */
    static float ccStretch(float progress) {
        return 1f + CC_STRETCH * ccOver(progress);
    }

    /** 格子往上偏多少像素（110 行）：−48dp × (1 − progress)。shift 是 48dp 换成的像素。 */
    static float ccTranslation(float progress, float shift) {
        return -shift * (1f - progress);
    }

    /** 行间距（126-145 行）：16dp 取整 + (额外 × 过冲量) 取整。spacing、extra 是像素。 */
    static int ccGap(float progress, float spacing, float extra) {
        return Math.round(spacing) + Math.round(extra * ccOver(progress));
    }

    /** 背后压暗的颜色（192 行）：黑，透明度 = 40% × safe。 */
    static int ccDim(float safe) {
        return withAlpha(0x000000, 102f / 255f * clamp(safe, 0f, 1f));
    }

    /** 松手后去哪（162-166 行）：往上甩 → 0，往下甩 → 1，没速度看过没过半。 */
    static float ccTarget(float velocity, float enter) {
        if (velocity < 0f) return 0f;
        if (velocity > 0f) return 1f;
        return enter < 0.5f ? 0f : 1f;
    }

    /** 重力方向的角度（UISensor.kt:53-54）：新值 = 旧值 × 0.5 + atan2(y, x) 换成角度 × 0.5。 */
    static float gravityAngle(float previous, float x, float y) {
        final float alpha = 0.5f;
        return previous * (1f - alpha) + (float) Math.atan2(y, x) * (180f / (float) Math.PI) * alpha;
    }

    // ================================================================= 两条缓动曲线

    /** Compose 的 EaseIn = 三次贝塞尔 (0.42, 0, 1, 1)：控制中心格子的透明度（111 行）。 */
    static float easeIn(float fraction) {
        return cubicBezier(0.42f, 0f, 1f, 1f, fraction);
    }

    /** Compose tween() 默认的 FastOutSlowInEasing = 三次贝塞尔 (0.4, 0, 0.2, 1)：亮度和字色那 1 秒的过渡（72、77 行）。 */
    static float fastOutSlowIn(float fraction) {
        return cubicBezier(0.4f, 0f, 0.2f, 1f, fraction);
    }

    /** 过 (0,0)、(x1,y1)、(x2,y2)、(1,1) 的三次贝塞尔缓动：给横坐标 fraction，返回纵坐标。0 和 1 以外原样返回。 */
    static float cubicBezier(float x1, float y1, float x2, float y2, float fraction) {
        if (!(fraction > 0f && fraction < 1f)) return fraction;
        // 横坐标随参数 t 单调，二分找 t
        double lo = 0.0, hi = 1.0, t = fraction;
        for (int i = 0; i < 40; i++) {
            double x = bezier(x1, x2, t);
            if (Math.abs(x - fraction) < 1e-7) break;
            if (x < fraction) lo = t;
            else hi = t;
            t = (lo + hi) * 0.5;
        }
        return (float) bezier(y1, y2, t);
    }

    private static double bezier(double a, double b, double t) {
        double u = 1.0 - t;
        return 3.0 * u * u * t * a + 3.0 * u * t * t * b + t * t * t;
    }
}
