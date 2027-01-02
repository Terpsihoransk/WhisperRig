from __future__ import annotations

import base64
import json
from dataclasses import replace
from datetime import datetime, timedelta, timezone
from typing import Any

from fastapi.testclient import TestClient

from conftest import FAST_HASHER
from notif_helpers import healthy_snapshot
from whisperrig.app import create_app

TZ = timezone(timedelta(hours=7))
LOOPBACK = ("127.0.0.1", 50000)


class FakeDashboard:
    def snapshot(self) -> dict[str, Any]:
        return healthy_snapshot()


class MutableClock:
    def __init__(self, moment: datetime) -> None:
        self.moment = moment

    def __call__(self) -> datetime:
        return self.moment


def _make_app(settings, tmp_path, *, clock: Any | None = None):
    token_file = tmp_path / "jarvis_token"
    token_file.write_text("jarvis-secret-token", encoding="utf-8")
    token_file.chmod(0o600)
    app = create_app(
        replace(
            settings,
            notifications_interval_seconds=0,
            dashboard_interval_seconds=10.0,
            ws_heartbeat_seconds=10.0,
            ws_client_timeout_seconds=5.0,
            jarvis_token_file=token_file,
        ),
        password_hasher=FAST_HASHER,
        dashboard=FakeDashboard(),
        notification_clock=clock,
    )
    app.state.auth.create_user("kate", "correct-horse-battery")
    app.state.auth.create_user("stepan", "another-secret-password")
    return app


def _login(client: TestClient, username: str, *, kind: str = "android") -> tuple[str, int]:
    password = "correct-horse-battery" if username == "kate" else "another-secret-password"
    response = client.post(
        "/api/v1/auth/login",
        json={"username": username, "password": password, "client": kind, "device_name": "Устройство"},
    )
    assert response.status_code == 200
    body = response.json()
    return body["token"], int(body["device"]["id"])


def _bearer(token: str) -> dict[str, str]:
    return {"Authorization": f"Bearer {token}"}


def _internal(token: str = "jarvis-secret-token") -> dict[str, str]:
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


def test_internal_call_requires_loopback_and_jarvis_token(settings, tmp_path):
    app = _make_app(settings, tmp_path)
    payload = {"from": "kate", "to": "stepan", "phrase": "Стёпа, Катя просит, чтобы ты взял трубку."}
    with TestClient(app) as remote:
        assert remote.post("/api/v1/internal/calls", json=payload).status_code == 403
        assert remote.get("/api/v1/internal/calls/1").status_code == 403
    with TestClient(app, client=LOOPBACK) as local:
        assert local.post("/api/v1/internal/calls", json=payload).status_code == 401
        assert (
            local.post("/api/v1/internal/calls", json=payload, headers=_internal("wrong")).status_code == 401
        )
        created = local.post("/api/v1/internal/calls", json=payload, headers=_internal())
        assert created.status_code == 201
        body = created.json()
        assert set(body) >= {"id", "from", "to", "phrase", "expires_at"}
        assert body["from"] == "kate"
        assert body["to"] == "stepan"
        assert body["phrase"] == payload["phrase"]
        assert body["expires_at"].endswith("Z")
        assert body["devices_online"] is False
        state = local.get(f"/api/v1/internal/calls/{body['id']}", headers=_internal())
        assert state.status_code == 200
        assert state.json()["state"] == "ringing"


def test_call_delivery_audio_ack_and_audit(settings, tmp_path):
    app = _make_app(settings, tmp_path)
    audio = b"RIFF-fake-wav-bytes"
    with TestClient(app, client=LOOPBACK) as client:
        kate_token, _ = _login(client, "kate")
        stepan_token, _ = _login(client, "stepan")
        kate_headers = _bearer(kate_token)
        stepan_headers = _bearer(stepan_token)

        # Отключаем все категории и включаем тихие часы: вызов всё равно должен дойти.
        disabled = client.put(
            "/api/v1/settings/notifications",
            headers=stepan_headers,
            json={
                "scope": "user",
                "categories": {
                    "opencode_reply": False,
                    "service": False,
                    "dispatcher": False,
                    "agent_job": False,
                    "backup": False,
                    "subscription": False,
                    "jarvis": False,
                },
                "quiet_hours": {"enabled": True, "start": "00:00", "end": "23:59"},
            },
        )
        assert disabled.status_code == 200
        assert "call" not in disabled.json()["categories"]

        with (
            client.websocket_connect("/api/v1/ws", headers=stepan_headers) as stepan_ws,
            client.websocket_connect("/api/v1/ws", headers=kate_headers) as kate_ws,
        ):
            assert stepan_ws.receive_json()["type"] == "dashboard"
            assert kate_ws.receive_json()["type"] == "dashboard"
            phrase = "Стёпа, Катя просит, чтобы ты взял трубку."
            response = client.post(
                "/api/v1/internal/calls",
                headers=_internal(),
                json={
                    "from": "kate",
                    "to": "stepan",
                    "phrase": phrase,
                    "audio_wav_base64": base64.b64encode(audio).decode("ascii"),
                },
            )
            assert response.status_code == 201
            created = response.json()
            call_id = created["id"]
            assert created["devices_online"] is True

            message = _receive_type(stepan_ws, "notification")
            assert message["category"] == "call"
            assert message["severity"] == "critical"
            assert message["kind"] == "alert"
            assert message["body"] == phrase
            data = message["data"]
            assert data["call_id"] == call_id
            assert data["from"] == "kate"
            assert data["to"] == "stepan"
            assert data["phrase"] == phrase
            assert data["has_audio"] is True
            assert data["expires_at"] == created["expires_at"]

            kate_seen = _ping_barrier(kate_ws)
            assert all(item["type"] != "notification" for item in kate_seen)

            audio_response = client.get(f"/api/v1/calls/{call_id}/audio.wav", headers=stepan_headers)
            assert audio_response.status_code == 200
            assert audio_response.headers["content-type"].startswith("audio/wav")
            assert audio_response.content == audio
            assert client.get(f"/api/v1/calls/{call_id}/audio.wav", headers=kate_headers).status_code == 403

            forbidden = client.post(
                f"/api/v1/calls/{call_id}/ack", headers=kate_headers, json={"action": "accept"}
            )
            assert forbidden.status_code == 403
            accepted = client.post(
                f"/api/v1/calls/{call_id}/ack", headers=stepan_headers, json={"action": "accept"}
            )
            assert accepted.status_code == 200
            assert accepted.json()["state"] == "accepted"
            call_state = _receive_type(stepan_ws, "call_state")
            assert call_state["call_id"] == call_id
            assert call_state["state"] == "accepted"
            repeat = client.post(
                f"/api/v1/calls/{call_id}/ack", headers=stepan_headers, json={"action": "decline"}
            )
            assert repeat.status_code == 409
            assert repeat.json()["error"]["code"] == "call_not_ringing"

        with app.state.db.connect() as conn:
            audit_rows = conn.execute(
                "SELECT event, details FROM audit_log WHERE event LIKE 'call_%' ORDER BY id"
            ).fetchall()
        events = [row["event"] for row in audit_rows]
        assert events == ["call_started", "call_acked"]
        audit_text = json.dumps([row["details"] for row in audit_rows], ensure_ascii=False)
        assert "RIFF-fake-wav-bytes" not in audit_text
        assert "jarvis-secret-token" not in audit_text
        assert phrase not in audit_text


def test_decline_broadcasts_state_and_audits(settings, tmp_path):
    app = _make_app(settings, tmp_path)
    with TestClient(app, client=LOOPBACK) as client:
        _login(client, "stepan")
        kate_token, _ = _login(client, "kate")
        with client.websocket_connect("/api/v1/ws", headers=_bearer(kate_token)) as ws:
            assert ws.receive_json()["type"] == "dashboard"
            created = client.post(
                "/api/v1/internal/calls",
                headers=_internal(),
                json={"from": "stepan", "to": "kate", "phrase": "Катя, Стёпа просит, чтобы ты взяла трубку."},
            ).json()
            notification = _receive_type(ws, "notification")
            assert notification["category"] == "call"
            declined = client.post(
                f"/api/v1/calls/{created['id']}/ack",
                headers=_bearer(kate_token),
                json={"action": "decline"},
            )
            assert declined.status_code == 200
            assert declined.json()["state"] == "declined"
            call_state = _receive_type(ws, "call_state")
            assert call_state["call_id"] == created["id"]
            assert call_state["state"] == "declined"
        with app.state.db.connect() as conn:
            events = [
                row["event"]
                for row in conn.execute(
                    "SELECT event FROM audit_log WHERE event LIKE 'call_%' ORDER BY id"
                ).fetchall()
            ]
        assert events == ["call_started", "call_declined"]


def test_call_state_reaches_every_connection_of_device(settings, tmp_path):
    app = _make_app(settings, tmp_path)
    with TestClient(app, client=LOOPBACK) as client:
        stepan_token, _ = _login(client, "stepan")
        headers = _bearer(stepan_token)
        with (
            client.websocket_connect("/api/v1/ws", headers=headers) as service_ws,
            client.websocket_connect("/api/v1/ws", headers=headers) as dashboard_ws,
        ):
            assert service_ws.receive_json()["type"] == "dashboard"
            assert dashboard_ws.receive_json()["type"] == "dashboard"
            created = client.post(
                "/api/v1/internal/calls",
                headers=_internal(),
                json={"from": "kate", "to": "stepan", "phrase": "Стёпа, Катя просит, чтобы ты взял трубку."},
            )
            call_id = created.json()["id"]
            # Событие забирает последнее подключение (дашборд), сервисное в это время
            # не считается актуальным, но call_state должен дойти до обоих.
            _receive_type(dashboard_ws, "notification")
            accepted = client.post(f"/api/v1/calls/{call_id}/ack", headers=headers, json={"action": "accept"})
            assert accepted.status_code == 200
            assert _receive_type(service_ws, "call_state")["state"] == "accepted"
            assert _receive_type(dashboard_ws, "call_state")["state"] == "accepted"


def test_devices_online_counts_only_android_connections(settings, tmp_path):
    app = _make_app(settings, tmp_path)
    with TestClient(app, client=LOOPBACK) as client:
        login = app.state.auth.login("stepan", "another-secret-password", "Браузер", "web")
        assert login is not None
        web_token = login[1]["token"]
        with client.websocket_connect("/api/v1/ws", headers=_bearer(web_token)) as ws:
            assert ws.receive_json()["type"] == "dashboard"
            created = client.post(
                "/api/v1/internal/calls",
                headers=_internal(),
                json={"from": "kate", "to": "stepan", "phrase": "Стёпа, Катя просит, чтобы ты взял трубку."},
            )
            assert created.status_code == 201
            assert created.json()["devices_online"] is False
            _receive_type(ws, "notification")


def test_same_caller_updates_call_self_rejected_and_busy_for_other_caller(settings, tmp_path):
    app = _make_app(settings, tmp_path)
    with TestClient(app, client=LOOPBACK) as client:
        _login(client, "kate")
        _login(client, "stepan")
        first = client.post(
            "/api/v1/internal/calls",
            headers=_internal(),
            json={"from": "kate", "to": "stepan", "phrase": "Стёпа, Катя просит, чтобы ты взял трубку."},
        )
        assert first.status_code == 201
        call_id = first.json()["id"]
        second = client.post(
            "/api/v1/internal/calls",
            headers=_internal(),
            json={"from": "kate", "to": "stepan", "phrase": "Стёпа, Катя просит, чтобы ты взял трубку."},
        )
        assert second.status_code == 201
        assert second.json()["id"] == call_id

        self_call = client.post(
            "/api/v1/internal/calls",
            headers=_internal(),
            json={"from": "kate", "to": "kate", "phrase": "Катя, Катя просит."},
        )
        assert self_call.status_code == 400
        assert self_call.json()["error"]["code"] == "call_self"

        with app.state.db.connect() as conn:
            conn.execute("UPDATE calls SET caller = 'other' WHERE id = ?", (call_id,))
        busy = client.post(
            "/api/v1/internal/calls",
            headers=_internal(),
            json={"from": "kate", "to": "stepan", "phrase": "Стёпа, Катя просит, чтобы ты взял трубку."},
        )
        assert busy.status_code == 409
        assert busy.json()["error"]["code"] == "call_busy"


def test_expired_call_suppresses_pending_delivery_after_reconnect(settings, tmp_path):
    clock = MutableClock(datetime(2026, 12, 28, 12, 0, tzinfo=TZ))
    app = _make_app(settings, tmp_path, clock=clock)
    with TestClient(app, client=LOOPBACK) as client:
        kate_token, _ = _login(client, "kate")
        stepan_token, _ = _login(client, "stepan")
        created = client.post(
            "/api/v1/internal/calls",
            headers=_internal(),
            json={"from": "kate", "to": "stepan", "phrase": "Стёпа, Катя просит, чтобы ты взял трубку."},
        )
        assert created.status_code == 201
        call_id = created.json()["id"]
        expires_at = datetime.fromisoformat(created.json()["expires_at"])

        clock.moment = expires_at + timedelta(seconds=1)
        state = client.get(f"/api/v1/internal/calls/{call_id}", headers=_internal())
        assert state.status_code == 200
        assert state.json()["state"] == "expired"

        with client.websocket_connect("/api/v1/ws", headers=_bearer(stepan_token)) as ws:
            assert ws.receive_json()["type"] == "dashboard"
            seen = _ping_barrier(ws)
            assert all(item["type"] != "notification" for item in seen)

        late = client.post(
            f"/api/v1/calls/{call_id}/ack",
            headers=_bearer(stepan_token),
            json={"action": "accept"},
        )
        assert late.status_code == 409
        assert (
            client.get(f"/api/v1/calls/{call_id}/audio.wav", headers=_bearer(stepan_token)).status_code == 404
        )
        with app.state.db.connect() as conn:
            events = [
                row["event"]
                for row in conn.execute(
                    "SELECT event FROM audit_log WHERE event LIKE 'call_%' ORDER BY id"
                ).fetchall()
            ]
            suppressed = conn.execute(
                "SELECT status, reason FROM notification_deliveries "
                "WHERE event_id = (SELECT id FROM notification_events WHERE category = 'call')"
            ).fetchone()
        assert events == ["call_started", "call_expired"]
        assert suppressed["status"] == "suppressed"
        assert suppressed["reason"] == "call_ended"
