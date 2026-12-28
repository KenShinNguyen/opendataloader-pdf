"""No network or repository write: release metadata and checksum examples."""
import hashlib
import importlib.util
import unittest
from pathlib import Path


spec = importlib.util.spec_from_file_location("check_release_assets", Path(__file__).with_name("check-release-assets.py"))
gate = importlib.util.module_from_spec(spec)
spec.loader.exec_module(gate)
SHA = "a" * 40
TAG = "v1.2.3"


def sample():
    books = [f"WindowsBooks-{SHA}.zip", f"MacBooks-{SHA}.tar.gz"]
    names = [*books, "opendataloader-pdf-cli-1.2.3.zip",
             *(f"opendataloader-pdf-1.2.3-{os}.{ext}" for os, ext in
               (("linux-arm64", "tar.gz"), ("linux-x64", "tar.gz"), ("macos-arm64", "tar.gz"),
                ("windows-x64", "zip")))]
    def asset(name, content):
        return dict(name=name, state="uploaded", size=len(content),
                    digest="sha256:" + hashlib.sha256(content).hexdigest())
    assets = [asset(name, name.encode()) for name in names]
    sums = "".join(f'{row["digest"][7:]}  {row["name"]}\n' for row in assets[:2]).encode()
    return dict(tag_name=TAG, prerelease=False, assets=[*assets, asset("SHA256SUMS-books.txt", sums)]), sums


class ReleaseGate(unittest.TestCase):
    def test_complete(self):
        self.assertEqual(gate.check(sample()[0], TAG, SHA, sample()[1]), 8)

    def test_missing_mac(self):
        meta, sums = sample()
        meta["assets"] = [row for row in meta["assets"] if "macos-arm64" not in row["name"]]
        with self.assertRaisesRegex(ValueError, "Missing release asset"):
            gate.check(meta, TAG, SHA, sums)

    def test_mismatched_tag_and_commit(self):
        for tag, commit in (("v1.2.4", SHA), (TAG, "b" * 40)):
            with self.subTest(tag=tag, commit=commit), self.assertRaises(ValueError):
                gate.check(sample()[0], tag, commit, sample()[1])

    def test_unsigned_or_incomplete(self):
        for field, value in (("state", "starter"), ("size", 0), ("digest", None)):
            meta, sums = sample()
            meta["assets"][0][field] = value
            with self.subTest(field=field), self.assertRaises(ValueError):
                gate.check(meta, TAG, SHA, sums)

    def test_duplicate_and_prerelease(self):
        meta, sums = sample()
        meta["prerelease"] = True
        with self.assertRaises(ValueError):
            gate.check(meta, TAG, SHA, sums)
        meta["prerelease"] = False
        meta["assets"].append(meta["assets"][0])
        with self.assertRaises(ValueError):
            gate.check(meta, TAG, SHA, sums)

    def test_mismatch(self):
        meta, sums = sample()
        with self.assertRaises(ValueError):
            gate.check(meta, TAG, SHA, sums + b"\n")
        meta["assets"][0]["digest"] = "sha256:" + "0" * 64
        with self.assertRaises(ValueError):
            gate.check(meta, TAG, SHA, sums)


if __name__ == "__main__":
    unittest.main()
