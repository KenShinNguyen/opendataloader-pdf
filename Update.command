#!/bin/bash
set -eu
cd "$(dirname "$0")"
if [[ ! -d .git || $(git branch --show-current) != main || -n $(git status --porcelain --untracked-files=no) ]]; then
    echo "Cần bản git clone trên nhánh main và không có thay đổi chưa commit."
    exit 1
fi
git pull --ff-only origin main
