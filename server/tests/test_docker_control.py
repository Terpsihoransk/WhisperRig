from __future__ import annotations

import pytest

from whisperrig.docker import DockerControl
from whisperrig.inspector import CommandResult


class Recorder:
    def __init__(self, results: list[CommandResult | Exception]) -> None:
        self.calls: list[tuple[list[str], float]] = []
        self.results = results

    def __call__(self, args: list[str], timeout: float = 2.0) -> CommandResult:
        self.calls.append((list(args), timeout))
        result = self.results.pop(0) if self.results else CommandResult(0, "", "")
        if isinstance(result, Exception):
            raise result
        return result


def test_containers_parse_image_state_health_ports_and_sort():
    stdout = (
        "youtrack|jetbrains/youtrack:2026.3.22418|running|Up 4 hours|0.0.0.0:8080->8080/tcp\n"
        "grafana|grafana/grafana:10.1.0|running|Up 4 hours (healthy)|0.0.0.0:3000->3000/tcp\n"
        "broken|postgres:17-alpine|exited|Exited (1) 2 minutes ago (unhealthy)|\n"
        "starting|app:latest|running|Up 10 seconds (health: starting)|8080/tcp\n"
        "\n"
    )
    runner = Recorder([CommandResult(0, stdout, "")])
    control = DockerControl(run=runner)
    result = control.containers()
    assert result["error"] is None
    names = [item["name"] for item in result["containers"]]
    assert names == ["broken", "grafana", "starting", "youtrack"]
    by_name = {item["name"]: item for item in result["containers"]}
    assert by_name["grafana"]["image"] == "grafana/grafana:10.1.0"
    assert by_name["grafana"]["health"] == "healthy"
    assert by_name["grafana"]["ports"] == "0.0.0.0:3000->3000/tcp"
    assert by_name["grafana"]["state"] == "running"
    assert by_name["broken"]["health"] == "unhealthy"
    assert by_name["broken"]["ports"] == ""
    assert by_name["starting"]["health"] == "starting"
    assert by_name["youtrack"]["health"] is None
    assert by_name["youtrack"]["image"] == "jetbrains/youtrack:2026.3.22418"
    assert runner.calls[0][0] == [
        "docker",
        "ps",
        "-a",
        "--no-trunc",
        "--format",
        "{{.Names}}|{{.Image}}|{{.State}}|{{.Status}}|{{.Ports}}",
    ]
    assert runner.calls[0][1] == 5.0


def test_containers_report_command_failure_and_exception():
    failed = DockerControl(run=Recorder([CommandResult(1, "", "Cannot connect to the Docker daemon")]))
    result = failed.containers()
    assert result["containers"] == []
    assert result["error"] is not None
    assert "Cannot connect to the Docker daemon" in result["error"]

    broken = DockerControl(run=Recorder([FileNotFoundError("docker")]))
    result = broken.containers()
    assert result["containers"] == []
    assert result["error"] is not None
    assert "FileNotFoundError" in result["error"]


def test_logs_uses_tail_and_combines_streams():
    runner = Recorder(
        [
            CommandResult(0, "line 1\nline 2\n", "stderr line\n"),
            CommandResult(1, "", "Error response from daemon: No such container"),
        ]
    )
    control = DockerControl(run=runner)
    data = control.logs("youtrack", 200)
    assert data == {
        "container": "youtrack",
        "lines": ["line 1", "line 2", "stderr line"],
        "error": None,
    }
    assert runner.calls[0][0] == ["docker", "logs", "--tail", "200", "youtrack"]
    assert runner.calls[0][1] == 10.0

    failed = control.logs("youtrack", 10)
    assert failed["lines"] == []
    assert failed["error"] is not None
    assert "No such container" in failed["error"]

    raising = DockerControl(run=Recorder([TimeoutError("slow")])).logs("youtrack", 10)
    assert raising["lines"] == []
    assert raising["error"] == "Не удалось выполнить docker logs"

    with pytest.raises(ValueError):
        control.logs("../etc/passwd", 10)
    with pytest.raises(ValueError):
        control.logs("youtrack", 0)
    with pytest.raises(ValueError):
        control.logs("youtrack", 1001)


def test_actions_run_exact_docker_command_and_errors():
    runner = Recorder(
        [
            CommandResult(0, "youtrack\n", ""),
            CommandResult(0, "youtrack\n", ""),
            CommandResult(0, "youtrack\n", ""),
            CommandResult(1, "", "Error response from daemon: container stopped"),
        ]
    )
    control = DockerControl(run=runner)
    started = control.action("start", "youtrack")
    assert started.ok is True
    assert started.message == "Контейнер запущен: youtrack"
    assert started.details == {"container": "youtrack", "container_action": "start"}
    stopped = control.action("stop", "youtrack")
    assert stopped.ok is True
    assert stopped.message == "Контейнер остановлен: youtrack"
    restarted = control.action("restart", "youtrack")
    assert restarted.ok is True
    assert restarted.message == "Контейнер перезапущен: youtrack"
    assert runner.calls[0][0] == ["docker", "start", "youtrack"]
    assert runner.calls[1][0] == ["docker", "stop", "youtrack"]
    assert runner.calls[2][0] == ["docker", "restart", "youtrack"]
    assert runner.calls[0][1] == 30.0

    failed = control.action("restart", "youtrack")
    assert failed.ok is False
    assert "container stopped" in failed.message
    assert failed.details["returncode"] == 1

    raising = DockerControl(run=Recorder([FileNotFoundError("docker")])).action("start", "youtrack")
    assert raising.ok is False
    assert raising.message == "Не удалось выполнить команду docker"

    with pytest.raises(ValueError):
        control.action("remove", "youtrack")
    with pytest.raises(ValueError):
        control.action("restart", "youtrack --force")
    with pytest.raises(ValueError):
        control.action("restart", "")
