package ai.voxnexus.mt.demo.ui.screens

import ai.voxnexus.mt.demo.R
import ai.voxnexus.mt.demo.ui.Languages
import ai.voxnexus.mt.demo.ui.LanguagePair
import ai.voxnexus.mt.demo.ui.LanguagePair.Side
import ai.voxnexus.mt.demo.ui.components.VoxLabel
import ai.voxnexus.mt.demo.ui.components.VoxPageHeader
import ai.voxnexus.mt.demo.ui.theme.LocalVox
import ai.voxnexus.mt.demo.ui.theme.VoxDimens
import ai.voxnexus.mt.demo.ui.theme.VoxType
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Icon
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

/** Full-screen language list for one side, with search. */
@Composable
fun LanguagePickerScreen(
    side: Side,
    languages: List<String>,
    selected: String,
    other: String,
    onPick: (String) -> Unit,
    onBack: () -> Unit,
) {
    val c = LocalVox.current
    val searchLabel = stringResource(R.string.search_languages)
    var query by rememberSaveable { mutableStateOf("") }
    val sorted = remember(languages) { Languages.sorted(languages) }
    val shown = sorted.filter { Languages.matches(it, query) }

    Column(
        Modifier
            .fillMaxSize()
            .padding(horizontal = VoxDimens.pageHorizontal, vertical = VoxDimens.pageVertical),
    ) {
        VoxPageHeader(
            stringResource(if (side == Side.SOURCE) R.string.pick_source else R.string.pick_target),
            stringResource(R.string.back),
            onBack,
        )

        // search
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clip(RoundedCornerShape(VoxDimens.buttonRadius))
                .background(c.card)
                .border(VoxDimens.hairline, c.line, RoundedCornerShape(VoxDimens.buttonRadius))
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Outlined.Search, null, Modifier.size(20.dp), tint = c.muted)
            Spacer(Modifier.width(10.dp))
            BasicTextField(
                value = query,
                onValueChange = { query = it },
                singleLine = true,
                modifier = Modifier
                    .weight(1f)
                    .semantics { contentDescription = searchLabel }
                    .testTag("vnmt.search"),
                textStyle = VoxType.body.copy(color = c.ink),
                cursorBrush = SolidColor(c.primary),
                decorationBox = { inner ->
                    if (query.isEmpty()) Text(stringResource(R.string.search_languages), style = VoxType.body, color = c.muted)
                    inner()
                },
            )
        }
        Spacer(Modifier.height(VoxDimens.gap))

        Column(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .clip(RoundedCornerShape(VoxDimens.cardRadius))
                .background(c.card)
                .border(VoxDimens.hairline, c.line, RoundedCornerShape(VoxDimens.cardRadius))
                .padding(8.dp),
        ) {
            VoxLabel(
                pluralStringResource(R.plurals.language_count, languages.size, languages.size),
                Modifier.padding(start = 12.dp, top = 8.dp, bottom = 8.dp),
            )
            LazyColumn(Modifier.fillMaxSize()) {
                items(shown, key = { it }) { code ->
                    val canSwap = side != Side.SOURCE || selected in LanguagePair.TARGET_LANGUAGES
                    LanguageRow(code, code == selected, code == other && canSwap, enabled = code != other || canSwap) {
                        onPick(code)
                    }
                }
            }
        }
    }
}

@Composable
private fun LanguageRow(code: String, selected: Boolean, isOther: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val c = LocalVox.current
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = VoxDimens.pickerRow)
            .clip(RoundedCornerShape(VoxDimens.buttonRadius))
            .background(if (selected) c.soft else c.card)
            .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .testTag("vnmt.lang.$code"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(Languages.nativeName(code), style = VoxType.language, color = if (selected) c.primaryText else c.ink)
            val local = Languages.localName(code)
            val sub = if (isOther) stringResource(R.string.other_side, local) else local
            Text(sub, style = VoxType.caption, color = c.muted)
        }
        if (selected) {
            Icon(Icons.Outlined.Check, null, Modifier.size(18.dp), tint = c.primaryText)
        }
    }
}
