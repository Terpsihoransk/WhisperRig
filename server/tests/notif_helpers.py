from __future__ import annotations

import copy
from typing import Any


def healthy_snapshot() -> dict[str, Any]:
    services = [
        ("youtrack-dispatcher", "Диспетчер YouTrack"),
        ("jarvis-voice", "Джарвис"),
        ("opencode-server", "Экземпляр OpenCode (kate)"),
        ("opencode-server-stepan", "Экземпляр OpenCode (stepan)"),
        ("opentunnel-default", "OpenTunnel"),
        ("yandex-disk", "Яндекс Диск"),
        ("aurora-tunnel", "Aurora tunnel"),
        ("whisperrig", "WhisperRig"),
    ]
    return {
        "generated_at": "2026-12-27T12:00:00+00:00",
        "metrics": {"errors": []},
        "services": {
            "error": None,
            "items": [
                {
                    "unit": unit,
                    "label": label,
                    "state": "active",
                    "active": True,
                    "error": None,
                }
                for unit, label in services
            ],
        },
        "docker": {
            "error": None,
            "containers": [{"name": "youtrack", "state": "running", "status": "Up 3 hours", "health": None}],
            "summary": {"total": 1, "running": 1, "healthy": 0, "unhealthy": 0, "stopped": 0},
        },
        "checks": {
            "error": None,
            "items": [
                {"key": "app", "label": "Приложение :5222", "ok": True, "detail": "HTTP 200"},
                {"key": "youtrack", "label": "YouTrack", "ok": True, "detail": "HTTP 200"},
            ],
        },
        "backup": {
            "error": None,
            "status": "ok",
            "latest_file": "spending_tracker-2026-12-25.dump",
            "age_seconds": 3600,
            "checked_path": "/mnt/router-backup/backup-server/pg",
            "detail": "1 ч назад",
        },
        "backups": {
            "postgresql": {
                "error": None,
                "status": "ok",
                "latest_file": "spending_tracker-2026-12-25.dump",
                "age_seconds": 3600,
                "checked_path": "/mnt/router-backup/backup-server/pg",
                "detail": "1 ч назад",
            },
            "youtrack": {
                "error": None,
                "status": "ok",
                "latest_file": "2026-12-26-04-30-00.tar.gz",
                "age_seconds": 3600,
                "checked_path": "/mnt/router-backup/backup-server/youtrack",
                "detail": "1 ч назад",
            },
            "whisperrig": {
                "error": None,
                "status": "ok",
                "latest_file": "whisperrig-2026-12-26.db",
                "age_seconds": 3600,
                "checked_path": "/mnt/router-backup/backup-server/bd-whisperring",
                "detail": "1 ч назад",
            },
            "magic_context": {
                "error": None,
                "status": "ok",
                "latest_file": "magic-context-2026-12-28.db",
                "age_seconds": 3600,
                "checked_path": "/mnt/router-backup/backup-server/magic-context",
                "detail": "1 ч назад",
            },
        },
        "opencode_go": {
            "error": None,
            "plan": "OpenCode Go",
            "meters": [
                {
                    "key": "fiveHour",
                    "label": "За пять часов",
                    "used_percent": 27,
                    "remaining_percent": 73,
                    "exhausted": False,
                }
            ],
            "note": None,
            "checked_at": "2026-12-27T12:00:00+00:00",
        },
        "sections": {
            "docker": {
                "status": "ok",
                "summary": "Контейнеров: 1, запущено: 1",
                "error": None,
            },
            "dispatcher": {
                "status": "ok",
                "summary": "Сервис: active",
                "error": None,
                "service_state": "active",
                "active_jobs": [],
                "last_job": {
                    "project": "WhisperRig",
                    "issue": "WR-5",
                    "role": "docs",
                    "user": "Kate",
                    "agent": "kate-docs",
                    "started_at": None,
                    "finished_at": 1000,
                    "outcome": "success",
                    "pid": None,
                    "elapsed_seconds": None,
                    "log_name": None,
                    "log_size_kb": None,
                },
                "error_count": 0,
                "last_error": None,
                "last_poll_at": 1000,
                "last_poll_ok_at": 1000,
                "last_poll_duration_ms": 10,
                "poll_interval_seconds": 30,
                "last_project": "WhisperRig",
                "recent_errors": [],
                "network_error_count": 0,
                "last_network_error": None,
                "recent_network_errors": [],
                "consecutive_poll_failures": 0,
                "last_action": None,
                "recent_actions": [],
            },
            "jarvis": {
                "status": "ok",
                "summary": "Сервис: active",
                "error": None,
                "reminders_count": 2,
                "alarm_enabled": True,
                "opencode_enabled": True,
            },
        },
        "problems": {"count": 0, "items": []},
    }


def clone_snapshot(snapshot: dict[str, Any]) -> dict[str, Any]:
    return copy.deepcopy(snapshot)


def service_item(snapshot: dict[str, Any], unit: str) -> dict[str, Any]:
    for item in snapshot["services"]["items"]:
        if item["unit"] == unit:
            return item
    raise KeyError(unit)
