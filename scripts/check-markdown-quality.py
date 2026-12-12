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
  space-before-punct  "word ." / "word ," after a font change

With --reference TEXT (for example `pdftotext book.pdf book.txt`) it also reports the share
of reference words found in the Markdown, and the longest runs of missing words.

Exit status is 1 when any defect is found, so it can gate a pipeline.

Usage: python3 scripts/check-markdown-quality.py book.md [--reference book.txt] [--json]
"""
import argparse
import difflib
import json
import re
import sys

FURNITURE = [
    re.compile(r"^(?:- )?(?:DOI:?\s*)?10\.\d{4,9}/\S+(?:\s+\d{1,4})?$", re.I),
    re.compile(r"^\d{1,4}$"),
]


def check(markdown):
    lines = markdown.split("\n")
    found = {}

    def add(kind, line_number):
        found.setdefault(kind, []).append(line_number)

    headings = []
    in_code = False
    for number, line in enumerate(lines, 1):
        if line.startswith("```"):
            in_code = not in_code
        if in_code:
            continue
        for _ in re.finditer("[A-Za-z][?\uFFFD][A-Za-z\u2019'-]", line):
            add("lost-glyph", number)
        for _ in re.finditer("\uFFFD", line):
            add("lost-glyph", number)
        if re.search("[\uFB00-\uFB06]", line):
            add("ligature-char", number)
        if re.search(r"(^|\s)j [A-Z][a-z]+.*\sj [A-Z]", line):
            add("symbol-bullet", number)
        if any(p.match(line.strip()) for p in FURNITURE):
            add("page-furniture", number)
        heading = re.match(r"^(#{1,6}) (.*)$", line)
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

    references = set(re.findall(r"\[\^([^\]\s]+)\](?!:)", markdown))
    definitions = set(re.findall(r"(?m)^\[\^([^\]\s]+)\]:", markdown))
    for label in sorted(references ^ definitions):
        add("footnote-mismatch", label)
    return found


def coverage(markdown, reference):
    def words(text):
        text = text.translate({0xFB00: "ff", 0xFB01: "fi", 0xFB02: "fl", 0xFB03: "ffi", 0xFB04: "ffl"})
        text = re.sub(r"(\w)-\n(\w)", r"\1\2", text)
        return re.findall(r"[a-z0-9]+", text.lower())
    ref, out = words(reference), words(markdown)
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
    args = parser.parse_args()
    with open(args.markdown, encoding="utf-8") as handle:
        markdown = handle.read()
    found = check(markdown)
    report = {kind: {"count": len(where), "first": where[:10]} for kind, where in sorted(found.items())}
    result = {"defects": report}
    if args.reference:
        with open(args.reference, encoding="utf-8") as handle:
            share, missing = coverage(markdown, handle.read())
        result["reference_word_coverage"] = round(share, 4)
        result["longest_missing_runs"] = [{"words": n, "text": text[:200]} for n, text in missing]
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
