<p align="center">
  <img src="app/src/main/res/mipmap-xxxhdpi/ic_launcher.png" width="108" alt="Arch for Android Icon" />
</p>

<h1 align="center">Arch for Android</h1>

<p align="center">
  デスクトップ並みのタブ管理を、片手のスワイプで。<br />
  Mac 版 Arch に着想を得た、軽量・ネイティブな Android 向け Arc 風ブラウザ。
</p>

<p align="center">
  <strong>日本語</strong> | <a href="README.en.md">English</a> | <a href="README.zh-CN.md">简体中文</a>
</p>

<p align="center">
  <a href="https://github.com/tndd/arch-android/actions/workflows/build.yml"><img src="https://github.com/tndd/arch-android/actions/workflows/build.yml/badge.svg" alt="Build CI" /></a>
  <img src="https://img.shields.io/badge/Android-8.0%2B%20(API%2026)-3DDC84?logo=android&logoColor=white" alt="Android 8.0+" />
  <img src="https://img.shields.io/badge/Kotlin-17-7F52FF?logo=kotlin&logoColor=white" alt="Kotlin" />
  <a href="https://github.com/tndd/arch-android/releases"><img src="https://img.shields.io/badge/Release-latest-0A84FF?logo=github&logoColor=white" alt="Latest Release" /></a>
</p>

---

## 概要

**Arch for Android** は、Android のシステム WebView をベースに構築した Arc スタイルのブラウザです。  
画面端からのスワイプでサイドバーを呼び出し、**スペース・お気に入り・ストック（ピン留め）・フォルダ・コマンドバー**をスマートフォン上でシームレスに扱えます。

> **現在のステータス**: 正式版（`1.0` / パッケージ ID: `ai.muse.archproto`）\
> **動作確認環境**: Android 8.0 (API 26) 以上（実機確認は Galaxy Z Fold）

## 主な機能

- **Arc 風サイドバー & スペース管理**
  - 画面右方向のスワイプでサイドバーを表示し、複数のスペース・お気に入りグリッド・ストック（ピン留め）・フォルダを整理
- **コマンドバー（Arc スタイル）**
  - 新規タブや URL 入力からスペース別のタブ一覧・検索サジェストにすばやくアクセス
  - コマンドバーから左→右スワイプで直前のタブへスムーズに復帰
- **直感的なドラッグ＆ドロップ / スワイプ操作**
  - タブ・フォルダ・お気に入りは長押しすると、その場にメニューが出ます。指を離さずに動かすとメニューが閉じて並び替えになります。長押しせずに動かすと一覧がスクロールします。
  - ストックのタブやタイルが登録したページから移動している時は、メニューの「今のページでピン」で付け直せます。
  - タブ・お気に入り・ストック間のドラッグ移動
  - 画像の送りや横並びのリストなど、ページが横スワイプを使う場所ではページに譲ります。画面の左右端から始めたスワイプはアプリの操作になります
  - 行を右にスワイプするとストックとグリッド、左にスワイプするとアーカイブ
- **履歴ナビゲーション**
  - アドレスピルのスワイプで履歴ページを素早く開閉
  - 履歴とアーカイブは上部のタブで切り替えます。行を右にスワイプして「削除」を押すと、直後に取り消せます。
  - 同じドメインが続いた履歴は1行にまとまります。区切りはドメインやスペースが変わる所と日付で、タップで開きます。まとまりは右スワイプで丸ごと削除できます。検索中とアーカイブはまとめません。
  - 閲覧間隔が10分未満なら日付をまたいでも線が続きます。線と点は閲覧したスペースの色で、色が変わる所はグラデーションになります。記録を始める前の履歴は灰色です。まとまりは二重丸、開いた中の訪問はドーナツ形です。
  - 日付の色は直近最大100日分の件数を比べて青・緑・橙・赤の順に変わり、検索中も元の色を保ちます。同じ件数は同色です。件数が2種類なら青・赤、3種類なら青・緑・赤、4種類以上なら4色を使います。すべて同じ場合は青で表示します。
- **パスキー（WebAuthn）対応**
  - 対応する WebView でブラウザ用 WebAuthn を有効化。パスキーの利用には、認証情報プロバイダによるブラウザの承認や対象アカウントのパスキーが必要。
  - ログイン通知には端末のモデル番号が表示される場合があります。例えば [Samsung の型番表](https://www.samsung.com/jp/support/mobile-devices/about-discontinued-products-for-manufacturer-brand-repair/) で SM-F966Q は Galaxy Z Fold7 です。設定の「端末情報」と照合できます。Arch の通常表示では WebView 標準のユーザーエージェントを使います。
  - モデル番号を変えても [Google パスワード マネージャーのブラウザ承認](https://developer.android.com/identity/sign-in/privileged-apps) は得られません。端末に登録済みの Google アカウントの自動選択、パスキーでの本人確認、サイトの Cookie によるログイン維持はそれぞれ別の仕組みです。
- **広告ブロック & ダークモード**
  - 内蔵リストによる広告ブロック（Google 検索のスポンサー広告も非表示）と、独自の Web ダークモード（ページの色を反転するフィルタ）に対応（どちらもサイト別に切り替え可能）
- **Adaptive Icon 対応**
  - Mac 版 Arch と統一されたアイコンデザインを、Android の各ランチャー形状（円・角丸四角など）に最適化して収録

## インストール・更新

起動スモークテストを通過した APK が、`main` への push ごとに、版 1.1.N（Nはv1.0.346以降のmainの第一親の件数、versionCodeは全コミット数）のタグ `v1.1.N` と正式リリースを GitHub Releases に自動作成し、`arch-1.1.N.apk` を公開します。版ごとの APK は残り、リリースには変更点・APK の SHA256・ビルド元コミットが記録されます。

### 方法 1：直接ダウンロード（手軽）
1. スマートフォンで [Releases ページ](https://github.com/tndd/arch-android/releases) の最新リリース（Latest）を開く
2. `arch-<版>.apk` をダウンロードしてタップし、インストール（ZIP 解凍は不要）

### 方法 2：Obtainium で自動更新通知（おすすめ）
Android アプリ [Obtainium](https://github.com/ImranR98/Obtainium) にこのリポジトリ URL（`https://github.com/tndd/arch-android`）を登録すると、新ビルドの通知とワンタップでの上書き更新ができます。  
CI ビルドは共有 debug 鍵で署名されているため、既存のアプリデータを維持したまま上書きインストールできます。

> [!NOTE]
> プライベートリポジトリとして利用する場合は、Obtainium の設定に読み取り専用の GitHub Personal Access Token (PAT) を登録してください。

## 開発・ビルド

### 必要環境
- JDK 17
- Android SDK（`compileSdk 34` / `minSdk 26`）
- Gradle（同梱の `./gradlew` を使用）

### ローカルビルド

```bash
./gradlew assembleDebug
```

生成される APK：`app/build/outputs/apk/debug/app-debug.apk`

エミュレーターまたは接続中の実機へ上書きインストール：

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

### CI / テストパイプライン

[.github/workflows/build.yml](.github/workflows/build.yml) により、push / PR ごとに自動実行します。PR では `assemble` だけを動かし、残りは `main` への push と手動実行で動かします。画面テストは、マージ前にローカルで変更に関係するものを `bash scripts/run-local-tests.sh 1 Arch5021 テスト名の一部...` で確認し、全件はマージ後の CI で確認します。

| ジョブ | 内容 |
| :--- | :--- |
| `assemble` | Gradle で単体テストと両 APK のビルドを1回実行し、版情報・署名・SHA-256 を検証 |
| `instrumentation` | 独立した API 34 エミュレーター5台で全計測テストを分担。各 APK の SHA-256、起動、テスト ID と JUnit 結果を検証 |
| `build` | 5分割の結果を全件照合し、検証済み APK を成果物として公開 |
| `release` | 全検証に合格した同一の署名済み APK だけを公開。PR では実行せず、古い main の実行は公開せず、公開済みの版は再実行しても重複しない |

> [!TIP]
> Gradle デーモンを起動できない環境向けの予備パイプライン（`aapt2 → kotlinc → d8 → zipalign → apksigner`）として [manual-build.sh](manual-build.sh) も同梱しています。利用手順はスクリプト冒頭のコメントを参照してください。

## プロジェクト構成

```text
app/src/main/
├── AndroidManifest.xml
├── java/ai/muse/archproto/
│   ├── MainActivity.kt                       # 起動・ライフサイクル・戻る操作
│   ├── MainActivity*.kt                      # 画面ごとの表示と操作（サイドバー、コマンドバー、設定、履歴、ドラッグなど）
│   ├── UiParts.kt / ThemePalette.kt          # 画面共通の部品・寸法・配色
│   ├── BrowserState*.kt / StateStore.kt      # タブ / スペース / お気に入り / 履歴の状態と保存
│   ├── CommandSearch.kt                      # コマンドバーの検索・サジェスト処理
│   ├── WebViewPoolManager.kt / Tab*Client.kt # WebView の管理とページからの通知
│   ├── AdBlocker.kt / WebDarkModeEngine.kt   # 広告ブロックと Web ページの暗色化
│   ├── Media*.kt / PipMediaController.kt     # 動画・音楽のバックグラウンド再生と小窓表示
│   └── FaviconCache.kt                       # ファビコンの取得・キャッシュ
└── res/
    ├── drawable/            # Adaptive Icon 背景
    ├── mipmap-anydpi-v26/   # Adaptive Icon 定義
    └── mipmap-*/            # 各解像度のアプリアイコン
```
