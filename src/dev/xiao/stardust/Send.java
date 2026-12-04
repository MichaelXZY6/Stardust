package dev.xiao.stardust;

import android.app.Activity;
import android.graphics.Bitmap;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashSet;

/**
 * 发消息的动画：自己刚发出去的那一条，从散开的粒子飞拢、拼成气泡（就是消散倒着放）。
 *
 * 不分格式——文字、图片、语音、视频、表情、文件、位置、转账……都一样，因为这里不管“你是怎么发的”，只认结果：
 * 聊天列表里新冒出来一行、这一行是你自己发的、而且是刚刚才发的。
 *
 * 做法：
 *   - 手指在页面上抬起之后找一下当前页面有没有聊天列表（里面的行背后挂着消息的那种），找到就守着它，每一帧画之前看一眼头尾有没有换行。
 *   - 新行出现的那一帧就把它藏住（没露过面，所以不闪），等一两帧让里面的图和字排好，拍一张，粒子拼出来，拼好的那一刻把真的亮出来。
 *   - 藏用的是 setTransitionAlpha，不碰应用自己的 alpha（防撤回模块会改气泡的 alpha，两边互不相干）。
 *   - 保险：这一行被列表收走、消息换到别的行上、四秒还没演完，都会当场把藏着的亮回来，不会留下一条看不见的消息。
 *
 * 只看不改：不碰消息数据，不拦任何调用。进聊天时已经在屏幕上的、翻历史翻出来的，都不演。
 *
 * 守着聊天列表的这个检查还顺带干两件事：列表一换行就让防撤回把“被撤回过”的记号补上（AntiRecall.style），
 * 再看看有没有等着补演的撤回刚露面（Recall.glance）——都赶在这一行画出来之前，所以看不到“先闪一下原样”。
 *
 * 开关：send（0 关）；拼出来的手感和撤回后拼回来共用一套：in.speed 快慢、in.spread 粒子从多大一圈飞进来；send.in = 1 时别人发来的也演；
 *       send.back 从别的页面（相册、名片、转账……）回到聊天后等多久再放，秒；
 *       send.deep = 1 时改用“照真画面拍”（Dust.deep），应用自己画的字也拍得到，默认用普通重画；
 *       send.test 拿当前聊天里最新一条试播一遍（不发任何东西）；send.log = 0 关掉“列表变长时怎么判的”那行日志。
 */
final class Send {
    private Send() {}

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Runnable FIND = Send::find;
    private static final ArrayList<Play> plays = new ArrayList<>();
    private static int told;
    private static Watch watch;
    private static boolean oops;

    static boolean on() {
        return Dust.on() && Tune.f("send", 1f) > 0.5f;
    }

    /** 要不要守着聊天列表：发消息的动画开着，或者防撤回开着、要靠它补记号和补演。 */
    private static boolean watching() {
        return Dust.on() || AntiRecall.on();
    }

    private static long resumedAt;

    /**
     * 一个页面回到前台。记下时刻：从相册、名片、位置、转账、红包那些页面发完东西回到聊天，新消息在“页面还在滑回来”的时候就出现了，
     * 当场就放的话，开头最好看的那三分之一秒被转场盖住——日志里写着演了，看到的却是“照片没动画”。所以回来之后等转场走完再放（send.back）。
     */
    static void resumed() {
        resumedAt = SystemClock.uptimeMillis();
        poke();
    }

    /** 防撤回刚留住一条：在屏幕上的话马上把记号补上，不等下一次换行。 */
    static void restyle() {
        final ViewGroup l = watch == null ? null : watch.list.get();
        if (l == null || !watch.alive()) return;
        AntiRecall.style(l);
        l.invalidate();
    }

    /** 手指抬起、页面回到前台时叫一下：还没守着聊天列表就去找。 */
    static void poke() {
        if (!watching() || (watch != null && watch.alive())) return;
        MAIN.removeCallbacks(FIND);
        MAIN.postDelayed(FIND, 300);
        MAIN.postDelayed(FIND, 900);
        MAIN.postDelayed(FIND, 2000);
    }

    /** 手指在聊天页上点了一下（或者长按后松开）：多半马上要发东西，先把粒子画布备好，新消息一出现就能放，不用等画布起来。 */
    static void warm() {
        final ViewGroup l = watch == null ? null : watch.list.get();
        if (l != null && watch.alive() && l.isShown() && on()) Dust.warm(l, 1500);
    }

    private static ViewGroup chatList() {
        final Activity a = Popups.top;
        final View decor = a == null || a.getWindow() == null ? null : a.getWindow().peekDecorView();
        if (decor == null || !decor.isAttachedToWindow()) return null;
        for (ViewGroup l : Vanish.lists(decor)) {
            for (int i = 0; i < l.getChildCount(); i++) if (read(l.getChildAt(i)) > 0) return l;
        }
        return null;
    }

    private static void find() {
        try {
            if (!watching() || (watch != null && watch.alive())) return;
            final ViewGroup l = chatList();
            if (l == null) return;
            MAIN.removeCallbacks(FIND);
            watch = new Watch(l);
            Main.i("send: watching the chat list " + l.getClass().getName());
        } catch (Throwable t) {
            if (!oops) Main.w("send: find: " + t);
            oops = true;
        }
    }

    private static final ArrayList<Object> MSGS = new ArrayList<>();
    private static final ArrayList<String> IDS = new ArrayList<>();
    private static final long[] ATS = new long[8];
    private static final boolean[] MINE = new boolean[8];
    private static final int[] TYPES = new int[8];

    /**
     * 读这一行上挂着的消息：IDS 编号、ATS 发送时间（毫秒）、MINE 是不是自己发的。返回有几条，不是消息行返回 0。
     * 通常就一条；但一行的视图是回收再用的，没用上的部件上可能还挂着上一条消息，所以全都读出来，由调的人挑。
     */
    private static int read(View row) {
        IDS.clear();
        MSGS.clear();
        Rows.rowMsgs(row, MSGS, true, new int[]{400});
        if (MSGS.isEmpty()) Rows.rowMsgs(row, MSGS, false, new int[]{400});
        for (int i = 0; i < MSGS.size() && IDS.size() < ATS.length; i++) {
            final Object m = MSGS.get(i);
            final int type = Rows.type(m);
            if (Rows.notice(type)) continue;                    // 系统提示（“你撤回了一条消息”之类）不是消息
            final int k = IDS.size();
            IDS.add("m" + Rows.msgId(m));
            ATS[k] = Rows.createdAt(m);
            MINE[k] = Rows.mine(m);
            TYPES[k] = type;
        }
        MSGS.clear();
        return IDS.size();
    }

    private static boolean is(View row, String id) {
        return read(row) > 0 && IDS.contains(id);
    }

    // ----------------------------------------------------------------- 守着一个聊天列表

    private static final class Watch implements ViewTreeObserver.OnPreDrawListener {
        final WeakReference<ViewGroup> list;
        final ViewTreeObserver vto;
        final LinkedHashSet<String> seen = new LinkedHashSet<>();      // 露过面的消息：只有头一回露面才可能演
        View lastHead, lastTail;
        int lastN = -1, lastTotal = -2;
        long styledAt;
        boolean stopped;

        Watch(ViewGroup l) {
            list = new WeakReference<>(l);
            for (int i = 0; i < l.getChildCount(); i++) if (read(l.getChildAt(i)) > 0) seen.addAll(IDS);     // 现在就在屏幕上的：不演
            vto = l.getViewTreeObserver();
            vto.addOnPreDrawListener(this);
            AntiRecall.style(l);
        }

        boolean alive() {
            final ViewGroup l = list.get();
            return !stopped && l != null && l.isAttachedToWindow();
        }

        void stop() {
            if (stopped) return;
            stopped = true;
            try {
                if (vto.isAlive()) vto.removeOnPreDrawListener(this);
                final ViewGroup l = list.get();
                if (l != null) l.getViewTreeObserver().removeOnPreDrawListener(this);
            } catch (Throwable ignored) {
            }
            for (int i = plays.size() - 1; i >= 0; i--) plays.get(i).end("list gone");
            if (watch == this) watch = null;
        }

        @Override
        public boolean onPreDraw() {
            try {
                tick();
            } catch (Throwable t) {
                if (!oops) Main.w("send: " + t);
                oops = true;
                stop();
            }
            return true;
        }

        void tick() {
            final ViewGroup l = list.get();
            if (l == null || !l.isAttachedToWindow() || !watching()) {
                stop();
                return;
            }
            for (int i = plays.size() - 1; i >= 0; i--) plays.get(i).sync(l);
            // 聊天页被别的页面盖住时不看。它重新露出来的那一刻不设“静默期”：
            // 名片、相册选图、位置、转账、红包都是先跳去别的页面、发完再回来，新消息正是在“刚露出来”时出现的
            // （头一版设了 0.7 秒静默，这几类全被拦掉了，2026-12-04 日志里看到一条名片就是这么没演的）。
            // 不会因此乱演：露过面的消息都记在 seen 里，而且只演自己发的、半分钟内建的。
            // 这扇窗真的在屏幕上才看：相册、名片、转账那些页面盖在上面时，聊天页在底下照样会排版、照样会走到这里，
            // 头一版就在那时候把新消息演掉了——演是演了（日志里也写着演了），可你回到聊天时早演完了，什么都没看到。
            // 这里不看就不会把它记成“露过面”，等窗口回到屏幕上的第一帧再认、再演。
            if (!l.isShown() || l.getWindowVisibility() != View.VISIBLE) return;
            final int n = l.getChildCount();
            if (n == 0) return;
            final View head = l.getChildAt(0), tail = l.getChildAt(n - 1);
            final int total = Rows.count(l);
            final long now = SystemClock.uptimeMillis();
            if (head == lastHead && tail == lastTail && n == lastN && total == lastTotal) {
                // 行没换，但行里的内容可能换了（微信原地刷新一条）：防撤回的记号隔半秒补看一眼
                if (now - styledAt > 500) {
                    styledAt = now;
                    AntiRecall.style(l);
                }
                return;
            }
            final boolean grew = lastTotal >= 0 && total > lastTotal;
            lastHead = head;
            lastTail = tail;
            lastN = n;
            lastTotal = total;
            styledAt = now;
            AntiRecall.style(l);                        // 刚换上来的行：被撤回过的先把记号补上
            Recall.glance(l);                           // 等着补演的撤回刚露面：这一帧就换成提示字
            if (!on()) return;
            // 新消息只会出现在列表的一头（哪一头看这个应用的列表是正着排还是倒着排），两头各看几行
            note.setLength(0);
            for (int i = 0; i < n; i++) {
                if (i >= 3 && i < n - 4) continue;
                look(l, l.getChildAt(i));
            }
            // 列表变长了（多了消息）：记一行是怎么判的，只有类型、是不是自己发的、多久前发的，没有内容
            if (grew && told < 60 && Tune.f("send.log", 1f) > 0.5f) {
                told++;
                Main.i("send: the list grew" + (note.length() == 0 ? ", no new message recognised in the rows at either end" + ends(l) : note));
            }
        }

        /**
         * 列表变长了却没认出新消息时，把两头几行各是什么记下来（只有类型和“是不是早就露过面”，没有内容），
         * 好分清是“新来的是一条系统提示”（拍一拍、领红包那种，本来就不演）还是“新消息那一行没认出来”（那就是毛病）。
         */
        String ends(ViewGroup l) {
            final StringBuilder b = new StringBuilder(" | rows at the ends:");
            final int n = l.getChildCount();
            final ArrayList<Object> ms = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                if (i >= 3 && i < n - 4) continue;
                if (i == n - 4 && n > 7) b.append(" …");
                ms.clear();
                Rows.rowMsgs(l.getChildAt(i), ms);
                if (ms.isEmpty()) {
                    b.append(" [no message on it]");
                    continue;
                }
                b.append(" [");
                for (int k = 0; k < ms.size() && k < 3; k++) {
                    final Object m = ms.get(k);
                    final int type = Rows.type(m);
                    if (k > 0) b.append(", ");
                    b.append("type ").append(type);
                    if (Rows.notice(type)) b.append(" system notice");
                    else b.append(seen.contains("m" + Rows.msgId(m)) ? " seen before" : " NEW").append(Rows.mine(m) ? " yours" : " theirs");
                }
                b.append(']');
            }
            return b.toString();
        }

        final StringBuilder note = new StringBuilder();

        void look(ViewGroup l, View row) {
            final int k = read(row);
            if (k == 0) return;
            final long clock = System.currentTimeMillis(), fresh = (long) (Tune.f("send.fresh", 30f) * 1000f);
            String play = null;
            for (int i = 0; i < k; i++) {
                final String id = IDS.get(i);
                if (!seen.add(id)) continue;
                final long age = clock - ATS[i];
                final boolean wanted = MINE[i] || Tune.f("send.in", 0f) > 0.5f;
                final boolean ok = wanted && ATS[i] > 0L && Math.abs(age) <= fresh && play == null && plays.size() < 6 && row.getHeight() > 0;
                if (note.length() < 400) note.append("; type ").append(TYPES[i]).append(MINE[i] ? ", yours, " : ", theirs, ").append(ATS[i] <= 0L ? "no time" : (age / 100 / 10f) + " s old").append(ok ? " -> play" : " -> no");
                if (ok) play = id;
            }
            while (seen.size() > 600) {
                final Iterator<String> it = seen.iterator();
                it.next();
                it.remove();
            }
            if (play != null) new Play(play).begin(row);
        }
    }

    // ----------------------------------------------------------------- 一条消息拼出来

    private static final class Play implements View.OnAttachStateChangeListener {
        final String id;
        final long t0 = SystemClock.uptimeMillis();
        View row;
        Dust.Item item;
        long waited;
        boolean dead;

        Play(String id) {
            this.id = id;
        }

        void begin(View r) {
            plays.add(this);
            hide(r);
            Dust.warm(r, 2500);                         // 画布先备着，拍完就能放
            // 平时只等一帧，让里面的图和字排好（头一版等三帧，发送那一下看得出延迟）。
            // 刚从别的页面回来的：等到转场走完（见 resumed）。这段时间这一行是藏着的，不会先露一下再拼。
            final long back = resumedAt + (long) (Tune.f("send.back", 0.5f) * 1000f) - SystemClock.uptimeMillis();
            waited = Math.max((long) Tune.f("send.wait", 16f), Math.min(back, 1500L));
            MAIN.postDelayed(this::shoot, waited);
            MAIN.postDelayed(() -> end("timeout"), 4000);
        }

        void hide(View r) {
            row = r;
            r.setTransitionAlpha(0f);
            r.addOnAttachStateChangeListener(this);
        }

        void show() {
            final View r = row;
            row = null;
            if (r == null) return;
            r.removeOnAttachStateChangeListener(this);
            r.setTransitionAlpha(1f);
        }

        @Override
        public void onViewAttachedToWindow(View v) {
        }

        @Override
        public void onViewDetachedFromWindow(View v) {
            if (v == row) show();                       // 这一行被列表收走了：先亮回来，别让它带着“藏着”去给别的消息用
        }

        /** 每一帧画之前：那条消息还在不在我藏的这一行上。列表一刷新，消息可能换到另一行上去。 */
        void sync(ViewGroup l) {
            if (dead) return;
            if (row != null && row.getParent() == l && is(row, id)) {
                if (row.getTransitionAlpha() != 0f) row.setTransitionAlpha(0f);
                return;
            }
            View now = null;
            for (int i = 0; i < l.getChildCount() && now == null; i++) if (is(l.getChildAt(i), id)) now = l.getChildAt(i);
            show();
            if (now == null) {
                if (item == null) end("row gone");      // 还没开始放就不见了：算了。已经在放的让它放完
                return;
            }
            hide(now);
            if (item != null) item.follow = new WeakReference<>(now);
        }

        void shoot() {
            if (dead) return;
            final View r = row;
            if (r == null || !r.isAttachedToWindow() || r.getWidth() <= 0 || r.getHeight() <= 0) {
                end("row not on screen");
                return;
            }
            if (Tune.f("send.deep", 0f) > 0.5f) {
                Dust.deep(r, b -> {
                    if (b != null && Dust.filled(b) > 0.004f) got(b, "off-screen picture");
                    else got(row == null ? null : Dust.shot(row), "redrawn picture");
                });
            } else {
                got(Dust.shot(r), "redrawn picture");
            }
        }

        void got(Bitmap b, String how) {
            if (dead) return;
            final View r = row;
            final float filled = Dust.filled(b);
            if (r == null || !r.isAttachedToWindow() || b == null || filled <= 0.004f) {
                end(b == null ? "no picture" : "the picture came out empty");
                return;
            }
            final int[] at = new int[2];
            r.getLocationOnScreen(at);
            item = Dust.playIn(r, b, at[0], at[1], r, () -> end("assembled"));
            if (item == null) {
                end("no canvas");
                return;
            }
            Main.i("send: bubble assembling (" + how + ", " + Math.round(filled * 100f) + "% of the row has something, " + (SystemClock.uptimeMillis() - t0) + " ms after it appeared" + (waited > 100 ? ", waited for the page to come back" : "") + ")");
        }

        void end(String why) {
            if (dead) return;
            dead = true;
            show();
            plays.remove(this);
            if (!"assembled".equals(why)) Main.i("send: stopped (" + why + ")");
        }
    }

    // ----------------------------------------------------------------- 试播

    /** 电脑上发 send.test：拿当前聊天里最靠下的那条消息演一遍拼出来（不发任何东西，只是让它重新“出现”一次）。 */
    static void demo() {
        try {
            final ViewGroup l = chatList();
            if (l == null) {
                Main.i("send: test: no chat list on this page");
                return;
            }
            View pick = null;
            int bottom = Integer.MIN_VALUE;
            final int[] at = new int[2];
            for (int i = 0; i < l.getChildCount(); i++) {
                final View c = l.getChildAt(i);
                if (read(c) == 0 || !Recall.inView(l, c)) continue;
                c.getLocationOnScreen(at);
                if (at[1] > bottom) {
                    bottom = at[1];
                    pick = c;
                }
            }
            if (pick == null) {
                Main.i("send: test: no message row in view");
                return;
            }
            int newest = 0;
            final int k = read(pick);
            for (int i = 1; i < k; i++) if (ATS[i] > ATS[newest]) newest = i;
            final String id = IDS.get(newest);
            for (Play p : plays) if (p.id.equals(id)) return;
            if (watch == null || !watch.alive()) watch = new Watch(l);
            Main.i("send: test on the newest row in view");
            new Play(id).begin(pick);
        } catch (Throwable t) {
            Main.w("send: test: " + t);
        }
    }
}
