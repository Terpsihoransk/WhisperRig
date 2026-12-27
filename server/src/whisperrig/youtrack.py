from __future__ import annotations

import logging
from pathlib import Path
from typing import Any
from urllib.parse import quote

import httpx

logger = logging.getLogger(__name__)

_UNSET: Any = object()

BOARD_FIELDS = (
    "id,name,projects(id,shortName,name),"
    "columnSettings(columns(id,presentation,ordinal,isResolved,field(id,name)))"
)
ISSUE_LIST_FIELDS = (
    "id,idReadable,summary,project(id,shortName,name),"
    "customFields(id,name,value(id,name,login,fullName)),"
    "reporter(id,login,fullName),resolved,created,updated,tags(id,name)"
)
ISSUE_DETAIL_FIELDS = (
    "id,idReadable,summary,description,project(id,shortName,name),"
    "customFields(id,name,value(id,name,login,fullName)),"
    "reporter(id,login,fullName),resolved,created,updated,tags(id,name),"
    "comments(id,text,created,author(id,login,fullName))"
)
USER_FIELDS = "id,login,fullName"
COMMENT_FIELDS = "id,text,created,author(id,login,fullName)"
TAG_FIELDS = "id,name"


class YouTrackError(Exception):
    """Ошибка обращения к YouTrack без раскрытия токена в тексте."""

    def __init__(self, code: str, message: str) -> None:
        super().__init__(message)
        self.code = code
        self.message = message


def _user(raw: Any) -> dict[str, str] | None:
    if not isinstance(raw, dict):
        return None
    login = raw.get("login")
    user_id = raw.get("id")
    if not login and not user_id:
        return None
    return {
        "id": str(user_id or ""),
        "login": str(login or ""),
        "full_name": str(raw.get("fullName") or raw.get("full_name") or login or ""),
    }


def _field_value(raw: dict[str, Any], name: str) -> Any:
    for custom_field in raw.get("customFields") or []:
        if custom_field.get("name") == name:
            value = custom_field.get("value")
            if isinstance(value, list):
                return value[0] if value else None
            return value
    return None


def _state(raw: dict[str, Any]) -> str:
    value = _field_value(raw, "State")
    if isinstance(value, dict):
        return str(value.get("name") or "")
    return str(value or "")


def _tags(raw: Any) -> list[dict[str, str]]:
    if not isinstance(raw, list):
        return []
    result: list[dict[str, str]] = []
    seen: set[str] = set()
    for item in raw:
        if not isinstance(item, dict):
            continue
        tag_id = str(item.get("id") or "")
        name = str(item.get("name") or "")
        key = tag_id or name
        if not key or key in seen:
            continue
        seen.add(key)
        result.append({"id": tag_id, "name": name})
    result.sort(key=lambda tag: tag["name"].lower())
    return result


def _normalize_comment(raw: Any) -> dict[str, Any]:
    if not isinstance(raw, dict):
        return {"id": "", "text": "", "created": None, "author": None}
    return {
        "id": str(raw.get("id") or ""),
        "text": str(raw.get("text") or ""),
        "created": raw.get("created"),
        "author": _user(raw.get("author")),
    }


def _normalize_issue(raw: dict[str, Any], *, include_comments: bool) -> dict[str, Any]:
    project_raw = raw.get("project") if isinstance(raw.get("project"), dict) else {}
    comments = []
    if include_comments:
        comments = [_normalize_comment(item) for item in raw.get("comments") or []]
        comments.sort(key=lambda item: (item["created"] is None, item["created"] or 0))
    result: dict[str, Any] = {
        "id": str(raw.get("id") or ""),
        "id_readable": str(raw.get("idReadable") or ""),
        "summary": str(raw.get("summary") or ""),
        "state": _state(raw),
        "assignee": _user(_field_value(raw, "Assignee")),
        "reporter": _user(raw.get("reporter")),
        "project": {
            "id": str(project_raw.get("id") or ""),
            "short_name": str(project_raw.get("shortName") or ""),
            "name": str(project_raw.get("name") or ""),
        },
        "resolved": raw.get("resolved"),
        "created": raw.get("created"),
        "updated": raw.get("updated"),
        "tags": _tags(raw.get("tags")),
    }
    if include_comments:
        result["description"] = str(raw.get("description") or "")
        result["comments"] = comments
    return result


def _normalize_board(raw: dict[str, Any]) -> dict[str, Any]:
    projects = [
        {
            "id": str(project.get("id") or ""),
            "short_name": str(project.get("shortName") or ""),
            "name": str(project.get("name") or ""),
        }
        for project in raw.get("projects") or []
        if isinstance(project, dict)
    ]
    columns_raw = (raw.get("columnSettings") or {}).get("columns") or []
    indexed = list(enumerate(item for item in columns_raw if isinstance(item, dict)))
    # YouTrack может вернуть колонки не в порядке ordinal, а канбан должен идти слева направо.
    indexed.sort(key=lambda pair: (pair[1].get("ordinal") is None, pair[1].get("ordinal") or 0, pair[0]))
    columns = [
        {
            "id": str(item.get("id") or ""),
            "name": str(item.get("presentation") or ""),
            "ordinal": item.get("ordinal"),
            "is_resolved": bool(item.get("isResolved")),
        }
        for _, item in indexed
        if item.get("presentation")
    ]
    return {
        "id": str(raw.get("id") or ""),
        "name": str(raw.get("name") or ""),
        "projects": projects,
        "columns": columns,
    }


def _error_description(response: httpx.Response) -> str:
    try:
        body = response.json()
    except ValueError:
        return ""
    if isinstance(body, dict):
        parts = [str(body.get(key) or "").strip() for key in ("error_description", "error")]
        return " ".join(part for part in parts if part)[:300]
    return ""


class YouTrackClient:
    def __init__(
        self,
        base_url: str,
        token: str,
        *,
        http_client: httpx.Client | None = None,
        timeout: float = 10.0,
    ) -> None:
        self._base_url = base_url.rstrip("/")
        self._token = token
        self._http_client = http_client
        self._timeout = timeout

    def _request(
        self,
        method: str,
        path: str,
        *,
        params: dict[str, Any] | None = None,
        json: dict[str, Any] | None = None,
    ) -> Any:
        url = f"{self._base_url}{path}"
        headers = {"Authorization": f"Bearer {self._token}", "Accept": "application/json"}
        try:
            if self._http_client is not None:
                response = self._http_client.request(
                    method, url, params=params, json=json, headers=headers, timeout=self._timeout
                )
            else:
                with httpx.Client(timeout=self._timeout) as http:
                    response = http.request(method, url, params=params, json=json, headers=headers)
        except httpx.HTTPError as exc:
            logger.warning("YouTrack недоступен: %s %s (%s)", method, path, type(exc).__name__)
            raise YouTrackError("unavailable", "YouTrack недоступен") from exc

        if response.status_code in (401, 403):
            logger.warning("YouTrack отклонил авторизацию: %s %s", method, path)
            raise YouTrackError("auth_failed", "YouTrack отклонил токен пользователя")
        if response.status_code == 404:
            raise YouTrackError("not_found", "Задача или доска не найдена в YouTrack")
        if response.status_code in (400, 422):
            description = _error_description(response)
            message = "YouTrack отклонил запрос"
            if description:
                message = f"{message}: {description}"
            raise YouTrackError("bad_request", message)
        if response.status_code >= 500:
            logger.warning("Ошибка YouTrack: %s %s -> %s", method, path, response.status_code)
            raise YouTrackError("unavailable", "YouTrack временно недоступен")
        if response.status_code >= 400:
            logger.warning("Ошибка YouTrack: %s %s -> %s", method, path, response.status_code)
            raise YouTrackError("upstream_error", f"YouTrack вернул ошибку {response.status_code}")
        if not response.content:
            return None
        try:
            return response.json()
        except ValueError as exc:
            logger.warning("Некорректный ответ YouTrack: %s %s", method, path)
            raise YouTrackError("bad_response", "Некорректный ответ YouTrack") from exc

    def current_user(self) -> dict[str, str]:
        data = self._request("GET", "/api/users/me", params={"fields": USER_FIELDS})
        user = _user(data)
        if user is None:
            raise YouTrackError("bad_response", "Некорректный ответ YouTrack")
        return user

    def list_users(self) -> list[dict[str, str]]:
        data = self._request("GET", "/api/users", params={"fields": USER_FIELDS, "$top": 100})
        if not isinstance(data, list):
            raise YouTrackError("bad_response", "Некорректный ответ YouTrack")
        return [user for item in data if (user := _user(item)) is not None]

    def project_team_users(self, project_id: str) -> list[dict[str, str]]:
        data = self._request(
            "GET",
            f"/api/admin/projects/{quote(project_id, safe='')}/team/users",
            params={"fields": USER_FIELDS, "$top": 100},
        )
        if not isinstance(data, list):
            raise YouTrackError("bad_response", "Некорректный ответ YouTrack")
        return [user for item in data if (user := _user(item)) is not None]

    def list_boards(self) -> list[dict[str, Any]]:
        data = self._request("GET", "/api/agiles", params={"fields": BOARD_FIELDS})
        if not isinstance(data, list):
            raise YouTrackError("bad_response", "Некорректный ответ YouTrack")
        return [_normalize_board(item) for item in data if isinstance(item, dict)]

    def _list_issues(self, query: str, *, top: int = 100) -> list[dict[str, Any]]:
        data = self._request(
            "GET",
            "/api/issues",
            params={"query": query, "fields": ISSUE_LIST_FIELDS, "$top": top},
        )
        if not isinstance(data, list):
            raise YouTrackError("bad_response", "Некорректный ответ YouTrack")
        return [_normalize_issue(item, include_comments=False) for item in data if isinstance(item, dict)]

    def list_board_issues(self, project_short_names: list[str]) -> list[dict[str, Any]]:
        issues: list[dict[str, Any]] = []
        seen: set[str] = set()
        for short_name in project_short_names:
            if not short_name:
                continue
            for issue in self._list_issues(f"project: {short_name}", top=500):
                key = issue["id"] or issue["id_readable"]
                if key and key not in seen:
                    seen.add(key)
                    issues.append(issue)
        return issues

    def get_issue(self, issue_id: str) -> dict[str, Any]:
        data = self._request(
            "GET",
            f"/api/issues/{quote(issue_id, safe='')}",
            params={"fields": ISSUE_DETAIL_FIELDS},
        )
        if not isinstance(data, dict):
            raise YouTrackError("bad_response", "Некорректный ответ YouTrack")
        return _normalize_issue(data, include_comments=True)

    def list_tags(self) -> list[dict[str, str]]:
        data = self._request("GET", "/api/tags", params={"fields": TAG_FIELDS, "$top": 100})
        if not isinstance(data, list):
            raise YouTrackError("bad_response", "Некорректный ответ YouTrack")
        return _tags(data)

    def add_issue_tag(self, issue_id: str, tag_id: str) -> dict[str, Any]:
        data = self._request(
            "POST",
            f"/api/issues/{quote(issue_id, safe='')}/tags",
            params={"fields": TAG_FIELDS},
            json={"id": tag_id},
        )
        if not isinstance(data, dict):
            raise YouTrackError("bad_response", "Некорректный ответ YouTrack")
        return self.get_issue(issue_id)

    def remove_issue_tag(self, issue_id: str, tag_id: str) -> dict[str, Any]:
        self._request(
            "DELETE",
            f"/api/issues/{quote(issue_id, safe='')}/tags/{quote(tag_id, safe='')}",
        )
        return self.get_issue(issue_id)

    def update_issue(
        self,
        issue_id: str,
        *,
        summary: Any = _UNSET,
        description: Any = _UNSET,
        state: Any = _UNSET,
        assignee_id: Any = _UNSET,
    ) -> dict[str, Any]:
        body: dict[str, Any] = {}
        if summary is not _UNSET:
            body["summary"] = summary
        if description is not _UNSET:
            body["description"] = description
        custom_fields: list[dict[str, Any]] = []
        if state is not _UNSET:
            custom_fields.append(
                {
                    "$type": "StateIssueCustomField",
                    "name": "State",
                    "value": {"name": state},
                }
            )
        if assignee_id is not _UNSET:
            custom_fields.append(
                {
                    "$type": "SingleUserIssueCustomField",
                    "name": "Assignee",
                    "value": {"id": assignee_id} if assignee_id else None,
                }
            )
        if custom_fields:
            body["customFields"] = custom_fields
        self._request(
            "POST",
            f"/api/issues/{quote(issue_id, safe='')}",
            params={"fields": "id"},
            json=body,
        )
        return self.get_issue(issue_id)

    def add_comment(self, issue_id: str, text: str) -> dict[str, Any]:
        data = self._request(
            "POST",
            f"/api/issues/{quote(issue_id, safe='')}/comments",
            params={"fields": COMMENT_FIELDS},
            json={"text": text},
        )
        return _normalize_comment(data)

    def create_issue(
        self,
        project_id: str,
        summary: str,
        description: str = "",
        *,
        state: str | None = None,
        assignee_id: str | None = None,
    ) -> dict[str, Any]:
        body: dict[str, Any] = {"project": {"id": project_id}, "summary": summary}
        if description:
            body["description"] = description
        custom_fields: list[dict[str, Any]] = []
        if state:
            custom_fields.append(
                {
                    "$type": "StateIssueCustomField",
                    "name": "State",
                    "value": {"name": state},
                }
            )
        if assignee_id:
            custom_fields.append(
                {
                    "$type": "SingleUserIssueCustomField",
                    "name": "Assignee",
                    "value": {"id": assignee_id},
                }
            )
        if custom_fields:
            body["customFields"] = custom_fields
        created = self._request(
            "POST",
            "/api/issues",
            params={"fields": "id,idReadable"},
            json=body,
        )
        if not isinstance(created, dict) or not created.get("idReadable"):
            raise YouTrackError("bad_response", "Некорректный ответ YouTrack")
        return self.get_issue(str(created["idReadable"]))

    def my_issues(self) -> list[dict[str, Any]]:
        return self._list_issues("Assignee: me #Unresolved", top=100)

    def search(self, query: str) -> list[dict[str, Any]]:
        return self._list_issues(query, top=50)


def read_token_file(path: Path) -> str:
    try:
        token = path.expanduser().read_text(encoding="utf-8").strip()
    except OSError as exc:
        raise YouTrackError("not_configured", "Токен YouTrack для пользователя не настроен") from exc
    if not token:
        raise YouTrackError("not_configured", "Токен YouTrack для пользователя не настроен")
    return token


def build_youtrack_client(base_url: str, token_path: Path) -> YouTrackClient:
    return YouTrackClient(base_url, read_token_file(token_path))
