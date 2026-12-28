from unittest.mock import Mock

import pytest


@pytest.mark.parametrize("rehash", [False, True])
def test_password_change_during_verification(client, app, create_user, monkeypatch, rehash):
    create_user()
    auth = app.state.auth
    original = auth.hasher
    hasher = Mock(wraps=original)

    def verify(encoded, password):
        result = original.verify(encoded, password)
        auth.set_password("kate", "replacement-password")
        return result

    hasher.verify.side_effect = verify
    hasher.check_needs_rehash.return_value = rehash
    with monkeypatch.context() as patch:
        patch.setattr(auth, "hasher", hasher)
        response = client.post(
            "/api/v1/auth/login", json={"username": "kate", "password": "correct-horse-battery"}
        )
    assert response.status_code == 401
    assert (
        client.post(
            "/api/v1/auth/login", json={"username": "kate", "password": "replacement-password"}
        ).status_code
        == 200
    )


def test_absolute_expiry(app, create_user):
    user = create_user()
    auth = app.state.auth
    session = auth.create_device_session(user["id"], "phone", "android", with_csrf=False)
    with auth.db.connect() as conn:
        conn.execute("UPDATE devices SET created_at = '2000-01-01T00:00:00+00:00'")
    assert auth.authenticate_token(session["token"]) is None
    assert not auth.list_devices(user["id"])


def test_login_body_limit(client):
    assert client.post("/api/v1/auth/login", content=b" " * 16385).status_code == 413


def test_pending_login_counts_towards_limit(app):
    limiter = app.state.throttle
    assert [limiter.reserve("phone") for _ in range(4)] == [0, 0, 0, 1]
    limiter.release("phone")
    assert limiter.reserve("phone") == 0


def test_private_db(app, settings):
    assert settings.db_path.stat().st_mode & 0o777 == 0o600
    assert settings.db_path.parent.stat().st_mode & 0o777 == 0o700
