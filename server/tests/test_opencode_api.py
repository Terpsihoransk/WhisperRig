from __future__ import annotations

import base64
from dataclasses import replace
from pathlib import Path

import pytest
from fastapi.testclient import TestClient

from conftest import FAST_HASHER
from whisperrig import app as app_module
from whisperrig.app import create_app
from whisperrig.config import OpenCodeInstance, OpenCodeUsageAccount, settings_from_path
from whisperrig.opencode import RELAY_EVENT_TYPES, OpenCodeError


class FakeOpenCode:
    def __init__(
        self,
        *,
        port: int,
        projects: list[dict] | None = None,
        sessions: list[dict] | None = None,
        messages: dict[str, list[dict]] | None = None,
        agents: list[dict] | None = None,
        models: list[dict] | None = None,
        events: list[dict] | None = None,
        permissions: dict[str, list[dict]] | None = None,
    ) -> None:
        self.port = port
        self.projects = projects or []
        self.sessions = list(sessions or [])
        self.messages = messages or {}
        self.agents = agents or []
        self.models = models or []
        self.events = events or []
        self.permissions = permissions or {}
        self.error: OpenCodeError | None = None
        self.stream_error: OpenCodeError | None = None
        self.calls: list[tuple[str, tuple, dict]] = []

    def _maybe_error(self) -> None:
        if self.error is not None:
            raise self.error

    def _session(self, session_id: str) -> dict:
        for session in self.sessions:
            if session["id"] == session_id:
                return session
        raise OpenCodeError("not_found", "Сессия не найдена в OpenCode")

    def list_projects(self):
        self._maybe_error()
        self.calls.append(("list_projects", (), {}))
        return [dict(project) for project in self.projects]

    def list_sessions(self, project_id=None):
        self._maybe_error()
        self.calls.append(("list_sessions", (project_id,), {}))
        return [dict(session) for session in self.sessions if project_id in (None, session["project_id"])]

    def get_session(self, session_id: str):
        self._maybe_error()
        self.calls.append(("get_session", (session_id,), {}))
        return dict(self._session(session_id))

    def get_messages(self, session_id: str):
        self._maybe_error()
        self.calls.append(("get_messages", (session_id,), {}))
        self._session(session_id)
        return [dict(message) for message in self.messages.get(session_id, [])]

    def create_session(self, project_id: str, *, agent=None, model=None):
        self._maybe_error()
        self.calls.append(("create_session", (project_id,), {"agent": agent, "model": model}))
        project = next((item for item in self.projects if item["id"] == project_id), None)
        if project is None:
            raise OpenCodeError("not_found", "Проект не найден в OpenCode")
        session = {
            "id": "ses_new",
            "project_id": project_id,
            "title": "",
            "agent": agent,
            "model": model,
            "created": 100,
            "updated": 100,
            "busy": False,
            "outcome": None,
        }
        self.sessions.insert(0, session)
        return dict(session)

    def send_prompt(self, session_id: str, text: str, attachments=None):
        self._maybe_error()
        kwargs = {"attachments": attachments} if attachments else {}
        self.calls.append(("send_prompt", (session_id, text), kwargs))
        self._session(session_id)

    def list_permissions(self, session_id: str):
        self._maybe_error()
        self.calls.append(("list_permissions", (session_id,), {}))
        self._session(session_id)
        return [dict(item) for item in self.permissions.get(session_id, [])]

    def reply_permission(self, session_id: str, request_id: str, decision: str):
        self._maybe_error()
        self.calls.append(("reply_permission", (session_id, request_id, decision), {}))
        self._session(session_id)
        pending = self.permissions.get(session_id, [])
        if not any(item["id"] == request_id for item in pending):
            raise OpenCodeError("not_found", "Запрос разрешения не найден или уже обработан")
        self.permissions[session_id] = [item for item in pending if item["id"] != request_id]

    def interrupt_session(self, session_id: str) -> bool:
        self._maybe_error()
        self.calls.append(("interrupt_session", (session_id,), {}))
        self._session(session_id)
        return True

    def set_agent(self, session_id: str, agent: str):
        self._maybe_error()
        self.calls.append(("set_agent", (session_id, agent), {}))
        self._session(session_id)

    def set_model(self, session_id: str, model: dict):
        self._maybe_error()
        self.calls.append(("set_model", (session_id, model), {}))
        self._session(session_id)

    def list_agents(self):
        self._maybe_error()
        self.calls.append(("list_agents", (), {}))
        return list(self.agents)

    def list_models(self):
        self._maybe_error()
        self.calls.append(("list_models", (), {}))
        return list(self.models)

    def stream_events(self, types=None):
        self.calls.append(("stream_events", (types,), {}))
        if self.stream_error is not None:
            raise self.stream_error
        for event in self.events:
            if event["type"] == "heartbeat" or types is None or event["type"] in types:
                yield event


def _fake_kate() -> FakeOpenCode:
    return FakeOpenCode(
        port=49374,
        projects=[{"id": "p_kate", "name": "WhisperRig", "canonical": "/home/user/work/WhisperRig"}],
        sessions=[
            {
                "id": "ses_kate",
                "project_id": "p_kate",
                "title": "Сессия Кати",
                "agent": "kate-developer",
                "model": {"id": "m1", "provider_id": "prov"},
                "created": 100,
                "updated": 200,
                "busy": True,
                "outcome": None,
            }
        ],
        messages={
            "ses_kate": [
                {"id": "msg_1", "role": "user", "text": "Привет", "created": 100},
                {
                    "id": "msg_2",
                    "role": "assistant",
                    "text": "Ответ",
                    "created": 150,
                    "agent": "kate-developer",
                    "model": "m1",
                    "finish": "stop",
                    "tools": [],
                },
            ]
        },
        agents=[{"id": "kate-developer", "name": "kate-developer", "mode": "all", "description": ""}],
        models=[{"id": "m1", "provider_id": "prov", "name": "Модель 1"}],
        events=[
            {
                "type": "session.text.delta",
                "data": {
                    "sessionID": "ses_kate",
                    "assistantMessageID": "msg_3",
                    "ordinal": 0,
                    "delta": "ок",
                },
            },
            {"type": "heartbeat"},
            {"type": "session.tool.called", "data": {"sessionID": "ses_kate"}},
            {"type": "session.execution.succeeded", "data": {"sessionID": "ses_kate"}},
        ],
    )


def _fake_stepan() -> FakeOpenCode:
    return FakeOpenCode(
        port=49375,
        projects=[{"id": "p_stepan", "name": "Jarvis", "canonical": "/home/user/work/Jarvis"}],
        sessions=[
            {
                "id": "ses_stepan",
                "project_id": "p_stepan",
                "title": "Сессия Стёпы",
                "agent": "stepan-developer",
                "model": None,
                "created": 100,
                "updated": 200,
                "busy": False,
                "outcome": "succeeded",
            }
        ],
        messages={"ses_stepan": [{"id": "msg_s", "role": "user", "text": "секрет", "created": 1}]},
    )


def _app(settings, clients: dict[str, FakeOpenCode]):
    factory_calls: list[str] = []

    def factory(username: str) -> FakeOpenCode:
        factory_calls.append(username)
        return clients[username]

    app = create_app(settings, password_hasher=FAST_HASHER, opencode_factory=factory)
    app.state.auth.create_user("kate", "correct-horse-battery")
    app.state.auth.create_user("stepan", "another-secret-password")
    app.state.factory_calls = factory_calls
    return app


def _login(client: TestClient, username: str = "kate", password: str = "correct-horse-battery") -> str:
    response = client.post(
        "/api/v1/auth/login",
        json={"username": username, "password": password, "client": "web"},
    )
    assert response.status_code == 200
    return response.json()["csrf_token"]


def test_opencode_endpoints_require_auth(settings, client):
    for method, path in [
        ("get", "/api/v1/opencode/projects"),
        ("get", "/api/v1/opencode/sessions"),
        ("get", "/api/v1/opencode/sessions/ses_kate"),
        ("get", "/api/v1/opencode/sessions/ses_kate/messages"),
        ("get", "/api/v1/opencode/agents"),
        ("get", "/api/v1/opencode/models"),
        ("get", "/api/v1/opencode/events"),
        ("get", "/api/v1/opencode/sessions/ses_kate/permissions"),
        ("post", "/api/v1/opencode/sessions"),
        ("post", "/api/v1/opencode/sessions/ses_kate/prompt"),
        ("post", "/api/v1/opencode/sessions/ses_kate/interrupt"),
        ("post", "/api/v1/opencode/sessions/ses_kate/settings"),
        ("post", "/api/v1/opencode/sessions/ses_kate/permissions/per_1/reply"),
    ]:
        response = client.request(method, path, json={})
        assert response.status_code == 401
        assert response.json()["error"]["code"] == "unauthorized"


def test_users_see_only_their_own_instance(settings):
    app = _app(settings, {"kate": _fake_kate(), "stepan": _fake_stepan()})
    with TestClient(app) as kate_client, TestClient(app) as stepan_client:
        _login(kate_client)
        _login(stepan_client, "stepan", "another-secret-password")

        kate_projects = kate_client.get("/api/v1/opencode/projects")
        assert kate_projects.status_code == 200
        assert kate_projects.json() == {
            "username": "kate",
            "port": 49374,
            "projects": [{"id": "p_kate", "name": "WhisperRig", "canonical": "/home/user/work/WhisperRig"}],
        }
        stepan_projects = stepan_client.get("/api/v1/opencode/projects")
        assert stepan_projects.json()["username"] == "stepan"
        assert stepan_projects.json()["port"] == 49375
        assert stepan_projects.json()["projects"][0]["id"] == "p_stepan"

        own_messages = kate_client.get("/api/v1/opencode/sessions/ses_kate/messages")
        assert own_messages.status_code == 200
        assert own_messages.json()["messages"][0]["text"] == "Привет"

        own_session = kate_client.get("/api/v1/opencode/sessions/ses_kate")
        assert own_session.status_code == 200
        assert own_session.json()["session"]["id"] == "ses_kate"
        assert own_session.json()["session"]["title"] == "Сессия Кати"
        assert own_session.json()["session"]["subscribed"] is False

        foreign_session = kate_client.get("/api/v1/opencode/sessions/ses_stepan")
        assert foreign_session.status_code == 404
        assert foreign_session.json()["error"]["code"] == "opencode_not_found"
        assert "секрет" not in foreign_session.text

        foreign_messages = kate_client.get("/api/v1/opencode/sessions/ses_stepan/messages")
        assert foreign_messages.status_code == 404
        assert foreign_messages.json()["error"]["code"] == "opencode_not_found"
        assert "секрет" not in foreign_messages.text

        foreign_prompt = kate_client.post("/api/v1/opencode/sessions/ses_stepan/prompt", json={"text": "x"})
        assert foreign_prompt.status_code == 403
        csrf = kate_client.cookies.get("whisperrig_csrf")
        assert csrf
        foreign_prompt = kate_client.post(
            "/api/v1/opencode/sessions/ses_stepan/prompt",
            json={"text": "x"},
            headers={"X-CSRF-Token": csrf},
        )
        assert foreign_prompt.status_code == 404

        stepan_foreign = stepan_client.get("/api/v1/opencode/sessions/ses_kate/messages")
        assert stepan_foreign.status_code == 404

        wrong_project = kate_client.post(
            "/api/v1/opencode/sessions",
            json={"project_id": "p_stepan"},
            headers={"X-CSRF-Token": csrf},
        )
        assert wrong_project.status_code == 404
        assert wrong_project.json()["error"]["code"] == "opencode_not_found"

    assert "kate" in app.state.factory_calls
    assert "stepan" in app.state.factory_calls


def test_sessions_create_prompt_interrupt_and_settings(settings):
    fake = _fake_kate()
    app = _app(settings, {"kate": fake, "stepan": _fake_stepan()})
    with TestClient(app) as client:
        csrf = _login(client)

        sessions = client.get("/api/v1/opencode/sessions", params={"project_id": "p_kate"})
        assert sessions.status_code == 200
        body = sessions.json()["sessions"]
        assert body[0]["id"] == "ses_kate"
        assert body[0]["busy"] is True
        assert fake.calls[-1] == ("list_sessions", ("p_kate",), {})

        all_sessions = client.get("/api/v1/opencode/sessions")
        assert all_sessions.status_code == 200
        assert fake.calls[-1] == ("list_sessions", (None,), {})

        one_session = client.get("/api/v1/opencode/sessions/ses_kate")
        assert one_session.status_code == 200
        assert one_session.json()["session"]["id"] == "ses_kate"
        assert fake.calls[-1] == ("get_session", ("ses_kate",), {})
        missing_session = client.get("/api/v1/opencode/sessions/ses_missing")
        assert missing_session.status_code == 404
        assert missing_session.json()["error"]["code"] == "opencode_not_found"

        without_csrf = client.post(
            "/api/v1/opencode/sessions",
            json={"project_id": "p_kate", "agent": "kate-developer"},
        )
        assert without_csrf.status_code == 403
        assert without_csrf.json()["error"]["code"] == "csrf_failed"

        created = client.post(
            "/api/v1/opencode/sessions",
            json={
                "project_id": "p_kate",
                "agent": "  kate-developer  ",
                "model": {"provider_id": " prov ", "id": " m1 "},
            },
            headers={"X-CSRF-Token": csrf},
        )
        assert created.status_code == 201
        session = created.json()["session"]
        assert session["id"] == "ses_new"
        assert session["project_id"] == "p_kate"
        assert fake.calls[-1] == (
            "create_session",
            ("p_kate",),
            {"agent": "kate-developer", "model": {"provider_id": "prov", "id": "m1"}},
        )

        invalid_agent = client.post(
            "/api/v1/opencode/sessions",
            json={"project_id": "p_kate", "agent": "   "},
            headers={"X-CSRF-Token": csrf},
        )
        assert invalid_agent.status_code == 422
        invalid_model = client.post(
            "/api/v1/opencode/sessions",
            json={"project_id": "p_kate", "model": {"provider_id": " ", "id": "m1"}},
            headers={"X-CSRF-Token": csrf},
        )
        assert invalid_model.status_code == 422

        prompt_without_csrf = client.post(
            "/api/v1/opencode/sessions/ses_kate/prompt", json={"text": "Привет"}
        )
        assert prompt_without_csrf.status_code == 403
        prompt = client.post(
            "/api/v1/opencode/sessions/ses_kate/prompt",
            json={"text": "  Привет  "},
            headers={"X-CSRF-Token": csrf},
        )
        assert prompt.status_code == 200
        assert prompt.json() == {"sent": True}
        assert fake.calls[-1] == ("send_prompt", ("ses_kate", "Привет"), {})

        empty_prompt = client.post(
            "/api/v1/opencode/sessions/ses_kate/prompt",
            json={"text": "   "},
            headers={"X-CSRF-Token": csrf},
        )
        assert empty_prompt.status_code == 422

        interrupted = client.post(
            "/api/v1/opencode/sessions/ses_kate/interrupt", headers={"X-CSRF-Token": csrf}
        )
        assert interrupted.status_code == 200
        assert interrupted.json() == {"interrupted": True}
        assert fake.calls[-1] == ("interrupt_session", ("ses_kate",), {})

        settings_update = client.post(
            "/api/v1/opencode/sessions/ses_kate/settings",
            json={"agent": "kate-tester", "model": {"provider_id": "prov", "id": "m2"}},
            headers={"X-CSRF-Token": csrf},
        )
        assert settings_update.status_code == 200
        assert settings_update.json() == {
            "ok": True,
            "agent": "kate-tester",
            "model": {"provider_id": "prov", "id": "m2"},
        }
        assert fake.calls[-2] == ("set_agent", ("ses_kate", "kate-tester"), {})
        assert fake.calls[-1] == (
            "set_model",
            ("ses_kate", {"provider_id": "prov", "id": "m2"}),
            {},
        )

        empty_settings = client.post(
            "/api/v1/opencode/sessions/ses_kate/settings", json={}, headers={"X-CSRF-Token": csrf}
        )
        assert empty_settings.status_code == 422

        agents = client.get("/api/v1/opencode/agents")
        assert agents.json()["agents"][0]["id"] == "kate-developer"
        models = client.get("/api/v1/opencode/models")
        assert models.json()["models"][0]["id"] == "m1"

        bad_id = client.get("/api/v1/opencode/sessions/other/messages")
        assert bad_id.status_code == 404
        assert bad_id.json()["error"]["code"] == "opencode_not_found"
        bad_prefix = client.get("/api/v1/opencode/sessions/ses_/messages")
        assert bad_prefix.status_code == 404


def test_bearer_auth_can_send_prompt_without_csrf(settings):
    fake = _fake_kate()
    app = _app(settings, {"kate": fake, "stepan": _fake_stepan()})
    with TestClient(app) as client:
        login = client.post(
            "/api/v1/auth/login",
            json={"username": "kate", "password": "correct-horse-battery", "client": "android"},
        )
        token = login.json()["token"]
        response = client.post(
            "/api/v1/opencode/sessions/ses_kate/prompt",
            json={"text": "С телефона"},
            headers={"Authorization": f"Bearer {token}"},
        )
        assert response.status_code == 200
        assert fake.calls[-1] == ("send_prompt", ("ses_kate", "С телефона"), {})


def test_event_stream_stops_when_device_revoked(settings):
    fake = _fake_kate()
    app = _app(settings, {"kate": fake})

    def events(types):
        yield {"type": "heartbeat"}
        app.state.auth.set_password("kate", "replacement-password")
        yield {"type": "session.text.delta", "delta": "after logout"}

    fake.stream_events = events
    with TestClient(app) as client:
        _login(client)
        assert client.get("/api/v1/opencode/events").text == ": heartbeat\n\n"


def test_events_stream_forwards_filtered_events(settings):
    fake = _fake_kate()
    app = _app(settings, {"kate": fake, "stepan": _fake_stepan()})
    with TestClient(app) as client:
        _login(client)
        response = client.get("/api/v1/opencode/events")
        assert response.status_code == 200
        assert response.headers["content-type"].startswith("text/event-stream")
        assert response.headers["cache-control"] == "no-cache"
        body = response.text
    assert ": heartbeat" in body
    assert "event: session.text.delta" in body
    assert '"delta": "ок"' in body or '"delta":"ок"' in body
    assert "event: session.execution.succeeded" in body
    assert "session.tool.called" not in body
    method, args, _kwargs = fake.calls[-1]
    assert method == "stream_events"
    assert args == (RELAY_EVENT_TYPES,)


def test_events_stream_reports_upstream_error(settings):
    fake = _fake_kate()
    fake.stream_error = OpenCodeError("unavailable", "Экземпляр OpenCode недоступен")
    app = _app(settings, {"kate": fake, "stepan": _fake_stepan()})
    with TestClient(app) as client:
        _login(client)
        response = client.get("/api/v1/opencode/events")
        assert response.status_code == 200
        body = response.text
    assert "event: stream_error" in body
    assert "opencode_unavailable" not in body
    assert "unavailable" in body


def test_prompt_attachments_are_validated_and_sent(settings, monkeypatch):
    fake = _fake_kate()
    app = _app(settings, {"kate": fake, "stepan": _fake_stepan()})
    payload_b64 = base64.b64encode(b"hello").decode()
    with TestClient(app) as client:
        csrf = _login(client)
        headers = {"X-CSRF-Token": csrf}

        sent = client.post(
            "/api/v1/opencode/sessions/ses_kate/prompt",
            json={
                "text": "  Смотри  ",
                "attachments": [
                    {
                        "name": "../../tmp/photo.TXT",
                        "mime": "TEXT/PLAIN; charset=utf-8",
                        "data": payload_b64,
                    }
                ],
            },
            headers=headers,
        )
        assert sent.status_code == 200
        assert fake.calls[-1] == (
            "send_prompt",
            ("ses_kate", "Смотри"),
            {"attachments": [{"name": "photo.TXT", "mime": "text/plain", "data": payload_b64}]},
        )

        only_attachment = client.post(
            "/api/v1/opencode/sessions/ses_kate/prompt",
            json={
                "text": "   ",
                "attachments": [{"name": "note.txt", "mime": "text/plain", "data": payload_b64}],
            },
            headers=headers,
        )
        assert only_attachment.status_code == 200
        assert fake.calls[-1] == (
            "send_prompt",
            ("ses_kate", ""),
            {"attachments": [{"name": "note.txt", "mime": "text/plain", "data": payload_b64}]},
        )

        no_csrf = client.post(
            "/api/v1/opencode/sessions/ses_kate/prompt",
            json={
                "text": "x",
                "attachments": [{"name": "note.txt", "mime": "text/plain", "data": payload_b64}],
            },
        )
        assert no_csrf.status_code == 403

        unsupported = client.post(
            "/api/v1/opencode/sessions/ses_kate/prompt",
            json={
                "text": "x",
                "attachments": [{"name": "run.sh", "mime": "application/x-sh", "data": payload_b64}],
            },
            headers=headers,
        )
        assert unsupported.status_code == 422
        assert unsupported.json()["error"]["code"] == "validation_error"

        bad_base64 = client.post(
            "/api/v1/opencode/sessions/ses_kate/prompt",
            json={
                "text": "x",
                "attachments": [{"name": "note.txt", "mime": "text/plain", "data": "!!!not-base64"}],
            },
            headers=headers,
        )
        assert bad_base64.status_code == 422

        too_many = client.post(
            "/api/v1/opencode/sessions/ses_kate/prompt",
            json={
                "text": "x",
                "attachments": [
                    {"name": f"f{i}.txt", "mime": "text/plain", "data": payload_b64} for i in range(6)
                ],
            },
            headers=headers,
        )
        assert too_many.status_code == 422

        empty_text = client.post(
            "/api/v1/opencode/sessions/ses_kate/prompt",
            json={"text": "   "},
            headers=headers,
        )
        assert empty_text.status_code == 422

        monkeypatch.setattr(app_module, "MAX_ATTACHMENT_BYTES", 4)
        oversized = client.post(
            "/api/v1/opencode/sessions/ses_kate/prompt",
            json={
                "text": "x",
                "attachments": [{"name": "note.txt", "mime": "text/plain", "data": payload_b64}],
            },
            headers=headers,
        )
        assert oversized.status_code == 422
        assert "больше" in oversized.json()["error"]["message"]


def test_permissions_list_reply_and_errors(settings):
    fake = _fake_kate()
    fake.permissions["ses_kate"] = [
        {
            "id": "per_1",
            "session_id": "ses_kate",
            "action": "shell",
            "resources": ["git branch -D x"],
            "message": None,
        },
        {
            "id": "per_2",
            "session_id": "ses_kate",
            "action": "read",
            "resources": ["secret.key"],
            "message": "Нужно чтение",
        },
    ]
    app = _app(settings, {"kate": fake, "stepan": _fake_stepan()})
    with TestClient(app) as client:
        csrf = _login(client)
        headers = {"X-CSRF-Token": csrf}

        listed = client.get("/api/v1/opencode/sessions/ses_kate/permissions")
        assert listed.status_code == 200
        assert [item["id"] for item in listed.json()["permissions"]] == ["per_1", "per_2"]
        assert fake.calls[-1] == ("list_permissions", ("ses_kate",), {})

        without_csrf = client.post(
            "/api/v1/opencode/sessions/ses_kate/permissions/per_1/reply",
            json={"decision": "allow"},
        )
        assert without_csrf.status_code == 403
        assert without_csrf.json()["error"]["code"] == "csrf_failed"

        allow = client.post(
            "/api/v1/opencode/sessions/ses_kate/permissions/per_1/reply",
            json={"decision": "allow"},
            headers=headers,
        )
        assert allow.status_code == 200
        assert allow.json() == {"ok": True, "decision": "allow"}
        assert fake.calls[-1] == ("reply_permission", ("ses_kate", "per_1", "once"), {})

        reject = client.post(
            "/api/v1/opencode/sessions/ses_kate/permissions/per_2/reply",
            json={"decision": "reject"},
            headers=headers,
        )
        assert reject.status_code == 200
        assert fake.calls[-1] == ("reply_permission", ("ses_kate", "per_2", "reject"), {})

        already_gone = client.post(
            "/api/v1/opencode/sessions/ses_kate/permissions/per_1/reply",
            json={"decision": "reject"},
            headers=headers,
        )
        assert already_gone.status_code == 404
        assert already_gone.json()["error"]["code"] == "opencode_not_found"
        assert "уже обработан" in already_gone.json()["error"]["message"]

        bad_id = client.post(
            "/api/v1/opencode/sessions/ses_kate/permissions/per!bad/reply",
            json={"decision": "allow"},
            headers=headers,
        )
        assert bad_id.status_code == 404
        assert bad_id.json()["error"]["code"] == "opencode_not_found"

        bad_decision = client.post(
            "/api/v1/opencode/sessions/ses_kate/permissions/per_1/reply",
            json={"decision": "always"},
            headers=headers,
        )
        assert bad_decision.status_code == 422

        foreign = client.get("/api/v1/opencode/sessions/ses_stepan/permissions")
        assert foreign.status_code == 404
        assert foreign.json()["error"]["code"] == "opencode_not_found"


def test_events_stream_forwards_permission_events(settings):
    fake = _fake_kate()
    fake.events = [
        {
            "type": "permission.asked",
            "data": {
                "id": "per_1",
                "sessionID": "ses_kate",
                "action": "shell",
                "resources": ["echo ok"],
            },
        },
        {
            "type": "permission.replied",
            "data": {"sessionID": "ses_kate", "requestID": "per_1", "reply": "once"},
        },
    ]
    app = _app(settings, {"kate": fake, "stepan": _fake_stepan()})
    with TestClient(app) as client:
        _login(client)
        response = client.get("/api/v1/opencode/events")
        assert response.status_code == 200
        body = response.text
    assert "event: permission.asked" in body
    assert '"action": "shell"' in body or '"action":"shell"' in body
    assert "event: permission.replied" in body


@pytest.mark.parametrize(
    ("error", "status", "code"),
    [
        (OpenCodeError("auth_failed", "Авторизация отклонена"), 502, "opencode_auth_failed"),
        (OpenCodeError("unavailable", "OpenCode недоступен"), 502, "opencode_unavailable"),
        (OpenCodeError("not_found", "Не найдено"), 404, "opencode_not_found"),
        (OpenCodeError("bad_request", "Плохой запрос"), 400, "opencode_bad_request"),
        (OpenCodeError("not_configured", "Не настроен"), 503, "opencode_not_configured"),
    ],
)
def test_opencode_error_mapping(settings, error, status, code):
    fake = _fake_kate()
    fake.error = error
    app = _app(settings, {"kate": fake, "stepan": _fake_stepan()})
    with TestClient(app) as client:
        _login(client)
        response = client.get("/api/v1/opencode/projects")
        assert response.status_code == status
        assert response.json()["error"]["code"] == code
        assert response.json()["error"]["message"] == error.message


def test_missing_service_file_returns_503(settings, tmp_path: Path):
    app_settings = replace(
        settings,
        opencode_instances={"kate": OpenCodeInstance(tmp_path / "missing-service.json", 49374)},
    )
    app = create_app(app_settings, password_hasher=FAST_HASHER)
    app.state.auth.create_user("kate", "correct-horse-battery")
    with TestClient(app) as client:
        _login(client)
        response = client.get("/api/v1/opencode/projects")
        assert response.status_code == 503
        assert response.json()["error"]["code"] == "opencode_not_configured"
        assert "missing-service" not in response.text
        events = client.get("/api/v1/opencode/events")
        assert events.status_code == 503
        assert events.json()["error"]["code"] == "opencode_not_configured"


def test_config_reads_opencode_section(tmp_path: Path):
    config_path = tmp_path / "config.toml"
    config_path.write_text(
        "[opencode.instances.kate]\n"
        'service_file = "/tmp/kate-service.json"\n'
        "port = 50001\n"
        "[opencode.instances.custom]\n"
        'service_file = "/tmp/custom-service.json"\n'
        "port = 50002\n",
        encoding="utf-8",
    )
    config_path.chmod(0o600)
    settings = settings_from_path(config_path)
    assert settings.opencode_instances["kate"] == OpenCodeInstance(Path("/tmp/kate-service.json"), 50001)
    assert settings.opencode_instances["custom"] == OpenCodeInstance(Path("/tmp/custom-service.json"), 50002)
    assert settings.opencode_instances["stepan"].port == 49375

    defaults = settings_from_path(tmp_path / "missing.toml")
    assert defaults.opencode_instances["kate"].port == 49374
    assert defaults.opencode_instances["stepan"].port == 49375
    assert (
        defaults.opencode_instances["kate"].service_file
        == Path("~/.config/opencode/service.json").expanduser()
    )


def test_invalid_opencode_config_rejected(tmp_path: Path):
    config_path = tmp_path / "config.toml"
    config_path.write_text('[opencode.instances.kate]\nservice_file = "   "\n', encoding="utf-8")
    config_path.chmod(0o600)
    with pytest.raises(ValueError):
        settings_from_path(config_path)

    config_path.write_text("[opencode.instances.custom]\nport = 50002\n", encoding="utf-8")
    config_path.chmod(0o600)
    with pytest.raises(ValueError):
        settings_from_path(config_path)


def test_config_reads_opencode_usage_accounts(tmp_path: Path):
    config_path = tmp_path / "config.toml"
    config_path.write_text(
        "[[opencode.usage_accounts]]\n"
        'id = "server-account"\n'
        'label = "server-account"\n'
        'auth_file = "/tmp/server-auth.json"\n'
        "[[opencode.usage_accounts]]\n"
        'id = "laptop-account"\n'
        'label = "laptop-account"\n'
        'auth_file = "/tmp/gigabit-auth.json"\n',
        encoding="utf-8",
    )
    config_path.chmod(0o600)
    settings = settings_from_path(config_path)
    assert settings.opencode_usage_accounts == (
        OpenCodeUsageAccount("server-account", "server-account", Path("/tmp/server-auth.json")),
        OpenCodeUsageAccount("laptop-account", "laptop-account", Path("/tmp/gigabit-auth.json")),
    )
    assert settings_from_path(tmp_path / "missing.toml").opencode_usage_accounts == ()

    for broken in (
        '[opencode]\nusage_accounts = "bad"\n',
        '[[opencode.usage_accounts]]\nid = "a"\n',
        '[[opencode.usage_accounts]]\nid = "a"\nauth_file = "/tmp/a"\n'
        '[[opencode.usage_accounts]]\nid = "a"\nauth_file = "/tmp/b"\n',
        '[[opencode.usage_accounts]]\nid = "a"\nlabel = " "\nauth_file = "/tmp/a"\n',
    ):
        config_path.write_text(broken, encoding="utf-8")
        config_path.chmod(0o600)
        with pytest.raises(ValueError):
            settings_from_path(config_path)
