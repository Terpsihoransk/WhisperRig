import logging
from collections.abc import Callable
from pathlib import Path
from typing import Annotated, Any, Literal

from argon2 import PasswordHasher
from fastapi import Depends, FastAPI, Query, Request
from fastapi.exceptions import RequestValidationError
from fastapi.responses import FileResponse, JSONResponse, Response
from pydantic import BaseModel, Field
from starlette.exceptions import HTTPException as StarletteHTTPException

from . import __version__
from .auth import AuthService, SessionContext
from .config import Settings, settings_from_path
from .db import Database
from .throttle import LoginThrottle
from .youtrack import YouTrackClient, YouTrackError, build_youtrack_client

logger = logging.getLogger(__name__)

COOKIE_SESSION = "whisperrig_session"
COOKIE_CSRF = "whisperrig_csrf"
CSRF_HEADER = "x-csrf-token"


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


class YouTrackIssueUpdateRequest(BaseModel):
    summary: str | None = Field(default=None, min_length=1, max_length=255)
    description: str | None = Field(default=None, max_length=50000)
    state: str | None = Field(default=None, min_length=1, max_length=100)
    assignee_id: str | None = Field(default=None, max_length=64)


class YouTrackCommentRequest(BaseModel):
    text: str = Field(min_length=1, max_length=10000)


class YouTrackIssueCreateRequest(BaseModel):
    project_id: str = Field(min_length=1, max_length=64)
    summary: str = Field(min_length=1, max_length=255)
    description: str = Field(default="", max_length=50000)
    state: str | None = Field(default=None, min_length=1, max_length=100)
    assignee_id: str | None = Field(default=None, max_length=64)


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


def _default_youtrack_factory(settings: Settings) -> Callable[[str], YouTrackClient]:
    def factory(username: str) -> YouTrackClient:
        token_path = settings.youtrack_tokens.get(username)
        if token_path is None:
            raise YouTrackError("not_configured", "Токен YouTrack для пользователя не настроен")
        return build_youtrack_client(settings.youtrack_url, token_path)

    return factory


def create_app(
    settings: Settings | None = None,
    *,
    password_hasher: PasswordHasher | None = None,
    youtrack_factory: Callable[[str], YouTrackClient] | None = None,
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
    app.state.youtrack_factory = youtrack_factory or _default_youtrack_factory(settings)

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

    @app.get("/api/v1/youtrack/me")
    def youtrack_me(ctx: AuthDep) -> dict[str, Any]:
        client = _youtrack_client(ctx)
        return {"user": _yt(client.current_user)}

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
