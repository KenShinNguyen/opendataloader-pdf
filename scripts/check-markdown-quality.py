#!/usr/bin/env python3
"""
Post-conversion check for a Markdown file produced by opendataloader-pdf.

Reports the conversion defects found converting books, each with a count and the first
line numbers where it occurs:

  lost-glyph          a word with '?' or U+FFFD inside it ("di?erent", "insu?-cient")
  ligature-char       U+FB00-FB06 presentation forms left in the text ("deﬁnition")
  symbol-bullet       bullets printed as a letter ("j Executives j Policy makers")
  page-furniture      DOI lines, lone page numbers, running heads with a page number
  heading-jump        a heading more than one level below the previous heading
  number-heading      a heading that is only a number ("# 13")
  split-word          a letter-spaced word in a heading ("Par t 5")
  cut-paragraph       a paragraph ending mid-sentence followed by one starting in lower case
  footnote-mismatch   [^n] references without a definition, or definitions without one
  duplicate-footnote  multiple definitions for the same note
  missing-image       missing or empty local inline image
  broken-toc-link     generated outline link without a matching anchor
  low-coverage        reference coverage below the requested threshold
  space-before-punct  "word ." / "word ," after a font change

With --reference TEXT (for example `pdftotext book.pdf book.txt`) it also reports the share
of reference words found in the Markdown, and the longest runs of missing words.

Exit status is 1 when any defect is found, so it can gate a pipeline.

Usage: python3 scripts/check-markdown-quality.py book.md [--reference book.txt] [--json]
       python3 scripts/check-markdown-quality.py book.md --toc-output reading.md --toc-depth 4
"""
import argparse
import difflib
import html
import json
from pathlib import Path
from urllib.parse import unquote
import re
import sys

FURNITURE = [
    re.compile(r"^(?:- )?(?:DOI:?\s*)?10\.\d{4,9}/\S+(?:\s+\d{1,4})?$", re.I),
    re.compile(r"^\d{1,4}$"),
]


HEADING = re.compile(r"^ {0,3}(#{1,6})[ \t]+(.+?)\s*$")
IMAGE = re.compile(r"(?<!\\)!\[(?:\\.|[^\]\\])*\]\(\s*(?:<([^>]+)>|((?:[^\s()]|\([^()]*\))+))"
                   r"""(?:\s+(?:"[^"]*"|'[^']*'))?\s*\)""")
TOC_START = "<!-- odl:toc -->"
TOC_END = "<!-- /odl:toc -->"
ANCHOR = re.compile(r'^<a id="(odl-section-\d+)"></a>$')
TOC_LINK = re.compile(r"\]\(#(odl-section-\d+)\)")


def front_matter_end(lines):
    if lines[0].strip() == "---" and "---" in lines[1:]:
        return lines.index("---", 1) + 1
    return 0


def visible_lines(markdown):
    """Keep line numbers stable while hiding fenced code and YAML front matter."""
    lines = markdown.split("\n")
    end = front_matter_end(lines)
    lines[:end] = [""] * end
    fence = None
    for i, line in enumerate(lines):
        if fence:
            if re.fullmatch(r" {0,3}" + fence[0] + "{%d,}" % len(fence) + r"\s*", line):
                fence = None
            lines[i] = ""
            continue
        match = re.match(r"^ {0,3}(`{3,}|~{3,})", line)
        if match:
            fence = match[1]
            lines[i] = ""
    return lines


def with_toc(markdown, depth):
    """Build a linked outline from the final ATX headings, including repeated titles."""
    lines = visible_lines(markdown)
    if TOC_START in lines or any(ANCHOR.match(line) for line in lines):
        raise ValueError("This file already contains an ODL outline. Use the original Markdown.")
    original = markdown.split("\n")
    start = front_matter_end(original)
    entries = []
    parents = []
    for i, line in enumerate(lines):
        match = HEADING.match(line)
        if not match or len(match[1]) > depth:
            continue
        level = len(match[1])
        while parents and parents[-1] >= level:
            parents.pop()
        key = f"odl-section-{len(entries) + 1}"
        title = re.sub(r"\s+#+$", "", match[2]).strip()
        title = re.sub(r"\[([^\]]+)\]\([^)]+\)", r"\1", title)
        title = re.sub(r"(?<!\\)([\[\]])", r"\\\1", html.escape(title, quote=False))
        entries.append("    " * len(parents) + f"- [{title}](#{key})")
        parents.append(level)
        original[i] = f'<a id="{key}"></a>\n\n' + original[i]
    if not entries:
        raise ValueError("No headings found at the selected depth.")
    original[start:start] = [TOC_START, "", "**Contents**", "", *entries, "", TOC_END, ""]
    return "\n".join(original)


def check_outline(lines, add):
    """Report broken generated links and mask the outline for prose checks."""
    anchors = {}
    links = {}
    start = None
    for number, line in enumerate(lines, 1):
        if line == TOC_START:
            if TOC_END not in lines[number:]:
                add("unclosed-toc", number)
                continue
            start = number
        elif line == TOC_END:
            start = None
        elif start:
            link = TOC_LINK.search(line)
            if link:
                if link[1] in links:
                    add("duplicate-toc-link", number)
                links[link[1]] = number
            elif line.lstrip().startswith("- "):
                add("broken-toc-link", number)
        else:
            anchor = ANCHOR.match(line)
            if not anchor:
                continue
            if anchor[1] in anchors:
                add("duplicate-anchor", number)
            anchors[anchor[1]] = number
            if number + 1 >= len(lines) or not HEADING.match(lines[number + 1]):
                add("detached-anchor", number)
        lines[number - 1] = ""
    for key in links.keys() - anchors.keys():
        add("broken-toc-link", links[key])
    for key in anchors.keys() - links.keys():
        add("orphan-anchor", anchors[key])


def missing_image(target, directory):
    # Never fetch remote images or decode embedded data URIs.
    if re.match(r"^(?:[a-zA-Z][\w+.-]*:|//|#)", target):
        return False
    path = directory / unquote(re.split(r"[?#]", target, 1)[0])
    try:
        return not path.is_file() or path.stat().st_size == 0
    except (OSError, ValueError):
        return True


def check(markdown, directory=None):
    lines = visible_lines(markdown)
    found = {}

    def add(kind, line_number):
        found.setdefault(kind, []).append(line_number)

    check_outline(lines, add)
    headings = []
    definitions = set()
    references = set()
    for number, line in enumerate(lines, 1):
        inline = re.sub(r"(`+).*?\1", "", line)
        if directory is not None:
            for image in IMAGE.finditer(inline):
                if missing_image(image[1] or image[2], directory):
                    add("missing-image", number)
        definition = re.match(r"^ {0,3}\[\^([^\]\s]+)\]:", inline)
        if definition:
            if definition[1] in definitions:
                add("duplicate-footnote", number)
            definitions.add(definition[1])
            inline = inline[definition.end():]
        references.update(re.findall(r"(?<!\\)\[\^([^\]\s]+)\]", inline))
        # Question marks inside URLs and before closing quotation marks
        # are valid punctuation. A query can start on a continuation line.
        # Count replacement characters separately.
        prose = re.sub(r"(?:https?://|www\.)[^\s<>]+", "", line, flags=re.I)
        for _ in re.finditer(r"(?<=[A-Za-z])\?(?![\w%.-]+=)(?=[A-Za-z]|-[A-Za-z])", prose):
            add("lost-glyph", number)
        for _ in re.finditer("\uFFFD", line):
            add("lost-glyph", number)
        if re.search("[\uFB00-\uFB06]", line):
            add("ligature-char", number)
        if re.search(r"(^|\s)j [A-Z][a-z]+.*\sj [A-Z]", line):
            add("symbol-bullet", number)
        if any(p.match(line.strip()) for p in FURNITURE):
            add("page-furniture", number)
        heading = HEADING.match(line)
        if heading:
            level, text = len(heading.group(1)), heading.group(2).strip()
            if headings and level > headings[-1] + 1:
                add("heading-jump", number)
            headings.append(level)
            if re.fullmatch(r"\d{1,3}|[IVXLC]{1,7}", text):
                add("number-heading", number)
            if re.search(r"\b[A-Za-z]{2,} [b-hj-z]\b", text):
                add("split-word", number)
        if re.search(r"[A-Za-z] [,.;:](\s|$)", line) and " . . ." not in line:
            add("space-before-punct", number)

    paragraphs = []
    current = None
    for number, line in enumerate(lines, 1):
        if not line.strip():
            current = None
            continue
        if current is None:
            current = [number, line]
            paragraphs.append(current)
        else:
            current[1] = line
    for index, (number, last_line) in enumerate(paragraphs):
        first = lines[number - 1]
        if first.startswith(("#", "|", "!", "[^")) or re.match(r"^\d+\. ", first):
            continue
        if re.search(r"[a-z,;–-]$", last_line.rstrip()):
            following = index + 1
            while following < len(paragraphs) and re.match(r"^(\d+\. |!\[|\[\^)", lines[paragraphs[following][0] - 1]):
                following += 1
            if following < len(paragraphs) and re.match(r"^(- )?[a-z]", lines[paragraphs[following][0] - 1]):
                add("cut-paragraph", number)

    for label in sorted(references ^ definitions):
        add("footnote-mismatch", label)
    return {kind: sorted(values) for kind, values in found.items()}


def coverage(markdown, reference):
    def words(text):
        text = text.translate({0xFB00: "ff", 0xFB01: "fi", 0xFB02: "fl", 0xFB03: "ffi", 0xFB04: "ffl"})
        # pdftotext can retain a discretionary hyphen at a wrapped word.
        text = re.sub(r"(?<=\w)[-\u00ad]\r?\n(?=\w)", "", text)
        return re.findall(r"[^\W_]+", text.lower())
    lines = visible_lines(markdown)
    check_outline(lines, lambda *_: None)
    ref, out = words(reference), words("\n".join(lines))
    matcher = difflib.SequenceMatcher(None, ref, out, autojunk=False)
    matched = sum(block.size for block in matcher.get_matching_blocks())
    missing = [(i2 - i1, " ".join(ref[i1:i2])) for tag, i1, i2, _, _ in matcher.get_opcodes()
               if tag in ("delete", "replace") and i2 - i1 >= 8]
    missing.sort(reverse=True)
    return matched / max(1, len(ref)), missing[:10]


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("markdown")
    parser.add_argument("--reference", help="plain-text extraction of the same PDF")
    parser.add_argument("--json", action="store_true", help="print the report as JSON")
    parser.add_argument("--toc-output", type=Path, help="write a new Markdown file beside the input")
    parser.add_argument("--toc-depth", type=int, choices=range(1, 7), default=3,
                        help="deepest heading in the generated outline (default 3)")
    parser.add_argument("--min-coverage", type=float, help="fail below this reference word fraction (0 to 1)")
    args = parser.parse_args()
    if args.min_coverage is not None and (not args.reference or not 0 <= args.min_coverage <= 1):
        parser.error("--min-coverage requires --reference and a fraction between 0 and 1")
    with open(args.markdown, encoding="utf-8") as handle:
        markdown = handle.read()
    directory = Path(args.markdown).absolute().parent
    if args.toc_output:
        if args.toc_output.parent.resolve() != directory.resolve():
            parser.error("write beside the input to preserve relative image paths")
        try:
            markdown = with_toc(markdown, args.toc_depth)
            with args.toc_output.open("x", encoding="utf-8") as output:
                output.write(markdown)
        except (ValueError, OSError) as error:
            parser.error(str(error))
    found = check(markdown, directory)
    result = {}
    if args.reference:
        with open(args.reference, encoding="utf-8") as handle:
            share, missing = coverage(markdown, handle.read())
        result["reference_word_coverage"] = round(share, 4)
        result["longest_missing_runs"] = [{"words": n, "text": text[:200]} for n, text in missing]
        if args.min_coverage is not None and share < args.min_coverage:
            found["low-coverage"] = [f"{share:.2%} < {args.min_coverage:.2%}"]
    report = {kind: {"count": len(where), "first": where[:10]} for kind, where in sorted(found.items())}
    result["defects"] = report
    if args.json:
        print(json.dumps(result, ensure_ascii=False, indent=2))
    else:
        if not report:
            print("No defects found.")
        for kind, info in report.items():
            print(f"{kind:20} {info['count']:5}  first at: {', '.join(map(str, info['first']))}")
        if args.reference:
            print(f"reference word coverage: {result['reference_word_coverage']:.2%}")
            for run in result["longest_missing_runs"]:
                print(f"  missing {run['words']} words: {run['text']}")
    return 1 if report else 0


if __name__ == "__main__":
    sys.exit(main())
