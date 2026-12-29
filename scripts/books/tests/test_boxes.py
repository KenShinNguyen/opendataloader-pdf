from pathlib import Path
import sys
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import emphasis
from layout import quote_boxes
from quality import Reference, assess
from reading import join_prose

PAGE = "\n\n<!-- PDF page 2 -->\n\n"


class BoxTests(unittest.TestCase):
    def test_paragraphs_and_lists_of_a_box_are_quoted(self):
        md = "Consider this:\n\nPremise 1: it rains.\n\n- wet soil\n- wet boots\n\nWhat follows?"
        self.assertEqual(quote_boxes(["Premise 1: it\r\nrains.\r\nwet soil\r\nwet boots"], md),
                         "Consider this:\n\n> Premise 1: it rains.\n>\n> - wet soil\n> - wet boots\n\nWhat follows?")

    def test_a_box_that_does_not_match_whole_paragraphs_is_left_alone(self):
        md = "Consider this example of rain. What follows?\n\n#### A title in a box"
        self.assertEqual(quote_boxes(["example of rain", "A title in a box", "Yes"], md), md)

    def test_repeated_text_is_quoted_only_when_every_copy_is_in_a_box(self):
        md = "It rains every day.\n\nBetween\n\nIt rains every day."
        self.assertEqual(quote_boxes(["It rains every day."], md), md)
        self.assertEqual(quote_boxes(["It rains every day."] * 2, md).count("> It rains"), 2)

    def test_dots_to_write_on_belong_to_the_box(self):
        md = "Before\n\nI like gardens because …………\n\n…………\n\nand I dislike weeds because …………\n\n…………\n\nAfter"
        box = "I like gardens because ……\n………\nand I dislike weeds because ……\n………"
        self.assertEqual(quote_boxes([box], md).count("\n> "), 4)
        self.assertTrue(quote_boxes([box], md).endswith("> …………\n\nAfter"))

    def test_a_restored_hyphen_keeps_its_emphasis(self):
        _, runs = emphasis.split("Stop them from **cherrypicking** the best ones.")
        self.assertEqual(emphasis.restore("Stop them from cherry-picking the best ones.", runs),
                         "Stop them from **cherry-picking** the best ones.")

    def test_lost_bullets_are_reported(self):
        ref = Reference("Dig the bed\nSow the seeds\nWater them", "text", False, bullets=3)
        self.assertIn("check-bullets", assess(ref, "Dig the bed\n\nSow the seeds\n\nWater them")["issues"])
        self.assertEqual(assess(ref, "- Dig the bed\n- Sow the seeds\n\n> - Water them")["issues"], [])

    def test_repeated_terms_keep_their_emphasis(self):
        plain, runs = emphasis.split("**Step 1:** Dig.\n\n**Step 1:** Dig.")
        self.assertEqual(emphasis.restore(plain, runs), "**Step 1:** Dig.\n\n**Step 1:** Dig.")
        moved = plain + "\n\nStep 1: Dig."
        self.assertEqual(emphasis.restore(moved, runs), moved)

    def test_quotes_items_terms_and_notes_go_on_over_the_page(self):
        for start in ("- An item that", "**Term:** a word that", "[^3]: A note that", "A list of tools, "[:-1]):
            self.assertEqual(join_prose(f"{start}{PAGE}goes on"), f"{start} goes on")
        self.assertEqual(join_prose(f"> An example that{PAGE}> goes on"), "> An example that goes on")
        for text in (f"> An example that{PAGE}goes on", f"Some text that{PAGE}> goes on", f"# A title that{PAGE}goes on"):
            self.assertEqual(join_prose(text), text)


if __name__ == "__main__":
    unittest.main()
