import shutil
import subprocess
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

    def test_html_table_preserves_nested_emphasis_and_merged_cells(self):
        table = ('<table>\n<tr><th colspan="2"><em>Revenue</em></th></tr>\n'
                 '<tr><td rowspan="2"><strong><em>Total</em></strong></td>'
                 '<td><strong>845.00</strong></td></tr>\n'
                 '<tr><td>H<sub>2</sub>O</td></tr>\n</table>')
        plain, marks = emphasis.split(table)
        self.assertEqual(plain, ('<table>\n<tr><th colspan="2">Revenue</th></tr>\n'
                                 '<tr><td rowspan="2">Total</td><td>845.00</td></tr>\n'
                                 '<tr><td>H2O</td></tr>\n</table>'))
        self.assertEqual(emphasis.restore("Moved.\n\n" + plain, marks), "Moved.\n\n" + table)
        self.assertEqual(emphasis.split(emphasis.restore(plain, marks))[0], plain)

    def test_repaired_or_ambiguous_table_does_not_get_guessed_emphasis(self):
        bold = "<table><tr><td><strong>Total</strong></td><td>845</td></tr></table>"
        italic = bold.replace("strong", "em")
        plain, marks = emphasis.split(bold)
        repaired = plain.replace(">845<", ">854<")
        issues = []
        self.assertEqual(emphasis.restore(repaired, marks, issues), repaired)
        self.assertEqual(issues, ["check-table-emphasis"])
        duplicate_plain, duplicate_marks = emphasis.split(bold + "\n" + italic)
        self.assertEqual(emphasis.restore(duplicate_plain, duplicate_marks), duplicate_plain)
        self.assertEqual(emphasis.restore(plain + "\n" + plain, marks), plain + "\n" + plain)
        repeated, marks = emphasis.split(bold + "\n" + bold)
        self.assertEqual(emphasis.restore(repeated, marks), bold + "\n" + bold)

    def test_nested_table_styles_and_outer_cell_after_inner_table(self):
        table = ("<table><tr><td><strong>Outer</strong>"
                 "<table><tr><td><em>Inner</em></td></tr></table>"
                 "<em>After inner</em></td><td>End</td></tr></table>")
        plain, marks = emphasis.split(table)
        self.assertEqual(plain, ("<table><tr><td>Outer"
                                 "<table><tr><td>Inner</td></tr></table>"
                                 "After inner</td><td>End</td></tr></table>"))
        issues = []
        self.assertEqual(emphasis.restore(plain, marks, issues), table)
        self.assertEqual(issues, [])
        second = table.replace("<em>After inner</em>", "<strong>After inner</strong>")
        dup, marks = emphasis.split(table + "\n" + second)
        self.assertEqual(emphasis.restore(dup, marks, issues), dup)
        self.assertEqual(issues, ["check-table-emphasis"])

    def test_unclosed_nested_table_warns_without_fuzzy_restore(self):
        original = ("<table><tr><td><strong>Outer</strong>"
                    "<table><tr><td><em>Inner</em></td></tr></table>"
                    "<em>After inner</em></td><td>End</td></tr>")
        plain, marks = emphasis.split(original)
        issues = []
        self.assertEqual(emphasis.restore(plain, marks, issues), plain)
        self.assertEqual(issues, ["check-table-emphasis"])

    def test_missing_and_repaired_table_with_matching_text_is_not_styled(self):
        source = ("<table><tr><td><strong>Total</strong></td></tr></table>\n"
                  "<table><tr><td>Other</td></tr></table>")
        plain, marks = emphasis.split(source)
        repaired = plain.split("\n")[0]
        issues = []
        self.assertEqual(emphasis.restore(repaired, marks, issues), repaired)
        self.assertEqual(issues, ["check-table-emphasis"])

    def test_prose_emphasis_cannot_land_in_table_cell(self):
        table = "<table>\n<tr>\n<td>\nunique word\n</td>\n</tr>\n</table>"
        plain, marks = emphasis.split("**unique word**")
        self.assertEqual(emphasis.restore(table, marks), table)

    @unittest.skipUnless(shutil.which("pandoc"), "Pandoc is optional")
    def test_pandoc_retains_html_table_styles_and_spans(self):
        table = ('<table><tr><th colspan="2"><em>Revenue</em></th></tr>'
                 '<tr><td><strong>Total</strong></td><td>845.00</td></tr></table>')
        plain, marks = emphasis.split(table)
        restored = emphasis.restore(plain, marks)
        result = subprocess.run(["pandoc", "-f", "html", "-t", "html"],
                                input=restored, text=True, capture_output=True, check=True)
        self.assertIn('<em>Revenue</em>', result.stdout)
        self.assertIn('<strong>Total</strong>', result.stdout)
        self.assertIn('colspan="2"', result.stdout)
        self.assertIn('845.00', result.stdout)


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
