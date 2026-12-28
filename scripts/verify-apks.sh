#!/usr/bin/env bash
# Compare the downloaded artifacts with the original build job digests.
set -euo pipefail
printf '%s  %s\n' \
  "${EXPECTED_APP_SHA:?}" app/build/outputs/apk/debug/app-debug.apk \
  "${EXPECTED_TEST_SHA:?}" app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk \
  | sha256sum --check --strict
