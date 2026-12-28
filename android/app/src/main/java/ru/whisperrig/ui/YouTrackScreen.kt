package ru.whisperrig.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ru.whisperrig.R
import ru.whisperrig.data.YtCommentDto
import ru.whisperrig.data.YtIssueDto
import ru.whisperrig.data.columnNames
import ru.whisperrig.data.displayName
import ru.whisperrig.data.formatMillisDateTimeOrTime
import ru.whisperrig.data.youtrackColumnsForIssue
import ru.whisperrig.data.youtrackStateTone
import ru.whisperrig.data.YouTrackStateTone
import ru.whisperrig.ui.theme.WhisperTheme

@Composable
fun YouTrackScreen(
    state: YouTrackUiState,
    onStart: () -> Unit,
    onRefresh: () -> Unit,
    onSelectBoard: (String) -> Unit,
    onSelectMode: (YouTrackMode) -> Unit,
    onOpenBoards: () -> Unit,
    onCloseBoards: () -> Unit,
    onToggleCompact: () -> Unit,
    onSelectColumn: (String) -> Unit,
    onSearchInput: (String) -> Unit,
    onSearchSubmit: () -> Unit,
    onOpenIssue: (String) -> Unit,
    onCloseIssue: () -> Unit,
    onRetryIssue: () -> Unit,
    onDetailStateChange: (String) -> Unit,
    onDetailAssigneeChange: (String) -> Unit,
    onSaveIssue: () -> Unit,
    onCommentDraftChange: (String) -> Unit,
    onSubmitComment: () -> Unit,
    onOpenCreate: () -> Unit,
    onCloseCreate: () -> Unit,
    onCreateProjectChange: (String) -> Unit,
    onCreateSummaryChange: (String) -> Unit,
    onCreateDescriptionChange: (String) -> Unit,
    onCreateStateChange: (String) -> Unit,
    onCreateAssigneeChange: (String) -> Unit,
    onSubmitCreate: () -> Unit,
) {
    LaunchedEffect(Unit) { onStart() }
    BackHandler(enabled = state.createOpen || state.openIssueId != null || state.boardsOpen) {
        when {
            state.createOpen -> onCloseCreate()
            state.openIssueId != null -> onCloseIssue()
            else -> onCloseBoards()
        }
    }

    when {
        state.createOpen -> CreateIssueContent(
            state = state,
            onClose = onCloseCreate,
            onProjectChange = onCreateProjectChange,
            onSummaryChange = onCreateSummaryChange,
            onDescriptionChange = onCreateDescriptionChange,
            onStateChange = onCreateStateChange,
            onAssigneeChange = onCreateAssigneeChange,
            onSubmit = onSubmitCreate,
        )
        state.openIssueId != null -> IssueDetailContent(
            state = state,
            onBack = onCloseIssue,
            onRetry = onRetryIssue,
            onStateChange = onDetailStateChange,
            onAssigneeChange = onDetailAssigneeChange,
            onSave = onSaveIssue,
            onCommentDraftChange = onCommentDraftChange,
            onSubmitComment = onSubmitComment,
        )
        state.boardsOpen -> BoardListContent(
            state = state,
            onClose = onCloseBoards,
            onRefresh = onRefresh,
            onSelectBoard = onSelectBoard,
        )
        else -> YouTrackMainContent(
            state = state,
            onRefresh = onRefresh,
            onSelectBoard = onSelectBoard,
            onSelectMode = onSelectMode,
            onOpenBoards = onOpenBoards,
            onToggleCompact = onToggleCompact,
            onSelectColumn = onSelectColumn,
            onSearchInput = onSearchInput,
            onSearchSubmit = onSearchSubmit,
            onOpenIssue = onOpenIssue,
            onOpenCreate = onOpenCreate,
        )
    }
}

@Composable
private fun BoardListContent(
    state: YouTrackUiState,
    onClose: () -> Unit,
    onRefresh: () -> Unit,
    onSelectBoard: (String) -> Unit,
) {
    val boards = state.boards
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .padding(start = 4.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            IconButton(
                onClick = onClose,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = stringResource(R.string.common_back),
                )
            }
            Text(
                text = stringResource(R.string.youtrack_boards_title),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (state.refreshing) {
                CircularProgressIndicator(
                    modifier = Modifier.width(20.dp).height(20.dp),
                    strokeWidth = 2.dp,
                )
                Spacer(Modifier.width(8.dp))
            }
            IconButton(
                onClick = onRefresh,
                enabled = !state.refreshing && !state.boardsLoading,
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
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            when {
                state.boardsLoading && boards == null -> LoadingCard(
                    stringResource(R.string.youtrack_boards_loading),
                )
                state.boardsError != null && boards == null -> ErrorCard(
                    error = state.boardsError,
                    onRetry = onRefresh,
                )
                boards != null -> {
                    state.boardsError?.let { error ->
                        ErrorBannerWithRetry(error = error, onRetry = onRefresh)
                    }
                    if (boards.isEmpty()) {
                        EmptyText(stringResource(R.string.youtrack_boards_empty))
                    } else {
                        boards.forEach { board ->
                            BoardCard(
                                board = board,
                                selected = board.id == state.selectedBoardId,
                                onClick = { onSelectBoard(board.id) },
                            )
                        }
                    }
                }
                else -> EmptyText(stringResource(R.string.youtrack_boards_empty))
            }
        }
    }
}

@Composable
private fun BoardCard(
    board: ru.whisperrig.data.YtBoardDto,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val container = if (selected) {
        MaterialTheme.colorScheme.primaryContainer
    } else {
        MaterialTheme.colorScheme.surfaceContainer
    }
    val content = if (selected) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.onSurface
    }
    Surface(
        color = container,
        contentColor = content,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .clickable(onClick = onClick),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            val title = board.name.ifBlank { board.projects.firstOrNull()?.shortName.orEmpty() }
                .ifBlank { "—" }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (selected) {
                    CountBadge(stringResource(R.string.youtrack_boards_current))
                }
            }
            val projects = board.projects.map { it.displayName() }.filter { it != "—" }
                .joinToString(", ")
                .ifBlank { "—" }
            if (projects != title) {
                Text(
                    text = projects,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                text = stringResource(
                    R.string.youtrack_board_meta,
                    board.projects.size,
                    board.columns.size,
                ),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            val columns = board.columnNames()
            if (columns.isNotEmpty()) {
                Text(
                    text = columns.joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun YouTrackMainContent(
    state: YouTrackUiState,
    onRefresh: () -> Unit,
    onSelectBoard: (String) -> Unit,
    onSelectMode: (YouTrackMode) -> Unit,
    onOpenBoards: () -> Unit,
    onToggleCompact: () -> Unit,
    onSelectColumn: (String) -> Unit,
    onSearchInput: (String) -> Unit,
    onSearchSubmit: () -> Unit,
    onOpenIssue: (String) -> Unit,
    onOpenCreate: () -> Unit,
) {
    val boards = state.boards
    val badgeText = when (state.mode) {
        YouTrackMode.Board -> state.issues?.size
        YouTrackMode.My -> state.myIssues?.size
        YouTrackMode.Search -> state.searchResults?.size
    }?.let { stringResource(R.string.youtrack_tasks_count, it) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        SectionTopBar(
            title = stringResource(R.string.youtrack_title),
            subtitle = state.board?.name?.takeIf { state.mode == YouTrackMode.Board },
            badge = badgeText?.let { { CountBadge(it) } },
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
                enabled = !state.refreshing && !state.boardsLoading,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.Refresh,
                    contentDescription = stringResource(R.string.common_refresh),
                )
            }
        }

        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 96.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                state.notice?.let { notice ->
                    NoticeBanner(
                        text = when (notice) {
                            YouTrackNotice.IssueSaved -> stringResource(R.string.youtrack_notice_issue_saved)
                            YouTrackNotice.CommentAdded -> stringResource(R.string.youtrack_notice_comment_added)
                            is YouTrackNotice.IssueCreated -> stringResource(
                                R.string.youtrack_notice_issue_created,
                                notice.idReadable,
                            )
                        },
                        ok = true,
                    )
                }

                when {
                    state.boardsLoading && boards == null -> LoadingCard(
                        stringResource(R.string.youtrack_boards_loading),
                    )
                    state.boardsError != null && boards == null -> ErrorCard(
                        error = state.boardsError,
                        onRetry = onRefresh,
                    )
                    boards != null -> {
                        // Ошибку списка показывает сам режим; общий баннер нужен, только если своей ошибки нет.
                        val modeError = when (state.mode) {
                            YouTrackMode.Board -> state.issuesError
                            YouTrackMode.My -> state.myError
                            YouTrackMode.Search -> state.searchError
                        }
                        state.boardsError?.takeIf { modeError == null }?.let { error ->
                            ErrorBannerWithRetry(error = error, onRetry = onRefresh)
                        }
                        ModeSelector(state.mode, onSelectMode)
                        when (state.mode) {
                            YouTrackMode.Board -> BoardModeContent(
                                state = state,
                                boards = boards,
                                onSelectBoard = onSelectBoard,
                                onOpenBoards = onOpenBoards,
                                onToggleCompact = onToggleCompact,
                                onSelectColumn = onSelectColumn,
                                onOpenIssue = onOpenIssue,
                                onRefresh = onRefresh,
                            )
                            YouTrackMode.My -> MyIssuesContent(
                                state = state,
                                onOpenIssue = onOpenIssue,
                                onRefresh = onRefresh,
                            )
                            YouTrackMode.Search -> SearchContent(
                                state = state,
                                onSearchInput = onSearchInput,
                                onSearchSubmit = onSearchSubmit,
                                onOpenIssue = onOpenIssue,
                            )
                        }
                    }
                    else -> EmptyText(stringResource(R.string.youtrack_boards_empty))
                }
            }

            if (!state.createOpen && !boards.isNullOrEmpty()) {
                FloatingActionButton(
                    onClick = onOpenCreate,
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(16.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Add,
                        contentDescription = stringResource(R.string.youtrack_create),
                    )
                }
            }
        }
    }
}

@Composable
private fun ModeSelector(mode: YouTrackMode, onSelectMode: (YouTrackMode) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        FilterChip(
            selected = mode == YouTrackMode.Board,
            onClick = { onSelectMode(YouTrackMode.Board) },
            label = { Text(stringResource(R.string.youtrack_mode_board)) },
            modifier = Modifier.heightIn(min = 48.dp),
        )
        FilterChip(
            selected = mode == YouTrackMode.My,
            onClick = { onSelectMode(YouTrackMode.My) },
            label = { Text(stringResource(R.string.youtrack_mode_my)) },
            modifier = Modifier.heightIn(min = 48.dp),
        )
        FilterChip(
            selected = mode == YouTrackMode.Search,
            onClick = { onSelectMode(YouTrackMode.Search) },
            label = { Text(stringResource(R.string.youtrack_mode_search)) },
            modifier = Modifier.heightIn(min = 48.dp),
        )
    }
}

@Composable
private fun BoardModeContent(
    state: YouTrackUiState,
    boards: List<ru.whisperrig.data.YtBoardDto>,
    onSelectBoard: (String) -> Unit,
    onOpenBoards: () -> Unit,
    onToggleCompact: () -> Unit,
    onSelectColumn: (String) -> Unit,
    onOpenIssue: (String) -> Unit,
    onRefresh: () -> Unit,
) {
    if (boards.isEmpty()) {
        EmptyText(stringResource(R.string.youtrack_boards_empty))
        return
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        boards.forEach { board ->
            FilterChip(
                selected = board.id == state.selectedBoardId,
                onClick = { onSelectBoard(board.id) },
                label = {
                    Text(
                        text = board.name.ifBlank { board.projects.firstOrNull()?.shortName.orEmpty() },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                modifier = Modifier.heightIn(min = 48.dp),
            )
        }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        FilterChip(
            selected = state.compact,
            onClick = onToggleCompact,
            label = { Text(stringResource(R.string.youtrack_compact_toggle)) },
            modifier = Modifier.heightIn(min = 48.dp),
        )
        OutlinedButton(
            onClick = onOpenBoards,
            shape = MaterialTheme.shapes.large,
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            modifier = Modifier.heightIn(min = 48.dp),
        ) {
            Text(stringResource(R.string.youtrack_boards_open, boards.size))
        }
    }

    val board = state.board ?: boards.firstOrNull { it.id == state.selectedBoardId }
    if (board == null) {
        EmptyText(stringResource(R.string.youtrack_boards_empty))
        return
    }

    state.issuesError?.let { error ->
        ErrorBannerWithRetry(error = error, onRetry = onRefresh)
    }

    val issues = state.issues
    val baseColumns = board.columns.map { it.name }.filter { it.isNotBlank() }
    val extraColumns = issues.orEmpty()
        .map { it.state }
        .filter { it.isNotBlank() && it !in baseColumns }
        .distinct()
    val columns = baseColumns + extraColumns

    when {
        issues == null && (state.issuesLoading || state.issuesError == null) -> LoadingCard(
            stringResource(R.string.youtrack_board_loading),
        )
        issues == null -> Unit
        columns.isEmpty() -> EmptyText(stringResource(R.string.youtrack_column_empty))
        state.compact -> {
            val selected = state.selectedColumn?.takeIf { it in columns } ?: columns.firstOrNull()
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                columns.forEach { column ->
                    FilterChip(
                        selected = column == selected,
                        onClick = { onSelectColumn(column) },
                        label = {
                            Text(stringResource(R.string.youtrack_column_count, column, issues.count { it.state == column }))
                        },
                        modifier = Modifier.heightIn(min = 48.dp),
                    )
                }
            }
            val columnIssues = issues.filter { it.state == selected }
            if (columnIssues.isEmpty()) {
                EmptyText(stringResource(R.string.youtrack_column_empty))
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    columnIssues.forEach { issue ->
                        IssueCard(issue = issue, onClick = { onOpenIssue(issue.apiIdForUi()) })
                    }
                }
            }
        }
        else -> Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            columns.forEach { column ->
                val columnIssues = issues.filter { it.state == column }
                Column(
                    modifier = Modifier.width(280.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = column,
                            style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier.weight(1f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        CountBadge(columnIssues.size.toString())
                    }
                    if (columnIssues.isEmpty()) {
                        Text(
                            text = stringResource(R.string.youtrack_column_empty),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        columnIssues.forEach { issue ->
                            IssueCard(issue = issue, onClick = { onOpenIssue(issue.apiIdForUi()) })
                        }
                    }
                }
            }
        }
    }
}

private fun YtIssueDto.apiIdForUi(): String = idReadable.ifBlank { id }

@Composable
private fun MyIssuesContent(
    state: YouTrackUiState,
    onOpenIssue: (String) -> Unit,
    onRefresh: () -> Unit,
) {
    val issues = state.myIssues
    state.myError?.let { error ->
        if (issues == null) {
            ErrorCard(error = error, onRetry = onRefresh)
            return
        }
        ErrorBannerWithRetry(error = error, onRetry = onRefresh)
    }
    when {
        issues == null && (state.myLoading || state.myError == null) -> LoadingCard(
            stringResource(R.string.youtrack_my_loading),
        )
        issues == null -> Unit
        issues.isEmpty() -> EmptyText(stringResource(R.string.youtrack_my_empty))
        else -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            issues.forEach { issue ->
                IssueCard(issue = issue, onClick = { onOpenIssue(issue.apiIdForUi()) })
            }
        }
    }
}

@Composable
private fun SearchContent(
    state: YouTrackUiState,
    onSearchInput: (String) -> Unit,
    onSearchSubmit: () -> Unit,
    onOpenIssue: (String) -> Unit,
) {
    OutlinedTextField(
        value = state.searchInput,
        onValueChange = onSearchInput,
        label = { Text(stringResource(R.string.youtrack_search_hint)) },
        singleLine = true,
        enabled = !state.searchLoading,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { onSearchSubmit() }),
        modifier = Modifier.fillMaxWidth(),
    )
    Button(
        onClick = onSearchSubmit,
        enabled = !state.searchLoading,
        shape = MaterialTheme.shapes.large,
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
    ) {
        Text(
            stringResource(
                if (state.searchLoading) R.string.youtrack_search_loading else R.string.youtrack_search_action,
            ),
        )
    }

    val results = state.searchResults
    state.searchError?.let { error ->
        if (results == null) {
            ErrorCard(error = error, onRetry = onSearchSubmit)
            return
        }
        ErrorBannerWithRetry(error = error, onRetry = onSearchSubmit)
    }
    when {
        state.searchQuery.isBlank() -> EmptyText(stringResource(R.string.youtrack_search_prompt))
        results == null && (state.searchLoading || state.searchError == null) -> LoadingCard(
            stringResource(R.string.youtrack_search_loading),
        )
        results == null -> Unit
        results.isEmpty() -> EmptyText(stringResource(R.string.youtrack_search_empty))
        else -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            results.forEach { issue ->
                IssueCard(issue = issue, onClick = { onOpenIssue(issue.apiIdForUi()) })
            }
        }
    }
}

@Composable
private fun IssueCard(issue: YtIssueDto, onClick: () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer,
        contentColor = MaterialTheme.colorScheme.onSurface,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .clickable(onClick = onClick),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = issue.idReadable.ifBlank { issue.id },
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                StateBadge(state = issue.state, resolved = issue.resolved != null)
            }
            Text(
                text = issue.summary,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = issue.assignee?.displayName() ?: stringResource(R.string.youtrack_no_assignee),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun StateBadge(state: String, resolved: Boolean) {
    val text = state.ifBlank { stringResource(R.string.youtrack_no_status) }
    val statusColors = WhisperTheme.statusColors
    val (container, content) = when (youtrackStateTone(state, resolved)) {
        YouTrackStateTone.Done -> statusColors.okContainer to statusColors.ok
        YouTrackStateTone.Active ->
            MaterialTheme.colorScheme.primaryContainer to MaterialTheme.colorScheme.primary
        YouTrackStateTone.Warn -> statusColors.warnContainer to statusColors.warn
        YouTrackStateTone.Neutral ->
            MaterialTheme.colorScheme.surfaceContainerHigh to MaterialTheme.colorScheme.onSurfaceVariant
    }
    Surface(
        color = container,
        contentColor = content,
        shape = RoundedCornerShape(4.dp),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
        )
    }
}

@Composable
private fun IssueDetailContent(
    state: YouTrackUiState,
    onBack: () -> Unit,
    onRetry: () -> Unit,
    onStateChange: (String) -> Unit,
    onAssigneeChange: (String) -> Unit,
    onSave: () -> Unit,
    onCommentDraftChange: (String) -> Unit,
    onSubmitComment: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .padding(start = 4.dp, end = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            IconButton(
                onClick = onBack,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = stringResource(R.string.common_back),
                )
            }
            val headerId = state.issue?.let { it.idReadable.ifBlank { it.id } }
                ?: state.openIssueId.orEmpty()
            Text(
                text = headerId,
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            state.issue?.let { issue ->
                StateBadge(state = issue.state, resolved = issue.resolved != null)
            }
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            state.notice?.let { notice ->
                val text = when (notice) {
                    YouTrackNotice.IssueSaved -> stringResource(R.string.youtrack_notice_issue_saved)
                    YouTrackNotice.CommentAdded -> stringResource(R.string.youtrack_notice_comment_added)
                    is YouTrackNotice.IssueCreated -> stringResource(
                        R.string.youtrack_notice_issue_created,
                        notice.idReadable,
                    )
                }
                NoticeBanner(text = text, ok = true)
            }

            val issue = state.issue
            if (issue == null) {
                state.issueError?.let { error ->
                    ErrorCard(error = error, onRetry = onRetry)
                }
                if (state.issueError == null || state.issueLoading) {
                    LoadingCard(stringResource(R.string.youtrack_task_loading))
                }
                return@Column
            }

            state.issueError?.let { error ->
                ErrorBannerWithRetry(error = error, onRetry = onRetry)
            }

            Text(
                text = issue.summary,
                style = MaterialTheme.typography.titleLarge,
            )
            val projectName = issue.project.displayName()
            if (projectName != "—") {
                Text(
                    text = projectName,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            val stateOptions = (youtrackColumnsForIssue(state.boards.orEmpty(), issue) + state.detailState)
                .filter { it.isNotBlank() }
                .distinct()
            val users = (state.users + listOfNotNull(issue.assignee)).distinctBy { it.id }
                .filter { it.id.isNotBlank() }
            val assigneeOptions = buildList {
                add("" to stringResource(R.string.youtrack_unassigned))
                users.forEach { add(it.id to it.displayName()) }
            }
            val assigneeValue = state.detailAssigneeId.takeIf { it.isNotBlank() }?.let { id ->
                users.firstOrNull { it.id == id }?.displayName() ?: id
            } ?: stringResource(R.string.youtrack_unassigned)
            val changed = state.detailState != issue.state ||
                state.detailAssigneeId != issue.assignee?.id.orEmpty()

            SectionCard {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SelectorField(
                        label = stringResource(R.string.youtrack_field_status),
                        value = state.detailState.ifBlank { stringResource(R.string.youtrack_no_status) },
                        options = stateOptions.map { it to it },
                        enabled = !state.saving && stateOptions.isNotEmpty(),
                        onSelect = onStateChange,
                    )
                    SelectorField(
                        label = stringResource(R.string.youtrack_field_assignee),
                        value = assigneeValue,
                        options = assigneeOptions,
                        enabled = !state.saving && assigneeOptions.isNotEmpty(),
                        onSelect = onAssigneeChange,
                    )
                    state.usersError?.let { ErrorBanner(it) }
                    state.saveError?.let { ErrorBanner(it) }
                    Button(
                        onClick = onSave,
                        enabled = changed && !state.saving,
                        shape = MaterialTheme.shapes.large,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    ) {
                        Text(
                            stringResource(
                                if (state.saving) R.string.youtrack_saving else R.string.youtrack_save,
                            ),
                        )
                    }
                }
            }

            Text(
                text = stringResource(R.string.youtrack_description_title),
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                text = issue.description.ifBlank { "—" },
                style = MaterialTheme.typography.bodyLarge,
            )

            Text(
                text = stringResource(R.string.youtrack_comments_title),
                style = MaterialTheme.typography.titleMedium,
            )
            if (issue.comments.isEmpty()) {
                Text(
                    text = stringResource(R.string.youtrack_comments_empty),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    issue.comments.forEach { comment -> CommentCard(comment) }
                }
            }

            state.commentError?.let { ErrorBanner(it) }
            OutlinedTextField(
                value = state.commentDraft,
                onValueChange = onCommentDraftChange,
                label = { Text(stringResource(R.string.youtrack_comment_new)) },
                enabled = !state.commentSaving,
                minLines = 2,
                modifier = Modifier.fillMaxWidth(),
            )
            Button(
                onClick = onSubmitComment,
                enabled = state.commentDraft.trim().isNotEmpty() && !state.commentSaving,
                shape = MaterialTheme.shapes.large,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            ) {
                Text(
                    stringResource(
                        if (state.commentSaving) R.string.youtrack_comment_sending
                        else R.string.youtrack_comment_send,
                    ),
                )
            }
        }
    }
}

@Composable
private fun CommentCard(comment: YtCommentDto) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer,
        contentColor = MaterialTheme.colorScheme.onSurface,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            val author = comment.author?.displayName()
                ?: stringResource(R.string.youtrack_comment_unknown_author)
            val time = comment.created?.let { formatMillisDateTimeOrTime(it) } ?: "—"
            Text(
                text = stringResource(R.string.youtrack_comment_meta, author, time),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = comment.text,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

@Composable
private fun CreateIssueContent(
    state: YouTrackUiState,
    onClose: () -> Unit,
    onProjectChange: (String) -> Unit,
    onSummaryChange: (String) -> Unit,
    onDescriptionChange: (String) -> Unit,
    onStateChange: (String) -> Unit,
    onAssigneeChange: (String) -> Unit,
    onSubmit: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .padding(start = 4.dp, end = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            IconButton(
                onClick = onClose,
                enabled = !state.createSaving,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = stringResource(R.string.common_back),
                )
            }
            Text(
                text = stringResource(R.string.youtrack_create_title),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            val board = state.board
                ?: state.boards?.firstOrNull { it.id == state.selectedBoardId }
                ?: state.boards?.firstOrNull()
            val projects = board?.projects.orEmpty()
            val projectOptions = projects.map { it.id to it.displayName() }
            val projectValue = projects.firstOrNull { it.id == state.createProjectId }
                ?.displayName()
                ?.ifBlank { "—" }
                ?: "—"
            val stateOptions = board?.columns
                ?.map { it.name }
                ?.filter { it.isNotBlank() }
                .orEmpty()
                .let { list ->
                    if (state.createState.isNotBlank() && state.createState !in list) {
                        list + state.createState
                    } else {
                        list
                    }
                }
            val users = (state.users + listOfNotNull(state.me)).distinctBy { it.id }
                .filter { it.id.isNotBlank() }
            val assigneeOptions = buildList {
                add("" to stringResource(R.string.youtrack_unassigned))
                users.forEach { add(it.id to it.displayName()) }
            }
            val assigneeValue = state.createAssigneeId
                .takeIf { it.isNotBlank() }
                ?.let { id -> users.firstOrNull { it.id == id }?.displayName() ?: id }
                ?: stringResource(R.string.youtrack_unassigned)

            SectionCard {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SelectorField(
                        label = stringResource(R.string.youtrack_field_project),
                        value = projectValue,
                        options = projectOptions,
                        enabled = !state.createSaving && projectOptions.isNotEmpty(),
                        onSelect = onProjectChange,
                    )
                    if (state.createValidation == YouTrackCreateValidation.ProjectRequired) {
                        ValidationText(stringResource(R.string.youtrack_error_project_required))
                    }
                    OutlinedTextField(
                        value = state.createSummary,
                        onValueChange = onSummaryChange,
                        label = { Text(stringResource(R.string.youtrack_field_summary)) },
                        singleLine = true,
                        enabled = !state.createSaving,
                        isError = state.createValidation == YouTrackCreateValidation.SummaryRequired,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (state.createValidation == YouTrackCreateValidation.SummaryRequired) {
                        ValidationText(stringResource(R.string.youtrack_error_summary_required))
                    }
                    OutlinedTextField(
                        value = state.createDescription,
                        onValueChange = onDescriptionChange,
                        label = { Text(stringResource(R.string.youtrack_field_description)) },
                        enabled = !state.createSaving,
                        minLines = 3,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    SelectorField(
                        label = stringResource(R.string.youtrack_field_status),
                        value = state.createState.ifBlank { stringResource(R.string.youtrack_no_status) },
                        options = stateOptions.map { it to it },
                        enabled = !state.createSaving && stateOptions.isNotEmpty(),
                        onSelect = onStateChange,
                    )
                    SelectorField(
                        label = stringResource(R.string.youtrack_field_assignee),
                        value = assigneeValue,
                        options = assigneeOptions,
                        enabled = !state.createSaving && assigneeOptions.isNotEmpty(),
                        onSelect = onAssigneeChange,
                    )
                    state.usersError?.let { ErrorBanner(it) }
                    state.createError?.let { ErrorBanner(it) }
                    Button(
                        onClick = onSubmit,
                        enabled = !state.createSaving,
                        shape = MaterialTheme.shapes.large,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    ) {
                        Text(
                            stringResource(
                                if (state.createSaving) R.string.youtrack_creating
                                else R.string.youtrack_create_submit,
                            ),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SelectorField(
    label: String,
    value: String,
    options: List<Pair<String, String>>,
    enabled: Boolean,
    onSelect: (String) -> Unit,
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Box {
            OutlinedButton(
                onClick = { expanded = true },
                enabled = enabled && options.isNotEmpty(),
                shape = MaterialTheme.shapes.extraSmall,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            ) {
                Text(
                    text = value.ifBlank { "—" },
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f),
                    textAlign = TextAlign.Start,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Icon(
                    imageVector = Icons.Filled.ArrowDropDown,
                    contentDescription = null,
                )
            }
            DropdownMenu(
                expanded = expanded && enabled && options.isNotEmpty(),
                onDismissRequest = { expanded = false },
            ) {
                options.forEach { (optionValue, optionLabel) ->
                    DropdownMenuItem(
                        text = { Text(optionLabel) },
                        onClick = {
                            expanded = false
                            onSelect(optionValue)
                        },
                        modifier = Modifier.heightIn(min = 48.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun ValidationText(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.error,
    )
}

@Composable
private fun LoadingCard(text: String) {
    SectionCard {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            CircularProgressIndicator(
                modifier = Modifier.width(18.dp).height(18.dp),
                strokeWidth = 2.dp,
            )
            Text(
                text = text,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun EmptyText(text: String) {
    SectionCard {
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun ErrorCard(error: DashboardError, onRetry: () -> Unit) {
    SectionCard {
        Column {
            ErrorBanner(error)
            Spacer(Modifier.height(12.dp))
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
}

@Composable
private fun ErrorBannerWithRetry(error: DashboardError, onRetry: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ErrorBanner(error)
        OutlinedButton(
            onClick = onRetry,
            shape = MaterialTheme.shapes.large,
            modifier = Modifier.heightIn(min = 48.dp),
        ) {
            Text(stringResource(R.string.common_retry))
        }
    }
}
