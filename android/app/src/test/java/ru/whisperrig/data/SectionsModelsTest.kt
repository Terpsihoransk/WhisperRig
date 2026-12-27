package ru.whisperrig.data

import kotlinx.serialization.encodeToString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SectionsModelsTest {
    @Test
    fun `parses server catalog and resolves labels`() {
        val json = """
            {
              "units": [
                {"unit": "youtrack-dispatcher", "label": "Диспетчер YouTrack"},
                {"unit": "jarvis-voice", "label": "Джарвис"}
              ],
              "service_actions": [
                {"action": "service.start", "label": "Запуск сервиса"},
                {"action": "service.stop", "label": "Остановка сервиса"},
                {"action": "service.restart", "label": "Перезапуск сервиса"}
              ],
              "docker_actions": [
                {"action": "docker.restart", "label": "Перезапуск контейнера"}
              ],
              "cleanup": {"action": "cleanup.run", "label": "Убрать мусор"},
              "reboot": {
                "action": "server.reboot",
                "label": "Перезагрузить сервер",
                "word": "ПЕРЕЗАГРУЗИТЬ",
                "delay_seconds": 45
              },
              "log_units": [{"unit": "youtrack-dispatcher", "label": "Диспетчер YouTrack"}],
              "ttl_seconds": 120.0
            }
        """.trimIndent()
        val catalog = WhisperRigJson.decodeFromString(ServerCatalogDto.serializer(), json)

        assertEquals(2, catalog.units.size)
        assertEquals("Перезапуск сервиса", catalog.actionLabel("service.restart"))
        assertEquals("Перезапуск контейнера", catalog.actionLabel("docker.restart"))
        assertEquals("Убрать мусор", catalog.actionLabel("cleanup.run"))
        assertEquals("Перезагрузить сервер", catalog.actionLabel("server.reboot"))
        assertEquals("unknown.action", catalog.actionLabel("unknown.action"))
        assertEquals("—", catalog.actionLabel(null))
        assertEquals("Диспетчер YouTrack", catalog.unitLabel("youtrack-dispatcher"))
        assertEquals("Джарвис", catalog.unitLabel("jarvis-voice"))
        assertEquals("opencode-server", catalog.unitLabel("opencode-server"))
        assertEquals("ПЕРЕЗАГРУЗИТЬ", catalog.reboot.word)
        assertEquals(45, catalog.reboot.delaySeconds)
        assertEquals(120.0, catalog.ttlSeconds, 0.0)
    }

    @Test
    fun `parses confirmation result logs and audit`() {
        val confirmation = WhisperRigJson.decodeFromString(
            ConfirmationDto.serializer(),
            """
            {
              "confirmation_id": "c-1",
              "action": "server.reboot",
              "label": "Перезагрузка сервера",
              "unit": null,
              "container": null,
              "expires_at": "2026-12-27T01:09:00+00:00",
              "ttl_seconds": 120.0,
              "requires_word": true
            }
            """.trimIndent(),
        )
        assertEquals("c-1", confirmation.confirmationId)
        assertTrue(confirmation.requiresWord)
        assertNull(confirmation.unit)

        val result = WhisperRigJson.decodeFromString(
            ActionResultDto.serializer(),
            """
            {
              "action": "service.restart",
              "label": "Перезапуск сервиса",
              "unit": "youtrack-dispatcher",
              "container": null,
              "status": "ok",
              "message": "Сервис перезапущен",
              "details": {"exit_code": 0}
            }
            """.trimIndent(),
        )
        assertEquals("ok", result.status)
        assertEquals("Сервис перезапущен", result.message)

        val logs = WhisperRigJson.decodeFromString(
            ServerLogsDto.serializer(),
            """{"unit":"jarvis-voice","label":"Джарвис","lines":["a","b"],"error":null}""",
        )
        assertEquals(listOf("a", "b"), logs.lines)
        assertNull(logs.error)

        val audit = WhisperRigJson.decodeFromString(
            AuditResponseDto.serializer(),
            """
            {
              "items": [
                {
                  "id": 7,
                  "at": "2026-12-27T01:07:00+00:00",
                  "user_id": 1,
                  "username": "kate",
                  "event": "logs_refused",
                  "details": {"action": "dispatcher.logs", "unit": null, "log": "../secret.log"},
                  "action": "dispatcher.logs",
                  "unit": null,
                  "container": null,
                  "result": "log_not_allowed",
                  "message": "Недопустимое имя лога"
                }
              ]
            }
            """.trimIndent(),
        )
        val item = audit.items.single()
        assertEquals("logs_refused", item.event)
        assertTrue(item.isLogsEvent())
        assertEquals("../secret.log", item.logName())
        assertEquals("log_not_allowed", item.result)
    }

    @Test
    fun `parses docker containers and computes status`() {
        val response = WhisperRigJson.decodeFromString(
            DockerContainersResponseDto.serializer(),
            """
            {
              "error": null,
              "containers": [
                {"name":"youtrack","image":"jetbrains/youtrack","state":"running","status":"Up 2 hours","health":"healthy","ports":"8080->8080/tcp"},
                {"name":"postgres","image":"postgres:19","state":"running","status":"Up 1 hour","health":"starting","ports":""},
                {"name":"grafana","image":"grafana/grafana","state":"running","status":"Up 1 hour","health":"unhealthy","ports":"3000->3000/tcp"},
                {"name":"redis","image":"redis:7","state":"exited","status":"Exited (0)","health":null,"ports":""}
              ]
            }
            """.trimIndent(),
        )
        assertEquals(4, response.containers.size)
        assertTrue(response.containers[0].isRunning())
        assertEquals(TileStatus.OK, response.containers[0].status())
        assertEquals(TileStatus.WARNING, response.containers[1].status())
        assertEquals(TileStatus.ERROR, response.containers[2].status())
        assertEquals(TileStatus.ERROR, response.containers[3].status())
        assertFalse(response.containers[3].isRunning())

        val logs = WhisperRigJson.decodeFromString(
            DockerLogsDto.serializer(),
            """{"container":"youtrack","lines":["one"],"error":null}""",
        )
        assertEquals("youtrack", logs.container)
        assertEquals(listOf("one"), logs.lines)
    }

    @Test
    fun `parses dispatcher status and formats elapsed and outcome`() {
        val json = """
            {
              "generated_at": "2026-12-27T01:07:00+07:00",
              "service": {
                "unit": "youtrack-dispatcher",
                "label": "Диспетчер YouTrack",
                "state": "active",
                "active": true,
                "main_pid": "4242"
              },
              "started_at": 1798300000000,
              "last_poll_at": 1798304820000,
              "last_poll_ok_at": 1798304815000,
              "last_poll_duration_ms": 125.4,
              "poll_interval_seconds": 30.0,
              "active_jobs": [
                {
                  "project": "WhisperRig",
                  "issue": "WR-3",
                  "role": "developer",
                  "user": "Kate",
                  "agent": "kate-developer",
                  "started_at": 1798304540000,
                  "finished_at": null,
                  "outcome": null,
                  "pid": 12345,
                  "elapsed_seconds": 280,
                  "log_name": "run-WR-3-developer.log",
                  "log_size_kb": 12.5
                }
              ],
              "last_job": {
                "project": "WhisperRig",
                "issue": "WR-2",
                "role": "reviewer",
                "user": "Kate",
                "agent": "kate-reviewer",
                "started_at": null,
                "finished_at": 1798304460000,
                "outcome": "success",
                "pid": null,
                "elapsed_seconds": null,
                "log_name": "run-WR-2-reviewer.log",
                "log_size_kb": 4.6
              },
              "recent_jobs": [
                {
                  "project": "WhisperRig",
                  "issue": "WR-4",
                  "role": "developer",
                  "user": "Kate",
                  "agent": "kate-developer",
                  "finished_at": 1798304470000,
                  "outcome": "error",
                  "log_name": "run-WR-4-developer.log",
                  "log_size_kb": 8.5
                }
              ],
              "dispatcher_errors": {
                "error_count": 1,
                "last_error": {"text": "timeout", "at": 1798304000000},
                "recent_errors": [{"text": "timeout", "at": 1798304000000}],
                "network_error_count": 2,
                "last_network_error": {"text": "dns", "at": 1798303900000},
                "recent_network_errors": [],
                "consecutive_poll_failures": 0
              },
              "last_action": {"at": 1798304700000, "text": "took WR-2", "project": "WhisperRig"},
              "recent_actions": [{"at": 1798304700000, "text": "took WR-2", "project": "WhisperRig"}],
              "last_project": "WhisperRig",
              "projects": [{"name": "WhisperRig", "counts": {"developer": 1}, "total": 1}],
              "logs": [
                {
                  "name": "run-WR-2-reviewer.log",
                  "size_bytes": 4710,
                  "size_kb": 4.6,
                  "modified_at": "2026-12-27T01:01:00+07:00",
                  "issue": "WR-2",
                  "role": "reviewer"
                }
              ],
              "warnings": ["Файл состояния не найден"]
            }
        """.trimIndent()
        val status = WhisperRigJson.decodeFromString(DispatcherStatusDto.serializer(), json)

        assertEquals("youtrack-dispatcher", status.service.unit)
        assertTrue(status.service.active)
        assertEquals(1, status.activeJobs.size)
        assertEquals("WR-3", status.activeJobs.single().issue)
        assertEquals(12.5, status.activeJobs.single().logSizeKb)
        assertEquals("success", status.lastJob?.outcome)
        assertEquals(4.6, status.lastJob?.logSizeKb)
        assertEquals(1, status.recentJobs.size)
        assertEquals("WR-4", status.recentJobs.single().issue)
        assertEquals("error", status.recentJobs.single().outcome)
        assertEquals(8.5, status.recentJobs.single().logSizeKb)
        assertEquals(1, status.dispatcherErrors.errorCount)
        assertEquals("timeout", status.dispatcherErrors.lastError?.text)
        assertEquals(1, status.logs.size)
        assertEquals("WR-2", status.logs.single().issue)
        assertEquals(4.6, status.logs.single().sizeKb)
        assertEquals(listOf("Файл состояния не найден"), status.warnings)

        assertEquals("—", formatKilobytes(null))
        assertEquals("12", formatKilobytes(12.0))
        assertEquals("4.6", formatKilobytes(4.6))
        assertEquals("—", formatElapsed(null))
        assertEquals("45 с", formatElapsed(45))
        assertEquals("4 мин 40 с", formatElapsed(280))
        assertEquals("1 ч 5 мин", formatElapsed(3900))
        assertEquals(TileStatus.OK, outcomeStatus("success"))
        assertEquals(TileStatus.ERROR, outcomeStatus("failed"))
        assertEquals(TileStatus.WARNING, outcomeStatus("partial"))
        assertEquals(TileStatus.UNKNOWN, outcomeStatus(null))
    }

    @Test
    fun `parses devices and notification settings and validates quiet time`() {
        val devices = WhisperRigJson.decodeFromString(
            DevicesResponseDto.serializer(),
            """
            {
              "devices": [
                {
                  "id": 2,
                  "name": "Test Phone",
                  "kind": "android",
                  "created_at": "2026-12-27T01:00:00+00:00",
                  "last_seen_at": "2026-12-27T01:07:00+00:00",
                  "current": true
                },
                {
                  "id": 1,
                  "name": "Браузер",
                  "kind": "web",
                  "created_at": "2026-12-26T20:00:00+00:00",
                  "last_seen_at": "2026-12-26T23:00:00+00:00"
                }
              ]
            }
            """.trimIndent(),
        )
        assertEquals(2, devices.devices.size)
        assertTrue(devices.devices[0].current)
        assertFalse(devices.devices[1].current)

        val settings = WhisperRigJson.decodeFromString(
            NotificationSettingsDto.serializer(),
            """
            {
              "device_id": 2,
              "categories": {"backup": false, "service": true},
              "items": [
                {"key": "backup", "label": "Пропущенный бэкап PostgreSQL", "enabled": false, "source": "device"},
                {"key": "service", "label": "Падение или перезапуск сервиса и контейнера", "enabled": true, "source": "default"}
              ],
              "quiet_hours": {"enabled": true, "start": "23:00", "end": "08:00", "source": "device"},
              "defaults": {
                "categories_enabled": true,
                "quiet_hours": {"enabled": false, "start": "23:00", "end": "08:00"}
              }
            }
            """.trimIndent(),
        )
        assertEquals(2L, settings.deviceId)
        assertEquals(false, settings.categories["backup"])
        assertEquals(2, settings.items.size)
        assertTrue(settings.quietHours.enabled)
        assertEquals("23:00", settings.quietHours.start)

        assertTrue(isValidQuietTime("00:00"))
        assertTrue(isValidQuietTime("23:59"))
        assertFalse(isValidQuietTime("24:00"))
        assertFalse(isValidQuietTime("9:00"))
        assertFalse(isValidQuietTime(""))

        val categoryBody = NotificationSettingsUpdateBody(
            scope = "device",
            categories = mapOf("backup" to false),
        )
        val encoded = WhisperRigJson.encodeToString(
            NotificationSettingsUpdateBody.serializer(),
            categoryBody,
        )
        assertTrue(encoded.contains("\"scope\":\"device\""))
        assertTrue(encoded.contains("\"backup\":false"))
        assertFalse(encoded.contains("quiet_hours"))

        val quietBody = NotificationSettingsUpdateBody(
            scope = "device",
            quietHours = QuietHoursUpdateBody(enabled = true, start = "23:00", end = "08:00"),
        )
        val encodedQuiet = WhisperRigJson.encodeToString(
            NotificationSettingsUpdateBody.serializer(),
            quietBody,
        )
        assertTrue(encodedQuiet.contains("\"quiet_hours\""))
        assertFalse(encodedQuiet.contains("\"categories\""))
    }
}
