package dev.benm1.shadeswipe;

import android.content.Context;
import android.view.MotionEvent;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.callbacks.XC_LoadPackage;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

import java.lang.reflect.Method;

/**
 * ShadeSwipe — 桌面空白处单指下滑 → 展开通知列表（而非控制中心）。
 *
 * 目标机型：ColorOS 17（Android 17），已开启「通知与控制中心分离」模式。
 *
 * 工作原理：
 *   桌面「下拉」设置为「通知中心和控制中心」时，OplusStatusBarTouchController 会接管
 *   桌面下滑手势，并调用父类 StatusBarTouchController.dispatchTouchEvent(MotionEvent)。
 *   本模块 hook 该方法，在 ACTION_UP 时反射调用
 *   StatusBarManager.expandNotificationsPanel()，并跳过原方法转发（不交给 SystemUI
 *   做左右分区判定），从而让桌面中间下滑也打开纯通知列表。
 *
 * 前提：桌面设置必须选「下拉 = 通知中心和控制中心」（SlideDownType=6）。
 */
public class MainHook implements IXposedHookLoadPackage {

    private static final String TAG = "ShadeSwipe";
    private static final String CONTROLLER =
            "com.android.launcher3.uioverrides.touchcontrollers.StatusBarTouchController";

    /** 手势结束（ACTION_UP）时展开通知列表，并阻断原转发。 */
    public static class DispatchHook extends XC_MethodHook {
        @Override
        protected void beforeHookedMethod(MethodHookParam param) {
            MotionEvent ev = (MotionEvent) param.args[0];
            if (ev == null) return;

            if (ev.getActionMasked() == MotionEvent.ACTION_UP) {
                Context ctx = resolveContext(param.thisObject);
                if (ctx == null) {
                    XposedBridge.log(TAG + ": expand skipped, context unresolved");
                    return;
                }
                if (expandNotifications(ctx)) {
                    // 展开成功，阻断原方法转发，避免 SystemUI 再次处理该手势
                    param.setResult(null);
                }
                // 展开失败则放行原方法，保留系统默认行为
            }
        }
    }

    /** 从 StatusBarTouchController 实例的 mLauncher 字段取 Context。 */
    private static Context resolveContext(Object controller) {
        try {
            Object launcher = XposedHelpers.getObjectField(controller, "mLauncher");
            if (launcher instanceof Context) {
                return (Context) launcher;
            }
            if (launcher != null) {
                Method m = launcher.getClass().getMethod("getApplicationContext");
                Object app = m.invoke(launcher);
                if (app instanceof Context) return (Context) app;
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": resolveContext failed: " + t);
        }
        return null;
    }

    /** 反射调用 StatusBarManager.expandNotificationsPanel()（hidden API）。 */
    private static boolean expandNotifications(Context ctx) {
        try {
            Object sbm = ctx.getSystemService("statusbar");
            if (sbm == null) {
                XposedBridge.log(TAG + ": expand failed, statusbar service null");
                return false;
            }
            Method m = Class.forName("android.app.StatusBarManager")
                             .getMethod("expandNotificationsPanel");
            m.setAccessible(true);
            m.invoke(sbm);
            return true;
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": expand failed: " + t);
            return false;
        }
    }

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpp) {
        if (!"com.android.launcher".equals(lpp.packageName)) return;
        try {
            XposedHelpers.findAndHookMethod(
                    CONTROLLER, lpp.classLoader,
                    "dispatchTouchEvent", MotionEvent.class,
                    new DispatchHook());
            XposedBridge.log(TAG + ": hooked " + CONTROLLER + ".dispatchTouchEvent");
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": hook failed: " + t);
        }
    }
}
