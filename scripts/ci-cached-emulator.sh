#!/usr/bin/env bash
# Start the exact SDK/AVD restored by CI without redundant SDK Manager calls.
# Only startup failures may fall back to a fresh AVD, never test failures.
set -euo pipefail
export ANDROID_SERIAL=emulator-5554
export ANDROID_AVD_HOME="$HOME/.android/avd"
export PATH="$ANDROID_HOME/platform-tools:$PATH"

# The emulator action also exposes the SDK platform-tools on PATH.
command -v adb
adb version
timeout 10s adb start-server

mkdir -p /tmp/gt
"$ANDROID_HOME/emulator/emulator" -port 5554 -avd test -no-snapshot-save \
  -no-window -gpu swiftshader_indirect -noaudio -no-boot-anim \
  > /tmp/gt/cached-emulator.txt 2>&1 &
emulator_pid=$!
cleanup() {
  timeout 5s adb emu kill >/dev/null 2>&1 || true
  kill "$emulator_pid" 2>/dev/null || true
  wait "$emulator_pid" 2>/dev/null || true
}
trap cleanup EXIT

deadline=$((SECONDS + 60))
while true; do
  if ! kill -0 "$emulator_pid" 2>/dev/null || (( SECONDS >= deadline )); then
    echo "::warning::Cached emulator did not start; falling back to a fresh AVD"
    timeout 5s adb devices -l || true
    tail -40 /tmp/gt/cached-emulator.txt
    exit 1
  fi
  if booted="$(timeout 5s adb -s "$ANDROID_SERIAL" shell getprop sys.boot_completed 2>/dev/null)" && [[ "${booted//$'\r'/}" == 1 ]]; then
    break
  fi
  sleep 1
done

timeout 10s adb shell input keyevent 82
timeout 10s adb shell settings put global window_animation_scale 0.0
timeout 10s adb shell settings put global transition_animation_scale 0.0
timeout 10s adb shell settings put global animator_duration_scale 0.0
grep -F 'Successfully loaded snapshot' /tmp/gt/cached-emulator.txt || true

# From here onward, every failure is a failed CI test, including APK checks.
echo 'booted=true' >> "$GITHUB_OUTPUT"
bash scripts/ci-device.sh "$@"
