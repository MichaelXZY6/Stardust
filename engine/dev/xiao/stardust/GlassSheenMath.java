/*
 * SHEEN（菲涅尔 + 眩光 + 暗边）里“只是算数”的那部分，外加它唯一的那段着色器文本。出处：
 *
 *   一、三样效果的式子照 liquid-glass-studio（iyinchao/liquid-glass-studio，MIT，Copyright (c) 2024 Charles Yin）的
 *       src/shaders/fragment-main.glsl 菲涅尔（:567-588）、眩光（:591-626）、暗边（:176-222、:637）改写，
 *       推导和坑见 开工卡/液态玻璃/升级/11-studio着色器.md 第 3.8、3.9、3.10、5.3、6.2 节。改了的地方：
 *         · 单位换成像素：k = (500 / range)² / 1500 / 密度（11 第 5.3 节第 4 条），range 夹到 ≥ 1（第 2 条）；
 *         · pow 的底数先夹到 ≥ 0（第 1 条）；length(normal) 换成真梯度长度——单块圆角矩形处处是 1，所以直接不乘（第 3 条）；
 *         · 眩光方向不用 atan：sin / cos(2(φ − θ)) 用单位法线的倍角 (nx² − ny², 2 nx ny) 直接展开，θ 的 cos2θ、sin2θ 在 Java 里算好；
 *           “对侧”= 法线和远处那个亮点的方向点乘 > 0（原文按角度区间判，等价于以远处亮点为中心的半圆）；
 *         · 角度直接按安卓屏幕坐标（y 朝下）给：亮点对准 原工程 亮边的 45°，即左上（近侧）和右下（对侧）（10 第四节“眩光角度”）；
 *         · 暗边：沿周长那一路（128 个轮廓点的数组 + 循环）不搬，只用真实法线的倍角（等于 studio 的 darkEdgeLighting = 1，11 第 5.2 节）；
 *           原文 acos 之后按“进度”做 smoothstep，这里把两头的门槛换算到 cos 那一侧（cos(π·进度) 单调），着色器里不用 acos。
 *           两头的值和原文一样，中间过渡的曲线形状略有不同；
 *         · 眩光的颜色：原文按底下像素在 LCH 里提亮（L + 150w、C + 30w，L 上限 120）。底色已知的件（气泡、发送键）在 Java 里把
 *           w = 1 时的“提亮色”算好传进去，着色器里按 w 在底色和它之间线性插（近似）；“玻璃”档底色不知道，用白色相加近似（11 第 6.2 节）。
 *       这些改法都是自己写的，没有抄 studio 的代码行。
 *
 *   二、radiusAt、sdRoundedRect、safeSign、safeNormalize、gradSdRoundedRect 五个函数一字不改抄自本工程 GlassShaders.java 的
 *       ROUNDED_RECT_SDF（那里写明了来自 Kyant0/AndroidLiquidGlass e09a0cb，Apache 2.0，Copyright 2025 Kyant；
 *       保护写法来自 QmDeve/AndroidLiquidGlassView，MIT）。
 *
 * 许可全文见工程根目录的 第三方许可.md。
 */
package dev.xiao.stardust;

/**
 * SHEEN 的算数：不碰任何安卓类，电脑上直接测（tools/glasssheentest/run.sh）。真正去画的是 GlassSheen。
 *
 *   Preset                    一档的用量（只存用量，不存颜色；10 第四节那张表）：GLASS / BUBBLE_ACCENT / BUBBLE_NEUTRAL / SEND
 *   Params                    一次画要设的全部 uniform（GlassSheen 每次画之前现填，不缓存颜色）
 *   shade(Params, x, y, out)  和着色器逐句对应的 Java 版：这一点画出来的颜色（先乘好透明度）。测试拿它核对
 *   toLch / fromLch / glarePeak   sRGB ↔ LCH（D65）、“提亮色”
 *   AGSL / UNIFORMS           着色器全文、Java 要设的 uniform 名字
 *
 * 长度全是像素（调用方给密度）。
 */
final class GlassSheenMath {
    private GlassSheenMath() {}

    // ================================================================= 档

    /** 一档的用量。range、宽度是 dp；factor 是 0..1。暗边一律宽 1dp、range 0.75、fade 0.67（studio 的默认值）。 */
    static final class Preset {
        final String name;
        final float fresnelFactor, fresnelRange, fresnelHardness;
        final float glareFactor, glareRange, glareHardness, glareConvergence, glareOpposite;
        final float darkFactor, darkWidthDp, darkRange, darkFade;
        /** true = “玻璃”档：底色不知道，眩光用白色相加（第二笔 PLUS）；false = 底色已知，眩光按底色严格算、和别的一笔画完。 */
        final boolean additiveGlare;

        Preset(String name, float fresnelFactor, float fresnelRange, float fresnelHardness,
               float glareFactor, float glareRange, float glareConvergence, float glareOpposite,
               float darkFactor, boolean additiveGlare) {
            this.name = name;
            this.fresnelFactor = fresnelFactor;
            this.fresnelRange = fresnelRange;
            this.fresnelHardness = fresnelHardness;
            this.glareFactor = glareFactor;
            this.glareRange = glareRange;
            this.glareHardness = DEFAULT_GLARE_HARDNESS;
            this.glareConvergence = glareConvergence;
            this.glareOpposite = glareOpposite;
            this.darkFactor = darkFactor;
            this.darkWidthDp = DARK_WIDTH_DP;
            this.darkRange = DARK_RANGE;
            this.darkFade = DARK_FADE;
            this.additiveGlare = additiveGlare;
        }

        @Override
        public String toString() {
            return name;
        }
    }

    /** studio 的默认值：眩光硬度 20 / 100（Controls.tsx，11 第 3.9 节的表）；暗边 1 CSS 像素宽、range 75、fade 67（第 3.10 节的表）。 */
    static final float DEFAULT_GLARE_HARDNESS = 0.20f;
    static final float DARK_WIDTH_DP = 1f, DARK_RANGE = 0.75f, DARK_FADE = 0.67f;
    /** 菲涅尔的混合权重 = 菲涅尔 × 强度 × 0.7（fragment-main.glsl:587）。 */
    static final float FRESNEL_MIX = 0.7f;
    /** 眩光近侧的倍数 1.2、对侧 1.2 × opposite（:606-610）。 */
    static final float GLARE_NEAR = 1.2f;
    /** 眩光提亮：L + 150、C + 30，L 上限 120（:612-616）。 */
    static final float GLARE_L = 150f, GLARE_C = 30f, GLARE_L_MAX = 120f;
    /**
     * 眩光近侧亮点的方向（安卓屏幕坐标、y 朝下，度）：225° = 左上。两个亮点相对，所以另一个在右下（45°），
     * 和 原工程 亮边的 45° 对齐（GlassSurface hlAngle = 45f，亮边着色器取的是绝对值，两头一样亮）。
     */
    static final float GLARE_NEAR_DEG = 225f;

    //                                                         菲涅尔 factor/range/hardness   眩光 factor/range/收束/对侧   暗边
    static final Preset GLASS = new Preset("glass", 0.20f, 30f, 0.20f, 0.60f, 30f, 0.50f, 0.80f, 0.30f, true);
    static final Preset BUBBLE_ACCENT = new Preset("bubbleAccent", 0.12f, 24f, 0.20f, 0.45f, 24f, 0.50f, 0.80f, 0.15f, false);
    static final Preset BUBBLE_NEUTRAL = new Preset("bubbleNeutral", 0.10f, 24f, 0.20f, 0.30f, 24f, 0.50f, 0.80f, 0.12f, false);
    static final Preset SEND = new Preset("send", 0.15f, 16f, 0.20f, 0.60f, 16f, 0.50f, 0.80f, 0.20f, false);
    static final Preset[] ALL = {GLASS, BUBBLE_ACCENT, BUBBLE_NEUTRAL, SEND};

    /** 着色器的三种画法：0 = 菲涅尔 + 严格眩光 + 暗边（SRC_OVER）；1 = 菲涅尔 + 暗边（“玻璃”档第一笔，SRC_OVER）；2 = 只有白色眩光（第二笔，PLUS）。 */
    static final float MODE_STRICT = 0f, MODE_GLASS = 1f, MODE_GLARE = 2f;

    // ================================================================= 单位换算

    /** range（studio 的 0..100）夹到 ≥ 1，换成“每像素”的 k：(500 / range)² / 1500 / 密度。 */
    static float k(float range, float density) {
        float r = Math.max(1f, range);
        float q = 500f / r;
        return q * q / 1500f / Math.max(0.01f, density);
    }

    /** 贴边系数：min((max(1 + sd·k + hardness, 0))⁵, 1)。sd 是像素距离（里负外正，传进来之前夹到 ≤ 0）。 */
    static float rim(float sd, float k, float hardness) {
        float b = Math.max(1f + sd * k + hardness, 0f);
        float p = b * b * b * b * b;
        return Math.min(p, 1f);
    }

    /** 贴边系数降到 0 的深度（像素）：(1 + hardness) / k。 */
    static float rimReach(float k, float hardness) {
        return (1f + hardness) / Math.max(1e-6f, k);
    }

    // ================================================================= 一次画的 uniform

    /** 一次画要设的全部 uniform。GlassSheen 每次画之前现填（颜色不缓存，10 第四节“颜色不缓存”）。 */
    static final class Params {
        float cx, cy, hx, hy;
        final float[] radii = new float[4];          // 左上、右上、右下、左下（和 GlassShaders 的 cornerRadii 同序）
        float fresnelK, fresnelHard, fresnelMix;
        float glareK, glareHard, glareGain, glareExp;
        float axisCos, axisSin, farX, farY, glareOpp;
        float darkFactor, darkWidth, darkSoft, darkLo, darkHi;
        final float[] base = new float[4], peak = new float[4];
        private final double[] lch = new double[3];
        float reach, mode;
        /** 菲涅尔和眩光的贴边带要不要第二笔（“玻璃”档）。 */
        boolean additive;

        /**
         * 按一档的用量、形状（像素）、底色（0xAARRGGBB；“玻璃”档不看）、密度现填一遍。
         * radii 是四个角（左上、右上、右下、左下），每个夹到短边的一半；传 Float.MAX_VALUE 就是胶囊。
         */
        Params set(Preset p, float l, float t, float r, float b, float[] cornerRadii, int baseArgb, float density) {
            cx = (l + r) * 0.5f;
            cy = (t + b) * 0.5f;
            hx = Math.max(0f, (r - l) * 0.5f);
            hy = Math.max(0f, (b - t) * 0.5f);
            float limit = Math.min(hx, hy);
            for (int i = 0; i < 4; i++) radii[i] = Math.max(0f, Math.min(cornerRadii[i], limit));
            fresnelK = k(p.fresnelRange, density);
            fresnelHard = p.fresnelHardness;
            fresnelMix = Math.max(0f, p.fresnelFactor) * FRESNEL_MIX;
            glareK = k(p.glareRange, density);
            glareHard = p.glareHardness;
            glareGain = GLARE_NEAR * Math.max(0f, p.glareFactor);
            glareExp = 0.1f + Math.max(0f, p.glareConvergence) * 2f;
            glareOpp = Math.max(0f, p.glareOpposite);
            double near = Math.toRadians(GLARE_NEAR_DEG);
            axisCos = (float) Math.cos(2.0 * near);
            axisSin = (float) Math.sin(2.0 * near);
            farX = (float) -Math.cos(near);           // 对侧 = 近侧亮点的反方向
            farY = (float) -Math.sin(near);
            darkFactor = Math.max(0f, p.darkFactor);
            darkWidth = p.darkWidthDp * density;
            darkSoft = 0.5f;                          // studio：max(softness 0, 0.5 / dpr) CSS 像素 = 半个物理像素
            float cov = Math.max(0f, Math.min(1f, p.darkRange));
            float fade = cov * Math.max(0f, Math.min(1f, p.darkFade));
            darkLo = (float) Math.cos(Math.PI * cov);
            darkHi = Math.max(darkLo + 1e-3f, (float) Math.cos(Math.PI * Math.max(0f, cov - fade)));
            unpremultiplied(baseArgb, base);
            unpremultiplied(glarePeak(baseArgb, lch), peak);
            float reachF = fresnelMix > 0f ? rimReach(fresnelK, fresnelHard) : 0f;
            float reachG = glareGain > 0f ? rimReach(glareK, glareHard) : 0f;
            float reachD = darkFactor > 0f ? darkWidth + darkSoft : 0f;
            reach = Math.max(reachF, Math.max(reachG, reachD)) + 1f;
            additive = p.additiveGlare;
            mode = additive ? MODE_GLASS : MODE_STRICT;
            return this;
        }

        /**
         * 只有贴边那一圈要画：圈的宽（从外沿往里，像素）= reach + 0.293 × 最大圆角 + 1。
         * 圆角处离弧 δ 深的点，离两条直边的距离 ≤ R(1 − 1/√2) + δ，所以这圈宽够把所有出颜色的像素包进去。
         */
        float band() {
            float rMax = Math.max(Math.max(radii[0], radii[1]), Math.max(radii[2], radii[3]));
            return reach + (1f - 0.70710678f) * rMax + 1f;
        }
    }

    /** 0xAARRGGBB → 没乘透明度的 r g b，第 4 个数恒为 1（着色器里当不透明的底色用）。 */
    static void unpremultiplied(int argb, float[] out) {
        out[0] = ((argb >> 16) & 0xFF) / 255f;
        out[1] = ((argb >> 8) & 0xFF) / 255f;
        out[2] = (argb & 0xFF) / 255f;
        out[3] = 1f;
    }

    // ================================================================= 和着色器逐句对应的 Java 版

    static float radiusAt(float x, float y, float[] r) {
        if (x >= 0f) return y <= 0f ? r[1] : r[2];
        return y <= 0f ? r[0] : r[3];
    }

    static float sdRoundedRect(float x, float y, float hx, float hy, float r) {
        float cx = Math.abs(x) - (hx - r), cy = Math.abs(y) - (hy - r);
        float ox = Math.max(cx, 0f), oy = Math.max(cy, 0f);
        return (float) Math.sqrt(ox * ox + oy * oy) - r + Math.min(Math.max(cx, cy), 0f);
    }

    private static float sign(float v) {
        return v > 0f ? 1f : (v < 0f ? -1f : 0f);
    }

    private static float safeSign(float v) {
        return v < 0f ? -1f : 1f;
    }

    /** GlassShaders 的 gradSdRoundedRect（带保护的那一版）。out = {gx, gy}。 */
    static void grad(float x, float y, float hx, float hy, float r, float[] out) {
        float cx = Math.abs(x) - (hx - r), cy = Math.abs(y) - (hy - r);
        if (cx >= 0f || cy >= 0f) {
            float ox = Math.max(cx, 0f), oy = Math.max(cy, 0f);
            float len = (float) Math.sqrt(ox * ox + oy * oy);
            if (len > 0.001f) {
                out[0] = sign(x) * ox / len;
                out[1] = sign(y) * oy / len;
                return;
            }
            float useX = cy <= cx ? 1f : 0f;
            out[0] = useX * safeSign(x);
            out[1] = (1f - useX) * safeSign(y);
        } else {
            float gx = cy <= cx ? 1f : 0f;
            out[0] = sign(x) * gx;
            out[1] = sign(y) * (1f - gx);
        }
    }

    private static float smoothstep(float e0, float e1, float x) {
        float t = Math.max(0f, Math.min(1f, (x - e0) / (e1 - e0)));
        return t * t * (3f - 2f * t);
    }

    /** 着色器 main 的 Java 版：点 (x, y) 画出来的颜色（先乘好透明度的 r g b a），按 p.mode 的画法。 */
    static void shade(Params p, float x, float y, float[] out) {
        out[0] = out[1] = out[2] = out[3] = 0f;
        float qx = x - p.cx, qy = y - p.cy;
        float r = radiusAt(qx, qy, p.radii);
        float d = sdRoundedRect(qx, qy, p.hx, p.hy, r);
        if (d > 0.5f) return;
        if (-d > p.reach) return;
        float cover = Math.min(Math.max(0.5f - d, 0f), 1f);
        float sd = Math.min(d, 0f);
        float[] g = new float[2];
        grad(qx, qy, p.hx, p.hy, r, g);
        float len = (float) Math.sqrt(g[0] * g[0] + g[1] * g[1]);
        float nx = len > 0.001f ? g[0] / len : 0f, ny = len > 0.001f ? g[1] / len : -1f;
        float c2 = nx * nx - ny * ny, s2 = 2f * nx * ny;
        float axis = c2 * p.axisCos + s2 * p.axisSin;
        float geo = rim(sd, p.glareK, p.glareHard);
        float side = nx * p.farX + ny * p.farY > 0f ? p.glareOpp : 1f;
        float dir = Math.max((0.5f + 0.5f * axis) * side * p.glareGain, 0f);
        float wg = Math.min((float) Math.pow(dir, p.glareExp), 1f) * geo;
        if (p.mode > 1.5f) {
            float v = wg * cover;
            out[0] = out[1] = out[2] = out[3] = v;
            return;
        }
        float wf = rim(sd, p.fresnelK, p.fresnelHard) * p.fresnelMix;
        float o = p.darkFactor * smoothstep(p.darkLo, p.darkHi, -axis)
                * (1f - smoothstep(p.darkWidth - p.darkSoft, p.darkWidth + p.darkSoft, -sd));
        float cr = wf, cg = wf, cb = wf, ca = wf;
        if (p.mode < 0.5f) {
            float tr = p.base[0] + (p.peak[0] - p.base[0]) * wg;
            float tg = p.base[1] + (p.peak[1] - p.base[1]) * wg;
            float tb = p.base[2] + (p.peak[2] - p.base[2]) * wg;
            cr = tr * wg + cr * (1f - wg);
            cg = tg * wg + cg * (1f - wg);
            cb = tb * wg + cb * (1f - wg);
            ca = wg + ca * (1f - wg);
        }
        cr *= 1f - o;
        cg *= 1f - o;
        cb *= 1f - o;
        ca = o + ca * (1f - o);
        out[0] = cr * cover;
        out[1] = cg * cover;
        out[2] = cb * cover;
        out[3] = ca * cover;
    }

    // ================================================================= 颜色：sRGB ↔ LCH（D65）

    private static double lin(double c) {
        return c <= 0.04045 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4);
    }

    private static double gam(double c) {
        double v = c <= 0.0031308 ? c * 12.92 : 1.055 * Math.pow(c, 1.0 / 2.4) - 0.055;
        return Math.max(0.0, Math.min(1.0, v));
    }

    private static final double XN = 0.95047, YN = 1.0, ZN = 1.08883;

    private static double f(double t) {
        return t > 216.0 / 24389.0 ? Math.cbrt(t) : (24389.0 / 27.0 * t + 16.0) / 116.0;
    }

    private static double fi(double t) {
        return t * t * t > 216.0 / 24389.0 ? t * t * t : (116.0 * t - 16.0) / (24389.0 / 27.0);
    }

    /** sRGB（不看透明度）→ {L, C, H（度）}。 */
    static void toLch(int argb, double[] out) {
        double r = lin(((argb >> 16) & 0xFF) / 255.0), g = lin(((argb >> 8) & 0xFF) / 255.0), b = lin((argb & 0xFF) / 255.0);
        double x = 0.4124564 * r + 0.3575761 * g + 0.1804375 * b;
        double y = 0.2126729 * r + 0.7151522 * g + 0.0721750 * b;
        double z = 0.0193339 * r + 0.1191920 * g + 0.9503041 * b;
        double fx = f(x / XN), fy = f(y / YN), fz = f(z / ZN);
        double l = 116.0 * fy - 16.0, a = 500.0 * (fx - fy), bb = 200.0 * (fy - fz);
        out[0] = l;
        out[1] = Math.sqrt(a * a + bb * bb);
        double h = Math.toDegrees(Math.atan2(bb, a));
        out[2] = h < 0 ? h + 360.0 : h;
    }

    /** {L, C, H} → 不透明的 sRGB（超出色域的分量夹到 0..1）。L 可以超过 100（“比白还亮”，结果夹成白）。 */
    static int fromLch(double l, double c, double hDeg) {
        double h = Math.toRadians(hDeg);
        double a = c * Math.cos(h), bb = c * Math.sin(h);
        double fy = (l + 16.0) / 116.0, fx = fy + a / 500.0, fz = fy - bb / 200.0;
        double x = XN * fi(fx), y = YN * (l > 8.0 ? fy * fy * fy : l / (24389.0 / 27.0)), z = ZN * fi(fz);
        double r = 3.2404542 * x - 1.5371385 * y - 0.4985314 * z;
        double g = -0.9692660 * x + 1.8760108 * y + 0.0415560 * z;
        double b = 0.0556434 * x - 0.2040259 * y + 1.0572252 * z;
        int ri = (int) Math.round(gam(r) * 255.0), gi = (int) Math.round(gam(g) * 255.0), bi = (int) Math.round(gam(b) * 255.0);
        return 0xFF000000 | (ri << 16) | (gi << 8) | bi;
    }

    /** 眩光在 w = 1 时的颜色：底色在 LCH 里 L + 150（上限 120）、C + 30，再转回 sRGB。每次现算，不缓存。 */
    static int glarePeak(int baseArgb) {
        return glarePeak(baseArgb, new double[3]);
    }

    /** 同上，借用 scratch（至少 3 个数）不新建对象（GlassSheen 每次画都调）。 */
    static int glarePeak(int baseArgb, double[] lch) {
        toLch(baseArgb, lch);
        return fromLch(Math.min(GLARE_L_MAX, lch[0] + GLARE_L), lch[1] + GLARE_C, lch[2]);
    }

    // ================================================================= 着色器

    /** Java 要设的全部 uniform。测试核对：每个名字在 AGSL 里声明了一次、也用到了。 */
    static final String[] UNIFORMS = {"center", "halfExtent", "cornerRadii", "fresnel", "glare", "glareAxis", "glareOpp", "dark", "darkEdge",
            "baseColor", "peakColor", "reach", "mode"};

    /**
     * 着色器全文（AGSL），画笔着色器（不取底图）。坐标就是画布坐标（像素）。
     *
     * uniform（GlassSheen.push 设）：
     *   center / halfExtent  float2   形状中心、半宽半高（不叫 halfSize：抄来的函数参数叫这个，同名会遮住）
     *   cornerRadii  float4   四个角（左上、右上、右下、左下），同 GlassShaders 的 cornerRadii
     *   fresnel    float4   k、hardness、混合权重（factor × 0.7）、（不用）
     *   glare      float4   k、hardness、1.2 × factor、收束指数（0.1 + 2 × convergence）
     *   glareAxis  float4   cos2θ、sin2θ（θ = 近侧亮点方向），对侧亮点方向 x、y
     *   glareOpp   float    对侧倍数
     *   dark       float4   factor、宽（像素）、软边（像素）、（不用）
     *   darkEdge   float2   暗边沿周长的两个门槛（cos 那一侧，Java 换算好）
     *   baseColor / peakColor  float4   底色、w = 1 时的眩光色（都没乘透明度，第 4 个分量 1）
     *   reach      float    最深的出颜色的深度（像素），更深的直接透明返回
     *   mode       float    0 严格（一笔）/ 1 玻璃第一笔 / 2 玻璃第二笔（白色眩光，画笔用 PLUS）
     *
     * 写法只用 GlassBlobMath.AGSL / GlassShaders 里已经在这台手机上编过的那几样：float / float2 / float4 / half4，
     * 函数定义、if、三元运算、局部变量、.x .y .z .w .xy .zw 分量；内建函数只有 abs length max min sqrt pow step sign smoothstep mix dot。
     * 没有数组、循环、clamp、注释、非 ASCII、#define。|| 只出现在抄来的 gradSdRoundedRect 里（GlassShaders 原样有）。
     */
    static final String AGSL = """
            uniform float2 center;
            uniform float2 halfExtent;
            uniform float4 cornerRadii;
            uniform float4 fresnel;
            uniform float4 glare;
            uniform float4 glareAxis;
            uniform float glareOpp;
            uniform float4 dark;
            uniform float2 darkEdge;
            uniform float4 baseColor;
            uniform float4 peakColor;
            uniform float reach;
            uniform float mode;

            float radiusAt(float2 centeredCoord, float4 radii) {
                if (centeredCoord.x >= 0.0) {
                    if (centeredCoord.y <= 0.0) return radii.y;
                    else return radii.z;
                } else {
                    if (centeredCoord.y <= 0.0) return radii.x;
                    else return radii.w;
                }
            }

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

            float rimFactor(float sd, float k, float hardness) {
                float b = max(1.0 + sd * k + hardness, 0.0);
                return min(pow(b, 5.0), 1.0);
            }

            half4 main(float2 coord) {
                float2 q = coord - center;
                float r = radiusAt(q, cornerRadii);
                float d = sdRoundedRect(q, halfExtent, r);
                if (d > 0.5) {
                    return half4(0.0, 0.0, 0.0, 0.0);
                }
                if (-d > reach) {
                    return half4(0.0, 0.0, 0.0, 0.0);
                }
                float cover = min(max(0.5 - d, 0.0), 1.0);
                float sd = min(d, 0.0);
                float2 n = safeNormalize(gradSdRoundedRect(q, halfExtent, r), float2(0.0, -1.0));
                float c2 = n.x * n.x - n.y * n.y;
                float s2 = 2.0 * n.x * n.y;
                float axis = c2 * glareAxis.x + s2 * glareAxis.y;
                float geo = rimFactor(sd, glare.x, glare.y);
                float side = dot(n, glareAxis.zw) > 0.0 ? glareOpp : 1.0;
                float dir = max((0.5 + 0.5 * axis) * side * glare.z, 0.0);
                float wg = min(pow(dir, glare.w), 1.0) * geo;
                if (mode > 1.5) {
                    return half4(float4(wg * cover));
                }
                float wf = rimFactor(sd, fresnel.x, fresnel.y) * fresnel.z;
                float o = dark.x * smoothstep(darkEdge.x, darkEdge.y, -axis)
                    * (1.0 - smoothstep(dark.y - dark.z, dark.y + dark.z, -sd));
                float4 color = float4(wf);
                if (mode < 0.5) {
                    float4 tone = mix(baseColor, peakColor, wg);
                    color = float4(tone.x * wg, tone.y * wg, tone.z * wg, wg) + color * (1.0 - wg);
                }
                color = float4(0.0, 0.0, 0.0, o) + color * (1.0 - o);
                return half4(color * cover);
            }
            """;
}
