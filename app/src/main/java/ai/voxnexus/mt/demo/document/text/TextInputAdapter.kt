package ai.voxnexus.mt.demo.document.text

import ai.voxnexus.mt.demo.document.BlockId
import ai.voxnexus.mt.demo.document.BlockStructure
import ai.voxnexus.mt.demo.document.ContentBlock
import ai.voxnexus.mt.demo.document.ContentKind
import ai.voxnexus.mt.demo.document.DocumentId
import ai.voxnexus.mt.demo.document.Separation
import ai.voxnexus.mt.demo.document.SourceLocation
import ai.voxnexus.mt.demo.document.SourceRevision
import ai.voxnexus.mt.demo.document.TranslationDocument
import ai.voxnexus.mt.demo.document.adapter.AdaptedDocument
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.UUID

class TextInputAdapter(private val sessions: TextAdapterSessions) {
    fun adapt(input: String): AdaptedDocument {
        val canonical = canonicalize(input)
        val revision = revisionOf(canonical)
        val documentId = DocumentId("text:${UUID.randomUUID()}")
        // Match Translator.split('\n') even for the empty string, which has one blank processing slot.
        val lines = canonical.split('\n')
        val slots = lines.mapIndexed { ordinal, line ->
            if (line.isBlank()) {
                TextAdapterSessions.LineSlot.Separator
            } else {
                TextAdapterSessions.LineSlot.Block(
                    BlockId("text-v1:${revisionDigest(revision)}:line:$ordinal")
                )
            }
        }
        val blocks = lines.mapIndexedNotNull { ordinal, line ->
            if (line.isBlank()) null else ContentBlock(
                id = (slots[ordinal] as TextAdapterSessions.LineSlot.Block).blockId,
                order = ordinal,
                kind = ContentKind.TEXT,
                sourceText = line,
                sourceLocation = SourceLocation("line:$ordinal"),
                structure = BlockStructure(Separation.LINE, ordinalWithinParent = ordinal),
            )
        }
        val document = TranslationDocument(documentId, revision, FORMAT_ID, blocks)
        val ref = sessions.create(
            TextAdapterSessions.Session(document, canonical, slots.toList())
        )
        return AdaptedDocument(document, ref)
    }

    /** Source passed to the legacy Translator; session details remain inside the text adapter. */
    internal fun translationSnapshot(adapted: AdaptedDocument): String =
        sessions.resolve(adapted).canonicalTextSnapshot

    fun release(adapted: AdaptedDocument) = sessions.release(adapted.session)

    companion object {
        const val ADAPTER_ID = "text"
        const val FORMAT_ID = "text"

        fun canonicalize(input: String): String =
            input.trim().replace("\r\n", "\n").replace('\r', '\n')

        fun revisionOf(canonicalTextSnapshot: String): SourceRevision {
            val bytes = canonicalTextSnapshot.toByteArray(StandardCharsets.UTF_8)
            val digest = sha256(bytes)
            return SourceRevision("text-v1:${bytes.size}:$digest")
        }

        internal fun revisionDigest(revision: SourceRevision): String = revision.value.substringAfterLast(':')

        internal fun sourceHash(block: ContentBlock): String {
            val descriptor = "text-v1\u0000${block.order}\u0000${block.sourceText}"
            return sha256(descriptor.toByteArray(StandardCharsets.UTF_8))
        }

        private fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256")
            .digest(bytes)
            .joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }
    }
}
