"""Conservative repairs backed by PDF text and cell geometry."""
from collections import Counter, defaultdict
from contextlib import closing
import html
import re
import unicodedata

import pypdfium2 as pdfium

from layout import quote_boxes, recover, tinted_boxes
from regions import recover_regions
from quality import IMAGE, numbers, plain, tokens


def repeated_notices(refs):
    """Only remove identical, explicitly labelled copyright tails from comparison."""
    tails = {}
    counts = Counter()
    for n, ref in refs.items():
        # The page's own credit line can precede the notice repeated on every page.
        starts = re.finditer(r"(?im)^(?=((?:copyright\b|©)[^\r\n]*(?:\r?\n[^\r\n]+){0,2}\s*\Z))", ref.text)
        tails[n] = [m[1] for m in starts if 40 <= len(m[1]) <= 1000]
        counts.update(tails[n])
    tails = {n: max(options, key=lambda tail: counts[tail]) for n, options in tails.items() if options}
    found = defaultdict(list)
    for n, tail in tails.items():
        if counts[tail] >= max(3, len(refs) / 4):
            refs[n].text = refs[n].text[:-len(tail)].rstrip()
            found[tail].append(n)
    return found


def running_heads(refs):
    """Require a repeated title in the top margin and a stable page offset."""
    seen = {}
    for n, ref in refs.items():
        line = ref.top
        m = re.fullmatch(r"(?:(\d{1,5}) (.+)|(.+?) (\d{1,5}))", line)
        if not m or len(line) > 100 or line not in ref.text.splitlines():
            continue
        title = m[2] or m[3]
        if any(c in title for c in "$%€£¥₫₹") or not any(c.isalpha() for c in title):
            continue
        offset = int(m[1] or m[4]) - n
        seen[n] = (title, offset)
    counts = Counter(seen.values())
    for n, (title, offset) in seen.items():
        if counts[title, offset] < 3:
            continue
        ref = refs[n]
        lines = ref.text.splitlines()
        if lines.count(ref.top) != 1:
            continue
        lines.remove(ref.top)
        ref.text = "\r\n".join(lines)
        ref.printed_page = n + offset


def drop_running_head(ref, md):
    """A page extracted on its own has no neighbours to reveal its running head."""
    if not ref.top or ref.top in ref.text:
        return md
    blocks = re.split(r"\n{2,}", md)
    if tokens(blocks[0]) == tokens(ref.top):
        return "\n\n".join(blocks[1:])
    return md


def split_initials(source, md):
    """Require a missing joined word in the PDF and no evidence of a real space."""
    missing = Counter(tokens(source)) - Counter(tokens(plain(md)))

    def join(m):
        word = m[1] + m[2]
        key = word.casefold()
        if missing[key] and word in source and m[0] not in source:
            missing[key] -= 1
            return word
        return m[0]

    pattern = re.compile(r"(?<![\w/])([A-Z]) ([a-z]{3,})\b")
    return "\n".join(pattern.sub(join, line) if not any(c in line for c in "`[<") else line
                     for line in md.split("\n"))


def list_repair(source, md):
    """A spurious one-cell table can swallow the ends of adjacent list items."""
    table = re.search(r"<table>.*?</table>", md, re.S)
    if not table:
        return md
    cells = re.findall(r"<td\b[^>]*>(.*?)</td>", table[0], re.S)
    if len(cells) < 2 or sum(bool(v.strip()) for v in cells) != 1:
        return md
    before = re.search(r"(?m)^([ ]*)- ([^\n]+)\n+\Z", md[:table.start()])
    if not before:
        return md
    following = re.match(r"(?:\n+" + before[1] + r"- [^\n]+)+", md[table.end():])
    if not following:
        return md
    stop = table.end() + following.end()
    old = md[before.start():stop]
    if any(x in old for x in ("[", "`", "~~", "<th")):
        return md
    fragments = [before[2]] + re.findall(r"- ([^\n]+)", following[0])
    lines = source.splitlines()
    matches = [j for j, line in enumerate(lines) if line.lstrip("• ").startswith(before[2])]
    if len(matches) > 1:
        # A generic opening can repeat. Use the next bullet as a second anchor.
        matches = [j for j in matches if any(
            line.lstrip("• ").startswith(fragments[1][:12]) for line in lines[j+1:j+3])]
    if len(matches) != 1 or len(before[2]) < 8:
        return md
    entries = []
    for line in lines[matches[0]:matches[0]+50]:
        if re.match(r"^(?:•|[a-zA-Z]\.)\s+", line):
            if len(entries) == len(fragments):
                break
            entries.append(line.lstrip("• ").strip())
        elif not entries or not line.strip() or re.match(r"^[IVX]+\. ", line):
            break
        else:
            entries[-1] += " " + line.strip()
        if len(entries) == len(fragments):
            candidate = "\n".join(before[1] + "- " + html.escape(e, quote=False) for e in entries)
            # Some engines copy a short word prefix into both the cell
            # and the adjacent bullet. Allow that exact duplication only.
            chars = inventory(plain(old))
            target = inventory(plain(candidate))
            extra = chars - target
            if extra and sum(extra.values()) <= 3:
                for fragment, entry in zip(fragments, entries):
                    for prefix in re.findall(r"\b[a-zA-Z]{1,3}\b", fragment):
                        pattern = r"\b" + prefix + r"[a-zA-Z]+\b"
                        if (inventory(prefix) == extra and any(
                                word in entry for word in re.findall(pattern, plain(table[0])))):
                            chars = chars - extra
                            break
                    if chars == target:
                        break
            if chars == target and numbers(plain(old)) == numbers(plain(candidate)):
                if all(e.startswith(f[:8]) for e, f in zip(entries, fragments)):
                    return md[:before.start()] + candidate + md[stop:]
    return md


def inventory(text):
    text = re.sub(r"(?m)^[ \t]*[-•] ", "", text)
    return Counter(c for c in unicodedata.normalize("NFKC", text).casefold()
                   if not c.isspace() and c != "•")


def ruled_grid(page):
    """Find a regular grid from aligned thin path segments, including open borders."""
    horizontal = defaultdict(list)
    vertical = defaultdict(list)
    for obj in page.get_objects(filter=[pdfium.raw.FPDF_PAGEOBJ_PATH]):
        l, b, r, t = obj.get_bounds()
        if t-b <= 2 and r-l > 8:
            horizontal[round((b+t)/2)].append((l, r))
        if r-l <= 2 and t-b > 8:
            vertical[round((l+r)/2)].append((b, t))
    if not 2 <= len(horizontal) <= 100 or not 2 <= len(vertical) <= 24:
        return []
    xs = sorted(x for x, segments in vertical.items() if len(segments) >= 2)
    ys = sorted((y for y, segments in horizontal.items() if len(segments) >= 2), reverse=True)
    if len(xs) < 2 or len(ys) < 2:
        return []
    left = round(min(l for y in ys for l, r in horizontal[y]))
    right = round(max(r for y in ys for l, r in horizontal[y]))
    top = round(max(t for x in xs for b, t in vertical[x]))
    bottom = round(min(b for x in xs for b, t in vertical[x]))
    if xs[0]-left > 8:
        xs.insert(0, left)
    if right-xs[-1] > 8:
        xs.append(right)
    if top-ys[0] > 8:
        ys.insert(0, top)
    if ys[-1]-bottom > 8:
        ys.append(bottom)
    if len(ys) < 3 or len(xs) < 3 or len(xs)*len(ys) > 250:
        return []
    with closing(page.get_textpage()) as text:
        return [[" ".join(text.get_text_bounded(l+.7, b+.7, r-.7, t-.7).split())
                 for l, r in zip(xs, xs[1:])] for t, b in zip(ys, ys[1:])]


def grid_repair(page, md):
    if "<table" in md or md.count("\n- ") < 5:
        return md
    grid = ruled_grid(page)
    if not grid or any(not all(row[1:]) for row in grid):
        return md
    header = " ".join(filter(None, grid[0]))
    if len(header) < 10 or md.count(header) != 1:
        return md
    start = md.index(header)
    text = " ".join(v for row in grid for v in row)
    expected = inventory(text)
    for end in re.finditer(r"\n|\Z", md[start:]):
        stop = start + end.start()
        block = md[start:stop]
        if len(block) > len(text)*2:
            break
        if inventory(plain(block)) != expected:
            continue
        images = IMAGE.findall(block)
        if any(alt for alt, _ in images) or "[" in IMAGE.sub("", block):
            return md
        if Counter(numbers(plain(block))) != Counter(numbers(text)):
            return md
        rows = []
        for row in grid:
            values = [html.escape(v, quote=False).replace("|", "&#124;").replace(" • ", "<br>• ") for v in row]
            rows.append("| " + " | ".join(values) + " |")
        rows.insert(1, "|" + "---|" * len(grid[0]))
        rows.extend("\n![](<media/" + name + ">)" for _, name in images)
        return md[:start] + "\n".join(rows) + md[stop:]
    return md


def repair(ref, md, document, n, cited=()):
    actions = []
    for name, fn in [("split-initial", split_initials), ("list", list_repair)]:
        result = fn(ref.text, md)
        if result != md:
            actions.append(name)
            md = result
    if md.count("\n- ") >= 5 and "•" in ref.text and "<table" not in md:
        with closing(document[n-1]) as page:
            result = grid_repair(page, md)
        if result != md:
            actions.append("grid")
            md = result
    with closing(document[n-1]) as page:
        md, more = recover(page, ref.text, md, cited)
        md, regions = recover_regions(page, ref.text, md)
        # A space typed before a full stop: "an example . Consider".
        spaced = re.sub(r"(?<=[^\W\d_]{2}) \.(?= [^\W\d_a-z])", ".", md)
        if spaced != md:
            regions = [*regions, "spacing"]
            md = spaced
        if not page.get_rotation():
            with closing(page.get_textpage()) as textpage:
                quoted = quote_boxes(tinted_boxes(page, textpage), md)
            if quoted != md:
                regions = [*regions, "quoted-boxes"]
                md = quoted
    return md, actions + more + regions


def consolidate_notices(notices, pages, reports):
    """Restore one intact copy. Only discard footer fragments with an exact inventory."""
    for notice, indices in notices.items():
        expected = Counter(tokens(notice))
        for n in indices:
            reports[n]["notice_page"] = indices[-1]
            chunks = pages[n].rsplit("\n\n", 4)
            for i in range(len(chunks)-1, -1, -1):
                suffix = "\n\n".join(chunks[i:])
                if not suffix.strip() or any(c in suffix for c in "[<"):
                    continue
                if Counter(tokens(suffix)) == expected and inventory(suffix) == inventory(notice):
                    pages[n] = "\n\n".join(chunks[:i]).rstrip()
                    break
        pages[indices[-1]] += "\n\n> " + html.escape(" ".join(notice.split()), quote=False)
