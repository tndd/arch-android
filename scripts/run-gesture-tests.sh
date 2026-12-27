#!/usr/bin/env bash
# Run @Test methods in GestureJourneyTest in isolated am instrument invocations.
# pm clear must happen outside instrumentation or it kills the test process.
# Usage: bash scripts/run-gesture-tests.sh [log-dir]
set -euo pipefail

LOG_DIR="${1:-/tmp/gt}"
PKG="ai.muse.archproto"
RUNNER="${PKG}.test/androidx.test.runner.AndroidJUnitRunner"
TEST_CLASS="${PKG}.GestureJourneyTest"
TEST_FILE="app/src/androidTest/java/ai/muse/archproto/GestureJourneyTest.kt"

# Discover methods from the source instead of silently dropping newly added
# tests. This driver currently supports one test class. Fail if another
# annotated class/file or an unsupported annotation shape appears: extend
# the runner deliberately rather than allowing a partial green result.
if ! test_files="$(grep -R -l -E '^[[:space:]]*@(org\.junit\.)?Test([[:space:](]|$)' --include='*.kt' --include='*.java' app/src/androidTest)"; then
  echo "ERROR: no instrumentation tests discovered" >&2
  exit 1
fi
if [[ "$test_files" != "$TEST_FILE" ]]; then
  echo "ERROR: unexpected instrumentation test files; extend the driver: $test_files" >&2
  exit 1
fi

if ! declared="$(awk '
  /^[[:space:]]*@(org\.junit\.)?Test([[:space:](]|$)/ {
    if (pending || $0 !~ /^[[:space:]]*@Test[[:space:]]*$/) {
      invalid=1
    }
    pending=1
    annotations++
    next
  }
  pending && /^[[:space:]]*fun[[:space:]]+[A-Za-z_][A-Za-z0-9_]*[[:space:]]*\(/ {
    sub(/^[[:space:]]*fun[[:space:]]+/, "")
    sub(/[[:space:]]*\(.*/, "")
    print
    methods++
    pending=0
    next
  }
  pending && /^[[:space:]]*$/ { next }
  pending { invalid=1; pending=0 }
  END { if (invalid || pending || methods == 0 || methods != annotations) exit 1 }
' "$TEST_FILE")"; then
  echo "ERROR: unsupported or empty @Test declarations in $TEST_FILE" >&2
  exit 1
fi
if [[ -n "$(printf '%s\n' "$declared" | sort | uniq -d)" ]]; then
  echo "ERROR: duplicate test names in $TEST_FILE" >&2
  exit 1
fi
mapfile -t TESTS <<< "$declared"

mkdir -p "$LOG_DIR"
rm -f "$LOG_DIR"/t[0-9]*.log

# Keep diagnostic failures from masking the original test verdict. All data
# is from the isolated CI emulator and the deterministic seed state.
capture_failure() {
  local prefix="$1"
  timeout 10s adb exec-out screencap -p > "$prefix.png" 2>/dev/null || true
  timeout 10s adb logcat -d > "$prefix.logcat.txt" 2>&1 || true
  timeout 10s adb shell run-as "$PKG" cat files/arch-state.json > "$prefix.state.json" 2>/dev/null || true
  if timeout 10s adb shell uiautomator dump /sdcard/arch-ci-window.xml >/dev/null 2>&1; then
    timeout 10s adb pull /sdcard/arch-ci-window.xml "$prefix.ui.xml" >/dev/null 2>&1 || true
  fi
}

failed_logs=()
idx=0
for test_name in "${TESTS[@]}"; do
  idx=$((idx + 1))
  prefix="$LOG_DIR/t${idx}_${test_name}"
  log_file="$prefix.log"
  echo "=== [$idx/${#TESTS[@]}] $test_name ==="

  if ! clear_result="$(adb shell pm clear "$PKG" | tr -d '\r')" || [[ "$clear_result" != "Success" ]]; then
    printf 'ERROR: pm clear failed before %s: %s\n' "$test_name" "${clear_result:-}" | tee "$log_file" >&2
    capture_failure "$prefix"
    exit 1
  fi
  adb logcat -c

  # am instrument may exit 0 on assertion failure, skipped/empty selections,
  # or other runner failures. Check that exactly the requested test ran and
  # passed, not merely that stdout happens to contain an OK marker.
  if adb shell am instrument -w -r -e class "${TEST_CLASS}#${test_name}" "$RUNNER" | tr -d '\r' | tee "$log_file" &&
     grep -Fxq "INSTRUMENTATION_STATUS: class=$TEST_CLASS" "$log_file" &&
     grep -Fxq "INSTRUMENTATION_STATUS: test=$test_name" "$log_file" &&
     grep -Fxq "INSTRUMENTATION_STATUS: numtests=1" "$log_file" &&
     grep -Fxq "INSTRUMENTATION_STATUS_CODE: 0" "$log_file" &&
     grep -Fxq "INSTRUMENTATION_CODE: -1" "$log_file" &&
     [[ "$(grep -Fxc 'OK (1 test)' "$log_file")" == "1" ]]; then
    continue
  fi
  failed_logs+=("$log_file")
  capture_failure "$prefix"
done

if [ "${#failed_logs[@]}" -gt 0 ]; then
  echo "GESTURE TESTS FAILED (${#failed_logs[@]}/${#TESTS[@]}):" >&2
  for f in "${failed_logs[@]}"; do
    echo "--- $f ---" >&2
    cat "$f" >&2
  done
  exit 1
fi

echo "ALL ${#TESTS[@]} GESTURE TESTS PASSED"
