"""Optional offline OCR. No model downloads and no listening server."""
from dataclasses import dataclass
import html
import io
import os
from pathlib import Path
import shutil
import subprocess
import unicodedata


@dataclass(frozen=True)
class Tesseract:
    executable: str
    languages: str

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
        return cls(path, "+".join(languages))

    def read(self, page):
        # Limit peak bitmap size on oversized posters and foldouts.
        scale = min(300 / 72, 5000 / max(page.get_size()))
        bitmap = page.render(scale=scale, grayscale=True)
        try:
            with io.BytesIO() as data:
                bitmap.to_pil().save(data, format="PNG", dpi=(round(scale * 72),) * 2)
                result = subprocess.run(
                    [self.executable, "stdin", "stdout", "-l", self.languages],
                    input=data.getvalue(), capture_output=True, timeout=180, check=True)
        finally:
            bitmap.close()
        text = unicodedata.normalize("NFC", result.stdout.decode("utf-8")).strip()
        # OCR output is plain text, never trust it as active HTML or image markup.
        return html.escape(text, quote=False).replace("![", "!\\[")
