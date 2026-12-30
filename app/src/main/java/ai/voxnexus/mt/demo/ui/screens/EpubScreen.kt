package ai.voxnexus.mt.demo.ui.screens

import ai.voxnexus.mt.demo.R
import ai.voxnexus.mt.demo.book.BookFormat
import ai.voxnexus.mt.demo.cloud.AppMode
import ai.voxnexus.mt.demo.cloud.CloudSkillCatalog
import ai.voxnexus.mt.demo.cloud.CloudSkillSpec
import ai.voxnexus.mt.demo.document.BookImportReport
import ai.voxnexus.mt.demo.document.EpubOutputMode
import ai.voxnexus.mt.demo.document.PreservedBlockKind
import ai.voxnexus.mt.demo.engine.ModelState
import ai.voxnexus.mt.demo.qa.FormattingStatus
import ai.voxnexus.mt.demo.qa.PreExportSummary
import ai.voxnexus.mt.demo.ui.BatteryAdvisoryKind
import ai.voxnexus.mt.demo.ui.EpubBatteryAdvisory
import ai.voxnexus.mt.demo.ui.EpubPhase
import ai.voxnexus.mt.demo.ui.EpubUiState
import ai.voxnexus.mt.demo.ui.LanguagePair
import ai.voxnexus.mt.demo.ui.Languages
import ai.voxnexus.mt.demo.ui.Links
import ai.voxnexus.mt.demo.ui.Messages
import ai.voxnexus.mt.demo.ui.components.ModeSwitcher
import ai.voxnexus.mt.demo.ui.components.VoxCard
import ai.voxnexus.mt.demo.ui.components.VoxCompactButton
import ai.voxnexus.mt.demo.ui.components.VoxDivider
import ai.voxnexus.mt.demo.ui.components.VoxIconButton
import ai.voxnexus.mt.demo.ui.components.VoxLabel
import ai.voxnexus.mt.demo.ui.components.VoxLinkText
import ai.voxnexus.mt.demo.ui.components.VoxPageHeader
import ai.voxnexus.mt.demo.ui.components.VoxPrimaryButton
import ai.voxnexus.mt.demo.ui.components.VoxSecondaryButton
import ai.voxnexus.mt.demo.ui.theme.LocalVox
import ai.voxnexus.mt.demo.ui.theme.VoxDimens
import ai.voxnexus.mt.demo.ui.theme.VoxType
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@Composable
fun EpubScreen(
    epub: EpubUiState,
    pair: LanguagePair,
    model: ModelState,
    textBusy: Boolean,
    onBack: () -> Unit,
    onPickSource: () -> Unit,
    onPickTarget: () -> Unit,
    onSwap: () -> Unit,
    onOpenEpub: () -> Unit,
    onClearBook: () -> Unit,
    onCancelOperation: () -> Unit,
    onSelectMode: (EpubOutputMode) -> Unit,
    onToggleChapter: (String) -> Unit,
    onSelectAllChapters: (Boolean) -> Unit,
    onTranslateOrStop: () -> Unit,
    onPauseTranslation: () -> Unit = {},
    onResumeTranslation: () -> Unit = {},
    onOpenReview: () -> Unit = {},
    onOpenGlossary: () -> Unit = {},
    onExport: () -> Unit,
    onImportModel: () -> Unit,
    onRetryModel: () -> Unit,
    mode: AppMode = AppMode.LOCAL,
    onModeChange: (AppMode) -> Unit = {},
    onOpenCloudSettings: () -> Unit = {},
    onCloudRetry: () -> Unit = {},
    onCloudDiscard: () -> Unit = {},
    onSelectCloudSkill: (String?, Boolean) -> Unit = { _, _ -> },
    onImportCloudSkill: () -> Unit = {},
    onDeleteCloudSkill: (String) -> Unit = {},
) {
    val c = LocalVox.current
    val ready = model is ModelState.Ready
    val pairLocked = (!ready && mode != AppMode.CLOUD) || epub.busy || textBusy
    var showSkillPicker by remember { mutableStateOf(false) }
    var pendingConfirmSkill by remember { mutableStateOf<CloudSkillSpec?>(null) }
    var pendingDeleteSkill by remember { mutableStateOf<CloudSkillSpec?>(null) }

    LaunchedEffect(mode, pair.target, epub.busy) {
        if (mode != AppMode.CLOUD || epub.busy) {
            showSkillPicker = false
            pendingConfirmSkill = null
            pendingDeleteSkill = null
        } else {
            if (pendingConfirmSkill?.targetOnly != null && pendingConfirmSkill?.targetOnly != pair.target) {
                pendingConfirmSkill = null
            }
            if (pendingDeleteSkill?.targetOnly != null && pendingDeleteSkill?.targetOnly != pair.target) {
                pendingDeleteSkill = null
            }
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = VoxDimens.pageHorizontal, vertical = VoxDimens.pageVertical),
    ) {
        VoxPageHeader(
            title = stringResource(R.string.epub_title),
            backDescription = stringResource(R.string.back),
            onBack = onBack,
        )
        Spacer(Modifier.height(8.dp))
        ModeSwitcher(mode, onModeChange, onOpenCloudSettings)
        Spacer(Modifier.height(8.dp))

        EpubLanguageCard(
            source = pair.source,
            target = pair.target,
            enabled = !pairLocked,
            swapEnabled = !pairLocked && pair.canSwap,
            onPickSource = onPickSource,
            onSwap = onSwap,
            onPickTarget = onPickTarget,
        )

        Spacer(Modifier.height(10.dp))
        EpubGlossaryBar(
            count = epub.glossaryEntries.size,
            enabled = !epub.busy && !textBusy,
            onOpenGlossary = onOpenGlossary,
        )

        if (mode == AppMode.CLOUD) {
            Spacer(Modifier.height(10.dp))
            EpubCloudSkillBar(
                selectedSkillId = epub.selectedCloudSkillId,
                userSkills = epub.userCloudSkills,
                targetLanguage = pair.target,
                enabled = !epub.busy && !textBusy,
                statusText = epub.cloudSkillStatus?.resolve(),
                onOpenPicker = { showSkillPicker = true },
            )
        }

        if (!ready) {
            Spacer(Modifier.height(12.dp))
            EpubModelCard(model = model, onImportModel = onImportModel, onRetryModel = onRetryModel)
        }

        Spacer(Modifier.height(12.dp))
        EpubBookCard(
            epub = epub,
            onOpenEpub = onOpenEpub,
            onClearBook = onClearBook,
            onCancelOperation = onCancelOperation,
        )

        if (epub.hasBook) {
            if (epub.importReport.totalPreservedCount > 0) {
                Spacer(Modifier.height(12.dp))
                EpubImportNotesCard(report = epub.importReport)
            }

            Spacer(Modifier.height(12.dp))
            EpubModeCard(
                mode = epub.outputMode,
                bookFormat = epub.bookFormat,
                targetLang = pair.target,
                suggestedFileName = epub.suggestedExportFileName,
                enabled = !epub.busy,
                onSelectMode = onSelectMode,
            )

            epub.cloudPause?.let { pause ->
                Spacer(Modifier.height(12.dp))
                VoxCard(Modifier.fillMaxWidth()) {
                    Text(
                        text = stringResource(
                            when (pause.reason) {
                                "OUTCOME_UNKNOWN" ->
                                    R.string.cloud_pause_outcome_unknown
                                "PARTIAL" -> R.string.cloud_pause_partial
                                "CONSENT_INVALID" ->
                                    R.string.cloud_pause_consent
                                "BASELINE_MISSING" ->
                                    R.string.cloud_pause_baseline_missing
                                else -> R.string.cloud_pause_not_dispatched
                            },
                        ),
                        color = c.error,
                    )
                    // Cloud Reliability: English copy until
                    // values-my is scoped; theme colors keep this
                    // readable in light and dark. Retry is always
                    // user-triggered and paced; nothing retries
                    // automatically, and an unknown outcome may
                    // already have been processed by the provider.
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "Cloud paused. Wait a few seconds, " +
                            "then tap Retry to try again. Retries " +
                            "are paced and never automatic.",
                        color = c.muted,
                    )
                    Spacer(Modifier.height(8.dp))
                    VoxSecondaryButton(
                        text = stringResource(R.string.cloud_pause_retry),
                        tag = "vnmt.epub.cloudRetry",
                        modifier = Modifier.fillMaxWidth(),
                        enabled = true,
                        onClick = onCloudRetry,
                    )
                    Spacer(Modifier.height(8.dp))
                    VoxSecondaryButton(
                        text = stringResource(R.string.cloud_pause_discard),
                        tag = "vnmt.epub.cloudDiscard",
                        modifier = Modifier.fillMaxWidth(),
                        enabled = true,
                        onClick = onCloudDiscard,
                    )
                }
            }

            Spacer(Modifier.height(12.dp))
            EpubActionsCard(
                epub = epub,
                modelReady = ready || mode == AppMode.CLOUD,
                textBusy = textBusy,
                onTranslateOrStop = onTranslateOrStop,
                onPauseTranslation = onPauseTranslation,
                onResumeTranslation = onResumeTranslation,
                onOpenReview = onOpenReview,
                onExport = onExport,
            )

            Spacer(Modifier.height(12.dp))
            EpubChaptersCard(
                epub = epub,
                enabled = !epub.busy,
                onToggleChapter = onToggleChapter,
                onSelectAllChapters = onSelectAllChapters,
            )
        }

        epub.error?.let { err ->
            Spacer(Modifier.height(12.dp))
            VoxCard(Modifier.fillMaxWidth()) {
                Text(
                    text = err.resolve(),
                    modifier = Modifier
                        .semantics { liveRegion = LiveRegionMode.Polite }
                        .testTag("vnmt.epub.error"),
                    style = VoxType.body,
                    color = c.error,
                )
            }
        }
        Spacer(Modifier.height(16.dp))
    }

    if (showSkillPicker && mode == AppMode.CLOUD) {
        val visibleSkills = CloudSkillCatalog.ALL.filter {
            it.targetOnly == null || it.targetOnly == pair.target
        }
        val visibleUserSkills = epub.userCloudSkills.filter {
            it.targetOnly == null || it.targetOnly == pair.target
        }
        AlertDialog(
            onDismissRequest = { showSkillPicker = false },
            modifier = Modifier.testTag("vnmt.epub.cloudSkillDialog"),
            title = {
                Text(
                    stringResource(R.string.cloud_skill_picker_title),
                    style = VoxType.header,
                    color = c.ink,
                )
            },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        stringResource(R.string.cloud_skill_picker_hint),
                        style = VoxType.caption,
                        color = c.muted,
                    )
                    Spacer(Modifier.height(4.dp))
                    SkillPickerOptionRow(
                        label = stringResource(R.string.cloud_skill_none),
                        subtitle = null,
                        selected = epub.selectedCloudSkillId == null,
                        tag = "vnmt.epub.cloudSkillOption.none",
                        onClick = {
                            showSkillPicker = false
                            onSelectCloudSkill(null, false)
                        },
                    )
                    for (spec in visibleSkills) {
                        SkillPickerOptionRow(
                            label = spec.label,
                            subtitle = if (spec.requiresExplicitConfirmation) {
                                stringResource(R.string.cloud_skill_mtt_note)
                            } else {
                                null
                            },
                            selected = epub.selectedCloudSkillId == spec.id,
                            tag = "vnmt.epub.cloudSkillOption.${spec.id}",
                            onClick = {
                                showSkillPicker = false
                                if (spec.requiresExplicitConfirmation) {
                                    pendingConfirmSkill = spec
                                } else {
                                    onSelectCloudSkill(spec.id, false)
                                }
                            },
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    VoxDivider()
                    Spacer(Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        VoxLabel(
                            stringResource(R.string.cloud_skill_custom_section),
                            Modifier.weight(1f),
                        )
                        VoxCompactButton(
                            text = stringResource(R.string.cloud_skill_import),
                            tag = "vnmt.epub.cloudSkillImport",
                            enabled = !epub.busy && !textBusy,
                            onClick = {
                                showSkillPicker = false
                                onImportCloudSkill()
                            },
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                    if (visibleUserSkills.isEmpty()) {
                        Text(
                            text = stringResource(R.string.cloud_skill_custom_empty),
                            modifier = Modifier.testTag("vnmt.epub.cloudSkillCustomEmpty"),
                            style = VoxType.caption,
                            color = c.muted,
                        )
                    } else {
                        for (spec in visibleUserSkills) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                SkillPickerOptionRow(
                                    label = spec.label,
                                    subtitle = stringResource(
                                        R.string.cloud_skill_custom_note,
                                        spec.approxPromptTokens,
                                    ),
                                    selected = epub.selectedCloudSkillId == spec.id,
                                    tag = "vnmt.epub.cloudSkillOption.${spec.id}",
                                    modifier = Modifier.weight(1f),
                                    onClick = {
                                        showSkillPicker = false
                                        pendingConfirmSkill = spec
                                    },
                                )
                                VoxCompactButton(
                                    text = stringResource(R.string.cloud_skill_delete),
                                    tag = "vnmt.epub.cloudSkillDelete.${spec.id}",
                                    enabled = !epub.busy && !textBusy,
                                    onClick = {
                                        showSkillPicker = false
                                        pendingDeleteSkill = spec
                                    },
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = { showSkillPicker = false },
                    modifier = Modifier.testTag("vnmt.epub.cloudSkillClose"),
                ) {
                    Text(stringResource(R.string.cloud_skill_close), color = c.primaryText)
                }
            },
        )
    }

    val confirmSkill = pendingConfirmSkill
    if (confirmSkill != null && mode == AppMode.CLOUD) {
        val confirmTitle = if (confirmSkill.isUserImported) {
            stringResource(R.string.cloud_skill_custom_confirm_title, confirmSkill.label)
        } else {
            stringResource(R.string.cloud_skill_mtt_confirm_title)
        }
        val confirmBody = if (confirmSkill.isUserImported) {
            stringResource(R.string.cloud_skill_custom_confirm_body, confirmSkill.approxPromptTokens)
        } else {
            stringResource(R.string.cloud_skill_mtt_confirm_body)
        }
        AlertDialog(
            onDismissRequest = { pendingConfirmSkill = null },
            modifier = Modifier.testTag("vnmt.epub.cloudSkillConfirmDialog"),
            title = {
                Text(
                    confirmTitle,
                    style = VoxType.header,
                    color = c.ink,
                )
            },
            text = {
                Text(
                    confirmBody,
                    style = VoxType.body,
                    color = c.ink,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingConfirmSkill = null
                        onSelectCloudSkill(confirmSkill.id, true)
                    },
                    modifier = Modifier.testTag("vnmt.epub.cloudSkillConfirmEnable"),
                ) {
                    Text(
                        stringResource(R.string.cloud_skill_mtt_confirm_enable),
                        color = c.primaryText,
                    )
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { pendingConfirmSkill = null },
                    modifier = Modifier.testTag("vnmt.epub.cloudSkillConfirmCancel"),
                ) {
                    Text(
                        stringResource(R.string.cloud_skill_mtt_confirm_cancel),
                        color = c.muted,
                    )
                }
            },
        )
    }

    val deleteSkill = pendingDeleteSkill
    if (deleteSkill != null && mode == AppMode.CLOUD) {
        AlertDialog(
            onDismissRequest = { pendingDeleteSkill = null },
            modifier = Modifier.testTag("vnmt.epub.cloudSkillDeleteDialog"),
            title = {
                Text(
                    stringResource(R.string.cloud_skill_delete_title),
                    style = VoxType.header,
                    color = c.ink,
                )
            },
            text = {
                Text(
                    stringResource(R.string.cloud_skill_delete_body, deleteSkill.label),
                    style = VoxType.body,
                    color = c.ink,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingDeleteSkill = null
                        onDeleteCloudSkill(deleteSkill.id)
                    },
                    modifier = Modifier.testTag("vnmt.epub.cloudSkillDeleteConfirm"),
                ) {
                    Text(
                        stringResource(R.string.cloud_skill_delete),
                        color = c.error,
                    )
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { pendingDeleteSkill = null },
                    modifier = Modifier.testTag("vnmt.epub.cloudSkillDeleteCancel"),
                ) {
                    Text(
                        stringResource(R.string.cloud_skill_mtt_confirm_cancel),
                        color = c.muted,
                    )
                }
            },
        )
    }
}

@Composable
private fun EpubCloudSkillBar(
    selectedSkillId: String?,
    userSkills: List<CloudSkillSpec>,
    targetLanguage: String,
    enabled: Boolean,
    statusText: String?,
    onOpenPicker: () -> Unit,
) {
    val c = LocalVox.current
    val shape = RoundedCornerShape(VoxDimens.cardRadius)
    val selectedSpec = (CloudSkillCatalog.findById(selectedSkillId)
        ?: userSkills.firstOrNull { it.id == selectedSkillId })
        ?.takeIf { it.targetOnly == null || it.targetOnly == targetLanguage }
    val selectedLabel = selectedSpec?.label ?: stringResource(R.string.cloud_skill_none)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(c.card)
            .border(VoxDimens.hairline, c.line, shape)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(R.string.cloud_skill_bar, selectedLabel),
                modifier = Modifier
                    .weight(1f)
                    .testTag("vnmt.epub.cloudSkill"),
                style = VoxType.body,
                color = c.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            VoxCompactButton(
                text = stringResource(R.string.cloud_skill_choose),
                tag = "vnmt.epub.cloudSkillChoose",
                enabled = enabled,
                onClick = onOpenPicker,
            )
        }
        if (statusText != null) {
            Text(
                text = statusText,
                modifier = Modifier.testTag("vnmt.epub.cloudSkillStatus"),
                style = VoxType.caption,
                color = c.muted,
            )
        }
    }
}

@Composable
private fun SkillPickerOptionRow(
    label: String,
    subtitle: String?,
    selected: Boolean,
    tag: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val c = LocalVox.current
    val shape = RoundedCornerShape(VoxDimens.buttonRadius)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(if (selected) c.soft else c.card)
            .border(VoxDimens.hairline, if (selected) c.primary else c.line, shape)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp)
            .testTag(tag),
    ) {
        Text(
            text = label,
            style = VoxType.body,
            color = if (selected) c.primaryText else c.ink,
        )
        if (subtitle != null) {
            Spacer(Modifier.height(2.dp))
            Text(
                text = subtitle,
                style = VoxType.caption,
                color = c.muted,
            )
        }
    }
}

@Composable
private fun EpubGlossaryBar(
    count: Int,
    enabled: Boolean,
    onOpenGlossary: () -> Unit,
) {
    val c = LocalVox.current
    val shape = RoundedCornerShape(VoxDimens.cardRadius)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(c.card)
            .border(VoxDimens.hairline, c.line, shape)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = stringResource(R.string.epub_glossary_bar, count),
            modifier = Modifier
                .weight(1f)
                .testTag("vnmt.epub.glossary"),
            style = VoxType.body,
            color = c.ink,
        )
        VoxCompactButton(
            text = stringResource(R.string.epub_glossary_manage),
            tag = "vnmt.epub.glossaryManage",
            enabled = enabled,
            onClick = onOpenGlossary,
        )
    }
}

@Composable
private fun EpubLanguageCard(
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
        EpubLanguageColumn(stringResource(R.string.from), source, "vnmt.epub.from", enabled, onPickSource)
        Spacer(Modifier.width(8.dp))
        VoxIconButton(
            icon = painterResource(R.drawable.ic_swap_horiz),
            contentDescription = stringResource(R.string.swap),
            tag = "vnmt.epub.swap",
            background = c.stone,
            tint = c.primaryText,
            iconSize = 20.dp,
            enabled = swapEnabled,
            onClick = onSwap,
        )
        Spacer(Modifier.width(8.dp))
        EpubLanguageColumn(stringResource(R.string.to), target, "vnmt.epub.to", enabled, onPickTarget)
    }
}

@Composable
private fun RowScope.EpubLanguageColumn(
    label: String,
    code: String,
    tag: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val c = LocalVox.current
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
private fun EpubModelCard(
    model: ModelState,
    onImportModel: () -> Unit,
    onRetryModel: () -> Unit,
) {
    val c = LocalVox.current
    VoxCard(Modifier.fillMaxWidth()) {
        val statusText = when (model) {
            is ModelState.Preparing -> stringResource(R.string.status_preparing, (model.progress * 100).toInt())
            is ModelState.Importing -> stringResource(R.string.status_importing, (model.progress * 100).toInt())
            is ModelState.Loading -> stringResource(R.string.status_loading)
            is ModelState.NoModel -> stringResource(R.string.epub_no_model_hint)
            is ModelState.Failed -> Messages.model(model.error).resolve()
            is ModelState.Ready -> stringResource(R.string.status_ready)
        }
        Text(
            statusText,
            style = VoxType.body,
            color = if (model is ModelState.Failed) c.error else c.muted,
        )
        if (model is ModelState.NoModel || model is ModelState.Failed) {
            VoxLinkText(
                text = stringResource(R.string.model_download_reference, Links.MODEL_URL),
                link = Links.MODEL_URL,
                style = VoxType.caption,
                color = c.muted,
                modifier = Modifier.padding(top = 8.dp).testTag("vnmt.epub.modelUrl"),
                url = Links.MODEL_URL,
            )
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (model is ModelState.Failed) {
                    VoxSecondaryButton(stringResource(R.string.retry), "vnmt.epub.retryModel", onClick = onRetryModel)
                }
                VoxSecondaryButton(stringResource(R.string.import_model), "vnmt.epub.importModel", onClick = onImportModel)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EpubBookCard(
    epub: EpubUiState,
    onOpenEpub: () -> Unit,
    onClearBook: () -> Unit,
    onCancelOperation: () -> Unit,
) {
    val c = LocalVox.current
    VoxCard(Modifier.fillMaxWidth()) {
        when {
            epub.phase == EpubPhase.IMPORTING -> {
                Text(
                    stringResource(R.string.epub_importing, (epub.importProgress * 100).toInt()),
                    Modifier.testTag("vnmt.epub.status"),
                    style = VoxType.body,
                    color = c.ink,
                )
                Spacer(Modifier.height(12.dp))
                VoxSecondaryButton(stringResource(R.string.epub_cancel), "vnmt.epub.cancel", onClick = onCancelOperation)
            }
            !epub.hasBook -> {
                Text(stringResource(R.string.epub_empty_title), style = VoxType.emptyTitle, color = c.ink)
                Spacer(Modifier.height(6.dp))
                Text(stringResource(R.string.epub_empty_subtitle), style = VoxType.subtitle, color = c.muted)
                Spacer(Modifier.height(14.dp))
                VoxPrimaryButton(stringResource(R.string.epub_open), "vnmt.epub.open", onClick = onOpenEpub)
            }
            else -> {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        epub.bookTitle.orEmpty(),
                        Modifier
                            .weight(1f)
                            .testTag("vnmt.epub.bookTitle"),
                        style = VoxType.header,
                        color = c.ink,
                    )
                    val badgeShape = RoundedCornerShape(VoxDimens.buttonRadius)
                    Text(
                        text = epub.bookFormat.badgeLabel,
                        modifier = Modifier
                            .clip(badgeShape)
                            .background(c.stone)
                            .border(VoxDimens.hairline, c.line, badgeShape)
                            .padding(horizontal = 8.dp, vertical = 3.dp)
                            .testTag("vnmt.epub.formatBadge"),
                        style = VoxType.caption,
                        color = c.primaryText,
                    )
                }
                epub.author?.takeIf { it.isNotBlank() }?.let { author ->
                    Spacer(Modifier.height(2.dp))
                    Text(author, style = VoxType.caption, color = c.muted)
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    stringResource(
                        R.string.epub_book_summary,
                        epub.displayName ?: "",
                        epub.chapters.size,
                        epub.totalBlocks,
                    ),
                    Modifier.testTag("vnmt.epub.bookSummary"),
                    style = VoxType.caption,
                    color = c.muted,
                )
                if (epub.encodingFallbackUsed && !epub.detectedEncoding.isNullOrBlank()) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = stringResource(R.string.book_encoding_fallback_note, epub.detectedEncoding),
                        modifier = Modifier.testTag("vnmt.epub.encodingNote"),
                        style = VoxType.caption,
                        color = c.primaryText,
                    )
                }
                Spacer(Modifier.height(12.dp))
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    VoxCompactButton(
                        text = stringResource(R.string.epub_open_another),
                        tag = "vnmt.epub.open",
                        enabled = !epub.busy,
                        onClick = onOpenEpub,
                    )
                    VoxCompactButton(
                        text = stringResource(R.string.epub_clear),
                        tag = "vnmt.epub.clear",
                        enabled = !epub.busy,
                        onClick = onClearBook,
                    )
                }
            }
        }
    }
}

@Composable
private fun EpubModeCard(
    mode: EpubOutputMode,
    bookFormat: BookFormat,
    targetLang: String,
    suggestedFileName: String?,
    enabled: Boolean,
    onSelectMode: (EpubOutputMode) -> Unit,
) {
    val c = LocalVox.current
    VoxCard(Modifier.fillMaxWidth()) {
        VoxLabel(stringResource(R.string.epub_mode_label))
        Spacer(Modifier.height(8.dp))
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ModeChoice(
                title = stringResource(R.string.epub_mode_bilingual),
                description = stringResource(R.string.epub_mode_bilingual_desc),
                selected = mode == EpubOutputMode.BILINGUAL,
                enabled = enabled,
                tag = "vnmt.epub.mode.bilingual",
                onClick = { onSelectMode(EpubOutputMode.BILINGUAL) },
            )
            ModeChoice(
                title = stringResource(R.string.epub_mode_translation_only),
                description = stringResource(R.string.epub_mode_translation_only_desc),
                selected = mode == EpubOutputMode.TRANSLATION_ONLY,
                enabled = enabled,
                tag = "vnmt.epub.mode.translationOnly",
                onClick = { onSelectMode(EpubOutputMode.TRANSLATION_ONLY) },
            )
        }
        suggestedFileName?.takeIf { it.isNotBlank() }?.let { fileName ->
            Spacer(Modifier.height(8.dp))
            Text(
                text = stringResource(R.string.epub_output_preview, fileName),
                modifier = Modifier.testTag("vnmt.epub.suggestedFile"),
                style = VoxType.caption,
                color = c.muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (bookFormat == BookFormat.EPUB && targetLang.equals("my", ignoreCase = true)) {
            Spacer(Modifier.height(4.dp))
            Text(
                text = stringResource(R.string.epub_burmese_font_note),
                modifier = Modifier.testTag("vnmt.epub.burmeseFontNote"),
                style = VoxType.caption,
                color = c.primaryText,
            )
        }
    }
}

@Composable
private fun RowScope.ModeChoice(
    title: String,
    description: String,
    selected: Boolean,
    enabled: Boolean,
    tag: String,
    onClick: () -> Unit,
) {
    val c = LocalVox.current
    val shape = RoundedCornerShape(VoxDimens.buttonRadius)
    Column(
        Modifier
            .weight(1f)
            .clip(shape)
            .background(if (selected) c.stone else c.card)
            .border(VoxDimens.hairline, if (selected) c.primaryText else c.line, shape)
            .clickable(enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .padding(10.dp)
            .testTag(tag),
    ) {
        Text(
            title,
            style = VoxType.body,
            color = if (selected) c.primaryText else c.ink,
        )
        Spacer(Modifier.height(2.dp))
        Text(description, style = VoxType.caption, color = c.muted)
    }
}

@Composable
private fun EpubChaptersCard(
    epub: EpubUiState,
    enabled: Boolean,
    onToggleChapter: (String) -> Unit,
    onSelectAllChapters: (Boolean) -> Unit,
) {
    val c = LocalVox.current
    val allSelectableSelected = epub.chapters.filter { it.blockCount > 0 }.all { it.selected }
    var expanded by rememberSaveable(epub.displayName, epub.chapters.size) {
        mutableStateOf(epub.chapters.size <= 6)
    }
    VoxCard(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            VoxLabel(
                text = stringResource(
                    R.string.epub_chapters_label,
                    epub.selectedChapterCount,
                    epub.chapters.size,
                    epub.selectedTotalBlocks,
                ),
                modifier = Modifier.weight(1f),
            )
            if (epub.chapters.size > 6) {
                VoxCompactButton(
                    text = stringResource(
                        if (expanded) R.string.epub_chapters_hide else R.string.epub_chapters_show,
                        epub.chapters.size,
                    ),
                    tag = "vnmt.epub.chaptersToggle",
                    enabled = true,
                    onClick = { expanded = !expanded },
                )
            }
            VoxCompactButton(
                text = stringResource(if (allSelectableSelected) R.string.epub_clear_all else R.string.epub_select_all),
                tag = "vnmt.epub.selectAll",
                enabled = enabled,
                onClick = { onSelectAllChapters(!allSelectableSelected) },
            )
        }
        if (expanded) {
            Spacer(Modifier.height(6.dp))
            epub.chapters.forEachIndexed { idx, chapter ->
                if (idx > 0) VoxDivider()
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable(enabled = enabled && chapter.blockCount > 0, onClick = { onToggleChapter(chapter.path) })
                        .padding(vertical = 6.dp)
                        .testTag("vnmt.epub.chapter.${chapter.index}"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(
                        checked = chapter.selected,
                        onCheckedChange = { onToggleChapter(chapter.path) },
                        enabled = enabled && chapter.blockCount > 0,
                    )
                    Spacer(Modifier.width(6.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = chapter.title.ifBlank {
                                stringResource(R.string.epub_chapter_fallback, chapter.index + 1)
                            },
                            style = VoxType.body,
                            color = c.ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = if (chapter.preservedBlocks > 0) {
                                stringResource(
                                    R.string.epub_chapter_progress_with_preserved,
                                    chapter.completedBlocks,
                                    chapter.blockCount,
                                    chapter.preservedBlocks,
                                )
                            } else {
                                stringResource(
                                    R.string.epub_chapter_progress,
                                    chapter.completedBlocks,
                                    chapter.blockCount,
                                )
                            },
                            style = VoxType.caption,
                            color = c.muted,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun EpubActionsCard(
    epub: EpubUiState,
    modelReady: Boolean,
    textBusy: Boolean,
    onTranslateOrStop: () -> Unit,
    onPauseTranslation: () -> Unit,
    onResumeTranslation: () -> Unit,
    onOpenReview: () -> Unit,
    onExport: () -> Unit,
) {
    val c = LocalVox.current
    var showPreExportSummary by rememberSaveable { mutableStateOf(false) }
    VoxCard(Modifier.fillMaxWidth()) {
        val showProgress = epub.isTranslatingActive || epub.completedBlocks > 0
        if (showProgress) {
            val fraction = if (epub.selectedTotalBlocks > 0) {
                (epub.completedBlocks.toFloat() / epub.selectedTotalBlocks).coerceIn(0f, 1f)
            } else {
                0f
            }
            val pct = (fraction * 100f).toInt().coerceIn(0, 100)
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = stringResource(R.string.epub_progress, epub.completedBlocks, epub.selectedTotalBlocks),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("vnmt.epub.status"),
                    style = VoxType.body,
                    color = c.ink,
                )
                Text(
                    text = "$pct%",
                    style = VoxType.caption,
                    color = c.primaryText,
                )
            }
            Spacer(Modifier.height(6.dp))
            LinearProgressIndicator(
                progress = { fraction },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(RoundedCornerShape(3.dp))
                    .testTag("vnmt.epub.progressBar"),
                color = c.primary,
                trackColor = c.stone,
            )
            if (epub.isTranslatingActive && !epub.activeChapterTitle.isNullOrBlank()) {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = stringResource(R.string.epub_active_chapter, epub.activeChapterTitle),
                    modifier = Modifier.testTag("vnmt.epub.activeChapter"),
                    style = VoxType.caption,
                    color = c.muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (epub.phase == EpubPhase.TRANSLATING && epub.estimatedRemainingMs != null) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = formatEtaText(epub.estimatedRemainingMs),
                    modifier = Modifier.testTag("vnmt.epub.eta"),
                    style = VoxType.caption,
                    color = c.muted,
                )
            }
            if (epub.activePreview.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = epub.activePreview,
                    modifier = Modifier.testTag("vnmt.epub.preview"),
                    style = VoxType.caption,
                    color = c.muted,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.height(8.dp))
        }

        if (epub.phase == EpubPhase.PAUSED_USER) {
            Text(
                text = stringResource(R.string.epub_status_paused_user),
                modifier = Modifier
                    .semantics { liveRegion = LiveRegionMode.Polite }
                    .testTag("vnmt.epub.pausedStatus"),
                style = VoxType.caption,
                color = c.muted,
            )
            Spacer(Modifier.height(6.dp))
        }

        if (epub.phase == EpubPhase.PAUSED_THERMAL) {
            val cooldownMs = epub.thermalCooldownRemainingMs
            val thermalMessage = if (cooldownMs != null && cooldownMs > 0L && epub.thermalLevel.isCooledDown) {
                val seconds = ((cooldownMs + 999L) / 1000L).toInt().coerceAtLeast(1)
                stringResource(R.string.epub_thermal_resuming, seconds)
            } else {
                stringResource(R.string.epub_thermal_paused)
            }
            Text(
                text = thermalMessage,
                modifier = Modifier
                    .semantics { liveRegion = LiveRegionMode.Polite }
                    .testTag("vnmt.epub.thermalStatus"),
                style = VoxType.caption,
                color = c.error,
            )
            Spacer(Modifier.height(6.dp))
        }

        epub.batteryAdvisory?.let { advisory ->
            Text(
                text = formatBatteryAdvisoryText(advisory),
                modifier = Modifier.testTag("vnmt.epub.batteryAdvisory"),
                style = VoxType.caption,
                color = if (advisory.kind == BatteryAdvisoryKind.LOW_BATTERY) c.error else c.muted,
            )
            Spacer(Modifier.height(6.dp))
        }

        if (epub.stopped && !epub.isTranslatingActive) {
            Text(stringResource(R.string.epub_status_stopped), style = VoxType.caption, color = c.muted)
            Spacer(Modifier.height(6.dp))
        }
        if (epub.truncated) {
            Text(stringResource(R.string.epub_status_truncated), style = VoxType.caption, color = c.error)
            Spacer(Modifier.height(6.dp))
        }
        if (epub.failedBlocks > 0) {
            Text(
                stringResource(R.string.epub_status_failed_count, epub.failedBlocks),
                style = VoxType.caption,
                color = c.error,
            )
            Spacer(Modifier.height(6.dp))
        }
        val totalQaTracked = epub.passedBlocks + epub.flaggedBlocks + epub.failedBlocks + epub.editedBlocks
        if (totalQaTracked > 0) {
            Text(
                text = stringResource(
                    R.string.epub_qa_summary,
                    epub.passedBlocks,
                    epub.flaggedBlocks,
                    epub.failedBlocks,
                    epub.editedBlocks,
                ),
                modifier = Modifier.testTag("vnmt.epub.qaSummary"),
                style = VoxType.caption,
                color = if (epub.reviewIssueCount > 0) c.error else c.muted,
            )
            Spacer(Modifier.height(6.dp))
        }

        val stats = epub.exportStats
        if (stats != null) {
            val summaryText = stringResource(
                R.string.epub_export_success_breakdown,
                epub.exportedFileName ?: "",
                stats.translatedBlocksApplied,
                stats.flaggedBlocksIncluded,
                stats.originalKeptBlocks,
            )
            val summaryShape = RoundedCornerShape(VoxDimens.buttonRadius)
            Text(
                text = summaryText,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(summaryShape)
                    .background(c.stone)
                    .border(VoxDimens.hairline, c.line, summaryShape)
                    .padding(10.dp)
                    .testTag("vnmt.epub.exportSummary"),
                style = VoxType.body,
                color = c.primaryText,
            )
            Spacer(Modifier.height(10.dp))
        }

        val isTranslating = epub.isTranslatingActive
        VoxPrimaryButton(
            text = stringResource(if (isTranslating) R.string.epub_stop else R.string.epub_translate),
            tag = "vnmt.epub.translate",
            enabled = if (isTranslating) true else (modelReady && !textBusy && epub.canTranslate),
            onClick = onTranslateOrStop,
        )

        if (epub.phase == EpubPhase.TRANSLATING || epub.phase == EpubPhase.PAUSED_USER) {
            Spacer(Modifier.height(8.dp))
            if (epub.phase == EpubPhase.PAUSED_USER) {
                VoxSecondaryButton(
                    text = stringResource(R.string.epub_resume),
                    tag = "vnmt.epub.resume",
                    modifier = Modifier.fillMaxWidth(),
                    enabled = true,
                    onClick = onResumeTranslation,
                )
            } else {
                VoxSecondaryButton(
                    text = stringResource(R.string.epub_pause),
                    tag = "vnmt.epub.pause",
                    modifier = Modifier.fillMaxWidth(),
                    enabled = true,
                    onClick = onPauseTranslation,
                )
            }
        }

        if (epub.reviewItems.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            VoxSecondaryButton(
                text = stringResource(R.string.epub_review_action, epub.reviewIssueCount.coerceAtLeast(epub.reviewItems.size)),
                tag = "vnmt.epub.review",
                modifier = Modifier.fillMaxWidth(),
                enabled = !epub.busy,
                onClick = onOpenReview,
            )
        }

        Spacer(Modifier.height(10.dp))
        val isExporting = epub.phase == EpubPhase.EXPORTING
        VoxSecondaryButton(
            text = stringResource(
                if (isExporting) R.string.book_exporting_format else R.string.book_export_format,
                epub.bookFormat.badgeLabel,
            ),
            tag = "vnmt.epub.export",
            modifier = Modifier.fillMaxWidth(),
            enabled = epub.canExport,
            onClick = {
                if (epub.preExportSummary != null) {
                    showPreExportSummary = true
                } else {
                    onExport()
                }
            },
        )
    }

    val summary = epub.preExportSummary
    if (showPreExportSummary && summary != null) {
        PreExportSummaryDialog(
            summary = summary,
            hasReviewItems = epub.reviewItems.isNotEmpty(),
            onDismiss = { showPreExportSummary = false },
            onOpenReview = {
                showPreExportSummary = false
                onOpenReview()
            },
            onConfirmExport = {
                showPreExportSummary = false
                onExport()
            },
        )
    }
}

@Composable
private fun PreExportSummaryDialog(
    summary: PreExportSummary,
    hasReviewItems: Boolean,
    onDismiss: () -> Unit,
    onOpenReview: () -> Unit,
    onConfirmExport: () -> Unit,
) {
    val c = LocalVox.current
    val formattingMessage = when {
        summary.formattingLostSectionsCount > 0 && summary.untrackedSegmentsCount > 0 ->
            stringResource(
                R.string.epub_pre_export_formatting_lost_with_untracked,
                summary.formattingLostSectionsCount,
                summary.totalSections,
                summary.untrackedSegmentsCount,
            )
        summary.formattingLostSectionsCount > 0 ->
            stringResource(
                R.string.epub_pre_export_formatting_lost,
                summary.formattingLostSectionsCount,
                summary.totalSections,
            )
        summary.untrackedSegmentsCount > 0 ->
            stringResource(
                R.string.epub_pre_export_formatting_untracked,
                summary.untrackedSegmentsCount,
                summary.untrackedSectionsCount,
                summary.totalSections,
            )
        else -> stringResource(R.string.epub_pre_export_formatting_intact)
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("vnmt.epub.preExportDialog"),
        containerColor = c.card,
        titleContentColor = c.ink,
        textContentColor = c.ink,
        title = {
            Text(
                text = stringResource(R.string.epub_pre_export_title),
                style = VoxType.header,
                color = c.ink,
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 360.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = stringResource(
                        if (summary.isDraft) {
                            R.string.epub_pre_export_status_draft
                        } else {
                            R.string.epub_pre_export_status_completed
                        },
                    ),
                    modifier = Modifier.testTag("vnmt.epub.preExportStatus"),
                    style = VoxType.caption,
                    color = if (summary.isDraft) c.error else c.primaryText,
                )
                Text(
                    text = stringResource(
                        R.string.epub_pre_export_counts,
                        summary.translatedCount,
                        summary.flaggedCount,
                        summary.failedCount,
                        summary.keptOriginalCount,
                        summary.preservedUnsupportedCount,
                    ),
                    modifier = Modifier.testTag("vnmt.epub.preExportCounts"),
                    style = VoxType.body,
                    color = c.ink,
                )
                if (summary.failedCountsByError.isNotEmpty()) {
                    Text(
                        text = stringResource(
                            R.string.epub_pre_export_failed_by_error,
                            summary.failedCountsByError.entries.joinToString(", ") { (err, count) ->
                                "$err: $count"
                            },
                        ),
                        modifier = Modifier.testTag("vnmt.epub.preExportFailedByError"),
                        style = VoxType.caption,
                        color = c.error,
                    )
                }
                if (summary.preservedUnsupportedCount > 0) {
                    Text(
                        text = stringResource(
                            R.string.epub_pre_export_preserved,
                            summary.preservedUnsupportedCount,
                            summary.preservedChaptersCount,
                        ),
                        modifier = Modifier.testTag("vnmt.epub.preExportPreserved"),
                        style = VoxType.caption,
                        color = c.primaryText,
                    )
                }
                if (summary.copyThroughAfterRetryCount > 0) {
                    Text(
                        text = stringResource(
                            R.string.epub_pre_export_copy_through,
                            summary.copyThroughAfterRetryCount,
                        ),
                        modifier = Modifier.testTag("vnmt.epub.preExportCopyThrough"),
                        style = VoxType.caption,
                        color = c.error,
                    )
                }
                Text(
                    text = formattingMessage,
                    modifier = Modifier.testTag("vnmt.epub.preExportFormattingLoss"),
                    style = VoxType.body,
                    color = if (summary.formattingLostSectionsCount > 0 || summary.untrackedSegmentsCount > 0) {
                        c.error
                    } else {
                        c.muted
                    },
                )
                if (summary.repairedSegmentsCount > 0) {
                    Text(
                        text = stringResource(R.string.epub_pre_export_repaired, summary.repairedSegmentsCount),
                        modifier = Modifier.testTag("vnmt.epub.preExportRepaired"),
                        style = VoxType.caption,
                        color = c.primaryText,
                    )
                }
                if (summary.affectedChapters.isNotEmpty()) {
                    VoxDivider()
                    Text(
                        text = stringResource(R.string.epub_pre_export_affected_header),
                        style = VoxType.label,
                        color = c.muted,
                    )
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("vnmt.epub.preExportAffectedList"),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        summary.affectedChapters.forEachIndexed { chapterIndex, chapter ->
                            Text(
                                text = stringResource(
                                    R.string.epub_pre_export_chapter_row,
                                    chapter.chapterTitle,
                                    chapter.lostCount,
                                    chapter.repairedCount,
                                    chapter.failedCount,
                                    chapter.untrackedCount,
                                ),
                                modifier = Modifier.testTag("vnmt.epub.preExportAffectedChapter.$chapterIndex"),
                                style = VoxType.caption,
                                color = c.ink,
                            )
                            for (seg in chapter.affectedSegments.take(3)) {
                                val statusTag = when (seg.status) {
                                    FormattingStatus.LOST -> "lost"
                                    FormattingStatus.REPAIRED -> "repaired"
                                    FormattingStatus.COPY_THROUGH -> "copy-through"
                                    FormattingStatus.FAILED -> "failed"
                                    FormattingStatus.UNTRACKED -> "untracked"
                                    FormattingStatus.INTACT -> "intact"
                                }
                                Text(
                                    text = stringResource(
                                        R.string.epub_pre_export_segment_row,
                                        seg.blockOrder + 1,
                                        statusTag,
                                        seg.sourcePreview,
                                    ),
                                    style = VoxType.caption,
                                    color = c.muted,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
                if (hasReviewItems) {
                    VoxCompactButton(
                        text = stringResource(R.string.epub_pre_export_review),
                        tag = "vnmt.epub.preExportReview",
                        onClick = onOpenReview,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = onConfirmExport,
                modifier = Modifier.testTag("vnmt.epub.preExportConfirm"),
            ) {
                Text(
                    text = stringResource(
                        if (summary.isDraft) {
                            R.string.epub_pre_export_confirm_draft
                        } else {
                            R.string.epub_pre_export_confirm_complete
                        },
                    ),
                    color = c.primary,
                )
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.testTag("vnmt.epub.preExportCancel"),
            ) {
                Text(stringResource(R.string.epub_cancel), color = c.muted)
            }
        },
    )
}

@Composable
private fun formatEtaText(remainingMs: Long): String {
    if (remainingMs < 60_000L) {
        return stringResource(R.string.epub_eta_under_minute)
    }
    val totalMinutes = ((remainingMs + 30_000L) / 60_000L).toInt().coerceAtLeast(1)
    val hours = totalMinutes / 60
    val minutes = totalMinutes % 60
    return if (hours > 0) {
        stringResource(R.string.epub_eta_hours_minutes, hours, minutes)
    } else {
        stringResource(R.string.epub_eta_minutes, totalMinutes)
    }
}

@Composable
private fun formatBatteryAdvisoryText(advisory: EpubBatteryAdvisory): String = when (advisory.kind) {
    BatteryAdvisoryKind.LOW_BATTERY -> stringResource(
        R.string.epub_advisory_low_battery,
        advisory.batteryPercent ?: 0,
        advisory.remainingBlocks,
    )
    BatteryAdvisoryKind.UNPLUGGED_LONG_RUN -> if (advisory.batteryPercent != null) {
        stringResource(
            R.string.epub_advisory_long_run_battery,
            advisory.batteryPercent,
            advisory.remainingBlocks,
        )
    } else {
        stringResource(R.string.epub_advisory_long_run, advisory.remainingBlocks)
    }
}

@Composable
private fun EpubImportNotesCard(report: BookImportReport) {
    val c = LocalVox.current
    var expanded by rememberSaveable(report.totalPreservedCount) {
        mutableStateOf(report.chaptersWithNotes.size <= 3)
    }
    VoxCard(
        Modifier
            .fillMaxWidth()
            .testTag("vnmt.epub.importNotesCard"),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(
                    R.string.epub_import_notes_summary,
                    report.totalPreservedCount,
                    report.chaptersWithNotes.size,
                ),
                modifier = Modifier
                    .weight(1f)
                    .testTag("vnmt.epub.importNotesSummary"),
                style = VoxType.caption,
                color = c.primaryText,
            )
            VoxCompactButton(
                text = stringResource(
                    if (expanded) R.string.epub_chapters_hide else R.string.epub_chapters_show,
                    report.chaptersWithNotes.size,
                ),
                tag = "vnmt.epub.importNotesToggle",
                enabled = true,
                onClick = { expanded = !expanded },
            )
        }
        if (expanded) {
            Spacer(Modifier.height(6.dp))
            report.chaptersWithNotes.forEachIndexed { idx, ch ->
                if (idx > 0) VoxDivider()
                val kindParts = ArrayList<String>(ch.countsByKind.size)
                for ((kind, count) in ch.countsByKind) {
                    kindParts += preservedKindCountLabel(kind, count)
                }
                val breakdown = kindParts.joinToString(", ")
                Text(
                    text = stringResource(R.string.epub_import_notes_chapter_row, ch.chapterTitle, breakdown),
                    modifier = Modifier
                        .padding(top = 4.dp)
                        .testTag("vnmt.epub.importNotesChapter.$idx"),
                    style = VoxType.caption,
                    color = c.ink,
                )
                ch.notes.forEachIndexed { noteIdx, note ->
                    val shortLocation = if ('#' in note.location) {
                        "#${note.location.substringAfter('#')}"
                    } else {
                        note.location
                    }
                    Text(
                        text = stringResource(
                            R.string.epub_import_notes_location_row,
                            shortLocation,
                            note.tagOrSyntax,
                        ),
                        modifier = Modifier.testTag("vnmt.epub.importNotesLocation.$idx.$noteIdx"),
                        style = VoxType.caption,
                        color = c.muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun preservedKindCountLabel(kind: PreservedBlockKind, count: Int): String = when (kind) {
    PreservedBlockKind.TABLE -> stringResource(R.string.epub_kind_table, count)
    PreservedBlockKind.MATH -> stringResource(R.string.epub_kind_math, count)
    PreservedBlockKind.PREFORMATTED_CODE -> stringResource(R.string.epub_kind_pre, count)
    PreservedBlockKind.SVG_OR_MEDIA -> stringResource(R.string.epub_kind_svg_media, count)
    PreservedBlockKind.RAW_HTML -> stringResource(R.string.epub_kind_raw_html, count)
    PreservedBlockKind.FRONT_MATTER -> stringResource(R.string.epub_kind_front_matter, count)
    PreservedBlockKind.CODE_OR_SYMBOL_ONLY -> stringResource(R.string.epub_kind_code_symbol, count)
}
