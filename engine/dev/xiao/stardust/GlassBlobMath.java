/*
 * 融合玻璃（GlassBlob）里“只是算数”的那部分，外加它唯一的那段着色器文本。出处：
 *
 *   一、多块形状的平滑并集、“空位停到远处”、合起来的法线：照 LiquidGlass（提交 72ad05c）的
 *       liquidglass-core/src/main/kotlin/dev/liquidglass/core/LiquidGlassShaders.kt（smin、sceneSd、sceneNormal）
 *       和 GlassShapePacker.kt（空位放到远处、给一个很小的尺寸）改写：
 *
 *         Copyright 2026 LiquidGlass contributors
 *
 *         Licensed under the Apache License, Version 2.0 (the "License");
 *         you may not use this file except in compliance with the License.
 *         You may obtain a copy of the License at
 *
 *             http://www.apache.org/licenses/LICENSE-2.0
 *
 *         Unless required by applicable law or agreed to in writing, software
 *         distributed under the License is distributed on an "AS IS" BASIS,
 *         WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *         See the License for the specific language governing permissions and
 *         limitations under the License.
 *
 *       改了的地方：原文用 uniform 数组 + 常量上界的 for 循环 + 中心差分求法线；这里四块展开写、没有数组和循环，
 *       法线不做差分，而是把每块的梯度跟着 smin 的同一个权重 h 混（smin 对 a、b 的偏导正好是 h 和 1 − h，推导见 smin 的注释），
 *       这样单独一块时的梯度和 LENS 里的一模一样。
 *       smin 的式子和 studio（iyinchao/liquid-glass-studio，MIT，Copyright (c) 2024 Charles Yin）的
 *       src/shaders/lib/sdf.glsl:120-124 是同一个（开工卡/液态玻璃/升级/11-studio着色器.md 第 3.2 节）。
 *
 *   二、圆角矩形距离、带保护的梯度、circleMap、折射那几行：一字不改抄自本工程 GlassShaders.java 的 ROUNDED_RECT_SDF 和 LENS_BODY
 *       （那里写明了来自 Kyant0/AndroidLiquidGlass e09a0cb，Apache 2.0，Copyright 2025 Kyant；保护写法来自 QmDeve/AndroidLiquidGlassView，MIT）。
 *
 *   三、手感的每个数都取自 GlassControlMath（Kyant 原版按钮、开关的数），见下面各常数的注释；只有“融上 / 断开”的两个冲量是这里定的。
 *
 * 许可全文见工程根目录的 第三方许可.md。
 */
package dev.xiao.stardust;

/**
 * GlassBlob 的算数：不碰任何安卓类，电脑上直接测（tools/glassblobtest/run.sh）。
 *
 *   sdRoundedRect / smin / mergeWeight       和着色器里同名函数逐句对应的 Java 版（点没点中、“连上 / 断开”的判定用）
 *   Spring                               弹簧：积分写法和 原工程的 Spring 一样（每帧 4 小步半隐式欧拉、同一个“到了”的判定），只是不挂帧回调
 *   Shape                                一块形状：位置、宽高、圆角、按下进度、鼓起（冲量打在这里）、跟手位移、拉伸各一根弹簧，
 *                                        look() 把它们算成“这一帧画出来的样子”
 *   Links                                两两之间连没连上；变了就给两块的鼓起弹簧各一个冲量
 *   hit                                  手指落在哪一块上
 *   edgeVisible / edgeFadeStep           每块各画的 SHEEN、浅色细边在融着时该淡到几成（GlassBlob.drawSheens）
 *   AGSL / AGSL8 / *_U                   两支着色器全文（四块、八块）、Java 要设的 uniform 名字（测试拿它们互相核对）
 *   panelGrow / panelStretchCap / …     大块（面板）按住拖的手感封顶（原工程 自己定的，见“大块”那一节）
 *
 * 长度全是像素（调用方自己乘密度）；只在主线程用。
 */
final class GlassBlobMath {
    private GlassBlobMath() {}

    /**
     * 一个 GlassBlob 里最多几块：8（第五步甲，2026-12-04）。着色器有两支，都是展开写死的：
     * AGSL 四块（已经在作者手机上编过，原文一字不动），AGSL8 八块（新写的，逐行照四块那支展开，没在真机上编过）。
     * 只加过 ≤ 4 块的 GlassBlob 照旧用四块那支；加了第 5 块的那一个才换八块那支。
     */
    static final int MAX = 8;
    /** 四块那支着色器装几块。 */
    static final int MAX4 = 4;

    /** 空位停到这里（LiquidGlass 的 GlassShapePacker 是 −1e6；这里取 −1e5，离得够远、单精度也算得准），尺寸给 1 像素。 */
    static final float PARKED = -100000f;

    // ================================================================= 手感的数（全部出自 GlassControlMath，只有冲量是这里定的）

    /** 按下鼓起：buttonScale = lerp(1, 1 + 4dp / 高, 进度)（GlassControlMath.BUTTON_GROW_DP，LiquidButton.kt:69、77）。 */
    static final float GROW_DP = GlassControlMath.BUTTON_GROW_DP;
    /** 按下进度：300 / 0.5（GlassControlMath.HIGHLIGHT_PRESS_K / Z，InteractiveHighlight.kt:27-28）。 */
    static final float PRESS_K = GlassControlMath.HIGHLIGHT_PRESS_K, PRESS_Z = GlassControlMath.HIGHLIGHT_PRESS_Z,
            PRESS_EPS = GlassControlMath.HIGHLIGHT_PRESS_EPS;
    /** 鼓起弹簧（冲量打在它上面）：和按下进度同一组 300 / 0.5——按钮“鼓起来、晃一两下”就是这根弹簧的样子。 */
    static final float BULGE_K = PRESS_K, BULGE_Z = PRESS_Z, BULGE_EPS = PRESS_EPS;
    /** 按钮式的跟手位移：300 / 0.5，门槛 0.5 像素（HIGHLIGHT_POSITION_K / Z / EPS，InteractiveHighlight.kt:29-30）。 */
    static final float FOLLOW_K = GlassControlMath.HIGHLIGHT_POSITION_K, FOLLOW_Z = GlassControlMath.HIGHLIGHT_POSITION_Z,
            FOLLOW_EPS = GlassControlMath.HIGHLIGHT_POSITION_EPS;
    /** 拖着走的位置：1000 / 1（DRAG_VALUE_K / Z，DampedDragAnimation.kt:31-32）——临界阻尼，约 1 / √1000 ≈ 32 毫秒的滞后。 */
    static final float DRAG_K = GlassControlMath.DRAG_VALUE_K, DRAG_Z = GlassControlMath.DRAG_VALUE_Z;
    /** 横向（宽、x、圆角）：250 / 0.6（DRAG_SCALE_X_K / Z，DampedDragAnimation.kt:37-38）。 */
    static final float SHAPE_X_K = GlassControlMath.DRAG_SCALE_X_K, SHAPE_X_Z = GlassControlMath.DRAG_SCALE_X_Z;
    /** 纵向（高、y）：250 / 0.7（DRAG_SCALE_Y_K / Z，同上 39-40）。横竖阻尼不一样才有果冻感。 */
    static final float SHAPE_Y_K = GlassControlMath.DRAG_SCALE_Y_K, SHAPE_Y_Z = GlassControlMath.DRAG_SCALE_Y_Z;
    /**
     * “甩”的速度弹簧：300 / 0.5，门槛 = 位置门槛 × 10（DRAG_VELOCITY_K / Z / EPS_TIMES，DampedDragAnimation.kt:33-34）。
     * 和 GlassTouch.Damped 一样：测出来的速度先进这根弹簧，拉伸直接 = flingScaleX / flingScaleY(1, 速度)，不再另套一根弹簧。
     * 测速的来源：Damped 是对位置弹簧的输出做 100 毫秒内的二次拟合；这里直接取位置弹簧这一帧的速度（同一条曲线的导数，少了拟合那一点平滑）。
     */
    static final float VELOCITY_K = GlassControlMath.DRAG_VELOCITY_K, VELOCITY_Z = GlassControlMath.DRAG_VELOCITY_Z;
    /** 融合软硬 k 的弹簧：300 / 1（TABS_OFFSET_K / Z，LiquidBottomTabs.kt:116-119，临界阻尼、不过冲），门槛 0.5 像素。 */
    static final float MERGE_K = GlassControlMath.TABS_OFFSET_K, MERGE_Z = GlassControlMath.TABS_OFFSET_Z,
            MERGE_EPS = GlassControlMath.TABS_OFFSET_EPS;
    /** 位移类弹簧“到了”的门槛：Spring 的默认 0.5 像素。 */
    static final float PX_EPS = 0.5f;
    /** 速度弹簧的门槛（像素 / 秒）= 位置门槛 × DRAG_VELOCITY_EPS_TIMES。 */
    static final float VELOCITY_EPS = PX_EPS * GlassControlMath.DRAG_VELOCITY_EPS_TIMES;
    /**
     * 拉伸的除数：速度按“每秒走几个自己的短边”算，再套开关的“甩”的形变（GlassControlMath.flingScaleX / flingScaleY，
     * LiquidToggle.kt:191-193，除数 TOGGLE_FLING_DIVISOR = 50）。沿运动方向最多拉长到 1.25 倍、垂直方向最多收到 0.8 倍。
     * 速度的口径（“每秒几个短边”）是这里定的：开关的口径是“每秒几个量程”，这里没有量程。待作者在真机上定。
     */
    static final float STRETCH_DIVISOR = GlassControlMath.TOGGLE_FLING_DIVISOR;
    /** 位置弹簧的速度低于“每秒 1 个短边”时不再更新拉伸的方向（停下来的时候方向不乱转）。这里定的，待作者在真机上定。 */
    static final float DIRECTION_MIN_SPEED = 1f;

    /**
     * 融上那一刻给鼓起弹簧的冲量（单位：按下进度 / 秒）。**这个数是这里定的，现有代码里没有**：
     * 300 / 0.5 的弹簧从静止挨一下 v0，最高冲到约 0.0315 × v0（测试里数值核过），32 → 约 1.0，等于“按实了”那么鼓（4dp）。
     */
    static final float MERGE_KICK = 32f;
    /** 断开那一刻的冲量：−24 → 先缩约 0.75 个“按实了”再弹回。同上，是这里定的。 */
    static final float SPLIT_KICK = -24f;
    /** 连上 / 断开的回差（dp）：连上之后要拉开到 k/2 + 1dp 才算断，停在线上不会反复 duang。 */
    static final float LINK_HYSTERESIS_DP = 1f;

    // ================================================================= 外观的数（照引擎默认、按钮配方）

    /** 按钮配方：增艳 → 模糊 2dp → 折射带宽 12dp、强度 24dp（GlassControlMath.BUTTON_BLUR_DP / BUTTON_LENS_*）。 */
    static final float BLUR_DP = GlassControlMath.BUTTON_BLUR_DP;
    static final float LENS_HEIGHT_DP = GlassControlMath.BUTTON_LENS_HEIGHT_DP, LENS_AMOUNT_DP = GlassControlMath.BUTTON_LENS_AMOUNT_DP;
    /** 引擎默认亮边：DEFAULT 样式、0.5dp 宽、0.25dp 模糊、白 0x80、相加、45°、衰减 1（GlassSurface 的字段初值和 drawHighlight）。 */
    static final float RIM_WIDTH_DP = 0.5f, RIM_BLUR_DP = 0.25f, RIM_ANGLE_DEG = 45f, RIM_FALLOFF = 1f;
    static final float RIM_ALPHA = 0x80 / 255f;
    /** 引擎默认外阴影：24dp 模糊、往下 24/6 = 4dp、黑 0x1A（GlassSurface 的 shRadius / shDy / shColor 初值）。 */
    static final float SHADOW_DP = 24f, SHADOW_DY_DP = 24f / 6f, SHADOW_ALPHA = 0x1A / 255f;
    /** 跟手高光：整块白 8% × 进度、手指处白 15% × 进度、半径 = 短边 × 1.5（GlassControlMath.HIGHLIGHT_*）。 */
    static final float GLOW_FLAT = GlassControlMath.HIGHLIGHT_FLAT_ALPHA, GLOW_SPOT = GlassControlMath.HIGHLIGHT_GLOW_ALPHA,
            GLOW_RADIUS_TIMES = GlassControlMath.HIGHLIGHT_RADIUS_TIMES;
    /** 着色款的那一层：着色 @ 75%（GlassControlMath.BUTTON_TINT_ALPHA）。 */
    static final float TINT_ALPHA = GlassControlMath.BUTTON_TINT_ALPHA;

    /** BlurMaskFilter 的标准差：0.57735 × 半径 + 0.5（GlassMath.shadowReach 的注释里同一个式子）。 */
    static float blurSigma(float radiusPx) {
        return 0.57735f * radiusPx + 0.5f;
    }

    /**
     * 着色器里用 1 − smoothstep(−a, a, 距离) 近似“模糊过的实心形状”的边（高斯的累积分布）。a 取得让两条曲线在边上的斜率一样：
     * smoothstep 在正中的斜率 = 0.75 / a，高斯 = 1 / (σ√2π)，所以 a = 0.75 × √(2π) × σ ≈ 1.88σ。
     * 只对直边准；小圆的角上实际的阴影会比这淡一点（模糊把小形状摊薄了），黑 10% 的量下看不出来。
     */
    static float shadowSpread(float radiusPx) {
        return 0.75f * (float) Math.sqrt(2.0 * Math.PI) * blurSigma(radiusPx);
    }

    /** 亮边看得见的那一圈宽：引擎画的是 ceil(min(宽, 短边/2)) × 2 的线、外面一半被裁掉（GlassMath.highlightStroke）。 */
    static float rimWidth(float widthPx) {
        return GlassMath.highlightStroke(widthPx, Float.MAX_VALUE, Float.MAX_VALUE) / 2f;
    }

    /** 0xAARRGGBB → 先乘好透明度的 r g b a（GlassShaders.PREMULTIPLY = true 那种喂法）。out 至少 4 个数。 */
    static void premultiplied(int argb, float alpha, float[] out, int at) {
        float a = (argb >>> 24) / 255f * Math.max(0f, Math.min(1f, alpha));
        out[at] = ((argb >> 16) & 0xFF) / 255f * a;
        out[at + 1] = ((argb >> 8) & 0xFF) / 255f * a;
        out[at + 2] = (argb & 0xFF) / 255f * a;
        out[at + 3] = a;
    }

    // ================================================================= 距离（和着色器逐句对应）

    /** GlassShaders.ROUNDED_RECT_SDF 的 sdRoundedRect：里负外正。 */
    static float sdRoundedRect(float x, float y, float hx, float hy, float r) {
        float cx = Math.abs(x) - (hx - r), cy = Math.abs(y) - (hy - r);
        float ox = Math.max(cx, 0f), oy = Math.max(cy, 0f);
        float outside = (float) Math.sqrt(ox * ox + oy * oy) - r;
        float inside = Math.min(Math.max(cx, cy), 0f);
        return outside + inside;
    }

    /**
     * smin 的权重 h（着色器里的 mergeWeight）：h = clamp(0.5 + 0.5 (b − a) / k, 0, 1)。a 是已经合进来的、b 是新的一块。
     * smin = mix(b, a, h) − k h (1 − h)。对 x 求导：h ∇a + (1 − h) ∇b + h′[(a − b) − k (1 − 2h)]，
     * 而 k (1 − 2h) = a − b（把 h 代进去），方括号恒为 0——所以合起来的梯度就是 mix(∇b, ∇a, h)，颜色也按同一个 h 混。
     */
    static float mergeWeight(float a, float b, float k) {
        float h = 0.5f + 0.5f * (b - a) / k;
        return h < 0f ? 0f : (h > 1f ? 1f : h);
    }

    /** 平滑并集（studio sdf.glsl:120-124 / LiquidGlass smin，同一个式子）。k ≤ 0 时就是 min。 */
    static float smin(float a, float b, float k) {
        if (k <= 0f) return Math.min(a, b);
        float h = mergeWeight(a, b, k);
        return b * (1f - h) + a * h - k * h * (1f - h);
    }

    /**
     * 两块圆角矩形（中心、半宽、半高、圆角；不看拉伸）之间最窄的缝：两块都是“缩进去的矩形 ⊕ 圆”，
     * 缝 = 两个缩进去的矩形之间的距离 − 两个圆角。叠在一起时是负数（深度的粗略值）。
     */
    static float gap(float ax, float ay, float ahx, float ahy, float ar, float bx, float by, float bhx, float bhy, float br) {
        float dx = Math.abs(ax - bx) - (ahx - ar) - (bhx - br);
        float dy = Math.abs(ay - by) - (ahy - ar) - (bhy - br);
        float ox = Math.max(dx, 0f), oy = Math.max(dy, 0f);
        float core = ox > 0f || oy > 0f ? (float) Math.sqrt(ox * ox + oy * oy) : Math.max(dx, dy);
        return core - ar - br;
    }

    /**
     * 连没连上：两块之间缝为 g 时，正中那一点两边的距离都是 g/2，合起来 = g/2 − k/4（a = b 时 h = 0.5），所以 g ≤ k/2 就连成一片
     * （11-studio着色器.md 第 3.2 节的推断）。已经连着的要拉开到 k/2 + 回差才算断。
     */
    static boolean linked(boolean was, float gap, float k, float hysteresis) {
        float line = k * 0.5f;
        return was ? gap <= line + hysteresis : gap <= line;
    }

    // ================================================================= 拉伸

    /**
     * 沿运动方向拉长多少：GlassControlMath.flingScaleX(1, 速度, 50)，速度是“每秒几个短边”、沿方向带正负（和 Damped 一样带符号：
     * 速度弹簧回弹到反方向时这一下是压扁的，所以松手后会在 1 上下晃）。0.83 … 1.25。
     */
    static float along(float speed) {
        return GlassControlMath.flingScaleX(1f, speed, STRETCH_DIVISOR);
    }

    /** 垂直运动方向收窄多少：GlassControlMath.flingScaleY(1, 速度, 50)，同上带符号。0.8 … 1.2。 */
    static float across(float speed) {
        return GlassControlMath.flingScaleY(1f, speed, STRETCH_DIVISOR);
    }

    /**
     * 沿单位方向 (ux, uy) 拉长 a 倍、垂直方向缩成 b 倍，这个形变的逆矩阵（着色器把像素先乘它，再按没变形的形状算距离）：
     *   F = a u uᵀ + b n nᵀ，F⁻¹ = (1/a) u uᵀ + (1/b) n nᵀ。out = {m00, m01, m10, m11}，按行排；对称，所以 m01 = m10。
     */
    static void inverseStretch(float ux, float uy, float a, float b, float[] out, int at) {
        float ia = 1f / a, ib = 1f / b;
        out[at] = ux * ux * ia + uy * uy * ib;
        out[at + 1] = ux * uy * (ia - ib);
        out[at + 2] = out[at + 1];
        out[at + 3] = uy * uy * ia + ux * ux * ib;
    }

    // ================================================================= 大块（面板）按住拖的手感

    /*
     * 为什么要另算：Kyant 原版按钮的数都是按绝对 dp 定的（按实了长高 4dp、拉伸 = 4dp / 高 × 位移 / 长边），
     * 用在 200×220dp 的面板上：按实了只大 1.8%（4 / 220），手指拖 100dp 只拉长约 0.8%，几乎看不出“整块 duang”；
     * 反过来被粘着挪的量 = 短边 × tanh(0.05 × 位移 / 短边)，短边 200dp 时上限 200dp，拖得远能把面板挪出去 20dp 以上。
     * 所以短边超过 PANEL_FROM_DP 的块（面板）：鼓起按短边的 4% 算、封顶 10dp；拉伸的长度尺改成 min(长边, 100dp)、
     * 每个方向多拉的量封顶 6%；被粘着挪的量封顶 16dp。短边 ≤ 100dp 的块（所有按钮、胶囊、键组）一个数都不变，和 Kyant 原版逐个相等。
     * 下面五个数都是 **原工程 自己定的**（Kyant 原版没有面板），待作者在真机上定。
     */

    /** 短边超过这么多 dp 才按“大块”算。原工程 自己定的。 */
    static final float PANEL_FROM_DP = 100f;
    /** 大块按实了长高：短边 × 4%（≥ 原版的 4dp），原工程 自己定的。 */
    static final float PANEL_GROW_TIMES = 0.04f;
    /** 大块按实了最多长高 10dp。原工程 自己定的。 */
    static final float PANEL_GROW_MAX_DP = 10f;
    /** 大块朝手指方向多拉的量，每个方向最多 6%。原工程 自己定的。 */
    static final float PANEL_STRETCH_MAX = 0.06f;
    /** 大块被手指粘着挪：最多 16dp（tanh 曲线的上限）。原工程 自己定的。 */
    static final float PANEL_SHIFT_MAX_DP = 16f;

    /** 这一块按“大块”算吗（宽高是像素，dpPx = 1dp 是几个像素）。 */
    static boolean panel(float w, float h, float dpPx) {
        return Math.min(w, h) > PANEL_FROM_DP * dpPx;
    }

    /** 按实了长高多少像素：小块 = 原版 4dp（growPx）；大块 = 短边 × 4%，夹在 [4dp, 10dp]。 */
    static float panelGrow(float w, float h, float growPx) {
        if (growPx <= 0f) return growPx;
        final float dpPx = growPx / GROW_DP;
        if (!panel(w, h, dpPx)) return growPx;
        return Math.max(growPx, Math.min(Math.min(w, h) * PANEL_GROW_TIMES, PANEL_GROW_MAX_DP * dpPx));
    }

    /** 大块被粘着挪：cap × tanh(0.05 × 位移 / cap)，cap = min(短边, 16dp)（和 GlassControlMath.buttonShift 同一条曲线，只是上限小）。 */
    static float panelShift(float offset, float w, float h, float dpPx) {
        return GlassControlMath.buttonShift(offset, Math.min(Math.min(w, h), PANEL_SHIFT_MAX_DP * dpPx));
    }

    /**
     * 大块朝手指方向拉长（横向）：照 GlassControlMath.buttonScaleX 的式子，只是长度尺 = min(长边, 100dp)，多出来的量封顶 6%。
     * 200×220dp 的面板（长高按短边算 = 200 × 4% = 8dp）：横拖 100dp 多拉约 3.3%、竖拖 100dp 约 3.6%，横拖约 180dp 碰到 6% 封顶。
     */
    static float panelScaleX(float scale, float offsetX, float offsetY, float w, float h, float grow, float dpPx) {
        if (w <= 0f || h <= 0f) return scale;
        final float ruler = Math.min(Math.max(w, h), PANEL_FROM_DP * dpPx);
        final float angle = (float) Math.atan2(offsetY, offsetX);
        final float extra = grow / h * Math.abs((float) Math.cos(angle) * offsetX / ruler) * Math.min(w / h, 1f);
        return scale + Math.min(extra, PANEL_STRETCH_MAX);
    }

    /** 同上，纵向（照 buttonScaleY）。 */
    static float panelScaleY(float scale, float offsetX, float offsetY, float w, float h, float grow, float dpPx) {
        if (w <= 0f || h <= 0f) return scale;
        final float ruler = Math.min(Math.max(w, h), PANEL_FROM_DP * dpPx);
        final float angle = (float) Math.atan2(offsetY, offsetX);
        final float extra = grow / h * Math.abs((float) Math.sin(angle) * offsetY / ruler) * Math.min(h / w, 1f);
        return scale + Math.min(extra, PANEL_STRETCH_MAX);
    }

    // ================================================================= 弹簧

    /**
     * 一根弹簧，和 原工程的 Spring 同一套积分（x'' = −k (x − 目标) − c x'，c = 2√k × 阻尼比；每帧分 4 小步半隐式欧拉；
     * |x − 目标| < 门槛 且 |v| < 门槛 × 20 就算到了、停在目标上），只是不自己挂帧回调——GlassBlob 一帧统一推所有弹簧。
     */
    static final class Spring {
        float x, v, target;
        private float k, c, eps;
        private boolean moving;

        Spring(float initial, float stiffness, float ratio, float eps) {
            x = target = initial;
            config(stiffness, ratio);
            this.eps = eps;
        }

        Spring config(float stiffness, float ratio) {
            k = stiffness;
            c = 2f * (float) Math.sqrt(stiffness) * ratio;
            return this;
        }

        float stiffness() {
            return k;
        }

        void to(float t) {
            if (t == target && !moving && x == t) return;
            target = t;
            moving = true;
        }

        void snap(float value) {
            x = target = value;
            v = 0f;
            moving = false;
        }

        /** 给一个冲量（直接加在速度上）。 */
        void kick(float dv) {
            v += dv;
            moving = true;
        }

        boolean moving() {
            return moving;
        }

        /** 往前推 dt 秒；返回推完之后还在不在动。 */
        boolean step(float dt) {
            if (!moving) return false;
            final int steps = 4;
            float h = dt / steps;
            for (int i = 0; i < steps; i++) {
                float a = -k * (x - target) - c * v;
                v += a * h;
                x += v * h;
            }
            if (Math.abs(x - target) < eps && Math.abs(v) < eps * 20f) {
                x = target;
                v = 0f;
                moving = false;
            }
            return moving;
        }
    }

    /** 帧间隔：第一帧按 1/90 秒、之后按实际间隔、最多 1/24 秒（和 Spring.doFrame 一样）。last = 0 表示第一帧。 */
    static float frameDt(long lastNanos, long nowNanos) {
        return (lastNanos == 0L ? 1f / 90f : Math.min((nowNanos - lastNanos) / 1e9f, 1f / 24f)) * timeScale;
    }

    /**
     * 动画的快慢：所有弹簧（Spring）和融合玻璃 / duang / 状态胶囊的帧间隔都乘它。1 = 正常，0.25 = 四分之一速（慢动作），2 = 两倍速。
     * 只有样板页顶上那排的“速度”键改它（GlassDemo），样板页一关就改回 1；日常界面永远是 1。
     */
    static float timeScale = 1f;

    // ================================================================= 一块形状

    static final class Shape {
        final Spring x, y, w, h, r;
        /** 按下进度（跟手高光的亮度也看它）；按钮的 300 / 0.5。 */
        final Spring press = new Spring(0f, PRESS_K, PRESS_Z, PRESS_EPS);
        /** 鼓起（融上 / 断开的冲量打在这里），和按下进度相加之后进 buttonScale。 */
        final Spring bulge = new Spring(0f, BULGE_K, BULGE_Z, BULGE_EPS);
        /** 按钮式的跟手位移（手指离按下点多远），不拖着走的形状用。 */
        final Spring offX = new Spring(0f, FOLLOW_K, FOLLOW_Z, FOLLOW_EPS), offY = new Spring(0f, FOLLOW_K, FOLLOW_Z, FOLLOW_EPS);
        /** 平滑过的速度（像素 / 秒），x、y 各一根 300 / 0.5 的弹簧，目标是位置弹簧这一帧的速度。 */
        final Spring velX = new Spring(0f, VELOCITY_K, VELOCITY_Z, VELOCITY_EPS), velY = new Spring(0f, VELOCITY_K, VELOCITY_Z, VELOCITY_EPS);
        /** 拉伸：沿运动方向的倍数、垂直方向的倍数（step 里由速度直接算出来，不是弹簧）。 */
        float along = 1f, across = 1f;
        float dirX = 1f, dirY = 0f;
        /** true = 能拖着走（水珠）；false = 按钮式（只被粘着挪一点、朝拖的方向拉长）。rigid 时不起作用（见 drags()）。 */
        boolean draggable;
        /**
         * true = 这一块不 duang（输入框）：按下不鼓、不跟手、不拉长、拖不动，融上 / 断开时不挨冲量；照样在平滑并集里参加融合。
         * 用 rigid(boolean) 设（设成 true 时把正在动的手感弹簧都停掉）。
         */
        boolean rigid;
        /** false = 正在收起；收到位、弹簧都停了就 parked（不进着色器、点不中）。 */
        boolean present = true, parked;
        /** 按下点（按钮式用来算跟手高光的位置）。 */
        float startX, startY;
        /**
         * “摆的位置和大小”：最近一次 place / snap 给的中心和宽高。收起（hideInto）、从点长出来（showFrom）不改它，
         * 所以收起的半路读数照真实的缩小比例往 0 走，不会第一帧就跳成 0。shiftX / scaleX / mapX 都相对它算。
         */
        float placedX, placedY, placedW, placedH;

        // ---- look() 算出来的“这一帧的样子”（像素）----
        float cx, cy, hw, hh, radius;
        final float[] warp = {1f, 0f, 0f, 1f};
        /** 距离的修正倍数：拉伸之后按没变形的形状算出来的距离要乘它才接近真距离（取 min(a, b)，宁小勿大）。 */
        float distanceScale = 1f;

        Shape(float cx, float cy, float w, float h, float r) {
            x = new Spring(cx, SHAPE_X_K, SHAPE_X_Z, PX_EPS);
            y = new Spring(cy, SHAPE_Y_K, SHAPE_Y_Z, PX_EPS);
            this.w = new Spring(w, SHAPE_X_K, SHAPE_X_Z, PX_EPS);
            this.h = new Spring(h, SHAPE_Y_K, SHAPE_Y_Z, PX_EPS);
            this.r = new Spring(r, SHAPE_X_K, SHAPE_X_Z, PX_EPS);
            placed(cx, cy, w, h);
        }

        private void placed(float cx, float cy, float width, float height) {
            placedX = cx;
            placedY = cy;
            placedW = width;
            placedH = height;
        }

        /**
         * 弹到新的位置、大小、圆角（带过冲；位置弹簧换回形状用的 250 / 0.6、250 / 0.7）。
         * rigid 的块不带过冲：刚度照旧，阻尼比用 1（临界阻尼），输入框长高、改宽时不晃（作者：“输入框不可以 duang duang 的”）。
         */
        void place(float cx, float cy, float width, float height, float radius) {
            placed(cx, cy, width, height);
            move(cx, cy, width, height, radius);
        }

        /** 只动弹簧，不改“摆的位置和大小”（收起用）。 */
        private void move(float cx, float cy, float width, float height, float radius) {
            x.config(SHAPE_X_K, rigid ? 1f : SHAPE_X_Z);
            y.config(SHAPE_Y_K, rigid ? 1f : SHAPE_Y_Z);
            w.config(SHAPE_X_K, rigid ? 1f : SHAPE_X_Z);
            h.config(SHAPE_Y_K, rigid ? 1f : SHAPE_Y_Z);
            r.config(SHAPE_X_K, rigid ? 1f : SHAPE_X_Z);
            x.to(cx);
            y.to(cy);
            w.to(width);
            h.to(height);
            r.to(radius);
        }

        /** 同 place，但位置、宽高、圆角五根弹簧都用给的 (刚度, 阻尼比)（键组收起 / 展开的 config(380, 0.7)）。下一次 place 换回默认。 */
        void place(float cx, float cy, float width, float height, float radius, float stiffness, float ratio) {
            placed(cx, cy, width, height);
            x.config(stiffness, ratio);
            y.config(stiffness, ratio);
            w.config(stiffness, ratio);
            h.config(stiffness, ratio);
            r.config(stiffness, ratio);
            x.to(cx);
            y.to(cy);
            w.to(width);
            h.to(height);
            r.to(radius);
        }

        /** 直接跳过去，所有弹簧停下。 */
        void snap(float cx, float cy, float width, float height, float radius) {
            placed(cx, cy, width, height);
            jump(cx, cy, width, height, radius);
        }

        /** 同 snap，只是不改“摆的位置和大小”（收起停进远处、从点长出来用）。 */
        private void jump(float cx, float cy, float width, float height, float radius) {
            x.snap(cx);
            y.snap(cy);
            w.snap(width);
            h.snap(height);
            r.snap(radius);
            press.snap(0f);
            bulge.snap(0f);
            offX.snap(0f);
            offY.snap(0f);
            still();
        }

        /** 拉伸归零：速度弹簧停下、倍数回到 1。 */
        void still() {
            velX.snap(0f);
            velY.snap(0f);
            along = 1f;
            across = 1f;
        }

        /** 收起：缩成一个点、退到 (cx, cy)，到位后停进远处。 */
        void hideInto(float cx, float cy) {
            present = false;
            move(cx, cy, 0f, 0f, 0f);
        }

        /** 从 (fromX, fromY) 的一个点长出来（停着的才从那个点起步；正在收起的就地掉头）。 */
        void showFrom(float fromX, float fromY) {
            if (parked) jump(fromX, fromY, 0f, 0f, 0f);
            parked = false;
            present = true;
        }

        /** 设成 rigid：按下进度、鼓起、跟手、拉伸当场归零；位置、大小、圆角弹簧换成临界阻尼（place 照样能挪它，只是不过冲）。 */
        void rigid(boolean yes) {
            rigid = yes;
            if (!yes) return;
            press.snap(0f);
            bulge.snap(0f);
            offX.snap(0f);
            offY.snap(0f);
            still();
            x.config(SHAPE_X_K, 1f);
            y.config(SHAPE_Y_K, 1f);
            w.config(SHAPE_X_K, 1f);
            h.config(SHAPE_Y_K, 1f);
            r.config(SHAPE_X_K, 1f);
        }

        /** 真的能拖着走：draggable 且不是 rigid。 */
        boolean drags() {
            return draggable && !rigid;
        }

        // ---- 手势（rigid 的块：按下、挪动都不理）----

        void pressAt(float px, float py) {
            startX = px;
            startY = py;
            if (rigid) return;
            press.to(1f);
            offX.snap(0f);
            offY.snap(0f);
            if (draggable) {
                x.config(DRAG_K, DRAG_Z);
                y.config(DRAG_K, DRAG_Z);
            }
        }

        /** 按钮式：记下手指离按下点多远（GlassTouch.Highlight.move 也是直接跳过去）。拖着走的：位置追 (目标)。 */
        void moveTo(float px, float py, float targetX, float targetY) {
            if (rigid) return;
            offX.snap(px - startX);
            offY.snap(py - startY);
            if (draggable) {
                x.to(targetX);
                y.to(targetY);
            }
        }

        void release() {
            press.to(0f);
            offX.to(0f);
            offY.to(0f);
        }

        boolean moving() {
            return x.moving() || y.moving() || w.moving() || h.moving() || r.moving() || press.moving() || bulge.moving()
                    || offX.moving() || offY.moving() || velX.moving() || velY.moving();
        }

        /**
         * 推 dt 秒；返回还在不在动。拉伸照 GlassTouch.Damped：位置弹簧的速度 → 速度弹簧（300 / 0.5）→ 沿方向的分量（带符号）
         * → flingScaleX / flingScaleY 直接出倍数。方向只跟位置弹簧走（它不回头），速度弹簧晃到反方向时分量变负、形状压扁。
         * 收起的那块：宽或高一过 0 就直接停进远处（不让宽高弹簧冲到负数再弹回来、画出一条细线或一个小点）。
         */
        boolean step(float dt) {
            x.step(dt);
            y.step(dt);
            w.step(dt);
            h.step(dt);
            r.step(dt);
            press.step(dt);
            bulge.step(dt);
            offX.step(dt);
            offY.step(dt);
            if (!present && (w.x <= 0f || h.x <= 0f)) {
                jump(x.target, y.target, 0f, 0f, 0f);
                parked = true;
                return false;
            }
            final float shortSide = Math.max(1f, Math.min(w.x, h.x));
            final float vx = drags() ? x.v : 0f, vy = drags() ? y.v : 0f;
            final float speedPx = (float) Math.sqrt(vx * vx + vy * vy);
            if (speedPx / shortSide > DIRECTION_MIN_SPEED) {
                dirX = vx / speedPx;
                dirY = vy / speedPx;
            }
            velX.to(vx);
            velY.to(vy);
            velX.step(dt);
            velY.step(dt);
            final float signed = (velX.x * dirX + velY.x * dirY) / shortSide;     // 每秒几个短边，沿方向带符号
            along = along(signed);
            across = across(signed);
            boolean busy = moving();
            if (!present && !busy) parked = true;
            return busy;
        }

        /**
         * 弹簧 → 这一帧画出来的样子。growPx = 4dp 换成像素。
         *   缩放 = buttonScale(按下进度 + 鼓起, 高, 4dp)（GlassControlMath:150）
         *   按钮式：中心 += buttonShift(跟手位移, 短边)（:155）；横竖各用 buttonScaleX / buttonScaleY（:161、:169）
         *   拖着走的：横竖同一个缩放，另外沿运动方向拉伸（along / across，step 里算好，逆矩阵进着色器）
         */
        /**
         * 整层的原点挪了（承载的视图自己往上 / 往下长了一截）：位置、按下点一起挪同样多。弹簧的进度不动，
         * 正在演的回弹、长出来、收回去都接着演，只是换了坐标。（微信模块用：玻璃的画布往上长出放卡片的地方。）
         */
        void shift(float dx, float dy) {
            x.x += dx;
            x.target += dx;
            y.x += dy;
            y.target += dy;
            startX += dx;
            startY += dy;
            cx += dx;
            cy += dy;
        }

        void look(float growPx) {
            float bw = Math.max(0f, w.x), bh = Math.max(0f, h.x);
            if (rigid) {
                // 不 duang：就是弹簧现在的位置、大小、圆角，不鼓、不挪、不拉伸
                cx = x.x;
                cy = y.x;
                hw = bw * 0.5f;
                hh = bh * 0.5f;
                radius = Math.max(0f, Math.min(r.x, Math.min(hw, hh)));
                warp[0] = 1f;
                warp[1] = 0f;
                warp[2] = 0f;
                warp[3] = 1f;
                distanceScale = 1f;
                return;
            }
            // 大块（短边 > 100dp）：长高、拉伸、粘着挪都按尺寸封顶（见“大块”那一节）；小块和原版一模一样
            final float dpPx = growPx / GROW_DP;
            final boolean big = growPx > 0f && panel(bw, bh, dpPx);
            final float grow = big ? panelGrow(bw, bh, growPx) : growPx;
            float s = GlassControlMath.buttonScale(press.x + bulge.x, Math.max(1f, bh), grow);
            float sx = s, sy = s, shiftX = 0f, shiftY = 0f;
            if (!draggable && bw > 0f && bh > 0f) {
                if (big) {
                    shiftX = panelShift(offX.x, bw, bh, dpPx);
                    shiftY = panelShift(offY.x, bw, bh, dpPx);
                    sx = panelScaleX(s, offX.x, offY.x, bw, bh, grow, dpPx);
                    sy = panelScaleY(s, offX.x, offY.x, bw, bh, grow, dpPx);
                } else {
                    float min = Math.min(bw, bh);
                    shiftX = GlassControlMath.buttonShift(offX.x, min);
                    shiftY = GlassControlMath.buttonShift(offY.x, min);
                    sx = GlassControlMath.buttonScaleX(s, offX.x, offY.x, bw, bh, growPx);
                    sy = GlassControlMath.buttonScaleY(s, offX.x, offY.x, bw, bh, growPx);
                }
            }
            cx = x.x + shiftX;
            cy = y.x + shiftY;
            hw = Math.max(0f, bw * sx * 0.5f);
            hh = Math.max(0f, bh * sy * 0.5f);
            radius = Math.max(0f, Math.min(r.x * Math.min(sx, sy), Math.min(hw, hh)));
            float a = Math.max(0.05f, along), b = Math.max(0.05f, across);
            inverseStretch(dirX, dirY, a, b, warp, 0);
            distanceScale = Math.min(a, b);
        }

        /** 这一帧的样子里，点 (px, py) 离这块的距离（里负外正）。和着色器的 shapeSd 同一个算法。 */
        float distance(float px, float py) {
            float qx = px - cx, qy = py - cy;
            float ux = warp[0] * qx + warp[1] * qy, uy = warp[2] * qx + warp[3] * qy;
            return sdRoundedRect(ux, uy, hw, hh, radius) * distanceScale;
        }

        boolean visible() {
            return !parked && hw > 0f && hh > 0f;
        }

        // ---- 这一帧相对“摆的位置和大小”（最近一次 place / snap 给的）：面板里的字靠它跟着动 ----

        /** 中心相对摆的位置挪了多少（像素）。收起时一路挪向收起点。 */
        float shiftX() {
            return cx - placedX;
        }

        float shiftY() {
            return cy - placedY;
        }

        /**
         * 宽相对摆的宽的倍数：鼓起 / 按钮式拉长已经在 hw 里；拖着走的拉伸（沿 dir 拉 along、垂直 across）取形变矩阵的对角
         * along·dirX² + across·dirY²（斜着拖时是近似，字不会被拧歪）。收起时从 1 一路缩到 0。摆的宽 ≤ 0 返回 0。
         */
        float scaleX() {
            if (!(placedW > 0f)) return 0f;
            return 2f * hw / placedW * stretchX();
        }

        float scaleY() {
            if (!(placedH > 0f)) return 0f;
            return 2f * hh / placedH * stretchY();
        }

        /** 摆的坐标系里的一点 px（比如面板里一个键的中心）这一帧该在哪：cx + (px − 摆的中心x) × scaleX。缩放围着这一帧的中心。 */
        float mapX(float px) {
            return cx + (px - placedX) * scaleX();
        }

        float mapY(float py) {
            return cy + (py - placedY) * scaleY();
        }

        private float stretchX() {
            if (!drags()) return 1f;
            float a = Math.max(0.05f, along), b = Math.max(0.05f, across);
            return a * dirX * dirX + b * dirY * dirY;
        }

        private float stretchY() {
            if (!drags()) return 1f;
            float a = Math.max(0.05f, along), b = Math.max(0.05f, across);
            return a * dirY * dirY + b * dirX * dirX;
        }
    }

    // ================================================================= 排帧

    /**
     * 管“要不要往 Choreographer 挂一次帧回调”，保证任何时候最多挂着一个（GlassBlob 用；抽出来是为了在电脑上能测）。
     * 帧里会叫外面的 onFrame：回调里调 place / snap / fill 这些会走 changed() 的方法时，不当场挂，只记一笔；
     * 这一帧收尾时，弹簧还在动、或者回调真的让弹簧动起来了，才再挂一次。回调里 place 同一个值（弹簧不动）不会多出一帧。
     */
    static final class FrameGate {
        private boolean posted, inFrame, asked;

        /** 有东西变了想要一帧：返回 true = 调用的人现在去 postFrameCallback（已经挂着、或者正在帧里，都返回 false）。 */
        boolean ask() {
            if (inFrame) {
                asked = true;
                return false;
            }
            if (posted) return false;
            posted = true;
            return true;
        }

        /** 帧回调开始跑：挂着的那个已经用掉了。 */
        void begin() {
            posted = false;
            inFrame = true;
            asked = false;
        }

        /**
         * 这一帧收尾。busy = 推完弹簧之后还在动；movingNow = 跑完 onFrame 之后还有没有东西在动（只在回调里要过帧时才看）。
         * 返回 true = 再挂一帧。
         */
        boolean end(boolean busy, boolean movingNow) {
            inFrame = false;
            final boolean again = busy || (asked && movingNow);
            asked = false;
            if (!again || posted) return false;
            posted = true;
            return true;
        }

        /** 拆下窗口 / 帧回调被摘掉。 */
        void drop() {
            posted = false;
            inFrame = false;
            asked = false;
        }

        boolean posted() {
            return posted;
        }
    }

    // ================================================================= 连上 / 断开

    /** 两两之间连没连上。状态 −1 = 还不知道（刚出来、刚停进远处）：第一次判出来不给冲量。 */
    static final class Links {
        private final int[] state = new int[MAX * MAX];
        private final boolean[] quiet = new boolean[MAX * MAX];

        Links() {
            java.util.Arrays.fill(state, -1);
        }

        void forget() {
            java.util.Arrays.fill(state, -1);
        }

        /** 这一对照样融（着色器不管），只是连上 / 断开时不给冲量（比如菜单长出来时擦过输入框，输入框不该跟着 duang）。 */
        void quiet(int i, int j, boolean yes) {
            quiet[Math.min(i, j) * MAX + Math.max(i, j)] = yes;
        }

        /** 刚连上 / 刚断开的给冲量；返回这一帧有没有发生（测试用）。shapes[i] 可以是 null。 */
        int update(Shape[] shapes, int n, float k, float hysteresis) {
            int events = 0;
            for (int i = 0; i < n; i++) {
                for (int j = i + 1; j < n; j++) {
                    final int at = i * MAX + j;
                    final Shape a = shapes[i], b = shapes[j];
                    if (a == null || b == null || !a.visible() || !b.visible()) {
                        state[at] = -1;
                        continue;
                    }
                    // 按“没按下、没鼓起”的大小量缝（位置、宽高、圆角弹簧现在的值）。不能用这一帧鼓起来的样子量：
                    // 融上给的冲量会让两块先鼓后缩，缝跟着变，正好停在线上的两块（比如输入条的加号和输入框，缝 = k/2）
                    // 就会 融上 → 鼓 → 缩 → 断开 → 再融上，没完没了地蹦（2026-12-04 作者在真机上看到的“一直在蹦迪”）
                    float ahw = Math.max(0f, a.w.x) * 0.5f, ahh = Math.max(0f, a.h.x) * 0.5f;
                    float bhw = Math.max(0f, b.w.x) * 0.5f, bhh = Math.max(0f, b.h.x) * 0.5f;
                    float g = gap(a.x.x, a.y.x, ahw, ahh, Math.max(0f, Math.min(a.r.x, Math.min(ahw, ahh))),
                            b.x.x, b.y.x, bhw, bhh, Math.max(0f, Math.min(b.r.x, Math.min(bhw, bhh))));
                    boolean now = GlassBlobMath.linked(state[at] == 1, g, k, hysteresis);
                    int s = now ? 1 : 0;
                    if (state[at] != -1 && state[at] != s && !quiet[at] && !(a.rigid && b.rigid)) {
                        // rigid 的那块不挨冲量（融上 / 断开时它不晃），另一块照旧 duang
                        float dv = now ? MERGE_KICK : SPLIT_KICK;
                        if (!a.rigid) a.bulge.kick(dv);
                        if (!b.rigid) b.bulge.kick(dv);
                        events++;
                    }
                    state[at] = s;
                }
            }
            return events;
        }

        boolean linked(int i, int j) {
            return state[Math.min(i, j) * MAX + Math.max(i, j)] == 1;
        }
    }

    // ================================================================= 每块各画的那一笔（SHEEN、浅色细边）该淡到几成

    /** 每块各画的 SHEEN / 细边淡入淡出的时间常数（秒）：目标一变，约 3 倍这么久走完。 */
    static final float EDGE_FADE_TAU = 0.06f;

    /**
     * 第 i 块自己那圈轮廓还有几成是“合起来那块玻璃的真边”（1 = 全是，0 = 已经埋进别的块里或被融合挪走了）。
     * smin 只在两块的距离差 &lt; k 的地方改动边界：第 i 块的边上（自己的距离 = 0）只要别的块离它 ≥ k，那里一点不动。
     * 所以拿第 i 块和每块别的看得见的块之间的缝 g（这一帧的样子，含按下鼓起）：g ≥ k 时 1，g ≤ 0（碰上、叠住、整个包在里面）时 0，
     * 中间 smoothstep；几块里取最小。k 是着色器这一帧用的融合软硬（≥ 0.5 像素）。
     * 为什么要它：SHEEN 和细边是每块按自己的圆角矩形各画一笔（不是在 BLOB 着色器里按合起来的距离场画），一融上，
     * 老轮廓上的那圈光和暗线就会留在合起来的玻璃里面（键组按下、加号菜单长出来时最明显）。融着的那几帧把它淡掉。
     */
    static float edgeVisible(Shape[] shapes, int n, int i, float k) {
        final Shape a = shapes[i];
        if (a == null || !a.visible()) return 0f;
        float out = 1f;
        final float kk = Math.max(0.5f, k);
        for (int j = 0; j < n; j++) {
            if (j == i) continue;
            final Shape b = shapes[j];
            if (b == null || !b.visible()) continue;
            float g = gap(a.cx, a.cy, a.hw, a.hh, a.radius, b.cx, b.cy, b.hw, b.hh, b.radius);
            float t = g <= 0f ? 0f : (g >= kk ? 1f : g / kk);
            float s = t * t * (3f - 2f * t);
            if (s < out) out = s;
        }
        return out;
    }

    /** 淡入淡出往前走 dt 秒（指数逼近，EDGE_FADE_TAU）；差不到 1% 就直接到（约 0.28 秒走完）。 */
    static float edgeFadeStep(float now, float target, float dt) {
        float next = now + (target - now) * (1f - (float) Math.exp(-Math.max(0f, dt) / EDGE_FADE_TAU));
        return Math.abs(target - next) < 0.01f ? target : next;
    }

    // ================================================================= 点中了哪一块

    /**
     * 手指 (px, py) 落在哪一块。先按每块自己的距离：离得最近、且距离 ≤ 0 或落在补到 48dp 的那一圈里的那块
     * （和 GlassControlMath.hitDistance 同一个规矩：补到 minTouch 那么大）。
     * 都不中时再看合起来的距离场（和着色器同一个 smin、同一个顺序、同一个 k）：落在融出来的颈部 / 桥上（合起来的距离 ≤ 0），
     * 归离得最近的那块。都不中返回 −1。k 是着色器里用的那个（≥ 0.5 像素）。正在收起的块不参与。
     */
    static int hit(Shape[] shapes, int n, float px, float py, float minTouch, float k) {
        int best = -1, nearest = -1;
        float bestD = Float.POSITIVE_INFINITY, nearD = Float.POSITIVE_INFINITY, merged = Float.POSITIVE_INFINITY;
        for (int i = 0; i < n; i++) {
            Shape s = shapes[i];
            if (s == null || !s.visible() || !s.present) continue;
            float d = s.distance(px, py);
            merged = nearest < 0 ? d : smin(merged, d, k);
            if (d < nearD) {
                nearD = d;
                nearest = i;
            }
            float slop = Math.max(0f, (minTouch - 2f * Math.min(s.hw, s.hh)) * 0.5f);
            if (d <= slop && d < bestD) {
                bestD = d;
                best = i;
            }
        }
        if (best >= 0) return best;
        return nearest >= 0 && merged <= 0f ? nearest : -1;
    }

    // ================================================================= 着色器

    /** Java 要设的全部 uniform（不含输入画面 content）。测试核对：每个名字在 AGSL 里声明了、也用到了。 */
    /** 每组 MAX（8）个名字：四块那支只设前 4 个（slotsOf(AGSL) = 4），八块那支 8 个全设。 */
    static final String[] SHAPE_U = {"shape0", "shape1", "shape2", "shape3", "shape4", "shape5", "shape6", "shape7"};
    static final String[] WARP_U = {"warp0", "warp1", "warp2", "warp3", "warp4", "warp5", "warp6", "warp7"};
    static final String[] CORNER_U = {"corner0", "corner1", "corner2", "corner3", "corner4", "corner5", "corner6", "corner7"};
    static final String[] FILL_U = {"fill0", "fill1", "fill2", "fill3", "fill4", "fill5", "fill6", "fill7"};
    static final String[] GLOW_U = {"glow0", "glow1", "glow2", "glow3", "glow4", "glow5", "glow6", "glow7"};
    static final String[] GLOBAL_U = {"offset", "merge", "refractionHeight", "refractionAmount", "rimWidth", "rimSoft", "rimAlpha",
            "rimFalloff", "lightDir", "shadowShift", "touchPoint"};
    /** 输入画面的名字（交给 RenderEffect.createRuntimeShaderEffect）。 */
    static final String INPUT = "content";

    /**
     * 着色器全文（AGSL），整段在这一处，主控要改就改这里。单位全是像素；坐标 p = 效果层坐标 + offset = 宿主视图坐标。
     *
     * uniform（Java 每帧在 GlassBlob.push 里设）：
     *   shapeI    float4  第 I 块的中心 x、y，半宽、半高（已含按下鼓起、按钮式的跟手形变）；空位 = (−1e5, −1e5, 1, 1)
     *   warpI     float4  第 I 块拉伸的逆矩阵 m00 m01 m10 m11（不拉伸 = 1 0 0 1）
     *   cornerI   float2  圆角（≤ 短边一半）、距离修正倍数
     *   fillI     float4  铺在玻璃上的颜色，先乘好透明度（透明款 0；浅色面白 30%；着色款 着色 @ 75%）
     *   glowI     float   整块相加的白（先乘好的）= 8% × 按下进度
     *   merge             融合的 k（像素，> 0）
     *   refractionHeight / refractionAmount   折射带宽、强度（强度传负数，和 LENS 一样）
     *   rimWidth / rimSoft / rimAlpha / rimFalloff / lightDir   亮边：看得见的宽、模糊的标准差、0x80/255、衰减、光的方向 (cos45°, sin45°)
     *   shadowShift float4  外阴影的偏移 x、y，边缘的过渡半宽（shadowSpread），透明度 0.1
     *   touchPoint  float4  手指那团光的位置 x、y，透明度（15% × 进度，先乘好），半径（短边 × 1.5）
     *
     * 写法只用 GlassShaders 里已经在这台手机上编过的那几样：float / float2 / float4 / half4，函数定义、if、三元运算、局部变量，
     * 内建函数只有 abs length max min sqrt pow step sign smoothstep mix dot distance（clamp 也没用，写成 min(max())）；
     * half4 和 float4 之间的显式转换照 LiquidGlassShaders.kt（float4(content.eval(…))、return half4(…)）。
     * 没有数组、没有循环、没有注释、没有非 ASCII 字符、没有 #define。
     *
     * main 里的步骤：
     *   1 四块各算距离，按 smin 的权重 h1 h2 h3 合成一个距离 d（四块的距离只算这一遍）
     *   2 离形状远到连阴影都没有（d > 阴影过渡半宽 + 偏移 + 1）：直接透明返回。距离场是 1-利普希茨的（smin 的梯度是凸组合、
     *     拉伸的修正倍数取 min），所以偏移过的距离和 d 最多差偏移那么多，这里返回的像素阴影本来就是 0
     *   3 外阴影：形状外面（d > −1）才算，按往下偏移 4dp 的同一个距离场，1 − smoothstep(−a, a, 距离)，乘 0.1
     *   4 覆盖率 = clamp(0.5 − d)（一个像素宽的抗锯齿）；完全在外面只出阴影
     *   5 只有覆盖到的像素才算梯度 g（四块的梯度按同一组 h 混）、铺色 fl、整块白 gw
     *   6 折射：照 LENS——离边不到带宽时，按 circleMap 曲线朝里取样（d 先夹到 ≤ 0）；梯度单位化。
     *     折射量再乘颈部衰减 neck = min(|g|, 1)：融合颈部两侧的梯度方向相反、混出来很短，不乘的话过了中线取样方向一下子反过来，
     *     底图在颈部中线断开。单独一块时 |g| = 1，和 LENS 一模一样
     *   7 铺色（普通叠加）→ 整块白（相加）→ 手指那团光（相加，同 INTERACTIVE 的式子）
     *   8 亮边（只在贴边那一圈里算）：朝向用另一组梯度 rimGrad——圆角永远取短边的一半（和引擎 HIGHLIGHT 的传法一样），
     *     同样按 h 混；× |n·光|^衰减 × 颈部变淡 min(|梯度|, 1)，相加
     *   9 夹到 0..1，按覆盖率和阴影拼起来（都是先乘好的）
     */
    static final String AGSL = """
            uniform shader content;

            uniform float2 offset;
            uniform float4 shape0;
            uniform float4 shape1;
            uniform float4 shape2;
            uniform float4 shape3;
            uniform float4 warp0;
            uniform float4 warp1;
            uniform float4 warp2;
            uniform float4 warp3;
            uniform float2 corner0;
            uniform float2 corner1;
            uniform float2 corner2;
            uniform float2 corner3;
            uniform float4 fill0;
            uniform float4 fill1;
            uniform float4 fill2;
            uniform float4 fill3;
            uniform float glow0;
            uniform float glow1;
            uniform float glow2;
            uniform float glow3;
            uniform float merge;
            uniform float refractionHeight;
            uniform float refractionAmount;
            uniform float rimWidth;
            uniform float rimSoft;
            uniform float rimAlpha;
            uniform float rimFalloff;
            uniform float2 lightDir;
            uniform float4 shadowShift;
            uniform float4 touchPoint;

            float sdRoundedRect(float2 coord, float2 halfSize, float radius) {
                float2 cornerCoord = abs(coord) - (halfSize - float2(radius));
                float outside = length(max(cornerCoord, 0.0)) - radius;
                float inside = min(max(cornerCoord.x, cornerCoord.y), 0.0);
                return outside + inside;
            }

            float safeSign(float value) {
                return value < 0.0 ? -1.0 : 1.0;
            }

            float2 safeNormalize(float2 value, float2 fallback) {
                float len = length(value);
                if (len > 0.001) {
                    return value / len;
                }
                return fallback;
            }

            float2 gradSdRoundedRect(float2 coord, float2 halfSize, float radius) {
                float2 cornerCoord = abs(coord) - (halfSize - float2(radius));
                if (cornerCoord.x >= 0.0 || cornerCoord.y >= 0.0) {
                    float2 outside = max(cornerCoord, 0.0);
                    float outsideLength = length(outside);
                    if (outsideLength > 0.001) {
                        return sign(coord) * (outside / outsideLength);
                    }
                    float useX = step(cornerCoord.y, cornerCoord.x);
                    return float2(
                        useX * safeSign(coord.x),
                        (1.0 - useX) * safeSign(coord.y)
                    );
                } else {
                    float gradX = step(cornerCoord.y, cornerCoord.x);
                    return sign(coord) * float2(gradX, 1.0 - gradX);
                }
            }

            float circleMap(float x) {
                return 1.0 - sqrt(1.0 - x * x);
            }

            float mergeWeight(float a, float b) {
                return min(max(0.5 + 0.5 * (b - a) / merge, 0.0), 1.0);
            }

            float2 warpPoint(float2 q, float4 m) {
                return float2(m.x * q.x + m.y * q.y, m.z * q.x + m.w * q.y);
            }

            float2 warpGrad(float2 g, float4 m) {
                return float2(m.x * g.x + m.z * g.y, m.y * g.x + m.w * g.y);
            }

            float shapeSd(float2 p, float4 s, float4 m, float2 c) {
                return sdRoundedRect(warpPoint(p - s.xy, m), s.zw, c.x) * c.y;
            }

            float2 shapeGrad(float2 p, float4 s, float4 m, float2 c) {
                float gradRadius = min(c.x * 1.5, min(s.z, s.w));
                return warpGrad(gradSdRoundedRect(warpPoint(p - s.xy, m), s.zw, gradRadius), m);
            }

            float2 rimGrad(float2 p, float4 s, float4 m) {
                return warpGrad(gradSdRoundedRect(warpPoint(p - s.xy, m), s.zw, min(s.z, s.w)), m);
            }

            float sceneSd(float2 p) {
                float d = shapeSd(p, shape0, warp0, corner0);
                float b = shapeSd(p, shape1, warp1, corner1);
                float h = mergeWeight(d, b);
                d = mix(b, d, h) - merge * h * (1.0 - h);
                b = shapeSd(p, shape2, warp2, corner2);
                h = mergeWeight(d, b);
                d = mix(b, d, h) - merge * h * (1.0 - h);
                b = shapeSd(p, shape3, warp3, corner3);
                h = mergeWeight(d, b);
                d = mix(b, d, h) - merge * h * (1.0 - h);
                return d;
            }

            half4 main(float2 coord) {
                float2 p = coord + offset;

                float d0 = shapeSd(p, shape0, warp0, corner0);
                float d1 = shapeSd(p, shape1, warp1, corner1);
                float d2 = shapeSd(p, shape2, warp2, corner2);
                float d3 = shapeSd(p, shape3, warp3, corner3);
                float h1 = mergeWeight(d0, d1);
                float d = mix(d1, d0, h1) - merge * h1 * (1.0 - h1);
                float h2 = mergeWeight(d, d2);
                d = mix(d2, d, h2) - merge * h2 * (1.0 - h2);
                float h3 = mergeWeight(d, d3);
                d = mix(d3, d, h3) - merge * h3 * (1.0 - h3);

                if (d > shadowShift.z + abs(shadowShift.x) + abs(shadowShift.y) + 1.0) {
                    return half4(0.0, 0.0, 0.0, 0.0);
                }

                float shadow = 0.0;
                if (d > -1.0) {
                    float ss = sceneSd(p - shadowShift.xy);
                    shadow = shadowShift.w * (1.0 - smoothstep(-shadowShift.z, shadowShift.z, ss));
                }

                float cover = min(max(0.5 - d, 0.0), 1.0);
                if (cover <= 0.0) {
                    return half4(0.0, 0.0, 0.0, shadow);
                }

                float2 g = shapeGrad(p, shape0, warp0, corner0);
                g = mix(shapeGrad(p, shape1, warp1, corner1), g, h1);
                g = mix(shapeGrad(p, shape2, warp2, corner2), g, h2);
                g = mix(shapeGrad(p, shape3, warp3, corner3), g, h3);
                float4 fl = mix(fill3, mix(fill2, mix(fill1, fill0, h1), h2), h3);
                float gw = mix(glow3, mix(glow2, mix(glow1, glow0, h1), h2), h3);

                float neck = min(length(g), 1.0);
                float2 grad = safeNormalize(g, float2(0.0));
                float2 refractedCoord = coord;
                if (-d < refractionHeight) {
                    float sd = min(d, 0.0);
                    float amount = circleMap(1.0 - -sd / refractionHeight) * refractionAmount * neck;
                    refractedCoord = coord + amount * grad;
                }

                float4 color = float4(content.eval(refractedCoord));
                color = fl + color * (1.0 - fl.a);
                color = color + float4(gw);

                float spot = 1.0 - smoothstep(touchPoint.w * 0.5, touchPoint.w, distance(p, touchPoint.xy));
                color = color + float4(touchPoint.z * spot);

                float band = 1.0 - smoothstep(rimWidth - rimSoft, rimWidth + rimSoft, -d);
                if (band > 0.0) {
                    float2 rg = rimGrad(p, shape0, warp0);
                    rg = mix(rimGrad(p, shape1, warp1), rg, h1);
                    rg = mix(rimGrad(p, shape2, warp2), rg, h2);
                    rg = mix(rimGrad(p, shape3, warp3), rg, h3);
                    float facing = pow(abs(dot(safeNormalize(rg, float2(0.0)), lightDir)), rimFalloff);
                    float rim = rimAlpha * band * facing * min(length(rg), 1.0);
                    color = color + float4(rim);
                }

                color = min(max(color, 0.0), 1.0);
                float4 result = color * cover + float4(0.0, 0.0, 0.0, shadow) * (1.0 - cover);
                return half4(result);
            }
            """;

    /**
     * 八块那支（第五步甲新写的，**没在真机上编过**）。逐行照上面四块那支展开，写法一样都没多：
     *   - uniform：shape / warp / corner / fill / glow 每组从 0..3 续到 0..7，紧跟在 *3 后面；全局的那 11 个一样
     *   - 辅助函数（sdRoundedRect 到 rimGrad）一字不差
     *   - sceneSd、main 的 d0..d3 / h1..h3、梯度 g、亮边 rg：照同样的句子续写 4..7 块（每块一句，顺序和四块那支一样往后接）
     *   - fl、gw：同一个嵌套的 mix，多套四层（h4..h7）
     *   - 其余（阴影、覆盖率、折射、铺色、手指光、亮边、拼起来）一字不差
     * 仍然没有数组、没有循环、没有注释、没有非 ASCII、没有 #define；内建函数和四块那支同一张单子。测试里逐段核对过这些。
     * 编不过时 GlassBlob 打 "glass: blob8 shader failed: …"，那个 GlassBlob 前四块退回四块那支、后面的画色块。
     */
    static final String AGSL8 = """
            uniform shader content;

            uniform float2 offset;
            uniform float4 shape0;
            uniform float4 shape1;
            uniform float4 shape2;
            uniform float4 shape3;
            uniform float4 shape4;
            uniform float4 shape5;
            uniform float4 shape6;
            uniform float4 shape7;
            uniform float4 warp0;
            uniform float4 warp1;
            uniform float4 warp2;
            uniform float4 warp3;
            uniform float4 warp4;
            uniform float4 warp5;
            uniform float4 warp6;
            uniform float4 warp7;
            uniform float2 corner0;
            uniform float2 corner1;
            uniform float2 corner2;
            uniform float2 corner3;
            uniform float2 corner4;
            uniform float2 corner5;
            uniform float2 corner6;
            uniform float2 corner7;
            uniform float4 fill0;
            uniform float4 fill1;
            uniform float4 fill2;
            uniform float4 fill3;
            uniform float4 fill4;
            uniform float4 fill5;
            uniform float4 fill6;
            uniform float4 fill7;
            uniform float glow0;
            uniform float glow1;
            uniform float glow2;
            uniform float glow3;
            uniform float glow4;
            uniform float glow5;
            uniform float glow6;
            uniform float glow7;
            uniform float merge;
            uniform float refractionHeight;
            uniform float refractionAmount;
            uniform float rimWidth;
            uniform float rimSoft;
            uniform float rimAlpha;
            uniform float rimFalloff;
            uniform float2 lightDir;
            uniform float4 shadowShift;
            uniform float4 touchPoint;

            float sdRoundedRect(float2 coord, float2 halfSize, float radius) {
                float2 cornerCoord = abs(coord) - (halfSize - float2(radius));
                float outside = length(max(cornerCoord, 0.0)) - radius;
                float inside = min(max(cornerCoord.x, cornerCoord.y), 0.0);
                return outside + inside;
            }

            float safeSign(float value) {
                return value < 0.0 ? -1.0 : 1.0;
            }

            float2 safeNormalize(float2 value, float2 fallback) {
                float len = length(value);
                if (len > 0.001) {
                    return value / len;
                }
                return fallback;
            }

            float2 gradSdRoundedRect(float2 coord, float2 halfSize, float radius) {
                float2 cornerCoord = abs(coord) - (halfSize - float2(radius));
                if (cornerCoord.x >= 0.0 || cornerCoord.y >= 0.0) {
                    float2 outside = max(cornerCoord, 0.0);
                    float outsideLength = length(outside);
                    if (outsideLength > 0.001) {
                        return sign(coord) * (outside / outsideLength);
                    }
                    float useX = step(cornerCoord.y, cornerCoord.x);
                    return float2(
                        useX * safeSign(coord.x),
                        (1.0 - useX) * safeSign(coord.y)
                    );
                } else {
                    float gradX = step(cornerCoord.y, cornerCoord.x);
                    return sign(coord) * float2(gradX, 1.0 - gradX);
                }
            }

            float circleMap(float x) {
                return 1.0 - sqrt(1.0 - x * x);
            }

            float mergeWeight(float a, float b) {
                return min(max(0.5 + 0.5 * (b - a) / merge, 0.0), 1.0);
            }

            float2 warpPoint(float2 q, float4 m) {
                return float2(m.x * q.x + m.y * q.y, m.z * q.x + m.w * q.y);
            }

            float2 warpGrad(float2 g, float4 m) {
                return float2(m.x * g.x + m.z * g.y, m.y * g.x + m.w * g.y);
            }

            float shapeSd(float2 p, float4 s, float4 m, float2 c) {
                return sdRoundedRect(warpPoint(p - s.xy, m), s.zw, c.x) * c.y;
            }

            float2 shapeGrad(float2 p, float4 s, float4 m, float2 c) {
                float gradRadius = min(c.x * 1.5, min(s.z, s.w));
                return warpGrad(gradSdRoundedRect(warpPoint(p - s.xy, m), s.zw, gradRadius), m);
            }

            float2 rimGrad(float2 p, float4 s, float4 m) {
                return warpGrad(gradSdRoundedRect(warpPoint(p - s.xy, m), s.zw, min(s.z, s.w)), m);
            }

            float sceneSd(float2 p) {
                float d = shapeSd(p, shape0, warp0, corner0);
                float b = shapeSd(p, shape1, warp1, corner1);
                float h = mergeWeight(d, b);
                d = mix(b, d, h) - merge * h * (1.0 - h);
                b = shapeSd(p, shape2, warp2, corner2);
                h = mergeWeight(d, b);
                d = mix(b, d, h) - merge * h * (1.0 - h);
                b = shapeSd(p, shape3, warp3, corner3);
                h = mergeWeight(d, b);
                d = mix(b, d, h) - merge * h * (1.0 - h);
                b = shapeSd(p, shape4, warp4, corner4);
                h = mergeWeight(d, b);
                d = mix(b, d, h) - merge * h * (1.0 - h);
                b = shapeSd(p, shape5, warp5, corner5);
                h = mergeWeight(d, b);
                d = mix(b, d, h) - merge * h * (1.0 - h);
                b = shapeSd(p, shape6, warp6, corner6);
                h = mergeWeight(d, b);
                d = mix(b, d, h) - merge * h * (1.0 - h);
                b = shapeSd(p, shape7, warp7, corner7);
                h = mergeWeight(d, b);
                d = mix(b, d, h) - merge * h * (1.0 - h);
                return d;
            }

            half4 main(float2 coord) {
                float2 p = coord + offset;

                float d0 = shapeSd(p, shape0, warp0, corner0);
                float d1 = shapeSd(p, shape1, warp1, corner1);
                float d2 = shapeSd(p, shape2, warp2, corner2);
                float d3 = shapeSd(p, shape3, warp3, corner3);
                float d4 = shapeSd(p, shape4, warp4, corner4);
                float d5 = shapeSd(p, shape5, warp5, corner5);
                float d6 = shapeSd(p, shape6, warp6, corner6);
                float d7 = shapeSd(p, shape7, warp7, corner7);
                float h1 = mergeWeight(d0, d1);
                float d = mix(d1, d0, h1) - merge * h1 * (1.0 - h1);
                float h2 = mergeWeight(d, d2);
                d = mix(d2, d, h2) - merge * h2 * (1.0 - h2);
                float h3 = mergeWeight(d, d3);
                d = mix(d3, d, h3) - merge * h3 * (1.0 - h3);
                float h4 = mergeWeight(d, d4);
                d = mix(d4, d, h4) - merge * h4 * (1.0 - h4);
                float h5 = mergeWeight(d, d5);
                d = mix(d5, d, h5) - merge * h5 * (1.0 - h5);
                float h6 = mergeWeight(d, d6);
                d = mix(d6, d, h6) - merge * h6 * (1.0 - h6);
                float h7 = mergeWeight(d, d7);
                d = mix(d7, d, h7) - merge * h7 * (1.0 - h7);

                if (d > shadowShift.z + abs(shadowShift.x) + abs(shadowShift.y) + 1.0) {
                    return half4(0.0, 0.0, 0.0, 0.0);
                }

                float shadow = 0.0;
                if (d > -1.0) {
                    float ss = sceneSd(p - shadowShift.xy);
                    shadow = shadowShift.w * (1.0 - smoothstep(-shadowShift.z, shadowShift.z, ss));
                }

                float cover = min(max(0.5 - d, 0.0), 1.0);
                if (cover <= 0.0) {
                    return half4(0.0, 0.0, 0.0, shadow);
                }

                float2 g = shapeGrad(p, shape0, warp0, corner0);
                g = mix(shapeGrad(p, shape1, warp1, corner1), g, h1);
                g = mix(shapeGrad(p, shape2, warp2, corner2), g, h2);
                g = mix(shapeGrad(p, shape3, warp3, corner3), g, h3);
                g = mix(shapeGrad(p, shape4, warp4, corner4), g, h4);
                g = mix(shapeGrad(p, shape5, warp5, corner5), g, h5);
                g = mix(shapeGrad(p, shape6, warp6, corner6), g, h6);
                g = mix(shapeGrad(p, shape7, warp7, corner7), g, h7);
                float4 fl = mix(fill7, mix(fill6, mix(fill5, mix(fill4, mix(fill3, mix(fill2, mix(fill1, fill0, h1), h2), h3), h4), h5), h6), h7);
                float gw = mix(glow7, mix(glow6, mix(glow5, mix(glow4, mix(glow3, mix(glow2, mix(glow1, glow0, h1), h2), h3), h4), h5), h6), h7);

                float neck = min(length(g), 1.0);
                float2 grad = safeNormalize(g, float2(0.0));
                float2 refractedCoord = coord;
                if (-d < refractionHeight) {
                    float sd = min(d, 0.0);
                    float amount = circleMap(1.0 - -sd / refractionHeight) * refractionAmount * neck;
                    refractedCoord = coord + amount * grad;
                }

                float4 color = float4(content.eval(refractedCoord));
                color = fl + color * (1.0 - fl.a);
                color = color + float4(gw);

                float spot = 1.0 - smoothstep(touchPoint.w * 0.5, touchPoint.w, distance(p, touchPoint.xy));
                color = color + float4(touchPoint.z * spot);

                float band = 1.0 - smoothstep(rimWidth - rimSoft, rimWidth + rimSoft, -d);
                if (band > 0.0) {
                    float2 rg = rimGrad(p, shape0, warp0);
                    rg = mix(rimGrad(p, shape1, warp1), rg, h1);
                    rg = mix(rimGrad(p, shape2, warp2), rg, h2);
                    rg = mix(rimGrad(p, shape3, warp3), rg, h3);
                    rg = mix(rimGrad(p, shape4, warp4), rg, h4);
                    rg = mix(rimGrad(p, shape5, warp5), rg, h5);
                    rg = mix(rimGrad(p, shape6, warp6), rg, h6);
                    rg = mix(rimGrad(p, shape7, warp7), rg, h7);
                    float facing = pow(abs(dot(safeNormalize(rg, float2(0.0)), lightDir)), rimFalloff);
                    float rim = rimAlpha * band * facing * min(length(rg), 1.0);
                    color = color + float4(rim);
                }

                color = min(max(color, 0.0), 1.0);
                float4 result = color * cover + float4(0.0, 0.0, 0.0, shadow) * (1.0 - cover);
                return half4(result);
            }
            """;

    /** 一支着色器装几块（AGSL8 → 8，其余 → 4）。 */
    static int slotsOf(String agsl) {
        return AGSL8.equals(agsl) ? MAX : MAX4;
    }

}
