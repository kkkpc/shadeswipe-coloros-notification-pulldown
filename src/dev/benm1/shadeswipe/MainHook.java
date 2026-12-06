package dev.benm1.shadeswipe;

import android.content.Context;
import android.view.MotionEvent;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.callbacks.XC_LoadPackage;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * ShadeSwipe — 桌面下滑展开通知列表 + 桌面上滑触发全局搜索。
 *
 * 目标机型：ColorOS 17（Android 17），已开启「通知与控制中心分离」模式。
 *
 * ── 下滑 → 通知列表 ─────────────────────────────────────────────
 * 前提：桌面「下拉」设置为「通知中心和控制中心」（SlideDownType=6），否则
 * OplusStatusBarTouchController 不接管手势，hook 不生效。
 * hook StatusBarTouchController.dispatchTouchEvent，ACTION_UP 时反射调用
 * StatusBarManager.expandNotificationsPanel()，阻断原转发。
 *
 * ── 上滑 → 全局搜索 ─────────────────────────────────────────────
 * 目标设备上「上滑」实际触发 OPPO 的「图标下沉」，入口是
 * com.android.launcher.touch.IconFallenStatesTouchController.onControllerInterceptTouchEvent。
 * 该方法在识别到下沉手势后 setIconFallenState(true) 并 return true。
 * hook 用 afterHookedMethod：仅当原方法返回 true 时，先反射调用
 * BranchSearchHelper.startGlobSearch() 打开 HEYTAP 全局搜索，成功后再调用
 * 控制器复位方法 f(boolean) 恢复图标位置，并把返回值改为 false 阻止下沉动画。
 * 任一环节失败则放行原图标下沉行为，保证手势始终有可预期的回退。
 */
public class MainHook implements IXposedHookLoadPackage {

    private static final String TAG = "ShadeSwipe";

    private static final String CONTROLLER =
            "com.android.launcher3.uioverrides.touchcontrollers.StatusBarTouchController";
    private static final String ICON_FALLEN_CONTROLLER =
            "com.android.launcher.touch.IconFallenStatesTouchController";
    private static final String BRANCH_SEARCH_HELPER =
            "com.android.launcher3.allapps.branch.BranchSearchHelper";

    // ─────────────────────────────────────────────────────────────
    // 下滑 hook：ACTION_UP 展开通知列表
    // ─────────────────────────────────────────────────────────────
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
                    param.setResult(null);   // 阻断原转发，避免 SystemUI 再处理
                }
            }
        }
    }

    // ─────────────────────────────────────────────────────────────
    // 上滑 hook：图标下沉手势 → 全局搜索
    // ─────────────────────────────────────────────────────────────
    private static final class IconFallenHook extends XC_MethodHook {
        private final Method startGlobSearch;
        private final Method resetIconFallen;

        private IconFallenHook(Method startGlobSearch, Method resetIconFallen) {
            this.startGlobSearch = startGlobSearch;
            this.resetIconFallen = resetIconFallen;
        }

        @Override
        protected void afterHookedMethod(MethodHookParam param) {
            // 原方法返回 true 才表示「图标下沉手势被识别」；false 则放行。
            if (!Boolean.TRUE.equals(param.getResult())) return;

            try {
                Object controller = param.thisObject;
                Context context = resolveContext(controller);
                if (context == null) {
                    XposedBridge.log(TAG + ": icon-fallen matched, Launcher Context unavailable; falling through");
                    return;
                }

                // 先触发搜索：抛异常即回退，保留原图标下沉行为。
                startGlobSearch.invoke(null, context);

                // 搜索已请求，抑制图标下沉：复位图标位置，再阻止控制器继续拦截。
                resetIconFallen.invoke(controller, true);
                param.setResult(Boolean.FALSE);

                XposedBridge.log(TAG + ": desktop swipe-up requested global search instead of icon fallen");
            } catch (Throwable t) {
                XposedBridge.log(TAG + ": icon-fallen→search failed, falling through to icon fallen: " + t);
            }
        }
    }

    /** 从手势控制器实例解析 Launcher Context（兼容不同控制器的字段名）。 */
    private static Context resolveContext(Object controller) {
        if (controller == null) return null;
        try {
            // 先尝试已知字段名：StatusBarTouchController 用 mLauncher，
            // IconFallenStatesTouchController 混淆后为 a。
            for (String name : new String[]{"mLauncher", "a"}) {
                try {
                    Context c = toContext(XposedHelpers.getObjectField(controller, name));
                    if (c != null) return c;
                } catch (Throwable ignored) {
                }
            }
            // 兜底：遍历字段寻找 Context 类型。
            for (Field f : controller.getClass().getDeclaredFields()) {
                if (Context.class.isAssignableFrom(f.getType())) {
                    f.setAccessible(true);
                    Context c = toContext(f.get(controller));
                    if (c != null) return c;
                }
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": resolveContext failed: " + t);
        }
        return null;
    }

    private static Context toContext(Object v) {
        if (v instanceof Context) return (Context) v;
        if (v != null) {
            try {
                Method m = v.getClass().getMethod("getApplicationContext");
                Object app = m.invoke(v);
                if (app instanceof Context) return (Context) app;
            } catch (Throwable ignored) {
            }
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

    /** 安装上滑 hook（图标下沉 → 全局搜索）。 */
    private static void hookIconFallen(ClassLoader classLoader) {
        try {
            Class<?> searchHelper = XposedHelpers.findClass(BRANCH_SEARCH_HELPER, classLoader);
            Method startGlobSearch = searchHelper.getMethod("startGlobSearch", Context.class);

            Class<?> iconFallenController = XposedHelpers.findClass(ICON_FALLEN_CONTROLLER, classLoader);
            Method resetIconFallen = iconFallenController.getMethod("f", boolean.class);

            XposedHelpers.findAndHookMethod(
                    ICON_FALLEN_CONTROLLER, classLoader,
                    "onControllerInterceptTouchEvent", MotionEvent.class,
                    new IconFallenHook(startGlobSearch, resetIconFallen));
            XposedBridge.log(TAG + ": 上滑钩子已安装 " + ICON_FALLEN_CONTROLLER + ".onControllerInterceptTouchEvent");
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": 上滑钩子安装失败: " + t);
        }
    }

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpp) {
        if (!"com.android.launcher".equals(lpp.packageName)) return;

        // 下滑 → 通知列表
        try {
            XposedHelpers.findAndHookMethod(
                    CONTROLLER, lpp.classLoader,
                    "dispatchTouchEvent", MotionEvent.class,
                    new DispatchHook());
            XposedBridge.log(TAG + ": hooked " + CONTROLLER + ".dispatchTouchEvent");
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": 下滑 hook 失败: " + t);
        }

        // 上滑 → 全局搜索
        hookIconFallen(lpp.classLoader);
    }
}
