from __future__ import annotations

from dataclasses import replace

import pytest
from fastapi.testclient import TestClient

from conftest import FAST_HASHER
from whisperrig.app import create_app
from whisperrig.config import settings_from_path


def _login_me(client: TestClient) -> dict:
    response = client.post(
        "/api/v1/auth/login",
        json={"username": "kate", "password": "correct-horse-battery", "client": "web"},
    )
    assert response.status_code == 200
    me = client.get("/api/v1/me")
    assert me.status_code == 200
    return me.json()


def test_me_returns_default_nav_labels(settings):
    app = create_app(settings, password_hasher=FAST_HASHER)
    app.state.auth.create_user("kate", "correct-horse-battery")
    with TestClient(app) as client:
        body = _login_me(client)
    assert body["labels"] == {"server": "Сервер", "pc": "ПК"}


def test_ui_labels_config_and_me(settings, tmp_path):
    config_path = tmp_path / "config.toml"
    config_path.write_text(
        '[ui]\nserver_label = "my-server"\npc_label = "my-pc"\n',
        encoding="utf-8",
    )
    configured = settings_from_path(config_path)
    assert configured.server_label == "my-server"
    assert configured.pc_label == "my-pc"
    app = create_app(
        replace(settings, server_label=configured.server_label, pc_label=configured.pc_label),
        password_hasher=FAST_HASHER,
    )
    app.state.auth.create_user("kate", "correct-horse-battery")
    with TestClient(app) as client:
        body = _login_me(client)
    assert body["labels"] == {"server": "my-server", "pc": "my-pc"}


def test_ui_labels_reject_empty(tmp_path):
    config_path = tmp_path / "config.toml"
    config_path.write_text('[ui]\nserver_label = "  "\n', encoding="utf-8")
    with pytest.raises(ValueError, match="server_label"):
        settings_from_path(config_path)
