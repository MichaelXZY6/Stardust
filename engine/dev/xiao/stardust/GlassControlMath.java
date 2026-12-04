/*
 * 这个文件里的数和公式照搬自 Kyant0/AndroidLiquidGlass（提交 e09a0cb，Apache License 2.0，Copyright 2025 Kyant）示例程序的
 *   app/src/commonMain/kotlin/com/kyant/backdrop/catalog/components/LiquidButton.kt、LiquidToggle.kt、LiquidSlider.kt、
 *   LiquidBottomTabs.kt、LiquidBottomTab.kt，以及 …/catalog/utils/InteractiveHighlight.kt、DampedDragAnimation.kt、ProgressConverter.kt。
 * 许可全文见工程根目录的 第三方许可.md。
 */
package dev.xiao.stardust;

/**
 * 玻璃控件里“只是算数”的那部分：原版的常数表（尺寸、弹簧、阈值）和每一条换算公式。不碰任何安卓类，电脑上直接测
 * （tools/glasscontroltest/run.sh）。用它的是 GlassTouch、GlassButton、GlassToggle、GlassSlider、GlassTabs。
 *
 * 约定：
 *   - 带 _DP 的常数是 dp，用的地方自己乘屏幕密度；公式里的长度参数全是像素（或者全是 dp，只要统一）。
 *   - 弹簧按 原工程的 Spring.config(刚度, 阻尼比) 的顺序存成 xxx_K、xxx_Z 两个数；原版写的是 spring(阻尼比, 刚度, 到位门槛)，顺序相反。
 *   - 每个常数后面括号里是原版的出处（文件:行号）。
 */
final class GlassControlMath {
    private GlassControlMath() {}

    // ================================================================= 弹簧表

    /** 跟手高光的按下进度：spring(0.5f, 300f, 0.001f)（utils/InteractiveHighlight.kt:27-28）。 */
    static final float HIGHLIGHT_PRESS_K = 300f, HIGHLIGHT_PRESS_Z = 0.5f, HIGHLIGHT_PRESS_EPS = 0.001f;
    /** 跟手高光的光斑位置：spring(0.5f, 300f, Offset.VisibilityThreshold)（同上 29-30）。门槛是 Compose 的像素默认值 0.5。 */
    static final float HIGHLIGHT_POSITION_K = 300f, HIGHLIGHT_POSITION_Z = 0.5f, HIGHLIGHT_POSITION_EPS = 0.5f;
    /** 珠子的位置值：spring(1f, 1000f, 门槛)（utils/DampedDragAnimation.kt:31-32）。门槛由各控件给。 */
    static final float DRAG_VALUE_K = 1000f, DRAG_VALUE_Z = 1f;
    /** “甩”的速度：spring(0.5f, 300f, 门槛 × 10)（同上 33-34）。 */
    static final float DRAG_VELOCITY_K = 300f, DRAG_VELOCITY_Z = 0.5f, DRAG_VELOCITY_EPS_TIMES = 10f;
    /** 珠子的按下进度：spring(1f, 1000f, 0.001f)（同上 35-36）。 */
    static final float DRAG_PRESS_K = 1000f, DRAG_PRESS_Z = 1f, DRAG_PRESS_EPS = 0.001f;
    /** 珠子横向缩放：spring(0.6f, 250f, 0.001f)（同上 37-38）。 */
    static final float DRAG_SCALE_X_K = 250f, DRAG_SCALE_X_Z = 0.6f;
    /** 珠子纵向缩放：spring(0.7f, 250f, 0.001f)（同上 39-40）。横竖阻尼不同，放大缩小时才有那点“果冻”感。 */
    static final float DRAG_SCALE_Y_K = 250f, DRAG_SCALE_Y_Z = 0.7f;
    static final float DRAG_SCALE_EPS = 0.001f;
    /** 标签栏整条的橡皮筋归零：spring(1f, 300f, 0.5f)（components/LiquidBottomTabs.kt:116-119）。 */
    static final float TABS_OFFSET_K = 300f, TABS_OFFSET_Z = 1f, TABS_OFFSET_EPS = 0.5f;

    /** 松手后珠子离目标不足“量程的 2.5%”才缩回去（utils/DampedDragAnimation.kt:97）。 */
    static final float RELEASE_FRACTION = 0.025f;

    // ================================================================= 跟手高光（utils/InteractiveHighlight.kt）

    /** 整块铺的那层白：白 @ 8% × 进度，相加（65-68 行）。 */
    static final float HIGHLIGHT_FLAT_ALPHA = 0.08f;
    /** 手指处那团光：白 @ 15% × 进度，相加（72 行）。 */
    static final float HIGHLIGHT_GLOW_ALPHA = 0.15f;
    /** 光团的半径 = 短边 × 1.5（73 行）。 */
    static final float HIGHLIGHT_RADIUS_TIMES = 1.5f;
    /** 着色器不可用时退成整块铺白 @ 25% × 进度（84-89 行）。 */
    static final float HIGHLIGHT_FALLBACK_ALPHA = 0.25f;

    // ================================================================= 按钮（components/LiquidButton.kt）

    static final float BUTTON_HEIGHT_DP = 48f;            // 116 行
    static final float BUTTON_PADDING_DP = 16f;           // 117 行：左右内边距
    static final float BUTTON_SPACING_DP = 8f;            // 118 行：内容之间
    static final float BUTTON_BLUR_DP = 2f;               // 60 行
    static final float BUTTON_LENS_HEIGHT_DP = 12f;       // 61 行：折射带宽
    static final float BUTTON_LENS_AMOUNT_DP = 24f;       // 61 行：折射强度
    static final float BUTTON_GROW_DP = 4f;               // 69、77 行：按实了整体长高 4dp；拉伸也用这个数
    static final float BUTTON_FOLLOW = 0.05f;             // 72 行：跟着手指走 5%
    static final float BUTTON_TINT_ALPHA = 0.75f;         // 94 行（引擎的 tint 已经是这个数，这里只是记一笔）
    static final float BUTTON_TEXT_SP = 15f;              // destinations/ButtonsContent.kt:28
    static final int BUTTON_SURFACE = 0x4DFFFFFF;         // 浅色面：白 @ 30%（ButtonsContent.kt:34）
    static final int BUTTON_TINT_BLUE = 0xFF0088FF;       // ButtonsContent.kt:44
    static final int BUTTON_TINT_ORANGE = 0xFFFF8D28;     // ButtonsContent.kt:54

    // ================================================================= 珠子（开关、滑块共用；LiquidToggle.kt / LiquidSlider.kt）

    static final float THUMB_WIDTH_DP = 40f, THUMB_HEIGHT_DP = 24f;          // Toggle 200、Slider 209
    static final float THUMB_PRESSED_SCALE = 1.5f;                          // Toggle 75、Slider 83
    static final float THUMB_BLUR_DP = 8f;                                  // Toggle 160、Slider 169：× (1 − 进度)
    static final float THUMB_HIGHLIGHT_SHRINK = 1.5f;                       // Toggle 170-171：环境高光的宽和模糊都除以 1.5
    static final float THUMB_SHADOW_DP = 4f;                                // Toggle 177：外阴影半径
    static final int THUMB_SHADOW = 0x0D000000;                             // Toggle 178：黑 @ 5%
    static final float THUMB_INNER_SHADOW_DP = 4f;                          // Toggle 184：× 进度
    static final float SHRINK_START_X = 2f / 3f, SHRINK_START_Y = 0f;       // Toggle 150-151：透过珠子看轨道，进度 0 时的倍数
    /** “甩”的形变：横向除以 (1 − 夹(v × 0.75))，纵向乘 (1 − 夹(v × 0.25))，夹在 ±0.2（Toggle 192-193）。 */
    static final float FLING_X = 0.75f, FLING_Y = 0.25f, FLING_LIMIT = 0.2f;

    // ---- 开关（components/LiquidToggle.kt）----
    static final float TOGGLE_WIDTH_DP = 64f, TOGGLE_HEIGHT_DP = 28f;       // 129 行
    static final float TOGGLE_PADDING_DP = 2f;                              // 136 行：珠子离轨道左边
    static final float TOGGLE_DRAG_DP = 20f;                                // 64 行：可滑动距离
    static final float TOGGLE_LENS_HEIGHT_DP = 5f, TOGGLE_LENS_AMOUNT_DP = 10f;   // 162-163 行：× 进度，开色散
    static final float TOGGLE_SHRINK = 0.75f;                               // 150-151 行：透过珠子看轨道，按实时的倍数
    static final float TOGGLE_FLING_DIVISOR = 50f;                          // 191 行
    static final float TOGGLE_THRESHOLD = 0.001f;                           // 73 行
    static final int TOGGLE_ON_LIGHT = 0xFF34C759, TOGGLE_ON_DARK = 0xFF30D158;       // 56-57 行
    static final int TOGGLE_OFF_LIGHT = 0x33787878, TOGGLE_OFF_DARK = 0x5C787880;     // 59-60 行：@ 20%、@ 36%

    // ---- 滑块（components/LiquidSlider.kt）----
    static final float SLIDER_TRACK_DP = 6f;                                // 127、135 行
    static final float SLIDER_LENS_HEIGHT_DP = 10f, SLIDER_LENS_AMOUNT_DP = 14f;      // 171-172 行
    static final float SLIDER_SHRINK = 1f;                                  // 159-160 行
    static final float SLIDER_FLING_DIVISOR = 10f;                          // 200 行
    static final int SLIDER_ON_LIGHT = 0xFF0088FF, SLIDER_ON_DARK = 0xFF0091FF;       // 59-60 行
    static final int SLIDER_OFF_LIGHT = 0x33787878, SLIDER_OFF_DARK = 0x5C787880;     // 62-63 行

    // ================================================================= 标签栏（components/LiquidBottomTabs.kt、LiquidBottomTab.kt）

    static final float TABS_HEIGHT_DP = 64f;              // 183 行
    static final float TABS_PADDING_DP = 4f;              // 185、224、233 行
    static final float TABS_BLOCK_HEIGHT_DP = 56f;        // 222、284 行
    static final float TABS_PRESSED_SCALE = 78f / 56f;    // 109 行
    static final float TABS_BLUR_DP = 8f;                 // 171、209 行
    static final float TABS_LENS_DP = 24f;                // 172、211-212 行：带宽和强度都是它
    static final float TABS_PANEL_GROW_DP = 16f;          // 176 行：按住时整条放大到 1 + 16dp / 总宽
    static final float TABS_BLOCK_LENS_HEIGHT_DP = 10f, TABS_BLOCK_LENS_AMOUNT_DP = 14f;   // 247-248 行
    static final float TABS_BLOCK_INNER_SHADOW_DP = 8f;   // 263 行
    static final float TABS_FLING_DIVISOR = 10f;          // 270 行
    static final float TABS_RUBBER_DP = 4f;               // 92 行：整条橡皮筋最多挪这么多
    static final float TABS_CONTENT_SCALE = 1.2f;         // 192 行：染色副本里的图标和字按住时放大到这么多
    static final float TABS_SPACING_DP = 2f;              // LiquidBottomTab.kt:45：图标和字的间距
    static final float TABS_ICON_DP = 28f, TABS_TEXT_SP = 12f;      // destinations/BottomTabsContent.kt:53、58
    static final float TABS_THRESHOLD = 0.001f;           // 107 行
    static final float TABS_BLOCK_REST_ALPHA = 0.1f;      // 277-278 行：选中块平时的底色，黑或白 @ 10%
    static final float TABS_BLOCK_PRESSED_ALPHA = 0.03f;  // 281 行：按住时黑 @ 3%
    static final int TABS_ACCENT_LIGHT = 0xFF0088FF, TABS_ACCENT_DARK = 0xFF0091FF;        // 70-71 行
    static final int TABS_CONTAINER_LIGHT = 0x66FAFAFA, TABS_CONTAINER_DARK = 0x66121212;  // 73-74 行：@ 40%

    // ================================================================= 引擎的默认阴影（留边要用；数在 GlassSurface 里，这里只是抄一份来算）

    static final float SHADOW_DP = 24f, SHADOW_DY_DP = 4f;          // shadow/Shadow.kt:14-16：24dp、往下 24/6

    /** 系统规定的最小可点尺寸（Compose 的 minimumTouchTargetSize，安卓上是 48dp）：比它小的东西，点在它周围这么大的范围里也算点中。 */
    static final float MIN_TOUCH_DP = 48f;

    // ================================================================= 小工具

    /** 和 Compose 的 lerp 一样：(1 − t) × a + t × b，不夹 t。 */
    static float lerp(float a, float b, float t) {
        return (1f - t) * a + t * b;
    }

    static float clamp(float v, float min, float max) {
        return v < min ? min : (v > max ? max : v);
    }

    private static float sign(float v) {
        return v > 0f ? 1f : (v < 0f ? -1f : 0f);
    }

    // ================================================================= 按钮的形变（components/LiquidButton.kt:63-87）

    /** 基础缩放：lerp(1, 1 + 4dp / 高, 进度)。进度会过冲（阻尼比 0.5），原版不夹，这里也不夹。 */
    static float buttonScale(float progress, float height, float grow) {
        return lerp(1f, 1f + grow / height, progress);
    }

    /** 被手指“粘”着走：短边 × tanh(0.05 × 位移 / 短边)。最多走“短边”那么远。 */
    static float buttonShift(float offset, float minDimension) {
        if (minDimension <= 0f) return 0f;
        return minDimension * (float) Math.tanh(BUTTON_FOLLOW * offset / minDimension);
    }

    /** 朝拖的方向拉长（横向）：基础缩放 + (4dp / 高) × |cos(角度) × 位移x / 长边| × min(宽 / 高, 1)。没有上限。 */
    static float buttonScaleX(float scale, float offsetX, float offsetY, float width, float height, float grow) {
        float max = Math.max(width, height);
        if (max <= 0f || height <= 0f) return scale;
        float angle = (float) Math.atan2(offsetY, offsetX);
        return scale + grow / height * Math.abs((float) Math.cos(angle) * offsetX / max) * Math.min(width / height, 1f);
    }

    /** 朝拖的方向拉长（纵向）：基础缩放 + (4dp / 高) × |sin(角度) × 位移y / 长边| × min(高 / 宽, 1)。 */
    static float buttonScaleY(float scale, float offsetX, float offsetY, float width, float height, float grow) {
        float max = Math.max(width, height);
        if (max <= 0f || width <= 0f || height <= 0f) return scale;
        float angle = (float) Math.atan2(offsetY, offsetX);
        return scale + grow / height * Math.abs((float) Math.sin(angle) * offsetY / max) * Math.min(height / width, 1f);
    }

    // ================================================================= 珠子

    /** “甩”的横向形变（LiquidToggle.kt:191-192）：缩放 ÷ (1 − 夹(速度 ÷ 除数 × 0.75, −0.2, 0.2))。速度的单位是“每秒几个量程”。 */
    static float flingScaleX(float scaleX, float velocity, float divisor) {
        return scaleX / (1f - clamp(velocity / divisor * FLING_X, -FLING_LIMIT, FLING_LIMIT));
    }

    /** “甩”的纵向形变（同上 193 行）：缩放 × (1 − 夹(速度 ÷ 除数 × 0.25, −0.2, 0.2))。 */
    static float flingScaleY(float scaleY, float velocity, float divisor) {
        return scaleY * (1f - clamp(velocity / divisor * FLING_Y, -FLING_LIMIT, FLING_LIMIT));
    }

    /** 透过珠子看到的轨道横向缩到多少：lerp(2/3, 按实时的倍数, 进度)（LiquidToggle.kt:150、LiquidSlider.kt:159）。 */
    static float shrinkX(float progress, float pressed) {
        return lerp(SHRINK_START_X, pressed, progress);
    }

    /** 纵向：lerp(0, 按实时的倍数, 进度)（LiquidToggle.kt:151、LiquidSlider.kt:160）。 */
    static float shrinkY(float progress, float pressed) {
        return lerp(SHRINK_START_Y, pressed, progress);
    }

    /** 位置值在量程里走了多少（utils/DampedDragAnimation.kt:58）。 */
    static float progress(float value, float start, float end) {
        return end == start ? 0f : (value - start) / (end - start);
    }

    /** 松手后“离目标多近才缩回去”的距离（utils/DampedDragAnimation.kt:97）。 */
    static float releaseThreshold(float start, float end) {
        return (end - start) * RELEASE_FRACTION;
    }

    // ---- 开关 ----

    /** 珠子左边离轨道左边多远：lerp(2dp, 2dp + 20dp, 位置值)（LiquidToggle.kt:136-139）。 */
    static float toggleThumbX(float fraction, float padding, float dragWidth) {
        return lerp(padding, padding + dragWidth, fraction);
    }

    /** 拖动：位置 += 手指横向位移 ÷ 20dp，夹在 0–1（LiquidToggle.kt:91-93）。 */
    static float toggleDrag(float fraction, float dx, float dragWidth) {
        return clamp(fraction + dx / dragWidth, 0f, 1f);
    }

    /** 松手落在哪头（LiquidToggle.kt:78-85）：拖过就看过没过半；没拖过（点了一下）就取反。返回 0 或 1。 */
    static float toggleSettle(boolean didDrag, float target, boolean selected) {
        if (didDrag) return target >= 0.5f ? 1f : 0f;
        return selected ? 0f : 1f;
    }

    // ---- 滑块 ----

    /** 珠子左边的位置：轨道宽 × 进度 − 珠子宽 / 2，夹在 [−珠子宽 / 4, 轨道宽 − 珠子宽 × 3 / 4]（LiquidSlider.kt:149-151）。 */
    static float sliderThumbX(float progress, float trackWidth, float thumbWidth) {
        return clamp(-thumbWidth / 2f + trackWidth * progress, -thumbWidth / 4f, trackWidth - thumbWidth * 3f / 4f);
    }

    /** 已选段的宽：轨道宽 × 进度，四舍五入到整像素（LiquidSlider.kt:138）。 */
    static int sliderActiveWidth(float progress, int trackWidth) {
        return Math.round(trackWidth * progress);
    }

    /** 拖珠子：值 = 目标值 + 量程 × 手指横向位移 ÷ 轨道宽，夹在量程里（LiquidSlider.kt:94-97）。 */
    static float sliderDrag(float target, float dx, float trackWidth, float start, float end) {
        return clamp(target + (end - start) * (dx / trackWidth), start, end);
    }

    /** 点轨道：值 = 起点 + 量程 × 点的位置 ÷ 轨道宽，夹在量程里（LiquidSlider.kt:118-122）。 */
    static float sliderTap(float x, float trackWidth, float start, float end) {
        return clamp(start + (end - start) * (x / trackWidth), start, end);
    }

    // ---- 标签栏 ----

    /** 单个标签的宽：(总宽 − 8dp) ÷ 标签数（LiquidBottomTabs.kt:83-85）。padding 是单边的 4dp。 */
    static float tabWidth(float width, float padding, int count) {
        return (width - padding * 2f) / count;
    }

    /** 整条的橡皮筋位移：4dp × 方向 × 缓出曲线(|拖了多远 ÷ 总宽|)，比值先夹在 ±1（LiquidBottomTabs.kt:88-95）。 */
    static float tabsPanelOffset(float dragged, float width, float rubber) {
        if (width <= 0f) return 0f;
        float fraction = clamp(dragged / width, -1f, 1f);
        return rubber * sign(fraction) * easeOut(Math.abs(fraction));
    }

    /** 按住时整条底板放大到：lerp(1, 1 + 16dp / 总宽, 进度)（LiquidBottomTabs.kt:175-178）。 */
    static float tabsPanelScale(float progress, float width, float grow) {
        return width <= 0f ? 1f : lerp(1f, 1f + grow / width, progress);
    }

    /** 染色副本里图标和字的放大：lerp(1, 1.2, 进度)（LiquidBottomTabs.kt:191-193）。 */
    static float tabsContentScale(float progress) {
        return lerp(1f, TABS_CONTENT_SCALE, progress);
    }

    /** 选中块左边的位置（不含 4dp 的内边距）：位置值 × 单个标签宽 + 橡皮筋位移（LiquidBottomTabs.kt:235-236）。 */
    static float tabsBlockX(float value, float tabWidth, float panelOffset) {
        return value * tabWidth + panelOffset;
    }

    /** 底板上那团光的横坐标：(位置值 + 0.5) × 单个标签宽 + 橡皮筋位移（LiquidBottomTabs.kt:153）。原版就没有加那 4dp 的内边距。 */
    static float tabsHighlightX(float value, float tabWidth, float panelOffset) {
        return (value + 0.5f) * tabWidth + panelOffset;
    }

    /** 拖选中块：位置值 = 目标值 + 手指横向位移 ÷ 单个标签宽，夹在 0 … 标签数 − 1（LiquidBottomTabs.kt:123-126）。 */
    static float tabsDrag(float target, float dx, float tabWidth, int count) {
        return clamp(target + dx / tabWidth, 0f, count - 1f);
    }

    /** 松手吸附到最近的标签（LiquidBottomTabs.kt:112）：四舍五入，夹在 0 … 标签数 − 1。 */
    static int tabsSnap(float target, int count) {
        int i = Math.round(target);
        return i < 0 ? 0 : Math.min(i, count - 1);
    }

    // ================================================================= 曲线

    /**
     * Compose 的 EaseOut = CubicBezierEasing(0, 0, 0.58, 1)：先解出横坐标等于 x 的参数 t，再取纵坐标。
     * 横坐标对 t 单调，二分 40 次，精度远小于一个像素。
     */
    static float easeOut(float x) {
        if (x <= 0f) return 0f;
        if (x >= 1f) return 1f;
        return cubicBezier(0f, 0f, 0.58f, 1f, x);
    }

    static float cubicBezier(float x1, float y1, float x2, float y2, float x) {
        double lo = 0.0, hi = 1.0;
        for (int i = 0; i < 40; i++) {
            double mid = (lo + hi) * 0.5;
            if (bezier(x1, x2, mid) < x) lo = mid;
            else hi = mid;
        }
        return (float) bezier(y1, y2, (lo + hi) * 0.5);
    }

    /** 起点 0、终点 1、两个控制点 a、b 的三次贝塞尔在 t 处的值。 */
    private static double bezier(double a, double b, double t) {
        double u = 1.0 - t;
        return 3.0 * u * u * t * a + 3.0 * u * t * t * b + t * t * t;
    }

    /** 过冲换算（utils/ProgressConverter.kt:13-16）：(1 − e^(−|x|)) × x 的正负号。越拖越拖不动，永远到不了 ±1。控制中心用。 */
    static float overscroll(float progress) {
        return (1f - (float) Math.exp(-Math.abs(progress))) * sign(progress);
    }

    // ================================================================= 测速（Compose 的 VelocityTracker 用的那一种算法）

    /** 一次最多看 20 个点、只看最近 100 毫秒、相邻两个点隔了 40 毫秒以上就认为中间停过；至少 3 个点才算得出速度。 */
    static final int VELOCITY_HISTORY = 20, VELOCITY_MIN_SAMPLES = 3;
    static final float VELOCITY_HORIZON_MS = 100f, VELOCITY_STOPPED_MS = 40f;

    /**
     * 对 n 个（时间, 位置）点做二次曲线的最小二乘拟合，返回曲线在“时间 = 0”处的斜率（单位：位置 / 时间）。
     * 调用方把最新那个点的时间记成 0、更早的记成负数，所以这就是“现在”的速度。拟合不出来（点都挤在同一时刻）返回 0。
     */
    static float lsq2Slope(float[] time, float[] value, int n) {
        if (n < VELOCITY_MIN_SAMPLES) return 0f;
        double s0 = n, s1 = 0, s2 = 0, s3 = 0, s4 = 0, t0 = 0, t1 = 0, t2 = 0;
        for (int i = 0; i < n; i++) {
            double t = time[i], v = value[i], tt = t * t;
            s1 += t;
            s2 += tt;
            s3 += tt * t;
            s4 += tt * tt;
            t0 += v;
            t1 += t * v;
            t2 += tt * v;
        }
        // 正规方程 [s0 s1 s2; s1 s2 s3; s2 s3 s4] · [c0 c1 c2]ᵀ = [t0 t1 t2]ᵀ，用克莱姆法则解 c1
        double det = s0 * (s2 * s4 - s3 * s3) - s1 * (s1 * s4 - s3 * s2) + s2 * (s1 * s3 - s2 * s2);
        double scale = Math.abs(s0 * s2 * s4);
        if (!(Math.abs(det) > 1e-9 * Math.max(scale, 1e-12))) return 0f;
        double det1 = s0 * (t1 * s4 - s3 * t2) - t0 * (s1 * s4 - s3 * s2) + s2 * (s1 * t2 - t1 * s2);
        return (float) (det1 / det);
    }

    // ================================================================= 颜色（开关的轨道在两种颜色之间过渡）

    /**
     * 和 Compose 的 lerp(Color, Color, fraction) 一样：两头先换进 Oklab，四个分量（亮度、a、b、透明度）各自线性插值，再换回来
     *（LiquidToggle.kt:127 的 lerp(trackColor, accentColor, fraction)）。颜色是普通的 0xAARRGGBB，不预乘。
     */
    static int lerpColor(int from, int to, float t) {
        if (t <= 0f) return from;
        if (t >= 1f) return to;
        double[] a = LAB_A, b = LAB_B;
        toOklab(from, a);
        toOklab(to, b);
        double l = a[0] + (b[0] - a[0]) * t, m = a[1] + (b[1] - a[1]) * t, s = a[2] + (b[2] - a[2]) * t;
        double alpha = ((from >>> 24) + ((to >>> 24) - (from >>> 24)) * (double) t) / 255.0;
        // Oklab → 线性 sRGB（Björn Ottosson 给的那两张矩阵）
        double l_ = l + 0.3963377774 * m + 0.2158037573 * s;
        double m_ = l - 0.1055613458 * m - 0.0638541728 * s;
        double s_ = l - 0.0894841775 * m - 1.2914855480 * s;
        l_ = l_ * l_ * l_;
        m_ = m_ * m_ * m_;
        s_ = s_ * s_ * s_;
        double r = 4.0767416621 * l_ - 3.3077115913 * m_ + 0.2309699292 * s_;
        double g = -1.2684380046 * l_ + 2.6097574011 * m_ - 0.3413193965 * s_;
        double bl = -0.0041960863 * l_ - 0.7034186147 * m_ + 1.7076147010 * s_;
        return (channel(alpha) << 24) | (channel(encode(r)) << 16) | (channel(encode(g)) << 8) | channel(encode(bl));
    }

    private static final double[] LAB_A = new double[3], LAB_B = new double[3];

    private static void toOklab(int argb, double[] out) {
        double r = decode(((argb >> 16) & 0xFF) / 255.0), g = decode(((argb >> 8) & 0xFF) / 255.0), b = decode((argb & 0xFF) / 255.0);
        double l = Math.cbrt(0.4122214708 * r + 0.5363325363 * g + 0.0514459929 * b);
        double m = Math.cbrt(0.2119034982 * r + 0.6806995451 * g + 0.1073969566 * b);
        double s = Math.cbrt(0.0883024619 * r + 0.2817188376 * g + 0.6299787005 * b);
        out[0] = 0.2104542553 * l + 0.7936177850 * m - 0.0040720468 * s;
        out[1] = 1.9779984951 * l - 2.4285922050 * m + 0.4505937099 * s;
        out[2] = 0.0259040371 * l + 0.7827717662 * m - 0.8086757660 * s;
    }

    /** sRGB 的 0..1 → 线性光。 */
    private static double decode(double c) {
        return c <= 0.04045 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4);
    }

    /** 线性光 → sRGB 的 0..1。 */
    private static double encode(double c) {
        if (c <= 0.0) return 0.0;
        if (c >= 1.0) return 1.0;
        return c <= 0.0031308 ? c * 12.92 : 1.055 * Math.pow(c, 1.0 / 2.4) - 0.055;
    }

    private static int channel(double v) {
        int i = (int) (v * 255.0 + 0.5);
        return i < 0 ? 0 : Math.min(i, 255);
    }

    /** 把透明度（0..1，夹过）换到一个不透明的颜色上：rgb 取自 argb，透明度 = round(255 × alpha)。 */
    static int withAlpha(int rgb, float alpha) {
        int a = Math.round(clamp(alpha, 0f, 1f) * 255f);
        return (rgb & 0x00FFFFFF) | (a << 24);
    }

    // ================================================================= 点没点中

    // “点在不在胶囊里”搬到 GlassShape.contains 去了：原版的胶囊是连续曲率的，点没点中要按那条轮廓算（测试在 tools/glassshapetest）。

    /**
     * Compose 找“点中了谁”的规矩，用在一个 w × h 的矩形上（左上角是原点）：
     *   返回 −1 = 直接点中；返回 ≥ 0 = 没点中，但这块东西比“最小可点尺寸”小，点落在它补出来的那一圈里（数值是离边的距离的平方，
     *   几样东西都是这种情况时离得近的赢）；返回正无穷 = 没点中。
     */
    static float hitDistance(float px, float py, float w, float h, float minTouch) {
        if (px >= 0f && py >= 0f && px < w && py < h) return -1f;
        if (w >= minTouch && h >= minTouch) return Float.POSITIVE_INFINITY;
        float padX = Math.max(0f, (minTouch - w) / 2f), padY = Math.max(0f, (minTouch - h) / 2f);
        float dx = Math.max(0f, px < 0f ? -px : px - w), dy = Math.max(0f, py < 0f ? -py : py - h);
        if ((padX > 0f || padY > 0f) && dx <= padX && dy <= padY) return dx * dx + dy * dy;
        return Float.POSITIVE_INFINITY;
    }

    /** 按着不放的时候手指挪出去没有（Compose 的点击：挪出“矩形 + 最小可点尺寸补出来的那一圈”就不算点击了）。 */
    static boolean outOfBounds(float px, float py, float w, float h, float minTouch) {
        float padX = Math.max(0f, (minTouch - w) / 2f), padY = Math.max(0f, (minTouch - h) / 2f);
        return px < -padX || px > w + padX || py < -padY || py > h + padY;
    }

    /** 同上，横竖各给一个最小范围（按钮的 hitArea 比 48dp 大时用）。 */
    static boolean outOfBounds(float px, float py, float w, float h, float minW, float minH) {
        float padX = Math.max(0f, (minW - w) / 2f), padY = Math.max(0f, (minH - h) / 2f);
        return px < -padX || px > w + padX || py < -padY || py > h + padY;
    }

    /**
     * 按下的点落没落在“以看得见的那块为中心、至少 hitW × hitH 的矩形”里（玻璃自己的坐标）。hitW、hitH 不大于 0 的那一边不扩。
     * GlassButton.hitArea 用：图标键换成 44dp 的圆以后，原来方格子四角、比圆大的那一圈照样接得住（修正那一轮加的，原版没有）。
     */
    static boolean inHitArea(float px, float py, float w, float h, float hitW, float hitH) {
        if (hitW <= 0f && hitH <= 0f) return false;
        float padX = Math.max(0f, (hitW - w) / 2f), padY = Math.max(0f, (hitH - h) / 2f);
        return px >= -padX && px <= w + padX && py >= -padY && py <= h + padY;
    }

    static final int HIT_NONE = 0, HIT_THUMB = 1, HIT_TRACK = 2;

    /**
     * 滑块上按下的那一点归谁：珠子盖在轨道上面，直接点中珠子归珠子；否则直接点中轨道那条 6dp 的线归轨道；
     * 两样都只是“落在补出来的那一圈里”时离得近的赢，一样近归珠子（它在上面，先被问到）。
     * 参数都是以各自左上角为原点的坐标和尺寸。
     */
    static int sliderHit(float thumbPx, float thumbPy, float thumbW, float thumbH,
                         float trackPx, float trackPy, float trackW, float trackH, float minTouch) {
        float thumb = hitDistance(thumbPx, thumbPy, thumbW, thumbH, minTouch);
        if (thumb < 0f) return HIT_THUMB;
        float track = hitDistance(trackPx, trackPy, trackW, trackH, minTouch);
        if (track < 0f) return HIT_TRACK;
        if (Float.isInfinite(thumb) && Float.isInfinite(track)) return HIT_NONE;
        return thumb <= track ? HIT_THUMB : HIT_TRACK;
    }

    // ================================================================= 这次触摸归谁（原工程自己的规矩，原版没有；第三步卡裁决 9）

    /**
     * “会滚的页面”方式下，按下之后等这么久（毫秒）：这段时间里手指明显顺着页面滚的方向划走，算划页面；没划走，归控件。
     * iOS 滚动视图的默认延迟就是这个数；主控定的，作者觉得不对再调。
     */
    static final long SCROLL_AWARE_DELAY_MS = 150L;

    /** touchIntent 的三种结果：还看不出来（接着等）/ 归控件（接住，一直到抬手）/ 划页面（控件这次不亮、不动、不回调，让给上级）。 */
    static final int TOUCH_UNDECIDED = 0, TOUCH_CONTROL = 1, TOUCH_PAGE = 2;

    /**
     * “会滚的页面”方式下，手指落在控件上之后这次触摸归谁。只在“还没定”的那段时间里问；一旦定了就不再改。
     *   dx, dy      手指从按下点到现在挪了多少（像素，屏幕坐标）
     *   slop        系统的触摸门槛（ViewConfiguration.getScaledTouchSlop()）
     *   elapsedMs   从按下到现在过了多久
     *   pageScrollsHorizontally   页面是横着滚的（强关那一排）给 true：下面说的“竖”“横”对调
     * 规矩（按先后）：
     *   1. 已经过了 150 毫秒 → 归控件（按住了再拖，上级抢不走）。
     *   2. 150 毫秒之内，竖向位移超过门槛、而且比横向大 → 划页面。
     *   3. 150 毫秒之内，横向位移超过门槛、而且不比竖向小 → 归控件（明摆着是在拨控件，不用等满 150 毫秒）。
     *   4. 其余（还没挪出门槛）→ 接着等。
     */
    static int touchIntent(float dx, float dy, float slop, long elapsedMs, boolean pageScrollsHorizontally) {
        if (elapsedMs > SCROLL_AWARE_DELAY_MS) return TOUCH_CONTROL;
        final float along = Math.abs(pageScrollsHorizontally ? dx : dy), across = Math.abs(pageScrollsHorizontally ? dy : dx);
        if (along > slop && along > across) return TOUCH_PAGE;
        if (across > slop && across >= along) return TOUCH_CONTROL;
        return TOUCH_UNDECIDED;
    }

    /** 开关收到“取消”时回哪头：这次按下之前是开着的回 1，关着的回 0——不看拖到了哪、不取反。 */
    static float toggleCancel(boolean selected) {
        return selected ? 1f : 0f;
    }

    // ================================================================= 没变就不重录（性能第三段；不是原版的东西）

    /**
     * 一串“决定这次会怎么画”的数，和上次留下的那一串比。轨道层、标签栏副本层用它判断要不要重录（GlassTouch.Kept）。
     *   key.begin().add(…).add(…);  if (!key.same()) { 重录;  key.keep(); }
     * 整数原样比；浮点数按位比（NaN 和自己相同；+0 和 −0 算不同——宁可多录一次，不能少录）。
     * 个数和上次不一样、或者装不下（超过 capacity）都算不同。从没 keep 过、或者 forget 之后，算不同。静止时不产生对象。
     */
    static final class Key {
        private int[] now, kept;
        private int n, keptN = -1;

        Key(int capacity) {
            now = new int[capacity];
            kept = new int[capacity];
        }

        Key begin() {
            n = 0;
            return this;
        }

        Key add(int v) {
            if (n < now.length) now[n] = v;
            n++;
            return this;
        }

        Key add(float v) {
            return add(Float.floatToRawIntBits(v));
        }

        boolean same() {
            if (n != keptN || n > now.length) return false;
            for (int i = 0; i < n; i++) if (now[i] != kept[i]) return false;
            return true;
        }

        /** 记下这一串（刚照它录完）。装不下的那种不记：下次还是算不同。 */
        void keep() {
            if (n > now.length) {
                keptN = -1;
                return;
            }
            final int[] t = kept;
            kept = now;
            now = t;
            keptN = n;
        }

        void forget() {
            keptN = -1;
        }
    }

    // ================================================================= 自带的透明留边（开工卡“主控的裁决”第 6 条）

    /** “甩”的时候横向最多拉长到 1 / (1 − 0.2) = 1.25 倍，纵向最多 1 + 0.2 = 1.2 倍（往回甩时）。 */
    static final float FLING_MAX_X = 1f / (1f - FLING_LIMIT), FLING_MAX_Y = 1f + FLING_LIMIT;
    /** 阻尼比 0.5 的弹簧冲过头的比例：e^(−π × 0.5 / √(1 − 0.25)) ≈ 16.3%。按钮的按下进度最多到 1.163。 */
    static final float HIGHLIGHT_OVERSHOOT = 1f + (float) Math.exp(-Math.PI * 0.5 / Math.sqrt(0.75));
    /** 按钮的留边按“按住拖出去不超过这么远”算；拖得更远时拉伸没有上限，阴影最外面那点会被切。 */
    static final float BUTTON_DRAG_BUDGET_DP = 100f;
    /** 按钮的留边按“按钮不宽于这么多”算（越宽，同样的放大倍数往外长得越多）。 */
    static final float BUTTON_WIDTH_BUDGET_DP = 280f;
    /** 标签栏的留边按“每格不宽于这么多”算（选中块越宽，放大后往外探得越多）。乘上整体的缩小倍数。 */
    static final float TABS_CELL_BUDGET_DP = 120f;

    /** 阴影最远伸到形状外面多远：2 × 模糊半径 + |偏移|（和 GlassMath.shadowReach 同一个算法）。 */
    static float shadowReach(float radius, float offset) {
        return radius * 2f + Math.abs(offset);
    }

    /**
     * 珠子横向要留多少：(珠子半宽 + 阴影外铺) × 按住的倍数 × 甩的最大拉长 − 珠子中心离“看得见的那块”左右边最近的距离。
     * 开关：(20 + 8) × 1.5 × 1.25 − 22 = 30.5dp；滑块：(20 + 8) × 1.5 × 1.25 − 10 = 42.5dp。
     */
    static float thumbOutsetX(float nearestCenter) {
        return (THUMB_WIDTH_DP / 2f + shadowReach(THUMB_SHADOW_DP, 0f)) * THUMB_PRESSED_SCALE * FLING_MAX_X - nearestCenter;
    }

    /**
     * 珠子纵向要留多少（上下取大的那个，留成一样，这样看得见的那块正好在视图正中）：
     * (珠子半高 + 阴影外铺含往下的偏移) × 按住的倍数 × 甩的最大拉高 − 珠子中心离上下边的距离。
     * 开关：(12 + 8 + 0.67) × 1.5 × 1.2 − 14 = 23.2dp；滑块：(12 + 8 + 0.67) × 1.5 × 1.2 − 12 = 25.2dp。
     */
    static float thumbOutsetY(float centerY) {
        return (THUMB_HEIGHT_DP / 2f + shadowReach(THUMB_SHADOW_DP, THUMB_SHADOW_DP / 6f)) * THUMB_PRESSED_SCALE * FLING_MAX_Y - centerY;
    }

    static float toggleOutsetX() {
        return thumbOutsetX(TOGGLE_PADDING_DP + THUMB_WIDTH_DP / 2f);
    }

    static float toggleOutsetY() {
        return thumbOutsetY(TOGGLE_HEIGHT_DP / 2f);
    }

    static float sliderOutsetX() {
        return thumbOutsetX(THUMB_WIDTH_DP / 4f);          // 珠子最多探出去四分之一，中心离边 10dp
    }

    static float sliderOutsetY() {
        return thumbOutsetY(THUMB_HEIGHT_DP / 2f);         // 看得见的那块就是珠子那么高（24dp）
    }

    /** 按钮按住时最大的缩放倍数（留边用）：1 + (4dp / 高) × (按下进度冲过头的 1.163 + 拖动预算 ÷ 宽度预算)。 */
    static float buttonMaxScale(float heightDp) {
        return 1f + BUTTON_GROW_DP / heightDp * (HIGHLIGHT_OVERSHOOT + BUTTON_DRAG_BUDGET_DP / BUTTON_WIDTH_BUDGET_DP);
    }

    /**
     * 按钮横向要留多少：(宽度预算的一半 + 默认阴影外铺 48dp) × 最大倍数 − 宽度预算的一半 + 跟手位移（拖动预算的 5%）。
     * 48dp 高的按钮：(140 + 48) × 1.1267 − 140 + 5 ≈ 76.8dp。
     */
    static float buttonOutsetX(float heightDp) {
        float half = BUTTON_WIDTH_BUDGET_DP / 2f;
        return (half + shadowReach(SHADOW_DP, 0f)) * buttonMaxScale(heightDp) - half + BUTTON_FOLLOW * BUTTON_DRAG_BUDGET_DP;
    }

    /** 按钮纵向要留多少（上下一样，按下面算）：(半高 + 52dp) × 最大倍数 − 半高 + 5dp。48dp 高的按钮 ≈ 66.6dp。 */
    static float buttonOutsetY(float heightDp) {
        float half = heightDp / 2f;
        return (half + shadowReach(SHADOW_DP, SHADOW_DY_DP)) * buttonMaxScale(heightDp) - half + BUTTON_FOLLOW * BUTTON_DRAG_BUDGET_DP;
    }

    /**
     * 标签栏横向要留多少（k = 整体的缩小倍数，原版是 1）：选中块停在最边上那一格、按住（78/56 倍）又被甩长（1.25 倍）时，
     * 它的阴影往外伸到 (半格 + 48dp) × 78/56 × 1.25，减去块中心离边的 (4dp + 半格)，再加橡皮筋的 4dp。
     * 每格按 120dp 算：(60 + 48) × 1.741 − 64 + 4 ≈ 128dp。底板自己的阴影（48dp × 放大倍数 + 8dp）比这个小。
     */
    static float tabsOutsetX(float k) {
        float half = TABS_CELL_BUDGET_DP / 2f;
        return ((half + shadowReach(SHADOW_DP, 0f)) * TABS_PRESSED_SCALE * FLING_MAX_X - (TABS_PADDING_DP + half) + TABS_RUBBER_DP) * k;
    }

    /** 标签栏纵向要留多少（上下一样，按下面算）：(28 + 52) × 78/56 × 1.2 − 32 ≈ 101.7dp，再乘 k。 */
    static float tabsOutsetY(float k) {
        return ((TABS_BLOCK_HEIGHT_DP / 2f + shadowReach(SHADOW_DP, SHADOW_DY_DP)) * TABS_PRESSED_SCALE * FLING_MAX_Y - TABS_HEIGHT_DP / 2f) * k;
    }
}
