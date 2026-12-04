package dev.xiao.stardust;

import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.RenderNode;
import android.util.Log;
import android.view.View;
import android.view.ViewParent;

import java.lang.reflect.Field;

/**
 * 拿微信自己的一个视图当“玻璃后面的画面”（引擎里的 GlassScene 要把内容装进它自己的容器，微信的界面不能这么搬）。
 * 做法：直接引用那个视图自己的显示列表节点——它在屏幕上怎么画，玻璃里看到的就是什么，滚动、换内容都自己跟着变，不用重录。
 *
 * 规矩和 GlassScene 一样：玻璃的宿主不能在这个视图里面（会把自己录进去）；要在同一扇窗里。
 * 节点是从 View 的内部字段里取的（系统没有公开的拿法）；取不到时 draw 返回 false，玻璃退成半透明色块，日志里有一行 glass: 原因。
 */
final class ViewSource implements GlassSource {
    private static Field nodeField;
    private static boolean nodeFieldTried;

    private final View target;
    private final Clients clients = new Clients(true);
    private final Matrix rel = new Matrix();
    private int base;
    private boolean warned;

    ViewSource(View target) {
        this.target = target;
    }

    /** 垫在最下面的一层颜色：视图盖不到的地方玻璃不会看到“空”。0 = 不垫。 */
    ViewSource base(int argb) {
        if (base != argb) {
            base = argb;
            clients.dirty();
        }
        return this;
    }

    View target() {
        return target;
    }

    static RenderNode nodeOf(View v) {
        if (!nodeFieldTried) {
            nodeFieldTried = true;
            try {
                Field f = View.class.getDeclaredField("mRenderNode");
                f.setAccessible(true);
                nodeField = f;
            } catch (Throwable t) {
                Main.w("glass: cannot reach View.mRenderNode: " + t);
            }
        }
        if (nodeField == null) return null;
        try {
            return (RenderNode) nodeField.get(v);
        } catch (Throwable t) {
            return null;
        }
    }

    private boolean ready() {
        return target.isAttachedToWindow() && target.getVisibility() == View.VISIBLE && target.getWidth() > 0 && target.getHeight() > 0;
    }

    /** “目标的父容器里的坐标” → 这块玻璃自己的坐标（节点自己带着在父容器里的位置、位移和透明度）。 */
    private Matrix relation(GlassSurface g) {
        rel.reset();
        ViewParent p = target.getParent();
        if (p instanceof View) {
            View vp = (View) p;
            vp.transformMatrixToGlobal(rel);
            rel.preTranslate(-vp.getScrollX(), -vp.getScrollY());
        }
        rel.postConcat(g.screenToGlass());
        return rel;
    }

    @Override
    public boolean draw(Canvas c, GlassSurface g) {
        if (!ready()) return false;
        RenderNode node = nodeOf(target);
        if (node == null || !node.hasDisplayList()) return false;
        if (g.host().getRootView() != target.getRootView()) {
            if (!warned) {
                warned = true;
                Main.w("glass: source view and glass are in different windows");
            }
            return false;
        }
        if (base != 0) c.drawColor(base);
        c.save();
        c.concat(relation(g));
        c.drawRenderNode(node);
        c.restore();
        return true;
    }

    @Override
    public int stamp(GlassSurface g, float[] out, int at) {
        at = GlassSurface.put(relation(g), out, at);
        if (at + 2 <= out.length) {
            RenderNode node = ready() ? nodeOf(target) : null;
            out[at++] = node != null && node.hasDisplayList() ? 1f : 0f;
            out[at++] = base;
        }
        return at;
    }

    @Override
    public boolean accepts(GlassSurface g) {
        View host = g.host();
        boolean inside = host == target;
        for (ViewParent p = host.getParent(); !inside && p != null; p = p.getParent()) inside = p == target;
        if (inside) Main.w("glass: the glass sits inside its own source view");
        return !inside;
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

    @Override
    public float luminance(GlassSurface g) {
        return Float.NaN;
    }
}
