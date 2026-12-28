package ai.voxnexus.mt.demo.cloud

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

interface UserCloudSkillProvider {
    fun listSpecs(): List<CloudSkillSpec>
    fun findSpec(skillId: String?): CloudSkillSpec?
    fun loadAsset(skillId: String): SkillAsset?

    companion object {
        val EMPTY: UserCloudSkillProvider = object : UserCloudSkillProvider {
            override fun listSpecs(): List<CloudSkillSpec> = emptyList()
            override fun findSpec(skillId: String?): CloudSkillSpec? = null
            override fun loadAsset(skillId: String): SkillAsset? = null
        }
    }
}

sealed interface UserSkillImportResult {
    data class Imported(val spec: CloudSkillSpec) : UserSkillImportResult
    data class ValidationFailed(
        val code: UserSkillValidationErrorCode,
        val detail: String,
    ) : UserSkillImportResult

    data class LimitReached(val maxSkills: Int) : UserSkillImportResult
    data class IoFailed(val detail: String) : UserSkillImportResult
}

interface UserCloudSkillStore : UserCloudSkillProvider {
    fun importSkill(skill: ValidatedUserSkill): UserSkillImportResult
    fun deleteSkill(skillId: String): Boolean
}

/**
 * Pure-Kotlin/JVM file-backed store for P-05a user-imported Cloud skills.
 * Reads and verifies SHA-256 and safety invariants fail-closed on every access,
 * and writes updates atomically via temporary file + replace.
 */
class FileUserCloudSkillStore(
    private val storageDir: File,
    private val clockMs: () -> Long = System::currentTimeMillis,
) : UserCloudSkillStore {

    private val lock = Any()

    override fun listSpecs(): List<CloudSkillSpec> = synchronized(lock) {
        if (!storageDir.isDirectory) return emptyList()
        val files = storageDir.listFiles { file ->
            file.isFile && file.name.endsWith(SKILL_EXT) && !file.name.endsWith(TMP_EXT)
        }?.sortedBy { it.name } ?: return emptyList()

        files.mapNotNull { file ->
            readVerifiedRecord(file)?.spec
        }
    }

    override fun findSpec(skillId: String?): CloudSkillSpec? {
        val cleanId = skillId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (!isSafeCustomSkillId(cleanId)) return null
        return synchronized(lock) {
            val file = skillFileFor(cleanId) ?: return@synchronized null
            readVerifiedRecord(file)?.spec
        }
    }

    override fun loadAsset(skillId: String): SkillAsset? {
        val cleanId = skillId.trim()
        if (!isSafeCustomSkillId(cleanId)) return null
        return synchronized(lock) {
            val file = skillFileFor(cleanId) ?: return@synchronized null
            readVerifiedRecord(file)?.asset
        }
    }

    override fun importSkill(skill: ValidatedUserSkill): UserSkillImportResult {
        if (!isSafeCustomSkillId(skill.id)) {
            return UserSkillImportResult.ValidationFailed(
                UserSkillValidationErrorCode.RESERVED_ID,
                "Invalid or reserved skill ID.",
            )
        }
        return synchronized(lock) {
            if (!storageDir.exists() && !storageDir.mkdirs()) {
                return@synchronized UserSkillImportResult.IoFailed("Could not create skill storage directory.")
            }
            val targetFile = skillFileFor(skill.id)
                ?: return@synchronized UserSkillImportResult.IoFailed("Invalid skill storage path.")
            val existingValidCount = if (!targetFile.exists()) {
                listSpecs().size
            } else {
                listSpecs().count { it.id != skill.id }
            }
            if (!targetFile.exists() && existingValidCount >= UserCloudSkillValidator.MAX_IMPORTED_SKILLS) {
                return@synchronized UserSkillImportResult.LimitReached(
                    UserCloudSkillValidator.MAX_IMPORTED_SKILLS,
                )
            }

            val payload = serializeRecord(skill, clockMs())
            val tmpFile = File(storageDir, "${skill.id}$TMP_EXT")
            val wrote = runCatching {
                FileOutputStream(tmpFile, false).use { fos ->
                    fos.write(payload.toByteArray(Charsets.UTF_8))
                    fos.flush()
                    runCatching { fos.fd.sync() }
                }
                replaceAtomically(tmpFile, targetFile)
            }
            if (wrote.isFailure) {
                runCatching { tmpFile.delete() }
                return@synchronized UserSkillImportResult.IoFailed(
                    wrote.exceptionOrNull()?.message ?: "Failed to save custom skill.",
                )
            }
            UserSkillImportResult.Imported(skill.toSpec())
        }
    }

    override fun deleteSkill(skillId: String): Boolean {
        val cleanId = skillId.trim()
        if (!isSafeCustomSkillId(cleanId)) return false
        return synchronized(lock) {
            val file = skillFileFor(cleanId) ?: return@synchronized false
            file.exists() && file.delete()
        }
    }

    private fun isSafeCustomSkillId(id: String): Boolean =
        UserCloudSkillValidator.CUSTOM_ID_REGEX.matches(id) &&
            !CloudSkillCatalog.isReservedId(id)

    private fun skillFileFor(id: String): File? {
        val root = runCatching { storageDir.canonicalFile }.getOrNull() ?: return null
        val candidate = File(root, "$id$SKILL_EXT")
        val canonicalCandidate = runCatching { candidate.canonicalFile }.getOrNull() ?: return null
        if (canonicalCandidate.parentFile != root) return null
        return canonicalCandidate
    }

    private fun serializeRecord(skill: ValidatedUserSkill, importedAtMs: Long): String {
        val sb = StringBuilder(skill.body.length + 256)
        sb.append("schema: ").append(SCHEMA_VERSION).append('\n')
        sb.append("id: ").append(skill.id).append('\n')
        sb.append("version: ").append(skill.version).append('\n')
        sb.append("label: ").append(skill.label).append('\n')
        sb.append("target: ").append(skill.targetOnly ?: "").append('\n')
        sb.append("sha256: ").append(skill.sha256).append('\n')
        sb.append("tokens: ").append(skill.approxPromptTokens).append('\n')
        sb.append("importedAtMs: ").append(importedAtMs).append('\n')
        sb.append("---\n")
        sb.append(skill.body)
        return sb.toString()
    }

    private fun readVerifiedRecord(file: File): StoredRecord? {
        if (!file.isFile || file.length() > UserCloudSkillValidator.MAX_RAW_BYTES + 2048L) {
            return null
        }
        val text = runCatching { file.readText(Charsets.UTF_8) }.getOrNull() ?: return null
        val normalized = text.replace("\r\n", "\n")
        val lines = normalized.split("\n")
        val sepIndex = lines.indexOfFirst { it == "---" }
        if (sepIndex < 7 || sepIndex > 16) return null

        val meta = linkedMapOf<String, String>()
        for (line in lines.subList(0, sepIndex)) {
            val colon = line.indexOf(": ")
            if (colon <= 0) return null
            meta[line.substring(0, colon)] = line.substring(colon + 2)
        }
        if (meta["schema"]?.toIntOrNull() != SCHEMA_VERSION) return null
        val id = meta["id"] ?: return null
        if (!isSafeCustomSkillId(id)) return null
        if ("$id$SKILL_EXT" != file.name) return null
        val version = meta["version"]?.toIntOrNull()?.takeIf { it > 0 } ?: return null
        val label = meta["label"]?.trim()?.takeIf { it.isNotEmpty() }
            ?.take(UserCloudSkillValidator.MAX_LABEL_CHARS) ?: return null
        val rawTarget = meta["target"]?.trim().orEmpty()
        val targetOnly = when {
            rawTarget.isEmpty() -> null
            rawTarget in UserCloudSkillValidator.ALLOWED_TARGETS -> rawTarget
            else -> return null
        }
        val expectedSha = meta["sha256"] ?: return null
        val approxTokens = meta["tokens"]?.toIntOrNull()?.takeIf {
            it in 1..UserCloudSkillValidator.MAX_ESTIMATED_TOKENS
        } ?: return null

        val body = lines.drop(sepIndex + 1).joinToString("\n")
        if (!UserCloudSkillValidator.validateStoredBody(body)) return null
        val actualSha = sha256Hex(body.toByteArray(Charsets.UTF_8))
        if (actualSha != expectedSha) return null

        val spec = CloudSkillSpec(
            id = id,
            version = version,
            label = label,
            assetPath = "user://$id",
            kind = CloudSkillKind.GENRE,
            targetOnly = targetOnly,
            requiresCnovelCommon = false,
            bookOnly = true,
            requiresExplicitConfirmation = true,
            approxPromptTokens = approxTokens,
            isUserImported = true,
        )
        return StoredRecord(
            spec = spec,
            asset = SkillAsset(id = id, version = version, body = body),
        )
    }

    private fun replaceAtomically(tmpFile: File, targetFile: File) {
        val moved = runCatching {
            Files.move(
                tmpFile.toPath(),
                targetFile.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
        }
        if (moved.isSuccess) return
        val fallback = runCatching {
            Files.move(
                tmpFile.toPath(),
                targetFile.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
            )
        }
        if (fallback.isSuccess) return
        if (targetFile.exists() && !targetFile.delete()) {
            error("Unable to replace ${targetFile.name}")
        }
        check(tmpFile.renameTo(targetFile)) {
            "Unable to rename ${tmpFile.name} to ${targetFile.name}"
        }
    }

    private data class StoredRecord(
        val spec: CloudSkillSpec,
        val asset: SkillAsset,
    )

    companion object {
        private const val SCHEMA_VERSION = 1
        private const val SKILL_EXT = ".skill"
        private const val TMP_EXT = ".skill.tmp"
    }
}

class AndroidUserCloudSkillStore(
    context: Context,
) : UserCloudSkillStore by FileUserCloudSkillStore(
    storageDir = File(context.applicationContext.noBackupFilesDir, "cloud/user_skills"),
)
