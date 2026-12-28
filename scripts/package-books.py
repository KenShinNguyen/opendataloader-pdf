#!/usr/bin/env python3
"""Assemble and verify downloadable Books bundles from a commit's own CI wheel.

The wheel producer records its exact checkout in SOURCE_COMMIT. The receiving
platform must use the same commit; it archives and extracts the bundle for the
launcher smoke test, then uploads only the checked archive and SHA256SUMS.
This script never publishes a GitHub release.
"""
import argparse
import hashlib
import json
from pathlib import Path, PurePosixPath
import re
import shutil
import subprocess
import tarfile
import tempfile
import zipfile

ROOT = Path(__file__).resolve().parents[1]
LAUNCHERS = ("Setup-Mac.command", "Books.command", "Text.command",
             "Full.command", "Convert-Books.command")


def sha256(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def checkout_commit(root):
    return subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=root, text=True).strip()


def bundle_name(platform, commit):
    if re.fullmatch(r"[0-9a-f]{40}", commit) is None:
        raise ValueError("Expected an exact 40-character Git commit SHA")
    return ("WindowsBooks", f"WindowsBooks-{commit}.zip") if platform == "windows" else (
        "MacBooks", f"MacBooks-{commit}.tar.gz")


def file_map(folder):
    return {path.relative_to(folder).as_posix(): sha256(path)
            for path in sorted(folder.rglob("*"))
            if path.is_file() and path != folder / "BUILD.json"}


def make_bundle(platform, commit, wheel_dir, output_dir, root=ROOT):
    folder_name, archive_name = bundle_name(platform, commit)
    if (wheel_dir / "SOURCE_COMMIT").read_text(encoding="utf-8").strip() != commit:
        raise ValueError("Books wheel was built from a different source commit")
    wheels = list(wheel_dir.glob("opendataloader_pdf-*.whl"))
    if len(wheels) != 1:
        raise ValueError("Expected exactly one wheel built by this workflow")
    wheel = wheels[0]
    output_dir.mkdir(parents=True)
    archive = output_dir / archive_name
    with tempfile.TemporaryDirectory() as scratch:
        folder = Path(scratch) / folder_name
        scripts = root / "scripts/books"
        dest = folder if platform == "windows" else folder / "scripts/books"
        dest.mkdir(parents=True)
        for path in (*scripts.glob("*.py"), scripts / "README.md", scripts / "requirements.txt",
                     root / "scripts/check-markdown-quality.py", wheel):
            shutil.copy2(path, dest)
        if platform == "windows":
            for path in scripts.glob("*.bat"):
                shutil.copy2(path, folder)
        else:
            for name in LAUNCHERS:
                shutil.copy2(root / name, folder)
            shutil.copy2(scripts / "mac.sh", dest)
        metadata = {"platform": platform, "source_commit": commit,
                    "wheel": wheel.name, "wheel_sha256": sha256(wheel),
                    "files": file_map(folder)}
        (folder / "BUILD.json").write_text(json.dumps(metadata, indent=2, sort_keys=True) + "\n",
                                           encoding="utf-8")
        if platform == "windows":
            with zipfile.ZipFile(archive, "w", compression=zipfile.ZIP_DEFLATED) as out:
                for path in sorted(folder.rglob("*")):
                    if path.is_file():
                        out.write(path, path.relative_to(folder.parent).as_posix())
        else:
            with tarfile.open(archive, "w:gz") as out:
                out.add(folder, arcname=folder_name)
    (output_dir / "SHA256SUMS").write_text(f"{sha256(archive)}  {archive_name}\n", encoding="ascii")
    return archive


def checked_name(name, folder_name):
    path = PurePosixPath(name)
    if (not path.parts or path.parts[0] != folder_name or path.is_absolute()
            or ".." in path.parts or "\\" in name or ":" in name):
        raise ValueError(f"Unexpected archive member: {name}")
    return path


def check_bundle(platform, commit, bundle_dir, extract_dir):
    folder_name, archive_name = bundle_name(platform, commit)
    archive = bundle_dir / archive_name
    expected = f"{sha256(archive)}  {archive_name}\n"
    if (bundle_dir / "SHA256SUMS").read_text(encoding="ascii") != expected:
        raise ValueError("Books archive SHA256 mismatch")
    # Do not extract over any existing installation. Accept only this bundle's
    # directory and normal files; reject links, paths outside, or duplicate files.
    extract_dir.mkdir(parents=True)
    seen = set()
    if platform == "windows":
        with zipfile.ZipFile(archive) as source:
            for member in source.infolist():
                path = checked_name(member.filename, folder_name)
                if path in seen or (member.external_attr >> 16) & 0o170000 == 0o120000:
                    raise ValueError(f"Duplicate or symbolic link: {member.filename}")
                seen.add(path)
            source.extractall(extract_dir)
    else:
        with tarfile.open(archive, "r:gz") as source:
            for member in source.getmembers():
                path = checked_name(member.name, folder_name)
                if path in seen or not (member.isfile() or member.isdir()):
                    raise ValueError(f"Duplicate or unsupported archive member: {member.name}")
                seen.add(path)
            source.extractall(extract_dir, filter="data")
    folder = extract_dir / folder_name
    metadata = json.loads((folder / "BUILD.json").read_text(encoding="utf-8"))
    if metadata["source_commit"] != commit or metadata["platform"] != platform:
        raise ValueError("Books build identity mismatch")
    if metadata["files"] != file_map(folder):
        raise ValueError("Books archive contents do not match the build manifest")
    wheels = list(folder.rglob("*.whl"))
    if len(wheels) != 1 or wheels[0].name != metadata["wheel"] or sha256(wheels[0]) != metadata["wheel_sha256"]:
        raise ValueError("Books archive wheel does not match the build manifest")
    return folder


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("action", choices=("make", "check"))
    parser.add_argument("--platform", choices=("windows", "macos"), required=True)
    parser.add_argument("--bundle-dir", type=Path, required=True)
    parser.add_argument("--wheel-dir", type=Path)
    parser.add_argument("--extract-dir", type=Path)
    args = parser.parse_args()
    commit = checkout_commit(ROOT)
    if args.action == "make":
        if not args.wheel_dir:
            parser.error("make requires --wheel-dir")
        path = make_bundle(args.platform, commit, args.wheel_dir, args.bundle_dir)
    else:
        if not args.extract_dir:
            parser.error("check requires --extract-dir")
        path = check_bundle(args.platform, commit, args.bundle_dir, args.extract_dir)
    print(f"{args.action}: {path} ({commit})")


if __name__ == "__main__":
    main()
