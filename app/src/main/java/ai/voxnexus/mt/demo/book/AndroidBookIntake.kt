package ai.voxnexus.mt.demo.book

import ai.voxnexus.mt.demo.epub.EpubSafetyConfig
import android.content.Context
import android.net.Uri
import android.os.storage.StorageManager
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Android SAF bridge over [BookWorkspaceImporter] supporting `.epub`, `.md`, and `.txt`.
 */
class AndroidBookIntake(
    private val context: Context,
    config: EpubSafetyConfig = EpubSafetyConfig(),
) {
    private val workspaceRoot = File(context.noBackupFilesDir, WORKSPACE_DIR_NAME)
    private val importer = BookWorkspaceImporter(
        workspaceRoot = workspaceRoot,
        freeSpaceProvider = { dir ->
            val storage = context.getSystemService(StorageManager::class.java)
            runCatching { storage.getAllocatableBytes(storage.getUuidForPath(dir)) }
                .getOrElse { dir.usableSpace }
        },
        epubConfig = config,
    )

    suspend fun importUri(
        uri: Uri,
        onProgress: (Float) -> Unit = {},
        cancelled: AtomicBoolean = AtomicBoolean(false),
    ): BookIntakeResult = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        var displayName = ""
        var size = -1L
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                c.getString(0)?.takeIf { it.isNotBlank() }?.let { displayName = it }
                if (!c.isNull(1)) size = c.getLong(1)
            }
        }
        importer.importStream(
            openStream = {
                resolver.openInputStream(uri)
                    ?: throw IOException("Unable to open input stream for selected URI")
            },
            displayName = displayName,
            knownSizeBytes = size.takeIf { it > 0L },
            onProgress = onProgress,
            isCancelled = { cancelled.get() },
        )
    }

    fun deleteWorkspace(workspace: BookWorkspace): Boolean =
        importer.deleteWorkspace(workspace)

    companion object {
        private const val WORKSPACE_DIR_NAME = "epub-workspaces"
    }
}
