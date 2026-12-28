"""Снимок тестового ПК по SSH для страницы «ПК».

Источники те же, что у Conky PC Widget: /proc, /sys, systemd, Docker, nmcli, adb.
Сеть и SSH изолированы в probe, чтобы тесты подменяли их без живого ПК.
"""

from __future__ import annotations

import json
import logging
import subprocess
import threading
import time
from collections.abc import Callable
from typing import Any

from .control import ControlResult
from .inspector import CommandResult, now_iso

logger = logging.getLogger(__name__)

PROBE_TIMEOUT_SECONDS = 8.0
PROBE_CACHE_SECONDS = 2.0
PC_POWER_ACTIONS = ("reboot", "shutdown")
PC_POWER_DELAY_SECONDS = 2
_SSH_OPTIONS = (
    "-o",
    "BatchMode=yes",
    "-o",
    "ConnectTimeout=3",
    "-o",
    "StrictHostKeyChecking=accept-new",
)

PROBE_SCRIPT = r"""
import glob
import json
import os
import re
import shutil
import subprocess
import time


def read(path):
    try:
        with open(path, encoding="utf-8", errors="replace") as handle:
            return handle.read()
    except OSError:
        return ""


def run(args, timeout=3.0, env=None):
    try:
        completed = subprocess.run(
            args,
            capture_output=True,
            text=True,
            timeout=timeout,
            check=False,
            env=env,
        )
        return completed.returncode, completed.stdout, completed.stderr
    except Exception as exc:
        return 127, "", str(exc)


def temp_for(chip):
    for folder in glob.glob("/sys/class/hwmon/hwmon*"):
        if read(folder + "/name").strip() != chip:
            continue
        raw = read(folder + "/temp1_input").strip()
        if not raw:
            continue
        try:
            return int(round(int(raw) / 1000))
        except ValueError:
            continue
    return None


def cpu_snapshot():
    lines = read("/proc/stat").splitlines()
    if not lines:
        return None
    parts = lines[0].split()
    try:
        values = [int(item) for item in parts[1:]]
    except ValueError:
        return None
    if len(values) < 4:
        return None
    idle = values[3] + (values[4] if len(values) > 4 else 0)
    return sum(values), idle


def default_interface():
    _, out, _ = run(["ip", "-o", "route", "show", "default"])
    match = re.search(r"\bdev\s+(\S+)", out)
    if match:
        iface = match.group(1)
        if read(f"/sys/class/net/{iface}/operstate").strip() == "up":
            return iface
    for folder in sorted(glob.glob("/sys/class/net/*")):
        name = os.path.basename(folder)
        if name in {"lo"} or name.startswith(("veth", "docker", "br-", "virbr")):
            continue
        if read(folder + "/operstate").strip() == "up":
            return name
    return ""


def net_counters(iface):
    if not iface:
        return 0, 0
    try:
        rx = int(read(f"/sys/class/net/{iface}/statistics/rx_bytes").strip() or 0)
        tx = int(read(f"/sys/class/net/{iface}/statistics/tx_bytes").strip() or 0)
        return rx, tx
    except ValueError:
        return 0, 0


def network_info(iface, elapsed, before, after):
    address = None
    if iface:
        _, out, _ = run(["ip", "-4", "-o", "addr", "show", "dev", iface])
        match = re.search(r"inet\s+(\d+\.\d+\.\d+\.\d+)/", out)
        if match:
            address = match.group(1)
    ssid = None
    signal = None
    _, out, _ = run(["nmcli", "-t", "-f", "IN-USE,SSID,SIGNAL", "device", "wifi", "list"])
    for line in out.splitlines():
        if not line.startswith("*:"):
            continue
        rest = line[2:]
        if ":" not in rest:
            continue
        raw_ssid, raw_signal = rest.rsplit(":", 1)
        ssid = raw_ssid.replace(r"\:", ":") or None
        try:
            signal = int(raw_signal)
        except ValueError:
            signal = None
        break
    rx_kib = None
    tx_kib = None
    if iface and elapsed > 0:
        rx_kib = round(max(0, after[0] - before[0]) / elapsed / 1024, 1)
        tx_kib = round(max(0, after[1] - before[1]) / elapsed / 1024, 1)
    return {
        "interface": iface or None,
        "address": address,
        "wifi_ssid": ssid,
        "wifi_signal_percent": signal,
        "rx_kib_per_s": rx_kib,
        "tx_kib_per_s": tx_kib,
    }


def unit_state(unit, user=False):
    env = None
    if user:
        env = dict(
            os.environ,
            XDG_RUNTIME_DIR=f"/run/user/{os.getuid()}",
            DBUS_SESSION_BUS_ADDRESS=f"unix:path=/run/user/{os.getuid()}/bus",
        )
    args = ["systemctl"] + (["--user"] if user else []) + ["is-active", unit]
    _, out, _ = run(args, timeout=2.5, env=env)
    lines = [line.strip() for line in out.splitlines() if line.strip()]
    return lines[0] if lines else "unknown"


def failed_units(user=False):
    env = None
    if user:
        env = dict(
            os.environ,
            XDG_RUNTIME_DIR=f"/run/user/{os.getuid()}",
            DBUS_SESSION_BUS_ADDRESS=f"unix:path=/run/user/{os.getuid()}/bus",
        )
    args = ["systemctl"] + (["--user"] if user else []) + ["--failed", "--plain", "--no-legend"]
    _, out, _ = run(args, timeout=3.0, env=env)
    names = []
    for line in out.splitlines():
        parts = line.split()
        if parts:
            names.append(parts[0])
    return names


def parse_health(status):
    if "(healthy)" in status:
        return "healthy"
    if "(unhealthy)" in status:
        return "unhealthy"
    if "(health: starting)" in status:
        return "starting"
    return None


def containers_info():
    rc, out, err = run(
        [
            "docker",
            "ps",
            "-a",
            "--no-trunc",
            "--format",
            "{{.Names}}|{{.Image}}|{{.State}}|{{.Status}}|{{.Ports}}|"
            "{{.Label \"com.docker.compose.project\"}}",
        ],
        timeout=4.0,
    )
    if rc != 0:
        detail = (err.strip().splitlines() or [""])[-1] or f"код {rc}"
        return None, f"Docker недоступен: {detail}"
    containers = []
    for line in out.splitlines():
        if not line.strip():
            continue
        parts = line.split("|", 5)
        while len(parts) < 6:
            parts.append("")
        name, image, state, status, ports, project = (
            part.strip() for part in parts[:6]
        )
        if not name:
            continue
        containers.append(
            {
                "name": name,
                "image": image,
                "state": state,
                "status": status,
                "health": parse_health(status),
                "ports": ports,
                "project": project or None,
            }
        )
    containers.sort(key=lambda item: item["name"].lower())
    return containers, None


def build_stands(containers):
    grouped = {}
    for item in containers:
        project = item.get("project") or ""
        if not project.startswith("stand-"):
            continue
        stand = project[len("stand-") :]
        entry = grouped.setdefault(
            project,
            {"project": project, "name": stand, "containers": [], "port": None},
        )
        entry["containers"].append(item)
        if entry["port"] is None:
            match = re.search(r"(?:127\.0\.0\.1|0\.0\.0\.0):(\d+)->", item.get("ports") or "")
            if match:
                entry["port"] = int(match.group(1))
    result = []
    for entry in sorted(grouped.values(), key=lambda item: item["name"].lower()):
        items = entry["containers"]
        result.append(
            {
                "project": entry["project"],
                "name": entry["name"],
                "port": entry["port"],
                "containers": [item["name"] for item in items],
                "running": sum(1 for item in items if item["state"] == "running"),
                "total": len(items),
            }
        )
    return result


def main():
    os.environ.setdefault("XDG_RUNTIME_DIR", f"/run/user/{os.getuid()}")
    os.environ.setdefault(
        "DBUS_SESSION_BUS_ADDRESS", f"unix:path=/run/user/{os.getuid()}/bus"
    )
    errors = []

    iface = default_interface()
    cpu_before = cpu_snapshot()
    net_before = net_counters(iface)
    started = time.monotonic()
    time.sleep(0.25)
    elapsed = max(time.monotonic() - started, 0.001)
    cpu_after = cpu_snapshot()
    net_after = net_counters(iface)

    cpu_percent = None
    if cpu_before and cpu_after:
        total_delta = cpu_after[0] - cpu_before[0]
        idle_delta = cpu_after[1] - cpu_before[1]
        if total_delta > 0:
            cpu_percent = round((total_delta - idle_delta) / total_delta * 100, 1)

    frequencies = []
    for path in glob.glob("/sys/devices/system/cpu/cpu*/cpufreq/scaling_cur_freq"):
        raw = read(path).strip()
        if raw.isdigit():
            frequencies.append(int(raw))
    cpu_freq_ghz = None
    if frequencies:
        cpu_freq_ghz = round(sum(frequencies) / len(frequencies) / 1000000, 2)
    else:
        mhz = [
            float(match.group(1))
            for match in re.finditer(r"cpu MHz\s*:\s*([0-9.]+)", read("/proc/cpuinfo"))
        ]
        if mhz:
            cpu_freq_ghz = round(sum(mhz) / len(mhz) / 1000, 2)

    meminfo = {}
    for line in read("/proc/meminfo").splitlines():
        if ":" not in line:
            continue
        key, rest = line.split(":", 1)
        parts = rest.split()
        if parts and parts[0].isdigit():
            meminfo[key] = int(parts[0]) * 1024
    total_mem = meminfo.get("MemTotal", 0)
    available_mem = meminfo.get("MemAvailable")
    if available_mem is None:
        available_mem = (
            meminfo.get("MemFree", 0)
            + meminfo.get("Buffers", 0)
            + meminfo.get("Cached", 0)
        )
    used_mem = max(0, total_mem - available_mem)
    memory = None
    if total_mem > 0:
        memory = {
            "used_bytes": used_mem,
            "total_bytes": total_mem,
            "percent": round(used_mem / total_mem * 100, 1),
        }
    total_swap = meminfo.get("SwapTotal", 0)
    free_swap = meminfo.get("SwapFree", 0)
    swap = None
    if total_swap > 0:
        used_swap = max(0, total_swap - free_swap)
        swap = {
            "used_bytes": used_swap,
            "total_bytes": total_swap,
            "percent": round(used_swap / total_swap * 100, 1),
        }

    disk = None
    try:
        usage = shutil.disk_usage("/")
        if usage.total > 0:
            disk = {
                "mount": "/",
                "used_bytes": usage.used,
                "free_bytes": usage.free,
                "total_bytes": usage.total,
                "percent": round(usage.used / usage.total * 100, 1),
            }
    except OSError as exc:
        errors.append(f"disk: {exc}")

    gpu_busy = None
    for path in sorted(glob.glob("/sys/class/drm/card*/device/gpu_busy_percent")):
        raw = read(path).strip()
        if raw.isdigit():
            gpu_busy = int(raw)
            break
    vram_used = None
    vram_total = None
    for path in sorted(glob.glob("/sys/class/drm/card*/device/mem_info_vram_used")):
        raw_used = read(path).strip()
        raw_total = read(path.replace("_used", "_total")).strip()
        if raw_used.isdigit() and raw_total.isdigit():
            vram_used = int(raw_used)
            vram_total = int(raw_total)
            break

    load = [round(item, 2) for item in os.getloadavg()]
    try:
        uptime_seconds = int(float(read("/proc/uptime").split()[0]))
    except (ValueError, IndexError):
        uptime_seconds = None
    os_pretty = ""
    for line in read("/etc/os-release").splitlines():
        if line.startswith("PRETTY_NAME="):
            os_pretty = line.split("=", 1)[1].strip().strip("\"")
            break

    containers, docker_error = containers_info()
    containers = containers or []
    if docker_error:
        errors.append(docker_error)

    services = []
    docker_state = unit_state("docker")
    services.append(
        {
            "key": "docker",
            "label": "Docker",
            "state": docker_state,
            "active": docker_state == "active",
            "detail": docker_state,
        }
    )
    libvirt_state = unit_state("libvirtd")
    services.append(
        {
            "key": "libvirt",
            "label": "libvirt",
            "state": libvirt_state,
            "active": libvirt_state == "active",
            "detail": libvirt_state,
        }
    )
    kvm_ok = os.path.exists("/dev/kvm")
    services.append(
        {
            "key": "kvm",
            "label": "KVM",
            "state": "active" if kvm_ok else "inactive",
            "active": kvm_ok,
            "detail": "доступен" if kvm_ok else "нет /dev/kvm",
        }
    )

    _, runner_files, _ = run(
        ["systemctl", "list-unit-files", "actions.runner.*.service", "--no-legend"],
        timeout=3.0,
    )
    runner_total = len([line for line in runner_files.splitlines() if line.strip()])
    _, runner_running, _ = run(
        [
            "systemctl",
            "list-units",
            "actions.runner.*.service",
            "--state=running",
            "--no-legend",
        ],
        timeout=3.0,
    )
    runner_active = len([line for line in runner_running.splitlines() if line.strip()])
    runners_ok = runner_total > 0 and runner_active == runner_total
    services.append(
        {
            "key": "github_runners",
            "label": "GitHub runners",
            "state": "active" if runners_ok else ("failed" if runner_total else "inactive"),
            "active": runners_ok,
            "detail": f"{runner_active}/{runner_total} active",
        }
    )

    emulator_pid = ""
    rc, out, _ = run(
        ["pgrep", "-f", "qemu-system-x86_64|emulator -avd"],
        timeout=2.0,
    )
    if rc == 0:
        lines = [line.strip() for line in out.splitlines() if line.strip()]
        if lines:
            emulator_pid = lines[0]
    emulator_active = bool(emulator_pid)
    emulator_detail = "остановлен"
    if emulator_active:
        emulator_detail = "запущен"
        _, adb_out, _ = run(["adb", "devices"], timeout=2.0)
        for line in adb_out.splitlines()[1:]:
            parts = line.split()
            if len(parts) >= 2 and parts[1] == "device":
                emulator_detail = parts[0]
                break
    services.append(
        {
            "key": "android_emulator",
            "label": "Android эмулятор",
            "state": "active" if emulator_active else "inactive",
            "active": emulator_active,
            "detail": emulator_detail,
        }
    )

    conky_state = unit_state("conky-pc-widget.service", user=True)
    services.append(
        {
            "key": "conky",
            "label": "Conky PC Widget",
            "state": conky_state,
            "active": conky_state == "active",
            "detail": conky_state,
        }
    )

    system_failed = [
        unit
        for unit in failed_units()
        if unit != "NetworkManager-wait-online.service"
    ]
    user_failed = failed_units(user=True)
    all_failed = system_failed + user_failed
    if all_failed:
        detail = f"{len(all_failed)} сбоев: " + ", ".join(all_failed[:4])
        if len(all_failed) > 4:
            detail += "…"
    else:
        detail = "все в порядке"
    services.append(
        {
            "key": "systemd",
            "label": "Службы systemd",
            "state": "active" if not all_failed else "failed",
            "active": not all_failed,
            "detail": detail,
        }
    )

    temperatures = {
        "cpu": {"label": "CPU (Tctl)", "celsius": temp_for("k10temp")},
        "gpu": {"label": "GPU (edge)", "celsius": temp_for("amdgpu")},
        "disk": {"label": "Диск", "celsius": temp_for("drivetemp")},
    }

    summary = {
        "total": len(containers),
        "running": sum(1 for item in containers if item["state"] == "running"),
        "healthy": sum(1 for item in containers if item["health"] == "healthy"),
        "unhealthy": sum(1 for item in containers if item["health"] == "unhealthy"),
        "stopped": sum(1 for item in containers if item["state"] != "running"),
    }

    return {
        "host": {
            "hostname": os.uname().nodename,
            "os": os_pretty,
            "kernel": os.uname().release,
            "uptime_seconds": uptime_seconds,
            "load_average": load,
            "cores": os.cpu_count(),
        },
        "metrics": {
            "cpu_percent": cpu_percent,
            "cpu_freq_ghz": cpu_freq_ghz,
            "gpu_busy_percent": gpu_busy,
            "gpu_vram_used_bytes": vram_used,
            "gpu_vram_total_bytes": vram_total,
            "memory": memory,
            "swap": swap,
            "disk": disk,
            "temperatures": temperatures,
            "network": network_info(iface, elapsed, net_before, net_after),
            "errors": errors,
        },
        "docker": {
            "error": docker_error,
            "containers": containers,
            "summary": summary,
        },
        "stands": build_stands(containers),
        "services": {
            "error": None,
            "items": services,
            "failed_units": system_failed,
            "failed_user_units": user_failed,
        },
    }


print(json.dumps(main(), ensure_ascii=False))
"""


def ssh_probe(host: str, script: str, timeout: float) -> CommandResult:
    """Выполнить probe-скрипт на ПК через SSH без пароля (ключ kate)."""
    try:
        completed = subprocess.run(
            ["ssh", *_SSH_OPTIONS, host, "python3", "-"],
            input=script,
            capture_output=True,
            text=True,
            timeout=timeout,
            check=False,
        )
    except subprocess.TimeoutExpired:
        return CommandResult(124, "", f"ssh {host}: таймаут")
    except OSError as exc:
        return CommandResult(127, "", f"ssh {host}: {exc.strerror or exc}")
    return CommandResult(completed.returncode, completed.stdout, completed.stderr)


def ssh_power(host: str, action: str, timeout: float) -> CommandResult:
    """Запустить на ПК отложенные reboot/poweroff через разрешённый sudo-хелпер."""
    remote_action = "reboot" if action == "reboot" else "poweroff"
    try:
        completed = subprocess.run(
            ["ssh", *_SSH_OPTIONS, host, "sudo", "-n", "/usr/local/sbin/pc-power.sh", remote_action],
            capture_output=True,
            text=True,
            timeout=timeout,
            check=False,
        )
    except subprocess.TimeoutExpired:
        return CommandResult(124, "", f"ssh {host}: таймаут")
    except OSError as exc:
        return CommandResult(127, "", f"ssh {host}: {exc.strerror or exc}")
    return CommandResult(completed.returncode, completed.stdout, completed.stderr)


def _failure(message: str) -> dict[str, Any]:
    return {
        "generated_at": now_iso(),
        "error": message,
        "host": None,
        "metrics": None,
        "docker": None,
        "stands": [],
        "services": None,
    }


class PCService:
    """Снимок ПК с коротким кэшем и единым SSH-вызовом."""

    def __init__(
        self,
        host: str = "pc",
        *,
        timeout: float = PROBE_TIMEOUT_SECONDS,
        ttl_seconds: float = PROBE_CACHE_SECONDS,
        probe: Callable[[str, str, float], CommandResult] | None = None,
        power_runner: Callable[[str, str, float], CommandResult] | None = None,
        clock: Callable[[], float] = time.monotonic,
    ) -> None:
        self.host = host
        self.timeout = timeout
        self.ttl_seconds = ttl_seconds
        self._probe = probe or ssh_probe
        self._power_runner = power_runner or ssh_power
        self._clock = clock
        self._lock = threading.Lock()
        self._cache: tuple[float, dict[str, Any]] | None = None

    def overview(self, *, fresh: bool = False) -> dict[str, Any]:
        with self._lock:
            now = self._clock()
            if (
                not fresh
                and self._cache is not None
                and self.ttl_seconds > 0
                and now - self._cache[0] < self.ttl_seconds
            ):
                return self._cache[1]
            data = self._collect()
            self._cache = (self._clock(), data)
            return data

    def _collect(self) -> dict[str, Any]:
        try:
            result = self._probe(self.host, PROBE_SCRIPT, self.timeout)
        except Exception as exc:  # noqa: BLE001 - SSH может упасть неожиданно
            logger.warning("Снимок ПК %s: %s", self.host, type(exc).__name__)
            return _failure(f"ПК недоступен: {type(exc).__name__}")
        if result.returncode != 0:
            detail = (result.stderr or "").strip() or (result.stdout or "").strip()
            detail = detail.splitlines()[-1][:300] if detail else f"код {result.returncode}"
            return _failure(f"ПК недоступен: {detail}")
        try:
            raw = json.loads(result.stdout)
        except ValueError:
            return _failure("ПК вернул некорректные данные")
        if not isinstance(raw, dict):
            return _failure("ПК вернул некорректные данные")
        data = dict(raw)
        data["generated_at"] = now_iso()
        data["error"] = None
        return data

    def power(self, action: str) -> ControlResult:
        if action not in PC_POWER_ACTIONS:
            raise ValueError("Недопустимое действие питания ПК")
        try:
            result = self._power_runner(self.host, action, self.timeout)
        except Exception as exc:  # noqa: BLE001 - SSH может упасть неожиданно
            logger.warning("Питание ПК %s (%s): %s", self.host, action, type(exc).__name__)
            return ControlResult(False, "Не удалось выполнить команду питания ПК", {"action": action})
        if result.returncode != 0:
            detail = (result.stderr or "").strip() or (result.stdout or "").strip()
            detail = detail.splitlines()[-1][:300] if detail else f"код {result.returncode}"
            verb = "перезагрузить" if action == "reboot" else "выключить"
            return ControlResult(
                False,
                f"Не удалось {verb} ПК: {detail}",
                {"action": action, "returncode": result.returncode},
            )
        if action == "reboot":
            message = f"Перезагрузка ПК запланирована через {PC_POWER_DELAY_SECONDS} секунды"
        else:
            message = f"Выключение ПК запланировано через {PC_POWER_DELAY_SECONDS} секунды"
        return ControlResult(True, message, {"action": action, "delay_seconds": PC_POWER_DELAY_SECONDS})
