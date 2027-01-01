"""Batch conversion of a local PDF library, with per-book and OCR checkpoints."""
import argparse
from collections import Counter
from concurrent.futures import ThreadPoolExecutor
from contextlib import closing
import hashlib
import html
import json
import logging
import os
import re
from pathlib import Path
import shutil
import subprocess
import tempfile
import uuid
import time

import emphasis
import inline
from layout import clipped_header
from fidelity import consolidate_notices, drop_running_head, repair, repeated_notices, running_heads
from reading import write_reading_files, write_report

from PIL import Image
import pypdfium2 as pdfium
from opendataloader_pdf import convert

from identity import UNSET, cache_identity, digest
from ocr import Tesseract
from quality import (IMAGE, MARKER, assess, check_document, inspect_page, plain,
                     prefer_retry, recover_dois, split_annotations, split_pages, strip_page_numbers, tokens)

REPORT = "quality-report.json"
RETRY = {"missing-text", "low-coverage", "lost-glyph", "check-numbers", "check-currency"}
RETRY.update({"check-negation", "check-passage", "check-table-order"})
VERSION = 15
NATIVE = "OPENDATALOADER_PDF_NATIVE"


def use_bundled_engine():
    """Ignore a separately installed executable, which may be older than this tool."""
    if not os.environ.get(NATIVE):
        return
    try:
        subprocess.run(["java", "-version"], check=True, capture_output=True)
    except (OSError, subprocess.SubprocessError):
        return  # Without Java the executable is the only engine there is.
    logging.info("Dùng bộ xử lý đi kèm, bỏ qua %s=%s", NATIVE, os.environ.pop(NATIVE))


def explain(exc):
    """The engine's own message, which the exception text leaves out."""
    lines = [line for line in (getattr(exc, "stderr", None) or "").splitlines()
             if line.strip() and not line.startswith("Picked up ")]
    return "\n".join([str(exc), *lines[:5]])


def write_json(path, value):
    tmp = path.with_name(path.name + ".tmp")
    tmp.write_text(json.dumps(value, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    tmp.replace(path)


def read_json(path):
    return json.loads(path.read_text(encoding="utf-8"))


def manifest(folder):
    return {p.relative_to(folder).as_posix(): digest(p) for p in folder.rglob("*")
            if p.is_file() and p != folder / REPORT}


def extract(source, target, mode, tagged, pages, retry=False):
    """Commit a complete Java pass only after validating page boundaries."""
    if not target.exists():
        with tempfile.TemporaryDirectory(dir=target.parent) as scratch:
            out = Path(scratch)
            images = mode != "text"
            if images:
                (out / "media").mkdir()
            convert(input_path=source, output_dir=out, quiet=True,
                    format="markdown,json" if images else "markdown",
                    use_struct_tree=tagged and not retry,
                    image_output="external" if images else "off",
                    image_dir=out / "media" if images else None,
                    markdown_with_html=images, markdown_page_separator=MARKER,
                    annotation_output="list", markdown_emphasis=True,
                    table_method="default" if retry else "cluster",
                    pages=",".join(map(str, pages)) if retry else None)
            md = out / (source.stem + ".md")
            split_pages(md.read_text(encoding="utf-8"), pages)
            structure = out / (source.stem + ".json")
            if mode == "full" or structure.exists():
                read_json(structure)
                structure.rename(out / "structure.json")
            md.rename(out / "pages.txt")
            out.rename(target)
    return {n: emphasis.split(text)[0] for n, text in split_annotations(read_pages(target, pages))[0].items()}


def restore_emphasis(cache, pages, reports):
    """Bring bold, italic and subscript text back after the repairs, which compare plain text."""
    retried = [item["page"] for item in reports if item.get("retry") not in (None, "failed")]
    styled = {"fast": read_pages(cache / "fast", list(pages))}
    if retried:
        styled["retry"] = read_pages(cache / "retry", retried)
    for item in reports:
        n = item["page"]
        text = split_annotations({n: styled[item["pass"]][n]})[0][n]
        pages[n] = emphasis.restore(pages[n], emphasis.split(text)[1], item["issues"])


def place_inline_images(document, cache, pages, reports):
    """Move formulas printed as pictures into their sentence. Return the names moved on each page."""
    structures = {name: inline.read_pictures(read_json(cache / name / "structure.json"))
                  for name in {item["pass"] for item in reports} if (cache / name / "structure.json").is_file()}
    moved = {}
    for item in reports:
        n = item["page"]
        pictures = structures.get(item["pass"], {}).get(n)
        if not pictures or "<!-- OCR -->" in pages[n] or not IMAGE.search(pages[n]):
            continue
        with closing(document[n - 1]) as page:
            if page.get_rotation():
                continue
            pages[n], moved[n] = inline.place(inline.read_chars(page), pictures, pages[n])
        if moved[n]:
            item["inline_images"] = len(moved[n])
    return moved


def read_pages(target, pages):
    return split_pages((target / "pages.txt").read_text(encoding="utf-8"), pages)


def ocr_page(engine, document, page_number, cache):
    path = cache / f"ocr-{page_number}.json"
    if path.exists():
        return read_json(path)
    with closing(document[page_number - 1]) as page:
        text = engine.read(page)
    if tokens(text):
        write_json(path, text)
    return text


def choose_pages(source, document, fast, cache, mode, engine):
    refs = {}
    reports = {}
    for n in fast:
        with closing(document[n - 1]) as page:
            refs[n] = inspect_page(page)
    notices = repeated_notices(refs)
    running_heads(refs)
    strip_page_numbers(list(refs.values()))
    # A discretionary hyphen is ambiguous. Restore only compounds independently
    # attested with a hard hyphen elsewhere in the same book.
    compounds = set()
    for ref in refs.values():
        compounds.update(re.findall(r"\b[^\W\d_]{2,}-[^\W\d_]{2,}\b", ref.text))
    for ref in refs.values():
        ref.text = re.sub(r"\b[^\W\d_]{2,}\x02[^\W\d_]{2,}\b",
                          lambda m: m[0].replace("\x02", "-") if m[0].replace("\x02", "-") in compounds else m[0], ref.text)
    cited = {label for md in fast.values() for label in re.findall(r"\[\^([^\]]+)\](?!:)", md)}
    for n, md in fast.items():
        ref = refs[n]
        md, actions = repair(ref, md, document, n, cited)
        fast[n], recovered = recover_dois(ref, md)
        chapter = re.fullmatch(r"(Chapter|Chương)\s*(\d{1,3})", ref.top, re.I)
        reports[n] = {"page": n, "printed_page": ref.printed_page, "kind": ref.kind,
                      "chapter_label": f"{chapter[1]} {chapter[2]}" if chapter else None,
                      "recovered_dois": recovered, "repairs": actions,
                      "running_head": ref.top if ref.top and ref.top not in ref.text else None,
                      "pass": "fast", **assess(ref, fast[n])}

    retry = [n for n, item in reports.items() if RETRY.intersection(item["issues"])]
    if retry:
        logging.info("%s: thử lại %d trang", source.name, len(retry))
        try:
            alternate = extract(source, cache / "retry", mode, False, retry, retry=True)
        except (OSError, ValueError, subprocess.SubprocessError):
            logging.exception("%s: lỗi khi thử lại", source.name)
            alternate = {}
        for n in retry:
            item = reports[n]
            item["initial_issues"] = item["issues"]
            item["retry"] = "failed" if n not in alternate else "kept-original"
            if n in alternate:
                alternate[n], actions = repair(refs[n], drop_running_head(refs[n], alternate[n]), document, n)
                alternate[n], recovered = recover_dois(refs[n], alternate[n])
                candidate = assess(refs[n], alternate[n])
                if prefer_retry(item, candidate, fast[n], alternate[n]):
                    fast[n] = alternate[n]
                    item.update(candidate)
                    item["recovered_dois"] = recovered
                    item["repairs"] = actions
                    item["pass"] = "retry"
                    item["retry"] = "accepted"

    for n, item in reports.items():
        issues = item["issues"]
        scan = item["kind"] == "scan"
        if not scan and not {"missing-text", "lost-glyph", "low-coverage"}.intersection(issues):
            if item["kind"] == "no-text" and not fast[n]:
                issues.append("verify-blank-page")
            continue
        if not engine:
            issues.append("ocr-unavailable")
            continue
        try:
            ocr = ocr_page(engine, document, n, cache)
        except (OSError, ValueError, subprocess.SubprocessError, pdfium.PdfiumError):
            logging.exception("%s: OCR trang %d", source.name, n)
            issues.append("ocr-failed")
            continue
        if not tokens(ocr):
            issues.append("ocr-empty")
            continue
        # Never silently replace a table, notes or figures with flattened OCR.
        old = fast[n]
        if not tokens(plain(old)) or (scan and len(tokens(ocr)) > item["output_words"]):
            fast[n] = (old + "\n\n<!-- OCR -->\n\n" + ocr).strip()
        elif not item["recovered_dois"] and prefer_retry(item, assess(refs[n], ocr), old, ocr):
            fast[n] = "<!-- OCR -->\n\n" + ocr
        else:
            item["ocr"] = "kept-original"
            continue
        item.update(assess(refs[n], fast[n]))
        item["ocr"] = engine.languages
        item["issues"].append("verify-ocr")
    for n, item in reports.items():
        if item["running_head"] and n-1 in fast and "figure-statistic" in item["repairs"]:
            fast[n], clipped = clipped_header(fast[n-1], fast[n], item["running_head"])
            if clipped:
                item["clipped_margin"] = clipped
                item["repairs"].append("clipped-margin")
                # Keep the layout warning and the original assessment for manual review.
        if "proof-marks" in item["repairs"]:
            item["issues"].append("verify-proof-marks")
        if "flowchart" in item["repairs"]:
            item["issues"].append("verify-arrows")
        if not fast[n] and item["issues"]:
            fast[n] = "<!-- Review PDF page: " + ", ".join(item["issues"]) + " -->"
    consolidate_notices(notices, fast, reports)
    return list(reports.values())


def ocr_image(engine, path, key, cache):
    saved = cache / f"ocr-image-{key}.json"
    if saved.exists():
        return read_json(saved)
    try:
        lines = engine.read_image(path)
    except (OSError, ValueError, subprocess.SubprocessError):
        logging.exception("OCR ảnh %s", path.name)
        return None
    write_json(saved, lines)
    return lines


def quote_image_text(lines):
    """OCR output is plain text, never trust it as active HTML or Markdown."""
    quoted = []
    for line in lines:
        line = re.sub(r"([\\`*_\[\]|])", r"\\\1", html.escape(line, quote=False))
        line = re.sub(r"^([#+>-]|\d+(?=[.)](?:\s|$)))", lambda m: "\\" + m[0] if not m[0].isdigit() else m[0] + "\\", line)
        quoted.append(("> " + line).rstrip())
    return "\n".join(["<!-- OCR image -->", "", *quoted])


def add_image_text(engine, cache, pages, reports, inline_images=None):
    """Quote the text that exercises, forms and diagrams keep inside a picture, below it."""
    inline_images = inline_images or {}
    media = (cache / "fast" / "media").resolve(), (cache / "retry" / "media").resolve()
    found = {}
    for item in reports:
        n = item["page"]
        # The page itself was already read, its pictures included.
        if "<!-- OCR -->" in pages[n]:
            continue
        for match in IMAGE.finditer(pages[n]):
            path = media[item["pass"] == "retry"] / match[2]
            # A quote below a formula would cut the sentence the formula stands in.
            if path.is_file() and match[2] not in inline_images.get(n, ()):
                found[n, match[2]] = path, digest(path)
    counts = Counter(key for _, key in found.values())
    # A picture repeated through the book is a logo or an icon.
    wanted = {key: path for path, key in found.values() if counts[key] < 3}
    with ThreadPoolExecutor(max_workers=min(4, os.cpu_count() or 1)) as pool:
        texts = dict(zip(wanted, pool.map(lambda key: ocr_image(engine, wanted[key], key, cache), wanted)))
    for item in reports:
        n = item["page"]
        page_words = set(tokens(plain(pages[n])))
        output = []
        table = 0
        for line in pages[n].split("\n"):
            output.append(line)
            table += line.count("<table") - line.count("</table")
            if table > 0 or line.lstrip().startswith("|"):
                continue
            for match in IMAGE.finditer(line):
                key = found.get((n, match[2]), (None, None))[1]
                lines = texts.get(key, [])
                if lines is None:
                    if "ocr-failed" not in item["issues"]:
                        item["issues"].append("ocr-failed")
                    continue
                words = tokens(" ".join(lines))
                # Text that is also in the text layer would only be repeated.
                if not words or sum(word in page_words for word in words) >= 0.9 * len(words):
                    continue
                output.extend(["", quote_image_text(lines)])
                item["ocr_images"] = item.get("ocr_images", 0) + 1
        if item.get("ocr_images"):
            pages[n] = "\n".join(output)
            if "verify-ocr" not in item["issues"]:
                item["issues"].append("verify-ocr")


def export_media(folder, cache, mode, pages, reports, *, drop_small_icons=False):
    if mode == "text":
        return
    if mode == "full":
        for name in {item["pass"] for item in reports} | {"fast"}:
            out = folder if name == "fast" else folder / name
            out.mkdir(exist_ok=True)
            shutil.copy2(cache / name / "structure.json", out)
            shutil.copytree(cache / name / "media", out / "media")

    # Only consume the engine's own numbered PNG names. PDF text cannot
    # select arbitrary files on the host.
    files = {}
    for item in reports:
        for match in IMAGE.finditer(pages[item["page"]]):
            path = cache / item["pass"] / "media" / match[2]
            if path.is_file() and path not in files:
                files[path] = digest(path)
    counts = Counter(files.values())
    for item in reports:
        def rewrite(match):
            path = cache / item["pass"] / "media" / match[2]
            if path not in files:
                item["issues"].append("missing-image")
                return match[1]
            if mode == "full":
                prefix = "retry/" if item["pass"] == "retry" else ""
                return match[0].replace("<media/", "<" + prefix + "media/")
            key = files[path]
            if drop_small_icons and not match[1] and counts[key] >= 3:
                with Image.open(path) as im:
                    if max(im.size) <= 64:
                        item["icons_removed"] = item.get("icons_removed", 0) + 1
                        item.setdefault("removed_icons", []).append({"name": match[2], "sha256": key})
                        if "icons-removed" not in item["issues"]:
                            item["issues"].append("icons-removed")
                        return ""
            target = folder / "media" / (key[:24] + ".png")
            if not target.exists():
                target.parent.mkdir(parents=True, exist_ok=True)
                shutil.copy2(path, target)
            return match[0].replace(match[2], target.name)

        n = item["page"]
        pages[n] = IMAGE.sub(rewrite, pages[n])


def publish(staged, output, logs):
    if not output.exists():
        staged.rename(output)
        return
    # Retain prior editions and any manual edits, including translations.
    backup = logs / "backups" / uuid.uuid4().hex / output.name
    backup.parent.mkdir(parents=True)
    logging.info("Lưu phiên bản cũ tại %s", backup)
    output.rename(backup)
    try:
        staged.rename(output)
    except BaseException:
        backup.rename(output)
        raise


def book(source, output, logs, mode, engine, force=False, *,
         engine_identity=UNSET, drop_small_icons=False):
    if engine_identity is UNSET:
        engine_identity = cache_identity(engine)
    settings = {"version": VERSION, "pdf_sha256": digest(source), "source": source.name,
                "mode": mode, "ocr": engine.languages if engine else None,
                "engine_identity": engine_identity, "drop_small_icons": drop_small_icons}
    key = (hashlib.sha256(json.dumps(settings, sort_keys=True).encode()).hexdigest()
           if engine_identity is not None else uuid.uuid4().hex)
    if output.exists():
        if not (output / REPORT).is_file() or output.is_symlink():
            raise FileExistsError(f"Thư mục chưa được quản lý: {output}")
        previous = read_json(output / REPORT)
        if previous.get("tool") != "odl-books":
            raise FileExistsError(f"Không ghi đè thư mục có sẵn: {output}")
        if (not force and engine_identity is not None and previous["settings"] == settings
                and previous["files"] == manifest(output)):
            if not any(set(p["issues"]) & {"ocr-failed", "ocr-empty"} or p.get("retry") == "failed"
                       for p in previous["pages"]):
                return previous, True

    cache = logs / ".resume" / key
    if force and cache.exists():
        cache.rename(cache.with_name(uuid.uuid4().hex))
    cache.mkdir(parents=True, exist_ok=True)
    output.parent.mkdir(parents=True, exist_ok=True)
    with pdfium.PdfDocument(source) as doc:
        tagged = bool(pdfium.raw.FPDFCatalog_IsTagged(doc))
        pages = extract(source, cache / "fast", mode, tagged, range(1, len(doc) + 1))
        reports = choose_pages(source, doc, pages, cache, mode, engine)
        restore_emphasis(cache, pages, reports)
        moved = place_inline_images(doc, cache, pages, reports) if mode != "text" else {}
    if engine and mode != "text":
        add_image_text(engine, cache, pages, reports, moved)
    with tempfile.TemporaryDirectory(dir=output.parent) as temp:
        staged = Path(temp) / "ready"
        staged.mkdir()
        export_media(staged, cache, mode, pages, reports, drop_small_icons=drop_small_icons)
        if mode == "full":
            # Keep a visual reference for layouts where plain text cannot
            # reliably represent superscripts or the order of table columns.
            with pdfium.PdfDocument(source) as original:
                for item in reports:
                    visual = {"check-formula", "check-table-order", "check-table-rows", "check-phrases",
                              "check-reading-order", "check-layout", "check-sentence", "check-paragraph-labels", "check-figures"}
                    if not visual.intersection(item["issues"]) and not set(item["repairs"]) - {"continuation", "paragraph-labels", "quoted-boxes", "spacing", "split-words"}:
                        continue
                    n = item["page"]
                    path = f"media/page-{n}.png"
                    with closing(original[n - 1]) as page:
                        with closing(page.render(scale=min(2, 2400 / max(page.get_size())))) as bitmap:
                            bitmap.to_pil().save(staged / path)
                    item["reference_image"] = path
                    pages[n] += f"\n\n[PDF page {n}]({path})"
        for n, notes in split_annotations(read_pages(cache / "fast", list(pages)))[1].items():
            pages[n] = (pages[n] + "\n\n" + notes).strip()
        md = "\n\n".join(f"<!-- PDF page {n} -->\n\n{text}" for n, text in pages.items()) + "\n"
        (staged / (source.stem + ".md")).write_text(md, encoding="utf-8")
        findings = check_document(md, staged)
        chapters = write_reading_files(staged, md, source.stem, reports)
        review = any(p["issues"] for p in reports) or bool(findings)
        report = {"tool": "odl-books", "settings": settings, "tagged": tagged,
                  "status": "review" if review else "ok", "page_count": len(pages),
                  "pages": reports, "document_checks": findings, "files": {}}
        report["chapters"] = chapters
        write_report(staged, source.name, report)
        report["files"] = manifest(staged)
        write_json(staged / REPORT, report)
        if digest(source) != settings["pdf_sha256"]:
            raise ValueError("PDF đã thay đổi trong lúc xử lý")
        publish(staged, output, logs)
    shutil.rmtree(cache, ignore_errors=True)
    return report, False


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, default=Path(__file__).resolve().parent)
    parser.add_argument("--mode", choices=["text", "smart", "full"], default="smart")
    parser.add_argument("--ocr", default="auto", help="auto, off, vie, eng, vie+eng, ...")
    parser.add_argument("--force", action="store_true", help="Rebuild and archive earlier results")
    parser.add_argument("--drop-small-icons", action="store_true",
                        help="SMART only: discard repeated unlabelled tiny images (may lose meaningful symbols)")
    args = parser.parse_args(argv)
    if args.drop_small_icons and args.mode != "smart":
        parser.error("--drop-small-icons requires --mode smart")
    root = args.root.resolve()
    inputs, outputs, logs = (root / name for name in ("PDF", "MARKDOWN", "LOGS"))
    for folder in (inputs, outputs, logs):
        folder.mkdir(parents=True, exist_ok=True)
    logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(message)s",
                        handlers=[logging.FileHandler(logs / "conversion.log", encoding="utf-8"),
                                  logging.StreamHandler()])
    sources = sorted(p for p in inputs.rglob("*") if p.is_file() and p.suffix.lower() == ".pdf")
    if not sources:
        print(f"Hãy chép sách vào {inputs} rồi chạy lại.")
        return 0
    engine = None
    if args.ocr != "off":
        try:
            engine = Tesseract.detect(args.ocr)
        except (OSError, subprocess.SubprocessError):
            logging.exception("Không thể chạy Tesseract")
    logging.info("%d PDF | %s | OCR: %s", len(sources), args.mode, engine.languages if engine else "off")
    if args.drop_small_icons:
        logging.warning("Đã bật lọc ảnh nhỏ: có thể mất ký hiệu có nghĩa. Xem icons-removed trong báo cáo.")
    use_bundled_engine()
    engine_identity = cache_identity(engine)
    failures = []
    reviews = 0
    errors = 0
    seen = {}
    duplicates = []
    started = time.monotonic()
    for index, source in enumerate(sources, 1):
        relative = source.relative_to(inputs)
        logging.info("[%d/%d] %s", index, len(sources), relative)
        try:
            output = outputs / relative.with_suffix("")
            # A.pdf and A/B.pdf must not share a managed output directory.
            if source.with_suffix("").is_dir():
                output = output.with_name(relative.name)
            report, skipped = book(source, output, logs,
                                   args.mode, engine, args.force, engine_identity=engine_identity,
                                   drop_small_icons=args.drop_small_icons)
            logging.info("%s %s", "Bỏ qua" if skipped else "Đã xuất", report["status"])
            key = report["settings"]["pdf_sha256"]
            if key in seen:
                duplicates.append({"pdf": str(relative), "same_as": seen[key]})
                logging.warning("Trùng nội dung: %s và %s", relative, seen[key])
            seen.setdefault(key, str(relative))
            reviews += report["status"] == "review"
            for item in report["pages"]:
                if item["issues"]:
                    failures.append({"pdf": str(relative), "page": item["page"],
                                     "issues": item["issues"]})
        except Exception as exc:
            errors += 1
            failures.append({"pdf": str(relative), "page": None, "error": explain(exc)})
            logging.exception("Không thể chuyển %s\n%s", relative, explain(exc))
        write_json(logs / "failed-pages.json", failures)
        write_json(logs / "duplicates.json", duplicates)
        eta = (time.monotonic() - started) * (len(sources) - index) / index
        logging.info("%.0f%% | còn khoảng %.0f giây", 100 * index / len(sources), eta)
    logging.info("Hoàn tất %d sách | cần kiểm tra %d | lỗi %d | %s",
                 len(sources) - errors, reviews, errors, outputs)
    return 1 if errors else 0


if __name__ == "__main__":
    raise SystemExit(main())
