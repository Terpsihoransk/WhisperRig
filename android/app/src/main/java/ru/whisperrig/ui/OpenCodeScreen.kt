package ru.whisperrig.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ru.whisperrig.R
import ru.whisperrig.data.OC_MAX_ATTACHMENTS
import ru.whisperrig.data.OcAgentDto
import ru.whisperrig.data.OcAttachmentDraft
import ru.whisperrig.data.OcAttachmentError
import ru.whisperrig.data.OcChatStatus
import ru.whisperrig.data.OcMessageDto
import ru.whisperrig.data.OcModelDto
import ru.whisperrig.data.OcModelRefDto
import ru.whisperrig.data.OcPermissionDto
import ru.whisperrig.data.OcProjectDto
import ru.whisperrig.data.OcSessionDto
import ru.whisperrig.data.OcIdleStatus
import ru.whisperrig.data.formatOcAttachmentSize
import ru.whisperrig.data.formatOcClock
import ru.whisperrig.data.formatOcTimestamp
import ru.whisperrig.data.ocChatStatus
import ru.whisperrig.data.ocIdleStatus
import ru.whisperrig.data.visibleOcMessages
import ru.whisperrig.ui.theme.MonoTextStyle
import ru.whisperrig.ui.theme.WhisperTheme
import java.io.File

@Composable
fun OpenCodeScreen(
    state: OpenCodeUiState,
    onStart: () -> Unit,
    onRefresh: () -> Unit,
    onSelectProject: (String) -> Unit,
    onSelectSession: (String) -> Unit,
    onRetrySessions: () -> Unit,
    onRetryMessages: () -> Unit,
    onSelectCreateAgent: (String) -> Unit,
    onSelectCreateModel: (OcModelRefDto?) -> Unit,
    onCreateSession: () -> Unit,
    onSelectAgent: (String) -> Unit,
    onSelectModel: (OcModelRefDto) -> Unit,
    onInputChange: (String) -> Unit,
    onAddAttachment: (OcAttachmentDraft) -> Unit,
    onAttachmentError: (OcAttachmentError) -> Unit,
    onRemoveAttachment: (String) -> Unit,
    onSend: () -> Unit,
    onInterrupt: () -> Unit,
    onReplyPermission: (String, String) -> Unit,
    onToggleSubscription: () -> Unit,
) {
    LaunchedEffect(Unit) { onStart() }
    val topScroll = rememberScrollState()
    val subtitle = if (state.username.isNotBlank() || state.port != null) {
        stringResource(
            R.string.opencode_subtitle,
            state.username.ifBlank { "—" },
            state.port?.toString() ?: "—",
        )
    } else {
        null
    }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        SectionTopBar(
            title = stringResource(R.string.opencode_title),
            subtitle = subtitle,
            actions = {
                if (state.refreshing) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        strokeWidth = 2.dp,
                    )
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
            },
        )
        when {
            state.loading -> Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator()
                    Spacer(Modifier.height(12.dp))
                    Text(
                        text = stringResource(R.string.opencode_loading),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            state.error != null && state.projects.isEmpty() -> {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(16.dp),
                ) {
                    SectionCard {
                        Column {
                            ErrorBanner(state.error)
                            Spacer(Modifier.height(12.dp))
                            Button(
                                onClick = onRefresh,
                                enabled = !state.refreshing,
                                shape = MaterialTheme.shapes.large,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = MaterialTheme.colorScheme.primary,
                                    contentColor = MaterialTheme.colorScheme.onPrimary,
                                ),
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) { Text(stringResource(R.string.common_retry)) }
                        }
                    }
                }
            }
            else -> {
                val session = state.currentSession()
                val errorBanners: @Composable () -> Unit = {
                    if (state.error != null) {
                        ErrorBanner(state.error)
                    }
                    state.actionError?.let {
                        ErrorBanner(
                            error = it,
                            modifier = Modifier.semantics(mergeDescendants = true) {
                                liveRegion = LiveRegionMode.Polite
                            },
                        )
                    }
                }
                val chatArea: @Composable (Modifier) -> Unit = { areaModifier ->
                    if (session == null) {
                        SectionCard(modifier = areaModifier.fillMaxWidth()) {
                            Text(
                                text = stringResource(R.string.opencode_chat_empty),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    } else {
                        ChatCard(
                            modifier = areaModifier.fillMaxWidth(),
                            state = state,
                            session = session,
                            onRetryMessages = onRetryMessages,
                            onSelectAgent = onSelectAgent,
                            onSelectModel = onSelectModel,
                            onInputChange = onInputChange,
                            onAddAttachment = onAddAttachment,
                            onAttachmentError = onAttachmentError,
                            onRemoveAttachment = onRemoveAttachment,
                            onSend = onSend,
                            onInterrupt = onInterrupt,
                            onReplyPermission = onReplyPermission,
                            onToggleSubscription = onToggleSubscription,
                        )
                    }
                }
                BoxWithConstraints(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 12.dp),
                ) {
                    // В ландшафте высота мала: проект и сессии слева, чат во всю высоту справа.
                    val landscape = maxHeight < 480.dp && maxWidth > maxHeight
                    if (landscape) {
                        Row(
                            modifier = Modifier.fillMaxSize(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Column(
                                modifier = Modifier
                                    .weight(0.4f)
                                    .fillMaxHeight()
                                    .verticalScroll(topScroll),
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                errorBanners()
                                ProjectSessionCard(
                                    state = state,
                                    onSelectProject = onSelectProject,
                                    onRetrySessions = onRetrySessions,
                                    onSelectCreateAgent = onSelectCreateAgent,
                                    onSelectCreateModel = onSelectCreateModel,
                                    onCreateSession = onCreateSession,
                                    onSelectSession = onSelectSession,
                                )
                            }
                            chatArea(Modifier.weight(0.6f).fillMaxHeight())
                        }
                    } else {
                        Column(
                            modifier = Modifier.fillMaxSize(),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            errorBanners()
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .weight(0.34f)
                                    .verticalScroll(topScroll),
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                ProjectSessionCard(
                                    state = state,
                                    onSelectProject = onSelectProject,
                                    onRetrySessions = onRetrySessions,
                                    onSelectCreateAgent = onSelectCreateAgent,
                                    onSelectCreateModel = onSelectCreateModel,
                                    onCreateSession = onCreateSession,
                                    onSelectSession = onSelectSession,
                                )
                            }
                            chatArea(Modifier.fillMaxWidth().weight(0.66f))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ProjectSessionCard(
    state: OpenCodeUiState,
    onSelectProject: (String) -> Unit,
    onRetrySessions: () -> Unit,
    onSelectCreateAgent: (String) -> Unit,
    onSelectCreateModel: (OcModelRefDto?) -> Unit,
    onCreateSession: () -> Unit,
    onSelectSession: (String) -> Unit,
) {
    val project = state.projects.firstOrNull { it.id == state.projectId }
    val defaultAgent = stringResource(R.string.opencode_agent_default)
    val defaultModel = stringResource(R.string.opencode_model_default)
    SectionCard {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SelectorField(
                label = stringResource(R.string.opencode_project_label),
                selectedLabel = project?.name?.ifBlank { project.id }
                    ?: stringResource(R.string.opencode_project_empty),
                enabled = state.projects.isNotEmpty() && !state.creating,
                options = state.projects.map { it.id to it.name.ifBlank { it.id } },
                onSelect = onSelectProject,
            )
            if (project != null && project.canonical.isNotBlank()) {
                Text(
                    text = stringResource(R.string.opencode_project_path, project.canonical),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            SelectorField(
                label = stringResource(R.string.opencode_create_agent_label),
                selectedLabel = state.createAgent.takeIf { it.isNotBlank() }
                    ?.let { ocAgentLabel(it, state.agents) }
                    ?: defaultAgent,
                enabled = !state.creating,
                options = listOf("" to defaultAgent) +
                    state.agents.map { it.id to it.name.ifBlank { it.id } },
                onSelect = onSelectCreateAgent,
            )
            SelectorField(
                label = stringResource(R.string.opencode_create_model_label),
                selectedLabel = state.createModel?.let { ocModelLabel(it, state.models) } ?: defaultModel,
                enabled = !state.creating,
                options = listOf<Pair<OcModelRefDto?, String>>(null to defaultModel) +
                    state.models.map {
                        OcModelRefDto(it.providerId, it.id) to it.name.ifBlank { it.id }
                    },
                onSelect = onSelectCreateModel,
            )
            Button(
                onClick = onCreateSession,
                enabled = state.projectId.isNotBlank() && !state.creating,
                shape = MaterialTheme.shapes.large,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
            ) {
                Text(
                    stringResource(
                        if (state.creating) R.string.opencode_creating_session
                        else R.string.opencode_create_session,
                    ),
                )
            }
        }
    }
    SectionCard {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.opencode_sessions_title),
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.weight(1f),
                )
                CountBadge(stringResource(R.string.opencode_sessions_count, state.sessions.size))
            }
            when {
                state.sessionsLoading && state.sessions.isEmpty() -> Text(
                    text = stringResource(R.string.opencode_sessions_loading),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 8.dp),
                )
                state.sessionsError != null && state.sessions.isEmpty() -> {
                    ErrorBanner(state.sessionsError)
                    Spacer(Modifier.height(4.dp))
                    OutlinedButton(
                        onClick = onRetrySessions,
                        enabled = !state.sessionsLoading,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) { Text(stringResource(R.string.common_retry)) }
                }
                state.sessions.isEmpty() -> Text(
                    text = stringResource(R.string.opencode_sessions_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 8.dp),
                )
                else -> {
                    if (state.sessionsError != null) {
                        ErrorBanner(state.sessionsError)
                        Spacer(Modifier.height(4.dp))
                        OutlinedButton(
                            onClick = onRetrySessions,
                            enabled = !state.sessionsLoading,
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) { Text(stringResource(R.string.common_retry)) }
                    }
                    state.sessions.forEach { session ->
                        SessionRow(
                            session = session,
                            selected = session.id == state.selectedSessionId,
                            onSelect = onSelectSession,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SessionRow(
    session: OcSessionDto,
    selected: Boolean,
    onSelect: (String) -> Unit,
) {
    val title = session.title.trim().ifBlank { stringResource(R.string.opencode_session_untitled) }
    val watched = stringResource(R.string.opencode_session_watched_mark)
    val busyMark = stringResource(R.string.opencode_session_busy_mark)
    val updated = formatOcTimestamp(session.updated)
    val meta = listOfNotNull(
        session.id.takeIf { it.isNotBlank() },
        watched.takeIf { session.subscribed },
        busyMark.takeIf { session.busy },
        updated.takeIf { it.isNotBlank() },
    ).joinToString(" · ")
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(
                if (selected) MaterialTheme.colorScheme.surfaceContainerHigh else Color.Transparent,
            )
            .clickable { onSelect(session.id) }
            .padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (meta.isNotBlank()) {
                Text(
                    text = meta,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (selected) {
            CountBadge(stringResource(R.string.opencode_session_selected))
        }
    }
}

@Composable
private fun ChatCard(
    modifier: Modifier = Modifier,
    state: OpenCodeUiState,
    session: OcSessionDto,
    onRetryMessages: () -> Unit,
    onSelectAgent: (String) -> Unit,
    onSelectModel: (OcModelRefDto) -> Unit,
    onInputChange: (String) -> Unit,
    onAddAttachment: (OcAttachmentDraft) -> Unit,
    onAttachmentError: (OcAttachmentError) -> Unit,
    onRemoveAttachment: (String) -> Unit,
    onSend: () -> Unit,
    onInterrupt: () -> Unit,
    onReplyPermission: (String, String) -> Unit,
    onToggleSubscription: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val messagesScroll = rememberScrollState()
    val projectName = state.projects.firstOrNull { it.id == state.projectId }?.name.orEmpty()
    val sessionTitle = session.title.trim().ifBlank {
        stringResource(R.string.opencode_session_untitled)
    }
    val agentLabel = session.agent?.takeIf { it.isNotBlank() }
        ?.let { ocAgentLabel(it, state.agents) }
        ?: stringResource(R.string.opencode_agent_default_short)
    val meta = stringResource(
        R.string.opencode_session_meta,
        projectName.ifBlank { "—" },
        session.id,
        agentLabel,
    ) + " · " + stringResource(
        if (session.busy) R.string.opencode_busy_streaming else R.string.opencode_session_free,
    )
    val watchLabel = stringResource(R.string.opencode_watch_switch)
    val visible = visibleOcMessages(state.messages)
    val awaitingAssistant = session.busy && visible.lastOrNull()?.role != "assistant"
    val chatStatus = ocChatStatus(session.busy, state.streamError, state.messages, state.replyReady)
    val unknownTool = stringResource(R.string.opencode_permission_unknown_tool)
    val statusLabel = if (state.permissions.isNotEmpty()) {
        stringResource(
            R.string.opencode_permission_announce,
            state.permissions.joinToString(", ") { it.action.ifBlank { unknownTool } },
        )
    } else {
        stringResource(
            when (chatStatus) {
                OcChatStatus.Busy -> R.string.opencode_badge_busy
                OcChatStatus.Done -> R.string.opencode_status_done
                OcChatStatus.Interrupted -> R.string.opencode_message_interrupted
                OcChatStatus.Error -> R.string.opencode_status_error
                OcChatStatus.Idle -> R.string.opencode_badge_free
            },
        )
    }
    // Автопрокрутка держит хвост ленты, пока пользователь сам не отлистал вверх.
    var followTail by remember(session.id) { mutableStateOf(true) }
    var autoScrolling by remember(session.id) { mutableStateOf(false) }
    LaunchedEffect(session.id) {
        var previousValue = messagesScroll.value
        snapshotFlow { messagesScroll.value to messagesScroll.maxValue }.collect { (value, max) ->
            if (!autoScrolling) {
                // Прокрутка вверх — ручная: рост maxValue значение не уменьшает, поэтому не выключает хвост.
                if (value < previousValue - 1) {
                    followTail = max - value <= 96
                } else if (max - value <= 96) {
                    followTail = true
                }
            }
            previousValue = value
        }
    }
    LaunchedEffect(
        session.id,
        visible.size,
        state.permissions.size,
        visible.lastOrNull()?.text,
        session.busy,
        messagesScroll.maxValue,
    ) {
        if (followTail && messagesScroll.maxValue > 0) {
            autoScrolling = true
            try {
                // Ждём раскладку нового содержимого, иначе scrollTo уходит к старому maxValue.
                withFrameNanos { }
                messagesScroll.scrollTo(messagesScroll.maxValue)
            } finally {
                autoScrolling = false
            }
        }
    }
    LaunchedEffect(Unit) {
        val appContext = context.applicationContext
        while (true) {
            withContext(Dispatchers.IO) { cleanupOcCameraCache(appContext) }
            delay(5 * 60 * 1000L)
        }
    }

    var cameraUriRaw by rememberSaveable { mutableStateOf<String?>(null) }
    var cameraFilePath by rememberSaveable { mutableStateOf<String?>(null) }
    val cameraLauncher = rememberLauncherForActivityResult(TakePictureWithGrant()) { success ->
        val uri = cameraUriRaw?.let { runCatching { Uri.parse(it) }.getOrNull() }
        val file = cameraFilePath?.let(::File)
        cameraUriRaw = null
        cameraFilePath = null
        if (success && uri != null) {
            scope.launch {
                val result = withContext(Dispatchers.IO) {
                    readOcAttachment(context, uri, fallbackName = file?.name)
                }
                file?.delete()
                when (result) {
                    is OcAttachmentReadResult.Success -> onAddAttachment(result.draft)
                    is OcAttachmentReadResult.Failure -> onAttachmentError(result.error)
                }
            }
        } else {
            file?.delete()
        }
    }
    val fileLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        if (uris.isNotEmpty()) {
            scope.launch {
                val results = withContext(Dispatchers.IO) {
                    uris.map { readOcAttachment(context, it) }
                }
                results.forEach { result ->
                    when (result) {
                        is OcAttachmentReadResult.Success -> onAddAttachment(result.draft)
                        is OcAttachmentReadResult.Failure -> onAttachmentError(result.error)
                    }
                }
            }
        }
    }

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer,
        contentColor = MaterialTheme.colorScheme.onSurface,
        shape = MaterialTheme.shapes.medium,
        modifier = modifier.fillMaxWidth(),
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            // В ландшафте карточка низкая: сжимаем отступы и даём композеру прокрутку, чтобы кнопки не обрезались.
            // Порог совпадает с ландшафтной раскладкой, чтобы в её диапазоне карточка всегда была компактной.
            val compact = maxHeight < 480.dp
            val cardPadding = if (compact) 10.dp else 16.dp
            val gap = if (compact) 6.dp else 10.dp
            val composerScroll = rememberScrollState()
            val composerModifier = if (compact) {
                Modifier
                    .fillMaxWidth()
                    .heightIn(max = (maxHeight - 72.dp).coerceAtLeast(140.dp))
                    .verticalScroll(composerScroll)
            } else {
                Modifier.fillMaxWidth()
            }
            Box(modifier = Modifier.padding(cardPadding).fillMaxSize()) {
                Column(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(gap),
                ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(messagesScroll),
                    verticalArrangement = Arrangement.spacedBy(gap),
                ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = sessionTitle,
                    style = MaterialTheme.typography.titleLarge,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = meta,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                StreamConnectionBadge(state.connection)
                Spacer(Modifier.weight(1f))
                OcBadge(
                    text = statusLabel,
                    accent = session.busy || state.permissions.isNotEmpty(),
                    modifier = Modifier.semantics(mergeDescendants = true) {
                        liveRegion = if (state.permissions.isNotEmpty()) {
                            LiveRegionMode.Assertive
                        } else {
                            LiveRegionMode.Polite
                        }
                    },
                )
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clickable(enabled = !state.subscribing) { onToggleSubscription() },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = watchLabel,
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.weight(1f),
                )
                Switch(
                    checked = session.subscribed,
                    onCheckedChange = { onToggleSubscription() },
                    enabled = !state.subscribing,
                    modifier = Modifier.semantics { contentDescription = watchLabel },
                )
            }
            state.streamError?.let {
                NoticeBanner(
                    text = it,
                    ok = false,
                    modifier = Modifier.semantics(mergeDescendants = true) {
                        liveRegion = LiveRegionMode.Polite
                    },
                )
            }
            state.attachmentError?.let { NoticeBanner(text = attachmentErrorText(it), ok = false) }

            if (state.messagesError != null) {
                ErrorBanner(state.messagesError)
                OutlinedButton(
                    onClick = onRetryMessages,
                    enabled = !state.messagesLoading,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text(stringResource(R.string.common_retry)) }
            }
            if (state.messagesLoading && state.messages.isEmpty()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                    Text(
                        text = stringResource(R.string.opencode_messages_loading),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (visible.isEmpty() && !session.busy && !state.messagesLoading &&
                state.messagesError == null
            ) {
                Text(
                    text = stringResource(R.string.opencode_messages_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                visible.forEachIndexed { index, message ->
                    when (message.role) {
                        "user" -> UserMessage(message, state.username)
                        "assistant" -> AssistantMessage(
                            message = message,
                            streaming = session.busy && index == visible.lastIndex,
                        )
                        "idle" -> IdleMessage(message)
                    }
                }
                if (awaitingAssistant) {
                    AssistantPlaceholder()
                }
            }

            state.permissions.forEach { permission ->
                PermissionCard(
                    permission = permission,
                    replying = state.replyingPermissionId == permission.id,
                    onReply = onReplyPermission,
                )
            }
                }

            Column(
                modifier = composerModifier,
                verticalArrangement = Arrangement.spacedBy(gap),
            ) {
            if (session.busy || state.interrupting) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    OutlinedButton(
                        onClick = onInterrupt,
                        enabled = !state.interrupting,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(
                            stringResource(
                                if (state.interrupting) R.string.opencode_interrupting
                                else R.string.opencode_interrupt,
                            ),
                        )
                    }
                }
            }

            val agentOptions = state.agents.map { it.id to it.name.ifBlank { it.id } }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SelectorField(
                    label = stringResource(R.string.opencode_agent_label),
                    selectedLabel = session.agent?.takeIf { it.isNotBlank() }
                        ?.let { ocAgentLabel(it, state.agents) }
                        ?: stringResource(R.string.opencode_agent_default_short),
                    enabled = !state.sending,
                    options = agentOptions,
                    onSelect = onSelectAgent,
                    modifier = Modifier.weight(1f),
                )
                SelectorField(
                    label = stringResource(R.string.opencode_model_label),
                    selectedLabel = session.model?.let { ocModelLabel(it, state.models) }
                        ?: stringResource(R.string.opencode_model_default),
                    enabled = !state.sending,
                    options = state.models.map {
                        OcModelRefDto(it.providerId, it.id) to it.name.ifBlank { it.id }
                    },
                    onSelect = onSelectModel,
                    modifier = Modifier.weight(1f),
                )
            }

            OutlinedTextField(
                value = state.input,
                onValueChange = onInputChange,
                enabled = !state.sending,
                label = { Text(stringResource(R.string.opencode_input_label)) },
                placeholder = { Text(stringResource(R.string.opencode_input_hint)) },
                modifier = Modifier.fillMaxWidth(),
                minLines = if (compact) 1 else 2,
                maxLines = if (compact) 3 else 5,
            )
            state.attachments.forEach { attachment ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = PaperclipIcon,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = stringResource(
                            R.string.opencode_attachment_meta,
                            attachment.name,
                            formatOcAttachmentSize(attachment.size),
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    IconButton(
                        onClick = { onRemoveAttachment(attachment.localId) },
                        enabled = !state.sending,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = stringResource(
                                R.string.opencode_remove_attachment,
                                attachment.name,
                            ),
                        )
                    }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                IconButton(
                    onClick = { fileLauncher.launch(arrayOf("*/*")) },
                    enabled = !state.sending && state.attachments.size < OC_MAX_ATTACHMENTS,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Icon(
                        imageVector = PaperclipIcon,
                        contentDescription = stringResource(R.string.opencode_attach_file),
                    )
                }
                IconButton(
                    onClick = {
                        val dir = File(context.cacheDir, CAMERA_CACHE_DIR).apply { mkdirs() }
                        val file = File(dir, "photo-${System.currentTimeMillis()}.jpg")
                        val uri = runCatching {
                            FileProvider.getUriForFile(
                                context,
                                "${context.packageName}.fileprovider",
                                file,
                            )
                        }.getOrNull()
                        if (uri == null) {
                            onAttachmentError(OcAttachmentError.Unreadable(file.name))
                        } else {
                            try {
                                cameraFilePath = file.absolutePath
                                cameraUriRaw = uri.toString()
                                cameraLauncher.launch(uri)
                            } catch (e: Exception) {
                                cameraFilePath = null
                                cameraUriRaw = null
                                file.delete()
                                onAttachmentError(OcAttachmentError.Unreadable(file.name))
                            }
                        }
                    },
                    enabled = !state.sending && state.attachments.size < OC_MAX_ATTACHMENTS,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Icon(
                        imageVector = CameraIcon,
                        contentDescription = stringResource(R.string.opencode_attach_camera),
                    )
                }
                Spacer(Modifier.weight(1f))
                Button(
                    onClick = onSend,
                    enabled = !state.sending &&
                        (state.input.isNotBlank() || state.attachments.isNotEmpty()),
                    shape = MaterialTheme.shapes.large,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                    ),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(
                        stringResource(
                            if (state.sending) R.string.opencode_sending else R.string.opencode_send,
                        ),
                    )
                }
            }
            }
            }
            }
        }
    }
}

@Composable
private fun UserMessage(message: OcMessageDto, username: String) {
    val role = ocUserDisplayName(
        username = username,
        kate = stringResource(R.string.opencode_user_kate),
        stepan = stringResource(R.string.opencode_user_stepan),
        fallback = stringResource(R.string.opencode_user_default),
    )
    val roleText = roleWithTime(role, formatOcClock(message.created))
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = roleText,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (message.text.isNotBlank()) {
            Text(text = message.text, style = MaterialTheme.typography.bodyMedium)
        }
        message.attachments.forEach { attachment ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Icon(
                    imageVector = PaperclipIcon,
                    contentDescription = null,
                    modifier = Modifier.size(14.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = stringResource(
                        R.string.opencode_attachment_meta,
                        attachment.name,
                        formatOcAttachmentSize(attachment.size),
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun AssistantMessage(message: OcMessageDto, streaming: Boolean) {
    val role = if (message.agent.isNullOrBlank()) {
        stringResource(R.string.opencode_assistant)
    } else {
        stringResource(R.string.opencode_assistant_with_agent, message.agent)
    }
    val roleText = roleWithTime(role, formatOcClock(message.created))
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = roleText,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = message.text.ifBlank { "…" },
            style = MaterialTheme.typography.bodyMedium,
        )
        if (message.tools.isNotEmpty()) {
            Text(
                text = stringResource(R.string.opencode_tools, message.tools.joinToString(", ")),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (streaming) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OcBadge(text = stringResource(R.string.opencode_badge_busy), accent = true)
                Text(
                    text = stringResource(R.string.opencode_message_streaming_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun AssistantPlaceholder() {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = stringResource(R.string.opencode_assistant),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(text = "…", style = MaterialTheme.typography.bodyMedium)
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OcBadge(text = stringResource(R.string.opencode_badge_busy), accent = true)
            Text(
                text = stringResource(R.string.opencode_message_streaming_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun IdleMessage(message: OcMessageDto) {
    val text = when (ocIdleStatus(message)) {
        OcIdleStatus.Interrupted -> stringResource(R.string.opencode_message_interrupted)
        OcIdleStatus.Error -> stringResource(
            R.string.opencode_message_error,
            message.error.orEmpty(),
        )
        OcIdleStatus.Failed -> stringResource(R.string.opencode_message_failed)
    }
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(vertical = 2.dp),
    )
}

@Composable
private fun PermissionCard(
    permission: OcPermissionDto,
    replying: Boolean,
    onReply: (String, String) -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = MaterialTheme.colorScheme.onSurface,
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(
                    R.string.opencode_permission_title,
                    permission.action.ifBlank {
                        stringResource(R.string.opencode_permission_unknown_tool)
                    },
                ),
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                text = stringResource(R.string.opencode_permission_ask),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (permission.resources.isEmpty()) {
                Text(
                    text = stringResource(R.string.opencode_permission_no_resources),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                permission.resources.forEach { resource ->
                    Text(
                        text = resource,
                        style = MonoTextStyle,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(4.dp))
                            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                            .padding(8.dp),
                    )
                }
            }
            if (!permission.message.isNullOrBlank()) {
                Text(
                    text = permission.message,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = { onReply(permission.id, "allow") },
                    enabled = !replying,
                    shape = MaterialTheme.shapes.large,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                ) { Text(stringResource(R.string.opencode_permission_allow)) }
                OutlinedButton(
                    onClick = { onReply(permission.id, "reject") },
                    enabled = !replying,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                ) { Text(stringResource(R.string.opencode_permission_reject)) }
            }
        }
    }
}

@Composable
private fun <T> SelectorField(
    label: String,
    selectedLabel: String,
    enabled: Boolean,
    options: List<Pair<T, String>>,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
) {
    var expanded by remember { mutableStateOf(false) }
    Column(modifier = modifier) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(4.dp))
        Box {
            OutlinedButton(
                onClick = { expanded = true },
                enabled = enabled,
                shape = RoundedCornerShape(4.dp),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
            ) {
                Text(
                    text = selectedLabel,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Start,
                )
                Icon(imageVector = Icons.Filled.ArrowDropDown, contentDescription = null)
            }
            DropdownMenu(
                expanded = expanded,
                onDismissRequest = { expanded = false },
            ) {
                options.forEach { (value, text) ->
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = text,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        onClick = {
                            expanded = false
                            onSelect(value)
                        },
                        modifier = Modifier.heightIn(min = 48.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun StreamConnectionBadge(connection: ConnectionState) {
    val (labelRes, color) = when (connection) {
        ConnectionState.Online -> R.string.opencode_stream_live to WhisperTheme.statusColors.ok
        ConnectionState.Connecting ->
            R.string.opencode_stream_connecting to WhisperTheme.statusColors.off
        ConnectionState.Reconnecting ->
            R.string.opencode_stream_reconnecting to WhisperTheme.statusColors.warn
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(color),
        )
        Text(
            text = stringResource(labelRes),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun OcBadge(text: String, accent: Boolean, modifier: Modifier = Modifier) {
    Surface(
        color = if (accent) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerHigh
        },
        contentColor = if (accent) {
            MaterialTheme.colorScheme.primary
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        },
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

private fun ocAgentLabel(agentId: String, agents: List<OcAgentDto>): String =
    agents.firstOrNull { it.id == agentId }?.name?.ifBlank { agentId } ?: agentId

private fun ocModelLabel(model: OcModelRefDto, models: List<OcModelDto>): String =
    models.firstOrNull { it.id == model.id && it.providerId == model.providerId }
        ?.name?.ifBlank { model.id }
        ?: model.id.ifBlank { "${model.providerId}/${model.id}" }

private fun ocUserDisplayName(username: String, kate: String, stepan: String, fallback: String): String =
    when (username) {
        "kate" -> kate
        "stepan" -> stepan
        else -> username.ifBlank { fallback }
    }

@Composable
private fun roleWithTime(role: String, clock: String): String =
    if (clock.isBlank()) role else stringResource(R.string.opencode_role_time, role, clock)

@Composable
private fun attachmentErrorText(error: OcAttachmentError): String = when (error) {
    is OcAttachmentError.UnsupportedType ->
        stringResource(R.string.opencode_attachment_unsupported, error.name)
    is OcAttachmentError.TooLarge ->
        stringResource(R.string.opencode_attachment_too_large, error.name)
    is OcAttachmentError.Empty ->
        stringResource(R.string.opencode_attachment_empty, error.name)
    is OcAttachmentError.Unreadable ->
        stringResource(R.string.opencode_attachment_unreadable, error.name)
    OcAttachmentError.TooMany -> stringResource(R.string.opencode_attachment_too_many)
    OcAttachmentError.TotalTooLarge -> stringResource(R.string.opencode_attachment_total)
}

private class TakePictureWithGrant : ActivityResultContract<Uri, Boolean>() {
    override fun createIntent(context: Context, input: Uri): Intent =
        Intent(MediaStore.ACTION_IMAGE_CAPTURE)
            .apply {
                val camera = context.packageManager.queryIntentActivities(
                    this,
                    android.content.pm.PackageManager.MATCH_SYSTEM_ONLY or
                        android.content.pm.PackageManager.MATCH_DEFAULT_ONLY,
                ).first { it.activityInfo.exported }.activityInfo
                setClassName(camera.packageName, camera.name)
            }
            .putExtra(MediaStore.EXTRA_OUTPUT, input)
            .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION)

    override fun parseResult(resultCode: Int, intent: Intent?): Boolean =
        resultCode == Activity.RESULT_OK
}

private val PaperclipIcon: ImageVector by lazy {
    ImageVector.Builder(
        name = "Paperclip",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).addPath(
        pathData = addPathNodes(
            "M21 12.5 L12.5 21 a5 5 0 0 1 -7 -7 l9 -9 a3.5 3.5 0 0 1 5 5 l-9 9 a2 2 0 0 1 -3 -3 l8 -8",
        ),
        fill = null,
        stroke = SolidColor(Color.Black),
        strokeLineWidth = 1.8f,
        strokeLineCap = StrokeCap.Round,
        strokeLineJoin = StrokeJoin.Round,
    ).build()
}

private val CameraIcon: ImageVector by lazy {
    ImageVector.Builder(
        name = "Camera",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).addPath(
        pathData = addPathNodes(
            "M9 3 L7.2 5 L4 5 C2.9 5 2 5.9 2 7 L2 19 C2 20.1 2.9 21 4 21 L20 21 " +
                "C21.1 21 22 20.1 22 19 L22 7 C22 5.9 21.1 5 20 5 L16.8 5 L15 3 Z " +
                "M12 17 C9.24 17 7 14.76 7 12 C7 9.24 9.24 7 12 7 C14.76 7 17 9.24 17 12 " +
                "C17 14.76 14.76 17 12 17 Z",
        ),
        fill = SolidColor(Color.Black),
    ).build()
}
