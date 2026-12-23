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

> **現在のステータス**: 試作系列（`0.1-prototype` / パッケージ ID: `ai.muse.archproto`）  
> **動作確認環境**: Android 8.0 (API 26) 以上（実機確認は Galaxy Z Fold）

## 主な機能

- **Arc 風サイドバー & スペース管理**
  - 画面右方向のスワイプでサイドバーを表示し、複数のスペース・お気に入りグリッド・ストック（ピン留め）・フォルダを整理
- **コマンドバー（Arc スタイル）**
  - 新規タブや URL 入力からスペース別のタブ一覧・検索サジェストにすばやくアクセス
  - コマンドバーから左→右スワイプで直前のタブへスムーズに復帰
- **直感的なドラッグ＆ドロップ / スワイプ操作**
  - `RecyclerView` + `ItemTouchHelper` によるタブの並び替え
  - タブ・お気に入り・ストック間のドラッグ移動
  - 行スワイプアクションによるピン留め・名前変更・アーカイブ
- **履歴ナビゲーション**
  - アドレスピルのスワイプで履歴ページを素早く開閉
- **パスキー（WebAuthn）対応**
  - `androidx.webkit` と Android Credential Manager により、WebView 内でのパスキー認証に対応
- **広告ブロック & ダークモード**
  - 内蔵リストによる広告ブロックと、Android 標準の暗色化に対応
- **Adaptive Icon 対応**
  - Mac 版 Arch と統一されたアイコンデザインを、Android の各ランチャー形状（円・角丸四角など）に最適化して収録

## インストール・更新

起動スモークテストを通過した APK が、`main` への push ごとに GitHub Releases の `latest` プレリリースへ `arch-proto-debug.apk` として自動公開されます（`v*` タグを push した場合はタグ名でリリースを作成）。

### 方法 1：直接ダウンロード（手軽）
1. スマートフォンで [Releases ページ](https://github.com/tndd/arch-android/releases) の **`latest`** を開く
2. `arch-proto-debug.apk` をダウンロードしてタップし、インストール（ZIP 解凍は不要）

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

[.github/workflows/build.yml](.github/workflows/build.yml) により、push / PR ごとに以下を自動実行します。

| ジョブ | 内容 |
| :--- | :--- |
| `build` | `./gradlew assembleDebug` で APK をビルド（共有 debug 鍵で署名） |
| `smoke` | エミュレーター上でインストール・起動し、起動直後にクラッシュしないことを検証 |
| `gestures` | UiAutomator によるジェスチャー E2E テスト（スワイプ・ドラッグ＆ドロップ・履歴・ストック操作）を実行 |
| `release` | `build` / `smoke` 通過後に APK を GitHub Releases へ自動アップロード（PR 除く） |

> [!TIP]
> Gradle デーモンを起動できない環境向けの予備パイプライン（`aapt2 → kotlinc → d8 → zipalign → apksigner`）として [manual-build.sh](manual-build.sh) も同梱しています。利用手順はスクリプト冒頭のコメントを参照してください。

## プロジェクト構成

```text
app/src/main/
├── AndroidManifest.xml
├── java/ai/muse/archproto/
│   ├── MainActivity.kt      # UI・WebView・ジェスチャー制御
│   ├── BrowserState.kt      # タブ / スペース / お気に入り / 履歴の状態管理
│   ├── CommandSearch.kt     # コマンドバーの検索・サジェスト処理
│   └── FaviconCache.kt      # ファビコンの取得・キャッシュ
└── res/
    ├── drawable/            # Adaptive Icon 背景
    ├── mipmap-anydpi-v26/   # Adaptive Icon 定義
    └── mipmap-*/            # 各解像度のアプリアイコン
```
