from __future__ import annotations

import asyncio
import sqlite3
from datetime import datetime, timedelta, timezone
from pathlib import Path
from typing import Any

import pytest
from argon2 import PasswordHasher

from notif_helpers import clone_snapshot, healthy_snapshot, service_item
from whisperrig.auth import AuthService
from whisperrig.db import MIGRATIONS, Database
from whisperrig.notifications import (
    DeviceConnection,
    DeviceHub,
    NotificationError,
    NotificationService,
)

FAST_HASHER = PasswordHasher(time_cost=1, memory_cost=8192, parallelism=1)
TZ = timezone(timedelta(hours=7))


class MutableClock:
    def __init__(self, moment: datetime) -> None:
        self.moment = moment

    def __call__(self) -> datetime:
        return self.moment


class Harness:
    def __init__(self, tmp_path: Path, clock: MutableClock | None = None) -> None:
        self.db = Database(tmp_path / "test-notifications.db")
        self.db.migrate()
        self.auth = AuthService(self.db, hasher=FAST_HASHER)
        self.kate = self.auth.create_user("kate", "correct-horse-battery")
        self.stepan = self.auth.create_user("stepan", "another-secret-password")
        self.clock = clock or MutableClock(datetime(2026, 12, 27, 12, 0, tzinfo=TZ))
        self.service = NotificationService(self.db, clock=self.clock)
        self.device_a = self._device(self.kate["id"], "Телефон")

    def _device(self, user_id: int, name: str) -> int:
        session = self.auth.create_device_session(user_id, name, "android", with_csrf=False)
        return int(session["device"]["id"])

    def add_device(self, user_id: int, name: str) -> int:
        return self._device(user_id, name)


def test_migration_moves_legacy_notification_settings(tmp_path):
    path = tmp_path / "legacy.db"
    now = "2026-12-27T00:00:00Z"
    with sqlite3.connect(path) as conn:
        conn.execute("CREATE TABLE schema_migrations (version INTEGER PRIMARY KEY, applied_at TEXT NOT NULL)")
        for version, statements in MIGRATIONS:
            if version != 1:
                continue
            for statement in statements:
                conn.execute(statement)
            conn.execute(
                "INSERT INTO schema_migrations(version, applied_at) VALUES (1, ?)",
                (now,),
            )
        conn.execute(
            "INSERT INTO users(id, username, password_hash, created_at, password_changed_at) "
            "VALUES (1, 'kate', 'hash', ?, ?)",
            (now, now),
        )
        conn.execute(
            "INSERT INTO devices(id, user_id, name, kind, token_hash, created_at, last_seen_at) "
            "VALUES (1, 1, 'Телефон', 'android', 'token-hash', ?, ?)",
            (now, now),
        )
        conn.execute(
            "INSERT INTO notification_settings(user_id, category, enabled, updated_at) "
            "VALUES (1, 'service', 0, ?)",
            (now,),
        )

    db = Database(path)
    db.migrate()
    service = NotificationService(db, clock=MutableClock(datetime(2026, 12, 27, 12, 0, tzinfo=TZ)))
    settings = service.get_settings(1, 1)
    assert settings["categories"]["service"] is False
    assert settings["categories"]["jarvis"] is True
    with sqlite3.connect(path) as conn:
        tables = {row[0] for row in conn.execute("SELECT name FROM sqlite_master WHERE type = 'table'")}
    assert "notification_settings" not in tables
    assert {"notification_preferences", "notification_quiet_hours"} <= tables


def test_migration_backfills_notification_severity(tmp_path):
    path = tmp_path / "severity-legacy.db"
    now = "2026-12-27T00:00:00Z"
    with sqlite3.connect(path) as conn:
        conn.execute("CREATE TABLE schema_migrations (version INTEGER PRIMARY KEY, applied_at TEXT NOT NULL)")
        for version, statements in MIGRATIONS:
            if version > 3:
                continue
            for statement in statements:
                conn.execute(statement)
            conn.execute(
                "INSERT INTO schema_migrations(version, applied_at) VALUES (?, ?)",
                (version, now),
            )
        conn.execute(
            "INSERT INTO users(id, username, password_hash, created_at, password_changed_at) "
            "VALUES (1, 'kate', 'hash', ?, ?)",
            (now, now),
        )
        conn.execute(
            "INSERT INTO notification_events("
            "id, user_id, category, kind, dedup_key, title, body, data, created_at"
            ") VALUES "
            "(1, 1, 'service', 'alert', 'service:jarvis:down:1', "
            "'Сервис недоступен', '', '{}', ?), "
            "(2, 1, 'dispatcher', 'alert', 'dispatcher:service:down:1', "
            "'Диспетчер недоступен', '', '{}', ?), "
            "(3, 1, 'dispatcher', 'alert', 'dispatcher:error:1:abc', "
            "'Ошибка диспетчера', '', '{}', ?), "
            "(4, 1, 'agent_job', 'alert', 'agent_job:WR-1:dev:1:error:abc', "
            "'Ошибка агента', '', '{}', ?)",
            (now, now, now, now),
        )

    Database(path).migrate()
    with sqlite3.connect(path) as conn:
        severities = dict(conn.execute("SELECT id, severity FROM notification_events"))
    assert severities == {1: "critical", 2: "critical", 3: "warning", 4: "warning"}


def _publish(service: NotificationService, **overrides: Any) -> list[dict[str, Any]]:
    params: dict[str, Any] = {
        "category": "service",
        "title": "Сервис недоступен",
        "body": "Джарвис упал",
        "dedup_key": "service:jarvis:down:1",
        "user_id": 1,
    }
    params.update(overrides)
    return service.publish(**params)


def test_defaults_and_update_settings_for_user_and_device(tmp_path):
    h = Harness(tmp_path)
    device_b = h.add_device(h.kate["id"], "Планшет")
    defaults = h.service.get_settings(h.kate["id"], h.device_a)
    assert set(defaults["categories"]) == {
        "opencode_reply",
        "service",
        "dispatcher",
        "agent_job",
        "backup",
        "subscription",
        "jarvis",
    }
    assert all(defaults["categories"].values())
    assert all(item["source"] == "default" for item in defaults["items"])
    assert defaults["quiet_hours"] == {
        "enabled": False,
        "start": "23:00",
        "end": "08:00",
        "source": "default",
    }

    updated = h.service.update_settings(
        h.kate["id"],
        h.device_a,
        scope="user",
        categories={"service": False, "backup": False},
        quiet_hours={"enabled": True, "start": "22:00", "end": "07:00"},
    )
    assert updated["categories"]["service"] is False
    assert updated["categories"]["backup"] is False
    assert updated["categories"]["jarvis"] is True
    assert updated["quiet_hours"]["enabled"] is True
    assert updated["quiet_hours"]["start"] == "22:00"
    assert updated["quiet_hours"]["end"] == "07:00"
    assert updated["quiet_hours"]["source"] == "user"

    # Настройки пользователя действуют на оба его устройства.
    other = h.service.get_settings(h.kate["id"], device_b)
    assert other["categories"]["service"] is False
    assert other["quiet_hours"]["enabled"] is True

    device = h.service.update_settings(
        h.kate["id"],
        h.device_a,
        scope="device",
        categories={"service": True},
        quiet_hours={"enabled": False, "start": "22:00", "end": "07:00"},
    )
    assert device["categories"]["service"] is True
    assert device["categories"]["backup"] is False
    assert device["quiet_hours"]["enabled"] is False
    service_item_a = next(item for item in device["items"] if item["key"] == "service")
    assert service_item_a["source"] == "device"
    assert device["quiet_hours"]["source"] == "device"

    other_again = h.service.get_settings(h.kate["id"], device_b)
    assert other_again["categories"]["service"] is False
    assert other_again["quiet_hours"]["enabled"] is True
    assert other_again["quiet_hours"]["source"] == "user"

    # Другой пользователь не затронут.
    stepan_device = h.add_device(h.stepan["id"], "Телефон Стёпы")
    stepan = h.service.get_settings(h.stepan["id"], stepan_device)
    assert stepan["categories"]["service"] is True
    assert stepan["quiet_hours"]["enabled"] is False

    # Настройки переживают пересоздание сервиса.
    reloaded = NotificationService(h.db, clock=h.clock)
    assert reloaded.get_settings(h.kate["id"], h.device_a)["categories"]["service"] is True


def test_settings_validation_errors(tmp_path):
    h = Harness(tmp_path)
    with pytest.raises(NotificationError) as unknown:
        h.service.update_settings(h.kate["id"], h.device_a, categories={"unknown": False})
    assert unknown.value.code == "invalid_category"
    assert unknown.value.status_code == 400

    with pytest.raises(NotificationError) as bad_time:
        h.service.update_settings(
            h.kate["id"],
            h.device_a,
            quiet_hours={"enabled": True, "start": "25:00", "end": "08:00"},
        )
    assert bad_time.value.code == "invalid_time"

    with pytest.raises(NotificationError) as same_time:
        h.service.update_settings(
            h.kate["id"],
            h.device_a,
            quiet_hours={"enabled": True, "start": "08:00", "end": "08:00"},
        )
    assert same_time.value.code == "invalid_quiet_hours"

    with pytest.raises(NotificationError) as scope:
        h.service.update_settings(h.kate["id"], h.device_a, scope="global")
    assert scope.value.code == "invalid_scope"


def test_dedup_journal_and_delivery_flow(tmp_path):
    h = Harness(tmp_path)
    first = _publish(h.service)
    assert len(first) == 1
    assert first[0]["status"] == "pending"
    assert first[0]["reason"] is None
    event_id = first[0]["event_id"]

    # Повтор с тем же dedup_key не создаёт ни события, ни доставки.
    assert _publish(h.service) == []
    assert h.service.history(h.device_a) == [
        {
            "id": event_id,
            "category": "service",
            "kind": "alert",
            "severity": "critical",
            "title": "Сервис недоступен",
            "body": "Джарвис упал",
            "data": {},
            "created_at": "2026-12-27T05:00:00+00:00",
            "status": "pending",
            "reason": None,
            "delivered": False,
        }
    ]

    # Другая категория с тем же ключом — отдельное событие.
    backup = _publish(h.service, category="backup", title="Бэкап", dedup_key="service:jarvis:down:1")
    assert len(backup) == 1
    assert backup[0]["event_id"] != event_id

    # Рассылка всем пользователям создаёт копию каждому, у кого есть устройство.
    h.add_device(h.stepan["id"], "Телефон Стёпы")
    everyone = _publish(h.service, dedup_key="service:all:1", user_id=None)
    assert {item["user_id"] for item in everyone} == {h.kate["id"], h.stepan["id"]}
    assert len(everyone) == 2

    pending = h.service.pending_deliveries(h.device_a)
    # pending содержит все три события для устройства, в порядке id.
    assert [item["id"] for item in pending] == sorted(item["id"] for item in pending)
    assert any(item["category"] == "backup" for item in pending)
    h.service.mark_delivered(event_id, h.device_a)
    history = {item["id"]: item for item in h.service.history(h.device_a)}
    assert history[event_id]["delivered"] is True
    assert history[event_id]["status"] == "delivered"
    assert event_id not in [item["id"] for item in h.service.pending_deliveries(h.device_a)]

    # Повторная доставка по id не возвращает уже доставленное.
    assert all(item["id"] > event_id for item in h.service.pending_deliveries(h.device_a, event_id))


def test_category_disabled_suppresses_delivery(tmp_path):
    h = Harness(tmp_path)
    device_b = h.add_device(h.kate["id"], "Планшет")
    h.service.update_settings(h.kate["id"], h.device_a, categories={"service": False})
    created = _publish(h.service)
    assert len(created) == 2
    assert all(item["status"] == "suppressed" for item in created)
    assert all(item["reason"] == "category_disabled" for item in created)
    assert h.service.pending_deliveries(h.device_a) == []
    history = h.service.history(h.device_a)
    assert history[0]["status"] == "suppressed"
    assert history[0]["reason"] == "category_disabled"

    # Включение только на одном устройстве не разблокирует старое событие,
    # но новое событие для него уже доставляется.
    h.service.update_settings(h.kate["id"], h.device_a, scope="device", categories={"service": True})
    assert h.service.pending_deliveries(h.device_a) == []
    second = _publish(h.service, dedup_key="service:jarvis:down:2")
    by_device = {item["device_id"]: item for item in second}
    assert by_device[h.device_a]["status"] == "pending"
    assert by_device[device_b]["status"] == "suppressed"


def test_quiet_hours_suppress_and_allow_after_quiet_period(tmp_path):
    clock = MutableClock(datetime(2026, 12, 27, 23, 30, tzinfo=TZ))
    h = Harness(tmp_path, clock)
    h.service.update_settings(
        h.kate["id"],
        h.device_a,
        quiet_hours={"enabled": True, "start": "23:00", "end": "08:00"},
    )
    device_b = h.add_device(h.kate["id"], "Планшет")
    quiet = _publish(h.service)
    assert len(quiet) == 2
    assert all(item["status"] == "suppressed" for item in quiet)
    assert all(item["reason"] == "quiet_hours" for item in quiet)
    assert h.service.pending_deliveries(h.device_a) == []
    assert h.service.history(h.device_a)[0]["reason"] == "quiet_hours"

    clock.moment = datetime(2026, 12, 28, 12, 0, tzinfo=TZ)
    day = _publish(h.service, dedup_key="service:jarvis:down:day")
    assert all(item["status"] == "pending" for item in day)
    pending = h.service.pending_deliveries(h.device_a)
    assert len(pending) == 1

    # Если соединение не забрало событие днём, во время тихих часов оно подавляется.
    clock.moment = datetime(2026, 12, 28, 23, 1, tzinfo=TZ)
    assert h.service.pending_deliveries(h.device_a) == []
    assert h.service.history(h.device_a)[0]["reason"] == "quiet_hours"

    # Включение тихих часов на устройстве переопределяет пользовательские.
    h.service.update_settings(
        h.kate["id"],
        h.device_a,
        scope="device",
        quiet_hours={"enabled": False, "start": "23:00", "end": "08:00"},
    )
    night = _publish(h.service, dedup_key="service:jarvis:down:night")
    by_device = {item["device_id"]: item for item in night}
    assert by_device[h.device_a]["status"] == "pending"
    assert by_device[device_b]["status"] == "suppressed"


def test_severity_classification_and_override(tmp_path):
    h = Harness(tmp_path)
    disabled = _publish(
        h.service,
        category="agent_job",
        title="Запуск агента завершился с ошибкой",
        dedup_key="agent_job:WR-1:developer:1:error:1",
    )
    assert disabled[0]["severity"] == "warning"
    critical = _publish(
        h.service,
        category="dispatcher",
        title="Диспетчер недоступен",
        dedup_key="dispatcher:service:down:manual",
        severity="critical",
    )
    assert critical[0]["severity"] == "critical"
    with pytest.raises(ValueError):
        _publish(h.service, dedup_key="bad:severity", severity="info")
    history = {item["title"]: item for item in h.service.history(h.device_a)}
    assert history["Запуск агента завершился с ошибкой"]["severity"] == "warning"
    assert history["Диспетчер недоступен"]["severity"] == "critical"
    pending = {item["id"]: item for item in h.service.pending_deliveries(h.device_a)}
    assert pending[disabled[0]["event_id"]]["severity"] == "warning"


def test_evaluate_snapshot_service_container_transitions_and_recovery(tmp_path):
    h = Harness(tmp_path)
    snapshot = healthy_snapshot()
    assert h.service.evaluate_snapshot(snapshot) == []

    broken = clone_snapshot(snapshot)
    jarvis = service_item(broken, "jarvis-voice")
    jarvis["active"] = False
    jarvis["state"] = "failed"
    jarvis["error"] = "failed"
    created = h.service.evaluate_snapshot(broken)
    assert [item["category"] for item in created] == ["service"]
    assert created[0]["kind"] == "alert"
    assert created[0]["severity"] == "critical"
    assert created[0]["title"] == "Сервис недоступен"
    first_id = created[0]["event_id"]

    # Повторный снимок с тем же падением не плодит события.
    assert h.service.evaluate_snapshot(broken) == []

    fixed = clone_snapshot(snapshot)
    recovered = h.service.evaluate_snapshot(fixed)
    assert [item["kind"] for item in recovered] == ["recovery"]
    assert recovered[0]["category"] == "service"
    assert recovered[0]["title"] == "Сервис восстановлен"
    assert recovered[0]["event_id"] != first_id

    # Новое падение после восстановления — новое событие.
    again = h.service.evaluate_snapshot(broken)
    assert len(again) == 1
    assert again[0]["kind"] == "alert"
    assert again[0]["event_id"] not in {first_id, recovered[0]["event_id"]}

    # Контейнер: остановка и восстановление (сервис всё ещё упал — без повторов).
    container_down = clone_snapshot(broken)
    container = container_down["docker"]["containers"][0]
    container["state"] = "exited"
    container["status"] = "Exited (1)"
    docker_created = h.service.evaluate_snapshot(container_down)
    assert len(docker_created) == 1
    assert docker_created[0]["category"] == "service"
    assert docker_created[0]["title"] == "Контейнер остановлен"
    assert docker_created[0]["data"]["container"] == "youtrack"
    docker_up = h.service.evaluate_snapshot(clone_snapshot(snapshot))
    assert {item["title"] for item in docker_up} == {
        "Сервис восстановлен",
        "Контейнер восстановлен",
    }
    assert {item["kind"] for item in docker_up} == {"recovery"}


def test_evaluate_snapshot_ignores_transient_and_testcontainers(tmp_path):
    h = Harness(tmp_path)
    snapshot = healthy_snapshot()
    snapshot["docker"]["containers"].append(
        {
            "name": "testcontainers-ryuk-b151c01a027f",
            "state": "running",
            "status": "Up 1 second",
            "health": None,
        }
    )
    assert h.service.evaluate_snapshot(clone_snapshot(snapshot)) == []

    transient = clone_snapshot(snapshot)
    transient["docker"]["containers"].append(
        {"name": "stoic_banach", "state": "running", "status": "Up 1 second", "health": None}
    )
    assert h.service.evaluate_snapshot(transient) == []

    # Кратковременный контейнер исчез в следующем снимке — алерта и ложного recovery нет.
    gone = clone_snapshot(snapshot)
    assert h.service.evaluate_snapshot(gone) == []
    assert h.service.evaluate_snapshot(gone) == []

    # Ryuk/Testcontainers не попадает в наблюдение даже при остановке.
    stopped_ryuk = clone_snapshot(snapshot)
    stopped_ryuk["docker"]["containers"].append(
        {
            "name": "testcontainers-ryuk-b151c01a027f",
            "state": "exited",
            "status": "Exited (1)",
            "health": None,
        }
    )
    assert h.service.evaluate_snapshot(stopped_ryuk) == []
    assert h.service.evaluate_snapshot(clone_snapshot(snapshot)) == []


def test_evaluate_snapshot_long_lived_container_alerts_after_two_snapshots(tmp_path):
    h = Harness(tmp_path)
    snapshot = healthy_snapshot()
    assert h.service.evaluate_snapshot(clone_snapshot(snapshot)) == []

    with_new = clone_snapshot(snapshot)
    with_new["docker"]["containers"].append(
        {"name": "grafana", "state": "running", "status": "Up 1 second", "health": "healthy"}
    )
    # Появился впервые — ещё не подтверждён; второй рабочий снимок подтверждает контейнер.
    assert h.service.evaluate_snapshot(with_new) == []
    assert h.service.evaluate_snapshot(clone_snapshot(with_new)) == []

    down = clone_snapshot(with_new)
    container = down["docker"]["containers"][-1]
    container["state"] = "exited"
    container["status"] = "Exited (1)"
    container["health"] = None
    created = h.service.evaluate_snapshot(down)
    assert [item["title"] for item in created] == ["Контейнер остановлен"]
    assert created[0]["data"]["container"] == "grafana"

    recovered = h.service.evaluate_snapshot(clone_snapshot(with_new))
    assert [item["title"] for item in recovered] == ["Контейнер восстановлен"]


def test_evaluate_snapshot_respects_category_and_quiet_rules(tmp_path):
    clock = MutableClock(datetime(2026, 12, 27, 23, 30, tzinfo=TZ))
    h = Harness(tmp_path, clock)
    snapshot = healthy_snapshot()
    h.service.evaluate_snapshot(snapshot)

    # Категория service отключена.
    h.service.update_settings(h.kate["id"], h.device_a, categories={"service": False})
    broken = clone_snapshot(snapshot)
    service_item(broken, "jarvis-voice")["active"] = False
    broken["docker"]["containers"][0]["state"] = "exited"
    created = h.service.evaluate_snapshot(broken)
    assert len(created) == 2  # сервис и контейнер
    assert all(item["status"] == "suppressed" for item in created)
    assert all(item["reason"] == "category_disabled" for item in created)

    # Включаем категорию, но включаются тихие часы.
    h.service.update_settings(
        h.kate["id"],
        h.device_a,
        categories={"service": True},
        quiet_hours={"enabled": True, "start": "23:00", "end": "08:00"},
    )
    fixed = clone_snapshot(snapshot)
    restored = h.service.evaluate_snapshot(fixed)
    assert len(restored) == 2
    assert all(item["status"] == "suppressed" for item in restored)
    assert all(item["reason"] == "quiet_hours" for item in restored)

    # Днём те же события доставляются.
    clock.moment = datetime(2026, 12, 28, 12, 0, tzinfo=TZ)
    down_again = h.service.evaluate_snapshot(broken)
    assert len(down_again) == 2
    assert all(item["status"] == "pending" for item in down_again)
    assert [item["category"] for item in down_again] == ["service", "service"]


def test_evaluate_snapshot_backup_subscription_dispatcher_agent_job_jarvis(tmp_path):
    h = Harness(tmp_path)
    snapshot = healthy_snapshot()
    h.service.evaluate_snapshot(snapshot)

    # Бэкап устарел, затем снова свежий.
    stale = clone_snapshot(snapshot)
    stale["backup"]["status"] = "warning"
    stale["backup"]["detail"] = "5 дн назад"
    stale["backups"]["postgresql"]["status"] = "warning"
    stale["backups"]["postgresql"]["detail"] = "5 дн назад"
    created = h.service.evaluate_snapshot(stale)
    assert len(created) == 1
    assert created[0]["category"] == "backup"
    assert created[0]["kind"] == "alert"
    assert created[0]["title"] == "Пропущенный бэкап БД"
    assert h.service.evaluate_snapshot(stale) == []
    created = h.service.evaluate_snapshot(clone_snapshot(snapshot))
    assert len(created) == 1
    assert created[0]["category"] == "backup"
    assert created[0]["kind"] == "recovery"

    # Порог лимита подписки: 90% -> предупреждение, 100% -> исчерпан, сброс -> восстановление.
    usage_warn = clone_snapshot(snapshot)
    usage_warn["opencode_go"]["meters"][0]["used_percent"] = 95
    created = h.service.evaluate_snapshot(usage_warn)
    assert len(created) == 1
    assert created[0]["category"] == "subscription"
    assert created[0]["kind"] == "alert"
    assert "Порог лимита" in created[0]["title"]
    assert h.service.evaluate_snapshot(usage_warn) == []

    usage_empty = clone_snapshot(usage_warn)
    usage_empty["opencode_go"]["meters"][0]["used_percent"] = 100
    usage_empty["opencode_go"]["meters"][0]["exhausted"] = True
    created = h.service.evaluate_snapshot(usage_empty)
    assert len(created) == 1
    assert "исчерпан" in created[0]["title"]

    usage_reset = clone_snapshot(snapshot)
    usage_reset["opencode_go"]["meters"][0]["used_percent"] = 40
    created = h.service.evaluate_snapshot(usage_reset)
    assert len(created) == 1
    assert created[0]["kind"] == "recovery"
    assert created[0]["category"] == "subscription"

    # Диспетчер: падение сервиса, ошибка, сетевой обрыв, сбои опроса.
    disp_down = clone_snapshot(snapshot)
    disp_down["sections"]["dispatcher"]["service_state"] = "inactive"
    created = h.service.evaluate_snapshot(disp_down)
    assert len(created) == 1
    assert created[0]["category"] == "dispatcher"
    assert created[0]["title"] == "Диспетчер недоступен"
    assert created[0]["severity"] == "critical"
    created = h.service.evaluate_snapshot(clone_snapshot(snapshot))
    assert created[0]["kind"] == "recovery"
    assert created[0]["category"] == "dispatcher"
    assert created[0]["severity"] == "critical"

    disp_errors = clone_snapshot(snapshot)
    section = disp_errors["sections"]["dispatcher"]
    section["error_count"] = 1
    section["last_error"] = {"text": "таймаут YouTrack", "at": 1}
    section["network_error_count"] = 1
    section["last_network_error"] = {"text": "SSL EOF", "at": 2}
    section["consecutive_poll_failures"] = 2
    created = h.service.evaluate_snapshot(disp_errors)
    titles = {item["title"] for item in created}
    assert titles == {"Ошибка диспетчера", "Сетевой обрыв диспетчера", "Сбои опроса диспетчера"}
    assert all(item["category"] == "dispatcher" for item in created)
    assert all(item["severity"] == "warning" for item in created)
    assert any("таймаут YouTrack" in item["body"] for item in created)
    assert h.service.evaluate_snapshot(disp_errors) == []

    disp_recovered = clone_snapshot(disp_errors)
    disp_recovered["sections"]["dispatcher"]["consecutive_poll_failures"] = 0
    created = h.service.evaluate_snapshot(disp_recovered)
    assert len(created) == 1
    assert created[0]["title"] == "Связь диспетчера восстановлена"
    assert created[0]["kind"] == "recovery"
    assert created[0]["severity"] == "warning"

    # Ошибка источника статуса при активном сервисе и её устранение.
    source_error = clone_snapshot(disp_recovered)
    source_error["sections"]["dispatcher"]["error"] = "Файл статуса диспетчера не найден"
    created = h.service.evaluate_snapshot(source_error)
    assert len(created) == 1
    assert created[0]["title"] == "Ошибка диспетчера"
    assert "Файл статуса" in created[0]["body"]
    created = h.service.evaluate_snapshot(clone_snapshot(disp_recovered))
    assert len(created) == 1
    assert created[0]["title"] == "Ошибка диспетчера устранена"
    assert created[0]["kind"] == "recovery"

    # Упавший job агента и восстановление следующим успешным запуском.
    failed_job = clone_snapshot(disp_recovered)
    failed_job["sections"]["dispatcher"]["last_job"] = {
        "issue": "WR-6",
        "role": "developer",
        "outcome": "error",
        "finished_at": 2000,
    }
    created = h.service.evaluate_snapshot(failed_job)
    assert len(created) == 1
    assert created[0]["category"] == "agent_job"
    assert created[0]["kind"] == "alert"
    assert created[0]["severity"] == "warning"
    assert "WR-6" in created[0]["body"]
    assert h.service.evaluate_snapshot(failed_job) == []

    next_success = clone_snapshot(failed_job)
    next_success["sections"]["dispatcher"]["last_job"] = {
        "issue": "WR-7",
        "role": "developer",
        "outcome": "success",
        "finished_at": 3000,
    }
    created = h.service.evaluate_snapshot(next_success)
    assert len(created) == 1
    assert created[0]["category"] == "agent_job"
    assert created[0]["kind"] == "recovery"

    # Проблемы Джарвиса и восстановление.
    jarvis_bad = clone_snapshot(next_success)
    jarvis_bad["sections"]["jarvis"]["status"] = "error"
    jarvis_bad["sections"]["jarvis"]["error"] = "Сервис не активен (failed)"
    created = h.service.evaluate_snapshot(jarvis_bad)
    assert len(created) == 1
    assert created[0]["category"] == "jarvis"
    assert created[0]["kind"] == "alert"
    created = h.service.evaluate_snapshot(clone_snapshot(next_success))
    assert len(created) == 1
    assert created[0]["category"] == "jarvis"
    assert created[0]["kind"] == "recovery"


def test_evaluate_snapshot_handles_partial_snapshot(tmp_path):
    h = Harness(tmp_path)
    assert h.service.evaluate_snapshot({"generated_at": "2026-12-27T12:00:00+00:00"}) == []
    snapshot = healthy_snapshot()
    # Первый полный снимок после пустого считается начальным: тревог о прошлом нет.
    assert h.service.evaluate_snapshot(snapshot) == []
    service_item(snapshot, "jarvis-voice")["active"] = False
    created = h.service.evaluate_snapshot(snapshot)
    assert len(created) == 1
    assert created[0]["title"] == "Сервис недоступен"


def _run_incident_cycle(service: NotificationService) -> list[dict[str, Any]]:
    snapshot = healthy_snapshot()
    assert service.evaluate_snapshot(snapshot) == []
    created: list[dict[str, Any]] = []

    down = clone_snapshot(snapshot)
    unit = service_item(down, "jarvis-voice")
    unit["active"] = False
    unit["state"] = "failed"
    unit["error"] = "failed"
    down["docker"]["containers"][0]["state"] = "exited"
    batch = service.evaluate_snapshot(down)
    assert {item["title"] for item in batch} == {"Сервис недоступен", "Контейнер остановлен"}
    created.extend(batch)
    batch = service.evaluate_snapshot(clone_snapshot(snapshot))
    assert {item["title"] for item in batch} == {"Сервис восстановлен", "Контейнер восстановлен"}
    created.extend(batch)

    stale = clone_snapshot(snapshot)
    stale["backup"]["status"] = "warning"
    stale["backups"]["postgresql"]["status"] = "warning"
    batch = service.evaluate_snapshot(stale)
    assert [item["title"] for item in batch] == ["Пропущенный бэкап БД"]
    created.extend(batch)
    batch = service.evaluate_snapshot(clone_snapshot(snapshot))
    assert [item["title"] for item in batch] == ["Бэкап БД восстановлен"]
    created.extend(batch)

    usage = clone_snapshot(snapshot)
    usage["opencode_go"]["meters"][0]["used_percent"] = 95
    batch = service.evaluate_snapshot(usage)
    assert [item["kind"] for item in batch] == ["alert"]
    created.extend(batch)
    batch = service.evaluate_snapshot(clone_snapshot(snapshot))
    assert [item["kind"] for item in batch] == ["recovery"]
    created.extend(batch)

    jarvis_bad = clone_snapshot(snapshot)
    jarvis_bad["sections"]["jarvis"]["status"] = "error"
    jarvis_bad["sections"]["jarvis"]["error"] = "Нет файла settings.json"
    batch = service.evaluate_snapshot(jarvis_bad)
    assert [item["category"] for item in batch] == ["jarvis"]
    created.extend(batch)
    batch = service.evaluate_snapshot(clone_snapshot(snapshot))
    assert [item["category"] for item in batch] == ["jarvis"]
    created.extend(batch)

    disp_service = clone_snapshot(snapshot)
    disp_service["sections"]["dispatcher"]["service_state"] = "inactive"
    batch = service.evaluate_snapshot(disp_service)
    assert [item["title"] for item in batch] == ["Диспетчер недоступен"]
    created.extend(batch)
    batch = service.evaluate_snapshot(clone_snapshot(snapshot))
    assert [item["title"] for item in batch] == ["Диспетчер восстановлен"]
    created.extend(batch)

    disp_source = clone_snapshot(snapshot)
    disp_source["sections"]["dispatcher"]["error"] = "Файл статуса не найден"
    batch = service.evaluate_snapshot(disp_source)
    assert [item["title"] for item in batch] == ["Ошибка диспетчера"]
    created.extend(batch)
    batch = service.evaluate_snapshot(clone_snapshot(snapshot))
    assert [item["title"] for item in batch] == ["Ошибка диспетчера устранена"]
    created.extend(batch)

    disp_errors = clone_snapshot(snapshot)
    section = disp_errors["sections"]["dispatcher"]
    section["error_count"] = 1
    section["last_error"] = {"text": "таймаут YouTrack", "at": 1}
    section["network_error_count"] = 1
    section["last_network_error"] = {"text": "SSL EOF", "at": 2}
    section["consecutive_poll_failures"] = 2
    section["last_job"] = {
        "issue": "WR-6",
        "role": "developer",
        "outcome": "error",
        "finished_at": 2000,
    }
    batch = service.evaluate_snapshot(disp_errors)
    assert {item["title"] for item in batch} == {
        "Ошибка диспетчера",
        "Сетевой обрыв диспетчера",
        "Сбои опроса диспетчера",
        "Запуск агента завершился с ошибкой",
    }
    created.extend(batch)
    batch = service.evaluate_snapshot(clone_snapshot(snapshot))
    assert {item["title"] for item in batch} == {
        "Связь диспетчера восстановлена",
        "Следующий запуск агента успешен",
    }
    created.extend(batch)
    return created


def test_observer_dedup_keys_survive_service_restart(tmp_path):
    h = Harness(tmp_path)
    first = _run_incident_cycle(h.service)
    restarted = NotificationService(h.db, clock=h.clock)
    second = _run_incident_cycle(restarted)
    assert len(second) == len(first)
    assert {item["event_id"] for item in first}.isdisjoint({item["event_id"] for item in second})


def test_dispatcher_error_counters_update_on_decrease(tmp_path):
    h = Harness(tmp_path)
    snapshot = healthy_snapshot()
    h.service.evaluate_snapshot(snapshot)

    high = clone_snapshot(snapshot)
    section = high["sections"]["dispatcher"]
    section["error_count"] = 3
    section["last_error"] = {"text": "старая ошибка", "at": 1}
    section["network_error_count"] = 3
    section["last_network_error"] = {"text": "старый сетевой сбой", "at": 1}
    created = h.service.evaluate_snapshot(high)
    assert {item["title"] for item in created} == {"Ошибка диспетчера", "Сетевой обрыв диспетчера"}

    # Частичное уменьшение счётчиков не даёт событий, но запоминается.
    lower = clone_snapshot(snapshot)
    section = lower["sections"]["dispatcher"]
    section["error_count"] = 1
    section["last_error"] = {"text": "промежуточная ошибка", "at": 2}
    section["network_error_count"] = 1
    section["last_network_error"] = {"text": "промежуточный сбой", "at": 2}
    assert h.service.evaluate_snapshot(lower) == []

    # Рост от нового меньшего значения снова уведомляет и берёт свежий текст ошибки.
    again = clone_snapshot(snapshot)
    section = again["sections"]["dispatcher"]
    section["error_count"] = 2
    section["last_error"] = {"text": "новая ошибка", "at": 3}
    section["network_error_count"] = 2
    section["last_network_error"] = {"text": "новый сетевой сбой", "at": 3}
    created = h.service.evaluate_snapshot(again)
    bodies = {item["title"]: item["body"] for item in created}
    assert set(bodies) == {"Ошибка диспетчера", "Сетевой обрыв диспетчера"}
    assert "новая ошибка" in bodies["Ошибка диспетчера"]
    assert "новый сетевой сбой" in bodies["Сетевой обрыв диспетчера"]

    # Сброс счётчиков и следующая ошибка с прежним номером тоже уведомляют.
    assert h.service.evaluate_snapshot(clone_snapshot(snapshot)) == []
    after_reset = clone_snapshot(snapshot)
    section = after_reset["sections"]["dispatcher"]
    section["error_count"] = 2
    section["last_error"] = {"text": "ошибка после сброса", "at": 4}
    section["network_error_count"] = 2
    section["last_network_error"] = {"text": "сбой после сброса", "at": 4}
    created = h.service.evaluate_snapshot(after_reset)
    bodies = {item["title"]: item["body"] for item in created}
    assert set(bodies) == {"Ошибка диспетчера", "Сетевой обрыв диспетчера"}
    assert "ошибка после сброса" in bodies["Ошибка диспетчера"]
    assert "сбой после сброса" in bodies["Сетевой обрыв диспетчера"]


def test_jarvis_service_failure_not_duplicated_in_jarvis_category(tmp_path):
    h = Harness(tmp_path)
    snapshot = healthy_snapshot()
    h.service.evaluate_snapshot(snapshot)

    down = clone_snapshot(snapshot)
    unit = service_item(down, "jarvis-voice")
    unit["active"] = False
    unit["state"] = "failed"
    unit["error"] = "failed"
    down["sections"]["jarvis"]["status"] = "error"
    down["sections"]["jarvis"]["error"] = "Сервис не активен (ошибка)"
    created = h.service.evaluate_snapshot(down)
    assert [(item["category"], item["kind"]) for item in created] == [("service", "alert")]
    recovered = h.service.evaluate_snapshot(clone_snapshot(snapshot))
    assert [(item["category"], item["kind"]) for item in recovered] == [("service", "recovery")]

    # Ошибка файлов состояния при работающем сервисе остаётся проблемой Джарвиса.
    state_error = clone_snapshot(snapshot)
    state_error["sections"]["jarvis"]["status"] = "error"
    state_error["sections"]["jarvis"]["error"] = "Нет файла settings.json"
    created = h.service.evaluate_snapshot(state_error)
    assert [(item["category"], item["kind"]) for item in created] == [("jarvis", "alert")]


def test_jarvis_section_error_then_service_down_no_false_recovery(tmp_path):
    h = Harness(tmp_path)
    snapshot = healthy_snapshot()
    h.service.evaluate_snapshot(snapshot)

    section_error = clone_snapshot(snapshot)
    section_error["sections"]["jarvis"]["status"] = "error"
    section_error["sections"]["jarvis"]["error"] = "Нет файла settings.json"
    created = h.service.evaluate_snapshot(section_error)
    assert [(item["category"], item["kind"]) for item in created] == [("jarvis", "alert")]

    # Падение jarvis-voice: событие только в service, состояние jarvis не меняется.
    service_down = clone_snapshot(section_error)
    unit = service_item(service_down, "jarvis-voice")
    unit["active"] = False
    unit["state"] = "failed"
    unit["error"] = "failed"
    created = h.service.evaluate_snapshot(service_down)
    assert [(item["category"], item["kind"]) for item in created] == [("service", "alert")]

    # Подъём сервиса при той же ошибке раздела: только recovery сервиса без «Джарвис восстановлен».
    created = h.service.evaluate_snapshot(clone_snapshot(section_error))
    assert [(item["category"], item["kind"]) for item in created] == [("service", "recovery")]

    created = h.service.evaluate_snapshot(clone_snapshot(snapshot))
    assert [(item["category"], item["kind"]) for item in created] == [("jarvis", "recovery")]


def test_device_hub_latest_connection_and_lock_cleanup():
    hub = DeviceHub()
    loop = asyncio.new_event_loop()
    try:
        first = DeviceConnection(1, loop)
        second = DeviceConnection(1, loop)
        hub.register(first)
        assert hub.is_current(first)
        lock = hub.delivery_lock(1)
        hub.register(second)
        assert hub.is_current(second)
        assert not hub.is_current(first)
        assert hub.delivery_lock(1) is lock
        hub.unregister(second)
        assert hub.is_current(first)
        assert hub.delivery_lock(1) is lock
        hub.unregister(first)
        assert not hub.is_current(first)
        assert hub.delivery_lock(1) is not lock
    finally:
        loop.close()


def test_device_hub_unregister_wakes_previous_connection():
    async def scenario() -> None:
        hub = DeviceHub()
        loop = asyncio.get_running_loop()
        first = DeviceConnection(1, loop)
        second = DeviceConnection(1, loop)
        hub.register(first)
        hub.register(second)

        hub.unregister(second)
        assert hub.is_current(first)
        assert await asyncio.wait_for(first.queue.get(), timeout=0.5) is None

        # Закрытие не-актуального сокета не будит текущий лишний раз.
        third = DeviceConnection(1, loop)
        hub.register(third)
        hub.unregister(first)
        assert hub.is_current(third)
        assert third.queue.empty()

    asyncio.run(scenario())


def test_evaluate_snapshot_subscription_tracks_each_opencode_go_account(tmp_path):
    h = Harness(tmp_path)
    snapshot = healthy_snapshot()
    snapshot["opencode_go"] = {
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
                        "key": "fiveHour",
                        "label": "За пять часов",
                        "used_percent": 10,
                        "remaining_percent": 90,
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
                        "key": "fiveHour",
                        "label": "За пять часов",
                        "used_percent": 10,
                        "remaining_percent": 90,
                        "exhausted": False,
                    }
                ],
                "note": None,
                "checked_at": "2026-12-29T10:00:00+00:00",
            },
        ],
    }
    assert h.service.evaluate_snapshot(snapshot) == []

    warned = clone_snapshot(snapshot)
    warned["opencode_go"]["accounts"][0]["meters"][0]["used_percent"] = 95
    created = h.service.evaluate_snapshot(warned)
    assert len(created) == 1
    assert created[0]["category"] == "subscription"
    assert created[0]["title"] == "Порог лимита подписки OpenCode Go (server-account)"

    exhausted = clone_snapshot(warned)
    exhausted["opencode_go"]["accounts"][1]["meters"][0]["used_percent"] = 100
    exhausted["opencode_go"]["accounts"][1]["meters"][0]["exhausted"] = True
    created = h.service.evaluate_snapshot(exhausted)
    assert len(created) == 1
    assert created[0]["title"] == "Лимит подписки OpenCode Go (laptop-account) исчерпан"
    assert created[0]["data"]["account"] == "laptop-account"

    recovered = clone_snapshot(snapshot)
    created = h.service.evaluate_snapshot(recovered)
    assert {item["category"] for item in created} == {"subscription"}
    assert {item["kind"] for item in created} == {"recovery"}
    assert {item["title"] for item in created} == {
        "Лимит подписки OpenCode Go снизился (server-account)",
        "Лимит подписки OpenCode Go снизился (laptop-account)",
    }
