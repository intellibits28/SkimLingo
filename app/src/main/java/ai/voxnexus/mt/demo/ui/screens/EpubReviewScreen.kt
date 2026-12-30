package ai.voxnexus.mt.demo.ui.screens

import ai.voxnexus.mt.demo.R
import ai.voxnexus.mt.demo.cloud.AppMode
import ai.voxnexus.mt.demo.document.BlockId
import ai.voxnexus.mt.demo.engine.ModelState
import ai.voxnexus.mt.demo.persistence.SegmentStatus
import ai.voxnexus.mt.demo.qa.FormattingTracker
import ai.voxnexus.mt.demo.qa.QaFlagReason
import ai.voxnexus.mt.demo.ui.EpubReviewFilter
import ai.voxnexus.mt.demo.ui.EpubReviewItem
import ai.voxnexus.mt.demo.ui.EpubUiState
import ai.voxnexus.mt.demo.ui.ReviewDisplaySegment
import ai.voxnexus.mt.demo.ui.ReviewPlaceholderDisplay
import ai.voxnexus.mt.demo.ui.components.VoxCard
import ai.voxnexus.mt.demo.ui.components.VoxCompactButton
import ai.voxnexus.mt.demo.ui.components.VoxDivider
import ai.voxnexus.mt.demo.ui.components.VoxLabel
import ai.voxnexus.mt.demo.ui.components.VoxPageHeader
import ai.voxnexus.mt.demo.ui.components.VoxSecondaryButton
import ai.voxnexus.mt.demo.ui.theme.LocalVox
import ai.voxnexus.mt.demo.ui.theme.VoxDimens
import ai.voxnexus.mt.demo.ui.theme.VoxType
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun EpubReviewScreen(
    epub: EpubUiState,
    model: ModelState,
    textBusy: Boolean,
    onBack: () -> Unit,
    onEditSegment: (BlockId, String) -> Unit,
    onAcceptFlagged: (BlockId) -> Unit,
    onKeepOriginal: (BlockId) -> Unit,
    onRetranslateSegment: (BlockId) -> Unit,
    onAcceptAllByFlag: (QaFlagReason) -> Unit = {},
    mode: AppMode = AppMode.LOCAL,
    onCloudRetry: () -> Unit = {},
    onCloudDiscard: () -> Unit = {},
) {
    val c = LocalVox.current
    var filter by rememberSaveable { mutableStateOf(EpubReviewFilter.NEEDS_REVIEW) }
    var editingBlockIdValue by rememberSaveable { mutableStateOf<String?>(null) }
    var draftTranslation by rememberSaveable { mutableStateOf("") }

    val modelReady = model is ModelState.Ready
    val actionsEnabled = !epub.busy && !textBusy
    val failedCountsByError = remember(epub.reviewItems) {
        FormattingTracker.summarizeFailedErrors(
            epub.reviewItems
                .filter { it.status == SegmentStatus.FAILED }
                .map { it.failureDetail },
        )
    }
    val filteredItems = remember(epub.reviewItems, filter) {
        when (filter) {
            EpubReviewFilter.NEEDS_REVIEW -> epub.reviewItems.filter {
                it.status == SegmentStatus.FLAGGED || it.status == SegmentStatus.FAILED
            }
            EpubReviewFilter.FLAGGED -> epub.reviewItems.filter { it.status == SegmentStatus.FLAGGED }
            EpubReviewFilter.FAILED -> epub.reviewItems.filter { it.status == SegmentStatus.FAILED }
            EpubReviewFilter.EDITED -> epub.reviewItems.filter { it.status == SegmentStatus.EDITED }
        }
    }

    LazyColumn(
        Modifier
            .fillMaxSize()
            .padding(horizontal = VoxDimens.pageHorizontal),
        contentPadding = PaddingValues(vertical = VoxDimens.pageVertical),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item(key = "header") {
            VoxPageHeader(
                title = stringResource(R.string.epub_review_title),
                backDescription = stringResource(R.string.back),
                onBack = onBack,
            )
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ReviewFilterChip(
                    label = stringResource(R.string.epub_review_filter_needs, epub.reviewIssueCount),
                    selected = filter == EpubReviewFilter.NEEDS_REVIEW,
                    tag = "vnmt.review.filter.needs",
                    onClick = { filter = EpubReviewFilter.NEEDS_REVIEW },
                )
                ReviewFilterChip(
                    label = stringResource(R.string.epub_review_filter_flagged, epub.flaggedBlocks),
                    selected = filter == EpubReviewFilter.FLAGGED,
                    tag = "vnmt.review.filter.flagged",
                    onClick = { filter = EpubReviewFilter.FLAGGED },
                )
                ReviewFilterChip(
                    label = stringResource(R.string.epub_review_filter_failed, epub.failedBlocks),
                    selected = filter == EpubReviewFilter.FAILED,
                    tag = "vnmt.review.filter.failed",
                    onClick = { filter = EpubReviewFilter.FAILED },
                )
                ReviewFilterChip(
                    label = stringResource(R.string.epub_review_filter_edited, epub.editedBlocks),
                    selected = filter == EpubReviewFilter.EDITED,
                    tag = "vnmt.review.filter.edited",
                    onClick = { filter = EpubReviewFilter.EDITED },
                )
            }
        }

        if (mode == AppMode.CLOUD && epub.cloudPause != null) {
            item(key = "cloudPause") {
                VoxCard(
                    Modifier
                        .fillMaxWidth()
                        .testTag("vnmt.review.cloudPause"),
                ) {
                    Text(
                        text = stringResource(
                            when (epub.cloudPause.reason) {
                                "OUTCOME_UNKNOWN" -> R.string.cloud_pause_outcome_unknown
                                "PARTIAL" -> R.string.cloud_pause_partial
                                "CONSENT_INVALID" -> R.string.cloud_pause_consent
                                "BASELINE_MISSING" -> R.string.cloud_pause_baseline_missing
                                else -> R.string.cloud_pause_not_dispatched
                            },
                        ),
                        style = VoxType.body,
                        color = c.error,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "Cloud paused. Wait a few seconds, then tap Retry to try again. Retries are paced and never automatic.",
                        style = VoxType.caption,
                        color = c.muted,
                    )
                    Spacer(Modifier.height(8.dp))
                    VoxSecondaryButton(
                        text = stringResource(R.string.cloud_pause_retry),
                        tag = "vnmt.review.cloudRetry",
                        modifier = Modifier.fillMaxWidth(),
                        enabled = actionsEnabled,
                        onClick = onCloudRetry,
                    )
                    Spacer(Modifier.height(8.dp))
                    VoxSecondaryButton(
                        text = stringResource(R.string.cloud_pause_discard),
                        tag = "vnmt.review.cloudDiscard",
                        modifier = Modifier.fillMaxWidth(),
                        enabled = actionsEnabled,
                        onClick = onCloudDiscard,
                    )
                }
            }
        }

        epub.error?.let { err ->
            item(key = "error") {
                VoxCard(
                    Modifier
                        .fillMaxWidth()
                        .testTag("vnmt.review.error"),
                ) {
                    Text(
                        text = err.resolve(),
                        style = VoxType.body,
                        color = c.error,
                    )
                }
            }
        }

        if (epub.flaggedCountsByReason.isNotEmpty()) {
            item(key = "flagSummary") {
                FlagSummaryCard(
                    countsByReason = epub.flaggedCountsByReason,
                    enabled = actionsEnabled,
                    onAcceptAllByFlag = onAcceptAllByFlag,
                )
            }
        }

        if (failedCountsByError.isNotEmpty()) {
            item(key = "failedSummary") {
                FailedSummaryCard(countsByError = failedCountsByError)
            }
        }

        if (filteredItems.isEmpty()) {
            item(key = "empty") {
                VoxCard(Modifier.fillMaxWidth()) {
                    Text(
                        text = stringResource(R.string.epub_review_empty),
                        modifier = Modifier.testTag("vnmt.review.empty"),
                        style = VoxType.body,
                        color = c.muted,
                    )
                }
            }
        } else {
            items(filteredItems, key = { it.blockId.value }) { item ->
                val isEditing = editingBlockIdValue == item.blockId.value
                val isRetryingThis = epub.retryingBlockId == item.blockId
                ReviewSegmentCard(
                    item = item,
                    isEditing = isEditing,
                    draftTranslation = draftTranslation,
                    actionsEnabled = actionsEnabled,
                    canRetranslate = actionsEnabled && (modelReady || mode == AppMode.CLOUD),
                    isRetrying = isRetryingThis,
                    onDraftChange = { draftTranslation = it },
                    onStartEdit = {
                        editingBlockIdValue = item.blockId.value
                        draftTranslation = item.translatedText.orEmpty()
                    },
                    onSaveEdit = {
                        val cleaned = draftTranslation.trim()
                        if (cleaned.isNotEmpty()) {
                            onEditSegment(item.blockId, cleaned)
                            editingBlockIdValue = null
                            draftTranslation = ""
                        }
                    },
                    onCancelEdit = {
                        editingBlockIdValue = null
                        draftTranslation = ""
                    },
                    onAccept = { onAcceptFlagged(item.blockId) },
                    onKeepOriginal = { onKeepOriginal(item.blockId) },
                    onRetranslate = { onRetranslateSegment(item.blockId) },
                )
            }
        }

        item(key = "bottomSpacer") {
            Spacer(Modifier.height(6.dp))
        }
    }
}

@Composable
private fun ReviewFilterChip(
    label: String,
    selected: Boolean,
    tag: String,
    onClick: () -> Unit,
) {
    val c = LocalVox.current
    val shape = RoundedCornerShape(VoxDimens.buttonRadius)
    Text(
        text = label,
        style = VoxType.caption,
        color = if (selected) c.primaryText else c.muted,
        modifier = Modifier
            .clip(shape)
            .background(if (selected) c.stone else c.card)
            .border(VoxDimens.hairline, if (selected) c.primaryText else c.line, shape)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .testTag(tag),
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ReviewSegmentCard(
    item: EpubReviewItem,
    isEditing: Boolean,
    draftTranslation: String,
    actionsEnabled: Boolean,
    canRetranslate: Boolean,
    isRetrying: Boolean,
    onDraftChange: (String) -> Unit,
    onStartEdit: () -> Unit,
    onSaveEdit: () -> Unit,
    onCancelEdit: () -> Unit,
    onAccept: () -> Unit,
    onKeepOriginal: () -> Unit,
    onRetranslate: () -> Unit,
) {
    val c = LocalVox.current
    val statusLabel = when (item.status) {
        SegmentStatus.FLAGGED -> stringResource(R.string.epub_review_status_flagged)
        SegmentStatus.FAILED -> stringResource(R.string.epub_review_status_failed)
        SegmentStatus.EDITED -> stringResource(R.string.epub_review_status_edited)
        else -> item.status.name
    }
    VoxCard(
        Modifier
            .fillMaxWidth()
            .testTag("vnmt.review.item.${item.blockId.value}"),
    ) {
        Text(
            text = "${item.chapterTitle} (${statusLabel})",
            style = VoxType.caption,
            color = if (item.status == SegmentStatus.EDITED) c.primaryText else c.error,
        )
        if (item.qaFlags.isNotEmpty()) {
            Spacer(Modifier.height(4.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                for (flag in item.qaFlags) {
                    Text(
                        text = qaFlagLabel(flag),
                        style = VoxType.caption,
                        color = c.error,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(c.stone)
                            .padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                }
            }
        }
        item.failureDetail?.takeIf { it.isNotBlank() }?.let { detail ->
            Spacer(Modifier.height(4.dp))
            Text(text = detail, style = VoxType.caption, color = c.error)
        }

        Spacer(Modifier.height(8.dp))
        VoxLabel(stringResource(R.string.epub_review_source_label))
        Spacer(Modifier.height(2.dp))
        Text(
            text = reviewAnnotatedText(item.sourceText),
            modifier = Modifier.testTag("vnmt.review.source.${item.blockId.value}"),
            style = VoxType.body,
            color = c.ink,
        )

        Spacer(Modifier.height(8.dp))
        VoxDivider()
        Spacer(Modifier.height(8.dp))
        VoxLabel(stringResource(R.string.epub_review_translation_label))
        Spacer(Modifier.height(4.dp))

        if (isEditing) {
            OutlinedTextField(
                value = draftTranslation,
                onValueChange = onDraftChange,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("vnmt.review.editField.${item.blockId.value}"),
                textStyle = VoxType.body,
            )
            val hasSentinels = remember(item.sourceText, draftTranslation) {
                ReviewPlaceholderDisplay.containsSentinelTokens(item.sourceText) ||
                    ReviewPlaceholderDisplay.containsSentinelTokens(draftTranslation)
            }
            if (hasSentinels) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = stringResource(R.string.epub_review_placeholder_edit_hint),
                    modifier = Modifier.testTag("vnmt.review.editPlaceholderHint"),
                    style = VoxType.caption,
                    color = c.muted,
                )
            }
            Spacer(Modifier.height(8.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                VoxCompactButton(
                    text = stringResource(R.string.epub_review_save),
                    tag = "vnmt.review.save.${item.blockId.value}",
                    enabled = actionsEnabled && draftTranslation.isNotBlank(),
                    onClick = onSaveEdit,
                )
                VoxCompactButton(
                    text = stringResource(R.string.epub_cancel),
                    tag = "vnmt.review.cancelEdit.${item.blockId.value}",
                    enabled = true,
                    onClick = onCancelEdit,
                )
            }
        } else {
            val nonBlankTranslation = item.translatedText?.takeIf { it.isNotBlank() }
            if (nonBlankTranslation != null) {
                Text(
                    text = reviewAnnotatedText(nonBlankTranslation),
                    modifier = Modifier.testTag("vnmt.review.translation.${item.blockId.value}"),
                    style = VoxType.body,
                    color = c.ink,
                )
            } else {
                Text(
                    text = "-",
                    modifier = Modifier.testTag("vnmt.review.translation.${item.blockId.value}"),
                    style = VoxType.body,
                    color = c.muted,
                )
            }
            Spacer(Modifier.height(10.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                VoxCompactButton(
                    text = stringResource(R.string.epub_review_edit),
                    tag = "vnmt.review.edit.${item.blockId.value}",
                    enabled = actionsEnabled,
                    onClick = onStartEdit,
                )
                VoxCompactButton(
                    text = stringResource(
                        if (isRetrying) R.string.epub_review_retranslating else R.string.epub_review_retranslate,
                    ),
                    tag = "vnmt.review.retry.${item.blockId.value}",
                    enabled = canRetranslate && !isRetrying,
                    onClick = onRetranslate,
                )
                if (item.status == SegmentStatus.FLAGGED && !item.translatedText.isNullOrBlank()) {
                    VoxCompactButton(
                        text = stringResource(R.string.epub_review_accept),
                        tag = "vnmt.review.accept.${item.blockId.value}",
                        enabled = actionsEnabled,
                        onClick = onAccept,
                    )
                }
                VoxCompactButton(
                    text = stringResource(R.string.epub_review_keep_original),
                    tag = "vnmt.review.keepOriginal.${item.blockId.value}",
                    enabled = actionsEnabled,
                    onClick = onKeepOriginal,
                )
            }
        }
    }
}

@Composable
private fun FlagSummaryCard(
    countsByReason: Map<QaFlagReason, Int>,
    enabled: Boolean,
    onAcceptAllByFlag: (QaFlagReason) -> Unit,
) {
    val c = LocalVox.current
    VoxCard(
        Modifier
            .fillMaxWidth()
            .testTag("vnmt.review.flagSummary"),
    ) {
        VoxLabel(stringResource(R.string.epub_review_flag_summary_title))
        Spacer(Modifier.height(6.dp))
        countsByReason.entries.forEachIndexed { idx, (reason, count) ->
            if (idx > 0) VoxDivider()
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "${qaFlagLabel(reason)}: $count",
                    modifier = Modifier.weight(1f),
                    style = VoxType.body,
                    color = c.ink,
                )
                VoxCompactButton(
                    text = stringResource(R.string.epub_review_accept_all_flag, count),
                    tag = "vnmt.review.acceptAll.${reason.name}",
                    enabled = enabled,
                    onClick = { onAcceptAllByFlag(reason) },
                )
            }
        }
    }
}

@Composable
private fun FailedSummaryCard(
    countsByError: Map<String, Int>,
) {
    val c = LocalVox.current
    VoxCard(
        Modifier
            .fillMaxWidth()
            .testTag("vnmt.review.failedSummary"),
    ) {
        VoxLabel(stringResource(R.string.epub_review_failed_summary_title))
        Spacer(Modifier.height(6.dp))
        countsByError.entries.forEachIndexed { idx, (errorType, count) ->
            if (idx > 0) VoxDivider()
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "$errorType: $count",
                    style = VoxType.body,
                    color = c.error,
                )
            }
        }
    }
}

@Composable
private fun qaFlagLabel(flag: QaFlagReason): String = when (flag) {
    QaFlagReason.EMPTY_OR_TOO_SHORT -> stringResource(R.string.qa_flag_empty_short)
    QaFlagReason.SOURCE_SCRIPT_BLEED -> stringResource(R.string.qa_flag_script_bleed)
    QaFlagReason.NUMBER_MISMATCH -> stringResource(R.string.qa_flag_number_mismatch)
    QaFlagReason.BURMESE_REGISTER_MIX -> stringResource(R.string.qa_flag_register_mix)
    QaFlagReason.PLACEHOLDER_INTEGRITY -> stringResource(R.string.qa_flag_placeholder)
    QaFlagReason.REPETITION_LOOP -> stringResource(R.string.qa_flag_repetition_loop)
    QaFlagReason.NON_UNICODE_ZAWGYI -> stringResource(R.string.qa_flag_non_unicode_zawgyi)
    QaFlagReason.INLINE_MARKUP_DROPPED -> stringResource(R.string.qa_flag_inline_dropped)
    QaFlagReason.MARKER_REPAIRED -> stringResource(R.string.qa_flag_marker_repaired)
    QaFlagReason.COPY_THROUGH_AFTER_RETRY -> stringResource(R.string.qa_flag_copy_through_after_retry)
    QaFlagReason.GLOSSARY_TOKEN_DROPPED -> stringResource(R.string.qa_flag_glossary_dropped)
}

@Composable
private fun reviewAnnotatedText(text: String): AnnotatedString {
    val c = LocalVox.current
    return remember(text, c.primaryText, c.stone) {
        val segments = ReviewPlaceholderDisplay.tokenize(text)
        buildAnnotatedString {
            for (segment in segments) {
                when (segment) {
                    is ReviewDisplaySegment.Plain -> append(segment.text)
                    is ReviewDisplaySegment.Sentinel -> {
                        withStyle(
                            SpanStyle(
                                color = c.primaryText,
                                background = c.stone,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Medium,
                            ),
                        ) {
                            append(segment.label)
                        }
                    }
                }
            }
        }
    }
}
