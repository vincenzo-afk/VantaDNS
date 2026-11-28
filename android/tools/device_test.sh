#!/usr/bin/env bash
# On-device checks with logcat evidence. Prereq: phone unlocked, VantaDNS protection ON.
# Usage: bash android/tools/device_test.sh   (writes vanta-test.log next to this script)
set -u
cd "$(dirname "$0")"
OUT=vanta-test.log
: > "$OUT"
say() { echo "== $*" | tee -a "$OUT"; }
logs() { adb logcat -d -s VantaDNS:* | tail -n "${1:-20}" | tee -a "$OUT"; }
resolve() { adb shell "ping -c1 -W2 $1 2>&1 | head -1" | tee -a "$OUT"; }

adb shell setprop log.tag.VantaDNS DEBUG
adb logcat -c

say "A1 tunnel up"
adb shell dumpsys connectivity | grep -m1 -i "VPN" | tee -a "$OUT"
adb shell pidof com.vantadns.app | tee -a "$OUT"

say "A2 basic blocking (expect 0.0.0.0 or unknown host)"
resolve doubleclick.net
resolve googleads.g.doubleclick.net

say "Mobile Ads (Aggressive) pack (expect 0.0.0.0)"
for d in applovin.com ms.applovin.com unityads.unity3d.com ironsrc.com vungle.com chartboost.com \
         pangle.io api16-access-sg.pangle.io mintegral.com inmobi.com moloco.com tapjoy.com; do
  resolve "$d"
done

say "C14 CDN chain must resolve (expect a real IP)"
resolve www.microsoft.com
resolve www.amazon.com

say "B7 cache: same name twice"
resolve example.com
resolve example.com
logs 40

say "F30 eco auto-trigger: battery 14%"
adb shell dumpsys battery set level 14
sleep 3
logs 5
say "F31 eco exit: battery 50%"
adb shell dumpsys battery set level 50
sleep 3
logs 5
adb shell dumpsys battery reset

say "G36 widget provider registered"
adb shell dumpsys appwidget | grep -m3 -i vantadns | tee -a "$OUT"

say "I47 permissions declared"
adb shell dumpsys package com.vantadns.app | grep -A12 "requested permissions" | tee -a "$OUT"

say "D/F wakeups and battery for the app since last reset"
adb shell dumpsys batterystats com.vantadns.app | grep -iE "wake|Estimated power|cpu:" | head -20 | tee -a "$OUT"

say "full VantaDNS log"
logs 200
echo "Saved to $(pwd)/$OUT"
