#!/usr/bin/env bash

set -euo pipefail

readonly branch=automation/konifer-base-images
readonly title="Bump Konifer base images to $VERSION"
readonly ci_pin=.github/konifer-base-ci.txt

is_newer() {
  local current=$1 candidate=$2
  # The bootstrap commit tag precedes numbered releases.
  [[ $current =~ ^[0-9]+\.[0-9]+\.[0-9]+$ && $current != "$candidate" ]] &&
    [[ $(printf '%s\n%s\n' "$current" "$candidate" | sort -V | tail -n 1) == "$current" ]]
}

main_pins=$(bash scripts/read-base-image-pins.sh)
main_version=$(sed -n 's/^version=//p' <<< "$main_pins")
if is_newer "$main_version" "$VERSION"; then
  echo "main already uses a newer base version ($main_version)."
  exit 0
fi

sed -i "s|^ARG BASE_IMAGE=.*$|ARG BASE_IMAGE=$RUNTIME_IMAGE|" Dockerfile
printf '%s\n' "$CI_IMAGE" > "$ci_pin"
new_pins=$(bash scripts/read-base-image-pins.sh)
[[ $(sed -n 's/^version=//p' <<< "$new_pins") == "$VERSION" ]]

if git diff --quiet -- Dockerfile "$ci_pin"; then
  echo "main already uses these base image pins."
  exit 0
fi
if [[ $main_version == "$VERSION" ]]; then
  echo "main already pins $VERSION to a different digest pair." >&2
  exit 1
fi

remote_branch=$(git ls-remote --heads origin "refs/heads/$branch")
remote_sha=${remote_branch%%$'\t'*}
if [[ -n $remote_sha ]]; then
  git fetch --no-tags origin "$remote_sha"
  pending_pin=$(git show "$remote_sha:$ci_pin")
  pending_version=${pending_pin#ghcr.io/dmaiken/konifer-base-ci:}
  pending_version=${pending_version%%@*}
  if is_newer "$pending_version" "$VERSION"; then
    echo "The pending PR already targets a newer version ($pending_version)."
    exit 0
  fi
fi

if [[ -z $remote_sha ]] || ! git diff --quiet "$remote_sha" --; then
  git -c user.name='Konifer Base Release' -c user.email='konifer-base-release@users.noreply.github.com' \
    commit -m "$title" -- Dockerfile "$ci_pin"
  git push --force-with-lease="refs/heads/$branch:$remote_sha" origin "HEAD:refs/heads/$branch"
fi

body=$(printf 'Pins both Konifer base images to release %s.\n\n- Runtime `%s`\n- CI `%s`\n- Source commit `%s`\n- [Base release workflow](%s/%s/actions/runs/%s)\n' \
  "$VERSION" "$RUNTIME_IMAGE" "$CI_IMAGE" "$GITHUB_SHA" "$GITHUB_SERVER_URL" "$GITHUB_REPOSITORY" "$GITHUB_RUN_ID")
existing_pr=$(gh api --method GET "repos/$GITHUB_REPOSITORY/pulls" \
  -f state=open -f base=main -f head="${GITHUB_REPOSITORY%%/*}:$branch" --jq '.[0].number // empty')
if [[ -n $existing_pr ]]; then
  gh api --method PATCH "repos/$GITHUB_REPOSITORY/pulls/$existing_pr" \
    -f title="$title" -f body="$body" --jq .html_url
else
  gh pr create --base main --head "$branch" --title "$title" --body "$body"
fi
