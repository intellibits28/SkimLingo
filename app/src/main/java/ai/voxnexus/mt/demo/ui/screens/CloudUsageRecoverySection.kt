package ai.voxnexus.mt.demo.ui.screens

import ai.voxnexus.mt.demo.R
import ai.voxnexus.mt.demo.cloud.CloudFeedbackController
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
 * WP-09 usage + recovery section (H4/H5): provider-reported tokens
 * only, no cost; OUTCOME_UNKNOWN explicit discard, never auto-retry.
 */
@Composable
fun CloudUsageRecoverySection(
    controller: CloudFeedbackController,
    modifier: Modifier = Modifier,
) {
    val c = LocalVox.current
    var refresh by remember { mutableStateOf(0) }
    val summary = remember(refresh) { controller.usageSummary() }
    val unknown = remember(refresh) { controller.outcomeUnknown() }
    Column(
        modifier.testTag("vnmt.cloudUsageRecovery"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(stringResource(R.string.cloud_usage_title), color = c.ink)
        if (summary.requestsWithUsage == 0) {
            Text(
                stringResource(R.string.cloud_usage_none),
                color = c.muted,
            )
        } else {
            Text(
                stringResource(
                    R.string.cloud_usage_tokens,
                    summary.reportedInputTokens,
                    summary.reportedOutputTokens,
                ),
                color = c.muted,
            )
        }
        if (summary.requestsWithoutUsage > 0) {
            Text(
                stringResource(
                    R.string.cloud_usage_not_reported,
                    summary.requestsWithoutUsage,
                ),
                color = c.muted,
            )
        }
        if (unknown.isNotEmpty()) {
            Text(
                stringResource(R.string.cloud_recovery_title),
                color = c.ink,
            )
            Text(
                stringResource(R.string.cloud_recovery_warning),
                color = c.muted,
            )
            unknown.forEach { record ->
                Text(
                    stringResource(
                        R.string.cloud_recovery_item,
                        record.providerId,
                        record.modelId,
                    ),
                    color = c.muted,
                )
                VoxSecondaryButton(
                    text = stringResource(R.string.cloud_recovery_discard),
                    tag = "vnmt.cloudRecoveryDiscard",
                    onClick = {
                        controller.discard(record.requestId)
                        refresh++
                    },
                )
            }
        }
    }
}
