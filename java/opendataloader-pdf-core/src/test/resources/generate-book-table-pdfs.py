#!/usr/bin/env python3
"""
Generate the two small book-layout table PDFs used by BookLayoutTablesIntegrationTest.

rotated-table.pdf   a ruled table printed sideways (rotated 90 degrees counter-clockwise),
                    as books do with a table too wide for portrait.
continued-table.pdf a ruled table that runs over a page break, its second half under a
                    "TABLE 9.1 (Continued)" caption with the header row repeated.

Usage: python3 generate-book-table-pdfs.py   (needs reportlab)
"""
from reportlab.lib.pagesizes import letter
from reportlab.pdfgen import canvas

ROWS = [["School", "Design", "Planning", "Positioning"],
        ["Sources", "Selznick", "Ansoff", "Porter"],
        ["Base discipline", "None", "Urban planning", "Economics"],
        ["Intended message", "Fit", "Formalize", "Analyze"]]
WIDTHS = [110, 90, 100, 100]
ROW_HEIGHT = 22


def draw_grid(c, rows, x0, y_top):
    for r, row in enumerate(rows):
        x = x0
        y = y_top - (r + 1) * ROW_HEIGHT
        for k, cell in enumerate(row):
            c.rect(x, y, WIDTHS[k], ROW_HEIGHT)
            c.drawString(x + 4, y + 7, cell)
            x += WIDTHS[k]


def rotated():
    c = canvas.Canvas("rotated-table.pdf", pagesize=letter)
    c.setFont("Times-Roman", 11)
    c.drawString(72, 740, "Body text before the table on this page, an ordinary paragraph.")
    c.saveState()
    c.translate(450, 120)
    c.rotate(90)
    c.drawString(0, len(ROWS) * ROW_HEIGHT + 10, "TABLE 2.1 Ten schools of strategy making")
    draw_grid(c, ROWS, 0, len(ROWS) * ROW_HEIGHT)
    c.restoreState()
    c.showPage()
    c.save()


def continued():
    header = ["Domain", "Learning", "Questions", "Outcome"]
    body = [["Surf %d" % i, "Content %d" % i, "What %d" % i, "Result %d" % i] for i in range(1, 7)]
    c = canvas.Canvas("continued-table.pdf", pagesize=letter)
    c.setFont("Times-Roman", 11)
    c.drawString(72, 740, "TABLE 9.1 The surf and dive learning domains")
    draw_grid(c, [header] + body[:3], 72, 720)
    c.showPage()
    c.setFont("Times-Roman", 11)
    c.drawString(72, 740, "TABLE 9.1 (Continued)")
    draw_grid(c, [header] + body[3:], 72, 720)
    c.drawString(72, 560, "Body text after the table.")
    c.showPage()
    c.save()


if __name__ == "__main__":
    rotated()
    continued()
