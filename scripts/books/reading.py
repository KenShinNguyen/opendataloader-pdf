"""Derived translation copies. Never edit the paginated master."""
import html
import re

from quality import checker

PICTURE = re.compile(r" ?!\[(?:\\.|[^\]\\])*\]\([^)]*\)")
PAGE = re.compile(r"<!-- PDF page (\d+) -->")
ANNOTATIONS = re.compile(r"\n*<!-- PDF annotations: page \d+ -->\n.*?(?=\n\n<!-- PDF page \d+ -->|\Z)", re.S)
NOTE = re.compile(r"^\[\^([^\]]+)\]:.*(?:\n(?:    |\t).*)*", re.M)


def join_prose(text):
    """Join across a page only in reading copies. Retain ambiguous hyphens."""
    words = set(re.findall(r"[^\W\d_]+", text.casefold()))
    boundary = re.compile(r"([^\W\d_]+)([-\u00ad]?|,)\n\n<!-- PDF page \d+ -->\n\n(> )?([^\W\d_]+)")

    def join(m):
        line = text[text.rfind("\n", 0, m.start()) + 1:m.start()]
        line = re.sub(r"^\*\*\d+\*\* ", "", line)  # A numbered paragraph is prose.
        # A term and its definition, a list item, a note and a quoted box can all run on over the page.
        quoted = line.startswith("> ")
        opening = re.sub(r"^(?:> )?\s*(?:- |\*\*[^*]+(?::\*\*|\*\*:) |\[\^[^\]]+\]: )?", "", line)
        if (not m[4][0].islower() or bool(m[3]) != quoted
                or opening.startswith(("#", ">", "|", " ", "-", "[", "<", "*"))):
            return m[0]
        if m[2] == "-" and (m[1] + m[4]).casefold() not in words:
            return m[0]
        return m[1] + {"": " ", ",": ", "}.get(m[2], "") + m[4]

    return boundary.sub(join, text)


NUMBER_WORDS = ("one two three four five six seven eight nine ten eleven twelve thirteen fourteen fifteen "
                "sixteen seventeen eighteen nineteen twenty").split()


def spelled_chapters(headings, level):
    """Titles numbered in words, "ONE UNDERSTANDING ...", in order. "TEN TIPS ..." is not chapter ten."""
    starts = {}
    for i, depth, title in headings:
        words = re.sub(r"^chapter\s+", "", title, flags=re.I).split()
        if (depth == level and len(starts) < len(NUMBER_WORDS)
                and len(words) > 1 and words[0].strip(".:").casefold() == NUMBER_WORDS[len(starts)]):
            starts[i] = title
    return starts


def anchored_chapters(lines, headings, pages, reports):
    """Prefer consecutive PDF chapter labels over heading depth in complex layouts."""
    labels = {}
    for item in reports:
        label = item.get("chapter_label")
        if label:
            labels[item["page"]] = label
    if len(labels) < 2:
        return {}
    numbers = [int(label.split()[-1]) for label in labels.values()]
    if numbers != list(range(numbers[0], numbers[0] + len(numbers))):
        return {}
    first = min(labels)
    starts = {i: title for i, level, title in headings if level == 1 and pages[i] < first}
    for i, line in enumerate(lines):
        n = pages[i]
        if n not in labels or not PAGE.fullmatch(line):
            continue
        title = next((title for j, level, title in headings if pages[j] == n and level <= 3), "")
        starts[i] = labels[n] + (" · " + title if title else "")
    return starts


def write_reading_files(folder, md, stem, reports=()):
    lines = md.split("\n")
    headings = []
    pages = {}
    page = 1
    for i, line in enumerate(checker["visible_lines"](md)):
        marker = PAGE.fullmatch(line)
        if marker:
            page = int(marker[1])
        pages[i] = page
        match = checker["HEADING"].match(line)
        if match:
            headings.append((i, len(match[1]), PICTURE.sub("", match[2]).strip()))
    depth = min((level for _, level, _ in headings), default=1)
    if sum(level == depth for _, level, _ in headings) == 1 and len(headings) > 2:
        depth += 1
    starts = {i: title for i, level, title in headings if level <= depth}
    # Part headings can sit above numbered chapters. Keep both in that case.
    numbered = {i: title for i, level, title in headings
                if level == depth + 1 and re.match(r"(?:(?:chapter|chương)\s+)?\d+[.:]?\s+", title, re.I)}
    if len(numbered) < 2:
        # Every heading of that level from the first chapter on: a glossary follows the last one.
        spelled = spelled_chapters(headings, depth + 1)
        numbered = {i: title for i, level, title in headings
                    if level == depth + 1 and i >= min(spelled)} if len(spelled) >= 2 else {}
    if len(numbered) >= 2 and any(re.match(r"(part|phần)\s+", title, re.I) for title in starts.values()):
        starts = dict(sorted({**starts, **numbered}.items()))
    starts = anchored_chapters(lines, headings, pages, reports) or starts
    if not starts or any(line.strip() and not PAGE.fullmatch(line)
                         for line in lines[:min(starts)]):
        starts = {0: stem, **starts}
    notes = {m[1]: m[0] for m in NOTE.finditer(md)}
    chapters = []
    out = folder / "chapters"
    out.mkdir()
    toc = ["# Mục lục", ""]
    indices = list(starts)
    for index, start in enumerate(indices):
        end = indices[index + 1] if index + 1 < len(indices) else len(lines)
        title = starts[start]
        slug = re.sub(r"[^\w-]+", "-", title).strip("-")[:45] or "chapter"
        file = f"{index + 1:02}-{slug}.md"
        part = "\n".join(lines[start:end]).strip()
        part = re.sub(r"\n+<!-- PDF page \d+ -->$", "", part)
        if not part.startswith("<!-- PDF page "):
            part = f"<!-- PDF page {pages[start]} -->\n\n" + part
        # Page lists would keep a sentence cut by the page break apart. Close the chapter with them.
        annotations = [m.strip() for m in ANNOTATIONS.findall(part)]
        part = ANNOTATIONS.sub("", part)
        for key in dict.fromkeys(re.findall(r"\[\^([^\]]+)\]", part)):
            if key in notes and notes[key] not in part:
                part += "\n\n" + notes[key]
        part = "\n\n".join([join_prose(part), *annotations]).replace("(<media/", "(<../media/").replace(
            "(<retry/media/", "(<../retry/media/").replace("](media/page-", "](../media/page-")
        (out / file).write_text(part + "\n", encoding="utf-8")
        label = html.escape(title).replace("[", "&#91;").replace("]", "&#93;")
        toc.append(f"- [{label}](chapters/{file}) · PDF {pages[start]}")
        chapters.append({"title": title, "file": "chapters/" + file, "page": pages[start]})
    name = "Contents.md" if stem.casefold() == "toc" else "TOC.md"
    (folder / name).write_text("\n".join(toc) + "\n", encoding="utf-8")
    return chapters


def write_report(folder, name, report):
    def esc(value):
        return html.escape(str(value))

    parts = ['<!doctype html><html lang="vi"><meta charset="utf-8">',
             '<meta name="viewport" content="width=device-width, initial-scale=1">',
             '<title>Kiểm tra sách</title><style>body{font:17px/1.6 system-ui;margin:4% auto;'
             'max-width:900px;padding:1rem;color:#16354a}li{padding:.5rem;border-bottom:1px solid #ddd}'
             'h2{color:#08685c}</style>', f'<h1>{esc(name)}</h1>',
             f'<p>{report["page_count"]} trang · {len(report["chapters"])} phần · {report["status"]}</p>',
             '<h2>Trang cần đối chiếu</h2><ul>']
    for p in report["pages"]:
        if not p["issues"]:
            continue
        details = p.get("sentence_gaps", []) + p.get("broken_lines", []) + p.get("lost_rows", []) + p["missing_numbers"] + p["missing_negations"] + [p["missing_passage"]]
        parts.append(f'<li><b>PDF {p["page"]}</b> · {esc(", ".join(p["issues"]))}'
                     f'<br>{esc(" ".join(details))}</li>')
    parts.append('</ul><h2>Cảnh báo theo dòng Markdown</h2><ul>')
    for issue, lines in report["document_checks"].items():
        parts.append(f'<li>{esc(issue)} · {esc(lines)}</li>')
    parts.append('</ul><p>Đối chiếu với PDF trước khi dùng số liệu hoặc trích dẫn.</p></html>')
    (folder / "quality-report.html").write_text("\n".join(parts), encoding="utf-8")
