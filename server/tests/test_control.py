from __future__ import annotations

import subprocess
from pathlib import Path

import pytest

from whisperrig.control import (
    ALLOWED_UNITS,
    RESTART_ONLY_UNITS,
    SERVICE_ACTION_TIMEOUT_SECONDS,
    SERVICE_STOP_TIMEOUT_SECONDS,
    ServiceControl,
)
from whisperrig.inspector import CommandResult


class Recorder:
    def __init__(self, results: list[CommandResult | Exception]) -> None:
        self.calls: list[tuple[list[str], float]] = []
        self.results = results

    def __call__(self, args: list[str], timeout: float = 2.0) -> CommandResult:
        self.calls.append((list(args), timeout))
        result = self.results.pop(0) if self.results else CommandResult(0, "", "")
        if isinstance(result, Exception):
            raise result
        return result


def test_allowed_units_exclude_whisperrig():
    assert list(ALLOWED_UNITS) == [
        "youtrack-dispatcher",
        "jarvis-voice",
        "opencode-server",
        "opencode-server-stepan",
        "opentunnel-default",
    ]
    assert "whisperrig" not in ALLOWED_UNITS


def test_service_runs_exact_systemctl_args_and_errors():
    runner = Recorder([CommandResult(0, "", ""), CommandResult(1, "", "Unit broke\nfail")])
    control = ServiceControl(run=runner)
    ok = control.service("restart", "jarvis-voice")
    assert ok.ok is True
    assert "Команда перезапуска отправлена" in ok.message
    assert ok.details == {"unit": "jarvis-voice", "service_action": "restart"}
    assert runner.calls[0][0] == [
        "systemctl",
        "--user",
        "--no-block",
        "restart",
        "jarvis-voice.service",
    ]
    assert runner.calls[0][1] > 0

    failed = control.service("start", "youtrack-dispatcher")
    assert failed.ok is False
    assert "fail" in failed.message
    assert runner.calls[1][0] == [
        "systemctl",
        "--user",
        "--no-block",
        "start",
        "youtrack-dispatcher.service",
    ]

    with pytest.raises(ValueError):
        control.service("restart", "../jarvis-voice")
    with pytest.raises(ValueError):
        control.service("disable", "jarvis-voice")

    timeout_runner = Recorder([TimeoutError("нет systemctl")])
    timed_out = ServiceControl(run=timeout_runner).service("stop", "opencode-server")
    assert timed_out.ok is False
    assert timed_out.details["unit"] == "opencode-server"
    assert timeout_runner.calls[0][0] == [
        "systemctl",
        "--user",
        "--no-block",
        "stop",
        "opencode-server.service",
    ]


def test_service_stop_waits_long_and_times_out_in_progress():
    runner = Recorder([CommandResult(0, "", ""), CommandResult(0, "", "")])
    control = ServiceControl(run=runner)
    stopped = control.service("stop", "youtrack-dispatcher")
    assert stopped.ok is True
    assert runner.calls[0][0] == ["systemctl", "--user", "stop", "youtrack-dispatcher.service"]
    assert runner.calls[0][1] == SERVICE_STOP_TIMEOUT_SECONDS == 600

    restarted = control.service("restart", "youtrack-dispatcher")
    assert restarted.ok is True
    assert runner.calls[1][1] == SERVICE_ACTION_TIMEOUT_SECONDS == 30

    timeout_runner = Recorder([subprocess.TimeoutExpired(["systemctl"], SERVICE_STOP_TIMEOUT_SECONDS)])
    timed_out = ServiceControl(run=timeout_runner).service("stop", "youtrack-dispatcher")
    assert timed_out.ok is True
    assert "Остановка продолжается" in timed_out.message
    assert timed_out.details["unit"] == "youtrack-dispatcher"
    assert timed_out.details["in_progress"] is True


def test_whisperrig_restart_only_uses_no_block():
    assert list(ALLOWED_UNITS) == [
        "youtrack-dispatcher",
        "jarvis-voice",
        "opencode-server",
        "opencode-server-stepan",
        "opentunnel-default",
    ]
    assert RESTART_ONLY_UNITS == {"whisperrig": "WhisperRig"}
    runner = Recorder([CommandResult(0, "", "")])
    control = ServiceControl(run=runner)
    ok = control.service("restart", "whisperrig")
    assert ok.ok is True
    assert "Команда перезапуска отправлена" in ok.message
    assert runner.calls[0][0][0:4] == [
        "systemd-run",
        "--user",
        "--on-active=1",
        "--collect",
    ]
    assert runner.calls[0][0][4].startswith("--unit=whisperrig-restart-")
    assert runner.calls[0][0][5:] == [
        "/usr/bin/systemctl",
        "--user",
        "--no-block",
        "restart",
        "whisperrig.service",
    ]
    for action in ("start", "stop"):
        with pytest.raises(ValueError):
            control.service(action, "whisperrig")
    with pytest.raises(ValueError):
        control.logs("whisperrig", 10)


def test_logs_uses_journalctl_and_reports_failure():
    runner = Recorder(
        [
            CommandResult(0, "строка 1\nстрока 2\n", ""),
            CommandResult(1, "", "No journal files"),
        ]
    )
    control = ServiceControl(run=runner)
    data = control.logs("opencode-server", 200)
    assert data == {
        "unit": "opencode-server",
        "lines": ["строка 1", "строка 2"],
        "error": None,
    }
    assert runner.calls[0][0] == [
        "journalctl",
        "--user",
        "-u",
        "opencode-server.service",
        "-n",
        "200",
        "--no-pager",
        "-o",
        "short-iso",
    ]

    failed = control.logs("jarvis-voice", 10)
    assert failed["lines"] == []
    assert "No journal files" in failed["error"]

    with pytest.raises(ValueError):
        control.logs("whisperrig", 10)
    with pytest.raises(ValueError):
        control.logs("jarvis-voice", 0)
    with pytest.raises(ValueError):
        control.logs("jarvis-voice", 1001)


def test_reboot_is_delayed_systemd_run_and_mocked():
    runner = Recorder(
        [
            CommandResult(0, "Running as unit", ""),
            CommandResult(1, "", "Access denied"),
        ]
    )
    control = ServiceControl(run=runner, clock=lambda: 1700000000.0)
    ok = control.reboot()
    assert ok.ok is True
    assert "12" in ok.message
    assert ok.details == {"delay_seconds": 12}
    assert runner.calls[0][0] == [
        "systemd-run",
        "--user",
        "--on-active=12",
        "--collect",
        "--unit=whisperrig-reboot-1700000000",
        "/usr/bin/systemctl",
        "--no-block",
        "reboot",
    ]
    assert runner.calls[0][1] == 5

    failed = control.reboot()
    assert failed.ok is False
    assert "Access denied" in failed.message

    raising = ServiceControl(run=Recorder([FileNotFoundError("no systemd-run")]))
    assert raising.reboot().ok is False


def test_cleanup_uses_whitelist_and_fake_home(tmp_path: Path):
    home = tmp_path / "home"
    tmp_root = tmp_path / "tmp"
    (home / ".cache" / "pip").mkdir(parents=True)
    (home / ".cache" / "pip" / "wheel").write_bytes(b"x" * 100)
    (home / ".cache" / "other").mkdir(parents=True)
    (home / ".cache" / "other" / "keep").write_bytes(b"keep")
    (tmp_root / "opencode").mkdir(parents=True)
    old = tmp_root / "opencode" / "old"
    old.write_bytes(b"old")
    import os

    now = 1_800_000_000.0
    os.utime(old, (now - 8 * 86400, now - 8 * 86400))
    runner = Recorder(
        [
            CommandResult(0, "Total reclaimed space: 1MB\n", ""),
            CommandResult(0, "Total reclaimed space: 0B\n", ""),
        ]
    )
    control = ServiceControl(
        run=runner,
        home=home,
        tmp_root=tmp_root,
        clock=lambda: now,
        has_pnpm=False,
    )
    result = control.cleanup()
    assert result.ok is True
    assert "Очищено" in result.message
    assert result.details["freed_bytes"] >= 100 + 3 + 1024 * 1024
    assert result.details["steps"]["tmp"] == 3
    assert runner.calls[0][0] == ["docker", "builder", "prune", "-af"]
    assert runner.calls[1][0] == ["docker", "image", "prune", "-af"]
    assert not (home / ".cache" / "pip" / "wheel").exists()
    assert (home / ".cache" / "other" / "keep").exists()
