from __future__ import annotations

import contextlib
import hashlib
import hmac
import json
import re
import secrets
import sqlite3
from dataclasses import dataclass
from datetime import UTC, datetime, timedelta
from typing import Any

from argon2 import PasswordHasher
from argon2.exceptions import InvalidHashError, VerificationError

from .db import Database

USERNAME_RE = re.compile(r"^[a-z0-9][a-z0-9._-]{1,31}$")
MIN_PASSWORD_LENGTH = 8
MAX_PASSWORD_LENGTH = 1024


class UserExistsError(Exception):
    pass


class UserNotFoundError(Exception):
    pass


def now_iso() -> str:
    return datetime.now(UTC).isoformat(timespec="seconds")


def normalize_username(username: str) -> str:
    return username.strip().lower()


def validate_username(username: str) -> str:
    normalized = normalize_username(username)
    if not USERNAME_RE.fullmatch(normalized):
        raise ValueError(
            "Логин: 2–32 символа, латиница в нижнем регистре, цифры, точка, дефис или подчёркивание"
        )
    return normalized


def validate_password(password: str) -> str:
    if len(password) < MIN_PASSWORD_LENGTH:
        raise ValueError(f"Пароль должен быть не короче {MIN_PASSWORD_LENGTH} символов")
    if len(password) > MAX_PASSWORD_LENGTH:
        raise ValueError(f"Пароль должен быть не длиннее {MAX_PASSWORD_LENGTH} символов")
    return password


def hash_secret(value: str) -> str:
    return hashlib.sha256(value.encode("utf-8")).hexdigest()


@dataclass
class SessionContext:
    user: dict[str, Any]
    device: dict[str, Any]
    csrf_hash: str | None = None
    auth_method: str = "cookie"


class AuthService:
    def __init__(self, db: Database, hasher: PasswordHasher | None = None, *, max_age: int = 2592000) -> None:
        self.db = db
        self.max_age = max_age
        self.hasher = hasher or PasswordHasher()
        # Хеш-заглушка выравнивает время ответа для несуществующего пользователя.
        self._dummy_hash = self.hasher.hash("whisperrig-dummy-password")

    def create_user(self, username: str, password: str) -> dict[str, Any]:
        normalized = validate_username(username)
        validate_password(password)
        password_hash = self.hasher.hash(password)
        now = now_iso()
        try:
            with self.db.connect() as conn:
                cur = conn.execute(
                    "INSERT INTO users(username, password_hash, created_at, password_changed_at) "
                    "VALUES (?, ?, ?, ?)",
                    (normalized, password_hash, now, now),
                )
                user_id = cur.lastrowid
        except sqlite3.IntegrityError as exc:
            raise UserExistsError(normalized) from exc
        self.log_audit("user_created", username=normalized, details={"username": normalized})
        return {"id": user_id, "username": normalized, "created_at": now}

    def set_password(self, username: str, password: str) -> dict[str, Any]:
        normalized = normalize_username(username)
        validate_password(password)
        password_hash = self.hasher.hash(password)
        now = now_iso()
        with self.db.connect() as conn:
            row = conn.execute("SELECT id, username FROM users WHERE username = ?", (normalized,)).fetchone()
            if row is None:
                raise UserNotFoundError(normalized)
            conn.execute(
                "UPDATE users SET password_hash = ?, password_changed_at = ? WHERE id = ?",
                (password_hash, now, row["id"]),
            )
            conn.execute(
                "UPDATE devices SET revoked_at = ? WHERE user_id = ? AND revoked_at IS NULL",
                (now, row["id"]),
            )
        self.log_audit(
            "password_changed",
            user_id=row["id"],
            username=row["username"],
            details={"username": row["username"]},
        )
        return {"id": row["id"], "username": row["username"], "changed_at": now}

    def login(self, username: str, password: str, name: str, kind: str) -> tuple[dict, dict] | None:
        normalized = normalize_username(username)
        with self.db.connect() as conn:
            row = conn.execute(
                "SELECT id, username, password_hash FROM users WHERE username = ?", (normalized,)
            ).fetchone()
        if row is None:
            self._verify_dummy(password)
            return None
        try:
            ok = self.hasher.verify(row["password_hash"], password)
        except VerificationError, InvalidHashError:
            ok = False
        if not ok:
            return None
        old = row["password_hash"]
        replacement = self.hasher.hash(password) if self.hasher.check_needs_rehash(old) else None
        # Смена пароля и выдача устройства должны выполняться последовательно.
        with self.db.connect() as conn:
            conn.execute("BEGIN IMMEDIATE")
            if not conn.execute(
                "SELECT 1 FROM users WHERE id=? AND password_hash=?", (row["id"], old)
            ).fetchone():
                return None
            if replacement:
                conn.execute("UPDATE users SET password_hash=? WHERE id=?", (replacement, row["id"]))
            session = self._insert_device(conn, row["id"], name, kind, kind == "web")
        return {"id": row["id"], "username": row["username"]}, session

    def cutoff(self) -> str:
        return (datetime.now(UTC) - timedelta(seconds=self.max_age)).isoformat(timespec="seconds")

    def active(self, device_id: int) -> bool:
        with self.db.connect() as conn:
            return (
                conn.execute(
                    "SELECT 1 FROM devices WHERE id=? AND revoked_at IS NULL AND created_at > ?",
                    (device_id, self.cutoff()),
                ).fetchone()
                is not None
            )

    def _verify_dummy(self, password: str) -> None:
        with contextlib.suppress(VerificationError, InvalidHashError):
            self.hasher.verify(self._dummy_hash, password)

    def create_device_session(self, user_id: int, name: str, kind: str, *, with_csrf: bool) -> dict[str, Any]:
        with self.db.connect() as conn:
            return self._insert_device(conn, user_id, name, kind, with_csrf)

    @staticmethod
    def _insert_device(conn: sqlite3.Connection, user_id: int, name: str, kind: str, with_csrf: bool) -> dict:
        token = secrets.token_urlsafe(32)
        csrf_token = secrets.token_urlsafe(24) if with_csrf else None
        now = now_iso()
        cur = conn.execute(
            "INSERT INTO devices(user_id, name, kind, token_hash, csrf_hash, created_at, last_seen_at) "
            "VALUES (?, ?, ?, ?, ?, ?, ?)",
            (
                user_id,
                name,
                kind,
                hash_secret(token),
                hash_secret(csrf_token) if csrf_token else None,
                now,
                now,
            ),
        )
        device_id = cur.lastrowid
        return {
            "token": token,
            "csrf_token": csrf_token,
            "device": {
                "id": device_id,
                "name": name,
                "kind": kind,
                "created_at": now,
                "last_seen_at": now,
            },
        }

    def authenticate_token(self, token: str) -> SessionContext | None:
        if not token:
            return None
        now = now_iso()
        with self.db.connect() as conn:
            row = conn.execute(
                """
                SELECT d.id AS device_id, d.name, d.kind, d.csrf_hash, d.created_at,
                       u.id AS user_id, u.username
                FROM devices d
                JOIN users u ON u.id = d.user_id
                WHERE d.token_hash = ? AND d.revoked_at IS NULL AND d.created_at > ?
                """,
                (hash_secret(token), self.cutoff()),
            ).fetchone()
            if row is None:
                return None
            conn.execute("UPDATE devices SET last_seen_at = ? WHERE id = ?", (now, row["device_id"]))
        return SessionContext(
            user={"id": row["user_id"], "username": row["username"]},
            device={
                "id": row["device_id"],
                "name": row["name"],
                "kind": row["kind"],
                "created_at": row["created_at"],
                "last_seen_at": now,
            },
            csrf_hash=row["csrf_hash"],
        )

    def verify_csrf(self, device_id: int, csrf_token: str) -> bool:
        if not csrf_token:
            return False
        with self.db.connect() as conn:
            row = conn.execute(
                "SELECT csrf_hash FROM devices WHERE id = ? AND revoked_at IS NULL", (device_id,)
            ).fetchone()
        if row is None or not row["csrf_hash"]:
            return False
        return hmac.compare_digest(row["csrf_hash"], hash_secret(csrf_token))

    def list_devices(self, user_id: int) -> list[dict[str, Any]]:
        with self.db.connect() as conn:
            rows = conn.execute(
                """
                SELECT id, name, kind, created_at, last_seen_at
                FROM devices
                WHERE user_id = ? AND revoked_at IS NULL AND created_at > ?
                ORDER BY id DESC
                """,
                (user_id, self.cutoff()),
            ).fetchall()
        return [dict(row) for row in rows]

    def revoke_device(self, user_id: int, device_id: int) -> bool:
        now = now_iso()
        with self.db.connect() as conn:
            row = conn.execute(
                "SELECT id FROM devices WHERE id = ? AND user_id = ?", (device_id, user_id)
            ).fetchone()
            if row is None:
                return False
            conn.execute(
                "UPDATE devices SET revoked_at = ? WHERE id = ? AND revoked_at IS NULL",
                (now, device_id),
            )
        return True

    def log_audit(
        self,
        event: str,
        *,
        user_id: int | None = None,
        username: str | None = None,
        remote_addr: str | None = None,
        details: dict[str, Any] | None = None,
    ) -> None:
        with self.db.connect() as conn:
            conn.execute(
                "INSERT INTO audit_log(at, user_id, username, event, remote_addr, details) "
                "VALUES (?, ?, ?, ?, ?, ?)",
                (
                    now_iso(),
                    user_id,
                    username,
                    event,
                    remote_addr,
                    json.dumps(details or {}, ensure_ascii=False, sort_keys=True),
                ),
            )
            if event in {"login_failed", "login_blocked"}:
                conn.execute(
                    "DELETE FROM audit_log WHERE event IN ('login_failed','login_blocked') "
                    "AND id <= (SELECT id FROM audit_log WHERE event IN ('login_failed','login_blocked') "
                    "ORDER BY id DESC LIMIT 1 OFFSET 10000)"
                )
