#!/usr/bin/env bash
# Builds a tiny APK using only the Android SDK (no Gradle). Output: build/VantaDNS.apk
set -euo pipefail
cd "$(dirname "$0")"
SDK="${ANDROID_HOME:-$LOCALAPPDATA/Android/Sdk}"
BT="$SDK/build-tools/35.0.0"
JAR="$SDK/platforms/android-35/android.jar"
EXE=""; [[ -f "$BT/aapt2.exe" ]] && EXE=".exe"
BAT=""; [[ -f "$BT/d8.bat" ]] && BAT=".bat"

rm -rf build && mkdir -p build/classes build/dex build/gen
python -I tools/build_blocklist.py
"$BT/aapt2$EXE" compile --dir res -o build/res.zip
"$BT/aapt2$EXE" link -I "$JAR" --manifest AndroidManifest.xml -A assets --java build/gen -o build/base.apk build/res.zip
javac -encoding UTF-8 --release 11 -classpath "$JAR" -d build/classes $(find src build/gen -name '*.java')
"$BT/d8$BAT" --release --min-api 26 --lib "$JAR" --output build/dex $(find build/classes -name '*.class')
(cd build/dex && jar uf ../base.apk classes.dex)
"$BT/zipalign$EXE" -f 4 build/base.apk build/aligned.apk
KS="${KEYSTORE:-$HOME/.android/debug.keystore}"
"$BT/apksigner$BAT" sign --ks "$KS" --ks-pass "pass:${KS_PASS:-android}" --out build/VantaDNS.apk build/aligned.apk
ls -la build/VantaDNS.apk
