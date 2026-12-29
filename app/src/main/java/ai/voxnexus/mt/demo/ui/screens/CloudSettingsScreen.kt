package ai.voxnexus.mt.demo.ui.screens

import ai.voxnexus.mt.demo.R
import ai.voxnexus.mt.demo.cloud.ApiKeyEditAction
import ai.voxnexus.mt.demo.cloud.CloudBookDispatchFactory
import ai.voxnexus.mt.demo.cloud.CloudConfig
import ai.voxnexus.mt.demo.cloud.CloudFeedbackController
import ai.voxnexus.mt.demo.cloud.CloudProviderProfile
import ai.voxnexus.mt.demo.cloud.CloudProviderType
import ai.voxnexus.mt.demo.cloud.CloudRequestDatabase
import ai.voxnexus.mt.demo.cloud.CloudRequestStore
import ai.voxnexus.mt.demo.cloud.CloudSettingsController
import ai.voxnexus.mt.demo.cloud.ConnectionCheckResult
import ai.voxnexus.mt.demo.cloud.ConnectionStatus
import ai.voxnexus.mt.demo.cloud.ModelFetchResult
import ai.voxnexus.mt.demo.cloud.ProviderCardUiState
import ai.voxnexus.mt.demo.cloud.SecretScrubber
import ai.voxnexus.mt.demo.cloud.SharedPreferencesConsentStore
import ai.voxnexus.mt.demo.cloud.StoredSecretMeta
import ai.voxnexus.mt.demo.cloud.resolveApiKeyEditAction
import ai.voxnexus.mt.demo.ui.components.VoxCard
import ai.voxnexus.mt.demo.ui.components.VoxPageHeader
import ai.voxnexus.mt.demo.ui.components.VoxPrimaryButton
import ai.voxnexus.mt.demo.ui.components.VoxSecondaryButton
import ai.voxnexus.mt.demo.ui.theme.LocalVox
import ai.voxnexus.mt.demo.ui.theme.VoxDimens
import ai.voxnexus.mt.demo.ui.theme.VoxType
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class DialogSessionState(
    val profile: CloudProviderProfile,
    val secretMeta: StoredSecretMeta,
    val isCreating: Boolean,
    val sessionId: Int,
)

private data class TestedDraftSignature(
    val type: CloudProviderType,
    val endpoint: String,
    val modelId: String,
    val apiKeyDraft: String,
    val clearKeyRequested: Boolean,
)

/**
 * Cloud Settings: Ronin-aligned masked provider cards, blank-on-edit modal
 * wizard, bottom-sheet model browser, compact Cloud consent/revoke,
 * persisted last-ping latency, and usage/recovery reporting. Raw API keys
 * are never loaded into UI state.
 */
@Composable
fun CloudSettingsScreen(
    controller: CloudSettingsController,
    onBack: () -> Unit,
    onPing: (suspend (CloudProviderProfile, CharArray?, Boolean) -> ConnectionCheckResult)? = null,
    loadUsageSection: Boolean = true,
) {
    val c = LocalVox.current
    val context = LocalContext.current
    val consentStore = remember(context) { SharedPreferencesConsentStore(context) }
    val scope = rememberCoroutineScope()
    val executePing: suspend (CloudProviderProfile, CharArray?, Boolean) -> ConnectionCheckResult =
        { profile, draftKey, clearReq ->
            onPing?.invoke(profile, draftKey, clearReq) ?: withContext(Dispatchers.IO) {
                CloudBookDispatchFactory(context).ping(
                    profile = profile,
                    transientDraftKey = draftKey,
                    clearKeyRequested = clearReq,
                )
            }
        }

    var cards by remember { mutableStateOf(controller.profiles()) }
    var savedConfig by remember { mutableStateOf<CloudConfig?>(controller.currentConfig()) }
    var credentialMarker by remember {
        mutableStateOf(
            controller.credentialMarker(
                cards.firstOrNull { it.isActive }?.profile?.id ?: savedConfig?.providerId?.value,
            ),
        )
    }
    var connectionStatus by remember { mutableStateOf(ConnectionStatus.IDLE) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var dialogSession by remember { mutableStateOf<DialogSessionState?>(null) }
    var nextSessionId by remember { mutableIntStateOf(1) }
    var showClearClipboardAction by remember { mutableStateOf(false) }
    var guideInitialType by remember { mutableStateOf<CloudProviderType?>(null) }

    fun refreshState(clearStatus: Boolean = false) {
        val updatedCards = controller.profiles()
        val active = updatedCards.firstOrNull { it.isActive } ?: updatedCards.firstOrNull()
        cards = updatedCards
        savedConfig = controller.currentConfig()
        credentialMarker = controller.credentialMarker(
            active?.profile?.id ?: savedConfig?.providerId?.value,
        )
        if (clearStatus) {
            connectionStatus = ConnectionStatus.IDLE
            statusMessage = null
            showClearClipboardAction = false
        }
    }

    val activeCard = cards.firstOrNull { it.isActive } ?: cards.firstOrNull()

    LaunchedEffect(controller) {
        val changed = withContext(Dispatchers.IO) {
            controller.migrateLegacyIfNeeded()
        }
        if (changed) {
            refreshState(clearStatus = false)
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(
                horizontal = VoxDimens.pageHorizontal,
                vertical = VoxDimens.pageVertical,
            )
            .testTag("vnmt.cloudSettingsScreen"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        VoxPageHeader(
            title = stringResource(R.string.cloud_settings),
            backDescription = stringResource(R.string.back),
            onBack = onBack,
        )

        // Single-line provider chips without clipping or wrap.
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            CloudProviderType.entries.forEach { type ->
                val selected = activeCard?.profile?.type == type
                ProviderPresetChip(
                    label = if (selected) "\u2713 ${type.defaultDisplayName}" else type.defaultDisplayName,
                    selected = selected,
                    tag = "vnmt.cloudProvider.${type.defaultProviderId}",
                    onClick = {
                        val existing = cards.firstOrNull { it.profile.type == type }
                        if (existing != null) {
                            controller.selectActiveProfile(existing.profile.id)
                            refreshState(clearStatus = true)
                        } else {
                            dialogSession = DialogSessionState(
                                profile = controller.newProfileTemplate(type),
                                secretMeta = StoredSecretMeta.unconfigured(),
                                isCreating = true,
                                sessionId = nextSessionId++,
                            )
                        }
                    },
                )
            }
        }

        if (activeCard != null) {
            if (cards.size > 1) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    cards.forEach { card ->
                        ProviderPresetChip(
                            label = if (card.isActive) "\u2713 ${card.profile.displayName}" else card.profile.displayName,
                            selected = card.isActive,
                            tag = "vnmt.cloudProfile.${card.profile.id}",
                            onClick = {
                                controller.selectActiveProfile(card.profile.id)
                                refreshState(clearStatus = true)
                            },
                        )
                    }
                }
            }

            VoxCard(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("vnmt.cloudProviderCard"),
                padding = 16.dp,
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = activeCard.profile.displayName,
                            style = VoxType.language,
                            color = c.ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = activeCard.profile.type.defaultDisplayName,
                            style = VoxType.caption,
                            color = c.primaryText,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                    Text(
                        text = "Model: ${activeCard.profile.modelId.ifBlank { "not set" }}",
                        style = VoxType.caption,
                        color = c.ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = activeCard.profile.endpoint,
                        style = VoxType.caption,
                        color = c.muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    // Non-selectable masked status only; no copy button, no SelectionContainer, no TextField.
                    Text(
                        text = activeCard.apiKeyStatusLabel,
                        style = VoxType.body,
                        color = if (activeCard.secretMeta.isConfigured) c.primaryText else c.muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("vnmt.cloudApiKeyStatus"),
                    )

                    if (!activeCard.secretMeta.isConfigured) {
                        TextButton(
                            onClick = { guideInitialType = activeCard.profile.type },
                            modifier = Modifier.testTag("vnmt.cloudCardGetApiKey"),
                        ) {
                            Text(
                                text = stringResource(R.string.cloud_byok_get_key_cta),
                                style = VoxType.caption,
                                color = c.primaryText,
                            )
                        }
                    }

                    val savedLatencyMs = activeCard.lastPingLatencyMs
                    if (savedLatencyMs != null &&
                        connectionStatus != ConnectionStatus.FAILED &&
                        connectionStatus != ConnectionStatus.CHECKING
                    ) {
                        Text(
                            text = stringResource(R.string.cloud_last_ping_ms, savedLatencyMs),
                            style = VoxType.caption,
                            color = c.primaryText,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.testTag("vnmt.cloudLastPing"),
                        )
                    }

                    if (connectionStatus != ConnectionStatus.IDLE || statusMessage != null) {
                        val connText = statusMessage ?: when (connectionStatus) {
                            ConnectionStatus.CHECKING -> "Checking connection..."
                            ConnectionStatus.CONNECTED -> stringResource(R.string.cloud_test_reachable)
                            ConnectionStatus.FAILED -> stringResource(R.string.cloud_test_ambiguous)
                            ConnectionStatus.IDLE -> ""
                        }
                        if (connText.isNotEmpty()) {
                            Text(
                                text = connText,
                                style = VoxType.caption,
                                color = when (connectionStatus) {
                                    ConnectionStatus.CONNECTED -> c.primaryText
                                    ConnectionStatus.FAILED -> c.error
                                    else -> c.muted
                                },
                                modifier = Modifier.testTag("vnmt.cloudConnectionStatus"),
                            )
                        }
                    }

                    if (showClearClipboardAction) {
                        val clipboardClearedText = stringResource(R.string.cloud_byok_clipboard_cleared)
                        TextButton(
                            onClick = {
                                runCatching {
                                    context.getSystemService(ClipboardManager::class.java)?.clearPrimaryClip()
                                }
                                showClearClipboardAction = false
                                statusMessage = clipboardClearedText
                            },
                            modifier = Modifier.testTag("vnmt.cloudClearClipboard"),
                        ) {
                            Text(
                                text = stringResource(R.string.cloud_byok_clear_clipboard),
                                style = VoxType.caption,
                                color = c.primaryText,
                            )
                        }
                    }

                    Spacer(Modifier.height(4.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        CompactActionButton(
                            text = "Edit",
                            tag = "vnmt.cloudEdit",
                            modifier = Modifier.weight(1f),
                            onClick = {
                                dialogSession = DialogSessionState(
                                    profile = activeCard.profile,
                                    secretMeta = activeCard.secretMeta,
                                    isCreating = false,
                                    sessionId = nextSessionId++,
                                )
                            },
                        )
                        CompactActionButton(
                            text = if (connectionStatus == ConnectionStatus.CHECKING) {
                                "Testing..."
                            } else {
                                stringResource(R.string.cloud_test_connection)
                            },
                            tag = "vnmt.cloudTestConnection",
                            enabled = connectionStatus != ConnectionStatus.CHECKING,
                            modifier = Modifier.weight(1.3f),
                            onClick = {
                                connectionStatus = ConnectionStatus.CHECKING
                                statusMessage = "Checking connection..."
                                scope.launch {
                                    val outcome = executePing(activeCard.profile, null, false)
                                    controller.recordPingResult(activeCard.profile, outcome)
                                    refreshState(clearStatus = false)
                                    when (outcome) {
                                        is ConnectionCheckResult.Success -> {
                                            connectionStatus = ConnectionStatus.CONNECTED
                                            statusMessage = "Connection OK"
                                        }
                                        is ConnectionCheckResult.Rejected -> {
                                            connectionStatus = ConnectionStatus.FAILED
                                            statusMessage = outcome.message
                                        }
                                        is ConnectionCheckResult.Failure -> {
                                            connectionStatus = ConnectionStatus.FAILED
                                            statusMessage = outcome.message +
                                                (outcome.diagnosticSummary?.let { " ($it)" } ?: "")
                                        }
                                        ConnectionCheckResult.NotConfigured -> {
                                            connectionStatus = ConnectionStatus.FAILED
                                            statusMessage = "Add an API key before testing connection."
                                        }
                                    }
                                }
                            },
                        )
                        CompactActionButton(
                            text = "Delete",
                            tag = "vnmt.cloudDeleteProfile",
                            isDestructive = true,
                            onClick = {
                                controller.deleteProfile(activeCard.profile.id)
                                refreshState(clearStatus = true)
                            },
                        )
                    }
                }
            }

            VoxSecondaryButton(
                text = "Add another provider",
                tag = "vnmt.cloudAddProvider",
                modifier = Modifier.fillMaxWidth(),
                onClick = {
                    val unusedType = CloudProviderType.entries.firstOrNull { type ->
                        cards.none { it.profile.type == type }
                    } ?: CloudProviderType.CUSTOM
                    dialogSession = DialogSessionState(
                        profile = controller.newProfileTemplate(unusedType),
                        secretMeta = StoredSecretMeta.unconfigured(),
                        isCreating = true,
                        sessionId = nextSessionId++,
                    )
                },
            )
        } else {
            VoxCard(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("vnmt.cloudEmptyCard"),
                padding = 16.dp,
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = stringResource(R.string.cloud_setup_not_configured),
                        style = VoxType.body,
                        color = c.muted,
                    )
                    VoxPrimaryButton(
                        text = "Set up Cloud provider",
                        tag = "vnmt.cloudSetupProvider",
                        onClick = {
                            dialogSession = DialogSessionState(
                                profile = controller.newProfileTemplate(CloudProviderType.GEMINI),
                                secretMeta = StoredSecretMeta.unconfigured(),
                                isCreating = true,
                                sessionId = nextSessionId++,
                            )
                        },
                    )
                    TextButton(
                        onClick = { guideInitialType = CloudProviderType.GEMINI },
                        modifier = Modifier.testTag("vnmt.cloudGetApiKeyEntry"),
                    ) {
                        Text(
                            text = stringResource(R.string.cloud_byok_get_key_cta),
                            style = VoxType.caption,
                            color = c.primaryText,
                        )
                    }
                }
            }
        }

        CloudConsentSection(
            consentStore = consentStore,
            config = savedConfig,
            credentialMarker = credentialMarker,
            hasKey = activeCard?.secretMeta?.isConfigured == true,
        )

        var feedback by remember { mutableStateOf<CloudFeedbackController?>(null) }
        if (loadUsageSection) {
            LaunchedEffect(Unit) {
                feedback = withContext(Dispatchers.IO) {
                    val database = CloudRequestDatabaseHolder.get(context)
                    val dao = database.cloudRequestDao()
                    val store = CloudRequestStore(database)
                    val snapshot = dao.terminalNewestFirst() + dao.nonTerminal()
                    CloudFeedbackController(
                        initialRecords = snapshot,
                        abandon = { id -> store.abandon(id) },
                    )
                }
            }
        }
        feedback?.let { CloudUsageRecoverySection(it) }
    }

    dialogSession?.let { session ->
        ProviderEditDialog(
            session = session,
            onPing = executePing,
            onOpenKeyGuide = { type -> guideInitialType = type },
            onDismiss = { dialogSession = null },
            onSave = { updatedProfile, keyAction, verifiedLatencyMs ->
                val result = controller.saveProfile(
                    profile = updatedProfile,
                    apiKeyAction = keyAction,
                    makeActive = true,
                    verifiedPingLatencyMs = verifiedLatencyMs,
                )
                if (result.isSuccess) {
                    dialogSession = null
                    refreshState(clearStatus = true)
                    showClearClipboardAction = keyAction is ApiKeyEditAction.Replace
                    statusMessage = "Settings saved."
                    if (verifiedLatencyMs != null) {
                        connectionStatus = ConnectionStatus.CONNECTED
                    }
                    null
                } else {
                    SecretScrubber.scrub(
                        result.exceptionOrNull()?.message ?: "Check provider, model, and endpoint.",
                    )
                }
            },
        )
    }

    guideInitialType?.let { initialType ->
        ApiKeyGuideBottomSheet(
            initialType = initialType,
            onDismiss = { guideInitialType = null },
        )
    }
}

@Composable
private fun ProviderPresetChip(
    label: String,
    selected: Boolean,
    tag: String,
    onClick: () -> Unit,
) {
    val c = LocalVox.current
    val shape = RoundedCornerShape(18.dp)
    Box(
        modifier = Modifier
            .heightIn(min = 40.dp)
            .clip(shape)
            .background(if (selected) c.soft else c.card)
            .border(
                width = VoxDimens.hairline,
                color = if (selected) c.primaryText else c.line,
                shape = shape,
            )
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp)
            .testTag(tag),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = VoxType.caption,
            color = if (selected) c.primaryText else c.ink,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Visible,
        )
    }
}

@Composable
private fun CompactActionButton(
    text: String,
    tag: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    isDestructive: Boolean = false,
    onClick: () -> Unit,
) {
    val c = LocalVox.current
    val shape = RoundedCornerShape(VoxDimens.buttonRadius)
    val tint = when {
        !enabled -> c.muted
        isDestructive -> c.error
        else -> c.primaryText
    }
    Box(
        modifier = modifier
            .heightIn(min = 42.dp)
            .clip(shape)
            .border(VoxDimens.hairline, if (enabled) tint else c.line, shape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 8.dp)
            .testTag(tag),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = VoxType.caption,
            color = tint,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ProviderEditDialog(
    session: DialogSessionState,
    onPing: suspend (CloudProviderProfile, CharArray?, Boolean) -> ConnectionCheckResult,
    onOpenKeyGuide: (CloudProviderType) -> Unit,
    onDismiss: () -> Unit,
    onSave: (CloudProviderProfile, ApiKeyEditAction, Long?) -> String?,
) {
    val c = LocalVox.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val keyTag = "${session.profile.id}:${session.sessionId}"
    var providerType by remember(keyTag) { mutableStateOf(session.profile.type) }
    var displayName by remember(keyTag) { mutableStateOf(session.profile.displayName) }
    var endpoint by remember(keyTag) { mutableStateOf(session.profile.endpoint) }
    var modelId by remember(keyTag) { mutableStateOf(session.profile.modelId) }
    // Blank-on-edit contract: never pre-fill or read stored key into UI state.
    var apiKeyDraft by remember(keyTag) { mutableStateOf("") }
    var clearKeyRequested by remember(keyTag) { mutableStateOf(false) }

    var dialogError by remember(keyTag) { mutableStateOf<String?>(null) }
    var testStatus by remember(keyTag) { mutableStateOf<String?>(null) }
    var testRunning by remember(keyTag) { mutableStateOf(false) }
    var verifiedPingSignature by remember(keyTag) { mutableStateOf<TestedDraftSignature?>(null) }
    var verifiedPingLatencyMs by remember(keyTag) { mutableStateOf<Long?>(null) }

    var showModelSheet by remember(keyTag) { mutableStateOf(false) }
    var modelOptions by remember(keyTag) { mutableStateOf<List<String>>(emptyList()) }
    var modelsLoading by remember(keyTag) { mutableStateOf(false) }
    var modelsError by remember(keyTag) { mutableStateOf<String?>(null) }

    fun currentDraftProfile(): CloudProviderProfile = CloudProviderProfile(
        id = session.profile.id,
        displayName = displayName,
        type = providerType,
        endpoint = endpoint,
        modelId = modelId,
    )

    fun currentDraftSignature(): TestedDraftSignature = TestedDraftSignature(
        type = providerType,
        endpoint = endpoint.trim(),
        modelId = modelId.trim(),
        apiKeyDraft = apiKeyDraft.trim(),
        clearKeyRequested = clearKeyRequested,
    )

    fun invalidateDialogPing() {
        testStatus = null
        verifiedPingSignature = null
        verifiedPingLatencyMs = null
    }

    fun refreshModels() {
        modelsLoading = true
        modelsError = null
        val draftSnapshot = CloudApiKeyInputSanitizer.sanitize(apiKeyDraft)
        val clearSnapshot = clearKeyRequested
        val endpointSnapshot = endpoint
        val profileIdSnapshot = session.profile.id
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                val transientChars = draftSnapshot.takeIf { it.isNotBlank() }?.toCharArray()
                CloudBookDispatchFactory(context).fetchModels(
                    providerId = profileIdSnapshot,
                    endpoint = endpointSnapshot,
                    transientDraftKey = transientChars,
                    clearKeyRequested = clearSnapshot,
                )
            }
            when (result) {
                is ModelFetchResult.Success -> {
                    modelOptions = result.models
                    if (result.models.isEmpty()) {
                        modelsError = "No chat models returned; enter model ID manually."
                    }
                }
                is ModelFetchResult.Failure -> {
                    modelsError = result.message
                }
                ModelFetchResult.MissingCredentials -> {
                    modelsError = "Enter an API key above or save one first to browse models."
                }
            }
            modelsLoading = false
        }
    }

    Dialog(
        onDismissRequest = {
            apiKeyDraft = ""
            onDismiss()
        },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        VoxCard(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 20.dp)
                .testTag("vnmt.cloudEditDialog"),
            padding = 16.dp,
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = if (session.isCreating) "Set up Cloud provider" else "Edit Cloud provider",
                    style = VoxType.language,
                    color = c.ink,
                )

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 420.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (session.isCreating) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            CloudProviderType.entries.forEach { type ->
                                ProviderPresetChip(
                                    label = if (providerType == type) {
                                        "\u2713 ${type.defaultDisplayName}"
                                    } else {
                                        type.defaultDisplayName
                                    },
                                    selected = providerType == type,
                                    tag = "vnmt.cloudDialogType.${type.defaultProviderId}",
                                    onClick = {
                                        if (providerType != type) {
                                            providerType = type
                                            displayName = type.defaultDisplayName
                                            endpoint = type.defaultEndpoint
                                            // Prevent model/endpoint mismatches across providers.
                                            modelId = ""
                                            modelOptions = emptyList()
                                            modelsError = null
                                            dialogError = null
                                            invalidateDialogPing()
                                        }
                                    },
                                )
                            }
                        }
                    } else {
                        Text(
                            text = "Provider ID: ${session.profile.id} (${providerType.defaultDisplayName})",
                            style = VoxType.caption,
                            color = c.muted,
                        )
                    }

                    OutlinedTextField(
                        value = displayName,
                        onValueChange = { displayName = it },
                        label = { Text("Display name") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("vnmt.cloudDisplayName"),
                    )

                    OutlinedTextField(
                        value = endpoint,
                        onValueChange = {
                            if (endpoint != it) {
                                endpoint = it
                                invalidateDialogPing()
                            }
                        },
                        label = { Text(stringResource(R.string.cloud_endpoint)) },
                        enabled = providerType == CloudProviderType.CUSTOM,
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("vnmt.cloudEndpoint"),
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        OutlinedTextField(
                            value = modelId,
                            onValueChange = {
                                if (modelId != it) {
                                    modelId = it
                                    invalidateDialogPing()
                                }
                            },
                            label = { Text(stringResource(R.string.cloud_model)) },
                            singleLine = true,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("vnmt.cloudModelInput"),
                        )
                        CompactActionButton(
                            text = "Models",
                            tag = "vnmt.cloudBrowseModels",
                            onClick = {
                                showModelSheet = true
                                if (modelOptions.isEmpty() && !modelsLoading) {
                                    refreshModels()
                                }
                            },
                        )
                    }

                    OutlinedTextField(
                        value = apiKeyDraft,
                        onValueChange = {
                            val sanitized = CloudApiKeyInputSanitizer.sanitize(it)
                            if (apiKeyDraft != sanitized) {
                                apiKeyDraft = sanitized
                                if (sanitized.isNotBlank()) clearKeyRequested = false
                                invalidateDialogPing()
                            }
                        },
                        label = { Text(stringResource(R.string.cloud_api_key)) },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Password,
                            autoCorrectEnabled = false,
                        ),
                        supportingText = {
                            if (session.secretMeta.isConfigured) {
                                val helperText = if (clearKeyRequested) {
                                    "Saved key will be deleted on Save."
                                } else {
                                    "Leave blank to keep saved key (${session.secretMeta.maskedPreview})."
                                }
                                Text(helperText, style = VoxType.caption)
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("vnmt.cloudApiKeyInput"),
                    )

                    if (!session.secretMeta.isConfigured || apiKeyDraft.isBlank()) {
                        TextButton(
                            onClick = { onOpenKeyGuide(providerType) },
                            modifier = Modifier.testTag("vnmt.cloudDialogGetApiKey"),
                        ) {
                            Text(
                                text = stringResource(R.string.cloud_byok_get_key_cta),
                                style = VoxType.caption,
                                color = c.primaryText,
                            )
                        }
                    }

                    if (session.secretMeta.isConfigured) {
                        TextButton(
                            onClick = {
                                clearKeyRequested = !clearKeyRequested
                                if (clearKeyRequested) apiKeyDraft = ""
                                invalidateDialogPing()
                            },
                            modifier = Modifier.testTag("vnmt.cloudClearKeyToggle"),
                        ) {
                            Text(
                                text = if (clearKeyRequested) "Keep saved key" else "Clear saved key",
                                color = if (clearKeyRequested) c.primaryText else c.error,
                            )
                        }
                    }

                    testStatus?.let { msg ->
                        Text(
                            text = msg,
                            style = VoxType.caption,
                            color = c.muted,
                            modifier = Modifier.testTag("vnmt.cloudDialogTestStatus"),
                        )
                    }

                    dialogError?.let { err ->
                        Text(
                            text = err,
                            style = VoxType.caption,
                            color = c.error,
                            modifier = Modifier.testTag("vnmt.cloudDialogError"),
                        )
                    }
                }

                // Fixed footer: Test connection, Cancel, and Save stay visible even when models exist.
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    CompactActionButton(
                        text = if (testRunning) "Testing..." else stringResource(R.string.cloud_test_connection),
                        tag = "vnmt.cloudDialogTestConnection",
                        enabled = !testRunning,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            testRunning = true
                            testStatus = "Testing connection..."
                            dialogError = null
                            val draftProfile = currentDraftProfile()
                            val draftSignature = currentDraftSignature()
                            val cleanDraft = CloudApiKeyInputSanitizer.sanitize(apiKeyDraft)
                            val draftKey = cleanDraft.takeIf { it.isNotBlank() }?.toCharArray()
                            val clearReq = clearKeyRequested
                            scope.launch {
                                val res = onPing(draftProfile, draftKey, clearReq)
                                val stillMatches = currentDraftSignature() == draftSignature
                                testStatus = when (res) {
                                    is ConnectionCheckResult.Success -> {
                                        if (stillMatches) {
                                            verifiedPingSignature = draftSignature
                                            verifiedPingLatencyMs = res.latencyMs
                                        }
                                        val suffix = res.latencyMs?.let { " (${it} ms)" } ?: ""
                                        "Connection OK$suffix"
                                    }
                                    is ConnectionCheckResult.Rejected -> {
                                        verifiedPingSignature = null
                                        verifiedPingLatencyMs = null
                                        res.message
                                    }
                                    is ConnectionCheckResult.Failure -> {
                                        verifiedPingSignature = null
                                        verifiedPingLatencyMs = null
                                        res.message + (res.diagnosticSummary?.let { " ($it)" } ?: "")
                                    }
                                    ConnectionCheckResult.NotConfigured -> {
                                        verifiedPingSignature = null
                                        verifiedPingLatencyMs = null
                                        "Enter an API key or save one first."
                                    }
                                }
                                testRunning = false
                            }
                        },
                    )
                    CompactActionButton(
                        text = "Cancel",
                        tag = "vnmt.cloudDialogCancel",
                        onClick = {
                            apiKeyDraft = ""
                            onDismiss()
                        },
                    )
                }

                VoxPrimaryButton(
                    text = stringResource(R.string.cloud_save_settings),
                    tag = "vnmt.cloudSaveSettings",
                    onClick = {
                        val action = resolveApiKeyEditAction(
                            CloudApiKeyInputSanitizer.sanitize(apiKeyDraft),
                            clearKeyRequested,
                        )
                        val matchingLatency = if (verifiedPingSignature == currentDraftSignature()) {
                            verifiedPingLatencyMs
                        } else {
                            null
                        }
                        val err = onSave(currentDraftProfile(), action, matchingLatency)
                        if (err == null) {
                            apiKeyDraft = ""
                        } else {
                            dialogError = err
                        }
                    },
                )
            }
        }
    }

    if (showModelSheet) {
        ModelPickerBottomSheet(
            models = modelOptions,
            selectedModel = modelId,
            loading = modelsLoading,
            error = modelsError,
            onRefresh = ::refreshModels,
            onSelect = { chosen ->
                if (modelId != chosen) {
                    modelId = chosen
                    invalidateDialogPing()
                }
                showModelSheet = false
            },
            onDismiss = { showModelSheet = false },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ModelPickerBottomSheet(
    models: List<String>,
    selectedModel: String,
    loading: Boolean,
    error: String?,
    onRefresh: () -> Unit,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val c = LocalVox.current
    var search by remember { mutableStateOf("") }
    val filtered = remember(models, search) {
        if (search.isBlank()) models else models.filter { it.contains(search.trim(), ignoreCase = true) }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = c.paper,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 8.dp)
                .testTag("vnmt.cloudModelSheet"),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = if (models.isNotEmpty()) {
                        "Choose model (${models.size})"
                    } else {
                        "Choose model"
                    },
                    style = VoxType.language,
                    color = c.ink,
                )
                CompactActionButton(
                    text = if (loading) "Loading..." else "Refresh",
                    tag = "vnmt.cloudModelsRefresh",
                    enabled = !loading,
                    onClick = onRefresh,
                )
            }

            OutlinedTextField(
                value = search,
                onValueChange = { search = it },
                label = { Text("Search models") },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("vnmt.cloudModelSearch"),
            )

            error?.let { err ->
                Text(
                    text = err,
                    style = VoxType.caption,
                    color = c.error,
                    modifier = Modifier.testTag("vnmt.cloudModelsError"),
                )
            }

            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 120.dp, max = 360.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                items(filtered, key = { it }) { option ->
                    val isSelected = selectedModel == option
                    val shape = RoundedCornerShape(VoxDimens.buttonRadius)
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(shape)
                            .background(if (isSelected) c.soft else c.card)
                            .border(
                                width = VoxDimens.hairline,
                                color = if (isSelected) c.primaryText else c.line,
                                shape = shape,
                            )
                            .clickable(role = Role.Button) { onSelect(option) }
                            .padding(horizontal = 12.dp, vertical = 12.dp)
                            .testTag("vnmt.cloudModel.$option"),
                    ) {
                        Text(
                            text = if (isSelected) "\u2713 $option" else option,
                            style = VoxType.body,
                            color = if (isSelected) c.primaryText else c.ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

/**
 * Process-wide Room instance for the Cloud request database.
 * Re-entering Cloud Settings reuses it instead of leaking a new
 * unclosed instance each time. The application context is used so
 * no Activity is retained.
 */
private object CloudRequestDatabaseHolder {
    @Volatile
    private var instance: CloudRequestDatabase? = null

    fun get(context: Context): CloudRequestDatabase =
        instance ?: synchronized(this) {
            instance ?: CloudRequestDatabase.create(
                context.applicationContext,
            ).also { instance = it }
        }
}
