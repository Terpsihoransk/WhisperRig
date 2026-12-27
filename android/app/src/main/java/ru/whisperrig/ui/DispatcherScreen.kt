package ru.whisperrig.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ru.whisperrig.R
import ru.whisperrig.data.DISPATCHER_UNIT
import ru.whisperrig.data.DispatcherActionEntryDto
import ru.whisperrig.data.DispatcherErrorEntryDto
import ru.whisperrig.data.DispatcherJobDto
import ru.whisperrig.data.DispatcherLogDto
import ru.whisperrig.data.DispatcherServiceDto
import ru.whisperrig.data.DispatcherStatusDto
import ru.whisperrig.data.TileStatus
import ru.whisperrig.data.formatElapsed
import ru.whisperrig.data.formatKilobytes
import ru.whisperrig.data.formatMillisTime
import ru.whisperrig.data.formatServerDateTime
import ru.whisperrig.data.formatServerTime
import ru.whisperrig.data.outcomeStatus

private val DISPATCHER_LOG_LINES = listOf(100, 200, 500)

@Composable
fun DispatcherScreen(
    state: DispatcherUiState,
    onStart: () -> Unit,
    onRefresh: () -> Unit,
    onOpenAction: (action: String, label: String, description: String) -> Unit,
    onDismissDialog: () -> Unit,
    onRequestConfirmation: () -> Unit,
    onDismissPending: () -> Unit,
    onConfirmAction: () -> Unit,
    onOpenLog: (String) -> Unit,
    onSelectLogLines: (Int) -> Unit,
    onReloadLog: () -> Unit,
) {
    LaunchedEffect(Unit) { onStart() }
    val status = state.status
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        SectionTopBar(
            title = stringResource(R.string.dispatcher_title),
            badge = if (status != null) {
                { CountBadge(stringResource(R.string.dispatcher_badge_jobs, status.activeJobs.size)) }
            } else {
                null
            },
        ) {
            if (state.refreshing) {
                CircularProgressIndicator(modifier = Modifier.width(20.dp).height(20.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(8.dp))
            }
            IconButton(
                onClick = onRefresh,
                enabled = !state.refreshing && !state.loading,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.Refresh,
                    contentDescription = stringResource(R.string.common_refresh),
                )
            }
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            state.actionError?.let { ErrorBanner(it) }
            state.actionResult?.let { notice ->
                NoticeBanner(text = notice.message, ok = notice.ok)
            }
            state.error?.let { error ->
                if (status == null) {
                    SectionCard {
                        Column {
                            ErrorBanner(error)
                            Spacer(Modifier.height(12.dp))
                            Button(
                                onClick = onRefresh,
                                enabled = !state.loading && !state.refreshing,
                                shape = MaterialTheme.shapes.large,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = MaterialTheme.colorScheme.primary,
                                    contentColor = MaterialTheme.colorScheme.onPrimary,
                                ),
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) { Text(stringResource(R.string.common_retry)) }
                        }
                    }
                } else {
                    ErrorBanner(error)
                }
            }

            when {
                status != null -> {
                    DispatcherServiceCard(
                        status = status,
                        actionBusy = state.actionBusy,
                        onOpenAction = onOpenAction,
                    )
                    if (status.warnings.isNotEmpty()) {
                        WarningsCard(status.warnings)
                    }
                    ActiveJobsCard(
                        jobs = status.activeJobs,
                        selectedLog = state.selectedLog,
                        logLoading = state.logLoading,
                        onOpenLog = onOpenLog,
                    )
                    LastJobCard(status.lastJob, selectedLog = state.selectedLog, onOpenLog = onOpenLog)
                    ErrorsCard(status)
                    LogsCard(
                        logs = status.logs,
                        selectedLog = state.selectedLog,
                        logLoading = state.logLoading,
                        onOpenLog = onOpenLog,
                    )
                }
                state.loading -> SectionCard {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.width(18.dp).height(18.dp),
                            strokeWidth = 2.dp,
                        )
                        Text(
                            text = stringResource(R.string.dispatcher_loading),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            LogViewerCard(
                state = state,
                onSelectLogLines = onSelectLogLines,
                onReloadLog = onReloadLog,
            )
        }
    }

    ActionFlowDialogs(
        dialog = state.dialog,
        pending = state.pending,
        word = "",
        actionBusy = state.actionBusy,
        onDismissDialog = onDismissDialog,
        onRequestConfirmation = onRequestConfirmation,
        onWordChange = {},
        onDismissPending = onDismissPending,
        onConfirm = onConfirmAction,
    )
}

@Composable
private fun DispatcherServiceCard(
    status: DispatcherStatusDto,
    actionBusy: Boolean,
    onOpenAction: (action: String, label: String, description: String) -> Unit,
) {
    val service = status.service
    val startLabel = stringResource(R.string.dispatcher_action_start)
    val stopLabel = stringResource(R.string.dispatcher_action_stop)
    val restartLabel = stringResource(R.string.dispatcher_action_restart)
    val startDescription = stringResource(R.string.dispatcher_action_description, startLabel, DISPATCHER_UNIT)
    val stopDescription = stringResource(R.string.dispatcher_action_description, stopLabel, DISPATCHER_UNIT)
    val restartDescription = stringResource(R.string.dispatcher_action_description, restartLabel, DISPATCHER_UNIT)
    SectionCard {
        Column {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.dispatcher_service_title),
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = stringResource(R.string.dispatcher_data_time, formatServerTime(status.generatedAt)),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(8.dp))
            ServiceStatusLine(service)
            Spacer(Modifier.height(8.dp))
            MetricValueRow(
                stringResource(R.string.dispatcher_metric_last_poll),
                formatMillisTime(status.lastPollAt),
            )
            MetricValueRow(
                stringResource(R.string.dispatcher_metric_ok_poll),
                formatMillisTime(status.lastPollOkAt),
            )
            MetricValueRow(
                stringResource(R.string.dispatcher_metric_duration),
                status.lastPollDurationMs?.let {
                    stringResource(R.string.dispatcher_metric_ms, it.toLong())
                } ?: "—",
            )
            MetricValueRow(
                stringResource(R.string.dispatcher_metric_interval),
                status.pollIntervalSeconds?.let {
                    stringResource(R.string.dispatcher_metric_seconds, it.toLong())
                } ?: "—",
            )
            MetricValueRow(
                stringResource(R.string.dispatcher_metric_started),
                formatMillisTime(status.startedAt),
            )
            MetricValueRow(
                stringResource(R.string.dispatcher_metric_active_agents),
                status.activeJobs.size.toString(),
            )
            MetricValueRow(
                stringResource(R.string.dispatcher_metric_last_project),
                status.lastProject?.takeIf { it.isNotBlank() } ?: "—",
            )
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = { onOpenAction("service.start", startLabel, startDescription) },
                    enabled = !actionBusy,
                    shape = MaterialTheme.shapes.large,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text(startLabel) }
                OutlinedButton(
                    onClick = { onOpenAction("service.stop", stopLabel, stopDescription) },
                    enabled = !actionBusy,
                    shape = MaterialTheme.shapes.large,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text(stopLabel) }
                OutlinedButton(
                    onClick = { onOpenAction("service.restart", restartLabel, restartDescription) },
                    enabled = !actionBusy,
                    shape = MaterialTheme.shapes.large,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text(restartLabel) }
            }
        }
    }
}

@Composable
private fun ServiceStatusLine(service: DispatcherServiceDto) {
    val pidSuffix = if (!service.mainPid.isNullOrBlank()) {
        stringResource(R.string.dispatcher_pid_suffix, service.mainPid)
    } else {
        ""
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        StatusLamp(if (service.active) TileStatus.OK else TileStatus.ERROR)
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = service.label.ifBlank { stringResource(R.string.dispatcher_service_title) },
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                text = stringResource(
                    R.string.dispatcher_service_meta,
                    service.unit.ifBlank { DISPATCHER_UNIT },
                    serviceStateText(service.state),
                    pidSuffix,
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun WarningsCard(warnings: List<String>) {
    SectionCard {
        Column {
            Text(
                text = stringResource(R.string.dispatcher_warnings_title),
                style = MaterialTheme.typography.titleLarge,
            )
            Spacer(Modifier.height(8.dp))
            warnings.forEach { warning ->
                Text(
                    text = warning,
                    style = MaterialTheme.typography.bodySmall,
                    color = ru.whisperrig.ui.theme.WhisperTheme.statusColors.warn,
                    modifier = Modifier.padding(vertical = 2.dp),
                )
            }
        }
    }
}

@Composable
private fun ActiveJobsCard(
    jobs: List<DispatcherJobDto>,
    selectedLog: String?,
    logLoading: Boolean,
    onOpenLog: (String) -> Unit,
) {
    SectionCard {
        Column {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.dispatcher_active_title),
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = stringResource(R.string.dispatcher_active_count, jobs.size),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(8.dp))
            if (jobs.isEmpty()) {
                Text(
                    text = stringResource(R.string.dispatcher_active_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                jobs.forEachIndexed { index, job ->
                    if (index > 0) {
                        Spacer(Modifier.height(12.dp))
                    }
                    ActiveJobRow(job, selectedLog, logLoading, onOpenLog)
                }
            }
        }
    }
}

@Composable
private fun ActiveJobRow(
    job: DispatcherJobDto,
    selectedLog: String?,
    logLoading: Boolean,
    onOpenLog: (String) -> Unit,
) {
    SectionCard(containerColor = MaterialTheme.colorScheme.primaryContainer) {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StatusLamp(TileStatus.OK)
                Text(
                    text = stringResource(
                        R.string.dispatcher_job_line,
                        textOr(job.issue),
                        textOr(job.role),
                    ),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = textOr(job.project),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(4.dp))
            Text(
                text = stringResource(
                    R.string.dispatcher_job_agent,
                    textOr(job.agent),
                    textOr(job.user),
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = stringResource(
                    R.string.dispatcher_job_runtime,
                    job.pid?.toString() ?: "—",
                    formatMillisTime(job.startedAt),
                    formatElapsed(job.elapsedSeconds),
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            JobLogButton(job, selectedLog, logLoading, onOpenLog)
        }
    }
}

@Composable
private fun JobLogButton(
    job: DispatcherJobDto,
    selectedLog: String?,
    logLoading: Boolean,
    onOpenLog: (String) -> Unit,
) {
    val logName = job.logName?.takeIf { it.isNotBlank() }
    if (logName == null) {
        Spacer(Modifier.height(4.dp))
        Text(
            text = stringResource(R.string.dispatcher_no_log),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        return
    }
    Spacer(Modifier.height(4.dp))
    TextButton(
        onClick = { onOpenLog(logName) },
        enabled = !logLoading,
        modifier = Modifier.heightIn(min = 48.dp),
    ) {
        Text(
            stringResource(
                if (selectedLog == logName) R.string.dispatcher_log_opened
                else R.string.dispatcher_open_log,
            ),
        )
    }
}

@Composable
private fun LastJobCard(
    lastJob: DispatcherJobDto?,
    selectedLog: String?,
    onOpenLog: (String) -> Unit,
) {
    SectionCard {
        Column {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.dispatcher_last_title),
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.weight(1f),
                )
                if (lastJob != null) {
                    StatusBadge(outcomeStatus(lastJob.outcome))
                }
            }
            Spacer(Modifier.height(8.dp))
            if (lastJob == null) {
                Text(
                    text = stringResource(R.string.dispatcher_last_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                MetricValueRow(stringResource(R.string.dispatcher_field_issue), textOr(lastJob.issue))
                MetricValueRow(stringResource(R.string.dispatcher_field_role), textOr(lastJob.role))
                MetricValueRow(stringResource(R.string.dispatcher_field_agent), textOr(lastJob.agent))
                MetricValueRow(stringResource(R.string.dispatcher_field_user), textOr(lastJob.user))
                MetricValueRow(stringResource(R.string.dispatcher_field_project), textOr(lastJob.project))
                MetricValueRow(stringResource(R.string.dispatcher_field_outcome), textOr(lastJob.outcome))
                MetricValueRow(
                    stringResource(R.string.dispatcher_field_finished),
                    formatMillisTime(lastJob.finishedAt),
                )
                val logValue = lastJob.logName?.takeIf { it.isNotBlank() }?.let { name ->
                    if (lastJob.logSizeKb != null) {
                        stringResource(R.string.dispatcher_log_value, name, formatKilobytes(lastJob.logSizeKb))
                    } else {
                        name
                    }
                } ?: "—"
                MetricValueRow(stringResource(R.string.dispatcher_field_log), logValue)
                JobLogButton(lastJob, selectedLog, logLoading = false, onOpenLog = onOpenLog)
            }
        }
    }
}

@Composable
private fun ErrorsCard(status: DispatcherStatusDto) {
    val errors = status.dispatcherErrors
    SectionCard {
        Column {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.dispatcher_errors_title),
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = stringResource(R.string.dispatcher_errors_hint),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(8.dp))
            MetricValueRow(
                stringResource(R.string.dispatcher_errors_count),
                errors.errorCount.toString(),
            )
            MetricValueRow(
                stringResource(R.string.dispatcher_network_count),
                errors.networkErrorCount.toString(),
            )
            MetricValueRow(
                stringResource(R.string.dispatcher_poll_failures),
                errors.consecutivePollFailures.toString(),
            )
            MetricValueRow(
                stringResource(R.string.dispatcher_last_action),
                textOr(status.lastAction?.text),
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = stringResource(R.string.dispatcher_last_error),
                style = MaterialTheme.typography.titleMedium,
            )
            ErrorLine(errors.lastError, emptyRes = R.string.dispatcher_no_errors)
            ErrorList(
                items = errors.recentErrors,
                emptyRes = R.string.dispatcher_recent_errors_empty,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = stringResource(R.string.dispatcher_last_network_error),
                style = MaterialTheme.typography.titleMedium,
            )
            ErrorLine(errors.lastNetworkError, emptyRes = R.string.dispatcher_no_network_errors)
            ErrorList(
                items = errors.recentNetworkErrors,
                emptyRes = R.string.dispatcher_recent_network_empty,
            )
            if (status.recentActions.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = stringResource(R.string.dispatcher_recent_actions_title),
                    style = MaterialTheme.typography.titleMedium,
                )
                status.recentActions.reversed().forEach { action ->
                    ActionLine(action)
                }
            }
        }
    }
}

@Composable
private fun ErrorLine(entry: DispatcherErrorEntryDto?, emptyRes: Int) {
    if (entry == null) {
        Text(
            text = stringResource(emptyRes),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    } else {
        Text(
            text = "${formatMillisTime(entry.at)} · ${entry.text ?: "—"}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun ErrorList(items: List<DispatcherErrorEntryDto>, emptyRes: Int) {
    if (items.isEmpty()) {
        Text(
            text = stringResource(emptyRes),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        return
    }
    items.forEach { entry ->
        Text(
            text = "${formatMillisTime(entry.at)} · ${entry.text ?: "—"}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(vertical = 2.dp),
        )
    }
}

@Composable
private fun ActionLine(action: DispatcherActionEntryDto) {
    val suffix = if (!action.project.isNullOrBlank()) " · ${action.project}" else ""
    Text(
        text = "${action.text ?: "—"} · ${formatMillisTime(action.at)}$suffix",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(vertical = 2.dp),
    )
}

@Composable
private fun LogsCard(
    logs: List<DispatcherLogDto>,
    selectedLog: String?,
    logLoading: Boolean,
    onOpenLog: (String) -> Unit,
) {
    SectionCard {
        Column {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.dispatcher_logs_title),
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = "runs/*.log",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(8.dp))
            if (logs.isEmpty()) {
                Text(
                    text = stringResource(R.string.dispatcher_logs_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                logs.forEach { log ->
                    LogListRow(log, selectedLog, logLoading, onOpenLog)
                }
            }
        }
    }
}

@Composable
private fun LogListRow(
    log: DispatcherLogDto,
    selectedLog: String?,
    logLoading: Boolean,
    onOpenLog: (String) -> Unit,
) {
    val meta = stringResource(
        R.string.dispatcher_log_meta,
        formatServerDateTime(log.modifiedAt),
        formatKilobytes(log.sizeKb ?: 0.0),
    )
    val issueText = log.issue?.takeIf { it.isNotBlank() }?.let {
        stringResource(R.string.dispatcher_log_issue, it)
    } ?: stringResource(R.string.dispatcher_log_no_issue)
    val roleText = log.role?.takeIf { it.isNotBlank() }?.let {
        stringResource(R.string.dispatcher_log_role, it)
    } ?: ""
    val selected = log.name == selectedLog
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clickable(enabled = !logLoading) { onOpenLog(log.name) }
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        StatusLamp(if (selected) TileStatus.OK else TileStatus.UNKNOWN)
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = log.name,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = meta,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = issueText + roleText,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        TextButton(
            onClick = { onOpenLog(log.name) },
            enabled = !logLoading,
            modifier = Modifier.heightIn(min = 48.dp),
        ) {
            Text(
                stringResource(
                    if (selected) R.string.dispatcher_log_opened else R.string.dispatcher_log_open,
                ),
            )
        }
    }
}

@Composable
private fun LogViewerCard(
    state: DispatcherUiState,
    onSelectLogLines: (Int) -> Unit,
    onReloadLog: () -> Unit,
) {
    SectionCard {
        Column {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.dispatcher_log_viewer_title),
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.weight(1f),
                )
                state.selectedLog?.let {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                DISPATCHER_LOG_LINES.forEach { lines ->
                    LogChips.LabelChip(
                        label = lines.toString(),
                        selected = lines == state.logLines,
                        onClick = { onSelectLogLines(lines) },
                    )
                }
                OutlinedButton(
                    onClick = onReloadLog,
                    enabled = state.selectedLog != null && !state.logLoading,
                    shape = MaterialTheme.shapes.large,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    if (state.logLoading) {
                        CircularProgressIndicator(
                            modifier = Modifier.width(18.dp).height(18.dp),
                            strokeWidth = 2.dp,
                        )
                        Spacer(Modifier.width(8.dp))
                    }
                    Text(
                        stringResource(
                            if (state.logLoading) R.string.common_logs_loading
                            else R.string.common_show_logs,
                        ),
                    )
                }
            }
            state.logError?.let { ErrorBanner(it) }
            val lines = state.logData?.lines.orEmpty()
            if (lines.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                LogBlock(
                    lines = lines,
                    label = stringResource(R.string.dispatcher_log_viewer_title),
                )
            } else {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = stringResource(
                        when {
                            state.logLoading -> R.string.dispatcher_log_loading
                            state.selectedLog != null -> R.string.common_logs_empty
                            else -> R.string.dispatcher_log_choose
                        },
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

private fun textOr(value: String?): String = value?.takeIf { it.isNotBlank() } ?: "—"
