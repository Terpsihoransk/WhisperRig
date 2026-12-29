@file:OptIn(ExperimentalLayoutApi::class)

package ru.whisperrig.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ru.whisperrig.R
import ru.whisperrig.data.AuditItemDto
import ru.whisperrig.data.DashboardData
import ru.whisperrig.data.ServerCatalogDto
import ru.whisperrig.data.TileStatus
import ru.whisperrig.data.actionLabel
import ru.whisperrig.data.formatBytes
import ru.whisperrig.data.formatNumber
import ru.whisperrig.data.formatPercent
import ru.whisperrig.data.formatServerTime
import ru.whisperrig.data.formatTemperature
import ru.whisperrig.data.formatUptime
import ru.whisperrig.data.isLogsEvent
import ru.whisperrig.data.logName
import ru.whisperrig.data.unitLabel
import ru.whisperrig.ui.theme.WhisperTheme

private val SERVER_LOG_LINES = listOf(100, 200, 500)

@Composable
fun ServerScreen(
    state: ServerUiState,
    onStart: () -> Unit,
    onRefresh: () -> Unit,
    onSelectLogUnit: (String) -> Unit,
    onSelectLogLines: (Int) -> Unit,
    onLoadLogs: () -> Unit,
    onOpenAction: (action: String, label: String, unit: String?, description: String) -> Unit,
    onDismissDialog: () -> Unit,
    onRequestConfirmation: () -> Unit,
    onWordChange: (String) -> Unit,
    onDismissPending: () -> Unit,
    onConfirmAction: () -> Unit,
) {
    LaunchedEffect(Unit) { onStart() }
    val services = state.snapshot?.services?.items.orEmpty()
    val catalogUnits = state.catalog?.units?.map { it.unit }?.toSet()
    val badgeServices = if (catalogUnits != null) services.filter { it.unit in catalogUnits } else services
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        SectionTopBar(
            title = stringResource(R.string.server_title),
            badge = if (badgeServices.isNotEmpty()) {
                {
                    CountBadge(
                        stringResource(
                            R.string.server_badge,
                            badgeServices.count { it.active == true },
                            badgeServices.size,
                        ),
                    )
                }
            } else {
                null
            },
        ) {
            if (state.snapshotRefreshing) {
                CircularProgressIndicator(modifier = Modifier.width(20.dp).height(20.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(8.dp))
            }
            IconButton(
                onClick = onRefresh,
                enabled = !state.snapshotRefreshing && !state.snapshotLoading,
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

            MetricsCard(
                state = state,
                onRetry = onRefresh,
            )

            ServicesCard(
                state = state,
                onRetry = onRefresh,
                onOpenAction = onOpenAction,
            )

            LogsCard(
                state = state,
                onSelectLogUnit = onSelectLogUnit,
                onSelectLogLines = onSelectLogLines,
                onLoadLogs = onLoadLogs,
            )

            AuditCard(
                state = state,
                onRefresh = onRefresh,
            )
        }
    }

    ActionFlowDialogs(
        dialog = state.dialog,
        pending = state.pending,
        word = state.word,
        actionBusy = state.actionBusy,
        onDismissDialog = onDismissDialog,
        onRequestConfirmation = onRequestConfirmation,
        onWordChange = onWordChange,
        onDismissPending = onDismissPending,
        onConfirm = onConfirmAction,
        wordHint = state.catalog?.reboot?.word?.takeIf { it.isNotBlank() }
            ?: stringResource(R.string.server_reboot_default_word),
    )
}

@Composable
private fun MetricsCard(
    state: ServerUiState,
    onRetry: () -> Unit,
) {
    SectionCard {
        Column {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.server_metrics_title),
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.weight(1f),
                )
                state.snapshot?.let {
                    Text(
                        text = stringResource(R.string.server_data_time, formatServerTime(it.generatedAt)),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            val snapshot = state.snapshot
            if (snapshot == null) {
                state.snapshotError?.let { error ->
                    ErrorBanner(error)
                    Spacer(Modifier.height(8.dp))
                }
                if (state.snapshotLoading) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CircularProgressIndicator(modifier = Modifier.width(18.dp).height(18.dp), strokeWidth = 2.dp)
                        Text(
                            text = stringResource(R.string.server_metrics_loading),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                } else {
                    Text(
                        text = stringResource(R.string.server_metrics_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (state.snapshotError != null && !state.snapshotLoading) {
                    Spacer(Modifier.height(12.dp))
                    Button(
                        onClick = onRetry,
                        enabled = !state.snapshotRefreshing,
                        shape = MaterialTheme.shapes.large,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary,
                        ),
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(stringResource(R.string.common_retry))
                    }
                }
            } else {
                if (state.snapshotError != null) {
                    ErrorBanner(state.snapshotError)
                    Spacer(Modifier.height(8.dp))
                }
                MetricsContent(snapshot)
            }
        }
    }
}

@Composable
private fun MetricsContent(data: DashboardData) {
    val metrics = data.metrics
    val memory = metrics.memory
    MetricBar(
        label = stringResource(R.string.server_metrics_memory),
        value = if (memory != null) {
            stringResource(
                R.string.dashboard_metric_of,
                formatBytes(memory.usedBytes),
                formatBytes(memory.totalBytes),
            )
        } else {
            stringResource(R.string.server_metrics_not_available)
        },
        fraction = memory?.percent?.let { (it / 100.0).toFloat() },
    )
    val disk = metrics.disk
    MetricBar(
        label = stringResource(R.string.server_metrics_disk, disk?.mount ?: "/"),
        value = if (disk != null) {
            stringResource(
                R.string.dashboard_metric_of,
                formatBytes(disk.usedBytes),
                formatBytes(disk.totalBytes),
            )
        } else {
            stringResource(R.string.server_metrics_not_available)
        },
        fraction = disk?.percent?.let { (it / 100.0).toFloat() },
    )
    val cpuTemperature = metrics.temperatures?.cpu
    val cpuTemp = cpuTemperature?.celsius
    MetricBar(
        label = stringResource(R.string.server_metrics_cpu_temp),
        value = if (cpuTemp != null) {
            formatTemperature(cpuTemperature)
        } else {
            stringResource(R.string.server_metrics_not_available)
        },
        fraction = cpuTemp?.let { (it / 100.0).toFloat() },
    )
    val load = metrics.loadAverage
        ?.takeIf { it.isNotEmpty() }
        ?.joinToString(" / ") { formatNumber(it, 2) }
        ?: stringResource(R.string.server_metrics_not_available)
    Text(
        text = stringResource(
            R.string.server_metrics_caption,
            load,
            formatTemperature(metrics.temperatures?.gpu),
            formatTemperature(metrics.temperatures?.nvme),
            formatUptime(metrics.uptimeSeconds),
        ),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    if (metrics.errors.isNotEmpty()) {
        Spacer(Modifier.height(4.dp))
        Text(
            text = stringResource(R.string.server_metrics_errors, metrics.errors.joinToString("; ")),
            style = MaterialTheme.typography.bodySmall,
            color = WhisperTheme.statusColors.error,
        )
    }
}

@Composable
private fun ServicesCard(
    state: ServerUiState,
    onRetry: () -> Unit,
    onOpenAction: (action: String, label: String, unit: String?, description: String) -> Unit,
) {
    val catalog = state.catalog
    SectionCard {
        Column {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = stringResource(R.string.server_services_title),
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = stringResource(R.string.server_services_hint),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(8.dp))
            when {
                catalog == null && state.catalogLoading -> Text(
                    text = stringResource(R.string.server_catalog_loading),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                catalog == null -> {
                    val error = state.catalogError
                    if (error != null) {
                        ErrorBanner(error)
                        Spacer(Modifier.height(8.dp))
                        Button(
                            onClick = onRetry,
                            enabled = !state.catalogLoading,
                            shape = MaterialTheme.shapes.large,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.primary,
                                contentColor = MaterialTheme.colorScheme.onPrimary,
                            ),
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text(stringResource(R.string.common_retry))
                        }
                    } else {
                        Text(
                            text = stringResource(R.string.server_catalog_empty),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                else -> ServicesContent(catalog, state.snapshot, state.actionBusy, onOpenAction)
            }
            if (catalog != null && state.catalogError != null) {
                Spacer(Modifier.height(8.dp))
                ErrorBanner(state.catalogError)
            }
        }
    }
}

@Composable
private fun ServicesContent(
    catalog: ServerCatalogDto,
    snapshot: DashboardData?,
    actionBusy: Boolean,
    onOpenAction: (action: String, label: String, unit: String?, description: String) -> Unit,
) {
    val serviceStates = snapshot?.services?.items.orEmpty().associateBy { it.unit }
    val startOption = catalog.serviceActions.firstOrNull { it.action == "service.start" }
    val stopOption = catalog.serviceActions.firstOrNull { it.action == "service.stop" }
    val restartOption = catalog.serviceActions.firstOrNull { it.action == "service.restart" }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        catalog.units.forEach { unit ->
            val service = serviceStates[unit.unit]
            val status = when {
                service?.error != null -> TileStatus.ERROR
                service?.state == "active" -> TileStatus.OK
                service?.state == null -> TileStatus.UNKNOWN
                else -> TileStatus.ERROR
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                StatusLamp(status)
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = shortServiceLabel(unit.unit, unit.label),
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val stateLine = listOfNotNull(
                        serviceStateText(service?.state),
                        service?.error?.takeIf { it.isNotBlank() },
                    ).joinToString(" · ")
                    Text(
                        text = stateLine,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                val restartDescription = if (restartOption != null) {
                    stringResource(
                        R.string.server_action_service_description,
                        restartOption.label,
                        unit.label,
                        unit.unit,
                    )
                } else {
                    ""
                }
                val startDescription = if (startOption != null) {
                    stringResource(
                        R.string.server_action_service_description,
                        startOption.label,
                        unit.label,
                        unit.unit,
                    )
                } else {
                    ""
                }
                val stopDescription = if (stopOption != null) {
                    stringResource(
                        R.string.server_action_service_description,
                        stopOption.label,
                        unit.label,
                        unit.unit,
                    )
                } else {
                    ""
                }
                if (restartOption != null) {
                    TextButton(
                        onClick = {
                            onOpenAction(
                                restartOption.action,
                                restartOption.label,
                                unit.unit,
                                restartDescription,
                            )
                        },
                        enabled = !actionBusy,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) { Text(stringResource(R.string.server_restart_service)) }
                }
                val checked = service?.active == true || service?.state == "active"
                val switchDescription = stringResource(
                    R.string.a11y_service_switch,
                    unit.label.ifBlank { unit.unit },
                )
                Switch(
                    checked = checked,
                    onCheckedChange = { turnOn ->
                        if (turnOn && startOption != null) {
                            onOpenAction(startOption.action, startOption.label, unit.unit, startDescription)
                        } else if (!turnOn && stopOption != null) {
                            onOpenAction(stopOption.action, stopOption.label, unit.unit, stopDescription)
                        }
                    },
                    enabled = !actionBusy && (startOption != null || stopOption != null),
                    modifier = Modifier.semantics(mergeDescendants = true) {
                        contentDescription = switchDescription
                    },
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        val cleanupDescription = stringResource(R.string.server_action_cleanup_description)
        val rebootWord = catalog.reboot.word.ifBlank {
            stringResource(R.string.server_reboot_default_word)
        }
        val rebootDescription = stringResource(
            R.string.server_action_reboot_description,
            catalog.reboot.delaySeconds,
            rebootWord,
        )
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (catalog.cleanup.action.isNotBlank()) {
                OutlinedButton(
                    onClick = {
                        onOpenAction(
                            catalog.cleanup.action,
                            catalog.cleanup.label,
                            null,
                            cleanupDescription,
                        )
                    },
                    enabled = !actionBusy,
                    shape = MaterialTheme.shapes.large,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text(catalog.cleanup.label) }
            }
            if (catalog.reboot.action.isNotBlank()) {
                OutlinedButton(
                    onClick = {
                        onOpenAction(
                            catalog.reboot.action,
                            catalog.reboot.label,
                            null,
                            rebootDescription,
                        )
                    },
                    enabled = !actionBusy,
                    shape = MaterialTheme.shapes.large,
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = MaterialTheme.colorScheme.error,
                    ),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text(catalog.reboot.label) }
            }
        }
    }
}

@Composable
internal fun serviceStateText(state: String?): String = when (state) {
    null -> stringResource(R.string.server_service_unknown)
    "active" -> stringResource(R.string.server_service_active)
    "failed" -> stringResource(R.string.server_service_failed)
    "activating" -> stringResource(R.string.server_service_activating)
    "deactivating" -> stringResource(R.string.server_service_deactivating)
    else -> stringResource(R.string.server_service_inactive)
}

internal fun shortServiceLabel(unit: String, label: String): String = when (unit) {
    "opencode-server" -> "OpenCode (kate)"
    "opencode-server-stepan" -> "OpenCode (stepan)"
    "youtrack-dispatcher" -> "Диспетчер"
    "jarvis-voice" -> "Джарвис"
    "opentunnel-default" -> "OpenTunnel"
    "yandex-disk" -> "Яндекс Диск"
    "whisperrig" -> "WhisperRig"
    else -> label.ifBlank { unit }
}

@Composable
private fun LogsCard(
    state: ServerUiState,
    onSelectLogUnit: (String) -> Unit,
    onSelectLogLines: (Int) -> Unit,
    onLoadLogs: () -> Unit,
) {
    val catalog = state.catalog
    SectionCard {
        Column {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.server_logs_title),
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = stringResource(R.string.server_logs_hint),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(8.dp))
            val units = catalog?.logUnits ?: catalog?.units ?: emptyList()
            if (units.isNotEmpty()) {
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    units.forEach { unit ->
                        LogChips.LabelChip(
                            label = unit.label.ifBlank { unit.unit },
                            selected = unit.unit == state.logUnit,
                            onClick = { onSelectLogUnit(unit.unit) },
                        )
                    }
                }
                Spacer(Modifier.height(4.dp))
            }
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SERVER_LOG_LINES.forEach { lines ->
                    LogChips.LabelChip(
                        label = lines.toString(),
                        selected = lines == state.logLines,
                        onClick = { onSelectLogLines(lines) },
                    )
                }
                OutlinedButton(
                    onClick = onLoadLogs,
                    enabled = !state.logsLoading && state.logUnit.isNotBlank(),
                    shape = MaterialTheme.shapes.large,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    if (state.logsLoading) {
                        CircularProgressIndicator(
                            modifier = Modifier.width(18.dp).height(18.dp),
                            strokeWidth = 2.dp,
                        )
                        Spacer(Modifier.width(8.dp))
                    }
                    Text(
                        stringResource(
                            if (state.logsLoading) R.string.common_logs_loading
                            else R.string.common_show_logs,
                        ),
                    )
                }
            }
            state.logsError?.let { error ->
                Spacer(Modifier.height(8.dp))
                ErrorBanner(error)
            }
            val lines = state.logs?.lines.orEmpty()
            if (lines.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                LogBlock(
                    lines = lines,
                    label = stringResource(R.string.server_logs_title),
                )
            } else {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = stringResource(
                        if (state.logsLoading) R.string.common_logs_loading
                        else R.string.common_logs_empty,
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun AuditCard(
    state: ServerUiState,
    onRefresh: () -> Unit,
) {
    SectionCard {
        Column {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.server_audit_title),
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    onClick = onRefresh,
                    enabled = !state.auditLoading,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(
                        stringResource(
                            if (state.auditLoading) R.string.common_refreshing
                            else R.string.common_refresh,
                        ),
                    )
                }
            }
            state.auditError?.let {
                ErrorBanner(it)
                Spacer(Modifier.height(8.dp))
            }
            if (state.audit.isEmpty()) {
                Text(
                    text = stringResource(R.string.server_audit_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                state.audit.forEachIndexed { index, item ->
                    if (index > 0) {
                        Spacer(Modifier.height(8.dp))
                    }
                    AuditRow(item = item, catalog = state.catalog)
                }
            }
        }
    }
}

@Composable
private fun AuditRow(item: AuditItemDto, catalog: ServerCatalogDto?) {
    val title = auditTitle(item, catalog)
    val resultText = auditResultText(item)
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
        )
        val meta = buildString {
            append(formatServerTime(item.at))
            append(" · ")
            append(item.username ?: "—")
            append(" · ")
            append(resultText)
            item.message?.takeIf { it.isNotBlank() }?.let {
                append(" · ")
                append(it)
            }
        }
        Text(
            text = meta,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun auditTitle(item: AuditItemDto, catalog: ServerCatalogDto?): String {
    val base = auditEventLabel(item.event)
    if (item.isLogsEvent()) {
        val logName = item.logName()
        val target = when {
            !item.container.isNullOrBlank() -> stringResource(
                R.string.audit_target_container,
                item.container,
            )
            logName != null -> stringResource(R.string.audit_target_log, logName)
            else -> stringResource(
                R.string.audit_target_unit,
                catalog?.unitLabel(item.unit) ?: (item.unit ?: "—"),
            )
        }
        return stringResource(R.string.audit_title_logs, base, target)
    }
    val actionLabel = catalog?.actionLabel(item.action) ?: (item.action ?: "—")
    val target = when {
        !item.container.isNullOrBlank() -> stringResource(
            R.string.audit_target_container_name,
            item.container,
        )
        !item.unit.isNullOrBlank() -> catalog?.unitLabel(item.unit) ?: item.unit
        else -> null
    }
    return if (target != null) {
        stringResource(R.string.audit_title_action_target, base, actionLabel, target)
    } else {
        stringResource(R.string.audit_title_action, base, actionLabel)
    }
}

@Composable
private fun auditEventLabel(event: String): String = when (event) {
    "action_requested" -> stringResource(R.string.audit_event_requested)
    "action_executed" -> stringResource(R.string.audit_event_executed)
    "action_refused" -> stringResource(R.string.audit_event_refused)
    "logs_refused" -> stringResource(R.string.audit_event_logs_refused)
    else -> event
}

@Composable
private fun auditResultText(item: AuditItemDto): String {
    if (item.event == "action_executed") {
        return stringResource(
            if (item.result == "success") R.string.audit_result_success else R.string.audit_result_error,
        )
    }
    if (item.event == "action_requested") {
        return stringResource(R.string.audit_result_pending)
    }
    if (item.event == "logs_refused" && item.action != "dispatcher.logs") {
        return stringResource(R.string.audit_result_unit_not_allowed)
    }
    return when (item.result) {
        "success" -> stringResource(R.string.audit_result_success)
        "error" -> stringResource(R.string.audit_result_error)
        "action_not_allowed" -> stringResource(R.string.audit_result_action_not_allowed)
        "unit_not_allowed" -> stringResource(R.string.audit_result_unit_not_allowed)
        "unit_required" -> stringResource(R.string.audit_result_unit_required)
        "container_not_allowed" -> stringResource(R.string.audit_result_container_not_allowed)
        "container_required" -> stringResource(R.string.audit_result_container_required)
        "docker_unavailable" -> stringResource(R.string.audit_result_docker_unavailable)
        "log_not_allowed" -> stringResource(R.string.audit_result_log_not_allowed)
        "log_not_found" -> stringResource(R.string.audit_result_log_not_found)
        "unexpected_unit", "unexpected_container" -> stringResource(R.string.audit_result_unexpected_param)
        "confirmation_not_found" -> stringResource(R.string.audit_result_confirmation_not_found)
        "confirmation_expired" -> stringResource(R.string.audit_result_confirmation_expired)
        "confirmation_user_mismatch" -> stringResource(R.string.audit_result_confirmation_user_mismatch)
        "confirm_word_invalid" -> stringResource(R.string.audit_result_confirm_word_invalid)
        null -> "—"
        else -> item.result.orEmpty()
    }
}

/** Чипы выбора юнита и числа строк для экранов логов. */
object LogChips {
    @Composable
    fun LabelChip(label: String, selected: Boolean, onClick: () -> Unit) {
        FilterChip(
            selected = selected,
            onClick = onClick,
            label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            modifier = Modifier.heightIn(min = 48.dp),
        )
    }
}
