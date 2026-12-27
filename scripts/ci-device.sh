#!/usr/bin/env bash
# The emulator and Gradle start independently. Require an explicit successful
# build and a checksum match before installing either APK.
set -euo pipefail
date -u +"Emulator ready %FT%TZ"
for i in {1..600}; do
  [[ -f "$RUNNER_TEMP/build.status" ]] && break
  sleep 1
done
if [[ ! -f "$RUNNER_TEMP/build.status" || "$(cat "$RUNNER_TEMP/build.status")" != 0 ]]; then
  echo "::error::Gradle or APK verification failed or timed out"
  exit 1
fi
sha256sum --check --strict "$RUNNER_TEMP/apks.sha256"

install_verified() {
  local apk="$1" package="$2" path actual
  adb install -r "$apk"
  path="$(adb shell pm path "$package" | tr -d '\r')"
  [[ "$path" == package:*/base.apk && "$path" != *$'\n'* ]]
  actual="$(adb shell sha256sum "${path#package:}" | tr -d '\r')"
  echo "Installed $package: $actual"
  [[ "${actual%% *}" == "$(sha256sum "$apk" | cut -d ' ' -f1)" ]]
}

# Exercise startup and the full suite without a route to public sites.
if [[ "${GITHUB_ACTIONS:-}" == true ]]; then
  adb shell cmd connectivity airplane-mode enable
  adb shell svc wifi disable
  for i in {1..30}; do
    if adb shell dumpsys connectivity | grep -F 'Active default network: none'; then break; fi
    sleep 1
  done
  adb shell dumpsys connectivity | grep -F 'Active default network: none'
fi

install_verified app/build/outputs/apk/debug/app-debug.apk ai.muse.archproto
adb logcat -c
adb shell am start -W -n ai.muse.archproto/.MainActivity
sleep 10
adb logcat -d > /tmp/gt/startup-logcat.txt
adb shell pidof ai.muse.archproto
if grep -Fq "Process: ai.muse.archproto" /tmp/gt/startup-logcat.txt; then
  echo "::error::Application crashed during startup"
  exit 1
fi
adb shell settings put global animator_duration_scale 1.0
install_verified app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk ai.muse.archproto.test
date -u +"Instrumentation start %FT%TZ"
bash scripts/run-gesture-tests.sh /tmp/gt
date -u +"Instrumentation done %FT%TZ"
