package dev.xiao.stardust;

/**
 * 微信里各处玻璃长什么样，都在这一个文件里调。底子是引擎的现成配方（GlassRecipes，数值照 Kyant 原版），这里只按微信的尺寸收一收。
 * 每个数都能在手机上当场改（Tune）：改顺眼了再把默认值写回这里。
 */
final class Looks {
    private Looks() {}

    /**
     * 磨砂（玻璃后面的画面糊不糊）的总开关。作者 2026-12-04 先说“全部去掉、不要磨砂”，看过之后嫌不够立体，放了话“磨砂你想加就加”。
     * 现在的取法：只留很轻的一点——输入栏 2dp（引擎按钮配方的原数）、弹窗面板 5dp。不是为了发白发雾，是为了“多层级分离”：
     * 玻璃后面的东西稍微虚一点，玻璃和上面的字才像在前面一层。Tune 里把 frost 设成 0 是完全透亮的，用来对比。
     */
    static boolean frost() {
        return Tune.f("frost", 1f) > 0.5f;
    }

    /** 某一处的模糊半径（dp）：磨砂关着就是 0。 */
    static float blurDp(String key, float def) {
        return frost() ? Tune.f(key, def) : 0f;
    }

    /** 输入栏那几块融合玻璃上铺的颜色：薄薄一层，主要靠光。 */
    static int barFill() {
        return Ui.dark ? Ui.alpha(0xFF1E1E1E, Tune.f("bar.fill", 0.45f)) : Ui.alpha(0xFFFFFFFF, Tune.f("bar.fill", 0.45f));
    }

    /**
     * 面板顶上那一抹内高光：从上沿往下 28dp 由亮到无，再加整块一层很淡的上亮下暗——朝光的斜面是亮的，面板看着是鼓的。
     * 画在玻璃的表面那一层（已经裁进形状，字和图标在它上面）。
     */
    private static final android.graphics.Paint BEVEL = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
    static final GlassSurface.Painter PANEL_BEVEL = (c, g) -> bevel(c, g, false), PANEL_BEVEL_DARK = (c, g) -> bevel(c, g, true);

    private static void bevel(android.graphics.Canvas c, GlassSurface g, boolean dark) {
        final float w = g.width(), h = g.height();
        if (w <= 0f || h <= 0f) return;
        final float top = Math.min(h * 0.45f, Ui.dpf(Tune.f("panel.bevel", 28f)));
        final float a = Tune.f("panel.bevelA", dark ? 0.05f : 0.14f);
        BEVEL.setShader(new android.graphics.LinearGradient(0f, 0f, 0f, top, Ui.alpha(0xFFFFFFFF, a), 0x00FFFFFF, android.graphics.Shader.TileMode.CLAMP));
        c.drawRect(0f, 0f, w, top, BEVEL);
        final float d = Tune.f("panel.domeA", dark ? 0.025f : 0.03f);
        BEVEL.setShader(new android.graphics.LinearGradient(0f, 0f, 0f, h, new int[]{Ui.alpha(0xFFFFFFFF, d), 0x00FFFFFF, 0x00000000, Ui.alpha(0xFF000000, d * 1.6f)},
                new float[]{0f, 0.45f, 0.55f, 1f}, android.graphics.Shader.TileMode.CLAMP));
        c.drawRect(0f, 0f, w, h, BEVEL);
        BEVEL.setShader(null);
    }

    /**
     * 浅色模式下每块融合玻璃内沿那圈 1dp 的深色细边：默认不描了（浅色底上看着像一圈没抠干净的黑边）。
     * 它是每块按自己的形状各描一圈，和着色器里跟着融合轮廓走的那道暗线、阴影叠成两道。bar.ring 给个 0–1 的数能要回来（原来 0.12）。
     */
    static int ring() {
        return Ui.dark ? 0 : Ui.alpha(0xFF000000, Tune.f("bar.ring", 0f));
    }

    static void apply(GlassSurface g, int kind) {
        apply(g, kind, Ui.dark);
    }

    /** dark：这一块用深色玻璃还是浅色玻璃。一般跟系统；微信有些面板白天也是深底白字（长按消息的菜单），那种要用深的，不然字看不见。 */
    static void apply(GlassSurface g, int kind, boolean dark) {
        if (kind == Pieces.PANEL) {
            GlassRecipes.dialog(g, dark);
            g.blur(Ui.dpf(blurDp("panel.blur", 5f)));
            g.surface(dark ? Ui.alpha(0xFF1C1C1E, Tune.f("panel.surface", 0.50f)) : Ui.alpha(0xFFFAFAFA, Tune.f("panel.surface", 0.55f)));
            if (Tune.f("vol.on", 1f) > 0.5f) {
                // 立体（和输入栏 Volume 那一层同一个意思，用的是引擎现成的旋钮）：
                // 折射带开景深、开色散；亮边加宽；底边一道内阴影（背光的斜面）；顶上一抹内高光（朝光的斜面，见 PANEL_BEVEL）；外阴影收紧加深
                g.lens(Ui.dpf(Tune.f("panel.lensH", 24f)), Ui.dpf(Tune.f("panel.lensA", 56f)), true, true);
                g.highlight(GlassSurface.DEFAULT, Ui.dpf(Tune.f("panel.rim", 0.6f)), Ui.dpf(0.3f)).highlightAngle(Tune.f("vol.angle", 55f))
                        .highlightAlpha(Tune.f("panel.rimA", 0.7f));
                g.innerShadow(Ui.dpf(Tune.f("panel.inner", 9f)), 0f, -Ui.dpf(Tune.f("panel.innerDy", 5f)),
                        Ui.alpha(0xFF000000, Tune.f("panel.innerA", dark ? 0.24f : 0.04f)));
                g.shadow(Ui.dpf(Tune.f("panel.shadow", 14f)), 0f, Ui.dpf(4f), Ui.alpha(0xFF000000, Tune.f("panel.shadowA", dark ? 0.36f : 0.20f)));
                g.onSurface(dark ? PANEL_BEVEL_DARK : PANEL_BEVEL);
            } else {
                g.onSurface(null);
            }
            return;
        }
        // 输入栏上的小件：悬浮栏配方，小东西折射带收窄一些，阴影收小（输入栏上方留不出 24dp 的地方）
        GlassRecipes.floatingBar(g, dark);
        g.blur(Ui.dpf(blurDp("bar.blur", 6f)));
        g.lens(Ui.dpf(Tune.f("bar.lensH", 14f)), Ui.dpf(Tune.f("bar.lensA", 22f)), false, false);
        g.surface(dark ? Ui.alpha(0xFF2A2A2C, Tune.f("bar.surface", 0.42f)) : Ui.alpha(0xFFFFFFFF, Tune.f("bar.surface", 0.50f)));
        g.shadow(Ui.dpf(Tune.f("bar.shadow", 10f)), 0f, Ui.dpf(2f), Ui.alpha(0xFF000000, Tune.f("bar.shadowA", 0.14f)));
        if (kind == Pieces.TINT) g.tint(Ui.BRAND);
    }
}
