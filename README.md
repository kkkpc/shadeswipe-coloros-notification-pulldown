# ShadeSwipe — ColorOS 桌面手势

面向 ColorOS / OPPO Launcher（`com.android.launcher`）的 legacy XposedBridge / LSPosed 模块：

- 桌面空白处**下滑**：展开通知列表（不是控制中心磁贴面板）。
- 桌面空白处**上滑**：打开 HEYTAP 全局搜索（本机该手势原为 OPPO「图标下沉」）。

## 当前验证状态

- 下滑展开通知列表：已在 ColorOS 17 / Android 17 真机验证；原验收记录见 [doc/结案文档.md](doc/结案文档.md)。
- 上滑打开全局搜索：**已在 ColorOS 17 / Android 17 真机验证通过（2026-12-07）**。桌面上滑（原「图标下沉」手势）打开 HEYTAP 全局搜索，焦点 `com.heytap.quicksearchbox/.ui.activity.SearchHomeActivity`；下滑仍展开纯通知列表，焦点 `NotificationShade`。

## 设备与前提

目标设备为 OPPO PLB110 / ColorOS 17 / Android 17（SDK 37）。桌面「下拉」需设置为「通知中心和控制中心」（`SlideDownType=6`），否则通知 hook 不接管下滑手势。模块作用域只需勾选 `com.android.launcher`。

## Hook 设计

1. 下滑 hook `StatusBarTouchController.dispatchTouchEvent(MotionEvent)`，在桌面手势 ACTION_UP 调用 `StatusBarManager.expandNotificationsPanel()`。
2. 上滑 hook `IconFallenStatesTouchController.onControllerInterceptTouchEvent(MotionEvent)`，使用 after-hook：原方法返回 `true` 表示识别到「图标下沉」手势，此时反射调用 `BranchSearchHelper.startGlobSearch(Context)` 打开搜索，再调用控制器复位方法 `f(boolean)` 恢复图标位置，并把返回值改为 `false` 阻止下沉动画。
3. 搜索或复位任一环节抛异常则不改返回值，放行原图标下沉行为，保证手势始终有可预期的回退。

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
adb logcat -d -s LSPosedFramework
```

确认 LSPosed 中模块启用且作用域为 `com.android.launcher`。验收时分别从桌面上滑和下滑：上滑最终应显示 HEYTAP 搜索界面而非图标下沉；下滑应显示通知列表且不出现控制中心磁贴。前置条件是设备已开启「图标下沉」功能（否则该手势原就不会被识别，hook 也无从触发）。
