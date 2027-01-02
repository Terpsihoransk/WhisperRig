from __future__ import annotations

import json
import os
from dataclasses import replace
from uuid import uuid4

import httpx
import pytest
from fastapi.testclient import TestClient

from conftest import FAST_HASHER
from whisperrig.app import create_app
from whisperrig.config import settings_from_path
from whisperrig.leads import LeadsClient, LeadsError, read_leads_token

LEAD_ID = str(uuid4())
NOTE_ID = str(uuid4())


def _detail(lead_id: str = LEAD_ID, **lead_overrides):
    return {
        "lead": {
            "id": lead_id,
            "short_id": lead_id[:8],
            "created_at": "2027-01-02T07:42:00+00:00",
            "updated_at": "2027-01-02T07:42:00+00:00",
            "status": "new",
            "revision": 1,
            "name": "Анна",
            "messenger": "telegram",
            "contact": "@anna",
            "business_area": "Стоматология",
            "request_text": "Нужен сайт",
            "source_url": "https://studio.chernyshova.tech/",
            "utm_source": "yandex",
            "utm_medium": "cpc",
            "utm_campaign": "sites",
            "utm_content": "",
            "utm_term": "",
            "consent_at": "2027-01-02T07:42:00+00:00",
            "consent_version": "2027-01-02",
            "anonymized_at": None,
            "anonymized": False,
            "notes_count": 0,
            "telegram": {"linked": True, "sync_failed": False},
            **lead_overrides,
        },
        "notes": [],
        "history": [],
        "telegram_synced": True,
        "telegram_error": None,
    }


class FakeLeads:
    def __init__(self) -> None:
        self.calls: list[tuple[str, tuple, dict]] = []
        self.error: LeadsError | None = None
        self.closed = False

    def _maybe_error(self) -> None:
        if self.error is not None:
            raise self.error

    def close(self) -> None:
        self.closed = True

    def list_leads(self, params):
        self.calls.append(("list_leads", (), params))
        self._maybe_error()
        return {
            "items": [_detail()["lead"]],
            "next_cursor": "next",
            "counts": {
                "new": 1,
                "contacted": 0,
                "in_progress": 0,
                "support": 0,
                "done": 0,
                "closed": 0,
            },
        }

    def board(self, params):
        self.calls.append(("board", (), params))
        self._maybe_error()
        columns = {
            status: {"items": [], "next_cursor": None}
            for status in ("new", "contacted", "in_progress", "support", "done", "closed")
        }
        return {"columns": columns, "counts": {status: 0 for status in columns}}

    def get_lead(self, lead_id):
        self.calls.append(("get_lead", (lead_id,), {}))
        self._maybe_error()
        return _detail(lead_id)

    def update_lead(self, lead_id, payload):
        self.calls.append(("update_lead", (lead_id,), payload))
        self._maybe_error()
        lead = _detail(lead_id)["lead"]
        lead.update({k: v for k, v in payload.items() if k != "revision"})
        lead["revision"] += 1
        return {
            **_detail(lead_id),
            "lead": lead,
            "telegram_synced": False,
            "telegram_error": "Не удалось обновить карточку в Telegram",
            "changed_fields": sorted(k for k in payload if k != "revision"),
        }

    def add_note(self, lead_id, payload):
        self.calls.append(("add_note", (lead_id,), payload))
        self._maybe_error()
        detail = _detail(lead_id)
        return {**detail, "note": {"id": NOTE_ID, "text": payload["text"], "revision": 1}}

    def update_note(self, lead_id, note_id, payload):
        self.calls.append(("update_note", (lead_id, note_id), payload))
        self._maybe_error()
        return {
            **_detail(lead_id),
            "note": {"id": note_id, "text": payload["text"], "revision": payload["revision"] + 1},
        }

    def delete_note(self, lead_id, note_id, revision):
        self.calls.append(("delete_note", (lead_id, note_id), {"revision": revision}))
        self._maybe_error()
        return {**_detail(lead_id), "deleted_note_id": note_id}

    def delete_lead(self, lead_id):
        self.calls.append(("delete_lead", (lead_id,), {}))
        self._maybe_error()
        return {
            "deleted": True,
            "id": lead_id,
            "telegram_synced": False,
            "telegram_error": "Не удалось обновить карточку в Telegram",
        }

    def telegram_sync(self, lead_id):
        self.calls.append(("telegram_sync", (lead_id,), {}))
        self._maybe_error()
        return _detail(lead_id)


@pytest.fixture
def fake_leads() -> FakeLeads:
    return FakeLeads()


@pytest.fixture
def leads_settings(settings):
    return replace(settings, leads_enabled=True, leads_owner="kate")


@pytest.fixture
def leads_app(leads_settings, fake_leads):
    return create_app(leads_settings, password_hasher=FAST_HASHER, leads=fake_leads)


@pytest.fixture
def leads_client(leads_app):
    with TestClient(leads_app) as test_client:
        yield test_client


def _login_web(client: TestClient, username: str = "kate") -> str:
    response = client.post(
        "/api/v1/auth/login",
        json={"username": username, "password": "correct-horse-battery", "client": "web"},
    )
    assert response.status_code == 200
    return response.json()["csrf_token"]


def _login_android(client: TestClient, username: str = "kate") -> str:
    response = client.post(
        "/api/v1/auth/login",
        json={"username": username, "password": "correct-horse-battery", "client": "android"},
    )
    assert response.status_code == 200
    return response.json()["token"]


def test_me_features_depend_on_owner_and_flag(leads_app, leads_client):
    leads_app.state.auth.create_user("kate", "correct-horse-battery")
    leads_app.state.auth.create_user("stepan", "correct-horse-battery")
    csrf = _login_web(leads_client, "kate")
    body = leads_client.get("/api/v1/me").json()
    assert body["features"]["leads"] is True
    assert leads_client.post("/api/v1/auth/logout", headers={"X-CSRF-Token": csrf}).status_code == 204
    _login_web(leads_client, "stepan")
    body = leads_client.get("/api/v1/me").json()
    assert body["features"]["leads"] is False


def test_stepan_gets_403_on_every_leads_endpoint(leads_app, leads_client, fake_leads):
    leads_app.state.auth.create_user("stepan", "correct-horse-battery")
    _login_web(leads_client, "stepan")
    requests = [
        ("get", "/api/v1/leads", None),
        ("get", "/api/v1/leads/board", None),
        ("get", f"/api/v1/leads/{LEAD_ID}", None),
        ("patch", f"/api/v1/leads/{LEAD_ID}", {"revision": 1, "name": "X"}),
        ("post", f"/api/v1/leads/{LEAD_ID}/notes", {"text": "x"}),
        ("patch", f"/api/v1/leads/{LEAD_ID}/notes/{NOTE_ID}", {"revision": 1, "text": "x"}),
        ("delete", f"/api/v1/leads/{LEAD_ID}/notes/{NOTE_ID}?revision=1", None),
        ("delete", f"/api/v1/leads/{LEAD_ID}", None),
        ("post", f"/api/v1/leads/{LEAD_ID}/telegram-sync", None),
    ]
    for method, path, body in requests:
        fn = getattr(leads_client, method)
        response = fn(path, json=body) if body is not None else fn(path)
        assert response.status_code == 403, path
        assert response.json()["error"]["code"] == "forbidden"
    assert fake_leads.calls == []


def test_disabled_leads_gives_503_for_owner_and_false_feature(settings, fake_leads):
    app = create_app(replace(settings, leads_enabled=False), password_hasher=FAST_HASHER, leads=fake_leads)
    app.state.auth.create_user("kate", "correct-horse-battery")
    with TestClient(app) as client:
        _login_web(client, "kate")
        assert client.get("/api/v1/me").json()["features"]["leads"] is False
        response = client.get("/api/v1/leads")
        assert response.status_code == 503
        assert response.json()["error"]["code"] == "leads_unavailable"
        assert fake_leads.calls == []


def test_cookie_mutations_require_csrf_and_bearer_does_not(leads_app, leads_client, fake_leads):
    leads_app.state.auth.create_user("kate", "correct-horse-battery")
    csrf = _login_web(leads_client, "kate")
    payload = {"revision": 1, "name": "Анна"}
    response = leads_client.patch(f"/api/v1/leads/{LEAD_ID}", json=payload)
    assert response.status_code == 403
    assert response.json()["error"]["code"] == "csrf_failed"
    response = leads_client.patch(f"/api/v1/leads/{LEAD_ID}", json=payload, headers={"X-CSRF-Token": csrf})
    assert response.status_code == 200
    assert response.json()["telegram_synced"] is False
    assert fake_leads.calls[-1][0] == "update_lead"

    leads_client.cookies.clear()
    token = _login_android(leads_client, "kate")
    response = leads_client.patch(
        f"/api/v1/leads/{LEAD_ID}",
        json=payload,
        headers={"Authorization": f"Bearer {token}"},
    )
    assert response.status_code == 200


def test_leads_responses_have_no_store(leads_app, leads_client):
    leads_app.state.auth.create_user("kate", "correct-horse-battery")
    csrf = _login_web(leads_client, "kate")
    for path in (
        "/api/v1/leads",
        "/api/v1/leads/board",
        f"/api/v1/leads/{LEAD_ID}",
        "/api/v1/leads?q=ab",
    ):
        response = leads_client.get(path)
        assert response.headers.get("Cache-Control") == "no-store", path
    response = leads_client.patch(f"/api/v1/leads/{LEAD_ID}", json={"revision": 1, "name": "Анна"})
    assert response.status_code == 403
    assert response.headers.get("Cache-Control") == "no-store"
    response = leads_client.patch(
        f"/api/v1/leads/{LEAD_ID}",
        json={"revision": 1, "name": "Анна"},
        headers={"X-CSRF-Token": csrf},
    )
    assert response.headers.get("Cache-Control") == "no-store"


def test_list_and_board_pass_filters_and_validate_query(leads_app, leads_client, fake_leads):
    leads_app.state.auth.create_user("kate", "correct-horse-battery")
    _login_web(leads_client, "kate")
    response = leads_client.get(
        "/api/v1/leads?status=new&q=Анн&match=prefix&limit=50&from=2027-01-01&to=2027-01-31"
    )
    assert response.status_code == 200
    assert fake_leads.calls[-1][2] == {
        "status": "new",
        "q": "Анн",
        "match": "prefix",
        "limit": 50,
        "from": "2027-01-01",
        "to": "2027-01-31",
    }
    response = leads_client.get("/api/v1/leads?q=ab")
    assert response.status_code == 422
    response = leads_client.get("/api/v1/leads?status=unknown")
    assert response.status_code == 422
    response = leads_client.get("/api/v1/leads?limit=51")
    assert response.status_code == 422
    response = leads_client.get("/api/v1/leads/not-a-uuid")
    assert response.status_code == 404
    response = leads_client.get("/api/v1/leads/board?q=abc&match=contains")
    assert response.status_code == 200
    assert fake_leads.calls[-1] == ("board", (), {"match": "contains", "q": "abc"})


def test_conflict_returns_fresh_data_and_audit_without_values(leads_app, leads_client, fake_leads):
    leads_app.state.auth.create_user("kate", "correct-horse-battery")
    csrf = _login_web(leads_client, "kate")
    fresh = _detail(LEAD_ID, revision=4, name="Свежая")
    fake_leads.error = LeadsError(
        "conflict",
        "Заявка изменилась",
        status_code=409,
        payload={"error": {"code": "conflict", "message": "Заявка изменилась"}, **fresh},
    )
    response = leads_client.patch(
        f"/api/v1/leads/{LEAD_ID}",
        json={"revision": 1, "name": "СекретноеЗначение"},
        headers={"X-CSRF-Token": csrf},
    )
    assert response.status_code == 409
    body = response.json()
    assert body["error"]["code"] == "conflict"
    assert body["lead"]["revision"] == 4
    assert body["lead"]["name"] == "Свежая"
    with leads_app.state.db.connect() as conn:
        rows = conn.execute("SELECT event, details FROM audit_log WHERE event = 'lead_updated'").fetchall()
    assert rows
    details = json.loads(rows[-1]["details"])
    assert details["result"] == "conflict"
    assert details["lead_id"] == LEAD_ID
    assert details["changed_fields"] == ["name"]
    assert "СекретноеЗначение" not in rows[-1]["details"]
    assert "Свежая" not in rows[-1]["details"]


def test_mutations_go_through_proxy_and_audit(leads_app, leads_client, fake_leads):
    leads_app.state.auth.create_user("kate", "correct-horse-battery")
    csrf = _login_web(leads_client, "kate")
    headers = {"X-CSRF-Token": csrf}
    response = leads_client.post(
        f"/api/v1/leads/{LEAD_ID}/notes", json={"text": "Новая заметка"}, headers=headers
    )
    assert response.status_code == 201
    assert fake_leads.calls[-1][2] == {"text": "Новая заметка"}
    response = leads_client.patch(
        f"/api/v1/leads/{LEAD_ID}/notes/{NOTE_ID}",
        json={"revision": 2, "text": "Правка"},
        headers=headers,
    )
    assert response.status_code == 200
    assert fake_leads.calls[-1] == (
        "update_note",
        (LEAD_ID, NOTE_ID),
        {"revision": 2, "text": "Правка"},
    )
    response = leads_client.delete(f"/api/v1/leads/{LEAD_ID}/notes/{NOTE_ID}?revision=3", headers=headers)
    assert response.status_code == 200
    assert fake_leads.calls[-1][2] == {"revision": 3}
    response = leads_client.post(f"/api/v1/leads/{LEAD_ID}/telegram-sync", headers=headers)
    assert response.status_code == 200
    response = leads_client.delete(f"/api/v1/leads/{LEAD_ID}", headers=headers)
    assert response.status_code == 200
    assert response.json()["deleted"] is True and response.json()["telegram_synced"] is False
    with leads_app.state.db.connect() as conn:
        events = [
            row["event"]
            for row in conn.execute(
                "SELECT event FROM audit_log WHERE event LIKE 'lead_%' ORDER BY id"
            ).fetchall()
        ]
    assert events == [
        "lead_note_added",
        "lead_note_edited",
        "lead_note_deleted",
        "lead_telegram_synced",
        "lead_deleted",
    ]


def test_unavailable_admin_returns_503_and_is_audited(leads_app, leads_client, fake_leads):
    leads_app.state.auth.create_user("kate", "correct-horse-battery")
    csrf = _login_web(leads_client, "kate")
    fake_leads.error = LeadsError("unavailable", "Сервис заявок недоступен")
    response = leads_client.get("/api/v1/leads")
    assert response.status_code == 503
    assert response.json()["error"]["code"] == "leads_unavailable"
    response = leads_client.delete(f"/api/v1/leads/{LEAD_ID}", headers={"X-CSRF-Token": csrf})
    assert response.status_code == 503
    with leads_app.state.db.connect() as conn:
        row = conn.execute(
            "SELECT details FROM audit_log WHERE event = 'lead_deleted' ORDER BY id DESC LIMIT 1"
        ).fetchone()
    details = json.loads(row["details"])
    assert details["result"] == "unavailable" and details["lead_id"] == LEAD_ID


def test_token_file_permissions(tmp_path):
    token_file = tmp_path / "leads_token"
    token_file.write_text("secret-token", encoding="utf-8")
    os.chmod(token_file, 0o644)
    with pytest.raises(LeadsError) as exc:
        read_leads_token(token_file)
    assert exc.value.code == "token_permissions"
    os.chmod(token_file, 0o600)
    assert read_leads_token(token_file) == "secret-token"


def test_config_leads_section_and_loopback_validation(tmp_path):
    token_file = tmp_path / "token"
    config = tmp_path / "config.toml"
    config.write_text(
        f"""
[leads]
enabled = true
url = "http://127.0.0.1:18084"
token_file = "{token_file}"
owner = "kate"
""",
        encoding="utf-8",
    )
    loaded = settings_from_path(config)
    assert loaded.leads_enabled is True
    assert loaded.leads_url == "http://127.0.0.1:18084"
    assert loaded.leads_token_file == token_file
    assert loaded.leads_owner == "kate"
    bad = tmp_path / "bad.toml"
    bad.write_text(
        """
[leads]
enabled = true
url = "http://192.168.1.10:18084"
""",
        encoding="utf-8",
    )
    with pytest.raises(ValueError):
        settings_from_path(bad)
    bad_bool = tmp_path / "bad_bool.toml"
    bad_bool.write_text(
        """
[leads]
enabled = "yes"
""",
        encoding="utf-8",
    )
    with pytest.raises(ValueError):
        settings_from_path(bad_bool)


def test_leads_client_http_contract_and_error_payload(tmp_path):
    token_file = tmp_path / "token"
    token_file.write_text("secret", encoding="utf-8")
    os.chmod(token_file, 0o600)
    seen: list[tuple[str, str, dict]] = []

    def handler(request: httpx.Request) -> httpx.Response:
        seen.append((request.method, request.url.path, dict(request.url.params)))
        assert request.headers["Authorization"] == "Bearer secret"
        if request.method == "GET" and request.url.path == "/api/v1/leads":
            return httpx.Response(200, json={"items": [], "next_cursor": None, "counts": {}})
        if request.method == "PATCH":
            body = json.loads(request.content.decode())
            assert body["revision"] == 1
            return httpx.Response(
                409,
                json={
                    "error": {"code": "conflict", "message": "Заявка изменилась"},
                    "lead": {"id": "l1", "revision": 2},
                },
            )
        return httpx.Response(404, json={"error": {"code": "lead_not_found", "message": "x"}})

    transport = httpx.MockTransport(handler)
    http = httpx.Client(transport=transport, trust_env=False)
    client = LeadsClient("http://127.0.0.1:18084", token_file, http_client=http)
    assert client.list_leads({"q": "тест"})["items"] == []
    with pytest.raises(LeadsError) as exc:
        client.update_lead("l1", {"revision": 1, "name": "X"})
    assert exc.value.status_code == 409
    assert exc.value.payload["lead"]["revision"] == 2
    with pytest.raises(LeadsError) as exc2:
        client.get_lead("l1")
    assert exc2.value.code == "lead_not_found"
    with pytest.raises(LeadsError):
        LeadsClient("http://192.168.1.2:18084", token_file)


def test_public_app_closes_leads_client_on_shutdown(leads_settings, fake_leads):
    app = create_app(leads_settings, password_hasher=FAST_HASHER, leads=fake_leads)
    with TestClient(app):
        pass
    assert fake_leads.closed is True
