#!/usr/bin/env bash
# フォールバック経路: Firebase Test Lab (gcloud firebase test) で
# 計装テスト一式を実機実行する。主経路は DDP の run-device-run.sh。
#
# Test Lab は 2027-09-30 に終了予定で、後継は Developer Device
# Platform。こちらは DDP 側で障害が出た場合と、DDP に現時点で
# 同等機能が無い Robo クロールが必要な場合のための予備として残す。
# セットアップの差分 (Firebase プロジェクト化、Cloud Testing API /
# Cloud Tool Results API の有効化) は FIREBASE-SETUP.md を参照。
#
# 使い方:
#   GCP_PROJECT_ID=<firebase-project> ./run-testlab.sh
#
# 環境変数で差し替え可能:
#   GCP_PROJECT_ID   (必須) Firebase プロジェクト ID
#   FTL_DEVICES      --device の値、カンマ区切りで複数指定可
#                    (既定: model=q5q,version=34 と model=shiba,version=34)
#   APP_APK / TEST_APK  APK のパス (無ければ Gradle でビルドする)
#   FTL_TIMEOUT      実行上限 (既定: 45m)
#
# デバイスの型番は Test Lab 側のカタログで別管理のため、実行前に
#   gcloud firebase test android models list
# で実在を確認すること (DDP のカタログ ID とは体系が同じでも、
# 提供 API レベルが異なる場合がある)。
set -euo pipefail

PROJECT_ID="${GCP_PROJECT_ID:?GCP_PROJECT_ID を設定してください (FIREBASE-SETUP.md 参照)}"
APP_APK="${APP_APK:-app/build/outputs/apk/debug/app-debug.apk}"
TEST_APK="${TEST_APK:-app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk}"
TIMEOUT="${FTL_TIMEOUT:-45m}"

cd "$(dirname "$0")"

if [ ! -f "$APP_APK" ] || [ ! -f "$TEST_APK" ]; then
  echo "APK が無いのでビルドします: $APP_APK / $TEST_APK"
  ./gradlew assembleDebug assembleDebugAndroidTest
fi

DEVICE_ARGS=()
if [ -n "${FTL_DEVICES:-}" ]; then
  IFS=',' read -ra PARTS <<< "$FTL_DEVICES"
  for part in "${PARTS[@]}"; do
    DEVICE_ARGS+=(--device "$part")
  done
else
  DEVICE_ARGS+=(--device model=q5q,version=34 --device model=shiba,version=34)
fi

# 分離は Orchestrator + clearPackageData (環境変数経由) で CI の
# pm clear 方式と等価にする。動画は明示的に有効化する。
# 終了コードはテスト成否を反映する (失敗時は非0)。
gcloud firebase test android run \
  --project="$PROJECT_ID" \
  --type=instrumentation \
  --app="$APP_APK" \
  --test="$TEST_APK" \
  "${DEVICE_ARGS[@]}" \
  --use-orchestrator \
  --environment-variables clearPackageData=true \
  --record-video \
  --timeout="$TIMEOUT"

echo "結果は Firebase コンソールの Test Lab 履歴、または上記出力の"
echo "結果リンク (Google Cloud Storage) から取得できます。"
