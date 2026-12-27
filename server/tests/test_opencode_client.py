from __future__ import annotations

import base64
import json
import logging
from pathlib import Path

import httpx
import pytest

from whisperrig.config import OpenCodeInstance
from whisperrig.opencode import (
    RELAY_EVENT_TYPES,
    OpenCodeClient,
    OpenCodeError,
    build_opencode_client,
)

SECRET = "super-secret-opencode-password"


def _auth_header(password: str = SECRET) -> str:
    token = base64.b64encode(f"opencode:{password}".encode()).decode()
    return f"Basic {token}"


def _client(handler, *, password: str = SECRET) -> OpenCodeClient:
    http = httpx.Client(transport=httpx.MockTransport(handler))
    return OpenCodeClient("http://opencode.test", "opencode", password, port=49374, http_client=http)


def test_projects_and_sessions_normalization():
    seen: list[httpx.Request] = []

    def handler(request: httpx.Request) -> httpx.Response:
        seen.append(request)
        if request.url.path == "/api/project":
            return httpx.Response(
                200,
                json=[
                    {"id": "p1", "canonical": "/home/user/work/WhisperRig", "icon": {"color": "blue"}},
                    {"id": "p2", "canonical": "/home/user/Jarvis", "name": "Jarvis"},
                    {"id": "", "canonical": "/broken"},
                ],
            )
        if request.url.path == "/api/session":
            assert request.url.params["project"] == "p1"
            assert request.url.params["limit"] == "50"
            assert request.url.params["order"] == "desc"
            return httpx.Response(
                200,
                json={
                    "data": [
                        {
                            "id": "ses_run",
                            "projectID": "p1",
                            "title": "Идёт ответ",
                            "agent": "kate-developer",
                            "model": {"id": "m1", "providerID": "prov", "variant": "high"},
                            "time": {"created": 100, "updated": 200, "busy": 150},
                        },
                        {
                            "id": "ses_done",
                            "projectID": "p1",
                            "time": {
                                "created": 100,
                                "updated": 300,
                                "busy": 150,
                                "idle": 250,
                            },
                            "outcome": "interrupted",
                        },
                    ],
                    "cursor": {},
                },
            )
        raise AssertionError(f"Неожиданный запрос: {request.url}")

    client = _client(handler)
    projects = client.list_projects()
    assert projects == [
        {"id": "p1", "name": "WhisperRig", "canonical": "/home/user/work/WhisperRig"},
        {"id": "p2", "name": "Jarvis", "canonical": "/home/user/Jarvis"},
    ]
    sessions = client.list_sessions("p1")
    assert sessions[0]["id"] == "ses_run"
    assert sessions[0]["busy"] is True
    assert sessions[0]["agent"] == "kate-developer"
    assert sessions[0]["model"] == {"id": "m1", "provider_id": "prov"}
    assert sessions[0]["title"] == "Идёт ответ"
    assert sessions[1]["busy"] is False
    assert sessions[1]["outcome"] == "interrupted"
    assert sessions[1]["title"] == ""
    assert client.port == 49374
    assert all(request.headers["authorization"] == _auth_header() for request in seen)


def test_get_session_normalizes_and_surfaces_not_found():
    def handler(request: httpx.Request) -> httpx.Response:
        if request.url.path == "/api/session/ses_old":
            return httpx.Response(
                200,
                json={
                    "data": {
                        "id": "ses_old",
                        "projectID": "p1",
                        "title": "Старая сессия",
                        "agent": "kate-developer",
                        "model": {"id": "m1", "providerID": "prov"},
                        "time": {"created": 100, "updated": 200, "busy": 150, "idle": 180},
                    }
                },
            )
        if request.url.path == "/api/session/ses_missing":
            return httpx.Response(404, json={"error": "not_found"})
        raise AssertionError(f"Неожиданный запрос: {request.url}")

    client = _client(handler)
    session = client.get_session("ses_old")
    assert session == {
        "id": "ses_old",
        "project_id": "p1",
        "title": "Старая сессия",
        "agent": "kate-developer",
        "model": {"id": "m1", "provider_id": "prov"},
        "created": 100,
        "updated": 200,
        "busy": False,
        "outcome": None,
    }
    with pytest.raises(OpenCodeError) as exc_info:
        client.get_session("ses_missing")
    assert exc_info.value.code == "not_found"


def test_get_messages_normalizes_and_reverses_order():
    def handler(request: httpx.Request) -> httpx.Response:
        assert request.url.path == "/api/session/ses_abc/message"
        assert request.url.params["order"] == "desc"
        assert request.url.params["limit"] == "100"
        return httpx.Response(
            200,
            json={
                "data": [
                    {
                        "id": "msg_idle",
                        "type": "idle",
                        "time": {"created": 400},
                        "outcome": "interrupted",
                    },
                    {
                        "id": "msg_asst",
                        "type": "assistant",
                        "agent": "kate-developer",
                        "model": {"id": "m1", "providerID": "prov"},
                        "finish": "stop",
                        "time": {"created": 300},
                        "content": [
                            {"type": "reasoning", "text": "думаю"},
                            {"type": "text", "text": "Первая часть"},
                            {"type": "tool", "id": "t1", "name": "read"},
                            {"type": "text", "text": "Вторая часть"},
                        ],
                    },
                    {
                        "id": "msg_user",
                        "type": "user",
                        "text": "Привет",
                        "time": {"created": 200},
                    },
                    {"id": "msg_switch", "type": "agent-switched", "agent": "kate-developer"},
                ],
                "cursor": {},
            },
        )

    messages = _client(handler).get_messages("ses_abc")
    assert [message["role"] for message in messages] == ["user", "assistant", "idle"]
    assert messages[0]["text"] == "Привет"
    assert messages[1]["text"] == "Первая часть\n\nВторая часть"
    assert messages[1]["tools"] == ["read"]
    assert messages[1]["agent"] == "kate-developer"
    assert messages[1]["model"] == "m1"
    assert messages[1]["finish"] == "stop"
    assert messages[2]["outcome"] == "interrupted"


def test_create_session_resolves_project_and_sends_agent_model():
    requests: list[httpx.Request] = []

    def handler(request: httpx.Request) -> httpx.Response:
        requests.append(request)
        if request.method == "GET" and request.url.path == "/api/project":
            return httpx.Response(200, json=[{"id": "p1", "canonical": "/home/user/work/WhisperRig"}])
        if request.method == "POST" and request.url.path == "/api/session":
            body = json.loads(request.content)
            assert body == {
                "location": {"directory": "/home/user/work/WhisperRig"},
                "agent": "kate-developer",
                "model": {"providerID": "prov", "id": "m1"},
            }
            return httpx.Response(
                200,
                json={
                    "data": {
                        "id": "ses_new",
                        "projectID": "p1",
                        "agent": "kate-developer",
                        "model": {"id": "m1", "providerID": "prov"},
                        "title": "",
                        "time": {"created": 10, "updated": 10},
                        "location": {"directory": "/home/user/work/WhisperRig"},
                    }
                },
            )
        raise AssertionError(f"Неожиданный запрос: {request.method} {request.url}")

    client = _client(handler)
    session = client.create_session("p1", agent="kate-developer", model={"provider_id": "prov", "id": "m1"})
    assert session["id"] == "ses_new"
    assert session["project_id"] == "p1"
    assert session["busy"] is False
    assert session["model"] == {"id": "m1", "provider_id": "prov"}

    with pytest.raises(OpenCodeError) as exc_info:
        client.create_session("unknown-project")
    assert exc_info.value.code == "not_found"
    assert len(requests) == 3
    assert requests[1].method == "POST"
    assert requests[2].url.path == "/api/project"


def test_prompt_interrupt_and_session_settings():
    seen: list[tuple[str, str, dict | None]] = []

    def handler(request: httpx.Request) -> httpx.Response:
        body = json.loads(request.content) if request.content else None
        seen.append((request.method, request.url.path, body))
        if request.url.path.endswith("/prompt"):
            return httpx.Response(200, json={"data": {"id": "msg_inbox", "type": "user"}})
        if request.url.path.endswith("/interrupt"):
            return httpx.Response(200, json={"interrupted": True})
        if request.url.path.endswith("/agent") or request.url.path.endswith("/model"):
            return httpx.Response(204)
        raise AssertionError(f"Неожиданный запрос: {request.method} {request.url}")

    client = _client(handler)
    client.send_prompt("ses_1", "Привет")
    client.send_prompt(
        "ses_1",
        "",
        attachments=[{"name": "photo.txt", "mime": "text/plain", "data": "aGVsbG8="}],
    )
    assert client.interrupt_session("ses_1") is True
    client.set_agent("ses_1", "kate-tester")
    client.set_model("ses_1", {"provider_id": "prov", "id": "m2"})
    assert seen == [
        ("POST", "/api/session/ses_1/prompt", {"text": "Привет"}),
        (
            "POST",
            "/api/session/ses_1/prompt",
            {
                "text": "",
                "files": [{"uri": "data:text/plain;base64,aGVsbG8=", "name": "photo.txt"}],
            },
        ),
        ("POST", "/api/session/ses_1/interrupt", None),
        ("POST", "/api/session/ses_1/agent", {"agent": "kate-tester"}),
        ("POST", "/api/session/ses_1/model", {"model": {"providerID": "prov", "id": "m2"}}),
    ]


def test_get_messages_includes_user_attachments():
    payload = base64.b64encode(b"hello world").decode()

    def handler(request: httpx.Request) -> httpx.Response:
        assert request.url.path == "/api/session/ses_1/message"
        return httpx.Response(
            200,
            json={
                "data": [
                    {
                        "id": "msg_user",
                        "type": "user",
                        "text": "Смотри",
                        "time": {"created": 100},
                        "files": [
                            {
                                "data": payload,
                                "mime": "text/plain",
                                "source": {"type": "inline"},
                                "name": "note.txt",
                            },
                            {"mime": "text/plain"},
                        ],
                    }
                ],
                "cursor": {},
            },
        )

    messages = _client(handler).get_messages("ses_1")
    assert messages == [
        {
            "id": "msg_user",
            "role": "user",
            "text": "Смотри",
            "created": 100,
            "attachments": [{"name": "note.txt", "mime": "text/plain", "size": 11}],
        }
    ]


def test_permissions_list_and_reply():
    seen: list[tuple[str, str, dict | None]] = []

    def handler(request: httpx.Request) -> httpx.Response:
        body = json.loads(request.content) if request.content else None
        seen.append((request.method, request.url.path, body))
        if request.method == "GET" and request.url.path == "/api/session/ses_1/permission":
            return httpx.Response(
                200,
                json={
                    "data": [
                        {
                            "id": "per_1",
                            "sessionID": "ses_1",
                            "action": "shell",
                            "resources": ["git branch -D wr11"],
                            "message": "Нужно подтверждение",
                        },
                        {"id": "", "sessionID": "ses_1"},
                    ]
                },
            )
        if request.method == "POST" and request.url.path == "/api/session/ses_1/permission/per_1/reply":
            return httpx.Response(204)
        if request.method == "POST" and request.url.path == "/api/session/ses_1/permission/per_gone/reply":
            return httpx.Response(404, json={"_tag": "PermissionNotFoundError"})
        raise AssertionError(f"Неожиданный запрос: {request.method} {request.url}")

    client = _client(handler)
    assert client.list_permissions("ses_1") == [
        {
            "id": "per_1",
            "session_id": "ses_1",
            "action": "shell",
            "resources": ["git branch -D wr11"],
            "message": "Нужно подтверждение",
        }
    ]
    client.reply_permission("ses_1", "per_1", "once")
    client.reply_permission("ses_1", "per_1", "reject")
    assert seen == [
        ("GET", "/api/session/ses_1/permission", None),
        ("POST", "/api/session/ses_1/permission/per_1/reply", {"decision": "once"}),
        ("POST", "/api/session/ses_1/permission/per_1/reply", {"decision": "reject"}),
    ]

    with pytest.raises(OpenCodeError) as exc_info:
        client.reply_permission("ses_1", "per_gone", "once")
    assert exc_info.value.code == "not_found"
    assert "уже обработан" in exc_info.value.message


def test_agents_and_models_normalization():
    def handler(request: httpx.Request) -> httpx.Response:
        if request.url.path == "/api/agent":
            return httpx.Response(
                200,
                json={
                    "location": {"directory": "/home/user"},
                    "data": [
                        {
                            "id": "build",
                            "name": "Build",
                            "mode": "primary",
                            "description": "Основной агент",
                        },
                        {"id": "kate-developer", "name": "kate-developer", "mode": "all"},
                        {"id": "", "name": "Пустой"},
                    ],
                },
            )
        if request.url.path == "/api/model":
            return httpx.Response(
                200,
                json={
                    "location": {"directory": "/home/user"},
                    "data": [
                        {
                            "id": "m1",
                            "providerID": "prov",
                            "name": "Модель 1",
                            "type": "chat",
                            "enabled": True,
                        },
                        {
                            "id": "m2",
                            "providerID": "prov",
                            "name": "Отключена",
                            "type": "chat",
                            "enabled": False,
                        },
                        {
                            "id": "m3",
                            "providerID": "prov",
                            "name": "Картинки",
                            "type": "image",
                            "enabled": True,
                        },
                        {
                            "id": "m1",
                            "providerID": "prov",
                            "name": "Дубль",
                            "type": "chat",
                            "enabled": True,
                        },
                        {"id": "m4", "providerID": "prov", "type": "chat"},
                    ],
                },
            )
        raise AssertionError(f"Неожиданный запрос: {request.url}")

    client = _client(handler)
    agents = client.list_agents()
    assert agents == [
        {"id": "build", "name": "Build", "mode": "primary", "description": "Основной агент"},
        {"id": "kate-developer", "name": "kate-developer", "mode": "all", "description": ""},
    ]
    assert client.list_models() == [
        {"id": "m1", "provider_id": "prov", "name": "Модель 1"},
        {"id": "m4", "provider_id": "prov", "name": "m4"},
    ]


def test_stream_events_parses_sse_and_filters():
    stream_body = (
        ": heartbeat\n\n"
        'data: {"id":"e1","type":"session.text.delta","data":{"sessionID":"ses_1",'
        '"assistantMessageID":"msg_1","ordinal":0,"delta":"при"}}\n\n'
        'data: {"id":"e2","type":"session.tool.called","data":{"sessionID":"ses_1"}}\n\n'
        'data: {"id":"e3","type":"session.execution.started","data":{"sessionID":"ses_1"}}\n\n'
        'data: {"id":"e4","type":"permission.asked","data":{"id":"per_1","sessionID":"ses_1",'
        '"action":"shell","resources":["echo ok"]}}\n\n'
        'data: {"id":"e5","type":"permission.replied","data":{"sessionID":"ses_1",'
        '"requestID":"per_1","reply":"once"}}\n\n'
        "data: not-json\n\n"
    )

    def handler(request: httpx.Request) -> httpx.Response:
        assert request.url.path == "/api/event"
        assert request.headers["accept"] == "text/event-stream"
        assert request.headers["authorization"] == _auth_header()
        return httpx.Response(
            200, content=stream_body.encode(), headers={"content-type": "text/event-stream"}
        )

    events = list(_client(handler).stream_events(RELAY_EVENT_TYPES))
    assert [event["type"] for event in events] == [
        "heartbeat",
        "session.text.delta",
        "session.execution.started",
        "permission.asked",
        "permission.replied",
    ]
    assert events[1]["data"]["delta"] == "при"
    assert events[3]["data"]["resources"] == ["echo ok"]
    assert events[4]["data"]["reply"] == "once"


def test_stream_events_auth_error():
    def handler(request: httpx.Request) -> httpx.Response:
        return httpx.Response(401, json={"_tag": "UnauthorizedError"})

    with pytest.raises(OpenCodeError) as exc_info:
        list(_client(handler).stream_events())
    assert exc_info.value.code == "auth_failed"


@pytest.mark.parametrize(
    ("status", "code"),
    [
        (401, "auth_failed"),
        (403, "auth_failed"),
        (404, "not_found"),
        (400, "bad_request"),
        (422, "bad_request"),
        (500, "unavailable"),
        (503, "unavailable"),
        (418, "upstream_error"),
    ],
)
def test_error_status_mapping_does_not_leak_password(status, code, caplog):
    def handler(request: httpx.Request) -> httpx.Response:
        return httpx.Response(status, json={"message": "ошибка"})

    caplog.set_level(logging.DEBUG)
    client = _client(handler)
    with pytest.raises(OpenCodeError) as exc_info:
        client.list_projects()
    assert exc_info.value.code == code
    assert SECRET not in str(exc_info.value)
    assert SECRET not in caplog.text


def test_network_error_and_bad_response(caplog):
    def failing(request: httpx.Request) -> httpx.Response:
        raise httpx.ConnectError("нет связи", request=request)

    caplog.set_level(logging.DEBUG)
    with pytest.raises(OpenCodeError) as exc_info:
        _client(failing).list_projects()
    assert exc_info.value.code == "unavailable"
    assert SECRET not in caplog.text
    assert SECRET not in str(exc_info.value)

    def bad_json(request: httpx.Request) -> httpx.Response:
        return httpx.Response(200, content=b"not json")

    with pytest.raises(OpenCodeError) as exc_info:
        _client(bad_json).list_projects()
    assert exc_info.value.code == "bad_response"


def test_build_client_reads_service_file_without_logging_password(tmp_path: Path, caplog):
    service_file = tmp_path / "service.json"
    service_file.write_text(
        json.dumps({"password": SECRET, "port": 49399, "remoteAccepted": True}),
        encoding="utf-8",
    )
    seen: list[str] = []

    def handler(request: httpx.Request) -> httpx.Response:
        seen.append(str(request.url))
        assert request.headers["authorization"] == _auth_header()
        return httpx.Response(200, json=[])

    caplog.set_level(logging.DEBUG)
    http = httpx.Client(transport=httpx.MockTransport(handler))
    client = build_opencode_client(OpenCodeInstance(service_file=service_file, port=49374), http_client=http)
    assert client.port == 49399
    assert client.list_projects() == []
    assert seen == ["http://127.0.0.1:49399/api/project"]
    assert SECRET not in caplog.text

    default_port_file = tmp_path / "service-default.json"
    default_port_file.write_text(json.dumps({"password": SECRET}), encoding="utf-8")
    default_client = build_opencode_client(
        OpenCodeInstance(service_file=default_port_file, port=49374), http_client=http
    )
    assert default_client.port == 49374


@pytest.mark.parametrize(
    "content",
    [None, "not json", json.dumps({"password": ""}), json.dumps({"remoteAccepted": True})],
)
def test_build_client_not_configured(tmp_path: Path, content: str | None, caplog):
    service_file = tmp_path / "service.json"
    if content is not None:
        service_file.write_text(content, encoding="utf-8")
    caplog.set_level(logging.DEBUG)
    with pytest.raises(OpenCodeError) as exc_info:
        build_opencode_client(OpenCodeInstance(service_file=service_file, port=49374))
    assert exc_info.value.code == "not_configured"
    assert SECRET not in caplog.text
    assert str(service_file) not in exc_info.value.message
