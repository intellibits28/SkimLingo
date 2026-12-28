package ai.voxnexus.mt.demo.cloud

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import kotlin.math.ceil
import kotlin.math.roundToInt

enum class UserSkillSchema {
    SKIMLINGO_HEADER,
    YAML_FRONT_MATTER,
    PLAIN_TEXT,
}

enum class UserSkillValidationErrorCode {
    UNSUPPORTED_EXTENSION,
    EMPTY_FILE,
    TOO_LARGE_BYTES,
    INVALID_UTF8,
    CONTROL_CHARACTER,
    INVALID_HEADER,
    RESERVED_ID,
    INVALID_TARGET,
    EMPTY_BODY,
    BODY_TOO_LONG,
    TOKEN_LIMIT_EXCEEDED,
    SPOOFED_SECTION_HEADER,
}

data class ValidatedUserSkill(
    val id: String,
    val version: Int,
    val label: String,
    val targetOnly: String?,
    val body: String,
    val sha256: String,
    val approxPromptTokens: Int,
    val schema: UserSkillSchema,
) {
    fun toSpec(): CloudSkillSpec = CloudSkillSpec(
        id = id,
        version = version,
        label = label,
        assetPath = "user://$id",
        kind = CloudSkillKind.GENRE,
        targetOnly = targetOnly,
        requiresCnovelCommon = false,
        bookOnly = true,
        requiresExplicitConfirmation = true,
        approxPromptTokens = approxPromptTokens,
        isUserImported = true,
    )

    fun toAsset(): SkillAsset = SkillAsset(
        id = id,
        version = version,
        body = body,
    )
}

sealed interface UserSkillValidationResult {
    data class Valid(val skill: ValidatedUserSkill) : UserSkillValidationResult
    data class Invalid(
        val code: UserSkillValidationErrorCode,
        val detail: String,
    ) : UserSkillValidationResult
}

/**
 * Fail-closed validator and normalizer for P-05a user-imported Cloud book skills.
 * Supports Option B schemas (SkimLingo header, Markdown YAML front matter, and
 * plain `.md`/`.txt`), enforcing byte caps, strict UTF-8, control-char hygiene,
 * reserved-ID protection, and prompt section-header anti-spoofing.
 */
object UserCloudSkillValidator {
    const val CUSTOM_ID_PREFIX = "custom-"
    const val MAX_RAW_BYTES = 32_768
    const val MAX_BODY_CHARS = 24_000
    const val MAX_LABEL_CHARS = 64
    const val MAX_ESTIMATED_TOKENS = 8_000
    const val MAX_IMPORTED_SKILLS = 20

    val CUSTOM_ID_REGEX = Regex("^custom-[a-z0-9][a-z0-9-]{0,47}$")
    val ALLOWED_EXTENSIONS = setOf("md", "txt")
    val ALLOWED_TARGETS = setOf("my", "en")

    private val SPOOFED_SECTION_REGEX = Regex(
        "^\\s*\\[(?:accuracy|direction|baseline:|skill:|style|glossary|context)\\b",
        RegexOption.IGNORE_CASE,
    )
    private val H1_REGEX = Regex("^#{1,3}\\s+(.+)$")

    fun readBoundedBytes(input: InputStream, maxBytes: Int = MAX_RAW_BYTES): ByteArray? {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(4096)
        var total = 0
        while (true) {
            val read = input.read(buf)
            if (read < 0) break
            total += read
            if (total > maxBytes) return null
            out.write(buf, 0, read)
        }
        return out.toByteArray()
    }

    fun validate(
        rawBytes: ByteArray,
        fileName: String? = null,
        requireAllowedExtension: Boolean = true,
    ): UserSkillValidationResult {
        if (requireAllowedExtension && fileName != null) {
            val ext = fileName.substringAfterLast('.', "").trim().lowercase()
            if (ext !in ALLOWED_EXTENSIONS) {
                return UserSkillValidationResult.Invalid(
                    UserSkillValidationErrorCode.UNSUPPORTED_EXTENSION,
                    "Only .md and .txt skill files are supported.",
                )
            }
        }
        if (rawBytes.isEmpty()) {
            return UserSkillValidationResult.Invalid(
                UserSkillValidationErrorCode.EMPTY_FILE,
                "Skill file is empty.",
            )
        }
        if (rawBytes.size > MAX_RAW_BYTES) {
            return UserSkillValidationResult.Invalid(
                UserSkillValidationErrorCode.TOO_LARGE_BYTES,
                "Skill file exceeds $MAX_RAW_BYTES bytes.",
            )
        }

        val decoded = decodeStrictUtf8(rawBytes)
            ?: return UserSkillValidationResult.Invalid(
                UserSkillValidationErrorCode.INVALID_UTF8,
                "Skill file is not valid UTF-8.",
            )

        val text = decoded.removePrefix("\uFEFF")
        if (containsDisallowedControlChars(text)) {
            return UserSkillValidationResult.Invalid(
                UserSkillValidationErrorCode.CONTROL_CHARACTER,
                "Skill file contains unsupported control characters.",
            )
        }

        val normalized = text.replace("\r\n", "\n").replace("\r", "\n")
        val fileStem = fileName
            ?.substringAfterLast('/')
            ?.substringAfterLast('\\')
            ?.substringBeforeLast('.')
            ?.trim()
            ?.takeIf { it.isNotEmpty() }

        val parsed = parseOptionB(normalized, fileStem)
            ?: return UserSkillValidationResult.Invalid(
                UserSkillValidationErrorCode.EMPTY_BODY,
                "Skill body is empty.",
            )
        if (parsed is UserSkillValidationResult.Invalid) return parsed

        val skill = (parsed as UserSkillValidationResult.Valid).skill
        if (skill.body.isBlank()) {
            return UserSkillValidationResult.Invalid(
                UserSkillValidationErrorCode.EMPTY_BODY,
                "Skill body is empty.",
            )
        }
        if (skill.body.length > MAX_BODY_CHARS) {
            return UserSkillValidationResult.Invalid(
                UserSkillValidationErrorCode.BODY_TOO_LONG,
                "Skill body exceeds $MAX_BODY_CHARS characters.",
            )
        }
        if (!validateNoSpoofedSections(skill.body)) {
            return UserSkillValidationResult.Invalid(
                UserSkillValidationErrorCode.SPOOFED_SECTION_HEADER,
                "Skill body contains reserved prompt section headers.",
            )
        }
        if (skill.approxPromptTokens > MAX_ESTIMATED_TOKENS) {
            return UserSkillValidationResult.Invalid(
                UserSkillValidationErrorCode.TOKEN_LIMIT_EXCEEDED,
                "Skill exceeds $MAX_ESTIMATED_TOKENS estimated tokens.",
            )
        }
        return parsed
    }

    fun validateStoredBody(body: String): Boolean {
        if (body.isBlank() || body.length > MAX_BODY_CHARS) return false
        if (containsDisallowedControlChars(body)) return false
        if (!validateNoSpoofedSections(body)) return false
        return estimatePromptTokens(body) <= MAX_ESTIMATED_TOKENS
    }

    fun estimatePromptTokens(body: String): Int {
        var total = 0.0
        for (ch in body) {
            if (ch.isWhitespace()) {
                total += 0.1
            } else if (ch.code < 0x80) {
                total += 0.25
            } else {
                total += 1.2
            }
        }
        return ceil(total).roundToInt().coerceAtLeast(1)
    }

    private fun parseOptionB(normalized: String, fileStem: String?): UserSkillValidationResult? {
        val lines = normalized.split("\n")
        return when {
            looksLikeSkimLingoHeader(lines) -> parseSkimLingoHeader(lines, fileStem)
            lines.firstOrNull()?.trim() == "---" -> parseYamlFrontMatter(lines, fileStem)
            else -> buildValidSkill(
                schema = UserSkillSchema.PLAIN_TEXT,
                rawId = null,
                version = 1,
                rawLabel = extractFirstMarkdownHeading(lines) ?: fileStem,
                rawTarget = null,
                body = normalized.trim(),
                fileStem = fileStem,
            )
        }
    }

    private fun looksLikeSkimLingoHeader(lines: List<String>): Boolean {
        if (lines.size < 4) return false
        val first = lines[0].trimStart()
        val hasIdOrVersion = first.startsWith("id:") || first.startsWith("version:")
        if (!hasIdOrVersion) return false
        val sepIndex = lines.indexOfFirst { it.trim() == "---" }
        return sepIndex in 2..12
    }

    private fun parseSkimLingoHeader(lines: List<String>, fileStem: String?): UserSkillValidationResult {
        val sepIndex = lines.indexOfFirst { it.trim() == "---" }
        if (sepIndex < 2) {
            return UserSkillValidationResult.Invalid(
                UserSkillValidationErrorCode.INVALID_HEADER,
                "Malformed skill header separator.",
            )
        }
        val meta = parseKeyValueHeaderLines(lines.subList(0, sepIndex))
            ?: return UserSkillValidationResult.Invalid(
                UserSkillValidationErrorCode.INVALID_HEADER,
                "Invalid header line in skill file.",
            )
        val rawId = meta["id"]
            ?: return UserSkillValidationResult.Invalid(
                UserSkillValidationErrorCode.INVALID_HEADER,
                "Missing id in skill header.",
            )
        val versionText = meta["version"]
            ?: return UserSkillValidationResult.Invalid(
                UserSkillValidationErrorCode.INVALID_HEADER,
                "Missing version in skill header.",
            )
        val version = versionText.toIntOrNull()?.takeIf { it > 0 }
            ?: return UserSkillValidationResult.Invalid(
                UserSkillValidationErrorCode.INVALID_HEADER,
                "Skill version must be a positive integer.",
            )
        val body = lines.drop(sepIndex + 1).joinToString("\n").trim()
        return buildValidSkill(
            schema = UserSkillSchema.SKIMLINGO_HEADER,
            rawId = rawId,
            version = version,
            rawLabel = meta["label"] ?: meta["name"] ?: extractFirstMarkdownHeading(body.split("\n")) ?: fileStem,
            rawTarget = meta["target"] ?: meta["target_only"] ?: meta["target_language"],
            body = body,
            fileStem = fileStem,
        )
    }

    private fun parseYamlFrontMatter(lines: List<String>, fileStem: String?): UserSkillValidationResult {
        val closeIndex = (1 until minOf(lines.size, 64)).firstOrNull { lines[it].trim() == "---" }
            ?: return UserSkillValidationResult.Invalid(
                UserSkillValidationErrorCode.INVALID_HEADER,
                "Unclosed YAML front matter block.",
            )
        val meta = linkedMapOf<String, String>()
        for (line in lines.subList(1, closeIndex)) {
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) continue
            val colon = trimmed.indexOf(':')
            if (colon <= 0) continue
            val key = trimmed.substring(0, colon).trim().lowercase()
            val value = unquote(trimmed.substring(colon + 1).trim())
            if (value.isNotEmpty()) meta[key] = value
        }
        val versionRaw = meta["version"]
        val version = if (versionRaw != null) {
            versionRaw.toIntOrNull()?.takeIf { it > 0 }
                ?: return UserSkillValidationResult.Invalid(
                    UserSkillValidationErrorCode.INVALID_HEADER,
                    "Skill front-matter version must be a positive integer.",
                )
        } else {
            1
        }
        val body = lines.drop(closeIndex + 1).joinToString("\n").trim()
        return buildValidSkill(
            schema = UserSkillSchema.YAML_FRONT_MATTER,
            rawId = meta["id"],
            version = version,
            rawLabel = meta["label"]
                ?: meta["title"]
                ?: meta["name"]
                ?: extractFirstMarkdownHeading(body.split("\n"))
                ?: fileStem,
            rawTarget = meta["target"] ?: meta["target_only"] ?: meta["target_language"],
            body = body,
            fileStem = fileStem,
        )
    }

    private fun parseKeyValueHeaderLines(lines: List<String>): Map<String, String>? {
        val out = linkedMapOf<String, String>()
        for (line in lines) {
            val trimmed = line.trim()
            if (trimmed.isEmpty()) continue
            val colon = trimmed.indexOf(':')
            if (colon <= 0) return null
            val key = trimmed.substring(0, colon).trim().lowercase()
            val value = unquote(trimmed.substring(colon + 1).trim())
            if (key.isEmpty() || value.isEmpty()) return null
            out[key] = value
        }
        return out
    }

    private fun buildValidSkill(
        schema: UserSkillSchema,
        rawId: String?,
        version: Int,
        rawLabel: String?,
        rawTarget: String?,
        body: String,
        fileStem: String?,
    ): UserSkillValidationResult {
        if (rawId != null && CloudSkillCatalog.isReservedId(rawId)) {
            return UserSkillValidationResult.Invalid(
                UserSkillValidationErrorCode.RESERVED_ID,
                "Skill ID conflicts with a bundled SkimLingo skill.",
            )
        }
        val normalizedTarget = normalizeTarget(rawTarget)
            ?: return UserSkillValidationResult.Invalid(
                UserSkillValidationErrorCode.INVALID_TARGET,
                "Unsupported target language restriction: $rawTarget",
            )
        val cleanTarget = normalizedTarget.ifEmpty { null }
        val cleanLabel = sanitizeLabel(rawLabel ?: rawId ?: fileStem ?: "Custom Skill")
        val id = normalizeToCustomId(rawId ?: fileStem ?: cleanLabel)
        if (!CUSTOM_ID_REGEX.matches(id) || CloudSkillCatalog.isReservedId(id)) {
            return UserSkillValidationResult.Invalid(
                UserSkillValidationErrorCode.RESERVED_ID,
                "Normalized custom skill ID is invalid or reserved.",
            )
        }
        val sha256 = sha256Hex(body.toByteArray(Charsets.UTF_8))
        val approxTokens = estimatePromptTokens(body)
        return UserSkillValidationResult.Valid(
            ValidatedUserSkill(
                id = id,
                version = version,
                label = cleanLabel,
                targetOnly = cleanTarget,
                body = body,
                sha256 = sha256,
                approxPromptTokens = approxTokens,
                schema = schema,
            ),
        )
    }

    private fun normalizeTarget(raw: String?): String? {
        val clean = raw?.trim()?.lowercase().orEmpty()
        if (clean.isEmpty() || clean == "any" || clean == "all" || clean == "*") return ""
        return if (clean in ALLOWED_TARGETS) clean else null
    }

    private fun sanitizeLabel(raw: String): String {
        val collapsed = raw.replace(Regex("\\s+"), " ").trim()
        val nonEmpty = collapsed.ifEmpty { "Custom Skill" }
        return if (nonEmpty.length > MAX_LABEL_CHARS) nonEmpty.take(MAX_LABEL_CHARS).trimEnd() else nonEmpty
    }

    private fun normalizeToCustomId(seed: String): String {
        val base = seed.trim().lowercase().removePrefix(CUSTOM_ID_PREFIX)
        val slugBuilder = StringBuilder()
        var lastDash = false
        for (ch in base) {
            if ((ch in 'a'..'z') || (ch in '0'..'9')) {
                slugBuilder.append(ch)
                lastDash = false
            } else if (!lastDash && slugBuilder.isNotEmpty()) {
                slugBuilder.append('-')
                lastDash = true
            }
            if (slugBuilder.length >= 40) break
        }
        val cleanSlug = slugBuilder.toString().trim('-').ifEmpty { "skill" }
        return "$CUSTOM_ID_PREFIX$cleanSlug"
    }

    private fun extractFirstMarkdownHeading(lines: List<String>): String? {
        for (line in lines.take(12)) {
            val match = H1_REGEX.matchEntire(line.trim()) ?: continue
            val candidate = match.groupValues[1].trim()
            if (candidate.isNotEmpty()) return candidate
        }
        return null
    }

    private fun validateNoSpoofedSections(body: String): Boolean =
        body.lineSequence().none { SPOOFED_SECTION_REGEX.containsMatchIn(it) }

    private fun decodeStrictUtf8(bytes: ByteArray): String? {
        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        return try {
            decoder.decode(ByteBuffer.wrap(bytes)).toString()
        } catch (_: CharacterCodingException) {
            null
        }
    }

    private fun containsDisallowedControlChars(text: String): Boolean {
        for (ch in text) {
            if (ch == '\n' || ch == '\r' || ch == '\t') continue
            if (ch == '\u0000' || Character.isISOControl(ch)) return true
        }
        return false
    }

    private fun unquote(value: String): String {
        if (value.length >= 2) {
            val first = value.first()
            val last = value.last()
            if ((first == '"' && last == '"') || (first == '\'' && last == '\'')) {
                return value.substring(1, value.length - 1).trim()
            }
        }
        return value
    }
}
