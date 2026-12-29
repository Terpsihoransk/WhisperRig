"""Сводка дашборда: плитки разделов и список проблем по данным SystemInspector."""

from __future__ import annotations

import threading
import time
from collections.abc import Callable
from typing import Any

from .inspector import SystemInspector, now_iso, usage_accounts

SERVICE_STATES_RU = {
    "active": "активен",
    "inactive": "остановлен",
    "failed": "ошибка",
    "activating": "запускается",
    "deactivating": "останавливается",
    "unknown": "неизвестно",
}

DOCKER_STATES_RU = {
    "running": "запущен",
    "healthy": "здоров",
    "unhealthy": "нездоров",
    "starting": "проверка",
    "exited": "остановлен",
    "created": "создан",
    "paused": "приостановлен",
    "restarting": "перезапускается",
    "dead": "остановлен",
}


def _service_state_ru(state: Any, remaining_processes: int | None = None) -> str:
    if state == "deactivating" and remaining_processes:
        return f"основной процесс остановлен, осталось процессов: {remaining_processes}"
    if not state:
        return "—"
    return SERVICE_STATES_RU.get(str(state), "неизвестно")


def _docker_state_ru(state: Any) -> str:
    if not state:
        return "—"
    return DOCKER_STATES_RU.get(str(state), "неизвестно")


def _service_index(services: dict[str, Any]) -> dict[str, dict[str, Any]]:
    return {item["unit"]: item for item in services.get("items", []) if item.get("unit")}


def _service_error(service: dict[str, Any] | None, unit: str) -> str | None:
    if service is None:
        return f"Нет данных о сервисе {unit}"
    if service.get("error"):
        return str(service["error"])
    if not service.get("active"):
        state = service.get("state")
        if not state:
            return "Сервис не активен (неизвестно)"
        text = _service_state_ru(state, service.get("remaining_processes"))
        return f"Сервис не активен ({text})"
    return None


class DashboardService:
    def __init__(
        self,
        inspector: SystemInspector,
        *,
        ttl_seconds: float = 0.0,
        clock: Callable[[], float] = time.monotonic,
    ) -> None:
        self.inspector = inspector
        self.ttl_seconds = ttl_seconds
        self.clock = clock
        self._lock = threading.Lock()
        self._cache: tuple[float, dict[str, Any]] | None = None

    def snapshot(self) -> dict[str, Any]:
        """Вернуть сводку дашборда только для чтения.

        Общий снимок для всех клиентов: внешние источники опрашиваются не чаще
        ttl_seconds, независимо от числа WS/HTTP запросов. Возвращаемый словарь
        разделяется между HTTP-сериализацией, WS и уведомлениями и не должен
        изменяться вызывающими. Метка кэша ставится после завершения сбора, чтобы
        ожидающие на блокировке клиенты получили уже готовый свежий снимок.
        """
        with self._lock:
            now = self.clock()
            if self._cache is not None and self.ttl_seconds > 0 and now - self._cache[0] < self.ttl_seconds:
                return self._cache[1]
            data = self._collect()
            self._cache = (self.clock(), data)
            return data

    def _collect(self) -> dict[str, Any]:
        generated_at = now_iso()
        metrics = self.inspector.metrics()
        services = self.inspector.services()
        docker = self.inspector.docker()
        checks = self.inspector.checks(docker)
        backups = self.inspector.backups()
        backup = backups.get("postgresql") or self.inspector.backup()
        usage = self.inspector.opencode_go()
        dispatcher_state = self.inspector.dispatcher_status()
        jarvis_state = self.inspector.jarvis_state()
        by_unit = _service_index(services)
        sections = {
            "docker": self._docker_section(docker),
            "dispatcher": self._dispatcher_section(by_unit.get("youtrack-dispatcher"), dispatcher_state),
            "jarvis": self._jarvis_section(by_unit.get("jarvis-voice"), jarvis_state),
            "opencode": self._opencode_section(by_unit),
            "youtrack": self._youtrack_section(docker, checks),
        }
        problems = self._problems(
            metrics=metrics,
            services=services,
            checks=checks,
            docker=docker,
            backups=backups,
            usage=usage,
            dispatcher_state=dispatcher_state,
            jarvis_state=jarvis_state,
        )
        return {
            "generated_at": generated_at,
            "metrics": metrics,
            "services": services,
            "checks": checks,
            "docker": docker,
            "backup": backup,
            "backups": backups,
            "opencode_go": usage,
            "sections": sections,
            "problems": {"count": len(problems), "items": problems},
        }

    def _docker_section(self, docker: dict[str, Any]) -> dict[str, Any]:
        if docker.get("error"):
            return {"status": "error", "summary": "Docker недоступен", "error": docker["error"]}
        summary = docker["summary"]
        parts = [f"Контейнеров: {summary['total']}", f"запущено: {summary['running']}"]
        if summary["stopped"]:
            parts.append(f"остановлено: {summary['stopped']}")
        if summary["unhealthy"]:
            parts.append(f"нездоровых: {summary['unhealthy']}")
        status = "error" if (summary["stopped"] or summary["unhealthy"]) else "ok"
        return {"status": status, "summary": ", ".join(parts), "error": None}

    def _dispatcher_section(self, service: dict[str, Any] | None, state: dict[str, Any]) -> dict[str, Any]:
        errors: list[str] = []
        service_error = _service_error(service, "youtrack-dispatcher")
        if service_error:
            errors.append(service_error)
        if state.get("error"):
            errors.append(str(state["error"]))
        active_jobs = state.get("active_jobs") or []
        last_job = state.get("last_job")
        error_count = int(state.get("error_count") or 0)
        network_error_count = int(state.get("network_error_count") or 0)
        consecutive = int(state.get("consecutive_poll_failures") or 0)
        last_error = state.get("last_error") if isinstance(state.get("last_error"), dict) else None
        last_network_error = (
            state.get("last_network_error") if isinstance(state.get("last_network_error"), dict) else None
        )
        recent_errors = state.get("recent_errors") if isinstance(state.get("recent_errors"), list) else []
        recent_network_errors = (
            state.get("recent_network_errors") if isinstance(state.get("recent_network_errors"), list) else []
        )
        last_action = state.get("last_action") if isinstance(state.get("last_action"), dict) else None
        recent_actions = state.get("recent_actions") if isinstance(state.get("recent_actions"), list) else []
        service_state = service.get("state") if service else None
        service_remaining = service.get("remaining_processes") if service else None
        parts = [f"Сервис: {_service_state_ru(service_state, service_remaining)}"]
        if active_jobs:
            jobs = []
            for job in active_jobs:
                issue = job.get("issue") or "—"
                role = job.get("role") or "—"
                jobs.append(f"{issue} ({role})")
            parts.append("В работе: " + ", ".join(jobs))
        else:
            parts.append("В работе: нет")
        if isinstance(last_job, dict):
            last_issue = last_job.get("issue") or "—"
            last_role = last_job.get("role") or "—"
            outcome = last_job.get("outcome") or "—"
            parts.append(f"Последняя: {last_issue} ({last_role}, {outcome})")
        if error_count:
            parts.append(f"Ошибок: {error_count}")
        if network_error_count:
            parts.append(f"Сетевых сбоев: {network_error_count}")
        if consecutive:
            parts.append(f"Неудачных опросов подряд: {consecutive}")
        last_outcome = ""
        if isinstance(last_job, dict):
            last_outcome = str(last_job.get("outcome") or "").strip()
        last_job_failed = bool(last_outcome and last_outcome.lower() != "success")
        if errors or last_job_failed:
            status = "error"
        elif error_count or network_error_count or consecutive:
            status = "warning"
        else:
            status = "ok"
        return {
            "status": status,
            "summary": " · ".join(parts),
            "error": "; ".join(errors) if errors else None,
            "service_state": service.get("state") if service else None,
            "active_jobs": active_jobs,
            "last_job": last_job,
            "error_count": error_count,
            "last_error": last_error if last_error is not None else state.get("last_error"),
            "last_poll_at": state.get("last_poll_at"),
            "last_poll_ok_at": state.get("last_poll_ok_at"),
            "last_poll_duration_ms": state.get("last_poll_duration_ms"),
            "poll_interval_seconds": state.get("poll_interval_seconds"),
            "last_project": state.get("last_project"),
            "recent_errors": recent_errors,
            "network_error_count": network_error_count,
            "last_network_error": last_network_error,
            "recent_network_errors": recent_network_errors,
            "consecutive_poll_failures": consecutive,
            "last_action": last_action,
            "recent_actions": recent_actions,
        }

    def _jarvis_section(self, service: dict[str, Any] | None, state: dict[str, Any]) -> dict[str, Any]:
        errors: list[str] = []
        service_error = _service_error(service, "jarvis-voice")
        if service_error:
            errors.append(service_error)
        if state.get("error"):
            errors.append(str(state["error"]))
        reminders_count = state.get("reminders_count")
        alarm_enabled = state.get("alarm_enabled")
        opencode_enabled = state.get("opencode_enabled")
        service_state = service.get("state") if service else None
        service_remaining = service.get("remaining_processes") if service else None
        return {
            "status": "error" if errors else "ok",
            "summary": f"Сервис: {_service_state_ru(service_state, service_remaining)}",
            "error": "; ".join(errors) if errors else None,
            "reminders_count": reminders_count,
            "alarm_enabled": alarm_enabled,
            "opencode_enabled": opencode_enabled,
        }

    def _opencode_section(self, by_unit: dict[str, dict[str, Any]]) -> dict[str, Any]:
        instances: list[dict[str, Any]] = []
        errors: list[str] = []
        for user, unit in (("kate", "opencode-server"), ("stepan", "opencode-server-stepan")):
            service = by_unit.get(unit)
            service_error = _service_error(service, unit)
            if service_error:
                errors.append(f"{user}: {service_error}")
            instances.append(
                {
                    "user": user,
                    "unit": unit,
                    "state": service.get("state") if service else None,
                    "active": service.get("active") if service else None,
                    "error": service_error,
                    "remaining_processes": service.get("remaining_processes") if service else None,
                }
            )
        summary = "Экземпляры OpenCode: " + ", ".join(
            f"{item['user']} — {_service_state_ru(item['state'], item['remaining_processes'])}"
            for item in instances
        )
        return {
            "status": "error" if errors else "ok",
            "summary": summary,
            "error": "; ".join(errors) if errors else None,
            "instances": instances,
        }

    def _youtrack_section(self, docker: dict[str, Any], checks: dict[str, Any]) -> dict[str, Any]:
        errors: list[str] = []
        container: dict[str, Any] | None = None
        if docker.get("error"):
            errors.append(str(docker["error"]))
        else:
            container = next((item for item in docker["containers"] if item["name"] == "youtrack"), None)
            if container is None:
                errors.append("Контейнер youtrack не найден")
            else:
                if container["state"] != "running":
                    errors.append(f"Контейнер youtrack: {_docker_state_ru(container['state'])}")
                if container.get("health") == "unhealthy":
                    errors.append(f"Контейнер youtrack: {_docker_state_ru('unhealthy')}")
        check = next((item for item in checks["items"] if item["key"] == "youtrack"), None)
        if check is None:
            errors.append("Нет HTTP-проверки YouTrack")
        elif not check["ok"]:
            errors.append(f"HTTP-проверка YouTrack: {check['detail']}")
        parts: list[str] = []
        if container is not None:
            parts.append(f"Контейнер: {_docker_state_ru(container['state'])}")
        if check is not None:
            parts.append(f"HTTP: {check['detail']}")
        if not parts:
            parts.append("нет данных")
        return {
            "status": "error" if errors else "ok",
            "summary": " · ".join(parts),
            "error": "; ".join(errors) if errors else None,
        }

    def _problems(
        self,
        *,
        metrics: dict[str, Any],
        services: dict[str, Any],
        checks: dict[str, Any],
        docker: dict[str, Any],
        backups: dict[str, dict[str, Any]],
        usage: dict[str, Any],
        dispatcher_state: dict[str, Any],
        jarvis_state: dict[str, Any],
    ) -> list[dict[str, Any]]:
        problems: list[dict[str, Any]] = []
        seen: set[str] = set()

        def add(source: str, severity: str, text: str) -> None:
            if text in seen:
                return
            seen.add(text)
            problems.append({"source": source, "severity": severity, "text": text})

        for error in metrics.get("errors", []):
            add("server", "warning", str(error))

        if services.get("error"):
            add("services", "error", str(services["error"]))
        for item in services.get("items", []):
            if item.get("error") and not services.get("error"):
                add("services", "error", f"Сервис {item['label']}: {item['error']}")
            elif not item.get("active") and item.get("state"):
                add(
                    "services",
                    "error",
                    f"Сервис {item['label']} ({item['unit']}): "
                    f"{_service_state_ru(item['state'], item.get('remaining_processes'))}",
                )

        for item in checks.get("items", []):
            if item["key"] in {"app", "prometheus", "grafana", "postgresql", "youtrack"} and not item["ok"]:
                add("checks", "error", f"{item['label']}: {item['detail']}")

        if docker.get("error"):
            add("docker", "error", str(docker["error"]))
        else:
            if not any(item["name"] == "youtrack" for item in docker.get("containers", [])):
                add("docker", "error", "Контейнер youtrack не найден")
            for container in docker.get("containers", []):
                if container["state"] != "running":
                    add(
                        "docker",
                        "error",
                        f"Контейнер {container['name']}: {_docker_state_ru(container['state'])}",
                    )
                elif container.get("health") == "unhealthy":
                    add(
                        "docker",
                        "error",
                        f"Контейнер {container['name']}: {_docker_state_ru('unhealthy')}",
                    )
                elif container.get("health") == "starting":
                    add(
                        "docker",
                        "warning",
                        f"Контейнер {container['name']}: {_docker_state_ru('starting')}",
                    )

        for key, label in (
            ("postgresql", "PostgreSQL"),
            ("youtrack", "YouTrack"),
            ("whisperrig", "WhisperRig"),
            ("magic_context", "Magic Context"),
        ):
            backup = backups.get(key)
            if not isinstance(backup, dict):
                continue
            if backup.get("error"):
                add("backup", "error", f"Бэкап {label}: {backup['error']}")
            elif backup.get("status") == "warning":
                add("backup", "warning", f"Бэкап {label}: последний дамп {backup.get('detail')}")
            elif backup.get("status") == "error":
                add("backup", "error", f"Бэкап {label}: последний дамп {backup.get('detail')} (устарел)")

        accounts = usage_accounts(usage)
        multi_accounts = len(accounts) > 1
        for account in accounts:
            account_label = str(account.get("label") or account.get("id") or "")
            if account.get("error"):
                suffix = f" ({account_label})" if multi_accounts and account_label else ""
                add("opencode_go", "warning", f"Подписка OpenCode Go{suffix}: {account['error']}")
            for meter in account.get("meters", []):
                label = str(meter.get("label") or meter.get("key") or "")
                if multi_accounts and account_label:
                    label = f"{account_label}, {label}" if label else account_label
                if meter.get("exhausted"):
                    add("opencode_go", "error", f"Лимит подписки OpenCode Go ({label}) исчерпан")
                elif int(meter.get("used_percent") or 0) >= 90:
                    add(
                        "opencode_go",
                        "warning",
                        f"Лимит подписки OpenCode Go ({label}): использовано {meter['used_percent']}%",
                    )

        if dispatcher_state.get("error"):
            add("dispatcher", "error", f"Диспетчер: {dispatcher_state['error']}")
        elif int(dispatcher_state.get("error_count") or 0) > 0:
            add(
                "dispatcher",
                "warning",
                f"Диспетчер: ошибок {dispatcher_state['error_count']}",
            )
        last_job = dispatcher_state.get("last_job")
        if isinstance(last_job, dict):
            outcome = str(last_job.get("outcome") or "").strip()
            if outcome and outcome.lower() != "success":
                issue = last_job.get("issue") or "—"
                role = last_job.get("role") or "—"
                add(
                    "dispatcher",
                    "error",
                    f"Диспетчер: последний запуск {issue} ({role}) завершился: {outcome}",
                )
        if jarvis_state.get("error"):
            add("jarvis", "error", f"Джарвис: {jarvis_state['error']}")

        return problems
