/*
 * 玻璃控件的手感零件，照搬自 Kyant0/AndroidLiquidGlass（提交 e09a0cb，Apache License 2.0，Copyright 2025 Kyant）示例程序的
 *   app/src/commonMain/kotlin/com/kyant/backdrop/catalog/utils/DragGestureInspector.kt   → GlassTouch.Drag
 *   …/catalog/utils/InteractiveHighlight.kt                                              → GlassTouch.Highlight
 *   …/catalog/utils/DampedDragAnimation.kt                                               → GlassTouch.Damped
 *   …/catalog/Ripple.kt、MainContent.kt:32-34                                            → GlassTouch.ripple
 *     （Ripple.kt 本身是 Material 水波纹的一份拷贝，文件头是 Copyright 2024 The Android Open Source Project，同样是 Apache License 2.0；
 *       这里没有照搬它的代码，只取了“按下 10%、浅色主题黑、深色主题白”这几个数，画的是安卓自带的水波纹）
 * 许可全文见工程根目录的 第三方许可.md。
 */
package dev.xiao.stardust;

import android.content.res.ColorStateList;
import android.graphics.BlendMode;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RuntimeShader;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.RippleDrawable;
import android.view.Choreographer;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewParent;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityManager;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityNodeProvider;
import android.os.Bundle;

/**
 * 玻璃控件共用的手感零件。八样：
 *
 * ── GlassTouch.Drag：拖动手势（原版 inspectDragGestures）──
 *   手指一落下就算开始，没有“先挪一小段才算拖”的门槛：立刻 onDragStart，紧接着一次位移为 0 的 onDrag；之后手指每动一下一次 onDrag；
 *   抬起 → onDragEnd；系统把手势收走 → onDragCancel。正在跟的那根手指抬起时还有别的手指按着，就改跟那一根。
 *     Drag drag = new Drag(宿主视图, 监听);
 *     归控件的事件（Owner 交过来的那些，见下一样）原样喂给它：drag.onTouch(e);
 *   坐标是宿主视图自己的坐标（像素）。它只管“跟哪根手指、每一下挪了多少”，不管这次触摸归不归控件——那是 GlassTouch.Owner 的事。
 *
 * ── GlassTouch.Owner：这次触摸归谁（原工程的规矩，第三步卡裁决 9；作者在真机上对着原版定的）──
 *   手指落在控件上，这次触摸就归控件，页面不许跟着动、不许把它抢走。每个控件一个，所有触摸都先过它：
 *     Owner owner = new Owner(宿主视图, 控件自己处理事件的那个方法);
 *     onTouchEvent 里：按下时自己先判断点没点中，没点中直接 return false；点中了（以及之后的事件）return owner.onTouch(e);
 *     真正该控件处理的事件由 owner 交给 Target.onOwnedTouch(e)（按下、移动、抬起、取消，一个不少、次序不变）。
 *   两种方式：
 *     默认（样板页和一切没有特别声明的地方）：按下的那一刻就对所有上级 requestDisallowInterceptTouchEvent(true)，一直到抬手。
 *       页面一动不动；事件原样、当场交给控件。
 *     owner.scrollAware(true)（会滚的页面里用：设置面板、抽屉）：iOS 的规矩。按下后先不交给控件（控件不亮、不动），同时也不让上级抢；
 *       150 毫秒之内手指明显竖着划走（竖向位移超过系统触摸门槛、而且比横向大）→ 这次算划页面：控件从头到尾不亮、不动、不回调，
 *         放开对上级的限制，由上级照常接手去滚；
 *       150 毫秒之内明显横着拨、或者满了 150 毫秒还没划走、或者没等满就抬手了（点一下）→ 归控件：把攒着的按下（和最后一次移动）
 *         补交给控件，之后一直到抬手都归它，上级抢不走。
 *       判定是 GlassControlMath.touchIntent（电脑上有测试）；150 毫秒是 GlassControlMath.SCROLL_AWARE_DELAY_MS。
 *       owner.scrollAware(true, true)：页面是横着滚的（强关那一排），上面的“竖”“横”对调。
 *   还没定的那段时间里收到“取消”：控件什么都没收到过，什么都不用收拾。定了归控件之后收到“取消”：照常交给控件，
 *   控件要回到这次按下之前的状态、不回调（各控件的 onDragCancel）。
 *
 * ── GlassTouch.Kept：轨道层、标签栏副本层“没变就不重录”（性能第三段，00 清单第 6 条；开关 GlassFlags.trackCache）──
 *   GlassSource.Layer 每 begin … end 一次就是一次重录；重录一次，取它的那块玻璃的效果层就整层重渲一遍，哪怕录的内容一模一样。
 *   所以控件在录之前先把“这次会怎么画”的那些数交给一个 Kept：和上次录的时候一样、而且那一层录的东西还在，就不录。
 *     Kept kept = new Kept(层, 取这一层的那块玻璃, 最多几个数);
 *     onDraw 里：kept.begin().add(数)…；if (!kept.same()) { 录；kept.keep(); }
 *   GlassFlags.trackCache = false（启动参数 --es glassflags "trackCache=off"）：关掉这项优化，回到“每次都录”的老画法
 *     （真机上做前后比对用）。读它的只有 Kept.same() 一处。
 *
 * ── GlassTouch.Highlight：跟手高光（原版 InteractiveHighlight）──
 *   两个量：按下进度（0 → 1，会冲过头）和光斑位置。按下：进度去 1、光斑跳到按下点；移动：光斑跳到手指处；松手：进度回 0、光斑弹回按下点。
 *     Highlight hl = new Highlight(变了之后要做的事);        // 一般是“重算形变 + invalidate”
 *     hl.press(x, y) / hl.move(x, y) / hl.release()
 *     hl.pressProgress() / hl.offsetX() / hl.offsetY()       // 手指拖出去多远（按钮的位移和拉伸用）
 *     hl.paint(c, 宽, 高, 光斑x, 光斑y)                       // 画在表面色之后、内容之前（挂在 GlassSurface.onContent 上）；
 *                                                            // 光斑位置一般传 hl.x()、hl.y()，标签栏传选中块的中心
 *
 * ── GlassTouch.Damped：带阻尼的拖动（原版 DampedDragAnimation）──
 *   开关、滑块、标签栏的“珠子”共用。五个量：位置值、速度（做“甩”的形变）、按下进度、横向缩放、纵向缩放。
 *     Damped d = new Damped(初值, 量程起点, 量程终点, 到位门槛, 平时的缩放, 按住的缩放, 变了之后要做的事);
 *     d.press()               按下进度去 1，横竖缩放去“按住的缩放”
 *     d.release()             等一帧；珠子离目标不足“量程的 2.5%”了才把进度和缩放放回去——到站了才缩，不是一松手就缩
 *     d.updateValue(v)        位置值去追 v，追的过程中每帧测速（拖动时用，有“甩”的形变）
 *     d.animateToValue(v)     先鼓起来、滑过去、到站再瘪回去（点一下跳过去时用，不测速）
 *     d.value() progress() targetValue() pressProgress() scaleX() scaleY() velocity()
 *     d.settle()              宿主离开窗口时调：所有量直接跳到终点
 *
 * ── GlassTouch.Thumb：开关和滑块的那颗珠子（原版两处的写法只差三个数，合成一份）──
 *   平时是一颗不透明的白药丸（这时不取底图、不建效果）；按住鼓成 1.5 倍的透明玻璃珠：折射带色散、环境高光、内阴影，
 *   透过它看到的是页面 + 缩小了的轨道。
 *     Thumb t = new Thumb(宿主视图, 页面的来源或 null, 折射带宽, 折射强度, 轨道最多缩到几倍, “甩”的除数);
 *     onDraw 里：if (!t.trackKept.begin().add(决定轨道长相的每一个数)….same()) {
 *                   Canvas lc = t.track.begin(x, y, 宽, 高); try { …画轨道… } finally { t.track.end(); }  t.trackKept.keep(); }
 *               t.track.draw(c);  t.glass.draw(c);
 *     宿主离开窗口：t.discardTrack()
 *     动画每动一下：t.sync(damped, 珠子左上角 x, y, 宽, 高)
 *
 * ── GlassTouch.ripple(遮罩)：水波纹（原版只在“不是玻璃交互”的地方用：isInteractive = false 的按钮、对话框里那两个普通键）──
 *
 * ── GlassTouch.Access：读屏（TalkBack）眼里的控件（原版靠 Compose 自带的，这里是另写的）──
 *   控件的视图四周带着一大圈透明留边，直接把整个视图报给读屏的话，焦点框会框住一大片空白、在空白处摸也会读出这个控件。
 *   所以每个控件报的是“看得见的那一块”（标签栏是一格一块）：位置、是什么（开关 / 滑块 / 按钮 / 标签）、现在的状态、能做什么动作。
 *     Access a = new Access(视图, 模型);                     // 模型说有几块、每块在哪、是什么、动作怎么做
 *     视图里转接两处：getAccessibilityNodeProvider() 返回 a；
 *                    dispatchHoverEvent(e) 里 return a.exploring() ? a.hover(e) : super.dispatchHoverEvent(e);
 *     状态变了（开关拨了、滑块动了、换了一格）调 a.changed(第几块)，读屏才会重读。
 *
 * 弹簧用的是 原工程自己的 Spring（Spring.config(刚度, 阻尼比)，和原版 spring(阻尼比, 刚度) 的顺序相反；数都在 GlassControlMath 里）。
 * Spring 没有的三样是在这里补的，没有改 Spring：
 *   - “等一帧，再等珠子快到站”（Damped.release）：自己挂一次帧回调，之后在位置值每次变的时候看一眼；
 *   - 测速：位置值每变一次记一个（时间, 位置）点，用 Compose 测速器的那种算法（最近 100 毫秒、最多 20 个点的二次拟合）算出速度，
 *     除以量程，再让速度那根弹簧去追；
 *   - 二维的光斑位置：横竖各一根弹簧。
 * 和原版比，剩下的差别都在 Spring 自己身上：它是分小步积分的（原版是解析解），起步那一帧就往前走了一小步（原版第一帧不动）。
 * 这两样在屏幕上差不到一帧。
 *
 * 全部只在主线程用。静止时不挂任何帧回调、不产生对象。
 */
final class GlassTouch {
    private GlassTouch() {}

    // ================================================================= 拖动手势

    static final class Drag {
        interface Listener {
            void onDragStart(float x, float y);

            /** (x, y) 是手指现在的位置，(dx, dy) 是这一下挪了多少。按下之后会先来一次位移为 0 的。 */
            void onDrag(float x, float y, float dx, float dy);

            void onDragEnd();

            /** 系统把手势收走了。控件要回到这次按下之前的状态，不回调。 */
            void onDragCancel();
        }

        private final Listener listener;
        private int pointer = -1;
        private float lastX, lastY;

        Drag(View host, Listener listener) {
            this.listener = listener;
        }

        boolean active() {
            return pointer != -1;
        }

        boolean onTouch(MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN: {
                    pointer = e.getPointerId(0);
                    lastX = e.getX();
                    lastY = e.getY();
                    listener.onDragStart(lastX, lastY);
                    listener.onDrag(lastX, lastY, 0f, 0f);
                    return true;
                }
                case MotionEvent.ACTION_MOVE: {
                    if (pointer == -1) return false;
                    int i = e.findPointerIndex(pointer);
                    if (i < 0) {
                        cancel();
                        return true;
                    }
                    float x = e.getX(i), y = e.getY(i);
                    if (x != lastX || y != lastY) {
                        float dx = x - lastX, dy = y - lastY;
                        lastX = x;
                        lastY = y;
                        listener.onDrag(x, y, dx, dy);
                    }
                    return true;
                }
                case MotionEvent.ACTION_POINTER_UP: {
                    if (pointer == -1) return false;
                    int up = e.getActionIndex();
                    if (e.getPointerId(up) == pointer) {
                        // 正在跟的那根抬起了，还有别的手指按着：改跟那一根（从它现在的位置接着算位移）
                        int other = up == 0 ? 1 : 0;
                        pointer = e.getPointerId(other);
                        lastX = e.getX(other);
                        lastY = e.getY(other);
                    }
                    return true;
                }
                case MotionEvent.ACTION_UP: {
                    if (pointer == -1) return false;
                    pointer = -1;
                    listener.onDragEnd();
                    return true;
                }
                case MotionEvent.ACTION_CANCEL: {
                    if (pointer == -1) return false;
                    cancel();
                    return true;
                }
                default:
                    return pointer != -1;
            }
        }

        private void cancel() {
            pointer = -1;
            listener.onDragCancel();
        }
    }

    // ================================================================= 这次触摸归谁

    static final class Owner implements Runnable {
        interface Target {
            /** 归控件的事件：按下、移动、抬起、取消，次序和系统给的一样。“会滚的页面”方式下，按下（和它后面那次移动）可能晚到最多 150 毫秒。 */
            void onOwnedTouch(MotionEvent e);
        }

        private static final int IDLE = 0, PENDING = 1, OWNED = 2, YIELDED = 3;

        private final View host;
        private final Target target;
        private boolean scrollAware, horizontalPage;
        private int state = IDLE;
        // 还没定的时候攒着的两个事件（各是一份拷贝）：按下，和最近一次移动
        private MotionEvent down, last;
        private float downRawX, downRawY;

        Owner(View host, Target target) {
            this.host = host;
            this.target = target;
        }

        /** 打开“会滚的页面”方式（页面竖着滚）。默认是关的：按下就归控件。 */
        void scrollAware(boolean on) {
            scrollAware(on, false);
        }

        /** horizontalPage：页面是横着滚的。 */
        void scrollAware(boolean on, boolean horizontalPage) {
            scrollAware = on;
            this.horizontalPage = horizontalPage;
        }

        boolean scrollAware() {
            return scrollAware;
        }

        /** 现在没有哪次触摸在这个控件上（抬手了、被取消了，或者让给页面之后页面那边也收尾了）。 */
        boolean idle() {
            return state == IDLE;
        }

        boolean onTouch(MotionEvent e) {
            final int action = e.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                reset();
                // 两种方式都先对所有上级声明“别拦”：默认方式一直到抬手；会滚的页面方式下，没定的这 150 毫秒里也不能让上级先抢走
                // （它只看竖向过没过门槛，横着拨滑块时手指稍微带一点竖向就会被它收走），要不要让由下面的判定说了算
                disallow(true);
                if (!scrollAware) {
                    state = OWNED;
                    target.onOwnedTouch(e);
                    return true;
                }
                state = PENDING;
                down = MotionEvent.obtain(e);
                downRawX = e.getRawX();
                downRawY = e.getRawY();
                host.postDelayed(this, GlassControlMath.SCROLL_AWARE_DELAY_MS);
                return true;
            }
            final boolean ends = action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL;
            switch (state) {
                case OWNED:
                    if (ends) state = IDLE;
                    target.onOwnedTouch(e);
                    return true;
                case PENDING:
                    if (action == MotionEvent.ACTION_MOVE) {
                        final int intent = GlassControlMath.touchIntent(e.getRawX() - downRawX, e.getRawY() - downRawY,
                                ViewConfiguration.get(host.getContext()).getScaledTouchSlop(), e.getEventTime() - e.getDownTime(), horizontalPage);
                        if (intent == GlassControlMath.TOUCH_PAGE) {
                            // 划页面：控件这次什么都没收到过。放开限制，上级下一次移动就会自己接手（它那边会给我们发一个“取消”，不用理）
                            drop();
                            state = YIELDED;
                            disallow(false);
                        } else if (intent == GlassControlMath.TOUCH_CONTROL) {
                            claim(false);
                            target.onOwnedTouch(e);
                        } else {
                            if (last != null) last.recycle();
                            last = MotionEvent.obtain(e);
                        }
                        return true;
                    }
                    if (action == MotionEvent.ACTION_CANCEL) {
                        reset();                 // 还没亮过：没有东西要收
                        return true;
                    }
                    // 没等满就抬手（点一下），或者又落下一根手指：归控件，攒着的补交，再交这一个
                    claim(true);
                    if (ends) state = IDLE;
                    target.onOwnedTouch(e);
                    return true;
                case YIELDED:
                    if (ends) state = IDLE;
                    return true;
                default:
                    return false;
            }
        }

        /** 满 150 毫秒了手指还在控件上：归控件。 */
        @Override
        public void run() {
            if (state == PENDING) claim(true);
        }

        /** 定了归控件：把攒着的按下补交给它；replayLast = 最近那次移动也补交（紧跟着还有一个真事件要交时不用补）。 */
        private void claim(boolean replayLast) {
            host.removeCallbacks(this);
            final MotionEvent d = down, l = last;
            down = last = null;
            state = OWNED;
            try {
                if (d != null) target.onOwnedTouch(d);
                if (replayLast && l != null) target.onOwnedTouch(l);
            } finally {
                if (d != null) d.recycle();
                if (l != null) l.recycle();
            }
        }

        private void drop() {
            host.removeCallbacks(this);
            if (down != null) down.recycle();
            if (last != null) last.recycle();
            down = last = null;
        }

        /** 宿主离开窗口、或者新的一次按下来了：上一次没收尾的全部丢掉（不交给控件）。 */
        void reset() {
            drop();
            state = IDLE;
        }

        private void disallow(boolean yes) {
            final ViewParent parent = host.getParent();
            if (parent != null) parent.requestDisallowInterceptTouchEvent(yes);
        }
    }

    // ================================================================= 没变就不重录

    private static final float[] STAMP = new float[64];

    /**
     * 一层 GlassSource.Layer 上次录的时候用的那些数。用法见类头。
     * same() 为真要三样都成立：开关（GlassFlags.trackCache）开着；这次的数和上次录的时候逐个相同（浮点数按位比，NaN 和自己相同，+0 和 −0 算不同——宁可多录一次）；
     * 那一层录的东西还在（宿主一度不可见、内存紧张时系统会把录好的显示列表丢掉，这时必须重录，不然这一层是空的）。
     */
    static final class Kept {
        private final GlassSource.Layer layer;
        private final GlassControlMath.Key key;

        /** reader = 取这一层的那块玻璃。现在直接问那一层自己（GlassSource.Layer.recorded()），用不到它了；参数留着，调用的地方不用改。 */
        Kept(GlassSource.Layer layer, GlassSurface reader, int capacity) {
            this.layer = layer;
            key = new GlassControlMath.Key(capacity);
        }

        Kept begin() {
            key.begin();
            return this;
        }

        Kept add(int v) {
            key.add(v);
            return this;
        }

        Kept add(float v) {
            key.add(v);
            return this;
        }

        Kept add(boolean v) {
            key.add(v ? 1 : 0);
            return this;
        }

        /**
         * 把一个来源对某块玻璃的 stamp 也记进来。副本层里画着另一块玻璃时用：那块玻璃相对它的来源挪没挪（页面滚了、底板换了），
         * 引擎是在画它的时候才比的；副本层要是因为“自己的数没变”跳过不画，就得替它把这一项也比了。
         */
        Kept add(GlassSource source, GlassSurface g) {
            if (source == null) return add(-1);
            final int n = source.stamp(g, STAMP, 0);
            key.add(n);
            for (int i = 0; i < n; i++) key.add(STAMP[i]);
            return this;
        }

        boolean same() {
            return GlassFlags.trackCache && key.same() && layer.recorded();
        }

        /** 刚录完调：记下这次的数。 */
        void keep() {
            key.keep();
        }

        /** 这一层被放掉了（宿主离开窗口）：下次一定重录。 */
        void forget() {
            key.forget();
        }
    }

    // ================================================================= 跟手高光

    static final class Highlight {
        private static final Paint FLAT = new Paint(), GLOW = new Paint();

        static {
            FLAT.setBlendMode(BlendMode.PLUS);
            GLOW.setBlendMode(BlendMode.PLUS);
            GLOW.setColor(Color.WHITE);
        }

        private final Spring press, px, py;
        private float startX, startY;

        Highlight(Runnable changed) {
            Spring.Setter set = v -> changed.run();
            press = new Spring(0f, set).config(GlassControlMath.HIGHLIGHT_PRESS_K, GlassControlMath.HIGHLIGHT_PRESS_Z)
                    .eps(GlassControlMath.HIGHLIGHT_PRESS_EPS);
            px = new Spring(0f, set).config(GlassControlMath.HIGHLIGHT_POSITION_K, GlassControlMath.HIGHLIGHT_POSITION_Z)
                    .eps(GlassControlMath.HIGHLIGHT_POSITION_EPS);
            py = new Spring(0f, set).config(GlassControlMath.HIGHLIGHT_POSITION_K, GlassControlMath.HIGHLIGHT_POSITION_Z)
                    .eps(GlassControlMath.HIGHLIGHT_POSITION_EPS);
        }

        float pressProgress() {
            return press.value();
        }

        /** 光斑现在在哪（控件自己的坐标）。 */
        float x() {
            return px.value();
        }

        float y() {
            return py.value();
        }

        /** 手指拖出去多远 = 光斑位置 − 按下点。 */
        float offsetX() {
            return px.value() - startX;
        }

        float offsetY() {
            return py.value() - startY;
        }

        boolean idle() {
            return !press.running() && !px.running() && !py.running() && press.value() == 0f;
        }

        void press(float x, float y) {
            startX = x;
            startY = y;
            press.to(1f);
            px.snap(x);
            py.snap(y);
        }

        void move(float x, float y) {
            px.snap(x);
            py.snap(y);
        }

        void release() {
            press.to(0f);
            px.to(startX);
            py.to(startY);
        }

        /** 宿主离开窗口：直接回到没按的样子。 */
        void settle() {
            press.snap(0f);
            px.snap(startX);
            py.snap(startY);
        }

        /**
         * 画在一块 w × h 的面上（画布原点在它左上角，已经裁进形状）：进度大于 0 时先整块铺白 @ 8% × 进度，
         * 再铺手指处那团光（白 @ 15% × 进度，半径 = 短边 × 1.5，位置夹在面里），两层都是相加。
         * 着色器用不了（或者不是硬件画布）就整块铺白 @ 25% × 进度。
         */
        void paint(Canvas c, float w, float h, float x, float y) {
            final float p = press.value();
            if (!(p > 0f) || w <= 0f || h <= 0f) return;
            RuntimeShader s = c.isHardwareAccelerated() ? GlassShaders.get(GlassShaders.INTERACTIVE) : null;
            if (s == null) {
                FLAT.setColor(GlassControlMath.withAlpha(Color.WHITE, GlassControlMath.HIGHLIGHT_FALLBACK_ALPHA * p));
                c.drawRect(0f, 0f, w, h, FLAT);
                return;
            }
            FLAT.setColor(GlassControlMath.withAlpha(Color.WHITE, GlassControlMath.HIGHLIGHT_FLAT_ALPHA * p));
            c.drawRect(0f, 0f, w, h, FLAT);
            s.setFloatUniform("size", w, h);
            GlassShaders.color(s, "color", Color.WHITE, GlassControlMath.HIGHLIGHT_GLOW_ALPHA * p);
            s.setFloatUniform("radius", Math.min(w, h) * GlassControlMath.HIGHLIGHT_RADIUS_TIMES);
            s.setFloatUniform("position", GlassControlMath.clamp(x, 0f, w), GlassControlMath.clamp(y, 0f, h));
            GLOW.setShader(s);
            c.drawRect(0f, 0f, w, h, GLOW);
            GLOW.setShader(null);
        }
    }

    // ================================================================= 带阻尼的拖动

    static final class Damped implements Choreographer.FrameCallback {
        final float start, end, threshold, initialScale, pressedScale;
        private final Runnable changed;
        private final Spring value, velocity, press, scaleX, scaleY;
        private boolean tracking, framePosted, waitingFrame, waiting;

        // 测速用的环：最近 20 个（时间, 位置）点
        private final float[] times = new float[GlassControlMath.VELOCITY_HISTORY], values = new float[GlassControlMath.VELOCITY_HISTORY];
        private final float[] fitT = new float[GlassControlMath.VELOCITY_HISTORY], fitV = new float[GlassControlMath.VELOCITY_HISTORY];
        private int head, count;
        private long base;

        Damped(float initial, float start, float end, float threshold, float initialScale, float pressedScale, Runnable changed) {
            this.start = start;
            this.end = end;
            this.threshold = threshold;
            this.initialScale = initialScale;
            this.pressedScale = pressedScale;
            this.changed = changed;
            Spring.Setter set = v -> changed.run();
            value = new Spring(initial, this::onValue).config(GlassControlMath.DRAG_VALUE_K, GlassControlMath.DRAG_VALUE_Z).eps(threshold);
            velocity = new Spring(0f, set).config(GlassControlMath.DRAG_VELOCITY_K, GlassControlMath.DRAG_VELOCITY_Z)
                    .eps(threshold * GlassControlMath.DRAG_VELOCITY_EPS_TIMES);
            press = new Spring(0f, set).config(GlassControlMath.DRAG_PRESS_K, GlassControlMath.DRAG_PRESS_Z).eps(GlassControlMath.DRAG_PRESS_EPS);
            scaleX = new Spring(initialScale, set).config(GlassControlMath.DRAG_SCALE_X_K, GlassControlMath.DRAG_SCALE_X_Z)
                    .eps(GlassControlMath.DRAG_SCALE_EPS);
            scaleY = new Spring(initialScale, set).config(GlassControlMath.DRAG_SCALE_Y_K, GlassControlMath.DRAG_SCALE_Y_Z)
                    .eps(GlassControlMath.DRAG_SCALE_EPS);
        }

        float value() {
            return value.value();
        }

        float progress() {
            return GlassControlMath.progress(value.value(), start, end);
        }

        float targetValue() {
            return value.target();
        }

        float pressProgress() {
            return press.value();
        }

        float scaleX() {
            return scaleX.value();
        }

        float scaleY() {
            return scaleY.value();
        }

        /** 每秒走了几个量程（平滑过的）。 */
        float velocity() {
            return velocity.value();
        }

        /** 有没有哪个量还在动。 */
        boolean running() {
            return value.running() || velocity.running() || press.running() || scaleX.running() || scaleY.running() || waiting || waitingFrame;
        }

        void press() {
            count = 0;                       // 清空测速
            press.to(1f);
            scaleX.to(pressedScale);
            scaleY.to(pressedScale);
        }

        /** 等一帧；之后珠子离目标不足“量程的 2.5%”了才放回去。按下并不会取消已经在等的这一次（原版如此）。 */
        void release() {
            waitingFrame = true;
            if (!framePosted) {
                framePosted = true;
                Choreographer.getInstance().postFrameCallback(this);
            }
        }

        @Override
        public void doFrame(long nanos) {
            framePosted = false;
            if (waitingFrame) {
                waitingFrame = false;
                waiting = true;
            }
            checkRelease();
        }

        private void checkRelease() {
            if (!waiting) return;
            float v = value.value(), t = value.target();
            if (v != t && !(Math.abs(v - t) < GlassControlMath.releaseThreshold(start, end))) return;
            waiting = false;
            press.to(0f);
            scaleX.to(initialScale);
            scaleY.to(initialScale);
        }

        /** 拖动时用：位置值去追 v，追的过程中每帧测速。 */
        void updateValue(float v) {
            boolean wasRunning = value.running();
            tracking = true;
            value.to(GlassControlMath.clamp(v, start, end));
            if (wasRunning) track();         // 原版打断一段正在跑的动画时，新的那段立刻先走“第 0 帧”，那一帧也测一次速
        }

        /** 点一下跳过去时用：鼓起来、滑过去、到站再瘪回去。不测速，所以没有“甩”的拉伸。 */
        void animateToValue(float v) {
            press();
            tracking = false;
            value.to(GlassControlMath.clamp(v, start, end));
            if (velocity.value() != 0f) velocity.to(0f);
            release();
        }

        /** 不带动画地放到某个值（初始化、外面直接改值时）。 */
        void snapTo(float v) {
            tracking = false;
            value.snap(GlassControlMath.clamp(v, start, end));
        }

        /** 宿主离开窗口：所有量直接跳到终点，不留在半路。 */
        void settle() {
            waiting = waitingFrame = false;
            tracking = false;
            count = 0;
            value.snap(value.target());
            velocity.snap(0f);
            press.snap(0f);
            scaleX.snap(initialScale);
            scaleY.snap(initialScale);
        }

        private void onValue(float v) {
            if (tracking) track();
            checkRelease();
            changed.run();
        }

        // ---- 测速（utils/DampedDragAnimation.kt:129-136；算法是 Compose 的 VelocityTracker：二次拟合）----

        private void track() {
            long now = System.nanoTime();
            if (count == 0) base = now;
            head = (head + 1) % times.length;
            times[head] = (now - base) / 1e6f;                 // 毫秒，带小数
            values[head] = value.value();
            if (count < times.length) count++;
            float range = end - start;
            velocity.to(range == 0f ? 0f : estimate() / range);
        }

        /** 现在的速度（位置 / 秒）。从最新的点往回看：超过 100 毫秒的不要；相邻两点隔了 40 毫秒以上，更早的也不要。 */
        private float estimate() {
            int n = 0, i = head;
            final float newest = times[head];
            float previous = newest;
            while (n < count) {
                float age = newest - times[i], gap = Math.abs(times[i] - previous);
                previous = times[i];
                if (age > GlassControlMath.VELOCITY_HORIZON_MS || gap > GlassControlMath.VELOCITY_STOPPED_MS) break;
                fitT[n] = -age;
                fitV[n] = values[i];
                n++;
                i = (i == 0 ? times.length : i) - 1;
            }
            if (n < GlassControlMath.VELOCITY_MIN_SAMPLES) return 0f;
            return GlassControlMath.lsq2Slope(fitT, fitV, n) * 1000f;
        }
    }

    // ================================================================= 开关和滑块的珠子

    /**
     * 配方（components/LiquidToggle.kt:145-200、LiquidSlider.kt:154-209；p = 按下进度）：
     *   形状 胶囊 40 × 24dp；按住放大到 1.5 倍（横竖两根弹簧），再叠“甩”的形变；
     *   效果链 模糊 8dp × (1 − p) → 折射（带宽、强度 × p，开色散）；表面 白 @ (1 − p)；
     *   亮边 环境高光，宽 0.5dp ÷ 1.5、模糊 0.25dp ÷ 1.5，透明度 p；外阴影 4dp、黑 5%、往下 4/6 dp；
     *   内阴影 半径 4dp × p、偏移往下一个半径、黑 15%，透明度 p；
     *   底图 = 页面 + 轨道那一层（绕珠子中心横向缩到 lerp(2/3, 倍数, p)、纵向缩到 lerp(0, 倍数, p)）。
     */
    static final class Thumb {
        private static final Paint RING = new Paint(Paint.ANTI_ALIAS_FLAG);

        static {
            RING.setStyle(Paint.Style.STROKE);
        }

        final GlassSurface glass;
        /** 轨道那一层：控件自己往里录；珠子透过自己看到的就是它。 */
        final GlassSource.Layer track;
        /** 轨道那一层上次录的时候用的那些数：没变就不重录（见类头 GlassTouch.Kept）。 */
        final Kept trackKept;
        private final View host;
        private final float lensHeight, lensAmount, shrinkTo, divisor;
        private float kx = GlassControlMath.SHRINK_START_X, ky = GlassControlMath.SHRINK_START_Y;
        private boolean edgeAlways;
        private int outline;

        Thumb(View host, GlassSource page, float lensHeight, float lensAmount, float shrinkTo, float flingDivisor) {
            this.host = host;
            this.lensHeight = lensHeight;
            this.lensAmount = lensAmount;
            this.shrinkTo = shrinkTo;
            this.divisor = flingDivisor;
            track = new GlassSource.Layer(host);
            GlassSource shrunk = new GlassSource.Wrap(track) {
                @Override
                public boolean draw(Canvas c, GlassSurface g) {
                    c.save();
                    c.scale(kx, ky, g.width() / 2f, g.height() / 2f);      // 绕珠子中心缩，和原版 DrawScope.scale 一样
                    boolean ok = inner.draw(c, g);
                    c.restore();
                    return ok;
                }

                @Override
                protected int key(float[] out, int at) {
                    out[at++] = kx;
                    out[at++] = ky;
                    return at;
                }
            };
            // 没给页面的来源（纯色面上）：只看自己的轨道，轨道以外是透的，和“垫一块纯色再折射”算出来一样
            glass = new GlassSurface(host, page == null ? shrunk : GlassSource.stack(page, shrunk));
            glass.capsule()
                    .highlight(GlassSurface.AMBIENT, Ui.dpf(0.5f) / GlassControlMath.THUMB_HIGHLIGHT_SHRINK,
                            Ui.dpf(0.25f) / GlassControlMath.THUMB_HIGHLIGHT_SHRINK)
                    .highlightAlpha(0f)
                    .shadow(Ui.dpf(GlassControlMath.THUMB_SHADOW_DP), GlassControlMath.THUMB_SHADOW)
                    .surface(Color.WHITE)
                    .fallback(0xDBFFFFFF);          // 画不了玻璃时珠子还是白的
            trackKept = new Kept(track, glass, 16);
            glass.onFront((c, g) -> {
                if ((outline >>> 24) == 0) return;
                RING.setColor(outline);
                RING.setStrokeWidth(Math.max(1f, Ui.dp(1)) * 2f);
                c.drawPath(g.outline(), RING);      // 沿珠子自己的轮廓描；线宽两倍，外面一半被形状裁掉
            });
        }

        /** 显形用（原版没有）：贴着珠子内沿加一圈 1dp 的细边；0 = 不要。 */
        void outline(int argb) {
            if (outline == argb) return;
            outline = argb;
            host.invalidate();
        }

        /** 宿主离开窗口：放掉轨道那一层录的东西，下次一定重录。 */
        void discardTrack() {
            track.discard();
            trackKept.forget();
        }

        /** 显形用（原版没有）：环境高光平时也亮着（原版只在按住时才显出来）。调完要再 sync 一次。 */
        void edgeAlways(boolean on) {
            edgeAlways = on;
        }

        /** 按现在的动画状态把珠子摆好。(x, y) 是珠子没放大时左上角在宿主视图里的位置。 */
        void sync(Damped d, float x, float y, float w, float h) {
            final float p = GlassControlMath.clamp(d.pressProgress(), 0f, 1f);
            glass.bounds(x, y, w, h);
            glass.scale(GlassControlMath.flingScaleX(d.scaleX(), d.velocity(), divisor),
                    GlassControlMath.flingScaleY(d.scaleY(), d.velocity(), divisor));
            glass.blur(Ui.dpf(GlassControlMath.THUMB_BLUR_DP) * (1f - p));
            glass.lens(lensHeight * p, lensAmount * p, false, true);
            glass.highlightAlpha(edgeAlways ? 1f : p);
            glass.innerShadow(Ui.dpf(GlassControlMath.THUMB_INNER_SHADOW_DP) * p).innerShadowAlpha(p);
            glass.surface(GlassControlMath.withAlpha(Color.WHITE, 1f - p));
            final float nx = GlassControlMath.shrinkX(p, shrinkTo), ny = GlassControlMath.shrinkY(p, shrinkTo);
            if (nx != kx || ny != ky) {
                kx = nx;
                ky = ny;
                host.invalidate();       // 重画时玻璃会发现这两个数变了，自己重录
            }
        }
    }

    // ================================================================= 读屏

    static final class Access extends AccessibilityNodeProvider {
        interface Model {
            /** 有几块（开关、滑块、按钮是 1；标签栏是格数）。 */
            int parts();

            /** 第 part 块看得见的范围，宿主视图自己的坐标（像素）。 */
            void bounds(int part, Rect out);

            /** 往 info 里填：类名、文字、状态（选中 / 开着 / 量程）、能做的动作。位置和焦点已经填好了。 */
            void describe(int part, AccessibilityNodeInfo info);

            /** 读屏要求做一个动作（点一下、往前拨一格…）。做了返回 true。 */
            boolean perform(int part, int action, Bundle args);
        }

        private static final Rect BOX = new Rect();
        private static final int[] AT = new int[2];

        private final View host;
        private final Model model;
        private int focused = -1, hovered = -1;

        Access(View host, Model model) {
            this.host = host;
            this.model = model;
        }

        private AccessibilityManager manager() {
            return host.getContext().getSystemService(AccessibilityManager.class);
        }

        /** 读屏的“摸着找”开着没有。没开的时候悬停事件照平常走。 */
        boolean exploring() {
            AccessibilityManager m = manager();
            return m != null && m.isEnabled() && m.isTouchExplorationEnabled();
        }

        @Override
        public AccessibilityNodeInfo createAccessibilityNodeInfo(int id) {
            if (id == HOST_VIEW_ID) {
                // 视图自己只是个壳：不可点、没有文字，下面挂着看得见的那几块
                AccessibilityNodeInfo info = new AccessibilityNodeInfo(host);
                host.onInitializeAccessibilityNodeInfo(info);
                info.setClassName(View.class.getName());
                info.setText(null);
                info.setContentDescription(null);
                info.setClickable(false);
                info.setLongClickable(false);
                info.setFocusable(false);
                info.setCheckable(false);
                info.removeAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK);
                info.removeAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_LONG_CLICK);
                for (int i = 0, n = model.parts(); i < n; i++) info.addChild(host, i);
                return info;
            }
            if (id < 0 || id >= model.parts()) return null;
            AccessibilityNodeInfo info = new AccessibilityNodeInfo(host, id);
            info.setPackageName(host.getContext().getPackageName());
            info.setParent(host);
            info.setEnabled(host.isEnabled());
            info.setVisibleToUser(host.isShown());
            model.bounds(id, BOX);
            host.getLocationOnScreen(AT);
            BOX.offset(AT[0], AT[1]);
            info.setBoundsInScreen(BOX);
            info.setAccessibilityFocused(focused == id);
            info.addAction(focused == id ? AccessibilityNodeInfo.AccessibilityAction.ACTION_CLEAR_ACCESSIBILITY_FOCUS
                    : AccessibilityNodeInfo.AccessibilityAction.ACTION_ACCESSIBILITY_FOCUS);
            model.describe(id, info);
            return info;
        }

        @Override
        public boolean performAction(int id, int action, Bundle args) {
            if (id == HOST_VIEW_ID) return host.performAccessibilityAction(action, args);
            if (id < 0 || id >= model.parts()) return false;
            if (action == AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS) {
                if (focused == id) return false;
                if (focused != -1) send(focused, AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUS_CLEARED);
                focused = id;
                host.invalidate();
                send(id, AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED);
                return true;
            }
            if (action == AccessibilityNodeInfo.ACTION_CLEAR_ACCESSIBILITY_FOCUS) {
                if (focused != id) return false;
                focused = -1;
                host.invalidate();
                send(id, AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUS_CLEARED);
                return true;
            }
            return host.isEnabled() && model.perform(id, action, args);
        }

        /** 第 part 块的状态变了：让读屏重读。 */
        void changed(int part) {
            send(part, AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED);
        }

        /** 第 part 块被选中了 / 它的值变了（滑块、标签用：读屏听到这个会把新的值念出来）。 */
        void selected(int part) {
            send(part, AccessibilityEvent.TYPE_VIEW_SELECTED);
        }

        /** 第 part 块被点了一下。 */
        void clicked(int part) {
            send(part, AccessibilityEvent.TYPE_VIEW_CLICKED);
        }

        private void send(int part, int type) {
            AccessibilityManager m = manager();
            ViewParent parent = host.getParent();
            if (m == null || !m.isEnabled() || parent == null || part < 0 || part >= model.parts()) return;
            AccessibilityEvent e = new AccessibilityEvent(type);
            e.setPackageName(host.getContext().getPackageName());
            e.setEnabled(host.isEnabled());
            e.setSource(host, part);
            if (type == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) e.setContentChangeTypes(AccessibilityEvent.CONTENT_CHANGE_TYPE_UNDEFINED);
            parent.requestSendAccessibilityEvent(host, e);
        }

        /**
         * “摸着找”的时候手指在视图上面挪：落在哪一块上就报哪一块，落在透明留边上返回 false（事件漏给下面的视图，就像这里什么都没有）。
         * 视图的 dispatchHoverEvent 里调。
         */
        boolean hover(MotionEvent e) {
            final int action = e.getActionMasked();
            if (action == MotionEvent.ACTION_HOVER_EXIT) {
                if (hovered == -1) return false;
                hover(-1);
                return true;
            }
            if (action != MotionEvent.ACTION_HOVER_ENTER && action != MotionEvent.ACTION_HOVER_MOVE) return false;
            final int x = (int) e.getX(), y = (int) e.getY();
            int at = -1;
            for (int i = 0, n = model.parts(); i < n; i++) {
                model.bounds(i, BOX);
                if (BOX.contains(x, y)) {
                    at = i;
                    break;
                }
            }
            hover(at);
            return at != -1;
        }

        private void hover(int part) {
            if (hovered == part) return;
            final int old = hovered;
            hovered = part;
            if (part != -1) send(part, AccessibilityEvent.TYPE_VIEW_HOVER_ENTER);
            if (old != -1) send(old, AccessibilityEvent.TYPE_VIEW_HOVER_EXIT);
        }
    }

    // ================================================================= 水波纹

    private static final int[] PRESSED = {android.R.attr.state_pressed, android.R.attr.state_enabled};
    private static final int[] RELEASED = {android.R.attr.state_enabled};

    /**
     * 原版的水波纹就是 Material 的那一个，只定了透明度：按下 10%（Ripple.kt:56-65）；颜色是浅色主题黑、深色主题白（MainContent.kt:32-34）。
     * 这里用安卓自带的 RippleDrawable（Compose 在安卓上画的也是它）。mask 决定波纹被裁成什么形状，颜色随便，一般给一块白色的圆角色块。
     * 用法（自己画、自己管状态的时候）：ripple.setCallback(视图)，视图的 verifyDrawable 认它；按下 pressed(ripple, x, y)，松手 released(ripple)。
     */
    static RippleDrawable ripple(Drawable mask) {
        return new RippleDrawable(ColorStateList.valueOf(Ui.dark ? 0x1AFFFFFF : 0x1A000000), null, mask);
    }

    static void pressed(RippleDrawable ripple, float x, float y) {
        ripple.setHotspot(x, y);
        ripple.setState(PRESSED);
    }

    static void released(RippleDrawable ripple) {
        ripple.setState(RELEASED);
    }
}
