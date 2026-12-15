package ai.voxnexus.mt.demo.book

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets

sealed interface EncodingDetectionResult {
    data class Decoded(
        val text: String,
        val charsetName: String,
        val hadBom: Boolean,
        val isFallback: Boolean,
    ) : EncodingDetectionResult

    data object Empty : EncodingDetectionResult

    data class Uncertain(val reason: String) : EncodingDetectionResult
}

/**
 * Pure-JVM conservative text encoding detector.
 *
 * Checks BOMs (UTF-8, UTF-16LE, UTF-16BE), rejects binary payloads, validates strict UTF-8 first,
 * and only falls back to a small confidence-scored set (`windows-1252`, `GB18030`, `Shift_JIS`).
 * Never emits silent mojibake: ambiguous or unreadable byte streams return [EncodingDetectionResult.Uncertain].
 */
object TextEncodingDetector {
    private val ALLOWED_CP1252_NON_ASCII: Set<Int> = buildSet {
        // Common CP1252 punctuation & symbols
        addAll(
            listOf(
                0x00A0, 0x00A3, 0x00A9, 0x00AB, 0x00AE, 0x00B0, 0x00B7, 0x00BB,
                0x2013, 0x2014, 0x2018, 0x2019, 0x201C, 0x201D, 0x2022, 0x2026, 0x20AC,
            ),
        )
        // Western European Latin letters
        for (cp in 0x00C0..0x00D6) add(cp)
        for (cp in 0x00D8..0x00F6) add(cp)
        for (cp in 0x00F8..0x00FF) add(cp)
        addAll(listOf(0x0152, 0x0153, 0x0160, 0x0161, 0x0178, 0x017D, 0x017E))
    }

    private val CP1252_PUNCT_CHARS: Set<Int> = setOf(
        0x00A0, 0x00A3, 0x00A9, 0x00AB, 0x00AE, 0x00B0, 0x00B7, 0x00BB,
        0x2013, 0x2014, 0x2018, 0x2019, 0x201C, 0x201D, 0x2022, 0x2026, 0x20AC,
    )

    private data class ScoredCandidate(
        val charsetName: String,
        val text: String,
        val score: Int,
        val highConfidence: Boolean,
    )

    fun detectAndDecode(bytes: ByteArray): EncodingDetectionResult {
        if (bytes.isEmpty()) return EncodingDetectionResult.Empty

        // 1. BOM checks
        if (bytes.size >= 3 &&
            bytes[0] == 0xEF.toByte() &&
            bytes[1] == 0xBB.toByte() &&
            bytes[2] == 0xBF.toByte()
        ) {
            val remainder = bytes.copyOfRange(3, bytes.size)
            if (hasDisallowedBinaryBytes(remainder)) {
                return EncodingDetectionResult.Uncertain("File contains binary control bytes after UTF-8 BOM")
            }
            val decoded = decodeStrict(remainder, StandardCharsets.UTF_8)
                ?: return EncodingDetectionResult.Uncertain("Invalid UTF-8 byte sequence after UTF-8 BOM")
            if (decoded.isBlank()) return EncodingDetectionResult.Empty
            if (hasDisallowedControlChars(decoded)) {
                return EncodingDetectionResult.Uncertain("Decoded text contains disallowed control characters")
            }
            return EncodingDetectionResult.Decoded(
                text = decoded,
                charsetName = "UTF-8",
                hadBom = true,
                isFallback = false,
            )
        }

        val isUtf32LeBom = bytes.size >= 4 &&
            bytes[0] == 0xFF.toByte() &&
            bytes[1] == 0xFE.toByte() &&
            bytes[2] == 0x00.toByte() &&
            bytes[3] == 0x00.toByte()

        if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte() && !isUtf32LeBom) {
            val remainder = bytes.copyOfRange(2, bytes.size)
            if (remainder.size % 2 != 0) {
                return EncodingDetectionResult.Uncertain("Truncated UTF-16LE byte stream")
            }
            val decoded = decodeStrict(remainder, StandardCharsets.UTF_16LE)
                ?: return EncodingDetectionResult.Uncertain("Invalid UTF-16LE byte sequence")
            if (decoded.isBlank()) return EncodingDetectionResult.Empty
            if (hasDisallowedControlChars(decoded) || hasLoneSurrogates(decoded)) {
                return EncodingDetectionResult.Uncertain("Decoded UTF-16LE text contains invalid characters")
            }
            return EncodingDetectionResult.Decoded(
                text = decoded,
                charsetName = "UTF-16LE",
                hadBom = true,
                isFallback = true,
            )
        }

        if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) {
            val remainder = bytes.copyOfRange(2, bytes.size)
            if (remainder.size % 2 != 0) {
                return EncodingDetectionResult.Uncertain("Truncated UTF-16BE byte stream")
            }
            val decoded = decodeStrict(remainder, StandardCharsets.UTF_16BE)
                ?: return EncodingDetectionResult.Uncertain("Invalid UTF-16BE byte sequence")
            if (decoded.isBlank()) return EncodingDetectionResult.Empty
            if (hasDisallowedControlChars(decoded) || hasLoneSurrogates(decoded)) {
                return EncodingDetectionResult.Uncertain("Decoded UTF-16BE text contains invalid characters")
            }
            return EncodingDetectionResult.Decoded(
                text = decoded,
                charsetName = "UTF-16BE",
                hadBom = true,
                isFallback = true,
            )
        }

        // 2. Reject binary files (NUL bytes or excessive C0 control bytes)
        if (hasDisallowedBinaryBytes(bytes)) {
            return EncodingDetectionResult.Uncertain("File appears to be binary or uses an unsupported encoding")
        }

        // 3. Strict UTF-8 without BOM
        val utf8Text = decodeStrict(bytes, StandardCharsets.UTF_8)
        if (utf8Text != null) {
            if (utf8Text.isBlank()) return EncodingDetectionResult.Empty
            if (hasDisallowedControlChars(utf8Text)) {
                return EncodingDetectionResult.Uncertain("UTF-8 text contains disallowed control characters")
            }
            return EncodingDetectionResult.Decoded(
                text = utf8Text,
                charsetName = "UTF-8",
                hadBom = false,
                isFallback = false,
            )
        }

        // 4. Confidence-scored fallback encodings: windows-1252, GB18030, Shift_JIS
        val candidates = mutableListOf<ScoredCandidate>()
        scoreWindows1252(bytes)?.let { candidates += it }
        scoreGb18030(bytes)?.let { candidates += it }
        scoreShiftJis(bytes)?.let { candidates += it }

        if (candidates.isEmpty()) {
            return EncodingDetectionResult.Uncertain("Could not determine a reliable text encoding")
        }
        if (candidates.size == 1) {
            val only = candidates.first()
            if (only.text.isBlank()) return EncodingDetectionResult.Empty
            return EncodingDetectionResult.Decoded(
                text = only.text,
                charsetName = only.charsetName,
                hadBom = false,
                isFallback = true,
            )
        }

        val sorted = candidates.sortedByDescending { it.score }
        val top = sorted[0]
        val second = sorted[1]

        // If windows-1252 and a CJK candidate both pass, prefer CJK if decisive or reject if ambiguous
        if (top.score - second.score < 20) {
            return EncodingDetectionResult.Uncertain(
                "Ambiguous text encoding between ${top.charsetName} and ${second.charsetName}",
            )
        }
        if (top.text.isBlank()) return EncodingDetectionResult.Empty
        return EncodingDetectionResult.Decoded(
            text = top.text,
            charsetName = top.charsetName,
            hadBom = false,
            isFallback = true,
        )
    }

    private fun scoreWindows1252(bytes: ByteArray): ScoredCandidate? {
        val charset = runCatching { Charset.forName("windows-1252") }.getOrNull() ?: return null
        val text = decodeStrict(bytes, charset) ?: return null
        if (text.isBlank()) return null
        if (hasDisallowedControlChars(text) || hasC1OrReplacementOrPua(text)) return null

        // Reject runs of >= 4 consecutive high bytes (>= 0x80) that are not CP1252 punctuation/spaces
        var consecutiveNonPunctHigh = 0
        var idx = 0
        for (ch in text) {
            val code = ch.code
            if (code >= 0x80 && code !in CP1252_PUNCT_CHARS) {
                consecutiveNonPunctHigh++
                if (consecutiveNonPunctHigh >= 4) return null
            } else {
                consecutiveNonPunctHigh = 0
            }
            idx++
        }

        var nonAsciiCount = 0
        var allowedNonAsciiCount = 0
        var printableAsciiOrLatin = 0
        for (ch in text) {
            val cp = ch.code
            if (cp >= 0x80) {
                nonAsciiCount++
                if (cp in ALLOWED_CP1252_NON_ASCII) {
                    allowedNonAsciiCount++
                    printableAsciiOrLatin++
                }
            } else if (cp == 0x09 || cp == 0x0A || cp == 0x0D || cp in 0x20..0x7E) {
                printableAsciiOrLatin++
            }
        }

        if (nonAsciiCount == 0) return null
        val allowedRatio = allowedNonAsciiCount.toDouble() / nonAsciiCount.toDouble()
        val printableRatio = printableAsciiOrLatin.toDouble() / text.length.toDouble()
        if (allowedRatio < 0.75 || printableRatio < 0.60) return null

        val score = (allowedRatio * 60.0 + printableRatio * 40.0).toInt()
        return ScoredCandidate(
            charsetName = "windows-1252",
            text = text,
            score = score,
            highConfidence = allowedRatio >= 0.90 && printableRatio >= 0.90,
        )
    }

    private fun scoreGb18030(bytes: ByteArray): ScoredCandidate? {
        val charset = runCatching { Charset.forName("GB18030") }.getOrNull() ?: return null
        val text = decodeStrict(bytes, charset) ?: return null
        if (text.isBlank()) return null
        if (hasDisallowedControlChars(text) || hasC1OrReplacementOrPua(text)) return null

        var nonAscii = 0
        var cjkIdeograph = 0
        var cjkPunctOrFullwidth = 0
        for (ch in text) {
            val cp = ch.code
            if (cp >= 0x80) {
                nonAscii++
                when {
                    cp in 0x4E00..0x9FFF -> cjkIdeograph++
                    cp in 0x3000..0x303F || cp in 0xFF00..0xFFEF -> cjkPunctOrFullwidth++
                }
            }
        }

        val totalCjk = cjkIdeograph + cjkPunctOrFullwidth
        if (totalCjk < 2 || nonAscii == 0) return null
        val cjkRatio = totalCjk.toDouble() / nonAscii.toDouble()
        if (cjkRatio < 0.85) return null

        val score = (cjkRatio * 80.0).toInt() + minOf(25, cjkIdeograph)
        return ScoredCandidate(
            charsetName = "GB18030",
            text = text,
            score = score,
            highConfidence = cjkRatio >= 0.95 && totalCjk >= 4,
        )
    }

    private fun scoreShiftJis(bytes: ByteArray): ScoredCandidate? {
        val charset = runCatching { Charset.forName("Shift_JIS") }.getOrNull() ?: return null
        val text = decodeStrict(bytes, charset) ?: return null
        if (text.isBlank()) return null
        if (hasDisallowedControlChars(text) || hasC1OrReplacementOrPua(text)) return null

        var nonAscii = 0
        var kanaCount = 0
        var cjkCount = 0
        var punctCount = 0
        var halfwidthKanaCount = 0

        for (ch in text) {
            val cp = ch.code
            if (cp >= 0x80) {
                nonAscii++
                when {
                    cp in 0x3040..0x30FF -> kanaCount++
                    cp in 0x4E00..0x9FFF -> cjkCount++
                    cp in 0x3000..0x303F || cp in 0xFF00..0xFF5E -> punctCount++
                    cp in 0xFF61..0xFF9F -> halfwidthKanaCount++
                }
            }
        }

        val multiByteJapanese = kanaCount + cjkCount + punctCount
        if (multiByteJapanese < 2 || nonAscii == 0) return null
        val halfwidthRatio = halfwidthKanaCount.toDouble() / nonAscii.toDouble()
        if (halfwidthRatio >= 0.15) return null

        val validRatio = multiByteJapanese.toDouble() / nonAscii.toDouble()
        if (validRatio < 0.85) return null

        // Shift_JIS gets strong boost when Hiragana/Katakana are present; pure kanji is ambiguous with GB18030
        val kanaBonus = when {
            kanaCount >= 2 -> 45 + minOf(20, kanaCount)
            kanaCount == 1 -> 20
            else -> 0
        }
        val score = (validRatio * 70.0).toInt() + kanaBonus
        return ScoredCandidate(
            charsetName = "Shift_JIS",
            text = text,
            score = score,
            highConfidence = kanaCount >= 2 && validRatio >= 0.92,
        )
    }

    private fun decodeStrict(bytes: ByteArray, charset: Charset): String? = try {
        val decoder = charset.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        decoder.decode(ByteBuffer.wrap(bytes)).toString()
    } catch (_: CharacterCodingException) {
        null
    }

    private fun hasDisallowedBinaryBytes(bytes: ByteArray): Boolean {
        var controlCount = 0
        for (b in bytes) {
            val u = b.toInt() and 0xFF
            if (u == 0x00) return true
            if (u < 0x20 && u != 0x09 && u != 0x0A && u != 0x0D && u != 0x0C) {
                controlCount++
            }
        }
        if (controlCount > 2) return true
        return bytes.isNotEmpty() && (controlCount.toDouble() / bytes.size.toDouble()) > 0.005
    }

    private fun hasDisallowedControlChars(text: String): Boolean {
        var controlCount = 0
        for (ch in text) {
            val cp = ch.code
            if (cp == 0x00) return true
            if (cp < 0x20 && cp != 0x09 && cp != 0x0A && cp != 0x0D && cp != 0x0C) {
                controlCount++
            }
        }
        if (controlCount > 2) return true
        return text.isNotEmpty() && (controlCount.toDouble() / text.length.toDouble()) > 0.005
    }

    private fun hasC1OrReplacementOrPua(text: String): Boolean {
        for (ch in text) {
            val cp = ch.code
            if (cp in 0x0080..0x009F) return true
            if (cp == 0xFFFD) return true
            if (cp in 0xE000..0xF8FF) return true
        }
        return false
    }

    private fun hasLoneSurrogates(text: String): Boolean {
        var i = 0
        while (i < text.length) {
            val ch = text[i]
            if (ch.isHighSurrogate()) {
                if (i + 1 >= text.length || !text[i + 1].isLowSurrogate()) return true
                i += 2
            } else if (ch.isLowSurrogate()) {
                return true
            } else {
                i++
            }
        }
        return false
    }
}
