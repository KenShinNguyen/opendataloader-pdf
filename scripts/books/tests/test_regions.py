import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from quality import Reference, assess
from regions import Run, Shape, examples, flow, fragments, numbered_paragraphs, parallel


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
