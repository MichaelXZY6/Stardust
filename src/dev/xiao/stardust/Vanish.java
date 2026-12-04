package dev.xiao.stardust;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.Application;
import android.app.Dialog;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.PixelCopy;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.Window;
import android.view.animation.DecelerateInterpolator;

import java.lang.ref.WeakReference;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

/**
 * 删东西的时候放粒子消散：删一条消息、删一个聊天、删好友、拉黑、删朋友圈、清空聊天记录、移出群成员、删收藏……凡是“删、清、移、拉黑”一类。
 *
 * 不去认微信每一个功能的内部名字（它每个版本都改名，也容易和 WeKit 这类模块撞车），认的是这个过程本身：
 *   1. 你点了一个写着“删除 / 清空 / 清除 / 移除 / 移出 / 拉黑 / 不显示该聊天 / 撤回……”的按钮（页面上、长按菜单里、确认框里都算）
 *      → 记下：这时候页面上每个列表长什么样（拍一张图、每一行在哪、每一行是谁）。
 *   2. 之后短时间内，列表里真的少了一行（列表总条数少了，或者微信数据库里那条消息真被删了）
 *      → 在那一行原来的位置把它原来的样子放成粒子吹走，剩下的行滑过去补位。
 *   3. 没有哪一行消失、而是整页关掉了（删好友、退群：确认之后资料页直接退出）
 *      → 把那一页的样子盖在退回去的页面上，整页吹走。
 *   4. 什么都没消失、页面也没关（拉黑、清空聊天记录：确认之后页面上看不出变化）
 *      → 从你点的那一行上吹起一层粒子，算是个回应。
 * 点了“取消”、确认框被返回键关掉、手指又去碰了页面、超时——都算作罢，什么也不放。
 *
 * 全程只看不拦：不替微信做任何决定，不改它任何方法的参数和结果。补位动画给行加的位移，一旦发现别人也在动这一行就立刻松手。
 */
final class Vanish {
    private Vanish() {}

    static final int ACT = 0, DLG = 1, POP = 2;
    private static final String[] KIND = {"page", "dialog", "menu"};
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private static final String[] DESTROY = {"删除", "清空", "清除", "移除", "移出", "拉黑", "加入黑名单", "不显示", "不再关注", "取消关注",
            "退出群聊", "解散", "撤回", "屏蔽", "delete", "clear", "remove", "block", "unfollow"};
    private static final HashSet<String> CANCEL = new HashSet<>(java.util.Arrays.asList(
            "取消", "暂不", "再想想", "我再想想", "否", "不", "不了", "关闭", "返回", "算了", "cancel", "no", "close", "back"));

    // ----------------------------------------------------------------- 最近一次手指落在页面上的哪

    private static float downX, downY;
    private static long downAt;
    private static boolean moved;
    private static WeakReference<View> downDecor;
    private static WeakReference<View> originItem;
    private static float originX, originY;
    private static WeakReference<Activity> originAct;

    // ----------------------------------------------------------------- “点了删除，等结果”的状态

    private static boolean armed, confirmed, puffed, recallWord, maybe, grace, soft, hint;
    private static String armWord;
    private static int generation;
    private static long armedAt, expires, confirmAt, dialogSeen;
    private static WeakReference<Activity> act;
    private static WeakReference<Dialog> pending;
    private static final ArrayList<WeakReference<Dialog>> dialogs = new ArrayList<>();
    private static final ArrayList<Snap> snaps = new ArrayList<>();
    private static WeakReference<View> origin;
    private static float ox, oy;
    private static String originKey, originLook;
    private static Bitmap page;
    private static int pageX, pageY;
    private static View watched;
    private static final HashSet<String> deletedKeys = new HashSet<>();     // 数据库里刚被删掉的消息（m + 消息编号）
    private static volatile int dbDeletes;

    // ----------------------------------------------------------------- 整页吹走，等下一页露出来

    private static Bitmap leaving;
    private static int leavingX, leavingY;
    private static long leaveUntil;
    private static WeakReference<Activity> leftOn;

    /** 列表在“点删除”那一刻的样子。 */
    private static final class Snap {
        final WeakReference<ViewGroup> list;
        Bitmap hw;
        int px, py;                // hw 的左上角在列表里的哪（照着控件重画的是 0,0；拍屏幕的可能被窗口边裁掉一点）
        boolean real;              // hw 是屏幕上的真实画面（不是照着控件重画的）
        boolean used;              // 已经从这张图上切过粒子了，之后不再换图
        int count;
        final ArrayList<Row> rows = new ArrayList<>();
        long finger;
        int flipGen;               // 第几次补位（连着删好几条时，后一次接管前一次）
        long flipEnds;             // 这一次补位到什么时候为止

        Snap(ViewGroup l, Bitmap hw) {
            list = new WeakReference<>(l);
            this.hw = hw;
            count = Rows.count(l);
            final int w = l.getWidth(), h = l.getHeight();
            for (int i = 0; i < l.getChildCount(); i++) {
                final View c = l.getChildAt(i);
                if (c.getVisibility() != View.VISIBLE || c.getHeight() <= 0) continue;
                final Row r = new Row();
                r.key = Rows.key(l, c);
                r.top = c.getTop() + c.getTranslationY();
                r.l = Math.max(0, Math.round(c.getLeft() + c.getTranslationX()));
                r.t = Math.max(0, Math.round(r.top));
                r.r = Math.min(w, Math.round(c.getRight() + c.getTranslationX()));
                r.b = Math.min(h, Math.round(c.getBottom() + c.getTranslationY()));
                if (r.r > r.l && r.b > r.t) rows.add(r);
            }
            finger = finger(l);
        }
    }

    private static final class Row {
        String key;
        int l, t, r, b;
        float top;
        View now;
        boolean victim;
        boolean played;            // 已经放过粒子了（连着删好几条时，别放第二遍）
        int lastTop = Integer.MIN_VALUE;      // 最近一次看到它时排在哪（列表里的位置）
    }

    static void hook(Application app) {
        try {
            XposedBridge.hookAllMethods(Activity.class, "dispatchTouchEvent", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam p) {
                    try {
                        final Activity a = (Activity) p.thisObject;
                        final Window w = a.getWindow();
                        if (w != null && p.args[0] instanceof MotionEvent) touch(w.peekDecorView(), (MotionEvent) p.args[0], ACT, a);
                    } catch (Throwable t) {
                        oops("page touch", t);
                    }
                }
            });
            XposedBridge.hookAllMethods(Dialog.class, "dispatchTouchEvent", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam p) {
                    try {
                        final Window w = ((Dialog) p.thisObject).getWindow();
                        if (w != null && p.args[0] instanceof MotionEvent) touch(w.peekDecorView(), (MotionEvent) p.args[0], DLG, null);
                    } catch (Throwable t) {
                        oops("dialog touch", t);
                    }
                }
            });
            XposedBridge.hookAllMethods(Class.forName("android.widget.PopupWindow$PopupDecorView"), "dispatchTouchEvent", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam p) {
                    try {
                        if (p.args[0] instanceof MotionEvent) touch((View) p.thisObject, (MotionEvent) p.args[0], POP, null);
                    } catch (Throwable t) {
                        oops("menu touch", t);
                    }
                }
            });
            XposedBridge.hookAllMethods(View.class, "performClick", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam p) {
                    try {
                        clicked((View) p.thisObject);
                    } catch (Throwable t) {
                        oops("menu click", t);
                    }
                }
            });
            XposedBridge.hookAllMethods(Dialog.class, "show", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam p) {
                    try {
                        dialogShown((Dialog) p.thisObject);
                    } catch (Throwable t) {
                        oops("dialog show", t);
                    }
                }
            });
            XposedBridge.hookAllMethods(Activity.class, "finish", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam p) {
                    try {
                        finished((Activity) p.thisObject);
                    } catch (Throwable t) {
                        oops("finish", t);
                    }
                }
            });
            XposedBridge.hookAllMethods(Activity.class, "dispatchKeyEvent", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam p) {
                    // 你自己按了返回：之后页面关掉是你关的，不是删除造成的
                    if (armed && p.args[0] instanceof KeyEvent && ((KeyEvent) p.args[0]).getKeyCode() == KeyEvent.KEYCODE_BACK) disarm("back key");
                }
            });
            app.registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
                @Override public void onActivityResumed(Activity a) { resumed(a); }
                @Override public void onActivityCreated(Activity a, Bundle b) {}
                @Override public void onActivityStarted(Activity a) {}
                @Override public void onActivityPaused(Activity a) {}
                @Override public void onActivityStopped(Activity a) {}
                @Override public void onActivitySaveInstanceState(Activity a, Bundle b) {}
                @Override public void onActivityDestroyed(Activity a) {}
            });
            Main.i("vanish: watching for deletes");
        } catch (Throwable t) {
            Main.e("vanish: hook failed", t);
        }
    }

    private static long oopsAt;

    private static void oops(String where, Throwable t) {
        final long now = SystemClock.uptimeMillis();
        if (now - oopsAt < 5000) return;
        oopsAt = now;
        Main.w("vanish: " + where + ": " + t);
        disarm("error");
    }

    // ================================================================= 手指

    private static void touch(View decor, MotionEvent e, int kind, Activity a) {
        if (decor == null || !Dust.on()) return;
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = e.getRawX();
                downY = e.getRawY();
                downAt = e.getEventTime();
                moved = false;
                downDecor = new WeakReference<>(decor);
                if (kind == ACT) {
                    if (armed && SystemClock.uptimeMillis() - armedAt > 350) disarm("page touched again");
                    final Rows.Hit h = Rows.hit(decor, (int) downX, (int) downY);
                    final View it = h.item != null ? h.item : h.clickable;
                    originItem = it == null ? null : new WeakReference<>(it);
                    originX = downX;
                    originY = downY;
                    originAct = new WeakReference<>(a);
                }
                break;
            case MotionEvent.ACTION_MOVE:
                if (!moved && Math.hypot(e.getRawX() - downX, e.getRawY() - downY) > ViewConfiguration.get(decor.getContext()).getScaledTouchSlop()) moved = true;
                break;
            case MotionEvent.ACTION_UP:
                if (kind == ACT) {
                    Send.poke();                        // 发消息的动画：看看这一页有没有聊天列表要守
                    if (!moved || e.getEventTime() - downAt > 400) Send.warm();     // 点了一下 / 长按后松开（不是划动）：先备好画布
                }
                if (moved || downDecor == null || downDecor.get() != decor || e.getEventTime() - downAt > 500) {
                    if (kind == POP) Main.i("vanish: menu touch not counted as a tap (" + (moved ? "moved" : downDecor == null || downDecor.get() != decor ? "started elsewhere" : "held too long") + ")");
                    return;
                }
                tap(decor, kind, a, (int) e.getRawX(), (int) e.getRawY());
                break;
            default:
        }
    }

    private static boolean destroys(String label) {
        final String s = label.toLowerCase();
        if (s.contains("黑名单") && (s.contains("移出") || s.contains("解除") || s.contains("取消") || !s.contains("加入"))) return false;
        // “解除拉黑 / 取消拉黑 / 取消屏蔽”是放人出来，不是清除（2026-12-04 真机上解除拉黑也把整页吹走了）
        if ((s.contains("拉黑") || s.contains("屏蔽")) && (s.contains("解除") || s.contains("取消") || s.contains("移出"))) return false;
        for (String w : DESTROY) if (s.contains(w)) return true;
        return false;
    }

    /** 这个确认框上写的字里有没有删除类的词（标题、正文）；有就返回那几个字。 */
    private static String said(View decor) {
        final ArrayDeque<View> q = new ArrayDeque<>();
        q.add(decor);
        int seen = 0;
        while (!q.isEmpty() && seen++ < 300) {
            final View v = q.poll();
            if (v.getVisibility() != View.VISIBLE) continue;
            if (v instanceof android.widget.TextView && !(v instanceof android.widget.Button) && !(v instanceof android.widget.EditText)) {
                final CharSequence t = ((android.widget.TextView) v).getText();
                if (t != null && t.length() > 0 && t.length() <= 60 && destroys(t.toString())) return t.length() > 14 ? t.subSequence(0, 14).toString() : t.toString();
            }
            if (v instanceof ViewGroup) {
                final ViewGroup g = (ViewGroup) v;
                for (int i = 0; i < g.getChildCount(); i++) q.add(g.getChildAt(i));
            }
        }
        return null;
    }

    private static void tap(View decor, int kind, Activity a, int x, int y) {
        final Rows.Hit hit = Rows.hit(decor, x, y);
        tapAt = SystemClock.uptimeMillis();
        tapDecor = new WeakReference<>(decor);
        tapped(decor, kind, a, hit, Rows.label(hit));
    }

    private static long tapAt;
    private static WeakReference<View> tapDecor;

    /**
     * 第二条读法：长按菜单那种小弹窗上的点击，从触摸那条路一直读不到（原因没查清），
     * 所以另外听“某个控件被点了”这一步；只管小弹窗里的，页面和确认框还走原来那条路。两条路都读到时只算一次。
     */
    private static void clicked(View v) {
        if (!Dust.on() || v == null) return;
        final View root = v.getRootView();
        if (root == null || !root.getClass().getName().endsWith("PopupDecorView")) return;
        if (tapDecor != null && tapDecor.get() == root && SystemClock.uptimeMillis() - tapAt < 400) return;
        final Rows.Hit hit = new Rows.Hit();
        hit.clickable = v;
        if (v instanceof android.widget.TextView) hit.text = (android.widget.TextView) v;
        final String label = Rows.label(hit);
        if (label == null) return;
        Main.i("vanish: menu item click read, " + (destroys(label) ? "a delete-type item" : "not a delete-type item"));
        tapped(root, POP, null, hit, label);
    }

    private static void tapped(View decor, int kind, Activity a, Rows.Hit hit, String label) {
        if (label == null) {
            // 确认框里点了一下、但读不出点的是什么（微信新写的对话框是一整块自己画的）：记一笔“可能确认了”
            if (armed && kind == DLG) maybe = true;
            return;
        }
        if (CANCEL.contains(label.toLowerCase())) {
            if (armed && kind != ACT) disarm("cancelled");
            return;
        }
        if (kind == POP) Main.i("vanish: menu tap read, " + (destroys(label) ? "a delete-type item" : "not a delete-type item"));
        if (destroys(label)) {
            arm(label, kind, kind == ACT ? a : Popups.top);
            hint = false;
        } else if (kind == DLG && !confirmed && (!armed || soft) && said(decor) != null) {
            // 按的键上没有“删除”的字样（“确定”“不显示”这类），但这个确认框自己写着是在删东西：也算。
            // 这种只认“列表里真少了一行”，不放兜底的那层薄粒子、也不放整页的
            arm(said(decor), kind, Popups.top);
            hint = true;
        } else if (armed && kind == DLG && !confirmed && !soft) {
            confirmed(SystemClock.uptimeMillis());
            snapshot();
            Main.i("vanish: confirmed");
        }
    }

    private static void arm(String label, int kind, Activity a) {
        if (a == null) return;
        final long now = SystemClock.uptimeMillis();
        final boolean chain = armed && now < expires && act != null && act.get() == a;
        if (!chain) {
            disarm(null);
            armed = true;
            generation++;
            act = new WeakReference<>(a);
            // 手指最后一次落在这一页上的那一行：长按的那条消息、点的那一格
            origin = originAct != null && originAct.get() == a ? originItem : null;
            ox = originX;
            oy = originY;
            dbDeletes = 0;
            synchronized (deletedKeys) {
                deletedKeys.clear();
            }
        }
        tailAt = 0;
        armedAt = now;
        soft = false;
        armWord = label;
        recallWord = label.contains("撤回");
        if (kind == DLG) confirmed(now);
        else if (!confirmed) expires = now + (recallWord ? 6000 : 2500);
        snapshot();
        watch(a);
        MAIN.removeCallbacks(TICK);
        MAIN.postDelayed(TICK, 80);
        Main.i("vanish: armed by \"" + label + "\" in a " + KIND[kind] + (confirmed ? " (confirmed)" : "") + ", " + snaps.size() + " list(s)");
    }

    private static void confirmed(long now) {
        confirmed = true;
        confirmAt = now;
        armedAt = now;
        expires = now + 10000;
        pageShot();
    }

    /** 整页的样子留一张（删好友那种：确认之后这一页直接关掉）。 */
    private static void pageShot() {
        final Activity a = act == null ? null : act.get();
        if (a == null || a.getWindow() == null) return;
        final View decor = a.getWindow().peekDecorView();
        if (decor == null || !decor.isAttachedToWindow() || decor.getWidth() <= 0) return;
        try {
            final Bitmap b = Bitmap.createBitmap(decor.getWidth(), decor.getHeight(), Bitmap.Config.ARGB_8888);
            final int gen = generation;
            final int[] at = new int[2];
            decor.getLocationOnScreen(at);
            PixelCopy.request(a.getWindow(), b, r -> {
                if (r == PixelCopy.SUCCESS && armed && gen == generation) {
                    page = b;
                    pageX = at[0];
                    pageY = at[1];
                }
            }, MAIN);
        } catch (Throwable t) {
            Main.w("vanish: no page snapshot: " + t);
        }
    }

    private static void dialogShown(Dialog d) {
        if (!armed) {
            softArm(d);
            return;
        }
        final long now = SystemClock.uptimeMillis();
        dialogs.add(new WeakReference<>(d));
        dialogSeen = now;
        if (!confirmed) {
            pending = new WeakReference<>(d);
            grace = false;
            expires = Math.max(expires, now + 60000);      // 确认框开着，你想多久都行
            if (!soft) pageShot();
        }
    }

    /**
     * 没读到“删除”两个字、但弹了一个框（多选之后点垃圾桶图标就是这样：图标上没有字）：先把聊天列表的样子记下。
     * 这种情况下只认最硬的证据——数据库里点名删掉了某几条消息、而且那几行真的没了——别的一概不放。
     */
    private static void softArm(Dialog d) {
        if (!Dust.on()) return;
        final Activity a = Popups.top;
        if (a == null || a.getWindow() == null) return;
        final long now = SystemClock.uptimeMillis();
        armed = soft = true;
        generation++;
        act = new WeakReference<>(a);
        origin = originAct != null && originAct.get() == a ? originItem : null;
        ox = originX;
        oy = originY;
        dbDeletes = 0;
        synchronized (deletedKeys) {
            deletedKeys.clear();
        }
        armedAt = now;
        snapshot();
        boolean messages = false;
        for (Snap s : snaps) for (Row r : s.rows) if (r.key.charAt(0) == 'm') messages = true;
        if (!messages) {
            disarm(null);                    // 这一页没有消息列表，用不着
            return;
        }
        dialogs.add(new WeakReference<>(d));
        dialogSeen = now;
        pending = new WeakReference<>(d);
        expires = now + 60000;
        watch(a);
        MAIN.removeCallbacks(TICK);
        MAIN.postDelayed(TICK, 80);
    }

    private static boolean dialogUp() {
        for (int i = dialogs.size() - 1; i >= 0; i--) {
            final Dialog d = dialogs.get(i).get();
            if (d == null) dialogs.remove(i);
            else if (d.isShowing()) return true;
        }
        return false;
    }

    // ================================================================= 记下页面现在的样子

    private static void snapshot() {
        final Activity a = act == null ? null : act.get();
        if (a == null || a.getWindow() == null) return;
        final View decor = a.getWindow().peekDecorView();
        if (decor == null || !decor.isAttachedToWindow()) return;
        clearSnaps();
        final ArrayList<ViewGroup> lists = new ArrayList<>();
        collect(decor, lists, new int[]{6000});
        final float dp = decor.getResources().getDisplayMetrics().density;
        originKey = originLook = null;
        final View o = origin == null ? null : origin.get();
        for (ViewGroup l : lists) {
            if (snaps.size() >= 5) break;
            if (l.getHeight() < 48 * dp || l.getChildCount() == 0) continue;
            final View first = l.getChildAt(0);
            if ((long) first.getWidth() * first.getHeight() * 10 >= (long) l.getWidth() * l.getHeight() * 7) continue;     // 一屏一页的那种翻页容器，不是一行行的列表
            final Bitmap hw = Dust.hard(l, 1f);
            if (hw == null) continue;
            final int drawnBefore = Rows.drawnHits;
            final Snap snap = new Snap(l, hw);
            snaps.add(snap);
            // 可选的另一种拍法（默认关，dust.pixels 设成 1 打开）：有些列表的行里是“自己画字”的部件，照着控件重画的那张图里没有这些字，
            // 粒子里就只剩头像。打开后这种列表改拍屏幕上的真实画面，拍到了就换上；没来得及（那一行已经没了）就还用重画的那张
            if (Rows.drawnHits != drawnBefore && Tune.f("dust.pixels", 0f) > 0.5f) pixels(a, snap, l);
            if (o != null && o.getParent() == l) {
                originKey = Rows.key(l, o);
                originLook = Rows.look(o);
            }
        }
        Dust.warm(decor, 12000);
    }

    /** 这扇窗里看得见的列表，大的在前。 */
    static ArrayList<ViewGroup> lists(View decor) {
        final ArrayList<ViewGroup> out = new ArrayList<>();
        collect(decor, out, new int[]{6000});
        return out;
    }

    private static void collect(View v, ArrayList<ViewGroup> out, int[] budget) {
        if (budget[0]-- <= 0 || v.getVisibility() != View.VISIBLE || !(v instanceof ViewGroup)) return;
        final ViewGroup g = (ViewGroup) v;
        if (Rows.isList(v) && v.getWidth() > 0 && v.isShown()) {
            int i = 0;
            final long area = (long) v.getWidth() * v.getHeight();
            while (i < out.size() && (long) out.get(i).getWidth() * out.get(i).getHeight() >= area) i++;
            out.add(i, g);
        }
        for (int i = 0; i < g.getChildCount(); i++) collect(g.getChildAt(i), out, budget);
    }

    /**
     * 列表“现在长什么样”的指纹，变了才值得细看。总条数也算进去：主页的聊天列表删掉一行后，
     * 屏幕上还是那十几个格子、位置大小一点没变（只是每格换了内容），光看格子看不出少了一行（2026-12-04 真机上就漏在这）。
     */
    /** 把这个列表在屏幕上的真实画面拍下来（异步，一两帧内回来）。确认框是另一扇窗，不会被拍进来。 */
    private static void pixels(final Activity a, final Snap s, final ViewGroup l) {
        try {
            final View decor = a.getWindow().peekDecorView();
            final int[] at = new int[2];
            l.getLocationInWindow(at);
            final android.graphics.Rect src = new android.graphics.Rect(at[0], at[1], at[0] + l.getWidth(), at[1] + l.getHeight());
            if (!src.intersect(0, 0, decor.getWidth(), decor.getHeight()) || src.width() < 8 || src.height() < 8) return;
            final Bitmap b = Bitmap.createBitmap(src.width(), src.height(), Bitmap.Config.ARGB_8888);
            final int gen = generation, ox = src.left - at[0], oy = src.top - at[1];
            PixelCopy.request(a.getWindow(), src, b, r -> {
                if (r != PixelCopy.SUCCESS || !armed || gen != generation || !snaps.contains(s) || s.used) {
                    b.recycle();
                    return;
                }
                final Bitmap old = s.hw;
                s.hw = b;
                s.px = ox;
                s.py = oy;
                s.real = true;
                if (old != null && !old.isRecycled()) old.recycle();
            }, MAIN);
        } catch (Throwable t) {
            Main.w("vanish: no screen snapshot of the list: " + t);
        }
    }

    private static long finger(ViewGroup l) {
        long f = l.getChildCount() + 1000003L * (Rows.count(l) + 2);
        for (int i = 0; i < l.getChildCount(); i++) {
            final View c = l.getChildAt(i);
            f = f * 31 + System.identityHashCode(c) + c.getTop() * 7L + c.getHeight();
        }
        return f == 0 ? 1 : f;
    }

    private static void clearSnaps() {
        for (Snap s : snaps) if (s.hw != null && !s.hw.isRecycled()) s.hw.recycle();
        snaps.clear();
    }

    // ================================================================= 盯着：少了谁

    private static final Runnable TICK = new Runnable() {
        @Override
        public void run() {
            check();
            if (armed) MAIN.postDelayed(this, 80);
        }
    };

    private static final ViewTreeObserver.OnPreDrawListener PRE = () -> {
        check();
        return true;
    };

    private static void watch(Activity a) {
        final View decor = a.getWindow() == null ? null : a.getWindow().peekDecorView();
        if (decor == watched || decor == null) return;
        unwatch();
        watched = decor;
        decor.getViewTreeObserver().addOnPreDrawListener(PRE);
    }

    private static void unwatch() {
        if (watched == null) return;
        try {
            watched.getViewTreeObserver().removeOnPreDrawListener(PRE);
        } catch (Throwable ignored) {
        }
        watched = null;
    }

    private static boolean checking;
    private static long tailAt;
    private static volatile long lastDbAt;

    private static void check() {
        if (!armed || checking) return;
        checking = true;
        try {
            final long now = SystemClock.uptimeMillis();
            if (now > expires) {
                disarm("nothing happened");
                return;
            }
            final boolean up = dialogUp();
            if (up) dialogSeen = now;
            if (!confirmed && pending != null && !up && now - dialogSeen > 150) {
                // 确认框关了，而我没读到你点的是“确定”。不马上作罢：再等几秒，这期间只认“真的少了一行 / 整页关了”这种硬证据
                pending = null;
                grace = true;
                expires = Math.min(expires, now + 4000);
            }
            final Activity a = act.get();
            if (a == null || a.isDestroyed()) {
                disarm("page gone");
                return;
            }
            boolean hit = false;
            for (int i = 0; i < snaps.size(); i++) if (lost(snaps.get(i))) hit = true;
            if (hit) {
                // 不马上收工：多选删除时微信是一条一条删的（十几条前后拖了四分之一秒，2026-12-04 真机上只演了第一条，后面的全漏了）。
                // 这一批删完之前接着盯，少一条演一条；最后一次有动静之后安静一会儿才收
                tailAt = now;
                puffed = true;
                page = null;
                expires = Math.max(expires, now + 3000);
            }
            if (tailAt != 0) {
                if (now - Math.max(tailAt, lastDbAt) > (long) Tune.f("dust.tail", 700f)) disarm("played");
                return;
            }
            if (recallWord) {
                if (changed()) disarm("played");
                return;
            }
            if (confirmed && !puffed && !hint && !up && leaving == null && !a.isFinishing() && now - Math.max(dialogSeen, confirmAt) > (long) Tune.f("dust.puffWait", 1000f)) puff();      // 等久一点再兜底：有的列表确认之后要过零点几秒那一行才真没
        } catch (Throwable t) {
            oops("check", t);
        } finally {
            checking = false;
        }
    }

    /** 数据库里真的删了消息（Trace 那边看到的，可能在别的线程）。 */
    private static final java.util.regex.Pattern IDS = java.util.regex.Pattern.compile("msgid\\s*(?:=|in)\\s*\\(?([0-9,\\s?'\"]+)", java.util.regex.Pattern.CASE_INSENSITIVE);

    /** 数据库里真删了消息。where 是删除条件（可能带问号占位，也可能把号码直接写在里面），args 是占位的值。删一条、一次删好几条都认。 */
    static void dbDeleted(String where, Object[] args) {
        if (!armed) return;
        dbDeletes++;
        lastDbAt = SystemClock.uptimeMillis();
        if (where != null && where.toLowerCase().contains("msgid")) {
            synchronized (deletedKeys) {
                if (args != null) {
                    for (Object o : args) {
                        if (o instanceof Number) deletedKeys.add("m" + ((Number) o).longValue());
                        else if (o instanceof String && ((String) o).matches("\\d{1,18}")) deletedKeys.add("m" + o);
                    }
                }
                final java.util.regex.Matcher m = IDS.matcher(where);
                while (m.find()) {
                    for (String n : m.group(1).split("[^0-9]+")) if (!n.isEmpty() && n.length() <= 18) deletedKeys.add("m" + n);
                }
            }
        }
        MAIN.post(() -> {
            for (Snap s : snaps) s.finger = 0;
            check();
        });
    }

    private static final Paint CLEAR = new Paint();

    static {
        CLEAR.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.CLEAR));
    }

    /** 这个列表里是不是有行被删了；是的话当场放粒子、补位，返回 true。 */
    private static boolean lost(Snap s) {
        final ViewGroup list = s.list.get();
        if (list == null || !list.isAttachedToWindow() || !list.isShown()) return false;
        final long fp = finger(list);
        if (fp == s.finger) return false;
        s.finger = fp;

        final HashMap<String, ArrayList<View>> cur = new HashMap<>();
        for (int i = 0; i < list.getChildCount(); i++) {
            final View c = list.getChildAt(i);
            if (c.getVisibility() != View.VISIBLE || c.getHeight() <= 0) continue;
            final String k = Rows.key(list, c);
            ArrayList<View> l = cur.get(k);
            if (l == null) cur.put(k, l = new ArrayList<>());
            l.add(c);
        }
        final ArrayList<Row> gone = new ArrayList<>();
        for (Row r : s.rows) {
            r.victim = r.played;
            if (r.played) continue;
            final ArrayList<View> l = cur.get(r.key);
            if (l == null || l.isEmpty()) {
                r.now = null;
                gone.add(r);
            } else {
                r.now = l.remove(0);
                r.lastTop = r.now.getTop();
            }
        }
        if (gone.isEmpty()) {
            // 总条数已经少了、但屏幕上每一行都还认得出来：多半是列表数据换了、画面还没跟上。下一帧接着看，别就此放过
            final int c = Rows.count(list);
            if (s.count >= 0 && c >= 0 && c < s.count) s.finger = 0;
            return false;
        }

        // 少了的这些，哪几个是真被删了（而不是滚出去了、或者只是内容变了）
        final ArrayList<Row> victims = new ArrayList<>();
        synchronized (deletedKeys) {
            for (Row r : gone) if (deletedKeys.contains(r.key)) victims.add(r);       // 数据库里点名删掉的消息
        }
        if (victims.isEmpty() && soft) {
            // 没读到“删除”的那种：数据库里得确实删过消息、列表条数也确实少了，才认；而且只认消息行
            final int nowCount = Rows.count(list);
            if (dbDeletes > 0 && s.count >= 0 && nowCount >= 0 && nowCount < s.count) {
                for (Row r : gone) if (r.key.charAt(0) == 'm' && victims.size() < s.count - nowCount) victims.add(r);
            }
        } else if (victims.isEmpty()) {
            final int nowCount = Rows.count(list);
            if (s.count >= 0 && nowCount >= 0 && nowCount < s.count) {                // 列表总条数少了几条，就认几条
                final int[] at = new int[2];
                list.getLocationOnScreen(at);
                final float px = ox - at[0], py = oy - at[1];
                gone.sort((p, q) -> Float.compare(dist(p, px, py), dist(q, px, py)));
                for (int i = 0; i < gone.size() && i < s.count - nowCount; i++) victims.add(gone.get(i));
            } else if (originKey != null && originKey.charAt(0) != 's') {            // 条数看不出来：只认你手指按的那一行
                for (Row r : gone) if (r.key.equals(originKey)) victims.add(r);
            }
        }
        if (victims.isEmpty()) return false;

        int l = Integer.MAX_VALUE, t = Integer.MAX_VALUE, r = 0, b = 0;
        // 接着删的后几条：前面的空已经补上了的话，它们现在不在拍照时的位置上，粒子要从它们现在的位置起
        int shift = 0;
        if (SystemClock.uptimeMillis() > s.flipEnds && s.flipGen > 0) {
            for (Row v : victims) if (v.lastTop != Integer.MIN_VALUE) {
                shift = v.lastTop - v.t;
                break;
            }
        }
        final int nc = Rows.count(list);
        if (nc >= 0) s.count = nc;
        for (Row v : victims) {
            v.victim = true;
            v.played = true;
            l = Math.min(l, v.l);
            t = Math.min(t, v.t);
            r = Math.max(r, v.r);
            b = Math.max(b, v.b);
        }
        s.used = true;
        final Bitmap bmp = Dust.soft(s.hw, l - s.px, t - s.py, r - s.px, b - s.py);
        if (bmp == null) return false;
        if (victims.size() > 1) {
            final Canvas c = new Canvas(bmp);
            for (Row o : s.rows) if (!o.victim && o.b > t && o.t < b) c.drawRect(o.l - l, o.t - t, o.r - l, o.b - t, CLEAR);     // 夹在中间没被删的行，从图上抠掉
        }
        final int[] at = new int[2];
        list.getLocationOnScreen(at);
        final Dust.Item played = Dust.play(list, bmp, at[0] + l, at[1] + t + shift, Dust.OUT, null, null);
        if (played == null) return false;
        Main.i("vanish: " + victims.size() + " row(s) dissolved in " + list.getClass().getSimpleName() + (soft ? " (no label read, went by the database)" : "") + (s.real ? " (from the real screen picture)" : ""));
        // 定下的做法：等粒子散完了，剩下的行再滑过去补位（之前是一边散一边补）
        if (Tune.f("dust.flip", 1f) > 0.5f) flip(s, list, (long) (played.total() * 1000f * Tune.f("dust.gapAfter", 0.92f)));
        return true;
    }

    private static float dist(Row r, float x, float y) {
        final float cx = (r.l + r.r) / 2f - x, cy = (r.t + r.b) / 2f - y;
        return cx * cx + cy * cy;
    }

    /** 剩下的行：先站在各自原来的位置上，再滑到新位置去（把被删那一行留下的空补上）。 */
    private static final android.view.animation.Interpolator GLIDE = new android.view.animation.PathInterpolator(0.3f, 0f, 0.2f, 1f);

    /**
     * 剩下的行先原地不动留着空位，等 wait 毫秒（粒子散完）再滑过去补上。
     *
     * 列表自己也会给剩下的行做“滑上来”的动画（有些应用的列表会这样）。定下的是“散完再补位”，所以这里要把它那一下接过来：
     * 它给某一行起了动画，我们就停掉它的、换成我们的（每行最多接三次，再多就是它坚持要动，让给它）。
     * 这一行被重新排了版（位置真变了）或者被拿走了，照旧松手。
     * 还有一种：发现少了一行的那一刻，列表还没来得及重新排版，这时没有行可挪——接下来几帧接着看，排了再接。
     */
    private static void flip(final Snap s, final ViewGroup list, final long wait) {
        final long t0 = SystemClock.uptimeMillis();
        final Runnable[] again = new Runnable[1];
        final int[] tries = {0};
        again[0] = () -> {
            if (!list.isAttachedToWindow()) return;
            final long left = wait - (SystemClock.uptimeMillis() - t0);
            if (flipNow(s, list, Math.max(0, left)) || ++tries[0] > 30 || left < 300) return;
            list.postOnAnimation(again[0]);
        };
        again[0].run();
    }

    /** 现在就接。返回 false = 现在还没有行需要挪（列表还没重新排版）。 */
    private static boolean flipNow(Snap s, ViewGroup list, long wait) {
        final int n = list.getChildCount();
        final View[] v = new View[n];
        final float[] dy = new float[n];
        final HashMap<String, Row> by = new HashMap<>();
        for (Row r : s.rows) if (!r.victim && !by.containsKey(r.key)) by.put(r.key, r);
        boolean any = false;
        for (int i = 0; i < n; i++) {
            v[i] = list.getChildAt(i);
            final Row r = v[i].getVisibility() == View.VISIBLE ? by.remove(Rows.key(list, v[i])) : null;
            dy[i] = r == null ? Float.NaN : r.top - v[i].getTop();
            if (r != null && Math.abs(dy[i]) >= 1f) any = true;
        }
        if (!any) return false;
        final int gen = ++s.flipGen;          // 从这一刻起，上一次补位（如果还在）就不再碰这些行了
        // 新滚进来的行（原来不在屏幕上）：跟着离它最近的老邻居一起动
        float last = Float.NaN;
        for (int i = 0; i < n; i++) if (Float.isNaN(dy[i])) dy[i] = last; else last = dy[i];
        last = Float.NaN;
        for (int i = n - 1; i >= 0; i--) if (Float.isNaN(dy[i])) dy[i] = last; else last = dy[i];
        final float[] set = new float[n];
        final int[] top = new int[n], took = new int[n];
        final boolean[] off = new boolean[n];
        final float max = list.getHeight();
        int mine = 0, theirs = 0;
        for (int i = 0; i < n; i++) {
            top[i] = v[i].getTop();
            if (Float.isNaN(dy[i]) || Math.abs(dy[i]) < 1f || Math.abs(dy[i]) > max) {
                off[i] = true;                    // 不用动
                continue;
            }
            if (v[i].getTranslationY() != 0f) {
                theirs++;                         // 列表自己已经给它摆好了“从原位滑过来”的起点：接过来
                v[i].animate().cancel();
                took[i]++;
            }
            set[i] = dy[i];
            v[i].setTranslationY(dy[i]);
            mine++;
        }
        Main.i("vanish: gap stays open " + wait + " ms, then " + mine + " row(s) glide over" + (theirs > 0 ? " (" + theirs + " taken over from the list's own animation)" : ""));
        final float hold = Math.max(0f, wait + Tune.f("dust.gapDelay", 0f)), glide = Math.max(1f, Tune.f("dust.gapMs", 380f));
        s.flipEnds = SystemClock.uptimeMillis() + (long) (hold + glide);
        final ValueAnimator an = ValueAnimator.ofFloat(0f, hold + glide);
        an.setDuration((long) (hold + glide));
        an.setInterpolator(new android.view.animation.LinearInterpolator());
        an.addUpdateListener(x -> {
            if (gen != s.flipGen) {
                x.cancel();                     // 又删了一条、新的一次补位接手了
                return;
            }
            final float ms = (Float) x.getAnimatedValue();
            final float f = ms <= hold ? 1f : 1f - GLIDE.getInterpolation(Math.min(1f, (ms - hold) / glide));
            for (int i = 0; i < n; i++) {
                if (off[i]) continue;
                if (v[i].getTop() != top[i] || !v[i].isAttachedToWindow()) {
                    // 这一行被重新排了版，或者被拿走了：松手
                    off[i] = true;
                    if (v[i].getTranslationY() == set[i]) v[i].setTranslationY(0f);
                    continue;
                }
                if (v[i].getTranslationY() != set[i]) {
                    // 位移不是我上一次设的那个数了：列表自己（或者别的模块）在动它。头三次接过来，再多就让
                    if (took[i] >= 3) {
                        off[i] = true;
                        continue;
                    }
                    took[i]++;
                    v[i].animate().cancel();
                }
                set[i] = dy[i] * f;
                v[i].setTranslationY(set[i]);
            }
        });
        an.start();
        return true;
    }

    /** 自己撤回：那条消息还在原位，但换成了一行“你撤回了一条消息”。把原来的气泡放成粒子。 */
    private static boolean changed() {
        if (originKey == null || originKey.charAt(0) != 'm' || originLook == null) return false;
        for (Snap s : snaps) {
            final ViewGroup list = s.list.get();
            if (list == null || !list.isAttachedToWindow()) continue;
            for (Row r : s.rows) {
                if (!r.key.equals(originKey)) continue;
                for (int i = 0; i < list.getChildCount(); i++) {
                    final View c = list.getChildAt(i);
                    if (!originKey.equals(Rows.key(list, c))) continue;
                    if (originLook.equals(Rows.look(c))) return false;        // 还是原样
                    final Bitmap bmp = Dust.soft(s.hw, r.l, r.t, r.r, r.b);
                    final int[] at = new int[2];
                    list.getLocationOnScreen(at);
                    if (bmp == null || Dust.play(list, bmp, at[0] + r.l, at[1] + r.t, Dust.OUT, null, null) == null) return false;
                    Main.i("vanish: recalled bubble dissolved");
                    return true;
                }
                return false;
            }
        }
        return false;
    }

    /** 确认了、但页面上什么都没少（拉黑、清空聊天记录）：从你点的那一行上吹起一层粒子。 */
    private static void puff() {
        puffed = true;

        for (Snap s : snaps) {
            final ViewGroup l = s.list.get();
            if (l != null) Main.i("vanish: nothing left the list: " + l.getClass().getSimpleName() + " total " + s.count + " -> " + Rows.count(l)
                    + ", rows " + s.rows.size() + " -> " + l.getChildCount() + ", db deletes " + dbDeletes + ", tapped row " + (originKey == null ? "unknown" : originKey.substring(0, 1)));
        }
        final View v = origin == null ? null : origin.get();
        if (v == null || !v.isAttachedToWindow() || !v.isShown() || v.getHeight() <= 0) return;
        final View root = v.getRootView();
        if (v.getHeight() > root.getHeight() * 0.6f) return;
        final Bitmap b = Dust.shot(v);
        if (b == null) return;
        final int[] at = new int[2];
        v.getLocationOnScreen(at);
        if (Dust.play(v, b, at[0], at[1], Dust.OUT, v, null) != null) Main.i("vanish: puff on the tapped row");
    }

    // ================================================================= 整页

    private static void finished(Activity a) {
        final long now = SystemClock.uptimeMillis();
        if (armed && tailAt == 0 && !soft && !hint && (confirmed || (grace && maybe)) && page != null && act != null && act.get() == a && now - Math.max(confirmAt, dialogSeen) < 6000) {
            leaving = page;
            page = null;
            leavingX = pageX;
            leavingY = pageY;
            leaveUntil = now + 1500;
            leftOn = null;
            disarm("page closed");
            try {
                a.overridePendingTransition(0, 0);       // 不要系统那个“向右滑走”，直接换成粒子
            } catch (Throwable ignored) {
            }
            MAIN.postDelayed(() -> {
                if (SystemClock.uptimeMillis() >= leaveUntil) leaving = null;
            }, 1600);
        } else if (leaving != null && now < leaveUntil) {
            try {
                a.overridePendingTransition(0, 0);       // 连着关好几页的（设置页、资料页一起关）
            } catch (Throwable ignored) {
            }
        }
    }

    static void resumed(Activity a) {
        if (leaving == null) return;
        if (SystemClock.uptimeMillis() > leaveUntil) {
            leaving = null;
            return;
        }
        MAIN.post(() -> playLeaving(a, 0));
    }

    private static void playLeaving(Activity a, int tries) {
        final Bitmap b = leaving;
        if (b == null || a.isFinishing() || a.isDestroyed() || (leftOn != null && leftOn.get() == a)) return;
        final View decor = a.getWindow() == null ? null : a.getWindow().peekDecorView();
        if (decor == null || !decor.isAttachedToWindow()) {
            if (tries < 6) MAIN.postDelayed(() -> playLeaving(a, tries + 1), 40);
            return;
        }
        if (Dust.play(decor, b, leavingX, leavingY, Dust.OUT, null, null) != null) {
            leftOn = new WeakReference<>(a);
            Main.i("vanish: page dissolved over " + a.getClass().getSimpleName());
        }
    }

    // ================================================================= 自查（开发用，不删任何东西）

    /** 当前页面上的列表：每个有几行、总共几条、每一行是按什么认出来的。只报数，不报内容。 */
    static void report() {
        try {
            final Activity a = Popups.top;
            final View decor = a == null || a.getWindow() == null ? null : a.getWindow().peekDecorView();
            if (decor == null) {
                Main.i("check: no page");
                return;
            }
            final ArrayList<ViewGroup> lists = new ArrayList<>();
            collect(decor, lists, new int[]{6000});
            final View footer = V.find(decor, x -> x.getVisibility() == View.VISIBLE && V.isA(x, "com.tencent.mm.pluginsdk.ui.chat.ChatFooter") && x.isShown());
            Main.i("check: " + a.getClass().getSimpleName() + ", " + lists.size() + " list(s), chat page " + (footer != null ? "yes" : "no"));
            for (ViewGroup l : lists) {
                int m = 0, d = 0, id = 0, sig = 0;
                String extra = "";
                for (int i = 0; i < l.getChildCount(); i++) {
                    final View c = l.getChildAt(i);
                    switch (Rows.key(l, c).charAt(0)) {
                        case 'm':
                            if (m++ == 0) {
                                final View body = Rows.content(c);
                                extra = " | first message row " + c.getWidth() + "x" + c.getHeight() + ", body " + (body == c ? "= whole row" : body.getClass().getSimpleName() + " " + body.getWidth() + "x" + body.getHeight());
                            }
                            break;
                        case 'd': d++; break;
                        case 'i': id++; break;
                        default: sig++;
                    }
                }
                if (l.getChildCount() > 0) Main.i("check:     row: " + shape(l.getChildAt(l.getChildCount() / 2)));
                Main.i("check:   " + l.getClass().getName() + " " + l.getWidth() + "x" + l.getHeight() + " rows=" + l.getChildCount() + " total=" + Rows.count(l)
                        + " by message=" + m + " by data=" + d + " by id=" + id + " by look=" + sig + extra);
            }
        } catch (Throwable t) {
            Main.w("check: " + t);
        }
    }

    /** 一行的骨架：它自己和里面带标签的视图各是什么类、标签是什么类、认不认得出消息。只有类名，没有内容。 */
    private static String shape(View row) {
        final StringBuilder b = new StringBuilder();
        b.append(row.getClass().getName());
        final Object t = row.getTag();
        b.append(" tag=").append(t == null ? "none" : t.getClass().getName() + supers(t.getClass())).append(Rows.msgIn(t) != null ? " (has message)" : "");
        final ArrayList<String> seen = new ArrayList<>();
        tags(row, row, seen, new int[]{400});
        for (String x : seen) b.append(" ; ").append(x);
        if (t != null && Rows.msgIn(t) == null) {
            b.append(" ; holder fields:");
            int n = 0;
            for (Class<?> k = t.getClass(); k != null && k != Object.class && n < 40; k = k.getSuperclass()) {
                for (java.lang.reflect.Field f : k.getDeclaredFields()) {
                    final Class<?> ft = f.getType();
                    if (java.lang.reflect.Modifier.isStatic(f.getModifiers()) || ft.isPrimitive() || View.class.isAssignableFrom(ft) || ft.getName().startsWith("java.") || ft.getName().startsWith("android.")) continue;
                    b.append(' ').append(ft.getName());
                    if (++n >= 40) break;
                }
            }
        }
        return b.toString();
    }

    private static String supers(Class<?> c) {
        final StringBuilder b = new StringBuilder();
        for (Class<?> k = c.getSuperclass(); k != null && k != Object.class; k = k.getSuperclass()) b.append(" < ").append(k.getName());
        return b.toString();
    }

    private static void tags(View root, View v, ArrayList<String> out, int[] budget) {
        if (budget[0]-- <= 0 || out.size() >= 10) return;
        if (v != root && v.getTag() != null) {
            final Object t = v.getTag();
            final String n = t.getClass().getName();
            if (!n.startsWith("java.")) {
                final String line = v.getClass().getSimpleName() + (v.getVisibility() == View.VISIBLE ? "" : "(hidden)") + " tag=" + n + (Rows.msgIn(t) != null ? " (has message)" : "");
                if (!out.contains(line)) out.add(line);
            }
        }
        if (v instanceof ViewGroup) {
            final ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) tags(root, g.getChildAt(i), out, budget);
        }
    }

    /** 拿当前页面最大那个列表中间的一行演一遍：碎掉吹走，过一会儿拼回来。 */
    static void demo() {
        try {
            final Activity a = Popups.top;
            final View decor = a == null || a.getWindow() == null ? null : a.getWindow().peekDecorView();
            if (decor == null) return;
            final ArrayList<ViewGroup> lists = new ArrayList<>();
            collect(decor, lists, new int[]{6000});
            for (ViewGroup l : lists) {
                if (l.getChildCount() < 2) continue;
                final View first = l.getChildAt(0);
                if ((long) first.getWidth() * first.getHeight() * 10 >= (long) l.getWidth() * l.getHeight() * 7) continue;
                final View row = l.getChildAt(l.getChildCount() / 2);
                final View v = Rows.rowMsg(row, null) != null ? Rows.content(row) : row;
                final Bitmap b = Dust.shot(v);
                final int[] at = new int[2];
                v.getLocationOnScreen(at);
                if (b == null || Dust.play(v, b, at[0], at[1], Dust.OUT, v, null) == null) {
                    Main.i("demo: cannot play here");
                    return;
                }
                v.setTransitionAlpha(0f);
                Main.i("demo: dissolving a " + v.getWidth() + "x" + v.getHeight() + " piece of " + l.getClass().getSimpleName());
                MAIN.postDelayed(() -> {
                    final Bitmap b2 = v.isAttachedToWindow() ? Dust.shot(v) : null;
                    v.getLocationOnScreen(at);
                    if (b2 == null || Dust.play(v, b2, at[0], at[1], Dust.IN, v, () -> v.setTransitionAlpha(1f)) == null) v.setTransitionAlpha(1f);
                }, 2600);
                MAIN.postDelayed(() -> v.setTransitionAlpha(1f), 6000);
                return;
            }
            Main.i("demo: no list on this page");
        } catch (Throwable t) {
            Main.w("demo: " + t);
        }
    }

    // ================================================================= 收场

    private static void disarm(String why) {
        if (!armed) return;
        if (soft && !"played".equals(why)) why = null;      // 只是弹了个不相干的框：不往日志里记
        armed = confirmed = puffed = recallWord = maybe = grace = soft = hint = false;
        pending = null;
        tailAt = 0;
        dialogs.clear();
        clearSnaps();
        page = null;
        origin = null;
        originKey = originLook = null;
        unwatch();
        MAIN.removeCallbacks(TICK);
        if (why != null) Main.i("vanish: done (" + why + ")");
    }
}
