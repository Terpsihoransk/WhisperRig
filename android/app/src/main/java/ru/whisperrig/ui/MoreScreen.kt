package ru.whisperrig.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import ru.whisperrig.R

@Composable
fun MoreScreen(
    onOpenYouTrack: () -> Unit,
    onOpenOpenCode: () -> Unit,
    onOpenDispatcher: () -> Unit,
    onOpenAgents: () -> Unit,
    onOpenJarvis: () -> Unit,
    onOpenDocker: () -> Unit,
    onOpenNotifications: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        SectionTopBar(title = stringResource(R.string.more_title))
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SectionCard(contentPadding = androidx.compose.foundation.layout.PaddingValues(vertical = 4.dp)) {
                Column {
                    MoreRow(
                        title = stringResource(R.string.nav_youtrack),
                        subtitle = stringResource(R.string.more_youtrack_subtitle),
                        onClick = onOpenYouTrack,
                    )
                    MoreRow(
                        title = stringResource(R.string.nav_opencode),
                        subtitle = stringResource(R.string.more_opencode_subtitle),
                        onClick = onOpenOpenCode,
                    )
                    MoreRow(
                        title = stringResource(R.string.nav_dispatcher),
                        subtitle = stringResource(R.string.more_dispatcher_subtitle),
                        onClick = onOpenDispatcher,
                    )
                    MoreRow(
                        title = stringResource(R.string.nav_agents),
                        subtitle = stringResource(R.string.more_agents_subtitle),
                        onClick = onOpenAgents,
                    )
                    MoreRow(
                        title = stringResource(R.string.nav_jarvis),
                        subtitle = stringResource(R.string.more_jarvis_subtitle),
                        onClick = onOpenJarvis,
                    )
                    MoreRow(
                        title = stringResource(R.string.nav_docker),
                        subtitle = stringResource(R.string.more_docker_subtitle),
                        onClick = onOpenDocker,
                    )
                    MoreRow(
                        title = stringResource(R.string.nav_notifications),
                        subtitle = stringResource(R.string.more_notifications_subtitle),
                        onClick = onOpenNotifications,
                    )
                    MoreRow(
                        title = stringResource(R.string.nav_settings),
                        subtitle = stringResource(R.string.more_settings_subtitle),
                        onClick = onOpenSettings,
                    )
                }
            }
        }
    }
}

@Composable
private fun MoreRow(title: String, subtitle: String, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = MaterialTheme.typography.titleMedium)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Icon(
            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
