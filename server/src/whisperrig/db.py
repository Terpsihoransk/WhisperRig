from __future__ import annotations

import sqlite3
from collections.abc import Iterator, Sequence
from contextlib import contextmanager
from pathlib import Path

Migration = tuple[int, Sequence[str]]

MIGRATIONS: tuple[Migration, ...] = (
    (
        1,
        (
            """
            CREATE TABLE users (
                id INTEGER PRIMARY KEY,
                username TEXT NOT NULL UNIQUE,
                password_hash TEXT NOT NULL,
                created_at TEXT NOT NULL,
                password_changed_at TEXT NOT NULL
            )
            """,
            """
            CREATE TABLE devices (
                id INTEGER PRIMARY KEY,
                user_id INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
                name TEXT NOT NULL,
                kind TEXT NOT NULL CHECK (kind IN ('web', 'android')),
                token_hash TEXT NOT NULL UNIQUE,
                csrf_hash TEXT,
                created_at TEXT NOT NULL,
                last_seen_at TEXT NOT NULL,
                revoked_at TEXT
            )
            """,
            "CREATE INDEX devices_user_id_idx ON devices(user_id)",
            """
            CREATE TABLE audit_log (
                id INTEGER PRIMARY KEY,
                at TEXT NOT NULL,
                user_id INTEGER REFERENCES users(id) ON DELETE SET NULL,
                username TEXT,
                event TEXT NOT NULL,
                remote_addr TEXT,
                details TEXT NOT NULL DEFAULT '{}'
            )
            """,
            "CREATE INDEX audit_log_at_idx ON audit_log(at)",
            """
            CREATE TABLE notification_settings (
                user_id INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
                category TEXT NOT NULL,
                enabled INTEGER NOT NULL DEFAULT 1 CHECK (enabled IN (0, 1)),
                updated_at TEXT NOT NULL,
                PRIMARY KEY (user_id, category)
            )
            """,
            """
            CREATE TABLE session_subscriptions (
                id INTEGER PRIMARY KEY,
                user_id INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
                session_id TEXT NOT NULL,
                created_at TEXT NOT NULL,
                UNIQUE (user_id, session_id)
            )
            """,
        ),
    ),
    (
        2,
        (
            """
            CREATE TABLE notification_preferences (
                user_id INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
                device_id INTEGER NOT NULL DEFAULT 0,
                category TEXT NOT NULL,
                enabled INTEGER NOT NULL DEFAULT 1 CHECK (enabled IN (0, 1)),
                updated_at TEXT NOT NULL,
                PRIMARY KEY (user_id, device_id, category)
            )
            """,
            """
            INSERT OR IGNORE INTO notification_preferences(user_id, device_id, category, enabled, updated_at)
            SELECT user_id, 0, category, enabled, updated_at FROM notification_settings
            """,
            "DROP TABLE notification_settings",
            """
            CREATE TABLE notification_quiet_hours (
                user_id INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
                device_id INTEGER NOT NULL DEFAULT 0,
                enabled INTEGER NOT NULL DEFAULT 0 CHECK (enabled IN (0, 1)),
                start_minute INTEGER NOT NULL DEFAULT 1380 CHECK (start_minute BETWEEN 0 AND 1439),
                end_minute INTEGER NOT NULL DEFAULT 480 CHECK (end_minute BETWEEN 0 AND 1439),
                updated_at TEXT NOT NULL,
                PRIMARY KEY (user_id, device_id)
            )
            """,
            """
            CREATE TABLE notification_events (
                id INTEGER PRIMARY KEY,
                user_id INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
                category TEXT NOT NULL,
                kind TEXT NOT NULL DEFAULT 'alert' CHECK (kind IN ('alert', 'recovery')),
                dedup_key TEXT NOT NULL,
                title TEXT NOT NULL,
                body TEXT NOT NULL,
                data TEXT NOT NULL DEFAULT '{}',
                created_at TEXT NOT NULL,
                UNIQUE (user_id, category, dedup_key)
            )
            """,
            "CREATE INDEX notification_events_user_idx ON notification_events(user_id, id)",
            """
            CREATE TABLE notification_deliveries (
                event_id INTEGER NOT NULL REFERENCES notification_events(id) ON DELETE CASCADE,
                device_id INTEGER NOT NULL REFERENCES devices(id) ON DELETE CASCADE,
                status TEXT NOT NULL CHECK (status IN ('pending', 'delivered', 'suppressed')),
                reason TEXT,
                updated_at TEXT NOT NULL,
                PRIMARY KEY (event_id, device_id)
            )
            """,
            "CREATE INDEX notification_deliveries_device_idx "
            "ON notification_deliveries(device_id, status, event_id)",
        ),
    ),
    (
        3,
        (
            """
            CREATE TABLE session_subscriptions_v2 (
                id INTEGER PRIMARY KEY,
                user_id INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
                device_id INTEGER NOT NULL REFERENCES devices(id) ON DELETE CASCADE,
                session_id TEXT NOT NULL,
                created_at TEXT NOT NULL,
                UNIQUE (user_id, device_id, session_id)
            )
            """,
            "INSERT OR IGNORE INTO session_subscriptions_v2(user_id, device_id, session_id, created_at) "
            "SELECT s.user_id, d.id, s.session_id, s.created_at FROM session_subscriptions s "
            "JOIN devices d ON d.user_id = s.user_id AND d.revoked_at IS NULL",
            "DROP TABLE session_subscriptions",
            "ALTER TABLE session_subscriptions_v2 RENAME TO session_subscriptions",
            "CREATE INDEX session_subscriptions_device_idx ON session_subscriptions(device_id, session_id)",
            "CREATE INDEX session_subscriptions_session_idx ON session_subscriptions(user_id, session_id)",
        ),
    ),
    (
        4,
        (
            "ALTER TABLE notification_events ADD COLUMN severity TEXT NOT NULL DEFAULT 'warning'",
            "UPDATE notification_events SET severity = 'critical' WHERE category = 'service'",
            "UPDATE notification_events SET severity = 'critical' "
            "WHERE category = 'dispatcher' AND dedup_key LIKE 'dispatcher:service:%'",
        ),
    ),
    (
        5,
        (
            """
            CREATE TABLE calls (
                id INTEGER PRIMARY KEY,
                caller TEXT NOT NULL,
                callee TEXT NOT NULL,
                phrase TEXT NOT NULL,
                phrase_audio BLOB,
                created_at TEXT NOT NULL,
                expires_at TEXT NOT NULL,
                status TEXT NOT NULL DEFAULT 'ringing'
                    CHECK (status IN ('ringing', 'accepted', 'declined', 'expired', 'canceled')),
                acked_at TEXT,
                canceled_at TEXT
            )
            """,
            "CREATE INDEX calls_callee_status_idx ON calls(callee, status)",
        ),
    ),
)


class Database:
    def __init__(self, path: Path) -> None:
        self.path = path

    @contextmanager
    def connect(self) -> Iterator[sqlite3.Connection]:
        conn = sqlite3.connect(self.path, timeout=5.0)
        conn.row_factory = sqlite3.Row
        try:
            conn.execute("PRAGMA foreign_keys = ON")
            conn.execute("PRAGMA busy_timeout = 5000")
            yield conn
            conn.commit()
        except Exception:
            conn.rollback()
            raise
        finally:
            conn.close()

    def migrate(self) -> None:
        self.path.parent.mkdir(mode=0o700, parents=True, exist_ok=True)
        self.path.touch(mode=0o600, exist_ok=True)
        for suffix in ("", "-wal", "-shm"):
            file = Path(str(self.path) + suffix)
            if file.exists():
                file.chmod(0o600)
        with self.connect() as conn:
            conn.execute("PRAGMA journal_mode = WAL")
            conn.execute("BEGIN IMMEDIATE")
            conn.execute(
                """
                CREATE TABLE IF NOT EXISTS schema_migrations (
                    version INTEGER PRIMARY KEY,
                    applied_at TEXT NOT NULL
                )
                """
            )
            applied = {row["version"] for row in conn.execute("SELECT version FROM schema_migrations")}
            for version, statements in MIGRATIONS:
                if version in applied:
                    continue
                for statement in statements:
                    conn.execute(statement)
                conn.execute(
                    "INSERT INTO schema_migrations(version, applied_at) "
                    "VALUES (?, strftime('%Y-%m-%dT%H:%M:%SZ', 'now'))",
                    (version,),
                )

    def check_health(self) -> None:
        with self.connect() as conn:
            conn.execute("SELECT 1").fetchone()
