from __future__ import annotations

import json
from typing import Any

import httpx
import pytest

from whisperrig.youtrack import YouTrackClient, YouTrackError, read_token_file

BOARD = {
    "id": "216-14",
    "name": "WhisperRig",
    "projects": [{"id": "0-11", "shortName": "WR", "name": "WhisperRig"}],
    "columnSettings": {
        "columns": [
            {"id": "217-2", "presentation": "Выполнено", "ordinal": 8, "isResolved": True},
            {"id": "217-1", "presentation": "Бэклог", "ordinal": 0, "isResolved": False},
            {"id": "217-3", "presentation": "Разработка", "ordinal": 2, "isResolved": False},
        ]
    },
}

ISSUE = {
    "id": "3-1",
    "idReadable": "WR-1",
    "summary": "Каркас",
    "description": "Описание задачи",
    "resolved": None,
    "created": 100,
    "updated": 200,
    "project": {"id": "0-11", "shortName": "WR", "name": "WhisperRig"},
    "reporter": {"id": "2-1", "login": "Kate", "fullName": "Kate"},
    "customFields": [
        {"name": "State", "value": {"name": "Разработка", "id": "175-1"}},
        {"name": "Assignee", "value": {"id": "2-1", "login": "Kate", "fullName": "Kate"}},
    ],
    "comments": [
        {"id": "4-2", "text": "Второй", "created": 200, "author": {"id": "2-1", "login": "Kate"}},
        {"id": "4-1", "text": "Первый", "created": 100, "author": {"id": "2-1", "login": "Kate"}},
    ],
    "tags": [
        {"id": "10-2", "name": "Проверка"},
        {"id": "10-1", "name": "Важно"},
    ],
}

ISSUE_LIST = {
    "id": "3-1",
    "idReadable": "WR-1",
    "summary": "Каркас",
    "resolved": None,
    "created": 100,
    "updated": 200,
    "project": {"id": "0-11", "shortName": "WR", "name": "WhisperRig"},
    "reporter": {"id": "2-1", "login": "Kate", "fullName": "Kate"},
    "customFields": ISSUE["customFields"],
}


def make_client(handler) -> tuple[YouTrackClient, list[httpx.Request]]:
    requests: list[httpx.Request] = []

    def wrapped(request: httpx.Request) -> httpx.Response:
        requests.append(request)
        return handler(request)

    http_client = httpx.Client(transport=httpx.MockTransport(wrapped))
    client = YouTrackClient("https://youtrack.example/", "super-secret-token", http_client=http_client)
    return client, requests


def test_boards_and_columns_sorted_by_ordinal():
    def handler(request: httpx.Request) -> httpx.Response:
        assert request.headers["Authorization"] == "Bearer super-secret-token"
        assert request.url.path == "/api/agiles"
        assert "columnSettings" in request.url.params["fields"]
        return httpx.Response(200, json=[BOARD])

    client, requests = make_client(handler)
    boards = client.list_boards()
    assert len(requests) == 1
    assert boards == [
        {
            "id": "216-14",
            "name": "WhisperRig",
            "projects": [{"id": "0-11", "short_name": "WR", "name": "WhisperRig"}],
            "columns": [
                {"id": "217-1", "name": "Бэклог", "ordinal": 0, "is_resolved": False},
                {"id": "217-3", "name": "Разработка", "ordinal": 2, "is_resolved": False},
                {"id": "217-2", "name": "Выполнено", "ordinal": 8, "is_resolved": True},
            ],
        }
    ]


def test_issue_list_detail_and_comments():
    def handler(request: httpx.Request) -> httpx.Response:
        if request.url.path == "/api/issues/WR-1":
            return httpx.Response(200, json=ISSUE)
        if request.url.path == "/api/issues":
            assert request.url.params["query"] == "project: WR"
            return httpx.Response(200, json=[ISSUE_LIST])
        raise AssertionError(request.url)

    client, _ = make_client(handler)
    issues = client.list_board_issues(["WR"])
    assert issues[0]["id_readable"] == "WR-1"
    assert issues[0]["state"] == "Разработка"
    assert issues[0]["assignee"]["login"] == "Kate"
    assert "comments" not in issues[0]

    issue = client.get_issue("WR-1")
    assert issue["description"] == "Описание задачи"
    assert issue["project"]["short_name"] == "WR"
    assert [comment["text"] for comment in issue["comments"]] == ["Первый", "Второй"]
    assert issue["comments"][0]["author"]["full_name"] == "Kate"
    assert issue["tags"] == [
        {"id": "10-1", "name": "Важно"},
        {"id": "10-2", "name": "Проверка"},
    ]


def test_update_issue_sends_only_requested_fields_and_refetches():
    state = {"summary": "Каркас", "state": "Разработка", "assignee": ISSUE["customFields"][1]["value"]}

    def handler(request: httpx.Request) -> httpx.Response:
        if request.method == "POST" and request.url.path == "/api/issues/WR-1":
            body = json.loads(request.content)
            if "summary" in body:
                state["summary"] = body["summary"]
            for field in body.get("customFields", []):
                if field["name"] == "State":
                    state["state"] = field["value"]["name"]
                if field["name"] == "Assignee":
                    state["assignee"] = field["value"]
            return httpx.Response(200, json={"id": "3-1"})
        if request.method == "GET" and request.url.path == "/api/issues/WR-1":
            issue = dict(ISSUE)
            issue["summary"] = state["summary"]
            issue["customFields"] = [
                {"name": "State", "value": {"name": state["state"]}},
                {"name": "Assignee", "value": state["assignee"]},
            ]
            return httpx.Response(200, json=issue)
        raise AssertionError(request.url)

    client, requests = make_client(handler)
    updated = client.update_issue("WR-1", summary="Новое имя", state="Выполнено", assignee_id=None)
    post = requests[0]
    body = json.loads(post.content)
    assert body == {
        "summary": "Новое имя",
        "customFields": [
            {"$type": "StateIssueCustomField", "name": "State", "value": {"name": "Выполнено"}},
            {"$type": "SingleUserIssueCustomField", "name": "Assignee", "value": None},
        ],
    }
    assert updated["summary"] == "Новое имя"
    assert updated["state"] == "Выполнено"
    assert updated["assignee"] is None
    assert requests[1].url.path == "/api/issues/WR-1"


def test_tags_list_add_remove():
    state = {"tags": [{"id": "10-1", "name": "Важно"}]}

    def handler(request: httpx.Request) -> httpx.Response:
        if request.method == "GET" and request.url.path == "/api/tags":
            assert request.url.params["fields"] == "id,name"
            return httpx.Response(
                200,
                json=[
                    {"id": "10-2", "name": "Проверка"},
                    {"id": "10-1", "name": "Важно"},
                ],
            )
        if request.method == "POST" and request.url.path == "/api/issues/WR-1/tags":
            body = json.loads(request.content)
            assert body == {"id": "10-2"}
            state["tags"].append({"id": "10-2", "name": "Проверка"})
            return httpx.Response(200, json={"id": "10-2", "name": "Проверка"})
        if request.method == "DELETE" and request.url.path == "/api/issues/WR-1/tags/10-2":
            state["tags"] = [tag for tag in state["tags"] if tag["id"] != "10-2"]
            return httpx.Response(200)
        if request.method == "GET" and request.url.path == "/api/issues/WR-1":
            return httpx.Response(200, json={**ISSUE, "tags": state["tags"]})
        raise AssertionError(f"{request.method} {request.url}")

    client, _ = make_client(handler)
    assert client.list_tags() == [
        {"id": "10-1", "name": "Важно"},
        {"id": "10-2", "name": "Проверка"},
    ]
    added = client.add_issue_tag("WR-1", "10-2")
    assert [tag["id"] for tag in added["tags"]] == ["10-1", "10-2"]
    removed = client.remove_issue_tag("WR-1", "10-2")
    assert [tag["id"] for tag in removed["tags"]] == ["10-1"]


def test_create_issue_comment_my_search_users():
    created_bodies: list[dict[str, Any]] = []

    def handler(request: httpx.Request) -> httpx.Response:
        if request.method == "POST" and request.url.path == "/api/issues":
            created_bodies.append(json.loads(request.content))
            return httpx.Response(200, json={"id": "3-99", "idReadable": "WR-99"})
        if request.method == "GET" and request.url.path == "/api/issues/WR-99":
            issue = dict(ISSUE)
            issue["idReadable"] = "WR-99"
            return httpx.Response(200, json=issue)
        if request.method == "POST" and request.url.path == "/api/issues/WR-1/comments":
            body = json.loads(request.content)
            return httpx.Response(
                200,
                json={
                    "id": "4-9",
                    "text": body["text"],
                    "created": 300,
                    "author": {"id": "2-1", "login": "Kate"},
                },
            )
        if request.method == "GET" and request.url.path == "/api/issues":
            assert request.url.params["query"] in {
                "Assignee: me #Unresolved",
                "WR-1",
            }
            return httpx.Response(200, json=[ISSUE_LIST])
        if request.method == "GET" and request.url.path == "/api/users":
            return httpx.Response(
                200,
                json=[
                    {"id": "2-1", "login": "Kate", "fullName": "Kate"},
                    {"id": "2-2", "login": "stepan", "fullName": "Степан Юрьевич"},
                ],
            )
        if request.method == "GET" and request.url.path == "/api/users/me":
            return httpx.Response(200, json={"id": "2-1", "login": "Kate", "fullName": "Kate"})
        raise AssertionError(f"{request.method} {request.url}")

    client, _ = make_client(handler)
    issue = client.create_issue(
        "0-11",
        "Тестовая задача",
        "Описание",
        state="Бэклог",
        assignee_id="2-1",
    )
    assert issue["id_readable"] == "WR-99"
    assert created_bodies[0] == {
        "project": {"id": "0-11"},
        "summary": "Тестовая задача",
        "description": "Описание",
        "customFields": [
            {"$type": "StateIssueCustomField", "name": "State", "value": {"name": "Бэклог"}},
            {"$type": "SingleUserIssueCustomField", "name": "Assignee", "value": {"id": "2-1"}},
        ],
    }

    comment = client.add_comment("WR-1", "Текст комментария")
    assert comment["text"] == "Текст комментария"
    assert comment["author"]["login"] == "Kate"

    assert client.my_issues()[0]["id_readable"] == "WR-1"
    assert client.search("WR-1")[0]["id_readable"] == "WR-1"
    assert [user["login"] for user in client.list_users()] == ["Kate", "stepan"]
    assert client.current_user()["id"] == "2-1"


def test_project_team_users_requests_project_team():
    def handler(request: httpx.Request) -> httpx.Response:
        assert request.url.path == "/api/admin/projects/0-11/team/users"
        assert request.url.params["fields"] == "id,login,fullName"
        assert request.url.params["$top"] == "100"
        return httpx.Response(
            200,
            json=[
                {"id": "2-1", "login": "kate", "fullName": "kate"},
                {"id": "2-2", "login": "stepan", "fullName": "Степан Юрьевич"},
            ],
        )

    client, requests = make_client(handler)
    users = client.project_team_users("0-11")
    assert len(requests) == 1
    assert users == [
        {"id": "2-1", "login": "kate", "full_name": "kate"},
        {"id": "2-2", "login": "stepan", "full_name": "Степан Юрьевич"},
    ]


def test_errors_map_without_leaking_token(caplog: pytest.LogCaptureFixture):
    token = "super-secret-token"

    def handler(request: httpx.Request) -> httpx.Response:
        if request.url.path.endswith("401"):
            return httpx.Response(401, json={"error": "Unauthorized"})
        if request.url.path.endswith("404"):
            return httpx.Response(404, json={"error": "Not Found"})
        if request.url.path.endswith("400"):
            return httpx.Response(400, json={"error_description": "bad field"})
        raise httpx.ConnectError("boom", request=request)

    client, _ = make_client(handler)
    with caplog.at_level("WARNING"):
        with pytest.raises(YouTrackError) as auth_error:
            client._request("GET", "/api/issues/401")
        assert auth_error.value.code == "auth_failed"
        assert token not in str(auth_error.value)

        with pytest.raises(YouTrackError) as not_found:
            client._request("GET", "/api/issues/404")
        assert not_found.value.code == "not_found"

        with pytest.raises(YouTrackError) as bad_request:
            client._request("GET", "/api/issues/400")
        assert bad_request.value.code == "bad_request"
        assert "bad field" in bad_request.value.message

        with pytest.raises(YouTrackError) as unavailable:
            client._request("GET", "/api/issues/500")
        assert unavailable.value.code == "unavailable"

    assert token not in caplog.text


def test_read_token_file(tmp_path):
    token_file = tmp_path / "token"
    token_file.write_text("  secret-value\n", encoding="utf-8")
    assert read_token_file(token_file) == "secret-value"

    with pytest.raises(YouTrackError) as missing:
        read_token_file(tmp_path / "missing")
    assert missing.value.code == "not_configured"

    empty = tmp_path / "empty"
    empty.write_text(" \n", encoding="utf-8")
    with pytest.raises(YouTrackError) as empty_error:
        read_token_file(empty)
    assert empty_error.value.code == "not_configured"
