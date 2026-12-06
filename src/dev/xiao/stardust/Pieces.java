package dev.xiao.stardust;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.PixelFormat;
import android.graphics.drawable.Drawable;
import android.view.View;

import java.util.ArrayList;

/**
 * 铺在微信某个容器背景上的几块玻璃。微信自己的按钮、输入框照旧画在上面，这里只管它们背后那几块玻璃的位置、形状和样子。
 *
 * 用法：
 *   Pieces p = new Pieces(容器, 来源);  容器.setBackground(p);
 *   p.begin();  p.add(x, y, w, h, 圆角, 样子);  …;  p.end();      // 每次排版后照着控件的位置重报一遍；没变就什么都不做
 *
 * 样子：PLAIN 普通玻璃、TINT 带微信绿的玻璃（发送键）、PANEL 大面板（方角朝下的那种自己再调）。
 */
final class Pieces extends Drawable {
    static final int PLAIN = 0, TINT = 1, PANEL = 2;
    private static final int STRIDE = 9;

    private final View host;
    private final GlassSource source;
    private final ArrayList<GlassSurface> pool = new ArrayList<>();
    private float[] spec = new float[STRIDE * 6], next = new float[STRIDE * 6];
    private int n, nn;
    private int tuneSeen = -1;
    private boolean darkSeen;
    /** 深浅：-1 跟系统，0 浅，1 深（面板原来是深底白字的，白天也用深的）。 */
    private int tone = -1;

    Pieces(View host, GlassSource source) {
        this.host = host;
        this.source = source;
    }

    void begin() {
        nn = 0;
    }

    /** 这几块玻璃用深的还是浅的（不跟系统）。下一次 end() 生效。 */
    void tone(boolean dark) {
        tone = dark ? 1 : 0;
    }

    private boolean dark() {
        return tone < 0 ? Ui.dark : tone == 1;
    }

    void add(float x, float y, float w, float h, float radius, int kind) {
        add(x, y, w, h, radius, radius, radius, radius, kind);
    }

    /** 四个角各自的圆角：左上、右上、右下、左下。 */
    void add(float x, float y, float w, float h, float[] r4, int kind) {
        add(x, y, w, h, r4[0], r4[1], r4[2], r4[3], kind);
    }

    void add(float x, float y, float w, float h, float tl, float tr, float br, float bl, int kind) {
        if (w <= 0f || h <= 0f) return;
        if ((nn + 1) * STRIDE > next.length) next = java.util.Arrays.copyOf(next, next.length * 2);
        int at = nn * STRIDE;
        next[at] = Math.round(x);
        next[at + 1] = Math.round(y);
        next[at + 2] = Math.round(w);
        next[at + 3] = Math.round(h);
        next[at + 4] = tl;
        next[at + 5] = tr;
        next[at + 6] = br;
        next[at + 7] = bl;
        next[at + 8] = kind;
        nn++;
    }

    void end() {
        boolean same = nn == n && tuneSeen == Tune.generation && darkSeen == dark();
        for (int i = 0; same && i < nn * STRIDE; i++) same = spec[i] == next[i];
        if (same) return;
        float[] t = spec;
        spec = next;
        next = t;
        n = nn;
        tuneSeen = Tune.generation;
        darkSeen = dark();
        while (pool.size() < n) pool.add(new GlassSurface(host, source));
        for (int i = 0; i < n; i++) {
            int at = i * STRIDE;
            GlassSurface g = pool.get(i);
            Looks.apply(g, (int) spec[at + 8], darkSeen);
            g.bounds(spec[at], spec[at + 1], spec[at + 2], spec[at + 3]);
            float r = spec[at + 4];
            boolean even = r == spec[at + 5] && r == spec[at + 6] && r == spec[at + 7];
            if (!even) g.radii(spec[at + 4], spec[at + 5], spec[at + 6], spec[at + 7]);
            else if (r >= Math.min(spec[at + 2], spec[at + 3]) / 2f - 0.5f) g.capsule();
            else g.radius(r);
        }
        host.invalidate();
    }

    int count() {
        return n;
    }

    @Override
    public void draw(Canvas c) {
        for (int i = 0; i < n; i++) pool.get(i).draw(c);
    }

    void release() {
        for (int i = 0; i < pool.size(); i++) pool.get(i).release();
        pool.clear();
        n = 0;
    }

    @Override
    public void setAlpha(int alpha) {
    }

    @Override
    public void setColorFilter(ColorFilter cf) {
    }

    @Override
    public int getOpacity() {
        return PixelFormat.TRANSLUCENT;
    }
}
