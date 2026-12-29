package ru.whisperrig.data

import org.junit.Assert.assertEquals
import org.junit.Test
import ru.whisperrig.sampleDashboard
import java.time.Instant

class FormattingTest {
    private val gib = 1024.0 * 1024.0 * 1024.0

    @Test
    fun `formats bytes in Russian units`() {
        assertEquals("8,6 ГиБ", formatBytes(8.6 * gib))
        assertEquals("15 ГиБ", formatBytes(15.0 * gib))
        assertEquals("512 МиБ", formatBytes(512.0 * 1024.0 * 1024.0))
        assertEquals("—", formatBytes(null))
    }

    @Test
    fun `formats percent and temperature`() {
        assertEquals("57,3%", formatPercent(57.34))
        assertEquals("—", formatPercent(null))
        assertEquals("63 °C", formatTemperature(TemperatureDto(celsius = 63.0)))
        assertEquals("63,4 °C", formatTemperature(TemperatureDto(celsius = 63.4)))
        assertEquals("—", formatTemperature(null))
    }

    @Test
    fun `formats uptime`() {
        assertEquals("3 ч 29 м", formatUptime(12_540))
        assertEquals("2 д 3 ч 4 м", formatUptime(2 * 86_400L + 3 * 3_600L + 4 * 60L))
        assertEquals("12 м", formatUptime(12 * 60L))
        assertEquals("—", formatUptime(null))
    }

    @Test
    fun `shows server time in UTC plus seven`() {
        assertEquals("01:07:12", formatServerTime("2026-12-26T18:07:12+00:00"))
        assertEquals("01:07", formatServerShortTime("2026-12-26T18:07:12+00:00"))
        assertEquals("07:00:00", formatMillisTime(0))
        assertEquals("—", formatServerTime(null))
        assertEquals("—", formatServerTime("not-a-date"))
    }

    @Test
    fun `shows comment time with date for older days`() {
        val now = Instant.parse("2026-12-27T18:07:12Z").toEpochMilli()
        assertEquals("01:07", formatMillisDateTimeOrTime(now, now))
        assertEquals(
            "27.12 01:07",
            formatMillisDateTimeOrTime(Instant.parse("2026-12-26T18:07:12Z").toEpochMilli(), now),
        )
        assertEquals("—", formatMillisDateTimeOrTime(null, now))
    }

    @Test
    fun `computes server tile status like web dashboard`() {
        assertEquals(TileStatus.OK, sampleDashboard().serverStatus())

        val metricsError = sampleDashboard().copy(
            metrics = MetricsDto(cpuPercent = null, uptimeSeconds = null, errors = listOf("Датчик не найден")),
        )
        assertEquals(TileStatus.WARNING, metricsError.serverStatus())

        val inactiveService = sampleDashboard().copy(
            services = ServicesDto(
                items = listOf(ServiceDto(unit = "jarvis-voice", label = "Джарвис", state = "inactive", active = false)),
            ),
        )
        assertEquals(TileStatus.ERROR, inactiveService.serverStatus())

        val failedCheck = sampleDashboard().copy(
            checks = ChecksDto(items = listOf(CheckDto(key = "youtrack", label = "YouTrack", ok = false))),
        )
        assertEquals(TileStatus.ERROR, failedCheck.serverStatus())

        val exhausted = sampleDashboard().copy(
            opencodeGo = OpenCodeGoDto(meters = listOf(UsageMeterDto(key = "week", exhausted = true))),
        )
        assertEquals(TileStatus.ERROR, exhausted.serverStatus())

        val secondAccountExhausted = sampleDashboard().copy(
            opencodeGo = OpenCodeGoDto(
                accounts = listOf(
                    OpenCodeGoAccountDto(label = "server-account", meters = listOf(UsageMeterDto(key = "month", usedPercent = 20.0))),
                    OpenCodeGoAccountDto(label = "laptop-account", meters = listOf(UsageMeterDto(key = "month", exhausted = true))),
                ),
            ),
        )
        assertEquals(TileStatus.ERROR, secondAccountExhausted.serverStatus())

        val secondAccountError = sampleDashboard().copy(
            opencodeGo = OpenCodeGoDto(
                accounts = listOf(
                    OpenCodeGoAccountDto(label = "server-account", meters = listOf(UsageMeterDto(key = "month", usedPercent = 20.0))),
                    OpenCodeGoAccountDto(label = "laptop-account", error = "HTTP 401"),
                ),
            ),
        )
        assertEquals(TileStatus.WARNING, secondAccountError.serverStatus())

        val backupWarning = sampleDashboard().copy(backup = BackupDto(status = "warning"))
        assertEquals(TileStatus.WARNING, backupWarning.serverStatus())

        val backupError = sampleDashboard().copy(backup = BackupDto(status = "error"))
        assertEquals(TileStatus.ERROR, backupError.serverStatus())
    }

    @Test
    fun `formats USD and reset countdown`() {
        assertEquals("$4.92", formatUsd(4.92))
        assertEquals("$12.00", formatUsd(12.0))
        assertEquals("—", formatUsd(null))
        val now = Instant.parse("2026-12-29T10:00:00Z").toEpochMilli()
        assertEquals("30 мин", formatResetIn("2026-12-29T10:30:00Z", now))
        assertEquals("2 ч 15 мин", formatResetIn("2026-12-29T12:15:00Z", now))
        assertEquals("5 дн 14 ч", formatResetIn("2027-01-04T00:00:00Z", now))
        assertEquals("скоро", formatResetIn("2026-12-29T09:00:00Z", now))
        assertEquals("—", formatResetIn(null, now))
    }

    @Test
    fun `computes problems tile status`() {
        assertEquals(TileStatus.OK, sampleDashboard().problemsStatus())
        val warning = sampleDashboard().copy(
            problems = ProblemsDto(items = listOf(ProblemDto(severity = "warning", text = "Бэкап старый"))),
        )
        assertEquals(TileStatus.WARNING, warning.problemsStatus())
        val error = sampleDashboard().copy(
            problems = ProblemsDto(
                items = listOf(
                    ProblemDto(severity = "warning", text = "Бэкап старый"),
                    ProblemDto(severity = "error", text = "Сервис не активен"),
                ),
            ),
        )
        assertEquals(TileStatus.ERROR, error.problemsStatus())
    }

    @Test
    fun `builds short server summary`() {
        val memory = CapacityDto(usedBytes = 8.6 * gib, totalBytes = 15.0 * gib, percent = 57.3)
        val temperatures = TemperaturesDto(cpu = TemperatureDto(label = "Tctl", celsius = 63.0))
        val data = sampleDashboard().copy(
            metrics = MetricsDto(memory = memory, temperatures = temperatures, uptimeSeconds = 12_540),
        )
        assertEquals(
            "память 8,6 из 15 ГиБ, процессор 63 °C, время работы 3 ч 29 м",
            data.serverSummary(),
        )
    }

    @Test
    fun `builds websocket url from server url`() {
        assertEquals(
            "wss://example.com/api/v1/ws",
            webSocketUrl("https://example.com/"),
        )
        assertEquals(
            "ws://127.0.0.1:8787/api/v1/ws",
            webSocketUrl("http://127.0.0.1:8787"),
        )
    }
}
