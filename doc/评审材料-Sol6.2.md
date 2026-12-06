# ShadeSwipe 下一步修改要点 · 评审材料

> 时间：2026-12-06 21:30 CST
> 设备：OPPO PLB110 / ColorOS 17 / Android 17 (SDK 37) / 临时 root (KernelSU v3.3.0) / **不可重启**
> 目标：**桌面空白处单指下滑 → 直接展开通知列表（不是控制中心磁贴）**

---

## 一、需求与已验证的现状

| 手势 | 实际结果 | 验证方式 |
| --- | --- | --- |
| 屏幕**顶部左侧**下滑 | ✅ 纯通知列表（0 磁贴） | 截图确认 |
| 桌面**中间**下滑 | ❌ 控制中心磁贴（WiFi/自动旋转/手电筒） | 截图确认（2026-12-06 21:07） |
| 桌面全局搜索入口 | HEYTAP 搜索 `com.heytap.quicksearchbox` | 反编译 |

设备已开 `separate_noti_and_qs_enable=true`（通知/控制中心分离模式，按屏幕左右分区）。

**用户诉求**：桌面中间下滑也要出**通知列表**，不要控制中心。

---

## 二、当前模块状态（已实测）

| 项 | 值 | 证据 |
| --- | --- | --- |
| 模块包名 | `dev.benm1.shadeswipe` | — |
| LSPosed 启用状态 | **enabled=1** | `/data/adb/lspd/config/modules_config.db` 的 `modules_state` 表 |
| 作用域 | `com.android.launcher` | 同库 `scope` 表 |
| 模块加载 | ✅ 已被 LSPosed 加载 | LSPosed 日志有该模块条目 |
| `AbstractMethodError` | ✅ **已修复**（曾因 stub 把 `XC_LoadPackage` 放错包） | 修复后 logcat 无该错误 |
| 实际 hook 效果 | ❌ **无效**（中间下滑仍出控制中心） | 截图对比 |

### 关键修复历史

**Bug 1（已修）**：stub 把 `XC_LoadPackage` 放在 `de.robv.android.xposed` 根包，真实 API 在 `de.robv.android.xposed.**callbacks**.XC_LoadPackage`。签名不匹配导致 `AbstractMethodError`，`handleLoadPackage` 从未执行。已从 `framework.dex` 验证并改正。

---

## 三、根因分析：hook 目标选错了

### 当前 hook 的实现

```java
// 当前 MainHook：hook 全局搜索入口
XposedHelpers.findAndHookMethod(
    "com.android.launcher3.allapps.branch.BranchSearchHelper",
    lpp.classLoader, "startGlobSearch", Context.class,
    new ShadeReplacement());   // → 调用 StatusBarManager.expandNotificationsPanel()
```

### 为什么无效：桌面下滑根本不走这条路

反编译 `OplusLauncher.apk` 找到真正的下滑入口：

**`com.android.launcher3.uioverrides.touchcontrollers.StatusBarTouchController`**

关键代码（`dispatchTouchEvent`，第 75-107 行）：

```java
public final void dispatchTouchEvent(MotionEvent motionEvent) {
    boolean z10 = BasePullDownContent2.f31736e && OverlayUtils.u() && FeatureOption.isExp
                && BasePullDownContent2.f31735d && FeatureOption.isOPDevice
                && !AppFeatureUtils.isTablet();
    if (!z10) {
        SystemUiProxy systemUiProxy = this.mSystemUiProxy;
        if (systemUiProxy.h()) {
            BasePullDownContent2 basePullDownContent2 = this.mPullDownDialog;
            if (basePullDownContent2 == null || !basePullDownContent2.g()) {
                systemUiProxy.onStatusBarTouchEvent(motionEvent);   // ★ 把触摸转发给 SystemUI
                return;
            }
            return;
        }
        return;
    }
    // z10 == true 时：显示"下拉对话框"（ShelfContent 或 PullDownContentWithSearch）
    ...
}
```

**结论**：
1. 桌面下滑的触摸事件被 `SystemUiProxy.onStatusBarTouchEvent(motionEvent)` **原样转发给 SystemUI 进程**
2. 真正的"出通知还是出控制中心"的判定，在 **SystemUI** 里，不在 Launcher
3. `expandNotificationsPanel()` 只能"展开通知面板"，**无法指定只出通知侧**——分离模式下它展开的仍是系统默认那一侧

### `canInterceptTouch` 的准入条件（第 57-67 行）

```java
public boolean canInterceptTouch(MotionEvent motionEvent, int i9) {
    LauncherState launcherState = LauncherState.NORMAL;
    if ((!quickstepLauncher.isInState(launcherState) && !OplusDrawerCanBeBlockedUtils2.isDrawerExiting(...))
        || AbstractFloatingView.getTopOpenViewWithType(..., TYPE_STATUS_BAR_SWIPE_DOWN_DISALLOW) != null) {
        return false;    // 只在 NORMAL 状态且无浮动窗口时接管
    }
    if (motionEvent.getY() > quickstepLauncher.getDragLayer().getHeight() - deviceProfile.config().bottom) {
        return false;    // 底部区域不接管
    }
    return SystemUiProxy.T.get(quickstepLauncher).h();   // SystemUiProxy 可用才接管
}
```

### 下滑判定逻辑（`onControllerInterceptTouchEvent`, 第 143-152 行）

```java
if (actionMasked == 2) {
    float y10 = motionEvent.getY() - pointF.y;
    float x10 = motionEvent.getX() - pointF.x;
    float f10 = this.mTouchSlop;
    if (y10 > f10 && y10 > Math.abs(x10)) {   // 垂直向下超过 touchSlop*2
        if (cachedEventDispatcher.f40408a == null) {
            cachedEventDispatcher.c(new d(this, 2));   // 开始分发
        }
        return true;
    }
    ...
}
```

**注意**：这里**没有横向位置判断**（不区分左/右/中）。左右分区是在 SystemUI 里做的。

---

## 四、候选修改方案（待评审）

### 方案 A：hook Launcher 的 `dispatchTouchEvent`，丢掉转发、自己展开通知

```java
// 伪代码
XposedHelpers.findAndHookMethod(
    "com.android.launcher3.uioverrides.touchcontrollers.StatusBarTouchController",
    lpp.classLoader, "dispatchTouchEvent", MotionEvent.class,
    new XC_MethodReplacement() {
        protected Object replaceHookedMethod(MethodHookParam param) {
            MotionEvent ev = (MotionEvent) param.args[0];
            if (ev.getActionMasked() == MotionEvent.ACTION_UP) {
                // 直接展开通知面板
                StatusBarManager sbm = ctx.getSystemService(StatusBarManager.class);
                sbm.expandNotificationsPanel();
            }
            return null;  // 不调用原方法 → 不转发给 SystemUI
        }
    });
```

- **优点**：在 Launcher 进程内，作用域已配好，改动最小
- **风险**：① `expandNotificationsPanel()` 是否真能只出通知侧未验证；② 完全丢掉原方法会破坏手势动画/上滑收起；③ 需要正确处理 ACTION_DOWN/MOVE/UP 的连续手势

### 方案 B：hook SystemUI，改分区判定

需要反编译 SystemUI（100 MB，正在后台进行），找到决定"左=通知 / 右=控制中心"的判定点，改成"任意位置都出通知"。

- **优点**：直击根因，效果最稳
- **风险**：① 需修改作用域加 `com.android.systemui`；② SystemUI 崩溃会导致状态栏消失（需救砖准备）；③ ColorOS 17 的 SystemUI 可能被混淆，定位成本高

### 方案 C：hook Launcher，转发前改写 MotionEvent 的 X 坐标

把中间下滑的 X 坐标改写成屏幕左侧（如 x=100），再让原方法转发给 SystemUI。

```java
// 在 dispatchTouchEvent 里改写 X
ev.setLocation(100f, ev.getY());   // 伪造为左侧下滑
// 然后调用原方法（不 replace，用 before hook）
```

- **优点**：不改变系统逻辑，只是"骗" SystemUI 认为是左侧下滑；回滚容易
- **风险**：① `MotionEvent.setLocation` 是 public API，可用；② 需要在 ACTION_DOWN 时也改写（SystemUI 可能记住 down 位置）；③ 可能影响多指

### 方案 D：放弃 hook，用系统原生 + 快捷方式

接受"顶部左侧下滑出通知"，用其他方式提升可达性（如手势导航的侧边滑动、或桌面图标快捷方式）。

- **优点**：零风险
- **缺点**：不满足"桌面中间下滑"的原始诉求

---

## 五、请评审的重点

1. **方案 A / B / C 哪个最可能成功**？给出理由。
2. `StatusBarManager.expandNotificationsPanel()` 在 `separate_noti_and_qs_enable=true` 时，**到底展开哪一侧**？有没有 API 能指定？
3. 是否有 **`expandNotificationPanel` / `expandQsPanel` 之外**的 API 能精确控制（如 `StatusBarManager` 的隐藏方法、或 SystemUI 的 Binder 接口）？
4. Launcher 里 `SystemUiProxy.onStatusBarTouchEvent(MotionEvent)` 的实现（`com.android.quickstep.SystemUiProxy`）走的是哪个 Binder 接口？能否在 Launcher 侧拦截并改写目标？
5. 方案 C 的 `MotionEvent.setLocation` 改写，是否会被 SystemUI 的 `onStatusBarTouchEvent` 识别为伪造（有无坐标校验）？
6. 是否还有其他更优雅的入口（例如 Launcher 的 `SlideDownTypeHelper`、`PullDownContentWithSearch` 已经实现了"下拉出搜索/内容"，能否复用它改成"下拉出通知"）？

---

## 六、附：已确认的技术事实

- `StatusBarTouchController` 构造时 `mTouchSlop = ViewConfiguration.getScaledTouchSlop() * 2`
- 仅当 Launcher 处于 `LauncherState.NORMAL` 且无 `TYPE_STATUS_BAR_SWIPE_DOWN_DISALLOW` 浮动窗口时才接管
- 下滑判定：`y10 > mTouchSlop && y10 > Math.abs(x10)`
- 松手时记录 `LAUNCHER_SWIPE_DOWN_WORKSPACE_NOTISHADE_OPEN` 事件（注意事件名里有 NOTISHADE）
- `SystemUiProxy.h()` = `isSystemUiProxyReady()`（推测，需确认）
- 设备上有官方 CLI：`/data/adb/modules/zygisk_lsposed/lspctl`，支持 `list/enable/disable/scope`
- LSPosed 数据库 schema 已完整获取（modules / modules_state / scope / module_configs / app_configs / lspd_configs）

---

# 七、补充：SystemUI 侧根因已完全定位（2026-12-06 21:35 反编译实证）

反编译 `SystemUI.apk`（100 MB → 43,812 个 java 文件）后，把调用链完整打通。

## 7.1 调用链

```
Launcher: StatusBarTouchController.dispatchTouchEvent()
   → SystemUiProxy.onStatusBarTouchEvent(motionEvent)          [Binder 跨进程]
SystemUI: LauncherProxyService.onStatusBarTouchEvent()          [第 1395 行]
   → verifyCallerAndClearCallingIdentityPostMain(...)
   → lambda$onStatusBarTouchEvent$2(MotionEvent)                [第 1033 行]
       → ShadeViewController.handleExternalTouch(motionEvent)
```

## 7.2 分区判定的精确代码（根因所在）

**文件**：`com/oplus/systemui/separate/OplusSeparateNotificationAndQSExImpl.java` 第 133-140 行

```java
public final boolean isInputOnQsArea(float f) {
    OplusPanelViewPagerController c = (OplusPanelViewPagerController) this.panelViewPagerController.get();
    boolean zIsRightArea = c.isRightArea(f);
    if (c.isQsOnLeft()) {
        return !zIsRightArea;
    }
    return zIsRightArea;
}
```

**`isRightArea` 的实现**（`OplusPanelViewPagerController.java` 第 1578-1581 行）：

```java
public final boolean isRightArea(float f) {
    CentralSurfaces centralSurfaces = this.centralSurfaces;
    return f >= (centralSurfaces != null ? centralSurfaces.getDisplayWidth() : 1080.0f) * 0.5f;
}
```

**`isQsOnLeft` 的实现**（同文件第 1570-1572 行）：

```java
public final boolean isQsOnLeft() {
    return getContext().getResources().getConfiguration().getLayoutDirection() == 1;
}
```

## 7.3 结论（数值化）

本机屏幕宽度 1256 px（实测 `wm size`）：

| 条件 | 计算 | 结果 |
| --- | --- | --- |
| `isQsOnLeft()` | 中文环境 layoutDirection = LTR = 0 | **false** |
| `isInputOnQsArea(x)` | `isQsOnLeft()==false` → 直接 `return isRightArea(x)` | — |
| `isRightArea(x)` | `x >= 1256 × 0.5 = 628` | x ≥ 628 → true |
| 桌面中间下滑 | x = 628（正好等于阈值） | **被判为右侧 → 控制中心** |

**这就是"中间下滑出控制中心"的精确原因**：中间位置 x=628 恰好落在 `>= 628` 的边界上，被判为"右侧"，走 QS 分支。

**注意**：如果把 x 稍微改成 627，就会落到左侧 → 出通知。这也意味着**方案 C（改写 X 坐标）理论上一定可行**——左边 50% 任意位置都出通知。

## 7.4 另一条判定：`canSlideHToQSOnStatusBar`

**文件**：`OplusPanelViewPagerController.java` 第 1243-1249 行

```java
public final boolean canSlideHToQSOnStatusBar(PointF pointF) {
    if (this.downExpanded != SeparateQSStatisicUtil.EXPANDED.NONE) {
        return false;
    }
    CentralSurfaces centralSurfaces = this.centralSurfaces;
    return new Rect(0, 0, displayWidth, this.statusBarHeight)
        .contains((int) pointF.x, (int) pointF.y);
}
```

**含义**：只有当 DOWN 事件的 y 坐标落在**状态栏高度内**（`statusBarHeight`，约 100-150 px）时，才允许"从状态栏区域横向/纵向滑动切换到 QS"。

这解释了为什么"顶部左侧下滑出通知、顶部中间下滑出控制中心"——两者 DOWN 点都在状态栏高度内，区别只在 x 坐标。

## 7.5 当前 hook 完全无效的原因

`BranchSearchHelper.startGlobSearch()` 是**全局搜索**入口，与状态栏下拉**毫无关系**。桌面下滑走的是 `StatusBarTouchController` → `SystemUiProxy` → `LauncherProxyService`，全程不经过 `BranchSearchHelper`。

我之前选错了 hook 点。

## 7.6 方案 C 的可行性分析（基于实证）

**做法**：在 Launcher 侧 hook `StatusBarTouchController.dispatchTouchEvent`，把 MotionEvent 的 X 坐标改写到左半区（如 x=200），再放行原方法转发给 SystemUI。

**为什么可行**：
- `isInputOnQsArea(f)` 只依赖传入的 x 值
- 没有发现任何"坐标合法性校验"（`LauncherProxyService.onStatusBarTouchEvent` 里只有 `moveShadeWindowIfNeeded` 和 `shouldIgnoreEvent`，后者判断的是"display 上有没有 notification shade"）
- 本机左侧 50%（x < 628）实测就出通知列表

**注意点**：
1. 必须**所有** ACTION_DOWN / MOVE / UP 都改写（SystemUI 可能用 DOWN 记录初始位置）
2. `MotionEvent.getX()` 是 public 方法，但直接 `setLocation()` 改的是相对坐标；若 SystemUI 用 `getRawX()`，还需改写 raw 坐标（`setLocation` 会同时改 raw，需验证）
3. 多指场景要考虑 `getX(int pointerIndex)`

**验证方法**：
```bash
adb logcat -c && adb shell am force-stop com.android.launcher
adb shell input swipe 628 100 628 1400 300
adb exec-out screencap -p > /tmp/test.png   # 看是通知还是磁贴
```

## 7.7 方案 B（hook SystemUI）的具体落点

如果要改 SystemUI，最小改动点是 `isInputOnQsArea`：

```java
// hook 这个，永远返回 false → 永远不出 QS（都出通知）
com.oplus.systemui.separate.OplusSeparateNotificationAndQSExImpl.isInputOnQsArea(float)
```

或更保守：`isRightArea(float)` 永远返回 false。

- 需在 LSPosed 作用域加 `com.android.systemui`
- SystemUI 崩溃的后果：状态栏消失、无通知、需重启（**本设备不能重启**，风险高）
- 更安全的替代：只 hook `OplusQSRootViewComponent` 的 `canSlideHToQSOnStatusBar` 字段赋值（第 477 行）

## 7.8 请 sol6.2 特别评审这两点

1. **方案 C 的 `MotionEvent` 改写**：改写 `setLocation()` 是否足够？SystemUI 的 `handleExternalTouch` 用的是 `getRawX()` 还是 `getX()`？如果是 raw，`setLocation` 能否同时改 raw？（Android 文档说 `setLocation` 只改相对坐标，raw 坐标由 `offsetLocation` 影响，需实证）

2. **方案 B 的安全边界**：本设备临时 root 不能重启，hook SystemUI 崩溃后是否有救？（例如 `am force-stop com.android.systemui` 让它自己重启，还是必须重启系统？）
