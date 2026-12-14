package ai.voxnexus.mt.demo.ui.screens

import ai.voxnexus.mt.demo.R
import ai.voxnexus.mt.demo.glossary.GlossaryCandidate
import ai.voxnexus.mt.demo.glossary.GlossaryEntry
import ai.voxnexus.mt.demo.ui.EpubUiState
import ai.voxnexus.mt.demo.ui.LanguagePair
import ai.voxnexus.mt.demo.ui.Languages
import ai.voxnexus.mt.demo.ui.components.VoxCard
import ai.voxnexus.mt.demo.ui.components.VoxCompactButton
import ai.voxnexus.mt.demo.ui.components.VoxDivider
import ai.voxnexus.mt.demo.ui.components.VoxLabel
import ai.voxnexus.mt.demo.ui.components.VoxPageHeader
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
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun EpubGlossaryScreen(
    epub: EpubUiState,
    pair: LanguagePair,
    textBusy: Boolean,
    onBack: () -> Unit,
    onSaveEntry: (id: String?, sourceTerm: String, targetTerm: String, caseSensitive: Boolean) -> Unit,
    onDeleteEntry: (id: String) -> Unit,
    onImportGlossary: () -> Unit = {},
    onExportGlossary: () -> Unit = {},
) {
    val c = LocalVox.current
    val editable = !epub.busy && !textBusy
    var editingId by rememberSaveable { mutableStateOf<String?>(null) }
    var sourceInput by rememberSaveable { mutableStateOf("") }
    var targetInput by rememberSaveable { mutableStateOf("") }
    var caseSensitive by rememberSaveable { mutableStateOf(false) }

    fun resetForm() {
        editingId = null
        sourceInput = ""
        targetInput = ""
        caseSensitive = false
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = VoxDimens.pageHorizontal)
            .testTag("vnmt.glossary.list"),
        contentPadding = PaddingValues(vertical = VoxDimens.pageVertical),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "header") {
            VoxPageHeader(
                title = stringResource(R.string.epub_glossary_title),
                backDescription = stringResource(R.string.back),
                onBack = onBack,
            )
            Spacer(Modifier.height(4.dp))
                Text(
                    text = stringResource(
                        R.string.epub_glossary_subtitle,
                        Languages.nativeName(pair.source),
                        Languages.nativeName(pair.target),
                    ),
                    style = VoxType.caption,
                    color = c.muted,
                )
                Spacer(Modifier.height(8.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    VoxCompactButton(
                        text = stringResource(R.string.epub_glossary_import),
                        tag = "vnmt.glossary.import",
                        enabled = editable,
                        onClick = onImportGlossary,
                    )
                    VoxCompactButton(
                        text = stringResource(R.string.epub_glossary_export),
                        tag = "vnmt.glossary.export",
                        enabled = editable && epub.glossaryEntries.isNotEmpty(),
                        onClick = onExportGlossary,
                    )
                }
                epub.glossaryStatus?.let { status ->
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = status.resolve(),
                        modifier = Modifier.testTag("vnmt.glossary.status"),
                        style = VoxType.caption,
                        color = c.primaryText,
                    )
                }
                epub.error?.let { err ->
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = err.resolve(),
                        modifier = Modifier.testTag("vnmt.glossary.error"),
                        style = VoxType.caption,
                        color = c.error,
                    )
                }
            }

        item(key = "editor") {
            VoxCard(Modifier.fillMaxWidth()) {
                VoxLabel(stringResource(R.string.epub_glossary_source_label))
                Spacer(Modifier.height(4.dp))
                OutlinedTextField(
                    value = sourceInput,
                    onValueChange = { sourceInput = it },
                    enabled = editable,
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("vnmt.glossary.sourceInput"),
                    textStyle = VoxType.body,
                )
                Spacer(Modifier.height(10.dp))
                VoxLabel(stringResource(R.string.epub_glossary_target_label))
                Spacer(Modifier.height(4.dp))
                OutlinedTextField(
                    value = targetInput,
                    onValueChange = { targetInput = it },
                    enabled = editable,
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("vnmt.glossary.targetInput"),
                    textStyle = VoxType.body,
                )
                Spacer(Modifier.height(6.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(enabled = editable) { caseSensitive = !caseSensitive },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(
                        checked = caseSensitive,
                        onCheckedChange = { caseSensitive = it },
                        enabled = editable,
                        modifier = Modifier.testTag("vnmt.glossary.caseSensitive"),
                    )
                    Text(
                        text = stringResource(R.string.epub_glossary_case_sensitive),
                        style = VoxType.body,
                        color = c.ink,
                    )
                }
                Spacer(Modifier.height(8.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val canSave = editable && sourceInput.isNotBlank() && targetInput.isNotBlank()
                    VoxCompactButton(
                        text = stringResource(
                            if (editingId != null) R.string.epub_glossary_update else R.string.epub_glossary_add,
                        ),
                        tag = "vnmt.glossary.save",
                        enabled = canSave,
                        onClick = {
                            onSaveEntry(editingId, sourceInput.trim(), targetInput.trim(), caseSensitive)
                            resetForm()
                        },
                    )
                    if (editingId != null) {
                        VoxCompactButton(
                            text = stringResource(R.string.epub_cancel),
                            tag = "vnmt.glossary.cancelEdit",
                            enabled = true,
                            onClick = { resetForm() },
                        )
                    }
                }
            }
        }

        if (epub.glossaryCandidates.isNotEmpty()) {
            item(key = "suggestions") {
                GlossaryCandidatesCard(
                    candidates = epub.glossaryCandidates,
                    enabled = editable,
                    onSelectCandidate = { candidate ->
                        editingId = null
                        sourceInput = candidate.term
                    },
                )
            }
        }

        if (epub.glossaryEntries.isEmpty()) {
            item(key = "empty") {
                VoxCard(Modifier.fillMaxWidth()) {
                    Text(
                        text = stringResource(R.string.epub_glossary_empty),
                        modifier = Modifier.testTag("vnmt.glossary.empty"),
                        style = VoxType.body,
                        color = c.muted,
                    )
                }
            }
        } else {
            items(epub.glossaryEntries, key = { it.id }) { entry ->
                GlossaryEntryCard(
                    entry = entry,
                    enabled = editable,
                    onEdit = {
                        editingId = entry.id
                        sourceInput = entry.sourceTerm
                        targetInput = entry.targetTerm
                        caseSensitive = entry.caseSensitive
                    },
                    onDelete = {
                        if (editingId == entry.id) resetForm()
                        onDeleteEntry(entry.id)
                    },
                )
            }
        }

        item(key = "bottomSpacer") {
            Spacer(Modifier.height(8.dp))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GlossaryCandidatesCard(
    candidates: List<GlossaryCandidate>,
    enabled: Boolean,
    onSelectCandidate: (GlossaryCandidate) -> Unit,
) {
    val c = LocalVox.current
    val shape = RoundedCornerShape(VoxDimens.buttonRadius)
    VoxCard(
        Modifier
            .fillMaxWidth()
            .testTag("vnmt.glossary.suggestions"),
    ) {
        VoxLabel(stringResource(R.string.epub_glossary_suggestions))
        Spacer(Modifier.height(8.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            candidates.forEachIndexed { idx, candidate ->
                Text(
                    text = "${candidate.term} (${candidate.count})",
                    style = VoxType.caption,
                    color = c.ink,
                    modifier = Modifier
                        .clip(shape)
                        .background(c.stone)
                        .border(VoxDimens.hairline, c.line, shape)
                        .clickable(enabled = enabled, role = Role.Button) { onSelectCandidate(candidate) }
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                        .testTag("vnmt.glossary.candidate.$idx"),
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GlossaryEntryCard(
    entry: GlossaryEntry,
    enabled: Boolean,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    val c = LocalVox.current
    VoxCard(
        Modifier
            .fillMaxWidth()
            .testTag("vnmt.glossary.item.${entry.id}"),
    ) {
        Text(text = entry.sourceTerm, style = VoxType.body, color = c.ink)
        Spacer(Modifier.height(4.dp))
        VoxDivider()
        Spacer(Modifier.height(4.dp))
        Text(text = entry.targetTerm, style = VoxType.body, color = c.primaryText)
        if (entry.caseSensitive) {
            Spacer(Modifier.height(4.dp))
            Text(
                text = stringResource(R.string.epub_glossary_case_sensitive),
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
                text = stringResource(R.string.epub_review_edit),
                tag = "vnmt.glossary.edit.${entry.id}",
                enabled = enabled,
                onClick = onEdit,
            )
            VoxCompactButton(
                text = stringResource(R.string.epub_glossary_delete),
                tag = "vnmt.glossary.delete.${entry.id}",
                enabled = enabled,
                onClick = onDelete,
            )
        }
    }
}
