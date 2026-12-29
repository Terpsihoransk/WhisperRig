package ru.whisperrig.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.ContextWrapper
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import ru.whisperrig.R
import ru.whisperrig.data.JARVIS_MAX_VOICE_SECONDS
import ru.whisperrig.data.JARVIS_SERVICE_UNIT
import ru.whisperrig.data.JarvisReminderDto
import ru.whisperrig.data.JarvisStatusPayloadDto
import ru.whisperrig.data.JarvisStatusResponseDto
import ru.whisperrig.data.TileStatus
import ru.whisperrig.data.formatJarvisAuditLine
import ru.whisperrig.data.formatJarvisDue
import ru.whisperrig.data.jarvisRepeatMinutes
import ru.whisperrig.ui.theme.WhisperTheme

@Composable
fun JarvisScreen(
    state: JarvisUiState,
    onStart: () -> Unit,
    onRefresh: () -> Unit,
    onOpenServiceAction: (action: String, label: String, description: String) -> Unit,
    onDismissDialog: () -> Unit,
    onRequestConfirmation: () -> Unit,
    onDismissPending: () -> Unit,
    onConfirmAction: () -> Unit,
    onToggleAlarm: () -> Unit,
    onTestAlarm: () -> Unit,
    onToggleOpenCode: () -> Unit,
    onOpenCreateReminder: () -> Unit,
    onOpenEditReminder: (JarvisReminderDto) -> Unit,
    onCloseReminderForm: () -> Unit,
    onReminderKindChange: (String) -> Unit,
    onReminderTextChange: (String) -> Unit,
    onReminderDueChange: (String) -> Unit,
    onSubmitReminder: () -> Unit,
    onRequestDeleteReminder: (JarvisReminderDto) -> Unit,
    onDismissDeleteReminder: () -> Unit,
    onConfirmDeleteReminder: () -> Unit,
    onCommandInputChange: (String) -> Unit,
    onSubmitCommand: () -> Unit,
    onSynthesizeChange: (Boolean) -> Unit,
    onStartVoice: () -> Unit,
    onStopVoice: () -> Unit,
    onCancelVoice: () -> Unit,
    onVoicePermissionDenied: () -> Unit,
    onPlayVoiceAnswer: () -> Unit,
) {
    LaunchedEffect(Unit) { onStart() }
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    // Поворот экрана пересоздаёт активность: запись в ViewModel продолжается, отменяем
    // голос только при уходе в фон.
    val activity = findActivity(context)
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP && activity?.isChangingConfigurations != true) onCancelVoice()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val micPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) onStartVoice() else onVoicePermissionDenied()
    }
    val onMicClick: () -> Unit = {
        when (state.voiceState) {
            JarvisVoiceState.Recording -> onStopVoice()
            JarvisVoiceState.Idle -> {
                if (state.jarvisAvailable) {
                    val granted = context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
                        PackageManager.PERMISSION_GRANTED
                    if (granted) onStartVoice() else micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                }
            }
            JarvisVoiceState.Processing -> Unit
        }
    }

    val status = state.status
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        SectionTopBar(
            title = stringResource(R.string.jarvis_title),
            badge = status?.service?.let { service ->
                { ServiceStatusBadge(service.active) }
            },
        ) {
            if (state.refreshing) {
                CircularProgressIndicator(
                    modifier = Modifier.width(20.dp).height(20.dp),
                    strokeWidth = 2.dp,
                )
                Spacer(Modifier.width(8.dp))
            }
            IconButton(
                onClick = onRefresh,
                enabled = !state.refreshing && !state.loading && !state.busy,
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
            state.error?.let { ErrorBanner(it) }
            state.actionError?.let { ErrorBanner(it) }
            state.notice?.let { notice ->
                NoticeBanner(text = noticeText(notice), ok = noticeIsOk(notice))
            }

            when {
                status == null && (state.loading || state.refreshing) -> LoadingState()
                status == null && state.error != null -> RetryState(onRetry = onRefresh)
                status == null -> RetryState(onRetry = onRefresh)
                else -> {
                    ServiceCard(
                        status = status,
                        busy = state.busy,
                        onOpenAction = onOpenServiceAction,
                    )
                    VoiceCard(
                        state = state,
                        context = context,
                        onMicClick = onMicClick,
                        onSynthesizeChange = onSynthesizeChange,
                        onPlayVoiceAnswer = onPlayVoiceAnswer,
                    )
                    val jarvis = status.jarvis
                    if (state.jarvisAvailable && jarvis != null) {
                        AlarmAndRemindersCard(
                            jarvis = jarvis,
                            busy = state.busy,
                            onToggleAlarm = onToggleAlarm,
                            onTestAlarm = onTestAlarm,
                            onToggleOpenCode = onToggleOpenCode,
                            onCreateReminder = onOpenCreateReminder,
                            onEditReminder = onOpenEditReminder,
                            onDeleteReminder = onRequestDeleteReminder,
                        )
                    } else {
                        UnavailableDataCard(serviceActive = state.serviceActive)
                    }
                    CommandCard(
                        state = state,
                        onCommandInputChange = onCommandInputChange,
                        onSubmitCommand = onSubmitCommand,
                    )
                    AuditCard(state = state)
                }
            }
        }
    }

    ActionFlowDialogs(
        dialog = state.dialog,
        pending = state.pending,
        word = "",
        actionBusy = state.busy,
        onDismissDialog = onDismissDialog,
        onRequestConfirmation = onRequestConfirmation,
        onWordChange = {},
        onDismissPending = onDismissPending,
        onConfirm = onConfirmAction,
    )

    state.reminderForm?.let { form ->
        ReminderFormDialog(
            form = form,
            busy = state.busy,
            localError = state.reminderFormLocalError,
            serverError = state.reminderFormError,
            onKindChange = onReminderKindChange,
            onTextChange = onReminderTextChange,
            onDueChange = onReminderDueChange,
            onDismiss = onCloseReminderForm,
            onSubmit = onSubmitReminder,
        )
    }

    state.deleteTarget?.let { target ->
        DeleteReminderDialog(
            target = target,
            busy = state.busy,
            onDismiss = onDismissDeleteReminder,
            onConfirm = onConfirmDeleteReminder,
        )
    }
}

@Composable
private fun LoadingState() {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        CircularProgressIndicator(modifier = Modifier.width(20.dp).height(20.dp), strokeWidth = 2.dp)
        Spacer(Modifier.width(12.dp))
        Text(
            text = stringResource(R.string.jarvis_loading),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun RetryState(onRetry: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Button(
            onClick = onRetry,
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
}

@Composable
private fun ServiceStatusBadge(active: Boolean?) {
    val status = when (active) {
        true -> TileStatus.OK
        false -> TileStatus.ERROR
        null -> TileStatus.UNKNOWN
    }
    val label = stringResource(
        when (active) {
            true -> R.string.jarvis_service_active
            false -> R.string.jarvis_service_stopped
            null -> R.string.jarvis_service_unknown
        },
    )
    Surface(
        color = statusContainerColor(status),
        contentColor = statusContentColor(status),
        shape = RoundedCornerShape(4.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
        )
    }
}

@Composable
private fun ServiceCard(
    status: JarvisStatusResponseDto,
    busy: Boolean,
    onOpenAction: (action: String, label: String, description: String) -> Unit,
) {
    val service = status.service
    val active = service.active
    val isActive = active == true
    val stateKnown = active != null
    val unit = service.unit.ifBlank { JARVIS_SERVICE_UNIT }
    val editsUnavailable = stringResource(R.string.jarvis_edits_unavailable)
    val meta = buildString {
        append(unit)
        if (isActive && !status.available) append(" · ").append(editsUnavailable)
    }
    val startLabel = stringResource(R.string.jarvis_action_start)
    val startButton = stringResource(R.string.jarvis_action_start_service)
    val restartLabel = stringResource(R.string.jarvis_action_restart)
    val restartButton = stringResource(R.string.jarvis_action_restart_service)
    val stopLabel = stringResource(R.string.jarvis_action_stop)
    val startDescription = stringResource(R.string.jarvis_service_action_description, startLabel, unit)
    val restartDescription = stringResource(R.string.jarvis_service_action_description, restartLabel, unit)
    val stopDescription = stringResource(R.string.jarvis_service_action_description, stopLabel, unit)
    SectionCard {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = stringResource(R.string.jarvis_service_title),
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                text = meta,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            val lede = when {
                isActive && status.available -> stringResource(R.string.jarvis_service_active_lede)
                isActive -> status.error?.takeIf { it.isNotBlank() }
                    ?.let { stringResource(R.string.jarvis_api_error, it) }
                    ?: stringResource(R.string.jarvis_api_unavailable)
                stateKnown -> stringResource(R.string.jarvis_service_stopped_hint)
                else -> stringResource(R.string.jarvis_service_unknown_hint)
            }
            Text(
                text = lede,
                style = MaterialTheme.typography.bodyMedium,
                color = if (isActive && !status.available) WhisperTheme.statusColors.warn else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (!isActive && !service.error.isNullOrBlank()) {
                Text(
                    text = stringResource(R.string.jarvis_service_check_failed),
                    style = MaterialTheme.typography.bodySmall,
                    color = WhisperTheme.statusColors.error,
                )
            }
            if (isActive) {
                OutlinedButton(
                    onClick = { onOpenAction("service.restart", restartLabel, restartDescription) },
                    enabled = !busy,
                    shape = MaterialTheme.shapes.large,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                ) { Text(restartButton) }
                OutlinedButton(
                    onClick = { onOpenAction("service.stop", stopLabel, stopDescription) },
                    enabled = !busy,
                    shape = MaterialTheme.shapes.large,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                ) { Text(stopLabel) }
            } else if (stateKnown) {
                Button(
                    onClick = { onOpenAction("service.start", startLabel, startDescription) },
                    enabled = !busy,
                    shape = MaterialTheme.shapes.large,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                    ),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                ) { Text(startButton) }
            }
        }
    }
}

@Composable
private fun VoiceCard(
    state: JarvisUiState,
    context: Context,
    onMicClick: () -> Unit,
    onSynthesizeChange: (Boolean) -> Unit,
    onPlayVoiceAnswer: () -> Unit,
) {
    val available = state.jarvisAvailable
    val recording = state.voiceState == JarvisVoiceState.Recording
    val processing = state.voiceState == JarvisVoiceState.Processing
    val canPressMic = !processing && (recording || available)
    val micLabel = stringResource(
        if (recording) R.string.jarvis_voice_stop else R.string.jarvis_voice_start,
    )
    val title = stringResource(
        when {
            recording -> R.string.jarvis_voice_recording_title
            processing -> R.string.jarvis_voice_processing_title
            else -> R.string.jarvis_voice_ready_title
        },
    )
    val voiceHint = if (!available && !recording) {
        stringResource(R.string.jarvis_voice_unavailable_hint)
    } else {
        stringResource(R.string.jarvis_voice_hint, JARVIS_MAX_VOICE_SECONDS)
    }
    val voiceStatus = stringResource(
        when {
            recording -> R.string.jarvis_voice_status_recording
            processing -> R.string.jarvis_voice_status_processing
            state.voiceResult != null -> R.string.jarvis_voice_status_done
            else -> R.string.jarvis_voice_status_idle
        },
    )
    val jarvis = state.status?.jarvis
    SectionCard {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = stringResource(R.string.jarvis_voice_title),
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                text = stringResource(R.string.jarvis_voice_wav_meta, JARVIS_MAX_VOICE_SECONDS),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Column(
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(84.dp)
                        .alpha(if (canPressMic) 1f else 0.5f)
                        .clip(CircleShape)
                        .background(
                            if (recording) MaterialTheme.colorScheme.primaryContainer
                            else MaterialTheme.colorScheme.surfaceContainerHigh,
                        )
                        .then(
                            if (recording) {
                                Modifier.border(2.dp, MaterialTheme.colorScheme.primary, CircleShape)
                            } else {
                                Modifier
                            },
                        )
                        .clickable(enabled = canPressMic, role = Role.Button, onClick = onMicClick)
                        .semantics { contentDescription = micLabel },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = JarvisMicIcon,
                        contentDescription = null,
                        tint = if (recording) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(34.dp),
                    )
                }
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleLarge,
                    textAlign = TextAlign.Center,
                )
                if (!recording && !processing) {
                    Text(
                        text = stringResource(R.string.jarvis_voice_response_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
                Text(
                    text = voiceHint,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    // Смена статуса записи объявляется TalkBack (WCAG 4.1.3).
                    CountBadge(
                        text = voiceStatus,
                        modifier = Modifier.clearAndSetSemantics {
                            contentDescription = voiceStatus
                            liveRegion = LiveRegionMode.Polite
                        },
                    )
                    Switch(
                        checked = state.synthesize,
                        onCheckedChange = onSynthesizeChange,
                        enabled = available && state.voiceState == JarvisVoiceState.Idle,
                    )
                    Text(
                        text = stringResource(R.string.jarvis_voice_synthesize),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                OutlinedButton(
                    onClick = onPlayVoiceAnswer,
                    enabled = state.voiceResult?.audio?.base64?.isNotBlank() == true,
                    shape = MaterialTheme.shapes.large,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.jarvis_voice_play))
                }
                if (jarvis != null) {
                    Text(
                        text = stringResource(
                            if (jarvis.settings.opencodeEnabled) R.string.jarvis_voice_opencode_enabled
                            else R.string.jarvis_voice_opencode_disabled,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
            }
            state.voiceError?.let { error ->
                VoiceErrorBanner(
                    error = error,
                    onOpenAppSettings = { openAppSettings(context) },
                )
            }
            state.voiceNetworkError?.let { ErrorBanner(it) }
            state.voiceResult?.let { result ->
                ResultBlock(
                    meta = stringResource(
                        R.string.jarvis_voice_result_meta,
                        result.person.ifBlank { "—" },
                        result.text.ifBlank { "—" },
                    ),
                    handled = result.handled,
                    answer = result.answer,
                    message = result.message,
                    fallback = stringResource(R.string.jarvis_voice_not_recognized),
                )
            }
        }
    }
}

@Composable
private fun VoiceErrorBanner(error: JarvisVoiceError, onOpenAppSettings: () -> Unit) {
    val colors = WhisperTheme.statusColors
    Surface(
        color = colors.errorContainer,
        contentColor = colors.error,
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Text(
                text = stringResource(voiceErrorTextRes(error)),
                style = MaterialTheme.typography.bodySmall,
            )
            if (error == JarvisVoiceError.PermissionDenied) {
                TextButton(
                    onClick = onOpenAppSettings,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.notifications_open_app_settings))
                }
            }
        }
    }
}

@Composable
private fun AlarmAndRemindersCard(
    jarvis: JarvisStatusPayloadDto,
    busy: Boolean,
    onToggleAlarm: () -> Unit,
    onTestAlarm: () -> Unit,
    onToggleOpenCode: () -> Unit,
    onCreateReminder: () -> Unit,
    onEditReminder: (JarvisReminderDto) -> Unit,
    onDeleteReminder: (JarvisReminderDto) -> Unit,
) {
    val enabled = !busy
    val reminders = jarvis.reminders.items
    val alarmSwitchDesc = stringResource(
        if (jarvis.alarm.enabled) R.string.jarvis_alarm_switch_on else R.string.jarvis_alarm_switch_off,
    )
    val openCodeSwitchDesc = stringResource(
        if (jarvis.settings.opencodeEnabled) R.string.jarvis_opencode_switch_on
        else R.string.jarvis_opencode_switch_off,
    )
    SectionCard {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = stringResource(R.string.jarvis_alarm_title),
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                text = stringResource(R.string.jarvis_alarm_meta),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.jarvis_alarm_name, jarvis.alarm.time.ifBlank { "—" }),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        text = stringResource(
                            R.string.jarvis_alarm_subtitle,
                            jarvis.alarm.lastFiredDate?.takeIf { it.isNotBlank() } ?: "—",
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = jarvis.alarm.enabled,
                    onCheckedChange = { onToggleAlarm() },
                    enabled = enabled,
                    modifier = Modifier.semantics { contentDescription = alarmSwitchDesc },
                )
            }
            Column(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = stringResource(R.string.jarvis_alarm_test_title),
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    text = stringResource(R.string.jarvis_alarm_test_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedButton(
                    onClick = onTestAlarm,
                    enabled = enabled,
                    shape = MaterialTheme.shapes.large,
                    modifier = Modifier.padding(top = 8.dp).heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.jarvis_alarm_test_button))
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.jarvis_opencode_title),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        text = stringResource(R.string.jarvis_opencode_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = jarvis.settings.opencodeEnabled,
                    onCheckedChange = { onToggleOpenCode() },
                    enabled = enabled,
                    modifier = Modifier.semantics { contentDescription = openCodeSwitchDesc },
                )
            }
            Text(
                text = stringResource(R.string.jarvis_reminders_title),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(top = 8.dp),
            )
            CountBadge(stringResource(R.string.jarvis_reminders_count, reminders.size))
            if (reminders.isEmpty()) {
                Text(
                    text = stringResource(R.string.jarvis_reminders_empty_title),
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    text = stringResource(R.string.jarvis_reminders_empty_text),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                reminders.forEach { item ->
                    ReminderRow(
                        item = item,
                        enabled = enabled,
                        onEdit = { onEditReminder(item) },
                        onDelete = { onDeleteReminder(item) },
                    )
                }
            }
            Button(
                onClick = onCreateReminder,
                enabled = enabled,
                shape = MaterialTheme.shapes.large,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                ),
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.jarvis_reminder_create))
            }
        }
    }
}

@Composable
private fun ReminderRow(
    item: JarvisReminderDto,
    enabled: Boolean,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    val kindLabel = reminderKindLabel(item.kind)
    val repeatMinutes = jarvisRepeatMinutes(item.repeatSec)
    val repeatText = repeatMinutes?.let { stringResource(R.string.jarvis_reminder_repeat, it) }
    val meta = listOfNotNull(
        formatJarvisDue(item.due),
        item.person?.takeIf { it.isNotBlank() },
        repeatText,
    ).joinToString(" · ")
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                CountBadge(kindLabel)
                Text(
                    text = item.text.ifBlank { kindLabel },
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                )
            }
            Text(
                text = meta,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = onEdit,
                    enabled = enabled,
                    shape = MaterialTheme.shapes.large,
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.jarvis_reminder_edit))
                }
                OutlinedButton(
                    onClick = onDelete,
                    enabled = enabled,
                    shape = MaterialTheme.shapes.large,
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.jarvis_reminder_delete))
                }
            }
        }
    }
}

@Composable
private fun UnavailableDataCard(serviceActive: Boolean?) {
    SectionCard {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = stringResource(R.string.jarvis_data_unavailable_title),
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                text = stringResource(
                    when (serviceActive) {
                        true -> R.string.jarvis_data_unavailable_api
                        false -> R.string.jarvis_data_unavailable_stopped
                        null -> R.string.jarvis_service_unknown_hint
                    },
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun CommandCard(
    state: JarvisUiState,
    onCommandInputChange: (String) -> Unit,
    onSubmitCommand: () -> Unit,
) {
    val available = state.jarvisAvailable
    val canSubmit = available && !state.commandSending && state.commandInput.isNotBlank()
    SectionCard {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = stringResource(R.string.jarvis_command_title),
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                text = stringResource(R.string.jarvis_command_meta),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedTextField(
                value = state.commandInput,
                onValueChange = onCommandInputChange,
                label = { Text(stringResource(R.string.jarvis_command_label)) },
                placeholder = { Text(stringResource(R.string.jarvis_command_placeholder)) },
                enabled = available && !state.commandSending,
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(
                    onSend = { if (canSubmit) onSubmitCommand() },
                ),
                modifier = Modifier.fillMaxWidth(),
            )
            Button(
                onClick = onSubmitCommand,
                enabled = canSubmit,
                shape = MaterialTheme.shapes.large,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                ),
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            ) {
                Text(
                    stringResource(
                        if (state.commandSending) R.string.jarvis_command_running
                        else R.string.jarvis_command_run,
                    ),
                )
            }
            Text(
                text = stringResource(R.string.jarvis_command_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            state.commandError?.let { ErrorBanner(it) }
            state.commandResult?.let { result ->
                ResultBlock(
                    meta = stringResource(
                        R.string.jarvis_command_result_meta,
                        result.person.ifBlank { "—" },
                        result.text.ifBlank { "—" },
                    ),
                    handled = result.handled,
                    answer = result.answer,
                    message = result.message,
                    fallback = stringResource(R.string.jarvis_command_not_recognized),
                )
            }
        }
    }
}

@Composable
private fun ResultBlock(
    meta: String,
    handled: Boolean,
    answer: String?,
    message: String?,
    fallback: String,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = meta,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            val body = if (handled) {
                answer?.takeIf { it.isNotBlank() } ?: "—"
            } else {
                message?.takeIf { it.isNotBlank() } ?: fallback
            }
            Text(
                text = body,
                style = MaterialTheme.typography.bodyLarge,
                color = if (handled) MaterialTheme.colorScheme.onSurface
                else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun AuditCard(state: JarvisUiState) {
    SectionCard {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = stringResource(R.string.jarvis_audit_title),
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                text = stringResource(R.string.jarvis_audit_meta),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            val available = state.jarvisAvailable
            when {
                !available -> Text(
                    text = stringResource(R.string.jarvis_audit_unavailable),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                state.auditError != null -> ErrorBanner(state.auditError)
                state.audit.isEmpty() -> Text(
                    text = stringResource(R.string.jarvis_audit_empty),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                else -> LogBlock(
                    lines = state.audit.map { formatJarvisAuditLine(it) },
                    label = stringResource(R.string.jarvis_audit_label),
                    wrapLines = true,
                )
            }
        }
    }
}

@Composable
private fun ReminderFormDialog(
    form: JarvisReminderForm,
    busy: Boolean,
    localError: JarvisReminderFormError?,
    serverError: DashboardError?,
    onKindChange: (String) -> Unit,
    onTextChange: (String) -> Unit,
    onDueChange: (String) -> Unit,
    onDismiss: () -> Unit,
    onSubmit: () -> Unit,
) {
    val create = form.mode == JarvisReminderMode.Create
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = {
            Text(
                stringResource(
                    if (create) R.string.jarvis_reminder_form_create_title
                    else R.string.jarvis_reminder_form_edit_title,
                ),
            )
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = stringResource(R.string.jarvis_reminder_form_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = form.kind == "reminder",
                        onClick = { onKindChange("reminder") },
                        label = { Text(stringResource(R.string.jarvis_reminder_kind_reminder)) },
                        enabled = !busy,
                    )
                    FilterChip(
                        selected = form.kind == "timer",
                        onClick = { onKindChange("timer") },
                        label = { Text(stringResource(R.string.jarvis_reminder_kind_timer)) },
                        enabled = !busy,
                    )
                }
                OutlinedTextField(
                    value = form.text,
                    onValueChange = onTextChange,
                    label = { Text(stringResource(R.string.jarvis_reminder_form_text)) },
                    placeholder = { Text(stringResource(R.string.jarvis_reminder_form_text_placeholder)) },
                    enabled = !busy,
                    maxLines = 3,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = form.dueInput,
                    onValueChange = onDueChange,
                    label = { Text(stringResource(R.string.jarvis_reminder_form_due)) },
                    placeholder = { Text(stringResource(R.string.jarvis_reminder_form_due_placeholder)) },
                    enabled = !busy,
                    singleLine = true,
                    isError = localError == JarvisReminderFormError.DueInvalid,
                    modifier = Modifier.fillMaxWidth(),
                )
                localError?.let { error ->
                    Text(
                        text = stringResource(
                            when (error) {
                                JarvisReminderFormError.TextRequired -> R.string.jarvis_reminder_error_text
                                JarvisReminderFormError.DueInvalid -> R.string.jarvis_reminder_error_due
                            },
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                serverError?.let { ErrorBanner(it) }
            }
        },
        confirmButton = {
            TextButton(
                onClick = onSubmit,
                enabled = !busy,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(
                    stringResource(
                        when {
                            busy -> R.string.jarvis_reminder_form_saving
                            create -> R.string.jarvis_reminder_form_create
                            else -> R.string.jarvis_reminder_form_save
                        },
                    ),
                )
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                enabled = !busy,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.common_cancel))
            }
        },
    )
}

@Composable
private fun DeleteReminderDialog(
    target: JarvisReminderDto,
    busy: Boolean,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    val name = target.text.ifBlank { reminderKindLabel(target.kind) }
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(stringResource(R.string.jarvis_reminder_delete_title)) },
        text = {
            Text(
                text = stringResource(
                    R.string.jarvis_reminder_delete_text,
                    name,
                    formatJarvisDue(target.due),
                ),
                style = MaterialTheme.typography.bodyLarge,
            )
        },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                enabled = !busy,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(
                    stringResource(
                        if (busy) R.string.jarvis_reminder_deleting else R.string.jarvis_reminder_delete,
                    ),
                )
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                enabled = !busy,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.common_cancel))
            }
        },
    )
}

@Composable
private fun reminderKindLabel(kind: String): String = stringResource(
    if (kind == "timer") R.string.jarvis_reminder_kind_timer else R.string.jarvis_reminder_kind_reminder,
)

@Composable
private fun noticeText(notice: JarvisNotice): String = when (notice) {
    is JarvisNotice.Local -> stringResource(noticeTextRes(notice.kind))
    is JarvisNotice.Server -> notice.message
}

private fun noticeIsOk(notice: JarvisNotice): Boolean = when (notice) {
    is JarvisNotice.Local -> true
    is JarvisNotice.Server -> notice.ok
}

private fun noticeTextRes(kind: JarvisNoticeKind): Int = when (kind) {
    JarvisNoticeKind.AlarmEnabled -> R.string.jarvis_alarm_enabled_notice
    JarvisNoticeKind.AlarmDisabled -> R.string.jarvis_alarm_disabled_notice
    JarvisNoticeKind.OpenCodeEnabled -> R.string.jarvis_opencode_enabled_notice
    JarvisNoticeKind.OpenCodeDisabled -> R.string.jarvis_opencode_disabled_notice
    JarvisNoticeKind.AlarmTestStarted -> R.string.jarvis_alarm_test_started_notice
    JarvisNoticeKind.AlarmTestAlreadyScheduled -> R.string.jarvis_alarm_test_scheduled_notice
    JarvisNoticeKind.ReminderCreated -> R.string.jarvis_reminder_created_notice
    JarvisNoticeKind.ReminderUpdated -> R.string.jarvis_reminder_updated_notice
    JarvisNoticeKind.ReminderDeleted -> R.string.jarvis_reminder_deleted_notice
    JarvisNoticeKind.ReminderAlreadyDeleted -> R.string.jarvis_reminder_already_deleted_notice
}

private fun voiceErrorTextRes(error: JarvisVoiceError): Int = when (error) {
    JarvisVoiceError.PermissionDenied -> R.string.jarvis_voice_error_permission
    JarvisVoiceError.MicrophoneUnavailable -> R.string.jarvis_voice_error_unavailable
    JarvisVoiceError.EmptyRecording -> R.string.jarvis_voice_error_empty
    JarvisVoiceError.RecordingFailed -> R.string.jarvis_voice_error_recording
    JarvisVoiceError.PlaybackFailed -> R.string.jarvis_voice_error_playback
}

private fun openAppSettings(context: Context) {
    val intent = Intent(
        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
        Uri.fromParts("package", context.packageName, null),
    )
    runCatching { context.startActivity(intent) }
}

private fun findActivity(context: Context): Activity? {
    var current: Context? = context
    while (current is ContextWrapper) {
        if (current is Activity) return current
        current = current.baseContext
    }
    return current as? Activity
}
