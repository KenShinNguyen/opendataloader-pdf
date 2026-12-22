from pathlib import Path
import sys
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import fidelity
from quality import Reference, assess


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
