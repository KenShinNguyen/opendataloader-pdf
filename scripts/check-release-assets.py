#!/usr/bin/env python3
"""Read-only check of GitHub release metadata + its downloaded Books checksum file."""
import argparse
import hashlib
import json
import re
from pathlib import Path


def check(release, tag, commit, sums):
    if not re.fullmatch(r"v\d+\.\d+\.\d+", tag) or not re.fullmatch(r"[a-f0-9]{40}", commit):
        raise ValueError("A stable vX.Y.Z tag and its exact 40-character source commit are required")
    if release["tag_name"] != tag or release["prerelease"]:
        raise ValueError("Wrong release tag or not a stable release")
    names = [a["name"] for a in release["assets"]]
    if len(set(names)) != len(names):
        raise ValueError("Duplicate release asset names")
    assets = {a["name"]: a for a in release["assets"]}
    version = tag[1:]
    books = {f"WindowsBooks-{commit}.zip", f"MacBooks-{commit}.tar.gz"}
    expected = books | {"SHA256SUMS-books.txt", f"opendataloader-pdf-cli-{version}.zip"}
    for platform in ("linux-arm64", "linux-x64", "macos-arm64", "windows-x64"):
        extension = "zip" if platform == "windows-x64" else "tar.gz"
        expected.add(f"opendataloader-pdf-{version}-{platform}.{extension}")
    for name in sorted(expected):
        asset = assets.get(name)
        if not asset:
            raise ValueError(f"Missing release asset: {name}")
        if (asset["state"] != "uploaded" or asset["size"] <= 0
                or not re.fullmatch(r"sha256:[a-f0-9]{64}", asset.get("digest") or "")):
            raise ValueError(f"Incomplete release asset or unavailable SHA-256: {name}")
    checksum = assets["SHA256SUMS-books.txt"]
    if (len(sums) != checksum["size"]
            or "sha256:" + hashlib.sha256(sums).hexdigest() != checksum["digest"]):
        raise ValueError("Downloaded checksum file does not match the release")
    expected_lines = sorted(f'{assets[name]["digest"][7:]}  {name}' for name in books)
    if sorted(sums.decode("ascii").splitlines()) != expected_lines:
        raise ValueError("The checksum file does not match both Books release asset digests")
    return len(expected)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--release-json", type=Path, required=True,
                        help="JSON from GET /repos/OWNER/REPO/releases/tags/TAG")
    parser.add_argument("--tag", required=True)
    parser.add_argument("--commit", required=True, help="Commit resolved from refs/tags/TAG")
    parser.add_argument("--checksums", type=Path, required=True)
    args = parser.parse_args()
    try:
        count = check(json.loads(args.release_json.read_text(encoding="utf-8")),
                      args.tag, args.commit, args.checksums.read_bytes())
    except (ValueError, KeyError, TypeError, OSError) as exc:
        parser.exit(1, f"NOT READY: {exc}\n")
    print(f"Inventory OK: {count} assets, both Books checksums match. No release was changed.")


if __name__ == "__main__":
    main()
