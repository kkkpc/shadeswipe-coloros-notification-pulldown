package de.robv.android.xposed;
public abstract class XC_MethodReplacement extends XC_MethodHook {
    public XC_MethodReplacement() {}
    public XC_MethodReplacement(int priority) {}
    protected Object beforeHookedMethod(MethodHookParam param) throws Throwable {
        param.result = replaceHookedMethod(param);
        return param.result;
    }
    protected abstract Object replaceHookedMethod(MethodHookParam param) throws Throwable;
}
