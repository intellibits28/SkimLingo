package ai.voxnexus.mt.demo.document.text

import ai.voxnexus.mt.demo.document.BlockId
import ai.voxnexus.mt.demo.document.TranslationDocument
import ai.voxnexus.mt.demo.document.adapter.AdaptedDocument
import ai.voxnexus.mt.demo.document.adapter.AdapterSessionRef
import java.util.UUID

/** Text-only, in-memory session storage. It is not a generic adapter registry or durable store. */
class TextAdapterSessions {
    internal data class Session(
        val document: TranslationDocument,
        val canonicalTextSnapshot: String,
        val lineSlots: List<LineSlot>,
    )

    internal sealed class LineSlot {
        data class Block(val blockId: BlockId) : LineSlot()
        object Separator : LineSlot()
    }

    private val sessions = mutableMapOf<String, Session>()

    @Synchronized
    internal fun create(session: Session): AdapterSessionRef {
        val token = UUID.randomUUID().toString()
        sessions[token] = session
        return AdapterSessionRef(TextInputAdapter.ADAPTER_ID, token)
    }

    @Synchronized
    internal fun resolve(adapted: AdaptedDocument): Session {
        if (adapted.session.adapterId != TextInputAdapter.ADAPTER_ID) {
            throw TextAdapterSessionException("Adapter session belongs to another adapter")
        }
        val session = sessions[adapted.session.token]
            ?: throw TextAdapterSessionException("Adapter session is unknown or released")
        if (session.document != adapted.document) {
            throw TextAdapterSessionException("Adapter session does not match this document")
        }
        return session
    }

    @Synchronized
    internal fun release(ref: AdapterSessionRef) {
        if (ref.adapterId != TextInputAdapter.ADAPTER_ID) {
            throw TextAdapterSessionException("Adapter session belongs to another adapter")
        }
        sessions.remove(ref.token)
    }

    @Synchronized
    internal fun sessionCount(): Int = sessions.size
}

class TextAdapterSessionException(message: String) : IllegalStateException(message)
