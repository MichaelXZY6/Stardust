package de.robv.android.xposed;

import java.lang.reflect.Member;
import de.robv.android.xposed.callbacks.XCallback;

public abstract class XC_MethodHook extends XCallback {
    public XC_MethodHook() {}
    public XC_MethodHook(int priority) {}
    protected void beforeHookedMethod(MethodHookParam param) throws Throwable {}
    protected void afterHookedMethod(MethodHookParam param) throws Throwable {}
    public static final class MethodHookParam extends XCallback.Param {
        public Member method;
        public Object thisObject;
        public Object[] args;
        public Object getResult() { throw new RuntimeException("stub"); }
        public void setResult(Object result) { throw new RuntimeException("stub"); }
        public void setThrowable(Throwable throwable) { throw new RuntimeException("stub"); }
        public Throwable getThrowable() { throw new RuntimeException("stub"); }
        public boolean hasThrowable() { throw new RuntimeException("stub"); }
    }
    public class Unhook {}
}
