"""Голосовые вызовы между пользователями WhisperRig (инициирует Джарвис)."""

from __future__ import annotations

import contextlib
import uuid
from collections.abc import Callable
from datetime import UTC, datetime, timedelta
from typing import Any

from .db import Database
from .notifications import CALL_CATEGORY, DeviceHub, NotificationService

CALL_USERS = ("kate", "stepan")


class CallError(Exception):
    def __init__(self, status_code: int, code: str, message: str) -> None:
        super().__init__(message)
        self.status_code = status_code
        self.code = code
        self.message = message


class CallService:
    def __init__(
        self,
        db: Database,
        notifications: NotificationService,
        hub: DeviceHub,
        *,
        ttl_seconds: float = 90.0,
        clock: Callable[[], datetime] | None = None,
        audit: Callable[[str, str | None, dict[str, Any]], None] | None = None,
    ) -> None:
        self.db = db
        self.notifications = notifications
        self.hub = hub
        self._ttl_seconds = ttl_seconds
        self._clock = clock or (lambda: datetime.now().astimezone())
        self._audit = audit

    def _now(self) -> datetime:
        moment = self._clock()
        if moment.tzinfo is None:
            return moment.replace(tzinfo=UTC)
        return moment

    @staticmethod
    def _iso(moment: datetime) -> str:
        # Формат с Z: java.time.Instant.parse на Android не принимает смещение +00:00.
        return moment.astimezone(UTC).isoformat(timespec="seconds").replace("+00:00", "Z")

    def _audit_event(self, event: str, username: str | None, details: dict[str, Any]) -> None:
        if self._audit is None:
            return
        with contextlib.suppress(Exception):
            self._audit(event, username, details)

    def _row(self, call_id: int) -> Any | None:
        with self.db.connect() as conn:
            return conn.execute("SELECT * FROM calls WHERE id = ?", (call_id,)).fetchone()

    def _user_id(self, username: str) -> int | None:
        with self.db.connect() as conn:
            row = conn.execute("SELECT id FROM users WHERE username = ?", (username,)).fetchone()
        return int(row["id"]) if row is not None else None

    def _active_device_ids(self, username: str, *, kind: str | None = None) -> list[int]:
        query = (
            "SELECT d.id FROM devices d JOIN users u ON u.id = d.user_id "
            "WHERE u.username = ? AND d.revoked_at IS NULL"
        )
        params: list[Any] = [username]
        if kind is not None:
            query += " AND d.kind = ?"
            params.append(kind)
        query += " ORDER BY d.id"
        with self.db.connect() as conn:
            rows = conn.execute(query, params).fetchall()
        return [int(row["id"]) for row in rows]

    def _devices_online(self, username: str) -> bool:
        connected = self.hub.connected_device_ids()
        if not connected:
            return False
        return any(device_id in connected for device_id in self._active_device_ids(username, kind="android"))

    def _broadcast_state(self, row: Any, *, state: str | None = None) -> None:
        message = {
            "type": "call_state",
            "call_id": int(row["id"]),
            "from": row["caller"],
            "to": row["callee"],
            "phrase": row["phrase"],
            "expires_at": row["expires_at"],
            "state": state or row["status"],
        }
        self.hub.send_to_devices(self._active_device_ids(row["callee"]), message)

    def _public_state(self, row: Any) -> dict[str, Any]:
        return {
            "id": int(row["id"]),
            "from": row["caller"],
            "to": row["callee"],
            "phrase": row["phrase"],
            "expires_at": row["expires_at"],
            "state": row["status"],
            "has_audio": row["phrase_audio"] is not None,
            "devices_online": self._devices_online(row["callee"]),
        }

    def _expire_row(self, row: Any, now_iso: str) -> Any:
        if row["status"] != "ringing" or str(row["expires_at"]) > now_iso:
            return row
        with self.db.connect() as conn:
            conn.execute("BEGIN IMMEDIATE")
            cursor = conn.execute(
                "UPDATE calls SET status = 'expired', canceled_at = ? WHERE id = ? AND status = 'ringing'",
                (now_iso, row["id"]),
            )
        if cursor.rowcount == 0:
            return self._row(row["id"]) or row
        updated = self._row(row["id"]) or row
        self._broadcast_state(updated)
        self._audit_event(
            "call_expired",
            updated["callee"],
            {"call_id": int(updated["id"]), "from": updated["caller"], "to": updated["callee"]},
        )
        return updated

    def start_call(
        self,
        from_user: str,
        to_user: str,
        phrase: str,
        audio: bytes | None,
    ) -> dict[str, Any]:
        if from_user not in CALL_USERS or to_user not in CALL_USERS:
            raise CallError(400, "invalid_call", "Вызов возможен только между Катей и Стёпой")
        if from_user == to_user:
            raise CallError(400, "call_self", "Нельзя позвонить самому себе")
        phrase = phrase.strip()
        if not phrase:
            raise CallError(400, "invalid_phrase", "Фраза вызова не может быть пустой")
        callee_id = self._user_id(to_user)
        if callee_id is None:
            raise CallError(404, "user_not_found", "Получатель вызова не найден")
        moment = self._now()
        now_iso = self._iso(moment)
        expires_at = self._iso(moment + timedelta(seconds=self._ttl_seconds))
        expired_rows: list[Any] = []
        busy = False
        call_id: int | None = None
        with self.db.connect() as conn:
            conn.execute("BEGIN IMMEDIATE")
            expired_rows = conn.execute(
                "SELECT * FROM calls WHERE status = 'ringing' AND callee = ? AND expires_at <= ?",
                (to_user, now_iso),
            ).fetchall()
            for expired in expired_rows:
                conn.execute(
                    "UPDATE calls SET status = 'expired', canceled_at = ? WHERE id = ?",
                    (now_iso, expired["id"]),
                )
            active = conn.execute(
                "SELECT * FROM calls WHERE status = 'ringing' AND callee = ? ORDER BY id DESC LIMIT 1",
                (to_user,),
            ).fetchone()
            if active is not None and active["caller"] != from_user:
                busy = True
            elif active is not None:
                call_id = int(active["id"])
                conn.execute(
                    "UPDATE calls SET phrase = ?, phrase_audio = ?, created_at = ?, expires_at = ?, "
                    "acked_at = NULL, canceled_at = NULL WHERE id = ?",
                    (phrase, audio, now_iso, expires_at, call_id),
                )
            else:
                cursor = conn.execute(
                    "INSERT INTO calls(caller, callee, phrase, phrase_audio, created_at, expires_at, status) "
                    "VALUES (?, ?, ?, ?, ?, ?, 'ringing')",
                    (from_user, to_user, phrase, audio, now_iso, expires_at),
                )
                call_id = int(cursor.lastrowid)
        for expired in expired_rows:
            self._broadcast_state(expired, state="expired")
            self._audit_event(
                "call_expired",
                expired["callee"],
                {"call_id": int(expired["id"]), "from": expired["caller"], "to": expired["callee"]},
            )
        if busy:
            raise CallError(409, "call_busy", "Сейчас уже идёт вызов")
        assert call_id is not None
        self.notifications.publish(
            category=CALL_CATEGORY,
            title="Входящий вызов",
            body=phrase,
            dedup_key=f"call:{call_id}:{uuid.uuid4().hex}",
            user_id=callee_id,
            kind="alert",
            severity="critical",
            data={
                "call_id": call_id,
                "from": from_user,
                "to": to_user,
                "phrase": phrase,
                "expires_at": expires_at,
                "has_audio": audio is not None,
            },
        )
        self._audit_event(
            "call_started",
            from_user,
            {"call_id": call_id, "from": from_user, "to": to_user, "has_audio": audio is not None},
        )
        return {
            "id": call_id,
            "from": from_user,
            "to": to_user,
            "phrase": phrase,
            "expires_at": expires_at,
            "devices_online": self._devices_online(to_user),
        }

    def get_call(self, call_id: int) -> dict[str, Any]:
        row = self._row(call_id)
        if row is None:
            raise CallError(404, "call_not_found", "Вызов не найден")
        row = self._expire_row(row, self._iso(self._now()))
        return self._public_state(row)

    def ack_call(self, call_id: int, username: str, action: str) -> dict[str, Any]:
        if action not in {"accept", "decline"}:
            raise CallError(400, "invalid_action", "Действие должно быть accept или decline")
        row = self._row(call_id)
        if row is None:
            raise CallError(404, "call_not_found", "Вызов не найден")
        if username != row["callee"]:
            raise CallError(403, "call_forbidden", "Это чужой вызов")
        now_iso = self._iso(self._now())
        row = self._expire_row(row, now_iso)
        if row["status"] != "ringing":
            raise CallError(409, "call_not_ringing", "Вызов уже завершён")
        new_status = "accepted" if action == "accept" else "declined"
        with self.db.connect() as conn:
            conn.execute("BEGIN IMMEDIATE")
            if action == "accept":
                cursor = conn.execute(
                    "UPDATE calls SET status = ?, acked_at = ? WHERE id = ? AND status = 'ringing'",
                    (new_status, now_iso, call_id),
                )
            else:
                cursor = conn.execute(
                    "UPDATE calls SET status = ?, canceled_at = ? WHERE id = ? AND status = 'ringing'",
                    (new_status, now_iso, call_id),
                )
        if cursor.rowcount == 0:
            raise CallError(409, "call_not_ringing", "Вызов уже завершён")
        updated = self._row(call_id) or row
        self._broadcast_state(updated)
        self._audit_event(
            "call_acked" if action == "accept" else "call_declined",
            username,
            {"call_id": call_id, "from": updated["caller"], "to": updated["callee"]},
        )
        return self._public_state(updated)

    def audio(self, call_id: int, username: str) -> bytes:
        row = self._row(call_id)
        if row is None:
            raise CallError(404, "call_not_found", "Вызов не найден")
        if username != row["callee"]:
            raise CallError(403, "call_forbidden", "Это чужой вызов")
        if row["phrase_audio"] is None:
            raise CallError(404, "call_audio_not_found", "У вызова нет аудиофразы")
        return bytes(row["phrase_audio"])
