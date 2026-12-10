#!/bin/bash

# Check that the native executable converts PDFs exactly as the JAR does.
# Usage: ./scripts/verify-native.sh <pdf file or folder>... [-- extra CLI options]
#
# Build both first:
#   cd java && mvn -Pnative -DskipTests package
#
# Each input is converted by the JAR and by the native executable with the same
# options, and the outputs must match byte for byte. *_annotated.pdf is left out:
# PDFBox stamps it with a fresh ID, so it differs even between two JVM runs.

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
TARGET="$SCRIPT_DIR/../java/opendataloader-pdf-cli/target"
NATIVE="$TARGET/opendataloader-pdf"
[[ -f "$NATIVE.exe" ]] && NATIVE="$NATIVE.exe"
# the shaded JAR, whatever version it was built as
JAR=""
for candidate in "$TARGET"/opendataloader-pdf-cli-*.jar; do
    case "$(basename "$candidate")" in
        *-sources.jar|*-javadoc.jar) ;;
        *) JAR="$candidate" ;;
    esac
done

INPUTS=()
while [[ $# -gt 0 && "$1" != "--" ]]; do
    INPUTS+=("$1")
    shift
done
[[ "${1:-}" == "--" ]] && shift
OPTIONS=("$@")
if [[ ${#OPTIONS[@]} -eq 0 ]]; then
    OPTIONS=(-f json,markdown,html,text)
fi

if [[ ${#INPUTS[@]} -eq 0 ]]; then
    echo "Usage: $0 <pdf file or folder>... [-- extra CLI options]" >&2
    exit 2
fi
for file in "$NATIVE" "$JAR"; do
    if [[ -z "$file" || ! -f "$file" ]]; then
        echo "Error: ${file:-the CLI JAR} not found. Build with: cd java && mvn -Pnative -DskipTests package" >&2
        exit 1
    fi
done

WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT

# Malformed or protected inputs may make both fail: what must match is the exit code.
JVM_STATUS=0
java -Djava.awt.headless=true -jar "$JAR" "${OPTIONS[@]}" -o "$WORK/jvm" "${INPUTS[@]}" \
    > "$WORK/jvm.log" 2>&1 || JVM_STATUS=$?
NATIVE_STATUS=0
"$NATIVE" "${OPTIONS[@]}" -o "$WORK/native" "${INPUTS[@]}" > "$WORK/native.log" 2>&1 || NATIVE_STATUS=$?
if [[ "$JVM_STATUS" != "$NATIVE_STATUS" ]]; then
    echo "Error: the JAR exited with $JVM_STATUS, the native executable with $NATIVE_STATUS" >&2
    tail -20 "$WORK/native.log" >&2
    exit 1
fi
mkdir -p "$WORK/jvm" "$WORK/native"

COUNT=$(find "$WORK/jvm" -type f ! -name '*_annotated.pdf' | wc -l)
if diff -rq -x '*_annotated.pdf' "$WORK/jvm" "$WORK/native" > "$WORK/diff.txt"; then
    echo "OK: $COUNT output files identical (JAR vs native), both exited with $JVM_STATUS"
else
    echo "Error: native output differs from the JAR's ($(wc -l < "$WORK/diff.txt") differences):" >&2
    head -20 "$WORK/diff.txt" >&2
    echo "--- native executable log (last 80 lines):" >&2
    tail -80 "$WORK/native.log" >&2
    exit 1
fi
