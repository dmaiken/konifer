#!/usr/bin/env bash

set -euo pipefail
shopt -s inherit_errexit

digest_dir=$1
runtime_repo="$REGISTRY/$BASE_IMAGE_NAME"
ci_repo="$REGISTRY/$BASE_CI_IMAGE_NAME"
mapfile -t amd64 < "$digest_dir/amd64.digests"
mapfile -t arm64 < "$digest_dir/arm64.digests"

for arch in amd64 arm64; do
  declare -n digests="$arch"
  if [[ ${#digests[@]} != 2 || ! ${digests[0]} =~ ^sha256:[0-9a-f]{64}$ ||
        ! ${digests[1]} =~ ^sha256:[0-9a-f]{64}$ ]]; then
    echo "Expected verified runtime and CI digests for $arch." >&2
    exit 1
  fi
done

lookup_digest() {
  local ref=$1 result digest
  if result=$(docker buildx imagetools inspect --format '{{json .Manifest}}' "$ref" 2>&1); then
    if digest=$(jq -er '.digest | select(test("^sha256:[0-9a-f]{64}$"))' <<< "$result"); then
      printf '%s\n' "$digest"
    else
      printf 'Unexpected digest for %s: %s\n' "$ref" "$result" >&2
      return 1
    fi
  elif [[ $result != "ERROR: $ref: not found" ]]; then
    printf '%s\n' "$result" >&2
    return 1
  fi
}

stage_index() {
  local repo=$1 amd64_digest=$2 arm64_digest=$3
  local ref="$repo:$STAGING_TAG" digest
  docker buildx imagetools create -t "$ref" "$repo@$amd64_digest" "$repo@$arm64_digest" >&2
  digest=$(lookup_digest "$ref")
  [[ -n $digest ]] || return 1
  docker buildx imagetools inspect --raw "$repo@$digest" | jq -e '
    [.manifests[].platform | select(.os == "linux") | .architecture] | sort == ["amd64", "arm64"]
  ' >/dev/null
  printf '%s\n' "$digest"
}

check_release_tag() {
  local tag=$1 expected=$2 actual
  actual=$(lookup_digest "$tag")
  if [[ -n $actual && $actual != "$expected" ]]; then
    echo "$tag already points at $actual. Choose a new base version." >&2
    return 1
  fi
  printf '%s' "$actual"
}

publish_index() {
  local repo=$1 digest=$2 existing=$3
  local tag="$repo:$VERSION"
  if [[ -z $existing ]]; then
    docker buildx imagetools create -t "$tag" "$repo@$digest"
  fi
  if [[ $(lookup_digest "$tag") != "$digest" ]]; then
    echo "Could not verify the published digest of $tag." >&2
    return 1
  fi
}

runtime_digest=$(stage_index "$runtime_repo" "${amd64[0]}" "${arm64[0]}")
ci_digest=$(stage_index "$ci_repo" "${amd64[1]}" "${arm64[1]}")
runtime_existing=$(check_release_tag "$runtime_repo:$VERSION" "$runtime_digest")
ci_existing=$(check_release_tag "$ci_repo:$VERSION" "$ci_digest")

publish_index "$runtime_repo" "$runtime_digest" "$runtime_existing"
publish_index "$ci_repo" "$ci_digest" "$ci_existing"

runtime_image="$runtime_repo:$VERSION@$runtime_digest"
ci_image="$ci_repo:$VERSION@$ci_digest"
printf 'runtime-image=%s\nci-image=%s\n' "$runtime_image" "$ci_image" >> "$GITHUB_OUTPUT"
printf '## Base image release %s\n\n- Source commit `%s`\n- Runtime `%s`\n- CI `%s`\n' \
  "$VERSION" "$GITHUB_SHA" "$runtime_image" "$ci_image" >> "$GITHUB_STEP_SUMMARY"
