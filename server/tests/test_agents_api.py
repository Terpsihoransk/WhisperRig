from __future__ import annotations

from pathlib import Path

from fastapi.testclient import TestClient

from conftest import FAST_HASHER
from test_agents import _write
from whisperrig.agents import AgentCatalog, AgentCatalogSources, AgentEnvironment
from whisperrig.app import create_app


def _make_app(settings, tmp_path: Path):
    env = tmp_path / "env"
    _write(
        env / "agents" / "kate-developer.md",
        "---\ndescription: Разработчик\nmode: all\n---\n\nПромпт разработчика\n",
    )
    _write(
        env / "skills" / "developer-flow" / "SKILL.md",
        "---\nname: developer-flow\ndescription: Порядок\n---\n\n# Разработка\n",
    )
    _write(env / "skills" / "developer-flow" / "tdd.md", "TDD\n")
    sources = AgentCatalogSources(
        environments={"kate": AgentEnvironment("kate", "Kate", env, 49374)},
        dispatcher_config=tmp_path / "absent.json",
        runs_dir=tmp_path / "runs-absent",
    )
    catalog = AgentCatalog(sources, cache_ttl=0)
    app = create_app(settings, password_hasher=FAST_HASHER, agent_catalog=catalog)
    app.state.auth.create_user("kate", "correct-horse-battery")
    return app


def _bearer(client: TestClient) -> dict[str, str]:
    response = client.post(
        "/api/v1/auth/login",
        json={"username": "kate", "password": "correct-horse-battery", "client": "android"},
    )
    assert response.status_code == 200
    return {"Authorization": f"Bearer {response.json()['token']}"}


def test_agents_api_requires_auth(settings, tmp_path):
    app = _make_app(settings, tmp_path)
    with TestClient(app) as client:
        assert client.get("/api/v1/agents/overview").status_code == 401
        assert client.get("/api/v1/agents/kate/agents/kate-developer").status_code == 401
        assert client.get("/api/v1/agents/kate/skills/developer-flow").status_code == 401
        assert client.get("/api/v1/agents/kate/skills/developer-flow/file?path=tdd.md").status_code == 401


def test_agents_api_reads_catalog(settings, tmp_path):
    app = _make_app(settings, tmp_path)
    with TestClient(app) as client:
        headers = _bearer(client)
        overview = client.get("/api/v1/agents/overview", headers=headers)
        assert overview.status_code == 200
        body = overview.json()
        assert body["environments"][0]["id"] == "kate"
        assert body["agents"][0]["name"] == "kate-developer"
        assert body["skills"][0]["name"] == "developer-flow"

        agent = client.get("/api/v1/agents/kate/agents/kate-developer", headers=headers)
        assert agent.status_code == 200
        assert agent.json()["agent"]["prompt"] == "Промпт разработчика"

        skill = client.get("/api/v1/agents/kate/skills/developer-flow", headers=headers)
        assert skill.status_code == 200
        assert "# Разработка" in skill.json()["skill"]["content"]
        assert {item["path"] for item in skill.json()["skill"]["files"]} == {"SKILL.md", "tdd.md"}

        file = client.get(
            "/api/v1/agents/kate/skills/developer-flow/file",
            params={"path": "tdd.md"},
            headers=headers,
        )
        assert file.status_code == 200
        assert file.json()["file"]["content"] == "TDD\n"

        missing = client.get("/api/v1/agents/kate/skills/developer-flow/file?path=../x.md", headers=headers)
        assert missing.status_code == 404
        assert missing.json()["error"]["code"] == "file_not_found"

        missing_agent = client.get("/api/v1/agents/kate/agents/nobody", headers=headers)
        assert missing_agent.status_code == 404
        assert missing_agent.json()["error"]["code"] == "agent_not_found"

        nostrud = client.get("/api/v1/agents/kate/skills/developer-flow/file", headers=headers)
        assert nostrud.status_code == 422


def test_agents_api_is_read_only(settings, tmp_path):
    app = _make_app(settings, tmp_path)
    with TestClient(app) as client:
        headers = _bearer(client)
        for method in ("post", "put", "patch", "delete"):
            response = getattr(client, method)("/api/v1/agents/overview", headers=headers)
            assert response.status_code == 404
