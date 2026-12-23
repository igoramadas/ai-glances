#!/usr/bin/env bash
# Runs the UI tests (app/src/androidTest) on the emulator that android-emulator-runner booted. Run from android/.
set -euo pipefail

# Keeps the device log for the failure report, whatever happens below, and stops the companion server.
server=""
trap 'adb logcat -d > app/build/outputs/logcat.txt 2>/dev/null || true; [ -z "$server" ] || kill "$server"' EXIT

# Around noon every reset time in the demo that is hours away is still today. The clock itself stays right, because the
# companion server's reset times come from this computer. "Etc/GMT-3" means UTC+3.
hours=$((12 - 10#$(date -u +%H)))
if [ "$hours" -ge 0 ]; then zone="Etc/GMT-$hours"; else zone="Etc/GMT+$((-hours))"; fi
adb shell cmd alarm set-timezone "$zone" || echo "::warning::Could not set the time zone; screenshots use the current time."

# A companion server with made-up figures. The emulator reaches this computer's 127.0.0.1 at 10.0.2.2.
export AIGLANCES_TOKEN="demo-token-demo-token-demo-token-demo-token"
AIGLANCES_CONFIG_DIR=$(mktemp -d) node ../companion/src/main.ts --demo &
server=$!
timeout 20 bash -c 'until curl -fs http://127.0.0.1:8377/health; do sleep 0.5; done'

./gradlew :app:connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.serverUrl=http://10.0.2.2:8377 \
  -Pandroid.testInstrumentationRunnerArguments.serverToken="$AIGLANCES_TOKEN"
