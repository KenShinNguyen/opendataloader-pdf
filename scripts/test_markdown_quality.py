"""Regression tests for the standalone Markdown postprocessor."""
import json
from pathlib import Path
import runpy
import subprocess
import sys
import tempfile
import unittest

SCRIPT = Path(__file__).with_name("check-markdown-quality.py")
module = runpy.run_path(str(SCRIPT))
check = module["check"]
with_toc = module["with_toc"]


class MarkdownQualityTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)

    def cli(self, *args):
        return subprocess.run([sys.executable, str(SCRIPT.resolve()), *args],
                              cwd=self.root, capture_output=True, text=True)

    def test_repeated_unicode_titles_and_depth(self):
        source = "---\ntitle: Demo\n---\n# Mở đầu\n\n## Ví dụ\n\n## Ví dụ\n\n### Detail\n"
        text = with_toc(source, 2)
        self.assertTrue(text.startswith("---\ntitle: Demo\n---\n<!-- odl:toc -->"))
        self.assertIn("    - [Ví dụ](#odl-section-2)", text)
        self.assertIn("    - [Ví dụ](#odl-section-3)", text)
        self.assertEqual(text.count('<a id="'), 3)
        self.assertIn("### Detail", text)
        self.assertEqual(check(text), {})
        self.assertEqual(module["coverage"](source, "Ví dụ Detail"),
                         module["coverage"](text, "Ví dụ Detail"))

    def test_code_and_links(self):
        text = with_toc("# [Title](url) & [notes]\n\n~~~~\n~~~\n# Fake\n[^a]\n![](bad)\n~~~~\n", 3)
        self.assertIn(r"[Title &amp; \[notes\]](#odl-section-1)", text)
        self.assertEqual(text.count('<a id="'), 1)
        self.assertEqual(check(text, self.root), {})

    def test_outline_integrity(self):
        text = with_toc("# Title\n", 1)
        broken = text.replace("#odl-section-1", "#odl-section-8")
        self.assertEqual(set(check(broken)), {"orphan-anchor", "broken-toc-link"})
        self.assertIn("detached-anchor", check(text.replace("# Title", "Body")))
        self.assertIn("duplicate-anchor", check(text + '<a id="odl-section-1"></a>\n\n# More'))
        with self.assertRaises(ValueError):
            with_toc(text, 1)
        with self.assertRaises(ValueError):
            with_toc("Plain body", 1)

    def test_glyph_check_ignores_punctuation_and_url_queries(self):
        text = ("Ask ‘why?’ or visit https://example.com/watch?v=1.\n"
                "www.example.com/watch?v=2\ncontinued_path?language=en\n"
                "di?erent insu?-cient a�b")
        self.assertEqual(check(text), {"lost-glyph": [4, 4, 4]})

    def test_images(self):
        (self.root / "a b.png").write_bytes(b"image")
        (self.root / "empty.png").touch()
        text = ("![](<a b.png>) ![](a%20b.png) ![](https://example.org/i)\n"
                "![](empty.png)\n![missing](<x y.png>)\n`![](bad)`\n![](data:image/png;base64,abc)")
        self.assertEqual(check(text, self.root), {"missing-image": [2, 3]})

    def test_notes_and_heading_jump(self):
        text = "# A\n### B\n\nCall[^1]: see [^2].\n\n[^1]: First\n[^1]: Second\n"
        self.assertEqual(check(text), {"heading-jump": [2], "duplicate-footnote": [7],
                                       "footnote-mismatch": ["2"]})

    def test_cli_exclusive_output(self):
        (self.root / "in.md").write_text("# Title", encoding="utf-8")
        args = ["in.md", "--toc-output", "out.md", "--json"]
        result = self.cli(*args)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(json.loads(result.stdout), {"defects": {}})
        self.assertEqual(self.cli(*args).returncode, 2)
        self.assertEqual(self.cli("in.md", "--toc-output", "in.md").returncode, 2)
        self.assertEqual((self.root / "in.md").read_text(), "# Title")

    def test_reference_wrap_hyphens(self):
        reference = "devel\u00ad\nopers and procure\u00ad\r\nment"
        self.assertEqual(module["coverage"]("developers and procurement", reference), (1.0, []))
        self.assertLess(module["coverage"]("devel opers and procure ment", reference)[0], 1.0)

    def test_reference_threshold(self):
        (self.root / "in.md").write_text("# Title", encoding="utf-8")
        (self.root / "ref.txt").write_text("Title content", encoding="utf-8")
        result = self.cli("in.md", "--reference", "ref.txt", "--min-coverage", "0.9", "--json")
        self.assertEqual(result.returncode, 1)
        self.assertIn("low-coverage", json.loads(result.stdout)["defects"])
        self.assertEqual(self.cli("in.md", "--min-coverage", "0.9").returncode, 2)


if __name__ == "__main__":
    unittest.main()
