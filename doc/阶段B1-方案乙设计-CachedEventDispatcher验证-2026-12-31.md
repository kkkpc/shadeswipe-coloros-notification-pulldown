# ShadeSwipe V2 阶段 B1 设计（方案乙）：事件接管 + CachedEventDispatcher 实测

- 日期：2026-12-31
- 性质：**只读验证 + B1 设计提案（待批准后才改逻辑）**；本轮只加了临时诊断日志，已撤回并入档
- 设备：OPPO PLB110 / ColorOS 17 / Android 17，ADB `S8TOJJ65GYWKLZMF`，1256×2760，120Hz
- 仓库 HEAD：`43dc755`（阶段 A 报告）；本轮结束后源码树干净

---

## 0. 结论先行

1. **`CachedEventDispatcher` 会重放缓存的 DOWN/MOVE 到 `dispatchTouchEvent`——已在真机实测确认。**
2. **DOWN 确实经过 `StatusBarTouchController.dispatchTouchEvent` 的 hook**（action=0 出现在日志第一条）。
3. 因此 **方案乙可行**：可以在 `dispatchTouchEvent` 的 `beforeHookedMethod` 里，于 DOWN 阶段就阻断本次手势传往 SystemUI。
4. 实测的一次下滑事件序列：**1 个 DOWN + 13 个 MOVE + 1 个 UP**，全部经过 hook，按真实节奏（约 50–70ms 一个 MOVE）。
5. 设备已恢复原版（v1）实现，功能正常（下滑展开通知列表确认）。

---

## 1. 反编译证据：重放机制

### 1.1 重放的触发点（`OplusStatusBarTouchController.onControllerInterceptTouchEvent`）

```java
// l3/OplusStatusBarTouchController.java :109-137
CachedEventDispatcher cachedEventDispatcher = this.mEventDispatcher;
cachedEventDispatcher.a(motionEvent);            // ← 把每个事件缓存进队列
if (actionMasked == 2) {
    ...
    if (y10 > f10 && y10 > Math.abs(x10)) {       // ← 判定为下滑（dy > touchSlop && dy > |dx|）
        if (cachedEventDispatcher.f40408a == null) {
            quickstepLauncher.cancelOneShotIfActive();
            cachedEventDispatcher.c(new Consumer() {   // ← 注册 consumer
                @Override public void accept(Object obj) {
                    this.f40213a.dispatchTouchEvent((MotionEvent) obj);   // ← 重放目标
                }
            });
        }
        return true;                                  // ← 被 BaseDragLayer 选为 active controller
    }
    ...
}
```

### 1.2 `CachedEventDispatcher` 的语义（`la/CachedEventDispatcher.java`）

```java
public final void a(MotionEvent ev) {          // 缓存
    if (f40408a != null) { f40408a.accept(ev); return; }   // 已有 consumer → 直接实时转发
    // 否则 clone 进 ArrayList（f40409b）等待重放
}
public final void c(Consumer<MotionEvent> consumer) {      // 注册 consumer
    this.f40408a = consumer;
    for (int i = 0; i < f40409b.size(); i++) {             // ← 逐个重放缓存的 DOWN/MOVE
        f40408a.accept(f40409b.get(i));
    }
    f40409b = null;
}
public final void b() { /* 释放缓存的 MotionEvent（recycle） */ }
```

**要点**：
- `c(consumer)` 会在**被调用时**把缓存里所有事件（包括 **ACTION_DOWN**）**逐个重放**给 consumer；
- consumer 调的是 `this.dispatchTouchEvent((MotionEvent) obj)`（`l3.OplusStatusBarTouchController:132`）或父类版本 `StatusBarTouchController.dispatchTouchEvent`（`com/android/launcher3/util/d.java:62`）；
- 之后进来的新 MOVE 走 `a(ev)` 的 `f40408a != null` 分支，**实时**转发给 consumer。

### 1.3 结论：`dispatchTouchEvent` 在 DOWN 阶段就会被调用（且会被调用多次）

重放时缓存的 DOWN + 已发生的 MOVE 会被**连续**调用 `dispatchTouchEvent`，随后每个新 MOVE 实时调用，最后 UP。这意味着：

- 在 `StatusBarTouchController.dispatchTouchEvent` 的 `beforeHookedMethod` 里，**可以**看到整个手势（从 DOWN 到 UP）；
- 阻断 SystemUI 的时机可以是 DOWN（`ACTION_DOWN` 处 `setResult(null)`）。

---

## 2. 真机实测（本轮）

### 2.1 做法

在 `DispatchHook.beforeHookedMethod` 最前面加一条临时日志（不改任何逻辑）：

```java
XposedBridge.log(TAG + ": B1-DIAG dispatchTouchEvent action=" + ev.getActionMasked()
        + " x=" + ev.getX() + " y=" + ev.getY()
        + " t=" + System.nanoTime() / 1000000L
        + " pointers=" + ev.getPointerCount());
```

构建（临时 APK sha `74cb9446…dfde34d`）→ 安装 → 更新 LSPosed `apk_path` → `am force-stop com.android.launcher` + HOME → 注入一次标准下滑（`sw2.sh 300 1900 300 2450 14 12`）。

### 2.2 结果（真机日志摘录）

```
B1-DIAG dispatchTouchEvent action=0 x=299.98535 y=1899.957 t=7980030 pointers=1
B1-DIAG dispatchTouchEvent action=2 x=299.98535 y=1978.5176 t=7980034 pointers=1
B1-DIAG dispatchTouchEvent action=2 x=299.98535 y=2017.7666 t=7980089 pointers=1
...（共 13 个 action=2）...
B1-DIAG dispatchTouchEvent action=1 x=282.7207 y=2506.2578 t=7980795 pointers=1
```

统计：**action=0 ×1、action=2 ×13、action=1 ×1**。
时间间隔：DOWN→首个 MOVE 仅 **+4ms**，之后 MOVE 间隔约 50–74ms（与注入脚本每步延迟 12ms + 重放/调度叠加吻合）。

**这证明了**：
1. `ACTION_DOWN` 确实进入 `dispatchTouchEvent`（hook 能看见 action=0）；
2. 重放（DOWN + 已缓存 MOVE）确实发生（DOWN 与第一个 MOVE 间隔 4ms）；
3. 后续 MOVE 实时到达 hook；UP 也在 hook 里。

---

## 3. 阶段 B1 设计方案（待批准后方可改逻辑）

### 3.1 目标（本次 B1 范围）

**Launcher 侧事件接管**：从 `ACTION_DOWN` 起就阻断手势传往 SystemUI（不调 `onStatusBarTouchEvent`），在确认「单指 + 向下 + 达到阈值」时**立即**调 `expandNotificationsPanel()`（B1 先用现有 API，接受其自带展开过渡动画；B2 再单独评估 SystemUI 无动画）。

### 3.2 接管点：`StatusBarTouchController.dispatchTouchEvent` 的 `beforeHookedMethod`

按裁决选择方案乙：**不改 `BaseDragLayer` / Controller 仲裁**。

```
beforeHookedMethod(param):
  ev = param.args[0]; if null return
  action = ev.getActionMasked()
  if action == ACTION_DOWN:
      beginGesture(ev)      // 记录 downX/downY、reset triggered
      // ★ 在 DOWN 阶段就 setResult(null)，避免 onStatusBarTouchEvent 转发给 SystemUI
      if (shouldTakeOver(ev)) param.setResult(null)
      return
  if action == ACTION_MOVE:
      if (!tracking) return
      updateGesture(ev)
      // 单指 + 向下 + dy>阈值 → triggered=true; 调 expandNotificationsPanel()
      if (reachedThreshold(ev) && !triggered) { triggered = true; expandNotifications(ctx) }
      param.setResult(null)   // 余下事件全部阻断
      return
  if action == ACTION_UP || ACTION_CANCEL:
      if (tracking) { cleanup(); param.setResult(null) }
      return
```

**`shouldTakeOver(ev)` 的判定**（关键，避免影响桌面操作）：
- 只在「单指」「在桌面空白区域」时接管；
- 依据：`ev.getPointerCount()==1`、且起点的 `canInterceptTouch` 语义已由原生 controller 判定（因为 `dispatchTouchEvent` 本来就是 onControllerInterceptTouchEvent 判出来的），所以这里**基本可以无条件接管**——但要测试桌面图标/长按/拖动是否仍正常工作。

### 3.3 状态机（独立、与上滑 hook 无关）

```
S0 IDLE
  DOWN(single)  → 记 downX,downY；→ S1 TRACK；同时 setResult(null)（DOWN 不给 SystemUI）
S1 TRACK
  MOVE:
    dy = downY - ev.getY()（向下为正）
    dx = |ev.getX() - downX|
    若 dy >= T && dy > dx  → 触发 expandNotificationsPanel()（仅一次）→ S2 DONE
    若 |dx| > horizontalTolerance → S0（放弃，且本次手势后续不再接管）
    若 dy < 0（向上）→ 放弃（交给上滑 hook 的原逻辑）
    否则 → 保持 S1，但 **不调 expand**（继续吞掉事件）
  POINTER_DOWN（多指）→ 放弃 → S0
  UP/CANCEL → cleanup → S0
S2 DONE
  后续 MOVE/UP 全部吞掉（setResult(null)），不再触发
```

### 3.4 阈值 T（可配置）

- 候选：`T = 0.06 * screenHeight`（≈166px）——与 `TwoFingerSwipeHook` 的 `THRESHOLD_RATIO=0.06f` 一致；或更小（例如 0.04×2760≈110px）以更快触发。
- **按裁决：先做成可配置参数、真机实验确定**，不盲取 166px。
- 建议先实测 100 / 120 / 166 三档，看「误触率」与「响应时延」。

### 3.5 触发时机

**不等 ACTION_UP**：在 MOVE 判定达到阈值的那一刻立即 `expandNotificationsPanel()`。
触发后该手势剩余事件（MOVE/UP）继续 `setResult(null)` 吞掉，不再转发 SystemUI、不再重复触发（`triggered` 防重）。

### 3.6 保留项（不得回归）

- `ACTION_CANCEL` 清理
- 多指取消（`ACTION_POINTER_DOWN` 出现即放弃本次下滑）
- 上滑放行（dy<0 或 上滑方向 → 不接管，交给 `IconFallenHook` / `TwoFingerSwipeHook`）
- 水平移动负控（|dx| 超过容差即放弃）
- 防重复触发（`triggered`）
- **不动** 上滑两个 hook（`IconFallenHook`、`TwoFingerSwipeHook`）

---

## 4. 关键风险与待验证点（B1 实施前/中）

1. **DOWN 就 `setResult(null)` 是否影响桌面操作**：
   - `dispatchTouchEvent` 被跳过 → `StatusBarTouchController` 的 `mSystemUiProxy.onStatusBarTouchEvent` 不会被调用（SystemUI 收不到任何东西）；
   - 但 `BaseDragLayer` 的 `mActiveController` 是 `OplusStatusBarTouchController`（`onControllerInterceptTouchEvent` 已返回 true），它会继续走 `onControllerTouchEvent` → `mEventDispatcher.a(ev)` → `f40408a.accept(ev)` → 我们 hook 的 `dispatchTouchEvent` → 又被我们吞掉。
   - **必须实测**：此时桌面图标点击/长按/拖动是否仍正常（因为 `findControllerToHandleTouch` 选中的是这个 controller，而不是 workspace 的 DragController）。
2. **`setResult(null)` 在 DOWN 阶段跳过的副作用**：跳过 `dispatchTouchEvent` 里的 `if (action==0) LauncherBooster.a().m(...)`。
3. **`canInterceptTouch` 的 x 限制**：`OplusStatusBarTouchController` 在右侧（x≥628）时因为 `SlideDownType`/QS 逻辑差异，`onControllerInterceptTouchEvent` 是否仍会选中它并通过 `dispatchTouchEvent`？需要实测 x=1000 的日志（本轮只测了 x=300）。
4. **DOWN 阶段 timing**：DOWN 是被重放出来的（不是实时），重放时 `expandNotifications` 若在 DOWN 就调会过早；按设计只在「达到阈值」的 MOVE 时才调，重放期不会触发（因为重放时 downY 可能已经是 0 值？需要核对缓存的 MotionEvent 是否含真实坐标）。
5. **单指→多指的 mid-gesture 切换**：需要确保 `POINTER_DOWN` 能取消本次接管。
6. **`_intercept` 之后 UP 是否还会到达 `dispatchTouchEvent`**：实测序列显示 UP 会到达（action=1 在日志最后），可以清理状态。

---

## 5. 附：本轮记录指纹

| 项 | 值 |
|---|---|
| 诊断版 APK sha256 | `74cb9446c118404e7dd289be04ea9a8b6d66aaecf405deed9c61dd207dfde34d` |
| 恢复版 APK sha256 | `7ada6b1dfbbbfa3427ded7575cca396c449f6d2e6131044ae46eeef1e295fd5e`（设备已装） |
| 诊断日志位置 | `/data/adb/lspd/log/modules_*.log` 中 `B1-DIAG` 行 |
| 诊断日志条数（本轮一次下滑） | DOWN 1 + MOVE 13 + UP 1 = 15 |
| 仓库 HEAD | `43dc755`（B1 文档提交后为 `43dc755` 之后） |
| 源码改动 | 无（诊断补丁已撤回） |
| 上滑 hook | 未改动；桌面 pid 14570，三条 hook 日志正常 |

---

## 6. 待架构师确认后才能进入"实施"

- [ ] 批准 B1 方案（本节 §3）
- [ ] 阈值 T 取哪个初值（建议先 120px，可配置）
- [ ] 是否同意「B1 先用 `expandNotificationsPanel()`（带过渡动画）只验证事件链」——零动画为 B2
- [ ] x=1000 等右侧位置是否也要在 B1 一起测（建议是，先确认原生 controller 在那里是否也选中 `OplusStatusBarTouchController`）
- [ ] 是否需要在 B1 前再补一次「x=1000 的 DIAG 日志」以确认右侧事件也进 hook
