package ru.whisperrig.data

import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/** Сервер живёт в UTC+7; время на экране показывается в его часовом поясе. */
val SERVER_ZONE: ZoneOffset = ZoneOffset.ofHours(7)

private val TIME_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss").withZone(SERVER_ZONE)
private val SHORT_TIME_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm").withZone(SERVER_ZONE)
private val DATE_TIME_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("dd.MM HH:mm").withZone(SERVER_ZONE)
private val RU_LOCALE: Locale = Locale.forLanguageTag("ru-RU")

private const val KIB = 1024.0
private const val MIB = KIB * 1024.0
private const val GIB = MIB * 1024.0

private fun formatUnit(value: Double): String =
    if (abs(value - value.roundToInt()) < 0.05) {
        value.roundToInt().toString()
    } else {
        String.format(RU_LOCALE, "%.1f", value)
    }

fun formatBytes(bytes: Double?): String {
    if (bytes == null) return "—"
    return when {
        bytes >= GIB -> "${formatUnit(bytes / GIB)} ГиБ"
        bytes >= MIB -> "${formatUnit(bytes / MIB)} МиБ"
        bytes >= KIB -> "${formatUnit(bytes / KIB)} КиБ"
        else -> "${bytes.roundToInt()} Б"
    }
}

fun formatPercent(value: Double?): String =
    if (value == null) "—" else String.format(RU_LOCALE, "%.1f%%", value)

fun formatNumber(value: Double?, digits: Int = 1): String =
    if (value == null) "—" else String.format(RU_LOCALE, "%.${digits}f", value)

fun formatTemperature(temperature: TemperatureDto?): String {
    val celsius = temperature?.celsius ?: return "—"
    return if (abs(celsius - celsius.roundToInt()) < 0.05) {
        "${celsius.roundToInt()} °C"
    } else {
        String.format(RU_LOCALE, "%.1f °C", celsius)
    }
}

fun formatUptime(seconds: Long?): String {
    if (seconds == null) return "—"
    val days = seconds / 86_400
    val hours = (seconds % 86_400) / 3_600
    val minutes = (seconds % 3_600) / 60
    return when {
        days > 0 -> "$days д $hours ч $minutes м"
        hours > 0 -> "$hours ч $minutes м"
        else -> "$minutes м"
    }
}

fun formatServerTime(iso: String?): String {
    if (iso.isNullOrBlank()) return "—"
    return runCatching {
        TIME_FORMAT.format(OffsetDateTime.parse(iso).toInstant())
    }.getOrElse { "—" }
}

fun formatServerShortTime(iso: String?): String {
    if (iso.isNullOrBlank()) return "—"
    return runCatching {
        SHORT_TIME_FORMAT.format(OffsetDateTime.parse(iso).toInstant())
    }.getOrElse { "—" }
}

fun formatMillisTime(millis: Long?): String {
    if (millis == null) return "—"
    return TIME_FORMAT.format(Instant.ofEpochMilli(millis))
}

fun formatMillisDateTime(millis: Long?): String {
    if (millis == null) return "—"
    return try {
        DATE_TIME_FORMAT.format(Instant.ofEpochMilli(millis))
    } catch (_: Exception) {
        "—"
    }
}

/** Дата и время события: сегодня — только время, в остальных случаях — дата с временем. */
fun formatMillisDateTimeOrTime(millis: Long?, nowMillis: Long = System.currentTimeMillis()): String {
    if (millis == null) return "—"
    val instant = Instant.ofEpochMilli(millis)
    // atZone().toLocalDate() вместо LocalDate.ofInstant(): второй доступен только с API 34, а minSdk 30.
    val today = Instant.ofEpochMilli(nowMillis).atZone(SERVER_ZONE).toLocalDate()
    return if (instant.atZone(SERVER_ZONE).toLocalDate() == today) {
        SHORT_TIME_FORMAT.format(instant)
    } else {
        DATE_TIME_FORMAT.format(instant)
    }
}

fun formatServerDateTime(iso: String?): String {
    if (iso.isNullOrBlank()) return "—"
    return runCatching {
        DATE_TIME_FORMAT.format(OffsetDateTime.parse(iso).toInstant())
    }.getOrElse { iso }
}

fun formatUsd(value: Double?): String =
    if (value == null) "—" else String.format(Locale.US, "$%.2f", value)

fun formatResetIn(iso: String?, nowMillis: Long = System.currentTimeMillis()): String {
    if (iso.isNullOrBlank()) return "—"
    val target = runCatching { OffsetDateTime.parse(iso).toInstant().toEpochMilli() }.getOrNull() ?: return "—"
    val diff = target - nowMillis
    if (diff <= 0) return "скоро"
    val totalMinutes = diff / 60_000
    if (totalMinutes < 60) return "$totalMinutes мин"
    val totalHours = totalMinutes / 60
    if (totalHours < 24) {
        val minutes = totalMinutes % 60
        return if (minutes > 0) "$totalHours ч $minutes мин" else "$totalHours ч"
    }
    val days = totalHours / 24
    val hours = totalHours % 24
    return if (hours > 0) "$days дн $hours ч" else "$days дн"
}

fun OpenCodeGoDto.accountsForDisplay(): List<OpenCodeGoAccountDto> =
    accounts.ifEmpty {
        listOf(
            OpenCodeGoAccountDto(
                error = error,
                plan = plan,
                meters = meters,
                note = note,
                checkedAt = checkedAt,
            ),
        )
    }

enum class TileStatus { OK, WARNING, ERROR, UNKNOWN }

fun parseTileStatus(status: String?): TileStatus = when (status) {
    "ok" -> TileStatus.OK
    "warning" -> TileStatus.WARNING
    "error" -> TileStatus.ERROR
    else -> TileStatus.UNKNOWN
}

fun DashboardData.allBackups(): List<Pair<String, BackupDto>> {
    val result = mutableListOf<Pair<String, BackupDto>>()
    (backups?.postgresql ?: backup)?.let { result.add("PostgreSQL" to it) }
    backups?.youtrack?.let { result.add("YouTrack" to it) }
    backups?.whisperrig?.let { result.add("WhisperRig" to it) }
    backups?.magicContext?.let { result.add("Magic Context" to it) }
    return result
}

fun DashboardData.serverStatus(): TileStatus {
    val servicesBroken = services.error != null ||
        services.items.any { it.active != true || it.error != null }
    val checksBroken = checks.items.any { !it.ok }
    if (servicesBroken || checksBroken) return TileStatus.ERROR
    val backupList = allBackups().map { it.second }
    val usageAccounts = opencodeGo?.accountsForDisplay().orEmpty()
    if (backupList.any { it.error != null || it.status == "error" }) return TileStatus.ERROR
    if (usageAccounts.any { account -> account.meters.any { it.exhausted } }) return TileStatus.ERROR
    if (
        metrics.errors.isNotEmpty() ||
        backupList.any { it.status == "warning" } ||
        usageAccounts.any { it.error != null }
    ) {
        return TileStatus.WARNING
    }
    return TileStatus.OK
}

fun DashboardData.problemsStatus(): TileStatus {
    if (problems.items.any { it.severity == "error" }) return TileStatus.ERROR
    if (problems.items.isNotEmpty()) return TileStatus.WARNING
    return TileStatus.OK
}

fun DashboardData.serverSummary(): String {
    val parts = buildList {
        val memory = metrics.memory
        if (memory != null) {
            val total = memory.totalBytes
            val used = memory.usedBytes
            val usedText = if (used != null && total != null) {
                val unit = when {
                    total >= GIB -> GIB
                    total >= MIB -> MIB
                    total >= KIB -> KIB
                    else -> 1.0
                }
                formatUnit(used / unit)
            } else {
                formatBytes(used)
            }
            add("память $usedText из ${formatBytes(total)}")
        }
        val cpuTemperature = metrics.temperatures?.cpu
        if (cpuTemperature?.celsius != null) {
            add("процессор ${formatTemperature(cpuTemperature)}")
        }
        add("время работы ${formatUptime(metrics.uptimeSeconds)}")
    }
    return parts.joinToString(", ")
}
