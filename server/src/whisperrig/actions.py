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
    SERVICE_ACTION_LABELS,
    SERVICE_ACTIONS,
    ControlResult,
    ServiceControl,
)

logger = logging.getLogger(__name__)

REBOOT_WORD = "ПЕРЕЗАГРУЗИТЬ"

SERVICE_ACTIONS_MAP = {
    "service.start": "start",
    "service.stop": "stop",
    "service.restart": "restart",
}
SUPPORTED_ACTIONS = {
    **{key: ("service", value) for key, value in SERVICE_ACTIONS_MAP.items()},
    "cleanup.run": ("cleanup", None),
    "server.reboot": ("reboot", None),
}
ACTION_REQUIRES_WORD = {"server.reboot": True}
ACTION_LABELS = {
    "service.start": "Запуск сервиса",
    "service.stop": "Остановка сервиса",
    "service.restart": "Перезапуск сервиса",
    "cleanup.run": "Уборка мусора",
    "server.reboot": "Перезагрузка сервера",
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
    expires_at: float
    requires_word: bool


class ActionRegistry:
    def __init__(
        self,
        control: ServiceControl,
        auth: AuthService,
        *,
        ttl_seconds: float = 120.0,
        clock: Callable[[], float] = time.time,
    ) -> None:
        self.control = control
        self.auth = auth
        self.ttl_seconds = float(ttl_seconds)
        self._clock = clock
        self._pending: dict[str, PendingAction] = {}
        self._lock = threading.Lock()

    def catalog(self) -> dict[str, Any]:
        return {
            "units": [{"unit": unit, "label": label} for unit, label in ALLOWED_UNITS.items()],
            "service_actions": [
                {"action": f"service.{name}", "label": SERVICE_ACTION_LABELS[name]}
                for name in SERVICE_ACTIONS
            ],
            "cleanup": {"action": "cleanup.run", "label": "Убрать мусор"},
            "reboot": {
                "action": "server.reboot",
                "label": "Перезагрузить сервер",
                "word": REBOOT_WORD,
                "delay_seconds": REBOOT_DELAY_SECONDS,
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
        event: str = "action_refused",
        extra: dict[str, Any] | None = None,
    ) -> ActionError:
        details: dict[str, Any] = {"action": action, "unit": unit, "reason": reason}
        if extra:
            details.update(extra)
        self._audit(event, ctx, details, remote_addr)
        return ActionError(status_code, code, message)

    def _normalize(
        self,
        ctx: SessionContext,
        action: str,
        unit: str | None,
        remote_addr: str | None,
    ) -> tuple[str, str, str | None]:
        spec = SUPPORTED_ACTIONS.get(action)
        if spec is None:
            raise self._refuse(
                ctx,
                action=action,
                unit=unit,
                reason="action_not_allowed",
                status_code=403,
                code="action_not_allowed",
                message="Действие не входит в белый список",
                remote_addr=remote_addr,
            )
        kind, service_action = spec
        if kind == "service":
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
            if unit not in ALLOWED_UNITS:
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
            assert service_action is not None
            return kind, service_action, unit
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
        return kind, action, None

    def _purge_old_locked(self, now: float) -> None:
        cutoff = now - self.ttl_seconds
        for key in [key for key, item in self._pending.items() if item.expires_at < cutoff]:
            self._pending.pop(key, None)

    def request(
        self,
        ctx: SessionContext,
        action: str,
        unit: str | None = None,
        *,
        remote_addr: str | None = None,
    ) -> dict[str, Any]:
        _kind, _service_action, normalized_unit = self._normalize(ctx, action, unit, remote_addr)
        now = self._clock()
        token = secrets.token_urlsafe(24)
        expires_at = now + self.ttl_seconds
        pending = PendingAction(
            confirmation_id=token,
            user_id=ctx.user["id"],
            action=action,
            unit=normalized_unit,
            expires_at=expires_at,
            requires_word=ACTION_REQUIRES_WORD.get(action, False),
        )
        with self._lock:
            self._purge_old_locked(now)
            self._pending[token] = pending
        self._audit(
            "action_requested",
            ctx,
            {"action": action, "unit": normalized_unit},
            remote_addr,
        )
        return {
            "confirmation_id": token,
            "action": action,
            "label": ACTION_LABELS.get(action, action),
            "unit": normalized_unit,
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
                    reason="confirmation_expired",
                    status_code=400,
                    code="confirmation_expired",
                    message="Срок подтверждения истёк, запросите действие заново",
                    remote_addr=remote_addr,
                )
            self._pending.pop(confirmation_id, None)

        if pending.requires_word and (word or "").strip().upper() != REBOOT_WORD:
            raise self._refuse(
                ctx,
                action=pending.action,
                unit=pending.unit,
                reason="confirm_word_invalid",
                status_code=400,
                code="confirm_word_invalid",
                message=f"Неверное слово подтверждения, нужно: {REBOOT_WORD}",
                remote_addr=remote_addr,
            )

        result = self._execute(ctx, pending.action, pending.unit, remote_addr)
        return {
            "action": pending.action,
            "label": ACTION_LABELS.get(pending.action, pending.action),
            "unit": pending.unit,
            "status": "ok" if result.ok else "error",
            "message": result.message,
            "details": result.details,
        }

    def _execute(
        self,
        ctx: SessionContext,
        action: str,
        unit: str | None,
        remote_addr: str | None,
    ) -> ControlResult:
        kind, service_action = SUPPORTED_ACTIONS[action]
        try:
            if kind == "service":
                assert unit is not None and service_action is not None
                result = self.control.service(service_action, unit)
            elif kind == "cleanup":
                result = self.control.cleanup()
            else:
                result = self.control.reboot()
        except Exception:  # noqa: BLE001 - сбой адаптера не должен ронять API
            logger.exception("Ошибка выполнения действия %s", action)
            result = ControlResult(False, "Не удалось выполнить действие", {"error": "exception"})
        details: dict[str, Any] = {
            "action": action,
            "unit": unit,
            "result": "success" if result.ok else "error",
            "message": result.message[:500],
        }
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
                    "result": details.get("result") or details.get("reason"),
                    "message": details.get("message"),
                }
            )
        return items
