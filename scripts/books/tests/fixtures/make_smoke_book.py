"""Generate the original, synthetic three-page fixture used by launcher tests.

Requires ReportLab, Pillow and a local TrueType font with Vietnamese glyphs
(e.g. DejaVu Sans). No external PDF or source text is used. Regenerate with:
python make_smoke_book.py /usr/share/fonts/truetype/dejavu/DejaVuSans.ttf
"""
from pathlib import Path
import sys

from PIL import Image, ImageDraw, ImageFont
from reportlab.lib.utils import ImageReader
from reportlab.pdfgen import canvas


def main(font):
    path = Path(__file__).with_name("books-smoke.pdf")
    doc = canvas.Canvas(str(path), pagesize=(612, 792), invariant=True)
    doc.setTitle("Synthetic Books converter smoke fixture")
    doc.setAuthor("OpenDataLoader PDF fork tests")
    doc.setFont("Helvetica-Bold", 18)
    doc.drawString(60, 720, "Chapter 1: Example accounts")
    doc.setFont("Helvetica", 12)
    doc.drawString(60, 684, "The fictional amounts below are for this regression test only.")
    columns = (60, 230, 370, 495)
    top, height = 652, 30
    rows = (("Item", "Quarter A", "Quarter B"), ("Income", "120", "30"),
            ("Cost", "45", "15"), ("Balance", "75", "15"))
    for i in range(len(rows) + 1):
        y = top - i * height
        doc.line(columns[0], y, columns[-1], y)
    for x in columns:
        doc.line(x, top, x, top - len(rows) * height)
    for i, row in enumerate(rows):
        for x, value in zip(columns, row):
            doc.drawString(x + 12, top - 20 - height * i, value)
    doc.drawString(60, 476, "Net = 150 - 60 = 90")
    doc.drawString(60, 442, "No amount in this illustration is an actual tax liability.")
    doc.showPage()

    doc.setFont("Helvetica-Bold", 18)
    doc.drawString(60, 720, "Chapter 2: Reading order")
    doc.setFont("Helvetica", 12)
    for x, lines in ((60, ("Cedar column begins with a definition.",
                             "Its conclusion comes before the next column.",
                             "Cedar column ends with a reminder.")),
                     (342, ("Maple column starts the next section.",
                            "The conclusion belongs to this column.",
                            "Maple column closes the example."))):
        for i, line in enumerate(lines):
            doc.drawString(x, 664 - 18 * i, line)
    doc.line(60, 555, 230, 555)
    doc.setFont("Helvetica", 10)
    doc.drawString(60, 537, "[1] Footnote: All labels and figures are invented for testing.")
    doc.showPage()

    # The final page has pixels only; no text layer. This catches silent
    # omission when OCR is disabled and tests real Vietnamese OCR when enabled.
    image = Image.new("RGB", (1700, 2200), "white")
    draw = ImageDraw.Draw(image)
    typeface = ImageFont.truetype(str(font), 64)
    for i, line in enumerate(("Báo cáo thử nghiệm", "Doanh thu bằng một trăm đồng.",
                              "Đây là văn bản tiếng Việt tự tạo.")):
        draw.text((110, 220 + 150 * i), line, font=typeface, fill="black")
    doc.drawImage(ImageReader(image), 0, 0, width=612, height=792)
    doc.showPage()
    doc.save()


if __name__ == "__main__":
    main(Path(sys.argv[1]))
