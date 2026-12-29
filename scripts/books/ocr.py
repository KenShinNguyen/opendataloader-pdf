"""Optional offline OCR. No model downloads and no listening server."""
from dataclasses import dataclass
import csv
import html
import io
import os
import re
from pathlib import Path
import shutil
import subprocess
import unicodedata

from PIL import Image

MIN_CONFIDENCE = 60
MIN_IMAGE_WORDS = 3
TICK_BOX = re.compile(r"[©®O0CQ()]{1,3}(?<!\d)|\(\)")


@dataclass(frozen=True)
class Tesseract:
    executable: str
    languages: str
    tessdata: Path | None = None

    @classmethod
    def detect(cls, requested):
        path = shutil.which("tesseract")
        if not path:
            for root in (os.getenv("ProgramFiles"), os.getenv("LOCALAPPDATA")):
                if root:
                    candidate = Path(root) / "Tesseract-OCR" / "tesseract.exe"
                    if candidate.is_file():
                        path = str(candidate)
                        break
        if not path:
            return None
        result = subprocess.run([path, "--list-langs"], capture_output=True, timeout=15,
                                encoding="utf-8", errors="replace", check=True)
        available = set(result.stdout.splitlines())
        wanted = ["vie", "eng"] if requested == "auto" else requested.split("+")
        languages = [lang for lang in wanted if lang in available]
        if not languages or (requested != "auto" and languages != wanted):
            return None
        # Tesseract 5 reports the actual data directory, including the
        # effect of TESSDATA_PREFIX. Older versions might not; OCR still
        # works, but cache_identity will refuse to reuse unknown results.
        match = re.search(r'^List of available languages in "([^"]+)"', result.stdout, re.M)
        directory = Path(match[1]).resolve() if match else None
        return cls(path, "+".join(languages), directory if directory and directory.is_dir() else None)

    def read(self, page):
        # Limit peak bitmap size on oversized posters and foldouts.
        scale = min(300 / 72, 5000 / max(page.get_size()))
        bitmap = page.render(scale=scale, grayscale=True)
        try:
            with io.BytesIO() as data:
                bitmap.to_pil().save(data, format="PNG", dpi=(round(scale * 72),) * 2)
                output = self._run(data.getvalue())
        finally:
            bitmap.close()
        text = unicodedata.normalize("NFC", output).strip()
        # OCR output is plain text, never trust it as active HTML or image markup.
        return html.escape(text, quote=False).replace("![", "!\\[")

    def _run(self, data, *options, env=None):
        command = [self.executable, "stdin", "stdout", "-l", self.languages]
        if self.tessdata is not None:
            command.extend(["--tessdata-dir", str(self.tessdata)])
        return subprocess.run([*command, *options], input=data, capture_output=True, timeout=180,
                              check=True, env=env).stdout.decode("utf-8")

    def read_image(self, path):
        """Lines of text in an extracted picture, "" between paragraphs, [] when it has none.

        A photograph or a drawing also yields a few "words". They come with a low
        confidence, so only lines that Tesseract itself is sure of are kept.
        """
        with Image.open(path) as image:
            if min(image.size) < 16 or max(image.size) <= 64:
                return []
            if image.mode in ("RGBA", "LA", "P"):
                image = image.convert("RGBA")
                white = Image.new("RGBA", image.size, "white")
                image = Image.alpha_composite(white, image)
            image = image.convert("L")
            # Screen-resolution text is too small for the recogniser.
            scale = min(3, 5000 / max(image.size)) if max(image.size) < 2000 else 1
            if scale > 1:
                image = image.resize([round(side * scale) for side in image.size], Image.Resampling.LANCZOS)
            with io.BytesIO() as data:
                image.save(data, format="PNG", dpi=(300, 300))
                # The caller reads several pictures at once, each on one thread.
                output = self._run(data.getvalue(), "tsv", env={**os.environ, "OMP_THREAD_LIMIT": "1"})
        return confident_lines(output)


def confident_lines(tsv):
    lines = {}
    for row in csv.DictReader(io.StringIO(tsv), delimiter="\t", quoting=csv.QUOTE_NONE):
        if row["level"] == "5" and row["text"].strip():
            key = tuple(int(row[name]) for name in ("block_num", "par_num", "line_num"))
            lines.setdefault(key, []).append((row["text"].strip(), float(row["conf"])))
    result = []
    paragraph = None
    words = 0
    for key, found in lines.items():
        # Circles to tick at the end of a line: "©", "C)", "O".
        while found and TICK_BOX.fullmatch(found[-1][0]):
            found.pop()
        if not found or sum(conf for _, conf in found) < MIN_CONFIDENCE * len(found):
            continue
        text = unicodedata.normalize("NFC", " ".join(word for word, _ in found))
        # "| must rush": a capital I on its own is often read as a bar.
        text = re.sub(r"(?<!\S)\|(?= [a-z])", "I", text)
        text = re.sub(r"[.…_]{6,}", "…………", text)
        text = re.sub(r"^[e¢«*] (?=[A-Z])", "• ", text)
        # Strokes of a drawing come out as single letters and signs.
        pieces = text.split()
        if sum(bool(re.search(r"[^\W\d_]{2}|\d|…|^[AaI&•–—-]$", piece)) for piece in pieces) < 0.6 * len(pieces):
            continue
        if result and key[:2] != paragraph:
            result.append("")
        paragraph = key[:2]
        result.append(text)
        words += len(re.findall(r"[^\W\d_]{2,}", text))
    return result if words >= MIN_IMAGE_WORDS else []
