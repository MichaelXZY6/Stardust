package dev.xiao.stardust;

import android.graphics.RectF;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;

/** 在微信的视图树里找东西、量位置的小工具。 */
final class V {
    private V() {}

    /** 这个类或它的某个父类叫这个名字（微信的类按名字认，不能直接引用）。 */
    static boolean isA(Object o, String className) {
        if (o == null) return false;
        for (Class<?> c = o.getClass(); c != null; c = c.getSuperclass()) if (c.getName().equals(className)) return true;
        return false;
    }

    static boolean nameHas(Object o, String part) {
        return o != null && o.getClass().getName().contains(part);
    }

    /** v 在 ancestor 里排版排出来的位置（ancestor 自己的坐标，算上一路上的滚动；位移、缩放不算——那些是手感动画在改的）。v 不在它里面返回 false。 */
    static boolean rectIn(View v, View ancestor, RectF out) {
        float x = 0f, y = 0f;
        View cur = v;
        while (cur != ancestor) {
            x += cur.getLeft();
            y += cur.getTop();
            ViewParent p = cur.getParent();
            if (!(p instanceof View)) return false;
            cur = (View) p;
            if (cur != ancestor) {
                x -= cur.getScrollX();
                y -= cur.getScrollY();
            }
        }
        out.set(x, y, x + v.getWidth(), y + v.getHeight());
        return true;
    }

    /** 从 v 往上到 stop（不含）之间，每一级都看得见、不透明。 */
    static boolean shownWithin(View v, View stop) {
        View cur = v;
        while (cur != null && cur != stop) {
            if (cur.getVisibility() != View.VISIBLE || cur.getAlpha() < 0.5f) return false;
            ViewParent p = cur.getParent();
            cur = p instanceof View ? (View) p : null;
        }
        return cur == stop;
    }

    /** 深度优先找第一个满足条件的后代。 */
    interface Test {
        boolean ok(View v);
    }

    static View find(View root, Test t) {
        if (t.ok(root)) return root;
        if (root instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) root;
            for (int i = 0; i < g.getChildCount(); i++) {
                View r = find(g.getChildAt(i), t);
                if (r != null) return r;
            }
        }
        return null;
    }
}
