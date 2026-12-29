package ru.whisperrig.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ru.whisperrig.R
import ru.whisperrig.data.ConfirmationDto
import ru.whisperrig.data.DISPATCHER_UNIT
import ru.whisperrig.data.formatServerTime
import ru.whisperrig.ui.theme.MonoTextStyle
import ru.whisperrig.ui.theme.WhisperTheme

@Composable
fun SectionTopBar(
    title: String,
    subtitle: String? = null,
    badge: (@Composable () -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .padding(start = 16.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (badge != null) {
            badge()
        }
        actions()
    }
}

@Composable
fun CountBadge(text: String, modifier: Modifier = Modifier) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        shape = RoundedCornerShape(4.dp),
        modifier = modifier,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
        )
    }
}

@Composable
fun ErrorBanner(error: DashboardError, modifier: Modifier = Modifier) {
    val colors = WhisperTheme.statusColors
    Surface(
        color = colors.errorContainer,
        contentColor = colors.error,
        shape = RoundedCornerShape(12.dp),
        modifier = modifier.fillMaxWidth(),
    ) {
        Text(
            text = errorMessage(error),
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(12.dp),
        )
    }
}

@Composable
fun NoticeBanner(text: String, ok: Boolean, modifier: Modifier = Modifier) {
    val colors = WhisperTheme.statusColors
    Surface(
        color = if (ok) colors.okContainer else colors.errorContainer,
        contentColor = if (ok) colors.ok else colors.error,
        shape = RoundedCornerShape(12.dp),
        modifier = modifier.fillMaxWidth(),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(12.dp),
        )
    }
}

@Composable
fun MetricValueRow(label: String, value: String) {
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

@Composable
fun MetricBar(
    label: String,
    value: String,
    fraction: Float?,
    modifier: Modifier = Modifier,
) {
    val safeFraction = (fraction ?: 0f).coerceIn(0f, 1f)
    val colors = WhisperTheme.statusColors
    val barColor = when {
        fraction == null -> colors.off
        safeFraction >= 0.85f -> colors.error
        safeFraction >= 0.7f -> colors.warn
        else -> MaterialTheme.colorScheme.primary
    }
    Column(modifier = modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = label,
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = value,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(6.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(6.dp)
                .clip(RoundedCornerShape(3.dp))
                .background(MaterialTheme.colorScheme.outlineVariant),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(safeFraction)
                    .height(6.dp)
                    .background(barColor),
            )
        }
    }
}

@Composable
fun LogBlock(lines: List<String>, label: String, wrapLines: Boolean = false) {
    val scroll = rememberScrollState()
    val horizontal = rememberScrollState()
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        SelectionContainer {
            Text(
                text = lines.joinToString("\n"),
                style = MonoTextStyle,
                color = MaterialTheme.colorScheme.onSurface,
                softWrap = wrapLines,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 72.dp, max = 320.dp)
                    .verticalScroll(scroll)
                    .then(if (wrapLines) Modifier else Modifier.horizontalScroll(horizontal))
                    .padding(12.dp)
                    .semantics { contentDescription = label },
            )
        }
    }
}

@Composable
fun ActionFlowDialogs(
    dialog: ActionDialogState?,
    pending: ConfirmationDto?,
    word: String,
    actionBusy: Boolean,
    onDismissDialog: () -> Unit,
    onRequestConfirmation: () -> Unit,
    onWordChange: (String) -> Unit,
    onDismissPending: () -> Unit,
    onConfirm: () -> Unit,
    wordHint: String? = null,
) {
    if (dialog != null) {
        AlertDialog(
            onDismissRequest = { if (!actionBusy) onDismissDialog() },
            title = { Text(dialog.label, style = MaterialTheme.typography.titleLarge) },
            text = {
                Text(
                    text = dialog.description,
                    style = MaterialTheme.typography.bodyLarge,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = onRequestConfirmation,
                    enabled = !actionBusy,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(
                        stringResource(
                            if (actionBusy) R.string.common_requesting else R.string.common_continue,
                        ),
                    )
                }
            },
            dismissButton = {
                TextButton(
                    onClick = onDismissDialog,
                    enabled = !actionBusy,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.common_cancel))
                }
            },
        )
    }
    if (pending != null) {
        val stoppingDispatcher =
            actionBusy && pending.action == "service.stop" && pending.unit == DISPATCHER_UNIT
        AlertDialog(
            onDismissRequest = { if (!actionBusy) onDismissPending() },
            title = {
                Text(
                    text = stringResource(R.string.action_confirm_title, pending.label),
                    style = MaterialTheme.typography.titleLarge,
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val expiry = formatServerTime(pending.expiresAt)
                    val meta = when {
                        pending.container != null -> stringResource(
                            R.string.action_confirm_container,
                            pending.container,
                            expiry,
                        )
                        pending.unit != null -> stringResource(
                            R.string.action_confirm_unit,
                            pending.unit,
                            expiry,
                        )
                        else -> stringResource(R.string.action_confirm_expiry, expiry)
                    }
                    Text(
                        text = meta,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (stoppingDispatcher) {
                        Text(
                            text = stringResource(R.string.action_dispatcher_stopping),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    if (pending.requiresWord) {
                        OutlinedTextField(
                            value = word,
                            onValueChange = onWordChange,
                            label = {
                                Text(
                                    stringResource(
                                        R.string.action_confirm_word,
                                        wordHint ?: pending.label,
                                    ),
                                )
                            },
                            singleLine = true,
                            enabled = !actionBusy,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = onConfirm,
                    enabled = !actionBusy && (!pending.requiresWord || word.isNotBlank()),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(
                        stringResource(
                            when {
                                !actionBusy -> R.string.common_confirm
                                stoppingDispatcher -> R.string.action_dispatcher_stopping_button
                                else -> R.string.common_confirming
                            },
                        ),
                    )
                }
            },
            dismissButton = {
                TextButton(
                    onClick = onDismissPending,
                    enabled = !actionBusy,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.common_cancel))
                }
            },
        )
    }
}

@Composable
fun SectionCard(
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(16.dp),
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainer,
    content: @Composable () -> Unit,
) {
    Surface(
        color = containerColor,
        contentColor = MaterialTheme.colorScheme.onSurface,
        shape = MaterialTheme.shapes.medium,
        modifier = modifier.fillMaxWidth(),
    ) {
        Box(modifier = Modifier.padding(contentPadding)) {
            content()
        }
    }
}
