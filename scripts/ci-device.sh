#!/usr/bin/env bash
# Require both exact APKs from the build job before installing either one.
set -euo pipefail
date -u +"Emulator ready %FT%TZ"
bash scripts/verify-apks.sh
if [[ "${GITHUB_ACTIONS:-}" == true ]]; then
  packages="$(adb shell pm list packages ai.muse.archproto | tr -d '\r')"
  if [[ -n "$packages" ]]; then
    echo "::error::Emulator must start with neither project APK installed"
    exit 1
  fi
fi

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
bash scripts/run-gesture-tests.sh /tmp/gt "${1:-0}" "${2:-1}"
date -u +"Instrumentation done %FT%TZ"
