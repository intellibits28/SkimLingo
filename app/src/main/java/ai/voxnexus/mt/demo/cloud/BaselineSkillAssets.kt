package ai.voxnexus.mt.demo.cloud

/**
 * WP-05 Baseline/Skill asset model and validation (P-05a, E5).
 * Assets are versioned UTF-8 text with an explicit id/version header;
 * content is separately owner-approved. Loading fails closed on any
 * malformed asset -- never silently skipped, defaulted, or replaced.
 * Stage 2 skill texts follow OD-S4 using Saturngod's 2026-12-20
 * permission for SKILL.md texts only; zero Sagar application code
 * and zero user-imported Skills (P-05a).
 */
data class BaselineAsset(
    val id: String,
    val version: Int,
    val body: String,
)

data class SkillAsset(
    val id: String,
    val version: Int,
    val body: String,
)

class AssetValidationException(message: String) : Exception(message)

object BaselineSkillAssets {
    private val ID_REGEX = Regex("[a-z0-9][a-z0-9-]*")

    /**
     * Parses `id: <id>` / `version: <positive int>` / `---` header
     * followed by a non-empty body. Anything else throws
     * [AssetValidationException] (fail closed).
     */
    fun parseBaseline(text: String): BaselineAsset {
        val (id, version, body) = parse(text)
        return BaselineAsset(id, version, body)
    }

    fun parseSkill(text: String): SkillAsset {
        val (id, version, body) = parse(text)
        return SkillAsset(id, version, body)
    }

    private fun parse(text: String): Triple<String, Int, String> {
        val lines = text.split("\n")
        if (lines.size < 4) {
            throw AssetValidationException("asset too short")
        }
        val id = lines[0].removePrefix("id: ").takeIf {
            it != lines[0] && ID_REGEX.matches(it)
        } ?: throw AssetValidationException("invalid asset id header")
        val versionText = lines[1].removePrefix("version: ").takeIf {
            it != lines[1]
        } ?: throw AssetValidationException("invalid asset version header")
        val version = versionText.toIntOrNull()?.takeIf { it > 0 }
            ?: throw AssetValidationException("asset version not positive")
        if (lines[2] != "---") {
            throw AssetValidationException("missing asset header separator")
        }
        val body = lines.drop(3).joinToString("\n").trimEnd('\n')
        if (body.isBlank()) {
            throw AssetValidationException("asset body empty")
        }
        return Triple(id, version, body)
    }
}
