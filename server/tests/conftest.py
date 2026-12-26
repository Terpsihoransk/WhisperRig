from __future__ import annotations

from pathlib import Path

import pytest
from argon2 import PasswordHasher
from fastapi.testclient import TestClient

from whisperrig.app import create_app
from whisperrig.config import Settings

FAST_HASHER = PasswordHasher(time_cost=1, memory_cost=8192, parallelism=1)


@pytest.fixture
def settings(tmp_path: Path) -> Settings:
    web_dir = tmp_path / "web"
    web_dir.mkdir()
    (web_dir / "index.html").write_text("<!doctype html><title>WhisperRig</title>", encoding="utf-8")
    assets = web_dir / "assets"
    assets.mkdir()
    (assets / "app.js").write_text("console.log('ok')", encoding="utf-8")
    data_dir = tmp_path / "data"
    return Settings(
        data_dir=data_dir,
        db_path=data_dir / "whisperrig.db",
        web_dir=web_dir,
        cookie_secure=False,
        login_max_attempts=3,
        login_window_seconds=60,
        login_lockout_seconds=120,
    )


@pytest.fixture
def app(settings: Settings):
    return create_app(settings, password_hasher=FAST_HASHER)


@pytest.fixture
def client(app):
    with TestClient(app) as test_client:
        yield test_client


@pytest.fixture
def create_user(app):
    auth = app.state.auth

    def _create(username: str = "alice", password: str = "correct-horse-battery") -> dict:
        return auth.create_user(username, password)

    return _create


def db_files_bytes(settings: Settings) -> bytes:
    chunks = []
    for suffix in ("", "-wal", "-shm"):
        path = Path(str(settings.db_path) + suffix)
        if path.exists():
            chunks.append(path.read_bytes())
    return b"".join(chunks)
