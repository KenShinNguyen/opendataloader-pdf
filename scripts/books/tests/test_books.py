import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import Mock, patch

from PIL import Image

BOOKS = Path(__file__).resolve().parents[1]
SAMPLES = BOOKS.parents[1] / "samples" / "pdf"
sys.path.insert(0, str(BOOKS))
import convert_books as books
from quality import Reference, assess, prefer_retry, split_pages, strip_page_numbers


class BookTests(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.logs = self.root / "LOGS"
        self.source = self.root / "Kinh tế.pdf"
        self.target = self.root / "MARKDOWN" / self.source.stem
        shutil.copyfile(SAMPLES / "lorem.pdf", self.source)

    def test_exact_page_map_nfc(self):
        self.assertEqual(split_pages("<!-- PDF page 2 -->\nVie\u0323\u0302t", [2]), {2: "Việt"})
        for text in ("", "<!-- PDF page 2 -->", "<!-- PDF page 1 -->\n<!-- PDF page 1 -->"):
            with self.assertRaises(ValueError):
                split_pages(text, [1, 2])

    def test_running_page_numbers_do_not_hide_financial_values(self):
        refs = [Reference(f"Chapter {185 + i}\r\nTotal 185", "text", False) for i in range(5)]
        strip_page_numbers(refs)
        self.assertEqual([r.printed_page for r in refs], list(range(185, 190)))
        self.assertEqual(assess(refs[0], "Total")["missing_numbers"], ["185"])
        self.assertEqual(assess(refs[1], "Total 185")["missing_numbers"], [])

    def test_restore_only_explicit_missing_dois_after_header_removal(self):
        refs = [Reference(f"DOI: 10.4324/abc-{i} {185 + i}\r\nText", "text", False)
                for i in range(3)]
        refs[2].text = "DOI: unknown identifier 187\r\nText"
        pages = {1: "Text", 2: "Text DOI: 10.4324/abc-1", 3: "Text"}
        with patch.object(books, "inspect_page", side_effect=refs), patch.object(books, "extract") as retry:
            reports = books.choose_pages(self.source, [Mock() for _ in refs], pages, self.root, "text", None)
        retry.assert_not_called()
        self.assertEqual(reports[0]["recovered_dois"], ["10.4324/abc-0"])
        self.assertEqual(pages[1], "Text\n\nDOI: `10.4324/abc-0`")
        self.assertEqual(pages[2].count("10.4324"), 1)
        self.assertEqual(pages[3], "Text")

    def test_numeric_sign_repetition_currency_and_percent(self):
        ref = Reference("−$1,250.50 8.5% 8.5% €9", "text", False)
        result = assess(ref, "$1,250.50 8.5 8.5% 9")
        self.assertEqual(result["missing_numbers"], ["-1,250.50", "8.5%"])
        self.assertIn("check-currency", result["issues"])
        self.assertFalse(prefer_retry(result, result, "$1,250.50 8.5 8.5% 9", "9"))

    def test_retry_targets_only_bad_pages(self):
        refs = [Reference("First", "text", False), Reference("Second", "text", False)]
        fast = {1: "First", 2: ""}
        with patch.object(books, "inspect_page", side_effect=refs), \
                patch.object(books, "extract", return_value={2: "Second"}) as retry:
            result = books.choose_pages(self.source, [Mock(), Mock()], fast, self.root, "text", None)
        self.assertEqual(retry.call_args.args[4], [2])
        self.assertEqual(fast, {1: "First", 2: "Second"})
        self.assertEqual(result[1]["pass"], "retry")

    def test_resume_after_fast_pass_and_skip_after_publication(self):
        def write(**options):
            out = options["output_dir"]
            (out / "Kinh tế.md").write_text("<!-- PDF page 1 -->\nOriginal", encoding="utf-8")

        with patch.object(books, "convert", side_effect=write) as convert, \
                patch.object(books, "inspect_page", side_effect=[KeyboardInterrupt,
                             Reference("Original", "text", False)]):
            with self.assertRaises(KeyboardInterrupt):
                books.book(self.source, self.target, self.logs, "text", None,
                           engine_identity={"fixture": 1})
            self.assertFalse(self.target.exists())
            self.assertFalse(books.book(self.source, self.target, self.logs, "text", None,
                                        engine_identity={"fixture": 1})[1])
            self.assertTrue(books.book(self.source, self.target, self.logs, "text", None,
                                       engine_identity={"fixture": 1})[1])
            self.assertEqual(convert.call_count, 1)
            self.assertEqual(convert.call_args.kwargs["image_output"], "off")

    def test_changed_or_unknown_engine_identity_never_skips(self):
        def write(**options):
            out = options["output_dir"]
            (out / "Kinh tế.md").write_text("<!-- PDF page 1 -->\nOriginal", encoding="utf-8")

        with patch.object(books, "convert", side_effect=write) as convert, \
                patch.object(books, "inspect_page", side_effect=lambda page: Reference("Original", "text", False)):
            for identity, skipped in [({"jar": "a"}, False), ({"jar": "a"}, True),
                                      ({"jar": "b"}, False), (None, False), (None, False)]:
                result, actual = books.book(self.source, self.target, self.logs, "text", None,
                                             engine_identity=identity)
                self.assertEqual(actual, skipped)
                self.assertEqual(result["settings"]["engine_identity"], identity)
            self.assertEqual(convert.call_count, 4)

    def test_unknown_engine_does_not_reuse_interrupted_checkpoint(self):
        def write(**options):
            out = options["output_dir"]
            (out / "Kinh tế.md").write_text("<!-- PDF page 1 -->\nOriginal", encoding="utf-8")

        with patch.object(books, "convert", side_effect=write) as convert, \
                patch.object(books, "inspect_page", side_effect=[KeyboardInterrupt, Reference("Original", "text", False)]):
            with self.assertRaises(KeyboardInterrupt):
                books.book(self.source, self.target, self.logs, "text", None, engine_identity=None)
            self.assertFalse(books.book(self.source, self.target, self.logs, "text", None,
                                        engine_identity=None)[1])
            self.assertEqual(convert.call_count, 2)

    def test_scan_needs_ocr_and_checkpoint_is_reused(self):
        scan = Reference("", "scan", False)
        pages = {1: "", 2: "Text"}
        with patch.object(books, "inspect_page", side_effect=[scan, Reference("Text", "text", False)]):
            result = books.choose_pages(self.source, [Mock(), Mock()], pages, self.root, "text", None)
        self.assertIn("ocr-unavailable", result[0]["issues"])
        engine = Mock(languages="vie+eng")
        engine.read.return_value = "Doanh thu"
        for _ in range(2):
            with patch.object(books, "inspect_page", side_effect=[scan, Reference("Text", "text", False)]):
                pages = {1: "", 2: "Text"}
                result = books.choose_pages(self.source, [Mock(), Mock()], pages, self.root, "text", engine)
                self.assertIn("Doanh thu", pages[1])
                self.assertIn("verify-ocr", result[0]["issues"])
        engine.read.assert_called_once()

    def test_smart_deduplicates_assets_without_losing_image_occurrences(self):
        media = self.root / "fast" / "media"
        media.mkdir(parents=True)
        # A repeating small equation symbol is indistinguishable from a
        # decorative icon using only its dimensions and byte hash.
        symbol = Image.new("RGB", (32, 32), "white")
        symbol.putpixel((10, 10), (0, 0, 0))
        for i in range(1, 5):
            symbol.save(media / f"imageFile{i}.png")
        pages = {n: f"![](<media/imageFile{n}.png>)" for n in range(1, 4)}
        pages[4] = "![Biểu đồ](<media/imageFile4.png>)"
        reports = [{"page": n, "issues": [], "pass": "fast"} for n in pages]
        books.export_media(self.target, self.root, "smart", pages, reports)
        assets = list((self.target / "media").glob("*.png"))
        self.assertEqual(len(assets), 1)
        self.assertEqual(sum(text.count(assets[0].name) for text in pages.values()), 4)
        self.assertTrue(all(not item["issues"] for item in reports))
        self.assertIn("Biểu đồ", pages[4])

        opt_in = self.root / "filtered"
        pages = {n: f"![](<media/imageFile{n}.png>)" for n in range(1, 4)}
        pages[4] = "![Biểu đồ](<media/imageFile4.png>)"
        reports = [{"page": n, "issues": [], "pass": "fast"} for n in pages]
        books.export_media(opt_in, self.root, "smart", pages, reports, drop_small_icons=True)
        self.assertEqual([pages[n] for n in range(1, 4)], ["", "", ""])
        self.assertIn("Biểu đồ", pages[4])
        self.assertEqual(len(list((opt_in / "media").glob("*.png"))), 1)
        for n, item in enumerate(reports[:3], start=1):
            self.assertEqual(item["icons_removed"], 1)
            self.assertEqual(item["issues"], ["icons-removed"])
            self.assertEqual(item["removed_icons"],
                             [{"name": f"imageFile{n}.png", "sha256": books.digest(assets[0])}])
        self.assertFalse(reports[3]["issues"])

    def test_image_filter_setting_invalidates_previous_output(self):
        def write(**options):
            out = options["output_dir"]
            for i in range(1, 4):
                Image.new("RGB", (16, 16)).save(out / "media" / f"imageFile{i}.png")
            refs = "\n".join(f"![](<media/imageFile{i}.png>)" for i in range(1, 4))
            (out / "Kinh tế.md").write_text("<!-- PDF page 1 -->\nOriginal\n" + refs, encoding="utf-8")

        with patch.object(books, "convert", side_effect=write) as convert, \
                patch.object(books, "inspect_page", side_effect=lambda page: Reference("Original", "text", False)):
            for drop, skipped in [(False, False), (False, True), (True, False), (True, True), (False, False)]:
                report, actual = books.book(self.source, self.target, self.logs, "smart", None,
                                            engine_identity={"fixture": 1}, drop_small_icons=drop)
                self.assertEqual(actual, skipped)
                self.assertEqual(report["settings"]["drop_small_icons"], drop)
                self.assertEqual("icons-removed" in report["pages"][0]["issues"], drop)
            self.assertEqual(convert.call_count, 3)

    def test_filter_flag_rejected_for_full_mode(self):
        with self.assertRaises(SystemExit) as error:
            books.main(["--mode", "full", "--drop-small-icons"])
        self.assertEqual(error.exception.code, 2)

    def test_older_executable_gives_way_to_the_bundled_engine(self):
        with patch.dict(os.environ, {books.NATIVE: "/old/opendataloader-pdf"}):
            with patch.object(books.subprocess, "run", side_effect=FileNotFoundError):
                books.use_bundled_engine()
            self.assertIn(books.NATIVE, os.environ)
            with patch.object(books.subprocess, "run"):
                books.use_bundled_engine()
            self.assertNotIn(books.NATIVE, os.environ)

    def test_failure_names_the_engine_message(self):
        error = subprocess.CalledProcessError(2, ["cli"], stderr="Picked up X\nUnrecognized option: --new\n")
        self.assertIn("Unrecognized option: --new", books.explain(error))
        self.assertNotIn("Picked up", books.explain(error))
        self.assertEqual("plain", books.explain(ValueError("plain")))

    def test_unmanaged_directory_is_untouched(self):
        self.target.mkdir(parents=True)
        with self.assertRaises(FileExistsError):
            books.book(self.source, self.target, self.logs, "text", None)

    def test_real_tagged_invoice_and_manual_edits(self):
        shutil.copyfile(next(SAMPLES.glob("pdfua*/*Invoice.pdf")), self.source)
        report, skipped = books.book(self.source, self.target, self.logs, "full", None)
        self.assertFalse(skipped)
        self.assertEqual(report["page_count"], 1)
        self.assertEqual(json.loads((self.target / "structure.json").read_text(encoding="utf-8"))["number of pages"], 1)
        md = self.target / "Kinh tế.md"
        self.assertIn("<table>", md.read_text(encoding="utf-8"))
        self.assertIn("845.00", md.read_text(encoding="utf-8"))
        self.assertTrue((self.target / "media/imageFile1.png").is_file())
        md.write_text("translation", encoding="utf-8")
        books.book(self.source, self.target, self.logs, "text", None)
        self.assertEqual(next(self.logs.rglob(md.name)).read_text(encoding="utf-8"), "translation")
        self.assertFalse((self.target / "media").exists())
        self.assertFalse((self.target / "structure.json").exists())


if __name__ == "__main__":
    unittest.main()
