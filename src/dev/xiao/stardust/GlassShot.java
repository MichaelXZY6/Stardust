package dev.xiao.stardust;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;

/**
 * 拿一张截屏当“玻璃后面的画面”：盖在别的应用上面的窗口（唤起面板、状态条）用——那里背后的画面不在自己的窗口里，取不到视图。
 * 位图按屏幕位置对齐画进玻璃：玻璃在屏幕上的哪一块，看到的就是截图上的哪一块，位移为零的地方和后面真实的画面重合。
 * 做法见 开工卡/液态玻璃/04 第 4.3、4.4 节和片段 3、9；对齐的算法和 GlowView 喂底图是同一个道理。
 *
 * 这一步只管“给一张位图、按屏幕对齐”。截屏从哪来、多久换一张，留给后面铺开唤起面板时再接（开工卡第 27 行）。
 *
 * 用法：
 *   GlassShot shot = new GlassShot();
 *   shot.set(位图, scaleX, scaleY);      // scale = 位图的一个像素等于屏幕上几个像素（缩小一半存的图就传 2）；传 null 等于 clear()
 *   shot.setDim(0x24000000);             // 可选：窗口里盖在真实画面上的那层遮罩有多深，截图上没有，这里补上
 *   shot.setProbe(小图);                 // 可选：一张同一画面的小软件位图，量亮度用。不给的话，位图不是硬件位图时自己缩一张
 *   shot.moved();                        // 悬浮窗被整个挪动之后调（视图树里什么都没变，玻璃自己发现不了）
 *   shot.clear();                        // 位图回收**之前**一定要调，否则已经录下的指令还指着它
 *   new GlassSurface(view, shot) / new GlassView(context, shot)
 *
 * 没有位图时 draw 返回 false，玻璃退回兜底色块（04 第 4.7 节的“无底图画法”）。
 * 一个 GlassShot 只给一扇窗里的玻璃用（位置监听只挂在第一块玻璃所在的窗口上）。
 */
final class GlassShot implements GlassSource {
    private final Clients clients = new Clients(true);
    private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final RectF box = new RectF();
    private Bitmap shot, probe;
    private boolean ownProbe;
    private float scaleX = 1f, scaleY = 1f;
    private int dim;
    private float generation;

    void set(Bitmap bitmap, float scaleX, float scaleY) {
        dropProbe();
        this.shot = bitmap;
        this.scaleX = scaleX > 0f ? scaleX : 1f;
        this.scaleY = scaleY > 0f ? scaleY : 1f;
        if (bitmap != null && !bitmap.isRecycled() && bitmap.getConfig() != Bitmap.Config.HARDWARE) {
            // 量亮度只要很小的一张；硬件位图读不了像素，那种要调用方自己在转硬件之前留一张小图（setProbe）
            try {
                probe = Bitmap.createScaledBitmap(bitmap, Math.max(1, bitmap.getWidth() / 16), Math.max(1, bitmap.getHeight() / 16), false);
                ownProbe = probe != bitmap;
            } catch (Throwable t) {
                probe = null;
            }
        }
        changed();
    }

    void setProbe(Bitmap small) {
        dropProbe();
        probe = small;
    }

    void setDim(int argb) {
        if (dim == argb) return;
        dim = argb;
        changed();
    }

    void clear() {
        dropProbe();
        shot = null;
        changed();
    }

    boolean has() {
        return shot != null && !shot.isRecycled();
    }

    void moved() {
        clients.dirty();
    }

    private void dropProbe() {
        if (ownProbe && probe != null && !probe.isRecycled()) probe.recycle();
        probe = null;
        ownProbe = false;
    }

    private void changed() {
        generation = generation >= 1e6f ? 0f : generation + 1f;
        clients.dirty();
    }

    @Override
    public boolean draw(Canvas c, GlassSurface g) {
        if (!has()) return false;
        c.save();
        c.concat(g.screenToGlass());
        c.scale(scaleX, scaleY);
        c.drawBitmap(shot, 0f, 0f, paint);
        c.restore();
        if (dim != 0) c.drawColor(dim);
        return true;
    }

    @Override
    public int stamp(GlassSurface g, float[] out, int at) {
        at = GlassSurface.put(g.screenToGlass(), out, at);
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

    @Override
    public void nudge() {
        clients.watch();
    }

    /**
     * 玻璃底下那一块的平均亮度。和原版一样取 5×5 个点、不做平滑（原版是把那一块缩成 5×5 再平均，
     * app/src/androidMain/…/catalog/utils/Bitmap.kt:8-12），每个点的亮度用 GlassMath.luma。没有小图时返回 NaN。
     * 不把那层遮罩算进去（原版量的也是没加效果的背景）。
     */
    @Override
    public float luminance(GlassSurface g) {
        Bitmap p = probe;
        if (p == null || p.isRecycled() || shot == null || shot.isRecycled()) return Float.NaN;
        box.set(0f, 0f, g.width(), g.height());
        g.glassToScreen().mapRect(box);
        // 屏幕像素 → 截图像素 → 小图像素
        float kx = p.getWidth() / (shot.getWidth() * scaleX), ky = p.getHeight() / (shot.getHeight() * scaleY);
        float l = box.left * kx, t = box.top * ky, w = box.width() * kx, h = box.height() * ky;
        float sum = 0f;
        for (int j = 0; j < 5; j++) {
            for (int i = 0; i < 5; i++) {
                int px = (int) (l + (i + 0.5f) * w / 5f), py = (int) (t + (j + 0.5f) * h / 5f);
                px = Math.max(0, Math.min(p.getWidth() - 1, px));
                py = Math.max(0, Math.min(p.getHeight() - 1, py));
                sum += GlassMath.luma(p.getPixel(px, py));
            }
        }
        return sum / 25f;
    }
}
