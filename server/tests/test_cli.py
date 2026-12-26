from __future__ import annotations

import os
import sqlite3
import subprocess
import sys
from pathlib import Path

from fastapi.testclient import TestClient

from conftest import FAST_HASHER, db_files_bytes
from whisperrig.app import create_app
from whisperrig.config import settings_from_path


def _write_config(tmp_path: Path) -> Path:
    config = tmp_path / "config.toml"
    data_dir = tmp_path / "cli-data"
    config.write_text(
        f'data_dir = "{data_dir}"\ncookie_secure = false\nlogin_max_attempts = 3\n',
        encoding="utf-8",
    )
    config.chmod(0o600)
    return config


def _run_cli(config: Path, *args: str, stdin: str | None = None) -> subprocess.CompletedProcess:
    return subprocess.run(
        [sys.executable, "-m", "whisperrig.cli", "--config", str(config), *args],
        input=stdin,
        capture_output=True,
        text=True,
        env={**os.environ, "PYTHONUNBUFFERED": "1"},
        check=False,
    )


def test_cli_create_user_login_and_reset_password(tmp_path):
    config = _write_config(tmp_path)
    old_password = "first-cli-password"
    new_password = "second-cli-password"

    created = _run_cli(config, "create-user", "alice", "--password-stdin", stdin=old_password + "\n")
    assert created.returncode == 0, created.stderr
    assert "alice" in created.stdout
    assert old_password not in created.stdout
    assert old_password not in created.stderr

    duplicate = _run_cli(config, "create-user", "alice", "--password-stdin", stdin="another-password\n")
    assert duplicate.returncode == 1

    invalid_username = _run_cli(
        config, "create-user", "Bad Name", "--password-stdin", stdin="another-password\n"
    )
    assert invalid_username.returncode == 1

    short_password = _run_cli(config, "create-user", "bob", "--password-stdin", stdin="short\n")
    assert short_password.returncode == 1

    settings = settings_from_path(config)
    app = create_app(settings, password_hasher=FAST_HASHER)
    with TestClient(app) as client:
        login = client.post(
            "/api/v1/auth/login",
            json={"username": "alice", "password": old_password, "client": "web"},
        )
        assert login.status_code == 200
        token_login = client.post(
            "/api/v1/auth/login",
            json={"username": "alice", "password": old_password, "client": "android"},
        )
        assert token_login.status_code == 200
        token = token_login.json()["token"]

        changed = _run_cli(config, "set-password", "alice", "--password-stdin", stdin=new_password + "\n")
        assert changed.returncode == 0, changed.stderr
        assert old_password not in changed.stdout + changed.stderr
        assert new_password not in changed.stdout + changed.stderr

        # Смена пароля отзывает все прежние сессии и токены.
        assert client.get("/api/v1/me").status_code == 401
        assert client.get("/api/v1/me", headers={"Authorization": f"Bearer {token}"}).status_code == 401
        old_login = client.post(
            "/api/v1/auth/login",
            json={"username": "alice", "password": old_password, "client": "web"},
        )
        assert old_login.status_code == 401
        new_login = client.post(
            "/api/v1/auth/login",
            json={"username": "alice", "password": new_password, "client": "web"},
        )
        assert new_login.status_code == 200

    missing = _run_cli(config, "set-password", "nobody", "--password-stdin", stdin="whatever-password\n")
    assert missing.returncode == 1

    with sqlite3.connect(settings.db_path) as conn:
        hashes = [row[0] for row in conn.execute("SELECT password_hash FROM users")]
        audit_events = {row[0] for row in conn.execute("SELECT event FROM audit_log")}
    assert len(hashes) == 1
    assert hashes[0].startswith("$argon2")
    assert {"user_created", "password_changed"} <= audit_events
    raw = db_files_bytes(settings)
    assert old_password.encode() not in raw
    assert new_password.encode() not in raw
    assert token.encode() not in raw
