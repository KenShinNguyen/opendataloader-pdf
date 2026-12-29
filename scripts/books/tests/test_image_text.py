from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import Mock

from PIL import Image

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import convert_books as books
from ocr import Tesseract, confident_lines

HEADER = "level\tpage_num\tblock_num\tpar_num\tline_num\tword_num\tleft\ttop\twidth\theight\tconf\ttext\n"


def tsv(*lines):
    rows = []
    for block, line, conf, text in lines:
        for number, word in enumerate(text.split(), 1):
            rows.append(f"5\t1\t{block}\t1\t{line}\t{number}\t0\t0\t9\t9\t{conf}\t{word}\n")
    return HEADER + "".join(rows)


class ConfidentLinesTests(unittest.TestCase):
    def test_keeps_lines_and_paragraphs(self):
        self.assertEqual(confident_lines(tsv((1, 1, 95, "Pay a premium of $20 now"), (1, 2, 95, "or | must accept the risk. ©)"),
                                             (2, 1, 90, "e Office manager"))),
                         ["Pay a premium of $20 now", "or I must accept the risk.", "", "• Office manager"])

    def test_drawings_have_no_text(self):
        self.assertEqual(confident_lines(tsv((1, 1, 25, "several uncertain words here"), (2, 1, 80, "/ = LY _ X"))), [])
        self.assertEqual(confident_lines(tsv((1, 1, 95, "O"), (1, 2, 95, "Yes"))), [])

    def test_a_number_at_the_end_of_a_line_is_not_a_tick_box(self):
        self.assertEqual(confident_lines(tsv((1, 1, 95, "Sample size of group 100"), (1, 2, 95, "Score 0"))),
                         ["Sample size of group 100", "Score 0"])


class ImageTextTests(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.media = self.root / "fast" / "media"
        self.media.mkdir(parents=True)
        self.engine = Mock(spec=["read_image", "languages"])

    def picture(self, number, colour):
        Image.new("RGB", (200, 100), colour).save(self.media / f"imageFile{number}.png")
        return f"![](<media/imageFile{number}.png>)"

    def run_on(self, pages):
        reports = [{"page": n, "issues": [], "pass": "fast"} for n in pages]
        books.add_image_text(self.engine, self.root, pages, reports)
        return reports

    def test_text_of_a_picture_is_quoted_below_it_and_flagged(self):
        self.engine.read_image.return_value = ["1. Best <b>offer</b> [x]", "", "# Not a heading"]
        pages = {1: "Before\n\n" + self.picture(1, "red") + "\n\nAfter", 2: "No picture"}
        reports = self.run_on(pages)
        self.assertEqual(pages[1], "Before\n\n![](<media/imageFile1.png>)\n\n<!-- OCR image -->\n\n"
                         "> 1\\. Best &lt;b&gt;offer&lt;/b&gt; \\[x\\]\n>\n> \\# Not a heading\n\nAfter")
        self.assertEqual((reports[0]["issues"], reports[0]["ocr_images"]), (["verify-ocr"], 1))
        self.assertEqual((pages[2], reports[1]["issues"]), ("No picture", []))
        self.run_on({1: self.picture(1, "red")})
        self.engine.read_image.assert_called_once()

    def test_text_already_on_the_page_is_not_repeated(self):
        self.engine.read_image.return_value = ["Supply and demand curve"]
        text = "Supply and demand curve\n\n" + self.picture(1, "red")
        pages = {1: text}
        self.assertEqual(self.run_on(pages)[0]["issues"], [])
        self.assertEqual(pages[1], text)

    def test_logos_tables_and_scans_are_left_alone(self):
        self.engine.read_image.return_value = ["Words of the picture"]
        logo = [self.picture(n, "blue") for n in range(1, 4)]
        before = {1: logo[0], 2: logo[1], 3: logo[2], 4: "| " + self.picture(4, "red") + " | b |",
                  5: "<!-- OCR -->\n\nScan\n\n" + self.picture(5, "green")}
        pages = dict(before)
        self.run_on(pages)
        self.assertEqual(pages, before)

    def test_failure_is_reported_and_can_be_retried(self):
        self.engine.read_image.side_effect = OSError("no engine")
        pages = {1: self.picture(1, "red")}
        with self.assertLogs(level="ERROR"):
            self.assertEqual(self.run_on(pages)[0]["issues"], ["ocr-failed"])
        self.assertEqual(list(self.root.glob("ocr-image-*.json")), [])

    def test_small_pictures_are_not_read(self):
        path = self.media / "imageFile1.png"
        Image.new("RGB", (32, 32)).save(path)
        self.assertEqual(Tesseract("/missing", "eng").read_image(path), [])


if __name__ == "__main__":
    unittest.main()
