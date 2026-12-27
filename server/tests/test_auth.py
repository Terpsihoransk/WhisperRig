from __future__ import annotations

import sqlite3

from conftest import db_files_bytes


def test_wrong_password_and_unknown_user(client, settings, create_user):
    create_user("kate", "correct-horse-battery")
    response = client.post(
        "/api/v1/auth/login",
        json={"username": "kate", "password": "wrong-password", "client": "web"},
    )
    assert response.status_code == 401
    assert response.json()["error"]["code"] == "invalid_credentials"
    response = client.post(
        "/api/v1/auth/login",
        json={"username": "nobody", "password": "whatever-password", "client": "web"},
    )
    assert response.status_code == 401
    assert response.json()["error"]["code"] == "invalid_credentials"

    with sqlite3.connect(settings.db_path) as conn:
        events = [row[0] for row in conn.execute("SELECT event FROM audit_log ORDER BY id")]
        details = [row[0] for row in conn.execute("SELECT details FROM audit_log")]
    assert events.count("login_failed") == 2
    assert all("password" not in d for d in details)
    raw = db_files_bytes(settings)
    assert b"correct-horse-battery" not in raw
    assert b"wrong-password" not in raw
    assert response.request.content is not None


def test_web_login_cookie_me_and_devices(client, settings, create_user):
    create_user("kate", "correct-horse-battery")
    response = client.post(
        "/api/v1/auth/login",
        json={"username": "Kate", "password": "correct-horse-battery", "client": "web"},
    )
    assert response.status_code == 200
    body = response.json()
    assert body["user"]["username"] == "kate"
    assert body["csrf_token"]
    assert body["device"]["kind"] == "web"

    set_cookies = response.headers.get_list("set-cookie")
    session_cookie = next(c for c in set_cookies if c.startswith("whisperrig_session="))
    csrf_cookie = next(c for c in set_cookies if c.startswith("whisperrig_csrf="))
    assert "HttpOnly" in session_cookie
    assert "HttpOnly" not in csrf_cookie
    assert "SameSite=lax" in session_cookie

    raw_session = client.cookies.get("whisperrig_session")
    assert raw_session
    raw = db_files_bytes(settings)
    assert raw_session.encode() not in raw
    assert body["csrf_token"].encode() not in raw

    me = client.get("/api/v1/me")
    assert me.status_code == 200
    assert me.json()["user"]["username"] == "kate"
    assert me.json()["auth_method"] == "cookie"

    devices = client.get("/api/v1/devices")
    assert devices.status_code == 200
    listed = devices.json()["devices"]
    assert len(listed) == 1
    assert listed[0]["kind"] == "web"
    assert listed[0]["current"] is True
    assert "token_hash" not in listed[0]
    assert "csrf_hash" not in listed[0]


def test_android_token_login_usage_and_revoke(client, settings, create_user):
    create_user("kate", "correct-horse-battery")
    create_user("stepan", "another-secret-password")

    login = client.post(
        "/api/v1/auth/login",
        json={
            "username": "kate",
            "password": "correct-horse-battery",
            "client": "android",
            "device_name": "Test Phone",
        },
    )
    assert login.status_code == 200
    data = login.json()
    token = data["token"]
    device_id = data["device"]["id"]
    assert data["device"]["kind"] == "android"
    assert "whisperrig_session" not in login.cookies

    raw = db_files_bytes(settings)
    assert token.encode() not in raw
    with sqlite3.connect(settings.db_path) as conn:
        stored = conn.execute(
            "SELECT token_hash, csrf_hash FROM devices WHERE id = ?", (device_id,)
        ).fetchone()
    assert stored[0] != token
    assert len(stored[0]) == 64
    assert stored[1] is None

    headers = {"Authorization": f"Bearer {token}"}
    me = client.get("/api/v1/me", headers=headers)
    assert me.status_code == 200
    assert me.json()["auth_method"] == "bearer"
    assert me.json()["device"]["name"] == "Test Phone"

    stepan = client.post(
        "/api/v1/auth/login",
        json={"username": "stepan", "password": "another-secret-password", "client": "android"},
    ).json()
    stepan_headers = {"Authorization": f"Bearer {stepan['token']}"}
    foreign_delete = client.delete(f"/api/v1/devices/{device_id}", headers=stepan_headers)
    assert foreign_delete.status_code == 404
    assert client.get("/api/v1/me", headers=headers).status_code == 200

    revoked = client.delete(f"/api/v1/devices/{device_id}", headers=headers)
    assert revoked.status_code == 204
    assert client.get("/api/v1/me", headers=headers).status_code == 401
    devices = client.get("/api/v1/devices", headers=stepan_headers).json()["devices"]
    assert all(d["id"] != device_id for d in devices)


def test_bad_bearer_header_rejected(client):
    response = client.get("/api/v1/me", headers={"Authorization": "Basic abc"})
    assert response.status_code == 401
    response = client.get("/api/v1/me", headers={"Authorization": "Bearer "})
    assert response.status_code == 401
    response = client.get("/api/v1/me", headers={"Authorization": "Bearer unknown-token"})
    assert response.status_code == 401


def test_validation_error_format(client):
    response = client.post("/api/v1/auth/login", json={"username": "kate"})
    assert response.status_code == 422
    assert response.json()["error"]["code"] == "validation_error"
