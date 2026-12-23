#!/usr/bin/env bash
# Runs the UI tests (app/src/androidTest) on the emulator that android-emulator-runner booted. Run from android/.
set -euo pipefail

# Keeps the device log for the failure report, whatever happens below.
trap 'adb logcat -d > app/build/outputs/logcat.txt 2>/dev/null || true' EXIT

# At noon every reset time in the demo that is hours away is still today. google_apis images allow root.
if adb root && adb wait-for-device && adb shell settings put global auto_time 0; then
  adb shell date "$(date +%m%d)1200$(date +%Y).00"
else
  echo "::warning::Could not set the emulator clock; screenshots use the current time."
fi

./gradlew :app:connectedDebugAndroidTest
