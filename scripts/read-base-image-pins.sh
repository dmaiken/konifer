#!/usr/bin/env bash

set -euo pipefail

# A commit tag identifies the pair published before versioned base releases.
version='((0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)|[0-9a-f]{40})'
digest='sha256:[0-9a-f]{64}'
runtime_image=$(sed -n 's/^ARG BASE_IMAGE=//p' Dockerfile)
ci_image=$(cat .github/konifer-base-ci.txt)

if [[ ! $runtime_image =~ ^ghcr\.io/dmaiken/konifer-base:$version@$digest$ ]]; then
  echo 'Dockerfile must pin the Konifer runtime base by tag and digest.' >&2
  exit 1
fi
runtime_version=${BASH_REMATCH[1]}

if [[ ! $ci_image =~ ^ghcr\.io/dmaiken/konifer-base-ci:$version@$digest$ ]] ||
   [[ ${BASH_REMATCH[1]} != "$runtime_version" ]]; then
  echo 'The CI base must pin a digest for the same version as the runtime base.' >&2
  exit 1
fi

printf 'version=%s\nci-image=%s\n' "$runtime_version" "$ci_image"
