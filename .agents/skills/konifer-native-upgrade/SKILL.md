---
name: konifer-native-upgrade
description: Review or upgrade Konifer's source-built native image libraries, including libvips and its codecs. Use for release comparisons, version and checksum updates, ABI changes, and local Docker verification. Excludes Gradle dependency updates and routine OS package refreshes.
---

# Konifer native dependency upgrades

Work from the Konifer repository root on the requested branch. Check the working tree before editing.
For a review or recommendation, finish after the upstream comparison. For an upgrade, change only the
requested libraries and necessary compatibility fixes. Keep explicit version choices.

## Compare releases

- Read `scripts/native-build/native-versions.env` for the candidate source pins. Use
  `scripts/native-build/README.md` as a starting point for upstream release pages. Follow repository
  moves and check official tags, changelogs, and advisories. Prefer the latest stable release unless
  the request specifies another target. Flag uncertain versions rather than guessing.
- Inspect `Dockerfile.base`, the relevant installers, and `scripts/install-vips.sh` for the enabled
  codecs, build flags, and system dependencies. Check how Konifer invokes the affected features.
  Distinguish decoder fixes from changes confined to disabled plugins, tools, or other platforms.
- For questions about the shipping image, read the runtime pin from `Dockerfile` and run
  `bash scripts/read-base-image-pins.sh` to check the runtime and CI pair. Inspect the pinned image's
  `/opt/konifer-native/share/konifer-native/native-versions.env`, `ldd /usr/local/lib/libvips.so.42`,
  and `dpkg-query` as needed. Check Ubuntu backports for system libraries. A source pin change
  takes effect in the application only when the base image changes.
- Report current and target versions, relevant benefits, compatibility risks, and recommendations
  with upstream links. Separate upstream performance claims from measured Konifer results.

## Update selected pins

1. Resolve the exact source archive URL from each installer. Download to a temporary directory with
   `curl -fL`, compute `sha256sum`, and compare with upstream checksums or signatures when available.
   Release assets and generated tag archives can differ. Stop the affected upgrade on a mismatch,
   investigate the source, and never bypass verification. Identify locally computed hashes that
   lacked independent confirmation.
2. Update the matching `*_VERSION` and `*_SHA256` together in the manifest. **libvips** currently
   uses only `VIPS_VERSION` and a release tarball in `scripts/install-vips.sh`. Verify that tarball
   separately and report its digest. An unused manifest hash would provide no verification.
3. Follow `scripts/native-build/install.sh` for build order. Check upstream build options, required
   versions, and shared library names (SONAMEs). Search for old names in dependent installers and
   `scripts/verify-native-runtime.sh`. For example, a libjxl ABI change can affect both `libjxl`
   and `libjxl_threads`. Update exact checks and rebuild consumers. Preserve existing optimization,
   codec selection, and runtime linkage checks.
4. Keep archive URLs and package identifiers in `scripts/native-build/generate-sbom.sh` aligned
   with installers. If a system dependency changes, check both Docker build and runtime packages.
   Run `scripts/query-runtime-deps.sh` only in a matching disposable Ubuntu environment if needed.
   Check `scripts/generate-docker-image-sbom.sh` for affected component expectations.

## Verify locally

Run `bash -n` separately on each changed shell script and `git diff --check`. Generate the native
SBOM outside the checkout and compare the affected versions, archive URLs, and hashes to the pins.

```bash
work_dir=$(mktemp -d)
bash scripts/native-build/generate-sbom.sh "$work_dir/native.cdx.json"
jq '.components[] | {name, version, externalReferences}' "$work_dir/native.cdx.json"
```

Build on the host architecture. Use `--pull` for both targets to refresh upstream base images as CI does.
Use fresh local tags if these are already in use. Stop at a failed build or verification step and
diagnose it before testing downstream images.

```bash
docker build --pull -f Dockerfile.base --target runtime -t konifer-base:native-check .
docker run --rm konifer-base:native-check /usr/local/bin/verify-native-runtime
docker build --pull -f Dockerfile.base --target ci -t konifer-base-ci:native-check .
docker run --rm konifer-base-ci:native-check bash -ec 'java -version && docker --version'
```

The Gradle image task replaces the local `ghcr.io/dmaiken/konifer:latest` tag used by Testcontainers.
Record its previous image ID if present. Restore it after verification, including on failure, if the
tag still points to your build. Choose a fresh candidate tag for each attempt. Check for the SigLIP2
pack under `models/siglip2-base-patch16-224` and use `scripts/download-siglip2-models.sh` if missing.

Run each step after the preceding one succeeds. Check the candidate's libvips version against the
manifest. Keep `latest` on the candidate throughout the test run. Apply `--rerun` to the actual
Gradle test task to avoid reusing results. Run the scan when Trivy is installed.

```bash
./gradlew buildKoniferDockerImage -Pkonifer.baseImage=konifer-base:native-check
test_image=ghcr.io/dmaiken/konifer:latest
candidate=ghcr.io/dmaiken/konifer:native-check
candidate_id=$(docker image inspect --format '{{.Id}}' "$test_image")
docker tag "$candidate_id" "$candidate"
expected_version=$(sed -n 's/^VIPS_VERSION=//p' scripts/native-build/native-versions.env)
test "$(docker run --rm --entrypoint vips "$candidate" --version)" = "vips-$expected_version"
./gradlew :integration-test:test --rerun
test "$(docker image inspect --format '{{.Id}}' "$test_image")" = "$candidate_id"
test "$(docker image inspect --format '{{.Id}}' "$candidate")" = "$candidate_id"
./scripts/scan-image.sh "$candidate"
```

If either tag moved, repeat the affected checks with the intended image. Report missing tools,
failed checks, skipped tests, and untested architectures. Leave the AMD64 and ARM64 matrix to CI.

### Investigate regressions

- If a supported conversion fails, capture the input and output formats and the native error from
  the container logs. Keep the other upgrades fixed and try the latest maintenance release on the
  suspect library's previous stable branch. Verify its archive, update the pins and SBOM, rebuild,
  and rerun the failing case and relevant suites. Report the failing and passing versions. If the
  user required an exact version, use the fallback for diagnosis and flag the incompatibility.
- If Trivy flags an OS package, scan the runtime reference from `ARG BASE_IMAGE` in `Dockerfile`
  with `scripts/scan-image.sh` and compare installed package versions with the candidate using
  `dpkg-query`. Check the upstream Ubuntu image and published fixes before editing native
  installers. If stale layers caused the finding, rebuild with `--pull --no-cache` and repeat
  verification on the rebuilt candidate.

### Benchmarks

Benchmark only when requested. Build a baseline using the same application revision and the
original base, then compare distinct image tags using `./performance/run.sh --help` and
`--docker-tag`. Hold workload, environment, and repetitions constant. Use local smoke runs or
selected cases by default. Avoid publishing performance history during a comparison.

## Hand off

Summarize version changes, compatibility edits, validation results, and open risks. Leave release
pins untouched. The **Build and Release Base Images** workflow publishes the runtime and CI pair
and opens the pin-update PR. Do not dispatch it, run publishing or PR scripts, push images, or
open a PR as part of this workflow.
