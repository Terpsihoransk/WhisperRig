package ru.whisperrig.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ru.whisperrig.R
import ru.whisperrig.data.TileStatus
import ru.whisperrig.ui.theme.WhisperTheme

/** С этого масштаба шрифта однострочные заголовки и нижняя навигация переходят на адаптивную раскладку. */
internal const val LARGE_FONT_SCALE = 1.3f

@Composable
internal fun isLargeFont(): Boolean = LocalDensity.current.fontScale >= LARGE_FONT_SCALE

@Composable
fun WhisperCard(
    modifier: Modifier = Modifier,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainer,
    contentColor: Color = MaterialTheme.colorScheme.onSurface,
    contentPadding: PaddingValues = PaddingValues(16.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(containerColor = containerColor, contentColor = contentColor),
    ) {
        Column(modifier = Modifier.padding(contentPadding), content = content)
    }
}

@Composable
fun statusLabel(status: TileStatus): String = stringResource(
    when (status) {
        TileStatus.OK -> R.string.status_ok
        TileStatus.WARNING -> R.string.status_warning
        TileStatus.ERROR -> R.string.status_error
        TileStatus.UNKNOWN -> R.string.status_unknown
    },
)

@Composable
fun statusContainerColor(status: TileStatus): Color {
    val colors = WhisperTheme.statusColors
    return when (status) {
        TileStatus.OK -> colors.okContainer
        TileStatus.WARNING -> colors.warnContainer
        TileStatus.ERROR -> colors.errorContainer
        TileStatus.UNKNOWN -> colors.offContainer
    }
}

@Composable
fun statusContentColor(status: TileStatus): Color {
    val colors = WhisperTheme.statusColors
    return when (status) {
        TileStatus.OK -> colors.ok
        TileStatus.WARNING -> colors.warn
        TileStatus.ERROR -> colors.error
        TileStatus.UNKNOWN -> colors.off
    }
}

@Composable
fun StatusBadge(status: TileStatus, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        color = statusContainerColor(status),
        contentColor = statusContentColor(status),
        shape = RoundedCornerShape(4.dp),
    ) {
        Text(
            text = statusLabel(status),
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
        )
    }
}

@Composable
fun StatusLamp(status: TileStatus, modifier: Modifier = Modifier, decorative: Boolean = false) {
    val label = statusLabel(status)
    Box(
        modifier = modifier
            .size(10.dp)
            .clip(CircleShape)
            .background(statusContentColor(status))
            .then(
                if (decorative) {
                    Modifier.clearAndSetSemantics {}
                } else {
                    Modifier.semantics { contentDescription = label }
                },
            ),
    )
}

@Composable
fun ConnectionBadge(connection: ConnectionState, modifier: Modifier = Modifier) {
    val (labelRes, color) = when (connection) {
        ConnectionState.Online -> R.string.connection_online to WhisperTheme.statusColors.ok
        ConnectionState.Connecting -> R.string.connection_connecting to WhisperTheme.statusColors.off
        ConnectionState.Reconnecting -> R.string.connection_reconnecting to WhisperTheme.statusColors.warn
    }
    Row(
        modifier = modifier,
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
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
fun errorMessage(error: DashboardError): String = when (error) {
    DashboardError.Network -> stringResource(R.string.dashboard_error_network)
    is DashboardError.Server -> error.message
}
