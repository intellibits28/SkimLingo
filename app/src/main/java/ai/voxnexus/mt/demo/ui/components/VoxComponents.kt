package ai.voxnexus.mt.demo.ui.components

import ai.voxnexus.mt.demo.R
import ai.voxnexus.mt.demo.ui.theme.LocalVox
import ai.voxnexus.mt.demo.ui.theme.VoxDimens
import ai.voxnexus.mt.demo.ui.theme.VoxType
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.ripple
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Raised surface: moon-white card, small corners, a hairline border. */
@Composable
fun VoxCard(
    modifier: Modifier = Modifier,
    padding: Dp = VoxDimens.cardPadding,
    content: @Composable ColumnScope.() -> Unit,
) {
    val c = LocalVox.current
    val shape = RoundedCornerShape(VoxDimens.cardRadius)
    Column(
        modifier
            .clip(shape)
            .background(c.card)
            .border(VoxDimens.hairline, c.line, shape)
            .padding(padding),
        content = content,
    )
}

/** Square icon button (48 dp touch target); on the page it gets the card colour and a hairline. */
@Composable
fun VoxIconButton(
    icon: Painter,
    contentDescription: String,
    tag: String,
    modifier: Modifier = Modifier,
    background: Color = LocalVox.current.card,
    tint: Color = LocalVox.current.ink,
    iconSize: Dp = VoxDimens.icon,
    buttonSize: Dp = VoxDimens.touch,
    bordered: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val c = LocalVox.current
    val shape = RoundedCornerShape(VoxDimens.buttonRadius)
    Box(
        modifier
            .size(buttonSize)
            .clip(shape)
            .background(background)
            .then(if (bordered) Modifier.border(VoxDimens.hairline, c.line, shape) else Modifier)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .testTag(tag),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription, Modifier.size(iconSize), tint = if (enabled) tint else c.muted.copy(alpha = 0.5f))
    }
}

@Composable
fun VoxIconButton(
    icon: ImageVector,
    contentDescription: String,
    tag: String,
    modifier: Modifier = Modifier,
    background: Color = LocalVox.current.card,
    tint: Color = LocalVox.current.ink,
    iconSize: Dp = VoxDimens.icon,
    buttonSize: Dp = VoxDimens.touch,
    bordered: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit,
) = VoxIconButton(rememberVectorPainter(icon), contentDescription, tag, modifier, background, tint, iconSize, buttonSize, bordered, enabled, onClick)

/** Secondary action: outlined, malachite text. */
@Composable
fun VoxSecondaryButton(
    text: String,
    tag: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val c = LocalVox.current
    val shape = RoundedCornerShape(VoxDimens.buttonRadius)
    Box(
        modifier
            .heightIn(min = VoxDimens.touch)
            .clip(shape)
            .border(VoxDimens.hairline, if (enabled) c.primaryText else c.line, shape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp)
            .testTag(tag),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, style = VoxType.button, color = if (enabled) c.primaryText else c.muted)
    }
}

/** Full-width primary action: malachite fill, serif label; lighter while pressed. */
@Composable
fun VoxPrimaryButton(
    text: String,
    tag: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val c = LocalVox.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val fill = when {
        !enabled -> c.stone
        pressed -> c.primary.copy(alpha = 0.85f)
        else -> c.primary
    }
    Box(
        modifier
            .fillMaxWidth()
            .heightIn(min = VoxDimens.primaryButton)
            .clip(RoundedCornerShape(VoxDimens.buttonRadius))
            .background(fill)
            .clickable(interaction, indication = ripple(color = c.onPrimary), enabled = enabled, role = Role.Button, onClick = onClick)
            .testTag(tag),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, style = VoxType.button, color = if (enabled) c.onPrimary else c.muted)
    }
}

/** Upper-case label above a value, as in the FROM / TO columns. */
@Composable
fun VoxLabel(text: String, modifier: Modifier = Modifier, color: Color = LocalVox.current.muted) {
    Text(text.uppercase(), modifier, style = VoxType.label, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

/** The logo: two pages, wen and A, with an arrow from one to the other (tools/brand/make_brand.py). */
@Composable
fun VoxMark(size: Dp, modifier: Modifier = Modifier) {
    Image(
        painterResource(R.drawable.ic_mark),
        contentDescription = null,
        modifier = modifier.size(size),
    )
}

/** 64 dp header of a sub page: back button, centred serif title, balancing spacer. */
@Composable
fun VoxPageHeader(title: String, backDescription: String, onBack: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .height(VoxDimens.topBar),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        VoxIconButton(Icons.AutoMirrored.Outlined.ArrowBack, backDescription, "vnmt.back", bordered = true, onClick = onBack)
        Text(
            title,
            Modifier
                .weight(1f)
                .padding(horizontal = 8.dp),
            style = VoxType.header.copy(lineHeight = 24.sp),
            color = LocalVox.current.ink,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.size(VoxDimens.touch))
    }
}

/** Hairline divider. */
@Composable
fun VoxDivider(modifier: Modifier = Modifier) {
    Box(
        modifier
            .fillMaxWidth()
            .height(VoxDimens.hairline)
            .background(LocalVox.current.line),
    )
}
