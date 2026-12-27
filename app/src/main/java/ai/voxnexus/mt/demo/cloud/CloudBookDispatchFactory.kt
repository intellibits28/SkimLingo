package ai.voxnexus.mt.demo.cloud

import ai.voxnexus.mt.demo.document.LanguagePair
import ai.voxnexus.mt.demo.glossary.GlossaryEntry as BookGlossaryEntry
import ai.voxnexus.mt.demo.translation.TranslationProvider
import android.content.Context

/**
 * WP-06B single construction point for Cloud book dispatch.
 * Builds stores/coordinator/adapter/transport from app context.
 * No key material is held, logged, or exposed here: the
 * coordinator retrieves the credential at dispatch time only,
 * and Test Connection wipes its copy after the call.
 */
class CloudBookDispatchFactory(context: Context) : CloudBookSession {

    private val appContext = context.applicationContext
    private val configStore = CloudConfigStore(appContext)
    private val credentialStore = CredentialStore(appContext)
    private val consentStore = SharedPreferencesConsentStore(appContext)
    private val modeStore = SharedPreferencesAppModeStore(appContext)
    private val transport: CloudTransport = HttpUrlConnectionTransport()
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

    // WP-07 Gap 3: one process-wide store/database shared by the
    // book and Home single-text paths (see companion). A duplicate
    // instance would also split CloudRequestStore's dedupe lock.
    private val requestStore: CloudRequestStore
        get() = sharedRequestStore(appContext)

    private fun currentConfig(): CloudConfig? =
        (configStore.load() as? CloudConfigLoad.Loaded)?.config

    private fun baseline(): BaselineAsset? = runCatching {
        val text = appContext.assets
            .open(BASELINE_ASSET_PATH)
            .bufferedReader(Charsets.UTF_8)
            .use { it.readText() }
        BaselineSkillAssets.parseBaseline(text)
    }.getOrNull()

    private fun coordinator(config: CloudConfig): CloudDispatchCoordinator =
        CloudDispatchCoordinator(
            store = requestStore,
            adapter = OpenAiCompatibleAdapter(transport, config.providerId),
            transport = transport,
            credentialProvider = { credentialStore.retrieve() },
            configProvider = { configStore.load() },
            markerProvider = { credentialStore.marker() },
        )

    override fun isCloudMode(): Boolean =
        modeStore.load() == AppMode.CLOUD

    override fun jobStart(
        pair: LanguagePair,
        glossary: List<BookGlossaryEntry>,
    ): CloudJobStart {
        val config = currentConfig()
            ?: return CloudJobStart.Paused(CloudPauseReason.CONSENT_INVALID)
        // FallbackGuard applies only with a configured fallback
        // target (Gap 2: none yet); existing consent gate stands.
        retryAttempt = 0
        retryNotBeforeMs = 0L
        val baseline = baseline()
            ?: return CloudJobStart.Paused(CloudPauseReason.BASELINE_MISSING)
        // Engine identity depends on prompt composition (incl.
        // glossary), not payload; a fixed probe payload derives
        // the same digest every segment of this job will carry.
        return CloudJobStart.Ready(composer.compose(
            config = config,
            baseline = baseline,
            skill = null,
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
        ).engineIdentity.identityHash)
    }

    override fun provider(
        bookSha256: String,
        jobId: String,
        glossary: List<BookGlossaryEntry>,
        onPause: (CloudPause) -> Unit,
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
            markerProvider = { credentialStore.marker() },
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
            // Transport response carries no headers (zero-change
            // boundary); Retry-After source needs separate scope.
            retryAfterHeaderProvider = { null },
        ).also { lastProvider = it }
    }

    /**
     * WP-07 Home single-text provider on this factory's shared
     * coordinator/adapter/transport/request store. No duplicate
     * CloudRequestDatabase instance; consent/pause invariants live
     * in SingleTextCloudProvider (isConsented gate, OUTCOME_UNKNOWN
     * explicit-only, I8 cache bypass, no glossary).
     */
    fun singleTextProvider(
        onPause: (CloudPause) -> Unit,
    ): SingleTextCloudProvider {
        val config = currentConfig()
        return SingleTextCloudProvider(
            coordinator = CloudDispatchCoordinator(
                store = requestStore,
                adapter = OpenAiCompatibleAdapter(
                    transport, config?.providerId ?: ProviderId("cloud")),
                transport = transport,
                credentialProvider = { credentialStore.retrieve() },
                configProvider = { configStore.load() },
                markerProvider = { credentialStore.marker() },
            ),
            composer = composer,
            baseline = baseline(),
            configProvider = { currentConfig() },
            markerProvider = { credentialStore.marker() },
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

    override fun retry(pause: CloudPause) {
        // Explicit user action only (I5/D1); the next dispatch of
        // the same identity abandons the unknown record and links
        // the new attempt. Nothing is dispatched by this call
        // itself, and D4 pacing delays that next dispatch.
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
     * Returns null when not configured / no key. The secret copy
     * is wiped after the call and never logged. Result is never
     * consent and touches no request records.
     */
    fun testConnection(): TestConnectionOutcome? {
        val config = currentConfig() ?: return null
        val secret = when (val retrieval = credentialStore.retrieve()) {
            is CredentialRetrieval.Available -> retrieval.secret
            else -> return null
        }
        return try {
            OpenAiCompatibleAdapter(transport, config.providerId)
                .testConnection(config.endpoint, secret, config.modelId)
        } finally {
            secret.fill('\u0000')
        }
    }

    /** I9: fetch /models for saved config; empty on failure. */
    fun fetchModels(): List<String> {
        val config = currentConfig() ?: return emptyList()
        val secret = when (val retrieval = credentialStore.retrieve()) {
            is CredentialRetrieval.Available -> retrieval.secret
            else -> return emptyList()
        }
        return try {
            OpenAiCompatibleAdapter(transport, config.providerId)
                .listModels(config.endpoint, secret)
        } finally {
            secret.fill('\u0000')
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
                        context.applicationContext),
                ).also { sharedStore = it }
            }
    }
}
