from __future__ import annotations

import json
import logging
import os
import types
import urllib.error
from pathlib import Path
from typing import Any

import pytest

from whisperrig.config import OpenCodeUsageAccount
from whisperrig.inspector import CommandResult, InspectorSources, SystemInspector, http_health_check


def _write_metrics_tree(tmp_path: Path) -> tuple[Path, Path]:
    proc = tmp_path / "proc"
    sys_root = tmp_path / "sys"
    proc.mkdir()
    sys_root.mkdir()
    (proc / "stat").write_text("cpu  100 0 100 800 0 0 0 0 0 0\n", encoding="utf-8")
    (proc / "loadavg").write_text("0.50 0.40 0.30 1/100 123\n", encoding="utf-8")
    (proc / "uptime").write_text("9656.99 108393.43\n", encoding="utf-8")
    (proc / "cpuinfo").write_text(
        "processor\t: 0\ncpu MHz\t\t: 2000.000\nprocessor\t: 1\ncpu MHz\t\t: 3000.000\n",
        encoding="utf-8",
    )
    (proc / "meminfo").write_text(
        "MemTotal:       1000 kB\nMemFree:         100 kB\nBuffers:          50 kB\n"
        "Cached:          150 kB\nSwapTotal:       500 kB\nSwapFree:        400 kB\n",
        encoding="utf-8",
    )
    for name, chip, value in (
        ("hwmon0", "k10temp", 60500),
        ("hwmon1", "amdgpu", 55000),
        ("hwmon2", "nvme", 40850),
    ):
        hwmon = sys_root / "class" / "hwmon" / name
        hwmon.mkdir(parents=True)
        (hwmon / "name").write_text(chip + "\n", encoding="utf-8")
        (hwmon / "temp1_input").write_text(f"{value}\n", encoding="utf-8")
    gpu = sys_root / "class" / "drm" / "card0" / "device"
    gpu.mkdir(parents=True)
    (gpu / "gpu_busy_percent").write_text("7\n", encoding="utf-8")
    for iface, rx, tx in (("enp2s0", 1024, 2048), ("wlp3s0", 0, 0)):
        net = sys_root / "class" / "net" / iface / "statistics"
        net.mkdir(parents=True)
        (net / "rx_bytes").write_text(f"{rx}\n", encoding="utf-8")
        (net / "tx_bytes").write_text(f"{tx}\n", encoding="utf-8")
    return proc, sys_root


def _sources(tmp_path: Path, proc: Path, sys_root: Path, **kwargs: Any) -> InspectorSources:
    defaults: dict[str, Any] = {
        "proc_root": proc,
        "sys_root": sys_root,
        "disk_path": Path("/"),
        "backup_dir": tmp_path / "backup",
        "dispatcher_status_file": tmp_path / "status.json",
        "jarvis_state_dir": tmp_path / "jarvis",
        "opencode_auth_file": tmp_path / "auth.json",
    }
    defaults.update(kwargs)
    return InspectorSources(**defaults)


def test_metrics_recalculate_rates_and_values(tmp_path):
    proc, sys_root = _write_metrics_tree(tmp_path)
    mono = [100.0]
    sources = _sources(
        tmp_path,
        proc,
        sys_root,
        disk_statvfs=lambda _path: types.SimpleNamespace(
            f_frsize=4096, f_blocks=1000, f_bfree=700, f_bavail=600
        ),
        clock=lambda: 1000.0,
        monotonic=lambda: mono[0],
    )
    inspector = SystemInspector(sources)

    (proc / "stat").write_text("cpu  300 0 300 1400 0 0 0 0 0 0\n", encoding="utf-8")
    (sys_root / "class/net/enp2s0/statistics/rx_bytes").write_text("3072\n", encoding="utf-8")
    (sys_root / "class/net/enp2s0/statistics/tx_bytes").write_text("6144\n", encoding="utf-8")
    mono[0] = 101.0

    data = inspector.metrics()
    assert data["errors"] == []
    assert data["uptime_seconds"] == 9656
    assert data["cpu_percent"] == 40.0
    assert data["load_average"] == [0.5, 0.4, 0.3]
    assert data["cpu_freq_ghz"] == 2.5
    assert data["gpu_busy_percent"] == 7
    assert data["memory"] == {"used_bytes": 716800, "total_bytes": 1024000, "percent": 70.0}
    assert data["swap"] == {"used_bytes": 102400, "total_bytes": 512000, "percent": 20.0}
    assert data["disk"] == {
        "mount": "/",
        "used_bytes": 1_228_800,
        "free_bytes": 2_457_600,
        "total_bytes": 4_096_000,
        "percent": 33.3,
    }
    assert data["temperatures"]["cpu"] == {"label": "CPU (Tctl)", "celsius": 60.5}
    assert data["temperatures"]["gpu"] == {"label": "GPU (edge)", "celsius": 55.0}
    assert data["temperatures"]["nvme"] == {"label": "NVMe", "celsius": 40.9}
    network = {item["interface"]: item for item in data["network"]}
    assert network["enp2s0"]["rx_kib_per_s"] == 2.0
    assert network["enp2s0"]["tx_kib_per_s"] == 4.0
    assert network["wlp3s0"]["rx_kib_per_s"] == 0.0


def test_metrics_missing_sources_report_errors_not_fake_values(tmp_path):
    proc = tmp_path / "proc"
    sys_root = tmp_path / "sys"
    proc.mkdir()
    sys_root.mkdir()

    def failing_statvfs(_path: str) -> Any:
        raise OSError("нет диска")

    sources = _sources(
        tmp_path,
        proc,
        sys_root,
        disk_statvfs=failing_statvfs,
        clock=lambda: 1000.0,
        monotonic=lambda: 100.0,
    )
    data = SystemInspector(sources).metrics()

    assert data["cpu_percent"] is None
    assert data["load_average"] is None
    assert data["uptime_seconds"] is None
    assert data["memory"] is None
    assert data["swap"] is None
    assert data["disk"] is None
    assert all(item["celsius"] is None for item in data["temperatures"].values())
    assert data["network"][0]["rx_kib_per_s"] is None
    assert any("stat" in error for error in data["errors"])
    assert any("hwmon" in error for error in data["errors"])
    assert any("диска" in error for error in data["errors"])


def test_services_parse_states_and_failure(tmp_path):
    def fake_run(args: Any, timeout: float = 2.0) -> CommandResult:
        if args[:2] == ["pgrep", "-f"]:
            return CommandResult(0, "12345\n", "")
        assert args[:3] == ["systemctl", "--user", "is-active"]
        assert timeout > 0
        return CommandResult(
            0,
            "active\ninactive\nfailed\nactivating\nactive\nactive\nactive\nactive\n",
            "",
        )

    inspector = SystemInspector(InspectorSources(proc_root=tmp_path, sys_root=tmp_path, run_command=fake_run))
    result = inspector.services()
    assert result["error"] is None
    items = {item["unit"]: item for item in result["items"]}
    assert items["youtrack-dispatcher"]["active"] is True
    assert items["jarvis-voice"]["state"] == "inactive"
    assert items["jarvis-voice"]["active"] is False
    assert items["opencode-server"]["state"] == "failed"
    assert items["opencode-server-stepan"]["state"] == "activating"
    assert items["opentunnel-default"]["active"] is True
    assert items["yandex-disk"]["active"] is True
    assert items["aurora-tunnel"]["active"] is True
    assert items["whisperrig"]["active"] is True

    def failing_run(args: Any, timeout: float = 2.0) -> CommandResult:
        raise TimeoutError("нет systemctl")

    broken = SystemInspector(InspectorSources(proc_root=tmp_path, sys_root=tmp_path, run_command=failing_run))
    failed = broken.services()
    assert failed["error"] == "Не удалось проверить сервисы: TimeoutError"
    assert all(item["state"] is None and item["error"] for item in failed["items"])


def test_services_deactivating_reports_remaining_processes(tmp_path):
    def fake_run(args: Any, timeout: float = 2.0) -> CommandResult:
        if args[:2] == ["pgrep", "-f"]:
            return CommandResult(0, "12345\n", "")
        if args[:3] == ["systemctl", "--user", "is-active"]:
            return CommandResult(
                0,
                "deactivating\ndeactivating\nactive\nactive\nactive\nactive\nactive\nactive\n",
                "",
            )
        if args[:3] == ["systemctl", "--user", "show"]:
            if args[3] == "youtrack-dispatcher.service":
                return CommandResult(0, "MainPID=0\nTasksCurrent=3\n", "")
            if args[3] == "jarvis-voice.service":
                return CommandResult(0, "MainPID=1234\nTasksCurrent=5\n", "")
        raise AssertionError(args)

    inspector = SystemInspector(InspectorSources(proc_root=tmp_path, sys_root=tmp_path, run_command=fake_run))
    result = inspector.services()
    items = {item["unit"]: item for item in result["items"]}
    assert items["youtrack-dispatcher"]["state"] == "deactivating"
    assert items["youtrack-dispatcher"]["main_pid"] == 0
    assert items["youtrack-dispatcher"]["remaining_processes"] == 3
    assert items["jarvis-voice"]["main_pid"] == 1234
    assert items["jarvis-voice"]["remaining_processes"] is None
    assert items["opencode-server"]["remaining_processes"] is None


def test_services_yandex_disk_daemon_down(tmp_path):
    def fake_run(args: Any, timeout: float = 2.0) -> CommandResult:
        if args[:2] == ["pgrep", "-f"]:
            return CommandResult(1, "", "")
        return CommandResult(0, "active\nactive\nactive\nactive\nactive\nactive\nactive\nactive\n", "")

    inspector = SystemInspector(InspectorSources(proc_root=tmp_path, sys_root=tmp_path, run_command=fake_run))
    result = inspector.services()
    item = next(item for item in result["items"] if item["unit"] == "yandex-disk")
    assert item["state"] == "inactive"
    assert item["active"] is False


def test_services_yandex_disk_process_check_error(tmp_path):
    def fake_run(args: Any, timeout: float = 2.0) -> CommandResult:
        if args[:2] == ["pgrep", "-f"]:
            raise TimeoutError("pgrep висит")
        return CommandResult(0, "active\nactive\nactive\nactive\nactive\nactive\nactive\nactive\n", "")

    inspector = SystemInspector(InspectorSources(proc_root=tmp_path, sys_root=tmp_path, run_command=fake_run))
    result = inspector.services()
    item = next(item for item in result["items"] if item["unit"] == "yandex-disk")
    assert item["active"] is True
    assert "процесс yandex-disk" in item["error"]


def test_docker_parse_health_and_errors(tmp_path):
    output = (
        "youtrack|running|Up 3 hours\n"
        "Grafana|running|Up 3 hours (healthy)\n"
        "stopped|exited|Exited (0) 2 hours ago\n"
        "prometheus|running|Up 3 hours\n"
        "sick|running|Up 1 minute (unhealthy)\n"
        "starting|running|Up 5 seconds (health: starting)\n"
    )

    def ok_run(args: Any, timeout: float = 3.0) -> CommandResult:
        assert args[:2] == ["docker", "ps"]
        return CommandResult(0, output, "")

    inspector = SystemInspector(InspectorSources(proc_root=tmp_path, sys_root=tmp_path, run_command=ok_run))
    result = inspector.docker()
    assert result["error"] is None
    assert [item["name"] for item in result["containers"]] == [
        "Grafana",
        "prometheus",
        "sick",
        "starting",
        "stopped",
        "youtrack",
    ]
    by_name = {item["name"]: item for item in result["containers"]}
    assert by_name["Grafana"]["health"] == "healthy"
    assert by_name["sick"]["health"] == "unhealthy"
    assert by_name["starting"]["health"] == "starting"
    assert by_name["youtrack"]["health"] is None
    assert result["summary"] == {
        "total": 6,
        "running": 5,
        "healthy": 1,
        "unhealthy": 1,
        "stopped": 1,
    }

    def fail_run(args: Any, timeout: float = 3.0) -> CommandResult:
        return CommandResult(1, "", "Cannot connect to the Docker daemon")

    broken = SystemInspector(
        InspectorSources(proc_root=tmp_path, sys_root=tmp_path, run_command=fail_run)
    ).docker()
    assert "Cannot connect to the Docker daemon" in broken["error"]
    assert broken["containers"] == []
    assert broken["summary"]["total"] == 0

    def raise_run(args: Any, timeout: float = 3.0) -> CommandResult:
        raise TimeoutError("docker висит")

    timed_out = SystemInspector(
        InspectorSources(proc_root=tmp_path, sys_root=tmp_path, run_command=raise_run)
    ).docker()
    assert timed_out["error"] == "Docker недоступен: TimeoutError"


def test_checks_http_tcp_and_docker_summary(tmp_path):
    seen: list[str] = []
    health_seen: list[str] = []

    def fake_http(url: str, timeout: float) -> tuple[bool, str]:
        seen.append(url)
        if "3000" in url:
            return False, "HTTP 503"
        return True, "HTTP 200"

    def fake_health(url: str, timeout: float) -> tuple[bool, str]:
        health_seen.append(url)
        return True, "status UP"

    def fake_tcp(host: str, port: int, timeout: float) -> tuple[bool, str]:
        assert host == "127.0.0.1"
        assert port == 5432
        return True, f"порт {port} доступен"

    inspector = SystemInspector(
        InspectorSources(
            proc_root=tmp_path,
            sys_root=tmp_path,
            http_check=fake_http,
            health_check=fake_health,
            tcp_check=fake_tcp,
        )
    )
    docker_summary = {
        "error": None,
        "containers": [],
        "summary": {"total": 2, "running": 1, "healthy": 0, "unhealthy": 0, "stopped": 1},
    }
    result = inspector.checks(docker_summary)
    items = {item["key"]: item for item in result["items"]}
    assert health_seen == ["http://127.0.0.1:5222/actuator/health"]
    assert items["app"]["ok"] is True
    assert items["app"]["detail"] == "status UP"
    assert items["prometheus"]["ok"] is True
    assert items["grafana"]["ok"] is False
    assert items["grafana"]["error"] == "HTTP 503"
    assert items["postgresql"]["ok"] is True
    assert items["youtrack"]["ok"] is True
    assert items["docker"]["ok"] is False
    assert items["docker"]["error"] == "проблемных контейнеров: 1"
    assert len(seen) == 3


def test_app_check_fails_when_health_status_down(tmp_path):
    def fake_http(url: str, timeout: float) -> tuple[bool, str]:
        return True, "HTTP 200"

    def fake_health(url: str, timeout: float) -> tuple[bool, str]:
        assert url == "http://127.0.0.1:5222/actuator/health"
        return False, "status DOWN"

    inspector = SystemInspector(
        InspectorSources(
            proc_root=tmp_path,
            sys_root=tmp_path,
            http_check=fake_http,
            health_check=fake_health,
        )
    )
    docker_summary = {
        "error": None,
        "containers": [],
        "summary": {"total": 0, "running": 0, "healthy": 0, "unhealthy": 0, "stopped": 0},
    }
    items = {item["key"]: item for item in inspector.checks(docker_summary)["items"]}
    assert items["app"]["ok"] is False
    assert items["app"]["detail"] == "status DOWN"
    assert items["app"]["error"] == "status DOWN"


def test_http_health_check_requires_http_200_and_status_up(monkeypatch):
    class FakeResponse:
        def __init__(self, status: int, body: str) -> None:
            self.status = status
            self._body = body

        def read(self, size=-1) -> bytes:
            return self._body.encode("utf-8")

        def __enter__(self) -> FakeResponse:
            return self

        def __exit__(self, *args: Any) -> bool:
            return False

    def fake_urlopen(status: int, body: str):
        def opener(url: str, timeout: float) -> FakeResponse:
            return FakeResponse(status, body)

        return opener

    monkeypatch.setattr(
        "whisperrig.inspector.urllib.request.urlopen",
        fake_urlopen(200, '{"status": "UP", "components": {"db": {"status": "UP"}}}'),
    )
    assert http_health_check("http://127.0.0.1:5222/actuator/health", 1.0) == (True, "status UP")

    monkeypatch.setattr(
        "whisperrig.inspector.urllib.request.urlopen",
        fake_urlopen(200, '{"status": "DOWN", "components": {"db": {"status": "DOWN"}}}'),
    )
    assert http_health_check("http://127.0.0.1:5222/actuator/health", 1.0) == (False, "status DOWN")

    monkeypatch.setattr(
        "whisperrig.inspector.urllib.request.urlopen",
        fake_urlopen(200, "not json"),
    )
    assert http_health_check("http://127.0.0.1:5222/actuator/health", 1.0) == (
        False,
        "некорректный ответ health",
    )

    def raise_503(url: str, timeout: float) -> Any:
        raise urllib.error.HTTPError(url, 503, "Service Unavailable", {}, None)

    monkeypatch.setattr("whisperrig.inspector.urllib.request.urlopen", raise_503)
    assert http_health_check("http://127.0.0.1:5222/actuator/health", 1.0) == (
        False,
        "HTTP 503",
    )


def test_checks_exceptions_become_errors(tmp_path):
    def failing_http(url: str, timeout: float) -> tuple[bool, str]:
        raise RuntimeError("boom")

    def failing_health(url: str, timeout: float) -> tuple[bool, str]:
        raise RuntimeError("boom")

    def failing_tcp(host: str, port: int, timeout: float) -> tuple[bool, str]:
        raise OSError("нет порта")

    inspector = SystemInspector(
        InspectorSources(
            proc_root=tmp_path,
            sys_root=tmp_path,
            http_check=failing_http,
            health_check=failing_health,
            tcp_check=failing_tcp,
        )
    )
    docker_error = {"error": "Docker недоступен: TimeoutError", "containers": [], "summary": {}}
    result = inspector.checks(docker_error)
    items = {item["key"]: item for item in result["items"]}
    assert items["app"]["ok"] is False
    assert items["app"]["detail"] == "ошибка проверки: RuntimeError"
    assert items["postgresql"]["ok"] is False
    assert items["postgresql"]["detail"] == "ошибка проверки: OSError"
    assert items["docker"]["ok"] is False
    assert items["docker"]["error"] == "Docker недоступен: TimeoutError"


@pytest.mark.parametrize(
    ("age_days", "expected_status", "expected_detail"),
    [
        (1, "ok", "1 дн назад"),
        (5, "warning", "5 дн назад"),
        (8, "error", "8 дн назад"),
    ],
)
def test_backup_status_by_freshness(tmp_path, age_days, expected_status, expected_detail):
    backup_dir = tmp_path / "pg"
    backup_dir.mkdir()
    now = 1_700_000_000.0
    newest = backup_dir / "spending_tracker-2026-12-25.dump"
    newest.write_bytes(b"dump")
    old = backup_dir / "spending_tracker-2026-12-19.dump"
    old.write_bytes(b"old")
    os.utime(newest, (now - age_days * 86400, now - age_days * 86400))
    os.utime(old, (now - 30 * 86400, now - 30 * 86400))
    inspector = SystemInspector(
        InspectorSources(
            proc_root=tmp_path,
            sys_root=tmp_path,
            backup_dir=backup_dir,
            clock=lambda: now,
        )
    )
    result = inspector.backup()
    assert result["error"] is None
    assert result["status"] == expected_status
    assert result["latest_file"] == newest.name
    assert result["detail"] == expected_detail
    assert result["age_seconds"] == age_days * 86400


def test_backup_missing_dir_and_no_dumps(tmp_path):
    inspector = SystemInspector(
        InspectorSources(proc_root=tmp_path, sys_root=tmp_path, backup_dir=tmp_path / "missing")
    )
    missing = inspector.backup()
    assert missing["status"] == "error"
    assert "недоступен" in missing["error"]
    assert missing["latest_file"] is None

    empty = tmp_path / "pg"
    empty.mkdir()
    inspector = SystemInspector(InspectorSources(proc_root=tmp_path, sys_root=tmp_path, backup_dir=empty))
    no_dumps = inspector.backup()
    assert no_dumps["status"] == "error"
    assert no_dumps["error"] == "Дампов бэкапа не найдено"
    assert no_dumps["latest_file"] is None


def test_youtrack_whisperrig_and_magic_context_backup_statuses(tmp_path):
    now = 1_700_000_000.0
    pg = tmp_path / "pg"
    yt = tmp_path / "youtrack"
    wr = tmp_path / "bd-whisperring"
    mc = tmp_path / "magic-context"
    for d in (pg, yt, wr, mc):
        d.mkdir()
    pg_file = pg / "spending_tracker-2026-12-25.dump"
    yt_file = yt / "2026-12-25-04-30-00.tar.gz"
    wr_file = wr / "whisperrig-2026-12-25.db"
    mc_file = mc / "magic-context-2026-12-25.db"
    for f in (pg_file, yt_file, wr_file, mc_file):
        f.write_bytes(b"backup")
        os.utime(f, (now - 3600, now - 3600))
    inspector = SystemInspector(
        InspectorSources(
            proc_root=tmp_path,
            sys_root=tmp_path,
            backup_dir=pg,
            youtrack_backup_dir=yt,
            whisperrig_backup_dir=wr,
            magic_context_backup_dir=mc,
            clock=lambda: now,
        )
    )
    data = inspector.backups()
    assert set(data) == {"postgresql", "youtrack", "whisperrig", "magic_context"}
    for key, expected_file in (
        ("postgresql", pg_file.name),
        ("youtrack", yt_file.name),
        ("whisperrig", wr_file.name),
        ("magic_context", mc_file.name),
    ):
        item = data[key]
        assert item["error"] is None
        assert item["status"] == "ok"
        assert item["latest_file"] == expected_file
        assert item["detail"] == "1 ч назад"

    (wr_file).unlink()
    wr_result = SystemInspector(
        InspectorSources(
            proc_root=tmp_path,
            sys_root=tmp_path,
            whisperrig_backup_dir=wr,
            clock=lambda: now,
        )
    ).whisperrig_backup()
    assert wr_result["status"] == "error"
    assert wr_result["error"] == "Копий бэкапа WhisperRig не найдено"

    (mc_file).unlink()
    mc_result = SystemInspector(
        InspectorSources(
            proc_root=tmp_path,
            sys_root=tmp_path,
            magic_context_backup_dir=mc,
            clock=lambda: now,
        )
    ).magic_context_backup()
    assert mc_result["status"] == "error"
    assert mc_result["error"] == "Копий бэкапа Magic Context не найдено"


def _usage_payload() -> dict[str, Any]:
    return {
        "product": "go-plus",
        "access": {
            "meters": {
                "fiveHour": {
                    "usedMicroCents": "1290476433",
                    "limitMicroCents": "4800000000",
                    "resetsAt": "2026-12-27T08:45:03.000Z",
                },
                "week": {
                    "usedMicroCents": "5493177187",
                    "limitMicroCents": "12000000000",
                    "resetsAt": "2027-01-04T00:00:00.000Z",
                },
                "month": {
                    "usedMicroCents": "16874908002",
                    "limitMicroCents": "24000000000",
                    "resetsAt": "2027-01-29T03:41:48.000Z",
                },
            }
        },
    }


def test_opencode_go_usage_parses_caches_and_hides_key(tmp_path):
    auth_file = tmp_path / "auth.json"
    secret = "sk-test-secret-key"
    auth_file.write_text(json.dumps({"opencode-go": {"key": secret}}), encoding="utf-8")
    mono = [100.0]
    calls: list[dict[str, str]] = []

    def fake_fetch(url: str, headers: dict[str, str], timeout: float) -> dict[str, Any]:
        calls.append(headers)
        assert headers["Authorization"] == f"Bearer {secret}"
        assert url == "https://opencode.ai/console/api/go/status"
        assert timeout > 0
        return _usage_payload()

    inspector = SystemInspector(
        InspectorSources(
            proc_root=tmp_path,
            sys_root=tmp_path,
            opencode_auth_file=auth_file,
            fetch_json=fake_fetch,
            monotonic=lambda: mono[0],
            usage_cache_ttl=20.0,
            usage_refresh_background=False,
        )
    )
    first = inspector.opencode_go()
    assert first["error"] is None
    assert first["plan"] == "OpenCode Go Plus"
    assert first["note"] is None
    meters = {item["key"]: item for item in first["meters"]}
    assert meters["fiveHour"]["label"] == "За пять часов"
    assert meters["fiveHour"]["used_percent"] == 27
    assert meters["fiveHour"]["remaining_percent"] == 73
    assert meters["week"]["used_percent"] == 46
    assert meters["month"]["used_percent"] == 70
    assert meters["fiveHour"]["used_usd"] == 12.9
    assert meters["fiveHour"]["limit_usd"] == 48.0
    assert meters["fiveHour"]["resets_at"] == "2026-12-27T08:45:03.000Z"
    assert all(item["exhausted"] is False for item in first["meters"])
    assert len(first["accounts"]) == 1
    assert first["accounts"][0]["id"] == "default"
    assert secret not in json.dumps(first, ensure_ascii=False)

    second = inspector.opencode_go()
    assert second == first
    assert len(calls) == 1
    mono[0] = 121.0
    third = inspector.opencode_go()
    assert len(calls) == 2
    assert third["error"] is None
    assert secret not in json.dumps(third, ensure_ascii=False)


def test_opencode_go_errors_do_not_leak_key(tmp_path, caplog):
    auth_file = tmp_path / "auth.json"
    secret = "sk-test-secret-key"
    auth_file.write_text(json.dumps({"opencode-go": {"key": secret}}), encoding="utf-8")

    def fail_http(url: str, headers: dict[str, str], timeout: float) -> dict[str, Any]:
        raise urllib.error.HTTPError(url, 401, "Unauthorized", {}, None)

    inspector = SystemInspector(
        InspectorSources(
            proc_root=tmp_path,
            sys_root=tmp_path,
            opencode_auth_file=auth_file,
            fetch_json=fail_http,
            monotonic=lambda: 100.0,
            usage_refresh_background=False,
        )
    )
    with caplog.at_level(logging.WARNING):
        result = inspector.opencode_go()
    assert result["error"] == "Не удалось получить статистику подписки OpenCode Go (HTTP 401)"
    assert result["meters"] == []
    assert result["plan"] is None
    assert secret not in json.dumps(result, ensure_ascii=False)
    assert secret not in caplog.text

    def fail_generic(url: str, headers: dict[str, str], timeout: float) -> dict[str, Any]:
        raise RuntimeError(f"сбой с {secret}")

    inspector = SystemInspector(
        InspectorSources(
            proc_root=tmp_path,
            sys_root=tmp_path,
            opencode_auth_file=auth_file,
            fetch_json=fail_generic,
            monotonic=lambda: 100.0,
            usage_refresh_background=False,
        )
    )
    with caplog.at_level(logging.WARNING):
        result = inspector.opencode_go()
    assert result["error"] == "Не удалось получить статистику подписки OpenCode Go"
    assert secret not in json.dumps(result, ensure_ascii=False)
    assert secret not in caplog.text


def test_opencode_go_background_refresh_returns_loading_first(tmp_path):
    import threading

    auth_file = tmp_path / "auth.json"
    auth_file.write_text(json.dumps({"opencode-go": {"key": "sk-test"}}), encoding="utf-8")
    started = threading.Event()
    release = threading.Event()

    def slow_fetch(url: str, headers: dict[str, str], timeout: float) -> dict[str, Any]:
        started.set()
        release.wait(2.0)
        return _usage_payload()

    inspector = SystemInspector(
        InspectorSources(
            proc_root=tmp_path,
            sys_root=tmp_path,
            opencode_auth_file=auth_file,
            fetch_json=slow_fetch,
            monotonic=lambda: 100.0,
            usage_refresh_background=True,
        )
    )
    first = inspector.opencode_go()
    assert first["error"] is None
    assert first["plan"] is None
    assert first["meters"] == []
    assert first["note"] == "Данные загружаются…"
    assert started.wait(1.0)
    release.set()


def test_opencode_go_missing_auth_and_key(tmp_path):
    missing = SystemInspector(
        InspectorSources(
            proc_root=tmp_path,
            sys_root=tmp_path,
            opencode_auth_file=tmp_path / "missing.json",
            usage_refresh_background=False,
        )
    ).opencode_go()
    assert missing["error"] == "Не удалось прочитать auth.json OpenCode"

    auth_file = tmp_path / "auth.json"
    auth_file.write_text(json.dumps({"opencode-go": {}}), encoding="utf-8")
    no_key = SystemInspector(
        InspectorSources(
            proc_root=tmp_path,
            sys_root=tmp_path,
            opencode_auth_file=auth_file,
            usage_refresh_background=False,
        )
    ).opencode_go()
    assert no_key["error"] == "Ключ opencode-go не найден в auth.json"
    assert no_key["meters"] == []


def test_opencode_go_multiple_accounts_and_export_format(tmp_path):
    server_auth = tmp_path / "server-auth.json"
    laptop_auth = tmp_path / "gigabit-auth.json"
    server_key = "sk-server-secret"
    laptop_key = "sk-laptop-secret"
    server_auth.write_text(json.dumps({"opencode-go": {"key": server_key}}), encoding="utf-8")
    laptop_auth.write_text(
        json.dumps(
            [
                {
                    "id": "cred_1",
                    "integrationID": "opencode-go",
                    "label": "OpenCode Go",
                    "active": True,
                    "value": {"type": "key", "key": laptop_key},
                }
            ]
        ),
        encoding="utf-8",
    )

    def fake_fetch(url: str, headers: dict[str, str], timeout: float) -> dict[str, Any]:
        if headers["Authorization"] == f"Bearer {server_key}":
            return _usage_payload()
        assert headers["Authorization"] == f"Bearer {laptop_key}"
        return {
            "product": "go-teams",
            "access": {
                "meters": {
                    "fiveHour": {"usedMicroCents": "492284685", "limitMicroCents": "1200000000"},
                    "week": {"usedMicroCents": "492284685", "limitMicroCents": "3000000000"},
                    "month": {"usedMicroCents": "492284685", "limitMicroCents": "6000000000"},
                }
            },
        }

    inspector = SystemInspector(
        InspectorSources(
            proc_root=tmp_path,
            sys_root=tmp_path,
            opencode_usage_accounts=(
                OpenCodeUsageAccount("server-account", "server-account", server_auth),
                OpenCodeUsageAccount("laptop-account", "laptop-account", laptop_auth),
            ),
            fetch_json=fake_fetch,
            monotonic=lambda: 100.0,
            usage_refresh_background=False,
        )
    )
    result = inspector.opencode_go()
    assert result["error"] is None
    assert result["plan"] == "OpenCode Go Plus"
    accounts = result["accounts"]
    assert [item["id"] for item in accounts] == ["server-account", "laptop-account"]
    assert [item["label"] for item in accounts] == ["server-account", "laptop-account"]
    assert accounts[0]["plan"] == "OpenCode Go Plus"
    assert accounts[1]["plan"] == "OpenCode Go Teams"
    assert [meter["key"] for meter in accounts[1]["meters"]] == ["fiveHour", "week", "month"]
    assert accounts[1]["meters"][0]["used_percent"] == 41
    assert accounts[1]["meters"][0]["limit_usd"] == 12.0
    serialized = json.dumps(result, ensure_ascii=False)
    assert server_key not in serialized
    assert laptop_key not in serialized


def test_opencode_go_multiple_accounts_keep_errors_isolated(tmp_path):
    working_auth = tmp_path / "working-auth.json"
    working_auth.write_text(json.dumps({"opencode-go": {"key": "sk-working"}}), encoding="utf-8")

    def fake_fetch(url: str, headers: dict[str, str], timeout: float) -> dict[str, Any]:
        if headers["Authorization"] == "Bearer sk-working":
            return _usage_payload()
        raise urllib.error.HTTPError(url, 401, "Unauthorized", {}, None)

    inspector = SystemInspector(
        InspectorSources(
            proc_root=tmp_path,
            sys_root=tmp_path,
            opencode_usage_accounts=(
                OpenCodeUsageAccount("bad", "Плохой ключ", tmp_path / "missing.json"),
                OpenCodeUsageAccount("good", "Рабочий ключ", working_auth),
            ),
            fetch_json=fake_fetch,
            monotonic=lambda: 100.0,
            usage_refresh_background=False,
        )
    )
    result = inspector.opencode_go()
    accounts = result["accounts"]
    assert accounts[0]["error"] == "Не удалось прочитать auth.json OpenCode"
    assert accounts[0]["meters"] == []
    assert accounts[1]["error"] is None
    assert len(accounts[1]["meters"]) == 3
    assert "sk-working" not in json.dumps(result, ensure_ascii=False)


def test_dispatcher_status_read_and_missing(tmp_path):
    status_file = tmp_path / "status.json"
    status_file.write_text(
        json.dumps(
            {
                "active_jobs": [
                    {
                        "project": "WhisperRig",
                        "issue": "WR-2",
                        "role": "developer",
                        "user": "Kate",
                        "agent": "kate-developer",
                        "started_at": 1798305367717,
                        "elapsed_seconds": 123,
                        "log_name": "20261227-015039-WR-2-developer.log",
                        "log_size_kb": 42,
                        "secret": "не-передавать",
                    }
                ],
                "last_job": {
                    "issue": "JRV-1",
                    "role": "docs",
                    "outcome": "success",
                    "finished_at": 1798304957051,
                },
                "error_count": 2,
                "last_error": {"text": "таймаут", "at": 1798305000000},
                "last_poll_at": 1798305397724,
                "last_project": "WhisperRig",
            }
        ),
        encoding="utf-8",
    )
    inspector = SystemInspector(
        InspectorSources(proc_root=tmp_path, sys_root=tmp_path, dispatcher_status_file=status_file)
    )
    result = inspector.dispatcher_status()
    assert result["error"] is None
    assert result["active_jobs"] == [
        {
            "issue": "WR-2",
            "role": "developer",
            "project": "WhisperRig",
            "agent": "kate-developer",
            "user": "Kate",
            "started_at": 1798305367717,
            "elapsed_seconds": 123,
            "log_name": "20261227-015039-WR-2-developer.log",
            "log_size_kb": 42,
        }
    ]
    assert result["last_job"]["issue"] == "JRV-1"
    assert result["error_count"] == 2
    assert result["last_error"] == {"text": "таймаут", "at": 1798305000000}
    assert result["last_poll_at"] == 1798305397724
    assert result["last_project"] == "WhisperRig"

    status_file.write_text("не json", encoding="utf-8")
    broken = inspector.dispatcher_status()
    assert broken["error"] == "Не удалось прочитать статус диспетчера"
    assert broken["active_jobs"] == []

    missing = SystemInspector(
        InspectorSources(proc_root=tmp_path, sys_root=tmp_path, dispatcher_status_file=tmp_path / "none.json")
    ).dispatcher_status()
    assert missing["error"] == "Файл статуса диспетчера не найден"


def test_jarvis_state_read_and_errors(tmp_path):
    state_dir = tmp_path / "jarvis"
    state_dir.mkdir()
    (state_dir / "settings.json").write_text(json.dumps({"opencode_enabled": True}), encoding="utf-8")
    (state_dir / "alarm_state.json").write_text(json.dumps({"enabled": False}), encoding="utf-8")
    (state_dir / "reminders.json").write_text(json.dumps({"items": [{}, {}]}), encoding="utf-8")
    inspector = SystemInspector(
        InspectorSources(proc_root=tmp_path, sys_root=tmp_path, jarvis_state_dir=state_dir)
    )
    result = inspector.jarvis_state()
    assert result == {
        "error": None,
        "reminders_count": 2,
        "alarm_enabled": False,
        "opencode_enabled": True,
    }

    (state_dir / "reminders.json").unlink()
    (state_dir / "alarm_state.json").write_text("[]", encoding="utf-8")
    broken = inspector.jarvis_state()
    assert broken["reminders_count"] is None
    assert broken["alarm_enabled"] is None
    assert "Нет файла reminders.json" in broken["error"]
    assert "Некорректный alarm_state.json" in broken["error"]
