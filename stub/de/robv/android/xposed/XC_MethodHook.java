package de.robv.android.xposed;
import java.lang.reflect.Member;
public abstract class XC_MethodHook {
    public XC_MethodHook() {}
    public XC_MethodHook(int priority) {}
    protected Object beforeHookedMethod(MethodHookParam param) throws Throwable { return null; }
    protected Object afterHookedMethod(MethodHookParam param) throws Throwable { return null; }
    public static class MethodHookParam<T> {
        public Member method;
        public Object thisObject;
        public Object[] args;
        public T result;
        public Throwable throwable;
        public boolean returnEarly;
    }
    public static class Unhook {
        public void unhook() {}
    }
}
