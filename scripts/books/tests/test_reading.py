from pathlib import Path
import sys
import tempfile
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from quality import Reference, aligned_rows, assess, split_annotations
from reading import join_prose, write_reading_files, write_report


class ReadingTests(unittest.TestCase):
    def test_finance(self):
        for amount in ("(500)", "− 500", "−500", "( 500 )"):
            ref = Reference(amount + " USD", "text", False)
            self.assertIn("check-numbers", assess(ref, "500 USD")["issues"])
            self.assertNotIn("check-numbers", assess(ref, "-500 USD")["issues"])
        ref = Reference("A 20 B 30", "text", False)
        self.assertIn("check-table-order", assess(ref, "<table>A 30 B 20</table>")["issues"])

    def test_table_rows(self):
        rows = (("Manila", "2,454", "6.1%"), ("Cebu", "1,138", "7.9%"), ("Davao", "986", "5.2%"))
        text = "\n".join(" ".join(row) for row in rows)
        ref = Reference(text, "text", False, rows=rows)
        good = ["\n".join("|" + "|".join(row) + "|" for row in rows),
                "<table>\n" + "".join("<tr>\n" + "".join(f"<td>{c}</td>\n" for c in row) + "</tr>\n" for row in rows) + "</table>",
                "\n\n".join(" ".join(row) for row in rows)]
        for md in good:
            self.assertNotIn("check-table-rows", assess(ref, md)["issues"])
        by_column = "\n\n".join(" ".join(column) for column in zip(*rows))
        for md in (text.replace("\n", " "), by_column):
            result = assess(ref, md)
            self.assertIn("check-table-rows", result["issues"])
            self.assertEqual(result["lost_rows"][0], "Manila | 2,454 | 6.1%")

    def test_aligned_rows(self):
        def line(y, *cells):
            return [10, y] + [[left, left + 5 * len(text), text] for left, text in cells]
        table = [line(100 - 12 * i, (10, f"a{i}"), (100, f"b{i}"), (200, f"c{i}")) for i in range(4)]
        self.assertEqual(len(aligned_rows(table)), 4)
        self.assertEqual(aligned_rows(table)[1], ("a1", "b1", "c1"))
        prose = [line(100 - 12 * i, (10, "x" * 40), (300, "y" * 40), (600, "z" * 40)) for i in range(4)]
        self.assertEqual(aligned_rows(prose), ())
        # An index in three columns is read down each column.
        index = [line(900 - 12 * i, (10, "apple"), (100, "pear"), (200, "plum")) for i in range(30)]
        self.assertEqual(aligned_rows(index), ())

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

    def test_chapters_numbered_in_words(self):
        text = "\n\n".join(["<!-- PDF page 1 -->", "# Book", "## Introduction", "### TEN TIPS", "Text",
                            "## PART I BASICS", "### ONE REASONS", "#### FIVE THINGS", "Text",
                            "### TWO ARGUMENTS", "Text", "## PART II MORE", "### THREE LOGIC", "### GLOSSARY"])
        with tempfile.TemporaryDirectory() as tmp:
            parts = write_reading_files(Path(tmp), text, "Book")
        self.assertEqual([p["title"] for p in parts][-7:],
                         ["Introduction", "PART I BASICS", "ONE REASONS", "TWO ARGUMENTS",
                          "PART II MORE", "THREE LOGIC", "GLOSSARY"])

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
