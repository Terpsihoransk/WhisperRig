"""Подписки «слежу за сессией» и наблюдатель потока событий OpenCode."""

from __future__ import annotations

import contextlib
import logging
import threading
from collections.abc import Callable
from datetime import UTC, datetime
from typing import Any

from .db import Database
from .notifications import NotificationService
from .opencode import RELAY_EVENT_TYPES, OpenCodeError

logger = logging.getLogger(__name__)

TERMINAL_EVENTS = {
    "session.execution.succeeded": (
        "Ответ в сессии OpenCode",
        "Ассистент завершил ответ в отслеживаемой сессии {session_id}.",
        "succeeded",
    ),
    "session.execution.failed": (
        "Ошибка ответа в сессии OpenCode",
        "Ответ в отслеживаемой сессии {session_id} завершился с ошибкой.",
        "failed",
    ),
    "session.execution.interrupted": (
        "Ответ в сессии OpenCode прерван",
        "Ответ в отслеживаемой сессии {session_id} прерван.",
        "interrupted",
    ),
}


class SessionWatcher:
    """Хранит подписки устройства и шлёт уведомления о завершении ответа."""

    def __init__(
        self,
        db: Database,
        notifications: NotificationService,
        *,
        client_factory: Callable[[str], Any],
        retry_seconds: float = 5.0,
        clock: Callable[[], datetime] | None = None,
    ) -> None:
        self.db = db
        self.notifications = notifications
        self.client_factory = client_factory
        self.retry_seconds = retry_seconds
        self._clock = clock or (lambda: datetime.now().astimezone())
        self._state_lock = threading.RLock()
        self._threads_lock = threading.Lock()
        self._threads: dict[int, threading.Thread] = {}
        self._stop = threading.Event()
        self._generation: dict[tuple[int, str], int] = {}

    def _now_iso(self) -> str:
        moment = self._clock()
        if moment.tzinfo is None:
            moment = moment.replace(tzinfo=UTC)
        return moment.astimezone(UTC).isoformat(timespec="seconds")

    # --- Подписки ---

    def subscribe(self, user_id: int, device_id: int, session_id: str) -> dict[str, Any]:
        created_at = self._now_iso()
        with self.db.connect() as conn:
            conn.execute(
                "INSERT OR IGNORE INTO session_subscriptions(user_id, device_id, session_id, created_at) "
                "VALUES (?, ?, ?, ?)",
                (user_id, device_id, session_id, created_at),
            )
            row = conn.execute(
                "SELECT session_id, created_at FROM session_subscriptions "
                "WHERE user_id = ? AND device_id = ? AND session_id = ?",
                (user_id, device_id, session_id),
            ).fetchone()
        return {
            "session_id": session_id,
            "created_at": row["created_at"] if row else created_at,
            "subscribed": True,
        }

    def unsubscribe(self, user_id: int, device_id: int, session_id: str) -> bool:
        with self.db.connect() as conn:
            cursor = conn.execute(
                "DELETE FROM session_subscriptions WHERE user_id = ? AND device_id = ? AND session_id = ?",
                (user_id, device_id, session_id),
            )
            return cursor.rowcount > 0

    def subscriptions_for_device(self, user_id: int, device_id: int) -> list[dict[str, Any]]:
        with self.db.connect() as conn:
            rows = conn.execute(
                "SELECT session_id, created_at FROM session_subscriptions "
                "WHERE user_id = ? AND device_id = ? ORDER BY session_id",
                (user_id, device_id),
            ).fetchall()
        return [
            {"session_id": row["session_id"], "created_at": row["created_at"], "subscribed": True}
            for row in rows
        ]

    def subscribed_session_ids(self, user_id: int, device_id: int) -> set[str]:
        with self.db.connect() as conn:
            rows = conn.execute(
                "SELECT session_id FROM session_subscriptions WHERE user_id = ? AND device_id = ?",
                (user_id, device_id),
            ).fetchall()
        return {str(row["session_id"]) for row in rows}

    def subscriber_device_ids(self, user_id: int, session_id: str) -> list[int]:
        with self.db.connect() as conn:
            rows = conn.execute(
                "SELECT DISTINCT s.device_id FROM session_subscriptions s "
                "JOIN devices d ON d.id = s.device_id AND d.revoked_at IS NULL "
                "WHERE s.user_id = ? AND s.session_id = ? ORDER BY s.device_id",
                (user_id, session_id),
            ).fetchall()
        return [int(row["device_id"]) for row in rows]

    # --- Обработка событий ---

    @staticmethod
    def _event_data(event: dict[str, Any]) -> dict[str, Any]:
        raw = event.get("data")
        return raw if isinstance(raw, dict) else {}

    @staticmethod
    def _session_id(event: dict[str, Any]) -> str:
        data = SessionWatcher._event_data(event)
        raw = data.get("sessionID") or data.get("session_id") or event.get("sessionID")
        return raw.strip() if isinstance(raw, str) else ""

    def _dedup_key(self, user_id: int, session_id: str, event_type: str, event: dict[str, Any]) -> str:
        data = self._event_data(event)
        token: Any = event.get("id")
        if not isinstance(token, (str, int)) or isinstance(token, bool) or token == "":
            token = (
                data.get("messageID") or data.get("messageId") or data.get("executionID") or data.get("id")
            )
        if not isinstance(token, (str, int)) or isinstance(token, bool) or token == "":
            with self._state_lock:
                generation = self._generation.get((user_id, session_id), 0)
            token = f"generation-{generation}"
        return f"{session_id}:{event_type}:{token}"

    def handle_event(self, user_id: int, event: dict[str, Any]) -> list[dict[str, Any]]:
        if not isinstance(event, dict):
            return []
        event_type = event.get("type")
        session_id = self._session_id(event)
        if not session_id:
            return []
        if event_type == "session.execution.started":
            # Начало ответа запоминаем как новое поколение выполнения.
            with self._state_lock:
                key = (user_id, session_id)
                self._generation[key] = self._generation.get(key, 0) + 1
                if len(self._generation) > 4096:
                    self._generation.pop(next(iter(self._generation)))
            return []
        spec = TERMINAL_EVENTS.get(str(event_type))
        if spec is None:
            # Только завершение выполнения ассистента; сообщения пользователя и прочие события не шлём.
            return []
        title, body_template, outcome = spec
        device_ids = self.subscriber_device_ids(user_id, session_id)
        if not device_ids:
            return []
        dedup_key = self._dedup_key(user_id, session_id, str(event_type), event)
        return self.notifications.publish(
            category="opencode_reply",
            title=title,
            body=body_template.format(session_id=session_id),
            dedup_key=dedup_key,
            user_id=user_id,
            kind="alert",
            data={"session_id": session_id, "outcome": outcome},
            device_ids=device_ids,
        )

    # --- Поток OpenCode по экземпляру пользователя ---

    def _process_stream(self, user_id: int, client: Any) -> None:
        try:
            for event in client.stream_events(RELAY_EVENT_TYPES):
                if self._stop.is_set():
                    return
                if not isinstance(event, dict):
                    continue
                if event.get("type") == "heartbeat":
                    continue
                with contextlib.suppress(Exception):
                    self.handle_event(user_id, event)
        except OpenCodeError as exc:
            logger.warning("Поток событий OpenCode оборван: %s", exc.code)
        except Exception:
            logger.exception("Ошибка чтения потока событий OpenCode")

    def _run_user(self, user_id: int, username: str) -> None:
        while not self._stop.is_set():
            try:
                client = self.client_factory(username)
            except OpenCodeError as exc:
                if exc.code != "not_configured":
                    logger.warning(
                        "Наблюдатель OpenCode для %s: экземпляр недоступен (%s)", username, exc.code
                    )
                self._stop.wait(self.retry_seconds)
                continue
            except Exception:
                logger.exception("Не удалось создать клиент OpenCode для %s", username)
                self._stop.wait(self.retry_seconds)
                continue
            try:
                self._process_stream(user_id, client)
            finally:
                with contextlib.suppress(Exception):
                    close = getattr(client, "close", None)
                    if callable(close):
                        close()
            self._stop.wait(self.retry_seconds)

    def start_user(self, user_id: int, username: str) -> None:
        if self._stop.is_set():
            return
        with self._threads_lock:
            thread = self._threads.get(user_id)
            if thread is not None and thread.is_alive():
                return
            thread = threading.Thread(
                target=self._run_user,
                args=(user_id, username),
                name=f"opencode-watch-{username}",
                daemon=True,
            )
            self._threads[user_id] = thread
            thread.start()

    def resume_existing(self) -> None:
        with self.db.connect() as conn:
            rows = conn.execute(
                "SELECT DISTINCT u.id, u.username FROM session_subscriptions s "
                "JOIN devices d ON d.id = s.device_id AND d.revoked_at IS NULL "
                "JOIN users u ON u.id = s.user_id ORDER BY u.id"
            ).fetchall()
        for row in rows:
            self.start_user(int(row["id"]), str(row["username"]))

    def stop(self) -> None:
        self._stop.set()
