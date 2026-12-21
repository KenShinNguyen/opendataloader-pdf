#!/bin/bash
set -eu
mode=$1
shift
root=${ODL_BOOK_ROOT:-"$HOME/KINDLE"}
if [[ $(uname -m) == arm64 ]]; then
    export PATH="/opt/homebrew/bin:$PATH"
else
    export PATH="/usr/local/bin:$PATH"
fi
if [[ "$mode" == setup ]]; then
    if ! command -v brew >/dev/null; then
        echo 'Cài Homebrew từ https://brew.sh rồi chạy lại Setup-Mac.command.'
        exit 1
    fi
    brew install python@3.12 openjdk@21 python-tk@3.12
    if ! compgen -G 'scripts/books/*.whl' >/dev/null; then brew install maven; fi
fi
if [[ -z ${JAVA_HOME:-} ]] && command -v brew >/dev/null; then
    jdk="$(brew --prefix)/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home"
    if [[ -x "$jdk/bin/java" ]]; then
        export JAVA_HOME="$jdk"
        export PATH="$JAVA_HOME/bin:$PATH"
    fi
fi
python=python3.12
if ! command -v "$python" >/dev/null; then python=python3; fi
mkdir -p "$root"/{PDF,MARKDOWN,LOGS}
case "$mode" in
    setup) "$python" scripts/books/launch.py --setup; echo "Chép sách vào $root/PDF" ;;
    gui) exec "$python" scripts/books/launch.py --gui "$root" ;;
    *) exec "$python" scripts/books/launch.py --root "$root" --mode "$mode" "$@" ;;
esac
