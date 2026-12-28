package ai.voxnexus.mt.demo.ui.screens

import ai.voxnexus.mt.demo.R
import ai.voxnexus.mt.demo.cloud.AppMode
import ai.voxnexus.mt.demo.cloud.CloudPause
import ai.voxnexus.mt.demo.cloud.CloudPauseReason
import ai.voxnexus.mt.demo.engine.ModelState
import ai.voxnexus.mt.demo.ui.Languages
import ai.voxnexus.mt.demo.ui.Links
import ai.voxnexus.mt.demo.ui.Messages
import ai.voxnexus.mt.demo.ui.Stats
import ai.voxnexus.mt.demo.ui.StatsStrings
import ai.voxnexus.mt.demo.ui.UiState
import ai.voxnexus.mt.demo.ui.components.ModeSwitcher
import ai.voxnexus.mt.demo.ui.components.VoxCard
import ai.voxnexus.mt.demo.ui.components.VoxCompactButton
import ai.voxnexus.mt.demo.ui.components.VoxDivider
import ai.voxnexus.mt.demo.ui.components.VoxIconButton
import ai.voxnexus.mt.demo.ui.components.VoxLabel
import ai.voxnexus.mt.demo.ui.components.VoxLinkText
import ai.voxnexus.mt.demo.ui.components.VoxSecondaryButton
import ai.voxnexus.mt.demo.ui.theme.LocalVox
import ai.voxnexus.mt.demo.ui.theme.VoxDimens
import ai.voxnexus.mt.demo.ui.theme.VoxType
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material3.Icon
import androidx.compose.material3.AlertDialog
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Height below which the page scrolls instead of sharing the height between the cards (landscape, keyboard). */
private val SCROLLING_BELOW = 560.dp

/** Height from which the title and subtitle are shown. */
private val HEADING_FROM = 680.dp

/** Width below which the main top bar tightens spacing and typography so the full wordmark fits in portrait. */
private val COMPACT_TOP_BAR_BELOW = 440.dp

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HomeScreen(
    ui: UiState,
    model: ModelState,
    dark: Boolean,
    onInput: (String) -> Unit,
    onClear: () -> Unit,
    onPaste: () -> Unit,
    onCopy: () -> Unit,
    onSwap: () -> Unit,
    onPickSource: () -> Unit,
    onPickTarget: () -> Unit,
    onTranslate: () -> Unit,
    onToggleTheme: () -> Unit,
    onAbout: () -> Unit,
    onImport: () -> Unit,
    onRetry: () -> Unit,
    onOpenEpub: () -> Unit = {},
    mode: AppMode = AppMode.LOCAL,
    onModeChange: (AppMode) -> Unit = {},
    onOpenCloudSettings: () -> Unit = {},
    onCloudRetry: () -> Unit = {},
    onCloudDiscard: () -> Unit = {},
) {
    val c = LocalVox.current
    val localReady = model is ModelState.Ready
    // Cloud Home without local model: explicit opt-in consent.
    var cloudConsentGiven by remember { mutableStateOf(false) }
    var showCloudConsent by remember { mutableStateOf(false) }
    LaunchedEffect(mode) {
        if (mode != AppMode.CLOUD) cloudConsentGiven = false
    }
    val canInteract = localReady || mode == AppMode.CLOUD
    val ready = localReady || (mode == AppMode.CLOUD && cloudConsentGiven)
    val translateAction: () -> Unit = {
        if (mode == AppMode.CLOUD && !localReady && !cloudConsentGiven) {
            showCloudConsent = true
        } else {
            onTranslate()
        }
    }
    if (showCloudConsent) {
        AlertDialog(
            onDismissRequest = { showCloudConsent = false },
            title = { Text("No local model available") },
            text = { Text("Use your configured Cloud provider for this translation? Text will be sent to that provider.") },
            confirmButton = {
                TextButton(onClick = {
                    cloudConsentGiven = true
                    showCloudConsent = false
                    onTranslate()
                }) { Text("Use Cloud") }
            },
            dismissButton = {
                TextButton(onClick = { showCloudConsent = false }) {
                    Text("Cancel")
                }
            },
        )
    }
    val imeVisible = WindowInsets.isImeVisible
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val scrolling = maxHeight < SCROLLING_BELOW
        val heading = !imeVisible && maxHeight >= HEADING_FROM
        val compactTopBar = maxWidth < COMPACT_TOP_BAR_BELOW
        Column(
            Modifier
                .fillMaxSize()
                .then(if (scrolling) Modifier.verticalScroll(rememberScrollState()) else Modifier)
                .padding(
                    horizontal = if (compactTopBar) 16.dp else VoxDimens.pageHorizontal,
                    vertical = VoxDimens.pageVertical,
                ),
        ) {
            TopBar(dark, compactTopBar, onToggleTheme, onAbout, onOpenEpub)
            ModeSwitcher(mode, onModeChange, onOpenCloudSettings)
            if (mode == AppMode.CLOUD && ui.cloudPause != null) {
                Spacer(Modifier.height(8.dp))
                CloudPauseStrip(ui.cloudPause, onCloudRetry, onCloudDiscard)
            }
            if (heading) {
                Spacer(Modifier.height(4.dp))
                val isCloud = mode == AppMode.CLOUD
                Text(
                    text = stringResource(if (isCloud) R.string.home_title_cloud else R.string.home_title),
                    modifier = Modifier.testTag("vnmt.homeTitle"),
                    style = VoxType.title,
                    color = c.ink,
                )
                Text(
                    text = stringResource(if (isCloud) R.string.home_subtitle_cloud else R.string.home_subtitle),
                    modifier = Modifier.padding(bottom = 16.dp).testTag("vnmt.homeSubtitle"),
                    style = VoxType.subtitle,
                    color = c.muted,
                )
            } else {
                Spacer(Modifier.height(4.dp))
            }

            LanguageCard(
                ui.pair.source,
                ui.pair.target,
                enabled = canInteract && !ui.busy,
                swapEnabled = canInteract && !ui.busy && ui.pair.canSwap,
                onPickSource,
                onSwap,
                onPickTarget,
            )
            Spacer(Modifier.height(12.dp))
            InputCard(
                ui, canInteract, onInput, onClear, onPaste, translateAction,
                if (scrolling) Modifier.fillMaxWidth().height(184.dp) else Modifier.fillMaxWidth().weight(0.42f).heightIn(min = 136.dp),
            )
            Spacer(Modifier.height(12.dp))
            ResultCard(
                ui, model, mode, onCopy, onImport, onRetry,
                if (scrolling) Modifier.fillMaxWidth().height(232.dp) else Modifier.fillMaxWidth().weight(0.58f).heightIn(min = 152.dp),
            )
        }
    }
}

@Composable
private fun TopBar(
    dark: Boolean,
    compactTopBar: Boolean,
    onToggleTheme: () -> Unit,
    onAbout: () -> Unit,
    onOpenEpub: () -> Unit,
) {
    val c = LocalVox.current
    Row(
        Modifier
            .fillMaxWidth()
            .height(VoxDimens.topBar),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (compactTopBar) 4.dp else 8.dp),
    ) {
        Row(Modifier.weight(1f).testTag("vnmt.logo"), verticalAlignment = Alignment.CenterVertically) {
            Image(
                painterResource(R.drawable.skimlingo_icon),
                null,
                Modifier.size(if (compactTopBar) 24.dp else VoxDimens.mark),
            )
            Spacer(Modifier.width(if (compactTopBar) 4.dp else 8.dp))
            Text(
                text = stringResource(R.string.wordmark),
                modifier = Modifier
                    .weight(1f, fill = false)
                    .testTag("vnmt.wordmark"),
                style = if (compactTopBar) {
                    VoxType.wordmark.copy(fontSize = 17.sp, lineHeight = 22.sp, letterSpacing = 0.sp)
                } else {
                    VoxType.wordmark
                },
                color = c.ink,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
        }
        VoxCompactButton(
            text = stringResource(R.string.epub_nav),
            tag = "vnmt.epub",
            horizontalPadding = if (compactTopBar) 8.dp else 18.dp,
            textStyle = if (compactTopBar) {
                VoxType.button.copy(fontSize = 13.sp, lineHeight = 16.sp, letterSpacing = 0.sp)
            } else {
                VoxType.button
            },
            onClick = onOpenEpub,
        )
        VoxIconButton(
            painterResource(if (dark) R.drawable.ic_light_mode else R.drawable.ic_dark_mode),
            stringResource(if (dark) R.string.theme_light else R.string.theme_dark),
            "vnmt.theme",
            iconSize = if (compactTopBar) 19.dp else VoxDimens.icon,
            buttonSize = if (compactTopBar) 40.dp else VoxDimens.touch,
            bordered = true,
            onClick = onToggleTheme,
        )
        VoxIconButton(
            Icons.Outlined.Info,
            stringResource(R.string.about),
            "vnmt.about",
            iconSize = if (compactTopBar) 19.dp else VoxDimens.icon,
            buttonSize = if (compactTopBar) 40.dp else VoxDimens.touch,
            bordered = true,
            onClick = onAbout,
        )
    }
}

@Composable
private fun LanguageCard(
    source: String,
    target: String,
    enabled: Boolean,
    swapEnabled: Boolean,
    onPickSource: () -> Unit,
    onSwap: () -> Unit,
    onPickTarget: () -> Unit,
) {
    val c = LocalVox.current
    val shape = RoundedCornerShape(VoxDimens.cardRadius)
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = VoxDimens.languageCard)
            .clip(shape)
            .background(c.card)
            .border(VoxDimens.hairline, c.line, shape)
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        LanguageColumn(stringResource(R.string.from), source, "vnmt.from", enabled, onPickSource)
        Spacer(Modifier.width(8.dp))
        VoxIconButton(
            painterResource(R.drawable.ic_swap_horiz),
            stringResource(R.string.swap),
            "vnmt.swap",
            background = c.stone,
            tint = c.primaryText,
            iconSize = 20.dp,
            enabled = swapEnabled,
            onClick = onSwap,
        )
        Spacer(Modifier.width(8.dp))
        LanguageColumn(stringResource(R.string.to), target, "vnmt.to", enabled, onPickTarget)
    }
}

@Composable
private fun RowScope.LanguageColumn(
    label: String,
    code: String,
    tag: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val c = LocalVox.current
    // top-aligned with a minimum height: a CJK name has a taller line (fallback font metrics) and would
    // otherwise shift its label against the other column's
    Column(
        Modifier
            .weight(1f)
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(VoxDimens.buttonRadius))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 4.dp)
            .testTag(tag),
    ) {
        VoxLabel(label)
        Spacer(Modifier.height(2.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                Languages.nativeName(code),
                Modifier.weight(1f, fill = false),
                style = VoxType.language,
                color = c.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.width(6.dp))
            Icon(Icons.Outlined.KeyboardArrowDown, null, Modifier.size(16.dp), tint = c.muted)
        }
    }
}

@Composable
private fun InputCard(
    ui: UiState,
    ready: Boolean,
    onInput: (String) -> Unit,
    onClear: () -> Unit,
    onPaste: () -> Unit,
    onTranslate: () -> Unit,
    modifier: Modifier,
) {
    val c = LocalVox.current
    val text = ui.input
    val source = ui.pair.source
    val label = stringResource(R.string.input_label)
    VoxCard(modifier, padding = 0.dp) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(start = VoxDimens.cardPadding, end = 6.dp, top = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            VoxLabel(stringResource(R.string.source_label, Languages.localName(source)), Modifier.weight(1f))
            VoxIconButton(painterResource(R.drawable.ic_content_paste), stringResource(R.string.paste), "vnmt.paste", tint = c.muted, iconSize = 18.dp, enabled = !ui.busy, onClick = onPaste)
            if (text.isNotEmpty()) {
                VoxIconButton(Icons.Outlined.Close, stringResource(R.string.clear), "vnmt.clear", tint = c.muted, iconSize = 18.dp, enabled = !ui.busy, onClick = onClear)
            }
        }
        Box(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = VoxDimens.cardPadding)
        ) {
                BasicTextField(
                    value = text,
                    onValueChange = onInput,
                    modifier = Modifier
                        .fillMaxSize()
                        .semantics { contentDescription = label }
                        .testTag("vnmt.input"),
                    textStyle = VoxType.input.copy(color = c.ink),
                    cursorBrush = SolidColor(c.primary),
                    decorationBox = { inner ->
                        if (text.isEmpty()) {
                            Text(stringResource(R.string.input_hint), style = VoxType.input, color = c.muted)
                        }
                        inner()
                    },
                )
        }
        Row(
            Modifier
                .fillMaxWidth()
                .padding(start = VoxDimens.cardPadding, end = 8.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                pluralStringResource(R.plurals.char_count, text.length, text.length),
                Modifier.weight(1f),
                style = VoxType.caption,
                color = c.muted,
            )
            VoxCompactButton(
                text = stringResource(if (ui.running) R.string.stop else R.string.translate),
                tag = "vnmt.translate",
                enabled = ready && (ui.running || text.isNotBlank()),
                onClick = onTranslate,
            )
        }
    }
}

@Composable
private fun ResultCard(
    ui: UiState,
    model: ModelState,
    mode: AppMode,
    onCopy: () -> Unit,
    onImport: () -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier,
) {
    val c = LocalVox.current
    val localModelUnavailable = mode != AppMode.CLOUD &&
        (model is ModelState.NoModel || model is ModelState.Failed)
    VoxCard(modifier, padding = 0.dp) {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp)
                .padding(start = VoxDimens.cardPadding, end = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val lang = ui.outputLanguage ?: ui.pair.target
            VoxLabel(stringResource(R.string.translation_label, Languages.localName(lang)), Modifier.weight(1f))
            StatusIndicator(ui, model, mode)
            if (!localModelUnavailable && ui.output.isNotEmpty() && !ui.running) {
                Spacer(Modifier.width(2.dp))
                VoxIconButton(painterResource(R.drawable.ic_content_copy), stringResource(R.string.copy), "vnmt.copy", tint = c.primaryText, iconSize = 18.dp, onClick = onCopy)
            } else {
                Spacer(Modifier.width(14.dp))
            }
        }
        VoxDivider(Modifier.padding(horizontal = VoxDimens.cardPadding))

        val scroll = rememberScrollState()
        LaunchedEffect(model, mode) {
            if (localModelUnavailable) scroll.scrollTo(0)
        }
        LaunchedEffect(ui.output) { scroll.scrollTo(scroll.maxValue) }
        Column(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(scroll)
                .padding(horizontal = VoxDimens.cardPadding, vertical = 12.dp),
        ) {
            when {
                mode != AppMode.CLOUD && model is ModelState.NoModel -> NoModel(onImport)
                mode != AppMode.CLOUD && model is ModelState.Failed -> ModelFailed(Messages.model(model.error).resolve(), onRetry, onImport)
                else -> {
                    if (ui.output.isNotEmpty()) {
                        SelectionContainer {
                            Text(ui.output, Modifier.testTag("vnmt.output"), style = VoxType.output, color = c.ink)
                        }
                    }
                    ui.error?.let { err ->
                        Text(
                            err.resolve(),
                            Modifier
                                .padding(top = if (ui.output.isNotEmpty()) 12.dp else 0.dp)
                                .semantics { liveRegion = LiveRegionMode.Polite }
                                .testTag("vnmt.error"),
                            style = VoxType.body,
                            color = c.error,
                        )
                    }
                    if (ui.output.isEmpty() && ui.error == null) EmptyState(mode)
                }
            }
        }
        if (!localModelUnavailable) {
            ui.result?.takeIf { !ui.running }?.let { r ->
                val strings = StatsStrings(
                    stopped = stringResource(R.string.stats_stopped),
                    truncated = stringResource(R.string.stats_truncated),
                    encode = stringResource(R.string.stats_encode),
                    firstToken = stringResource(R.string.stats_first_token),
                    speed = stringResource(R.string.stats_speed),
                    total = stringResource(R.string.stats_total),
                    separator = stringResource(R.string.stats_separator),
                )
                Text(
                    Stats.format(r, strings),
                    Modifier
                        .fillMaxWidth()
                        .padding(start = VoxDimens.cardPadding, end = VoxDimens.cardPadding, bottom = 12.dp)
                        .testTag("vnmt.stats"),
                    style = VoxType.caption,
                    color = c.muted,
                )
            }
        }
    }
}

@Composable
private fun StatusIndicator(ui: UiState, model: ModelState, mode: AppMode) {
    val c = LocalVox.current
    val (text, ready) = when {
        mode == AppMode.CLOUD && ui.running -> stringResource(R.string.status_translating) to false
        mode == AppMode.CLOUD -> stringResource(R.string.status_cloud) to true
        model is ModelState.Preparing -> stringResource(R.string.status_preparing, (model.progress * 100).toInt()) to false
        model is ModelState.Importing -> stringResource(R.string.status_importing, (model.progress * 100).toInt()) to false
        model is ModelState.Loading -> stringResource(R.string.status_loading) to false
        model is ModelState.NoModel -> stringResource(R.string.status_no_model) to false
        model is ModelState.Failed -> stringResource(R.string.status_error) to false
        ui.running -> stringResource(R.string.status_translating) to false
        else -> stringResource(R.string.status_ready) to true
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }
            .testTag("vnmt.status"),
    ) {
        Box(
            Modifier
                .size(6.dp)
                .clip(CircleShape)
                .background(if (ready) c.readyDot else c.accent),
        )
        Spacer(Modifier.width(6.dp))
        Text(text, style = VoxType.caption, color = if (ready) c.ready else c.primaryText)
    }
}

@Composable
private fun ColumnScope.EmptyState(mode: AppMode) {
    val c = LocalVox.current
    Column(
        Modifier
            .fillMaxWidth()
            .padding(top = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Image(painterResource(R.drawable.skimlingo_icon), null, Modifier.size(56.dp))
        Spacer(Modifier.height(16.dp))
        Text(stringResource(R.string.empty_title), style = VoxType.emptyTitle, color = c.ink, textAlign = TextAlign.Center)
        Text(
            text = stringResource(if (mode == AppMode.CLOUD) R.string.empty_subtitle_cloud else R.string.empty_subtitle),
            modifier = Modifier.testTag("vnmt.emptySubtitle"),
            style = VoxType.subtitle,
            color = c.muted,
            textAlign = TextAlign.Center,
        )
    }
}

private const val HUGGING_FACE = "Hugging Face"

@Composable
private fun NoModel(onImport: () -> Unit) {
    val c = LocalVox.current
    // no logo here: the top bar shows it, and the import button must stay visible on short screens
    Column(
        Modifier
            .fillMaxWidth()
            .padding(top = 4.dp)
            .testTag("vnmt.noModelCard"),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(stringResource(R.string.no_model_title), style = VoxType.emptyTitle, color = c.ink, textAlign = TextAlign.Center)
        // short enough that the title, the hint and the button fit in the card on common phones
        VoxLinkText(
            stringResource(R.string.no_model_hint, HUGGING_FACE),
            HUGGING_FACE,
            style = VoxType.subtitle,
            color = c.muted,
            modifier = Modifier.testTag("vnmt.modelLink"),
            textAlign = TextAlign.Center,
            url = Links.MODEL_URL,
        )
        VoxLinkText(
            stringResource(R.string.model_download_reference, Links.MODEL_URL),
            Links.MODEL_URL,
            style = VoxType.caption,
            color = c.muted,
            modifier = Modifier.padding(top = 8.dp).testTag("vnmt.modelUrl"),
            textAlign = TextAlign.Center,
            url = Links.MODEL_URL,
        )
        Spacer(Modifier.height(12.dp))
        VoxSecondaryButton(stringResource(R.string.import_model), "vnmt.import", onClick = onImport)
    }
}

@Composable
private fun ModelFailed(message: String, onRetry: () -> Unit, onImport: () -> Unit) {
    val c = LocalVox.current
    Column(Modifier.fillMaxWidth()) {
        Text(
            message,
            Modifier
                .semantics { liveRegion = LiveRegionMode.Polite }
                .testTag("vnmt.error"),
            style = VoxType.body,
            color = c.error,
        )
        VoxLinkText(
            stringResource(R.string.model_download_reference, Links.MODEL_URL),
            Links.MODEL_URL,
            style = VoxType.caption,
            color = c.muted,
            modifier = Modifier.padding(top = 8.dp).testTag("vnmt.modelUrl"),
            url = Links.MODEL_URL,
        )
        Spacer(Modifier.height(16.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            VoxSecondaryButton(stringResource(R.string.retry), "vnmt.retry", onClick = onRetry)
            VoxSecondaryButton(stringResource(R.string.import_model), "vnmt.import", onClick = onImport)
        }
    }
}

/** WP-07 compact English pause/retry strip; theme colors, light+dark. */
@Composable
private fun CloudPauseStrip(
    pause: CloudPause,
    onRetry: () -> Unit,
    onDiscard: () -> Unit,
) {
    val c = LocalVox.current
    val shape = RoundedCornerShape(VoxDimens.cardRadius)
    Column(
        Modifier.fillMaxWidth().clip(shape).background(c.card)
            .border(VoxDimens.hairline, c.line, shape).padding(12.dp),
    ) {
        Text(
            when (pause.reason) {
                CloudPauseReason.CONSENT_INVALID ->
                    "Cloud paused: consent is not valid for this " +
                        "provider, model, and endpoint. Open Cloud " +
                        "settings to review."
                CloudPauseReason.OUTCOME_UNKNOWN ->
                    "Cloud paused: the provider outcome is unknown " +
                        "and may already have been charged. Retries " +
                        "are paced and never automatic."
                CloudPauseReason.BASELINE_MISSING ->
                    "Cloud paused: translation baseline is missing."
                CloudPauseReason.PARTIAL ->
                    "Cloud paused: partial provider response."
                CloudPauseReason.NOT_DISPATCHED ->
                    "Cloud paused. Wait a few seconds, then tap " +
                        "Retry to try again."
            },
            style = VoxType.subtitle, color = c.ink,
        )
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            VoxCompactButton("Retry", "vnmt.cloudRetry",
                onClick = onRetry)
            VoxCompactButton("Discard", "vnmt.cloudDiscard",
                onClick = onDiscard)
        }
    }
}
