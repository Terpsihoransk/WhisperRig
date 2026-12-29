"""Сбор метрик сервера, статусов сервисов и проверок для дашборда.

Все внешние источники (файлы /proc и /sys, systemctl, docker, HTTP/TCP,
OpenCode Go) передаются через InspectorSources, чтобы тесты подменяли их
фейками без живых сервисов.
"""

from __future__ import annotations

import json
import logging
import os
import socket
import subprocess
import threading
import time
import urllib.error
import urllib.request
from collections.abc import Callable, Sequence
from dataclasses import dataclass
from datetime import UTC, datetime
from pathlib import Path
from typing import Any

from .config import OpenCodeUsageAccount

logger = logging.getLogger(__name__)

MICROCENTS_PER_USD = 100_000_000


def usage_accounts(usage: dict[str, Any]) -> list[dict[str, Any]]:
    """Вернуть список аккаунтов OpenCode Go; поддерживает и старый снимок без accounts."""
    raw = usage.get("accounts")
    if isinstance(raw, list) and raw:
        return [item for item in raw if isinstance(item, dict)]
    return [usage]


def extract_opencode_go_key(auth: Any) -> str | None:
    """Извлечь ключ opencode-go из auth.json OpenCode или вывода `opencode auth export`."""
    if isinstance(auth, dict):
        provider = auth.get("opencode-go")
        if isinstance(provider, dict):
            key = provider.get("key")
            if isinstance(key, str) and key:
                return key
        if auth.get("integrationID") == "opencode-go":
            value = auth.get("value")
            if isinstance(value, dict):
                key = value.get("key")
                if isinstance(key, str) and key:
                    return key
        return None
    if isinstance(auth, list):
        fallback: str | None = None
        for item in auth:
            if not isinstance(item, dict) or item.get("integrationID") != "opencode-go":
                continue
            value = item.get("value")
            if not isinstance(value, dict):
                continue
            key = value.get("key")
            if not isinstance(key, str) or not key:
                continue
            if item.get("active") is not False:
                return key
            if fallback is None:
                fallback = key
        return fallback
    return None


NETWORK_INTERFACES = ("enp2s0", "wlp3s0")
SENSORS = (
    ("cpu", "CPU (Tctl)", "k10temp"),
    ("gpu", "GPU (edge)", "amdgpu"),
    ("nvme", "NVMe", "nvme"),
)
USER_SERVICES = (
    ("youtrack-dispatcher", "Диспетчер YouTrack"),
    ("jarvis-voice", "Джарвис"),
    ("opencode-server", "Экземпляр OpenCode (kate)"),
    ("opencode-server-stepan", "Экземпляр OpenCode (stepan)"),
    ("opentunnel-default", "OpenTunnel"),
    ("yandex-disk", "Яндекс Диск"),
    ("aurora-tunnel", "Aurora tunnel"),
    ("whisperrig", "WhisperRig"),
)
HTTP_CHECKS = (
    ("app", "Приложение :5222", "http://127.0.0.1:5222/actuator/health"),
    ("prometheus", "Prometheus", "http://127.0.0.1:9090/-/healthy"),
    ("grafana", "Grafana", "http://127.0.0.1:3000/api/health"),
    ("youtrack", "YouTrack", "http://127.0.0.1:8080/"),
)
PLAN_NAMES = {
    "go": "OpenCode Go",
    "go-plus": "OpenCode Go Plus",
    "go-teams": "OpenCode Go Teams",
}
USAGE_WINDOWS = (
    ("fiveHour", "За пять часов"),
    ("week", "За неделю"),
    ("month", "За месяц"),
)
BACKUP_OK_SECONDS = 4 * 86400
BACKUP_WARN_SECONDS = 7 * 86400


@dataclass(frozen=True)
class CommandResult:
    returncode: int
    stdout: str
    stderr: str


def _bounded_body(response):
    data = response.read(4 * 1024 * 1024 + 1)
    if len(data) > 4 * 1024 * 1024:
        raise ValueError("Слишком большой ответ")
    return data


def run_command(args: Sequence[str], timeout: float = 2.0) -> CommandResult:
    completed = subprocess.run(
        list(args),
        capture_output=True,
        text=True,
        timeout=timeout,
        check=False,
    )
    return CommandResult(completed.returncode, completed.stdout, completed.stderr)


def http_check(url: str, timeout: float = 1.2) -> tuple[bool, str]:
    try:
        with urllib.request.urlopen(url, timeout=timeout) as response:
            status = int(response.status)
    except urllib.error.HTTPError as exc:
        return False, f"HTTP {exc.code}"
    except TimeoutError:
        return False, "таймаут"
    except urllib.error.URLError as exc:
        reason = exc.reason
        if isinstance(reason, TimeoutError):
            return False, "таймаут"
        return False, "нет соединения"
    except OSError:
        return False, "нет соединения"
    return status == 200, f"HTTP {status}"


def http_health_check(url: str, timeout: float = 1.2) -> tuple[bool, str]:
    try:
        with urllib.request.urlopen(url, timeout=timeout) as response:
            status = int(response.status)
            body = _bounded_body(response).decode("utf-8", errors="replace")
    except urllib.error.HTTPError as exc:
        return False, f"HTTP {exc.code}"
    except TimeoutError:
        return False, "таймаут"
    except urllib.error.URLError as exc:
        reason = exc.reason
        if isinstance(reason, TimeoutError):
            return False, "таймаут"
        return False, "нет соединения"
    except OSError:
        return False, "нет соединения"
    if status != 200:
        return False, f"HTTP {status}"
    try:
        payload = json.loads(body)
    except ValueError:
        return False, "некорректный ответ health"
    health = payload.get("status") if isinstance(payload, dict) else None
    if health == "UP":
        return True, "status UP"
    if isinstance(health, str) and health:
        return False, f"status {health}"
    return False, "некорректный ответ health"


def tcp_check(host: str, port: int, timeout: float = 1.0) -> tuple[bool, str]:
    try:
        with socket.create_connection((host, port), timeout=timeout):
            pass
    except TimeoutError:
        return False, f"порт {port}: таймаут"
    except OSError:
        return False, f"порт {port} недоступен"
    return True, f"порт {port} доступен"


def fetch_json(url: str, headers: dict[str, str], timeout: float = 8.0) -> dict[str, Any]:
    request = urllib.request.Request(url, headers=headers)
    with urllib.request.urlopen(request, timeout=timeout) as response:
        data = json.loads(_bounded_body(response).decode("utf-8"))
    if not isinstance(data, dict):
        raise ValueError("ожидался JSON-объект")
    return data


def now_iso() -> str:
    return datetime.now(UTC).isoformat(timespec="seconds")


def format_age_ru(seconds: int) -> str:
    if seconds < 5:
        return "только что"
    if seconds < 60:
        return f"{seconds} с назад"
    if seconds < 3600:
        return f"{seconds // 60} мин назад"
    if seconds < 86400:
        return f"{seconds // 3600} ч назад"
    return f"{seconds // 86400} дн назад"


@dataclass
class InspectorSources:
    proc_root: Path = Path("/proc")
    sys_root: Path = Path("/sys")
    disk_path: Path = Path("/")
    backup_dir: Path = Path("/mnt/router-backup/backup-server/pg")
    youtrack_backup_dir: Path = Path("/mnt/router-backup/backup-server/youtrack")
    whisperrig_backup_dir: Path = Path("/mnt/router-backup/backup-server/bd-whisperring")
    magic_context_backup_dir: Path = Path("/mnt/router-backup/backup-server/magic-context")
    dispatcher_status_file: Path = Path("~/.local/state/youtrack-dispatcher/status.json")
    jarvis_state_dir: Path = Path("~/voice-assistant/state")
    opencode_auth_file: Path = Path("~/.local/share/opencode/auth.json")
    opencode_usage_accounts: tuple[OpenCodeUsageAccount, ...] = ()
    opencode_go_url: str = "https://opencode.ai/console/api/go/status"
    run_command: Callable[..., CommandResult] = run_command
    http_check: Callable[[str, float], tuple[bool, str]] = http_check
    health_check: Callable[[str, float], tuple[bool, str]] = http_health_check
    tcp_check: Callable[[str, int, float], tuple[bool, str]] = tcp_check
    fetch_json: Callable[[str, dict[str, str], float], dict[str, Any]] = fetch_json
    disk_statvfs: Callable[[str], os.statvfs_result] = os.statvfs
    clock: Callable[[], float] = time.time
    monotonic: Callable[[], float] = time.monotonic
    usage_cache_ttl: float = 120.0
    usage_refresh_background: bool = True

    def __post_init__(self) -> None:
        for name in (
            "proc_root",
            "sys_root",
            "disk_path",
            "backup_dir",
            "youtrack_backup_dir",
            "whisperrig_backup_dir",
            "magic_context_backup_dir",
            "dispatcher_status_file",
            "jarvis_state_dir",
            "opencode_auth_file",
        ):
            value = getattr(self, name)
            setattr(self, name, Path(str(value)).expanduser())


def yandex_disk_daemon_running(run: Callable[..., CommandResult]) -> bool | None:
    """Проверить живой демон yandex-disk: сам unit остаётся active (exited) после падения демона."""
    try:
        result = run(["pgrep", "-f", r"^/usr/bin/yandex-disk( |$)"], timeout=2.0)
    except Exception:  # noqa: BLE001 - источник может упасть любым способом
        return None
    if result.returncode == 0:
        return True
    if result.returncode == 1:
        return False
    return None


def service_deactivation_details(
    unit: str,
    run: Callable[..., CommandResult],
) -> tuple[int | None, int | None]:
    """Вернуть (MainPID, оставшиеся процессы) для службы в состоянии deactivating.

    При KillMode=process systemd может долго держать stop job уже после выхода
    основного процесса; TasksCurrent показывает, сколько процессов ещё осталось в cgroup.
    """
    try:
        result = run(
            ["systemctl", "--user", "show", f"{unit}.service", "-p", "MainPID", "-p", "TasksCurrent"],
            timeout=2.5,
        )
    except Exception:  # noqa: BLE001 - источник может упасть любым способом
        return None, None
    if result.returncode != 0:
        return None, None
    values: dict[str, str] = {}
    for line in result.stdout.splitlines():
        key, sep, value = line.partition("=")
        if sep:
            values[key.strip()] = value.strip()
    main_pid: int | None
    try:
        main_pid = int(values["MainPID"]) if "MainPID" in values else None
    except ValueError:
        main_pid = None
    try:
        tasks = int(values["TasksCurrent"]) if "TasksCurrent" in values else None
    except ValueError:
        tasks = None
    remaining = tasks if main_pid == 0 and tasks is not None and tasks > 0 else None
    return main_pid, remaining


class SystemInspector:
    def __init__(self, sources: InspectorSources | None = None) -> None:
        self.sources = sources or InspectorSources()
        self._lock = threading.Lock()
        self._prev_cpu: tuple[int, int] | None = None
        self._prev_net: dict[str, tuple[float, int, int]] = {}
        self._usage_cache: tuple[float, dict[str, Any]] | None = None
        self._usage_refreshing = False
        self._prime_rates()

    def _prime_rates(self) -> None:
        try:
            self._prev_cpu = self._read_cpu_times()
        except OSError, ValueError, IndexError:
            self._prev_cpu = None
        now = self.sources.monotonic()
        for iface in NETWORK_INTERFACES:
            try:
                rx, tx = self._read_net_counters(iface)
            except OSError, ValueError:
                continue
            self._prev_net[iface] = (now, rx, tx)

    def _read_text(self, path: Path) -> str:
        return path.read_text(encoding="utf-8")

    def _read_cpu_times(self) -> tuple[int, int]:
        line = self._read_text(self.sources.proc_root / "stat").splitlines()[0]
        parts = line.split()
        if not parts or parts[0] != "cpu":
            raise ValueError("нет строки cpu в /proc/stat")
        values = [int(part) for part in parts[1:]]
        total = sum(values)
        idle = (values[3] if len(values) > 3 else 0) + (values[4] if len(values) > 4 else 0)
        return total, idle

    def _read_net_counters(self, iface: str) -> tuple[int, int]:
        base = self.sources.sys_root / "class" / "net" / iface / "statistics"
        rx = int(self._read_text(base / "rx_bytes").strip())
        tx = int(self._read_text(base / "tx_bytes").strip())
        return rx, tx

    def _read_cpu_percent(self, errors: list[str]) -> float | None:
        try:
            total, idle = self._read_cpu_times()
        except OSError, ValueError, IndexError:
            errors.append("Не удалось прочитать /proc/stat")
            return None
        prev = self._prev_cpu
        self._prev_cpu = (total, idle)
        if prev is None:
            return None
        total_delta = total - prev[0]
        idle_delta = idle - prev[1]
        if total_delta <= 0:
            return None
        busy = max(0, total_delta - idle_delta)
        return round(min(100.0, busy * 100.0 / total_delta), 1)

    def _read_network(self, errors: list[str]) -> list[dict[str, Any]]:
        now = self.sources.monotonic()
        items: list[dict[str, Any]] = []
        for iface in NETWORK_INTERFACES:
            item: dict[str, Any] = {
                "interface": iface,
                "rx_kib_per_s": None,
                "tx_kib_per_s": None,
            }
            try:
                rx, tx = self._read_net_counters(iface)
            except OSError, ValueError:
                errors.append(f"Не удалось прочитать счётчики сети {iface}")
                items.append(item)
                continue
            prev = self._prev_net.get(iface)
            self._prev_net[iface] = (now, rx, tx)
            if prev is not None and now > prev[0]:
                dt = now - prev[0]
                rx_delta = max(0, rx - prev[1])
                tx_delta = max(0, tx - prev[2])
                item["rx_kib_per_s"] = round(rx_delta / dt / 1024, 1)
                item["tx_kib_per_s"] = round(tx_delta / dt / 1024, 1)
            items.append(item)
        return items

    def _read_uptime(self, errors: list[str]) -> int | None:
        try:
            raw = self._read_text(self.sources.proc_root / "uptime").split()[0]
            return int(float(raw))
        except OSError, ValueError, IndexError:
            errors.append("Не удалось прочитать /proc/uptime")
            return None

    def _read_load_average(self, errors: list[str]) -> list[float] | None:
        try:
            parts = self._read_text(self.sources.proc_root / "loadavg").split()[:3]
            if len(parts) < 3:
                raise ValueError("неполный loadavg")
            return [float(part) for part in parts]
        except OSError, ValueError:
            errors.append("Не удалось прочитать /proc/loadavg")
            return None

    def _read_cpu_freq(self, errors: list[str]) -> float | None:
        try:
            text = self._read_text(self.sources.proc_root / "cpuinfo")
            mhz = [
                float(line.split(":", 1)[1].strip())
                for line in text.splitlines()
                if line.strip().startswith("cpu MHz")
            ]
            if mhz:
                return round(sum(mhz) / len(mhz) / 1000.0, 2)
        except OSError, ValueError, IndexError:
            pass
        scaling_file = self.sources.sys_root / "devices/system/cpu/cpu0/cpufreq/scaling_cur_freq"
        try:
            khz = int(self._read_text(scaling_file).strip())
            return round(khz / 1_000_000.0, 2)
        except OSError, ValueError:
            errors.append("Не удалось определить частоту CPU")
            return None

    def _read_meminfo(self, errors: list[str]) -> dict[str, int] | None:
        try:
            text = self._read_text(self.sources.proc_root / "meminfo")
        except OSError:
            errors.append("Не удалось прочитать /proc/meminfo")
            return None
        info: dict[str, int] = {}
        for line in text.splitlines():
            if ":" not in line:
                continue
            key, rest = line.split(":", 1)
            parts = rest.split()
            if not parts:
                continue
            try:
                info[key.strip()] = int(parts[0]) * 1024
            except ValueError:
                continue
        return info

    def _read_memory(self, info: dict[str, int] | None, errors: list[str]) -> dict[str, Any] | None:
        if info is None:
            return None
        total = info.get("MemTotal")
        if not total:
            errors.append("Нет MemTotal в /proc/meminfo")
            return None
        free = info.get("MemFree", 0) + info.get("Buffers", 0) + info.get("Cached", 0)
        used = max(0, total - free)
        return {
            "used_bytes": used,
            "total_bytes": total,
            "percent": round(used * 100.0 / total, 1),
        }

    def _read_swap(self, info: dict[str, int] | None, errors: list[str]) -> dict[str, Any] | None:
        if info is None:
            return None
        total = info.get("SwapTotal")
        free = info.get("SwapFree")
        if total is None or free is None:
            errors.append("Нет SwapTotal или SwapFree в /proc/meminfo")
            return None
        used = max(0, total - free)
        percent = round(used * 100.0 / total, 1) if total > 0 else 0.0
        return {"used_bytes": used, "total_bytes": total, "percent": percent}

    def _read_disk(self, errors: list[str]) -> dict[str, Any] | None:
        mount = str(self.sources.disk_path)
        try:
            stats = self.sources.disk_statvfs(mount)
            total = int(stats.f_blocks) * int(stats.f_frsize)
            used = int(stats.f_blocks - stats.f_bfree) * int(stats.f_frsize)
            free = int(stats.f_bavail) * int(stats.f_frsize)
        except OSError, ValueError, AttributeError:
            errors.append(f"Не удалось получить данные диска {mount}")
            return None
        if total <= 0:
            errors.append(f"Пустой размер диска {mount}")
            return None
        used = max(0, used)
        capacity = used + free
        return {
            "mount": mount,
            "used_bytes": used,
            "free_bytes": free,
            "total_bytes": total,
            "percent": round(used * 100.0 / capacity, 1) if capacity > 0 else 0.0,
        }

    def _read_temperatures(self, errors: list[str]) -> dict[str, dict[str, Any]]:
        result: dict[str, dict[str, Any]] = {
            key: {"label": label, "celsius": None} for key, label, _chip in SENSORS
        }
        hwmon_root = self.sources.sys_root / "class" / "hwmon"
        try:
            entries = sorted(hwmon_root.glob("hwmon*"))
        except OSError:
            entries = []
        if not entries:
            errors.append("Каталог /sys/class/hwmon недоступен")
            return result
        found: dict[str, float] = {}
        for entry in entries:
            try:
                chip = self._read_text(entry / "name").strip()
            except OSError:
                continue
            for key, _label, sensor_chip in SENSORS:
                if chip != sensor_chip or key in found:
                    continue
                try:
                    raw = int(self._read_text(entry / "temp1_input").strip())
                except OSError, ValueError:
                    continue
                found[key] = round(raw / 1000.0, 1)
                break
        for key, label, chip in SENSORS:
            if key in found:
                result[key]["celsius"] = found[key]
            else:
                errors.append(f"Датчик {label} ({chip}) не найден")
        return result

    def _read_gpu_busy(self) -> int | None:
        drm_root = self.sources.sys_root / "class" / "drm"
        try:
            files = sorted(drm_root.glob("card*/device/gpu_busy_percent"))
        except OSError:
            return None
        for path in files:
            try:
                return int(self._read_text(path).strip())
            except OSError, ValueError:
                continue
        return None

    def metrics(self) -> dict[str, Any]:
        errors: list[str] = []
        uptime = self._read_uptime(errors)
        load_average = self._read_load_average(errors)
        cpu_freq = self._read_cpu_freq(errors)
        with self._lock:
            cpu_percent = self._read_cpu_percent(errors)
            network = self._read_network(errors)
        meminfo = self._read_meminfo(errors)
        memory = self._read_memory(meminfo, errors)
        swap = self._read_swap(meminfo, errors)
        disk = self._read_disk(errors)
        temperatures = self._read_temperatures(errors)
        return {
            "errors": errors,
            "uptime_seconds": uptime,
            "cpu_percent": cpu_percent,
            "load_average": load_average,
            "cpu_freq_ghz": cpu_freq,
            "gpu_busy_percent": self._read_gpu_busy(),
            "memory": memory,
            "swap": swap,
            "disk": disk,
            "temperatures": temperatures,
            "network": network,
        }

    def services(self) -> dict[str, Any]:
        units = [unit for unit, _label in USER_SERVICES]
        lines: list[str] = []
        error: str | None = None
        try:
            result = self.sources.run_command(["systemctl", "--user", "is-active", *units], timeout=2.5)
            lines = [line.strip() for line in result.stdout.splitlines() if line.strip()]
            if not lines:
                detail = result.stderr.strip().splitlines()[-1] if result.stderr.strip() else ""
                error = (
                    detail[:200] if detail else f"systemctl is-active завершился с кодом {result.returncode}"
                )
        except Exception as exc:  # noqa: BLE001 - источник может упасть любым способом
            error = f"Не удалось проверить сервисы: {type(exc).__name__}"
        items: list[dict[str, Any]] = []
        for index, (unit, label) in enumerate(USER_SERVICES):
            state = lines[index] if index < len(lines) else None
            item_error = error or (None if state else "Нет ответа systemctl")
            if unit == "yandex-disk" and state == "active" and not error:
                daemon_running = yandex_disk_daemon_running(self.sources.run_command)
                if daemon_running is False:
                    state = "inactive"
                elif daemon_running is None:
                    item_error = "Не удалось проверить процесс yandex-disk"
            main_pid: int | None = None
            remaining_processes: int | None = None
            if state == "deactivating":
                main_pid, remaining_processes = service_deactivation_details(unit, self.sources.run_command)
            items.append(
                {
                    "unit": unit,
                    "label": label,
                    "state": state,
                    "active": state == "active" if state else None,
                    "error": item_error,
                    "main_pid": main_pid,
                    "remaining_processes": remaining_processes,
                }
            )
        return {"error": error, "items": items}

    def docker(self) -> dict[str, Any]:
        summary = {"total": 0, "running": 0, "healthy": 0, "unhealthy": 0, "stopped": 0}
        try:
            result = self.sources.run_command(
                ["docker", "ps", "-a", "--format", "{{.Names}}|{{.State}}|{{.Status}}"],
                timeout=3.0,
            )
        except Exception as exc:  # noqa: BLE001
            return {
                "error": f"Docker недоступен: {type(exc).__name__}",
                "containers": [],
                "summary": summary,
            }
        if result.returncode != 0:
            detail = result.stderr.strip().splitlines()[-1] if result.stderr.strip() else ""
            message = detail[:200] if detail else f"код {result.returncode}"
            return {
                "error": f"Docker недоступен: {message}",
                "containers": [],
                "summary": summary,
            }
        containers: list[dict[str, Any]] = []
        for line in result.stdout.splitlines():
            if not line.strip():
                continue
            parts = line.split("|", 2)
            if len(parts) < 2:
                continue
            name = parts[0].strip()
            state = parts[1].strip()
            status = parts[2].strip() if len(parts) > 2 else ""
            health: str | None = None
            if "(healthy)" in status:
                health = "healthy"
            elif "(unhealthy)" in status:
                health = "unhealthy"
            elif "(health: starting)" in status:
                health = "starting"
            containers.append({"name": name, "state": state, "status": status, "health": health})
        containers.sort(key=lambda item: item["name"].lower())
        summary = {
            "total": len(containers),
            "running": sum(1 for c in containers if c["state"] == "running"),
            "healthy": sum(1 for c in containers if c["health"] == "healthy"),
            "unhealthy": sum(1 for c in containers if c["health"] == "unhealthy"),
            "stopped": sum(1 for c in containers if c["state"] != "running"),
        }
        return {"error": None, "containers": containers, "summary": summary}

    def checks(self, docker_summary: dict[str, Any] | None = None) -> dict[str, Any]:
        items: list[dict[str, Any]] = []
        for key, label, url in HTTP_CHECKS:
            try:
                if key == "app":
                    ok, detail = self.sources.health_check(url, 1.2)
                else:
                    ok, detail = self.sources.http_check(url, 1.2)
            except Exception as exc:  # noqa: BLE001
                ok, detail = False, f"ошибка проверки: {type(exc).__name__}"
            items.append(
                {
                    "key": key,
                    "label": label,
                    "ok": bool(ok),
                    "detail": detail,
                    "error": None if ok else detail,
                }
            )
        try:
            ok, detail = self.sources.tcp_check("127.0.0.1", 5432, 1.0)
        except Exception as exc:  # noqa: BLE001
            ok, detail = False, f"ошибка проверки: {type(exc).__name__}"
        items.append(
            {
                "key": "postgresql",
                "label": "PostgreSQL",
                "ok": bool(ok),
                "detail": detail,
                "error": None if ok else detail,
            }
        )
        docker = docker_summary if docker_summary is not None else self.docker()
        if docker.get("error"):
            docker_ok = False
            docker_detail = "Docker недоступен"
            docker_error = str(docker["error"])
        else:
            summary = docker["summary"]
            bad = int(summary["stopped"]) + int(summary["unhealthy"])
            docker_ok = bad == 0
            docker_detail = f"контейнеров: {summary['total']}, запущено: {summary['running']}"
            docker_error = None if docker_ok else f"проблемных контейнеров: {bad}"
        items.append(
            {
                "key": "docker",
                "label": "Docker-контейнеры",
                "ok": docker_ok,
                "detail": docker_detail,
                "error": docker_error,
            }
        )
        return {"error": None, "items": items}

    def _backup_status(self, directory: Path, pattern: str, empty_error: str) -> dict[str, Any]:
        result: dict[str, Any] = {
            "error": None,
            "status": "error",
            "latest_file": None,
            "age_seconds": None,
            "checked_path": str(directory),
            "detail": None,
        }
        try:
            if not directory.is_dir():
                result["error"] = f"Каталог бэкапов недоступен: {directory}"
                return result
            files = [path for path in directory.glob(pattern) if path.is_file()]
        except OSError:
            result["error"] = f"Каталог бэкапов недоступен: {directory}"
            return result
        if not files:
            result["error"] = empty_error
            return result
        try:
            latest = max(files, key=lambda path: path.stat().st_mtime)
            mtime = latest.stat().st_mtime
        except OSError:
            result["error"] = "Не удалось прочитать файл бэкапа"
            return result
        age = max(0, int(self.sources.clock() - mtime))
        detail = format_age_ru(age)
        if age <= BACKUP_OK_SECONDS:
            status = "ok"
        elif age <= BACKUP_WARN_SECONDS:
            status = "warning"
        else:
            status = "error"
        result.update(
            {
                "status": status,
                "latest_file": latest.name,
                "age_seconds": age,
                "detail": detail,
            }
        )
        return result

    def backup(self) -> dict[str, Any]:
        return self._backup_status(
            self.sources.backup_dir,
            "spending_tracker-*.dump",
            "Дампов бэкапа не найдено",
        )

    def youtrack_backup(self) -> dict[str, Any]:
        return self._backup_status(
            self.sources.youtrack_backup_dir,
            "*.tar.gz",
            "Архивов бэкапа YouTrack не найдено",
        )

    def whisperrig_backup(self) -> dict[str, Any]:
        return self._backup_status(
            self.sources.whisperrig_backup_dir,
            "whisperrig-*.db",
            "Копий бэкапа WhisperRig не найдено",
        )

    def magic_context_backup(self) -> dict[str, Any]:
        return self._backup_status(
            self.sources.magic_context_backup_dir,
            "magic-context-*.db",
            "Копий бэкапа Magic Context не найдено",
        )

    def backups(self) -> dict[str, dict[str, Any]]:
        return {
            "postgresql": self.backup(),
            "youtrack": self.youtrack_backup(),
            "whisperrig": self.whisperrig_backup(),
            "magic_context": self.magic_context_backup(),
        }

    def _usage_error(self, message: str) -> dict[str, Any]:
        return {
            "error": message,
            "plan": None,
            "meters": [],
            "note": None,
            "checked_at": now_iso(),
        }

    def _fetch_opencode_go_account(self, auth_file: Path) -> dict[str, Any]:
        def error_result(message: str) -> dict[str, Any]:
            return self._usage_error(message)

        try:
            auth = json.loads(self._read_text(auth_file))
        except OSError:
            return error_result("Не удалось прочитать auth.json OpenCode")
        except ValueError, UnicodeDecodeError:
            return error_result("Некорректный auth.json OpenCode")
        key = extract_opencode_go_key(auth)
        if not key:
            return error_result("Ключ opencode-go не найден в auth.json")
        headers = {
            "Authorization": "Bearer " + key,
            "Accept": "application/json",
            "User-Agent": "Mozilla/5.0",
        }
        try:
            status = self.sources.fetch_json(self.sources.opencode_go_url, headers, 8.0)
        except urllib.error.HTTPError as exc:
            logger.warning("Не удалось получить статистику OpenCode Go (HTTP %s)", exc.code)
            return error_result(
                "Не удалось получить статистику подписки OpenCode Go"
                + (f" (HTTP {exc.code})" if exc.code else "")
            )
        except Exception as exc:  # noqa: BLE001
            logger.warning("Не удалось получить статистику OpenCode Go: %s", type(exc).__name__)
            return error_result("Не удалось получить статистику подписки OpenCode Go")
        product = status.get("product")
        plan = (
            PLAN_NAMES.get(product, product or "OpenCode Go") if isinstance(product, str) else "OpenCode Go"
        )
        result: dict[str, Any] = {
            "error": None,
            "plan": plan,
            "meters": [],
            "note": None,
            "checked_at": now_iso(),
        }
        access = status.get("access")
        if not isinstance(access, dict):
            result["note"] = "Подписка на паузе" if status.get("pausedUntil") else "Нет активного доступа"
            return result
        raw_meters = access.get("meters")
        if not isinstance(raw_meters, dict):
            result["note"] = "Нет данных о лимитах"
            return result
        meters: list[dict[str, Any]] = []
        for meter_key, label in USAGE_WINDOWS:
            meter = raw_meters.get(meter_key)
            if not isinstance(meter, dict):
                continue
            try:
                used = int(meter.get("usedMicroCents", 0))
                limit = int(meter.get("limitMicroCents", 0))
            except TypeError, ValueError:
                continue
            if limit <= 0:
                continue
            used_percent = min(100, int(round(used * 100 / limit)))
            resets_at = meter.get("resetsAt")
            starts_at = meter.get("startsAt")
            meters.append(
                {
                    "key": meter_key,
                    "label": label,
                    "used_percent": used_percent,
                    "remaining_percent": 100 - used_percent,
                    "exhausted": used >= limit,
                    "used_usd": round(used / MICROCENTS_PER_USD, 2),
                    "limit_usd": round(limit / MICROCENTS_PER_USD, 2),
                    "resets_at": resets_at if isinstance(resets_at, str) else None,
                    "starts_at": starts_at if isinstance(starts_at, str) else None,
                }
            )
        result["meters"] = meters
        if not meters:
            result["note"] = "Нет данных о лимитах"
        return result

    def _fetch_opencode_go(self) -> dict[str, Any]:
        accounts: list[dict[str, Any]] = []
        configured = self.sources.opencode_usage_accounts
        if configured:
            for account in configured:
                data = self._fetch_opencode_go_account(account.auth_file.expanduser())
                accounts.append({"id": account.id, "label": account.label, **data})
        else:
            data = self._fetch_opencode_go_account(self.sources.opencode_auth_file)
            accounts.append({"id": "default", "label": None, **data})
        first = accounts[0]
        result: dict[str, Any] = {
            key: first[key] for key in ("error", "plan", "meters", "note", "checked_at")
        }
        result["accounts"] = accounts
        return result

    def _refresh_usage(self) -> None:
        try:
            result = self._fetch_opencode_go()
            with self._lock:
                self._usage_cache = (self.sources.monotonic(), result)
        except Exception:
            logger.exception("Ошибка фонового обновления лимита OpenCode Go")
            with self._lock:
                self._usage_cache = (
                    self.sources.monotonic(),
                    self._usage_error("Не удалось получить статистику подписки OpenCode Go"),
                )
        finally:
            with self._lock:
                self._usage_refreshing = False

    def opencode_go(self) -> dict[str, Any]:
        with self._lock:
            cached = self._usage_cache
            if cached and self.sources.monotonic() - cached[0] < self.sources.usage_cache_ttl:
                return cached[1]
        if self.sources.usage_refresh_background:
            with self._lock:
                cached = self._usage_cache
                if cached and self.sources.monotonic() - cached[0] < self.sources.usage_cache_ttl:
                    return cached[1]
                if not self._usage_refreshing:
                    self._usage_refreshing = True
                    threading.Thread(target=self._refresh_usage, daemon=True).start()
                if cached is not None:
                    return cached[1]
            return {
                "error": None,
                "plan": None,
                "meters": [],
                "note": "Данные загружаются…",
                "checked_at": now_iso(),
                "accounts": [],
            }
        result = self._fetch_opencode_go()
        with self._lock:
            self._usage_cache = (self.sources.monotonic(), result)
        return result

    def dispatcher_status(self) -> dict[str, Any]:
        path = self.sources.dispatcher_status_file

        def pick_error(value: Any) -> dict[str, Any] | None:
            if isinstance(value, str):
                text = value.strip()
                return {"text": text[:500]} if text else None
            if not isinstance(value, dict):
                return None
            picked = {key: value[key] for key in ("text", "at") if key in value and value[key] is not None}
            return picked or None

        def pick_errors(value: Any) -> list[dict[str, Any]]:
            if not isinstance(value, list):
                return []
            return [item for item in (pick_error(entry) for entry in value) if item is not None][-10:]

        def pick_action(value: Any) -> dict[str, Any] | None:
            if not isinstance(value, dict):
                return None
            picked = {
                key: value[key]
                for key in ("at", "text", "project")
                if key in value and value[key] is not None
            }
            return picked or None

        def pick_actions(value: Any) -> list[dict[str, Any]]:
            if not isinstance(value, list):
                return []
            return [item for item in (pick_action(entry) for entry in value) if item is not None][-20:]

        def pick_number(value: Any) -> int | float | None:
            if isinstance(value, bool) or not isinstance(value, (int, float)):
                return None
            return value

        def pick_count(value: Any) -> int:
            return value if isinstance(value, int) and not isinstance(value, bool) and value >= 0 else 0

        def empty(error: str) -> dict[str, Any]:
            return {
                "error": error,
                "active_jobs": [],
                "last_job": None,
                "error_count": 0,
                "last_error": None,
                "last_poll_at": None,
                "last_poll_ok_at": None,
                "last_poll_duration_ms": None,
                "poll_interval_seconds": None,
                "last_project": None,
                "recent_errors": [],
                "network_error_count": 0,
                "last_network_error": None,
                "recent_network_errors": [],
                "consecutive_poll_failures": 0,
                "last_action": None,
                "recent_actions": [],
            }

        try:
            raw = json.loads(self._read_text(path))
        except FileNotFoundError:
            return empty("Файл статуса диспетчера не найден")
        except OSError, ValueError, UnicodeDecodeError:
            return empty("Не удалось прочитать статус диспетчера")
        if not isinstance(raw, dict):
            return empty("Некорректный статус диспетчера")

        def pick_job(value: Any) -> dict[str, Any] | None:
            if not isinstance(value, dict):
                return None
            keys = (
                "issue",
                "role",
                "project",
                "agent",
                "user",
                "outcome",
                "started_at",
                "finished_at",
                "elapsed_seconds",
                "log_name",
                "log_size_kb",
            )
            picked = {key: value[key] for key in keys if key in value and value[key] is not None}
            return picked or None

        raw_jobs = raw.get("active_jobs")
        if not isinstance(raw_jobs, list):
            fallback_job = raw.get("active_job")
            raw_jobs = [fallback_job] if isinstance(fallback_job, dict) else []
        active_jobs = [job for job in (pick_job(item) for item in raw_jobs) if job is not None]
        last_job = pick_job(raw.get("last_job"))
        error_count = pick_count(raw.get("error_count"))
        last_error = pick_error(raw.get("last_error"))
        last_poll_at = pick_number(raw.get("last_poll_at"))
        last_project = raw.get("last_project")
        return {
            "error": None,
            "active_jobs": active_jobs,
            "last_job": last_job,
            "error_count": error_count,
            "last_error": last_error,
            "last_poll_at": last_poll_at,
            "last_poll_ok_at": pick_number(raw.get("last_poll_ok_at")),
            "last_poll_duration_ms": pick_number(raw.get("last_poll_duration_ms")),
            "poll_interval_seconds": pick_number(raw.get("poll_interval_seconds")),
            "last_project": last_project if isinstance(last_project, str) else None,
            "recent_errors": pick_errors(raw.get("recent_errors")),
            "network_error_count": pick_count(raw.get("network_error_count")),
            "last_network_error": pick_error(raw.get("last_network_error")),
            "recent_network_errors": pick_errors(raw.get("recent_network_errors")),
            "consecutive_poll_failures": pick_count(raw.get("consecutive_poll_failures")),
            "last_action": pick_action(raw.get("last_action")),
            "recent_actions": pick_actions(raw.get("recent_actions")),
        }

    def jarvis_state(self) -> dict[str, Any]:
        state_dir = self.sources.jarvis_state_dir
        errors: list[str] = []

        def read_json(name: str) -> Any | None:
            try:
                return json.loads(self._read_text(state_dir / name))
            except FileNotFoundError:
                errors.append(f"Нет файла {name}")
            except OSError, ValueError, UnicodeDecodeError:
                errors.append(f"Не удалось прочитать {name}")
            return None

        settings = read_json("settings.json")
        alarm = read_json("alarm_state.json")
        reminders = read_json("reminders.json")
        opencode_enabled: bool | None = None
        if isinstance(settings, dict):
            value = settings.get("opencode_enabled")
            if isinstance(value, bool):
                opencode_enabled = value
            else:
                errors.append("Некорректный settings.json")
        elif settings is not None:
            errors.append("Некорректный settings.json")
        alarm_enabled: bool | None = None
        if isinstance(alarm, dict):
            value = alarm.get("enabled")
            if isinstance(value, bool):
                alarm_enabled = value
            else:
                errors.append("Некорректный alarm_state.json")
        elif alarm is not None:
            errors.append("Некорректный alarm_state.json")
        reminders_count: int | None = None
        if isinstance(reminders, dict):
            items = reminders.get("items")
            if isinstance(items, list):
                reminders_count = len(items)
            else:
                errors.append("Некорректный reminders.json")
        elif reminders is not None:
            errors.append("Некорректный reminders.json")
        return {
            "error": "; ".join(errors) if errors else None,
            "reminders_count": reminders_count,
            "alarm_enabled": alarm_enabled,
            "opencode_enabled": opencode_enabled,
        }
