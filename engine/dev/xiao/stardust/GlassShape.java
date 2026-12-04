/*
 * 连续曲率的圆角（iOS 那种），逐行照搬自 Kyant 的形状库 io.github.kyant0:shapes 1.2.1
 * （https://github.com/Kyant0/Shapes，Apache License 2.0，作者 Kyant；源码在本机
 *  本机大文件.nosync/downloads/liquidglass/kyant-shapes/src/commonMain/com/kyant/shapes/）的两个文件：
 *   ContinuousCurvatureRoundedRectangleCornerBuilder.kt   一个角的 10 个控制点（三段三次贝塞尔）怎么算
 *   RoundedRectangleOutline.kt                            走矩形、普通圆弧还是连续曲率的判断；四个角怎么拼成一圈
 * 另外照了 RoundedRectangle.kt、Capsule.kt、UnevenRoundedRectangle.kt 里“圆角先夹到 0..短边的一半”的那几行。
 * 原版的液态玻璃库（Kyant0/AndroidLiquidGlass）所有的 Capsule() / RoundedRectangle() 都是这个库的，默认样式就是连续曲率。
 * 许可全文见工程根目录的 第三方许可.md。
 *
 * 相对原文的改动（Apache 许可要求写明）：Kotlin 换成 Java；路径不直接往 Compose 的 Path 里写，先写进一个 float 数组
 * （好在电脑上测，见 tools/glassshapetest），再灌进 android.graphics.Path；一个角的控制点写进现成的数组，不每次新建；
 * 另加了“点在不在轮廓里”的判断（contains）和几个方便用的入口。算式、运算次序、常数一个没动。
 */
package dev.xiao.stardust;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;

/**
 * 玻璃和控件的轮廓：圆角矩形、四个角各不相同的圆角矩形、胶囊——圆角是连续曲率的（从直边到弧是慢慢弯过去的，不是一下子拐进圆弧）。
 * 开工卡“主控的裁决”第 11 条。全部只在主线程用（内部有共用的草稿数组）。
 *
 * 什么时候是哪种轮廓（照搬 RoundedRectangleOutline.kt 开头的两个 when）：
 *   圆角全是 0                              → 矩形（RECT）
 *   正方形，并且每个角都顶到了短边的一半      → 普通圆弧，其实就是正圆（ROUND）
 *   其余                                    → 连续曲率（CONTINUOUS）：每个角三段三次贝塞尔，直边上要多占 圆角 × 2/3 那么长
 *                                             （地方不够时按比例少占：胶囊短的那一头一点都不多占）
 *
 * 用法：
 *   GlassShape.rounded(path, 宽, 高, 圆角)                       把 path 清空、填成这个形状（左上角在原点），返回 RECT / ROUND / CONTINUOUS
 *   GlassShape.rounded(path, 宽, 高, 左上, 右上, 右下, 左下)      四个角各不相同
 *   GlassShape.capsule(path, 宽, 高)                             胶囊 = 圆角取短边的一半
 *   GlassShape.rounded(path, 左, 上, 宽, 高, 圆角) / capsule(path, 左, 上, 宽, 高)     同上，左上角在 (左, 上)
 *   圆角会自己夹到 0..短边的一半（原版的形状类也是先夹再算）。形状没变就别重建：同一个 Path 对象不动，系统那边裁剪和描边的缓存才用得上。
 *
 *   GlassShape.contains(x, y, 宽, 高, 圆角)                      点在不在轮廓里（点没点中用；原版裁成胶囊的东西，手指要落在胶囊里才算）
 *   new GlassShape.Fill(颜色, 圆角)                               一个 Drawable：按连续曲率填一块色（圆角给 Float.MAX_VALUE 就是胶囊），
 *                                                                当背景、当水波纹的遮罩
 *
 * 给测试用的纯算数入口（不碰安卓的类）：
 *   outline(宽, 高, 圆角, out) / outline(宽, 高, 左上, 右上, 右下, 左下, out)
 *       返回哪种轮廓；是 CONTINUOUS 时往 out 里写 FLOATS（80）个数 = 40 个点，顺序固定：
 *       起点，三段曲线（各 3 个点）——右上角；然后三次“连线到的点，三段曲线”——右下、左下、左上；最后闭合。
 *   cornerBezierPoints(tH, tV, 草稿)                              一个角的 20 个数（原版 getCornerBezierPoints）
 */
final class GlassShape {
    static final int RECT = 0, ROUND = 1, CONTINUOUS = 2;
    /** 连续曲率的一圈有 40 个点：1 + 9（右上）+ 3 × (1 + 9)。 */
    static final int FLOATS = 80;

    private GlassShape() {}

    // ================================================================= ContinuousCurvatureRoundedRectangleCornerBuilder.kt

    private static final double SQRT_2 = 1.4142135623730951;
    private static final double FRAC_PI_4 = 0.7853981633974483;
    private static final double FRAC_1_SQRT_2 = 0.7071067811865476;

    /** 原版 Default 那一个的两个参数（:11-12）。 */
    static final double EXTENDED_FRACTION = 2.0 / 3.0, ARC_FRACTION = 0.5;

    private static final double theta = (1.0 - ARC_FRACTION) * FRAC_PI_4;
    private static final double cos = Math.cos(theta);
    private static final double sin = Math.sin(theta);
    private static final double cot = 1.0 / Math.tan(theta);
    private static final double cos2 = cos * cos;
    private static final double sin2 = sin * sin;
    private static final double cos3 = cos2 * cos;
    private static final double sin3 = sin2 * sin;

    private static final double k0 =
            27.0 * (SQRT_2 - 6.0 * cos + 6.0 * SQRT_2 * cos2 - 4.0 * cos3) * cot +
                    2.0 * sin * (-9.0 + 2.0 * (SQRT_2 - 2.0 * sin) * sin3 + 2.0 * SQRT_2 * cos * (9.0 + sin2) - 2.0 * cos2 * (9.0 + 2.0 * sin2));
    private static final double k1 =
            -81.0 * (-2.0 + SQRT_2 + 4.0 * (-1.0 + SQRT_2) * cos + 2.0 * (-2.0 + SQRT_2) * cos2) * cot -
                    4.0 * sin * (-9.0 + 9.0 * SQRT_2 + SQRT_2 * sin3 + (-2.0 + SQRT_2) * cos * (9.0 + sin2));
    private static final double k2 =
            9.0 * (9.0 * (-4.0 + 3.0 * SQRT_2 + (-6.0 + 4.0 * SQRT_2) * cos) * cot + (-6.0 + 4.0 * SQRT_2) * sin);
    private static final double k3 =
            27.0 * (10.0 - 7.0 * SQRT_2) * cot;

    /** 原版的 cache（:35-45）：两头各是 0 或 1 的四种组合先算好。 */
    private static final double[][][] CACHE = {
            {
                    buildEvenCornerBezierPoints(0.0, new double[20]),
                    buildUnevenCornerBezierPoints(0.0, 1.0, new double[20])
            },
            {
                    buildUnevenCornerBezierPoints(1.0, 0.0, new double[20]),
                    buildEvenCornerBezierPoints(1.0, new double[20])
            }
    };

    /** 共用的草稿：一个角的 20 个数、一圈的 80 个数。只在主线程用。 */
    private static final double[] SCRATCH = new double[20];
    private static final float[] RING = new float[FLOATS];

    /**
     * 一个角的 10 个控制点（20 个数），原版 getCornerBezierPoints（:47-59）。坐标以圆角半径为单位：角所在的那个正方形是 0..1，
     * 起点在上边（x 可以是负的 = 往直边上多占的那一段），终点在右边（y 可以大于 1）。
     * tH、tV（0..1）= 横、竖两个方向各有多少地方可以多占。返回的要么是先算好的（别改），要么是填好的 scratch。
     */
    static double[] cornerBezierPoints(double tH, double tV, double[] scratch) {
        final int i;
        if (tH == 0.0) i = 0;
        else if (tH == 1.0) i = 1;
        else return buildCornerBezierPoints(tH, tV, scratch);
        final int j;
        if (tV == 0.0) j = 0;
        else if (tV == 1.0) j = 1;
        else return buildCornerBezierPoints(tH, tV, scratch);
        return CACHE[i][j];
    }

    private static double[] buildCornerBezierPoints(double tH, double tV, double[] out) {
        if (tH == tV) {
            return buildEvenCornerBezierPoints(tH, out);
        } else {
            return buildUnevenCornerBezierPoints(tH, tV, out);
        }
    }

    private static double[] buildEvenCornerBezierPoints(double t, double[] out) {
        double k = EXTENDED_FRACTION * t;

        double kappa = solveCubicSingle(k3, k2, k1 + 8.0 * (-k) * sin3 * sin, k0);

        double x3 = FRAC_1_SQRT_2 + (-FRAC_1_SQRT_2 + sin) / kappa;
        double y3 = 1.0 - FRAC_1_SQRT_2 + (FRAC_1_SQRT_2 - cos) / kappa;
        double x2 = x3 - y3 * cot;
        double x1 = x2 - 1.5 * kappa * y3 * y3 / sin3;
        double x0 = -k;

        double x6 = 1.0 - y3;
        double y6 = 1.0 - x3;
        double y7 = 1.0 - x2;
        double y8 = 1.0 - x1;
        double y9 = 1.0 - x0;

        double a = 1.5 * kappa;
        double g = cos2 - sin2;
        double x36 = x6 - x3;
        double y36 = y6 - y3;
        double c = -(cos * y36 - sin * x36);
        double lambda = (-g + Math.sqrt(g * g - 4.0 * a * c)) / (2.0 * a);
        double x4 = x3 + lambda * cos;
        double y4 = y3 + lambda * sin;
        double x5 = x6 - lambda * sin;
        double y5 = y6 - lambda * cos;

        return fill(out, x0, 0.0, x1, 0.0, x2, 0.0, x3, y3, x4, y4, x5, y5, x6, y6, 1.0, y7, 1.0, y8, 1.0, y9);
    }

    private static double[] buildUnevenCornerBezierPoints(double tH, double tV, double[] out) {
        double kH = EXTENDED_FRACTION * tH;
        double kV = EXTENDED_FRACTION * tV;

        double kappa3 = solveCubicSingle(k3, k2, k1 + 8.0 * (-kH) * sin3 * sin, k0);
        double kappa6 = solveCubicSingle(k3, k2, k1 + 8.0 * (-kV) * sin3 * sin, k0);

        double x3 = FRAC_1_SQRT_2 + (-FRAC_1_SQRT_2 + sin) / kappa3;
        double y3 = 1.0 - FRAC_1_SQRT_2 + (FRAC_1_SQRT_2 - cos) / kappa3;
        double x2 = x3 - y3 * cot;
        double x1 = x2 - 1.5 * kappa3 * y3 * y3 / sin3;
        double x0 = -kH;

        double x3p = FRAC_1_SQRT_2 + (-FRAC_1_SQRT_2 + sin) / kappa6;
        double y3p = 1.0 - FRAC_1_SQRT_2 + (FRAC_1_SQRT_2 - cos) / kappa6;
        double x2p = x3p - y3p * cot;
        double x1p = x2p - 1.5 * kappa6 * y3p * y3p / sin3;
        double x0p = -kV;
        double x6 = 1.0 - y3p;
        double y6 = 1.0 - x3p;
        double y7 = 1.0 - x2p;
        double y8 = 1.0 - x1p;
        double y9 = 1.0 - x0p;

        double a = 1.5 * kappa3;
        double b = 1.5 * kappa6;
        double g = cos2 - sin2;
        double x36 = x6 - x3;
        double y36 = y6 - y3;
        double c = -(cos * y36 - sin * x36);
        double d = sin * y36 - cos * x36;
        double p = 2.0 * (d / b);
        double q = g * g * g / (a * b * b);
        double r = (a * d * d + c * g * g) / (a * b * b);
        double lambda6 = solveDepressedQuarticSingle(p, q, r);
        double lambda3 = (-d - b * lambda6 * lambda6) / g;
        double x4 = x3 + lambda3 * cos;
        double y4 = y3 + lambda3 * sin;
        double x5 = x6 - lambda6 * sin;
        double y5 = y6 - lambda6 * cos;

        return fill(out, x0, 0.0, x1, 0.0, x2, 0.0, x3, y3, x4, y4, x5, y5, x6, y6, 1.0, y7, 1.0, y8, 1.0, y9);
    }

    /** 原版这里是 doubleArrayOf(…)，这里写进现成的数组。 */
    private static double[] fill(double[] out,
            double x0, double y0, double x1, double y1, double x2, double y2, double x3, double y3, double x4, double y4,
            double x5, double y5, double x6, double y6, double x7, double y7, double x8, double y8, double x9, double y9) {
        out[0] = x0;
        out[1] = y0;
        out[2] = x1;
        out[3] = y1;
        out[4] = x2;
        out[5] = y2;
        out[6] = x3;
        out[7] = y3;
        out[8] = x4;
        out[9] = y4;
        out[10] = x5;
        out[11] = y5;
        out[12] = x6;
        out[13] = y6;
        out[14] = x7;
        out[15] = y7;
        out[16] = x8;
        out[17] = y8;
        out[18] = x9;
        out[19] = y9;
        return out;
    }

    private static double solveCubicSingle(double a, double b, double c, double d) {
        double f = ((3.0 * c / a) - (b * b) / (a * a)) / 3.0;
        double g = ((2.0 * b * b * b) / (a * a * a) - (9.0 * b * c) / (a * a) + (27.0 * d) / a) / 27.0;
        double h = g * g / 4.0 + f * f * f / 27.0;
        double sqrtH = Math.sqrt(h);
        return Math.cbrt(-g / 2.0 + sqrtH) + Math.cbrt(-g / 2.0 - sqrtH) - b / (3.0 * a);
    }

    private static double solveDepressedQuarticSingle(double p, double q, double r) {
        double b = -p / 2.0;
        double c = -r;
        double d = r * p / 2.0 - q * q / 8.0;
        double f = ((3.0 * c) - (b * b)) / 3.0;
        double g = ((2.0 * b * b * b) - (9.0 * b * c) + (27.0 * d)) / 27.0;
        double r2 = Math.sqrt(-f * f * f / 27.0);          // 原版这里又叫 r（盖住了参数），下面那一行用的是这个新的
        double phi = Math.acos(-g / (2.0 * r2));
        double y = 2.0 * Math.sqrt(-f / 3.0) * Math.cos(phi / 3.0);
        double z = y - b / 3.0;
        double u = Math.sqrt(2.0 * z - p);
        return (u - Math.sqrt(u * u - 4.0 * (z + q / (2.0 * u)))) / 2.0;
    }

    // ================================================================= RoundedRectangleOutline.kt

    /** 四个角一样（原版 :11-44）。radius 要先夹好（见 clamp）。是 CONTINUOUS 时往 out 里写 FLOATS 个数。 */
    static int outline(float width, float height, float radius, float[] out) {
        float maxRadius = Math.min(width, height) * 0.5f;
        if (radius == 0f) {
            return RECT;
        } else if (width == height && radius >= maxRadius) {
            return ROUND;
        } else {
            continuousCurvatureRoundedRectanglePath(width, height, radius, out);
            return CONTINUOUS;
        }
    }

    /** 四个角各不相同（原版 :46-90）。 */
    static int outline(float width, float height, float topLeft, float topRight, float bottomRight, float bottomLeft, float[] out) {
        float maxRadius = Math.min(width, height) * 0.5f;
        if (topLeft == 0f && topRight == 0f && bottomRight == 0f && bottomLeft == 0f) {
            return RECT;
        } else if (width == height && topLeft >= maxRadius && topRight >= maxRadius && bottomRight >= maxRadius && bottomLeft >= maxRadius) {
            return ROUND;
        } else {
            continuousCurvatureRoundedRectanglePath(width, height, topLeft, topRight, bottomRight, bottomLeft, out);
            return CONTINUOUS;
        }
    }

    private static double coerceIn(double v, double min, double max) {
        return v < min ? min : (v > max ? max : v);
    }

    /** 原版的 moveTo / lineTo：记一个点。 */
    private static int put(float[] out, int n, float x, float y) {
        out[n] = x;
        out[n + 1] = y;
        return n + 2;
    }

    /** 原版的 cubicTo：记三个点。 */
    private static int put(float[] out, int n, float x1, float y1, float x2, float y2, float x3, float y3) {
        out[n] = x1;
        out[n + 1] = y1;
        out[n + 2] = x2;
        out[n + 3] = y2;
        out[n + 4] = x3;
        out[n + 5] = y3;
        return n + 6;
    }

    /** 原版 :92-189。下面从“右上角”到“左上角”四段和原文一行对一行（moveTo / lineTo / cubicTo 换成了 put）。 */
    private static void continuousCurvatureRoundedRectanglePath(float width, float height, float radius, float[] out) {
        double w = width;
        double h = height;

        double r = radius;
        double tW = coerceIn((width * 0.5 - r) / r, 0.0, 1.0);
        double tH = coerceIn((height * 0.5 - r) / r, 0.0, 1.0);
        double[] p = cornerBezierPoints(tW, tH, SCRATCH);
        int n = 0;

        double x = w - r;
        double y = 0.0;
        n = put(out, n, (float) (x + p[0] * r), (float) (y + p[1] * r));
        n = put(out, n,
            (float) (x + p[2] * r), (float) (y + p[3] * r),
            (float) (x + p[4] * r), (float) (y + p[5] * r),
            (float) (x + p[6] * r), (float) (y + p[7] * r)
        );
        n = put(out, n,
            (float) (x + p[8] * r), (float) (y + p[9] * r),
            (float) (x + p[10] * r), (float) (y + p[11] * r),
            (float) (x + p[12] * r), (float) (y + p[13] * r)
        );
        n = put(out, n,
            (float) (x + p[14] * r), (float) (y + p[15] * r),
            (float) (x + p[16] * r), (float) (y + p[17] * r),
            (float) (x + p[18] * r), (float) (y + p[19] * r)
        );

        x = w - r;
        y = h;
        n = put(out, n, (float) (x + p[18] * r), (float) (y - p[19] * r));
        n = put(out, n,
            (float) (x + p[16] * r), (float) (y - p[17] * r),
            (float) (x + p[14] * r), (float) (y - p[15] * r),
            (float) (x + p[12] * r), (float) (y - p[13] * r)
        );
        n = put(out, n,
            (float) (x + p[10] * r), (float) (y - p[11] * r),
            (float) (x + p[8] * r), (float) (y - p[9] * r),
            (float) (x + p[6] * r), (float) (y - p[7] * r)
        );
        n = put(out, n,
            (float) (x + p[4] * r), (float) (y - p[5] * r),
            (float) (x + p[2] * r), (float) (y - p[3] * r),
            (float) (x + p[0] * r), (float) (y - p[1] * r)
        );

        x = r;
        y = h;
        n = put(out, n, (float) (x - p[0] * r), (float) (y - p[1] * r));
        n = put(out, n,
            (float) (x - p[2] * r), (float) (y - p[3] * r),
            (float) (x - p[4] * r), (float) (y - p[5] * r),
            (float) (x - p[6] * r), (float) (y - p[7] * r)
        );
        n = put(out, n,
            (float) (x - p[8] * r), (float) (y - p[9] * r),
            (float) (x - p[10] * r), (float) (y - p[11] * r),
            (float) (x - p[12] * r), (float) (y - p[13] * r)
        );
        n = put(out, n,
            (float) (x - p[14] * r), (float) (y - p[15] * r),
            (float) (x - p[16] * r), (float) (y - p[17] * r),
            (float) (x - p[18] * r), (float) (y - p[19] * r)
        );

        x = r;
        y = 0.0;
        n = put(out, n, (float) (x - p[18] * r), (float) (y + p[19] * r));
        n = put(out, n,
            (float) (x - p[16] * r), (float) (y + p[17] * r),
            (float) (x - p[14] * r), (float) (y + p[15] * r),
            (float) (x - p[12] * r), (float) (y + p[13] * r)
        );
        n = put(out, n,
            (float) (x - p[10] * r), (float) (y + p[11] * r),
            (float) (x - p[8] * r), (float) (y + p[9] * r),
            (float) (x - p[6] * r), (float) (y + p[7] * r)
        );
        n = put(out, n,
            (float) (x - p[4] * r), (float) (y + p[5] * r),
            (float) (x - p[2] * r), (float) (y + p[3] * r),
            (float) (x - p[0] * r), (float) (y + p[1] * r)
        );
    }

    /** 原版 :191-309。每个角各算各的控制点。 */
    private static void continuousCurvatureRoundedRectanglePath(float width, float height,
            float topLeft, float topRight, float bottomRight, float bottomLeft, float[] out) {
        double w = width;
        double h = height;

        double r = topRight;
        double tW = coerceIn((width * 0.5 - r) / r, 0.0, 1.0);
        double tH = coerceIn((height * 0.5 - r) / r, 0.0, 1.0);
        double[] p = cornerBezierPoints(tW, tH, SCRATCH);
        int n = 0;

        double x = w - r;
        double y = 0.0;
        n = put(out, n, (float) (x + p[0] * r), (float) (y + p[1] * r));
        n = put(out, n,
            (float) (x + p[2] * r), (float) (y + p[3] * r),
            (float) (x + p[4] * r), (float) (y + p[5] * r),
            (float) (x + p[6] * r), (float) (y + p[7] * r)
        );
        n = put(out, n,
            (float) (x + p[8] * r), (float) (y + p[9] * r),
            (float) (x + p[10] * r), (float) (y + p[11] * r),
            (float) (x + p[12] * r), (float) (y + p[13] * r)
        );
        n = put(out, n,
            (float) (x + p[14] * r), (float) (y + p[15] * r),
            (float) (x + p[16] * r), (float) (y + p[17] * r),
            (float) (x + p[18] * r), (float) (y + p[19] * r)
        );

        r = bottomRight;
        tW = coerceIn((width * 0.5 - r) / r, 0.0, 1.0);
        tH = coerceIn((height * 0.5 - r) / r, 0.0, 1.0);
        p = cornerBezierPoints(tW, tH, SCRATCH);

        x = w - r;
        y = h;
        n = put(out, n, (float) (x + p[18] * r), (float) (y - p[19] * r));
        n = put(out, n,
            (float) (x + p[16] * r), (float) (y - p[17] * r),
            (float) (x + p[14] * r), (float) (y - p[15] * r),
            (float) (x + p[12] * r), (float) (y - p[13] * r)
        );
        n = put(out, n,
            (float) (x + p[10] * r), (float) (y - p[11] * r),
            (float) (x + p[8] * r), (float) (y - p[9] * r),
            (float) (x + p[6] * r), (float) (y - p[7] * r)
        );
        n = put(out, n,
            (float) (x + p[4] * r), (float) (y - p[5] * r),
            (float) (x + p[2] * r), (float) (y - p[3] * r),
            (float) (x + p[0] * r), (float) (y - p[1] * r)
        );

        r = bottomLeft;
        tW = coerceIn((width * 0.5 - r) / r, 0.0, 1.0);
        tH = coerceIn((height * 0.5 - r) / r, 0.0, 1.0);
        p = cornerBezierPoints(tW, tH, SCRATCH);

        x = r;
        y = h;
        n = put(out, n, (float) (x - p[0] * r), (float) (y - p[1] * r));
        n = put(out, n,
            (float) (x - p[2] * r), (float) (y - p[3] * r),
            (float) (x - p[4] * r), (float) (y - p[5] * r),
            (float) (x - p[6] * r), (float) (y - p[7] * r)
        );
        n = put(out, n,
            (float) (x - p[8] * r), (float) (y - p[9] * r),
            (float) (x - p[10] * r), (float) (y - p[11] * r),
            (float) (x - p[12] * r), (float) (y - p[13] * r)
        );
        n = put(out, n,
            (float) (x - p[14] * r), (float) (y - p[15] * r),
            (float) (x - p[16] * r), (float) (y - p[17] * r),
            (float) (x - p[18] * r), (float) (y - p[19] * r)
        );

        r = topLeft;
        tW = coerceIn((width * 0.5 - r) / r, 0.0, 1.0);
        tH = coerceIn((height * 0.5 - r) / r, 0.0, 1.0);
        p = cornerBezierPoints(tW, tH, SCRATCH);

        x = r;
        y = 0.0;
        n = put(out, n, (float) (x - p[18] * r), (float) (y + p[19] * r));
        n = put(out, n,
            (float) (x - p[16] * r), (float) (y + p[17] * r),
            (float) (x - p[14] * r), (float) (y + p[15] * r),
            (float) (x - p[12] * r), (float) (y + p[13] * r)
        );
        n = put(out, n,
            (float) (x - p[10] * r), (float) (y + p[11] * r),
            (float) (x - p[8] * r), (float) (y + p[9] * r),
            (float) (x - p[6] * r), (float) (y + p[7] * r)
        );
        n = put(out, n,
            (float) (x - p[4] * r), (float) (y + p[5] * r),
            (float) (x - p[2] * r), (float) (y + p[3] * r),
            (float) (x - p[0] * r), (float) (y + p[1] * r)
        );
    }

    // ================================================================= 往 android.graphics.Path 里灌

    /** 圆角夹到 0..短边的一半（RoundedRectangle.kt:32、UnevenRoundedRectangle.kt:39-43 的 fastCoerceIn(0f, maxRadius)）。 */
    static float clamp(float radius, float width, float height) {
        float max = Math.min(width, height) * 0.5f;
        return radius < 0f ? 0f : (radius > max ? max : radius);
    }

    /** 把 path 清空，填成 宽 × 高、四个角一样的形状（左上角在原点）。返回 RECT / ROUND / CONTINUOUS。 */
    static int rounded(Path path, float width, float height, float radius) {
        final float r = clamp(radius, width, height);
        path.rewind();
        final int kind = outline(width, height, r, RING);
        if (kind == RECT) path.addRect(0f, 0f, width, height, Path.Direction.CW);
        else if (kind == ROUND) path.addRoundRect(0f, 0f, width, height, r, r, Path.Direction.CW);
        else pour(path, RING);
        return kind;
    }

    /** 同上，四个角各不相同。 */
    static int rounded(Path path, float width, float height, float topLeft, float topRight, float bottomRight, float bottomLeft) {
        final float tl = clamp(topLeft, width, height), tr = clamp(topRight, width, height);
        final float br = clamp(bottomRight, width, height), bl = clamp(bottomLeft, width, height);
        path.rewind();
        final int kind = outline(width, height, tl, tr, br, bl, RING);
        if (kind == RECT) path.addRect(0f, 0f, width, height, Path.Direction.CW);
        else if (kind == ROUND) path.addRoundRect(0f, 0f, width, height, tl, tl, Path.Direction.CW);      // 走到这里四个角都是短边的一半：正圆
        else pour(path, RING);
        return kind;
    }

    /** 胶囊：圆角 = 短边的一半（Capsule.kt:28-35）。 */
    static int capsule(Path path, float width, float height) {
        return rounded(path, width, height, Math.min(width, height) * 0.5f);
    }

    /** 左上角在 (left, top) 的版本。 */
    static int rounded(Path path, float left, float top, float width, float height, float radius) {
        final int kind = rounded(path, width, height, radius);
        if (left != 0f || top != 0f) path.offset(left, top);
        return kind;
    }

    static int capsule(Path path, float left, float top, float width, float height) {
        return rounded(path, left, top, width, height, Math.min(width, height) * 0.5f);
    }

    /** 原版 :113-187 那一串 moveTo / cubicTo / lineTo / close，照 outline 写出的顺序灌进去。 */
    private static void pour(Path path, float[] p) {
        path.moveTo(p[0], p[1]);
        int n = 2;
        for (int corner = 0; corner < 4; corner++) {
            if (corner > 0) {
                path.lineTo(p[n], p[n + 1]);
                n += 2;
            }
            for (int i = 0; i < 3; i++) {
                path.cubicTo(p[n], p[n + 1], p[n + 2], p[n + 3], p[n + 4], p[n + 5]);
                n += 6;
            }
        }
        path.close();
    }

    // ================================================================= 点在不在轮廓里

    /**
     * 点 (px, py) 在不在 宽 × 高、圆角 radius 的轮廓里（左上角是原点；圆角会先夹好，给 Float.MAX_VALUE 就是胶囊）。
     * 原版裁成这种形状的东西，点没点中就是按这条轮廓算的。连续曲率的那种：把每段曲线切成 16 小段，数从这一点往右的射线穿过轮廓几次。
     */
    static boolean contains(float px, float py, float width, float height, float radius) {
        if (!(width > 0f) || !(height > 0f)) return false;
        if (px < 0f || py < 0f || px > width || py > height) return false;
        final float r = clamp(radius, width, height);
        final int kind = outline(width, height, r, RING);
        if (kind == RECT) return true;
        if (kind == ROUND) {
            float dx = px - width * 0.5f, dy = py - height * 0.5f;
            return dx * dx + dy * dy <= r * r;
        }
        final float[] p = RING;
        boolean inside = false;
        float ax = p[0], ay = p[1];
        int n = 2;
        for (int corner = 0; corner < 4; corner++) {
            if (corner > 0) {
                inside ^= crosses(px, py, ax, ay, p[n], p[n + 1]);
                ax = p[n];
                ay = p[n + 1];
                n += 2;
            }
            for (int i = 0; i < 3; i++) {
                final float x0 = ax, y0 = ay, x1 = p[n], y1 = p[n + 1], x2 = p[n + 2], y2 = p[n + 3], x3 = p[n + 4], y3 = p[n + 5];
                for (int s = 1; s <= 16; s++) {
                    final float t = s / 16f, u = 1f - t;
                    final float bx = u * u * u * x0 + 3f * u * u * t * x1 + 3f * u * t * t * x2 + t * t * t * x3;
                    final float by = u * u * u * y0 + 3f * u * u * t * y1 + 3f * u * t * t * y2 + t * t * t * y3;
                    inside ^= crosses(px, py, ax, ay, bx, by);
                    ax = bx;
                    ay = by;
                }
                n += 6;
            }
        }
        inside ^= crosses(px, py, ax, ay, p[0], p[1]);
        return inside;
    }

    /** 从 (px, py) 往右的射线穿不穿过 (ax, ay)–(bx, by) 这一小段。 */
    private static boolean crosses(float px, float py, float ax, float ay, float bx, float by) {
        if ((ay > py) == (by > py)) return false;
        return px < (bx - ax) * (py - ay) / (by - ay) + ax;
    }

    // ================================================================= 一块按这种形状填的色

    /**
     * 按连续曲率填一块色的 Drawable（当背景、当水波纹的遮罩；安卓自带的圆角色块是普通圆弧）。
     * radius 是像素，给 Float.MAX_VALUE 就是胶囊。形状只在大小变了的时候重建。
     */
    static final class Fill extends Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private final float radius;
        private int builtW = -1, builtH = -1;

        Fill(int argb, float radius) {
            paint.setColor(argb);
            this.radius = radius;
        }

        @Override
        public void draw(Canvas c) {
            final Rect b = getBounds();
            if (b.isEmpty()) return;
            if (builtW != b.width() || builtH != b.height()) {
                builtW = b.width();
                builtH = b.height();
                rounded(path, builtW, builtH, radius);
            }
            c.save();
            c.translate(b.left, b.top);
            c.drawPath(path, paint);
            c.restore();
        }

        @Override
        public void setAlpha(int alpha) {
            paint.setAlpha(alpha);
            invalidateSelf();
        }

        @Override
        public void setColorFilter(ColorFilter filter) {
            paint.setColorFilter(filter);
            invalidateSelf();
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }
}
