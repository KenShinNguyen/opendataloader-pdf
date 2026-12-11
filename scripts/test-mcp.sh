#!/usr/bin/env bash
# Exercise the built MCP server and PDF wrapper together, without using a PyPI
# wrapper or a JAR from a different checkout. Build Java + Python first.
set -euo pipefail
cd "$(dirname "$0")/../python/opendataloader-pdf-mcp"
shopt -s nullglob
wrapper=(../opendataloader-pdf/dist/*.whl)
if (( ${#wrapper[@]} != 1 )); then
    echo "Expected exactly one local PDF wrapper wheel in python/opendataloader-pdf/dist; rebuild it first." >&2
    exit 1
fi
# Build into a fresh directory so older versions cannot be picked up by a glob.
dist=$(mktemp -d)
trap 'rm -rf "$dist"' EXIT
uv build --out-dir "$dist"
uv sync --locked --no-install-project --no-install-package opendataloader-pdf
uv pip install --python .venv/bin/python --no-deps --reinstall "${wrapper[0]}" "$dist"/*.whl
.venv/bin/python -m pytest -q tests
