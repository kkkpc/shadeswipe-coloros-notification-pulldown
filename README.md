# ShadeSwipe · ColorOS 桌面下滑展开通知列表

一个针对 ColorOS / OPPO 桌面（`com.android.launcher`）的 LSPosed 模块实验：把桌面手势触发的「全局搜索」入口替换成展开**通知列表**（`NotificationShade`），且**不进入控制中心磁贴面板**，也不打开 HEYTAP 全局搜索（`com.heytap.quicksearchbox`）。

> 状态（2026-12-06）：**模块源码与构建链已就绪并覆盖安装到设备；但截至本记录，模块尚未被设备上的 LSPosed fork 启用（`enabled=0`），`hooked ok` 未实测出现。** 本文如实区分「已观测」与「未验证」，不宣称已完成。

---

## 1. 背景与实测发现

目标设备：OPPO PLB110 / ColorOS 17 / Android 17 (SDK 37)，非 debuggable，临时 root（KernelSU v3.3.0，**不可重启**，否则掉 root）。

| 实测项 | 值 | 方法 |
| --- | --- | --- |
| 桌面包名 | `com.android.launcher`（OplusLauncher.apk，67 MB，`/system_ext/priv-app/OplusLauncher/`） | `pm path` / APK 拉取 |
| 通知/控制中心分离模式 | `separate_noti_and_qs_enable=true` | `settings get system` |
| 顶部左侧下滑 | 纯通知列表，0 个磁贴；焦点 `NotificationShade` | adb 注入 `input swipe 120 20 120 1400 300` + `uiautomator dump` |
| 桌面顶部中间下滑 | 控制中心磁贴（WiFi / 自动旋转 / 手电筒…）；焦点 `NotificationShade` | adb 注入 `input swipe 628 100 628 1400 300` |
| 全局搜索入口 | `com.android.launcher3.allapps.branch.BranchSearchHelper.startGlobSearch(Context)` → `com.heytap.quicksearchbox/.ui.activity.SearchHomeActivity` | 反编译 OplusLauncher |
| Launcher 权限 | `android.permission.EXPAND_STATUS_BAR: granted=true` | `dumpsys package` |

**结论（已观测）**：系统原生「顶部左侧下滑」已能出纯通知列表；本模块要解决的是「桌面中间下滑也只出通知、不出控制中心」。

## 2. Hook 设计

- Hook 目标：`com.android.launcher3.allapps.branch.BranchSearchHelper.startGlobSearch(Context)`（桌面全局搜索入口）。
- 替换动作：反射调用 `android.app.StatusBarManager.expandNotificationsPanel()`（`Context.getSystemService("statusbar")`）。
- 日志 tag：`ShadeSwipe`，成功挂接输出 `ShadeSwipe: hooked ok`，展开输出 `ShadeSwipe: expanded`，失败输出 `ShadeSwipe: hook failed ...`。
- 作用域：仅 `com.android.launcher`（不需要 hook 系统框架；展开通知通过 Binder 跨进程调用 SystemUI）。
- API 级别：legacy XposedBridge（`IXposedHookLoadPackage` + `XC_MethodReplacement`），`xposedminversion=53`。

### 为什么不用 libxposed API 102

早期版本用 libxposed API 102（`XposedModule` / `intercept(Chain)`）构建，manifest 却标 `xposedminversion=100`，机主反馈「Xposed 100 API 无法使用」。日志侧对照：设备上工作正常的第三方模块（`com.jiguro.bettervia`，`enabled=1`）走 legacy XposedBridge 路径，因此改用 legacy 写法重建，并把 `xposedminversion` 降到 53。编译期 stub 仅用于 javac，**不打进 dex**（已用 `dexdump` 确认 dex 内只有 `MainHook` 与 `MainHook$ShadeReplacement` 两个类）。

### D8 构建坑（已解决）

匿名内部类让 build-tools r34 的 d8 报 `NullPointerException: Cannot invoke "String.length()" because "<parameter1>" is null`。解决：把匿名 `XC_MethodReplacement` 改成命名静态内部类 `MainHook.ShadeReplacement`。

## 3. 当前卡点（进行中，未验证）

设备上的 LSPosed 管理器是 fork：`me.aether.lsposed` 1.0.8，只有 1 个 MainActivity，界面为内置 HOOKS 分类页（mBack / 状态栏 / 通知中心…），**没有标准「模块管理 + 作用域勾选」UI**。因此：

- `dev.benm1.shadeswipe` 的 `dumpsys package` 状态为 `enabled=0 / notLaunched=true`；
- 杀桌面后 `logcat -d | grep ShadeSwipe` 为 0 条；
- 对照 `com.jiguro.bettervia` 为 `enabled=1` 且 `LSPosedFramework` tag 日志正常 → 框架本身注入第三方模块没问题，卡在「启用记录」。

两条启用路径（详见同目录计划报告 `shadeswipe-enable-plan-2026-12-06.html`，未随本仓库发布）：

1. **路 A（推荐，可逆）**：反编译 fork APK 判断上游版本（fork APK 已加固，静态判断未成功）→ 安装与之匹配的标准 LSPosed 管理器 → 验证能刷出 ShadeSwipe → 启用并勾作用域 `com.android.launcher` → 杀桌面验证。失败即卸载管理员还原。
2. **路 B（兜底）**：经 KernelSU 终端（adb 无 su、`adb root` 被 production build 拒绝）定位 lspd 数据库 → 备份 → 对照 BetterVia 的 `enabled=1` 记录作模板 → 改写 ShadeSwipe `enabled=1` + scope `com.android.launcher` → 结束 lspd 进程重载 → 读回校验。**全程不重启、不刷写分区。**

`adb` 侧硬约束（实测）：`adb shell` 无 `su`；`adb root` 返回 `adbd cannot run as root in production builds`；目标仓库设备 serial `S8TOJJ65GYWKLZMF` 曾断连过一次，每步前需 `adb devices` 确认。

## 4. 构建（自行生成 keystore）

本仓库**不含签名密钥**。构建前先生成自己的 keystore（示例，密码请自行替换，不要提交任何真实密钥）：

```bash
keytool -genkeypair -keystore sw.jks -storepass <你的密码> -keypass <你的密码> \
  -alias shadeswipe -dname 'CN=ShadeSwipe, O=Local, C=US' \
  -keyalg RSA -keysize 2048 -validity 10000
```

构建依赖（本机实测路径，按需调整）：JDK（javac/keytool）、Android build-tools（aapt2 / d8 / zipalign / apksigner / dexdump）、`android.jar`。`build.sh` 把这些路径参数化：

```bash
JAVA_HOME=/path/to/jdk \
ANDROID_JAR=/path/to/android.jar \
BUILD_TOOLS=/path/to/android-14 \
KEYSTORE=/path/to/sw.jks \
STOREPASS=<你的密码> \
./build.sh
```

脚本流程：`javac`（源码 + stub）→ `d8`（只输入 `MainHook` 两个 class，stub 不打进 dex）→ `aapt2 link`（manifest + `assets/xposed_init`）→ `zip` 合入 `classes.dex` → `zipalign` → `apksigner sign`。

## 5. 安装与使用

```bash
adb install -r build/shadeswipe.apk
adb shell am force-stop com.android.launcher    # 不重启
adb logcat -d | grep ShadeSwipe                  # 期望 hooked ok
```

在 LSPosed（或 fork 的管理器）中启用模块并勾作用域 `com.android.launcher`；杀桌面后验证。成功标志：桌面中间下滑出通知列表（0 磁贴）、焦点 `NotificationShade`、无 `quicksearchbox`。

## 6. 未验证 / 风险

- 模块启用尚未成功（`enabled=0`），`hooked ok` 未实测出现。
- `expandNotificationsPanel` 属隐藏 API（`StatusBarManager`），Android 17 上是否被隐藏 API 限制拦截未验证。
- 若 `hooked ok` 但手势无效，需回到反编译产物核对 `BranchSearchHelper.startGlobSearch` 的签名（可能随固件变化）。
- 原生顶部左侧下滑已出纯通知列表；本模块仅为「桌面中间下滑也出通知」的实验方案。
- 上游 robots.txt 声明 `ai-input=yes, ai-train=no`；本项目仅用于阅读、摘要与个人设备实验，不用于训练或批量转载。
