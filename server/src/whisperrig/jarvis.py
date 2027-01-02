"""Клиент управляющего API Джарвиса: loopback и Bearer-токен из файла 600."""

from __future__ import annotations

import logging
from pathlib import Path
from typing import Any
from urllib.parse import quote, urlparse

import httpx

logger = logging.getLogger(__name__)

DEFAULT_JARVIS_URL = "http://127.0.0.1:8788"
DEFAULT_JARVIS_TOKEN_FILE = Path("~/.config/jarvis/api_token")
MAX_AUDIT_LIMIT = 200


class JarvisError(Exception):
    """Ошибка управляющего API Джарвиса; токен в сообщения и логи не попадает."""

    def __init__(self, code: str, message: str, status_code: int | None = None) -> None:
        super().__init__(message)
        self.code = code
        self.message = message
        self.status_code = status_code


def read_jarvis_token(token_file: Path | str) -> str:
    """Читает Bearer-токен Джарвиса из файла 600; секрет не попадает в сообщения."""
    path = Path(token_file).expanduser()
    try:
        st = path.stat()
    except OSError as exc:
        logger.warning("Токен управляющего API Джарвиса не настроен")
        raise JarvisError("token_not_configured", "Токен управляющего API Джарвиса не настроен") from exc
    if st.st_mode & 0o077:
        logger.warning("Файл токена управляющего API Джарвиса доступен группе или другим")
        raise JarvisError(
            "token_permissions",
            "Файл токена управляющего API Джарвиса должен иметь права 600",
        )
    try:
        token = path.read_text(encoding="utf-8").strip()
    except OSError as exc:
        logger.warning("Не удалось прочитать токен управляющего API Джарвиса")
        raise JarvisError("token_not_configured", "Токен управляющего API Джарвиса не настроен") from exc
    if not token:
        logger.warning("Файл токена управляющего API Джарвиса пуст")
        raise JarvisError("token_not_configured", "Токен управляющего API Джарвиса не настроен")
    return token


def _is_loopback_url(url: str) -> bool:
    try:
        parsed = urlparse(url)
    except ValueError:
        return False
    if parsed.scheme not in {"http", "https"}:
        return False
    host = (parsed.hostname or "").lower()
    return host in {"localhost", "::1"} or host.startswith("127.")


class JarvisClient:
    def __init__(
        self,
        base_url: str = DEFAULT_JARVIS_URL,
        token_file: Path | str = DEFAULT_JARVIS_TOKEN_FILE,
        *,
        http_client: httpx.Client | None = None,
        timeout: float = 10.0,
        voice_timeout: float = 100.0,
    ) -> None:
        self._base_url = base_url.rstrip("/")
        if not _is_loopback_url(self._base_url):
            raise JarvisError(
                "invalid_url",
                "Управляющий API Джарвиса должен быть на loopback-адресе",
            )
        self._token_file = Path(token_file).expanduser()
        self._http_client = http_client
        self._timeout = timeout
        self._voice_timeout = voice_timeout

    def _read_token(self) -> str:
        return read_jarvis_token(self._token_file)

    def _request(
        self,
        method: str,
        path: str,
        *,
        params: dict[str, Any] | None = None,
        json: dict[str, Any] | None = None,
    ) -> dict[str, Any]:
        token = self._read_token()
        headers = {"Accept": "application/json", "Authorization": f"Bearer {token}"}
        url = f"{self._base_url}{path}"
        try:
            if self._http_client is not None:
                response = self._http_client.request(
                    method, url, params=params, json=json, headers=headers, timeout=self._timeout
                )
            else:
                with httpx.Client(timeout=self._timeout, trust_env=False) as http:
                    response = http.request(method, url, params=params, json=json, headers=headers)
        except httpx.TimeoutException as exc:
            logger.warning(
                "Управляющий API Джарвиса не ответил вовремя: %s %s (%s)",
                method,
                path,
                type(exc).__name__,
            )
            raise JarvisError("timeout", "Джарвис не ответил вовремя") from exc
        except httpx.HTTPError as exc:
            logger.warning(
                "Управляющий API Джарвиса недоступен: %s %s (%s)",
                method,
                path,
                type(exc).__name__,
            )
            raise JarvisError("unavailable", "Сервис Джарвиса недоступен") from exc
        except Exception as exc:  # noqa: BLE001 - ошибка инициализации клиента/SSL не должна давать 500
            logger.warning(
                "Не удалось инициализировать запрос к API Джарвиса: %s %s (%s)",
                method,
                path,
                type(exc).__name__,
            )
            raise JarvisError("unavailable", "Сервис Джарвиса недоступен") from exc
        return self._parse_response(method, path, response)

    def _parse_response(self, method: str, path: str, response: httpx.Response) -> dict[str, Any]:
        data: Any = None
        if response.content:
            try:
                data = response.json()
            except ValueError:
                data = None
        if response.status_code >= 400:
            code = f"http_{response.status_code}"
            message = f"Управляющий API Джарвиса вернул ошибку {response.status_code}"
            if isinstance(data, dict) and isinstance(data.get("error"), dict):
                err = data["error"]
                code = str(err.get("code") or code)
                message = str(err.get("message") or message)
            logger.warning(
                "Ошибка управляющего API Джарвиса: %s %s -> %s (%s)",
                method,
                path,
                response.status_code,
                code,
            )
            raise JarvisError(code, message, status_code=response.status_code)
        if response.content and data is None:
            logger.warning("Некорректный ответ управляющего API Джарвиса: %s %s", method, path)
            raise JarvisError("bad_response", "Некорректный ответ управляющего API Джарвиса")
        if data is None:
            return {}
        if not isinstance(data, dict):
            raise JarvisError("bad_response", "Некорректный ответ управляющего API Джарвиса")
        return data

    def health(self) -> dict[str, Any]:
        return self._request("GET", "/api/v1/health")

    def status(self) -> dict[str, Any]:
        return self._request("GET", "/api/v1/status")

    def list_reminders(self) -> dict[str, Any]:
        return self._request("GET", "/api/v1/reminders")

    def create_reminder(self, fields: dict[str, Any]) -> dict[str, Any]:
        return self._request("POST", "/api/v1/reminders", json=fields)

    def update_reminder(self, reminder_id: str, fields: dict[str, Any]) -> dict[str, Any]:
        path = f"/api/v1/reminders/{quote(reminder_id, safe='')}"
        return self._request("PUT", path, json=fields)

    def delete_reminder(self, reminder_id: str) -> dict[str, Any]:
        path = f"/api/v1/reminders/{quote(reminder_id, safe='')}"
        return self._request("DELETE", path)

    def get_alarm(self) -> dict[str, Any]:
        return self._request("GET", "/api/v1/alarm")

    def set_alarm(self, enabled: bool) -> dict[str, Any]:
        return self._request("PUT", "/api/v1/alarm", json={"enabled": enabled})

    def test_alarm(self) -> dict[str, Any]:
        return self._request("POST", "/api/v1/alarm/test")

    def get_settings(self) -> dict[str, Any]:
        return self._request("GET", "/api/v1/settings")

    def set_opencode(self, enabled: bool) -> dict[str, Any]:
        return self._request("PUT", "/api/v1/settings/opencode", json={"enabled": enabled})

    def run_command(self, text: str, person: str) -> dict[str, Any]:
        return self._request("POST", "/api/v1/command", json={"text": text, "person": person})

    def voice(
        self,
        audio: bytes,
        user: str,
        synthesize: bool = False,
        *,
        filename: str = "command.wav",
    ) -> dict[str, Any]:
        token = self._read_token()
        headers = {"Accept": "application/json", "Authorization": f"Bearer {token}"}
        url = f"{self._base_url}/api/v1/voice"
        files = {"audio": (filename, audio, "audio/wav")}
        form = {"user": user, "synthesize": "true" if synthesize else "false"}
        try:
            if self._http_client is not None:
                response = self._http_client.post(
                    url, data=form, files=files, headers=headers, timeout=self._voice_timeout
                )
            else:
                with httpx.Client(timeout=self._voice_timeout, trust_env=False) as http:
                    response = http.post(url, data=form, files=files, headers=headers)
        except httpx.TimeoutException as exc:
            logger.warning(
                "Голосовой запрос к Джарвису не выполнен вовремя: POST /api/v1/voice (%s)",
                type(exc).__name__,
            )
            raise JarvisError("timeout", "Джарвис не ответил на голосовую команду вовремя") from exc
        except httpx.HTTPError as exc:
            logger.warning(
                "Управляющий API Джарвиса недоступен: POST /api/v1/voice (%s)",
                type(exc).__name__,
            )
            raise JarvisError("unavailable", "Сервис Джарвиса недоступен") from exc
        except Exception as exc:  # noqa: BLE001 - ошибка инициализации клиента/SSL не должна давать 500
            logger.warning(
                "Не удалось инициализировать голосовой запрос к API Джарвиса: %s",
                type(exc).__name__,
            )
            raise JarvisError("unavailable", "Сервис Джарвиса недоступен") from exc
        return self._parse_response("POST", "/api/v1/voice", response)

    def audit(self, limit: int = 50, kind: str = "all") -> dict[str, Any]:
        return self._request("GET", "/api/v1/audit", params={"limit": limit, "kind": kind})

    def list_social_posts(self) -> dict[str, Any]:
        return self._request("GET", "/api/v1/social/posts")

    def approve_social_post(self, post_id: str) -> dict[str, Any]:
        path = f"/api/v1/social/posts/{quote(post_id, safe='')}/approve"
        return self._request("POST", path)

    def edit_social_post(self, post_id: str, instruction: str) -> dict[str, Any]:
        path = f"/api/v1/social/posts/{quote(post_id, safe='')}/edit"
        return self._request("POST", path, json={"instruction": instruction})
