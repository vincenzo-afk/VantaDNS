#!/usr/bin/env bash
# Security regression tests for the app's pure-Java security code (no device needed).
# Requires a prior `bash android/build.sh` (uses build/classes) and ANDROID_HOME with android-35.
# Also verifies the native tunnel submodule is the audited, pinned commit.
set -euo pipefail
cd "$(dirname "$0")/.."

# Ad-Strict's native tunnel: refuse to test/ship a submodule commit nobody reviewed.
EXPECTED_HEV=b9b9b7b9b0febe32bb5d8cdb9ffa414d94242b75
ACTUAL_HEV="$(git -C .. ls-tree HEAD android/native/hev-socks5-tunnel | awk '{print $3}')"
if [[ "$ACTUAL_HEV" != "$EXPECTED_HEV" ]]; then
  echo "hev-socks5-tunnel submodule changed ($ACTUAL_HEV); review it and update EXPECTED_HEV" >&2
  exit 1
fi

SDK="${ANDROID_HOME:-$LOCALAPPDATA/Android/Sdk}"
JAR="$SDK/platforms/android-35/android.jar"
SEP=":"
if [[ "${OS:-}" == "Windows_NT" ]]; then SEP=";"; JAR="$(cygpath -w "$JAR")"; fi # Git Bash on Windows
rm -rf build/test-classes && mkdir -p build/test-classes
javac -encoding UTF-8 --release 11 -cp "$JAR${SEP}build/classes" -d build/test-classes \
  tests/com/vantadns/app/SecurityTests.java
java -cp "build/classes${SEP}build/test-classes${SEP}$JAR" com.vantadns.app.SecurityTests
