package dev.xiao.stardust;

import android.app.Application;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;

import java.io.File;
import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * 内置的防撤回：对方撤回消息时，把消息留在聊天里，气泡变淡、旁边加一个小红标。
 *
 * 做法移植自 WeKit（https://github.com/Ujhhgtg/WeKit ，GPL-3.0）的
 * app/src/main/java/dev/ujhhgtg/wekit/features/items/chat/AntiMessageRecall.kt（提交 b22aa570）：
 *   - 拦：微信解析完“撤回通知”之后，把解析结果里的类型（.sysmsg.$type）抹成空。微信的分发就不认这是一条撤回，
 *     原来那条消息一个字不动地留着；结果里别的东西（newmsgid、replacemsg……）都不碰。
 *   - 记：微信不会给被留住的消息做记号，所以自己记一份“哪些消息是被撤回过的”，存在微信的私有目录里。
 *   - 标：被撤回过的消息，气泡主体透明度降到 0.4，气泡外侧贴底放一个小圆标（对方的消息放右边，自己的放左边，不出这一行）。
 *     透明度、间距、红色的四个色值、位置规则都是 WeKit 的。
 *
 * 和 WeKit 原版不一样的地方（GPL 要求写明改动）：
 *   - Kotlin 改成 Java，不依赖它的 DexKit、数据库、设置界面那几套；
 *   - “是不是你自己撤回的”不查数据库，看通知里的提示字是不是“你撤回了一条消息”（自己撤回的不留，和原版默认一样；原版“自己撤回的也留”那个选项没有搬）；
 *   - 小标不是往微信那一行里加一个视图，而是画在那一行的叠加层上（不参与微信的排版），图案是一个“撤”字；
 *   - 不挂微信“绑定一行”的方法：由 Send 里守着聊天列表的那个检查在列表换行时来刷记号；
 *   - 记录存成一个文本文件（一行一个消息编号），不用 MMKV。
 *
 * 和 WeKit 同时装着的时候：谁先看到这条撤回谁管。它先抹掉了类型，这里就不动、也不加自己的标（那条归它）；
 * 这里先抹掉了，它那边看到的就不是撤回、不会再管。所以一条消息只会有一家的记号。
 * 默认是自动档：发现微信里有 WeKit 在跑，这里就不拦，全交给它（见 on()）；antirecall 设成 1 = 不管有没有它都拦，0 = 一律不拦。
 */
final class AntiRecall {
    private AntiRecall() {}

    private static final String TYPE_KEY = ".sysmsg.$type";
    private static final float ALPHA = 0.4f;            // WeKit: RECALL_ALPHA
    private static final int GAP_DP = 4;                // WeKit: BADGE_GAP_DP
    private static final int SIZE_DP = 22;              // WeKit 是 28（它里面是个垃圾桶图标）；这里只有一个字，小一号
    private static final int ICON_LIGHT = 0xFFC62828, CIRCLE_LIGHT = 0xFFFFCDD2, ICON_DARK = 0xFFEF9A9A, CIRCLE_DARK = 0xFF3E1C1C;   // WeKit 的四个色值
    private static final int MAX = 5000;

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Set<Long> kept = Collections.synchronizedSet(new LinkedHashSet<Long>());
    private static final WeakHashMap<View, Mark> marks = new WeakHashMap<>();
    private static final ArrayList<Object> MSGS = new ArrayList<>();
    private static File store;
    private static boolean saving;

    /**
     * 拦不拦撤回。antirecall：0 = 关；1 = 开；负数 = 自动（默认）：微信里有 WeKit 在跑就让给它，没有才自己拦。
     * 关掉或让出去之后，已经被这里留住过的消息记号照旧（见 style）。
     */
    static boolean on() {
        final float v = Tune.f("antirecall", -1f);
        return v < 0f ? !wekit() : v > 0.5f;
    }

    private static boolean wekitSeen;
    private static long wekitAt;

    /**
     * 微信这个进程里有没有 WeKit 在跑。看的是进程的映射表里有没有它的安装包：它的原生库和资源是从安装包里映射进来的
     * （在作者的手机上看过，WeKit 开着时有十几条）。看到过一次就认定有；没看到的话隔 10 秒才再看一次。
     * 只知道“它在跑”，不知道它自己的防撤回开没开——它那边关着的话，自动档下两边都不拦。
     */
    static boolean wekit() {
        if (wekitSeen) return true;
        final long now = android.os.SystemClock.uptimeMillis();
        if (wekitAt != 0L && now - wekitAt < 10000L) return false;
        wekitAt = now;
        try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.FileReader("/proc/self/maps"))) {
            String line;
            while ((line = r.readLine()) != null) {
                if (line.contains("dev.ujhhgtg.wekit") || line.contains("moe.ouom.wekit")) {
                    wekitSeen = true;
                    Main.i("anti-recall: WeKit is running in this process");
                    break;
                }
            }
        } catch (Throwable ignored) {
        }
        return wekitSeen;
    }

    static void load(Application app) {
        try {
            store = new File(app.getFilesDir(), "stardust-kept");
            if (store.isFile()) {
                for (String line : new String(Files.readAllBytes(store.toPath()), StandardCharsets.UTF_8).split("\n")) {
                    final String s = line.trim();
                    if (!s.isEmpty()) kept.add(Long.parseUnsignedLong(s));
                }
            }
            Main.i("anti-recall: ready (" + kept.size() + " kept so far)");
        } catch (Throwable t) {
            Main.w("anti-recall: cannot read the record: " + t);
        }
    }

    private static void save() {
        if (store == null || saving) return;
        saving = true;
        MAIN.postDelayed(() -> {
            saving = false;
            final StringBuilder b = new StringBuilder();
            synchronized (kept) {
                while (kept.size() > MAX) {
                    final Iterator<Long> it = kept.iterator();
                    it.next();
                    it.remove();
                }
                for (Long s : kept) b.append(Long.toUnsignedString(s)).append('\n');
            }
            final byte[] bytes = b.toString().getBytes(StandardCharsets.UTF_8);
            new Thread(() -> {
                try {
                    Files.write(store.toPath(), bytes);
                } catch (Throwable t) {
                    Main.w("anti-recall: cannot write the record: " + t);
                }
            }, "stardust-kept").start();
        }, 400);
    }

    /**
     * 微信刚解析完一条撤回通知（可能在后台线程）。要留就把类型抹掉。返回 true = 这条是这里留住的。
     * own = 通知说的是你自己撤回的。
     */
    @SuppressWarnings("unchecked")
    static boolean decide(Map<?, ?> map, long svr, boolean own) {
        try {
            if (!on() || map == null || svr == 0L) return false;
            if (kept.contains(svr)) {
                ((Map<Object, Object>) map).put(TYPE_KEY, null);      // 同一条通知微信会解析好几遍，每一遍都要抹
                return true;
            }
            if (!"revokemsg".equals(map.get(TYPE_KEY))) return false;  // 已经被别的防撤回模块抹掉了：那条归它
            if (own) return false;                                     // 你自己撤回的不留
            ((Map<Object, Object>) map).put(TYPE_KEY, null);
            kept.add(svr);
            save();
            Main.i("anti-recall: kept a recalled message");
            MAIN.post(Send::restyle);                                  // 多半正在屏幕上：马上把记号加上，不等列表下次换行
            return true;
        } catch (Throwable t) {
            Main.w("anti-recall: " + t);
            return false;
        }
    }

    // ----------------------------------------------------------------- 给被留住的消息做记号

    private static final class Mark {
        final long svr;
        final View content;
        final Badge badge;

        Mark(long svr, View content, Badge badge) {
            this.svr = svr;
            this.content = content;
            this.badge = badge;
        }
    }

    /** 把这个聊天列表里看得见的行过一遍：被撤回过的加上记号，换去显示别的消息的行把记号拿掉。主线程。 */
    static void style(ViewGroup list) {
        if (kept.isEmpty() && marks.isEmpty()) return;
        final boolean on = true;                        // 关掉的只是“拦”；以前留住的照样标着
        for (int i = 0; i < list.getChildCount(); i++) {
            try {
                mark(list.getChildAt(i), on);
            } catch (Throwable t) {
                Main.w("anti-recall: mark: " + t);
                return;
            }
        }
    }

    private static void mark(View row, boolean on) {
        long svr = 0L;
        boolean mine = false;
        if (on && !kept.isEmpty()) {
            MSGS.clear();
            Rows.rowMsgs(row, MSGS, true, new int[]{400});
            if (MSGS.isEmpty()) Rows.rowMsgs(row, MSGS, false, new int[]{400});
            for (int i = 0; i < MSGS.size(); i++) {
                final Object m = MSGS.get(i);
                final long s = Rows.svrId(m);
                if (s != 0L && !Rows.notice(Rows.type(m)) && kept.contains(s)) {
                    svr = s;
                    mine = Rows.mine(m);
                    break;
                }
            }
            MSGS.clear();
        }
        final Mark had = marks.get(row);
        if (svr == 0L) {
            if (had != null) clear(row, had);
            return;
        }
        final View content = Rows.content(row);
        if (had != null && had.svr == svr && had.content == content) {
            if (content.getAlpha() > 0.99f) content.setAlpha(ALPHA);     // 微信重新绑这一行时把透明度还原了：再降回去
            return;
        }
        if (had != null) clear(row, had);
        final Mark mk = new Mark(svr, content, new Badge(row, content, mine));
        content.setAlpha(ALPHA);
        mk.badge.setBounds(0, 0, row.getWidth(), row.getHeight());
        row.getOverlay().add(mk.badge);
        marks.put(row, mk);
    }

    private static void clear(View row, Mark m) {
        marks.remove(row);
        if (Math.abs(m.content.getAlpha() - ALPHA) < 0.02f) m.content.setAlpha(1f);
        row.getOverlay().remove(m.badge);
    }

    /** 这一行上有没有这里加的记号。 */
    static boolean marked(View row) {
        return marks.containsKey(row);
    }

    /** 撤回动画要拍“被撤回之前的样子”：先把小标关掉，返回还原用的动作（气泡变淡那一半由调的人自己还原）。没有记号返回 null。 */
    static Runnable bare(View row) {
        final Mark m = marks.get(row);
        if (m == null) return null;
        m.badge.off = true;
        return () -> m.badge.off = false;
    }

    /** 小红标：一个圆，里面一个“撤”字。位置在画的时候现算（气泡在这一行里的哪儿就贴着哪儿），不参与微信的排版。 */
    private static final class Badge extends Drawable {
        final WeakReference<View> row, content;
        final boolean mine;
        final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        boolean off;

        Badge(View row, View content, boolean mine) {
            this.row = new WeakReference<>(row);
            this.content = new WeakReference<>(content);
            this.mine = mine;
            paint.setTypeface(Typeface.DEFAULT_BOLD);
            paint.setTextAlign(Paint.Align.CENTER);
        }

        @Override
        public void draw(Canvas c) {
            final View r = row.get(), b = content.get();
            if (off || r == null || b == null || b.getVisibility() != View.VISIBLE || b.getWidth() <= 0) return;
            // 气泡在这一行里的位置；中间有一层被撤回动画藏起来了（setTransitionAlpha(0)）就不画，跟着一起藏
            float x = 0f, y = 0f;
            View v = b;
            while (v != r) {
                if (v.getTransitionAlpha() < 0.01f) return;
                x += v.getLeft() + v.getTranslationX();
                y += v.getTop() + v.getTranslationY();
                final ViewParent p = v.getParent();
                if (!(p instanceof View)) return;
                v = (View) p;
                x -= v.getScrollX();
                y -= v.getScrollY();
            }
            final float dp = r.getResources().getDisplayMetrics().density, size = SIZE_DP * dp, gap = GAP_DP * dp;
            float left = mine ? x - gap - size : x + b.getWidth() + gap;
            left = Math.max(0f, Math.min(left, r.getWidth() - size));
            float top = y + b.getHeight() - size;
            top = Math.max(0f, Math.min(top, r.getHeight() - size));
            final boolean dark = (r.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(dark ? CIRCLE_DARK : CIRCLE_LIGHT);
            paint.setAlpha(190);
            c.drawCircle(left + size / 2f, top + size / 2f, size / 2f, paint);
            paint.setColor(dark ? ICON_DARK : ICON_LIGHT);
            paint.setAlpha(220);
            paint.setTextSize(size * 0.54f);
            c.drawText("撤", left + size / 2f, top + size / 2f - (paint.ascent() + paint.descent()) / 2f, paint);
        }

        @Override
        public void setAlpha(int a) {
        }

        @Override
        public void setColorFilter(ColorFilter f) {
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }
}
