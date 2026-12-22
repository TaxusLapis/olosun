#!/bin/bash
# Plays an installed AAP instrument through the engine on the connected device; the app and its songs stay.
set -e
cd "$(dirname "$0")/.."
export MSYS_NO_PATHCONV=1
adb=${ADB:-/c/Android/Sdk/platform-tools/adb.exe}
./gradlew --console=plain -q assembleDebug assembleDebugAndroidTest
$adb install -r app/build/outputs/apk/debug/app-debug.apk
$adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
$adb logcat -c -b main
out=$($adb shell am instrument -w io.github.taxuslapis.olosun.test/androidx.test.runner.AndroidJUnitRunner)
$adb logcat -d -s AapTest:I Olosun:I AAP:W AndroidRuntime:E
$adb uninstall io.github.taxuslapis.olosun.test >/dev/null  # the test app only
echo "$out"
grep -q "^OK" <<<"$out"
