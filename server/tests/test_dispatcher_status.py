from __future__ import annotations

import json
import os
from pathlib import Path
from typing import Any

import pytest

from whisperrig.dispatcher import (
    DEFAULT_STATUS_SCRIPT,
    DispatcherActivityError,
    DispatcherLogError,
    DispatcherService,
    DispatcherSources,
    is_valid_log_name,
)
from whisperrig.inspector import CommandResult, InspectorSources, SystemInspector


class FakeRunner:
    def __init__(
        self,
        *,
        status_payload: dict[str, Any] | None = None,
        status_result: CommandResult | Exception | None = None,
        systemctl_state: str | None = "active",
        systemctl_error: Exception | None = None,
        show_output: str | None = None,
    ) -> None:
        self.status_payload = status_payload
        self.status_result = status_result
        self.systemctl_state = systemctl_state
        self.systemctl_error = systemctl_error
        self.show_output = show_output
        self.calls: list[tuple[list[str], float]] = []

    def __call__(self, args: list[str], timeout: float = 2.0) -> CommandResult:
        self.calls.append((list(args), timeout))
        if args and args[0] == "systemctl":
            if self.systemctl_error is not None:
                raise self.systemctl_error
            if len(args) >= 4 and args[1:3] == ["--user", "show"]:
                return CommandResult(0, self.show_output or "", "")
            if self.systemctl_state is None:
                return CommandResult(1, "", "failed")
            return CommandResult(0, self.systemctl_state + "\n", "")
        if "--json" in args:
            if isinstance(self.status_result, Exception):
                raise self.status_result
            if self.status_result is not None:
                return self.status_result
            return CommandResult(0, json.dumps(self.status_payload or {}), "")
        return CommandResult(1, "", "unexpected command")


def _write_fixture(tmp_path: Path) -> dict[str, Path]:
    status_file = tmp_path / "status.json"
    state_file = tmp_path / "state.json"
    runs_dir = tmp_path / "runs"
    runs_dir.mkdir()
    script = tmp_path / "status.py"
    script.write_text("#!/usr/bin/env python3\n", encoding="utf-8")

    old_log = runs_dir / "20261227-010000-WR-3-developer.log"
    old_log.write_text("old line 1\nold line 2\n", encoding="utf-8")
    new_log = runs_dir / "20261227-014807-WR-4-docs.log"
    new_log.write_text("new line 1\nnew line 2\nnew line 3\n", encoding="utf-8")
    os.utime(old_log, (1000, 1000))
    os.utime(new_log, (2000, 2000))

    status_file.write_text(
        json.dumps(
            {
                "version": 1,
                "started_at": 1798300000000,
                "last_poll_at": 1798305397724,
                "last_poll_ok_at": 1798305390000,
                "last_poll_duration_ms": 21970,
                "poll_interval_seconds": 30,
                "projects": ["WhisperRig", "Jarvis"],
                "active_job": {
                    "project": "WhisperRig",
                    "issue": "WR-5",
                    "role": "developer",
                    "user": "Kate",
                    "agent": "kate-developer",
                    "started_at": 1798305367717,
                    "secret": "не-передавать",
                },
                "active_jobs": [
                    {
                        "project": "WhisperRig",
                        "issue": "WR-5",
                        "role": "developer",
                        "user": "Kate",
                        "agent": "kate-developer",
                        "started_at": 1798305367717,
                        "secret": "не-передавать",
                    }
                ],
                "last_job": {
                    "issue": "WR-4",
                    "role": "docs",
                    "user": "Kate",
                    "agent": "kate-docs",
                    "outcome": "success",
                    "session_id": "ses_secret",
                    "log_file": str(new_log),
                    "finished_at": 1798304957051,
                },
                "error_count": 2,
                "last_error": {"text": "таймаут YouTrack", "at": 1798305000000},
                "recent_errors": [
                    {"text": "ошибка 1", "at": 1798304000000},
                    {"text": "таймаут YouTrack", "at": 1798305000000},
                ],
                "network_error_count": 3,
                "last_network_error": {"text": "SSL EOF", "at": 1798305100000},
                "recent_network_errors": [{"text": "SSL EOF", "at": 1798305100000}],
                "consecutive_poll_failures": 4,
                "last_action": {"at": 1798305367000, "text": "Старт: WR-5", "project": "WhisperRig"},
                "recent_actions": [
                    {"at": 1798304800000, "text": "Готово: WR-4", "project": "WhisperRig"},
                    {"at": 1798305367000, "text": "Старт: WR-5", "project": "WhisperRig"},
                ],
                "last_project": "WhisperRig",
            },
            ensure_ascii=False,
        ),
        encoding="utf-8",
    )
    state_file.write_text(
        json.dumps(
            {
                "version": 1,
                "projects": {
                    "WhisperRig": {
                        "issues": {
                            "1": {"idReadable": "WR-1", "last_status": "Выполнено"},
                            "2": {"idReadable": "WR-2", "last_status": "Бэклог"},
                            "3": {"idReadable": "WR-3", "last_status": "Бэклог"},
                            "4": {"idReadable": "WR-4", "last_status": "Разработка"},
                        }
                    },
                    "Jarvis": {"issues": {}},
                    "OnlyState": {"issues": {"5": {"idReadable": "X-1", "last_status": "На проверку"}}},
                },
            },
            ensure_ascii=False,
        ),
        encoding="utf-8",
    )
    return {
        "status": status_file,
        "state": state_file,
        "runs": runs_dir,
        "script": script,
        "new_log": new_log,
        "activity": tmp_path / "project_activity.json",
    }


def _status_payload() -> dict[str, Any]:
    return {
        "service": {"active": "active", "main_pid": "444954"},
        "agents": [
            {
                "pid": 4242,
                "ppid": 444954,
                "elapsed_seconds": 123,
                "title": "WR-5: developer (Kate)",
                "agent": "kate-developer",
                "task": "WR-5",
                "role": "developer",
                "user": "Kate",
                "log_name": "20261227-015039-WR-5-developer.log",
                "log_size_kb": 4.6,
            }
        ],
    }


def _service(tmp_path: Path, runner: FakeRunner) -> tuple[DispatcherService, dict[str, Path]]:
    paths = _write_fixture(tmp_path)
    sources = DispatcherSources(
        status_file=paths["status"],
        state_file=paths["state"],
        runs_dir=paths["runs"],
        status_script=paths["script"],
        activity_file=paths["activity"],
        run_command=runner,
        clock=lambda: 1798305400.0,
    )
    return DispatcherService(sources), paths


def test_status_combines_files_processes_projects_and_errors(tmp_path):
    runner = FakeRunner(status_payload=_status_payload())
    service, paths = _service(tmp_path, runner)

    data = service.status()

    assert data["service"] == {
        "unit": "youtrack-dispatcher",
        "label": "Диспетчер YouTrack",
        "state": "active",
        "active": True,
        "main_pid": "444954",
        "remaining_processes": None,
    }
    assert data["started_at"] == 1798300000000
    assert data["last_poll_at"] == 1798305397724
    assert data["last_poll_ok_at"] == 1798305390000
    assert data["last_poll_duration_ms"] == 21970
    assert data["poll_interval_seconds"] == 30
    assert data["warnings"] == []

    job = data["active_jobs"][0]
    assert job["project"] == "WhisperRig"
    assert job["issue"] == "WR-5"
    assert job["role"] == "developer"
    assert job["user"] == "Kate"
    assert job["agent"] == "kate-developer"
    assert job["started_at"] == 1798305367717
    assert job["pid"] == 4242
    assert job["elapsed_seconds"] == 123
    assert job["log_name"] == "20261227-015039-WR-5-developer.log"
    assert job["log_size_kb"] is None

    last_job = data["last_job"]
    assert last_job["issue"] == "WR-4"
    assert last_job["role"] == "docs"
    assert last_job["agent"] == "kate-docs"
    assert last_job["user"] == "Kate"
    assert last_job["outcome"] == "success"
    assert last_job["finished_at"] == 1798304957051
    assert last_job["log_name"] == "20261227-014807-WR-4-docs.log"
    assert last_job["log_size_kb"] == round(paths["new_log"].stat().st_size / 1024, 1)

    errors = data["dispatcher_errors"]
    assert errors["error_count"] == 2
    assert errors["last_error"] == {"text": "таймаут YouTrack", "at": 1798305000000}
    assert [item["text"] for item in errors["recent_errors"]] == ["ошибка 1", "таймаут YouTrack"]
    assert errors["network_error_count"] == 3
    assert errors["last_network_error"] == {"text": "SSL EOF", "at": 1798305100000}
    assert errors["consecutive_poll_failures"] == 4

    assert data["last_action"] == {
        "text": "Старт: WR-5",
        "at": 1798305367000,
        "project": "WhisperRig",
    }
    assert [item["text"] for item in data["recent_actions"]] == ["Готово: WR-4", "Старт: WR-5"]

    projects = {item["name"]: item for item in data["projects"]}
    assert list(projects) == ["WhisperRig", "Jarvis", "OnlyState"]
    assert projects["WhisperRig"]["counts"] == {"Выполнено": 1, "Бэклог": 2, "Разработка": 1}
    assert projects["WhisperRig"]["total"] == 4
    assert projects["Jarvis"] == {"name": "Jarvis", "counts": {}, "total": 0, "enabled": True}
    assert projects["OnlyState"]["total"] == 1

    assert [item["name"] for item in data["logs"]] == [
        "20261227-014807-WR-4-docs.log",
        "20261227-010000-WR-3-developer.log",
    ]
    assert data["logs"][0]["issue"] == "WR-4"
    assert data["logs"][0]["role"] == "docs"
    assert data["logs"][0]["size_bytes"] == paths["new_log"].stat().st_size
    assert data["logs"][0]["modified_at"].startswith("1970-01-01T")

    serialized = json.dumps(data, ensure_ascii=False)
    assert "не-передавать" not in serialized
    assert "ses_secret" not in serialized
    assert str(paths["new_log"]) not in serialized
    assert "/home/" not in serialized


def test_status_builds_recent_jobs_from_last_runs_with_limit(tmp_path):
    paths = _write_fixture(tmp_path)
    for index in range(7):
        log = paths["runs"] / f"20261227-02000{index}-WR-1-developer.log"
        rc = 0 if index % 2 == 0 else 1
        log.write_text(
            "\n".join(
                [
                    "AGENT: kate-developer",
                    "TITLE: WR-1: developer (Kate) — Test",
                    "STARTED: 2026-12-27T02:00:00+07:00",
                    "=== PROMPT ===",
                    "Исполнитель: Kate",
                    f"=== END rc={rc} timed_out=False duration=1.0s ===",
                ]
            ),
            encoding="utf-8",
        )
        os.utime(log, (3000 + index, 3000 + index))
    runner = FakeRunner(status_payload=_status_payload())
    service = DispatcherService(
        DispatcherSources(
            status_file=paths["status"],
            state_file=paths["state"],
            runs_dir=paths["runs"],
            status_script=paths["script"],
            run_command=runner,
        )
    )

    data = service.status()
    recent = data["recent_jobs"]

    assert len(recent) == 7
    assert [job["log_name"] for job in recent] == [
        f"20261227-02000{index}-WR-1-developer.log" for index in range(6, -1, -1)
    ]
    assert recent[0]["issue"] == "WR-1"
    assert recent[0]["role"] == "developer"
    assert recent[0]["user"] == "Kate"
    assert recent[0]["agent"] == "kate-developer"
    assert recent[0]["project"] == "WhisperRig"
    assert recent[0]["outcome"] == "success"
    assert recent[1]["outcome"] == "error"
    assert recent[0]["finished_at"] == 3006000
    assert recent[0]["started_at"] is not None
    assert recent[0]["log_size_kb"] is not None
    serialized = json.dumps(data, ensure_ascii=False)
    assert str(paths["runs"]) not in serialized


def test_status_falls_back_to_state_last_job_and_process_without_status_update(tmp_path):
    paths = _write_fixture(tmp_path)
    status = json.loads(paths["status"].read_text(encoding="utf-8"))
    status["active_jobs"] = []
    status.pop("last_job")
    paths["status"].write_text(json.dumps(status, ensure_ascii=False), encoding="utf-8")
    state = json.loads(paths["state"].read_text(encoding="utf-8"))
    state["last_job"] = {
        "issue": "WR-2",
        "role": "tester",
        "user": "Kate",
        "agent": "kate-tester",
        "outcome": "success",
        "log_file": "/home/user/.local/state/youtrack-dispatcher/runs/20261227-014807-WR-4-docs.log",
        "finished_at": 1798304957000,
    }
    paths["state"].write_text(json.dumps(state, ensure_ascii=False), encoding="utf-8")
    payload = _status_payload()
    payload["agents"] = [
        {
            "pid": 777,
            "elapsed_seconds": 9,
            "agent": "kate-reviewer",
            "task": "WR-6",
            "role": "reviewer",
            "user": "Kate",
            "log_name": "/etc/passwd",
        }
    ]
    runner = FakeRunner(status_payload=payload)
    service = DispatcherService(
        DispatcherSources(
            status_file=paths["status"],
            state_file=paths["state"],
            runs_dir=paths["runs"],
            status_script=paths["script"],
            run_command=runner,
            clock=lambda: 1798305400.0,
        )
    )

    data = service.status()

    assert len(data["active_jobs"]) == 1
    job = data["active_jobs"][0]
    assert job["issue"] == "WR-6"
    assert job["role"] == "reviewer"
    assert job["project"] is None
    assert job["pid"] == 777
    assert job["elapsed_seconds"] == 9
    assert job["log_name"] is None
    assert data["last_job"]["issue"] == "WR-2"
    assert data["last_job"]["log_name"] == "20261227-014807-WR-4-docs.log"


def test_status_deactivating_reports_remaining_processes(tmp_path):
    runner = FakeRunner(
        status_payload={"service": {"active": "deactivating", "main_pid": "0"}},
        show_output="MainPID=0\nTasksCurrent=4\n",
    )
    service, _paths = _service(tmp_path, runner)
    data = service.status()
    assert data["service"]["state"] == "deactivating"
    assert data["service"]["active"] is False
    assert data["service"]["main_pid"] is None
    assert data["service"]["remaining_processes"] == 4


def test_default_status_script_uses_current_user_home(monkeypatch, tmp_path):
    monkeypatch.setenv("HOME", str(tmp_path))

    sources = DispatcherSources()

    assert sources.status_script == tmp_path / "opencode-dispatcher" / "status.py"
    assert Path("~/opencode-dispatcher/status.py") == DEFAULT_STATUS_SCRIPT
    assert str(sources.status_script).startswith(str(tmp_path))


def test_status_missing_status_script_and_files_report_warnings(tmp_path):
    paths = _write_fixture(tmp_path)
    paths["status"].unlink()
    paths["state"].unlink()
    paths["script"].unlink()
    runner = FakeRunner(systemctl_state="inactive")
    service = DispatcherService(
        DispatcherSources(
            status_file=paths["status"],
            state_file=paths["state"],
            runs_dir=paths["runs"].parent / "missing-runs",
            status_script=paths["script"],
            run_command=runner,
        )
    )

    data = service.status()

    assert data["service"]["state"] == "inactive"
    assert data["service"]["active"] is False
    assert data["active_jobs"] == []
    assert data["last_job"] is None
    assert data["projects"] == []
    assert data["logs"] == []
    assert data["dispatcher_errors"]["error_count"] == 0
    warnings = " | ".join(data["warnings"])
    assert "Файл статуса диспетчера не найден" in warnings
    assert "Файл состояния диспетчера не найден" in warnings
    assert "Скрипт status.py диспетчера не найден" in warnings
    assert "Каталог логов запусков не найден" in warnings
    assert any(call[0][:2] == ["systemctl", "--user"] for call in runner.calls)

    logs = service.logs(10)
    assert logs == {
        "items": [],
        "total": 0,
        "limit": 10,
        "error": "Каталог логов запусков не найден",
    }
    assert service.list_logs(10) == []


def test_status_handles_broken_json_and_status_script_errors(tmp_path):
    paths = _write_fixture(tmp_path)
    paths["status"].write_text("не json", encoding="utf-8")
    paths["state"].write_text("[]", encoding="utf-8")
    runner = FakeRunner(status_result=CommandResult(1, "", "boom"), systemctl_error=FileNotFoundError("x"))
    service = DispatcherService(
        DispatcherSources(
            status_file=paths["status"],
            state_file=paths["state"],
            runs_dir=paths["runs"],
            status_script=paths["script"],
            run_command=runner,
        )
    )
    data = service.status()
    assert data["service"]["state"] is None
    assert data["active_jobs"] == []
    assert data["last_job"] is None
    warnings = " | ".join(data["warnings"])
    assert "Не удалось прочитать статус диспетчера" in warnings
    assert "Некорректное состояние" in warnings
    assert "status.py диспетчера завершился с ошибкой" in warnings
    assert "Не удалось проверить сервис диспетчера" in warnings

    runner2 = FakeRunner(status_result=CommandResult(0, "not json", ""), systemctl_state="failed")
    service2 = DispatcherService(
        DispatcherSources(
            status_file=paths["status"],
            state_file=paths["state"],
            runs_dir=paths["runs"],
            status_script=paths["script"],
            run_command=runner2,
        )
    )
    data2 = service2.status()
    assert data2["service"]["state"] == "failed"
    assert any("некорректный JSON" in item for item in data2["warnings"])


def test_read_log_tail_and_traversal_protection(tmp_path):
    paths = _write_fixture(tmp_path)
    runner = FakeRunner(status_payload=_status_payload())
    service = DispatcherService(
        DispatcherSources(
            status_file=paths["status"],
            state_file=paths["state"],
            runs_dir=paths["runs"],
            status_script=paths["script"],
            run_command=runner,
        )
    )

    data = service.read_log("20261227-014807-WR-4-docs.log", 2)
    assert data["name"] == "20261227-014807-WR-4-docs.log"
    assert data["lines"] == ["new line 2", "new line 3"]
    assert data["error"] is None
    assert data["size_bytes"] == paths["new_log"].stat().st_size

    big = paths["runs"] / "20261227-020000-BIG-1-tester.log"
    big.write_text(
        "".join(f"строка {index:04d} " + "x" * 80 + "\n" for index in range(4000)), encoding="utf-8"
    )
    tail = service.read_log(big.name, 3)
    assert len(tail["lines"]) == 3
    assert tail["lines"][0].startswith("строка 3997 ")
    assert tail["lines"][2].startswith("строка 3999 ")

    bad_names = ["../status.json", "a/b.log", "..", ".hidden.log", "x.txt", "a..b.log", "/etc/passwd.log"]
    for name in bad_names:
        assert not is_valid_log_name(name)
        with pytest.raises(DispatcherLogError) as exc_info:
            service.read_log(name, 10)
        assert exc_info.value.status_code == 403
        assert exc_info.value.code == "log_not_allowed"

    outside = tmp_path / "outside.log"
    outside.write_text("секрет\n", encoding="utf-8")
    link = paths["runs"] / "escape.log"
    link.symlink_to(outside)
    with pytest.raises(DispatcherLogError) as exc_info:
        service.read_log("escape.log", 10)
    assert exc_info.value.code == "log_not_allowed"

    with pytest.raises(DispatcherLogError) as exc_info:
        service.read_log("missing.log", 10)
    assert exc_info.value.status_code == 404
    assert exc_info.value.code == "log_not_found"

    with pytest.raises(ValueError):
        service.read_log("20261227-014807-WR-4-docs.log", 0)
    with pytest.raises(ValueError):
        service.read_log("20261227-014807-WR-4-docs.log", 1001)


def test_read_log_strips_magic_context_markers(tmp_path):
    paths = _write_fixture(tmp_path)
    log = paths["runs"] / "20261227-030000-WR-9-developer.log"
    log.write_text(
        '{"type":"text","text":"§12§ Готово"}\n§7§ строка без метки\n',
        encoding="utf-8",
    )
    service = DispatcherService(
        DispatcherSources(
            status_file=paths["status"],
            state_file=paths["state"],
            runs_dir=paths["runs"],
            status_script=paths["script"],
            run_command=FakeRunner(status_payload=_status_payload()),
        )
    )
    data = service.read_log(log.name, 5)
    assert data["lines"] == ['{"type":"text","text":"Готово"}', "строка без метки"]


def test_logs_listing_ignores_non_logs_and_limits(tmp_path):
    paths = _write_fixture(tmp_path)
    (paths["runs"] / "notes.txt").write_text("x", encoding="utf-8")
    (paths["runs"] / "bad name.log").write_text("x", encoding="utf-8")
    runner = FakeRunner(status_payload=_status_payload())
    service = DispatcherService(
        DispatcherSources(
            status_file=paths["status"],
            state_file=paths["state"],
            runs_dir=paths["runs"],
            status_script=paths["script"],
            run_command=runner,
        )
    )
    listing = service.logs(1)
    assert listing["error"] is None
    assert [item["name"] for item in listing["items"]] == ["20261227-014807-WR-4-docs.log"]
    assert service.list_logs(0) == []


def test_inspector_dispatcher_status_reads_extended_fields(tmp_path):
    paths = _write_fixture(tmp_path)
    inspector = SystemInspector(
        InspectorSources(proc_root=tmp_path, sys_root=tmp_path, dispatcher_status_file=paths["status"])
    )
    result = inspector.dispatcher_status()
    assert result["error"] is None
    assert result["last_poll_ok_at"] == 1798305390000
    assert result["last_poll_duration_ms"] == 21970
    assert result["poll_interval_seconds"] == 30
    assert result["network_error_count"] == 3
    assert result["last_network_error"] == {"text": "SSL EOF", "at": 1798305100000}
    assert result["consecutive_poll_failures"] == 4
    assert [item["text"] for item in result["recent_network_errors"]] == ["SSL EOF"]
    assert result["last_action"]["text"] == "Старт: WR-5"
    assert len(result["recent_actions"]) == 2


def test_status_cache_ttl_fresh_and_invalidate(tmp_path):
    paths = _write_fixture(tmp_path)
    runner = FakeRunner(status_payload=_status_payload())
    now = [1000.0]
    service = DispatcherService(
        DispatcherSources(
            status_file=paths["status"],
            state_file=paths["state"],
            runs_dir=paths["runs"],
            status_script=paths["script"],
            run_command=runner,
            clock=lambda: now[0],
        ),
        cache_ttl=5.0,
    )

    first = service.status()
    calls = len(runner.calls)
    second = service.status()
    assert second == first
    assert len(runner.calls) == calls

    now[0] += 6.0
    service.status()
    assert len(runner.calls) > calls

    calls = len(runner.calls)
    service.status(fresh=True)
    assert len(runner.calls) == calls + 1

    service.invalidate_cache()
    calls = len(runner.calls)
    service.status()
    assert len(runner.calls) == calls + 1


def test_logs_limit_total_and_unreadable_runs_dir(tmp_path, monkeypatch):
    paths = _write_fixture(tmp_path)
    for index in range(120):
        path = paths["runs"] / f"20261227-0300{index:02d}-WR-{index}-developer.log"
        path.write_text("line\n", encoding="utf-8")
        os.utime(path, (3000 + index, 3000 + index))
    runner = FakeRunner(status_payload=_status_payload())
    service = DispatcherService(
        DispatcherSources(
            status_file=paths["status"],
            state_file=paths["state"],
            runs_dir=paths["runs"],
            status_script=paths["script"],
            run_command=runner,
        )
    )

    ten = service.logs(10)
    assert ten["error"] is None
    assert len(ten["items"]) == 10
    assert ten["total"] == 122
    assert ten["limit"] == 10
    hundred = service.logs(100)
    assert len(hundred["items"]) == 100
    assert hundred["total"] == 122
    assert len(service.status()["logs"]) == 100
    assert len(service.list_logs(100)) == 100

    original_iterdir = Path.iterdir

    def broken_iterdir(self: Path):
        if self == paths["runs"]:
            raise PermissionError("нет доступа")
        return original_iterdir(self)

    monkeypatch.setattr(Path, "iterdir", broken_iterdir)
    failed = service.logs(10)
    assert failed["error"] == "Не удалось прочитать каталог логов: PermissionError"
    assert failed["items"] == []
    assert failed["total"] == 0
    warnings = " | ".join(service.status(fresh=True)["warnings"])
    assert "Не удалось прочитать каталог логов: PermissionError" in warnings


def test_project_activity_file_sets_enabled_flags(tmp_path):
    runner = FakeRunner(status_payload=_status_payload())
    service, paths = _service(tmp_path, runner)

    data = service.status(fresh=True)
    assert {item["name"]: item["enabled"] for item in data["projects"]} == {
        "WhisperRig": True,
        "Jarvis": True,
        "OnlyState": True,
    }

    paths["activity"].write_text(
        json.dumps({"version": 1, "projects": {"WhisperRig": False, "Jarvis": True}}),
        encoding="utf-8",
    )
    data = service.status(fresh=True)
    assert {item["name"]: item["enabled"] for item in data["projects"]} == {
        "WhisperRig": False,
        "Jarvis": True,
        "OnlyState": True,
    }


def test_set_project_activity_writes_file_and_invalidates_status_cache(tmp_path):
    runner = FakeRunner(status_payload=_status_payload())
    service, paths = _service(tmp_path, runner)

    first = service.status()
    assert all(item["enabled"] for item in first["projects"])
    paths["activity"].write_text(
        json.dumps({"version": 1, "projects": {"Jarvis": False}}),
        encoding="utf-8",
    )

    result = service.set_project_activity("WhisperRig", False)
    assert result["project"] == "WhisperRig"
    assert result["enabled"] is False
    assert result["project_activity"] == {"Jarvis": False, "WhisperRig": False}
    assert json.loads(paths["activity"].read_text(encoding="utf-8")) == {
        "version": 1,
        "projects": {"Jarvis": False, "WhisperRig": False},
    }

    after = service.status()
    assert {item["name"]: item["enabled"] for item in after["projects"]} == {
        "WhisperRig": False,
        "Jarvis": False,
        "OnlyState": True,
    }

    with pytest.raises(DispatcherActivityError) as exc:
        service.set_project_activity("Nope", False)
    assert exc.value.status_code == 404
    assert exc.value.code == "project_not_found"
