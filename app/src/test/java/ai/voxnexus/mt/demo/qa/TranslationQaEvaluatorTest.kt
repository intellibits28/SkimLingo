package ai.voxnexus.mt.demo.qa

import ai.voxnexus.mt.demo.document.BlockId
import ai.voxnexus.mt.demo.document.BlockStatus
import ai.voxnexus.mt.demo.document.BlockStructure
import ai.voxnexus.mt.demo.document.ContentBlock
import ai.voxnexus.mt.demo.document.ContentKind
import ai.voxnexus.mt.demo.document.DocumentId
import ai.voxnexus.mt.demo.document.LanguagePair
import ai.voxnexus.mt.demo.document.Separation
import ai.voxnexus.mt.demo.document.SourceLocation
import ai.voxnexus.mt.demo.document.SourceRevision
import ai.voxnexus.mt.demo.document.TranslationRecord
import ai.voxnexus.mt.demo.document.TranslationWarning
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TranslationQaEvaluatorTest {
    private val enToMy = LanguagePair("en", "my")

    @Test
    fun repetitionLoopDetectsStalledBurmeseTokensPhrasesAndUnspacedLoops() {
        val sirToken = "\u1006\u101B\u102C\u104A"
        val looped = (1..20).joinToString(" ") { sirToken } +
            " \u101F\u102F \u101E\u1030\u1019\u1000 \u1019\u1031\u1038\u1001\u1032\u1037\u101E\u100A\u103A\u104B"
        val loopReport = TranslationQaEvaluator.evaluateText(
            sourceText = "\"Are you better now, sir?\" said she.",
            translatedText = looped,
            pair = enToMy,
        )
        assertFalse(loopReport.passed)
        assertTrue(QaFlagReason.REPETITION_LOOP in loopReport.reasons)

        val phraseLoop = ("\u1000\u103C\u1031\u102C\u1000\u103A\u101C\u1014\u103A\u1037\u101E\u1031\u102C \u101C\u1030\u1019\u103B\u102C\u1038 ").repeat(4)
        val phraseReport = TranslationQaEvaluator.evaluateText(
            sourceText = "The frightened crowd stood outside the inn.",
            translatedText = phraseLoop,
            pair = enToMy,
        )
        assertTrue(QaFlagReason.REPETITION_LOOP in phraseReport.reasons)

        val validProse = "\u101E\u1030\u101E\u100A\u103A \u101E\u1030\u104F \u101E\u1030\u1004\u101A\u103A\u1001\u103B\u1004\u103A\u1038\u1019\u103B\u102C\u1038\u1000\u102D\u102F \u1010\u1015\u103A\u1001\u103B\u1000\u103A\u1015\u103C\u102E\u1038 \u1021\u102D\u1019\u103A\u101E\u102D\u102F\u1037 \u1015\u103C\u1014\u103A\u101C\u102C\u1001\u1032\u1037\u101E\u100A\u103A\u104B"
        val cleanReport = TranslationQaEvaluator.evaluateText(
            sourceText = "He packed his things and returned home quickly.",
            translatedText = validProse,
            pair = enToMy,
        )
        assertTrue("Expected clean prose to pass, got ${cleanReport.reasons}", cleanReport.passed)
    }

    @Test
    fun emptyOrTooShortAndShortLabelGuardBehaveDeterministically() {
        val emptyReport = TranslationQaEvaluator.evaluateText("Hello world.", "   ", enToMy)
        assertTrue(QaFlagReason.EMPTY_OR_TOO_SHORT in emptyReport.reasons)

        val truncatedReport = TranslationQaEvaluator.evaluateText(
            sourceText = "This long narrative paragraph explains every detail carefully from dawn until dusk.",
            translatedText = "\u101E\u1030\u101E\u100A\u103A\u104B",
            pair = enToMy,
        )
        assertTrue(QaFlagReason.EMPTY_OR_TOO_SHORT in truncatedReport.reasons)

        val shortInitialism = TranslationQaEvaluator.evaluateText(
            sourceText = "R.W.",
            translatedText = "R.W.",
            pair = enToMy,
        )
        assertTrue(shortInitialism.passed)
    }

    @Test
    fun sourceScriptBleedDetectsUntranslatedProseButAllowsKeepTermsAndShortProperNames() {
        val leakedEnglish = TranslationQaEvaluator.evaluateText(
            sourceText = "When I recovered I found myself surrounded by the people of the inn.",
            translatedText = "When I recovered I found myself surrounded by the people of the inn.",
            pair = enToMy,
        )
        assertTrue(QaFlagReason.SOURCE_SCRIPT_BLEED in leakedEnglish.reasons)

        val validWithProperNoun = TranslationQaEvaluator.evaluateText(
            sourceText = "I read Volney's Ruins of Empires in Geneva.",
            translatedText = "\u1000\u103B\u103D\u1014\u103A\u102F\u1015\u103A\u101E\u100A\u103A \u1002\u103B\u1014\u102E\u1017\u102C\u1019\u103C\u102D\u102F\u1037\u1010\u103D\u1004\u103A Volney's Ruins of Empires \u1005\u102C\u1021\u102F\u1015\u103A\u1000\u102D\u102F \u1016\u1010\u103A\u101B\u103E\u102F\u1001\u1032\u1037\u101E\u100A\u103A\u104B",
            pair = enToMy,
        )
        assertFalse(QaFlagReason.SOURCE_SCRIPT_BLEED in validWithProperNoun.reasons)

        val keepTermExplicit = TranslationQaEvaluator.evaluateText(
            sourceText = "The ship Neptune sailed past SkimLingo Bay today.",
            translatedText = "\u101E\u1018\u103A\u1039\u1018\u1031\u102C Neptune \u101E\u100A\u103A SkimLingo Bay \u1000\u102D\u102F \u1016\u103C\u1010\u103A\u101E\u1014\u103A\u1038\u1001\u1032\u1037\u101E\u100A\u103A\u104B",
            pair = enToMy,
            keepTerms = setOf("Neptune", "SkimLingo Bay"),
        )
        assertTrue(keepTermExplicit.passed)
    }

    @Test
    fun numberMismatchNormalizesMyanmarAndAsciiDigits() {
        val matchingMyanmarDigits = TranslationQaEvaluator.evaluateText(
            sourceText = "In 1818, 2,500 people sailed across the northern sea.",
            translatedText = "\u1041\u1048\u1041\u1048 \u1001\u102F\u1014\u103E\u1005\u103A\u1010\u103D\u1004\u103A \u101C\u1030\u1026\u1038\u101B\u1031 \u1042\u1045\u1040\u1040 \u101E\u100A\u103A \u1015\u1004\u103A\u101C\u101A\u103A\u1000\u102D\u102F \u1016\u103C\u1010\u103A\u101E\u1014\u103A\u1038\u1001\u1032\u1037\u101E\u100A\u103A\u104B",
            pair = enToMy,
        )
        assertTrue(matchingMyanmarDigits.passed)

        val mismatchedDigits = TranslationQaEvaluator.evaluateText(
            sourceText = "In 1818, 2500 people arrived at port.",
            translatedText = "\u1041\u1049\u1041\u1048 \u1001\u102F\u1014\u103E\u1005\u103A\u1010\u103D\u1004\u103A \u101C\u1030 \u1042\u1045\u1040\u1040 \u101B\u1031\u102C\u1000\u103A\u101B\u103E\u102D\u1001\u1032\u1037\u101E\u100A\u103A\u104B",
            pair = enToMy,
        )
        assertTrue(QaFlagReason.NUMBER_MISMATCH in mismatchedDigits.reasons)
    }

    @Test
    fun burmeseRegisterMixFlagsNarrativeMixingButIgnoresQuotedDialogue() {
        val mixedNarrative = TranslationQaEvaluator.evaluateText(
            sourceText = "He walked down the lane. Then he went away quickly.",
            translatedText = "\u101E\u1030\u101E\u100A\u103A \u101C\u1019\u103A\u1038\u1021\u1010\u102D\u102F\u1004\u103A\u1038 \u101C\u103B\u103E\u1031\u102C\u1000\u103A\u101C\u102C\u1001\u1032\u1037\u101E\u100A\u103A\u104B \u1011\u102D\u102F\u1037\u1014\u1031\u102C\u1000\u103A \u101E\u1030 \u1011\u103D\u1000\u103A\u101E\u103D\u102C\u1038\u1010\u101A\u103A\u104B",
            pair = enToMy,
        )
        assertTrue(QaFlagReason.BURMESE_REGISTER_MIX in mixedNarrative.reasons)

        val literaryWithQuotedSpeech = TranslationQaEvaluator.evaluateText(
            sourceText = "\"I will go,\" he said. Then he left the room.",
            translatedText = "\"\u1000\u103B\u103D\u1014\u103A\u1010\u1031\u102C\u103A \u101E\u103D\u102C\u1038\u1019\u101A\u103A\" \u101F\u102F \u101E\u1030\u1000 \u1015\u103C\u1031\u102C\u1001\u1032\u1037\u101E\u100A\u103A\u104B \u1011\u102D\u102F\u1037\u1014\u1031\u102C\u1000\u103A \u1021\u1001\u1014\u103A\u1038\u1019\u103E \u1011\u103D\u1000\u103A\u1001\u103D\u102C\u101E\u103D\u102C\u1038\u101E\u100A\u103A\u104B",
            pair = enToMy,
        )
        assertTrue(literaryWithQuotedSpeech.passed)

        val colloquialWithMidSentenceParticlesAndName = TranslationQaEvaluator.evaluateText(
            sourceText = "That person knows his own name and went home today.",
            translatedText = "\u1011\u102D\u102F\u101E\u1030\u101E\u100A\u103A \u101E\u1030\u104F \u1021\u1019\u100A\u103A\u1000\u102D\u102F \u101E\u102D\u1015\u103C\u102E\u1038 \u1012\u102E\u1014\u1031\u1037 \u1021\u102D\u1019\u103A\u1015\u103C\u1014\u103A\u101E\u103D\u102C\u1038\u1010\u101A\u103A\u104B",
            pair = enToMy,
        )
        assertTrue(QaFlagReason.BURMESE_REGISTER_MIX !in colloquialWithMidSentenceParticlesAndName.reasons)
    }

    @Test
    fun unexpectedCjkLeakageFlaggedUnlessSourceTargetOrGlossaryAllowsIt() {
        val leaked = TranslationQaEvaluator.evaluateText(
            sourceText = "Our situation is particularly difficult right now.",
            translatedText = "\u1000\u103B\u103D\u1014\u103A\u1010\u1031\u102C\u103A\u1010\u102D\u102F\u1037\u101B\u1032\u1037\u1021\u1014\u1031\u1021\u1011\u7279\u522B\u662F",
            pair = enToMy,
        )
        assertTrue(QaFlagReason.SOURCE_SCRIPT_BLEED in leaked.reasons)

        val chineseSourceAllowed = TranslationQaEvaluator.evaluateText(
            sourceText = "\u6211\u4EEC\u7684\u60C5\u51B5\u7279\u522B\u662F\u5982\u6B64\u3002",
            translatedText = "\u1000\u103B\u103D\u1014\u103A\u1010\u1031\u102C\u103A\u1010\u102D\u102F\u1037\u101B\u1032\u1037\u1021\u1014\u1031\u1021\u1011\u7279\u522B\u662F",
            pair = LanguagePair("zh", "my"),
        )
        assertTrue(QaFlagReason.SOURCE_SCRIPT_BLEED !in chineseSourceAllowed.reasons)

        val glossaryProtectedAllowed = TranslationQaEvaluator.evaluateText(
            sourceText = "Bring \u7279\u522B\u662F home.",
            translatedText = "\u1021\u102D\u1019\u103A\u101E\u102D\u102F\u1037 \u7279\u522B\u662F \u101A\u1030\u101C\u102C\u1015\u102B\u104B",
            pair = enToMy,
            keepTerms = setOf("\u7279\u522B\u662F"),
        )
        assertTrue(QaFlagReason.SOURCE_SCRIPT_BLEED !in glossaryProtectedAllowed.reasons)
    }

    @Test
    fun orphanDependentMarksAndDottedCircleFlaggedWhileValidKywanNupPasses() {
        val orphanVowelI = TranslationQaEvaluator.evaluateText(
            sourceText = "It may have gone away there.",
            translatedText = "\u101E\u103D\u102C\u1038\u1001\u1032\u1037 \u102D\u101B\u1014\u102D\u102F\u1004\u103A\u101E\u100A\u103A\u104B",
            pair = enToMy,
        )
        assertTrue(QaFlagReason.NON_UNICODE_ZAWGYI in orphanVowelI.reasons)

        val literalDottedCircle = TranslationQaEvaluator.evaluateText(
            sourceText = "He went away quickly.",
            translatedText = "\u101E\u103D\u102C\u1038\u1001\u1032\u1037 \u25CC\u102D\u101B\u101E\u100A\u103A\u104B",
            pair = enToMy,
        )
        assertTrue(QaFlagReason.NON_UNICODE_ZAWGYI in literalDottedCircle.reasons)

        val validKywanNup = TranslationQaEvaluator.evaluateText(
            sourceText = "I will be there with you today.",
            translatedText = "\u1000\u103B\u103D\u1014\u103A\u102F\u1015\u103A \u1012\u102E\u1014\u1031\u1037 \u1019\u1004\u103A\u1039\u1002\u101C\u102C\u1015\u102B\u104B",
            pair = enToMy,
        )
        assertTrue(validKywanNup.passed)
    }

    @Test
    fun nonUnicodeZawgyiAndPlaceholderIntegrityAndCodecWorkCorrectly() {
        val zawgyiPua = TranslationQaEvaluator.evaluateText(
            sourceText = "Welcome to the harbor town.",
            translatedText = "\u1019\u1004\u103A\u1039\u1002\u101C\u102C\uE001\u1015\u102B\u104B",
            pair = enToMy,
        )
        assertTrue(QaFlagReason.NON_UNICODE_ZAWGYI in zawgyiPua.reasons)

        val zawgyiVisualE = TranslationQaEvaluator.evaluateText(
            sourceText = "He opened the door slowly.",
            translatedText = "\u1031\u101E\u102C\u1010\u1036\u1001\u102B\u1038\u1000\u102D\u102F \u1016\u103D\u1004\u103A\u1037\u1001\u1032\u1037\u101E\u100A\u103A\u104B",
            pair = enToMy,
        )
        assertTrue(QaFlagReason.NON_UNICODE_ZAWGYI in zawgyiVisualE.reasons)

        val leakedPlaceholder = TranslationQaEvaluator.evaluateText(
            sourceText = "Plain sentence without tokens.",
            translatedText = "\u101B\u102D\u102F\u1038\u101B\u103E\u1004\u103A\u1038\u101E\u1031\u102C \u1005\u102C\u1000\u103C\u1031\u102C\u1004\u103A\u1038 XNAME1X\u104B",
            pair = enToMy,
        )
        assertTrue(QaFlagReason.PLACEHOLDER_INTEGRITY in leakedPlaceholder.reasons)

        val block = ContentBlock(
            id = BlockId("b1"),
            order = 0,
            kind = ContentKind.PARAGRAPH,
            sourceText = "Hello XEM1X world XEMEND1X.",
            sourceLocation = SourceLocation("ch1.xhtml#p[0]"),
            structure = BlockStructure(Separation.PARAGRAPH, parentKey = "ch1.xhtml"),
            expectedPlaceholders = listOf("XEM1X", "XEMEND1X"),
        )
        val record = TranslationRecord(
            documentId = DocumentId("d1"),
            blockId = block.id,
            sourceRevision = SourceRevision("r1"),
            sourceHash = block.sourceHash,
            pair = enToMy,
            status = BlockStatus.COMPLETED,
            translatedText = "\u1019\u1004\u103A\u1039\u1002\u101C\u102C \u1000\u1019\u1039\u1018\u102C\u104B",
            warnings = listOf(TranslationWarning.INLINE_MARKUP_DROPPED),
        )
        val droppedReport = TranslationQaEvaluator.evaluate(block, record, enToMy)
        assertEquals(listOf(QaFlagReason.INLINE_MARKUP_DROPPED), droppedReport.reasons)
        val wire = droppedReport.toWireFlags()
        assertEquals(listOf(QaFlagReason.INLINE_MARKUP_DROPPED), QaFlagsCodec.decode(wire))
        assertTrue(QaFlagsCodec.decode("OUTPUT_TRUNCATED").isEmpty())
    }

    @Test
    fun qaPackageHasZeroForbiddenAndroidRoomEngineEpubOrUiDependencies() {
        val clazz = TranslationQaEvaluator::class.java
        val forbiddenPrefixes = listOf(
            "android.",
            "androidx.",
            "ai.voxnexus.mt.demo.engine.",
            "ai.voxnexus.mt.demo.epub.",
            "ai.voxnexus.mt.demo.ui.",
            "ai.voxnexus.mt.demo.persistence.",
        )
        val referenced = buildList {
            addAll(clazz.declaredFields.map { it.type.name })
            addAll(clazz.declaredMethods.flatMap { listOf(it.returnType.name) + it.parameterTypes.map { p -> p.name } })
        }
        for (name in referenced) {
            for (prefix in forbiddenPrefixes) {
                assertFalse("QA class must not reference $prefix (found $name)", name.startsWith(prefix))
            }
        }
    }
}
