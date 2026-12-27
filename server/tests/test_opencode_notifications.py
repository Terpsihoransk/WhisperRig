from __future__ import annotations

import json
import queue
import sqlite3
import threading
from dataclasses import replace
from datetime import datetime, timedelta, timezone
from pathlib import Path
from typing import Any

from fastapi.testclient import TestClient

from conftest import FAST_HASHER
from whisperrig.app import create_app
from whisperrig.db import MIGRATIONS, Database

TZ = timezone(timedelta(hours=7))


class MutableClock:
    def __init__(self, moment: datetime) -> None:
        self.moment = moment

    def __call__(self) -> datetime:
        return self.moment


class FakeStreamClient:
    """Фейковый клиент экземпляра: события подаются в очередь как из SSE OpenCode."""

    def __init__(
        self,
        *,
        port: int = 49374,
        sessions: list[dict[str, Any]] | None = None,
    ) -> None:
        self.port = port
        self.sessions = sessions or []
        self.calls: list[Any] = []
        self.queue: queue.Queue[dict[str, Any] | None] = queue.Queue()
        self.processed = threading.Event()

    def list_sessions(self, project_id: str | None = None) -> list[dict[str, Any]]:
        self.calls.append(("list_sessions", project_id))
        return [
            dict(session)
            for session in self.sessions
            if project_id is None or session["project_id"] == project_id
        ]

    def stream_events(self, types: Any = None):
        self.calls.append(("stream_events", types))
        while True:
            event = self.queue.get()
            if event is None:
                return
            if types is None or event.get("type") in types or event.get("type") == "heartbeat":
                yield event
                # Наблюдатель уже обработал событие, когда запросил следующее.
                self.processed.set()

    def push(self, event: dict[str, Any]) -> None:
        self.processed.clear()
        self.queue.put(event)

    def stop(self) -> None:
        self.queue.put(None)


def _make_app(settings: Any, factory: Any, clock: Any = None):
    app = create_app(
        settings,
        password_hasher=FAST_HASHER,
        opencode_factory=factory,
        notification_clock=clock,
    )
    app.state.auth.create_user("kate", "correct-horse-battery")
    app.state.auth.create_user("stepan", "another-secret-password")
    return app


def _login_android(
    client: TestClient,
    username: str = "kate",
    device_name: str = "Телефон",
) -> tuple[str, int]:
    password = "correct-horse-battery" if username == "kate" else "another-secret-password"
    response = client.post(
        "/api/v1/auth/login",
        json={
            "username": username,
            "password": password,
            "client": "android",
            "device_name": device_name,
        },
    )
    assert response.status_code == 200
    body = response.json()
    return body["token"], int(body["device"]["id"])


def _bearer(token: str) -> dict[str, str]:
    return {"Authorization": f"Bearer {token}"}


def _push_and_wait(fake: FakeStreamClient, event: dict[str, Any]) -> None:
    fake.push(event)
    assert fake.processed.wait(timeout=5.0), f"Наблюдатель не обработал {event['type']}"


def _receive_type(ws: Any, expected: str, limit: int = 50) -> dict[str, Any]:
    seen: list[str | None] = []
    for _ in range(limit):
        message = ws.receive_json()
        seen.append(message.get("type"))
        if message.get("type") == expected:
            return message
    raise AssertionError(f"Не дождались сообщения типа {expected}, получено: {seen}")


def _ping_barrier(ws: Any) -> list[dict[str, Any]]:
    ws.send_json({"type": "ping"})
    seen: list[dict[str, Any]] = []
    for _ in range(50):
        message = ws.receive_json()
        seen.append(message)
        if message.get("type") == "pong":
            return seen
    raise AssertionError("Не дождались pong")


def test_subscription_api_is_per_device_and_requires_csrf(settings):
    fake = FakeStreamClient(
        port=49374,
        sessions=[
            {"id": "ses_1", "project_id": "p_1", "title": "Первая"},
            {"id": "ses_web", "project_id": "p_1", "title": "Веб"},
        ],
    )
    app = _make_app(
        replace(
            settings,
            notifications_interval_seconds=0,
            opencode_watch_retry_seconds=60.0,
        ),
        lambda username: fake,
    )
    with TestClient(app) as client:
        assert client.put("/api/v1/opencode/sessions/ses_1/subscription").status_code == 401
        assert client.get("/api/v1/opencode/subscriptions").status_code == 401
        token_a, device_a = _login_android(client, device_name="Телефон")
        token_b, device_b = _login_android(client, device_name="Планшет")
        headers_a = _bearer(token_a)
        headers_b = _bearer(token_b)

        invalid = client.put("/api/v1/opencode/sessions/not-a-session/subscription", headers=headers_a)
        assert invalid.status_code == 404
        assert invalid.json()["error"]["code"] == "opencode_not_found"

        first = client.put("/api/v1/opencode/sessions/ses_1/subscription", headers=headers_a)
        assert first.status_code == 200
        body = first.json()
        assert body["session_id"] == "ses_1"
        assert body["subscribed"] is True
        assert body["created_at"]
        repeated = client.put("/api/v1/opencode/sessions/ses_1/subscription", headers=headers_a)
        assert repeated.status_code == 200
        assert repeated.json()["created_at"] == body["created_at"]

        subs_a = client.get("/api/v1/opencode/subscriptions", headers=headers_a).json()
        assert [item["session_id"] for item in subs_a["subscriptions"]] == ["ses_1"]
        assert client.get("/api/v1/opencode/subscriptions", headers=headers_b).json() == {"subscriptions": []}

        sessions_a = client.get(
            "/api/v1/opencode/sessions", params={"project_id": "p_1"}, headers=headers_a
        ).json()["sessions"]
        assert {item["id"]: item["subscribed"] for item in sessions_a} == {
            "ses_1": True,
            "ses_web": False,
        }
        sessions_b = client.get(
            "/api/v1/opencode/sessions", params={"project_id": "p_1"}, headers=headers_b
        ).json()["sessions"]
        assert all(item["subscribed"] is False for item in sessions_b)

        web_login = client.post(
            "/api/v1/auth/login",
            json={"username": "kate", "password": "correct-horse-battery", "client": "web"},
        )
        assert web_login.status_code == 200
        csrf = web_login.json()["csrf_token"]
        no_csrf = client.put("/api/v1/opencode/sessions/ses_web/subscription")
        assert no_csrf.status_code == 403
        assert no_csrf.json()["error"]["code"] == "csrf_failed"
        with_csrf = client.put(
            "/api/v1/opencode/sessions/ses_web/subscription",
            headers={"X-CSRF-Token": csrf},
        )
        assert with_csrf.status_code == 200
        web_sessions = client.get("/api/v1/opencode/sessions", params={"project_id": "p_1"}).json()[
            "sessions"
        ]
        assert {item["id"]: item["subscribed"] for item in web_sessions} == {
            "ses_1": False,
            "ses_web": True,
        }
        removed = client.delete(
            "/api/v1/opencode/sessions/ses_web/subscription",
            headers={"X-CSRF-Token": csrf},
        )
        assert removed.status_code == 200
        assert removed.json() == {"session_id": "ses_web", "subscribed": False}
        assert client.get("/api/v1/opencode/subscriptions").json() == {"subscriptions": []}

        fake.stop()
    with sqlite3.connect(settings.db_path) as conn:
        events = {row[0] for row in conn.execute("SELECT event FROM audit_log")}
    assert {"opencode_session_subscribed", "opencode_session_unsubscribed"} <= events
    assert device_a != device_b


def test_fake_stream_notifies_on_completion_dedups_and_stops_after_unsubscribe(settings):
    clock = MutableClock(datetime(2026, 12, 27, 12, 0, tzinfo=TZ))
    fake_kate = FakeStreamClient(port=49374)
    fake_stepan = FakeStreamClient(port=49375)
    requested: list[str] = []

    def factory(username: str) -> FakeStreamClient:
        requested.append(username)
        if username == "kate":
            return fake_kate
        if username == "stepan":
            return fake_stepan
        raise AssertionError(f"Неожиданный пользователь {username}")

    app = _make_app(
        replace(
            settings,
            notifications_interval_seconds=0,
            dashboard_interval_seconds=10.0,
            ws_heartbeat_seconds=10.0,
            ws_client_timeout_seconds=5.0,
            opencode_watch_retry_seconds=60.0,
        ),
        factory,
        clock,
    )
    with TestClient(app) as client:
        token_a, _device_a = _login_android(client, device_name="Телефон")
        token_b, _device_b = _login_android(client, device_name="Планшет")
        token_stepan, _ = _login_android(client, "stepan", device_name="Степан")
        headers_a = _bearer(token_a)
        headers_b = _bearer(token_b)
        headers_stepan = _bearer(token_stepan)

        assert (
            client.put("/api/v1/opencode/sessions/ses_watch/subscription", headers=headers_a).status_code
            == 200
        )
        with client.websocket_connect("/api/v1/ws", headers=headers_a) as ws:
            assert ws.receive_json()["type"] == "dashboard"

            # События пользовательского сообщения уведомлений не создают.
            _push_and_wait(
                fake_kate,
                {"id": "u1", "type": "session.inbox.enqueued", "data": {"sessionID": "ses_watch"}},
            )
            _push_and_wait(
                fake_kate,
                {
                    "id": "u2",
                    "type": "session.text.delta",
                    "data": {"sessionID": "ses_watch", "delta": "секрет"},
                },
            )
            seen = _ping_barrier(ws)
            assert all(item["type"] != "notification" for item in seen)

            _push_and_wait(
                fake_kate,
                {"id": "e1", "type": "session.execution.started", "data": {"sessionID": "ses_watch"}},
            )
            seen = _ping_barrier(ws)
            assert all(item["type"] != "notification" for item in seen)

            _push_and_wait(
                fake_kate,
                {
                    "id": "e2",
                    "type": "session.execution.succeeded",
                    "data": {
                        "sessionID": "ses_watch",
                        "title": "Секретный заголовок сессии",
                        "text": "пароль=123",
                    },
                },
            )
            message = _receive_type(ws, "notification")
            assert message["category"] == "opencode_reply"
            assert message["kind"] == "alert"
            assert "ses_watch" in message["body"]
            combined = message["title"] + message["body"] + json.dumps(message["data"], ensure_ascii=False)
            assert "Секретный" not in combined
            assert "пароль" not in combined
            assert message["data"] == {"session_id": "ses_watch", "outcome": "succeeded"}

            # Повтор того же события после переподключения не дублирует уведомление.
            _push_and_wait(
                fake_kate,
                {
                    "id": "e2",
                    "type": "session.execution.succeeded",
                    "data": {"sessionID": "ses_watch"},
                },
            )
            seen = _ping_barrier(ws)
            assert all(item["type"] != "notification" for item in seen)

            items_a = client.get("/api/v1/notifications", headers=headers_a).json()["items"]
            assert len(items_a) == 1
            assert items_a[0]["delivered"] is True
            assert client.get("/api/v1/notifications", headers=headers_b).json()["items"] == []
            assert client.get("/api/v1/notifications", headers=headers_stepan).json()["items"] == []

            # Событие другой (не отслеживаемой) сессии молчит.
            _push_and_wait(
                fake_kate,
                {
                    "id": "e3",
                    "type": "session.execution.succeeded",
                    "data": {"sessionID": "ses_other"},
                },
            )
            seen = _ping_barrier(ws)
            assert all(item["type"] != "notification" for item in seen)

            # Отписка прекращает уведомления.
            unsubscribe = client.delete("/api/v1/opencode/sessions/ses_watch/subscription", headers=headers_a)
            assert unsubscribe.status_code == 200
            _push_and_wait(
                fake_kate,
                {
                    "id": "e4",
                    "type": "session.execution.succeeded",
                    "data": {"sessionID": "ses_watch"},
                },
            )
            seen = _ping_barrier(ws)
            assert all(item["type"] != "notification" for item in seen)

            # После повторной подписки приходят и ошибка, и прерывание ответа.
            assert (
                client.put("/api/v1/opencode/sessions/ses_watch/subscription", headers=headers_a).status_code
                == 200
            )
            _push_and_wait(
                fake_kate,
                {"id": "e5", "type": "session.execution.failed", "data": {"sessionID": "ses_watch"}},
            )
            failed = _receive_type(ws, "notification")
            assert failed["data"]["outcome"] == "failed"
            assert "ошибкой" in failed["body"]
            _push_and_wait(
                fake_kate,
                {
                    "id": "e6",
                    "type": "session.execution.interrupted",
                    "data": {"sessionID": "ses_watch"},
                },
            )
            interrupted = _receive_type(ws, "notification")
            assert interrupted["data"]["outcome"] == "interrupted"
            assert "прерван" in interrupted["body"]

        assert requested == ["kate"]
        assert fake_stepan.calls == []
        fake_kate.stop()
    with sqlite3.connect(settings.db_path) as conn:
        events = {row[0] for row in conn.execute("SELECT event FROM audit_log")}
    assert "opencode_session_subscribed" in events


def test_opencode_reply_respects_category_and_quiet_hours(settings):
    clock = MutableClock(datetime(2026, 12, 27, 23, 30, tzinfo=TZ))
    fake = FakeStreamClient(port=49374)
    app = _make_app(
        replace(
            settings,
            notifications_interval_seconds=0,
            dashboard_interval_seconds=10.0,
            ws_heartbeat_seconds=10.0,
            ws_client_timeout_seconds=5.0,
            opencode_watch_retry_seconds=60.0,
        ),
        lambda username: fake,
        clock,
    )
    with TestClient(app) as client:
        token, _device = _login_android(client)
        headers = _bearer(token)
        quiet = client.put(
            "/api/v1/settings/notifications",
            headers=headers,
            json={
                "scope": "device",
                "quiet_hours": {"enabled": True, "start": "23:00", "end": "08:00"},
            },
        )
        assert quiet.status_code == 200
        assert (
            client.put("/api/v1/opencode/sessions/ses_night/subscription", headers=headers).status_code == 200
        )

        _push_and_wait(
            fake,
            {"id": "n1", "type": "session.execution.succeeded", "data": {"sessionID": "ses_night"}},
        )
        items = client.get("/api/v1/notifications", headers=headers).json()["items"]
        assert len(items) == 1
        assert items[0]["category"] == "opencode_reply"
        assert items[0]["status"] == "suppressed"
        assert items[0]["reason"] == "quiet_hours"

        clock.moment = datetime(2026, 12, 28, 12, 0, tzinfo=TZ)
        disable = client.put(
            "/api/v1/settings/notifications",
            headers=headers,
            json={"scope": "device", "categories": {"opencode_reply": False}},
        )
        assert disable.status_code == 200
        _push_and_wait(
            fake,
            {"id": "n2", "type": "session.execution.succeeded", "data": {"sessionID": "ses_night"}},
        )
        items = client.get("/api/v1/notifications", headers=headers).json()["items"]
        assert len(items) == 2
        assert items[0]["status"] == "suppressed"
        assert items[0]["reason"] == "category_disabled"

        enable = client.put(
            "/api/v1/settings/notifications",
            headers=headers,
            json={"scope": "device", "categories": {"opencode_reply": True}},
        )
        assert enable.status_code == 200
        with client.websocket_connect("/api/v1/ws", headers=headers) as ws:
            assert ws.receive_json()["type"] == "dashboard"
            _push_and_wait(
                fake,
                {
                    "id": "n3",
                    "type": "session.execution.succeeded",
                    "data": {"sessionID": "ses_night"},
                },
            )
            message = _receive_type(ws, "notification")
            assert message["category"] == "opencode_reply"
            assert message["data"]["outcome"] == "succeeded"
            items = client.get("/api/v1/notifications", headers=headers).json()["items"]
            assert len(items) == 3
            assert items[0]["status"] == "delivered"
        fake.stop()


def test_migration_makes_session_subscriptions_per_device(tmp_path: Path):
    path = tmp_path / "legacy-subscriptions.db"
    now = "2026-12-27T00:00:00Z"
    with sqlite3.connect(path) as conn:
        conn.execute("CREATE TABLE schema_migrations (version INTEGER PRIMARY KEY, applied_at TEXT NOT NULL)")
        for version, statements in MIGRATIONS:
            if version != 1:
                continue
            for statement in statements:
                conn.execute(statement)
        conn.execute(
            "INSERT INTO schema_migrations(version, applied_at) VALUES (1, ?)",
            (now,),
        )
        conn.execute(
            "INSERT INTO users(id, username, password_hash, created_at, password_changed_at) "
            "VALUES (1, 'kate', 'hash', ?, ?)",
            (now, now),
        )
        conn.execute(
            "INSERT INTO devices(id, user_id, name, kind, token_hash, created_at, last_seen_at) "
            "VALUES (1, 1, 'Телефон', 'android', 'hash-1', ?, ?)",
            (now, now),
        )
        conn.execute(
            "INSERT INTO devices(id, user_id, name, kind, token_hash, created_at, last_seen_at, revoked_at) "
            "VALUES (2, 1, 'Старый', 'android', 'hash-2', ?, ?, ?)",
            (now, now, now),
        )
        conn.execute(
            "INSERT INTO session_subscriptions(user_id, session_id, created_at) VALUES (1, 'ses_1', ?)",
            (now,),
        )

    Database(path).migrate()
    with sqlite3.connect(path) as conn:
        rows = conn.execute(
            "SELECT user_id, device_id, session_id FROM session_subscriptions ORDER BY device_id"
        ).fetchall()
    assert rows == [(1, 1, "ses_1")]
