package dev.xiao.stardust;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.Application;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextPaint;
import android.text.TextUtils;
import android.util.Log;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.ViewTreeObserver;

import java.io.File;
import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Map;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

/**
 * 对方撤回消息时的动画。消息留不留，完全是 WeKit「防撤回」在管，这里只配合着演：
 *
 *   对方撤回 → 那条消息连同对方的头像、名字一起碎成粒子吹走 → 原位淡出一行“某某撤回了一条消息” → 停一会儿 → 这行字也碎成粒子吹走
 *            → 头像、名字、消息一起从粒子里重新拼回来，拼成的就是 WeKit 给它的样子（变淡的气泡 + 旁边的小角标）。
 *
 *   WeKit 没开防撤回（或者那条它没留）：微信照常把气泡换成它自己的撤回提示，这里只放前半段——气泡碎掉吹走。
 *
 * 怎么和 WeKit 不打架：
 *   - 知道“有人撤回了”用的是和 WeKit 同一个入口（微信解析那条撤回通知的方法），但只在它后面看一眼，不改里面任何东西；
 *     入口的名字直接读 WeKit 自己找好存下的那份（只读），读不到再用这个微信版本上核对过的名字。
 *   - WeKit 留没留这条消息，看它在结果里做的那个记号（把通知的类型抹掉），自己不做判断、不碰数据库。
 *   - WeKit 用“透明度”把气泡变淡、把角标变淡，每次重新绑定都会重设。这里藏气泡用的是系统另一个互不相干的开关（过渡透明度），
 *     两边各管各的，谁也不会把谁的值冲掉；动画一结束就把这个开关还原，留下的就是 WeKit 的原样。
 *   - 藏的是这一行里的几块（头像那块、名字和气泡那块、WeKit 的角标），行里的时间条不动；提示字画在这一行自己的浮层上，不加子视图、不改标签、不改位移。
 *     拍“本来的样子”时会把 WeKit 的变淡临时还原一下、拍完当场改回去，中间不出画面。
 *   - 列表滚动、这一行被回收再利用：每一帧核对“这一行还是不是那条消息”，不是了立刻把上一行还原、换到新的那一行上。
 */
final class Recall {
    private Recall() {}

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final String TYPE_KEY = ".sysmsg.$type";
    private static final ArrayList<Session> live = new ArrayList<>();
    private static final long[] recent = new long[8];
    private static int recentAt;

    static void hook(final Application app, final ClassLoader cl) {
        load(app);
        AntiRecall.load(app);
        MAIN.post(() -> loop(1500));
        new Thread(() -> {
            try {
                final Method m = locate(app, cl);
                if (m == null) {
                    Main.w("recall: cannot find the revoke-notice parser in this WeChat, no recall animation");
                    return;
                }
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam p) {
                        try {
                            seen(p);
                        } catch (Throwable t) {
                            Main.w("recall: " + t);
                        }
                    }
                });
                Main.i("recall: watching " + m.getDeclaringClass().getName() + "." + m.getName());
            } catch (Throwable t) {
                Main.e("recall: hook failed", t);
            }
        }, "stardust-recall").start();
    }

    /** 微信解析“撤回通知”的那个方法：先读 WeKit 找好的，再退到核对过的名字。 */
    private static Method locate(Application app, ClassLoader cl) {
        try {
            final File ext = app.getExternalFilesDir(null);
            if (ext != null && ext.getParentFile() != null) {
                final File f = new File(ext.getParentFile(), "WeKit/dex_cache/XML 解析钩子服务.json");
                if (f.isFile()) {
                    final String d = new org.json.JSONObject(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8)).optString("methodXmlParser", "");
                    final int arrow = d.indexOf(";->"), paren = d.indexOf('(');
                    if (d.startsWith("L") && arrow > 1 && paren > arrow) {
                        final Method m = parser(cl, d.substring(1, arrow).replace('/', '.'), d.substring(arrow + 3, paren));
                        if (m != null) return m;
                    }
                }
            }
        } catch (Throwable t) {
            Main.i("recall: WeKit's cache not readable (" + t + "), using the built-in name");
        }
        return parser(cl, "com.tencent.mm.sdk.platformtools.fa", "d");        // 微信 8.0.78 上核对过
    }

    private static Method parser(ClassLoader cl, String cls, String name) {
        try {
            if (cls.startsWith("com.tencent.mm.ui.")) return null;            // WeKit 没找到时放的占位
            for (Method m : Class.forName(cls, false, cl).getDeclaredMethods()) {
                final Class<?>[] p = m.getParameterTypes();
                if (m.getName().equals(name) && Modifier.isStatic(m.getModifiers()) && Map.class.isAssignableFrom(m.getReturnType())
                        && p.length == 3 && p[0] == String.class && p[1] == String.class && p[2] == String.class) return m;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** 解析完一条通知（可能在后台线程）。是撤回就记下是哪条消息，转到主线程去演。只读。 */
    private static void seen(XC_MethodHook.MethodHookParam p) {
        final Object[] a = p.args;
        if (a.length < 2 || !"sysmsg".equals(a[1]) || !(a[0] instanceof String) || !((String) a[0]).contains("revokemsg")) return;
        if (!(p.getResult() instanceof Map)) return;
        final Map<?, ?> map = (Map<?, ?>) p.getResult();
        final Object id = map.get(".sysmsg.revokemsg.newmsgid");
        if (id == null) return;
        final long svr;
        try {
            svr = Long.parseUnsignedLong(String.valueOf(id).trim());
        } catch (Throwable t) {
            return;
        }
        final Object text = map.get(".sysmsg.revokemsg.replacemsg");
        final String t = text == null ? null : String.valueOf(text).trim();
        AntiRecall.decide(map, svr, own(t));            // 内置的防撤回：要留就在这里把通知的类型抹掉（这是整个模块唯一改微信数据的地方）
        if (!Dust.on() || Tune.f("recall", 1f) < 0.5f) return;
        MAIN.post(() -> begin(svr, t, map));
    }

    private static void begin(long svr, String text, Map<?, ?> map) {
        for (long r : recent) if (r == svr) return;                           // 同一条通知微信会解析好几遍
        if (own(text)) {
            recent[recentAt++ % recent.length] = svr;
            Main.i("recall: that notice is about your own recall, nothing to play here");
            return;
        }
        final Activity a = Popups.top;
        final View decor = a == null || a.getWindow() == null ? null : a.getWindow().peekDecorView();
        // 不按类名找聊天列表（这个版本叫的和资料上不一样）：页面上哪个列表里有绑着这条消息的行，就是它
        ViewGroup list = null;
        View row = null;
        if (decor != null && decor.isAttachedToWindow() && a.hasWindowFocus()) {
            for (ViewGroup l : Vanish.lists(decor)) {
                row = findRow(l, svr);
                if (row != null && inView(l, row)) {
                    list = l;
                    break;
                }
                row = null;
            }
        }
        if (row == null) {
            // 你这会儿没在看这条消息（不在这个聊天里、微信在后台、或者它滚出屏幕了）。定下的做法（2026-12-04）：没看到动画的，等你看到这条消息时补演一遍。
            // 先等一下 WeKit 做记号：它留住了才记，没留住的微信自己已经换成提示了，没什么可演
            MAIN.postDelayed(() -> {
                if (keptMark(map)) missed(svr, text, 0);
            }, 250);
            return;
        }
        recent[recentAt++ % recent.length] = svr;
        final Object m = msgOf(row, svr);
        if (m != null && Rows.mine(m)) {
            Main.i("recall: the recalled message (type " + Rows.type(m) + ") is one of yours, nothing to play here");
            return;
        }
        play(list, row, new Wx(svr, text, map, 0));
    }

    /** 这条留没留住（内置的防撤回或者 WeKit）：看通知结果里的类型是不是被抹掉了。 */
    private static boolean keptMark(Map<?, ?> map) {
        try {
            return map != null && map.containsKey(TYPE_KEY) && map.get(TYPE_KEY) == null;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 这一行是不是大半都露在屏幕上（露个边的不算“看到了”）。 */
    static boolean inView(ViewGroup list, View row) {
        final Rect r = new Rect();
        return row.getHeight() > 0 && row.isShown() && list.isShown() && row.getGlobalVisibleRect(r) && r.height() * 10 >= row.getHeight() * 7;
    }

    static boolean busy() {
        return !live.isEmpty();
    }

    /** 现在同时在演的有几条。 */
    static int count() {
        return live.size();
    }

    /** 在这一行上演一遍。who 说清楚“这条消息怎么认、哪几块一起动、本来长什么样”。 */
    static boolean play(ViewGroup list, View row, Who who) {
        final Session s = new Session(list, who);
        live.add(s);
        return s.start(row);
    }

    private static long nextReplayAt;

    /**
     * 补演一条当时没看到的撤回。定下的做法（2026-12-04）：点进来应该先看到“对方撤回了一条消息”那行字，过两秒，再演动画。
     * 所以这里不演“消息碎掉”那一半：这一行一露面就换成提示字，停两秒（recall.replayHold），字吹走，被留住的消息从粒子拼出来。
     * 一次进来有好几条：提示字同时都在，动画每隔 0.3 秒（recall.stagger）开演一条。
     */
    static boolean replay(ViewGroup list, View row, Who who) {
        final Session s = new Session(list, who);
        live.add(s);
        final long now = SystemClock.uptimeMillis(), hold = (long) (Tune.f("recall.replayHold", 2.0f) * 1000);
        final long at = Math.max(now + hold, nextReplayAt + (long) Math.max(60f, Tune.f("recall.stagger", 300f)));
        nextReplayAt = at;
        return s.startReplay(row, at - now);
    }

    // ----------------------------------------------------------------- 没看到的：记下来，看到时补演

    private static final java.util.LinkedHashMap<Long, String[]> pending = new java.util.LinkedHashMap<>();    // 消息编号 -> {记下的时间, 已经演过几次, 提示字}
    private static final java.util.HashMap<Long, Integer> sight = new java.util.HashMap<>();
    private static File store;
    private static boolean looping;
    private static int scans;

    private static void load(Application app) {
        try {
            store = new File(app.getFilesDir(), "stardust-recalls");
            if (!store.isFile()) return;
            for (String line : new String(Files.readAllBytes(store.toPath()), StandardCharsets.UTF_8).split("\n")) {
                final String[] f = line.split("\t", 4);
                if (f.length == 4) pending.put(Long.parseLong(f[0]), new String[]{f[1], f[2], f[3]});
            }
        } catch (Throwable t) {
            Main.w("recall: cannot read the waiting list: " + t);
        }
    }

    private static void save() {
        if (store == null) return;
        try {
            final StringBuilder b = new StringBuilder();
            for (Map.Entry<Long, String[]> e : pending.entrySet()) {
                final String[] v = e.getValue();
                b.append(e.getKey()).append('\t').append(v[0]).append('\t').append(v[1]).append('\t').append(v[2]).append('\n');
            }
            Files.write(store.toPath(), b.toString().getBytes(StandardCharsets.UTF_8));
        } catch (Throwable t) {
            Main.w("recall: cannot save the waiting list: " + t);
        }
    }

    /** 留住了、但你没看到动画：记下，等这条消息出现在你眼前时再演。 */
    private static void missed(long svr, String text, int tries) {
        if (pending.containsKey(svr) || Tune.f("recall.replay", 1f) < 0.5f || own(text)) return;
        for (long r : recent) if (r == svr && tries == 0) return;
        pending.put(svr, new String[]{String.valueOf(System.currentTimeMillis()), String.valueOf(tries), text == null ? "" : text.replace('\t', ' ').replace('\n', ' ')});
        while (pending.size() > 60) pending.remove(pending.keySet().iterator().next());
        save();
        Main.i("recall: kept, but you were not looking; will play when you see that message (" + pending.size() + " waiting)");
        loop(350);
    }

    private static void loop(long ms) {
        if (looping || pending.isEmpty()) return;
        looping = true;
        MAIN.postDelayed(Recall::scan, ms);
    }

    private static void scan() {
        looping = false;
        boolean front = false;
        try {
            front = scanNow();
        } catch (Throwable t) {
            Main.w("recall: scan: " + t);
        }
        loop(front ? (long) Math.max(60f, Tune.f("recall.stagger", 300f)) : 1500);     // 等着补演的不止一条时，每隔这么久开演下一条（定下的是 0.3 秒）
    }

    /** 有等着补演的时候，隔一会儿看一眼：那条消息现在是不是露在屏幕上了。返回 false = 微信这会儿不在前台。 */
    private static boolean scanNow() {
        if (!Dust.on() || Tune.f("recall", 1f) < 0.5f || Tune.f("recall.replay", 1f) < 0.5f) return false;
        if ((scans++ & 255) == 0) {
            // 等了七天还没看到的，不再等
            final long old = System.currentTimeMillis() - 7L * 24 * 3600 * 1000;
            boolean cut = false;
            for (java.util.Iterator<String[]> it = pending.values().iterator(); it.hasNext(); ) {
                long at = 0;
                try {
                    at = Long.parseLong(it.next()[0]);
                } catch (Throwable ignored) {
                }
                if (at < old) {
                    it.remove();
                    cut = true;
                }
            }
            if (cut) save();
        }
        final Activity a = Popups.top;
        if (a == null || a.isFinishing() || a.getWindow() == null || !a.hasWindowFocus()) {
            sight.clear();
            return false;
        }
        final View decor = a.getWindow().peekDecorView();
        if (decor == null || !decor.isAttachedToWindow()) return false;
        for (ViewGroup l : Vanish.lists(decor)) glance(l);
        return true;
    }

    /**
     * 这个列表里有没有等着补演的撤回露在屏幕上：有就开演（见 replay）。
     * 两处来叫：守着聊天列表的那个检查在列表换行的那一帧叫（赶在这一行画出来之前，所以看不到“消息先闪一下再变成提示字”）；
     * 上面那个隔一会儿看一眼的也叫（兜底）。
     */
    static void glance(ViewGroup l) {
        if (pending.isEmpty() || !Dust.on() || Tune.f("recall", 1f) < 0.5f || Tune.f("recall.replay", 1f) < 0.5f || live.size() >= 12) return;
        for (int i = 0; i < l.getChildCount(); i++) {
            final View c = l.getChildAt(i);
            Rows.rowMsgs(c, MS);
            Object m = null;
            String[] p = null;
            for (int k = 0; k < MS.size() && p == null; k++) {
                final long sv = Rows.svrId(MS.get(k));
                p = sv == 0L ? null : pending.get(sv);
                if (p != null) m = MS.get(k);
            }
            MS.clear();
            if (p == null || notice(Rows.type(m))) continue;
            final long s = Rows.svrId(m);
            if (Rows.mine(m) || own(p[2])) {
                pending.remove(s);                              // 是你自己发的：不演（之前误记进来的也在这清掉）
                save();
                continue;
            }
            if (!inView(l, c)) continue;
            pending.remove(s);
            save();
            recent[recentAt++ % recent.length] = s;
            int tries = 0;
            try {
                tries = Integer.parseInt(p[1]);
            } catch (Throwable ignored) {
            }
            if (replay(l, c, new Wx(s, p[2], null, tries))) Main.i("recall: one you did not see is on screen: note first, then the animation (" + pending.size() + " more waiting)");
        }
    }

    private static boolean notice(int type) {
        return Rows.notice(type);
    }

    /**
     * 这条撤回通知说的是不是“你自己撤回的”。自己撤回归删除类的消散管（气泡吹走，微信换上“你撤回了一条消息”），这里不演：
     * 2026-12-04 真机上自己撤回之后，这里又把它当成“对方撤回、被留住了”演了一遍（消散 → 提示 → 拼回来），看着像一个防撤回的 bug。
     */
    private static boolean own(String text) {
        if (text == null) return false;
        final String t = text.trim();
        return (t.startsWith("你") && (t.contains("撤回") || t.contains("收回"))) || t.startsWith("You recalled") || t.startsWith("You've recalled");
    }

    /** 聊天列表里绑着这条消息的那一行（已经被微信换成系统提示的不算）。 */
    private static View findRow(ViewGroup list, long svr) {
        for (int i = 0; i < list.getChildCount(); i++) {
            final View c = list.getChildAt(i);
            if (is(c, svr)) return c;
        }
        return null;
    }

    private static final ArrayList<Object> MS = new ArrayList<>();

    /** 这一行上挂着的、服务器编号是 svr 的那条消息（先看看得见的部件，见 Rows.rowMsgs）；没有返回 null。 */
    private static Object msgOf(View row, long svr) {
        Rows.rowMsgs(row, MS);
        Object hit = null;
        for (int i = 0; i < MS.size() && hit == null; i++) if (Rows.svrId(MS.get(i)) == svr) hit = MS.get(i);
        MS.clear();
        return hit;
    }

    private static boolean is(View row, long svr) {
        final Object m = msgOf(row, svr);
        return m != null && !notice(Rows.type(m));
    }

    /** WeKit 加在这一行上的小角标（这一行的直接孩子，自己带着 0.4 的透明度，不大）。没有返回 null。 */
    private static View findBadge(View row, View content) {
        if (!(row instanceof ViewGroup)) return null;
        final ViewGroup g = (ViewGroup) row;
        final float dp = row.getResources().getDisplayMetrics().density;
        for (int i = g.getChildCount() - 1; i >= 0; i--) {
            final View c = g.getChildAt(i);
            if (c == content || c instanceof ViewGroup || c.getVisibility() != View.VISIBLE) continue;
            final float a = c.getAlpha();
            if (a > 0.3f && a < 0.5f && c.getHeight() > 0 && c.getHeight() <= 44 * dp) return c;
        }
        return null;
    }

    /** 从 v 到这一行之间，一层层透明度乘起来（WeKit 把气泡变淡就在这里面）。 */
    private static float alphaWithin(View v, View row) {
        float a = 1f;
        View cur = v;
        while (cur != null && cur != row) {
            a *= cur.getAlpha();
            final ViewParent p = cur.getParent();
            cur = p instanceof View ? (View) p : null;
        }
        return a;
    }

    /** 原位的那行提示字。 */
    private static final class Note extends Drawable {
        final String text;
        final TextPaint paint = new TextPaint(TextPaint.ANTI_ALIAS_FLAG);
        final int color;
        int alpha = 255;

        Note(View row, String raw, float maxWidth) {
            final boolean night = (row.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
            color = night ? 0x73FFFFFF : 0x73000000;
            paint.setTextSize(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, Tune.f("recall.noteSp", 13f), row.getResources().getDisplayMetrics()));
            paint.setColor(color);
            text = TextUtils.ellipsize(raw, paint, maxWidth, TextUtils.TruncateAt.END).toString();
        }

        int width() {
            return (int) Math.ceil(paint.measureText(text));
        }

        int height() {
            return (int) Math.ceil(paint.descent() - paint.ascent());
        }

        void paintAt(Canvas c, float left, float top, int a) {
            paint.setColor(color);
            paint.setAlpha((color >>> 24) * a / 255);
            c.drawText(text, left, top - paint.ascent(), paint);
        }

        @Override
        public void draw(Canvas c) {
            final Rect b = getBounds();
            paintAt(c, b.left, b.top, alpha);
        }

        Bitmap bitmap() {
            final Bitmap b = Bitmap.createBitmap(Math.max(1, width()), Math.max(1, height()), Bitmap.Config.ARGB_8888);
            paintAt(new Canvas(b), 0f, 0f, 255);
            return b;
        }

        @Override
        public void setAlpha(int a) {
            alpha = a;
            invalidateSelf();
        }

        @Override
        public void setColorFilter(ColorFilter f) {
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }

    private static final android.graphics.Paint CLEAR = new android.graphics.Paint();

    static {
        CLEAR.setXfermode(new android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.CLEAR));
    }

    private static boolean within(View v, View ancestor) {
        for (View c = v; c != null; ) {
            if (c == ancestor) return true;
            final ViewParent p = c.getParent();
            c = p instanceof View ? (View) p : null;
        }
        return false;
    }

    /** 这一行的 holder 上叫这个名字的视图（时间、头像这些，微信没改名）。 */
    private static View part(View row, String field) {
        try {
            final Object h = row.getTag();
            if (h == null) return null;
            for (Class<?> k = h.getClass(); k != null && k != Object.class; k = k.getSuperclass()) {
                try {
                    final java.lang.reflect.Field f = k.getDeclaredField(field);
                    f.setAccessible(true);
                    final Object v = f.get(h);
                    return v instanceof View ? (View) v : null;
                } catch (NoSuchFieldException ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** 一条撤回是哪条消息、怎么认它、怎么拍它。现在只有微信这一套（Wx）；留成抽象的是为了别的应用能照着接。 */
    abstract static class Who {
        String text;                                    // 原位淡出的那行提示字

        /** 这一行现在绑的是不是这条消息。 */
        abstract boolean is(View row);

        /** 这一行里要一起消散、一起回来的那几块（这一行的直接孩子）。 */
        abstract ArrayList<View> parts(View row);

        /** 把这一行临时变回“被撤回之前”的样子（防撤回模块加的变淡、角标先不算），返回还原用的动作；没什么可变的返回 null。 */
        abstract Runnable bare(View row);

        /** 防撤回模块留没留这条。 */
        abstract boolean kept();

        /** 这一行上现在有没有防撤回模块的角标（只用来写日志）。 */
        abstract boolean badge(View row);

        /** 留住了、但没演完你就走了：记回去，下次看到再演。 */
        void unseen() {
        }
    }

    /** 微信的一条。 */
    private static final class Wx extends Who {
        final long svr;
        final Map<?, ?> map;                            // 撤回通知解析出来的结果（补演时没有：那时已经知道是留住了的）
        final int tries;

        Wx(long svr, String text, Map<?, ?> map, int tries) {
            this.svr = svr;
            this.map = map;
            this.tries = tries;
            this.text = text == null || text.isEmpty() ? "对方撤回了一条消息" : text;
        }

        @Override
        boolean is(View row) {
            return Recall.is(row, svr);
        }

        /** 除了只装着时间条 / “以上是历史消息”提示的，其余都算。 */
        @Override
        ArrayList<View> parts(View r) {
            final ArrayList<View> out = new ArrayList<>();
            if (!(r instanceof ViewGroup)) return out;
            final ViewGroup g = (ViewGroup) r;
            final View body = Rows.content(r), avatar = part(r, "avatarIV");
            final View[] keep = {part(r, "timeTV"), part(r, "historyMsgTip"), part(r, "noMoreMsgTip")};
            for (int i = 0; i < g.getChildCount(); i++) {
                final View c = g.getChildAt(i);
                if (c.getVisibility() != View.VISIBLE) continue;
                boolean tip = false;
                for (View k : keep) if (k != null && within(k, c)) tip = true;
                final boolean hasBody = (body != r && within(body, c)) || (avatar != null && within(avatar, c));
                if (tip && !hasBody) continue;
                out.add(c);
            }
            return out;
        }

        @Override
        Runnable bare(View r) {
            final View body = Rows.content(r), badge = findBadge(r, body);
            final float ba = body.getAlpha(), ga = badge == null ? 1f : badge.getAlpha();
            final boolean undim = body != r && ba > 0.3f && ba < 0.5f;
            if (undim) body.setAlpha(1f);
            if (badge != null) badge.setAlpha(0f);
            final Runnable ours = AntiRecall.bare(r);           // 内置防撤回加的小标
            return () -> {
                if (undim) body.setAlpha(ba);
                if (badge != null) badge.setAlpha(ga);
                if (ours != null) ours.run();
            };
        }

        @Override
        boolean kept() {
            return map == null || keptMark(map);
        }

        @Override
        boolean badge(View r) {
            return AntiRecall.marked(r) || findBadge(r, Rows.content(r)) != null;
        }

        @Override
        void unseen() {
            if (tries < 2) missed(svr, text, tries + 1);
        }
    }

    /** 一条正在演的撤回。消散和重组的是这一整行里“这个人发的这条消息”：头像、名字、气泡（还有防撤回模块的角标）；行里的时间条不动。 */
    private static final class Session implements ViewTreeObserver.OnPreDrawListener {
        final Who who;
        final WeakReference<ViewGroup> list;
        final String text;
        final long t0 = SystemClock.uptimeMillis();
        View row;
        final ArrayList<View> hidden = new ArrayList<>();
        Note note;
        View noteOn;
        boolean decided, kept, noteWanted, dead, returned;

        Session(ViewGroup list, Who who) {
            this.who = who;
            this.list = new WeakReference<>(list);
            this.text = who.text == null || who.text.isEmpty() ? "对方撤回了一条消息" : who.text;
        }

        ArrayList<View> parts(View r) {
            return who.parts(r);
        }

        View find(ViewGroup l) {
            for (int i = 0; i < l.getChildCount(); i++) {
                final View c = l.getChildAt(i);
                if (who.is(c)) return c;
            }
            return null;
        }

        /** 把这一行“这条消息”的部分拍下来。original = 拍它被撤回之前的样子；否则拍它现在在防撤回模块手里的样子。 */
        Bitmap shoot(View r, boolean original) {
            final ArrayList<View> ps = parts(r);
            if (ps.isEmpty() || !(r instanceof ViewGroup)) return null;
            // 拍的这一下把“藏起来”的开关临时打开（不然拍出来是空的），拍完当场关回去；中间不出画面，谁也看不到
            for (View h : hidden) h.setTransitionAlpha(1f);
            Runnable undo = null;
            Bitmap b = null;
            try {
                if (original) undo = who.bare(r);
                b = Dust.shot(r, 1f);
            } finally {
                if (undo != null) undo.run();
                for (View h : hidden) h.setTransitionAlpha(0f);
            }
            if (b == null) return null;
            // 不参与的部分（时间条）从图上抠掉
            final Canvas c = new Canvas(b);
            final ViewGroup g = (ViewGroup) r;
            for (int i = 0; i < g.getChildCount(); i++) {
                final View k = g.getChildAt(i);
                if (k.getVisibility() == View.VISIBLE && !ps.contains(k)) c.drawRect(k.getLeft(), k.getTop(), k.getRight(), k.getBottom(), CLEAR);
            }
            return b;
        }

        boolean start(View r) {
            final Bitmap b = shoot(r, true);
            final int[] at = new int[2];
            r.getLocationOnScreen(at);
            if (b == null || Dust.play(r, b, at[0], at[1], Dust.OUT, r, null) == null) {
                live.remove(this);
                return false;
            }
            Dust.warm(r, 8000);        // 整段都留着画布：中途提示字要吹走、消息要拼回来，不用再等画布重新起来
            attach(r);
            final ViewGroup l = list.get();
            if (l != null) l.getViewTreeObserver().addOnPreDrawListener(this);
            MAIN.postDelayed(this::decide, 90);
            MAIN.postDelayed(() -> end("timeout"), 14000);
            Main.i("recall: row dissolving (avatar, name, bubble)");
            return true;
        }

        /** 补演：不演“碎掉”，这一行直接换成提示字，过 wait 毫秒字吹走、消息拼出来。 */
        boolean startReplay(View r, long wait) {
            if (parts(r).isEmpty()) {
                live.remove(this);
                return false;
            }
            decided = true;
            kept = true;
            noteWanted = true;
            attach(r);                                  // 藏住消息、原位放上提示字（不淡入：一进来它就在那）
            Dust.warm(r, wait + 4000);
            final ViewGroup l = list.get();
            if (l != null) l.getViewTreeObserver().addOnPreDrawListener(this);
            final long gap = (long) (Tune.f("recall.gap", 0.5f) * 1000);
            MAIN.postDelayed(this::blowNote, wait);
            MAIN.postDelayed(this::comeBack, wait + gap);
            MAIN.postDelayed(() -> end("timeout"), wait + gap + 6000);
            return true;
        }

        /** 防撤回模块留没留这条。 */
        void decide() {
            if (dead) return;
            decided = true;
            kept = who.kept();
            if (!kept) {
                // 没留：微信自己会把这一行换成撤回提示。吹完就收场（行一换也会收场）
                MAIN.postDelayed(() -> end("not kept"), 1700);
                return;
            }
            final long hold = (long) (Tune.f("recall.hold", 3.0f) * 1000), gap = (long) (Tune.f("recall.gap", 0.5f) * 1000);
            final long since = SystemClock.uptimeMillis() - t0;
            MAIN.postDelayed(this::showNote, Math.max(0, (long) (Tune.f("recall.noteAt", 0.55f) * 1000) - since));
            MAIN.postDelayed(this::blowNote, Math.max(0, hold - since));
            MAIN.postDelayed(this::comeBack, Math.max(0, hold + gap - since));
        }

        void attach(View r) {
            row = r;
            hide();
            if (noteWanted) putNote(false);
        }

        /** 把该藏的都藏上（WeKit 后加的角标也会被这里收进来）。 */
        void hide() {
            if (row == null) return;
            final ArrayList<View> ps = parts(row);
            for (int i = 0; i < ps.size(); i++) {
                final View v = ps.get(i);
                if (!hidden.contains(v)) hidden.add(v);
                if (v.getTransitionAlpha() != 0f) v.setTransitionAlpha(0f);
            }
        }

        void release() {
            for (View v : hidden) v.setTransitionAlpha(1f);
            hidden.clear();
            takeNote();
            row = null;
        }

        void putNote(boolean fade) {
            if (row == null || noteOn == row) return;
            takeNote();
            final ArrayList<View> ps = parts(row);
            if (ps.isEmpty()) return;
            int top = Integer.MAX_VALUE, bottom = 0;
            for (View v : ps) {
                top = Math.min(top, v.getTop());
                bottom = Math.max(bottom, v.getBottom());
            }
            final float dp = row.getResources().getDisplayMetrics().density;
            final Note n = new Note(row, text, row.getWidth() - 48 * dp);
            final int w = n.width(), h = n.height();
            final int l = Math.round((row.getWidth() - w) / 2f), t = Math.round((top + bottom) / 2f - h / 2f);
            n.setBounds(l, t, l + w, t + h);
            note = n;
            noteOn = row;
            row.getOverlay().add(n);
            if (fade) {
                n.setAlpha(0);
                final ValueAnimator an = ValueAnimator.ofInt(0, 255);
                an.setDuration(280);
                an.addUpdateListener(x -> n.setAlpha((Integer) x.getAnimatedValue()));
                an.start();
            }
        }

        void takeNote() {
            if (note != null && noteOn != null) noteOn.getOverlay().remove(note);
            note = null;
            noteOn = null;
        }

        void showNote() {
            if (dead) return;
            noteWanted = true;
            putNote(true);
        }

        /** 提示字碎掉吹走。 */
        void blowNote() {
            if (dead) return;
            noteWanted = false;
            if (note != null && noteOn != null && noteOn.isAttachedToWindow()) {
                final int[] at = new int[2];
                noteOn.getLocationOnScreen(at);
                final Rect b = note.getBounds();
                Dust.play(noteOn, note.bitmap(), at[0] + b.left, at[1] + b.top, Dust.OUT, noteOn, null);
            }
            takeNote();
        }

        /** 头像、名字、消息一起拼回来：拼成它现在在 WeKit 手里的样子（变淡的气泡 + 角标）。 */
        void comeBack() {
            if (dead) return;
            sync();
            if (dead) return;
            if (row == null || !row.isAttachedToWindow()) {
                end("row not on screen");
                return;
            }
            final View r = row;
            final Bitmap b = shoot(r, false);
            final int[] at = new int[2];
            r.getLocationOnScreen(at);
            if (b == null || Dust.playIn(r, b, at[0], at[1], r, () -> end("back")) == null) {
                end("cannot replay");
                return;
            }
            returned = true;
            Main.i("recall: row reassembling" + (who.badge(r) ? " (with the keeper's badge)" : ""));
        }

        /** 每一帧画之前：那条消息现在在哪一行，就藏哪一行；不在了就把之前藏的还原。 */
        void sync() {
            final ViewGroup l = list.get();
            if (l == null || !l.isAttachedToWindow()) {
                end("list gone");
                return;
            }
            final View r = row != null && row.getParent() == l && who.is(row) ? row : find(l);
            if (r != row) {
                release();
                if (r != null) {
                    if (decided && !kept) {
                        end("row replaced");
                        return;
                    }
                    attach(r);
                } else if (decided && !kept) {
                    end("row replaced");
                }
                return;
            }
            hide();
        }

        @Override
        public boolean onPreDraw() {
            if (!dead) {
                try {
                    sync();
                } catch (Throwable t) {
                    end("error " + t);
                }
            }
            return true;
        }

        void end(String why) {
            if (dead) return;
            dead = true;
            release();
            final ViewGroup l = list.get();
            if (l != null) {
                try {
                    l.getViewTreeObserver().removeOnPreDrawListener(this);
                } catch (Throwable ignored) {
                }
            }
            live.remove(this);
            Main.i("recall: done (" + why + ")");
            if (kept && !returned) {
                try {
                    who.unseen();                       // 留住了、但没等到拼回来你就走了：下次看到再演
                } catch (Throwable ignored) {
                }
            }
        }
    }
}
