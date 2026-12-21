"""Desktop first-run setup. Install the fork's own wheel, never a different PyPI CLI."""
import hashlib
import os
from pathlib import Path
import platform
import shutil
import subprocess
import sys
import venv

HERE = Path(__file__).resolve().parent


def source_version(repo):
    digest = hashlib.sha256()
    for directory in ("java", "python/opendataloader-pdf", "scripts/books"):
        for path in sorted((repo / directory).rglob("*")):
            relative = path.relative_to(repo)
            if {"target", ".venv", "dist", "__pycache__", "jar"} & set(relative.parts):
                continue
            if path.is_file() and (path.suffix in {".java", ".xml", ".py", ".toml"}
                                   or "resources" in relative.parts or path.name == "requirements.txt"):
                digest.update(str(relative).encode())
                digest.update(hashlib.sha256(path.read_bytes()).digest())
    return "source-" + digest.hexdigest()[:16]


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
            sys.exit("Hãy giải nén lại trọn bộ công cụ, gồm đúng một tệp .whl.")
        if not shutil.which("mvn"):
            sys.exit("Bản mã nguồn cần Maven. Để dùng ngay, tải windows-books hoặc macos-books từ GitHub Actions.")
        version = source_version(repo)
    home = Path(os.environ.get("LOCALAPPDATA", Path.home())) / "OpenDataLoaderBooks"
    env = home / f"{version}-{platform.machine()}-py{sys.version_info.major}{sys.version_info.minor}"
    python = env / ("Scripts/python.exe" if os.name == "nt" else "bin/python")
    ready = env / ".ready"
    if not python.exists() or not ready.exists():
        if not wheels:
            subprocess.run(["mvn", "-B", "clean", "package", "-DskipTests"], cwd=repo / "java", check=True)
        print("Đang cài các thư viện xử lý PDF...", flush=True)
        if not python.exists():
            venv.create(env, with_pip=True)
        subprocess.run([str(python), "-m", "pip", "install", "--disable-pip-version-check",
                        "--upgrade", "-r", str(requirements), str(package)], check=True)
        ready.touch()
    args = sys.argv[1:]
    if args == ["--setup"]:
        return 0
    program = "convert_books.py"
    if args[:1] == ["--gui"]:
        program = "desktop.py"
        args = args[1:]
        if subprocess.call([str(python), "-c", "import importlib.util as u; exit(u.find_spec('tkinterdnd2') is None)"]):
            subprocess.run([str(python), "-m", "pip", "install", "tkinterdnd2>=0.4,<0.5"], check=True)
    return subprocess.call([str(python), "-X", "utf8", str(HERE / program), *args])


if __name__ == "__main__":
    sys.exit(main())
