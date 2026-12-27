"""Голосовой прокси: приём WAV от панели и вызов голосового API Джарвиса."""

from __future__ import annotations

import io
import wave
from email import policy as email_policy
from email.parser import BytesParser
from typing import Any

from .jarvis import JarvisClient, JarvisError

MAX_VOICE_BODY = 8 * 1024 * 1024
MAX_VOICE_SECONDS = 15.0
VOICE_USERS = {"kate": "kate", "stepan": "stepan"}
PERSON_BY_USER = {"kate": "Катя", "stepan": "Стёпа"}


class VoiceError(Exception):
    """Ошибка приёма голосовой команды до обращения к API Джарвиса."""

    def __init__(self, status_code: int, code: str, message: str) -> None:
        super().__init__(message)
        self.status_code = status_code
        self.code = code
        self.message = message


def voice_user_for(username: str) -> str:
    return VOICE_USERS.get(username.strip().lower(), "stepan")


def parse_voice_flag(value: str | None) -> bool:
    if value is None:
        return False
    norm = value.strip().lower()
    if norm in ("", "0", "false", "no", "off"):
        return False
    if norm in ("1", "true", "yes", "on"):
        return True
    raise VoiceError(400, "jarvis_invalid_field", "Поле «synthesize» должно быть true или false.")


def parse_multipart(content_type: str, raw_body: bytes) -> tuple[dict[str, str], dict[str, bytes]]:
    if not content_type or not content_type.lower().startswith("multipart/form-data"):
        raise VoiceError(
            415,
            "jarvis_unsupported_media_type",
            "Нужен запрос multipart/form-data с полем «audio».",
        )
    if not raw_body:
        raise VoiceError(400, "jarvis_invalid_body", "Тело запроса пустое.")
    header = b"Content-Type: " + content_type.encode("latin-1", "replace") + b"\r\nMIME-Version: 1.0\r\n\r\n"
    try:
        message = BytesParser(policy=email_policy.default).parsebytes(header + raw_body)
    except Exception:
        raise VoiceError(400, "jarvis_invalid_multipart", "Не удалось разобрать multipart-запрос.") from None
    if not message.is_multipart():
        raise VoiceError(400, "jarvis_invalid_multipart", "Тело запроса не является multipart/form-data.")
    fields: dict[str, str] = {}
    files: dict[str, bytes] = {}
    for part in message.iter_parts():
        name = part.get_param("name", header="content-disposition")
        if not name:
            continue
        payload = part.get_payload(decode=True) or b""
        if part.get_filename() is not None or name == "audio":
            files[name] = payload
        else:
            try:
                fields[name] = payload.decode("utf-8")
            except UnicodeDecodeError:
                raise VoiceError(400, "jarvis_invalid_field", f"Поле «{name}» должно быть в UTF-8.") from None
    return fields, files


def validate_wav(data: bytes) -> None:
    if not data:
        raise VoiceError(400, "jarvis_invalid_audio", "Файл аудио пустой.")
    if len(data) < 44 or data[:4] != b"RIFF" or data[8:12] != b"WAVE":
        raise VoiceError(400, "jarvis_invalid_audio", "Нужен WAV-файл (PCM, 16 бит).")
    try:
        with wave.open(io.BytesIO(data), "rb") as wav:
            channels = wav.getnchannels()
            width = wav.getsampwidth()
            rate = wav.getframerate()
            frames = wav.getnframes()
    except Exception:
        raise VoiceError(400, "jarvis_invalid_audio", "Не удалось прочитать WAV-файл.") from None
    if width != 2:
        raise VoiceError(400, "jarvis_invalid_audio", "Поддерживается только WAV PCM 16 бит.")
    if channels not in (1, 2):
        raise VoiceError(400, "jarvis_invalid_audio", "Поддерживается моно или стерео.")
    if not 8000 <= rate <= 48000:
        raise VoiceError(
            400, "jarvis_invalid_audio", "Частота дискретизации должна быть от 8000 до 48000 Гц."
        )
    duration = frames / float(rate) if rate else 0.0
    if duration <= 0:
        raise VoiceError(400, "jarvis_invalid_audio", "В WAV нет аудиоданных.")
    if duration > MAX_VOICE_SECONDS:
        raise VoiceError(400, "jarvis_invalid_audio", f"Аудио длиннее {int(MAX_VOICE_SECONDS)} с.")
    try:
        with wave.open(io.BytesIO(data), "rb") as wav:
            raw = wav.readframes(frames)
    except Exception:
        raise VoiceError(400, "jarvis_invalid_audio", "Не удалось прочитать WAV-файл.") from None
    if len(raw) != frames * channels * width:
        raise VoiceError(400, "jarvis_invalid_audio", "WAV-файл повреждён: данных меньше, чем в заголовке.")


class VoiceProxy:
    """Проверяет аудио и проксирует его в POST /api/v1/voice управляющего API Джарвиса."""

    def __init__(self, jarvis: JarvisClient) -> None:
        self._jarvis = jarvis

    def handle(self, content_type: str, raw_body: bytes, *, username: str) -> dict[str, Any]:
        if len(raw_body) > MAX_VOICE_BODY:
            raise VoiceError(413, "jarvis_payload_too_large", "Аудиофайл больше 8 МБ.")
        fields, files = parse_multipart(content_type, raw_body)
        audio = files.get("audio")
        if audio is None:
            raise VoiceError(400, "jarvis_invalid_field", "Нужно приложить поле «audio» с WAV-файлом.")
        validate_wav(audio)
        synthesize = parse_voice_flag(fields.get("synthesize"))
        # Пользователь берётся из сессии панели, а не из формы: kate → Катя, stepan → Стёпа.
        user = voice_user_for(username)
        data = self._jarvis.voice(audio, user, synthesize)
        if not isinstance(data, dict) or data.get("ok") is False:
            raise JarvisError("bad_response", "Некорректный ответ управляющего API Джарвиса")
        audio_field = data.get("audio")
        if audio_field is not None and (
            not isinstance(audio_field, dict) or not isinstance(audio_field.get("base64"), str)
        ):
            raise JarvisError("bad_response", "Некорректный ответ управляющего API Джарвиса")
        person = data.get("person")
        result: dict[str, Any] = {
            "ok": True,
            "user": user,
            "person": person if isinstance(person, str) and person else PERSON_BY_USER[user],
            "text": data.get("text") if isinstance(data.get("text"), str) else "",
            "handled": bool(data.get("handled")),
            "answer": data.get("answer") if isinstance(data.get("answer"), str) else None,
            "audio": audio_field,
        }
        if data.get("message"):
            result["message"] = str(data["message"])
        return result
