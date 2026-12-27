from __future__ import annotations


def _web_login(client, username="kate", password="correct-horse-battery") -> str:
    response = client.post(
        "/api/v1/auth/login",
        json={"username": username, "password": password, "client": "web"},
    )
    assert response.status_code == 200
    return response.json()["csrf_token"]


def test_csrf_required_for_cookie_logout(client, create_user):
    create_user()
    csrf = _web_login(client)
    response = client.post("/api/v1/auth/logout")
    assert response.status_code == 403
    assert response.json()["error"]["code"] == "csrf_failed"
    assert client.get("/api/v1/me").status_code == 200

    response = client.post("/api/v1/auth/logout", headers={"X-CSRF-Token": "wrong"})
    assert response.status_code == 403

    response = client.post("/api/v1/auth/logout", headers={"X-CSRF-Token": csrf})
    assert response.status_code == 204
    assert client.get("/api/v1/me").status_code == 401


def test_csrf_required_for_cookie_device_delete(client, create_user):
    create_user()
    csrf = _web_login(client)
    device_id = client.get("/api/v1/devices").json()["devices"][0]["id"]
    response = client.delete(f"/api/v1/devices/{device_id}")
    assert response.status_code == 403
    assert client.get("/api/v1/me").status_code == 200

    response = client.delete(f"/api/v1/devices/{device_id}", headers={"X-CSRF-Token": csrf})
    assert response.status_code == 204
    assert client.get("/api/v1/me").status_code == 401


def test_web_can_revoke_other_device_with_csrf(client, create_user):
    create_user()
    csrf = _web_login(client)
    android = client.post(
        "/api/v1/auth/login",
        json={"username": "kate", "password": "correct-horse-battery", "client": "android"},
    ).json()
    response = client.delete(f"/api/v1/devices/{android['device']['id']}", headers={"X-CSRF-Token": csrf})
    assert response.status_code == 204
    assert client.get("/api/v1/me").status_code == 200
    assert (
        client.get("/api/v1/me", headers={"Authorization": f"Bearer {android['token']}"}).status_code == 401
    )


def test_login_throttle_blocks_after_failures(client, create_user):
    create_user("kate", "correct-horse-battery")
    create_user("stepan", "another-secret-password")
    for _ in range(3):
        response = client.post(
            "/api/v1/auth/login",
            json={"username": "kate", "password": "wrong-password", "client": "web"},
        )
        assert response.status_code == 401

    blocked = client.post(
        "/api/v1/auth/login",
        json={"username": "kate", "password": "correct-horse-battery", "client": "web"},
    )
    assert blocked.status_code == 429
    assert blocked.json()["error"]["code"] == "rate_limited"
    assert int(blocked.headers["Retry-After"]) > 0

    other = client.post(
        "/api/v1/auth/login",
        json={"username": "stepan", "password": "another-secret-password", "client": "web"},
    )
    assert other.status_code == 200


def test_login_throttle_window_and_reset():
    from whisperrig.throttle import LoginThrottle

    now = [100.0]
    throttle = LoginThrottle(3, 60, 120, clock=lambda: now[0])
    assert throttle.retry_after("kate") == 0
    throttle.record_failure("kate")
    throttle.record_failure("kate")
    throttle.record_failure("kate")
    assert throttle.retry_after("kate") == 120
    now[0] += 121
    assert throttle.retry_after("kate") == 0
    throttle.record_failure("kate")
    throttle.record_success("kate")
    assert throttle.retry_after("kate") == 0
    # Старые неудачи вне окна не копятся.
    throttle.record_failure("stepan")
    throttle.record_failure("stepan")
    now[0] += 61
    throttle.record_failure("stepan")
    assert throttle.retry_after("stepan") == 0
