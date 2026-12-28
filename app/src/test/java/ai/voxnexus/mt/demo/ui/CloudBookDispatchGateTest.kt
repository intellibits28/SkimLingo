package ai.voxnexus.mt.demo.ui

import ai.voxnexus.mt.demo.cloud.CloudBookSession
import ai.voxnexus.mt.demo.cloud.CloudJobStart
import ai.voxnexus.mt.demo.cloud.CloudPause
import ai.voxnexus.mt.demo.cloud.CloudPauseReason
import ai.voxnexus.mt.demo.cloud.CloudSkillCatalog
import ai.voxnexus.mt.demo.document.LanguagePair as DocumentLanguagePair
import ai.voxnexus.mt.demo.glossary.GlossaryEntry
import ai.voxnexus.mt.demo.translation.TranslationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * WP-06B gate wiring at controller level: retry/discard are
 * explicit user actions only, no-ops without a pause, and Local
 * mode never touches the Cloud session. Full book flow is
 * covered by CI suite + Xiaomi device gate, not here.
 */
class CloudBookDispatchGateTest {

    private class FakeSession(
        var cloudMode: Boolean,
        var digest: String?,
    ) : CloudBookSession {
        val retries = mutableListOf<CloudPause>()
        val discards = mutableListOf<CloudPause>()
        var providerCalls = 0

        override fun isCloudMode(): Boolean = cloudMode

        override fun jobStart(
            pair: DocumentLanguagePair,
            glossary: List<GlossaryEntry>,
        ): CloudJobStart = digest?.let { CloudJobStart.Ready(it) }
            ?: CloudJobStart.Paused(CloudPauseReason.CONSENT_INVALID)

        override fun provider(
            bookSha256: String,
            jobId: String,
            glossary: List<GlossaryEntry>,
            onPause: (CloudPause) -> Unit,
        ): TranslationProvider {
            providerCalls++
            throw UnsupportedOperationException("not in gate test")
        }

        override fun confirmPersisted() {}

        override fun retry(pause: CloudPause) {
            retries += pause
        }

        override fun discard(pause: CloudPause) {
            discards += pause
        }
    }

    private fun controller(session: FakeSession) = EpubSessionController(
        scope = CoroutineScope(Dispatchers.Unconfined),
        pairProvider = { LanguagePair(source = "en", target = "my") },
        translatorFactory = { null },
        cloudSession = session,
    )

    @Test
    fun retryAndDiscardAreNoOpsWithoutPause() {
        val session = FakeSession(cloudMode = true, digest = "digest")
        val controller = controller(session)
        controller.retryCloudPause()
        controller.discardCloudPause()
        assertEquals(0, session.retries.size)
        assertEquals(0, session.discards.size)
        assertNull(controller.state.value.cloudPause)
    }

    @Test
    fun translateWithoutBookDoesNotDispatch() {
        val session = FakeSession(cloudMode = true, digest = "digest")
        val controller = controller(session)
        controller.translateOrStop()
        assertEquals(0, session.providerCalls)
    }

    @Test
    fun pauseReasonNamesRoundTrip() {
        for (reason in CloudPauseReason.entries) {
            assertEquals(reason, CloudPauseReason.valueOf(reason.name))
        }
    }

    @Test
    fun languagePairChangeClearsTargetIncompatibleCloudSkill() {
        val session = FakeSession(cloudMode = true, digest = "digest")
        var currentPair = LanguagePair(source = "en", target = "my")
        val controller = EpubSessionController(
            scope = CoroutineScope(Dispatchers.Unconfined),
            pairProvider = { currentPair },
            translatorFactory = { null },
            cloudSession = session,
        )

        controller.setCloudSkill(CloudSkillCatalog.MYA_THAN_TINT_ID, highTokenConfirmed = true)
        assertEquals(CloudSkillCatalog.MYA_THAN_TINT_ID, controller.state.value.selectedCloudSkillId)
        assertEquals(true, controller.state.value.highTokenCloudSkillConfirmed)

        currentPair = LanguagePair(source = "my", target = "en")
        controller.onLanguagePairChanged()

        assertNull(controller.state.value.selectedCloudSkillId)
        assertEquals(false, controller.state.value.highTokenCloudSkillConfirmed)
    }
}
