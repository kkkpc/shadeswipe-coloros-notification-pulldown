#!/usr/bin/env bash
# 构建 ShadeSwipe legacy XposedBridge 模块。
# 参数（全部可通过环境变量覆盖）：
#   JAVA_HOME, ANDROID_JAR, BUILD_TOOLS, KEYSTORE, STOREPASS, KEYPASS, ALIAS
# 注意：本脚本不内置任何密钥或密码；真实值只从环境变量读取。
set -euo pipefail

root="$(cd "$(dirname "$0")" && pwd)"
JAVA_HOME="${JAVA_HOME:?请设置 JAVA_HOME（含 javac/keytool 的 JDK）}"
ANDROID_JAR="${ANDROID_JAR:?请设置 ANDROID_JAR（android.jar 路径）}"
BUILD_TOOLS="${BUILD_TOOLS:?请设置 BUILD_TOOLS（含 aapt2/d8/zipalign/apksigner 的目录）}"
KEYSTORE="${KEYSTORE:?请设置 KEYSTORE（你自己的 jks 路径，勿提交）}"
STOREPASS="${STOREPASS:?请设置 STOREPASS（keystore 密码，勿写入文件）}"
KEYPASS="${KEYPASS:-$STOREPASS}"
export STOREPASS KEYPASS
ALIAS="${ALIAS:-shadeswipe}"

export PATH="$JAVA_HOME/bin:$PATH"
javac_bin="$JAVA_HOME/bin/javac"
keytool_bin="$JAVA_HOME/bin/keytool"
aapt2="$BUILD_TOOLS/aapt2"
d8="$BUILD_TOOLS/d8"
zipalign="$BUILD_TOOLS/zipalign"
apksigner="$BUILD_TOOLS/apksigner"

for tool in "$javac_bin" "$keytool_bin" "$aapt2" "$d8" "$zipalign" "$apksigner"; do
    [[ -x "$tool" ]] || { echo "Missing tool: $tool" >&2; exit 1; }
done
[[ -f "$ANDROID_JAR" ]] || { echo "Missing android.jar: $ANDROID_JAR" >&2; exit 1; }
[[ -f "$KEYSTORE" ]] || { echo "Missing keystore: $KEYSTORE" >&2; exit 1; }

build="$root/build"
rm -rf "$build/classes" "$build/stubclasses" "$build/classes.dex"
mkdir -p "$build/classes" "$build/stubclasses"

# 1) 编译 stub（仅编译期，不进 dex）
"$javac_bin" --release 11 -d "$build/stubclasses" $(find "$root/stub" -name '*.java')

# 2) 编译主源码
"$javac_bin" --release 11 -encoding UTF-8 \
    -classpath "$ANDROID_JAR:$build/stubclasses" \
    -d "$build/classes" \
    $(find "$root/src" -name '*.java')

# 3) d8 转 dex：只输入模块源码 class，避免 stub 进 dex 触发 d8 内部错误
"$d8" --release --lib "$ANDROID_JAR" --min-api 29 --output "$build" \
    "$build/classes/dev/benm1/shadeswipe/MainHook.class" \
    "$build/classes/dev/benm1/shadeswipe/MainHook\$DispatchHook.class" \
    "$build/classes/dev/benm1/shadeswipe/MainHook\$IconFallenHook.class" \
    "$build/classes/dev/benm1/shadeswipe/MainHook\$TwoFingerSwipeHook.class"

# 4) 打包资源 + manifest
"$aapt2" link -I "$ANDROID_JAR" --manifest "$root/AndroidManifest.xml" \
    -A "$root/assets" -o "$build/base-unsigned.apk"

# 5) 合入 classes.dex
cp "$build/base-unsigned.apk" "$build/withdex.apk"
(cd "$build" && zip -q -j withdex.apk classes.dex)

# 6) 对齐 + 签名
"$zipalign" -f 4 "$build/withdex.apk" "$build/aligned.apk"
"$apksigner" sign --ks "$KEYSTORE" --ks-key-alias "$ALIAS" \
    --ks-pass env:STOREPASS --key-pass env:KEYPASS \
    --out "$build/shadeswipe.apk" "$build/aligned.apk"
"$apksigner" verify "$build/shadeswipe.apk"

echo "OK: $build/shadeswipe.apk"
