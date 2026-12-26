import base64
import binascii
import json
import logging
import re
from collections.abc import Callable
from pathlib import Path
from typing import Annotated, Any, Literal

from argon2 import PasswordHasher
from fastapi import Depends, FastAPI, Query, Request
from fastapi.exceptions import RequestValidationError
from fastapi.responses import FileResponse, JSONResponse, Response, StreamingResponse
from pydantic import BaseModel, Field
from starlette.exceptions import HTTPException as StarletteHTTPException

from . import __version__
from .auth import AuthService, SessionContext
from .config import Settings, settings_from_path
from .db import Database
from .opencode import RELAY_EVENT_TYPES, OpenCodeClient, OpenCodeError, build_opencode_client
from .throttle import LoginThrottle

logger = logging.getLogger(__name__)

COOKIE_SESSION = "whisperrig_session"
COOKIE_CSRF = "whisperrig_csrf"
CSRF_HEADER = "x-csrf-token"
SESSION_ID_RE = re.compile(r"^ses_[A-Za-z0-9_-]{1,120}$")
PERMISSION_ID_RE = re.compile(r"^[A-Za-z0-9_-]{1,160}$")
ATTACHMENT_MIME_TYPES = frozenset(
    {
        "image/png",
        "image/jpeg",
        "image/webp",
        "image/gif",
        "application/pdf",
        "text/plain",
        "text/markdown",
        "text/csv",
        "application/json",
    }
)
MAX_ATTACHMENTS = 5
MAX_ATTACHMENT_BYTES = 10 * 1024 * 1024
MAX_TOTAL_ATTACHMENT_BYTES = 20 * 1024 * 1024
# Предел base64-строки для файла MAX_ATTACHMENT_BYTES, чтобы не разбирать огромный JSON.
MAX_ATTACHMENT_DATA_CHARS = (MAX_ATTACHMENT_BYTES + 2) // 3 * 4


class ApiError(Exception):
    def __init__(
        self,
        status_code: int,
        code: str,
        message: str,
        headers: dict[str, str] | None = None,
    ) -> None:
        super().__init__(message)
        self.status_code = status_code
        self.code = code
        self.message = message
        self.headers = headers


class LoginRequest(BaseModel):
    username: str = Field(min_length=1, max_length=64)
    password: str = Field(min_length=1, max_length=1024)
    device_name: str | None = Field(default=None, max_length=80)
    client: Literal["web", "android"] = "web"


class OpenCodeModelRef(BaseModel):
    provider_id: str = Field(min_length=1, max_length=100)
    id: str = Field(min_length=1, max_length=200)


class OpenCodeSessionCreateRequest(BaseModel):
    project_id: str = Field(min_length=1, max_length=128)
    agent: str | None = Field(default=None, max_length=128)
    model: OpenCodeModelRef | None = None


class OpenCodeAttachment(BaseModel):
    name: str = Field(min_length=1, max_length=255)
    mime: str = Field(min_length=1, max_length=100)
    data: str = Field(min_length=1, max_length=MAX_ATTACHMENT_DATA_CHARS)


class OpenCodePromptRequest(BaseModel):
    text: str = Field(max_length=50000)
    attachments: list[OpenCodeAttachment] | None = Field(default=None, max_length=MAX_ATTACHMENTS)


class OpenCodeSettingsRequest(BaseModel):
    agent: str | None = Field(default=None, max_length=128)
    model: OpenCodeModelRef | None = None


class OpenCodePermissionReplyRequest(BaseModel):
    decision: Literal["allow", "reject"]


def _error_response(
    status_code: int, code: str, message: str, headers: dict[str, str] | None = None
) -> JSONResponse:
    return JSONResponse(
        status_code=status_code,
        content={"error": {"code": code, "message": message}},
        headers=headers,
    )


def _client_ip(request: Request) -> str:
    return request.client.host if request.client else "unknown"


def _default_opencode_factory(settings: Settings) -> Callable[[str], OpenCodeClient]:
    def factory(username: str) -> OpenCodeClient:
        instance = settings.opencode_instances.get(username)
        if instance is None:
            raise OpenCodeError("not_configured", "Экземпляр OpenCode для пользователя не настроен")
        return build_opencode_client(instance)

    return factory


def create_app(
    settings: Settings | None = None,
    *,
    password_hasher: PasswordHasher | None = None,
    opencode_factory: Callable[[str], OpenCodeClient] | None = None,
) -> FastAPI:
    settings = settings or settings_from_path()
    db = Database(settings.db_path)
    db.migrate()
    auth = AuthService(db, hasher=password_hasher)
    throttle = LoginThrottle(
        settings.login_max_attempts,
        settings.login_window_seconds,
        settings.login_lockout_seconds,
    )

    app = FastAPI(
        title="WhisperRig",
        version=__version__,
        docs_url="/api/docs",
        redoc_url=None,
        openapi_url="/api/openapi.json",
    )
    app.state.settings = settings
    app.state.db = db
    app.state.auth = auth
    app.state.throttle = throttle
    app.state.opencode_factory = opencode_factory or _default_opencode_factory(settings)

    def _set_web_cookies(response: Response, token: str, csrf_token: str) -> None:
        max_age = settings.session_max_age_seconds
        response.set_cookie(
            COOKIE_SESSION,
            token,
            max_age=max_age,
            path="/",
            httponly=True,
            secure=settings.cookie_secure,
            samesite="lax",
        )
        response.set_cookie(
            COOKIE_CSRF,
            csrf_token,
            max_age=max_age,
            path="/",
            httponly=False,
            secure=settings.cookie_secure,
            samesite="lax",
        )

    def _clear_web_cookies(response: Response) -> None:
        response.delete_cookie(
            COOKIE_SESSION,
            path="/",
            httponly=True,
            secure=settings.cookie_secure,
            samesite="lax",
        )
        response.delete_cookie(
            COOKIE_CSRF,
            path="/",
            httponly=False,
            secure=settings.cookie_secure,
            samesite="lax",
        )

    def get_auth(request: Request) -> SessionContext:
        authorization = request.headers.get("authorization")
        if authorization is not None:
            scheme, _, value = authorization.partition(" ")
            if scheme.lower() != "bearer" or not value.strip():
                raise ApiError(401, "unauthorized", "Требуется вход")
            token: str | None = value.strip()
            method = "bearer"
        else:
            token = request.cookies.get(COOKIE_SESSION)
            method = "cookie"
        if not token:
            raise ApiError(401, "unauthorized", "Требуется вход")
        ctx = auth.authenticate_token(token)
        if ctx is None:
            raise ApiError(401, "unauthorized", "Сессия недействительна или отозвана")
        ctx.auth_method = method
        return ctx

    AuthDep = Annotated[SessionContext, Depends(get_auth)]

    def require_csrf(request: Request, ctx: SessionContext) -> None:
        if ctx.auth_method != "cookie":
            return
        csrf_token = request.headers.get(CSRF_HEADER)
        if not csrf_token or not auth.verify_csrf(ctx.device["id"], csrf_token):
            raise ApiError(403, "csrf_failed", "Запрос отклонён проверкой CSRF")

    @app.exception_handler(ApiError)
    async def api_error_handler(_request: Request, exc: ApiError) -> JSONResponse:
        return _error_response(exc.status_code, exc.code, exc.message, exc.headers)

    @app.exception_handler(RequestValidationError)
    async def validation_error_handler(_request: Request, _exc: RequestValidationError) -> JSONResponse:
        return _error_response(422, "validation_error", "Некорректные параметры запроса")

    @app.exception_handler(StarletteHTTPException)
    async def http_error_handler(_request: Request, exc: StarletteHTTPException) -> JSONResponse:
        if exc.status_code == 404:
            return _error_response(404, "not_found", "Ресурс не найден")
        if exc.status_code == 405:
            return _error_response(405, "method_not_allowed", "Метод не поддерживается")
        return _error_response(exc.status_code, "http_error", "Ошибка запроса")

    @app.exception_handler(Exception)
    async def unhandled_error_handler(_request: Request, exc: Exception) -> JSONResponse:
        logger.exception("Необработанная ошибка: %s", type(exc).__name__)
        return _error_response(500, "internal_error", "Внутренняя ошибка сервера")

    @app.get("/api/v1/health")
    def health() -> dict[str, str]:
        try:
            db.check_health()
        except Exception as exc:
            raise ApiError(503, "database_unavailable", "База данных недоступна") from exc
        return {"status": "ok"}

    @app.post("/api/v1/auth/login")
    def login(payload: LoginRequest, request: Request) -> JSONResponse:
        username = payload.username.strip().lower()
        remote_addr = _client_ip(request)
        retry_after = throttle.retry_after(username)
        if retry_after:
            auth.log_audit(
                "login_blocked",
                username=username,
                remote_addr=remote_addr,
                details={"retry_after": retry_after},
            )
            raise ApiError(
                429,
                "rate_limited",
                f"Слишком много попыток входа. Повторите через {retry_after} с.",
                headers={"Retry-After": str(retry_after)},
            )
        user = auth.authenticate(username, payload.password)
        if user is None:
            throttle.record_failure(username)
            auth.log_audit("login_failed", username=username, remote_addr=remote_addr)
            raise ApiError(401, "invalid_credentials", "Неверный логин или пароль")
        throttle.record_success(username)

        kind = "android" if payload.client == "android" else "web"
        device_name = (payload.device_name or "").strip()[:80]
        if not device_name:
            device_name = "Android-устройство" if kind == "android" else "Веб-браузер"
        session = auth.create_device_session(user["id"], device_name, kind, with_csrf=kind == "web")
        auth.log_audit(
            "login_success",
            user_id=user["id"],
            username=user["username"],
            remote_addr=remote_addr,
            details={"device_id": session["device"]["id"], "kind": kind},
        )
        if kind == "android":
            return JSONResponse({"user": user, "device": session["device"], "token": session["token"]})
        response = JSONResponse(
            {
                "user": user,
                "device": session["device"],
                "csrf_token": session["csrf_token"],
            }
        )
        _set_web_cookies(response, session["token"], session["csrf_token"])
        return response

    @app.post("/api/v1/auth/logout", status_code=204)
    def logout(request: Request, ctx: AuthDep) -> Response:
        require_csrf(request, ctx)
        auth.revoke_device(ctx.user["id"], ctx.device["id"])
        auth.log_audit(
            "logout",
            user_id=ctx.user["id"],
            username=ctx.user["username"],
            remote_addr=_client_ip(request),
            details={"device_id": ctx.device["id"]},
        )
        response = Response(status_code=204)
        _clear_web_cookies(response)
        return response

    @app.get("/api/v1/me")
    def me(ctx: AuthDep) -> dict[str, Any]:
        return {"user": ctx.user, "device": ctx.device, "auth_method": ctx.auth_method}

    @app.get("/api/v1/devices")
    def list_devices(ctx: AuthDep) -> dict[str, Any]:
        devices = []
        for device in auth.list_devices(ctx.user["id"]):
            devices.append({**device, "current": device["id"] == ctx.device["id"]})
        return {"devices": devices}

    @app.delete("/api/v1/devices/{device_id}", status_code=204)
    def delete_device(device_id: int, request: Request, ctx: AuthDep) -> Response:
        require_csrf(request, ctx)
        if not auth.revoke_device(ctx.user["id"], device_id):
            raise ApiError(404, "device_not_found", "Устройство не найдено")
        auth.log_audit(
            "device_revoked",
            user_id=ctx.user["id"],
            username=ctx.user["username"],
            remote_addr=_client_ip(request),
            details={"device_id": device_id},
        )
        response = Response(status_code=204)
        if device_id == ctx.device["id"]:
            _clear_web_cookies(response)
        return response

    def _opencode_api_error(exc: OpenCodeError) -> ApiError:
        if exc.code == "not_found":
            return ApiError(404, "opencode_not_found", exc.message)
        if exc.code == "bad_request":
            return ApiError(400, "opencode_bad_request", exc.message)
        if exc.code == "auth_failed":
            return ApiError(502, "opencode_auth_failed", exc.message)
        if exc.code == "not_configured":
            return ApiError(503, "opencode_not_configured", exc.message)
        return ApiError(502, "opencode_unavailable", exc.message)

    def _opencode_client(ctx: SessionContext) -> OpenCodeClient:
        try:
            return app.state.opencode_factory(ctx.user["username"])
        except OpenCodeError as exc:
            raise _opencode_api_error(exc) from exc

    def _oc(call: Callable[[], Any]) -> Any:
        try:
            return call()
        except OpenCodeError as exc:
            raise _opencode_api_error(exc) from exc

    def _require_session_id(session_id: str) -> str:
        if not SESSION_ID_RE.fullmatch(session_id):
            raise ApiError(404, "opencode_not_found", "Сессия не найдена в OpenCode")
        return session_id

    def _model_from_payload(model: OpenCodeModelRef) -> dict[str, str]:
        provider_id = model.provider_id.strip()
        model_id = model.id.strip()
        if not provider_id or not model_id:
            raise ApiError(422, "validation_error", "Нужно указать модель и провайдера")
        return {"provider_id": provider_id, "id": model_id}

    def _prepare_attachments(items: list[OpenCodeAttachment]) -> list[dict[str, str]]:
        if len(items) > MAX_ATTACHMENTS:
            raise ApiError(422, "validation_error", f"Нельзя прикрепить больше {MAX_ATTACHMENTS} файлов")
        prepared: list[dict[str, str]] = []
        total = 0
        for item in items:
            name = Path(item.name.replace("\\", "/")).name.strip()[:200]
            if not name:
                raise ApiError(422, "validation_error", "У вложения нет имени файла")
            mime = item.mime.split(";", 1)[0].strip().lower()
            if mime not in ATTACHMENT_MIME_TYPES:
                raise ApiError(422, "validation_error", "Этот тип файла не поддерживается")
            try:
                decoded = base64.b64decode(item.data, validate=True)
            except (binascii.Error, ValueError) as exc:
                raise ApiError(422, "validation_error", "Файл повреждён или передан не в base64") from exc
            size = len(decoded)
            if size == 0:
                raise ApiError(422, "validation_error", f"Файл «{name}» пустой")
            if size > MAX_ATTACHMENT_BYTES:
                raise ApiError(422, "validation_error", f"Файл «{name}» больше 10 МБ")
            total += size
            if total > MAX_TOTAL_ATTACHMENT_BYTES:
                raise ApiError(422, "validation_error", "Суммарный размер вложений больше 20 МБ")
            prepared.append(
                {
                    "name": name,
                    "mime": mime,
                    "data": base64.b64encode(decoded).decode("ascii"),
                }
            )
        return prepared

    @app.get("/api/v1/opencode/projects")
    def opencode_projects(ctx: AuthDep) -> dict[str, Any]:
        client = _opencode_client(ctx)
        return {
            "username": ctx.user["username"],
            "port": client.port,
            "projects": _oc(client.list_projects),
        }

    @app.get("/api/v1/opencode/sessions")
    def opencode_sessions(
        ctx: AuthDep, project_id: Annotated[str | None, Query(max_length=128)] = None
    ) -> dict[str, Any]:
        client = _opencode_client(ctx)
        selected = (project_id or "").strip() or None
        return {"sessions": _oc(lambda: client.list_sessions(selected))}

    @app.post("/api/v1/opencode/sessions", status_code=201)
    def opencode_create_session(
        payload: OpenCodeSessionCreateRequest, request: Request, ctx: AuthDep
    ) -> dict[str, Any]:
        require_csrf(request, ctx)
        project_id = payload.project_id.strip()
        if not project_id:
            raise ApiError(422, "validation_error", "Не выбран проект")
        agent = payload.agent.strip() if payload.agent is not None else None
        if payload.agent is not None and not agent:
            raise ApiError(422, "validation_error", "Имя агента не может быть пустым")
        model = _model_from_payload(payload.model) if payload.model is not None else None
        client = _opencode_client(ctx)
        session = _oc(lambda: client.create_session(project_id, agent=agent or None, model=model))
        return {"session": session}

    @app.get("/api/v1/opencode/sessions/{session_id}/messages")
    def opencode_messages(session_id: str, ctx: AuthDep) -> dict[str, Any]:
        session_id = _require_session_id(session_id)
        client = _opencode_client(ctx)
        return {"messages": _oc(lambda: client.get_messages(session_id))}

    @app.post("/api/v1/opencode/sessions/{session_id}/prompt")
    def opencode_prompt(
        session_id: str,
        payload: OpenCodePromptRequest,
        request: Request,
        ctx: AuthDep,
    ) -> dict[str, Any]:
        require_csrf(request, ctx)
        session_id = _require_session_id(session_id)
        text = payload.text.strip()
        attachments = _prepare_attachments(payload.attachments or [])
        if not text and not attachments:
            raise ApiError(422, "validation_error", "Сообщение не может быть пустым")
        client = _opencode_client(ctx)
        _oc(lambda: client.send_prompt(session_id, text, attachments=attachments or None))
        return {"sent": True}

    @app.post("/api/v1/opencode/sessions/{session_id}/interrupt")
    def opencode_interrupt(session_id: str, request: Request, ctx: AuthDep) -> dict[str, Any]:
        require_csrf(request, ctx)
        session_id = _require_session_id(session_id)
        client = _opencode_client(ctx)
        return {"interrupted": _oc(lambda: client.interrupt_session(session_id))}

    @app.get("/api/v1/opencode/sessions/{session_id}/permissions")
    def opencode_permissions(session_id: str, ctx: AuthDep) -> dict[str, Any]:
        session_id = _require_session_id(session_id)
        client = _opencode_client(ctx)
        return {"permissions": _oc(lambda: client.list_permissions(session_id))}

    @app.post("/api/v1/opencode/sessions/{session_id}/permissions/{request_id}/reply")
    def opencode_permission_reply(
        session_id: str,
        request_id: str,
        payload: OpenCodePermissionReplyRequest,
        request: Request,
        ctx: AuthDep,
    ) -> dict[str, Any]:
        require_csrf(request, ctx)
        session_id = _require_session_id(session_id)
        if not PERMISSION_ID_RE.fullmatch(request_id):
            raise ApiError(404, "opencode_not_found", "Запрос разрешения не найден в OpenCode")
        decision = "once" if payload.decision == "allow" else "reject"
        client = _opencode_client(ctx)
        _oc(lambda: client.reply_permission(session_id, request_id, decision))
        return {"ok": True, "decision": payload.decision}

    @app.post("/api/v1/opencode/sessions/{session_id}/settings")
    def opencode_session_settings(
        session_id: str,
        payload: OpenCodeSettingsRequest,
        request: Request,
        ctx: AuthDep,
    ) -> dict[str, Any]:
        require_csrf(request, ctx)
        session_id = _require_session_id(session_id)
        agent = payload.agent.strip() if payload.agent is not None else None
        if payload.agent is not None and not agent:
            raise ApiError(422, "validation_error", "Имя агента не может быть пустым")
        model = _model_from_payload(payload.model) if payload.model is not None else None
        if agent is None and model is None:
            raise ApiError(422, "validation_error", "Нужно указать агента или модель")
        client = _opencode_client(ctx)
        if agent is not None:
            _oc(lambda: client.set_agent(session_id, agent))
        if model is not None:
            _oc(lambda: client.set_model(session_id, model))
        return {"ok": True, "agent": agent, "model": model}

    @app.get("/api/v1/opencode/agents")
    def opencode_agents(ctx: AuthDep) -> dict[str, Any]:
        client = _opencode_client(ctx)
        return {"agents": _oc(client.list_agents)}

    @app.get("/api/v1/opencode/models")
    def opencode_models(ctx: AuthDep) -> dict[str, Any]:
        client = _opencode_client(ctx)
        return {"models": _oc(client.list_models)}

    @app.get("/api/v1/opencode/events")
    def opencode_events(ctx: AuthDep) -> StreamingResponse:
        client = _opencode_client(ctx)

        def generate():
            try:
                for event in client.stream_events(RELAY_EVENT_TYPES):
                    if event.get("type") == "heartbeat":
                        yield ": heartbeat\n\n"
                        continue
                    data = json.dumps(event, ensure_ascii=False)
                    yield f"event: {event.get('type', 'message')}\ndata: {data}\n\n"
            except OpenCodeError as exc:
                payload = {"error": {"code": exc.code, "message": exc.message}}
                yield f"event: stream_error\ndata: {json.dumps(payload, ensure_ascii=False)}\n\n"

        headers = {"Cache-Control": "no-cache", "X-Accel-Buffering": "no"}
        return StreamingResponse(generate(), media_type="text/event-stream", headers=headers)

    @app.api_route(
        "/api/{rest:path}",
        methods=["GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS", "HEAD"],
        include_in_schema=False,
    )
    def api_not_found(rest: str) -> FileResponse:
        raise ApiError(404, "not_found", "Ресурс не найден")

    @app.get("/{full_path:path}", include_in_schema=False)
    def serve_web(full_path: str) -> FileResponse:
        if full_path == "api" or full_path.startswith("api/"):
            raise ApiError(404, "not_found", "Ресурс не найден")
        root = Path(settings.web_dir).resolve()
        index = root / "index.html"
        if not index.is_file():
            raise ApiError(503, "web_not_built", "Веб-интерфейс не собран")
        candidate = (root / full_path).resolve()
        if candidate.is_file() and root in candidate.parents:
            return FileResponse(candidate)
        return FileResponse(index)

    return app
