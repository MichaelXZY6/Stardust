package dev.xiao.stardust;

import android.view.Choreographer;
import android.view.View;

import java.util.HashMap;

/**
 * 弹簧动画。界面里所有“会动的东西”都由它驱动，而不是固定时长的补间：
 * 目标中途改变时速度是连续的，所以打断、反向、连续触发都不会有顿挫——这是“丝滑”的来源。
 *
 * 物理模型是阻尼谐振子 x'' = -k (x - target) - c x'，每帧拆成几个小步做半隐式欧拉积分。
 */
final class Spring implements Choreographer.FrameCallback {
    interface Setter {
        void set(float value);
    }

    static final String TX = "tx", TY = "ty", SCALE = "s", SX = "sx", SY = "sy", ALPHA = "a", ROT = "r";

    private final Setter setter;
    private float x, v, target;
    private float k = 380f, c = 2f * (float) Math.sqrt(380f) * 0.8f;
    private float eps = 0.5f;
    private boolean running;
    private long last;
    private Runnable onEnd;

    Spring(float initial, Setter setter) {
        this.x = initial;
        this.target = initial;
        this.setter = setter;
    }

    /**
     * @param stiffness 刚度，越大越快（200 松弛，400 利落，800 干脆）
     * @param ratio     阻尼比：1 不回弹，0.7 轻微回弹，0.5 明显回弹
     */
    Spring config(float stiffness, float ratio) {
        k = stiffness;
        c = 2f * (float) Math.sqrt(stiffness) * ratio;
        return this;
    }

    /** 多小算“到了”。位移类用 0.5（像素），缩放和透明度用 0.002。 */
    Spring eps(float e) {
        eps = e;
        return this;
    }

    Spring end(Runnable r) {
        onEnd = r;
        return this;
    }

    void to(float t) {
        target = t;
        start();
    }

    /** 从指定位置出发去目标。 */
    void fromTo(float from, float to) {
        x = from;
        setter.set(x);
        to(to);
    }

    /** 立刻跳到某个值并停下。 */
    void snap(float value) {
        x = value;
        target = value;
        v = 0;
        running = false;
        Choreographer.getInstance().removeFrameCallback(this);
        setter.set(x);
    }

    /** 带上初速度（比如手指松开时的速度）。 */
    Spring velocity(float vel) {
        v = vel;
        return this;
    }

    float value() { return x; }

    float target() { return target; }

    boolean running() { return running; }

    private void start() {
        if (running) return;
        running = true;
        last = 0;
        Choreographer.getInstance().postFrameCallback(this);
    }

    @Override
    public void doFrame(long nanos) {
        if (!running) return;
        float dt = (last == 0 ? 1f / 90f : Math.min((nanos - last) / 1e9f, 1f / 24f)) * GlassBlobMath.timeScale;   // timeScale：样板页的变速键，平时是 1
        last = nanos;
        final int steps = 4;
        float h = dt / steps;
        for (int i = 0; i < steps; i++) {
            float a = -k * (x - target) - c * v;
            v += a * h;
            x += v * h;
        }
        if (Math.abs(x - target) < eps && Math.abs(v) < eps * 20f) {
            x = target;
            v = 0;
            running = false;
            setter.set(x);
            if (onEnd != null) {
                Runnable r = onEnd;
                onEnd = null;
                r.run();
            }
            return;
        }
        setter.set(x);
        Choreographer.getInstance().postFrameCallback(this);
    }

    // ---- 视图属性的弹簧：同一个视图的同一个属性只有一根，重复取用会接着上一次的速度 ----

    @SuppressWarnings("unchecked")
    static Spring of(View view, String prop) {
        // 挂在视图自己的 tag 上，视图被回收时弹簧跟着一起走，不会泄漏
        HashMap<String, Spring> map = (HashMap<String, Spring>) view.getTag(R.id.glass_springs);
        if (map == null) {
            map = new HashMap<>();
            view.setTag(R.id.glass_springs, map);
        }
        Spring s = map.get(prop);
        if (s != null) return s;
        switch (prop) {
            case TX:
                s = new Spring(view.getTranslationX(), view::setTranslationX);
                break;
            case TY:
                s = new Spring(view.getTranslationY(), view::setTranslationY);
                break;
            case SCALE:
                s = new Spring(view.getScaleX(), val -> {
                    view.setScaleX(val);
                    view.setScaleY(val);
                }).eps(0.002f);
                break;
            case SX:
                s = new Spring(view.getScaleX(), view::setScaleX).eps(0.002f);
                break;
            case SY:
                s = new Spring(view.getScaleY(), view::setScaleY).eps(0.002f);
                break;
            case ALPHA:
                s = new Spring(view.getAlpha(), val -> view.setAlpha(Math.max(0f, Math.min(1f, val))))
                        .eps(0.004f).config(300f, 1f);
                break;
            case ROT:
                s = new Spring(view.getRotation(), view::setRotation).eps(0.1f);
                break;
            default:
                throw new IllegalArgumentException(prop);
        }
        map.put(prop, s);
        return s;
    }

    /** 新出现的东西：从下方一点点、略小、透明，弹到位。delay 用来做错峰。 */
    static void enter(View v, long delayMs) {
        v.setAlpha(0f);
        v.setTranslationY(Ui.dpf(18));
        v.setScaleX(0.97f);
        v.setScaleY(0.97f);
        Runnable go = () -> {
            of(v, ALPHA).config(260f, 1f).to(1f);
            of(v, TY).config(320f, 0.72f).to(0f);
            of(v, SCALE).config(320f, 0.72f).to(1f);
        };
        if (delayMs <= 0) go.run();
        else v.postDelayed(go, delayMs);
    }
}
