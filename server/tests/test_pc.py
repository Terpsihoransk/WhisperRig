from __future__ import annotations

import json
from typing import Any

import pytest
from fastapi.testclient import TestClient

from conftest import FAST_HASHER
from whisperrig.app import create_app
from whisperrig.config import settings_from_path
from whisperrig.control import ControlResult
from whisperrig.inspector import CommandResult
from whisperrig.pc import PCService

SAMPLE = {
    "host": {
        "hostname": "pc-test",
        "os": "Linux Mint 27",
        "kernel": "7.0.0-48-generic",
        "uptime_seconds": 6200,
        "load_average": [0.44, 0.57, 0.76],
        "cores": 16,
    },
    "metrics": {
        "cpu_percent": 2.3,
        "cpu_freq_ghz": 1.61,
        "gpu_busy_percent": 0,
        "gpu_vram_used_bytes": 51052544,
        "gpu_vram_total_bytes": 8589934592,
        "memory": {"used_bytes": 2482814976, "total_bytes": 16682184704, "percent": 14.9},
        "swap": {"used_bytes": 199032832, "total_bytes": 4194299904, "percent": 4.7},
        "disk": {
            "mount": "/",
            "used_bytes": 38881128448,
            "free_bytes": 856531292160,
            "total_bytes": 943412031488,
            "percent": 4.1,
        },
        "temperatures": {
            "cpu": {"label": "CPU (Tctl)", "celsius": 30},
            "gpu": {"label": "GPU (edge)", "celsius": 35},
            "disk": {"label": "Диск", "celsius": None},
        },
        "network": {
            "interface": "wlx688fc920a0c8",
            "address": "192.168.1.73",
            "wifi_ssid": "Voyager",
            "wifi_signal_percent": 93,
            "rx_kib_per_s": 0.4,
            "tx_kib_per_s": 19.7,
        },
        "errors": [],
    },
    "docker": {
        "error": None,
        "containers": [
            {
                "name": "grafana",
                "image": "grafana/grafana:10.1.0",
                "state": "running",
                "status": "Up 4 hours (healthy)",
                "health": "healthy",
                "ports": "127.0.0.1:3000->3000/tcp",
                "project": "monitoring",
            }
        ],
        "summary": {
            "total": 1,
            "running": 1,
            "healthy": 1,
            "unhealthy": 0,
            "stopped": 0,
        },
    },
    "stands": [
        {
            "project": "stand-demo",
            "name": "demo",
            "port": 18080,
            "containers": ["stand-demo-api"],
            "running": 1,
            "total": 1,
        }
    ],
    "services": {
        "error": None,
        "items": [
            {
                "key": "docker",
                "label": "Docker",
                "state": "active",
                "active": True,
                "detail": "active",
            },
            {
                "key": "conky",
                "label": "Conky PC Widget",
                "state": "active",
                "active": True,
                "detail": "active",
            },
        ],
        "failed_units": [],
        "failed_user_units": [],
    },
}


class FakeDashboard:
    def snapshot(self) -> dict[str, Any]:
        return {"generated_at": "2026-12-28T00:00:00+00:00"}


class FakePC:
    def __init__(self) -> None:
        self.calls: list[bool] = []
        self.power_calls: list[str] = []
        self.power_result = ControlResult(True, "Перезагрузка ПК запланирована через 2 секунды")

    def overview(self, *, fresh: bool = False) -> dict[str, Any]:
        self.calls.append(fresh)
        return {
            "generated_at": "2026-12-28T00:00:00+00:00",
            "error": None,
            **SAMPLE,
        }

    def power(self, action: str) -> ControlResult:
        self.power_calls.append(action)
        return self.power_result


def _make_app(settings, pc: Any | None = None):
    pc = pc or FakePC()
    app = create_app(
        settings,
        password_hasher=FAST_HASHER,
        dashboard=FakeDashboard(),
        pc=pc,
    )
    app.state.auth.create_user("kate", "correct-horse-battery")
    return app, pc


def _bearer(client: TestClient) -> dict[str, str]:
    response = client.post(
        "/api/v1/auth/login",
        json={"username": "kate", "password": "correct-horse-battery", "client": "android"},
    )
    assert response.status_code == 200
    return {"Authorization": f"Bearer {response.json()['token']}"}


def test_pc_api_requires_auth_and_returns_overview(settings):
    app, fake = _make_app(settings)
    with TestClient(app) as client:
        unauthorized = client.get("/api/v1/pc/overview")
        assert unauthorized.status_code == 401

        headers = _bearer(client)
        response = client.get("/api/v1/pc/overview", headers=headers)
        assert response.status_code == 200
        body = response.json()
        assert body["error"] is None
        assert body["host"]["hostname"] == "pc-test"
        assert body["metrics"]["network"]["wifi_ssid"] == "Voyager"
        assert body["docker"]["summary"]["running"] == 1
        assert body["stands"][0]["port"] == 18080
        assert [item["key"] for item in body["services"]["items"]] == ["docker", "conky"]
        assert fake.calls == [False]

        fresh = client.get("/api/v1/pc/overview?fresh=1", headers=headers)
        assert fresh.status_code == 200
        assert fake.calls == [False, True]


def test_pc_service_returns_snapshot_and_caches():
    calls: list[tuple[str, str, float]] = []
    now = [100.0]

    def probe(host: str, script: str, timeout: float) -> CommandResult:
        calls.append((host, script, timeout))
        return CommandResult(0, json.dumps(SAMPLE), "")

    service = PCService("pc", timeout=7.0, ttl_seconds=5.0, probe=probe, clock=lambda: now[0])
    first = service.overview()
    assert first["error"] is None
    assert first["host"]["hostname"] == "pc-test"
    assert first["generated_at"].endswith("+00:00")
    assert len(calls) == 1
    assert calls[0][0] == "pc"
    assert calls[0][2] == 7.0

    now[0] = 101.0
    second = service.overview()
    assert second is first
    assert len(calls) == 1

    fresh = service.overview(fresh=True)
    assert len(calls) == 2
    assert fresh is not first


def test_pc_service_reports_ssh_errors():
    def fail(host: str, script: str, timeout: float) -> CommandResult:
        return CommandResult(255, "", "ssh: connect to host pc port 22: Connection refused")

    service = PCService("pc", probe=fail)
    data = service.overview()
    assert data["error"] == "ПК недоступен: ssh: connect to host pc port 22: Connection refused"
    assert data["host"] is None
    assert data["metrics"] is None
    assert data["stands"] == []

    def timeout(host: str, script: str, timeout: float) -> CommandResult:
        return CommandResult(124, "", "ssh pc: таймаут")

    assert PCService("pc", probe=timeout).overview()["error"] == "ПК недоступен: ssh pc: таймаут"


def test_pc_service_rejects_invalid_json():
    def broken(host: str, script: str, timeout: float) -> CommandResult:
        return CommandResult(0, "not json", "")

    data = PCService("pc", probe=broken).overview()
    assert data["error"] == "ПК вернул некорректные данные"


def test_pc_config_parsing(tmp_path):
    defaults = settings_from_path(tmp_path / "missing.toml")
    assert defaults.pc_ssh_host == "pc"
    assert defaults.pc_timeout_seconds == 8.0

    config_path = tmp_path / "config.toml"
    config_path.write_text(
        '[pc]\nssh_host = "pc.local"\ntimeout_seconds = 5\n',
        encoding="utf-8",
    )
    settings = settings_from_path(config_path)
    assert settings.pc_ssh_host == "pc.local"
    assert settings.pc_timeout_seconds == 5.0


def test_pc_service_power_actions():
    calls: list[tuple[str, str, float]] = []

    def power_run(host: str, action: str, timeout: float) -> CommandResult:
        calls.append((host, action, timeout))
        return CommandResult(0, "", "")

    service = PCService("pc", timeout=6.0, power_runner=power_run)
    reboot = service.power("reboot")
    assert reboot.ok is True
    assert reboot.details["action"] == "reboot"
    assert "2 секунды" in reboot.message
    shutdown = service.power("shutdown")
    assert shutdown.ok is True
    assert shutdown.details["action"] == "shutdown"
    assert calls == [("pc", "reboot", 6.0), ("pc", "shutdown", 6.0)]

    def failed(host: str, action: str, timeout: float) -> CommandResult:
        return CommandResult(1, "", "sudo: a password is required")

    failed_result = PCService("pc", power_runner=failed).power("shutdown")
    assert failed_result.ok is False
    assert "sudo: a password is required" in failed_result.message
    with pytest.raises(ValueError):
        service.power("sleep")


def test_pc_power_actions_require_word_and_audit(settings):
    app, fake = _make_app(settings)
    with TestClient(app) as client:
        headers = _bearer(client)
        catalog = client.get("/api/v1/server/actions", headers=headers).json()
        assert catalog["pc"]["reboot"]["action"] == "pc.reboot"
        assert catalog["pc"]["reboot"]["word"] == "ПЕРЕЗАГРУЗИТЬ"
        assert catalog["pc"]["shutdown"]["action"] == "pc.shutdown"
        assert catalog["pc"]["shutdown"]["word"] == "ВЫКЛЮЧИТЬ"

        requested = client.post(
            "/api/v1/server/actions/request",
            json={"action": "pc.reboot"},
            headers=headers,
        )
        assert requested.status_code == 200
        data = requested.json()
        assert data["requires_word"] is True
        assert data["label"] == "Перезагрузка ПК"

        wrong = client.post(
            "/api/v1/server/actions/confirm",
            json={"confirmation_id": data["confirmation_id"], "word": "да"},
            headers=headers,
        )
        assert wrong.status_code == 400
        assert wrong.json()["error"]["code"] == "confirm_word_invalid"
        assert fake.power_calls == []

        reboot_req = client.post(
            "/api/v1/server/actions/request",
            json={"action": "pc.reboot"},
            headers=headers,
        ).json()
        confirmed = client.post(
            "/api/v1/server/actions/confirm",
            json={"confirmation_id": reboot_req["confirmation_id"], "word": "ПЕРЕЗАГРУЗИТЬ"},
            headers=headers,
        )
        assert confirmed.status_code == 200
        assert confirmed.json()["status"] == "ok"
        assert fake.power_calls == ["reboot"]

        shutdown_req = client.post(
            "/api/v1/server/actions/request",
            json={"action": "pc.shutdown"},
            headers=headers,
        ).json()
        assert shutdown_req["requires_word"] is True
        shutdown_ok = client.post(
            "/api/v1/server/actions/confirm",
            json={"confirmation_id": shutdown_req["confirmation_id"], "word": "выключить"},
            headers=headers,
        )
        assert shutdown_ok.status_code == 200
        assert shutdown_ok.json()["status"] == "ok"
        assert fake.power_calls == ["reboot", "shutdown"]

        audit = client.get("/api/v1/server/audit", headers=headers).json()["items"]
        actions = [
            item["action"]
            for item in audit
            if item["event"] == "action_executed" and item["action"] in {"pc.reboot", "pc.shutdown"}
        ]
        assert actions == ["pc.shutdown", "pc.reboot"]
