from __future__ import annotations

import contextlib
import json
import logging
from collections.abc import Collection, Iterator
from pathlib import Path
from typing import Any
from urllib.parse import quote

import httpx

from .config import OpenCodeInstance

logger = logging.getLogger(__name__)

RELAY_EVENT_TYPES = frozenset(
    {
        "session.created",
        "session.deleted",
        "session.renamed",
        "session.execution.started",
        "session.execution.succeeded",
        "session.execution.failed",
        "session.execution.interrupted",
        "session.text.started",
        "session.text.delta",
        "session.text.ended",
        "session.inbox.enqueued",
        "session.inbox.delivered",
        "permission.asked",
        "permission.replied",
    }
)


class OpenCodeError(Exception):
    """Ошибка обращения к экземпляру OpenCode без раскрытия пароля в тексте."""

    def __init__(self, code: str, message: str) -> None:
        super().__init__(message)
        self.code = code
        self.message = message


def _timestamp(value: Any) -> int | float | None:
    if isinstance(value, (int, float)) and not isinstance(value, bool):
        return value
    return None


def _session_busy(time_raw: Any) -> bool:
    if not isinstance(time_raw, dict):
        return False
    busy = _timestamp(time_raw.get("busy"))
    if busy is None:
        return False
    idle = _timestamp(time_raw.get("idle"))
    return idle is None or busy > idle


def _normalize_session(raw: dict[str, Any]) -> dict[str, Any]:
    time_raw = raw.get("time") if isinstance(raw.get("time"), dict) else {}
    model_raw = raw.get("model")
    model = None
    if isinstance(model_raw, dict) and model_raw.get("id") and model_raw.get("providerID"):
        model = {"id": str(model_raw["id"]), "provider_id": str(model_raw["providerID"])}
    return {
        "id": str(raw.get("id") or ""),
        "project_id": str(raw.get("projectID") or ""),
        "title": str(raw.get("title") or ""),
        "agent": str(raw.get("agent") or "") or None,
        "model": model,
        "created": _timestamp(time_raw.get("created")),
        "updated": _timestamp(time_raw.get("updated") or time_raw.get("created")),
        "busy": _session_busy(time_raw),
        "outcome": str(raw["outcome"]) if raw.get("outcome") else None,
    }


def _attachment_size(data_b64: str) -> int:
    padding = 2 if data_b64.endswith("==") else 1 if data_b64.endswith("=") else 0
    return max(0, len(data_b64) * 3 // 4 - padding)


def _normalize_attachments(raw_files: Any) -> list[dict[str, Any]]:
    attachments: list[dict[str, Any]] = []
    if not isinstance(raw_files, list):
        return attachments
    for item in raw_files:
        if not isinstance(item, dict):
            continue
        data = item.get("data")
        if not isinstance(data, str) or not data:
            continue
        attachments.append(
            {
                "name": str(item.get("name") or "файл"),
                "mime": str(item.get("mime") or "application/octet-stream"),
                "size": _attachment_size(data),
            }
        )
    return attachments


def _normalize_permission(raw: Any) -> dict[str, Any] | None:
    if not isinstance(raw, dict) or not raw.get("id"):
        return None
    resources = raw.get("resources")
    return {
        "id": str(raw["id"]),
        "session_id": str(raw.get("sessionID") or ""),
        "action": str(raw.get("action") or ""),
        "resources": [str(item) for item in resources if isinstance(item, str)]
        if isinstance(resources, list)
        else [],
        "message": str(raw["message"]) if raw.get("message") else None,
    }


def _normalize_message(raw: Any) -> dict[str, Any] | None:
    if not isinstance(raw, dict):
        return None
    message_type = raw.get("type")
    message_id = str(raw.get("id") or "")
    time_raw = raw.get("time") if isinstance(raw.get("time"), dict) else {}
    created = _timestamp(time_raw.get("created"))
    if message_type == "user":
        return {
            "id": message_id,
            "role": "user",
            "text": str(raw.get("text") or ""),
            "created": created,
            "attachments": _normalize_attachments(raw.get("files")),
        }
    if message_type == "assistant":
        texts: list[str] = []
        tools: list[str] = []
        for part in raw.get("content") or []:
            if not isinstance(part, dict):
                continue
            if part.get("type") == "text":
                text = str(part.get("text") or "")
                if text:
                    texts.append(text)
            elif part.get("type") == "tool" and part.get("name"):
                tools.append(str(part["name"]))
        model_raw = raw.get("model") if isinstance(raw.get("model"), dict) else {}
        return {
            "id": message_id,
            "role": "assistant",
            "text": "\n\n".join(texts),
            "created": created,
            "agent": str(raw.get("agent") or "") or None,
            "model": str(model_raw.get("id") or "") or None,
            "finish": str(raw["finish"]) if raw.get("finish") else None,
            "tools": tools,
        }
    if message_type == "idle":
        error_raw = raw.get("error")
        error_message = (
            str(error_raw.get("message") or "")
            if isinstance(error_raw, dict) and error_raw.get("message")
            else None
        )
        return {
            "id": message_id,
            "role": "idle",
            "outcome": str(raw.get("outcome") or ""),
            "created": created,
            "error": error_message,
        }
    return None


def _chunks(response: httpx.Response) -> Iterator[bytes]:
    if response.headers.get("content-encoding", "identity").lower() != "identity":
        raise OpenCodeError("bad_response", "Неожиданное сжатие ответа OpenCode")
    yield from response.iter_bytes()


def _event_lines(response: httpx.Response) -> Iterator[str]:
    tail = bytearray()
    size = 0
    for chunk in _chunks(response):
        start = 0
        while start < len(chunk):
            end = chunk.find(b"\n", start)
            part = chunk[start:] if end < 0 else chunk[start:end]
            size += len(part) + 1
            if size > 2 * 1024 * 1024:
                raise OpenCodeError("bad_response", "Слишком большое событие OpenCode")
            tail.extend(part)
            if end < 0:
                break
            line = tail.decode("utf-8", errors="replace").removesuffix("\r")
            tail.clear()
            if not line:
                size = 0
            yield line
            start = end + 1


class OpenCodeClient:
    def __init__(
        self,
        base_url: str,
        username: str,
        password: str,
        *,
        port: int | None = None,
        http_client: httpx.Client | None = None,
        timeout: float = 10.0,
    ) -> None:
        self._base_url = base_url.rstrip("/")
        self._username = username
        self._password = password
        self._http_client = http_client
        self._timeout = timeout
        self.port = port

    def _auth(self) -> httpx.BasicAuth:
        return httpx.BasicAuth(self._username, self._password)

    def _raise_for_status(self, status: int, method: str, path: str) -> None:
        if status in (401, 403):
            logger.warning("OpenCode отклонил авторизацию: %s %s", method, path)
            raise OpenCodeError("auth_failed", "OpenCode отклонил авторизацию экземпляра")
        if status == 404:
            raise OpenCodeError("not_found", "Сессия или проект не найдены в OpenCode")
        if status in (400, 422):
            raise OpenCodeError("bad_request", "OpenCode отклонил запрос")
        if status >= 500:
            logger.warning("Ошибка OpenCode: %s %s -> %s", method, path, status)
            raise OpenCodeError("unavailable", "Экземпляр OpenCode временно недоступен")
        logger.warning("Ошибка OpenCode: %s %s -> %s", method, path, status)
        raise OpenCodeError("upstream_error", f"OpenCode вернул ошибку {status}")

    def _request(
        self,
        method: str,
        path: str,
        *,
        params: dict[str, Any] | None = None,
        json: dict[str, Any] | None = None,
    ) -> Any:
        url = f"{self._base_url}{path}"
        headers = {"Accept": "application/json"}
        try:
            with contextlib.ExitStack() as stack:
                http = self._http_client or stack.enter_context(httpx.Client(timeout=self._timeout))
                headers["Accept-Encoding"] = "identity"
                with http.stream(
                    method,
                    url,
                    params=params,
                    json=json,
                    headers=headers,
                    auth=self._auth(),
                    timeout=self._timeout,
                ) as response:
                    if response.status_code >= 400:
                        self._raise_for_status(response.status_code, method, path)
                    body = bytearray()
                    for chunk in _chunks(response):
                        if len(body) + len(chunk) > 32 * 1024 * 1024:
                            raise OpenCodeError("bad_response", "Слишком большой ответ OpenCode")
                        body.extend(chunk)
        except httpx.HTTPError as exc:
            logger.warning("OpenCode недоступен: %s %s (%s)", method, path, type(exc).__name__)
            raise OpenCodeError("unavailable", "Экземпляр OpenCode недоступен") from exc

        if not body:
            return None
        try:
            return httpx.Response(200, content=bytes(body)).json()
        except ValueError as exc:
            logger.warning("Некорректный ответ OpenCode: %s %s", method, path)
            raise OpenCodeError("bad_response", "Некорректный ответ OpenCode") from exc

    def list_projects(self) -> list[dict[str, Any]]:
        data = self._request("GET", "/api/project")
        if not isinstance(data, list):
            raise OpenCodeError("bad_response", "Некорректный ответ OpenCode")
        projects: list[dict[str, Any]] = []
        for raw in data:
            if not isinstance(raw, dict) or not raw.get("id"):
                continue
            canonical = str(raw.get("canonical") or "")
            name = str(raw.get("name") or "").strip() or Path(canonical).name or canonical
            projects.append({"id": str(raw["id"]), "name": name, "canonical": canonical})
        return projects

    def list_sessions(self, project_id: str | None = None, *, limit: int = 50) -> list[dict[str, Any]]:
        params: dict[str, Any] = {"limit": str(limit), "order": "desc"}
        if project_id:
            params["project"] = project_id
        data = self._request("GET", "/api/session", params=params)
        items = data.get("data") if isinstance(data, dict) else None
        if not isinstance(items, list):
            raise OpenCodeError("bad_response", "Некорректный ответ OpenCode")
        return [_normalize_session(item) for item in items if isinstance(item, dict)]

    def get_session(self, session_id: str) -> dict[str, Any]:
        path = f"/api/session/{quote(session_id, safe='')}"
        data = self._request("GET", path)
        session = data.get("data") if isinstance(data, dict) else None
        if not isinstance(session, dict) or not session.get("id"):
            raise OpenCodeError("bad_response", "Некорректный ответ OpenCode")
        return _normalize_session(session)

    def get_messages(self, session_id: str, *, limit: int = 100) -> list[dict[str, Any]]:
        path = f"/api/session/{quote(session_id, safe='')}/message"
        data = self._request("GET", path, params={"order": "desc", "limit": str(limit)})
        items = data.get("data") if isinstance(data, dict) else None
        if not isinstance(items, list):
            raise OpenCodeError("bad_response", "Некорректный ответ OpenCode")
        messages: list[dict[str, Any]] = []
        # API отдаёт новые сообщения первыми, а чату нужен хронологический порядок.
        for raw in reversed(items):
            message = _normalize_message(raw)
            if message is not None:
                messages.append(message)
        return messages

    def create_session(
        self,
        project_id: str,
        *,
        agent: str | None = None,
        model: dict[str, str] | None = None,
    ) -> dict[str, Any]:
        project = next((item for item in self.list_projects() if item["id"] == project_id), None)
        if project is None:
            raise OpenCodeError("not_found", "Проект не найден в экземпляре OpenCode")
        payload: dict[str, Any] = {"location": {"directory": project["canonical"]}}
        if agent:
            payload["agent"] = agent
        if model:
            payload["model"] = {"providerID": model["provider_id"], "id": model["id"]}
        data = self._request("POST", "/api/session", json=payload)
        session = data.get("data") if isinstance(data, dict) else None
        if not isinstance(session, dict) or not session.get("id"):
            raise OpenCodeError("bad_response", "Некорректный ответ OpenCode")
        return _normalize_session(session)

    def send_prompt(
        self, session_id: str, text: str, attachments: list[dict[str, str]] | None = None
    ) -> None:
        path = f"/api/session/{quote(session_id, safe='')}/prompt"
        payload: dict[str, Any] = {"text": text}
        if attachments:
            # API 2.6.7 принимает вложения как data: URL до 20 МБ на файл.
            payload["files"] = [
                {
                    "uri": f"data:{item['mime']};base64,{item['data']}",
                    "name": item["name"],
                }
                for item in attachments
            ]
        self._request("POST", path, json=payload)

    def list_permissions(self, session_id: str) -> list[dict[str, Any]]:
        path = f"/api/session/{quote(session_id, safe='')}/permission"
        data = self._request("GET", path)
        items = data.get("data") if isinstance(data, dict) else None
        if not isinstance(items, list):
            raise OpenCodeError("bad_response", "Некорректный ответ OpenCode")
        permissions: list[dict[str, Any]] = []
        for raw in items:
            permission = _normalize_permission(raw)
            if permission is not None:
                permissions.append(permission)
        return permissions

    def reply_permission(self, session_id: str, request_id: str, decision: str) -> None:
        path = f"/api/session/{quote(session_id, safe='')}/permission/{quote(request_id, safe='')}/reply"
        try:
            self._request("POST", path, json={"decision": decision})
        except OpenCodeError as exc:
            if exc.code == "not_found":
                raise OpenCodeError("not_found", "Запрос разрешения не найден или уже обработан") from exc
            raise

    def interrupt_session(self, session_id: str) -> bool:
        path = f"/api/session/{quote(session_id, safe='')}/interrupt"
        data = self._request("POST", path)
        return bool(data.get("interrupted")) if isinstance(data, dict) else False

    def set_agent(self, session_id: str, agent: str) -> None:
        path = f"/api/session/{quote(session_id, safe='')}/agent"
        self._request("POST", path, json={"agent": agent})

    def set_model(self, session_id: str, model: dict[str, str]) -> None:
        path = f"/api/session/{quote(session_id, safe='')}/model"
        self._request("POST", path, json={"model": {"providerID": model["provider_id"], "id": model["id"]}})

    def list_agents(self) -> list[dict[str, Any]]:
        data = self._request("GET", "/api/agent")
        items = data.get("data") if isinstance(data, dict) else None
        if not isinstance(items, list):
            raise OpenCodeError("bad_response", "Некорректный ответ OpenCode")
        agents: list[dict[str, Any]] = []
        for raw in items:
            if not isinstance(raw, dict) or not raw.get("id"):
                continue
            agent_id = str(raw["id"])
            agents.append(
                {
                    "id": agent_id,
                    "name": str(raw.get("name") or agent_id),
                    "mode": str(raw.get("mode") or ""),
                    "description": str(raw.get("description") or ""),
                }
            )
        return agents

    def list_models(self) -> list[dict[str, Any]]:
        data = self._request("GET", "/api/model")
        items = data.get("data") if isinstance(data, dict) else None
        if not isinstance(items, list):
            raise OpenCodeError("bad_response", "Некорректный ответ OpenCode")
        models: list[dict[str, Any]] = []
        seen: set[tuple[str, str]] = set()
        for raw in items:
            if not isinstance(raw, dict):
                continue
            if raw.get("enabled") is False:
                continue
            if raw.get("type") not in (None, "chat"):
                continue
            model_id = str(raw.get("id") or "")
            provider_id = str(raw.get("providerID") or "")
            if not model_id or not provider_id or (provider_id, model_id) in seen:
                continue
            seen.add((provider_id, model_id))
            models.append(
                {
                    "id": model_id,
                    "provider_id": provider_id,
                    "name": str(raw.get("name") or model_id),
                }
            )
        return models

    def stream_events(self, types: Collection[str] | None = None) -> Iterator[dict[str, Any]]:
        allowed = set(types) if types is not None else None

        def iterator() -> Iterator[dict[str, Any]]:
            headers = {"Accept": "text/event-stream", "Accept-Encoding": "identity"}
            timeout = httpx.Timeout(connect=self._timeout, read=45.0, write=self._timeout, pool=self._timeout)
            with contextlib.ExitStack() as stack:
                try:
                    if self._http_client is not None:
                        http = self._http_client
                    else:
                        http = stack.enter_context(httpx.Client(timeout=timeout))
                    response = stack.enter_context(
                        http.stream(
                            "GET",
                            f"{self._base_url}/api/event",
                            headers=headers,
                            auth=self._auth(),
                            timeout=timeout,
                        )
                    )
                    if response.status_code >= 400:
                        self._raise_for_status(response.status_code, "GET", "/api/event")
                    data_lines: list[str] = []
                    for line in _event_lines(response):
                        if line.startswith(":"):
                            yield {"type": "heartbeat"}
                            continue
                        if line == "":
                            if not data_lines:
                                continue
                            payload = "\n".join(data_lines)
                            data_lines.clear()
                            try:
                                event = json.loads(payload)
                            except ValueError:
                                continue
                            if not isinstance(event, dict) or not isinstance(event.get("type"), str):
                                continue
                            if allowed is None or event["type"] in allowed:
                                yield event
                            continue
                        if line.startswith("data:"):
                            data_lines.append(line[5:].lstrip())
                except httpx.HTTPError as exc:
                    logger.warning("Поток OpenCode оборван: GET /api/event (%s)", type(exc).__name__)
                    raise OpenCodeError("unavailable", "Экземпляр OpenCode недоступен") from exc

        return iterator()


def build_opencode_client(
    instance: OpenCodeInstance, *, http_client: httpx.Client | None = None
) -> OpenCodeClient:
    try:
        raw = json.loads(instance.service_file.read_text(encoding="utf-8"))
    except (OSError, ValueError) as exc:
        logger.warning("Не удалось прочитать service.json OpenCode: %s", type(exc).__name__)
        raise OpenCodeError("not_configured", "Экземпляр OpenCode для пользователя не настроен") from exc
    password = raw.get("password") if isinstance(raw, dict) else None
    if not isinstance(password, str) or not password:
        raise OpenCodeError("not_configured", "Экземпляр OpenCode для пользователя не настроен")
    port = instance.port
    raw_port = raw.get("port") if isinstance(raw, dict) else None
    if isinstance(raw_port, int) and not isinstance(raw_port, bool) and 0 < raw_port < 65536:
        port = raw_port
    return OpenCodeClient(
        f"http://127.0.0.1:{port}", "opencode", password, port=port, http_client=http_client
    )
