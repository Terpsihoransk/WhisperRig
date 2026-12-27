package ru.whisperrig.data

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class YouTrackModelsTest {
    @Test
    fun `parses boards with columns and projects`() {
        val json = """
            {
              "boards": [
                {
                  "id": "216-14",
                  "name": "WhisperRig",
                  "projects": [{"id": "0-11", "short_name": "WR", "name": "WhisperRig"}],
                  "columns": [
                    {"id": "217-1", "name": "Бэклог", "ordinal": 0, "is_resolved": false},
                    {"id": "217-2", "name": "Выполнено", "ordinal": 8, "is_resolved": true}
                  ]
                }
              ]
            }
        """.trimIndent()
        val response = WhisperRigJson.decodeFromString(YtBoardsResponseDto.serializer(), json)
        val board = response.boards.single()

        assertEquals("216-14", board.id)
        assertEquals("WhisperRig", board.name)
        assertEquals("WR", board.projects.single().shortName)
        assertEquals(listOf("Бэклог", "Выполнено"), board.columnNames())
        assertTrue(board.columns.last().isResolved)
    }

    @Test
    fun `parses issue detail with comments and assignee`() {
        val json = """
            {
              "issue": {
                "id": "3-1",
                "id_readable": "WR-1",
                "summary": "Каркас",
                "state": "Разработка",
                "assignee": {"id": "2-1", "login": "Alice", "full_name": "Alice"},
                "reporter": {"id": "2-1", "login": "Alice", "full_name": "Alice"},
                "project": {"id": "0-11", "short_name": "WR", "name": "WhisperRig"},
                "resolved": null,
                "created": 100,
                "updated": 200,
                "description": "Описание задачи",
                "comments": [
                  {
                    "id": "4-1",
                    "text": "Первый",
                    "created": 100,
                    "author": {"id": "2-1", "login": "Alice", "full_name": "Alice"}
                  }
                ]
              }
            }
        """.trimIndent()
        val issue = WhisperRigJson.decodeFromString(YtIssueResponseDto.serializer(), json).issue

        assertEquals("WR-1", issue.idReadable)
        assertEquals("Разработка", issue.state)
        assertEquals("Alice", issue.assignee?.displayName())
        assertEquals("Описание задачи", issue.description)
        assertEquals("Первый", issue.comments.single().text)
        assertEquals("WR-1", issue.apiId())
    }

    @Test
    fun `parses board issues my search users and comment`() {
        val boardResponse = WhisperRigJson.decodeFromString(
            YtBoardIssuesResponseDto.serializer(),
            """
            {
              "board": {"id": "216-14", "name": "WhisperRig", "projects": [], "columns": []},
              "issues": [
                {
                  "id": "3-1",
                  "id_readable": "WR-1",
                  "summary": "Каркас",
                  "state": "Бэклог",
                  "assignee": null,
                  "project": {"id": "0-11", "short_name": "WR", "name": "WhisperRig"},
                  "resolved": null,
                  "created": 100,
                  "updated": 200
                }
              ]
            }
            """.trimIndent(),
        )
        assertEquals("WR-1", boardResponse.issues.single().idReadable)
        assertNull(boardResponse.issues.single().assignee)
        assertEquals("216-14", boardResponse.board?.id)

        val issues = WhisperRigJson.decodeFromString(
            YtIssuesResponseDto.serializer(),
            """{"issues":[{"id":"3-1","id_readable":"WR-1","summary":"Каркас","state":"Бэклог"}]}""",
        )
        assertEquals("WR-1", issues.issues.single().idReadable)

        val users = WhisperRigJson.decodeFromString(
            YtUsersResponseDto.serializer(),
            """{"users":[{"id":"2-1","login":"Alice","full_name":"Alice"}]}""",
        )
        assertEquals("Alice", users.users.single().displayName())

        val me = WhisperRigJson.decodeFromString(
            YtMeResponseDto.serializer(),
            """{"user":{"id":"2-1","login":"Alice","full_name":"Alice"}}""",
        )
        assertEquals("2-1", me.user.id)

        val comment = WhisperRigJson.decodeFromString(
            YtCommentResponseDto.serializer(),
            """{"comment":{"id":"4-9","text":"Ответ","created":300,"author":null}}""",
        ).comment
        assertEquals("Ответ", comment.text)
        assertNull(comment.author)
    }

    @Test
    fun `update body sends only changed fields and clears assignee`() {
        val stateUpdate = YtIssueUpdate(state = "Выполнено")
        assertEquals(setOf("state"), stateUpdate.toJsonObject().keys)
        assertFalse(stateUpdate.toJsonObject().containsKey("assignee_id"))

        val clearAssignee = YtIssueUpdate(assigneeSpecified = true, assigneeId = null)
        assertFalse(clearAssignee.isEmpty())
        val body = clearAssignee.toJsonObject()
        assertEquals(setOf("assignee_id"), body.keys)
        assertEquals(JsonNull, body["assignee_id"])

        val assign = YtIssueUpdate(assigneeSpecified = true, assigneeId = "2-1")
        assertEquals("\"2-1\"", assign.toJsonObject()["assignee_id"].toString())
        assertTrue(YtIssueUpdate().isEmpty())

        val encodedBody = WhisperRigJson.encodeToString(JsonObject.serializer(), clearAssignee.toJsonObject())
        assertEquals("{\"assignee_id\":null}", encodedBody)
    }

    @Test
    fun `issue columns include current state when missing from board`() {
        val board = sampleYtBoard()
        val known = sampleYtIssue(state = "Разработка")
        assertEquals(listOf("Бэклог", "Разработка", "Выполнено"), youtrackColumnsForIssue(listOf(board), known))

        val missing = sampleYtIssue(state = "На проверке")
        assertEquals(
            listOf("Бэклог", "Разработка", "Выполнено", "На проверке"),
            youtrackColumnsForIssue(listOf(board), missing),
        )
        assertEquals(
            listOf("На проверке"),
            youtrackColumnsForIssue(emptyList(), missing),
        )
    }

    @Test
    fun `state tone distinguishes done active warn and neutral`() {
        assertEquals(YouTrackStateTone.Done, youtrackStateTone("Выполнено"))
        assertEquals(YouTrackStateTone.Done, youtrackStateTone("Любой", resolved = true))
        assertEquals(YouTrackStateTone.Active, youtrackStateTone("Разработка"))
        assertEquals(YouTrackStateTone.Active, youtrackStateTone("На проверке"))
        assertEquals(YouTrackStateTone.Active, youtrackStateTone("В работе"))
        assertEquals(YouTrackStateTone.Warn, youtrackStateTone("В очереди на разработку"))
        assertEquals(YouTrackStateTone.Neutral, youtrackStateTone(""))
    }
}
