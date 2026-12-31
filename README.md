# ShadeSwipe — ColorOS 桌面手势

面向 ColorOS / OPPO Launcher（`com.android.launcher`）的 legacy XposedBridge / LSPosed 模块：

- 桌面空白处**下滑**：展开通知列表（不是控制中心磁贴面板）。
- 桌面空白处**单指上滑**：打开 HEYTAP 全局搜索（v1，已真机验证）。
- 桌面空白处**双指上滑**：打开 HEYTAP 全局搜索（第二版新增，与单指互为双保险）。

> 加双指的原因：单指上滑触发不够丝滑，故增加双指上滑做双保险；两种上滑都开搜索。
>
> **2026-12-31 变更（方案 A）**：下滑手势不再由模块接管——模块已移除下滑 hook（不再调用 `expandNotificationsPanel()`，也不再阻断原转发），下滑完全交给 Launcher → SystemUI 原生转发链。原因：v2 在 ACTION_UP 阻断原转发导致 SystemUI 收不到配对 UP，展开卡顿（排查记录见 [doc/排查-下滑卡顿-2026-12-20.md](doc/排查-下滑卡顿-2026-12-20.md)）。下滑为通知列表还是控制中心，取决于系统原生分区行为（`x < 628` 通知列表，`x >= 628` 控制中心）。

## 当前验证状态

- 下滑展开通知列表：v1 已在 ColorOS 17 / Android 17 真机验证（原验收记录见 [doc/结案文档.md](doc/结案文档.md)）；v2 引入卡顿，方案 A 已移除下滑 hook，**待真机验证**（当前 OPPO 真机未连接）。
- 单指上滑打开全局搜索：2026-12-07 真机验证通过（v1）。
- 双指上滑打开全局搜索：2026-12-12 真机验证通过。同一轮验收还覆盖了两条误触负控（上滑后横移、上滑后捏合）与三指上滑，均不触发；负控有判别力——把容差临时放大到失效的变异版会真的误开搜索。

## 设备与前提

目标设备为 OPPO PLB110 / ColorOS 17 / Android 17（SDK 37）。桌面「下拉」需设置为「通知中心和控制中心」（`SlideDownType=6`），否则通知 hook 不接管下滑手势。模块作用域只需勾选 `com.android.launcher`。第二版双指搜索不依赖「图标下沉」开关。

## Hook 设计

1. 下滑：**无 hook**。由 Launcher 原生 `StatusBarTouchController.dispatchTouchEvent` → `SystemUiProxy.onStatusBarTouchEvent` → SystemUI `LauncherProxyService` → `ShadeViewController.handleExternalTouch` 处理。
2. 单指上滑 hook（v1）`IconFallenStatesTouchController.onControllerInterceptTouchEvent(MotionEvent)` 的 after-hook：原方法返回 `true`（识别到图标下沉）时调 `BranchSearchHelper.startGlobSearch(Context)`，再复位图标并改返回 `false`。
3. 双指上滑 hook（v2）`Launcher.dispatchTouchEvent(MotionEvent)` 的 before-hook，自行维护状态机：`ACTION_DOWN` 记起点 → `ACTION_POINTER_DOWN` 要求**恰好两指**并记录两指基线坐标与间距 → `ACTION_MOVE` 判定两指均向上且中心位移超阈值（屏高约 6%，保底 90px）→ `ACTION_POINTER_UP`/`ACTION_UP` 调搜索，`triggered` 防重复，抬指即终结本次手势。MOVE 期间全程校验：水平漂移超过竖向阈值、两指竖向位移严重不一致、指间距变化超过竖向阈值的一半，或指针数不等于 2，都会**立即作废本次手势**（撤销已置位的有效标记），因此「先上滑再横移/捏合」不会误开搜索；`ACTION_POINTER_DOWN` 时若已超过两指（三指以上）同样直接作废。
4. 为何双指要独立 hook：DEX 反编译确认图标下沉控制器在 `getPointerCount() >= 2` 时直接返回 false（拒绝多指），故单指 hook 对双指无效，需另起 hook 点。
5. 两种上滑互为双保险，都打开搜索；搜索异常只记日志，不阻断原触摸分发。

## 构建

仓库不包含签名密钥。需要 JDK、Android build-tools（`aapt2`、`d8`、`zipalign`、`apksigner`）和 Android `android.jar`。构建脚本通过环境变量取得路径和密码，不把凭证写入仓库：

```bash
JAVA_HOME=/path/to/jdk \
ANDROID_JAR=/path/to/android.jar \
BUILD_TOOLS=/path/to/android-build-tools \
KEYSTORE=/path/to/your-keystore.jks \
ALIAS=sw \
STOREPASS='<由操作者提供>' \
./build.sh
```

脚本依次编译 stub/模块源码、将模块 class 转为 DEX（stub 不打入 APK）、打包 Manifest 与 assets、对齐并签名。若 keystore 有单独 key password，可另设 `KEYPASS`；请勿把实际密码放进 shell 历史、脚本或提交。

## 安装与验证

```bash
adb install -r build/shadeswipe.apk
adb shell am force-stop com.android.launcher
adb shell 'ls -t /data/adb/lspd/log/modules_*.log | head -1'
```

模块日志写在设备上的 `/data/adb/lspd/log/modules_<时间>.log`，不在 `logcat` 里；安装成功后应有两条 `钩子已安装` 记录（单指 `IconFallenStatesTouchController.onControllerInterceptTouchEvent`、双指 `com.android.launcher.Launcher.dispatchTouchEvent`）。

确认 LSPosed 中模块启用且作用域为 `com.android.launcher`。验收：单指上滑与双指上滑都显示 HEYTAP 搜索界面；下滑显示通知列表且不出现控制中心磁贴；双指横向/捏合/三指上滑不误触。

`adb shell input swipe` 只支持单指，双指需用 `sendevent` 向触摸设备注入 Protocol B 事件流。**关键坑**：`BTN_TOUCH` 是 `EV_KEY(1)` 不是 `EV_ABS(3)`，写成 `3 330 1` 会被内核静默丢弃，于是 `getevent` 里看不到它、InputReader 不产生任何 MotionEvent，表现为「脚本没报错但手势完全没反应」。可用 `adb shell dumpsys input | grep RecentQueue` 核对事件是否真的被分发（应出现 `deviceId=<触摸设备>` 且 `pointers` 为多指）。
