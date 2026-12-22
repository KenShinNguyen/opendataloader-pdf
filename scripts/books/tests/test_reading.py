from pathlib import Path
import sys
import tempfile
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from quality import Reference, assess, split_annotations
from reading import join_prose, write_reading_files, write_report


class ReadingTests(unittest.TestCase):
    def test_finance(self):
        for amount in ("(500)", "− 500", "−500", "( 500 )"):
            ref = Reference(amount + " USD", "text", False)
            self.assertIn("check-numbers", assess(ref, "500 USD")["issues"])
            self.assertNotIn("check-numbers", assess(ref, "-500 USD")["issues"])
        ref = Reference("A 20 B 30", "text", False)
        self.assertIn("check-table-order", assess(ref, "<table>A 30 B 20</table>")["issues"])

    def test_lost_words(self):
        for word in ["không", "not", "no"]:
            ref = Reference(f"Tax {word} due", "text", False)
            self.assertEqual(assess(ref, "Tax due")["missing_negations"], [word])
        body = "retained " * 100
        ref = Reference(body + "an entire sentence has disappeared from here", "text", False)
        self.assertIn("check-passage", assess(ref, body)["issues"])

    def test_translation_copy(self):
        text = ("<!-- PDF page 1 -->\n\n# A\n\nTaxation and taxa-\n\n<!-- PDF page 2 -->\n\n"
                "tion[^1]\n\n![](<media/imageFile1.png>)\n\n# B\n\n[^1]: Source")
        with tempfile.TemporaryDirectory() as tmp:
            folder = Path(tmp)
            parts = write_reading_files(folder, text, "TOC")
            self.assertEqual([p["page"] for p in parts], [1, 2])
            first = (folder / parts[0]["file"]).read_text(encoding="utf-8")
            self.assertIn("and taxation", first)
            self.assertIn("../media/", first)
            self.assertIn("[^1]: Source", first)
            self.assertIn(parts[0]["file"], (folder / "Contents.md").read_text(encoding="utf-8"))
            write_report(folder, "<script>", dict(page_count=2, chapters=parts, status="ok",
                                                pages=[], document_checks={}))
            self.assertNotIn("<script>", (folder / "quality-report.html").read_text(encoding="utf-8"))

    def test_annotations_stay_out_of_checks_and_sentences(self):
        notes = "<!-- PDF annotations: page 1 -->\n\n**Links**\n\n- [A](<https://a.org>)"
        bodies, found = split_annotations({1: "Text 1\n\n" + notes, 2: "Text 2"})
        self.assertEqual(bodies, {1: "Text 1", 2: "Text 2"})
        self.assertEqual(found, {1: notes})
        text = ("<!-- PDF page 1 -->\n\n# A\n\nA sentence that\n\n" + notes
                + "\n\n<!-- PDF page 2 -->\n\ncontinues here.")
        with tempfile.TemporaryDirectory() as tmp:
            parts = write_reading_files(Path(tmp), text, "Book")
            chapter = (Path(tmp) / parts[0]["file"]).read_text(encoding="utf-8")
        self.assertIn("A sentence that continues here.", chapter)
        self.assertTrue(chapter.endswith(notes + "\n"))

    def test_numbered_paragraph_continues_on_the_next_page(self):
        page = "\n\n<!-- PDF page 2 -->\n\n"
        self.assertEqual("**19** It was an unambiguous embrace.", join_prose(f"**19** It was an unambiguous{page}embrace."))
        self.assertIn(page, join_prose(f"**Bold** heading words{page}embrace."))

    def test_ambiguous_hyphen(self):
        text = "A short-\n\n<!-- PDF page 2 -->\n\nterm tax"
        self.assertEqual(join_prose(text), text)
