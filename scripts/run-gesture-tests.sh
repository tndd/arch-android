#!/usr/bin/env bash
# Runs every @Test method in GestureJourneyTest in an isolated `am instrument`
# invocation with `pm clear` between tests (clearing our own package from inside
# an instrumentation process would force-stop the test runner itself).
#
# Usage: bash scripts/run-gesture-tests.sh [log-dir]
set -euo pipefail

LOG_DIR="${1:-/tmp/gt}"
PKG="ai.muse.archproto"
RUNNER="${PKG}.test/androidx.test.runner.AndroidJUnitRunner"
TEST_CLASS="${PKG}.GestureJourneyTest"
TEST_FILE="app/src/androidTest/java/ai/muse/archproto/GestureJourneyTest.kt"

TESTS=(
  nestedScroll_waitsForHitTest_evenDuringBounce
  settingsShowsInstalledBuildIdentity
  pageSwipes_summonSidebar_and_newTabOnce
  tabDrag_reordersList
  tabDrag_ontoFavoritesGrid_registersFavorite_tabStays
  favoriteDrag_ontoList_movesToTab
  rowSwipes_revealButtons_pinAndArchive
  pillSwipe_opensHistoryPage
  tabDrag_ontoShelf_stocksTab
  tileDrag_ontoShelf_stocksTile_tileConsumed
  stockDrag_ontoGrid_registersTile_stockStays
  favDrag_reordersGrid
  stockDrag_reordersShelf
  folderTabDrag_intoFolder_reorderWithin_and_pullOut
  folderDrag_reorderDownward_and_moveAcrossSections
)

# Guard against drift: fail fast if GestureJourneyTest.kt declares a @Test
# method that is not registered in TESTS above.
if [ -f "$TEST_FILE" ]; then
  declared=$(awk '/@Test/{found=1; next} found && /fun [A-Za-z0-9_]+\(/{sub(/.*fun /, ""); sub(/\(.*/, ""); print; found=0}' "$TEST_FILE")
  for m in $declared; do
    matched=0
    for t in "${TESTS[@]}"; do
      if [ "$t" = "$m" ]; then matched=1; break; fi
    done
    if [ "$matched" -ne 1 ]; then
      echo "ERROR: @Test method '$m' in $TEST_FILE is missing from scripts/run-gesture-tests.sh" >&2
      exit 1
    fi
  done
fi

mkdir -p "$LOG_DIR"
rm -f "$LOG_DIR"/*.log

failed_logs=()
idx=0
for test_name in "${TESTS[@]}"; do
  idx=$((idx + 1))
  log_file="$LOG_DIR/t${idx}_${test_name}.log"
  echo "=== [${idx}/${#TESTS[@]}] ${test_name} ==="
  adb shell pm clear "$PKG"
  # `am instrument` exits 0 even on JUnit assertion failures; verdict is parsed below.
  adb shell am instrument -w -r -e class "${TEST_CLASS}#${test_name}" "$RUNNER" | tee "$log_file"
  if ! grep -q "OK (" "$log_file"; then
    failed_logs+=("$log_file")
  fi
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
