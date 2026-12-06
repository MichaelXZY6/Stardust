package dev.xiao.stardust;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.TextView;

import java.util.ArrayDeque;
import java.util.WeakHashMap;

/**
 * 主页右上角那个“+”。作者 2026-12-05：“按一下，那个+按钮放大，伸出来，在任意位置点一下收回去，动画，速度，什么的和聊天里面的那个加号一样”。
 *
 * 做法和聊天输入栏的加号卡片是同一套（ChatBar 里“加号长成卡片”）：
 *   点开   加号的位置上出现一颗玻璃圆（引擎的 GlassBlob，真折射，后面是这一页的画面），它自己长大、伸到菜单的位置变成一张圆角卡片：
 *          弹簧 420 / 0.62（带过冲，duang），整体速度跟 speed（0.6 倍）——和聊天里加号卡片用的是同一组数（card.k / card.z）。
 *          菜单里那几行还是微信自己的（点了照常进扫一扫、收付款…），等 110 毫秒再淡进来（弹簧 300，不过冲），并且按卡片此刻的轮廓裁着，
 *          卡片长到哪、字露到哪。
 *   收起   点任意位置（微信自己的规矩），菜单照微信原来的时刻关，一毫秒不拖；玻璃卡片缩回加号那一点（和聊天里表情卡片收回去同一个动作），
 *          卡片上留一张那几行的照片跟着淡掉（按弹簧 700 的那条曲线）。
 *
 * 为什么玻璃放在页面上而不是菜单那扇窗里：菜单是另一扇小窗，够不到加号所在的位置，“从加号里伸出来”的那一段它画不了；
 * 页面这扇窗里的玻璃能直接拿到页面的画面当底图（ViewSource，不截图），也不用每次开菜单都给整页拍一张。
 * 所以这张菜单在 Popups 里不再换玻璃、不再截图，微信那块底色只是拿掉（关的时候还回去）。
 *
 * 玻璃平时藏着（不画、不出帧）。每个页面一份，页面一露面就先建好，免得第一次点的时候现建着色器卡一下。
 *
 * 认法不靠微信的类名：没有小箭头、贴着屏幕右上的弹出菜单，而且页面顶上那一条的最右边找得到一个小按钮。认不出就走 Popups 原来那套。
 * 开关 plus.anim（默认 1）。plus.key = 起步那颗圆的直径（dp，默认 40）；弹簧、圆角跟聊天卡片共用 card.k / card.z / card.radius。
 */
final class TopPlus {
    private TopPlus() {}

    private static final float KEY_DP = 40f, R_DP = 28f, OPEN_K = 420f, OPEN_Z = 0.62f;
    private static final WeakHashMap<Activity, Card> CARDS = new WeakHashMap<>();

    static boolean on() {
        return Tune.f("plus.anim", 1f) > 0.5f;
    }

    /** 一个页面上的那张卡片。 */
    static final class Card {
        Activity page;
        ViewGroup decor;
        GlassBlob blob;
        /** 这一次点开的菜单里跟着淡入、被裁着的那一层；它原来的轮廓设置（关的时候还回去）。 */
        View body;
        ViewOutlineProvider bodyOutline;
        boolean bodyClip;
        /** 页面坐标 → 菜单那一层自己的坐标，差多少。 */
        float dx, dy;
        float kx, ky, kd;
        /** 玻璃那块视图在页面里的左上角；它现在的宽高。 */
        int ox, oy, rw, rh;
        /** 起步的那颗圆是不是主页顶栏上现成的那颗玻璃球（TopBar 借来的，收完要还）；球在屏幕上的中心和直径。 */
        boolean ball;
        float bsx, bsy, bd;
        /** 铺的颜色：从球的颜色过渡到卡片的颜色；现在铺的是哪个。 */
        int fillFrom, fillTo, fillNow;
        /** 这一次点开：玻璃出了多少帧、什么时候开始、最后一帧什么时候（核对卡不卡用）。 */
        int frames;
        long openAt, lastAt;
        /** 菜单那一层内容在页面里的左上角（收起时那张照片画在这儿）。 */
        float bx, by;
        final RectF menu = new RectF();
        final Rect clip = new Rect();
        float clipR;
        boolean open;
        int gen;
        Bitmap ghost;
        long closeAt;
        final Path path = new Path();
        final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
    }

    /** 页面露面了：有右上角小按钮的页面先把玻璃建好（藏着）。只给一个任务最底下的那一页（主页）预建，别的页面用到再建。 */
    static void warm(final Activity a) {
        if (!on() || a == null || CARDS.containsKey(a) || !(a.isTaskRoot() || a.getClass().getName().endsWith(".ui.LauncherUI"))) return;
        // 不看这一刻窗里有没有内容（微信冷启动时主页露面那一刻还没有）：到点再看
        new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(() -> {
            try {
                if (!a.isFinishing() && !a.isDestroyed() && !CARDS.containsKey(a)) card(a);
            } catch (Throwable t) {
                Main.w("plus: warm: " + t);
            }
        }, 700L);
    }

    private static Card card(Activity a) {
        Card c = CARDS.get(a);
        if (c != null && c.blob.isAttachedToWindow()) return c;
        final View d = a.getWindow() == null ? null : a.getWindow().peekDecorView();
        if (!(d instanceof ViewGroup) || ((ViewGroup) d).getChildCount() == 0 || !d.isAttachedToWindow()) return null;
        final ViewGroup decor = (ViewGroup) d;
        Ui.sync(a);
        c = new Card();
        c.page = a;
        c.decor = decor;
        final GlassBlob blob = new GlassBlob(a, new ViewSource(decor.getChildAt(0)));
        blob.setEnabled(false);                       // 不收触摸：整页的点按照旧归微信
        blob.add(0f, 0f, 1f, 1f, 0.5f);
        blob.snap(0, 0f, 0f, 0f, 0f, 0f).hide(0, 0f, 0f);
        Volume.attach(blob);                          // 和输入栏同一层立体：斜面明暗、色散、连续曲率的圆角
        blob.sheen(0, null);
        blob.setVisibility(View.INVISIBLE);
        decor.addView(blob, new android.widget.FrameLayout.LayoutParams(1, 1));       // 点开时才知道要盖多大一块（见 region）
        c.blob = blob;
        CARDS.put(a, c);
        note("plus: glass ready on " + a.getClass().getSimpleName() + " shader=" + blob.shaderOk());
        return c;
    }

    /**
     * 菜单进场。认不出是右上角加号菜单就返回 null，调用的人照原来的办法放。
     * b = 菜单里的那一层内容（它在屏幕上的位置此刻是没缩放过的）。
     */
    static Card open(View root, final View b, float arrowX) {
        if (!on()) return null;
        final Activity a = Popups.top;
        if (a == null || a.getWindow() == null) return null;
        final int[] at = new int[2];
        b.getLocationOnScreen(at);
        final DisplayMetrics dm = b.getResources().getDisplayMetrics();
        if (at[0] + b.getWidth() < dm.widthPixels - Ui.dp(40) || at[1] > dm.heightPixels / 3) return null;
        final View key = key(a, dm.widthPixels, at[1] + Ui.dp(20));
        if (key == null) return null;
        final int[] kat = new int[2], dat = new int[2];
        key.getLocationOnScreen(kat);
        // 菜单带小箭头的：箭头得指着这个按钮才算（长按消息的菜单也带箭头，指的是那条消息）
        if (!Float.isNaN(arrowX) && Math.abs(arrowX - (kat[0] + key.getWidth() / 2f)) > Ui.dp(22)) return null;
        final Card c = card(a);
        if (c == null || !c.blob.shaderOk()) return null;
        final long t0 = SystemClock.uptimeMillis();
        final int gen = ++c.gen;
        drop(c);
        c.decor.getLocationOnScreen(dat);
        // 主页顶栏上有现成的玻璃球：就从那颗球起步（同样大小、同一个位置），球先收掉；没有（别的页面）就在按钮上现出一颗
        if (!c.ball) {
            final float[] ball = TopBar.lift(a, key);
            if (ball != null) {
                c.ball = true;
                c.bsx = ball[0];
                c.bsy = ball[1];
                c.bd = ball[2];
            }
        }
        c.kd = c.ball ? c.bd : Ui.dpf(Tune.f("plus.key", KEY_DP));
        // 玻璃那块视图只盖住“加号 + 菜单 + 一圈余量”（余量给过冲和阴影）。整屏那么大的话显卡每帧要算整屏：
        // 2026-12-05 真机量过，光这一项每帧十毫秒，而屏幕是 120Hz、一帧只有八毫秒——作者说的“卡死了”就是它
        final float kxd = (c.ball ? c.bsx : kat[0] + key.getWidth() / 2f) - dat[0], kyd = (c.ball ? c.bsy : kat[1] + key.getHeight() / 2f) - dat[1];
        final float ml = at[0] - dat[0], mt = at[1] - dat[1];
        final int m = Ui.dp(Tune.f("plus.room", 26f));
        final int rl = Math.max(0, (int) Math.floor(Math.min(kxd - c.kd / 2f, ml)) - m), rt = Math.max(0, (int) Math.floor(Math.min(kyd - c.kd / 2f, mt)) - m);
        final int rr = Math.min(c.decor.getWidth(), (int) Math.ceil(Math.max(kxd + c.kd / 2f, ml + b.getWidth())) + m);
        final int rb = Math.min(c.decor.getHeight(), (int) Math.ceil(Math.max(kyd + c.kd / 2f, mt + b.getHeight())) + m);
        final boolean moved = region(c, rl, rt, rr - rl, rb - rt);
        c.kx = kxd - c.ox;
        c.ky = kyd - c.oy;
        c.menu.set(ml - c.ox, mt - c.oy, ml - c.ox + b.getWidth(), mt - c.oy + b.getHeight());
        c.bx = ml - c.ox;
        c.by = mt - c.oy;
        c.dx = c.ox + dat[0] - at[0];
        c.dy = c.oy + dat[1] - at[1];
        c.frames = 0;
        c.openAt = t0;
        c.lastAt = t0;
        final float speed = Main.speed();             // 顺手把引擎的快慢对齐（聊天里是输入栏每帧在对）

        // 玻璃：和聊天卡片同一个底色（深色 #1C1C1E / 浅色 #FAFAFA 薄薄一层）；菜单上的字是白的就一定用深的，不然读不清
        final GlassBlob blob = c.blob;
        final boolean darkFill = Ui.dark;         // 浅色模式下是浅色玻璃，菜单里微信的白字白图标由 Popups 改成深色
        c.fillTo = darkFill ? Ui.alpha(0xFF1C1C1E, Tune.f("plus.fill", 0.50f)) : Ui.alpha(0xFFFAFAFA, Tune.f("plus.fill", 0.55f));
        c.fillFrom = c.ball ? Looks.barFill() : c.fillTo;
        c.fillNow = c.fillFrom;
        blob.fill(0, c.fillFrom, 1f);
        blob.outline(darkFill ? 0 : Looks.ring());
        blob.glass.blur(Ui.dpf(Looks.blurDp("bar.blobBlur", GlassBlobMath.BLUR_DP)));
        blob.setVisibility(View.VISIBLE);
        final Runnable grow = () -> {
            if (c.gen != gen || !c.open) return;
            blob.snap(0, c.kx, c.ky, c.kd, c.kd, c.kd / 2f);
            final float rad = Math.min(Ui.dpf(Tune.f("card.radius", R_DP)), Math.min(c.menu.width(), c.menu.height()) / 2f);
            blob.place(0, c.menu.centerX(), c.menu.centerY(), c.menu.width(), c.menu.height(), rad,
                    Tune.f("card.k", OPEN_K), Tune.f("card.z", OPEN_Z));
        };
        c.open = true;
        if (moved) {
            // 这块视图刚换了位置和大小（只有头一次，或者菜单的大小变了）：等它排好版再起步
            blob.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
                @Override
                public void onLayoutChange(View v, int l, int t, int r, int bt, int ol, int ot, int or, int ob) {
                    blob.removeOnLayoutChangeListener(this);
                    grow.run();
                }
            });
        } else {
            grow.run();
        }

        // 菜单里的内容：先藏着，按卡片的轮廓裁；110 毫秒后淡进来
        c.body = b;
        c.bodyOutline = b.getOutlineProvider();
        c.bodyClip = b.getClipToOutline();
        b.animate().cancel();
        b.setScaleX(1f);
        b.setScaleY(1f);
        Spring.of(b, Spring.ALPHA).snap(0f);
        b.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View v, Outline o) {
                o.setRoundRect(c.clip, c.clipR);
            }
        });
        b.setClipToOutline(true);
        track(c);
        blob.onFrame(() -> {
            tint(c);
            track(c);
        });
        b.postDelayed(() -> {
            if (c.gen == gen && c.open) Spring.of(b, Spring.ALPHA).config(300f * speed * speed, 1f).to(1f);
        }, 110L);
        // 收起时卡片上要留一张这几行的照片：等长好了、停稳了再拍，不占开头那几帧
        b.postDelayed(() -> {
            try {
                if (c.gen == gen && c.open && b.isAttachedToWindow() && b.getWidth() > 0) c.ghost = Dust.shot(b);
            } catch (Throwable t) {
                Main.w("plus: shot: " + t);
            }
        }, 900L);
        note("plus: open, glass " + (rr - rl) + "x" + (rb - rt) + (moved ? " (re-laid out)" : "") + ", menu " + Math.round(c.menu.width()) + "x" + Math.round(c.menu.height()) + " from key " + key.getClass().getSimpleName() + " "
                + key.getWidth() + "x" + key.getHeight() + " at " + Math.round(c.kx) + "," + Math.round(c.ky) + ", set up in "
                + (SystemClock.uptimeMillis() - t0) + " ms");
        return c;
    }

    /** 把玻璃那块视图摆到页面的 (l, t)、宽高 (w, h)。已经是了就不动、返回 false；动了返回 true（要等它重新排版）。 */
    private static boolean region(Card c, int l, int t, int w, int h) {
        c.ox = l;
        c.oy = t;
        if (c.rw == w && c.rh == h && c.blob.getLeft() == l && c.blob.getTop() == t && c.blob.getWidth() == w && c.blob.getHeight() == h) return false;
        c.rw = w;
        c.rh = h;
        final android.widget.FrameLayout.LayoutParams lp = new android.widget.FrameLayout.LayoutParams(w, h, android.view.Gravity.TOP | android.view.Gravity.LEFT);
        lp.leftMargin = l;
        lp.topMargin = t;
        c.blob.setLayoutParams(lp);
        return true;
    }

    /** 这几行日志在模块管理器自己的日志里也留一份：手机上别的应用日志太多，系统那份几秒就被冲掉（2026-12-05 就是这样没查到）。 */
    static void note(String m) {
        Main.i(m);
        try {
            de.robv.android.xposed.XposedBridge.log("Stardust " + m);
        } catch (Throwable ignored) {
        }
    }

    /**
     * 找到菜单里真正的那块面板了（它可能比整层内容小一圈）：卡片改成长到面板那么大。弹簧接着走，不重来。
     */
    static void fit(Card c, View panel) {
        if (c == null || !c.open || panel == null || panel.getWidth() <= 0 || panel.getHeight() <= 0) return;
        final int[] at = new int[2], dat = new int[2];
        panel.getLocationOnScreen(at);
        c.decor.getLocationOnScreen(dat);
        final float l = at[0] - dat[0] - c.ox, t = at[1] - dat[1] - c.oy;
        if (Math.abs(l - c.menu.left) < 1f && Math.abs(t - c.menu.top) < 1f
                && Math.abs(panel.getWidth() - c.menu.width()) < 1f && Math.abs(panel.getHeight() - c.menu.height()) < 1f) return;
        final float ox = c.menu.left, oy = c.menu.top;
        c.menu.set(l, t, l + panel.getWidth(), t + panel.getHeight());
        final float rad = Math.min(Ui.dpf(Tune.f("card.radius", R_DP)), Math.min(c.menu.width(), c.menu.height()) / 2f);
        c.blob.place(0, c.menu.centerX(), c.menu.centerY(), c.menu.width(), c.menu.height(), rad, Tune.f("card.k", OPEN_K), Tune.f("card.z", OPEN_Z));
        note("plus: card fitted to the panel " + panel.getWidth() + "x" + panel.getHeight() + " (moved " + Math.round(l - ox) + "," + Math.round(t - oy) + ")");
    }

    /** 每一帧：菜单的内容按卡片此刻的轮廓裁。卡片还没伸到菜单那儿时，只留一个点（等于全藏着）。 */
    private static void track(Card c) {
        final View b = c.body;
        if (b == null || !c.open) return;
        c.frames++;
        c.lastAt = SystemClock.uptimeMillis();
        final GlassBlob g = c.blob;
        final float cx = g.x(0) + c.dx, cy = g.y(0) + c.dy, hw = g.halfWidth(0), hh = g.halfHeight(0);
        int l = Math.round(cx - hw), t = Math.round(cy - hh), r = Math.round(cx + hw), bt = Math.round(cy + hh);
        l = Math.max(0, l);
        t = Math.max(0, t);
        r = Math.min(b.getWidth(), r);
        bt = Math.min(b.getHeight(), bt);
        if (r - l < 2 || bt - t < 2) {
            l = 0;
            t = 0;
            r = 1;
            bt = 1;
        }
        final float rad = Math.min(g.radius(0), Math.min(r - l, bt - t) / 2f);
        if (l == c.clip.left && t == c.clip.top && r == c.clip.right && bt == c.clip.bottom && rad == c.clipR) return;
        c.clip.set(l, t, r, bt);
        c.clipR = rad;
        b.invalidateOutline();
    }

    /** 菜单关了（或者正要关）：卡片缩回加号。不拦、不拖微信自己的关。重复叫只算一次。 */
    static void close(final Card c) {
        if (c == null || !c.open) return;
        c.open = false;
        final int gen = ++c.gen;
        try {
            final GlassBlob g = c.blob;
            c.closeAt = SystemClock.uptimeMillis();
            final float speed = Main.speed();
            if (c.ghost != null) {
                g.onContent((cv, blob) -> {
                    final Bitmap bmp = c.ghost;
                    if (bmp == null || bmp.isRecycled() || !blob.visible(0)) return;
                    // 弹簧 700、不过冲、从 1 落到 0 的那条曲线
                    final float w = (float) Math.sqrt(700f), t = (SystemClock.uptimeMillis() - c.closeAt) / 1000f * speed;
                    final float al = (1f + w * t) * (float) Math.exp(-w * t);
                    if (al < 0.01f) return;
                    final float hw = blob.halfWidth(0), hh = blob.halfHeight(0), x = blob.x(0), y = blob.y(0);
                    final float rad = Math.min(blob.radius(0), Math.min(hw, hh));
                    c.path.rewind();
                    c.path.addRoundRect(x - hw, y - hh, x + hw, y + hh, rad, rad, Path.Direction.CW);
                    cv.save();
                    cv.clipPath(c.path);
                    c.paint.setAlpha(Math.round(255f * Math.min(1f, al)));
                    cv.drawBitmap(bmp, c.bx, c.by, c.paint);
                    cv.restore();
                });
            }
            if (c.ball) {
                // 缩回成顶栏上那颗球那么大（聊天里“卡片缩回成加号”的那根弹簧：600、不回弹），到位的那一帧把真的球换回来
                g.onFrame(() -> {
                    tint(c);
                    if (c.gen == gen && Math.abs(g.baseWidth(0) - c.kd) < 1.5f && Math.abs(g.baseHeight(0) - c.kd) < 1.5f
                            && Math.abs(g.x(0) - c.kx) < 1.5f && Math.abs(g.y(0) - c.ky) < 1.5f) rest(c, gen);
                });
                g.place(0, c.kx, c.ky, c.kd, c.kd, c.kd / 2f, 600f, 1f);
            } else {
                g.onFrame(() -> {
                    if (c.gen == gen && !g.visible(0)) rest(c, gen);
                });
                g.hide(0, c.kx, c.ky);
            }
            g.postDelayed(() -> rest(c, gen), 2500L);        // 兜底
            note("plus: close; the opening ran " + c.frames + " glass frames in " + (c.lastAt - c.openAt) + " ms"
                    + (c.frames > 1 ? " (" + Math.round((c.lastAt - c.openAt) / (float) (c.frames - 1) * 10f) / 10f + " ms a frame)" : ""));
        } catch (Throwable t) {
            Main.w("plus: close: " + t);
            rest(c, gen);
        }
    }

    /** 菜单那扇窗拆掉了：把它那一层原来的轮廓设置还回去（微信会重复用这一层）。 */
    static void detached(Card c) {
        if (c == null) return;
        close(c);
        final View b = c.body;
        c.body = null;
        if (b == null) return;
        try {
            b.setOutlineProvider(c.bodyOutline);
            b.setClipToOutline(c.bodyClip);
            Spring.of(b, Spring.ALPHA).snap(1f);
        } catch (Throwable t) {
            Main.w("plus: restore: " + t);
        }
    }

    /** 收完了：玻璃藏起来，不再出帧。 */
    private static void rest(Card c, int gen) {
        if (c.gen != gen) return;
        c.blob.onFrame(null);
        c.blob.onContent(null);
        c.blob.setVisibility(View.INVISIBLE);
        if (c.ball) {
            c.ball = false;
            TopBar.drop(c.page);
        }
        drop(c);
    }

    private static void drop(Card c) {
        final Bitmap b = c.ghost;
        c.ghost = null;
        if (b != null && !b.isRecycled()) b.recycle();
    }

    /** 铺的颜色跟着大小走：还是球那么大时是球的颜色，长到四成就已经是卡片的颜色（缩回去反过来）。 */
    private static void tint(Card c) {
        if (c.fillFrom == c.fillTo) return;
        final float span = c.menu.width() - c.kd;
        float p = span <= 1f ? 1f : (c.blob.baseWidth(0) - c.kd) / span;
        p = Math.max(0f, Math.min(1f, p * 2.5f));
        final int a = c.fillFrom, b = c.fillTo;
        final int col = (Math.round((a >>> 24) + ((b >>> 24) - (a >>> 24)) * p) << 24)
                | (Math.round(((a >> 16) & 255) + (((b >> 16) & 255) - ((a >> 16) & 255)) * p) << 16)
                | (Math.round(((a >> 8) & 255) + (((b >> 8) & 255) - ((a >> 8) & 255)) * p) << 8)
                | Math.round((a & 255) + ((b & 255) - (a & 255)) * p);
        if (col == c.fillNow) return;
        c.fillNow = col;
        c.blob.fill(0, col, 1f);
    }

    /** 菜单上的字是不是浅色的（白字要配深底）。 */
    private static boolean lightText(View b) {
        final View t = V.find(b, v -> v instanceof TextView && v.getVisibility() == View.VISIBLE && ((TextView) v).length() > 0);
        if (t == null) return false;
        final int col = ((TextView) t).getCurrentTextColor();
        return (((col >> 16) & 255) * 0.299f + ((col >> 8) & 255) * 0.587f + (col & 255) * 0.114f) > 150f;
    }

    /**
     * 找加号：页面顶上那一条（菜单顶边以上）里，中心离屏幕右边不到 44dp 的小东西（18–64dp 见方），挑最里面、最小的那个。
     */
    private static View key(Activity a, int screenW, int maxY) {
        final View decor = a.getWindow().peekDecorView();
        if (decor == null) return null;
        final int lo = Ui.dp(18), hi = Ui.dp(64), near = Ui.dp(44);
        final int[] at = new int[2];
        View best = null;
        long bestArea = Long.MAX_VALUE;
        final ArrayDeque<View> q = new ArrayDeque<>();
        q.add(decor);
        int seen = 0;
        while (!q.isEmpty() && seen++ < 3000) {
            final View v = q.poll();
            if (v.getVisibility() != View.VISIBLE || v.getWidth() <= 0 || v.getHeight() <= 0 || v instanceof GlassBlob) continue;
            v.getLocationOnScreen(at);
            if (at[1] > maxY || at[0] + v.getWidth() < screenW - hi - near) continue;     // 整块都不在右上角那一小片里：连同里面的都跳过
            final float cx = at[0] + v.getWidth() / 2f, cy = at[1] + v.getHeight() / 2f;
            final boolean leaf = !(v instanceof ViewGroup) || ((ViewGroup) v).getChildCount() == 0;
            if (leaf && v.getWidth() >= lo && v.getWidth() <= hi && v.getHeight() >= lo && v.getHeight() <= hi
                    && cx > screenW - near && cy < maxY && v.getAlpha() > 0.5f) {
                final long area = (long) v.getWidth() * v.getHeight();
                if (area < bestArea) {
                    bestArea = area;
                    best = v;
                }
            }
            if (v instanceof ViewGroup) {
                final ViewGroup g = (ViewGroup) v;
                for (int i = 0; i < g.getChildCount(); i++) q.add(g.getChildAt(i));
            }
        }
        return best;
    }
}
