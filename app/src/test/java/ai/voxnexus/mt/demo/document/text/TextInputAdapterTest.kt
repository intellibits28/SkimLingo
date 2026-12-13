package ai.voxnexus.mt.demo.document.text

import ai.voxnexus.mt.demo.document.BlockId
import ai.voxnexus.mt.demo.document.BlockStructure
import ai.voxnexus.mt.demo.document.BlockStatus
import ai.voxnexus.mt.demo.document.ContentBlock
import ai.voxnexus.mt.demo.document.ContentKind
import ai.voxnexus.mt.demo.document.DocumentId
import ai.voxnexus.mt.demo.document.LanguagePair
import ai.voxnexus.mt.demo.document.Separation
import ai.voxnexus.mt.demo.document.SourceLocation
import ai.voxnexus.mt.demo.document.SourceRevision
import ai.voxnexus.mt.demo.document.TranslationDocument
import ai.voxnexus.mt.demo.document.TranslationRecord
import ai.voxnexus.mt.demo.document.adapter.AdapterSessionRef
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

class TextInputAdapterTest {
    private fun adapters(): Triple<TextAdapterSessions, TextInputAdapter, TextOutputAdapter> {
        val sessions = TextAdapterSessions()
        return Triple(sessions, TextInputAdapter(sessions), TextOutputAdapter(sessions))
    }

    @Test
    fun canonicalInputsHaveStableRevisionAndBlockIds() {
        val (_, input, _) = adapters()
        val variants = listOf("Hello", "  Hello  ", "\nHello")
            .map(input::adapt)
        assertEquals(1, variants.map { it.document.sourceRevision }.distinct().size)
        assertEquals(1, variants.map { it.document.blocks.single().id }.distinct().size)

        val endings = listOf("A\r\nB", "A\rB", "A\nB").map(input::adapt)
        assertEquals(1, endings.map { it.document.sourceRevision }.distinct().size)
        assertEquals(endings.first().document.blocks.map { it.id }, endings.last().document.blocks.map { it.id })
    }

    @Test
    fun revisionUsesCanonicalUtf8LengthAndSha256() {
        val (_, input, _) = adapters()
        val canonical = "မင်္ဂလာပါ"
        val bytes = canonical.toByteArray(StandardCharsets.UTF_8)
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
        val adapted = input.adapt(canonical)
        assertEquals("text-v1:${bytes.size}:$digest", adapted.document.sourceRevision.value)
        assertTrue(bytes.size > canonical.length)
    }

    @Test
    fun blockOrdinalsComeFromCanonicalLineSlotsAndInteriorSeparatorsRemain() {
        val (sessions, input, output) = adapters()
        val adapted = input.adapt("first\n\n \nlast")
        assertEquals(listOf(0, 3), adapted.document.blocks.map { it.order })
        assertEquals(
            listOf("text-v1:${adapted.document.sourceRevision.value.substringAfterLast(':')}:line:0",
                "text-v1:${adapted.document.sourceRevision.value.substringAfterLast(':')}:line:3"),
            adapted.document.blocks.map { it.id.value },
        )
        val records = adapted.document.blocks.map { block ->
            TranslationRecord(
                adapted.document.id, block.id, adapted.document.sourceRevision, TextInputAdapter.sourceHash(block),
                LanguagePair("en", "my"), BlockStatus.COMPLETED, block.sourceText.uppercase(),
            )
        }
        assertEquals("FIRST\n\n\nLAST", output.render(adapted, records, LanguagePair("en", "my"), 4))
        input.release(adapted)
        assertEquals(0, sessions.sessionCount())
    }

    @Test
    fun emptyAndWhitespaceOnlyInputsHaveNoBlocks() {
        val (_, input, _) = adapters()
        listOf("", " \t\r\n ").forEach { value ->
            val adapted = input.adapt(value)
            assertEquals("", TextInputAdapter.canonicalize(value))
            assertTrue(adapted.document.blocks.isEmpty())
        }
    }

    @Test
    fun inputListIsDefensivelyCopiedAndReadOnly() {
        val source = mutableListOf(
            ContentBlock(BlockId("b0"), 0, ContentKind.TEXT, "A", SourceLocation("0"), BlockStructure(Separation.LINE))
        )
        val document = TranslationDocument(DocumentId("d"), SourceRevision("r"), "text", source)
        source.clear()
        assertEquals(1, document.blocks.size)
        assertThrows(UnsupportedOperationException::class.java) {
            (document.blocks as MutableList<ContentBlock>).clear()
        }
    }

    @Test
    fun commonDocumentRejectsUnorderedBlockLists() {
        val first = ContentBlock(
            BlockId("b1"), 1, ContentKind.TEXT, "B", SourceLocation("1"), BlockStructure(Separation.LINE),
        )
        val second = ContentBlock(
            BlockId("b0"), 0, ContentKind.TEXT, "A", SourceLocation("0"), BlockStructure(Separation.LINE),
        )
        assertThrows(IllegalArgumentException::class.java) {
            TranslationDocument(DocumentId("d"), SourceRevision("r"), "text", listOf(first, second))
        }
    }

    @Test
    fun differentCanonicalSnapshotsHaveDifferentRevisionFingerprints() {
        val (_, input, _) = adapters()
        assertNotEquals(input.adapt("Hello").document.sourceRevision, input.adapt("Hello!").document.sourceRevision)
    }

    @Test
    fun sessionRejectsWrongAdapterUnknownTokenAndMismatchedDocumentOrRevision() {
        val (_, input, output) = adapters()
        val adapted = input.adapt("Hello")
        val pair = LanguagePair("en", "my")

        assertThrows(TextAdapterSessionException::class.java) {
            output.render(adapted.copy(session = AdapterSessionRef("epub", adapted.session.token)), emptyList(), pair, 0)
        }
        assertThrows(TextAdapterSessionException::class.java) {
            output.render(adapted.copy(session = AdapterSessionRef("text", "unknown")), emptyList(), pair, 0)
        }
        val wrongDocument = TranslationDocument(DocumentId("wrong"), adapted.document.sourceRevision, "text", adapted.document.blocks)
        assertThrows(TextAdapterSessionException::class.java) {
            output.render(adapted.copy(document = wrongDocument), emptyList(), pair, 0)
        }
        val wrongRevision = TranslationDocument(adapted.document.id, SourceRevision("text-v1:0:wrong"), "text", adapted.document.blocks)
        assertThrows(TextAdapterSessionException::class.java) {
            output.render(adapted.copy(document = wrongRevision), emptyList(), pair, 0)
        }
        val changedContent = ContentBlock(
            adapted.document.blocks.single().id, 0, ContentKind.TEXT, "Different",
            SourceLocation("line:0"), BlockStructure(Separation.LINE, ordinalWithinParent = 0),
        )
        val forgedDocument = TranslationDocument(
            adapted.document.id, adapted.document.sourceRevision, "epub", listOf(changedContent),
        )
        assertThrows(TextAdapterSessionException::class.java) {
            output.render(adapted.copy(document = forgedDocument), emptyList(), pair, 0)
        }

        input.release(adapted)
        assertThrows(TextAdapterSessionException::class.java) {
            input.translationSnapshot(adapted)
        }
    }

    @Test
    fun outputRejectsStaleRecordAndMissingRequiredRecord() {
        val (_, input, output) = adapters()
        val adapted = input.adapt("Hello")
        val block = adapted.document.blocks.single()
        val pair = LanguagePair("en", "my")
        val record = TranslationRecord(
            adapted.document.id, block.id, SourceRevision("different"), TextInputAdapter.sourceHash(block), pair,
            BlockStatus.COMPLETED, "ဟယ်လို",
        )
        assertThrows(IllegalArgumentException::class.java) {
            output.render(adapted, listOf(record), pair, 1)
        }
        val matchingRevision = record.copy(sourceRevision = adapted.document.sourceRevision)
        assertThrows(IllegalArgumentException::class.java) {
            output.render(adapted, listOf(matchingRevision), LanguagePair("en", "zh-Hans"), 1)
        }
        assertThrows(IllegalStateException::class.java) {
            output.render(adapted, emptyList(), pair, 1)
        }
    }

    @Test
    fun outputRejectsRecordFromAnotherDocumentWithSameCanonicalSource() {
        val (_, input, output) = adapters()
        val original = input.adapt("Hello")
        val other = input.adapt("Hello")
        val block = original.document.blocks.single()
        val pair = LanguagePair("en", "my")
        val record = TranslationRecord(
            original.document.id, block.id, original.document.sourceRevision,
            TextInputAdapter.sourceHash(block), pair, BlockStatus.COMPLETED, "ဟယ်လို",
        )
        assertEquals(original.document.sourceRevision, other.document.sourceRevision)
        assertEquals(block.id, other.document.blocks.single().id)
        assertThrows(IllegalArgumentException::class.java) {
            output.render(other, listOf(record), pair, 1)
        }
    }
}
