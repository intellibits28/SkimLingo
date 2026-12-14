package ai.voxnexus.mt.demo.glossary

import java.nio.charset.StandardCharsets

sealed interface GlossaryJsonDecodeResult {
    data class Success(
        val entries: List<GlossaryEntry>,
        val skippedCount: Int,
    ) : GlossaryJsonDecodeResult

    data class Failure(val reason: String) : GlossaryJsonDecodeResult
}

/**
 * Pure-Kotlin RFC-8259 JSON codec for exporting and importing [GlossaryEntry] lists without
 * Android or `org.json` dependencies.
 */
object GlossaryJsonCodec {
    const val SCHEMA_VERSION: Int = 1
    const val MAX_JSON_BYTES: Int = 1 * 1024 * 1024
    const val MAX_ENTRIES: Int = 2_000

    fun encode(
        sourceLang: String,
        targetLang: String,
        entries: List<GlossaryEntry>,
    ): String {
        val sb = StringBuilder(256)
        sb.append("{\n")
        sb.append("  \"version\": ").append(SCHEMA_VERSION).append(",\n")
        sb.append("  \"sourceLang\": "); appendJsonString(sb, sourceLang.trim()); sb.append(",\n")
        sb.append("  \"targetLang\": "); appendJsonString(sb, targetLang.trim()); sb.append(",\n")
        sb.append("  \"entries\": [")
        if (entries.isNotEmpty()) {
            sb.append('\n')
            entries.forEachIndexed { idx, entry ->
                sb.append("    {\n")
                sb.append("      \"sourceTerm\": "); appendJsonString(sb, entry.sourceTerm.trim()); sb.append(",\n")
                sb.append("      \"targetTerm\": "); appendJsonString(sb, entry.targetTerm.trim()); sb.append(",\n")
                sb.append("      \"caseSensitive\": ").append(entry.caseSensitive).append('\n')
                sb.append("    }")
                if (idx + 1 < entries.size) sb.append(',')
                sb.append('\n')
            }
            sb.append("  ")
        }
        sb.append("]\n")
        sb.append('}')
        return sb.toString()
    }

    fun decode(
        rawJson: String,
        defaultSourceLang: String,
        defaultTargetLang: String,
        nowMs: Long = 0L,
    ): GlossaryJsonDecodeResult {
        if (rawJson.isBlank()) {
            return GlossaryJsonDecodeResult.Failure("Glossary JSON is empty")
        }
        if (rawJson.toByteArray(StandardCharsets.UTF_8).size > MAX_JSON_BYTES) {
            return GlossaryJsonDecodeResult.Failure("Glossary JSON exceeds size limit")
        }

        val root = try {
            JsonParser(rawJson).parseRoot()
        } catch (e: IllegalArgumentException) {
            return GlossaryJsonDecodeResult.Failure(e.message ?: "Invalid JSON")
        }

        val obj = root as? Map<*, *>
            ?: return GlossaryJsonDecodeResult.Failure("Glossary root must be a JSON object")
        val rawVersion = obj["version"]
        if (rawVersion != null) {
            val ver = (rawVersion as? Number)?.toDouble()
                ?: return GlossaryJsonDecodeResult.Failure("Invalid version field")
            if (ver < 1.0 || ver > SCHEMA_VERSION.toDouble()) {
                return GlossaryJsonDecodeResult.Failure("Unsupported glossary schema version")
            }
        }

        val topSource = (obj["sourceLang"] as? String)?.trim()?.takeIf { it.isNotEmpty() } ?: defaultSourceLang.trim()
        val topTarget = (obj["targetLang"] as? String)?.trim()?.takeIf { it.isNotEmpty() } ?: defaultTargetLang.trim()
        val rawEntries = obj["entries"] as? List<*>
            ?: return GlossaryJsonDecodeResult.Failure("Missing entries array")
        if (rawEntries.size > MAX_ENTRIES) {
            return GlossaryJsonDecodeResult.Failure("Too many glossary entries (limit: $MAX_ENTRIES)")
        }

        val decoded = LinkedHashMap<String, GlossaryEntry>()
        var skipped = 0
        for (item in rawEntries) {
            val entryMap = item as? Map<*, *>
                ?: return GlossaryJsonDecodeResult.Failure("Each glossary item must be a JSON object")
            val sourceTerm = (entryMap["sourceTerm"] as? String)?.trim().orEmpty()
            val targetTerm = (entryMap["targetTerm"] as? String)?.trim().orEmpty()
            if (sourceTerm.isEmpty() || targetTerm.isEmpty()) {
                skipped++
                continue
            }
            val caseSensitive = when (val rawCs = entryMap["caseSensitive"]) {
                null -> false
                is Boolean -> rawCs
                else -> return GlossaryJsonDecodeResult.Failure("Invalid caseSensitive flag")
            }
            val sLang = (entryMap["sourceLang"] as? String)?.trim()?.takeIf { it.isNotEmpty() } ?: topSource
            val tLang = (entryMap["targetLang"] as? String)?.trim()?.takeIf { it.isNotEmpty() } ?: topTarget
            val entry = GlossaryEntry(
                id = GlossaryKeys.entryId(sLang, tLang, sourceTerm),
                sourceTerm = sourceTerm,
                targetTerm = targetTerm,
                sourceLang = sLang,
                targetLang = tLang,
                caseSensitive = caseSensitive,
                updatedAtMs = nowMs,
            )
            decoded[GlossaryKeys.canonicalKey(sLang, tLang, sourceTerm)] = entry
        }

        if (decoded.isEmpty()) {
            return GlossaryJsonDecodeResult.Failure("No valid glossary entries found")
        }
        return GlossaryJsonDecodeResult.Success(entries = decoded.values.toList(), skippedCount = skipped)
    }

    private fun appendJsonString(sb: StringBuilder, value: String) {
        sb.append('"')
        for (ch in value) {
            when (ch) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> if (ch.code < 0x20) {
                    sb.append("\\u%04x".format(ch.code))
                } else {
                    sb.append(ch)
                }
            }
        }
        sb.append('"')
    }

    private class JsonParser(private val src: String) {
        private var pos = 0

        fun parseRoot(): Any? {
            skipWhitespace()
            val value = parseValue()
            skipWhitespace()
            if (pos != src.length) {
                throw IllegalArgumentException("Unexpected trailing content at index $pos")
            }
            return value
        }

        private fun parseValue(): Any? {
            skipWhitespace()
            if (pos >= src.length) throw IllegalArgumentException("Unexpected end of JSON")
            return when (val ch = src[pos]) {
                '{' -> parseObject()
                '[' -> parseArray()
                '"' -> parseString()
                't' -> parseLiteral("true", true)
                'f' -> parseLiteral("false", false)
                'n' -> parseLiteral("null", null)
                '-', in '0'..'9' -> parseNumber()
                else -> throw IllegalArgumentException("Unexpected character '$ch' at index $pos")
            }
        }

        private fun parseObject(): Map<String, Any?> {
            expect('{')
            skipWhitespace()
            val map = LinkedHashMap<String, Any?>()
            if (peek('}')) {
                pos++
                return map
            }
            while (true) {
                skipWhitespace()
                if (!peek('"')) throw IllegalArgumentException("Expected object key at index $pos")
                val key = parseString()
                skipWhitespace()
                expect(':')
                val value = parseValue()
                map[key] = value
                skipWhitespace()
                when {
                    peek(',') -> pos++
                    peek('}') -> {
                        pos++
                        return map
                    }
                    else -> throw IllegalArgumentException("Expected ',' or '}' at index $pos")
                }
            }
        }

        private fun parseArray(): List<Any?> {
            expect('[')
            skipWhitespace()
            val list = ArrayList<Any?>()
            if (peek(']')) {
                pos++
                return list
            }
            while (true) {
                list += parseValue()
                skipWhitespace()
                when {
                    peek(',') -> pos++
                    peek(']') -> {
                        pos++
                        return list
                    }
                    else -> throw IllegalArgumentException("Expected ',' or ']' at index $pos")
                }
            }
        }

        private fun parseString(): String {
            expect('"')
            val sb = StringBuilder()
            while (pos < src.length) {
                val ch = src[pos++]
                when {
                    ch == '"' -> return sb.toString()
                    ch == '\\' -> {
                        if (pos >= src.length) throw IllegalArgumentException("Unterminated escape sequence")
                        when (val esc = src[pos++]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (pos + 4 > src.length) throw IllegalArgumentException("Invalid unicode escape")
                                val hex = src.substring(pos, pos + 4)
                                val code = hex.toIntOrNull(16)
                                    ?: throw IllegalArgumentException("Invalid unicode hex: $hex")
                                sb.append(code.toChar())
                                pos += 4
                            }
                            else -> throw IllegalArgumentException("Invalid escape '\\$esc'")
                        }
                    }
                    ch.code < 0x20 -> throw IllegalArgumentException("Unescaped control character in string")
                    else -> sb.append(ch)
                }
            }
            throw IllegalArgumentException("Unterminated JSON string")
        }

        private fun parseLiteral(literal: String, value: Any?): Any? {
            if (!src.startsWith(literal, pos)) {
                throw IllegalArgumentException("Expected $literal at index $pos")
            }
            pos += literal.length
            return value
        }

        private fun parseNumber(): Number {
            val start = pos
            if (peek('-')) pos++
            if (pos >= src.length || src[pos] !in '0'..'9') {
                throw IllegalArgumentException("Invalid number at index $start")
            }
            while (pos < src.length && src[pos] in '0'..'9') pos++
            if (pos < src.length && src[pos] == '.') {
                pos++
                if (pos >= src.length || src[pos] !in '0'..'9') {
                    throw IllegalArgumentException("Invalid number fraction at index $start")
                }
                while (pos < src.length && src[pos] in '0'..'9') pos++
            }
            if (pos < src.length && (src[pos] == 'e' || src[pos] == 'E')) {
                pos++
                if (pos < src.length && (src[pos] == '+' || src[pos] == '-')) pos++
                if (pos >= src.length || src[pos] !in '0'..'9') {
                    throw IllegalArgumentException("Invalid exponent at index $start")
                }
                while (pos < src.length && src[pos] in '0'..'9') pos++
            }
            val raw = src.substring(start, pos)
            return raw.toLongOrNull() ?: raw.toDoubleOrNull()
                ?: throw IllegalArgumentException("Malformed number: $raw")
        }

        private fun skipWhitespace() {
            while (pos < src.length && src[pos].let { it == ' ' || it == '\t' || it == '\n' || it == '\r' }) {
                pos++
            }
        }

        private fun peek(expected: Char): Boolean = pos < src.length && src[pos] == expected

        private fun expect(expected: Char) {
            if (pos >= src.length || src[pos] != expected) {
                throw IllegalArgumentException("Expected '$expected' at index $pos")
            }
            pos++
        }
    }
}
