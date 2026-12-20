#!/usr/bin/env bash
# 実機テストの主経路: Developer Device Platform (DDP) の Device Run で
# 計装テスト一式 (GestureJourneyTest) を実機で走らせ、結果物
# (動画・JUnit XML・logcat・セッション詳細) を手元に取り戻す。
#
# GitHub Actions のエミュレータ (build.yml の gestures ジョブ) が
# 「状態が正しいか」を判定するのに対し、こちらは実機の動画まで
# 含めて「どう見えたか」を判定するための経路。テスト一式そのものは
# 標準の計装テストのままで、DDP の後継・他プラットフォームにも
# そのまま持ち運べる。このスクリプトは gcloud 呼び出しの薄い殻。
#
# 前提 (詳細は FIREBASE-SETUP.md):
#   - 課金が有効な Google Cloud プロジェクトがあり、Device Run API
#     (devicerun.googleapis.com) 等が有効化済み
#   - gcloud に beta コンポーネントが入っている
#     (gcloud components install beta)
#   - 認証済み (人なら gcloud auth login、CI ならサービスアカウント)
#
# 使い方:
#   GCP_PROJECT_ID=<project> ./run-device-run.sh
#
# 環境変数で差し替え可能:
#   GCP_PROJECT_ID          (必須) 対象プロジェクト
#   DEVICES                 カタログ ID のカンマ区切り (既定: q5q-34,shiba-34)
#   APP_APK / TEST_APK      APK のパス (無ければ Gradle でビルドする)
#   INSTRUMENTATION_TIMEOUT 実行上限 (既定: 45m、指定可能範囲 1m〜3h)
#   DEVICERUN_BUCKET        結果バケット名 (既定: <project>-devicerun)
#   RESULTS_DIR             結果の保存先 (既定: device-run-results/<日時>)
#
# 終了コード: セッションの resultType を session.json から読み、
# 全ジョブ PASSED のときだけ 0。device-run の submit はテストが
# 落ちても終了コード 0 になりうるため、終了コードでは判定しない。
set -euo pipefail

PROJECT_ID="${GCP_PROJECT_ID:?GCP_PROJECT_ID を設定してください (FIREBASE-SETUP.md 参照)}"
DEVICES="${DEVICES:-q5q-34,shiba-34}"
APP_APK="${APP_APK:-app/build/outputs/apk/debug/app-debug.apk}"
TEST_APK="${TEST_APK:-app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk}"
TIMEOUT="${INSTRUMENTATION_TIMEOUT:-45m}"
BUCKET="${DEVICERUN_BUCKET:-${PROJECT_ID}-devicerun}"
RESULTS_DIR="${RESULTS_DIR:-device-run-results/$(date +%Y%m%d-%H%M%S)}"

cd "$(dirname "$0")"

if [ ! -f "$APP_APK" ] || [ ! -f "$TEST_APK" ]; then
  echo "APK が無いのでビルドします: $APP_APK / $TEST_APK"
  ./gradlew assembleDebug assembleDebugAndroidTest
fi

mkdir -p "$RESULTS_DIR"
echo "結果の保存先: $RESULTS_DIR"

# テスト分離は AndroidX Test Orchestrator + clearPackageData=true で行う。
# CI のエミュレータ経路がメソッドごとに pm clear を挟むのと等価な分離を、
# DDP 側の正式な仕組みで得るための指定 (公式の計装テストガイド参照)。
SUBMIT_OUT="$(gcloud beta device-run sessions submit instrumentation \
  --project="$PROJECT_ID" \
  --device="$DEVICES" \
  --target-app="$APP_APK" \
  --test="$TEST_APK" \
  --orchestrator-version=auto \
  --additional-test-options=clearPackageData=true \
  --video=always \
  --instrumentation-timeout="$TIMEOUT" \
  --labels=app=arch-android,suite=gestures \
  --async 2>&1 | tee "$RESULTS_DIR/submit.log")"

SESSION_ID="$(printf '%s' "$SUBMIT_OUT" | grep -oE 'session-[A-Za-z0-9_-]+' | head -n 1 || true)"
if [ -z "$SESSION_ID" ]; then
  echo "セッション ID を submit の出力から取り出せませんでした。$RESULTS_DIR/submit.log を確認してください。" >&2
  exit 1
fi
echo "セッション: $SESSION_ID"
echo "結果フォルダ: https://console.cloud.google.com/storage/browser/$BUCKET/automation/sessions/$SESSION_ID/"

gcloud beta device-run sessions wait "$SESSION_ID" --project="$PROJECT_ID"

gcloud beta device-run sessions describe "$SESSION_ID" --full \
  --project="$PROJECT_ID" | tee "$RESULTS_DIR/session.txt"
gcloud beta device-run sessions describe "$SESSION_ID" --full --format=json \
  --project="$PROJECT_ID" > "$RESULTS_DIR/session.json"

# 結果物一式 (デバイスごとのフォルダ、動画、junit.xml、logcat 等) を
# バケットから手元へコピーする。
gcloud storage cp -r "gs://$BUCKET/automation/sessions/$SESSION_ID" "$RESULTS_DIR/artifacts"

# 判定: session.json 内の resultType を全部拾い、FAILED / ERROR /
# TIMED_OUT / CANCELLED が1つでもあれば失敗、PASSED が1つも
# 無ければ「テストが実行されていない」として失敗にする。
python3 - "$RESULTS_DIR/session.json" <<'PYEOF'
import json, sys

with open(sys.argv[1]) as f:
    doc = json.load(f)

results = []
def walk(node):
    if isinstance(node, dict):
        for key, value in node.items():
            if key == "resultType" and isinstance(value, str):
                results.append(value)
            else:
                walk(value)
    elif isinstance(node, list):
        for item in node:
            walk(item)
walk(doc)

bad = [r for r in results if r in ("FAILED", "ERROR", "TIMED_OUT", "CANCELLED")]
print("resultType 一覧:", results)
if bad:
    print("失敗したジョブ/実行があります:", bad)
    sys.exit(1)
if "PASSED" not in results:
    print("PASSED が1つもありません (テストが実行されていない可能性)。session.json を確認してください。")
    sys.exit(1)
print("全ジョブ PASSED")
PYEOF

echo "完了: $RESULTS_DIR (動画は artifacts/ 配下のデバイスごとのフォルダ内)"
