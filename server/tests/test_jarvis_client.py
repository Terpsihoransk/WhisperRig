from __future__ import annotations

import json
import logging
import ssl
from pathlib import Path

import httpx
import pytest

from whisperrig.config import settings_from_path
from whisperrig.jarvis import DEFAULT_JARVIS_TOKEN_FILE, DEFAULT_JARVIS_URL, JarvisClient, JarvisError

SECRET = "jarvis-secret-token-value"


def _token_file(tmp_path: Path, token: str = SECRET, mode: int = 0o600) -> Path:
    path = tmp_path / "api_token"
    path.write_text(token, encoding="utf-8")
    path.chmod(mode)
    return path


def _client(handler, tmp_path: Path) -> JarvisClient:
    http = httpx.Client(transport=httpx.MockTransport(handler))
    return JarvisClient("http://127.0.0.1:8788", _token_file(tmp_path), http_client=http)


def test_status_reminders_alarm_settings_command_and_audit(tmp_path):
    seen: list[tuple[str, str, dict | None, dict | None, str]] = []

    def handler(request: httpx.Request) -> httpx.Response:
        body = json.loads(request.content) if request.content else None
        seen.append(
            (
                request.method,
                request.url.path,
                dict(request.url.params),
                body,
                request.headers["authorization"],
            )
        )
        path = request.url.path
        if path == "/api/v1/status":
            return httpx.Response(
                200,
                json={
                    "ok": True,
                    "service": {"name": "jarvis-voice", "pid": 123},
                    "activity": {"state": "idle"},
                    "alarm": {"enabled": True, "time": "05:50"},
                    "reminders": {"count": 0, "items": []},
                    "settings": {"opencode_enabled": True},
                },
            )
        if path == "/api/v1/reminders" and request.method == "GET":
            return httpx.Response(200, json={"ok": True, "items": [{"id": "r1"}]})
        if path == "/api/v1/reminders" and request.method == "POST":
            return httpx.Response(201, json={"ok": True, "item": {"id": "r2"}, "created": True})
        if path == "/api/v1/reminders/r2" and request.method == "PUT":
            return httpx.Response(200, json={"ok": True, "item": {"id": "r2"}, "updated": True})
        if path == "/api/v1/reminders/r2" and request.method == "DELETE":
            return httpx.Response(200, json={"ok": True, "id": "r2", "deleted": True})
        if path == "/api/v1/alarm" and request.method == "GET":
            return httpx.Response(200, json={"ok": True, "alarm": {"enabled": True}})
        if path == "/api/v1/alarm" and request.method == "PUT":
            return httpx.Response(200, json={"ok": True, "alarm": {"enabled": False}})
        if path == "/api/v1/alarm/test":
            return httpx.Response(202, json={"ok": True, "scheduled": True, "already_scheduled": False})
        if path == "/api/v1/settings":
            return httpx.Response(200, json={"ok": True, "settings": {"opencode_enabled": True}})
        if path == "/api/v1/settings/opencode":
            return httpx.Response(200, json={"ok": True, "settings": {"opencode_enabled": False}})
        if path == "/api/v1/command":
            return httpx.Response(
                200,
                json={
                    "ok": True,
                    "handled": True,
                    "answer": "Сейчас 01:07",
                    "person": "Катя",
                    "text": "который час",
                },
            )
        if path == "/api/v1/audit":
            return httpx.Response(200, json={"ok": True, "items": [{"source": "api"}]})
        raise AssertionError(f"Неожиданный запрос: {request.method} {request.url}")

    client = _client(handler, tmp_path)
    assert client.status()["service"]["pid"] == 123
    assert client.list_reminders()["items"][0]["id"] == "r1"
    assert (
        client.create_reminder({"kind": "reminder", "due": 1800000000.0, "text": "Тест"})["created"] is True
    )
    assert client.update_reminder("r2", {"text": "Новый"})["updated"] is True
    assert client.delete_reminder("r2")["deleted"] is True
    assert client.get_alarm()["alarm"]["enabled"] is True
    assert client.set_alarm(False)["alarm"]["enabled"] is False
    assert client.test_alarm()["scheduled"] is True
    assert client.get_settings()["settings"]["opencode_enabled"] is True
    assert client.set_opencode(False)["settings"]["opencode_enabled"] is False
    command = client.run_command("который час", "Катя")
    assert command["answer"] == "Сейчас 01:07"
    assert client.audit(25, "api")["items"][0]["source"] == "api"

    assert all(item[4] == f"Bearer {SECRET}" for item in seen)
    assert seen[2][:4] == (
        "POST",
        "/api/v1/reminders",
        {},
        {"kind": "reminder", "due": 1800000000.0, "text": "Тест"},
    )
    assert seen[3][:4] == ("PUT", "/api/v1/reminders/r2", {}, {"text": "Новый"})
    assert seen[6][:4] == ("PUT", "/api/v1/alarm", {}, {"enabled": False})
    assert seen[10][:4] == (
        "POST",
        "/api/v1/command",
        {},
        {"text": "который час", "person": "Катя"},
    )
    assert seen[11][:4] == ("GET", "/api/v1/audit", {"limit": "25", "kind": "api"}, None)


def test_social_posts_methods(tmp_path: Path):
    seen: list[tuple[str, str, dict | None]] = []

    def handler(request: httpx.Request) -> httpx.Response:
        body = json.loads(request.content) if request.content else None
        seen.append((request.method, request.url.path, body))
        assert request.headers["authorization"] == f"Bearer {SECRET}"
        if request.method == "GET" and request.url.path == "/api/v1/social/posts":
            return httpx.Response(200, json={"ok": True, "items": [{"id": "sp_1", "status": "pending"}]})
        if request.method == "POST" and request.url.path == "/api/v1/social/posts/sp_1/approve":
            return httpx.Response(200, json={"ok": True, "item": {"id": "sp_1", "status": "approved"}})
        if request.method == "POST" and request.url.path == "/api/v1/social/posts/sp_1/edit":
            return httpx.Response(
                202,
                json={"ok": True, "item": {"id": "sp_1", "status": "editing"}},
            )
        raise AssertionError(f"Неожиданный запрос: {request.method} {request.url}")

    client = _client(handler, tmp_path)
    assert client.list_social_posts()["items"][0]["id"] == "sp_1"
    assert client.approve_social_post("sp_1")["item"]["status"] == "approved"
    assert client.edit_social_post("sp_1", "Короче")["item"]["status"] == "editing"
    assert seen == [
        ("GET", "/api/v1/social/posts", None),
        ("POST", "/api/v1/social/posts/sp_1/approve", None),
        ("POST", "/api/v1/social/posts/sp_1/edit", {"instruction": "Короче"}),
    ]


def test_token_file_missing_empty_and_permissions(tmp_path: Path, caplog):
    caplog.set_level(logging.DEBUG)
    missing = tmp_path / "missing"
    client = JarvisClient("http://127.0.0.1:8788", missing)
    with pytest.raises(JarvisError) as exc_info:
        client.status()
    assert exc_info.value.code == "token_not_configured"

    empty = tmp_path / "empty"
    empty.write_text("  \n", encoding="utf-8")
    empty.chmod(0o600)
    with pytest.raises(JarvisError) as exc_info:
        JarvisClient("http://127.0.0.1:8788", empty).status()
    assert exc_info.value.code == "token_not_configured"

    wide = _token_file(tmp_path, mode=0o644)
    with pytest.raises(JarvisError) as exc_info:
        JarvisClient("http://127.0.0.1:8788", wide).status()
    assert exc_info.value.code == "token_permissions"
    assert SECRET not in str(exc_info.value)
    assert SECRET not in caplog.text


def test_api_error_mapping_and_no_token_leak(tmp_path: Path, caplog):
    def handler(request: httpx.Request) -> httpx.Response:
        return httpx.Response(
            401,
            json={"ok": False, "error": {"code": "unauthorized", "message": "Нужен токен"}},
        )

    caplog.set_level(logging.DEBUG)
    with pytest.raises(JarvisError) as exc_info:
        _client(handler, tmp_path).status()
    assert exc_info.value.code == "unauthorized"
    assert exc_info.value.status_code == 401
    assert exc_info.value.message == "Нужен токен"
    assert SECRET not in str(exc_info.value)
    assert SECRET not in caplog.text


def test_error_without_json_and_network_and_bad_response(tmp_path: Path, caplog):
    caplog.set_level(logging.DEBUG)

    def status_500(request: httpx.Request) -> httpx.Response:
        return httpx.Response(500, content=b"boom")

    with pytest.raises(JarvisError) as exc_info:
        _client(status_500, tmp_path).status()
    assert exc_info.value.code == "http_500"
    assert exc_info.value.status_code == 500

    def failing(request: httpx.Request) -> httpx.Response:
        raise httpx.ConnectError("нет связи", request=request)

    with pytest.raises(JarvisError) as exc_info:
        _client(failing, tmp_path).status()
    assert exc_info.value.code == "unavailable"

    def bad_json(request: httpx.Request) -> httpx.Response:
        return httpx.Response(200, content=b"not json")

    with pytest.raises(JarvisError) as exc_info:
        _client(bad_json, tmp_path).status()
    assert exc_info.value.code == "bad_response"

    def list_json(request: httpx.Request) -> httpx.Response:
        return httpx.Response(200, json=["not", "object"])

    with pytest.raises(JarvisError) as exc_info:
        _client(list_json, tmp_path).status()
    assert exc_info.value.code == "bad_response"
    assert SECRET not in caplog.text


def test_settings_parse_jarvis_section(tmp_path: Path):
    config = tmp_path / "config.toml"
    config.write_text('data_dir = "' + str(tmp_path / "data") + '"\n', encoding="utf-8")
    default = settings_from_path(config)
    assert default.jarvis_url == DEFAULT_JARVIS_URL
    assert default.jarvis_token_file == DEFAULT_JARVIS_TOKEN_FILE.expanduser()

    token_file = tmp_path / "custom-token"
    config.write_text(
        f'data_dir = "{tmp_path / "data"}"\n[jarvis]\nurl = "http://127.0.0.1:9999"\n'
        f'token_file = "{token_file}"\n',
        encoding="utf-8",
    )
    settings = settings_from_path(config)
    assert settings.jarvis_url == "http://127.0.0.1:9999"
    assert settings.jarvis_token_file == token_file

    config.write_text('[jarvis]\nurl = ""\n', encoding="utf-8")
    with pytest.raises(ValueError):
        settings_from_path(config)


def test_non_loopback_url_is_rejected(tmp_path: Path):
    for url in ("http://jarvis.test", "http://example.com:8788", "http://192.168.1.5:8788"):
        with pytest.raises(JarvisError) as exc_info:
            JarvisClient(url, _token_file(tmp_path))
        assert exc_info.value.code == "invalid_url"


def test_request_timeout_maps_to_timeout_error(tmp_path: Path, caplog):
    caplog.set_level(logging.DEBUG)

    def handler(request: httpx.Request) -> httpx.Response:
        raise httpx.ReadTimeout("slow", request=request)

    with pytest.raises(JarvisError) as exc_info:
        _client(handler, tmp_path).status()
    assert exc_info.value.code == "timeout"
    assert SECRET not in caplog.text


def test_default_http_clients_ignore_proxy_environment(tmp_path: Path, monkeypatch):
    captured: list[dict] = []

    class FakeClient:
        def __init__(self, *args, **kwargs):
            captured.append(kwargs)
            self.args = args

        def __enter__(self):
            return self

        def __exit__(self, *args):
            return False

        def request(self, method, url, **kwargs):
            return httpx.Response(200, json={"ok": True}, request=httpx.Request(method, url))

        def post(self, url, **kwargs):
            return httpx.Response(200, json={"ok": True}, request=httpx.Request("POST", url))

    monkeypatch.setattr(httpx, "Client", FakeClient)
    client = JarvisClient("http://127.0.0.1:8788", _token_file(tmp_path))
    assert client.status() == {"ok": True}
    assert client.voice(b"audio", "kate") == {"ok": True}
    assert len(captured) == 2
    assert all(item.get("trust_env") is False for item in captured)


def test_client_init_ssl_error_becomes_unavailable(tmp_path: Path, monkeypatch, caplog):
    caplog.set_level(logging.DEBUG)

    class BrokenClient:
        def __init__(self, *args, **kwargs):
            raise ssl.SSLError("bad certificate bundle")

    monkeypatch.setattr(httpx, "Client", BrokenClient)
    client = JarvisClient("http://127.0.0.1:8788", _token_file(tmp_path))
    with pytest.raises(JarvisError) as exc_info:
        client.status()
    assert exc_info.value.code == "unavailable"
    with pytest.raises(JarvisError) as exc_info:
        client.voice(b"audio", "kate")
    assert exc_info.value.code == "unavailable"
    assert SECRET not in caplog.text
