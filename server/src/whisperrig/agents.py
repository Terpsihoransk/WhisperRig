"""Каталог агентской системы OpenCode: агенты, скиллы, роли, проекты и загрузки скиллов.

Только чтение файлов конфигурации и логов запусков; ничего не изменяет и не запускает.
"""

from __future__ import annotations

import json
import logging
import re
import time
from collections.abc import Callable
from dataclasses import dataclass, field
from datetime import UTC, datetime
from pathlib import Path
from typing import Any

from .dispatcher import DEFAULT_STATE_DIR, LOG_META_RE

logger = logging.getLogger(__name__)

DEFAULT_DISPATCHER_CONFIG = Path("~/opencode-dispatcher/config.json")
MAX_TEXT_FILE_BYTES = 512 * 1024
MAX_USAGE_LOGS = 20
MAX_LOG_PARSE_BYTES = 8 * 1024 * 1024
MAX_RECENT_RUNS = 8
SKILL_NAME_RE = re.compile(r"^[A-Za-z0-9][A-Za-z0-9_.-]{0,80}$")
TEXT_EXTENSIONS = frozenset(
    {
        ".md",
        ".txt",
        ".json",
        ".py",
        ".mjs",
        ".cjs",
        ".js",
        ".ts",
        ".sh",
        ".yml",
        ".yaml",
        ".toml",
        ".css",
        ".html",
        ".cfg",
        ".conf",
    }
)
TEXT_NAMES = frozenset({"VERSION", "LICENSE", "NOTICE", "README"})
ENVIRONMENT_TITLES = {"kate": "Kate", "stepan": "Stepan"}


class AgentCatalogError(Exception):
    def __init__(self, status_code: int, code: str, message: str) -> None:
        super().__init__(message)
        self.status_code = status_code
        self.code = code
        self.message = message


@dataclass(frozen=True)
class AgentEnvironment:
    id: str
    title: str
    config_dir: Path
    port: int | None = None


@dataclass
class AgentCatalogSources:
    environments: dict[str, AgentEnvironment] = field(default_factory=dict)
    dispatcher_config: Path = DEFAULT_DISPATCHER_CONFIG
    runs_dir: Path = DEFAULT_STATE_DIR / "runs"

    def __post_init__(self) -> None:
        self.dispatcher_config = Path(str(self.dispatcher_config)).expanduser()
        self.runs_dir = Path(str(self.runs_dir)).expanduser()
        resolved: dict[str, AgentEnvironment] = {}
        for env_id, env in self.environments.items():
            resolved[env_id] = AgentEnvironment(
                id=env.id,
                title=env.title,
                config_dir=Path(str(env.config_dir)).expanduser(),
                port=env.port,
            )
        self.environments = resolved


def _unquote(raw: str) -> str:
    value = raw.strip()
    if len(value) >= 2 and value[0] == value[-1] == '"':
        try:
            decoded = json.loads(value)
        except ValueError:
            return value[1:-1]
        return decoded if isinstance(decoded, str) else value[1:-1]
    if len(value) >= 2 and value[0] == value[-1] == "'":
        return value[1:-1]
    return value


def parse_frontmatter(text: str) -> tuple[dict[str, str], list[dict[str, str]], str]:
    """Минимальный разбор frontmatter: скалярные поля и список permissions."""
    lines = text.splitlines()
    if not lines or lines[0].strip() != "---":
        return {}, [], text
    end = next((index for index in range(1, len(lines)) if lines[index].strip() == "---"), None)
    if end is None:
        return {}, [], text
    fields: dict[str, str] = {}
    permissions: list[dict[str, str]] = []
    current: dict[str, str] | None = None
    top_key = re.compile(r"^([A-Za-z0-9_-]+):\s*(.*)$")
    list_key = re.compile(r"^([A-Za-z0-9_-]+):\s*(.*)$")
    for line in lines[1:end]:
        if not line.strip() or line.lstrip().startswith("#"):
            continue
        top = top_key.match(line)
        if top and not line[0].isspace():
            key, value = top.group(1), top.group(2)
            current = None
            if key == "permissions" and not value.strip():
                continue
            fields[key] = _unquote(value)
            continue
        stripped = line.strip()
        if stripped.startswith("- "):
            item = list_key.match(stripped[2:])
            if item:
                current = {item.group(1): _unquote(item.group(2))}
                permissions.append(current)
            continue
        if current is not None and line[0].isspace():
            item = list_key.match(stripped)
            if item:
                current[item.group(1)] = _unquote(item.group(2))
    body = "\n".join(lines[end + 1 :]).lstrip("\n")
    return fields, permissions, body


def _clean_text(value: Any, limit: int = 500) -> str | None:
    if not isinstance(value, str):
        return None
    text = value.strip()
    return text[:limit] if text else None


def _skill_category(name: str) -> str:
    if name == "design" or name.startswith("design-"):
        return "design"
    if name.startswith("project-"):
        return "project"
    if name.endswith("-flow"):
        return "flow"
    if name in {"security-audit", "youtrack-check", "youtrack-task-authoring", "modesmith-router"}:
        return "service"
    return "other"


def _is_text_file(path: Path) -> bool:
    return path.suffix.lower() in TEXT_EXTENSIONS or path.name in TEXT_NAMES


def _skill_mentions(text: str, skill_names: list[str]) -> list[str]:
    found: list[str] = []
    for name in skill_names:
        pattern = rf"(?<![A-Za-z0-9_-]){re.escape(name)}(?![A-Za-z0-9_-])"
        if re.search(pattern, text):
            found.append(name)
    return found


ROLE_TITLES = {"analyst": "Аналитик"}


def _access_summary(permissions: list[dict[str, str]]) -> str:
    if not permissions:
        return "локальных ограничений нет"

    def is_rule(action: str, resource: str, effect: str) -> bool:
        return any(
            item.get("action") == action and item.get("resource") == resource and item.get("effect") == effect
            for item in permissions
        )

    def deny_shell(prefix: str) -> bool:
        return any(
            item.get("action") == "shell"
            and item.get("effect") == "deny"
            and str(item.get("resource", "")).startswith(prefix)
            for item in permissions
        )

    edit_denied = is_rule("edit", "*", "deny")
    shell_all_denied = is_rule("shell", "*", "deny")
    shell_all_ask = is_rule("shell", "*", "ask")
    commit_denied = deny_shell("git commit")
    push_denied = deny_shell("git push")
    pr_denied = deny_shell("gh pr create")
    merge_denied = deny_shell("gh pr merge")

    if shell_all_denied:
        return "только чтение: shell запрещён"
    if shell_all_ask:
        return "shell по спросу; git-чтение разрешено"
    if edit_denied:
        if merge_denied or (commit_denied and push_denied and pr_denied):
            if not merge_denied:
                return "merge разрешён; без commit/push/PR"
            return "read-only"
        return "read-only"
    if commit_denied or push_denied or pr_denied:
        return "правка файлов без commit/push/PR"
    if merge_denied:
        return "commit и PR разрешены; merge запрещён"
    return "явные разрешения из файла; запретов нет"


def _ms_to_iso(value: float) -> str:
    return datetime.fromtimestamp(value / 1000, tz=UTC).isoformat()


def _now_iso() -> str:
    return datetime.now(tz=UTC).isoformat()


class AgentCatalog:
    def __init__(
        self,
        sources: AgentCatalogSources | None = None,
        *,
        dispatcher_status: Callable[[], dict[str, Any]] | None = None,
        cache_ttl: float = 5.0,
        clock: Callable[[], float] = time.monotonic,
    ) -> None:
        self.sources = sources or AgentCatalogSources()
        self._dispatcher_status = dispatcher_status
        self._cache_ttl = max(0.0, float(cache_ttl))
        self._clock = clock
        self._cache: tuple[float, dict[str, Any]] | None = None
        self._log_cache: dict[Path, tuple[int, int, list[str]]] = {}

    def invalidate_cache(self) -> None:
        self._cache = None

    def _snapshot(self) -> dict[str, Any]:
        now = self._clock()
        if self._cache is not None and self._cache_ttl > 0 and now - self._cache[0] < self._cache_ttl:
            return self._cache[1]
        snapshot = self._build()
        self._cache = (now, snapshot)
        return snapshot

    def overview(self) -> dict[str, Any]:
        return self._snapshot()["overview"]

    def agent_detail(self, environment: str, name: str) -> dict[str, Any]:
        env = self._env(environment)
        agent = env["agents"].get(name)
        if agent is None:
            raise AgentCatalogError(404, "agent_not_found", "Агент не найден")
        return {
            "environment": environment,
            "agent": {
                **agent["summary"],
                "prompt": agent["prompt"],
            },
        }

    def skill_detail(self, environment: str, name: str) -> dict[str, Any]:
        env = self._env(environment)
        skill = env["skills"].get(name)
        if skill is None:
            raise AgentCatalogError(404, "skill_not_found", "Скилл не найден")
        summary = skill["summary"]
        return {
            "environment": environment,
            "skill": {
                **summary,
                "content": skill["content"],
                "files": skill["files"],
            },
        }

    def skill_file(self, environment: str, name: str, path: str) -> dict[str, Any]:
        env = self._env(environment)
        skill = env["skills"].get(name)
        if skill is None:
            raise AgentCatalogError(404, "skill_not_found", "Скилл не найден")
        normalized = path.strip()
        if not normalized or normalized.startswith("/") or "\\" in normalized or "\x00" in normalized:
            raise AgentCatalogError(404, "file_not_found", "Файл скилла не найден")
        if normalized not in skill["text_paths"]:
            raise AgentCatalogError(404, "file_not_found", "Файл скилла не найден")
        candidate = (skill["root"] / normalized).resolve()
        root = skill["root"].resolve()
        if root not in candidate.parents or not candidate.is_file():
            raise AgentCatalogError(404, "file_not_found", "Файл скилла не найден")
        try:
            size = candidate.stat().st_size
        except OSError as exc:
            raise AgentCatalogError(404, "file_not_found", "Файл скилла не найден") from exc
        if size > MAX_TEXT_FILE_BYTES:
            raise AgentCatalogError(413, "file_too_large", "Файл слишком большой для чтения")
        try:
            content = candidate.read_text(encoding="utf-8")
        except (OSError, UnicodeDecodeError) as exc:
            raise AgentCatalogError(415, "file_not_supported", "Файл не читается как текст UTF-8") from exc
        return {
            "environment": environment,
            "skill": name,
            "file": {
                "path": normalized,
                "size_bytes": size,
                "content": content,
            },
        }

    def _env(self, environment: str) -> dict[str, Any]:
        env = self._snapshot()["environments"].get(environment)
        if env is None:
            raise AgentCatalogError(404, "environment_not_found", "Окружение не найдено")
        return env

    def _read_dispatcher_config(self, warnings: list[str]) -> dict[str, Any]:
        path = self.sources.dispatcher_config
        if not path.is_file():
            warnings.append("Конфигурация диспетчера не найдена")
            return {}
        try:
            raw = json.loads(path.read_text(encoding="utf-8"))
        except (OSError, ValueError, UnicodeDecodeError) as exc:
            logger.warning("Конфигурация диспетчера: %s", type(exc).__name__)
            warnings.append("Не удалось прочитать конфигурацию диспетчера")
            return {}
        if not isinstance(raw, dict):
            warnings.append("Конфигурация диспетчера имеет неверный формат")
            return {}
        return raw

    def _read_dispatcher_status(self, warnings: list[str]) -> dict[str, Any]:
        if self._dispatcher_status is None:
            return {}
        try:
            status = self._dispatcher_status()
        except Exception as exc:  # noqa: BLE001 - статус диспетчера может быть недоступен
            logger.warning("Статус диспетчера для карты агентов: %s", type(exc).__name__)
            warnings.append("Не удалось получить статус диспетчера")
            return {}
        return status if isinstance(status, dict) else {}

    def _parse_agent(
        self,
        path: Path,
        skill_names: list[str],
        hidden: bool,
        role: str | None,
    ) -> dict[str, Any] | None:
        try:
            text = path.read_text(encoding="utf-8")
        except OSError, UnicodeDecodeError:
            return None
        fields, permissions, body = parse_frontmatter(text)
        name = path.stem
        clean_permissions = [
            {
                "action": str(item.get("action", "")).strip(),
                "resource": str(item.get("resource", "")).strip(),
                "effect": str(item.get("effect", "")).strip(),
            }
            for item in permissions
            if item
        ]
        return {
            "summary": {
                "environment": "",
                "name": name,
                "description": fields.get("description", ""),
                "mode": fields.get("mode") or None,
                "model": fields.get("model") or None,
                "color": fields.get("color") or None,
                "hidden": hidden,
                "role": role,
                "skills": _skill_mentions(text, skill_names),
                "permissions": clean_permissions,
                "access": _access_summary(clean_permissions),
            },
            "prompt": body.strip(),
            "raw": text,
        }

    def _parse_skill(self, root: Path, warnings: list[str], env_id: str) -> dict[str, Any] | None:
        skill_file = root / "SKILL.md"
        if not skill_file.is_file():
            return None
        try:
            text = skill_file.read_text(encoding="utf-8")
        except OSError, UnicodeDecodeError:
            warnings.append(f"{env_id}: не удалось прочитать скилл {root.name}")
            return None
        fields, _permissions, body = parse_frontmatter(text)
        text_files: list[dict[str, Any]] = []
        text_paths: set[str] = set()
        files_count = 0
        size_bytes = 0
        for path in sorted(root.rglob("*")):
            if not path.is_file() or path.is_symlink():
                continue
            try:
                stat = path.stat()
            except OSError:
                continue
            files_count += 1
            size_bytes += stat.st_size
            relative = path.relative_to(root).as_posix()
            if _is_text_file(path):
                text_files.append({"path": relative, "size_bytes": stat.st_size})
                text_paths.add(relative)
        return {
            "summary": {
                "environment": env_id,
                "name": root.name,
                "description": fields.get("description", ""),
                "category": _skill_category(root.name),
                "agents": [],
                "projects": [],
                "files_count": files_count,
                "text_files_count": len(text_files),
                "size_bytes": size_bytes,
                "usage_count": 0,
                "last_used_at": None,
            },
            "content": body.strip(),
            "files": text_files,
            "text_paths": text_paths,
            "root": root,
        }

    def _parse_commands(self, config_dir: Path, warnings: list[str], env_id: str) -> list[dict[str, Any]]:
        commands_dir = config_dir / "commands"
        if not commands_dir.is_dir():
            return []
        result: list[dict[str, Any]] = []
        for path in sorted(commands_dir.glob("*.md")):
            if not path.is_file():
                continue
            try:
                text = path.read_text(encoding="utf-8")
            except OSError, UnicodeDecodeError:
                warnings.append(f"{env_id}: не удалось прочитать команду {path.name}")
                continue
            fields, _permissions, _body = parse_frontmatter(text)
            result.append(
                {
                    "environment": env_id,
                    "name": path.stem,
                    "description": fields.get("description", ""),
                    "agent": fields.get("agent") or None,
                }
            )
        return result

    def _hidden_agents(self, config_dir: Path, warnings: list[str], env_id: str) -> set[str]:
        path = config_dir / "opencode.json"
        if not path.is_file():
            return set()
        try:
            raw = json.loads(path.read_text(encoding="utf-8"))
        except OSError, ValueError, UnicodeDecodeError:
            warnings.append(f"{env_id}: не удалось прочитать opencode.json")
            return set()
        if not isinstance(raw, dict):
            return set()
        agents_raw = raw.get("agents")
        if not isinstance(agents_raw, dict):
            return set()
        hidden: set[str] = set()
        for name, value in agents_raw.items():
            if isinstance(value, dict) and value.get("hidden") is True and isinstance(name, str):
                hidden.add(name)
        return hidden

    def _skill_usage(self, warnings: list[str]) -> dict[str, Any]:
        runs_dir = self.sources.runs_dir
        result: dict[str, Any] = {"runs_scanned": 0, "skills": {}}
        if not runs_dir.is_dir():
            return result
        try:
            logs = [item for item in runs_dir.glob("*.log") if item.is_file()]
            logs.sort(key=lambda item: item.stat().st_mtime, reverse=True)
        except OSError as exc:
            logger.warning("Каталог логов запусков: %s", type(exc).__name__)
            warnings.append("Не удалось прочитать каталог логов запусков")
            return result
        scanned = 0
        skipped = 0
        for path in logs[:MAX_USAGE_LOGS]:
            skills, modified = self._skills_in_log(path, warnings)
            if skills is None:
                skipped += 1
                continue
            scanned += 1
            last_at = int(modified * 1000)
            for skill in skills:
                entry = result["skills"].setdefault(skill, {"count": 0, "last_at": None})
                entry["count"] += 1
                if entry["last_at"] is None or last_at > entry["last_at"]:
                    entry["last_at"] = last_at
        result["runs_scanned"] = scanned
        if skipped:
            result["skipped_logs"] = skipped
        return result

    def _skills_in_log(self, path: Path, warnings: list[str]) -> tuple[list[str] | None, float]:
        try:
            stat = path.stat()
        except OSError:
            return None, 0.0
        cached = self._log_cache.get(path)
        if cached is not None and cached[0] == stat.st_mtime_ns and cached[1] == stat.st_size:
            return cached[2], stat.st_mtime
        if stat.st_size > MAX_LOG_PARSE_BYTES:
            if len(warnings) < MAX_RECENT_RUNS:
                warnings.append(f"Лог {path.name} пропущен: слишком большой")
            return None, stat.st_mtime
        found: list[str] = []
        try:
            with path.open("r", encoding="utf-8", errors="replace") as handle:
                for line in handle:
                    line = line.strip()
                    if not line or '"skill"' not in line:
                        continue
                    try:
                        event = json.loads(line)
                    except ValueError:
                        continue
                    if not isinstance(event, dict) or event.get("type") != "tool_use":
                        continue
                    part = event.get("part")
                    if not isinstance(part, dict) or part.get("tool") != "skill":
                        continue
                    state = part.get("state")
                    if not isinstance(state, dict):
                        continue
                    tool_input = state.get("input")
                    if not isinstance(tool_input, dict):
                        continue
                    skill = tool_input.get("id") or tool_input.get("name")
                    if isinstance(skill, str) and SKILL_NAME_RE.fullmatch(skill) and skill not in found:
                        found.append(skill)
        except OSError:
            return None, stat.st_mtime
        self._log_cache[path] = (stat.st_mtime_ns, stat.st_size, found)
        return found, stat.st_mtime

    def _recent_runs(self, dispatcher_status: dict[str, Any]) -> list[dict[str, Any]]:
        jobs_by_log: dict[str, dict[str, Any]] = {}
        recent_jobs = dispatcher_status.get("recent_jobs")
        if isinstance(recent_jobs, list):
            for job in recent_jobs:
                if not isinstance(job, dict):
                    continue
                log_name = job.get("log_name")
                if isinstance(log_name, str) and log_name and log_name not in jobs_by_log:
                    jobs_by_log[log_name] = job
        last_job = dispatcher_status.get("last_job")
        if isinstance(last_job, dict):
            last_log = last_job.get("log_name")
            if isinstance(last_log, str) and last_log and last_log not in jobs_by_log:
                jobs_by_log[last_log] = last_job
        raw_logs = dispatcher_status.get("logs")
        source: list[dict[str, Any]] = []
        if isinstance(raw_logs, list):
            for item in raw_logs:
                if isinstance(item, dict):
                    source.append(item)
        if not source:
            runs_dir = self.sources.runs_dir
            if runs_dir.is_dir():
                try:
                    paths = sorted(
                        (item for item in runs_dir.glob("*.log") if item.is_file()),
                        key=lambda item: item.stat().st_mtime,
                        reverse=True,
                    )[:MAX_RECENT_RUNS]
                except OSError:
                    paths = []
                for path in paths:
                    match = LOG_META_RE.fullmatch(path.name)
                    try:
                        stat = path.stat()
                    except OSError:
                        continue
                    source.append(
                        {
                            "name": path.name,
                            "size_bytes": stat.st_size,
                            "size_kb": round(stat.st_size / 1024, 1),
                            "modified_at": _ms_to_iso(stat.st_mtime * 1000),
                            "issue": match.group(2) if match else None,
                            "role": match.group(3) if match else None,
                        }
                    )
        recent: list[dict[str, Any]] = []
        for item in source[:MAX_RECENT_RUNS]:
            name = item.get("name")
            job = jobs_by_log.get(name) if isinstance(name, str) else None
            issue = item.get("issue")
            role = item.get("role")
            if isinstance(job, dict):
                if not issue:
                    issue = job.get("issue")
                if not role:
                    role = job.get("role")
            outcome = job.get("outcome") if isinstance(job, dict) else None
            agent = job.get("agent") if isinstance(job, dict) else None
            recent.append(
                {
                    "name": name,
                    "issue": issue,
                    "role": role,
                    "modified_at": item.get("modified_at"),
                    "size_bytes": item.get("size_bytes"),
                    "outcome": outcome if isinstance(outcome, str) and outcome else None,
                    "agent": agent if isinstance(agent, str) and agent else None,
                }
            )
        return recent

    def _build(self) -> dict[str, Any]:
        warnings: list[str] = []
        dispatcher_config = self._read_dispatcher_config(warnings)
        raw_users = dispatcher_config.get("users")
        users = raw_users if isinstance(raw_users, dict) else {}
        raw_projects = dispatcher_config.get("projects")
        projects_cfg = raw_projects if isinstance(raw_projects, dict) else {}
        raw_roles = dispatcher_config.get("default_roles")
        roles_cfg = raw_roles if isinstance(raw_roles, dict) else {}

        projects: list[dict[str, Any]] = []
        for name, value in projects_cfg.items():
            if not isinstance(name, str) or not isinstance(value, dict):
                continue
            skills_raw = value.get("skills")
            projects.append(
                {
                    "name": name,
                    "github_repo": (
                        value.get("github_repo") if isinstance(value.get("github_repo"), str) else None
                    ),
                    "skills": [str(item) for item in skills_raw if isinstance(item, str)]
                    if isinstance(skills_raw, list)
                    else [],
                }
            )

        # Пользователь диспетчера → окружение: по префиксу имён его агентов (kate-* → kate).
        user_for_env: dict[str, tuple[str, dict[str, str]]] = {}
        for user, user_cfg in users.items():
            if not isinstance(user, str) or not isinstance(user_cfg, dict):
                continue
            agents_map = user_cfg.get("agents")
            if not isinstance(agents_map, dict):
                continue
            clean_map = {
                str(role): str(agent)
                for role, agent in agents_map.items()
                if isinstance(role, str) and isinstance(agent, str) and agent
            }
            for env_id in self.sources.environments:
                matches = sum(1 for agent in clean_map.values() if agent.startswith(f"{env_id}-"))
                if matches and env_id not in user_for_env:
                    user_for_env[env_id] = (user, clean_map)

        role_owner: dict[str, str] = {}
        for _user, agents_map in user_for_env.values():
            for role, agent in agents_map.items():
                role_owner.setdefault(agent, role)
        for user_cfg in users.values():
            if isinstance(user_cfg, dict) and isinstance(user_cfg.get("agents"), dict):
                for role, agent in user_cfg["agents"].items():
                    if isinstance(role, str) and isinstance(agent, str):
                        role_owner.setdefault(agent, role)

        usage = self._skill_usage(warnings)
        dispatcher_status = self._read_dispatcher_status(warnings)
        active_jobs = dispatcher_status.get("active_jobs")
        if not isinstance(active_jobs, list):
            active_jobs = []
        last_job = dispatcher_status.get("last_job")
        if not isinstance(last_job, dict):
            last_job = None
        recent_runs = self._recent_runs(dispatcher_status)

        env_overview_list: list[dict[str, Any]] = []
        env_internal: dict[str, dict[str, Any]] = {}
        all_agents: list[dict[str, Any]] = []
        all_skills: list[dict[str, Any]] = []
        all_commands: list[dict[str, Any]] = []
        roles_out: list[dict[str, Any]] = []

        for env_id, env in self.sources.environments.items():
            config_dir = env.config_dir
            if not config_dir.is_dir():
                warnings.append(f"{env_id}: каталог конфигурации не найден")
            skills: dict[str, dict[str, Any]] = {}
            skills_dir = config_dir / "skills"
            if skills_dir.is_dir():
                for child in sorted(skills_dir.iterdir()):
                    if not child.is_dir():
                        continue
                    if not SKILL_NAME_RE.fullmatch(child.name):
                        continue
                    parsed = self._parse_skill(child, warnings, env_id)
                    if parsed is not None:
                        skills[child.name] = parsed
            skill_names = sorted(skills)
            skill_summaries = [skills[name]["summary"] for name in skill_names]

            hidden = self._hidden_agents(config_dir, warnings, env_id)
            agents: dict[str, dict[str, Any]] = {}
            agents_dir = config_dir / "agents"
            env_role_agents: dict[str, str] = {}
            if env_id in user_for_env:
                _user, agents_map = user_for_env[env_id]
                for role, agent in agents_map.items():
                    env_role_agents[role] = agent
            if agents_dir.is_dir():
                for path in sorted(agents_dir.glob("*.md")):
                    if not path.is_file():
                        continue
                    agent = self._parse_agent(
                        path,
                        skill_names,
                        path.stem in hidden,
                        role_owner.get(path.stem),
                    )
                    if agent is None:
                        warnings.append(f"{env_id}: не удалось прочитать агента {path.name}")
                        continue
                    agent["summary"]["environment"] = env_id
                    agents[path.stem] = agent
            env_role_agents = {role: agent for role, agent in env_role_agents.items() if agent in agents}

            for agent in agents.values():
                for skill_name in agent["summary"]["skills"]:
                    if skill_name in skills:
                        skills[skill_name]["summary"]["agents"].append(agent["summary"]["name"])
            for skill in skills.values():
                skill["summary"]["agents"].sort()
                skill["summary"]["projects"] = [
                    project["name"] for project in projects if skill["summary"]["name"] in project["skills"]
                ]
                usage_entry = usage["skills"].get(skill["summary"]["name"])
                if isinstance(usage_entry, dict):
                    skill["summary"]["usage_count"] = int(usage_entry.get("count") or 0)
                    skill["summary"]["last_used_at"] = usage_entry.get("last_at")

            commands = self._parse_commands(config_dir, warnings, env_id)
            all_commands.extend(commands)

            agent_summaries = [agents[name]["summary"] for name in sorted(agents)]
            all_agents.extend(agent_summaries)
            all_skills.extend(skill_summaries)

            env_entry = {
                "id": env.id,
                "title": env.title,
                "port": env.port,
                "config_dir": str(config_dir),
                "agent_count": len(agents),
                "skill_count": len(skills),
                "role_agents": env_role_agents,
            }
            env_overview_list.append(env_entry)
            env_internal[env.id] = {
                "agents": agents,
                "skills": skills,
                "overview": env_entry,
            }

        role_keys: list[str] = [key for key in roles_cfg if isinstance(key, str)]
        for user_cfg in users.values():
            if not isinstance(user_cfg, dict) or not isinstance(user_cfg.get("agents"), dict):
                continue
            for role_key in user_cfg["agents"]:
                if isinstance(role_key, str) and role_key and role_key not in role_keys:
                    role_keys.append(role_key)
        for role_key in role_keys:
            raw_cfg = roles_cfg.get(role_key)
            cfg = raw_cfg if isinstance(raw_cfg, dict) else {}
            env_agents: dict[str, str] = {}
            agents_in_role: list[str] = []
            for env_id, entry in env_internal.items():
                agent_name = entry["overview"]["role_agents"].get(role_key)
                if agent_name:
                    env_agents[env_id] = agent_name
            for user_cfg in users.values():
                if not isinstance(user_cfg, dict) or not isinstance(user_cfg.get("agents"), dict):
                    continue
                agent_name = user_cfg["agents"].get(role_key)
                if isinstance(agent_name, str) and agent_name and agent_name not in agents_in_role:
                    agents_in_role.append(agent_name)

            def _opt(key: str, role: dict[str, Any] = cfg) -> Any:
                value = role.get(key)
                return value if isinstance(value, (str, bool)) else None

            fallback_label = ROLE_TITLES.get(role_key, role_key)
            roles_out.append(
                {
                    "key": role_key,
                    "label": cfg.get("label") if isinstance(cfg.get("label"), str) else fallback_label,
                    "agents": agents_in_role,
                    "env_agents": env_agents,
                    "trigger_status": _opt("trigger_status"),
                    "in_progress_status": _opt("in_progress_status"),
                    "success_status": _opt("success_status"),
                    "non_git_success_status": _opt("non_git_success_status"),
                    "failure_status": _opt("failure_status"),
                    "ci_failed_status": _opt("ci_failed_status"),
                    "success_tag": _opt("success_tag"),
                    "any_status": _opt("any_status") is True,
                }
            )

        overview = {
            "generated_at": _now_iso(),
            "environments": env_overview_list,
            "agents": all_agents,
            "skills": all_skills,
            "roles": roles_out,
            "projects": projects,
            "commands": all_commands,
            "active_jobs": active_jobs[:10],
            "last_job": last_job,
            "recent_runs": recent_runs,
            "usage": usage,
            "warnings": warnings,
        }
        return {"overview": overview, "environments": env_internal}
