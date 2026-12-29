package ai.voxnexus.mt.demo.cloud

import ai.voxnexus.mt.demo.document.LanguagePair
import ai.voxnexus.mt.demo.glossary.GlossaryEntry as BookGlossaryEntry
import ai.voxnexus.mt.demo.translation.TranslationProvider
import android.content.Context

/**
 * Single construction & execution point for Cloud book dispatch, single-text
 * translation, explicit Ping, and model listing.
 *
 * Raw API keys are resolved via [SecretKeyStore.readForExecution] only inside
 * this network/execution layer and wiped from memory after each call.
 */
class CloudBookDispatchFactory internal constructor(
    private val configProvider: () -> CloudConfigLoad,
    private val secretKeyStore: SecretKeyStore,
    private val legacyCredentialStore: CredentialStore?,
    private val consentStore: ConsentStore,
    private val modeStore: AppModeStore,
    private val transport: CloudTransport,
    private val requestStoreProvider: () -> CloudRequestStore,
    private val baselineProvider: () -> BaselineAsset?,
    private val skillRouter: CloudSkillRouter = CloudSkillRouter(CloudSkillLoader.unavailable()),
) : CloudBookSession {

    constructor(context: Context) : this(
        configProvider = CloudConfigStore(context.applicationContext)::load,
        secretKeyStore = AndroidSecretKeyStore(context.applicationContext),
        legacyCredentialStore = CredentialStore(context.applicationContext),
        consentStore = SharedPreferencesConsentStore(context.applicationContext),
        modeStore = SharedPreferencesAppModeStore(context.applicationContext),
        transport = HttpUrlConnectionTransport(),
        requestStoreProvider = { sharedRequestStore(context.applicationContext) },
        baselineProvider = {
            runCatching {
                val text = context.applicationContext.assets
                    .open(BASELINE_ASSET_PATH)
                    .bufferedReader(Charsets.UTF_8)
                    .use { it.readText() }
                BaselineSkillAssets.parseBaseline(text)
            }.getOrNull()
        },
        skillRouter = CloudSkillRouter(
            loader = CloudSkillLoader.fromAssets(context.applicationContext),
            userSkillProvider = AndroidUserCloudSkillStore(context.applicationContext),
        ),
    )

    private val composer = PromptComposer()

    @Volatile
    private var pendingAttemptOf: String? = null

    /** Cloud Reliability D1/D4 explicit-retry pacing state. */
    @Volatile
    private var retryAttempt: Int = 0

    @Volatile
    private var retryNotBeforeMs: Long = 0L

    @Volatile
    private var lastProvider: BookCloudTranslationProvider? = null

    private val requestStore: CloudRequestStore
        get() = requestStoreProvider()

    private fun currentConfig(): CloudConfig? =
        (configProvider() as? CloudConfigLoad.Loaded)?.config

    private fun baseline(): BaselineAsset? = baselineProvider()

    private fun resolveActiveSecret(providerId: String): CharArray? = runCatching {
        val legacy = legacyCredentialStore
        val store = secretKeyStore
        if (legacy != null && store is AndroidSecretKeyStore) {
            store.migrateLegacyIfNeeded(providerId, legacy)
        }
        store.readForExecution(providerId)
    }.getOrNull()

    private fun resolveActiveMarker(providerId: String): Long = runCatching {
        val legacy = legacyCredentialStore
        val store = secretKeyStore
        if (legacy != null && store is AndroidSecretKeyStore) {
            store.migrateLegacyIfNeeded(providerId, legacy)
        }
        store.marker(providerId)
    }.getOrDefault(0L)

    private fun coordinator(config: CloudConfig): CloudDispatchCoordinator =
        CloudDispatchCoordinator(
            store = requestStore,
            adapter = OpenAiCompatibleAdapter(transport, config.providerId),
            transport = transport,
            credentialProvider = {
                val activeId = currentConfig()?.providerId?.value ?: config.providerId.value
                val secret = resolveActiveSecret(activeId)
                if (secret != null) {
                    CredentialRetrieval.Available(secret)
                } else {
                    CredentialRetrieval.NoCredential
                }
            },
            configProvider = configProvider,
            markerProvider = {
                val activeId = currentConfig()?.providerId?.value ?: config.providerId.value
                resolveActiveMarker(activeId)
            },
        )

    override fun isCloudMode(): Boolean =
        modeStore.load() == AppMode.CLOUD

    override fun jobStart(
        pair: LanguagePair,
        glossary: List<BookGlossaryEntry>,
    ): CloudJobStart = jobStart(
        pair = pair,
        glossary = glossary,
        skillId = null,
        highTokenSkillConfirmed = false,
    )

    override fun jobStart(
        pair: LanguagePair,
        glossary: List<BookGlossaryEntry>,
        skillId: String?,
        highTokenSkillConfirmed: Boolean,
    ): CloudJobStart {
        val config = currentConfig()
            ?: return CloudJobStart.Paused(CloudPauseReason.CONSENT_INVALID)
        retryAttempt = 0
        retryNotBeforeMs = 0L
        val baseline = baseline()
            ?: return CloudJobStart.Paused(CloudPauseReason.BASELINE_MISSING)
        val resolvedSkill = when (
            val resolution = skillRouter.resolveForBook(
                skillId = skillId,
                targetLanguage = pair.target,
                optInConfirmed = highTokenSkillConfirmed,
            )
        ) {
            CloudSkillResolution.None -> null
            is CloudSkillResolution.Resolved -> resolution.asset
            is CloudSkillResolution.Rejected ->
                return CloudJobStart.Paused(CloudPauseReason.NOT_DISPATCHED)
        }
        return CloudJobStart.Ready(
            composer.compose(
                config = config,
                baseline = baseline,
                skill = resolvedSkill,
                tone = null,
                genre = null,
                glossary = glossary
                    .filter { it.sourceTerm.isNotBlank() && it.targetTerm.isNotBlank() }
                    .map { GlossaryEntry(it.sourceTerm, it.targetTerm) }
                    .ifEmpty { null },
                contextPolicyId = null,
                contextPolicyVersion = null,
                contextText = null,
                sourceLanguage = pair.source,
                targetLanguage = pair.target,
                sourcePayload = "job-identity",
            ).engineIdentity.identityHash,
        )
    }

    override fun provider(
        bookSha256: String,
        jobId: String,
        glossary: List<BookGlossaryEntry>,
        onPause: (CloudPause) -> Unit,
    ): TranslationProvider = provider(
        bookSha256 = bookSha256,
        jobId = jobId,
        glossary = glossary,
        onPause = onPause,
        skillId = null,
        highTokenSkillConfirmed = false,
    )

    override fun provider(
        bookSha256: String,
        jobId: String,
        glossary: List<BookGlossaryEntry>,
        onPause: (CloudPause) -> Unit,
        skillId: String?,
        highTokenSkillConfirmed: Boolean,
    ): TranslationProvider {
        val config = currentConfig()
        val baseline = baseline()
        check(config != null && baseline != null) {
            "Cloud provider requested without config/baseline"
        }
        return BookCloudTranslationProvider(
            coordinator = coordinator(config),
            composer = composer,
            baseline = baseline,
            configProvider = { currentConfig() },
            markerProvider = {
                currentConfig()?.providerId?.value?.let(::resolveActiveMarker) ?: 0L
            },
            consentStore = consentStore,
            bookSha256 = bookSha256,
            jobId = jobId,
            glossary = glossary,
            onPause = onPause,
            attemptOfProvider = { pendingAttemptOf },
            retryAttemptProvider = { retryAttempt },
            retryNotBeforeMsProvider = { retryNotBeforeMs },
            jitterProvider = {
                kotlin.random.Random.nextDouble(-0.2, 0.2)
            },
            retryAfterHeaderProvider = { null },
            skillResolver = { target ->
                skillRouter.resolveForBook(
                    skillId = skillId,
                    targetLanguage = target,
                    optInConfirmed = highTokenSkillConfirmed,
                )
            },
        ).also { lastProvider = it }
    }

    /**
     * WP-07 Home single-text provider on this factory's shared
     * coordinator/adapter/transport/request store.
     */
    fun singleTextProvider(
        onPause: (CloudPause) -> Unit,
    ): SingleTextCloudProvider {
        val config = currentConfig()
        val fallbackId = config?.providerId ?: ProviderId("cloud")
        return SingleTextCloudProvider(
            coordinator = CloudDispatchCoordinator(
                store = requestStore,
                adapter = OpenAiCompatibleAdapter(transport, fallbackId),
                transport = transport,
                credentialProvider = {
                    val activeId = currentConfig()?.providerId?.value
                        ?: return@CloudDispatchCoordinator CredentialRetrieval.NoCredential
                    val secret = resolveActiveSecret(activeId)
                    if (secret != null) {
                        CredentialRetrieval.Available(secret)
                    } else {
                        CredentialRetrieval.NoCredential
                    }
                },
                configProvider = configProvider,
                markerProvider = {
                    currentConfig()?.providerId?.value?.let(::resolveActiveMarker) ?: 0L
                },
            ),
            composer = composer,
            baseline = baseline(),
            configProvider = { currentConfig() },
            markerProvider = {
                currentConfig()?.providerId?.value?.let(::resolveActiveMarker) ?: 0L
            },
            consentStore = consentStore,
            onPause = onPause,
            jitterProvider = {
                kotlin.random.Random.nextDouble(-0.2, 0.2)
            },
        )
    }

    override fun confirmPersisted() {
        lastProvider?.confirmPersisted()
    }

    override fun completeStaleReceivedForJob(jobId: String) {
        requestStore.completeReceivedForJob(jobId)
    }

    override fun retry(pause: CloudPause) {
        pendingAttemptOf = pause.requestId
        retryAttempt = (pause.retryAttempt + 1)
            .coerceAtMost(RetryPolicy.MAX_RETRIES)
        retryNotBeforeMs = System.currentTimeMillis() +
            (pause.retryDelayMs ?: 0L)
    }

    override fun discard(pause: CloudPause) {
        val requestId = pause.requestId ?: return
        val config = currentConfig() ?: return
        coordinator(config).discard(requestId)
        if (pendingAttemptOf == requestId) pendingAttemptOf = null
    }

    /**
     * Real Test Connection (I4): explicit user action only.
     * Resolves key via [SecretKeyStore.readForExecution] inside this
     * network/IO layer and wipes it immediately afterwards.
     */
    fun testConnection(): TestConnectionOutcome? {
        val config = currentConfig() ?: return null
        val secret = resolveActiveSecret(config.providerId.value) ?: return null
        return try {
            OpenAiCompatibleAdapter(transport, config.providerId)
                .testConnection(config.endpoint, secret, config.modelId)
        } finally {
            secret.fill('\u0000')
        }
    }

    /**
     * Explicit Ping returning [ConnectionCheckResult].
     * When [transientDraftKey] is non-blank, uses that transient draft
     * key without persisting it; otherwise resolves the saved key for the
     * profile via [SecretKeyStore.readForExecution].
     */
    fun ping(
        profile: CloudProviderProfile? = null,
        transientDraftKey: CharArray? = null,
        clearKeyRequested: Boolean = false,
    ): ConnectionCheckResult {
        var resolvedSecret: CharArray? = null
        var draftRawForScrub: String? = null
        try {
            val config = if (profile != null) {
                profile.toCloudConfig().getOrElse { err ->
                    return ConnectionCheckResult.Failure(
                        message = SecretScrubber.scrub(
                            err.message ?: "Invalid provider configuration.",
                        ),
                    )
                }
            } else {
                currentConfig() ?: return ConnectionCheckResult.NotConfigured
            }
            val draftNonBlank = transientDraftKey?.takeIf { key ->
                key.any { !it.isWhitespace() }
            }
            resolvedSecret = when {
                draftNonBlank != null -> {
                    val trimmed = String(draftNonBlank).trim()
                    draftRawForScrub = trimmed
                    trimmed.toCharArray()
                }
                clearKeyRequested -> return ConnectionCheckResult.NotConfigured
                else -> resolveActiveSecret(config.providerId.value)
                    ?: return ConnectionCheckResult.NotConfigured
            }
            val secretCopyForScrub = draftRawForScrub ?: String(resolvedSecret)
            val result = OpenAiCompatibleAdapter(transport, config.providerId)
                .ping(config.endpoint, resolvedSecret, config.modelId)
            return when (result) {
                is ConnectionCheckResult.Success -> result
                is ConnectionCheckResult.Rejected -> ConnectionCheckResult.Rejected(
                    code = result.code,
                    message = SecretScrubber.scrub(result.message, listOf(secretCopyForScrub)),
                )
                is ConnectionCheckResult.Failure -> ConnectionCheckResult.Failure(
                    message = SecretScrubber.scrub(result.message, listOf(secretCopyForScrub)),
                    diagnosticSummary = result.diagnosticSummary?.let {
                        SecretScrubber.scrub(it, listOf(secretCopyForScrub))
                    },
                )
                ConnectionCheckResult.NotConfigured -> ConnectionCheckResult.NotConfigured
            }
        } finally {
            resolvedSecret?.fill('\u0000')
            transientDraftKey?.fill('\u0000')
        }
    }

    /**
     * Fetches text-generation models for the given [endpoint].
     * Uses [transientDraftKey] without persisting when non-blank; otherwise
     * resolves the saved key for [providerId] via [SecretKeyStore.readForExecution].
     */
    fun fetchModels(
        providerId: String,
        endpoint: String,
        transientDraftKey: CharArray? = null,
        clearKeyRequested: Boolean = false,
    ): ModelFetchResult {
        var resolvedSecret: CharArray? = null
        var draftRawForScrub: String? = null
        try {
            val normalizedEndpoint = NormalizedEndpoint.normalize(endpoint.trim()).getOrElse { err ->
                return ModelFetchResult.Failure(
                    message = SecretScrubber.scrub(err.message ?: "Invalid https endpoint."),
                )
            }
            val pid = runCatching { ProviderId(providerId.trim()) }
                .getOrElse { ProviderId("custom") }
            val draftNonBlank = transientDraftKey?.takeIf { key ->
                key.any { !it.isWhitespace() }
            }
            resolvedSecret = when {
                draftNonBlank != null -> {
                    val trimmed = String(draftNonBlank).trim()
                    draftRawForScrub = trimmed
                    trimmed.toCharArray()
                }
                clearKeyRequested -> return ModelFetchResult.MissingCredentials
                else -> {
                    val cleanId = providerId.trim()
                    if (cleanId.isEmpty()) return ModelFetchResult.MissingCredentials
                    resolveActiveSecret(cleanId) ?: return ModelFetchResult.MissingCredentials
                }
            }
            val secretCopyForScrub = draftRawForScrub ?: String(resolvedSecret)
            return when (val res = OpenAiCompatibleAdapter(transport, pid)
                .listModels(normalizedEndpoint, resolvedSecret)) {
                is ModelFetchResult.Success -> res
                is ModelFetchResult.Failure -> ModelFetchResult.Failure(
                    message = SecretScrubber.scrub(res.message, listOf(secretCopyForScrub)),
                    httpStatus = res.httpStatus,
                )
                ModelFetchResult.MissingCredentials -> ModelFetchResult.MissingCredentials
            }
        } finally {
            resolvedSecret?.fill('\u0000')
            transientDraftKey?.fill('\u0000')
        }
    }

    companion object {
        const val BASELINE_ASSET_PATH =
            "cloud/baseline/baseline-my-v1.txt"

        @Volatile
        private var sharedStore: CloudRequestStore? = null

        /**
         * The single process-wide Cloud request store/database,
         * shared by book dispatch and WP-07 Home single-text.
         */
        fun sharedRequestStore(context: Context): CloudRequestStore =
            sharedStore ?: synchronized(this) {
                sharedStore ?: CloudRequestStore(
                    CloudRequestDatabase.create(
                        context.applicationContext,
                    ),
                ).also { sharedStore = it }
            }
    }
}
