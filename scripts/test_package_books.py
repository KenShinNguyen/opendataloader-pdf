"""Packaging checks use fake wheel bytes, not a simulated parser smoke test."""
import importlib.util
import os
from pathlib import Path
import tempfile
import unittest
import zipfile

SCRIPT = Path(__file__).with_name("package-books.py")
SPEC = importlib.util.spec_from_file_location("package_books", SCRIPT)
packages = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(packages)
COMMIT = "a" * 40


class PackageTests(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.wheel_dir = self.root / "wheel"
        self.wheel_dir.mkdir()
        (self.wheel_dir / "SOURCE_COMMIT").write_text(COMMIT, encoding="utf-8")
        (self.wheel_dir / "opendataloader_pdf-0.0.0-py3-none-any.whl").write_bytes(b"test wheel")

    def package(self, platform):
        return packages.make_bundle(platform, COMMIT, self.wheel_dir, self.root / "dist")

    def check(self, platform):
        return packages.check_bundle(platform, COMMIT, self.root / "dist", self.root / "expanded")

    def test_windows_round_trip(self):
        self.assertEqual(self.package("windows").name, f"WindowsBooks-{COMMIT}.zip")
        folder = self.check("windows")
        self.assertTrue((folder / "Convert-Books.bat").is_file())
        self.assertTrue((folder / "launch.py").is_file())
        self.assertTrue((folder / "check-markdown-quality.py").is_file())

    def test_macos_round_trip(self):
        self.assertEqual(self.package("macos").name, f"MacBooks-{COMMIT}.tar.gz")
        folder = self.check("macos")
        self.assertTrue((folder / "Convert-Books.command").is_file())
        self.assertTrue((folder / "scripts/books/mac.sh").is_file())
        if os.name != "nt":
            self.assertNotEqual((folder / "Convert-Books.command").stat().st_mode & 0o100, 0)

    def test_archive_tampering(self):
        archive = self.package("windows")
        with archive.open("ab") as stream:
            stream.write(b"changed")
        with self.assertRaisesRegex(ValueError, "SHA256 mismatch"):
            self.check("windows")
        self.assertFalse((self.root / "expanded").exists())

    def test_modified_member_with_updated_archive_checksum(self):
        archive = self.package("windows")
        replacement = archive.with_suffix(".new.zip")
        with zipfile.ZipFile(archive) as original, zipfile.ZipFile(replacement, "w") as changed:
            for name in original.namelist():
                contents = b"modified launcher" if name.endswith("/Convert-Books.bat") else original.read(name)
                changed.writestr(name, contents)
        replacement.replace(archive)
        (archive.parent / "SHA256SUMS").write_text(f"{packages.sha256(archive)}  {archive.name}\n", encoding="ascii")
        with self.assertRaisesRegex(ValueError, "do not match the build manifest"):
            self.check("windows")

    def test_does_not_extract_over_existing_installation(self):
        self.package("macos")
        existing = self.root / "expanded"
        existing.mkdir()
        sentinel = existing / "user-notes.md"
        sentinel.write_text("existing data", encoding="utf-8")
        with self.assertRaises(FileExistsError):
            self.check("macos")
        self.assertEqual(sentinel.read_text(encoding="utf-8"), "existing data")

    def test_wrong_source(self):
        (self.wheel_dir / "SOURCE_COMMIT").write_text("b" * 40, encoding="utf-8")
        with self.assertRaisesRegex(ValueError, "different source commit"):
            self.package("windows")
        self.assertFalse((self.root / "dist").exists())

    def test_multiple_wheels(self):
        (self.wheel_dir / "opendataloader_pdf-0.0.1-py3-none-any.whl").touch()
        with self.assertRaisesRegex(ValueError, "exactly one wheel"):
            self.package("macos")

    def test_wrong_commit_input(self):
        with self.assertRaisesRegex(ValueError, "exact 40-character"):
            packages.bundle_name("macos", "main")

    def test_archive_escape_names(self):
        for name in ("../other", "MacBooks/../outside", "/MacBooks/file", "MacBooks/A:foo", "MacBooks\\file"):
            with self.subTest(name=name), self.assertRaises(ValueError):
                packages.checked_name(name, "MacBooks")


if __name__ == "__main__":
    unittest.main()
