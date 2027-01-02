package ru.whisperrig.data

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.HttpRequestData
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private class RecordedRequest(
    val method: HttpMethod,
    val path: String,
    val params: Map<String, String>,
    val auth: String?,
    val body: String,
)

private fun MockRequestHandleScope.respondJson(
    body: String,
    status: HttpStatusCode = HttpStatusCode.OK,
) = respond(
    content = body,
    status = status,
    headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
)

private fun requestBodyText(request: HttpRequestData): String =
    (request.body as? TextContent)?.text.orEmpty()

class LeadsRepositoryTest {
    @Test
    fun `repository sends url token params and bodies for every lead operation`() = runTest {
        val requests = mutableListOf<RecordedRequest>()
        val client = HttpClient(
            MockEngine { request ->
                val path = request.url.encodedPath
                val body = requestBodyText(request)
                requests += RecordedRequest(
                    method = request.method,
                    path = path,
                    params = request.url.parameters.entries().associate { it.key to it.value.first() },
                    auth = request.headers[HttpHeaders.Authorization],
                    body = body,
                )
                when {
                    request.method == HttpMethod.Get && path == "/api/v1/leads" -> respondJson(
                        WhisperRigJson.encodeToString(
                            LeadListDto.serializer(),
                            sampleLeadList(nextCursor = "c2", counts = mapOf("new" to 3)),
                        ),
                    )
                    request.method == HttpMethod.Get && path == "/api/v1/leads/board" -> respondJson(
                        WhisperRigJson.encodeToString(
                            LeadBoardDto.serializer(),
                            sampleLeadBoard(
                                columns = mapOf(
                                    "new" to LeadBoardColumnDto(
                                        items = listOf(sampleLead()),
                                        nextCursor = "col-next",
                                    ),
                                ),
                                counts = mapOf("new" to 1),
                            ),
                        ),
                    )
                    request.method == HttpMethod.Get && path == "/api/v1/leads/lead-1" -> respondJson(
                        leadDetailJson(sampleLeadDetail(lead = sampleLead(id = "lead-1"))),
                    )
                    request.method == HttpMethod.Patch && path == "/api/v1/leads/lead-1" -> respondJson(
                        leadDetailJson(
                            sampleLeadDetail(
                                lead = sampleLead(id = "lead-1", status = "done", revision = 4),
                                telegramSynced = false,
                                telegramError = "Telegram недоступен",
                            ),
                        ),
                    )
                    request.method == HttpMethod.Post && path == "/api/v1/leads/lead-1/notes" -> respondJson(
                        leadDetailJson(
                            sampleLeadDetail(
                                lead = sampleLead(id = "lead-1", notesCount = 1),
                                note = sampleLeadNote(leadId = "lead-1", text = "Новая заметка"),
                            ),
                        ),
                    )
                    request.method == HttpMethod.Patch && path == "/api/v1/leads/lead-1/notes/note-1" ->
                        respondJson(
                            leadDetailJson(
                                sampleLeadDetail(
                                    lead = sampleLead(id = "lead-1"),
                                    note = sampleLeadNote(id = "note-1", leadId = "lead-1", text = "Правка"),
                                ),
                            ),
                        )
                    request.method == HttpMethod.Delete && path == "/api/v1/leads/lead-1/notes/note-1" ->
                        respondJson(
                            leadDetailJson(
                                sampleLeadDetail(
                                    lead = sampleLead(id = "lead-1"),
                                    notes = emptyList(),
                                    deletedNoteId = "note-1",
                                ),
                            ),
                        )
                    request.method == HttpMethod.Delete && path == "/api/v1/leads/lead-1" -> respondJson(
                        WhisperRigJson.encodeToString(
                            LeadDeleteDto.serializer(),
                            LeadDeleteDto(
                                deleted = true,
                                id = "lead-1",
                                telegramSynced = false,
                                telegramError = "Telegram недоступен",
                            ),
                        ),
                    )
                    request.method == HttpMethod.Post && path == "/api/v1/leads/lead-1/telegram-sync" ->
                        respondJson(leadDetailJson(sampleLeadDetail(lead = sampleLead(id = "lead-1"))))
                    else -> respondJson("""{"error":{"code":"not_found","message":"Нет"}}""", HttpStatusCode.NotFound)
                }
            },
        )
        val auth = RepoFakeAuth()
        val repository = DefaultLeadsRepository(KtorWhisperRigApi(client, WhisperRigJson), auth)

        val list = repository.fetchList(
            LeadListRequest(
                status = "new",
                from = "2027-01-01T00:00:00Z",
                q = "  анна ",
                match = "prefix",
                limit = 20,
                cursor = "c1",
            ),
        )
        assertEquals(1, list.items.size)
        assertEquals("c2", list.nextCursor)
        val listRequest = requests.last()
        assertEquals(HttpMethod.Get, listRequest.method)
        assertEquals("Bearer tok-1", listRequest.auth)
        assertEquals("new", listRequest.params["status"])
        assertEquals("2027-01-01T00:00:00Z", listRequest.params["from"])
        assertEquals("анна", listRequest.params["q"])
        assertEquals("prefix", listRequest.params["match"])
        assertEquals("20", listRequest.params["limit"])
        assertEquals("c1", listRequest.params["cursor"])
        assertNull(listRequest.params["to"])

        repository.fetchList(LeadListRequest(q = " ", match = "contains", limit = 20))
        val plainRequest = requests.last()
        assertNull(plainRequest.params["q"])
        assertNull(plainRequest.params["match"])
        assertNull(plainRequest.params["status"])
        assertEquals("20", plainRequest.params["limit"])

        val board = repository.fetchBoard(from = "2027-01-01T00:00:00Z", q = "анна", match = "prefix")
        assertEquals("col-next", board.columns["new"]?.nextCursor)
        val boardRequest = requests.last()
        assertEquals("/api/v1/leads/board", boardRequest.path)
        assertEquals("2027-01-01T00:00:00Z", boardRequest.params["from"])
        assertEquals("анна", boardRequest.params["q"])
        assertEquals("prefix", boardRequest.params["match"])

        val detail = repository.fetchDetail("lead-1")
        assertEquals("lead-1", detail.lead.id)
        assertTrue(requests.last().path.endsWith("/api/v1/leads/lead-1"))

        val updated = repository.updateLead(
            "lead-1",
            3L,
            mapOf("name" to "Новое имя", "status" to "done"),
        )
        assertEquals("done", updated.lead.status)
        assertFalse(updated.telegramSynced)
        val patchRequest = requests.last()
        assertEquals(HttpMethod.Patch, patchRequest.method)
        val patchBody = WhisperRigJson.parseToJsonElement(patchRequest.body) as JsonObject
        assertEquals("3", patchBody["revision"]?.jsonPrimitive?.content)
        assertEquals("Новое имя", patchBody["name"]?.jsonPrimitive?.content)
        assertEquals("done", patchBody["status"]?.jsonPrimitive?.content)
        assertEquals(3, patchBody.size)

        val added = repository.addNote("lead-1", "Новая заметка")
        assertEquals("Новая заметка", added.note?.text)
        val addRequest = requests.last()
        assertEquals(HttpMethod.Post, addRequest.method)
        assertEquals("/api/v1/leads/lead-1/notes", addRequest.path)
        assertEquals(
            """{"text":"Новая заметка"}""",
            addRequest.body,
        )

        val edited = repository.updateNote("lead-1", "note-1", 2L, "Правка")
        assertEquals("Правка", edited.note?.text)
        val editRequest = requests.last()
        assertEquals(HttpMethod.Patch, editRequest.method)
        assertEquals("/api/v1/leads/lead-1/notes/note-1", editRequest.path)
        val editBody = WhisperRigJson.parseToJsonElement(editRequest.body) as JsonObject
        assertEquals("2", editBody["revision"]?.jsonPrimitive?.content)
        assertEquals("Правка", editBody["text"]?.jsonPrimitive?.content)

        val deletedNote = repository.deleteNote("lead-1", "note-1", 5L)
        assertEquals("note-1", deletedNote.deletedNoteId)
        val deleteNoteRequest = requests.last()
        assertEquals(HttpMethod.Delete, deleteNoteRequest.method)
        assertEquals("/api/v1/leads/lead-1/notes/note-1", deleteNoteRequest.path)
        assertEquals("5", deleteNoteRequest.params["revision"])

        val deletedLead = repository.deleteLead("lead-1")
        assertTrue(deletedLead.deleted)
        assertFalse(deletedLead.telegramSynced)
        assertEquals("Telegram недоступен", deletedLead.telegramError)
        val deleteLeadRequest = requests.last()
        assertEquals(HttpMethod.Delete, deleteLeadRequest.method)
        assertEquals("/api/v1/leads/lead-1", deleteLeadRequest.path)

        val synced = repository.syncTelegram("lead-1")
        assertTrue(synced.telegramSynced)
        val syncRequest = requests.last()
        assertEquals(HttpMethod.Post, syncRequest.method)
        assertEquals("/api/v1/leads/lead-1/telegram-sync", syncRequest.path)
    }

    @Test
    fun `repository maps 401 and missing token to unauthorized`() = runTest {
        val client = HttpClient(
            MockEngine {
                respondJson(
                    """{"error":{"code":"unauthorized","message":"Сессия истекла"}}""",
                    HttpStatusCode.Unauthorized,
                )
            },
        )
        val auth = RepoFakeAuth()
        val repository = DefaultLeadsRepository(KtorWhisperRigApi(client, WhisperRigJson), auth)

        val error = runCatching { repository.fetchDetail("lead-1") }.exceptionOrNull()
        assertTrue(error is UnauthorizedException)
        assertEquals("Сессия истекла", error?.message)

        auth.token = null
        val missing = runCatching { repository.fetchDetail("lead-1") }.exceptionOrNull()
        assertTrue(missing is UnauthorizedException)
    }

    @Test
    fun `409 conflict keeps raw payload for fresh detail parsing`() = runTest {
        val conflictJson = """
            {
              "error": {"code": "conflict", "message": "Заявка уже изменена"},
              "lead": {
                "id": "lead-1", "short_id": "L-1", "status": "done",
                "revision": 5, "name": "Свежее имя", "notes_count": 1
              },
              "notes": [{
                "id": "note-1", "lead_id": "lead-1", "text": "Свежий текст заметки",
                "author": "kate", "source": "web", "revision": 3,
                "timestamp_label": "02.01.2027 14:32", "created_at": "", "updated_at": ""
              }],
              "history": [],
              "telegram_synced": true
            }
        """.trimIndent()
        val client = HttpClient(
            MockEngine { request ->
                when {
                    request.method == HttpMethod.Patch -> respondJson(conflictJson, HttpStatusCode.Conflict)
                    else -> respondJson("""{"error":{"code":"not_found","message":"Нет"}}""", HttpStatusCode.NotFound)
                }
            },
        )
        val repository = DefaultLeadsRepository(
            KtorWhisperRigApi(client, WhisperRigJson),
            RepoFakeAuth(),
        )

        val leadError = runCatching {
            repository.updateLead("lead-1", 2L, mapOf("status" to "done"))
        }.exceptionOrNull() as ApiException
        assertEquals(409, leadError.status)
        assertEquals("conflict", leadError.code)
        assertEquals("Заявка уже изменена", leadError.message)
        assertNotNull(leadError.payload)
        val fresh = parseLeadDetailPayload(leadError.payload)
        assertEquals("Свежее имя", fresh?.lead?.name)
        assertEquals(5L, fresh?.lead?.revision)
        assertEquals("Свежий текст заметки", fresh?.notes?.single()?.text)

        val noteError = runCatching {
            repository.updateNote("lead-1", "note-1", 1L, "Мой текст")
        }.exceptionOrNull() as ApiException
        assertEquals(409, noteError.status)
        val freshNote = parseLeadDetailPayload(noteError.payload)
        assertEquals("Свежий текст заметки", freshNote?.note ?: freshNote?.notes?.single()?.text)
    }

    @Test
    fun `auth api me parses features and sends bearer token`() = runTest {
        var path: String? = null
        var auth: String? = null
        val client = HttpClient(
            MockEngine { request ->
                path = request.url.encodedPath
                auth = request.headers[HttpHeaders.Authorization]
                respondJson(
                    """{"user":{"id":1,"username":"kate"},"device":{"id":2},"features":{"leads":true}}""",
                )
            },
        ) {
            install(ContentNegotiation) { json(WhisperRigJson) }
        }
        val api = KtorAuthApi(client, WhisperRigJson)
        val me = api.me("https://example.test/", "tok-1")
        assertEquals("/api/v1/me", path)
        assertEquals("Bearer tok-1", auth)
        assertEquals("kate", me.user.username)
        assertTrue(me.features.leads)
    }
}
