package ai.voxnexus.mt.demo.cloud

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BaselineSkillAssetsTest {

    @Test
    fun parsesApprovedPlaceholderAsset() {
        val asset = BaselineSkillAssets.parseBaseline(
            "id: my-baseline\nversion: 1\n---\n" +
                "Write natural Myanmar. Keep names and numbers accurate.\n",
        )
        assertEquals("my-baseline", asset.id)
        assertEquals(1, asset.version)
        assertEquals(
            "Write natural Myanmar. Keep names and numbers accurate.",
            asset.body,
        )
    }

    @Test
    fun malformedAssetsFailClosed() {
        val bad = listOf(
            "",
            "version: 1\n---\nbody",
            "id: My-Baseline\nversion: 1\n---\nbody",
            "id: my-baseline\nversion: 0\n---\nbody",
            "id: my-baseline\nversion: x\n---\nbody",
            "id: my-baseline\nversion: 1\nbody without separator",
            "id: my-baseline\nversion: 1\n---\n   ",
        )
        for (text in bad) {
            assertTrue(
                "should reject: " + text.take(30),
                runCatching { BaselineSkillAssets.parseBaseline(text) }
                    .isFailure,
            )
        }
    }
}
