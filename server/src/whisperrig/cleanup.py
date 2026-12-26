"""Уборка мусора по закрытому белому списку (тот же, что cleanup.py Джарвиса).

Никаких произвольных путей: удаляются только перечисленные ниже каталоги и
записи, а временные файлы — только старше 7 суток.
"""

from __future__ import annotations

import contextlib
import logging
import os
import re
import shutil
import time
from collections.abc import Callable
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any

from .inspector import CommandResult, run_command

logger = logging.getLogger(__name__)

AGE_SECONDS = 7 * 86400
TEST_PREFIXES = ("modesmith-test-", "cca-web-smoke-")


@dataclass(frozen=True)
class CleanupOutcome:
    freed_bytes: int
    steps: dict[str, int] = field(default_factory=dict)
    errors: list[str] = field(default_factory=list)


def format_size_ru(nbytes: int) -> str:
    if nbytes < 1024:
        return f"{nbytes} Б"
    if nbytes < 1024**2:
        return f"{nbytes / 1024:.1f} КиБ"
    if nbytes < 1024**3:
        return f"{nbytes / 1024**2:.1f} МиБ"
    return f"{nbytes / 1024**3:.2f} ГиБ"


def _size_bytes(path: Path) -> int:
    try:
        st = os.lstat(path)
    except OSError:
        return 0
    if path.is_symlink() or not path.is_dir():
        return int(st.st_size)
    total = 0
    for root, dirs, files in os.walk(path, followlinks=False):
        for name in files + dirs:
            current = os.path.join(root, name)
            try:
                item = os.lstat(current)
                if not os.path.islink(current):
                    total += int(item.st_size)
            except OSError:
                pass
    return total


def _latest_mtime(path: Path) -> float:
    try:
        latest = os.lstat(path).st_mtime
    except OSError:
        return 0.0
    if path.is_symlink() or not path.is_dir():
        return latest
    for root, dirs, files in os.walk(path, followlinks=False):
        for name in files + dirs:
            current = os.path.join(root, name)
            with contextlib.suppress(OSError):
                latest = max(latest, os.lstat(current).st_mtime)
    return latest


def _delete_path(path: Path) -> int:
    before = _size_bytes(path)
    try:
        if path.is_symlink() or not path.is_dir():
            path.unlink(missing_ok=True)
        else:
            shutil.rmtree(path)
        return before
    except OSError as exc:
        logger.warning("Уборка: не удалось удалить %s: %s", path, type(exc).__name__)
        after = _size_bytes(path) if path.exists() else 0
        return max(0, before - after)


def _clean_contents(directory: Path, *, min_age: float | None = None, now: float) -> int:
    if not directory.exists() or directory.is_symlink() or not directory.is_dir():
        return 0
    total = 0
    try:
        children = list(directory.iterdir())
    except OSError as exc:
        logger.warning("Уборка: нет доступа к %s: %s", directory, type(exc).__name__)
        return 0
    for child in children:
        try:
            if min_age is not None and _latest_mtime(child) >= now - min_age:
                continue
        except OSError:
            continue
        total += _delete_path(child)
    return total


def _clean_temp(tmp_root: Path, now: float) -> int:
    total = _clean_contents(tmp_root / "opencode", min_age=AGE_SECONDS, now=now)
    try:
        entries = list(tmp_root.iterdir())
    except OSError:
        entries = []
    for entry in entries:
        if not entry.name.lower().startswith(TEST_PREFIXES):
            continue
        try:
            if _latest_mtime(entry) >= now - AGE_SECONDS:
                continue
        except OSError:
            continue
        total += _delete_path(entry)
    return total


def _parse_docker_size(text: str) -> int:
    match = re.search(r"(?im)Total reclaimed space:\s*([0-9]+(?:[.,][0-9]+)?)\s*([kKMGTP]?B)", text)
    if not match:
        return 0
    value = float(match.group(1).replace(",", "."))
    unit = match.group(2).upper()
    factor = {
        "B": 1,
        "KB": 1024,
        "MB": 1024**2,
        "GB": 1024**3,
        "TB": 1024**4,
        "PB": 1024**5,
    }.get(unit, 1)
    return int(value * factor)


def _docker_prune(run: Callable[..., CommandResult], errors: list[str]) -> int:
    total = 0
    for command in (
        ["docker", "builder", "prune", "-af"],
        ["docker", "image", "prune", "-af"],
    ):
        try:
            result = run(command, timeout=180)
        except Exception as exc:  # noqa: BLE001 - команда может отсутствовать
            errors.append(f"{' '.join(command)}: {type(exc).__name__}")
            logger.warning("Уборка: %s не выполнен: %s", " ".join(command), type(exc).__name__)
            continue
        if result.returncode != 0:
            detail = result.stderr.strip().splitlines()[-1] if result.stderr.strip() else ""
            errors.append(f"{' '.join(command)}: код {result.returncode}")
            logger.warning(
                "Уборка: %s завершился с кодом %s: %s",
                " ".join(command),
                result.returncode,
                detail[:200],
            )
            continue
        reclaimed = _parse_docker_size(result.stdout or "")
        total += reclaimed
    return total


def _pnpm_cleanup(
    home: Path,
    *,
    now: float,
    has_pnpm: bool,
    run: Callable[..., CommandResult],
    errors: list[str],
) -> int:
    total = 0
    cache_dir = home / ".cache" / "pnpm"
    store_dir = home / ".local" / "share" / "pnpm" / "store"
    if store_dir.exists() and not store_dir.is_symlink() and store_dir.is_dir():
        if has_pnpm:
            before = _size_bytes(store_dir)
            try:
                run(["pnpm", "store", "prune"], timeout=120)
            except Exception as exc:  # noqa: BLE001
                errors.append(f"pnpm store prune: {type(exc).__name__}")
                logger.warning("Уборка: pnpm store prune не выполнен: %s", type(exc).__name__)
            after = _size_bytes(store_dir)
            total += max(0, before - after)
        else:
            total += _clean_contents(store_dir, now=now)
    total += _clean_contents(cache_dir, now=now)
    return total


def cleanup_trash(
    *,
    home: Path,
    tmp_root: Path,
    now: float,
    run: Callable[..., CommandResult] = run_command,
    has_pnpm: bool | None = None,
) -> CleanupOutcome:
    """Чистит только согласованный белый список; возвращает освобождённые байты."""
    pnpm_available = shutil.which("pnpm") is not None if has_pnpm is None else has_pnpm
    total = 0
    steps: dict[str, int] = {}
    errors: list[str] = []

    def safe_step(name: str, action: Callable[[], int]) -> None:
        try:
            got = action()
        except Exception as exc:  # noqa: BLE001 - шаг уборки не должен ронять остальные
            errors.append(f"{name}: {type(exc).__name__}")
            logger.warning("Уборка: шаг %s не выполнен: %s", name, type(exc).__name__)
            got = 0
        steps[name] = got

    safe_step("tmp", lambda: _clean_temp(tmp_root, now))
    safe_step(
        "npm",
        lambda: (
            _clean_contents(home / ".npm" / "_cacache", now=now)
            + _clean_contents(home / ".npm" / "_npx", now=now)
        ),
    )
    safe_step(
        "pnpm",
        lambda: _pnpm_cleanup(home, now=now, has_pnpm=pnpm_available, run=run, errors=errors),
    )
    safe_step("pip", lambda: _clean_contents(home / ".cache" / "pip", now=now))
    safe_step("uv", lambda: _clean_contents(home / ".cache" / "uv", now=now))
    safe_step("thumbnails", lambda: _clean_contents(home / ".cache" / "thumbnails", now=now))
    safe_step(
        "trash",
        lambda: (
            _clean_contents(home / ".local" / "share" / "Trash" / "files", now=now)
            + _clean_contents(home / ".local" / "share" / "Trash" / "info", now=now)
        ),
    )
    safe_step("firefox", lambda: _clean_contents(home / ".cache" / "mozilla", now=now))
    safe_step("docker", lambda: _docker_prune(run, errors))
    total = sum(steps.values())
    return CleanupOutcome(freed_bytes=total, steps=steps, errors=errors)


def cleanup_trash_for_default_paths(
    *,
    home: Path | None = None,
    tmp_root: Path | None = None,
    now: float | None = None,
    run: Callable[..., CommandResult] = run_command,
    has_pnpm: bool | None = None,
) -> CleanupOutcome:
    return cleanup_trash(
        home=Path.home() if home is None else home,
        tmp_root=Path("/tmp") if tmp_root is None else tmp_root,
        now=time.time() if now is None else now,
        run=run,
        has_pnpm=has_pnpm,
    )


def outcome_details(outcome: CleanupOutcome) -> dict[str, Any]:
    return {
        "freed_bytes": outcome.freed_bytes,
        "steps": outcome.steps,
        "errors": outcome.errors[:10],
    }
