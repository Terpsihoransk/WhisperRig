package ru.whisperrig.data

import kotlinx.serialization.encodeToString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenCodeModelsTest {
    @Test
    fun `projects response follows backend contract`() {
        val raw = """
            {"username":"kate","port":49374,"projects":[
              {"id":"prj-1","name":"WhisperRig","canonical":"/home/user/WhisperRig"}
            ]}
        """.trimIndent()

        val parsed = WhisperRigJson.decodeFromString(
            OcProjectsResponseDto.serializer(),
            raw,
        )

        assertEquals("kate", parsed.username)
        assertEquals(49374, parsed.port)
        assertEquals("prj-1", parsed.projects.single().id)
        assertEquals("/home/user/WhisperRig", parsed.projects.single().canonical)
    }

    @Test
    fun `sessions response with busy model and subscription flag`() {
        val raw = """
            {"sessions":[{
              "id":"ses_abc","project_id":"prj-1","title":"","agent":null,
              "model":{"id":"m-1","provider_id":"p-1"},
              "created":1798313918110,"updated":1798313920000,
              "busy":true,"outcome":null,"subscribed":true
            }]}
        """.trimIndent()

        val parsed = WhisperRigJson.decodeFromString(OcSessionsResponseDto.serializer(), raw)

        val session = parsed.sessions.single()
        assertEquals("ses_abc", session.id)
        assertEquals("prj-1", session.projectId)
        assertEquals("", session.title)
        assertNull(session.agent)
        assertEquals(OcModelRefDto("p-1", "m-1"), session.model)
        assertTrue(session.busy)
        assertTrue(session.subscribed)
    }

    @Test
    fun `messages response parses users assistants idle and attachments`() {
        val raw = """
            {"messages":[
              {"id":"msg_1","role":"user","text":"Привет","created":100,
               "attachments":[{"name":"probe.txt","mime":"text/plain","size":27}]},
              {"id":"msg_2","role":"assistant","text":"ок","created":200,
               "agent":"kate-developer","model":"m-1","finish":"stop","tools":["bash"]},
              {"id":"msg_3","role":"idle","outcome":"succeeded","created":300,"error":null},
              {"id":"msg_4","role":"idle","outcome":"failed","created":301,"error":"boom"}
            ]}
        """.trimIndent()

        val parsed = WhisperRigJson.decodeFromString(OcMessagesResponseDto.serializer(), raw)

        assertEquals(4, parsed.messages.size)
        val user = parsed.messages[0]
        assertEquals("probe.txt", user.attachments.single().name)
        assertEquals(27L, user.attachments.single().size)
        val assistant = parsed.messages[1]
        assertEquals("kate-developer", assistant.agent)
        assertEquals(listOf("bash"), assistant.tools)
        assertEquals("succeeded", parsed.messages[2].outcome)
        assertEquals("boom", parsed.messages[3].error)
    }

    @Test
    fun `permissions agents and models contracts parse`() {
        val permission = WhisperRigJson.decodeFromString(
            OcPermissionsResponseDto.serializer(),
            """{"permissions":[{"id":"per_1","session_id":"ses_abc","action":"shell",
               "resources":["systemctl status x"],"message":null}]}""",
        ).permissions.single()
        assertEquals("per_1", permission.id)
        assertEquals("ses_abc", permission.sessionId)
        assertEquals("shell", permission.action)
        assertEquals(listOf("systemctl status x"), permission.resources)
        assertNull(permission.message)

        val agent = WhisperRigJson.decodeFromString(
            OcAgentsResponseDto.serializer(),
            """{"agents":[{"id":"kate-developer","name":"Developer","mode":"primary","description":""}]}""",
        ).agents.single()
        assertEquals("kate-developer", agent.id)
        assertEquals("Developer", agent.name)

        val model = WhisperRigJson.decodeFromString(
            OcModelsResponseDto.serializer(),
            """{"models":[{"id":"m-1","provider_id":"p-1","name":"Model One"}]}""",
        ).models.single()
        assertEquals("p-1", model.providerId)
        assertEquals("m-1", model.id)
    }

    @Test
    fun `request bodies omit defaults and null fields`() {
        val create = WhisperRigJson.encodeToString(
            OcSessionCreateBody(
                projectId = "prj-1",
                agent = "kate-developer",
                model = OcModelRefDto("p-1", "m-1"),
            ),
        )
        assertTrue(create.contains("\"project_id\":\"prj-1\""))
        assertTrue(create.contains("\"provider_id\":\"p-1\""))
        assertTrue(create.contains("\"agent\":\"kate-developer\""))

        val settings = WhisperRigJson.encodeToString(
            OcSessionSettingsBody(agent = "kate-developer"),
        )
        assertTrue(settings.contains("\"agent\":\"kate-developer\""))
        assertFalseContains(settings, "model")

        val prompt = WhisperRigJson.encodeToString(
            OcPromptBody(
                text = "",
                attachments = listOf(OcPromptAttachmentBody("probe.txt", "text/plain", "YWJj")),
            ),
        )
        assertTrue(prompt.contains("\"attachments\":[{\"name\":\"probe.txt\""))
        assertTrue(prompt.contains("\"mime\":\"text/plain\""))
        assertTrue(prompt.contains("\"data\":\"YWJj\""))
    }

    private fun assertFalseContains(text: String, needle: String) {
        assertTrue("Ожидалось отсутствие $needle в $text", !text.contains(needle))
    }

    @Test
    fun `mime resolution prefers declared type and falls back to extension`() {
        assertEquals("text/plain", ocMimeFor("probe.txt", "text/plain; charset=utf-8"))
        assertEquals("image/jpeg", ocMimeFor("photo.JPG", null))
        assertEquals("image/jpeg", ocMimeFor("photo.jpeg", "application/octet-stream"))
        assertEquals("application/pdf", ocMimeFor("doc.pdf", "application/pdf"))
        assertEquals("", ocMimeFor("archive.zip", null))
    }

    @Test
    fun `attachment validation mirrors backend limits`() {
        val valid = OcAttachmentDraft("probe.txt", "text/plain", 27, "YWJj")
        assertNull(validateOcAttachment(valid, existingCount = 0, existingTotalBytes = 0))

        val unsupported = validateOcAttachment(
            valid.copy(name = "run.exe", mime = "application/x-msdownload"),
            existingCount = 0,
            existingTotalBytes = 0,
        )
        assertEquals(OcAttachmentError.UnsupportedType("run.exe"), unsupported)

        assertEquals(
            OcAttachmentError.Empty("probe.txt"),
            validateOcAttachment(valid.copy(size = 0), 0, 0),
        )
        assertEquals(
            OcAttachmentError.TooLarge("probe.txt"),
            validateOcAttachment(
                valid.copy(size = OC_MAX_ATTACHMENT_BYTES + 1),
                0,
                0,
            ),
        )
        assertEquals(
            OcAttachmentError.TooMany,
            validateOcAttachment(valid, OC_MAX_ATTACHMENTS, 0),
        )
        assertEquals(
            OcAttachmentError.TotalTooLarge,
            validateOcAttachment(
                valid.copy(size = OC_MAX_ATTACHMENT_BYTES),
                2,
                OC_MAX_ATTACHMENT_BYTES + 1,
            ),
        )
    }

    @Test
    fun `attachment normalization trims name and mime`() {
        val normalized = normalizeOcAttachment(
            OcAttachmentDraft("  probe.txt  ", "Text/Plain; charset=utf-8", 5, "YWJj"),
        )
        assertEquals("probe.txt", normalized.name)
        assertEquals("text/plain", normalized.mime)
        assertEquals(
            "файл",
            normalizeOcAttachment(OcAttachmentDraft("  ", "text/plain", 1, "YQ==")).name,
        )
    }

    @Test
    fun `attachment size formatting and server time formatting`() {
        assertEquals("27 Б", formatOcAttachmentSize(27))
        assertEquals("2 КБ", formatOcAttachmentSize(2048))
        assertEquals("118 КБ", formatOcAttachmentSize(121317))
        assertEquals("1,5 МБ", formatOcAttachmentSize(1536L * 1024L))
        assertEquals("07:00", formatOcClock(0))
        assertEquals("", formatOcClock(null))
        assertEquals("01.01 07:00", formatOcTimestamp(0))
    }

    @Test
    fun `visible messages hide succeeded idle and empty assistant replies`() {
        val messages = listOf(
            OcMessageDto(id = "1", role = "user", text = "", attachments = listOf(OcAttachmentDto("a.txt"))),
            OcMessageDto(id = "2", role = "assistant", text = "  ", tools = emptyList()),
            OcMessageDto(id = "3", role = "assistant", text = "", tools = listOf("bash")),
            OcMessageDto(id = "4", role = "assistant", text = "Готово"),
            OcMessageDto(id = "5", role = "idle", outcome = "succeeded"),
            OcMessageDto(id = "6", role = "idle", outcome = "interrupted"),
            OcMessageDto(id = "7", role = "idle", outcome = "failed", error = "boom"),
        )

        assertEquals(listOf("1", "3", "4", "6", "7"), visibleOcMessages(messages).map { it.id })
    }

    @Test
    fun `idle status distinguishes interrupted error and failure`() {
        assertEquals(
            OcIdleStatus.Interrupted,
            ocIdleStatus(OcMessageDto(role = "idle", outcome = "interrupted")),
        )
        assertEquals(
            OcIdleStatus.Error,
            ocIdleStatus(OcMessageDto(role = "idle", outcome = "failed", error = "boom")),
        )
        assertEquals(
            OcIdleStatus.Failed,
            ocIdleStatus(OcMessageDto(role = "idle", outcome = "failed")),
        )
    }

    @Test
    fun `chat status reports busy done interrupted and error for announcements`() {
        val assistant = OcMessageDto(id = "a", role = "assistant", text = "Готово")
        val user = OcMessageDto(id = "u", role = "user", text = "Вопрос")

        assertEquals(OcChatStatus.Idle, ocChatStatus(busy = false, streamError = null, messages = emptyList()))
        assertEquals(
            OcChatStatus.Busy,
            ocChatStatus(
                busy = true,
                streamError = "сбой",
                messages = listOf(OcMessageDto(role = "idle", outcome = "failed", error = "boom")),
            ),
        )
        assertEquals(
            OcChatStatus.Error,
            ocChatStatus(busy = false, streamError = "сеть", messages = listOf(assistant)),
        )
        assertEquals(
            OcChatStatus.Idle,
            ocChatStatus(busy = false, streamError = null, messages = listOf(user)),
        )
        assertEquals(
            OcChatStatus.Idle,
            ocChatStatus(busy = false, streamError = null, messages = listOf(user, assistant)),
        )
        assertEquals(
            OcChatStatus.Done,
            ocChatStatus(
                busy = false,
                streamError = null,
                messages = listOf(user, assistant),
                replyReady = true,
            ),
        )
        assertEquals(
            OcChatStatus.Interrupted,
            ocChatStatus(
                busy = false,
                streamError = null,
                messages = listOf(
                    assistant,
                    OcMessageDto(role = "idle", outcome = "interrupted"),
                ),
            ),
        )
        assertEquals(
            OcChatStatus.Error,
            ocChatStatus(
                busy = false,
                streamError = null,
                messages = listOf(
                    assistant,
                    OcMessageDto(role = "idle", outcome = "failed", error = "boom"),
                ),
            ),
        )
        assertEquals(
            OcChatStatus.Done,
            ocChatStatus(
                busy = false,
                streamError = null,
                messages = listOf(assistant, OcMessageDto(role = "idle", outcome = "succeeded")),
                replyReady = true,
            ),
        )
    }
}
