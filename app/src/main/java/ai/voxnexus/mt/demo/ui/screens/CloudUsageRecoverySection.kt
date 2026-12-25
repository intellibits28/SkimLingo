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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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
    val scope = rememberCoroutineScope()
    var refresh by remember { mutableStateOf(0) }
    var discardingId by remember { mutableStateOf<String?>(null) }
    var discardFailed by remember { mutableStateOf(false) }
    val summary = remember(controller, refresh) {
        controller.usageSummary()
    }
    val unknown = remember(controller, refresh) {
        controller.outcomeUnknown()
    }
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
            // Cloud Reliability: English copy until values-my is
            // scoped; theme color readable in light and dark.
            Text(
                text = "These requests are never retried " +
                    "automatically. Discard them here, or retry " +
                    "explicitly from the book screen after a " +
                    "short paced wait.",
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
                    enabled = discardingId == null,
                    onClick = {
                        discardingId = record.requestId
                        discardFailed = false
                        scope.launch {
                            try {
                                val discarded =
                                    withContext(Dispatchers.IO) {
                                        controller.discard(record.requestId)
                                    }
                                if (discarded) {
                                    refresh++
                                } else {
                                    discardFailed = true
                                }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                discardFailed = true
                            } finally {
                                discardingId = null
                            }
                        }
                    },
                )
            }
            if (discardFailed) {
                Text(
                    stringResource(
                        R.string.cloud_recovery_discard_failed,
                    ),
                    color = c.muted,
                )
            }
        }
    }
}
