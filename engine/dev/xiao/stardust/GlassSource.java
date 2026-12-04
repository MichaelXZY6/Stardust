package dev.xiao.stardust;

import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.RecordingCanvas;
import android.graphics.RenderNode;
import android.view.View;
import android.view.ViewTreeObserver;

import java.util.ArrayList;

/**
 * “玻璃后面是什么”。玻璃自己看不到屏幕，背后的画面要有人交给它——这个接口就是那个“有人”。
 * 对应 Kyant0/AndroidLiquidGlass（Apache-2.0，提交 e09a0cb）的 Backdrop.kt 和 backdrops/ 下的几种；结构见 开工卡/液态玻璃/02 第 5 节。
 *
 * 现成的几种来源（用的人一般只碰这几个类，不用自己实现接口）：
 *   GlassScene                      同一扇窗里的一块界面（原版 LayerBackdrop）。把“会被玻璃看到的内容”放进它里面，玻璃放它外面
 *   GlassShot                       一张截屏（盖在别的应用上面的窗口用）
 *   GlassFill                       一块纯色，或者几笔自己画的东西（原版 CanvasBackdrop）；不关心玻璃在哪。纯色面上的开关、滑块用它最省
 *   GlassSource.Layer               控件自己视图里的一小层（原版给轨道加的 layerBackdrop）：开关、滑块的轨道，标签栏那份染了色的副本
 *   GlassSource.stack(a, b, …)      几个来源按顺序叠起来画，后面的盖前面的（原版 CombinedBackdrop）
 *   GlassSource.Wrap                给已有来源外面包一层自己的画法（原版 rememberBackdrop(来源) { … }），比如先缩小再画
 *   glass.exported()                一块画好的玻璃当别人的来源（原版 exportedBackdrop），见 GlassSurface
 *
 * 例一：开关的珠子 = 页面底色 + 缩小了的轨道（一个自绘视图里两块东西）
 *   GlassSource.Layer track = new GlassSource.Layer(this);            // this = 开关这个视图
 *   GlassSource shrunk = new GlassSource.Wrap(track) {
 *       @Override public boolean draw(Canvas c, GlassSurface g) {
 *           c.save();
 *           c.scale(kx, ky, g.width() / 2f, g.height() / 2f);       // 以玻璃中心为支点，和原版 DrawScope.scale 一样
 *           boolean ok = inner.draw(c, g);
 *           c.restore();
 *           return ok;
 *       }
 *       @Override protected int key(float[] out, int at) { out[at++] = kx; out[at++] = ky; return at; }   // kx、ky 一变就自动重录
 *   };
 *   GlassSurface thumb = new GlassSurface(this, GlassSource.stack(page, shrunk));
 *   onDraw 里：
 *       Canvas lc = track.begin(0, 0, 轨道宽, 轨道高);  try { …画轨道… } finally { track.end(); }
 *       track.draw(c);                                               // 轨道上屏
 *       thumb.bounds(…).scale(…);  thumb.draw(c);                    // 珠子：透过它看到的是页面底色 + 缩小的轨道
 *   kx、ky 变了要让视图重画（invalidate），玻璃才有机会去比。
 *
 * 例二：只给玻璃看、不上屏的一层（标签栏那份染成强调色的副本）
 *       Canvas lc = copy.begin(x, y, w, h);  try { …往 lc 上画，里面还可以再画别的玻璃：other.draw(lc)… } finally { copy.end(); }
 *       不调 copy.draw(c)；选中块的来源写成 GlassSource.stack(page, copy)。
 *
 * 接口的六个方法（自己实现来源时才用得到；全部只在主线程调）：
 *   draw      把背后的东西画进 c。c 是硬件画布，原点在玻璃形状的左上角、单位是像素，坐标系是“玻璃自己的”（玻璃被缩放、位移之前）。
 *             要让画面“留在原地不跟着玻璃动”，先 c.concat(g.hostToGlass()) 或 c.concat(g.screenToGlass()) 再按宿主 / 屏幕坐标画。
 *             返回 false = 现在给不出画面，玻璃退回兜底色块。
 *   stamp     把“决定这次会怎么画”的那些数写进 out（从下标 at 开始），返回写完之后的下标。玻璃每次要画之前拿它和上次录的时候比，
 *             不一样才重录；什么都不依赖就原样返回 at。数组不够长时别写（用 GlassSurface.put 写矩阵，它会自己查）。
 *             “现在给不给得出画面”也要写进去（给得出写 1、给不出写 0）：玻璃没录成时不会每帧空试，要靠这个数变了才知道再试。
 *   accepts   这块玻璃能不能用我（比如底板不能是玻璃宿主的祖先，否则会把玻璃自己录进去成环）。
 *   attach / detach   玻璃的宿主视图挂上 / 离开窗口时各调一次。位置会变的来源在这里把玻璃记进一个 Clients(true)，
 *             它替整个来源听着窗口里的滚动和排版，有动静才叫玻璃核对位置（见 Clients 的说明）。
 *   nudge     （可以不写）“用我的玻璃可能挪了”：有 Clients(true) 的来源转给 clients.watch()。
 *   luminance 玻璃底下那一块的平均亮度 0..1；现在说不出来就返回 Float.NaN（玻璃会另画一张小图去读，见 GlassSurface.probeLuminance）。
 */
interface GlassSource {
    boolean draw(Canvas c, GlassSurface g);

    int stamp(GlassSurface g, float[] out, int at);

    boolean accepts(GlassSurface g);

    void attach(GlassSurface g);

    void detach(GlassSurface g);

    float luminance(GlassSurface g);

    /**
     * “用我的玻璃可能挪了”：接下来几帧开画之前核对一下位置（GlassFlags.push 开着时，位置不是每帧都量的）。
     * 位置会变的来源转给自己的 Clients.watch()；和位置无关的来源不用管。
     */
    default void nudge() {
    }

    /** 几个来源按顺序叠起来：第一个垫底，后面的依次盖上去。 */
    static GlassSource stack(GlassSource... layers) {
        return new Stack(layers);
    }

    // ================================================================= 叠起来

    /** 原版 CombinedBackdrop（backdrops/CombinedBackdrop.kt:41-98）。垫底的那个给不出画面就算整个给不出；上面几层给不出只是少一层。 */
    final class Stack implements GlassSource {
        private final GlassSource[] layers;

        Stack(GlassSource... layers) {
            this.layers = layers;
        }

        @Override
        public boolean draw(Canvas c, GlassSurface g) {
            boolean base = false;
            for (int i = 0; i < layers.length; i++) {
                boolean ok = layers[i].draw(c, g);
                if (i == 0) base = ok;
            }
            return base;
        }

        @Override
        public int stamp(GlassSurface g, float[] out, int at) {
            for (int i = 0; i < layers.length; i++) at = layers[i].stamp(g, out, at);
            return at;
        }

        @Override
        public boolean accepts(GlassSurface g) {
            for (int i = 0; i < layers.length; i++) if (!layers[i].accepts(g)) return false;
            return layers.length > 0;
        }

        @Override
        public void attach(GlassSurface g) {
            for (int i = 0; i < layers.length; i++) layers[i].attach(g);
        }

        @Override
        public void detach(GlassSurface g) {
            for (int i = 0; i < layers.length; i++) layers[i].detach(g);
        }

        @Override
        public void nudge() {
            for (int i = 0; i < layers.length; i++) layers[i].nudge();
        }

        /** 最上面一层说得出就用它的，否则往下问。 */
        @Override
        public float luminance(GlassSurface g) {
            for (int i = layers.length - 1; i >= 0; i--) {
                float l = layers[i].luminance(g);
                if (!Float.isNaN(l)) return l;
            }
            return Float.NaN;
        }
    }

    // ================================================================= 包一层

    /** 原版 rememberBackdrop(来源) { drawBackdrop -> … }（backdrops/Backdrop.kt:13-36）。继承它、改写 draw（和 key）。 */
    class Wrap implements GlassSource {
        protected final GlassSource inner;

        Wrap(GlassSource inner) {
            this.inner = inner;
        }

        @Override
        public boolean draw(Canvas c, GlassSurface g) {
            return inner.draw(c, g);
        }

        /** 自己那层画法依赖的数（缩放倍数之类）写在这里，它们一变玻璃就知道要重录。默认什么都不写。 */
        protected int key(float[] out, int at) {
            return at;
        }

        @Override
        public final int stamp(GlassSurface g, float[] out, int at) {
            at = inner.stamp(g, out, at);
            return at + 4 <= out.length ? key(out, at) : at;
        }

        @Override
        public boolean accepts(GlassSurface g) {
            return inner.accepts(g);
        }

        @Override
        public void attach(GlassSurface g) {
            inner.attach(g);
        }

        @Override
        public void detach(GlassSurface g) {
            inner.detach(g);
        }

        @Override
        public float luminance(GlassSurface g) {
            return inner.luminance(g);
        }

        @Override
        public void nudge() {
            inner.nudge();
        }
    }

    // ================================================================= 控件自己视图里的一小层

    /**
     * 控件在自己的 onDraw 里录下来的一小块画面，既能画上屏，又能给同一个视图里的玻璃当来源（原版 Modifier.layerBackdrop 用在小件上的那种）。
     *
     *   Canvas lc = track.begin(x, y, w, h);     // (x, y) 是这一层在宿主视图里的位置，w、h 是它的大小（像素）
     *   try { …往 lc 上画，直接用宿主视图的坐标（画布已经挪好了）… } finally { track.end(); }
     *   track.draw(canvas);                       // 画上屏；只想给玻璃看、不想上屏（标签栏那份染色副本）就不调这一句
     *
     * 内容是“按引用”交给玻璃的：这一层重录以后，用它的玻璃不用重录，画面自己跟着变。位置 (x, y) 变了玻璃会自己发现。
     * 只在硬件画布上有用（原工程 现在没有软件画布的路）：画布不是硬件的时候 draw 什么都不画、玻璃退回兜底色，
     * 所以真遇到软件画布，那一层的内容要直接往画布上画，别走 begin / draw。
     * 给别的视图里的玻璃用也行（位置按屏幕对齐），但那块玻璃不会自动察觉这一层的宿主被挪动了，挪了要自己调 glass.sourceChanged()。
     */
    final class Layer implements GlassSource {
        private static final Matrix M = new Matrix(), T = new Matrix();
        private final View host;
        private final RenderNode node = new RenderNode("stardust-glass-layer");
        private final Clients clients = new Clients(false);
        private float x, y;
        private boolean open;

        Layer(View host) {
            this.host = host;
            node.setClipToBounds(false);      // 原版的图层不按自己的边界裁（GraphicsLayer 默认 clip = false）
        }

        Canvas begin(float x, float y, int w, int h) {
            if (open) end();
            this.x = x;
            this.y = y;
            node.setPosition(0, 0, Math.max(1, w), Math.max(1, h));
            RecordingCanvas rc = node.beginRecording(Math.max(1, w), Math.max(1, h));
            rc.translate(-x, -y);
            open = true;
            return rc;
        }

        void end() {
            if (!open) return;
            open = false;
            node.endRecording();
        }

        /** 画上屏（宿主视图的 onDraw 里调）。 */
        void draw(Canvas c) {
            if (open || !c.isHardwareAccelerated() || !node.hasDisplayList()) return;
            c.save();
            c.translate(x, y);
            c.drawRenderNode(node);
            c.restore();
        }

        /**
         * 这一层录的东西还在不在：不在录的半路上，而且系统没把录好的内容丢掉（宿主一度不可见、内存紧张时会丢）。
         * 控件做“参数没变就不重录”时先问它（GlassTouch.Kept）；和下面当来源的那个 draw“给不给得出画面”是同一个判断。
         */
        boolean recorded() {
            return !open && node.hasDisplayList();
        }

        /** 宿主离开窗口时调，放掉录下的内容。 */
        void discard() {
            end();
            node.discardDisplayList();
            clients.dirty();
        }

        @Override
        public boolean draw(Canvas c, GlassSurface g) {
            if (open || !node.hasDisplayList()) return false;
            c.save();
            c.concat(relation(g));
            c.translate(x, y);
            c.drawRenderNode(node);
            c.restore();
            return true;
        }

        /** 宿主坐标 → 这块玻璃自己的坐标。同一个视图里不用去问屏幕位置。 */
        private Matrix relation(GlassSurface g) {
            if (g.host() == host) return g.hostToGlass();
            T.reset();
            host.transformMatrixToGlobal(T);
            M.set(g.screenToGlass());
            M.preConcat(T);
            return M;
        }

        @Override
        public int stamp(GlassSurface g, float[] out, int at) {
            at = GlassSurface.put(relation(g), out, at);
            if (at + 3 <= out.length) {
                out[at++] = x;
                out[at++] = y;
                out[at++] = !open && node.hasDisplayList() ? 1f : 0f;     // 从“给不出画面”变成“给得出”时，用它的玻璃要知道
            }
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
        public float luminance(GlassSurface g) {
            return Float.NaN;
        }
    }

    // ================================================================= 登记在某个来源上的玻璃

    /**
     * 一个来源手里的“谁在用我”名单，各种来源共用的小工具。track 为 true = 用它的玻璃要知道“我相对来源的位置变了没有”。
     *
     * GlassFlags.push 开着（默认）：**不是每帧都量**。在窗口上挂两个只在出事时才响的监听——有视图滚动了、整棵树重新排版了——
     * 响了就把名单里的玻璃核对一遍，并且接下来几帧开画之前接着核对（pre-draw 监听这时才挂上）；连着 WATCH 帧谁都没变，
     * pre-draw 监听就摘掉。别的会挪玻璃的事由动手的那一方调 watch()：玻璃登记、GlassView 的位移缩放、GlassSurface.motion(…)。
     * 静止的窗口里这里一行代码都不跑，也从不自己要求出帧。
     * 位置变了的玻璃照旧由它的宿主重画一次、在“画”的阶段重录底图（那时祖先的滚动位置才是这一帧的），对位的时刻和改之前一样。
     * 惯性滚动（滚动位置在画的阶段才往前走）：改之前靠“对不上就自己要求下一帧”追着；现在靠系统的滚动通知接着重画，
     * 见 GlassSurface.positionCheck。滚动通知是事后才有的，所以这里从不空转。
     *
     * GlassFlags.push 关着：和改之前一样，pre-draw 监听一直挂着，每一帧开画之前挨个让玻璃比位置（GlassSurface.preDraw）。
     */
    final class Clients implements ViewTreeObserver.OnPreDrawListener, ViewTreeObserver.OnScrollChangedListener,
            ViewTreeObserver.OnGlobalLayoutListener {
        /** 通知之后再盯几帧。位移动画每帧都在变，会一直续上；停了以后多看这几帧就摘。 */
        private static final int WATCH = 3;
        private final ArrayList<GlassSurface> list = new ArrayList<>(4);
        private final boolean track;
        private ViewTreeObserver observer;
        private boolean pre, faraway;
        private int quiet;

        Clients(boolean track) {
            this.track = track;
        }

        void add(GlassSurface g) {
            if (!list.contains(g)) list.add(g);
            if (!track) return;
            if (observer == null || !observer.isAlive()) {
                View host = g.host();
                if (!host.isAttachedToWindow()) return;
                observer = host.getViewTreeObserver();     // 挂在窗口上的视图拿到的是整扇窗共用的那一个
                observer.addOnScrollChangedListener(this);
                observer.addOnGlobalLayoutListener(this);
                pre = false;
            }
            watch();                                       // 刚登记的玻璃：头几帧（排版还在落定）盯着
        }

        void remove(GlassSurface g) {
            list.remove(g);
            if (list.isEmpty() && observer != null) {
                if (observer.isAlive()) {
                    if (pre) observer.removeOnPreDrawListener(this);
                    observer.removeOnScrollChangedListener(this);
                    observer.removeOnGlobalLayoutListener(this);
                }
                observer = null;
                pre = false;
            }
        }

        boolean isEmpty() {
            return list.isEmpty();
        }

        int size() {
            return list.size();
        }

        /** 接下来几帧开画之前核对位置。不要求出帧：没有帧就没有东西在动。 */
        void watch() {
            if (!track) return;
            quiet = WATCH;
            listen();
        }

        private void listen() {
            if (pre || observer == null || !observer.isAlive() || list.isEmpty()) return;
            observer.addOnPreDrawListener(this);
            pre = true;
        }

        /**
         * 核对一遍。only = 只看“在窗口外面老远、没画成玻璃”的那些。
         * 核对完还有在老远的：把“开画之前看一眼”的监听留着（或者挂上）。这种玻璃自己不画，发现不了“我回来了”；
         * 把它带回来的要是没人通知的动静（祖先用视图属性滑进来之类），只能靠有帧的时候顺带看一眼。没有帧就不会被调，静止时照样一行不跑。
         */
        private boolean sweep(boolean scrolled, boolean only) {
            boolean any = false, away = false;
            for (int i = 0; i < list.size(); i++) {
                final GlassSurface g = list.get(i);
                if (!only || g.away()) any |= g.positionCheck(scrolled);
                away |= g.away();
            }
            faraway = away;
            if (away && track) listen();
            return any;
        }

        @Override
        public boolean onPreDraw() {
            if (!GlassFlags.push || GlassScene.RERECORD) {
                // 改之前的做法：每帧每块都量。“每帧重录”那个兜底开关（GlassScene.RERECORD）也走这条路，它要的就是每帧
                for (int i = 0, n = list.size(); i < n; i++) list.get(i).preDraw();
                return true;
            }
            if (quiet > 0) {
                if (sweep(false, false)) quiet = WATCH;
                else quiet--;
            } else {
                sweep(false, true);
            }
            if (quiet <= 0 && !faraway) {
                if (observer != null && observer.isAlive()) observer.removeOnPreDrawListener(this);
                pre = false;
            }
            return true;
        }

        /** 窗口里有视图滚动了（系统在开画之前、录制之前发；惯性滚动的那一步是上一帧画的时候走的）。 */
        @Override
        public void onScrollChanged() {
            if (GlassFlags.push) sweep(true, false);
            else watch();
        }

        /** 整棵树刚重新排过版（键盘升降、内容长高……）。 */
        @Override
        public void onGlobalLayout() {
            if (GlassFlags.push) sweep(false, false);
            watch();
        }

        /** 来源的内容或位置换了：用它的玻璃全部重录、重画。 */
        void dirty() {
            for (int i = 0, n = list.size(); i < n; i++) list.get(i).sourceChanged();
        }

        /** 下一帧让用它的玻璃重画一次（在别的视图正画到一半的时候用这个，不直接 invalidate）。 */
        void later() {
            for (int i = 0, n = list.size(); i < n; i++) list.get(i).host().postInvalidateOnAnimation();
        }
    }
}
