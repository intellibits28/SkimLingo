package ai.voxnexus.mt.demo.cloud

sealed interface CloudSkillResolution {
    data object None : CloudSkillResolution

    data class Resolved(
        val spec: CloudSkillSpec,
        val asset: SkillAsset,
    ) : CloudSkillResolution

    sealed interface Rejected : CloudSkillResolution {
        data class UnknownSkill(val skillId: String) : Rejected
        data class TargetMismatch(
            val skillId: String,
            val requiredTarget: String,
            val actualTarget: String,
        ) : Rejected
        data class ConfirmationRequired(val skillId: String) : Rejected
        data class SurfaceBlocked(val skillId: String) : Rejected
        data class LoadFailed(val skillId: String, val reason: String) : Rejected
    }
}

/**
 * Selective, fail-closed router for bundled and P-05a user-imported Cloud skills.
 * Enforces namespaced allowlist/validation, target language restrictions,
 * surface separation (book Cloud vs single-text), and explicit opt-in
 * confirmation for high-token or user-imported skills.
 */
class CloudSkillRouter(
    private val loader: CloudSkillLoader,
    private val userSkillProvider: UserCloudSkillProvider = UserCloudSkillProvider.EMPTY,
) {
    fun resolveForBook(
        skillId: String?,
        targetLanguage: String,
        optInConfirmed: Boolean = false,
    ): CloudSkillResolution {
        if (skillId == null) return CloudSkillResolution.None

        val bundledSpec = CloudSkillCatalog.findById(skillId)
        if (bundledSpec != null) {
            if (bundledSpec.targetOnly != null && bundledSpec.targetOnly != targetLanguage) {
                return CloudSkillResolution.Rejected.TargetMismatch(
                    skillId = bundledSpec.id,
                    requiredTarget = bundledSpec.targetOnly,
                    actualTarget = targetLanguage,
                )
            }
            if (bundledSpec.requiresExplicitConfirmation && !optInConfirmed) {
                return CloudSkillResolution.Rejected.ConfirmationRequired(bundledSpec.id)
            }
            val asset = runCatching { loader.load(bundledSpec) }.getOrElse { err ->
                return CloudSkillResolution.Rejected.LoadFailed(
                    skillId = bundledSpec.id,
                    reason = err.message ?: "skill load failed",
                )
            }
            return CloudSkillResolution.Resolved(bundledSpec, asset)
        }

        if (!skillId.startsWith(UserCloudSkillValidator.CUSTOM_ID_PREFIX)) {
            return CloudSkillResolution.Rejected.UnknownSkill(skillId)
        }

        val userSpec = userSkillProvider.findSpec(skillId)
            ?: return CloudSkillResolution.Rejected.UnknownSkill(skillId)
        if (userSpec.targetOnly != null && userSpec.targetOnly != targetLanguage) {
            return CloudSkillResolution.Rejected.TargetMismatch(
                skillId = userSpec.id,
                requiredTarget = userSpec.targetOnly,
                actualTarget = targetLanguage,
            )
        }
        if ((userSpec.requiresExplicitConfirmation || userSpec.isUserImported) && !optInConfirmed) {
            return CloudSkillResolution.Rejected.ConfirmationRequired(userSpec.id)
        }
        val userAsset = runCatching { userSkillProvider.loadAsset(userSpec.id) }.getOrNull()
            ?: return CloudSkillResolution.Rejected.LoadFailed(
                skillId = userSpec.id,
                reason = "custom skill asset missing or invalid",
            )
        return CloudSkillResolution.Resolved(userSpec, userAsset)
    }

    fun resolveForSingleText(skillId: String?): CloudSkillResolution {
        if (skillId == null) return CloudSkillResolution.None
        return CloudSkillResolution.Rejected.SurfaceBlocked(skillId)
    }
}
