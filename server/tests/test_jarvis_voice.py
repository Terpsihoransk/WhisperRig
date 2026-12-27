from __future__ import annotations

import base64
import io
import json
import logging
import math
import struct
import wave
from pathlib import Path
from typing import Any

import httpx
import pytest
from fastapi.testclient import TestClient

from conftest import FAST_HASHER
from whisperrig.app import create_app
from whisperrig.jarvis import JarvisClient, JarvisError
from whisperrig.voice import MAX_VOICE_BODY

SECRET = "jarvis-secret-token-value"


def make_wav(
    seconds: float = 0.4,
    rate: int = 16000,
    channels: int = 1,
    width: int = 2,
    amplitude: int = 6000,
) -> bytes:
    frames = bytearray()
    for i in range(int(seconds * rate)):
        if width == 2:
            value = int(amplitude * math.sin(2 * math.pi * 440 * i / rate))
            frames += struct.pack("<h", value) * channels
        else:
            frames += bytes([128]) * channels
    buf = io.BytesIO()
    with wave.open(buf, "wb") as wav:
        wav.setnchannels(channels)
        wav.setsampwidth(width)
        wav.setframerate(rate)
        wav.writeframes(bytes(frames))
    return buf.getvalue()


def build_multipart(
    fields: dict[str, str],
    files: dict[str, tuple[str, bytes]],
    boundary: str = "----whisperrig-voice-test",
) -> tuple[bytes, str]:
    parts: list[bytes] = []
    for name, value in fields.items():
        parts.append(
            f'--{boundary}\r\nContent-Disposition: form-data; name="{name}"\r\n\r\n{value}\r\n'.encode()
        )
    for name, (filename, data) in files.items():
        parts.append(
            (
                f'--{boundary}\r\nContent-Disposition: form-data; name="{name}"; '
                f'filename="{filename}"\r\nContent-Type: audio/wav\r\n\r\n'
            ).encode()
            + data
            + b"\r\n"
        )
    parts.append(f"--{boundary}--\r\n".encode())
    return b"".join(parts), f"multipart/form-data; boundary={boundary}"


def _token_file(tmp_path: Path) -> Path:
    path = tmp_path / "api_token"
    path.write_text(SECRET, encoding="utf-8")
    path.chmod(0o600)
    return path


def test_client_voice_sends_multipart_and_parses_audio(tmp_path: Path, caplog):
    audio = make_wav()
    seen: dict[str, Any] = {}

    def handler(request: httpx.Request) -> httpx.Response:
        seen["method"] = request.method
        seen["path"] = request.url.path
        seen["auth"] = request.headers["authorization"]
        seen["content_type"] = request.headers["content-type"]
        seen["body"] = request.content
        return httpx.Response(
            200,
            json={
                "ok": True,
                "user": "kate",
                "person": "Катя",
                "text": "который час",
                "handled": True,
                "answer": "Сейчас 01:07",
                "audio": {
                    "mime": "audio/wav",
                    "format": "wav",
                    "base64": base64.b64encode(audio).decode("ascii"),
                },
            },
        )

    caplog.set_level(logging.DEBUG)
    http = httpx.Client(transport=httpx.MockTransport(handler))
    client = JarvisClient("http://127.0.0.1:8788", _token_file(tmp_path), http_client=http)
    result = client.voice(audio, "kate", synthesize=True)

    assert result["person"] == "Катя"
    assert result["audio"]["base64"] == base64.b64encode(audio).decode("ascii")
    assert seen["method"] == "POST"
    assert seen["path"] == "/api/v1/voice"
    assert seen["auth"] == f"Bearer {SECRET}"
    assert seen["content_type"].startswith("multipart/form-data; boundary=")
    assert audio in seen["body"]
    assert b'name="user"' in seen["body"] and b"kate" in seen["body"]
    assert b'name="synthesize"' in seen["body"] and b"true" in seen["body"]
    assert SECRET not in caplog.text


def test_client_voice_errors_timeout_and_no_token_leak(tmp_path: Path, caplog):
    caplog.set_level(logging.DEBUG)
    audio = make_wav()

    def timeout_handler(request: httpx.Request) -> httpx.Response:
        raise httpx.ReadTimeout("slow", request=request)

    client = JarvisClient(
        "http://127.0.0.1:8788",
        _token_file(tmp_path),
        http_client=httpx.Client(transport=httpx.MockTransport(timeout_handler)),
    )
    with pytest.raises(JarvisError) as exc_info:
        client.voice(audio, "kate")
    assert exc_info.value.code == "timeout"

    def recognition_handler(request: httpx.Request) -> httpx.Response:
        return httpx.Response(
            422,
            json={
                "ok": False,
                "error": {
                    "code": "recognition_failed",
                    "message": "Речь не распознана. Запишите команду ещё раз.",
                },
            },
        )

    client = JarvisClient(
        "http://127.0.0.1:8788",
        _token_file(tmp_path),
        http_client=httpx.Client(transport=httpx.MockTransport(recognition_handler)),
    )
    with pytest.raises(JarvisError) as exc_info:
        client.voice(audio, "kate", synthesize=True)
    assert exc_info.value.code == "recognition_failed"
    assert exc_info.value.status_code == 422
    assert exc_info.value.message == "Речь не распознана. Запишите команду ещё раз."
    assert SECRET not in caplog.text
    assert SECRET not in str(exc_info.value)

    def connect_handler(request: httpx.Request) -> httpx.Response:
        raise httpx.ConnectError("нет связи", request=request)

    client = JarvisClient(
        "http://127.0.0.1:8788",
        _token_file(tmp_path),
        http_client=httpx.Client(transport=httpx.MockTransport(connect_handler)),
    )
    with pytest.raises(JarvisError) as exc_info:
        client.voice(audio, "stepan")
    assert exc_info.value.code == "unavailable"
    assert SECRET not in caplog.text


class FakeVoiceJarvis:
    def __init__(self) -> None:
        self.calls: list[dict[str, Any]] = []
        self.error: JarvisError | None = None
        self.overrides: dict[str, Any] = {}

    def voice(
        self,
        audio: bytes,
        user: str,
        synthesize: bool = False,
        *,
        filename: str = "command.wav",
    ) -> dict[str, Any]:
        if self.error is not None:
            raise self.error
        self.calls.append({"audio": audio, "user": user, "synthesize": synthesize, "filename": filename})
        payload: dict[str, Any] = {
            "ok": True,
            "user": user,
            "person": {"kate": "Катя", "stepan": "Стёпа"}[user],
            "text": "который час",
            "handled": True,
            "answer": "Сейчас 01:07",
            "audio": None,
        }
        payload.update(self.overrides)
        return payload


class _FakeInspector:
    def __init__(self, *, active: bool = True) -> None:
        self.active = active

    def services(self) -> dict[str, Any]:
        return {
            "error": None,
            "items": [
                {
                    "unit": "jarvis-voice",
                    "label": "Джарвис",
                    "state": "active" if self.active else "inactive",
                    "active": self.active,
                    "error": None,
                }
            ],
        }


class _FakeDashboard:
    def __init__(self, *, active: bool = True) -> None:
        self.inspector = _FakeInspector(active=active)


def _make_app(settings, *, active: bool = True):
    jarvis = FakeVoiceJarvis()
    app = create_app(
        settings,
        password_hasher=FAST_HASHER,
        dashboard=_FakeDashboard(active=active),
        jarvis=jarvis,
    )
    app.state.auth.create_user("kate", "correct-horse-battery")
    app.state.auth.create_user("stepan", "another-secret-password")
    return app, jarvis


def _web_login(
    client: TestClient, username: str = "kate", password: str = "correct-horse-battery"
) -> dict[str, str]:
    response = client.post(
        "/api/v1/auth/login",
        json={"username": username, "password": password, "client": "web"},
    )
    assert response.status_code == 200
    return {"X-CSRF-Token": response.json()["csrf_token"]}


def _bearer(
    client: TestClient, username: str = "kate", password: str = "correct-horse-battery"
) -> dict[str, str]:
    response = client.post(
        "/api/v1/auth/login",
        json={"username": username, "password": password, "client": "android"},
    )
    assert response.status_code == 200
    return {"Authorization": f"Bearer {response.json()['token']}"}


def _audit_rows(app) -> list[dict[str, Any]]:
    with app.state.db.connect() as conn:
        rows = conn.execute("SELECT event, details FROM audit_log ORDER BY id").fetchall()
    return [{"event": row["event"], "details": json.loads(row["details"] or "{}")} for row in rows]


def test_voice_endpoint_requires_auth_and_csrf(settings):
    app, jarvis = _make_app(settings)
    body, content_type = build_multipart({"synthesize": "true"}, {"audio": ("command.wav", make_wav())})
    with TestClient(app) as client:
        headers = {"Content-Type": content_type}
        unauthorized = client.post("/api/v1/jarvis/voice", content=body, headers=headers)
        assert unauthorized.status_code == 401
        assert unauthorized.json()["error"]["code"] == "unauthorized"
        assert jarvis.calls == []

        _web_login(client)
        without_csrf = client.post("/api/v1/jarvis/voice", content=body, headers=headers)
        assert without_csrf.status_code == 403
        assert without_csrf.json()["error"]["code"] == "csrf_failed"
        assert jarvis.calls == []

        bearer = _bearer(client, "stepan", "another-secret-password")
        accepted = client.post("/api/v1/jarvis/voice", content=body, headers={**headers, **bearer})
        assert accepted.status_code == 200
        assert accepted.json()["person"] == "Стёпа"
        assert jarvis.calls[-1]["user"] == "stepan"


def test_voice_success_maps_user_synthesize_and_audits(settings):
    app, jarvis = _make_app(settings)
    audio = make_wav(seconds=0.3, channels=2)
    synth_audio = make_wav(seconds=0.2)
    jarvis.overrides = {
        "audio": {
            "mime": "audio/wav",
            "format": "wav",
            "base64": base64.b64encode(synth_audio).decode("ascii"),
        }
    }
    with TestClient(app) as client:
        csrf = _web_login(client)
        body, content_type = build_multipart(
            {"synthesize": "true", "user": "stepan"},
            {"audio": ("command.wav", audio)},
        )
        response = client.post(
            "/api/v1/jarvis/voice",
            content=body,
            headers={"Content-Type": content_type, **csrf},
        )
        assert response.status_code == 200
        result = response.json()
        assert result["ok"] is True
        assert result["user"] == "kate"
        assert result["person"] == "Катя"
        assert result["text"] == "который час"
        assert result["handled"] is True
        assert result["answer"] == "Сейчас 01:07"
        assert result["audio"]["base64"] == base64.b64encode(synth_audio).decode("ascii")
        assert jarvis.calls[-1] == {
            "audio": audio,
            "user": "kate",
            "synthesize": True,
            "filename": "command.wav",
        }
        rows = [row for row in _audit_rows(app) if row["event"] == "jarvis_voice_command"]
        assert rows[-1]["details"] == {
            "person": "Катя",
            "handled": True,
            "text_length": len("который час"),
            "synthesized": True,
        }

        jarvis.overrides = {}
        quiet_body, quiet_type = build_multipart({"synthesize": "false"}, {"audio": ("command.wav", audio)})
        quiet = client.post(
            "/api/v1/jarvis/voice",
            content=quiet_body,
            headers={"Content-Type": quiet_type, **csrf},
        )
        assert quiet.status_code == 200
        assert quiet.json()["audio"] is None
        assert jarvis.calls[-1]["synthesize"] is False
        assert jarvis.calls[-1]["user"] == "kate"

        csrf = _web_login(client, "stepan", "another-secret-password")
        stepan_body, stepan_type = build_multipart({}, {"audio": ("command.wav", audio)})
        stepan = client.post(
            "/api/v1/jarvis/voice",
            content=stepan_body,
            headers={"Content-Type": stepan_type, **csrf},
        )
        assert stepan.status_code == 200
        assert stepan.json()["user"] == "stepan"
        assert stepan.json()["person"] == "Стёпа"
        assert jarvis.calls[-1]["synthesize"] is False

        jarvis.overrides = {"handled": False, "answer": None, "message": "Команда не распознана."}
        unhandled = client.post(
            "/api/v1/jarvis/voice",
            content=stepan_body,
            headers={"Content-Type": stepan_type, **csrf},
        )
        assert unhandled.status_code == 200
        assert unhandled.json()["handled"] is False
        assert unhandled.json()["answer"] is None
        assert unhandled.json()["message"] == "Команда не распознана."
        assert unhandled.json()["audio"] is None


def test_voice_validation_errors(settings):
    app, jarvis = _make_app(settings)
    with TestClient(app) as client:
        csrf = _web_login(client)
        audio = make_wav()

        def send(content: bytes, content_type: str):
            return client.post(
                "/api/v1/jarvis/voice",
                content=content,
                headers={"Content-Type": content_type, **csrf},
            )

        not_multipart = send(b"{}", "application/json")
        assert not_multipart.status_code == 415
        assert not_multipart.json()["error"]["code"] == "jarvis_unsupported_media_type"

        empty_body = send(b"", "multipart/form-data; boundary=x")
        assert empty_body.status_code == 400
        assert empty_body.json()["error"]["code"] == "jarvis_invalid_body"

        broken = send(b"not multipart at all", "multipart/form-data; boundary=x")
        assert broken.status_code == 400
        assert broken.json()["error"]["code"] == "jarvis_invalid_multipart"

        missing_audio_body, missing_audio_type = build_multipart({"synthesize": "true"}, {})
        missing_audio = send(missing_audio_body, missing_audio_type)
        assert missing_audio.status_code == 400
        assert missing_audio.json()["error"]["code"] == "jarvis_invalid_field"

        for bad_audio, expected_message in [
            (b"", "Файл аудио пустой."),
            (b"not a wav", "Нужен WAV-файл (PCM, 16 бит)."),
            (make_wav(width=1), "Поддерживается только WAV PCM 16 бит."),
            (make_wav(rate=4000, seconds=0.1), "Частота дискретизации должна быть от 8000 до 48000 Гц."),
            (make_wav(rate=8000, seconds=16), "Аудио длиннее 15 с."),
            (audio[:-10], "WAV-файл повреждён: данных меньше, чем в заголовке."),
        ]:
            body, content_type = build_multipart({}, {"audio": ("command.wav", bad_audio)})
            response = send(body, content_type)
            assert response.status_code == 400
            assert response.json()["error"]["code"] == "jarvis_invalid_audio"
            assert response.json()["error"]["message"] == expected_message

        bad_flag_body, bad_flag_type = build_multipart(
            {"synthesize": "maybe"}, {"audio": ("command.wav", audio)}
        )
        bad_flag = send(bad_flag_body, bad_flag_type)
        assert bad_flag.status_code == 400
        assert bad_flag.json()["error"]["code"] == "jarvis_invalid_field"

        too_large = b"x" * (MAX_VOICE_BODY + 1)
        oversized = send(too_large, "multipart/form-data; boundary=x")
        assert oversized.status_code == 413
        assert oversized.json()["error"]["code"] == "jarvis_payload_too_large"

        assert jarvis.calls == []


def test_voice_maps_jarvis_errors(settings):
    app, jarvis = _make_app(settings)
    audio = make_wav()
    body, content_type = build_multipart({"synthesize": "true"}, {"audio": ("command.wav", audio)})
    with TestClient(app) as client:
        csrf = _web_login(client)
        cases = [
            ("recognition_failed", 422, "jarvis_recognition_failed", "Речь не распознана."),
            ("tts_unavailable", 503, "jarvis_tts_unavailable", "Не удалось синтезировать ответ."),
            ("timeout", 504, "jarvis_timeout", "Джарвис не ответил вовремя."),
            ("unavailable", 503, "jarvis_unavailable", "Сервис Джарвиса недоступен"),
            ("invalid_audio", 400, "jarvis_invalid_audio", "Файл аудио пустой."),
            ("invalid_field", 400, "jarvis_invalid_field", "Поле «user» должно быть «kate» или «stepan»."),
            ("busy", 409, "jarvis_busy", "Джарвис занят."),
            ("payload_too_large", 413, "jarvis_payload_too_large", "Тело запроса больше 8 МБ."),
            ("unsupported_media_type", 415, "jarvis_unsupported_media_type", "Нужен multipart."),
            ("unauthorized", 502, "jarvis_auth_failed", "Неверный токен."),
        ]
        for upstream_code, expected_status, expected_code, message in cases:
            jarvis.error = JarvisError(upstream_code, message, 400)
            response = client.post(
                "/api/v1/jarvis/voice",
                content=body,
                headers={"Content-Type": content_type, **csrf},
            )
            assert response.status_code == expected_status, upstream_code
            error = response.json()["error"]
            assert error["code"] == expected_code
            assert error["message"] == message

        jarvis.error = None
        jarvis.overrides = {"audio": {"mime": "audio/wav", "base64": 123}}
        bad_audio = client.post(
            "/api/v1/jarvis/voice",
            content=body,
            headers={"Content-Type": content_type, **csrf},
        )
        assert bad_audio.status_code == 502
        assert bad_audio.json()["error"]["code"] == "jarvis_bad_response"


def test_voice_rejected_when_service_stopped(settings):
    app, jarvis = _make_app(settings, active=False)
    audio = make_wav()
    body, content_type = build_multipart({"synthesize": "true"}, {"audio": ("command.wav", audio)})
    with TestClient(app) as client:
        csrf = _web_login(client)
        response = client.post(
            "/api/v1/jarvis/voice",
            content=body,
            headers={"Content-Type": content_type, **csrf},
        )
        assert response.status_code == 503
        assert response.json()["error"]["code"] == "jarvis_unavailable"
        assert jarvis.calls == []
