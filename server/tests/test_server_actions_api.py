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


class FakeControl:
    def __init__(self) -> None:
        self.service_calls: list[tuple[str, str]] = []
        self.log_calls: list[tuple[str, int]] = []
        self.cleanup_calls = 0
        self.reboot_calls = 0
        self.service_result = ControlResult(True, "Сервис перезапущен")
        self.cleanup_result = ControlResult(True, "Очищено: 1.0 МиБ")
        self.reboot_result = ControlResult(True, "Перезагрузка запланирована")
        self.logs_result: dict[str, Any] = {
            "unit": "jarvis-voice",
            "lines": ["2026-12-27 00:00:01 строка 1", "2026-12-27 00:00:02 строка 2"],
            "error": None,
        }

    def service(self, action: str, unit: str) -> ControlResult:
        self.service_calls.append((action, unit))
        return self.service_result

    def logs(self, unit: str, lines: int) -> dict[str, Any]:
        self.log_calls.append((unit, lines))
        return {**self.logs_result, "unit": unit}

    def cleanup(self) -> ControlResult:
        self.cleanup_calls += 1
        return self.cleanup_result

    def reboot(self) -> ControlResult:
        self.reboot_calls += 1
        return self.reboot_result


def _make_app(settings, control: FakeControl | None = None, clock: list[float] | None = None):
    control = control or FakeControl()
    now = clock if clock is not None else [1000.0]
    app = create_app(
        settings,
        password_hasher=FAST_HASHER,
        dashboard=FakeDashboard(),
        control=control,
        action_clock=lambda: now[0],
    )
    app.state.auth.create_user("kate", "correct-horse-battery")
    app.state.auth.create_user("stepan", "another-secret-password")
    return app, control, now


def _bearer(client: TestClient, username: str = "kate") -> dict[str, str]:
    password = "correct-horse-battery" if username == "kate" else "another-secret-password"
    response = client.post(
        "/api/v1/auth/login",
        json={"username": username, "password": password, "client": "android"},
    )
    assert response.status_code == 200
    return {"Authorization": f"Bearer {response.json()['token']}"}


def _web_login(client: TestClient, username: str = "kate") -> tuple[dict[str, str], str]:
    password = "correct-horse-battery" if username == "kate" else "another-secret-password"
    response = client.post(
        "/api/v1/auth/login",
        json={"username": username, "password": password, "client": "web"},
    )
    assert response.status_code == 200
    return {"X-CSRF-Token": response.json()["csrf_token"]}, response.json()["csrf_token"]


def _audit_rows(settings) -> list[sqlite3.Row]:
    with sqlite3.connect(settings.db_path) as conn:
        conn.row_factory = sqlite3.Row
        return conn.execute("SELECT * FROM audit_log ORDER BY id").fetchall()


def test_server_api_requires_auth(settings):
    app, _control, _now = _make_app(settings)
    with TestClient(app) as client:
        assert client.get("/api/v1/server/actions").status_code == 401
        assert client.get("/api/v1/server/logs?unit=jarvis-voice").status_code == 401
        assert client.get("/api/v1/server/audit").status_code == 401
        assert (
            client.post("/api/v1/server/actions/request", json={"action": "cleanup.run"}).status_code == 401
        )
        assert client.post("/api/v1/server/actions/confirm", json={"confirmation_id": "x"}).status_code == 401


def test_catalog_whitelist_excludes_whisperrig(settings):
    app, _control, _now = _make_app(settings)
    with TestClient(app) as client:
        headers = _bearer(client)
        response = client.get("/api/v1/server/actions", headers=headers)
        assert response.status_code == 200
        body = response.json()
        units = [item["unit"] for item in body["units"]]
        assert units == [
            "youtrack-dispatcher",
            "jarvis-voice",
            "opencode-server",
            "opencode-server-stepan",
            "opentunnel-default",
            "yandex-disk",
            "aurora-tunnel",
        ]
        assert "whisperrig" not in units
        assert body["restart_only_units"] == [{"unit": "whisperrig", "label": "WhisperRig"}]
        assert [item["action"] for item in body["service_actions"]] == [
            "service.start",
            "service.stop",
            "service.restart",
        ]
        assert body["action_labels"]["service.restart"] == "Перезапуск сервиса"
        assert body["action_labels"]["cleanup.run"] == "Уборка мусора"
        assert body["cleanup"]["action"] == "cleanup.run"
        assert body["reboot"]["action"] == "server.reboot"
        assert body["reboot"]["word"] == "ПЕРЕЗАГРУЗИТЬ"
        assert [item["unit"] for item in body["log_units"]] == units
        assert body["ttl_seconds"] == 120.0


def test_service_restart_two_step_audit_csrf_and_reuse(settings):
    app, control, _now = _make_app(settings)
    with TestClient(app) as client:
        csrf_headers, _ = _web_login(client)

        no_csrf = client.post(
            "/api/v1/server/actions/request",
            json={"action": "service.restart", "unit": "jarvis-voice"},
        )
        assert no_csrf.status_code == 403
        assert no_csrf.json()["error"]["code"] == "csrf_failed"
        assert control.service_calls == []

        requested = client.post(
            "/api/v1/server/actions/request",
            json={"action": "service.restart", "unit": "jarvis-voice"},
            headers=csrf_headers,
        )
        assert requested.status_code == 200
        data = requested.json()
        confirmation_id = data["confirmation_id"]
        assert data["action"] == "service.restart"
        assert data["unit"] == "jarvis-voice"
        assert data["requires_word"] is False
        assert data["expires_at"] == "1970-01-01T00:18:40+00:00"
        assert data["ttl_seconds"] == 120.0
        assert control.service_calls == []

        no_csrf_confirm = client.post(
            "/api/v1/server/actions/confirm", json={"confirmation_id": confirmation_id}
        )
        assert no_csrf_confirm.status_code == 403
        assert control.service_calls == []

        confirmed = client.post(
            "/api/v1/server/actions/confirm",
            json={"confirmation_id": confirmation_id},
            headers=csrf_headers,
        )
        assert confirmed.status_code == 200
        result = confirmed.json()
        assert result["status"] == "ok"
        assert result["action"] == "service.restart"
        assert result["unit"] == "jarvis-voice"
        assert result["message"] == "Сервис перезапущен"
        assert control.service_calls == [("restart", "jarvis-voice")]

        reused = client.post(
            "/api/v1/server/actions/confirm",
            json={"confirmation_id": confirmation_id},
            headers=csrf_headers,
        )
        assert reused.status_code == 400
        assert reused.json()["error"]["code"] == "confirmation_invalid"
        assert control.service_calls == [("restart", "jarvis-voice")]

        audit = client.get("/api/v1/server/audit", headers=csrf_headers)
        assert audit.status_code == 200
        items = audit.json()["items"]
        events = [item["event"] for item in items]
        assert events[0] == "action_refused"
        assert "action_executed" in events
        assert "action_requested" in events
        executed = next(item for item in items if item["event"] == "action_executed")
        assert executed["username"] == "kate"
        assert executed["action"] == "service.restart"
        assert executed["unit"] == "jarvis-voice"
        assert executed["result"] == "success"
        assert executed["message"] == "Сервис перезапущен"
        assert executed["at"]

        rows = _audit_rows(settings)
        executed_row = next(row for row in rows if row["event"] == "action_executed")
        assert executed_row["username"] == "kate"
        assert executed_row["at"]
        details = json.loads(executed_row["details"])
        assert details["action"] == "service.restart"
        assert details["unit"] == "jarvis-voice"
        assert details["result"] == "success"


def test_actions_outside_whitelist_rejected_and_audited(settings):
    app, control, _now = _make_app(settings)
    with TestClient(app) as client:
        headers = _bearer(client)
        cases = [
            {"action": "shell.exec", "unit": None},
            {"action": "service.restart", "unit": "jarvis-voice; rm -rf /"},
            {"action": "service.restart", "unit": "opencode-server --now"},
            {"action": "docker.remove", "unit": "youtrack"},
        ]
        for payload in cases:
            response = client.post("/api/v1/server/actions/request", json=payload, headers=headers)
            assert response.status_code == 403, payload
            assert response.json()["error"]["code"] == "action_not_allowed"
        assert control.service_calls == []
        assert control.cleanup_calls == 0
        assert control.reboot_calls == 0

        bad_unit = client.post(
            "/api/v1/server/actions/request",
            json={"action": "cleanup.run", "unit": "jarvis-voice"},
            headers=headers,
        )
        assert bad_unit.status_code == 400
        assert bad_unit.json()["error"]["code"] == "invalid_action"

        missing_unit = client.post(
            "/api/v1/server/actions/request",
            json={"action": "service.restart"},
            headers=headers,
        )
        assert missing_unit.status_code == 400
        assert missing_unit.json()["error"]["code"] == "unit_required"

        audit = client.get("/api/v1/server/audit", headers=headers).json()["items"]
        refused = [item for item in audit if item["event"] == "action_refused"]
        assert len(refused) == 6
        assert all(item["username"] == "kate" for item in refused)
        reasons = {item["details"]["reason"] for item in refused}
        assert {"unit_not_allowed", "action_not_allowed", "unexpected_unit", "unit_required"} <= reasons


def test_whisperrig_restart_allowed_but_start_stop_rejected(settings):
    app, control, _now = _make_app(settings)
    with TestClient(app) as client:
        headers = _bearer(client)
        requested = client.post(
            "/api/v1/server/actions/request",
            json={"action": "service.restart", "unit": "whisperrig"},
            headers=headers,
        )
        assert requested.status_code == 200
        data = requested.json()
        assert data["unit"] == "whisperrig"
        confirmed = client.post(
            "/api/v1/server/actions/confirm",
            json={"confirmation_id": data["confirmation_id"]},
            headers=headers,
        )
        assert confirmed.status_code == 200
        assert confirmed.json()["status"] == "ok"
        assert control.service_calls == [("restart", "whisperrig")]

        for action in ("service.start", "service.stop"):
            refused = client.post(
                "/api/v1/server/actions/request",
                json={"action": action, "unit": "whisperrig"},
                headers=headers,
            )
            assert refused.status_code == 403
            assert refused.json()["error"]["code"] == "action_not_allowed"
            assert "только перезапуск" in refused.json()["error"]["message"]
        assert control.service_calls == [("restart", "whisperrig")]


def test_confirmation_expires_and_is_not_executed(settings):
    app, control, now = _make_app(settings, clock=[1000.0])
    with TestClient(app) as client:
        headers = _bearer(client)
        requested = client.post(
            "/api/v1/server/actions/request",
            json={"action": "service.stop", "unit": "opencode-server"},
            headers=headers,
        )
        assert requested.status_code == 200
        confirmation_id = requested.json()["confirmation_id"]

        now[0] = 1000.0 + 120.0
        expired = client.post(
            "/api/v1/server/actions/confirm",
            json={"confirmation_id": confirmation_id},
            headers=headers,
        )
        assert expired.status_code == 400
        assert expired.json()["error"]["code"] == "confirmation_expired"
        assert control.service_calls == []

        fresh = client.post(
            "/api/v1/server/actions/request",
            json={"action": "service.stop", "unit": "opencode-server"},
            headers=headers,
        ).json()
        now[0] = 1000.0 + 120.0 + 119.0
        ok = client.post(
            "/api/v1/server/actions/confirm",
            json={"confirmation_id": fresh["confirmation_id"]},
            headers=headers,
        )
        assert ok.status_code == 200
        assert control.service_calls == [("stop", "opencode-server")]

        audit = client.get("/api/v1/server/audit", headers=headers).json()["items"]
        expired_item = next(
            item
            for item in audit
            if item["event"] == "action_refused" and item["details"]["reason"] == "confirmation_expired"
        )
        assert expired_item["username"] == "kate"
        assert expired_item["unit"] == "opencode-server"


def test_confirmation_is_bound_to_user(settings):
    app, control, _now = _make_app(settings)
    with TestClient(app) as client:
        kate = _bearer(client, "kate")
        stepan = _bearer(client, "stepan")
        requested = client.post(
            "/api/v1/server/actions/request",
            json={"action": "service.restart", "unit": "youtrack-dispatcher"},
            headers=kate,
        ).json()
        confirmation_id = requested["confirmation_id"]

        foreign = client.post(
            "/api/v1/server/actions/confirm",
            json={"confirmation_id": confirmation_id},
            headers=stepan,
        )
        assert foreign.status_code == 403
        assert foreign.json()["error"]["code"] == "confirmation_forbidden"
        assert control.service_calls == []

        ok = client.post(
            "/api/v1/server/actions/confirm",
            json={"confirmation_id": confirmation_id},
            headers=kate,
        )
        assert ok.status_code == 200
        assert control.service_calls == [("restart", "youtrack-dispatcher")]

        audit = client.get("/api/v1/server/audit", headers=kate).json()["items"]
        refused = next(
            item
            for item in audit
            if item["event"] == "action_refused" and item["details"]["reason"] == "confirmation_user_mismatch"
        )
        assert refused["username"] == "stepan"


def test_reboot_requires_word_and_uses_mock_control(settings):
    app, control, _now = _make_app(settings)
    with TestClient(app) as client:
        headers = _bearer(client)
        requested = client.post(
            "/api/v1/server/actions/request",
            json={"action": "server.reboot"},
            headers=headers,
        )
        assert requested.status_code == 200
        data = requested.json()
        assert data["requires_word"] is True
        token = data["confirmation_id"]

        wrong = client.post(
            "/api/v1/server/actions/confirm",
            json={"confirmation_id": token, "word": "да"},
            headers=headers,
        )
        assert wrong.status_code == 400
        assert wrong.json()["error"]["code"] == "confirm_word_invalid"
        assert control.reboot_calls == 0

        consumed = client.post(
            "/api/v1/server/actions/confirm",
            json={"confirmation_id": token, "word": "ПЕРЕЗАГРУЗИТЬ"},
            headers=headers,
        )
        assert consumed.status_code == 400
        assert consumed.json()["error"]["code"] == "confirmation_invalid"
        assert control.reboot_calls == 0

        second = client.post(
            "/api/v1/server/actions/request",
            json={"action": "server.reboot"},
            headers=headers,
        ).json()
        ok = client.post(
            "/api/v1/server/actions/confirm",
            json={"confirmation_id": second["confirmation_id"], "word": " перезагрузить "},
            headers=headers,
        )
        assert ok.status_code == 200
        assert ok.json()["status"] == "ok"
        assert ok.json()["action"] == "server.reboot"
        assert control.reboot_calls == 1

        control.reboot_result = ControlResult(False, "Не удалось запланировать перезагрузку")
        third = client.post(
            "/api/v1/server/actions/request",
            json={"action": "server.reboot"},
            headers=headers,
        ).json()
        failed = client.post(
            "/api/v1/server/actions/confirm",
            json={"confirmation_id": third["confirmation_id"], "word": "ПЕРЕЗАГРУЗИТЬ"},
            headers=headers,
        )
        assert failed.status_code == 200
        assert failed.json()["status"] == "error"
        assert control.reboot_calls == 2

        audit = client.get("/api/v1/server/audit", headers=headers).json()["items"]
        executed = [
            item for item in audit if item["event"] == "action_executed" and item["action"] == "server.reboot"
        ]
        assert [item["result"] for item in executed] == ["error", "success"]


def test_cleanup_action_and_failure_audit(settings):
    app, control, _now = _make_app(settings)
    with TestClient(app) as client:
        headers = _bearer(client)
        first = client.post(
            "/api/v1/server/actions/request", json={"action": "cleanup.run"}, headers=headers
        ).json()
        done = client.post(
            "/api/v1/server/actions/confirm",
            json={"confirmation_id": first["confirmation_id"]},
            headers=headers,
        )
        assert done.status_code == 200
        assert done.json()["action"] == "cleanup.run"
        assert done.json()["status"] == "ok"
        assert control.cleanup_calls == 1

        control.cleanup_result = ControlResult(False, "Не удалось выполнить уборку мусора")
        second = client.post(
            "/api/v1/server/actions/request", json={"action": "cleanup.run"}, headers=headers
        ).json()
        failed = client.post(
            "/api/v1/server/actions/confirm",
            json={"confirmation_id": second["confirmation_id"]},
            headers=headers,
        )
        assert failed.status_code == 200
        assert failed.json()["status"] == "error"
        assert control.cleanup_calls == 2

        audit = client.get("/api/v1/server/audit", headers=headers).json()["items"]
        executed = [
            item for item in audit if item["event"] == "action_executed" and item["action"] == "cleanup.run"
        ]
        assert [item["result"] for item in executed] == ["error", "success"]


def test_logs_whitelist_lines_and_refusal_audit(settings):
    app, control, _now = _make_app(settings)
    with TestClient(app) as client:
        headers = _bearer(client)
        response = client.get("/api/v1/server/logs?unit=jarvis-voice&lines=50", headers=headers)
        assert response.status_code == 200
        body = response.json()
        assert body["unit"] == "jarvis-voice"
        assert body["lines"] == [
            "2026-12-27 00:00:01 строка 1",
            "2026-12-27 00:00:02 строка 2",
        ]
        assert body["error"] is None
        assert control.log_calls == [("jarvis-voice", 50)]

        for unit in ("whisperrig", "../etc/passwd", "jarvis-voice.service"):
            denied = client.get(f"/api/v1/server/logs?unit={unit}", headers=headers)
            assert denied.status_code == 403
            assert denied.json()["error"]["code"] == "unit_not_allowed"
        assert control.log_calls == [("jarvis-voice", 50)]

        bad_lines = client.get("/api/v1/server/logs?unit=jarvis-voice&lines=0", headers=headers)
        assert bad_lines.status_code == 422

        control.logs_result = {"unit": "jarvis-voice", "lines": [], "error": "journalctl: сбой"}
        failed = client.get("/api/v1/server/logs?unit=jarvis-voice", headers=headers)
        assert failed.status_code == 200
        assert failed.json()["error"] == "journalctl: сбой"
        assert failed.json()["lines"] == []

        audit = client.get("/api/v1/server/audit", headers=headers).json()["items"]
        refused = [item for item in audit if item["event"] == "logs_refused"]
        assert len(refused) == 3
        assert all(item["details"]["reason"] == "unit_not_allowed" for item in refused)


def test_audit_limit_validation(settings):
    app, _control, _now = _make_app(settings)
    with TestClient(app) as client:
        headers = _bearer(client)
        assert client.get("/api/v1/server/audit?limit=0", headers=headers).status_code == 422
        assert client.get("/api/v1/server/audit?limit=201", headers=headers).status_code == 422
        assert client.get("/api/v1/server/audit?limit=1", headers=headers).status_code == 200
