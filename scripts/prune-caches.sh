#!/usr/bin/env bash
# 24時間使われていない AVD と Gradle の Actions キャッシュを削除する。
# ランナーイメージの切り替え中は新旧の AVD が両方使われるため、
# 「現在のキー以外を全部消す」ではなく最終アクセス日時で判断する。
set -euo pipefail
stale="$(gh api --paginate "repos/$GH_REPO/actions/caches?per_page=100" --jq \
  '.actions_caches[]
   | select((.key | test("^(avd|gradle)-")) and .last_accessed_at < (now - 86400 | todate))
   | "\(.id) \(.last_accessed_at) \(.key)"')"
while read -r id accessed key; do
  [[ -n "$id" ]] || continue
  echo "Deleting $key (last used $accessed)"
  # 一覧の取得後に GitHub 側で追い出された場合は失敗にしない。
  gh api -X DELETE "repos/$GH_REPO/actions/caches/$id" ||
    echo "::warning::Could not delete cache $id"
done <<<"$stale"
