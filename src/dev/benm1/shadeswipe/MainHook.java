package dev.benm1.shadeswipe;

import android.content.Context;
import android.util.Log;
import android.view.MotionEvent;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XC_MethodReplacement;
import de.robv.android.xposed.callbacks.XC_LoadPackage;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

import java.lang.reflect.Method;

/**
 * ShadeSwipe v4 (diagnostic): hook StatusBarTouchController.dispatchTouchEvent
 * - 用 android.util.Log 输出到 logcat（XposedBridge.log 只进 LSPosed 日志文件）
 * - 用 XC_MethodHook before 先确认 hook 是否被调用，再决定是否 replace
 */
public class MainHook implements IXposedHookLoadPackage {

    private static final String TAG = "ShadeSwipe";
    private static final String CONTROLLER =
            "com.android.launcher3.uioverrides.touchcontrollers.StatusBarTouchController";

    public static class DispatchHook extends XC_MethodHook {
        @Override
        protected void beforeHookedMethod(MethodHookParam param) {
            MotionEvent ev = (MotionEvent) param.args[0];
            int action = ev == null ? -99 : ev.getActionMasked();
            Log.e(TAG, "dispatchTouchEvent CALLED action=" + action
                    + " x=" + (ev == null ? -1 : ev.getX())
                    + " y=" + (ev == null ? -1 : ev.getY()));
            if (action == MotionEvent.ACTION_UP) {
                Context ctx = null;
                try {
                    Object launcher = XposedHelpers.getObjectField(param.thisObject, "mLauncher");
                    if (launcher instanceof Context) ctx = (Context) launcher;
                } catch (Throwable t) {
                    Log.e(TAG, "getContext failed: " + t);
                }
                if (ctx != null) {
                    try {
                        Object sbm = ctx.getSystemService("statusbar");
                        Method m = Class.forName("android.app.StatusBarManager")
                                         .getMethod("expandNotificationsPanel");
                        m.setAccessible(true);
                        m.invoke(sbm);
                        Log.e(TAG, "expandNotificationsPanel invoked OK");
                    } catch (Throwable t) {
                        Log.e(TAG, "expand failed: " + t);
                    }
                } else {
                    Log.e(TAG, "ctx null, cannot expand");
                }
                // 阻止原方法 → 不转发给 SystemUI
                param.setResult(null);
            }
        }
    }

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpp) {
        if (!"com.android.launcher".equals(lpp.packageName)) return;
        Log.e(TAG, "handleLoadPackage called, installing hooks");
        XposedBridge.log(TAG + ": handleLoadPackage pkg=" + lpp.packageName);
        try {
            XposedHelpers.findAndHookMethod(
                    CONTROLLER, lpp.classLoader,
                    "dispatchTouchEvent", MotionEvent.class,
                    new DispatchHook());
            Log.e(TAG, "HOOK OK: dispatchTouchEvent");
            XposedBridge.log(TAG + ": hooked dispatchTouchEvent");
        } catch (Throwable t) {
            Log.e(TAG, "HOOK FAILED: " + t);
            XposedBridge.log(TAG + ": hook failed " + t);
        }
    }
}
