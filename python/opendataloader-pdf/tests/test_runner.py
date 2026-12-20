"""Unit tests for runner.py error-handling behaviour.

Regression: when the JAR fails, the streaming branch already wrote the
JAR's stdout to the console live, so the except handler must not re-emit
the captured copy. The quiet branch, conversely, has not surfaced anything
yet and is allowed to print the captured streams — but only once
(``CalledProcessError.output`` and ``.stdout`` are the same attribute).
"""

import io
import json
import os
import subprocess
from unittest.mock import MagicMock

import pytest

from opendataloader_pdf import runner


class _FakeAsFile:
    def __init__(self, path):
        self._path = path

    def __enter__(self):
        return self._path

    def __exit__(self, *_args):
        return False


@pytest.fixture
def patched_jar(monkeypatch, tmp_path):
    """Bypass the real resources lookup so run_jar reaches subprocess."""
    fake_jar = tmp_path / "opendataloader-pdf-cli.jar"
    fake_jar.write_bytes(b"")
    fake_traversable = MagicMock()
    fake_traversable.joinpath = lambda *_a, **_kw: fake_jar
    monkeypatch.setattr(runner.resources, "files", lambda _pkg: fake_traversable)
    monkeypatch.setattr(runner.resources, "as_file", lambda p: _FakeAsFile(p))


def test_streaming_failure_does_not_duplicate_output(monkeypatch, capsys, patched_jar):
    """Streaming mode prints JAR output live; the except handler must not
    re-emit the captured copy on stderr."""
    jar_output = "Invalid page range format: '-10'\nusage: [options] ...\n"

    fake_process = MagicMock()
    fake_process.stdout = iter([jar_output])
    fake_process.wait.return_value = 2
    fake_process.__enter__ = lambda self: self
    fake_process.__exit__ = lambda self, *_a: False

    monkeypatch.setattr(runner.subprocess, "Popen", lambda *_a, **_kw: fake_process)

    with pytest.raises(subprocess.CalledProcessError):
        runner.run_jar(["--bogus"], quiet=False)

    captured = capsys.readouterr()
    # JAR text appears exactly once: the live streaming write.
    assert "Invalid page range format" in captured.out
    assert captured.out.count("usage: [options]") == 1
    # The except handler did NOT re-emit the captured copy on stderr.
    assert "Invalid page range format" not in captured.err
    assert "usage: [options]" not in captured.err
    # Meta info is still surfaced.
    assert "Error running opendataloader-pdf CLI." in captured.err
    assert "Return code: 2" in captured.err


def test_quiet_success_relays_stdout_but_not_stderr(monkeypatch, capsys, patched_jar):
    """Quiet mode must relay the JAR's stdout (--to-stdout payload, folder
    summary line) to the caller while still suppressing the JAR's log
    stream (stderr). Regression: --quiet + --to-stdout produced no output,
    breaking pipe consumers."""
    result = subprocess.CompletedProcess(
        args=["java", "-jar", "fake.jar"],
        returncode=0,
        stdout="extracted text payload\n",
        stderr="[INFO] java log noise\n",
    )
    monkeypatch.setattr(runner.subprocess, "run", MagicMock(return_value=result))

    returned = runner.run_jar(["doc.pdf", "--quiet", "--to-stdout"], quiet=True)

    captured = capsys.readouterr()
    # Payload reaches the caller's stdout exactly once.
    assert captured.out.count("extracted text payload") == 1
    # The JAR's log stream stays suppressed (that is what quiet means).
    assert "java log noise" not in captured.out
    assert "java log noise" not in captured.err
    # Return value is unchanged for library callers.
    assert returned == "extracted text payload\n"


def test_quiet_relays_through_stdout_buffer_byte_path(monkeypatch, patched_jar):
    """The production CLI writes the relayed payload through
    ``sys.stdout.buffer`` (bytes), not the ``sys.stdout.write`` (str)
    fallback. ``capsys`` replaces ``sys.stdout`` with an object whose
    ``.buffer`` semantics differ, so the sibling test only exercises the
    str branch. This drives the real byte-relay path and asserts the
    payload is encoded to UTF-8 and written exactly once, intact — covering
    the ``encode("utf-8", "replace")`` step that the str branch skips.
    """
    payload = "héllo 한글 payload\n"  # non-ASCII: exercises the utf-8 encode
    result = subprocess.CompletedProcess(
        args=["java", "-jar", "fake.jar"],
        returncode=0,
        stdout=payload,
        stderr="[INFO] java log noise\n",
    )
    monkeypatch.setattr(runner.subprocess, "run", MagicMock(return_value=result))

    # Fake stdout with a real binary buffer, mirroring a genuine TextIOWrapper
    # (hasattr(sys.stdout, "buffer") is True), so run_jar takes the byte path.
    fake_stdout = MagicMock()
    fake_stdout.buffer = io.BytesIO()
    monkeypatch.setattr(runner.sys, "stdout", fake_stdout)

    returned = runner.run_jar(["doc.pdf", "--quiet", "--to-stdout"], quiet=True)

    written = fake_stdout.buffer.getvalue()
    # Byte path was taken: payload written as UTF-8 exactly once, intact.
    assert written == payload.encode("utf-8")
    assert written.decode("utf-8") == payload
    # The str fallback branch was NOT used.
    fake_stdout.write.assert_not_called()
    fake_stdout.buffer.flush()  # buffer is flushed by run_jar; no error
    # Return value is unchanged for library callers.
    assert returned == payload


def test_quiet_failure_prints_captured_streams_once(monkeypatch, capsys, patched_jar):
    """Quiet mode captures output, so the except handler surfaces it — but
    must avoid the old bug where Output and Stdout (aliases) both printed."""
    error = subprocess.CalledProcessError(
        returncode=2,
        cmd=["java", "-jar", "fake.jar"],
        output="captured stdout text",
        stderr="captured stderr text",
    )
    monkeypatch.setattr(runner.subprocess, "run", MagicMock(side_effect=error))

    with pytest.raises(subprocess.CalledProcessError):
        runner.run_jar(["--bogus"], quiet=True)

    err = capsys.readouterr().err
    assert err.count("captured stdout text") == 1
    assert err.count("captured stderr text") == 1
    # The pre-fix code printed both "Output:" and "Stdout:" with the same text.
    assert "Output:" not in err
    assert "Stdout: captured stdout text" in err
    assert "Stderr: captured stderr text" in err
    assert "Error running opendataloader-pdf CLI." in err
    assert "Return code: 2" in err


@pytest.mark.parametrize(
    "env, expect_override",
    [
        ({}, True),
        ({"LANG": "C"}, True),
        ({"LC_ALL": "POSIX", "LANG": "en_US.UTF-8"}, True),
        ({"LANG": "en_US.UTF-8"}, False),
        ({"LC_CTYPE": "vi_VN.utf8"}, False),
        ({"LC_ALL": "C.UTF-8"}, False),
    ],
)
def test_java_env_forces_utf8_locale_on_linux(monkeypatch, env, expect_override):
    """Under a non-UTF-8 locale the JVM turns non-ASCII path characters into
    '?' and reports the file as not found; the runner must hand Java a UTF-8
    locale in that case and leave a UTF-8 one alone."""
    monkeypatch.setattr(runner.sys, "platform", "linux")
    for name in ("LC_ALL", "LC_CTYPE", "LANG"):
        monkeypatch.delenv(name, raising=False)
    for name, value in env.items():
        monkeypatch.setenv(name, value)

    result = runner._java_env()

    if expect_override:
        assert result is not None
        assert result["LC_ALL"] == "C.UTF-8"
    else:
        assert result is None


@pytest.mark.parametrize("platform", ["darwin", "win32"])
def test_java_env_untouched_off_linux(monkeypatch, platform):
    monkeypatch.setattr(runner.sys, "platform", platform)
    monkeypatch.delenv("LC_ALL", raising=False)
    monkeypatch.delenv("LANG", raising=False)
    assert runner._java_env() is None


def test_run_jar_passes_java_env(monkeypatch, patched_jar):
    seen = {}

    def fake_run(*_a, **kw):
        seen["env"] = kw.get("env")
        return subprocess.CompletedProcess(args=[], returncode=0, stdout="", stderr="")

    monkeypatch.setattr(runner, "_java_env", lambda: {"LC_ALL": "C.UTF-8"})
    monkeypatch.setattr(runner.subprocess, "run", fake_run)
    runner.run_jar(["--help"], quiet=True)
    assert seen["env"] == {"LC_ALL": "C.UTF-8"}


def _capture_run(monkeypatch, seen):
    """Record the command, env and args-file content of one quiet run."""

    def fake_run(command, **kw):
        seen["command"] = command
        seen["env"] = kw.get("env")
        args_file = (kw.get("env") or {}).get(runner._ARGS_FILE_ENV)
        if args_file:
            with open(args_file, encoding="utf-8") as handle:
                seen["file_args"] = json.load(handle)
        return subprocess.CompletedProcess(args=[], returncode=0, stdout="", stderr="")

    monkeypatch.setattr(runner.subprocess, "run", fake_run)


def test_windows_non_ascii_arguments_go_through_utf8_file(monkeypatch, patched_jar):
    """The Windows java launcher turns characters outside the ANSI code page
    into '?', so Vietnamese paths must reach the JAR in a UTF-8 file named
    by an environment variable, with nothing on the command line."""
    monkeypatch.setattr(runner.sys, "platform", "win32")
    seen = {}
    _capture_run(monkeypatch, seen)
    args = ["-o", r"C:\Kết quả", "Báo cáo tài chính.pdf"]

    runner.run_jar(args, quiet=True)

    assert seen["file_args"] == args
    assert seen["command"][-1].endswith(".jar")
    assert not os.path.exists(seen["env"][runner._ARGS_FILE_ENV])


def test_ascii_arguments_stay_on_the_command_line(monkeypatch, patched_jar):
    monkeypatch.setattr(runner.sys, "platform", "win32")
    seen = {}
    _capture_run(monkeypatch, seen)

    runner.run_jar(["report.pdf"], quiet=True)

    assert seen["command"][-1] == "report.pdf"
    assert "file_args" not in seen


def test_non_ascii_arguments_stay_on_the_command_line_off_windows(monkeypatch, patched_jar):
    monkeypatch.setattr(runner.sys, "platform", "darwin")
    seen = {}
    _capture_run(monkeypatch, seen)

    runner.run_jar(["Báo cáo.pdf"], quiet=True)

    assert seen["command"][-1] == "Báo cáo.pdf"
    assert "file_args" not in seen


def test_jvm_writes_utf8(monkeypatch, patched_jar):
    """Both streams are decoded as UTF-8, so the JVM must encode them so."""
    seen = {}
    _capture_run(monkeypatch, seen)

    runner.run_jar(["report.pdf"], quiet=True)

    for option in ("-Dfile.encoding=UTF-8", "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8"):
        assert option in seen["command"]


@pytest.fixture
def native_exe(monkeypatch, tmp_path):
    """Point OPENDATALOADER_PDF_NATIVE at a (fake) native executable."""
    exe = tmp_path / "opendataloader-pdf"
    exe.write_bytes(b"")
    monkeypatch.setenv(runner._NATIVE_ENV, str(exe))
    return str(exe)


def test_native_executable_replaces_java(monkeypatch, native_exe):
    """With OPENDATALOADER_PDF_NATIVE set, the executable runs the arguments
    directly: no java, no JVM options, no bundled JAR lookup."""
    monkeypatch.setattr(runner.sys, "platform", "linux")
    monkeypatch.setattr(
        runner.resources, "files", MagicMock(side_effect=AssertionError("JAR looked up"))
    )
    seen = {}
    _capture_run(monkeypatch, seen)

    runner.run_jar(["-f", "markdown", "report.pdf"], quiet=True)

    assert seen["command"] == [native_exe, "-f", "markdown", "report.pdf"]
    # built with UTF-8 file-name encoding, so no C.UTF-8 override is needed
    assert seen["env"] is None


def test_native_executable_on_windows_uses_utf8_arguments_file(monkeypatch, native_exe):
    monkeypatch.setattr(runner.sys, "platform", "win32")
    seen = {}
    _capture_run(monkeypatch, seen)
    args = ["-o", r"C:\Kết quả", "Báo cáo tài chính.pdf"]

    runner.run_jar(args, quiet=True)

    assert seen["command"] == [native_exe]
    assert seen["file_args"] == args


def test_native_executable_missing_is_reported(monkeypatch, tmp_path):
    missing = tmp_path / "nowhere" / "opendataloader-pdf"
    monkeypatch.setenv(runner._NATIVE_ENV, str(missing))

    with pytest.raises(FileNotFoundError, match="OPENDATALOADER_PDF_NATIVE"):
        runner.run_jar(["report.pdf"], quiet=True)


def test_missing_java_mentions_native_option(monkeypatch, capsys, patched_jar):
    monkeypatch.delenv(runner._NATIVE_ENV, raising=False)

    def no_java(*_a, **_kw):
        raise FileNotFoundError("java")

    monkeypatch.setattr(runner.subprocess, "run", no_java)
    with pytest.raises(FileNotFoundError):
        runner.run_jar(["report.pdf"], quiet=True)

    assert "OPENDATALOADER_PDF_NATIVE" in capsys.readouterr().err


def test_windows_has_a_smaller_command_line_budget():
    paths = ["annual report.pdf"] * 2000
    assert runner._needs_args_file(paths, "win32")
    assert not runner._needs_args_file(paths, "linux")


@pytest.mark.parametrize("platform", ["win32", "linux", "darwin"])
def test_large_batch_uses_one_args_file(monkeypatch, patched_jar, platform):
    monkeypatch.setattr(runner.sys, "platform", platform)
    seen = {}
    _capture_run(monkeypatch, seen)
    args = [f"annual reports/report {i}.pdf" for i in range(5000)] + ["--format", "json"]

    runner.run_jar(args, quiet=True)

    assert seen["command"][-1].endswith(".jar")
    assert seen["file_args"] == args
    assert not os.path.exists(seen["env"][runner._ARGS_FILE_ENV])


def test_large_native_batch_cleans_up_after_launch_failure(monkeypatch, native_exe):
    monkeypatch.setattr(runner.sys, "platform", "linux")
    args = ["ế" * 60 + ".pdf"] * 600
    files = []

    def fail(command, **kw):
        assert command == [native_exe]
        files.append(kw["env"][runner._ARGS_FILE_ENV])
        with open(files[0], encoding="utf-8") as handle:
            assert json.load(handle) == args
        raise PermissionError("launch failed")

    monkeypatch.setattr(runner.subprocess, "run", fail)
    with pytest.raises(PermissionError, match="launch failed"):
        runner.run_jar(args, quiet=True)
    assert not os.path.exists(files[0])
