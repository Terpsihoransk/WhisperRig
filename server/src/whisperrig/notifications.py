"""Уведомления: настройки, правила, журнал доставки и WebSocket-хаб устройств."""

from __future__ import annotations

import asyncio
import contextlib
import json
import logging
import re
import threading
import uuid
from collections import deque
from collections.abc import Callable, Collection
from datetime import UTC, datetime
from typing import Any

from .control import ALLOWED_UNITS
from .db import Database
from .inspector import usage_accounts

logger = logging.getLogger(__name__)

CATEGORIES: tuple[tuple[str, str], ...] = (
    ("opencode_reply", "Ответ в отслеживаемой сессии OpenCode"),
    ("service", "Падение или перезапуск сервиса и контейнера"),
    ("dispatcher", "Ошибка или сетевой обрыв Диспетчера"),
    ("agent_job", "Упавший запуск агента"),
    ("backup", "Пропущенный бэкап БД"),
    ("subscription", "Порог лимита подписки OpenCode Go"),
    ("jarvis", "Проблемы Джарвиса"),
)
CATEGORY_KEYS = {key for key, _label in CATEGORIES}
CATEGORY_LABELS = dict(CATEGORIES)
# Категория вызова не входит в настройки и ленту проблем: она доставляется в обход
# пользовательских фильтров и тихих часов.
CALL_CATEGORY = "call"
PUBLISH_CATEGORY_KEYS = CATEGORY_KEYS | {CALL_CATEGORY}
SEVERITY_KEYS = {"critical", "warning"}
# critical — остановка/восстановление сервиса или службы диспетчера;
# warning — остальные события: ошибки job, опроса и источников, бэкапы, лимиты.
CATEGORY_SEVERITIES = {
    "opencode_reply": "warning",
    "service": "critical",
    "dispatcher": "warning",
    "agent_job": "warning",
    "backup": "warning",
    "subscription": "warning",
    "jarvis": "warning",
    "call": "critical",
}

DEFAULT_QUIET_ENABLED = False
DEFAULT_QUIET_START = 23 * 60
DEFAULT_QUIET_END = 8 * 60
SUBSCRIPTION_THRESHOLD = 90
AGENT_SUCCESS_OUTCOMES = {"success", "ok", "succeeded"}
TIME_RE = re.compile(r"^([01]\d|2[0-3]):([0-5]\d)$")
EPHEMERAL_CONTAINER_RE = re.compile(r"^(?:testcontainers[-_]|ryuk(?:$|[-_]))", re.IGNORECASE)


def is_ephemeral_container_name(name: str) -> bool:
    """Кратковременные контейнеры тестов (Testcontainers/Ryuk) не попадают в наблюдение."""
    return bool(EPHEMERAL_CONTAINER_RE.match(name.strip()))


class NotificationError(Exception):
    def __init__(self, status_code: int, code: str, message: str) -> None:
        super().__init__(message)
        self.status_code = status_code
        self.code = code
        self.message = message


def parse_hhmm(value: str) -> int:
    match = TIME_RE.fullmatch(value.strip()) if isinstance(value, str) else None
    if match is None:
        raise NotificationError(400, "invalid_time", "Время должно быть в формате ЧЧ:ММ")
    return int(match.group(1)) * 60 + int(match.group(2))


def format_hhmm(minutes: int) -> str:
    return f"{minutes // 60:02d}:{minutes % 60:02d}"


def is_quiet_time(quiet: dict[str, Any], moment: datetime) -> bool:
    if not quiet.get("enabled"):
        return False
    start = int(quiet["start_minute"])
    end = int(quiet["end_minute"])
    current = moment.hour * 60 + moment.minute
    if start == end:
        return True
    if start < end:
        return start <= current < end
    # Ночной интервал через полночь: 23:00–08:00.
    return current >= start or current < end


def notification_message(item: dict[str, Any]) -> dict[str, Any]:
    return {
        "type": "notification",
        "id": item["id"],
        "category": item["category"],
        "kind": item["kind"],
        "severity": item.get("severity") or "warning",
        "title": item["title"],
        "body": item["body"],
        "data": item.get("data") or {},
        "created_at": item["created_at"],
    }


class DeviceConnection:
    def __init__(self, device_id: int, loop: asyncio.AbstractEventLoop) -> None:
        self.device_id = device_id
        self.loop = loop
        self.queue: asyncio.Queue[None] = asyncio.Queue()
        self.frames: deque[dict[str, Any]] = deque()

    def wake(self) -> None:
        with contextlib.suppress(RuntimeError):
            self.loop.call_soon_threadsafe(self.queue.put_nowait, None)


class DeviceHub:
    """Реестр активных WebSocket-подключений устройств."""

    def __init__(self) -> None:
        # Список хранит порядок регистрации: последнее подключение устройства — актуальное.
        self._connections: dict[int, list[DeviceConnection]] = {}
        self._delivery_locks: dict[int, asyncio.Lock] = {}
        self._lock = threading.Lock()

    def register(self, connection: DeviceConnection) -> None:
        with self._lock:
            self._connections.setdefault(connection.device_id, []).append(connection)

    def is_current(self, connection: DeviceConnection) -> bool:
        with self._lock:
            items = self._connections.get(connection.device_id)
            return bool(items) and items[-1] is connection

    def delivery_lock(self, device_id: int) -> asyncio.Lock:
        # Доставка pending-событий на устройство идёт строго по одному циклу,
        # чтобы несколько WS-подключений не отправили одно событие дважды.
        with self._lock:
            lock = self._delivery_locks.get(device_id)
            if lock is None:
                lock = asyncio.Lock()
                self._delivery_locks[device_id] = lock
            return lock

    def unregister(self, connection: DeviceConnection) -> None:
        next_connection: DeviceConnection | None = None
        with self._lock:
            items = self._connections.get(connection.device_id)
            if not items:
                return
            was_current = items[-1] is connection
            try:
                items.remove(connection)
            except ValueError:
                return
            if not items:
                self._connections.pop(connection.device_id, None)
                self._delivery_locks.pop(connection.device_id, None)
            elif was_current:
                # Актуальным снова стало предыдущее подключение — будим его,
                # чтобы оно сразу забрало pending-события, не дожидаясь публикации.
                next_connection = items[-1]
        if next_connection is not None:
            next_connection.wake()

    def wake_device(self, device_id: int) -> None:
        # Будим только актуальное (последнее) подключение устройства: «зомби»-сокет
        # не должен первым взять блокировку и отправить событие в мёртвый буфер.
        with self._lock:
            items = self._connections.get(device_id)
            connection = items[-1] if items else None
        if connection is not None:
            connection.wake()

    def connected_device_ids(self) -> set[int]:
        with self._lock:
            return {device_id for device_id, items in self._connections.items() if items}

    def send_to_devices(self, device_ids: Collection[int], message: dict[str, Any]) -> None:
        """Кладёт кадр в очередь каждого активного подключения устройств и будит их.

        У Android-приложения на одном устройстве бывает два WS (сервис уведомлений и
        дашборд), поэтому адресный кадр вроде call_state нужен всем подключениям.
        """
        targets: list[DeviceConnection] = []
        with self._lock:
            for device_id in device_ids:
                items = self._connections.get(int(device_id))
                if items:
                    for connection in items:
                        connection.frames.append(message)
                        targets.append(connection)
        for connection in targets:
            connection.wake()

    def take_frames(self, connection: DeviceConnection) -> list[dict[str, Any]]:
        with self._lock:
            if not connection.frames:
                return []
            frames = list(connection.frames)
            connection.frames.clear()
            return frames


def _iso_at_or_before(left: str, right: str) -> bool:
    try:
        return datetime.fromisoformat(left.replace("Z", "+00:00")) <= datetime.fromisoformat(
            right.replace("Z", "+00:00")
        )
    except ValueError:
        return left <= right


class NotificationService:
    def __init__(
        self,
        db: Database,
        *,
        clock: Callable[[], datetime] | None = None,
    ) -> None:
        self.db = db
        self._clock = clock or (lambda: datetime.now().astimezone())
        self._wake: Callable[[int], None] | None = None
        self._state: dict[str, Any] | None = None
        self._state_lock = threading.Lock()

    def set_wake(self, wake: Callable[[int], None]) -> None:
        self._wake = wake

    def _now(self) -> datetime:
        moment = self._clock()
        if moment.tzinfo is None:
            return moment.replace(tzinfo=UTC)
        return moment

    @staticmethod
    def _now_iso(moment: datetime) -> str:
        return moment.astimezone(UTC).isoformat(timespec="seconds")

    @staticmethod
    def _category_prefs(conn: Any, user_id: int) -> dict[tuple[int, str], bool]:
        rows = conn.execute(
            "SELECT device_id, category, enabled FROM notification_preferences WHERE user_id = ?",
            (user_id,),
        ).fetchall()
        return {(int(row["device_id"]), row["category"]): bool(row["enabled"]) for row in rows}

    @staticmethod
    def _resolve_category(
        prefs: dict[tuple[int, str], bool],
        device_id: int,
        category: str,
    ) -> tuple[bool, str]:
        if (device_id, category) in prefs:
            return prefs[(device_id, category)], "device"
        if (0, category) in prefs:
            return prefs[(0, category)], "user"
        return True, "default"

    @staticmethod
    def _quiet_prefs(conn: Any, user_id: int) -> dict[int, dict[str, Any]]:
        rows = conn.execute(
            "SELECT device_id, enabled, start_minute, end_minute FROM notification_quiet_hours "
            "WHERE user_id = ?",
            (user_id,),
        ).fetchall()
        return {
            int(row["device_id"]): {
                "enabled": bool(row["enabled"]),
                "start_minute": int(row["start_minute"]),
                "end_minute": int(row["end_minute"]),
            }
            for row in rows
        }

    @staticmethod
    def _resolve_quiet(quiet_prefs: dict[int, dict[str, Any]], device_id: int) -> tuple[dict[str, Any], str]:
        if device_id in quiet_prefs:
            return quiet_prefs[device_id], "device"
        if 0 in quiet_prefs:
            return quiet_prefs[0], "user"
        return (
            {
                "enabled": DEFAULT_QUIET_ENABLED,
                "start_minute": DEFAULT_QUIET_START,
                "end_minute": DEFAULT_QUIET_END,
            },
            "default",
        )

    def get_settings(self, user_id: int, device_id: int) -> dict[str, Any]:
        with self.db.connect() as conn:
            category_prefs = self._category_prefs(conn, user_id)
            quiet_prefs = self._quiet_prefs(conn, user_id)
        categories: dict[str, bool] = {}
        items: list[dict[str, Any]] = []
        for key, label in CATEGORIES:
            enabled, source = self._resolve_category(category_prefs, device_id, key)
            categories[key] = enabled
            items.append({"key": key, "label": label, "enabled": enabled, "source": source})
        quiet, quiet_source = self._resolve_quiet(quiet_prefs, device_id)
        return {
            "device_id": device_id,
            "categories": categories,
            "items": items,
            "quiet_hours": {
                "enabled": quiet["enabled"],
                "start": format_hhmm(quiet["start_minute"]),
                "end": format_hhmm(quiet["end_minute"]),
                "source": quiet_source,
            },
            "defaults": {
                "categories_enabled": True,
                "quiet_hours": {
                    "enabled": DEFAULT_QUIET_ENABLED,
                    "start": format_hhmm(DEFAULT_QUIET_START),
                    "end": format_hhmm(DEFAULT_QUIET_END),
                },
            },
        }

    def update_settings(
        self,
        user_id: int,
        device_id: int,
        *,
        scope: str = "user",
        categories: dict[str, bool] | None = None,
        quiet_hours: dict[str, Any] | None = None,
    ) -> dict[str, Any]:
        if scope not in {"user", "device"}:
            raise NotificationError(400, "invalid_scope", "Область настроек должна быть user или device")
        target_device = 0 if scope == "user" else device_id
        if categories is not None:
            for key in categories:
                if key not in CATEGORY_KEYS:
                    raise NotificationError(400, "invalid_category", "Неизвестная категория уведомлений")
        parsed_quiet: tuple[bool, int, int] | None = None
        if quiet_hours is not None:
            enabled = quiet_hours.get("enabled")
            if not isinstance(enabled, bool):
                raise NotificationError(400, "invalid_quiet_hours", "Поле enabled должно быть true или false")
            start = parse_hhmm(str(quiet_hours.get("start", "")))
            end = parse_hhmm(str(quiet_hours.get("end", "")))
            if start == end:
                raise NotificationError(
                    400,
                    "invalid_quiet_hours",
                    "Начало и конец тихих часов не должны совпадать",
                )
            parsed_quiet = (enabled, start, end)
        updated_at = self._now_iso(self._now())
        with self.db.connect() as conn:
            if categories is not None:
                for key, enabled in categories.items():
                    conn.execute(
                        "INSERT INTO notification_preferences("
                        "user_id, device_id, category, enabled, updated_at"
                        ") VALUES (?, ?, ?, ?, ?) "
                        "ON CONFLICT(user_id, device_id, category) DO UPDATE SET "
                        "enabled = excluded.enabled, updated_at = excluded.updated_at",
                        (user_id, target_device, key, int(bool(enabled)), updated_at),
                    )
            if parsed_quiet is not None:
                enabled, start, end = parsed_quiet
                conn.execute(
                    "INSERT INTO notification_quiet_hours(user_id, device_id, enabled, start_minute, "
                    "end_minute, updated_at) VALUES (?, ?, ?, ?, ?, ?) "
                    "ON CONFLICT(user_id, device_id) DO UPDATE SET "
                    "enabled = excluded.enabled, start_minute = excluded.start_minute, "
                    "end_minute = excluded.end_minute, updated_at = excluded.updated_at",
                    (user_id, target_device, int(enabled), start, end, updated_at),
                )
        return self.get_settings(user_id, device_id)

    def publish(
        self,
        *,
        category: str,
        title: str,
        body: str,
        dedup_key: str,
        user_id: int | None = None,
        kind: str = "alert",
        severity: str | None = None,
        data: dict[str, Any] | None = None,
        device_ids: Collection[int] | None = None,
    ) -> list[dict[str, Any]]:
        if category not in PUBLISH_CATEGORY_KEYS:
            raise ValueError("Неизвестная категория уведомлений")
        if kind not in {"alert", "recovery"}:
            raise ValueError("Недопустимый тип уведомления")
        if severity is None:
            severity = CATEGORY_SEVERITIES[category]
        if severity not in SEVERITY_KEYS:
            raise ValueError("Недопустимый уровень уведомления")
        allowed_devices = {int(item) for item in device_ids} if device_ids is not None else None
        if allowed_devices is not None and not allowed_devices:
            return []
        moment = self._now()
        created_at = self._now_iso(moment)
        encoded_data = json.dumps(data or {}, ensure_ascii=False, sort_keys=True)
        created: list[dict[str, Any]] = []
        wake_devices: set[int] = set()
        with self.db.connect() as conn:
            if user_id is None:
                users = conn.execute("SELECT id FROM users ORDER BY id").fetchall()
            else:
                row = conn.execute("SELECT id FROM users WHERE id = ?", (user_id,)).fetchone()
                users = [row] if row is not None else []
            for user_row in users:
                uid = int(user_row["id"])
                cursor = conn.execute(
                    "INSERT OR IGNORE INTO notification_events("
                    "user_id, category, kind, severity, dedup_key, title, body, data, created_at"
                    ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    (
                        uid,
                        category,
                        kind,
                        severity,
                        dedup_key,
                        title,
                        body,
                        encoded_data,
                        created_at,
                    ),
                )
                if cursor.rowcount == 0:
                    continue
                event_id = int(cursor.lastrowid)
                conn.execute(
                    "DELETE FROM notification_events WHERE user_id=? AND id <= "
                    "(SELECT id FROM notification_events WHERE user_id=? "
                    "ORDER BY id DESC LIMIT 1 OFFSET 5000)",
                    (uid, uid),
                )
                category_prefs = self._category_prefs(conn, uid)
                quiet_prefs = self._quiet_prefs(conn, uid)
                devices = conn.execute(
                    "SELECT id FROM devices WHERE user_id = ? AND revoked_at IS NULL ORDER BY id",
                    (uid,),
                ).fetchall()
                if allowed_devices is not None:
                    devices = [row for row in devices if int(row["id"]) in allowed_devices]
                for device_row in devices:
                    did = int(device_row["id"])
                    if category == CALL_CATEGORY:
                        # Вызов запускает человек: категории и тихие часы его не подавляют.
                        status, reason = "pending", None
                        wake_devices.add(did)
                    else:
                        enabled, _source = self._resolve_category(category_prefs, did, category)
                        if not enabled:
                            status, reason = "suppressed", "category_disabled"
                        else:
                            quiet, _quiet_source = self._resolve_quiet(quiet_prefs, did)
                            if is_quiet_time(quiet, moment):
                                status, reason = "suppressed", "quiet_hours"
                            else:
                                status, reason = "pending", None
                                wake_devices.add(did)
                    conn.execute(
                        "INSERT INTO notification_deliveries("
                        "event_id, device_id, status, reason, updated_at"
                        ") VALUES (?, ?, ?, ?, ?)",
                        (event_id, did, status, reason, created_at),
                    )
                    created.append(
                        {
                            "event_id": event_id,
                            "user_id": uid,
                            "device_id": did,
                            "category": category,
                            "kind": kind,
                            "severity": severity,
                            "title": title,
                            "body": body,
                            "data": data or {},
                            "created_at": created_at,
                            "status": status,
                            "reason": reason,
                        }
                    )
        if self._wake is not None:
            for did in wake_devices:
                with contextlib.suppress(Exception):
                    self._wake(did)
        return created

    def mark_delivered(self, event_id: int, device_id: int) -> None:
        with self.db.connect() as conn:
            conn.execute(
                "UPDATE notification_deliveries SET status = 'delivered', reason = NULL, updated_at = ? "
                "WHERE event_id = ? AND device_id = ? AND status = 'pending'",
                (self._now_iso(self._now()), event_id, device_id),
            )

    def pending_deliveries(
        self,
        device_id: int,
        last_event_id: int | None = None,
    ) -> list[dict[str, Any]]:
        with self.db.connect() as conn:
            device = conn.execute(
                "SELECT user_id FROM devices WHERE id = ? AND revoked_at IS NULL",
                (device_id,),
            ).fetchone()
            if device is None:
                return []
            uid = int(device["user_id"])
            category_prefs = self._category_prefs(conn, uid)
            quiet_prefs = self._quiet_prefs(conn, uid)
            moment = self._now()
            updated_at = self._now_iso(moment)
            if last_event_id is not None:
                # Клиент уже подтвердил получение всех событий до last_event_id.
                conn.execute(
                    "UPDATE notification_deliveries SET status = 'delivered', reason = NULL, updated_at = ? "
                    "WHERE device_id = ? AND status = 'pending' AND event_id <= ?",
                    (updated_at, device_id, last_event_id),
                )
            query = (
                "SELECT e.id, e.category, e.kind, e.severity, e.title, e.body, e.data, e.created_at "
                "FROM notification_events e "
                "JOIN notification_deliveries d ON d.event_id = e.id "
                "WHERE d.device_id = ? AND d.status = 'pending'"
            )
            params: list[Any] = [device_id]
            if last_event_id is not None:
                query += " AND e.id > ?"
                params.append(last_event_id)
            query += " ORDER BY e.id"
            rows = conn.execute(query, params).fetchall()
            result: list[dict[str, Any]] = []
            for row in rows:
                event_id = int(row["id"])
                try:
                    payload = json.loads(row["data"] or "{}")
                except ValueError:
                    payload = {}
                if not isinstance(payload, dict):
                    payload = {}
                if row["category"] == CALL_CATEGORY:
                    # Просроченный или уже завершённый вызов не звенит после reconnect.
                    call_id = payload.get("call_id")
                    call_row = (
                        conn.execute(
                            "SELECT status, expires_at FROM calls WHERE id = ?", (call_id,)
                        ).fetchone()
                        if isinstance(call_id, int) and not isinstance(call_id, bool)
                        else None
                    )
                    if (
                        call_row is None
                        or call_row["status"] != "ringing"
                        or _iso_at_or_before(str(call_row["expires_at"]), updated_at)
                    ):
                        conn.execute(
                            "UPDATE notification_deliveries SET status = 'suppressed', "
                            "reason = ?, updated_at = ? "
                            "WHERE event_id = ? AND device_id = ? AND status = 'pending'",
                            ("call_ended", updated_at, event_id, device_id),
                        )
                        continue
                else:
                    enabled, _source = self._resolve_category(category_prefs, device_id, row["category"])
                    if not enabled:
                        conn.execute(
                            "UPDATE notification_deliveries SET status = 'suppressed', "
                            "reason = ?, updated_at = ? "
                            "WHERE event_id = ? AND device_id = ? AND status = 'pending'",
                            ("category_disabled", updated_at, event_id, device_id),
                        )
                        continue
                    quiet, _quiet_source = self._resolve_quiet(quiet_prefs, device_id)
                    if is_quiet_time(quiet, moment):
                        conn.execute(
                            "UPDATE notification_deliveries SET status = 'suppressed', "
                            "reason = ?, updated_at = ? "
                            "WHERE event_id = ? AND device_id = ? AND status = 'pending'",
                            ("quiet_hours", updated_at, event_id, device_id),
                        )
                        continue
                result.append(
                    {
                        "id": event_id,
                        "category": row["category"],
                        "kind": row["kind"],
                        "severity": row["severity"],
                        "title": row["title"],
                        "body": row["body"],
                        "data": payload,
                        "created_at": row["created_at"],
                    }
                )
        return result

    def history(self, device_id: int, limit: int = 50) -> list[dict[str, Any]]:
        with self.db.connect() as conn:
            rows = conn.execute(
                "SELECT e.id, e.category, e.kind, e.severity, e.title, e.body, e.data, e.created_at, "
                "d.status, d.reason "
                "FROM notification_events e "
                "JOIN notification_deliveries d ON d.event_id = e.id "
                "WHERE d.device_id = ? ORDER BY e.id DESC LIMIT ?",
                (device_id, limit),
            ).fetchall()
        items: list[dict[str, Any]] = []
        for row in rows:
            try:
                payload = json.loads(row["data"] or "{}")
            except ValueError:
                payload = {}
            items.append(
                {
                    "id": row["id"],
                    "category": row["category"],
                    "kind": row["kind"],
                    "severity": row["severity"],
                    "title": row["title"],
                    "body": row["body"],
                    "data": payload if isinstance(payload, dict) else {},
                    "created_at": row["created_at"],
                    "status": row["status"],
                    "reason": row["reason"],
                    "delivered": row["status"] == "delivered",
                }
            )
        return items

    def last_delivered_event_id(self, device_id: int) -> int | None:
        with self.db.connect() as conn:
            row = conn.execute(
                "SELECT MAX(event_id) AS last_id FROM notification_deliveries "
                "WHERE device_id = ? AND status = 'delivered'",
                (device_id,),
            ).fetchone()
        if row is None or row["last_id"] is None:
            return None
        return int(row["last_id"])

    # --- Наблюдатели: сравнение снимков дашборда ---

    @staticmethod
    def _error_text(value: Any) -> str:
        if isinstance(value, dict):
            text = value.get("text")
            return str(text) if text else ""
        return str(value) if value else ""

    @staticmethod
    def _extract(snapshot: dict[str, Any]) -> dict[str, Any]:
        sections = snapshot.get("sections") if isinstance(snapshot.get("sections"), dict) else {}
        services: dict[str, Any] | None = None
        raw_services = snapshot.get("services")
        if (
            isinstance(raw_services, dict)
            and not raw_services.get("error")
            and isinstance(raw_services.get("items"), list)
        ):
            services = {}
            for item in raw_services["items"]:
                if not isinstance(item, dict):
                    continue
                unit = item.get("unit")
                if unit not in ALLOWED_UNITS:
                    continue
                ok = bool(item.get("active")) and not item.get("error")
                detail = item.get("error") or f"состояние: {item.get('state') or 'неизвестно'}"
                services[unit] = {
                    "ok": ok,
                    "label": item.get("label") or ALLOWED_UNITS[unit],
                    "detail": str(detail),
                }
        docker: dict[str, Any] | None = None
        raw_docker = snapshot.get("docker")
        if isinstance(raw_docker, dict) and not raw_docker.get("error"):
            containers = raw_docker.get("containers")
            if isinstance(containers, list):
                docker = {}
                for item in containers:
                    if not isinstance(item, dict) or not item.get("name"):
                        continue
                    name = str(item["name"])
                    if is_ephemeral_container_name(name):
                        continue
                    state = str(item.get("state") or "unknown")
                    health = item.get("health")
                    ok = state == "running" and health != "unhealthy"
                    detail = state if health in (None, "") else f"{state}, health: {health}"
                    docker[name] = {"ok": ok, "detail": detail}
        dispatcher: dict[str, Any] | None = None
        section = sections.get("dispatcher") if isinstance(sections, dict) else None
        if isinstance(section, dict):
            service_state = section.get("service_state")
            service_ok = section.get("error") is None if service_state is None else service_state == "active"
            last_job = section.get("last_job") if isinstance(section.get("last_job"), dict) else None
            dispatcher = {
                "service_ok": service_ok,
                "error_count": int(section.get("error_count") or 0),
                "network_error_count": int(section.get("network_error_count") or 0),
                "consecutive_poll_failures": int(section.get("consecutive_poll_failures") or 0),
                "last_error": NotificationService._error_text(section.get("last_error")),
                "last_network_error": NotificationService._error_text(section.get("last_network_error")),
                "section_error": str(section.get("error") or ""),
                "last_job": last_job,
            }
        backup: dict[str, Any] | None = None
        backup_items: list[tuple[str, bool, str]] = []
        raw_backups = snapshot.get("backups")
        if isinstance(raw_backups, dict) and raw_backups:
            for key, label in (
                ("postgresql", "PostgreSQL"),
                ("youtrack", "YouTrack"),
                ("whisperrig", "WhisperRig"),
                ("magic_context", "Magic Context"),
            ):
                item = raw_backups.get(key)
                if not isinstance(item, dict) or not ("status" in item or "error" in item):
                    continue
                status = item.get("status")
                ok = status == "ok" and not item.get("error")
                detail = item.get("error") or item.get("detail") or status or "нет данных"
                backup_items.append((label, ok, str(detail)))
        if not backup_items:
            raw_backup = snapshot.get("backup")
            if isinstance(raw_backup, dict) and ("status" in raw_backup or "error" in raw_backup):
                status = raw_backup.get("status")
                ok = status == "ok" and not raw_backup.get("error")
                detail = raw_backup.get("error") or raw_backup.get("detail") or status or "нет данных"
                backup_items.append(("PostgreSQL", ok, str(detail)))
        if backup_items:
            bad = [(label, detail) for label, ok, detail in backup_items if not ok]
            if bad:
                backup = {
                    "ok": False,
                    "detail": "; ".join(f"{label}: {detail}" for label, detail in bad),
                }
            else:
                backup = {"ok": True, "detail": "все бэкапы свежие"}
        usage: dict[str, Any] = {}
        raw_usage = snapshot.get("opencode_go")
        accounts = usage_accounts(raw_usage) if isinstance(raw_usage, dict) else []
        multiple_accounts = len(accounts) > 1
        for index, account in enumerate(accounts):
            account_label = account.get("label") or account.get("id")
            account_id = account.get("id") or account_label or index + 1
            meters = account.get("meters")
            if not isinstance(meters, list):
                continue
            for meter in meters:
                if not isinstance(meter, dict):
                    continue
                meter_key = meter.get("key") or meter.get("label")
                used = meter.get("used_percent")
                if not meter_key or isinstance(used, bool) or not isinstance(used, (int, float)):
                    continue
                if meter.get("exhausted") or used >= 100:
                    level = 2
                elif used >= SUBSCRIPTION_THRESHOLD:
                    level = 1
                else:
                    level = 0
                key = f"{account_id}:{meter_key}" if multiple_accounts else str(meter_key)
                item: dict[str, Any] = {
                    "level": level,
                    "label": str(meter.get("label") or meter_key),
                    "used_percent": used,
                }
                if multiple_accounts and account_label:
                    item["account"] = str(account_label)
                usage[str(key)] = item
        jarvis: dict[str, Any] | None = None
        jarvis_section = sections.get("jarvis") if isinstance(sections, dict) else None
        if isinstance(jarvis_section, dict):
            jarvis_service = services.get("jarvis-voice") if services is not None else None
            # При упавшем jarvis-voice состояние раздела недостоверно: падение уже
            # отслеживает категория service, а оценку перехода jarvis пропускаем,
            # иначе подъём сервиса даёт ложное «Джарвис восстановлен».
            if jarvis_service is None or jarvis_service["ok"]:
                ok = jarvis_section.get("status") != "error" and not jarvis_section.get("error")
                detail = jarvis_section.get("error") or jarvis_section.get("summary") or "работает"
                jarvis = {"ok": ok, "detail": str(detail)}
        return {
            "services": services,
            "docker": docker,
            "dispatcher": dispatcher,
            "backup": backup,
            "usage": usage,
            "jarvis": jarvis,
        }

    @staticmethod
    def _fresh_state(current: dict[str, Any]) -> dict[str, Any]:
        services = None
        if current["services"] is not None:
            services = {unit: dict(data) for unit, data in current["services"].items()}
        docker = None
        if current["docker"] is not None:
            docker = {
                name: {**dict(data), "confirmed": True, "seen": 2} for name, data in current["docker"].items()
            }
        dispatcher = None
        if current["dispatcher"] is not None:
            dispatcher = {
                **current["dispatcher"],
                "last_job_key": NotificationService._job_key(current["dispatcher"]["last_job"]),
                "failed_pending": False,
            }
        backup = None
        if current["backup"] is not None:
            backup = dict(current["backup"])
        usage = {key: dict(data) for key, data in current["usage"].items()}
        jarvis = None
        if current["jarvis"] is not None:
            jarvis = dict(current["jarvis"])
        return {
            "services": services,
            "docker": docker,
            "dispatcher": dispatcher,
            "backup": backup,
            "usage": usage,
            "jarvis": jarvis,
        }

    @staticmethod
    def _transition_key(base: str) -> str:
        # Уникальный id перехода: ключ дедупликации не должен совпасть
        # с событием прошлого инцидента после перезапуска сервиса.
        return f"{base}:{uuid.uuid4().hex}"

    def evaluate_snapshot(self, snapshot: dict[str, Any]) -> list[dict[str, Any]]:
        if not isinstance(snapshot, dict):
            return []
        current = self._extract(snapshot)
        with self._state_lock:
            if self._state is None:
                self._state = self._fresh_state(current)
                return []
            state = self._state
            specs: list[dict[str, Any]] = []

            def add_spec(
                *,
                category: str,
                title: str,
                body: str,
                dedup_key: str,
                kind: str,
                data: dict[str, Any],
                severity: str | None = None,
            ) -> None:
                specs.append(
                    {
                        "category": category,
                        "title": title,
                        "body": body,
                        "dedup_key": dedup_key,
                        "kind": kind,
                        "severity": severity,
                        "data": data,
                    }
                )

            if current["services"] is not None:
                if state["services"] is None:
                    state["services"] = self._fresh_state(current)["services"]
                else:
                    prev_services = state["services"]
                    for unit, cur in current["services"].items():
                        old = prev_services.get(unit)
                        if old is None:
                            prev_services[unit] = dict(cur)
                            continue
                        if old["ok"] and not cur["ok"]:
                            old["ok"] = False
                            old["detail"] = cur["detail"]
                            add_spec(
                                category="service",
                                title="Сервис недоступен",
                                body=f"{cur['label']} ({unit}): {cur['detail']}",
                                dedup_key=self._transition_key(f"service:{unit}:down"),
                                kind="alert",
                                data={"section": "server", "unit": unit, "state": cur["detail"]},
                            )
                        elif not old["ok"] and cur["ok"]:
                            old["ok"] = True
                            old["detail"] = cur["detail"]
                            add_spec(
                                category="service",
                                title="Сервис восстановлен",
                                body=f"{cur['label']} ({unit}) снова активен",
                                dedup_key=self._transition_key(f"service:{unit}:recovery"),
                                kind="recovery",
                                data={"section": "server", "unit": unit},
                            )
                        else:
                            old["label"] = cur["label"]
                            old["detail"] = cur["detail"]

            if current["docker"] is not None:
                if state["docker"] is None:
                    state["docker"] = self._fresh_state(current)["docker"]
                else:
                    prev_docker = state["docker"]
                    cur_docker = dict(current["docker"])
                    for name in list(prev_docker):
                        if name in cur_docker:
                            continue
                        old = prev_docker[name]
                        if not old.get("confirmed", True):
                            # Контейнер видели меньше двух снимков — пропал без алерта.
                            prev_docker.pop(name, None)
                            continue
                        cur_docker[name] = {"ok": False, "detail": "контейнер не найден"}
                    for name, cur in cur_docker.items():
                        old = prev_docker.get(name)
                        if old is None:
                            # Новый контейнер: алерт возможен только после подтверждения
                            # двумя последовательными рабочими снимками.
                            prev_docker[name] = {**cur, "confirmed": False, "seen": 1}
                            continue
                        if not old.get("confirmed", True):
                            was_ok = bool(old.get("ok"))
                            old["seen"] = int(old.get("seen") or 1) + 1
                            old["detail"] = cur["detail"]
                            old["ok"] = bool(cur["ok"])
                            if old["seen"] >= 2 and was_ok and cur["ok"]:
                                old["confirmed"] = True
                            continue
                        if old["ok"] and not cur["ok"]:
                            old["ok"] = False
                            old["detail"] = cur["detail"]
                            add_spec(
                                category="service",
                                title="Контейнер остановлен",
                                body=f"Контейнер {name}: {cur['detail']}",
                                dedup_key=self._transition_key(f"container:{name}:down"),
                                kind="alert",
                                data={"section": "docker", "container": name, "state": cur["detail"]},
                            )
                        elif not old["ok"] and cur["ok"]:
                            old["ok"] = True
                            old["detail"] = cur["detail"]
                            add_spec(
                                category="service",
                                title="Контейнер восстановлен",
                                body=f"Контейнер {name} снова работает",
                                dedup_key=self._transition_key(f"container:{name}:recovery"),
                                kind="recovery",
                                data={"section": "docker", "container": name},
                            )
                        else:
                            old["detail"] = cur["detail"]

            if current["dispatcher"] is not None:
                if state["dispatcher"] is None:
                    state["dispatcher"] = self._fresh_state(current)["dispatcher"]
                else:
                    old = state["dispatcher"]
                    cur = current["dispatcher"]
                    if old["service_ok"] and not cur["service_ok"]:
                        old["service_ok"] = False
                        add_spec(
                            category="dispatcher",
                            title="Диспетчер недоступен",
                            body="Сервис youtrack-dispatcher не активен",
                            dedup_key=self._transition_key("dispatcher:service:down"),
                            kind="alert",
                            severity="critical",
                            data={"section": "dispatcher"},
                        )
                    elif not old["service_ok"] and cur["service_ok"]:
                        old["service_ok"] = True
                        add_spec(
                            category="dispatcher",
                            title="Диспетчер восстановлен",
                            body="Сервис youtrack-dispatcher снова активен",
                            dedup_key=self._transition_key("dispatcher:service:recovery"),
                            kind="recovery",
                            severity="critical",
                            data={"section": "dispatcher"},
                        )
                    if cur["service_ok"] and cur["section_error"] != old["section_error"]:
                        if cur["section_error"]:
                            add_spec(
                                category="dispatcher",
                                title="Ошибка диспетчера",
                                body=cur["section_error"],
                                dedup_key=self._transition_key("dispatcher:source:alert"),
                                kind="alert",
                                data={"section": "dispatcher"},
                            )
                        elif old["section_error"]:
                            add_spec(
                                category="dispatcher",
                                title="Ошибка диспетчера устранена",
                                body="Источники статуса диспетчера снова доступны",
                                dedup_key=self._transition_key("dispatcher:source:recovery"),
                                kind="recovery",
                                data={"section": "dispatcher"},
                            )
                        old["section_error"] = cur["section_error"]
                    if cur["error_count"] > old["error_count"]:
                        body = cur["last_error"] or f"Ошибок: {cur['error_count']}"
                        add_spec(
                            category="dispatcher",
                            title="Ошибка диспетчера",
                            body=body,
                            dedup_key=self._transition_key(f"dispatcher:error:{cur['error_count']}"),
                            kind="alert",
                            data={"section": "dispatcher", "error_count": cur["error_count"]},
                        )
                    # Счётчики и тексты ошибок запоминаем и при уменьшении/сбросе,
                    # иначе новые сбои с меньшим номером не уведомят.
                    old["error_count"] = cur["error_count"]
                    old["last_error"] = cur["last_error"]
                    if cur["network_error_count"] > old["network_error_count"]:
                        body = cur["last_network_error"] or f"Сетевых сбоев: {cur['network_error_count']}"
                        add_spec(
                            category="dispatcher",
                            title="Сетевой обрыв диспетчера",
                            body=body,
                            dedup_key=self._transition_key(
                                f"dispatcher:network:{cur['network_error_count']}"
                            ),
                            kind="alert",
                            data={
                                "section": "dispatcher",
                                "network_error_count": cur["network_error_count"],
                            },
                        )
                    old["network_error_count"] = cur["network_error_count"]
                    old["last_network_error"] = cur["last_network_error"]
                    if cur["consecutive_poll_failures"] > 0 and old["consecutive_poll_failures"] == 0:
                        old["consecutive_poll_failures"] = cur["consecutive_poll_failures"]
                        body = (
                            cur["last_network_error"]
                            or cur["last_error"]
                            or f"Неудачных опросов подряд: {cur['consecutive_poll_failures']}"
                        )
                        add_spec(
                            category="dispatcher",
                            title="Сбои опроса диспетчера",
                            body=body,
                            dedup_key=self._transition_key("dispatcher:poll:down"),
                            kind="alert",
                            data={"section": "dispatcher"},
                        )
                    elif cur["consecutive_poll_failures"] == 0 and old["consecutive_poll_failures"] > 0:
                        old["consecutive_poll_failures"] = 0
                        add_spec(
                            category="dispatcher",
                            title="Связь диспетчера восстановлена",
                            body="YouTrack снова опрашивается без ошибок",
                            dedup_key=self._transition_key("dispatcher:poll:recovery"),
                            kind="recovery",
                            data={"section": "dispatcher"},
                        )
                    else:
                        old["consecutive_poll_failures"] = cur["consecutive_poll_failures"]
                    job = cur["last_job"]
                    job_key = self._job_key(job)
                    if job_key is not None and job_key != old["last_job_key"]:
                        old["last_job_key"] = job_key
                        outcome = str((job or {}).get("outcome") or "").strip().lower()
                        issue = (job or {}).get("issue") or "—"
                        role = (job or {}).get("role") or "—"
                        finished_at = (job or {}).get("finished_at")
                        if outcome and outcome not in AGENT_SUCCESS_OUTCOMES:
                            old["failed_pending"] = True
                            add_spec(
                                category="agent_job",
                                title="Запуск агента завершился с ошибкой",
                                body=f"{issue} ({role}): {outcome}",
                                dedup_key=self._transition_key(
                                    f"agent_job:{issue}:{role}:{finished_at}:{outcome}"
                                ),
                                kind="alert",
                                data={"section": "dispatcher", "issue": issue, "role": role},
                            )
                        elif outcome and outcome in AGENT_SUCCESS_OUTCOMES and old["failed_pending"]:
                            old["failed_pending"] = False
                            add_spec(
                                category="agent_job",
                                title="Следующий запуск агента успешен",
                                body=f"{issue} ({role}): {outcome}",
                                dedup_key=self._transition_key("agent_job:recovery"),
                                kind="recovery",
                                data={"section": "dispatcher", "issue": issue, "role": role},
                            )

            if current["backup"] is not None:
                if state["backup"] is None:
                    state["backup"] = self._fresh_state(current)["backup"]
                else:
                    old = state["backup"]
                    cur = current["backup"]
                    if old["ok"] and not cur["ok"]:
                        old["ok"] = False
                        old["detail"] = cur["detail"]
                        add_spec(
                            category="backup",
                            title="Пропущенный бэкап БД",
                            body=f"Бэкап: {cur['detail']}",
                            dedup_key=self._transition_key("backup:down"),
                            kind="alert",
                            data={"section": "server", "detail": cur["detail"]},
                        )
                    elif not old["ok"] and cur["ok"]:
                        old["ok"] = True
                        old["detail"] = cur["detail"]
                        add_spec(
                            category="backup",
                            title="Бэкап БД восстановлен",
                            body=f"Свежие бэкапы на месте: {cur['detail']}",
                            dedup_key=self._transition_key("backup:recovery"),
                            kind="recovery",
                            data={"section": "server"},
                        )
                    else:
                        old["detail"] = cur["detail"]

            for key, cur in current["usage"].items():
                old = state["usage"].get(key)
                if old is None:
                    state["usage"][key] = dict(cur)
                    continue
                if cur["level"] > old["level"]:
                    old["level"] = cur["level"]
                    old["label"] = cur["label"]
                    old["used_percent"] = cur["used_percent"]
                    account = cur.get("account")
                    if isinstance(account, str) and account:
                        old["account"] = account
                    exhausted = cur["level"] >= 2
                    if isinstance(account, str) and account:
                        title = (
                            f"Лимит подписки OpenCode Go ({account}) исчерпан"
                            if exhausted
                            else f"Порог лимита подписки OpenCode Go ({account})"
                        )
                    else:
                        title = (
                            "Лимит подписки OpenCode Go исчерпан"
                            if exhausted
                            else "Порог лимита подписки OpenCode Go"
                        )
                    alert_data: dict[str, Any] = {
                        "section": "server",
                        "meter": key,
                        "used_percent": cur["used_percent"],
                    }
                    if isinstance(account, str) and account:
                        alert_data["account"] = account
                    add_spec(
                        category="subscription",
                        title=title,
                        body=f"{cur['label']}: использовано {cur['used_percent']}%",
                        dedup_key=self._transition_key(f"subscription:{key}:{cur['level']}"),
                        kind="alert",
                        data=alert_data,
                    )
                elif cur["level"] < old["level"]:
                    previous = old["level"]
                    old["level"] = cur["level"]
                    old["label"] = cur["label"]
                    old["used_percent"] = cur["used_percent"]
                    account = cur.get("account")
                    if isinstance(account, str) and account:
                        old["account"] = account
                    if previous > 0 and cur["level"] == 0:
                        title = (
                            f"Лимит подписки OpenCode Go снизился ({account})"
                            if isinstance(account, str) and account
                            else "Лимит подписки OpenCode Go снизился"
                        )
                        recovery_data: dict[str, Any] = {"section": "server", "meter": key}
                        if isinstance(account, str) and account:
                            recovery_data["account"] = account
                        add_spec(
                            category="subscription",
                            title=title,
                            body=f"{cur['label']}: использовано {cur['used_percent']}%",
                            dedup_key=self._transition_key(f"subscription:{key}:recovery"),
                            kind="recovery",
                            data=recovery_data,
                        )
                else:
                    old["label"] = cur["label"]
                    old["used_percent"] = cur["used_percent"]
                    if cur.get("account"):
                        old["account"] = cur["account"]

            if current["jarvis"] is not None:
                if state["jarvis"] is None:
                    state["jarvis"] = self._fresh_state(current)["jarvis"]
                else:
                    old = state["jarvis"]
                    cur = current["jarvis"]
                    if old["ok"] and not cur["ok"]:
                        old["ok"] = False
                        old["detail"] = cur["detail"]
                        add_spec(
                            category="jarvis",
                            title="Проблема Джарвиса",
                            body=f"Джарвис: {cur['detail']}",
                            dedup_key=self._transition_key("jarvis:down"),
                            kind="alert",
                            data={"section": "jarvis"},
                        )
                    elif not old["ok"] and cur["ok"]:
                        old["ok"] = True
                        old["detail"] = cur["detail"]
                        add_spec(
                            category="jarvis",
                            title="Джарвис восстановлен",
                            body="Сервис jarvis-voice работает",
                            dedup_key=self._transition_key("jarvis:recovery"),
                            kind="recovery",
                            data={"section": "jarvis"},
                        )
                    else:
                        old["detail"] = cur["detail"]

        created: list[dict[str, Any]] = []
        for spec in specs:
            created.extend(self.publish(**spec))
        return created

    @staticmethod
    def _job_key(job: dict[str, Any] | None) -> tuple[Any, ...] | None:
        if not isinstance(job, dict):
            return None
        issue = job.get("issue")
        role = job.get("role")
        if not issue and not role:
            return None
        return (issue, role, job.get("finished_at"), job.get("outcome"))
