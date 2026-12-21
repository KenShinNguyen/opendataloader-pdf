#!/bin/bash
set -eu
cd "$(dirname "$0")"
exec /bin/bash scripts/books/mac.sh setup "$@"
