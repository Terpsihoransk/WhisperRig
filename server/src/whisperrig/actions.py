"""Белый список действий сервера, двухшаговое подтверждение и аудит."""

from __future__ import annotations

import json
import logging
import secrets
import threading
import time
from collections.abc import Callable
from dataclasses import dataclass
from datetime import UTC, datetime
from typing import Any

from .auth import AuthService, SessionContext
from .control import (
    ALLOWED_UNITS,
    MAX_LOG_LINES,
    REBOOT_DELAY_SECONDS,
    RESTART_ONLY_UNITS,
    SERVICE_ACTION_LABELS,
    SERVICE_ACTIONS,
    ControlResult,
    ServiceControl,
)
from .dispatcher import DispatcherLogError, DispatcherService
from .docker import DOCKER_ACTIONS, DockerControl, is_valid_container_name
from .pc import PC_POWER_DELAY_SECONDS

logger = logging.getLogger(__name__)

REBOOT_WORD = "ПЕРЕЗАГРУЗИТЬ"
SHUTDOWN_WORD = "ВЫКЛЮЧИТЬ"

SERVICE_ACTIONS_MAP = {
    "service.start": "start",
    "service.stop": "stop",
    "service.restart": "restart",
}
DOCKER_ACTIONS_MAP = {f"docker.{name}": name for name in DOCKER_ACTIONS}
SUPPORTED_ACTIONS = {
    **{key: ("service", value) for key, value in SERVICE_ACTIONS_MAP.items()},
    **{key: ("docker", value) for key, value in DOCKER_ACTIONS_MAP.items()},
    "cleanup.run": ("cleanup", None),
    "server.reboot": ("reboot", None),
    "pc.reboot": ("pc_power", "reboot"),
    "pc.shutdown": ("pc_power", "shutdown"),
}
ACTION_WORDS = {
    "server.reboot": REBOOT_WORD,
    "pc.reboot": REBOOT_WORD,
    "pc.shutdown": SHUTDOWN_WORD,
}
ACTION_LABELS = {
    "service.start": "Запуск сервиса",
    "service.stop": "Остановка сервиса",
    "service.restart": "Перезапуск сервиса",
    "docker.start": "Запуск контейнера",
    "docker.stop": "Остановка контейнера",
    "docker.restart": "Перезапуск контейнера",
    "cleanup.run": "Уборка мусора",
    "server.reboot": "Перезагрузка сервера",
    "pc.reboot": "Перезагрузка ПК",
    "pc.shutdown": "Выключение ПК",
}


class ActionError(Exception):
    def __init__(self, status_code: int, code: str, message: str) -> None:
        super().__init__(message)
        self.status_code = status_code
        self.code = code
        self.message = message


@dataclass(frozen=True)
class PendingAction:
    confirmation_id: str
    user_id: int
    action: str
    unit: str | None
    container: str | None
    expires_at: float
    requires_word: bool


class ActionRegistry:
    def __init__(
        self,
        control: ServiceControl,
        auth: AuthService,
        *,
        docker: DockerControl | None = None,
        dispatcher: DispatcherService | None = None,
        pc: Any | None = None,
        ttl_seconds: float = 120.0,
        clock: Callable[[], float] = time.time,
    ) -> None:
        self.control = control
        self.docker = docker or DockerControl()
        self.dispatcher = dispatcher or DispatcherService()
        self.pc = pc
        self.auth = auth
        self.ttl_seconds = float(ttl_seconds)
        self._clock = clock
        self._pending: dict[str, PendingAction] = {}
        self._lock = threading.Lock()

    def catalog(self) -> dict[str, Any]:
        return {
            "units": [{"unit": unit, "label": label} for unit, label in ALLOWED_UNITS.items()],
            "restart_only_units": [
                {"unit": unit, "label": label} for unit, label in RESTART_ONLY_UNITS.items()
            ],
            "service_actions": [
                {"action": f"service.{name}", "label": SERVICE_ACTION_LABELS[name]}
                for name in SERVICE_ACTIONS
            ],
            "docker_actions": [
                {"action": f"docker.{name}", "label": ACTION_LABELS[f"docker.{name}"]}
                for name in DOCKER_ACTIONS
            ],
            "action_labels": ACTION_LABELS,
            "cleanup": {"action": "cleanup.run", "label": "Убрать мусор"},
            "reboot": {
                "action": "server.reboot",
                "label": "Перезагрузить сервер",
                "word": REBOOT_WORD,
                "delay_seconds": REBOOT_DELAY_SECONDS,
            },
            "pc": {
                "reboot": {
                    "action": "pc.reboot",
                    "label": "Перезагрузить ПК",
                    "word": REBOOT_WORD,
                    "delay_seconds": PC_POWER_DELAY_SECONDS,
                },
                "shutdown": {
                    "action": "pc.shutdown",
                    "label": "Выключить ПК",
                    "word": SHUTDOWN_WORD,
                    "delay_seconds": PC_POWER_DELAY_SECONDS,
                },
            },
            "log_units": [{"unit": unit, "label": label} for unit, label in ALLOWED_UNITS.items()],
            "ttl_seconds": self.ttl_seconds,
        }

    def _audit(
        self,
        event: str,
        ctx: SessionContext,
        details: dict[str, Any],
        remote_addr: str | None,
    ) -> None:
        self.auth.log_audit(
            event,
            user_id=ctx.user["id"],
            username=ctx.user["username"],
            remote_addr=remote_addr,
            details=details,
        )

    def _refuse(
        self,
        ctx: SessionContext,
        *,
        action: str | None,
        unit: str | None,
        reason: str,
        status_code: int,
        code: str,
        message: str,
        remote_addr: str | None,
        container: str | None = None,
        event: str = "action_refused",
        extra: dict[str, Any] | None = None,
    ) -> ActionError:
        details: dict[str, Any] = {"action": action, "unit": unit, "reason": reason}
        if container is not None:
            details["container"] = container
        if extra:
            details.update(extra)
        self._audit(event, ctx, details, remote_addr)
        return ActionError(status_code, code, message)

    def _normalize(
        self,
        ctx: SessionContext,
        action: str,
        unit: str | None,
        container: str | None,
        remote_addr: str | None,
    ) -> tuple[str, str, str | None, str | None]:
        spec = SUPPORTED_ACTIONS.get(action)
        if spec is None:
            raise self._refuse(
                ctx,
                action=action,
                unit=unit,
                container=container,
                reason="action_not_allowed",
                status_code=403,
                code="action_not_allowed",
                message="Действие не входит в белый список",
                remote_addr=remote_addr,
            )
        kind, service_action = spec
        if kind == "service":
            if container:
                raise self._refuse(
                    ctx,
                    action=action,
                    unit=unit,
                    container=container,
                    reason="unexpected_container",
                    status_code=400,
                    code="invalid_action",
                    message="Для действия с сервисом контейнер не указывается",
                    remote_addr=remote_addr,
                )
            if not unit:
                raise self._refuse(
                    ctx,
                    action=action,
                    unit=unit,
                    reason="unit_required",
                    status_code=400,
                    code="unit_required",
                    message="Не указан сервис",
                    remote_addr=remote_addr,
                )
            if unit not in ALLOWED_UNITS and unit not in RESTART_ONLY_UNITS:
                raise self._refuse(
                    ctx,
                    action=action,
                    unit=unit,
                    reason="unit_not_allowed",
                    status_code=403,
                    code="action_not_allowed",
                    message="Сервис не входит в белый список",
                    remote_addr=remote_addr,
                )
            if unit in RESTART_ONLY_UNITS and service_action != "restart":
                raise self._refuse(
                    ctx,
                    action=action,
                    unit=unit,
                    reason="unit_not_allowed",
                    status_code=403,
                    code="action_not_allowed",
                    message="Для этого сервиса разрешён только перезапуск",
                    remote_addr=remote_addr,
                )
            assert service_action is not None
            return kind, service_action, unit, None
        if kind == "docker":
            if unit:
                raise self._refuse(
                    ctx,
                    action=action,
                    unit=unit,
                    container=container,
                    reason="unexpected_unit",
                    status_code=400,
                    code="invalid_action",
                    message="Для действия с контейнером сервис не указывается",
                    remote_addr=remote_addr,
                )
            if not container:
                raise self._refuse(
                    ctx,
                    action=action,
                    unit=None,
                    container=container,
                    reason="container_required",
                    status_code=400,
                    code="container_required",
                    message="Не указан контейнер",
                    remote_addr=remote_addr,
                )
            if not is_valid_container_name(container):
                raise self._refuse(
                    ctx,
                    action=action,
                    unit=None,
                    container=container,
                    reason="container_not_allowed",
                    status_code=403,
                    code="container_not_allowed",
                    message="Недопустимое имя контейнера",
                    remote_addr=remote_addr,
                )
            listing = self.docker.containers()
            if listing.get("error"):
                raise self._refuse(
                    ctx,
                    action=action,
                    unit=None,
                    container=container,
                    reason="docker_unavailable",
                    status_code=503,
                    code="docker_unavailable",
                    message=str(listing["error"]),
                    remote_addr=remote_addr,
                )
            names = {item["name"] for item in listing.get("containers", [])}
            if container not in names:
                raise self._refuse(
                    ctx,
                    action=action,
                    unit=None,
                    container=container,
                    reason="container_not_allowed",
                    status_code=403,
                    code="container_not_allowed",
                    message="Контейнер не входит в белый список",
                    remote_addr=remote_addr,
                )
            assert service_action is not None
            return kind, service_action, None, container
        if container:
            raise self._refuse(
                ctx,
                action=action,
                unit=unit,
                container=container,
                reason="unexpected_container",
                status_code=400,
                code="invalid_action",
                message="Для этого действия контейнер не указывается",
                remote_addr=remote_addr,
            )
        if unit:
            raise self._refuse(
                ctx,
                action=action,
                unit=unit,
                reason="unexpected_unit",
                status_code=400,
                code="invalid_action",
                message="Для этого действия сервис не указывается",
                remote_addr=remote_addr,
            )
        return kind, action, None, None

    def _purge_old_locked(self, now: float) -> None:
        cutoff = now - self.ttl_seconds
        for key in [key for key, item in self._pending.items() if item.expires_at < cutoff]:
            self._pending.pop(key, None)

    def request(
        self,
        ctx: SessionContext,
        action: str,
        unit: str | None = None,
        container: str | None = None,
        *,
        remote_addr: str | None = None,
    ) -> dict[str, Any]:
        _kind, _service_action, normalized_unit, normalized_container = self._normalize(
            ctx, action, unit, container, remote_addr
        )
        now = self._clock()
        token = secrets.token_urlsafe(24)
        expires_at = now + self.ttl_seconds
        pending = PendingAction(
            confirmation_id=token,
            user_id=ctx.user["id"],
            action=action,
            unit=normalized_unit,
            container=normalized_container,
            expires_at=expires_at,
            requires_word=action in ACTION_WORDS,
        )
        with self._lock:
            self._purge_old_locked(now)
            self._pending[token] = pending
        details: dict[str, Any] = {"action": action, "unit": normalized_unit}
        if normalized_container is not None:
            details["container"] = normalized_container
        self._audit("action_requested", ctx, details, remote_addr)
        return {
            "confirmation_id": token,
            "action": action,
            "label": ACTION_LABELS.get(action, action),
            "unit": normalized_unit,
            "container": normalized_container,
            "expires_at": datetime.fromtimestamp(expires_at, UTC).isoformat(timespec="seconds"),
            "ttl_seconds": self.ttl_seconds,
            "requires_word": pending.requires_word,
        }

    def confirm(
        self,
        ctx: SessionContext,
        confirmation_id: str,
        word: str | None = None,
        *,
        remote_addr: str | None = None,
    ) -> dict[str, Any]:
        with self._lock:
            pending = self._pending.get(confirmation_id)
            if pending is None:
                raise self._refuse(
                    ctx,
                    action=None,
                    unit=None,
                    reason="confirmation_not_found",
                    status_code=400,
                    code="confirmation_invalid",
                    message="Подтверждение не найдено или уже использовано",
                    remote_addr=remote_addr,
                )
            if pending.user_id != ctx.user["id"]:
                raise self._refuse(
                    ctx,
                    action=pending.action,
                    unit=pending.unit,
                    container=pending.container,
                    reason="confirmation_user_mismatch",
                    status_code=403,
                    code="confirmation_forbidden",
                    message="Подтверждение принадлежит другому пользователю",
                    remote_addr=remote_addr,
                )
            now = self._clock()
            if now >= pending.expires_at:
                self._pending.pop(confirmation_id, None)
                raise self._refuse(
                    ctx,
                    action=pending.action,
                    unit=pending.unit,
                    container=pending.container,
                    reason="confirmation_expired",
                    status_code=400,
                    code="confirmation_expired",
                    message="Срок подтверждения истёк, запросите действие заново",
                    remote_addr=remote_addr,
                )
            self._pending.pop(confirmation_id, None)

        expected_word = ACTION_WORDS.get(pending.action)
        if expected_word and (word or "").strip().upper() != expected_word:
            raise self._refuse(
                ctx,
                action=pending.action,
                unit=pending.unit,
                container=pending.container,
                reason="confirm_word_invalid",
                status_code=400,
                code="confirm_word_invalid",
                message=f"Неверное слово подтверждения, нужно: {expected_word}",
                remote_addr=remote_addr,
            )

        result = self._execute(ctx, pending.action, pending.unit, pending.container, remote_addr)
        return {
            "action": pending.action,
            "label": ACTION_LABELS.get(pending.action, pending.action),
            "unit": pending.unit,
            "container": pending.container,
            "status": "ok" if result.ok else "error",
            "message": result.message,
            "details": result.details,
        }

    def _execute(
        self,
        ctx: SessionContext,
        action: str,
        unit: str | None,
        container: str | None,
        remote_addr: str | None,
    ) -> ControlResult:
        kind, service_action = SUPPORTED_ACTIONS[action]
        try:
            if kind == "service":
                assert unit is not None and service_action is not None
                result = self.control.service(service_action, unit)
            elif kind == "docker":
                assert container is not None and service_action is not None
                result = self.docker.action(service_action, container)
            elif kind == "cleanup":
                result = self.control.cleanup()
            elif kind == "reboot":
                result = self.control.reboot()
            elif kind == "pc_power":
                assert service_action in ("reboot", "shutdown")
                if self.pc is None:
                    result = ControlResult(False, "ПК не настроен", {"action": service_action})
                else:
                    result = self.pc.power(service_action)
            else:
                result = ControlResult(False, "Неизвестное действие", {"action": action})
        except Exception:  # noqa: BLE001 - сбой адаптера не должен ронять API
            logger.exception("Ошибка выполнения действия %s", action)
            result = ControlResult(False, "Не удалось выполнить действие", {"error": "exception"})
        details: dict[str, Any] = {
            "action": action,
            "unit": unit,
            "result": "success" if result.ok else "error",
            "message": result.message[:500],
        }
        if container is not None:
            details["container"] = container
        self._audit("action_executed", ctx, details, remote_addr)
        return result

    def read_logs(
        self,
        ctx: SessionContext,
        unit: str,
        lines: int = 200,
        *,
        remote_addr: str | None = None,
    ) -> dict[str, Any]:
        if unit not in ALLOWED_UNITS:
            raise self._refuse(
                ctx,
                action="logs.read",
                unit=unit,
                reason="unit_not_allowed",
                status_code=403,
                code="unit_not_allowed",
                message="Сервис не входит в белый список",
                remote_addr=remote_addr,
                event="logs_refused",
            )
        if not 1 <= lines <= MAX_LOG_LINES:
            raise ActionError(
                422,
                "invalid_lines",
                f"Число строк должно быть от 1 до {MAX_LOG_LINES}",
            )
        try:
            data = self.control.logs(unit, lines)
        except Exception:  # noqa: BLE001
            logger.exception("Ошибка чтения логов %s", unit)
            data = {"unit": unit, "lines": [], "error": "Не удалось прочитать логи"}
        return {
            "unit": unit,
            "label": ALLOWED_UNITS[unit],
            "lines": data.get("lines", []),
            "error": data.get("error"),
        }

    def read_docker_logs(
        self,
        ctx: SessionContext,
        container: str,
        lines: int = 200,
        *,
        remote_addr: str | None = None,
    ) -> dict[str, Any]:
        if not 1 <= lines <= MAX_LOG_LINES:
            raise ActionError(
                422,
                "invalid_lines",
                f"Число строк должно быть от 1 до {MAX_LOG_LINES}",
            )
        if not is_valid_container_name(container):
            raise self._refuse(
                ctx,
                action="docker.logs",
                unit=None,
                container=container,
                reason="container_not_allowed",
                status_code=403,
                code="container_not_allowed",
                message="Недопустимое имя контейнера",
                remote_addr=remote_addr,
                event="logs_refused",
            )
        listing = self.docker.containers()
        if listing.get("error"):
            raise self._refuse(
                ctx,
                action="docker.logs",
                unit=None,
                container=container,
                reason="docker_unavailable",
                status_code=503,
                code="docker_unavailable",
                message=str(listing["error"]),
                remote_addr=remote_addr,
                event="logs_refused",
            )
        if container not in {item["name"] for item in listing.get("containers", [])}:
            raise self._refuse(
                ctx,
                action="docker.logs",
                unit=None,
                container=container,
                reason="container_not_allowed",
                status_code=403,
                code="container_not_allowed",
                message="Контейнер не входит в белый список",
                remote_addr=remote_addr,
                event="logs_refused",
            )
        try:
            data = self.docker.logs(container, lines)
        except Exception:  # noqa: BLE001
            logger.exception("Ошибка чтения логов контейнера %s", container)
            data = {"container": container, "lines": [], "error": "Не удалось прочитать логи"}
        return {
            "container": container,
            "lines": data.get("lines", []),
            "error": data.get("error"),
        }

    def read_dispatcher_log(
        self,
        ctx: SessionContext,
        name: str,
        lines: int = 200,
        *,
        remote_addr: str | None = None,
    ) -> dict[str, Any]:
        if not 1 <= lines <= MAX_LOG_LINES:
            raise ActionError(
                422,
                "invalid_lines",
                f"Число строк должно быть от 1 до {MAX_LOG_LINES}",
            )
        try:
            data = self.dispatcher.read_log(name, lines)
        except DispatcherLogError as exc:
            raise self._refuse(
                ctx,
                action="dispatcher.logs",
                unit=None,
                reason=exc.reason,
                status_code=exc.status_code,
                code=exc.code,
                message=exc.message,
                remote_addr=remote_addr,
                event="logs_refused",
                extra={"log": name},
            ) from None
        except Exception:  # noqa: BLE001
            logger.exception("Ошибка чтения лога запуска диспетчера")
            data = {
                "name": name,
                "lines": [],
                "error": "Не удалось прочитать лог запуска",
                "size_bytes": None,
            }
        return data

    def audit_items(self, limit: int = 50) -> list[dict[str, Any]]:
        limit = max(1, min(200, limit))
        with self.auth.db.connect() as conn:
            rows = conn.execute(
                """
                SELECT id, at, user_id, username, event, details
                FROM audit_log
                WHERE event LIKE 'action_%' OR event LIKE 'logs_%'
                ORDER BY id DESC
                LIMIT ?
                """,
                (limit,),
            ).fetchall()
        items: list[dict[str, Any]] = []
        for row in rows:
            try:
                details = json.loads(row["details"] or "{}")
            except ValueError, TypeError:
                details = {}
            if not isinstance(details, dict):
                details = {}
            items.append(
                {
                    "id": row["id"],
                    "at": row["at"],
                    "user_id": row["user_id"],
                    "username": row["username"],
                    "event": row["event"],
                    "details": details,
                    "action": details.get("action"),
                    "unit": details.get("unit"),
                    "container": details.get("container"),
                    "result": details.get("result") or details.get("reason"),
                    "message": details.get("message"),
                }
            )
        return items
