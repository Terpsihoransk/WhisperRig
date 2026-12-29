package ru.whisperrig.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DashboardModelsTest {
    private val json = """
        {
          "generated_at": "2026-12-26T18:07:12+00:00",
          "metrics": {
            "errors": [],
            "uptime_seconds": 12540,
            "cpu_percent": 21.4,
            "load_average": [0.24, 0.48, 0.61],
            "cpu_freq_ghz": 3.7,
            "gpu_busy_percent": 12.0,
            "memory": {"used_bytes": 9234179686, "total_bytes": 16106127360, "percent": 57.3},
            "swap": {"used_bytes": 0, "total_bytes": 0, "percent": 0.0},
            "disk": {"mount": "/", "used_bytes": 96636764160, "free_bytes": 480000000000, "total_bytes": 576636764160, "percent": 16.8},
            "temperatures": {
              "cpu": {"label": "Tctl", "celsius": 63.0},
              "gpu": {"label": "edge", "celsius": 38.0},
              "nvme": {"label": "Composite", "celsius": 40.0}
            },
            "network": [
              {"interface": "enp2s0", "rx_kib_per_s": 2.5, "tx_kib_per_s": 1.25}
            ]
          },
          "services": {
            "error": null,
            "items": [
              {"unit": "youtrack-dispatcher", "label": "Диспетчер YouTrack", "state": "active", "active": true, "error": null}
            ]
          },
          "checks": {
            "error": null,
            "items": [
              {"key": "youtrack", "label": "YouTrack", "ok": true, "detail": "HTTP 200", "error": null}
            ]
          },
          "docker": {
            "error": null,
            "containers": [
              {"name": "youtrack", "state": "running", "status": "Up 2 hours", "health": "healthy"}
            ],
            "summary": {"total": 10, "running": 10, "healthy": 9, "unhealthy": 0, "stopped": 0}
          },
          "backup": {
            "error": null,
            "status": "ok",
            "latest_file": "spending_tracker-20261226.dump",
            "age_seconds": 3600,
            "checked_path": "/mnt/router-backup/backup-server/pg",
            "detail": "1 ч назад"
          },
          "backups": {
            "postgresql": {
              "error": null,
              "status": "ok",
              "latest_file": "spending_tracker-20261226.dump",
              "age_seconds": 3600,
              "checked_path": "/mnt/router-backup/backup-server/pg",
              "detail": "1 ч назад"
            },
            "youtrack": {
              "error": null,
              "status": "warning",
              "latest_file": "2026-12-26-04-30-00.tar.gz",
              "age_seconds": 432000,
              "checked_path": "/mnt/router-backup/backup-server/youtrack",
              "detail": "5 дн назад"
            },
            "whisperrig": {
              "error": null,
              "status": "ok",
              "latest_file": "whisperrig-2026-12-27.db",
              "age_seconds": 3600,
              "checked_path": "/mnt/router-backup/backup-server/bd-whisperring",
              "detail": "1 ч назад"
            },
            "magic_context": {
              "error": null,
              "status": "ok",
              "latest_file": "magic-context-2026-12-28.db",
              "age_seconds": 3600,
              "checked_path": "/mnt/router-backup/backup-server/magic-context",
              "detail": "1 ч назад"
            }
          },
          "opencode_go": {
            "error": null,
            "plan": "OpenCode Go",
            "meters": [
              {"key": "week", "label": "За неделю", "used_percent": 40.0, "remaining_percent": 60.0, "exhausted": false}
            ],
            "note": null,
            "checked_at": "2026-12-26T18:07:00+00:00"
          },
          "sections": {
            "docker": {"status": "ok", "summary": "Контейнеров: 10, запущено: 10", "error": null},
            "dispatcher": {
              "status": "ok",
              "summary": "Сервис: active · В работе: WR-7 (developer)",
              "error": null,
              "service_state": "active",
              "active_jobs": [
                {"issue": "WR-7", "role": "developer", "project": "WhisperRig", "agent": "kate-developer", "user": "Kate", "started_at": 1798313918109}
              ],
              "last_job": {"issue": "WR-6", "role": "reviewer", "project": "WhisperRig", "agent": "kate-code-reviewer", "user": "Kate", "outcome": "failure", "finished_at": 1798313867233},
              "error_count": 0,
              "last_error": null,
              "last_poll_at": 1798314097771,
              "last_project": "WhisperRig"
            },
            "jarvis": {
              "status": "ok",
              "summary": "Сервис: active · Будильник: вкл",
              "error": null,
              "reminders_count": 2,
              "alarm_enabled": true,
              "opencode_enabled": false
            },
            "opencode": {
              "status": "ok",
              "summary": "Экземпляры OpenCode: kate — active, stepan — active",
              "error": null,
              "instances": [
                {"user": "kate", "unit": "opencode-server", "state": "active", "active": true, "error": null}
              ]
            },
            "youtrack": {"status": "ok", "summary": "Контейнер: running · HTTP: HTTP 200", "error": null}
          },
          "problems": {
            "count": 1,
            "items": [
              {"source": "backup", "severity": "warning", "text": "Бэкап старше 4 суток"}
            ]
          },
          "unknown_field": {"ignored": true}
        }
    """.trimIndent()

    @Test
    fun `parses dashboard snapshot payload`() {
        val data = WhisperRigJson.decodeFromString(DashboardData.serializer(), json)

        assertEquals("2026-12-26T18:07:12+00:00", data.generatedAt)
        assertEquals(21.4, data.metrics.cpuPercent!!, 0.001)
        assertEquals(listOf(0.24, 0.48, 0.61), data.metrics.loadAverage)
        assertEquals(57.3, data.metrics.memory!!.percent!!, 0.001)
        assertEquals("enp2s0", data.metrics.network.single().interfaceName)
        assertEquals(63.0, data.metrics.temperatures!!.cpu!!.celsius!!, 0.001)
        assertEquals("active", data.services.items.single().state)
        assertTrue(data.checks.items.single().ok)
        assertEquals(10, data.docker.summary!!.running)
        assertEquals("ok", data.backup!!.status)
        val backups = data.backups!!
        assertEquals("warning", backups.youtrack!!.status)
        assertEquals("whisperrig-2026-12-27.db", backups.whisperrig!!.latestFile)
        assertEquals("magic-context-2026-12-28.db", backups.magicContext!!.latestFile)
        assertEquals(40.0, data.opencodeGo!!.meters.single().usedPercent!!, 0.001)
        assertEquals("WR-7", data.sections.dispatcher.activeJobs.single().issue)
        assertEquals("failure", data.sections.dispatcher.lastJob!!.outcome)
        assertEquals(true, data.sections.jarvis.alarmEnabled)
        assertEquals("kate", data.sections.opencode.instances.single().user)
        assertEquals("youtrack", data.docker.containers.single().name)
        assertEquals(1, data.problems.count)
        assertEquals("Бэкап старше 4 суток", data.problems.items.single().text)
    }

    @Test
    fun `parses OpenCode Go accounts and meter fields`() {
        val payload = """
            {
              "generated_at": "2026-12-29T10:00:00+00:00",
              "opencode_go": {
                "error": null,
                "plan": "OpenCode Go Teams",
                "meters": [],
                "note": null,
                "checked_at": "2026-12-29T10:00:00+00:00",
                "accounts": [
                  {
                    "id": "server-account",
                    "label": "server-account",
                    "error": null,
                    "plan": "OpenCode Go Teams",
                    "meters": [
                      {
                        "key": "month",
                        "label": "За месяц",
                        "used_percent": 41.0,
                        "remaining_percent": 59.0,
                        "exhausted": false,
                        "used_usd": 4.92,
                        "limit_usd": 12.0,
                        "resets_at": "2027-01-29T03:41:48.000Z"
                      }
                    ],
                    "note": null,
                    "checked_at": "2026-12-29T10:00:00+00:00"
                  },
                  {
                    "id": "laptop-account",
                    "label": "laptop-account",
                    "error": null,
                    "plan": "OpenCode Go Plus",
                    "meters": [],
                    "note": null,
                    "checked_at": "2026-12-29T10:00:00+00:00"
                  }
                ]
              }
            }
        """.trimIndent()
        val data = WhisperRigJson.decodeFromString(DashboardData.serializer(), payload)
        val accounts = data.opencodeGo!!.accountsForDisplay()
        assertEquals(2, accounts.size)
        assertEquals("server-account", accounts[0].label)
        assertEquals("laptop-account", accounts[1].label)
        val meter = accounts[0].meters.single()
        assertEquals(4.92, meter.usedUsd!!, 0.001)
        assertEquals(12.0, meter.limitUsd!!, 0.001)
        assertEquals("2027-01-29T03:41:48.000Z", meter.resetsAt)
        val legacy = OpenCodeGoDto(plan = "OpenCode Go Plus")
        assertEquals(1, legacy.accountsForDisplay().size)
        assertEquals("OpenCode Go Plus", legacy.accountsForDisplay().single().plan)
    }

    @Test
    fun `tolerates missing optional sections`() {
        val data = WhisperRigJson.decodeFromString(
            DashboardData.serializer(),
            """{"generated_at": "2026-12-26T18:07:12+00:00", "metrics": {}, "problems": {"count": 0, "items": []}}""",
        )
        assertEquals("2026-12-26T18:07:12+00:00", data.generatedAt)
        assertNull(data.metrics.cpuPercent)
        assertNull(data.sections.dispatcher.lastJob)
        assertTrue(data.sections.dispatcher.activeJobs.isEmpty())
        assertTrue(data.problems.items.isEmpty())
    }
}
