from __future__ import annotations

from typing import Any

from whisperrig.dashboard import DashboardService


def _healthy_data() -> dict[str, Any]:
    return {
        "metrics": {"errors": []},
        "services": {
            "error": None,
            "items": [
                {
                    "unit": "youtrack-dispatcher",
                    "label": "Диспетчер YouTrack",
                    "state": "active",
                    "active": True,
                    "error": None,
                },
                {
                    "unit": "jarvis-voice",
                    "label": "Джарвис",
                    "state": "active",
                    "active": True,
                    "error": None,
                },
                {
                    "unit": "opencode-server",
                    "label": "Экземпляр OpenCode (kate)",
                    "state": "active",
                    "active": True,
                    "error": None,
                },
                {
                    "unit": "opencode-server-stepan",
                    "label": "Экземпляр OpenCode (stepan)",
                    "state": "active",
                    "active": True,
                    "error": None,
                },
                {
                    "unit": "opentunnel-default",
                    "label": "OpenTunnel",
                    "state": "active",
                    "active": True,
                    "error": None,
                },
                {
                    "unit": "whisperrig",
                    "label": "WhisperRig",
                    "state": "active",
                    "active": True,
                    "error": None,
                },
            ],
        },
        "docker": {
            "error": None,
            "containers": [
                {"name": "youtrack", "state": "running", "status": "Up 3 hours", "health": None},
            ],
            "summary": {"total": 1, "running": 1, "healthy": 0, "unhealthy": 0, "stopped": 0},
        },
        "checks": {
            "error": None,
            "items": [
                {"key": "app", "label": "Приложение :5222", "ok": True, "detail": "HTTP 200", "error": None},
                {"key": "prometheus", "label": "Prometheus", "ok": True, "detail": "HTTP 200", "error": None},
                {"key": "grafana", "label": "Grafana", "ok": True, "detail": "HTTP 200", "error": None},
                {
                    "key": "postgresql",
                    "label": "PostgreSQL",
                    "ok": True,
                    "detail": "порт 5432 доступен",
                    "error": None,
                },
                {"key": "youtrack", "label": "YouTrack", "ok": True, "detail": "HTTP 200", "error": None},
                {
                    "key": "docker",
                    "label": "Docker-контейнеры",
                    "ok": True,
                    "detail": "контейнеров: 1, запущено: 1",
                    "error": None,
                },
            ],
        },
        "backup": {
            "error": None,
            "status": "ok",
            "latest_file": "spending_tracker-2026-12-25.dump",
            "age_seconds": 86400,
            "checked_path": "/mnt/router-backup/backup-server/pg",
            "detail": "1 дн назад",
        },
        "backups": {
            "postgresql": {
                "error": None,
                "status": "ok",
                "latest_file": "spending_tracker-2026-12-25.dump",
                "age_seconds": 86400,
                "checked_path": "/mnt/router-backup/backup-server/pg",
                "detail": "1 дн назад",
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
            "plan": "OpenCode Go Plus",
            "meters": [
                {
                    "key": "fiveHour",
                    "label": "За пять часов",
                    "used_percent": 27,
                    "remaining_percent": 73,
                    "exhausted": False,
                },
            ],
            "note": None,
            "checked_at": "2026-12-27T00:00:00+00:00",
        },
        "dispatcher_state": {
            "error": None,
            "active_jobs": [],
            "last_job": {"issue": "JRV-1", "role": "docs", "outcome": "success"},
            "error_count": 0,
            "last_error": None,
            "last_poll_at": 1798305397724,
            "last_project": "WhisperRig",
        },
        "jarvis_state": {
            "error": None,
            "reminders_count": 0,
            "alarm_enabled": True,
            "opencode_enabled": True,
        },
    }


class FakeInspector:
    def __init__(self, **overrides: Any) -> None:
        self.data = _healthy_data()
        self.data.update(overrides)

    def metrics(self) -> dict[str, Any]:
        return self.data["metrics"]

    def services(self) -> dict[str, Any]:
        return self.data["services"]

    def docker(self) -> dict[str, Any]:
        return self.data["docker"]

    def checks(self, docker_summary: dict[str, Any] | None = None) -> dict[str, Any]:
        return self.data["checks"]

    def backup(self) -> dict[str, Any]:
        return self.data["backup"]

    def backups(self) -> dict[str, dict[str, Any]]:
        return self.data["backups"]

    def opencode_go(self) -> dict[str, Any]:
        return self.data["opencode_go"]

    def dispatcher_status(self) -> dict[str, Any]:
        return self.data["dispatcher_state"]

    def jarvis_state(self) -> dict[str, Any]:
        return self.data["jarvis_state"]


def test_dashboard_healthy_snapshot():
    data = DashboardService(FakeInspector()).snapshot()
    assert data["problems"] == {"count": 0, "items": []}
    assert data["sections"]["docker"] == {
        "status": "ok",
        "summary": "Контейнеров: 1, запущено: 1",
        "error": None,
    }
    dispatcher = data["sections"]["dispatcher"]
    assert dispatcher["status"] == "ok"
    assert dispatcher["error"] is None
    assert "Сервис: активен" in dispatcher["summary"]
    assert "В работе: нет" in dispatcher["summary"]
    assert "JRV-1 (docs, success)" in dispatcher["summary"]
    jarvis = data["sections"]["jarvis"]
    assert jarvis["status"] == "ok"
    assert jarvis["summary"] == "Сервис: активен"
    assert jarvis["reminders_count"] == 0
    assert jarvis["alarm_enabled"] is True
    assert jarvis["opencode_enabled"] is True
    opencode = data["sections"]["opencode"]
    assert opencode["status"] == "ok"
    assert opencode["instances"][0]["user"] == "kate"
    assert opencode["summary"] == "Экземпляры OpenCode: kate — активен, stepan — активен"
    assert data["sections"]["youtrack"] == {
        "status": "ok",
        "summary": "Контейнер: запущен · HTTP: HTTP 200",
        "error": None,
    }
    assert set(data["backups"]) == {"postgresql", "youtrack", "whisperrig", "magic_context"}
    assert data["backups"]["youtrack"]["latest_file"].endswith(".tar.gz")
    assert data["backups"]["whisperrig"]["latest_file"].endswith(".db")
    assert data["backups"]["magic_context"]["latest_file"] == "magic-context-2026-12-28.db"


def test_dashboard_deactivating_with_remaining_processes():
    inspector = FakeInspector()
    for item in inspector.data["services"]["items"]:
        if item["unit"] == "youtrack-dispatcher":
            item.update({"state": "deactivating", "active": False, "remaining_processes": 3})
    data = DashboardService(inspector).snapshot()
    dispatcher = data["sections"]["dispatcher"]
    assert "основной процесс остановлен, осталось процессов: 3" in dispatcher["summary"]
    assert "осталось процессов: 3" in (dispatcher["error"] or "")
    assert any(
        "основной процесс остановлен, осталось процессов: 3" in item["text"]
        for item in data["problems"]["items"]
    )


def test_dashboard_sections_and_problems_on_failures():
    data = _healthy_data()
    data["metrics"] = {"errors": ["Не удалось прочитать /proc/loadavg"]}
    for item in data["services"]["items"]:
        if item["unit"] == "youtrack-dispatcher":
            item.update({"state": "inactive", "active": False})
        if item["unit"] == "opencode-server-stepan":
            item.update({"state": "failed", "active": False})
    data["docker"] = {
        "error": "Docker недоступен: TimeoutError",
        "containers": [],
        "summary": {"total": 0, "running": 0, "healthy": 0, "unhealthy": 0, "stopped": 0},
    }
    for item in data["checks"]["items"]:
        if item["key"] == "prometheus":
            item.update({"ok": False, "detail": "таймаут", "error": "таймаут"})
        if item["key"] == "grafana":
            item.update({"ok": False, "detail": "HTTP 503", "error": "HTTP 503"})
        if item["key"] == "docker":
            item.update(
                {"ok": False, "detail": "Docker недоступен", "error": "Docker недоступен: TimeoutError"}
            )
    data["backup"] = {
        "error": None,
        "status": "warning",
        "latest_file": "spending_tracker-2026-12-22.dump",
        "age_seconds": 5 * 86400,
        "checked_path": "/mnt/router-backup/backup-server/pg",
        "detail": "5 дн назад",
    }
    data["backups"]["postgresql"] = dict(data["backup"])
    data["backups"]["whisperrig"] = {
        "error": None,
        "status": "ok",
        "latest_file": "whisperrig-2026-12-26.db",
        "age_seconds": 3600,
        "checked_path": "/mnt/router-backup/backup-server/bd-whisperring",
        "detail": "1 ч назад",
    }
    data["opencode_go"]["meters"] = [
        {
            "key": "fiveHour",
            "label": "За пять часов",
            "used_percent": 100,
            "remaining_percent": 0,
            "exhausted": True,
        },
        {"key": "week", "label": "За неделю", "used_percent": 95, "remaining_percent": 5, "exhausted": False},
    ]
    data["dispatcher_state"].update(
        {
            "active_jobs": [{"issue": "WR-2", "role": "developer", "project": "WhisperRig"}],
            "error_count": 3,
        }
    )
    data["jarvis_state"].update(
        {
            "error": "Нет файла settings.json",
            "opencode_enabled": None,
        }
    )

    result = DashboardService(FakeInspector(**data)).snapshot()
    sections = result["sections"]

    assert sections["docker"]["status"] == "error"
    assert sections["docker"]["summary"] == "Docker недоступен"
    assert sections["docker"]["error"] == "Docker недоступен: TimeoutError"

    assert sections["dispatcher"]["status"] == "error"
    assert "WR-2 (developer)" in sections["dispatcher"]["summary"]
    assert "Ошибок: 3" in sections["dispatcher"]["summary"]
    assert "Сервис не активен (остановлен)" in sections["dispatcher"]["error"]

    assert sections["jarvis"]["status"] == "error"
    assert "Нет файла settings.json" in sections["jarvis"]["error"]
    assert sections["jarvis"]["opencode_enabled"] is None

    assert sections["opencode"]["status"] == "error"
    assert "stepan" in sections["opencode"]["error"]

    assert sections["youtrack"]["status"] == "error"
    assert sections["youtrack"]["error"] == "Docker недоступен: TimeoutError"

    problems = result["problems"]
    assert problems["count"] == len(problems["items"])
    texts = [item["text"] for item in problems["items"]]
    assert "Не удалось прочитать /proc/loadavg" in texts
    assert any("youtrack-dispatcher" in text and "остановлен" in text for text in texts)
    assert any("opencode-server-stepan" in text and "ошибка" in text for text in texts)
    assert "Prometheus: таймаут" in texts
    assert "Grafana: HTTP 503" in texts
    assert "Docker недоступен: TimeoutError" in texts
    assert any("Бэкап" in text and "5 дн назад" in text for text in texts)
    assert "Лимит подписки OpenCode Go (За пять часов) исчерпан" in texts
    assert "Лимит подписки OpenCode Go (За неделю): использовано 95%" in texts
    assert "Диспетчер: ошибок 3" in texts
    assert "Джарвис: Нет файла settings.json" in texts
    severities = {item["text"]: item["severity"] for item in problems["items"]}
    assert severities["Лимит подписки OpenCode Go (За пять часов) исчерпан"] == "error"
    assert severities["Лимит подписки OpenCode Go (За неделю): использовано 95%"] == "warning"
    assert severities["Не удалось прочитать /proc/loadavg"] == "warning"


def test_dashboard_dispatcher_card_shows_active_job_network_and_errors():
    data = _healthy_data()
    data["dispatcher_state"].update(
        {
            "active_jobs": [
                {
                    "issue": "WR-5",
                    "role": "developer",
                    "project": "WhisperRig",
                    "agent": "kate-developer",
                    "user": "Kate",
                    "started_at": 1798305367717,
                }
            ],
            "last_job": {
                "issue": "WR-4",
                "role": "docs",
                "agent": "kate-docs",
                "user": "Kate",
                "outcome": "success",
                "finished_at": 1798304957051,
            },
            "last_poll_ok_at": 1798305390000,
            "last_poll_duration_ms": 21970,
            "poll_interval_seconds": 30,
            "network_error_count": 2,
            "last_network_error": {"text": "SSL EOF", "at": 1798305100000},
            "recent_network_errors": [{"text": "SSL EOF", "at": 1798305100000}],
            "consecutive_poll_failures": 3,
            "last_action": {"at": 1798305367000, "text": "Старт: WR-5", "project": "WhisperRig"},
            "recent_actions": [{"at": 1798305367000, "text": "Старт: WR-5", "project": "WhisperRig"}],
        }
    )
    result = DashboardService(FakeInspector(**data)).snapshot()
    section = result["sections"]["dispatcher"]
    assert section["status"] == "warning"
    assert "WR-5 (developer)" in section["summary"]
    assert "Сетевых сбоев: 2" in section["summary"]
    assert "Неудачных опросов подряд: 3" in section["summary"]
    assert section["active_jobs"][0]["user"] == "Kate"
    assert section["last_job"]["user"] == "Kate"
    assert section["last_poll_ok_at"] == 1798305390000
    assert section["last_poll_duration_ms"] == 21970
    assert section["network_error_count"] == 2
    assert section["last_network_error"] == {"text": "SSL EOF", "at": 1798305100000}
    assert section["consecutive_poll_failures"] == 3
    assert section["last_action"]["text"] == "Старт: WR-5"
    assert result["problems"]["count"] == 0


def test_dashboard_failed_last_job_adds_problem():
    data = _healthy_data()
    data["dispatcher_state"]["last_job"] = {
        "issue": "WR-2",
        "role": "developer",
        "outcome": "failed",
    }
    result = DashboardService(FakeInspector(**data)).snapshot()
    problems = result["problems"]
    assert problems["count"] == 1
    item = problems["items"][0]
    assert item["source"] == "dispatcher"
    assert item["severity"] in {"warning", "error"}
    assert "WR-2" in item["text"]
    assert "developer" in item["text"]
    assert "failed" in item["text"]
    assert result["sections"]["dispatcher"]["status"] == "error"


def test_dashboard_dispatcher_section_ok_for_success_empty_or_missing_last_job():
    for last_job in (
        {"issue": "WR-4", "role": "docs", "outcome": "success"},
        {"issue": "WR-4", "role": "docs", "outcome": ""},
        None,
    ):
        data = _healthy_data()
        if last_job is None:
            data["dispatcher_state"].pop("last_job", None)
        else:
            data["dispatcher_state"]["last_job"] = last_job
        result = DashboardService(FakeInspector(**data)).snapshot()
        assert result["sections"]["dispatcher"]["status"] == "ok"
        assert result["problems"]["count"] == 0


def test_dashboard_container_problems_and_missing_youtrack():
    data = _healthy_data()
    data["docker"] = {
        "error": None,
        "containers": [
            {"name": "youtrack", "state": "running", "status": "Up (unhealthy)", "health": "unhealthy"},
            {"name": "stopped", "state": "exited", "status": "Exited (1)", "health": None},
            {"name": "starting", "state": "running", "status": "Up (health: starting)", "health": "starting"},
        ],
        "summary": {"total": 3, "running": 2, "healthy": 0, "unhealthy": 1, "stopped": 1},
    }
    result = DashboardService(FakeInspector(**data)).snapshot()
    texts = [item["text"] for item in result["problems"]["items"]]
    assert "Контейнер youtrack: нездоров" in texts
    assert "Контейнер stopped: остановлен" in texts
    assert "Контейнер starting: проверка" in texts
    assert result["sections"]["docker"]["status"] == "error"
    assert (
        result["sections"]["docker"]["summary"]
        == "Контейнеров: 3, запущено: 2, остановлено: 1, нездоровых: 1"
    )
    assert result["sections"]["youtrack"]["status"] == "error"
    assert "Контейнер youtrack: нездоров" in result["sections"]["youtrack"]["error"]
    assert result["sections"]["youtrack"]["summary"].startswith("Контейнер: запущен")

    data["docker"] = {
        "error": None,
        "containers": [],
        "summary": {"total": 0, "running": 0, "healthy": 0, "unhealthy": 0, "stopped": 0},
    }
    missing = DashboardService(FakeInspector(**data)).snapshot()
    assert missing["sections"]["youtrack"]["error"] == "Контейнер youtrack не найден"
    assert "Контейнер youtrack не найден" in [item["text"] for item in missing["problems"]["items"]]


def test_snapshot_cached_for_ttl_regardless_of_calls():
    class CountingInspector(FakeInspector):
        def __init__(self) -> None:
            super().__init__()
            self.metrics_calls = 0

        def metrics(self) -> dict[str, Any]:
            self.metrics_calls += 1
            return super().metrics()

    now = [100.0]
    inspector = CountingInspector()
    service = DashboardService(inspector, ttl_seconds=2.0, clock=lambda: now[0])

    first = service.snapshot()
    now[0] = 101.9
    assert service.snapshot() is first
    assert inspector.metrics_calls == 1

    now[0] = 102.0
    second = service.snapshot()
    assert second is not first
    assert inspector.metrics_calls == 2


def test_snapshot_cache_timestamp_set_after_slow_collection():
    class SlowInspector(FakeInspector):
        def __init__(self) -> None:
            super().__init__()
            self.metrics_calls = 0

        def metrics(self) -> dict[str, Any]:
            self.metrics_calls += 1
            now[0] += 3.0
            return super().metrics()

    now = [100.0]
    inspector = SlowInspector()
    service = DashboardService(inspector, ttl_seconds=2.0, clock=lambda: now[0])
    first = service.snapshot()
    assert inspector.metrics_calls == 1
    assert service.snapshot() is first
    assert inspector.metrics_calls == 1
    assert "только для чтения" in (DashboardService.snapshot.__doc__ or "")


def test_dashboard_problems_include_all_opencode_go_accounts():
    data = _healthy_data()
    data["opencode_go"] = {
        "error": None,
        "plan": "OpenCode Go Teams",
        "meters": [],
        "note": None,
        "checked_at": "2026-12-29T10:00:00+00:00",
        "accounts": [
            {
                "id": "server-account",
                "label": "server-account",
                "error": None,
                "plan": "OpenCode Go Teams",
                "meters": [
                    {
                        "key": "month",
                        "label": "За месяц",
                        "used_percent": 92,
                        "remaining_percent": 8,
                        "exhausted": False,
                    }
                ],
                "note": None,
                "checked_at": "2026-12-29T10:00:00+00:00",
            },
            {
                "id": "laptop-account",
                "label": "laptop-account",
                "error": None,
                "plan": "OpenCode Go Plus",
                "meters": [
                    {
                        "key": "month",
                        "label": "За месяц",
                        "used_percent": 100,
                        "remaining_percent": 0,
                        "exhausted": True,
                    }
                ],
                "note": None,
                "checked_at": "2026-12-29T10:00:00+00:00",
            },
        ],
    }
    result = DashboardService(FakeInspector(**data)).snapshot()
    problems = [(item["severity"], item["text"]) for item in result["problems"]["items"]]
    assert (
        "warning",
        "Лимит подписки OpenCode Go (server-account, За месяц): использовано 92%",
    ) in problems
    assert ("error", "Лимит подписки OpenCode Go (laptop-account, За месяц) исчерпан") in problems
