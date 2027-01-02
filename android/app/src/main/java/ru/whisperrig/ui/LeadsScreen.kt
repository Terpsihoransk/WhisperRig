package ru.whisperrig.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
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
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ru.whisperrig.R
import ru.whisperrig.data.LEAD_STATUSES
import ru.whisperrig.data.LeadDto
import ru.whisperrig.data.clipLeadText
import ru.whisperrig.data.formatLeadDate
import ru.whisperrig.data.leadActiveCount
import ru.whisperrig.data.leadMessengerLabel
import ru.whisperrig.data.leadStatusLabel
import ru.whisperrig.data.leadTotalCount
import ru.whisperrig.data.pluralLeads
import ru.whisperrig.data.pluralNotes
import ru.whisperrig.ui.theme.WhisperTheme

@Composable
fun LeadsScreen(
    state: LeadsUiState,
    wide: Boolean,
    onStart: (Boolean) -> Unit,
    onRefresh: () -> Unit,
    onViewModeChange: (LeadsViewMode) -> Unit,
    onStatusFilterChange: (String?) -> Unit,
    onPeriodChange: (LeadsPeriod) -> Unit,
    onSearchInputChange: (String) -> Unit,
    onSearchSubmit: () -> Unit,
    onMatchChange: (LeadSearchMatch) -> Unit,
    onLoadMore: () -> Unit,
    onLoadMoreColumn: (String) -> Unit,
    onUpdateStatus: (String, String) -> Unit,
    onRetryTelegram: (String) -> Unit,
    onDismissNotice: () -> Unit,
    onOpenLead: (String) -> Unit,
) {
    LaunchedEffect(Unit) { onStart(wide) }
    val counts = state.counts
    val subtitle = if (counts.isNotEmpty()) {
        stringResource(
            R.string.leads_subtitle,
            pluralLeads(leadTotalCount(counts)),
            leadActiveCount(counts),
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
            title = stringResource(R.string.nav_leads),
            subtitle = subtitle,
            actions = {
                if (state.refreshing) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                    )
                    Spacer(Modifier.width(4.dp))
                }
                IconButton(
                    onClick = onRefresh,
                    enabled = !state.loading && !state.refreshing,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Refresh,
                        contentDescription = stringResource(R.string.common_refresh),
                    )
                }
                TextButton(
                    onClick = {
                        onViewModeChange(
                            if (state.viewMode == LeadsViewMode.List) {
                                LeadsViewMode.Board
                            } else {
                                LeadsViewMode.List
                            },
                        )
                    },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(
                        stringResource(
                            if (state.viewMode == LeadsViewMode.List) {
                                R.string.leads_view_kanban
                            } else {
                                R.string.leads_view_list
                            },
                        ),
                    )
                }
            },
        )

        FiltersBlock(
            state = state,
            onStatusFilterChange = onStatusFilterChange,
            onPeriodChange = onPeriodChange,
            onSearchInputChange = onSearchInputChange,
            onSearchSubmit = onSearchSubmit,
            onMatchChange = onMatchChange,
        )

        state.notice?.let { notice ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                NoticeBanner(
                    text = notice,
                    ok = state.noticeOk,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    onClick = onDismissNotice,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.leads_notice_close))
                }
            }
        }

        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            when {
                state.loading && !state.hasData -> LoadingState()
                state.error != null && !state.hasData -> ErrorState(
                    error = state.error,
                    onRetry = onRefresh,
                )
                state.viewMode == LeadsViewMode.List -> ListContent(
                    state = state,
                    onRefresh = onRefresh,
                    onLoadMore = onLoadMore,
                    onUpdateStatus = onUpdateStatus,
                    onRetryTelegram = onRetryTelegram,
                    onOpenLead = onOpenLead,
                )
                else -> BoardContent(
                    state = state,
                    onRefresh = onRefresh,
                    onLoadMoreColumn = onLoadMoreColumn,
                    onUpdateStatus = onUpdateStatus,
                    onRetryTelegram = onRetryTelegram,
                    onOpenLead = onOpenLead,
                )
            }
        }
    }
}

@Composable
private fun FiltersBlock(
    state: LeadsUiState,
    onStatusFilterChange: (String?) -> Unit,
    onPeriodChange: (LeadsPeriod) -> Unit,
    onSearchInputChange: (String) -> Unit,
    onSearchSubmit: () -> Unit,
    onMatchChange: (LeadSearchMatch) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            LeadsPeriod.entries.forEach { period ->
                FilterChip(
                    selected = state.period == period,
                    onClick = { onPeriodChange(period) },
                    label = {
                        Text(
                            stringResource(
                                when (period) {
                                    LeadsPeriod.All -> R.string.leads_period_all
                                    LeadsPeriod.Week -> R.string.leads_period_week
                                    LeadsPeriod.Month -> R.string.leads_period_month
                                },
                            ),
                        )
                    },
                )
            }
            LeadSearchMatch.entries.forEach { match ->
                FilterChip(
                    selected = state.match == match,
                    onClick = { onMatchChange(match) },
                    label = {
                        Text(
                            stringResource(
                                when (match) {
                                    LeadSearchMatch.Contains -> R.string.leads_match_contains
                                    LeadSearchMatch.Prefix -> R.string.leads_match_prefix
                                },
                            ),
                        )
                    },
                )
            }
        }
        if (state.viewMode == LeadsViewMode.List) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilterChip(
                    selected = state.statusFilter == null,
                    onClick = { onStatusFilterChange(null) },
                    label = { Text(stringResource(R.string.leads_status_all)) },
                )
                LEAD_STATUSES.forEach { status ->
                    FilterChip(
                        selected = state.statusFilter == status,
                        onClick = { onStatusFilterChange(status) },
                        label = { Text(leadStatusLabel(status)) },
                    )
                }
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                value = state.searchInput,
                onValueChange = onSearchInputChange,
                modifier = Modifier.weight(1f),
                singleLine = true,
                label = { Text(stringResource(R.string.leads_search_hint)) },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { onSearchSubmit() }),
            )
            Button(
                onClick = onSearchSubmit,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.leads_search_action))
            }
        }
        state.searchHint?.let { hint ->
            Text(
                text = hint,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
    }
}

@Composable
private fun LoadingState() {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            CircularProgressIndicator()
            Text(
                text = stringResource(R.string.leads_loading),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 12.dp),
            )
        }
    }
}

@Composable
private fun ErrorState(error: DashboardError, onRetry: () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            ErrorBanner(error = error)
            Button(
                onClick = onRetry,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.common_retry))
            }
        }
    }
}

@Composable
private fun ListContent(
    state: LeadsUiState,
    onRefresh: () -> Unit,
    onLoadMore: () -> Unit,
    onUpdateStatus: (String, String) -> Unit,
    onRetryTelegram: (String) -> Unit,
    onOpenLead: (String) -> Unit,
) {
    if (state.items.isEmpty()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            state.error?.let { error ->
                ErrorBanner(error = error)
                Button(onClick = onRefresh, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.common_retry))
                }
            }
            Text(
                text = stringResource(
                    if (state.statusFilter != null || state.searchQuery.isNotBlank() || state.period != LeadsPeriod.All) {
                        R.string.leads_empty_filtered
                    } else {
                        R.string.leads_empty
                    },
                ),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        return
    }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 96.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        state.error?.let { error ->
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    ErrorBanner(error = error)
                    OutlinedButton(
                        onClick = onRefresh,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(stringResource(R.string.common_retry))
                    }
                }
            }
        }
        items(state.items, key = { it.id }) { lead ->
            LeadCard(
                lead = lead,
                onOpen = { onOpenLead(lead.id) },
                onUpdateStatus = onUpdateStatus,
                onRetryTelegram = onRetryTelegram,
            )
        }
        if (state.nextCursor != null) {
            item {
                OutlinedButton(
                    onClick = onLoadMore,
                    enabled = !state.loadingMore,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                ) {
                    if (state.loadingMore) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                    }
                    Text(
                        stringResource(
                            if (state.loadingMore) R.string.common_loading else R.string.leads_load_more,
                        ),
                    )
                }
            }
        }
    }
}

@Composable
private fun BoardContent(
    state: LeadsUiState,
    onRefresh: () -> Unit,
    onLoadMoreColumn: (String) -> Unit,
    onUpdateStatus: (String, String) -> Unit,
    onRetryTelegram: (String) -> Unit,
    onOpenLead: (String) -> Unit,
) {
    val configuration = LocalConfiguration.current
    val columnWidth = if (configuration.screenWidthDp >= 840) 320.dp else 280.dp
    Column(modifier = Modifier.fillMaxSize()) {
        state.error?.let { error ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ErrorBanner(error = error, modifier = Modifier.weight(1f))
                TextButton(
                    onClick = onRefresh,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.common_retry))
                }
            }
        }
        LazyRow(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 96.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            items(LEAD_STATUSES, key = { it }) { status ->
                val column = state.columns[status] ?: LeadBoardColumnState()
                BoardColumn(
                    status = status,
                    count = state.counts[status] ?: column.items.size,
                    column = column,
                    width = columnWidth,
                    loadingMore = state.loadingColumns.contains(status),
                    onLoadMoreColumn = onLoadMoreColumn,
                    onUpdateStatus = onUpdateStatus,
                    onRetryTelegram = onRetryTelegram,
                    onOpenLead = onOpenLead,
                )
            }
        }
    }
}

@Composable
private fun BoardColumn(
    status: String,
    count: Int,
    column: LeadBoardColumnState,
    width: androidx.compose.ui.unit.Dp,
    loadingMore: Boolean,
    onLoadMoreColumn: (String) -> Unit,
    onUpdateStatus: (String, String) -> Unit,
    onRetryTelegram: (String) -> Unit,
    onOpenLead: (String) -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer,
        contentColor = MaterialTheme.colorScheme.onSurface,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier.width(width).fillMaxHeight(),
    ) {
        Column(modifier = Modifier.padding(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = leadStatusLabel(status),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                CountBadge(count.toString())
            }
            if (column.items.isEmpty()) {
                Text(
                    text = stringResource(R.string.leads_column_empty),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp),
                )
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(bottom = 8.dp),
                ) {
                    items(column.items, key = { it.id }) { lead ->
                        LeadCard(
                            lead = lead,
                            compact = true,
                            onOpen = { onOpenLead(lead.id) },
                            onUpdateStatus = onUpdateStatus,
                            onRetryTelegram = onRetryTelegram,
                        )
                    }
                    if (column.nextCursor != null) {
                        item {
                            OutlinedButton(
                                onClick = { onLoadMoreColumn(status) },
                                enabled = !loadingMore,
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                            ) {
                                if (loadingMore) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(16.dp),
                                        strokeWidth = 2.dp,
                                    )
                                    Spacer(Modifier.width(6.dp))
                                }
                                Text(stringResource(R.string.leads_column_more))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LeadCard(
    lead: LeadDto,
    compact: Boolean = false,
    onOpen: () -> Unit,
    onUpdateStatus: (String, String) -> Unit,
    onRetryTelegram: (String) -> Unit,
) {
    WhisperCard(
        modifier = Modifier.clickable(onClick = onOpen),
        contentPadding = PaddingValues(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = lead.name.ifBlank { "—" },
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "${lead.shortId} · ${formatLeadDate(lead.createdAt)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            LeadStatusBadge(lead.status)
            StatusMenu(lead = lead, onUpdateStatus = onUpdateStatus)
        }
        val contactLine = listOf(
            leadMessengerLabel(lead.messenger),
            lead.contact,
        ).filter { it.isNotBlank() }.joinToString(" · ")
        if (contactLine.isNotBlank()) {
            Text(
                text = contactLine,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
        if (lead.businessArea.isNotBlank()) {
            Text(
                text = lead.businessArea,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (lead.requestText.isNotBlank()) {
            Text(
                text = clipLeadText(lead.requestText, if (compact) 90 else 160),
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(top = 4.dp),
                maxLines = if (compact) 3 else 4,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = pluralNotes(lead.notesCount),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            if (lead.telegram.syncFailed) {
                val warnColor = WhisperTheme.statusColors.warn
                Text(
                    text = stringResource(R.string.leads_telegram_not_synced),
                    style = MaterialTheme.typography.labelMedium,
                    color = warnColor,
                )
                TextButton(
                    onClick = { onRetryTelegram(lead.id) },
                    modifier = Modifier.heightIn(min = 48.dp),
                    contentPadding = PaddingValues(horizontal = 8.dp),
                ) {
                    Text(
                        text = stringResource(R.string.leads_retry_telegram),
                        color = warnColor,
                    )
                }
            }
        }
    }
}

@Composable
private fun StatusMenu(lead: LeadDto, onUpdateStatus: (String, String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconButton(
            onClick = { expanded = true },
            modifier = Modifier.size(40.dp),
        ) {
            Icon(
                imageVector = Icons.Filled.MoreVert,
                contentDescription = stringResource(R.string.leads_status_menu),
            )
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
        ) {
            LEAD_STATUSES.filter { it != lead.status }.forEach { status ->
                DropdownMenuItem(
                    text = { Text(leadStatusLabel(status)) },
                    onClick = {
                        expanded = false
                        onUpdateStatus(lead.id, status)
                    },
                    modifier = Modifier.heightIn(min = 48.dp),
                )
            }
        }
    }
}

@Composable
internal fun LeadStatusBadge(status: String, modifier: Modifier = Modifier) {
    val colors = WhisperTheme.statusColors
    val container = when (status) {
        "new" -> MaterialTheme.colorScheme.primaryContainer
        "contacted" -> MaterialTheme.colorScheme.tertiaryContainer
        "in_progress" -> colors.warnContainer
        "support" -> colors.okContainer
        else -> colors.offContainer
    }
    val content = when (status) {
        "new" -> MaterialTheme.colorScheme.primary
        "contacted" -> MaterialTheme.colorScheme.tertiary
        "in_progress" -> colors.warn
        "support" -> colors.ok
        else -> colors.off
    }
    Surface(
        modifier = modifier,
        color = container,
        contentColor = content,
        shape = RoundedCornerShape(4.dp),
    ) {
        Text(
            text = leadStatusLabel(status),
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            maxLines = 1,
        )
    }
}
