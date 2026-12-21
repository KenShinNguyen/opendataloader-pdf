#!/usr/bin/env python3
"""
Generate the PDFs used by AnnotationOutputIntegrationTest and GlyphNamesTest.

annotations.pdf   links, a filled form, comments and one hidden note, none of which are
                  part of the page's own text.
glyph-names.pdf   an embedded CFF font whose /ToUnicode maps the old-style "1" and the
                  minus sign to U+FFFD while the glyphs are named one.SP and minus.

Usage: python3 generate-annotation-and-glyph-pdfs.py   (needs reportlab, pypdf, fonttools)
"""
import io

from fontTools.fontBuilder import FontBuilder
from fontTools.pens.t2CharStringPen import T2CharStringPen
from pypdf import PdfReader, PdfWriter
from pypdf.generic import (ArrayObject, DecodedStreamObject, DictionaryObject, FloatObject,
                           NameObject, NumberObject, TextStringObject)
from reportlab.pdfgen import canvas


def annotations():
    buffer = io.BytesIO()
    c = canvas.Canvas(buffer, pagesize=(612, 792), invariant=1)
    c.setFont("Helvetica", 12)
    width = c.stringWidth

    def link(line, words, y, uri, skip=0):
        x = 72 + width(line[:line.index(words, skip)], "Helvetica", 12)
        c.linkURL(uri, (x, y - 3, x + width(words, "Helvetica", 12), y + 10))

    lines = {
        720: "The full method is described in the project handbook for new readers.",
        690: "Read more here about the first study, or here about the second study.",
        660: "Contact the office at www.example.org during opening hours every day.",
        630: "This sentence was marked by a reviewer because it needs a source.",
    }
    for y, line in lines.items():
        c.drawString(72, y, line)
    link(lines[720], "project handbook", 720, "https://example.org/handbook?a=1&b=2")
    link(lines[690], "here", 690, "https://example.org/first")
    link(lines[690], "here", 690, "https://example.org/second", 20)
    link(lines[660], "www.example.org", 660, "https://www.example.org/")
    form = c.acroForm
    form.textfield(name="full_name", tooltip="Full name", value="Nguyen Van An", x=72, y=560, width=200, height=20)
    form.textfield(name="secret", tooltip="Access code", value="hunter2", x=72, y=530, width=200, height=20,
                   fieldFlags="password")
    form.textfield(name="empty", tooltip="Remarks", value="", x=72, y=500, width=200, height=20)
    form.checkbox(name="agree", tooltip="I agree", checked=True, x=72, y=470)
    form.checkbox(name="news", tooltip="Send news", checked=False, x=120, y=470)
    form.choice(name="country", tooltip="Country", value="VN", options=[("Viet Nam", "VN"), ("Japan", "JP")],
                x=72, y=430, width=120, height=20)
    c.showPage()
    c.setFont("Helvetica", 12)
    c.drawString(72, 720, "The second page has no annotations at all, only this one sentence.")
    c.save()

    writer = PdfWriter(clone_from=PdfReader(buffer))
    marked = "needs a source"
    left = 72 + width(lines[630][:lines[630].index(marked)], "Helvetica", 12)
    right = left + width(marked, "Helvetica", 12)

    def note(subtype, rect, contents, **extra):
        entry = DictionaryObject({
            NameObject("/Type"): NameObject("/Annot"), NameObject("/Subtype"): NameObject(subtype),
            NameObject("/Rect"): ArrayObject(FloatObject(round(v, 2)) for v in rect),
            NameObject("/Contents"): TextStringObject(contents)})
        entry.update({NameObject("/" + k): v for k, v in extra.items()})
        writer.pages[0]["/Annots"].get_object().append(writer._add_object(entry))

    corners = [left, 640, right, 640, left, 627, right, 627]
    note("/Highlight", (left, 627, right, 640), "Cite the 2024 survey", T=TextStringObject("Lan"),
         QuadPoints=ArrayObject(FloatObject(round(v, 2)) for v in corners))
    note("/FreeText", (72, 380, 300, 400), "Draft, not for release")
    note("/Text", (400, 380, 420, 400), "Hidden instruction", F=NumberObject(2))
    writer.write("annotations.pdf")


def glyph_names():
    shapes = {".notdef": 0, "three.SP": 3, "one.SP": 1, "four.SP": 4, "x": 5, "minus": 2, "two": 6, "space": 0}
    names = list(shapes)
    pens = {}
    for name, bars in shapes.items():
        pen = T2CharStringPen(600, None)
        for i in range(bars):
            pen.moveTo((60 + 80 * i, 0))
            pen.lineTo((100 + 80 * i, 0))
            pen.lineTo((100 + 80 * i, 650))
            pen.lineTo((60 + 80 * i, 650))
            pen.closePath()
        pens[name] = pen.getCharString()
    builder = FontBuilder(1000, isTTF=False)
    builder.setupGlyphOrder(names)
    builder.setupCharacterMap({ord("x"): "x"})
    builder.setupCFF("ABCDEF+Sample", {"FullName": "Sample"}, pens, {})
    builder.setupHorizontalMetrics({name: (600, 0) for name in names})
    builder.setupHorizontalHeader(ascent=800, descent=-200)
    builder.setupPost()
    program = builder.font.getTableData("CFF ")

    writer = PdfWriter()
    page = writer.add_blank_page(400, 200)

    def stream(data, **extra):
        result = DecodedStreamObject()
        result.set_data(data)
        result.update({NameObject("/" + k): v for k, v in extra.items()})
        return writer._add_object(result)

    codes = {65: "three.SP", 66: "one.SP", 67: "four.SP", 68: "x", 69: "minus", 70: "two", 32: "space"}
    unicode = {65: 0x33, 66: 0xFFFD, 67: 0x34, 68: 0x78, 69: 0xFFFD, 70: 0x32, 32: 0x20}
    cmap = ("/CIDInit /ProcSet findresource begin 12 dict begin begincmap /CMapName /X def /CMapType 2 def\n"
            "1 begincodespacerange <00> <FF> endcodespacerange\n%d beginbfchar\n%s\nendbfchar\n"
            "endcmap end end" % (len(unicode), "\n".join("<%02X> <%04X>" % i for i in unicode.items())))
    differences = ArrayObject()
    for code, name in codes.items():
        differences += [NumberObject(code), NameObject("/" + name)]
    descriptor = writer._add_object(DictionaryObject({
        NameObject("/Type"): NameObject("/FontDescriptor"), NameObject("/FontName"): NameObject("/ABCDEF+Sample"),
        NameObject("/Flags"): NumberObject(4), NameObject("/ItalicAngle"): NumberObject(0),
        NameObject("/FontBBox"): ArrayObject(NumberObject(v) for v in (0, -200, 600, 800)),
        NameObject("/Ascent"): NumberObject(800), NameObject("/Descent"): NumberObject(-200),
        NameObject("/CapHeight"): NumberObject(650), NameObject("/StemV"): NumberObject(40),
        NameObject("/FontFile3"): stream(program, Subtype=NameObject("/Type1C"))}))
    font = writer._add_object(DictionaryObject({
        NameObject("/Type"): NameObject("/Font"), NameObject("/Subtype"): NameObject("/Type1"),
        NameObject("/BaseFont"): NameObject("/ABCDEF+Sample"), NameObject("/FirstChar"): NumberObject(32),
        NameObject("/LastChar"): NumberObject(70),
        NameObject("/Widths"): ArrayObject(NumberObject(600) for _ in range(32, 71)),
        NameObject("/Encoding"): DictionaryObject({NameObject("/Type"): NameObject("/Encoding"),
                                                   NameObject("/Differences"): differences}),
        NameObject("/ToUnicode"): stream(cmap.encode()), NameObject("/FontDescriptor"): descriptor}))
    page[NameObject("/Resources")] = DictionaryObject({
        NameObject("/Font"): DictionaryObject({NameObject("/F1"): font})})
    page[NameObject("/Contents")] = stream(b"BT /F1 14 Tf 40 120 Td (ABC D E F) Tj ET")
    writer.write("glyph-names.pdf")


if __name__ == "__main__":
    annotations()
    glyph_names()
