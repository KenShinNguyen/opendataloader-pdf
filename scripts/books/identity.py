"""Content identity for safe Books output and checkpoint reuse."""
import hashlib
import importlib.resources as resources
import logging
import os
from pathlib import Path
import platform
import shutil
import subprocess

import PIL
import pypdfium2 as pdfium

from quality import CHECKER

NATIVE = "OPENDATALOADER_PDF_NATIVE"
UNSET = object()


def digest(path):
    checksum = hashlib.sha256()
    with path.open("rb") as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            checksum.update(chunk)
    return checksum.hexdigest()


def executable_identity(path, version_flag):
    """Use actual bytes as well as the runtime version (not the path)."""
    version = subprocess.run([str(path), version_flag], capture_output=True, timeout=15, check=True)
    # Do not put local paths or JVM options leaked by a launcher in reports.
    return {"sha256": digest(Path(path)),
            "version_sha256": hashlib.sha256(version.stdout + b"\0" + version.stderr).hexdigest()}


def native_identity(executable):
    actual = executable.resolve(strict=True)

    def libraries(directory):
        return {p.name: digest(p) for p in sorted(directory.iterdir())
                if (p.suffix.lower() in {".so", ".dylib", ".dll"} or ".so." in p.name.lower())
                and (p.is_file() or p.is_symlink())}

    # Native release archives place runtime AWT/font libraries next to the
    # launcher. Hash both the launcher location and its real location if the
    # user selects a symlink; do not publish absolute paths.
    result = {"native_sha256": digest(actual), "native_libraries": libraries(actual.parent)}
    if executable.absolute().parent != actual.parent:
        result["launcher_libraries"] = libraries(executable.absolute().parent)
    return result


def parser_identity():
    package = resources.files("opendataloader_pdf")
    wrapper = {p.name: digest(p) for p in sorted(package.iterdir(), key=lambda p: p.name)
               if p.is_file() and p.name.endswith(".py")}
    if not wrapper:
        raise ValueError("OpenDataLoader wrapper not found")
    native = os.environ.get(NATIVE)
    if native:
        return {**native_identity(Path(native)), "wrapper": wrapper}
    java = shutil.which("java")
    if not java:
        raise ValueError("Java not found")
    jar = package.joinpath("jar").joinpath("opendataloader-pdf-cli.jar")
    return {"jar_sha256": digest(jar), "wrapper": wrapper,
            "java": executable_identity(java, "-version")}


def ocr_identity(engine):
    if engine is None:
        return {"enabled": False}
    if engine.tessdata is None:
        raise ValueError("Tesseract data directory not identifiable")
    # The same directory is passed explicitly to OCR by Tesseract.read.
    trained = {lang: digest(engine.tessdata / (lang + ".traineddata"))
               for lang in engine.languages.split("+")}
    return {"enabled": True, "languages": engine.languages,
            "engine": executable_identity(engine.executable, "--version"), "traineddata": trained,
            "profile": "stdin/png/grayscale/300dpi/max5000px/default-psm/default-oem/stdout"}


def script_identity():
    # In a source checkout the document checker is in scripts/, whereas
    # packaged Books places it beside convert_books.py. Hash the one loaded.
    scripts = {p.name: digest(p) for p in sorted(Path(__file__).parent.glob("*.py"))}
    scripts[CHECKER.name] = digest(CHECKER)
    return scripts


def cache_identity(engine):
    """A missing component prevents both skipping output and using stale checkpoints."""
    try:
        return {
            "parser": parser_identity(),
            "scripts": script_identity(),
            "ocr": ocr_identity(engine),
            "runtime": {"python": platform.python_version(), "system": platform.system(),
                        "machine": platform.machine(), "pillow": PIL.__version__,
                        "pdfium": str(pdfium.PDFIUM_INFO), "pypdfium": str(pdfium.PYPDFIUM_INFO)},
        }
    except (OSError, ValueError, RuntimeError, AttributeError, ImportError, subprocess.SubprocessError):
        logging.warning("Không xác định được phiên bản bộ chuyển đổi/OCR; không dùng lại cache.")
        return None
