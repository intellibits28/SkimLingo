package ai.voxnexus.mt.demo.cloud

import android.content.Context

fun interface CloudAssetTextReader {
    fun readText(assetPath: String): String
}

/**
 * Loads bundled pure-ASCII Cloud skill assets, decodes \uXXXX Unicode
 * escapes, composes shared C-novel rules where configured, and validates
 * every asset fail-closed via [BaselineSkillAssets.parseSkill].
 */
class CloudSkillLoader(
    private val reader: CloudAssetTextReader,
) {
    fun load(spec: CloudSkillSpec): SkillAsset {
        val raw = runCatching { reader.readText(spec.assetPath) }.getOrElse { err ->
            throw AssetValidationException("cannot read skill asset ${spec.assetPath}: ${err.message}")
        }
        val decoded = decodeUnicodeEscapes(raw).replace("\r\n", "\n")
        val parsed = BaselineSkillAssets.parseSkill(decoded)
        if (parsed.id != spec.id || parsed.version != spec.version) {
            throw AssetValidationException(
                "skill asset mismatch for ${spec.id}/v${spec.version}: got ${parsed.id}/v${parsed.version}",
            )
        }
        if (!spec.requiresCnovelCommon) return parsed

        val commonRaw = runCatching {
            reader.readText(CloudSkillCatalog.CNOVEL_COMMON_ASSET_PATH)
        }.getOrElse { err ->
            throw AssetValidationException(
                "cannot read shared C-novel asset: ${err.message}",
            )
        }
        val commonDecoded = decodeUnicodeEscapes(commonRaw).replace("\r\n", "\n")
        val common = BaselineSkillAssets.parseSkill(commonDecoded)
        if (
            common.id != CloudSkillCatalog.CNOVEL_COMMON_ID ||
            common.version != CloudSkillCatalog.CNOVEL_COMMON_VERSION
        ) {
            throw AssetValidationException(
                "shared C-novel asset mismatch: got ${common.id}/v${common.version}",
            )
        }
        return parsed.copy(body = parsed.body + "\n\n" + common.body)
    }

    companion object {
        fun decodeUnicodeEscapes(input: String): String {
            val out = StringBuilder(input.length)
            var i = 0
            while (i < input.length) {
                val ch = input[i]
                if (ch == '\\') {
                    if (i + 1 >= input.length) {
                        throw AssetValidationException("truncated escape in skill asset")
                    }
                    if (input[i + 1] != 'u') {
                        throw AssetValidationException("unsupported escape in skill asset")
                    }
                    if (i + 6 > input.length) {
                        throw AssetValidationException("truncated unicode escape in skill asset")
                    }
                    val hex = input.substring(i + 2, i + 6)
                    val code = hex.toIntOrNull(16)
                        ?: throw AssetValidationException("invalid unicode escape in skill asset")
                    out.append(code.toChar())
                    i += 6
                } else {
                    out.append(ch)
                    i += 1
                }
            }
            return out.toString()
        }

        fun fromAssets(context: Context): CloudSkillLoader {
            val assets = context.applicationContext.assets
            return CloudSkillLoader { assetPath ->
                assets.open(assetPath).bufferedReader(Charsets.UTF_8).use { it.readText() }
            }
        }

        fun unavailable(): CloudSkillLoader = CloudSkillLoader {
            throw AssetValidationException("skill assets unavailable")
        }
    }
}
