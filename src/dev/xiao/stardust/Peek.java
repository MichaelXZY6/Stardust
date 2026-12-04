package dev.xiao.stardust;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;

/**
 * 开发用：不打开微信，看它某个类长什么样（父类、方法、字段）。
 * adb shell 'CLASSPATH=$(pm path dev.xiao.stardust | cut -d: -f2) app_process / dev.xiao.stardust.Peek $(pm path com.tencent.mm | cut -d: -f2) 类名 [类名…]'
 * 类名后面跟 :m 只列方法，:f 只列字段，:h 只列父类。
 */
public final class Peek {
    public static void main(String[] a) throws Throwable {
        final ClassLoader cl = new dalvik.system.PathClassLoader(a[0], Peek.class.getClassLoader());
        for (int i = 1; i < a.length; i++) {
            String name = a[i], what = "hmf";
            final int k = name.indexOf(':');
            if (k > 0) {
                what = name.substring(k + 1);
                name = name.substring(0, k);
            }
            System.out.println("== " + name);
            final Class<?> c;
            try {
                c = Class.forName(name, false, cl);
            } catch (Throwable t) {
                System.out.println("   (没有这个类) " + t);
                continue;
            }
            if (what.contains("h")) {
                for (Class<?> s = c.getSuperclass(); s != null; s = s.getSuperclass()) System.out.println("   extends " + s.getName());
                for (Class<?> s : c.getInterfaces()) System.out.println("   implements " + s.getName());
            }
            if (what.contains("m")) try {
                for (Method m : c.getDeclaredMethods()) {
                    final StringBuilder b = new StringBuilder("   ");
                    b.append(Modifier.toString(m.getModifiers())).append(' ').append(m.getReturnType().getName()).append(' ').append(m.getName()).append('(');
                    final Class<?>[] ps = m.getParameterTypes();
                    for (int j = 0; j < ps.length; j++) b.append(j > 0 ? "," : "").append(ps[j].getName());
                    System.out.println(b.append(')'));
                }
            } catch (Throwable t) {
                System.out.println("   (方法列不出来) " + t);
            }
            if (what.contains("f")) try {
                for (Field f : c.getDeclaredFields()) System.out.println("   " + Modifier.toString(f.getModifiers()) + ' ' + f.getType().getName() + ' ' + f.getName());
            } catch (Throwable t) {
                System.out.println("   (字段列不出来) " + t);
            }
        }
    }
}
