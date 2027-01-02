#!/usr/bin/env bash
# 専用エミュレーターを複数台起動し、画面テストを分担して実行する。
# 使い方: bash scripts/run-local-tests.sh [台数=3] [AVD名=Arch5021] [テスト名の一部...]
# 例: bash scripts/run-local-tests.sh 2 Arch5021 stockDrag FolderDrag
# テスト名を指定すると一致するものだけを流す。@core は主要な操作の一覧(instrumentation-core.txt)。
# 手元では関係するテストか @core だけを流す。全件はマージ後に CI が流す。
# AVD は読み取り専用で起動するので、端末の中身は変わらない。
# 他のプロジェクトや別の worktree のエミュレーターと同時に動く前提で、空いているポートを探し、
# ログも実行ごとに分ける。自分が起動したもの以外には触らない。
# 一覧の高さを CI にそろえた小画面にする。SCREEN=native で AVD 本来の画面にする。
# 描画は手元の GPU を使う。GPU=swiftshader_indirect で CI と同じ CPU 描画にする。
set -euo pipefail

cd "$(dirname "$0")/.."
COUNT="${1:-3}"
AVD="${2:-Arch5021}"
PATTERNS=("${@:3}")
SCREEN="${SCREEN:-ci}"
export ANDROID_HOME="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
export PATH="$ANDROID_HOME/platform-tools:$PATH"
[[ "$COUNT" =~ ^[1-8]$ ]] || { echo "台数は 1〜8 で指定してください: $COUNT" >&2; exit 2; }

# 指定の誤りはビルドより前に知らせる。テストより多いエミュレーターは起動しない。
MATCHED="$(uv run --project scripts --locked python scripts/instrumentation.py --count ${PATTERNS[@]+"${PATTERNS[@]}"})"
if ((COUNT > MATCHED)); then COUNT="$MATCHED"; fi
LOG_DIR="${LOG_DIR:-$(mktemp -d /tmp/gt-local.XXXXXX)}"
mkdir -p "$LOG_DIR"
echo "対象 $MATCHED 件を $COUNT 台で流します。ログ: $LOG_DIR"

./gradlew -q assembleDebug assembleDebugAndroidTest
# 実行中に同じ worktree でビルドし直しても、途中から別の APK にならないようにする。
cp app/build/outputs/apk/debug/app-debug.apk \
  app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk "$LOG_DIR/"
adb start-server >/dev/null 2>&1

# CI の AVD には画面内のナビゲーションバーが無い。残すと行の横スワイプが戻る操作になり、
# 一覧も低くなるため、CI で通るテストが落ちる。
nav_args=()
if [[ "$SCREEN" == ci ]]; then nav_args=(-prop qemu.hw.mainkeys=1); fi

serials=()
pids=()
# 番号ではなくプロセスで止める。番号は他のエミュレーターに使い回されることがある。
cleanup() {
  local pid
  for pid in ${pids[@]+"${pids[@]}"}; do kill "$pid" 2>/dev/null || true; done
  for pid in ${pids[@]+"${pids[@]}"}; do wait "$pid" 2>/dev/null || true; done
}
trap cleanup EXIT
trap 'exit 130' INT TERM

port_is_free() {
  ! lsof -nP -iTCP:"$1" -iTCP:"$(($1 + 1))" -sTCP:LISTEN -t >/dev/null 2>&1 &&
    ! adb devices | grep -q "^emulator-$1[[:space:]]"
}

# 他のプロジェクトは 5554 から順に使うことが多いので、離れた 5600〜5680 から探す。
# 開始位置をずらし、同時に始めた実行どうしが同じ番号を選びにくくする。
next_port=$((5600 + (RANDOM % 41) * 2))
pick_port() {
  local tried
  for ((tried = 0; tried < 41; tried++)); do
    port="$next_port"
    next_port=$((next_port >= 5680 ? 5600 : next_port + 2))
    if port_is_free "$port"; then return 0; fi
  done
  echo "エミュレーターの空きポートがありません(5600〜5680)。" >&2
  return 1
}

# 番号で待ち受けているのが自分のプロセスか確かめる。番号を先に取られたエミュレーターは
# 終了せず、番号を持たないまま動き続けるので、生存だけでは見分けられない。
wait_until_mine() {
  local port="${1#emulator-}" pid="$2" deadline=$((SECONDS + 60))
  while ((SECONDS < deadline)); do
    kill -0 "$pid" 2>/dev/null || return 1
    if lsof -nP -a -p "$pid" -iTCP:"$port" -sTCP:LISTEN -t >/dev/null 2>&1; then return 0; fi
    # 他のプロセスが持っているなら、待っても自分のものにはならない。
    if lsof -nP -iTCP:"$port" -sTCP:LISTEN -t >/dev/null 2>&1; then return 1; fi
    sleep 1
  done
  return 1
}

start_emulator() {
  local index="$1" port
  pick_port || return 1
  "$ANDROID_HOME/emulator/emulator" -avd "$AVD" -port "$port" -read-only \
    -no-window -no-audio -no-boot-anim -no-snapshot -gpu "${GPU:-host}" \
    ${nav_args[@]+"${nav_args[@]}"} \
    >"$LOG_DIR/emulator-$index.log" 2>&1 &
  pids[index]=$!
  serials[index]="emulator-$port"
}

for ((i = 0; i < COUNT; i++)); do start_emulator "$i"; done
for ((i = 0; i < COUNT; i++)); do
  for attempt in 1 2 3; do
    if wait_until_mine "${serials[i]}" "${pids[i]}"; then break; fi
    if ((attempt == 3)); then
      echo "エミュレーターを起動できません($LOG_DIR/emulator-$i.log)。" >&2
      exit 1
    fi
    echo "${serials[i]} を使えないため、別のポートで起動し直します。" >&2
    kill "${pids[i]}" 2>/dev/null || true
    wait "${pids[i]}" 2>/dev/null || true
    start_emulator "$i"
  done
done
echo "使用する端末: ${serials[*]}"

prepare() {
  local serial="$1" deadline=$((SECONDS + 300))
  until [[ "$(adb -s "$serial" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" == 1 ]]; do
    ((SECONDS < deadline)) || { echo "$serial が起動しません。" >&2; return 1; }
    sleep 3
  done
  if [[ "$SCREEN" == ci ]]; then
    # CI は 320x640。API 35 は画面下に 24px の余白が残るので、その分だけ高くする。
    adb -s "$serial" shell 'wm size 320x664; wm density 160'
  fi
  # CI と同じく、公開サイトへつながらない状態にする。
  adb -s "$serial" shell 'cmd connectivity airplane-mode enable; svc wifi disable'
  adb -s "$serial" shell settings put global animator_duration_scale 1.0
  adb -s "$serial" uninstall ai.muse.archproto.test >/dev/null 2>&1 || true
  adb -s "$serial" uninstall ai.muse.archproto >/dev/null 2>&1 || true
  adb -s "$serial" install -t "$LOG_DIR/app-debug.apk" >/dev/null
  adb -s "$serial" install -t "$LOG_DIR/app-debug-androidTest.apk" >/dev/null
  # 起動直後は System UI が固まりやすいので、少し落ち着くのを待つ。
  sleep 30
}

run_shard() {
  local index="$1" serial="${serials[$1]}"
  prepare "$serial" || return 1
  ANDROID_SERIAL="$serial" bash scripts/run-gesture-tests.sh "$LOG_DIR/shard-$index" "$index" "$COUNT" ${PATTERNS[@]+"${PATTERNS[@]}"}
}

start=$SECONDS
workers=()
for ((i = 0; i < COUNT; i++)); do
  run_shard "$i" >"$LOG_DIR/shard-$i.log" 2>&1 &
  workers+=($!)
done

status=0
for ((i = 0; i < COUNT; i++)); do
  if wait "${workers[i]}"; then
    echo "分担 $((i + 1))/$COUNT: 成功"
  else
    status=1
    echo "分担 $((i + 1))/$COUNT: 失敗($LOG_DIR/shard-$i.log)"
    grep -E '^(ERROR|GESTURE TESTS FAILED|--- )' "$LOG_DIR/shard-$i.log" || tail -5 "$LOG_DIR/shard-$i.log"
  fi
done
echo "所要時間: $((SECONDS - start)) 秒(ビルドを除く)"
exit "$status"
