"""Evidence-based recovery of textbook annotations and borderless regions."""

import ctypes
import html
import itertools
import re
from collections import Counter
from contextlib import closing
from dataclasses import dataclass
from math import atan2, hypot, pi
from statistics import median

import pypdfium2 as pdfium
from layout import Run, cell, join_prose, replace_region, signature, table
from quality import clipped, plain, tokens


def fragments(source, md):
    """Use explicit word forms on the same page, respecting case and compounds."""
    words = set(re.findall(r"[^\W\d_]+", source))
    compounds = {}
    for a, b in re.findall(r"\b([^\W\d_]{2,})-([^\W\d_]{2,})\b", source):
        compounds.setdefault(a + b, set()).add(a + "-" + b)

    def split(m):
        forms = compounds.get(m[0], set())
        return next(iter(forms)) if len(forms) == 1 and m[0] not in words else m[0]

    lines = []
    for line in md.split("\n"):
        if not any(c in line for c in "`|<>[]") and not line.startswith("    "):
            pairs = list(re.finditer(r"(?=\b([A-Z]|[a-z]{2,}) ([a-z]+)\b)", line))
            end = len(line)
            for pair in reversed(pairs):
                word = pair[1] + pair[2]
                if (
                    pair.end(2) <= end
                    and word in words
                    and line[pair.start() : pair.end(2)] not in source
                    and (pair[1] not in words or pair[2] not in words)
                ):
                    line = line[: pair.start()] + word + line[pair.end(2) :]
                    end = pair.start()
            line = re.sub(r"\b[^\W\d_]+\b", split, line)
        lines.append(line)
    return "\n".join(lines)


def split_words(runs, source, md):
    """Rejoin words cut at a change of font, such as one bold letter in a poem."""
    words = set(re.findall(r"[^\W\d_]+", source))
    # A symbol and its subscript only look like one word in the text layer.
    chain = runs[0].text if runs else ""
    for a, b in itertools.pairwise(runs):
        gap = " " if b.x - a.right > 3 else "\0" if abs(a.base - b.base) > 0.5 else ""
        chain += gap + b.text
    for m in re.finditer(r"(?:[^\W\d_]|\0)+", chain):
        if "\0" in m[0].strip("\0"):
            words.discard(m[0].replace("\0", ""))

    def fix(line):
        if any(c in line for c in "`|<>[]") or line.startswith("    "):
            return line
        parts = re.split(r"(?<=[^\W\d_]) (?=[^\W\d_])", line)
        i = 0
        while i < len(parts) - 1:
            for size in range(min(5, len(parts) - i), 1, -1):
                group = parts[i : i + size]
                first = re.search(r"[^\W\d_]+$", group[0])
                last = re.match(r"[^\W\d_]+", group[-1])
                if not all(p.isalpha() for p in group[1:-1]):
                    continue
                pieces = [first[0], *group[1:-1], last[0]]
                if (
                    "".join(pieces) in words
                    and any(p not in words for p in pieces)
                    and not (size == 2 and pieces[0] in ("a", "A", "I"))
                    and " ".join(pieces) not in source
                ):
                    parts[i : i + size] = ["".join(group)]
                    break
            else:
                i += 1
        line = " ".join(parts)
        return line

    result = "\n".join(map(fix, md.split("\n")))

    def bracket(m):
        return m[1] + m[2] if m[0] not in source and m[1] + m[2] in source else m[0]

    result = re.sub(r"([(\[]) ([^\W\d_]+)", bracket, result)
    # A volume in italics and its issue are set tight: 60(2), not 60 (2).
    return re.sub(r"\b(\w+) (\(\w+)", bracket, result)


def merged_cells(runs, md):
    """Split a tall cell that holds one printed entry for each of the rows beside it."""
    def fix(match):
        block = match[0]
        tall = re.findall(r'<td rowspan="(\d+)">(.*?)</td>', block, re.S)
        if len(tall) != 1 or block.count("span=") != 1:
            return block
        count, parts = int(tall[0][0]), tall[0][1].split("<br><br>")
        rows = re.findall(r"<tr>.*?</tr>", block, re.S)
        first = next(i for i, row in enumerate(rows) if "rowspan" in row)
        group = rows[first : first + count]
        if len(parts) != count or len(group) != count:
            return block
        labels = [re.findall(r"<td[^>]*>(.*?)</td>", row, re.S) for row in group]
        if len(labels[0]) != 2 or any(len(row) != 1 for row in labels[1:]):
            return block

        def line(text):
            text = html.unescape(plain(text)).strip()
            found = [r for r in runs if len(r.text) >= 4 and text.startswith(r.text)]
            return found[0] if len(found) == 1 else None

        for (label, *_), part in zip(labels, parts):
            a, b = line(label), line(part)
            if not a or not b or abs(a.y - b.y) > 6 or b.x <= a.right:
                return block
        for old, (label, *_), part in zip(group, labels, parts):
            new = f"<tr>\n    <td>{label}</td>\n    <td>{part}</td>\n  </tr>"
            block = block.replace(old, new, 1)
        return block

    return re.sub(r"<table>.*?</table>", fix, md, flags=re.S)


def scattered_captions(runs, md):
    """Captions below one another look like a list. Put each back at its own height."""
    caption = re.compile(r"- ((?:fig\.|figure|table|hình|bảng) \d.*)", re.I)

    def height(text):
        text = re.sub(r"^(?:#+|[-•>]) ", "", text)
        found = [r for r in runs if len(r.text) >= 4 and text.startswith(r.text)]
        longest = max((len(r.text) for r in found), default=0)
        found = [r for r in found if len(r.text) == longest]
        return found[0].y if len(found) == 1 else None

    blocks = re.split(r"\n{2,}", md)
    for i, block in enumerate(blocks):
        items = [caption.fullmatch(line) for line in block.split("\n")]
        if len(items) < 2 or not all(items):
            continue
        items = [m[1] for m in items]
        ys = [height(item) for item in items]
        if None in ys or any(b - a < 30 for a, b in itertools.pairwise(ys)):
            continue
        blocks[i] = items[0]
        spots = []
        for item, y in zip(items[1:], ys[1:]):
            below = [j for j in range(i + 1, len(blocks)) if (height(blocks[j]) or 0) > y + 4]
            spots.append((below[0] if below else len(blocks), item))
        if [s for s, _ in spots] != sorted(s for s, _ in spots):
            return md
        for spot, item in reversed(spots):
            blocks.insert(spot, item)
        return "\n\n".join(blocks)
    return md


def between_items(runs, md):
    """Put a paragraph printed between two list items back between them."""
    blocks = re.split(r"\n{2,}", md)
    pieces = []
    for block in blocks:
        lines = block.split("\n")
        pieces += lines if all(re.match(r"[-•] ", s) for s in lines) else [block]

    def place(text):
        text = re.sub(r"^[-•] ", "", text)
        if not text or text[0] in "#><|![`" or len(text) < 25:
            return None
        found = [r for r in runs if len(r.text) >= 4 and text.startswith(r.text.lstrip("• "))
                 and r.text.lstrip("• ")]
        return found[0] if len(found) == 1 else None

    for i, piece in enumerate(pieces):
        if piece.startswith(("- ", " ")) or not i:
            continue
        here = place(piece)
        start = i
        while start and pieces[start - 1].startswith("- "):
            start -= 1
        spots = [place(p) for p in pieces[start:i]]
        if not here or len(spots) < 2 or None in spots:
            continue
        ys = [r.y for r in spots]
        if ys != sorted(ys) or here.x > min(r.x for r in spots) + 2 or not ys[0] < here.y < ys[-1]:
            continue
        k = next(j for j, y in enumerate(ys) if y > here.y) + start
        pieces.insert(k, pieces.pop(i))
        return "\n\n".join(pieces)
    return md


def exponents(runs, md):
    """Keep a raised power apart from its base: 10,000 with a small 4 is not 10,0004."""
    for a, b in itertools.pairwise(runs):
        base = re.search(r"(?<![\d.,])\d+(?:,\d{3})*$", a.text)
        if not (base and re.fullmatch(r"\d{1,3}", b.text) and abs(b.x - a.right) < 2
                and b.base - a.base > 1 and 0 < b.size < 0.85 * a.size):
            continue
        flat = re.compile(r"(?<![\d.,])" + re.escape(base[0]) + " ?" + b.text + r"(?![\d.,]*\d)")
        if len(flat.findall(md)) == 1:
            md = flat.sub(base[0] + "<sup>" + b.text + "</sup>", md)
    return md


def numbered_paragraphs(runs, width, md):
    """Move a run of displaced labels from the outer margin back to its text."""
    labels = sorted(
        (
            r
            for r in runs
            if r.x > width * 0.82 and r.y > 52 and re.fullmatch(r"\d{1,3}", r.text)
        ),
        key=lambda r: r.y,
    )
    if (
        not 1 <= len(labels) <= 50
        or max(r.right for r in labels) - min(r.right for r in labels) > 4
    ):
        return md
    if any(int(b.text) != int(a.text) + 1 for a, b in itertools.pairwise(labels)):
        return md
    loose = list(re.finditer(r"(?m)^([0-9]{1,3})\.?[ \t]*$", md))
    if not loose:
        return dropped_labels(runs, labels, md)
    # The page may have other loose numbers, such as the scale of a chart.
    groups = [[loose[0]]]
    for a, b in itertools.pairwise(loose):
        if md[a.end() : b.start()].strip():
            groups.append([])
        groups[-1].append(b)
    printed = [r.text for r in labels]
    groups = [
        g for g in groups
        if [m[1] for m in g] == (printed[-len(g) :] if len(groups) == 1 else printed)
    ]
    if len(groups) != 1:
        return md
    loose = groups[0]
    if len(labels) == 1 and not all(
        # A page number stands apart. A paragraph number has body text right below it.
        any(low < r.y - label.y < high and len(r.text) > 22 and r.right < label.x for r in runs)
        for label in labels
        for low, high in ((-3, 3), (8, 19))
    ):
        return md
    body = md[: loose[0].start()].rstrip()
    tail = md[loose[-1].end() :].lstrip()
    if tail:
        body += (
            " " if body and body[-1].isalpha() and tail[0].islower() else "\n\n"
        ) + tail
    edits = []
    rows = []
    for label in labels:
        row = sorted(
            (
                r
                for r in runs
                if abs(r.y - label.y) < 5.5
                and 0.1 * width < r.x < label.x
                and r.right < label.x
                and r.text
            ),
            key=lambda r: r.x,
        )
        if not row:
            return md
        rows.append(row)
    indent = median(max(row, key=lambda r: len(r.text)).x for row in rows)
    for label, row in zip(labels, rows):
        anchor = max(row, key=lambda r: len(r.text))
        if body.count(anchor.text[:28]) > 1:
            anchor = next(
                (
                    r
                    for r in row
                    if abs(r.x - indent) < 4
                    and len(r.text) >= 10
                    and body.count(r.text[:20]) == 1
                ),
                anchor,
            )
        if (
            anchor.x < indent - 10
            and (len(anchor.text) < 12 or anchor.text[0].islower())
            and len(labels) >= 4
        ):
            # A number may sit one line above the indented first line beside a picture.
            following = [
                r
                for r in runs
                if 8 < r.y - label.y < 19 and abs(r.x - indent) < 3 and len(r.text) > 15
            ]
            if len(following) == 1 and body.count("\n" + following[0].text[:18]) == 1:
                row = following
                anchor = following[0]
        if len(anchor.text) < 5:
            return md
        phrase = anchor.text[:28]
        if body.count(phrase) == 1:
            pos = body.index(phrase)
        elif body.count("\n" + phrase) == 1:
            pos = body.index("\n" + phrase) + 1
        else:
            return md
        preceding = [r for r in row if r.x < anchor.x]
        first = anchor
        for r in reversed(preceding):
            if abs(r.right - first.x) > 5:
                break
            first = r
        row = row[row.index(first) :]
        if row[0] != anchor:
            start = body.rfind(row[0].text, max(0, pos - 70), pos)
            if start < 0 or signature(body[start:pos]) != signature(
                " ".join(r.text for r in row[: row.index(anchor)])
            ):
                return md
            pos = start
        line = body[body.rfind("\n", 0, pos) + 1 : pos]
        if (
            any(c in line for c in "|`<>")
            or "](" in line
            or "[^" in line
            or line.endswith("** ")
            or (edits and pos <= edits[-1][0])
        ):
            return md
        edits.append((pos, label.text))
    for pos, num in reversed(edits):
        before = body[:pos].rstrip()
        # A label printed beside the middle of a sentence must not end a paragraph there.
        gap = " " if before and (before[-1].isalnum() or before[-1] == ",") and body[pos].islower() else "\n\n"
        body = (before + gap + "**" + num + "** " + body[pos:]).lstrip()
    return body


def dropped_labels(runs, labels, md):
    """Restore labels the extractor left out, only where each one starts a paragraph."""
    printed = Counter(t for r in runs for t in tokens(r.text))
    kept = Counter(tokens(plain(md)))
    edits = []
    for label in labels:
        if printed[label.text] <= kept[label.text]:
            return md
        row = [r for r in runs if abs(r.y - label.y) < 5.5 and r.right < label.x and len(r.text) >= 3]
        if not row:
            return md
        text = min(row, key=lambda r: r.x).text[:28]
        spots = [m.end() for m in re.finditer(r"(?m)^(?:#+ )?(?=" + re.escape(text) + ")", md)]
        if len(spots) != 1 or (edits and spots[0] <= edits[-1][0]):
            return md
        edits.append((spots[0], label.text))
    for pos, num in reversed(edits):
        md = md[:pos] + "**" + num + "** " + md[pos:]
    return md


def examples(source, md):
    """Pair an ordered set of example boxes with the corresponding bullets."""
    blocks = re.split(r"\n{2,}", md)
    starts = [
        i
        for i, b in enumerate(blocks)
        if re.match(r"(?i)^(?:an example|example|ví dụ):", b)
    ]
    if len(starts) < 2:
        return md
    i = starts[0]
    j = i
    while j > 0 and re.match(r"^[-•] [^:\n]{2,80}:", blocks[j - 1]):
        j -= 1
    count = i - j
    if not 2 <= count <= len(starts):
        return md
    labels = blocks[j:i]
    boxes = []
    k = i
    ref = " ".join(source.split())
    for idx in range(count):
        if k != starts[idx]:
            return md
        box = blocks[k]
        k += 1
        if k < len(blocks) and re.match(r"(?i)^(?:the fix|fix|cách sửa):", blocks[k]):
            box += "\n\n" + blocks[k]
            k += 1
        if not re.search(r"(?i)\b(?:the fix|fix|cách sửa):", box):
            return md
        boxes.append(box)
        if k < len(blocks) and blocks[k][:1].islower():
            joined = labels[-1][2:].strip() + " " + blocks[k]
            if ref.count(joined) != 1:
                return md
            labels[-1] = "- " + joined
            k += 1
    return "\n\n".join(
        blocks[:j] + [s for pair in zip(labels, boxes) for s in pair] + blocks[k:]
    )


def parallel(runs, md):
    """Two whole columns in stream order, with matching baselines."""
    for i, head in enumerate(runs):
        if not 3 < len(head.text) < 50 or head.text not in md:
            continue
        left = [head]
        for r in runs[i + 1 :]:
            if abs(r.x - head.x) > 3 or not 7 < r.y - left[-1].y < 19:
                break
            left.append(r)
        if not 4 <= len(left) <= 30:
            continue
        right = runs[i + len(left) : i + 2 * len(left)]
        if len(right) != len(left) or any(
            abs(a.y - b.y) > 3 or b.x - a.right < 10 or abs(b.x - right[0].x) > 3
            for a, b in zip(left, right)
        ):
            continue
        raw = " ".join(r.text for r in left + right)
        md = replace_region(
            md, raw, table([[a.text, b.text] for a, b in zip(left, right)])
        )
    return md


def matrix(runs, md):
    """Recover a borderless comparison grid with numbered column headers."""
    for head in runs:
        names = re.findall(r"\w+ #\d+", head.text)
        if len(names) < 3 or " ".join(names) != head.text or head.text not in md:
            continue
        group = [r for r in runs if head.y - 2 <= r.y < head.y + 72 and r != head]
        anchors = sorted(
            r.x for r in group if r.text.startswith("• ") and r.text.endswith("#1")
        )
        if len(anchors) != len(names):
            continue
        cols = [[] for _ in range(len(names) + 1)]
        for r in group:
            col = sum(r.x >= x - 3 for x in anchors)
            cols[col].append(r)
        if not all(cols):
            continue
        split = min(r.y for r in group if r.text.startswith("• "))
        rows = []
        for upper in [True, False]:
            rows.append(
                [
                    " ".join(
                        r.text
                        for r in sorted(c, key=lambda r: r.y)
                        if (r.y < split - 4) == upper
                    )
                    for c in cols
                ]
            )
        if not all(rows[0] + rows[1]):
            continue
        for j, name in enumerate(names, 1):
            rows[0][j] = name + " — " + rows[0][j]
        md = replace_region(
            md, head.text + " " + " ".join(r.text for r in group), table(rows)
        )
    return md


@dataclass(frozen=True)
class Shape:
    x: float
    y: float
    right: float
    bottom: float
    points: tuple
    red: bool

    def contains(self, r, pad=0):
        return (
            self.x - pad < (r.x + r.right) / 2 < self.right + pad
            and self.y - pad < r.y < self.bottom + pad
        )


def is_red(obj, getter):
    rgba = [ctypes.c_uint() for _ in range(4)]
    return (
        getter(obj, *rgba)
        and rgba[0].value > 140
        and max(rgba[1].value, rgba[2].value) < 60
    )


def shapes(page):
    raw = pdfium.raw
    for obj in page.get_objects(filter=[raw.FPDF_PAGEOBJ_PATH]):
        n = raw.FPDFPath_CountSegments(obj)
        if not 2 <= n <= 40:
            continue
        x, b, r, t = obj.get_bounds()
        matrix = obj.get_matrix()
        points = []
        for j in range(min(n, 7)):
            seg = raw.FPDFPath_GetPathSegment(obj, j)
            a, c = ctypes.c_float(), ctypes.c_float()
            if not seg or not raw.FPDFPathSegment_GetPoint(seg, a, c):
                break
            xx, yy = matrix.on_point(a.value, c.value)
            points.append((xx, page.get_height() - yy))
        if len(points) == min(n, 7):
            yield Shape(
                x,
                page.get_height() - t,
                r,
                page.get_height() - b,
                tuple(points),
                is_red(obj, raw.FPDFPageObj_GetStrokeColor),
            )


def proof_marks(page, tp, runs, red, paths, md):
    """Keep the marked draft intact and put proofreader's changes in a parallel table."""
    carets = [
        s.points[1]
        for s in paths
        if s.red
        and len(s.points) == 3
        and s.right - s.x < 10
        and s.points[1][1] < min(s.points[0][1], s.points[2][1])
    ]
    if len(carets) < 2 or len(red) < 2:
        return md
    # Locate only a contiguous, isolated block of extracted ink, not matching prose.
    ink = " ".join(r.text for r in red)
    pattern = r"(?<!\S)" + r"\s+".join(re.escape(s) for s in ink.split()) + r"(?=\s|$)"
    hits = list(re.finditer(pattern, md))
    if len(hits) != 1:
        return md
    m = hits[0]
    draft = md[: m.start()].rstrip() + "\n\n" + md[m.end() :].lstrip()
    rows = []
    used = set()
    for path in paths:
        if (
            not path.red
            or len(path.points) < 7
            or path.right - path.x < 13
            or path.bottom - path.y > 12
            or abs(path.points[0][0] - path.points[3][0]) < 4
            and abs(path.points[0][1] - path.points[3][1]) > 4
        ):
            continue
        y = path.points[0][1]
        lines = [
            r
            for r in runs
            if r not in red
            and r.x < path.x + 6
            and r.right > path.right - 16
            and -1 < r.y - y < 10
        ]
        if len(lines) != 1:
            continue
        line = lines[0]
        h = page.get_height() - line.y + 4
        word = (
            tp.get_text_bounded(path.x + 2, h - 1, path.right - 4, h + 1)
            .strip()
            .rstrip(".,")
        )
        if (
            not word
            or word not in line.text
            or not re.search(r"(?<!\w)" + re.escape(word) + r"(?!\w)", line.text)
        ):
            continue
        nearby = [
            r
            for r in red
            if r not in used
            and 3 < line.y - r.y < 18
            and r.x < path.right
            and r.right > path.x
        ]
        replacement = ""
        if len(nearby) == 1:
            used.add(nearby[0])
            replacement = nearby[0].text
        rows.append((line.y, line.text, word, replacement))
    if len(rows) < 2:
        return md
    for r in red:
        if r in used:
            continue
        x, y = min(carets, key=lambda p: hypot(p[0] - (r.x + r.right) / 2, p[1] - r.y))
        candidates = [
            l
            for l in runs
            if l not in red and l.x - 5 < x < l.right + 10 and abs(l.y - y) < 6
        ]
        if len(candidates) != 1 or abs(y - r.y) > 22:
            return md
        rows.append((y, candidates[0].text, "", r.text))
    data = [["PDF · original line", "Strikeout", "Insertion"]]
    for _, line, word, addition in sorted(rows):
        data.append([line, "~~" + word + "~~" if word else "", addition])
    return draft.rstrip() + "\n\n" + table(data)


def radial(runs, paths, md):
    axes = [
        s
        for s in paths
        if len(s.points) == 2 and hypot(s.right - s.x, s.bottom - s.y) > 70
    ]
    for box in paths:
        if (
            len(box.points) != 7
            or not 40 < box.right - box.x < 120
            or not 35 < box.bottom - box.y < 110
        ):
            continue
        x = (box.x + box.right) / 2
        y = (box.y + box.bottom) / 2
        spokes = [
            s
            for s in axes
            if abs((s.x + s.right) / 2 - x) < 5 and abs((s.y + s.bottom) / 2 - y) < 5
        ]
        if len(spokes) < 3:
            continue
        angles = sorted(atan2(b - y, a - x) for s in spokes for a, b in s.points)
        groups = [[] for _ in angles]
        inside = []
        radius = max(max(s.right - s.x, s.bottom - s.y) for s in spokes) / 2 + 14
        for r in runs:
            dx, dy = (r.x + r.right) / 2 - x, r.y - y - 4
            if box.contains(r):
                inside.append(r)
            elif abs(dx) < radius and abs(dy) < radius:
                angle = atan2(dy, dx)
                k = min(
                    range(len(angles)),
                    key=lambda j: abs((angles[j] - angle + pi) % (2 * pi) - pi),
                )
                groups[k].append(r)
        if not inside or not all(groups):
            continue

        def label(group):
            return " ".join(r.text for r in group)

        items = [label(inside)] + [label(group) for group in groups]
        # A rotated label may have no text layer. Keep the original page for review.
        body = (
            "**"
            + cell(items[0])
            + "**\n\n"
            + "\n".join("- " + cell(v) for v in items[1:])
        )
        target = " ".join(items)
        result = replace_region(md, target, body)
        if result == md:
            # A paragraph in the adjacent column may split an otherwise exact region.
            blocks = re.split(r"\n{2,}", md)
            for i, block in enumerate(blocks):
                if len(block) < 90 or any(c in block for c in "<[|`") or i == 0:
                    continue
                for j in range(max(0, i - 12), i):
                    if signature("\n".join(blocks[j:i])) <= signature(target):
                        candidate = blocks[:j] + [block] + blocks[j:i] + blocks[i + 1 :]
                        temp = "\n\n".join(candidate)
                        result = replace_region(temp, target, body)
                        if result != temp:
                            return result
                        result = md
                        break
        if result != md:
            return result
    return md


def paired_figures(runs, paths, md):
    """Split framed illustrations with separate captions along a shared baseline."""
    captions = [r for r in runs if re.fullmatch(r"(?i)fig\. \d+\.\d+", r.text)]
    if len(captions) != 2:
        return md
    groups = []
    for cap in sorted(captions, key=lambda r: r.x):
        boxes = [
            s
            for s in paths
            if len(s.points) == 5
            and abs(s.right - cap.right) < 12
            and 0 < cap.y - s.bottom < 18
            and s.right - s.x > 90
            and s.bottom - s.y > 55
        ]
        if not boxes:
            return md
        box = max(boxes, key=lambda s: s.bottom)
        group = [r for r in runs if box.contains(r) and r != cap]
        if len(group) < 3:
            return md
        groups.append((box, group, cap))
    a, b = groups[0][0], groups[1][0]
    if a.right >= b.x or abs(a.y - b.y) > 10:
        return md
    source = []
    result = []
    for box, group, cap in groups:
        source.extend([r.text for r in group] + [cap.text])
        ordered = sorted(group, key=lambda r: (r.y, r.x))
        result.append("**" + cell(cap.text) + " · " + cell(ordered[0].text) + "**")
        rows = []
        for r in ordered[1:]:
            if not rows or r.y - rows[-1][0].y > 5:
                rows.append([])
            rows[-1].append(r)
        for row in rows:
            row.sort(key=lambda r: r.x)
        # One parent, then repeated aligned columns of details.
        if (
            len(rows) > 2
            and len(rows[0]) == 1
            and len(rows[1]) > 1
            and all(len(row) == len(rows[1]) for row in rows[2:])
        ):
            result.append(cell(rows[0][0].text))
            result.append(
                table(
                    [
                        [r.text for r in rows[1]],
                        [" ".join(r.text for r in col) for col in zip(*rows[2:])],
                    ]
                )
            )
        elif all(len(row) == 1 for row in rows):
            items = []
            last = 0
            for row in rows:
                value = cell(row[0].text)
                if items and items[-1].endswith("/"):
                    items[-1] += value
                elif items and row[0].y - last < 12:
                    items[-1] += " — " + value
                else:
                    items.append("- " + value)
                last = row[0].y
            result.append("\n".join(items))
        else:
            return md
    return replace_region(md, " ".join(source), "\n\n".join(result))


def flow(runs, paths, md):
    """Trace orthogonal connectors backwards from triangular arrowheads to boxes."""
    boxes = []
    for s in paths:
        if (
            s.y < 0
            or len(s.points) not in (5, 7)
            or not (24 < s.right - s.x < 130 and 16 < s.bottom - s.y < 65)
        ):
            continue
        group = tuple(r for r in runs if s.contains(r))
        if not group or any(r.x < s.x - 1 or r.right > s.right + 1 for r in group):
            continue
        if not any(group == old for _, old in boxes):
            boxes.append((s, group))
    if not 4 <= len(boxes) <= 30:
        return md
    labels = [
        " ".join(r.text for r in sorted(group, key=lambda r: r.y)) for _, group in boxes
    ]

    def near(pt):
        x, y = pt
        return [
            i
            for i, (box, _) in enumerate(boxes)
            if box.x - 7 <= x <= box.right + 7 and box.y - 7 <= y <= box.bottom + 7
        ]

    lines = [
        (s.points[0], s.points[-1])
        for s in paths
        if len(s.points) in (2, 3) and max(s.right - s.x, s.bottom - s.y) > 4
    ]
    edges = []
    for shape in paths:
        pts = shape.points
        if len(pts) != 7 or max(shape.right - shape.x, shape.bottom - shape.y) > 15:
            continue
        base, tip = pts[0], pts[3]
        if hypot(tip[0] - base[0], tip[1] - base[1]) < 2:
            continue
        dest = near(tip)
        if len(dest) != 1:
            continue
        point = base
        used = set()
        for _ in range(5):
            options = [
                (i, b)
                for i, segment in enumerate(lines)
                if i not in used
                for a, b in (segment, segment[::-1])
                if hypot(point[0] - a[0], point[1] - a[1]) < 2.5
            ]
            if len(options) != 1:
                break
            k, point = options[0]
            used.add(k)
            origin = near(point)
            if len(origin) == 1 and origin != dest:
                edges.append((origin[0], dest[0]))
                break
    if len(edges) < len(boxes) - 1 or len(set(edges)) != len(edges):
        return md
    seen = {0}
    for _ in boxes:
        for a, b in edges:
            if a in seen or b in seen:
                seen.update([a, b])
    if len(seen) != len(boxes):
        return md
    # Disambiguate repeated decision labels by keeping both neighboring nodes.
    branches = {
        i for i, v in enumerate(labels) if v.casefold() in {"yes", "no", "có", "không"}
    }
    if len(branches) < 2 or any(sum(b == i for _, b in edges) != 1 for i in branches):
        return md
    rows = []
    if any(
        a in branches and (b in branches or sum(start == a for start, _ in edges) > 1)
        for a, b in edges
    ):
        return md
    for a, b in sorted(edges, key=lambda edge: boxes[edge[0]][0].x):
        if a in branches:
            continue
        row = [labels[a]]
        if b in branches:
            row.append(labels[b])
            row.extend(labels[end] for start, end in edges if start == b)
        else:
            row.append(labels[b])
        rows.append("- " + " → ".join(map(cell, row)))
    return replace_region(md, " ".join(labels), "\n".join(rows))


def attribution(source, md):
    for line in source.splitlines():
        if line.startswith("©") and len(line) > 50 and line.strip() not in md:
            md = replace_region(md, line, cell(line.strip()))
    return md


def recover_regions(page, source, md):
    actions = []

    def apply(action, func, *args):
        nonlocal md
        result = func(*args, md)
        if result != md:
            actions.append(action)
            md = result

    if not md or len(md) > 60000 or "```" in md:
        return md, actions
    apply("spacing", fragments, source)
    apply("examples", examples, source)
    apply("attribution", attribution, source)
    if page.get_rotation() or not hasattr(pdfium, "PdfTextObj"):
        return md, actions
    raw = pdfium.raw
    red = []
    runs = []
    with closing(page.get_textpage()) as tp:
        for obj in page.get_objects(filter=[raw.FPDF_PAGEOBJ_TEXT], textpage=tp):
            if len(runs) > 5000:
                return md, actions
            value = obj.extract().strip()
            if not value or clipped(obj):
                continue
            x, b, r, _ = obj.get_bounds()
            placed = obj.get_matrix()
            run = Run(x, page.get_height() - b, r, value, placed.f, obj.get_font_size() * abs(placed.d))
            runs.append(run)
            if run.y > 50 and is_red(obj, raw.FPDFPageObj_GetFillColor):
                red.append(run)
        apply("split-words", split_words, runs, source)
        if len(runs) > 501:
            return md, actions
        if "rowspan" in md:
            apply("merged-cells", merged_cells, runs)
        apply("caption-order", scattered_captions, runs)
        before = md
        apply("list-order", between_items, runs)
        if md != before:
            apply("continuation", join_prose, source)
        apply("paragraph-labels", numbered_paragraphs, runs, page.get_width())
        apply("exponents", exponents, runs)
        apply("parallel-table", parallel, runs)
        apply("comparison-grid", matrix, runs)
        figure = re.search(r"(?i)\bfig\.\s*\d", md)
        if figure or len(red) >= 2:
            paths = list(itertools.islice(shapes(page), 301))
            if len(paths) > 300:
                return md, actions
            if len(red) >= 2:
                apply("proof-marks", proof_marks, page, tp, runs, red, paths)
            if figure:
                apply("radial", radial, runs, paths)
                apply("side-by-side", paired_figures, runs, paths)
                apply("flowchart", flow, runs, paths)
    return md, actions
