"""Put formulas and symbols printed as small pictures back into their sentence.

The engine writes every picture as a block of its own. A picture standing on a line of text
belongs between two characters of that line. It is moved only if those characters are found
at exactly one place of the page, and otherwise stays the block it was.
"""
from collections import defaultdict
from contextlib import closing
from dataclasses import dataclass
import html
import re
import unicodedata

import pypdfium2 as pdfium

from emphasis import table_regions
from quality import IMAGE

BLOCK = re.compile(r"(?m)^[ \t]*" + IMAGE.pattern + r"[ \t]*(?:\n+|\Z)")
# What Markdown adds to the printed characters.
MARKUP = re.compile(r"(?m)<!--.*?-->|!\[(?:\\.|[^\]\\])*\]\([^)\n]*\)|</?[A-Za-z][^<>]*>"
                    r"|^[ \t]*(?:(?:[-+*>]|#{1,6})[ \t]+)+|\[\^|\*+|~~|\s+")
ESCAPE = re.compile(r"\\([!-/:-@\[-`{-~])|&(?:#\d+|\w+);")
PREFIX = re.compile(r"[ \t]*(?:(?:[-+*>]|#{1,6})[ \t]+)*")
OPENING = "([{“‘/"
CLOSING = ".,;:!?)]}”’"


@dataclass(frozen=True)
class Char:
    text: str
    left: float
    bottom: float
    right: float
    top: float


@dataclass(frozen=True)
class Picture:
    name: str
    left: float
    bottom: float
    right: float
    top: float


def read_chars(page):
    """The printed characters in the order of the text layer, spaces left out."""
    chars = []
    with closing(page.get_textpage()) as tp:
        for i in range(tp.count_chars()):
            code = pdfium.raw.FPDFText_GetUnicode(tp, i)
            text = unicodedata.normalize("NFKC", chr(code)) if code <= 0x10FFFF else ""
            if text.isspace() or not text.isprintable() or not text:
                continue
            box = tp.get_charbox(i, loose=True)
            chars += [Char(c, *box) for c in text if not c.isspace()]
    return chars


def read_pictures(structure):
    """Name and place of every picture in the engine's JSON, by page."""
    found = defaultdict(dict)
    stack = [structure]
    while stack:
        node = stack.pop()
        if isinstance(node, list):
            stack.extend(node)
        elif isinstance(node, dict):
            stack.extend(v for v in node.values() if isinstance(v, (dict, list)))
            box = node.get("bounding box")
            if isinstance(node.get("source"), str) and box and len(box) == 4:
                name = node["source"].replace("\\", "/").rsplit("/", 1)[-1]
                found[node.get("page number")][name] = Picture(name, *box)
    return found


def anchors(chars, pictures):
    """Yield (gap, pictures): the pictures before the gap-th character, each with the side its text is on."""
    gaps = defaultdict(list)
    for picture in pictures:
        middle = (picture.bottom + picture.top) / 2
        center = (picture.left + picture.right) / 2
        line = [(i, c) for i, c in enumerate(chars) if c.bottom <= middle <= c.top
                and 0.15 * (c.top - c.bottom) <= picture.top - picture.bottom <= 2 * (c.top - c.bottom)]
        # A rule, a highlight or a background has the text on it, not beside it.
        if any(picture.left < (c.left + c.right) / 2 < picture.right for _, c in line):
            continue
        # Other pictures on the line do not make the text further away.
        between = [p for p in pictures if p is not picture and p.bottom <= middle <= p.top]

        def near(c, a, b):
            filled = sum(p.right - p.left for p in between if a <= (p.left + p.right) / 2 <= b)
            return b - a - filled <= 1.5 * (c.top - c.bottom)

        left = max((x for x in line if (x[1].left + x[1].right) / 2 < center), key=lambda x: x[1].right, default=None)
        right = min((x for x in line if (x[1].left + x[1].right) / 2 >= center), key=lambda x: x[1].left, default=None)
        if left and not near(left[1], left[1].right, picture.left):
            left = None
        if right and not near(right[1], picture.right, right[1].left):
            right = None
        if left:
            side = "both" if right and right[0] == left[0] + 1 else "left"
            gaps[left[0] + 1].append((side, picture))
        elif right:
            gaps[right[0]].append(("right", picture))
    for gap, items in gaps.items():
        # The end of one line comes before the start of the next.
        items.sort(key=lambda item: (item[0] == "right", item[1].left))
        yield gap, items


def printed(md):
    """The characters a reader sees, and where each one starts and ends in the Markdown."""
    text, spans, i = [], [], 0
    while i < len(md):
        markup = MARKUP.match(md, i)
        if markup and markup.end() > i:
            i = markup.end()
            continue
        escape = ESCAPE.match(md, i)
        end = escape.end() if escape else i + 1
        value = (escape[1] or html.unescape(escape[0])) if escape else md[i]
        for c in unicodedata.normalize("NFKC", value):
            if not c.isspace():
                text.append(c)
                spans.append((i, end))
        i = end
    return "".join(text), spans


def only(text, part):
    """Where part stands in text, if that is a single place."""
    at = text.find(part)
    return at if at >= 0 and text.find(part, at + 1) < 0 else None


def locate(source, text, gap, side):
    """Return the gap in text that matches one in source, and whether both sides of it agree."""
    for size in (40, 30, 20, 14, 10, 7):
        for before, after in ((size, size), (size, 3), (3, size)):
            start = max(0, gap - before)
            part = source[start:gap + after]
            if len(part) < 8 or only(source, part) is None:
                continue
            at = only(text, part)
            if at is not None:
                return at + gap - start, True
    # The engine moved the text on the other side. The near side must end a paragraph.
    for size in (40, 30, 20, 14):
        part = source[gap:gap + size] if side == "right" else source[max(0, gap - size):gap]
        if len(part) < 14 or only(source, part) is None:
            continue
        at = only(text, part)
        if at is not None:
            return at + (0 if side == "right" else len(part)), False
    return None


def closes(line, marks):
    """Whether the emphasis marks at the end of this line end a run."""
    return len(re.findall(r"(?<!\\)\*+", line)) % 2 == 1 if "*" in marks else marks.startswith("</")


def edit(md, spans, at, agreed, group):
    """Return (start, end, replacement) that writes a group of (side, image) at this gap, or None."""
    start = spans[at - 1][1] if at else 0
    end = spans[at][0] if at < len(spans) else len(md)
    between = md[start:end]
    before = md[start - 1] if at else ""
    after = md[end] if at < len(spans) else ""
    images = " ".join(image for _, image in group)
    opening = "" if before in OPENING else " "
    closing = "" if after in CLOSING else " "
    if "\n" in between or not before or not after:
        # The engine ended the paragraph at the picture in the middle of a sentence.
        line = md[md.rfind("\n", 0, start) + 1:start]
        runs_on = before and after and (after.islower() or after in ".,;:)") and before not in ".:;?!"
        if agreed and runs_on and not between.strip() and not line.startswith(("#", "|", "<", ">", "    ")):
            return start, end, opening + images + closing
        # Otherwise a picture closes the text on its left or opens the text on its right.
        first = [image for side, image in group if side != "right"]
        last = [image for side, image in group if side == "right"]
        if (first and not before) or (last and not after):
            return None
        a = start + len(between.partition("\n")[0].rstrip()) if first else None
        b = None
        if last:
            line_start = md.rfind("\n", 0, end) + 1
            b = max(line_start + PREFIX.match(md[line_start:]).end(), start)
        if a is None or b is None:
            place = b if a is None else a
            return place, place, opening + " ".join(first) if first else " ".join(last) + closing
        return a, b, opening + " ".join(first) + md[a:b] + " ".join(last) + closing
    if not agreed:
        return None
    space = re.search(r"[ \t]+", between)
    if space:
        a, b = start + space.start(), start + space.end()
    else:
        line = md[md.rfind("\n", 0, start) + 1:start]
        a = b = end if between and closes(line, between) else start
    return a, b, opening + images + closing


def place(chars, pictures, md):
    """Return the page with its inline pictures in their line, and the names of those moved."""
    blocks = {m[2]: m for m in BLOCK.finditer(md)}
    tables = list(table_regions(md))
    # A picture used twice has no single place, one in a table already has its cell.
    names = {name for name, m in blocks.items() if md.count(f"<media/{name}>") == 1
             and not any(a <= m.start() < b for a, b, _ in tables)}
    wanted = [p for name, p in pictures.items() if name in names]
    if not wanted or not chars:
        return md, set()
    source = "".join(c.text for c in chars)
    text, _ = printed(md)
    gaps = []
    for gap, group in anchors(chars, wanted):
        found = locate(source, text, gap, group[0][0])
        if found:
            gaps.append((*found, group))
    while gaps:
        moved = {p.name for *_, group in gaps for _, p in group}
        rest = BLOCK.sub(lambda m: "" if m[2] in moved else m[0], md)
        spans = printed(rest)[1]
        regions = [(a, b) for a, b, _ in table_regions(rest)]
        edits, kept = [], []
        for item in gaps:
            at, agreed, group = item
            change = edit(rest, spans, at, agreed, [(side, blocks[p.name][0].strip()) for side, p in group])
            if (change is None or any(a <= change[0] < b for a, b in regions)
                    or rest[rest.rfind("\n", 0, change[0]) + 1:].startswith("|")
                    or any(change[0] < b and a < change[1] or a == change[0] for a, b, _ in edits)):
                continue
            edits.append(change)
            kept.append(item)
        if len(kept) == len(gaps):
            for a, b, replacement in sorted(edits, reverse=True):
                rest = rest[:a] + replacement + rest[b:]
            return rest.rstrip("\n"), moved
        gaps = kept  # The others return to their own block.
    return md, set()
