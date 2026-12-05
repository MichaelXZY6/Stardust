package dev.xiao.stardust;

import android.content.Context;
import android.graphics.RuntimeShader;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.util.Log;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.util.ArrayList;

/**
 * 立体感。作者 2026-12-04：“液态玻璃不够立体”，又给了一句方向——苹果那种立体不是“半透明加模糊”，
 * 是透镜折射、边缘高光、多层级分离、动态响应四样一起。这里把四样补到输入栏那几块融合玻璃上：
 *
 *   透镜折射    折射带加宽加深；边缘把红、蓝两路光稍微错开采样（棱镜的色散），厚玻璃的边才有那一圈彩
 *   边缘高光    原来只有一圈 0.5dp 的细亮边。加一道几 dp 宽的“斜面”：朝着光的那一侧提亮、背光的一侧压暗，
 *               再加一层从边到中线慢慢淡掉的“鼓面”明暗，整块看起来是鼓的而不是一张片；细亮边加宽，背光处也留一点环境光
 *   多层级分离  原来只有一团很淡的大阴影，再加一道贴着玻璃底下的短阴影（贴地影），玻璃才像是浮在页面上面一层；
 *               亮边外侧贴一圈 1dp 的暗线，亮暗成对，边才有厚度（whynotmake-it/flutter_liquid_glass 的做法）
 *   动态响应    光的方向跟着手机左右倾斜转：手机一歪，亮边和斜面的高光跟着溜（按下鼓起、拖拽拉伸本来就有）
 *
 * 出处：做法对过四家的源码——Kyant0/AndroidLiquidGlass（引擎本来的出处：圆弧剖面的折射、0.5dp 亮边、单层阴影，正是原来的样子）、
 * whynotmake-it/flutter_liquid_glass（朝光 / 背光的斜面、亮边外的暗线、红蓝错开的色散）、kube.io 的折射与高光那篇、
 * rdev/liquid-glass-react（内侧高光、色散）。数是按这块输入栏的尺寸自己定的，不是照抄。
 *
 * 强弱：头一版高光太冲。作者 2026-12-04 给了一张苹果电脑控制中心的截图当样子，说“高光减弱，类似这样的”——
 * 那张图上的边是一圈很细、很匀的淡亮线（左上、右下略亮一点），里面没有成片的亮斜面。照这个收：斜面的亮和暗减到原来的三分之一上下，
 * 细亮边收窄调淡、一圈更匀（环境光的份额加大），色散、暗线、贴地影也各退一档。
 *
 * 做法：引擎的融合着色器（GlassBlobMath.AGSL）原样不动，这里在它的文本上插几段、多声明几个参数，编成一份新的换上去；
 * 引擎原来怎么喂参数还怎么喂，这里在它喂完之后补上新参数、改掉几个旧的。引擎的着色器文本将来变了、对不上记号，
 * 或者新的编不过，就不换——还是引擎原来的样子，只是没有这一层，日志里打一行。
 * 每个数都能用 Tune 当场调（vol.*）；vol.on 设成 0 整层关掉。
 *
 * 2026-12-05 再弱一档：作者看了一段别人做的液态玻璃微信的视频，说“总觉得高光有点奇怪，和视频中那样弱一点”。
 * 原来每块玻璃上有两圈光叠在一起——引擎每块各画一笔的边缘光（SHEEN，不跟着融合后的轮廓走）和这里按融合后的轮廓画的细亮边。
 * 现在输入栏不画前一笔（ChatBar.paint，bar.sheen 给个大于 0 的数能要回来），只留这里这一圈，并把它和斜面明暗各减四成上下。
 */
final class Volume {
    private Volume() {}

    private static final String EXTRA_UNIFORMS = "uniform float4 touchPoint;\n"
            + "uniform float4 bevel;\n"          // 斜面宽（像素）、亮面强度、暗面强度、鼓面强度
            + "uniform float4 depth;\n"          // 色散比例、环境亮边、外侧暗线的深浅、暗线宽（像素）
            + "uniform float4 contact;\n"        // 贴地影：偏移 x、y，软硬，深浅
            + "uniform float2 keyLight;\n"       // 朝着光源的方向（单位向量，y 向下为正）
            + "uniform float cornerK;\n";        // 连续曲率圆角开几成（1 = 照 GlassShape 的轮廓，0 = 普通圆弧）

    /**
     * 连续曲率的圆角（作者 2026-12-05：放大成页面的那一块“圆形边框要注意，需要按照我的做”，指的是引擎里的 GlassShape——
     * Kyant 形状库那条从直边慢慢弯进弧的轮廓，三段三次贝塞尔）。着色器里的距离是普通圆弧的圆角矩形，两条轮廓只在拐进弧的那一小段不一样：
     * 连续曲率的那条提前（最多提前 圆角 × 2/3）离开直边、稍微往里收，最多收进去圆角的 1.63%，到 45° 那一点两条重合。
     * 这里把“往里收了多少”写成一条曲线加到距离上。曲线是拿 GlassShape.cornerBezierPoints 逐点比出来再拟合的：
     *   u = 沿着边走到哪了（直边上是 −离弧起点的长度 / 圆角，弧上是转过的角度，0 … π/4），t = 这条边让得出多少地方（0 … 1，同 GlassShape）
     *   收进去的量 / 圆角 = 峰值(t) × (w / wp)^a × ((1 − w) / (1 − wp))^b，w = (u + 2t/3) / (π/4 + 2t/3)
     * 和 GlassShape 的轮廓比，t 从 0 到 1、两条边各取各的，最大差圆角的 0.11%（28dp 的角上 0.1 像素）。
     * 正圆（t = 0）一点不改；胶囊只在长边那一侧改（GlassShape 的胶囊也是这样）。
     */
    private static final String CORNER_AT = "float circleMap(float x) {";
    private static final String CORNER_FN = "float cornerHalf(float u, float t) {\n"
            + "    float k = 0.6666667 * t;\n"
            + "    float w = (u + k) / (0.7853982 + k);\n"
            + "    if (t <= 0.001 || w <= 0.0 || w >= 1.0) {\n"
            + "        return 0.0;\n"
            + "    }\n"
            + "    float a = 1.3828 + 4.8410 * t;\n"
            + "    float b = 4.6527;\n"
            + "    float wp = a / (a + b);\n"
            + "    float peak = t * (0.02207 + t * (-0.00802 + 0.00177 * t));\n"
            + "    return peak * pow(w / wp, a) * pow((1.0 - w) / (1.0 - wp), b);\n"
            + "}\n\n"
            + "float cornerEase(float2 coord, float2 halfSize, float radius) {\n"
            + "    if (radius < 1.0 || cornerK <= 0.0) {\n"
            + "        return 0.0;\n"
            + "    }\n"
            + "    float2 e = (abs(coord) - (halfSize - float2(radius))) / radius;\n"
            + "    float2 t = min(max((halfSize - float2(radius)) / radius, 0.0), 1.0);\n"
            + "    if (e.y >= e.x) {\n"
            + "        float u = e.x <= 0.0 ? e.x : atan(e.x / max(e.y, 0.0001));\n"
            + "        return cornerK * radius * cornerHalf(u, t.x);\n"
            + "    }\n"
            + "    float v = e.y <= 0.0 ? e.y : atan(e.y / max(e.x, 0.0001));\n"
            + "    return cornerK * radius * cornerHalf(v, t.y);\n"
            + "}\n\n"
            + CORNER_AT;
    private static final String SD_AT = "return sdRoundedRect(warpPoint(p - s.xy, m), s.zw, c.x) * c.y;";
    private static final String SD_NEW = "float2 sq = warpPoint(p - s.xy, m);\n"
            + "    return (sdRoundedRect(sq, s.zw, c.x) + cornerEase(sq, s.zw, c.x)) * c.y;";

    private static final String SHADOW_AT = "shadow = shadowShift.w * (1.0 - smoothstep(-shadowShift.z, shadowShift.z, ss));";
    private static final String SHADOW_ADD = SHADOW_AT + "\n"
            + "    if (contact.w > 0.0) {\n"
            + "        float cs = sceneSd(p - contact.xy);\n"
            + "        float c2 = contact.w * (1.0 - smoothstep(-contact.z, contact.z, cs));\n"
            + "        shadow = 1.0 - (1.0 - shadow) * (1.0 - c2);\n"
            + "    }\n"
            + "    if (depth.w > 0.0) {\n"
            + "        float c3 = depth.z * (1.0 - smoothstep(0.0, depth.w, max(d, 0.0)));\n"
            + "        shadow = 1.0 - (1.0 - shadow) * (1.0 - c3);\n"
            + "    }";

    private static final String SAMPLE_AT = "float4 color = float4(content.eval(refractedCoord));";
    private static final String SAMPLE_ADD = SAMPLE_AT + "\n"
            + "    if (depth.x > 0.0) {\n"
            + "        float2 spread = (refractedCoord - coord) * depth.x;\n"
            + "        color.r = float4(content.eval(refractedCoord + spread)).r;\n"
            + "        color.b = float4(content.eval(refractedCoord - spread)).b;\n"
            + "    }";

    private static final String LIGHT_AT = "color = color + float4(gw);";
    private static final String LIGHT_ADD = LIGHT_AT + "\n"
            + "    float vIn = -min(d, 0.0);\n"
            + "    float vLit = dot(grad, keyLight) * neck;\n"
            + "    float vEdge = min(max(1.0 - vIn / max(bevel.x, 1.0), 0.0), 1.0);\n"
            + "    vEdge = vEdge * vEdge;\n"
            + "    float vHalf = mix(min(shape3.z, shape3.w), mix(min(shape2.z, shape2.w), mix(min(shape1.z, shape1.w), min(shape0.z, shape0.w), h1), h2), h3);\n"
            + "    float vDome = min(max(1.0 - vIn / max(vHalf, 1.0), 0.0), 1.0);\n"
            + "    float vUp = max(vLit, 0.0);\n"
            + "    float vDown = max(-vLit, 0.0);\n"
            + "    float vBright = bevel.y * vEdge * vUp + bevel.w * vDome * vUp;\n"
            + "    float vDark = min(bevel.z * vEdge * vDown + bevel.w * 0.8 * vDome * vDown, 1.0);\n"
            + "    color = float4(color.rgb * (1.0 - vDark) + float3(vBright), color.a);";

    private static final String RIM_AT = "float facing = pow(abs(dot(safeNormalize(rg, float2(0.0)), lightDir)), rimFalloff);";
    private static final String RIM_NEW = "float facing = depth.y + (1.0 - depth.y) * pow(abs(dot(safeNormalize(rg, float2(0.0)), lightDir)), rimFalloff);";

    /** 引擎着色器的文本 → 加了立体那一层的文本；对不上记号返回 null。 */
    static String patch(String agsl) {
        String s = agsl;
        final String[][] steps = {{"uniform float4 touchPoint;\n", EXTRA_UNIFORMS}, {SHADOW_AT, SHADOW_ADD}, {SAMPLE_AT, SAMPLE_ADD},
                {LIGHT_AT, LIGHT_ADD}, {RIM_AT, RIM_NEW}, {CORNER_AT, CORNER_FN}, {SD_AT, SD_NEW}};
        for (String[] st : steps) {
            int at = s.indexOf(st[0]);
            if (at < 0 || s.indexOf(st[0], at + 1) >= 0) {
                Main.w("volume: engine shader changed, anchor not found: " + st[0].trim());
                return null;
            }
            s = s.substring(0, at) + st[1] + s.substring(at + st[0].length());
        }
        return s;
    }

    private static boolean failed;

    /** 给这块融合玻璃换上带立体层的着色器。换不成就什么都不动。 */
    static void attach(final GlassBlob blob) {
        if (failed || !blob.shaderOk()) return;
        try {
            Field fu = GlassBlob.class.getDeclaredField("uniforms");
            fu.setAccessible(true);
            final GlassSurface.Uniforms engine = (GlassSurface.Uniforms) fu.get(blob);
            Field fs = GlassBlob.class.getDeclaredField("shader");
            fs.setAccessible(true);
            final RuntimeShader original = (RuntimeShader) fs.get(blob);
            String text = patch(GlassBlobMath.AGSL);
            if (text == null || engine == null || original == null) {
                failed = true;
                return;
            }
            final RuntimeShader mine = new RuntimeShader(text);
            final boolean[] dead = {false};
            blob.glass.tail(mine, GlassBlobMath.INPUT, (s, g) -> {
                engine.set(s, g);
                if (dead[0]) return;
                try {
                    push(s);
                } catch (Throwable t) {
                    dead[0] = true;
                    failed = true;
                    Main.w("volume: uniforms failed, back to the engine shader: " + t);
                    blob.post(() -> blob.glass.tail(original, GlassBlobMath.INPUT, engine));
                }
            });
            Tilt.watch(blob);
            Main.i("volume: on");
        } catch (Throwable t) {
            failed = true;
            Main.w("volume: not attached: " + t);
        }
    }

    /** 引擎喂完它那一套之后：补新参数，改掉折射、亮边、阴影那几个旧的。 */
    private static void push(RuntimeShader s) {
        final boolean dark = Ui.dark, on = Tune.f("vol.on", 1f) > 0.5f;
        final double a = Math.toRadians(Tune.f("vol.angle", 55f) + Tilt.degrees());
        final float lx = (float) Math.cos(a), ly = (float) Math.sin(a);
        s.setFloatUniform("keyLight", -lx, -ly);            // 光从左上来
        s.setFloatUniform("cornerK", Tune.f("bar.smooth", 1f));
        if (!on) {
            s.setFloatUniform("bevel", 1f, 0f, 0f, 0f);
            s.setFloatUniform("depth", 0f, 0f, 0f, 0f);
            s.setFloatUniform("contact", 0f, 0f, 1f, 0f);
            return;
        }
        s.setFloatUniform("lightDir", lx, ly);
        s.setFloatUniform("bevel", Ui.dpf(Tune.f("vol.bevel", 5f)), Tune.f("vol.light", dark ? 0.05f : 0.12f),
                Tune.f("vol.shade", dark ? 0.12f : 0.06f), Tune.f("vol.dome", dark ? 0.025f : 0.04f));
        s.setFloatUniform("depth", Tune.f("vol.prism", 0.08f), Tune.f("vol.ambient", 0.35f), Tune.f("vol.contour", dark ? 0.26f : 0.10f),
                Ui.dpf(Tune.f("vol.contourW", 1f)));
        s.setFloatUniform("contact", 0f, Ui.dpf(Tune.f("vol.contactDy", 2f)), GlassBlobMath.shadowSpread(Ui.dpf(Tune.f("vol.contactBlur", 5f))),
                Tune.f("vol.contact", dark ? 0.30f : 0.14f));
        s.setFloatUniform("refractionHeight", Ui.dpf(Tune.f("vol.lensH", 15f)));
        s.setFloatUniform("refractionAmount", -Ui.dpf(Tune.f("vol.lensA", 32f)));
        s.setFloatUniform("rimWidth", GlassBlobMath.rimWidth(Ui.dpf(Tune.f("vol.rim", 0.6f))));
        s.setFloatUniform("rimSoft", GlassBlobMath.blurSigma(Ui.dpf(0.3f)));
        s.setFloatUniform("rimAlpha", Tune.f("vol.rimAlpha", dark ? 0.24f : 0.38f));
        final float big = Ui.dpf(GlassBlobMath.SHADOW_DP);
        s.setFloatUniform("shadowShift", 0f, Ui.dpf(Tune.f("vol.shadowDy", 6f)), GlassBlobMath.shadowSpread(big),
                Tune.f("vol.shadow", dark ? 0.30f : 0.14f));
    }

    /**
     * 手机左右倾斜的角度 → 光转多少度。重力传感器按界面的节奏报数（约每秒 15 次），滤一下，变了一度以上才让玻璃重画一帧；
     * 微信不在前台时不听。
     */
    static final class Tilt implements SensorEventListener {
        private static final Tilt ONE = new Tilt();
        private static final ArrayList<WeakReference<GlassBlob>> blobs = new ArrayList<>();
        private static SensorManager sm;
        private static Sensor sensor;
        private static boolean listening, wanted;
        private static float now, shown;

        static float degrees() {
            return Tune.f("vol.tilt", 1f) > 0.5f ? shown : 0f;
        }

        /** 别的玻璃（底栏）也想跟着手机歪：光转了就叫一声；返回 false = 以后不用叫了。 */
        interface Lit {
            boolean tilted();
        }

        private static final ArrayList<Lit> lits = new ArrayList<>();

        static void watch(Lit l) {
            lits.add(l);
            init();
            resume();
        }

        static void watch(GlassBlob b) {
            blobs.add(new WeakReference<>(b));
            init();
            resume();
        }

        private static void init() {
            if (sm == null && Main.app != null) {
                sm = (SensorManager) Main.app.getSystemService(Context.SENSOR_SERVICE);
                if (sm != null) sensor = sm.getDefaultSensor(Sensor.TYPE_GRAVITY);
                if (sensor == null && sm != null) sensor = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
            }
        }

        static void resume() {
            wanted = true;
            if (listening || sensor == null || (blobs.isEmpty() && lits.isEmpty())) return;
            listening = sm.registerListener(ONE, sensor, SensorManager.SENSOR_DELAY_UI);
        }

        static void pause() {
            wanted = false;
            if (!listening) return;
            sm.unregisterListener(ONE);
            listening = false;
        }

        @Override
        public void onSensorChanged(SensorEvent e) {
            final float x = e.values[0], y = e.values[1], z = e.values[2];
            // 左右歪了多少度（竖着拿、平放都算得出来）：右边低下去为正
            float roll = (float) Math.toDegrees(Math.atan2(-x, Math.sqrt(y * y + z * z)));
            float want = Math.max(-40f, Math.min(40f, roll * Tune.f("vol.tiltGain", 1.3f)));
            now += (want - now) * 0.18f;
            if (Math.abs(now - shown) < 1f) return;
            shown = now;
            boolean any = false;
            for (int i = blobs.size() - 1; i >= 0; i--) {
                GlassBlob b = blobs.get(i).get();
                if (b == null) {
                    blobs.remove(i);
                    continue;
                }
                if (!b.isAttachedToWindow() || !b.isShown()) continue;
                any = true;
                if (!b.glass.tailUniformsChanged()) b.invalidate();
            }
            for (int i = lits.size() - 1; i >= 0; i--) if (!lits.get(i).tilted()) lits.remove(i);
            if (blobs.isEmpty() && lits.isEmpty()) pause();
        }

        @Override
        public void onAccuracyChanged(Sensor s, int accuracy) {
        }
    }
}
