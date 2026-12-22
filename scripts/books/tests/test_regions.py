import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from quality import Reference, assess
from regions import (Run, Shape, between_items, examples, exponents, flow, fragments, merged_cells,
                     numbered_paragraphs, parallel, scattered_captions, split_words)


class RegionTests(unittest.TestCase):
    def test_fragments(self):
        src = "So many sentences for middle-class readers"
        self.assertEqual(
            fragments(src, "S o many sen tences for middleclass readers"), src
        )
        self.assertEqual(fragments(src, "[middleclass](url)"), "[middleclass](url)")
        self.assertEqual(fragments("a part apart", "a part"), "a part")

    def test_numbers(self):
        runs = [
            Run(100, 80, 200, "Opening sentence"),
            Run(100, 110, 200, "Second paragraph"),
            Run(430, 80, 440, "6"),
            Run(430, 110, 440, "7"),
        ]
        md = "Opening sentence Second paragraph\n\n6.\n7."
        self.assertEqual(
            numbered_paragraphs(runs, 500, md),
            "**6** Opening sentence\n\n**7** Second paragraph",
        )
        for bad in [
            md + "\n8.",
            md.replace("6.", "5."),
            md.replace("Opening", "Unknown"),
            md.replace("6.", "6.\nOther"),
        ]:
            self.assertEqual(numbered_paragraphs(runs, 500, bad), bad)
        self.assertIn(
            "check-paragraph-labels", assess(Reference(md, "text", False), md)["issues"]
        )

    def test_dropped_margin_numbers_return_to_their_paragraphs(self):
        runs = [
            Run(100, 80, 200, "Opening sentence"),
            Run(100, 110, 200, "Second paragraph"),
            Run(430, 80, 440, "9"),
        ]
        md = "## Opening sentence\n\nSecond paragraph"
        self.assertEqual(numbered_paragraphs(runs, 500, md), "## **9** Opening sentence\n\nSecond paragraph")
        for bad in [md + " 9", md.replace("## Opening", "The opening")]:
            self.assertEqual(numbered_paragraphs(runs, 500, bad), bad)

    def test_label_inside_a_sentence_does_not_split_it(self):
        runs = [
            Run(100, 80, 200, "First paragraph here"),
            Run(100, 110, 200, "marijuana is stronger"),
            Run(430, 80, 440, "6"),
            Run(430, 110, 440, "7"),
        ]
        md = "First paragraph here says that marijuana is stronger.\n\n6.\n7."
        self.assertEqual(numbered_paragraphs(runs, 500, md),
                         "**6** First paragraph here says that **7** marijuana is stronger.")

    def test_split_words_need_the_whole_word_in_the_pdf(self):
        src = "“Our gang paces the pier like silent smiles . . .” (Warning: a part)"
        self.assertEqual(split_words([], src, "“Our gang p aces the p ier l i ke s i lent smile s . . .” ( Warning: a part)"), src)
        self.assertEqual(split_words([], "apart from a part", "a part"), "a part")
        self.assertEqual(split_words([], "manage acomplicated process", "manage a complicated process"),
                         "manage a complicated process")
        subscript = [Run(100, 80, 106, "y", 700, 10), Run(106, 82, 120, "prev", 698, 7)]
        self.assertEqual(split_words(subscript, "that yprev is", "that y prev is"), "that y prev is")

    def test_margin_numbers_beside_a_chart(self):
        runs = [
            Run(100, 80, 200, "Opening sentence"),
            Run(100, 110, 200, "Second paragraph"),
            Run(430, 80, 440, "6"),
            Run(430, 110, 440, "7"),
        ]
        md = "Opening [sentence]\n\nSecond paragraph\n\n0\n\n6\n\n12\n\nCaption\n\n6.\n7."
        runs[0] = Run(100, 80, 200, "Opening [sentence]")
        self.assertEqual(numbered_paragraphs(runs, 500, md),
                         "**6** Opening [sentence]\n\n**7** Second paragraph\n\n0\n\n6\n\n12\n\nCaption")

    def test_single_margin_number_is_not_a_page_number(self):
        text = "A paragraph long enough to fill the line"
        md = "Before it.\n\n" + text + " and more of the same text\n\n7"
        runs = [Run(100, 300, 400, text), Run(430, 300, 440, "7")]
        self.assertEqual(numbered_paragraphs(runs, 500, md), md)
        runs.append(Run(100, 313, 400, "and more of the same text"))
        self.assertEqual(numbered_paragraphs(runs, 500, md),
                         "Before it.\n\n**7** " + text + " and more of the same text")

    def test_issue_number_stays_tight(self):
        src = "Science News, 160(16), 244. See chapter (16)"
        self.assertEqual(split_words([], src, "Science News, 160 (16), 244. See chapter (16)"), src)

    def test_tall_cell_is_split_into_the_rows_beside_it(self):
        table = ("<table>\n  <tr>\n    <td>Books</td>\n    <td rowspan=\"2\">Nonfiction, fiction<br><br>"
                 "Forms, statistics</td>\n  </tr>\n  <tr>\n    <td>Government</td>\n  </tr>\n</table>")
        runs = [Run(10, 80, 60, "Books"), Run(100, 80, 200, "Nonfiction, fiction"),
                Run(10, 110, 60, "Government"), Run(100, 110, 200, "Forms, statistics")]
        self.assertEqual(merged_cells(runs, table),
                         "<table>\n  <tr>\n    <td>Books</td>\n    <td>Nonfiction, fiction</td>\n  </tr>\n"
                         "  <tr>\n    <td>Government</td>\n    <td>Forms, statistics</td>\n  </tr>\n</table>")
        runs[3] = Run(100, 95, 200, "Forms, statistics")
        self.assertEqual(merged_cells(runs, table), table)

    def test_captions_return_to_their_figures(self):
        runs = [Run(10, 50, 60, "First chart"), Run(10, 90, 60, "Figure 1. One"),
                Run(10, 120, 60, "Second chart"), Run(10, 190, 60, "Figure 2. Two")]
        md = "First chart\n\n- Figure 1. One\n- Figure 2. Two\n\nSecond chart"
        self.assertEqual(scattered_captions(runs, md),
                         "First chart\n\nFigure 1. One\n\nSecond chart\n\nFigure 2. Two")
        close = [*runs[:3], Run(10, 102, 60, "Figure 2. Two")]
        self.assertEqual(scattered_captions(close, md), md)

    def test_paragraph_between_list_items(self):
        texts = ["First bullet with enough words", "Second bullet with enough words",
                 "Diction is a choice of words here"]
        runs = [Run(120, 80, 300, "• " + texts[0]), Run(120, 140, 300, "• " + texts[1]), Run(100, 110, 300, texts[2])]
        md = f"- {texts[0]}\n- {texts[1]}\n\n{texts[2]}"
        self.assertEqual(between_items(runs, md), f"- {texts[0]}\n\n{texts[2]}\n\n- {texts[1]}")
        beside = [*runs[:2], Run(320, 110, 420, texts[2])]
        self.assertEqual(between_items(beside, md), md)

    def test_powers(self):
        runs = [Run(100, 80, 140, "a massive 10,000", 700, 10), Run(140, 76, 144, "4", 704, 6),
                Run(146, 80, 200, "options", 700, 10)]
        self.assertEqual(exponents(runs, "a massive 10,000 4 options"), "a massive 10,000<sup>4</sup> options")
        level = [runs[0], Run(140, 76, 144, "4", 700, 10)]
        self.assertEqual(exponents(level, "a massive 10,000 4 options"), "a massive 10,000 4 options")
        md = "a massive 10,000<sup>4</sup> options"
        self.assertEqual([], assess(Reference("a massive 10,0004 options", "text", False), md)["missing_numbers"])

    def test_examples(self):
        a, b = "- First: note", "- Second: note"
        x, y = "Example: one\n\nFix: 1", "Example: two\n\nFix: 2"
        md = f"{a}\n\n{b}\n\n{x}\n\n{y}"
        self.assertEqual(examples(md, md), f"{a}\n\n{x}\n\n{b}\n\n{y}")
        self.assertEqual(examples("", md.replace(y, "Other")), md.replace(y, "Other"))

    def test_columns(self):
        runs = [
            Run(x, 80 + 12 * i, x + 40, f"{name}{i}")
            for x, name in [(80, "Left"), (180, "Right")]
            for i in range(4)
        ]
        md = " ".join(r.text for r in runs)
        self.assertIn("| Left3 | Right3 |", parallel(runs, md))
        self.assertEqual(parallel(runs[:-1], md), md)

    def test_flow(self):
        names = ["Check", "Yes", "No", "Finish"]
        runs = [
            Run(x + 5, 110, x + 25, name) for x, name in zip([10, 100, 190, 280], names)
        ]
        boxes = [Shape(r.x - 5, 100, r.x + 35, 120, ((0, 0),) * 5, False) for r in runs]
        paths = boxes.copy()
        for a, b in [(50, 100), (50, 190), (140, 280)]:
            y = {100: 101, 190: 110, 280: 119}[b]
            paths.append(Shape(a, y, b - 6, y, ((a, y), (b - 6, y)), False))
            paths.append(
                Shape(b - 6, y, b, y + 2, ((b - 6, y),) * 3 + ((b, y),) * 4, False)
            )
        md = " ".join(names)
        self.assertIn("Check → Yes → Finish", flow(runs, paths, md))
        self.assertEqual(flow(runs, paths[:-1], md), md)

    def test_label_above_indented_paragraph(self):
        runs = [Run(440, y, 450, str(n)) for n, y in enumerate([80, 110, 140, 170], 1)]
        runs += [
            Run(120, 80, 300, "First paragraph"),
            Run(120, 110, 300, "Second paragraph"),
            Run(102, 140, 290, "continues on another line."),
            Run(120, 154, 350, "Third paragraph begins here."),
            Run(120, 170, 350, "Fourth paragraph"),
        ]
        md = "First paragraph\n\nSecond paragraph continues on another line.\n\nThird paragraph begins here.\n\nFourth paragraph\n\n1.\n2.\n3.\n4."
        self.assertIn(
            "another line.\n\n**3** Third paragraph", numbered_paragraphs(runs, 500, md)
        )
