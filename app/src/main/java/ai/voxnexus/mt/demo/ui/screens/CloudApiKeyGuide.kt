package ai.voxnexus.mt.demo.ui.screens

import ai.voxnexus.mt.demo.R
import ai.voxnexus.mt.demo.cloud.CloudProviderType
import ai.voxnexus.mt.demo.ui.Links
import ai.voxnexus.mt.demo.ui.components.VoxCard
import ai.voxnexus.mt.demo.ui.components.VoxPrimaryButton
import ai.voxnexus.mt.demo.ui.theme.LocalVox
import ai.voxnexus.mt.demo.ui.theme.VoxDimens
import ai.voxnexus.mt.demo.ui.theme.VoxType
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/**
 * Normalizes pasted or typed API key drafts without altering valid key
 * characters or logging/exposing secrets: removes line breaks, outer
 * whitespace, accidental wrapping quotes, and any leading `Bearer ` prefix.
 */
object CloudApiKeyInputSanitizer {
    fun sanitize(raw: String): String {
        var cleaned = raw.replace("\r", "").replace("\n", "").trim()
        cleaned = stripMatchingQuotes(cleaned)
        if (cleaned.regionMatches(0, BEARER_PREFIX, 0, BEARER_PREFIX.length, ignoreCase = true)) {
            cleaned = cleaned.substring(BEARER_PREFIX.length).trim()
            cleaned = stripMatchingQuotes(cleaned)
        }
        return cleaned
    }

    private fun stripMatchingQuotes(text: String): String {
        var current = text.trim()
        while (current.length >= 2) {
            val first = current.first()
            val last = current.last()
            if ((first == '"' && last == '"') || (first == '\'' && last == '\'')) {
                current = current.substring(1, current.length - 1).trim()
            } else {
                break
            }
        }
        return current
    }

    private const val BEARER_PREFIX = "Bearer "
}

data class CloudApiKeyGuideSpec(
    val type: CloudProviderType,
    val consoleHost: String?,
    val consoleUrl: String?,
)

fun cloudApiKeyGuideSpec(type: CloudProviderType): CloudApiKeyGuideSpec = when (type) {
    CloudProviderType.GEMINI -> CloudApiKeyGuideSpec(
        type = type,
        consoleHost = Links.GEMINI_API_KEY,
        consoleUrl = Links.GEMINI_API_KEY_URL,
    )
    CloudProviderType.OPENAI -> CloudApiKeyGuideSpec(
        type = type,
        consoleHost = Links.OPENAI_API_KEY,
        consoleUrl = Links.OPENAI_API_KEY_URL,
    )
    CloudProviderType.OPENROUTER -> CloudApiKeyGuideSpec(
        type = type,
        consoleHost = Links.OPENROUTER_API_KEY,
        consoleUrl = Links.OPENROUTER_API_KEY_URL,
    )
    CloudProviderType.CUSTOM -> CloudApiKeyGuideSpec(
        type = type,
        consoleHost = null,
        consoleUrl = null,
    )
}

/**
 * BYOK onboarding bottom sheet opened from "Don't have an API key? Get one."
 * Uses system browser links only (no in-app WebView) with a safe fallback when
 * no browser is available on the device.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ApiKeyGuideBottomSheet(
    initialType: CloudProviderType,
    onDismiss: () -> Unit,
) {
    val c = LocalVox.current
    val uriHandler = LocalUriHandler.current
    var selectedType by remember(initialType) { mutableStateOf(initialType) }
    var openErrorUrl by remember(selectedType) { mutableStateOf<String?>(null) }

    val spec = remember(selectedType) { cloudApiKeyGuideSpec(selectedType) }
    val stepsText = when (selectedType) {
        CloudProviderType.GEMINI -> stringResource(R.string.cloud_byok_gemini_steps)
        CloudProviderType.OPENAI -> stringResource(R.string.cloud_byok_openai_steps)
        CloudProviderType.OPENROUTER -> stringResource(R.string.cloud_byok_openrouter_steps)
        CloudProviderType.CUSTOM -> stringResource(R.string.cloud_byok_custom_steps)
    }
    val billingText = when (selectedType) {
        CloudProviderType.GEMINI -> stringResource(R.string.cloud_byok_gemini_billing)
        CloudProviderType.OPENAI -> stringResource(R.string.cloud_byok_openai_billing)
        CloudProviderType.OPENROUTER -> stringResource(R.string.cloud_byok_openrouter_billing)
        CloudProviderType.CUSTOM -> stringResource(R.string.cloud_byok_custom_billing)
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = c.paper,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp)
                .testTag("vnmt.cloudApiKeyGuideSheet"),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = stringResource(R.string.cloud_byok_guide_title),
                style = VoxType.language,
                color = c.ink,
            )
            Text(
                text = stringResource(R.string.cloud_byok_guide_subtitle),
                style = VoxType.caption,
                color = c.muted,
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                CloudProviderType.entries.forEach { type ->
                    val selected = selectedType == type
                    val shape = RoundedCornerShape(18.dp)
                    Box(
                        modifier = Modifier
                            .heightIn(min = 38.dp)
                            .clip(shape)
                            .background(if (selected) c.soft else c.card)
                            .border(
                                width = VoxDimens.hairline,
                                color = if (selected) c.primaryText else c.line,
                                shape = shape,
                            )
                            .clickable(role = Role.Button) { selectedType = type }
                            .padding(horizontal = 14.dp, vertical = 8.dp)
                            .testTag("vnmt.cloudGuideType.${type.defaultProviderId}"),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = if (selected) "\u2713 ${type.defaultDisplayName}" else type.defaultDisplayName,
                            style = VoxType.caption,
                            color = if (selected) c.primaryText else c.ink,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Visible,
                        )
                    }
                }
            }

            VoxCard(
                modifier = Modifier.fillMaxWidth(),
                padding = 14.dp,
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = stepsText,
                        style = VoxType.body,
                        color = c.ink,
                        modifier = Modifier.testTag("vnmt.cloudGuideSteps"),
                    )
                    Text(
                        text = billingText,
                        style = VoxType.caption,
                        color = c.muted,
                        modifier = Modifier.testTag("vnmt.cloudGuideBilling"),
                    )
                    val consoleUrl = spec.consoleUrl
                    val consoleHost = spec.consoleHost
                    if (consoleUrl != null && consoleHost != null) {
                        Text(
                            text = consoleHost,
                            style = VoxType.caption,
                            color = c.primaryText,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.testTag("vnmt.cloudGuideHost"),
                        )
                        VoxPrimaryButton(
                            text = stringResource(R.string.cloud_byok_open_console, selectedType.defaultDisplayName),
                            tag = "vnmt.cloudGuideOpenConsole",
                            onClick = {
                                openErrorUrl = null
                                val opened = runCatching { uriHandler.openUri(consoleUrl) }.isSuccess
                                if (!opened) {
                                    openErrorUrl = consoleUrl
                                }
                            },
                        )
                    }
                    openErrorUrl?.let { url ->
                        Text(
                            text = stringResource(R.string.cloud_byok_open_browser_fallback, url),
                            style = VoxType.caption,
                            color = c.error,
                            modifier = Modifier.testTag("vnmt.cloudGuideOpenFallback"),
                        )
                    }
                }
            }

            Text(
                text = stringResource(R.string.cloud_byok_consent_reminder),
                style = VoxType.caption,
                color = c.muted,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag("vnmt.cloudGuideClose"),
                ) {
                    Text(
                        text = stringResource(R.string.cloud_byok_close),
                        color = c.primaryText,
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}
