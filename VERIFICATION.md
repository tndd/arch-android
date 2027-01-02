# Android 検証

- #42 は変更前に内側の下端で変位 0 を再現。修正後は同じテストで途中の進行、上下端の変位と復帰を確認。Pixel 6 API 35 で Arena の実ページもフッターまで到達し、両端で復帰。Fold は未確認。
- #55 は #45・#47・#48・#49 を再点検。実 APK の版名照合、実 UI 操作、独立した保存前の期待値、テスト ID と JUnit XML の照合を追加。第三者レビューと手動ビルド全工程は未実施。
- 計測テストを追加したら scripts/instrumentation.txt も更新し、主要な操作なら scripts/instrumentation-core.txt にも足す。全件実行は専用エミュレーターで行い、各テスト前にアプリデータを消去する。
- PR の CI は画面テストを動かさないため、マージ前に `bash scripts/run-local-tests.sh [台数] [AVD名]` で全件を流す。開発の途中は `bash scripts/run-local-tests.sh 3 Arch5021 @core` で主要な操作(scripts/instrumentation-core.txt)を流すか、後ろにテスト名の一部を並べて関係するものだけを流す。両方を並べてもよい。指定の AVD を読み取り専用で複数起動して分担し、画面は一覧の高さを CI にそろえた小画面にする(`SCREEN=native` で AVD 本来の画面)。空いているポートを自動で選び、ログも実行ごとに分けるので、他のプロジェクトや別の worktree の実行と同時に流せる。起動したエミュレーターだけを終了時に停止する。
- #64 の Cookie 保存テストは Node.js 22.4 以降と WebView のデバッグが有効な専用エミュレーターで行う。修正版をインストール後、同じ署名で版番号が大きい APK を用意して `ANDROID_SERIAL=emulator-5554 node scripts/check-cookie-update.mjs 更新先.apk` を実行する。シリアルは環境に合わせる。テスト専用ドメインに期限付き Cookie を設定し、ホームに戻って 2 秒後の強制停止と上書き更新でそれぞれ値を確認する。
- CI は SDK とアプリ未インストールの AVD スナップショットをランナーイメージの版ごとに保存し、テスト後の状態をキャッシュしない。Gradle のタスク出力キャッシュを有効にし、単体・計測テストは各 CI で実行する。
