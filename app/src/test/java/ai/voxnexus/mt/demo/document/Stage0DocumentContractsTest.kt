package ai.voxnexus.mt.demo.document

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.ParameterizedType
import java.lang.reflect.Type
import java.lang.reflect.WildcardType

class Stage0DocumentContractsTest {
    @Test
    fun documentAcceptsSparseStrictlyIncreasingOrdersAndPreservesMetadata() {
        val sections = listOf(
            SectionInfo(key = "ch1", order = 0, label = "Chapter One"),
            SectionInfo(key = "ch2", order = 1, label = "Chapter Two"),
        )
        val metadata = DocumentMetadata(
            title = "Sample Book",
            author = "Author Name",
            declaredLanguage = "en",
            sections = sections,
        )
        val blocks = listOf(
            ContentBlock(
                id = BlockId("b0"),
                order = 0,
                kind = ContentKind.HEADING,
                sourceText = "Chapter One",
                sourceLocation = SourceLocation("ch1.xhtml#h1[0]"),
                structure = BlockStructure(Separation.HEADING, parentKey = "ch1", ordinalWithinParent = 0),
            ),
            ContentBlock(
                id = BlockId("b3"),
                order = 3,
                kind = ContentKind.BLOCKQUOTE,
                sourceText = "Quoted line XEM1X.",
                sourceLocation = SourceLocation("ch1.xhtml#blockquote[1]"),
                structure = BlockStructure(Separation.PARAGRAPH, parentKey = "ch1", ordinalWithinParent = 1),
                expectedPlaceholders = listOf("XEM1X"),
            ),
            ContentBlock(
                id = BlockId("b7"),
                order = 7,
                kind = ContentKind.CAPTION,
                sourceText = "Figure caption",
                sourceLocation = SourceLocation("ch2.xhtml#figcaption[0]"),
                structure = BlockStructure(Separation.PARAGRAPH, parentKey = "ch2", ordinalWithinParent = 0),
            ),
            ContentBlock(
                id = BlockId("b9"),
                order = 9,
                kind = ContentKind.DEFINITION,
                sourceText = "Term definition",
                sourceLocation = SourceLocation("ch2.xhtml#dd[0]"),
                structure = BlockStructure(Separation.PARAGRAPH, parentKey = "ch2", ordinalWithinParent = 1),
            ),
            ContentBlock(
                id = BlockId("b12"),
                order = 12,
                kind = ContentKind.TABLE_CELL,
                sourceText = "Cell value",
                sourceLocation = SourceLocation("ch2.xhtml#td[0]"),
                structure = BlockStructure(Separation.PARAGRAPH, parentKey = "ch2", ordinalWithinParent = 2),
            ),
        )

        val document = TranslationDocument(
            id = DocumentId("epub:sample"),
            sourceRevision = SourceRevision("epub-v1:1024:deadbeef"),
            sourceFormat = "epub",
            blocks = blocks,
            metadata = metadata,
        )

        assertEquals(listOf(0, 3, 7, 9, 12), document.blocks.map { it.order })
        assertEquals(metadata, document.metadata)
        assertEquals(2, document.metadata?.sections?.size)
        assertEquals(Separation.SECTION, Separation.valueOf("SECTION"))
    }

    @Test
    fun documentAndBlockRejectInvalidInvariants() {
        val loc = SourceLocation("line:0")
        val struct = BlockStructure(Separation.LINE, ordinalWithinParent = 0)

        assertThrows(IllegalArgumentException::class.java) {
            ContentBlock(BlockId("b0"), 0, ContentKind.TEXT, "   ", loc, struct)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ContentBlock(BlockId("b0"), 0, ContentKind.TEXT, "Hello", loc, struct, sourceHash = " ")
        }
        assertThrows(IllegalArgumentException::class.java) {
            ContentBlock(
                BlockId("b0"),
                0,
                ContentKind.PARAGRAPH,
                "Hello XEM1X",
                loc,
                struct,
                expectedPlaceholders = listOf("XEM1X", "XEM1X"),
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            SectionInfo(key = " ", order = 0, label = "Blank")
        }
        assertThrows(IllegalArgumentException::class.java) {
            DocumentMetadata(sections = listOf(SectionInfo("b", 1), SectionInfo("a", 0)))
        }
        assertThrows(IllegalArgumentException::class.java) {
            DocumentMetadata(sections = listOf(SectionInfo("a", 0), SectionInfo("b", 0)))
        }
        assertThrows(IllegalArgumentException::class.java) {
            DocumentMetadata(sections = listOf(SectionInfo("a", 0), SectionInfo("a", 1)))
        }

        val block0 = ContentBlock(BlockId("dup"), 0, ContentKind.TEXT, "A", loc, struct)
        val block1 = ContentBlock(BlockId("dup"), 1, ContentKind.TEXT, "B", SourceLocation("line:1"), struct)
        assertThrows(IllegalArgumentException::class.java) {
            TranslationDocument(DocumentId("d"), SourceRevision("r"), "text", listOf(block0, block1))
        }

        val orderDup = ContentBlock(BlockId("b1"), 0, ContentKind.TEXT, "B", SourceLocation("line:1"), struct)
        assertThrows(IllegalArgumentException::class.java) {
            TranslationDocument(DocumentId("d"), SourceRevision("r"), "text", listOf(block0, orderDup))
        }
    }

    @Test
    fun inlineMarkupPolicyEnforcesAllowlistHybridFallbackAndExactOnceVerification() {
        assertEquals(
            setOf("em", "strong", "i", "b", "a", "sup", "sub", "mark", "img"),
            InlineMarkupPolicy.ALLOWED_INLINE_TAGS,
        )
        assertEquals(1, InlineMarkupPolicy.MAX_STYLISTIC_PLAIN_TEXT_RETRIES)

        assertEquals(
            InlineMarkupPolicy.MismatchAction.FAIL_PRESERVE_ORIGINAL,
            InlineMarkupPolicy.mismatchActionFor(setOf("a")),
        )
        assertEquals(
            InlineMarkupPolicy.MismatchAction.FAIL_PRESERVE_ORIGINAL,
            InlineMarkupPolicy.mismatchActionFor(setOf("em", "A")),
        )
        assertEquals(
            InlineMarkupPolicy.MismatchAction.RETRY_PLAIN_TEXT_ONCE_WITH_WARNING,
            InlineMarkupPolicy.mismatchActionFor(setOf("em", "strong", "sup")),
        )
        assertEquals(
            InlineMarkupPolicy.MismatchAction.FAIL_PRESERVE_ORIGINAL,
            InlineMarkupPolicy.mismatchActionFor(emptySet()),
        )

        assertTrue(
            InlineMarkupPolicy.verifyExactOncePlaceholders(
                "Read XEM1X and XA1X carefully.",
                listOf("XEM1X", "XA1X"),
            ),
        )
        assertFalse(
            InlineMarkupPolicy.verifyExactOncePlaceholders(
                "Read XEM1X and XEM1X carefully.",
                listOf("XEM1X"),
            ),
        )
        assertFalse(
            InlineMarkupPolicy.verifyExactOncePlaceholders(
                "Read XA1X carefully.",
                listOf("XEM1X", "XA1X"),
            ),
        )
        assertFalse(
            InlineMarkupPolicy.verifyExactOncePlaceholders(
                "Read [EM1] carefully.",
                listOf("[EM1]"),
            ),
        )
    }

    @Test
    fun epubArchiveSafetyLimitsMatchFrozenDecision4Thresholds() {
        assertEquals(50L * 1024L * 1024L, EpubArchiveSafetyLimits.MAX_COMPRESSED_ARCHIVE_BYTES)
        assertEquals(150L * 1024L * 1024L, EpubArchiveSafetyLimits.MAX_TOTAL_UNCOMPRESSED_BYTES)
        assertEquals(10L * 1024L * 1024L, EpubArchiveSafetyLimits.MAX_SINGLE_BINARY_ENTRY_BYTES)
        assertEquals(2L * 1024L * 1024L, EpubArchiveSafetyLimits.MAX_SINGLE_TEXT_ENTRY_BYTES)
        assertEquals(2_000, EpubArchiveSafetyLimits.MAX_ENTRY_COUNT)
        assertEquals(1L * 1024L * 1024L, EpubArchiveSafetyLimits.RATIO_GUARD_MIN_UNCOMPRESSED_BYTES)
        assertEquals(100, EpubArchiveSafetyLimits.MAX_COMPRESSION_RATIO)
        assertEquals(64L * 1024L * 1024L, EpubArchiveSafetyLimits.FREE_SPACE_MARGIN_BYTES)
        assertEquals(
            setOf("META-INF/encryption.xml", "META-INF/rights.xml"),
            EpubArchiveSafetyLimits.REJECTED_DRM_PATHS,
        )
        assertEquals("pre-paginated", EpubArchiveSafetyLimits.REJECTED_RENDITION_LAYOUT)
        assertEquals(setOf("script", "style", "svg"), EpubArchiveSafetyLimits.IGNORED_EXTRACTION_ELEMENTS)
        assertFalse(EpubArchiveSafetyLimits.ALLOW_EXTERNAL_XML_ENTITIES)
        assertFalse(EpubArchiveSafetyLimits.ALLOW_EXTERNAL_DTD_LOADING)
        assertTrue(EpubArchiveSafetyLimits.REJECT_PATH_TRAVERSAL)
        assertTrue(EpubArchiveSafetyLimits.REJECT_DUPLICATE_NORMALIZED_PATHS)
        assertEquals(listOf(EpubOutputMode.BILINGUAL, EpubOutputMode.TRANSLATION_ONLY), EpubOutputMode.entries)
    }

    @Test
    fun translationRecordAndProviderMetricsEnforceDecision5Invariants() {
        val docId = DocumentId("doc:1")
        val blockId = BlockId("blk:1")
        val rev = SourceRevision("rev:1")
        val pair = LanguagePair("en", "my")

        val minimalMetrics = ProviderMetrics(wallMs = 42.5)
        assertNull(minimalMetrics.tokensPerSecond)
        assertNull(ProviderMetrics(wallMs = 10.0, outputTokens = 5, decodeMs = 0.0).tokensPerSecond)
        assertEquals(200.0, ProviderMetrics(wallMs = 50.0, outputTokens = 20, decodeMs = 100.0).tokensPerSecond!!, 1e-9)

        assertThrows(IllegalArgumentException::class.java) { ProviderMetrics(wallMs = -1.0) }
        assertThrows(IllegalArgumentException::class.java) { ProviderMetrics(wallMs = 1.0, inputTokens = -1) }
        assertThrows(IllegalArgumentException::class.java) { ProviderMetrics(wallMs = 1.0, decodeMs = -0.1) }

        val completed = TranslationRecord(
            documentId = docId,
            blockId = blockId,
            sourceRevision = rev,
            sourceHash = "hash",
            pair = pair,
            status = BlockStatus.COMPLETED,
            translatedText = "မင်္ဂလာပါ",
            metrics = minimalMetrics,
            warnings = listOf(TranslationWarning.INLINE_MARKUP_DROPPED),
        )
        assertEquals(BlockStatus.COMPLETED, completed.status)

        assertThrows(IllegalArgumentException::class.java) {
            TranslationRecord(docId, blockId, rev, "hash", pair, BlockStatus.COMPLETED, translatedText = null)
        }
        assertThrows(IllegalArgumentException::class.java) {
            TranslationRecord(
                docId,
                blockId,
                rev,
                "hash",
                pair,
                BlockStatus.COMPLETED,
                translatedText = "ok",
                failure = TranslationFailure(TranslationFailureKind.INFERENCE_ERROR, retryable = true),
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            TranslationRecord(
                docId,
                blockId,
                rev,
                "hash",
                pair,
                BlockStatus.FAILED,
                translatedText = "partial",
                failure = null,
            )
        }

        val cancelled = TranslationRecord(
            documentId = docId,
            blockId = blockId,
            sourceRevision = rev,
            sourceHash = "hash",
            pair = pair,
            status = BlockStatus.CANCELLED,
            translatedText = "partial",
            failure = TranslationFailure(TranslationFailureKind.CANCELLED, retryable = true),
        )
        assertEquals(BlockStatus.CANCELLED, cancelled.status)
    }

    @Test
    fun documentCoreTypesHaveNoForbiddenPackageDependencies() {
        val coreClasses = listOf(
            TranslationDocument::class.java,
            ContentBlock::class.java,
            DocumentMetadata::class.java,
            SectionInfo::class.java,
            BlockStructure::class.java,
            TranslationRecord::class.java,
            TranslationFailure::class.java,
            TranslationFailureKind::class.java,
            TranslationWarning::class.java,
            ProviderMetrics::class.java,
            ContentHashes::class.java,
            InlineMarkupPolicy::class.java,
            EpubArchiveSafetyLimits::class.java,
            EpubOutputMode::class.java,
            PreservedBlockKind::class.java,
            PreservedBlockNote::class.java,
            ChapterImportNoteSummary::class.java,
            BookImportReport::class.java,
        )
        val forbiddenPrefixes = listOf(
            "android.",
            "androidx.",
            "ai.voxnexus.mt.demo.engine.",
            "ai.voxnexus.mt.demo.epub.",
            "ai.voxnexus.mt.demo.ui.",
            "ai.voxnexus.mt.demo.document.text.",
        )

        coreClasses.forEach { clazz ->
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
