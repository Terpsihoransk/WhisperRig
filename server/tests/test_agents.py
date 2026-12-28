from __future__ import annotations

import json
import os
from pathlib import Path

import pytest

from whisperrig.agents import (
    AgentCatalog,
    AgentCatalogError,
    AgentCatalogSources,
    AgentEnvironment,
)


def _write(path: Path, text: str) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(text, encoding="utf-8")


def _agent_md(description: str, body: str, *, permissions: str = "") -> str:
    perms = f"{permissions}\n" if permissions else ""
    return (
        "---\n"
        f"description: {description}\n"
        "mode: all\n"
        "model: opencode-go/deepseek-v4.1-flash\n"
        'color: "#7aa2f7"\n'
        f"{perms}"
        "---\n\n"
        f"{body}\n"
    )


@pytest.fixture
def fixture(tmp_path: Path):
    kate = tmp_path / "opencode"
    stepan = tmp_path / "opencode-stepan"
    _write(
        kate / "agents" / "kate-developer.md",
        _agent_md(
            "Агент-разработчик",
            "Загрузи skill `developer-flow` и `project-whisperrig`.",
            permissions=('permissions:\n  - action: edit\n    resource: "*"\n    effect: deny'),
        ),
    )
    _write(
        kate / "agents" / "designer.md",
        _agent_md("Дизайнер", "Загрузи skill design-review и design."),
    )
    _write(
        stepan / "agents" / "stepan-developer.md",
        _agent_md("Агент-разработчик Stepan", "Загрузи skill developer-flow."),
    )
    _write(
        kate / "opencode.json",
        json.dumps(
            {"agents": {"designer": {"hidden": True}, "kate-developer": {"hidden": False}}}
            | {"providers": {"polza": {"apiKey": "secret-value"}}}
        ),
    )
    _write(
        kate / "skills" / "developer-flow" / "SKILL.md",
        '---\nname: developer-flow\ndescription: "Порядок разработки"\n---\n\n# Разработка\n\nШаг 1.\n',
    )
    _write(kate / "skills" / "developer-flow" / "tdd.md", "# TDD\n\nКрасный до зелёного.\n")
    _write(
        kate / "skills" / "project-whisperrig" / "SKILL.md",
        "---\nname: project-whisperrig\ndescription: Правила WhisperRig\n---\n\n# Проект\n",
    )
    _write(
        kate / "skills" / "design" / "SKILL.md",
        '---\nname: design\ndescription: "Ядро дизайна"\n---\n\n# Дизайн\n',
    )
    _write(
        kate / "skills" / "design-review" / "SKILL.md",
        "---\nname: design-review\ndescription: Критика дизайна\n---\n\n# Ревью\n",
    )
    _write(kate / "skills" / "design" / "references" / "foo.md", "Ссылка\n")
    (kate / "skills" / "design" / "scripts").mkdir(parents=True, exist_ok=True)
    (kate / "skills" / "design" / "scripts" / "impeccable.exe").write_bytes(b"MZ" + b"\x00" * 20)
    _write(kate / "skills" / "design" / "references" / "picture.png", "not an image")
    _write(
        kate / "skills" / "developer-flow" / "huge.md",
        "x" * (512 * 1024 + 10),
    )
    _write(
        stepan / "skills" / "developer-flow" / "SKILL.md",
        "---\nname: developer-flow\ndescription: Порядок разработки\n---\n\n# Разработка\n",
    )
    _write(
        stepan / "skills" / "design" / "SKILL.md",
        "---\nname: design\ndescription: Ядро дизайна\n---\n\n# Дизайн\n",
    )
    _write(
        kate / "commands" / "audit.md",
        "---\ndescription: Аудит безопасности\nagent: audit\n---\n\nТекст команды\n",
    )
    config = {
        "users": {
            "user_kate": {
                "agents": {"developer": "kate-developer", "designer": "designer"},
            },
            "user_stepan": {"agents": {"developer": "stepan-developer"}},
        },
        "default_roles": {
            "developer": {
                "label": "Агент-разработчик",
                "trigger_status": "В очередь на разработку",
                "success_status": "Код-ревью",
            },
            "designer": {"label": "Дизайнер", "any_status": True},
        },
        "projects": {
            "WhisperRig": {
                "repo_path": "/secret/path",
                "github_repo": "example/WhisperRig",
                "skills": ["project-whisperrig"],
            }
        },
    }
    dispatcher_config = tmp_path / "dispatcher.json"
    dispatcher_config.write_text(json.dumps(config), encoding="utf-8")

    runs = tmp_path / "runs"
    runs.mkdir()
    old_log = runs / "20261227-120000-WR-1-developer.log"
    old_log.write_text(
        json.dumps(
            {
                "type": "tool_use",
                "part": {
                    "tool": "skill",
                    "state": {"input": {"id": "developer-flow"}, "status": "completed"},
                },
            }
        )
        + "\n"
        + json.dumps(
            {
                "type": "tool_use",
                "part": {"tool": "read", "state": {"input": {"path": "x"}}},
            }
        )
        + "\n",
        encoding="utf-8",
    )
    new_log = runs / "20261227-130000-WR-2-tester.log"
    new_log.write_text(
        json.dumps(
            {
                "type": "tool_use",
                "part": {
                    "tool": "skill",
                    "state": {"input": {"id": "project-whisperrig"}},
                },
            }
        )
        + "\n"
        + json.dumps(
            {
                "type": "tool_use",
                "part": {"tool": "skill", "state": {"input": {"id": "developer-flow"}}},
            }
        )
        + "\n",
        encoding="utf-8",
    )
    os.utime(old_log, (1000.0, 1000.0))
    os.utime(new_log, (2000.0, 2000.0))

    status = {
        "active_jobs": [
            {"issue": "WR-9", "role": "developer", "agent": "kate-developer", "user": "user_kate"}
        ],
        "last_job": {"issue": "WR-2", "role": "tester", "outcome": "error", "log_name": new_log.name},
        "recent_jobs": [
            {
                "issue": "WR-2",
                "role": "tester",
                "outcome": "error",
                "agent": "kate-tester",
                "log_name": new_log.name,
            },
            {
                "issue": "WR-1",
                "role": "developer",
                "outcome": "success",
                "agent": "kate-developer",
                "log_name": old_log.name,
            },
        ],
        "logs": [
            {
                "name": new_log.name,
                "issue": "WR-2",
                "role": "tester",
                "modified_at": "2026-12-27T13:00:00+00:00",
                "size_bytes": new_log.stat().st_size,
                "size_kb": 0.1,
            },
            {
                "name": old_log.name,
                "issue": "WR-1",
                "role": "developer",
                "modified_at": "2026-12-27T12:00:00+00:00",
                "size_bytes": old_log.stat().st_size,
                "size_kb": 0.1,
            },
        ],
    }
    sources = AgentCatalogSources(
        environments={
            "kate": AgentEnvironment("kate", "Kate", kate, 49374),
            "stepan": AgentEnvironment("stepan", "Stepan", stepan, 49375),
        },
        dispatcher_config=dispatcher_config,
        runs_dir=runs,
    )
    catalog = AgentCatalog(
        sources,
        dispatcher_status=lambda: status,
        cache_ttl=0,
        clock=lambda: 100.0,
    )
    return catalog, kate, stepan, new_log


def test_overview_agents_skills_roles_and_usage(fixture):
    catalog, _kate, _stepan, _log = fixture
    data = catalog.overview()
    assert data["generated_at"]
    envs = {item["id"]: item for item in data["environments"]}
    assert envs["kate"]["agent_count"] == 2
    assert envs["kate"]["skill_count"] == 4
    assert envs["kate"]["title"] == "Kate"
    assert envs["kate"]["role_agents"] == {"developer": "kate-developer", "designer": "designer"}
    assert envs["stepan"]["role_agents"] == {"developer": "stepan-developer"}

    agents = {(item["environment"], item["name"]): item for item in data["agents"]}
    kate_dev = agents[("kate", "kate-developer")]
    assert kate_dev["role"] == "developer"
    assert kate_dev["hidden"] is False
    assert kate_dev["skills"] == ["developer-flow", "project-whisperrig"]
    assert kate_dev["permissions"] == [{"action": "edit", "resource": "*", "effect": "deny"}]
    assert kate_dev["access"]
    designer = agents[("kate", "designer")]
    assert designer["hidden"] is True
    assert set(designer["skills"]) == {"design", "design-review"}
    assert agents[("stepan", "stepan-developer")]["role"] == "developer"

    skills = {(item["environment"], item["name"]): item for item in data["skills"]}
    flow = skills[("kate", "developer-flow")]
    assert flow["category"] == "flow"
    assert flow["agents"] == ["kate-developer"]
    assert flow["usage_count"] == 2
    assert flow["last_used_at"] == 2000 * 1000
    assert flow["files_count"] == 3
    assert flow["text_files_count"] == 3
    project_skill = skills[("kate", "project-whisperrig")]
    assert project_skill["category"] == "project"
    assert project_skill["projects"] == ["WhisperRig"]
    assert project_skill["usage_count"] == 1
    design = skills[("kate", "design")]
    assert design["category"] == "design"
    assert design["agents"] == ["designer"]
    assert design["files_count"] == 4
    assert design["text_files_count"] == 2
    assert data["usage"]["runs_scanned"] == 2

    roles = {role["key"]: role for role in data["roles"]}
    assert roles["developer"]["env_agents"] == {
        "kate": "kate-developer",
        "stepan": "stepan-developer",
    }
    assert roles["designer"]["any_status"] is True
    assert data["projects"][0]["skills"] == ["project-whisperrig"]
    assert len(data["commands"]) == 1
    assert data["commands"][0]["agent"] == "audit"
    assert data["active_jobs"][0]["issue"] == "WR-9"
    assert data["last_job"]["outcome"] == "error"
    assert data["recent_runs"][0]["name"] == "20261227-130000-WR-2-tester.log"
    assert data["recent_runs"][0]["outcome"] == "error"
    assert data["recent_runs"][0]["agent"] == "kate-tester"
    assert data["recent_runs"][1]["name"] == "20261227-120000-WR-1-developer.log"
    assert data["recent_runs"][1]["outcome"] == "success"
    assert data["recent_runs"][1]["agent"] == "kate-developer"
    assert "secret-value" not in json.dumps(data, ensure_ascii=False)
    assert "/secret/path" not in json.dumps(data, ensure_ascii=False)


def test_agent_and_skill_details_and_files(fixture):
    catalog, _kate, _stepan, _log = fixture
    detail = catalog.agent_detail("kate", "kate-developer")
    assert "Загрузи skill" in detail["agent"]["prompt"]
    assert detail["agent"]["description"] == "Агент-разработчик"
    assert "secret" not in json.dumps(detail, ensure_ascii=False)

    skill = catalog.skill_detail("kate", "developer-flow")
    assert "# Разработка" in skill["skill"]["content"]
    paths = {item["path"] for item in skill["skill"]["files"]}
    assert {"SKILL.md", "tdd.md", "huge.md"} <= paths

    file = catalog.skill_file("kate", "developer-flow", "tdd.md")
    assert "Красный до зелёного" in file["file"]["content"]
    assert file["file"]["path"] == "tdd.md"


def test_skill_file_security_limits_and_missing(fixture):
    catalog, _kate, _stepan, _log = fixture
    for bad in ("../agents/kate-developer.md", "/etc/passwd", "references/picture.png", "missing.md"):
        with pytest.raises(AgentCatalogError) as exc:
            catalog.skill_file("kate", "developer-flow", bad)
        assert exc.value.status_code == 404
    with pytest.raises(AgentCatalogError) as exc:
        catalog.skill_file("kate", "developer-flow", "huge.md")
    assert exc.value.status_code == 413
    with pytest.raises(AgentCatalogError) as exc:
        catalog.agent_detail("kate", "missing")
    assert exc.value.status_code == 404
    with pytest.raises(AgentCatalogError) as exc:
        catalog.skill_detail("kate", "missing")
    assert exc.value.status_code == 404
    with pytest.raises(AgentCatalogError) as exc:
        catalog.agent_detail("nope", "kate-developer")
    assert exc.value.status_code == 404


def test_missing_environment_and_bad_files_are_warnings(tmp_path: Path):
    missing = tmp_path / "missing"
    sources = AgentCatalogSources(
        environments={"kate": AgentEnvironment("kate", "Kate", missing, None)},
        dispatcher_config=tmp_path / "no-config.json",
        runs_dir=tmp_path / "no-runs",
    )
    catalog = AgentCatalog(sources, cache_ttl=0)
    data = catalog.overview()
    assert data["agents"] == []
    assert data["skills"] == []
    assert data["warnings"]
    assert any("kate" in item for item in data["warnings"])
    assert any("диспетчера" in item for item in data["warnings"])


def test_access_summary_and_extra_roles(tmp_path: Path):
    env = tmp_path / "env"
    agents_dir = env / "agents"
    agents_dir.mkdir(parents=True)

    def agent(name: str, permissions: str = "") -> None:
        perms = f"{permissions}\n" if permissions else ""
        _write(
            agents_dir / f"{name}.md",
            f"---\ndescription: {name}\nmode: all\n{perms}---\n\nПромпт\n",
        )

    def perm(action: str, resource: str, effect: str) -> str:
        return f'  - action: {action}\n    resource: "{resource}"\n    effect: {effect}'

    agent(
        "kate-readonly",
        "permissions:\n"
        + "\n".join(
            [
                perm("edit", "*", "deny"),
                perm("shell", "git commit*", "deny"),
                perm("shell", "git push*", "deny"),
                perm("shell", "gh pr create*", "deny"),
                perm("shell", "gh pr merge*", "deny"),
            ]
        ),
    )
    agent(
        "kate-git-agent",
        "permissions:\n"
        + "\n".join(
            [
                perm("edit", "*", "deny"),
                perm("shell", "git commit*", "deny"),
                perm("shell", "git push*", "deny"),
                perm("shell", "gh pr create*", "deny"),
            ]
        ),
    )
    agent("docs-merge", "permissions:\n" + perm("shell", "gh pr merge*", "deny"))
    agent("free")
    config = tmp_path / "dispatcher.json"
    config.write_text(
        json.dumps(
            {
                "users": {
                    "user_kate": {"agents": {"analyst": "kate-readonly"}},
                    "stepan": {"agents": {"analyst": "kate-git-agent"}},
                },
                "default_roles": {},
                "projects": {},
            }
        ),
        encoding="utf-8",
    )
    catalog = AgentCatalog(
        AgentCatalogSources(
            environments={"kate": AgentEnvironment("kate", "Kate", env, None)},
            dispatcher_config=config,
            runs_dir=tmp_path / "no-runs",
        ),
        cache_ttl=0,
    )
    data = catalog.overview()
    by_name = {item["name"]: item for item in data["agents"]}
    assert by_name["kate-readonly"]["access"] == "read-only"
    assert by_name["kate-git-agent"]["access"] == "merge разрешён; без commit/push/PR"
    assert by_name["docs-merge"]["access"] == "commit и PR разрешены; merge запрещён"
    assert by_name["free"]["access"] == "локальных ограничений нет"
    analyst = next(role for role in data["roles"] if role["key"] == "analyst")
    assert analyst["label"] == "Аналитик"
    assert analyst["env_agents"] == {"kate": "kate-readonly"}
