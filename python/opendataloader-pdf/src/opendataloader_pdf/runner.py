"""
Low-level JAR runner for opendataloader-pdf.
"""
import contextlib
import importlib.resources as resources
import json
import os
import subprocess
import sys
import tempfile
from typing import Dict, Iterator, List, Optional, Tuple

# The consistent name of the JAR file bundled with the package
_JAR_NAME = "opendataloader-pdf-cli.jar"

# Path of a native executable of the CLI (from a GitHub release archive). When
# set, it runs instead of the bundled JAR, so Java is not needed.
_NATIVE_ENV = "OPENDATALOADER_PDF_NATIVE"

# Names a UTF-8 JSON file holding the JAR's arguments; read by the JAR's
# WrapperArguments when it is started with no command-line arguments.
_ARGS_FILE_ENV = "OPENDATALOADER_PDF_ARGS_FILE"

# Make the JVM write stdout/stderr as UTF-8 on every OS: both streams are
# decoded as UTF-8 below, but on Windows the JVM would otherwise encode them
# with the ANSI code page, turning Vietnamese file names in log lines into
# '?'. file.encoding covers Java 11-17, stdout/stderr.encoding Java 18+.
_UTF8_JVM_OPTIONS = [
    "-Dfile.encoding=UTF-8",
    "-Dstdout.encoding=UTF-8",
    "-Dstderr.encoding=UTF-8",
]


def _is_utf8_locale_name(name: str) -> bool:
    normalized = name.lower().replace("-", "").replace("_", "")
    return "utf8" in normalized


def _java_env() -> Optional[Dict[str, str]]:
    """Environment for the Java subprocess, or None to inherit unchanged.

    On Linux the JVM decodes command-line arguments and file names with the
    locale's codeset. Under a non-UTF-8 locale (LANG unset, "C" or "POSIX" —
    the default in most Docker images, cron jobs and CI runners) every
    non-ASCII character in a path becomes '?', so a file such as
    "Báo cáo tài chính.pdf" is reported as not found. Python itself already
    handles such paths (PEP 538/540), so the mismatch only bites the Java
    side; run it under C.UTF-8 in that case. macOS JVMs always use UTF-8, and
    Windows does not use the POSIX locale variables at all.
    """
    if not sys.platform.startswith("linux"):
        return None
    effective = (
        os.environ.get("LC_ALL")
        or os.environ.get("LC_CTYPE")
        or os.environ.get("LANG")
        or ""
    )
    if _is_utf8_locale_name(effective):
        return None
    env = dict(os.environ)
    env["LC_ALL"] = "C.UTF-8"
    return env


def _needs_args_file(args: List[str], platform: Optional[str] = None) -> bool:
    """Bypass command-line encoding and size limits for a single CLI run."""
    if platform is None:
        platform = sys.platform
    if platform == "win32":
        # The Java launcher loses non-ASCII characters. Allow worst-case
        # quoting and leave room for the launcher/JAR in 32,767 characters.
        return any(not arg.isascii() for arg in args) or sum(
            2 * len(arg) + 3 for arg in args
        ) > 28 * 1024

    # Budget a terminator and 64-bit argv pointer per entry, with headroom
    # for the environment and JVM flags on systems with a 128 KiB ARG_MAX.
    return sum(len(os.fsencode(arg)) + 9 for arg in args) > 96 * 1024


@contextlib.contextmanager
def _jar_arguments(
    args: List[str], env: Optional[Dict[str, str]], platform: Optional[str] = None
) -> Iterator[Tuple[List[str], Optional[Dict[str, str]]]]:
    """Yield the (command-line arguments, environment) to start the JAR with.

    Usually that is ``args`` and ``env`` unchanged. For large batches and
    non-ASCII arguments on Windows, the arguments go to a temporary
    UTF-8 JSON file instead, the JAR is started with no arguments, and the
    file is named in an environment variable: the JVM reads environment
    variables through the wide-character API, so its path keeps every
    character even when the temp folder is under a Vietnamese user name.
    """
    if not _needs_args_file(args, platform):
        yield args, env
        return
    fd, path = tempfile.mkstemp(prefix="opendataloader-args-", suffix=".json")
    try:
        with os.fdopen(fd, "w", encoding="utf-8") as handle:
            json.dump(args, handle, ensure_ascii=False)
        file_env = dict(env if env is not None else os.environ)
        file_env[_ARGS_FILE_ENV] = path
        yield [], file_env
    finally:
        with contextlib.suppress(OSError):
            os.remove(path)


def _run_command(
    command: List[str], env: Optional[Dict[str, str]], quiet: bool
) -> str:
    if quiet:
        # Quiet mode → suppress the JAR's log stream (stderr) but
        # relay its stdout to the caller: --to-stdout content and the
        # folder summary line arrive on stdout, and swallowing them
        # breaks pipe consumers (`... --quiet --to-stdout | jq`).
        result = subprocess.run(
            command,
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
            text=True,
            check=True,
            encoding="utf-8",
            errors="replace",
            env=env,
        )
        if result.stdout:
            if hasattr(sys.stdout, "buffer"):
                sys.stdout.buffer.write(
                    result.stdout.encode("utf-8", errors="replace")
                )
                sys.stdout.buffer.flush()
            else:
                sys.stdout.write(result.stdout)
        return result.stdout

    # Streaming mode → live output
    with subprocess.Popen(
        command,
        stdout=subprocess.PIPE,
        stderr=subprocess.STDOUT,
        text=True,
        encoding="utf-8",
        errors="replace",
        env=env,
    ) as process:
        output_lines: List[str] = []
        for line in process.stdout:
            if hasattr(sys.stdout, "buffer"):
                sys.stdout.buffer.write(line.encode("utf-8", errors="replace"))
                sys.stdout.buffer.flush()
            else:
                sys.stdout.write(line)
            output_lines.append(line)

        return_code = process.wait()
        captured_output = "".join(output_lines)

        if return_code:
            raise subprocess.CalledProcessError(
                return_code, command, output=captured_output
            )
        return captured_output


def _native_executable() -> Optional[str]:
    """The native executable named by OPENDATALOADER_PDF_NATIVE, if any."""
    path = os.environ.get(_NATIVE_ENV)
    if not path:
        return None
    if not os.path.isfile(path):
        raise FileNotFoundError(
            f"{_NATIVE_ENV} is set to {path!r}, which is not a file. Point it at "
            "the opendataloader-pdf executable from a release archive, or unset "
            "it to use Java."
        )
    return path


def run_jar(args: List[str], quiet: bool = False) -> str:
    """Run the opendataloader-pdf CLI with the given arguments.

    Uses the native executable named by OPENDATALOADER_PDF_NATIVE when that is
    set, and otherwise the bundled JAR with ``java``.
    """
    native = _native_executable()
    try:
        if native is not None:
            # The executable is built with UTF-8 file-name and console
            # encodings whatever the locale, so it needs no JVM options or
            # locale override. Windows still mangles a non-ASCII command line,
            # so such arguments travel through the same UTF-8 file.
            with _jar_arguments(args, None) as (cli_args, env):
                return _run_command([native, *cli_args], env, quiet)

        # Access the embedded JAR inside the package
        jar_ref = resources.files("opendataloader_pdf").joinpath("jar", _JAR_NAME)
        with resources.as_file(jar_ref) as jar_path:
            # Force headless AWT so macOS doesn't surface a Dock icon (and
            # steal focus) every time the JVM touches ImageIO/PDFBox
            # rendering. Safe on all OSes — the CLI never opens a UI window,
            # only manipulates BufferedImages.
            with _jar_arguments(args, _java_env()) as (jar_args, env):
                command = [
                    "java",
                    "-Djava.awt.headless=true",
                    "-Dapple.awt.UIElement=true",
                    *_UTF8_JVM_OPTIONS,
                    "-jar",
                    str(jar_path),
                    *jar_args,
                ]
                return _run_command(command, env, quiet)

    except FileNotFoundError:
        if native is None:
            print(
                "Error: 'java' command not found. Please ensure Java is installed "
                "and in your system's PATH, or set "
                f"{_NATIVE_ENV} to a native opendataloader-pdf executable "
                "(from the GitHub release archives) to run without Java.",
                file=sys.stderr,
            )
        raise

    except subprocess.CalledProcessError as error:
        print("Error running opendataloader-pdf CLI.", file=sys.stderr)
        print(f"Return code: {error.returncode}", file=sys.stderr)
        # Streaming mode already wrote the JAR's output live to stdout, so
        # re-printing the captured copy would duplicate it. Only surface the
        # captured streams in quiet mode, where the caller has not seen them.
        # Note: CalledProcessError.output and .stdout are aliases for the same
        # attribute — printing both produces the same content twice.
        if quiet:
            if error.stdout:
                print(f"Stdout: {error.stdout}", file=sys.stderr)
            if error.stderr:
                print(f"Stderr: {error.stderr}", file=sys.stderr)
        raise
