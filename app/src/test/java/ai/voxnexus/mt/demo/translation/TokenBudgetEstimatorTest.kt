package ai.voxnexus.mt.demo.translation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TokenBudgetEstimatorTest {
    @Test
    fun emptyAndBlankEstimateToZero() {
        assertEquals(0, TokenBudgetEstimator.estimateTokens(""))
        assertEquals(0, TokenBudgetEstimator.estimateTokens("   \t\n  "))
    }

    @Test
    fun englishCjkJapaneseThaiMyanmarAndMixedEstimatesAreSaneAndMonotonic() {
        val english640 = "a".repeat(640)
        val englishEst = TokenBudgetEstimator.estimateTokens(english640)
        assertTrue("Expected English 640 chars in 150..170 tokens, got $englishEst", englishEst in 150..170)

        // 200 CJK / Japanese / Thai / Myanmar code points should clearly exceed 180 estimated tokens
        val chinese200 = "\u4e2d".repeat(200)
        val japanese200 = "\u3042".repeat(200)
        val thai200 = "\u0e01".repeat(200)
        val myanmar200 = "\u1000".repeat(200)
        for (sample in listOf(chinese200, japanese200, thai200, myanmar200)) {
            val est = TokenBudgetEstimator.estimateTokens(sample)
            assertTrue("Expected non-ASCII 200 chars in 220..260 tokens, got $est", est in 220..260)
        }

        // Script-aware estimator must flag CJK/Thai/Myanmar at 200 chars > ASCII 640 chars
        assertTrue(TokenBudgetEstimator.estimateTokens(chinese200) > englishEst)
        assertTrue(TokenBudgetEstimator.estimateTokens(thai200) > englishEst)
        assertTrue(TokenBudgetEstimator.estimateTokens(myanmar200) > englishEst)

        val mixed = "Chapter 1: \u7b2c\u4e00\u7ae0 \u1021\u1001\u1014\u103a\u1038 \u0e1a\u0e17\u0e17\u0e35\u0e48"
        val mixedMore = "$mixed more text \u66f4\u591a"
        assertTrue(TokenBudgetEstimator.estimateTokens(mixed) > 0)
        assertTrue(TokenBudgetEstimator.estimateTokens(mixedMore) >= TokenBudgetEstimator.estimateTokens(mixed))

        // Monotonicity across scripts
        val prefix = "\u8fd9\u662f\u4e00\u6bb5\u4e2d\u6587"
        val extended = "$prefix\u548c\u66f4\u591a\u5185\u5bb9 hello world"
        assertTrue(TokenBudgetEstimator.estimateTokens(extended) > TokenBudgetEstimator.estimateTokens(prefix))
    }

    @Test
    fun placeholderCostAndPrefixCuttingProtectTokenAndSurrogateBoundaries() {
        val plain = "Hello world."
        val withPlaceholder = "Hello XURL1X world XBOLD1X test XBOLDEND1X."
        val plainCost = TokenBudgetEstimator.estimateTokens(plain)
        val withCost = TokenBudgetEstimator.estimateTokens(withPlaceholder)
        assertTrue("Placeholders must increase estimated cost", withCost >= plainCost + 12)

        // prefixEndForTokenBudget must never cut inside XURL123X
        val source = "abcd XURL123X efghijkl"
        for (budget in 1..20) {
            val cut = TokenBudgetEstimator.prefixEndForTokenBudget(source, budget)
            assertTrue(cut in 1..source.length)
            val match = TokenBudgetEstimator.PLACEHOLDER_TOKEN_REGEX.find(source)!!
            val tokenStart = match.range.first
            val tokenEnd = match.range.last + 1
            assertFalse(
                "Cut $cut landed strictly inside ${match.value} ($tokenStart..$tokenEnd) for budget=$budget",
                cut in (tokenStart + 1) until tokenEnd,
            )
        }

        // Surrogate pair (U+1F600) must never be split across UTF-16 code units
        val emojiPair = "\uD83D\uDE00\uD83D\uDE01\uD83D\uDE02"
        val cutEmoji = TokenBudgetEstimator.prefixEndForTokenBudget(emojiPair, 1)
        assertEquals(0, cutEmoji % 2)
    }
}
