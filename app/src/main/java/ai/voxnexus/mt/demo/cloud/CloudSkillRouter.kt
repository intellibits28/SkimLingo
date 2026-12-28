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
 * Selective, fail-closed router for bundled Cloud skills.
 * Enforces allowlist-only selection, target language restrictions,
 * surface separation (book Cloud vs single-text), and explicit opt-in
 * confirmation for high-token literary persona skills.
 */
class CloudSkillRouter(
    private val loader: CloudSkillLoader,
) {
    fun resolveForBook(
        skillId: String?,
        targetLanguage: String,
        optInConfirmed: Boolean = false,
    ): CloudSkillResolution {
        if (skillId == null) return CloudSkillResolution.None
        val spec = CloudSkillCatalog.findById(skillId)
            ?: return CloudSkillResolution.Rejected.UnknownSkill(skillId)
        if (spec.targetOnly != null && spec.targetOnly != targetLanguage) {
            return CloudSkillResolution.Rejected.TargetMismatch(
                skillId = spec.id,
                requiredTarget = spec.targetOnly,
                actualTarget = targetLanguage,
            )
        }
        if (spec.requiresExplicitConfirmation && !optInConfirmed) {
            return CloudSkillResolution.Rejected.ConfirmationRequired(spec.id)
        }
        val asset = runCatching { loader.load(spec) }.getOrElse { err ->
            return CloudSkillResolution.Rejected.LoadFailed(
                skillId = spec.id,
                reason = err.message ?: "skill load failed",
            )
        }
        return CloudSkillResolution.Resolved(spec, asset)
    }

    fun resolveForSingleText(skillId: String?): CloudSkillResolution {
        if (skillId == null) return CloudSkillResolution.None
        return CloudSkillResolution.Rejected.SurfaceBlocked(skillId)
    }
}
