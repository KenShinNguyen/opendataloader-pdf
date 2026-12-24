"""Bold, italic and subscript text, kept aside while the page repairs compare plain text."""
import re

# Marks around whole words only: "2*3*4" in the book is not emphasis.
RUN = re.compile(r"(?<![\w*\\])(\*{1,3})(?![\s*])([^*\n]*[^\s*\\])\1(?![\w*])|<sub>(\w{1,3})</sub>")
HTML = re.compile(r"</?(?:strong|em)>")
CONTEXT = 30


def split(md):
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


def pattern(text):
    # The repairs change spaces and line breaks, never the letters.
    return r"\s*".join(re.escape(part) for part in re.findall(r"\s+|\S+", text) if part.strip())


def locate(md, before, run, after):
    for left, right in ((before, after), (before, ""), ("", after)):
        if not (left + right).strip() and len(run) < 4:
            continue
        gaps = [r"\s*" if part[-1:].isspace() or not part else "" for part in (left, run)]
        opening = gaps[0] if left else ""
        closing = r"\s*" if right[:1].isspace() else ""
        found = list(re.finditer(f"{pattern(left)}{opening}({pattern(run)}){closing}{pattern(right)}", md))
        if len(found) == 1:
            return found[0].span(1)
    return None


def restore(md, runs):
    """Mark the runs that still stand at exactly one place of the repaired page."""
    places = []
    for before, run, after, mark in runs:
        span = locate(md, before, run, after)
        if span is None or any(span[0] < b and a < span[1] for a, b, _ in places):
            continue
        a, b = span
        line = md[md.rfind("\n", 0, a) + 1:a]
        if "\n" in md[a:b] or (mark != "<sub>" and (line.startswith("#") or re.search(r"<t[dhr]\b", line))):
            continue
        if "*" in md[max(0, a - 1):a] + md[b:b + 1]:
            continue
        places.append((a, b, mark))
    for a, b, mark in sorted(places, reverse=True):
        closing = "</sub>" if mark == "<sub>" else mark
        md = md[:a] + mark + md[a:b] + closing + md[b:]
    return md
