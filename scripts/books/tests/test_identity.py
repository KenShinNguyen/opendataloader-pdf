import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import identity
from ocr import Tesseract


class IdentityTests(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.pkg = self.root / "opendataloader_pdf"
        self.pkg.mkdir()
        (self.pkg / "wrapper.py").write_text("wrapper")
        (self.pkg / "jar").mkdir()
        self.jar = self.pkg / "jar" / "opendataloader-pdf-cli.jar"
        self.jar.write_bytes(b"jar-a")
        self.exe = self.root / "java"
        self.exe.write_bytes(b"executable")
        self.version = subprocess.CompletedProcess([], 0, stdout=b"version", stderr=b"")
        self.data = self.root / "tessdata"
        self.data.mkdir()
        (self.data / "eng.traineddata").write_bytes(b"model-a")
        (self.data / "vie.traineddata").write_bytes(b"model-b")

    def test_actual_jar_wrapper_and_java_bytes_control_identity(self):
        with patch.object(identity.resources, "files", return_value=self.pkg), \
                patch.object(identity.shutil, "which", return_value=str(self.exe)), \
                patch.object(identity.subprocess, "run", return_value=self.version), \
                patch.dict(os.environ, {identity.NATIVE: ""}):
            before = identity.cache_identity(None)
            self.assertIsNotNone(before)
            self.assertEqual(before, identity.cache_identity(None))
            self.jar.write_bytes(b"jar-b")
            after = identity.cache_identity(None)
            self.assertNotEqual(before, after)
            (self.pkg / "wrapper.py").write_text("new wrapper")
            self.assertNotEqual(after, identity.cache_identity(None))
            self.exe.write_bytes(b"new executable")
            self.assertNotEqual(after["parser"]["java"], identity.cache_identity(None)["parser"]["java"])
            self.jar.unlink()
            self.assertIsNone(identity.cache_identity(None))

    def test_loaded_checker_changes_script_identity(self):
        checker = self.root / "check-markdown-quality.py"
        checker.write_bytes(b"old rules")
        with patch.object(identity, "CHECKER", checker):
            before = identity.script_identity()
            checker.write_bytes(b"new rules")
            after = identity.script_identity()
            self.assertIn(checker.name, before)
            self.assertNotEqual(before[checker.name], after[checker.name])
            self.assertEqual(before["convert_books.py"], after["convert_books.py"])

    def test_native_executable_identity_when_selected(self):
        with patch.object(identity.resources, "files", return_value=self.pkg), \
                patch.dict(os.environ, {identity.NATIVE: str(self.exe)}):
            before = identity.parser_identity()
            self.exe.write_bytes(b"new native")
            self.assertNotEqual(before, identity.parser_identity())
            self.assertNotIn("jar_sha256", before)

    def test_native_sibling_library_change_invalidates_identity(self):
        # The release contains native-image font/AWT libraries beside it.
        libs = [self.exe.parent / name for name in ("libawt.so", "libfont.dylib", "awt.DLL")]
        for lib in libs:
            lib.write_bytes(b"old library")
        with patch.object(identity.resources, "files", return_value=self.pkg), \
                patch.dict(os.environ, {identity.NATIVE: str(self.exe)}):
            before = identity.parser_identity()
            self.assertEqual(set(before["native_libraries"]), {p.name for p in libs})
            self.assertEqual(before, identity.parser_identity())
            for lib in libs:
                lib.write_bytes(b"new library")
                after = identity.parser_identity()
                self.assertEqual(before["native_sha256"], after["native_sha256"])
                self.assertNotEqual(before["native_libraries"], after["native_libraries"])
                before = after
            libs[0].unlink()
            self.assertNotEqual(before, identity.parser_identity())

    def test_ocr_model_language_profile_and_executable_are_fingerprinted(self):
        engine = Tesseract(str(self.exe), "vie+eng", self.data)
        with patch.object(identity.subprocess, "run", return_value=self.version):
            before = identity.ocr_identity(engine)
            self.assertEqual(before, identity.ocr_identity(engine))
            self.assertEqual(before["languages"], "vie+eng")
            self.assertIn("300dpi", before["profile"])
            (self.data / "eng.traineddata").write_bytes(b"changed")
            self.assertNotEqual(before, identity.ocr_identity(engine))
            self.assertNotEqual(before, identity.ocr_identity(Tesseract(str(self.exe), "eng", self.data)))
            self.exe.write_bytes(b"new OCR")
            self.assertNotEqual(before["engine"], identity.ocr_identity(engine)["engine"])
        with patch.object(identity, "parser_identity", return_value={"test": True}):
            self.assertIsNone(identity.cache_identity(Tesseract(str(self.exe), "eng")))
            (self.data / "vie.traineddata").unlink()
            self.assertIsNone(identity.cache_identity(engine))

    def test_detection_uses_reported_data_directory(self):
        output = f'List of available languages in "{self.data}/" (2):\neng\nvie\n'
        result = subprocess.CompletedProcess([], 0, stdout=output, stderr="")
        with patch("ocr.shutil.which", return_value=str(self.exe)), \
                patch("ocr.subprocess.run", return_value=result):
            self.assertEqual(Tesseract.detect("auto"), Tesseract(str(self.exe), "vie+eng", self.data))
            self.assertIsNone(Tesseract.detect("fra"))
        result.stdout = "List of available languages (2):\neng\nvie\n"
        with patch("ocr.shutil.which", return_value=str(self.exe)), \
                patch("ocr.subprocess.run", return_value=result):
            self.assertIsNone(Tesseract.detect("auto").tessdata)


if __name__ == "__main__":
    unittest.main()
