"""Чтение статуса диспетчера YouTrack: status.json, state.json, status.py и логи запусков."""

from __future__ import annotations

import json
import logging
import os
import re
import threading
import time
from collections import Counter
from collections.abc import Callable
from dataclasses import dataclass
from datetime import UTC, datetime
from pathlib import Path
from typing import Any

from .inspector import CommandResult, now_iso, run_command, service_deactivation_details

logger = logging.getLogger(__name__)

DISPATCHER_UNIT = "youtrack-dispatcher"
DISPATCHER_LABEL = "Диспетчер YouTrack"
DEFAULT_STATE_DIR = Path("~/.local/state/youtrack-dispatcher")
DEFAULT_STATUS_SCRIPT = Path("~/opencode-dispatcher/status.py")
DEFAULT_ACTIVITY_FILE = DEFAULT_STATE_DIR / "project_activity.json"
MAX_LOG_LINES = 1000
MAX_LOG_LIST = 100
RECENT_JOBS_LIMIT = 8
JOB_HEADER_BYTES = 8192
JOB_TAIL_BYTES = 16384
MAX_TAIL_BYTES = 4 * 1024 * 1024
TAIL_CHUNK_BYTES = 64 * 1024
LOG_NAME_RE = re.compile(r"^[A-Za-z0-9][A-Za-z0-9._-]{0,180}\.log$")
LOG_META_RE = re.compile(r"^[0-9]{8}-[0-9]{6}-([A-Za-z]+-[0-9]+)-([A-Za-z0-9_]+)\.log$")
STARTED_RE = re.compile(r"^STARTED:\s*(\S+)")
AGENT_RE = re.compile(r"^AGENT:\s*(.+)$")
USER_RE = re.compile(r"^Исполнитель:\s*(.+)$")
END_RE = re.compile(r"^=== END rc=(-?\d+)\s+timed_out=(True|False)")
# Служебные метки Magic Context (§12§) в тексте логов не показываем в UI и не отдаём API.
MAGIC_CONTEXT_RE = re.compile(r"§\d+§[ \t]?")


class DispatcherLogError(Exception):
    def __init__(self, status_code: int, code: str, message: str, reason: str) -> None:
        super().__init__(message)
        self.status_code = status_code
        self.code = code
        self.message = message
        self.reason = reason


class DispatcherActivityError(Exception):
    def __init__(self, status_code: int, code: str, message: str) -> None:
        super().__init__(message)
        self.status_code = status_code
        self.code = code
        self.message = message


@dataclass
class DispatcherSources:
    status_file: Path = DEFAULT_STATE_DIR / "status.json"
    state_file: Path = DEFAULT_STATE_DIR / "state.json"
    runs_dir: Path = DEFAULT_STATE_DIR / "runs"
    status_script: Path = DEFAULT_STATUS_SCRIPT
    activity_file: Path = DEFAULT_ACTIVITY_FILE
    python_bin: str = "/usr/bin/python3"
    run_command: Callable[..., CommandResult] = run_command
    clock: Callable[[], float] = time.time

    def __post_init__(self) -> None:
        for name in ("status_file", "state_file", "runs_dir", "status_script", "activity_file"):
            setattr(self, name, Path(str(getattr(self, name))).expanduser())


def is_valid_log_name(name: str) -> bool:
    return isinstance(name, str) and bool(LOG_NAME_RE.fullmatch(name)) and ".." not in name


def strip_magic_context(text: str) -> str:
    return MAGIC_CONTEXT_RE.sub("", text)


def _clean_text(value: Any, limit: int = 500) -> str | None:
    if not isinstance(value, str):
        return None
    text = value.strip()
    return text[:limit] if text else None


def _pick_number(value: Any) -> int | float | None:
    if isinstance(value, bool) or not isinstance(value, (int, float)):
        return None
    return value


def _pick_ms(value: Any) -> int | None:
    if isinstance(value, bool) or not isinstance(value, (int, float)):
        return None
    return int(value)


def _pick_nonneg_int(value: Any) -> int:
    if isinstance(value, bool) or not isinstance(value, int) or value < 0:
        return 0
    return value


def _parse_iso_ms(value: Any) -> int | None:
    if not isinstance(value, str) or not value.strip():
        return None
    try:
        parsed = datetime.fromisoformat(value.strip())
    except ValueError:
        return None
    if parsed.tzinfo is None:
        parsed = parsed.astimezone()
    return int(parsed.timestamp() * 1000)


def _filename_start_ms(name: str) -> int | None:
    try:
        parsed = datetime.strptime(name[:15], "%Y%m%d-%H%M%S")
    except ValueError:
        return None
    return int(parsed.astimezone().timestamp() * 1000)


def _pick_error(value: Any) -> dict[str, Any] | None:
    if isinstance(value, str):
        text = _clean_text(value)
        return {"text": text} if text else None
    if not isinstance(value, dict):
        return None
    item: dict[str, Any] = {}
    text = _clean_text(value.get("text"))
    if text:
        item["text"] = text
    at = _pick_ms(value.get("at"))
    if at is not None:
        item["at"] = at
    return item or None


def _pick_errors(value: Any) -> list[dict[str, Any]]:
    if not isinstance(value, list):
        return []
    items = [item for item in (_pick_error(entry) for entry in value) if item is not None]
    return items[-10:]


def _pick_action(value: Any) -> dict[str, Any] | None:
    if not isinstance(value, dict):
        return None
    item: dict[str, Any] = {}
    text = _clean_text(value.get("text"))
    if text:
        item["text"] = text
    at = _pick_ms(value.get("at"))
    if at is not None:
        item["at"] = at
    project = _clean_text(value.get("project"), 100)
    if project:
        item["project"] = project
    return item or None


def _pick_actions(value: Any) -> list[dict[str, Any]]:
    if not isinstance(value, list):
        return []
    items = [item for item in (_pick_action(entry) for entry in value) if item is not None]
    return items[-20:]


def _parse_activity_projects(raw: Any) -> dict[str, bool]:
    """Разбирает project_activity.json или project_activity из status.json в словарь флагов."""
    if not isinstance(raw, dict):
        return {}
    projects = raw.get("projects")
    if not isinstance(projects, dict):
        projects = raw if "projects" not in raw and "version" not in raw else {}
    result: dict[str, bool] = {}
    for name, value in projects.items():
        if not isinstance(name, str) or not name.strip():
            continue
        key = name.strip()
        if isinstance(value, bool):
            result[key] = value
        elif isinstance(value, dict) and isinstance(value.get("enabled"), bool):
            result[key] = value["enabled"]
        elif isinstance(value, str):
            result[key] = value.strip().lower() not in ("0", "false", "off", "no", "выкл", "выключено")
    return result


def _write_activity_file(path: Path, projects: dict[str, bool]) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    payload = {
        "version": 1,
        "projects": {str(name): bool(enabled) for name, enabled in sorted(projects.items())},
    }
    tmp = path.with_name(f".{path.name}.tmp.{os.getpid()}.{threading.get_ident()}")
    try:
        tmp.write_text(json.dumps(payload, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
        os.replace(tmp, path)
    finally:
        if tmp.exists():
            tmp.unlink()


class DispatcherService:
    def __init__(
        self,
        sources: DispatcherSources | None = None,
        *,
        cache_ttl: float = 5.0,
    ) -> None:
        self.sources = sources or DispatcherSources()
        self._status_cache_ttl = max(0.0, float(cache_ttl))
        self._status_cache: tuple[float, dict[str, Any]] | None = None
        self._status_lock = threading.Lock()

    @staticmethod
    def _read_json(path: Path, kind: str, missing: str) -> tuple[dict[str, Any] | None, str | None]:
        noun = "статус" if kind == "status" else "состояние"
        invalid_prefix = "Некорректный" if kind == "status" else "Некорректное"
        try:
            raw = json.loads(path.read_text(encoding="utf-8"))
        except FileNotFoundError:
            return None, missing
        except OSError, ValueError, UnicodeDecodeError:
            return None, f"Не удалось прочитать {noun} диспетчера"
        if not isinstance(raw, dict):
            return None, f"{invalid_prefix} {noun} диспетчера"
        return raw, None

    def _run_status_script(self) -> tuple[dict[str, Any] | None, str | None]:
        script = self.sources.status_script
        if not script.is_file():
            return None, "Скрипт status.py диспетчера не найден"
        args = [self.sources.python_bin, str(script), "--json"]
        try:
            result = self.sources.run_command(args, timeout=5.0)
        except Exception as exc:  # noqa: BLE001 - внешний скрипт может отсутствовать или зависнуть
            logger.warning("status.py диспетчера: %s", type(exc).__name__)
            return None, "Не удалось получить статус процессов диспетчера"
        if result.returncode != 0:
            return None, "status.py диспетчера завершился с ошибкой"
        try:
            data = json.loads(result.stdout)
        except ValueError:
            return None, "status.py диспетчера вернул некорректный JSON"
        if not isinstance(data, dict):
            return None, "status.py диспетчера вернул некорректный JSON"
        return data, None

    def _service_state(
        self,
        status_py: dict[str, Any] | None,
        warnings: list[str],
    ) -> dict[str, Any]:
        state: str | None = None
        main_pid: str | None = None
        if isinstance(status_py, dict):
            service = status_py.get("service")
            if isinstance(service, dict):
                state = _clean_text(service.get("active"), 40)
                pid = service.get("main_pid")
                if isinstance(pid, str) and pid.strip():
                    main_pid = pid.strip()
                elif isinstance(pid, int) and not isinstance(pid, bool) and pid > 0:
                    main_pid = str(pid)
        if state is None:
            try:
                result = self.sources.run_command(
                    ["systemctl", "--user", "is-active", f"{DISPATCHER_UNIT}.service"],
                    timeout=2.0,
                )
            except Exception as exc:  # noqa: BLE001
                logger.warning("Проверка сервиса %s: %s", DISPATCHER_UNIT, type(exc).__name__)
                warnings.append("Не удалось проверить сервис диспетчера")
            else:
                state = _clean_text(result.stdout, 40)
        remaining_processes: int | None = None
        if state == "deactivating":
            main_pid_value, remaining_processes = service_deactivation_details(
                DISPATCHER_UNIT, self.sources.run_command
            )
            if main_pid_value is not None:
                main_pid = str(main_pid_value) if main_pid_value > 0 else None
        elif main_pid == "0":
            main_pid = None
        return {
            "unit": DISPATCHER_UNIT,
            "label": DISPATCHER_LABEL,
            "state": state,
            "active": state == "active",
            "main_pid": main_pid,
            "remaining_processes": remaining_processes,
        }

    def _log_meta(self, path: Path) -> dict[str, Any] | None:
        try:
            stat = path.stat()
        except OSError:
            return None
        match = LOG_META_RE.fullmatch(path.name)
        return {
            "name": path.name,
            "size_bytes": stat.st_size,
            "size_kb": round(stat.st_size / 1024, 1),
            "modified_at": datetime.fromtimestamp(stat.st_mtime, UTC).isoformat(timespec="seconds"),
            "issue": match.group(1) if match else None,
            "role": match.group(2) if match else None,
        }

    def _collect_logs(self, limit: int) -> tuple[list[dict[str, Any]], int]:
        entries = list(self.sources.runs_dir.iterdir())
        logs: list[tuple[float, str, dict[str, Any]]] = []
        for path in entries:
            if not path.is_file() or not is_valid_log_name(path.name):
                continue
            try:
                mtime = path.stat().st_mtime
            except OSError:
                continue
            meta = self._log_meta(path)
            if meta is not None:
                logs.append((mtime, path.name, meta))
        logs.sort(key=lambda item: (item[0], item[1]), reverse=True)
        total = len(logs)
        return [item[2] for item in logs[:limit]], total

    def list_logs(self, limit: int = MAX_LOG_LIST) -> list[dict[str, Any]]:
        if limit <= 0 or not self.sources.runs_dir.is_dir():
            return []
        items, _total = self._collect_logs(limit)
        return items

    def logs(self, limit: int = MAX_LOG_LIST) -> dict[str, Any]:
        limit = max(1, min(int(limit), MAX_LOG_LIST))
        runs_dir = self.sources.runs_dir
        if not runs_dir.is_dir():
            return {
                "items": [],
                "total": 0,
                "limit": limit,
                "error": "Каталог логов запусков не найден",
            }
        try:
            items, total = self._collect_logs(limit)
        except OSError as exc:
            logger.warning("Список логов диспетчера: %s", type(exc).__name__)
            return {
                "items": [],
                "total": 0,
                "limit": limit,
                "error": f"Не удалось прочитать каталог логов: {type(exc).__name__}",
            }
        return {"items": items, "total": total, "limit": limit, "error": None}

    def _resolve_log(self, name: str) -> Path:
        if not is_valid_log_name(name):
            raise DispatcherLogError(
                403,
                "log_not_allowed",
                "Недопустимое имя лога запуска",
                "log_not_allowed",
            )
        base = self.sources.runs_dir.resolve()
        target = (base / name).resolve()
        if target.parent != base:
            raise DispatcherLogError(
                403,
                "log_not_allowed",
                "Недопустимое имя лога запуска",
                "log_not_allowed",
            )
        if not target.is_file():
            raise DispatcherLogError(404, "log_not_found", "Лог запуска не найден", "log_not_found")
        return target

    @staticmethod
    def _read_tail(path: Path, lines: int) -> tuple[list[str], int]:
        size = path.stat().st_size
        data = b""
        pos = size
        with path.open("rb") as handle:
            while pos > 0 and len(data) < MAX_TAIL_BYTES:
                step = min(TAIL_CHUNK_BYTES, pos)
                pos -= step
                handle.seek(pos)
                data = handle.read(step) + data
                if data.count(b"\n") > lines:
                    break
        text = data.decode("utf-8", errors="replace")
        result = text.splitlines()
        # Если прочитан хвост файла, первая строка может быть обрезана посередине.
        if pos > 0 and result:
            result = result[1:]
        return result[-lines:], size

    def read_log(self, name: str, lines: int = 200) -> dict[str, Any]:
        if not 1 <= lines <= MAX_LOG_LINES:
            raise ValueError("Некорректное число строк логов")
        path = self._resolve_log(name)
        try:
            tail, size = self._read_tail(path, lines)
        except OSError as exc:
            raise DispatcherLogError(
                503,
                "log_unavailable",
                "Не удалось прочитать лог запуска",
                "log_unavailable",
            ) from exc
        cleaned_lines = [strip_magic_context(line) for line in tail]
        return {"name": name, "lines": cleaned_lines, "error": None, "size_bytes": size}

    def _normalize_job(self, raw: dict[str, Any], *, last: bool = False) -> dict[str, Any] | None:
        issue = _clean_text(raw.get("issue"), 64)
        role = _clean_text(raw.get("role"), 32)
        if not issue and not role:
            return None
        job: dict[str, Any] = {
            "project": _clean_text(raw.get("project"), 100),
            "issue": issue,
            "role": role,
            "user": _clean_text(raw.get("user"), 64),
            "agent": _clean_text(raw.get("agent"), 100),
            "started_at": None if last else _pick_ms(raw.get("started_at")),
            "finished_at": _pick_ms(raw.get("finished_at")) if last else None,
            "outcome": _clean_text(raw.get("outcome"), 40) if last else None,
            "pid": None,
            "elapsed_seconds": None,
            "log_name": None,
            "log_size_kb": None,
        }
        return job

    @staticmethod
    def _find_log_for(
        issue: str | None,
        role: str | None,
        logs: list[dict[str, Any]],
    ) -> dict[str, Any] | None:
        if not issue or not role:
            return None
        suffix = f"-{issue}-{role}.log"
        for item in logs:
            if item.get("issue") == issue and item.get("role") == role:
                return item
            if isinstance(item.get("name"), str) and item["name"].endswith(suffix):
                return item
        return None

    @staticmethod
    def _log_from_file(raw_log: Any, logs: list[dict[str, Any]]) -> dict[str, Any] | None:
        if not isinstance(raw_log, str) or not raw_log.strip():
            return None
        name = Path(raw_log).name
        if not is_valid_log_name(name):
            return None
        for item in logs:
            if item.get("name") == name:
                return item
        return {"name": name, "size_kb": None}

    def _projects(
        self,
        raw_status: dict[str, Any] | None,
        raw_state: dict[str, Any] | None,
        activity: dict[str, bool] | None = None,
    ) -> list[dict[str, Any]]:
        names: list[str] = []
        status_projects = raw_status.get("projects") if raw_status else None
        if isinstance(status_projects, list):
            for name in status_projects:
                if isinstance(name, str) and name and name not in names:
                    names.append(name)
        state_projects = raw_state.get("projects") if raw_state else None
        if not isinstance(state_projects, dict):
            state_projects = {}
        for name in state_projects:
            if isinstance(name, str) and name and name not in names:
                names.append(name)
        result: list[dict[str, Any]] = []
        for name in names:
            project_state = state_projects.get(name)
            counts: Counter[str] = Counter()
            issues = project_state.get("issues") if isinstance(project_state, dict) else None
            if isinstance(issues, dict):
                for issue in issues.values():
                    if not isinstance(issue, dict):
                        continue
                    status_value = issue.get("last_status")
                    if isinstance(status_value, str) and status_value.strip():
                        counts[status_value.strip()] += 1
                    else:
                        counts["?"] += 1
            result.append(
                {
                    "name": name,
                    "counts": dict(counts),
                    "total": sum(counts.values()),
                    "enabled": bool((activity or {}).get(name, True)),
                }
            )
        return result

    @staticmethod
    def _issue_projects(raw_state: dict[str, Any] | None) -> dict[str, str]:
        mapping: dict[str, str] = {}
        state_projects = raw_state.get("projects") if raw_state else None
        if not isinstance(state_projects, dict):
            return mapping
        for name, project in state_projects.items():
            if not isinstance(name, str) or not name:
                continue
            issues = project.get("issues") if isinstance(project, dict) else None
            if not isinstance(issues, dict):
                continue
            for issue in issues.values():
                if not isinstance(issue, dict):
                    continue
                readable = _clean_text(issue.get("idReadable"), 64)
                if readable and readable not in mapping:
                    mapping[readable] = name
        return mapping

    def _parse_recent_job(
        self,
        meta: dict[str, Any],
        issue_projects: dict[str, str],
        last_job: dict[str, Any] | None,
    ) -> dict[str, Any] | None:
        name = meta.get("name")
        if not isinstance(name, str) or not is_valid_log_name(name):
            return None
        path = self.sources.runs_dir / name
        try:
            size = path.stat().st_size
            with path.open("rb") as handle:
                head = handle.read(JOB_HEADER_BYTES)
                if size > JOB_TAIL_BYTES:
                    handle.seek(size - JOB_TAIL_BYTES)
                else:
                    handle.seek(0)
                tail = handle.read(JOB_TAIL_BYTES)
        except OSError:
            return None
        started_raw: str | None = None
        agent: str | None = None
        user: str | None = None
        for raw in head.decode("utf-8", errors="replace").splitlines():
            line = raw.strip()
            if started_raw is None and line.startswith("STARTED:"):
                match = STARTED_RE.match(line)
                if match:
                    started_raw = match.group(1)
                continue
            if agent is None and line.startswith("AGENT:"):
                match = AGENT_RE.match(line)
                if match:
                    agent = match.group(1).strip()[:100] or None
                continue
            if user is None and line.startswith("Исполнитель:"):
                match = USER_RE.match(line)
                if match:
                    user = match.group(1).strip()[:64] or None
        outcome: str | None = None
        for raw in tail.decode("utf-8", errors="replace").splitlines():
            line = raw.strip()
            if not line.startswith("=== END rc="):
                continue
            match = END_RE.match(line)
            if match:
                rc = int(match.group(1))
                timed_out = match.group(2) == "True"
                outcome = "timeout" if timed_out else ("success" if rc == 0 else "error")
        if outcome is None:
            return None
        started_at = _parse_iso_ms(started_raw) or _filename_start_ms(name)
        finished_at = _parse_iso_ms(meta.get("modified_at"))
        elapsed_seconds = None
        if started_at is not None and finished_at is not None and finished_at >= started_at:
            elapsed_seconds = int((finished_at - started_at) / 1000)
        issue = meta.get("issue")
        job: dict[str, Any] = {
            "project": issue_projects.get(issue) if isinstance(issue, str) else None,
            "issue": issue,
            "role": meta.get("role"),
            "user": user,
            "agent": agent,
            "started_at": started_at,
            "finished_at": finished_at,
            "outcome": outcome,
            "pid": None,
            "elapsed_seconds": elapsed_seconds,
            "log_name": name,
            "log_size_kb": meta.get("size_kb"),
        }
        if last_job is not None and last_job.get("log_name") == name:
            for key in ("project", "user", "agent", "outcome", "finished_at"):
                if last_job.get(key):
                    job[key] = last_job[key]
        return job

    def _recent_jobs(
        self,
        logs: list[dict[str, Any]],
        last_job: dict[str, Any] | None,
        raw_state: dict[str, Any] | None,
    ) -> list[dict[str, Any]]:
        issue_projects = self._issue_projects(raw_state)
        jobs: list[dict[str, Any]] = []
        for meta in logs:
            if len(jobs) >= RECENT_JOBS_LIMIT:
                break
            job = self._parse_recent_job(meta, issue_projects, last_job)
            if job is not None:
                jobs.append(job)
        if not jobs and last_job is not None:
            jobs.append(last_job)
        return jobs

    def invalidate_cache(self) -> None:
        with self._status_lock:
            self._status_cache = None

    def _read_activity_file(self) -> tuple[dict[str, bool], str | None]:
        path = self.sources.activity_file
        try:
            raw = json.loads(path.read_text(encoding="utf-8"))
        except FileNotFoundError:
            return {}, None
        except OSError, ValueError, UnicodeDecodeError:
            return {}, "Не удалось прочитать активность проектов диспетчера"
        if not isinstance(raw, dict):
            return {}, "Некорректный файл активности проектов диспетчера"
        return _parse_activity_projects(raw), None

    def set_project_activity(self, project: str, enabled: bool) -> dict[str, Any]:
        name = project.strip()
        if not name:
            raise DispatcherActivityError(422, "invalid_project", "Не указано имя проекта")
        current = self.status(fresh=True)
        names = {item.get("name") for item in current.get("projects", []) if isinstance(item, dict)}
        if name not in names:
            raise DispatcherActivityError(404, "project_not_found", "Проект не найден среди отслеживаемых")
        path = self.sources.activity_file
        activity: dict[str, bool] = {}
        try:
            raw = json.loads(path.read_text(encoding="utf-8")) if path.exists() else {}
        except (OSError, ValueError, UnicodeDecodeError) as exc:
            raise DispatcherActivityError(
                500, "activity_unreadable", "Не удалось прочитать активность проектов диспетчера"
            ) from exc
        if not isinstance(raw, dict):
            raise DispatcherActivityError(
                500, "activity_unreadable", "Некорректный файл активности проектов диспетчера"
            )
        activity = _parse_activity_projects(raw)
        activity[name] = bool(enabled)
        try:
            _write_activity_file(path, activity)
        except OSError as exc:
            raise DispatcherActivityError(
                500, "activity_write_failed", "Не удалось сохранить активность проекта"
            ) from exc
        self.invalidate_cache()
        return {
            "project": name,
            "enabled": bool(enabled),
            "project_activity": {key: bool(value) for key, value in sorted(activity.items())},
        }

    def status(self, *, fresh: bool = False) -> dict[str, Any]:
        now = self.sources.clock()
        with self._status_lock:
            if not fresh and self._status_cache_ttl > 0 and self._status_cache is not None:
                cached_at, payload = self._status_cache
                if now - cached_at < self._status_cache_ttl:
                    return payload
            payload = self._collect_status()
            self._status_cache = (now, payload)
            return payload

    def _collect_status(self) -> dict[str, Any]:
        warnings: list[str] = []
        raw_status, status_error = self._read_json(
            self.sources.status_file,
            "status",
            "Файл статуса диспетчера не найден",
        )
        if status_error:
            warnings.append(status_error)
        raw_state, state_error = self._read_json(
            self.sources.state_file,
            "state",
            "Файл состояния диспетчера не найден",
        )
        if state_error:
            warnings.append(state_error)
        activity, activity_error = self._read_activity_file()
        if activity_error:
            warnings.append(activity_error)
        raw_activity = raw_status.get("project_activity") if raw_status else None
        if isinstance(raw_activity, dict):
            merged_activity = _parse_activity_projects(raw_activity)
            merged_activity.update(activity)
            activity = merged_activity

        status_py, status_py_error = self._run_status_script()
        if status_py_error:
            warnings.append(status_py_error)
        service = self._service_state(status_py, warnings)

        runs_dir = self.sources.runs_dir
        logs: list[dict[str, Any]] = []
        if not runs_dir.is_dir():
            warnings.append("Каталог логов запусков не найден")
        else:
            try:
                logs, _logs_total = self._collect_logs(MAX_LOG_LIST)
            except OSError as exc:
                logger.warning("Список логов диспетчера: %s", type(exc).__name__)
                warnings.append(f"Не удалось прочитать каталог логов: {type(exc).__name__}")
        log_by_name = {item["name"]: item for item in logs}

        raw_jobs = raw_status.get("active_jobs") if raw_status else None
        if not isinstance(raw_jobs, list):
            fallback = raw_status.get("active_job") if raw_status else None
            raw_jobs = [fallback] if isinstance(fallback, dict) else []
        agents_raw = status_py.get("agents") if isinstance(status_py, dict) else None
        agents = (
            [item for item in agents_raw if isinstance(item, dict)] if isinstance(agents_raw, list) else []
        )
        remaining_agents = list(agents)
        now = self.sources.clock()

        active_jobs: list[dict[str, Any]] = []
        for raw_job in raw_jobs:
            if not isinstance(raw_job, dict):
                continue
            job = self._normalize_job(raw_job)
            if job is None:
                continue
            agent = next(
                (
                    item
                    for item in remaining_agents
                    if item.get("task") == job["issue"] and item.get("role") == job["role"]
                ),
                None,
            )
            if agent is None and len(remaining_agents) == 1:
                only = remaining_agents[0]
                if only.get("task") == job["issue"]:
                    agent = only
            if agent is not None:
                remaining_agents.remove(agent)
                pid = agent.get("pid")
                if isinstance(pid, int) and not isinstance(pid, bool) and pid > 0:
                    job["pid"] = pid
                elapsed = agent.get("elapsed_seconds")
                if isinstance(elapsed, (int, float)) and not isinstance(elapsed, bool) and elapsed >= 0:
                    job["elapsed_seconds"] = int(elapsed)
                log_name = _clean_text(agent.get("log_name"), 200)
                if log_name and is_valid_log_name(log_name):
                    job["log_name"] = log_name
                    meta = log_by_name.get(log_name)
                    if meta is not None:
                        job["log_size_kb"] = meta["size_kb"]
            if job["log_name"] is None:
                meta = self._find_log_for(job["issue"], job["role"], logs)
                if meta is not None:
                    job["log_name"] = meta["name"]
                    job["log_size_kb"] = meta["size_kb"]
            if (
                job["elapsed_seconds"] is None
                and isinstance(job["started_at"], int)
                and now >= job["started_at"] / 1000
            ):
                job["elapsed_seconds"] = max(0, int(now - job["started_at"] / 1000))
            active_jobs.append(job)

        for agent in remaining_agents:
            issue = _clean_text(agent.get("task"), 64)
            role = _clean_text(agent.get("role"), 32)
            if not issue or not role:
                continue
            job = {
                "project": None,
                "issue": issue,
                "role": role,
                "user": _clean_text(agent.get("user"), 64),
                "agent": _clean_text(agent.get("agent"), 100),
                "started_at": None,
                "finished_at": None,
                "outcome": None,
                "pid": None,
                "elapsed_seconds": None,
                "log_name": None,
                "log_size_kb": None,
            }
            pid = agent.get("pid")
            if isinstance(pid, int) and not isinstance(pid, bool) and pid > 0:
                job["pid"] = pid
            elapsed = agent.get("elapsed_seconds")
            if isinstance(elapsed, (int, float)) and not isinstance(elapsed, bool) and elapsed >= 0:
                job["elapsed_seconds"] = int(elapsed)
            log_name = _clean_text(agent.get("log_name"), 200)
            if log_name and is_valid_log_name(log_name):
                job["log_name"] = log_name
                meta = log_by_name.get(log_name)
                if meta is not None:
                    job["log_size_kb"] = meta["size_kb"]
            if job["log_name"] is None:
                meta = self._find_log_for(issue, role, logs)
                if meta is not None:
                    job["log_name"] = meta["name"]
                    job["log_size_kb"] = meta["size_kb"]
            active_jobs.append(job)

        raw_last_job = raw_status.get("last_job") if raw_status else None
        if not isinstance(raw_last_job, dict) and raw_state:
            raw_last_job = raw_state.get("last_job")
        last_job = None
        if isinstance(raw_last_job, dict):
            last_job = self._normalize_job(raw_last_job, last=True)
            if last_job is not None:
                meta = self._log_from_file(raw_last_job.get("log_file"), logs)
                if meta is None:
                    meta = self._find_log_for(last_job["issue"], last_job["role"], logs)
                if meta is not None:
                    last_job["log_name"] = meta["name"]
                    last_job["log_size_kb"] = meta.get("size_kb")
                if last_job["project"] is None and isinstance(raw_status, dict):
                    last_job["project"] = _clean_text(raw_status.get("last_project"), 100)

        dispatcher_errors = {
            "error_count": _pick_nonneg_int(raw_status.get("error_count") if raw_status else 0),
            "last_error": _pick_error(raw_status.get("last_error") if raw_status else None),
            "recent_errors": _pick_errors(raw_status.get("recent_errors") if raw_status else None),
            "network_error_count": _pick_nonneg_int(
                raw_status.get("network_error_count") if raw_status else 0
            ),
            "last_network_error": _pick_error(raw_status.get("last_network_error") if raw_status else None),
            "recent_network_errors": _pick_errors(
                raw_status.get("recent_network_errors") if raw_status else None
            ),
            "consecutive_poll_failures": _pick_nonneg_int(
                raw_status.get("consecutive_poll_failures") if raw_status else 0
            ),
        }

        return {
            "generated_at": now_iso(),
            "service": service,
            "started_at": _pick_ms(raw_status.get("started_at") if raw_status else None),
            "last_poll_at": _pick_ms(raw_status.get("last_poll_at") if raw_status else None),
            "last_poll_ok_at": _pick_ms(raw_status.get("last_poll_ok_at") if raw_status else None),
            "last_poll_duration_ms": _pick_number(
                raw_status.get("last_poll_duration_ms") if raw_status else None
            ),
            "poll_interval_seconds": _pick_number(
                raw_status.get("poll_interval_seconds") if raw_status else None
            ),
            "active_jobs": active_jobs,
            "last_job": last_job,
            "recent_jobs": self._recent_jobs(logs, last_job, raw_state),
            "dispatcher_errors": dispatcher_errors,
            "last_action": _pick_action(raw_status.get("last_action") if raw_status else None),
            "recent_actions": _pick_actions(raw_status.get("recent_actions") if raw_status else None),
            "last_project": _clean_text(
                raw_status.get("last_project") if raw_status else None,
                100,
            ),
            "projects": self._projects(raw_status, raw_state, activity),
            "logs": logs,
            "warnings": warnings,
        }
