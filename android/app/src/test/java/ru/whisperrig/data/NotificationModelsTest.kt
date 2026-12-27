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
