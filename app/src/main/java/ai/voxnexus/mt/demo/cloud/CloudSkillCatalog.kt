package ai.voxnexus.mt.demo.cloud

enum class CloudSkillKind {
    GENRE,
    LITERARY_PERSONA,
}

data class CloudSkillSpec(
    val id: String,
    val version: Int,
    val label: String,
    val assetPath: String,
    val kind: CloudSkillKind,
    val targetOnly: String? = null,
    val requiresCnovelCommon: Boolean = false,
    val bookOnly: Boolean = true,
    val requiresExplicitConfirmation: Boolean = false,
    val approxPromptTokens: Int,
    val isUserImported: Boolean = false,
)

/**
 * Bundled allowlist of owner-approved Cloud book skills plus reserved-ID checks
 * so user-imported skills (P-05a) remain strictly namespaced under `custom-`.
 */
object CloudSkillCatalog {
    const val CNOVEL_COMMON_ID = "cnovel-common"
    const val CNOVEL_COMMON_VERSION = 1
    const val CNOVEL_COMMON_ASSET_PATH = "cloud/skills/cnovel-common-v1.txt"
    const val MYA_THAN_TINT_ID = "sagar-style-mya-than-tint"
    private val RESERVED_IDS = setOf(
        CNOVEL_COMMON_ID,
        "my-baseline",
        "baseline",
    )

    val ALL: List<CloudSkillSpec> = listOf(
        CloudSkillSpec(
            id = "sagar-translated-lit",
            version = 2,
            label = "Translated Literature",
            assetPath = "cloud/skills/sagar-translated-lit-v2.txt",
            kind = CloudSkillKind.GENRE,
            approxPromptTokens = 1029,
        ),
        CloudSkillSpec(
            id = "sagar-children-ya",
            version = 2,
            label = "Children & Young Adult",
            assetPath = "cloud/skills/sagar-children-ya-v2.txt",
            kind = CloudSkillKind.GENRE,
            approxPromptTokens = 1012,
        ),
        CloudSkillSpec(
            id = "sagar-wuxia",
            version = 3,
            label = "Wuxia",
            assetPath = "cloud/skills/sagar-wuxia-v3.txt",
            kind = CloudSkillKind.GENRE,
            requiresCnovelCommon = true,
            approxPromptTokens = 4888,
        ),
        CloudSkillSpec(
            id = "sagar-xianxia",
            version = 3,
            label = "Xianxia",
            assetPath = "cloud/skills/sagar-xianxia-v3.txt",
            kind = CloudSkillKind.GENRE,
            requiresCnovelCommon = true,
            approxPromptTokens = 4949,
        ),
        CloudSkillSpec(
            id = "sagar-xuanhuan",
            version = 3,
            label = "Xuanhuan",
            assetPath = "cloud/skills/sagar-xuanhuan-v3.txt",
            kind = CloudSkillKind.GENRE,
            requiresCnovelCommon = true,
            approxPromptTokens = 4277,
        ),
        CloudSkillSpec(
            id = "sagar-danmei",
            version = 3,
            label = "Danmei",
            assetPath = "cloud/skills/sagar-danmei-v3.txt",
            kind = CloudSkillKind.GENRE,
            requiresCnovelCommon = true,
            approxPromptTokens = 4097,
        ),
        CloudSkillSpec(
            id = MYA_THAN_TINT_ID,
            version = 1,
            label = "Myanmar - Mya Than Tint style",
            assetPath = "cloud/skills/sagar-style-mya-than-tint-v1.txt",
            kind = CloudSkillKind.LITERARY_PERSONA,
            targetOnly = "my",
            bookOnly = true,
            requiresExplicitConfirmation = true,
            approxPromptTokens = 10521,
        ),
    )

    private val byId: Map<String, CloudSkillSpec> = ALL.associateBy { it.id }

    fun findById(id: String?): CloudSkillSpec? =
        id?.takeIf { it.isNotEmpty() }?.let { byId[it] }

    fun isReservedId(id: String): Boolean {
        val normalized = id.trim().lowercase()
        return normalized in RESERVED_IDS || byId.containsKey(normalized)
    }
}
