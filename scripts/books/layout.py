"""Recover local reading order from PDF text runs, paths and source adjacency."""

import ctypes
import html
import itertools
import re
import unicodedata
from collections import Counter, defaultdict
from contextlib import closing
from dataclasses import dataclass

import pypdfium2 as pdfium

from quality import IMAGE, clipped, plain, tokens


@dataclass(frozen=True)
class Run:
    x: float
    y: float
    right: float
    text: str
    base: float = 0  # Baseline and font size on the page, where known.
    size: float = 0


def signature(s):
    s = re.sub(r"(?m)^ *(?:#+ |[-•] |(?P<num>\d+)\.(?: |$))", r"\g<num>", plain(s))
    return Counter(
        c
        for c in unicodedata.normalize("NFKC", s)
        if not c.isspace() and c not in "•\xad\x02"
    )


def replace_region(md, source, replacement):
    """Require a unique complete paragraph range, including punctuation and digits."""
    want = signature(source)
    if sum(want.values()) < 8:
        return md
    chunks = list(re.finditer(r".+?(?=\n{2,}|\Z)", md, re.DOTALL))
    parts = [signature(c[0].strip()) for c in chunks]
    found = []
    for i, part in enumerate(parts):
        if not part or not part <= want:
            continue
        total = Counter()
        for j in range(i, len(parts)):
            total.update(parts[j])
            if not total <= want:
                break
            if total == want:
                start, end = chunks[i].start(), chunks[j].end()
                old = md[start:end]
                if not any(
                    c in old for c in ("](", "][", "[^", "`", "~~", "![", "<!--", "<a ")
                ):
                    found.append((start + len(old) - len(old.lstrip()), end))
                break
    if len(found) != 1:
        return md
    a, b = found[0]
    return md[:a] + replacement + md[b:]


def continues(a, b):
    """Whether b can only be the rest of the sentence that a leaves open."""
    if b[0].islower():
        return a[-1].isalpha() or a[-1] in ",-"
    if len(tokens(a)) < 8:
        return False
    if b[0] == "(":
        return a[-1].isalpha() and not re.match(r"\((?:\w{1,2}|[ivx]+)\)", b)
    return b[0].isupper() and bool(re.search(r" (?:a|an|at|by|for|from|in|of|the|to|with)$", a))


def join_prose(source, md):
    """Keep paragraph boundaries unless a continuation has PDF evidence."""
    reference = " " + " ".join(tokens(source.replace("\x02", "-"))) + " "
    blocks = re.split(r"(\n{2,})", md)
    for i in range(1, len(blocks), 2):
        a, b = blocks[i - 1].rstrip(), blocks[i + 1]
        if not a or not b or not continues(a, b):
            continue
        if a.startswith(("#", ">", "    ")) or any(c in a + b for c in "|`<>[]"):
            continue
        left, right = tokens(a), tokens(b)
        if len(left) < 3 or not right or (len(right) == 1 and not a.startswith("- ")):
            continue
        phrase = " ".join(left[-4:] + right[:4])
        if reference.count(" " + phrase + " ") == 1:
            broken = re.search(r"([^\W\d_]+)-$", a)
            rest = re.match(r"[^\W\d_]+", b)
            # PDFium marks a hyphen that only breaks the line; compounds are restored already.
            if broken and rest and f"{broken[1]}\x02{rest[0]}" in source:
                blocks[i - 1], blocks[i] = a[:-1], ""
                continue
            blocks[i - 1] = a
            blocks[i] = "" if a.endswith("-") else " "
    return "".join(blocks)


def bullet_headings(md):
    """A bullet that opens in bold is still a list item, not a heading."""
    return re.sub(r"(?m)^#+ [•●▪] ?(?=\S)", "- ", md)


def split_items(source, md):
    """Return the rest of a list item that two columns of bullets pushed below the list."""
    blocks = re.split(r"\n{2,}", md)
    count = len(blocks)
    ref = " ".join(source.split())
    j = 0
    while j < len(blocks):
        b = blocks[j]
        j += 1
        if len(b) < 25 or not b[0].islower() or any(c in b for c in "|`<>[]"):
            continue
        found = []
        for i in range(max(0, j - 26), j - 1):
            a = blocks[i].rstrip()
            if a.startswith("- ") and "\n" not in a and len(a) > 14 and (a[-1].isalpha() or a[-1] == ","):
                if ref.count(a[-40:].removeprefix("- ") + " " + b[:25]) == 1:
                    found.append(i)
        if len(found) != 1:
            continue
        i = found[0]
        if not all(re.match(r"[->] |[a-z]", s) for s in blocks[i + 1 : j - 1]):
            continue
        blocks[i] = blocks[i].rstrip() + " " + b
        del blocks[j - 1]
        j -= 1
    return "\n\n".join(blocks) if len(blocks) < count else md


def interrupted(source, md):
    """Move an isolated list opening to its unique continuation after a figure."""
    blocks = re.split(r"\n{2,}", md)
    ref = " ".join(source.split())
    for i, a in enumerate(blocks):
        if not a.startswith("- ") or len(a) < 25 or not a.rstrip()[-1].isalpha():
            continue
        for j in range(i + 2, min(len(blocks), i + 26)):
            b = blocks[j]
            if not b or not b[0].islower() or len(b) < 25:
                continue
            phrase = a[2:].strip() + " " + b[:25]
            gap = blocks[i + 1 : j]
            # Examples in an adjacent column can interrupt the last bullet.
            if ref.count(phrase) == 1 and gap and re.match(r"^[^:]{2,24}: ", gap[0]):
                label = gap[0].split(":")[0] + ": "
                if sum(x.startswith(label) for x in gap) >= 2 and any(
                    x.startswith(label) for x in blocks[j + 1 :]
                ):
                    blocks[j] = a.rstrip() + " " + b
                    del blocks[i]
                    return "\n\n".join(blocks)
            if ref.count(phrase) == 1 and any(
                re.fullmatch(r"(?i)fig\.\s*[\d.]+", x) for x in gap
            ):
                blocks[j] = "- " + a[2:].strip() + " " + b
                del blocks[i]
                return "\n\n".join(blocks)
    return md


def wrapped_table(source, md):
    """Prose set beside a figure can become the first column of the figure's table."""
    reference = " " + " ".join(tokens(source)) + " "

    def follows(a, b):
        left, right = tokens(a)[-5:], tokens(b)[:5]
        phrase = " " + " ".join(left + right) + " "
        return len(left) == len(right) == 5 and reference.count(phrase) == 1

    blocks = re.split(r"\n{2,}", md)
    for i, block in enumerate(blocks):
        if not re.fullmatch(r"\s*<table>.*</table>\s*", block, re.S) or "span=" in block:
            continue
        rows = [re.findall(r"<t[hd]>(.*?)</t[hd]>", row, re.S)
                for row in re.findall(r"<tr>(.*?)</tr>", block, re.S)]
        if len(rows) < 2 or min(map(len, rows)) < 2 or not all(row[0].strip() for row in rows):
            continue
        prose = html.unescape(" ".join(" ".join(row[0].split()) for row in rows))
        if len(tokens(prose)) < 12 or reference.count(" " + " ".join(tokens(prose)) + " ") != 1:
            continue
        before = [j for j in range(max(0, i - 8), i) if follows(blocks[j], prose)]
        after = [j for j in range(i + 1, min(len(blocks), i + 5)) if follows(prose, blocks[j])]
        if len(before) != 1 or len(after) > 1 or blocks[before[0]].startswith(("#", ">", "<")):
            continue
        blocks[before[0]] += " " + prose + (" " + blocks[after[0]] if after else "")
        blocks[i] = re.sub(r"(<tr>\s*)<t[hd]>.*?</t[hd]>\s*", r"\1", block, flags=re.S)
        if after:
            del blocks[after[0]]
        return "\n\n".join(blocks)
    return md


def panels(source, md):
    """Two inset pages with the same running title, followed by the outer page header."""
    if not source:
        return md
    source = source.replace("\x02", "-")
    lines = source.splitlines()
    title = re.fullmatch(r"\d{1,5} (.{4,60})", lines[0])
    if not title:
        return md
    starts = [
        i for i, l in enumerate(lines) if re.fullmatch(r"\d+ " + re.escape(title[1]), l)
    ]
    if len(starts) == 1:
        starts.extend(
            i for i, line in enumerate(lines) if re.fullmatch(r".+ \| .+ \d{1,5}", line)
        )
    if len(starts) != 2 or starts[1] < 8:
        return md
    for end in range(starts[1] + 8, len(lines)):
        if not re.fullmatch(
            r"(?:[ivxlcdm]+ .+|.+ [ivxlcdm]+)", lines[end], re.IGNORECASE
        ):
            continue
        sections = []
        for a, b in zip(starts, [starts[1], end]):
            body = []
            labels = []
            for line in lines[a + 1 : b]:
                line = line.strip()
                if line.isdecimal():
                    labels.append(line)
                elif line:
                    body.append(line)
            if labels:
                body.append(" · ".join(labels))
            sections.append("#### " + lines[a] + "\n\n" + "\n".join(body))
        original = "\n".join(lines[:end])
        candidate = md
        for i in starts:
            marker = re.match(r"^(\d+) (.+)$", lines[i])
            if marker:
                pattern = (
                    r"(?m)^\[\^(?:\d+-)?"
                    + marker[1]
                    + r"\]: "
                    + re.escape(marker[2])
                    + "$"
                )
                candidate = re.sub(pattern, lambda _, value=marker[0]: value, candidate)
        result = replace_region(candidate, original, "\n\n".join(sections))
        return result if result != candidate else md
    return md


def outline(source, md):
    lines = source.splitlines()
    headings = [int(m[1]) for line in lines if (m := re.match(r"^(\d+) [A-Z]", line))]
    if len(headings) < 4 or headings != list(range(1, len(headings) + 1)):
        return md
    if sum(bool(re.search(r" \d+$", s)) for s in lines) < 10:
        return md
    if not re.match(r"^1 [A-Z]", source) or re.search(r"(?m)^1\. ", md) is None:
        return md
    if md.strip().startswith("1. ") or signature(md) != signature(source):
        return md
    result = []
    for line in lines:
        if re.match(r"^\d+ [A-Z]", line):
            result.append("\n#### " + line.strip())
        elif (
            result
            and not result[-1].startswith("\n#")
            and not result[-1][-1:].isdigit()
        ):
            result[-1] += " " + line.strip()
        else:
            result.append("- " + line.strip())
    body = IMAGE.sub("", md).strip()
    if (
        "[" in body
        or "`" in body
        or "<" in body
        or any(alt for alt, _ in IMAGE.findall(md))
    ):
        return md
    return "\n".join(result).strip() + "".join(
        "\n\n" + m[0] for m in IMAGE.finditer(md)
    )


def cell(text):
    return html.escape(text, quote=False).replace("|", "&#124;")


def table(rows):
    result = ["| " + " | ".join(map(cell, row)) + " |" for row in rows]
    result.insert(1, "|" + "---|" * len(rows[0]))
    return "\n".join(result)


def equation(runs, md):
    for sign in runs:
        if sign.text != "+ =":
            continue
        group = [r for r in runs if -32 < r.y - sign.y < 43 and r != sign]
        cols = [
            [r for r in group if a < r.x < b]
            for a, b in [(-1, sign.x), (sign.x, sign.right), (sign.right, float("inf"))]
        ]
        labels = [r for r in cols[0] if r.text.endswith(":")]
        cols[0] = [r for r in cols[0] if r not in labels]
        if len(labels) not in (0, 2) or any(
            not c or max(r.x for r in c) - min(r.x for r in c) > 5 for c in cols
        ):
            continue
        rows = []
        for above in (True, False):
            row = [
                " ".join(
                    r.text
                    for r in sorted(c, key=lambda r: r.y)
                    if (r.y < sign.y - 6) == above
                )
                for c in cols
            ]
            if not all(row):
                break
            if above:
                row[1], row[2] = "+ " + row[1], "= " + row[2]
            if labels:
                row.insert(0, sorted(labels, key=lambda r: r.y)[len(rows)].text)
            rows.append(row)
        if len(rows) == 2:
            md = replace_region(
                md, " ".join(r.text for r in group) + sign.text, table(rows)
            )
    return md


def tree(runs, shapes, edges, md):
    """Only accept a connected, acyclic graph with one unambiguous central node."""
    nodes = {}
    for x, y, w, h in shapes:
        labels = tuple(
            r for r in runs if x < (r.x + r.right) / 2 < x + w and y < r.y < y + h
        )
        if labels:
            nodes[labels] = (x + w / 2, y + h / 2, w / 2, h / 2)
    if len(nodes) < 4 or len(nodes) != len(edges) + 1:
        return md
    graph = defaultdict(set)
    for edge in edges:
        pair = []
        for x, y in edge:
            hits = [
                label
                for label, (cx, cy, w, h) in nodes.items()
                if ((x - cx) / w) ** 2 + ((y - cy) / h) ** 2 <= 1.12
            ]
            if len(hits) != 1:
                return md
            pair.append(hits[0])
        a, b = pair
        graph[a].add(b)
        graph[b].add(a)
    cx, cy = (sum(v[i] for v in nodes.values()) / len(nodes) for i in (0, 1))
    centers = [
        k
        for k, (x, y, w, h) in nodes.items()
        if abs(x - cx) < w and abs(y - cy) < h and len(graph[k]) >= 3
    ]
    if len(centers) != 1:
        return md
    root = centers[0]
    seen = set()
    result = []

    def walk(node, depth):
        if node in seen:
            return
        seen.add(node)
        label = " ".join(r.text for r in sorted(node, key=lambda r: r.y)).replace(
            "\x02 ", "-"
        )
        result.append("  " * depth + "- " + cell(label))
        for child in sorted(graph[node], key=nodes.get):
            walk(child, depth + 1)

    walk(root, 0)
    if len(seen) != len(nodes):
        return md
    return replace_region(md, "\n".join(result), "\n".join(result))


def branches(runs, md):
    m = re.search(r"<table>\s*<tr>(.*?)</tr>.*?</table>", md, re.DOTALL)
    if not m:
        return md
    names = re.findall(r"<th>([^<>]+)</th>", m[1])
    heads = [r for r in runs if r.text in names]
    if len(heads) < 3 or [r.text for r in heads] != names:
        return md
    y = heads[0].y
    if any(abs(r.y - y) > 4 for r in heads) or any(
        a.right >= b.x for a, b in itertools.pairwise(heads)
    ):
        return md
    ends = [
        r.y
        for r in runs
        if y + 30 < r.y < y + 150
        and r.x > heads[0].right
        and r.right < heads[-1].x
        and r.right - r.x > 50
        and r.y > y + 75
    ]
    if not ends:
        return md
    columns = [[] for _ in heads]
    for r in runs:
        if y + 5 < r.y < min(ends) - 4:
            choices = [
                i
                for i, h in enumerate(heads)
                if h.x - 10 <= r.x <= h.right and r.right < h.right + 16
            ]
            if len(choices) != 1:
                return md
            columns[choices[0]].append(r)
    if any(len(col) < 2 for col in columns):
        return md
    values = []
    for col in columns:
        lines = []
        for r in sorted(col, key=lambda r: r.y):
            if not lines or r.x - col[0].x > 5 and len(lines) == 1:
                lines.append([])
            lines[-1].append(r.text)
        values.append(" / ".join(" ".join(line) for line in lines))
    raw = " ".join(names + [r.text for col in columns for r in col])
    return replace_region(md, raw, table([names, values]))


def paired(runs, md):
    """Recognize two aligned streams with a shared header and repeated baselines."""
    for i, a in enumerate(runs[:-7]):
        b = runs[i + 1]
        if abs(a.y - b.y) > 3 or b.x - a.right < 40 or a.text + " " + b.text not in md:
            continue
        left, right = [a], [b]
        for r in runs[i + 2 :]:
            if (
                abs(r.x - a.x) < 3
                and r.right < b.x
                and 7 < r.y - left[-1].y < 19
                and len(right) == 1
            ):
                left.append(r)
            elif abs(r.x - b.x) < 3 and 7 < r.y - right[-1].y < 19:
                right.append(r)
            else:
                break
        if len(left) < 4 or len(right) not in (len(left), len(left) + 1):
            continue
        if any(abs(l.y - r.y) > 3 for l, r in zip(left, right)):
            continue
        rows = [[l.text, r.text] for l, r in zip(left, right)]
        if len(right) > len(left):
            rows[-1][1] += " " + right[-1].text
        lead = runs[i - 1].text
        start = md.find(a.text + " " + b.text)
        end = md.find(right[-1].text, start)
        if end < 0:
            continue
        end += len(right[-1].text)
        region = md[start:end]
        extra = [
            r.text
            for r in runs
            if a.y - 26 < r.y < a.y - 5 and r.x > b.x and r.text in region
        ]
        if (
            signature(region)
            == signature(" ".join([x.text for x in left + right] + extra))
            and lead in md[:start]
        ):
            return (
                md[:start].rstrip()
                + "\n\n"
                + "".join(x + "\n\n" for x in extra)
                + table(rows)
                + md[end:]
            )
    return md


def margins(runs, width, source, md):
    labels = [
        r
        for r in runs
        if r.x > 0.82 * width and re.fullmatch(r"\d{1,3}", r.text) and r.y > 50
    ]
    if (
        not 3 <= len(labels) <= 30
        or max(r.x for r in labels) - min(r.x for r in labels) > 3
    ):
        return md
    labels.sort(key=lambda r: r.y)
    if any(int(b.text) != int(a.text) + 1 for a, b in itertools.pairwise(labels)):
        return md
    for r in labels:
        aligned = [
            s for s in runs if abs(s.y - r.y) < 5 and len(s.text) > 22 and s.right < r.x
        ]
        if len(aligned) != 1 or md.count(aligned[0].text[:22]) != 1:
            return md
        pos = md.index(aligned[0].text[:22])
        if pos and not md[:pos].endswith("\n\n"):
            return md
    result = md
    for r in labels:
        target = next(
            s.text[:22]
            for s in runs
            if abs(s.y - r.y) < 5 and len(s.text) > 22 and s.right < r.x
        )
        if tokens(source).count(r.text) > tokens(plain(md)).count(r.text):
            result = result.replace(target, "**" + r.text + "** " + target)
    return result


def recover(page, source, md, cited=()):
    actions = []

    def apply(name, fn, *args):
        nonlocal md
        result = fn(*args, md)
        if result != md:
            md = result
            actions.append(name)

    if len(md) > 60000 or len(source) > 60000 or "```" in md:
        return md, actions
    apply("insets", panels, source)
    apply("columns", outline, source)
    if "<table>" in md:
        apply("wrapped-table", wrapped_table, source)
    apply("numbered-lines", lambda text: numbered_lines(source, text, cited))
    apply("bullet-heading", bullet_headings)
    apply("sentence", interrupted, source)
    apply("list-continuation", split_items, source)
    apply("figure-statistic", statistic, source)
    apply("caption", caption, source)
    apply("continuation", join_prose, source)
    apply("word-boundary", word_boundaries, source)
    apply("outline-depth", nest)
    if page.get_rotation() or not md or not hasattr(pdfium, "PdfTextObj"):
        return md, actions
    height = page.get_height()
    runs = []
    with closing(page.get_textpage()) as tp:
        for obj in page.get_objects(filter=[pdfium.raw.FPDF_PAGEOBJ_TEXT], textpage=tp):
            if len(runs) > 500:
                return md, actions
            x, y, right, _ = obj.get_bounds()
            value = obj.extract().strip()
            if value and not clipped(obj):
                runs.append(Run(x, height - y, right, value))
    apply("figure-labels", figure_labels, runs)
    apply("margin-numbers", margins, runs, page.get_width(), source)
    if "+ =" in md:
        apply("equation", equation, runs)
    if "<table>" in md:
        apply("branches", branches, runs)
    if not re.search(r"(?i)\bfig\.\s*\d", md):
        return md, actions
    apply("paired-columns", paired, runs)
    shapes, edges = [], []
    for obj in page.get_objects(filter=[pdfium.raw.FPDF_PAGEOBJ_PATH]):
        count = pdfium.raw.FPDFPath_CountSegments(obj)
        x, y, r, t = obj.get_bounds()
        if count == 13 and 20 < r - x < 190 and 12 < t - y < 90:
            shapes.append((x, height - t, r - x, t - y))
        if count == 2 and max(t - y, r - x) > 10:
            points = []
            for i in range(2):
                seg = pdfium.raw.FPDFPath_GetPathSegment(obj, i)
                px, py = ctypes.c_float(), ctypes.c_float()
                if not seg or not pdfium.raw.FPDFPathSegment_GetPoint(seg, px, py):
                    return md, actions
                xx, yy = obj.get_matrix().on_point(px.value, py.value)
                points.append((xx, height - yy))
            edges.append(points)
        if len(shapes) + len(edges) > 200:
            return md, actions
    if shapes:
        apply("mind-map", tree, runs, shapes, edges)
    return md, actions


def caption(source, md):
    """Move an isolated figure number off a source-confirmed sentence boundary."""
    ref = " ".join(source.split())

    def move(m):
        if ref.count(m[1] + " " + m[3]) == 1:
            return m[1] + " " + m[3] + m[4] + "\n\n" + m[2]
        return m[0]

    return re.sub(
        r"([\w’ ,]{18,55})\n{2,}(fig\. \d+\.\d+)\n{2,}([a-z][\w’ ,]{12,35})([^\n]*)",
        move,
        md,
    )


def nest(md):
    """Use the repeated sublist pattern only when earlier Roman items agree."""
    if len(re.findall(r"(?m)^- [IVX]+\. .+\n+  - a\. ", md)) < 2:
        return md

    def indent(m):
        lines = m[3].splitlines()
        if [l[2] for l in lines] != list("abcdefghijklmnopqrstuvwxyz"[: len(lines)]):
            return m[0]
        return m[1] + "\n" + "\n".join("  " + l for l in lines) + "\n\n" + m[2].strip()

    return re.sub(
        r"(?m)^(- [IVX]+\. [^\n]+)\n+((?:[A-Z][\w ]{1,30}\n+){0,2})(- a\. [^\n]+(?:\n- [b-z]\. [^\n]+)+)",
        indent,
        md,
    )


def figure_labels(runs, md):
    """PDF object order preserves individual rotated letters in curved labels."""
    if not re.search(r"(?m)(?:^[A-Za-z][ \t]*\n+){4,}", md):
        return md
    groups = []
    for r in runs:
        if len(r.text) == 1 and r.text.isalpha():
            if (
                not groups
                or abs(groups[-1][-1].y - r.y) > 12
                or abs(groups[-1][-1].x - r.x) > 14
            ):
                groups.append([])
            groups[-1].append(r)
    words = ["".join(r.text for r in group) for group in groups if len(group) >= 5]
    if len(words) == 2 and all(w + ":" in md for w in words):
        md = replace_region(md, "".join(words), " · ".join(words))
    if len(words) == 1 and words[0].isupper():
        label = words[0]
        pairs = [
            a + " " + b
            for a, b in re.findall(r"(?=\b([A-Za-z]{2,}) ([A-Za-z]{2,})\b)", md)
            if (a + b).upper() == label
        ]
        if len(pairs) == 1:
            # A statistic often repeats in prose and in an infographic. Keep
            # the original unit, requiring the same quantity in both places.
            for m in re.finditer(
                r"(?m)^#+ (\d+)\n+(.*?)\n+([A-Z]{2,})\n+(?=fig\. )", md, re.DOTALL
            ):
                body = re.split(r"\n+", m[2])
                parts = [b for b in body if len(b) > 1]
                if len(parts) != 1 or not re.fullmatch(r"[\w ,.]+", parts[0]):
                    continue
                quantity = m[1] + " " + m[3]
                phrase = pairs[0].upper() + ", " + quantity + " " + parts[0]
                if quantity.lower() in md[: m.start()].lower() and signature(
                    m[0]
                ) == signature(phrase.replace(",", "", 1)):
                    md = md[: m.start()] + phrase + "\n\n" + md[m.end() :]
                    break
    return md


def statistic(source, md):
    """Pull a floating callout together only if PDF text confirms all its parts."""
    parts = re.split(r"\n{2,}", md)
    ref = " ".join(source.split())
    for i in range(2, len(parts) - 1):
        if not (
            parts[i].isdigit() and parts[i + 1].isupper() and 5 < len(parts[i + 1]) < 50
        ):
            continue
        candidates = [
            j
            for j in range(max(0, i - 12), i)
            if re.fullmatch(r"[A-Z ]{6,50}", parts[j])
        ]
        for j, k in itertools.pairwise(candidates):
            text = f"{parts[j]} {parts[k]} {parts[i]} {parts[i + 1]}"
            if f"{parts[i]} {parts[j]} {parts[k]} {parts[i + 1]}" in ref and re.search(
                r"\bfig\. \d", md
            ):
                parts[j] = text
                for index in (i + 1, i, k):
                    del parts[index]
                return "\n\n".join(parts)
    return md


def clipped_header(previous, current, header):
    """Recognize fragments from a bleed across a spread, above a known running head."""
    if not header or current.count(header) != 1:
        return current, ""
    prefix, body = current.split(header)
    bits = [s.strip().lstrip("> ") for s in prefix.splitlines() if s.strip()]
    if not 5 <= len(bits) <= 25 or sum(len(s) == 1 and s.isalpha() for s in bits) < 4:
        return current, ""
    if not all(re.fullmatch(r"[A-Za-z ]{1,40}", s) for s in bits):
        return current, ""
    context = [s for s in bits if len(s) > 3]
    if len(context) < 2 or any(s not in previous for s in context):
        return current, ""
    if not any(len(s) > 5 and s.isupper() and s in previous for s in body.splitlines()):
        return current, ""
    return body.lstrip(), prefix.strip()


def word_boundaries(source, md):
    """Repair a single word boundary only between two matching, unique anchors."""
    word = r"[^\W\d_]{2,}"
    # Index overlapping three- and four-word windows, preserving accents and case.
    evidence = defaultdict(set)
    for size in (1, 2):
        window = re.compile(
            rf"(?=\b({word})[ \t]+({word}(?:[ \t]+{word}){{{size - 1}}})[ \t]+({word})\b)"
        )
        for match in window.finditer(source):
            a, middle, b = match.groups()
            evidence[a, "".join(middle.split()), b].add(" ".join(middle.split()))

    def fix(line):
        if any(c in line for c in "|`[]<>") or line.startswith(("    ", "#")):
            return line
        for size in (2, 1):
            window = re.compile(
                rf"(?=\b({word}) ({word}(?: {word}){{{size - 1}}}) ({word})\b)"
            )
            changes = []
            for match in window.finditer(line):
                a, middle, b = match.groups()
                options = evidence.get((a, middle.replace(" ", ""), b), set())
                if len(options) != 1 or middle in options or len(middle) < 6:
                    continue
                replacement = next(iter(options))
                if (
                    middle in source
                    or not middle.islower()
                    or (changes and changes[-1][1] > match.start(2))
                ):
                    continue
                changes.append((match.start(2), match.end(2), replacement))
            for start, end, replacement in reversed(changes):
                line = line[:start] + replacement + line[end:]
        return line

    return "\n".join(map(fix, md.split("\n")))


def numbered_lines(source, md, cited=()):
    """A generated, unreferenced footnote may actually be a printed list marker.

    cited: labels referenced anywhere in the book; endnotes sit pages away from their marks.
    """
    lines = [" ".join(line.split()) for line in source.splitlines()]

    def fix(match):
        key, number, value = match.groups()
        if key in cited or md.count("[^" + key + "]") != 1:
            return match[0]
        if value.strip() == number + ".":
            return number + ". " + value.strip()  # Blank numbered lines of a printed form.
        for sep in (". ", " "):
            prefix = number + sep
            if any(
                line.startswith(prefix)
                and len(line) > len(prefix) + 5
                and (
                    value.startswith(line[len(prefix) :])
                    or line[len(prefix) :].startswith(value)
                )
                for line in lines
            ):
                return prefix + value
        return match[0]

    return re.sub(r"(?m)^\[\^((?:\d+-)?(\d+))\]: (.{5,}|\d+\.)$", fix, md)


def box_key(text):
    """The letters and digits of a text in any order: a box can hold a list or several lines."""
    return Counter(c for c in unicodedata.normalize("NFKC", plain(text)).casefold() if c.isalnum())


def tinted_boxes(page, textpage):
    """The text in each rectangle with a light background, top to bottom."""
    width, height = page.get_size()
    found = {}
    for obj in page.get_objects(filter=[pdfium.raw.FPDF_PAGEOBJ_PATH]):
        x, y, right, top = obj.get_bounds()
        y, top = max(0, y), min(height, top)
        # The background of a page is as wide as its text or as high as the page.
        limit = .9 if right - x < .8 * width else .75
        if right - x < .25 * width or not 12 < top - y < limit * height:
            continue
        mode, stroke = ctypes.c_int(), ctypes.c_int()
        colour = [ctypes.c_uint() for _ in range(4)]
        if (not pdfium.raw.FPDFPath_GetDrawMode(obj, mode, stroke) or not mode.value
                or not pdfium.raw.FPDFPageObj_GetFillColor(obj, *colour)):
            continue
        red, green, blue, alpha = (c.value for c in colour)
        light = .3 * red + .59 * green + .11 * blue
        # White is the page itself, and a dark panel holds a title rather than an example.
        if alpha < 20 or light < 150 or min(red, green, blue) > 248:
            continue
        key = tuple(round(v) for v in (x, y, right, top))
        found[key] = textpage.get_text_bounded(x, y, right, top)
        if len(found) > 40:
            return []
    return [text for key, text in sorted(found.items(), key=lambda item: -item[0][3])]


def quote_boxes(boxes, md):
    """Quote the paragraphs that fill a tinted box, so that an example stands apart from the text."""
    wanted = [key for key in map(box_key, boxes) if sum(key.values()) >= 8]
    # Dots to write on have no letters: they belong to the text that they follow.
    blank = re.compile(r"[\s.…_]*[.…_]{4}[\s.…_]*")
    open_ended = [box_key(text) for text in boxes if re.search(r"[.…_]{2}\s*$", text)]
    chunks = list(re.finditer(r"\S.*?(?=\s*(?:\n{2,}|\Z))", md, re.DOTALL))
    keys = [box_key(c[0]) for c in chunks]
    ranges = []
    for want in {tuple(sorted(key.items())) for key in wanted}:
        want = Counter(dict(want))
        found = []
        for i, key in enumerate(keys):
            total = Counter()
            for j in range(i, len(keys)):
                if not key or not keys[j] and not blank.fullmatch(chunks[j][0]):
                    break
                total.update(keys[j])
                if not total <= want:
                    break
                if total == want:
                    while want in open_ended and j + 1 < len(chunks) and blank.fullmatch(chunks[j + 1][0]):
                        j += 1
                    found.append((i, j))
                    break
        if len(found) == wanted.count(want):
            ranges += found
    end = len(chunks)
    for i, j in sorted(ranges, reverse=True):
        start, stop = chunks[i].start(), chunks[j].end()
        old = md[start:stop]
        if j >= end or re.search(r"(?m)^(?:#|>|\||\[\^|<)|!\[|```", old):
            continue
        # Keep the indent of a box inside a list item.
        md = md[:start] + "\n".join(("> " + line).rstrip() for line in old.split("\n")) + md[stop:]
        end = i
    return md
