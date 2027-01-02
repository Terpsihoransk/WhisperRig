import asyncio
import base64
import binascii
import contextlib
import hmac
import json
import logging
import re
import threading
import time
from collections.abc import Callable
from concurrent.futures import ThreadPoolExecutor
from contextlib import asynccontextmanager
from datetime import datetime
from pathlib import Path
from typing import Annotated, Any, Literal

from argon2 import PasswordHasher
from fastapi import Depends, FastAPI, Query, Request, WebSocket, WebSocketDisconnect
from fastapi.exceptions import RequestValidationError
from fastapi.responses import FileResponse, JSONResponse, Response, StreamingResponse
from pydantic import BaseModel, ConfigDict, Field
from starlette.concurrency import run_in_threadpool
from starlette.exceptions import HTTPException as StarletteHTTPException

from . import __version__
from .actions import ActionError, ActionRegistry
from .agents import (
    ENVIRONMENT_TITLES,
    AgentCatalog,
    AgentCatalogError,
    AgentCatalogSources,
    AgentEnvironment,
)
from .auth import AuthService, SessionContext
from .calls import CallError, CallService
from .config import Settings, settings_from_path
from .control import ServiceControl
from .dashboard import DashboardService
from .db import Database
from .dispatcher import DispatcherActivityError, DispatcherService
from .docker import DockerControl
from .inspector import InspectorSources, SystemInspector
from .jarvis import MAX_AUDIT_LIMIT, JarvisClient, JarvisError, read_jarvis_token
from .leads import LeadsClient, LeadsError
from .notifications import (
    DeviceConnection,
    DeviceHub,
    NotificationError,
    NotificationService,
    notification_message,
)
from .opencode import RELAY_EVENT_TYPES, OpenCodeClient, OpenCodeError, build_opencode_client
from .pc import PCService
from .projects import DEFAULT_FLOWER_LIMIT, MAX_FLOWER_LIMIT, MAX_PERIOD_DAYS, ProjectError, ProjectService
from .session_watch import SessionWatcher
from .throttle import LoginThrottle
from .voice import MAX_VOICE_BODY, VoiceError, VoiceProxy
from .youtrack import YouTrackClient, YouTrackError, build_youtrack_client

logger = logging.getLogger(__name__)
# httpx пишет URL запросов на INFO, включая поисковые строки лидов; оставляем только предупреждения.
logging.getLogger("httpx").setLevel(logging.WARNING)
logging.getLogger("httpcore").setLevel(logging.WARNING)

COOKIE_SESSION = "whisperrig_session"
COOKIE_CSRF = "whisperrig_csrf"
CSRF_HEADER = "x-csrf-token"
SESSION_ID_RE = re.compile(r"^ses_[A-Za-z0-9_-]{1,120}$")
JARVIS_REMINDER_ID_RE = re.compile(r"^[A-Za-z0-9_.:-]{1,64}$")
JARVIS_SOCIAL_ID_RE = re.compile(r"^[A-Za-z0-9_.:-]{1,80}$")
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
MAX_CALL_AUDIO_BYTES = 5 * 1024 * 1024
MAX_CALL_AUDIO_CHARS = (MAX_CALL_AUDIO_BYTES + 2) // 3 * 4


class ApiError(Exception):
    def __init__(
        self,
        status_code: int,
        code: str,
        message: str,
        headers: dict[str, str] | None = None,
        extra: dict[str, Any] | None = None,
    ) -> None:
        super().__init__(message)
        self.status_code = status_code
        self.code = code
        self.message = message
        self.headers = headers
        self.extra = extra or {}


class LoginRequest(BaseModel):
    username: str = Field(min_length=1, max_length=64)
    password: str = Field(min_length=1, max_length=1024)
    device_name: str | None = Field(default=None, max_length=80)
    client: Literal["web", "android"] = "web"


class ActionRequestBody(BaseModel):
    action: str = Field(min_length=1, max_length=64)
    unit: str | None = Field(default=None, max_length=64)
    container: str | None = Field(default=None, max_length=128)


class ActionConfirmBody(BaseModel):
    confirmation_id: str = Field(min_length=1, max_length=128)
    word: str | None = Field(default=None, max_length=64)


class DispatcherProjectActivityBody(BaseModel):
    project: str = Field(min_length=1, max_length=100)
    enabled: bool


class QuietHoursBody(BaseModel):
    enabled: bool
    start: str = Field(max_length=16)
    end: str = Field(max_length=16)


class NotificationSettingsBody(BaseModel):
    scope: Literal["user", "device"] = "user"
    categories: dict[str, bool] | None = None
    quiet_hours: QuietHoursBody | None = None


class InternalCallBody(BaseModel):
    model_config = ConfigDict(populate_by_name=True)

    from_user: Literal["kate", "stepan"] = Field(alias="from")
    to_user: Literal["kate", "stepan"] = Field(alias="to")
    phrase: str = Field(min_length=1, max_length=500)
    audio_wav_base64: str | None = Field(default=None, max_length=MAX_CALL_AUDIO_CHARS)


class CallAckBody(BaseModel):
    action: Literal["accept", "decline"]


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


class JarvisToggleRequest(BaseModel):
    enabled: bool


class JarvisCommandRequest(BaseModel):
    text: str = Field(min_length=1, max_length=2000)
    person: Literal["Катя", "Стёпа"] | None = None


class JarvisSocialEditRequest(BaseModel):
    instruction: str = Field(min_length=1, max_length=1000)


class JarvisReminderCreateRequest(BaseModel):
    id: str | None = Field(default=None, min_length=1, max_length=64, pattern=r"^[A-Za-z0-9_.:-]+$")
    kind: Literal["timer", "reminder"] = "reminder"
    due: float = Field(gt=0)
    text: str | None = Field(default=None, max_length=500)
    person: str | None = Field(default=None, max_length=64)
    label: str | None = Field(default=None, max_length=120)
    repeat_sec: int = Field(default=0, ge=0)
    repeat_label: str | None = Field(default=None, max_length=120)


class JarvisReminderUpdateRequest(BaseModel):
    kind: Literal["timer", "reminder"] | None = None
    due: float | None = Field(default=None, gt=0)
    text: str | None = Field(default=None, max_length=500)
    person: str | None = Field(default=None, max_length=64)
    label: str | None = Field(default=None, max_length=120)
    repeat_sec: int | None = Field(default=None, ge=0)
    repeat_label: str | None = Field(default=None, max_length=120)


class YouTrackIssueUpdateRequest(BaseModel):
    summary: str | None = Field(default=None, min_length=1, max_length=255)
    description: str | None = Field(default=None, max_length=50000)
    state: str | None = Field(default=None, min_length=1, max_length=100)
    assignee_id: str | None = Field(default=None, max_length=64)


class YouTrackCommentRequest(BaseModel):
    text: str = Field(min_length=1, max_length=10000)


class YouTrackTagRequest(BaseModel):
    tag_id: str = Field(min_length=1, max_length=64)


class YouTrackIssueCreateRequest(BaseModel):
    project_id: str = Field(min_length=1, max_length=64)
    summary: str = Field(min_length=1, max_length=255)
    description: str = Field(default="", max_length=50000)
    state: str | None = Field(default=None, min_length=1, max_length=100)
    assignee_id: str | None = Field(default=None, max_length=64)


class LeadUpdateRequest(BaseModel):
    revision: int = Field(ge=1)
    name: str | None = Field(default=None, min_length=1, max_length=100)
    messenger: Literal["telegram", "max", "vk", "whatsapp"] | None = None
    contact: str | None = Field(default=None, min_length=1, max_length=150)
    business_area: str | None = Field(default=None, min_length=1, max_length=150)
    request_text: str | None = Field(default=None, min_length=1, max_length=2000)
    status: Literal["new", "contacted", "in_progress", "support", "done", "closed"] | None = None


class LeadNoteCreateRequest(BaseModel):
    text: str = Field(min_length=1, max_length=2000)


class LeadNoteUpdateRequest(BaseModel):
    revision: int = Field(ge=1)
    text: str = Field(min_length=1, max_length=2000)


def _error_response(
    status_code: int,
    code: str,
    message: str,
    headers: dict[str, str] | None = None,
    extra: dict[str, Any] | None = None,
) -> JSONResponse:
    content: dict[str, Any] = {"error": {"code": code, "message": message}}
    if extra:
        content.update(extra)
    return JSONResponse(status_code=status_code, content=content, headers=headers)


def _client_ip(request: Request) -> str:
    return request.client.host if request.client else "unknown"


def _default_opencode_factory(settings: Settings) -> Callable[[str], OpenCodeClient]:
    def factory(username: str) -> OpenCodeClient:
        instance = settings.opencode_instances.get(username)
        if instance is None:
            raise OpenCodeError("not_configured", "Экземпляр OpenCode для пользователя не настроен")
        return build_opencode_client(instance)

    return factory


def _default_youtrack_factory(settings: Settings) -> Callable[[str], YouTrackClient]:
    def factory(username: str) -> YouTrackClient:
        token_path = settings.youtrack_tokens.get(username)
        if token_path is None:
            raise YouTrackError("not_configured", "Токен YouTrack для пользователя не настроен")
        return build_youtrack_client(settings.youtrack_url, token_path)

    return factory


def _ws_token(websocket: WebSocket) -> str | None:
    authorization = websocket.headers.get("authorization")
    if authorization is not None:
        scheme, _, value = authorization.partition(" ")
        if scheme.lower() != "bearer" or not value.strip():
            return None
        return value.strip()
    cookie = websocket.cookies.get(COOKIE_SESSION)
    if cookie:
        scheme = (
            "https" if websocket.url.scheme == "wss" or websocket.app.state.settings.cookie_secure else "http"
        )
        if websocket.headers.getlist("origin") != [f"{scheme}://{websocket.headers.get('host')}"]:
            return None
        return cookie
    return None


def create_app(
    settings: Settings | None = None,
    *,
    password_hasher: PasswordHasher | None = None,
    dashboard: DashboardService | None = None,
    control: Any | None = None,
    docker: Any | None = None,
    pc: Any | None = None,
    dispatcher: Any | None = None,
    action_clock: Callable[[], float] | None = None,
    notification_clock: Callable[[], datetime] | None = None,
    opencode_factory: Callable[[str], OpenCodeClient] | None = None,
    projects: Any | None = None,
    jarvis: Any | None = None,
    youtrack_factory: Callable[[str], YouTrackClient] | None = None,
    agent_catalog: Any | None = None,
    leads: Any | None = None,
) -> FastAPI:
    settings = settings or settings_from_path()
    db = Database(settings.db_path)
    db.migrate()
    auth = AuthService(db, hasher=password_hasher, max_age=settings.session_max_age_seconds)
    throttle = LoginThrottle(
        settings.login_max_attempts,
        settings.login_window_seconds,
        settings.login_lockout_seconds,
    )

    addresses = LoginThrottle(
        settings.login_max_attempts * 5, settings.login_window_seconds, settings.login_lockout_seconds
    )
    hashing = threading.BoundedSemaphore(3)
    streams = ThreadPoolExecutor(max_workers=8, thread_name_prefix="oc-events")
    stream_slots = threading.BoundedSemaphore(8)

    async def _notification_monitor() -> None:
        interval = settings.notifications_interval_seconds
        while True:
            await asyncio.sleep(interval)
            try:
                snapshot = await run_in_threadpool(app.state.dashboard.snapshot)
                await run_in_threadpool(app.state.notifications.evaluate_snapshot, snapshot)
            except asyncio.CancelledError:
                raise
            except Exception:
                logger.exception("Ошибка наблюдателя уведомлений")

    @asynccontextmanager
    async def lifespan(_app: FastAPI):
        monitor_task: asyncio.Task[None] | None = None
        if settings.notifications_interval_seconds > 0:
            monitor_task = asyncio.create_task(_notification_monitor())
        app.state.watcher.resume_existing()
        try:
            yield
        finally:
            streams.shutdown(wait=False, cancel_futures=True)
            app.state.watcher.stop()
            if monitor_task is not None:
                monitor_task.cancel()
                with contextlib.suppress(asyncio.CancelledError):
                    await monitor_task
            leads_client = getattr(app.state, "leads", None)
            close_leads = getattr(leads_client, "close", None)
            if callable(close_leads):
                close_leads()

    app = FastAPI(
        title="WhisperRig",
        version=__version__,
        docs_url="/api/docs",
        redoc_url=None,
        openapi_url="/api/openapi.json",
        lifespan=lifespan,
    )
    app.state.settings = settings
    app.state.db = db
    app.state.auth = auth
    app.state.throttle = throttle
    app.state.dashboard = dashboard or DashboardService(
        SystemInspector(InspectorSources(opencode_usage_accounts=tuple(settings.opencode_usage_accounts))),
        ttl_seconds=settings.dashboard_interval_seconds,
    )
    app.state.control = control or ServiceControl()
    app.state.docker = docker or DockerControl()
    app.state.pc = pc or PCService(settings.pc_ssh_host, timeout=settings.pc_timeout_seconds)
    app.state.dispatcher = dispatcher or DispatcherService()
    app.state.projects = projects or ProjectService(app.state.dispatcher.sources)
    app.state.hub = DeviceHub()
    app.state.notifications = NotificationService(db, clock=notification_clock)
    app.state.notifications.set_wake(app.state.hub.wake_device)

    def _call_audit(event: str, username: str | None, details: dict[str, Any]) -> None:
        auth.log_audit(event, username=username, details=details)

    app.state.calls = CallService(
        db,
        app.state.notifications,
        app.state.hub,
        ttl_seconds=settings.call_ttl_seconds,
        clock=notification_clock,
        audit=_call_audit,
    )
    app.state.actions = ActionRegistry(
        app.state.control,
        auth,
        docker=app.state.docker,
        dispatcher=app.state.dispatcher,
        pc=app.state.pc,
        ttl_seconds=settings.action_confirm_ttl_seconds,
        clock=action_clock or time.time,
    )
    app.state.opencode_factory = opencode_factory or _default_opencode_factory(settings)
    app.state.youtrack_factory = youtrack_factory or _default_youtrack_factory(settings)
    if agent_catalog is None:
        agent_environments = {
            name: AgentEnvironment(
                id=name,
                title=ENVIRONMENT_TITLES.get(name, name.capitalize()),
                config_dir=Path(instance.service_file).expanduser().parent,
                port=instance.port,
            )
            for name, instance in settings.opencode_instances.items()
        }
        agent_catalog = AgentCatalog(
            AgentCatalogSources(environments=agent_environments),
            dispatcher_status=app.state.dispatcher.status,
        )
    app.state.agents = agent_catalog
    app.state.jarvis = jarvis or JarvisClient(settings.jarvis_url, settings.jarvis_token_file)
    app.state.leads = leads or LeadsClient(settings.leads_url, settings.leads_token_file)
    app.state.voice = VoiceProxy(app.state.jarvis)
    app.state.watcher = SessionWatcher(
        db,
        app.state.notifications,
        client_factory=app.state.opencode_factory,
        retry_seconds=settings.opencode_watch_retry_seconds,
        clock=notification_clock,
    )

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

    def require_internal_jarvis(request: Request) -> None:
        host = request.client.host if request.client else ""
        if host not in {"127.0.0.1", "::1"}:
            raise ApiError(403, "forbidden", "Внутренний API доступен только с loopback")
        authorization = request.headers.get("authorization") or ""
        scheme, _, value = authorization.partition(" ")
        token = value.strip() if scheme.lower() == "bearer" else ""
        try:
            expected = read_jarvis_token(settings.jarvis_token_file)
        except JarvisError as exc:
            raise ApiError(503, "jarvis_token_unavailable", exc.message) from exc
        if not token or not hmac.compare_digest(token.encode("utf-8"), expected.encode("utf-8")):
            raise ApiError(401, "unauthorized", "Требуется токен Джарвиса")

    InternalJarvisDep = Annotated[None, Depends(require_internal_jarvis)]

    def require_csrf(request: Request, ctx: SessionContext) -> None:
        if ctx.auth_method != "cookie":
            return
        csrf_token = request.headers.get(CSRF_HEADER)
        if not csrf_token or not auth.verify_csrf(ctx.device["id"], csrf_token):
            raise ApiError(403, "csrf_failed", "Запрос отклонён проверкой CSRF")

    @app.exception_handler(ApiError)
    async def api_error_handler(_request: Request, exc: ApiError) -> JSONResponse:
        return _error_response(exc.status_code, exc.code, exc.message, exc.headers, exc.extra)

    @app.exception_handler(ActionError)
    async def action_error_handler(_request: Request, exc: ActionError) -> JSONResponse:
        return _error_response(exc.status_code, exc.code, exc.message)

    @app.exception_handler(NotificationError)
    async def notification_error_handler(_request: Request, exc: NotificationError) -> JSONResponse:
        return _error_response(exc.status_code, exc.code, exc.message)

    @app.exception_handler(CallError)
    async def call_error_handler(_request: Request, exc: CallError) -> JSONResponse:
        return _error_response(exc.status_code, exc.code, exc.message)

    @app.exception_handler(VoiceError)
    async def voice_error_handler(_request: Request, exc: VoiceError) -> JSONResponse:
        return _error_response(exc.status_code, exc.code, exc.message)

    @app.exception_handler(LeadsError)
    async def leads_error_handler(_request: Request, exc: LeadsError) -> JSONResponse:
        api_exc = _leads_api_error(exc)
        return _error_response(
            api_exc.status_code, api_exc.code, api_exc.message, api_exc.headers, api_exc.extra
        )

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

    @app.middleware("http")
    async def limit_login(request: Request, call_next):
        if request.url.path.rstrip("/") == "/api/v1/auth/login":
            body = bytearray()
            async for chunk in request.stream():
                if len(body) + len(chunk) > 16384:
                    return _error_response(413, "payload_too_large", "Слишком большой запрос входа")
                body.extend(chunk)
            # Starlette передаст прочитанное тело обработчику через кэш Request.
            request._body = bytes(body)
        return await call_next(request)

    @app.middleware("http")
    async def leads_no_store(request: Request, call_next):
        response = await call_next(request)
        path = request.url.path.rstrip("/")
        if path == "/api/v1/leads" or path.startswith("/api/v1/leads/"):
            response.headers["Cache-Control"] = "no-store"
        return response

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
        key = f"{remote_addr}/{username}"
        retry_after = addresses.reserve(remote_addr)
        if not retry_after:
            retry_after = throttle.reserve(key)
            if retry_after:
                addresses.release(remote_addr)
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
        kind = "android" if payload.client == "android" else "web"
        device_name = (payload.device_name or "").strip()[:80]
        if not device_name:
            device_name = "Android-устройство" if kind == "android" else "Веб-браузер"
        try:
            if not hashing.acquire(blocking=False):
                raise ApiError(
                    429, "rate_limited", "Повторите вход через секунду", headers={"Retry-After": "1"}
                )
            try:
                result = auth.login(username, payload.password, device_name, kind)
            finally:
                hashing.release()
            if result is None:
                throttle.record_failure(key)
                addresses.record_failure(remote_addr)
            else:
                throttle.record_success(key)
        finally:
            throttle.release(key)
            addresses.release(remote_addr)
        if result is None:
            auth.log_audit("login_failed", username=username, remote_addr=remote_addr)
            raise ApiError(401, "invalid_credentials", "Неверный логин или пароль")

        user, session = result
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
        return {
            "user": ctx.user,
            "device": ctx.device,
            "auth_method": ctx.auth_method,
            "labels": {
                "server": app.state.settings.server_label,
                "pc": app.state.settings.pc_label,
            },
            "features": {"leads": _leads_access(ctx)},
        }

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

    @app.get("/api/v1/dashboard")
    def dashboard(_ctx: AuthDep) -> dict[str, Any]:
        return app.state.dashboard.snapshot()

    @app.get("/api/v1/settings/notifications")
    def get_notification_settings(ctx: AuthDep) -> dict[str, Any]:
        return app.state.notifications.get_settings(ctx.user["id"], ctx.device["id"])

    @app.put("/api/v1/settings/notifications")
    def update_notification_settings(
        payload: NotificationSettingsBody,
        request: Request,
        ctx: AuthDep,
    ) -> dict[str, Any]:
        require_csrf(request, ctx)
        quiet = payload.quiet_hours.model_dump() if payload.quiet_hours is not None else None
        result = app.state.notifications.update_settings(
            ctx.user["id"],
            ctx.device["id"],
            scope=payload.scope,
            categories=payload.categories,
            quiet_hours=quiet,
        )
        auth.log_audit(
            "notification_settings_changed",
            user_id=ctx.user["id"],
            username=ctx.user["username"],
            remote_addr=_client_ip(request),
            details={
                "scope": payload.scope,
                "categories": sorted(payload.categories) if payload.categories else [],
                "quiet_hours": quiet is not None,
            },
        )
        return result

    @app.get("/api/v1/notifications")
    def list_notifications(ctx: AuthDep, limit: int = Query(default=50, ge=1, le=200)) -> dict[str, Any]:
        items = app.state.notifications.history(ctx.device["id"], limit)
        last_event_id = app.state.notifications.last_delivered_event_id(ctx.device["id"])
        return {"items": items, "last_event_id": last_event_id}

    @app.post("/api/v1/internal/calls", status_code=201)
    def internal_start_call(payload: InternalCallBody, _internal: InternalJarvisDep) -> dict[str, Any]:
        audio: bytes | None = None
        if payload.audio_wav_base64 is not None:
            try:
                audio = base64.b64decode(payload.audio_wav_base64, validate=True)
            except (binascii.Error, ValueError) as exc:
                raise ApiError(422, "invalid_call_audio", "Аудиофраза передана не в base64") from exc
            if not audio:
                raise ApiError(422, "invalid_call_audio", "Аудиофраза пустая")
            if len(audio) > MAX_CALL_AUDIO_BYTES:
                raise ApiError(422, "invalid_call_audio", "Аудиофраза больше 5 МБ")
        return app.state.calls.start_call(payload.from_user, payload.to_user, payload.phrase, audio)

    @app.get("/api/v1/internal/calls/{call_id}")
    def internal_call_state(call_id: int, _internal: InternalJarvisDep) -> dict[str, Any]:
        return app.state.calls.get_call(call_id)

    @app.get("/api/v1/calls/{call_id}/audio.wav")
    def call_audio(call_id: int, ctx: AuthDep) -> Response:
        data = app.state.calls.audio(call_id, ctx.user["username"])
        return Response(content=data, media_type="audio/wav", headers={"Cache-Control": "no-store"})

    @app.post("/api/v1/calls/{call_id}/ack")
    def call_ack(call_id: int, payload: CallAckBody, request: Request, ctx: AuthDep) -> dict[str, Any]:
        require_csrf(request, ctx)
        return app.state.calls.ack_call(call_id, ctx.user["username"], payload.action)

    @app.get("/api/v1/server/actions")
    def server_action_catalog(_ctx: AuthDep) -> dict[str, Any]:
        return app.state.actions.catalog()

    @app.post("/api/v1/server/actions/request")
    def server_action_request(payload: ActionRequestBody, request: Request, ctx: AuthDep) -> dict[str, Any]:
        require_csrf(request, ctx)
        return app.state.actions.request(
            ctx,
            payload.action,
            payload.unit,
            payload.container,
            remote_addr=_client_ip(request),
        )

    @app.post("/api/v1/server/actions/confirm")
    def server_action_confirm(payload: ActionConfirmBody, request: Request, ctx: AuthDep) -> dict[str, Any]:
        require_csrf(request, ctx)
        result = app.state.actions.confirm(
            ctx, payload.confirmation_id, payload.word, remote_addr=_client_ip(request)
        )
        invalidate = getattr(app.state.dispatcher, "invalidate_cache", None)
        if callable(invalidate):
            invalidate()
        return result

    @app.get("/api/v1/server/logs")
    def server_logs(
        ctx: AuthDep,
        request: Request,
        unit: str = Query(min_length=1, max_length=64),
        lines: int = Query(default=200, ge=1, le=1000),
    ) -> dict[str, Any]:
        return app.state.actions.read_logs(ctx, unit, lines, remote_addr=_client_ip(request))

    @app.get("/api/v1/pc/overview")
    def pc_overview(_ctx: AuthDep, fresh: bool = Query(default=False)) -> dict[str, Any]:
        return app.state.pc.overview(fresh=fresh)

    @app.get("/api/v1/docker/containers")
    def docker_containers(_ctx: AuthDep) -> dict[str, Any]:
        return app.state.docker.containers()

    @app.get("/api/v1/docker/logs")
    def docker_logs(
        ctx: AuthDep,
        request: Request,
        container: str = Query(min_length=1, max_length=128),
        lines: int = Query(default=200, ge=1, le=1000),
    ) -> dict[str, Any]:
        return app.state.actions.read_docker_logs(ctx, container, lines, remote_addr=_client_ip(request))

    @app.get("/api/v1/server/audit")
    def server_audit(_ctx: AuthDep, limit: int = Query(default=50, ge=1, le=200)) -> dict[str, Any]:
        return {"items": app.state.actions.audit_items(limit)}

    @app.get("/api/v1/dispatcher/status")
    def dispatcher_status(_ctx: AuthDep, fresh: bool = Query(default=False)) -> dict[str, Any]:
        return app.state.dispatcher.status(fresh=fresh)

    @app.post("/api/v1/dispatcher/projects/activity")
    def dispatcher_project_activity(
        payload: DispatcherProjectActivityBody,
        request: Request,
        ctx: AuthDep,
    ) -> dict[str, Any]:
        require_csrf(request, ctx)
        try:
            result = app.state.dispatcher.set_project_activity(payload.project, payload.enabled)
        except DispatcherActivityError as exc:
            raise ApiError(exc.status_code, exc.code, exc.message) from exc
        auth.log_audit(
            "dispatcher_project_activity",
            user_id=ctx.user["id"],
            username=ctx.user["username"],
            remote_addr=_client_ip(request),
            details={"project": result["project"], "enabled": result["enabled"]},
        )
        return result

    @app.get("/api/v1/dispatcher/logs")
    def dispatcher_logs(
        _ctx: AuthDep,
        limit: int = Query(default=100, ge=1, le=100),
    ) -> dict[str, Any]:
        return app.state.dispatcher.logs(limit)

    @app.get("/api/v1/dispatcher/log")
    def dispatcher_log(
        ctx: AuthDep,
        request: Request,
        name: str = Query(min_length=1, max_length=200),
        lines: int = Query(default=200, ge=1, le=1000),
    ) -> dict[str, Any]:
        return app.state.actions.read_dispatcher_log(ctx, name, lines, remote_addr=_client_ip(request))

    def _agents_call(call: Callable[[], dict[str, Any]]) -> dict[str, Any]:
        try:
            return call()
        except AgentCatalogError as exc:
            raise ApiError(exc.status_code, exc.code, exc.message) from exc

    @app.get("/api/v1/agents/overview")
    def agents_overview(_ctx: AuthDep) -> dict[str, Any]:
        return _agents_call(app.state.agents.overview)

    @app.get("/api/v1/agents/{environment}/agents/{name}")
    def agent_detail(environment: str, name: str, _ctx: AuthDep) -> dict[str, Any]:
        return _agents_call(lambda: app.state.agents.agent_detail(environment, name))

    @app.get("/api/v1/agents/{environment}/skills/{name}")
    def skill_detail(environment: str, name: str, _ctx: AuthDep) -> dict[str, Any]:
        return _agents_call(lambda: app.state.agents.skill_detail(environment, name))

    @app.get("/api/v1/agents/{environment}/skills/{name}/file")
    def skill_file(
        environment: str,
        name: str,
        _ctx: AuthDep,
        path: str = Query(min_length=1, max_length=300),
    ) -> dict[str, Any]:
        return _agents_call(lambda: app.state.agents.skill_file(environment, name, path))

    def _project_call(call: Callable[..., dict[str, Any]], *args: Any, **kwargs: Any) -> dict[str, Any]:
        try:
            return call(*args, **kwargs)
        except ProjectError as exc:
            raise ApiError(exc.status_code, exc.code, exc.message) from exc

    @app.get("/api/v1/projects")
    def projects_list(_ctx: AuthDep) -> dict[str, Any]:
        return _project_call(app.state.projects.projects_list)

    @app.get("/api/v1/projects/{project}/summary")
    def project_summary(
        project: str,
        _ctx: AuthDep,
        days: int = Query(default=1, ge=0, le=MAX_PERIOD_DAYS),
        fresh: bool = Query(default=False),
    ) -> dict[str, Any]:
        return _project_call(app.state.projects.summary, project, days=days, fresh=fresh)

    @app.get("/api/v1/projects/{project}")
    def project_view(
        project: str,
        _ctx: AuthDep,
        days: int = Query(default=1, ge=0, le=MAX_PERIOD_DAYS),
        limit: int = Query(default=DEFAULT_FLOWER_LIMIT, ge=1, le=MAX_FLOWER_LIMIT),
        fresh: bool = Query(default=False),
    ) -> dict[str, Any]:
        return _project_call(app.state.projects.project, project, days=days, limit=limit, fresh=fresh)

    @app.websocket("/api/v1/ws")
    async def ws_dashboard(websocket: WebSocket) -> None:
        token = _ws_token(websocket)
        ctx = auth.authenticate_token(token) if token else None
        if ctx is None:
            await websocket.accept()
            await websocket.close(code=4401, reason="unauthorized")
            return
        raw_last = websocket.query_params.get("last_event_id")
        cursor: int | None = None
        if raw_last:
            invalid_last = not raw_last.isascii() or not raw_last.isdigit() or len(raw_last) > 19
            if not invalid_last:
                cursor = int(raw_last)
                invalid_last = cursor > 2**63 - 1
            if invalid_last:
                await websocket.accept()
                await websocket.close(code=4400, reason="invalid last_event_id")
                return
        await websocket.accept()
        dashboard_service = app.state.dashboard
        notifications_service = app.state.notifications
        hub = app.state.hub
        interval = settings.dashboard_interval_seconds
        heartbeat = settings.ws_heartbeat_seconds
        client_timeout = settings.ws_client_timeout_seconds
        loop = asyncio.get_running_loop()
        connection = DeviceConnection(ctx.device["id"], loop)
        hub.register(connection)
        delivery_lock = hub.delivery_lock(ctx.device["id"])
        last_update = float("-inf")
        last_ping = loop.time()
        last_seen = loop.time()
        receiver = asyncio.create_task(websocket.receive_text())
        wake_waiter = asyncio.create_task(connection.queue.get())

        async def ensure_active():
            if not await run_in_threadpool(auth.active, ctx.device["id"]):
                await websocket.close(code=4401, reason="unauthorized")
                raise WebSocketDisconnect(4401)

        async def send_checked(data):
            text = json.dumps(data, ensure_ascii=False, separators=(",", ":"))
            if len(text.encode()) > 4 * 1024 * 1024:
                await websocket.close(code=1009, reason="message too large")
                raise WebSocketDisconnect(1009)
            await ensure_active()
            await websocket.send_text(text)

        async def deliver_pending() -> None:
            nonlocal cursor
            # Адресные кадры (call_state) доставляет каждое подключение устройства.
            for frame in hub.take_frames(connection):
                await send_checked(frame)
            async with delivery_lock:
                # pending-события доставляет только последнее подключение устройства;
                # старое (ещё не закрытое по heartbeat) их не забирает.
                if not hub.is_current(connection):
                    return
                pending = await run_in_threadpool(
                    notifications_service.pending_deliveries, ctx.device["id"], cursor
                )
                for item in pending:
                    await send_checked(notification_message(item))
                    await run_in_threadpool(
                        notifications_service.mark_delivered, item["id"], ctx.device["id"]
                    )
                    if cursor is None or item["id"] > cursor:
                        cursor = item["id"]

        try:
            await deliver_pending()
            while True:
                if not connection.queue.empty():
                    while not connection.queue.empty():
                        connection.queue.get_nowait()
                    await deliver_pending()
                now = loop.time()
                if now - last_update >= interval:
                    try:
                        data = await run_in_threadpool(dashboard_service.snapshot)
                    except Exception:
                        logger.exception("Ошибка сбора данных дашборда")
                        await send_checked({"type": "error", "message": "Не удалось собрать данные дашборда"})
                    else:
                        await send_checked({"type": "dashboard", "data": data})
                    last_update = loop.time()
                if loop.time() - last_ping >= heartbeat:
                    await send_checked({"type": "ping", "ts": int(time.time() * 1000)})
                    last_ping = loop.time()
                now = loop.time()
                if now - last_seen >= client_timeout:
                    await websocket.close(code=4408, reason="heartbeat timeout")
                    return
                deadline = min(
                    last_update + interval,
                    last_ping + heartbeat,
                    last_seen + client_timeout,
                )
                wait = max(0.01, deadline - loop.time())
                done, _pending = await asyncio.wait(
                    {receiver, wake_waiter},
                    timeout=min(2, wait),
                    return_when=asyncio.FIRST_COMPLETED,
                )
                if not done:
                    await ensure_active()
                    continue
                if wake_waiter in done:
                    while not connection.queue.empty():
                        connection.queue.get_nowait()
                    wake_waiter = asyncio.create_task(connection.queue.get())
                    await deliver_pending()
                if receiver in done:
                    try:
                        message = receiver.result()
                    except WebSocketDisconnect:
                        return
                    receiver = asyncio.create_task(websocket.receive_text())
                    last_seen = loop.time()
                    try:
                        payload = json.loads(message)
                    except json.JSONDecodeError:
                        continue
                    if not isinstance(payload, dict):
                        continue
                    if payload.get("type") == "ping":
                        await send_checked({"type": "pong", "ts": int(time.time() * 1000)})
                    elif payload.get("type") == "pong":
                        last_seen = loop.time()
        except WebSocketDisconnect:
            return
        finally:
            hub.unregister(connection)
            for task in (receiver, wake_waiter):
                if not task.done():
                    task.cancel()
            for task in (receiver, wake_waiter):
                with contextlib.suppress(asyncio.CancelledError, Exception):
                    await task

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
            if name in {"", ".", ".."} or any(ord(ch) < 32 for ch in name):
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
        sessions = _oc(lambda: client.list_sessions(selected))
        subscribed = app.state.watcher.subscribed_session_ids(ctx.user["id"], ctx.device["id"])
        return {
            "sessions": [
                {**item, "subscribed": item.get("id") in subscribed}
                for item in sessions
                if isinstance(item, dict)
            ]
        }

    @app.get("/api/v1/opencode/sessions/{session_id}")
    def opencode_session(session_id: str, ctx: AuthDep) -> dict[str, Any]:
        session_id = _require_session_id(session_id)
        client = _opencode_client(ctx)
        session = _oc(lambda: client.get_session(session_id))
        subscribed = app.state.watcher.subscribed_session_ids(ctx.user["id"], ctx.device["id"])
        return {"session": {**session, "subscribed": session.get("id") in subscribed}}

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
        return {"session": {**session, "subscribed": False}}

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

        async def generate():
            loop = asyncio.get_running_loop()
            if not stream_slots.acquire(blocking=False):
                yield 'event: stream_error\ndata: {"error":{"code":"busy"}}\n\n'
                return
            stop = threading.Event()

            def events():
                try:
                    for event in client.stream_events(RELAY_EVENT_TYPES):
                        if stop.is_set():
                            return
                        if event.get("type") == "heartbeat":
                            yield ": heartbeat\n\n"
                        else:
                            data = json.dumps(event, ensure_ascii=False)
                            yield f"event: {event.get('type', 'message')}\ndata: {data}\n\n"
                except OpenCodeError as exc:
                    payload = {"error": {"code": exc.code, "message": exc.message}}
                    yield f"event: stream_error\ndata: {json.dumps(payload, ensure_ascii=False)}\n\n"

            iterator = events()
            pending = None
            try:
                while True:
                    pending = loop.run_in_executor(streams, next, iterator, None)
                    while not pending.done():
                        await asyncio.wait({pending}, timeout=2)
                        if not pending.done() and not await run_in_threadpool(auth.active, ctx.device["id"]):
                            return
                    item = pending.result()
                    if item is None or not await run_in_threadpool(auth.active, ctx.device["id"]):
                        return
                    yield item
            finally:
                stop.set()

                def cleanup(_future):
                    try:
                        iterator.close()
                    finally:
                        stream_slots.release()

                if pending and not pending.done():
                    pending.add_done_callback(cleanup)
                else:
                    cleanup(None)

        headers = {"Cache-Control": "no-cache", "X-Accel-Buffering": "no"}
        return StreamingResponse(generate(), media_type="text/event-stream", headers=headers)

    @app.get("/api/v1/opencode/subscriptions")
    def opencode_subscriptions(ctx: AuthDep) -> dict[str, Any]:
        return {"subscriptions": app.state.watcher.subscriptions_for_device(ctx.user["id"], ctx.device["id"])}

    @app.put("/api/v1/opencode/sessions/{session_id}/subscription")
    def opencode_subscribe_session(session_id: str, request: Request, ctx: AuthDep) -> dict[str, Any]:
        require_csrf(request, ctx)
        session_id = _require_session_id(session_id)
        result = app.state.watcher.subscribe(ctx.user["id"], ctx.device["id"], session_id)
        app.state.watcher.start_user(ctx.user["id"], ctx.user["username"])
        auth.log_audit(
            "opencode_session_subscribed",
            user_id=ctx.user["id"],
            username=ctx.user["username"],
            remote_addr=_client_ip(request),
            details={"session_id": session_id, "device_id": ctx.device["id"]},
        )
        return result

    @app.delete("/api/v1/opencode/sessions/{session_id}/subscription")
    def opencode_unsubscribe_session(session_id: str, request: Request, ctx: AuthDep) -> dict[str, Any]:
        require_csrf(request, ctx)
        session_id = _require_session_id(session_id)
        removed = app.state.watcher.unsubscribe(ctx.user["id"], ctx.device["id"], session_id)
        auth.log_audit(
            "opencode_session_unsubscribed",
            user_id=ctx.user["id"],
            username=ctx.user["username"],
            remote_addr=_client_ip(request),
            details={"session_id": session_id, "device_id": ctx.device["id"], "removed": removed},
        )
        return {"session_id": session_id, "subscribed": False}

    def _jarvis_api_error(exc: JarvisError, *, voice: bool = False) -> ApiError:
        mapping = {
            "unauthorized": (502, "jarvis_auth_failed"),
            "token_not_configured": (503, "jarvis_not_configured"),
            "token_permissions": (503, "jarvis_token_unavailable"),
            "unavailable": (503, "jarvis_unavailable"),
            "timeout": (504, "jarvis_timeout"),
            "not_found": (404, "jarvis_not_found"),
            "conflict": (409, "jarvis_conflict"),
            "bad_response": (502, "jarvis_bad_response"),
        }
        if voice:
            mapping.update(
                {
                    "busy": (409, "jarvis_busy"),
                    "invalid_audio": (400, "jarvis_invalid_audio"),
                    "invalid_field": (400, "jarvis_invalid_field"),
                    "invalid_body": (400, "jarvis_invalid_body"),
                    "invalid_multipart": (400, "jarvis_invalid_multipart"),
                    "unsupported_media_type": (415, "jarvis_unsupported_media_type"),
                    "payload_too_large": (413, "jarvis_payload_too_large"),
                    "recognition_failed": (422, "jarvis_recognition_failed"),
                    "voice_failed": (502, "jarvis_voice_failed"),
                    "tts_unavailable": (503, "jarvis_tts_unavailable"),
                }
            )
        if exc.code in mapping:
            status_code, code = mapping[exc.code]
        else:
            upstream = exc.status_code or 0
            if upstream >= 500:
                status_code, code = 502, "jarvis_upstream_error"
            elif upstream in (401, 403):
                status_code, code = 502, "jarvis_auth_failed"
            elif upstream == 413:
                status_code, code = 413, "jarvis_payload_too_large"
            elif upstream == 415:
                status_code, code = 415, "jarvis_unsupported_media_type"
            elif upstream == 404:
                status_code, code = 404, "jarvis_not_found"
            elif upstream == 409:
                status_code, code = 409, "jarvis_conflict"
            else:
                status_code, code = 400, "jarvis_bad_request"
        return ApiError(status_code, code, exc.message)

    def _jc(call: Callable[[], Any], *, voice: bool = False) -> Any:
        try:
            return call()
        except JarvisError as exc:
            raise _jarvis_api_error(exc, voice=voice) from exc

    def _jarvis_service_info() -> dict[str, Any]:
        info: dict[str, Any] = {
            "unit": "jarvis-voice",
            "label": "Джарвис",
            "state": None,
            "active": None,
            "error": None,
        }
        inspector = getattr(app.state.dashboard, "inspector", None)
        if inspector is None:
            info["error"] = "Нет данных о сервисе jarvis-voice"
            return info
        try:
            services = inspector.services()
        except Exception:  # noqa: BLE001 - источник может упасть любым способом
            logger.exception("Проверка сервиса jarvis-voice завершилась ошибкой")
            info["error"] = "Не удалось проверить сервис jarvis-voice"
            return info
        items = services.get("items") if isinstance(services, dict) else None
        item = next(
            (
                candidate
                for candidate in (items or [])
                if isinstance(candidate, dict) and candidate.get("unit") == "jarvis-voice"
            ),
            None,
        )
        if item is None:
            error = services.get("error") if isinstance(services, dict) else None
            info["error"] = str(error) if error else "Нет данных о сервисе jarvis-voice"
            return info
        info["state"] = item.get("state")
        info["active"] = item.get("active")
        info["error"] = item.get("error")
        return info

    def _require_jarvis_reminder_id(reminder_id: str) -> str:
        if not JARVIS_REMINDER_ID_RE.fullmatch(reminder_id):
            raise ApiError(404, "jarvis_not_found", "Напоминание не найдено")
        return reminder_id

    def _require_jarvis_social_id(post_id: str) -> str:
        if not JARVIS_SOCIAL_ID_RE.fullmatch(post_id):
            raise ApiError(404, "jarvis_not_found", "Пост не найден")
        return post_id

    def _ensure_jarvis_active() -> None:
        service = _jarvis_service_info()
        if service.get("active") is False:
            raise ApiError(503, "jarvis_unavailable", "Служба jarvis-voice остановлена")

    def _jarvis_audit_event(
        event: str, ctx: SessionContext, request: Request, details: dict[str, Any]
    ) -> None:
        auth.log_audit(
            event,
            user_id=ctx.user["id"],
            username=ctx.user["username"],
            remote_addr=_client_ip(request),
            details=details,
        )

    @app.get("/api/v1/jarvis/status")
    def jarvis_status(_ctx: AuthDep) -> dict[str, Any]:
        service = _jarvis_service_info()
        if service["active"] is False:
            return {
                "service": service,
                "available": False,
                "jarvis": None,
                "error": None,
                "error_code": None,
            }
        try:
            payload = app.state.jarvis.status()
        except JarvisError as exc:
            logger.warning("Статус Джарвиса недоступен: %s", exc.code)
            return {
                "service": service,
                "available": False,
                "jarvis": None,
                "error": exc.message,
                "error_code": exc.code,
            }
        return {
            "service": service,
            "available": True,
            "jarvis": payload,
            "error": None,
            "error_code": None,
        }

    @app.get("/api/v1/jarvis/reminders")
    def jarvis_reminders(_ctx: AuthDep) -> dict[str, Any]:
        data = _jc(lambda: app.state.jarvis.list_reminders())
        items = data.get("items") if isinstance(data, dict) else None
        return {"items": items if isinstance(items, list) else []}

    @app.post("/api/v1/jarvis/reminders")
    def jarvis_create_reminder(
        payload: JarvisReminderCreateRequest, request: Request, ctx: AuthDep
    ) -> JSONResponse:
        require_csrf(request, ctx)
        _ensure_jarvis_active()
        fields = payload.model_dump(exclude_none=True)
        data = _jc(lambda: app.state.jarvis.create_reminder(fields))
        item = data.get("item") if isinstance(data.get("item"), dict) else None
        created = bool(data.get("created"))
        _jarvis_audit_event(
            "jarvis_reminder_created",
            ctx,
            request,
            {"id": item.get("id") if item else None, "created": created},
        )
        return JSONResponse(status_code=201 if created else 200, content={"item": item, "created": created})

    @app.put("/api/v1/jarvis/reminders/{reminder_id}")
    @app.patch("/api/v1/jarvis/reminders/{reminder_id}")
    def jarvis_update_reminder(
        reminder_id: str,
        payload: JarvisReminderUpdateRequest,
        request: Request,
        ctx: AuthDep,
    ) -> dict[str, Any]:
        require_csrf(request, ctx)
        _ensure_jarvis_active()
        rid = _require_jarvis_reminder_id(reminder_id)
        fields = payload.model_dump(exclude_unset=True, exclude_none=True)
        if not fields:
            raise ApiError(422, "validation_error", "Нужно передать хотя бы одно поле")
        data = _jc(lambda: app.state.jarvis.update_reminder(rid, fields))
        item = data.get("item") if isinstance(data.get("item"), dict) else None
        _jarvis_audit_event("jarvis_reminder_updated", ctx, request, {"id": rid})
        return {"item": item}

    @app.delete("/api/v1/jarvis/reminders/{reminder_id}")
    def jarvis_delete_reminder(reminder_id: str, request: Request, ctx: AuthDep) -> dict[str, Any]:
        require_csrf(request, ctx)
        _ensure_jarvis_active()
        rid = _require_jarvis_reminder_id(reminder_id)
        data = _jc(lambda: app.state.jarvis.delete_reminder(rid))
        deleted = bool(data.get("deleted"))
        _jarvis_audit_event("jarvis_reminder_deleted", ctx, request, {"id": rid, "deleted": deleted})
        return {"id": rid, "deleted": deleted}

    @app.put("/api/v1/jarvis/alarm")
    def jarvis_set_alarm(payload: JarvisToggleRequest, request: Request, ctx: AuthDep) -> dict[str, Any]:
        require_csrf(request, ctx)
        _ensure_jarvis_active()
        data = _jc(lambda: app.state.jarvis.set_alarm(payload.enabled))
        _jarvis_audit_event("jarvis_alarm_changed", ctx, request, {"enabled": payload.enabled})
        return {"alarm": data.get("alarm") if isinstance(data, dict) else None}

    @app.post("/api/v1/jarvis/alarm/test", status_code=202)
    def jarvis_test_alarm(request: Request, ctx: AuthDep) -> dict[str, Any]:
        require_csrf(request, ctx)
        _ensure_jarvis_active()
        data = _jc(lambda: app.state.jarvis.test_alarm())
        _jarvis_audit_event("jarvis_alarm_test", ctx, request, {})
        return {
            "scheduled": bool(data.get("scheduled")),
            "already_scheduled": bool(data.get("already_scheduled")),
        }

    @app.put("/api/v1/jarvis/settings/opencode")
    def jarvis_set_opencode(payload: JarvisToggleRequest, request: Request, ctx: AuthDep) -> dict[str, Any]:
        require_csrf(request, ctx)
        _ensure_jarvis_active()
        data = _jc(lambda: app.state.jarvis.set_opencode(payload.enabled))
        _jarvis_audit_event("jarvis_opencode_toggled", ctx, request, {"enabled": payload.enabled})
        settings = data.get("settings") if isinstance(data.get("settings"), dict) else {}
        return {"settings": settings}

    @app.post("/api/v1/jarvis/command")
    def jarvis_command(payload: JarvisCommandRequest, request: Request, ctx: AuthDep) -> dict[str, Any]:
        require_csrf(request, ctx)
        _ensure_jarvis_active()
        text = payload.text.strip()
        if not text:
            raise ApiError(422, "validation_error", "Текст команды не может быть пустым")
        person = payload.person or {"kate": "Катя", "stepan": "Стёпа"}.get(ctx.user["username"], "Стёпа")
        data = _jc(lambda: app.state.jarvis.run_command(text, person))
        handled = bool(data.get("handled"))
        _jarvis_audit_event(
            "jarvis_local_command",
            ctx,
            request,
            {"person": person, "handled": handled, "text_length": len(text)},
        )
        result: dict[str, Any] = {
            "handled": handled,
            "answer": data.get("answer"),
            "person": data.get("person") or person,
            "text": data.get("text") or text,
        }
        if data.get("message"):
            result["message"] = str(data["message"])
        return result

    @app.post("/api/v1/jarvis/voice")
    async def jarvis_voice(request: Request, ctx: AuthDep) -> dict[str, Any]:
        require_csrf(request, ctx)
        _ensure_jarvis_active()
        declared = request.headers.get("content-length")
        if declared is not None:
            try:
                length = int(declared)
            except ValueError:
                raise ApiError(400, "jarvis_invalid_body", "Некорректный заголовок Content-Length") from None
            if length > MAX_VOICE_BODY:
                raise ApiError(413, "jarvis_payload_too_large", "Аудиофайл больше 8 МБ.")
        chunks: list[bytes] = []
        total = 0
        async for chunk in request.stream():
            total += len(chunk)
            if total > MAX_VOICE_BODY:
                raise ApiError(413, "jarvis_payload_too_large", "Аудиофайл больше 8 МБ.")
            chunks.append(chunk)
        raw_body = b"".join(chunks)
        content_type = request.headers.get("content-type", "")
        username = ctx.user["username"]

        def _proxy() -> dict[str, Any]:
            return _jc(
                lambda: app.state.voice.handle(content_type, raw_body, username=username),
                voice=True,
            )

        result = await run_in_threadpool(_proxy)
        _jarvis_audit_event(
            "jarvis_voice_command",
            ctx,
            request,
            {
                "person": result.get("person"),
                "handled": bool(result.get("handled")),
                "text_length": len(str(result.get("text") or "")),
                "synthesized": result.get("audio") is not None,
            },
        )
        return result

    @app.get("/api/v1/jarvis/audit")
    def jarvis_audit(
        _ctx: AuthDep,
        limit: int = Query(default=50, ge=1, le=MAX_AUDIT_LIMIT),
        kind: Literal["all", "api", "action"] = "all",
    ) -> dict[str, Any]:
        data = _jc(lambda: app.state.jarvis.audit(limit, kind))
        items = data.get("items") if isinstance(data, dict) else None
        return {"items": items if isinstance(items, list) else []}

    @app.get("/api/v1/jarvis/social")
    def jarvis_social(_ctx: AuthDep) -> dict[str, Any]:
        data = _jc(lambda: app.state.jarvis.list_social_posts())
        items = data.get("items") if isinstance(data, dict) else None
        return {"items": items if isinstance(items, list) else []}

    @app.post("/api/v1/jarvis/social/{post_id}/approve")
    def jarvis_social_approve(post_id: str, request: Request, ctx: AuthDep) -> dict[str, Any]:
        require_csrf(request, ctx)
        _ensure_jarvis_active()
        pid = _require_jarvis_social_id(post_id)
        data = _jc(lambda: app.state.jarvis.approve_social_post(pid))
        item = data.get("item") if isinstance(data.get("item"), dict) else None
        _jarvis_audit_event("jarvis_social_approved", ctx, request, {"id": pid})
        return {"item": item}

    @app.post("/api/v1/jarvis/social/{post_id}/edit")
    def jarvis_social_edit(
        post_id: str,
        payload: JarvisSocialEditRequest,
        request: Request,
        ctx: AuthDep,
    ) -> dict[str, Any]:
        require_csrf(request, ctx)
        _ensure_jarvis_active()
        pid = _require_jarvis_social_id(post_id)
        instruction = payload.instruction.strip()
        if not instruction:
            raise ApiError(422, "validation_error", "Напиши, что поправить в посте")
        data = _jc(lambda: app.state.jarvis.edit_social_post(pid, instruction))
        item = data.get("item") if isinstance(data.get("item"), dict) else None
        _jarvis_audit_event(
            "jarvis_social_edited",
            ctx,
            request,
            {"id": pid, "instruction_length": len(instruction)},
        )
        return {"item": item}

    def _youtrack_api_error(exc: YouTrackError) -> ApiError:
        if exc.code == "not_found":
            return ApiError(404, "youtrack_not_found", exc.message)
        if exc.code == "bad_request":
            return ApiError(400, "youtrack_bad_request", exc.message)
        if exc.code == "auth_failed":
            return ApiError(502, "youtrack_auth_failed", exc.message)
        if exc.code == "not_configured":
            return ApiError(503, "youtrack_not_configured", exc.message)
        return ApiError(502, "youtrack_unavailable", exc.message)

    def _youtrack_client(ctx: SessionContext) -> YouTrackClient:
        try:
            return app.state.youtrack_factory(ctx.user["username"])
        except YouTrackError as exc:
            raise _youtrack_api_error(exc) from exc

    def _yt(call: Callable[[], Any]) -> Any:
        try:
            return call()
        except YouTrackError as exc:
            raise _youtrack_api_error(exc) from exc

    @app.get("/api/v1/youtrack/tags")
    def youtrack_tags(ctx: AuthDep) -> dict[str, Any]:
        client = _youtrack_client(ctx)
        return {"tags": _yt(client.list_tags)}

    @app.get("/api/v1/youtrack/boards")
    def youtrack_boards(ctx: AuthDep) -> dict[str, Any]:
        client = _youtrack_client(ctx)
        return {"boards": _yt(client.list_boards)}

    @app.get("/api/v1/youtrack/boards/{board_id}/issues")
    def youtrack_board_issues(board_id: str, ctx: AuthDep) -> dict[str, Any]:
        client = _youtrack_client(ctx)
        boards = _yt(client.list_boards)
        board = next((item for item in boards if item["id"] == board_id), None)
        if board is None:
            raise ApiError(404, "youtrack_board_not_found", "Доска не найдена")
        short_names = [project["short_name"] for project in board["projects"]]
        issues = _yt(lambda: client.list_board_issues(short_names))
        return {"board": board, "issues": issues}

    @app.get("/api/v1/youtrack/issues/{issue_id}")
    def youtrack_issue(issue_id: str, ctx: AuthDep) -> dict[str, Any]:
        client = _youtrack_client(ctx)
        return {"issue": _yt(lambda: client.get_issue(issue_id))}

    @app.patch("/api/v1/youtrack/issues/{issue_id}")
    def youtrack_update_issue(
        issue_id: str, payload: YouTrackIssueUpdateRequest, request: Request, ctx: AuthDep
    ) -> dict[str, Any]:
        require_csrf(request, ctx)
        changes: dict[str, Any] = {}
        fields = payload.model_fields_set
        if "summary" in fields:
            if payload.summary is None or not payload.summary.strip():
                raise ApiError(422, "validation_error", "Заголовок задачи не может быть пустым")
            changes["summary"] = payload.summary.strip()
        if "description" in fields:
            changes["description"] = payload.description or ""
        if "state" in fields:
            if payload.state is None or not payload.state.strip():
                raise ApiError(422, "validation_error", "Статус задачи не может быть пустым")
            changes["state"] = payload.state.strip()
        if "assignee_id" in fields:
            changes["assignee_id"] = (payload.assignee_id or "").strip() or None
        client = _youtrack_client(ctx)
        issue = _yt(lambda: client.update_issue(issue_id, **changes))
        return {"issue": issue}

    @app.post("/api/v1/youtrack/issues/{issue_id}/comments", status_code=201)
    def youtrack_add_comment(
        issue_id: str, payload: YouTrackCommentRequest, request: Request, ctx: AuthDep
    ) -> dict[str, Any]:
        require_csrf(request, ctx)
        text = payload.text.strip()
        if not text:
            raise ApiError(422, "validation_error", "Комментарий не может быть пустым")
        client = _youtrack_client(ctx)
        return {"comment": _yt(lambda: client.add_comment(issue_id, text))}

    @app.post("/api/v1/youtrack/issues/{issue_id}/tags")
    def youtrack_add_tag(
        issue_id: str,
        payload: YouTrackTagRequest,
        request: Request,
        ctx: AuthDep,
    ) -> dict[str, Any]:
        require_csrf(request, ctx)
        tag_id = payload.tag_id.strip()
        if not tag_id:
            raise ApiError(422, "validation_error", "Нужно указать тег")
        client = _youtrack_client(ctx)
        issue = _yt(lambda: client.add_issue_tag(issue_id, tag_id))
        return {"issue": issue}

    @app.delete("/api/v1/youtrack/issues/{issue_id}/tags/{tag_id}")
    def youtrack_remove_tag(
        issue_id: str,
        tag_id: str,
        request: Request,
        ctx: AuthDep,
    ) -> dict[str, Any]:
        require_csrf(request, ctx)
        cleaned = tag_id.strip()
        if not cleaned:
            raise ApiError(422, "validation_error", "Нужно указать тег")
        client = _youtrack_client(ctx)
        issue = _yt(lambda: client.remove_issue_tag(issue_id, cleaned))
        return {"issue": issue}

    @app.post("/api/v1/youtrack/issues", status_code=201)
    def youtrack_create_issue(
        payload: YouTrackIssueCreateRequest, request: Request, ctx: AuthDep
    ) -> dict[str, Any]:
        require_csrf(request, ctx)
        summary = payload.summary.strip()
        if not summary:
            raise ApiError(422, "validation_error", "Заголовок задачи не может быть пустым")
        client = _youtrack_client(ctx)
        boards = _yt(client.list_boards)
        allowed_projects = {
            project["id"] for board in boards for project in board.get("projects", []) if project.get("id")
        }
        if payload.project_id not in allowed_projects:
            raise ApiError(400, "youtrack_project_not_allowed", "Проект недоступен для этой учётной записи")
        state = (payload.state or "").strip() or None
        assignee_id = (payload.assignee_id or "").strip() or None
        issue = _yt(
            lambda: client.create_issue(
                payload.project_id,
                summary,
                payload.description,
                state=state,
                assignee_id=assignee_id,
            )
        )
        return {"issue": issue}

    @app.get("/api/v1/youtrack/my")
    def youtrack_my_issues(ctx: AuthDep) -> dict[str, Any]:
        client = _youtrack_client(ctx)
        return {"issues": _yt(client.my_issues)}

    @app.get("/api/v1/youtrack/search")
    def youtrack_search(
        ctx: AuthDep, q: Annotated[str, Query(min_length=1, max_length=200)]
    ) -> dict[str, Any]:
        client = _youtrack_client(ctx)
        query = q.strip()
        if not query:
            return {"issues": []}
        return {"issues": _yt(lambda: client.search(query))}

    @app.get("/api/v1/youtrack/users")
    def youtrack_users(ctx: AuthDep) -> dict[str, Any]:
        client = _youtrack_client(ctx)
        return {"users": _yt(client.list_users)}

    @app.get("/api/v1/youtrack/projects/{project_id}/users")
    def youtrack_project_users(project_id: str, ctx: AuthDep) -> dict[str, Any]:
        client = _youtrack_client(ctx)
        return {"users": _yt(lambda: client.project_team_users(project_id))}

    @app.get("/api/v1/youtrack/me")
    def youtrack_me(ctx: AuthDep) -> dict[str, Any]:
        client = _youtrack_client(ctx)
        return {"user": _yt(client.current_user)}

    LEAD_STATUSES = {"new", "contacted", "in_progress", "support", "done", "closed"}
    UUID_RE = re.compile(r"^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")

    def _leads_access(ctx: SessionContext) -> bool:
        return bool(settings.leads_enabled and ctx.user["username"] == settings.leads_owner)

    def require_leads_owner(ctx: AuthDep) -> SessionContext:
        if ctx.user["username"] != settings.leads_owner:
            raise ApiError(403, "forbidden", "Раздел «Лиды» доступен только владельцу")
        if not settings.leads_enabled:
            raise ApiError(503, "leads_unavailable", "Раздел «Лиды» не настроен")
        return ctx

    LeadsOwnerDep = Annotated[SessionContext, Depends(require_leads_owner)]

    def _leads_api_error(exc: LeadsError) -> ApiError:
        if exc.status_code == 409:
            extra = {k: v for k, v in exc.payload.items() if k != "error"}
            return ApiError(409, "conflict", exc.message, extra=extra)
        if exc.status_code == 404:
            code = exc.code if exc.code in {"lead_not_found", "note_not_found"} else "lead_not_found"
            message = "Заявка не найдена" if code == "lead_not_found" else "Заметка не найдена"
            return ApiError(404, code, message)
        if exc.status_code == 413:
            return ApiError(413, "payload_too_large", "Слишком большой запрос")
        if exc.status_code == 422:
            code = exc.code if exc.code in {"validation_error", "contact_anonymized"} else "validation_error"
            return ApiError(422, code, exc.message)
        if exc.status_code in (401, 403):
            return ApiError(502, "leads_auth_failed", "Сервис заявок отклонил запрос")
        if exc.code == "unavailable":
            return ApiError(503, "leads_unavailable", "Сервис заявок недоступен")
        if exc.code == "timeout":
            return ApiError(504, "leads_timeout", "Сервис заявок не ответил вовремя")
        if exc.code == "token_not_configured":
            return ApiError(503, "leads_not_configured", exc.message)
        if exc.code == "token_permissions":
            return ApiError(503, "leads_not_configured", "Файл токена сервиса заявок недоступен")
        if exc.code == "bad_response":
            return ApiError(502, "leads_bad_response", "Некорректный ответ сервиса заявок")
        if exc.status_code == 503:
            return ApiError(503, "leads_unavailable", "Сервис заявок недоступен")
        return ApiError(502, "leads_upstream_error", "Сервис заявок вернул ошибку")

    def _lc(call: Callable[[], dict[str, Any]]) -> dict[str, Any]:
        try:
            return call()
        except LeadsError as exc:
            raise _leads_api_error(exc) from exc

    def _leads_audit(
        event: str,
        ctx: SessionContext,
        request: Request,
        *,
        lead_id: str | None = None,
        note_id: str | None = None,
        changed_fields: list[str] | None = None,
        result: str = "ok",
        extra: dict[str, Any] | None = None,
    ) -> None:
        details: dict[str, Any] = {"result": result}
        if lead_id:
            details["lead_id"] = lead_id
        if note_id:
            details["note_id"] = note_id
        if changed_fields is not None:
            details["changed_fields"] = sorted(changed_fields)
        if extra:
            details.update(extra)
        auth.log_audit(
            event,
            user_id=ctx.user["id"],
            username=ctx.user["username"],
            remote_addr=_client_ip(request),
            details=details,
        )

    def _leads_call(
        event: str,
        ctx: SessionContext,
        request: Request,
        call: Callable[[], dict[str, Any]],
        *,
        lead_id: str | None = None,
        note_id: str | None = None,
        changed_fields: list[str] | None = None,
    ) -> dict[str, Any]:
        try:
            data = call()
        except LeadsError as exc:
            _leads_audit(
                event,
                ctx,
                request,
                lead_id=lead_id,
                note_id=note_id,
                changed_fields=changed_fields,
                result=exc.code,
            )
            raise _leads_api_error(exc) from exc
        extra: dict[str, Any] = {}
        if "telegram_synced" in data:
            extra["telegram_synced"] = bool(data.get("telegram_synced"))
        if isinstance(data.get("changed_fields"), list):
            changed_fields = [str(item) for item in data["changed_fields"]]
        _leads_audit(
            event,
            ctx,
            request,
            lead_id=lead_id,
            note_id=note_id,
            changed_fields=changed_fields,
            result="ok",
            extra=extra or None,
        )
        return data

    def _require_lead_uuid(value: str, *, code: str = "lead_not_found") -> str:
        if not UUID_RE.fullmatch(value):
            message = "Заявка не найдена" if code == "lead_not_found" else "Заметка не найдена"
            raise ApiError(404, code, message)
        return value

    def _leads_filter(
        *,
        status: str | None,
        date_from: str | None,
        date_to: str | None,
        q: str | None,
        match: str,
        limit: int | None = None,
        cursor: str | None = None,
    ) -> dict[str, Any]:
        params: dict[str, Any] = {"match": match}
        if status is not None:
            if status not in LEAD_STATUSES:
                raise ApiError(422, "validation_error", "Неизвестный статус")
            params["status"] = status
        if date_from:
            params["from"] = date_from
        if date_to:
            params["to"] = date_to
        if q is not None:
            query = q.strip()
            if query:
                if len(query) < 3:
                    raise ApiError(422, "validation_error", "Для поиска нужно минимум 3 символа")
                params["q"] = query
        if limit is not None:
            params["limit"] = limit
        if cursor:
            params["cursor"] = cursor
        return params

    @app.get("/api/v1/leads")
    def leads_list(
        ctx: LeadsOwnerDep,
        status: Annotated[str | None, Query(max_length=32)] = None,
        from_: Annotated[str | None, Query(alias="from", max_length=40)] = None,
        to: Annotated[str | None, Query(max_length=40)] = None,
        q: Annotated[str | None, Query(max_length=200)] = None,
        match: Literal["contains", "prefix"] = "contains",
        limit: Annotated[int, Query(ge=1, le=50)] = 20,
        cursor: Annotated[str | None, Query(max_length=256)] = None,
    ) -> dict[str, Any]:
        params = _leads_filter(
            status=status,
            date_from=from_,
            date_to=to,
            q=q,
            match=match,
            limit=limit,
            cursor=cursor,
        )
        return _lc(lambda: app.state.leads.list_leads(params))

    @app.get("/api/v1/leads/board")
    def leads_board(
        ctx: LeadsOwnerDep,
        from_: Annotated[str | None, Query(alias="from", max_length=40)] = None,
        to: Annotated[str | None, Query(max_length=40)] = None,
        q: Annotated[str | None, Query(max_length=200)] = None,
        match: Literal["contains", "prefix"] = "contains",
    ) -> dict[str, Any]:
        params = _leads_filter(status=None, date_from=from_, date_to=to, q=q, match=match)
        return _lc(lambda: app.state.leads.board(params))

    @app.get("/api/v1/leads/{lead_id}")
    def leads_detail(lead_id: str, ctx: LeadsOwnerDep) -> dict[str, Any]:
        lead_uuid = _require_lead_uuid(lead_id)
        return _lc(lambda: app.state.leads.get_lead(lead_uuid))

    @app.patch("/api/v1/leads/{lead_id}")
    def leads_update(
        lead_id: str,
        payload: LeadUpdateRequest,
        request: Request,
        ctx: LeadsOwnerDep,
    ) -> dict[str, Any]:
        require_csrf(request, ctx)
        lead_uuid = _require_lead_uuid(lead_id)
        changes: dict[str, Any] = {}
        for field in ("name", "messenger", "contact", "business_area", "request_text", "status"):
            if field not in payload.model_fields_set:
                continue
            value = getattr(payload, field)
            if value is None:
                raise ApiError(422, "validation_error", "Пустое значение поля")
            if field in {"name", "contact", "business_area", "request_text"}:
                value = value.strip()
                if not value:
                    raise ApiError(422, "validation_error", "Пустое значение поля")
            changes[field] = value
        if not changes:
            raise ApiError(422, "validation_error", "Нужно передать хотя бы одно поле")
        body = {"revision": payload.revision, **changes}
        return _leads_call(
            "lead_updated",
            ctx,
            request,
            lambda: app.state.leads.update_lead(lead_uuid, body),
            lead_id=lead_uuid,
            changed_fields=sorted(changes),
        )

    @app.post("/api/v1/leads/{lead_id}/notes", status_code=201)
    def leads_add_note(
        lead_id: str,
        payload: LeadNoteCreateRequest,
        request: Request,
        ctx: LeadsOwnerDep,
    ) -> dict[str, Any]:
        require_csrf(request, ctx)
        lead_uuid = _require_lead_uuid(lead_id)
        text = payload.text.strip()
        if not text:
            raise ApiError(422, "validation_error", "Заметка не может быть пустой")
        data = _leads_call(
            "lead_note_added",
            ctx,
            request,
            lambda: app.state.leads.add_note(lead_uuid, {"text": text}),
            lead_id=lead_uuid,
        )
        return data

    @app.patch("/api/v1/leads/{lead_id}/notes/{note_id}")
    def leads_update_note(
        lead_id: str,
        note_id: str,
        payload: LeadNoteUpdateRequest,
        request: Request,
        ctx: LeadsOwnerDep,
    ) -> dict[str, Any]:
        require_csrf(request, ctx)
        lead_uuid = _require_lead_uuid(lead_id)
        note_uuid = _require_lead_uuid(note_id, code="note_not_found")
        text = payload.text.strip()
        if not text:
            raise ApiError(422, "validation_error", "Заметка не может быть пустой")
        return _leads_call(
            "lead_note_edited",
            ctx,
            request,
            lambda: app.state.leads.update_note(
                lead_uuid, note_uuid, {"revision": payload.revision, "text": text}
            ),
            lead_id=lead_uuid,
            note_id=note_uuid,
            changed_fields=["text"],
        )

    @app.delete("/api/v1/leads/{lead_id}/notes/{note_id}")
    def leads_delete_note(
        lead_id: str,
        note_id: str,
        request: Request,
        ctx: LeadsOwnerDep,
        revision: Annotated[int, Query(ge=1)],
    ) -> dict[str, Any]:
        require_csrf(request, ctx)
        lead_uuid = _require_lead_uuid(lead_id)
        note_uuid = _require_lead_uuid(note_id, code="note_not_found")
        return _leads_call(
            "lead_note_deleted",
            ctx,
            request,
            lambda: app.state.leads.delete_note(lead_uuid, note_uuid, revision),
            lead_id=lead_uuid,
            note_id=note_uuid,
        )

    @app.delete("/api/v1/leads/{lead_id}")
    def leads_delete(lead_id: str, request: Request, ctx: LeadsOwnerDep) -> dict[str, Any]:
        require_csrf(request, ctx)
        lead_uuid = _require_lead_uuid(lead_id)
        return _leads_call(
            "lead_deleted",
            ctx,
            request,
            lambda: app.state.leads.delete_lead(lead_uuid),
            lead_id=lead_uuid,
        )

    @app.post("/api/v1/leads/{lead_id}/telegram-sync")
    def leads_telegram_sync(lead_id: str, request: Request, ctx: LeadsOwnerDep) -> dict[str, Any]:
        require_csrf(request, ctx)
        lead_uuid = _require_lead_uuid(lead_id)
        return _leads_call(
            "lead_telegram_synced",
            ctx,
            request,
            lambda: app.state.leads.telegram_sync(lead_uuid),
            lead_id=lead_uuid,
        )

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
