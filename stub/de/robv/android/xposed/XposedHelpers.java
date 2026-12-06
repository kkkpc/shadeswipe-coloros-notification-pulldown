package de.robv.android.xposed;
public final class XposedHelpers {
    private XposedHelpers() {}
    public static XC_MethodHook.Unhook findAndHookMethod(String className, ClassLoader cl,
            String methodName, Object... paramTypesAndCallback) {
        throw new UnsupportedOperationException("stub");
    }
    public static XC_MethodHook.Unhook findAndHookMethod(Class<?> clazz, String methodName,
            Object... paramTypesAndCallback) {
        throw new UnsupportedOperationException("stub");
    }
    public static Object getObjectField(Object obj, String fieldName) {
        throw new UnsupportedOperationException("stub");
    }
    public static int getIntField(Object obj, String fieldName) {
        throw new UnsupportedOperationException("stub");
    }
    public static void setObjectField(Object obj, String fieldName, Object value) {
        throw new UnsupportedOperationException("stub");
    }
    public static Object callMethod(Object obj, String methodName, Object... args) {
        throw new UnsupportedOperationException("stub");
    }
    public static Class<?> findClass(String className, ClassLoader cl) {
        throw new UnsupportedOperationException("stub");
    }
}
