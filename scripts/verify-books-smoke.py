#!/usr/bin/env python3
"""Check specific content of the original fixture, not book-wide OCR accuracy."""
import argparse
import html
import json
from pathlib import Path
import re
import unicodedata


ROWS = [["Item", "Quarter A", "Quarter B"], ["Income", "120", "30"],
        ["Cost", "45", "15"], ["Balance", "75", "15"]]


def require(condition, message):
    if not condition:
        raise ValueError(message)


def plain(value):
    return " ".join(html.unescape(re.sub(r"<[^>]+>", "", value)).split())


def verify(folder, ocr):
    md = (folder / (folder.name + ".md")).read_text(encoding="utf-8")
    parts = re.split(r"<!-- PDF page (\d+) -->", md)
    require(parts[1::2] == ["1", "2", "3"], "Missing, extra or reordered PDF page markers")
    first, second, third = parts[2::2]
    # Full mode emits HTML tables, with one row per source row. The test
    # verifies cell relationships, not merely whether all numbers appear.
    rows = [[plain(cell) for cell in re.findall(r"<t[dh](?:\s[^>]*|)>(.*?)</t[dh]>", row, re.S | re.I)]
            for row in re.findall(r"<tr(?:\s[^>]*|)>(.*?)</tr>", first, re.S | re.I)]
    require(rows == ROWS, f"Expected exact table cells, got {rows}")
    require("Net = 150 - 60 = 90" in plain(first).replace("−", "-"), "Formula or sign lost")
    require("No amount in this illustration is an actual tax liability." in plain(first), "Negation lost")
    markers = ("Cedar column begins", "Cedar column ends", "Maple column starts", "Maple column closes",
               "Footnote: All labels and figures are invented for testing.")
    second = plain(second)
    indices = [second.find(marker) for marker in markers]
    require(min(indices) >= 0 and indices == sorted(indices), "Column/footnote text missing or out of order")
    for name in ("TOC.md", "quality-report.html", "structure.json"):
        require((folder / name).stat().st_size > 0, f"Missing full export: {name}")
    report = json.loads((folder / "quality-report.json").read_text(encoding="utf-8"))
    require(report["page_count"] == 3 and [p["page"] for p in report["pages"]] == [1, 2, 3],
            "Incorrect report page map")
    scan = report["pages"][2]
    require(scan["kind"] == "scan", "Image-only page was not recognized as scan")
    if ocr == "off":
        require("ocr-unavailable" in scan["issues"] and report["status"] == "review",
                "Unprocessed scan was not explicitly flagged for human review")
    else:
        require(scan.get("ocr") == ocr and "verify-ocr" in scan["issues"], "OCR did not run or lacked review warning")
        text = unicodedata.normalize("NFC", plain(third)).casefold()
        for phrase in ("báo cáo thử nghiệm", "doanh thu bằng một trăm đồng", "văn bản tiếng việt tự tạo"):
            require(phrase in text, f"Synthetic OCR phrase missing: {phrase}")
    print(f"Books fixture: page markers, table cells, arithmetic, negation, reading order, footnote and scan ({ocr}) OK")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("folder", type=Path)
    parser.add_argument("--ocr", choices=("off", "vie+eng"), required=True)
    args = parser.parse_args()
    verify(args.folder, args.ocr)


if __name__ == "__main__":
    main()
