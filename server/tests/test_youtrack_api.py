from __future__ import annotations

from dataclasses import replace
from pathlib import Path

import pytest
from fastapi.testclient import TestClient

from conftest import FAST_HASHER
from whisperrig.app import create_app
from whisperrig.config import settings_from_path
from whisperrig.youtrack import YouTrackError

BOARD_WR = {
    "id": "216-14",
    "name": "WhisperRig",
    "projects": [{"id": "0-11", "short_name": "WR", "name": "WhisperRig"}],
    "columns": [
        {"id": "217-1", "name": "Бэклог", "ordinal": 0, "is_resolved": False},
        {"id": "217-3", "name": "Разработка", "ordinal": 2, "is_resolved": False},
        {"id": "217-2", "name": "Выполнено", "ordinal": 8, "is_resolved": True},
    ],
}
BOARD_CCA = {
    "id": "216-2",
    "name": "causal-crisis-analysis",
    "projects": [{"id": "0-2", "short_name": "CCA", "name": "causal-crisis-analysis"}],
    "columns": [{"id": "217-9", "name": "Бэклог", "ordinal": 0, "is_resolved": False}],
}
ISSUE_SUMMARY = {
    "id": "3-1",
    "id_readable": "WR-1",
    "summary": "Каркас",
    "state": "Разработка",
    "assignee": {"id": "2-1", "login": "Kate", "full_name": "Kate"},
    "reporter": {"id": "2-1", "login": "Kate", "full_name": "Kate"},
    "project": {"id": "0-11", "short_name": "WR", "name": "WhisperRig"},
    "resolved": None,
    "created": 100,
    "updated": 200,
}
ISSUE_DETAIL = {
    **ISSUE_SUMMARY,
    "description": "Описание задачи",
    "tags": [{"id": "10-1", "name": "Важно"}],
    "comments": [
        {
            "id": "4-1",
            "text": "Первый",
            "created": 100,
            "author": {"id": "2-1", "login": "Kate", "full_name": "Kate"},
        }
    ],
}


class FakeYouTrack:
    def __init__(self, boards: list[dict], *, error: YouTrackError | None = None) -> None:
        self.boards = boards
        self.error = error
        self.issues = [ISSUE_SUMMARY]
        self.issue = ISSUE_DETAIL
        self.calls: list[tuple[str, tuple, dict]] = []

    def _maybe_error(self) -> None:
        if self.error is not None:
            raise self.error

    def list_boards(self):
        self._maybe_error()
        self.calls.append(("list_boards", (), {}))
        return self.boards

    def list_board_issues(self, short_names):
        self._maybe_error()
        self.calls.append(("list_board_issues", (short_names,), {}))
        return self.issues

    def get_issue(self, issue_id):
        self._maybe_error()
        self.calls.append(("get_issue", (issue_id,), {}))
        if issue_id not in {self.issue["id_readable"], self.issue["id"]}:
            raise YouTrackError("not_found", "Задача не найдена")
        return self.issue

    def update_issue(self, issue_id, **changes):
        self._maybe_error()
        self.calls.append(("update_issue", (issue_id,), changes))
        return {**self.issue, **{k: v for k, v in changes.items() if k != "assignee_id"}}

    def list_tags(self):
        self._maybe_error()
        self.calls.append(("list_tags", (), {}))
        return [
            {"id": "10-1", "name": "Важно"},
            {"id": "10-2", "name": "Проверка"},
        ]

    def add_issue_tag(self, issue_id, tag_id):
        self._maybe_error()
        self.calls.append(("add_issue_tag", (issue_id, tag_id), {}))
        tags = list(self.issue.get("tags", []))
        if tag_id == "10-2":
            tags.append({"id": "10-2", "name": "Проверка"})
        self.issue = {**self.issue, "tags": tags}
        return self.issue

    def remove_issue_tag(self, issue_id, tag_id):
        self._maybe_error()
        self.calls.append(("remove_issue_tag", (issue_id, tag_id), {}))
        self.issue = {
            **self.issue,
            "tags": [tag for tag in self.issue.get("tags", []) if tag["id"] != tag_id],
        }
        return self.issue

    def add_comment(self, issue_id, text):
        self._maybe_error()
        self.calls.append(("add_comment", (issue_id, text), {}))
        return {"id": "4-9", "text": text, "created": 300, "author": ISSUE_DETAIL["comments"][0]["author"]}

    def create_issue(self, project_id, summary, description="", *, state=None, assignee_id=None):
        self._maybe_error()
        self.calls.append(
            (
                "create_issue",
                (project_id, summary, description),
                {"state": state, "assignee_id": assignee_id},
            )
        )
        return {**self.issue, "id_readable": "WR-99", "summary": summary, "description": description}

    def my_issues(self):
        self._maybe_error()
        self.calls.append(("my_issues", (), {}))
        return [ISSUE_SUMMARY]

    def search(self, query):
        self._maybe_error()
        self.calls.append(("search", (query,), {}))
        return [ISSUE_SUMMARY]

    def list_users(self):
        self._maybe_error()
        self.calls.append(("list_users", (), {}))
        return [{"id": "2-1", "login": "Kate", "full_name": "Kate"}]

    def project_team_users(self, project_id):
        self._maybe_error()
        self.calls.append(("project_team_users", (project_id,), {}))
        return [{"id": "2-1", "login": "Kate", "full_name": "Kate"}]

    def current_user(self):
        self._maybe_error()
        self.calls.append(("current_user", (), {}))
        return {"id": "2-1", "login": "Kate", "full_name": "Kate"}


def _app(settings, clients: dict[str, FakeYouTrack]):
    app = create_app(
        settings,
        password_hasher=FAST_HASHER,
        youtrack_factory=lambda username: clients[username],
    )
    app.state.auth.create_user("kate", "correct-horse-battery")
    app.state.auth.create_user("stepan", "another-secret-password")
    return app


def _login(client: TestClient, username: str = "kate", password: str = "correct-horse-battery") -> str:
    response = client.post(
        "/api/v1/auth/login",
        json={"username": username, "password": password, "client": "web"},
    )
    assert response.status_code == 200
    return response.json()["csrf_token"]


def test_youtrack_endpoints_require_auth(settings, client):
    for method, path in [
        ("get", "/api/v1/youtrack/boards"),
        ("get", "/api/v1/youtrack/tags"),
        ("post", "/api/v1/youtrack/issues/WR-1/tags"),
        ("delete", "/api/v1/youtrack/issues/WR-1/tags/10-1"),
        ("get", "/api/v1/youtrack/my"),
        ("get", "/api/v1/youtrack/users"),
        ("get", "/api/v1/youtrack/projects/0-11/users"),
        ("get", "/api/v1/youtrack/search?q=WR"),
        ("post", "/api/v1/youtrack/issues"),
    ]:
        response = client.request(method, path)
        assert response.status_code == 401
        assert response.json()["error"]["code"] == "unauthorized"


def test_boards_visibility_depends_on_user_token(settings):
    clients = {"kate": FakeYouTrack([BOARD_WR]), "stepan": FakeYouTrack([BOARD_CCA])}
    app = _app(settings, clients)
    with TestClient(app) as kate_client, TestClient(app) as stepan_client:
        _login(kate_client)
        _login(stepan_client, "stepan", "another-secret-password")
        kate_boards = kate_client.get("/api/v1/youtrack/boards").json()["boards"]
        stepan_boards = stepan_client.get("/api/v1/youtrack/boards").json()["boards"]
    assert [board["name"] for board in kate_boards] == ["WhisperRig"]
    assert [board["name"] for board in stepan_boards] == ["causal-crisis-analysis"]
    assert clients["kate"].calls[-1][0] == "list_boards"
    assert clients["stepan"].calls[-1][0] == "list_boards"


def test_board_issues_issue_detail_and_csrf_update(settings):
    fake = FakeYouTrack([BOARD_WR])
    app = _app(settings, {"kate": fake, "stepan": FakeYouTrack([])})
    with TestClient(app) as client:
        csrf = _login(client)
        board_issues = client.get("/api/v1/youtrack/boards/216-14/issues")
        assert board_issues.status_code == 200
        body = board_issues.json()
        assert body["board"]["columns"][1]["name"] == "Разработка"
        assert body["issues"][0]["id_readable"] == "WR-1"
        assert fake.calls[-1] == ("list_board_issues", (["WR"],), {})

        missing_board = client.get("/api/v1/youtrack/boards/missing/issues")
        assert missing_board.status_code == 404
        assert missing_board.json()["error"]["code"] == "youtrack_board_not_found"

        issue = client.get("/api/v1/youtrack/issues/WR-1")
        assert issue.status_code == 200
        assert issue.json()["issue"]["description"] == "Описание задачи"
        assert issue.json()["issue"]["comments"][0]["text"] == "Первый"

        payload = {
            "summary": "Новое название",
            "description": "Новое описание",
            "state": "Выполнено",
            "assignee_id": "2-2",
        }
        without_csrf = client.patch("/api/v1/youtrack/issues/WR-1", json=payload)
        assert without_csrf.status_code == 403
        assert without_csrf.json()["error"]["code"] == "csrf_failed"

        updated = client.patch("/api/v1/youtrack/issues/WR-1", json=payload, headers={"X-CSRF-Token": csrf})
        assert updated.status_code == 200
        assert updated.json()["issue"]["state"] == "Выполнено"
        method, args, changes = fake.calls[-1]
        assert method == "update_issue"
        assert args == ("WR-1",)
        assert changes == {
            "summary": "Новое название",
            "description": "Новое описание",
            "state": "Выполнено",
            "assignee_id": "2-2",
        }

        unassign = client.patch(
            "/api/v1/youtrack/issues/WR-1",
            json={"assignee_id": None},
            headers={"X-CSRF-Token": csrf},
        )
        assert unassign.status_code == 200
        assert fake.calls[-1][2] == {"assignee_id": None}

        invalid = client.patch(
            "/api/v1/youtrack/issues/WR-1",
            json={"summary": "   "},
            headers={"X-CSRF-Token": csrf},
        )
        assert invalid.status_code == 422

        missing_issue = client.get("/api/v1/youtrack/issues/missing")
        assert missing_issue.status_code == 404


def test_comment_create_my_search_users_and_me(settings):
    fake = FakeYouTrack([BOARD_WR])
    app = _app(settings, {"kate": fake, "stepan": FakeYouTrack([])})
    with TestClient(app) as client:
        csrf = _login(client)
        comment = client.post(
            "/api/v1/youtrack/issues/WR-1/comments",
            json={"text": "  Комментарий  "},
            headers={"X-CSRF-Token": csrf},
        )
        assert comment.status_code == 201
        assert comment.json()["comment"]["text"] == "Комментарий"
        assert fake.calls[-1] == ("add_comment", ("WR-1", "Комментарий"), {})

        empty_comment = client.post(
            "/api/v1/youtrack/issues/WR-1/comments",
            json={"text": "   "},
            headers={"X-CSRF-Token": csrf},
        )
        assert empty_comment.status_code == 422

        forbidden = client.post(
            "/api/v1/youtrack/issues",
            json={"project_id": "0-99", "summary": "Задача", "description": "Текст"},
            headers={"X-CSRF-Token": csrf},
        )
        assert forbidden.status_code == 400
        assert forbidden.json()["error"]["code"] == "youtrack_project_not_allowed"

        created = client.post(
            "/api/v1/youtrack/issues",
            json={
                "project_id": "0-11",
                "summary": "  Тестовая задача  ",
                "description": "Что сделать",
                "state": "Бэклог",
                "assignee_id": "2-1",
            },
            headers={"X-CSRF-Token": csrf},
        )
        assert created.status_code == 201
        assert created.json()["issue"]["id_readable"] == "WR-99"
        method, args, kwargs = fake.calls[-1]
        assert method == "create_issue"
        assert args == ("0-11", "Тестовая задача", "Что сделать")
        assert kwargs == {"state": "Бэклог", "assignee_id": "2-1"}

        empty_summary = client.post(
            "/api/v1/youtrack/issues",
            json={"project_id": "0-11", "summary": "   "},
            headers={"X-CSRF-Token": csrf},
        )
        assert empty_summary.status_code == 422

        my_issues = client.get("/api/v1/youtrack/my")
        assert my_issues.status_code == 200
        assert my_issues.json()["issues"][0]["id_readable"] == "WR-1"

        search = client.get("/api/v1/youtrack/search", params={"q": " WR-1 "})
        assert search.status_code == 200
        assert search.json()["issues"][0]["id_readable"] == "WR-1"
        assert fake.calls[-1] == ("search", ("WR-1",), {})

        assert client.get("/api/v1/youtrack/search").status_code == 422
        assert client.get("/api/v1/youtrack/search", params={"q": "  "}).json() == {"issues": []}

        users = client.get("/api/v1/youtrack/users")
        assert users.status_code == 200
        assert users.json()["users"][0]["login"] == "Kate"
        team = client.get("/api/v1/youtrack/projects/0-11/users")
        assert team.status_code == 200
        assert team.json()["users"][0]["login"] == "Kate"
        assert fake.calls[-1] == ("project_team_users", ("0-11",), {})
        me = client.get("/api/v1/youtrack/me")
        assert me.json()["user"]["id"] == "2-1"


def test_tags_list_add_and_remove_with_csrf(settings):
    fake = FakeYouTrack([BOARD_WR])
    app = _app(settings, {"kate": fake, "stepan": FakeYouTrack([])})
    with TestClient(app) as client:
        csrf = _login(client)
        tags = client.get("/api/v1/youtrack/tags")
        assert tags.status_code == 200
        assert [tag["name"] for tag in tags.json()["tags"]] == ["Важно", "Проверка"]
        assert fake.calls[-1] == ("list_tags", (), {})

        without = client.post("/api/v1/youtrack/issues/WR-1/tags", json={"tag_id": "10-2"})
        assert without.status_code == 403
        assert without.json()["error"]["code"] == "csrf_failed"

        added = client.post(
            "/api/v1/youtrack/issues/WR-1/tags",
            json={"tag_id": "10-2"},
            headers={"X-CSRF-Token": csrf},
        )
        assert added.status_code == 200
        assert [tag["name"] for tag in added.json()["issue"]["tags"]] == ["Важно", "Проверка"]
        assert fake.calls[-1] == ("add_issue_tag", ("WR-1", "10-2"), {})

        removed_without = client.delete("/api/v1/youtrack/issues/WR-1/tags/10-2")
        assert removed_without.status_code == 403

        removed = client.delete(
            "/api/v1/youtrack/issues/WR-1/tags/10-2",
            headers={"X-CSRF-Token": csrf},
        )
        assert removed.status_code == 200
        assert [tag["name"] for tag in removed.json()["issue"]["tags"]] == ["Важно"]
        assert fake.calls[-1] == ("remove_issue_tag", ("WR-1", "10-2"), {})

        empty = client.post(
            "/api/v1/youtrack/issues/WR-1/tags",
            json={"tag_id": "   "},
            headers={"X-CSRF-Token": csrf},
        )
        assert empty.status_code == 422


def test_bearer_auth_can_update_without_csrf(settings):
    fake = FakeYouTrack([BOARD_WR])
    app = _app(settings, {"kate": fake, "stepan": FakeYouTrack([])})
    with TestClient(app) as client:
        login = client.post(
            "/api/v1/auth/login",
            json={"username": "kate", "password": "correct-horse-battery", "client": "android"},
        )
        token = login.json()["token"]
        response = client.patch(
            "/api/v1/youtrack/issues/WR-1",
            json={"state": "Код-ревью"},
            headers={"Authorization": f"Bearer {token}"},
        )
        assert response.status_code == 200
        assert fake.calls[-1][2] == {"state": "Код-ревью"}


@pytest.mark.parametrize(
    ("error", "status", "code"),
    [
        (YouTrackError("auth_failed", "Токен отклонён"), 502, "youtrack_auth_failed"),
        (YouTrackError("unavailable", "YouTrack недоступен"), 502, "youtrack_unavailable"),
        (YouTrackError("not_found", "Задача не найдена"), 404, "youtrack_not_found"),
        (YouTrackError("bad_request", "YouTrack отклонил запрос"), 400, "youtrack_bad_request"),
        (YouTrackError("not_configured", "Токен не настроен"), 503, "youtrack_not_configured"),
    ],
)
def test_youtrack_error_mapping(settings, error, status, code):
    app = _app(
        settings,
        {"kate": FakeYouTrack([], error=error), "stepan": FakeYouTrack([], error=error)},
    )
    with TestClient(app) as client:
        _login(client)
        response = client.get("/api/v1/youtrack/boards")
        assert response.status_code == status
        assert response.json()["error"]["code"] == code
        assert response.json()["error"]["message"] == error.message


def test_missing_token_file_returns_503(settings, tmp_path: Path):
    app_settings = replace(settings, youtrack_tokens={"kate": tmp_path / "missing-token"})
    app = create_app(app_settings, password_hasher=FAST_HASHER)
    app.state.auth.create_user("kate", "correct-horse-battery")
    with TestClient(app) as client:
        _login(client)
        response = client.get("/api/v1/youtrack/boards")
        assert response.status_code == 503
        assert response.json()["error"]["code"] == "youtrack_not_configured"
        assert "missing-token" not in response.text


def test_config_reads_youtrack_section(tmp_path: Path):
    config_path = tmp_path / "config.toml"
    config_path.write_text(
        "[youtrack]\n"
        'url = "https://yt.example/"\n'
        "[youtrack.tokens]\n"
        'kate = "/tmp/kate-token"\n'
        'stepan = "/tmp/stepan-token"\n',
        encoding="utf-8",
    )
    config_path.chmod(0o600)
    settings = settings_from_path(config_path)
    assert settings.youtrack_url == "https://yt.example"
    assert settings.youtrack_tokens == {
        "kate": Path("/tmp/kate-token"),
        "stepan": Path("/tmp/stepan-token"),
    }
