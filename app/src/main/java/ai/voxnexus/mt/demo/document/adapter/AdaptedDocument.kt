package ai.voxnexus.mt.demo.document.adapter

import ai.voxnexus.mt.demo.document.TranslationDocument

/** Opaque process-local handle owned by the format adapter and retained by the application coordinator. */
data class AdapterSessionRef(val adapterId: String, val token: String)

/** Transport value between an input adapter and its coordinator; never passed into shared translation logic. */
data class AdaptedDocument(val document: TranslationDocument, val session: AdapterSessionRef)
