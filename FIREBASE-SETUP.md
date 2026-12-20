# 実機テスト（Developer Device Platform）のセットアップ

計装テスト一式（`GestureJourneyTest`）を、GitHub Actions のエミュレータ
だけでなく実機でも走らせ、**動画・スクリーンショット相当の記録・ログを
取り戻して「どう見えたか」を判定できる**ようにするための受け皿。
この文書は、本人が Google アカウント側で行う最小手順と、前提の整理。

## 経路の整理

- **主経路は Developer Device Platform（DDP）の Device Run**
  （`gcloud beta device-run`）。入口は `run-device-run.sh`、
  GitHub Actions では手動起動の `device-run` ワークフロー。
- Firebase Test Lab（`gcloud firebase test`）は**フォールバック**。
  入口は `run-testlab.sh`。Test Lab は **2027-09-30 に終了予定**で、
  後継が DDP（公式の廃止 FAQ・移行ガイドによる）。
- テスト一式は標準の計装テストのままにしてあり、実行基盤の都合は
  gcloud 呼び出しの薄い殻（この2スクリプト）に閉じ込めている。
  基盤が替わってもテスト側は持ち運べる。
- 対話的に実機を触る用途（Android Device Streaming）も DDP の
  機能として継続する。自動実行は Device Run、対話は Streaming、
  という役割分担。

DDP はプレビュー段階であり、`gcloud beta device-run` のコマンドや
結果 JSON の形は予告なく変わりうる。この文書とスクリプトは
2026-12-20 時点の公式ドキュメントで確認した範囲で書いてあり、
確認できなかった点は末尾に明記した。

## 料金の前提

公式料金ページ（https://cloud.google.com/products/developer-device-platform）
と移行 FAQ による:

- 移行 FAQ では **2027-04-30 まで Test Lab と同額に価格マッチ**。
- プレビュー中の従量単価: 実機 Device Run **$0.083/分**、
  Device Streaming $0.15/分、エミュレータ $0.017/分。
  秒単位の課金で最低1分。
- **2027年4月以降の標準料金: 実機 $0.20/分、エミュレータ $0.06/分**。
  デバイススロットの月額サブスクリプション（実機 $250、エミュレータ
  $200）も始まる。今の使い方（手動で時々2台）なら従量のままが安い。
- Google AI Pro 加入に含まれる Google Developer Program Premium の
  **月 $10 の Google Cloud クレジット**は、この請求にも充当できる。

目安: 2台×20分の実行は、価格マッチ期間中は実機レート換算で
約 $3.3、標準料金では約 $8。手動起動のみで自動実行はしない。

## 本人がやる手順（最小）

アカウント側の操作は本人の Google サインインが要るため、ここだけは
本人の作業。所要は一度きり。

1. **Google Cloud プロジェクトを作り、課金を有効にする。**
   https://console.cloud.google.com/ でプロジェクトを作成し、
   請求先アカウントをリンクする。DDP は課金が有効なプロジェクトが
   必須（Quickstart の前提）。
2. **API を有効化する。** 手元の端末で gcloud を入れて
   （未導入なら https://docs.cloud.google.com/developer-device-platform/quickstart
   の手順で）、次を実行する:
   ```
   gcloud config set project <プロジェクトID>
   gcloud services enable devicerun.googleapis.com devicestreaming.googleapis.com testing.googleapis.com
   ```
   （Quickstart の有効化コマンドは devicestreaming と testing を挙げ、
   概要ページは Device Run API `devicerun.googleapis.com` の有効化を
   求めるため、3つまとめて有効化する。）
   gcloud の beta コンポーネントも入れる:
   ```
   gcloud components install beta
   gcloud components update
   ```
3. **CI 用サービスアカウントを作り、キー JSON を発行する。**
   コンソールの「IAM と管理 > サービスアカウント」で作成し、
   次のロールを付ける（Quickstart の Required roles より）:
   - `roles/devicerun.admin`（Device Run Admin）
   - `roles/serviceusage.serviceUsageConsumer`
   - `roles/storage.objectUser`（結果バケットへの書き込み用）
   - `roles/viewer`
   その後「キー > 鍵を追加 > 新しい鍵を作成 > JSON」で鍵を発行し、
   ダウンロードした JSON を控える。**鍵はリポジトリに入れない。**
4. **GitHub Secrets に登録する。** リポジトリ `tndd/arch-android` の
   Settings > Secrets and variables > Actions に:
   - `GCP_PROJECT_ID` … 手順1のプロジェクト ID
   - `GCP_SA_KEY` … 手順3の JSON の中身そのまま
   （`DEBUG_KEYSTORE_BASE64` は build.yml 用に登録済みの想定。
   未登録なら併せて登録する。）
5. （任意）初回の動作確認として、手元で次が返ることを見る:
   ```
   gcloud beta device-run devices list --filter="platform=ANDROID"
   ```

ここまで終われば、あとは Actions の `device-run` ワークフローを
手動実行するか、手元で `GCP_PROJECT_ID=<ID> ./run-device-run.sh`
を実行すれば実機テストが回る。

## デバイスマトリクス

DDP のデバイスカタログ（2026-12-20 に
https://docs.cloud.google.com/developer-device-platform/device-run/device-catalog
で確認）から、API 34（このアプリの targetSdk・CI エミュレータと同水準）
で揃えた2台を既定にしている:

| カタログ ID | 機種 | 役割 |
|---|---|---|
| `q5q-34` | Samsung Galaxy Z Fold5 | Fold 系の代表。本人の Fold7 に最も近い現行カタログ機（Fold7 自体はカタログに無い） |
| `shiba-34` | Google Pixel 8 | 基準になる Pixel 系 |

代替: Fold6 の `q6q-34`、Pixel Fold の `felix-34` もカタログにある。
カタログは入れ替わるため、実行前に
`gcloud beta device-run devices list` で実在と `PRODUCTS` 欄に
`Automation` が含まれることを確認すること。スクリプトの `DEVICES`
環境変数（ワークフローでは入力欄）で差し替えできる。

## テストの分離方式

CI のエミュレータ経路は、テストごとに `pm clear` を外側から挟んで
シード状態に戻している。DDP では同等の分離を **AndroidX Test
Orchestrator + `clearPackageData=true`** で得る
（`--orchestrator-version=auto --additional-test-options=clearPackageData=true`、
公式の計装テストガイドの指定）。万一 Orchestrator の相性が出たら、
`--test-targets` でメソッド単位に分けて複数セッションにするのが
逃げ道（スクリプトの改造が必要）。

## 結果の取り戻し方

- 結果物は `gs://<プロジェクトID>-devicerun/automation/sessions/<セッションID>/`
  に、デバイスごとのフォルダで置かれる（junit.xml、logcat、動画など）。
- `run-device-run.sh` は完了後にそのフォルダ一式を
  `device-run-results/<日時>/artifacts/` へコピーし、セッション詳細を
  `session.json` / `session.txt` に残す。ワークフロー経由では
  artifact `device-run-results` として取得できる。
- 画面の記録は `--video=always` で常時録画している。ジェスチャーの
  見た目の判定はこの動画で行う。

## Robo クロールについて

Test Lab の Robo テストに相当する機能は、**DDP 側に現時点で無い**
（device-run の submit 種別は instrumentation / xctest /
android-executable のみ。公式の移行ガイドでも Robo は移行対象に
挙がっていない）。Robo が必要になった場合は、終了までの間
Test Lab 側に残る。現行の計装テスト一式には影響しない。

## フォールバック: Firebase Test Lab

DDP 側の障害時などに使う。追加で要るアカウント側の作業:

1. 同じプロジェクトを **Firebase プロジェクトとして追加**する
   （https://console.firebase.google.com/ で「プロジェクトを追加」→
   既存の Google Cloud プロジェクトを選択）。
2. API を2つ有効化する: **Cloud Testing API**
   （`testing.googleapis.com`、DDP 手順で有効化済み）と
   **Cloud Tool Results API**（`toolresults.googleapis.com`）。
   （公式の Test Lab CI ドキュメント
   https://firebase.google.com/docs/test-lab/android/continuous の要件。）
3. 実行は `GCP_PROJECT_ID=<ID> ./run-testlab.sh`。サービスアカウントは
   DDP 用と同じもので足りる見込みだが、権限不足で落ちる場合は
   Test Lab 用のロール追加が要る（未検証の点として残す）。
4. 型番は Test Lab 側カタログで別管理のため、実行前に
   `gcloud firebase test android models list` で確認すること。

## 未確認事項（プレビューゆえに実物で確かめる点）

- スクリプトの成否判定は `sessions describe --full --format=json` の
  `resultType` を読む方式にした（submit の終了コードはテスト失敗でも
  0 になりうるため）。JSON の正確な形は初回実行時に実物で確認する。
- 動画ファイルの正確なファイル名と配置は未確認（結果フォルダ一式を
  取り戻す作りなので、配置が変わっても判定には使える）。
- Fold の開閉状態（開いた状態での実行）を device-run のフラグで
  指定できるかは未確認。既定はデバイスの標準状態で実行される。
- DDP のコンソール上の結果画面は現時点で無く、結果確認は
  Cloud Storage と CLI が正（Patrol の解説等でも同旨）。
