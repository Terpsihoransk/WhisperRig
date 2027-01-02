package ru.whisperrig.data

import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationModelsTest {
    @Test
    fun `parses server notification frame with data and target section`() {
        val raw = """
            {"type":"notification","id":42,"category":"service","kind":"alert",
             "title":"Сервис недоступен","body":"Джарвис (jarvis-voice.service): состояние: failed",
             "data":{"section":"server","unit":"jarvis-voice.service"},
             "created_at":"2026-12-27T01:07:00+00:00"}
        """.trimIndent()

        val parsed = parseNotificationFrame(raw)

        assertTrue(parsed is ParsedNotificationFrame.Event)
        val item = (parsed as ParsedNotificationFrame.Event).item
        assertEquals(42L, item.id)
        assertEquals("service", item.category)
        assertEquals("alert", item.kind)
        assertEquals("Сервис недоступен", item.title)
        assertEquals("Джарвис (jarvis-voice.service): состояние: failed", item.body)
        assertEquals("2026-12-27T01:07:00+00:00", item.createdAt)
        assertEquals(JsonPrimitive("jarvis-voice.service"), item.data["unit"])
        assertEquals(NotificationSection.SERVER, item.targetSection())
    }

    @Test
    fun `parses ping as heartbeat and ignores other frames`() {
        assertEquals(ParsedNotificationFrame.Heartbeat, parseNotificationFrame("""{"type":"ping","ts":1}"""))
        assertEquals(ParsedNotificationFrame.Ignored, parseNotificationFrame("""{"type":"pong"}"""))
        assertEquals(ParsedNotificationFrame.Ignored, parseNotificationFrame("""{"type":"dashboard","data":{}}"""))
        assertEquals(ParsedNotificationFrame.Ignored, parseNotificationFrame("не json"))
        assertEquals(ParsedNotificationFrame.Ignored, parseNotificationFrame("""{"type":"notification","id":"bad"}"""))
    }

    @Test
    fun `maps all server categories to distinct channels`() {
        val keys = listOf(
            "opencode_reply",
            "service",
            "dispatcher",
            "agent_job",
            "backup",
            "subscription",
            "jarvis",
        )
        val channels = keys.map { NotificationCategory.fromKey(it) }
        assertEquals(keys, channels.map { it.key })
        assertEquals(keys.size, channels.map { it.channelId }.toSet().size)
        assertEquals(NotificationCategory.SERVICE, NotificationCategory.fromKey("unknown"))
        assertEquals(NotificationCategory.SERVICE, NotificationCategory.fromKey(null))
    }

    @Test
    fun `target section prefers explicit data and falls back to category`() {
        fun item(category: String, section: String? = null) = NotificationItem(
            id = 1,
            category = category,
            data = if (section == null) emptyMap() else mapOf("section" to JsonPrimitive(section)),
        )

        assertEquals(NotificationSection.DOCKER, item("service", "docker").targetSection())
        assertEquals(NotificationSection.OPENCODE, item("service", "opencode").targetSection())
        assertEquals(NotificationSection.DASHBOARD, item("dispatcher", "dashboard").targetSection())
        assertEquals(NotificationSection.OPENCODE, item("opencode_reply").targetSection())
        assertEquals(NotificationSection.DISPATCHER, item("dispatcher").targetSection())
        assertEquals(NotificationSection.DISPATCHER, item("agent_job").targetSection())
        assertEquals(NotificationSection.SERVER, item("service").targetSection())
        assertEquals(NotificationSection.SERVER, item("backup").targetSection())
        assertEquals(NotificationSection.SERVER, item("subscription").targetSection())
        assertEquals(NotificationSection.JARVIS, item("jarvis").targetSection())
        assertEquals(NotificationSection.SERVER, item("unknown").targetSection())
        assertNull(NotificationSection.fromKey("nope"))
    }

    @Test
    fun `parses call event and call_state frame`() {
        val rawCall = """
            {"type":"notification","id":77,"category":"call","kind":"alert","severity":"critical",
             "title":"Входящий вызов","body":"Стёпа, Катя просит, чтобы ты взял трубку.",
             "data":{"call_id":5,"from":"kate","to":"stepan",
                     "phrase":"Стёпа, Катя просит, чтобы ты взял трубку.",
                     "expires_at":"2027-01-02T12:01:30+00:00","has_audio":true},
             "created_at":"2027-01-02T12:00:00+00:00"}
        """.trimIndent()
        val parsed = parseNotificationFrame(rawCall)
        assertTrue(parsed is ParsedNotificationFrame.Event)
        val item = (parsed as ParsedNotificationFrame.Event).item
        assertEquals(NotificationCategory.CALL, NotificationCategory.fromKey(item.category))
        assertEquals(NotificationSection.DASHBOARD, item.targetSection())
        val call = item.asIncomingCall()
        assertTrue(call != null)
        assertEquals(5L, call?.callId)
        assertEquals("kate", call?.from)
        assertEquals("stepan", call?.to)
        assertEquals("Стёпа, Катя просит, чтобы ты взял трубку.", call?.phrase)
        assertEquals("Катя", call?.callerName)
        assertEquals("Стёпа", call?.calleeName)
        assertEquals(1_798_891_290_000L, call?.expiresAtMillis)
        assertEquals(true, call?.hasAudio)
        // Сервер отдаёт Z, старые/внешние значения могут прийти с +00:00 — оба формата годятся.
        assertEquals(1_798_891_290_000L, callExpiresAtMillis("2027-01-02T12:01:30Z"))
        assertEquals(1_798_891_290_000L, callExpiresAtMillis("2027-01-02T12:01:30+00:00"))
        assertEquals(1_798_891_290_000L, callExpiresAtMillis("2027-01-02T15:01:30+03:00"))

        val stateRaw = """
            {"type":"call_state","call_id":5,"from":"kate","to":"stepan",
             "phrase":"Стёпа, Катя просит, чтобы ты взял трубку.",
             "expires_at":"2027-01-02T12:01:30+00:00","state":"accepted"}
        """.trimIndent()
        val state = parseNotificationFrame(stateRaw)
        assertTrue(state is ParsedNotificationFrame.CallState)
        val frame = (state as ParsedNotificationFrame.CallState).frame
        assertEquals(5L, frame.callId)
        assertEquals("accepted", frame.state)
        assertEquals(ParsedNotificationFrame.Ignored, parseNotificationFrame("""{"type":"call_state"}"""))
    }

    @Test
    fun `call playback policy stops expired and ended calls`() {
        val call = IncomingCall(
            callId = 1,
            from = "kate",
            to = "stepan",
            phrase = "фраза",
            expiresAt = "2027-01-02T12:01:30+00:00",
            expiresAtMillis = 1000L,
            hasAudio = false,
        )
        assertTrue(CallPlaybackPolicy.shouldRing(call, 999L))
        assertTrue(!CallPlaybackPolicy.shouldRing(call, 1000L))
        assertTrue(CallPlaybackPolicy.endsCall("accepted"))
        assertTrue(CallPlaybackPolicy.endsCall("declined"))
        assertTrue(CallPlaybackPolicy.endsCall("canceled"))
        assertTrue(CallPlaybackPolicy.endsCall("expired"))
        assertTrue(!CallPlaybackPolicy.endsCall("ringing"))
    }

    @Test
    fun `builds websocket url with optional last event cursor`() {
        assertEquals(
            "wss://example.com/api/v1/ws",
            notificationWebSocketUrl("https://example.com/", null),
        )
        assertEquals(
            "wss://example.com/api/v1/ws?last_event_id=15",
            notificationWebSocketUrl("https://example.com", 15L),
        )
        assertEquals(
            "ws://127.0.0.1:8787/api/v1/ws",
            notificationWebSocketUrl("http://127.0.0.1:8787", null),
        )
    }
}
