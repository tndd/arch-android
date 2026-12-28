#!/usr/bin/env bash
# 検証済み APK を版ごとの正式リリースとして公開する。冪等で、古い実行は何もしない。
# 必要な環境変数: GH_TOKEN GH_REPO SHA RUN_URL APK_CODE APK_VERSION EXPECTED_APP_SHA
set -euo pipefail

SRC=apk/app-debug.apk
printf '%s  %s\n' "$EXPECTED_APP_SHA" "$SRC" | sha256sum --check --strict

VERSION="${APK_VERSION%% *}"            # 例: 1.1.1
[[ "$VERSION" =~ ^1\.1\.([1-9][0-9]*)$ ]] || { echo "::error::不正な版: $APK_VERSION"; exit 1; }
[[ "$APK_CODE" =~ ^[0-9]+$ ]] && (( APK_CODE > 346 )) || exit 1
[[ "$APK_VERSION" == *" (${SHA::7})" ]] || { echo "::error::APK がコミット $SHA を示していない"; exit 1; }
TAG="v$VERSION"
ASSET="arch-$VERSION.apk"
cp "$SRC" "apk/$ASSET"

# 直列化された job の中で、main の先頭がこのコミットか確認する(逆順公開の防止)
MAIN_SHA="$(gh api "repos/$GH_REPO/git/ref/heads/main" --jq .object.sha)"
if [[ "$MAIN_SHA" != "$SHA" ]]; then
  echo "main は $MAIN_SHA に進んでいるため公開しない"
  exit 0
fi

# すでに公開済みなら、同じコミット・同じ APK であることだけ確認する
if gh release view "$TAG" >/dev/null 2>&1; then
  TAG_SHA="$(gh api "repos/$GH_REPO/commits/$TAG" --jq .sha)"
  [[ "$TAG_SHA" == "$SHA" ]] || { echo "::error::$TAG は $TAG_SHA を指しており $SHA と異なる"; exit 1; }
  mkdir -p existing
  gh release download "$TAG" --pattern "$ASSET" --dir existing --clobber
  printf '%s  %s\n' "$EXPECTED_APP_SHA" "existing/$ASSET" | sha256sum --check --strict
  echo "$TAG は公開済みで内容も一致"
else
  # より新しい版がすでに最新なら公開しない(単調増加の保証)
  PREV_TAG="$(gh release list --exclude-drafts --exclude-pre-releases --limit 100 --json tagName --jq '[.[].tagName | select(test("^v[0-9]+[.][0-9]+[.][0-9]+$"))] | max_by(.[1:] | split(".") | map(tonumber)) // ""')"
  if [[ -n "$PREV_TAG" ]]; then
    if [[ "$(printf '%s\n' "$TAG" "$PREV_TAG" | sort -V | tail -1)" == "$PREV_TAG" ]]; then
      echo "最新版 $PREV_TAG 以上のため公開しない"
      exit 0
    fi
  fi

  # 孤立タグ(前回の失敗など)がある場合は同じコミットを指すことを確認して再利用
  TARGET_ARGS=(--target "$SHA")
  if EXISTING_SHA="$(gh api "repos/$GH_REPO/commits/$TAG" --jq .sha 2>/dev/null)"; then
    [[ "$EXISTING_SHA" == "$SHA" ]] || { echo "::error::タグ $TAG が別コミットを指している"; exit 1; }
    TARGET_ARGS=(--verify-tag)
  fi

  # 前回リリースからの変更点
  NOTES_ARGS=(-f tag_name="$TAG" -f target_commitish="$SHA")
  [[ -n "$PREV_TAG" ]] && NOTES_ARGS+=(-f previous_tag_name="$PREV_TAG")
  CHANGES="$(gh api -X POST "repos/$GH_REPO/releases/generate-notes" "${NOTES_ARGS[@]}" --jq .body)"
  {
    echo "## ビルド情報"
    echo
    echo "- 版: \`$APK_VERSION\` (versionCode $APK_CODE)"
    echo "- ビルド元コミット: $SHA"
    echo "- 実行: $RUN_URL"
    echo "- APK: \`$ASSET\`"
    echo "- APK SHA256: \`$EXPECTED_APP_SHA\`"
    echo
    echo "起動スモークテスト・全計測テストを通過した、署名済み debug APK です。"
    echo
    echo "$CHANGES"
  } > notes.md

  gh release create "$TAG" "apk/$ASSET" "${TARGET_ARGS[@]}" \
    --title "Arch $VERSION" --notes-file notes.md --latest
  echo "$TAG を公開"
fi

# 旧運用のローリング `latest`(プレリリースとタグ)を撤去する。試作履歴 prototype-history は保持
if gh release view latest >/dev/null 2>&1; then
  gh release delete latest --cleanup-tag --yes
fi
