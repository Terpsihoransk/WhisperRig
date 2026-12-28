from __future__ import annotations

import json
from typing import Any

from fastapi.testclient import TestClient

from conftest import FAST_HASHER
from whisperrig.app import create_app
from whisperrig.control import ControlResult
from whisperrig.jarvis import JarvisError

JARVIS_UNIT = "jarvis-voice"


class FakeInspector:
    def __init__(self, *, active: bool = True, error: str | None = None) -> None:
        self.active = active
        self.error = error

    def services(self) -> dict[str, Any]:
        state = "active" if self.active else "inactive"
        return {
            "error": self.error,
            "items": [
                {
                    "unit": JARVIS_UNIT,
                    "label": "Джарвис",
                    "state": state,
                    "active": self.active,
                    "error": None,
                },
                {
                    "unit": "youtrack-dispatcher",
                    "label": "Диспетчер YouTrack",
                    "state": "active",
                    "active": True,
                    "error": None,
                },
            ],
        }


class FakeDashboard:
    def __init__(self, inspector: FakeInspector | None = None) -> None:
        self.inspector = inspector or FakeInspector()

    def snapshot(self) -> dict[str, Any]:
        return {
            "generated_at": "2026-12-27T00:00:00+00:00",
            "sections": {
                "jarvis": {
                    "status": "ok",
                    "summary": "Сервис: active · Напоминаний: 0 · Будильник: вкл · OpenCode: вкл",
                    "error": None,
                    "reminders_count": 0,
                    "alarm_enabled": True,
                    "opencode_enabled": True,
                }
            },
        }


class FakeControl:
    def __init__(self) -> None:
        self.service_calls: list[tuple[str, str]] = []
        self.service_result = ControlResult(True, "Сервис запущен: Джарвис")

    def service(self, action: str, unit: str) -> ControlResult:
        self.service_calls.append((action, unit))
        return self.service_result

    def logs(self, unit: str, lines: int) -> dict[str, Any]:
        return {"unit": unit, "lines": [], "error": None}


class FakeJarvis:
    def __init__(self) -> None:
        self.error: JarvisError | None = None
        self.calls: list[tuple[str, tuple, dict]] = []
        self.reminders: list[dict[str, Any]] = [
            {
                "id": "r1",
                "kind": "reminder",
                "due": 1800000000.0,
                "text": "Проверить бэкап",
                "person": "Катя",
                "label": "",
                "repeat_sec": 0,
                "repeat_label": "",
            }
        ]
        self.alarm = {"enabled": True, "time": "05:50", "last_fired_date": "2026-12-25"}
        self.settings = {
            "opencode_enabled": True,
            "weather_city": "Новосибирск",
            "weather_city_in": "Новосибирске",
            "weather_lat": 55.0302,
            "weather_lon": 82.9204,
        }
        self.audit_items = [
            {
                "source": "api",
                "ts": "2026-12-27T00:30:54",
                "actor": "control-api",
                "remote": "127.0.0.1",
                "method": "PUT",
                "path": "/api/v1/alarm",
                "status": 200,
                "action": "будильник выключен",
            }
        ]
        self.command_answer = "Сейчас 01:07"
        self.command_handled = True
        self.social_items: list[dict[str, Any]] = [
            {
                "id": "sp_1",
                "network": "vk",
                "title": "",
                "text": "Черновик из Джарвиса",
                "subreddit": "",
                "status": "pending",
                "status_label": "Ждёт одобрения",
                "scheduled_at": 1800003600.0,
                "created_at": 1800000000.0,
                "updated_at": 1800000000.0,
                "published_at": None,
                "url": None,
                "edit_instruction": "",
                "last_error": "",
            },
            {
                "id": "sp_2",
                "network": "reddit",
                "title": "Jarvis on a laptop server",
                "text": "Already published",
                "subreddit": "selfhosted",
                "status": "published",
                "status_label": "Опубликован",
                "scheduled_at": 1800000000.0,
                "created_at": 1799990000.0,
                "updated_at": 1800000100.0,
                "published_at": 1800000100.0,
                "url": "https://reddit.com/r/selfhosted/comments/abc/test/",
                "edit_instruction": "",
                "last_error": "",
            },
        ]
        self._next_id = 2

    def _maybe_error(self) -> None:
        if self.error is not None:
            raise self.error

    def status(self) -> dict[str, Any]:
        self._maybe_error()
        self.calls.append(("status", (), {}))
        return {
            "ok": True,
            "service": {"name": JARVIS_UNIT, "pid": 123, "uptime_sec": 10.0},
            "activity": {
                "state": "idle",
                "pending_action": None,
                "last_command_at": None,
                "last_answer": None,
            },
            "alarm": dict(self.alarm),
            "reminders": {"count": len(self.reminders), "items": [dict(item) for item in self.reminders]},
            "settings": dict(self.settings),
        }

    def list_reminders(self) -> dict[str, Any]:
        self._maybe_error()
        self.calls.append(("list_reminders", (), {}))
        return {"ok": True, "items": [dict(item) for item in self.reminders]}

    def create_reminder(self, fields: dict[str, Any]) -> dict[str, Any]:
        self._maybe_error()
        self.calls.append(("create_reminder", (), dict(fields)))
        item_id = fields.get("id")
        if item_id:
            existing = next((item for item in self.reminders if item["id"] == item_id), None)
            if existing is not None:
                same = all(existing.get(key) == value for key, value in fields.items())
                if same:
                    return {"ok": True, "item": dict(existing), "created": False}
                raise JarvisError("conflict", "Напоминание с таким id уже есть", 409)
        else:
            item_id = f"r{self._next_id}"
            self._next_id += 1
        item = {
            "id": item_id,
            "kind": fields.get("kind", "reminder"),
            "due": float(fields.get("due", 0)),
            "text": fields.get("text") or ("таймер" if fields.get("kind") == "timer" else "напоминание"),
            "person": fields.get("person", ""),
            "label": fields.get("label", ""),
            "repeat_sec": fields.get("repeat_sec", 0),
            "repeat_label": fields.get("repeat_label", ""),
        }
        self.reminders.append(item)
        return {"ok": True, "item": dict(item), "created": True}

    def update_reminder(self, reminder_id: str, fields: dict[str, Any]) -> dict[str, Any]:
        self._maybe_error()
        self.calls.append(("update_reminder", (reminder_id,), dict(fields)))
        item = next((entry for entry in self.reminders if entry["id"] == reminder_id), None)
        if item is None:
            raise JarvisError("not_found", "Напоминание не найдено", 404)
        item.update(fields)
        return {"ok": True, "item": dict(item), "updated": True}

    def delete_reminder(self, reminder_id: str) -> dict[str, Any]:
        self._maybe_error()
        self.calls.append(("delete_reminder", (reminder_id,), {}))
        before = len(self.reminders)
        self.reminders = [item for item in self.reminders if item["id"] != reminder_id]
        return {"ok": True, "id": reminder_id, "deleted": len(self.reminders) < before}

    def set_alarm(self, enabled: bool) -> dict[str, Any]:
        self._maybe_error()
        self.calls.append(("set_alarm", (enabled,), {}))
        self.alarm["enabled"] = enabled
        return {"ok": True, "alarm": dict(self.alarm)}

    def test_alarm(self) -> dict[str, Any]:
        self._maybe_error()
        self.calls.append(("test_alarm", (), {}))
        return {"ok": True, "scheduled": True, "already_scheduled": False}

    def set_opencode(self, enabled: bool) -> dict[str, Any]:
        self._maybe_error()
        self.calls.append(("set_opencode", (enabled,), {}))
        self.settings["opencode_enabled"] = enabled
        return {"ok": True, "settings": dict(self.settings)}

    def run_command(self, text: str, person: str) -> dict[str, Any]:
        self._maybe_error()
        self.calls.append(("run_command", (text, person), {}))
        payload: dict[str, Any] = {
            "ok": True,
            "handled": self.command_handled,
            "answer": self.command_answer if self.command_handled else None,
            "person": person,
            "text": text,
        }
        if not self.command_handled:
            payload["message"] = "Команда не распознана локально."
        return payload

    def audit(self, limit: int, kind: str) -> dict[str, Any]:
        self._maybe_error()
        self.calls.append(("audit", (limit, kind), {}))
        return {"ok": True, "items": [dict(item) for item in self.audit_items][:limit]}

    def list_social_posts(self) -> dict[str, Any]:
        self._maybe_error()
        self.calls.append(("list_social_posts", (), {}))
        return {"ok": True, "items": [dict(item) for item in self.social_items]}

    def approve_social_post(self, post_id: str) -> dict[str, Any]:
        self._maybe_error()
        self.calls.append(("approve_social_post", (post_id,), {}))
        item = next((entry for entry in self.social_items if entry["id"] == post_id), None)
        if item is None:
            raise JarvisError("not_found", "Пост не найден", 404)
        if item["status"] == "published":
            raise JarvisError("conflict", "Пост уже опубликован", 409)
        item["status"] = "approved"
        item["status_label"] = "Одобрен"
        return {"ok": True, "item": dict(item)}

    def edit_social_post(self, post_id: str, instruction: str) -> dict[str, Any]:
        self._maybe_error()
        self.calls.append(("edit_social_post", (post_id,), {"instruction": instruction}))
        item = next((entry for entry in self.social_items if entry["id"] == post_id), None)
        if item is None:
            raise JarvisError("not_found", "Пост не найден", 404)
        if item["status"] == "published":
            raise JarvisError("conflict", "Опубликованный пост нельзя редактировать", 409)
        item["status"] = "editing"
        item["status_label"] = "В очереди на редактирование"
        item["edit_instruction"] = instruction
        return {"ok": True, "item": dict(item)}


def _make_app(settings, *, active: bool = True):
    inspector = FakeInspector(active=active)
    jarvis = FakeJarvis()
    control = FakeControl()
    app = create_app(
        settings,
        password_hasher=FAST_HASHER,
        dashboard=FakeDashboard(inspector),
        control=control,
        jarvis=jarvis,
    )
    app.state.auth.create_user("kate", "correct-horse-battery")
    app.state.auth.create_user("stepan", "another-secret-password")
    return app, jarvis, control, inspector


def _web_login(
    client: TestClient, username: str = "kate", password: str = "correct-horse-battery"
) -> dict[str, str]:
    response = client.post(
        "/api/v1/auth/login",
        json={"username": username, "password": password, "client": "web"},
    )
    assert response.status_code == 200
    return {"X-CSRF-Token": response.json()["csrf_token"]}


def _bearer(
    client: TestClient, username: str = "kate", password: str = "correct-horse-battery"
) -> dict[str, str]:
    response = client.post(
        "/api/v1/auth/login",
        json={"username": username, "password": password, "client": "android"},
    )
    assert response.status_code == 200
    return {"Authorization": f"Bearer {response.json()['token']}"}


def test_jarvis_endpoints_require_auth(settings):
    app, _jarvis, _control, _inspector = _make_app(settings)
    with TestClient(app) as client:
        for method, path in [
            ("get", "/api/v1/jarvis/status"),
            ("get", "/api/v1/jarvis/reminders"),
            ("get", "/api/v1/jarvis/audit"),
            ("get", "/api/v1/jarvis/social"),
            ("post", "/api/v1/jarvis/social/sp_1/approve"),
            ("post", "/api/v1/jarvis/social/sp_1/edit"),
            ("post", "/api/v1/jarvis/reminders"),
            ("put", "/api/v1/jarvis/reminders/r1"),
            ("patch", "/api/v1/jarvis/reminders/r1"),
            ("delete", "/api/v1/jarvis/reminders/r1"),
            ("put", "/api/v1/jarvis/alarm"),
            ("post", "/api/v1/jarvis/alarm/test"),
            ("put", "/api/v1/jarvis/settings/opencode"),
            ("post", "/api/v1/jarvis/command"),
        ]:
            response = client.request(method, path, json={})
            assert response.status_code == 401, (method, path)
            assert response.json()["error"]["code"] == "unauthorized"


def test_status_active_stopped_and_api_error(settings):
    app, jarvis, _control, inspector = _make_app(settings)
    with TestClient(app) as client:
        _web_login(client)

        active = client.get("/api/v1/jarvis/status")
        assert active.status_code == 200
        body = active.json()
        assert body["service"]["unit"] == JARVIS_UNIT
        assert body["service"]["active"] is True
        assert body["available"] is True
        assert body["error"] is None
        assert body["jarvis"]["service"]["pid"] == 123
        assert body["jarvis"]["reminders"]["count"] == 1
        assert body["jarvis"]["alarm"]["enabled"] is True
        assert body["jarvis"]["settings"]["opencode_enabled"] is True
        assert jarvis.calls[-1][0] == "status"

        inspector.active = False
        calls_before = len(jarvis.calls)
        stopped = client.get("/api/v1/jarvis/status")
        assert stopped.status_code == 200
        stopped_body = stopped.json()
        assert stopped_body["service"]["active"] is False
        assert stopped_body["available"] is False
        assert stopped_body["jarvis"] is None
        assert stopped_body["error"] is None
        assert len(jarvis.calls) == calls_before

        inspector.active = True
        jarvis.error = JarvisError("unavailable", "Сервис Джарвиса недоступен")
        failed = client.get("/api/v1/jarvis/status")
        assert failed.status_code == 200
        failed_body = failed.json()
        assert failed_body["available"] is False
        assert failed_body["jarvis"] is None
        assert failed_body["error_code"] == "unavailable"
        assert failed_body["error"] == "Сервис Джарвиса недоступен"


def test_reminders_crud_and_csrf(settings):
    app, jarvis, _control, _inspector = _make_app(settings)
    with TestClient(app) as client:
        csrf = _web_login(client)

        without_csrf = client.post(
            "/api/v1/jarvis/reminders",
            json={"kind": "reminder", "due": 1800000100, "text": "Чай"},
        )
        assert without_csrf.status_code == 403
        assert without_csrf.json()["error"]["code"] == "csrf_failed"

        listing = client.get("/api/v1/jarvis/reminders")
        assert listing.status_code == 200
        assert [item["id"] for item in listing.json()["items"]] == ["r1"]

        created = client.post(
            "/api/v1/jarvis/reminders",
            json={
                "kind": "timer",
                "due": 1800000100,
                "text": "Чай",
                "person": "Катя",
                "repeat_sec": 0,
            },
            headers=csrf,
        )
        assert created.status_code == 201
        created_body = created.json()
        assert created_body["created"] is True
        assert created_body["item"]["id"] == "r2"
        assert jarvis.calls[-1] == (
            "create_reminder",
            (),
            {"kind": "timer", "due": 1800000100.0, "text": "Чай", "person": "Катя", "repeat_sec": 0},
        )

        idempotent = client.post(
            "/api/v1/jarvis/reminders",
            json={
                "id": "r1",
                "kind": "reminder",
                "due": 1800000000,
                "text": "Проверить бэкап",
                "person": "Катя",
                "repeat_sec": 0,
            },
            headers=csrf,
        )
        assert idempotent.status_code == 200
        assert idempotent.json()["created"] is False

        conflict = client.post(
            "/api/v1/jarvis/reminders",
            json={"id": "r1", "kind": "timer", "due": 1800000000, "text": "Другое"},
            headers=csrf,
        )
        assert conflict.status_code == 409
        assert conflict.json()["error"]["code"] == "jarvis_conflict"

        bad_due = client.post(
            "/api/v1/jarvis/reminders",
            json={"kind": "reminder", "due": 0, "text": "Ноль"},
            headers=csrf,
        )
        assert bad_due.status_code == 422
        bad_kind = client.post(
            "/api/v1/jarvis/reminders",
            json={"kind": "other", "due": 1800000000},
            headers=csrf,
        )
        assert bad_kind.status_code == 422

        updated = client.put(
            "/api/v1/jarvis/reminders/r1",
            json={"text": "Новый текст", "due": 1800000200},
            headers=csrf,
        )
        assert updated.status_code == 200
        assert updated.json()["item"]["text"] == "Новый текст"
        assert jarvis.calls[-1] == ("update_reminder", ("r1",), {"due": 1800000200.0, "text": "Новый текст"})

        patched = client.patch(
            "/api/v1/jarvis/reminders/r1",
            json={"repeat_sec": 60},
            headers=csrf,
        )
        assert patched.status_code == 200
        assert patched.json()["item"]["repeat_sec"] == 60

        empty_update = client.put("/api/v1/jarvis/reminders/r1", json={}, headers=csrf)
        assert empty_update.status_code == 422
        bad_id = client.put("/api/v1/jarvis/reminders/bad%20id", json={"text": "x"}, headers=csrf)
        assert bad_id.status_code == 404
        assert bad_id.json()["error"]["code"] == "jarvis_not_found"
        missing = client.put("/api/v1/jarvis/reminders/nope", json={"text": "x"}, headers=csrf)
        assert missing.status_code == 404
        assert missing.json()["error"]["code"] == "jarvis_not_found"

        deleted = client.delete("/api/v1/jarvis/reminders/r1", headers=csrf)
        assert deleted.status_code == 200
        assert deleted.json() == {"id": "r1", "deleted": True}
        repeated = client.delete("/api/v1/jarvis/reminders/r1", headers=csrf)
        assert repeated.status_code == 200
        assert repeated.json() == {"id": "r1", "deleted": False}

        events = [row["event"] for row in _audit_rows(app) if row["event"].startswith("jarvis_")]
        assert "jarvis_reminder_created" in events
        assert "jarvis_reminder_updated" in events
        assert "jarvis_reminder_deleted" in events


def test_alarm_opencode_command_and_audit(settings):
    app, jarvis, _control, _inspector = _make_app(settings)
    with TestClient(app) as client:
        csrf = _web_login(client)

        alarm = client.put("/api/v1/jarvis/alarm", json={"enabled": False}, headers=csrf)
        assert alarm.status_code == 200
        assert alarm.json()["alarm"]["enabled"] is False
        assert jarvis.calls[-1] == ("set_alarm", (False,), {})

        tested = client.post("/api/v1/jarvis/alarm/test", headers=csrf)
        assert tested.status_code == 202
        assert tested.json() == {"scheduled": True, "already_scheduled": False}

        opencode = client.put("/api/v1/jarvis/settings/opencode", json={"enabled": False}, headers=csrf)
        assert opencode.status_code == 200
        assert opencode.json()["settings"]["opencode_enabled"] is False

        command = client.post(
            "/api/v1/jarvis/command",
            json={"text": "  который час  "},
            headers=csrf,
        )
        assert command.status_code == 200
        assert command.json() == {
            "handled": True,
            "answer": "Сейчас 01:07",
            "person": "Катя",
            "text": "который час",
        }
        assert jarvis.calls[-1] == ("run_command", ("который час", "Катя"), {})

        explicit = client.post(
            "/api/v1/jarvis/command",
            json={"text": "который час", "person": "Стёпа"},
            headers=csrf,
        )
        assert explicit.status_code == 200
        assert explicit.json()["person"] == "Стёпа"
        assert jarvis.calls[-1] == ("run_command", ("который час", "Стёпа"), {})

        jarvis.command_handled = False
        unhandled = client.post("/api/v1/jarvis/command", json={"text": "непонятно"}, headers=csrf)
        assert unhandled.status_code == 200
        body = unhandled.json()
        assert body["handled"] is False
        assert body["answer"] is None
        assert body["message"] == "Команда не распознана локально."

        empty = client.post("/api/v1/jarvis/command", json={"text": "   "}, headers=csrf)
        assert empty.status_code == 422
        too_long = client.post("/api/v1/jarvis/command", json={"text": "x" * 2001}, headers=csrf)
        assert too_long.status_code == 422

        audit = client.get("/api/v1/jarvis/audit?limit=10&kind=api")
        assert audit.status_code == 200
        assert audit.json()["items"][0]["action"] == "будильник выключен"
        assert jarvis.calls[-1] == ("audit", (10, "api"), {})
        for query in ("limit=0", "limit=201", "kind=bad"):
            assert client.get(f"/api/v1/jarvis/audit?{query}").status_code == 422

        jarvis.calls.clear()
        _web_login(client, "stepan", "another-secret-password")
        stepan_command = client.post(
            "/api/v1/jarvis/command",
            json={"text": "который час"},
            headers={"X-CSRF-Token": client.cookies.get("whisperrig_csrf")},
        )
        assert stepan_command.status_code == 200
        assert stepan_command.json()["person"] == "Стёпа"
        assert jarvis.calls[-1] == ("run_command", ("который час", "Стёпа"), {})


def test_bearer_mutations_do_not_need_csrf(settings):
    app, _jarvis, _control, _inspector = _make_app(settings)
    with TestClient(app) as client:
        headers = _bearer(client)
        response = client.put("/api/v1/jarvis/alarm", json={"enabled": False}, headers=headers)
        assert response.status_code == 200
        tested = client.post("/api/v1/jarvis/alarm/test", headers=headers)
        assert tested.status_code == 202


def test_jarvis_error_mapping(settings):
    app, jarvis, _control, _inspector = _make_app(settings)
    with TestClient(app) as client:
        _web_login(client)
        cases = [
            ("unauthorized", 502, "jarvis_auth_failed"),
            ("token_not_configured", 503, "jarvis_not_configured"),
            ("token_permissions", 503, "jarvis_token_unavailable"),
            ("unavailable", 503, "jarvis_unavailable"),
            ("timeout", 504, "jarvis_timeout"),
            ("not_found", 404, "jarvis_not_found"),
            ("conflict", 409, "jarvis_conflict"),
            ("invalid_field", 400, "jarvis_bad_request"),
        ]
        for upstream_code, expected_status, expected_code in cases:
            jarvis.error = JarvisError(upstream_code, "Текст ошибки Джарвиса", 400)
            response = client.get("/api/v1/jarvis/reminders")
            assert response.status_code == expected_status, upstream_code
            body = response.json()
            assert body["error"]["code"] == expected_code
            assert body["error"]["message"] == "Текст ошибки Джарвиса"


def test_jarvis_unknown_upstream_errors_map_by_status(settings):
    app, jarvis, _control, _inspector = _make_app(settings)
    with TestClient(app) as client:
        _web_login(client)
        cases = [
            ("internal_error", 500, 502, "jarvis_upstream_error"),
            ("method_not_allowed", 405, 400, "jarvis_bad_request"),
            ("payload_too_large", 413, 413, "jarvis_payload_too_large"),
            ("forbidden", 403, 502, "jarvis_auth_failed"),
        ]
        for upstream_code, upstream_status, expected_status, expected_code in cases:
            jarvis.error = JarvisError(upstream_code, "Ошибка апстрима", upstream_status)
            response = client.get("/api/v1/jarvis/reminders")
            assert response.status_code == expected_status, upstream_code
            assert response.json()["error"]["code"] == expected_code


def test_jarvis_mutations_rejected_when_service_stopped(settings):
    app, jarvis, _control, _inspector = _make_app(settings, active=False)
    with TestClient(app) as client:
        csrf = _web_login(client)
        requests = [
            ("post", "/api/v1/jarvis/reminders", {"kind": "reminder", "due": 1800000100, "text": "Чай"}),
            ("put", "/api/v1/jarvis/reminders/r1", {"text": "Новый"}),
            ("patch", "/api/v1/jarvis/reminders/r1", {"repeat_sec": 60}),
            ("delete", "/api/v1/jarvis/reminders/r1", None),
            ("put", "/api/v1/jarvis/alarm", {"enabled": False}),
            ("post", "/api/v1/jarvis/alarm/test", None),
            ("put", "/api/v1/jarvis/settings/opencode", {"enabled": False}),
            ("post", "/api/v1/jarvis/command", {"text": "который час"}),
            ("post", "/api/v1/jarvis/social/sp_1/approve", None),
            ("post", "/api/v1/jarvis/social/sp_1/edit", {"instruction": "Короче"}),
        ]
        for method, path, payload in requests:
            response = client.request(method, path, json=payload, headers=csrf)
            assert response.status_code == 503, (method, path)
            assert response.json()["error"]["code"] == "jarvis_unavailable"
        assert jarvis.calls == []


def test_social_list_approve_and_edit(settings):
    app, jarvis, _control, _inspector = _make_app(settings)
    with TestClient(app) as client:
        csrf = _web_login(client)

        listing = client.get("/api/v1/jarvis/social")
        assert listing.status_code == 200
        items = listing.json()["items"]
        assert [item["id"] for item in items] == ["sp_1", "sp_2"]
        assert items[0]["status"] == "pending"
        assert jarvis.calls[-1] == ("list_social_posts", (), {})

        without_csrf = client.post("/api/v1/jarvis/social/sp_1/approve")
        assert without_csrf.status_code == 403
        assert without_csrf.json()["error"]["code"] == "csrf_failed"

        approved = client.post("/api/v1/jarvis/social/sp_1/approve", headers=csrf)
        assert approved.status_code == 200
        assert approved.json()["item"]["status"] == "approved"
        assert approved.json()["item"]["status_label"] == "Одобрен"
        assert jarvis.calls[-1] == ("approve_social_post", ("sp_1",), {})

        bad_id = client.post("/api/v1/jarvis/social/bad%20id/approve", headers=csrf)
        assert bad_id.status_code == 404
        assert bad_id.json()["error"]["code"] == "jarvis_not_found"
        missing = client.post("/api/v1/jarvis/social/nope/approve", headers=csrf)
        assert missing.status_code == 404
        published = client.post("/api/v1/jarvis/social/sp_2/approve", headers=csrf)
        assert published.status_code == 409
        assert published.json()["error"]["code"] == "jarvis_conflict"

        empty_instruction = client.post(
            "/api/v1/jarvis/social/sp_1/edit",
            json={"instruction": "   "},
            headers=csrf,
        )
        assert empty_instruction.status_code == 422
        too_long = client.post(
            "/api/v1/jarvis/social/sp_1/edit",
            json={"instruction": "x" * 1001},
            headers=csrf,
        )
        assert too_long.status_code == 422

        edited = client.post(
            "/api/v1/jarvis/social/sp_1/edit",
            json={"instruction": "  Добавь иронии  "},
            headers=csrf,
        )
        assert edited.status_code == 200
        assert edited.json()["item"]["status"] == "editing"
        assert edited.json()["item"]["status_label"] == "В очереди на редактирование"
        assert edited.json()["item"]["edit_instruction"] == "Добавь иронии"
        assert jarvis.calls[-1] == (
            "edit_social_post",
            ("sp_1",),
            {"instruction": "Добавь иронии"},
        )

        events = [row["event"] for row in _audit_rows(app) if row["event"].startswith("jarvis_social")]
        assert events == ["jarvis_social_approved", "jarvis_social_edited"]


def test_social_stopped_service_returns_unavailable(settings):
    app, jarvis, _control, _inspector = _make_app(settings, active=False)
    with TestClient(app) as client:
        csrf = _web_login(client)
        assert client.get("/api/v1/jarvis/social").status_code == 200
        for path, payload in [
            ("/api/v1/jarvis/social/sp_1/approve", None),
            ("/api/v1/jarvis/social/sp_1/edit", {"instruction": "Короче"}),
        ]:
            response = client.post(path, json=payload, headers=csrf)
            assert response.status_code == 503
            assert response.json()["error"]["code"] == "jarvis_unavailable"
        jarvis.calls.clear()
        listing = client.get("/api/v1/jarvis/social")
        assert listing.status_code == 200


def test_service_start_and_stop_through_action_registry(settings):
    app, _jarvis, control, inspector = _make_app(settings, active=False)
    with TestClient(app) as client:
        csrf = _web_login(client)

        status = client.get("/api/v1/jarvis/status")
        assert status.json()["service"]["active"] is False

        requested = client.post(
            "/api/v1/server/actions/request",
            json={"action": "service.start", "unit": JARVIS_UNIT},
            headers=csrf,
        )
        assert requested.status_code == 200
        confirmation = requested.json()
        assert confirmation["unit"] == JARVIS_UNIT
        control.service_result = ControlResult(True, "Сервис запущен: Джарвис")
        confirmed = client.post(
            "/api/v1/server/actions/confirm",
            json={"confirmation_id": confirmation["confirmation_id"]},
            headers=csrf,
        )
        assert confirmed.status_code == 200
        assert confirmed.json()["status"] == "ok"
        assert control.service_calls[-1] == ("start", JARVIS_UNIT)

        inspector.active = True
        assert client.get("/api/v1/jarvis/status").json()["service"]["active"] is True

        stop_request = client.post(
            "/api/v1/server/actions/request",
            json={"action": "service.stop", "unit": JARVIS_UNIT},
            headers=csrf,
        )
        stop_confirmation = stop_request.json()
        stop_confirmed = client.post(
            "/api/v1/server/actions/confirm",
            json={"confirmation_id": stop_confirmation["confirmation_id"]},
            headers=csrf,
        )
        assert stop_confirmed.status_code == 200
        assert control.service_calls[-1] == ("stop", JARVIS_UNIT)


def test_jarvis_config_and_token_not_in_responses(settings):
    app, _jarvis, _control, _inspector = _make_app(settings)
    with TestClient(app) as client:
        _web_login(client)
        for path in (
            "/api/v1/jarvis/status",
            "/api/v1/jarvis/reminders",
            "/api/v1/jarvis/audit",
            "/api/v1/jarvis/social",
        ):
            response = client.get(path)
            assert response.status_code == 200
            assert "token" not in response.text.lower()


def _audit_rows(app) -> list[dict[str, Any]]:
    with app.state.db.connect() as conn:
        rows = conn.execute("SELECT event, details FROM audit_log ORDER BY id").fetchall()
    return [{"event": row["event"], "details": json.loads(row["details"] or "{}")} for row in rows]
