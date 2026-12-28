"""Исполнение разрешённых действий сервера: сервисы systemd, логи, уборка, перезагрузка."""

from __future__ import annotations

import logging
import subprocess
import time
from collections.abc import Callable
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any

from .cleanup import cleanup_trash, format_size_ru, outcome_details
from .inspector import CommandResult, run_command

logger = logging.getLogger(__name__)

ALLOWED_UNITS: dict[str, str] = {
    "youtrack-dispatcher": "Диспетчер YouTrack",
    "jarvis-voice": "Джарвис",
    "opencode-server": "Экземпляр OpenCode (kate)",
    "opencode-server-stepan": "Экземпляр OpenCode (stepan)",
    "opentunnel-default": "OpenTunnel",
}
# Панель не может сама себя остановить или запустить, но перезапуск разрешён:
# systemctl --no-block ставит задачу в systemd и возвращается до остановки процесса панели.
RESTART_ONLY_UNITS: dict[str, str] = {
    "whisperrig": "WhisperRig",
}
CONTROL_UNITS: dict[str, str] = {**ALLOWED_UNITS, **RESTART_ONLY_UNITS}
SERVICE_ACTIONS = ("start", "stop", "restart")
SERVICE_ACTION_LABELS = {
    "start": "Запустить",
    "stop": "Остановить",
    "restart": "Перезапустить",
}
MAX_LOG_LINES = 1000
REBOOT_DELAY_SECONDS = 12
# Диспетчер при остановке ждёт завершения активного job (TimeoutStopSec=3700).
SERVICE_STOP_TIMEOUT_SECONDS = 600
SERVICE_ACTION_TIMEOUT_SECONDS = 30


@dataclass(frozen=True)
class ControlResult:
    ok: bool
    message: str
    details: dict[str, Any] = field(default_factory=dict)


class ServiceControl:
    """Фиксированные команды без произвольного shell: только whitelisted-юниты."""

    def __init__(
        self,
        *,
        run: Callable[..., CommandResult] = run_command,
        home: Path | None = None,
        tmp_root: Path | None = None,
        clock: Callable[[], float] = time.time,
        has_pnpm: bool | None = None,
    ) -> None:
        self._run = run
        self._home = home
        self._tmp_root = tmp_root
        self._clock = clock
        self._has_pnpm = has_pnpm

    @staticmethod
    def _detail(result: CommandResult) -> str:
        text = (result.stderr or "").strip() or (result.stdout or "").strip()
        if not text:
            return f"код {result.returncode}"
        return text.splitlines()[-1][:300]

    def service(self, action: str, unit: str) -> ControlResult:
        if action not in SERVICE_ACTIONS:
            raise ValueError("Недопустимое действие над сервисом")
        if unit not in CONTROL_UNITS:
            raise ValueError("Сервис не входит в белый список")
        if unit in RESTART_ONLY_UNITS and action != "restart":
            raise ValueError("Для этого сервиса разрешён только перезапуск")
        # Не ждём завершения job systemd: stop/restart могут ждать активный job
        # (например, диспетчер — до часа), а запрос панели не должен висеть и давать ложный таймаут.
        args = ["systemctl", "--user", "--no-block", action, f"{unit}.service"]
        if unit in RESTART_ONLY_UNITS and action == "restart":
            # Запускаем перезапуск отдельным transient-таймером: дочерний systemctl
            # не должен погибнуть вместе с останавливаемым процессом панели, а ответ
            # и запись аудита успевают завершиться до остановки сервиса.
            args = [
                "systemd-run",
                "--user",
                "--on-active=1",
                "--collect",
                f"--unit=whisperrig-restart-{int(self._clock())}",
                "/usr/bin/systemctl",
                "--user",
                "--no-block",
                "restart",
                f"{unit}.service",
            ]
        timeout = SERVICE_STOP_TIMEOUT_SECONDS if action == "stop" else SERVICE_ACTION_TIMEOUT_SECONDS
        try:
            result = self._run(args, timeout=timeout)
        except subprocess.TimeoutExpired:
            if action == "stop":
                logger.warning("Остановка %s продолжается после %s с", unit, timeout)
                return ControlResult(
                    True,
                    f"Остановка продолжается: {CONTROL_UNITS[unit]}. "
                    "Если выполняется задача, дождитесь её завершения",
                    {"unit": unit, "service_action": action, "in_progress": True},
                )
            logger.warning("Действие %s над %s: TimeoutExpired", action, unit)
            return ControlResult(
                False,
                "Не удалось выполнить команду systemctl",
                {"unit": unit, "service_action": action},
            )
        except Exception as exc:  # noqa: BLE001 - systemctl может отсутствовать
            logger.warning("Действие %s над %s: %s", action, unit, type(exc).__name__)
            return ControlResult(
                False,
                "Не удалось выполнить команду systemctl",
                {"unit": unit, "service_action": action},
            )
        if result.returncode != 0:
            return ControlResult(
                False,
                f"Не удалось выполнить действие: {self._detail(result)}",
                {"unit": unit, "service_action": action, "returncode": result.returncode},
            )
        queued = {
            "start": "Команда запуска отправлена",
            "stop": "Команда остановки отправлена",
            "restart": "Команда перезапуска отправлена",
        }
        return ControlResult(
            True,
            f"{queued[action]}: {CONTROL_UNITS[unit]}",
            {"unit": unit, "service_action": action},
        )

    def logs(self, unit: str, lines: int) -> dict[str, Any]:
        if unit not in ALLOWED_UNITS:
            raise ValueError("Сервис не входит в белый список")
        if not 1 <= lines <= MAX_LOG_LINES:
            raise ValueError("Некорректное число строк логов")
        args = [
            "journalctl",
            "--user",
            "-u",
            f"{unit}.service",
            "-n",
            str(lines),
            "--no-pager",
            "-o",
            "short-iso",
        ]
        try:
            result = self._run(args, timeout=10)
        except Exception as exc:  # noqa: BLE001
            logger.warning("Чтение логов %s: %s", unit, type(exc).__name__)
            return {"unit": unit, "lines": [], "error": "Не удалось выполнить journalctl"}
        if result.returncode != 0:
            return {"unit": unit, "lines": [], "error": f"journalctl: {self._detail(result)}"}
        return {
            "unit": unit,
            "lines": [line for line in result.stdout.splitlines()],
            "error": None,
        }

    def cleanup(self) -> ControlResult:
        home = self._home if self._home is not None else Path.home()
        tmp_root = self._tmp_root if self._tmp_root is not None else Path("/tmp")
        try:
            outcome = cleanup_trash(
                home=home,
                tmp_root=tmp_root,
                now=self._clock(),
                run=self._run,
                has_pnpm=self._has_pnpm,
            )
        except Exception:  # noqa: BLE001 - неожиданная ошибка уборки
            logger.exception("Уборка мусора завершилась ошибкой")
            return ControlResult(False, "Не удалось выполнить уборку мусора", {})
        message = f"Очищено: {format_size_ru(outcome.freed_bytes)}"
        if outcome.errors:
            message += f" (замечаний: {len(outcome.errors)})"
        return ControlResult(True, message, outcome_details(outcome))

    def reboot(self) -> ControlResult:
        unit = f"whisperrig-reboot-{int(self._clock())}"
        args = [
            "systemd-run",
            "--user",
            f"--on-active={REBOOT_DELAY_SECONDS}",
            "--collect",
            f"--unit={unit}",
            "/usr/bin/systemctl",
            "--no-block",
            "reboot",
        ]
        try:
            result = self._run(args, timeout=5)
        except Exception as exc:  # noqa: BLE001
            logger.warning("Планирование перезагрузки: %s", type(exc).__name__)
            return ControlResult(False, "Не удалось запланировать перезагрузку сервера", {})
        if result.returncode != 0:
            return ControlResult(
                False,
                f"Не удалось запланировать перезагрузку: {self._detail(result)}",
                {"returncode": result.returncode},
            )
        return ControlResult(
            True,
            f"Перезагрузка запланирована через {REBOOT_DELAY_SECONDS} секунд",
            {"delay_seconds": REBOOT_DELAY_SECONDS},
        )
