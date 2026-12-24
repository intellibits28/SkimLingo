package ai.voxnexus.mt.demo.ui.screens

import ai.voxnexus.mt.demo.R
import ai.voxnexus.mt.demo.cloud.CloudFeedbackController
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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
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
 * WP-08 Cloud Settings (F3/F8): provider/model/endpoint + masked
 * API-key replace/delete via WP-02 stores. No consent, no Test
 * Connection, no network call (WP-09 owns those).
 */
@Composable
fun CloudSettingsScreen(
    controller: CloudSettingsController,
    onBack: () -> Unit,
) {
    val c = LocalVox.current
    val existing = remember { controller.currentConfig() }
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
        VoxPrimaryButton(
            text = stringResource(R.string.cloud_save_settings),
            tag = "vnmt.cloudSaveSettings",
            enabled = true,
            onClick = {
                message = if (
                    controller.saveSettings(providerId, modelId, endpoint)
                        .isSuccess
                ) {
                    setupState = controller.setupState()
                    savedText
                } else {
                    invalidText
                }
            },
        )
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
        message?.let { Text(it, color = c.ink) }
        val context = LocalContext.current
        var testMessage by remember { mutableStateOf<String?>(null) }
        val testNotEnabledText =
            stringResource(R.string.cloud_test_not_enabled)
        VoxSecondaryButton(
            text = stringResource(R.string.cloud_test_connection),
            tag = "vnmt.cloudTestConnection",
            onClick = {
                // H3a: fail closed until P-10; no network attempt.
                testMessage = testNotEnabledText
            },
        )
        testMessage?.let { Text(it, color = c.muted) }
        CloudConsentSection(
            consentStore = remember {
                SharedPreferencesConsentStore(context)
            },
            config = controller.currentConfig(),
            credentialMarker = remember {
                CredentialStore(context).status().marker
            },
        )
        var feedback by remember {
            mutableStateOf<CloudFeedbackController?>(null)
        }
        LaunchedEffect(Unit) {
            feedback = withContext(Dispatchers.IO) {
                val database = CloudRequestDatabase.create(context)
                val dao = database.cloudRequestDao()
                val store = CloudRequestStore(database)
                // Snapshot loaded off the main thread; Room queries
                // must never run during composition.
                val snapshot = dao.terminalNewestFirst() +
                    dao.nonTerminal()
                CloudFeedbackController(
                    records = { snapshot },
                    abandon = { id ->
                        runBlocking(Dispatchers.IO) {
                            store.abandon(id)
                        }
                    },
                )
            }
        }
        feedback?.let { CloudUsageRecoverySection(it) }
    }
}
