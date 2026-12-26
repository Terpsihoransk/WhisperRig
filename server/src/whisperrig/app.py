import asyncio
import contextlib
import json
import logging
import re
import time
from collections.abc import Callable
from contextlib import asynccontextmanager
from datetime import datetime
from pathlib import Path
from typing import Annotated, Any, Literal

from argon2 import PasswordHasher
from fastapi import Depends, FastAPI, Query, Request, WebSocket, WebSocketDisconnect
from fastapi.exceptions import RequestValidationError
from fastapi.responses import FileResponse, JSONResponse, Response, StreamingResponse
from pydantic import BaseModel, Field
from starlette.concurrency import run_in_threadpool
from starlette.exceptions import HTTPException as StarletteHTTPException

from . import __version__
from .actions import ActionError, ActionRegistry
from .auth import AuthService, SessionContext
from .config import Settings, settings_from_path
from .control import ServiceControl
from .dashboard import DashboardService
from .db import Database
from .dispatcher import DispatcherService
from .docker import DockerControl
from .inspector import SystemInspector
from .notifications import (
    DeviceConnection,
    DeviceHub,
    NotificationError,
    NotificationService,
    notification_message,
)
from .opencode import RELAY_EVENT_TYPES, OpenCodeClient, OpenCodeError, build_opencode_client
from .session_watch import SessionWatcher
from .throttle import LoginThrottle

logger = logging.getLogger(__name__)

COOKIE_SESSION = "whisperrig_session"
COOKIE_CSRF = "whisperrig_csrf"
CSRF_HEADER = "x-csrf-token"
SESSION_ID_RE = re.compile(r"^ses_[A-Za-z0-9_-]{1,120}$")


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


class ActionRequestBody(BaseModel):
    action: str = Field(min_length=1, max_length=64)
    unit: str | None = Field(default=None, max_length=64)
    container: str | None = Field(default=None, max_length=128)


class ActionConfirmBody(BaseModel):
    confirmation_id: str = Field(min_length=1, max_length=128)
    word: str | None = Field(default=None, max_length=64)


class QuietHoursBody(BaseModel):
    enabled: bool
    start: str = Field(max_length=16)
    end: str = Field(max_length=16)


class NotificationSettingsBody(BaseModel):
    scope: Literal["user", "device"] = "user"
    categories: dict[str, bool] | None = None
    quiet_hours: QuietHoursBody | None = None


class OpenCodeModelRef(BaseModel):
    provider_id: str = Field(min_length=1, max_length=100)
    id: str = Field(min_length=1, max_length=200)


class OpenCodeSessionCreateRequest(BaseModel):
    project_id: str = Field(min_length=1, max_length=128)
    agent: str | None = Field(default=None, max_length=128)
    model: OpenCodeModelRef | None = None


class OpenCodePromptRequest(BaseModel):
    text: str = Field(min_length=1, max_length=50000)


class OpenCodeSettingsRequest(BaseModel):
    agent: str | None = Field(default=None, max_length=128)
    model: OpenCodeModelRef | None = None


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


def _ws_token(websocket: WebSocket) -> str | None:
    authorization = websocket.headers.get("authorization")
    if authorization is not None:
        scheme, _, value = authorization.partition(" ")
        if scheme.lower() != "bearer" or not value.strip():
            return None
        return value.strip()
    cookie = websocket.cookies.get(COOKIE_SESSION)
    if cookie:
        return cookie
    return None


def create_app(
    settings: Settings | None = None,
    *,
    password_hasher: PasswordHasher | None = None,
    dashboard: DashboardService | None = None,
    control: Any | None = None,
    docker: Any | None = None,
    dispatcher: Any | None = None,
    action_clock: Callable[[], float] | None = None,
    notification_clock: Callable[[], datetime] | None = None,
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
            app.state.watcher.stop()
            if monitor_task is not None:
                monitor_task.cancel()
                with contextlib.suppress(asyncio.CancelledError):
                    await monitor_task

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
    app.state.dashboard = dashboard or DashboardService(SystemInspector())
    app.state.control = control or ServiceControl()
    app.state.docker = docker or DockerControl()
    app.state.dispatcher = dispatcher or DispatcherService()
    app.state.hub = DeviceHub()
    app.state.notifications = NotificationService(db, clock=notification_clock)
    app.state.notifications.set_wake(app.state.hub.wake_device)
    app.state.actions = ActionRegistry(
        app.state.control,
        auth,
        docker=app.state.docker,
        dispatcher=app.state.dispatcher,
        ttl_seconds=settings.action_confirm_ttl_seconds,
        clock=action_clock or time.time,
    )
    app.state.opencode_factory = opencode_factory or _default_opencode_factory(settings)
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

    def require_csrf(request: Request, ctx: SessionContext) -> None:
        if ctx.auth_method != "cookie":
            return
        csrf_token = request.headers.get(CSRF_HEADER)
        if not csrf_token or not auth.verify_csrf(ctx.device["id"], csrf_token):
            raise ApiError(403, "csrf_failed", "Запрос отклонён проверкой CSRF")

    @app.exception_handler(ApiError)
    async def api_error_handler(_request: Request, exc: ApiError) -> JSONResponse:
        return _error_response(exc.status_code, exc.code, exc.message, exc.headers)

    @app.exception_handler(ActionError)
    async def action_error_handler(_request: Request, exc: ActionError) -> JSONResponse:
        return _error_response(exc.status_code, exc.code, exc.message)

    @app.exception_handler(NotificationError)
    async def notification_error_handler(_request: Request, exc: NotificationError) -> JSONResponse:
        return _error_response(exc.status_code, exc.code, exc.message)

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
        return {"items": items, "last_event_id": items[0]["id"] if items else None}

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
        return app.state.actions.confirm(
            ctx, payload.confirmation_id, payload.word, remote_addr=_client_ip(request)
        )

    @app.get("/api/v1/server/logs")
    def server_logs(
        ctx: AuthDep,
        request: Request,
        unit: str = Query(min_length=1, max_length=64),
        lines: int = Query(default=200, ge=1, le=1000),
    ) -> dict[str, Any]:
        return app.state.actions.read_logs(ctx, unit, lines, remote_addr=_client_ip(request))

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
    def dispatcher_status(_ctx: AuthDep) -> dict[str, Any]:
        return app.state.dispatcher.status()

    @app.get("/api/v1/dispatcher/logs")
    def dispatcher_logs(
        _ctx: AuthDep,
        limit: int = Query(default=100, ge=1, le=500),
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
            if not raw_last.isdigit():
                await websocket.accept()
                await websocket.close(code=4400, reason="invalid last_event_id")
                return
            cursor = int(raw_last)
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
        last_update = float("-inf")
        last_ping = loop.time()
        last_seen = loop.time()
        receiver = asyncio.create_task(websocket.receive_text())
        wake_waiter = asyncio.create_task(connection.queue.get())

        async def deliver_pending() -> None:
            nonlocal cursor
            pending = await run_in_threadpool(
                notifications_service.pending_deliveries, ctx.device["id"], cursor
            )
            for item in pending:
                await websocket.send_json(notification_message(item))
                await run_in_threadpool(notifications_service.mark_delivered, item["id"], ctx.device["id"])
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
                        await websocket.send_json(
                            {"type": "error", "message": "Не удалось собрать данные дашборда"}
                        )
                    else:
                        await websocket.send_json({"type": "dashboard", "data": data})
                    last_update = loop.time()
                if loop.time() - last_ping >= heartbeat:
                    await websocket.send_json({"type": "ping", "ts": int(time.time() * 1000)})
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
                    timeout=wait,
                    return_when=asyncio.FIRST_COMPLETED,
                )
                if not done:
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
                        await websocket.send_json({"type": "pong", "ts": int(time.time() * 1000)})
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
        if not text:
            raise ApiError(422, "validation_error", "Сообщение не может быть пустым")
        client = _opencode_client(ctx)
        _oc(lambda: client.send_prompt(session_id, text))
        return {"sent": True}

    @app.post("/api/v1/opencode/sessions/{session_id}/interrupt")
    def opencode_interrupt(session_id: str, request: Request, ctx: AuthDep) -> dict[str, Any]:
        require_csrf(request, ctx)
        session_id = _require_session_id(session_id)
        client = _opencode_client(ctx)
        return {"interrupted": _oc(lambda: client.interrupt_session(session_id))}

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
