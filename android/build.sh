#!/usr/bin/env bash
# Builds a tiny APK using only the Android SDK (no Gradle). Output: build/VantaDNS.apk
# CI (ubuntu-latest) needs: SDK build-tools 35.0.0, android-35 platform, NDK, Python 3,
# actions/checkout with submodules: recursive, and ANDROID_HOME set (LOCALAPPDATA is Windows-only).
set -euo pipefail
cd "$(dirname "$0")"
SDK="${ANDROID_HOME:-$LOCALAPPDATA/Android/Sdk}"
BT="$SDK/build-tools/35.0.0"
JAR="$SDK/platforms/android-35/android.jar"
EXE=""; [[ -f "$BT/aapt2.exe" ]] && EXE=".exe"
BAT=""; [[ -f "$BT/d8.bat" ]] && BAT=".bat"

rm -rf build && mkdir -p build/classes build/dex build/gen/com/vantadns/app

UPDATER="${UPDATER:-1}"
if [[ "$UPDATER" == "0" ]]; then
  UPDATER_BOOL=false
  grep -v 'REQUEST_INSTALL_PACKAGES' AndroidManifest.xml | grep -v 'InstallReceiver' > build/AndroidManifest.xml
else
  UPDATER_BOOL=true
  cp AndroidManifest.xml build/AndroidManifest.xml
fi
cat > build/gen/com/vantadns/app/BuildFlags.java <<EOF
package com.vantadns.app;
final class BuildFlags {
    static final boolean UPDATER_ENABLED = $UPDATER_BOOL;
}
EOF

# Native tunnel for Ad-Strict mode (hev-socks5-tunnel, git submodule). Rebuilt only when missing.
NDK="${ANDROID_NDK_HOME:-$(ls -d "$SDK"/ndk/* | tail -1)}"
if [[ ! -f build-native/libs/arm64-v8a/libhev-socks5-tunnel.so ]]; then
  python -I tools/prepare_native.py
  H=build-native/src/hev-socks5-tunnel
  NDKBUILD="$NDK/ndk-build"; [[ -f "$NDK/ndk-build.cmd" ]] && NDKBUILD="cmd //c $(cygpath -w "$NDK")\\ndk-build.cmd"
  $NDKBUILD NDK_PROJECT_PATH=. APP_BUILD_SCRIPT=$H/Android.mk NDK_APPLICATION_MK=$H/Application.mk \
    "APP_ABI=arm64-v8a armeabi-v7a" APP_PLATFORM=android-26 \
    "APP_CFLAGS=-O2 -DPKGNAME=com/vantadns/app -DCLSNAME=TunnelNative" \
    NDK_OUT=build-native/obj NDK_LIBS_OUT=build-native/libs -j8 >/dev/null
fi
python -I tools/build_blocklist.py
"$BT/aapt2$EXE" compile --dir res -o build/res.zip
"$BT/aapt2$EXE" link -I "$JAR" --manifest build/AndroidManifest.xml -A assets --java build/gen -o build/base.apk build/res.zip
javac -encoding UTF-8 --release 11 -classpath "$JAR" -d build/classes $(find src build/gen -name '*.java')
"$BT/d8$BAT" --release --min-api 26 --lib "$JAR" --output build/dex $(find build/classes -name '*.class')
(cd build/dex && jar uf ../base.apk classes.dex)
mkdir -p build/apklib/lib && cp -r build-native/libs/* build/apklib/lib/
(cd build/apklib && jar uf ../base.apk lib)
"$BT/zipalign$EXE" -f -p 4 build/base.apk build/aligned.apk
if [[ -z "${KEYSTORE:-}" ]]; then
  echo "WARNING: debug-signed: this build can NOT be updated by release-signed builds" >&2
fi
KS="${KEYSTORE:-$HOME/.android/debug.keystore}"
# Passwords via the environment (env:), never on the command line where other processes can read them.
export KS_PASS="${KS_PASS:-android}"
SIGN_ARGS=(--ks "$KS" --ks-pass env:KS_PASS)
if [[ -n "${KEY_ALIAS:-}" ]]; then
  SIGN_ARGS+=(--ks-key-alias "$KEY_ALIAS")
fi
if [[ -n "${KEY_PASS:-}" ]]; then
  export KEY_PASS
  SIGN_ARGS+=(--key-pass env:KEY_PASS)
fi
"$BT/apksigner$BAT" sign "${SIGN_ARGS[@]}" --out build/VantaDNS.apk build/aligned.apk
ls -la build/VantaDNS.apk
