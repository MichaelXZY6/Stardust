package dev.xiao.stardust;

import android.app.Activity;
import android.app.Application;
import android.graphics.Bitmap;
import android.graphics.Outline;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.NinePatchDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.PixelCopy;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.Window;
import android.view.WindowManager;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayDeque;
import java.util.ArrayList;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

/**
 * 微信弹出来的每一扇小窗——长按消息的菜单、右上角加号菜单、确认对话框、底部弹出的面板——的面板换成玻璃。
 *
 * 不认微信的类名：挂在系统“加一扇窗”的入口上，凡是这个进程新开的、不是整页的窗都过一遍；
 * 在窗里找“面板”（最外面那个带不透明底的大块），把它的底换成一块玻璃，里面的字、图标、按钮都是微信原来的。
 *
 * 玻璃后面的画面：弹窗是另一扇窗，看不到页面的视图，所以在弹窗出现的那一刻给它背后的页面截一张图（只截微信自己的窗，
 * 不出进程，弹窗关了就放掉），按屏幕位置对齐当底图（引擎的 GlassShot）。窗背后带压暗的，底图上补同样深的压暗。
 */
final class Popups {
    private Popups() {}

    /** 窗的种类：弹出菜单（长按菜单、加号菜单）、对话框、别的（不碰）。 */
    static final int OTHER = 0, MENU = 1, DIALOG = 2;
    private static Popup pending;
    private static final java.util.WeakHashMap<View, Popup> BY_ROOT = new java.util.WeakHashMap<>();

    static int kindOf(View root, WindowManager.LayoutParams wl) {
        // 只认普通弹出菜单（1000）和对话框（2）。整页（1）、文字选择的把手和浮动工具条（1002、1005）、系统级的窗都不碰
        if (wl.type == WindowManager.LayoutParams.TYPE_APPLICATION_PANEL
                && root.getClass().getName().equals("android.widget.PopupWindow$PopupDecorView")) {
            // 长按说话时铺满全屏的那层录音浮层也是这种窗，但它不是菜单：里面的声波和圆弧每一帧都在动，
            // 给它上玻璃、截底图、加进场动画会把录音拖得很卡（2026-12-04 真机上出过）。认出来就整个不碰
            if (overlay(root, wl)) return OTHER;
            return MENU;
        }
        if (wl.type == WindowManager.LayoutParams.TYPE_APPLICATION) return DIALOG;
        return OTHER;
    }

    /** 是不是功能浮层而不是菜单：录音浮层（里面有微信语音那一套的视图），或者铺满全屏却还没内容的窗。 */
    static boolean overlay(View root, WindowManager.LayoutParams wl) {
        final boolean full = wl.width == WindowManager.LayoutParams.MATCH_PARENT && wl.height == WindowManager.LayoutParams.MATCH_PARENT;
        final ArrayDeque<View> q = new ArrayDeque<>();
        q.add(root);
        int seen = 0;
        while (!q.isEmpty() && seen++ < 400) {
            final View v = q.poll();
            final String n = v.getClass().getName();
            if (n.startsWith("com.tencent.mm.transvoice.") || n.contains(".voice.") && n.startsWith("com.tencent.mm.")) {
                Main.i("popup: voice recording overlay, left alone");
                return true;
            }
            if (v instanceof ViewGroup) {
                final ViewGroup g = (ViewGroup) v;
                for (int i = 0; i < g.getChildCount(); i++) q.add(g.getChildAt(i));
            }
        }
        if (full && seen <= 2) return true;        // 铺满全屏却还是空的：内容以后才填，不知道是什么，不碰
        return false;
    }

    /** 现在最上面的那一页（截它当弹窗的底图）。 */
    static Activity top;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    static void hook(Application app) {
        app.registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
            @Override public void onActivityResumed(Activity a) { top = a; Volume.Tilt.resume(); Send.resumed(); TopPlus.warm(a); TopBar.resumed(a); }
            @Override public void onActivityDestroyed(Activity a) { if (top == a) top = null; }
            @Override public void onActivityCreated(Activity a, Bundle b) {}
            @Override public void onActivityStarted(Activity a) {}
            @Override public void onActivityPaused(Activity a) { Volume.Tilt.pause(); }
            @Override public void onActivityStopped(Activity a) {}
            @Override public void onActivitySaveInstanceState(Activity a, Bundle b) {}
        });
        try {
            Class<?> g = Class.forName("android.view.WindowManagerGlobal");
            XposedBridge.hookAllMethods(g, "addView", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam p) {
                    pending = null;
                    try {
                        if (p.args.length < 2 || !(p.args[0] instanceof View) || !(p.args[1] instanceof WindowManager.LayoutParams)) return;
                        View root = (View) p.args[0];
                        WindowManager.LayoutParams wl = (WindowManager.LayoutParams) p.args[1];
                        int kind = kindOf(root, wl);
                        if (kind == OTHER) return;
                        Ui.sync(root.getContext());
                        Popup pop = new Popup(root, wl, kind);
                        pop.prepare();
                        pending = pop;
                    } catch (Throwable t) {
                        Main.w("popup: " + t);
                    }
                }

                @Override
                protected void afterHookedMethod(MethodHookParam p) {
                    Popup pop = pending;
                    pending = null;
                    try {
                        if (pop == null || p.hasThrowable()) return;
                        BY_ROOT.put(pop.root, pop);
                        pop.start();
                    } catch (Throwable t) {
                        Main.w("popup: " + t);
                    }
                }
            });
            XposedBridge.hookAllMethods(g, "updateViewLayout", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam p) {
                    try {
                        if (p.args.length < 2 || !(p.args[1] instanceof WindowManager.LayoutParams)) return;
                        Popup pop = BY_ROOT.get(p.args[0]);
                        if (pop != null) pop.again((WindowManager.LayoutParams) p.args[1]);
                    } catch (Throwable t) {
                        Main.w("popup: update hook: " + t);
                    }
                }
            });
            // 弹出菜单收起：先放我们自己的收起动画，放完再真的关
            XposedBridge.hookAllMethods(android.widget.PopupWindow.class, "dismiss", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam p) {
                    try {
                        final android.widget.PopupWindow w = (android.widget.PopupWindow) p.thisObject;
                        Object decor = de.robv.android.xposed.XposedHelpers.getObjectField(w, "mDecorView");
                        final Popup pop = decor == null ? null : BY_ROOT.get(decor);
                        if (pop == null || pop.kind != MENU || pop.exitDone || !pop.entered) return;
                        TopPlus.close(pop.plus);                // 加号菜单：影子缩回加号（只是添一段，不拦、不拖这次关）
                        // 默认不再拦：把“关菜单”往后拖，会让微信“菜单关了”的收尾排到它后面那一步（比如弹确认框、删消息）之后才跑，
                        // 怀疑就是它让“删掉的消息还留在聊天页上”。pop.exit 设 1 可以临时恢复收起动画做对比
                        if (Tune.f("pop.exit", 0f) < 0.5f) return;
                        p.setResult(null);                      // 这一次先不关
                        if (pop.exiting) return;
                        pop.exit(() -> {
                            pop.exitDone = true;
                            try {
                                w.dismiss();
                            } catch (Throwable t) {
                                Main.w("popup: late dismiss: " + t);
                            }
                        });
                    } catch (Throwable t) {
                        Main.w("popup: dismiss hook: " + t);
                    }
                }
            });
        } catch (Throwable t) {
            Main.w("popup hook failed: " + t);
        }
    }

    /** 一扇弹窗。 */
    private static final class Popup implements ViewTreeObserver.OnGlobalLayoutListener, View.OnAttachStateChangeListener,
            View.OnLayoutChangeListener {
        final View root;
        final WindowManager.LayoutParams wl;
        final GlassShot shot = new GlassShot();
        Bitmap bitmap;
        View panel;
        Pieces pieces;
        boolean done, logged;
        int tries;
        final int kind;
        int pad, animStyle;
        boolean entered, exiting, exitDone, plain;
        /** 这扇是主页右上角加号的菜单时：那一次点开记下的东西（见 TopPlus）。 */
        TopPlus.Card plus;
        /** 加号菜单那块被拿掉的底色（窗拆掉时还回去）；给背后的页面截过图没有。 */
        Drawable plusBack;
        boolean captured;
        int setX, setY;
        /** 没有独立底板的对话框（整块自己画的那种）：被抠掉底色的那一层、它的底色、面板在宿主里的范围。 */
        View keyed;
        int keyColor;
        android.graphics.RectF box;
        float[] base;
        /**
         * dark：这块面板用深色玻璃（跟系统）。inky：浅色模式下，面板原来是深底白字的（长按消息的菜单、右上角加号的菜单）——
         * 玻璃用浅的，里面微信的白字、白图标改成深色。（作者 2026-12-06：先试过“这种面板白天也用深色玻璃”，他不要：
         * “你就不可以把那微信的按钮图标改成黑色吗”“做好夜间模式和白天模式的适配”。）toneKnown = 面板原来的底色认得出来。
         */
        boolean dark, toneKnown, inky, darkKind;
        int inkedText, inkedIcons, inkedByApi;
        boolean inkNoted, inkWatching;
        /** 看过的图标：当时的那张图、是不是我们上的色（下一帧图没换就不用再画一遍小图来认）。 */
        final java.util.WeakHashMap<View, Object[]> inkSeen = new java.util.WeakHashMap<>();

        Popup(View root, WindowManager.LayoutParams wl, int kind) {
            this.root = root;
            this.wl = wl;
            this.kind = kind;
        }

        /**
         * 窗还没加上去之前：系统（微信）给它配的进出场动画关掉，换我们自己的。
         * 弹出菜单四周各留一圈透明的边，窗跟着大一圈、内容在屏幕上的位置不变：回弹冲过头的那一点、玻璃的外阴影才有地方画，
         * 不然会被窗的边切掉。
         */
        void prepare() {
            if (kind == DIALOG && (wl.height == ViewGroup.LayoutParams.MATCH_PARENT || wl.width == ViewGroup.LayoutParams.MATCH_PARENT)) {
                plain = true;             // 铺满整屏的对话框（底部滑上来的面板）：它自己有滑上来的动画，进出场不碰，只换玻璃
                return;
            }
            animStyle = wl.windowAnimations;
            wl.windowAnimations = 0;
            if (kind == DIALOG) {
                // 对话框：内容区四周留一圈透明的边，窗跟着大一圈、还是居中。回弹冲过头的那一点和玻璃的阴影有地方画
                View content = root.findViewById(android.R.id.content);
                int want = Ui.dp(Tune.f("dlg.pad", 14f));
                if (want > 0 && content instanceof ViewGroup && content != root && content.getPaddingLeft() == 0 && content.getPaddingTop() == 0
                        && content.getPaddingRight() == 0 && content.getPaddingBottom() == 0) {
                    pad = want;
                    content.setPadding(pad, pad, pad, pad);
                    for (View v = content; v instanceof ViewGroup; v = v.getParent() instanceof View ? (View) v.getParent() : null) {
                        ((ViewGroup) v).setClipChildren(false);
                        ((ViewGroup) v).setClipToPadding(false);
                        if (v == root) break;
                    }
                    if (wl.width > 0) wl.width += 2 * pad;
                    if (wl.height > 0) wl.height += 2 * pad;
                }
                return;
            }
            if (kind == MENU && wl.width != ViewGroup.LayoutParams.MATCH_PARENT && wl.height != ViewGroup.LayoutParams.MATCH_PARENT
                    && root.getPaddingLeft() == 0 && root.getPaddingTop() == 0) {
                pad = Ui.dp(Tune.f("pop.pad", 14f));
                root.setPadding(pad, pad, pad, pad);
                if (root instanceof ViewGroup) ((ViewGroup) root).setClipToPadding(false);
                if (wl.width > 0) wl.width += 2 * pad;
                if (wl.height > 0) wl.height += 2 * pad;
                final int g = wl.gravity & android.view.Gravity.HORIZONTAL_GRAVITY_MASK, v = wl.gravity & android.view.Gravity.VERTICAL_GRAVITY_MASK;
                if (g != android.view.Gravity.CENTER_HORIZONTAL) wl.x -= pad;
                if (v != android.view.Gravity.CENTER_VERTICAL) wl.y -= pad;
                setX = wl.x;
                setY = wl.y;
                // 留出来的那一圈点了也算点在外面：照样收起
                root.setOnTouchListener((view, e) -> {
                    if (e.getActionMasked() != android.view.MotionEvent.ACTION_DOWN) return false;
                    float x = e.getX(), y = e.getY();
                    if (x >= pad && y >= pad && x < view.getWidth() - pad && y < view.getHeight() - pad) return false;
                    try {
                        Object w = de.robv.android.xposed.XposedHelpers.getObjectField(view, "this$0");
                        if (w instanceof android.widget.PopupWindow) ((android.widget.PopupWindow) w).dismiss();
                    } catch (Throwable t) {
                        Main.w("popup: outside tap: " + t);
                    }
                    return true;
                });
            }
        }

        /**
         * 微信后来又挪了这扇菜单（跟着锚点重新对位）：它给的位置是不带留边的，系统动画也会被它重新配上——再照 prepare 的办法补一遍。
         */
        void again(WindowManager.LayoutParams p) {
            if (kind != MENU || plain) return;
            p.windowAnimations = 0;
            if (pad == 0 || (p.x == setX && p.y == setY)) return;
            final int g = p.gravity & android.view.Gravity.HORIZONTAL_GRAVITY_MASK, v = p.gravity & android.view.Gravity.VERTICAL_GRAVITY_MASK;
            if (g != android.view.Gravity.CENTER_HORIZONTAL) p.x -= pad;
            if (v != android.view.Gravity.CENTER_VERTICAL) p.y -= pad;
            setX = p.x;
            setY = p.y;
        }

        void start() {
            root.addOnAttachStateChangeListener(this);
            if (root.isAttachedToWindow()) onViewAttachedToWindow(root);
            if (kind == DIALOG && animStyle != 0) {
                // 对话框：进场用我们的，收起还用微信原来的（进场放完把它原来的动画样式还回去）
                root.postDelayed(() -> {
                    try {
                        if (!root.isAttachedToWindow()) return;
                        wl.windowAnimations = animStyle;
                        ((WindowManager) root.getContext().getSystemService(android.content.Context.WINDOW_SERVICE)).updateViewLayout(root, wl);
                    } catch (Throwable t) {
                        Main.w("popup: restore exit animation: " + t);
                    }
                }, 450);
            }
        }

        /** 跟着动的那一层：窗里的内容（根下面第一个孩子）；没有就是根自己。 */
        View body() {
            if (root instanceof ViewGroup && ((ViewGroup) root).getChildCount() > 0) return ((ViewGroup) root).getChildAt(0);
            return root;
        }

        /**
         * 进场：从“长出来的那个点”由小弹到大，冲过头一点再回来（duang），同时淡入。
         * 长出来的点：菜单带小箭头的，就是箭头尖；没有箭头的，靠屏幕哪个角就从哪个角；对话框从正中。
         */
        void enter() {
            if (entered || plain) return;
            final View b = body();
            if (b.getWidth() <= 0 || b.getHeight() <= 0) return;
            entered = true;
            float px = b.getWidth() / 2f, py = b.getHeight() / 2f;
            float from = 0.86f, k = Tune.f("pop.k", 420f), z = Tune.f("pop.z", 0.62f);
            if (kind == MENU) {
                from = Tune.f("pop.from", 0.55f);
                int[] at = new int[2];
                b.getLocationOnScreen(at);
                android.util.DisplayMetrics dm = b.getResources().getDisplayMetrics();
                View arrow = arrow(b);
                // 主页右上角加号的菜单：另有一套“加号自己长成卡片”的动画（TopPlus）。带箭头的要箭头指着那个按钮才算
                float arrowX = Float.NaN;
                if (arrow != null) {
                    int[] aat = new int[2];
                    arrow.getLocationOnScreen(aat);
                    arrowX = aat[0] + arrow.getWidth() / 2f;
                }
                plus = TopPlus.open(root, b, arrowX);
                if (plus != null) return;
                if (arrow != null) {
                    android.graphics.RectF r = new android.graphics.RectF();
                    V.rectIn(arrow, b, r);
                    px = r.centerX();
                    py = r.centerY() < b.getHeight() / 2f ? 0f : b.getHeight();
                } else {
                    int edge = Ui.dp(40);
                    if (at[0] + b.getWidth() > dm.widthPixels - edge) px = b.getWidth() - Ui.dpf(24);
                    else if (at[0] < edge) px = Ui.dpf(24);
                    py = at[1] + b.getHeight() / 2f < dm.heightPixels / 2f ? 0f : b.getHeight();
                }
            } else if (pad == 0) {
                z = 0.8f;                 // 对话框的窗和内容一样大，冲过头会被窗边切掉：回弹收着点
            }
            b.setPivotX(px);
            b.setPivotY(py);
            GlassSurface.motion(root);
            Spring.of(b, Spring.SCALE).config(k, z).fromTo(from, 1f);
            // 淡入放在窗的根上，不放在内容那一层：半透明的一层是先画到一张和它一样大的离屏图上再贴出来的，
            // 画在它外面的玻璃阴影会被这张图的边切成方的——动画那一小会儿面板四角外面是一圈方的灰（作者 2026-12-06：“动画过程中的还在”）。
            // 根四周留着一圈透明的边，阴影在它里面。
            b.setAlpha(1f);
            Spring.of(root, Spring.ALPHA).config(520f, 1f).fromTo(0f, 1f);
        }

        /** 菜单上下那个小三角（指着被长按的那条消息）。 */
        View arrow(View b) {
            return V.find(b, v -> v != b && v.getVisibility() != View.GONE && v instanceof android.widget.ImageView
                    && v.getHeight() > 0 && v.getHeight() <= Ui.dp(12) && v.getWidth() <= Ui.dp(28)
                    && v.getParent() instanceof android.widget.LinearLayout && ((View) v.getParent()).getHeight() > Ui.dp(60));
        }

        /** 收起：很快地缩回去、淡出，放完调 end。 */
        void exit(final Runnable done) {
            exiting = true;
            final boolean[] ran = {false};
            final Runnable end = () -> {
                if (ran[0]) return;
                ran[0] = true;
                done.run();
            };
            final View b = body();
            GlassSurface.motion(root);
            Spring.of(b, Spring.SCALE).snap(b.getScaleX());
            Spring.of(root, Spring.ALPHA).snap(root.getAlpha());
            b.animate().cancel();
            b.animate().scaleX(0.82f).scaleY(0.82f).setDuration((long) Tune.f("pop.out", 130f))
                    .setInterpolator(new android.view.animation.AccelerateInterpolator(1.4f)).withEndAction(end).start();
            if (root != b) {
                root.animate().cancel();
                root.animate().alpha(0f).setDuration((long) Tune.f("pop.out", 130f)).setInterpolator(new android.view.animation.AccelerateInterpolator(1.4f)).start();
            } else b.animate().alpha(0f);
            root.postDelayed(end, 400);      // 兜底：动画万一没放完（窗被别人先拆了），也一定走到 end
        }

        /** 给背后的页面截一张图。带磨砂时缩一半存（反正要糊，省四分之三的内存）。 */
        void capture() {
            final Activity a = top;
            if (a == null) return;
            final Window w = a.getWindow();
            final View decor = w == null ? null : w.peekDecorView();
            if (decor == null || decor.getWidth() <= 0 || decor.getHeight() <= 0 || !decor.isAttachedToWindow()) return;
            final int k = 1;      // 截原大的：糊得很轻（5dp），缩一半再放大那层糊就看得出来了
            try {
                final Bitmap b = Bitmap.createBitmap(decor.getWidth() / k, decor.getHeight() / k, Bitmap.Config.ARGB_8888);
                PixelCopy.request(w, b, result -> {
                    if (result != PixelCopy.SUCCESS || done && panel == null) {
                        b.recycle();
                        return;
                    }
                    bitmap = b;
                    if ((wl.flags & WindowManager.LayoutParams.FLAG_DIM_BEHIND) != 0 && wl.dimAmount > 0f)
                        shot.setDim(Ui.alpha(0xFF000000, wl.dimAmount));
                    shot.set(b, k, k);
                }, MAIN);
            } catch (Throwable t) {
                Main.w("popup: capture failed: " + t);
            }
        }

        @Override
        public void onViewAttachedToWindow(View v) {
            root.getViewTreeObserver().addOnGlobalLayoutListener(this);
        }

        @Override
        public void onViewDetachedFromWindow(View v) {
            done = true;
            TopPlus.detached(plus);
            if (plusBack != null && panel != null) panel.setBackground(plusBack);
            plusBack = null;
            if (pieces != null) pieces.release();
            shot.clear();
            if (bitmap != null && !bitmap.isRecycled()) bitmap.recycle();
            bitmap = null;
        }

        @Override
        public void onGlobalLayout() {
            if (root.getWidth() <= 0 || root.getHeight() <= 0) return;
            if (!logged) {
                logged = true;
                Probe.note(root, wl);
            }
            if (!entered) {
                try {
                    enter();
                } catch (Throwable t) {
                    Main.w("popup: enter failed", t);
                }
            }
            // 给背后的页面截图：挪到认完“是不是右上角加号菜单”之后——那张菜单的玻璃在页面上，用不着截图（省掉整页拍一张）
            if ((entered || plain) && plus == null && !captured) {
                captured = true;
                capture();
            }
            if (panel != null || tries > 6) return;
            tries++;
            try {
                Ui.sync(root.getContext());
                dress();
                if (panel == null && tries <= 4) root.postDelayed(() -> {
                    if (!done && panel == null && root.isAttachedToWindow()) onGlobalLayout();
                }, 90);
            } catch (Throwable t) {
                tries = 99;
                Main.w("popup: dress failed", t);
            }
        }

        /** 找面板、换玻璃。 */
        void dress() {
            View p = findPanel();
            if (p == null) {
                if (kind == DIALOG && !plain) dressKeyed();
                return;
            }
            panel = p;
            if (plus != null) {
                // 右上角加号菜单：玻璃是页面上那张会长大的卡片（TopPlus），这里只把微信的底色拿掉，里面的行照旧收拾
                plusBack = p.getBackground();
                p.setBackground(null);
                p.setElevation(0f);
                clear(p, 0);
                tidyMenu(p);
                inky = !Ui.dark;
                inkSoon();
                TopPlus.fit(plus, p);
                Main.i("popup: plus menu, panel " + p.getClass().getName() + " made clear");
                return;
            }
            base = radiiOf(p.getBackground());
            final int back = colorOf(p.getBackground());
            toneKnown = (back >>> 24) >= 0x80;
            dark = Ui.dark;
            inky = !Ui.dark && (toneKnown ? luma(back) < 110f : true);       // 底色认不出来的：里面有白字就改（ink 里逐个看）
            pieces = new Pieces(p, shot);
            pieces.tone(dark);
            p.setBackground(pieces);
            p.setClipToOutline(false);
            p.setElevation(0f);                         // 系统的高度阴影照的是原来那块实心底，玻璃自己有阴影
            unclip(p);
            p.addOnLayoutChangeListener(this);
            place();
            clear(p, 0);
            if (kind == MENU) tidyMenu(p);
            inkSoon();
            Main.i("popup: glass on " + p.getClass().getName() + " " + p.getWidth() + "x" + p.getHeight()
                    + " in window " + wl.getTitle() + (dark ? " dark" : " light") + (toneKnown ? " (panel was #" + Integer.toHexString(back) + ")" : " (panel colour unknown)"));
        }

        /**
         * 面板往上到窗的每一层都别裁孩子：玻璃的外阴影画在面板外面，被哪一层裁了，面板四个圆角外面就剩一圈方的灰
         * （深色模式下看不出来，浅色模式下像一圈没抠干净的黑边）。窗四周本来就留了一圈透明的边给它。
         */
        void unclip(View p) {
            for (android.view.ViewParent v = p.getParent(); v instanceof ViewGroup; v = v.getParent()) {
                ((ViewGroup) v).setClipChildren(false);
                ((ViewGroup) v).setClipToPadding(false);
                if (v == root) break;
            }
        }

        /** 现在改一遍，过一会儿再改两遍：里面的字和图标可能晚一步才排出来，微信也可能后填颜色。 */
        void inkSoon() {
            if (!inky) return;
            ink();
            // 菜单开着的时候每一帧开画前都核对一遍：微信重排、重填一行的时候会把字和图标的颜色改回白的
            // （2026-12-06 日志：主页加号那张四五行的菜单，头 0.4 秒里字被改回去一次、图标两次）
            if (!inkWatching) {
                inkWatching = true;
                final ViewTreeObserver o = root.getViewTreeObserver();
                o.addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener() {
                    @Override
                    public boolean onPreDraw() {
                        if (done || !inky || !root.isAttachedToWindow()) {
                            final ViewTreeObserver now = root.getViewTreeObserver();
                            if (now.isAlive()) now.removeOnPreDrawListener(this);
                            inkWatching = false;
                            return true;
                        }
                        ink();
                        return true;
                    }
                });
            }
            root.postDelayed(() -> {
                if (!inkNoted && !done) {
                    inkNoted = true;
                    TopPlus.note("popup: light mode, panel was dark: " + inkedText + " text(s) and " + inkedIcons + " icon(s) turned dark ("
                            + inkedByApi + " icon(s) by setIconColor)");
                }
            }, 380);
        }

        /** 浅色模式下，原来深底白字的面板：白字、白图标改成深色。自己带彩色或深色底的一块（绿色按钮）上面的白字是对的，不动。 */
        void ink() {
            if (!inky || done || panel == null || Ui.dark) return;
            // 底色认不出来的面板：里面头一行字是白的才算“深底白字”那一种（认定一次就算数，后面排出来的白字照改）；
            // 头一行字是深色的是普通的浅色面板，上面绿色按钮的白字不能动
            if (!toneKnown && plus == null && !darkKind) {
                if (!lightText(panel)) return;
                darkKind = true;
            }
            try {
                ink(panel, 0);
            } catch (Throwable t) {
                inky = false;
                Main.w("popup: ink failed", t);
            }
        }

        private void ink(View v, int depth) {
            if (v.getVisibility() != View.VISIBLE || depth > 16) return;
            if (v != panel) {
                final int c = colorOf(v.getBackground());
                if ((c >>> 24) >= 0x80 && (colorful(c) || luma(c) < 110f)) return;
            }
            if (v instanceof android.widget.TextView) {
                final android.widget.TextView tv = (android.widget.TextView) v;
                final int col = tv.getCurrentTextColor();
                if ((col >>> 24) > 0x50 && !colorful(col) && luma(col) > 150f) {
                    tv.setTextColor(Ui.alpha(0xFF000000, (col >>> 24) / 255f * 0.9f));
                    inkedText++;
                }
                return;
            }
            if (v instanceof android.widget.ImageView) {
                inkIcon((android.widget.ImageView) v);
                return;
            }
            if (v instanceof ViewGroup) {
                final ViewGroup g = (ViewGroup) v;
                for (int i = 0; i < g.getChildCount(); i++) ink(g.getChildAt(i), depth + 1);
            }
        }

        private static final int INK = 0xE6000000;

        private void inkIcon(android.widget.ImageView iv) {
            // 微信自己的图标控件（WeImageView）：颜色是它记着、自己上的（8.0.78 里是先画一帧再换色），认它记着的颜色、叫它自己改
            final java.lang.reflect.Method[] m = iconApi(iv.getClass());
            if (m != null) {
                try {
                    final int cur = (Integer) m[0].invoke(iv);
                    if (cur == INK) return;
                    if ((cur >>> 24) > 0x50 && !colorful(cur) && luma(cur) > 150f) {
                        m[1].invoke(iv, INK);
                        inkedIcons++;
                        inkedByApi++;
                        return;
                    }
                    if (cur != 0) return;                     // 它记着的是别的颜色（彩色、深色）：不动
                } catch (Throwable ignored) {
                }
            }
            // 普通图片：画到小图上认是不是一色的白；同一张图认过就不再认，只看我们上的色还在不在
            final android.graphics.drawable.Drawable d = iv.getDrawable();
            final Object[] seen = inkSeen.get(iv);
            if (seen != null && seen[0] == d) {
                if (seen[1] == Boolean.TRUE && iv.getColorFilter() == null) iv.setColorFilter(INK, android.graphics.PorterDuff.Mode.SRC_IN);
                return;
            }
            if (seen != null && seen[1] == Boolean.TRUE) iv.clearColorFilter();         // 换了一张图：先按没上色的样子认
            final boolean white = whitish(iv);
            inkSeen.put(iv, new Object[]{d, white});
            if (!white) return;
            iv.setColorFilter(INK, android.graphics.PorterDuff.Mode.SRC_IN);
            inkedIcons++;
        }

        /** 这个图标现在画出来是不是一色的白 / 浅灰（把它画到一张小图上看）。照片、彩色图标、铺满的色块都不算。 */
        private boolean whitish(android.widget.ImageView iv) {
            final int w = iv.getWidth(), h = iv.getHeight();
            if (w <= 0 || h <= 0 || w > Ui.dp(96) || h > Ui.dp(96) || iv.getDrawable() == null) return false;
            final int k = 3, bw = Math.max(6, w / k), bh = Math.max(6, h / k);
            final Bitmap bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888);
            try {
                final android.graphics.Canvas c = new android.graphics.Canvas(bmp);
                c.scale(bw / (float) w, bh / (float) h);
                iv.draw(c);
                final int[] px = new int[bw * bh];
                bmp.getPixels(px, 0, bw, 0, 0, bw, bh);
                int seen = 0, light = 0;
                for (int p : px) {
                    if ((p >>> 24) < 0x60) continue;
                    seen++;
                    if (!colorful(p) && luma(p) > 150f) light++;
                }
                return seen >= 4 && seen < px.length * 0.9f && light >= seen * 0.95f;
            } catch (Throwable t) {
                return false;                 // 画不到普通画布上的（硬件位图的照片）：不是图标
            } finally {
                bmp.recycle();
            }
        }

        /** 弹出菜单照图收拾：指着消息的小三角不要了（位置留着，窗不跳），面板里两排之间的细线不要了。 */
        void tidyMenu(View p) {
            if (p.getParent() instanceof ViewGroup) {
                ViewGroup g = (ViewGroup) p.getParent();
                for (int i = 0; i < g.getChildCount(); i++) {
                    View k = g.getChildAt(i);
                    if (k != p && k instanceof android.widget.ImageView && k.getVisibility() == View.VISIBLE && k.getHeight() <= Ui.dp(12))
                        k.setVisibility(View.INVISIBLE);
                }
            }
            hairlines(p, 0);
            keys(p, 0);
        }

        /**
         * 菜单里每一个能按的格子：按下去的那块灰底换成圆角的浅色块（原来是直角的，面板圆角大了以后角上那格会戳出去），
         * 再加上按下缩一点、松手弹回来的手感。只换它的背景和状态动画，微信自己的点击不碰。
         */
        void keys(View v, int depth) {
            if (!(v instanceof ViewGroup) || depth > 6) return;
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                View k = g.getChildAt(i);
                if (k.getBackground() instanceof StateListDrawable && k.getWidth() < panel.getWidth() * 0.6f) {
                    GradientDrawable on = new GradientDrawable();
                    on.setColor(dark ? 0x24FFFFFF : 0x14000000);
                    on.setCornerRadius(Ui.dpf(Tune.f("menu.keyRadius", 18f)));
                    StateListDrawable sl = new StateListDrawable();
                    int in = Ui.dp(3);
                    sl.addState(new int[]{android.R.attr.state_pressed}, new InsetDrawable(on, in, in, in, in));
                    sl.addState(new int[0], new ColorDrawable(0));
                    sl.setExitFadeDuration(180);
                    k.setBackground(sl);
                    k.setStateListAnimator(bounce(k));
                } else keys(k, depth + 1);
            }
        }

        android.animation.StateListAnimator bounce(View k) {
            android.animation.StateListAnimator a = new android.animation.StateListAnimator();
            float down = Tune.f("menu.keyDown", 0.90f);
            android.animation.AnimatorSet in = new android.animation.AnimatorSet();
            in.playTogether(android.animation.ObjectAnimator.ofFloat(k, View.SCALE_X, down), android.animation.ObjectAnimator.ofFloat(k, View.SCALE_Y, down));
            in.setDuration(90);
            in.setInterpolator(new android.view.animation.DecelerateInterpolator());
            android.animation.AnimatorSet out = new android.animation.AnimatorSet();
            out.playTogether(android.animation.ObjectAnimator.ofFloat(k, View.SCALE_X, 1f), android.animation.ObjectAnimator.ofFloat(k, View.SCALE_Y, 1f));
            out.setDuration(320);
            out.setInterpolator(new android.view.animation.OvershootInterpolator(3.2f));
            a.addState(new int[]{android.R.attr.state_pressed}, in);
            a.addState(new int[0], out);
            return a;
        }

        void hairlines(View v, int depth) {
            if (!(v instanceof ViewGroup) || depth > 6) return;
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                View k = g.getChildAt(i);
                if (k.getVisibility() == View.VISIBLE && !(k instanceof ViewGroup) && k.getHeight() > 0 && k.getHeight() <= Ui.dp(1.5f)
                        && k.getWidth() > panel.getWidth() / 2 && k.getBackground() instanceof ColorDrawable) k.setVisibility(View.INVISIBLE);
                else hairlines(k, depth + 1);
            }
        }

        /**
         * 没有独立底板的对话框（微信新写的那批：整个对话框是一块自己画的画面，里面没有一层层的视图可换）。
         * 办法：把它先画到一张小图上，找出占了大半的那一种底色和这块底占的范围；然后给这一层挂一个“抠色”的效果——
         * 是底色的地方变透明，字、按钮、图片原样留着（半透明的边缘按比例还原，不留毛边）；玻璃垫在它后面、照那个范围铺。
         * 认不出来（没有一种颜色占到一半、底色是彩色的）就不动，还是微信原来的样子。
         */
        void dressKeyed() {
            View content = root.findViewById(android.R.id.content);
            if (!(content instanceof ViewGroup) || ((ViewGroup) content).getChildCount() != 1) return;
            Drawable bg = content.getBackground();
            if (bg != null && !(bg instanceof ColorDrawable && ((ColorDrawable) bg).getAlpha() == 0)
                    && !(bg instanceof ColorDrawable && (((ColorDrawable) bg).getColor() >>> 24) == 0)) return;
            View inner = ((ViewGroup) content).getChildAt(0);
            if (inner.getWidth() < Ui.dp(96) || inner.getHeight() < Ui.dp(36)) return;
            panel = content;
            if (!measureKey(inner, true)) {
                panel = null;
                return;
            }
            android.graphics.RuntimeShader sh;
            try {
                sh = new android.graphics.RuntimeShader(KEY_AGSL);
                sh.setFloatUniform("key", ((keyColor >> 16) & 255) / 255f, ((keyColor >> 8) & 255) / 255f, (keyColor & 255) / 255f);
                inner.setRenderEffect(android.graphics.RenderEffect.createRuntimeShaderEffect(sh, "content"));
            } catch (Throwable t) {
                Main.w("popup: key shader failed", t);
                panel = null;
                box = null;
                tries = 99;
                return;
            }
            keyed = inner;
            float def = Ui.dpf(Tune.f("panel.radius", 26f));
            base = new float[]{def, def, def, def};
            toneKnown = true;
            dark = Ui.dark || luma(keyColor) < 110f;
            pieces = new Pieces(content, shot);
            pieces.tone(dark);
            content.setBackground(pieces);
            inner.addOnLayoutChangeListener(this);
            place();
            // 它自己要是有一小段进场动画，第一眼量到的范围可能偏小：等它站稳了再量一次
            root.postDelayed(() -> {
                if (!done && keyed != null && measureKey(keyed, false)) place();
            }, 380);
            Main.i("popup: keyed glass, key #" + Integer.toHexString(keyColor) + " box " + box + " in window " + wl.getTitle());
        }

        /** 把 inner 画到一张四分之一大的小图上：first 时找底色（最多的那一种不透明颜色），每次都量这块底占的范围。 */
        boolean measureKey(View inner, boolean first) {
            final int k = 4, bw = Math.max(1, inner.getWidth() / k), bh = Math.max(1, inner.getHeight() / k);
            int[] px = new int[bw * bh];
            Bitmap b = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888);
            try {
                android.graphics.Canvas c = new android.graphics.Canvas(b);
                c.scale(1f / k, 1f / k);
                inner.draw(c);
            } catch (Throwable t) {
                Main.i("popup: key draw stopped early: " + t);     // 画到一半停了也行：底板是最先画的
            }
            b.getPixels(px, 0, bw, 0, 0, bw, bh);
            if (first) Probe.thumb(b);
            b.recycle();
            int n = 0, l = bw, t = bh, r = -1, bt = -1;
            int[] op = new int[px.length];
            for (int y = 0; y < bh; y++) {
                for (int x = 0; x < bw; x++) {
                    int p = px[y * bw + x];
                    if ((p >>> 24) < 0xF0) continue;
                    op[n++] = p & 0xFFFFFF;
                    if (x < l) l = x;
                    if (x > r) r = x;
                    if (y < t) t = y;
                    if (y > bt) bt = y;
                }
            }
            if (n < px.length * 0.4f || n < (r - l + 1) * (bt - t + 1) * 0.8f) {
                if (first) Main.i("popup: not a flat panel (solid " + n + " of " + px.length + ")");
                return false;
            }
            if (first) {
                java.util.Arrays.sort(op, 0, n);
                int best = 0, key = 0;
                for (int i = 0; i < n; ) {
                    int j = i;
                    while (j < n && op[j] == op[i]) j++;
                    if (j - i > best) {
                        best = j - i;
                        key = op[i];
                    }
                    i = j;
                }
                if (best < n * 0.5f || colorful(key)) {
                    Main.i("popup: no flat base color (top #" + Integer.toHexString(key) + " " + best + " of " + n + ")");
                    return false;
                }
                keyColor = key;
            }
            android.graphics.RectF at = new android.graphics.RectF();
            if (!V.rectIn(inner, panel, at)) return false;
            if (box == null) box = new android.graphics.RectF();
            box.set(at.left + (l <= 1 ? 0 : l * k), at.top + (t <= 1 ? 0 : t * k),
                    at.left + (r >= bw - 2 ? inner.getWidth() : (r + 1) * k), at.top + (bt >= bh - 2 ? inner.getHeight() : (bt + 1) * k));
            return true;
        }

        void place() {
            if (pieces == null || panel == null) return;
            float x = 0f, y = 0f, w = panel.getWidth(), h = panel.getHeight();
            if (box != null) {
                x = box.left;
                y = box.top;
                w = box.width();
                h = box.height();
            }
            pieces.begin();
            pieces.add(x, y, w, h, rounder(base, w, h), Pieces.PANEL);
            pieces.end();
        }

        @Override
        public void onLayoutChange(View v, int l, int t, int r, int b, int ol, int ot, int or, int ob) {
            if (v == keyed && (r - l != or - ol || b - t != ob - ot)) measureKey(keyed, false);
            ink();
            place();
        }

        /** 从外往里一层层找：第一个带“实心底”的、够大的视图就是面板。铺满整扇大窗的半透明黑是压暗的遮罩，不算。 */
        View findPanel() {
            ArrayDeque<View> q = new ArrayDeque<>();
            q.add(root);
            final int minW = Math.min(root.getWidth() / 2, Ui.dp(96)), minH = Ui.dp(36);
            while (!q.isEmpty()) {
                View v = q.poll();
                if (v.getVisibility() != View.VISIBLE || v.getWidth() < minW || v.getHeight() < minH) continue;
                Drawable d = v.getBackground();
                if (solid(d) && !scrim(v, d)) return v;
                if (v instanceof ViewGroup) {
                    ViewGroup g = (ViewGroup) v;
                    for (int i = 0; i < g.getChildCount(); i++) q.add(g.getChildAt(i));
                }
            }
            return null;
        }

        boolean scrim(View v, Drawable d) {
            if (!(d instanceof ColorDrawable)) return false;
            int c = ((ColorDrawable) d).getColor();
            boolean big = v.getWidth() >= root.getWidth() && v.getHeight() >= root.getHeight() && root.getHeight() > Ui.dp(500);
            return big && (c >>> 24) < 0xF0;
        }

        /** 面板里面那些和面板一样宽的实心色块（每一行自己的底、标题条的底）拿掉，不然玻璃被盖住。细的分隔线、按下态留着。 */
        void clear(View v, int depth) {
            if (!(v instanceof ViewGroup) || depth > 12) return;
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                View k = g.getChildAt(i);
                Drawable d = k.getBackground();
                if (d instanceof ColorDrawable && k.getHeight() > Ui.dp(8) && k.getWidth() >= panel.getWidth() * 0.6f) {
                    int c = ((ColorDrawable) d).getColor();
                    if ((c >>> 24) >= 0xC0 && !colorful(c)) k.setBackgroundColor(0);
                }
                clear(k, depth + 1);
            }
        }
    }

    /** 灰阶之外的颜色（绿色按钮、红色警告）留着。 */
    /** 一块底的颜色（认得出来的那几种：纯色、圆角色块、套了一层边距的、几层叠起来的取最底下认得出的那层）；认不出来是 0。 */
    static int colorOf(Drawable d) {
        if (d instanceof ColorDrawable) return ((ColorDrawable) d).getColor();
        if (d instanceof InsetDrawable) return colorOf(((InsetDrawable) d).getDrawable());
        if (d instanceof GradientDrawable) {
            final android.content.res.ColorStateList c = ((GradientDrawable) d).getColor();
            return c == null ? 0 : c.getDefaultColor();
        }
        if (d instanceof LayerDrawable) {
            final LayerDrawable l = (LayerDrawable) d;
            for (int i = 0; i < l.getNumberOfLayers(); i++) {
                final int c = colorOf(l.getDrawable(i));
                if ((c >>> 24) >= 0x80) return c;
            }
        }
        return 0;
    }

    private static final java.util.HashMap<Class<?>, java.lang.reflect.Method[]> ICON_API = new java.util.HashMap<>();
    private static final java.lang.reflect.Method[] NO_API = new java.lang.reflect.Method[0];

    /** 这种图片控件有没有“图标颜色”那一对方法（getIconColor / setIconColor）；没有返回 null。每种控件只查一次。 */
    static java.lang.reflect.Method[] iconApi(Class<?> c) {
        java.lang.reflect.Method[] m = ICON_API.get(c);
        if (m == null) {
            try {
                m = new java.lang.reflect.Method[]{c.getMethod("getIconColor"), c.getMethod("setIconColor", int.class)};
                if (m[0].getReturnType() != int.class) m = NO_API;
            } catch (Throwable t) {
                m = NO_API;
            }
            ICON_API.put(c, m);
        }
        return m.length == 0 ? null : m;
    }

    /** 亮度，0–255。 */
    static float luma(int c) {
        return ((c >> 16) & 255) * 0.299f + ((c >> 8) & 255) * 0.587f + (c & 255) * 0.114f;
    }

    /** 面板里头一行看得见的字是不是浅色的（白字要配深玻璃）。 */
    static boolean lightText(View p) {
        final View t = V.find(p, v -> v instanceof android.widget.TextView && v.getVisibility() == View.VISIBLE && ((android.widget.TextView) v).length() > 0);
        return t != null && luma(((android.widget.TextView) t).getCurrentTextColor()) > 150f;
    }

    static boolean colorful(int c) {
        int r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255;
        return Math.max(r, Math.max(g, b)) - Math.min(r, Math.min(g, b)) > 40;
    }

    /** 算不算“实心底”：有颜色的色块、圆角色块、点九图、几层叠起来的；全透明的色块不算。 */
    static boolean solid(Drawable d) {
        if (d == null || d instanceof Pieces) return false;
        if (d instanceof ColorDrawable) return (((ColorDrawable) d).getColor() >>> 24) >= 0x80;
        if (d instanceof InsetDrawable) return solid(((InsetDrawable) d).getDrawable());
        if (d instanceof StateListDrawable) return false;          // 按下态的选择器：是按钮，不是面板
        return d instanceof GradientDrawable || d instanceof NinePatchDrawable || d instanceof LayerDrawable
                || !d.getClass().getName().startsWith("android.");
    }

    /**
     * 抠色：是底色的地方变透明，别的照旧。算法是“颜色转透明度”——每个点算出它离底色有多远（0 就是底色，1 是离得最远），
     * 这个远近当不透明度，颜色按比例还原，所以叠回底色上和原来一模一样、叠到玻璃上边缘也是顺的。
     * 离底色够远的（字的芯、彩色按钮、照片）直接当不透明，免得照片发虚。
     */
    static final String KEY_AGSL = "uniform shader content;\n"
            + "uniform vec3 key;\n"
            + "half4 main(vec2 xy) {\n"
            + "  vec4 c = content.eval(xy);\n"
            + "  if (c.a < 0.004) { return half4(0.0); }\n"
            + "  vec3 rgb = c.rgb / c.a;\n"
            + "  vec3 d = rgb - key;\n"
            + "  vec3 up = d / max(vec3(1.0) - key, vec3(0.004));\n"
            + "  vec3 dn = -d / max(key, vec3(0.004));\n"
            + "  vec3 m = max(up, dn);\n"
            + "  float a = clamp(max(m.r, max(m.g, m.b)), 0.0, 1.0);\n"
            + "  float a2 = a + (1.0 - a) * smoothstep(0.5, 0.9, a);\n"
            + "  vec3 o = key;\n"
            + "  if (a2 > 0.001) { o = clamp(key + d / a2, 0.0, 1.0); }\n"
            + "  float oa = a2 * c.a;\n"
            + "  return half4(half3(o * oa), half(oa));\n"
            + "}\n";

    /** 照图：面板的圆角放大到 26dp（原来更圆的不动；原来是直角的那几个角——贴着屏幕边的——还是直角），最多到半高。 */
    static float[] rounder(float[] r, float w, float h) {
        float want = Ui.dpf(Tune.f("panel.radius", 26f)), cap = Math.min(w, h) / 2f;
        float[] out = new float[4];
        for (int i = 0; i < 4; i++) out[i] = r[i] < 0.5f ? 0f : Math.min(Math.max(r[i], want), cap);
        return out;
    }

    /** 原来那块底的四个圆角（左上、右上、右下、左下，像素）；读不出来给 14dp。 */
    static float[] radiiOf(Drawable d) {
        float def = Ui.dpf(14f);
        float[] out = {def, def, def, def};
        while (d instanceof InsetDrawable) d = ((InsetDrawable) d).getDrawable();
        if (d instanceof LayerDrawable && ((LayerDrawable) d).getNumberOfLayers() > 0) d = ((LayerDrawable) d).getDrawable(0);
        if (d instanceof GradientDrawable) {
            GradientDrawable g = (GradientDrawable) d;
            try {
                float[] r8 = g.getCornerRadii();
                if (r8 != null && r8.length >= 8) {
                    out[0] = r8[0];
                    out[1] = r8[2];
                    out[2] = r8[4];
                    out[3] = r8[6];
                    return out;
                }
            } catch (Throwable ignored) {
            }
            float r = g.getCornerRadius();
            if (r > 0f) out[0] = out[1] = out[2] = out[3] = r;
        }
        return out;
    }
}
