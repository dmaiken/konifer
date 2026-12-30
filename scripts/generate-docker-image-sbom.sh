#!/usr/bin/env bash

set -euo pipefail

if (( $# < 2 || $# > 3 )); then
  echo "Usage: $0 <syft-image-source> <output.spdx.json> [amd64|arm64]" >&2
  exit 2
fi

readonly IMAGE_SOURCE="$1"
readonly OUTPUT_PATH="$2"
readonly EXPECTED_ARCHITECTURE="${3-}"
readonly SYFT_COMMAND="${SYFT_CMD:-syft}"

if (( $# == 3 )); then
  case "$EXPECTED_ARCHITECTURE" in
    amd64|arm64) ;;
    *)
      echo "Unsupported expected image architecture: $EXPECTED_ARCHITECTURE" >&2
      exit 2
      ;;
  esac
fi

readonly NATIVE_MANIFEST=/opt/konifer-native/share/konifer-native/native-versions.env

command -v jq >/dev/null 2>&1 || {
  echo "jq is required to validate the generated SBOM." >&2
  exit 127
}

if [[ "$SYFT_COMMAND" == */* ]]; then
  [[ -x "$SYFT_COMMAND" ]] || {
    echo "Syft is not executable: $SYFT_COMMAND" >&2
    exit 127
  }
else
  command -v "$SYFT_COMMAND" >/dev/null 2>&1 || {
    echo "Syft is required to generate the image SBOM." >&2
    exit 127
  }
fi

OUTPUT_DIRECTORY="$(dirname -- "$OUTPUT_PATH")"
readonly OUTPUT_DIRECTORY
mkdir -p "$OUTPUT_DIRECTORY"

work_dir="$(mktemp -d "${TMPDIR:-/tmp}/konifer-image-sbom.XXXXXX")"
trap 'rm -rf -- "$work_dir"' EXIT

readonly SYFT_JSON="$work_dir/image.syft.json"
readonly SPDX_JSON="$work_dir/image.spdx.json"

SYFT_FILE_CONTENT_GLOBS="$NATIVE_MANIFEST" \
  "$SYFT_COMMAND" scan "$IMAGE_SOURCE" \
  --select-catalogers +sbom-cataloger,+file-content-cataloger \
  --output "syft-json=$SYFT_JSON" \
  --output "spdx-json@2.3=$SPDX_JSON"

if [[ -n "$EXPECTED_ARCHITECTURE" ]]; then
  # Syft can leave Docker archive metadata empty while retaining the base64 image config.
  if ! jq --exit-status --arg expected "$EXPECTED_ARCHITECTURE" \
    '.source.type == "image" and (
      .source.metadata
      | (.architecture | select(. != null and . != ""))
        // (.config | @base64d | fromjson | .architecture)
    ) == $expected' \
    "$SYFT_JSON" >/dev/null; then
    echo "Scanned image architecture is missing or does not match $EXPECTED_ARCHITECTURE." >&2
    exit 1
  fi
fi

# The application may still pin an earlier base while the next base is under development.
# Read the scanned image's version file as data, independently of its CycloneDX inventory.
EXPECTED_NATIVE_COMPONENTS="$(
  jq --compact-output --exit-status --arg manifest "$NATIVE_MANIFEST" '
    [.files[]? | select(.location.path == $manifest) | .contents]
    | if length != 1 then error("Expected one native version manifest at " + $manifest) end
    | .[0] | @base64d | split("\n")
    | map(capture("^(?<key>[A-Z0-9_]+)_VERSION=(?<value>[^[:space:]]+)$"))
    | from_entries
    | {
        cgif: .CGIF,
        dav1d: .DAV1D,
        highway: .LIBHWY,
        kvazaar: .KVAZAAR,
        libheif: .LIBHEIF,
        "libjpeg-turbo": .LIBJPEG_TURBO,
        libjxl: .LIBJXL,
        libpng: .LIBPNG,
        libvips: .VIPS,
        libwebp: .LIBWEBP,
        "svt-av1": .SVT_AV1,
        "zlib-ng": .ZLIB_NG
      }
    | if any(.[]; . == null) then error("Incomplete native version manifest at " + $manifest) end
  ' "$SYFT_JSON"
)"
readonly EXPECTED_NATIVE_COMPONENTS

if ! jq --exit-status \
  --argjson expected "$EXPECTED_NATIVE_COMPONENTS" \
  '[
    .artifacts[]
    | select(.foundBy == "sbom-cataloger")
    | {key: .name, value: .version}
  ]
  | from_entries as $actual
  | all($expected | to_entries[]; $actual[.key] == .value)' \
  "$SYFT_JSON" >/dev/null; then
  echo "Syft did not import every expected native component and version:" >&2
  jq --raw-output \
    --argjson expected "$EXPECTED_NATIVE_COMPONENTS" \
    '[
      .artifacts[]
      | select(.foundBy == "sbom-cataloger")
      | {key: .name, value: .version}
    ]
    | from_entries as $actual
    | $expected
    | to_entries[]
    | select($actual[.key] != .value)
    | "  \(.key): expected \(.value), found \($actual[.key] // "missing")"' \
    "$SYFT_JSON" >&2
  exit 1
fi

jq --exit-status \
  '.spdxVersion == "SPDX-2.3" and (.packages | length > 0)' \
  "$SPDX_JSON" >/dev/null || {
  echo "Syft generated an invalid or empty SPDX 2.3 SBOM." >&2
  exit 1
}

install -m 0644 "$SPDX_JSON" "$OUTPUT_PATH"
echo "Generated SPDX image SBOM at $OUTPUT_PATH"
