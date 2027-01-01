from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import Mock

from PIL import Image

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import convert_books as books
import inline
from inline import Char, Picture
from reading import write_reading_files


def image(n):
    return f"![](<media/imageFile{n}.png>)"


def page(*lines):
    """Lay out 10 pt wide characters. {n} or {n:height} is a picture 30 pt wide."""
    chars, pictures = [], {}
    for row, line in enumerate(lines):
        x, y = 50, 700 - 20 * row
        for part in inline.re.findall(r"\{\d+(?::\d+)?\}|.", line):
            if part[0] == "{" and len(part) > 1:
                n, _, height = part[1:-1].partition(":")
                height = int(height or 12)
                pictures[f"imageFile{n}.png"] = Picture(f"imageFile{n}.png", x, y + 6 - height / 2, x + 30, y + 6 + height / 2)
                x += 30
                continue
            if part != " ":
                chars.append(Char(part, x, y, x + 10, y + 12))
            x += 10
    return chars, pictures


class InlineTests(unittest.TestCase):
    def place(self, lines, md):
        chars, pictures = page(*lines)
        result, moved = inline.place(chars, pictures, md)
        self.assertEqual(inline.printed(result)[0], inline.printed(md)[0])
        self.assertEqual(result.count("!["), md.count("!["))
        return result, len(moved)

    def test_formulas_return_to_their_sentence(self):
        result = self.place(["build the sub-statements {1} and {2}. The", "operators in these clue you in"],
                            "build the *sub-statements* and. The operators in these **clue** you in\n\n"
                            f"{image(1)}\n\n{image(2)}\n\nNext paragraph")
        self.assertEqual(result, (f"build the *sub-statements* {image(1)} and {image(2)}. The operators in these "
                                  "**clue** you in\n\nNext paragraph", 2))

    def test_a_sentence_cut_at_the_picture_is_joined(self):
        result = self.place(["substitute the statement {1} for the statement", "{2}. As the following table verifies"],
                            f"substitute the statement for the statement\n\n{image(1)}\n\n{image(2)}\n\n"
                            ". As the following table verifies")
        self.assertEqual(result, (f"substitute the statement {image(1)} for the statement {image(2)}. "
                                  "As the following table verifies", 2))

    def test_repeated_steps_keep_their_own_formula(self):
        result = self.place(["copy the premises:", "1. {1} P", "2. {2} P", "3. {3} P"],
                            f"copy the premises:\n\n1. **P**\n\n{image(1)}\n\n2. **P**\n\n{image(2)}\n\n3. **P**\n\n{image(3)}")
        self.assertEqual(result, (f"copy the premises:\n\n1. {image(1)} **P**\n\n2. {image(2)} **P**\n\n"
                                  f"3. {image(3)} **P**", 3))

    def test_start_and_end_of_a_paragraph(self):
        result = self.place(["Consider the statement {1}", "{2} is true in this model"],
                            f"Consider the statement\n\n{image(1)}\n\n{image(2)}\n\n- is true in this model")
        self.assertEqual(result, (f"Consider the statement {image(1)}\n\n- {image(2)} is true in this model", 2))

    def test_pictures_in_a_row_keep_their_order(self):
        result = self.place(["the statements {2} {1} are equal here"],
                            f"the statements are equal here\n\n{image(1)}\n\n{image(2)}")
        self.assertEqual(result, (f"the statements {image(2)} {image(1)} are equal here", 2))

    def test_other_pictures_keep_their_block(self):
        text = "Some words that stand beside the picture"
        for lines in (["Some words that stand beside the picture", "{1}"],  # A displayed formula.
                      ["Some words that stand beside {1:60} the picture"],  # An icon or a figure.
                      ["Some words that stand beside {1:1} the picture"],  # A rule.
                      ["Some words that stand beside the picture" + " " * 9 + "{1}"]):  # Another column.
            md = f"{text}\n\n{image(1)}"
            self.assertEqual(self.place(lines, md), (md, 0))
        chars, pictures = page(text)
        over = {"imageFile1.png": Picture("imageFile1.png", 60, 700, 120, 712)}
        self.assertEqual(inline.place(chars, over, md), (md, set()))

    def test_an_uncertain_place_is_not_guessed(self):
        line = "the same words {1} on this line"
        md = f"the same words on this line\n\n(Moved)\n\nthe same words on this line\n\n{image(1)}"
        self.assertEqual(self.place([line, line.replace("{1} ", "")], md), (md, 0))
        md = f"text that the page does not have\n\n{image(1)}"
        chars, pictures = page(line)
        self.assertEqual(inline.place(chars, pictures, md), (md, set()))

    def test_tables_are_left_alone(self):
        lines = ["the first cell {1} the second cell"]
        for md in (f"<table>\n  <tr>\n    <td>the first cell the second cell</td>\n  </tr>\n</table>\n\n{image(1)}",
                   f"|the first cell the second cell|\n|---|\n\n{image(1)}"):
            self.assertEqual(self.place(lines, md), (md, 0))

    def test_one_failure_does_not_hold_back_the_others(self):
        md = f"the statement is true here\n\n{image(1)}\n\nUnrelated\n\n{image(2)}"
        result = self.place(["the statement {1} is true here", "words that are missing {2} entirely"], md)
        self.assertEqual(result, (f"the statement {image(1)} is true here\n\nUnrelated\n\n{image(2)}", 1))

    def test_pictures_are_read_from_nested_json(self):
        node = {"type": "image", "page number": 3, "bounding box": [1, 2, 3, 4], "source": "media/imageFile7.png"}
        found = inline.read_pictures({"kids": [{"list items": [{"kids": [node]}]}]})
        self.assertEqual(found[3], {"imageFile7.png": Picture("imageFile7.png", 1, 2, 3, 4)})

    def test_a_formula_in_a_sentence_is_not_quoted_by_ocr(self):
        with tempfile.TemporaryDirectory() as temp:
            media = Path(temp) / "fast" / "media"
            media.mkdir(parents=True)
            Image.new("RGB", (60, 24)).save(media / "imageFile1.png")
            engine = Mock()
            pages = {1: f"statement {image(1)} is true"}
            before = dict(pages)
            books.add_image_text(engine, Path(temp), pages, [{"page": 1, "issues": [], "pass": "fast"}],
                                 {1: {"imageFile1.png"}})
            engine.read_image.assert_not_called()
            self.assertEqual(pages, before)

    def test_a_formula_in_a_heading_stays_out_of_the_contents(self):
        with tempfile.TemporaryDirectory() as temp:
            picture = "![](<media/0123456789abcdef01234567.png>)"
            chapters = write_reading_files(Path(temp), f"# Using {picture} twice\n\nText\n", "Book")
            self.assertEqual(chapters[0]["title"], "Using twice")
            self.assertIn("(<../media/", (Path(temp) / chapters[0]["file"]).read_text(encoding="utf-8"))


if __name__ == "__main__":
    unittest.main()
