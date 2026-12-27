package ai.voxnexus.mt.demo.ui.screens

import ai.voxnexus.mt.demo.R
import ai.voxnexus.mt.demo.cloud.CloudConfig
import ai.voxnexus.mt.demo.cloud.ConsentRecord
import ai.voxnexus.mt.demo.cloud.ConsentStore
import ai.voxnexus.mt.demo.ui.components.VoxCard
import ai.voxnexus.mt.demo.ui.components.VoxPrimaryButton
import ai.voxnexus.mt.demo.ui.components.VoxSecondaryButton
import ai.voxnexus.mt.demo.ui.theme.LocalVox
import ai.voxnexus.mt.demo.ui.theme.VoxType
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/**
 * WP-09 consent section (H1/H2): compact status + Revoke when already
 * granted for the exact provider/model/endpoint/key marker; full disclosure
 * + explicit grant CTA otherwise.
 */
@Composable
fun CloudConsentSection(
    consentStore: ConsentStore,
    config: CloudConfig?,
    credentialMarker: Long,
    modifier: Modifier = Modifier,
    hasKey: Boolean = true,
) {
    val c = LocalVox.current
    val canGrant = config != null && hasKey
    var consented by remember(config, credentialMarker, hasKey) {
        mutableStateOf(
            canGrant && consentStore.isConsented(config!!, credentialMarker),
        )
    }
    VoxCard(
        modifier = modifier
            .fillMaxWidth()
            .testTag("vnmt.cloudConsent"),
        padding = if (canGrant && consented) 14.dp else 16.dp,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (canGrant && consented) {
                val activeConfig = config!!
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.cloud_consent_granted),
                            style = VoxType.body,
                            color = c.primaryText,
                        )
                        Text(
                            text = "${activeConfig.providerId.value} / ${activeConfig.modelId.value}",
                            style = VoxType.caption,
                            color = c.ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = activeConfig.endpoint.value,
                            style = VoxType.caption,
                            color = c.muted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                VoxSecondaryButton(
                    text = stringResource(R.string.cloud_consent_revoke),
                    tag = "vnmt.cloudConsentRevoke",
                    onClick = {
                        consentStore.revoke()
                        consented = false
                    },
                )
            } else {
                Text(
                    text = stringResource(R.string.cloud_consent_title),
                    style = VoxType.section,
                    color = c.ink,
                )
                Text(
                    text = stringResource(R.string.cloud_consent_disclosure),
                    style = VoxType.caption,
                    color = c.muted,
                )
                if (config != null) {
                    Text(
                        text = stringResource(
                            R.string.cloud_consent_saved_target,
                            config.providerId.value,
                            config.modelId.value,
                            config.endpoint.value,
                        ),
                        style = VoxType.caption,
                        color = c.muted,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (!canGrant) {
                    Text(
                        text = stringResource(R.string.cloud_consent_needs_setup),
                        style = VoxType.caption,
                        color = c.muted,
                    )
                } else {
                    val activeConfig = config!!
                    VoxPrimaryButton(
                        text = stringResource(R.string.cloud_consent_grant),
                        tag = "vnmt.cloudConsentGrant",
                        onClick = {
                            consentStore.grant(
                                ConsentRecord(
                                    activeConfig.providerId.value,
                                    activeConfig.modelId.value,
                                    activeConfig.endpoint.identityHash,
                                    credentialMarker,
                                ),
                            )
                            consented = true
                        },
                    )
                }
            }
        }
    }
}
