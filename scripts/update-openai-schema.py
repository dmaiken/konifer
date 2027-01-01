#!/usr/bin/env python3
"""Check or refresh the vendored OpenAI contract used by functional tests."""

import argparse
import json
from pathlib import Path
import re
from urllib.request import urlopen


RESOURCE_DIR = (
    Path(__file__).resolve().parents[1]
    / "service/src/functionalTest/resources/openai"
)
UPSTREAM = "https://raw.githubusercontent.com/openai/openai-openapi"


def download(url):
    with urlopen(url, timeout=60) as response:
        return response.read()
    return None


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("revision", nargs="?", help="Full upstream commit SHA")
    parser.add_argument("--check", action="store_true", help="Compare with upstream without writing files")
    args = parser.parse_args()

    provenance_file = RESOURCE_DIR / "source.json"
    if args.revision is None and not args.check:
        parser.error("a revision is required when updating")
    try:
        revision = args.revision or json.loads(provenance_file.read_bytes())["revision"]
        if not re.fullmatch(r"[0-9a-f]{40}", revision):
            parser.error("revision must be a full lowercase Git commit SHA")

        spec_url = f"{UPSTREAM}/{revision}/openapi.json"
        license_url = f"{UPSTREAM}/{revision}/LICENSE"
        raw_spec = download(spec_url)
        spec = json.loads(raw_spec)
        operation = spec["paths"]["/decisions"]["post"]
        request_schema = operation["requestBody"]["content"]["application/json"]["schema"]
        response_schema = operation["responses"]["200"]["content"]["application/json"]["schema"]
        if not spec["openapi"].startswith("3.1.") or not all(
            isinstance(schema, dict) and schema for schema in (request_schema, response_schema)
        ):
            raise ValueError("Expected OpenAPI 3.1 with Decisions request and 200 response schemas")

        provenance = {"revision": revision, "spec": spec_url, "license": license_url}
        files = {
            "openapi.json": raw_spec,
            "LICENSE": download(license_url),
            "source.json": (json.dumps(provenance, indent=2) + "\n").encode(),
        }
        if args.check:
            changed = [name for name, data in files.items() if (RESOURCE_DIR / name).read_bytes() != data]
            if changed:
                parser.exit(1, f"Snapshot differs from {revision}: {', '.join(changed)}\n")
        else:
            RESOURCE_DIR.mkdir(parents=True, exist_ok=True)
            for name, data in files.items():
                destination = RESOURCE_DIR / name
                pending = destination.with_suffix(destination.suffix + ".tmp")
                pending.write_bytes(data)
                pending.replace(destination)
    except (OSError, ValueError, KeyError, TypeError) as error:
        parser.exit(1, f"Could not verify or update the OpenAI snapshot: {error}\n")


if __name__ == "__main__":
    main()
