#!/usr/bin/env bash
# Run the complete installed suite, one pm clear + am instrument per reviewed ID.
# pm clear must happen outside instrumentation or it kills the test process.
# Usage: bash scripts/run-gesture-tests.sh [log-dir] [shard-index] [shard-count] [テスト名の一部...]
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
SELECTION="$(verify --shard "$SHARD_INDEX" "$SHARD_COUNT" "${@:4}")"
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

# 起動直後のエミュレーターに「System UI isn't responding」が出ると、閉じるまで後続の
# テストが続けて失敗する。ウィンドウ名とボタンの ID は端末の言語に依らない。
systemui_anr_shown() {
  local windows
  windows="$(diagnostic shell dumpsys window windows 2>/dev/null)" || return 1
  [[ "$windows" == *"Application Not Responding: com.android.systemui}"* ]]
}

# ダイアログが消えただけでは固まったままのことがあるので、応答も確かめる。
systemui_responds() {
  local dump
  dump="$(diagnostic shell dumpsys -t 10 activity service com.android.systemui/.SystemUIService 2>/dev/null)" || return 1
  [[ "$dump" == *"SERVICE com.android.systemui/"* && "$dump" != *"Failure while dumping"* ]]
}

tap_anr_wait() {
  local xml pattern='resource-id="android:id/aerr_wait"[^>]*bounds="\[([0-9]+),([0-9]+)\]\[([0-9]+),([0-9]+)\]"'
  diagnostic shell uiautomator dump /sdcard/arch-anr.xml >/dev/null 2>&1 || return 0
  xml="$(diagnostic exec-out cat /sdcard/arch-anr.xml 2>/dev/null)" || return 0
  [[ "$xml" =~ $pattern ]] || return 0
  diagnostic shell input tap "$(((BASH_REMATCH[1] + BASH_REMATCH[3]) / 2))" \
    "$(((BASH_REMATCH[2] + BASH_REMATCH[4]) / 2))" >/dev/null 2>&1 || true
}

# 「待機」を押し、ダイアログが無く応答もある状態が3回続くまで待つ。
recover_from_systemui_anr() {
  systemui_anr_shown || return 0
  echo "System UI isn't responding が表示されています。「待機」を押して回復を待ちます(最長120秒)。" >&2
  local deadline=$((SECONDS + 120)) healthy=0
  while ((SECONDS < deadline)); do
    if systemui_anr_shown; then
      healthy=0
      tap_anr_wait
    elif systemui_responds; then
      healthy=$((healthy + 1))
      if ((healthy >= 3)); then
        echo "System UI が回復しました。テストを始めます。" >&2
        return 0
      fi
    else
      healthy=0
    fi
    sleep 5
  done
  return 1
}

restart_hint="エミュレーターを再起動し、起動後しばらく待ってから実行し直してください。"
if ! recover_from_systemui_anr; then
  diagnostic exec-out screencap -p > "$LOG_DIR/systemui-anr.png" 2>/dev/null || true
  echo "ERROR: System UI が応答しないため、テストを実行せず終了します。$restart_hint" >&2
  exit 1
fi

failed_logs=()
abort_reason=""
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
  # このまま続けても同じ原因で失敗するので打ち切る。再試行はせず、失敗は失敗のまま残す。
  if systemui_anr_shown; then
    abort_reason="System UI isn't responding が表示されたため、残り $((${#TESTS[@]} - idx)) 件を実行せず終了しました。$restart_hint"
    break
  fi
done

if [ "${#failed_logs[@]}" -gt 0 ]; then
  echo "GESTURE TESTS FAILED (${#failed_logs[@]}/${#TESTS[@]}):" >&2
  for f in "${failed_logs[@]}"; do
    echo "--- $f ---" >&2
    cat "$f" >&2
  done
  if [[ -n "$abort_reason" ]]; then
    echo "ERROR: $abort_reason" >&2
  fi
  exit 1
fi

echo "ALL ${#TESTS[@]} INSTRUMENTATION TESTS PASSED"
