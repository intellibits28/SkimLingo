package ai.voxnexus.mt.demo.ui

import ai.voxnexus.mt.demo.R
import ai.voxnexus.mt.demo.cloud.FileUserCloudSkillStore
import ai.voxnexus.mt.demo.cloud.UserCloudSkillValidator
import ai.voxnexus.mt.demo.persistence.InMemoryEpubPersistenceStore
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class EpubCustomSkillSessionTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun importAddsCustomSkillWithoutAutoSelectingAndMapsErrors() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val store = FileUserCloudSkillStore(tempFolder.newFolder("skills"))
        var currentPair = LanguagePair("en", "my")
        val controller = EpubSessionController(
            scope = this,
            pairProvider = { currentPair },
            translatorFactory = { null },
            ioDispatcher = dispatcher,
            defaultDispatcher = dispatcher,
            persistenceStore = InMemoryEpubPersistenceStore(),
            userSkillStore = store,
        )

        controller.importUserCloudSkill(
            rawBytes = "id: story-tone\nversion: 1\nlabel: Story Tone\ntarget: my\n---\nKeep dialogue vivid."
                .toByteArray(Charsets.UTF_8),
            fileName = "story-tone.md",
        )
        advanceUntilIdle()

        val stateAfterImport = controller.state.value
        assertEquals(listOf("custom-story-tone"), stateAfterImport.userCloudSkills.map { it.id })
        assertNull(stateAfterImport.selectedCloudSkillId)
        assertFalse(stateAfterImport.highTokenCloudSkillConfirmed)
        assertEquals(R.string.cloud_skill_imported, stateAfterImport.cloudSkillStatus?.id)

        // Unsupported extension surfaces extension error without mutating valid list
        controller.importUserCloudSkill("text".toByteArray(Charsets.UTF_8), "bad.pdf")
        advanceUntilIdle()
        assertEquals(R.string.cloud_skill_error_extension, controller.state.value.cloudSkillStatus?.id)
        assertEquals(listOf("custom-story-tone"), controller.state.value.userCloudSkills.map { it.id })

        // Explicit cap / too large notifications
        controller.notifyUserCloudSkillTooLarge()
        assertEquals(R.string.cloud_skill_error_too_large, controller.state.value.cloudSkillStatus?.id)
        controller.notifyUserCloudSkillIoError()
        assertEquals(R.string.cloud_skill_error_io, controller.state.value.cloudSkillStatus?.id)

        // Fill up to limit (20) and check limit error
        for (i in 2..UserCloudSkillValidator.MAX_IMPORTED_SKILLS) {
            controller.importUserCloudSkill("Body $i".toByteArray(Charsets.UTF_8), "extra-$i.txt")
            advanceUntilIdle()
        }
        controller.importUserCloudSkill("Overflow".toByteArray(Charsets.UTF_8), "overflow.txt")
        advanceUntilIdle()
        assertEquals(R.string.cloud_skill_error_limit, controller.state.value.cloudSkillStatus?.id)
    }

    @Test
    fun deleteAndLanguagePairMismatchClearActiveCustomSelection() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val store = FileUserCloudSkillStore(tempFolder.newFolder("skills-reset"))
        var currentPair = LanguagePair("en", "my")
        val controller = EpubSessionController(
            scope = this,
            pairProvider = { currentPair },
            translatorFactory = { null },
            ioDispatcher = dispatcher,
            defaultDispatcher = dispatcher,
            persistenceStore = InMemoryEpubPersistenceStore(),
            userSkillStore = store,
        )

        controller.importUserCloudSkill(
            rawBytes = "id: my-only\nversion: 1\ntarget: my\n---\nNatural Burmese prose."
                .toByteArray(Charsets.UTF_8),
            fileName = "my-only.md",
        )
        advanceUntilIdle()

        controller.setCloudSkill("custom-my-only", highTokenConfirmed = true)
        assertEquals("custom-my-only", controller.state.value.selectedCloudSkillId)
        assertTrue(controller.state.value.highTokenCloudSkillConfirmed)

        // Switching target away from "my" clears custom skill selection + confirmation
        currentPair = LanguagePair("my", "en")
        controller.onLanguagePairChanged()
        assertNull(controller.state.value.selectedCloudSkillId)
        assertFalse(controller.state.value.highTokenCloudSkillConfirmed)

        // Re-select on matching pair, then delete -> resets to None + sets deleted status
        currentPair = LanguagePair("en", "my")
        controller.setCloudSkill("custom-my-only", highTokenConfirmed = true)
        controller.deleteUserCloudSkill("custom-my-only")
        advanceUntilIdle()

        assertTrue(controller.state.value.userCloudSkills.isEmpty())
        assertNull(controller.state.value.selectedCloudSkillId)
        assertFalse(controller.state.value.highTokenCloudSkillConfirmed)
        assertEquals(R.string.cloud_skill_deleted, controller.state.value.cloudSkillStatus?.id)
    }
}
