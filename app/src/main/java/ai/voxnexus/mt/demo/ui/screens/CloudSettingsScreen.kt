package ai.voxnexus.mt.demo.ui.screens

import ai.voxnexus.mt.demo.R
import ai.voxnexus.mt.demo.cloud.CloudBookDispatchFactory
import ai.voxnexus.mt.demo.cloud.CloudFeedbackController
import ai.voxnexus.mt.demo.cloud.TestConnectionOutcome
import ai.voxnexus.mt.demo.cloud.CloudRequestDatabase
import ai.voxnexus.mt.demo.cloud.CloudRequestStore
import ai.voxnexus.mt.demo.cloud.CloudSettingsController
import ai.voxnexus.mt.demo.cloud.CredentialStore
import ai.voxnexus.mt.demo.cloud.SharedPreferencesConsentStore
import ai.voxnexus.mt.demo.cloud.CloudSetupState
import ai.voxnexus.mt.demo.cloud.CredentialOperationResult
import ai.voxnexus.mt.demo.ui.components.VoxPageHeader
import ai.voxnexus.mt.demo.ui.components.VoxPrimaryButton
import ai.voxnexus.mt.demo.ui.components.VoxSecondaryButton
import ai.voxnexus.mt.demo.ui.theme.LocalVox
import ai.voxnexus.mt.demo.ui.theme.VoxDimens
import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp

/**
 * Cloud Settings: provider/model/endpoint + masked API-key
 * replace/delete via WP-02 stores, plus WP-09 consent, usage,
 * recovery, and WP-06B real Test Connection (explicit tap only,
 * I4; requires the owner/Agy P-10 INTERNET commit to reach the
 * network). No book dispatch from this screen.
 */
@Composable
fun CloudSettingsScreen(
    controller: CloudSettingsController,
    onBack: () -> Unit,
) {
    val c = LocalVox.current
    val context = LocalContext.current
    val credentialStore = remember(context) { CredentialStore(context) }
    val consentStore = remember(context) {
        SharedPreferencesConsentStore(context)
    }
    val existing = remember { controller.currentConfig() }
    var savedConfig by remember { mutableStateOf(existing) }
    var credentialMarker by remember {
        mutableStateOf(credentialStore.status().marker)
    }
    var providerId by remember {
        mutableStateOf(existing?.providerId?.value ?: "")
    }
    var modelId by remember { mutableStateOf(existing?.modelId?.value ?: "") }
    var endpoint by remember {
        mutableStateOf(existing?.endpoint?.value ?: "")
    }
    var apiKey by remember { mutableStateOf("") }
    var hasKey by remember { mutableStateOf(controller.hasKey()) }
    var setupState by remember { mutableStateOf(controller.setupState()) }
    var message by remember { mutableStateOf<String?>(null) }
    var editing by remember { mutableStateOf(existing == null) }
    var step by remember { mutableStateOf(0) }
    var modelSearch by remember { mutableStateOf("") }
    var modelsExpanded by remember { mutableStateOf(false) }
    val savedText = stringResource(R.string.cloud_settings_saved)
    val invalidText = stringResource(R.string.cloud_settings_invalid)
    val keySavedText = stringResource(R.string.cloud_key_saved)
    val keyDeletedText = stringResource(R.string.cloud_key_deleted)
    val keyFailedText = stringResource(R.string.cloud_key_failed)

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
        if (!editing && savedConfig != null && hasKey) {
            Text("Connected", color = c.ink)
            Text(savedConfig!!.providerId.value + " / " + savedConfig!!.modelId.value, color = c.muted)
            VoxPrimaryButton(text = "Edit provider", tag = "vnmt.cloudEdit", enabled = true,
                onClick = { editing = true; step = 0 })
            VoxSecondaryButton(text = "Delete API key", tag = "vnmt.cloudDeleteKeyCard", enabled = true,
                onClick = {
                    controller.deleteKey()
                    credentialMarker = credentialStore.status().marker
                    hasKey = controller.hasKey()
                    setupState = controller.setupState()
                    editing = true; step = 0
                })
            CloudConsentSection(consentStore = consentStore, config = savedConfig, credentialMarker = credentialMarker)
            return@Column
        }
        Text(
            text = when (step) {
                0 -> "Step 1 of 3: Select provider"
                1 -> "Step 2 of 3: Insert API key"
                else -> "Step 3 of 3: Choose model and save"
            },
            color = c.ink,
        )
        Text(
            text = stringResource(
                when (setupState) {
                    CloudSetupState.READY -> R.string.cloud_setup_ready
                    CloudSetupState.MISSING_KEY ->
                        R.string.cloud_setup_missing_key
                    CloudSetupState.NOT_CONFIGURED ->
                        R.string.cloud_setup_not_configured
                },
            ),
            color = c.muted,
        )
        if (step == 0) {
        // I9 provider presets (Ronin pattern): known providers
        // auto-fill endpoint; Custom keeps manual entry.
        val presets = listOf(
            Triple("gemini", "Gemini", "https://generativelanguage.googleapis.com/v1beta/openai/"),
            Triple("openai", "OpenAI", "https://api.openai.com/v1/"),
            Triple("openrouter", "OpenRouter", "https://openrouter.ai/api/v1/"),
            Triple("custom", "Custom", ""),
        )
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            presets.forEach { (id, label, presetEndpoint) ->
                VoxSecondaryButton(
                    text = if (providerId == id) "\u2713 " + label else label,
                    tag = "vnmt.cloudProvider." + id,
                    enabled = true,
                    onClick = {
                        providerId = id
                        if (presetEndpoint.isNotEmpty()) endpoint = presetEndpoint
                    },
                )
            }
        }
        if (savedConfig != null && hasKey) {
            Text(
                text = "Connected: " + savedConfig!!.providerId.value +
                    " / " + savedConfig!!.modelId.value,
                color = c.ink,
            )
        }
        OutlinedTextField(
            value = providerId,
            onValueChange = { providerId = it },
            label = { Text(stringResource(R.string.cloud_provider)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = modelId,
            onValueChange = { modelId = it },
            label = { Text(stringResource(R.string.cloud_model)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = endpoint,
            onValueChange = { endpoint = it },
            label = { Text(stringResource(R.string.cloud_endpoint)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        VoxPrimaryButton(text = "Next: API key", tag = "vnmt.cloudStepNext1", enabled = providerId.isNotBlank() && endpoint.isNotBlank(), onClick = { controller.saveSettings(providerId, modelId.ifBlank { "default" }, endpoint); savedConfig = controller.currentConfig(); step = if (hasKey) 2 else 1 })
        }
        if (step == 2) {
        VoxPrimaryButton(
            text = stringResource(R.string.cloud_save_settings),
            tag = "vnmt.cloudSaveSettings",
            enabled = true,
            onClick = {
                message = if (
                    controller.saveSettings(providerId, modelId, endpoint)
                        .isSuccess
                ) {
                    savedConfig = controller.currentConfig()
                    setupState = controller.setupState()
                    editing = false
                    savedText
                } else {
                    invalidText
                }
            },
        )
        }
        if (step == 1) {
        Spacer(Modifier.height(4.dp))
        Text(
            text = stringResource(
                if (hasKey) R.string.cloud_key_present
                else R.string.cloud_key_absent,
            ),
            color = c.muted,
        )
        OutlinedTextField(
            value = apiKey,
            onValueChange = { apiKey = it },
            label = { Text(stringResource(R.string.cloud_api_key)) },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            modifier = Modifier.fillMaxWidth(),
        )
        VoxPrimaryButton(
            text = stringResource(R.string.cloud_replace_key),
            tag = "vnmt.cloudReplaceKey",
            enabled = apiKey.isNotBlank(),
            onClick = {
                val result = controller.replaceKey(apiKey.toCharArray())
                apiKey = ""
                credentialMarker = credentialStore.status().marker
                hasKey = controller.hasKey()
                setupState = controller.setupState()
                message = if (result == CredentialOperationResult.SUCCESS) {
                    keySavedText
                } else {
                    keyFailedText
                }
            },
        )
        if (hasKey) {
            VoxSecondaryButton(
                text = stringResource(R.string.cloud_delete_key),
                tag = "vnmt.cloudDeleteKey",
                enabled = true,
                onClick = {
                    val result = controller.deleteKey()
                    credentialMarker = credentialStore.status().marker
                    hasKey = controller.hasKey()
                    setupState = controller.setupState()
                    message =
                        if (result == CredentialOperationResult.SUCCESS) {
                            keyDeletedText
                        } else {
                            keyFailedText
                        }
                },
            )
        }
        VoxPrimaryButton(text = "Next: Choose model", tag = "vnmt.cloudStepNext2", enabled = hasKey, onClick = { step = 2 })
        VoxSecondaryButton(text = "Back", tag = "vnmt.cloudStepBack1", enabled = true, onClick = { step = 0 })
        }
        message?.let { Text(it, color = c.ink) }
        if (step == 2) {
        var testMessage by remember { mutableStateOf<String?>(null) }
        var testRunning by remember { mutableStateOf(false) }
        val testScope = rememberCoroutineScope()
        val testReachableText =
            stringResource(R.string.cloud_test_reachable)
        val testRejectedText =
            stringResource(R.string.cloud_test_rejected)
        val testAmbiguousText =
            stringResource(R.string.cloud_test_ambiguous)
        val testNotConfiguredText =
            stringResource(R.string.cloud_test_not_configured)
        VoxSecondaryButton(
            text = stringResource(R.string.cloud_test_connection),
            tag = "vnmt.cloudTestConnection",
            enabled = !testRunning,
            onClick = {
                // WP-06B (I4): explicit tap only; runs off the main
                // thread; outcome is success / verified rejection /
                // ambiguous, with no cost claim.
                testRunning = true
                testScope.launch {
                    val outcome = withContext(Dispatchers.IO) {
                        CloudBookDispatchFactory(context).testConnection()
                    }
                    testMessage = when (outcome) {
                        is TestConnectionOutcome.Reachable ->
                            testReachableText
                        is TestConnectionOutcome.Rejected ->
                            testRejectedText
                        is TestConnectionOutcome.Ambiguous ->
                            testAmbiguousText +
                                (outcome.diagnostic?.let {
                                    " (" + it.summary() + ")"
                                } ?: "")
                        null -> testNotConfiguredText
                    }
                    testRunning = false
                }
            },
        )
        testMessage?.let { Text(it, color = c.muted) }
        var modelOptions by remember { mutableStateOf<List<String>>(emptyList()) }
        var modelsRunning by remember { mutableStateOf(false) }
        VoxSecondaryButton(
            text = "Models",
            tag = "vnmt.cloudModels",
            enabled = !modelsRunning,
            onClick = {
                modelsRunning = true
                testScope.launch {
                    modelOptions = withContext(Dispatchers.IO) {
                        CloudBookDispatchFactory(context).fetchModels()
                    }
                    modelsRunning = false
                    if (modelOptions.isEmpty()) {
                        testMessage = "No models returned; enter model manually."
                    }
                }
            },
        )
        OutlinedTextField(value = modelSearch, onValueChange = { modelSearch = it; modelsExpanded = true },
            label = { Text("Search models") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        if (modelOptions.isNotEmpty()) {
            VoxSecondaryButton(text = if (modelsExpanded) "Hide models" else "Show models (" + modelOptions.size + ")",
                tag = "vnmt.cloudModelsToggle", enabled = true, onClick = { modelsExpanded = !modelsExpanded })
        }
        if (modelsExpanded) modelOptions.filter { it.contains(modelSearch, ignoreCase = true) }.forEach { option ->
            VoxSecondaryButton(
                text = if (modelId == option) "\u2713 " + option else option,
                tag = "vnmt.cloudModel." + option,
                enabled = true,
                onClick = { modelId = option },
            )
        }
        VoxSecondaryButton(text = "Back", tag = "vnmt.cloudStepBack2", enabled = true, onClick = { step = 1 })
        }
        CloudConsentSection(
            consentStore = consentStore,
            config = savedConfig,
            credentialMarker = credentialMarker,
        )
        var feedback by remember {
            mutableStateOf<CloudFeedbackController?>(null)
        }
        LaunchedEffect(Unit) {
            feedback = withContext(Dispatchers.IO) {
                val database = CloudRequestDatabaseHolder.get(context)
                val dao = database.cloudRequestDao()
                val store = CloudRequestStore(database)
                // Snapshot loaded off the main thread; Room queries
                // must never run during composition. Discard is
                // likewise invoked on IO by the recovery section.
                val snapshot = dao.terminalNewestFirst() +
                    dao.nonTerminal()
                CloudFeedbackController(
                    initialRecords = snapshot,
                    abandon = { id -> store.abandon(id) },
                )
            }
        }
        feedback?.let { CloudUsageRecoverySection(it) }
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
