from __future__ import annotations

import asyncio
import logging
import os
import socket
import subprocess
import sys
import time
import urllib.error
import urllib.request
from pathlib import Path

from websockets.asyncio.client import connect

from whisperrig.access_log import StripQueryStringFilter

TOKEN_MARKER = "QUERY_SECRET_MARKER_12345"
HTTP_MARKER = "HTTP_QUERY_MARKER_67890"


def _free_port() -> int:
    with socket.socket() as sock:
        sock.bind(("127.0.0.1", 0))
        return sock.getsockname()[1]


def _write_config(tmp_path: Path, port: int) -> Path:
    config = tmp_path / "config.toml"
    data_dir = tmp_path / "serve-data"
    config.write_text(
        f'host = "127.0.0.1"\nport = {port}\ndata_dir = "{data_dir}"\ncookie_secure = false\n',
        encoding="utf-8",
    )
    config.chmod(0o600)
    return config


def _wait_health(proc: subprocess.Popen[str], port: int, timeout: float = 15.0) -> None:
    deadline = time.monotonic() + timeout
    url = f"http://127.0.0.1:{port}/api/v1/health"
    while time.monotonic() < deadline:
        if proc.poll() is not None:
            stdout, stderr = proc.communicate()
            raise AssertionError(f"serve завершился раньше времени: {stdout}\n{stderr}")
        try:
            with urllib.request.urlopen(url, timeout=1) as response:
                if response.status == 200:
                    return
        except urllib.error.URLError, TimeoutError:
            time.sleep(0.05)
    raise AssertionError("serve не поднялся за отведённое время")


async def _ws_close_code(url: str) -> int | None:
    async with connect(url) as ws, asyncio.timeout(5.0):
        await ws.wait_closed()
        return ws.close_code


def test_access_log_hides_query_string_with_token(tmp_path):
    port = _free_port()
    config = _write_config(tmp_path, port)
    proc = subprocess.Popen(
        [sys.executable, "-m", "whisperrig.cli", "--config", str(config), "serve"],
        stdout=subprocess.PIPE,
        stderr=subprocess.PIPE,
        text=True,
        env={**os.environ, "PYTHONUNBUFFERED": "1"},
    )
    try:
        _wait_health(proc, port)
        with urllib.request.urlopen(f"http://127.0.0.1:{port}/api/v1/health?token={HTTP_MARKER}", timeout=5):
            pass
        code = asyncio.run(_ws_close_code(f"ws://127.0.0.1:{port}/api/v1/ws?token={TOKEN_MARKER}"))
        assert code == 4401
    finally:
        proc.terminate()
        try:
            stdout, stderr = proc.communicate(timeout=10)
        except subprocess.TimeoutExpired:
            proc.kill()
            stdout, stderr = proc.communicate()
    logs = stdout + stderr
    assert TOKEN_MARKER not in logs
    assert HTTP_MARKER not in logs
    assert "WebSocket /api/v1/ws" in logs
    assert "GET /api/v1/health" in logs


def test_filter_strips_query_from_ws_and_http_record_args():
    flt = StripQueryStringFilter()
    ws_record = logging.LogRecord(
        "uvicorn.error",
        logging.INFO,
        __file__,
        0,
        '%s - "WebSocket %s" [accepted]',
        ("127.0.0.1:1", f"/api/v1/ws?token={TOKEN_MARKER}"),
        None,
    )
    assert flt.filter(ws_record) is True
    assert ws_record.args == ("127.0.0.1:1", "/api/v1/ws")
    assert ws_record.getMessage() == '127.0.0.1:1 - "WebSocket /api/v1/ws" [accepted]'

    http_record = logging.LogRecord(
        "uvicorn.access",
        logging.INFO,
        __file__,
        0,
        '%s - "%s %s HTTP/%s" %d',
        ("127.0.0.1:1", "GET", f"/api/v1/health?token={HTTP_MARKER}", "1.1", 200),
        None,
    )
    assert flt.filter(http_record) is True
    assert http_record.args == ("127.0.0.1:1", "GET", "/api/v1/health", "1.1", 200)
