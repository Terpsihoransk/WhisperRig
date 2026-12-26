from __future__ import annotations

import pytest


def test_health_without_auth(client):
    response = client.get("/api/v1/health")
    assert response.status_code == 200
    assert response.json() == {"status": "ok"}


@pytest.mark.parametrize(
    ("method", "path"),
    [
        ("get", "/api/v1/me"),
        ("get", "/api/v1/devices"),
        ("post", "/api/v1/auth/logout"),
        ("delete", "/api/v1/devices/1"),
    ],
)
def test_protected_endpoints_require_auth(client, method, path):
    response = client.request(method, path)
    assert response.status_code == 401
    assert response.json()["error"]["code"] == "unauthorized"


def test_unknown_api_route_returns_json_404(client):
    response = client.get("/api/v1/unknown")
    assert response.status_code == 404
    assert response.json()["error"]["code"] == "not_found"
    response = client.post("/api/v1/unknown", json={})
    assert response.status_code == 404
    assert response.json()["error"]["code"] == "not_found"


def test_spa_serving_and_traversal(client):
    response = client.get("/")
    assert response.status_code == 200
    assert "WhisperRig" in response.text
    response = client.get("/devices")
    assert response.status_code == 200
    assert "WhisperRig" in response.text
    response = client.get("/assets/app.js")
    assert response.status_code == 200
    assert "console.log('ok')" in response.text
    response = client.get("/..%2F..%2Fetc%2Fpasswd")
    assert response.status_code == 200
    assert "root:" not in response.text


def test_missing_web_build_returns_503(tmp_path):
    from fastapi.testclient import TestClient

    from whisperrig.app import create_app
    from whisperrig.config import Settings

    settings = Settings(
        data_dir=tmp_path / "data",
        db_path=tmp_path / "data" / "db.sqlite",
        web_dir=tmp_path / "missing-web",
        cookie_secure=False,
    )
    with TestClient(create_app(settings)) as client:
        response = client.get("/")
        assert response.status_code == 503
        assert response.json()["error"]["code"] == "web_not_built"
