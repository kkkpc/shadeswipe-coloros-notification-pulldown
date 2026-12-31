package dev.benm1.shadeswipe;

import android.content.Context;
import android.util.DisplayMetrics;
import android.view.MotionEvent;
import android.view.WindowManager;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.callbacks.XC_LoadPackage;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * ShadeSwipe — 桌面下滑展开通知列表 + 桌面双指上滑触发全局搜索。
 *
 * 目标机型：ColorOS 17（Android 17），已开启「通知与控制中心分离」模式。
 *
 * ── 下滑 → 通知列表 ─────────────────────────────────────────────
 * 前提：桌面「下拉」设置为「通知中心和控制中心」（SlideDownType=6）。
 * hook StatusBarTouchController.dispatchTouchEvent，ACTION_UP 时反射调用
 * StatusBarManager.expandNotificationsPanel()，阻断原转发。
 *
 * ── 上滑 → 全局搜索（双保险）────────────────────────────────────────
 * 用户实际桌面上滑原为 OPPO「图标下沉」。单指上滑由 v1 的 IconFallenHook
 * 处理（原方法返回 true 时触发搜索）；因单指触发不够丝滑，第二版新增
 * TwoFingerSwipeHook 在 Launcher.dispatchTouchEvent 自行识别双指上滑。
 * 两种上滑都打开全局搜索，互为双保险。DEX 反编译确认图标下沉控制器在
 * getPointerCount() >= 2 时直接 return false，故双指必须自行识别。
 * 下滑 → 通知列表（v1 已验证）保持不变。
 */
public class MainHook implements IXposedHookLoadPackage {

    private static final String TAG = "ShadeSwipe";

    private static final String CONTROLLER =
            "com.android.launcher3.uioverrides.touchcontrollers.StatusBarTouchController";
    private static final String ICON_FALLEN_CONTROLLER =
            "com.android.launcher.touch.IconFallenStatesTouchController";
    private static final String BRANCH_SEARCH_HELPER =
            "com.android.launcher3.allapps.branch.BranchSearchHelper";
    private static final String LAUNCHER = "com.android.launcher.Launcher";

    // ─────────────────────────────────────────────────────────────
    // 下滑 hook（B1 方案乙）：全程接管，从 ACTION_DOWN 起阻断原转发，
    // 单指向下越过阈值即调用一次 expandNotificationsPanel()。
    //
    // 背景：OplusStatusBarTouchController.onControllerInterceptTouchEvent 判定
    // 下滑后，通过 CachedEventDispatcher.c(consumer) 重放缓存的 DOWN/MOVE 到
    // StatusBarTouchController.dispatchTouchEvent（真机日志已证实 DOWN/MOVE/UP
    // 全部经过本 hook）。因此可以在 DOWN 阶段就 setResult(null) 跳过原方法，
    // SystemUiProxy.onStatusBarTouchEvent 不再被调用 → SystemUI 收不到任何事件。
    //
    // 取消语义（重要）：DOWN 一旦阻断，手势已无法完整交还给其他 Controller。
    // 因此横移 / 多指 / 上滑 / 异常等"取消"只是终止本状态机并继续吞掉本次手势
    // 剩余事件（MOVE/UP/CANCEL），绝不重新放行、不重复触发展开。
    // ─────────────────────────────────────────────────────────────
    public static class DispatchHook extends XC_MethodHook {
        /** 触发阈值：单指向下位移（px）。可配置，初始 120px。 */
        private static final float THRESHOLD_PX = 120f;
        /** 水平漂移容差：|dx| 超过它就终止本次手势。 */
        private static final float HORIZONTAL_TOLERANCE_PX = 120f;
        /** 若判定为上滑（dy < -UP_CANCEL_PX）则终止。 */
        private static final float UP_CANCEL_PX = 40f;
        /** 诊断日志开关（B1 收尾后关闭；需要重新排查时改回 true）。 */
        private static final boolean DEBUG = false;

        private boolean tracking;      // 本次手势由我们跟踪中
        private boolean done;          // 已触发过 / 已终止（本次手势不再处理）
        private float downX;
        private float downY;

        @Override
        protected void beforeHookedMethod(MethodHookParam param) {
            MotionEvent ev = (MotionEvent) param.args[0];
            if (ev == null) return;
            int action = ev.getActionMasked();

            if (DEBUG) {
                XposedBridge.log(TAG + ": B1 action=" + action
                        + " x=" + ev.getX() + " y=" + ev.getY()
                        + " pointers=" + ev.getPointerCount()
                        + " t=" + System.nanoTime() / 1000000L);
            }

            if (action == MotionEvent.ACTION_DOWN) {
                // 新的一次手势：重置状态机
                tracking = true;
                done = false;
                downX = ev.getX();
                downY = ev.getY();
                // 阻断原方法：dispatchTouchEvent 不再调 onStatusBarTouchEvent
                param.setResult(null);
                return;
            }

            if (!tracking) {
                // 非本次跟踪的手势（例如 DOWN 已被其他路径处理）：保持原样
                return;
            }

            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                // 结束：清理状态并阻断原方法
                cleanup();
                param.setResult(null);
                return;
            }

            if (action == MotionEvent.ACTION_POINTER_DOWN) {
                // 多指：终止本次手势（继续吞掉剩余事件，不放行）
                done = true;
                param.setResult(null);
                return;
            }

            if (action == MotionEvent.ACTION_MOVE) {
                if (!done) {
                    float dy = ev.getY() - downY;          // 向下为正
                    float dx = ev.getX() - downX;
                    if (Math.abs(dx) > HORIZONTAL_TOLERANCE_PX) {
                        // 横移 → 终止（不放行）
                        done = true;
                    } else if (dy < -UP_CANCEL_PX) {
                        // 上滑方向 → 终止（不放行）
                        done = true;
                    } else if (dy >= THRESHOLD_PX) {
                        // 达到阈值 → 立即触发展开（仅一次）
                        done = true;
                        Context ctx = resolveContext(param.thisObject);
                        if (ctx != null) {
                            expandNotifications(ctx);
                        }
                    }
                }
                // 所有 MOVE 都阻断，不再转发 SystemUI
                param.setResult(null);
                return;
            }
        }

        private void cleanup() {
            tracking = false;
            done = false;
            downX = 0f;
            downY = 0f;
        }
    }

    // ─────────────────────────────────────────────────────────────
    // 单指上滑 hook（v1）：图标下沉手势 → 全局搜索（双保险之一）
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
            // 原方法返回 true 才表示「单指图标下沉手势被识别」；false 则放行。
            if (!Boolean.TRUE.equals(param.getResult())) return;

            Object controller = param.thisObject;
            Context context = resolveContext(controller);
            if (context == null) {
                XposedBridge.log(TAG + ": icon-fallen matched, context unavailable; falling through");
                return;
            }

            // 搜索与复位分阶段处理：只要搜索成功就抑制原图标下沉，
            // 复位失败不应让已打开的搜索又叠加一次下沉动画。
            try {
                startGlobSearch.invoke(null, context);
            } catch (Throwable t) {
                XposedBridge.log(TAG + ": icon-fallen→search failed, falling through: " + t);
                return;
            }
            try {
                resetIconFallen.invoke(controller, true);
            } catch (Throwable t) {
                XposedBridge.log(TAG + ": icon-fallen reset failed, search already opened: " + t);
            }
            param.setResult(Boolean.FALSE);
            XposedBridge.log(TAG + ": single swipe-up requested global search instead of icon fallen");
        }
    }

    // ─────────────────────────────────────────────────────────────
    // 双指上滑 hook（v2）：在 Launcher.dispatchTouchEvent 自行识别双指手势
    // ─────────────────────────────────────────────────────────────
    private static final class TwoFingerSwipeHook extends XC_MethodHook {
        private final Method startGlobSearch;

        // 手势判定阈值：屏幕高度的一定比例，按设备自适配；下限保底避免小屏误触。
        private static final float THRESHOLD_RATIO = 0.06f;
        private static final int THRESHOLD_MIN_PX = 90;
        // 单指水平漂移容差与两指间距变化容差，均按竖向阈值等比缩放，用于否决横移/捏合。
        private static final float HORIZONTAL_TOLERANCE_RATIO = 1.0f;
        private static final float SPAN_TOLERANCE_RATIO = 0.5f;

        // 状态机（一个 Launcher 实例共享）
        private boolean tracking;
        private boolean twoFinger;
        private boolean aborted;      // 出现第三指/横移/捏合后，本次手势彻底作废
        private boolean validUp;
        private boolean triggered;
        private float baseX0;
        private float baseX1;
        private float baseY0;
        private float baseY1;
        private float baseSpan;       // POINTER_DOWN 时的两指直线距离
        private int thresholdPx = THRESHOLD_MIN_PX;

        private TwoFingerSwipeHook(Method startGlobSearch) {
            this.startGlobSearch = startGlobSearch;
        }

        @Override
        protected void beforeHookedMethod(MethodHookParam param) {
            MotionEvent ev = (MotionEvent) param.args[0];
            if (ev == null) return;
            int action = ev.getActionMasked();

            if (action == MotionEvent.ACTION_DOWN) {
                reset();
                tracking = true;
                thresholdPx = computeThreshold(param.thisObject);
                return;
            }
            if (action == MotionEvent.ACTION_CANCEL) {
                reset();
                return;
            }
            if (!tracking) return;

            if (action == MotionEvent.ACTION_POINTER_DOWN) {
                // 严格双指：落下第二指时若已超过 2 指（三指以上），本次手势直接作废。
                if (ev.getPointerCount() > 2) {
                    abort();
                    return;
                }
                if (ev.getPointerCount() == 2) {
                    twoFinger = true;
                    baseX0 = ev.getX(0);
                    baseX1 = ev.getX(1);
                    baseY0 = ev.getY(0);
                    baseY1 = ev.getY(1);
                    float spanX = baseX1 - baseX0;
                    float spanY = baseY1 - baseY0;
                    baseSpan = (float) Math.sqrt(spanX * spanX + spanY * spanY);
                }
                return;
            }

            if (action == MotionEvent.ACTION_MOVE) {
                if (!twoFinger || aborted) return;
                // 任何时刻不是恰好两指（例如中途加第三指），本次手势作废。
                if (ev.getPointerCount() != 2) {
                    abort();
                    return;
                }
                float dx0 = ev.getX(0) - baseX0;
                float dx1 = ev.getX(1) - baseX1;
                float dy0 = baseY0 - ev.getY(0);
                float dy1 = baseY1 - ev.getY(1);
                float centerUp = (dy0 + dy1) / 2f;

                float horizontalTolerance = thresholdPx * HORIZONTAL_TOLERANCE_RATIO;
                float spanTolerance = thresholdPx * SPAN_TOLERANCE_RATIO;

                float spanX = ev.getX(1) - ev.getX(0);
                float spanY = ev.getY(1) - ev.getY(0);
                float span = (float) Math.sqrt(spanX * spanX + spanY * spanY);

                boolean horizontalDrift = Math.abs(dx0) > horizontalTolerance
                        || Math.abs(dx1) > horizontalTolerance;
                // 两指竖直位移严重不一致或指间距明显变化，判定为捏合/非平移。
                boolean uneven = Math.abs(dy0 - dy1) > horizontalTolerance
                        || Math.abs(span - baseSpan) > spanTolerance;

                if (horizontalDrift || uneven) {
                    // 关键修复：横移或捏合一旦出现，立刻撤销已有候选，不再保留 validUp。
                    abort();
                    return;
                }

                if (dy0 > 0 && dy1 > 0 && centerUp >= thresholdPx) {
                    validUp = true;
                } else if (centerUp < thresholdPx * 0.5f) {
                    // 回退过多则撤销候选，避免"先上滑再下滑"仍被当作有效上滑。
                    validUp = false;
                }
                return;
            }

            if (action == MotionEvent.ACTION_POINTER_UP) {
                // 抬指即终结本次手势：命中则触发，然后统一清理，剩余 ACTION_UP 不再重复触发。
                if (twoFinger && validUp && !aborted && !triggered) {
                    trigger(param.thisObject);
                }
                reset();
                return;
            }

            if (action == MotionEvent.ACTION_UP) {
                if (twoFinger && validUp && !aborted && !triggered) {
                    trigger(param.thisObject);
                }
                reset();
            }
        }

        /** 作废当前手势并清空状态。 */
        private void abort() {
            aborted = true;
            twoFinger = false;
            validUp = false;
        }

        private void trigger(Object launcher) {
            triggered = true;
            try {
                Context ctx = resolveContext(launcher);
                if (ctx == null) {
                    XposedBridge.log(TAG + ": two-finger swipe-up matched, context unavailable");
                    return;
                }
                startGlobSearch.invoke(null, ctx);
                XposedBridge.log(TAG + ": two-finger swipe-up requested global search");
            } catch (Throwable t) {
                XposedBridge.log(TAG + ": two-finger search failed: " + t);
            }
        }

        private void reset() {
            tracking = false;
            twoFinger = false;
            aborted = false;
            validUp = false;
            triggered = false;
            baseX0 = 0f;
            baseX1 = 0f;
            baseY0 = 0f;
            baseY1 = 0f;
            baseSpan = 0f;
        }

        private int computeThreshold(Object launcher) {
            try {
                Context ctx = resolveContext(launcher);
                if (ctx != null) {
                    DisplayMetrics dm = new DisplayMetrics();
                    WindowManager wm = (WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE);
                    if (wm != null) {
                        wm.getDefaultDisplay().getMetrics(dm);
                        return Math.max(THRESHOLD_MIN_PX, (int) (dm.heightPixels * THRESHOLD_RATIO));
                    }
                }
            } catch (Throwable ignored) {
            }
            return THRESHOLD_MIN_PX;
        }
    }

    /** 从控制器/Activity 实例解析 Context（Launcher 自身即 Context）。 */
    private static Context resolveContext(Object controller) {
        if (controller == null) return null;
        Context direct = toContext(controller);
        if (direct != null) return direct;
        try {
            // StatusBarTouchController 已知字段名 mLauncher。
            try {
                Context c = toContext(XposedHelpers.getObjectField(controller, "mLauncher"));
                if (c != null) return c;
            } catch (Throwable ignored) {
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

    /** 安装单指上滑 hook（图标下沉 → 全局搜索，双保险之一）。 */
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
            XposedBridge.log(TAG + ": 单指上滑钩子已安装 " + ICON_FALLEN_CONTROLLER + ".onControllerInterceptTouchEvent");
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": 单指上滑钩子安装失败: " + t);
        }
    }

    /** 安装双指上滑 hook（双指上滑 → 全局搜索，双保险之二）。 */
    private static void hookTwoFingerSwipe(ClassLoader classLoader) {
        try {
            Class<?> searchHelper = XposedHelpers.findClass(BRANCH_SEARCH_HELPER, classLoader);
            Method startGlobSearch = searchHelper.getMethod("startGlobSearch", Context.class);

            XposedHelpers.findAndHookMethod(
                    LAUNCHER, classLoader,
                    "dispatchTouchEvent", MotionEvent.class,
                    new TwoFingerSwipeHook(startGlobSearch));
            XposedBridge.log(TAG + ": 双指上滑钩子已安装 " + LAUNCHER + ".dispatchTouchEvent");
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": 双指上滑钩子安装失败: " + t);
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

        // 单指上滑 → 全局搜索（双保险之一）
        hookIconFallen(lpp.classLoader);

        // 双指上滑 → 全局搜索（双保险之二）
        hookTwoFingerSwipe(lpp.classLoader);
    }
}
