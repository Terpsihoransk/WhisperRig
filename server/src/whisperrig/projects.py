"""Гербарий проекта: запуски из логов диспетчера для страницы «Следы мышления»."""

from __future__ import annotations

import json
import logging
import re
import threading
import time
from collections import Counter
from collections.abc import Callable, Iterator
from datetime import datetime
from pathlib import Path
from typing import Any

from .dispatcher import LOG_META_RE, DispatcherSources, is_valid_log_name
from .inspector import now_iso

logger = logging.getLogger(__name__)

MAX_STEPS_PER_FLOWER = 48
MAX_TOOLS_PER_STEP = 24
HEADER_READ_BYTES = 8192
MAX_LOG_FILES = 2000
MAX_PARSE_CACHE = 4096
DEFAULT_FLOWER_LIMIT = 6
MAX_FLOWER_LIMIT = 24
MAX_PERIOD_DAYS = 31
MAX_TEXT = 300
ROLE_ORDER = ("analyst", "developer", "reviewer", "tester", "acceptance", "docs", "git")
SESSION_RE = re.compile(r"^ses_[A-Za-z0-9_-]{1,120}$")
TITLE_RE = re.compile(r"^TITLE:\s*([^:]+):\s*(\S+)\s*\(([^)]*)\)\s*(?:—\s*(.*))?$")
STARTED_RE = re.compile(r"^STARTED:\s*(\S+)")
AGENT_RE = re.compile(r"^AGENT:\s*(.+)$")
USER_RE = re.compile(r"^Исполнитель:\s*(.+)$")
END_RE = re.compile(r"^=== END rc=(-?\d+)\s+timed_out=(True|False)")


class ProjectError(Exception):
    def __init__(self, status_code: int, code: str, message: str) -> None:
        super().__init__(message)
        self.status_code = status_code
        self.code = code
        self.message = message


def _clean_text(value: Any, limit: int = 200) -> str | None:
    if not isinstance(value, str):
        return None
    text = " ".join(value.split())
    return text[:limit] if text else None


def _nonneg_int(value: Any) -> int:
    if isinstance(value, bool) or not isinstance(value, int) or value < 0:
        return 0
    return value


def _ms(value: Any) -> int | None:
    if isinstance(value, bool) or not isinstance(value, (int, float)):
        return None
    if value <= 0:
        return None
    return int(value)


def _parse_iso_ms(value: str) -> int | None:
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


def _iter_event_lines(path: Path, errors: list[str]) -> Iterator[str]:
    # Лог читаем потоково целиком: итоги должны совпадать со всеми шагами файла.
    try:
        with path.open("rb") as handle:
            for raw in handle:
                yield raw.decode("utf-8", errors="replace")
    except OSError as exc:
        errors.append(type(exc).__name__)


def _parse_header(path: Path) -> dict[str, Any]:
    try:
        with path.open("rb") as handle:
            data = handle.read(HEADER_READ_BYTES)
    except OSError:
        return {}
    info: dict[str, Any] = {}
    for raw in data.decode("utf-8", errors="replace").splitlines():
        line = raw.strip()
        if "summary" not in info and line.startswith("TITLE:"):
            match = TITLE_RE.match(line)
            if match:
                info["summary"] = (match.group(4) or "").strip()[:MAX_TEXT]
                if match.group(3).strip():
                    info["title_role"] = match.group(3).strip()
        elif "started_raw" not in info and line.startswith("STARTED:"):
            match = STARTED_RE.match(line)
            if match:
                info["started_raw"] = match.group(1)
        elif "agent" not in info and line.startswith("AGENT:"):
            match = AGENT_RE.match(line)
            if match:
                info["agent"] = match.group(1).strip()[:100]
        elif "user" not in info and line.startswith("Исполнитель:"):
            match = USER_RE.match(line)
            if match:
                info["user"] = match.group(1).strip()[:64]
    return info


def _parse_events(lines: Iterator[str]) -> dict[str, Any]:
    steps: list[dict[str, Any]] = []
    steps_total = 0
    tools_total = 0
    output_total = 0
    reasoning_total = 0
    session_id: str | None = None
    outcome_from_log: str | None = None
    last_event_ts: int | None = None
    first_event_ts: int | None = None
    current: dict[str, Any] | None = None

    for raw in lines:
        line = raw.strip()
        if not line:
            continue
        if line.startswith("=== END rc="):
            match = END_RE.match(line)
            if match:
                rc = int(match.group(1))
                timed_out = match.group(2) == "True"
                outcome_from_log = "timeout" if timed_out else ("success" if rc == 0 else "error")
            continue
        if not line.startswith("{"):
            continue
        try:
            event = json.loads(line)
        except ValueError:
            continue
        if not isinstance(event, dict):
            continue
        if session_id is None:
            sid = event.get("sessionID")
            if isinstance(sid, str) and SESSION_RE.fullmatch(sid):
                session_id = sid
        event_ts = _ms(event.get("timestamp"))
        if event_ts is not None:
            if first_event_ts is None:
                first_event_ts = event_ts
            last_event_ts = event_ts
        kind = event.get("type")
        part_raw = event.get("part")
        part = part_raw if isinstance(part_raw, dict) else {}
        if kind == "step_start":
            current = {"start": event_ts, "tools": [], "tool_count": 0}
        elif kind == "tool_use" and current is not None:
            tool = part.get("tool") or part.get("name")
            tool = str(tool).strip()[:32] if isinstance(tool, str) and tool.strip() else "other"
            current["tool_count"] += 1
            if len(current["tools"]) < MAX_TOOLS_PER_STEP:
                current["tools"].append(tool)
        elif kind == "step_finish" and current is not None:
            tokens_raw = part.get("tokens")
            tokens = tokens_raw if isinstance(tokens_raw, dict) else {}
            output = _nonneg_int(tokens.get("output"))
            reasoning = _nonneg_int(tokens.get("reasoning"))
            start = current["start"]
            duration = max(0, event_ts - start) if event_ts is not None and start is not None else 0
            steps_total += 1
            tools_total += current["tool_count"]
            output_total += output
            reasoning_total += reasoning
            if len(steps) < MAX_STEPS_PER_FLOWER:
                steps.append(
                    {
                        "duration_ms": duration,
                        "tools": current["tools"],
                        "tool_count": current["tool_count"],
                        "output_tokens": output,
                        "reasoning_tokens": reasoning,
                    }
                )
            current = None

    return {
        "steps": steps,
        "steps_total": steps_total,
        "tools_total": tools_total,
        "output_tokens": output_total,
        "reasoning_tokens": reasoning_total,
        "session_id": session_id,
        "outcome": outcome_from_log,
        "first_event_ts": first_event_ts,
        "last_event_ts": last_event_ts,
    }


class ProjectService:
    """Сборка запусков проекта из state.json, status.json и логов запусков."""

    def __init__(
        self,
        sources: DispatcherSources | None = None,
        *,
        cache_ttl: float = 5.0,
        clock: Callable[[], float] = time.time,
    ) -> None:
        self.sources = sources or DispatcherSources()
        self.clock = clock
        self.cache_ttl = max(0.0, float(cache_ttl))
        self._lock = threading.Lock()
        self._cache: dict[str, tuple[float, dict[str, Any]]] = {}
        self._parsed: dict[tuple[str, int, int], dict[str, Any]] = {}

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

    def invalidate_cache(self) -> None:
        with self._lock:
            self._cache.clear()

    def _known_projects(
        self,
        raw_status: dict[str, Any] | None,
        raw_state: dict[str, Any] | None,
    ) -> list[str]:
        names: list[str] = []
        status_projects = raw_status.get("projects") if raw_status else None
        if isinstance(status_projects, list):
            for name in status_projects:
                if isinstance(name, str) and name.strip() and name.strip() not in names:
                    names.append(name.strip())
        state_projects = raw_state.get("projects") if raw_state else None
        if isinstance(state_projects, dict):
            for name in state_projects:
                if isinstance(name, str) and name.strip() and name.strip() not in names:
                    names.append(name.strip())
        return names

    def _issue_index(
        self,
        raw_status: dict[str, Any] | None,
        raw_state: dict[str, Any] | None,
        project: str,
    ) -> tuple[dict[str, str], dict[str, str]]:
        issues: dict[str, str] = {}
        state_projects = raw_state.get("projects") if raw_state else None
        project_state = state_projects.get(project) if isinstance(state_projects, dict) else None
        raw_issues = project_state.get("issues") if isinstance(project_state, dict) else None
        if isinstance(raw_issues, dict):
            for item in raw_issues.values():
                if not isinstance(item, dict):
                    continue
                readable = _clean_text(item.get("idReadable"), 64)
                if readable and readable not in issues:
                    summary = _clean_text(item.get("summary"), MAX_TEXT)
                    issues[readable] = summary or ""
        prefixes: dict[str, str] = {}
        for readable in issues:
            prefix = readable.split("-", 1)[0].lower()
            if prefix and prefix not in prefixes:
                prefixes[prefix] = project
        for name in self._known_projects(raw_status, raw_state):
            other = state_projects.get(name) if isinstance(state_projects, dict) else None
            other_issues = other.get("issues") if isinstance(other, dict) else None
            if isinstance(other_issues, dict):
                for item in other_issues.values():
                    if not isinstance(item, dict):
                        continue
                    readable = _clean_text(item.get("idReadable"), 64)
                    if not readable:
                        continue
                    prefix = readable.split("-", 1)[0].lower()
                    if prefix and prefix not in prefixes:
                        prefixes[prefix] = name
        return issues, prefixes

    @staticmethod
    def _matches_project(issue: str, canonical: str, prefixes: dict[str, str]) -> bool:
        prefix = issue.split("-", 1)[0].lower()
        owner = prefixes.get(prefix)
        if owner is not None:
            return owner == canonical
        return prefix == canonical.lower()

    def _scan_run_files(
        self,
        canonical: str,
        prefixes: dict[str, str],
    ) -> tuple[list[tuple[Path, dict[str, Any]]], str | None, list[str]]:
        runs_dir = self.sources.runs_dir
        if not runs_dir.is_dir():
            return [], "Каталог логов запусков не найден", []
        try:
            entries = list(runs_dir.iterdir())
        except OSError as exc:
            logger.warning("Каталог логов запусков: %s", type(exc).__name__)
            return [], f"Не удалось прочитать каталог логов: {type(exc).__name__}", []
        warnings: list[str] = []
        files: list[tuple[float, str, Path, dict[str, Any]]] = []
        for path in entries:
            if not is_valid_log_name(path.name):
                continue
            meta = LOG_META_RE.fullmatch(path.name)
            if meta is None:
                continue
            # Предупреждения и лимит файлов — только по логам текущего проекта.
            if not self._matches_project(meta.group(1), canonical, prefixes):
                continue
            try:
                if not path.is_file():
                    continue
                stat = path.stat()
            except OSError as exc:
                warnings.append(f"Лог {path.name} недоступен: {type(exc).__name__}")
                continue
            files.append(
                (
                    stat.st_mtime,
                    path.name,
                    path,
                    {
                        "issue": meta.group(1),
                        "role": meta.group(2),
                        "size": stat.st_size,
                        "mtime_ns": stat.st_mtime_ns,
                        "mtime_ms": int(stat.st_mtime * 1000),
                    },
                )
            )
        files.sort(key=lambda item: (item[0], item[1]), reverse=True)
        if len(files) > MAX_LOG_FILES:
            warnings.append(
                f"Логов запусков проекта {canonical} больше {MAX_LOG_FILES}: "
                f"показаны последние {MAX_LOG_FILES} из {len(files)}"
            )
        return [(path, meta) for _mtime, _name, path, meta in files[:MAX_LOG_FILES]], None, warnings

    def _parse_file(self, path: Path, meta: dict[str, Any]) -> dict[str, Any]:
        key = (str(path), meta["size"], meta["mtime_ns"])
        cached = self._parsed.get(key)
        if cached is not None:
            return cached
        header = _parse_header(path)
        read_errors: list[str] = []
        events = _parse_events(_iter_event_lines(path, read_errors))
        read_error = (
            f"Лог {path.name} не удалось прочитать полностью ({read_errors[0]})" if read_errors else None
        )
        started_at = None
        raw_started = header.get("started_raw")
        if isinstance(raw_started, str):
            started_at = _parse_iso_ms(raw_started)
        if started_at is None:
            started_at = _filename_start_ms(path.name)
        if started_at is None:
            started_at = events["first_event_ts"]
        finished_at = events["last_event_ts"] or meta["mtime_ms"]
        parsed: dict[str, Any] = {
            "name": path.name,
            "issue": meta["issue"],
            "role": meta["role"],
            "summary": header.get("summary") or "",
            "user": header.get("user"),
            "agent": header.get("agent"),
            "started_at": started_at,
            "finished_at": finished_at,
            "mtime_ms": meta["mtime_ms"],
            "outcome_log": events["outcome"],
            "session_id": events["session_id"],
            "steps": events["steps"],
            "steps_total": events["steps_total"],
            "tools_total": events["tools_total"],
            "output_tokens": events["output_tokens"],
            "reasoning_tokens": events["reasoning_tokens"],
            "read_error": read_error,
        }
        if len(self._parsed) >= MAX_PARSE_CACHE:
            self._parsed.clear()
        self._parsed[key] = parsed
        return parsed

    @staticmethod
    def _active_pairs(raw_status: dict[str, Any] | None) -> set[tuple[str, str]]:
        pairs: set[tuple[str, str]] = set()
        if not raw_status:
            return pairs
        jobs = raw_status.get("active_jobs")
        if not isinstance(jobs, list):
            single = raw_status.get("active_job")
            jobs = [single] if isinstance(single, dict) else []
        for job in jobs:
            if not isinstance(job, dict):
                continue
            issue = _clean_text(job.get("issue"), 64)
            role = _clean_text(job.get("role"), 32)
            if issue and role:
                pairs.add((issue, role))
        return pairs

    @staticmethod
    def _last_job(raw_status: dict[str, Any] | None) -> dict[str, Any] | None:
        if not raw_status:
            return None
        job = raw_status.get("last_job")
        return job if isinstance(job, dict) else None

    def _finalize_run(
        self,
        parsed: dict[str, Any],
        *,
        active: bool,
        last_job: dict[str, Any] | None,
        now_ms: int,
    ) -> dict[str, Any]:
        outcome = parsed["outcome_log"]
        finished_at = parsed["finished_at"] if not active else None
        session_id = parsed["session_id"]
        user = parsed["user"]
        agent = parsed["agent"]
        if last_job is not None:
            log_file = last_job.get("log_file")
            log_name = Path(log_file).name if isinstance(log_file, str) and log_file.strip() else None
            same_log = log_name == parsed["name"]
            same_pair = (
                _clean_text(last_job.get("issue"), 64) == parsed["issue"]
                and _clean_text(last_job.get("role"), 32) == parsed["role"]
            )
            if same_log or (log_name is None and same_pair):
                last_outcome = _clean_text(last_job.get("outcome"), 40)
                if last_outcome:
                    outcome = last_outcome
                last_finished = _ms(last_job.get("finished_at"))
                if not active and last_finished is not None:
                    finished_at = last_finished
                last_session = _clean_text(last_job.get("session_id"), 120)
                if last_session and SESSION_RE.fullmatch(last_session):
                    session_id = last_session
                if not user:
                    user = _clean_text(last_job.get("user"), 64)
                if not agent:
                    agent = _clean_text(last_job.get("agent"), 100)
        if active:
            outcome = None
        started_at = parsed["started_at"]
        duration_ms = None
        if not active and started_at is not None and finished_at is not None:
            duration_ms = max(0, finished_at - started_at)
        elapsed_ms = max(0, now_ms - started_at) if active and started_at is not None else None
        return {
            "id": parsed["name"],
            "log_name": parsed["name"],
            "issue": parsed["issue"],
            "role": parsed["role"],
            "summary": parsed["summary"],
            "user": user,
            "agent": agent,
            "started_at": started_at,
            "finished_at": finished_at,
            "duration_ms": duration_ms,
            "elapsed_ms": elapsed_ms,
            "outcome": outcome,
            "active": active,
            "session_id": session_id,
            "steps": parsed["steps"],
            "steps_total": parsed["steps_total"],
            "tools_total": parsed["tools_total"],
            "output_tokens": parsed["output_tokens"],
            "reasoning_tokens": parsed["reasoning_tokens"],
            "total_tokens": parsed["output_tokens"] + parsed["reasoning_tokens"],
            "truncated": parsed["steps_total"] > len(parsed["steps"]),
        }

    def _build_base(self, project: str, now_ms: int) -> dict[str, Any]:
        warnings: list[str] = []
        raw_status, status_error = self._read_json(
            self.sources.status_file, "status", "Файл статуса диспетчера не найден"
        )
        if status_error:
            warnings.append(status_error)
        raw_state, state_error = self._read_json(
            self.sources.state_file, "state", "Файл состояния диспетчера не найден"
        )
        if state_error:
            warnings.append(state_error)
        known = self._known_projects(raw_status, raw_state)
        canonical = next((name for name in known if name.lower() == project.lower()), None)
        if canonical is None:
            raise ProjectError(404, "project_not_found", "Проект не найден")
        issues, prefixes = self._issue_index(raw_status, raw_state, canonical)
        files, scan_error, scan_warnings = self._scan_run_files(canonical, prefixes)
        warnings.extend(scan_warnings)
        if scan_error:
            warnings.append(scan_error)
        pairs = self._active_pairs(raw_status)
        last_job = self._last_job(raw_status)
        project_runs: list[dict[str, Any]] = []
        latest_by_pair: dict[tuple[str, str], tuple[int, str]] = {}
        for path, meta in files:
            started_guess = _filename_start_ms(path.name) or 0
            pair = (meta["issue"], meta["role"])
            previous = latest_by_pair.get(pair)
            if previous is None or started_guess > previous[0]:
                latest_by_pair[pair] = (started_guess, path.name)
        for path, meta in files:
            parsed = self._parse_file(path, meta)
            if parsed["read_error"]:
                warnings.append(parsed["read_error"])
            pair = (meta["issue"], meta["role"])
            active = pair in pairs and latest_by_pair.get(pair, (0, ""))[1] == path.name
            run = self._finalize_run(parsed, active=active, last_job=last_job, now_ms=now_ms)
            project_runs.append(run)
        project_runs.sort(
            key=lambda run: (run["started_at"] or 0, run["log_name"]),
            reverse=True,
        )
        return {
            "project": canonical,
            "issues": issues,
            "runs": project_runs,
            "warnings": warnings,
            "error": scan_error,
            "generated_at": now_iso(),
        }

    def _base(self, project: str, *, fresh: bool) -> dict[str, Any]:
        now = self.clock()
        now_ms = int(now * 1000)
        cache_key = project.strip().lower()
        with self._lock:
            cached = self._cache.get(cache_key)
            if not fresh and cached is not None and self.cache_ttl > 0:
                cached_at, payload = cached
                if now - cached_at < self.cache_ttl:
                    return payload
        base = self._build_base(project, now_ms)
        with self._lock:
            if len(self._cache) >= 16:
                self._cache.clear()
            self._cache[base["project"].lower()] = (now, base)
        return base

    @staticmethod
    def _present(base: dict[str, Any], *, days: int, limit: int | None, now_ms: int) -> dict[str, Any]:
        cutoff = now_ms - days * 24 * 3600 * 1000 if days > 0 else None
        runs: list[dict[str, Any]] = []
        for run in base["runs"]:
            started = run["started_at"]
            if cutoff is not None and (started is None or started < cutoff):
                continue
            item = dict(run)
            if item["active"] and item["started_at"] is not None:
                item["elapsed_ms"] = max(0, now_ms - item["started_at"])
            runs.append(item)
        runs.sort(key=lambda item: (item["started_at"] or 0, item["log_name"]), reverse=True)
        flower_ids: set[str] = set()
        if limit is not None:
            # Цветок рисуется из событий: запуск без шагов (кроме идущего семенем) остаётся списком.
            drawable = [run for run in runs if run["steps_total"] > 0 or run["active"]]
            flower_ids = {run["log_name"] for run in drawable[:limit]}
        for run in runs:
            run["flower"] = run["log_name"] in flower_ids
            # Детали шагов нужны только цветкам; остальные запуски идут компактным списком.
            if not run["flower"]:
                run["steps"] = []

        branches_map: dict[str, list[dict[str, Any]]] = {}
        for run in runs:
            branches_map.setdefault(run["issue"], []).append(run)
        role_rank = {role: index for index, role in enumerate(ROLE_ORDER)}
        branches: list[dict[str, Any]] = []
        for issue, issue_runs in branches_map.items():
            order = sorted(
                issue_runs,
                key=lambda run: (
                    role_rank.get(run["role"], len(ROLE_ORDER)),
                    run["started_at"] or 0,
                    run["log_name"],
                ),
            )
            summary = base["issues"].get(issue) or next(
                (run["summary"] for run in issue_runs if run["summary"]), ""
            )
            branches.append(
                {
                    "issue": issue,
                    "summary": summary,
                    "runs": [run["log_name"] for run in order],
                    "runs_total": len(order),
                    "active": any(run["active"] for run in order),
                    "last_started_at": max((run["started_at"] or 0) for run in order),
                }
            )
        branches.sort(
            key=lambda branch: (branch["last_started_at"], branch["issue"]),
            reverse=True,
        )

        output_tokens = sum(run["output_tokens"] for run in runs)
        reasoning_tokens = sum(run["reasoning_tokens"] for run in runs)
        roles = sorted({run["role"] for run in runs})
        summary = {
            "runs": len(runs),
            "runs_all_time": len(base["runs"]),
            "issues": len(branches_map),
            "steps": sum(run["steps_total"] for run in runs),
            "tools": sum(run["tools_total"] for run in runs),
            "output_tokens": output_tokens,
            "reasoning_tokens": reasoning_tokens,
            "tokens": output_tokens + reasoning_tokens,
            "active_runs": sum(1 for run in runs if run["active"]),
            "roles": roles,
        }
        return {
            "project": base["project"],
            "period_days": days,
            "flower_limit": limit,
            "generated_at": base["generated_at"],
            "warnings": list(base["warnings"]),
            "error": base["error"],
            "summary": summary,
            "branches": branches,
            "runs": runs,
            "flowers": [run for run in runs if run["flower"]],
        }

    def project(
        self,
        project: str,
        *,
        days: int = 1,
        limit: int | None = DEFAULT_FLOWER_LIMIT,
        fresh: bool = False,
    ) -> dict[str, Any]:
        name = project.strip()
        if not name or len(name) > 100:
            raise ProjectError(422, "validation_error", "Некорректное имя проекта")
        if not 0 <= days <= MAX_PERIOD_DAYS:
            raise ProjectError(422, "validation_error", "Некорректный период")
        if limit is not None and not 1 <= limit <= MAX_FLOWER_LIMIT:
            raise ProjectError(422, "validation_error", "Некорректный лимит цветков")
        base = self._base(name, fresh=fresh)
        return self._present(base, days=days, limit=limit, now_ms=int(self.clock() * 1000))

    def summary(self, project: str, *, days: int = 1, fresh: bool = False) -> dict[str, Any]:
        payload = self.project(project, days=days, limit=None, fresh=fresh)
        return {
            "project": payload["project"],
            "period_days": payload["period_days"],
            "generated_at": payload["generated_at"],
            "warnings": payload["warnings"],
            "error": payload["error"],
            "summary": payload["summary"],
        }

    def projects_list(self) -> dict[str, Any]:
        raw_status, status_error = self._read_json(
            self.sources.status_file, "status", "Файл статуса диспетчера не найден"
        )
        raw_state, state_error = self._read_json(
            self.sources.state_file, "state", "Файл состояния диспетчера не найден"
        )
        warnings = [item for item in (status_error, state_error) if item]
        names = self._known_projects(raw_status, raw_state)
        state_projects = raw_state.get("projects") if raw_state else None
        items: list[dict[str, Any]] = []
        for name in names:
            counts: Counter[str] = Counter()
            project_state = state_projects.get(name) if isinstance(state_projects, dict) else None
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
            items.append({"name": name, "counts": dict(counts), "total": sum(counts.values())})
        return {"items": items, "error": None, "warnings": warnings}
