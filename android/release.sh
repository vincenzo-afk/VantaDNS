#!/usr/bin/env bash
# Builds a release-signed VantaDNS APK + SHA-256 checksum and prints the release command.
# Does NOT publish automatically. Works in Git Bash on Windows as well as Linux/macOS.
set -euo pipefail
cd "$(dirname "$0")"

if [[ -z "${KEYSTORE:-}" ]]; then
  echo "ERROR: KEYSTORE is unset. Refusing to build a release with the debug keystore." >&2
  echo "Set KEYSTORE, KS_PASS (and optionally KEY_ALIAS, KEY_PASS) and try again." >&2
  exit 1
fi
if [[ ! -f "$KEYSTORE" ]]; then
  echo "ERROR: Keystore not found: $KEYSTORE" >&2
  exit 1
fi

VER="$(sed -n 's/.*android:versionName="\([^"]*\)".*/\1/p' AndroidManifest.xml | head -n1)"
CODE="$(sed -n 's/.*android:versionCode="\([^"]*\)".*/\1/p' AndroidManifest.xml | head -n1)"
if [[ -z "$VER" || -z "$CODE" ]]; then
  echo "ERROR: Could not read android:versionName / android:versionCode from AndroidManifest.xml" >&2
  exit 1
fi

TAG="app-v$VER"
if git rev-parse -q --verify "refs/tags/$TAG" >/dev/null 2>&1; then
  echo "ERROR: Tag $TAG already exists locally. Bump versionName and versionCode in AndroidManifest.xml." >&2
  exit 1
fi
if git ls-remote --tags origin "refs/tags/$TAG" 2>/dev/null | grep -q "$TAG"; then
  echo "ERROR: Tag $TAG already exists on origin. Bump versionName and versionCode in AndroidManifest.xml." >&2
  exit 1
fi

./build.sh

APK="VantaDNS-$VER.apk"
SHA="$APK.sha256"
cp build/VantaDNS.apk "build/$APK"
(cd build && sha256sum "$APK" > "$SHA")

echo ""
echo "Release artifacts ready:"
echo "  build/$APK"
echo "  build/$SHA"
echo ""
cat "build/$SHA"
echo ""

if command -v gh >/dev/null 2>&1; then
  echo "Run this command when ready to publish the GitHub Release:"
  echo "  gh release create \"$TAG\" \"build/$APK\" \"build/$SHA\" --title \"VantaDNS v$VER\" --notes \"VantaDNS v$VER (versionCode $CODE)\""
else
  echo "NOTE: 'gh' (GitHub CLI) was not found in PATH."
  echo "Install it from https://cli.github.com/ (e.g. 'scoop install gh' on Windows), or publish manually:"
  echo "  1. git tag \"$TAG\" && git push origin \"$TAG\""
  echo "  2. Open GitHub -> Releases -> Draft a new release for tag \"$TAG\""
  echo "  3. Upload build/$APK and build/$SHA, then publish."
fi
