package ru.whisperrig.ui

import android.Manifest
import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import ru.whisperrig.R
import ru.whisperrig.data.NotificationStore
import ru.whisperrig.data.TileStatus
import ru.whisperrig.notifications.BackgroundRestrictionGuide
import ru.whisperrig.notifications.NotificationChannels
import ru.whisperrig.notifications.NotificationController
import ru.whisperrig.notifications.WhisperNotifier
import ru.whisperrig.notifications.areSystemNotificationsEnabled
import ru.whisperrig.notifications.backgroundGuideFor
import ru.whisperrig.notifications.hasDndAccess
import ru.whisperrig.notifications.hasNotificationPermission
import ru.whisperrig.ui.theme.WhisperTheme

@Composable
fun NotificationSettingsScreen(
    store: NotificationStore,
    controller: NotificationController,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    var notificationsAllowed by remember { mutableStateOf(areSystemNotificationsEnabled(context)) }
    var runtimePermissionGranted by remember { mutableStateOf(hasNotificationPermission(context)) }
    var dndAccessGranted by remember { mutableStateOf(hasDndAccess(context)) }
    var permissionRequested by rememberSaveable { mutableStateOf(false) }
    var serviceEnabled by remember { mutableStateOf(store.isServiceEnabled()) }
    var testNotificationResult by remember { mutableStateOf<Boolean?>(null) }
    val guide = remember { backgroundGuideFor(Build.MANUFACTURER) }
    val activity = context as? Activity
    val shouldShowRationale = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
        activity?.shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS) == true
    val canRequestPermission = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
        !runtimePermissionGranted && (!permissionRequested || shouldShowRationale)

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) {
        runtimePermissionGranted = hasNotificationPermission(context)
        notificationsAllowed = areSystemNotificationsEnabled(context)
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                runtimePermissionGranted = hasNotificationPermission(context)
                dndAccessGranted = hasDndAccess(context)
                NotificationChannels.ensureCreated(context)
                notificationsAllowed = areSystemNotificationsEnabled(context)
                serviceEnabled = store.isServiceEnabled()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .padding(end = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack, modifier = Modifier.heightIn(min = 48.dp)) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = stringResource(R.string.notifications_back),
                )
            }
            Text(
                text = stringResource(R.string.notifications_title),
                style = MaterialTheme.typography.titleLarge,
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
            PermissionCard(
                notificationsAllowed = notificationsAllowed,
                canRequestPermission = canRequestPermission,
                onRequestPermission = {
                    permissionRequested = true
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    } else {
                        openAppNotificationSettings(context)
                    }
                },
                onOpenSettings = { openAppNotificationSettings(context) },
            )

            DndAccessCard(
                granted = dndAccessGranted,
                onOpenSettings = { openDndAccessSettings(context) },
            )

            BackgroundCard(
                serviceEnabled = serviceEnabled,
                notificationsAllowed = notificationsAllowed,
                testNotificationResult = testNotificationResult,
                onToggle = { enabled ->
                    serviceEnabled = enabled
                    if (enabled) controller.startAndEnable() else controller.disable()
                },
                onSendTest = {
                    testNotificationResult = WhisperNotifier(context).showTestNotification()
                },
            )

            InstructionsCard(
                guide = guide,
                onOpenAppSettings = { openAppDetails(context) },
                onOpenBatterySettings = { openBatterySettings(context) },
                onOpenAutostart = {
                    if (!openAutostartSettings(context, guide)) openAppDetails(context)
                },
            )
        }
    }
}

@Composable
private fun PermissionCard(
    notificationsAllowed: Boolean,
    canRequestPermission: Boolean,
    onRequestPermission: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    WhisperCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(R.string.notifications_permission_title),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.weight(1f),
            )
            if (notificationsAllowed) {
                StatusBadge(TileStatus.OK)
            } else {
                StatusBadge(TileStatus.WARNING)
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = stringResource(
                if (notificationsAllowed) R.string.notifications_permission_granted
                else R.string.notifications_permission_denied,
            ),
            style = MaterialTheme.typography.bodyMedium,
        )
        if (!notificationsAllowed) {
            Spacer(Modifier.height(4.dp))
            Text(
                text = stringResource(R.string.notifications_permission_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (!notificationsAllowed && canRequestPermission) {
            Spacer(Modifier.height(12.dp))
            PrimaryButton(
                text = stringResource(R.string.notifications_permission_allow),
                onClick = onRequestPermission,
            )
        }
        if (!notificationsAllowed) {
            Spacer(Modifier.height(8.dp))
            SecondaryButton(
                text = stringResource(R.string.notifications_permission_settings),
                onClick = onOpenSettings,
            )
        }
    }
}

@Composable
private fun DndAccessCard(
    granted: Boolean,
    onOpenSettings: () -> Unit,
) {
    WhisperCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(R.string.notifications_dnd_title),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.weight(1f),
            )
            if (granted) StatusBadge(TileStatus.OK) else StatusBadge(TileStatus.WARNING)
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = stringResource(
                if (granted) R.string.notifications_dnd_granted
                else R.string.notifications_dnd_denied,
            ),
            style = MaterialTheme.typography.bodyMedium,
        )
        if (!granted) {
            Spacer(Modifier.height(12.dp))
            SecondaryButton(
                text = stringResource(R.string.notifications_dnd_open),
                onClick = onOpenSettings,
            )
        }
    }
}

@Composable
private fun BackgroundCard(
    serviceEnabled: Boolean,
    notificationsAllowed: Boolean,
    testNotificationResult: Boolean?,
    onToggle: (Boolean) -> Unit,
    onSendTest: () -> Unit,
) {
    WhisperCard {
        Text(
            text = stringResource(R.string.notifications_background_title),
            style = MaterialTheme.typography.titleLarge,
        )
        Spacer(Modifier.height(8.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .toggleable(
                    value = serviceEnabled,
                    role = Role.Switch,
                    onValueChange = onToggle,
                ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = stringResource(R.string.notifications_background_switch),
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.weight(1f),
            )
            Switch(checked = serviceEnabled, onCheckedChange = null)
        }
        Spacer(Modifier.height(4.dp))
        Text(
            text = stringResource(
                if (serviceEnabled) R.string.notifications_background_hint
                else R.string.notifications_background_disabled_hint,
            ),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(12.dp))
        SecondaryButton(
            text = stringResource(R.string.notifications_test_send),
            onClick = onSendTest,
            enabled = notificationsAllowed,
        )
        if (testNotificationResult != null) {
            Spacer(Modifier.height(6.dp))
            val success = testNotificationResult == true
            Text(
                text = stringResource(
                    if (success) R.string.notifications_test_sent
                    else R.string.notifications_test_failed,
                ),
                style = MaterialTheme.typography.bodySmall,
                color = if (success) {
                    WhisperTheme.statusColors.ok
                } else {
                    WhisperTheme.statusColors.error
                },
            )
        }
    }
}

@Composable
private fun InstructionsCard(
    guide: BackgroundRestrictionGuide,
    onOpenAppSettings: () -> Unit,
    onOpenBatterySettings: () -> Unit,
    onOpenAutostart: () -> Unit,
) {
    val guideText = stringResource(
        when (guide) {
            BackgroundRestrictionGuide.MIUI -> R.string.notifications_instructions_miui
            BackgroundRestrictionGuide.HARMONY -> R.string.notifications_instructions_harmony
            BackgroundRestrictionGuide.LENOVO -> R.string.notifications_instructions_lenovo
            BackgroundRestrictionGuide.GENERIC -> R.string.notifications_instructions_generic
        },
    )
    WhisperCard {
        Text(
            text = stringResource(R.string.notifications_instructions_title),
            style = MaterialTheme.typography.titleLarge,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = guideText,
            style = MaterialTheme.typography.bodyMedium,
        )
        if (guide != BackgroundRestrictionGuide.GENERIC) {
            Spacer(Modifier.height(8.dp))
            Text(
                text = stringResource(R.string.notifications_instructions_generic),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = stringResource(R.string.notifications_instructions_boot),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(12.dp))
        SecondaryButton(
            text = stringResource(R.string.notifications_open_app_settings),
            onClick = onOpenAppSettings,
        )
        Spacer(Modifier.height(8.dp))
        SecondaryButton(
            text = stringResource(R.string.notifications_open_battery_settings),
            onClick = onOpenBatterySettings,
        )
        if (guide == BackgroundRestrictionGuide.MIUI || guide == BackgroundRestrictionGuide.HARMONY) {
            Spacer(Modifier.height(8.dp))
            SecondaryButton(
                text = stringResource(R.string.notifications_open_autostart_settings),
                onClick = onOpenAutostart,
            )
        }
    }
}

@Composable
private fun PrimaryButton(text: String, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        shape = RoundedCornerShape(24.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = MaterialTheme.colorScheme.primary,
            contentColor = MaterialTheme.colorScheme.onPrimary,
        ),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp),
    ) {
        Text(text, style = MaterialTheme.typography.labelLarge)
    }
}

@Composable
private fun SecondaryButton(text: String, onClick: () -> Unit, enabled: Boolean = true) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(24.dp),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp),
    ) {
        Text(text, style = MaterialTheme.typography.labelLarge)
    }
}

private fun openDndAccessSettings(context: Context) {
    val intent = Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)
    if (!runCatching { context.startActivity(intent) }.isSuccess) openAppDetails(context)
}

private fun openAppNotificationSettings(context: Context) {
    val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
    if (!runCatching { context.startActivity(intent) }.isSuccess) openAppDetails(context)
}

private fun openAppDetails(context: Context) {
    val intent = Intent(
        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
        Uri.fromParts("package", context.packageName, null),
    )
    runCatching { context.startActivity(intent) }
}

private fun openBatterySettings(context: Context) {
    val intent = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
    if (!runCatching { context.startActivity(intent) }.isSuccess) openAppDetails(context)
}

private fun openAutostartSettings(context: Context, guide: BackgroundRestrictionGuide): Boolean {
    val component = when (guide) {
        BackgroundRestrictionGuide.MIUI -> ComponentName(
            "com.miui.securitycenter",
            "com.miui.permcenter.autostart.AutoStartManagementActivity",
        )
        BackgroundRestrictionGuide.HARMONY -> ComponentName(
            "com.huawei.systemmanager",
            "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity",
        )
        else -> return false
    }
    return runCatching { context.startActivity(Intent().setComponent(component)) }.isSuccess
}
