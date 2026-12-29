from __future__ import annotations

import json
import sqlite3
from typing import Any

import pytest
from fastapi.testclient import TestClient

from conftest import FAST_HASHER
from test_dispatcher_status import FakeRunner, _status_payload, _write_fixture
from whisperrig.app import create_app
from whisperrig.control import ControlResult
from whisperrig.dispatcher import DispatcherService, DispatcherSources


class FakeDashboard:
    def snapshot(self) -> dict[str, Any]:
        return {"generated_at": "2026-12-27T00:00:00+00:00"}


class FakeControl:
    def __init__(self) -> None:
        self.service_calls: list[tuple[str, str]] = []
        self.service_result = ControlResult(True, "Сервис перезапущен: Диспетчер YouTrack")

    def service(self, action: str, unit: str) -> ControlResult:
        self.service_calls.append((action, unit))
        return self.service_result

    def logs(self, unit: str, lines: int) -> dict[str, Any]:
        return {"unit": unit, "lines": [], "error": None}


class FakeDocker:
    def containers(self) -> dict[str, Any]:
        return {"error": None, "containers": []}

    def logs(self, container: str, lines: int) -> dict[str, Any]:
        return {"container": container, "lines": [], "error": None}

    def action(self, action: str, container: str) -> ControlResult:
        return ControlResult(True, "ok")


def _make_app(settings, tmp_path, runner: FakeRunner | None = None):
    paths = _write_fixture(tmp_path)
    runner = runner or FakeRunner(status_payload=_status_payload())
    dispatcher = DispatcherService(
        DispatcherSources(
            status_file=paths["status"],
            state_file=paths["state"],
            runs_dir=paths["runs"],
            status_script=paths["script"],
            activity_file=paths["activity"],
            run_command=runner,
            clock=lambda: 1798305400.0,
        )
    )
    control = FakeControl()
    now = [1000.0]
    app = create_app(
        settings,
        password_hasher=FAST_HASHER,
        dashboard=FakeDashboard(),
        control=control,
        docker=FakeDocker(),
        dispatcher=dispatcher,
        action_clock=lambda: now[0],
    )
    app.state.auth.create_user("kate", "correct-horse-battery")
    return app, control, paths, now


def _bearer(client: TestClient) -> dict[str, str]:
    response = client.post(
        "/api/v1/auth/login",
        json={"username": "kate", "password": "correct-horse-battery", "client": "android"},
    )
    assert response.status_code == 200
    return {"Authorization": f"Bearer {response.json()['token']}"}


def _web_login(client: TestClient) -> dict[str, str]:
    response = client.post(
        "/api/v1/auth/login",
        json={"username": "kate", "password": "correct-horse-battery", "client": "web"},
    )
    assert response.status_code == 200
    return {"X-CSRF-Token": response.json()["csrf_token"]}


def test_dispatcher_api_requires_auth(settings, tmp_path):
    app, _control, _paths, _now = _make_app(settings, tmp_path)
    with TestClient(app) as client:
        assert client.get("/api/v1/dispatcher/status").status_code == 401
        assert client.get("/api/v1/dispatcher/logs").status_code == 401
        assert client.get("/api/v1/dispatcher/log?name=x.log").status_code == 401


def test_dispatcher_status_logs_and_log_read(settings, tmp_path):
    app, _control, paths, _now = _make_app(settings, tmp_path)
    with TestClient(app) as client:
        headers = _bearer(client)

        status = client.get("/api/v1/dispatcher/status", headers=headers)
        assert status.status_code == 200
        body = status.json()
        assert body["service"]["active"] is True
        assert body["service"]["main_pid"] == "444954"
        assert body["last_poll_at"] == 1798305397724
        assert body["last_poll_ok_at"] == 1798305390000
        assert body["active_jobs"][0]["issue"] == "WR-5"
        assert body["active_jobs"][0]["pid"] == 4242
        assert body["active_jobs"][0]["elapsed_seconds"] == 123
        assert body["active_jobs"][0]["log_name"] == "20261227-015039-WR-5-developer.log"
        assert body["last_job"]["issue"] == "WR-4"
        assert body["last_job"]["log_name"] == "20261227-014807-WR-4-docs.log"
        assert body["dispatcher_errors"]["network_error_count"] == 3
        assert body["dispatcher_errors"]["consecutive_poll_failures"] == 4
        assert {item["name"] for item in body["logs"]} >= {
            "20261227-014807-WR-4-docs.log",
            "20261227-010000-WR-3-developer.log",
        }
        assert any(item["name"] == "WhisperRig" for item in body["projects"])

        listing = client.get("/api/v1/dispatcher/logs?limit=1", headers=headers)
        assert listing.status_code == 200
        assert listing.json()["error"] is None
        assert [item["name"] for item in listing.json()["items"]] == ["20261227-014807-WR-4-docs.log"]

        log = client.get(
            "/api/v1/dispatcher/log?name=20261227-014807-WR-4-docs.log&lines=2",
            headers=headers,
        )
        assert log.status_code == 200
        assert log.json()["lines"] == ["new line 2", "new line 3"]
        assert log.json()["size_bytes"] == paths["new_log"].stat().st_size

        assert client.get("/api/v1/dispatcher/logs?limit=0", headers=headers).status_code == 422
        assert client.get("/api/v1/dispatcher/logs?limit=101", headers=headers).status_code == 422
        assert listing.json()["total"] == 2
        assert listing.json()["limit"] == 1
        assert (
            client.get(
                "/api/v1/dispatcher/log?name=20261227-014807-WR-4-docs.log&lines=0",
                headers=headers,
            ).status_code
            == 422
        )


def test_dispatcher_log_traversal_refused_and_audited(settings, tmp_path):
    app, _control, _paths, _now = _make_app(settings, tmp_path)
    with TestClient(app) as client:
        headers = _bearer(client)

        for name in ("../status.json", "../../etc/passwd", "a/b.log", ".."):
            response = client.get("/api/v1/dispatcher/log", params={"name": name}, headers=headers)
            assert response.status_code == 403, name
            assert response.json()["error"]["code"] == "log_not_allowed"

        missing = client.get("/api/v1/dispatcher/log?name=missing.log", headers=headers)
        assert missing.status_code == 404
        assert missing.json()["error"]["code"] == "log_not_found"

        audit = client.get("/api/v1/server/audit", headers=headers).json()["items"]
        refused = [item for item in audit if item["event"] == "logs_refused"]
        assert len(refused) == 5
        assert all(item["action"] == "dispatcher.logs" for item in refused)
        assert all(item["username"] == "kate" for item in refused)
        assert {item["details"]["log"] for item in refused} == {
            "../status.json",
            "../../etc/passwd",
            "a/b.log",
            "..",
            "missing.log",
        }
        reasons = {item["details"]["reason"] for item in refused}
        assert reasons == {"log_not_allowed", "log_not_found"}


def test_dispatcher_service_control_through_action_registry(settings, tmp_path):
    app, control, _paths, _now = _make_app(settings, tmp_path)
    with TestClient(app) as client:
        csrf = _web_login(client)

        no_csrf = client.post(
            "/api/v1/server/actions/request",
            json={"action": "service.restart", "unit": "youtrack-dispatcher"},
        )
        assert no_csrf.status_code == 403
        assert no_csrf.json()["error"]["code"] == "csrf_failed"
        assert control.service_calls == []

        for action, _expected in (
            ("service.start", "start"),
            ("service.stop", "stop"),
            ("service.restart", "restart"),
        ):
            requested = client.post(
                "/api/v1/server/actions/request",
                json={"action": action, "unit": "youtrack-dispatcher"},
                headers=csrf,
            )
            assert requested.status_code == 200
            data = requested.json()
            assert data["unit"] == "youtrack-dispatcher"
            assert data["requires_word"] is False
            confirmed = client.post(
                "/api/v1/server/actions/confirm",
                json={"confirmation_id": data["confirmation_id"]},
                headers=csrf,
            )
            assert confirmed.status_code == 200
            assert confirmed.json()["status"] == "ok"
            assert confirmed.json()["unit"] == "youtrack-dispatcher"

        assert control.service_calls == [
            ("start", "youtrack-dispatcher"),
            ("stop", "youtrack-dispatcher"),
            ("restart", "youtrack-dispatcher"),
        ]

        audit = client.get("/api/v1/server/audit", headers=csrf).json()["items"]
        executed = [item for item in audit if item["event"] == "action_executed"]
        assert len(executed) == 3
        assert {item["unit"] for item in executed} == {"youtrack-dispatcher"}
        assert {item["action"] for item in executed} == {
            "service.start",
            "service.stop",
            "service.restart",
        }
        assert all(item["result"] == "success" for item in executed)
        assert any(
            item["event"] == "action_requested" and item["unit"] == "youtrack-dispatcher" for item in audit
        )


def test_dispatcher_log_failure_is_audited(settings, tmp_path):
    app, _control, paths, _now = _make_app(settings, tmp_path)
    with TestClient(app) as client:
        headers = _bearer(client)
        paths["new_log"].unlink()
        response = client.get(
            "/api/v1/dispatcher/log?name=20261227-014807-WR-4-docs.log",
            headers=headers,
        )
        assert response.status_code == 404
        audit = client.get("/api/v1/server/audit", headers=headers).json()["items"]
        refused = next(item for item in audit if item["event"] == "logs_refused")
        assert refused["details"]["log"] == "20261227-014807-WR-4-docs.log"
        assert refused["details"]["reason"] == "log_not_found"


@pytest.mark.parametrize("name", ["x" * 201 + ".log"])
def test_dispatcher_log_too_long_name_validation(settings, tmp_path, name):
    app, _control, _paths, _now = _make_app(settings, tmp_path)
    with TestClient(app) as client:
        headers = _bearer(client)
        response = client.get("/api/v1/dispatcher/log", params={"name": name}, headers=headers)
        assert response.status_code == 422
        assert response.json()["error"]["code"] == "validation_error"


def test_dispatcher_logs_endpoint_missing_runs_dir(settings, tmp_path):
    paths = _write_fixture(tmp_path)
    (paths["runs"] / "20261227-014807-WR-4-docs.log").unlink()
    (paths["runs"] / "20261227-010000-WR-3-developer.log").unlink()
    paths["runs"].rmdir()
    runner = FakeRunner(status_payload=_status_payload())
    dispatcher = DispatcherService(
        DispatcherSources(
            status_file=paths["status"],
            state_file=paths["state"],
            runs_dir=paths["runs"],
            status_script=paths["script"],
            run_command=runner,
        )
    )
    app = create_app(
        settings,
        password_hasher=FAST_HASHER,
        dashboard=FakeDashboard(),
        control=FakeControl(),
        docker=FakeDocker(),
        dispatcher=dispatcher,
    )
    app.state.auth.create_user("kate", "correct-horse-battery")
    with TestClient(app) as client:
        headers = _bearer(client)
        listing = client.get("/api/v1/dispatcher/logs", headers=headers)
        assert listing.status_code == 200
        assert listing.json() == {
            "items": [],
            "total": 0,
            "limit": 100,
            "error": "Каталог логов запусков не найден",
        }
        status = client.get("/api/v1/dispatcher/status", headers=headers).json()
        assert status["logs"] == []
        assert any("Каталог логов запусков не найден" in item for item in status["warnings"])
        serialized = json.dumps(status, ensure_ascii=False)
        assert str(tmp_path) not in serialized


def test_dispatcher_status_cache_and_fresh_param(settings, tmp_path):
    runner = FakeRunner(status_payload=_status_payload())
    app, _control, _paths, _now = _make_app(settings, tmp_path, runner)
    with TestClient(app) as client:
        headers = _bearer(client)
        first = client.get("/api/v1/dispatcher/status", headers=headers)
        assert first.status_code == 200
        calls = len(runner.calls)
        second = client.get("/api/v1/dispatcher/status", headers=headers)
        assert second.status_code == 200
        assert len(runner.calls) == calls
        fresh = client.get("/api/v1/dispatcher/status?fresh=true", headers=headers)
        assert fresh.status_code == 200
        assert len(runner.calls) == calls + 1


def test_dispatcher_project_activity_toggle_requires_auth_and_csrf(settings, tmp_path):
    app, _control, paths, _now = _make_app(settings, tmp_path)
    with TestClient(app) as client:
        anonymous = client.post(
            "/api/v1/dispatcher/projects/activity",
            json={"project": "WhisperRig", "enabled": False},
        )
        assert anonymous.status_code == 401

        _csrf = _web_login(client)
        no_csrf = client.post(
            "/api/v1/dispatcher/projects/activity",
            json={"project": "WhisperRig", "enabled": False},
        )
        assert no_csrf.status_code == 403
        assert no_csrf.json()["error"]["code"] == "csrf_failed"
        assert not paths["activity"].exists()


def test_dispatcher_project_activity_toggle_updates_status_and_audit(settings, tmp_path):
    app, _control, paths, _now = _make_app(settings, tmp_path)
    with TestClient(app) as client:
        csrf = _web_login(client)

        response = client.post(
            "/api/v1/dispatcher/projects/activity",
            json={"project": "WhisperRig", "enabled": False},
            headers=csrf,
        )
        assert response.status_code == 200
        assert response.json()["project"] == "WhisperRig"
        assert response.json()["enabled"] is False
        assert json.loads(paths["activity"].read_text(encoding="utf-8")) == {
            "version": 1,
            "projects": {"WhisperRig": False},
        }

        status = client.get("/api/v1/dispatcher/status", headers=csrf).json()
        enabled = {item["name"]: item["enabled"] for item in status["projects"]}
        assert enabled["WhisperRig"] is False
        assert enabled["Jarvis"] is True

        enabled_again = client.post(
            "/api/v1/dispatcher/projects/activity",
            json={"project": "WhisperRig", "enabled": True},
            headers=csrf,
        )
        assert enabled_again.status_code == 200
        assert enabled_again.json()["enabled"] is True
        status = client.get("/api/v1/dispatcher/status", headers=csrf).json()
        assert {item["name"]: item["enabled"] for item in status["projects"]}["WhisperRig"] is True

        unknown = client.post(
            "/api/v1/dispatcher/projects/activity",
            json={"project": "Nope", "enabled": False},
            headers=csrf,
        )
        assert unknown.status_code == 404
        assert unknown.json()["error"]["code"] == "project_not_found"
        assert json.loads(paths["activity"].read_text(encoding="utf-8")) == {
            "version": 1,
            "projects": {"WhisperRig": True},
        }

        with sqlite3.connect(settings.db_path) as conn:
            rows = conn.execute(
                "SELECT username, details FROM audit_log "
                "WHERE event = 'dispatcher_project_activity' ORDER BY id"
            ).fetchall()
        assert len(rows) == 2
        assert all(row[0] == "kate" for row in rows)
        assert [json.loads(row[1]) for row in rows] == [
            {"enabled": False, "project": "WhisperRig"},
            {"enabled": True, "project": "WhisperRig"},
        ]
