"""Windows first-run setup. Install the fork's own wheel, never a different PyPI CLI."""
import hashlib
import os
from pathlib import Path
import shutil
import subprocess
import sys
import venv

HERE = Path(__file__).resolve().parent


def main():
    if sys.version_info < (3, 10):
        sys.exit("Cần Python 3.10 trở lên.")
    if not shutil.which("java") and not os.getenv("OPENDATALOADER_PDF_NATIVE"):
        sys.exit("Cần Java 11 trở lên. Hãy cài Java rồi mở lại chương trình.")
    wheels = list(HERE.glob("opendataloader_pdf-*.whl"))
    requirements = HERE / "requirements.txt"
    if len(wheels) == 1:
        package = wheels[0]
        version = hashlib.sha256(package.read_bytes() + requirements.read_bytes()).hexdigest()[:16]
    else:
        repo = HERE.parents[1]
        package = repo / "python" / "opendataloader-pdf"
        if wheels or not (package / "pyproject.toml").is_file():
            sys.exit("Hãy giải nén lại trọn bộ windows-books, gồm đúng một tệp .whl.")
        if not shutil.which("mvn"):
            sys.exit("Bản mã nguồn cần Maven. Để dùng ngay, tải windows-books từ GitHub Actions.")
        subprocess.run(["mvn", "-B", "package", "-DskipTests"], cwd=repo / "java", check=True)
        version = "source"
    home = Path(os.environ.get("LOCALAPPDATA", Path.home())) / "OpenDataLoaderBooks"
    env = home / f"{version}-py{sys.version_info.major}{sys.version_info.minor}"
    python = env / ("Scripts/python.exe" if os.name == "nt" else "bin/python")
    ready = env / ".ready"
    if not python.exists() or not ready.exists() or version == "source":
        print("Đang cài các thư viện xử lý PDF...", flush=True)
        if not python.exists():
            venv.create(env, with_pip=True)
        subprocess.run([str(python), "-m", "pip", "install", "--disable-pip-version-check",
                        "--upgrade", "-r", str(requirements), str(package)], check=True)
        ready.touch()
    return subprocess.call([str(python), "-X", "utf8", str(HERE / "convert_books.py"),
                            *sys.argv[1:]])


if __name__ == "__main__":
    sys.exit(main())
