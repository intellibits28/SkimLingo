package ai.voxnexus.mt.demo.ui.screens

import ai.voxnexus.mt.demo.BuildConfig
import ai.voxnexus.mt.demo.R
import ai.voxnexus.mt.demo.engine.ModelState
import ai.voxnexus.mt.demo.model.PreparedModel
import ai.voxnexus.mt.demo.ui.Languages
import ai.voxnexus.mt.demo.ui.Links
import ai.voxnexus.mt.demo.ui.components.VoxCard
import ai.voxnexus.mt.demo.ui.components.VoxDivider
import ai.voxnexus.mt.demo.ui.components.VoxLinkText
import ai.voxnexus.mt.demo.ui.components.VoxPageHeader
import ai.voxnexus.mt.demo.ui.theme.LocalVox
import ai.voxnexus.mt.demo.ui.theme.VoxDimens
import ai.voxnexus.mt.demo.ui.theme.VoxType
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp

@Composable
fun AboutScreen(
    model: ModelState,
    onImport: () -> Unit,
    onLicenses: () -> Unit,
    onBack: () -> Unit,
) {
    val c = LocalVox.current
    Column(
        Modifier
            .fillMaxSize()
            .padding(horizontal = VoxDimens.pageHorizontal, vertical = VoxDimens.pageVertical)
            .testTag("vnmt.aboutPage"),
    ) {
        VoxPageHeader(stringResource(R.string.about), stringResource(R.string.back), onBack)
        Column(
            Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState()),
        ) {
            Image(
                painterResource(R.drawable.skimlingo_icon),
                null,
                Modifier.padding(top = 8.dp, bottom = 16.dp).size(48.dp),
            )
            Text(stringResource(R.string.about_title), style = VoxType.title, color = c.ink)
            Text(stringResource(R.string.about_subtitle), Modifier.padding(bottom = 16.dp), style = VoxType.subtitle, color = c.muted)

            Section(stringResource(R.string.about_engine))
            VoxCard(Modifier.fillMaxWidth(), padding = 0.dp) {
                val rows = buildList {
                    add(stringResource(R.string.about_app_version) to BuildConfig.VERSION_NAME)
                    if (model is ModelState.Ready) {
                        val i = model.info
                        add(stringResource(R.string.about_engine_version) to "voxnexus-mt ${i.engineVersion}")
                        add(stringResource(R.string.about_model) to i.modelName)
                        add(stringResource(R.string.about_model_size) to stringResource(R.string.unit_mb, (i.modelBytes shr 20).toInt()))
                        add(
                            stringResource(R.string.about_model_source) to stringResource(
                                when (i.modelSource) {
                                    PreparedModel.Source.BUNDLED -> R.string.about_source_bundled
                                    PreparedModel.Source.IMPORTED -> R.string.about_source_imported
                                    PreparedModel.Source.PUSHED -> R.string.about_source_pushed
                                }
                            )
                        )
                        add(stringResource(R.string.about_cpu) to i.cpuVariant)
                        add(stringResource(R.string.about_languages) to i.languages.size.toString())
                        add(stringResource(R.string.about_load_time) to stringResource(R.string.unit_ms, (i.copyMs + i.initMs).toInt()))
                    } else {
                        add(stringResource(R.string.about_model) to stringResource(R.string.status_no_model))
                    }
                }
                rows.forEachIndexed { idx, (k, v) ->
                    if (idx > 0) VoxDivider(Modifier.padding(horizontal = VoxDimens.cardPadding))
                    InfoRow(k, v)
                }
            }

            Spacer(Modifier.height(VoxDimens.gap))
            VoxCard(Modifier.fillMaxWidth(), padding = 0.dp) {
                ActionRow(stringResource(R.string.about_import), "vnmt.aboutImport", onImport)
                VoxDivider(Modifier.padding(horizontal = VoxDimens.cardPadding))
                VoxLinkText(
                    stringResource(R.string.model_download_reference, Links.MODEL_URL),
                    Links.MODEL_URL,
                    style = VoxType.caption,
                    color = c.muted,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = VoxDimens.cardPadding, vertical = 12.dp)
                        .testTag("vnmt.aboutModelUrl"),
                    url = Links.MODEL_URL,
                )
                VoxDivider(Modifier.padding(horizontal = VoxDimens.cardPadding))
                ActionRow(stringResource(R.string.licenses), "vnmt.licenses", onLicenses)
            }


            Spacer(Modifier.height(VoxDimens.gap))
            Section(stringResource(R.string.about_privacy))
            VoxCard(Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.privacy_summary), Modifier.testTag("vnmt.privacy"), style = VoxType.body, color = c.ink)
            }

            Spacer(Modifier.height(VoxDimens.gap))
            Section(stringResource(R.string.about_model_terms))
            VoxCard(Modifier.fillMaxWidth()) {
                VoxLinkText(
                    stringResource(R.string.model_license, Links.MODEL_LICENSE),
                    Links.MODEL_LICENSE,
                    style = VoxType.body,
                    color = c.ink,
                    modifier = Modifier.testTag("vnmt.modelLicense"),
                )
                Spacer(Modifier.height(10.dp))
                // the Gemma notice is kept verbatim in English in every locale
                VoxLinkText(stringResource(R.string.gemma_notice), Links.GEMMA_TERMS, style = VoxType.body, color = c.ink)
                Spacer(Modifier.height(10.dp))
                VoxLinkText(
                    stringResource(R.string.gemma_policy, Links.GEMMA_POLICY),
                    Links.GEMMA_POLICY,
                    style = VoxType.body,
                    color = c.ink,
                )
                Spacer(Modifier.height(10.dp))
                Text(stringResource(R.string.license_code), style = VoxType.caption, color = c.muted)
            }

            Text(
                stringResource(R.string.about_motto),
                Modifier
                    .fillMaxWidth()
                    .padding(vertical = 20.dp),
                style = VoxType.caption,
                color = c.muted,
                textAlign = TextAlign.Center,
            )
            Text(
                "Powered by VoxNexus",
                Modifier.fillMaxWidth().padding(bottom = 16.dp),
                style = VoxType.caption,
                color = c.muted,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun Section(text: String) {
    Text(
        text,
        Modifier.padding(start = 4.dp, bottom = 8.dp),
        style = VoxType.section,
        color = LocalVox.current.muted,
    )
}

@Composable
private fun InfoRow(key: String, value: String) {
    val c = LocalVox.current
    Layout(
        content = {
            Text(key, style = VoxType.body, color = c.ink)
            Text(value, style = VoxType.body, color = c.muted, textAlign = TextAlign.End)
        },
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .padding(horizontal = VoxDimens.cardPadding, vertical = 10.dp),
    ) { (k, v), constraints ->
        // key and value on one line when they fit; otherwise the value goes below the key, still at the end (a long
        // key used to squeeze the value into a column of single letters)
        val width = constraints.maxWidth
        val gap = 16.dp.roundToPx()
        val oneLine = k.maxIntrinsicWidth(Constraints.Infinity) + gap + v.maxIntrinsicWidth(Constraints.Infinity) <= width
        val keyPlaceable = k.measure(Constraints(maxWidth = width))
        val valuePlaceable = v.measure(Constraints(maxWidth = width))
        if (oneLine) {
            val height = maxOf(keyPlaceable.height, valuePlaceable.height, constraints.minHeight)
            layout(width, height) {
                keyPlaceable.placeRelative(0, (height - keyPlaceable.height) / 2)
                valuePlaceable.placeRelative(width - valuePlaceable.width, (height - valuePlaceable.height) / 2)
            }
        } else {
            val space = 2.dp.roundToPx()
            val content = keyPlaceable.height + space + valuePlaceable.height
            val height = maxOf(content, constraints.minHeight)
            val top = (height - content) / 2
            layout(width, height) {
                keyPlaceable.placeRelative(0, top)
                valuePlaceable.placeRelative(width - valuePlaceable.width, top + keyPlaceable.height + space)
            }
        }
    }
}

@Composable
private fun ActionRow(text: String, tag: String, onClick: () -> Unit) {
    val c = LocalVox.current
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = VoxDimens.cardPadding, vertical = 10.dp)
            .testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, Modifier.weight(1f), style = VoxType.body, color = c.primaryText)
        Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, Modifier.size(18.dp), tint = c.muted)
    }
}
