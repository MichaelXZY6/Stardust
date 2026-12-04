package dev.xiao.stardust;

import android.view.View;
import android.view.ViewGroup;
import android.widget.AbsListView;
import android.widget.Adapter;
import android.widget.TextView;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.HashMap;

/**
 * 认“列表里的一行是谁”的小工具：哪个视图是列表、列表现在有几条、这一行是哪条消息/哪个会话、手指底下是哪一行。
 * 微信的类一律按名字和字段名认，只读不改；每个类查过一次就记住结果。
 */
final class Rows {
    private Rows() {}

    static final String RECYCLER = "androidx.recyclerview.widget.RecyclerView";
    static final String CHAT_LIST = "com.tencent.mm.pluginsdk.ui.tools.ChattingRecyclerView";
    static final String BUBBLE_TAGS = "com.tencent.mm.ui.chatting.viewitems";

    private static final HashMap<Class<?>, Boolean> RECYCLERS = new HashMap<>();

    static boolean isRecycler(View v) {
        final Class<?> c = v.getClass();
        Boolean b = RECYCLERS.get(c);
        if (b == null) {
            b = V.isA(v, RECYCLER);
            RECYCLERS.put(c, b);
        }
        return b;
    }

    static boolean isList(View v) {
        return v instanceof AbsListView || (v instanceof ViewGroup && isRecycler(v));
    }

    // ----------------------------------------------------------------- 列表现在一共有几条（不是屏幕上看得见的几条）

    private static final HashMap<String, Method> M = new HashMap<>();
    private static final Method NONE;

    static {
        Method m = null;
        try {
            m = Object.class.getMethod("hashCode");
        } catch (Throwable ignored) {
        }
        NONE = m;
    }

    /** 一个类上叫这个名字、不带参数的公开方法（查过一次就记住，没有也记住）。 */
    static Method method(Class<?> c, String name) {
        final String key = c.getName() + '#' + name;
        Method m = M.get(key);
        if (m == null) {
            m = NONE;
            try {
                m = c.getMethod(name);
            } catch (Throwable ignored) {
            }
            M.put(key, m);
        }
        return m == NONE ? null : m;
    }

    /** 列表的条数；问不出来返回 -1。 */
    static int count(ViewGroup list) {
        try {
            if (list instanceof AbsListView) {
                final Adapter a = ((AbsListView) list).getAdapter();
                return a == null ? 0 : a.getCount();
            }
            final Method ga = method(list.getClass(), "getAdapter");
            if (ga == null) return -1;
            final Object a = ga.invoke(list);
            if (a == null) return 0;
            final Method gc = method(a.getClass(), "getItemCount");
            return gc == null ? -1 : (Integer) gc.invoke(a);
        } catch (Throwable t) {
            return -1;
        }
    }

    // ----------------------------------------------------------------- 一行是哪条消息

    private static final HashMap<Class<?>, Field[]> MSG_FIELDS = new HashMap<>();     // 消息类 -> [msgId, msgSvrId, type, isSend, createTime]；不是消息类 -> 空数组
    private static final HashMap<Class<?>, Field[]> HOLD = new HashMap<>();           // 标签对象的类 -> 里面可能装着消息的字段
    private static final Field[] NO_FIELDS = new Field[0];

    private static Field declared(Class<?> c, String name) {
        for (Class<?> k = c; k != null && k != Object.class; k = k.getSuperclass()) {
            try {
                final Field f = k.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static Field[] msgFields(Class<?> c) {
        Field[] f = MSG_FIELDS.get(c);
        if (f == null) {
            f = NO_FIELDS;
            final String n = c.getName();
            if (!n.startsWith("java.") && !n.startsWith("android.") && !n.startsWith("androidx.") && !n.startsWith("kotlin.")) {
                final Field svr = declared(c, "field_msgSvrId"), id = declared(c, "field_msgId");
                if (svr != null && id != null) f = new Field[]{id, svr, declared(c, "field_type"), declared(c, "field_isSend"), declared(c, "field_createTime")};
            }
            MSG_FIELDS.put(c, f);
        }
        return f;
    }

    static boolean isMsg(Object o) {
        return o != null && msgFields(o.getClass()).length > 0;
    }

    static long msgId(Object msg) {
        return num(msg, 0);
    }

    static long svrId(Object msg) {
        return num(msg, 1);
    }

    static int type(Object msg) {
        return (int) num(msg, 2);
    }

    /**
     * 是不是系统提示那一类（居中的小灰字），不是真的消息：10000、10002，以及低位是 10000 的那一族
     * （268445456 = 你自己撤回之后留下的那行“你撤回了一条消息 重新编辑”）。
     */
    static boolean notice(int type) {
        return type == 10000 || type == 10002 || (type & 0xFFFF) == 10000;
    }

    /** 是不是自己发出去的。 */
    static boolean mine(Object msg) {
        return num(msg, 3) == 1L;
    }

    /** 这条消息是什么时候建的（毫秒）。读不出来返回 0。 */
    static long createdAt(Object msg) {
        return num(msg, 4);
    }

    private static long num(Object msg, int which) {
        try {
            final Field f = msgFields(msg.getClass())[which];
            return f == null ? 0L : ((Number) f.get(msg)).longValue();
        } catch (Throwable t) {
            return 0L;
        }
    }

    /** 一个标签对象里装着的消息（它自己就是消息，或者它的某个字段是）。没有返回 null。 */
    static Object msgIn(Object tag) {
        if (tag == null) return null;
        final Class<?> c = tag.getClass();
        if (isMsg(tag)) return tag;
        final String n = c.getName();
        if (n.startsWith("java.") || n.startsWith("android.") || n.startsWith("kotlin.")) return null;
        Field[] fs = HOLD.get(c);
        if (fs == null) {
            final ArrayList<Field> out = new ArrayList<>();
            for (Class<?> k = c; k != null && k != Object.class && out.size() < 48; k = k.getSuperclass()) {
                final String kn = k.getName();
                if (kn.startsWith("android.") || kn.startsWith("androidx.") || kn.startsWith("java.")) break;
                try {
                    for (Field f : k.getDeclaredFields()) {
                        final Class<?> t = f.getType();
                        if (Modifier.isStatic(f.getModifiers()) || t.isPrimitive() || t.isArray() || t == String.class
                                || CharSequence.class.isAssignableFrom(t) || Number.class.isAssignableFrom(t) || View.class.isAssignableFrom(t)) continue;
                        f.setAccessible(true);
                        out.add(f);
                    }
                } catch (Throwable ignored) {
                }
            }
            fs = out.toArray(new Field[0]);
            HOLD.put(c, fs);
        }
        for (Field f : fs) {
            try {
                final Object o = f.get(tag);
                if (o != null && isMsg(o)) return o;
            } catch (Throwable ignored) {
            }
        }
        // 字段里没有：微信 8.0.78 聊天行上的标签是用一个不带参数的方法把消息交出来的
        Method g = GETTER.get(c);
        if (g == null) {
            g = NONE;
            try {
                for (Method m : c.getMethods()) {
                    if (m.getParameterCount() == 0 && !Modifier.isStatic(m.getModifiers()) && msgFields(m.getReturnType()).length > 0) {
                        g = m;
                        break;
                    }
                }
            } catch (Throwable ignored) {
            }
            GETTER.put(c, g);
        }
        if (g != NONE) {
            try {
                final Object o = g.invoke(tag);
                if (o != null && isMsg(o)) return o;
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static final HashMap<Class<?>, Method> GETTER = new HashMap<>();

    // 聊天行里有一个看不见的小视图，标签就是“消息编号 + 对方是谁”——认一行是哪条消息，读它最省事
    private static final String MSG_ID_TALKER = "com.tencent.mm.plugin.msg.MsgIdTalker";
    private static Class<?> idClass;
    private static Field idField;

    private static long tagMsgId(Object tag) {
        if (tag == null) return 0L;
        final Class<?> c = tag.getClass();
        if (c != idClass) {
            if (!c.getName().equals(MSG_ID_TALKER)) return 0L;
            idClass = c;
            idField = null;
            for (Field f : c.getDeclaredFields()) {
                if (!Modifier.isStatic(f.getModifiers()) && f.getType() == long.class) {
                    f.setAccessible(true);
                    idField = f;
                    break;
                }
            }
        }
        try {
            return idField == null ? 0L : idField.getLong(tag);
        } catch (Throwable t) {
            return 0L;
        }
    }

    /** 这一行是哪条消息（本机的消息编号）。不是消息行返回 0。 */
    static long rowMsgId(View row) {
        final long id = idIn(row, new int[]{300});
        if (id != 0L) return id;
        final Object m = rowMsg(row, null);
        return m == null ? 0L : msgId(m);
    }

    private static long idIn(View v, int[] budget) {
        if (budget[0]-- <= 0) return 0L;
        final long id = tagMsgId(v.getTag());
        if (id != 0L) return id;
        if (v instanceof ViewGroup) {
            final ViewGroup g = (ViewGroup) v;
            for (int i = g.getChildCount() - 1; i >= 0; i--) {
                final long r = idIn(g.getChildAt(i), budget);
                if (r != 0L) return r;
            }
        }
        return 0L;
    }

    /** 这一行（聊天列表的一个直接孩子）绑的是哪条消息。carrier[0] 带回装着它的那个视图。不是消息行返回 null。 */
    static Object rowMsg(View row, View[] carrier) {
        final int[] budget = {300};
        return rowMsg(row, carrier, budget);
    }

    private static Object rowMsg(View v, View[] carrier, int[] budget) {
        if (budget[0]-- <= 0) return null;
        final Object m = msgIn(v.getTag());
        if (m != null) {
            if (carrier != null) carrier[0] = v;
            return m;
        }
        if (v instanceof ViewGroup) {
            final ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                final Object r = rowMsg(g.getChildAt(i), carrier, budget);
                if (r != null) return r;
            }
        }
        return null;
    }

    /**
     * 这一行的视图上挂着的所有消息，收进 out（不重复）。visibleOnly = 只看看得见的部件。
     * 一行的视图是回收再用的：换去显示另一条消息时，这一回没用上、藏起来的部件上还挂着上一条消息的标记。
     * 所以“这一行是哪条消息”不能只取碰到的第一个——2026-12-04 发消息的动画就因为这个，文字能认、图片语音红包认成了别的消息。
     */
    static void rowMsgs(View v, ArrayList<Object> out, boolean visibleOnly, int[] budget) {
        if (budget[0]-- <= 0) return;
        final Object m = msgIn(v.getTag());
        if (m != null) {
            boolean had = false;
            for (int i = 0; i < out.size() && !had; i++) had = out.get(i) == m;
            if (!had) out.add(m);
        }
        if (v instanceof ViewGroup) {
            final ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                final View c = g.getChildAt(i);
                if (!visibleOnly || c.getVisibility() == View.VISIBLE) rowMsgs(c, out, visibleOnly, budget);
            }
        }
    }

    /** 同上，先只看看得见的部件；一个都没有再连藏着的一起看。 */
    static void rowMsgs(View row, ArrayList<Object> out) {
        out.clear();
        rowMsgs(row, out, true, new int[]{400});
        if (out.isEmpty()) rowMsgs(row, out, false, new int[]{400});
    }

    /**
     * 一条消息那一行里的“气泡主体”——和 WeKit 防撤回变淡的是同一个视图（它的找法照搬）：
     * 先问这一行的 holder 要 getMainContainerView()；没有就取第一个看得见、标签是微信消息标签的视图。都没有返回这一行自己。
     */
    static View content(View row) {
        try {
            final Object holder = row.getTag();
            if (holder != null) {
                final Method m = method(holder.getClass(), "getMainContainerView");
                if (m != null) {
                    final Object v = m.invoke(holder);
                    if (v instanceof View && ((View) v).isAttachedToWindow() && ((View) v).getWidth() > 0) return (View) v;
                }
            }
        } catch (Throwable ignored) {
        }
        // 没有：这一行里带微信消息标签、看得见的视图中，不是头像的、最大的那个
        final View[] best = {null};
        pick(row, row, best, new int[]{300});
        return best[0] != null ? best[0] : row;
    }

    private static void pick(View row, View v, View[] best, int[] budget) {
        if (budget[0]-- <= 0 || v.getVisibility() != View.VISIBLE) return;
        if (v != row && v.getTag() != null && v.getWidth() > 0 && v.getTag().getClass().getName().startsWith(BUBBLE_TAGS)
                && !v.getClass().getName().contains("Avatar")) {
            if (best[0] == null || (long) v.getWidth() * v.getHeight() > (long) best[0].getWidth() * best[0].getHeight()) best[0] = v;
            return;                                   // 气泡里面更小的带标签的东西不用再看
        }
        if (v instanceof ViewGroup) {
            final ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) pick(row, g.getChildAt(i), best, budget);
        }
    }

    // ----------------------------------------------------------------- 一行的“身份”

    private static final String[] ID_FIELDS = {"field_username", "field_msgId", "field_snsId", "field_localId", "field_id"};
    private static final HashMap<Class<?>, Field> ID_FIELD = new HashMap<>();
    private static Field NO_FIELD;

    static {
        try {
            NO_FIELD = Rows.class.getDeclaredField("NO_FIELD");
        } catch (Throwable ignored) {
        }
    }

    /**
     * 这一行是谁。能认出消息的用消息编号；系统列表能问到那一条数据的用数据上的编号；都不行就用这一行的长相（类名、大小、里面的字）。
     * 返回值开头的字母说明是哪一种：m 消息、d 数据、i 条目号、s 长相。
     */
    static String key(ViewGroup list, View child) {
        final long mid = rowMsgId(child);
        if (mid != 0L) return "m" + mid;
        if (list instanceof AbsListView) {
            try {
                final AbsListView l = (AbsListView) list;
                final Adapter a = l.getAdapter();
                final int pos = l.getPositionForView(child);
                if (a != null && pos >= 0 && pos < a.getCount()) {
                    final Object item = a.getItem(pos);
                    if (item != null) {
                        final Class<?> c = item.getClass();
                        Field f = ID_FIELD.get(c);
                        if (f == null) {
                            f = NO_FIELD;
                            if (!c.getName().startsWith("java.")) for (String n : ID_FIELDS) {
                                final Field g = declared(c, n);
                                if (g != null) {
                                    f = g;
                                    break;
                                }
                            }
                            ID_FIELD.put(c, f);
                        }
                        if (f != NO_FIELD) {
                            final Object v = f.get(item);
                            if (v != null && !"0".equals(String.valueOf(v))) return "d" + v;
                        }
                    }
                    if (a.hasStableIds()) return "i" + a.getItemId(pos);
                }
            } catch (Throwable ignored) {
            }
        }
        return "s" + look(child);
    }

    /** 一行的长相：类名、大小、里面所有的字。 */
    static String look(View v) {
        final StringBuilder b = new StringBuilder(64);
        b.append(v.getClass().getName().hashCode()).append(':').append(v.getWidth()).append('x').append(v.getHeight()).append(':');
        final int[] budget = {200};
        text(v, b, budget);
        return b.length() > 96 ? b.substring(0, 40) + b.toString().hashCode() : b.toString();
    }

    static void text(View v, StringBuilder out, int[] budget) {
        if (budget[0]-- <= 0 || v.getVisibility() != View.VISIBLE) return;
        if (v instanceof TextView) {
            final CharSequence t = ((TextView) v).getText();
            if (t != null && t.length() > 0) out.append(t).append('|');
        } else if (!(v instanceof ViewGroup)) {
            final CharSequence t = drawn(v);
            if (t != null && t.length() > 0) out.append(t).append('|');
            else if (v.getContentDescription() != null) out.append(v.getContentDescription()).append('|');
        }
        if (v instanceof ViewGroup) {
            final ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) text(g.getChildAt(i), out, budget);
        }
    }

    private static final HashMap<Class<?>, Method> DRAWN = new HashMap<>();

    /**
     * 自己画字的部件上写的字（不是系统的文字控件，但有个公开的 getText()）。
     * 有些应用的列表里，名字、时间、最后一句话都是这种：不读它，每一行在我们眼里长得一模一样，少了一行也认不出是哪一行。
     */
    private static CharSequence drawn(View v) {
        final Class<?> c = v.getClass();
        if (c == View.class || c.getName().startsWith("android.")) return null;
        Method m = DRAWN.get(c);
        if (m == null) {
            m = NONE;
            try {
                final Method g = c.getMethod("getText");
                if (CharSequence.class.isAssignableFrom(g.getReturnType())) m = g;
            } catch (Throwable ignored) {
            }
            DRAWN.put(c, m);
        }
        if (m == NONE) return null;
        try {
            final CharSequence t = (CharSequence) m.invoke(v);
            if (t != null && t.length() > 0) drawnHits++;
            return t;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 读到过几次“自己画的字”（用来判断某个列表的行是不是这种）。 */
    static int drawnHits;

    // ----------------------------------------------------------------- 手指底下是什么

    /** 一次点按落在哪：最小的那块字、最小的可点区域、最里面的列表和它的那一行。 */
    static final class Hit {
        TextView text;
        View clickable;
        ViewGroup list;
        View item;
        long textArea = Long.MAX_VALUE, clickArea = Long.MAX_VALUE, listArea = Long.MAX_VALUE;
    }

    static Hit hit(View root, int sx, int sy) {
        final Hit h = new Hit();
        walk(root, sx, sy, h, new int[2], new int[]{4000});
        return h;
    }

    private static void walk(View v, int sx, int sy, Hit h, int[] at, int[] budget) {
        if (budget[0]-- <= 0 || v.getVisibility() != View.VISIBLE || v.getWidth() <= 0 || v.getAlpha() < 0.05f) return;
        v.getLocationOnScreen(at);
        final int l = at[0], t = at[1];
        if (sx < l || sy < t || sx >= l + v.getWidth() || sy >= t + v.getHeight()) return;
        final long area = (long) v.getWidth() * v.getHeight();
        if (v instanceof TextView && ((TextView) v).getText() != null && ((TextView) v).getText().length() > 0 && area < h.textArea) {
            h.text = (TextView) v;
            h.textArea = area;
        }
        if ((v.isClickable() || v.isLongClickable()) && area <= h.clickArea) {
            h.clickable = v;
            h.clickArea = area;
        }
        if (v instanceof ViewGroup) {
            final ViewGroup g = (ViewGroup) v;
            final boolean list = isList(v);
            for (int i = g.getChildCount() - 1; i >= 0; i--) {
                final View c = g.getChildAt(i);
                if (list && area <= h.listArea && c.getVisibility() == View.VISIBLE) {
                    c.getLocationOnScreen(at);
                    if (sx >= at[0] && sy >= at[1] && sx < at[0] + c.getWidth() && sy < at[1] + c.getHeight()) {
                        h.list = g;
                        h.item = c;
                        h.listArea = area;
                    }
                }
                walk(c, sx, sy, h, at, budget);
            }
        }
    }

    /** 点到的那个按钮上写的字（很短的那种）；不像按钮返回 null。 */
    static String label(Hit h) {
        if (h.text != null) {
            final String s = h.text.getText().toString().trim();
            if (s.length() > 0 && s.length() <= 14 && s.indexOf('\n') < 0) return s;
            if (s.length() > 14) return null;
        }
        if (h.clickable != null) {
            final CharSequence d = h.clickable.getContentDescription();
            final StringBuilder b = new StringBuilder();
            text(h.clickable, b, new int[]{40});
            String s = b.toString();
            if (s.endsWith("|")) s = s.substring(0, s.length() - 1);
            if (s.isEmpty() && d != null) s = d.toString();
            s = s.trim();
            if (s.length() > 0 && s.length() <= 14 && s.indexOf('|') < 0) return s;
        }
        return null;
    }
}
