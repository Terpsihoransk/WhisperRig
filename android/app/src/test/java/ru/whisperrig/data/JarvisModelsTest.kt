package ru.whisperrig.data

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.whisperrig.ui.JarvisUiState
import ru.whisperrig.ui.jarvisAvailable
import ru.whisperrig.ui.serviceActive
import java.time.Instant
import java.time.OffsetDateTime

class JarvisModelsTest {
    @Test
    fun `parses available status with alarm reminders and settings`() {
        val json = """
            {
              "service": {"unit": "jarvis-voice", "label": "Джарвис", "state": "active", "active": true, "error": null},
              "available": true,
              "jarvis": {
                "service": {"name": "jarvis-voice", "host": "127.0.0.1", "port": 8788, "pid": 123, "uptime_sec": 60.5},
                "activity": {"state": "idle", "last_answer": "Сейчас 01:07"},
                "alarm": {"enabled": true, "time": "05:50", "last_fired_date": "2026-12-25"},
                "reminders": {
                  "count": 1,
                  "items": [
                    {"id": "r1", "kind": "timer", "due": 1800000000.0, "text": "Чай", "person": "Катя", "repeat_sec": 300}
                  ]
                },
                "settings": {"opencode_enabled": true, "weather_city": "Новосибирск"}
              },
              "error": null,
              "error_code": null
            }
        """.trimIndent()
        val parsed = WhisperRigJson.decodeFromString(JarvisStatusResponseDto.serializer(), json)

        assertTrue(parsed.available)
        assertEquals("active", parsed.service.state)
        val payload = parsed.jarvis
        assertNotNull(payload)
        assertEquals("05:50", payload?.alarm?.time)
        assertEquals("2026-12-25", payload?.alarm?.lastFiredDate)
        assertEquals(1, payload?.reminders?.count)
        val reminder = payload?.reminders?.items?.single()
        assertEquals("r1", reminder?.id)
        assertEquals("timer", reminder?.kind)
        assertEquals(1800000000.0, reminder?.due)
        assertEquals(300, reminder?.repeatSec)
        assertEquals(true, payload?.settings?.opencodeEnabled)
        assertEquals("Новосибирск", payload?.settings?.weatherCity)
    }

    @Test
    fun `parses unavailable status with service error`() {
        val json = """
            {
              "service": {"unit": "jarvis-voice", "label": "Джарвис", "state": "inactive", "active": false, "error": null},
              "available": false,
              "jarvis": null,
              "error": null,
              "error_code": null
            }
        """.trimIndent()
        val parsed = WhisperRigJson.decodeFromString(JarvisStatusResponseDto.serializer(), json)

        assertFalse(parsed.available)
        assertEquals(false, parsed.service.active)
        assertNull(parsed.jarvis)
        val failed = WhisperRigJson.decodeFromString(
            JarvisStatusResponseDto.serializer(),
            """{"service":{"active":true},"available":false,"error":"Сервис Джарвиса недоступен","error_code":"unavailable"}""",
        )
        assertTrue(failed.service.active == true)
        assertEquals("Сервис Джарвиса недоступен", failed.error)
        assertEquals("unavailable", failed.errorCode)
    }

    @Test
    fun `parses voice response with and without synthesized audio`() {
        val withAudio = WhisperRigJson.decodeFromString(
            JarvisVoiceResponseDto.serializer(),
            """
                {"ok":true,"user":"kate","person":"Катя","text":"который час","handled":true,
                 "answer":"Сейчас 01:07","audio":{"mime":"audio/wav","format":"wav","base64":"UklGRg=="}}
            """.trimIndent(),
        )
        assertTrue(withAudio.handled)
        assertEquals("который час", withAudio.text)
        assertEquals("UklGRg==", withAudio.audio?.base64)
        assertArrayEquals("RIFF".toByteArray(), decodeJarvisAudio(withAudio.audio))

        val withoutAudio = WhisperRigJson.decodeFromString(
            JarvisVoiceResponseDto.serializer(),
            """{"ok":true,"user":"stepan","person":"Стёпа","text":"привет","handled":false,"answer":null,"audio":null,"message":"Команда не распознана"}""",
        )
        assertFalse(withoutAudio.handled)
        assertNull(withoutAudio.audio)
        assertNull(decodeJarvisAudio(withoutAudio.audio))
        assertEquals("Команда не распознана", withoutAudio.message)
        assertNull(decodeJarvisAudio(JarvisVoiceAudioDto(base64 = "%%%")))
    }

    @Test
    fun `parses audit items as json objects`() {
        val json = """
            {"items":[
              {"source":"api","ts":"2026-12-27T00:30:54","actor":"control-api","method":"PUT","path":"/api/v1/alarm","status":200,"action":"будильник выключен"},
              {"source":"action","ts":"2026-12-27T00:31:00","action":"голосовая команда (Катя): который час"}
            ]}
        """.trimIndent()
        val parsed = WhisperRigJson.decodeFromString(JarvisAuditResponseDto.serializer(), json)

        assertEquals(2, parsed.items.size)
        assertEquals("будильник выключен", parsed.items.first()["action"]?.jsonPrimitive?.content)
        assertEquals(200, parsed.items.first()["status"]?.jsonPrimitive?.content?.toInt())
        assertTrue(parsed.items.last().toString().contains("голосовая команда"))
    }

    @Test
    fun `formats audit record as human readable line`() {
        val api = JsonObject(
            mapOf(
                "source" to JsonPrimitive("api"),
                "ts" to JsonPrimitive("2026-12-27T08:55:00+07:00"),
                "actor" to JsonPrimitive("control-api"),
                "action" to JsonPrimitive("jarvis_local_command"),
            ),
        )
        assertEquals("27.12.2026 08:55 · jarvis_local_command · api", formatJarvisAuditLine(api))

        val action = JsonObject(
            mapOf(
                "source" to JsonPrimitive("action"),
                "ts" to JsonPrimitive("2026-12-27T08:56:30"),
                "action" to JsonPrimitive("голосовая команда (Катя): который час"),
            ),
        )
        assertEquals(
            "27.12.2026 08:56 · голосовая команда (Катя): который час · action",
            formatJarvisAuditLine(action),
        )
    }

    @Test
    fun `audit line skips missing fields and keeps unknown records`() {
        val partial = JsonObject(mapOf("action" to JsonPrimitive("будильник выключен")))
        assertEquals("будильник выключен", formatJarvisAuditLine(partial))

        val unknown = JsonObject(mapOf("ts" to JsonPrimitive("не дата"), "action" to JsonPrimitive("x")))
        assertEquals("не дата · x", formatJarvisAuditLine(unknown))

        val empty = JsonObject(emptyMap())
        assertEquals("{}", formatJarvisAuditLine(empty))
    }

    @Test
    fun `parses reminder and command responses`() {
        val created = WhisperRigJson.decodeFromString(
            JarvisReminderCreateResponseDto.serializer(),
            """{"item":{"id":"r2","kind":"reminder","due":1800000000.0,"text":"Бэкап"},"created":true}""",
        )
        assertTrue(created.created)
        assertEquals("r2", created.item?.id)

        val command = WhisperRigJson.decodeFromString(
            JarvisCommandResponseDto.serializer(),
            """{"handled":true,"answer":"Сейчас 01:07","person":"Катя","text":"который час"}""",
        )
        assertEquals("Катя", command.person)
        assertEquals("Сейчас 01:07", command.answer)
        assertNull(command.message)

        val alarmTest = WhisperRigJson.decodeFromString(
            JarvisAlarmTestResponseDto.serializer(),
            """{"scheduled":false,"already_scheduled":true}""",
        )
        assertFalse(alarmTest.scheduled)
        assertTrue(alarmTest.alreadyScheduled)
    }

    @Test
    fun `formats and parses due time in server timezone`() {
        val seconds = OffsetDateTime.parse("2026-12-27T08:07:00+07:00").toEpochSecond().toDouble()

        assertEquals("27.12.2026 08:07", formatJarvisDue(seconds))
        assertEquals("27.12.2026 08:07", formatJarvisDue(seconds, fallback = ""))
        assertEquals(seconds, parseJarvisDueInput("27.12.2026 08:07"))

        assertEquals("—", formatJarvisDue(0.0))
        assertEquals("", formatJarvisDue(Double.NaN, fallback = ""))
        assertNull(parseJarvisDueInput(""))
        assertNull(parseJarvisDueInput("27.12.2026"))
        assertNull(parseJarvisDueInput("31.02.2026 10:00"))
        assertNull(parseJarvisDueInput("2026-12-27 08:07"))
    }

    @Test
    fun `default due is one hour ahead in server timezone`() {
        val now = Instant.parse("2026-12-27T01:07:00Z").toEpochMilli()
        assertEquals("27.12.2026 09:07", defaultJarvisDueInput(now))
    }

    @Test
    fun `computes repeat minutes from repeat seconds`() {
        assertEquals(5, jarvisRepeatMinutes(300))
        assertEquals(1, jarvisRepeatMinutes(40))
        assertNull(jarvisRepeatMinutes(0))
        assertNull(jarvisRepeatMinutes(null))
    }

    @Test
    fun `service and available helpers reflect status`() {
        val activeAvailable = JarvisUiState(
            status = JarvisStatusResponseDto(
                service = JarvisServiceInfoDto(active = true),
                available = true,
                jarvis = JarvisStatusPayloadDto(),
            ),
        )
        assertEquals(true, activeAvailable.serviceActive)
        assertTrue(activeAvailable.jarvisAvailable)
        val stoppedApi = JarvisUiState(
            status = JarvisStatusResponseDto(
                service = JarvisServiceInfoDto(active = true),
                available = false,
                jarvis = null,
            ),
        )
        assertEquals(true, stoppedApi.serviceActive)
        assertFalse(stoppedApi.jarvisAvailable)
        val inactive = JarvisUiState(
            status = JarvisStatusResponseDto(
                service = JarvisServiceInfoDto(active = false),
                available = false,
                jarvis = null,
            ),
        )
        assertEquals(false, inactive.serviceActive)
        assertFalse(inactive.jarvisAvailable)
        val unknown = JarvisUiState(
            status = JarvisStatusResponseDto(
                service = JarvisServiceInfoDto(active = null),
                available = false,
                jarvis = null,
            ),
        )
        assertNull(unknown.serviceActive)
        assertFalse(unknown.jarvisAvailable)
    }
}
