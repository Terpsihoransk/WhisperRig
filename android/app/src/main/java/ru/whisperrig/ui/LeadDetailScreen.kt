package ru.whisperrig.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ru.whisperrig.R
import ru.whisperrig.data.LEAD_MESSENGERS
import ru.whisperrig.data.LEAD_STATUSES
import ru.whisperrig.data.LeadDetailDto
import ru.whisperrig.data.LeadDto
import ru.whisperrig.data.LeadNoteDto
import ru.whisperrig.data.formatLeadDate
import ru.whisperrig.data.formatLeadFullDate
import ru.whisperrig.data.leadHistoryActor
import ru.whisperrig.data.leadHistoryText
import ru.whisperrig.data.leadMessengerLabel
import ru.whisperrig.data.leadNoteMeta
import ru.whisperrig.data.leadSourceLabel
import ru.whisperrig.data.leadStatusLabel
import ru.whisperrig.data.leadUtmLine

private const val LEAD_DELETE_WORD = "УДАЛИТЬ"

@Composable
fun LeadDetailScreen(
    state: LeadDetailUiState,
    onBack: () -> Unit,
    onReload: () -> Unit,
    onNameChange: (String) -> Unit,
    onMessengerChange: (String) -> Unit,
    onContactChange: (String) -> Unit,
    onBusinessAreaChange: (String) -> Unit,
    onRequestTextChange: (String) -> Unit,
    onStatusChange: (String) -> Unit,
    onSave: () -> Unit,
    onNoteDraftChange: (String) -> Unit,
    onAddNote: () -> Unit,
    onStartEditNote: (String) -> Unit,
    onNoteEditTextChange: (String) -> Unit,
    onCancelEditNote: () -> Unit,
    onSaveNote: (String) -> Unit,
    onDeleteNote: (String) -> Unit,
    onRetryTelegram: () -> Unit,
    onDeleteLead: () -> Unit,
    onDismissNotice: () -> Unit,
    onDismissNoteNotice: () -> Unit,
    onLeadDeleted: () -> Unit,
) {
    if (state.deleted) {
        if (state.telegramSyncedOnDelete) {
            LaunchedEffect(Unit) { onLeadDeleted() }
        } else {
            val errorText = state.telegramDeleteError?.takeIf { it.isNotBlank() }
                ?: stringResource(R.string.lead_deleted_telegram_fallback)
            AlertDialog(
                onDismissRequest = onLeadDeleted,
                title = { Text(stringResource(R.string.lead_deleted_title)) },
                text = {
                    Text(stringResource(R.string.lead_deleted_telegram_message, errorText))
                },
                confirmButton = {
                    TextButton(
                        onClick = onLeadDeleted,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(stringResource(R.string.lead_deleted_ok))
                    }
                },
            )
        }
        return
    }

    val detail = state.detail
    val lead = detail?.lead
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        SectionTopBar(
            title = lead?.name?.takeIf { it.isNotBlank() } ?: stringResource(R.string.lead_title),
            subtitle = lead?.let {
                stringResource(
                    R.string.lead_subtitle,
                    it.shortId,
                    formatLeadDate(it.createdAt),
                    leadMessengerLabel(it.messenger),
                )
            },
            actions = {
                IconButton(
                    onClick = onBack,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = stringResource(R.string.common_back),
                    )
                }
            },
        )
        when {
            state.loading && detail == null -> Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator()
                    Text(
                        text = stringResource(R.string.lead_loading),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 12.dp),
                    )
                }
            }
            detail == null -> ErrorPanel(error = state.error, onReload = onReload)
            else -> LeadDetailContent(
                state = state,
                detail = detail,
                lead = detail.lead,
                onReload = onReload,
                onNameChange = onNameChange,
                onMessengerChange = onMessengerChange,
                onContactChange = onContactChange,
                onBusinessAreaChange = onBusinessAreaChange,
                onRequestTextChange = onRequestTextChange,
                onStatusChange = onStatusChange,
                onSave = onSave,
                onNoteDraftChange = onNoteDraftChange,
                onAddNote = onAddNote,
                onStartEditNote = onStartEditNote,
                onNoteEditTextChange = onNoteEditTextChange,
                onCancelEditNote = onCancelEditNote,
                onSaveNote = onSaveNote,
                onDeleteNote = onDeleteNote,
                onRetryTelegram = onRetryTelegram,
                onDeleteLead = onDeleteLead,
                onDismissNotice = onDismissNotice,
                onDismissNoteNotice = onDismissNoteNotice,
            )
        }
    }
}

@Composable
private fun ErrorPanel(error: DashboardError?, onReload: () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (error != null) {
                ErrorBanner(error = error)
            }
            Button(
                onClick = onReload,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.common_retry))
            }
        }
    }
}

@Composable
private fun LeadDetailContent(
    state: LeadDetailUiState,
    detail: LeadDetailDto,
    lead: LeadDto,
    onReload: () -> Unit,
    onNameChange: (String) -> Unit,
    onMessengerChange: (String) -> Unit,
    onContactChange: (String) -> Unit,
    onBusinessAreaChange: (String) -> Unit,
    onRequestTextChange: (String) -> Unit,
    onStatusChange: (String) -> Unit,
    onSave: () -> Unit,
    onNoteDraftChange: (String) -> Unit,
    onAddNote: () -> Unit,
    onStartEditNote: (String) -> Unit,
    onNoteEditTextChange: (String) -> Unit,
    onCancelEditNote: () -> Unit,
    onSaveNote: (String) -> Unit,
    onDeleteNote: (String) -> Unit,
    onRetryTelegram: () -> Unit,
    onDeleteLead: () -> Unit,
    onDismissNotice: () -> Unit,
    onDismissNoteNotice: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 96.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        state.error?.let { error ->
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ErrorBanner(error = error)
                OutlinedButton(
                    onClick = onReload,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.common_retry))
                }
            }
        }
        state.notice?.let { notice ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                NoticeBanner(text = notice, ok = state.noticeOk, modifier = Modifier.weight(1f))
                TextButton(
                    onClick = onDismissNotice,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.leads_notice_close))
                }
            }
        }
        if (!detail.telegramSynced) {
            TelegramWarning(
                error = detail.telegramError,
                retrying = state.retryingTelegram,
                onRetry = onRetryTelegram,
            )
        }

        SectionCard {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = stringResource(R.string.lead_section_fields),
                    style = MaterialTheme.typography.titleMedium,
                )
                OutlinedTextField(
                    value = state.draftName,
                    onValueChange = onNameChange,
                    label = { Text(stringResource(R.string.lead_field_name)) },
                    singleLine = true,
                    enabled = !state.saving && !state.deletingLead,
                    modifier = Modifier.fillMaxWidth(),
                )
                ChoiceRow(
                    label = stringResource(R.string.lead_field_messenger),
                    options = LEAD_MESSENGERS.map { it to leadMessengerLabel(it) },
                    selected = state.draftMessenger,
                    enabled = !state.saving && !state.deletingLead,
                    onSelect = onMessengerChange,
                )
                OutlinedTextField(
                    value = state.draftContact,
                    onValueChange = onContactChange,
                    label = {
                        Text(
                            stringResource(
                                if (state.contactEditable) {
                                    R.string.lead_field_contact
                                } else {
                                    R.string.lead_field_contact_anonymized
                                },
                            ),
                        )
                    },
                    singleLine = true,
                    enabled = state.contactEditable && !state.saving && !state.deletingLead,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (!state.contactEditable) {
                    Text(
                        text = stringResource(R.string.lead_anonymized_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                OutlinedTextField(
                    value = state.draftBusinessArea,
                    onValueChange = onBusinessAreaChange,
                    label = { Text(stringResource(R.string.lead_field_business_area)) },
                    singleLine = true,
                    enabled = !state.saving && !state.deletingLead,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = state.draftRequestText,
                    onValueChange = onRequestTextChange,
                    label = { Text(stringResource(R.string.lead_field_request)) },
                    minLines = 3,
                    enabled = !state.saving && !state.deletingLead,
                    modifier = Modifier.fillMaxWidth(),
                )
                ChoiceRow(
                    label = stringResource(R.string.lead_field_status),
                    options = LEAD_STATUSES.map { it to leadStatusLabel(it) },
                    selected = state.draftStatus,
                    enabled = !state.saving && !state.deletingLead,
                    onSelect = onStatusChange,
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Button(
                        onClick = onSave,
                        enabled = !state.saving && !state.deletingLead,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(
                            stringResource(
                                if (state.saving) R.string.lead_saving else R.string.lead_save,
                            ),
                        )
                    }
                    Text(
                        text = stringResource(R.string.lead_saved_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        SectionCard {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = stringResource(R.string.lead_section_readonly),
                    style = MaterialTheme.typography.titleMedium,
                )
                MetricValueRow(
                    label = stringResource(R.string.lead_fact_source_url),
                    value = lead.sourceUrl.ifBlank { "—" },
                )
                MetricValueRow(
                    label = stringResource(R.string.lead_fact_utm),
                    value = leadUtmLine(lead),
                )
                MetricValueRow(
                    label = stringResource(R.string.lead_fact_consent_at),
                    value = formatLeadFullDate(lead.consentAt),
                )
                MetricValueRow(
                    label = stringResource(R.string.lead_fact_consent_version),
                    value = lead.consentVersion?.takeIf { it.isNotBlank() } ?: "—",
                )
                MetricValueRow(
                    label = stringResource(R.string.lead_fact_anonymized_at),
                    value = formatLeadFullDate(lead.anonymizedAt),
                )
                MetricValueRow(
                    label = stringResource(R.string.lead_fact_telegram_linked),
                    value = stringResource(if (lead.telegram.linked) R.string.lead_yes else R.string.lead_no),
                )
                MetricValueRow(
                    label = stringResource(R.string.lead_fact_telegram_synced),
                    value = stringResource(
                        if (detail.telegramSynced) R.string.lead_synced else R.string.lead_not_synced,
                    ),
                )
            }
        }

        NotesSection(
            state = state,
            notes = detail.notes,
            onNoteDraftChange = onNoteDraftChange,
            onAddNote = onAddNote,
            onStartEditNote = onStartEditNote,
            onNoteEditTextChange = onNoteEditTextChange,
            onCancelEditNote = onCancelEditNote,
            onSaveNote = onSaveNote,
            onDeleteNote = onDeleteNote,
            onDismissNoteNotice = onDismissNoteNotice,
        )

        SectionCard {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = stringResource(R.string.lead_history_title),
                    style = MaterialTheme.typography.titleMedium,
                )
                if (detail.history.isEmpty()) {
                    Text(
                        text = stringResource(R.string.lead_history_empty),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    detail.history.forEach { event ->
                        Column(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                            Text(
                                text = leadHistoryText(event),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            Text(
                                text = "${leadSourceLabel(event.source)} · ${leadHistoryActor(event)} · " +
                                    formatLeadDate(event.at),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }

        SectionCard {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = stringResource(R.string.lead_telegram_title),
                    style = MaterialTheme.typography.titleMedium,
                )
                MetricValueRow(
                    label = stringResource(R.string.lead_fact_telegram_linked),
                    value = stringResource(if (lead.telegram.linked) R.string.lead_yes else R.string.lead_no),
                )
                MetricValueRow(
                    label = stringResource(R.string.lead_fact_telegram_synced),
                    value = stringResource(
                        if (detail.telegramSynced) R.string.lead_synced else R.string.lead_not_synced,
                    ),
                )
                if (!detail.telegramSynced) {
                    Text(
                        text = detail.telegramError?.takeIf { it.isNotBlank() }
                            ?: stringResource(R.string.lead_telegram_error_fallback),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedButton(
                        onClick = onRetryTelegram,
                        enabled = !state.retryingTelegram,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(
                            stringResource(
                                if (state.retryingTelegram) {
                                    R.string.lead_telegram_retrying
                                } else {
                                    R.string.lead_telegram_retry
                                },
                            ),
                        )
                    }
                }
            }
        }

        DangerSection(
            lead = lead,
            deleting = state.deletingLead,
            onDeleteLead = onDeleteLead,
        )
    }
}

@Composable
private fun TelegramWarning(error: String?, retrying: Boolean, onRetry: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        NoticeBanner(
            text = error?.takeIf { it.isNotBlank() }
                ?: stringResource(R.string.lead_telegram_error_fallback),
            ok = false,
        )
        OutlinedButton(
            onClick = onRetry,
            enabled = !retrying,
            modifier = Modifier.heightIn(min = 48.dp),
        ) {
            Text(
                stringResource(
                    if (retrying) R.string.lead_telegram_retrying else R.string.lead_telegram_retry,
                ),
            )
        }
    }
}

@Composable
private fun ChoiceRow(
    label: String,
    options: List<Pair<String, String>>,
    selected: String,
    enabled: Boolean,
    onSelect: (String) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            options.forEach { (value, text) ->
                FilterChip(
                    selected = selected == value,
                    onClick = { onSelect(value) },
                    enabled = enabled,
                    label = { Text(text) },
                )
            }
        }
    }
}

@Composable
private fun NotesSection(
    state: LeadDetailUiState,
    notes: List<LeadNoteDto>,
    onNoteDraftChange: (String) -> Unit,
    onAddNote: () -> Unit,
    onStartEditNote: (String) -> Unit,
    onNoteEditTextChange: (String) -> Unit,
    onCancelEditNote: () -> Unit,
    onSaveNote: (String) -> Unit,
    onDeleteNote: (String) -> Unit,
    onDismissNoteNotice: () -> Unit,
) {
    var pendingDelete by remember { mutableStateOf<LeadNoteDto?>(null) }
    SectionCard {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = stringResource(R.string.lead_notes_title),
                style = MaterialTheme.typography.titleMedium,
            )
            state.noteNotice?.let { notice ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    NoticeBanner(
                        text = notice,
                        ok = state.noteNoticeOk,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        onClick = onDismissNoteNotice,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(stringResource(R.string.leads_notice_close))
                    }
                }
            }
            if (notes.isEmpty()) {
                Text(
                    text = stringResource(R.string.lead_notes_empty),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                notes.forEachIndexed { index, note ->
                    if (index > 0) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = leadNoteMeta(note),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (state.noteEditingId == note.id) {
                            OutlinedTextField(
                                value = state.noteEditText,
                                onValueChange = onNoteEditTextChange,
                                label = { Text(stringResource(R.string.lead_note_edit_hint)) },
                                enabled = !state.noteBusy,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(
                                    onClick = { onSaveNote(note.id) },
                                    enabled = !state.noteBusy,
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) {
                                    Text(stringResource(R.string.lead_note_save))
                                }
                                TextButton(
                                    onClick = onCancelEditNote,
                                    enabled = !state.noteBusy,
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) {
                                    Text(stringResource(R.string.common_cancel))
                                }
                            }
                        } else {
                            Text(
                                text = note.text,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                TextButton(
                                    onClick = { onStartEditNote(note.id) },
                                    enabled = !state.noteBusy,
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) {
                                    Text(stringResource(R.string.lead_note_edit))
                                }
                                TextButton(
                                    onClick = { pendingDelete = note },
                                    enabled = !state.noteBusy,
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) {
                                    Text(
                                        text = stringResource(R.string.lead_note_delete),
                                        color = MaterialTheme.colorScheme.error,
                                    )
                                }
                            }
                        }
                    }
                }
            }
            OutlinedTextField(
                value = state.noteDraft,
                onValueChange = onNoteDraftChange,
                label = { Text(stringResource(R.string.lead_note_add_hint)) },
                minLines = 2,
                enabled = !state.noteBusy,
                modifier = Modifier.fillMaxWidth(),
            )
            Button(
                onClick = onAddNote,
                enabled = !state.noteBusy,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(
                    stringResource(
                        if (state.noteBusy) R.string.lead_note_adding else R.string.lead_note_add,
                    ),
                )
            }
        }
    }
    pendingDelete?.let { note ->
        AlertDialog(
            onDismissRequest = { if (!state.noteBusy) pendingDelete = null },
            title = { Text(stringResource(R.string.lead_note_confirm_title)) },
            text = { Text(stringResource(R.string.lead_note_confirm_text)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingDelete = null
                        onDeleteNote(note.id)
                    },
                    enabled = !state.noteBusy,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(
                        text = stringResource(R.string.lead_note_delete),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { pendingDelete = null },
                    enabled = !state.noteBusy,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.common_cancel))
                }
            },
        )
    }
}

@Composable
private fun DangerSection(
    lead: LeadDto,
    deleting: Boolean,
    onDeleteLead: () -> Unit,
) {
    var dialogOpen by remember { mutableStateOf(false) }
    var word by remember { mutableStateOf("") }
    SectionCard {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = stringResource(R.string.lead_delete_title),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.error,
            )
            Text(
                text = stringResource(R.string.lead_delete_warning),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedButton(
                onClick = { dialogOpen = true },
                enabled = !deleting,
                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.lead_delete_button))
            }
        }
    }
    if (dialogOpen) {
        AlertDialog(
            onDismissRequest = {
                if (!deleting) {
                    dialogOpen = false
                    word = ""
                }
            },
            title = { Text(stringResource(R.string.lead_delete_dialog_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = stringResource(
                            R.string.lead_delete_dialog_text,
                            lead.name,
                            lead.shortId,
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    OutlinedTextField(
                        value = word,
                        onValueChange = { word = it },
                        label = {
                            Text(
                                stringResource(
                                    R.string.lead_delete_word_label,
                                    LEAD_DELETE_WORD,
                                ),
                            )
                        },
                        singleLine = true,
                        enabled = !deleting,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        dialogOpen = false
                        word = ""
                        onDeleteLead()
                    },
                    enabled = word.trim() == LEAD_DELETE_WORD && !deleting,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(
                        stringResource(
                            if (deleting) R.string.lead_deleting else R.string.lead_delete_confirm,
                        ),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        dialogOpen = false
                        word = ""
                    },
                    enabled = !deleting,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.common_cancel))
                }
            },
        )
    }
}
