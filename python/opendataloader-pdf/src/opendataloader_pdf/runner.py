"""
Low-level JAR runner for opendataloader-pdf.
"""
import importlib.resources as resources
import os
import subprocess
import sys
from typing import Dict, List, Optional

# The consistent name of the JAR file bundled with the package
_JAR_NAME = "opendataloader-pdf-cli.jar"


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


def run_jar(args: List[str], quiet: bool = False) -> str:
    """Run the opendataloader-pdf JAR with the given arguments."""
    try:
        # Access the embedded JAR inside the package
        jar_ref = resources.files("opendataloader_pdf").joinpath("jar", _JAR_NAME)
        with resources.as_file(jar_ref) as jar_path:
            # Force headless AWT so macOS doesn't surface a Dock icon (and
            # steal focus) every time the JVM touches ImageIO/PDFBox
            # rendering. Safe on all OSes — the CLI never opens a UI window,
            # only manipulates BufferedImages.
            command = [
                "java",
                "-Djava.awt.headless=true",
                "-Dapple.awt.UIElement=true",
                "-jar",
                str(jar_path),
                *args,
            ]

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
                    env=_java_env(),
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
                env=_java_env(),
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

    except FileNotFoundError:
        print(
            "Error: 'java' command not found. Please ensure Java is installed "
            "and in your system's PATH.",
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
