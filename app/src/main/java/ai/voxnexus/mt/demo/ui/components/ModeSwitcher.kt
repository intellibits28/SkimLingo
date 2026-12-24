package ai.voxnexus.mt.demo.ui.components

import ai.voxnexus.mt.demo.R
import ai.voxnexus.mt.demo.cloud.AppMode
import ai.voxnexus.mt.demo.ui.theme.LocalVox
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/**
 * WP-08 segmented Local/Cloud switcher (P-12, G-10): persistent
 * Cloud icon + text label as the non-color signal; selection is
 * explicit user action only.
 */
@Composable
fun ModeSwitcher(
    mode: AppMode,
    onModeChange: (AppMode) -> Unit,
    onOpenCloudSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = LocalVox.current
    Row(
        modifier.testTag("vnmt.modeSwitcher"),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ModeSegment(
            label = stringResource(R.string.mode_local),
            selected = mode == AppMode.LOCAL,
            onClick = { onModeChange(AppMode.LOCAL) },
        )
        ModeSegment(
            label = stringResource(R.string.mode_cloud),
            selected = mode == AppMode.CLOUD,
            onClick = { onModeChange(AppMode.CLOUD) },
            showCloudIcon = true,
        )
        if (mode == AppMode.CLOUD) {
            Text(
                text = stringResource(R.string.cloud_settings),
                color = c.primaryText,
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .clickable(role = Role.Button) { onOpenCloudSettings() }
                    .padding(horizontal = 8.dp, vertical = 6.dp)
                    .testTag("vnmt.cloudSettings"),
            )
        }
    }
}

@Composable
private fun ModeSegment(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    showCloudIcon: Boolean = false,
) {
    val c = LocalVox.current
    Row(
        Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(if (selected) c.soft else c.card)
            .border(1.dp, if (selected) c.primary else c.line, RoundedCornerShape(6.dp))
            .clickable(role = Role.Tab) { onClick() }
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .semantics { contentDescription = label },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (showCloudIcon) {
            Icon(
                CloudGlyph,
                contentDescription = null,
                tint = c.primaryText,
                modifier = Modifier.size(18.dp),
            )
        }
        Text(label, color = if (selected) c.primaryText else c.muted)
    }
}

/** F4: explicit not-yet-available banner; never Local fallback. */
@Composable
fun CloudNotYetAvailable(modifier: Modifier = Modifier) {
    val c = LocalVox.current
    Row(
        modifier
            .clip(RoundedCornerShape(6.dp))
            .background(c.soft)
            .padding(horizontal = 12.dp, vertical = 10.dp)
            .testTag("vnmt.cloudUnavailable"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            CloudGlyph,
            contentDescription = null,
            tint = c.primaryText,
            modifier = Modifier.size(18.dp),
        )
        Text(
            stringResource(R.string.cloud_not_yet_available),
            color = c.ink,
        )
    }
}

/**
 * Cloud glyph as a local ImageVector: material-icons-core (the only
 * icon dependency) has no Cloud icon, and WP-08 adds no dependency.
 */
private val CloudGlyph: ImageVector = ImageVector.Builder(
    name = "CloudGlyph",
    defaultWidth = 24.dp,
    defaultHeight = 24.dp,
    viewportWidth = 24f,
    viewportHeight = 24f,
).apply {
    path(
        fill = SolidColor(Color.Black),
        pathFillType = PathFillType.NonZero,
    ) {
        moveTo(19.35f, 10.04f)
        curveTo(18.67f, 6.59f, 15.64f, 4f, 12f, 4f)
        curveTo(9.11f, 4f, 6.6f, 5.64f, 5.35f, 8.04f)
        curveTo(2.34f, 8.36f, 0f, 10.91f, 0f, 14f)
        curveTo(0f, 17.31f, 2.69f, 20f, 6f, 20f)
        horizontalLineTo(19f)
        curveTo(21.76f, 20f, 24f, 17.76f, 24f, 15f)
        curveTo(24f, 12.36f, 21.95f, 10.22f, 19.35f, 10.04f)
        close()
    }
}.build()
