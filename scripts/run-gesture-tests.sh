#!/usr/bin/env bash
# Run the complete installed suite, one pm clear + am instrument per reviewed ID.
# pm clear must happen outside instrumentation or it kills the test process.
# Usage: bash scripts/run-gesture-tests.sh [log-dir] [shard-index] [shard-count]
# shard-index は 0 始まり。引数省略時は全件実行。
set -euo pipefail

LOG_DIR="${1:-/tmp/gt}"
PKG="ai.muse.archproto"
RUNNER="${PKG}.test/ai.muse.archproto.OfflineRunner"
mkdir -p "$LOG_DIR"
rm -f "$LOG_DIR"/t[0-9]*.{log,xml,png,logcat.txt,state.json}

# AndroidJUnitRunner enumerates the actual APK, including aliased annotations.
# A missing or new ID requires an explicit inventory review, never silent omission.
verify() {
  uv run --project scripts --locked python scripts/instrumentation.py "$@"
}
adb shell am instrument -w -r -e log true "$RUNNER" | tr -d '\r' > "$LOG_DIR/discovery.log"
verify "$LOG_DIR/discovery.log"
SHARD_INDEX="${2:-0}"
SHARD_COUNT="${3:-1}"
SELECTION="$(verify --shard "$SHARD_INDEX" "$SHARD_COUNT")"
TESTS=()
while IFS= read -r id; do TESTS+=("$id"); done <<< "$SELECTION"
echo "Shard $((SHARD_INDEX + 1))/$SHARD_COUNT: ${#TESTS[@]} tests"

# Keep diagnostic failures from masking the original test verdict. All data
# is from the isolated CI emulator and the deterministic seed state.
diagnostic() {
  uv run --project scripts --locked python -c '
import subprocess, sys
try:
    sys.exit(subprocess.run(["adb", *sys.argv[1:]], timeout=10).returncode)
except subprocess.TimeoutExpired:
    sys.exit(124)
' "$@"
}

# テスト内の ResultListener が失敗した時点で保存したファイルを回収する。
# プロセスが落ちた場合などは保存されないので false を返す。
pull_from_app() {
  local name="$1" dest="$2"
  diagnostic shell run-as "$PKG" test -f "files/$name" >/dev/null 2>&1 || return 1
  diagnostic exec-out run-as "$PKG" cat "files/$name" > "$dest" 2>/dev/null || return 1
  diagnostic shell run-as "$PKG" rm "files/$name" >/dev/null 2>&1 || true
}

# *.after.* はテスト終了後の端末の状態。失敗時点のファイルが無いときだけ残す。
capture_failure() {
  local prefix="$1"
  diagnostic logcat -d > "$prefix.logcat.txt" 2>&1 || true
  diagnostic shell run-as "$PKG" cat files/arch-state.json > "$prefix.state.json" 2>/dev/null || true
  if ! pull_from_app failure.png "$prefix.png"; then
    diagnostic exec-out screencap -p > "$prefix.after.png" 2>/dev/null || true
  fi
  if ! pull_from_app failure.ui.xml "$prefix.ui.xml" &&
     diagnostic shell uiautomator dump /sdcard/arch-ci-window.xml >/dev/null 2>&1; then
    diagnostic pull /sdcard/arch-ci-window.xml "$prefix.after.ui.xml" >/dev/null 2>&1 || true
  fi
}

failed_logs=()
idx=0
for test_name in "${TESTS[@]}"; do
  idx=$((idx + 1))
  prefix="$LOG_DIR/t${idx}_${test_name##*.}"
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
  if adb shell am instrument -w -r -e class "$test_name" -e listener "$PKG.ResultListener" "$RUNNER" | tr -d '\r' | tee "$log_file" &&
     adb exec-out run-as "$PKG" cat files/junit.xml > "$prefix.xml" &&
     verify "$log_file" "$prefix.xml" "$test_name"; then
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

echo "ALL ${#TESTS[@]} INSTRUMENTATION TESTS PASSED"
