/*
 * 这个文件里的着色器文本照搬自 Kyant0/AndroidLiquidGlass（提交 e09a0cb）：
 *   backdrop/src/commonMain/kotlin/com/kyant/backdrop/internal/Shaders.kt                          （距离函数、折射、带色散的折射、两种高光）
 *   app/src/commonMain/kotlin/com/kyant/backdrop/catalog/utils/InteractiveHighlight.kt             （跟手高光）
 *   app/src/commonMain/kotlin/com/kyant/backdrop/catalog/destinations/ProgressiveBlurContent.kt    （渐进模糊的透明度遮罩）
 *
 *   Copyright 2025 Kyant
 *
 *   Licensed under the Apache License, Version 2.0 (the "License");
 *   you may not use this file except in compliance with the License.
 *   You may obtain a copy of the License at
 *
 *       http://www.apache.org/licenses/LICENSE-2.0
 *
 *   Unless required by applicable law or agreed to in writing, software
 *   distributed under the License is distributed on an "AS IS" BASIS,
 *   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *   See the License for the specific language governing permissions and
 *   limitations under the License.
 *
 * 相对原文只改了两样，别的语句一句都没动（空行里的空格没留；开工卡“主控的裁决”第 4 条：这是全部允许的改动）：
 *
 * 一、三处防除零：safeSign、safeNormalize、改过的 gradSdRoundedRect，以及折射里两个 normalize 换成 safeNormalize。
 *     这几行照搬自 QmDeve/AndroidLiquidGlassView（提交 d4238c5）的 core/src/main/res/raw/liquidglass_effect.agsl
 *     第 71-100、137-139 行。那个文件头上的声明是：
 *
 *   MIT License
 *   Copyright (c) 2025 QmDeve
 *   （仓库根 LICENSE 写的是 Copyright ©️ 2025-2026 Donny Yang；两处是同一份 MIT 条款，全文见工程根目录的 第三方许可.md）
 *
 *   Permission is hereby granted, free of charge, to any person obtaining a copy
 *   of this software and associated documentation files (the "Software"), to deal
 *   in the Software without restriction, including without limitation the rights
 *   to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 *   copies of the Software, and to permit persons to whom the Software is
 *   furnished to do so, subject to the following conditions:
 *
 *   The above copyright notice and this permission notice shall be included in all
 *   copies or substantial portions of the Software.
 *
 *   THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 *   IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 *   FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 *   AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 *   LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 *   OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
 *   SOFTWARE.
 *
 * 二、边界倒着写的 smoothstep：原文在跟手高光和渐进模糊的遮罩里写的是 smoothstep(大, 小, x)，按 GLSL 的规定这种写法
 *     结果未定义。这里改写成 1.0 - smoothstep(小, 大, x)——逐点相等（设 t 是 x 在两个边界之间的位置，
 *     原写法算的是 s(1 - t)，而 s(1 - t) = 1 - s(t)），观感不变。一共三处：
 *       跟手高光    smoothstep(radius, radius * 0.5, dist)          →  1.0 - smoothstep(radius * 0.5, radius, dist)
 *       遮罩两行    smoothstep(size.y, size.y * 0.5, coord.y)       →  1.0 - smoothstep(size.y * 0.5, size.y, coord.y)
 *
 * 另外 MASK_UP（上虚下实的遮罩）不是原版的，是照 开工卡/液态玻璃/01 第 5.7 节的改法推导出来的，下面单独标了。
 */
package dev.xiao.stardust;

import android.graphics.Color;
import android.graphics.RuntimeShader;
import android.util.Log;

/**
 * 液态玻璃的着色器仓库。每一段整个进程只编译一次；编不过打一行日志（标签 原工程，“glass shader 名字: 原因”），之后一直返回 null，
 * 调用方按“没有这一级效果”画（没有折射 / 亮边整圈一样亮）——着色器写错了只有到手机上才知道，所以这行日志一定要看。
 *
 * 用法（全是静态方法，只在主线程用）：
 *   RuntimeShader s = GlassShaders.get(GlassShaders.LENS);     // 共用的那一个；可能是 null
 *   s.setFloatUniform(...);                                    // 设完参数立刻建 RenderEffect，或立刻拿画笔去画；
 *                                                              // 别人随后再改它的参数，不影响已经建好的效果、已经录下的那一笔
 *   GlassShaders.color(s, "color", 0x26FFFFFF);                // 颜色一律走这里（乘不乘透明度由 PREMULTIPLY 一处说了算，见下）
 *   GlassShaders.color(s, "color", Color.WHITE, 0.15f * p);    // 同上，透明度另给（动画里用，不用先拼成整数颜色）
 *   GlassShaders.obtain(kind, mine)                            // SHARED 开着返回共用的；关了就在 mine[kind] 里给这块玻璃单独建一个
 *   GlassShaders.compile("名字", "AGSL 文本")                  // 自己写的着色器也走这里，出错同样留日志
 *   GlassShaders.warm()                                        // 页面打开前先把几段都编好，免得第一次按下时卡一下；返回编过了几段
 *
 * 七段各自的 uniform（单位全是像素）：
 *   LENS             size(2) offset(2) cornerRadii(4：左上、右上、右下、左下) refractionHeight refractionAmount(传负数) depthEffect(0/1)；
 *                    输入画面叫 "content"
 *   LENS_DISPERSION  同上，多一个 chromaticAberration（原版开了就传 1）
 *   HIGHLIGHT        size(2) cornerRadii(4，**永远传“短边的一半”**，不是玻璃真实的圆角) color(颜色，透明度传 1) angle(弧度) falloff
 *   AMBIENT          size(2) cornerRadii(4，同上) angle(弧度，原版写死 45°) falloff(原版写死 1)
 *   INTERACTIVE      size(2) color(颜色：白 @ 0.15×按下进度) radius(短边×1.5) position(2，手指位置，夹在控件范围内)
 *   MASK             size(2) tint(颜色) tintIntensity(原版 0.8)；输入画面叫 "content"。上实下虚
 *   MASK_UP          同 MASK，方向倒过来（上虚下实）。**这一段不是原版的，是照 01 第 5.7 节的改法推导出来的**
 *   其中 LENS、LENS_DISPERSION、HIGHLIGHT、AMBIENT、MASK、MASK_UP 由 GlassSurface 自己设参数（它记着上次给亮边设了什么），
 *   别的地方不要直接改这几段共用对象的 uniform；控件自己要用的一般只有 INTERACTIVE。
 *
 * 半透明颜色怎么喂（PREMULTIPLY，默认 true = 自己先乘好透明度，开工卡“主控的裁决”第 3 条）：
 *   【2026-12-03 晚作者在真机上定的】默认曾按下面的推理改成 false（原样喂），装机后作者的原话是“这个光效你为什么改？眼睛都要被闪瞎了”
 *   ——按下那团光成了一片死白。他认可的是先乘好的那一版（中心约 38/255 的淡光）。所以默认固定为 true，不要再改回去；
 *   下面“原版在安卓上原样喂”的推理只留作记录，真机上不成立或不是作者要的。
 *   原版在安卓上是把颜色**原样**交给系统的（androidMain/…/RuntimeShader.kt：shader.setColorUniform(name, color.toColorLong())），
 *   系统的 setColorUniform 只把颜色转到当前色域、不乘透明度（layout(color) 的 uniform 进出都是“没乘过的”）。这几段着色器又都是直接
 *   “return color * 亮度”，所以半透明的白喂进去红绿蓝是满的：按这个推，跟手高光（白 @ 15% × 进度，“相加”叠上去）在安卓上的原版
 *   是中心很亮的一团光，不是 15% 的淡光（这是读源码推出来的，没在真机上对过）。作者要的是“和原版一模一样”，所以默认照原版原样喂。
 *   开工卡“主控的裁决”第 3 条写的是“自己先乘好”（原版作者在桌面端是这么做的，skikoMain/…/RuntimeShader.kt:66-70；
 *   当时安卓上乘不乘没查到）。现在查到了：安卓上的原版没乘。两种喂法都留着：PREMULTIPLY = true 就是第 3 条的喂法
 *   （白 @ 15% 喂进去的是 (0.15, 0.15, 0.15, 0.15)，叠在纯黑上中心约 38/255）。样板页上有一块把两种并排画出来，真机上对着原版的演示包挑。
 *   只影响半透明的颜色，现在只有跟手高光一处：亮边喂的是不透明的颜色，两种喂法结果一样；渐进模糊遮罩的着色原版用的也是不透明色，
 *   原工程 自己给半透明着色时固定先乘（GlassSurface 里明说了 premultiply = true），不跟这个开关走。
 *
 * 另一个开关（只在第一次用到某段之前改才有效）：
 *   SHARED   true（默认）：所有玻璃共用同一个 RuntimeShader 对象。真机上要是发现两块参数不同的玻璃互相串了，改成 false，
 *            GlassSurface 就会每块玻璃自己建一个（obtain）
 */
final class GlassShaders {
    static final int LENS = 0, LENS_DISPERSION = 1, HIGHLIGHT = 2, AMBIENT = 3, INTERACTIVE = 4, MASK = 5, MASK_UP = 6;
    static final int COUNT = 7;
    private static final String[] NAMES = {"Refraction", "RefractionWithDispersion", "Default", "Ambient",
            "InteractiveHighlight", "AlphaMask", "AlphaMaskUp"};

    static boolean SHARED = true;
    /** 半透明颜色交给着色器之前要不要自己先乘好透明度。false（默认）= 原样喂，和原版在安卓上一样；true = 开工卡裁决第 3 条的喂法。随时可改。 */
    static boolean PREMULTIPLY = true;

    private static final RuntimeShader[] shared = new RuntimeShader[COUNT];
    private static final boolean[] failed = new boolean[COUNT];

    private GlassShaders() {}

    // ---- 公用：圆角矩形距离函数（Shaders.kt:22-48；gradSdRoundedRect 换成了 QmDeve 带保护的写法，另加 safeSign / safeNormalize）----
    private static final String ROUNDED_RECT_SDF = """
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
            """;

    // ---- 折射（Shaders.kt:51-84）。grad 那一行按 QmDeve 的写法拆成三行，两个 normalize 换成 safeNormalize ----
    private static final String LENS_HEAD = """
            uniform shader content;

            uniform float2 size;
            uniform float2 offset;
            uniform float4 cornerRadii;
            uniform float refractionHeight;
            uniform float refractionAmount;
            uniform float depthEffect;
            """;

    private static final String LENS_BODY = """

            float circleMap(float x) {
                return 1.0 - sqrt(1.0 - x * x);
            }

            half4 main(float2 coord) {
                float2 halfSize = size * 0.5;
                float2 centeredCoord = (coord + offset) - halfSize;
                float radius = radiusAt(centeredCoord, cornerRadii);

                float sd = sdRoundedRect(centeredCoord, halfSize, radius);
                if (-sd >= refractionHeight) {
                    return content.eval(coord);
                }
                sd = min(sd, 0.0);

                float d = circleMap(1.0 - -sd / refractionHeight) * refractionAmount;
                float gradRadius = min(radius * 1.5, min(halfSize.x, halfSize.y));
                float2 shapeGrad = gradSdRoundedRect(centeredCoord, halfSize, gradRadius);
                float2 depthGrad = safeNormalize(centeredCoord, shapeGrad);
                float2 grad = safeNormalize(shapeGrad + depthEffect * depthGrad, shapeGrad);

                float2 refractedCoord = coord + d * grad;
            """;

    private static final String LENS_TAIL = """
                return content.eval(refractedCoord);
            }
            """;

    // ---- 带色散的折射多出来的那一截（Shaders.kt:119-157），七次取样的权重一个数都不改 ----
    private static final String DISPERSION_TAIL = """
                float dispersionIntensity = chromaticAberration * ((centeredCoord.x * centeredCoord.y) / (halfSize.x * halfSize.y));
                float2 dispersedCoord = d * grad * dispersionIntensity;

                half4 color = half4(0.0);

                half4 red = content.eval(refractedCoord + dispersedCoord);
                color.r += red.r / 3.5;
                color.a += red.a / 7.0;

                half4 orange = content.eval(refractedCoord + dispersedCoord * (2.0 / 3.0));
                color.r += orange.r / 3.5;
                color.g += orange.g / 7.0;
                color.a += orange.a / 7.0;

                half4 yellow = content.eval(refractedCoord + dispersedCoord * (1.0 / 3.0));
                color.r += yellow.r / 3.5;
                color.g += yellow.g / 3.5;
                color.a += yellow.a / 7.0;

                half4 green = content.eval(refractedCoord);
                color.g += green.g / 3.5;
                color.a += green.a / 7.0;

                half4 cyan = content.eval(refractedCoord - dispersedCoord * (1.0 / 3.0));
                color.g += cyan.g / 3.5;
                color.b += cyan.b / 3.0;
                color.a += cyan.a / 7.0;

                half4 blue = content.eval(refractedCoord - dispersedCoord * (2.0 / 3.0));
                color.b += blue.b / 3.0;
                color.a += blue.a / 7.0;

                half4 purple = content.eval(refractedCoord - dispersedCoord);
                color.r += purple.r / 7.0;
                color.b += purple.b / 3.0;
                color.a += purple.a / 7.0;

                return color;
            }
            """;

    // ---- 默认高光（Shaders.kt:161-181）----
    private static final String HIGHLIGHT_HEAD = """
            uniform float2 size;
            uniform float4 cornerRadii;
            layout(color) uniform half4 color;
            uniform float angle;
            uniform float falloff;
            """;

    private static final String HIGHLIGHT_BODY = """

            half4 main(float2 coord) {
                float2 halfSize = size * 0.5;
                float2 centeredCoord = coord - halfSize;
                float radius = radiusAt(centeredCoord, cornerRadii);

                float gradRadius = min(radius * 1.5, min(halfSize.x, halfSize.y));
                float2 grad = gradSdRoundedRect(centeredCoord, halfSize, gradRadius);
                float2 normal = float2(cos(angle), sin(angle));
                float d = dot(grad, normal);
                float intensity = pow(abs(d), falloff);
                return color * intensity;
            }
            """;

    // ---- 环境高光（Shaders.kt:184-204）----
    private static final String AMBIENT_HEAD = """
            uniform float2 size;
            uniform float4 cornerRadii;
            uniform float angle;
            uniform float falloff;
            """;

    private static final String AMBIENT_BODY = """

            half4 main(float2 coord) {
                float2 halfSize = size * 0.5;
                float2 centeredCoord = coord - halfSize;
                float radius = radiusAt(centeredCoord, cornerRadii);

                float gradRadius = min(radius * 1.5, min(halfSize.x, halfSize.y));
                float2 grad = gradSdRoundedRect(centeredCoord, halfSize, gradRadius);
                float2 normal = float2(cos(angle), sin(angle));
                float d = dot(grad, normal);
                float intensity = pow(abs(d), falloff);
                float t = step(0.0, d);
                return half4(t, t, t, 1.0) * intensity;
            }
            """;

    // ---- 跟手高光（utils/InteractiveHighlight.kt:45-54）。smoothstep 那一行按文件头第二条改写过 ----
    private static final String INTERACTIVE_SRC = """
            uniform float2 size;
            layout(color) uniform half4 color;
            uniform float radius;
            uniform float2 position;

            half4 main(float2 coord) {
                float dist = distance(coord, position);
                float intensity = 1.0 - smoothstep(radius * 0.5, radius, dist);
                return color * intensity;
            }
            """;

    // ---- 渐进模糊的透明度遮罩（destinations/ProgressiveBlurContent.kt:44-54）。两行 smoothstep 按文件头第二条改写过 ----
    private static final String MASK_SRC = """
            uniform shader content;

            uniform float2 size;
            layout(color) uniform half4 tint;
            uniform float tintIntensity;

            half4 main(float2 coord) {
                float blurAlpha = 1.0 - smoothstep(size.y * 0.5, size.y, coord.y);
                float tintAlpha = 1.0 - smoothstep(size.y * 0.5, size.y, coord.y);
                return mix(content.eval(coord) * blurAlpha, tint * tintAlpha, tintIntensity);
            }
            """;

    /** 某一段的完整 AGSL 文本（拼好距离函数之后的）。 */
    static String source(int kind) {
        switch (kind) {
            case LENS:
                return LENS_HEAD + "\n" + ROUNDED_RECT_SDF + LENS_BODY + LENS_TAIL;
            case LENS_DISPERSION:
                return LENS_HEAD + "uniform float chromaticAberration;\n\n" + ROUNDED_RECT_SDF + LENS_BODY + DISPERSION_TAIL;
            case HIGHLIGHT:
                return HIGHLIGHT_HEAD + "\n" + ROUNDED_RECT_SDF + HIGHLIGHT_BODY;
            case AMBIENT:
                return AMBIENT_HEAD + "\n" + ROUNDED_RECT_SDF + AMBIENT_BODY;
            case INTERACTIVE:
                return INTERACTIVE_SRC;
            case MASK:
                return MASK_SRC;
            case MASK_UP:
                // 推导出来的（01 第 5.7 节的改法）：把两处遮罩从“上实下虚”换成“上虚下实”，别的不动
                return MASK_SRC.replace("1.0 - smoothstep(size.y * 0.5, size.y, coord.y)", "smoothstep(0.0, size.y * 0.5, coord.y)");
            default:
                throw new IllegalArgumentException("glass shader " + kind);
        }
    }

    /** 共用的那一个。编不过返回 null（日志只打一次）。 */
    static RuntimeShader get(int kind) {
        RuntimeShader s = shared[kind];
        if (s != null || failed[kind]) return s;
        s = compile(NAMES[kind], source(kind));
        if (s == null) failed[kind] = true;
        shared[kind] = s;
        return s;
    }

    /** 这一段在这台机器上能不能用（会顺手把它编出来）。 */
    static boolean available(int kind) {
        return get(kind) != null;
    }

    /**
     * 一块玻璃要用某一段时走这里：SHARED 开着就是共用的那个；关了就在它自己的 mine 数组（长度 COUNT）里建一个留着。
     * 已经知道编不过就直接返回 null，不再试。
     */
    static RuntimeShader obtain(int kind, RuntimeShader[] mine) {
        if (SHARED || mine == null) return get(kind);
        if (mine[kind] != null) return mine[kind];
        if (failed[kind] || get(kind) == null) return null;
        mine[kind] = compile(NAMES[kind], source(kind));
        return mine[kind];
    }

    /** 包起来建：构造的那一刻就在编译着色器，写错了只有手机上才知道。 */
    static RuntimeShader compile(String name, String agsl) {
        try {
            return new RuntimeShader(agsl);
        } catch (Throwable t) {
            Log.e("Stardust", "glass shader " + name + ": " + t);
            return null;
        }
    }

    /** 把七段都先编好；返回编过了几段（样板页打开时打进日志）。 */
    static int warm() {
        int ok = 0;
        for (int i = 0; i < COUNT; i++) if (get(i) != null) ok++;
        return ok;
    }

    /** 给 layout(color) 的 uniform 喂颜色（乘不乘透明度看 PREMULTIPLY，理由见类头）。argb 是普通的 0xAARRGGBB。 */
    static void color(RuntimeShader s, String name, int argb) {
        color(s, name, argb, 1f);
    }

    /** 同上，透明度再乘一个 alpha（0..1）。不产生对象。 */
    static void color(RuntimeShader s, String name, int argb, float alpha) {
        color(s, name, argb, alpha, PREMULTIPLY);
    }

    /** 同上，这一次明说乘不乘（样板页把两种并排画出来用）。 */
    static void color(RuntimeShader s, String name, int argb, float alpha, boolean premultiply) {
        float a = (argb >>> 24) / 255f * Math.max(0f, Math.min(1f, alpha));
        float k = premultiply ? a : 1f;
        float r = ((argb >> 16) & 0xFF) / 255f * k, g = ((argb >> 8) & 0xFF) / 255f * k, b = (argb & 0xFF) / 255f * k;
        s.setColorUniform(name, Color.pack(r, g, b, a));
    }
}
