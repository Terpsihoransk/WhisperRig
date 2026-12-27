from __future__ import annotations

import json
import sqlite3
from typing import Any

from fastapi.testclient import TestClient

from conftest import FAST_HASHER
from whisperrig.app import create_app
from whisperrig.control import ControlResult


class FakeDashboard:
    def snapshot(self) -> dict[str, Any]:
        return {"generated_at": "2026-12-27T00:00:00+00:00"}


class FakeDocker:
    def __init__(self) -> None:
        self.containers_result: dict[str, Any] = {
            "error": None,
            "containers": [
                {
                    "name": "grafana",
                    "image": "grafana/grafana:10.1.0",
                    "state": "running",
                    "status": "Up 4 hours (healthy)",
                    "health": "healthy",
                    "ports": "0.0.0.0:3000->3000/tcp",
                },
                {
                    "name": "youtrack",
                    "image": "jetbrains/youtrack:2026.3.22418",
                    "state": "running",
                    "status": "Up 4 hours",
                    "health": None,
                    "ports": "0.0.0.0:8080->8080/tcp, [::]:8080->8080/tcp, 8443/tcp",
                },
            ],
        }
        self.logs_result: dict[str, Any] = {
            "container": "youtrack",
            "lines": ["2026-12-27 00:00:01 строка 1", "2026-12-27 00:00:02 строка 2"],
            "error": None,
        }
        self.containers_calls = 0
        self.log_calls: list[tuple[str, int]] = []
        self.action_calls: list[tuple[str, str]] = []
        self.action_result = ControlResult(True, "Контейнер перезапущен: youtrack")

    def containers(self) -> dict[str, Any]:
        self.containers_calls += 1
        return self.containers_result

    def logs(self, container: str, lines: int) -> dict[str, Any]:
        self.log_calls.append((container, lines))
        return {**self.logs_result, "container": container}

    def action(self, action: str, container: str) -> ControlResult:
        self.action_calls.append((action, container))
        return self.action_result


def _make_app(settings, docker: FakeDocker | None = None, clock: list[float] | None = None):
    docker = docker or FakeDocker()
    now = clock if clock is not None else [1000.0]
    app = create_app(
        settings,
        password_hasher=FAST_HASHER,
        dashboard=FakeDashboard(),
        docker=docker,
        action_clock=lambda: now[0],
    )
    app.state.auth.create_user("alice", "correct-horse-battery")
    app.state.auth.create_user("bob", "another-secret-password")
    return app, docker, now


def _bearer(client: TestClient, username: str = "alice") -> dict[str, str]:
    password = "correct-horse-battery" if username == "alice" else "another-secret-password"
    response = client.post(
        "/api/v1/auth/login",
        json={"username": username, "password": password, "client": "android"},
    )
    assert response.status_code == 200
    return {"Authorization": f"Bearer {response.json()['token']}"}


def _web_login(client: TestClient, username: str = "alice") -> dict[str, str]:
    password = "correct-horse-battery" if username == "alice" else "another-secret-password"
    response = client.post(
        "/api/v1/auth/login",
        json={"username": username, "password": password, "client": "web"},
    )
    assert response.status_code == 200
    return {"X-CSRF-Token": response.json()["csrf_token"]}


def test_docker_api_requires_auth(settings):
    app, _docker, _now = _make_app(settings)
    with TestClient(app) as client:
        assert client.get("/api/v1/docker/containers").status_code == 401
        assert client.get("/api/v1/docker/logs?container=youtrack").status_code == 401


def test_containers_list_matches_docker_ps_fields(settings):
    app, docker, _now = _make_app(settings)
    with TestClient(app) as client:
        headers = _bearer(client)
        response = client.get("/api/v1/docker/containers", headers=headers)
        assert response.status_code == 200
        body = response.json()
        assert body["error"] is None
        assert docker.containers_calls == 1
        containers = body["containers"]
        assert [item["name"] for item in containers] == ["grafana", "youtrack"]
        grafana = containers[0]
        assert grafana["image"] == "grafana/grafana:10.1.0"
        assert grafana["state"] == "running"
        assert grafana["health"] == "healthy"
        assert grafana["ports"] == "0.0.0.0:3000->3000/tcp"
        assert containers[1]["ports"] == "0.0.0.0:8080->8080/tcp, [::]:8080->8080/tcp, 8443/tcp"
        assert containers[1]["health"] is None

        catalog = client.get("/api/v1/server/actions", headers=headers).json()
        assert [item["action"] for item in catalog["docker_actions"]] == [
            "docker.start",
            "docker.stop",
            "docker.restart",
        ]


def test_docker_restart_confirmation_audit_and_csrf(settings):
    app, docker, _now = _make_app(settings)
    with TestClient(app) as client:
        csrf = _web_login(client)

        no_csrf = client.post(
            "/api/v1/server/actions/request",
            json={"action": "docker.restart", "container": "youtrack"},
        )
        assert no_csrf.status_code == 403
        assert no_csrf.json()["error"]["code"] == "csrf_failed"
        assert docker.action_calls == []

        requested = client.post(
            "/api/v1/server/actions/request",
            json={"action": "docker.restart", "container": "youtrack"},
            headers=csrf,
        )
        assert requested.status_code == 200
        data = requested.json()
        confirmation_id = data["confirmation_id"]
        assert data["action"] == "docker.restart"
        assert data["label"] == "Перезапуск контейнера"
        assert data["container"] == "youtrack"
        assert data["unit"] is None
        assert data["requires_word"] is False
        assert docker.action_calls == []

        no_csrf_confirm = client.post(
            "/api/v1/server/actions/confirm",
            json={"confirmation_id": confirmation_id},
        )
        assert no_csrf_confirm.status_code == 403
        assert docker.action_calls == []

        confirmed = client.post(
            "/api/v1/server/actions/confirm",
            json={"confirmation_id": confirmation_id},
            headers=csrf,
        )
        assert confirmed.status_code == 200
        result = confirmed.json()
        assert result["status"] == "ok"
        assert result["action"] == "docker.restart"
        assert result["container"] == "youtrack"
        assert result["message"] == "Контейнер перезапущен: youtrack"
        assert docker.action_calls == [("restart", "youtrack")]

        reused = client.post(
            "/api/v1/server/actions/confirm",
            json={"confirmation_id": confirmation_id},
            headers=csrf,
        )
        assert reused.status_code == 400
        assert reused.json()["error"]["code"] == "confirmation_invalid"
        assert docker.action_calls == [("restart", "youtrack")]

        audit = client.get("/api/v1/server/audit", headers=csrf).json()["items"]
        executed = next(item for item in audit if item["event"] == "action_executed")
        assert executed["action"] == "docker.restart"
        assert executed["container"] == "youtrack"
        assert executed["username"] == "alice"
        assert executed["result"] == "success"
        assert executed["message"] == "Контейнер перезапущен: youtrack"
        assert any(item["event"] == "action_requested" and item["container"] == "youtrack" for item in audit)

        with sqlite3.connect(settings.db_path) as conn:
            conn.row_factory = sqlite3.Row
            row = conn.execute(
                "SELECT details FROM audit_log WHERE event = 'action_executed' ORDER BY id DESC"
            ).fetchone()
        details = json.loads(row["details"])
        assert details["action"] == "docker.restart"
        assert details["container"] == "youtrack"
        assert details["unit"] is None
        assert details["result"] == "success"


def test_docker_action_whitelist_and_validation(settings):
    app, docker, _now = _make_app(settings)
    with TestClient(app) as client:
        headers = _bearer(client)

        missing = client.post(
            "/api/v1/server/actions/request",
            json={"action": "docker.restart"},
            headers=headers,
        )
        assert missing.status_code == 400
        assert missing.json()["error"]["code"] == "container_required"

        cases = [
            {"action": "docker.restart", "container": "missing-container"},
            {"action": "docker.restart", "container": "youtrack; rm -rf /"},
            {"action": "docker.restart", "container": "--force"},
        ]
        for payload in cases:
            response = client.post("/api/v1/server/actions/request", json=payload, headers=headers)
            assert response.status_code == 403, payload
            assert response.json()["error"]["code"] == "container_not_allowed"

        remove = client.post(
            "/api/v1/server/actions/request",
            json={"action": "docker.remove", "container": "youtrack"},
            headers=headers,
        )
        assert remove.status_code == 403
        assert remove.json()["error"]["code"] == "action_not_allowed"

        docker_with_unit = client.post(
            "/api/v1/server/actions/request",
            json={"action": "docker.start", "container": "youtrack", "unit": "jarvis-voice"},
            headers=headers,
        )
        assert docker_with_unit.status_code == 400
        assert docker_with_unit.json()["error"]["code"] == "invalid_action"

        service_with_container = client.post(
            "/api/v1/server/actions/request",
            json={"action": "service.restart", "unit": "jarvis-voice", "container": "youtrack"},
            headers=headers,
        )
        assert service_with_container.status_code == 400
        assert service_with_container.json()["error"]["code"] == "invalid_action"

        assert docker.action_calls == []
        audit = client.get("/api/v1/server/audit", headers=headers).json()["items"]
        reasons = {item["details"].get("reason") for item in audit if item["event"] == "action_refused"}
        assert "container_required" in reasons
        assert "container_not_allowed" in reasons
        assert "action_not_allowed" in reasons
        refused_containers = {
            item["container"] for item in audit if item["event"] == "action_refused" and item["container"]
        }
        assert {"missing-container", "youtrack; rm -rf /", "--force"} <= refused_containers


def test_docker_unavailable_refuses_actions_and_reports_list_error(settings):
    app, docker, _now = _make_app(settings)
    docker.containers_result = {"error": "Docker недоступен: socket", "containers": []}
    with TestClient(app) as client:
        headers = _bearer(client)
        listing = client.get("/api/v1/docker/containers", headers=headers)
        assert listing.status_code == 200
        assert listing.json()["error"] == "Docker недоступен: socket"
        assert listing.json()["containers"] == []

        requested = client.post(
            "/api/v1/server/actions/request",
            json={"action": "docker.restart", "container": "youtrack"},
            headers=headers,
        )
        assert requested.status_code == 503
        assert requested.json()["error"]["code"] == "docker_unavailable"
        assert docker.action_calls == []


def test_docker_action_failure_is_audited(settings):
    app, docker, _now = _make_app(settings)
    docker.action_result = ControlResult(False, "Не удалось выполнить действие: daemon error")
    with TestClient(app) as client:
        headers = _bearer(client)
        requested = client.post(
            "/api/v1/server/actions/request",
            json={"action": "docker.stop", "container": "grafana"},
            headers=headers,
        ).json()
        confirmed = client.post(
            "/api/v1/server/actions/confirm",
            json={"confirmation_id": requested["confirmation_id"]},
            headers=headers,
        )
        assert confirmed.status_code == 200
        assert confirmed.json()["status"] == "error"
        assert confirmed.json()["container"] == "grafana"
        assert docker.action_calls == [("stop", "grafana")]

        audit = client.get("/api/v1/server/audit", headers=headers).json()["items"]
        executed = next(item for item in audit if item["event"] == "action_executed")
        assert executed["action"] == "docker.stop"
        assert executed["container"] == "grafana"
        assert executed["result"] == "error"


def test_docker_logs_tail_and_refusal_audit(settings):
    app, docker, _now = _make_app(settings)
    with TestClient(app) as client:
        headers = _bearer(client)
        response = client.get("/api/v1/docker/logs?container=youtrack&lines=50", headers=headers)
        assert response.status_code == 200
        body = response.json()
        assert body["container"] == "youtrack"
        assert body["lines"] == [
            "2026-12-27 00:00:01 строка 1",
            "2026-12-27 00:00:02 строка 2",
        ]
        assert body["error"] is None
        assert docker.log_calls == [("youtrack", 50)]

        for container in ("missing", "../etc/passwd", "--all"):
            denied = client.get(f"/api/v1/docker/logs?container={container}", headers=headers)
            assert denied.status_code == 403, container
            assert denied.json()["error"]["code"] == "container_not_allowed"
        assert docker.log_calls == [("youtrack", 50)]

        bad_lines = client.get("/api/v1/docker/logs?container=youtrack&lines=0", headers=headers)
        assert bad_lines.status_code == 422

        docker.logs_result = {"container": "youtrack", "lines": [], "error": "docker logs: сбой"}
        failed = client.get("/api/v1/docker/logs?container=youtrack", headers=headers)
        assert failed.status_code == 200
        assert failed.json()["error"] == "docker logs: сбой"
        assert failed.json()["lines"] == []

        audit = client.get("/api/v1/server/audit", headers=headers).json()["items"]
        refused = [item for item in audit if item["event"] == "logs_refused"]
        assert len(refused) == 3
        assert all(item["action"] == "docker.logs" for item in refused)
        assert {item["container"] for item in refused} == {"missing", "../etc/passwd", "--all"}
        assert all(item["details"]["reason"] == "container_not_allowed" for item in refused)


def test_docker_logs_docker_unavailable(settings):
    app, docker, _now = _make_app(settings)
    docker.containers_result = {"error": "Docker недоступен: socket", "containers": []}
    with TestClient(app) as client:
        headers = _bearer(client)
        response = client.get("/api/v1/docker/logs?container=youtrack", headers=headers)
        assert response.status_code == 503
        assert response.json()["error"]["code"] == "docker_unavailable"
        assert docker.log_calls == []
