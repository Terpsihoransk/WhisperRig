package ru.whisperrig.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ru.whisperrig.R
import ru.whisperrig.data.DeviceDto
import ru.whisperrig.data.NotificationCategorySettingDto
import ru.whisperrig.data.NotificationSettingsDto
import ru.whisperrig.data.formatServerDateTime
import ru.whisperrig.ui.theme.WhisperThemeMode

@Composable
fun SettingsScreen(
    state: SettingsUiState,
    username: String,
    onStart: () -> Unit,
    onRefresh: () -> Unit,
    onCategoryChange: (key: String, enabled: Boolean) -> Unit,
    onQuietEnabledChange: (Boolean) -> Unit,
    onQuietStartChange: (String) -> Unit,
    onQuietEndChange: (String) -> Unit,
    onSaveQuietHours: () -> Unit,
    onRequestRevoke: (DeviceDto) -> Unit,
    onCancelRevoke: () -> Unit,
    onConfirmRevoke: () -> Unit,
    onOpenNotifications: () -> Unit,
    themeMode: WhisperThemeMode,
    onThemeModeChange: (WhisperThemeMode) -> Unit,
    onLogout: () -> Unit,
) {
    LaunchedEffect(Unit) { onStart() }
    val loading = state.devicesLoading || state.settingsLoading
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        SectionTopBar(title = stringResource(R.string.settings_title)) {
            if (loading) {
                CircularProgressIndicator(modifier = Modifier.width(20.dp).height(20.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(8.dp))
            }
            IconButton(
                onClick = onRefresh,
                enabled = !loading && !state.updating && !state.revoking,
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
            state.notice?.let { notice ->
                val text = when (notice) {
                    SettingsNotice.DeviceRevoked -> stringResource(R.string.settings_device_revoked)
                    SettingsNotice.QuietHoursSaved -> stringResource(R.string.settings_quiet_saved)
                }
                NoticeBanner(text = text, ok = true)
            }

            ProfileCard(username)
            ThemeCard(themeMode = themeMode, onThemeModeChange = onThemeModeChange)
            DevicesCard(
                state = state,
                onRefresh = onRefresh,
                onRequestRevoke = onRequestRevoke,
            )
            OutlinedButton(
                onClick = onOpenNotifications,
                shape = MaterialTheme.shapes.large,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.settings_system_notifications))
            }
            CategoriesCard(
                state = state,
                onCategoryChange = onCategoryChange,
                onRefresh = onRefresh,
            )
            QuietHoursCard(
                state = state,
                onQuietEnabledChange = onQuietEnabledChange,
                onQuietStartChange = onQuietStartChange,
                onQuietEndChange = onQuietEndChange,
                onSaveQuietHours = onSaveQuietHours,
            )
            OutlinedButton(
                onClick = onLogout,
                enabled = !state.loggingOut,
                shape = MaterialTheme.shapes.large,
                colors = ButtonDefaults.outlinedButtonColors(
                    contentColor = MaterialTheme.colorScheme.error,
                ),
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            ) {
                Text(
                    stringResource(
                        if (state.loggingOut) R.string.settings_logging_out
                        else R.string.settings_logout,
                    ),
                )
            }
        }
    }

    state.deviceToRevoke?.let { device ->
        RevokeDialog(
            device = device,
            revoking = state.revoking,
            onDismiss = onCancelRevoke,
            onConfirm = onConfirmRevoke,
        )
    }
}

@Composable
private fun ProfileCard(username: String) {
    SectionCard {
        Column {
            Text(
                text = stringResource(R.string.settings_profile_title),
                style = MaterialTheme.typography.titleLarge,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = username.takeIf { it.isNotBlank() } ?: "—",
                style = MaterialTheme.typography.titleMedium,
            )
            if (username.isNotBlank()) {
                Text(
                    text = stringResource(R.string.settings_profile_subtitle, username),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun ThemeCard(
    themeMode: WhisperThemeMode,
    onThemeModeChange: (WhisperThemeMode) -> Unit,
) {
    SectionCard {
        Column {
            Text(
                text = stringResource(R.string.settings_theme_title),
                style = MaterialTheme.typography.titleLarge,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = stringResource(R.string.settings_theme_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(8.dp))
            ThemeOption(
                mode = WhisperThemeMode.FOREST,
                label = stringResource(R.string.settings_theme_forest),
                current = themeMode,
                onSelect = onThemeModeChange,
            )
            ThemeOption(
                mode = WhisperThemeMode.LIGHT,
                label = stringResource(R.string.settings_theme_light),
                current = themeMode,
                onSelect = onThemeModeChange,
            )
            ThemeOption(
                mode = WhisperThemeMode.WARM,
                label = stringResource(R.string.settings_theme_warm),
                current = themeMode,
                onSelect = onThemeModeChange,
            )
        }
    }
}

@Composable
private fun ThemeOption(
    mode: WhisperThemeMode,
    label: String,
    current: WhisperThemeMode,
    onSelect: (WhisperThemeMode) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable(role = Role.RadioButton) { onSelect(mode) },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        RadioButton(
            selected = mode == current,
            onClick = { onSelect(mode) },
        )
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
        )
    }
}

@Composable
private fun DevicesCard(
    state: SettingsUiState,
    onRefresh: () -> Unit,
    onRequestRevoke: (DeviceDto) -> Unit,
) {
    SectionCard {
        Column {
            Text(
                text = stringResource(R.string.settings_devices_title),
                style = MaterialTheme.typography.titleLarge,
            )
            Spacer(Modifier.height(8.dp))
            when {
                state.devicesLoading && state.devices.isEmpty() -> LoadingRow(
                    stringResource(R.string.settings_devices_loading),
                )
                state.devicesError != null && state.devices.isEmpty() -> {
                    ErrorBanner(state.devicesError)
                    Spacer(Modifier.height(8.dp))
                    Button(
                        onClick = onRefresh,
                        enabled = !state.devicesLoading,
                        shape = MaterialTheme.shapes.large,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary,
                        ),
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) { Text(stringResource(R.string.common_retry)) }
                }
                state.devices.isEmpty() -> Text(
                    text = stringResource(R.string.settings_devices_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                else -> {
                    if (state.devicesError != null) {
                        ErrorBanner(state.devicesError)
                        Spacer(Modifier.height(8.dp))
                    }
                    state.devices.forEachIndexed { index, device ->
                        if (index > 0) Spacer(Modifier.height(4.dp))
                        DeviceRow(
                            device = device,
                            enabled = !state.revoking && !state.updating,
                            onRequestRevoke = onRequestRevoke,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DeviceRow(
    device: DeviceDto,
    enabled: Boolean,
    onRequestRevoke: (DeviceDto) -> Unit,
) {
    val kindLabel = when (device.kind) {
        "android" -> stringResource(R.string.settings_device_kind_android)
        "web" -> stringResource(R.string.settings_device_kind_web)
        else -> device.kind
    }
    val meta = listOfNotNull(
        kindLabel.takeIf { it.isNotBlank() },
        stringResource(
            R.string.settings_device_meta,
            formatServerDateTime(device.createdAt),
            formatServerDateTime(device.lastSeenAt),
        ),
    ).joinToString(" · ")
    val deviceLabel = device.name.ifBlank { device.kind.ifBlank { "—" } }
    val revokeDescription = stringResource(R.string.a11y_revoke_device, deviceLabel)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = deviceLabel,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = meta,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (device.current) {
            CountBadge(stringResource(R.string.settings_device_current))
        }
        TextButton(
            onClick = { onRequestRevoke(device) },
            enabled = enabled,
            modifier = Modifier
                .heightIn(min = 48.dp)
                .semantics { contentDescription = revokeDescription },
        ) {
            Text(stringResource(R.string.settings_revoke))
        }
    }
}

@Composable
private fun CategoriesCard(
    state: SettingsUiState,
    onCategoryChange: (key: String, enabled: Boolean) -> Unit,
    onRefresh: () -> Unit,
) {
    SectionCard {
        Column {
            Text(
                text = stringResource(R.string.settings_categories_title),
                style = MaterialTheme.typography.titleLarge,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = stringResource(R.string.settings_categories_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(8.dp))
            val settings = state.settings
            when {
                settings == null && state.settingsLoading -> LoadingRow(
                    stringResource(R.string.settings_categories_loading),
                )
                settings == null -> {
                    state.settingsError?.let { ErrorBanner(it) }
                    Spacer(Modifier.height(8.dp))
                    Button(
                        onClick = onRefresh,
                        enabled = !state.settingsLoading,
                        shape = MaterialTheme.shapes.large,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary,
                        ),
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) { Text(stringResource(R.string.common_retry)) }
                }
                else -> CategoriesContent(settings, state, onCategoryChange)
            }
            if (settings != null && state.settingsError != null) {
                Spacer(Modifier.height(8.dp))
                ErrorBanner(state.settingsError)
            }
        }
    }
}

@Composable
private fun CategoriesContent(
    settings: NotificationSettingsDto,
    state: SettingsUiState,
    onCategoryChange: (key: String, enabled: Boolean) -> Unit,
) {
    val items = settings.items.ifEmpty {
        settings.categories.map { (key, enabled) ->
            NotificationCategorySettingDto(key = key, label = key, enabled = enabled)
        }
    }
    Column {
        items.forEach { item ->
            val checked = settings.categories[item.key] ?: item.enabled
            val label = item.label.ifBlank { item.key }
            val switchDescription = stringResource(R.string.a11y_category_switch, label)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.weight(1f),
                )
                Switch(
                    checked = checked,
                    onCheckedChange = { enabled -> onCategoryChange(item.key, enabled) },
                    enabled = !state.updating,
                    modifier = Modifier.semantics(mergeDescendants = true) {
                        contentDescription = switchDescription
                    },
                )
            }
        }
    }
}

@Composable
private fun QuietHoursCard(
    state: SettingsUiState,
    onQuietEnabledChange: (Boolean) -> Unit,
    onQuietStartChange: (String) -> Unit,
    onQuietEndChange: (String) -> Unit,
    onSaveQuietHours: () -> Unit,
) {
    val quietSwitchDescription = stringResource(R.string.a11y_quiet_hours_switch)
    SectionCard {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.settings_quiet_title),
                        style = MaterialTheme.typography.titleLarge,
                    )
                    Text(
                        text = stringResource(R.string.settings_quiet_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = state.quietEnabled,
                    onCheckedChange = onQuietEnabledChange,
                    enabled = state.settings != null && !state.updating,
                    modifier = Modifier.semantics(mergeDescendants = true) {
                        contentDescription = quietSwitchDescription
                    },
                )
            }
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                OutlinedTextField(
                    value = state.quietStart,
                    onValueChange = onQuietStartChange,
                    label = { Text(stringResource(R.string.settings_quiet_start)) },
                    singleLine = true,
                    enabled = state.settings != null && !state.updating,
                    modifier = Modifier.weight(1f),
                )
                OutlinedTextField(
                    value = state.quietEnd,
                    onValueChange = onQuietEndChange,
                    label = { Text(stringResource(R.string.settings_quiet_end)) },
                    singleLine = true,
                    enabled = state.settings != null && !state.updating,
                    modifier = Modifier.weight(1f),
                )
            }
            state.quietError?.let { validation ->
                Spacer(Modifier.height(4.dp))
                Text(
                    text = stringResource(
                        when (validation) {
                            QuietHoursValidation.Format -> R.string.settings_quiet_format_error
                            QuietHoursValidation.Same -> R.string.settings_quiet_same_error
                        },
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            Spacer(Modifier.height(12.dp))
            Button(
                onClick = onSaveQuietHours,
                enabled = state.settings != null && !state.updating,
                shape = MaterialTheme.shapes.large,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                ),
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            ) {
                Text(
                    stringResource(
                        if (state.updating) R.string.settings_saving
                        else R.string.settings_quiet_save,
                    ),
                )
            }
        }
    }
}

@Composable
private fun RevokeDialog(
    device: DeviceDto,
    revoking: Boolean,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    val text = if (device.current) {
        stringResource(R.string.settings_revoke_current)
    } else {
        stringResource(R.string.settings_revoke_other, device.name.ifBlank { "—" })
    }
    AlertDialog(
        onDismissRequest = { if (!revoking) onDismiss() },
        title = { Text(stringResource(R.string.settings_revoke_title)) },
        text = { Text(text, style = MaterialTheme.typography.bodyLarge) },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                enabled = !revoking,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(
                    stringResource(
                        if (revoking) R.string.settings_revoking else R.string.settings_revoke_confirm,
                    ),
                )
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                enabled = !revoking,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.common_cancel))
            }
        },
    )
}

@Composable
private fun LoadingRow(text: String) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        CircularProgressIndicator(modifier = Modifier.width(18.dp).height(18.dp), strokeWidth = 2.dp)
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
