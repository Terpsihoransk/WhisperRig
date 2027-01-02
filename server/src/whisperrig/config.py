from __future__ import annotations

import logging
import os
import tomllib
from dataclasses import dataclass, field
from pathlib import Path

from .jarvis import DEFAULT_JARVIS_TOKEN_FILE, DEFAULT_JARVIS_URL
from .leads import (
    DEFAULT_LEADS_OWNER,
    DEFAULT_LEADS_TOKEN_FILE,
    DEFAULT_LEADS_URL,
    is_loopback_url,
)

logger = logging.getLogger(__name__)

DEFAULT_CONFIG_PATH = Path("~/.config/whisperrig/config.toml")
DEFAULT_DATA_DIR = Path("~/.local/share/whisperrig")
DEFAULT_YOUTRACK_URL = "https://youtrack.example.com"
DEFAULT_YOUTRACK_TOKENS = {
    "kate": Path("~/.config/youtrack-token-kate"),
    "stepan": Path("~/.config/youtrack-token"),
}


@dataclass(frozen=True)
class OpenCodeInstance:
    service_file: Path
    port: int


@dataclass(frozen=True)
class OpenCodeUsageAccount:
    id: str
    label: str
    auth_file: Path


DEFAULT_OPENCODE_INSTANCES = {
    "kate": OpenCodeInstance(Path("~/.config/opencode/service.json"), 49374),
    "stepan": OpenCodeInstance(Path("~/.config/opencode-stepan/service.json"), 49375),
}


@dataclass(frozen=True)
class Settings:
    host: str = "127.0.0.1"
    port: int = 8787
    data_dir: Path = DEFAULT_DATA_DIR
    db_path: Path = DEFAULT_DATA_DIR / "whisperrig.db"
    web_dir: Path = DEFAULT_DATA_DIR / "web"
    cookie_secure: bool = True
    session_max_age_seconds: int = 30 * 24 * 3600
    login_max_attempts: int = 5
    login_window_seconds: int = 300
    login_lockout_seconds: int = 900
    dashboard_interval_seconds: float = 2.0
    ws_heartbeat_seconds: float = 20.0
    ws_client_timeout_seconds: float = 60.0
    notifications_interval_seconds: float = 15.0
    action_confirm_ttl_seconds: float = 120.0
    call_ttl_seconds: float = 90.0
    opencode_watch_retry_seconds: float = 5.0
    pc_ssh_host: str = "pc"
    pc_timeout_seconds: float = 8.0
    server_label: str = "Сервер"
    pc_label: str = "ПК"
    jarvis_url: str = DEFAULT_JARVIS_URL
    jarvis_token_file: Path = DEFAULT_JARVIS_TOKEN_FILE
    leads_enabled: bool = False
    leads_url: str = DEFAULT_LEADS_URL
    leads_token_file: Path = DEFAULT_LEADS_TOKEN_FILE
    leads_owner: str = DEFAULT_LEADS_OWNER
    youtrack_url: str = DEFAULT_YOUTRACK_URL
    youtrack_tokens: dict[str, Path] = field(
        default_factory=lambda: {name: path.expanduser() for name, path in DEFAULT_YOUTRACK_TOKENS.items()}
    )
    opencode_instances: dict[str, OpenCodeInstance] = field(
        default_factory=lambda: {
            name: OpenCodeInstance(cfg.service_file.expanduser(), cfg.port)
            for name, cfg in DEFAULT_OPENCODE_INSTANCES.items()
        }
    )
    opencode_usage_accounts: tuple[OpenCodeUsageAccount, ...] = ()


def _as_int(value: object, name: str, minimum: int, maximum: int | None = None) -> int:
    if isinstance(value, bool) or not isinstance(value, int):
        raise ValueError(f"Параметр {name} должен быть целым числом")
    if value < minimum or (maximum is not None and value > maximum):
        raise ValueError(f"Параметр {name} вне допустимого диапазона")
    return value


def _as_float(value: object, name: str, minimum: float) -> float:
    if isinstance(value, bool) or not isinstance(value, (int, float)):
        raise ValueError(f"Параметр {name} должен быть числом")
    result = float(value)
    if result < minimum:
        raise ValueError(f"Параметр {name} вне допустимого диапазона")
    return result


def _path(value: object, default: Path, name: str) -> Path:
    if value is None:
        return default.expanduser()
    if not isinstance(value, str) or not value.strip():
        raise ValueError(f"Параметр {name} должен быть непустой строкой")
    return Path(value).expanduser()


def settings_from_path(path: Path | None = None) -> Settings:
    path = (path or DEFAULT_CONFIG_PATH).expanduser()
    raw: dict[str, object] = {}
    if path.exists():
        mode = path.stat().st_mode & 0o777
        if mode & 0o077:
            logger.warning("Права файла %s — %o, должны быть 600", path, mode)
        try:
            raw = tomllib.loads(path.read_text(encoding="utf-8"))
        except tomllib.TOMLDecodeError as exc:
            raise ValueError(f"Некорректный TOML в {path}: {exc}") from exc

    data_dir = _path(raw.get("data_dir"), DEFAULT_DATA_DIR, "data_dir")
    db_default = data_dir / "whisperrig.db"
    web_default = data_dir / "web"
    host = raw.get("host", "127.0.0.1")
    if not isinstance(host, str) or not host.strip():
        raise ValueError("Параметр host должен быть непустой строкой")
    cookie_secure = raw.get("cookie_secure", True)
    if not isinstance(cookie_secure, bool):
        raise ValueError("Параметр cookie_secure должен быть true или false")

    opencode_instances = {
        name: OpenCodeInstance(cfg.service_file.expanduser(), cfg.port)
        for name, cfg in DEFAULT_OPENCODE_INSTANCES.items()
    }
    opencode_raw = raw.get("opencode", {})
    if not isinstance(opencode_raw, dict):
        raise ValueError("Секция opencode должна быть таблицей")
    instances_raw = opencode_raw.get("instances")
    if instances_raw is not None:
        if not isinstance(instances_raw, dict):
            raise ValueError("Секция opencode.instances должна быть таблицей")
        for name, value in instances_raw.items():
            if not isinstance(name, str) or not name.strip():
                raise ValueError("Имя пользователя в opencode.instances должно быть непустой строкой")
            if not isinstance(value, dict):
                raise ValueError("Экземпляр в opencode.instances должен быть таблицей")
            key = name.strip().lower()
            base = DEFAULT_OPENCODE_INSTANCES.get(key)
            if value.get("service_file") is None:
                if base is None:
                    raise ValueError(f"Параметр opencode.instances.{name}.service_file обязателен")
                service_file = base.service_file.expanduser()
            else:
                service_file = _path(
                    value.get("service_file"), Path(), f"opencode.instances.{name}.service_file"
                )
            if value.get("port") is None:
                if base is None:
                    raise ValueError(f"Параметр opencode.instances.{name}.port обязателен")
                port = base.port
            else:
                port = _as_int(value.get("port"), f"opencode.instances.{name}.port", 1, 65535)
            opencode_instances[key] = OpenCodeInstance(service_file, port)

    opencode_usage_accounts: list[OpenCodeUsageAccount] = []
    usage_accounts_raw = opencode_raw.get("usage_accounts")
    if usage_accounts_raw is not None:
        if not isinstance(usage_accounts_raw, list):
            raise ValueError("Секция opencode.usage_accounts должна быть массивом таблиц")
        seen_accounts: set[str] = set()
        for index, value in enumerate(usage_accounts_raw):
            if not isinstance(value, dict):
                raise ValueError(f"Элемент opencode.usage_accounts[{index}] должен быть таблицей")
            raw_id = value.get("id")
            if not isinstance(raw_id, str) or not raw_id.strip():
                raise ValueError(f"Параметр opencode.usage_accounts[{index}].id должен быть непустой строкой")
            account_id = raw_id.strip()
            if account_id in seen_accounts:
                raise ValueError(f"Повторяющийся id в opencode.usage_accounts: {account_id}")
            seen_accounts.add(account_id)
            raw_label = value.get("label", account_id)
            if not isinstance(raw_label, str) or not raw_label.strip():
                raise ValueError(
                    f"Параметр opencode.usage_accounts[{index}].label должен быть непустой строкой"
                )
            if value.get("auth_file") is None:
                raise ValueError(f"Параметр opencode.usage_accounts[{index}].auth_file обязателен")
            auth_file = _path(value.get("auth_file"), Path(), f"opencode.usage_accounts[{index}].auth_file")
            opencode_usage_accounts.append(
                OpenCodeUsageAccount(id=account_id, label=raw_label.strip(), auth_file=auth_file)
            )

    pc_raw = raw.get("pc", {})
    if not isinstance(pc_raw, dict):
        raise ValueError("Секция pc должна быть таблицей")
    pc_ssh_host = pc_raw.get("ssh_host", "pc")
    if not isinstance(pc_ssh_host, str) or not pc_ssh_host.strip():
        raise ValueError("Параметр pc.ssh_host должен быть непустой строкой")
    pc_timeout_seconds = _as_float(pc_raw.get("timeout_seconds", 8.0), "pc.timeout_seconds", 1.0)

    ui_raw = raw.get("ui", {})
    if not isinstance(ui_raw, dict):
        raise ValueError("Секция ui должна быть таблицей")
    server_label = ui_raw.get("server_label", "Сервер")
    if not isinstance(server_label, str) or not server_label.strip():
        raise ValueError("Параметр ui.server_label должен быть непустой строкой")
    pc_label = ui_raw.get("pc_label", "ПК")
    if not isinstance(pc_label, str) or not pc_label.strip():
        raise ValueError("Параметр ui.pc_label должен быть непустой строкой")

    jarvis_raw = raw.get("jarvis", {})
    if not isinstance(jarvis_raw, dict):
        raise ValueError("Секция jarvis должна быть таблицей")
    jarvis_url = jarvis_raw.get("url", DEFAULT_JARVIS_URL)
    if not isinstance(jarvis_url, str) or not jarvis_url.strip():
        raise ValueError("Параметр jarvis.url должен быть непустой строкой")
    jarvis_token_file = _path(jarvis_raw.get("token_file"), DEFAULT_JARVIS_TOKEN_FILE, "jarvis.token_file")

    leads_raw = raw.get("leads", {})
    if not isinstance(leads_raw, dict):
        raise ValueError("Секция leads должна быть таблицей")
    leads_enabled = leads_raw.get("enabled", False)
    if not isinstance(leads_enabled, bool):
        raise ValueError("Параметр leads.enabled должен быть true или false")
    leads_url = leads_raw.get("url", DEFAULT_LEADS_URL)
    if not isinstance(leads_url, str) or not leads_url.strip():
        raise ValueError("Параметр leads.url должен быть непустой строкой")
    leads_url = leads_url.strip().rstrip("/")
    if not is_loopback_url(leads_url):
        raise ValueError("Параметр leads.url должен указывать на loopback-адрес")
    leads_token_file = _path(leads_raw.get("token_file"), DEFAULT_LEADS_TOKEN_FILE, "leads.token_file")
    leads_owner = leads_raw.get("owner", DEFAULT_LEADS_OWNER)
    if not isinstance(leads_owner, str) or not leads_owner.strip():
        raise ValueError("Параметр leads.owner должен быть непустой строкой")
    leads_owner = leads_owner.strip().lower()

    youtrack_raw = raw.get("youtrack", {})
    if not isinstance(youtrack_raw, dict):
        raise ValueError("Секция youtrack должна быть таблицей")
    youtrack_url = youtrack_raw.get("url", DEFAULT_YOUTRACK_URL)
    if not isinstance(youtrack_url, str) or not youtrack_url.strip():
        raise ValueError("Параметр youtrack.url должен быть непустой строкой")
    tokens_raw = youtrack_raw.get("tokens")
    if tokens_raw is None:
        youtrack_tokens = {name: path.expanduser() for name, path in DEFAULT_YOUTRACK_TOKENS.items()}
    else:
        if not isinstance(tokens_raw, dict):
            raise ValueError("Секция youtrack.tokens должна быть таблицей")
        youtrack_tokens = {}
        for name, value in tokens_raw.items():
            if not isinstance(name, str) or not name.strip():
                raise ValueError("Имя пользователя в youtrack.tokens должно быть непустой строкой")
            youtrack_tokens[name.strip().lower()] = _path(value, Path(), f"youtrack.tokens.{name}")

    return Settings(
        host=host.strip(),
        port=_as_int(raw.get("port", 8787), "port", 1, 65535),
        data_dir=data_dir,
        db_path=_path(raw.get("db_path"), db_default, "db_path"),
        web_dir=_path(raw.get("web_dir"), web_default, "web_dir"),
        cookie_secure=cookie_secure,
        session_max_age_seconds=_as_int(
            raw.get("session_max_age_seconds", 30 * 24 * 3600), "session_max_age_seconds", 60
        ),
        login_max_attempts=_as_int(raw.get("login_max_attempts", 5), "login_max_attempts", 1, 100),
        login_window_seconds=_as_int(raw.get("login_window_seconds", 300), "login_window_seconds", 1),
        login_lockout_seconds=_as_int(raw.get("login_lockout_seconds", 900), "login_lockout_seconds", 1),
        dashboard_interval_seconds=_as_float(
            raw.get("dashboard_interval_seconds", 2.0), "dashboard_interval_seconds", 0.01
        ),
        ws_heartbeat_seconds=_as_float(raw.get("ws_heartbeat_seconds", 20.0), "ws_heartbeat_seconds", 0.01),
        ws_client_timeout_seconds=_as_float(
            raw.get("ws_client_timeout_seconds", 60.0), "ws_client_timeout_seconds", 0.01
        ),
        notifications_interval_seconds=_as_float(
            raw.get("notifications_interval_seconds", 15.0),
            "notifications_interval_seconds",
            0.0,
        ),
        action_confirm_ttl_seconds=_as_float(
            raw.get("action_confirm_ttl_seconds", 120.0), "action_confirm_ttl_seconds", 1.0
        ),
        call_ttl_seconds=_as_float(raw.get("call_ttl_seconds", 90.0), "call_ttl_seconds", 1.0),
        opencode_watch_retry_seconds=_as_float(
            raw.get("opencode_watch_retry_seconds", 5.0),
            "opencode_watch_retry_seconds",
            0.05,
        ),
        pc_ssh_host=pc_ssh_host.strip(),
        pc_timeout_seconds=pc_timeout_seconds,
        server_label=server_label.strip(),
        pc_label=pc_label.strip(),
        jarvis_url=jarvis_url.strip(),
        jarvis_token_file=jarvis_token_file,
        leads_enabled=leads_enabled,
        leads_url=leads_url,
        leads_token_file=leads_token_file,
        leads_owner=leads_owner,
        youtrack_url=youtrack_url.strip().rstrip("/"),
        youtrack_tokens=youtrack_tokens,
        opencode_instances=opencode_instances,
        opencode_usage_accounts=tuple(opencode_usage_accounts),
    )


def default_config_path() -> Path:
    override = os.environ.get("WHISPERRIG_CONFIG")
    return Path(override).expanduser() if override else DEFAULT_CONFIG_PATH.expanduser()
