"""Клиент admin-контура leads-api: loopback и Bearer-токен из файла 600."""

from __future__ import annotations

import logging
from pathlib import Path
from typing import Any
from urllib.parse import quote, urlparse

import httpx

logger = logging.getLogger(__name__)

DEFAULT_LEADS_URL = "http://127.0.0.1:18084"
DEFAULT_LEADS_TOKEN_FILE = Path("~/.config/studio-leads/admin_token")
DEFAULT_LEADS_OWNER = "kate"


class LeadsError(Exception):
    """Ошибка admin-контура заявок; токен и персональные данные в сообщения не попадают."""

    def __init__(
        self,
        code: str,
        message: str,
        status_code: int | None = None,
        payload: dict[str, Any] | None = None,
    ) -> None:
        super().__init__(message)
        self.code = code
        self.message = message
        self.status_code = status_code
        self.payload = payload or {}


def read_leads_token(token_file: Path | str) -> str:
    path = Path(token_file).expanduser()
    try:
        st = path.stat()
    except OSError as exc:
        logger.warning("Токен admin-контура заявок не настроен")
        raise LeadsError("token_not_configured", "Токен admin-контура заявок не настроен") from exc
    if st.st_mode & 0o077:
        logger.warning("Файл токена admin-контура заявок доступен группе или другим")
        raise LeadsError(
            "token_permissions",
            "Файл токена admin-контура заявок должен иметь права 600",
        )
    try:
        token = path.read_text(encoding="utf-8").strip()
    except OSError as exc:
        logger.warning("Не удалось прочитать токен admin-контура заявок")
        raise LeadsError("token_not_configured", "Токен admin-контура заявок не настроен") from exc
    if not token:
        logger.warning("Файл токена admin-контура заявок пуст")
        raise LeadsError("token_not_configured", "Токен admin-контура заявок не настроен")
    return token


def is_loopback_url(url: str) -> bool:
    try:
        parsed = urlparse(url)
    except ValueError:
        return False
    if parsed.scheme not in {"http", "https"}:
        return False
    host = (parsed.hostname or "").lower()
    return host in {"localhost", "::1"} or host.startswith("127.")


class LeadsClient:
    def __init__(
        self,
        base_url: str = DEFAULT_LEADS_URL,
        token_file: Path | str = DEFAULT_LEADS_TOKEN_FILE,
        *,
        http_client: httpx.Client | None = None,
        timeout: float = 15.0,
    ) -> None:
        self._base_url = base_url.rstrip("/")
        if not is_loopback_url(self._base_url):
            raise LeadsError(
                "invalid_url",
                "Admin-контур заявок должен быть на loopback-адресе",
            )
        self._token_file = Path(token_file).expanduser()
        self._timeout = timeout
        self._owns_client = http_client is None
        self._http_client = http_client or httpx.Client(
            timeout=httpx.Timeout(timeout, connect=2.0),
            trust_env=False,
            limits=httpx.Limits(max_connections=4, max_keepalive_connections=2),
        )

    def close(self) -> None:
        if self._owns_client:
            self._http_client.close()

    def _request(
        self,
        method: str,
        path: str,
        *,
        params: dict[str, Any] | None = None,
        json: dict[str, Any] | None = None,
    ) -> dict[str, Any]:
        token = read_leads_token(self._token_file)
        headers = {"Accept": "application/json", "Authorization": f"Bearer {token}"}
        url = f"{self._base_url}{path}"
        try:
            response = self._http_client.request(
                method,
                url,
                params=params,
                json=json,
                headers=headers,
                timeout=self._timeout,
            )
        except httpx.TimeoutException as exc:
            logger.warning("Admin-контур заявок не ответил: %s (timeout)", method)
            raise LeadsError("timeout", "Сервис заявок не ответил вовремя") from exc
        except httpx.HTTPError as exc:
            logger.warning("Admin-контур заявок недоступен: %s (%s)", method, type(exc).__name__)
            raise LeadsError("unavailable", "Сервис заявок недоступен") from exc
        except Exception as exc:  # noqa: BLE001
            logger.warning("Запрос к admin-контуру заявок не выполнен: %s (%s)", method, type(exc).__name__)
            raise LeadsError("unavailable", "Сервис заявок недоступен") from exc
        return self._parse_response(method, response)

    def _parse_response(self, method: str, response: httpx.Response) -> dict[str, Any]:
        data: Any = None
        if response.content:
            try:
                data = response.json()
            except ValueError:
                data = None
        if response.status_code >= 400:
            code = f"http_{response.status_code}"
            message = f"Сервис заявок вернул ошибку {response.status_code}"
            payload: dict[str, Any] = {}
            if isinstance(data, dict):
                payload = data
                err = data.get("error")
                if isinstance(err, dict):
                    code = str(err.get("code") or code)
                    message = str(err.get("message") or message)
            logger.warning(
                "Ошибка admin-контура заявок: %s -> %s (%s)",
                method,
                response.status_code,
                code,
            )
            raise LeadsError(code, message, status_code=response.status_code, payload=payload)
        if response.content and data is None:
            logger.warning("Некорректный ответ admin-контура заявок: %s", method)
            raise LeadsError("bad_response", "Некорректный ответ сервиса заявок")
        if data is None:
            return {}
        if not isinstance(data, dict):
            raise LeadsError("bad_response", "Некорректный ответ сервиса заявок")
        return data

    def list_leads(self, params: dict[str, Any]) -> dict[str, Any]:
        return self._request("GET", "/api/v1/leads", params=params)

    def board(self, params: dict[str, Any]) -> dict[str, Any]:
        return self._request("GET", "/api/v1/leads/board", params=params)

    def get_lead(self, lead_id: str) -> dict[str, Any]:
        return self._request("GET", f"/api/v1/leads/{quote(lead_id, safe='')}")

    def update_lead(self, lead_id: str, payload: dict[str, Any]) -> dict[str, Any]:
        return self._request("PATCH", f"/api/v1/leads/{quote(lead_id, safe='')}", json=payload)

    def add_note(self, lead_id: str, payload: dict[str, Any]) -> dict[str, Any]:
        return self._request("POST", f"/api/v1/leads/{quote(lead_id, safe='')}/notes", json=payload)

    def update_note(self, lead_id: str, note_id: str, payload: dict[str, Any]) -> dict[str, Any]:
        return self._request(
            "PATCH",
            f"/api/v1/leads/{quote(lead_id, safe='')}/notes/{quote(note_id, safe='')}",
            json=payload,
        )

    def delete_note(self, lead_id: str, note_id: str, revision: int) -> dict[str, Any]:
        return self._request(
            "DELETE",
            f"/api/v1/leads/{quote(lead_id, safe='')}/notes/{quote(note_id, safe='')}",
            params={"revision": revision},
        )

    def delete_lead(self, lead_id: str) -> dict[str, Any]:
        return self._request("DELETE", f"/api/v1/leads/{quote(lead_id, safe='')}")

    def telegram_sync(self, lead_id: str) -> dict[str, Any]:
        return self._request("POST", f"/api/v1/leads/{quote(lead_id, safe='')}/telegram-sync")
