from __future__ import annotations

from dataclasses import replace
from typing import Any

import pytest
from fastapi.testclient import TestClient
from starlette.websockets import WebSocketDisconnect

from conftest import FAST_HASHER
from test_dashboard import FakeInspector
from whisperrig.app import create_app
from whisperrig.dashboard import DashboardService


class FakeDashboard:
    def __init__(self) -> None:
        self.calls = 0

    def snapshot(self) -> dict[str, Any]:
        self.calls += 1
        return {
            "generated_at": "2026-12-27T00:00:00+00:00",
            "counter": self.calls,
        }


def _make_app(settings, dashboard=None):
    if dashboard is None:
        dashboard = FakeDashboard()
    app = create_app(settings, password_hasher=FAST_HASHER, dashboard=dashboard)
    app.state.auth.create_user("kate", "correct-horse-battery")
    return app, dashboard


def _android_token(client: TestClient) -> str:
    response = client.post(
        "/api/v1/auth/login",
        json={
            "username": "kate",
            "password": "correct-horse-battery",
            "client": "android",
        },
    )
    assert response.status_code == 200
    return response.json()["token"]


def test_dashboard_requires_auth_and_returns_snapshot(settings):
    app, fake = _make_app(settings)
    with TestClient(app) as client:
        unauthorized = client.get("/api/v1/dashboard")
        assert unauthorized.status_code == 401
        assert unauthorized.json()["error"]["code"] == "unauthorized"

        token = _android_token(client)
        response = client.get("/api/v1/dashboard", headers={"Authorization": f"Bearer {token}"})
        assert response.status_code == 200
        body = response.json()
        assert "generated_at" in body
        assert "counter" in body
        assert body["counter"] == fake.calls
        assert fake.calls >= 1


def test_ws_rejects_unauthorized(settings):
    app, _dashboard = _make_app(settings)
    with (
        TestClient(app) as client,
        client.websocket_connect("/api/v1/ws") as ws,
        pytest.raises(WebSocketDisconnect) as exc_info,
    ):
        ws.receive_json()
    assert exc_info.value.code == 4401


def test_ws_initial_update_and_ping(settings):
    ws_settings = replace(
        settings,
        dashboard_interval_seconds=0.02,
        ws_heartbeat_seconds=10.0,
        ws_client_timeout_seconds=5.0,
    )
    app, fake = _make_app(ws_settings)
    with TestClient(app) as client:
        token = _android_token(client)
        with client.websocket_connect("/api/v1/ws", headers={"Authorization": f"Bearer {token}"}) as ws:
            first = ws.receive_json()
            assert first["type"] == "dashboard"
            assert first["data"]["counter"] == 1
            assert "generated_at" in first["data"]

            second = None
            for _ in range(10):
                message = ws.receive_json()
                if message["type"] == "dashboard" and message["data"]["counter"] >= 2:
                    second = message
                    break
            assert second is not None
            assert fake.calls >= 2

            ws.send_json({"type": "ping"})
            pong = None
            for _ in range(20):
                message = ws.receive_json()
                if message["type"] == "pong":
                    pong = message
                    break
            assert pong is not None
            assert isinstance(pong["ts"], int) and pong["ts"] > 0


def test_ws_rejects_token_in_query(settings):
    app, _fake = _make_app(settings)
    with TestClient(app) as client:
        token = _android_token(client)
    with (
        TestClient(app) as fresh,
        fresh.websocket_connect(f"/api/v1/ws?token={token}") as ws,
        pytest.raises(WebSocketDisconnect) as exc_info,
    ):
        ws.receive_json()
    assert exc_info.value.code == 4401


def test_ws_cookie_auth(settings):
    ws_settings = replace(settings, dashboard_interval_seconds=10.0, ws_heartbeat_seconds=10.0)
    app, _fake = _make_app(ws_settings)
    with TestClient(app) as client:
        login = client.post(
            "/api/v1/auth/login",
            json={
                "username": "kate",
                "password": "correct-horse-battery",
                "client": "web",
            },
        )
        assert login.status_code == 200
        for headers in ({}, {"Origin": "https://other.test"}):
            with client.websocket_connect("/api/v1/ws", headers=headers) as ws:
                assert ws.receive()["code"] == 4401
        with client.websocket_connect("/api/v1/ws", headers={"Origin": "http://testserver"}) as ws:
            first = ws.receive_json()
            assert first["type"] == "dashboard"
            assert (
                client.post(
                    "/api/v1/auth/logout", headers={"X-CSRF-Token": login.json()["csrf_token"]}
                ).status_code
                == 204
            )
            ws.send_json({"type": "ping"})
            assert ws.receive()["code"] == 4401


def test_ws_heartbeat_timeout_closes(settings):
    ws_settings = replace(
        settings,
        dashboard_interval_seconds=10.0,
        ws_heartbeat_seconds=0.05,
        ws_client_timeout_seconds=0.15,
    )
    app, _fake = _make_app(ws_settings)
    with TestClient(app) as client:
        token = _android_token(client)
        with client.websocket_connect("/api/v1/ws", headers={"Authorization": f"Bearer {token}"}) as ws:
            first = ws.receive_json()
            assert first["type"] == "dashboard"
            seen_ping = False
            with pytest.raises(WebSocketDisconnect) as exc_info:
                while True:
                    message = ws.receive_json()
                    if message["type"] == "ping":
                        seen_ping = True
        assert seen_ping
        assert exc_info.value.code == 4408


def test_http_and_ws_share_cached_snapshot(settings):
    class CountingInspector(FakeInspector):
        def __init__(self) -> None:
            super().__init__()
            self.metrics_calls = 0

        def metrics(self) -> dict[str, Any]:
            self.metrics_calls += 1
            return super().metrics()

    cached_settings = replace(settings, dashboard_interval_seconds=60.0)
    inspector = CountingInspector()
    service = DashboardService(inspector, ttl_seconds=60.0)
    app, _ = _make_app(cached_settings, dashboard=service)
    with TestClient(app) as client:
        token = _android_token(client)
        headers = {"Authorization": f"Bearer {token}"}
        first = client.get("/api/v1/dashboard", headers=headers).json()
        second = client.get("/api/v1/dashboard", headers=headers).json()
        with client.websocket_connect("/api/v1/ws", headers=headers) as ws:
            message = ws.receive_json()
        assert message["type"] == "dashboard"
        assert message["data"]["generated_at"] == first["generated_at"]
        assert second["generated_at"] == first["generated_at"]
        assert inspector.metrics_calls == 1
