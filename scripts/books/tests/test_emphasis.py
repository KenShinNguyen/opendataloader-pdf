import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import emphasis
from layout import join_prose
from quality import Reference, assess, split_pages


class EmphasisTest(unittest.TestCase):
    def test_marks_come_back_after_a_repair_of_the_text(self):
        plain, runs = emphasis.split("A **bold term** is *very* new.\n\nWater is H<sub>2</sub>O here.")
        self.assertEqual(plain, "A bold term is very new.\n\nWater is H2O here.")
        repaired = "Moved line.\n\n" + plain.replace("\n\n", " ")
        self.assertEqual(emphasis.restore(repaired, runs),
                         "Moved line.\n\nA **bold term** is *very* new. Water is H<sub>2</sub>O here.")

    def test_literal_asterisks_are_left_alone(self):
        for text in ("2*3*4 = 24", "a * b * c", "5 \\*note\\*", "* a list item"):
            self.assertEqual(emphasis.split(text), (text, []))

    def test_ambiguous_runs_and_headings_stay_plain(self):
        self.assertEqual(emphasis.restore("one two one two", [("", "one", " two", "**")]), "one two one two")
        self.assertEqual(emphasis.restore("## A big title", [("A ", "big", " title", "*")]), "## A big title")

    def test_html_table_text_keeps_no_markdown(self):
        plain, runs = emphasis.split("<td><strong>Total</strong> of all</td>")
        self.assertEqual((plain, runs), ("<td>Total of all</td>", []))
        row = "<td>the first part of it</td>"
        self.assertEqual(emphasis.restore(row, [("the ", "first", " part", "**")]), row)


class PageTextTest(unittest.TestCase):
    def test_line_end_hyphen_is_dropped_when_halves_are_joined(self):
        source = "We meet them in our day-to-day experi\x02ence with other people."
        self.assertEqual(join_prose(source, "We meet them in our day-to-day experi-\n\nence with other people."),
                         "We meet them in our day-to-day experience with other people.")

    def test_compound_keeps_its_hyphen(self):
        source = "It was a matter of well-known facts about the town."
        self.assertEqual(join_prose(source, "It was a matter of well-\n\nknown facts about the town."), source)

    def test_nested_list_at_the_top_of_a_page_keeps_its_indent(self):
        pages = split_pages("<!-- PDF page 1 -->\n\n- 2 Two 5\n<!-- PDF page 2 -->\n\n  - 2.4 Four 9\n\n    - 9 x\n", [1, 2])
        self.assertEqual(pages[2], "  - 2.4 Four 9\n\n    - 9 x")
        self.assertEqual(split_pages("<!-- PDF page 1 -->\n\n  Plain text\n", [1])[1], "Plain text")

    def test_diagram_labels_in_the_description_are_not_missing(self):
        ref = Reference("Alpha beta gamma delta epsilon zeta eta theta", "text", False)
        self.assertNotIn("missing-text", assess(ref, "![Alpha beta; gamma delta; epsilon zeta; eta theta](<media/imageFile1.png>)")["issues"])
        self.assertIn("missing-text", assess(ref, "![A picture of something else](<media/imageFile1.png>)")["issues"])


if __name__ == "__main__":
    unittest.main()
