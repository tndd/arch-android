# Arch for Android（試作）

Mac 版 Arch のサイドバー（スペース・ピン留め・フォルダ・お気に入り）を
Android のシステム WebView の殻に載せた試作ブラウザ。
右向きスワイプでサイドバーが現れ、PC 版並みのタブ管理をスマホで
完結させることを狙っている。

現在は試作系列（0.1-prototype）で、動作確認は Galaxy Z Fold 実機のみ。
広告ブロック（内蔵リストのみ）とダークモード（Android 標準の暗色化）を含む。
タブ一覧のドラッグ＆ドロップは RecyclerView＋ItemTouchHelper で実装している。

## ビルド

正は Gradle＋GitHub Actions。push／PR のたびに CI が
`./gradlew assembleDebug` で APK をビルドし、エミュレータで
起動スモークテスト（インストールして起動し、起動直後に落ちない
こと）まで確認する。APK は Actions の artifact から取得する。
署名は CI が Secrets から復元する共有 debug 鍵で行うため、
手動ビルドの APK と上書きインストール互換がある。

## 配布・インストール

`main` への push ごとに起動スモークテストを通過した APK が
GitHub Releases の `latest` プレリリースに `arch-proto-debug.apk`
として自動アップロードされる（`v*` タグの push ではそのタグの
リリースを作成する）。

- **直接インストール**: Releases ページの `latest` から `arch-proto-debug.apk` を開いてインストールする（ZIP 解凍不要）。
- **自動更新通知（任意）**: Android アプリ [Obtainium](https://github.com/ImranR98/Obtainium) にこのリポジトリを登録すると、新しいビルドを通知・ワンタップ更新できる。

通常環境のローカルでは:

    ./gradlew assembleDebug

依存は AndroidX RecyclerView のみ（推移的依存は Gradle が解決する）。

Gradle デーモンが使えない環境（作者のビルド VM では loopback の
事情でデーモンが起動しない）向けに、手動パイプライン
（aapt2 → kotlinc → d8 → zipalign → apksigner）の `manual-build.sh`
も残しているが、こちらは予備という位置づけ。その場合は AndroidX の
AAR を展開した `app/libs-manual/` が別途必要になる（手順はスクリプト
冒頭のコメント参照）。この VM では Gradle が動かないため、検証は
push → CI の結果が正になる。

## 版の履歴について

過去版のソースは版ごとに残しておらず、上書きで開発してきた。
版ごとの変更履歴の正本は作者の手元にある BUILD-REPORT.md で、
このリポジトリには含めていない。
