"""Адаптер Docker: список контейнеров, логи и разрешённые действия."""

from __future__ import annotations

import logging
import re
from collections.abc import Callable
from typing import Any

from .control import ControlResult
from .inspector import CommandResult, run_command

logger = logging.getLogger(__name__)

DOCKER_ACTIONS = ("start", "stop", "restart")
MAX_LOG_LINES = 1000
CONTAINER_NAME_RE = re.compile(r"^[A-Za-z0-9][A-Za-z0-9_.-]*$")
PS_FORMAT = "{{.Names}}|{{.Image}}|{{.State}}|{{.Status}}|{{.Ports}}"


def is_valid_container_name(name: str) -> bool:
    return bool(CONTAINER_NAME_RE.fullmatch(name))


def parse_health(status: str) -> str | None:
    if "(healthy)" in status:
        return "healthy"
    if "(unhealthy)" in status:
        return "unhealthy"
    if "(health: starting)" in status:
        return "starting"
    return None


def parse_containers(stdout: str) -> list[dict[str, Any]]:
    containers: list[dict[str, Any]] = []
    for line in stdout.splitlines():
        if not line.strip():
            continue
        parts = line.split("|", 4)
        if len(parts) < 4:
            continue
        name, image, state, status = (part.strip() for part in parts[:4])
        if not name:
            continue
        ports = parts[4].strip() if len(parts) > 4 else ""
        containers.append(
            {
                "name": name,
                "image": image,
                "state": state,
                "status": status,
                "health": parse_health(status),
                "ports": ports,
            }
        )
    containers.sort(key=lambda item: item["name"].lower())
    return containers


class DockerControl:
    """Вызовы Docker CLI с фиксированными аргументами и проверкой имён контейнеров."""

    def __init__(self, *, run: Callable[..., CommandResult] = run_command) -> None:
        self._run = run

    @staticmethod
    def _detail(result: CommandResult) -> str:
        text = (result.stderr or "").strip() or (result.stdout or "").strip()
        if not text:
            return f"код {result.returncode}"
        return text.splitlines()[-1][:300]

    def containers(self) -> dict[str, Any]:
        try:
            result = self._run(
                ["docker", "ps", "-a", "--no-trunc", "--format", PS_FORMAT],
                timeout=5.0,
            )
        except Exception as exc:  # noqa: BLE001 - docker может отсутствовать
            logger.warning("Список контейнеров Docker: %s", type(exc).__name__)
            return {
                "error": f"Docker недоступен: {type(exc).__name__}",
                "containers": [],
            }
        if result.returncode != 0:
            return {
                "error": f"Docker недоступен: {self._detail(result)}",
                "containers": [],
            }
        return {"error": None, "containers": parse_containers(result.stdout)}

    def logs(self, container: str, lines: int) -> dict[str, Any]:
        if not is_valid_container_name(container):
            raise ValueError("Недопустимое имя контейнера")
        if not 1 <= lines <= MAX_LOG_LINES:
            raise ValueError("Некорректное число строк логов")
        args = ["docker", "logs", "--tail", str(lines), container]
        try:
            result = self._run(args, timeout=10.0)
        except Exception as exc:  # noqa: BLE001
            logger.warning("Логи контейнера %s: %s", container, type(exc).__name__)
            return {
                "container": container,
                "lines": [],
                "error": "Не удалось выполнить docker logs",
            }
        if result.returncode != 0:
            return {
                "container": container,
                "lines": [],
                "error": f"docker logs: {self._detail(result)}",
            }
        # docker logs пишет stdout и stderr контейнера в разные потоки процесса.
        output = [*result.stdout.splitlines(), *result.stderr.splitlines()]
        return {"container": container, "lines": output, "error": None}

    def action(self, action: str, container: str) -> ControlResult:
        if action not in DOCKER_ACTIONS:
            raise ValueError("Недопустимое действие над контейнером")
        if not is_valid_container_name(container):
            raise ValueError("Недопустимое имя контейнера")
        details: dict[str, Any] = {"container": container, "container_action": action}
        try:
            result = self._run(["docker", action, container], timeout=30.0)
        except Exception as exc:  # noqa: BLE001
            logger.warning("Действие %s над контейнером %s: %s", action, container, type(exc).__name__)
            return ControlResult(False, "Не удалось выполнить команду docker", details)
        if result.returncode != 0:
            return ControlResult(
                False,
                f"Не удалось выполнить действие: {self._detail(result)}",
                {**details, "returncode": result.returncode},
            )
        past = {
            "start": "Контейнер запущен",
            "stop": "Контейнер остановлен",
            "restart": "Контейнер перезапущен",
        }
        return ControlResult(True, f"{past[action]}: {container}", details)
