"""Bold, italic and subscript text, kept aside while the page repairs compare plain text."""
from collections import Counter, defaultdict
from dataclasses import dataclass
import re

# Marks around whole words only: "2*3*4" in the book is not emphasis.
RUN = re.compile(r"(?<![\w*\\])(\*{1,3})(?![\s*])([^*\n]*[^\s*\\])\1(?![\w*])|<sub>(\w{1,3})</sub>")
HTML = re.compile(r"</?(?:strong|em)>")
CONTEXT = 30
TABLE_TAG = re.compile(r"<table(?:\s[^>]*)?>|</table\s*>")


@dataclass(frozen=True)
class TableMarks:
    plain: str
    styled: str
    balanced: bool


def table_regions(md):
    """Yield outer table regions, including nested tables.

    Include malformed regions too, so a prose mark cannot migrate into a
    table fragment whose closing/opening tag was lost in layout repair.
    """
    start, depth, end = 0, 0, 0
    for match in TABLE_TAG.finditer(md):
        if match[0].startswith("</"):
            if depth == 0:
                yield end, match.end(), False
                end = match.end()
                continue
            depth -= 1
            if depth == 0:
                yield start, match.end(), True
                end = match.end()
        else:
            if depth == 0:
                start = match.start()
            depth += 1
    if depth:
        yield start, len(md), False


def split_prose(md):
    """Return the text without its marks, and each marked run with the text around it."""
    plain, runs = [], []
    for line in md.split("\n"):
        line = HTML.sub("", line)
        text, spans, end = "", [], 0
        for match in RUN.finditer(line):
            text += line[end:match.start()]
            value = match[2] or match[3]
            inner = re.sub(r"</?sub>", "", value)
            spans.append((len(text), len(text) + len(inner), match[1] or "<sub>"))
            text += inner
            end = match.end()
        text += line[end:]
        plain.append(text)
        runs += [(text[max(0, a - CONTEXT):a], text[a:b], text[b:b + CONTEXT], mark) for a, b, mark in spans]
    return "\n".join(plain), runs


def split(md):
    """Keep table emphasis separate from prose runs and their fuzzy matching.

    Capture all tables (even unstyled ones) to detect duplicate tables with
    different styling. Exact unstyled HTML includes cell positions and spans.
    """
    parts, runs, end = [], [], 0
    for start, stop, balanced in table_regions(md):
        text, marks = split_prose(md[end:start])
        parts.append(text)
        runs.extend(marks)
        table = md[start:stop]
        plain, _ = split_prose(table)
        parts.append(plain)
        runs.append(TableMarks(plain, table, balanced))
        end = stop
    text, marks = split_prose(md[end:])
    parts.append(text)
    runs.extend(marks)
    return "".join(parts), runs


def pattern(text):
    # The repairs change spaces and line breaks, never the letters.
    return r"\s*".join(re.escape(part) for part in re.findall(r"\s+|\S+", text) if part.strip())


def locate(md, before, run, after, index=0, count=1):
    """The place of a run, or of the index-th of count runs with the same words around them."""
    for left, right in ((before, after), (before, ""), ("", after)):
        if not (left + right).strip() and len(run) < 4:
            continue
        gaps = [r"\s*" if part[-1:].isspace() or not part else "" for part in (left, run)]
        opening = gaps[0] if left else ""
        closing = r"\s*" if right[:1].isspace() else ""
        found = list(re.finditer(f"{pattern(left)}{opening}({pattern(run)}){closing}{pattern(right)}", md))
        if len(found) == 1 and count == 1:
            return found[0].span(1)
        if count > 1:
            # Steps repeated on a page, "Premise 1: ...": in their order, or not at all.
            return found[index].span(1) if len(found) == count else None
    if count == 1 and len(run) > 5 and run.isalpha():
        # The repairs can restore the hyphen of a compound that a line break cut.
        found = list(re.finditer(r"(?<!\w)" + "-?".join(run) + r"(?!\w)", md))
        near = pattern(before[-10:]) if before.strip() else ""
        found = [m for m in found if re.search(near + r"\s*\Z", md[max(0, m.start() - 30):m.start()])]
        if len(found) == 1:
            return found[0].span()
    return None


def restore(md, runs, issues=None):
    """Mark the runs that still stand at exactly one place of the repaired page."""
    places = []
    regions = list(table_regions(md))
    source_tables = [item for item in runs if isinstance(item, TableMarks)]
    sequences_match = (
        all(item.balanced for item in source_tables)
        and all(balanced for _, _, balanced in regions)
        and [item.plain for item in source_tables] == [md[a:b] for a, b, _ in regions]
    )
    originals = defaultdict(set)
    for item in source_tables:
        originals[item.plain].add(item.styled)

    def warn():
        if issues is not None and "check-table-emphasis" not in issues:
            issues.append("check-table-emphasis")

    if any(not item.balanced for item in source_tables) or any(not balanced for _, _, balanced in regions):
        warn()
    if sequences_match:
        for item, region in zip(source_tables, regions):
            a, b, _ = region
            if item.plain == item.styled:
                continue
            # Identical unstyled tables may have DIFFERENT emphasis. If so,
            # their identity cannot be inferred from text, even within a page.
            if len(originals[item.plain]) == 1:
                places.append((a, b, item.styled))
            else:
                warn()
    elif any(item.styled != item.plain for item in source_tables):
        # A disappeared table and a different table repaired into identical
        # text must not acquire the disappeared table's style.
        warn()
    table_spans = [(a, b) for a, b, _ in regions]
    repeated = Counter(item for item in runs if not isinstance(item, TableMarks))
    seen = Counter()
    for item in runs:
        if isinstance(item, TableMarks):
            continue
        before, run, after, mark = item
        span = locate(md, before, run, after, seen[item], repeated[item])
        seen[item] += 1
        if span is None or any(span[0] < b and a < span[1] for a, b in table_spans):
            continue
        if any(span[0] < b and a < span[1] for a, b, _ in places):
            continue
        a, b = span
        line = md[md.rfind("\n", 0, a) + 1:a]
        if "\n" in md[a:b] or (mark != "<sub>" and (line.startswith("#") or re.search(r"<t[dhr]\b", line))):
            continue
        if "*" in md[max(0, a - 1):a] + md[b:b + 1]:
            continue
        closing = "</sub>" if mark == "<sub>" else mark
        places.append((a, b, mark + md[a:b] + closing))
    for a, b, replacement in sorted(places, reverse=True):
        md = md[:a] + replacement + md[b:]
    return md
