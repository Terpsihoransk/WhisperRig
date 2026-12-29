from __future__ import annotations

import json
from datetime import datetime
from pathlib import Path
from typing import Any

from fastapi.testclient import TestClient

from conftest import FAST_HASHER
from test_dispatcher_api import FakeControl, FakeDashboard, FakeDocker, _bearer
from test_dispatcher_status import FakeRunner, _status_payload
from whisperrig import projects as projects_module
from whisperrig.app import create_app
from whisperrig.dispatcher import DispatcherService, DispatcherSources
from whisperrig.projects import ProjectService


def _local_name(ts_ms: int, issue: str, role: str) -> str:
    return f"{datetime.fromtimestamp(ts_ms / 1000).strftime('%Y%m%d-%H%M%S')}-{issue}-{role}.log"


def _local_iso(ts_ms: int) -> str:
    return datetime.fromtimestamp(ts_ms / 1000).isoformat(timespec="seconds")


def _write_run(
    path: Path,
    *,
    ts_ms: int,
    issue: str,
    role: str,
    summary: str,
    steps: list[dict[str, Any]],
    rc: int = 0,
    session_id: str = "ses_abc123",
    extra_lines: list[str] | None = None,
) -> None:
    lines = [
        "=== RUN ===",
        f"TITLE: WhisperRig: {issue} ({role}) — {summary}",
        f"STARTED: {_local_iso(ts_ms)}",
        "AGENT: kate-developer",
        "PROMPT:",
        "секрет-промпта: не отдавать наружу",
    ]
    cursor = ts_ms
    for step in steps:
        cursor += 1000
        lines.append(
            json.dumps(
                {
                    "type": "step_start",
                    "sessionID": session_id,
                    "timestamp": cursor,
                    "part": {},
                }
            )
        )
        for tool in step.get("tools", []):
            cursor += 100
            lines.append(
                json.dumps(
                    {
                        "type": "tool_use",
                        "sessionID": session_id,
                        "timestamp": cursor,
                        "part": {"tool": tool},
                    }
                )
            )
        cursor += 900
        lines.append(
            json.dumps(
                {
                    "type": "step_finish",
                    "sessionID": session_id,
                    "timestamp": cursor,
                    "part": {
                        "tokens": {
                            "output": step.get("output", 0),
                            "reasoning": step.get("reasoning", 0),
                        }
                    },
                }
            )
        )
    if extra_lines:
        lines.extend(extra_lines)
    lines.append(f"=== END rc={rc} timed_out=False")
    path.write_text("\n".join(lines) + "\n", encoding="utf-8")


def _setup(tmp_path: Path, now_ms: int):
    state_dir = tmp_path / "state"
    runs_dir = state_dir / "runs"
    runs_dir.mkdir(parents=True)
    status_file = state_dir / "status.json"
    state_file = state_dir / "state.json"
    script = tmp_path / "status.py"
    script.write_text("#!/usr/bin/env python3\n", encoding="utf-8")

    _write_run(
        runs_dir / _local_name(now_ms - 30 * 3600 * 1000, "WR-3", "developer"),
        ts_ms=now_ms - 30 * 3600 * 1000,
        issue="WR-3",
        role="developer",
        summary="Старая задача",
        steps=[
            {"tools": ["read", "grep"], "output": 100, "reasoning": 20},
            {"tools": ["edit", "shell"], "output": 200, "reasoning": 30},
        ],
    )
    _write_run(
        runs_dir / _local_name(now_ms - 10 * 60 * 1000, "WR-5", "developer"),
        ts_ms=now_ms - 10 * 60 * 1000,
        issue="WR-5",
        role="developer",
        summary="Гербарий",
        session_id="ses_finished1",
        steps=[
            {"tools": ["read", "edit", "shell"], "output": 300, "reasoning": 40},
            {"tools": ["skill"], "output": 50, "reasoning": 10},
        ],
    )
    active_name = _local_name(now_ms - 2 * 60 * 1000, "WR-6", "reviewer")
    active_path = runs_dir / active_name
    active_path.write_text(
        "\n".join(
            [
                "=== RUN ===",
                "TITLE: WhisperRig: WR-6 (reviewer) — Активный ревью",
                f"STARTED: {_local_iso(now_ms - 2 * 60 * 1000)}",
                "AGENT: kate-reviewer",
                "PROMPT:",
                "секрет-промпта: активный",
                json.dumps(
                    {
                        "type": "step_start",
                        "sessionID": "ses_active1",
                        "timestamp": now_ms - 100_000,
                        "part": {},
                    }
                ),
                json.dumps(
                    {
                        "type": "tool_use",
                        "sessionID": "ses_active1",
                        "timestamp": now_ms - 90_000,
                        "part": {"tool": "read"},
                    }
                ),
                json.dumps(
                    {
                        "type": "step_finish",
                        "sessionID": "ses_active1",
                        "timestamp": now_ms - 60_000,
                        "part": {"tokens": {"output": 70, "reasoning": 5}},
                    }
                ),
                "битая строка без json",
                "{не json",
            ]
        )
        + "\n",
        encoding="utf-8",
    )
    # Чужой проект и лог с нестандартным именем не должны попасть в проект.
    _write_run(
        runs_dir / _local_name(now_ms - 60_000, "JA-1", "developer"),
        ts_ms=now_ms - 60_000,
        issue="JA-1",
        role="developer",
        summary="Другой проект",
        steps=[{"tools": ["read"], "output": 1, "reasoning": 1}],
    )
    (runs_dir / "notes.log").write_text("не запуск\n", encoding="utf-8")

    status_file.write_text(
        json.dumps(
            {
                "version": 1,
                "projects": ["WhisperRig", "Jarvis"],
                "active_jobs": [
                    {
                        "project": "WhisperRig",
                        "issue": "WR-6",
                        "role": "reviewer",
                        "user": "Kate",
                        "agent": "kate-reviewer",
                        "started_at": now_ms - 2 * 60 * 1000,
                    }
                ],
                "last_job": {
                    "issue": "WR-5",
                    "role": "developer",
                    "user": "Kate",
                    "agent": "kate-developer",
                    "outcome": "success",
                    "session_id": "ses_lastjob1",
                    "log_file": str(runs_dir / _local_name(now_ms - 10 * 60 * 1000, "WR-5", "developer")),
                    "finished_at": now_ms - 8 * 60 * 1000,
                },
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
                            "3": {"idReadable": "WR-3", "last_status": "Выполнено"},
                            "5": {"idReadable": "WR-5", "last_status": "На проверку"},
                            "6": {"idReadable": "WR-6", "last_status": "Разработка"},
                        }
                    },
                    "Jarvis": {"issues": {"1": {"idReadable": "JA-1", "last_status": "Бэклог"}}},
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
        "active_name": active_name,
        "now_ms": now_ms,
    }


def _make_app(settings, tmp_path: Path, now_ms: int):
    paths = _setup(tmp_path, now_ms)
    clock = lambda: now_ms / 1000  # noqa: E731
    dispatcher = DispatcherService(
        DispatcherSources(
            status_file=paths["status"],
            state_file=paths["state"],
            runs_dir=paths["runs"],
            status_script=paths["script"],
            run_command=FakeRunner(status_payload=_status_payload()),
            clock=clock,
        )
    )
    projects = ProjectService(
        DispatcherSources(
            status_file=paths["status"],
            state_file=paths["state"],
            runs_dir=paths["runs"],
            status_script=paths["script"],
            clock=clock,
        ),
        clock=clock,
        cache_ttl=5.0,
    )
    app = create_app(
        settings,
        password_hasher=FAST_HASHER,
        dashboard=FakeDashboard(),
        control=FakeControl(),
        docker=FakeDocker(),
        dispatcher=dispatcher,
        projects=projects,
    )
    app.state.auth.create_user("kate", "correct-horse-battery")
    return app, paths


def test_project_api_requires_auth(settings, tmp_path):
    app, _paths = _make_app(settings, tmp_path, 1_800_000_000_000)
    with TestClient(app) as client:
        assert client.get("/api/v1/projects").status_code == 401
        assert client.get("/api/v1/projects/WhisperRig").status_code == 401
        assert client.get("/api/v1/projects/WhisperRig/summary").status_code == 401


def test_project_view_matches_logs_and_hides_prompt(settings, tmp_path):
    now_ms = 1_800_000_000_000
    app, paths = _make_app(settings, tmp_path, now_ms)
    with TestClient(app) as client:
        headers = _bearer(client)
        response = client.get("/api/v1/projects/WhisperRig?days=1&limit=2", headers=headers)
        assert response.status_code == 200
        body = response.json()
        assert body["project"] == "WhisperRig"
        assert body["error"] is None
        assert body["warnings"] == []
        summary = body["summary"]
        # За сутки: WR-5 (3 шага, 4 инструмента), WR-6 (1 шаг, 1 инструмент). WR-3 старше суток.
        assert summary["runs"] == 2
        assert summary["runs_all_time"] == 3
        assert summary["issues"] == 2
        assert summary["steps"] == 3
        assert summary["tools"] == 5
        assert summary["output_tokens"] == 420
        assert summary["reasoning_tokens"] == 55
        assert summary["tokens"] == 475
        assert summary["active_runs"] == 1
        assert summary["roles"] == ["developer", "reviewer"]

        names = [run["log_name"] for run in body["runs"]]
        assert names[0] == paths["active_name"]
        assert names[1].endswith("-WR-5-developer.log")
        assert body["runs"][0]["active"] is True
        assert body["runs"][0]["outcome"] is None
        assert body["runs"][0]["elapsed_ms"] == 120_000
        assert body["runs"][0]["steps"][0]["tools"] == ["read"]
        assert body["runs"][1]["outcome"] == "success"
        assert body["runs"][1]["session_id"] == "ses_lastjob1"
        assert body["runs"][1]["duration_ms"] == 2 * 60 * 1000
        assert body["runs"][1]["steps"][1]["tools"] == ["skill"]

        flowers = body["flowers"]
        assert len(flowers) == 2
        assert all(flower["flower"] for flower in flowers)
        assert all(flower["steps"] for flower in flowers)

        branches = {branch["issue"]: branch for branch in body["branches"]}
        assert set(branches) == {"WR-5", "WR-6"}
        assert branches["WR-5"]["summary"] == "Гербарий"
        assert branches["WR-6"]["active"] is True
        assert branches["WR-5"]["runs_total"] == 1

        raw = response.text
        assert "секрет-промпта" not in raw
        assert "не отдавать наружу" not in raw
        assert "Другой проект" not in raw

        older = client.get("/api/v1/projects/WhisperRig?days=2&limit=1", headers=headers).json()
        assert older["summary"]["runs"] == 3
        assert older["summary"]["issues"] == 3
        assert older["summary"]["runs_all_time"] == 3
        assert len(older["flowers"]) == 1
        assert older["flowers"][0]["log_name"] == paths["active_name"]
        listed = next(run for run in older["runs"] if run["issue"] == "WR-3")
        assert listed["flower"] is False
        assert listed["steps"] == []

        summary_only = client.get("/api/v1/projects/WhisperRig/summary?days=1", headers=headers).json()
        assert summary_only["summary"]["runs"] == 2
        assert "runs" not in summary_only
        assert "branches" not in summary_only

        listing = client.get("/api/v1/projects", headers=headers)
        assert listing.status_code == 200
        assert {item["name"] for item in listing.json()["items"]} == {"WhisperRig", "Jarvis"}


def test_project_validation_and_missing_errors(settings, tmp_path):
    now_ms = 1_800_000_000_000
    app, paths = _make_app(settings, tmp_path, now_ms)
    with TestClient(app) as client:
        headers = _bearer(client)
        assert client.get("/api/v1/projects/Nope", headers=headers).status_code == 404
        assert client.get("/api/v1/projects/WhisperRig?days=32", headers=headers).status_code == 422
        assert client.get("/api/v1/projects/WhisperRig?limit=0", headers=headers).status_code == 422
        assert client.get("/api/v1/projects/WhisperRig?limit=25", headers=headers).status_code == 422

        for item in paths["runs"].iterdir():
            item.unlink()
        paths["runs"].rmdir()
        body = client.get("/api/v1/projects/WhisperRig?fresh=true", headers=headers).json()
        assert body["error"] == "Каталог логов запусков не найден"
        assert body["runs"] == []
        assert body["summary"]["runs"] == 0


def test_project_cache_and_large_log(settings, tmp_path):
    now_ms = 1_800_000_000_000
    app, paths = _make_app(settings, tmp_path, now_ms)
    with TestClient(app) as client:
        headers = _bearer(client)
        first = client.get("/api/v1/projects/WhisperRig?days=1", headers=headers).json()
        # Добавили запуск — обычный запрос ещё видит кеш, fresh=true пересобирает.
        added = paths["runs"] / _local_name(now_ms - 30_000, "WR-7", "docs")
        _write_run(
            added,
            ts_ms=now_ms - 30_000,
            issue="WR-7",
            role="docs",
            summary="Новая",
            steps=[{"tools": ["read"], "output": 5, "reasoning": 1}],
        )
        cached = client.get("/api/v1/projects/WhisperRig?days=1", headers=headers).json()
        assert cached["summary"]["runs"] == first["summary"]["runs"]
        fresh = client.get("/api/v1/projects/WhisperRig?days=1&fresh=true", headers=headers).json()
        assert fresh["summary"]["runs"] == first["summary"]["runs"] + 1

        # Кэш читается по имени проекта в любом регистре.
        lower = client.get("/api/v1/projects/whisperrig?days=1", headers=headers).json()
        assert lower["project"] == "WhisperRig"
        assert lower["summary"]["runs"] == fresh["summary"]["runs"]

        # Большой лог (больше 4 МБ): считаются все шаги, а не только хвост файла.
        big = paths["runs"] / _local_name(now_ms - 10_000, "WR-8", "developer")
        steps_count = 100
        big_steps = [{"tools": ["read"], "output": 10, "reasoning": 2} for _ in range(steps_count)]
        _write_run(
            big,
            ts_ms=now_ms - 10_000,
            issue="WR-8",
            role="developer",
            summary="Большой",
            steps=big_steps,
            extra_lines=["x" * 1_000_000 for _ in range(5)],
        )
        body = client.get("/api/v1/projects/WhisperRig?days=1&fresh=true", headers=headers).json()
        run = next(item for item in body["runs"] if item["issue"] == "WR-8")
        assert run["outcome"] == "success"
        assert run["steps_total"] == steps_count
        assert run["tools_total"] == steps_count
        assert run["output_tokens"] == steps_count * 10
        assert run["reasoning_tokens"] == steps_count * 2
        assert len(run["steps"]) == 48
        assert run["truncated"] is True
        assert body["summary"]["steps"] == sum(item["steps_total"] for item in body["runs"])
        assert body["summary"]["output_tokens"] == sum(item["output_tokens"] for item in body["runs"])


def test_project_warnings_for_unreadable_and_truncated_logs(settings, tmp_path, monkeypatch):
    now_ms = 1_800_000_000_000
    app, paths = _make_app(settings, tmp_path, now_ms)
    with TestClient(app) as client:
        headers = _bearer(client)
        target = next(item for item in paths["runs"].iterdir() if "WR-5-developer" in item.name)
        target.chmod(0)
        try:
            body = client.get("/api/v1/projects/WhisperRig?days=1&fresh=true", headers=headers).json()
        finally:
            target.chmod(0o644)
        assert any("не удалось прочитать полностью" in warning for warning in body["warnings"])

        # Недоступный лог чужого проекта не попадает в предупреждения WhisperRig.
        jarvis_log = next(item for item in paths["runs"].iterdir() if "JA-1" in item.name)
        jarvis_log.chmod(0)
        try:
            whisper = client.get("/api/v1/projects/WhisperRig?days=1&fresh=true", headers=headers).json()
            jarvis = client.get("/api/v1/projects/Jarvis?days=1&fresh=true", headers=headers).json()
        finally:
            jarvis_log.chmod(0o644)
        assert not any("JA-1" in warning for warning in whisper["warnings"])
        assert any(
            "JA-1" in warning and "не удалось прочитать полностью" in warning
            for warning in jarvis["warnings"]
        )

        # Лимит файлов считается по логам проекта: у Jarvis один лог, обрезки нет.
        monkeypatch.setattr(projects_module, "MAX_LOG_FILES", 2)
        truncated = client.get("/api/v1/projects/WhisperRig?days=1&fresh=true", headers=headers).json()
        assert any("показаны последние 2" in warning for warning in truncated["warnings"])
        jarvis_limited = client.get("/api/v1/projects/Jarvis?days=1&fresh=true", headers=headers).json()
        assert not any("показаны последние" in warning for warning in jarvis_limited["warnings"])
