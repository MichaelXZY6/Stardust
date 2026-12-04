package dev.xiao.stardust;

import android.graphics.Canvas;

/**
 * 最省的一种来源：玻璃后面就是一块纯色，或者几笔自己画的东西。不录任何界面、不关心玻璃在哪。
 * 对应 Kyant0/AndroidLiquidGlass（Apache-2.0）的 CanvasBackdrop（backdrops/CanvasBackdrop.kt:21-35）；
 * 原版的开关页、滑块页就是给控件垫了一块卡片底色（destinations/ToggleContent.kt:55、SliderContent.kt:59）。
 *
 * 用法：
 *   GlassFill page = new GlassFill(Ui.surface);          // 纯色
 *   page.setColor(新颜色);                                // 换色：用它的玻璃自己重录重画
 *   GlassFill art = new GlassFill((c, g) -> { … });       // 自己画：c 的原点在玻璃左上角，g.width() / g.height() 是玻璃大小
 *   art.changed();                                        // 画的内容变了时调一次
 *
 * 和原版一样，这种来源**不做反变换**：玻璃放大时，画的东西跟着一起放大（纯色看不出区别）。
 * 设置页这种纯色底上的一排开关、滑块用它，滚动时不用跟着重录，也不占“整页底图”的开销。
 */
final class GlassFill implements GlassSource {
    private final Clients clients = new Clients(false);
    private final GlassSurface.Painter painter;
    private int color;
    private float generation;      // 每变一次加一，写进 stamp 里，玻璃据此知道要重录

    GlassFill(int color) {
        this.color = color;
        this.painter = null;
    }

    GlassFill(GlassSurface.Painter painter) {
        this.painter = painter;
    }

    void setColor(int color) {
        if (this.color == color) return;
        this.color = color;
        changed();
    }

    int color() {
        return color;
    }

    /** 自己画的内容变了：让用它的玻璃重录。 */
    void changed() {
        generation = generation >= 1e6f ? 0f : generation + 1f;
        clients.dirty();
    }

    @Override
    public boolean draw(Canvas c, GlassSurface g) {
        if (painter != null) painter.paint(c, g);
        else c.drawColor(color);
        return true;
    }

    @Override
    public int stamp(GlassSurface g, float[] out, int at) {
        if (at < out.length) out[at++] = generation;
        return at;
    }

    @Override
    public boolean accepts(GlassSurface g) {
        return true;
    }

    @Override
    public void attach(GlassSurface g) {
        clients.add(g);
    }

    @Override
    public void detach(GlassSurface g) {
        clients.remove(g);
    }

    /** 纯色的亮度直接算；自己画的说不出来。 */
    @Override
    public float luminance(GlassSurface g) {
        return painter == null ? GlassMath.luma(color) : Float.NaN;
    }
}
