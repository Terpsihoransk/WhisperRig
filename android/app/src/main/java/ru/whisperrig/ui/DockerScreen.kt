@file:OptIn(ExperimentalLayoutApi::class)

package ru.whisperrig.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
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
import ru.whisperrig.data.DockerContainerDto
import ru.whisperrig.data.isRunning
import ru.whisperrig.data.status

private val DOCKER_LOG_LINES = listOf(100, 200, 500)

@Composable
fun DockerScreen(
    state: DockerUiState,
    onStart: () -> Unit,
    onRefresh: () -> Unit,
    onSelectContainer: (String) -> Unit,
    onSelectLogLines: (Int) -> Unit,
    onLoadLogs: () -> Unit,
    onOpenAction: (action: String, label: String, description: String) -> Unit,
    onDismissDialog: () -> Unit,
    onRequestConfirmation: () -> Unit,
    onDismissPending: () -> Unit,
    onConfirmAction: () -> Unit,
) {
    LaunchedEffect(Unit) { onStart() }
    val containers = state.containers
    val selected = containers?.firstOrNull { it.name == state.selectedName }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        SectionTopBar(
            title = stringResource(R.string.docker_title),
            badge = if (containers != null) {
                {
                    CountBadge(
                        stringResource(
                            R.string.docker_badge,
                            containers.count { it.isRunning() },
                            containers.size,
                        ),
                    )
                }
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
                enabled = !state.refreshing && !state.containersLoading,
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

            SectionCard {
                Column {
                    if (state.error != null && containers.isNullOrEmpty()) {
                        ErrorBanner(state.error)
                        Spacer(Modifier.height(8.dp))
                        Button(
                            onClick = onRefresh,
                            enabled = !state.containersLoading && !state.refreshing,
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
                        if (state.error != null) {
                            ErrorBanner(state.error)
                            Spacer(Modifier.height(8.dp))
                        }
                        when {
                            containers == null || state.containersLoading -> Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                CircularProgressIndicator(
                                    modifier = Modifier.width(18.dp).height(18.dp),
                                    strokeWidth = 2.dp,
                                )
                                Text(
                                    text = stringResource(R.string.docker_loading),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            containers.isEmpty() -> Text(
                                text = stringResource(R.string.docker_empty),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            else -> Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                containers.forEach { container ->
                                    ContainerRow(
                                        container = container,
                                        selected = container.name == state.selectedName,
                                        enabled = !state.actionBusy,
                                        onSelect = { onSelectContainer(container.name) },
                                        onOpenAction = onOpenAction,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (selected != null) {
                SelectedContainerCard(
                    container = selected,
                    actionBusy = state.actionBusy,
                    onOpenAction = onOpenAction,
                )
                ContainerLogsCard(
                    selected = selected,
                    state = state,
                    onSelectLogLines = onSelectLogLines,
                    onLoadLogs = onLoadLogs,
                )
            }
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
private fun ContainerRow(
    container: DockerContainerDto,
    selected: Boolean,
    enabled: Boolean,
    onSelect: () -> Unit,
    onOpenAction: (action: String, label: String, description: String) -> Unit,
) {
    val startLabel = stringResource(R.string.docker_action_start)
    val stopLabel = stringResource(R.string.docker_action_stop)
    val startDescription = stringResource(R.string.docker_action_description, startLabel, container.name)
    val stopDescription = stringResource(R.string.docker_action_description, stopLabel, container.name)
    val switchDescription = stringResource(R.string.a11y_container_switch, container.name)
    val running = container.isRunning()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clickable(onClick = onSelect)
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        StatusLamp(container.status())
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = container.name,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val portsText = if (container.ports.isNotBlank()) {
                stringResource(R.string.docker_ports, container.ports)
            } else {
                null
            }
            val meta = buildList {
                if (container.image.isNotBlank()) add(container.image)
                if (portsText != null) add(portsText)
                if (container.state.isNotBlank()) add(container.state)
                if (!container.health.isNullOrBlank()) add(container.health)
            }.joinToString(" · ")
            Text(
                text = meta.ifBlank { "—" },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (selected) {
            CountBadge(stringResource(R.string.docker_selected))
        }
        Switch(
            checked = running,
            onCheckedChange = { turnOn ->
                onSelect()
                if (turnOn) {
                    onOpenAction("docker.start", startLabel, startDescription)
                } else {
                    onOpenAction("docker.stop", stopLabel, stopDescription)
                }
            },
            enabled = enabled,
            modifier = Modifier.semantics(mergeDescendants = true) {
                contentDescription = switchDescription
            },
        )
    }
}

@Composable
private fun SelectedContainerCard(
    container: DockerContainerDto,
    actionBusy: Boolean,
    onOpenAction: (action: String, label: String, description: String) -> Unit,
) {
    val startLabel = stringResource(R.string.docker_action_start)
    val stopLabel = stringResource(R.string.docker_action_stop)
    val restartLabel = stringResource(R.string.docker_action_restart)
    val startDescription = stringResource(R.string.docker_action_description, startLabel, container.name)
    val stopDescription = stringResource(R.string.docker_action_description, stopLabel, container.name)
    val restartDescription = stringResource(R.string.docker_action_description, restartLabel, container.name)
    SectionCard {
        Column {
            Text(
                text = stringResource(R.string.docker_metrics_title, container.name),
                style = MaterialTheme.typography.titleLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (container.status.isNotBlank()) {
                Text(
                    text = container.status,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(8.dp))
            MetricValueRow(stringResource(R.string.docker_metric_image), container.image.ifBlank { "—" })
            MetricValueRow(stringResource(R.string.docker_metric_state), container.state.ifBlank { "—" })
            MetricValueRow(stringResource(R.string.docker_metric_health), container.health ?: "—")
            MetricValueRow(stringResource(R.string.docker_metric_status), container.status.ifBlank { "—" })
            MetricValueRow(
                stringResource(R.string.docker_metric_ports),
                container.ports.ifBlank { stringResource(R.string.docker_no_ports) },
            )
            Spacer(Modifier.height(8.dp))
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = { onOpenAction("docker.start", startLabel, startDescription) },
                    enabled = !actionBusy,
                    shape = MaterialTheme.shapes.large,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text(startLabel) }
                OutlinedButton(
                    onClick = { onOpenAction("docker.stop", stopLabel, stopDescription) },
                    enabled = !actionBusy,
                    shape = MaterialTheme.shapes.large,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text(stopLabel) }
                OutlinedButton(
                    onClick = { onOpenAction("docker.restart", restartLabel, restartDescription) },
                    enabled = !actionBusy,
                    shape = MaterialTheme.shapes.large,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text(restartLabel) }
            }
        }
    }
}

@Composable
private fun ContainerLogsCard(
    selected: DockerContainerDto,
    state: DockerUiState,
    onSelectLogLines: (Int) -> Unit,
    onLoadLogs: () -> Unit,
) {
    SectionCard {
        Column {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.docker_logs_title),
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = stringResource(R.string.docker_logs_hint),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                DOCKER_LOG_LINES.forEach { lines ->
                    LogChips.LabelChip(
                        label = lines.toString(),
                        selected = lines == state.logLines,
                        onClick = { onSelectLogLines(lines) },
                    )
                }
                OutlinedButton(
                    onClick = onLoadLogs,
                    enabled = !state.logsLoading && !state.actionBusy,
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
                    label = stringResource(R.string.docker_title) + ": " + selected.name,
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
