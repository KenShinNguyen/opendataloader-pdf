from contextlib import closing
from pathlib import Path
import sys
import unittest
from unittest.mock import patch

import pypdfium2 as pdfium

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import fidelity
from quality import Reference, assess, inspect_page, wide_spaces


class FidelityTests(unittest.TestCase):
    def test_notices_and_negations(self):
        notice = "Copyright 2025 Example Press. Do not redistribute.\r\nDo not print."
        refs = {i: Reference(f"{i} Introduction\nDo not omit this.\n{notice}",
                             "text", False, top=f"{i} Introduction") for i in range(1, 5)}
        notices = fidelity.repeated_notices(refs)
        fidelity.running_heads(refs)
        self.assertEqual(refs[2].text, "Do not omit this.")
        self.assertEqual(assess(refs[2], "Do omit this.")["missing_negations"], ["not"])
        pages = {n: "Do not omit this." for n in refs}
        pages[2] += "\n\n" + notice
        fidelity.consolidate_notices(notices, pages, {i: {} for i in refs})
        self.assertEqual(pages[2], "Do not omit this.")
        self.assertIn("Copyright 2025", pages[4])

    def test_retried_page_loses_only_its_running_head(self):
        ref = Reference("Body text", "text", False, top="Chapter 3 | Process 23")
        self.assertEqual("Body text", fidelity.drop_running_head(ref, "# Chapter 3 | Process 23\n\nBody text"))
        ref.text = ref.top + "\nBody text"
        self.assertIn("Chapter 3", fidelity.drop_running_head(ref, "Chapter 3 | Process 23\n\nBody text"))

    def test_notice_after_a_credit_line(self):
        notice = "Copyright 2022 Publisher. All Rights Reserved. May not be copied or scanned."
        refs = {n: Reference(f"Text {n}\n{notice}", "text", False) for n in range(1, 5)}
        refs[2].text = "Text 2\nCopyright News Company. Reprinted with permission of the owner.\n" + notice
        self.assertEqual({notice: [1, 2, 3, 4]}, dict(fidelity.repeated_notices(refs)))
        self.assertTrue(refs[2].text.endswith("of the owner."))

    def test_clipped_text_is_not_on_the_page(self):
        def show(y, text):
            return f"BT /F1 12 Tf 72 {y} Td ({text}) Tj ET\n"
        stream = (show(700, "Visible paragraph") + "q 60 500 400 100 re W n\n"
                  + show(540, "Visible chart") + show(340, "Hidden chart") + "Q\n").encode()
        objects = [b"<</Type/Catalog/Pages 2 0 R>>", b"<</Type/Pages/Kids[3 0 R]/Count 1>>",
                   b"<</Type/Page/Parent 2 0 R/MediaBox[0 0 612 792]/Contents 4 0 R"
                   b"/Resources<</Font<</F1<</Type/Font/Subtype/Type1/BaseFont/Helvetica>>>>>>>>",
                   b"<</Length %d>>stream\n%s\nendstream" % (len(stream), stream)]
        data, offsets = b"%PDF-1.4\n", []
        for n, obj in enumerate(objects, 1):
            offsets.append(len(data))
            data += b"%d 0 obj%s endobj\n" % (n, obj)
        xref = len(data)
        data += b"xref\n0 5\n0000000000 65535 f \n" + b"".join(b"%010d 00000 n \n" % o for o in offsets)
        data += b"trailer<</Size 5/Root 1 0 R>>\nstartxref\n%d\n%%%%EOF" % xref
        with closing(pdfium.PdfDocument(data)) as document, closing(document[0]) as page:
            self.assertEqual(inspect_page(page).text.split("\r\n"), ["Visible paragraph", "Visible chart"])

    def test_wide_spaces_links_and_results(self):
        self.assertEqual(wide_spaces("2. YesNo\nNote", "2. Yes\u2002\u2002No\nNote"), "2. Yes No\nNote")
        text = "See www.site.com/user?v=fHE5W and the result (F=2.71, df=8)."
        self.assertEqual(assess(Reference(text, "text", True), text)["issues"], [])
        self.assertIn("lost-glyph", assess(Reference(text, "text", True), text + " di?erent")["issues"])
        self.assertIn("check-formula", assess(Reference("x = y ± 2", "text", True), "x = y 2")["issues"])

    def test_ambiguous_spaces_and_links(self):
        self.assertEqual(fidelity.split_initials("Adventure", "A dventure"), "Adventure")
        self.assertEqual(fidelity.split_initials("A lone man. Alone.", "A lone man."), "A lone man.")
        self.assertEqual(fidelity.split_initials("Adventure", "[A dventure](x)"), "[A dventure](x)")

    def test_same_words_broken_phrases_and_vertical_letters(self):
        item = assess(Reference("Do not include fees", "text", False), "Do include fees not")
        self.assertEqual(item["word_overlap"], 1)
        self.assertIn("check-phrases", item["issues"])
        self.assertIn("check-layout", assess(Reference("Test", "text", False), "T\ne\ns\nt\n")["issues"])

    def test_list_reassembled_only_with_source_support(self):
        bad = "- Think about the\n\n<table><tr><td>cost benefit</td><td> </td></tr></table>\n\n- Decide the"
        source = "• Think about the cost\n• Decide the benefit"
        self.assertEqual(fidelity.list_repair(source, bad), "- Think about the cost\n- Decide the benefit")
        self.assertEqual(fidelity.list_repair(source + " 100", bad), bad)

    def test_grid_preserves_order_and_images(self):
        grid = [["", "Before", "After"], ["East", "• a • b", "• c"], ["West", "• d", "• e"]]
        md = "Before After\n- a\n- b\n- d\nEast\n![](<media/imageFile2.png>)\n- c\n- e\nWest\nNotes"
        with patch.object(fidelity, "ruled_grid", return_value=grid):
            result = fidelity.grid_repair(None, md)
            self.assertIn("| East | • a<br>• b | • c |", result)
            self.assertIn("imageFile2.png", result)
            self.assertTrue(result.endswith("Notes"))
            changed = md.replace("East", "Other")
            self.assertEqual(fidelity.grid_repair(None, changed), changed)

    def test_page_label_owns_material_before_title(self):
        import tempfile
        from reading import write_reading_files
        md = ("<!-- PDF page 1 -->\n\n# Part I\n\n<!-- PDF page 2 -->\n\n"
              "## Misleading contents entry\n\n<!-- PDF page 3 -->\n\n"
              "> Learning objectives\n\n## First\n\n<!-- PDF page 4 -->\n\n## Second")
        reports = [{"page": 3, "chapter_label": "Chapter 1"}, {"page": 4, "chapter_label": "Chapter 2"}]
        with tempfile.TemporaryDirectory() as name:
            folder = Path(name)
            entries = write_reading_files(folder, md, "Test", reports)
            self.assertEqual([e["page"] for e in entries], [1, 3, 4])
            self.assertIn("Learning objectives", (folder / entries[1]["file"]).read_text(encoding="utf-8"))
