/*
 * SHEEN（菲涅尔 + 眩光 + 暗边）怎么画。算法、出处、着色器全文都在 GlassSheenMath 的文件头（studio 的式子按 MIT 改写；
 * 圆角矩形距离抄自 GlassShaders 里 Kyant 的那几行，Apache 2.0）。许可全文见工程根目录的 第三方许可.md。
 */
package dev.xiao.stardust;

import android.graphics.BlendMode;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RuntimeShader;
import android.util.Log;

/**
 * SHEEN：贴着形状外沿的一圈光——菲涅尔（一圈提亮）、眩光（左上、右下两个亮点）、暗边（和眩光垂直的两侧一条 1dp 的暗线）。
 * 不取底图：是一支画笔着色器，画在实心底（气泡、发送键）或玻璃表面（GlassSurface 的 onSurface 钩子）上面。没有动画，静止时一帧不出。
 *
 * 用法（只在主线程）：
 *   GlassSheen.draw(c, 左, 上, 右, 下, 圆角, 档, 底色)                  画在一块实心圆角底上（底色 0xAARRGGBB，严格算眩光用；“玻璃”档不看）
 *   GlassSheen.draw(c, 左, 上, 右, 下, 四角{左上,右上,右下,左下}, 档, 底色)  四个角不一样（气泡收角）
 *   GlassSheen.draw(…, 底色, 透明度)                                     同上，整笔再乘一个 0..1 的透明度（GlassBlob 融着时淡掉用）
 *   GlassSheen.warm()                                                     主线程闲下来时预先编着色器（挂 SHEEN 的件造出来时调过了）
 *   GlassSheen.overlay(档)                                                给丙的 ChatBubble / SendButton：一个很薄的接口 Overlay，
 *                                                                         画完实心底之后调 overlay.draw(…)（同一个档拿到的是同一个对象）
 *   GlassSheen.attach(玻璃, 档, 圆角)                                     “玻璃”档盖在一块现有的玻璃上（占用它的 onSurface 钩子；圆角给
 *                                                                         Float.MAX_VALUE = 胶囊）。同一块玻璃调一次就够，别每帧调
 *   档：GlassSheen.GLASS（玻璃）/ BUBBLE_ACCENT（你说的话）/ BUBBLE_NEUTRAL（AI 回答、正在输入）/ SEND（实心发送键）
 *
 * 一笔画不完（10 第四节）：菲涅尔、暗边、底色已知时的严格眩光都能写成 SRC_OVER，一笔画完；“玻璃”档的白色眩光是相加（PLUS），
 * 另一笔。两笔共用同一个 RuntimeShader，设完参数立刻画（录下来的那一笔带着当时的参数，之后再改不影响它）。
 * 只画贴边那一圈（四条矩形带），形状里面深处的像素不跑着色器。
 *
 * 不画的时候：GlassSheen.ENABLED = false、引擎总开关关着（GlassSurface.enabled() 为 false）、着色器编不过。
 * 编不过不崩，打一行 Log.w("Stardust", "glass: sheen shader failed: 系统给的原文")，之后都不画（整个进程只试一次）；
 * 编过了打一行 "glass: sheen shader ok"。
 *
 * 形状的距离是普通圆弧的圆角矩形；原工程的玻璃和气泡是连续曲率的圆角（GlassShape），两条轮廓在圆角处差不到一两个像素，
 * 这里不裁剪（每裁一次连续曲率的路径渲染线程就要画一张蒙版），差的那一点在样板页 glass:sheen 上看。
 */
final class GlassSheen {
    private GlassSheen() {}

    /** 总开关（写死在代码里）：false = 哪里都不画 SHEEN，长相回到加料之前。 */
    static boolean ENABLED = true;

    /**
     * 按键、玻璃件上那圈边缘高光的强度（0..1，乘在“玻璃”档和“实心键”档整笔的透明度上；气泡两档不乘）。
     * 作者 2026-12-04 早上在真屏上看了说“这些的边缘高光太重了”，从 1 降到 0.45。
     */
    static float KEY_STRENGTH = 0.45f;

    static final GlassSheenMath.Preset GLASS = GlassSheenMath.GLASS, BUBBLE_ACCENT = GlassSheenMath.BUBBLE_ACCENT,
            BUBBLE_NEUTRAL = GlassSheenMath.BUBBLE_NEUTRAL, SEND = GlassSheenMath.SEND;

    /** 给丙的件用的口子：画完实心底之后叫它。radii = {左上, 右上, 右下, 左下}（像素）；baseArgb = 实心底的颜色。返回画没画。 */
    interface Overlay {
        boolean draw(Canvas c, float left, float top, float right, float bottom, float[] radii, int baseArgb);
    }

    private static final Overlay[] OVERLAYS = new Overlay[GlassSheenMath.ALL.length];

    /** 这一档的 Overlay（每档一个对象，存着也行）。 */
    static Overlay overlay(GlassSheenMath.Preset p) {
        for (int i = 0; i < GlassSheenMath.ALL.length; i++) {
            if (GlassSheenMath.ALL[i] != p) continue;
            if (OVERLAYS[i] == null) OVERLAYS[i] = (c, l, t, r, b, radii, base) -> draw(c, l, t, r, b, radii, p, base);
            return OVERLAYS[i];
        }
        return (c, l, t, r, b, radii, base) -> draw(c, l, t, r, b, radii, p, base);
    }

    // ================================================================= 着色器

    private static RuntimeShader shader;
    private static boolean failed;
    private static final GlassSheenMath.Params P = new GlassSheenMath.Params();
    private static final float[] ONE = new float[4];
    private static final Paint OVER = new Paint(), ADD = new Paint();

    static {
        ADD.setBlendMode(BlendMode.PLUS);
    }

    /** 着色器能用没有（第一次调的时候编）。 */
    static boolean ok() {
        return shader() != null;
    }

    private static boolean warming;

    /**
     * 预先编着色器：在主线程下一次闲下来的时候编（不占画第一帧的时间）。挂 SHEEN 的件造出来时调（GlassKit.titleCapsule / keyGroup /
     * bubbleSheen / sendSheen、GlassBlob.sheen），调多少次都只排一次。不在主线程上调就什么都不做（第一次画的时候照旧现编）。
     */
    static void warm() {
        if (shader != null || failed || warming || !ENABLED) return;
        final android.os.Looper main = android.os.Looper.getMainLooper();
        if (android.os.Looper.myLooper() != main) return;
        warming = true;
        android.os.Looper.myQueue().addIdleHandler(() -> {
            warming = false;
            shader();
            return false;
        });
    }

    private static RuntimeShader shader() {
        if (shader != null || failed) return shader;
        try {
            RuntimeShader s = new RuntimeShader(GlassSheenMath.AGSL);
            // 先按一档试设一遍：名字写错、被编译器删掉的 uniform 在这里就会抛，不留到画的时候
            push(s, P.set(GLASS, 0f, 0f, 10f, 10f, fill(ONE, 2f), 0xFFFFFFFF, 1f));
            shader = s;
            Log.i("Stardust", "glass: sheen shader ok");
        } catch (Throwable t) {
            fail(t);
        }
        return shader;
    }

    private static void fail(Throwable t) {
        if (!failed) Log.w("Stardust", "glass: sheen shader failed: " + t);
        failed = true;
        shader = null;
    }

    private static float[] fill(float[] a, float v) {
        a[0] = a[1] = a[2] = a[3] = v;
        return a;
    }

    private static void push(RuntimeShader s, GlassSheenMath.Params p) {
        s.setFloatUniform("center", p.cx, p.cy);
        s.setFloatUniform("halfExtent", p.hx, p.hy);
        s.setFloatUniform("cornerRadii", p.radii[0], p.radii[1], p.radii[2], p.radii[3]);
        s.setFloatUniform("fresnel", p.fresnelK, p.fresnelHard, p.fresnelMix, 0f);
        s.setFloatUniform("glare", p.glareK, p.glareHard, p.glareGain, p.glareExp);
        s.setFloatUniform("glareAxis", p.axisCos, p.axisSin, p.farX, p.farY);
        s.setFloatUniform("glareOpp", p.glareOpp);
        s.setFloatUniform("dark", p.darkFactor, p.darkWidth, p.darkSoft, 0f);
        s.setFloatUniform("darkEdge", p.darkLo, p.darkHi);
        s.setFloatUniform("baseColor", p.base[0], p.base[1], p.base[2], p.base[3]);
        s.setFloatUniform("peakColor", p.peak[0], p.peak[1], p.peak[2], p.peak[3]);
        s.setFloatUniform("reach", p.reach);
        s.setFloatUniform("mode", p.mode);
    }

    // ================================================================= 画

    /** 画在一块实心圆角底上（四个角一样）。返回画没画。 */
    static boolean draw(Canvas c, float l, float t, float r, float b, float radius, GlassSheenMath.Preset p, int baseArgb) {
        return draw(c, l, t, r, b, fill(ONE, radius), p, baseArgb, 1f);
    }

    /** 同上，整笔再乘一个透明度 alpha（0..1；GlassBlob 在两块融着时用它把每块各画的那一笔淡掉）。 */
    static boolean draw(Canvas c, float l, float t, float r, float b, float radius, GlassSheenMath.Preset p, int baseArgb, float alpha) {
        return draw(c, l, t, r, b, fill(ONE, radius), p, baseArgb, alpha);
    }

    /** 画在一块实心圆角底上；radii = {左上, 右上, 右下, 左下}（像素，自动夹到短边一半）。返回画没画。 */
    static boolean draw(Canvas c, float l, float t, float r, float b, float[] radii, GlassSheenMath.Preset p, int baseArgb) {
        return draw(c, l, t, r, b, radii, p, baseArgb, 1f);
    }

    /** 四角版，整笔再乘 alpha（0..1）。 */
    static boolean draw(Canvas c, float l, float t, float r, float b, float[] radii, GlassSheenMath.Preset p, int baseArgb, float alpha) {
        if (p == GlassSheenMath.GLASS || p == GlassSheenMath.SEND) alpha *= KEY_STRENGTH;
        if (!(alpha > 0.004f)) return false;
        if (!ENABLED || p == null || c == null || radii == null || radii.length < 4) return false;
        if (!GlassSurface.enabled()) return false;
        if (!(r - l >= 2f) || !(b - t >= 2f)) return false;
        final RuntimeShader s = shader();
        if (s == null) return false;
        try {
            P.set(p, l, t, r, b, radii, baseArgb, Ui.density);
            push(s, P);
            final int a = Math.round(255f * Math.min(1f, alpha));
            OVER.setAlpha(a);
            ADD.setAlpha(a);
            OVER.setShader(s);
            bands(c, l, t, r, b, P.band(), OVER);
            if (P.additive) {
                s.setFloatUniform("mode", GlassSheenMath.MODE_GLARE);
                ADD.setShader(s);
                bands(c, l, t, r, b, P.band(), ADD);
            }
            return true;
        } catch (Throwable e) {
            fail(e);
            return false;
        } finally {
            OVER.setShader(null);
            ADD.setShader(null);
            OVER.setAlpha(255);
            ADD.setAlpha(255);
        }
    }

    /** 只画贴边那一圈：上下两条整宽的带、左右两条夹在中间的带；形状太小（两条带碰头）就整块画。 */
    private static void bands(Canvas c, float l, float t, float r, float b, float band, Paint paint) {
        if (2f * band >= Math.min(r - l, b - t)) {
            c.drawRect(l, t, r, b, paint);
            return;
        }
        c.drawRect(l, t, r, t + band, paint);
        c.drawRect(l, b - band, r, b, paint);
        c.drawRect(l, t + band, l + band, b - band, paint);
        c.drawRect(r - band, t + band, r, b - band, paint);
    }

    /**
     * 盖在一块现有的玻璃上（一般是 GLASS 档；底色按玻璃的表面色算不出来，所以“玻璃”档的眩光是白色相加）。
     * 占用 g 的 onSurface 钩子：画在表面色之后、onContent（跟手高光、字）之前（10 六·1）。radiusPx = Float.MAX_VALUE 是胶囊。
     * 返回 g。圆角之后改了就再调一次（换一个新的钩子对象，宿主重画一次）。
     */
    static GlassSurface attach(GlassSurface g, GlassSheenMath.Preset p, float radiusPx) {
        return g.onSurface(new OnGlass(p, radiusPx, 0));
    }

    /** 同上，表面色已知（不透明的着色面）时按它严格算眩光。 */
    static GlassSurface attach(GlassSurface g, GlassSheenMath.Preset p, float radiusPx, int surfaceArgb) {
        return g.onSurface(new OnGlass(p, radiusPx, surfaceArgb));
    }

    /** 挂在 onSurface 上的那支笔：画布原点在玻璃左上角、已裁进形状。 */
    static final class OnGlass implements GlassSurface.Painter {
        final GlassSheenMath.Preset preset;
        final float radius;
        final int base;

        OnGlass(GlassSheenMath.Preset preset, float radius, int base) {
            this.preset = preset;
            this.radius = radius;
            this.base = base;
        }

        @Override
        public void paint(Canvas c, GlassSurface g) {
            draw(c, 0f, 0f, g.width(), g.height(), radius, preset, base);
        }
    }
}
