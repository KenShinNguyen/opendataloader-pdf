"""Tests that an aborted upload never leaves a temp PDF behind.

Both upload endpoints stream the request body into a
``NamedTemporaryFile(delete=False)`` *before* entering the ``try/finally``
that unlinks it. If the stream raises part-way through (the usual cause is a
client disconnecting mid-upload), the ``finally`` never runs and the partial
PDF stays on disk forever. Repeated aborted uploads then fill the disk.

These tests drive the endpoint callables directly with an ``UploadFile`` whose
``read()`` raises, and assert nothing is left in the temp directory.
"""

import asyncio
import tempfile
import threading
from pathlib import Path
from unittest.mock import MagicMock, patch

import pytest


class _ExplodingUpload:
    """UploadFile stand-in that yields one chunk then fails, like a disconnect."""

    def __init__(self, chunks_before_failure=1):
        self._remaining = chunks_before_failure

    async def read(self, _size=-1):
        if self._remaining > 0:
            self._remaining -= 1
            return b"%PDF-1.4 partial payload"
        raise RuntimeError("client disconnected mid-upload")


def _endpoint(app, path):
    for route in app.routes:
        if getattr(route, "path", None) == path:
            return route.endpoint
    raise AssertionError(f"route {path} not registered")


def _temp_pdfs():
    return set(Path(tempfile.gettempdir()).glob("*.pdf"))


# The endpoints are called directly (not through TestClient) so the upload can
# fail mid-stream; that means FastAPI's parameter defaults are not resolved and
# non-file params must be supplied explicitly.
_EXTRA_KWARGS = {
    "/v1/convert/file": {"page_ranges": None},
    "/v1/profile/file": {},
}


@pytest.mark.parametrize(
    "path", ["/v1/convert/file", "/v1/profile/file"]
)
def test_aborted_upload_leaves_no_temp_file(hybrid_server_module, path):
    """A read() failure mid-upload must still unlink the temp PDF."""
    app = hybrid_server_module.create_app()
    hybrid_server_module.converter = MagicMock()

    before = _temp_pdfs()

    # /v1/profile/file builds its profile converters on first use. These tests
    # are about temp-file handling, and with the [hybrid] extra installed that
    # construction is real and slow, so stub the factory out.
    with patch.object(hybrid_server_module, "create_converter", return_value=MagicMock()):
        with pytest.raises(RuntimeError, match="client disconnected"):
            asyncio.run(
                _endpoint(app, path)(_ExplodingUpload(), **_EXTRA_KWARGS[path])
            )

    leaked = _temp_pdfs() - before
    assert not leaked, f"aborted upload leaked temp file(s): {leaked}"


def test_profile_endpoint_enforces_max_file_size(hybrid_server_module):
    """/v1/profile/file must honour the same size cap as /v1/convert/file.

    Without a cap an unauthenticated client can stream unlimited bytes to
    disk through the profiling endpoint.
    """

    class _BigUpload:
        def __init__(self, total_chunks=4):
            self._remaining = total_chunks

        async def read(self, _size=-1):
            if self._remaining > 0:
                self._remaining -= 1
                return b"x" * 1024
            return b""

    app = hybrid_server_module.create_app(max_file_size=2048)
    hybrid_server_module.converter = MagicMock()

    before = _temp_pdfs()
    with patch.object(hybrid_server_module, "create_converter", return_value=MagicMock()):
        response = asyncio.run(_endpoint(app, "/v1/profile/file")(_BigUpload()))

    assert response.status_code == 413
    assert not (_temp_pdfs() - before)


@pytest.mark.parametrize("path", ["/v1/convert/file", "/v1/profile/file"])
def test_worker_keeps_upload_until_finished_after_cancellation(hybrid_server_module, path):
    """A cancelled request must not unlink a PDF still owned by a worker."""
    from io import BytesIO

    from starlette.datastructures import UploadFile

    async def exercise():
        started = asyncio.Event()
        release = threading.Event()
        loop = asyncio.get_running_loop()
        observed = {}

        def convert(filename, **kwargs):
            observed["path"] = Path(filename)
            loop.call_soon_threadsafe(started.set)
            if not release.wait(5):
                raise RuntimeError("test did not release worker")
            observed["content"] = Path(filename).read_bytes()
            return MagicMock()

        converter = MagicMock()
        converter.convert = convert
        app = hybrid_server_module.create_app()
        with patch.object(hybrid_server_module, "converter", converter), patch.object(
            hybrid_server_module, "create_converter", return_value=converter
        ):
            upload = UploadFile(BytesIO(b"test contents"), filename="sample.pdf")
            task = asyncio.create_task(_endpoint(app, path)(upload, **_EXTRA_KWARGS[path]))
            try:
                await asyncio.wait_for(started.wait(), timeout=5)
                task.cancel()
                with pytest.raises(asyncio.CancelledError):
                    await task
                assert observed["path"].is_file()
            finally:
                release.set()
                await upload.close()
        return observed

    # asyncio.run joins the default executor, including detached workers.
    observed = asyncio.run(exercise())
    assert observed["content"] == b"test contents"
    assert not observed["path"].exists()
