from __future__ import annotations

import sqlite3
import threading
from dataclasses import replace
from datetime import datetime, timedelta, timezone
from pathlib import Path
from typing import Any

import pytest
from fastapi.testclient import TestClient
from starlette.websockets import WebSocketDisconnect

from conftest import FAST_HASHER
from notif_helpers import clone_snapshot, healthy_snapshot, service_item
from whisperrig.app import create_app
from whisperrig.ws_client import build_parser, ws_url

TZ = timezone(timedelta(hours=7))


class FakeDashboard:
    def snapshot(self) -> dict[str, Any]:
        return healthy_snapshot()


class MutableClock:
    def __init__(self, moment: datetime) -> None:
        self.moment = moment

    def __call__(self) -> datetime:
        return self.moment


def _make_app(settings, dashboard: Any | None = None, clock: Any | None = None):
    app = create_app(
        settings,
        password_hasher=FAST_HASHER,
        dashboard=dashboard or FakeDashboard(),
        notification_clock=clock,
    )
    app.state.auth.create_user("kate", "correct-horse-battery")
    app.state.auth.create_user("stepan", "another-secret-password")
    return app


def _android_login(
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


def test_notification_settings_api_auth_csrf_defaults_and_validation(settings):
    app = _make_app(replace(settings, notifications_interval_seconds=0))
    with TestClient(app) as client:
        assert client.get("/api/v1/settings/notifications").status_code == 401
        assert client.put("/api/v1/settings/notifications", json={}).status_code == 401
        assert client.get("/api/v1/notifications").status_code == 401

        token, _device_id = _android_login(client)
        headers = _bearer(token)
        response = client.get("/api/v1/settings/notifications", headers=headers)
        assert response.status_code == 200
        body = response.json()
        assert set(body["categories"]) == {
            "opencode_reply",
            "service",
            "dispatcher",
            "agent_job",
            "backup",
            "subscription",
            "jarvis",
        }
        assert all(body["categories"].values())
        assert body["quiet_hours"]["enabled"] is False
        assert body["quiet_hours"]["start"] == "23:00"
        assert body["quiet_hours"]["end"] == "08:00"

        web_login = client.post(
            "/api/v1/auth/login",
            json={"username": "kate", "password": "correct-horse-battery", "client": "web"},
        )
        assert web_login.status_code == 200
        csrf = web_login.json()["csrf_token"]
        no_csrf = client.put(
            "/api/v1/settings/notifications",
            json={"scope": "user", "categories": {"service": False}},
        )
        assert no_csrf.status_code == 403
        assert no_csrf.json()["error"]["code"] == "csrf_failed"

        updated = client.put(
            "/api/v1/settings/notifications",
            headers={"X-CSRF-Token": csrf},
            json={
                "scope": "user",
                "categories": {"service": False},
                "quiet_hours": {"enabled": True, "start": "23:00", "end": "08:00"},
            },
        )
        assert updated.status_code == 200
        data = updated.json()
        assert data["categories"]["service"] is False
        assert data["categories"]["jarvis"] is True
        assert data["quiet_hours"]["enabled"] is True
        assert data["quiet_hours"]["source"] == "user"

        # Настройки пользователя применились и к Android-устройству.
        check = client.get("/api/v1/settings/notifications", headers=headers).json()
        assert check["categories"]["service"] is False
        assert check["quiet_hours"]["enabled"] is True

        invalid_category = client.put(
            "/api/v1/settings/notifications",
            headers=headers,
            json={"categories": {"unknown": True}},
        )
        assert invalid_category.status_code == 400
        assert invalid_category.json()["error"]["code"] == "invalid_category"

        bad_time = client.put(
            "/api/v1/settings/notifications",
            headers=headers,
            json={"quiet_hours": {"enabled": True, "start": "25:00", "end": "08:00"}},
        )
        assert bad_time.status_code == 400
        assert bad_time.json()["error"]["code"] == "invalid_time"

        same_time = client.put(
            "/api/v1/settings/notifications",
            headers=headers,
            json={"quiet_hours": {"enabled": True, "start": "08:00", "end": "08:00"}},
        )
        assert same_time.status_code == 400
        assert same_time.json()["error"]["code"] == "invalid_quiet_hours"

        history = client.get("/api/v1/notifications", headers=headers)
        assert history.status_code == 200
        assert history.json() == {"items": [], "last_event_id": None}

    with sqlite3.connect(settings.db_path) as conn:
        events = {row[0] for row in conn.execute("SELECT event FROM audit_log")}
    assert "notification_settings_changed" in events


def test_notification_settings_device_scope_override(settings):
    app = _make_app(replace(settings, notifications_interval_seconds=0))
    with TestClient(app) as client:
        token_a, device_a = _android_login(client, device_name="Телефон")
        token_b, device_b = _android_login(client, device_name="Планшет")
        headers_a = _bearer(token_a)
        headers_b = _bearer(token_b)

        response = client.put(
            "/api/v1/settings/notifications",
            headers=headers_a,
            json={"scope": "device", "categories": {"service": False}},
        )
        assert response.status_code == 200
        body_a = client.get("/api/v1/settings/notifications", headers=headers_a).json()
        body_b = client.get("/api/v1/settings/notifications", headers=headers_b).json()
        assert body_a["device_id"] == device_a
        assert body_b["device_id"] == device_b
        item_a = next(item for item in body_a["items"] if item["key"] == "service")
        item_b = next(item for item in body_b["items"] if item["key"] == "service")
        assert item_a["enabled"] is False
        assert item_a["source"] == "device"
        assert item_b["enabled"] is True
        assert item_b["source"] == "default"


def test_ws_delivers_notification_dedups_and_respects_disabled_category(settings):
    ws_settings = replace(
        settings,
        notifications_interval_seconds=0,
        dashboard_interval_seconds=10.0,
        ws_heartbeat_seconds=10.0,
        ws_client_timeout_seconds=5.0,
    )
    app = _make_app(ws_settings)
    with TestClient(app) as client:
        token, _device_id = _android_login(client)
        headers = _bearer(token)
        with client.websocket_connect("/api/v1/ws", headers=headers) as ws:
            first = ws.receive_json()
            assert first["type"] == "dashboard"

            created = app.state.notifications.publish(
                category="service",
                title="Сервис недоступен",
                body="Джарвис упал",
                dedup_key="service:jarvis:test:1",
                user_id=1,
                data={"unit": "jarvis-voice"},
            )
            assert len(created) == 1
            assert created[0]["status"] == "pending"
            message = _receive_type(ws, "notification")
            assert message["id"] == created[0]["event_id"]
            assert message["category"] == "service"
            assert message["kind"] == "alert"
            assert message["severity"] == "critical"
            assert message["title"] == "Сервис недоступен"
            assert message["body"] == "Джарвис упал"
            assert message["data"] == {"unit": "jarvis-voice"}

            history = client.get("/api/v1/notifications", headers=headers).json()
            assert history["last_event_id"] == created[0]["event_id"]
            assert history["items"][0]["severity"] == "critical"
            assert history["items"][0]["delivered"] is True
            assert history["items"][0]["status"] == "delivered"

            duplicate = app.state.notifications.publish(
                category="service",
                title="Сервис недоступен",
                body="Джарвис упал",
                dedup_key="service:jarvis:test:1",
                user_id=1,
            )
            assert duplicate == []
            seen = _ping_barrier(ws)
            assert all(item["type"] != "notification" for item in seen)

            disable = client.put(
                "/api/v1/settings/notifications",
                headers=headers,
                json={"scope": "device", "categories": {"service": False}},
            )
            assert disable.status_code == 200
            suppressed = app.state.notifications.publish(
                category="service",
                title="Контейнер остановлен",
                body="Контейнер youtrack: exited",
                dedup_key="container:youtrack:test:2",
                user_id=1,
            )
            assert len(suppressed) == 1
            assert suppressed[0]["status"] == "suppressed"
            assert suppressed[0]["reason"] == "category_disabled"
            seen = _ping_barrier(ws)
            assert all(item["type"] != "notification" for item in seen)

            items = client.get("/api/v1/notifications", headers=headers).json()["items"]
            by_id = {item["id"]: item for item in items}
            assert by_id[suppressed[0]["event_id"]]["status"] == "suppressed"
            assert by_id[suppressed[0]["event_id"]]["reason"] == "category_disabled"


def test_ws_quiet_hours_suppress_delivery(settings):
    clock = MutableClock(datetime(2026, 12, 27, 23, 30, tzinfo=TZ))
    ws_settings = replace(
        settings,
        notifications_interval_seconds=0,
        dashboard_interval_seconds=10.0,
        ws_heartbeat_seconds=10.0,
        ws_client_timeout_seconds=5.0,
    )
    app = _make_app(ws_settings, clock=clock)
    with TestClient(app) as client:
        token, _device_id = _android_login(client)
        headers = _bearer(token)
        quiet = client.put(
            "/api/v1/settings/notifications",
            headers=headers,
            json={
                "scope": "user",
                "quiet_hours": {"enabled": True, "start": "23:00", "end": "08:00"},
            },
        )
        assert quiet.status_code == 200
        with client.websocket_connect("/api/v1/ws", headers=headers) as ws:
            assert ws.receive_json()["type"] == "dashboard"
            night = app.state.notifications.publish(
                category="service",
                title="Сервис недоступен",
                body="Джарвис упал",
                dedup_key="service:jarvis:night:1",
                user_id=1,
            )
            assert len(night) == 1
            assert night[0]["status"] == "suppressed"
            assert night[0]["reason"] == "quiet_hours"
            seen = _ping_barrier(ws)
            assert all(item["type"] != "notification" for item in seen)

            clock.moment = datetime(2026, 12, 28, 12, 0, tzinfo=TZ)
            day = app.state.notifications.publish(
                category="service",
                title="Сервис недоступен",
                body="Джарвис упал",
                dedup_key="service:jarvis:day:2",
                user_id=1,
            )
            assert len(day) == 1
            assert day[0]["status"] == "pending"
            message = _receive_type(ws, "notification")
            assert message["id"] == day[0]["event_id"]
            assert message["title"] == "Сервис недоступен"

            items = client.get("/api/v1/notifications", headers=headers).json()["items"]
            by_id = {item["id"]: item for item in items}
            assert by_id[night[0]["event_id"]]["reason"] == "quiet_hours"
            assert by_id[day[0]["event_id"]]["status"] == "delivered"


def test_ws_reconnect_redelivers_missed_events_without_duplicates(settings):
    ws_settings = replace(
        settings,
        notifications_interval_seconds=0,
        dashboard_interval_seconds=10.0,
        ws_heartbeat_seconds=10.0,
        ws_client_timeout_seconds=5.0,
    )
    app = _make_app(ws_settings)
    with TestClient(app) as client:
        token, _device_id = _android_login(client)
        headers = _bearer(token)
        with client.websocket_connect("/api/v1/ws", headers=headers) as ws:
            assert ws.receive_json()["type"] == "dashboard"
            first = app.state.notifications.publish(
                category="dispatcher",
                title="Ошибка диспетчера",
                body="таймаут YouTrack",
                dedup_key="dispatcher:error:1",
                user_id=1,
            )[0]
            message1 = _receive_type(ws, "notification")
            assert message1["id"] == first["event_id"]

        missed = app.state.notifications.publish(
            category="service",
            title="Контейнер остановлен",
            body="Контейнер youtrack: exited",
            dedup_key="container:youtrack:missed",
            user_id=1,
        )[0]
        assert missed["status"] == "pending"

        uri = f"/api/v1/ws?last_event_id={message1['id']}"
        with client.websocket_connect(uri, headers=headers) as ws:
            message2 = _receive_type(ws, "notification")
            assert message2["id"] == missed["event_id"]
            assert message2["category"] == "service"

            live = app.state.notifications.publish(
                category="jarvis",
                title="Проблема Джарвиса",
                body="Джарвис: упал",
                dedup_key="jarvis:down:1",
                user_id=1,
            )[0]
            message3 = _receive_type(ws, "notification")
            assert message3["id"] == live["event_id"]
            assert message3["category"] == "jarvis"

        uri = f"/api/v1/ws?last_event_id={live['event_id']}"
        with client.websocket_connect(uri, headers=headers) as ws:
            assert ws.receive_json()["type"] == "dashboard"
            seen = _ping_barrier(ws)
            assert all(item["type"] != "notification" for item in seen)

            duplicate = app.state.notifications.publish(
                category="service",
                title="Контейнер остановлен",
                body="Контейнер youtrack: exited",
                dedup_key="container:youtrack:missed",
                user_id=1,
            )
            assert duplicate == []
            seen = _ping_barrier(ws)
            assert all(item["type"] != "notification" for item in seen)

        items = client.get("/api/v1/notifications", headers=headers).json()["items"]
        assert len(items) == 3
        assert all(item["delivered"] is True for item in items)


def test_ws_simulated_service_and_container_failure(settings):
    ws_settings = replace(
        settings,
        notifications_interval_seconds=0,
        dashboard_interval_seconds=10.0,
        ws_heartbeat_seconds=10.0,
        ws_client_timeout_seconds=5.0,
    )
    app = _make_app(ws_settings)
    snapshot = healthy_snapshot()
    assert app.state.notifications.evaluate_snapshot(snapshot) == []
    with TestClient(app) as client:
        token, _device_id = _android_login(client)
        headers = _bearer(token)
        with client.websocket_connect("/api/v1/ws", headers=headers) as ws:
            assert ws.receive_json()["type"] == "dashboard"

            service_down = clone_snapshot(snapshot)
            jarvis = service_item(service_down, "jarvis-voice")
            jarvis["active"] = False
            jarvis["state"] = "failed"
            jarvis["error"] = "failed"
            created = app.state.notifications.evaluate_snapshot(service_down)
            assert len(created) == 1
            message = _receive_type(ws, "notification")
            assert message["id"] == created[0]["event_id"]
            assert message["category"] == "service"
            assert message["severity"] == "critical"
            assert message["title"] == "Сервис недоступен"
            assert message["data"]["unit"] == "jarvis-voice"

            container_down = clone_snapshot(service_down)
            container = container_down["docker"]["containers"][0]
            container["state"] = "exited"
            container["status"] = "Exited (1)"
            created = app.state.notifications.evaluate_snapshot(container_down)
            assert len(created) == 1
            message = _receive_type(ws, "notification")
            assert message["id"] == created[0]["event_id"]
            assert message["title"] == "Контейнер остановлен"
            assert message["data"]["container"] == "youtrack"


def test_ws_rejects_invalid_last_event_id(settings):
    ws_settings = replace(settings, notifications_interval_seconds=0)
    app = _make_app(ws_settings)
    with TestClient(app) as client:
        token, _device_id = _android_login(client)
        for raw in ("abc", "²", "9" * 30, "9223372036854775808"):
            with (
                client.websocket_connect(
                    f"/api/v1/ws?last_event_id={raw}",
                    headers=_bearer(token),
                ) as ws,
                pytest.raises(WebSocketDisconnect) as exc_info,
            ):
                ws.receive_json()
            assert exc_info.value.code == 4400


def test_ws_latest_connection_receives_event_instead_of_old(settings):
    ws_settings = replace(
        settings,
        notifications_interval_seconds=0,
        dashboard_interval_seconds=10.0,
        ws_heartbeat_seconds=10.0,
        ws_client_timeout_seconds=5.0,
    )
    app = _make_app(ws_settings)
    with TestClient(app) as client:
        token, _device_id = _android_login(client)
        headers = _bearer(token)
        with (
            client.websocket_connect("/api/v1/ws", headers=headers) as ws1,
            client.websocket_connect("/api/v1/ws", headers=headers) as ws2,
        ):
            assert ws1.receive_json()["type"] == "dashboard"
            assert ws2.receive_json()["type"] == "dashboard"
            created = app.state.notifications.publish(
                category="service",
                title="Сервис недоступен",
                body="сервис упал",
                dedup_key="service:ws-latest:1",
                user_id=1,
            )[0]
            message = _receive_type(ws2, "notification")
            assert message["id"] == created["event_id"]
            seen = _ping_barrier(ws1)
            assert all(item["type"] != "notification" for item in seen)


def test_ws_two_connections_same_device_no_duplicate_delivery(settings):
    ws_settings = replace(
        settings,
        notifications_interval_seconds=0,
        dashboard_interval_seconds=10.0,
        ws_heartbeat_seconds=10.0,
        ws_client_timeout_seconds=5.0,
    )
    app = _make_app(ws_settings)
    with TestClient(app) as client:
        token, _device_id = _android_login(client)
        headers = _bearer(token)
        with (
            client.websocket_connect("/api/v1/ws", headers=headers) as ws1,
            client.websocket_connect("/api/v1/ws", headers=headers) as ws2,
        ):
            assert ws1.receive_json()["type"] == "dashboard"
            assert ws2.receive_json()["type"] == "dashboard"
            expected: list[int] = []
            received: list[dict[str, Any]] = []
            for index in range(4):
                created = app.state.notifications.publish(
                    category="service",
                    title="Сервис недоступен",
                    body=f"сервис {index} упал",
                    dedup_key=f"service:ws-duplicate:{index}",
                    user_id=1,
                )[0]
                expected.append(created["event_id"])
                for ws in (ws1, ws2):
                    for message in _ping_barrier(ws):
                        if message.get("type") == "notification":
                            received.append(message)
            ids = [item["id"] for item in received]
            assert sorted(ids) == sorted(expected)


def test_notifications_last_event_id_cursor_counts_only_delivered(settings):
    ws_settings = replace(
        settings,
        notifications_interval_seconds=0,
        dashboard_interval_seconds=10.0,
        ws_heartbeat_seconds=10.0,
        ws_client_timeout_seconds=5.0,
    )
    app = _make_app(ws_settings)
    with TestClient(app) as client:
        token, _device_id = _android_login(client)
        headers = _bearer(token)
        pending = app.state.notifications.publish(
            category="service",
            title="Сервис недоступен",
            body="Джарвис упал",
            dedup_key="service:cursor:pending",
            user_id=1,
        )[0]
        disable = client.put(
            "/api/v1/settings/notifications",
            headers=headers,
            json={"scope": "device", "categories": {"backup": False}},
        )
        assert disable.status_code == 200
        suppressed = app.state.notifications.publish(
            category="backup",
            title="Пропущенный бэкап PostgreSQL",
            body="Бэкап: 5 дн назад",
            dedup_key="backup:cursor:suppressed",
            user_id=1,
        )[0]
        assert suppressed["event_id"] > pending["event_id"]
        assert suppressed["status"] == "suppressed"

        before = client.get("/api/v1/notifications", headers=headers).json()
        assert [item["id"] for item in before["items"]] == [
            suppressed["event_id"],
            pending["event_id"],
        ]
        assert before["last_event_id"] is None

        with client.websocket_connect("/api/v1/ws", headers=headers) as ws:
            message = _receive_type(ws, "notification")
            assert message["id"] == pending["event_id"]

        after = client.get("/api/v1/notifications", headers=headers).json()
        assert after["items"][0]["id"] == suppressed["event_id"]
        assert after["last_event_id"] == pending["event_id"]
        with client.websocket_connect(
            f"/api/v1/ws?last_event_id={after['last_event_id']}",
            headers=headers,
        ) as ws:
            assert ws.receive_json()["type"] == "dashboard"
            seen = _ping_barrier(ws)
            assert all(item["type"] != "notification" for item in seen)


def test_notification_monitor_polls_dashboard(settings):
    class RecordingDashboard:
        def __init__(self) -> None:
            self.calls = 0
            self.called = threading.Event()

        def snapshot(self) -> dict[str, Any]:
            self.calls += 1
            self.called.set()
            return healthy_snapshot()

    dashboard = RecordingDashboard()
    monitor_settings = replace(
        settings,
        notifications_interval_seconds=0.02,
        dashboard_interval_seconds=10.0,
    )
    app = _make_app(monitor_settings, dashboard=dashboard)
    with TestClient(app):
        assert dashboard.called.wait(2.0), "Монитор уведомлений не опросил дашборд"
    assert dashboard.calls >= 1


def test_ws_client_url_and_token_file(tmp_path: Path):
    assert ws_url("ws://127.0.0.1:8787/api/v1/ws") == "ws://127.0.0.1:8787/api/v1/ws"
    assert ws_url("http://127.0.0.1:8787/api/v1/ws", 7) == "ws://127.0.0.1:8787/api/v1/ws?last_event_id=7"
    assert (
        ws_url("https://example.test/api/v1/ws?foo=1", 3)
        == "wss://example.test/api/v1/ws?foo=1&last_event_id=3"
    )
    args = build_parser().parse_args(
        ["--url", "ws://example.test/api/v1/ws", "--token-file", str(tmp_path / "tok")]
    )
    (tmp_path / "tok").write_text("secret-token\n", encoding="utf-8")
    from whisperrig.ws_client import _read_token

    assert _read_token(args) == "secret-token"
