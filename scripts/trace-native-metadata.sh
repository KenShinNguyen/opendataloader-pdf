#!/bin/bash

# Record the reachability metadata of this machine's platform for the native build.
# Usage: ./scripts/trace-native-metadata.sh
#
# The metadata committed under java/opendataloader-pdf-cli/src/main/resources/
# META-INF/native-image was traced on Linux. AWT's native code calls back into
# Java differently on Windows and macOS, so the release builds trace the sample
# PDFs with the JAR on their own platform first. The result goes to
# java/opendataloader-pdf-cli/target/platform-metadata, which the native profile
# adds to the image's class path; build with `mvn -Pnative` afterwards (no clean).
#
# Needs a GraalVM JDK as `java` (for the native-image-agent) and the CLI JAR built.

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
ROOT="$SCRIPT_DIR/.."
TARGET="$ROOT/java/opendataloader-pdf-cli/target"
META="$TARGET/platform-metadata/META-INF/native-image/platform"

JAR=""
for candidate in "$TARGET"/opendataloader-pdf-cli-*.jar; do
    case "$(basename "$candidate")" in
        *-sources.jar|*-javadoc.jar) ;;
        *) JAR="$candidate" ;;
    esac
done
if [[ -z "$JAR" || ! -f "$JAR" ]]; then
    echo "Error: the CLI JAR is not built. Build with: cd java && mvn -DskipTests install" >&2
    exit 1
fi

rm -rf "$TARGET/platform-metadata"
mkdir -p "$META"
# java.exe on Windows needs a Windows path inside the -agentlib option, which
# Git Bash does not convert there by itself.
AGENT_DIR="$META"
if command -v cygpath > /dev/null; then
    AGENT_DIR=$(cygpath -m "$META")
fi
WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT

# Each run exercises different writers; some samples are meant to fail, so the
# exit code is not checked here (verify-native.sh compares it with the JAR's).
for options in "-f json,markdown,html,text,pdf --image-output external" \
               "-f json,markdown --image-output embedded" \
               "-f markdown --markdown-with-html --table-method cluster"; do
    # shellcheck disable=SC2086 # options are meant to split
    java -agentlib:native-image-agent=config-merge-dir="$AGENT_DIR" -Djava.awt.headless=true \
        -jar "$JAR" $options -o "$WORK/out" "$ROOT/samples/pdf" > "$WORK/log.txt" 2>&1 || true
    rm -rf "$WORK/out"
done
if [[ ! -s "$META/reflect-config.json" ]]; then
    echo "Error: the tracing agent wrote no metadata. Last run's log:" >&2
    tail -20 "$WORK/log.txt" >&2
    exit 1
fi
echo "Traced metadata in $META:"
ls "$META"

# Off Linux, AWT's native code looks up members the headless JVM never reaches
# (e.g. java.awt.Insets.left on Windows), so the trace alone misses them. Open
# every AWT/Java2D/font class with native methods for JNI. Linux keeps the
# committed, traced metadata only, which is what its CI compares.
if [[ "$(uname -s)" != Linux ]]; then
    AWT="$TARGET/platform-metadata/META-INF/native-image/awt"
    mkdir -p "$AWT"
    # macOS links AWT statically: registering methods would pull in natives the
    # static libraries lack, so register fields and constructors only there.
    MODE=""
    [[ "$(uname -s)" == Darwin ]] && MODE=fields
    java "$SCRIPT_DIR/native/AwtJniConfig.java" $MODE > "$AWT/jni-config.json"
    echo "AWT JNI registrations: $(grep -c '"name"' "$AWT/jni-config.json") classes"
fi
