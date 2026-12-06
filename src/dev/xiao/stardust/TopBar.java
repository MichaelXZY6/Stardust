package dev.xiao.stardust;

import android.app.Activity;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.WeakHashMap;

/**
 * 主页顶上那一条（标题、放大镜、加号）。作者 2026-12-05 拿了一段别人的视频来，要的是：
 *   “+按钮变成私信那样的液态玻璃球，包括旁边的搜索和 wechat 字”——标题一颗玻璃胶囊，放大镜、加号各一颗玻璃球，位置都是微信原来的位置；
 *   “搜索要个液态玻璃就可以了，不需要加弹窗”；
 *   “上面那个黑色的东西去掉……那个背景栏，改成渐暗（适配夜间，白天模式）”——那条实心底色换成从上往下淡出去的一层，
 *     颜色就用微信自己给这条底色的那个颜色（深色模式是黑的、浅色模式是浅灰的，它换我们跟着换）。
 *   加号那颗球点了会长成菜单卡片，见 TopPlus（那张卡片在页面最上层另有一块玻璃，球在这里只是“借出去、还回来”）。
 *
 * 结构（微信 8.0.78 实查，2026-12-05）：主页的列表本来就是整屏高、伸在这一条底下的（列表第一行上面垫了一块和这一条一样高的空），
 *   这一条是盖在上面的 ActionBarContainer，带一块实心底色。所以不用挪微信的任何东西：底色换掉、在它里面最底下垫一块融合玻璃就行，
 *   玻璃折射的是后面滚过去的列表（ViewSource，不截图）。状态栏那一截没动，还是实心的，正好接上淡出层最浓的那一头。
 *
 * 只认：一个任务最底下那一页（主页）里、直接坐在 ActionBarOverlayLayout 下面的那个 ActionBarContainer。聊天页那一条在别处，不碰。
 * 标题 = 这一条里看得见的那行字；右边的小图标，最靠右的是加号，它左边那个是放大镜。
 *
 * 开关 top.glass（默认 1）。top.ball 球的直径（dp，默认 34：两个图标中心只隔 40dp，再大两颗球就粘在一起了）、
 * top.pill 标题胶囊的高、top.pillPad 字两边各留多少、top.fade 淡出层伸到这一条下面多少 dp。
 */
final class TopBar implements ViewTreeObserver.OnPreDrawListener, View.OnAttachStateChangeListener, View.OnLayoutChangeListener {
    static final int TITLE = 0, SEARCH = 1, PLUS = 2, N = 3;
    private static final float GROW_K = 420f, GROW_Z = 0.62f;
    private static final WeakHashMap<Activity, TopBar> BARS = new WeakHashMap<>();
    private static final WeakHashMap<Activity, Integer> TRIES = new WeakHashMap<>();

    static boolean on() {
        return Tune.f("top.glass", 1f) > 0.5f;
    }

    private static final android.os.Handler MAIN = new android.os.Handler(android.os.Looper.getMainLooper());
    private static final WeakHashMap<Activity, Boolean> PENDING = new WeakHashMap<>();
    private static final WeakHashMap<Activity, Long> KICKED = new WeakHashMap<>();

    /** 是不是主页那一页。 */
    private static boolean home(Activity a) {
        return a.getClass().getName().endsWith(".ui.LauncherUI") || a.isTaskRoot();
    }

    /**
     * 页面露面了：主页还没垫玻璃的话垫上。
     * 2026-12-05 18:00 出过一次整条没垫上（作者：“黑色背景也回来了，还给我们的全盖住了”）：微信冷启动时主页“露面”那一刻窗里还没有内容，
     * 当时的写法在这一刻看不到窗就直接走了、再也不试。现在不看那一刻有没有窗：每半秒看一次，看二十次（十秒），每次露面重新数；
     * 手指碰到主页时还没垫上也会再起一轮（touch）。
     */
    static void resumed(final Activity a) {
        if (!on() || a == null || !home(a)) return;
        final TopBar old = BARS.get(a);
        if (old != null && old.bar.isAttachedToWindow()) return;
        TRIES.put(a, 0);
        if (PENDING.containsKey(a)) return;
        PENDING.put(a, Boolean.TRUE);
        tick(a);
    }

    private static void tick(final Activity a) {
        final Integer n = TRIES.get(a);
        final int tries = n == null ? 0 : n;
        if (tries >= 20) {
            PENDING.remove(a);
            TopPlus.note("top bar: no bar found on " + a.getClass().getSimpleName() + " after " + tries + " looks");
            return;
        }
        TRIES.put(a, tries + 1);
        MAIN.postDelayed(() -> {
            try {
                if (a.isFinishing() || a.isDestroyed()) {
                    PENDING.remove(a);
                    return;
                }
                final TopBar old = BARS.get(a);
                if (old != null && old.bar.isAttachedToWindow()) {
                    PENDING.remove(a);
                    return;
                }
                final TopBar b = attach(a, old);
                if (b != null) {
                    BARS.put(a, b);
                    PENDING.remove(a);
                } else {
                    tick(a);
                }
            } catch (Throwable t) {
                PENDING.remove(a);
                Main.w("top bar: attach failed", t);
                TopPlus.note("top bar: attach failed: " + t);
            }
        }, tries == 0 ? 300L : 500L);
    }

    private static TopBar attach(Activity a, TopBar old) {
        final View decor = a.getWindow() == null ? null : a.getWindow().peekDecorView();
        if (decor == null || !decor.isAttachedToWindow()) return null;
        final View bar = V.find(decor, v -> v.getClass().getName().endsWith(".ActionBarContainer") && v instanceof FrameLayout
                && v.getParent() != null && v.getParent().getClass().getName().endsWith(".ActionBarOverlayLayout") && v.getWidth() > 0 && v.getHeight() > 0);
        if (bar == null) return null;
        if (old != null && old.bar == bar) return old;            // 还是那一条（微信给它外面套了层壳，摘下来又装回去）
        final ViewGroup over = (ViewGroup) bar.getParent();
        // 内容区 = 和这一条并排的那个整屏高的兄弟。不按 android.R.id.content 找：那样找到的可能是里面更深处的某一层
        // （18:15 那版在“内容区”里找不到列表最上面那一块，怀疑就是这个；玻璃的底图也是它，认错了折射的就不是整页）
        View content = null;
        for (int i = 0; i < over.getChildCount(); i++) {
            final View k = over.getChildAt(i);
            if (k != bar && k instanceof ViewGroup && k.getHeight() > over.getHeight() * 0.8f) content = k;
        }
        if (content == null) content = over.findViewById(android.R.id.content);
        if (content == null || content == bar) return null;
        return new TopBar(a, (FrameLayout) bar, content);
    }

    private final Activity page;
    private final FrameLayout bar;
    private final GlassBlob blob;
    private final View content;
    /** 微信藏在列表里的另一份标题栏（见 twin()），上次找它是什么时候。 */
    private View twin;
    private long twinAt;
    private boolean twinMissLogged;
    private String lastError;
    private final Fade fade = new Fade();
    private final int room;
    private View title, search, plus;
    private boolean dirty = true, placed, darkSeen, lifted;
    private int tuneSeen = -1, barH = -1, pressed = -1;
    private long foundAt;
    /** 微信此刻给这一条的底色、平时那种底色的 RGB（-1 = 还没见过）、这一条平时在屏幕上的顶边、现在藏了几成。 */
    private int wxColor, homeTop = Integer.MAX_VALUE;
    /** 微信铺的那块实心颜色本身（它可能一直拿着这一块、自己改它的透明度）；平时在原位时的不透明底色；这一条刚回到原位的时刻；正兜着底。 */
    private ColorDrawable wx;
    private int restColor;
    private long backAt;
    private boolean held;
    private String oddBack;
    private boolean askNoted;
    private final Drawable.Callback wxWatch = new Drawable.Callback() {
        @Override public void invalidateDrawable(Drawable who) { bar.invalidate(); }
        @Override public void scheduleDrawable(Drawable who, Runnable what, long when) {}
        @Override public void unscheduleDrawable(Drawable who, Runnable what) {}
    };
    private float hid;
    private int floorNoted = -1;
    /** 现在藏着的那个图标（没有藏着的就是 null）、要藏到多少、正在走的那段渐变。 */
    private View veiled;
    private float veilTo = 1f;
    private android.animation.ValueAnimator veilAnim;
    private final float[] want = new float[N * 4], have = new float[N * 4];
    private final boolean[] shown = new boolean[N];
    private final RectF r = new RectF();
    private final int[] at = new int[2];

    private TopBar(Activity a, FrameLayout bar, View content) {
        this.page = a;
        this.bar = bar;
        this.content = content;
        Ui.sync(a);
        room = Ui.dp(16f);
        blob = new GlassBlob(a, new ViewSource(content));
        blob.setEnabled(false);                       // 触摸照旧归微信的按钮，这里只旁听着让玻璃鼓一下（touch）
        blob.snapMerge(Ui.dpf(Tune.f("bar.merge", 6f)));
        for (int i = 0; i < N; i++) {
            blob.add(0f, 0f, 1f, 1f, 0.5f);
            blob.snap(i, 0f, 0f, 0f, 0f, 0f).hide(i, 0f, 0f);
        }
        Volume.attach(blob);                          // 和输入栏同一层立体
        paint();
        bar.setClipChildren(false);                   // 玻璃上下各伸出一截（阴影、鼓起），淡出层也伸到这一条下面
        ((ViewGroup) bar.getParent()).setClipChildren(false);
        barH = bar.getHeight();
        bar.addView(blob, 0, params());               // 垫在最底下：微信自己的字和图标画在玻璃上面
        bar.addOnLayoutChangeListener(this);
        bar.addOnAttachStateChangeListener(this);
        bar.getViewTreeObserver().addOnPreDrawListener(this);
        TopPlus.note("top bar: glass under " + bar.getClass().getSimpleName() + " " + bar.getWidth() + "x" + bar.getHeight() + " shader=" + blob.shaderOk()
                + ", source " + content.getClass().getSimpleName() + " " + content.getWidth() + "x" + content.getHeight() + (content.getParent() == bar.getParent() ? " (sibling)" : " (NOT a sibling)"));
    }

    /** 玻璃比这一条上下各高出 room，用负的上下边距抵掉——这一条量自己的高度时，算出来还是原来那么高。 */
    private FrameLayout.LayoutParams params() {
        final FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, barH + 2 * room);
        lp.topMargin = -room;
        lp.bottomMargin = -room;
        return lp;
    }

    private void paint() {
        darkSeen = Ui.dark;
        tuneSeen = Tune.generation;
        for (int i = 0; i < N; i++) {
            blob.sheen(i, null);
            blob.fill(i, Looks.barFill(), 1f);
        }
        blob.outline(Looks.ring());
        blob.glass.blur(Ui.dpf(Looks.blurDp("bar.blobBlur", GlassBlobMath.BLUR_DP)));
        blob.merge(Ui.dpf(Tune.f("bar.merge", 6f)));
    }

    @Override
    public boolean onPreDraw() {
        try {
            sync();
        } catch (Throwable t) {
            Main.w("top bar: " + t);
            final String m = String.valueOf(t);
            if (!m.equals(lastError)) {
                lastError = m;
                final StackTraceElement[] st = t.getStackTrace();
                TopPlus.note("top bar: error in the per-frame check: " + m + (st.length > 0 ? " at " + st[0] : ""));
            }
        }
        return true;
    }

    @Override
    public void onLayoutChange(View v, int l, int t, int rr, int b, int ol, int ot, int or, int ob) {
        dirty = true;
    }

    @Override
    public void onViewAttachedToWindow(View v) {
        bar.getViewTreeObserver().addOnPreDrawListener(this);
    }

    @Override
    public void onViewDetachedFromWindow(View v) {
        bar.getViewTreeObserver().removeOnPreDrawListener(this);
    }

    // ---------------------------------------------------------------- 每一帧开画之前核对一遍（都很便宜；没变就什么都不做）

    private void sync() {
        if (!bar.isAttachedToWindow() || bar.getWidth() <= 0) return;
        Ui.sync(page);
        if (darkSeen != Ui.dark || tuneSeen != Tune.generation) paint();
        back();
        if (bar.getHeight() != barH && bar.getHeight() > 0) {
            barH = bar.getHeight();
            blob.setLayoutParams(params());
        }
        final long now = SystemClock.uptimeMillis();
        final boolean missing = title == null || plus == null || !title.isAttachedToWindow() || !plus.isAttachedToWindow();
        if (dirty || (missing && now - foundAt > 500L)) find(now);

        if (veiled != null && (veilAnim == null || !veilAnim.isRunning()) && veiled.getTransitionAlpha() != veilTo) veiled.setTransitionAlpha(veilTo);
        if (!lifted && veiled != null) veil(veiled, 1f, 0L);      // 球已经还回来了，图标不该还藏着

        tuck();
        twin(SystemClock.uptimeMillis());

        final boolean barOn = bar.isShown() && bar.getAlpha() > 0.5f && barH > 0;
        final float ball = Ui.dpf(Tune.f("top.ball", 34f)), pillH = Ui.dpf(Tune.f("top.pill", 34f)), padX = Ui.dpf(Tune.f("top.pillPad", 13f));
        box(TITLE, barOn ? title : null, 0f, pillH, padX);
        box(SEARCH, barOn ? search : null, ball, ball, 0f);
        box(PLUS, barOn ? plus : null, ball, ball, 0f);

        final float k = Tune.f("bar.growK", GROW_K), z = Tune.f("bar.growZ", GROW_Z);
        for (int i = 0; i < N; i++) {
            final int q = i * 4;
            final float w = want[q + 2] - want[q], h = want[q + 3] - want[q + 1];
            final boolean on = w > 0f && h > 0f;
            if (i == PLUS && lifted) continue;                     // 这颗球借给菜单卡片了，回来之前不管它
            final boolean same = on == shown[i] && want[q] == have[q] && want[q + 1] == have[q + 1] && want[q + 2] == have[q + 2] && want[q + 3] == have[q + 3];
            if (same && placed) continue;
            final float cx = (want[q] + want[q + 2]) / 2f, cy = (want[q + 1] + want[q + 3]) / 2f, rad = Math.min(w, h) / 2f;
            if (on) {
                if (!placed) blob.snap(i, cx, cy, w, h, rad);
                else if (!shown[i]) blob.show(i, cx, cy).place(i, cx, cy, w, h, rad, k, z);
                else blob.place(i, cx, cy, w, h, rad, k, z);
            } else if (shown[i]) {
                blob.hide(i, (have[q] + have[q + 2]) / 2f, (have[q + 1] + have[q + 3]) / 2f);
            }
            shown[i] = on;
            System.arraycopy(want, q, have, q, 4);
        }
        if (!placed && blob.getWidth() > 0) placed = true;
    }

    /**
     * 第 i 块该在哪（玻璃自己的坐标）：以 v 的中心为中心。w = 0 表示“v 有多宽就多宽，两边各加 pad”。v 没有或者看不见 = 这块不要。
     */
    private void box(int i, View v, float w, float h, float pad) {
        final int q = i * 4;
        if (v == null || !v.isShown() || v.getWidth() <= 0 || !V.rectIn(v, bar, r)) {
            want[q] = want[q + 1] = want[q + 2] = want[q + 3] = 0f;
            return;
        }
        final float cx = r.centerX(), cy = r.centerY() + room, bw = w > 0f ? w : r.width() + 2f * pad;
        want[q] = Math.round(cx - bw / 2f);
        want[q + 1] = Math.round(cy - h / 2f);
        want[q + 2] = Math.round(cx + bw / 2f);
        want[q + 3] = Math.round(cy + h / 2f);
    }

    /**
     * 主页往下拉出小程序面板时，微信把这一整条挪到屏幕最底下、底色换成灰的。作者 2026-12-05 18:04 截图：“这里还有一个……这个隐藏了，没用”——
     * 那种时候把这一整条（底色、字、图标、我们的玻璃）藏掉，回到顶上再亮回来。只是看不见，微信照常收它的触摸。
     * 认法：这一条在屏幕上比平时的位置低了多少（低 24dp 就全藏）。
     * 藏用的是“过场透明度”，微信不碰。
     */
    private void tuck() {
        bar.getLocationOnScreen(at);
        final int top = at[1];
        if (top < homeTop) homeTop = top;
        // “平时的位置”不会比状态栏的下沿还高。2026-12-05 作者：“有时候顶部栏不显示，但是点还点得到”——这一条被微信往上挪过一下
        // （或者冷启动时状态栏那一截还没算进来，它先在最顶上露了一面），那个更高的位置被记成了“平时的位置”，
        // 之后它回到原位就一直被当成“往下挪走了”藏着（当时查到：它在原位、透明度是 0、玻璃是藏着的）。
        final int floor = restFloor();
        if (homeTop < floor) {
            if (floorNoted != floor) {
                floorNoted = floor;
                TopPlus.note("top bar: rest line was " + homeTop + ", held at the status bar's edge " + floor);
            }
            homeTop = floor;
        }
        final float byMove = Math.max(0f, Math.min(1f, (top - homeTop) / Ui.dpf(24f)));
        // 只按“挪了多少”认。底色换没换不拿来认：别的页签（通讯录、发现、我）微信也可能给这一条换一种底色，按颜色认会把那几页的标题一起藏掉
        final float h = byMove;
        if (h == hid) return;
        if (h <= 0f) backAt = SystemClock.uptimeMillis();
        if ((h >= 1f) != (hid >= 1f)) TopPlus.note("top bar: " + (h >= 1f ? "tucked away" : "coming back") + ", moved " + (top - homeTop) + " px, back #" + Integer.toHexString(wxColor));
        hid = h;
        bar.setTransitionAlpha(1f - h);
        blob.setVisibility(h >= 1f ? View.INVISIBLE : View.VISIBLE);     // 完全藏住时玻璃不必再算
    }

    /**
     * 微信在主页列表最上面那一大块（下拉出来的小程序面板）的底边，自己还放着另一份“标题 + 放大镜 + 加号”：平时它正好压在真顶栏的正下方，
     * 被顶栏的实心底色挡着；面板完全拉下来时真顶栏被微信藏掉，露出来的是这一份。我们把实心底色拿掉以后它就透出来了——
     * 作者 2026-12-05：“它原本的图标还藏了一份在那个位置呢”“这里还有一个，就是你在主页按住顶部往下滑有一个这个，这个隐藏了，没用”。
     * 把这一份的字和图标藏掉（过场透明度，微信不碰；它照常收触摸）。那块灰色圆角底（TaskBarBottomView）不动：藏了它底下露出来的是一条黑。
     * 认法：TaskBarBottomView 的兄弟；找不到就按资源名 plus_icon 往上找到那一整条。
     */
    private void twin(long now) {
        if (twin != null && twin.isAttachedToWindow()) {
            if (twin.getTransitionAlpha() != 0f) twin.setTransitionAlpha(0f);
            return;
        }
        if (now - twinAt < 1000L) return;
        twinAt = now;
        View t = null;
        final View content = bar.getRootView();        // 从整扇窗找：18:15 那版只在“内容区”里找，没找到（原因没查清，日志里现在会记内容区是谁）
        final View base = V.find(content, v -> v.getClass().getName().endsWith(".TaskBarBottomView"));
        if (base != null && base.getParent() instanceof ViewGroup) {
            final ViewGroup g = (ViewGroup) base.getParent();
            for (int i = 0; i < g.getChildCount() && t == null; i++) if (g.getChildAt(i) != base && g.getChildAt(i) instanceof ViewGroup) t = g.getChildAt(i);
        }
        if (t == null) {
            View k = V.find(content, v -> {
                if (v.getId() == View.NO_ID || !(v instanceof ImageView)) return false;
                try {
                    return "plus_icon".equals(v.getResources().getResourceEntryName(v.getId()));
                } catch (Throwable e) {
                    return false;
                }
            });
            while (k != null && k != content && k.getWidth() < content.getWidth() * 0.9f) k = k.getParent() instanceof View ? (View) k.getParent() : null;
            if (k != null && k != content && k.getHeight() < Ui.dp(120f)) t = k;
        }
        final boolean changed = t != twin;
        if (t == null && !twinMissLogged) {
            twinMissLogged = true;
            TopPlus.note("top bar: twin row not found yet; content area is " + this.content.getClass().getName() + " " + this.content.getWidth() + "x" + this.content.getHeight()
                    + ", root " + content.getClass().getSimpleName());
        }
        twin = t;
        if (t != null) {
            t.setTransitionAlpha(0f);
            if (changed) TopPlus.note("top bar: the twin title row in the list is hidden (" + t.getClass().getSimpleName() + " " + t.getWidth() + "x" + t.getHeight() + (base != null ? ", next to TaskBarBottomView" : ", by plus_icon") + ")");
        }
    }

    /** 状态栏的下沿（它此刻藏着也算它的高度）；问不到就是 0。 */
    private int restFloor() {
        try {
            final android.view.WindowInsets wi = bar.getRootWindowInsets();
            if (wi == null) return 0;
            if (android.os.Build.VERSION.SDK_INT >= 30) return wi.getInsetsIgnoringVisibility(android.view.WindowInsets.Type.statusBars()).top;
            return wi.getStableInsetTop();
        } catch (Throwable t) {
            return 0;
        }
    }

    /** 找标题、放大镜、加号。 */
    private void find(long now) {
        dirty = false;
        foundAt = now;
        title = V.find(bar, v -> v instanceof TextView && v.isShown() && v.getWidth() > 0 && ((TextView) v).length() > 0);
        final int lo = Ui.dp(18f), hi = Ui.dp(40f);
        final ArrayList<View> icons = new ArrayList<>();
        final ArrayDeque<View> q = new ArrayDeque<>();
        q.add(bar);
        int seen = 0;
        while (!q.isEmpty() && seen++ < 300) {
            final View v = q.poll();
            if (v == blob || v.getVisibility() != View.VISIBLE) continue;
            if (v instanceof ViewGroup) {
                final ViewGroup g = (ViewGroup) v;
                for (int i = 0; i < g.getChildCount(); i++) q.add(g.getChildAt(i));
            } else if (v instanceof ImageView && v.getWidth() >= lo && v.getWidth() <= hi && v.getHeight() >= lo && v.getHeight() <= hi
                    && V.rectIn(v, bar, r) && r.centerX() > bar.getWidth() * 0.6f) {
                icons.add(v);
            }
        }
        icons.sort((a, b) -> {
            final RectF ra = new RectF(), rb = new RectF();
            V.rectIn(a, bar, ra);
            V.rectIn(b, bar, rb);
            return Float.compare(ra.centerX(), rb.centerX());
        });
        final View oldPlus = plus;
        plus = icons.isEmpty() ? null : icons.get(icons.size() - 1);
        search = icons.size() < 2 ? null : icons.get(icons.size() - 2);
        if (oldPlus != plus) TopPlus.note("top bar: title=" + (title != null) + " search=" + (search != null) + " plus=" + (plus != null) + " icons=" + icons.size());
    }

    // ---------------------------------------------------------------- 底色：实心的换成淡出的

    /**
     * 微信给这一条铺了实心颜色（它切页面、换深浅色时会重铺）：换成我们的淡出层，颜色照它的来。别的东西（图片底、它自己的渐变）不碰。
     *
     * 2026-12-06 有人报“顶部栏闪烁”（浅色模式，录屏）：主页小幅下拉、松手弹回原位之后约 0.3 秒，这一条的底色没了，
     * 后面深色的小程序面板露出来八帧，再变回来。原版在这八帧里顶栏是不透明的，挡着那块面板。当时只在换底色的那一刻抄一次颜色，
     * 之后微信再改那块颜色的透明度我们就不知道了。现在三样都做：
     *   1. 微信那块颜色留着引用，每一帧照它此刻的颜色（连透明度）画；它自己变了会叫这一条重画。
     *   2. 微信要是对着“这一条的背景”直接改透明度（改到的是我们的淡出层）：不照做（一直没照做，照做只会更透），头一回记一行日志备查。
     *   3. 兜底：这一条刚回到原位的一小段时间里（top.hold 毫秒，默认 900），它要的底色不是平时那种不透明的颜色，
     *      就先按平时的颜色实心铺着（和原版一个样），记一行日志；过了这段时间还这样就照它的来。
     * 哪一样起的作用没法在自己的机器上复现确认（作者的机器上不闪）。
     */
    private void back() {
        final Drawable d = bar.getBackground();
        if (d != fade) {
            if (d instanceof ColorDrawable) {
                if (wx != null) wx.setCallback(null);
                wx = (ColorDrawable) d;
                bar.setBackground(fade);
                wx.setCallback(wxWatch);
                fade.mul = 255;
            } else if (d == null) {
                if (fade.color != 0) bar.setBackground(fade);
            } else {
                final String name = d.getClass().getName();
                if (!name.equals(oddBack)) {
                    oddBack = name;
                    TopPlus.note("top bar: back is a " + name + ", left alone");
                }
                return;
            }
        }
        if (wx == null) return;
        final int c = wx.getColor();
        final long now = SystemClock.uptimeMillis();
        // 只在颜色换了一种的时候记一行（下拉时微信每帧都在改透明度，不记那些）
        if ((wxColor & 0xFFFFFF) != (c & 0xFFFFFF) || (wxColor == 0 && c != 0)) {
            bar.getLocationOnScreen(at);
            TopPlus.note("top bar: solid back #" + Integer.toHexString(c) + " -> fade, dark=" + Ui.dark + ", bar top on screen " + at[1]
                    + " (home " + homeTop + "), own shift " + Math.round(bar.getTranslationY()));
        }
        wxColor = c;
        if (fade.asked != 255 && !askNoted) {
            askNoted = true;
            TopPlus.note("top bar: WeChat set the back's alpha to " + fade.asked + " (not followed)");
        }
        final boolean rest = hid <= 0f, plain = (c >>> 24) == 255 && fade.mul == 255;
        final boolean hold = rest && restColor != 0 && now - backAt < (long) Tune.f("top.hold", 900f)
                && (!plain || (c & 0xFFFFFF) != (restColor & 0xFFFFFF));
        if (rest && plain && !hold) restColor = c;
        if (hold != held) {
            held = hold;
            TopPlus.note("top bar: " + (hold ? "back turned #" + Integer.toHexString(c) + " (x" + fade.mul + "/255) " + (now - backAt) + " ms after coming back, holding #"
                    + Integer.toHexString(restColor) : "hold over, back #" + Integer.toHexString(c) + " (x" + fade.mul + "/255)"));
        }
        fade.set(hold ? restColor : c, Ui.dpf(Tune.f("top.fade", 18f)), hold);
        if (hold) bar.postInvalidateOnAnimation();          // 兜着的时候每帧都来看一眼，时间到了好放手
    }

    /** 从上往下淡出去的一层：顶上是原来的实心颜色（和状态栏那一截接上），到这一条的底下再多一点的地方完全透明。 */
    private static final class Fade extends Drawable {
        int color;
        /** mul：整层再乘的透明度（现在一直是 255）；asked：微信对着这一条的背景要过的透明度（只记着，不照做）；solid = 不淡出，整条实心（兜底时用）。 */
        int mul = 255, asked = 255;
        private boolean solid;
        private float extra;
        private int builtH = -1, builtColor, builtMul = -1;
        private final Paint paint = new Paint(), flat = new Paint();

        void set(int argb, float extraPx, boolean solid) {
            if (color == argb && extra == extraPx && this.solid == solid) return;
            color = argb;
            extra = extraPx;
            this.solid = solid;
            invalidateSelf();
        }

        @Override
        public void draw(Canvas c) {
            final android.graphics.Rect b = getBounds();
            final int h = Math.round(b.height() + extra);
            if (h <= 0 || (color >>> 24) == 0 || mul <= 0) return;
            if (solid) {
                flat.setColor(color);
                c.drawRect(b, flat);
                return;
            }
            if (builtH != h || builtColor != color || builtMul != mul) {
                builtH = h;
                builtColor = color;
                builtMul = mul;
                final float a = (color >>> 24) / 255f * (mul / 255f);
                paint.setShader(new LinearGradient(0f, b.top, 0f, b.top + h,
                        new int[]{Ui.alpha(color, a), Ui.alpha(color, a * 0.86f), Ui.alpha(color, a * 0.50f), Ui.alpha(color, 0f)},
                        new float[]{0f, 0.36f, 0.70f, 1f}, Shader.TileMode.CLAMP));
            }
            c.drawRect(b.left, b.top, b.right, b.top + h, paint);
        }

        @Override
        public void setAlpha(int alpha) {
            asked = alpha;
        }

        @Override public void setColorFilter(ColorFilter cf) {}
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    // ---------------------------------------------------------------- 加号那颗球借给菜单卡片

    /**
     * 菜单要从加号里长出来了：这颗球当场收掉（卡片会在同一帧、同一个位置、同样大小接上），加号图标淡掉。
     * 返回球的中心（屏幕坐标）、直径、铺的颜色；这一页没有这颗球（或者 key 不是它）返回 null。
     */
    static float[] lift(Activity a, View key) {
        final TopBar b = BARS.get(a);
        if (b == null || b.plus == null || !b.shown[PLUS] || b.lifted || !b.blob.isAttachedToWindow()) return null;
        final int q = PLUS * 4;
        final float cx = (b.have[q] + b.have[q + 2]) / 2f, cy = (b.have[q + 1] + b.have[q + 3]) / 2f, d = b.have[q + 2] - b.have[q];
        b.blob.getLocationOnScreen(b.at);
        final float sx = b.at[0] + cx, sy = b.at[1] + cy;
        if (key != null && key != b.plus) {
            final int[] k = new int[2];
            key.getLocationOnScreen(k);
            if (Math.abs(k[0] + key.getWidth() / 2f - sx) > Ui.dp(12) || Math.abs(k[1] + key.getHeight() / 2f - sy) > Ui.dp(12)) return null;
        }
        b.lifted = true;
        b.blob.snap(PLUS, cx, cy, 0f, 0f, 0f).hide(PLUS, cx, cy);
        b.veil(b.plus, 0f, 70L);
        TopPlus.note("top bar: plus lent to the card, icon alpha " + b.plus.getAlpha());
        return new float[]{sx, sy, d, Looks.barFill()};
    }

    /** 卡片缩回成球那么大了：球还回来（同一帧接上），加号图标亮回来。 */
    static void drop(Activity a) {
        final TopBar b = BARS.get(a);
        if (b == null || !b.lifted) return;
        b.lifted = false;
        final int q = PLUS * 4;
        final float w = b.want[q + 2] - b.want[q], h = b.want[q + 3] - b.want[q + 1];
        if (w > 0f && h > 0f) {
            b.blob.snap(PLUS, (b.want[q] + b.want[q + 2]) / 2f, (b.want[q + 1] + b.want[q + 3]) / 2f, w, h, Math.min(w, h) / 2f);
            b.blob.unpress(PLUS);
            b.shown[PLUS] = true;
        } else {
            b.shown[PLUS] = false;
        }
        System.arraycopy(b.want, q, b.have, q, 4);
        TopPlus.note("top bar: plus returned, icon alpha " + (b.veiled == null ? -1f : b.veiled.getAlpha()) + " veil " + (b.veiled == null ? -1f : b.veiled.getTransitionAlpha()));
        b.veil(b.veiled != null ? b.veiled : b.plus, 1f, 140L);
    }

    /**
     * 把加号图标藏起来 / 亮回来。用的是“过场透明度”这一层（setTransitionAlpha），不是普通的透明度：
     * 微信自己会改图标的普通透明度（按下变淡、松手恢复），2026-12-05 第一版用普通透明度淡掉，松手后被它改了回去，
     * 作者看到“原本的图标还藏了一份在那个位置”。这一层微信不碰，两个是相乘的。
     */
    private void veil(final View v, final float to, long ms) {
        if (veilAnim != null) veilAnim.cancel();
        veilAnim = null;
        if (veiled != null && veiled != v) veiled.setTransitionAlpha(1f);
        veiled = to < 1f ? v : null;
        veilTo = to;
        if (v == null) return;
        final float from = v.getTransitionAlpha();
        if (from == to) return;
        final android.animation.ValueAnimator a = android.animation.ValueAnimator.ofFloat(from, to);
        a.setDuration(ms);
        a.addUpdateListener(x -> v.setTransitionAlpha((Float) x.getAnimatedValue()));
        veilAnim = a;
        a.start();
    }

    // ---------------------------------------------------------------- 手感：手指按在哪一颗上，哪一颗鼓起、跟手、松手回弹

    /** 页面的触摸入口旁听到的每一下（不拦、不改，微信照常收）。 */
    static void touch(Activity a, MotionEvent e) {
        if (!on()) return;
        final TopBar b = BARS.get(a);
        if (b == null || !b.bar.isAttachedToWindow()) {
            // 这一页还没垫上（或者那一条换了）：手指落下时再起一轮，两秒内不重复
            if (e.getActionMasked() == MotionEvent.ACTION_DOWN && a != null) {
                final long now = SystemClock.uptimeMillis();
                final Long last = KICKED.get(a);
                if (last == null || now - last > 2000L) {
                    KICKED.put(a, now);
                    resumed(a);
                }
            }
            return;
        }
        if (!b.placed || !b.blob.isShown()) return;
        try {
            b.feel(e);
        } catch (Throwable t) {
            Main.w("top bar: touch: " + t);
        }
    }

    private void feel(MotionEvent e) {
        final int act = e.getActionMasked();
        if (act == MotionEvent.ACTION_DOWN) {
            pressed = -1;
            blob.getLocationOnScreen(at);
            final float x = e.getRawX() - at[0], y = e.getRawY() - at[1];
            if (y < -room || y > blob.getHeight() + room) return;
            final float slop = Ui.dpf(6f);
            for (int i = 0; i < N; i++) {
                final int q = i * 4;
                if (!shown[i] || (i == PLUS && lifted)) continue;
                if (x >= have[q] - slop && x <= have[q + 2] + slop && y >= have[q + 1] - slop && y <= have[q + 3] + slop) {
                    pressed = i;
                    blob.press(i, x, y);
                    break;
                }
            }
        } else if (pressed >= 0) {
            if (act == MotionEvent.ACTION_MOVE) {
                blob.getLocationOnScreen(at);
                if (!(pressed == PLUS && lifted)) blob.drag(pressed, e.getRawX() - at[0], e.getRawY() - at[1]);
            } else if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
                if (!(pressed == PLUS && lifted)) blob.unpress(pressed);
                pressed = -1;
            }
        }
    }
}
