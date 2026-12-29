import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import layout
from layout import Run
from quality import Reference, assess


class LayoutTests(unittest.TestCase):
    def test_list_and_figure(self):
        first = "Consider the following example. Will you"
        last = "recommend this book to your students?"
        source = first + "\n" + last
        md = "- " + first + "\n\nfig. 1.3\n\n- Other content.\n\n" + last
        self.assertIn(
            "check-sentence", assess(Reference(source, "text", False), md)["issues"]
        )
        result = layout.interrupted(source, md)
        self.assertTrue(result.endswith("- " + first + " " + last))
        self.assertEqual(layout.interrupted("unrelated", md), md)
        self.assertNotIn(
            "check-sentence", assess(Reference(source, "text", False), result)["issues"]
        )

    def test_caption(self):
        md = "An example of a sentence split into\n\nfig. 3.2\n\nseveral lines about trade."
        out = layout.caption(
            "An example of a sentence split into several lines about trade.", md
        )
        self.assertIn("into several lines", out)
        self.assertTrue(out.endswith("fig. 3.2"))

    def test_prose_beside_a_figure_leaves_its_table(self):
        lines = ["your thesis sets the direction of the work", "to its causes, or from a cause", "effects. Whichever way you choose,",
                 "points. You might arrange your", "discussion of causes from simplest to most"]
        source = "\n".join(lines) + "\nCause\nEffect"
        table = "<table>\n" + "\n".join(f"  <tr>\n    <td>{x}</td>\n    <td>Cause</td>\n    <td>Effect</td>\n  </tr>"
                                        for x in lines[1:4]) + "\n</table>"
        md = f"{lines[0]}\n\nBlueprint\n\n{table}\n\n{lines[4]}"
        result = layout.wrapped_table(source, md)
        self.assertTrue(result.startswith(" ".join(lines) + "\n\nBlueprint\n\n<table>"))
        self.assertEqual(3, result.count("<td>Cause</td>"))
        self.assertEqual(6, result.count("<td>"))
        self.assertEqual(md, layout.wrapped_table(source.replace("direction", "course"), md))

    def test_prose(self):
        s = "The income from this\n\ntransaction is taxable."
        self.assertEqual(
            layout.join_prose(s.replace("\n\n", "\n"), s), s.replace("\n\n", " ")
        )
        self.assertEqual(layout.join_prose("Other text", s), s)
        self.assertEqual(layout.join_prose(s, "# " + s), "# " + s)

    def test_boundaries(self):
        for s, md in [
            ("hit home when we", "hit homewhen we"),
            ("the background color", "the back ground color"),
            ("thu nhập chịu thuế", "thu nhậpchịu thuế"),
        ]:
            self.assertEqual(layout.word_boundaries(s, md), s)
            self.assertEqual(layout.word_boundaries(s + " " + md, md), md)
            self.assertEqual(layout.word_boundaries(s, "| " + md), "| " + md)

    def test_isolated_panels(self):
        a = "22 Course materials\n" + "First lesson.\n" * 8
        b = "24 Course materials\n" + "Second lesson.\n" * 8
        md = "Introduction\n\n" + a.strip() + "\n\n" + b.strip()
        self.assertIn("#### 24 Course", layout.panels(a + b + "Preface xiv", md))
        self.assertEqual(layout.panels(a + b + "Preface xiv", md + " 10%"), md + " 10%")

    def test_equation(self):
        runs = [
            Run(i, 20, i + 5, x) for i, x in [(5, "Price"), (40, "Fees"), (70, "Total")]
        ]
        runs += [Run(i, 41, i + 5, x) for i, x in [(5, "100"), (40, "25"), (70, "125")]]
        runs.append(Run(30, 36, 65, "+ ="))
        md = "Total\n\nPrice\n\nFees\n\n+ =\n\n125\n\n100\n\n25"
        self.assertIn("| 100 | 25 | 125 |", layout.equation(runs, md))
        self.assertEqual(layout.equation(runs, md + "%"), md + "%")

    def test_graph(self):
        coords = [(50, 50), (50, 10), (10, 70), (90, 70)]
        shapes = [(x - 8, y - 8, 16, 16) for x, y in coords]
        runs = [
            Run(x - 3, y, x + 3, v)
            for (x, y), v in zip(coords, ["Root", "Aaa", "Bbb", "Ccc"])
        ]
        edges = [(coords[0], c) for c in coords[1:]]
        md = "Aaa\n\nRoot\n\nBbb\n\nCcc"
        self.assertTrue(layout.tree(runs, shapes, edges, md).startswith("- Root\n  - "))
        self.assertEqual(layout.tree(runs, shapes, edges[:-1], md), md)

    def test_reject_partial_and_duplicate(self):
        for md in (
            "Words here and more",
            "Words here\n\nWords here",
            "[Words here](url)",
        ):
            self.assertEqual(layout.replace_region(md, "Words here", "replacement"), md)

    def test_nesting(self):
        first = "- I. First\n\n  - a. cat\n\n- II. Second\n\n  - a. dog\n\n"
        last = "- III. Last\n\n- a. foo\n- b. bar"
        self.assertIn("  - b. bar", layout.nest(first + last))
        self.assertEqual(layout.nest(last), last)

    def test_crop(self):
        prev = "100 HOURS of video\n\nNEW VIDEO RELEASES"
        curr = "E\nV\nE\nR\nY\nHOURS\nof video\nTitle 12\nNEW VIDEO RELEASES\nMore"
        self.assertEqual(layout.clipped_header("", curr, "Title 12")[0], curr)
        self.assertTrue(
            layout.clipped_header(prev, curr, "Title 12")[0].startswith("NEW")
        )

    def test_numbered_lines(self):
        md = "[^4-2]: Example answer"
        self.assertEqual(
            layout.numbered_lines("2. Example answer", md), "2. Example answer"
        )
        self.assertEqual(layout.numbered_lines("Different", md), md)
        linked = "Question[^4-2]\n" + md
        self.assertEqual(layout.numbered_lines("2. Example answer", linked), linked)
        self.assertEqual(layout.numbered_lines("2. Example answer", md, {"4-2"}), md)

    def test_interleaved_examples(self):
        a = "The examiner looks closely at the"
        b = "evidence before reaching a decision."
        md = "- " + a + "\n\nSample: one\n\nSample: two\n\n" + b + "\n\nSample: three"
        self.assertIn(a + " " + b, layout.interrupted(a + "\n" + b, md))

    def test_bold_bullet_is_a_list_item(self):
        self.assertEqual(layout.bullet_headings("#### • It uses phrases\n\n## Title"), "- It uses phrases\n\n## Title")

    def test_item_cut_at_the_foot_of_a_column(self):
        source = ("• Contrast examines two or\nmore items for similarities and differences.\n"
                  "• Definition clarifies a term.\n• Answers move back and forth\nfrom questions to answers in a row.")
        md = ("- Contrast examines two or\n\n- Definition clarifies a term.\n\n- Answers move back and forth\n\n"
              "more items for similarities and differences.\n\nfrom questions to answers in a row.")
        out = ("- Contrast examines two or more items for similarities and differences.\n\n"
               "- Definition clarifies a term.\n\n- Answers move back and forth from questions to answers in a row.")
        self.assertEqual(layout.split_items(source, md), out)
        self.assertEqual(layout.split_items("unrelated", md), md)

    def test_sentence_continues_with_a_bracket_or_a_name(self):
        a = "One of the studies on this subject was made by the"
        for b in ("(rather small) group of authors.", "American Medical Association."):
            self.assertEqual(layout.join_prose(a + "\n" + b, a + "\n\n" + b), a + " " + b)
        item = "Uncover what you enjoy doing and what you hate doing, and"
        self.assertEqual(layout.join_prose(item + "\nShed light on it.", item + "\n\nShed light on it."),
                         item + "\n\nShed light on it.")
        for b in ("(a) first choice of the list", "2004 was the first year."):
            self.assertEqual(layout.join_prose(a + "\n" + b, a + "\n\n" + b), a + "\n\n" + b)

    def test_column_order(self):
        lines = [
            f"{n} Unit\nSection start {n * 2}\nSection end {n * 2 + 1}"
            for n in range(1, 6)
        ]
        s = "\n".join(lines)
        md = lines[-1] + "\n\n1. Unit" + s[len("1 Unit") : s.rindex("5 Unit")]
        self.assertTrue(layout.outline(s, md).startswith("#### 1 Unit"))
        self.assertEqual(layout.outline(s, md + " USD"), md + " USD")
