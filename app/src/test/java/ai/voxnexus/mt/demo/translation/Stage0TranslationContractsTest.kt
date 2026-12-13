package ai.voxnexus.mt.demo.translation

import ai.voxnexus.mt.demo.document.BlockId
import ai.voxnexus.mt.demo.document.BlockStatus
import ai.voxnexus.mt.demo.document.BlockStructure
import ai.voxnexus.mt.demo.document.ContentBlock
import ai.voxnexus.mt.demo.document.ContentKind
import ai.voxnexus.mt.demo.document.DocumentId
import ai.voxnexus.mt.demo.document.LanguagePair
import ai.voxnexus.mt.demo.document.ProviderMetrics
import ai.voxnexus.mt.demo.document.Separation
import ai.voxnexus.mt.demo.document.SourceLocation
import ai.voxnexus.mt.demo.document.SourceRevision
import ai.voxnexus.mt.demo.document.TranslationDocument
import ai.voxnexus.mt.demo.document.TranslationFailure
import ai.voxnexus.mt.demo.document.TranslationFailureKind
import ai.voxnexus.mt.demo.document.TranslationRecord
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.ParameterizedType
import java.lang.reflect.Type
import java.lang.reflect.WildcardType

private class FakeStage0Provider : TranslationProvider {
    override val providerId: String = "fake-stage0"
    override val supportedLanguages: List<String> = listOf("en", "my", "zh-Hans")
    private var cancelled: Boolean = false

    override suspend fun translate(
        request: TranslationRequest,
        onPartial: (PartialTranslation) -> Unit,
    ): ProviderResult {
        if (request.text == "FAIL") {
            return ProviderResult.Failed(
                failure = TranslationFailure(TranslationFailureKind.INFERENCE_ERROR, retryable = true, detail = "boom"),
                partialText = "F",
                metrics = ProviderMetrics(wallMs = 5.0),
            )
        }
        if (request.streamPartials) {
            onPartial(PartialTranslation("PARTIAL"))
        }
        if (cancelled) {
            return ProviderResult.Cancelled(
                partialText = "PARTIAL",
                metrics = ProviderMetrics(wallMs = 3.0),
            )
        }
        return ProviderResult.Completed(
            text = request.text.uppercase(),
            truncated = request.text == "TRUNCATE",
            metrics = ProviderMetrics(wallMs = 10.0, inputTokens = 4, outputTokens = 6, decodeMs = 20.0),
        )
    }

    override fun cancel() {
        cancelled = true
    }
}

class Stage0TranslationContractsTest {
    @Test
    fun translationRequestRejectsBlankFields() {
        val pair = LanguagePair("en", "my")
        assertThrows(IllegalArgumentException::class.java) { TranslationRequest("   ", pair) }
        assertThrows(IllegalArgumentException::class.java) {
            TranslationRequest("Hello", LanguagePair(" ", "my"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            TranslationRequest("Hello", LanguagePair("en", ""))
        }
    }

    @Test
    fun fakeProviderExercisesCompletedCancelledAndFailedResultsWithPartials() = runTest {
        val pair = LanguagePair("en", "my")
        val partials = mutableListOf<PartialTranslation>()
        val provider = FakeStage0Provider()

        val completed = provider.translate(TranslationRequest("hello", pair)) { partials += it }
        assertTrue(completed is ProviderResult.Completed)
        assertEquals("HELLO", (completed as ProviderResult.Completed).text)
        assertEquals(listOf(PartialTranslation("PARTIAL")), partials)

        val failed = provider.translate(TranslationRequest("FAIL", pair))
        assertTrue(failed is ProviderResult.Failed)
        assertEquals(TranslationFailureKind.INFERENCE_ERROR, (failed as ProviderResult.Failed).failure.kind)

        provider.cancel()
        val cancelled = provider.translate(TranslationRequest("hello", pair))
        assertTrue(cancelled is ProviderResult.Cancelled)
        assertEquals("PARTIAL", (cancelled as ProviderResult.Cancelled).partialText)
    }

    @Test
    fun documentTranslationOptionsReusableRecordRequiresFullIdentityAndCompletedStatus() {
        val docId = DocumentId("epub:book1")
        val rev = SourceRevision("epub-v1:100:abc")
        val pair = LanguagePair("en", "my")
        val block = ContentBlock(
            id = BlockId("b0"),
            order = 0,
            kind = ContentKind.PARAGRAPH,
            sourceText = "Hello world.",
            sourceLocation = SourceLocation("ch1.xhtml#p[0]"),
            structure = BlockStructure(Separation.PARAGRAPH, parentKey = "ch1", ordinalWithinParent = 0),
        )
        val document = TranslationDocument(docId, rev, "epub", listOf(block))

        val validRecord = TranslationRecord(
            documentId = docId,
            blockId = block.id,
            sourceRevision = rev,
            sourceHash = block.sourceHash,
            pair = pair,
            status = BlockStatus.COMPLETED,
            translatedText = "မင်္ဂလာပါ",
        )
        val options = DocumentTranslationOptions(existingRecords = mapOf(block.id to validRecord))
        assertNotNull(options.reusableRecordFor(document, block, pair))

        assertNull(
            DocumentTranslationOptions(
                existingRecords = mapOf(block.id to validRecord.copy(documentId = DocumentId("other"))),
            ).reusableRecordFor(document, block, pair),
        )
        assertNull(
            DocumentTranslationOptions(
                existingRecords = mapOf(block.id to validRecord.copy(sourceRevision = SourceRevision("other"))),
            ).reusableRecordFor(document, block, pair),
        )
        assertNull(
            DocumentTranslationOptions(
                existingRecords = mapOf(block.id to validRecord.copy(sourceHash = "different")),
            ).reusableRecordFor(document, block, pair),
        )
        assertNull(
            DocumentTranslationOptions(
                existingRecords = mapOf(block.id to validRecord.copy(pair = LanguagePair("en", "zh-Hans"))),
            ).reusableRecordFor(document, block, pair),
        )
        assertNull(
            DocumentTranslationOptions(
                existingRecords = mapOf(
                    block.id to validRecord.copy(
                        status = BlockStatus.FAILED,
                        failure = TranslationFailure(TranslationFailureKind.OUTPUT_TRUNCATED, retryable = false),
                    ),
                ),
            ).reusableRecordFor(document, block, pair),
        )
        assertNull(
            DocumentTranslationOptions(
                existingRecords = mapOf(
                    block.id to validRecord.copy(
                        status = BlockStatus.STALE,
                        translatedText = "stale",
                    ),
                ),
            ).reusableRecordFor(document, block, pair),
        )
    }

    @Test
    fun optionsDefaultsAndValueInvariantsEnforceStage0Rules() {
        val defaults = DocumentTranslationOptions()
        assertEquals(ExecutionMode.USER_VISIBLE_FOREGROUND, defaults.executionMode)
        assertEquals(BlockErrorPolicy.CONTINUE_NEXT_BLOCK, defaults.errorPolicy)
        assertEquals(200, defaults.maxFallbackChars)
        assertEquals(200, DocumentTranslationOptions.DEFAULT_MAX_FALLBACK_CHARS)

        assertThrows(IllegalArgumentException::class.java) {
            DocumentTranslationOptions(maxFallbackChars = 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            SegmentKey(BlockId("b0"), -1)
        }
        assertThrows(IllegalArgumentException::class.java) {
            BlockProgress(completedCount = 2, totalCount = 1)
        }
        assertThrows(IllegalArgumentException::class.java) {
            BlockProgress(completedCount = 0, totalCount = -1)
        }

        val docId = DocumentId("doc:1")
        val rev = SourceRevision("rev:1")
        val pair = LanguagePair("en", "my")
        val backing = mutableListOf(
            TranslationRecord(docId, BlockId("b0"), rev, "h0", pair, BlockStatus.COMPLETED, "ok"),
        )
        val result = DocumentTranslationResult(
            documentId = docId,
            sourceRevision = rev,
            pair = pair,
            records = backing,
            cancelled = false,
            truncated = false,
            aggregateMetrics = ProviderMetrics(wallMs = 15.0),
        )
        backing.clear()
        assertEquals(1, result.records.size)
        assertThrows(UnsupportedOperationException::class.java) {
            (result.records as MutableList<TranslationRecord>).clear()
        }
    }

    @Test
    fun translationContractsHaveNoEngineEpubUiOrTextAdapterDependencies() {
        val contractClasses = listOf(
            TranslationRequest::class.java,
            PartialTranslation::class.java,
            ProviderResult::class.java,
            ProviderResult.Completed::class.java,
            ProviderResult.Cancelled::class.java,
            ProviderResult.Failed::class.java,
            TranslationProvider::class.java,
            BlockErrorPolicy::class.java,
            ExecutionMode::class.java,
            SegmentKey::class.java,
            DocumentTranslationOptions::class.java,
            BlockRecordSink::class.java,
            BlockProgress::class.java,
            DocumentTranslationResult::class.java,
            DocumentTranslator::class.java,
        )
        val forbiddenPrefixes = listOf(
            "android.",
            "androidx.",
            "ai.voxnexus.mt.demo.engine.",
            "ai.voxnexus.mt.demo.epub.",
            "ai.voxnexus.mt.demo.ui.",
            "ai.voxnexus.mt.demo.document.text.",
        )

        contractClasses.forEach { clazz ->
            clazz.declaredFields.forEach { field ->
                assertNoForbiddenType(field.genericType, forbiddenPrefixes, "${clazz.simpleName}.${field.name}")
            }
            clazz.declaredMethods.forEach { method ->
                assertNoForbiddenType(method.genericReturnType, forbiddenPrefixes, "${clazz.simpleName}.${method.name}()")
                method.genericParameterTypes.forEach { param ->
                    assertNoForbiddenType(param, forbiddenPrefixes, "${clazz.simpleName}.${method.name}(param)")
                }
            }
        }
    }

    private fun assertNoForbiddenType(type: Type, forbiddenPrefixes: List<String>, location: String) {
        when (type) {
            is Class<*> -> {
                val name = type.name
                assertTrue(
                    "$location must not reference forbidden type $name",
                    forbiddenPrefixes.none { name.startsWith(it) },
                )
            }
            is ParameterizedType -> {
                assertNoForbiddenType(type.rawType, forbiddenPrefixes, location)
                type.actualTypeArguments.forEach { assertNoForbiddenType(it, forbiddenPrefixes, location) }
            }
            is WildcardType -> {
                type.upperBounds.forEach { assertNoForbiddenType(it, forbiddenPrefixes, location) }
                type.lowerBounds.forEach { assertNoForbiddenType(it, forbiddenPrefixes, location) }
            }
        }
    }
}
