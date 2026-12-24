package ai.voxnexus.mt.demo.ui.screens

import ai.voxnexus.mt.demo.R
import ai.voxnexus.mt.demo.cloud.CloudConfig
import ai.voxnexus.mt.demo.cloud.ConsentRecord
import ai.voxnexus.mt.demo.cloud.ConsentStore
import ai.voxnexus.mt.demo.ui.components.VoxPrimaryButton
import ai.voxnexus.mt.demo.ui.components.VoxSecondaryButton
import ai.voxnexus.mt.demo.ui.theme.LocalVox
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

/**
 * WP-09 consent section (H1/H2): owner-approved disclosure copy,
 * grant/revoke for the current provider/model/endpoint/key marker.
 */
@Composable
fun CloudConsentSection(
    consentStore: ConsentStore,
    config: CloudConfig?,
    credentialMarker: Long,
    modifier: Modifier = Modifier,
) {
    val c = LocalVox.current
    var consented by remember(config, credentialMarker) {
        mutableStateOf(
            config != null &&
                consentStore.isConsented(config, credentialMarker),
        )
    }
    Column(
        modifier.testTag("vnmt.cloudConsent"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            stringResource(R.string.cloud_consent_title),
            color = c.ink,
        )
        Text(
            stringResource(R.string.cloud_consent_disclosure),
            color = c.muted,
        )
        if (config != null) {
            Text(
                stringResource(
                    R.string.cloud_consent_saved_target,
                    config.providerId.value,
                    config.modelId.value,
                    config.endpoint.value,
                ),
                color = c.muted,
            )
        }
        if (config == null) {
            Text(
                stringResource(R.string.cloud_consent_needs_setup),
                color = c.muted,
            )
        } else if (consented) {
            Text(
                stringResource(R.string.cloud_consent_granted),
                color = c.primaryText,
            )
            VoxSecondaryButton(
                text = stringResource(R.string.cloud_consent_revoke),
                tag = "vnmt.cloudConsentRevoke",
                onClick = {
                    consentStore.revoke()
                    consented = false
                },
            )
        } else {
            VoxPrimaryButton(
                text = stringResource(R.string.cloud_consent_grant),
                tag = "vnmt.cloudConsentGrant",
                onClick = {
                    consentStore.grant(
                        ConsentRecord(
                            config.providerId.value,
                            config.modelId.value,
                            config.endpoint.identityHash,
                            credentialMarker,
                        ),
                    )
                    consented = true
                },
            )
        }
    }
}
