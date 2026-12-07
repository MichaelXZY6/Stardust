package dev.xiao.stardust;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.res.Configuration;
import android.database.DataSetObserver;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.GridView;
import android.widget.ImageView;
import android.widget.ListAdapter;
import android.widget.TextView;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.WeakHashMap;

/**
 * 和作者聊天时，加号面板最后一页多出一格“上传完整日志”（作者 2026-12-06 要的：用户闪退了、出问题了，能直接把日志发给他）。
 *
 * 只在和 AUTHOR 这个号的聊天里出现，别的聊天里加号面板一格不多。点一下：
 *   1. 把日志整理成一个文本文件：机型和版本、闪退记录（直装版才有）、星尘自己的日志文件（有的话）、
 *      系统日志里星尘和出错的那几类（只挑这几类，微信自己打的日志不带）。
 *   2. 存一份到手机的“下载”文件夹，再打开微信自己的“发送给朋友”页，用户选作者的聊天、点发送。
 *      发不发、发给谁，都是用户在微信自己的页面上点的；这里不替用户发任何东西。
 *   3. 转发页打不开：把最近一段日志放进剪贴板，提示粘贴发送。
 *
 * 那一格是怎么加进去的（照 8.0.78 的代码核对过）：
 *   加号面板（AppPanel）每一页是一个 GridView（AppGrid），格子由它的适配器给。这里给最后一页的 GridView 换一个包着原适配器的适配器，
 *   多报一格。微信自己只认它存着的那个原适配器，不认 GridView 上挂的是谁，所以不受影响。
 *   多出来的那一格必须是微信自己的格子（向原适配器要一个、改掉图标和字）：微信会给每个格子发一条“露出来了”的统计，
 *   统计那段代码从格子上取它自己的记号，取不到就崩。点格子走的是 GridView 的“点了第几格”，多出来那一格自己接住点击，
 *   另外把微信的那个监听包一层，位置超出原来的格子数就不往下传。
 * 这里出任何错都只是不加这一格，不拦微信。
 */
final class LogSend {
    private LogSend() {}

    /** 作者的微信号（微信内部用的那个号）。 */
    static final String AUTHOR = "wxid_16yc0nqmxueu22";
    private static final String LABEL = "上传完整日志";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final WeakHashMap<View, long[]> CHECKED = new WeakHashMap<>();
    private static boolean failNoted, fullNoted, busy;
    private static String talkerSeen;

    // ------------------------------------------------------------------ 加一格

    /** 加号面板亮着的时候进来（每帧都可能来，自己隔 0.35 秒才真看一次）。 */
    static void offer(View panel) {
        try {
            if (panel == null || !V.nameHas(panel, "AppPanel")) return;
            final long now = SystemClock.uptimeMillis();
            long[] at = CHECKED.get(panel);
            if (at == null) CHECKED.put(panel, at = new long[1]);
            else if (now - at[0] < 350L) return;
            at[0] = now;

            final ArrayList<GridView> grids = new ArrayList<>();
            grids(panel, 0, grids);
            if (grids.isEmpty()) return;
            final String talker = talker(panel, grids.get(0));
            final boolean want = AUTHOR.equals(talker);
            if (talker != null && !talker.equals(talkerSeen)) {
                talkerSeen = talker;
                Main.i("log send: this chat is " + (want ? "the author's, the extra cell goes in" : "not the author's"));       // 不把号写进日志
            }

            GridView last = null;
            int lastPage = -1;
            for (GridView g : grids) {
                final int page = page(g);
                if (page >= lastPage) {
                    lastPage = page;
                    last = g;
                }
            }
            for (GridView g : grids) {                   // 不该有的先拿掉：换了聊天、页数变了
                final ListAdapter a = g.getAdapter();
                if (a instanceof Extra && (!want || g != last)) ((Extra) a).undo();
            }
            if (!want || last == null) return;
            final ListAdapter a = last.getAdapter();
            if (a == null || a instanceof Extra) return;
            final int cols = last.getNumColumns();
            if (cols <= 0 || a.getCount() <= 0) return;
            if (a.getCount() >= cols * rows(panel)) {
                if (!fullNoted) {
                    fullNoted = true;
                    Main.w("log send: the last page is full (" + a.getCount() + " cells), no room for the extra one");
                }
                return;
            }
            final View cell = cell(a, last);
            if (cell == null) return;
            new Extra(a, last, cell).apply();
            Main.i("log send: extra cell added on page " + (lastPage + 1) + " after " + a.getCount() + " cell(s)");
        } catch (Throwable t) {
            if (!failNoted) {
                failNoted = true;
                Main.w("log send: cannot add the cell", t);
            }
        }
    }

    private static void grids(View v, int depth, ArrayList<GridView> out) {
        if (v instanceof GridView) {
            if (V.nameHas(v, "AppGrid")) out.add((GridView) v);
            return;
        }
        if (depth >= 6 || !(v instanceof ViewGroup)) return;
        final ViewGroup g = (ViewGroup) v;
        for (int i = 0; i < g.getChildCount(); i++) grids(g.getChildAt(i), depth + 1, out);
    }

    private static int page(GridView g) {
        try {
            return (Integer) g.getClass().getMethod("getCurPage").invoke(g);
        } catch (Throwable t) {
            return 0;
        }
    }

    private static int rows(View panel) {
        try {
            final int r = (Integer) panel.getClass().getMethod("getPageMaxRowCount").invoke(panel);
            return r > 0 ? r : 2;
        } catch (Throwable t) {
            return 2;
        }
    }

    /** 向原适配器要一个微信自己的格子，改成我们的图标和字。 */
    private static View cell(ListAdapter a, GridView grid) {
        final View c = a.getView(0, null, grid);
        if (c == null || c.getTag() == null) return null;         // 微信的统计要从格子上取它的记号，没有就不能放进去
        final TextView label = (TextView) V.find(c, v -> v instanceof TextView && v.getVisibility() == View.VISIBLE && ((TextView) v).length() > 0);
        if (label == null) return null;
        final int ink = label.getCurrentTextColor();
        label.setText(LABEL);
        label.setSingleLine(true);
        label.setEllipsize(null);
        label.setTextSize(TypedValue.COMPLEX_UNIT_PX, label.getTextSize() * 0.86f);       // 六个字，比微信的四个字长
        final ImageView icon = (ImageView) V.find(c, v -> v instanceof ImageView && v.getVisibility() == View.VISIBLE && ((ImageView) v).getDrawable() != null);
        if (icon != null) {
            final Drawable old = icon.getDrawable();
            final int s = old.getIntrinsicWidth() > 0 ? Math.max(old.getIntrinsicWidth(), old.getIntrinsicHeight()) : Math.round(48f * c.getResources().getDisplayMetrics().density);
            icon.setImageDrawable(new Glyph(s, (ink & 0x00FFFFFF) | 0xE6000000));
        }
        c.setContentDescription(LABEL);
        c.setOnClickListener(LogSend::send);
        c.setOnLongClickListener(v -> true);
        return c;
    }

    /** 包着微信原来那个适配器，末尾多一格。 */
    private static final class Extra extends BaseAdapter {
        final ListAdapter orig;
        final GridView grid;
        final View cell;
        AdapterView.OnItemClickListener click;
        AdapterView.OnItemLongClickListener hold;
        private final DataSetObserver relay = new DataSetObserver() {
            @Override public void onChanged() { notifyDataSetChanged(); }
            @Override public void onInvalidated() { notifyDataSetInvalidated(); }
        };

        Extra(ListAdapter orig, GridView grid, View cell) {
            this.orig = orig;
            this.grid = grid;
            this.cell = cell;
        }

        void apply() {
            orig.registerDataSetObserver(relay);
            click = grid.getOnItemClickListener();
            hold = grid.getOnItemLongClickListener();
            grid.setAdapter(this);
            if (click != null) grid.setOnItemClickListener((p, v, pos, id) -> {
                if (pos < orig.getCount()) click.onItemClick(p, v, pos, id);
            });
            if (hold != null) grid.setOnItemLongClickListener((p, v, pos, id) -> pos >= orig.getCount() || hold.onItemLongClick(p, v, pos, id));
        }

        void undo() {
            try {
                orig.unregisterDataSetObserver(relay);
            } catch (Throwable ignored) {
            }
            grid.setAdapter(orig);
            if (click != null) grid.setOnItemClickListener(click);
            if (hold != null) grid.setOnItemLongClickListener(hold);
        }

        @Override public int getCount() { return orig.getCount() + 1; }
        @Override public Object getItem(int p) { return p < orig.getCount() ? orig.getItem(p) : null; }
        @Override public long getItemId(int p) { return p < orig.getCount() ? orig.getItemId(p) : 0L; }
        @Override public boolean hasStableIds() { return orig.hasStableIds(); }
        @Override public int getViewTypeCount() { return orig.getViewTypeCount() + 1; }
        @Override public int getItemViewType(int p) { return p < orig.getCount() ? orig.getItemViewType(p) : orig.getViewTypeCount(); }
        @Override public boolean areAllItemsEnabled() { return true; }
        @Override public boolean isEnabled(int p) { return p >= orig.getCount() || orig.isEnabled(p); }
        @Override public View getView(int p, View convert, ViewGroup parent) { return p < orig.getCount() ? orig.getView(p, convert, parent) : cell; }
    }

    /** 那一格的图标：一张纸，上面一个向上的箭头。 */
    private static final class Glyph extends Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private final int size;

        Glyph(int size, int color) {
            this.size = size;
            paint.setColor(color);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);
        }

        @Override
        public void draw(Canvas c) {
            final Rect b = getBounds();
            final float s = Math.min(b.width(), b.height()) * 0.5f, x = b.exactCenterX() - s / 2f, y = b.exactCenterY() - s / 2f;
            paint.setStrokeWidth(s * 0.075f);
            path.rewind();
            // 纸（右上折角）
            path.moveTo(x + s * 0.20f, y + s * 0.08f);
            path.lineTo(x + s * 0.60f, y + s * 0.08f);
            path.lineTo(x + s * 0.80f, y + s * 0.28f);
            path.lineTo(x + s * 0.80f, y + s * 0.92f);
            path.lineTo(x + s * 0.20f, y + s * 0.92f);
            path.close();
            // 箭头
            path.moveTo(x + s * 0.50f, y + s * 0.74f);
            path.lineTo(x + s * 0.50f, y + s * 0.42f);
            path.moveTo(x + s * 0.36f, y + s * 0.55f);
            path.lineTo(x + s * 0.50f, y + s * 0.41f);
            path.lineTo(x + s * 0.64f, y + s * 0.55f);
            c.drawPath(path, paint);
        }

        @Override public int getIntrinsicWidth() { return size; }
        @Override public int getIntrinsicHeight() { return size; }
        @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); }
        @Override public void setColorFilter(ColorFilter cf) { paint.setColorFilter(cf); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    // ------------------------------------------------------------------ 这是和谁的聊天

    private static String talker(View panel, GridView grid) {
        // 1. 8.0.78：格子自己记着聊天的环境（一个弱引用），它的 x() 就是对方的号（微信自己做统计时取“chat_name”用的就是它）
        try {
            for (Field f : grid.getClass().getDeclaredFields()) {
                if (f.getType() != WeakReference.class) continue;
                f.setAccessible(true);
                final Object r = f.get(grid);
                final Object ctx = r == null ? null : ((WeakReference<?>) r).get();
                if (ctx == null) continue;
                final Method m = ctx.getClass().getMethod("x");
                if (m.getReturnType() != String.class) continue;
                final String s = (String) m.invoke(ctx);
                if (s != null && !s.isEmpty()) return s;
            }
        } catch (Throwable ignored) {
        }
        // 2. 别的版本：聊天页带着的参数 Chat_User；再不行看页面的 Intent
        final Activity act = activity(panel.getContext());
        if (act == null) return null;
        try {
            final String s = fromFragments(act.getClass().getMethod("getSupportFragmentManager").invoke(act), panel, 0);
            if (s != null) return s;
        } catch (Throwable ignored) {
        }
        try {
            return act.getIntent().getStringExtra("Chat_User");
        } catch (Throwable t) {
            return null;
        }
    }

    private static String fromFragments(Object fm, View panel, int depth) throws Exception {
        if (fm == null || depth > 3) return null;
        final List<?> list = (List<?>) fm.getClass().getMethod("getFragments").invoke(fm);
        if (list == null) return null;
        for (Object f : list) {
            if (f == null) continue;
            final Object root = f.getClass().getMethod("getView").invoke(f);
            if (!(root instanceof View) || !inside(panel, (View) root)) continue;
            final String deeper = fromFragments(f.getClass().getMethod("getChildFragmentManager").invoke(f), panel, depth + 1);
            if (deeper != null) return deeper;
            final Object args = f.getClass().getMethod("getArguments").invoke(f);
            if (args instanceof Bundle) {
                final String s = ((Bundle) args).getString("Chat_User");
                if (s != null && !s.isEmpty()) return s;
            }
        }
        return null;
    }

    private static boolean inside(View v, View ancestor) {
        for (ViewParent p = v.getParent(); p != null; p = p.getParent()) if (p == ancestor) return true;
        return false;
    }

    private static Activity activity(Context c) {
        for (int i = 0; i < 8 && c != null; i++) {
            if (c instanceof Activity) return (Activity) c;
            if (!(c instanceof ContextWrapper)) return null;
            c = ((ContextWrapper) c).getBaseContext();
        }
        return null;
    }

    // ------------------------------------------------------------------ 点了那一格

    private static void send(View v) {
        if (busy) return;
        busy = true;
        final Context c = v.getContext();
        toast(c, "正在整理日志…", false);
        new Thread(() -> {
            String text;
            try {
                text = collect(c.getApplicationContext());
            } catch (Throwable t) {
                text = "日志没整理出来：" + t;
            }
            final String done = text;
            MAIN.post(() -> {
                busy = false;
                try {
                    deliver(c, done);
                } catch (Throwable t) {
                    Main.w("log send: cannot deliver", t);
                    toast(c, "没成功：" + t.getClass().getSimpleName(), true);
                }
            });
        }, "stardust-log").start();
    }

    private static void deliver(Context c, String text) {
        final String name = "stardust-log-" + new SimpleDateFormat("MMdd-HHmmss", Locale.US).format(new Date()) + ".txt";
        Uri uri = null;
        try {
            final ContentResolver cr = c.getContentResolver();
            final ContentValues cv = new ContentValues();
            cv.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
            cv.put(MediaStore.MediaColumns.MIME_TYPE, "text/plain");
            cv.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
            uri = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
            try (OutputStream o = cr.openOutputStream(uri)) {
                o.write(text.getBytes(StandardCharsets.UTF_8));
            }
        } catch (Throwable t) {
            Main.w("log send: cannot save the file", t);
            uri = null;
        }
        if (uri != null) {
            try {
                // 微信自己的“发送给朋友”页（别的应用往微信分享文件走的就是它）：选谁、发不发，用户在那一页上点
                final Intent i = new Intent(Intent.ACTION_SEND);
                i.setClassName(c.getPackageName(), "com.tencent.mm.ui.tools.ShareImgUI");
                i.setType("text/plain");
                i.putExtra(Intent.EXTRA_STREAM, uri);
                i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                if (activity(c) == null) i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                c.startActivity(i);
                toast(c, "选作者的聊天，点发送就行。日志也存了一份在「下载/" + name + "」", true);
                Main.i("log send: file saved (" + text.length() + " chars), share page opened");
                return;
            } catch (Throwable t) {
                Main.w("log send: the share page did not open", t);
            }
        }
        try {
            final String tail = text.length() > 30_000 ? "…（前面略）\n" + text.substring(text.length() - 30_000) : text;
            ((ClipboardManager) c.getSystemService(Context.CLIPBOARD_SERVICE)).setPrimaryClip(ClipData.newPlainText("stardust-log", tail));
            toast(c, uri != null ? "转发页没打开。日志在「下载/" + name + "」，可以用加号里的「文件」发；最近一段也复制好了，直接粘贴发送也行"
                    : "日志（最近一段）已复制，粘贴发给作者就行", true);
        } catch (Throwable t) {
            toast(c, uri != null ? "日志在「下载/" + name + "」，请用加号里的「文件」发给作者" : "没成功：日志存不下来", true);
        }
    }

    private static void toast(Context c, String s, boolean lng) {
        try {
            Toast.makeText(c.getApplicationContext(), s, lng ? Toast.LENGTH_LONG : Toast.LENGTH_SHORT).show();
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------------ 日志里有什么

    private static String collect(Context app) {
        final StringBuilder sb = new StringBuilder(1 << 16);
        sb.append("星尘 完整日志  ").append(new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date())).append('\n');
        sb.append("星尘 ").append(Main.VERSION).append("，装在 ").append(app.getPackageName()).append('\n');
        try {
            final PackageInfo pi = app.getPackageManager().getPackageInfo(app.getPackageName(), 0);
            sb.append("微信 ").append(pi.versionName).append(" (").append(pi.getLongVersionCode()).append(")\n");
        } catch (Throwable ignored) {
        }
        sb.append("手机 ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append("，Android ").append(Build.VERSION.RELEASE)
                .append("（API ").append(Build.VERSION.SDK_INT).append("），").append(Build.SOC_MANUFACTURER).append(' ').append(Build.SOC_MODEL).append('\n');
        final boolean night = (app.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        sb.append(night ? "深色模式\n" : "浅色模式\n");

        // 直装版的闪退记录（别的版本没有这个文件夹）
        final File guard = new File(app.getFilesDir(), "stardust_guard");
        for (String n : new String[]{"off", "state", "crash.txt"}) {
            final File f = new File(guard, n);
            if (f.exists()) sb.append("\n==== 闪退记录 ").append(n).append('\n').append(tail(f, 80_000)).append('\n');
        }
        // 星尘自己另存的日志文件（有的版本有）
        final File[] cache = app.getCacheDir().listFiles();
        if (cache != null) for (File f : cache) {
            final String n = f.getName();
            if (f.isFile() && n.endsWith(".log") && (n.contains("stardust") || n.contains("mmglass")))
                sb.append("\n==== ").append(n).append('\n').append(tail(f, 400_000)).append('\n');
        }
        // 系统日志：只要星尘的、内置框架的、和出错的那几类（微信自己打的不带）
        sb.append("\n==== 系统日志（星尘 / 出错）\n");
        try {
            final Process p = Runtime.getRuntime().exec(new String[]{"logcat", "-d", "-v", "threadtime", "-b", "main,crash",
                    Main.TAG + ":V", "AndroidRuntime:E", "LSPatch:V", "LSPosed:V", "LSPosed-Bridge:V", "LSPlant:V", "DEBUG:V", "libc:F", "*:F"});
            final ByteArrayOutputStream out = new ByteArrayOutputStream();
            try (InputStream in = p.getInputStream()) {
                final byte[] buf = new byte[65536];
                int r;
                while (out.size() < 3_000_000 && (r = in.read(buf)) > 0) out.write(buf, 0, r);
            }
            p.destroy();
            String log = new String(out.toByteArray(), StandardCharsets.UTF_8);
            if (log.length() > 1_500_000) log = "…（前面略）\n" + log.substring(log.length() - 1_500_000);
            sb.append(log.isEmpty() ? "（没读到）\n" : log);
        } catch (Throwable t) {
            sb.append("（读不了：").append(t).append("）\n");
        }
        return sb.toString();
    }

    private static String tail(File f, int max) {
        try (RandomAccessFile r = new RandomAccessFile(f, "r")) {
            final long len = r.length();
            final int n = (int) Math.min(len, max);
            final byte[] b = new byte[n];
            r.seek(len - n);
            r.readFully(b);
            return (len > n ? "…（前面略）\n" : "") + new String(b, StandardCharsets.UTF_8);
        } catch (Throwable t) {
            return "（读不了：" + t + "）";
        }
    }
}
