#!/usr/bin/env bash
# Build the Stardust module without Gradle (javac + d8 + aapt2 + apksigner). No network needed.
# 不用 Gradle、不用联网，直接用 SDK 里的工具打包。
#
#   bash build.sh            build out/stardust-<version>.apk          只打包
#   bash build.sh check      compile only                             只查编译
#   bash build.sh install    build, install over adb (root if available), restart WeChat
#                         打包、装到已连接的手机、重启微信
#
# Needs: JDK 17+, Android SDK with one build-tools version and one platform (android-33 or newer).
# 需要：JDK 17 以上；安卓 SDK（任意一版 build-tools，android-33 或更新的 platform）。
#
# Environment overrides / 可用环境变量覆盖：
#   ANDROID_SDK_ROOT (or ANDROID_HOME), JAVA_HOME,
#   STARDUST_BUILD_TOOLS (e.g. 36.0.0), STARDUST_PLATFORM (e.g. android-36),
#   STARDUST_KEYSTORE, STARDUST_KEYSTORE_PASS, STARDUST_KEY_ALIAS
set -euo pipefail
cd "$(dirname "$0")"

VERSION_CODE=4
VERSION_NAME=0.1.3

SDK="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-}}"
if [ -z "$SDK" ]; then
  for d in "$HOME/Library/Android/sdk" "$HOME/Android/Sdk" /opt/homebrew/share/android-commandlinetools /usr/local/share/android-commandlinetools; do
    [ -d "$d/build-tools" ] && SDK="$d" && break
  done
fi
[ -n "$SDK" ] && [ -d "$SDK/build-tools" ] || { echo "Android SDK not found. Set ANDROID_SDK_ROOT. / 找不到安卓 SDK，请设置 ANDROID_SDK_ROOT。" >&2; exit 1; }
BT="$SDK/build-tools/${STARDUST_BUILD_TOOLS:-$(ls "$SDK/build-tools" | sort -V | tail -1)}"
PLAT="$SDK/platforms/${STARDUST_PLATFORM:-$(ls "$SDK/platforms" | sort -V | tail -1)}/android.jar"
[ -x "$BT/d8" ] && [ -f "$PLAT" ] || { echo "build-tools or platform missing under $SDK / SDK 里缺 build-tools 或 platform" >&2; exit 1; }

if [ -z "${JAVA_HOME:-}" ] && [ -x /usr/libexec/java_home ]; then
  JAVA_HOME="$(/usr/libexec/java_home -v 17+ 2>/dev/null || true)"
fi
if [ -n "${JAVA_HOME:-}" ]; then JAVAC="$JAVA_HOME/bin/javac"; JAR="$JAVA_HOME/bin/jar"; KEYTOOL="$JAVA_HOME/bin/keytool"; export JAVA_HOME
else JAVAC=javac; JAR=jar; KEYTOOL=keytool; fi

B=build
rm -rf "$B"
mkdir -p "$B/stubs" "$B/classes" "$B/dex" out

# The Xposed API here is a set of signature-only stubs: compiled against, never packaged.
# stubs/ 里是 Xposed 接口的空壳，只用来过编译，不打进安装包。
find stubs -name '*.java' > "$B/stubs.txt"
"$JAVAC" -source 17 -target 17 -encoding UTF-8 -Xlint:-options -classpath "$PLAT" -d "$B/stubs" @"$B/stubs.txt"

find src engine -name '*.java' > "$B/sources.txt"
"$JAVAC" -source 17 -target 17 -encoding UTF-8 -Xlint:-options -nowarn -classpath "$PLAT:$B/stubs" -d "$B/classes" @"$B/sources.txt"
echo "javac done"
[ "${1:-}" = "check" ] && exit 0

"$BT/aapt2" compile --dir res -o "$B/res.zip"
"$BT/aapt2" link -o "$B/base.apk" -I "$PLAT" --manifest AndroidManifest.xml \
  --min-sdk-version 33 --target-sdk-version 36 \
  --version-code $VERSION_CODE --version-name $VERSION_NAME -A assets "$B/res.zip"
"$JAR" cf "$B/classes.jar" -C "$B/classes" .
"$BT/d8" --release --lib "$PLAT" --classpath "$B/stubs" --min-api 33 --output "$B/dex" "$B/classes.jar"
( cd "$B/dex" && zip -q -j ../base.apk classes.dex )
"$BT/zipalign" -f -P 16 4 "$B/base.apk" "$B/aligned.apk"

# Signing: your own keystore if given, otherwise the standard Android debug key (created if absent).
# 签名：给了自己的密钥库就用它，否则用安卓标准的调试密钥（没有就现建一个）。
KS="${STARDUST_KEYSTORE:-$HOME/.android/debug.keystore}"
KS_PASS="${STARDUST_KEYSTORE_PASS:-android}"
KS_ALIAS="${STARDUST_KEY_ALIAS:-androiddebugkey}"
if [ ! -f "$KS" ]; then
  mkdir -p "$(dirname "$KS")"
  "$KEYTOOL" -genkeypair -keystore "$KS" -storepass "$KS_PASS" -keypass "$KS_PASS" -alias "$KS_ALIAS" \
    -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Android Debug,O=Android,C=US" >/dev/null 2>&1
fi
APK="out/stardust-$VERSION_NAME.apk"
"$BT/apksigner" sign --ks "$KS" --ks-pass "pass:$KS_PASS" --key-pass "pass:$KS_PASS" --ks-key-alias "$KS_ALIAS" --out "$APK" "$B/aligned.apk"
rm -f "$APK.idsig"
echo "OK  $APK ($(du -h "$APK" | cut -f1 | tr -d ' '))"

if [ "${1:-}" = "install" ]; then
  adb install -r "$APK" || { adb push "$APK" /data/local/tmp/stardust.apk >/dev/null && adb shell "su -c 'pm install -r -t /data/local/tmp/stardust.apk'" && adb shell rm -f /data/local/tmp/stardust.apk; }
  # The module manager needs a few seconds to notice the new APK; restarting WeChat too early loads the old one.
  # 模块管理器要过几秒才认到新安装包，马上重启微信的话跑的还是旧版。
  sleep 5
  adb shell am force-stop com.tencent.mm
  adb shell monkey -p com.tencent.mm -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1 || true
  echo "installed, WeChat restarted / 已安装，微信已重启"
fi
