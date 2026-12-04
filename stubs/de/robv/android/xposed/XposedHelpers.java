package de.robv.android.xposed;

public final class XposedHelpers {
    public static XC_MethodHook.Unhook findAndHookMethod(Class<?> clazz, String methodName, Object... parameterTypesAndCallback) { throw new RuntimeException("stub"); }
    public static XC_MethodHook.Unhook findAndHookMethod(String className, ClassLoader classLoader, String methodName, Object... parameterTypesAndCallback) { throw new RuntimeException("stub"); }
    public static Class<?> findClassIfExists(String className, ClassLoader classLoader) { throw new RuntimeException("stub"); }
    public static Object getObjectField(Object obj, String fieldName) { throw new RuntimeException("stub"); }
    public static Object callMethod(Object obj, String methodName, Object... args) { throw new RuntimeException("stub"); }
    public static Object callStaticMethod(Class<?> clazz, String methodName, Object... args) { throw new RuntimeException("stub"); }
}
