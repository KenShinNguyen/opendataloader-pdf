"""Page-level checks against an independent PDFium text extraction."""
from collections import Counter
import ctypes
from dataclasses import dataclass
import html
from pathlib import Path
import re
import runpy
import unicodedata

import pypdfium2 as pdfium

# Reuse the repo's checks for headings, footnotes and lost glyphs.
HERE = Path(__file__).resolve().parent
CHECKER = HERE / "check-markdown-quality.py"
if not CHECKER.exists():
    CHECKER = HERE.parent / CHECKER.name
checker = runpy.run_path(str(CHECKER))
check_document = checker["check"]

MARKER = "<!-- PDF page %page-number% -->"
PAGE = re.compile(r"^<!-- PDF page (\d+) -->[ \t]*$", re.M)
ANNOTATIONS = re.compile(r"^<!-- PDF annotations: page \d+ -->[ \t]*$", re.M)
IMAGE = re.compile(r"!\[((?:\\.|[^\]\\])*)\]\(<media/(imageFile\d+\.png)>\)")
GLYPH = re.compile(r"\ufffd|[\ue000-\uf8ff]|(?<=[^\W\d_])\?(?=[^\W\d_])")
FORMULA = re.compile(r"[∑∏√∫∂∇≈≠≤≥∈∞±]|[₀-₉⁰¹²³⁴-⁹]|[a-zA-Z]\s*=\s*[\w(]")
NUMBER = re.compile(r"(?<!\w)[+−-]?\d+(?:[.,]\d+)*(?:\s*%)?")
CURRENCY = re.compile(r"[$€£¥₫₹]|(?<!\w)(?:USD|VND|EUR|GBP|JPY)(?!\w)")
DOI_LINE = re.compile(r"DOI\s*:\s*(10\.\d{4,9}/[-._;()/:A-Z0-9]+)", re.I | re.ASCII)
WORDS = re.compile(r"[^\W_]+")
URL = re.compile(r"\S*(?:://|www\.|[?&][\w.]+=)\S*")
EQUATION = re.compile(r"[^\s()]*[a-zA-Z]=[−-]?[\d.,]*\d")


def split_pages(text, expected):
    matches = list(PAGE.finditer(text))
    if [int(m[1]) for m in matches] != list(expected) or not matches or text[:matches[0].start()].strip():
        raise ValueError("Missing, duplicate or out-of-order PDF page markers")
    ends = [m.start() for m in matches[1:]] + [len(text)]
    return {int(m[1]): unicodedata.normalize("NFC", text[m.end():end].strip())
            for m, end in zip(matches, ends)}


def split_annotations(pages):
    """Links, form values and comments are not page text: keep them out of its checks."""
    parts = {n: ANNOTATIONS.split(text, 1) for n, text in pages.items()}
    notes = {n: pages[n][len(p[0]):].strip() for n, p in parts.items() if len(p) > 1}
    return {n: p[0].rstrip() for n, p in parts.items()}, notes


def plain(md):
    text = IMAGE.sub("", md)
    text = re.sub(r"</?(?:table|tr|th|td|br)\b[^>]*>", " ", text, flags=re.I)
    text = re.sub(r"</?su[bp]>", "", text)
    return html.unescape(text).replace("~~", "")


def tokens(text):
    text = re.sub(r"(?<=\w)[-\u00ad]\r?\n(?=\w)", "", text)
    text = re.sub(r"(?<=[^\W\d_])[\x02\u00ad](?=[^\W\d_])", "", text)
    return WORDS.findall(unicodedata.normalize("NFKC", text).casefold())


def numbers(text):
    # PDF text layers often separate the minus sign from the digits.
    text = re.sub(r"([−+-])[ \t\u00a0]+(?=\d)", r"\1", text)
    # Keep the sign in "$-5", "-$5" and negative accounting amounts.
    text = re.sub(r"([−+-])\s*[$€£¥₫₹]\s*(?=\d)", r"\1", text)
    text = re.sub(r"\([$€£¥₫₹]?\s*(\d+(?:[.,]\d+)*%?)\s*\)", r"-\1", text)
    return [re.sub(r"\s+", "", n.replace("−", "-")) for n in NUMBER.findall(text)]


@dataclass
class Reference:
    text: str
    kind: str
    formula: bool
    printed_page: int | None = None
    top: str = ""


def strip_page_numbers(refs):
    """Ignore one edge number only when it tracks the physical page across the book."""
    candidates = []
    offsets = Counter()
    for page, ref in enumerate(refs, 1):
        matches = []
        lines = ref.text.splitlines(keepends=True)
        if lines and ref.printed_page is None:
            for start, line in [(0, lines[0]), (len(ref.text) - len(lines[-1]), lines[-1])]:
                if len(line) > 120 or CURRENCY.search(line) or "%" in line:
                    continue
                for match in re.finditer(r"(?<!\S)\d{1,5}(?!\S)", line):
                    if match.start() and line[:match.start()].strip() and line[match.end():].strip():
                        continue
                    delta = (start == 0, int(match[0]) - page)
                    matches.append((delta, start + match.start(), start + match.end()))
        candidates.append(matches)
        offsets.update({delta for delta, _, _ in matches})

    for page, (ref, matches) in enumerate(zip(refs, candidates), 1):
        likely = {(delta, start, end) for delta, start, end in matches
                  if offsets[delta] >= max(3, len(refs) * .25)}
        if len(likely) == 1:
            delta, start, end = likely.pop()
            ref.printed_page = page + delta[1]
            ref.text = ref.text[:start] + ref.text[end:]


def recover_dois(ref, md):
    """Recover explicit DOI lines that running header removal can discard."""
    recovered = []
    for line in ref.text.splitlines():
        match = DOI_LINE.fullmatch(line.strip())
        if match and match[1].casefold() not in md.casefold():
            recovered.append(match[1])
            md = (md + f"\n\nDOI: `{match[1]}`").strip()
    return md, recovered


def wide_spaces(text, full):
    """PDFium's bounded text drops en and em spaces, which joins the words around them."""
    for match in re.finditer(r"\S+(?:[ \t]*[\u2000-\u200a\u3000][ \t\u2000-\u200a\u3000]*\S+)+", full):
        joined = re.sub(r"[\u2000-\u200a\u3000]", "", match[0])
        if joined != match[0] and joined in text:
            text = text.replace(joined, " ".join(match[0].split()))
    return text


def clipped(obj):
    """Whether a clipping path keeps the object off the page. Only the path's bounds count."""
    raw = pdfium.raw
    clip = raw.FPDFPageObj_GetClipPath(obj)
    count = raw.FPDFClipPath_CountPaths(clip) if clip else 0
    if count <= 0:
        return False
    left, bottom, right, top = obj.get_bounds()
    x, y = ctypes.c_float(), ctypes.c_float()
    for i in range(count):
        points = []
        for j in range(raw.FPDFClipPath_CountPathSegments(clip, i)):
            segment = raw.FPDFClipPath_GetPathSegment(clip, i, j)
            if not segment or not raw.FPDFPathSegment_GetPoint(segment, x, y):
                return False
            points.append((x.value, y.value))
        if not points:
            continue
        xs, ys = zip(*points)
        if min(xs) == max(xs) or min(ys) == max(ys):
            continue
        if right < min(xs) or left > max(xs) or top < min(ys) or bottom > max(ys):
            return True
    return False


def visible_text(page, textpage):
    """Leave out text that is in the file but hidden by a clipping path."""
    text = textpage.get_text_bounded()
    if not hasattr(pdfium, "PdfTextObj"):
        return text
    hidden = {ctypes.addressof(obj.raw.contents)
              for obj in page.get_objects(filter=[pdfium.raw.FPDF_PAGEOBJ_TEXT], textpage=textpage)
              if clipped(obj)}
    if not hidden:
        return text
    kept = []
    for i in range(textpage.count_chars()):
        owner = pdfium.raw.FPDFText_GetTextObject(textpage, i)
        if not owner or ctypes.addressof(owner.contents) not in hidden:
            kept.append(chr(pdfium.raw.FPDFText_GetUnicode(textpage, i)))
    return re.sub(r"(?:[ \t]*\r?\n)+", "\r\n", "".join(kept)).strip()


def inspect_page(page):
    textpage = page.get_textpage()
    try:
        text = wide_spaces(visible_text(page, textpage), textpage.get_text_range())
        text = unicodedata.normalize("NFC", text)
        top = textpage.get_text_bounded(0, .93 * page.get_height(), page.get_width(), page.get_height())
        top = unicodedata.normalize("NFC", top.splitlines()[0].strip()) if top else ""
    finally:
        textpage.close()
    area = max(1, page.get_width() * page.get_height())
    image_area = 0
    for obj in page.get_objects(filter=[pdfium.raw.FPDF_PAGEOBJ_IMAGE]):
        left, bottom, right, upper = obj.get_bounds()
        image_area += abs((right - left) * (upper - bottom))
    length = sum(c.isalnum() for c in text)
    if image_area > area * .45 and length < 40:
        kind = "scan"
    elif not length:
        kind = "image" if image_area else "no-text"
    else:
        kind = "mixed" if image_area > area * .1 else "text"
    return Reference(text, kind, bool(FORMULA.search(text)), top=top)


def broken_sentences(source, result):
    """Check adjacent lines where both sides survived but their junction did not."""
    lines = source.splitlines()
    trigrams = Counter(zip(result, result[1:], result[2:]))
    joins = set(zip(*(result[i:] for i in range(6))))
    missing = []
    for a, b in zip(lines, lines[1:]):
        a, b = a.strip(), b.strip()
        if not (a and b and b[0].islower() and (a[-1].isalpha() or a[-1] == ",")):
            continue
        if len(a)<18 or len(b)<18 or re.match(r"(?i)^(?:fig\.|https?://)",b) or " / " in b:
            continue
        left, right = tuple(tokens(a)[-3:]), tuple(tokens(b)[:3])
        if trigrams[left] == trigrams[right] == 1 and left+right not in joins:
            missing.append(a[-65:] + " " + b[:65])
            if len(missing) == 5:
                break
    return missing


def assess(ref, md):
    text = plain(md)
    source, result = tokens(ref.text), tokens(text)
    matches = sum((Counter(source) & Counter(result)).values())
    coverage = matches / len(source) if source else None
    issues = []
    if source and not result:
        issues.append("missing-text")
    elif len(source) >= 20 and coverage < .80:
        issues.append("low-coverage")
    if GLYPH.search(URL.sub(" ", text)):
        issues.append("lost-glyph")
    negations = {"không", "chẳng", "chưa", "chớ", "not", "cannot", "never", "without", "no", "neither", "nor"}
    lost = Counter(w for w in source if w in negations) - Counter(result)
    if lost:
        issues.append("check-negation")
    # Search for missing stretches even if most of a long page is intact.
    remaining = Counter(result)
    gap = []
    longest = []
    for word in source:
        if remaining[word]:
            remaining[word] -= 1
            gap = []
        else:
            gap.append(word)
            if len(gap) > len(longest):
                longest = gap
    if len(longest) >= 6:
        issues.append("check-passage")
    original, extracted = numbers(ref.text), numbers(text)
    missing = Counter(original) - Counter(extracted)
    if missing:
        issues.append("check-numbers")
    if Counter(CURRENCY.findall(ref.text)) - Counter(CURRENCY.findall(text)):
        issues.append("check-currency")
    table = "<table>" in md or bool(re.search(r"^\|[-:| ]+\|$", md, re.M))
    if table and len(original) >= 2 and original != extracted and not missing:
        issues.append("check-table-order")
    # Compare relative order of unique words, ignoring repeated labels and
    # footer numbers. Large jumps can reveal column interleaving.
    source_counts, result_counts = Counter(source), Counter(result)
    anchors = {w: i for i, w in enumerate(result)
               if len(w) > 3 and result_counts[w] == source_counts[w] == 1}
    positions = [anchors[w] for w in source if w in anchors]
    if len(positions) >= 20 and sum(a > b for a, b in zip(positions, positions[1:])) > len(positions) * .2:
        issues.append("check-reading-order")
    # A bag of words cannot distinguish intact prose from shuffled columns.
    # Check contiguous PDF lines with spaces and typography normalized.
    continuous = "".join(result)
    broken = []
    for line in ref.text.splitlines():
        group = tokens(line)
        if len(group) >= 4 and "".join(group) not in continuous:
            broken.append(line.strip()[:140])
    gaps = broken_sentences(ref.text, result)
    if gaps:
        issues.append("check-sentence")
    if broken:
        issues.append("check-phrases")
    if re.search(r"(?m)(?:^[A-Za-z][ \t]*\n+){4,}", md):
        issues.append("check-layout")
    if re.search(r"(?m)(?:^\d{1,3}\.[ \t]*\n){2,}", md+"\n"):
        issues.append("check-paragraph-labels")
    if re.search(r"(?im)^[-# ]*fig\. *\d+\.\d+\s+[-# ]*fig\. *\d+\.\d+\s*$", md):
        issues.append("check-figures")
    # Links and results such as "p=0.14" that survived as printed need no review.
    squeezed = "".join(text.split())
    math = URL.sub(" ", ref.text)
    math = EQUATION.sub(lambda m: " " if m[0] in squeezed else m[0], math)
    if ref.formula and FORMULA.search(math) and "$$" not in md:
        issues.append("check-formula")
    if ref.kind == "image" and not md:
        issues.append("image-only")
    if ref.kind == "scan" and not result:
        issues.append("needs-ocr")
    return {"issues": issues, "sentence_gaps": gaps, "broken_lines": broken[:5], "broken_line_count": len(broken), "reference_words": len(source), "output_words": len(result),
            "word_overlap": round(coverage, 4) if coverage is not None else None,
            "missing_negations": list(lost.elements()),
            "missing_passage": " ".join(longest[:30]) if len(longest) >= 6 else "",
            "missing_numbers": list(missing.elements())[:20], "table": table}


def prefer_retry(original, candidate, old_md, new_md):
    """Reject regressions even when the alternate extractor recovered more words."""
    if not new_md or not set(candidate["issues"]) <= set(original["issues"]):
        return False
    if original["table"] and not candidate["table"]:
        return False
    if "[^" in old_md or "[^" in new_md:
        return False
    if len(IMAGE.findall(old_md)) > len(IMAGE.findall(new_md)):
        return False
    if len(re.findall(r"^#+ ", old_md, re.M)) > len(re.findall(r"^#+ ", new_md, re.M)):
        return False
    if Counter(numbers(plain(old_md))) - Counter(numbers(plain(new_md))):
        return False
    before = original["word_overlap"] or 0
    after = candidate["word_overlap"] or 0
    return after >= before and (after > before or len(candidate["issues"]) < len(original["issues"]))
