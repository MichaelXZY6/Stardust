package dev.xiao.stardust;

import android.graphics.BlendMode;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RuntimeShader;
import android.graphics.Shader;
import android.util.Log;
import android.view.View;
import android.view.ViewTreeObserver;

import java.lang.ref.WeakReference;

/**
 * 底栏（微信主页最下面那一排“微信 / 通讯录 / 发现 / 我”）的两块玻璃，用引擎（Kyant 的 Java 版）画：
 *   Pill  整条胶囊底板   配方 = Kyant 标签栏的底板（增艳 → 模糊 → 折射 24dp / 24dp，表面色 40% 上下），亮边、内阴影按这个模块统一的“立体”口径收
 *   Drop  选中的那一格上会滑的水滴   配方 = Kyant 标签栏的选中块（只有折射 10dp / 14dp × 按下进度、带色散；亮边、阴影、内阴影的透明度 = 按下进度）
 * 怎么装进微信、怎么拖、怎么跟着页面切换，是 tabbar/ 里照搬来的那套在管；它那两个视图（LiquidGlassPanel、DropletPanel）只留壳，画的事交到这里。
 * 引擎的类都只在这个包里能用，所以这里开两个公开的小类给 tabbar/ 调。
 *
 * 水滴透过去看到的 = 页面 + 底板 + “标签的副本”（放大一点、染成选中色，Kyant 原版的 tinted copy）。副本由 tabbar/ 那边画（Copy），
 * 因为“哪些是角标不能染色”这类微信的细节在那边。
 */
public final class TabGlass {
    private TabGlass() {}

    /** 画标签副本的人。画布已经对到“标签那一排自己的坐标”上：每格画在它自己的 left / top。press = 按下进度 0..1。 */
    public interface Copy {
        void paint(Canvas c, float press);
    }

    private static final String GLOW = ""
            + "uniform float alpha;\n"
            + "uniform float radius;\n"
            + "uniform float2 position;\n"
            + "half4 main(float2 coord) {\n"
            + "    float dist = distance(coord, position);\n"
            + "    float intensity = smoothstep(radius, radius * 0.5, dist);\n"
            + "    half a = half(alpha * intensity);\n"
            + "    return half4(a, a, a, a);\n"
            + "}\n";

    /**
     * 每一帧开画之前核对一遍“玻璃相对它后面的画面挪了没有”。底栏会被微信用视图属性整条滑走、按住时整条放大，这些动静没人通知引擎，
     * 所以这里不等通知，有帧就比一次（几次矩阵乘法）；没有帧就不跑。
     */
    private static final class Watch implements View.OnAttachStateChangeListener, ViewTreeObserver.OnPreDrawListener {
        private final View host;
        private final GlassSurface g;
        private final Runnable extra;
        private ViewTreeObserver on;

        Watch(View host, GlassSurface g, Runnable extra) {
            this.host = host;
            this.g = g;
            this.extra = extra;
            host.addOnAttachStateChangeListener(this);
            if (host.isAttachedToWindow()) onViewAttachedToWindow(host);
        }

        @Override
        public void onViewAttachedToWindow(View v) {
            if (on != null) return;
            on = v.getViewTreeObserver();
            on.addOnPreDrawListener(this);
        }

        @Override
        public void onViewDetachedFromWindow(View v) {
            if (on != null && on.isAlive()) on.removeOnPreDrawListener(this);
            on = null;
        }

        @Override
        public boolean onPreDraw() {
            if (host.isShown() && host.getAlpha() > 0f) {
                if (extra != null) extra.run();
                g.positionCheck(false);
            }
            return true;
        }
    }

    // ================================================================= 底板

    public static final class Pill {
        private final View host;
        private final ViewSource page;
        private final GlassSurface g;
        private final Paint wash = new Paint(Paint.ANTI_ALIAS_FLAG), bloom = new Paint(Paint.ANTI_ALIAS_FLAG), bevel = new Paint(Paint.ANTI_ALIAS_FLAG);
        private RuntimeShader glow;
        private boolean night;
        private float press, cx;
        private int tuneSeen = -1;

        /** 顶上一抹内高光：朝光的斜面是亮的，底板看着是鼓的（和弹窗面板同一个意思，按底板的高度收小）。 */
        private final GlassSurface.Painter top = (c, s) -> {
            final float w = s.width(), h = s.height();
            if (w <= 0f || h <= 0f) return;
            final float reach = h * 0.5f;
            bevel.setShader(new LinearGradient(0f, 0f, 0f, reach, Ui.alpha(0xFFFFFFFF, Tune.f("tab.bevelA", night ? 0.05f : 0.14f)), 0x00FFFFFF,
                    Shader.TileMode.CLAMP));
            c.drawRect(0f, 0f, w, reach, bevel);
            bevel.setShader(null);
        };

        public Pill(View host, View backdrop, boolean night) {
            Ui.sync(host.getContext());
            this.host = host;
            this.night = night;
            page = new ViewSource(backdrop);
            g = new GlassSurface(host, page);
            g.onContent((c, s) -> glow(c, s));
            try {
                glow = new RuntimeShader(GLOW);
            } catch (Throwable t) {
                Main.w("tab glass: glow shader rejected: " + t);
            }
            look();
            new Watch(host, g, null);
            Volume.Tilt.watch(new Lean(this));
            Main.i("tab glass: pill on the engine");
        }

        private void look() {
            tuneSeen = Tune.generation;
            page.base(night ? 0xFF111111 : 0xFFF7F7F7);
            GlassRecipes.floatingBar(g, night);
            g.blur(Ui.dpf(Looks.blurDp("tab.blur", 4f)));
            g.lens(Ui.dpf(Tune.f("tab.lensH", 24f)), Ui.dpf(Tune.f("tab.lensA", 24f)), false, false);
            g.surface(night ? Ui.alpha(0xFF1E1E1E, Tune.f("tab.surface", 0.45f)) : Ui.alpha(0xFFFAFAFA, Tune.f("tab.surface", 0.45f)));
            g.highlight(GlassSurface.DEFAULT, Ui.dpf(Tune.f("tab.rim", 0.6f)), Ui.dpf(0.3f)).highlightAlpha(Tune.f("tab.rimA", 0.7f));
            angle();
            g.noShadow();                       // 外阴影是底栏的容器自己画的（照搬来的那一圈），这里不再叠一层
            if (Tune.f("vol.on", 1f) > 0.5f) {
                g.innerShadow(Ui.dpf(Tune.f("tab.inner", 7f)), 0f, -Ui.dpf(Tune.f("tab.innerDy", 3f)),
                        Ui.alpha(0xFF000000, Tune.f("tab.innerA", night ? 0.22f : 0.09f)));
                g.onSurface(top);
            } else {
                g.noInnerShadow();
                g.onSurface(null);
            }
        }

        private void angle() {
            g.highlightAngle(Tune.f("vol.angle", 55f) + Volume.Tilt.degrees());
        }

        /** 按住水滴时整条亮起来、光团跟着水滴走（Kyant 的 InteractiveHighlight）：白 6% 相加，再加一团半径 1.2 × 短边的光 12%。 */
        private void glow(Canvas c, GlassSurface s) {
            final float p = press;
            if (p <= 0.01f) return;
            final float w = s.width(), h = s.height();
            wash.setColor(0xFFFFFFFF);
            wash.setAlpha(Math.round(0x0F * p));
            wash.setBlendMode(BlendMode.PLUS);
            c.drawRect(0f, 0f, w, h, wash);
            if (glow == null) return;
            glow.setFloatUniform("alpha", 0.12f * p);
            glow.setFloatUniform("radius", Math.min(w, h) * 1.2f);
            glow.setFloatUniform("position", Math.max(0f, Math.min(cx, w)), h * 0.5f);
            bloom.setShader(glow);
            bloom.setBlendMode(BlendMode.PLUS);
            c.drawRect(0f, 0f, w, h, bloom);
        }

        public void size(int w, int h) {
            g.bounds(0f, 0f, w, h);
        }

        public void theme(boolean night) {
            Ui.sync(host.getContext());
            this.night = night;
            look();
            host.invalidate();
        }

        /** 按下进度，和水滴中心在底板里的横坐标。 */
        public void interaction(float p, float centreX) {
            if (press == p && cx == centreX) return;
            press = p;
            cx = centreX;
            host.invalidate();
        }

        public void draw(Canvas c) {
            if (tuneSeen != Tune.generation) look();
            g.draw(c);
        }

        void lean() {
            angle();
        }

        boolean alive() {
            return host.isAttachedToWindow();
        }
    }

    /** 手机歪了光跟着转。底板不在了（界面重建）就不再听。 */
    private static final class Lean implements Volume.Tilt.Lit {
        private final WeakReference<Pill> ref;
        private boolean seen;

        Lean(Pill p) {
            ref = new WeakReference<>(p);
        }

        @Override
        public boolean tilted() {
            final Pill p = ref.get();
            if (p == null) return false;
            if (p.alive()) {
                seen = true;
                if (p.host.isShown()) p.lean();
                return true;
            }
            return !seen;                   // 挂上过又摘下了 = 那个界面没了
        }
    }

    // ================================================================= 水滴

    public static final class Drop {
        private final View host;
        private final ViewSource page;
        private final Rows rows;
        private final GlassSurface g;
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private boolean night, dirtyAsked;
        private float press;
        private View row;

        public Drop(View host, View backdrop, View tabRow, Copy copy, boolean night) {
            Ui.sync(host.getContext());
            this.host = host;
            this.night = night;
            row = tabRow;
            page = new ViewSource(backdrop).base(night ? 0xFF111111 : 0xFFF7F7F7);
            rows = new Rows(copy);
            g = new GlassSurface(host, GlassSource.stack(page, rows));
            // 画不了玻璃时别盖一整块色块上去（会把字挡住），只留那层淡淡的底色
            g.capsule().highlight(GlassSurface.DEFAULT, Ui.dpf(Tune.f("tab.rim", 0.6f)), Ui.dpf(0.3f)).highlightAlpha(0f).shadowAlpha(0f)
                    .fallback(GlassSurface.FALLBACK_NONE);
            g.onSurface((c, s) -> {
                // 平时：一层淡淡的药丸（深色主题白 10%、浅色主题黑 5%）× (1 − 进度)；按住：黑 3% × 进度
                final float p = Math.max(0f, Math.min(1f, press));
                fill.setColor(Ui.alpha(this.night ? 0xFFFFFFFF : 0xFF000000, (this.night ? 0.10f : 0.05f) * (1f - p)));
                c.drawRect(0f, 0f, s.width(), s.height(), fill);
                fill.setColor(Ui.alpha(0xFF000000, 0.03f * p));
                c.drawRect(0f, 0f, s.width(), s.height(), fill);
            });
            new Watch(host, g, () -> {
                // 标签那一排有东西重画了（来了红点、换了选中的字色）：水滴里那份副本跟着重录。连着两帧不重复要
                final View r = row;
                final boolean dirty = r != null && r.isShown() && r.isDirty();
                if (dirty && !dirtyAsked) host.invalidate();
                dirtyAsked = dirty && !dirtyAsked;
            });
            Main.i("tab glass: droplet on the engine");
        }

        /** 底板那个视图：水滴透过去要看到它。 */
        public void pill(View pill) {
            g.source(GlassSource.stack(page, new ViewSource(pill), rows));
        }

        public void tabRow(View tabRow) {
            row = tabRow;
            host.invalidate();
        }

        public void theme(boolean night) {
            Ui.sync(host.getContext());
            this.night = night;
            page.base(night ? 0xFF111111 : 0xFFF7F7F7);
            host.invalidate();
        }

        public void size(int w, int h) {
            g.bounds(0f, 0f, w, h);
        }

        /** 按下进度；band / amount = 进度为 1 时折射带的宽和强度（像素）。 */
        public void press(float p, float band, float amount) {
            press = p;
            final float q = Math.max(0f, Math.min(1f, p));
            g.lens(band * q, amount * q, false, true);
            g.highlightAlpha(q * Tune.f("tab.dropRimA", 0.8f)).shadowAlpha(q);
            g.innerShadow(Ui.dpf(8f) * q).innerShadowAlpha(q);
            host.invalidate();
        }

        /** 水滴这个视图被挪了、缩放了（它是用视图属性滑的，不会自己重画）。 */
        public void moved() {
            g.hostMoved();
            host.invalidate();
        }

        public void draw(Canvas c) {
            rows.gen = (rows.gen + 1) % 1000000;       // 每次重画都把副本重录一遍：标签自己画的那一层是“照当时的样子”录下来的
            g.draw(c);
        }

        private final class Rows implements GlassSource {
            private final Copy copy;
            private final Matrix rel = new Matrix();
            private boolean warned;
            int gen;

            Rows(Copy copy) {
                this.copy = copy;
            }

            private boolean ready() {
                final View r = row;
                return r != null && r.isAttachedToWindow() && r.getWidth() > 0 && r.getHeight() > 0 && r.getRootView() == host.getRootView();
            }

            /** “标签那一排自己的坐标” → 这块玻璃自己的坐标。 */
            private Matrix relation(GlassSurface s) {
                final View r = row;
                rel.reset();
                r.transformMatrixToGlobal(rel);
                rel.preTranslate(-r.getScrollX(), -r.getScrollY());
                rel.postConcat(s.screenToGlass());
                return rel;
            }

            @Override
            public boolean draw(Canvas c, GlassSurface s) {
                if (!ready()) return false;
                final int save = c.save();
                try {
                    c.concat(relation(s));
                    copy.paint(c, Math.max(0f, Math.min(1f, press)));
                } catch (Throwable t) {
                    if (!warned) {
                        warned = true;
                        Main.w("tab glass: painting the tab copy failed", t);
                    }
                } finally {
                    c.restoreToCount(save);
                }
                return true;
            }

            @Override
            public int stamp(GlassSurface s, float[] out, int at) {
                if (!ready()) {
                    if (at < out.length) out[at++] = -1f;
                    return at;
                }
                at = GlassSurface.put(relation(s), out, at);
                if (at + 2 <= out.length) {
                    out[at++] = press;
                    out[at++] = gen;
                }
                return at;
            }

            @Override
            public boolean accepts(GlassSurface s) {
                return true;
            }

            @Override
            public void attach(GlassSurface s) {
            }

            @Override
            public void detach(GlassSurface s) {
            }

            @Override
            public float luminance(GlassSurface s) {
                return Float.NaN;
            }
        }
    }
}
