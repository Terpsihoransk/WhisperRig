package ru.whisperrig.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.delay
import ru.whisperrig.R
import ru.whisperrig.data.BackupDto
import ru.whisperrig.data.DashboardData
import ru.whisperrig.data.NotificationSection
import ru.whisperrig.data.JobDto
import ru.whisperrig.data.TileStatus
import ru.whisperrig.data.accountsForDisplay
import ru.whisperrig.data.allBackups
import ru.whisperrig.data.formatBytes
import ru.whisperrig.data.formatMillisTime
import ru.whisperrig.data.formatNumber
import ru.whisperrig.data.formatPercent
import ru.whisperrig.data.formatResetIn
import ru.whisperrig.data.formatServerTime
import ru.whisperrig.data.formatUsd
import ru.whisperrig.data.formatTemperature
import ru.whisperrig.data.formatUptime
import ru.whisperrig.data.parseTileStatus
import ru.whisperrig.data.problemsStatus
import ru.whisperrig.data.serverStatus
import ru.whisperrig.data.serverSummary
import ru.whisperrig.notifications.areSystemNotificationsEnabled
import ru.whisperrig.ui.theme.MonoTextStyle
import ru.whisperrig.ui.theme.WhisperTheme

@Composable
fun DashboardScreen(
    state: DashboardUiState,
    username: String,
    highlightSection: NotificationSection?,
    onHighlightSectionConsumed: () -> Unit,
    onOpenNotifications: () -> Unit,
    onStart: () -> Unit,
    onRefresh: () -> Unit,
    onLogout: () -> Unit,
) {
    LaunchedEffect(Unit) { onStart() }
    LaunchedEffect(highlightSection, state.data != null) {
        if (highlightSection != null && state.data != null) {
            delay(8_000)
            onHighlightSectionConsumed()
        }
    }
    val context = LocalContext.current
    var notificationsAllowed by remember { mutableStateOf(areSystemNotificationsEnabled(context)) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                notificationsAllowed = areSystemNotificationsEnabled(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        DashboardTopBar(
            username = username,
            state = state,
            onOpenNotifications = onOpenNotifications,
            onRefresh = onRefresh,
            onLogout = onLogout,
        )
        val data = state.data
        when {
            data != null -> DashboardContent(
                data = data,
                state = state,
                notificationsAllowed = notificationsAllowed,
                highlightSection = highlightSection,
                onOpenNotifications = onOpenNotifications,
            )
            state.error != null -> DashboardErrorState(
                error = state.error,
                connection = state.connection,
                refreshing = state.refreshing,
                onRetry = onRefresh,
            )
            else -> DashboardLoadingState()
        }
    }
}

@Composable
private fun DashboardTopBar(
    username: String,
    state: DashboardUiState,
    onOpenNotifications: () -> Unit,
    onRefresh: () -> Unit,
    onLogout: () -> Unit,
) {
    if (isLargeFont()) {
        // При крупном шрифте заголовок и бейдж соединения не помещаются в одну строку с действиями.
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 4.dp, top = 4.dp),
        ) {
            DashboardTitle(username)
            ConnectionBadge(
                state.connection,
                modifier = Modifier.padding(top = 2.dp),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.End,
            ) {
                DashboardActions(state, onOpenNotifications, onRefresh, onLogout)
            }
        }
    } else {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .padding(start = 16.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            DashboardTitle(username, modifier = Modifier.weight(1f))
            ConnectionBadge(state.connection)
            DashboardActions(state, onOpenNotifications, onRefresh, onLogout)
        }
    }
}

@Composable
private fun DashboardTitle(username: String, modifier: Modifier = Modifier) {
    Column(modifier = modifier) {
        Text(
            text = stringResource(R.string.dashboard_title),
            style = MaterialTheme.typography.titleLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (username.isNotBlank()) {
            Text(
                text = username,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun DashboardActions(
    state: DashboardUiState,
    onOpenNotifications: () -> Unit,
    onRefresh: () -> Unit,
    onLogout: () -> Unit,
) {
    IconButton(
        onClick = onOpenNotifications,
        modifier = Modifier.heightIn(min = 48.dp),
    ) {
        Icon(
            imageVector = Icons.Filled.Notifications,
            contentDescription = stringResource(R.string.dashboard_notifications),
        )
    }
    IconButton(
        onClick = onRefresh,
        enabled = !state.refreshing && !state.loading,
    ) {
        if (state.refreshing) {
            CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
        } else {
            Icon(
                imageVector = Icons.Filled.Refresh,
                contentDescription = stringResource(R.string.action_refresh),
            )
        }
    }
    TextButton(
        onClick = onLogout,
        enabled = !state.loggingOut,
        modifier = Modifier.heightIn(min = 48.dp),
    ) {
        Text(
            text = stringResource(
                if (state.loggingOut) R.string.dashboard_logging_out else R.string.dashboard_logout,
            ),
            style = MaterialTheme.typography.labelMedium,
        )
    }
}

@Composable
private fun DashboardLoadingState() {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(24.dp),
        ) {
            CircularProgressIndicator()
            Spacer(Modifier.height(16.dp))
            Text(
                text = stringResource(R.string.dashboard_loading),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun DashboardErrorState(
    error: DashboardError,
    connection: ConnectionState,
    refreshing: Boolean,
    onRetry: () -> Unit,
) {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            modifier = Modifier
                .widthIn(max = 480.dp)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = stringResource(R.string.dashboard_error_title),
                style = MaterialTheme.typography.headlineMedium,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = errorMessage(error),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            if (connection == ConnectionState.Reconnecting) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = stringResource(R.string.dashboard_offline_no_snapshot),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
            Spacer(Modifier.height(20.dp))
            Button(
                onClick = onRetry,
                enabled = !refreshing,
                shape = RoundedCornerShape(24.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                ),
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                if (refreshing) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = LocalContentColor.current,
                    )
                    Spacer(Modifier.width(8.dp))
                }
                Text(stringResource(R.string.dashboard_retry))
            }
        }
    }
}

@Composable
private fun DashboardContent(
    data: DashboardData,
    state: DashboardUiState,
    notificationsAllowed: Boolean,
    highlightSection: NotificationSection?,
    onOpenNotifications: () -> Unit,
) {
    val listState = rememberLazyListState()
    val showOffline = state.connection == ConnectionState.Reconnecting
    val warningError = state.error?.takeIf { !showOffline }
    val itemKeys = buildList {
        if (!notificationsAllowed) add("notifications-permission")
        if (warningError != null) add("warning")
        add("shift")
        add("server-metrics")
        add("sections")
        add("backups")
        if (!data.opencodeGo?.accountsForDisplay().isNullOrEmpty()) add("usage")
        add("problems")
        add("snapshot")
    }
    val sectionIndex = itemKeys.indexOf("sections")
    LaunchedEffect(highlightSection) {
        if (highlightSection != null && highlightSection != NotificationSection.DASHBOARD) {
            listState.animateScrollToItem(sectionIndex)
        }
    }
    Column(modifier = Modifier.fillMaxSize()) {
        // Плашка вне списка: его позиция удерживается ключом shift и иначе прятала бы её выше экрана.
        if (showOffline) {
            OfflineBanner(
                generatedAt = data.generatedAt,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp),
            )
        }
        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            items(itemKeys, key = { it }) { key ->
                when (key) {
                    "notifications-permission" -> NotificationPermissionBanner(onOpenNotifications = onOpenNotifications)
                    "warning" -> warningError?.let { WarningBanner(error = it) }
                    "shift" -> ShiftCard(data = data)
                    "server-metrics" -> ServerMetricsCard(data = data)
                    "sections" -> SectionListCard(data = data, highlightSection = highlightSection)
                    "backups" -> BackupsCard(data = data)
                    "usage" -> OpenCodeUsageCard(data = data)
                    "problems" -> ProblemsCard(data = data)
                    "snapshot" -> Text(
                        text = stringResource(R.string.dashboard_snapshot_time, formatServerTime(data.generatedAt)),
                        style = MonoTextStyle,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.fillMaxWidth(),
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
    }
}

@Composable
private fun NotificationPermissionBanner(onOpenNotifications: () -> Unit) {
    val colors = WhisperTheme.statusColors
    Surface(
        color = colors.warnContainer,
        contentColor = colors.warn,
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(R.string.dashboard_permission_banner),
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.weight(1f),
            )
            TextButton(
                onClick = onOpenNotifications,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.dashboard_permission_action))
            }
        }
    }
}

@Composable
private fun OfflineBanner(generatedAt: String, modifier: Modifier = Modifier) {
    val colors = WhisperTheme.statusColors
    Surface(
        color = colors.warnContainer,
        contentColor = colors.warn,
        shape = RoundedCornerShape(12.dp),
        modifier = modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Surface(
                color = colors.warn,
                contentColor = colors.warnContainer,
                shape = RoundedCornerShape(4.dp),
            ) {
                Text(
                    text = stringResource(R.string.dashboard_reconnecting_badge),
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                )
            }
            Text(
                text = stringResource(
                    R.string.dashboard_offline_banner,
                    formatServerTime(generatedAt),
                ),
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun WarningBanner(error: DashboardError) {
    val colors = WhisperTheme.statusColors
    Surface(
        color = colors.errorContainer,
        contentColor = colors.error,
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
    ) {
        Text(
            text = stringResource(R.string.dashboard_error_refresh, errorMessage(error)),
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(12.dp),
        )
    }
}

@Composable
private fun ShiftCard(data: DashboardData) {
    val dispatcher = data.sections.dispatcher
    val jobs = dispatcher.activeJobs
    WhisperCard(
        containerColor = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
    ) {
        Text(
            text = stringResource(
                if (jobs.isEmpty()) R.string.dashboard_shift_idle else R.string.dashboard_shift_active,
            ),
            style = MaterialTheme.typography.headlineMedium,
        )
        if (jobs.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.Bottom) {
                Text(
                    text = jobs.size.toString(),
                    style = MaterialTheme.typography.displayLarge,
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = pluralStringResource(R.plurals.dashboard_active_jobs, jobs.size),
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.padding(bottom = 4.dp),
                )
            }
            Spacer(Modifier.height(8.dp))
            jobs.take(3).forEach { job ->
                Text(
                    text = activeJobLine(job),
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(vertical = 2.dp),
                )
            }
            val hiddenJobs = jobs.size - 3
            if (hiddenJobs > 0) {
                Text(
                    text = stringResource(R.string.dashboard_active_jobs_more, hiddenJobs),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        } else {
            Spacer(Modifier.height(4.dp))
            Text(
                text = stringResource(R.string.dashboard_no_active_jobs),
                style = MaterialTheme.typography.bodyMedium,
            )
            val last = dispatcher.lastJob
            if (last != null) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = lastJobLine(last),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

@Composable
private fun activeJobLine(job: JobDto): String {
    val issue = job.issue?.takeIf { it.isNotBlank() } ?: "—"
    val role = listOfNotNull(job.role, job.agent)
        .filter { it.isNotBlank() }
        .joinToString(" · ")
        .ifBlank { "—" }
    val startedAt = job.startedAt
    return if (startedAt != null) {
        stringResource(R.string.dashboard_active_job_details, issue, role, formatMillisTime(startedAt))
    } else {
        stringResource(R.string.dashboard_active_job_simple, issue, role)
    }
}

@Composable
private fun lastJobLine(job: JobDto): String {
    val issue = job.issue?.takeIf { it.isNotBlank() } ?: "—"
    val role = listOfNotNull(job.role, job.agent)
        .filter { it.isNotBlank() }
        .joinToString(" · ")
        .ifBlank { "—" }
    val outcome = job.outcome?.takeIf { it.isNotBlank() }
    return if (outcome != null) {
        stringResource(R.string.dashboard_last_job, issue, role, outcome)
    } else {
        stringResource(R.string.dashboard_last_job_no_outcome, issue, role)
    }
}

@Composable
private fun ServerMetricsCard(data: DashboardData) {
    val metrics = data.metrics
    val status = data.serverStatus()
    WhisperCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.dashboard_server_metrics),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.weight(1f),
            )
            StatusBadge(status)
        }
        Spacer(Modifier.height(8.dp))
        MetricRow(
            label = stringResource(R.string.dashboard_metric_cpu),
            value = formatPercent(metrics.cpuPercent),
        )
        val memory = metrics.memory
        MetricRow(
            label = stringResource(R.string.dashboard_metric_memory),
            value = if (memory != null) {
                val amount = stringResource(
                    R.string.dashboard_metric_of,
                    formatBytes(memory.usedBytes),
                    formatBytes(memory.totalBytes),
                )
                "$amount · ${formatPercent(memory.percent)}"
            } else {
                stringResource(R.string.dashboard_metric_not_available)
            },
        )
        val disk = metrics.disk
        MetricRow(
            label = stringResource(R.string.dashboard_metric_disk),
            value = if (disk != null) {
                val amount = stringResource(
                    R.string.dashboard_metric_of,
                    formatBytes(disk.usedBytes),
                    formatBytes(disk.totalBytes),
                )
                "$amount · ${formatPercent(disk.percent)}"
            } else {
                stringResource(R.string.dashboard_metric_not_available)
            },
        )
        val temperatures = metrics.temperatures
        MetricRow(
            label = stringResource(R.string.dashboard_metric_temperature),
            value = if (temperatures == null) {
                stringResource(R.string.dashboard_metric_not_available)
            } else {
                stringResource(
                    R.string.dashboard_metric_temperature_value,
                    formatTemperature(temperatures.cpu),
                    formatTemperature(temperatures.gpu),
                    formatTemperature(temperatures.nvme),
                )
            },
        )
        MetricRow(
            label = stringResource(R.string.dashboard_metric_uptime),
            value = formatUptime(metrics.uptimeSeconds),
        )
        val loadAverage = metrics.loadAverage
        MetricRow(
            label = stringResource(R.string.dashboard_metric_load),
            value = if (loadAverage != null && loadAverage.isNotEmpty()) {
                loadAverage.joinToString(" / ") { formatNumber(it, 2) }
            } else {
                stringResource(R.string.dashboard_metric_not_available)
            },
        )
        val errors = buildList {
            addAll(metrics.errors)
            data.services.error?.let { add(it) }
            data.checks.error?.let { add(it) }
            data.backup?.error?.let { add(it) }
            data.opencodeGo?.error?.let { add(it) }
        }.filter { it.isNotBlank() }
        if (errors.isNotEmpty()) {
            Spacer(Modifier.height(4.dp))
            Text(
                text = stringResource(R.string.dashboard_source_errors, errors.joinToString("; ")),
                style = MaterialTheme.typography.bodySmall,
                color = statusContentColor(status),
            )
        }
    }
}

@Composable
private fun MetricRow(label: String, value: String) {
    if (isLargeFont()) {
        // При крупном шрифте подпись занимает всю ширину, иначе она рвётся посреди слова.
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 4.dp),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = value,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    } else {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(12.dp))
            Text(
                text = value,
                style = MaterialTheme.typography.bodyMedium,
                textAlign = TextAlign.End,
                modifier = Modifier.weight(1.4f),
            )
        }
    }
}

private data class DashboardSectionRow(
    val section: NotificationSection,
    val title: String,
    val status: TileStatus,
    val summary: String,
)

@Composable
private fun SectionListCard(data: DashboardData, highlightSection: NotificationSection?) {
    val sections = data.sections
    val rows = listOf(
        DashboardSectionRow(
            section = NotificationSection.SERVER,
            title = stringResource(R.string.section_server),
            status = data.serverStatus(),
            summary = data.serverSummary(),
        ),
        buildSectionRow(
            section = NotificationSection.DOCKER,
            title = stringResource(R.string.section_docker),
            rawStatus = sections.docker.status,
            rawSummary = sections.docker.summary,
            rawError = sections.docker.error,
        ),
        buildSectionRow(
            section = NotificationSection.DISPATCHER,
            title = stringResource(R.string.section_dispatcher),
            rawStatus = sections.dispatcher.status,
            rawSummary = sections.dispatcher.summary,
            rawError = sections.dispatcher.error,
        ),
        buildSectionRow(
            section = NotificationSection.YOUTRACK,
            title = stringResource(R.string.section_youtrack),
            rawStatus = sections.youtrack.status,
            rawSummary = sections.youtrack.summary,
            rawError = sections.youtrack.error,
        ),
        buildSectionRow(
            section = NotificationSection.OPENCODE,
            title = stringResource(R.string.section_opencode),
            rawStatus = sections.opencode.status,
            rawSummary = sections.opencode.summary,
            rawError = sections.opencode.error,
        ),
        buildSectionRow(
            section = NotificationSection.JARVIS,
            title = stringResource(R.string.section_jarvis),
            rawStatus = sections.jarvis.status,
            rawSummary = sections.jarvis.summary,
            rawError = sections.jarvis.error,
        ),
    )
    WhisperCard(contentPadding = PaddingValues(vertical = 4.dp)) {
        rows.forEachIndexed { index, row ->
            if (index > 0) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            }
            SectionRow(row, highlighted = row.section == highlightSection)
        }
    }
}

@Composable
private fun buildSectionRow(
    section: NotificationSection,
    title: String,
    rawStatus: String?,
    rawSummary: String?,
    rawError: String?,
): DashboardSectionRow {
    val summary = rawSummary?.takeIf { it.isNotBlank() }
        ?: rawError?.takeIf { it.isNotBlank() }
        ?: stringResource(R.string.dashboard_section_empty)
    return DashboardSectionRow(
        section = section,
        title = title,
        status = parseTileStatus(rawStatus),
        summary = summary,
    )
}

@Composable
private fun SectionRow(row: DashboardSectionRow, highlighted: Boolean) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .background(
                if (highlighted) MaterialTheme.colorScheme.primaryContainer else androidx.compose.ui.graphics.Color.Transparent,
            )
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        StatusLamp(row.status, decorative = true)
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = row.title,
                style = MaterialTheme.typography.titleMedium,
            )
            if (row.summary.isNotBlank()) {
                Text(
                    text = row.summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        StatusBadge(row.status)
    }
}

@Composable
private fun BackupsCard(data: DashboardData) {
    val backups = data.allBackups()
    if (backups.isEmpty()) return
    WhisperCard {
        Text(
            text = stringResource(R.string.dashboard_backups_title),
            style = MaterialTheme.typography.titleLarge,
        )
        Spacer(Modifier.height(4.dp))
        backups.forEach { (label, backup) ->
            BackupRow(label = label, backup = backup)
        }
    }
}

@Composable
private fun BackupRow(label: String, backup: BackupDto) {
    val status = parseTileStatus(backup.status)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
            )
            val detail = backup.error ?: listOfNotNull(
                backup.detail,
                backup.latestFile?.let { "· $it" },
            ).joinToString(" ").ifBlank { null }
            if (!detail.isNullOrBlank()) {
                Text(
                    text = detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (backup.error != null) {
                        statusContentColor(TileStatus.ERROR)
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        StatusBadge(status)
    }
}

@Composable
private fun OpenCodeUsageCard(data: DashboardData) {
    val accounts = data.opencodeGo?.accountsForDisplay().orEmpty()
    if (accounts.isEmpty()) return
    WhisperCard {
        Text(
            text = stringResource(R.string.dashboard_usage_title),
            style = MaterialTheme.typography.titleLarge,
        )
        Spacer(Modifier.height(4.dp))
        accounts.forEach { account ->
            val status = when {
                account.error != null -> TileStatus.ERROR
                account.meters.any { it.exhausted } -> TileStatus.ERROR
                account.meters.isEmpty() -> TileStatus.UNKNOWN
                account.meters.any { (it.usedPercent ?: 0.0) >= 90.0 } -> TileStatus.WARNING
                else -> TileStatus.OK
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp, bottom = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = account.label ?: account.plan ?: "OpenCode Go",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    val plan = account.plan
                    if (!plan.isNullOrBlank() && plan != account.label) {
                        Text(
                            text = plan,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                StatusBadge(status)
            }
            val error = account.error
            if (!error.isNullOrBlank()) {
                Text(
                    text = error,
                    style = MaterialTheme.typography.bodySmall,
                    color = statusContentColor(TileStatus.ERROR),
                )
            } else if (account.meters.isEmpty()) {
                Text(
                    text = account.note ?: "—",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                account.meters.forEach { meter ->
                    val used = meter.usedPercent ?: 0.0
                    val fraction = (used / 100.0).coerceIn(0.0, 1.0).toFloat()
                    val tone = when {
                        meter.exhausted || used >= 100.0 -> TileStatus.ERROR
                        used >= 90.0 -> TileStatus.WARNING
                        else -> TileStatus.OK
                    }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 6.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = meter.label,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f),
                            )
                            val amount = if (meter.usedUsd != null && meter.limitUsd != null) {
                                " · ${formatUsd(meter.usedUsd)} из ${formatUsd(meter.limitUsd)}"
                            } else {
                                ""
                            }
                            Text(
                                text = "${used.toInt()}%$amount",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        Spacer(Modifier.height(4.dp))
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clip(RoundedCornerShape(3.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant),
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth(fraction)
                                    .height(6.dp)
                                    .background(
                                        if (tone == TileStatus.OK) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            statusContentColor(tone)
                                        },
                                    ),
                            )
                        }
                        if (!meter.resetsAt.isNullOrBlank()) {
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = stringResource(
                                    R.string.dashboard_usage_reset,
                                    formatResetIn(meter.resetsAt),
                                ),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ProblemsCard(data: DashboardData) {
    val items = data.problems.items
    val status = data.problemsStatus()
    WhisperCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(R.string.dashboard_problems_title),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.weight(1f),
            )
            if (items.isNotEmpty()) {
                Text(
                    text = pluralStringResource(R.plurals.dashboard_problems_plural, items.size, items.size),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            StatusBadge(status)
        }
        if (items.isEmpty()) {
            Spacer(Modifier.height(8.dp))
            Text(
                text = stringResource(R.string.dashboard_problems_empty_title),
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                text = stringResource(R.string.dashboard_problems_empty_text),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            Spacer(Modifier.height(8.dp))
            items.forEach { problem ->
                val severity = if (problem.severity == "error") TileStatus.ERROR else TileStatus.WARNING
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    StatusLamp(
                        status = severity,
                        modifier = Modifier.padding(top = 5.dp),
                        decorative = true,
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(
                                if (severity == TileStatus.ERROR) R.string.dashboard_problem_error
                                else R.string.dashboard_problem_warning,
                            ),
                            style = MaterialTheme.typography.labelMedium,
                            color = statusContentColor(severity),
                        )
                        Text(
                            text = problem.text,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
            }
        }
    }
}
