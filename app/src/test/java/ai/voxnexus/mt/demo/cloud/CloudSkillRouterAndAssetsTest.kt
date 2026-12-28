package ai.voxnexus.mt.demo.cloud

import ai.voxnexus.mt.demo.document.LanguagePair
import ai.voxnexus.mt.demo.glossary.GlossaryEntry as BookGlossaryEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class CloudSkillRouterAndAssetsTest {

    private val assetsRoot: File by lazy {
        listOf(File("src/main/assets"), File("app/src/main/assets"))
            .first { it.isDirectory }
    }

    private fun bundledLoader(): CloudSkillLoader = CloudSkillLoader { assetPath ->
        File(assetsRoot, assetPath).readText(Charsets.UTF_8)
    }

    private val config = CloudConfig(
        providerId = ProviderId("example-provider"),
        modelId = ModelId("example-model"),
        endpoint = NormalizedEndpoint.normalize("https://api.example.com/v1").getOrThrow(),
    )

    private val baseline = BaselineAsset(
        id = "my-baseline",
        version = 1,
        body = "Write natural Myanmar. Keep names and numbers accurate.",
    )

    @Test
    fun allBundledSkillAssetsArePureAsciiAndParseCleanly() {
        val skillsDir = File(assetsRoot, "cloud/skills")
        val assetFiles = skillsDir.listFiles { f -> f.isFile && f.name.endsWith(".txt") }
            ?.sortedBy { it.name }
            .orEmpty()
        assertEquals(8, assetFiles.size)

        for (file in assetFiles) {
            val bytes = file.readBytes()
            val nonAscii = bytes.count { (it.toInt() and 0xFF) > 0x7F }
            assertEquals("Expected pure ASCII file: ${file.name}", 0, nonAscii)
        }

        val loader = bundledLoader()
        val unescapedPattern = Regex("""\\u[0-9a-fA-F]{4}""")
        for (spec in CloudSkillCatalog.ALL) {
            val asset = loader.load(spec)
            assertEquals(spec.id, asset.id)
            assertEquals(spec.version, asset.version)
            assertTrue(asset.body.isNotBlank())
            assertFalse(
                "Leftover unicode escape in ${spec.id}",
                unescapedPattern.containsMatchIn(asset.body),
            )
            if (spec.requiresCnovelCommon) {
                assertTrue(
                    "Missing shared C-novel rules in ${spec.id}",
                    asset.body.contains("## Shared Chinese web-novel rules"),
                )
            }
        }
    }

    @Test
    fun unknownAndInternalCommonSkillIdsFailClosed() {
        val router = CloudSkillRouter(bundledLoader())

        assertEquals(
            CloudSkillResolution.Rejected.UnknownSkill("unknown-skill"),
            router.resolveForBook("unknown-skill", "my", optInConfirmed = true),
        )
        assertEquals(
            CloudSkillResolution.Rejected.UnknownSkill(CloudSkillCatalog.CNOVEL_COMMON_ID),
            router.resolveForBook(CloudSkillCatalog.CNOVEL_COMMON_ID, "my", optInConfirmed = true),
        )
        assertEquals(
            CloudSkillResolution.Rejected.UnknownSkill("../baseline/baseline-my-v1"),
            router.resolveForBook("../baseline/baseline-my-v1", "my", optInConfirmed = true),
        )
    }

    @Test
    fun myaThanTintEnforcesAllFourGuardrails() {
        val router = CloudSkillRouter(bundledLoader())
        val mttId = CloudSkillCatalog.MYA_THAN_TINT_ID

        assertEquals(
            CloudSkillResolution.None,
            router.resolveForBook(null, "my", optInConfirmed = false),
        )
        assertEquals(
            CloudSkillResolution.Rejected.ConfirmationRequired(mttId),
            router.resolveForBook(mttId, "my", optInConfirmed = false),
        )
        assertEquals(
            CloudSkillResolution.Rejected.TargetMismatch(mttId, "my", "en"),
            router.resolveForBook(mttId, "en", optInConfirmed = true),
        )
        assertEquals(
            CloudSkillResolution.Rejected.SurfaceBlocked(mttId),
            router.resolveForSingleText(mttId),
        )

        val resolved = router.resolveForBook(mttId, "my", optInConfirmed = true)
        assertTrue(resolved is CloudSkillResolution.Resolved)
        val body = (resolved as CloudSkillResolution.Resolved).asset.body
        assertTrue(body.contains("Mya Than Tint"))
        assertTrue(body.length > 15_000)
    }

    @Test
    fun defaultNoneSelectionPreservesPinnedBookPromptHash() {
        val router = CloudSkillRouter(bundledLoader())
        val resolution = router.resolveForBook(null, "my")
        assertEquals(CloudSkillResolution.None, resolution)

        val composed = PromptComposer().compose(
            config = config,
            baseline = baseline,
            skill = null,
            tone = null,
            genre = null,
            glossary = null,
            contextPolicyId = null,
            contextPolicyVersion = null,
            contextText = null,
            sourceLanguage = "en",
            targetLanguage = "my",
            sourcePayload = "Hello XEM1X world XEM2X.",
        )
        assertEquals(
            "97bd080ca91521ce1bdefeb68c409fe12f87656c5763c5d85a096271e1ad1fc0",
            composed.engineIdentity.promptHash.value,
        )
    }

    @Test
    fun selectedSkillUpdatesIdentityAndPreservesAccuracyAndGlossaryWithoutPreReplacement() {
        val router = CloudSkillRouter(bundledLoader())
        val wuxia = (router.resolveForBook("sagar-wuxia", "my") as CloudSkillResolution.Resolved).asset
        val xianxia = (router.resolveForBook("sagar-xianxia", "my") as CloudSkillResolution.Resolved).asset
        val glossary = listOf(GlossaryEntry("Jianghu", "Martial World"))
        val sourceLine = "Jianghu legends never fade XEM1X."

        val baseComposed = PromptComposer().compose(
            config = config,
            baseline = baseline,
            skill = null,
            tone = null,
            genre = null,
            glossary = glossary,
            contextPolicyId = null,
            contextPolicyVersion = null,
            contextText = null,
            sourceLanguage = "en",
            targetLanguage = "my",
            sourcePayload = sourceLine,
        )
        val wuxiaComposed = PromptComposer().compose(
            config = config,
            baseline = baseline,
            skill = wuxia,
            tone = null,
            genre = null,
            glossary = glossary,
            contextPolicyId = null,
            contextPolicyVersion = null,
            contextText = null,
            sourceLanguage = "en",
            targetLanguage = "my",
            sourcePayload = sourceLine,
        )
        val xianxiaComposed = PromptComposer().compose(
            config = config,
            baseline = baseline,
            skill = xianxia,
            tone = null,
            genre = null,
            glossary = glossary,
            contextPolicyId = null,
            contextPolicyVersion = null,
            contextText = null,
            sourceLanguage = "en",
            targetLanguage = "my",
            sourcePayload = sourceLine,
        )

        assertEquals(sourceLine, wuxiaComposed.userText)
        assertEquals(SkillId("sagar-wuxia"), wuxiaComposed.engineIdentity.skillId)
        assertEquals(SkillVersion("3"), wuxiaComposed.engineIdentity.skillVersion)
        assertNotEquals(baseComposed.engineIdentity.identityHash, wuxiaComposed.engineIdentity.identityHash)
        assertNotEquals(wuxiaComposed.engineIdentity.identityHash, xianxiaComposed.engineIdentity.identityHash)
        assertTrue(
            wuxiaComposed.systemText.indexOf("[accuracy]") <
                wuxiaComposed.systemText.indexOf("[baseline:"),
        )
        assertTrue(
            wuxiaComposed.systemText.indexOf("[baseline:") <
                wuxiaComposed.systemText.indexOf("[skill:sagar-wuxia/3]"),
        )
        assertTrue(
            wuxiaComposed.systemText.indexOf("[skill:sagar-wuxia/3]") <
                wuxiaComposed.systemText.indexOf("[glossary]\nJianghu -> Martial World"),
        )
    }

    @Test
    fun malformedOrMissingAssetFailsClosed() {
        val badEscapeRouter = CloudSkillRouter(
            CloudSkillLoader { "id: sagar-wuxia\nversion: 3\n---\nbad \\u12 escape" },
        )
        val badResult = badEscapeRouter.resolveForBook("sagar-wuxia", "my")
        assertTrue(badResult is CloudSkillResolution.Rejected.LoadFailed)

        val unavailableRouter = CloudSkillRouter(CloudSkillLoader.unavailable())
        val missingResult = unavailableRouter.resolveForBook("sagar-translated-lit", "my")
        assertTrue(missingResult is CloudSkillResolution.Rejected.LoadFailed)
    }

    @Test
    fun cloudBookDispatchFactoryEnforcesSkillGuardsAndDifferentiatesJobDigests() {
        val factory = CloudBookDispatchFactory(
            configProvider = { CloudConfigLoad.Loaded(config) },
            secretKeyStore = object : SecretKeyStore {
                override fun put(providerId: String, rawKey: String) = StoredSecretMeta(true, "\u2022\u2022\u2022\u2022test", 1L)
                override fun delete(providerId: String) {}
                override fun getMeta(providerId: String) = StoredSecretMeta(true, "\u2022\u2022\u2022\u2022test", 1L)
                override fun readForExecution(providerId: String): CharArray = "dummy".toCharArray()
                override fun marker(providerId: String): Long = 7L
            },
            legacyCredentialStore = null,
            consentStore = object : ConsentStore {
                override fun record(): ConsentRecord? = null
                override fun grant(record: ConsentRecord) {}
                override fun revoke() {}
                override fun isConsented(config: CloudConfig, credentialMarker: Long): Boolean = true
            },
            modeStore = object : AppModeStore {
                override fun load(): AppMode = AppMode.CLOUD
                override fun save(mode: AppMode) {}
            },
            transport = object : CloudTransport {
                override fun post(request: CloudHttpRequest, requestId: String?): CloudHttpResponse =
                    throw UnsupportedOperationException()
            },
            requestStoreProvider = { throw UnsupportedOperationException() },
            baselineProvider = { baseline },
            skillRouter = CloudSkillRouter(bundledLoader()),
        )

        val glossary = listOf(BookGlossaryEntry("g1", "en", "my", "Dao", "Way"))
        val myPair = LanguagePair("en", "my")
        val enPair = LanguagePair("my", "en")

        val defaultStart = factory.jobStart(myPair, glossary)
        val wuxiaStart = factory.jobStart(myPair, glossary, "sagar-wuxia", highTokenSkillConfirmed = false)
        val unconfirmedMtt = factory.jobStart(
            myPair,
            glossary,
            CloudSkillCatalog.MYA_THAN_TINT_ID,
            highTokenSkillConfirmed = false,
        )
        val targetMismatchMtt = factory.jobStart(
            enPair,
            glossary,
            CloudSkillCatalog.MYA_THAN_TINT_ID,
            highTokenSkillConfirmed = true,
        )
        val confirmedMtt = factory.jobStart(
            myPair,
            glossary,
            CloudSkillCatalog.MYA_THAN_TINT_ID,
            highTokenSkillConfirmed = true,
        )

        assertTrue(defaultStart is CloudJobStart.Ready)
        assertTrue(wuxiaStart is CloudJobStart.Ready)
        assertTrue(confirmedMtt is CloudJobStart.Ready)
        assertEquals(CloudJobStart.Paused(CloudPauseReason.NOT_DISPATCHED), unconfirmedMtt)
        assertEquals(CloudJobStart.Paused(CloudPauseReason.NOT_DISPATCHED), targetMismatchMtt)

        val baseDigest = (defaultStart as CloudJobStart.Ready).digest
        val wuxiaDigest = (wuxiaStart as CloudJobStart.Ready).digest
        val mttDigest = (confirmedMtt as CloudJobStart.Ready).digest
        assertNotEquals(baseDigest, wuxiaDigest)
        assertNotEquals(baseDigest, mttDigest)
        assertNotEquals(wuxiaDigest, mttDigest)
    }
}
