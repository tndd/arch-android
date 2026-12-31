#!/usr/bin/env bash
# Build once and validate both APKs before distributing to the emulators.
set -euo pipefail
date -u +"Gradle start %FT%TZ"
LOG="$RUNNER_TEMP/gradle-build.log"
for i in 1 2 3; do
  if ./gradlew testDebugUnitTest lintDebug assembleDebug assembleDebugAndroidTest --build-cache --stacktrace 2>&1 | tee "$LOG"; then
    break
  fi
  if [ "$i" -eq 3 ] || ! grep -Eqi 'Could not (GET|HEAD).*Received status code 429' "$LOG"; then
    exit 1
  fi
  echo "Maven dependency resolution returned HTTP 429; retrying in 30 seconds"
  sleep 30
done
date -u +"Gradle done %FT%TZ"
test "$(git rev-parse HEAD)" = "$GITHUB_SHA"
BADGING="$("$ANDROID_HOME/build-tools/34.0.0/aapt" dump badging app/build/outputs/apk/debug/app-debug.apk)"
VERSION_NAME="$(sed -n "s/^package: .*versionName='\([^']*\)'.*/\1/p" <<<"$BADGING")"
if [[ "$VERSION_NAME" != *" (${GITHUB_SHA::7})" ]]; then
  echo "::error::APK version '$VERSION_NAME' does not identify commit $GITHUB_SHA"
  exit 1
fi
COUNT="$(git rev-list --count HEAD)"
PATCH_NUMBER=$(( $(git rev-list --first-parent --count HEAD) - 84 ))
VERSION_CODE="$(sed -n "s/^package: .*versionCode='\([^']*\)'.*/\1/p" <<<"$BADGING")"
if [[ "$VERSION_NAME" != "1.1.${PATCH_NUMBER} ("* || "$VERSION_CODE" != "$COUNT" ]]; then
  echo "::error::APK version '$VERSION_NAME' ($VERSION_CODE) does not match 1.1.$PATCH_NUMBER / $COUNT"
  exit 1
fi
echo "Verified APK version: $VERSION_NAME (code $VERSION_CODE)"
echo "version_code=$VERSION_CODE" >> "$RUNNER_TEMP/apk.outputs"
echo "version_name=$VERSION_NAME" >> "$RUNNER_TEMP/apk.outputs"
APK=app/build/outputs/apk/debug/app-debug.apk
TEST_APK=app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
"$ANDROID_HOME/build-tools/34.0.0/apksigner" verify --print-certs "$APK"
"$ANDROID_HOME/build-tools/34.0.0/apksigner" verify --print-certs "$TEST_APK"
APP_SHA="$(sha256sum "$APK" | cut -d ' ' -f1)"
TEST_SHA="$(sha256sum "$TEST_APK" | cut -d ' ' -f1)"
echo "App APK SHA256: $APP_SHA"
echo "Test APK SHA256: $TEST_SHA"
echo "apk_sha256=$APP_SHA" >> "$RUNNER_TEMP/apk.outputs"
echo "test_apk_sha256=$TEST_SHA" >> "$RUNNER_TEMP/apk.outputs"
