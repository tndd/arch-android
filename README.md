# Arch for Android（試作）

Mac 版 Arch のサイドバー（スペース・ピン留め・フォルダ・お気に入り）を
Android のシステム WebView の殻に載せた試作ブラウザ。
右向きスワイプでサイドバーが現れ、PC 版並みのタブ管理をスマホで
完結させることを狙っている。

現在は試作系列（0.1-prototype）で、動作確認は Galaxy Z Fold 実機のみ。
広告ブロック（内蔵リストのみ）とダークモード（Android 標準の暗色化）を含む。
タブ一覧のドラッグ＆ドロップは RecyclerView＋ItemTouchHelper で実装している。

## ビルド

通常環境では Gradle:

    ./gradlew assembleDebug

依存は AndroidX RecyclerView のみ。

Gradle デーモンが使えない環境向けに、手動パイプライン
（aapt2 → kotlinc → d8 → zipalign → apksigner）の `manual-build.sh`
も用意している。その場合は AndroidX の AAR を展開した
`app/libs-manual/` が別途必要になる（手順はスクリプト冒頭のコメント参照）。

## 版の履歴について

過去版のソースは版ごとに残しておらず、上書きで開発してきた。
版ごとの変更履歴の正本は作者の手元にある BUILD-REPORT.md で、
このリポジトリには含めていない。
